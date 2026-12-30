package ly.count.android.sdk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

@SuppressLint("ViewConstructor")
class ContentOverlayView extends FrameLayout {

    WebView webView;
    TransparentActivityConfig configPortrait;
    TransparentActivityConfig configLandscape;
    int currentOrientation;
    // The host screen's size the overlay is laid out for, in dp. Folding or unfolding a foldable changes it
    // and keeps the orientation.
    private int currentScreenWidthDp;
    private int currentScreenHeightDp;
    // Owning Countly instance. Content/feedback events recorded from the overlay and its request
    // flushes must go to the instance that opened the overlay, not to Countly.sharedInstance()
    // (which would route every instance's content events into the default instance's queue).
    @NonNull private final Countly cly;
    private ContentCallback contentCallback;
    private final Set<String> allowedLinkSchemes;
    private final ContentUrlHandler contentUrlHandler;
    private Runnable onCloseRunnable;
    private Runnable onWidgetCancelRunnable;
    private boolean isClosed = false;

    // Process-global presentation guard. The content and feedback modules are per-instance, but the
    // overlay is bound to the single foreground Activity, so at most ONE content/feedback overlay may
    // be presented at a time across ALL instances. Claimed in attachToActivity, released in
    // close()/destroy() - never on background detach (the overlay is still the active presentation
    // while backgrounded).
    private static ContentOverlayView presentedOverlay;

    /**
     * @return true if any content or feedback overlay is currently presented, on any instance.
     */
    static boolean isOverlayPresented() {
        return presentedOverlay != null && !presentedOverlay.isClosed;
    }

    /**
     * @return true if an overlay OTHER than {@code self} is currently presented. This lets an
     * instance refresh or replace its own overlay while still being blocked from stacking on top of a
     * different instance's (or the other module's) overlay.
     */
    static boolean isOtherOverlayPresented(ContentOverlayView self) {
        return presentedOverlay != null && presentedOverlay != self && !presentedOverlay.isClosed;
    }

    private void releasePresentationGuard() {
        if (presentedOverlay == this) {
            presentedOverlay = null;
        }
    }

    /**
     * The guard is claimed in {@link #attachToActivity(Activity)} before the window attach, so that a
     * second overlay can not slip in mid-attach. If the attach then fails there is no presentation to
     * protect, and holding the guard would block every later content and feedback overlay in the
     * process for good - so hand it back on every failure path.
     */
    private void abandonFailedAttach(@NonNull String reason) {
        // A refresh of an already-attached overlay can also fail. The overlay is still a live window in
        // that case, so it IS the active presentation: keep the guard, and above all do not touch
        // isAddedToWindow, or removeFromWindow() would later skip the real window and orphan it.
        if (isAddedToWindow) {
            Log.w(Countly.TAG, "[ContentOverlayView] attach step failed (" + reason + ") while still attached, keeping the presentation guard");
            return;
        }

        releasePresentationGuard();
        Log.w(Countly.TAG, "[ContentOverlayView] attach failed (" + reason + "), released the presentation guard");
    }
    private Activity currentHostActivity;
    private WindowManager windowManager;
    private boolean isAddedToWindow = false;
    private boolean isContentLoaded = false;
    private CountlyWebViewClient webViewClient;
    private int savedSystemUiVisibility = -1;
    private boolean isImmersiveModeActive = false;
    private ComponentCallbacks orientationCallback;
    private Application.ActivityLifecycleCallbacks activityLifecycleCallbacks;

    /** The host window's decor view while the overlay is in that window, see followHostLayout. */
    private View hostDecorView;

