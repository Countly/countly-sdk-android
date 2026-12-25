package ly.count.android.sdk.sessionreplay;

import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Follows the touches of the windows: one finger at a time, as pointer positions and taps, and the taps that come fast
 * on one spot. Main thread only.
 */
final class SessionReplayTouches {
    static final int POINTER_TOUCH_START = 3;
    static final int POINTER_TOUCH_MOVE = 4;
    static final int POINTER_TOUCH_END = 5;

    private static final long POINTER_INTERVAL_MS = 50;
    private static final float TAP_SLOP_DP = 10f;
    private static final int RAGE_TAP_COUNT = 3;
    private static final long RAGE_WINDOW_MS = 1000;
    private static final float RAGE_DISTANCE_DP = 30f;
    private static final int MAX_LABEL_LENGTH = 64;
    private static final int MAX_SELECTOR_LENGTH = 128;

    /** What a followed touch gives */
    interface Listener {
        /**
         * A finger went down, moved or went up.
         *
         * @param x where across the screen, in dp
         * @param y where down the screen, in dp
         * @param kind one of the POINTER_TOUCH_ values
         * @param timestamp when, in milliseconds
         */
        void onPointer(float x, float y, int kind, long timestamp);

        /**
         * A finger went down and up on one spot.
         *
         * @param x where across the screen, in dp
         * @param y where down the screen, in dp
         * @param target the view the finger went down on, or null when it is not known
         * @param timestamp when, in milliseconds
         */
        void onTap(float x, float y, @Nullable View target, long timestamp);
    }

    /** A tap, kept to see whether taps come fast on one spot */
    private static final class Tap {
        final long time;
        final float x;
        final float y;

        Tap(long time, float x, float y) {
            this.time = time;
            this.x = x;
            this.y = y;
        }
    }

    private final Listener listener;
    private final List<WeakReference<Window>> watchedWindows = new ArrayList<>();
    // the one finger that is followed, and where it went down
    private int trackedPointerId = -1;
    // whether the finger that is down went down on something hidden, and when it was last there
    private boolean isOnHidden;
    private long hiddenTouchAt = Long.MIN_VALUE / 2;
    @Nullable private WeakReference<View> trackedTouchView;
    private float trackedStartX;
    private float trackedStartY;
    private long lastPointerMove;
    private final List<Tap> recentTaps = new ArrayList<>();
    private boolean rageReported;

    /**
     * Touches that are followed for a recording.
     *
     * @param listener what is told about them
     */
    SessionReplayTouches(@NonNull Listener listener) {
        this.listener = listener;
    }

    /**
     * Follows the touches a window gets, through the callback every window hands its input to.
     *
     * @param window the window, or null for none
     * @param touchListener the listener the window hands its touches to
     * @return false when the touches of the window can not be followed
     */
    boolean watch(@Nullable Window window, @NonNull WindowTouchCallback.TouchListener touchListener) {
        if (window == null) {
            return true;
        }
        if (!WindowTouchCallback.watch(window, touchListener)) {
            return false;
        }
        for (WeakReference<Window> watched : watchedWindows) {
            if (watched.get() == window) {
                return true;
            }
        }
        watchedWindows.add(new WeakReference<>(window));
        return true;
    }

    /**
     * Stops following the touches of every window followed.
     *
     * @param touchListener the listener the windows hand their touches to
     */
    void unwatchAll(@NonNull WindowTouchCallback.TouchListener touchListener) {
        for (WeakReference<Window> watched : watchedWindows) {
            Window window = watched.get();
            if (window != null) {
                WindowTouchCallback.unwatch(window, touchListener);
            }
        }
        watchedWindows.clear();
    }

    /** When a finger was last on something hidden, in milliseconds: a menu that opens then says what it hides */
    long hiddenTouchAt() {
        return hiddenTouchAt;
    }

