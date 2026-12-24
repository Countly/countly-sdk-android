package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the look of what is masked or blocked as it was first recorded: a key that looks pressed tells what is entered.
 * Its texts, and where it is, still follow the screen. Main thread only.
 */
final class SessionReplayHeldLooks {
    /** Where a node's opacity is in its style */
    private static final int STYLE_OPACITY = 8;
    /** A hidden box up to this size, in dp, that grows, shrinks or moves this little is one that is pressed */
    private static final int PRESSED_SIZE_DP = 200;
    private static final float PRESSED_SCALE = 0.25f;
    private static final float PRESSED_SHIFT_DP = 4f;

    /** The nodes of the scene being read that are in something masked or blocked */
    private final Set<Integer> hidden = new HashSet<>();

    /** Forgets the nodes of the scene read before */
    void begin() {
        hidden.clear();
    }

    /**
     * Notes nodes as ones in something masked or blocked.
     *
     * @param scene the scene being read
     * @param first the first of them in the scene, up to its end
     */
    void hide(@NonNull List<List<Object>> scene, int first) {
        for (List<Object> node : scene.subList(first, scene.size())) {
            hidden.add((Integer) node.get(SessionReplayRecorder.NODE_ID));
        }
    }

    /**
     * Gives what is hidden the look it had.
     *
     * @param scene the scene that was read
     * @param last the scene recorded last, by the IDs of its nodes
     * @return the scene to record
     */
    @NonNull List<List<Object>> hold(@NonNull List<List<Object>> scene, @NonNull Map<Integer, List<Object>> last) {
        if (hidden.isEmpty() || last.isEmpty()) {
            return scene;
        }
        Set<Object> parents = new HashSet<>();
        for (List<Object> node : scene) {
            parents.add(node.get(SessionReplayRecorder.NODE_PARENT));
        }
        List<List<Object>> held = new ArrayList<>(scene.size());
        for (List<Object> node : scene) {
            Integer id = (Integer) node.get(SessionReplayRecorder.NODE_ID);
            List<Object> before = last.get(id);
            if (!hidden.contains(id)) {
                held.add(node);
            } else if (before != null) {
                held.add(withLookOf(before, node));
            } else if (parents.contains(id) || !showsAPress(node, last)) {
                held.add(node);
            }
        }
        return held;
    }

    /** Whether a node that was not there is a box that came up in a button that was, which is how it shows a press */
    private static boolean showsAPress(@NonNull List<Object> node, @NonNull Map<Integer, List<Object>> last) {
        List<Object> parent = last.get((Integer) node.get(SessionReplayRecorder.NODE_PARENT));
        return parent != null && kindOf(parent) == SessionReplayRecorder.KIND_BUTTON && kindOf(node) == SessionReplayRecorder.KIND_SURFACE
            && !hasText(node);
    }

    /** A node with the kind, the style and the checked state it had, and with its box when that only changed as one that is pressed does */
    @NonNull private static List<Object> withLookOf(@NonNull List<Object> before, @NonNull List<Object> node) {
        boolean otherKind = kindOf(node) != kindOf(before) && (hasNoOtherLook(kindOf(node)) || hasNoOtherLook(kindOf(before)));
        if (otherKind || hasText(node) != hasText(before)) {
            return node;
        }

        List<Object> held = new ArrayList<>(node);
        held.set(SessionReplayRecorder.NODE_KIND, before.get(SessionReplayRecorder.NODE_KIND));
        held.set(SessionReplayRecorder.NODE_STYLE, styleOf(before, node));
        int checked = flagsOf(before) & SessionReplayRecorder.FLAG_CHECKED;
        held.set(SessionReplayRecorder.NODE_FLAGS, flagsOf(node) & ~SessionReplayRecorder.FLAG_CHECKED | checked);
        Object text = node.get(SessionReplayRecorder.NODE_TEXT);
        boolean sameText = !hasText(node) || text.equals(before.get(SessionReplayRecorder.NODE_TEXT));
        if (sameText && isPressedAlong(0, before, node) && isPressedAlong(1, before, node)) {
            for (int place = SessionReplayRecorder.NODE_LEFT; place < SessionReplayRecorder.NODE_LEFT + 4; place++) {
                held.set(place, before.get(place));
            }
        }
        return held;
    }

    /** The style a node had. One first seen while it faded in is shown in full once it is. */
    @SuppressWarnings("unchecked") @NonNull private static List<String> styleOf(@NonNull List<Object> before, @NonNull List<Object> node) {
        List<String> had = (List<String>) before.get(SessionReplayRecorder.NODE_STYLE);
        String opacity = ((List<String>) node.get(SessionReplayRecorder.NODE_STYLE)).get(STYLE_OPACITY);
        if (Float.parseFloat(opacity) <= Float.parseFloat(had.get(STYLE_OPACITY))) {
            return had;
        }
        List<String> style = new ArrayList<>(had);
        style.set(STYLE_OPACITY, opacity);
        return style;
    }

    /** Whether the box of a node changed along an axis, 0 across and 1 down, no more than that of one that is pressed */
    private static boolean isPressedAlong(int axis, @NonNull List<Object> before, @NonNull List<Object> node) {
        int from = (Integer) before.get(SessionReplayRecorder.NODE_LEFT + axis);
        int size = (Integer) before.get(SessionReplayRecorder.NODE_LEFT + 2 + axis);
        int newFrom = (Integer) node.get(SessionReplayRecorder.NODE_LEFT + axis);
        int newSize = (Integer) node.get(SessionReplayRecorder.NODE_LEFT + 2 + axis);
        return Math.max(size, newSize) <= PRESSED_SIZE_DP && Math.abs(newSize - size) <= size * PRESSED_SCALE
            && Math.abs(newFrom + newSize / 2f - from - size / 2f) <= PRESSED_SHIFT_DP;
    }

    /** Whether a node of a kind is no box with a look that could be another one's */
    private static boolean hasNoOtherLook(int kind) {
        return kind == SessionReplayRecorder.KIND_BLOCKED || kind == SessionReplayRecorder.KIND_SCROLL;
    }

    private static boolean hasText(@NonNull List<Object> node) {
        return node.get(SessionReplayRecorder.NODE_TEXT) != null;
    }

    private static int kindOf(@NonNull List<Object> node) {
        return (Integer) node.get(SessionReplayRecorder.NODE_KIND);
    }

    private static int flagsOf(@NonNull List<Object> node) {
        return (Integer) node.get(SessionReplayRecorder.NODE_FLAGS);
    }
}
