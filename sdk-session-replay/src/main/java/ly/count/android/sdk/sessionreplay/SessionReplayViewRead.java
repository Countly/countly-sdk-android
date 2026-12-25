package ly.count.android.sdk.sessionreplay;

import android.content.res.ColorStateList;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.NumberPicker;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;

/** What one view shows, read before it becomes a node: its kind, its flags, its text and what it paints. Main thread only. */
final class SessionReplayViewRead {
    int kind = SessionReplayRecorder.KIND_SURFACE;
    int flags;
    @Nullable String text;
    @Nullable TextView textSource;
    @Nullable TextView iconSource;
    /** The field that was read, when it is no secret: what it holds is looked for in the other texts of the screen */
    @Nullable EditText typedSource;
    int textColor;
    boolean leaf;
    boolean splitText;
    boolean toggle;
    float width;
    float height;
    /** Where the view is drawn inside its parent: its place in the layout moved by its translation */
    float left;
    float top;
    /** How far inside the view what it shows starts, when it shows less than its whole area, as an icon in a taller view does */
    float insetLeft;
    float insetTop;
    @NonNull SessionReplayPaint paint = new SessionReplayPaint();
    @Nullable ContentReader reader;

    /**
     * Reads what a view shows.
     *
     * @param view the view
     * @param viewMarks the marks the app gave the view
     * @param hides what is hidden of its text, one of the values of {@link SessionReplayHiddenScreens}
     * @param paint what its background paints
     * @param density the pixels of a dp
     * @return what it shows
     */
    @NonNull static SessionReplayViewRead of(@NonNull View view, int viewMarks, int hides, @NonNull SessionReplayPaint paint, float density) {
        SessionReplayViewRead read = new SessionReplayViewRead();
        read.width = view.getWidth();
        read.height = view.getHeight();
        read.paint = paint;
        boolean blocked = (viewMarks & SessionReplayMarks.MARK_BLOCKED) != 0;
        read.reader = blocked ? null : ContentReaders.readerFor(view.getClass());
        if (blocked) {
            read.kind = SessionReplayRecorder.KIND_BLOCKED;
            read.leaf = true;
        } else if (read.reader != null) {
            // drawn by another UI toolkit, whose reader adds what the view shows below the view's node
            read.leaf = true;
            read.flags |= SessionReplayRecorder.FLAG_CLIP;
        } else {
            read.readByType(view, hides, density);
        }
        if (view.getClipToOutline()) {
            read.flags |= SessionReplayRecorder.FLAG_CLIP;
        }
        return read;
    }

    /** The flag of a text of which this much is hidden, or 0 */
    static int flagOf(int hides) {
        return hides >= SessionReplayHiddenScreens.TEXT ? SessionReplayRecorder.FLAG_MASKED : hides == SessionReplayHiddenScreens.PART ? SessionReplayRecorder.FLAG_PART : 0;
    }

    /** Reads a view by what it is: a view of its own kind, a field, a picker, a text, an image or a scroll container */
    private void readByType(@NonNull View view, int hides, float density) {
        int special = SessionReplayViewKinds.specialKindForView(view);
        if (special != SessionReplayRecorder.KIND_SURFACE) {
            kind = special;
            leaf = true;
        } else if (view instanceof EditText) {
            readField((EditText) view, hides);
        } else if (view instanceof Spinner || view instanceof DatePicker || view instanceof TimePicker || view instanceof NumberPicker) {
            // the chosen value can be personal, so the picker is a field without its content
            kind = SessionReplayRecorder.KIND_FIELD;
            flags |= SessionReplayRecorder.FLAG_FIELD;
            leaf = true;
        } else if (view instanceof TextView) {
            readLabel((TextView) view, hides);
        } else if (view instanceof ProgressBar && ((ProgressBar) view).isIndeterminate()) {
            readSpinner((ProgressBar) view, density);
        } else if (view instanceof ImageView && ((ImageView) view).getDrawable() != null) {
            readImage((ImageView) view, density);
        } else if (SessionReplayViewKinds.isScrollContainer(view)) {
            kind = SessionReplayRecorder.KIND_SCROLL;
            flags |= SessionReplayRecorder.FLAG_CLIP;
        }
    }

