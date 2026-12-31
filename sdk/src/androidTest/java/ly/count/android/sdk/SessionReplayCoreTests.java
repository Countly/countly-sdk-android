package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.SessionReplayHooks;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;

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
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(new RecordingHooks()));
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

    /** What the server set in an earlier run is there when the library starts, so that it does not record more than that until the server answers */
    @Test
    public void serverSettings_ofAnEarlierRunAreThereAtTheStart() {
        TestUtils.getCountlyStore().setServerConfig("{\"v\":1,\"t\":1,\"c\":{\"rec_mask\":\"strict\"}}");
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks));
            Assert.assertEquals(Collections.singletonList("{\"rec_mask\":\"strict\"}"), hooks.settingsAtStart);
        } finally {
            countly.halt();
        }
    }

    /** An answer without settings, such as the one of a proxy, changes nothing: a recording goes on */
    @Test
    public void serverSettings_stayWhenAnAnswerHasNone() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSDKBehaviorSettings("{\"v\":2,\"t\":1,\"c\":{\"rec\":true}}").setSessionReplayHooks(hooks);
        config.immediateRequestGenerator = ModuleConfigurationTests.createIRGForSpecificResponse("{\"result\":\"Success\"}");
        try {
            countly.init(config);
            countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
            Assert.assertEquals("{\"rec\":true}", String.valueOf(hooks.hosts.get(0).behaviorSettings()));
        } finally {
            countly.halt();
        }
    }

    /**
     * The library hears when the server gave the settings in use, also when an answer changes nothing else, which is no change
     * that other modules act on. An answer without settings leaves the time as it is
     */
    @Test
    public void serverSettings_comeWithTheirTime() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSessionReplayHooks(hooks);
        AtomicReference<String> answer = new AtomicReference<>("{\"result\":\"Success\"}");
        AtomicInteger changes = new AtomicInteger();
        config.immediateRequestGenerator = Mockito.mock(ImmediateRequestGenerator.class);
        Mockito.when(config.immediateRequestGenerator.CreateImmediateRequestMaker()).thenAnswer(call -> ModuleConfigurationTests.createIRGForSpecificResponse(answer.get()).CreateImmediateRequestMaker());
        config.testModuleListener = new ModuleBase(countly, config) {
            @Override void onSdkConfigurationChanged(@NonNull CountlyConfig changed) {
                changes.incrementAndGet();
            }

            @Override void halt() {
            }
        };
        try {
            countly.init(config);
            Assert.assertEquals(0, hooks.hosts.get(0).behaviorSettingsTime());
            for (long time : new long[] { 1681808287464L, 1681808297464L }) {
                answer.set("{\"v\":2,\"t\":" + time + ",\"c\":{\"rec\":true}}");
                countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
                Assert.assertEquals(time, hooks.hosts.get(0).behaviorSettingsTime());
                Assert.assertEquals("only the first one", 1, changes.get());
            }
            answer.set("{\"result\":\"Success\"}");
            countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
            Assert.assertEquals(1681808297464L, hooks.hosts.get(0).behaviorSettingsTime());
        } finally {
            countly.halt();
        }
    }

    /** The screens to hide more of reach the library, and a value that is no list does not */
    @Test
    public void serverSettings_theHiddenScreensAreKept() throws Exception {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(new RecordingHooks()));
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

    /**
     * Recording settings are handed to the library. In an app without it they are not kept, a wrong one is not reported, they
     * are no change that other modules act on, and the next user does not ask for settings of their own
     */
    @Test
    public void serverSettings_doNothingWithoutTheLibrary() throws Exception {
        for (RecordingHooks hooks : new RecordingHooks[] { null, new RecordingHooks() }) {
            Countly countly = new Countly();
            AtomicInteger requests = new AtomicInteger();
            AtomicInteger changes = new AtomicInteger();
            CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSessionReplayHooks(hooks);
            config.immediateRequestGenerator = Mockito.mock(ImmediateRequestGenerator.class);
            Mockito.when(config.immediateRequestGenerator.CreateImmediateRequestMaker()).thenAnswer(call -> {
                requests.incrementAndGet();
                return ModuleConfigurationTests.createIRGForSpecificResponse("{\"v\":2,\"t\":1,\"c\":{\"rec\":true,\"rec_sr\":7,\"rec_st\":{\"id\":\"study\"}}}").CreateImmediateRequestMaker();
            });
            config.testModuleListener = new ModuleBase(countly, config) {
                @Override void onSdkConfigurationChanged(@NonNull CountlyConfig changed) {
                    changes.incrementAndGet();
                }

                @Override void halt() {
                }
            };
            try {
                countly.init(config);
                countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
                Assert.assertEquals(hooks != null, countly.moduleConfiguration.sessionReplaySettings.get() != null);
                Assert.assertEquals(hooks != null ? 1 : 0, changes.get());
                Assert.assertEquals(hooks != null, countly.countlyStore.getServerConfig().contains("\"rec\""));
                Assert.assertEquals(hooks != null, countly.moduleHealthCheck.hCounter.logCodes.containsKey("w121"));

                int before = requests.get();
                countly.deviceId().changeWithoutMerge("next user");
                Assert.assertEquals(hooks != null ? 1 : 0, requests.get() - before);
            } finally {
                countly.halt();
            }
        }
    }

    /** Whether the settings in use have a study, and whether the stored ones have, which the next start uses */
    private static String studyInUseAndStored(@NonNull Countly countly) throws JSONException {
        JSONObject inUse = countly.moduleConfiguration.sessionReplaySettings.get();
        JSONObject stored = new JSONObject(countly.countlyStore.getServerConfig()).getJSONObject("c");
        Assert.assertTrue("the other settings stay", inUse.getBoolean("rec") && stored.getBoolean("rec"));
        return inUse.has("rec_st") + " " + stored.has("rec_st");
    }

    /** The server chooses a study for one user: the next one has none, also at the next start. A merge keeps the user, and so the study */
    @Test
    public void theStudyOfAUser_isNotTheOneOfTheNext() throws JSONException {
        for (boolean isMerge : new boolean[] { true, false }) {
            CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSessionReplayHooks(new RecordingHooks())
                .setSDKBehaviorSettings("{\"v\":2,\"t\":1,\"c\":{\"rec\":true,\"rec_st\":{\"id\":\"study\"}}}");
            // such as the one of a proxy: an answer without settings
            config.immediateRequestGenerator = ModuleConfigurationTests.createIRGForSpecificResponse("{\"result\":\"Success\"}");
            Countly countly = new Countly();
            try {
                countly.init(config);
                Assert.assertEquals("true true", studyInUseAndStored(countly));
                if (isMerge) {
                    countly.deviceId().changeWithMerge("same user");
                } else {
                    countly.deviceId().changeWithoutMerge("next user");
                }
                Assert.assertEquals(isMerge ? "true true" : "false false", studyInUseAndStored(countly));
            } finally {
                countly.halt();
            }
        }
    }

    /**
     * An answer to the user before brings the next one no study, and they ask for their own when it had one, but not in the
     * offline mode. After a merge it is an answer to the same user
     */
    @Test
    public void anAnswerToTheUserBefore_bringsNoStudy() throws JSONException {
        String withStudy = "{\"v\":2,\"t\":1,\"c\":{\"rec\":true,\"rec_st\":{\"id\":\"study\"}}}";
        String without = "{\"v\":2,\"t\":1,\"c\":{\"rec\":true}}";
        Object[][] ways = { { "next", withStudy, "false false", 1 }, { "next", without, "false false", 0 }, { "offline", withStudy, "false false", 0 }, { "merge", withStudy, "true true", 0 } };
        for (Object[] way : ways) {
            List<ImmediateRequestMaker.InternalImmediateRequestCallback> asked = new ArrayList<>();
            CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSessionReplayHooks(new RecordingHooks());
            config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(asked);
            Countly countly = new Countly();
            try {
                countly.init(config);
                // the answer to the first request decides what is asked for once
                asked.get(0).callback(new JSONObject(without));
                countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
                Assert.assertEquals(2, asked.size());
                if ("merge".equals(way[0])) {
                    countly.deviceId().changeWithMerge("same user");
                } else if ("offline".equals(way[0])) {
                    countly.deviceId().enableTemporaryIdMode();
                } else {
                    countly.deviceId().changeWithoutMerge("next user");
                }
                asked.get(1).callback(new JSONObject((String) way[1]));
                Assert.assertEquals(Arrays.toString(way), way[2], studyInUseAndStored(countly));
                Assert.assertEquals(Arrays.toString(way), way[3], asked.size() - 2);
                if (asked.size() == 3) {
                    asked.get(2).callback(new JSONObject(withStudy));
                    Assert.assertEquals("their own", "true true", studyInUseAndStored(countly));
                    Assert.assertEquals(3, asked.size());
                }
            } finally {
                countly.halt();
            }
        }
    }

    /** In temporary consent mode nothing leaves before a user decides: the next one asks for a study of their own only after that */
    @Test
    public void theNextUser_asksForTheirOwnStudyOnceTheyDecided() {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> asked = new ArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck().setSessionReplayHooks(new RecordingHooks()).setRequiresConsent(true).enableTempConsentMode()
            .setSDKBehaviorSettings("{\"v\":2,\"t\":1,\"c\":{\"rec\":true,\"rec_st\":{\"id\":\"study\"}}}");
        config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(asked);
        Countly countly = new Countly();
        try {
            countly.init(config);
            countly.consent().giveConsentAll();
            Assert.assertEquals("the first user", 1, asked.size());
            countly.deviceId().changeWithoutMerge("next user");
            Assert.assertEquals("the next one before the decision", 1, asked.size());
            countly.consent().giveConsentAll();
            Assert.assertEquals("and after it", 2, asked.size());
        } finally {
            countly.halt();
        }
    }

    /** An app without the library does not ask for settings again when an answer to the user before has a study */
    @Test
    public void anAnswerToTheUserBefore_asksForNothingWithoutTheLibrary() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> asked = new ArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig().disableHealthCheck();
        config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(asked);
        Countly countly = new Countly();
        try {
            countly.init(config);
            countly.deviceId().changeWithoutMerge("next user");
            asked.get(0).callback(new JSONObject("{\"v\":2,\"t\":1,\"c\":{\"rec\":true,\"rec_st\":{\"id\":\"study\"}}}"));
            Assert.assertEquals(1, asked.size());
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

    /** Hooks that keep what the SDK tells them, and ask for taps and rage clicks when a test says so */
    static final class RecordingHooks implements SessionReplayHooks {
        final List<SessionReplayHost> hosts = new ArrayList<>();
        final List<String> settingsAtStart = new ArrayList<>();
        final List<String> merges = new ArrayList<>();
        final List<Boolean> changesWithoutMerge = new ArrayList<>();
        final List<Boolean> consents = new ArrayList<>();
        final List<Integer> touches = new ArrayList<>();
        final List<View> tapped = new ArrayList<>();
        final List<Map<String, Object>> taps = new ArrayList<>();
        final List<Long> tapTimes = new ArrayList<>();
        final List<Map<String, Object>> clicks = new ArrayList<>();
        final List<Map<String, Object>> rageClicks = new ArrayList<>();
        final List<Long> rageClickTimes = new ArrayList<>();
        final List<Boolean> rageClicksRecordedBySdk = new ArrayList<>();
        boolean asksForTaps;
        // what the recording shows on the tapped views, told with the number of the tap, or null for nothing
        @Nullable String words;
        boolean takesOutWords;
        // called while the library hears of a tap
        Runnable atTap = () -> { };

        @Override public void onStart(@NonNull SessionReplayHost host) {
            hosts.add(host);
            settingsAtStart.add(String.valueOf(host.behaviorSettings()));
        }

        @Override public void onActivityResumed(@NonNull Activity activity) {
        }

        @Override public void onActivityStopped(@NonNull Activity activity) {
        }

        @Override public void onActivityDestroyed(@NonNull Activity activity) {
        }

        @Override public boolean onTouch(@NonNull MotionEvent event, @NonNull Window window) {
            touches.add(event.getActionMasked());
            return asksForTaps;
        }

        @Override @Nullable public String onTap(@NonNull View element, @NonNull Map<String, Object> segmentation, long timestampMs) {
            tapped.add(element);
            taps.add(segmentation);
            tapTimes.add(timestampMs);
            atTap.run();
            return words != null ? words + " " + taps.size() : null;
        }

        @Override public void onRageClick(@NonNull Map<String, Object> segmentation, long timestampMs, boolean recordedBySdk) {
            rageClicks.add(segmentation);
            rageClickTimes.add(timestampMs);
            rageClicksRecordedBySdk.add(recordedBySdk);
            if (takesOutWords) {
                segmentation.remove("txt");
            }
        }

        @Override public void onConsentChanged(boolean given) {
            consents.add(given);
        }

        @Override public void onSettingsChanged() {
        }

        @Override public void onDeviceIdChanged(boolean withoutMerge) {
            changesWithoutMerge.add(withoutMerge);
        }

        @Override public void onDeviceIdMerged(@NonNull String oldDeviceId, @NonNull DeviceIdentity newDeviceId) {
            merges.add(oldDeviceId + ">" + newDeviceId.id + " " + newDeviceId.type);
        }

        @Override public void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation) {
            if ("[CLY]_action".equals(key)) {
                clicks.add(segmentation);
            }
        }

        @Override public void onViewStarted(@NonNull String viewName) {
        }

        @Override public void onErrorRecorded(boolean fatal) {
        }

        @Override public void onHalt(boolean clearStoredData) {
        }
    }

    /** A recording names the app version every request does: the one the app gave in place of the installed one */
    @Test
    public void recordingInfo_hasTheAppVersionOfEveryRequest() throws JSONException {
        for (String given : new String[] { null, "9.9" }) {
            RecordingHooks hooks = new RecordingHooks();
            Countly countly = new Countly();
            try {
                countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                    .setMetricOverride(given != null ? Collections.singletonMap("_app_version", given) : null));
                String version = hooks.hosts.get(0).recordingInfo().getString("app_version");
                Assert.assertEquals(given != null, "9.9".equals(version));
                Assert.assertTrue(version, countly.connectionQueue_.prepareCommonRequestData().contains("&av=" + version + "&"));
            } finally {
                countly.halt();
            }
        }
    }

    /** Has the host send a file for another user than the one of now, and says whether it did, whatever the answer was */
    private static boolean sendsAFile(@NonNull SessionReplayHost host) {
        return host.sendFile("/recording", new DeviceIdentity("user-before", DeviceIdType.OPEN_UDID), Collections.singletonMap("rid", "r1"),
            new RequestFile("part", "part.gz", "application/gzip", new byte[] { 1 })) != null;
    }

    /** A recording is sent as the SDK's own requests are, for the user it was given for: through the connection factory of the app and with its headers */
    @Test
    public void host_sendsAFileAsTheAppAskedFor() throws Exception {
        RecordingHooks hooks = new RecordingHooks();
        HttpURLConnection connection = Mockito.mock(HttpURLConnection.class);
        ByteArrayOutputStream form = new ByteArrayOutputStream();
        Mockito.when(connection.getOutputStream()).thenReturn(form);
        Countly countly = new Countly();
        try {
            countly.init(TestUtils.createBaseConfig().setSessionReplayHooks(hooks).addCustomNetworkRequestHeaders(Collections.singletonMap("X-App", "1"))
                .setConnectionFactory(url -> "/recording".equals(url.getPath()) ? connection : (HttpURLConnection) url.openConnection()));
            Assert.assertTrue(sendsAFile(hooks.hosts.get(0)));
            Mockito.verify(connection).addRequestProperty("X-App", "1");
            String sent = form.toString("UTF-8").replace("\r\n\r\n", "=");
            Assert.assertTrue(sent, sent.contains("name=\"device_id\"=user-before\r\n") && sent.contains("name=\"t\"=1\r\n") && sent.contains("name=\"rid\"=r1\r\n"));
        } finally {
            countly.halt();
        }
    }

    /** The host of a halted start no longer reaches the SDK, so it can not clear the stream the next start names */
    @Test
    public void hostOfAHaltedStart_doesNotReachTheNextStart() {
        RecordingHooks hooks = new RecordingHooks();
        CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true)
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setSessionReplayHooks(hooks)
            .setConnectionFactory(url -> Mockito.mock(HttpURLConnection.class));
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
            Assert.assertFalse("a halted host may not send", sendsAFile(halted));

            // control: the current host does reach the SDK
            Assert.assertTrue(current.isRecordingAllowed());
            Assert.assertTrue(sendsAFile(current));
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
            Assert.assertEquals(Arrays.asList("1234>5678 DEVELOPER_SUPPLIED"), hooks.merges);

            countly.deviceId().changeWithoutMerge("9012");
            Assert.assertEquals(Arrays.asList("1234>5678 DEVELOPER_SUPPLIED"), hooks.merges);
        } finally {
            countly.halt();
        }
    }

    /** The library gets the type with a device ID: the SDK's own is of another type than the one it is merged into */
    @Test
    public void deviceId_comesWithItsType() {
        TestUtils.getCountlyStore().clear();
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setLoggingEnabled(true).setSessionReplayHooks(hooks));
            DeviceIdentity generated = hooks.hosts.get(0).deviceId();
            Assert.assertEquals(countly.deviceId().getID() + " OPEN_UDID", generated.id + " " + generated.type);

            countly.deviceId().changeWithMerge("5678");
            Assert.assertEquals(Collections.singletonList(generated.id + ">5678 DEVELOPER_SUPPLIED"), hooks.merges);
            Assert.assertEquals(DeviceIdType.DEVELOPER_SUPPLIED, hooks.hosts.get(0).deviceId().type);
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
            Assert.assertEquals("3456", hooks.hosts.get(0).deviceId().id);
        } finally {
            countly.halt();
        }
    }

    /** The requests of a user name the stream they are recorded in, those of the next user do not, from the first one on */
    @Test
    public void anotherUser_isNoPartOfTheStreamOfTheUserBefore() {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("user-before").setLoggingEnabled(true).setSessionReplayHooks(hooks);
            config.lifecycleObserver = () -> true;
            countly.init(config);
            hooks.hosts.get(0).setRecordingStream("stream-before");

            countly.deviceId().changeWithoutMerge("user-after");

            List<String> sessions = new ArrayList<>();
            for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
                if (request.containsKey("begin_session") || request.containsKey("end_session")) {
                    sessions.add(request.get("device_id") + (request.containsKey("begin_session") ? " begins " : " ends ") + request.get("rsid"));
                }
            }
            Assert.assertEquals(Arrays.asList("user-before begins null", "user-before ends stream-before", "user-after begins null"), sessions);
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
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setConnectionFactory(url -> Mockito.mock(HttpURLConnection.class)));
            SessionReplayHost host = hooks.hosts.get(0);
            Assert.assertTrue(sendsAFile(host));

            countly.deviceId().enableTemporaryIdMode();
            Assert.assertFalse(sendsAFile(host));

            countly.deviceId().setID("5678");
            Assert.assertTrue(sendsAFile(host));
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
     * The segmentation of a click event.
     *
     * @return a click at one point of the screen
     */
    private static Map<String, Object> aClick() {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", "click");
        segmentation.put("x", 10);
        segmentation.put("y", 20);
        return segmentation;
    }

    /** The clicks the library records need the "clicks" consent next to its own, and the library does not hear of them: they are no trigger */
    @Test
    public void clicksOfTheLibrary_needBothConsentsAndAreNotToldBack() {
        String[][] consents = { { Countly.CountlyFeatureNames.sessionReplay }, { Countly.CountlyFeatureNames.clicks }, { Countly.CountlyFeatureNames.sessionReplay, Countly.CountlyFeatureNames.clicks } };
        for (String[] given : consents) {
            RecordingHooks hooks = new RecordingHooks();
            Countly countly = new Countly();
            try {
                countly.init(TestUtils.createBaseConfig().setSessionReplayHooks(hooks).setRequiresConsent(true).setConsentEnabled(given));
                hooks.hosts.get(0).recordEvent("[CLY]_action", aClick(), 1234);
                List<Event> recorded = countly.countlyStore.getEventList();
                Assert.assertEquals(Arrays.toString(given), given.length == 2 ? 1 : 0, recorded.size());
                if (given.length == 2) {
                    Assert.assertEquals("[CLY]_action 1234", recorded.get(0).key + " " + recorded.get(0).timestamp);
                    Assert.assertEquals(aClick(), recorded.get(0).segmentation);
                }
                Assert.assertEquals(Collections.emptyList(), hooks.clicks);
            } finally {
                countly.halt();
            }
        }
    }

    /** The timestamps of the events in each request and then of those in the queue, after the library recorded 25 clicks behind 3 events of the app */
    private String recordedClicks(boolean isTogether, @NonNull AtomicInteger writes) throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        CountlyConfig config = TestUtils.createBaseConfig().setSessionReplayHooks(hooks).setEventQueueSizeToSend(10);
        config.setCountlyStore(new CountlyStore(context, Mockito.mock(ModuleLog.class)) {
            @Override void writeEventDataToStorage(String eventData) {
                writes.incrementAndGet();
                super.writeEventDataToStorage(eventData);
            }
        });
        Countly countly = new Countly();
        try {
            countly.init(config);
            for (int index = 0; index < 3; index++) {
                countly.countlyStore.addEvent(new Event("app", index, 0, 0));
            }
            writes.set(0);
            List<Map<String, Object>> clicks = new ArrayList<>();
            List<Long> times = new ArrayList<>();
            for (long time = 1000; time < 1025; time++) {
                clicks.add(aClick());
                times.add(time);
            }
            if (isTogether) {
                hooks.hosts.get(0).recordEvents("[CLY]_action", clicks, times);
            }
            for (int index = 0; index < clicks.size() && !isTogether; index++) {
                hooks.hosts.get(0).recordEvent("[CLY]_action", clicks.get(index), times.get(index));
            }

            StringBuilder told = new StringBuilder();
            Set<String> ids = new HashSet<>();
            for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
                JSONArray events = new JSONArray(request.containsKey("events") ? request.get("events") : "[]");
                for (int index = 0; index < events.length(); index++) {
                    told.append(events.getJSONObject(index).getLong("timestamp")).append(' ');
                    ids.add(events.getJSONObject(index).optString("id"));
                }
                told.append(events.length() > 0 ? "| " : "");
            }
            for (Event event : countly.countlyStore.getEventList()) {
                Assert.assertEquals(1, event.count);
                Assert.assertEquals(aClick(), event.segmentation);
                told.append(event.timestamp).append(' ');
                ids.add(event.id);
            }
            Assert.assertEquals("each click has an ID of its own, the events of the app have none", 26, ids.size());
            return told.toString();
        } finally {
            countly.halt();
        }
    }

    /** Events the library records together are those it records one by one, and go out in the same requests, but the queue is not written for each of them */
    @Test
    public void eventsRecordedTogether_areTheSameWithFewerWrites() throws JSONException {
        AtomicInteger writes = new AtomicInteger();
        String told = recordedClicks(false, writes);
        Assert.assertEquals("0 1 2 1000 1001 1002 1003 1004 1005 1006 | 1007 1008 1009 1010 1011 1012 1013 1014 1015 1016 | 1017 1018 1019 1020 1021 1022 1023 1024 ", told);
        Assert.assertEquals(told, recordedClicks(true, writes));
        Assert.assertEquals("the first two fill the queue", 3, writes.get());
    }

    /** A click event needs the clicks or scrolls consent, also with Session Replay, which hears of the ones that are recorded */
    @Test
    public void clickEvents_keepTheirConsentAndReachTheLibrary() throws JSONException {
        RecordingHooks hooks = new RecordingHooks();
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).setSessionReplayHooks(hooks)
                .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }).setEventQueueSizeToSend(1));

            countly.moduleEvents.recordEventInternal("[CLY]_action", aClick(), 1, 0, 0, null, null);
            Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
            Assert.assertEquals(Collections.emptyList(), eventKeysInRequests(countly));
            Assert.assertEquals(Collections.emptyList(), hooks.clicks);

            countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
            countly.moduleEvents.recordEventInternal("[CLY]_action", aClick(), 1, 0, 0, null, null);
            Assert.assertEquals(Collections.singletonList("[CLY]_action"), eventKeysInRequests(countly));
            Assert.assertEquals(Collections.singletonList(aClick()), hooks.clicks);
        } finally {
            countly.halt();
        }
    }
}
