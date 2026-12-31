package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns each read of the screen into a frame: the whole scene for a keyframe, otherwise what changed since the read
 * before, with the nodes a player has to draw again to keep the order of the screen. Main thread only.
 */
final class SessionReplaySceneDiff {
    private static final int MAX_SIBLINGS_COMPARED = 200;
    private Map<Integer, List<Object>> lastScene;
    private List<Integer> lastOrder;
    /** The nodes in the order a player draws them in: as the last whole scene had them, with nodes sent since drawn last */
    private List<Integer> shownOrder;

    /** The scene sent last, by the IDs of its nodes, or an empty one */
    @NonNull Map<Integer, List<Object>> sentScene() {
        return lastScene != null ? lastScene : Collections.<Integer, List<Object>>emptyMap();
    }

    /**
     * The texts of some nodes and of what is in them.
     *
     * @param ids nodes of the scene sent last, to which those in them are added
     * @return the texts in the order they are drawn, joined by a space
     */
    @NonNull String textsOf(@NonNull Set<Integer> ids) {
        if (ids.isEmpty()) {
            return "";
        }
        StringBuilder texts = new StringBuilder();
        for (Integer id : lastOrder) {
            List<Object> node = lastScene.get(id);
            if (ids.contains((Integer) node.get(SessionReplayRecorder.NODE_PARENT))) {
                ids.add(id);
            }
            Object text = ids.contains(id) ? node.get(SessionReplayRecorder.NODE_TEXT) : null;
            if (text != null) {
                texts.append(texts.length() > 0 ? " " : "").append(text);
            }
        }
        return texts.toString();
    }

    /**
     * The text at a place of the screen.
     *
     * @param x where across the screen, in dp
     * @param y where down the screen, in dp
     * @return the text of the topmost node there in the scene sent last, or an empty one when that has none
     */
    @NonNull String textAt(int x, int y) {
        Object text = null;
        // where the place is within each node that is there
        Map<Integer, int[]> places = new HashMap<>(Collections.singletonMap(0, new int[] { x, y }));
        for (Integer id : lastOrder) {
            List<Object> node = lastScene.get(id);
            int[] place = places.get((Integer) node.get(SessionReplayRecorder.NODE_PARENT));
            int left = place != null ? place[0] - (Integer) node.get(3) : -1;
            int top = place != null ? place[1] - (Integer) node.get(4) : -1;
            if (left >= 0 && top >= 0 && left < (Integer) node.get(5) && top < (Integer) node.get(6)) {
                text = node.get(SessionReplayRecorder.NODE_TEXT);
                SessionReplayRecorder.ScrollOffset scrolled = node.size() > 10 ? (SessionReplayRecorder.ScrollOffset) node.get(10) : new SessionReplayRecorder.ScrollOffset(0, 0);
                places.put(id, new int[] { left + scrolled.x, top + scrolled.y });
            }
        }
        return text != null ? (String) text : "";
    }

    /**
     * The frame of a scene.
     *
     * @param scene the nodes read, in the order they are drawn
     * @param keyframe whether the whole scene is sent; the first scene always is
     * @param timestamp when the scene was read, in milliseconds
     * @param widthDp the width of the screen in dp
     * @param heightDp the height of the screen in dp
     * @return the frame, or an empty list when nothing changed
     */
    @NonNull List<Object> frameOf(@NonNull List<List<Object>> scene, boolean keyframe, long timestamp, int widthDp, int heightDp) {
        boolean full = keyframe || lastScene == null;
        Map<Integer, List<Object>> current = new HashMap<>(scene.size() * 2);
        List<Integer> order = new ArrayList<>(scene.size());
        for (List<Object> node : scene) {
            Integer id = (Integer) node.get(SessionReplayRecorder.NODE_ID);
            current.put(id, node);
            order.add(id);
        }

        List<List<Object>> upserts = scene;
        List<Integer> removes = new ArrayList<>();
        if (full) {
            shownOrder = order;
        } else {
            removes = removedSince(current);
            upserts = keepDrawOrder(scene, current, order, changedSince(scene, current, !removes.isEmpty()), removes);
        }
        lastScene = current;
        lastOrder = order;
        if (!full && upserts.isEmpty() && removes.isEmpty()) {
            return Collections.emptyList();
        }

        List<Object> frame = new ArrayList<>(6);
        frame.add(timestamp);
        frame.add(full ? 1 : 0);
        frame.add(widthDp);
        frame.add(heightDp);
        frame.add(upserts);
        frame.add(removes);
        return frame;
    }