    /** Reads a text field, of which only the length of what was typed is recorded, or its hint */
    private void readField(@NonNull EditText field, int hides) {
        iconSource = field;
        kind = SessionReplayRecorder.KIND_FIELD;
        flags |= SessionReplayRecorder.FLAG_FIELD | SessionReplayRecorder.FLAG_CLIP;
        leaf = true;
        textSource = field;
        textColor = field.getCurrentTextColor();
        int length = field.length();
        CharSequence hint = field.getHint();
        if (length > 0) {
            // what was typed is never recorded, only how long it is, and not even that for a secret
            boolean isSecret = SessionReplayMarks.isSecretField(field);
            text = SessionReplayTexts.placeholders(isSecret ? SessionReplayRecorder.SECRET_MASK_LENGTH : Math.min(length, SessionReplayRecorder.MAX_TEXT));
            typedSource = isSecret ? null : field;
            flags |= SessionReplayRecorder.FLAG_MASKED;
        } else if (hint != null && hint.length() > 0) {
            text = hides >= SessionReplayHiddenScreens.TEXT ? SessionReplayTexts.maskedText(SessionReplayTexts.cutText(hint)) : SessionReplayTexts.cutText(hint);
            textColor = field.getCurrentHintTextColor();
            flags |= flagOf(hides);
        }
    }

    /** Reads a text view: its text, and whether it is a chip, a toggle, a button or a text in a box */
    private void readLabel(@NonNull TextView label, int hides) {
        iconSource = label;
        leaf = true;
        CharSequence shown = SessionReplayTexts.visibleText(label);
        boolean hasText = shown != null && shown.length() > 0;
        if (hasText) {
            textSource = label;
            textColor = label.getCurrentTextColor();
            text = SessionReplayTexts.cutText(shown);
            flags |= flagOf(hides);
            if (hides >= SessionReplayHiddenScreens.TEXT) {
                text = SessionReplayTexts.maskedText(text);
            }
        }

        if (label instanceof CompoundButton) {
            readCompoundButton((CompoundButton) label, hasText);
        } else if (label instanceof Button) {
            kind = SessionReplayRecorder.KIND_BUTTON;
        } else if (hasText) {
            readTextBox(label);
        }
    }

    /** Reads a checkable button: a chip is drawn as a pill with its label, any other is a toggle with its text beside it */
    private void readCompoundButton(@NonNull CompoundButton button, boolean hasText) {
        if (SessionReplayViewKinds.classNameContains(button.getClass(), SessionReplayViewKinds.CHIP_CLASS_NAMES)) {
            kind = SessionReplayRecorder.KIND_BUTTON;
            if (button.isChecked()) {
                flags |= SessionReplayRecorder.FLAG_CHECKED;
            }
            return;
        }
        toggle = true;
        splitText = hasText;
        if (!hasText) {
            kind = SessionReplayRecorder.KIND_FIELD;
            flags |= SessionReplayRecorder.FLAG_FIELD;
            if (button.isChecked()) {
                flags |= SessionReplayRecorder.FLAG_CHECKED;
            }
            paint.radius = Math.max(paint.radius, height / 2);
        }
    }

    /** Reads a text: a text with a background is a box with the text inside it, placed where the text is drawn */
    private void readTextBox(@NonNull TextView label) {
        boolean isBox = paint.hasColor || paint.hasBorder || label.getTotalPaddingLeft() > 0 || label.getTotalPaddingTop() > 0 || label.getTotalPaddingRight() > 0
            || label.getTotalPaddingBottom() > 0;
        if (isBox && label.getLayout() != null) {
            splitText = true;
            return;
        }
        kind = SessionReplayRecorder.KIND_TEXT;
        if (!SessionReplayTexts.isSingleLine(label)) {
            flags |= SessionReplayRecorder.FLAG_CLIP;
        }
    }

