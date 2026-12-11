package ly.count.android.sdk.sessionreplay.compose.internal;

import androidx.annotation.NonNull;
import androidx.compose.ui.semantics.SemanticsNode;

/**
 * Tells whether a node of the tree is not on the screen although the tree keeps it: a node Compose has not placed, such
 * as a label that is left out while it is not shown. How transparent a node is drawn is internal to Compose and is not
 * read, so a node faded out completely is still recorded.
 */
final class ComposeVisibility {
    /** Holds only static methods */
    private ComposeVisibility() {
    }

    /**
     * Whether a node is not on the screen.
     *
     * @param node the node
     * @return true when Compose has not placed it
     */
    static boolean isHidden(@NonNull SemanticsNode node) {
        return !node.getLayoutInfo().isPlaced();
    }
}
