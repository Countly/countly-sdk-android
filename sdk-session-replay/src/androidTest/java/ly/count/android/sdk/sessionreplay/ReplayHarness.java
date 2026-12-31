package ly.count.android.sdk.sessionreplay;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Assert;

/** Runs a recorder controller on a real activity, with a fake host */
final class ReplayHarness {
    final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    ReplayTestActivity activity;
    /** The name of the screen shown, as the app gives it */
    volatile String viewName = "TestScreen";
    /** The options of the app, by the keys of the server, or null for none */
    @Nullable JSONObject options;

    ReplayHarness() {
        Intent intent = new Intent(instrumentation.getTargetContext(), ReplayTestActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (ReplayTestActivity) instrumentation.startActivitySync(intent);
        instrumentation.waitForIdleSync();
    }

    /**
     * Settings with recording on for everyone, no text hidden and a study that collects interactions, as the server would
     * send them.
     *
     * @return the settings
     */
    static JSONObject studySettings() throws Exception {
        JSONObject study = new JSONObject().put("id", "study1").put("until", System.currentTimeMillis() + 3_600_000L).put("ia", true);
        return new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_mask", "inputs").put("rec_st", study);
    }

    /** Whether no window can be read, as while one is opened */
    volatile boolean hasNoWindows;

    /** The windows of the test activity, as the library reads them */
    final class Screens implements ScreenSource {
        private String lastName = "";
        private int nameCount;

        @NonNull @Override public List<View> windowRoots() {
            return hasNoWindows ? Collections.<View>emptyList() : Collections.singletonList(activity.getWindow().getDecorView());
        }

        @NonNull @Override public String currentViewName() {
            return viewName;
        }

        @NonNull @Override public String namedScreen() {
            return viewName;
        }

        @Override public int namedScreenCount() {
            if (!viewName.equals(lastName)) {
                lastName = viewName;
                nameCount++;
            }
            return nameCount;
        }
    }

    /**
     * Makes a controller that records the test activity, gets its touches and is told the activity is shown.
     *
     * @param host the host it uses
     * @return the controller
     */
    SessionReplayController start(@NonNull final FakeHost host) throws Exception {
        final SessionReplayController controller = new SessionReplayController(activity, host, new Screens(), host.directory, options);
        activity.controller = controller;
        onMain(() -> {
            controller.onActivityResumed();
            controller.ensureCapture();
            return null;
        });
        return controller;
    }

    /**
     * Puts a view on the test activity and waits until it is laid out.
     *
     * @param view the view
     */
    void show(@NonNull final View view) throws Exception {
        onMain(() -> {
            activity.content.removeAllViews();
            activity.content.addView(view);
            return null;
        });
        instrumentation.waitForIdleSync();
    }

    /** Has the system create the test activity again, as it does when the screen is turned. It is empty then */
    void recreate() throws Exception {
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(ReplayTestActivity.class.getName(), null, false);
        onMain(() -> {
            activity.recreate();
            return null;
        });
        ReplayTestActivity created = (ReplayTestActivity) monitor.waitForActivityWithTimeout(5000);
        instrumentation.removeMonitor(monitor);
        Assert.assertNotNull("the activity is created again", created);
        activity = created;
        instrumentation.waitForIdleSync();
    }

    /**
     * Taps the middle of a view as a finger would.
     *
     * @param view the view
     */
    void tap(@NonNull View view) throws Exception {
        tap(view, view);
    }

    /**
     * Taps the middle of a view as a finger would, where another one takes the tap.
     *
     * @param view the view under the finger
     * @param reacting the view the SDK finds, as it reacts to the tap
     */
    void tap(@NonNull View view, @NonNull View reacting) throws Exception {
        int[] location = onMain(() -> {
            int[] onScreen = new int[2];
            view.getLocationOnScreen(onScreen);
            return new int[] { onScreen[0] + view.getWidth() / 2, onScreen[1] + view.getHeight() / 2 };
        });
        activity.tapped = reacting;
        long down = SystemClock.uptimeMillis();
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, location[0], location[1], 0));
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + 50, MotionEvent.ACTION_UP, location[0], location[1], 0));
        instrumentation.waitForIdleSync();
    }

    /**
     * Runs work on the main thread and returns what it returns.
     *
     * @param work the work
     * @return its result
     */
    <T> T onMain(@NonNull final Callable<T> work) throws Exception {
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<Exception> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                result.set(work.call());
            } catch (Exception e) {
                failure.set(e);
            }
        });
        if (failure.get() != null) {
            throw failure.get();
        }
        return result.get();
    }

    /** Ends the test activity */
    void finish() {
        activity.finish();
        instrumentation.waitForIdleSync();
    }

    /**
     * Fails unless a condition becomes true within five seconds.
     *
     * @param message what is waited for
     * @param condition the condition
     */
    static void waitUntil(@NonNull String message, @NonNull Callable<Boolean> condition) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (!condition.call()) {
            if (SystemClock.uptimeMillis() > deadline) {
                Assert.fail("timed out waiting for: " + message);
            }
            Thread.yield();
        }
    }
}
