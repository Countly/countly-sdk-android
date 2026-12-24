package ly.count.android.sdk.sessionreplay.internal;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;

/**
 * Reads what a view drawn by another UI toolkit shows, such as a Jetpack Compose screen, for Session Replay. Without a
 * reader such a view is recorded as one empty box. Public only for Countly's own libraries.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public interface ContentReader {
    /**
     * Whether this reader reads views of a class. The answer is kept for the class.
     *
     * @param viewClass the class of a view the recording meets
     * @return true when this reader reads views of the class
     */
    boolean reads(@NonNull Class<? extends View> viewClass);

    /**
     * Reads what the view shows now into the scene. Called on the main thread while the screen is read.
     *
     * @param view a view of a class this reader reads
     * @param scene where the nodes go, below the node of the view
     */
    void read(@NonNull View view, @NonNull ContentScene scene);

    /**
     * Whether what the view shows at a place is masked or blocked by a marker of the app. Called on the main thread when
     * a finger goes down there.
     *
     * @param view a view of a class this reader reads
     * @param x where across the view, in pixels from its left edge
     * @param y where down the view, in pixels from its top edge
     * @return true when a touch there may not be recorded
     */
    boolean hidesAt(@NonNull View view, float x, float y);
}
