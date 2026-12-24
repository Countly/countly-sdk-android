package ly.count.android.sdk.sessionreplay;

import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;

/**
 * The places on the screen the app hides from recordings. Where a finger touches them can tell what is hidden, as on a
 * keypad for a PIN. Main thread only.
 */
final class SessionReplayHiddenPlaces {
    /** Nothing is hidden at the place, and what lies under the view can be touched there */
    private static final int OPEN = 0;
    /** Nothing is hidden at the place, and the view covers what lies under it */
    private static final int COVERED = 1;
    /** What is at the place is masked or blocked */
    private static final int HIDDEN = 2;

    /** Holds only static methods */
    private SessionReplayHiddenPlaces() {
    }

    /**
     * Whether what a window shows at a place is masked, blocked or kept out of screenshots.
     *
     * @param root the root view of the window
     * @param screenX where across the screen, in pixels
     * @param screenY where down the screen, in pixels
     * @return true when a touch there may not be recorded
     */
    static boolean isHidden(@NonNull View root, float screenX, float screenY) {
        return SessionReplayViewKinds.isSecureWindow(root) || stateAt(root, screenX, screenY) == HIDDEN;
    }

    /** What a view and the views inside it are at a place, the topmost first */
    private static int stateAt(@NonNull View view, float screenX, float screenY) {
        if (view.getVisibility() != View.VISIBLE) {
            return OPEN;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        float x = screenX - location[0];
        float y = screenY - location[1];
        if (x < 0 || y < 0 || x >= view.getWidth() || y >= view.getHeight()) {
            return OPEN;
        }
        if (hides(view, x, y)) {
            return HIDDEN;
        }
        int inside = view instanceof ViewGroup ? stateInside((ViewGroup) view, screenX, screenY) : OPEN;
        return inside == OPEN && covers(view) ? COVERED : inside;
    }

    /** What the views inside a view group are at a place, the topmost first */
    private static int stateInside(@NonNull ViewGroup group, float screenX, float screenY) {
        for (int index = group.getChildCount() - 1; index >= 0; index--) {
            View child = group.getChildAt(index);
            int state = child != null ? stateAt(child, screenX, screenY) : OPEN;
            if (state != OPEN) {
                return state;
            }
        }
        return OPEN;
    }

    /** Whether a view is masked or blocked, or shows something that is at a place in it */
    private static boolean hides(@NonNull View view, float x, float y) {
        ContentReader reader = ContentReaders.readerFor(view.getClass());
        return SessionReplayMarks.marksOf(view) != 0 || reader != null && reader.hidesAt(view, x, y);
    }

    /** Whether a view keeps touches, or the sight, from what lies under it */
    private static boolean covers(@NonNull View view) {
        if (view.isClickable() || view.isLongClickable()) {
            return true;
        }
        Drawable background = view.getBackground();
        return background != null && background.getOpacity() == PixelFormat.OPAQUE && view.getAlpha() >= 1f;
    }
}