    /**
     * Follows one touch event of a window.
     *
     * @param event the touch
     * @param window the window that got it, or null when it is not known
     * @param density the pixels of a dp
     * @param now when it came, in milliseconds
     */
    void follow(@NonNull MotionEvent event, @Nullable Window window, float density, long now) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            startTracking(event, window, density, now);
        }
        hiddenTouchAt = isOnHidden ? now : hiddenTouchAt;
        if (action == MotionEvent.ACTION_DOWN) {
            return;
        }
        int pointerIndex = event.findPointerIndex(trackedPointerId);
        if (trackedPointerId < 0 || pointerIndex < 0) {
            return;
        }

        float x = rawX(event, pointerIndex) / density;
        float y = rawY(event, pointerIndex) / density;
        if (action == MotionEvent.ACTION_MOVE) {
            if (now - lastPointerMove >= POINTER_INTERVAL_MS) {
                lastPointerMove = now;
                listener.onPointer(x, y, POINTER_TOUCH_MOVE, now);
            }
            return;
        }
        boolean lifted = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == pointerIndex;
        if (lifted || action == MotionEvent.ACTION_CANCEL) {
            endTracking(x, y, lifted, now);
        }
    }

    /**
     * Starts following the finger that went down, and the view it went down on. One that goes down where the app hides
     * what is on the screen is not followed at all, as where it is can tell what is hidden.
     */
    private void startTracking(@NonNull MotionEvent event, @Nullable Window window, float density, long now) {
        trackedPointerId = -1;
        trackedTouchView = null;
        isOnHidden = window != null && SessionReplayHiddenPlaces.isHidden(window.getDecorView(), event.getRawX(), event.getRawY());
        if (isOnHidden) {
            return;
        }
        trackedPointerId = event.getPointerId(0);
        trackedStartX = event.getRawX() / density;
        trackedStartY = event.getRawY() / density;
        View target = window != null ? viewAt(window.getDecorView(), event.getRawX(), event.getRawY()) : null;
        trackedTouchView = target != null ? new WeakReference<>(target) : null;
        listener.onPointer(trackedStartX, trackedStartY, POINTER_TOUCH_START, now);
    }

    /** Stops following the finger, which went up, or whose touch was cancelled, and tells a tap */
    private void endTracking(float x, float y, boolean lifted, long now) {
        listener.onPointer(x, y, POINTER_TOUCH_END, now);
        boolean isTap = lifted && Math.hypot(x - trackedStartX, y - trackedStartY) <= TAP_SLOP_DP;
        View target = trackedTouchView != null ? trackedTouchView.get() : null;
        trackedPointerId = -1;
        trackedTouchView = null;
        if (isTap) {
            listener.onTap(x, y, target, now);
        }
    }

    /**
     * Keeps a tap and says whether it makes several fast taps on one spot, a sign that nothing seemed to happen. A burst
     * is told once.
     *
     * @param x where across the screen, in dp
     * @param y where down the screen, in dp
     * @param timestamp when, in milliseconds
     * @return true for the tap that makes a burst
     */
    boolean isRageTap(float x, float y, long timestamp) {
        Tap first = recentTaps.isEmpty() ? null : recentTaps.get(0);
        boolean continuesBurst = first != null && timestamp - recentTaps.get(recentTaps.size() - 1).time <= RAGE_WINDOW_MS && Math.abs(x - first.x) <= RAGE_DISTANCE_DP
            && Math.abs(y - first.y) <= RAGE_DISTANCE_DP;
        if (!continuesBurst) {
            recentTaps.clear();
            rageReported = false;
        }

        recentTaps.add(new Tap(timestamp, x, y));
        while (!recentTaps.isEmpty() && timestamp - recentTaps.get(0).time > RAGE_WINDOW_MS) {
            recentTaps.remove(0);
        }

        if (recentTaps.size() >= RAGE_TAP_COUNT && !rageReported) {
            rageReported = true;
            return true;
        }
        return false;
    }

    /** Forgets the taps kept, so that the next tap starts no burst with them */
    void forgetTaps() {
        recentTaps.clear();
    }

    /**
     * The segmentation of a tap event: where the tap was, on which screen size and view.
     *
     * @param x where across the screen, in dp
     * @param y where down the screen, in dp
     * @param screen the size of the screen
     * @param viewName the view the user is on
     * @return the segmentation
     */
    @NonNull static Map<String, Object> tapSegmentation(float x, float y, @NonNull JSONObject screen, @NonNull String viewName) {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", "click");
        segmentation.put("x", Math.round(x));
        segmentation.put("y", Math.round(y));
        segmentation.put("width", screen.optInt("w"));
        segmentation.put("height", screen.optInt("h"));
        segmentation.put("vw", screen.optInt("w"));
        segmentation.put("vh", screen.optInt("h"));
        segmentation.put("sx", 0);
        segmentation.put("sy", 0);
        segmentation.put("view", viewName);
        return segmentation;
    }

    /**
     * Adds what a tap event tells about the control a tapped view belongs to: its selector, its kind, its visible label
     * and its node in the recording.
     *
     * @param segmentation the segmentation of the tap event
     * @param view the tapped view
     * @param recorder the recorder that read the screen, which says what is hidden, or null when there is none and no label is told
     */
    static void describeTarget(@NonNull Map<String, Object> segmentation, @NonNull View view, @Nullable SessionReplayRecorder recorder) {
        View target = actionTargetOf(view);
        segmentation.put("sel", selectorOf(target));
        segmentation.put("tag", target.getClass().getSimpleName());
        boolean isShown = SessionReplayMarks.isViewShown(target);
        int hides = recorder == null ? SessionReplayHiddenScreens.TEXT : isShown ? recorder.hidesOfShownTexts() : recorder.hidesOfTexts();
        String label = hides >= SessionReplayHiddenScreens.TEXT ? null : labelOf(target, hides, recorder.showsEnd);
        if (label != null) {
            segmentation.put("txt", label);
        }
        int nodeId = recorder != null ? recorder.nodeIdForView(target) : 0;
        if (nodeId != 0) {
            segmentation.put("nid", nodeId);
        }
    }

    /** Where a pointer is across the screen, also before Android 10 where only the first pointer gives it */
    private static float rawX(@NonNull MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return event.getRawX(pointerIndex);
        }
        return event.getRawX() - event.getX() + event.getX(pointerIndex);
    }

    /** Where a pointer is down the screen, also before Android 10 where only the first pointer gives it */
    private static float rawY(@NonNull MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return event.getRawY(pointerIndex);
        }
        return event.getRawY() - event.getY() + event.getY(pointerIndex);
    }

    /** The topmost view that is shown at a place on the screen */
    @Nullable private static View viewAt(@NonNull View view, float screenX, float screenY) {
        if (view.getVisibility() != View.VISIBLE) {
            return null;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        if (screenX < location[0] || screenY < location[1] || screenX >= location[0] + view.getWidth() || screenY >= location[1] + view.getHeight()) {
            return null;
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = group.getChildCount() - 1; index >= 0; index--) {
                View child = group.getChildAt(index);
                View found = child != null ? viewAt(child, screenX, screenY) : null;
                if (found != null) {
                    return found;
                }
            }
        }
        return view;
    }

    /** The control a touch on a view means: the nearest view above it that reacts to a click */
    @NonNull private static View actionTargetOf(@NonNull View view) {
        View current = view;
        while (current != null) {
            if (current.isClickable()) {
                return current;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return view;
    }

    /** The name of the resource ID of a view, or null when it has none */
    @Nullable private static String idNameOf(@NonNull View view) {
        if (view.getId() == View.NO_ID) {
            return null;
        }
        try {
            return view.getResources().getResourceEntryName(view.getId());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A selector of a view from its class and ID and those of up to two views above it */
    @NonNull private static String selectorOf(@NonNull View view) {
        List<String> parts = new ArrayList<>();
        View current = view;
        for (int level = 0; level < 3 && current != null; level++) {
            String name = current.getClass().getSimpleName();
            String idName = idNameOf(current);
            if (idName != null) {
                parts.add(0, name + "#" + idName);
                break;
            }
            parts.add(0, name);
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }

        StringBuilder selector = new StringBuilder();
        for (String part : parts) {
            if (selector.length() > 0) {
                selector.append(" > ");
            }
            selector.append(part);
        }
        return SessionReplayTexts.cutTo(selector, MAX_SELECTOR_LENGTH);
    }

    /** The visible label of a control, never what a user typed, and nothing where the recording hides text */
    @Nullable private static String labelOf(@NonNull View view, int hides, boolean showsEnd) {
        if (SessionReplayMarks.isViewMasked(view) || SessionReplayMarks.holdsHiddenContent(view)) {
            return null;
        }

        CharSequence label = view instanceof TextView ? ((TextView) view).getText() : null;
        if (label == null || label.length() == 0) {
            label = view.getContentDescription();
        }
        if (label == null) {
            return null;
        }

        String line = label.toString().trim().split("\n", 2)[0];
        String shown = hides == SessionReplayHiddenScreens.PART ? SessionReplaySensitiveTexts.partIn(line, showsEnd)
            : hides == SessionReplayHiddenScreens.SENSITIVE ? SessionReplaySensitiveTexts.hideIn(label.toString()) : label.toString();
        String text = shown.split("\n", 2)[0].trim();
        if (text.isEmpty()) {
            return null;
        }
        return SessionReplayTexts.cutTo(text, MAX_LABEL_LENGTH);
    }
}
