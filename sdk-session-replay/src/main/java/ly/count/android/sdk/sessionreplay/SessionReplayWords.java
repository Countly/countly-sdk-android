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
     * The words on a tapped view. They come from the scene sent last and never from the view, so they say no more than the
     * recording does. A tap on a background that takes taps has only those of the text under the finger.
     *
     * @param view the view
     * @param x where across the screen the tap was, in dp
     * @param y where down the screen the tap was, in dp
     * @param ids the IDs of the nodes views are recorded as
     * @param scene the scene sent last
     * @return the words, or null when the recording shows none, or only placeholders for them
     */
    @Nullable static String on(@NonNull View view, int x, int y, @NonNull Map<Object, Integer> ids, @NonNull SessionReplaySceneDiff scene) {
        if (view instanceof ViewGroup && !view.isClickable() && !view.isLongClickable()) {
            // the tap was on nothing that is in the group
            return null;
        }
        String texts;
        if (view instanceof ViewGroup && isBackground(view)) {
            texts = scene.textAt(x, y);
        } else {
            Set<Integer> nodes = new HashSet<>();
            addNodesOf(view, ids, scene.sentScene(), nodes);
            texts = scene.textsOf(nodes);
        }
        String words = SessionReplayTexts.cutTo(texts.replaceAll("[\\s\\u00A0]+", " ").trim(), MAX_LENGTH).trim();
        return words.matches("[* ]*") ? null : words;
    }

    /**
     * Whether a group that takes taps is a background, as one that closes the keyboard, and not a row or a card, which is tapped
     * as a whole. It is when it scrolls, or when it covers half of its window or more.
     */
    private static boolean isBackground(@NonNull View group) {
        View window = group.getRootView();
        return SessionReplayViewKinds.isScrollContainer(group) || 2L * group.getWidth() * group.getHeight() >= (long) window.getWidth() * window.getHeight();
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
