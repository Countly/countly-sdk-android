package ly.count.android.sdk;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The star rating dialog keeps the system bars as the activity it is shown over keeps them:
 * hidden when the activity is full screen, shown when it shows them.
 */
@RunWith(AndroidJUnit4.class)
public class StarRatingDialogSystemBarsTests {
    private static final long SETTLE_TIMEOUT_MS = 10_000;
    private static final long STEADY_MS = 1_000;

    private Countly countly;
    private ActivityScenario<HostActivity> scenario;
    private AlertDialog dialog;

    /**
     * Starts a fresh SDK for each test.
     */
    @Before
    public void setUp() {
        new CountlyStore(TestUtils.getContext(), new ModuleLog()).clear();
        countly = new Countly().init(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
    }

    /**
     * Closes the dialog and the host activity a test left open.
     */
    @After
    public void tearDown() {
        if (dialog != null) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(dialog::dismiss);
        }
        if (scenario != null) {
            scenario.close();
        }
    }

    /**
     * Over an activity that hides both system bars through its WindowInsetsController, the
     * dialog keeps the bars as the activity keeps them. Android 11 and later.
     */
    @Test
    public void controllerFullScreenHost_dialogKeepsBothBarsHidden() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        String hostBars = showDialogOver(HostActivity.CONTROLLER_ALL, true);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * Over an activity that hides only the status bar through its WindowInsetsController, the
     * dialog keeps the bars as the activity keeps them. Android 11 and later.
     */
    @Test
    public void controllerStatusBarHiddenHost_dialogKeepsOnlyStatusBarHidden() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        String hostBars = showDialogOver(HostActivity.CONTROLLER_STATUS, true);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * Over an activity that hides both system bars with the system UI flags of immersive
     * sticky mode, the dialog keeps the bars as the activity keeps them.
     */
    @Test
    public void flagsFullScreenHost_dialogKeepsBothBarsHidden() {
        String hostBars = showDialogOver(HostActivity.FLAGS_ALL, true);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * Over an activity that hides both system bars with system UI flags set on its content view
     * rather than on its decor view, the dialog keeps the bars as the activity keeps them.
     */
    @Test
    public void contentViewFlagsFullScreenHost_dialogKeepsBothBarsHidden() {
        String hostBars = showDialogOver(HostActivity.CONTENT_FLAGS_ALL, true);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * A window whose decor view is not built yet has no bars to read, and reading them leaves the
     * decor view unbuilt, as building it early would refuse the window features its activity asks
     * for later.
     */
    @Test
    public void windowWithoutDecor_readsNoBarsAndBuildsNoDecor() {
        AtomicReference<Window> window = new AtomicReference<>();
        AtomicReference<ModuleRatings.HiddenBars> hidden = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            window.set(new Dialog(TestUtils.getContext()).getWindow());
            hidden.set(ModuleRatings.readHiddenBars(window.get()));
        });
        Assert.assertNull(hidden.get());
        Assert.assertNull(window.get().peekDecorView());
    }

