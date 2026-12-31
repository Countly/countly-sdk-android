package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiRating;
import ly.count.android.sdk.ai.AiStatus;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

/**
 * "enableTempConsentMode()", checked on what a server and the device get: the requests that leave the SDK, every key and
 * file the device stores, and the answers of the public calls. A {@link FakeServer} stands at the two doors through which
 * requests leave, the one of the request queue and the one of the direct requests.
 * <p>
 * Requests are compared by short names, in the order they arrive: "begin", "events[+Shop start, opened_the_shop]" with
 * "+" for the start of a view, " start" for the first one of a session and "-" for its end, "consent given" and so on.
 */
@RunWith(AndroidJUnit4.class)
public class TempConsentModeTests {
    private static final String DEVICE_ID = TestUtils.commonDeviceId;
    private static final String NEW_APP_KEY = "new_app_key";
    private static final String SECOND_INSTANCE = "second_instance_of_the_test";
    //nothing listens there, so a request that would get past the fake server reaches nobody
    private static final String SERVER_URL = "http://127.0.0.1:1";

    private static final String MAIN_STORE = "COUNTLY_STORE";
    private static final String PUSH_STORE = "ly.count.android.api.messaging";
    private static final String GENERATED_ID_STORE = "openudid_prefs";
    private static final String DEVICE_ID_KEY = MAIN_STORE + "/ly.count.android.api.DeviceId.id";
    private static final String PUSH_CONSENT_KEY = PUSH_STORE + "/ly.count.android.api.messaging.consent.gcm";
    private static final String SETTINGS_KEY = MAIN_STORE + "/SERVER_CONFIG";

    //what visit() records, and the words in it that only the user of the visit can have brought in
    private static final String[] VISIT = { "begin", "events[+Shop start, opened_the_shop]", "user", "crash", "location", "trace" };
    private static final String[] WORDS_OF_THE_VISIT = { "Shop", "opened_the_shop", "Ada", "broken_shop", "Izmir", "shop_trace" };

    private final List<Countly> instances = new ArrayList<>();
    private final long tokenRequestDelayMs = ConnectionQueue.tokenRequestDelayMs;
    private FakeServer server;
    private TestLifecycleObserver lifecycle;
    private Countly countly;
    private Set<String> filesBefore;

    /** Starts each test on a device without data of the SDK, with the app in the foreground. */
    @Before
    public void setUp() {
        clearDevice();
        server = new FakeServer();
        lifecycle = new TestLifecycleObserver();
        lifecycle.bringToForeground();
        filesBefore = files();
    }

    /** Stops the instances of the test and clears the device. */
    @After
    public void tearDown() {
        for (Countly instance : instances) {
            if (instance.isInitialized()) {
                instance.halt();
            }
        }
        Countly.removeInstance(SECOND_INSTANCE);
        ConnectionQueue.tokenRequestDelayMs = tokenRequestDelayMs;
        clearDevice();
    }

    /**
     * Without the option, a run that requires consent does what it always did: init sends the settings fetch, the health
     * check, the refused consent state and the location erase, calls before the consent are ignored, and a consent begins
     * the session and lets later calls through.
     */
    @Test
    public void withoutTheOption_callsBeforeTheConsentAreIgnored() throws InterruptedException {
        start(consentConfig());
        visit();
        settle();
        checkSent("consent refused", "location erased");
        checkAsked("settings", "health check");
        checkNoWordOfTheVisit("stored", stored().toString());

        server.forget();
        giveAll();
        countly.events().recordEvent("with_consent");
        sendRecorded();
        checkSent("begin", "consent given", "events[with_consent]");
        checkAsked();
    }

    /** While consent is not required, the option changes neither a request nor what is stored, also when the user changes. */
    @Test
    public void withoutRequiredConsent_theOptionChangesNothing() throws InterruptedException {
        List<String> without = outcomeOf(consentConfig().setRequiresConsent(false));
        List<String> withoutForTheNextUser = outcomeOfAUserChange();
        List<String> with = outcomeOf(config().setRequiresConsent(false));

        check("run with the option", without, with);
        check("the visit arrives", true, with.contains("events[+Shop start, opened_the_shop]"));
        List<String> withForTheNextUser = outcomeOfAUserChange();
        check("user change with the option", withoutForTheNextUser, withForTheNextUser);
        check("the event of the next user arrives", true, withForTheNextUser.contains("events[of_bob]"));
        countly.consent().giveConsent(new String[] { "events" });
        check("calls reported as ignored", 0, countedLogCode("w402"));
    }

    /**
     * A config that gives the consent for all features has decided: the option changes nothing then, also when the config
     * gives it as a list that names every feature.
     */
    @Test
    public void configGivesAll_theOptionChangesNothing() throws InterruptedException {
        List<String> without = outcomeOf(consentConfig().giveAllConsents());
        List<String> with = outcomeOf(config().giveAllConsents());
        List<String> withTheList = outcomeOf(config().setConsentEnabled(everyFeatureReversed()));

        check("run with the option", without, with);
        check("run with the option and a list of every feature", without, withTheList);
        check("the visit arrives", true, with.contains("events[+Shop start, opened_the_shop]"));
    }

    /**
     * Until the user decides no request leaves: not the recorded ones, no settings fetch, no health check, no consent
     * state and no location erase. An app that asks is told that no feature has consent, and so is the log.
     */
    @Test
    public void undecided_noRequestLeaves() throws InterruptedException {
        StringBuffer log = new StringBuffer();
        start(config().setLogListener((message, level) -> {
            if (message.contains("Current consent state")) {
                log.append(message);
            }
        }));
        visit();
        settle();

        checkNothingLeft();
        checkConsent(false);
        countly.consent().checkAllConsent();
        check("features are logged without consent", true, log.toString().contains("consent value: [false]"));
        check("features are logged with consent", false, log.toString().contains("consent value: [true]"));
    }

    /** Until the user decides, the device stores its ID and nothing of what was recorded, also not in a file. */
    @Test
    public void undecided_onlyTheDeviceIdIsStored() throws InterruptedException {
        start(config());
        visit();
        countly.events().recordEvent("not_packed_yet");
        countly.userProfile().setProperty("plan", "gold");
        settle();

        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
    }

    /** A device ID the SDK generates is created and stored as usual while the user is undecided. */
    @Test
    public void undecided_aGeneratedDeviceIdIsStored() throws InterruptedException {
        start(config().setDeviceId(null));
        String generated = countly.deviceId().getID();

        Map<String, Object> allowed = deviceIdOnly(generated, DeviceIdType.OPEN_UDID);
        allowed.put(GENERATED_ID_STORE + "/openudid", generated);
        checkStored(allowed);

        giveAll();
        check("device IDs of the requests", Collections.singletonList(generated), server.valuesOf("device_id"));
    }

    /**
     * The update timer, on its own thread, the way to the background and back, and a call to send everything find the state
     * too: they send and store nothing. What they record is there after a yes, as two complete sessions.
     */
    @Test
    public void undecided_timerAndLifecycleSendAndStoreNothing() throws InterruptedException {
        start(config());
        visit();
        countly.setPrevSessionDurationStartTime(UtilsTime.monotonicTimeMs() - 5_000);
        tickTimer();
        goToBackground();
        tickTimer();
        comeToForeground(null);
        countly.requestQueue().attemptToSendStoredRequests();
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent(visitAnd("update", "end", "events[-Shop]", "begin", "events[+Shop start]", "consent given"));
        check("time of the update", "5", server.first("update").get("session_duration"));
    }

    /** Automatic sessions and automatic views are recorded while the user is undecided, as with consent. */
    @Test
    public void undecided_automaticTrackingIsRecorded() throws InterruptedException {
        Activity activity = mock(Activity.class);
        String view = activity.getClass().getName();
        lifecycle.goToBackground();
        start(config().enableAutomaticViewTracking());
        comeToForeground(activity);
        goToBackground();
        settle();
        checkNothingLeft();

        giveAll();
        sendRecorded();
        checkSent("begin", "events[+" + view + " start]", "end", "consent given", "events[-" + view + "]");
    }

    /** Requests the app builds itself and metrics it reports are recorded while the user is undecided. */
    @Test
    public void undecided_customRequestsAndMetricsAreRecorded() throws InterruptedException {
        start(config().enableManualSessionControl());
        recordCustomRequest(1);
        countly.requestQueue().recordMetrics(null);
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("custom 1", "metrics", "consent given");
    }

    /**
     * A yes sends the whole visit, what the config brought at init included: in the order and with the times of the
     * recording, as one session. Behind it go the consent state, and once each the settings fetch and the health check that
     * waited. Events that were not packed yet follow with the next packing, with their own times too.
     */
    @Test
    public void giveAll_sendsTheVisitInOrderWithItsTimes() throws InterruptedException, JSONException {
        long startedAt = UtilsTime.currentTimestampMs();
        start(config().setUserProperties(TestUtils.map("tier", "gold")).setDirectAttribution("countly", "{\"cid\":\"spring\"}"));
        visit();
        countly.events().recordEvent("not_packed_yet");
        settle();
        checkNothingLeft();

        long decidedAt = UtilsTime.currentTimestampMs();
        giveAll();

        checkSent("user", "begin", "campaign", "events[+Shop start, opened_the_shop]", "user", "crash", "location", "trace", "consent given");
        checkAsked("settings", "health check");
        checkConsent(true);
        checkTimes(startedAt, decidedAt);
        check("the session begins without an erased location", false, server.first("begin").containsKey("location"));
        check("name of the user", "Ada", json(server.last("user"), "user_details").optString("name"));

        sendRecorded();
        List<JSONObject> packedLater = eventsIn(server.last("events[not_packed_yet]"));
        check("events that follow", 1, packedLater.size());
        for (JSONObject event : packedLater) {
            checkBetween("time of a waiting event", startedAt, event.getLong("timestamp"), decidedAt);
        }
    }

    /**
     * A yes does not interrupt what runs: the session, the view, the timed event and the breadcrumb of the time before it
     * end up in the requests after it. The server gets exactly one begin and one end.
     */
    @Test
    public void giveAll_whatRunsGoesOn() throws InterruptedException, JSONException {
        start(config());
        String viewId = countly.views().startView("Shop");
        countly.events().startEvent("checkout");
        countly.crashes().addCrashBreadcrumb("opened the shop");
        settle();
        long decidedAt = UtilsTime.currentTimestampMs();
        giveAll();

        check("the timed event was running", true, countly.events().endEvent("checkout"));
        countly.views().stopViewWithID(viewId);
        countly.crashes().recordHandledException(new IllegalStateException("late"));
        settle();
        goToBackground();

        checkSent("begin", "consent given", "crash", "events[+Shop start, checkout, -Shop]", "end");
        check("breadcrumb", true, String.valueOf(server.first("crash").get("crash")).contains("opened the shop"));
        for (JSONObject event : eventsIn(server.first("events"))) {
            if ("checkout".equals(event.getString("key"))) {
                checkBetween("start of the timed event", 0, event.getLong("timestamp"), decidedAt);
            } else {
                check("ID of the view", viewId, event.getString("id"));
            }
        }
    }

    /**
     * Remote config, content, feedback, ratings and push need the server: until a yes their calls behave as without
     * consent, and with it they start. The automatic remote config download runs once, and the star rating counts the
     * session of this run.
     */
    @Test
    public void giveAll_startsTheFeaturesThatWaited() throws InterruptedException {
        ConnectionQueue.tokenRequestDelayMs = 1;
        start(config().enableManualSessionControl().enableRemoteConfigAutomaticTriggers());
        check("refused calls", Arrays.asList("remote config", "feedback"), useFeaturesOfTheServer());
        settle();
        checkNothingLeft();
        check("push consent", false, CountlyStore.getConsentPushNoInit(TestUtils.getContext()));
        check("sessions the star rating counted", 0, countly.ratings().getCurrentVersionsSessionCount());

        giveAll();
        checkSent("consent given");
        checkAsked("remote config", "settings", "health check");
        check("push consent", true, CountlyStore.getConsentPushNoInit(TestUtils.getContext()));
        check("sessions the star rating counted", 1, countly.ratings().getCurrentVersionsSessionCount());

        server.forget();
        check("refused calls", Collections.emptyList(), useFeaturesOfTheServer());
        check("the token arrives", true, waitUntil(() -> !server.first("token").isEmpty()));
        sendRecorded();
        checkAsked("remote config", "content", "feedback widgets");
        check("the enrollment arrives", 1, Collections.frequency(server.sent(), "enrollment"));
        check("the rating arrives", 1, Collections.frequency(server.sent(), "events[[CLY]_star_rating]"));
    }

