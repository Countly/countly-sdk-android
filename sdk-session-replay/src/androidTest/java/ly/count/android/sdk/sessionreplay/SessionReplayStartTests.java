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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay, Countly.CountlyFeatureNames.clicks, Countly.CountlyFeatureNames.events, Countly.CountlyFeatureNames.views })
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

    /** When the next tap of a row begins, on the clock of touch events */
    private long nextTap;

    /** Taps the middle of the screen fast, as the system hands touches to a window. The first tap ends now */
    private void tapTheMiddle(int times) throws Exception {
        nextTap = SystemClock.uptimeMillis() - 50;
        tapAgain(times);
    }

    /** Goes on with the row of fast taps */
    private void tapAgain(int times) throws Exception {
        harness.onMain(() -> {
            View screen = harness.activity.getWindow().getDecorView();
            for (int tap = 0; tap < times; tap++, nextTap += 100) {
                for (int action : new int[] { MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP }) {
                    long time = action == MotionEvent.ACTION_DOWN ? nextTap : nextTap + 50;
                    harness.activity.getWindow().getCallback().dispatchTouchEvent(MotionEvent.obtain(nextTap, time, action, screen.getWidth() / 2f, screen.getHeight() / 2f, 0));
                }
            }
            return null;
        });
        harness.instrumentation.waitForIdleSync();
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
            while (!sent.contains("[CLY]_action")) {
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

    /** The events in a request */
    @NonNull private static List<JSONObject> eventsIn(@NonNull RecordedRequest request) throws Exception {
        List<JSONObject> found = new ArrayList<>();
        for (String parameter : (request.getPath() + "&" + request.getBody().readUtf8()).split("[?&]")) {
            JSONArray events = parameter.startsWith("events=") ? new JSONArray(URLDecoder.decode(parameter.substring(7), "UTF-8")) : new JSONArray();
            for (int index = 0; index < events.length(); index++) {
                found.add(events.getJSONObject(index));
            }
        }
        return found;
    }

    /** The events the server got, oldest first, up to one the app records now */
    @NonNull private List<JSONObject> eventsUntilNow(@NonNull MockWebServer server) throws Exception {
        // what an event triggers comes a moment later on the main thread
        harness.instrumentation.waitForIdleSync();
        Countly.instance(INSTANCE).events().recordEvent("now");
        List<JSONObject> events = new ArrayList<>();
        while (events.isEmpty() || !"now".equals(events.get(events.size() - 1).getString("key"))) {
            RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS);
            Assert.assertNotNull("nothing more is sent after " + events, request);
            events.addAll(eventsIn(request));
        }
        return events.subList(0, events.size() - 1);
    }

    /** Events in short: a click by its type, its words and "+" when the recorder found it, a recording by what started it */
    @NonNull private static String inShort(@NonNull List<JSONObject> events) throws Exception {
        StringBuilder told = new StringBuilder();
        for (JSONObject event : events) {
            if ("[CLY]_orientation".equals(event.getString("key"))) {
                // the SDK's own, in an app that asks for no consent
                continue;
            }
            JSONObject segmentation = event.getJSONObject("segmentation");
            boolean isClick = "[CLY]_action".equals(event.getString("key"));
            Assert.assertTrue(event.toString(), isClick || "[CLY]_recording_start".equals(event.getString("key")));
            String source = segmentation.optString("source");
            Assert.assertTrue(event.toString(), source.isEmpty() || isClick && "session-replay".equals(source));
            told.append(told.length() == 0 ? "" : ", ").append(isClick ? segmentation.getString("type") + " " + segmentation.optString("txt", "-") + (source.isEmpty() ? "" : "+") : "RECORDING " + segmentation.optString("trigger", "study"));
        }
        return told.toString();
    }

    /** Makes a recording, as the app or a trigger does */
    private void trigger() throws Exception {
        Assert.assertNotNull(harness.onMain(() -> CountlySessionReplay.instance(INSTANCE).sendRecording("reason")));
    }

    /**
     * What the server gets of four fast taps on a button, see {@link #inShort(List)}.
     *
     * @param behaviorSettings the settings the server gave
     * @param isTurnedOn whether the app turned rage clicks on
     * @param isRecordingOpen whether a recording is made before the taps
     * @param isTriggeredAfter whether a recording is made after the taps, and one more after that
     */
    @NonNull private String fourTaps(@NonNull String behaviorSettings, boolean isTurnedOn, boolean isRecordingOpen, boolean isTriggeredAfter) throws Exception {
        try (MockWebServer server = takingServer()) {
            CountlyConfig config = config(behaviorSettings);
            Countly.instance(INSTANCE).init(isTurnedOn ? config.enableRageClickTracking() : config);
            harness.instrumentation.waitForIdleSync();
            if (isRecordingOpen) {
                trigger();
            }
            tapTheMiddle(4);
            if (isTriggeredAfter) {
                trigger();
                trigger();
            }
            return inShort(eventsUntilNow(server));
        } finally {
            tearDownSdk();
        }
    }

    /**
     * One tap is one click and four fast ones are one rage click more, each sent once. What the app turned on is sent at once.
     * What only the recorder finds is sent at once while a recording is open, else with the recording a trigger opens, else never
     */
    @Test
    public void fourFastTaps_areSentOnceAndWhenTheRecordingWantsThem() throws Exception {
        String off = "{\"rec\":false,\"rec_mask\":\"inputs\"}";
        String kept = "{\"rec\":true,\"rec_mask\":\"inputs\"}";
        String study = ReplayHarness.studySettings().put("rec", false).toString();
        String taps = "click Pay now+, click Pay now+, click Pay now+, click Pay now+";
        showButton("Pay now");

        Assert.assertEquals("nothing is recorded", "", fourTaps(off, false, false, false));
        Assert.assertEquals("nothing is recorded", "rage_click -", fourTaps(off, true, false, false));
        Assert.assertEquals("without a trigger", "", fourTaps(kept, false, false, false));
        Assert.assertEquals("without a trigger", "rage_click Pay now", fourTaps(kept, true, false, false));
        Assert.assertEquals("a trigger after the taps", "RECORDING api, " + taps + ", rage_click Pay now+, RECORDING api", fourTaps(kept, false, false, true));
        Assert.assertEquals("a trigger after the taps", "rage_click Pay now, RECORDING api, " + taps + ", RECORDING api", fourTaps(kept, true, false, true));
        Assert.assertEquals("an open recording", "RECORDING api, " + taps + ", rage_click Pay now+", fourTaps(kept, false, true, false));
        Assert.assertEquals("an open recording", "RECORDING api, " + taps + ", rage_click Pay now", fourTaps(kept, true, true, false));
        Assert.assertEquals("a study", "RECORDING study, " + taps + ", rage_click Pay now+", fourTaps(study, false, false, false));
        Assert.assertEquals("a study", "RECORDING study, " + taps + ", rage_click Pay now", fourTaps(study, true, false, false));
    }

    /** Each click has exactly its segments and the time of its tap, a rage click that of its first one, in a request that names what is recorded */
    @Test
    public void clicksWhileRecording_haveTheirPlaceWordsAndTime() throws Exception {
        Button button = showButton("Pay now");
        for (boolean isTurnedOn : new boolean[] { false, true }) {
            try (MockWebServer server = takingServer()) {
                CountlyConfig config = config("{\"rec\":true,\"rec_mask\":\"inputs\"}");
                Countly.instance(INSTANCE).init(isTurnedOn ? config.enableRageClickTracking() : config);
                Countly.instance(INSTANCE).views().startView("Cart");
                harness.instrumentation.waitForIdleSync();
                trigger();
                long tapped = System.currentTimeMillis();
                tapTheMiddle(4);

                View screen = harness.activity.getWindow().getDecorView();
                float density = button.getResources().getDisplayMetrics().density;
                JSONObject expected = new JSONObject().put("type", "click").put("x", Math.round(screen.getWidth() / 2f / density)).put("y", Math.round(screen.getHeight() / 2f / density))
                    .put("width", Math.round(screen.getWidth() / density)).put("height", Math.round(screen.getHeight() / density))
                    .put("view", "Cart").put("sel", "FrameLayout#content > FrameLayout > Button").put("txt", "Pay now").put("source", "session-replay");
                List<Long> times = new ArrayList<>();
                while (times.size() < 5) {
                    RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS);
                    Assert.assertNotNull("nothing more is sent after " + times, request);
                    String path = request.getPath() + "&" + request.getBody().clone().readUtf8();
                    for (JSONObject event : eventsIn(request)) {
                        if ("[CLY]_action".equals(event.getString("key"))) {
                            times.add(event.getLong("timestamp"));
                            if (times.size() == 5) {
                                expected.put("type", "rage_click");
                                expected.put("source", isTurnedOn ? null : "session-replay");
                            }
                            Assert.assertEquals(valuesOf(expected), valuesOf(event.getJSONObject("segmentation")));
                            Assert.assertTrue(path, path.contains("&rsid=s"));
                        }
                    }
                }
                for (int tap = 0; tap < 4; tap++) {
                    Assert.assertEquals(times.toString(), tapped + 100 * tap, times.get(tap), 50);
                }
                Assert.assertEquals("the first tap", times.get(0), times.get(4));
            } finally {
                tearDownSdk();
            }
        }
    }

    /** The values of an object, in the order of their keys */
    @NonNull private static Map<String, Object> valuesOf(@NonNull JSONObject object) throws Exception {
        Map<String, Object> values = new TreeMap<>();
        for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
            String key = keys.next();
            values.put(key, object.get(key));
        }
        return values;
    }

    /** A tap and a rage click need the consent for clicks when they are made: with one given before the trigger, only the taps after it are recorded */
    @Test
    public void keptClicks_needTheConsentForClicksWhenTheyAreMade() throws Exception {
        Button button = showButton("Before");
        try (MockWebServer server = takingServer()) {
            CountlyConfig config = config("{\"rec\":true,\"rec_mask\":\"inputs\"}");
            Countly.instance(INSTANCE).init(config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay, Countly.CountlyFeatureNames.events }));
            harness.instrumentation.waitForIdleSync();
            tapTheMiddle(4);
            Countly.instance(INSTANCE).consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
            harness.onMain(() -> {
                button.setText("After");
                return null;
            });
            Thread.sleep(2 * SessionReplayController.CAPTURE_INTERVAL_MS);
            tapTheMiddle(1);
            trigger();
            Assert.assertEquals("RECORDING api, click After+", inShort(eventsUntilNow(server)));
        }
    }

    /** They need it when they are recorded too: once it is removed, a trigger records none of those kept before */
    @Test
    public void keptClicks_needTheConsentForClicksWhenTheyAreRecorded() throws Exception {
        showButton("Pay now");
        try (MockWebServer server = takingServer()) {
            Countly.instance(INSTANCE).init(config("{\"rec\":true,\"rec_mask\":\"inputs\"}"));
            harness.instrumentation.waitForIdleSync();
            tapTheMiddle(4);
            Countly.instance(INSTANCE).consent().removeConsent(new String[] { Countly.CountlyFeatureNames.clicks });
            trigger();
            Assert.assertEquals("RECORDING api", inShort(eventsUntilNow(server)));
        }
    }

    /**
     * A trigger that names click events is one for the rage clicks an app turned on. What the recorder records itself starts no
     * recording, also not the clicks that a recording just told of
     */
    @Test
    public void whatTheRecorderFinds_startsNoRecording() throws Exception {
        String triggers = "{\"rec\":true,\"rec_mask\":\"inputs\",\"rec_te\":[\"[CLY]_action\",\"[CLY]_recording_start\"]}";
        String taps = "click Pay now+, click Pay now+, click Pay now+, click Pay now+";
        showButton("Pay now");
        Assert.assertEquals("", fourTaps(triggers, false, false, false));
        Assert.assertEquals("RECORDING api, " + taps + ", rage_click Pay now+", fourTaps(triggers, false, true, false));
        Assert.assertEquals("RECORDING api, " + taps + ", rage_click Pay now+, RECORDING api", fourTaps(triggers, false, false, true));
        Assert.assertEquals("rage_click Pay now, RECORDING event, " + taps, fourTaps(triggers, true, false, false));
    }

    /**
     * When the first of four fast taps signs the user out, it is sent for them and the others for the next user. The rage click
     * is none of the recorder, and one the app turned on says nothing of what the user before saw
     */
    @Test
    public void aRageClickThatBeganWithTheUserBefore_isNotToldForTheNextOne() throws Exception {
        for (boolean isTurnedOn : new boolean[] { false, true }) {
            Button button = showButton("Sign out Jane");
            try (MockWebServer server = takingServer()) {
                CountlyConfig config = config("{\"rec\":true,\"rec_mask\":\"inputs\"}").setRequiresConsent(false);
                Countly.instance(INSTANCE).init(isTurnedOn ? config.enableRageClickTracking() : config);
                harness.instrumentation.waitForIdleSync();
                trigger();
                harness.onMain(() -> {
                    button.setOnClickListener(view -> {
                        SystemClock.sleep(20);
                        button.setOnClickListener(null);
                        button.setText("Sign in");
                        Countly.instance(INSTANCE).deviceId().changeWithoutMerge("next user");
                    });
                    return null;
                });
                tapTheMiddle(1);
                tapAgain(3);
                trigger();
                String next = "RECORDING api, click Sign in+, click Sign in+, click Sign in+";
                Assert.assertEquals("RECORDING api, click Sign out Jane+, " + (isTurnedOn ? "rage_click -, " : "") + next, inShort(eventsUntilNow(server)));
            } finally {
                tearDownSdk();
            }
        }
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
                for (JSONObject event : eventsIn(request)) {
                    if ("[CLY]_action".equals(event.getString("key"))) {
                        clicks.add(event.getJSONObject("segmentation"));
                    }
                }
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
