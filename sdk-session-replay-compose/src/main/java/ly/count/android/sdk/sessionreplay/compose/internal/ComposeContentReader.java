package ly.count.android.sdk.sessionreplay.compose.internal;

import android.annotation.SuppressLint;
import android.graphics.RectF;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.compose.ui.geometry.Rect;
import androidx.compose.ui.platform.AbstractComposeView;
import androidx.compose.ui.platform.ViewRootForTest;
import androidx.compose.ui.semantics.SemanticsActions;
import androidx.compose.ui.semantics.SemanticsConfiguration;
import androidx.compose.ui.semantics.SemanticsNode;
import androidx.compose.ui.semantics.SemanticsProperties;
import androidx.compose.ui.semantics.SemanticsPropertyKey;
import androidx.compose.ui.state.ToggleableState;
import androidx.compose.ui.text.AnnotatedString;
import java.util.List;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentScene;

/**
 * Reads a Jetpack Compose screen from its semantics tree, the description of the screen Compose keeps for
 * accessibility services and tests, through public API only. Texts, fields, buttons, toggles, pictures that describe
 * themselves and scroll containers are read with where they are; colors are not part of the tree and are not recorded.
 */
final class ComposeContentReader implements ContentReader {
    /** How deep the tree is read, so that a screen nested without end can not exhaust the stack */
    private static final int MAX_DEPTH = 150;
    /** Something typed that is this long is found in a longer text of its field too */
    private static final int LEAST_CODE = 4;
    /** How much wider than high a toggle is for it to be a switch */
    private static final float SWITCH_SHAPE = 1.3f;
    /** What the role of a tab reads as; a role has no other form that Java can compare */
    private static final String TAB_ROLE = "Tab";

    private final int[] location = new int[2];
    private final ComposeTextLooks looks = new ComposeTextLooks();
    @NonNull private DisplayMetrics metrics = new DisplayMetrics();
    /** How many elements this read added so far, to tell whether anything inside a node was read */
    private int added;

    @Override public boolean reads(@NonNull Class<? extends View> viewClass) {
        return AbstractComposeView.class.isAssignableFrom(viewClass);
    }

    @Override public void read(@NonNull View view, @NonNull ContentScene scene) {
        SemanticsNode root = semanticsRootOf(view);
        if (root == null) {
            return;
        }
        view.getLocationInWindow(location);
        metrics = view.getResources().getDisplayMetrics();
        added = 0;
        visit(root, ContentScene.VIEW, false, false, null, scene, 0);
    }

    @Override public boolean hidesAt(@NonNull View view, float x, float y) {
        SemanticsNode root = semanticsRootOf(view);
        if (root == null) {
            return false;
        }
        view.getLocationInWindow(location);
        return isMarkedAt(root, x, y, 0);
    }

