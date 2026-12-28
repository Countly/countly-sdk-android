package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.inspector.WindowInspector;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import ly.count.android.sdk.ModuleLog;
import ly.count.android.sdk.internal.SessionReplayHooks;
import ly.count.android.sdk.internal.SessionReplayHost;

/**
 * Session Replay for the Countly Android SDK: records what the screens of the app show as boxes, colors and text,
 * never as pictures of the screen, together with touches, and sends a recording for a Behaviour study or when a
 * trigger set in the SDK behavior settings fires.
 * <p>
 * Enable it on the config of the SDK instance before that instance is initialised. It records once the SDK behavior
 * settings of the server turn it on. When consent is required, recording needs the "session-replay" consent.
 */
public final class CountlySessionReplay {
    private static final Object INSTANCES_LOCK = new Object();
    private static final Map<String, CountlySessionReplay> NAMED_INSTANCES = new HashMap<>();
    private static CountlySessionReplay defaultInstance;

    private final Hooks hooks = new Hooks();
    private final AtomicReference<SessionReplayConfig> config = new AtomicReference<>(new SessionReplayConfig());

    /** Holds only static methods */
    private CountlySessionReplay() {
    }

    /**
     * Session Replay of the SDK instance {@link Countly#sharedInstance()} gives.
     *
     * @return the Session Replay interface, never null
     */
    @NonNull public static CountlySessionReplay sharedInstance() {
        synchronized (INSTANCES_LOCK) {
            if (defaultInstance == null) {
                defaultInstance = new CountlySessionReplay();
            }
            return defaultInstance;
        }
    }

