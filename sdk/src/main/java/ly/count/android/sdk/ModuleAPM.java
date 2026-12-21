package ly.count.android.sdk;

import android.app.Activity;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ModuleAPM extends ModuleBase {

    final static String[] reservedKeys = { "response_time", "response_payload_size", "response_code", "request_payload_size", "duration", "slow_rendering_frames", "frozen_frames" };

    Apm apmInterface = null;

    //trace starts are on UtilsTime.monotonicTimeMs(); a trace is sent with its end timestamp minus its duration as start, so all three agree
    Map<String, Long> codeTraces;

    Map<String, Long> networkTraces;

    //used to determine app start time
    boolean hasFirstOnResumeHappened = false;

    long lastScreenSwitchTime = -1;// UtilsTime.monotonicTimeMs() of when the app last changed from foreground to background

    //whether foreground time is being counted, so a second report of the same change does nothing
    boolean appInForeground = false;

    boolean useManualAppLoadedTrigger;
    long appStartTimestamp;
    final boolean appStartGivenByApp;
    boolean trackForegroundBackground;

    boolean appStartRecorded = false;

    //names of the instances whose app start this process recorded: an instance initialised again does not record a
    //second one, and every other instance still records its own for its own app
    static final Set<String> appStartRecordedInstances = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    //a first screen later than this after the process started means the process started in the background
    static final long automaticAppStartLimitMs = 60_000;

    ModuleAPM(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleAPM] Initialising");

        codeTraces = new HashMap<>();
        networkTraces = new HashMap<>();

        appStartRecorded = appStartRecordedInstances.contains(cly.instanceName_);
        appStartGivenByApp = config.apm.appStartTimestampOverride != null;

        useManualAppLoadedTrigger = config.apm.appLoadedManualTrigger;
        if (config.apm.appStartTimestampOverride != null) {
            //if there is a app start time override, use it
            appStartTimestamp = config.apm.appStartTimestampOverride;

            L.d("[ModuleAPM] Using app start timestamp override");
        } else {
            //otherwise use the statically generated timestamp
            appStartTimestamp = Countly.applicationStart;
        }

        if (config.apm.appLoadedManualTrigger) {
            L.d("[ModuleAPM] Using manual app finished loading trigger for app start");
        }

        trackForegroundBackground = config.apm.trackForegroundBackground;
        if (trackForegroundBackground) {
            L.d("[ModuleAPM] tracking foreground/background is enabled");
        }

        apmInterface = new Apm();
    }

    void startTraceInternal(String traceKey) {
        L.d("[ModuleAPM] Calling 'startTraceInternal' with key:[" + traceKey + "]");

        if (traceKey == null || traceKey.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid trace key");
            healthTracker.recordLogCode("w700");
            return;
        }

        codeTraces.put(traceKey, UtilsTime.monotonicTimeMs());
    }

    void endTraceInternal(@NonNull String traceKey, @NonNull Map<String, Integer> customMetrics) {
        //end time counting as fast as possible
        long endMonotonicMs = UtilsTime.monotonicTimeMs();
        long currentTimestamp = UtilsTime.currentTimestampMs();
        assert traceKey != null && !traceKey.isEmpty();
        assert customMetrics != null;

        L.d("[ModuleAPM] Calling 'endTraceInternal' with key:[" + traceKey + "]");

        if (codeTraces.containsKey(traceKey)) {
            Long startMonotonicMs = codeTraces.remove(traceKey);

            if (startMonotonicMs == null) {
                L.e("[ModuleAPM] endTraceInternal, retrieved trace start is null, dropping trace");
            } else {
                long durationMs = endMonotonicMs - startMonotonicMs;

                if (!customMetrics.isEmpty()) {
                    //custom metrics provided
                    //remove reserved keys
                    removeReservedInvalidKeys(customMetrics);
                    UtilsInternalLimits.truncateSegmentationKeys(customMetrics, _cly.sdkInternalLimits_.maxKeyLength, L, "[ModuleAPM] endTraceInternal");
                    UtilsInternalLimits.truncateSegmentationValues(customMetrics, _cly.sdkInternalLimits_.maxSegmentationValues, "[ModuleAPM] endTraceInternal", L);
                }

                String metricString = customMetricsToString(customMetrics);
                String truncatedTraceKey = UtilsInternalLimits.truncateKeyLength(traceKey, _cly.sdkInternalLimits_.maxKeyLength, L, "[ModuleAPM] endTraceInternal");
                String modifiedTraceKey = validateAndModifyTraceKey(truncatedTraceKey);

                requestQueueProvider.sendAPMCustomTrace(modifiedTraceKey, durationMs, currentTimestamp - durationMs, currentTimestamp, metricString);
            }
        } else {
            L.w("[ModuleAPM] endTraceInternal, trying to end trace which was not started");
            healthTracker.recordLogCode("w700");
        }
    }

    void cancelTraceInternal(String traceKey) {
        L.d("[ModuleAPM] Calling 'cancelTraceInternal' with key:[" + traceKey + "]");

        if (traceKey == null || traceKey.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid trace key");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (!codeTraces.containsKey(traceKey)) {
            L.w("[ModuleAPM] no trace with key [" + traceKey + "] found");
            healthTracker.recordLogCode("w700");
            return;
        }

        codeTraces.remove(traceKey);
    }

    void cancelAllTracesInternal() {
        L.d("[ModuleAPM] Calling 'cancelAllTracesInternal'");

        codeTraces.clear();
    }

    static String customMetricsToString(@NonNull Map<String, Integer> customMetrics) {
        assert customMetrics != null;

        StringBuilder ret = new StringBuilder();

        for (Map.Entry<String, Integer> entry : customMetrics.entrySet()) {
            String key = entry.getKey();
            Integer value = entry.getValue();

            ret.append(',');
            ret.append(Utils.jsonQuote(key));
            ret.append(':');
            ret.append(value);
        }

        return ret.toString();
    }

    void removeReservedInvalidKeys(Map<String, Integer> customMetrics) {
        if (customMetrics == null) {
            return;
        }

        //remove reserved keys
        for (String rKey : ModuleAPM.reservedKeys) {
            customMetrics.remove(rKey);
        }

        for (Iterator<Map.Entry<String, Integer>> it = customMetrics.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Integer> entry = it.next();
            String key = entry.getKey();
            Integer value = entry.getValue();

            //remove invalid values
            if (key == null || key.isEmpty() || value == null) {
                it.remove();
                L.w("[ModuleAPM] custom metrics can't contain null or empty key/value");
                healthTracker.recordLogCode("w700");
                continue;
            }

            //remove invalid keys
            //regex for valid keys serverside
            // /^[a-zA-Z][a-zA-Z0-9_]*$/
            int keyLength = key.length();

            if (keyLength > 32) {
                //remove key longer than 32 characters
                it.remove();
                L.w("[ModuleAPM] custom metric key can't be longer than 32 characters, skipping entry, [" + key + "]");
                healthTracker.recordLogCode("w700");
                continue;
            }

            if (key.charAt(0) == '$') {
                L.w("[ModuleAPM] custom metric key can't start with '$', it will be removed server side, [" + key + "]");
            }

            if (key.contains(".")) {
                L.w("[ModuleAPM] custom metric key can't contain '.', those will be removed server side, [" + key + "]");
            }
        }
    }

    String validateAndModifyTraceKey(String traceKey) {
        if (traceKey.charAt(0) == '$') {
            L.w("[ModuleAPM] validateAndModifyTraceKey, trace keys can't start with '$', it will be removed server side");
        }

        if (traceKey.length() > 2048) {
            traceKey = traceKey.substring(0, 2047);

            L.w("[ModuleAPM] validateAndModifyTraceKey, trace keys can't be longer than 2048 characters, it will be trimmed down");
        }

        return traceKey;
    }

    /**
     * Begin the tracking of a network request
     *
     * @param networkTraceKey key that identifies the network trace
     * @param uniqueId this is important in cases where multiple requests in parallel are done
     * for the same trace. This helps to distinguish them
     */
    void startNetworkRequestInternal(String networkTraceKey, String uniqueId) {
        L.d("[ModuleAPM] Calling 'startNetworkRequestInternal' with key:[" + networkTraceKey + "]");

        if (networkTraceKey == null || networkTraceKey.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid trace key");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (uniqueId == null || uniqueId.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid uniqueId");
            healthTracker.recordLogCode("w700");
            return;
        }

        String internalTraceKey = networkTraceKey + "|" + uniqueId;
        networkTraces.put(internalTraceKey, UtilsTime.monotonicTimeMs());
    }

    /**
     * Mark that a network request has ended
     *
     * @param networkTraceKey key that identifies the network trace
     * @param uniqueId this is important in cases where multiple requests in parallel are done
     * for the same trace. This helps to distinguish them.
     * @param responseCode returned response code
     * @param requestPayloadSize sent request payload size in bytes
     * @param responsePayloadSize received response payload size in bytes
     */
    void endNetworkRequestInternal(String networkTraceKey, String uniqueId, int responseCode, int requestPayloadSize, int responsePayloadSize) {
        //end time counting as fast as possible
        long endMonotonicMs = UtilsTime.monotonicTimeMs();
        long currentTimestamp = UtilsTime.currentTimestampMs();

        L.d("[ModuleAPM] Calling 'endNetworkRequestInternal' with key:[" + networkTraceKey + "]");

        if (networkTraceKey == null || networkTraceKey.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid trace key");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (uniqueId == null || uniqueId.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid uniqueId");
            healthTracker.recordLogCode("w700");
            return;
        }

        String internalTraceKey = networkTraceKey + "|" + uniqueId;

        if (networkTraces.containsKey(internalTraceKey)) {
            Long startMonotonicMs = networkTraces.remove(internalTraceKey);

            if (startMonotonicMs == null) {
                L.e("[ModuleAPM] endNetworkRequestInternal, retrieved trace start is null");
            } else {
                long durationMs = endMonotonicMs - startMonotonicMs;
                recordNetworkRequestInternal(networkTraceKey, responseCode, requestPayloadSize, responsePayloadSize, currentTimestamp - durationMs, currentTimestamp);
            }
        } else {
            L.w("[ModuleAPM] endNetworkRequestInternal, trying to end trace which was not started");
            healthTracker.recordLogCode("w700");
        }
    }

    /**
     * Record network trace
     *
     * @param networkTraceKey key that identifies the network trace
     * @param responseCode returned response code
     * @param requestPayloadSize sent request payload size in bytes
     * @param responsePayloadSize received response payload size in bytes
     * @param startTimestamp timestamp in milliseconds of when the request was started
     * @param endTimestamp timestamp in milliseconds of when the request was ended
     */
    void recordNetworkRequestInternal(String networkTraceKey, int responseCode, int requestPayloadSize, int responsePayloadSize, long startTimestamp, long endTimestamp) {
        L.v("[ModuleAPM] Calling 'recordNetworkRequestInternal' with key:[" + networkTraceKey + "]");

        if (networkTraceKey == null || networkTraceKey.isEmpty()) {
            L.w("[ModuleAPM] Provided a invalid trace key, aborting request");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (!(responseCode >= 100 && responseCode < 600)) {
            L.w("[ModuleAPM] Invalid response code was provided, setting to '0'");
            healthTracker.recordLogCode("w700");
            responseCode = 0;
        }

        if (requestPayloadSize < 0) {
            L.w("[ModuleAPM] Invalid request payload size was provided, setting to '0'");
            healthTracker.recordLogCode("w700");
            requestPayloadSize = 0;
        }

        if (responsePayloadSize < 0) {
            L.w("[ModuleAPM] Invalid response payload size was provided, setting to '0'");
            healthTracker.recordLogCode("w700");
            responsePayloadSize = 0;
        }

        if (startTimestamp > endTimestamp) {
            L.w("[ModuleAPM] End timestamp is smaller than start timestamp, switching values");
            healthTracker.recordLogCode("w700");

            long tmp = startTimestamp;
            startTimestamp = endTimestamp;
            endTimestamp = tmp;
        }

        //validate trace key
        networkTraceKey = UtilsInternalLimits.truncateKeyLength(networkTraceKey, _cly.sdkInternalLimits_.maxKeyLength, L, "[ModuleAPM] recordNetworkRequestInternal");
        networkTraceKey = validateAndModifyTraceKey(networkTraceKey);

        Long responseTimeMs = endTimestamp - startTimestamp;
        requestQueueProvider.sendAPMNetworkTrace(networkTraceKey, responseTimeMs, responseCode, requestPayloadSize, responsePayloadSize, startTimestamp, endTimestamp);
    }

    void clearNetworkTraces() {
        L.v("[ModuleAPM] Calling 'clearNetworkTraces'");

        networkTraces.clear();
    }

    void recordAppStart(long appLoadedTimestamp) {
        if (!_cly.config_.apm.trackAppStartTime) {
            L.d("[ModuleAPM] Calling 'recordAppStart', call will be ignored due to app start tracking not being enabled");
            return;
        }

        if (appStartRecorded) {
            L.w("[ModuleAPM] Calling 'recordAppStart', call will be ignored due to it already being registered before");
            return;
        }

        L.d("[ModuleAPM] Calling 'recordAppStart' [" + appLoadedTimestamp + "] [" + appStartTimestamp + "]");

        long durationMs = appLoadedTimestamp - appStartTimestamp;

        if (durationMs <= 0) {
            L.e("[ModuleAPM] Encountered negative app start duration:[" + durationMs + "] dropping app start duration request");
            return;
        }

        requestQueueProvider.sendAPMAppStart(durationMs, appStartTimestamp, appLoadedTimestamp);
        appStartRecorded = true;
        appStartRecordedInstances.add(_cly.instanceName_);
    }

    /**
     * Records the app start at the first screen, unless that screen came so long after the process started that the
     * system started the process in the background, for a push, a broadcast or a job. The time until the user opened
     * the app is not an app start. A start the app gave with setAppStartTimestampOverride is always recorded.
     *
     * @param appLoadedTimestamp when the first screen was shown, ms since epoch
     */
    private void recordAutomaticAppStart(long appLoadedTimestamp) {
        if (!appStartGivenByApp && appLoadedTimestamp - appStartTimestamp > automaticAppStartLimitMs) {
            L.d("[ModuleAPM] recordAutomaticAppStart, the first screen came [" + (appLoadedTimestamp - appStartTimestamp) + "] ms after the process started, so the process started in the background, not recording an app start");
            return;
        }
        recordAppStart(appLoadedTimestamp);
    }

    /**
     * Starts counting foreground time when the app comes to the foreground, once: init and the first activity start
     * can both report the same change.
     */
    private void appEnteredForeground() {
        if (!trackForegroundBackground || appInForeground) {
            return;
        }
        appInForeground = true;
        doForegroundBackgroundCalculations(false, true);
    }

    /** Records the foreground time when the app leaves the foreground, once. */
    private void appEnteredBackground() {
        if (!trackForegroundBackground || !appInForeground) {
            return;
        }
        appInForeground = false;
        doForegroundBackgroundCalculations(true, false);
    }

    void doForegroundBackgroundCalculations(boolean goingToBackground, boolean goingToForeground) {
        L.d("[ModuleAPM] Calling 'doForegroundBackgroundCalculations', [" + goingToBackground + "] [" + goingToForeground + "]");
        if (goingToBackground || goingToForeground) {

            long currentMonotonicMs = UtilsTime.monotonicTimeMs();

            if (lastScreenSwitchTime != -1) {
                // if it was '-1' then it just started, todo might be a issue with halt where it is only reset on first screen change
                long durationMs = currentMonotonicMs - lastScreenSwitchTime;
                long currentTimeMs = UtilsTime.currentTimestampMs();

                if (goingToForeground) {
                    // coming from a background mode to the foreground
                    requestQueueProvider.sendAPMScreenTime(false, durationMs, currentTimeMs - durationMs, currentTimeMs);
                } else if (goingToBackground) {
                    // going form the foreground to the background
                    requestQueueProvider.sendAPMScreenTime(true, durationMs, currentTimeMs - durationMs, currentTimeMs);
                }
            } else {
                L.d("[ModuleAPM] 'doForegroundBackgroundCalculations' last screen switch time was '-1', doing nothing");
            }

            lastScreenSwitchTime = currentMonotonicMs;
        } else {
            L.d("[ModuleAPM] Calling 'doForegroundBackgroundCalculations', just changing screens, ignoring request");
            // changing screens normally
        }
    }

    @Override
    void halt() {
        //emptied, not null: an interface the app kept still reaches this module
        codeTraces.clear();
        networkTraces.clear();
    }

    /**
     * used for background / foreground time recording
     *
     * @param activity
     */
    @Override
    void callbackOnActivityResumed(Activity activity) {
        L.d("[Apm] Calling 'callbackOnActivityResumed'");
    }

    @Override
    void onActivityStarted(Activity activity, int updatedActivityCount) {
        L.d("[Apm] Calling 'onActivityStarted', [" + updatedActivityCount + "] activities started");

        long currentTimestamp = System.currentTimeMillis();

        if (updatedActivityCount == 1) {
            appEnteredForeground();
        }

        if (!hasFirstOnResumeHappened) {
            hasFirstOnResumeHappened = true;
            if (!useManualAppLoadedTrigger) {
                recordAutomaticAppStart(currentTimestamp);
            }
        }
    }

    /**
     * used for background / foreground time recording
     *
     * @param updatedActivityCount the activities still started after this stop
     */
    @Override
    void onActivityStopped(int updatedActivityCount) {
        L.d("[Apm] Calling 'onActivityStopped', [" + updatedActivityCount + "] activities started");

        if (updatedActivityCount == 0) {
            appEnteredBackground();
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (consentChangeDelta.contains(Countly.CountlyFeatureNames.apm)) {
            if (!newConsent) {
                //in case APM consent is removed, clear custom and network traces
                //called directly: _cly.moduleAPM is this very module, so the hop through _cly added nothing
                //but a field that teardown nulls
                clearNetworkTraces();
                cancelAllTracesInternal();
            }
        }
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        //the instance's own count of started activities, so the app leaves the foreground with the stop of the last of them
        int startedActivities = _cly.getActivityCount();
        if (startedActivities > 0) {
            L.d("[ModuleAPM] SDK detects that the app is in the foreground with [" + startedActivities + "] activities started.");
            appEnteredForeground();
        }

        if (config.apm.trackAppStartTime && !config.apm.appLoadedManualTrigger && _cly.lifeCycleAtleastStarted()) {
            L.d("[ModuleAPM] SDK detects that the app is in the foreground. Recording automatic app start duration");
            long currentTimestamp = System.currentTimeMillis();
            //an init in the foreground: the first screen is shown already, so the background start check does not apply
            recordAppStart(currentTimestamp);
        }
    }

    public class Apm {
        /**
         * Start a trace of a action you want to track
         *
         * @param traceKey key by which this action is identified
         */
        public void startTrace(String traceKey) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'startTrace' with key:[" + traceKey + "]");

                startTraceInternal(traceKey);
            }
        }

        /**
         * End a trace of a action you want to track
         *
         * @param traceKey key by which this action is identified
         */
        public void endTrace(@Nullable String traceKey, @Nullable Map<String, Integer> customMetrics) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'endTrace' with key:[" + traceKey + "]");

                if (traceKey == null || traceKey.isEmpty()) {
                    L.w("[Apm] Calling 'endTrace' with invalid traceKey");
                    healthTracker.recordLogCode("w700");
                    return;
                }

                Map<String, Integer> customMetricsInternal;

                if (customMetrics == null) {
                    customMetricsInternal = new ConcurrentHashMap<>();
                } else {
                    customMetricsInternal = customMetrics;
                }

                endTraceInternal(traceKey, customMetricsInternal);
            }
        }

        public void cancelTrace(String traceKey) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'cancelTrace' with key:[" + traceKey + "]");

                cancelTraceInternal(traceKey);
            }
        }

        public void cancelAllTraces() {
            synchronized (_cly) {
                L.i("[Apm] Calling 'cancelAllTraces'");

                cancelAllTracesInternal();
                clearNetworkTraces();
            }
        }

        /**
         * Begin the tracking of a network request
         *
         * @param networkTraceKey key that identifies the network trace
         * @param uniqueId this is important in cases where multiple requests in parallel are done
         * for the same trace. This helps to distinguish them.
         */
        public void startNetworkRequest(String networkTraceKey, String uniqueId) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'startNetworkRequest' with key:[" + networkTraceKey + "], uniqueID:[" + uniqueId + "]");

                startNetworkRequestInternal(networkTraceKey, uniqueId);
            }
        }

        /**
         * Mark that a network request has ended
         *
         * @param networkTraceKey key that identifies the network trace
         * @param uniqueId this is important in cases where multiple requests in parallel are done
         * for the same trace. This helps to distinguish them.
         * @param responseCode returned response code
         * @param requestPayloadSize sent request payload size in bytes
         * @param responsePayloadSize received response payload size in bytes
         */
        public void endNetworkRequest(String networkTraceKey, String uniqueId, int responseCode, int requestPayloadSize, int responsePayloadSize) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'endNetworkRequest' with key:[" + networkTraceKey + "], uniqueID:[" + uniqueId + "]");

                endNetworkRequestInternal(networkTraceKey, uniqueId, responseCode, requestPayloadSize, responsePayloadSize);
            }
        }

        /**
         * Mark that a network request has ended
         *
         * @param networkTraceKey key that identifies the network trace
         * @param responseCode returned response code
         * @param requestPayloadSize sent request payload size in bytes
         * @param responsePayloadSize received response payload size in bytes
         * @param requestStartTimestampMs network request start timestamp in milliseconds
         * @param requestEndTimestampMs network request end timestamp in milliseconds
         */
        public void recordNetworkTrace(String networkTraceKey, int responseCode, int requestPayloadSize, int responsePayloadSize, long requestStartTimestampMs, long requestEndTimestampMs) {
            synchronized (_cly) {
                L.i("[Apm] Calling 'recordNetworkTrace' with key:[" + networkTraceKey + "]");

                recordNetworkRequestInternal(networkTraceKey, responseCode, requestPayloadSize, responsePayloadSize, requestStartTimestampMs, requestEndTimestampMs);
            }
        }

        /**
         * Manually set that the app is loaded so that the app load duration can be recorded.
         * Should only be used if manual app loading trigger is enabled
         */
        public void setAppIsLoaded() {
            synchronized (_cly) {
                L.i("[Apm] Calling 'setAppIsLoaded'");

                long timestamp = System.currentTimeMillis();

                if (!useManualAppLoadedTrigger) {
                    L.w("[Apm] trying to record that app has finished loading without enabling manual trigger");
                    return;
                }

                recordAppStart(timestamp);
            }
        }
    }
}