    /** Checks the host's orientation on every layout pass of the host window, see followHostLayout. */
    private final View.OnLayoutChangeListener hostLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
        Activity host = currentHostActivity;
        if (host != null) {
            syncScreenWithHost(host, "host layout");
        }
    };

    // Returns a Context suitable for constructing the overlay's Views without retaining
    // a strong Java reference to the constructing Activity:
    //   - Pre-API 30: Application context (no StrictMode UI-context check exists).
    //   - API 30+: createConfigurationContext from the Activity. The returned ContextImpl is a
    //     lightweight wrapper that does not strongly retain the Activity instance — only an
    //     IBinder activity token, which does not pin the Activity for GC.
    // It keeps the Activity's UI context status, which StrictMode#detectIncorrectContextUse requires of Views built on it.
    @NonNull
    private static Context resolveOverlayContext(@NonNull Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                return activity.createConfigurationContext(activity.getResources().getConfiguration());
            } catch (Throwable ignored) {
                // Fall back to Application context if config-context creation fails.
            }
        }
        return activity.getApplicationContext();
    }

    @SuppressLint("SetJavaScriptEnabled") ContentOverlayView(@NonNull Countly cly,
        @NonNull Activity activity,
        @NonNull TransparentActivityConfig portrait,
        @NonNull TransparentActivityConfig landscape,
        int orientation,
        @Nullable ContentCallback callback,
        @NonNull Runnable onClose,
        @Nullable Set<String> allowedLinkSchemes,
        @Nullable ContentUrlHandler contentUrlHandler) {
        // View.mContext must not pin the constructing activity (overlay outlives activity
        // transitions; window attachment uses currentHostActivity). On API 30+ we additionally
        // need a UI context to satisfy StrictMode#detectIncorrectContextUse — see
        // resolveOverlayContext above.
        super(resolveOverlayContext(activity));

        this.cly = cly;
        this.configPortrait = portrait;
        this.configLandscape = landscape;
        this.currentOrientation = orientation;
        Configuration hostConfiguration = activity.getResources().getConfiguration();
        this.currentScreenWidthDp = hostConfiguration.screenWidthDp;
        this.currentScreenHeightDp = hostConfiguration.screenHeightDp;
        this.contentCallback = callback;
        this.onCloseRunnable = onClose;
        this.currentHostActivity = activity;
        // Defensive copy so a later config change cannot retroactively alter this overlay's policy.
        this.allowedLinkSchemes = allowedLinkSchemes == null ? null : new HashSet<>(allowedLinkSchemes);
        this.contentUrlHandler = contentUrlHandler;

        setBackgroundColor(Color.TRANSPARENT);
        setClickable(false);
        setFocusable(false);

        // Recalculate safe area offsets using Activity context (may have been calculated with app context)
        TransparentActivityConfig config = getCurrentConfig();
        if (config.useSafeArea) {
            recalculateSafeAreaOffsets(activity);
            config = getCurrentConfig();
        }
        config = setupConfig(activity, config);

        webView = createWebView(activity, config);
        LayoutParams webParams = new LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        addView(webView, webParams);

        // Register for configuration changes via application context since
        // WindowManager views don't receive onConfigurationChanged through the view hierarchy
        registerOrientationCallback(activity);
        registerActivityLifecycleCallback(activity);
    }

    private void registerActivityLifecycleCallback(@NonNull Activity activity) {
        unregisterActivityLifecycleCallback();
        activityLifecycleCallbacks = new OverlayLifecycleCallbacks(this);
        activity.getApplication().registerActivityLifecycleCallbacks(activityLifecycleCallbacks);
    }

    /**
     * Static class to avoid implicit this$0 reference to the outer ContentOverlayView.
     * Anonymous-inner-class callbacks registered with Application#mActivityLifecycleCallbacks
     * leak the outer instance for the entire process lifetime if any future code path drops
     * the overlay without invoking destroy()/close(). The WeakReference + self-cleanup pattern
     * lets the overlay be GC'd as soon as nothing else holds a strong ref to it; the dormant
     * callback then removes itself from the Application's list on its next invocation.
     *
     * NOTE on two separate, non-fixable LeakCanary reports — both architectural, neither
     * is true memory growth:
     *
     * 1. System-singleton reattachment retention: when the same overlay is shown across
     * multiple activity transitions (View.mWindowAttachCount grows), various Android
     * system singletons hold a reference to the currently-attached ViewRootImpl. The
     * two retainers we've observed are InputMethodManager#mCurRootView (set when the
     * user types into the WebView) and WindowManagerGlobal#mRoots (the process-wide
     * list of attached ViewRootImpls, always populated for any attached window).
     * LeakCanary may report the overlay as "leaking" while its own analyzer also
     * reports the View is currently attached — that combination is the heuristic
     * false-positive signal (one overlay reused, not N overlays leaked). Both
     * references are released by the framework when the overlay's window is detached
     * or rebound to another window.
     *
     * 2. ModuleContent.contentOverlay retention while backgrounded: when no activities
     * are visible, ModuleContent.onActivityStopped(count=0) calls detachFromWindow on
     * the overlay (to avoid WindowLeaked) but intentionally keeps the contentOverlay
     * field non-null so the same instance can be re-attached when the user returns.
     * LeakCanary sees a detached View still strongly referenced through the Countly
     * singleton and reports a "leak". This is bounded (single field, one overlay
     * instance) and released the next time ModuleContent replaces or clears the cached
     * overlay reference. Not a growing-over-time leak — intentional caching for the
     * user-returns-to-same-content UX. Process kill (SIGKILL) reclaims it along with
     * everything else, so persistence-on-kill is a non-concern.
     */
    private static final class OverlayLifecycleCallbacks implements Application.ActivityLifecycleCallbacks {
        private final WeakReference<ContentOverlayView> overlayRef;

        OverlayLifecycleCallbacks(@NonNull ContentOverlayView overlay) {
            this.overlayRef = new WeakReference<>(overlay);
        }

        /** Returns the overlay if still alive; otherwise self-unregisters and returns null. */
        @Nullable
        private ContentOverlayView resolveOrCleanup(@NonNull Activity a) {
            ContentOverlayView overlay = overlayRef.get();
            if (overlay == null) {
                try {
                    a.getApplication().unregisterActivityLifecycleCallbacks(this);
                } catch (Exception ignored) {
                    // Application may already be tearing down; safe to ignore.
                }
            }
            return overlay;
        }

        @Override public void onActivityCreated(@NonNull Activity a, @Nullable android.os.Bundle b) {
        }

        @Override public void onActivityStarted(@NonNull Activity a) {
            // Probe in start callbacks too so dead callbacks don't linger across activity navigations.
            resolveOrCleanup(a);
        }

        @Override public void onActivityResumed(@NonNull Activity a) {
        }

        @Override public void onActivityPaused(@NonNull Activity a) {
        }

        @Override
        public void onActivityStopped(@NonNull Activity a) {
            ContentOverlayView overlay = resolveOrCleanup(a);
            if (overlay == null) {
                return;
            }
            if (a == overlay.currentHostActivity && overlay.isAddedToWindow && a.isFinishing()) {
                Log.d(Countly.TAG, "[ContentOverlayView] onActivityStopped, host activity is finishing, removing from window");
                overlay.removeFromWindow();
            }
        }

        @Override public void onActivitySaveInstanceState(@NonNull Activity a, @NonNull android.os.Bundle b) {
        }

        @Override
        public void onActivityDestroyed(@NonNull Activity a) {
            ContentOverlayView overlay = resolveOrCleanup(a);
            if (overlay == null) {
                return;
            }
            if (a == overlay.currentHostActivity) {
                if (overlay.isAddedToWindow) {
                    Log.d(Countly.TAG, "[ContentOverlayView] onActivityDestroyed, host activity destroyed, removing from window");
                    overlay.removeFromWindow();
                }
                // Drop the strong reference to the destroyed activity so it can be GC'd.
                // The overlay is reattached via ModuleContent.onActivityStarted, which calls attachToActivity()
                // and re-sets currentHostActivity for the next host.
                overlay.currentHostActivity = null;

                // without activity starts nothing reattaches the overlay, and it would hold the one-at-a-time guard for good
                if (!overlay.cly.applicationClassProvided && !overlay.cly.calledAtLeastOnceOnStart) {
                    Log.d(Countly.TAG, "[ContentOverlayView] onActivityDestroyed, the owning instance can not reattach the overlay, closing it");
                    overlay.close(new HashMap<>());
                }
            }
        }
    }

    private void unregisterActivityLifecycleCallback() {
        if (activityLifecycleCallbacks != null) {
            try {
                ((Application) getContext().getApplicationContext())
                    .unregisterActivityLifecycleCallbacks(activityLifecycleCallbacks);
            } catch (Exception e) {
                Log.w(Countly.TAG, "[ContentOverlayView] unregisterActivityLifecycleCallback, failed", e);
            }
            activityLifecycleCallbacks = null;
        }
    }

    private void registerOrientationCallback(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        orientationCallback = new OverlayComponentCallbacks(this, appContext);
        appContext.registerComponentCallbacks(orientationCallback);
    }

    /**
     * Static class to avoid implicit this$0 reference to the outer ContentOverlayView.
     * Same leak-avoidance pattern as OverlayLifecycleCallbacks — see that class for details.
     */
    private static final class OverlayComponentCallbacks implements ComponentCallbacks {
        private final WeakReference<ContentOverlayView> overlayRef;
        private final WeakReference<Context> appContextRef;

        OverlayComponentCallbacks(@NonNull ContentOverlayView overlay, @NonNull Context appContext) {
            this.overlayRef = new WeakReference<>(overlay);
            this.appContextRef = new WeakReference<>(appContext);
        }

        @Override
        public void onConfigurationChanged(@NonNull Configuration newConfig) {
            ContentOverlayView overlay = overlayRef.get();
            if (overlay == null) {
                Context appContext = appContextRef.get();
                if (appContext != null) {
                    try {
                        appContext.unregisterComponentCallbacks(this);
                    } catch (Exception ignored) {
                        // App may be tearing down; safe to ignore.
                    }
                }
                return;
            }
            if (overlay.isClosed) {
                return;
            }

            Activity activity = overlay.currentHostActivity;
            if (activity != null && !activity.isFinishing()) {
                overlay.syncScreenWithHost(activity, "configuration change");
            }
        }

        @Override
        public void onLowMemory() {
            // no-op
        }
    }

    private void unregisterOrientationCallback() {
        if (orientationCallback != null) {
            getContext().getApplicationContext().unregisterComponentCallbacks(orientationCallback);
            orientationCallback = null;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            // Forward back press to the host activity so normal navigation works
            Activity activity = currentHostActivity;
            if (activity != null && !activity.isFinishing()) {
                return activity.dispatchKeyEvent(event);
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // Dynamically transfer IME focus between the overlay and the host activity:
        //   - ACTION_OUTSIDE (delivered because of FLAG_WATCH_OUTSIDE_TOUCH): user
        //     touched outside the overlay's bounds; the touch already passed through
        //     to the activity via FLAG_NOT_TOUCH_MODAL, but we additionally restore
        //     FLAG_NOT_FOCUSABLE so the activity's EditText can claim IME focus.
        //   - ACTION_DOWN (touch inside the overlay's bounds): clear FLAG_NOT_FOCUSABLE
        //     so the WebView's form fields can bring up the keyboard.
        // Consumes nothing; existing touch handling (WebView, etc.) continues normally.
        if (ev.getAction() == MotionEvent.ACTION_OUTSIDE) {
            setWindowFocusable(false);
            return true;
        }
        if (ev.getAction() == MotionEvent.ACTION_DOWN) {
            setWindowFocusable(true);
        }
        return super.dispatchTouchEvent(ev);
    }

    private void setWindowFocusable(boolean focusable) {
        if (!isAddedToWindow || windowManager == null) {
            return;
        }
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) getLayoutParams();
            if (lp == null) {
                return;
            }
            boolean alreadyFocusable = (lp.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0;
            if (alreadyFocusable == focusable) {
                return;
            }
            if (focusable) {
                lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            } else {
                lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            }
            windowManager.updateViewLayout(this, lp);
        } catch (Exception e) {
            Log.w(Countly.TAG, "[ContentOverlayView] setWindowFocusable, failed to update flags", e);
        }
    }

    private TransparentActivityConfig getCurrentConfig() {
        if (currentOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            return configLandscape;
        }
        return configPortrait;
    }

    @SuppressWarnings("deprecation")
    private WindowManager.LayoutParams createWindowParams(@NonNull Activity activity, @NonNull TransparentActivityConfig config) {
        // The server places content within the area the SDK reported, which starts at these offsets.
        int adjustedX = config.x;
        int adjustedY = config.y;

        if (config.leftOffset > 0) {
            adjustedX += config.leftOffset;
            Log.d(Countly.TAG, "[ContentOverlayView] createWindowParams, adjusting x from [" + config.x + "] to [" + adjustedX + "] (leftOffset: " + config.leftOffset + ")");
        }
        if (config.topOffset > 0) {
            adjustedY += config.topOffset;
            Log.d(Countly.TAG, "[ContentOverlayView] createWindowParams, adjusting y from [" + config.y + "] to [" + adjustedY + "] (topOffset: " + config.topOffset + ")");
        }

        // FLAG_NOT_FOCUSABLE: overlay does NOT grab IME focus by default, so the
        //   underlying Activity's EditText can receive keyboard input even while the
        //   overlay is shown. Toggled off in dispatchTouchEvent on inside touches so
        //   the WebView's <input>/<textarea> can still bring up the keyboard.
        // FLAG_WATCH_OUTSIDE_TOUCH: deliver an ACTION_OUTSIDE event to the overlay
        //   when the user touches outside its bounds, so we can return focus to the
        //   non-focusable state. The actual touch still passes through to the host
        //   activity via FLAG_NOT_TOUCH_MODAL.
        int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;

        if (!isContentLoaded) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
            config.width,
            config.height,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            flags,
            PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = adjustedX;
        params.y = adjustedY;
        params.token = activity.getWindow().getAttributes().token;
        return params;
    }

    void attachToActivity(@NonNull Activity activity) {
        if (isClosed) {
            Log.w(Countly.TAG, "[ContentOverlayView] attachToActivity, overlay is closed, skipping");
            return;
        }

        if (activity.isFinishing() || activity.isDestroyed()) {
            Log.w(Countly.TAG, "[ContentOverlayView] attachToActivity, activity is finishing or destroyed, skipping");
            return;
        }

        Window window = activity.getWindow();
        if (window == null) {
            Log.w(Countly.TAG, "[ContentOverlayView] attachToActivity, activity window is null, skipping");
            return;
        }

        // The guard is the single definition of "at most one content or feedback overlay at a time".
        // Enforce it here too, not only at the two module call sites: the modules re-attach their cached
        // overlay when the app returns to the foreground without re-checking, so an overlay that was
        // never shown (or whose earlier attach failed) could otherwise steal the presentation from the
        // overlay that is actually on screen. Self-aware, so refreshing the presenting overlay is fine.
        if (isOtherOverlayPresented(this)) {
            Log.w(Countly.TAG, "[ContentOverlayView] attachToActivity, another content or feedback overlay is already presented, skipping");
            return;
        }

        // Claim the process-global presentation guard: from here this overlay is the active
        // presentation (idempotent across background/foreground reattaches).
        presentedOverlay = this;

        // Anything thrown while measuring or attaching would otherwise strand the guard, blocking every
        // later content and feedback overlay in the process. Release and rethrow so behaviour is unchanged.
        try {
            attachToActivityInternal(activity);
        } catch (RuntimeException | Error t) {
            abandonFailedAttach("unexpected " + t.getClass().getSimpleName() + " during attach");
            throw t;
        }
    }

    private void attachToActivityInternal(@NonNull Activity activity) {
        // Check if we're already attached to this activity
        if (currentHostActivity == activity && isAddedToWindow) {
            // Still check for orientation changes — WindowManager views don't get onConfigurationChanged
            syncScreenWithHost(activity, "reattach");
            if (isImmersiveModeActive) {
                applyImmersiveFlags(activity);
            }
            return;
        }

        currentHostActivity = activity;

        boolean screenChanged = adoptHostScreen(activity.getResources().getConfiguration());

        TransparentActivityConfig config = getCurrentConfig();
        if (config.useSafeArea) {
            recalculateSafeAreaOffsets(activity);
            config = getCurrentConfig();
        }
        config = setupConfig(activity, config);

        WindowManager.LayoutParams wmParams = createWindowParams(activity, config);

        // Window token is immutable after addView — must remove+add to change activity.
        // This happens during the activity transition animation so the user doesn't
        // perceive the single-frame remove/add.
        removeFromWindow();
        addToWindow(activity, wmParams, config, screenChanged);
    }

    private void addToWindow(@NonNull Activity activity, @NonNull WindowManager.LayoutParams wmParams,
        @NonNull TransparentActivityConfig config, boolean screenChanged) {
        WindowManager wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            Log.w(Countly.TAG, "[ContentOverlayView] addToWindow, WindowManager is null, skipping");
            isAddedToWindow = false;
            abandonFailedAttach("no WindowManager");
            return;
        }

        windowManager = wm;

        // Try to add immediately — if the token is valid, this avoids a frame delay
        try {
            wmParams.token = activity.getWindow().getAttributes().token;
            windowManager.addView(this, wmParams);
            isAddedToWindow = true;
            onWindowAttached(activity, config, screenChanged);
        } catch (WindowManager.BadTokenException e) {
            // Token not ready yet — post to decor view to retry on next frame
            Log.w(Countly.TAG, "[ContentOverlayView] addToWindow, token not ready, retrying on next frame");
            View decor = activity.getWindow().getDecorView();
            decor.post(() -> {
                if (isClosed || isAddedToWindow) {
                    //close()/destroy() already released the guard, or another attach won the race
                    return;
                }
                if (activity.isFinishing()) {
                    abandonFailedAttach("host activity finished before the retry");
                    return;
                }
                try {
                    wmParams.token = activity.getWindow().getAttributes().token;
                    windowManager.addView(this, wmParams);
                    isAddedToWindow = true;
                    onWindowAttached(activity, config, screenChanged);
                } catch (Exception e2) {
                    Log.e(Countly.TAG, "[ContentOverlayView] addToWindow, retry also failed", e2);
                    isAddedToWindow = false;
                    abandonFailedAttach("retry threw " + e2.getClass().getSimpleName());
                }
            });
        } catch (Exception e) {
            Log.e(Countly.TAG, "[ContentOverlayView] addToWindow, failed to add view", e);
            isAddedToWindow = false;
            abandonFailedAttach("addView threw " + e.getClass().getSimpleName());
        }
    }

    private void onWindowAttached(@NonNull Activity activity, @NonNull TransparentActivityConfig config, boolean screenChanged) {
        hideKeyboard(activity);

        if (!config.useSafeArea) {
            enterImmersiveMode(activity);
        }

        Log.d(Countly.TAG, "[ContentOverlayView] onWindowAttached, attached to [" + activity.getClass().getSimpleName() + "], orientation: [" + currentOrientation + "], size: [" + config.width + "x" + config.height + "]");

        if (screenChanged) {
            notifyWebViewOfResize(activity);
        }

        followHostLayout(activity);
    }

    private void enableTouchInteraction() {
        if (!isAddedToWindow || windowManager == null) {
            return;
        }
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) getLayoutParams();
            if (lp != null && (lp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
                lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                windowManager.updateViewLayout(this, lp);
            }
        } catch (Exception e) {
            Log.w(Countly.TAG, "[ContentOverlayView] enableTouchInteraction, failed to update flags", e);
        }
    }

    private void removeFromWindow() {
        stopFollowingHostLayout();
        if (isAddedToWindow && windowManager != null) {
            // Expedite any pending scrollbar-fade Runnables: scrolling inside the WebView
            // schedules a ScrollabilityCache fade Runnable on the main MessageQueue. If
            // the View is detached before that Runnable fires, the pending Message keeps
            // ViewRootImpl alive (and through it, this overlay) for the platform's
            // scrollbar-fade window — visible as a transient leak under repeated show/close
            // cycles. Calling awakenScrollBars(0) re-schedules the existing fade with zero
            // delay, so the Message drains on the next message-loop iteration and the View
            // becomes GC-eligible promptly. No-op if mScrollCache wasn't created (no scrolling
            // occurred). Only the WebView can have a scroll cache here — the FrameLayout
            // itself is non-scrollable.
            if (webView instanceof CountlyWebView) {
                try {
                    ((CountlyWebView) webView).expediteScrollbarFade();
                } catch (Exception e) {
                    // Best-effort drain; if this ever throws, leave a breadcrumb so a future
                    // regression doesn't silently re-introduce the transient ViewRoot retention.
                    Log.w(Countly.TAG, "[ContentOverlayView] removeFromWindow, scrollbar fade expedite failed", e);
                }
            }

            try {
                // Use removeViewImmediate for synchronous removal to prevent WindowLeaked.
                // WindowManager.removeView() is async (posts MSG_DIE), so the view may still
                // be registered when Activity.performDestroy() checks for leaked windows.
                java.lang.reflect.Method removeImmediate =
                    windowManager.getClass().getMethod("removeViewImmediate", View.class);
                removeImmediate.invoke(windowManager, this);
            } catch (Exception e) {
                try {
                    windowManager.removeView(this);
                } catch (Exception e2) {
                    Log.w(Countly.TAG, "[ContentOverlayView] removeFromWindow, failed to remove view", e2);
                }
            }
            isAddedToWindow = false;
        }
    }

    /**
     * Removes the overlay from WindowManager without destroying it.
     * Called when no activities are visible (e.g., app sent to background or killed from recents)
     * to prevent WindowLeaked errors. The overlay can be re-attached via attachToActivity()
     * when an activity becomes available again.
     */
    void detachFromWindow() {
        Log.d(Countly.TAG, "[ContentOverlayView] detachFromWindow, removing from window");
        removeFromWindow();
    }

    private TransparentActivityConfig setupConfig(@NonNull Context context, @NonNull TransparentActivityConfig config) {
        TransparentActivityConfig result = config.copy();

        if (!result.useSafeArea) {
            // full screen content is laid out for the area the SDK reports, which leaves out the display cutout
            final Point origin = new Point();
            final DisplayMetrics metrics = UtilsDevice.getDisplayMetrics(context, origin);
            result.leftOffset = origin.x;
            result.topOffset = origin.y;
            if (result.width < 1) {
                result.width = metrics.widthPixels;
            }
            if (result.height < 1) {
                result.height = metrics.heightPixels;
            }
            result.width = reachAreaEnd(Math.max(result.x, 0), result.width, metrics.widthPixels, metrics.density);
            result.height = reachAreaEnd(Math.max(result.y, 0), result.height, metrics.heightPixels, metrics.density);
        } else {
            // Clamp dimensions on the copy so content doesn't exceed the safe area.
            // This must be done here (not on the original configs) because SafeAreaCalculator
            // can return stale WindowMetrics during orientation transitions.
            SafeAreaDimensions safeArea = SafeAreaCalculator.calculateSafeAreaDimensions(context, cly.L);
            boolean isLandscape = currentOrientation == Configuration.ORIENTATION_LANDSCAPE;
            int safeWidth = isLandscape ? safeArea.landscapeWidth : safeArea.portraitWidth;
            int safeHeight = isLandscape ? safeArea.landscapeHeight : safeArea.portraitHeight;

            if (result.width < 1 || result.width > safeWidth) {
                result.width = safeWidth;
            }
            if (result.height < 1 || result.height > safeHeight) {
                result.height = safeHeight;
            }
            float density = context.getResources().getDisplayMetrics().density;
            result.width = reachAreaEnd(Math.max(result.x, 0), result.width, safeWidth, density);
            result.height = reachAreaEnd(Math.max(result.y, 0), result.height, safeHeight, density);
        }

        if (result.x < 1) {
            result.x = 0;
        }
        if (result.y < 1) {
            result.y = 0;
        }

        return result;
    }

    /**
     * Stretches a window that ends within one dp, rounded up, of the end of the reported area to that end. The
     * SDK reports the area in whole dp, rounded down, so a window the server sizes to the area's end
     * falls up to a dp short of it and would leave a strip of the screen uncovered.
     * @param start where the window starts in the area, in pixels
     * @param length the window's length, in pixels
     * @param areaLength the area's length, in pixels
     * @param density the display density
     * @return the length to use, in pixels
     */
    private static int reachAreaEnd(int start, int length, int areaLength, float density) {
        int gap = areaLength - (start + length);
        return gap > 0 && gap <= Math.ceil(density) ? areaLength - start : length;
    }

    /**
     * Follows the layout passes of the host window while the overlay is in that window, so the overlay is
     * laid out again once the host has been laid out for a new orientation, whether the application's
     * configuration callback comes before or after that pass.
     * @param activity the host activity
     */
    private void followHostLayout(@NonNull Activity activity) {
        stopFollowingHostLayout();
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        hostDecorView = window.getDecorView();
        hostDecorView.addOnLayoutChangeListener(hostLayoutListener);
    }

    /** Stops following the layout passes of the host window and lets go of its decor view. */
    private void stopFollowingHostLayout() {
        if (hostDecorView != null) {
            hostDecorView.removeOnLayoutChangeListener(hostLayoutListener);
            hostDecorView = null;
        }
    }

    /**
     * Lays the overlay out for its host's screen when that is not the one it is laid out for: another
     * orientation, or the same orientation at another size, as when a foldable folds or unfolds. The
     * host's own configuration decides, not the one the application's configuration callback carries: the
     * host has its new configuration by the time its window is laid out for it, while the callback can
     * come before or after that.
     * @param activity the host activity
     * @param trigger what asked for the check, for the log
     */
    private void syncScreenWithHost(@NonNull Activity activity, @NonNull String trigger) {
        if (isClosed || !isAddedToWindow || windowManager == null || activity.isFinishing()) {
            return;
        }

        Configuration host = activity.getResources().getConfiguration();
        if (host.orientation == Configuration.ORIENTATION_UNDEFINED) {
            return;
        }
        if (isLaidOutFor(host)) {
            return;
        }
        Log.d(Countly.TAG, "[ContentOverlayView] syncScreenWithHost, " + trigger + ", screen changed from ["
            + describeScreen(currentOrientation, currentScreenWidthDp, currentScreenHeightDp) + "] to ["
            + describeScreen(host.orientation, host.screenWidthDp, host.screenHeightDp) + "]");
        adoptHostScreen(host);

        TransparentActivityConfig currentConfig = getCurrentConfig();
        if (currentConfig.useSafeArea) {
            recalculateSafeAreaOffsets(activity);
            currentConfig = getCurrentConfig();
        }
        currentConfig = setupConfig(activity, currentConfig);

        try {
            windowManager.updateViewLayout(this, createWindowParams(activity, currentConfig));
        } catch (Exception e) {
            Log.w(Countly.TAG, "[ContentOverlayView] syncScreenWithHost, failed to update layout", e);
        }

        notifyWebViewOfResize(activity);
    }

    /**
     * Takes the host's orientation and screen size as the ones the overlay is laid out for.
     * @param host the host activity's configuration
     * @return true when either differs from the one the overlay was laid out for
     */
    private boolean adoptHostScreen(@NonNull Configuration host) {
        boolean changed = !isLaidOutFor(host);
        currentOrientation = host.orientation;
        currentScreenWidthDp = host.screenWidthDp;
        currentScreenHeightDp = host.screenHeightDp;
        return changed;
    }

    /**
     * Whether the overlay is laid out for the host's orientation and screen size.
     * @param host the host activity's configuration
     * @return true when both match the ones the overlay was laid out for
     */
    private boolean isLaidOutFor(@NonNull Configuration host) {
        return host.orientation == currentOrientation
            && host.screenWidthDp == currentScreenWidthDp
            && host.screenHeightDp == currentScreenHeightDp;
    }

    /**
     * A screen as the log shows it.
     * @param orientation the Configuration orientation
     * @param widthDp the screen width in dp
     * @param heightDp the screen height in dp
     * @return "orientation O, WxH dp"
     */
    @NonNull
    private static String describeScreen(int orientation, int widthDp, int heightDp) {
        return "orientation " + orientation + ", " + widthDp + "x" + heightDp + " dp";
    }

    private void notifyWebViewOfResize(@NonNull Activity activity) {
        if (webView == null || isClosed) {
            return;
        }

        TransparentActivityConfig currentConfig = getCurrentConfig();
        float density = activity.getResources().getDisplayMetrics().density;
        int widthPx;
        int heightPx;

        if (currentConfig.useSafeArea) {
            SafeAreaDimensions safeArea = SafeAreaCalculator.calculateSafeAreaDimensions(activity, cly.L);
            if (currentOrientation == Configuration.ORIENTATION_LANDSCAPE) {
                widthPx = safeArea.landscapeWidth;
                heightPx = safeArea.landscapeHeight;
            } else {
                widthPx = safeArea.portraitWidth;
                heightPx = safeArea.portraitHeight;
            }
        } else {
            final DisplayMetrics metrics = UtilsDevice.getDisplayMetrics(activity);
            widthPx = metrics.widthPixels;
            heightPx = metrics.heightPixels;
        }

        int scaledWidth = Math.round(widthPx / density);
        int scaledHeight = Math.round(heightPx / density);
        webView.loadUrl("javascript:window.postMessage({type: 'resize', width: " + scaledWidth + ", height: " + scaledHeight + "}, '*');");
    }

    // --- URL Action Handling ---

    boolean contentUrlAction(String url, WebView view) {
        if (url == null || view == null || isClosed) {
            return false;
        }
        Log.d(Countly.TAG, "[ContentOverlayView] contentUrlAction, url: [" + url + "]");
        Map<String, Object> query = splitQuery(url);

        Object clyEvent = query.get("?cly_x_action_event");
        if (clyEvent == null || !clyEvent.equals("1")) {
            Log.w(Countly.TAG, "[ContentOverlayView] contentUrlAction, not a countly action event url");
            return false;
        }

        Object clyAction = query.get("action");
        if (clyAction instanceof String) {
            String action = (String) clyAction;
            switch (action) {
                case "event":
                    eventAction(query);
                    break;
                case "link":
                    linkAction(query);
                    break;
                case "resize_me":
                    resizeMeAction(query);
                    break;
                default:
                    Log.e(Countly.TAG, "[ContentOverlayView] contentUrlAction, unknown action:[" + action + "]");
                    break;
            }
        }

        if (query.containsKey("close") && Objects.equals(query.get("close"), "1")) {
            close(query);
        }

        return true;
    }

    void setOnWidgetCancelRunnable(@Nullable Runnable runnable) {
        this.onWidgetCancelRunnable = runnable;
    }

    boolean widgetUrlAction(String url, WebView view) {
        if (url == null || view == null || isClosed) {
            return false;
        }
        Map<String, Object> query = splitQuery(url);
        Object widgetCommand = query.get("?cly_widget_command");

        if (widgetCommand == null || !widgetCommand.equals("1")) {
            return false;
        }

        if (query.containsKey("close") && Objects.equals(query.get("close"), "1")) {
            close(query);

            if (onWidgetCancelRunnable != null) {
                onWidgetCancelRunnable.run();
            }
        }

        return true;
    }

    private void eventAction(Map<String, Object> query) {
        Log.i(Countly.TAG, "[ContentOverlayView] eventAction, event action detected");
        //a teardown on another thread stops the instance before the overlay's destroy reaches the main thread
        ModuleEvents.Events events = cly.events();
        ModuleRequestQueue.RequestQueue requestQueue = cly.requestQueue();
        if (events == null || requestQueue == null) {
            Log.w(Countly.TAG, "[ContentOverlayView] eventAction, the instance was stopped, ignoring the action");
            return;
        }

        // splitQuery only stores "event" as a JSONArray when its JSON validates; a malformed payload
        // from web content falls back to a raw String, so guard the cast (as resizeMeAction guards
        // resize_me) to keep a ClassCastException from propagating out of shouldOverrideUrlLoading.
        Object eventObj = query.get("event");
        if (eventObj instanceof JSONArray) {
            JSONArray event = (JSONArray) eventObj;
            for (int i = 0; i < event.length(); i++) {
                try {
                    JSONObject eventJson = event.getJSONObject(i);
                    Map<String, Object> segmentation = new HashMap<>();
                    JSONObject sgJson = eventJson.optJSONObject("sg");
                    JSONObject segmentationJson = eventJson.optJSONObject("segmentation");

                    if (sgJson != null) {
                        segmentationJson = sgJson;
                    }

                    if (segmentationJson == null) {
                        Log.w(Countly.TAG, "[ContentOverlayView] eventAction, missing segmentation data");
                        continue;
                    }

                    JSONArray names = segmentationJson.names();
                    if (names == null) {
                        continue;
                    }

                    for (int j = 0; j < names.length(); j++) {
                        String key = names.getString(j);
                        Object value = segmentationJson.get(key);
                        segmentation.put(key, value);
                    }

                    events.recordEvent(eventJson.get("key").toString(), ModuleContent.withGlobalContentSegmentation(cly, segmentation), 1, 0, contentEventDuration(eventJson));
                } catch (JSONException e) {
                    Log.e(Countly.TAG, "[ContentOverlayView] eventAction, Failed to parse event JSON", e);
                }
            }

            requestQueue.attemptToSendStoredRequests();
        }
    }

    /**
     * The duration a content event carries, in seconds.
     *
     * @param eventJson the event the content sent
     * @return its "dur" value when that is a finite, non-negative number, otherwise 0
     */
    private static double contentEventDuration(@NonNull JSONObject eventJson) {
        Object dur = eventJson.opt("dur");
        if (!(dur instanceof Number)) {
            return 0;
        }
        double seconds = ((Number) dur).doubleValue();
        return Double.isNaN(seconds) || Double.isInfinite(seconds) || seconds < 0 ? 0 : seconds;
    }

    private void startActivityFromOverlay(@NonNull Intent intent) {
        // Prefer the current host activity so the launched intent stays in the same task.
        // Fall back to Application context with NEW_TASK (mContext is App since the overlay
        // outlives activities), which is the only legal way to start an activity from a
        // non-activity context.
        Activity host = currentHostActivity;
        if (host != null && !host.isFinishing() && !host.isDestroyed()) {
            host.startActivity(intent);
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
        }
    }

    // Dispatches an ACTION_VIEW intent for a URL originating from web content, gated by the shared
    // scheme policy: with no allow-list the dangerous schemes (file/content/javascript/jar/zip/intent/data) are
    // blocked while http(s) and deep links are allowed; with an allow-list configured, only those
    // schemes pass. Component/selector and flags are cleared so the intent cannot be redirected to a
    // specific (possibly internal) target.
    private void startSafeExternalIntent(@NonNull String url) {
        // Give the app's content URL handler first refusal (e.g. to route its own deep link). If it
        // reports it handled the URL, the SDK does not dispatch an intent. A handler exception is
        // caught so it can never break link handling; on false/absent handler the SDK opens as usual.
        if (contentUrlHandler != null) {
            try {
                if (contentUrlHandler.onContentUrl(url)) {
                    Log.d(Countly.TAG, "[ContentOverlayView] startSafeExternalIntent, url handled by content URL handler: [" + url + "]");
                    return;
                }
            } catch (Throwable t) {
                Log.e(Countly.TAG, "[ContentOverlayView] startSafeExternalIntent, content URL handler threw", t);
            }
        }

        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (!Utils.isExternalSchemeAllowed(scheme, allowedLinkSchemes)) {
            Log.w(Countly.TAG, "[ContentOverlayView] startSafeExternalIntent, blocked link with disallowed scheme: [" + scheme + "]");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.setComponent(null);
        intent.setSelector(null);
        intent.setFlags(0);
        startActivityFromOverlay(intent);
    }

    private boolean linkAction(Map<String, Object> query) {
        Log.i(Countly.TAG, "[ContentOverlayView] linkAction, link action detected");
        if (!query.containsKey("link")) {
            return false;
        }
        Object link = query.get("link");
        if (!(link instanceof String)) {
            return false;
        }

        startSafeExternalIntent(link.toString());
        return true;
    }

    private void resizeMeAction(Map<String, Object> query) {
        Log.i(Countly.TAG, "[ContentOverlayView] resizeMeAction, resize_me action detected");
        if (!query.containsKey("resize_me")) {
            return;
        }
        Object resizeMe = query.get("resize_me");
        if (!(resizeMe instanceof JSONObject)) {
            return;
        }
        try {
            Activity activity = currentHostActivity;
            if (activity == null || activity.isFinishing()) {
                return;
            }

            float density = activity.getResources().getDisplayMetrics().density;
            JSONObject resizeMeJson = (JSONObject) resizeMe;
            JSONObject portrait = resizeMeJson.getJSONObject("p");
            JSONObject landscape = resizeMeJson.getJSONObject("l");

            configPortrait.x = (int) Math.ceil(portrait.getInt("x") * density);
            configPortrait.y = (int) Math.ceil(portrait.getInt("y") * density);
            configPortrait.width = (int) Math.ceil(portrait.getInt("w") * density);
            configPortrait.height = (int) Math.ceil(portrait.getInt("h") * density);

            configLandscape.x = (int) Math.ceil(landscape.getInt("x") * density);
            configLandscape.y = (int) Math.ceil(landscape.getInt("y") * density);
            configLandscape.width = (int) Math.ceil(landscape.getInt("w") * density);
            configLandscape.height = (int) Math.ceil(landscape.getInt("h") * density);

            resizeContentInternal(activity);
        } catch (JSONException e) {
            Log.e(Countly.TAG, "[ContentOverlayView] resizeMeAction, Failed to parse resize JSON", e);
        }
    }

    private void resizeContentInternal(@NonNull Activity activity) {
        if (!isAddedToWindow || windowManager == null) {
            return;
        }
        TransparentActivityConfig config = setupConfig(activity, getCurrentConfig());
        try {
            windowManager.updateViewLayout(this, createWindowParams(activity, config));
        } catch (Exception e) {
            Log.w(Countly.TAG, "[ContentOverlayView] resizeContentInternal, failed to update layout", e);
        }
    }

    // Reserved content-communication param keys. Their names are reserved: a value (a link, or a
    // segmentation string) that literally contains "&<key>=<something-that-validates>" may be
    // mis-split. This is documented for integrators.
    private static final String[] RESERVED_KEYS = {"action", "event", "resize_me", "close", "link"};

    // The whole action URL is already percent-decoded (CountlyWebViewClient), so values are in plain
    // form. Two params can carry a literal '&' in their value: "link" (sent unencoded, may hold its
    // own query string) and a decoded "event"/"resize_me" JSON (segmentation strings can contain
    // '&'). A plain '&' split would therefore mis-slice them, and the params can appear in any order.
    //
    // Instead we span the query from the END: at each step we take the right-most reserved marker
    // ("&<key>=") whose value VALIDATES for that key (event/resize_me = JSON, close = 0/1, action =
    // a known verb, link = has a URI scheme), record it, and shrink the span to its left. A marker
    // whose value does NOT validate is treated as ordinary text inside an enclosing value (so it is
    // skipped and absorbed by an outer param). What remains at the front is the comm-url-adjacent
    // identifier ("?cly_x_action_event=1" / "?cly_widget_command=1"), parsed verbatim with its '?'.
    private Map<String, Object> splitQuery(@NonNull String url) {
        Map<String, Object> query_pairs = new HashMap<>();
        String[] pairs = url.split(Utils.COMM_URL + "/?");
        if (pairs.length != 2) {
            return query_pairs;
        }

        String q = pairs[1];
        int end = q.length();

        while (end > 0) {
            int chosenIdx = -1;
            String chosenKey = null;
            Object chosenValue = null;

            // Right-to-left, pick the first reserved marker whose value validates. Scanning from the
            // right lets an inner (invalid) marker be absorbed into an outer, valid value.
            int searchFrom = end;
            while (searchFrom > 0) {
                int marker = -1;
                String markerKey = null;
                for (String key : RESERVED_KEYS) {
                    int idx = q.lastIndexOf("&" + key + "=", searchFrom - 1);
                    if (idx > marker && idx + key.length() + 2 <= end) {
                        marker = idx;
                        markerKey = key;
                    }
                }
                if (marker < 0) {
                    break;
                }
                String value = q.substring(marker + markerKey.length() + 2, end);
                Object parsed = validateReservedValue(markerKey, value);
                if (parsed != null) {
                    chosenIdx = marker;
                    chosenKey = markerKey;
                    chosenValue = parsed;
                    break;
                }
                // Not a real param -> ordinary text; keep looking further left.
                searchFrom = marker;
            }

            if (chosenIdx < 0) {
                break;
            }
            query_pairs.put(chosenKey, chosenValue);
            end = chosenIdx;
        }

        // Remaining prefix is the identifier param(s) adjacent to the comm URL (leading '?' kept).
        for (String pair : q.substring(0, end).split("&")) {
            int idx = pair.indexOf('=');
            if (idx >= 0) {
                query_pairs.put(pair.substring(0, idx), pair.substring(idx + 1));
            }
        }

        return query_pairs;
    }

    // Validates a reserved param value and returns what to store, or null if it does not validate
    // (meaning the "&<key>=" was actually text inside an enclosing value, not a real parameter).
    @Nullable
    private Object validateReservedValue(@NonNull String key, @NonNull String value) {
        switch (key) {
            case "event":
                try {
                    return new JSONArray(value);
                } catch (JSONException e) {
                    return null;
                }
            case "resize_me":
                try {
                    return new JSONObject(value);
                } catch (JSONException e) {
                    return null;
                }
            case "close":
                return "0".equals(value) || "1".equals(value) ? value : null;
            case "action":
                return "event".equals(value) || "link".equals(value) || "resize_me".equals(value) ? value : null;
            case "link":
                return hasUriScheme(value) ? value : null;
            default:
                return null;
        }
    }

    // True if value begins with a URI scheme (ALPHA *( ALPHA / DIGIT / "+" / "-" / "." ) ":"), which
    // covers http(s) URLs and custom-scheme deeplinks. The server prepends "https://" to schemeless
    // links, so a valid link value always carries a scheme.
    private static boolean hasUriScheme(@NonNull String value) {
        int colon = value.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            char c = value.charAt(i);
            boolean ok = (i == 0) ? Character.isLetter(c)
                : (Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private void recalculateSafeAreaOffsets(@NonNull Activity activity) {
        SafeAreaDimensions safeArea = SafeAreaCalculator.calculateSafeAreaDimensions(activity, cly.L);

        // Update offsets with correct values from Activity context
        configPortrait.topOffset = safeArea.portraitTopOffset;
        configPortrait.leftOffset = safeArea.portraitLeftOffset;
        configLandscape.topOffset = safeArea.landscapeTopOffset;
        configLandscape.leftOffset = safeArea.landscapeLeftOffset;

        // Note: dimension clamping is done non-destructively in setupConfig() on the copy,
        // not here on the originals. Clamping originals is destructive because SafeAreaCalculator
        // can return stale WindowMetrics during orientation transitions, permanently corrupting
        // the config dimensions.
    }

    // --- Keyboard ---

    private void hideKeyboard(@NonNull Activity activity) {
        View focused = activity.getCurrentFocus();
        if (focused != null) {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                focused.clearFocus();
            }
        }
    }

    // --- Immersive Mode ---

    private void enterImmersiveMode(@NonNull Activity activity) {
        isImmersiveModeActive = true;
        applyImmersiveFlags(activity);
        Log.d(Countly.TAG, "[ContentOverlayView] enterImmersiveMode, system bars hidden");
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveFlags(@NonNull Activity activity) {
        int immersiveFlags = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN;

        // Apply to the activity's window (controls the system bars)
        Window window = activity.getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController activityController = window.getInsetsController();
            if (activityController != null) {
                activityController.hide(android.view.WindowInsets.Type.systemBars());
                activityController.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            View decorView = window.getDecorView();
            int currentFlags = decorView.getSystemUiVisibility();
            if (savedSystemUiVisibility == -1) {
                savedSystemUiVisibility = currentFlags;
            }
            decorView.setSystemUiVisibility(immersiveFlags);
        }

        // Also apply to our own overlay view (since it's a separate WindowManager window)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController overlayController = getWindowInsetsController();
            if (overlayController != null) {
                overlayController.hide(android.view.WindowInsets.Type.systemBars());
                overlayController.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            setSystemUiVisibility(immersiveFlags);
        }
    }

    @SuppressWarnings("deprecation")
    private void exitImmersiveMode() {
        if (!isImmersiveModeActive) {
            return;
        }
        isImmersiveModeActive = false;

        Activity activity = currentHostActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        // Restore activity's window
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController activityController = window.getInsetsController();
            if (activityController != null) {
                activityController.show(android.view.WindowInsets.Type.systemBars());
            }
        } else {
            if (savedSystemUiVisibility != -1) {
                window.getDecorView().setSystemUiVisibility(savedSystemUiVisibility);
                savedSystemUiVisibility = -1;
            }
        }

        // Restore our overlay view
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController overlayController = getWindowInsetsController();
            if (overlayController != null) {
                overlayController.show(android.view.WindowInsets.Type.systemBars());
            }
        } else {
            setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }

        Log.d(Countly.TAG, "[ContentOverlayView] exitImmersiveMode, system bars restored");
    }

    // --- Close / Destroy ---

    void close(Map<String, Object> contentData) {
        if (isClosed) {
            return;
        }
        isClosed = true;
        releasePresentationGuard();

        Log.d(Countly.TAG, "[ContentOverlayView] close, closing content overlay");

        exitImmersiveMode();
        unregisterOrientationCallback();
        unregisterActivityLifecycleCallback();

        if (contentCallback != null) {
            contentCallback.onContentCallback(ContentStatus.CLOSED, contentData);
            contentCallback = null;
        }

        cleanupWebView();
        removeFromWindow();

        if (onCloseRunnable != null) {
            onCloseRunnable.run();
            onCloseRunnable = null;
        }
    }

    /**
     * Tears the overlay down. The WebView and the window may only be touched on the main thread, so a call from
     * any other thread, such as an instance being stopped from background code, is moved there.
     */
    void destroy() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.d(Countly.TAG, "[ContentOverlayView] destroy, called off the main thread, moving it to the main thread");
            new Handler(Looper.getMainLooper()).post(this::destroy);
            return;
        }

        Log.d(Countly.TAG, "[ContentOverlayView] destroy, destroying content overlay");

        exitImmersiveMode();
        isClosed = true;
        releasePresentationGuard();

        unregisterOrientationCallback();
        unregisterActivityLifecycleCallback();
        cleanupWebView();
        removeFromWindow();

        contentCallback = null;
        onCloseRunnable = null;
        onWidgetCancelRunnable = null;
        currentHostActivity = null;
        windowManager = null;
    }

    private void cleanupWebView() {
        if (webViewClient != null) {
            webViewClient.cancel();
            webViewClient = null;
        }
        if (webView != null) {
            webView.stopLoading();
            webView.setWebViewClient(new WebViewClient());
            webView.loadUrl("about:blank");
            removeView(webView);
            // Post destroy() to the end of the message queue so any pending
            // Chromium async callbacks (e.g. loadingStateChanged) drain first.
            final WebView wv = webView;
            webView = null;
            wv.post(wv::destroy);
        }
    }

    // --- WebView Creation ---

    @SuppressLint("SetJavaScriptEnabled")
    private WebView createWebView(@NonNull Activity activity, @NonNull TransparentActivityConfig config) {
        // WebView's mContext must not retain the constructing activity, since the overlay
        // (and its WebView) outlives activity transitions. Activity-specific operations route
        // through currentHostActivity. See resolveOverlayContext for the API 30+ UI-context handling.
        WebView wv = new CountlyWebView(resolveOverlayContext(activity));
        wv.setVisibility(View.INVISIBLE);
        LayoutParams webLayoutParams = new LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        wv.setLayoutParams(webLayoutParams);

        wv.setBackgroundColor(Color.TRANSPARENT);

        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true); // required for interactive content
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        // Security hardening (defense-in-depth). The overlay only ever loads server-issued HTTPS
        // content, so disabling local file/content access closes the local-file exfiltration vector
        // without affecting legitimate content. Sub-resource scheme restrictions are enforced in
        // CountlyWebViewClient. Shared with the feedback/ratings WebViews via Utils.
        Utils.applyWebViewSecurityDefaults(settings);

        wv.clearCache(true);
        wv.clearHistory();

        CountlyWebViewClient client = new CountlyWebViewClient(allowedLinkSchemes);
        webViewClient = client;
        client.registerWebViewUrlListener((url, webView) -> {
            if (url.startsWith(Utils.COMM_URL)) {
                if (url.contains("cly_x_action_event")) {
                    return contentUrlAction(url, webView);
                } else if (url.contains("cly_widget_command")) {
                    return widgetUrlAction(url, webView);
                }
            }

            if (url.endsWith("cly_x_int=1")) {
                startSafeExternalIntent(url);
                return true;
            }

            return false;
        });

        client.afterPageFinished = failed -> {
            if (isClosed) {
                return;
            }
            if (failed) {
                Log.w(Countly.TAG, "[ContentOverlayView] page load failed, closing overlay");
                close(new HashMap<>());
            } else {
                Log.d(Countly.TAG, "[ContentOverlayView] page loaded successfully, making WebView visible");
                isContentLoaded = true;
                if (webView != null) {
                    webView.setVisibility(View.VISIBLE);
                }
                enableTouchInteraction();
            }
        };

        wv.setWebViewClient(client);
        wv.loadUrl(config.url);
        return wv;
    }
}