    /**
     * Settings an earlier run stored ask for the content zone at init: it is entered with the yes, not before. An event
     * they list as a content trigger leaves no trace in the storage while the user is undecided.
     */
    @Test
    public void giveAll_entersTheContentZoneTheSettingsAskFor() throws InterruptedException, JSONException {
        leaveTheDeviceIdOfAnEarlierRun();
        store().setServerConfig(new ServerConfigBuilder().contentZone(true).journeyTriggerEvents(Collections.singleton("opened_the_shop")).build());
        start(config().enableManualSessionControl());
        countly.moduleContent.CONTENT_START_DELAY_MS = 0;
        countly.events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        Map<String, Object> allowed = deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED);
        allowed.put(SETTINGS_KEY, stored().get(SETTINGS_KEY));
        checkStored(allowed);

        giveAll();
        check("the content is asked for", true, waitUntil(() -> server.asked().contains("content")));
    }

    /**
     * The server gathers the SDK's own log lines and then starts to require consent. The lines of the time until the yes
     * wait too, and arrive after it, also without a settings answer that would release them. A timed event that is cancelled
     * is quoted only by such lines.
     */
    @Test
    public void giveAll_releasesTheGatheredLogLines() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false).enableManualSessionControl());
        countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
        answerSettings(new ServerConfigBuilder().logGatheringOn("gather", "ewidv", 10));
        answerSettings(new ServerConfigBuilder().logGatheringOn("gather", "ewidv", 10).consentRequired(true));
        settle();
        server.forget();
        countly.events().startEvent("checkout");
        countly.events().cancelEvent("checkout");
        tickTimer();
        checkNothingLeft();

        giveAll();
        check("a line of before the yes arrives", true, waitForLogLine("checkout"));
    }

    /** The crash segmentation of the config goes with the errors of before the yes and with those after it. */
    @Test
    public void giveAll_crashSegmentationOfTheConfigIsKept() throws InterruptedException, JSONException {
        CountlyConfig config = config().enableManualSessionControl();
        config.crashes.setCustomCrashSegmentation(TestUtils.map("season", "spring"));
        start(config);
        countly.crashes().recordHandledException(new IllegalStateException("before"));
        giveAll();
        countly.crashes().recordHandledException(new IllegalStateException("after"));
        settle();

        checkSent("crash", "consent given", "crash");
        check("segmentation before the yes", "{\"season\":\"spring\"}", json(server.first("crash"), "crash").optString("_custom"));
        check("segmentation after the yes", "{\"season\":\"spring\"}", json(server.last("crash"), "crash").optString("_custom"));
    }

    /** With the settings fetch and the health check turned off in the config, a decision sends neither of them. */
    @Test
    public void giveAll_sendsNoFetchAndNoHealthCheckThatAreTurnedOff() throws InterruptedException {
        start(config().disableSDKBehaviorSettingsUpdates().disableHealthCheck());
        checkNothingLeft();

        giveAll();
        checkSent("begin", "consent given");
        checkAsked();
    }

    /**
     * A yes stores what was recorded, so it is not lost when the server can not be reached: the next run sends all of it,
     * the events that were not packed yet included.
     */
    @Test
    public void giveAll_storesWhatWasRecorded() throws InterruptedException {
        server.reachable.set(false);
        start(config());
        visit();
        countly.events().recordEvent("not_packed_yet");
        giveAll();
        check("stored requests", Arrays.asList(visitAnd("consent given")), describe(store().getRequests()));
        endProcess();

        server.reachable.set(true);
        start(config());
        checkSent(visitAnd("consent given", "events[not_packed_yet]"));
    }

    /**
     * A no sends only what a run without consent sends, each once: the settings fetch, the health check, the refused consent
     * state and the location erase. Nothing of the visit is left on the device.
     */
    @Test
    public void removeAll_deletesTheVisitAndSendsOnlyTheRefusal() throws InterruptedException {
        start(config());
        visit();
        countly.events().recordEvent("not_packed_yet");
        countly.userProfile().setProperty("plan", "gold");
        settle();
        checkNothingLeft();

        removeAll();
        countly.events().recordEvent("after_the_no");
        sendRecorded();
        goToBackground();
        settle();

        checkSent("consent refused", "location erased");
        checkAsked("settings", "health check");
        checkConsent(false);
        String device = stored().toString();
        checkNoWordOfTheVisit("stored", device);
        checkNoWord("stored", device, "not_packed_yet", "gold", "after_the_no");
        checkFiles();
    }

    /** AI calls wait like any other event: a yes sends those made before it, and the one that is still open then. */
    @Test
    public void giveAll_sendsTheAiCallsOfBefore() throws InterruptedException, JSONException {
        start(config());
        AiInteractionTimer open = recordAiCalls();
        settle();
        checkNothingLeft();
        checkNoWord("stored", stored().toString(), "_llm_", "gpt-4o");

        giveAll();
        Assert.assertNotNull(open.end(null, AiStatus.SUCCESS));
        sendRecorded();

        List<String> models = new ArrayList<>();
        for (Map<String, String> request : server.queued) {
            for (JSONObject event : request.containsKey("events") ? eventsIn(request) : Collections.<JSONObject>emptyList()) {
                models.add(event.getString("key") + " " + event.getJSONObject("segmentation").getString("model"));
            }
        }
        check("AI events", Arrays.asList("[CLY]_llm_interaction gpt-4o", "[CLY]_llm_interaction_feedback gpt-4o", "[CLY]_llm_interaction gpt-4o-mini"), models);
    }

    /** A no deletes the AI calls made before it, and a call that is still open then is not recorded when it ends. */
    @Test
    public void removeAll_deletesTheAiCalls() throws InterruptedException {
        start(config());
        AiInteractionTimer open = recordAiCalls();
        settle();

        removeAll();
        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        sendRecorded();

        checkSent("consent refused", "location erased");
        checkNoWord("stored", stored().toString(), "_llm_", "gpt-4o");
    }

    /**
     * After a no the features have forgotten the session, the view, the timed event, the breadcrumb, the trace, the location
     * and the unsaved profile change. A later yes is a normal consent change: it begins a session, and nothing of before the
     * no turns up in it.
     */
    @Test
    public void removeAll_theFeaturesForgetWhatTheyHold() throws InterruptedException {
        start(config());
        countly.views().startView("Shop");
        countly.events().startEvent("checkout");
        countly.crashes().addCrashBreadcrumb("opened the shop");
        countly.apm().startTrace("shop_trace");
        countly.location().setLocation("TR", "Izmir", null, null);
        countly.userProfile().setProperty("name", "Ada");
        settle();
        checkNothingLeft();
        removeAll();

        server.forget();
        giveAll();
        checkSent("begin", "consent given");
        check("city of the session", null, server.first("begin").get("city"));

        check("the timed event was forgotten", false, countly.events().endEvent("checkout"));
        countly.views().stopViewWithName("Shop");
        countly.apm().endTrace("shop_trace", null);
        countly.crashes().recordHandledException(new IllegalStateException("late"));
        settle();
        goToBackground();
        checkSent("begin", "consent given", "crash", "end");
        check("breadcrumb", false, String.valueOf(server.first("crash").get("crash")).contains("opened the shop"));
    }

    /** A no deletes unsaved profile changes also when no session runs whose end would save them. */
    @Test
    public void removeAll_deletesUnsavedProfileChangesWithoutASession() throws InterruptedException {
        start(config().enableManualSessionControl());
        countly.userProfile().setProperty("plan", "gold");
        removeAll();
        giveAll();
        countly.events().recordEvent("after_the_yes");
        sendRecorded();
        checkSent("consent refused", "location erased", "consent given", "events[after_the_yes]");
    }

    /** The first events after a no and a later yes do not name the view and the event that the no deleted. */
    @Test
    public void removeAll_laterEventsDoNotNameTheDeletedOnes() throws InterruptedException, JSONException {
        CountlyConfig config = config();
        config.experimental.enablePreviousNameRecording();
        start(config);
        countly.views().startView("Shop");
        countly.events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        removeAll();
        giveAll();

        server.forget();
        countly.views().startView("Home");
        countly.events().recordEvent("opened_home");
        sendRecorded();
        checkSent("events[+Home start, opened_home]");
        checkNoWordOfTheVisit("events", String.valueOf(server.first("events").get("events")));
        for (JSONObject event : eventsIn(server.first("events"))) {
            check("ID of the event before", "", event.optString("peid"));
            check("ID of the view before", "", event.optString("pvid"));
        }
    }

    /** Log lines written while the user was undecided quote what was recorded, so a no deletes them with it. */
    @Test
    public void removeAll_deletesTheGatheredLogLines() throws InterruptedException, JSONException {
        server.settings.set(new ServerConfigBuilder().logGatheringOn("gather", "ewidv", 10).build());
        start(config().enableManualSessionControl());
        countly.events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        removeAll();
        giveAll();

        countly.events().recordEvent("after_the_yes");
        check("a line of after the yes arrives", true, waitForLogLine("after_the_yes"));
        checkNoWord("log lines", server.logLines(), "opened_the_shop");
    }

    /** The screens after a no are not reported after a later yes, also not when the next screen closes them. */
    @Test
    public void removeAll_laterScreensAreNotReported() throws InterruptedException {
        start(config());
        removeAll();
        countly.views().startAutoStoppedView("Shop");
        countly.views().startAutoStoppedView("Basket");
        giveAll();
        countly.views().startAutoStoppedView("Home");
        sendRecorded();
        check("events", Collections.singletonList("+Home start"), server.eventNames());
    }

    /** A trace and a profile change of after a no are not sent with a later yes. */
    @Test
    public void removeAll_laterTracesAndProfileChangesAreNotSent() throws InterruptedException {
        start(config().enableManualSessionControl());
        removeAll();
        countly.apm().startTrace("late_trace");
        countly.userProfile().setProperty("plan", "gold");
        giveAll();
        countly.apm().endTrace("late_trace", null);
        countly.events().recordEvent("after_the_yes");
        sendRecorded();
        checkSent("consent refused", "location erased", "consent given", "events[after_the_yes]");
    }

    /**
     * A no on another thread, as from a cross platform SDK, while the last activity stops: here when its callback has just
     * taken the events out of the event queue to send them. The no comes before or after the whole callback, so nothing of
     * the visit is sent.
     */
    @Test
    public void removeAll_whileTheLastActivityStops() throws InterruptedException {
        AtomicBoolean armed = new AtomicBoolean(false);
        Thread refusal = new Thread(() -> countly.consent().removeConsentAll());
        start(config().setLogListener((message, level) -> {
            if ("[Connection Queue] sendConsentChanges".equals(message) && armed.compareAndSet(true, false)) {
                refusal.start();
                waitForTheEndOf(refusal, 1_000);
            }
        }));
        countly.views().startView("Shop");
        countly.events().recordEvent("opened_the_shop");

        armed.set(true);
        lifecycle.goToBackground();
        countly.dispatchActivityStopped(mock(Activity.class));
        check("the no came in the middle", false, armed.get());
        waitForTheEndOf(refusal, 10_000);
        sendRecorded();
        checkSent("consent refused", "location erased");
        checkAsked("settings", "health check");
    }

    /** A run that ends without a decision leaves nothing: the next one starts undecided, and its yes sends only its own. */
    @Test
    public void newStart_hasNothingOfAnUndecidedRun() throws InterruptedException {
        start(config());
        visit();
        settle();
        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
        endProcess();

        start(config());
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent given");
    }

    /**
     * Stopping an undecided instance stores and sends nothing, and its next init, with the same config, starts undecided
     * again.
     */
    @Test
    public void stop_losesWhatWasRecordedWhileUndecided() throws InterruptedException {
        CountlyConfig config = config();
        start(config);
        visit();
        countly.userProfile().setProperty("plan", "gold");
        countly.stop();
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        countly.init(config);
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent given");
    }

    /**
     * Requests and events that a run with consent stored are sent as usual while the user of this run is undecided, the
     * events under the device ID they belong to. Nothing of this run is among them.
     */
    @Test
    public void earlierRun_itsRequestsAndEventsAreSentWhileUndecided() throws InterruptedException {
        runWithConsentAndNoServer();
        start(config());
        visit();
        settle();

        checkSent(earlierRunAnd());
        checkAsked();
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        check("stored requests", 0, store().getRequests().length);
        checkNoWordOfTheVisit("stored", stored().toString());
    }

    /** The count of remaining requests that goes with each request tells nothing about those that wait in memory. */
    @Test
    public void earlierRun_theRemainingRequestCountLeavesOutWhatWaits() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        visit();
        serverComesBack();
        sendRecorded();

        checkSent(earlierRunAnd());
        check("remaining requests", Arrays.asList("3", "2", "1", "0"), server.allValuesOf("rr"));
    }

    /** A no deletes what this run recorded, not what an earlier run stored with consent. */
    @Test
    public void earlierRun_aNoKeepsItsRequests() throws InterruptedException {
        runWithConsentAndNoServer();
        server.reachable.set(false);
        start(config());
        visit();
        removeAll();
        serverComesBack();
        sendRecorded();

        checkSent(earlierRunAnd("consent refused", "location erased"));
    }

    /**
     * A stored request is on its way while the user says yes: it is sent once, and what was recorded goes behind the rest of
     * the stored requests.
     */
    @Test
    public void earlierRun_aRequestIsOnItsWayDuringTheYes() throws InterruptedException {
        runWithConsentAndNoServer();
        startWithARequestOnItsWay();
        visit();
        countly.consent().giveConsentAll();
        server.release();
        settle();

        checkSent(earlierRunAnd(visitAnd("consent given")));
    }

    /**
     * An activity starts while init runs, as it can when an app starts the SDK on a background thread. Its session and view
     * are recorded before the modules have finished their init: they wait, apart from the events of the earlier run.
     */
    @Test
    public void earlierRun_anActivityStartsWhileInitRuns() throws InterruptedException {
        runWithConsentAndNoServer();
        lifecycle.goToBackground();
        Activity activity = mock(Activity.class);
        CountlyConfig config = config().enableAutomaticViewTracking().setInitialActivity(activity);
        countly = new Countly();
        config.testModuleListener = new ModuleBase(countly, config) {
            @Override void onInitialActivitySeeded(@NonNull Activity seeded) {
                lifecycle.bringToForeground();
                _cly.dispatchActivityStarted(seeded);
            }

            @Override void halt() {
            }
        };
        instances.add(countly.init(config));
        settle();
        checkSent(earlierRunAnd());
        checkAsked();

        server.forget();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent given", "events[+" + activity.getClass().getName() + " start]");
    }

    /**
     * An earlier run ended in offline mode, and this run brings the real device ID: what the earlier run recorded is sent
     * under it at once, its events that were not packed yet included. The settings fetch and the health check that leaving
     * the mode starts wait for the decision.
     */
    @Test
    public void earlierRun_itsOfflineModeEndsWhileUndecided() throws InterruptedException {
        start(consentConfig().giveAllConsents().setDeviceId(null).enableTemporaryDeviceIdMode());
        recordTheEarlierRun();
        endProcess();
        start(config());
        visit();
        settle();

        checkSent(earlierRunAnd());
        checkAsked();
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        check("device ID types", Collections.singletonList("0"), server.valuesOf("t"));

        server.forget();
        giveAll();
        checkSent(visitAnd("consent given"));
        checkAsked("settings", "health check");
    }

    /**
     * The memory holds as many requests as the request queue: when more are recorded, the oldest go and are counted as
     * dropped. After the yes the consent state takes the place of one more, as in a stored queue that is full.
     */
    @Test
    public void limit_theNewestRequestsStay() throws InterruptedException, JSONException {
        start(config().enableManualSessionControl().setMaxRequestQueueSize(5));
        for (int number = 0; number < 12; number++) {
            recordCustomRequest(number);
        }
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("custom 8", "custom 9", "custom 10", "custom 11", "consent given");
        check("dropped requests", 7, healthCheck().getJSONObject("lc").optInt("w310"));
    }

    /** What a yes stores goes behind the stored requests; when they do not fit together, the oldest go. */
    @Test
    public void limit_aYesDropsTheOldestStoredRequests() throws InterruptedException {
        leaveTheDeviceIdOfAnEarlierRun();
        for (int number = 1; number <= 3; number++) {
            store().addRequest("app_key=" + TestUtils.commonAppKey + "&device_id=" + DEVICE_ID + "&timestamp=" + UtilsTime.currentTimestampMs() + "&t=0&dr=1&n=" + number, false);
        }
        server.reachable.set(false);
        start(config().enableManualSessionControl().setMaxRequestQueueSize(5));
        for (int number = 4; number <= 7; number++) {
            recordCustomRequest(number);
        }
        giveAll();
        serverComesBack();
        sendRecorded();

        checkSent("custom 4", "custom 5", "custom 6", "custom 7", "consent given");
    }

    /** A call or a group for single features decides nothing: each is ignored with a warning and its log code. */
    @Test
    public void singleFeatures_callsDecideNothing() throws InterruptedException, JSONException {
        List<String> warnings = new CopyOnWriteArrayList<>();
        start(config().setLogListener((message, level) -> {
            if (level == ModuleLog.LogLevel.Warning && message.startsWith("[ModuleConsent]")) {
                warnings.add(message);
            }
        }));
        visit();
        countly.consent().giveConsent(new String[] { "events" });
        countly.consent().removeConsent(new String[] { "views", "sessions" });
        countly.consent().setConsent(new String[] { "users" }, true);
        countly.consent().createFeatureGroup("activity", new String[] { "sessions", "events", "views" });
        countly.consent().setConsentFeatureGroup("activity", true);
        settle();

        checkNothingLeft();
        checkConsent(false);
        check("warnings", 4, warnings.size());

        giveAll();
        checkSent(visitAnd("consent given"));
        check("ignored calls", 4, healthCheck().getJSONObject("lc").optInt("w402"));
    }

    /** A feature list in the config that leaves a feature out is ignored with its log code: the run starts undecided. */
    @Test
    public void singleFeatures_aListInTheConfigDecidesNothing() throws InterruptedException, JSONException {
        start(config().setConsentEnabled(new String[] { "events", "sessions" }));
        visit();
        settle();
        checkNothingLeft();
        checkConsent(false);

        giveAll();
        checkSent(visitAnd("consent given"));
        check("ignored list", 1, healthCheck().getJSONObject("lc").optInt("w402"));
    }

    /** After a decision, by a call or in the config, a call for single features is ignored as well: it changes nothing. */
    @Test
    public void singleFeatures_callsAreIgnoredAfterTheDecision() throws InterruptedException {
        start(config().enableManualSessionControl());
        giveAll();
        server.forget();
        countly.consent().removeConsent(new String[] { "events" });
        countly.events().recordEvent("still_with_consent");
        sendRecorded();
        checkSent("events[still_with_consent]");
        checkConsent(true);
        check("ignored calls", 1, countedLogCode("w402"));

        removeAll();
        server.forget();
        countly.consent().giveConsent(new String[] { "events" });
        countly.events().recordEvent("without_consent");
        sendRecorded();
        checkNothingLeft();
        checkConsent(false);
        check("ignored calls", 2, countedLogCode("w402"));

        startAgainOnAnEmptyDevice(config().giveAllConsents());
        server.forget();
        countly.consent().removeConsent(new String[] { "events" });
        settle();
        checkNothingLeft();
        checkConsent(true);
        check("ignored calls", 1, countedLogCode("w402"));
    }

    /** What names every feature counts as all, whatever the order: once a group as a yes, once a call as a no. */
    @Test
    public void everyFeature_aGroupOrACallThatNamesThemAllDecides() throws InterruptedException {
        start(config().enableManualSessionControl());
        countly.events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        countly.consent().createFeatureGroup("everything", everyFeatureReversed());
        countly.consent().setConsentFeatureGroup("everything", true);
        sendRecorded();
        checkSent("consent given", "events[opened_the_shop]");
        checkConsent(true);

        startAgainOnAnEmptyDevice(config().enableManualSessionControl());
        countly.events().recordEvent("opened_the_shop");
        settle();
        checkNothingLeft();
        countly.consent().setConsent(everyFeatureReversed(), false);
        sendRecorded();
        checkSent("consent refused", "location erased");
        checkConsent(false);
    }

    /** With a merge the user stays the same: the recorded data stays, and the merge request waits behind it. */
    @Test
    public void deviceIdWithMerge_keepsTheDataAndPutsTheMergeBehindIt() throws InterruptedException {
        start(config());
        visit();
        countly.deviceId().changeWithMerge("ada");
        countly.crashes().recordHandledException(new IllegalStateException("after the merge"));
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnlyAfterAChange("ada", DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent(visitAnd("merge", "crash", "consent given"));
        check("old device ID of the merge", DEVICE_ID, server.first("merge").get("old_device_id"));
        check("device ID before the merge", DEVICE_ID, server.first("trace").get("device_id"));
        check("device ID of the merge", "ada", server.first("merge").get("device_id"));
        check("device ID after the merge", "ada", server.last("crash").get("device_id"));
    }

    /**
     * Without a merge another user comes: what the previous one did while undecided is deleted, and the next one is
     * undecided too. Automatic sessions start for them, and a yes sends only what they did. An event of the previous user
     * that the settings list as a content trigger, once they arrive, asks for no content.
     */
    @Test
    public void deviceIdWithoutMerge_deletesTheDataOfThePreviousUser() throws InterruptedException, JSONException {
        server.settings.set(new ServerConfigBuilder().journeyTriggerEvents(Collections.singleton("opened_the_shop")).build());
        CountlyConfig config = config();
        config.experimental.enablePreviousNameRecording();
        start(config);
        visit();
        countly.events().recordEvent("opened_the_shop");
        countly.events().startEvent("checkout");
        countly.crashes().addCrashBreadcrumb("opened the shop");
        countly.userProfile().setProperty("name", "Ada");
        countly.deviceId().changeWithoutMerge("bob");
        settle();
        checkNothingLeft();
        checkConsent(false);
        checkStored(deviceIdOnlyAfterAChange("bob", DeviceIdType.DEVELOPER_SUPPLIED));

        check("the timed event was forgotten", false, countly.events().endEvent("checkout"));
        countly.views().startView("Home");
        countly.events().recordEvent("opened_home");
        countly.crashes().recordHandledException(new IllegalStateException("of the next user"));
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "crash", "consent given", "events[+Home start, opened_home]");
        checkAsked("settings", "health check");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        checkNoWordOfTheVisit("requests", server.queued.toString());
        check("breadcrumb", false, server.queued.toString().contains("opened the shop"));
        check("content triggers that fired", null, stored().get(MAIN_STORE + "/CONTENT_TRIGGER_GAPS"));
    }

    /**
     * After a yes, here the one of the config, everything of the user is sent as usual when the next one comes, the end of the
     * running view and session included, and under the old device ID. The next user is undecided: nothing about them leaves
     * until their own yes. The settings are fetched for them then, and the health check is not repeated. The star rating
     * counts this run for the next user too.
     */
    @Test
    public void deviceIdWithoutMergeAfterAYes_sendsTheOldUserAndHoldsTheNext() throws InterruptedException, JSONException {
        start(config().giveAllConsents());
        checkConsent(true);
        server.forget();
        countly.views().startView("Shop");
        countly.events().recordEvent("opened_the_shop");
        countly.userProfile().setProperty("name", "Ada");
        countly.deviceId().changeWithoutMerge("bob");
        countly.events().recordEvent("of_bob");
        sendRecorded();

        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));
        check("events of the old user", Arrays.asList("+Shop start", "opened_the_shop", "-Shop"), server.eventNames());
        check("profile change of the old user", 1, Collections.frequency(server.sent(), "user"));
        check("end of the old session", 1, Collections.frequency(server.sent(), "end"));
        checkAsked();
        checkConsent(false);
        checkNoWord("stored", stored().toString(), "of_bob");

        server.forget();
        giveAll();
        sendRecorded();
        checkSent("begin", "events[of_bob]", "consent given");
        checkAsked("settings");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
        check("sessions the star rating counted", 1, countly.ratings().getCurrentVersionsSessionCount());
    }

    /** A no counts for one user only: the next one is undecided, and what they do is recorded and sent with their yes. */
    @Test
    public void deviceIdWithoutMergeAfterANo_theNextUserIsUndecided() throws InterruptedException {
        start(config());
        visit();
        removeAll();
        checkSent("consent refused", "location erased");

        server.forget();
        countly.deviceId().changeWithoutMerge("bob");
        countly.events().recordEvent("of_bob");
        settle();
        checkNothingLeft();
        giveAll();
        sendRecorded();
        checkSent("begin", "consent given", "events[of_bob]");
        checkAsked("settings");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** What a user does after a no is not sent for the next user either. */
    @Test
    public void deviceIdWithoutMergeAfterANo_whatFollowedTheNoIsForgotten() throws InterruptedException {
        start(config());
        removeAll();
        server.forget();
        countly.views().startAutoStoppedView("Shop");
        countly.apm().startTrace("late_trace");
        countly.userProfile().setProperty("plan", "gold");
        countly.deviceId().changeWithoutMerge("bob");
        countly.apm().endTrace("late_trace", null);
        countly.views().startAutoStoppedView("Home");
        settle();
        checkNothingLeft();

        giveAll();
        sendRecorded();
        checkSent("begin", "consent given", "events[+Home start]");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /**
     * An activity starts in the middle of a device ID change without merge after a no, at three moments: before the new ID is
     * set, and before the SDK holds what the next user does. Nothing leaves, and with the yes of the next user one session
     * begins, under their ID.
     */
    @Test
    public void deviceIdWithoutMergeAfterANo_whileAnActivityStarts() throws InterruptedException {
        changeTheUserWhileAnActivityStarts("[ModuleRequestQueue] Calling attemptToSendStoredRequests", 1);
        changeTheUserWhileAnActivityStarts("[DeviceId-int] changeToCustomId", 1);
        changeTheUserWhileAnActivityStarts("[ModuleRequestQueue] Calling attemptToSendStoredRequests", 2);
    }

    /**
     * The content zone of the settings is entered once in a run: after the app has left it, the yes of the next user does not
     * bring it back.
     */
    @Test
    public void deviceIdWithoutMerge_theContentZoneOfTheSettingsIsNotEnteredAgain() throws InterruptedException, JSONException {
        String settings = new ServerConfigBuilder().contentZone(true).build();
        leaveTheDeviceIdOfAnEarlierRun();
        store().setServerConfig(settings);
        server.settings.set(settings);
        start(config().enableManualSessionControl());
        giveAll();
        check("the content zone is on", true, countly.moduleContent.countlyTimer.periodMs > 0);

        countly.contents().exitContentZone();
        countly.deviceId().changeWithoutMerge("bob");
        giveAll();
        check("period of the content timer", 0L, countly.moduleContent.countlyTimer.periodMs);
    }

    /**
     * Entering offline mode while undecided is a change without a merge: the data of the user is deleted, and what follows
     * is held under the placeholder ID. Leaving it gives the held requests the real ID and its type. The settings fetch and
     * the health check that leaving it starts wait for the decision too.
     */
    @Test
    public void offlineMode_enteredAndLeftWhileUndecided() throws InterruptedException, JSONException {
        start(config().enableRemoteConfigAutomaticTriggers());
        visit();
        countly.deviceId().enableTemporaryIdMode();
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnlyAfterAChange(DeviceId.temporaryCountlyDeviceId, DeviceIdType.TEMPORARY_ID));

        countly.crashes().recordHandledException(new IllegalStateException("offline"));
        countly.events().recordEvent("offline_event");
        countly.deviceId().setID("ada");
        countly.events().recordEvent("online_event");
        settle();
        checkNothingLeft();
        check("stored device ID", "ada", stored().get(DEVICE_ID_KEY));

        giveAll();
        sendRecorded();
        check("events", Arrays.asList("offline_event", "online_event"), server.eventNames());
        check("begins", 1, Collections.frequency(server.sent(), "begin"));
        check("crashes", 1, Collections.frequency(server.sent(), "crash"));
        check("merges", 0, Collections.frequency(server.sent(), "merge"));
        check("device IDs", Collections.singletonList("ada"), server.valuesOf("device_id"));
        check("device ID types", Collections.singletonList("0"), server.valuesOf("t"));
        checkAsked("remote config", "settings", "health check");
        checkNoWordOfTheVisit("requests", server.queued.toString());
    }

    /**
     * A yes in offline mode stores what was recorded, but nothing leaves before the mode does. Then everything goes out
     * under the real ID, with one settings fetch and one health check.
     */
    @Test
    public void offlineMode_aYesInItSendsOnceItIsLeft() throws InterruptedException {
        start(config().setDeviceId(null).enableTemporaryDeviceIdMode());
        visit();
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnly(DeviceId.temporaryCountlyDeviceId, DeviceIdType.TEMPORARY_ID));

        giveAll();
        checkNothingLeft();
        check("stored requests", Arrays.asList(visitAnd("consent given")), describe(store().getRequests()));

        countly.deviceId().changeWithoutMerge("ada");
        settle();
        checkSent(visitAnd("consent given"));
        checkAsked("settings", "health check");
        check("device IDs", Collections.singletonList("ada"), server.valuesOf("device_id"));
        check("device ID types", Collections.singletonList("0"), server.valuesOf("t"));
    }

    /**
     * Entering offline mode after a yes takes the decision away: once the mode is left, what was recorded with consent goes
     * out under the old ID, and what was recorded in the mode waits for the next yes.
     */
    @Test
    public void offlineMode_enteredAfterAYesStartsUndecided() throws InterruptedException {
        start(config());
        giveAll();
        server.forget();
        countly.events().recordEvent("with_consent");
        countly.deviceId().enableTemporaryIdMode();
        countly.events().recordEvent("offline_event");
        checkConsent(false);
        countly.deviceId().changeWithoutMerge("bob");
        settle();
        check("events", Collections.singletonList("with_consent"), server.eventNames());
        check("ends", 1, Collections.frequency(server.sent(), "end"));
        check("device IDs", Collections.singletonList(DEVICE_ID), server.valuesOf("device_id"));

        server.forget();
        giveAll();
        sendRecorded();
        check("events", Collections.singletonList("offline_event"), server.eventNames());
        check("begins", 1, Collections.frequency(server.sent(), "begin"));
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /**
     * The server starts to require consent during a run: what was recorded before goes out as usual, and from then on the
     * user is undecided. The session, the view and the timed event go on, and neither a consent state nor a location erase is
     * sent. The yes sends the rest, without a second settings fetch or health check, as none was held back, and the star
     * rating does not count the session of this run again.
     */
    @Test
    public void serverRequiresConsent_theRunGoesOnUndecided() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        checkSent("begin");
        checkAsked("settings", "health check");
        countly.events().startEvent("checkout");
        countly.events().recordEvent("before");
        countly.views().startView("Shop");

        server.forget();
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        checkSent("events[before, +Shop start]");
        checkConsent(false);
        check("push consent", false, stored().get(PUSH_CONSENT_KEY));

        server.forget();
        countly.events().recordEvent("after");
        check("the timed event was running", true, countly.events().endEvent("checkout"));
        countly.requestQueue().attemptToSendStoredRequests();
        settle();
        checkNothingLeft();
        checkNoWord("stored", stored().toString(), "after", "checkout");

        giveAll();
        goToBackground();
        sendRecorded();
        checkSent("events[checkout, after]", "consent given", "end", "events[-Shop]");
        checkAsked();
        check("sessions the star rating counted", 1, countly.ratings().getCurrentVersionsSessionCount());
    }

    /** A profile change that was not saved yet when the server starts to require consent goes out as usual. */
    @Test
    public void serverRequiresConsent_aPendingProfileChangeIsSent() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        server.forget();
        countly.userProfile().setProperty("name", "Ada");
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        checkSent("user");
        check("name of the user", "Ada", json(server.first("user"), "user_details").optString("name"));

        countly.userProfile().setProperty("name", "Eve");
        countly.userProfile().save();
        settle();
        checkSent("user");
        checkNoWord("stored", stored().toString(), "Eve");
    }

    /**
     * A no after the server started to require consent: the refused consent state and the location erase go out, once each,
     * and nothing else. The session of before is forgotten, so no end follows.
     */
    @Test
    public void serverRequiresConsent_aNoSendsOnlyTheRefusal() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        server.forget();
        countly.events().recordEvent("after");
        settle();
        checkNothingLeft();

        removeAll();
        goToBackground();
        sendRecorded();
        checkSent("consent refused", "location erased");
        checkAsked();
    }

    /** A requirement of the server that an earlier run stored counts from the start: the run begins undecided. */
    @Test
    public void serverRequiresConsent_storedByAnEarlierRun() throws InterruptedException, JSONException {
        leaveTheDeviceIdOfAnEarlierRun();
        store().setServerConfig(new ServerConfigBuilder().consentRequired(true).build());
        start(config().setRequiresConsent(false));
        visit();
        settle();
        checkNothingLeft();
        Map<String, Object> allowed = deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED);
        allowed.put(SETTINGS_KEY, stored().get(SETTINGS_KEY));
        checkStored(allowed);

        giveAll();
        checkSent(visitAnd("consent given"));
        checkAsked("settings", "health check");
    }

    /** A yes while consent is not required is ignored and not remembered: once it is required, the user is undecided. */
    @Test
    public void serverRequiresConsent_aYesOfBeforeDoesNotCount() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        giveAll();
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        server.forget();
        countly.events().recordEvent("after");
        sendRecorded();
        checkNothingLeft();
        checkConsent(false);

        giveAll();
        sendRecorded();
        check("events", Collections.singletonList("after"), server.eventNames());
        checkConsent(true);
    }

    /**
     * The config gives all consents while none is required, and the server requires them later: the user has decided, so the
     * SDK does what it does without the option.
     */
    @Test
    public void serverRequiresConsent_afterTheConfigGaveItTheOptionChangesNothing() throws InterruptedException, JSONException {
        List<List<String>> runs = new ArrayList<>();
        for (CountlyConfig config : Arrays.asList(consentConfig(), config())) {
            server.answersSettings.set(false);
            startAgainOnAnEmptyDevice(config.setRequiresConsent(false).giveAllConsents());
            visit();
            answerSettings(new ServerConfigBuilder().consentRequired(true));
            countly.events().recordEvent("after");
            sendRecorded();
            List<String> run = server.sent();
            run.addAll(stored().keySet());
            runs.add(run);
        }
        check("run with the option", runs.get(0), runs.get(1));
    }

    /**
     * The server lifts the requirement after the user has decided, and requires consent again later: the decision stays, so
     * the SDK does what it does without the option.
     */
    @Test
    public void serverRequiresConsentAgain_theDecisionStays() throws InterruptedException, JSONException {
        for (boolean given : new boolean[] { true, false }) {
            List<List<String>> runs = new ArrayList<>();
            for (CountlyConfig config : Arrays.asList(consentConfig(), config())) {
                server.answersSettings.set(true);
                startAgainOnAnEmptyDevice(config);
                countly.consent().setConsent(everyFeatureReversed(), given);
                settle();
                server.forget();
                server.answersSettings.set(false);
                countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
                countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
                answerSettings(new ServerConfigBuilder().consentRequired(false));
                countly.events().recordEvent("while_not_required");
                answerSettings(new ServerConfigBuilder());
                countly.events().recordEvent("while_required_again");
                checkConsent(given);
                sendRecorded();
                runs.add(server.sent());
            }
            check("run with the option, consent given: " + given, runs.get(0), runs.get(1));
        }
    }

    /** The features that need the server react to the requirement as to a refusal: a content zone that is on ends. */
    @Test
    public void serverRequiresConsent_theContentZoneEnds() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        countly.moduleContent.CONTENT_START_DELAY_MS = 0;
        countly.contents().enterContentZone();
        check("the content is asked for", true, waitUntil(() -> server.asked().contains("content")));

        server.forget();
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        check("period of the content timer", 0L, countly.moduleContent.countlyTimer.periodMs);
        checkNothingLeft();
    }

    /** The settings answer that starts the requirement also arms a connection test: it opens no connection while undecided. */
    @Test
    public void serverRequiresConsent_noConnectionTestWhileUndecided() throws InterruptedException, JSONException {
        List<String> probes = new CopyOnWriteArrayList<>();
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        countly.moduleConnectionTest.transport = (url, formBody, timeoutMs, processor) -> {
            probes.add(url);
            ModuleConnectionTest.ProbeOutcome outcome = new ModuleConnectionTest.ProbeOutcome();
            outcome.status = HttpURLConnection.HTTP_OK;
            return outcome;
        };
        server.forget();
        answerSettings(new ServerConfigBuilder().consentRequired(true).topLevelKey("ct", 1));
        check("the test has ended", true, waitUntil(() -> !countly.moduleConnectionTest.batteryRunning.get()));
        settle();

        check("probes", Collections.emptyList(), probes);
        checkNothingLeft();
    }

    /**
     * A settings answer that was on its way when the user became undecided is applied and stored as usual: its queue size
     * limits what waits in memory from then on.
     */
    @Test
    public void settingsAnswer_onItsWayIsAppliedWhileUndecided() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false).enableManualSessionControl());
        countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        server.forget();
        answerSettings(new ServerConfigBuilder().consentRequired(true).requestQueueSize(3));
        check("stored size", 3, new JSONObject(String.valueOf(stored().get(SETTINGS_KEY))).getJSONObject("c").optInt("rqs"));
        for (int number = 0; number < 6; number++) {
            recordCustomRequest(number);
        }
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("custom 4", "custom 5", "consent given");
    }

    /** A settings fetch that becomes due while the user is undecided waits, and goes out once with the decision. */
    @Test
    public void settingsFetch_dueWhileUndecidedWaitsForTheDecision() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().setRequiresConsent(false));
        answerSettings(new ServerConfigBuilder().consentRequired(true));
        server.answersSettings.set(true);
        server.forget();
        countly.moduleConfiguration.lastServerConfigFetchTimestamp -= TimeUnit.HOURS.toMillis(5);
        goToBackground();
        comeToForeground(null);
        settle();
        checkNothingLeft();

        giveAll();
        checkAsked("settings");
    }

    /**
     * The server lifts the requirement while the user is undecided, in an answer that was on its way: what was recorded is
     * stored and sent at once, the waiting features start, and the settings of this user are fetched. No consent state is
     * sent, as none is required.
     */
    @Test
    public void serverLiftsTheRequirement_whatWaitsIsSent() throws InterruptedException, JSONException {
        server.answersSettings.set(false);
        start(config().enableRemoteConfigAutomaticTriggers());
        giveAll();
        countly.deviceId().changeWithoutMerge("bob");
        settle();
        server.forget();
        countly.crashes().recordHandledException(new IllegalStateException("of the next user"));
        countly.events().recordEvent("of_bob");
        settle();
        checkNothingLeft();

        answerSettings(new ServerConfigBuilder().consentRequired(false));
        checkSent("begin", "crash");
        checkAsked("remote config", "settings");
        sendRecorded();
        checkSent("begin", "crash", "events[of_bob]");
        checkConsent(true);
        check("push consent", true, stored().get(PUSH_CONSENT_KEY));
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /**
     * A crash before the decision ends the app, so it is lost: it leaves no key and no file, not even a count, and the
     * handler of before the SDK still gets it. The next run knows nothing of it.
     */
    @Test
    public void crash_beforeTheDecisionLeavesNothing() throws InterruptedException, JSONException {
        Thread.UncaughtExceptionHandler handlerOfTheProcess = Thread.getDefaultUncaughtExceptionHandler();
        List<Throwable> passedOn = new ArrayList<>();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> passedOn.add(throwable));
        try {
            start(TestUtils.withCrashReporting(config()));
            visit();
            Throwable crash = new IllegalStateException("crashed");
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), crash);
            settle();
            check("crash the next handler got", Collections.singletonList(crash), passedOn);
            checkNothingLeft();
            checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));
            endProcess();
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handlerOfTheProcess);
        }

        start(config());
        giveAll();
        checkSent("begin", "consent given");
        check("counted crashes", "{}", String.valueOf(healthCheck().opt("fu")));
    }

    /** An unhandled exception that the app reports itself waits in memory like everything else, and is sent with a yes. */
    @Test
    public void crash_reportedByTheAppWaitsInMemory() throws InterruptedException, JSONException {
        start(config().enableManualSessionControl());
        countly.crashes().recordUnhandledException(new IllegalStateException("broken_shop"));
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        checkSent("crash", "consent given");
        check("the crash was not fatal", false, json(server.first("crash"), "crash").optBoolean("_nonfatal", true));
    }

    /** A native crash dump of an earlier run stays in its folder while the user is undecided, and is sent with a yes. */
    @Test
    public void nativeCrashDump_waitsAndIsSentWithAYes() throws InterruptedException, IOException, JSONException {
        File dump = createNativeCrashDump("native dump");
        start(config().enableManualSessionControl());
        check("the dump waits", true, dump.exists());
        checkNothingLeft();

        giveAll();
        checkSent("crash", "consent given");
        String expected = Base64.encodeToString("native dump".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        check("dump in the request", expected, json(server.first("crash"), "crash").optString("_error"));
        check("the dump is still there", false, dump.exists());
    }

    /** A no deletes a waiting native crash dump unsent. */
    @Test
    public void nativeCrashDump_isDeletedWithANo() throws InterruptedException, IOException {
        File dump = createNativeCrashDump("native dump");
        start(config().enableManualSessionControl());
        check("the dump waits", true, dump.exists());

        removeAll();
        checkSent("consent refused", "location erased");
        check("the dump is still there", false, dump.exists());
    }

    /** When another user comes, a waiting native crash dump is deleted unsent, also when that user says yes. */
    @Test
    public void nativeCrashDump_isDeletedWhenTheUserChanges() throws InterruptedException, IOException {
        File dump = createNativeCrashDump("native dump");
        start(config().enableManualSessionControl());
        check("the dump waits", true, dump.exists());

        countly.deviceId().changeWithoutMerge("bob");
        check("the dump is still there", false, dump.exists());
        giveAll();
        checkSent("consent given");
    }

    /** A click on a push message from before init waits in its cache while the user is undecided, and is recorded with a yes. */
    @Test
    public void pushClick_waitsAndIsRecordedWithAYes() throws InterruptedException, JSONException {
        CountlyStore.cachePushData("message_id", "2", TestUtils.getContext());
        start(config().enableManualSessionControl());
        checkNothingLeft();
        checkCachedPushClick("message_id", "2");

        giveAll();
        checkSent("events[[CLY]_push_action]", "consent given");
        JSONObject segmentation = eventsIn(server.first("events")).get(0).getJSONObject("segmentation");
        check("message of the click", "message_id", segmentation.getString("i"));
        check("button of the click", "2", segmentation.getString("b"));
        checkCachedPushClick(null, null);
    }

    /** A no clears a waiting click on a push message. */
    @Test
    public void pushClick_isClearedWithANo() throws InterruptedException {
        CountlyStore.cachePushData("message_id", "2", TestUtils.getContext());
        start(config().enableManualSessionControl());
        checkCachedPushClick("message_id", "2");

        removeAll();
        sendRecorded();
        checkSent("consent refused", "location erased");
        checkCachedPushClick(null, null);
    }

    /** When another user comes, a waiting click on a push message is cleared, also when that user says yes. */
    @Test
    public void pushClick_isClearedWhenTheUserChanges() throws InterruptedException {
        CountlyStore.cachePushData("message_id", "2", TestUtils.getContext());
        start(config().enableManualSessionControl());
        checkCachedPushClick("message_id", "2");

        countly.deviceId().changeWithoutMerge("bob");
        checkCachedPushClick(null, null);
        giveAll();
        sendRecorded();
        checkSent("consent given");
    }

    /** "flushQueues" also empties what waits in memory: a later yes sends only what was recorded after it. */
    @Test
    public void flushQueues_emptiesWhatWaits() throws InterruptedException {
        start(config());
        visit();
        countly.events().recordEvent("not_packed_yet");
        countly.requestQueue().flushQueues();
        countly.events().recordEvent("after_the_flush");
        settle();
        checkNothingLeft();

        giveAll();
        sendRecorded();
        checkSent("consent given", "events[after_the_flush]");
    }

    /**
     * Changing the app key while undecided closes the session under the old key and begins one under the new key, all of it
     * held. Each request keeps the key it was recorded with, and the consent state, the settings fetch and the health check
     * go once, to the new app.
     */
    @Test
    public void changeAppKey_whatWaitsKeepsItsKey() throws InterruptedException {
        start(config());
        countly.events().recordEvent("of_the_old_app");
        countly.requestQueue().changeAppKey(NEW_APP_KEY);
        settle();
        checkNothingLeft();
        checkStored(deviceIdOnlyAfterAChange(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        String oldKey = TestUtils.commonAppKey;
        checkSent("begin", "events[of_the_old_app]", "end", "begin", "consent given");
        check("app keys", Arrays.asList(oldKey, oldKey, oldKey, NEW_APP_KEY, NEW_APP_KEY), server.allValuesOf("app_key"));
        checkAsked("settings", "health check");
    }

    /**
     * "overwriteAppKeys" while a stored request of an earlier run is on its way: that one is not sent again under the new
     * key, the other stored ones and the ones in memory get it.
     */
    @Test
    public void overwriteAppKeys_whileAStoredRequestIsOnItsWay() throws InterruptedException {
        runWithConsentAndNoServer();
        startWithARequestOnItsWay();
        countly.events().recordEvent("of_the_old_app");
        countly.requestQueue().changeAppKey(NEW_APP_KEY);
        countly.requestQueue().overwriteAppKeys();
        server.release();
        settle();
        checkSent(earlierRunAnd());
        check("app keys", Arrays.asList(TestUtils.commonAppKey, NEW_APP_KEY, NEW_APP_KEY, NEW_APP_KEY), server.allValuesOf("app_key"));

        server.forget();
        giveAll();
        checkSent("begin", "events[of_the_old_app]", "end", "begin", "consent given");
        check("app keys", Collections.singletonList(NEW_APP_KEY), server.valuesOf("app_key"));
    }

    /** "eraseWrongAppKeyRequests" removes the requests of another app from what waits in memory too. */
    @Test
    public void eraseWrongAppKeyRequests_removesFromWhatWaits() throws InterruptedException {
        start(config());
        countly.events().recordEvent("of_the_old_app");
        countly.requestQueue().changeAppKey(NEW_APP_KEY);
        countly.requestQueue().eraseWrongAppKeyRequests();
        settle();
        checkNothingLeft();

        giveAll();
        checkSent("begin", "consent given");
        check("app keys", Collections.singletonList(NEW_APP_KEY), server.valuesOf("app_key"));
    }

    /** Changing the server URL while undecided sends nothing: a yes sends everything to the new server, each once. */
    @Test
    public void changeServerUrl_sendsNothingBeforeTheDecision() throws InterruptedException {
        String newUrl = "http://127.0.0.1:2";
        start(config());
        visit();
        countly.requestQueue().changeServerUrl(newUrl);
        settle();
        checkNothingLeft();

        giveAll();
        checkSent(visitAnd("consent given"));
        checkAsked("settings", "health check");
        check("servers", Collections.singletonList(newUrl), server.valuesOf(FakeServer.SERVER));
    }

    /**
     * With explicit storage mode, the call that writes the caches writes nothing of an undecided user. After a yes the
     * recorded data is written as that mode does it: with the next call, and not before.
     */
    @Test
    public void explicitStorageMode_writesWhatWasRecordedOnlyAfterAYes() throws InterruptedException {
        server.reachable.set(false);
        start(config().enableExplicitStorageMode());
        visit();
        countly.crashes().recordUnhandledException(new IllegalStateException("broken_shop"));
        writeCaches();
        settle();
        checkStored(deviceIdOnly(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED));

        giveAll();
        check("written before the call", Collections.emptyList(), describe(store().getRequests()));
        writeCaches();
        check("written with the call", Arrays.asList(visitAnd("crash", "consent given")), describe(store().getRequests()));
    }

    /** With explicit storage mode, nothing of the visit is written after a no either. */
    @Test
    public void explicitStorageMode_writesNothingOfTheVisitAfterANo() throws InterruptedException {
        start(config().enableExplicitStorageMode());
        visit();
        settle();
        checkNothingLeft();

        removeAll();
        writeCaches();
        checkSent("consent refused", "location erased");
        checkNoWordOfTheVisit("stored", stored().toString());
    }

    /**
     * The health check that follows a decision reports no calls of the time before it, as they were made without a consent,
     * but the ignored consent call of that time. Calls after a yes are counted again.
     */
    @Test
    public void healthCheck_reportsNoCallsOfTheUndecidedTime() throws InterruptedException, JSONException {
        start(config());
        visit();
        countly.sessions().beginSession();
        countly.crashes().addCrashBreadcrumb("opened the shop");
        countly.consent().giveConsent(new String[] { "events" });
        settle();
        checkNothingLeft();

        giveAll();
        check("counted calls", "{}", String.valueOf(healthCheck().opt("fu")));
        check("log codes", "{\"w402\":1}", String.valueOf(healthCheck().opt("lc")));

        countly.events().recordEvent("with_consent");
        check("calls counted after the yes", "{events={record=1}}", String.valueOf(((HealthCheckCounter) countly.config_.healthTracker).methodUsage));
    }

    /** Each instance has its own user: one that is undecided holds its data while the other one's yes and no go through. */
    @Test
    public void twoInstances_eachHasItsOwnDecision() throws InterruptedException {
        FakeServer secondServer = new FakeServer();
        start(config());
        Countly second = Countly.instance(SECOND_INSTANCE).init(config(secondServer));
        instances.add(second);
        visit();
        second.events().recordEvent("of_the_second");
        settle(second, secondServer);
        settle();
        checkNothingLeft();
        check("requests of the second", Collections.emptyList(), secondServer.sent());

        giveAll();
        settle(second, secondServer);
        checkSent(visitAnd("consent given"));
        check("requests of the second", Collections.emptyList(), secondServer.sent());
        check("consent of the second", false, second.consent().getConsent("events"));

        second.consent().removeConsentAll();
        settle(second, secondServer);
        check("requests of the second", Arrays.asList("consent refused", "location erased"), secondServer.sent());
        checkConsent(true);
    }

    /** Checks one value. */
    private static void check(@NonNull String what, @Nullable Object expected, @Nullable Object actual) {
        Assert.assertEquals(what, expected, actual);
    }

    /** Checks the requests of the request queue that arrived since the server last forgot them, in their order. */
    private void checkSent(@NonNull String... expected) {
        check("requests of the queue", Arrays.asList(expected), server.sent());
    }

    /** Checks the direct requests that arrived since the server last forgot them, in any order. */
    private void checkAsked(@NonNull String... expected) {
        List<String> sorted = new ArrayList<>(Arrays.asList(expected));
        List<String> asked = server.asked();
        Collections.sort(sorted);
        Collections.sort(asked);
        check("direct requests", sorted, asked);
    }

    /** Checks that nothing arrived since the server last forgot its requests, through none of the two doors. */
    private void checkNothingLeft() {
        checkSent();
        checkAsked();
    }

    /** Checks every key and value the SDK has stored, and that it left no file. */
    private void checkStored(@NonNull Map<String, Object> allowed) {
        Map<String, Object> stored = stored();
        Set<String> keys = new TreeSet<>(stored.keySet());
        keys.addAll(allowed.keySet());
        for (String key : keys) {
            check("stored " + key, allowed.get(key), stored.get(key));
        }
        checkFiles();
    }

    /** Checks that the app has the same files as before the test, besides the preferences. */
    private void checkFiles() {
        check("files", filesBefore, files());
    }

    /** Checks the click on a push message that waits for the SDK, null for none. */
    private void checkCachedPushClick(@Nullable String messageId, @Nullable String button) {
        check("message of the cached click", messageId, stored().get(PUSH_STORE + "/PUSH_ACTION_ID"));
        check("button of the cached click", button, stored().get(PUSH_STORE + "/PUSH_ACTION_INDEX"));
    }

    /** Checks what an app is told about the consent of each feature. */
    private void checkConsent(boolean given) {
        for (String feature : ModuleConsentTests.usedFeatureNames) {
            check("consent of " + feature, given, countly.consent().getConsent(feature));
        }
    }

    /** Checks that a text has nothing of what {@link #visit()} records. */
    private void checkNoWordOfTheVisit(@NonNull String where, @NonNull String text) {
        checkNoWord(where, text, WORDS_OF_THE_VISIT);
    }

    /** Checks that a text has none of the words. */
    private void checkNoWord(@NonNull String where, @NonNull String text, @NonNull String... words) {
        for (String word : words) {
            check(where + " has \"" + word + "\"", false, text.contains(word));
        }
    }

    /** Checks that a time is after the first and before the last. */
    private void checkBetween(@NonNull String what, long first, long time, long last) {
        check(what + ", " + first + " < " + time + " < " + last, true, first < time && time < last);
    }

    /**
     * Checks that the requests that arrived, and their events, have the times of their recording: each one later than the
     * one before it, all but the consent state from before the decision.
     */
    private void checkTimes(long startedAt, long decidedAt) throws JSONException {
        long before = startedAt;
        for (Map<String, String> request : server.queued) {
            long time = Long.parseLong(request.get("timestamp"));
            if ("consent given".equals(FakeServer.describe(request))) {
                checkBetween("time of the consent state", decidedAt, time, Long.MAX_VALUE);
                continue;
            }
            checkBetween("time of " + FakeServer.describe(request), before, time, decidedAt);
            for (JSONObject event : eventsIn(request)) {
                checkBetween("time of the event " + event.getString("key"), before, event.getLong("timestamp"), time);
            }
            before = time;
        }
    }

    /** A config that requires consent, with the fake server at both doors. */
    private CountlyConfig consentConfig(@NonNull FakeServer at) {
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), TestUtils.commonAppKey, SERVER_URL)
            .setDeviceId(DEVICE_ID)
            .setRequiresConsent(true)
            .setTrackOrientationChanges(false)
            .setFailedRequestCooldown(1)
            .setLoggingEnabled(true)
            .setMetricProvider(new MockedMetricProvider())
            .setConnectionFactory(at);
        config.immediateRequestGenerator = at;
        config.lifecycleObserver = lifecycle;
        return config;
    }

    /** A config that requires consent, without the option. */
    private CountlyConfig consentConfig() {
        return consentConfig(server);
    }

    /** A config that requires consent, with the option. */
    private CountlyConfig config(@NonNull FakeServer at) {
        return consentConfig(at).enableTempConsentMode();
    }

    /** A config that requires consent, with the option. */
    private CountlyConfig config() {
        return config(server);
    }

    /** The names of all features, in another order than the SDK has them. */
    private static String[] everyFeatureReversed() {
        List<String> features = new ArrayList<>(Arrays.asList(ModuleConsentTests.usedFeatureNames));
        Collections.reverse(features);
        return features.toArray(new String[0]);
    }

    /** Starts a new instance and waits until it has done what it does at init. */
    private void start(@NonNull CountlyConfig config) throws InterruptedException {
        countly = new Countly().init(config);
        instances.add(countly);
        settle();
    }

    /** Ends the run of before, if there was one, erases the device and starts a new instance. */
    private void startAgainOnAnEmptyDevice(@NonNull CountlyConfig config) throws InterruptedException {
        if (countly != null) {
            countly.halt();
        }
        clearDevice();
        server.forget();
        lifecycle.bringToForeground();
        start(config);
    }

    /** Ends the process of the run: its memory is gone, and the next run finds what the device has stored. */
    private void endProcess() {
        Map<String, Map<String, ?>> device = new HashMap<>();
        for (String file : Arrays.asList(MAIN_STORE, PUSH_STORE, GENERATED_ID_STORE)) {
            device.put(file, new HashMap<>(preferences(file).getAll()));
        }
        countly.halt();
        for (Map.Entry<String, Map<String, ?>> file : device.entrySet()) {
            SharedPreferences.Editor editor = preferences(file.getKey()).edit();
            for (Map.Entry<String, ?> entry : file.getValue().entrySet()) {
                if (entry.getValue() instanceof Boolean) {
                    editor.putBoolean(entry.getKey(), (Boolean) entry.getValue());
                } else if (entry.getValue() instanceof Integer) {
                    editor.putInt(entry.getKey(), (Integer) entry.getValue());
                } else {
                    editor.putString(entry.getKey(), (String) entry.getValue());
                }
            }
            editor.commit();
        }
    }

    /** A run with consent that never reaches the server: the device keeps what {@link #recordTheEarlierRun()} records. */
    private void runWithConsentAndNoServer() throws InterruptedException {
        server.reachable.set(false);
        start(consentConfig().giveAllConsents());
        recordTheEarlierRun();
        endProcess();
        server.reachable.set(true);
    }

    /** Leaves what every run leaves on the device: the storage version, so that nothing is migrated, and the device ID. */
    private static void leaveTheDeviceIdOfAnEarlierRun() {
        store().setDataSchemaVersion(MigrationHelper.DATA_SCHEMA_VERSIONS);
        store().setDeviceIDAndType(DEVICE_ID, DeviceIdType.DEVELOPER_SUPPLIED.toString());
    }

    /** Records an error, which is a request of its own, and an event that the end of the process leaves in the event queue. */
    private void recordTheEarlierRun() throws InterruptedException {
        countly.events().recordEvent("of_the_earlier_run");
        countly.crashes().recordHandledException(new IllegalStateException("of the earlier run"));
        settle();
    }

    /** The requests the next run has to send for an earlier run with consent, and the ones that follow. */
    private static String[] earlierRunAnd(@NonNull String... more) {
        List<String> requests = new ArrayList<>(Arrays.asList("consent given", "begin", "crash", "events[of_the_earlier_run]"));
        requests.addAll(Arrays.asList(more));
        return requests.toArray(new String[0]);
    }

    /** Starts a new instance and returns while the first request it sends is on its way, until {@link FakeServer#release()}. */
    private void startWithARequestOnItsWay() throws InterruptedException {
        server.hold();
        countly = new Countly().init(config());
        instances.add(countly);
        check("a request is on its way", true, waitUntil(() -> server.queued.size() == 1));
    }

    /** What an app records in a visit, one of each kind that a server gets as a request of its own. */
    private void visit() {
        countly.views().startView("Shop");
        countly.events().recordEvent("opened_the_shop");
        countly.userProfile().setProperty("name", "Ada");
        countly.userProfile().save();
        countly.crashes().recordHandledException(new IllegalStateException("broken_shop"));
        countly.location().setLocation("TR", "Izmir", null, null);
        countly.apm().startTrace("shop_trace");
        countly.apm().endTrace("shop_trace", null);
    }

    /** The AI call that is open when the user says no stays out of a later yes as well. */
    @Test
    public void removeAll_dropsTheOpenAiCall_forALaterYesToo() throws InterruptedException {
        start(config());
        AiInteractionTimer open = recordAiCalls();
        settle();

        removeAll();
        giveAll();
        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        sendRecorded();

        checkNoWord("stored", stored().toString(), "_llm_", "gpt-4o");
        checkNoWord("sent", server.queued.toString(), "_llm_", "gpt-4o");
    }

    /**
     * Records a model call and its rating, and starts another call.
     *
     * @return the timer of the call that is still open
     */
    private AiInteractionTimer recordAiCalls() {
        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setStatus(AiStatus.SUCCESS));
        Assert.assertNotNull(info);
        countly.ai().recordFeedback(info, AiRating.THUMBS_UP);
        return countly.ai().startInteraction("gpt-4o-mini", null);
    }

    /** The requests, the counted calls and log codes, and the stored keys of a run with a visit, for a comparison of two runs. */
    private List<String> outcomeOf(@NonNull CountlyConfig config) throws InterruptedException {
        startAgainOnAnEmptyDevice(config);
        visit();
        countly.events().recordEvent("not_packed_yet");
        settle();
        goToBackground();
        List<String> outcome = server.sent();
        for (Map<String, String> request : server.queued) {
            outcome.add(namesIn(request).toString());
        }
        outcome.addAll(server.asked());
        for (Map<String, String> request : server.direct) {
            outcome.add(String.valueOf(request.get("hc")));
        }
        outcome.addAll(stored().keySet());
        return outcome;
    }

    /** The parameter names of a request, for a comparison of two runs: only a session of a second or more has a duration. */
    private static Set<String> namesIn(@NonNull Map<String, String> request) {
        Set<String> names = new TreeSet<>(request.keySet());
        names.remove("session_duration");
        return names;
    }

    /** The requests of a device ID change without merge, with two running views, a trace and an unsaved profile change. */
    private List<String> outcomeOfAUserChange() throws InterruptedException {
        comeToForeground(null);
        server.forget();
        countly.views().startView("Basket");
        countly.apm().startTrace("basket_trace");
        countly.events().recordEvent("last_words");
        countly.userProfile().setProperty("plan", "gold");
        countly.deviceId().changeWithoutMerge("bob");
        countly.apm().endTrace("basket_trace", null);
        countly.events().recordEvent("of_bob");
        sendRecorded();
        goToBackground();
        List<String> outcome = server.sent();
        //both views end at the change, and the order of their ends differs from run to run
        Collections.replaceAll(outcome, "events[-Basket, -Shop]", "events[-Shop, -Basket]");
        for (Map<String, String> request : server.queued) {
            outcome.add(request.get("device_id") + namesIn(request));
        }
        outcome.addAll(server.asked());
        outcome.addAll(stored().keySet());
        return outcome;
    }

    /** The requests of {@link #visit()} and the ones that follow. */
    private static String[] visitAnd(@NonNull String... more) {
        List<String> requests = new ArrayList<>(Arrays.asList(VISIT));
        requests.addAll(Arrays.asList(more));
        return requests.toArray(new String[0]);
    }

    /** Calls each feature that needs an answer of the server once, and returns those that told the app that they refuse. */
    private List<String> useFeaturesOfTheServer() throws InterruptedException {
        List<String> refused = new CopyOnWriteArrayList<>();
        countly.remoteConfig().downloadAllKeys((result, error, fullUpdate, values) -> {
            if (result == RequestResult.Error) {
                refused.add("remote config");
            }
        });
        countly.feedback().getAvailableFeedbackWidgets((widgets, error) -> {
            if (error != null) {
                refused.add("feedback");
            }
        });
        countly.remoteConfig().enrollIntoABTestsForKeys(new String[] { "color" });
        countly.contents().previewContent("content_id");
        countly.ratings().recordRatingWidgetWithID("widget_id", 5, null, null, false);
        countly.onRegistrationId("push_token", Countly.CountlyMessagingProvider.FCM);
        settle();
        return refused;
    }

    /** Queues a request of the app itself, which arrives as "custom" with the number. */
    private void recordCustomRequest(int number) {
        Map<String, String> request = new HashMap<>();
        request.put("n", String.valueOf(number));
        countly.requestQueue().addDirectRequest(request);
    }

    /** Gives the consent for all features and waits until the SDK has done what follows. */
    private void giveAll() throws InterruptedException {
        countly.consent().giveConsentAll();
        settle();
    }

    /** Removes the consent for all features and waits until the SDK has done what follows. */
    private void removeAll() throws InterruptedException {
        countly.consent().removeConsentAll();
        settle();
    }

    /** Packs the recorded events and sends the request queue, as the update timer does, and waits for the end of it. */
    private void sendRecorded() throws InterruptedException {
        settle();
        countly.requestQueue().attemptToSendStoredRequests();
        settle();
    }

    /** Makes the server reachable again and waits until the cool-down after the failed request ended and the queue was sent. */
    private void serverComesBack() throws InterruptedException {
        server.reachable.set(true);
        Assert.assertTrue("the queue was not sent", waitUntil(() -> countly.countlyStore.getRequests().length == 0));
    }

    /** Takes the app to the background. */
    private void goToBackground() throws InterruptedException {
        lifecycle.goToBackground();
        countly.onStop();
        settle();
    }

    /** Brings the app to the foreground with the given activity. */
    private void comeToForeground(@Nullable Activity activity) throws InterruptedException {
        lifecycle.bringToForeground();
        countly.onStart(activity);
        settle();
    }

    /** Lets the update timer tick, on a thread that is not the one of the app. */
    private void tickTimer() throws InterruptedException {
        onAnotherThread(() -> countly.onTimer());
        settle();
    }

    /** Writes the caches of explicit storage mode, off the thread of the app because this waits for the disk. */
    private void writeCaches() throws InterruptedException {
        onAnotherThread(() -> countly.requestQueue().esWriteCachesToPersistence());
    }

    /**
     * Changes the user without merge after a no, while an activity starts: from the log listener, when a line comes for the
     * given time during the change.
     */
    private void changeTheUserWhileAnActivityStarts(@NonNull String line, int time) throws InterruptedException {
        Activity activity = mock(Activity.class);
        AtomicInteger linesUntilThen = new AtomicInteger();
        startAgainOnAnEmptyDevice(config().setLogListener((message, level) -> {
            if (message.startsWith(line) && linesUntilThen.decrementAndGet() == 0) {
                lifecycle.bringToForeground();
                countly.dispatchActivityStarted(activity);
            }
        }));
        removeAll();
        goToBackground();
        server.forget();

        linesUntilThen.set(time);
        countly.deviceId().changeWithoutMerge("bob");
        check("the activity started in the middle", true, linesUntilThen.get() <= 0);
        settle();
        checkNothingLeft();
        giveAll();
        checkSent("begin", "consent given");
        check("device IDs", Collections.singletonList("bob"), server.valuesOf("device_id"));
    }

    /** Waits until a thread has ended, for some time at most. */
    private static void waitForTheEndOf(@NonNull Thread thread, long milliseconds) {
        try {
            thread.join(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Runs something on a thread of its own and waits for its end. */
    private static void onAnotherThread(@NonNull Runnable call) throws InterruptedException {
        Thread thread = new Thread(call);
        thread.start();
        thread.join();
    }

    /** Answers the oldest settings request that waits for its answer, and waits until what this sends has arrived. */
    private void answerSettings(@NonNull ServerConfigBuilder settings) throws InterruptedException, JSONException {
        ImmediateRequestMaker.InternalImmediateRequestCallback request = server.openSettingsRequests.remove(0);
        JSONObject answer = settings.buildJson();
        onMainThread(() -> request.callback(answer));
        waitForSender(countly);
    }

    /** Waits until this instance has handled every answer and has sent what it can send now. */
    private void settle() throws InterruptedException {
        settle(countly, server);
    }

    /** Waits until an instance has handled every answer and has sent what it can send now. */
    private static void settle(@NonNull Countly instance, @NonNull FakeServer at) throws InterruptedException {
        for (int round = 0; round < 20; round++) {
            int arrived = at.queued.size() + at.direct.size();
            onMainThread(() -> {
            });
            waitForSender(instance);
            if (arrived == at.queued.size() + at.direct.size() && !sendsAgain(instance, at)) {
                return;
            }
        }
    }

    /** Waits until the thread that sends the request queue has ended, if one runs. */
    private static void waitForSender(@NonNull Countly instance) throws InterruptedException {
        Future<?> sender = instance.connectionQueue_.getConnectionProcessorFuture();
        if (sender == null) {
            return;
        }
        try {
            sender.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new AssertionError("the request queue was not sent to its end", e);
        }
    }

    /** Ticks for a request that was queued while the sender was ending, which in an app waits for the update timer. */
    private static boolean sendsAgain(@NonNull Countly instance, @NonNull FakeServer at) {
        if (!instance.isInitialized() || !at.reachable.get() || instance.moduleDeviceId.isTemporaryIdEnabled() || instance.countlyStore.getRequests().length == 0) {
            return false;
        }
        instance.connectionQueue_.tick();
        return true;
    }

    /** Waits up to 10 seconds for something that happens on another thread. */
    private static boolean waitUntil(@NonNull Callable<Boolean> condition) throws InterruptedException {
        long end = UtilsTime.monotonicTimeMs() + 10_000;
        try {
            while (!condition.call()) {
                if (UtilsTime.monotonicTimeMs() > end) {
                    return false;
                }
                Thread.sleep(20);
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            throw new AssertionError("the condition failed", e);
        }
        return true;
    }

    /** Lets the SDK send its gathered log lines until one with the text arrives, for 10 seconds at most. */
    private boolean waitForLogLine(@NonNull String text) throws InterruptedException {
        long end = UtilsTime.monotonicTimeMs() + 10_000;
        while (!server.logLines().contains(text)) {
            if (UtilsTime.monotonicTimeMs() > end) {
                return false;
            }
            tickTimer();
            Thread.sleep(20);
        }
        return true;
    }

    /** Runs something on the main thread, where answers arrive, and waits for its end. */
    private static void onMainThread(@NonNull Runnable call) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(call);
    }

    /** The counters of the last health check that arrived, with no counts when there was none. */
    private JSONObject healthCheck() throws JSONException {
        JSONObject counters = new JSONObject("{\"lc\":{}}");
        for (Map<String, String> request : server.direct) {
            if (request.containsKey("hc")) {
                counters = json(request, "hc");
            }
        }
        return counters;
    }

    /** How often the running instance counted a log code since the last health check. */
    private int countedLogCode(@NonNull String code) {
        HealthCheckCounter counter = (HealthCheckCounter) countly.config_.healthTracker;
        synchronized (counter) {
            Integer count = counter.logCodes.get(code);
            return count == null ? 0 : count;
        }
    }

    /** A parameter that holds JSON, an empty object for a request without it. */
    private static JSONObject json(@NonNull Map<String, String> request, @NonNull String param) throws JSONException {
        return new JSONObject(request.containsKey(param) ? request.get(param) : "{}");
    }

    /** The events of a request, none for a request without. */
    private static List<JSONObject> eventsIn(@NonNull Map<String, String> request) throws JSONException {
        List<JSONObject> events = new ArrayList<>();
        JSONArray array = new JSONArray(request.containsKey("events") ? request.get("events") : "[]");
        for (int i = 0; i < array.length(); i++) {
            events.add(array.getJSONObject(i));
        }
        return events;
    }

    /** The short names of stored requests. */
    private static List<String> describe(@NonNull String... requests) {
        List<String> names = new ArrayList<>();
        for (String request : requests) {
            names.add(FakeServer.describe(TestUtils.splitRequest(request)));
        }
        return names;
    }

    /** A store over the storage of the default instance, to look into it and to prepare it. */
    private static CountlyStore store() {
        return new CountlyStore(TestUtils.getContext(), new ModuleLog());
    }

    /** One of the preference files of the SDK. */
    private static SharedPreferences preferences(@NonNull String file) {
        return TestUtils.getContext().getSharedPreferences(file, Context.MODE_PRIVATE);
    }

    /** Everything the SDK has stored: each value under its preference file and key. */
    private static Map<String, Object> stored() {
        Map<String, Object> stored = new TreeMap<>();
        for (String file : Arrays.asList(MAIN_STORE, PUSH_STORE, GENERATED_ID_STORE)) {
            for (Map.Entry<String, ?> entry : preferences(file).getAll().entrySet()) {
                stored.put(file + "/" + entry.getKey(), entry.getValue());
            }
        }
        return stored;
    }

    /**
     * What the device may have stored while the user is undecided: the device ID with its type, and what every init without
     * consent writes: the storage version, the star rating texts and limits of the config, and that push has no consent.
     */
    private static Map<String, Object> deviceIdOnly(@NonNull String deviceId, @NonNull DeviceIdType type) {
        ModuleRatings.StarRatingPreferences starRating = new ModuleRatings.StarRatingPreferences();
        starRating.isDialogCancellable = false;

        Map<String, Object> allowed = new TreeMap<>();
        allowed.put(MAIN_STORE + "/SCHEMA_VERSION", MigrationHelper.DATA_SCHEMA_VERSIONS);
        allowed.put(MAIN_STORE + "/STAR_RATING", starRating.toJSON(new ModuleLog()).toString());
        allowed.put(DEVICE_ID_KEY, deviceId);
        allowed.put(MAIN_STORE + "/ly.count.android.api.DeviceId.type", type.toString());
        allowed.put(PUSH_CONSENT_KEY, false);
        return allowed;
    }

    /** The same after a change of the device ID or the app key, which leaves an empty set of remote config values. */
    private static Map<String, Object> deviceIdOnlyAfterAChange(@NonNull String deviceId, @NonNull DeviceIdType type) {
        Map<String, Object> allowed = deviceIdOnly(deviceId, type);
        allowed.put(MAIN_STORE + "/REMOTE_CONFIG", "{}");
        return allowed;
    }

    /**
     * The files in the folders where an app may write, without the preferences the test compares by their keys and without
     * the caches of web views, which those of other tests fill in the background.
     */
    private static Set<String> files() {
        Set<String> files = new TreeSet<>();
        addFiles(TestUtils.getContext().getCacheDir(), files);
        addFiles(TestUtils.getContext().getFilesDir(), files);
        return files;
    }

    /** Adds the path of every file below a folder. */
    private static void addFiles(@NonNull File folder, @NonNull Set<String> files) {
        File[] entries = folder.listFiles();
        if (entries == null) {
            return;
        }
        for (File entry : entries) {
            if (!entry.isDirectory()) {
                files.add(entry.getPath());
            } else if (!entry.getName().toLowerCase(Locale.ROOT).contains("webview")) {
                addFiles(entry, files);
            }
        }
    }

    /** The folder in which the native crash library leaves its dumps. */
    private static File nativeCrashDumps() {
        return new File(TestUtils.getContext().getCacheDir(), "Countly" + File.separator + "CrashDumps");
    }

    /** Leaves a native crash dump of an earlier run. */
    private static File createNativeCrashDump(@NonNull String content) throws IOException {
        File folder = nativeCrashDumps();
        Assert.assertTrue(folder.exists() || folder.mkdirs());
        File dump = new File(folder, "earlier_run.dmp");
        try (OutputStream out = new FileOutputStream(dump)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return dump;
    }

    /** Erases everything of the SDK from the device. */
    private static void clearDevice() {
        for (String file : Arrays.asList(MAIN_STORE, PUSH_STORE, GENERATED_ID_STORE)) {
            preferences(file).edit().clear().commit();
        }
        File[] dumps = nativeCrashDumps().listFiles();
        if (dumps != null) {
            for (File dump : dumps) {
                Assert.assertTrue(dump.delete());
            }
        }
    }

    /**
     * Stands at the two doors through which requests leave the SDK: it opens the connections of the request queue, and it
     * makes the direct requests. It keeps what arrives and answers as a Countly server does. Answers to direct requests
     * come on the main thread and after the call that made the request, as in an app.
     */
    private static final class FakeServer implements ConnectionFactory, ImmediateRequestGenerator {
        static final String SERVER = "server";
        private static final String ENDPOINT = "endpoint";

        //the parameter that tells what a request is, and its short name; the first one that a request has counts
        private static final String[][] KINDS = {
            { "begin_session", "begin" }, { "end_session", "end" }, { "session_duration", "update" }, { "old_device_id", "merge" },
            { "user_details", "user" }, { "crash", "crash" }, { "campaign_id", "campaign" }, { "apm", "trace" }, { "country_code", "location" },
            { "token_session", "token" }, { "keys", "enrollment" }, { "sdk_logs", "logs" }, { "ct_results", "connection test" }, { "metrics", "metrics" }
        };

        /** The requests of the request queue that arrived, decoded, in their order. */
        final List<Map<String, String>> queued = new CopyOnWriteArrayList<>();
        /** The direct requests that arrived, decoded, in their order. */
        final List<Map<String, String>> direct = new CopyOnWriteArrayList<>();
        /** The settings requests that wait for an answer, while {@link #answersSettings} is false. */
        final List<ImmediateRequestMaker.InternalImmediateRequestCallback> openSettingsRequests = new CopyOnWriteArrayList<>();
        final AtomicBoolean answersSettings = new AtomicBoolean(true);
        final AtomicBoolean reachable = new AtomicBoolean(true);
        final AtomicReference<String> settings = new AtomicReference<>("{\"v\":1,\"t\":1,\"c\":{}}");
        private final AtomicReference<CountDownLatch> gate = new AtomicReference<>(new CountDownLatch(0));

        /** Forgets what arrived so far. */
        void forget() {
            queued.clear();
            direct.clear();
        }

        /** Keeps each request of the request queue on its way from now on: it arrives, but its answer waits. */
        void hold() {
            gate.set(new CountDownLatch(1));
        }

        /** Answers the request that is on its way, and the ones after it at once. */
        void release() {
            gate.get().countDown();
        }

        /** The short names of the requests of the request queue, in their order. */
        List<String> sent() {
            List<String> names = new ArrayList<>();
            for (Map<String, String> request : queued) {
                names.add(describe(request));
            }
            return names;
        }

        /** The short names of the direct requests, in their order. */
        List<String> asked() {
            List<String> names = new ArrayList<>();
            for (Map<String, String> request : direct) {
                names.add(describeDirect(request));
            }
            return names;
        }

        /** The first request of the request queue whose short name begins with the given one, empty when there is none. */
        Map<String, String> first(@NonNull String name) {
            for (Map<String, String> request : queued) {
                if (describe(request).startsWith(name)) {
                    return request;
                }
            }
            return Collections.emptyMap();
        }

        /** The last request of the request queue whose short name begins with the given one, empty when there is none. */
        Map<String, String> last(@NonNull String name) {
            Map<String, String> last = Collections.emptyMap();
            for (Map<String, String> request : queued) {
                if (describe(request).startsWith(name)) {
                    last = request;
                }
            }
            return last;
        }

        /** The value of a parameter in each request of the request queue, in their order. */
        List<String> allValuesOf(@NonNull String param) {
            List<String> values = new ArrayList<>();
            for (Map<String, String> request : queued) {
                values.add(String.valueOf(request.get(param)));
            }
            return values;
        }

        /** The different values of a parameter in the requests of the request queue. */
        List<String> valuesOf(@NonNull String param) {
            return new ArrayList<>(new TreeSet<>(allValuesOf(param)));
        }

        /** The short names of the events of all requests, in their order. */
        List<String> eventNames() {
            List<String> names = new ArrayList<>();
            for (Map<String, String> request : queued) {
                if (request.containsKey("events")) {
                    names.addAll(eventNames(request));
                }
            }
            return names;
        }

        /** The log lines of the SDK that arrived, as one text. */
        String logLines() {
            StringBuilder lines = new StringBuilder();
            for (Map<String, String> request : queued) {
                lines.append(request.get("sdk_logs")).append('\n');
            }
            return lines.toString();
        }

        /** Takes a request of the request queue. */
        void receive(@NonNull URL url, @NonNull String body) throws IOException {
            if (!reachable.get()) {
                throw new IOException("the server can not be reached");
            }
            Map<String, String> request = TestUtils.splitRequest(body.isEmpty() ? url.getQuery() : body);
            request.put(SERVER, url.getProtocol() + "://" + url.getAuthority());
            request.put(ENDPOINT, url.getPath());
            queued.add(request);
            try {
                gate.get().await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new InterruptedIOException(e.toString());
            }
        }

        @NonNull @Override public HttpURLConnection openConnection(@NonNull URL url) {
            return new FakeConnection(url, this);
        }

        @Override public ImmediateRequestI CreateImmediateRequestMaker() {
            return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                if (!networkingIsEnabled || !reachable.get()) {
                    answer(callback, null);
                    return;
                }
                Map<String, String> request = TestUtils.splitRequest(requestData);
                request.put(SERVER, cp.getServerURL());
                request.put(ENDPOINT, customEndpoint);
                direct.add(request);
                if (!"settings".equals(describeDirect(request))) {
                    answer(callback, "remote config".equals(describeDirect(request)) ? "{\"color\":\"red\"}" : "{\"result\":\"Success\"}");
                } else if (answersSettings.get()) {
                    answer(callback, settings.get());
                } else {
                    openSettingsRequests.add(callback);
                }
            };
        }

        @Override public ImmediateRequestI CreatePreflightRequestMaker() {
            return CreateImmediateRequestMaker();
        }

        /** Hands an answer over on the main thread, after the call that is running. */
        private static void answer(@NonNull ImmediateRequestMaker.InternalImmediateRequestCallback callback, @Nullable String answer) {
            final JSONObject json;
            try {
                json = answer == null ? null : new JSONObject(answer);
            } catch (JSONException e) {
                throw new IllegalArgumentException(answer, e);
            }
            new Handler(Looper.getMainLooper()).post(() -> callback.callback(json));
        }

        /** The short name of a request of the request queue. */
        static String describe(@NonNull Map<String, String> request) {
            if (request.containsKey("events")) {
                return "events" + eventNames(request);
            }
            if (request.containsKey("consent")) {
                boolean given = request.get("consent").contains("true");
                boolean refused = request.get("consent").contains("false");
                return given && refused ? "consent for some" : given ? "consent given" : "consent refused";
            }
            if (request.containsKey("dr")) {
                return "custom " + request.get("n");
            }
            for (String[] kind : KINDS) {
                if (request.containsKey(kind[0])) {
                    return kind[1];
                }
            }
            return "".equals(request.get("location")) ? "location erased" : request.toString();
        }

        /** The short name of a direct request. */
        private static String describeDirect(@NonNull Map<String, String> request) {
            if (request.containsKey("hc")) {
                return "health check";
            }
            switch (String.valueOf(request.get("method"))) {
                case "sc":
                    return "settings";
                case "rc":
                    return "remote config";
                case "queue":
                    return "content";
                case "feedback":
                    return "feedback widgets";
                default:
                    return request.toString();
            }
        }

        /** The short names of the events of a request: its key, or for a view "+" with its name, or "-" for its end. */
        private static List<String> eventNames(@NonNull Map<String, String> request) {
            List<String> names = new ArrayList<>();
            try {
                for (JSONObject event : eventsIn(request)) {
                    JSONObject segmentation = event.optJSONObject("segmentation");
                    if (!ModuleViews.VIEW_EVENT_KEY.equals(event.getString("key")) || segmentation == null) {
                        names.add(event.getString("key"));
                    } else if (segmentation.has("visit")) {
                        names.add("+" + segmentation.getString("name") + (segmentation.has("start") ? " start" : ""));
                    } else {
                        names.add("-" + segmentation.getString("name"));
                    }
                }
            } catch (JSONException e) {
                throw new IllegalArgumentException(String.valueOf(request), e);
            }
            return names;
        }
    }

    /** A connection that hands its request to the fake server and brings back a success. */
    private static final class FakeConnection extends HttpURLConnection {
        private final FakeServer server;
        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        /** A connection to the given URL. */
        FakeConnection(@NonNull URL url, @NonNull FakeServer server) {
            super(url);
            this.server = server;
        }

        @Override public void connect() throws IOException {
            if (!connected) {
                server.receive(url, new String(body.toByteArray(), StandardCharsets.UTF_8));
                connected = true;
            }
        }

        @Override public OutputStream getOutputStream() {
            return body;
        }

        @Override public InputStream getInputStream() throws IOException {
            connect();
            return new ByteArrayInputStream("{\"result\":\"Success\"}".getBytes(StandardCharsets.UTF_8));
        }

        @Override public int getResponseCode() throws IOException {
            connect();
            return HTTP_OK;
        }

        @Override public void disconnect() {
            connected = false;
        }

        @Override public boolean usingProxy() {
            return false;
        }
    }
}
