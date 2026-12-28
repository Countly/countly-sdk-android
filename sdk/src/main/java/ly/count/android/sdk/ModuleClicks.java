package ly.count.android.sdk;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Finds rage clicks, taps on one spot of the screen in quick succession, when
 * {@link CountlyConfig#enableRageClickTracking()} asked for it, or while Session Replay does. It follows the touches in the
 * windows of the app's activities, tells Session Replay of them, and records each rage click as a "[CLY]_action" event of
 * the type "rage_click".
 */
class ModuleClicks extends ModuleBase {
    static final String TYPE_RAGE_CLICK = "rage_click";
    static final int MAX_PER_VIEW = 10;

    private final boolean rageClicksEnabled;
    private final boolean followsTouches;
    private final RageClickDetector detector = new RageClickDetector();
    //the fields below are used on the main thread only
    private final Map<Window, Boolean> followedWindows = new WeakHashMap<>();
    private boolean canBeTap;
    private float downX;
    private float downY;
    private String countedViewId = "";
    private int countInView;

    ModuleClicks(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleClicks] Initialising");
        rageClicksEnabled = config.rageClickTrackingEnabled;
        followsTouches = rageClicksEnabled || config.sessionReplayHooks != null;
        if (rageClicksEnabled) {
            L.d("[ModuleClicks] Rage clicks will be recorded");
        }
    }

    @Override
    void onInitialActivitySeeded(@NonNull Activity activity) {
        followWindowOf(activity);
    }

    @Override
    void onActivityStarted(Activity activity, int updatedActivityCount) {
        //an app that records no views has only its screens to tell one stay from the next
        countInView = 0;
        followWindowOf(activity);
    }

    @Override
    void halt() {
        detector.reset();
    }

    /**
     * Follows the touches in the window of an activity. The window keeps the callback it is given, which records nothing
     * once this instance is stopped
     *
     * @param activity the activity, or null when the app reported none
     */
    private void followWindowOf(@Nullable final Activity activity) {
        if (!followsTouches || activity == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> followWindowOf(activity));
            return;
        }

        final Window window = activity.getWindow();
        Window.Callback callback = window == null ? null : window.getCallback();
        if (callback == null || followedWindows.containsKey(window)) {
            return;
        }
        followedWindows.put(window, true);
        window.setCallback(new WindowTouchCallback(callback, event -> {
            try {
                onTouch(window, event);
            } catch (RuntimeException e) {
                L.w("[ModuleClicks] onTouch, a touch could not be read, " + e);
            }
        }));
    }

    /**
     * Follows one touch event, to find the taps: one finger that goes down and up in one place before it is a long press
     *
     * @param window the window that got it
     * @param event the touch event
     */
    private void onTouch(@NonNull Window window, @NonNull MotionEvent event) {
        if (instanceStopped.get()) {
            return;
        }
        ModuleSessionReplay sessionReplayModule = sibling(_cly.moduleSessionReplay);
        boolean isAskedFor = sessionReplayModule != null && sessionReplayModule.onTouch(event, window);
        if (!rageClicksEnabled && !isAskedFor) {
            canBeTap = false;
            return;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            canBeTap = true;
            downX = event.getX();
            downY = event.getY();
            return;
        }

        boolean isOneFinger = action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP;
        boolean isInPlace = Math.hypot(event.getX() - downX, event.getY() - downY) <= ViewConfiguration.get(window.getContext()).getScaledTouchSlop();
        boolean isShort = event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout();
        canBeTap = canBeTap && isOneFinger && isInPlace && isShort;
        if (canBeTap && action == MotionEvent.ACTION_UP) {
            onTap(window, event);
        }
    }

    /**
     * Adds a tap to the row of taps it continues, and records the row when it became a rage click
     *
     * @param window the window that was tapped
     * @param event the touch event that ended the tap
     */
    private void onTap(@NonNull Window window, @NonNull MotionEvent event) {
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.clicks)) {
            return;
        }
        View decorView = window.getDecorView();
        View touched = TouchedView.find(decorView, event.getX(), event.getY());
        if (TouchedView.isIgnored(touched)) {
            return;
        }
        ModuleViews viewsModule = sibling(_cly.moduleViews);
        String viewName = viewsModule == null || viewsModule.currentViewName == null ? "" : viewsModule.currentViewName;
        String viewId = viewsModule == null ? "" : viewsModule.getCurrentViewId();
        long timestampMs = System.currentTimeMillis() - (SystemClock.uptimeMillis() - event.getEventTime());
        float density = window.getContext().getResources().getDisplayMetrics().density;
        //the keyboard can push the views up in the window, and the place of a touch is one in the views
        int[] shift = new int[2];
        decorView.getLocationInWindow(shift);
        float x = (event.getX() + shift[0]) / density;
        float y = (event.getY() + shift[1]) / density;

        RageClickDetector.Tap first = detector.add(new RageClickDetector.Tap(event.getEventTime(), timestampMs, x, y, viewName, viewId, TouchedView.nameOf(touched)));
        if (first != null) {
            recordRageClick(first, Math.round(decorView.getWidth() / density), Math.round(decorView.getHeight() / density));
        }
    }

    /**
     * Records a rage click with the time, place and element of its first tap, at most {@link #MAX_PER_VIEW} each time the
     * user is on a view
     *
     * @param first the first tap
     * @param width the width of the window, in dp
     * @param height the height of the window, in dp
     */
    private void recordRageClick(@NonNull RageClickDetector.Tap first, int width, int height) {
        if (!countedViewId.equals(first.viewId)) {
            countedViewId = first.viewId;
            countInView = 0;
        }
        if (countInView >= MAX_PER_VIEW) {
            L.d("[ModuleClicks] recordRageClick, [" + MAX_PER_VIEW + "] were recorded in this stay on the view already");
            return;
        }
        countInView++;

        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", TYPE_RAGE_CLICK);
        segmentation.put("x", Math.round(first.x));
        segmentation.put("y", Math.round(first.y));
        segmentation.put("width", width);
        segmentation.put("height", height);
        if (!first.viewName.isEmpty()) {
            segmentation.put("view", first.viewName);
        }
        segmentation.put("sel", first.element);
        L.i("[ModuleClicks] recordRageClick, element:[" + first.element + "]");
        eventProvider.recordEventInternal(ModuleEvents.ACTION_EVENT_KEY, segmentation, 1, 0, 0, UtilsTime.Instant.get(first.timestampMs), null);
    }
}