    /**
     * What changed, with the nodes a player has to draw again so that it draws the screen in its order. What changed does
     * not say where a node is among the nodes beside it, so a player draws a node that is new over them; the nodes that
     * are to be drawn over it are sent again, which draws them last. The same nodes in the same order are drawn as they
     * were.
     *
     * @param removes the nodes removed, to which the nodes sent again are added, as a player has to drop them first
     * @return the nodes to send
     */
    @NonNull private List<List<Object>> keepDrawOrder(@NonNull List<List<Object>> scene, @NonNull Map<Integer, List<Object>> current, @NonNull List<Integer> order,
        @NonNull List<List<Object>> upserts, @NonNull List<Integer> removes) {
        boolean sameOrder = shownOrder != null && order.equals(lastOrder);
        List<Integer> shown = sameOrder ? shownOrder : orderShownAfter(!removes.isEmpty(), current, order);
        List<Integer> again = new ArrayList<>();
        Set<Integer> redrawn = sameOrder ? Collections.<Integer>emptySet() : nodesToDrawAgain(shown, order, current, again);
        if (redrawn.isEmpty()) {
            shownOrder = shown;
            return upserts;
        }

        List<Integer> kept = keptInPlace(shown, redrawn, current, !removes.isEmpty());
        List<List<Object>> withRedrawn = withNodesDrawnAgain(scene, upserts, redrawn, kept);
        for (Integer id : again) {
            if (lastScene.containsKey(id)) {
                removes.add(id);
            }
        }
        shownOrder = kept;
        return withRedrawn;
    }

    /**
     * The nodes to send: the changed ones and the ones drawn again, in the order of the scene.
     *
     * @param kept the nodes a player keeps in place, to which the rest are added in the order of the scene
     */
    @NonNull private static List<List<Object>> withNodesDrawnAgain(@NonNull List<List<Object>> scene, @NonNull List<List<Object>> upserts, @NonNull Set<Integer> redrawn,
        @NonNull List<Integer> kept) {
        Set<Integer> changedIds = new HashSet<>(upserts.size() * 2);
        for (List<Object> node : upserts) {
            changedIds.add((Integer) node.get(SessionReplayRecorder.NODE_ID));
        }
        Set<Integer> keptIds = new HashSet<>(kept);
        List<List<Object>> withRedrawn = new ArrayList<>();
        for (List<Object> node : scene) {
            Integer id = (Integer) node.get(SessionReplayRecorder.NODE_ID);
            if (redrawn.contains(id) || changedIds.contains(id)) {
                withRedrawn.add(node);
            }
            if (!keptIds.contains(id)) {
                kept.add(id);
            }
        }
        return withRedrawn;
    }

    /** The nodes a player keeps where it has them: the ones not drawn again, not new and not under a removed node */
    @NonNull private List<Integer> keptInPlace(@NonNull List<Integer> shown, @NonNull Set<Integer> redrawn, @NonNull Map<Integer, List<Object>> current, boolean anyRemoved) {
        List<Integer> kept = new ArrayList<>(shown.size());
        for (Integer id : shown) {
            List<Object> before = lastScene.get(id);
            if (!redrawn.contains(id) && before != null && !(anyRemoved && wasUnderRemovedNode(before, current))) {
                kept.add(id);
            }
        }
        return kept;
    }

    /** The nodes of the scene before that are gone; a removal takes the nodes under it along, so only the topmost one is listed */
    @NonNull private List<Integer> removedSince(@NonNull Map<Integer, List<Object>> current) {
        List<Integer> removes = new ArrayList<>();
        for (Integer id : lastOrder) {
            if (current.containsKey(id)) {
                continue;
            }
            Integer parent = (Integer) lastScene.get(id).get(SessionReplayRecorder.NODE_PARENT);
            if (!lastScene.containsKey(parent) || current.containsKey(parent)) {
                removes.add(id);
            }
        }
        return removes;
    }

    /** The nodes that are new or changed since the scene before, and those that sat under a removed node */
    @NonNull private List<List<Object>> changedSince(@NonNull List<List<Object>> scene, @NonNull Map<Integer, List<Object>> current, boolean anyRemoved) {
        List<List<Object>> changed = new ArrayList<>();
        for (List<Object> node : scene) {
            List<Object> before = lastScene.get(node.get(SessionReplayRecorder.NODE_ID));
            if (before == null || !before.equals(node) || anyRemoved && wasUnderRemovedNode(before, current)) {
                changed.add(node);
            }
        }
        return changed;
    }

    /** The order a player draws the nodes in once it has what changed: the nodes it keeps in the order it had them, then the rest */
    @NonNull private List<Integer> orderShownAfter(boolean anyRemoved, @NonNull Map<Integer, List<Object>> current, @NonNull List<Integer> order) {
        List<Integer> shown = new ArrayList<>(order.size());
        Set<Integer> kept = new HashSet<>(order.size() * 2);
        if (shownOrder != null) {
            for (Integer id : shownOrder) {
                List<Object> before = lastScene.get(id);
                if (!current.containsKey(id) || before == null || anyRemoved && wasUnderRemovedNode(before, current)) {
                    continue;
                }
                shown.add(id);
                kept.add(id);
            }
        }
        for (Integer id : order) {
            if (!kept.contains(id)) {
                shown.add(id);
            }
        }
        return shown;
    }

