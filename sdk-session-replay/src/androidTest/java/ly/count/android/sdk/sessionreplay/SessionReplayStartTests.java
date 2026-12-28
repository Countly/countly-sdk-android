package ly.count.android.sdk.sessionreplay;

import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.net.URLDecoder;
import java.util.concurrent.TimeUnit;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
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

    @Before
    public void setUp() {
        harness = new ReplayHarness();
    }

    @After
    public void tearDown() throws Exception {
        harness.onMain(() -> {
            Countly.instance(INSTANCE).halt();
            return null;
        });
        harness.finish();
    }

    /**
     * Starts the SDK with Session Replay while the screen is shown.
     *
     * @param behaviorSettings the settings the server gave, "c" of its answer
     * @return the ID of a recording made then, or null when nothing is recorded
     */
    @Nullable private String recordingWith(@NonNull String behaviorSettings) throws Exception {
        CountlySessionReplay replay = CountlySessionReplay.instance(INSTANCE);
        CountlyConfig config = new CountlyConfig(harness.activity, "appkey", serverUrl).setDeviceId("1234").setEventQueueSizeToSend(1)
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay, Countly.CountlyFeatureNames.clicks })
            .setSDKBehaviorSettings("{\"v\":2,\"t\":1,\"c\":" + behaviorSettings + "}")
            .setInitialActivity(harness.activity);
        replay.enable(config);

        Countly.instance(INSTANCE).init(config);
        harness.instrumentation.waitForIdleSync();

        return harness.onMain(() -> replay.sendRecording("reason"));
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
            Assert.assertNotNull(recordingWith("{\"rec\":true,\"rec_mask\":\"none\"}"));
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

    /** A server that does not turn recording on, such as one without Session Replay, gets no recording */
    @Test
    public void withoutTheServerTurningItOn_nothingIsRecorded() throws Exception {
        Assert.assertNull(recordingWith("{\"tracking\":true}"));
    }
}
