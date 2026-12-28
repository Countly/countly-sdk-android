package ly.count.android.sdk.sessionreplay;

import android.os.Build;
import android.view.MotionEvent;
import android.view.Window;
import androidx.annotation.NonNull;

/** Follows the touches of the windows: one finger at a time, as pointer positions. Main thread only. */
final class SessionReplayTouches {
    static final int POINTER_TOUCH_START = 3;
    static final int POINTER_TOUCH_MOVE = 4;
    static final int POINTER_TOUCH_END = 5;

    private static final long POINTER_INTERVAL_MS = 50;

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
    }

    private final Listener listener;
    // the one finger that is followed
    private int trackedPointerId = -1;
    // whether the finger that is down went down on something hidden, and when it was last there
    private boolean isOnHidden;
    private long hiddenTouchAt = Long.MIN_VALUE / 2;
    private long lastPointerMove;

    /**
     * Touches that are followed for a recording.
     *
     * @param listener what is told about them
     */
    SessionReplayTouches(@NonNull Listener listener) {
        this.listener = listener;
    }

    /** When a finger was last on something hidden, in milliseconds: a menu that opens then says what it hides */
    long hiddenTouchAt() {
        return hiddenTouchAt;
    }

    /** Whether the last finger that went down did so on something hidden */
    boolean isTouchHidden() {
        return isOnHidden;
    }

    /**
     * Follows one touch event of a window.
     *
     * @param event the touch
     * @param window the window that got it
     * @param density the pixels of a dp
     * @param now when it came, in milliseconds
     */
    void follow(@NonNull MotionEvent event, @NonNull Window window, float density, long now) {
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
            trackedPointerId = -1;
            listener.onPointer(x, y, POINTER_TOUCH_END, now);
        }
    }

    /**
     * Starts following the finger that went down. One that goes down where the app hides what is on the screen is not
     * followed at all, as where it is can tell what is hidden.
     */
    private void startTracking(@NonNull MotionEvent event, @NonNull Window window, float density, long now) {
        trackedPointerId = -1;
        isOnHidden = SessionReplayHiddenPlaces.isHidden(window.getDecorView(), event.getRawX(), event.getRawY());
        if (isOnHidden) {
            return;
        }
        trackedPointerId = event.getPointerId(0);
        listener.onPointer(event.getRawX() / density, event.getRawY() / density, POINTER_TOUCH_START, now);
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
}
