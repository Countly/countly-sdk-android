package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.HashMap;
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
    /** Those of the scene read before */
    private final Set<Integer> hiddenBefore = new HashSet<>();

    /** Goes on to the next scene */
    void begin() {
        hiddenBefore.clear();
        hiddenBefore.addAll(hidden);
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
        List<List<Object>> stayed = new ArrayList<>();
        List<List<Object>> fresh = new ArrayList<>();
        Map<Integer, List<Object>> current = new HashMap<>();
        for (List<Object> node : scene) {
            Integer id = idOf(node);
            current.put(id, node);
            if (hidden.contains(id)) {
                (last.containsKey(id) ? stayed : fresh).add(node);
            }
        }

        Map<Integer, Integer> renamed = new HashMap<>();
        Set<Integer> dropped = new HashSet<>();
        if (!stayed.isEmpty() && !fresh.isEmpty()) {
            findChanges(stayed, fresh, current, last, renamed, dropped);
        }
        List<List<Object>> held = new ArrayList<>(scene.size());
        for (List<Object> node : scene) {
            if (dropped.contains(idOf(node))) {
                continue;
            }
            List<Object> placed = renamed.isEmpty() && dropped.isEmpty() ? node : withParentKept(node, current, renamed, dropped);
            List<Object> before = hidden.contains(idOf(placed)) ? last.get(idOf(placed)) : null;
            held.add(before != null ? withLookOf(before, placed) : placed);
        }
        return held;
    }

    /**
     * Finds, among what is new in something hidden, the views made again for their other look, in the place of ones that
     * are gone, and what comes up over something small that was there, which is how that shows a press: a box, or the
     * letter of a key drawn large.
     */
    private void findChanges(@NonNull List<List<Object>> stayed, @NonNull List<List<Object>> fresh, @NonNull Map<Integer, List<Object>> current,
        @NonNull Map<Integer, List<Object>> last, @NonNull Map<Integer, Integer> renamed, @NonNull Set<Integer> dropped) {
        List<int[]> small = new ArrayList<>();
        for (List<Object> node : stayed) {
            addSmall(small, boxOf(last.get(idOf(node)), last));
        }
        List<Integer> gone = new ArrayList<>();
        for (Integer id : hiddenBefore) {
            // (many new ones are another screen)
            if (fresh.size() <= stayed.size() && last.containsKey(id) && !current.containsKey(id)) {
                gone.add(id);
            }
        }
        for (List<Object> node : fresh) {
            int[] box = boxOf(node, current);
            for (Integer id : gone) {
                List<Object> before = last.get(id);
                if (hasText(before) == hasText(node) && isPressed(boxOf(before, last), box)) {
                    renamed.put(idOf(node), id);
                    gone.remove(id);
                    hidden.add(id);
                    addSmall(small, boxOf(before, last));
                    break;
                }
            }
        }
        for (List<Object> node : fresh) {
            boolean isMark = hasText(node) ? ((String) node.get(SessionReplayRecorder.NODE_TEXT)).trim().length() == 1 : kindOf(node) == SessionReplayRecorder.KIND_SURFACE;
            if (isMark && !renamed.containsKey(idOf(node)) && isOverAny(boxOf(node, current), small)) {
                dropped.add(idOf(node));
            }
        }
    }

    /** A node under the nearest node that is recorded, in its place there, and with the ID it had */
    @NonNull private static List<Object> withParentKept(@NonNull List<Object> read, @NonNull Map<Integer, List<Object>> current, @NonNull Map<Integer, Integer> renamed, @NonNull Set<Integer> dropped) {
        List<Object> node = new ArrayList<>(read);
        Integer parent = (Integer) read.get(SessionReplayRecorder.NODE_PARENT);
        while (dropped.contains(parent)) {
            List<Object> around = current.get(parent);
            for (int place = SessionReplayRecorder.NODE_LEFT; place < SessionReplayRecorder.NODE_LEFT + 2; place++) {
                node.set(place, (Integer) node.get(place) + (Integer) around.get(place));
            }
            parent = (Integer) around.get(SessionReplayRecorder.NODE_PARENT);
        }
        Integer id = idOf(read);
        node.set(SessionReplayRecorder.NODE_ID, renamed.containsKey(id) ? renamed.get(id) : id);
        node.set(SessionReplayRecorder.NODE_PARENT, renamed.containsKey(parent) ? renamed.get(parent) : parent);
        return node;
    }

    /** Where a node is on the screen, but for how far it is scrolled: left, top, width and height */
    @NonNull private static int[] boxOf(@NonNull List<Object> node, @NonNull Map<Integer, List<Object>> nodes) {
        int[] box = { 0, 0, (Integer) node.get(SessionReplayRecorder.NODE_LEFT + 2), (Integer) node.get(SessionReplayRecorder.NODE_LEFT + 3) };
        for (List<Object> at = node; at != null; at = nodes.get((Integer) at.get(SessionReplayRecorder.NODE_PARENT))) {
            box[0] += (Integer) at.get(SessionReplayRecorder.NODE_LEFT);
            box[1] += (Integer) at.get(SessionReplayRecorder.NODE_LEFT + 1);
        }
        return box;
    }

    /** Keeps a box that is as small as a key, or as a row of a list, at least across or down */
    private static void addSmall(@NonNull List<int[]> small, @NonNull int[] box) {
        if (Math.min(box[2], box[3]) <= PRESSED_SIZE_DP) {
            small.add(box);
        }
    }

    /** Whether a small box lies over another one, by half of the smaller one or more */
    private static boolean isOverAny(@NonNull int[] box, @NonNull List<int[]> others) {
        if (Math.min(box[2], box[3]) > PRESSED_SIZE_DP) {
            return false;
        }
        for (int[] other : others) {
            long across = Math.min(box[0] + box[2], other[0] + other[2]) - Math.max(box[0], other[0]);
            long down = Math.min(box[1] + box[3], other[1] + other[3]) - Math.max(box[1], other[1]);
            if (across > 0 && down > 0 && across * down * 2 >= Math.min((long) box[2] * box[3], (long) other[2] * other[3])) {
                return true;
            }
        }
        return false;
    }

    @NonNull private static Integer idOf(@NonNull List<Object> node) {
        return (Integer) node.get(SessionReplayRecorder.NODE_ID);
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
        if (sameText && isPressed(placeOf(before), placeOf(node))) {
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

    /** A node's box in the node it is in */
    @NonNull private static int[] placeOf(@NonNull List<Object> node) {
        int[] box = new int[4];
        for (int side = 0; side < box.length; side++) {
            box[side] = (Integer) node.get(SessionReplayRecorder.NODE_LEFT + side);
        }
        return box;
    }

    /** Whether a box changed no more than that of one that is pressed */
    private static boolean isPressed(@NonNull int[] before, @NonNull int[] box) {
        for (int axis = 0; axis < 2; axis++) {
            int size = before[2 + axis];
            int newSize = box[2 + axis];
            if (Math.max(size, newSize) > PRESSED_SIZE_DP || Math.abs(newSize - size) > size * PRESSED_SCALE
                || Math.abs(box[axis] + newSize / 2f - before[axis] - size / 2f) > PRESSED_SHIFT_DP) {
                return false;
            }
        }
        return true;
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
