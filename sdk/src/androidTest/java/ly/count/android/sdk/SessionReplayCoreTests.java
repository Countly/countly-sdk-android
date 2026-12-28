package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.internal.SessionReplayHooks;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What the SDK itself does for Session Replay: the consent, the settings and the hooks the library registers */
@RunWith(AndroidJUnit4.class)
public class SessionReplayCoreTests {
    private Context context;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    /** Numbers outside the ranges the dashboard allows are dropped, the edges of the ranges are kept */
    @Test
    public void serverSettings_numbersOutOfTheirRangeAreDropped() throws Exception {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
            JSONObject settings = new JSONObject("{\"rec_sr\":1.5,\"rec_w\":1000000,\"rec_a\":601,\"rec_md\":9,\"rec_mb\":99999,\"rec_pd\":0}");
            JSONObject atTheEdges = new JSONObject("{\"rec_sr\":0,\"rec_w\":5,\"rec_a\":0,\"rec_md\":3600,\"rec_mb\":50000000,\"rec_pd\":1000}");

            JSONObject outside = new JSONObject().put("v", 1).put("t", 1).put("c", settings);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(outside));
            Assert.assertEquals(0, outside.getJSONObject("c").length());

            JSONObject inside = new JSONObject().put("v", 1).put("t", 1).put("c", atTheEdges);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(inside));
            Assert.assertEquals(6, inside.getJSONObject("c").length());
        } finally {
            countly.halt();
        }
    }

    /** The screens to hide more of reach the library, and a value that is no list does not */
    @Test
    public void serverSettings_theHiddenScreensAreKept() throws Exception {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
            JSONObject list = new JSONObject().put("v", 1).put("t", 1).put("c", new JSONObject("{\"rec_scr\":[{\"v\":\"Pin\",\"m\":\"all\"}]}"));
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(list));
            Assert.assertEquals("Pin", list.getJSONObject("c").getJSONArray("rec_scr").getJSONObject(0).getString("v"));

            JSONObject text = new JSONObject().put("v", 1).put("t", 1).put("c", new JSONObject("{\"rec_scr\":\"Pin\"}"));
            countly.moduleConfiguration.validateServerConfig(text);
            Assert.assertFalse(text.getJSONObject("c").has("rec_scr"));
        } finally {
            countly.halt();
        }
    }

    /** The name of a screen is known on the device also without the consent for views, so that Session Replay can hide it */
    @Test
    public void namedScreen_isKnownWithoutTheConsentForViews() {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setRequiresConsent(true));
            int before = countly.moduleViews.namedScreenCount.get();
            countly.views().startView("Pin");
            Assert.assertEquals("Pin", countly.moduleViews.namedScreen);
            Assert.assertEquals(before + 1, countly.moduleViews.namedScreenCount.get());
        } finally {
            countly.halt();
        }
    }

    /** "session-replay" is a consent feature of its own, which the log lines about it need too */
    @Test
    public void consent_sessionReplayIsAFeatureOfItsOwn() {
        Assert.assertEquals("session-replay", Countly.CountlyFeatureNames.sessionReplay);
        Assert.assertTrue(Arrays.asList(ModuleConsent.validFeatureNames).contains(Countly.CountlyFeatureNames.sessionReplay));
        for (String name : new String[] { "ModuleSessionReplay", "SessionReplay", "SessionReplayController", "SessionReplayUploader" }) {
            Assert.assertArrayEquals(name, new String[] { "session-replay" }, ModuleLog.logLineConsentFeatures("[" + name + "] a line"));
        }
    }

    /** Hooks that keep the hosts each start hands them */
    private static final class RecordingHooks implements SessionReplayHooks {
        final List<SessionReplayHost> hosts = new ArrayList<>();
        final List<String> merges = new ArrayList<>();
        final List<Boolean> changesWithoutMerge = new ArrayList<>();
        final List<Boolean> consents = new ArrayList<>();

        @Override public void onStart(@NonNull SessionReplayHost host) {
            hosts.add(host);
        }

        @Override public void onActivityResumed(@NonNull Activity activity) {
        }

        @Override public void onActivityStopped(@NonNull Activity activity) {
        }

        @Override public void onActivityDestroyed(@NonNull Activity activity) {
        }

        @Override public void onConsentChanged(boolean given) {
            consents.add(given);
        }

        @Override public void onSettingsChanged() {
        }

        @Override public void onDeviceIdChanged(boolean withoutMerge) {
            changesWithoutMerge.add(withoutMerge);
        }

        @Override public void onDeviceIdMerged(@NonNull String oldDeviceId, @NonNull String newDeviceId) {
            merges.add(oldDeviceId + ">" + newDeviceId);
        }

        @Override public void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation) {
        }

        @Override public void onViewStarted(@NonNull String viewName) {
        }

        @Override public void onErrorRecorded(boolean fatal) {
        }

        @Override public void onHalt(boolean clearStoredData) {
        }
    }

    /** The query string the host of an SDK started with the given salt gives back for "app_key=a%26b&seq=0" */
    private String signedQuery(@Nullable String salt) {
        RecordingHooks hooks = new RecordingHooks();
        CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks);
        if (salt != null) {
            config.setParameterTamperingProtectionSalt(salt);
        }
        Countly countly = new Countly();
        try {
            countly.init(config);
            return hooks.hosts.get(0).signedQuery("app_key=a%26b&seq=0");
        } finally {
            countly.halt();
        }
    }

    /** With a salt the host adds SHA-256 of the query string and the salt; without one it changes nothing */
    @Test
    public void host_signsAQueryWithTheSalt() {
        Assert.assertEquals("app_key=a%26b&seq=0&checksum256=67771e5c8321be24931cc2be3b1ef8dae0818f522a7ea1c24bebfcf9ab6e6211", signedQuery("secret"));
        Assert.assertEquals("app_key=a%26b&seq=0", signedQuery(null));
        Assert.assertEquals("app_key=a%26b&seq=0", signedQuery(""));
    }

    /** The host of a halted start no longer reaches the SDK, so it can not clear the stream the next start names */
    @Test
    public void hostOfAHaltedStart_doesNotReachTheNextStart() {
        RecordingHooks hooks = new RecordingHooks();
        CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true)
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setSessionReplayHooks(hooks);
        Countly countly = new Countly();
        try {
            countly.init(config);
            countly.halt();
            countly.init(config);
            Assert.assertEquals("each start hands over a host", 2, hooks.hosts.size());
            SessionReplayHost halted = hooks.hosts.get(0);
            SessionReplayHost current = hooks.hosts.get(1);

            current.setRecordingStream("stream-of-the-next-start");
            halted.setRecordingStream(null);
            Assert.assertEquals("stream-of-the-next-start", countly.connectionQueue_.recordingStreamId.get());
            Assert.assertFalse("a halted host may not record", halted.isRecordingAllowed());
            Assert.assertFalse("a halted host may not send", halted.isNetworkingAllowed());

            // control: the current host does reach the SDK
            Assert.assertTrue(current.isRecordingAllowed());
            Assert.assertTrue(current.isNetworkingAllowed());
            current.setRecordingStream(null);
            Assert.assertNull(countly.connectionQueue_.recordingStreamId.get());
        } finally {
            countly.halt();
        }
    }

    /** An event a halted host records does not reach the event queue of the next start */
    @Test
    public void hostOfAHaltedStart_recordsNoEvent() {
        RecordingHooks hooks = new RecordingHooks();
        CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true)
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setSessionReplayHooks(hooks)
            .setEventQueueSizeToSend(100);
        Countly countly = new Countly();
        try {
            countly.init(config);
            countly.halt();
            countly.init(config);
            Map<String, Object> segmentation = new HashMap<>();
            segmentation.put("rid", "r1");

            hooks.hosts.get(0).recordEvent("[CLY]_recording_start", segmentation, System.currentTimeMillis());
            Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());

            // control: the current host records
            hooks.hosts.get(1).recordEvent("[CLY]_recording_start", segmentation, System.currentTimeMillis());
            Assert.assertEquals(1, countly.countlyStore.getEventQueueSize());
        } finally {
            countly.halt();
        }
    }

    /**
     * The consent values the request queue carries, oldest first.
     *
     * @param countly the SDK instance
     * @return the "consent" parameter of each request that has one
     */
    private static List<String> consentRequests(Countly countly) {
        List<String> found = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
            if (request.containsKey("consent")) {
                found.add(request.get("consent"));
            }
        }
        return found;
    }

    /** Session Replay is implied like every other feature while consent is not required, also for the next user */
    @Test
    public void consentNotRequired_sessionReplayIsImplied() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks));
            Assert.assertTrue(countly.consent().getConsent(Countly.CountlyFeatureNames.sessionReplay));
            Assert.assertTrue(hooks.hosts.get(0).isRecordingAllowed());

            countly.deviceId().changeWithoutMerge("5678");
            Assert.assertTrue(countly.consent().getConsent(Countly.CountlyFeatureNames.sessionReplay));
            Assert.assertTrue(hooks.hosts.get(0).isRecordingAllowed());
        } finally {
            countly.halt();
        }
    }

    /** While consent is not required, giving or removing it sends nothing, with and without the library */
    @Test
    public void consentNotRequired_noConsentRequestIsSent() {
        for (RecordingHooks hooks : new RecordingHooks[] { null, new RecordingHooks() }) {
            Countly countly = new Countly();
            try {
                countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks).giveAllConsents());
                countly.consent().giveConsentAll();
                countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.sessionReplay });
                countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.sessionReplay });
                countly.consent().removeConsentAll();
                Assert.assertEquals(Collections.emptyList(), consentRequests(countly));
                Assert.assertTrue(countly.consent().getConsent(Countly.CountlyFeatureNames.sessionReplay));
            } finally {
                countly.halt();
            }
        }
    }

    /** While consent is required, Session Replay is given and removed with all consents, or on its own as one part of the consent state */
    @Test
    public void consentRequired_sessionReplayIsGivenAndRemovedLikeTheOthers() throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks).setRequiresConsent(true));
            Assert.assertFalse(hooks.hosts.get(0).isRecordingAllowed());

            countly.consent().giveConsentAll();
            Assert.assertTrue(hooks.hosts.get(0).isRecordingAllowed());
            countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.sessionReplay });
            Assert.assertFalse(hooks.hosts.get(0).isRecordingAllowed());
            Assert.assertEquals(Arrays.asList(true, false), hooks.consents);

            List<Boolean> sent = new ArrayList<>();
            for (String request : consentRequests(countly)) {
                JSONObject state = new JSONObject(request);
                Assert.assertEquals("every feature is in the state", ModuleConsent.validFeatureNames.length, state.length());
                sent.add(state.getBoolean("session-replay"));
            }
            Assert.assertEquals(Arrays.asList(false, true, false), sent);
        } finally {
            countly.halt();
        }
    }

    /** Nothing is recorded or sent before the user decided in temporary consent mode */
    @Test
    public void undecidedConsent_sessionReplayWaitsForTheDecision() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setRequiresConsent(true).enableTempConsentMode());
            Assert.assertTrue("another feature records in memory", countly.moduleConsent.getConsent(Countly.CountlyFeatureNames.events));
            Assert.assertFalse(hooks.hosts.get(0).isRecordingAllowed());

            countly.consent().giveConsentAll();
            Assert.assertTrue(hooks.hosts.get(0).isRecordingAllowed());
            Assert.assertTrue(hooks.consents.contains(true));
        } finally {
            countly.halt();
        }
    }

    /** The library hears of the device IDs the server merges, and of no other device ID change */
    @Test
    public void deviceIdChange_onlyAMergeNamesBothIds() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks));

            countly.deviceId().changeWithMerge("5678");
            Assert.assertEquals(Arrays.asList("1234>5678"), hooks.merges);

            countly.deviceId().changeWithoutMerge("9012");
            Assert.assertEquals(Arrays.asList("1234>5678"), hooks.merges);
        } finally {
            countly.halt();
        }
    }

    /** The library hears of every change of the device ID and whether another user goes on, also at both ends of the offline mode */
    @Test
    public void deviceIdChange_saysWhetherAnotherUserGoesOn() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks));
            Assert.assertEquals(Collections.emptyList(), hooks.changesWithoutMerge);

            countly.deviceId().changeWithMerge("5678");
            Assert.assertEquals(Collections.singletonList(false), hooks.changesWithoutMerge);

            countly.deviceId().changeWithoutMerge("9012");
            Assert.assertEquals(Arrays.asList(false, true), hooks.changesWithoutMerge);

            countly.deviceId().enableTemporaryIdMode();
            Assert.assertEquals(Arrays.asList(false, true, true), hooks.changesWithoutMerge);
            Assert.assertNull("nothing is recorded in the offline mode", hooks.hosts.get(0).deviceId());

            countly.deviceId().setID("3456");
            Assert.assertEquals(Arrays.asList(false, true, true, true), hooks.changesWithoutMerge);
            Assert.assertEquals("3456", hooks.hosts.get(0).deviceId());
        } finally {
            countly.halt();
        }
    }

    /** What is recorded waits in the offline (temporary ID) mode and may be sent when it ends */
    @Test
    public void offlineMode_holdsBackWhatIsRecorded() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks));
            SessionReplayHost host = hooks.hosts.get(0);
            Assert.assertTrue(host.isNetworkingAllowed());

            countly.deviceId().enableTemporaryIdMode();
            Assert.assertFalse(host.isNetworkingAllowed());

            countly.deviceId().setID("5678");
            Assert.assertTrue(host.isNetworkingAllowed());
        } finally {
            countly.halt();
        }
    }

    /**
     * The keys of the events the request queue carries, oldest first.
     *
     * @param countly the SDK instance
     * @return the key of each event of each request that carries events
     * @throws JSONException when the events of a request are not a JSON array
     */
    private static List<String> eventKeysInRequests(Countly countly) throws JSONException {
        List<String> keys = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
            String events = request.get("events");
            if (events == null) {
                continue;
            }
            JSONArray array = new JSONArray(events);
            for (int i = 0; i < array.length(); i++) {
                keys.add(array.getJSONObject(i).getString("key"));
            }
        }
        return keys;
    }

    /**
     * The segmentation of a tap a study records.
     *
     * @return a click at one point of the screen
     */
    private static Map<String, Object> studyTap() {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", "click");
        segmentation.put("x", 10);
        segmentation.put("y", 20);
        return segmentation;
    }

    /** The taps of a study are clicks, so they need the clicks consent besides the session-replay consent */
    @Test
    public void studyTaps_needTheClicksConsentToo() throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setEventQueueSizeToSend(1));
            SessionReplayHost host = hooks.hosts.get(0);

            host.recordEvent("[CLY]_action", studyTap(), System.currentTimeMillis());
            Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
            Assert.assertEquals(Collections.emptyList(), eventKeysInRequests(countly));

            // control: the recording's own event needs no clicks consent
            host.recordEvent("[CLY]_recording_start", new HashMap<String, Object>(), System.currentTimeMillis());
            Assert.assertEquals(Collections.singletonList("[CLY]_recording_start"), eventKeysInRequests(countly));

            countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
            host.recordEvent("[CLY]_action", studyTap(), System.currentTimeMillis());
            Assert.assertEquals(Arrays.asList("[CLY]_recording_start", "[CLY]_action"), eventKeysInRequests(countly));
        } finally {
            countly.halt();
        }
    }

    /** Without required consent a study's taps are sent */
    @Test
    public void consentNotRequired_studyTapsAreSent() throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setEventQueueSizeToSend(1));
            hooks.hosts.get(0).recordEvent("[CLY]_action", studyTap(), System.currentTimeMillis());
            Assert.assertEquals(Collections.singletonList("[CLY]_action"), eventKeysInRequests(countly));
        } finally {
            countly.halt();
        }
    }

    /** The clicks consent alone sends no tap of a study */
    @Test
    public void studyTaps_clicksConsentAloneSendsNone() throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.clicks }).setEventQueueSizeToSend(1));

            hooks.hosts.get(0).recordEvent("[CLY]_action", studyTap(), System.currentTimeMillis());
            Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
            Assert.assertEquals(Collections.emptyList(), eventKeysInRequests(countly));
        } finally {
            countly.halt();
        }
    }

    /** An action event the app or the SDK records outside recording keeps needing the clicks or scrolls consent */
    @Test
    public void actionEvents_outsideRecording_keepTheClicksConsent() throws JSONException {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(new RecordingHooks())
                .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setEventQueueSizeToSend(1));

            countly.moduleEvents.recordEventInternal("[CLY]_action", studyTap(), 1, 0, 0, null, null);
            Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
            Assert.assertEquals(Collections.emptyList(), eventKeysInRequests(countly));

            countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
            countly.moduleEvents.recordEventInternal("[CLY]_action", studyTap(), 1, 0, 0, null, null);
            Assert.assertEquals(Collections.singletonList("[CLY]_action"), eventKeysInRequests(countly));
        } finally {
            countly.halt();
        }
    }
}
