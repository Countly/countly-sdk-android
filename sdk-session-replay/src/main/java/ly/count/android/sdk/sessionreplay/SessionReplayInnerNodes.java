package ly.count.android.sdk.sessionreplay;

import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.Layout;
import android.view.View;
import android.view.WindowInsets;
import android.widget.CompoundButton;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import java.util.ArrayList;
import java.util.List;

/**
 * The nodes a view adds inside its own for what it draws itself: the text of a box, the box or switch of a toggle, and
 * the icons beside a text. Main thread only.
 */
final class SessionReplayInnerNodes {
    static final int SLOT_TEXT = 0;
    static final int SLOT_TOGGLE = 1;
    /** The first of four slots for the icons a text view draws next to its text, in the order left, top, right, bottom */
    static final int SLOT_ICON = 2;
    static final int SLOT_COUNT = SLOT_ICON + 4;
    private static final int ICON_COLOR = 0x808080 | (Math.round(255 * 0.35f) << 24);

    private final SessionReplayRecorder recorder;
    private final Object keyboardKey = new Object();

    /**
     * Inner nodes for the views a recorder reads.
     *
     * @param recorder the recorder, which gives the nodes their IDs and the screen its density
     */
    SessionReplayInnerNodes(@NonNull SessionReplayRecorder recorder) {
        this.recorder = recorder;
    }

    /**
     * Adds the text of a box, where the view draws it.
     *
     * @param source the view that draws the text
     * @param text the text as it is recorded
     * @param textColor the color of the text
     * @param maskedFlag the masked flag when the text is masked, 0 otherwise
     * @param parentId the node of the view
     * @param width the width of the view
     * @param scene the nodes read so far
     */
    void addTextInside(@NonNull TextView source, @NonNull String text, int textColor, int maskedFlag, int parentId, float width, @NonNull List<List<Object>> scene) {
        if (scene.size() >= SessionReplayRecorder.MAX_NODES) {
            return;
        }
        Layout layout = source.getLayout();
        float paddingLeft = source.getTotalPaddingLeft();
        float textWidth = Math.max(1, width - paddingLeft - source.getTotalPaddingRight());
        float textHeight = layout != null ? layout.getHeight() : source.getLineHeight();
        boolean singleLine = SessionReplayTexts.isSingleLine(source);
        if (singleLine) {
            float room = recorder.singleLineRoom(textWidth);
            paddingLeft -= SessionReplayTexts.roomBefore(source, room);
            textWidth += room;
        }
        float density = recorder.density;
        scene.add(node(recorder.extraNodeId(source, SLOT_TEXT), parentId, SessionReplayRecorder.KIND_TEXT, new float[] { paddingLeft, source.getTotalPaddingTop(), textWidth, textHeight },
            SessionReplayStyles.style(new SessionReplayPaint(), source, textColor, 1f, 0, density), text, (singleLine ? 0 : SessionReplayRecorder.FLAG_CLIP) | maskedFlag));
    }

    /**
     * Adds the icons a text view draws beside its text, as light boxes where the view draws them.
     *
     * @param source the view
     * @param parentId the node of the view
     * @param width the width of the view
     * @param height the height of the view
     * @param scene the nodes read so far
     */
    void addCompoundIcons(@NonNull TextView source, int parentId, float width, float height, @NonNull List<List<Object>> scene) {
        Drawable[] drawables = source.getCompoundDrawables();
        for (int index = 0; index < drawables.length; index++) {
            Drawable drawable = drawables[index];
            if (drawable == null || scene.size() >= SessionReplayRecorder.MAX_NODES || drawable.getBounds().isEmpty()) {
                continue;
            }
            float iconWidth = drawable.getBounds().width();
            float iconHeight = drawable.getBounds().height();
            float[] place = iconPlace(source, index, width, height, iconWidth, iconHeight);

            SessionReplayPaint paint = new SessionReplayPaint();
            paint.hasColor = true;
            paint.color = ICON_COLOR;
            paint.radius = Math.min(iconWidth, iconHeight) / 4;
            scene.add(node(recorder.extraNodeId(source, SLOT_ICON + index), parentId, SessionReplayRecorder.KIND_IMAGE, new float[] { place[0], place[1], iconWidth, iconHeight },
                SessionReplayStyles.style(paint, null, 0, 1f, 0, recorder.density), null, 0));
        }
    }

    /** Where a text view draws the icon on one of its sides: left, top, right or bottom */
    @NonNull private static float[] iconPlace(@NonNull TextView source, int side, float width, float height, float iconWidth, float iconHeight) {
        if (side == 0 || side == 2) {
            float verticalSpace = height - source.getCompoundPaddingTop() - source.getCompoundPaddingBottom();
            float x = side == 0 ? source.getPaddingLeft() : width - source.getPaddingRight() - iconWidth;
            return new float[] { x, source.getCompoundPaddingTop() + (verticalSpace - iconHeight) / 2 };
        }
        float horizontalSpace = width - source.getCompoundPaddingLeft() - source.getCompoundPaddingRight();
        float y = side == 1 ? source.getPaddingTop() : height - source.getPaddingBottom() - iconHeight;
        return new float[] { source.getCompoundPaddingLeft() + (horizontalSpace - iconWidth) / 2, y };
    }

