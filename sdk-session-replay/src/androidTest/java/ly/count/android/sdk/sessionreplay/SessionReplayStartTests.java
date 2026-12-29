package ly.count.android.sdk.sessionreplay;

import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import ly.count.android.sdk.ModuleLog;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** When recording starts, and the taps and rage clicks while it runs, with the real SDK */
@RunWith(AndroidJUnit4.class)
public class SessionReplayStartTests {
    private static final String INSTANCE = "session_replay_start_tests";
    private ReplayHarness harness;
    private String serverUrl = "http://127.0.0.1:1";
    @Nullable private String salt;
    private final SessionReplayConfig options = new SessionReplayConfig();

    @Before
    public void setUp() {
        harness = new ReplayHarness();
    }

    @After
    public void tearDown() throws Exception {
        tearDownSdk();
        harness.finish();
    }

    /** Ends the SDK, and forgets what it stored */
    private void tearDownSdk() throws Exception {
        harness.onMain(() -> {
            Countly.instance(INSTANCE).halt();
            return null;
        });
    }

    /**
     * A config of the SDK with Session Replay and its options.
     *
     * @param behaviorSettings the settings the server gave, "c" of its answer, or null when it gave none
     * @return the config
     */
    @NonNull private CountlyConfig config(@Nullable String behaviorSettings) {
        CountlyConfig config = new CountlyConfig(harness.activity, "appkey", serverUrl).setDeviceId("1234").setEventQueueSizeToSend(1)
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay, Countly.CountlyFeatureNames.clicks })
            .setSDKBehaviorSettings(behaviorSettings != null ? "{\"v\":2,\"t\":1,\"c\":" + behaviorSettings + "}" : null)
            .setInitialActivity(harness.activity).setParameterTamperingProtectionSalt(salt);
        CountlySessionReplay.instance(INSTANCE).enable(config, options);
        return config;
    }

    /**
     * Starts the SDK while the screen is shown.
     *
     * @return the ID of a recording made then, or null when nothing is recorded
     */
    @Nullable private String recordingWith(@NonNull CountlyConfig config) throws Exception {
        Countly.instance(INSTANCE).init(config);
        harness.instrumentation.waitForIdleSync();
        return harness.onMain(() -> CountlySessionReplay.instance(INSTANCE).sendRecording("reason"));
    }

    @Nullable private String recordingWith(@Nullable String behaviorSettings) throws Exception {
        return recordingWith(config(behaviorSettings));
    }

    /** An app that starts the SDK when its screen is already shown, as React Native apps do, is recorded from the start */
    @Test
    public void sdkStartedAfterTheScreenIsShown_records() throws Exception {
        Assert.assertNotNull(recordingWith("{\"rec\":true}"));
    }

    /** A server that takes everything */
    @NonNull private MockWebServer takingServer() {
        MockWebServer server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                return new MockResponse().setBody("{\"result\":\"Success\"}");
            }
        });
        serverUrl = "http://127.0.0.1:" + server.getPort();
        return server;
    }

    /** The next request the server got, with everything it carries */
    @NonNull private static String nextRequest(@NonNull MockWebServer server) throws Exception {
        RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS);
        Assert.assertNotNull("nothing more is sent", request);
        return URLDecoder.decode(request.getPath() + "&" + request.getBody().readUtf8(), "UTF-8");
    }

    /** Taps the middle of the screen fast, as the system hands touches to a window */
    private void tapTheMiddle(int times) throws Exception {
        harness.onMain(() -> {
            View screen = harness.activity.getWindow().getDecorView();
            long now = SystemClock.uptimeMillis();
            for (int tap = 0; tap < times; tap++, now += 100) {
                for (int action : new int[] { MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP }) {
                    long time = action == MotionEvent.ACTION_DOWN ? now : now + 50;
                    harness.activity.getWindow().getCallback().dispatchTouchEvent(MotionEvent.obtain(now, time, action, screen.getWidth() / 2f, screen.getHeight() / 2f, 0));
                }
            }
            return null;
        });
    }

    /** Shows a button over the whole screen */
    @NonNull private Button showButton(@NonNull String text) throws Exception {
        Button button = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setAllCaps(false);
            made.setText(text);
            return made;
        });
        harness.show(button);
        return button;
    }

    /** The user who signs out by a tap is the one the tap is sent for, in the stream they are recorded in */
    @Test
    public void aTapThatSignsOut_belongsToTheUserWhoMadeIt() throws Exception {
        Button button = showButton("Sign out");
        try (MockWebServer server = takingServer()) {
            Assert.assertNotNull(recordingWith("{\"rec\":true,\"rec_mask\":\"inputs\"}"));
            harness.onMain(() -> {
                button.setOnClickListener(view -> Countly.instance(INSTANCE).deviceId().changeWithoutMerge("next user"));
                return null;
            });
            tapTheMiddle(1);

            String sent = "";
            while (!sent.contains("[CLY]_recording_click")) {
                sent = nextRequest(server);
            }
            Assert.assertTrue(sent, sent.contains("\"txt\":\"Sign out\""));
            Assert.assertTrue(sent, sent.contains("&device_id=1234&"));
            Assert.assertTrue(sent, sent.contains("&rsid=s"));
        }
    }

    /** What a form holds: the value of each field, by its name, in the order they were sent in */
    @NonNull private static Map<String, String> formOf(@NonNull RecordedRequest request) {
        String type = request.getHeader("Content-Type");
        Assert.assertTrue(type, type.startsWith("multipart/form-data; boundary="));
        Map<String, String> fields = new LinkedHashMap<>();
        for (String part : ("\r\n" + request.getBody().readString(StandardCharsets.ISO_8859_1)).split("\r\n--" + type.substring(type.indexOf('=') + 1))) {
            int end = part.indexOf("\r\n\r\n");
            if (end > 0) {
                fields.put(part.substring(part.indexOf("name=\"") + 6).replaceAll("(?s)\".*", ""), part.substring(end + 4));
            }
        }
        return fields;
    }

    /**
     * A part of a recording goes to the server as a request of the SDK, with nothing in the URL: the parameters of every request,
     * then those of the part, the checksum and the part, in which only what is sensitive is hidden, as no level is set
     */
    @Test
    public void aRecording_isSentAsARequestOfTheSdk() throws Exception {
        showButton("Order 12500 for jane@example.com");
        salt = "salt";
        try (MockWebServer server = takingServer()) {
            long before = System.currentTimeMillis();
            String recording = recordingWith("{\"rec\":true,\"rec_a\":1}");
            RecordedRequest request = nextPart(server);
            Assert.assertEquals("POST /i/session-replays/chunk HTTP/1.1", request.getRequestLine());

            Map<String, String> sent = formOf(request);
            Assert.assertEquals("[app_key, device_id, timestamp, sdk_version, sdk_name, av, t, hour, dow, tz, rr, rid, stream, seq, final, ct0, ct1, meta, checksum256, chunk]", sent.keySet().toString());
            Assert.assertEquals("appkey 1234 0", sent.get("app_key") + " " + sent.get("device_id") + " " + sent.get("t"));
            Assert.assertEquals(recording + " 0", sent.get("rid") + " " + sent.get("seq"));
            Assert.assertTrue(sent.get("stream"), sent.get("stream").startsWith("s"));
            Assert.assertTrue(Long.parseLong(sent.get("ct0")) >= before && Long.parseLong(sent.get("ct1")) <= Long.parseLong(sent.get("timestamp")));
            Assert.assertEquals("triggered", new JSONObject(sent.get("meta")).getString("kind"));

            String part = new BufferedReader(new InputStreamReader(new GZIPInputStream(new ByteArrayInputStream(sent.get("chunk").getBytes(StandardCharsets.ISO_8859_1))), StandardCharsets.UTF_8)).readLine();
            Assert.assertTrue(part, part.contains("Order 12500 for [email]"));
            Assert.assertFalse(part, part.contains("jane"));
        }
    }

    /** The next part of a recording the server got */
    @NonNull private static RecordedRequest nextPart(@NonNull MockWebServer server) throws Exception {
        RecordedRequest request;
        do {
            request = server.takeRequest(SessionReplayUploader.RETRY_NOT_READY_SECONDS + 10, TimeUnit.SECONDS);
            Assert.assertNotNull("the recording is sent", request);
        } while (!request.getPath().startsWith("/i/session-replays/"));
        return request;
    }

    /** What a recording says it was made with, once it is sent */
    @NonNull private String toldWith(@Nullable String behaviorSettings) throws Exception {
        try (MockWebServer server = takingServer()) {
            Assert.assertNotNull(recordingWith(behaviorSettings));
            return new JSONObject(formOf(nextPart(server)).get("meta")).get("settings").toString();
        } finally {
            tearDownSdk();
        }
    }

    /**
     * Each part of a recording names every setting it was made with: the options of the app, in their place what the server
     * set and the SDK found valid, and then also when the server gave that
     */
    @Test
    public void aRecording_namesTheSettingsItWasMadeWith() throws Exception {
        options.enableRecording().setMaskingLevel(SessionReplayConfig.MaskingLevel.PARTIAL).blockScreen("Pin").setSampleRate(1).setSecondsBeforeTrigger(20).setSecondsAfterTrigger(1).setMaxPerDay(3)
            .setTriggerCrashes(true, false).setTriggerEvents(Collections.singletonList("buy"));
        String withOptions = "{\"values\":{\"rec\":true,\"rec_mask\":\"partial\",\"rec_part\":\"start\",\"rec_scr\":[{\"v\":\"Pin\",\"m\":\"all\"}],\"rec_sr\":100,\"rec_w\":20,\"rec_a\":1,\"rec_md\":300,\"rec_mb\":2000000,\"rec_pd\":3,"
            + "\"rec_tcf\":true,\"rec_tcn\":false,\"rec_te\":[\"buy\"],\"rec_tv\":[]}}";
        Assert.assertEquals(new JSONObject(withOptions).toString(), toldWith(null));

        String withTheServer = "{\"at\":1,\"values\":{\"rec\":true,\"rec_mask\":\"strict\",\"rec_part\":\"start\",\"rec_scr\":[],\"rec_sr\":100,\"rec_w\":20,\"rec_a\":1,\"rec_md\":60,\"rec_mb\":2000000,\"rec_pd\":3,"
            + "\"rec_tcf\":true,\"rec_tcn\":true,\"rec_te\":[\"buy\"],\"rec_tv\":[]}}";
        Assert.assertEquals(new JSONObject(withTheServer).toString(), toldWith("{\"rec_mask\":\"strict\",\"rec_scr\":[],\"rec_w\":4,\"rec_md\":60,\"rec_pd\":1001,\"rec_tcn\":true,\"rec_te\":\"sell\"}"));
    }

    /** Taps and a rage click while the screen is recorded are events, in requests that name what is recorded */
    @Test
    public void tapsWhileRecording_areSentWithTheRageClick() throws Exception {
        try (MockWebServer server = takingServer()) {
            Assert.assertNotNull(recordingWith("{\"rec\":true}"));
            tapTheMiddle(4);

            int taps = 0;
            String sent = "";
            while (!sent.contains("[CLY]_action")) {
                sent = nextRequest(server);
                if (sent.contains("[CLY]_recording_click")) {
                    taps++;
                    Assert.assertTrue(sent, sent.contains("\"sel\":") && sent.contains("\"width\":") && sent.contains("&rsid=s"));
                }
            }
            Assert.assertEquals(4, taps);
            Assert.assertTrue(sent, sent.contains("\"type\":\"rage_click\""));
            Assert.assertTrue(sent, sent.contains("&rsid=s"));
        }
    }

    /** The clicks of a recording in a request, each as the event tells it */
    @NonNull private static List<JSONObject> clicksIn(@NonNull RecordedRequest request) throws Exception {
        List<JSONObject> clicks = new ArrayList<>();
        for (String parameter : (request.getPath() + "&" + request.getBody().readUtf8()).split("[?&]")) {
            JSONArray events = parameter.startsWith("events=") ? new JSONArray(URLDecoder.decode(parameter.substring(7), "UTF-8")) : new JSONArray();
            for (int index = 0; index < events.length(); index++) {
                if ("[CLY]_recording_click".equals(events.getJSONObject(index).getString("key"))) {
                    clicks.add(events.getJSONObject(index).getJSONObject("segmentation"));
                }
            }
        }
        return clicks;
    }

    /** A tap after the screen was created again, as when it is turned, is recorded once, with its place and the words that show now */
    @Test
    public void aTapAfterTheScreenWasCreatedAgain_isRecordedOnce() throws Exception {
        showButton("Pay now");
        try (MockWebServer server = takingServer()) {
            // with the application the SDK follows the activities itself
            Assert.assertNotNull(recordingWith(config("{\"rec\":true,\"rec_a\":60}").setApplication(harness.activity.getApplication())));
            harness.recreate();
            Button button = harness.onMain(() -> {
                Button made = new Button(harness.activity);
                made.setAllCaps(false);
                made.setText("Confirm");
                FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(400, 200);
                place.leftMargin = 100;
                place.topMargin = 500;
                made.setLayoutParams(place);
                return made;
            });
            harness.show(button);
            Thread.sleep(2 * SessionReplayController.CAPTURE_INTERVAL_MS);
            harness.tap(button);

            List<JSONObject> clicks = new ArrayList<>();
            for (RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS); request != null; request = server.takeRequest(3, TimeUnit.SECONDS)) {
                clicks.addAll(clicksIn(request));
            }
            Assert.assertEquals(clicks.toString(), 1, clicks.size());
            JSONObject click = clicks.get(0);
            View screen = harness.activity.getWindow().getDecorView();
            int[] corner = new int[2];
            button.getLocationInWindow(corner);
            float density = screen.getResources().getDisplayMetrics().density;
            Assert.assertEquals(Math.round((corner[0] + 200) / density) + " " + Math.round((corner[1] + 100) / density), click.getInt("x") + " " + click.getInt("y"));
            Assert.assertEquals(Math.round(screen.getWidth() / density) + " " + Math.round(screen.getHeight() / density), click.getInt("width") + " " + click.getInt("height"));
            Assert.assertEquals("Confirm", click.getString("txt"));
        }
    }

    /** A server that does not turn recording on, such as one without Session Replay, gets no recording */
    @Test
    public void withoutTheServerTurningItOn_nothingIsRecorded() throws Exception {
        Assert.assertNull(recordingWith("{\"tracking\":true}"));
    }

    /** An app that turns recording on in its code is recorded without the server, but not when the server turned it off */
    @Test
    public void withTheAppTurningItOn_itIsRecordedUnlessTheServerTurnedItOff() throws Exception {
        options.enableRecording();
        for (String behaviorSettings : new String[] { null, "{\"tracking\":true}", "{\"rec\":false}" }) {
            Assert.assertEquals(behaviorSettings, behaviorSettings == null || !behaviorSettings.contains("rec"), recordingWith(behaviorSettings) != null);
            tearDownSdk();
        }
    }

    /** The options are read when Session Replay is enabled, and what was wrong with them is told once, in the log of the SDK that starts */
    @Test
    public void options_areReadOnceAndTheWrongOnesToldInTheLog() throws Exception {
        options.setSampleRate(7);
        List<String> warnings = new CopyOnWriteArrayList<>();
        CountlyConfig config = config(null).setLogListener((message, level) -> {
            if (level == ModuleLog.LogLevel.Warning && message.startsWith("[SessionReplay]")) {
                warnings.add(message);
            }
        });
        options.enableRecording().setSampleRate(8);
        Assert.assertNull("turned on too late", recordingWith(config));
        Assert.assertEquals(Collections.singletonList("[SessionReplay] setSampleRate, omitting the call, the value has to be from 0 to 1, value: [7.0]"), warnings);
    }
}