    /** Reads the sign that something loads as a dotted ring, when it is about as wide as it is high */
    private void readSpinner(@NonNull ProgressBar spinner, float density) {
        leaf = true;
        float side = Math.min(width - spinner.getPaddingLeft() - spinner.getPaddingRight(), height - spinner.getPaddingTop() - spinner.getPaddingBottom());
        if (side <= 0 || Math.max(width, height) > 2 * Math.min(width, height)) {
            return;
        }
        insetLeft = (width - side) / 2;
        insetTop = (height - side) / 2;
        width = side;
        height = side;
        ColorStateList tint = spinner.getIndeterminateTintList();
        paint = new SessionReplayPaint();
        paint.hasBorder = true;
        paint.dotted = true;
        paint.borderColor = tint != null ? tint.getColorForState(spinner.getDrawableState(), tint.getDefaultColor()) : 0xFF808080;
        paint.borderWidth = Math.max(2 * density, Math.round(side / 8));
        paint.radius = side / 2;
    }

    /** Reads an image: an icon is a light box in its tint color, any other picture is a box */
    private void readImage(@NonNull ImageView image, float density) {
        kind = SessionReplayRecorder.KIND_IMAGE;
        leaf = true;
        if (SessionReplayViewKinds.isIcon(image, width, height, density)) {
            if (!hasPaint()) {
                placeOnDrawing(image);
            }
            ColorStateList tint = image.getImageTintList();
            int tintColor = tint != null ? tint.getColorForState(image.getDrawableState(), tint.getDefaultColor()) : 0xFF808080;
            paint.hasColor = true;
            paint.color = (tintColor & 0x00FFFFFF) | (Math.round((tintColor >>> 24) * 0.35f) << 24);
            paint.radius = Math.min(width, height) / 4;
        }
    }

    /**
     * Makes the box of an icon the area the icon is drawn in. A view can be larger than its icon, which it then draws in
     * its middle or at a side, and a box of the whole view would show an icon of another shape.
     */
    private void placeOnDrawing(@NonNull ImageView image) {
        Rect drawableBounds = image.getDrawable().getBounds();
        if (drawableBounds.isEmpty()) {
            return;
        }
        RectF drawn = new RectF(drawableBounds);
        Matrix matrix = image.getImageMatrix();
        if (matrix != null) {
            matrix.mapRect(drawn);
        }
        drawn.offset(image.getPaddingLeft(), image.getPaddingTop());
        if (!drawn.intersect(0, 0, width, height) || drawn.width() < 1 || drawn.height() < 1) {
            return;
        }
        insetLeft = drawn.left;
        insetTop = drawn.top;
        width = drawn.width();
        height = drawn.height();
    }

    /** Whether the view clips what is inside it */
    boolean clips() {
        return (flags & SessionReplayRecorder.FLAG_CLIP) != 0;
    }

    /** Whether the view paints a background or a border */
    boolean hasPaint() {
        return paint.hasColor || paint.hasBorder;
    }

    /** Whether the view draws icons beside its text */
    boolean hasIcons() {
        return iconSource != null && kind != SessionReplayRecorder.KIND_BLOCKED && SessionReplayTexts.hasCompoundDrawable(iconSource);
    }

    /**
     * Whether the view becomes a node, rather than only passing its place to the views inside it.
     *
     * @param parentId the node of the view above it, 0 for a root
     * @param alpha the opacity of the view
     * @return true when it shows something of its own
     */
    boolean isEmitted(int parentId, float alpha) {
        if (kind != SessionReplayRecorder.KIND_SURFACE || parentId == 0 || alpha < 0.999f) {
            return true;
        }
        return hasPaint() || clips() || splitText || hasIcons();
    }
}