    /**
     * Session Replay of the SDK instance {@link Countly#instance(String)} gives for the same name.
     *
     * @param name the name of the SDK instance
     * @return the Session Replay interface, never null
     */
    @NonNull public static CountlySessionReplay instance(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return sharedInstance();
        }
        synchronized (INSTANCES_LOCK) {
            CountlySessionReplay replay = NAMED_INSTANCES.get(name);
            if (replay == null) {
                replay = new CountlySessionReplay();
                NAMED_INSTANCES.put(name, replay);
            }
            return replay;
        }
    }

    /**
     * Enables Session Replay for the SDK instance the config starts, with the default settings.
     *
     * @param countlyConfig the config the SDK instance is initialised with
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void enable(@Nullable CountlyConfig countlyConfig) {
        enable(countlyConfig, new SessionReplayConfig());
    }

    /**
     * Enables Session Replay for the SDK instance the config starts. Call it before the instance is initialised; the
     * screens are recorded once the instance started and the server turned recording on.
     *
     * @param countlyConfig the config the SDK instance is initialised with
     * @param replayConfig how Session Replay records; null for the defaults
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void enable(@Nullable CountlyConfig countlyConfig, @Nullable SessionReplayConfig replayConfig) {
        log().i("[SessionReplay] Calling 'enable', textMasking: [" + (replayConfig != null && replayConfig.textMaskingEnabled) + "]");
        if (countlyConfig == null) {
            log().w("[SessionReplay] enable, omitting the call, the config is null");
            return;
        }
        config.set(replayConfig != null ? replayConfig : new SessionReplayConfig());
        countlyConfig.setSessionReplayHooks(hooks);
    }

    /**
     * Lets Session Replay record again after {@link #stop()}. It records by itself after the SDK starts, so this is
     * only needed after a stop call.
     *
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void start() {
        log().i("[SessionReplay] Calling 'start'");
        SessionReplayController current = hooks.controller.get();
        if (current == null) {
            logNotStarted("start");
            return;
        }
        current.start();
    }

    /**
     * Stops recording until {@link #start()} is called. Recordings in progress are closed and sent.
     *
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void stop() {
        log().i("[SessionReplay] Calling 'stop'");
        SessionReplayController current = hooks.controller.get();
        if (current == null) {
            logNotStarted("stop");
            return;
        }
        current.stop();
    }

    /**
     * Sends the last seconds of the screen as a recording, as a trigger set in the SDK behavior settings would.
     *
     * @param reason a short name for why the recording is sent, shown with it on the dashboard
     * @return the ID of the recording, or null when nothing is recorded now or the daily limit is reached
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    @Nullable public String sendRecording(@Nullable String reason) {
        log().i("[SessionReplay] Calling 'sendRecording', reason: [" + reason + "]");
        SessionReplayController current = hooks.controller.get();
        if (current == null) {
            logNotStarted("sendRecording");
            return null;
        }
        return current.sendRecording(reason);
    }

    /**
     * Hides the text of a view and of the views inside it in recordings. The view is still drawn.
     *
     * @param view the view to mask. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void maskView(@Nullable View view) {
        if (canMarkView(view, "maskView")) {
            SessionReplayMarks.setMasked(view, true);
        }
    }

    /**
     * Records the text of a view masked with {@link #maskView(View)} again. A view inside a masked view stays masked.
     *
     * @param view the view to unmask. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void unmaskView(@Nullable View view) {
        if (canMarkView(view, "unmaskView")) {
            SessionReplayMarks.setMasked(view, false);
        }
    }

    /**
     * Records the text of a view and of the views inside it where every text is masked. What a user types, what is masked
     * or blocked, and the screens the SDK behavior settings name stay hidden, and an email, a card number, an IBAN or a
     * phone number is recorded only as what it is.
     *
     * @param view the view to show. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void showView(@Nullable View view) {
        if (canMarkView(view, "showView")) {
            SessionReplayMarks.setShown(view, true);
        }
    }

    /**
     * Takes back {@link #showView(View)}: the text of the view is masked again where every text is.
     *
     * @param view the view to no longer show. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void unshowView(@Nullable View view) {
        if (canMarkView(view, "unshowView")) {
            SessionReplayMarks.setShown(view, false);
        }
    }

    /**
     * Replaces a view and everything inside it with an empty box in recordings.
     *
     * @param view the view to block. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void blockView(@Nullable View view) {
        if (canMarkView(view, "blockView")) {
            SessionReplayMarks.setBlocked(view, true);
        }
    }

    /**
     * Records a view blocked with {@link #blockView(View)} again. A view inside a blocked view stays blocked.
     *
     * @param view the view to unblock. A null view is ignored with a warning.
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public void unblockView(@Nullable View view) {
        if (canMarkView(view, "unblockView")) {
            SessionReplayMarks.setBlocked(view, false);
        }
    }

    /**
     * Logs a call that marks a view and says whether it can go on.
     *
     * @param view the view the call marks
     * @param caller the name of the call
     * @return false when the view is null
     */
    private boolean canMarkView(@Nullable View view, @NonNull String caller) {
        log().i("[SessionReplay] Calling '" + caller + "', viewClass: [" + (view != null ? view.getClass().getSimpleName() : "null") + "]");
        if (view == null) {
            log().w("[SessionReplay] " + caller + ", omitting the call, the view is null");
            return false;
        }
        return true;
    }

    /**
     * Warns that a call needs the SDK instance to be started with Session Replay enabled.
     *
     * @param caller the name of the call
     */
    private void logNotStarted(@NonNull String caller) {
        log().w("[SessionReplay] " + caller + ", omitting the call, Session Replay has not started: enable it on the config and initialise the SDK");
    }

    /**
     * The logger of the SDK instance once it started, else the logger of the shared SDK instance.
     *
     * @return the logger
     */
    @NonNull private ModuleLog log() {
        SessionReplayHost host = hooks.host.get();
        return host != null ? host.log() : Countly.sharedInstance().L;
    }

    /** What the SDK tells Session Replay, and what the recorder reads of the app's windows */
    private final class Hooks implements SessionReplayHooks, ScreenSource {
        final AtomicReference<SessionReplayHost> host = new AtomicReference<>();
        final AtomicReference<SessionReplayController> controller = new AtomicReference<>();
        @Nullable private WeakReference<Activity> resumedActivity;

        @Override public void onStart(@NonNull SessionReplayHost startedHost) {
            host.set(startedHost);
            SessionReplayController started = new SessionReplayController(startedHost.context(), startedHost, this, startedHost.storageDirectory(), config.get().textMaskingEnabled);
            controller.set(started);
            // an SDK started after the screen was opened hears of its activity before this library starts
            Activity activity = resumedActivity != null ? resumedActivity.get() : null;
            if (activity != null) {
                started.onActivityResumed();
            } else {
                started.ensureCapture();
            }
        }

        @Override public void onActivityResumed(@NonNull Activity activity) {
            resumedActivity = new WeakReference<>(activity);
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onActivityResumed();
            }
        }

        @Override public void onActivityStopped(@NonNull Activity activity) {
            Activity resumed = resumedActivity != null ? resumedActivity.get() : null;
            // when another activity of the app took over, it was resumed before this one stopped; an activity that stops
            // to be made again, as after a rotation, leaves the app on the screen
            if (activity == resumed && !activity.isChangingConfigurations()) {
                resumedActivity = null;
                SessionReplayController current = controller.get();
                if (current != null) {
                    current.onAppBackgrounded();
                }
            }
        }

        @Override public void onActivityDestroyed(@NonNull Activity activity) {
            if (resumedActivity != null && resumedActivity.get() == activity) {
                resumedActivity = null;
            }
        }

        @Override public boolean onTouch(@NonNull MotionEvent event, @NonNull Window window) {
            SessionReplayController current = controller.get();
            return current != null && current.onTouch(event, window);
        }

        @Override public void onTap(@NonNull View element, @NonNull Map<String, Object> segmentation, long timestampMs) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onTap(element, segmentation, timestampMs);
            }
        }

        @Override public void onConsentChanged(boolean given) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onConsentChanged(given);
            }
        }

        @Override public void onSettingsChanged() {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.ensureCapture();
            }
        }

        @Override public void onDeviceIdChanged(boolean withoutMerge) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onDeviceIdChanged(withoutMerge);
            }
        }

        @Override public void onDeviceIdMerged(@NonNull String oldDeviceId, @NonNull String newDeviceId) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onDeviceIdMerged(oldDeviceId, newDeviceId);
            }
        }

        @Override public void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onEventRecorded(key, segmentation);
            }
        }

        @Override public void onViewStarted(@NonNull String viewName) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onViewStarted(viewName);
            }
        }

        @Override public void onErrorRecorded(boolean fatal) {
            SessionReplayController current = controller.get();
            if (current != null) {
                current.onErrorRecorded(fatal);
            }
        }

        @Override public void onHalt(boolean clearStoredData) {
            SessionReplayController current = controller.getAndSet(null);
            if (current != null) {
                current.shutdown(clearStoredData);
            }
            resumedActivity = null;
            host.set(null);
        }

        @Override @NonNull public List<View> windowRoots() {
            List<View> roots = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // every window of the app, dialogs and menus too, in the order they were added
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (root != null && root.isAttachedToWindow() && root.getWindowVisibility() == View.VISIBLE && root.getVisibility() == View.VISIBLE) {
                        roots.add(root);
                    }
                }
                return roots;
            }

            Activity activity = resumedActivity != null ? resumedActivity.get() : null;
            if (activity != null && activity.getWindow() != null) {
                roots.add(activity.getWindow().getDecorView());
            }
            return roots;
        }

        @Override @NonNull public String currentViewName() {
            SessionReplayHost current = host.get();
            String name = current != null ? current.currentViewName() : "";
            if (!name.isEmpty()) {
                return name;
            }
            Activity activity = resumedActivity != null ? resumedActivity.get() : null;
            return activity != null ? activity.getClass().getSimpleName() : "";
        }

        @Override @NonNull public String namedScreen() {
            SessionReplayHost current = host.get();
            return current != null ? current.namedScreen() : "";
        }

        @Override public int namedScreenCount() {
            SessionReplayHost current = host.get();
            return current != null ? current.namedScreenCount() : 0;
        }
    }
}
