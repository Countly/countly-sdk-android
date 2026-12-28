package ly.count.android.sdk.sessionreplay;

import android.os.SystemClock;
import android.view.MotionEvent;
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

/** When recording starts, and the rage clicks while it runs, with the real SDK */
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

    /** A rage click while the screen is recorded is an event of the SDK, in a request that names what is recorded */
    @Test
    public void rageClickWhileRecording_isAnEventOfTheSdk() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                    return new MockResponse().setBody("{\"result\":\"Success\"}");
                }
            });
            serverUrl = "http://127.0.0.1:" + server.getPort();
            Assert.assertNotNull(recordingWith("{\"rec\":true}"));

            harness.onMain(() -> {
                long now = SystemClock.uptimeMillis();
                for (int tap = 0; tap < 4; tap++, now += 100) {
                    harness.activity.getWindow().getCallback().dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 50, 50, 0));
                    harness.activity.getWindow().getCallback().dispatchTouchEvent(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, 50, 50, 0));
                }
                return null;
            });

            String sent = "";
            while (!sent.contains("[CLY]_action")) {
                RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS);
                Assert.assertNotNull("the rage click is not sent", request);
                sent = URLDecoder.decode(request.getPath() + "&" + request.getBody().readUtf8(), "UTF-8");
            }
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