    /**
     * Over an activity that hides only the status bar with the system UI flags, the dialog
     * keeps the bars as the activity keeps them.
     */
    @Test
    public void flagsStatusBarHiddenHost_dialogKeepsOnlyStatusBarHidden() {
        String hostBars = showDialogOver(HostActivity.FLAGS_STATUS, true);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * Over an activity that shows its system bars, the dialog keeps the bars as the activity
     * keeps them.
     */
    @Test
    public void regularHost_dialogKeepsBothBarsShown() {
        String hostBars = showDialogOver(HostActivity.NONE, false);
        Assert.assertEquals(hostBars, settledBars(dialog.getWindow().getDecorView()));
    }

    /**
     * Starts the host activity, waits until its system bars hold still and its status bar is as
     * asked, then shows the star rating dialog over it and waits until the dialog has the window
     * focus. Only the status bar is checked on the host: a device with hardware keys has no
     * navigation bar, which then reads as hidden.
     *
     * @param mode how the host hides its bars, one of the HostActivity modes
     * @param statusBarHidden whether the host hides its status bar
     * @return the bars the host holds before the dialog shows, as {@link #barsOf} names them
     */
    private String showDialogOver(String mode, boolean statusBarHidden) {
        scenario = ActivityScenario.launch(new Intent(TestUtils.getContext(), HostActivity.class).putExtra(HostActivity.EXTRA_MODE, mode));
        AtomicReference<Activity> host = new AtomicReference<>();
        scenario.onActivity(host::set);
        String hostBars = settledBars(host.get().getWindow().getDecorView());
        Assert.assertTrue("the host did not set up its status bar: " + hostBars, hostBars.startsWith(statusBarHidden ? "status bar hidden" : "status bar shown"));

        scenario.onActivity(activity -> dialog = countly.moduleRatings.showStarRatingCustom(activity, "title", "message", "dismiss", true, null));
        Assert.assertNotNull("the star rating dialog was not created", dialog);
        View dialogDecor = dialog.getWindow().getDecorView();
        Assert.assertTrue("the star rating dialog never took the window focus", waitOnMain(SETTLE_TIMEOUT_MS, dialogDecor::hasWindowFocus));
        return hostBars;
    }

    /**
     * Waits until the system bars a window sees have stayed the same for a while, and returns them.
     *
     * @param decor the window's decor view
     * @return which bars are hidden and which are shown, as {@link #barsOf} names them
     */
    private static String settledBars(View decor) {
        AtomicReference<String> last = new AtomicReference<>("");
        long[] since = { SystemClock.uptimeMillis() };
        boolean steady = waitOnMain(SETTLE_TIMEOUT_MS, () -> {
            String now = barsOf(decor);
            if (!now.equals(last.get())) {
                last.set(now);
                since[0] = SystemClock.uptimeMillis();
            }
            return SystemClock.uptimeMillis() - since[0] >= STEADY_MS;
        });
        Assert.assertTrue("the system bars never held still, last: " + last.get(), steady);
        return last.get();
    }

    /**
     * Which system bars a window sees hidden or shown right now.
     *
     * @param decor the window's decor view
     * @return which bars are hidden and which are shown
     */
    @SuppressWarnings("deprecation")
    private static String barsOf(View decor) {
        boolean statusHidden;
        boolean navigationHidden;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsets insets = decor.getRootWindowInsets();
            if (insets == null) {
                return "no insets yet";
            }
            statusHidden = !insets.isVisible(WindowInsets.Type.statusBars());
            navigationHidden = !insets.isVisible(WindowInsets.Type.navigationBars());
        } else {
            int visibility = decor.getWindowSystemUiVisibility();
            statusHidden = (visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0;
            navigationHidden = (visibility & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0;
        }
        return "status bar " + (statusHidden ? "hidden" : "shown") + ", navigation bar " + (navigationHidden ? "hidden" : "shown");
    }

    /**
     * Checks a condition on the main thread every 50 ms until it holds or the time is up.
     *
     * @param timeoutMs how long to wait
     * @param condition the condition
     * @return whether the condition held in time
     */
    private static boolean waitOnMain(long timeoutMs, Condition condition) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        boolean[] held = { false };
        while (SystemClock.uptimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> held[0] = condition.holds());
            if (held[0]) {
                return true;
            }
            SystemClock.sleep(50);
        }
        return false;
    }

    /**
     * A condition checked on the main thread.
     */
    private interface Condition {
        /**
         * @return whether the condition holds
         */
        boolean holds();
    }

    /**
     * An activity that hides the system bars the way its intent asks: through its
     * WindowInsetsController (Android 11 and later), through the system UI flags, or not at all.
     */
    public static class HostActivity extends Activity {
        static final String EXTRA_MODE = "mode";
        static final String CONTROLLER_ALL = "controller_all";
        static final String CONTROLLER_STATUS = "controller_status";
        static final String FLAGS_ALL = "flags_all";
        static final String FLAGS_STATUS = "flags_status";
        static final String CONTENT_FLAGS_ALL = "content_flags_all";
        static final String NONE = "none";

        /**
         * Lays out an empty screen and hides the bars its intent names.
         *
         * @param savedInstanceState unused
         */
        @Override
        @SuppressWarnings("deprecation")
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            setContentView(new View(this));
            String mode = getIntent().getStringExtra(EXTRA_MODE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (CONTROLLER_ALL.equals(mode) || CONTROLLER_STATUS.equals(mode))) {
                WindowInsetsController controller = getWindow().getInsetsController();
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(CONTROLLER_ALL.equals(mode) ? WindowInsets.Type.systemBars() : WindowInsets.Type.statusBars());
            } else if (FLAGS_ALL.equals(mode)) {
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN);
            } else if (CONTENT_FLAGS_ALL.equals(mode)) {
                findViewById(android.R.id.content).setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN);
            } else if (FLAGS_STATUS.equals(mode)) {
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN);
            }
        }
    }
}
