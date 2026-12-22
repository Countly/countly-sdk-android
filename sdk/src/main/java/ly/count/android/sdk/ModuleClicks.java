package ly.count.android.sdk;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Finds rage clicks, taps on one spot of the screen in quick succession, when
 * {@link CountlyConfig#enableRageClickTracking()} asked for it. It follows the touches in the windows of the app's
 * activities and records each rage click as a "[CLY]_action" event of the type "rage_click".
 */
class ModuleClicks extends ModuleBase {
    static final String TYPE_RAGE_CLICK = "rage_click";
    /** A view with this text in its tag is tapped fast on purpose, so it and the views inside it are left out */
    static final String IGNORE_TAG = "cly_frustration_ignore";
    static final int MAX_PER_VIEW = 10;
    private static final int MAX_SELECTOR_LENGTH = 128;
    private static final int SELECTOR_LEVELS = 3;
    /** What every ID is named in an app whose build shortens resource names */
    private static final String SHORTENED_ID_NAME = "0_resource_name_obfuscated";

    private final boolean rageClicksEnabled;
    private final RageClickDetector detector = new RageClickDetector();
    //the fields below are used on the main thread only
    private final Map<Window, Boolean> followedWindows = new WeakHashMap<>();
    private boolean canBeTap;
    private float downX;
    private float downY;
    private String countedView = "";
    private int countInView;

    ModuleClicks(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleClicks] Initialising");
        rageClicksEnabled = config.rageClickTrackingEnabled;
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
        if (!rageClicksEnabled || activity == null) {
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
        View touched = touchedAt(decorView, event.getX(), event.getY());
        if (touched != null && isIgnored(touched)) {
            return;
        }
        ModuleViews viewsModule = sibling(_cly.moduleViews);
        String viewName = viewsModule == null || viewsModule.currentViewName == null ? "" : viewsModule.currentViewName;
        long timestampMs = System.currentTimeMillis() - (SystemClock.uptimeMillis() - event.getEventTime());
        float density = window.getContext().getResources().getDisplayMetrics().density;

        RageClickDetector.Tap first = detector.add(new RageClickDetector.Tap(event.getEventTime(), timestampMs, event.getX() / density, event.getY() / density, viewName, touched == null ? "" : selectorOf(touched)));
        if (first != null) {
            recordRageClick(first, Math.round(decorView.getWidth() / density), Math.round(decorView.getHeight() / density));
        }
    }

    /**
     * Records a rage click with the time, place and element of its first tap, at most {@link #MAX_PER_VIEW} while the user
     * stays on a view
     *
     * @param first the first tap
     * @param width the width of the window, in dp
     * @param height the height of the window, in dp
     */
    private void recordRageClick(@NonNull RageClickDetector.Tap first, int width, int height) {
        if (!countedView.equals(first.viewName)) {
            countedView = first.viewName;
            countInView = 0;
        }
        if (countInView >= MAX_PER_VIEW) {
            L.d("[ModuleClicks] recordRageClick, [" + MAX_PER_VIEW + "] were recorded for this view already");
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
        if (!first.element.isEmpty()) {
            segmentation.put("sel", first.element);
        }
        L.i("[ModuleClicks] recordRageClick, element:[" + first.element + "]");
        eventProvider.recordEventInternal(ModuleEvents.ACTION_EVENT_KEY, segmentation, 1, 0, 0, UtilsTime.Instant.get(first.timestampMs), null);
    }

    /** The view a tap was meant for: the one that reacts to it, or the topmost one when none does. Null when none is there */
    @Nullable private static View touchedAt(@NonNull View root, float x, float y) {
        View reacting = viewAt(root, x, y, true);
        return reacting == null ? viewAt(root, x, y, false) : reacting;
    }

    /**
     * The topmost view that is shown at a place in the window
     *
     * @param view the view to look in
     * @param x where across the window, in pixels
     * @param y where down the window, in pixels
     * @param mustReact true to pass over the views that do not react to a tap, as Android does: it hands a touch on to the
     * views below them. A view with the {@link #IGNORE_TAG} counts as one that reacts
     * @return the view, or null when there is none
     */
    @Nullable private static View viewAt(@NonNull View view, float x, float y, boolean mustReact) {
        int[] location = new int[2];
        view.getLocationInWindow(location);
        if (view.getVisibility() != View.VISIBLE || x < location[0] || y < location[1] || x >= location[0] + view.getWidth() || y >= location[1] + view.getHeight()) {
            return null;
        }
        if (view instanceof ViewGroup) {
            for (View child : topmostFirst((ViewGroup) view)) {
                View found = viewAt(child, x, y, mustReact);
                if (found != null) {
                    return found;
                }
            }
        }
        return !mustReact || view.isClickable() || view.isLongClickable() || hasIgnoreTag(view) ? view : null;
    }

    /** The views in a group, those that are drawn over the others first */
    @NonNull private static List<View> topmostFirst(@NonNull ViewGroup group) {
        List<View> children = new ArrayList<>(group.getChildCount());
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            children.add(group.getChildAt(i));
        }
        Collections.sort(children, (one, other) -> Float.compare(other.getZ(), one.getZ()));
        return children;
    }

    /** The view a view is in, or null for the topmost one */
    @Nullable private static View parentOf(@NonNull View view) {
        ViewParent parent = view.getParent();
        return parent instanceof View ? (View) parent : null;
    }

    /** Whether a view or one it is in has the {@link #IGNORE_TAG} in its tag */
    private static boolean isIgnored(@NonNull View view) {
        for (View current = view; current != null; current = parentOf(current)) {
            if (hasIgnoreTag(current)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a view has the {@link #IGNORE_TAG} in its own tag */
    private static boolean hasIgnoreTag(@NonNull View view) {
        Object tag = view.getTag();
        return tag instanceof CharSequence && tag.toString().contains(IGNORE_TAG);
    }

    /**
     * Names a view by its class and ID, such as "Button#pay", or without an ID by its class and up to two views it is in,
     * such as "LinearLayout > FrameLayout > ImageView"
     */
    @NonNull private static String selectorOf(@NonNull View view) {
        StringBuilder selector = new StringBuilder();
        View current = view;
        for (int level = 0; level < SELECTOR_LEVELS && current != null; level++) {
            String className = current.getClass().getName();
            String name = className.substring(className.lastIndexOf('.') + 1);
            String idName = idNameOf(current);
            selector.insert(0, (idName == null ? name : name + "#" + idName) + (level == 0 ? "" : " > "));
            current = idName == null ? parentOf(current) : null;
        }
        return selector.substring(0, Math.min(selector.length(), MAX_SELECTOR_LENGTH));
    }

    /** The name of the ID of a view, or null when it has none that says something */
    @Nullable private static String idNameOf(@NonNull View view) {
        if (view.getId() == View.NO_ID) {
            return null;
        }
        try {
            String name = view.getResources().getResourceEntryName(view.getId());
            return SHORTENED_ID_NAME.equals(name) ? null : name;
        } catch (Resources.NotFoundException e) {
            //an ID made at run time has no name
            return null;
        }
    }
}
