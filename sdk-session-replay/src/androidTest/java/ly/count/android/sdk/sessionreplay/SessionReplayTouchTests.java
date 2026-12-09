package ly.count.android.sdk.sessionreplay;

import android.view.Window;
import android.widget.Button;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.lang.reflect.Proxy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** How Session Replay follows the touches of the app's windows */
@RunWith(AndroidJUnit4.class)
public class SessionReplayTouchTests {
    private ReplayHarness harness;
    private FakeHost first;
    private FakeHost second;

    @Before
    public void setUp() throws Exception {
        harness = new ReplayHarness();
        first = new FakeHost();
        first.settings = ReplayHarness.studySettings();
        second = new FakeHost();
        second.settings = ReplayHarness.studySettings();
    }

    @After
    public void tearDown() {
        harness.finish();
        TestFiles.deleteRecursively(first.directory);
        TestFiles.deleteRecursively(second.directory);
    }

    /**
     * Puts a button on the test activity.
     *
     * @return the button
     */
    private Button showButton() throws Exception {
        Button button = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setText("Pay");
            return made;
        });
        harness.show(button);
        return button;
    }

    /** The touches of a window are followed through a callback class of the library, not a dynamic proxy */
    @Test
    public void touches_areFollowedWithoutADynamicProxy() throws Exception {
        SessionReplayController controller = harness.start(first);
        try {
            Window.Callback callback = harness.onMain(() -> harness.activity.getWindow().getCallback());
            Assert.assertFalse("the window callback is not a dynamic proxy", Proxy.isProxyClass(callback.getClass()));
        } finally {
            controller.shutdown(true);
        }
    }

    /** Control: a tap during a study that collects interactions is recorded as an action */
    @Test
    public void control_aTapIsRecorded() throws Exception {
        SessionReplayController controller = harness.start(first);
        try {
            harness.tap(showButton());
            ReplayHarness.waitUntil("a tap of the first run", () -> !first.eventsWithKey("[CLY]_action").isEmpty());
        } finally {
            controller.shutdown(true);
        }
    }

    /** After a run ends, the next run gets the taps of the window the ended run was watching */
    @Test
    public void nextRun_getsTheTapsOfAWindowAnEndedRunWatched() throws Exception {
        Button button = showButton();
        SessionReplayController ended = harness.start(first);
        ended.shutdown(true);
        harness.instrumentation.waitForIdleSync();

        SessionReplayController next = harness.start(second);
        try {
            harness.tap(button);
            ReplayHarness.waitUntil("a tap of the next run", () -> !second.eventsWithKey("[CLY]_action").isEmpty());
            Assert.assertTrue("the ended run records nothing", first.eventsWithKey("[CLY]_action").isEmpty());
        } finally {
            next.shutdown(true);
        }
    }
}