    /**
     * The nodes a player would draw under a node beside them that they are over on the screen, with what is inside them.
     * Only nodes that overlap count, as the order of the others can not be seen.
     *
     * @param roots gets the topmost of those nodes
     */
    @NonNull private static Set<Integer> nodesToDrawAgain(@NonNull List<Integer> shown, @NonNull List<Integer> order, @NonNull Map<Integer, List<Object>> current, @NonNull List<Integer> roots) {
        Map<Integer, Integer> place = new HashMap<>(shown.size() * 2);
        for (int index = 0; index < shown.size(); index++) {
            place.put(shown.get(index), index);
        }
        Map<Integer, List<Integer>> children = new HashMap<>();
        Set<Integer> mixed = childrenInOrder(order, current, place, children);
        Set<Integer> redrawn = new HashSet<>();
        if (mixed.isEmpty()) {
            return redrawn;
        }
        Map<Integer, Integer> firstAgain = new HashMap<>();
        Map<Integer, Integer> seen = new HashMap<>();
        for (Integer id : order) {
            Integer parent = (Integer) current.get(id).get(SessionReplayRecorder.NODE_PARENT);
            if (redrawn.contains(parent)) {
                redrawn.add(id);
                continue;
            }
            if (!mixed.contains(parent)) {
                continue;
            }
            Integer from = firstAgain.get(parent);
            if (from == null) {
                from = firstChildToDrawAgain(children.get(parent), place, current);
                firstAgain.put(parent, from);
            }
            Integer index = seen.get(parent);
            int at = index == null ? 0 : index;
            seen.put(parent, at + 1);
            if (at >= from) {
                redrawn.add(id);
                roots.add(id);
            }
        }
        return redrawn;
    }

    /**
     * Lists the children of every node in the order they are drawn in.
     *
     * @param children gets the children of each node
     * @return the nodes whose children a player has in another order
     */
    @NonNull private static Set<Integer> childrenInOrder(@NonNull List<Integer> order, @NonNull Map<Integer, List<Object>> current, @NonNull Map<Integer, Integer> place,
        @NonNull Map<Integer, List<Integer>> children) {
        Set<Integer> mixed = new HashSet<>();
        for (Integer id : order) {
            Integer parent = (Integer) current.get(id).get(SessionReplayRecorder.NODE_PARENT);
            List<Integer> list = children.get(parent);
            if (list == null) {
                list = new ArrayList<>();
                children.put(parent, list);
            }
            if (!list.isEmpty() && place.get(list.get(list.size() - 1)) > place.get(id)) {
                mixed.add(parent);
            }
            list.add(id);
        }
        return mixed;
    }

    /**
     * Where in the children of a node those start that are to be sent again: after the first one a player draws over a
     * later one that it overlaps. The count of the children when there is none.
     */
    private static int firstChildToDrawAgain(@NonNull List<Integer> list, @NonNull Map<Integer, Integer> place, @NonNull Map<Integer, List<Object>> current) {
        for (int under = 0; under + 1 < list.size(); under++) {
            int underPlace = place.get(list.get(under));
            List<Object> underNode = current.get(list.get(under));
            for (int over = under + 1; over < list.size(); over++) {
                if (place.get(list.get(over)) > underPlace) {
                    continue;
                }
                // with very many children the boxes are not compared, every wrong order counts
                if (list.size() > MAX_SIBLINGS_COMPARED || overlap(underNode, current.get(list.get(over)))) {
                    return under + 1;
                }
            }
        }
        return list.size();
    }

    /** Whether the boxes of two nodes of one parent overlap */
    private static boolean overlap(@NonNull List<Object> first, @NonNull List<Object> second) {
        int left = Math.max((Integer) first.get(3), (Integer) second.get(3));
        int top = Math.max((Integer) first.get(4), (Integer) second.get(4));
        int right = Math.min((Integer) first.get(3) + (Integer) first.get(5), (Integer) second.get(3) + (Integer) second.get(5));
        int bottom = Math.min((Integer) first.get(4) + (Integer) first.get(6), (Integer) second.get(4) + (Integer) second.get(6));
        return right > left && bottom > top;
    }

    /** Whether a node that is still there sat under one that is gone, and so has to be sent again */
    private boolean wasUnderRemovedNode(@NonNull List<Object> node, @NonNull Map<Integer, List<Object>> current) {
        Integer parent = (Integer) node.get(SessionReplayRecorder.NODE_PARENT);
        while (parent != 0) {
            List<Object> ancestor = lastScene.get(parent);
            if (ancestor == null) {
                return false;
            }
            if (!current.containsKey(parent)) {
                return true;
            }
            parent = (Integer) ancestor.get(SessionReplayRecorder.NODE_PARENT);
        }
        return false;
    }
}