    /** Whether a node, or one inside it, has a marker and is drawn at a place. A tree too deep to read counts as one. */
    private boolean isMarkedAt(@NonNull SemanticsNode node, float x, float y, int depth) {
        if (depth > MAX_DEPTH) {
            return true;
        }
        if (ComposeVisibility.isHidden(node)) {
            return false;
        }
        SemanticsConfiguration config = node.getConfig();
        if ((config.contains(ComposeMarks.MASKED) || config.contains(ComposeMarks.BLOCKED)) && boundsOf(node).contains(x, y)) {
            return true;
        }
        for (SemanticsNode child : node.getChildren()) {
            if (isMarkedAt(child, x, y, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The root of the semantics tree of a Compose view, with nothing merged. The Compose root that holds it is marked for
     * tests, and is public since the first stable Compose release as the one way to read the semantics tree of a view.
     */
    @SuppressLint("VisibleForTests") @Nullable private static SemanticsNode semanticsRootOf(@NonNull View view) {
        ViewRootForTest root = null;
        if (view instanceof ViewRootForTest) {
            root = (ViewRootForTest) view;
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount() && root == null; index++) {
                View child = group.getChildAt(index);
                if (child instanceof ViewRootForTest) {
                    root = (ViewRootForTest) child;
                }
            }
        }
        return root != null ? root.getSemanticsOwner().getUnmergedRootSemanticsNode() : null;
    }

    /** Reads a node and what is inside it, unless it is not on the screen or blocked */
    private void visit(@NonNull SemanticsNode node, int parent, boolean maskedAbove, boolean shownAbove, @Nullable String typedAround, @NonNull ContentScene scene, int depth) {
        if (scene.isFull() || depth > MAX_DEPTH) {
            return;
        }
        RectF bounds = boundsOf(node);
        if (bounds.width() <= 0 || bounds.height() <= 0 || ComposeVisibility.isHidden(node)) {
            return;
        }

        SemanticsConfiguration config = node.getConfig();
        if (config.contains(ComposeMarks.BLOCKED)) {
            scene.addBlocked(node.getId(), parent, bounds);
            return;
        }

        boolean masked = maskedAbove || config.contains(ComposeMarks.MASKED);
        boolean shown = shownAbove || config.contains(ComposeMarks.SHOWN);
        List<SemanticsNode> children = node.getChildren();
        int before = added;
        String typed = config.contains(SemanticsProperties.INSTANCE.getEditableText()) ? plain(valueOf(config, SemanticsProperties.INSTANCE.getEditableText())) : typedAround;
        int inside = add(node.getId(), config, parent, bounds, new boolean[] { masked || showsTyped(config, typedAround), shown }, children.isEmpty(), scene);
        for (SemanticsNode child : children) {
            visit(child, inside, masked, shown, typed, scene, depth + 1);
        }
        if (added == before && !children.isEmpty() && config.contains(SemanticsProperties.INSTANCE.getContentDescription())) {
            // it says what it shows and nothing inside it could be read, as with a drawing or an animation
            scene.addImage(node.getId(), parent, bounds);
            added++;
        }
    }

    @NonNull private static String plain(@Nullable CharSequence text) {
        return text == null ? "" : text.toString().replaceAll("[\\s\\-]", "");
    }

    /** Whether a text in a field shows what is typed in it, or a part, as the cells of a code do */
    private static boolean showsTyped(@NonNull SemanticsConfiguration config, @Nullable String typed) {
        List<AnnotatedString> texts = typed != null && !typed.isEmpty() ? valueOf(config, SemanticsProperties.INSTANCE.getText()) : null;
        String shown = texts == null || texts.isEmpty() ? "" : plain(joined(texts));
        return !shown.isEmpty() && (typed.contains(shown) || typed.length() >= LEAST_CODE && shown.contains(typed));
    }

    /** Where a node is drawn, in pixels from the top left corner of the Compose view, cut to what is on the screen */
    @NonNull private RectF boundsOf(@NonNull SemanticsNode node) {
        Rect window = node.getBoundsInWindow();
        return new RectF(window.getLeft() - location[0], window.getTop() - location[1], window.getRight() - location[0], window.getBottom() - location[1]);
    }

    /**
     * Adds what a node shows.
     *
     * @param marks whether its text is masked by a marker, then whether a marker shows it
     * @return the node to place what is inside it under: its own, or the parent when it shows nothing itself
     */
    private int add(int key, @NonNull SemanticsConfiguration config, int parent, @NonNull RectF bounds, @NonNull boolean[] marks, boolean leaf, @NonNull ContentScene scene) {
        SemanticsProperties properties = SemanticsProperties.INSTANCE;
        if (config.contains(properties.getEditableText()) || config.contains(properties.getPassword())) {
            // what is typed is never recorded, only how long it is
            AnnotatedString typed = valueOf(config, properties.getEditableText());
            int typedLength = typed != null ? typed.getText().length() : 0;
            added++;
            if (typedLength > 0 && !config.contains(properties.getPassword())) {
                scene.noteTyped(typed.getText());
            }
            return scene.addField(key, parent, bounds, typedLength, config.contains(properties.getPassword()), looks.lookOf(config, null, metrics));
        }

        List<AnnotatedString> texts = valueOf(config, properties.getText());
        if (texts != null && !texts.isEmpty()) {
            String text = joined(texts);
            added++;
            scene.addText(key, parent, bounds, text, marks[0], marks[1], looks.lookOf(config, marks[0] ? null : text, metrics));
            return parent;
        }
        return addControl(key, config, parent, bounds, leaf, scene);
    }

    /**
     * Adds a node that shows no text itself: a toggle, a button, a scroll container or a picture.
     *
     * @return the node to place what is inside it under: its own, or the parent when it shows nothing itself
     */
    private int addControl(int key, @NonNull SemanticsConfiguration config, int parent, @NonNull RectF bounds, boolean leaf, @NonNull ContentScene scene) {
        if (leaf && addToggle(key, config, parent, bounds, scene)) {
            return parent;
        }
        SemanticsProperties properties = SemanticsProperties.INSTANCE;
        if (TAB_ROLE.equals(String.valueOf(valueOf(config, properties.getRole())))) {
            // a tab fills its part of a bar and has no outline of its own; it adds nothing that is drawn
            return scene.addContainer(key, parent, bounds, false);
        }
        if (config.contains(properties.getToggleableState()) || config.contains(SemanticsActions.INSTANCE.getOnClick())) {
            added++;
            return scene.addButton(key, parent, bounds);
        }
        if (config.contains(properties.getVerticalScrollAxisRange()) || config.contains(properties.getHorizontalScrollAxisRange())) {
            return scene.addScroll(key, parent, bounds);
        }
        if (leaf && config.contains(properties.getContentDescription())) {
            // a picture or an icon that says what it shows
            added++;
            scene.addImage(key, parent, bounds);
        }
        return parent;
    }

    /**
     * Adds a node that can be on or off, such as a checkbox, a switch or a radio button.
     *
     * @return false when the node is not such a control
     */
    private boolean addToggle(int key, @NonNull SemanticsConfiguration config, int parent, @NonNull RectF bounds, @NonNull ContentScene scene) {
        SemanticsProperties properties = SemanticsProperties.INSTANCE;
        ToggleableState toggle = valueOf(config, properties.getToggleableState());
        Boolean selected = valueOf(config, properties.getSelected());
        if (toggle == null && selected == null) {
            return false;
        }
        boolean on = toggle != null ? ToggleableState.On.equals(toggle) : selected;
        // a radio button is selected, a switch is wider than high, a checkbox is neither
        boolean round = toggle == null || bounds.width() > bounds.height() * SWITCH_SHAPE;
        added++;
        scene.addToggle(key, parent, bounds, on, round);
        return true;
    }

    /** A property's value, or null when the node does not have it */
    @Nullable static <T> T valueOf(@NonNull SemanticsConfiguration config, @NonNull SemanticsPropertyKey<T> key) {
        return config.contains(key) ? config.get(key) : null;
    }

    /** The parts of a text joined by spaces, as it is shown */
    @NonNull private static String joined(@NonNull List<AnnotatedString> texts) {
        StringBuilder text = new StringBuilder();
        for (AnnotatedString part : texts) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(part.getText());
        }
        return text.toString();
    }
}
