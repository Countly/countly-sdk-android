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
 * windows of the app's activities, tells Session Replay of them and of the taps and rage clicks it asks for, and records
 * each rage click as a "[CLY]_action" event of the type "rage_click" when the app turned them on.
 */
class ModuleClicks extends ModuleBase {
    static final String TYPE_CLICK = "click";
    static final String TYPE_RAGE_CLICK = "rage_click";
    static final int MAX_PER_VIEW = 10;

    private final boolean rageClicksEnabled;
    private final boolean followsTouches;
    private final RageClickDetector detector = new RageClickDetector();
    //the fields below are used on the main thread only
    private final Map<Window, Boolean> followedWindows = new WeakHashMap<>();
    private boolean canBeTap;
    //whether Session Replay asked for the touch from its start on
    private boolean isAskedFor;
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
        int action = event.getActionMasked();
        ModuleSessionReplay sessionReplayModule = sibling(_cly.moduleSessionReplay);
        boolean isAskedForNow = sessionReplayModule != null && sessionReplayModule.onTouch(event, window);
        isAskedFor = isAskedForNow && (isAskedFor || action == MotionEvent.ACTION_DOWN);
        if (!rageClicksEnabled && !isAskedFor) {
            canBeTap = false;
            return;
        }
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
            onTap(window, event, isAskedFor ? sessionReplayModule : null);
        }
    }

    /**
     * Tells Session Replay of a tap it asked for, adds the tap to the row of taps it continues, and records the row when it
     * became a rage click
     *
     * @param window the window that was tapped
     * @param event the touch event that ended the tap
     * @param asking Session Replay when it asked for the tap, or null
     */
    private void onTap(@NonNull Window window, @NonNull MotionEvent event, @Nullable ModuleSessionReplay asking) {
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.clicks)) {
            return;
        }
        View decorView = window.getDecorView();
        View touched = TouchedView.find(decorView, event.getX(), event.getY());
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
        int width = Math.round(decorView.getWidth() / density);
        int height = Math.round(decorView.getHeight() / density);
        RageClickDetector.Tap tap = new RageClickDetector.Tap(event.getEventTime(), timestampMs, x, y, viewName, viewId, TouchedView.nameOf(touched));

        if (asking != null) {
            tap.words = asking.onTap(touched, segmentationOf(TYPE_CLICK, tap, width, height), timestampMs);
        }
        RageClickDetector.Tap first = TouchedView.isIgnored(touched) ? null : detector.add(tap);
        if (first != null) {
            recordRageClick(first, width, height, asking);
        }
    }

    /** Where a tap was, on what screen, and the name of the element, as a click event tells it */
    @NonNull private static Map<String, Object> segmentationOf(@NonNull String type, @NonNull RageClickDetector.Tap tap, int width, int height) {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", type);
        segmentation.put("x", Math.round(tap.x));
        segmentation.put("y", Math.round(tap.y));
        segmentation.put("width", width);
        segmentation.put("height", height);
        if (!tap.viewName.isEmpty()) {
            segmentation.put("view", tap.viewName);
        }
        segmentation.put("sel", tap.element);
        return segmentation;
    }

    /**
     * Records a rage click with the time, place and element of its first tap, at most {@link #MAX_PER_VIEW} each time the
     * user is on a view. One in an app that did not turn them on is left to Session Replay, which asked for its taps
     *
     * @param first the first tap
     * @param width the width of the window, in dp
     * @param height the height of the window, in dp
     * @param asking Session Replay when it asked for the last tap, or null
     */
    private void recordRageClick(@NonNull RageClickDetector.Tap first, int width, int height, @Nullable ModuleSessionReplay asking) {
        if (!countedViewId.equals(first.viewId)) {
            countedViewId = first.viewId;
            countInView = 0;
        }
        if (countInView >= MAX_PER_VIEW) {
            L.d("[ModuleClicks] recordRageClick, [" + MAX_PER_VIEW + "] were recorded in this stay on the view already");
            return;
        }
        countInView++;

        Map<String, Object> segmentation = segmentationOf(TYPE_RAGE_CLICK, first, width, height);
        L.i("[ModuleClicks] recordRageClick, element:[" + first.element + "]");
        if (asking != null) {
            if (first.words != null) {
                segmentation.put("txt", first.words);
            }
            asking.onRageClick(segmentation, first.timestampMs, rageClicksEnabled);
        }
        if (rageClicksEnabled) {
            eventProvider.recordEventInternal(ModuleEvents.ACTION_EVENT_KEY, segmentation, 1, 0, 0, UtilsTime.Instant.get(first.timestampMs), null);
        }
    }
}