    /**
     * Adds the box or the switch of a checkbox, a radio button or a switch that has a label next to it.
     *
     * @param button the toggle
     * @param parentId the node of the toggle
     * @param width the width of the toggle
     * @param height the height of the toggle
     * @param scene the nodes read so far
     */
    void addToggle(@NonNull CompoundButton button, int parentId, float width, float height, @NonNull List<List<Object>> scene) {
        if (scene.size() >= SessionReplayRecorder.MAX_NODES) {
            return;
        }
        float density = recorder.density;
        float size = Math.min(height, 24 * density);
        boolean isSwitch = SessionReplayViewKinds.classNameContains(button.getClass(), SessionReplayViewKinds.SWITCH_CLASS_NAMES);
        float toggleWidth = isSwitch ? size * 1.8f : size;
        boolean atEnd = isSwitch != (button.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
        float x = atEnd ? width - toggleWidth - button.getPaddingRight() : button.getPaddingLeft();

        SessionReplayPaint paint = new SessionReplayPaint();
        paint.radius = isSwitch ? size / 2 : 3 * density;
        int flags = SessionReplayRecorder.FLAG_FIELD | (button.isChecked() ? SessionReplayRecorder.FLAG_CHECKED : 0);
        scene.add(node(recorder.extraNodeId(button, SLOT_TOGGLE), parentId, SessionReplayRecorder.KIND_FIELD, new float[] { x, (height - size) / 2, toggleWidth, size },
            SessionReplayStyles.style(paint, null, 0, 1f, 0, density), null, flags));
    }

    /**
     * Adds a window the app keeps out of screenshots as one empty box, whatever is in it.
     *
     * @param root the root view of the window
     * @param screenX where the window is across the screen, in pixels
     * @param screenY where the window is down the screen, in pixels
     * @param scene the nodes read so far
     */
    void addBlockedWindow(@NonNull View root, int screenX, int screenY, @NonNull List<List<Object>> scene) {
        if (scene.size() >= SessionReplayRecorder.MAX_NODES || root.getWidth() <= 0 || root.getHeight() <= 0) {
            return;
        }
        scene.add(node(recorder.nodeIdForObject(root), 0, SessionReplayRecorder.KIND_BLOCKED, new float[] { screenX, screenY, root.getWidth(), root.getHeight() },
            SessionReplayRecorder.NO_PAINT_STYLE, null, 0));
    }

    /**
     * Adds the on screen keyboard, which belongs to another app, as a box where it covers the screen.
     *
     * @param root the root view of the top window
     * @param screenPx the size of the screen in pixels
     * @param scene the nodes read so far
     */
    void addKeyboard(@NonNull View root, @NonNull Point screenPx, @NonNull List<List<Object>> scene) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || scene.size() >= SessionReplayRecorder.MAX_NODES) {
            return;
        }
        int height = keyboardHeight(root.getRootWindowInsets());
        if (height <= 0) {
            return;
        }
        scene.add(node(recorder.nodeIdForObject(keyboardKey), 0, SessionReplayRecorder.KIND_BLOCKED, new float[] { 0, screenPx.y - height, screenPx.x, height },
            SessionReplayRecorder.NO_PAINT_STYLE, null, SessionReplayRecorder.FLAG_KEYBOARD));
    }

    /** How much of the screen the keyboard covers, in pixels, or 0 when it is not shown */
    @RequiresApi(Build.VERSION_CODES.M)
    private int keyboardHeight(@Nullable WindowInsets insets) {
        if (insets == null) {
            return 0;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.isVisible(WindowInsets.Type.ime()) ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
        }
        int height = insets.getSystemWindowInsetBottom() - insets.getStableInsetBottom();
        return height < 100 * recorder.density ? 0 : height;
    }

    /** A node with its place given in pixels as left, top, width and height inside its parent */
    @NonNull private List<Object> node(int id, int parentId, int kind, @NonNull float[] place, @NonNull List<String> style, @Nullable String text, int flags) {
        float density = recorder.density;
        List<Object> node = new ArrayList<>(10);
        node.add(id);
        node.add(parentId);
        node.add(kind);
        node.add(Math.round(place[0] / density));
        node.add(Math.round(place[1] / density));
        node.add(Math.round(place[2] / density));
        node.add(Math.round(place[3] / density));
        node.add(style);
        node.add(text);
        node.add(flags);
        return node;
    }
}
