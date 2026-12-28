package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.messaging.ModulePush;

public class ModuleEvents extends ModuleBase implements EventProvider {
    // Per-instance timed-event store. Was 'static', which let a timed event started on one Countly
    // instance be ended/cancelled/cleared by another; each instance now owns its own timed events.
    final Map<String, Event> timedEvents = new HashMap<>();

    final static String ACTION_EVENT_KEY = "[CLY]_action";
    final static String VISIBILITY_KEY = "cly_v";
    final static String PREVIOUS_EVENT_NAME_KEY = "cly_pen";
    final static String PREVIOUS_VIEW_NAME_KEY = "cly_pvn";
    final static String CURRENT_VIEW_NAME_KEY = "cly_cvn";
    final static String internalEventKeyPrefix = "[CLY]_";

    /**
     * The consents each internal event is recorded under, any one of them is enough. The consent checks of
     * {@link #recordEventInternal} read it, and so does log gathering, so a line about an event follows the event.
     */
    static final Map<String, String[]> internalEventConsents;

    static {
        Map<String, String[]> consents = new HashMap<>();
        consents.put(ModuleFeedback.NPS_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.feedback });
        consents.put(ModuleFeedback.SURVEY_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.feedback });
        //these events can be reported from a lot of sources, therefore multiple consents could apply
        consents.put(ModuleFeedback.RATING_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.starRating, Countly.CountlyFeatureNames.feedback });
        consents.put(ModuleViews.VIEW_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.views });
        consents.put(ModuleViews.ORIENTATION_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.users });
        consents.put(ModulePush.PUSH_EVENT_ACTION, new String[] { Countly.CountlyFeatureNames.push });
        consents.put(ACTION_EVENT_KEY, new String[] { Countly.CountlyFeatureNames.clicks, Countly.CountlyFeatureNames.scrolls });
        internalEventConsents = Collections.unmodifiableMap(consents);
    }

    //interface for SDK users
    final Events eventsInterface;

    //used for tracking recorded custom event ID's. This is not updated when internal events are recorded
    String previousEventId = "";
    String previousEventName = "";
    EventQueueProvider eventQueueProvider;
    ViewIdProvider viewIdProvider;
    SafeIDGenerator safeEventIDGenerator;
    private final boolean viewNameRecordingEnabled;
    private final boolean visibilityTracking;

    ModuleEvents(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleEvents] Initialising");

        eventProvider = this;
        config.eventProvider = this;
        eventQueueProvider = config.eventQueueProvider;
        safeEventIDGenerator = config.safeEventIDGenerator;
        viewNameRecordingEnabled = config.experimental.viewNameRecordingEnabled;
        visibilityTracking = config.experimental.visibilityTrackingEnabled;

        eventsInterface = new Events();
    }

    void checkCachedPushData(CountlyStore cs) {
        L.d("[ModuleEvents] Starting cache call");

        String[] cachedData = cs.getCachedPushData();

        if (cachedData != null && cachedData[0] != null && cachedData[1] != null) {
            //found valid data cached, record it
            L.d("[ModuleEvents] Found cached push event, recording it");

            Map<String, Object> map = new HashMap<>();
            map.put(ModulePush.PUSH_EVENT_ACTION_PLATFORM_KEY, ModulePush.PUSH_EVENT_ACTION_PLATFORM_VALUE);
            map.put(ModulePush.PUSH_EVENT_ACTION_ID_KEY, cachedData[0]);
            map.put(ModulePush.PUSH_EVENT_ACTION_INDEX_KEY, cachedData[1]);
            recordEventInternal(ModulePush.PUSH_EVENT_ACTION, map, 1, 0, 0, null, null);
        }

        if (cachedData != null && (cachedData[0] != null || cachedData[1] != null)) {
            //if something was recorded, clear it
            cs.clearCachedPushData();
        }
    }

    /**
     * @param key
     * @param segmentation
     * @param count
     * @param sum
     * @param dur
     * @param instant
     * @param eventIdOverride
     */
    /**
     * Every event flush goes through here. The request queue module is reached through _cly and teardown
     * nulls that field, so a flush on a dying instance skips - leaving the event in the queue for the next
     * init to pick up - instead of throwing. Snapshotted on each call rather than once per event, because the
     * field can go null between a check and a use.
     */
    private void sendEventsIfNeededWhenPossible(boolean sendEvents) {
        ModuleRequestQueue requestQueueModule = sibling(_cly.moduleRequestQueue);
        if (requestQueueModule != null) {
            requestQueueModule.sendEventsIfNeeded(sendEvents);
        } else {
            L.w("[ModuleEvents] sendEventsIfNeededWhenPossible, the request queue module is gone, leaving the events queued");
        }
    }

    /**
     * Tells the content module about a recorded event that can be a content trigger
     *
     * @param trigger the recorded event
     */
    private void notifyContentTrigger(@NonNull ContentTriggers.Trigger trigger) {
        ModuleContent contentModule = sibling(_cly.moduleContent);
        if (contentModule != null) {
            contentModule.onContentTrigger(trigger);
        }
    }

    /**
     * @param key the key of an internal event, one of {@link #internalEventConsents}
     * @return true when any consent the event is recorded under is given
     */
    private boolean internalEventConsentGiven(@NonNull final String key) {
        for (String feature : internalEventConsents.get(key)) {
            if (consentProvider.getConsent(feature)) {
                return true;
            }
        }
        return false;
    }

    public void recordEventInternal(@Nullable final String key, @Nullable Map<String, Object> segmentation, int count, final double recordedSum, double dur, UtilsTime.Instant instant, final String eventIdOverride) {
        //checked here and not in the interface: other modules of a stopped instance record their events through this
        //method, and the event would be stored for the next run under the consent of the run that ended
        if (ignoredAfterStop("[ModuleEvents] recordEventInternal, key:[" + key + "]")) {
            return;
        }

        //assert key != null;
        assert count >= 1;
        assert _cly.isInitialized();

        long pccTsStartRecordEventInternal = 0L;
        if (pcc != null) {
            pccTsStartRecordEventInternal = UtilsTime.getNanoTime();
        }

        L.v("[ModuleEvents] calling 'recordEventInternal'");
        if (key == null || key.length() == 0) {
            L.w("[ModuleEvents] recordEventInternal, Valid Countly event key is required. Event will be ignored.");
            healthTracker.recordLogCode("w701", "events");
            return;
        }
        if (count < 1) {
            L.w("[ModuleEvents] recordEventInternal, event count should be greater than zero. Key:[" + key + "] count:[" + count + "]");
            healthTracker.recordLogCode("w750", "events");
        }
        final int eventCount = Math.max(count, 1);
        double sum = recordedSum;
        if (Double.isNaN(sum) || Double.isInfinite(sum)) {
            L.w("[ModuleEvents] recordEventInternal, event sum can not be NaN or infinity, it is ignored. Key:[" + key + "] sum:[" + sum + "]");
            healthTracker.recordLogCode("w750", "events");
            sum = 0;
        }
        if (dur < 0 || Double.isNaN(dur) || Double.isInfinite(dur)) {
            L.w("[ModuleEvents] recordEventInternal, event duration can not be negative, NaN or infinity, it is ignored. Key:[" + key + "] dur:[" + dur + "]");
            healthTracker.recordLogCode("w750", "events");
        }
        final double eventDuration = dur < 0 || Double.isNaN(dur) || Double.isInfinite(dur) ? 0 : dur;

        //the segmentation is logged once the filters and consent have decided what is recorded, see recordEventToEventQueue
        L.d("[ModuleEvents] recordEventInternal, key:[" + key + "] eventIdOverride:[" + eventIdOverride + "] segmentation entries:[" + (segmentation == null ? 0 : segmentation.size()) + "] count:[" + eventCount + "] sum:[" + sum + "] dur:[" + eventDuration + "] instant:[" + instant + "]");

        if (segmentation != null) {
            UtilsInternalLimits.removeUnsupportedDataTypes(segmentation, L);
        }

        //record the current event timestamps
        //if a past event is recorded, instant value will not be null
        final UtilsTime.Instant eventInstant = instant == null ? UtilsTime.getCurrentInstant() : instant;

        String eventId;

        if (eventIdOverride == null) { // if eventIdOverride not provided generate an event ID
            eventId = safeEventIDGenerator.GenerateValue();
        } else if (eventIdOverride.length() == 0) {
            L.w("[ModuleEvents] provided event ID override value is empty. Will generate a new one.");
            eventId = safeEventIDGenerator.GenerateValue();
        } else { // if eventIdOverride is provided use it the event ID
            eventId = eventIdOverride;
        }

        final long timestamp = eventInstant.timestampMs;
        final int hour = eventInstant.hour;
        final int dow = eventInstant.dow;

        String pvid = null; // Previous View ID
        String cvid = null; // Current View ID

        String pvn = null;
        String pen = null;
        String cvn = null;

        //Sibling modules are reached through _cly and teardown nulls those fields. Read once into a local -
        //reading the field twice could return null after the check - and skip only the step that needs the
        //missing module: the event itself is still recorded to the event queue.
        ModuleViews viewsModule = sibling(_cly.moduleViews);

        if (key.equals(ModuleViews.VIEW_EVENT_KEY)) {
            pvid = viewIdProvider.getPreviousViewId();
            if (viewNameRecordingEnabled) {
                if (viewsModule != null) {
                    pvn = viewsModule.previousViewName;
                }
                if (pvn == null) {
                    pvn = "";
                }
            }
        } else {
            cvid = viewIdProvider.getCurrentViewId();
            if (viewNameRecordingEnabled) {
                pen = previousEventName;
                if (viewsModule != null) {
                    cvn = viewsModule.currentViewName;
                }
                if (pen == null) {
                    pen = "";
                }
                if (cvn == null) {
                    cvn = "";
                }
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ModuleEvents_recordEventInternalGenID", UtilsTime.getNanoTime() - pccTsStartRecordEventInternal);
        }

        //before each event is recorded, check if user profile data needs to be saved
        ModuleUserProfile userProfileModule = sibling(_cly.moduleUserProfile);
        if (userProfileModule != null) {
            userProfileModule.saveInternal();
        } else {
            L.w("[ModuleEvents] recordEventInternal, the user profile module is gone, not saving pending profile changes");
        }

        Map<String, Object> eventSegmentation = segmentation;
        if (visibilityTracking) {
            if (eventSegmentation == null) {
                eventSegmentation = new HashMap<>();
            }

            if (ModuleViews.VIEW_EVENT_KEY.equals(key) && !eventSegmentation.containsKey("visit")) {
                L.d("[ModuleEvents] recordEventInternal, visibility key will not be added to the end view event");
            } else {
                String appInBackground = deviceInfo.isInBackground();
                int state = 1; // in foreground
                if ("true".equals(appInBackground)) {
                    state = 0; // in background
                }
                L.d("[ModuleEvents] recordEventInternal, Adding visibility tracking to segmentation app in background:[" + appInBackground + "] cly_v:[" + state + "]");

                eventSegmentation.put(VISIBILITY_KEY, state);
            }
        }

        switch (key) {
            case ModuleFeedback.NPS_EVENT_KEY:
            case ModuleFeedback.SURVEY_EVENT_KEY:
                if (internalEventConsentGiven(key)) {
                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(true);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, false));
                }
                break;
            case ModuleFeedback.RATING_EVENT_KEY:
                if (internalEventConsentGiven(key)) {
                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(false);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, false));
                }
                break;
            case ModuleViews.VIEW_EVENT_KEY:
                if (internalEventConsentGiven(key)) {

                    if (eventSegmentation == null) {
                        eventSegmentation = new HashMap<>();
                    }

                    if (viewNameRecordingEnabled) {
                        eventSegmentation.put(PREVIOUS_VIEW_NAME_KEY, pvn);
                    }

                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(false);

                    String viewName = viewsModule != null ? viewsModule.viewNameFor(eventId) : null;
                    if (viewName == null && eventSegmentation.get("name") instanceof String) {
                        viewName = (String) eventSegmentation.get("name");
                    }
                    if (viewName != null) {
                        notifyContentTrigger(ContentTriggers.Trigger.view(viewName, !eventSegmentation.containsKey("visit")));
                    }
                }
                break;
            case ModuleViews.ORIENTATION_EVENT_KEY:
                if (internalEventConsentGiven(key)) {
                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(false);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, false));
                }
                break;
            case ModulePush.PUSH_EVENT_ACTION:
                if (internalEventConsentGiven(key)) {
                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(true);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, false));
                }
                break;
            case ACTION_EVENT_KEY:
                if (internalEventConsentGiven(key)) {
                    if (eventSegmentation != null) {
                        UtilsInternalLimits.removeUnsupportedDataTypes(eventSegmentation, L);
                    }
                    eventQueueProvider.recordEventToEventQueue(key, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, null);
                    sendEventsIfNeededWhenPossible(false);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, false));
                }
                break;
            default:
                if (!configProvider.getCustomEventTrackingEnabled()) {
                    L.d("[ModuleEvents] recordEventInternal, Custom event tracking is disabled. Event [" + key + "] will not be recorded.");
                    return;
                }
                if (consentProvider.getConsent(Countly.CountlyFeatureNames.events)) {
                    //apply custom event listing filter
                    if (!UtilsListingFilters.applyEventFilter(key, configProvider)) {
                        L.w("[ModuleEvents] recordEventInternal, Event key [" + key + "] was filtered out by event filter list. Event will not be recorded.");
                        return;
                    }

                    if (eventSegmentation == null) {
                        eventSegmentation = new HashMap<>();
                    }

                    // apply segmentation listing filters
                    UtilsListingFilters.applySegmentationFilter(eventSegmentation, configProvider, L);

                    // then apply specific event segmentation listing filters if any
                    UtilsListingFilters.applyEventSegmentationFilter(key, eventSegmentation, configProvider, L);

                    String keyTruncated = UtilsInternalLimits.truncateKeyLength(key, _cly.sdkInternalLimits_.maxKeyLength, L, "[ModuleEvents] recordEventInternal");

                    UtilsInternalLimits.applySdkInternalLimitsToSegmentation(eventSegmentation, _cly.sdkInternalLimits_, L, "[ModuleEvents] recordEventInternal");

                    if (viewNameRecordingEnabled) {
                        eventSegmentation.put(CURRENT_VIEW_NAME_KEY, cvn);
                        eventSegmentation.put(PREVIOUS_EVENT_NAME_KEY, pen);
                    }

                    eventQueueProvider.recordEventToEventQueue(keyTruncated, eventSegmentation, eventCount, sum, eventDuration, timestamp, hour, dow, eventId, pvid, cvid, previousEventId);
                    previousEventId = eventId;
                    previousEventName = keyTruncated;
                    sendEventsIfNeededWhenPossible(false);
                    notifyContentTrigger(ContentTriggers.Trigger.event(key, !key.startsWith("[CLY]_")));
                }
                break;
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ModuleEvents_recordEventInternal", UtilsTime.getNanoTime() - pccTsStartRecordEventInternal);
        }
    }

    /**
     * Records the events of one call of the AI module ({@link ModuleAi}), with as few writes as the event queue allows: each
     * write holds the whole queue. They are internal events: the AI module has checked the "events" consent and the tracking
     * switch, and applied its own caps, so the custom event switch, the event and segmentation filters and the internal limits
     * do not apply, and they do not move the chain of previous event IDs. Recording them through the key-based branches of
     * {@link #recordEventInternal} would also change the raw events an app records with these keys.
     *
     * @param events the events with their key, time and segmentation, which are used as they are
     */
    void recordAiEventsInternal(@NonNull final List<Event> events) {
        L.d("[ModuleEvents] recordAiEventsInternal, events:[" + events.size() + "]");

        ModuleUserProfile userProfileModule = sibling(_cly.moduleUserProfile);
        if (userProfileModule != null) {
            userProfileModule.saveInternal();
        }

        for (Event event : events) {
            if (visibilityTracking) {
                event.segmentation.put(VISIBILITY_KEY, "true".equals(deviceInfo.isInBackground()) ? 0 : 1);
            }
            event.count = 1;
            event.id = safeEventIDGenerator.GenerateValue();
            event.cvid = viewIdProvider.getCurrentViewId();
        }

        int stored = 0;
        while (stored < events.size()) {
            // not more than the queue takes until it is sent, so that every request has the size the app or the server set
            int room = Math.max(1, _cly.EVENT_QUEUE_SIZE_THRESHOLD - storageProvider.getEventQueueSize());
            int end = Math.min(events.size(), stored + room);
            eventQueueProvider.recordEventsToEventQueue(events.subList(stored, end));
            sendEventsIfNeededWhenPossible(false);
            stored = end;
        }

        for (Event event : events) {
            notifyContentTrigger(ContentTriggers.Trigger.event(event.key, false));
        }
    }

    boolean startEventInternal(final String key) {
        if (key == null || key.length() == 0) {
            L.w("[ModuleEvents] Can't start event with a null or empty key");
            healthTracker.recordLogCode("w700", "events");
            return false;
        }
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.events)) {
            L.d("[ModuleEvents] startEventInternal, no consent given for events, the timed event will not be started. Key:[" + key + "]");
            return false;
        }
        if (timedEvents.containsKey(key)) {
            L.w("[ModuleEvents] startEventInternal, a timed event with this key is already running, the call is ignored. Key:[" + key + "]");
            healthTracker.recordLogCode("w722", "events");
            return false;
        }
        L.d("[ModuleEvents] Starting event: [" + key + "]");
        UtilsTime.Instant instant = UtilsTime.getCurrentInstant();
        Event timedEvent = new Event(key, instant.timestampMs, instant.hour, instant.dow);
        timedEvent.monotonicStartMs = UtilsTime.monotonicTimeMs();
        timedEvents.put(key, timedEvent);
        return true;
    }

    boolean endEventInternal(@Nullable final String key, @Nullable final Map<String, Object> segmentation, int count, final double sum) {
        L.d("[ModuleEvents] Ending event: [" + key + "]");

        if (key == null || key.length() == 0) {
            L.w("[ModuleEvents] Can't end event with a null or empty key");
            healthTracker.recordLogCode("w700", "events");
            return false;
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.events)) {
            L.d("[ModuleEvents] endEventInternal, no consent given for events, the call is ignored. Key:[" + key + "]");
            return false;
        }

        Event event = timedEvents.remove(key);

        if (event != null) {
            if (count < 1) {
                L.w("[ModuleEvents] endEventInternal, event count should be greater than zero, key [" + key + "], dur:[" + count + "]. Count will be reset to '1'.");
                healthTracker.recordLogCode("w750", "events");
            }
            L.d("[ModuleEvents] Ending event: [" + key + "]");

            double duration = (UtilsTime.monotonicTimeMs() - event.monotonicStartMs) / 1000.0;
            UtilsTime.Instant instant = new UtilsTime.Instant(event.timestamp, event.hour, event.dow);

            eventProvider.recordEventInternal(key, segmentation, Math.max(count, 1), sum, duration, instant, null);
            return true;
        } else {
            L.w("[ModuleEvents] endEventInternal, no timed event with this key is running, the call is ignored. Key:[" + key + "]");
            healthTracker.recordLogCode("w720", "events");
            return false;
        }
    }

    boolean cancelEventInternal(final String key) {
        if (key == null || key.length() == 0) {
            L.w("[ModuleEvents] Can't cancel event with a null or empty key");
            healthTracker.recordLogCode("w700", "events");
            return false;
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.events)) {
            L.d("[ModuleEvents] cancelEventInternal, no consent given for events, the call is ignored. Key:[" + key + "]");
            return false;
        }

        Event event = timedEvents.remove(key);

        if (event == null) {
            L.w("[ModuleEvents] cancelEventInternal, no timed event with this key is running, the call is ignored. Key:[" + key + "]");
            healthTracker.recordLogCode("w721", "events");
            return false;
        }

        return true;
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        //a push click from before init waits while the user is undecided about the consent
        if (!consentProvider.isConsentUndecided()) {
            checkCachedPushData(_cly.countlyStore);
        }
    }

    /**
     * Drops the running timed events once the "events" consent is removed, so that none of them is recorded after the
     * consent is given again. While the user is undecided nothing of them was sent, so the previous event is forgotten too,
     * and the next one does not name it.
     */
    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (!newConsent && consentChangeDelta.contains(Countly.CountlyFeatureNames.events)) {
            L.d("[ModuleEvents] onConsentChanged, the events consent was removed, dropping [" + timedEvents.size() + "] running timed events");
            timedEvents.clear();
            if (consentProvider.isConsentUndecided()) {
                previousEventId = "";
                previousEventName = "";
            }
        }
    }

    /**
     * Drops the running timed events of the previous user. A merge keeps them, as the user stays the same.
     */
    @Override
    void deviceIdChanged(boolean withoutMerge) {
        if (withoutMerge) {
            L.d("[ModuleEvents] deviceIdChanged, the device ID changed without merge, dropping [" + timedEvents.size() + "] running timed events");
            timedEvents.clear();
        }
    }

    @Override
    void halt() {
        timedEvents.clear();
    }

    public class Events {
        /**
         * Record a event with a custom timestamp.
         * Use this in case you want to record events that you have tracked
         * and stored internally
         *
         * @param key event key
         * @param segmentation custom segmentation you want to set, leave null if you don't want to add anything
         * @param timestamp unix timestamp in milliseconds of when the event occurred
         */
        public void recordPastEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, long timestamp) {
            synchronized (_cly) {
                recordPastEvent(key, segmentation, 1, 0, 0, timestamp);
            }
        }

        /**
         * Record a event with a custom timestamp.
         * Use this in case you want to record events that you have tracked
         * and stored internally
         *
         * @param key event key
         * @param segmentation custom segmentation you want to set, leave null if you don't want to add anything
         * @param count how many of these events have occurred, default value is "1"
         * @param sum set sum if needed, default value is "0"
         * @param dur duration of the event, default value is "0"
         * @param timestamp unix timestamp in milliseconds of when the event occurred
         */
        public void recordPastEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count, final double sum, final double dur, long timestamp) {
            synchronized (_cly) {
                L.i("[Events] Calling recordPastEvent: [" + key + "]");
                healthTracker.recordUsage("events", "record");

                if (timestamp <= 0) {
                    L.w("[Events] recordPastEvent, provided timestamp has to be greater that zero. Replacing that timestamp with the current time");
                    healthTracker.recordLogCode("w750", "events");
                }

                UtilsTime.Instant instant = UtilsTime.Instant.get(timestamp <= 0 ? UtilsTime.currentTimestampMs() : timestamp);
                recordEventInternal(key, segmentation, count, sum, dur, instant, null);
            }
        }

        /**
         * Start timed event with a specified key
         *
         * @param key name of the custom event, required, must not be the empty string or null
         * @return true if no event with this key existed before and event is started, false otherwise
         */
        public boolean startEvent(@NonNull final String key) {
            synchronized (_cly) {
                L.i("[Events] Calling startEvent: [" + key + "]");
                healthTracker.recordUsage("events", "start");

                return startEventInternal(key);
            }
        }

        /**
         * End timed event with a specified key
         *
         * @param key name of the custom event, required, must not be the empty string or null
         * @return true if event with this key has been previously started, false otherwise
         */
        public boolean endEvent(@NonNull final String key) {
            synchronized (_cly) {
                return endEvent(key, null, 1, 0);
            }
        }

        /**
         * End timed event with a specified key
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param segmentation segmentation dictionary to associate with the event, can be null
         * @param count count to associate with the event, should be more than zero, default value is 1
         * @param sum sum to associate with the event, default value is 0
         * @return true if event with this key has been previously started, false otherwise
         */
        public boolean endEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count, final double sum) {
            synchronized (_cly) {
                L.i("[Events] Calling endEvent: [" + key + "]");
                healthTracker.recordUsage("events", "end");

                return endEventInternal(key, segmentation, count, sum);
            }
        }

        /**
         * Cancel timed event with a specified key
         *
         * @return true if event with this key has been previously started, false otherwise
         **/
        public boolean cancelEvent(@NonNull final String key) {
            synchronized (_cly) {
                L.i("[Events] Calling cancelEvent: [" + key + "]");
                healthTracker.recordUsage("events", "cancel");

                return cancelEventInternal(key);
            }
        }

        /**
         * Records a custom event with no segmentation values, a count of one and a sum of zero.
         *
         * @param key name of the custom event, required, must not be the empty string
         */
        public void recordEvent(@NonNull final String key) {
            synchronized (_cly) {
                recordEvent(key, null, 1, 0);
            }
        }

        /**
         * Records a custom event with no segmentation values, the specified count, and a sum of zero.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param count count to associate with the event, should be more than zero
         */
        public void recordEvent(@NonNull final String key, final int count) {
            synchronized (_cly) {
                recordEvent(key, null, count, 0);
            }
        }

        /**
         * Records a custom event with no segmentation values, and the specified count and sum.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param count count to associate with the event, should be more than zero
         * @param sum sum to associate with the event
         */
        public void recordEvent(@NonNull final String key, final int count, final double sum) {
            synchronized (_cly) {
                recordEvent(key, null, count, sum);
            }
        }

        /**
         * Records a custom event with the specified segmentation values and count, and a sum of zero.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param segmentation segmentation dictionary to associate with the event, can be null. Allowed values are String, int, double, boolean
         */
        public void recordEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation) {
            synchronized (_cly) {
                recordEvent(key, segmentation, 1, 0);
            }
        }

        /**
         * Records a custom event with the specified segmentation values and count, and a sum of zero.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param segmentation segmentation dictionary to associate with the event, can be null. Allowed values are String, int, double, boolean
         * @param count count to associate with the event, should be more than zero
         */
        public void recordEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count) {
            synchronized (_cly) {
                recordEvent(key, segmentation, count, 0);
            }
        }

        /**
         * Records a custom event with the specified values.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param segmentation segmentation dictionary to associate with the event, can be null. Allowed values are String, int, double, boolean
         * @param count count to associate with the event, should be more than zero
         * @param sum sum to associate with the event
         */
        public void recordEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count, final double sum) {
            synchronized (_cly) {
                recordEvent(key, segmentation, count, sum, 0);
            }
        }

        /**
         * Records a custom event with the specified values.
         *
         * @param key name of the custom event, required, must not be the empty string
         * @param segmentation segmentation dictionary to associate with the event, can be null
         * @param count count to associate with the event, should be more than zero
         * @param sum sum to associate with the event
         * @param dur duration of an event
         */
        public void recordEvent(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count, final double sum, final double dur) {
            synchronized (_cly) {
                L.i("[Events] Calling recordEvent: [" + key + "]");
                healthTracker.recordUsage("events", "record");

                if (segmentation != null) {
                    UtilsInternalLimits.truncateSegmentationValues(segmentation, _cly.sdkInternalLimits_.maxSegmentationValues, "[Events] recordEvent,", L);
                }

                eventProvider.recordEventInternal(key, segmentation, count, sum, dur, null, null);
            }
        }
    }
}
