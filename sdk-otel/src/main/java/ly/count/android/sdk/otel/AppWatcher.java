package ly.count.android.sdk.otel;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Follows the app's activities: tells the engine when the app enters the foreground and the background, and records a span
 * per screen change when asked to. Android calls it on the main thread.
 */
final class AppWatcher implements Application.ActivityLifecycleCallbacks {

    static final String SCREEN_SPAN = "screen_change";
    static final String SCREEN_NAME = "screen.name";
    static final String PREVIOUS_SCREEN_NAME = "screen.previous_name";

    @NonNull private final Application application;
    @NonNull private final TelemetryEngine engine;
    private final boolean recordScreens;

    private final Set<Activity> started = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Activity, Long> createdAtMs = new WeakHashMap<>();
    private final Map<Activity, Long> startedAtMs = new WeakHashMap<>();
    @NonNull private WeakReference<Activity> shown = new WeakReference<>(null);
    @Nullable private String shownName = null;
    private boolean recreating = false;
    private boolean inForeground = false;

    /**
     * @param application the app
     * @param engine receives what is seen
     * @param recordScreens true to record a span per screen change
     */
    AppWatcher(@NonNull Application application, @NonNull TelemetryEngine engine, boolean recordScreens) {
        this.application = application;
        this.engine = engine;
        this.recordScreens = recordScreens;
    }

    /** Starts watching. An app that already shows a screen counts as being in the foreground. */
    void start() {
        if (isAppVisible()) {
            enterForeground();
        }
        application.registerActivityLifecycleCallbacks(this);
    }

    /** Stops watching. */
    void stop() {
        application.unregisterActivityLifecycleCallbacks(this);
    }

    /** @return true when Android ranks the process as one the user sees, which a running broadcast receiver can also get */
    static boolean isAppVisible() {
        ActivityManager.RunningAppProcessInfo process = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(process);
        return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
    }

    @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
        createdAtMs.put(activity, System.currentTimeMillis());
    }

    @Override public void onActivityStarted(@NonNull Activity activity) {
        startedAtMs.put(activity, System.currentTimeMillis());
        started.add(activity);
        enterForeground();
    }

    @Override public void onActivityResumed(@NonNull Activity activity) {
        Long createdAt = createdAtMs.remove(activity);
        Long startedAt = startedAtMs.remove(activity);
        // a rotation makes a new activity, and a return from the background resumes the old one: the screen is the same
        boolean sameScreen = createdAt == null ? shown.get() == activity : recreating;
        String previousName = shownName;
        recreating = false;
        shown = new WeakReference<>(activity);
        shownName = activity.getClass().getSimpleName();
        if (recordScreens && !sameScreen) {
            Long openedAt = createdAt != null ? createdAt : startedAt;
            recordScreenChange(shownName, previousName, openedAt != null ? openedAt : System.currentTimeMillis());
        }
    }

    @Override public void onActivityPaused(@NonNull Activity activity) {
    }

    @Override public void onActivityStopped(@NonNull Activity activity) {
        started.remove(activity);
        if (activity.isChangingConfigurations()) {
            recreating = true;
        } else if (started.isEmpty()) {
            inForeground = false;
            engine.setForeground(false);
        }
    }

    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    }

    @Override public void onActivityDestroyed(@NonNull Activity activity) {
        createdAtMs.remove(activity);
        startedAtMs.remove(activity);
    }

    /** Tells the engine once that the app entered the foreground. */
    private void enterForeground() {
        if (!inForeground) {
            inForeground = true;
            engine.setForeground(true);
        }
    }

    /**
     * Records a span from the opening of a screen until its first frame is drawn.
     *
     * @param name the screen
     * @param previousName the screen before it, or null for the first one
     * @param openedAtMs when it started to open
     */
    private void recordScreenChange(@NonNull String name, @Nullable String previousName, long openedAtMs) {
        SpanOptions options = new SpanOptions().setStartTimeMs(openedAtMs).addAttribute(SCREEN_NAME, name);
        if (previousName != null) {
            options.addAttribute(PREVIOUS_SCREEN_NAME, previousName);
        }
        try {
            CountlySpan span = engine.startSpan(SCREEN_SPAN, options);
            Handler main = new Handler(Looper.getMainLooper());
            // the frame callback runs before the frame is drawn, and what it posts runs after
            Choreographer.getInstance().postFrameCallback(frameTimeNanos -> main.post(span::end));
        } catch (Throwable t) {
            OtelLog.e("[AppWatcher] recordScreenChange, failed: " + t);
        }
    }
}
