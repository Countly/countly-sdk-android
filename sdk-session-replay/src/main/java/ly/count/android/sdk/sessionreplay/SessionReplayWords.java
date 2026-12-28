package ly.count.android.sdk.sessionreplay;

import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The words on a tapped view as the recording shows them. Main thread only. */
final class SessionReplayWords {
    private static final int MAX_LENGTH = 64;

    /** Holds only static methods */
    private SessionReplayWords() {
    }

    /**
     * The words on a view. They come from the scene sent last and never from the view, so they say no more than the
     * recording does.
     *
     * @param view the view
     * @param ids the IDs of the nodes views are recorded as
     * @param scene the scene sent last
     * @return the words, or null when the recording shows none, or only placeholders for them
     */
    @Nullable static String on(@NonNull View view, @NonNull Map<Object, Integer> ids, @NonNull SessionReplaySceneDiff scene) {
        boolean isControl = (view.isClickable() || view.isLongClickable()) && !SessionReplayViewKinds.isScrollContainer(view);
        if (view instanceof ViewGroup && !isControl) {
            // the tap was on a list or a background, and on nothing that is in it
            return null;
        }
        Set<Integer> nodes = new HashSet<>();
        addNodesOf(view, ids, scene.sentScene(), nodes);
        String words = SessionReplayTexts.cutTo(scene.textsOf(nodes).replaceAll("[\\s\\u00A0]+", " ").trim(), MAX_LENGTH).trim();
        return words.matches("[* ]*") ? null : words;
    }

    /** Adds the node of a view in the scene, or those of the views in it when it has none of its own */
    private static void addNodesOf(@NonNull View view, @NonNull Map<Object, Integer> ids, @NonNull Map<Integer, ?> scene, @NonNull Set<Integer> nodes) {
        Integer id = ids.get(view);
        if (id != null && scene.containsKey(id)) {
            nodes.add(id);
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                addNodesOf(group.getChildAt(index), ids, scene, nodes);
            }
        }
    }
}
