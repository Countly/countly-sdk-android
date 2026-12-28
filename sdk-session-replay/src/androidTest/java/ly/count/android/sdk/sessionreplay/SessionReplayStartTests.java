package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** When recording starts, with the real SDK */
@RunWith(AndroidJUnit4.class)
public class SessionReplayStartTests {
    private static final String INSTANCE = "session_replay_start_tests";
    private ReplayHarness harness;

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
        CountlyConfig config = new CountlyConfig(harness.activity, "appkey", "http://127.0.0.1:1").setDeviceId("1234")
            .setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay })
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

    /** A server that does not turn recording on, such as one without Session Replay, gets no recording */
    @Test
    public void withoutTheServerTurningItOn_nothingIsRecorded() throws Exception {
        Assert.assertNull(recordingWith("{\"tracking\":true}"));
    }
}
