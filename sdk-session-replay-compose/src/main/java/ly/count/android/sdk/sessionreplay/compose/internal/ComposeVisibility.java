package ly.count.android.sdk.sessionreplay.compose.internal;

import androidx.annotation.NonNull;
import androidx.compose.ui.semantics.SemanticsNode;
import java.lang.reflect.Method;

/**
 * Tells whether a node of the tree is not on the screen although the tree keeps it: a node Compose has not placed, such as
 * a label that is left out while it is not shown, or one it draws fully transparent, such as a label that fades out.
 * Whether a node is placed is public API. How transparent it is stays internal to Compose, so it is read by reflection,
 * and a Compose version that does not have it reads every placed node as visible.
 */
final class ComposeVisibility {
    /** Newer Compose versions: the alpha of a node and of what is drawn around it */
    private static final String EFFECTIVE_ALPHA = "computeEffectiveAlpha";
    /** Older Compose versions; the name ends with the module Compose was built as, such as isTransparent$ui_release */
    private static final String TRANSPARENT = "isTransparent";

    private static Method alpha;
    private static Method transparent;
    private static boolean looked;

    private ComposeVisibility() {
    }

    static boolean isHidden(@NonNull SemanticsNode node) {
        if (!node.getLayoutInfo().isPlaced()) {
            return true;
        }
        look(node);
        try {
            if (alpha != null) {
                return ((Float) alpha.invoke(node)) <= 0f;
            }
            return transparent != null && Boolean.TRUE.equals(transparent.invoke(node));
        } catch (Exception | LinkageError e) {
            alpha = null;
            transparent = null;
            return false;
        }
    }

    private static synchronized void look(@NonNull SemanticsNode node) {
        if (looked) {
            return;
        }
        looked = true;
        try {
            for (Method candidate : node.getClass().getDeclaredMethods()) {
                if (candidate.getParameterTypes().length != 0) {
                    continue;
                }
                if (candidate.getName().equals(EFFECTIVE_ALPHA) && candidate.getReturnType() == float.class) {
                    candidate.setAccessible(true);
                    alpha = candidate;
                } else if (candidate.getName().startsWith(TRANSPARENT) && candidate.getReturnType() == boolean.class) {
                    candidate.setAccessible(true);
                    transparent = candidate;
                }
            }
        } catch (Exception | LinkageError e) {
            alpha = null;
            transparent = null;
        }
    }
}
