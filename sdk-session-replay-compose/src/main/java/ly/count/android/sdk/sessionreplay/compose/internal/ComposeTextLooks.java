package ly.count.android.sdk.sessionreplay.compose.internal;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.compose.ui.semantics.AccessibilityAction;
import androidx.compose.ui.semantics.SemanticsActions;
import androidx.compose.ui.semantics.SemanticsConfiguration;
import androidx.compose.ui.text.TextLayoutResult;
import androidx.compose.ui.text.TextStyle;
import androidx.compose.ui.text.font.FontFamily;
import androidx.compose.ui.text.font.FontWeight;
import java.util.ArrayList;
import java.util.List;
import kotlin.jvm.functions.Function1;
import ly.count.android.sdk.sessionreplay.internal.TextLook;

/** How the texts of a Compose screen look, from the text layouts Compose gives accessibility services */
final class ComposeTextLooks {
    /** The share of a line's height that is taken as the font size when the text can not be measured */
    private static final float SIZE_OF_LINE = 0.75f;
    /** The font size a text is measured at to find the size it is drawn at */
    private static final float MEASURE_SIZE_PX = 100f;
    /** How far apart in pixels the room before and after a line may be for the line to count as centered */
    private static final float ALIGNMENT_TOLERANCE_PX = 2f;
    private static final int BOLD = 600;
    private static final int REGULAR = 400;
    private static final String MONOSPACE = "monospace";
    private static final String SERIF = "serif";
    private static final String FONT_SIZE = "fontSize=";
    private static final int MAX_SIZE_DIGITS = 12;
    private static final float MAX_SIZE_SP = 500f;

    private final Paint measure = new Paint();

    /**
     * How a node's text looks.
     *
     * @param config the node's semantics
     * @param measured the text to find the font size from when the style states none, or null to take it from the line
     *     height, as for typed or masked text
     * @param metrics the display the text is shown on, to turn a size in sp into pixels as the system does
     * @return the look, or null when the node has no text layout
     */
    @Nullable TextLook lookOf(@NonNull SemanticsConfiguration config, @Nullable String measured, @NonNull DisplayMetrics metrics) {
        TextLayoutResult layout = layoutOf(config);
        if (layout == null) {
            return null;
        }
        TextStyle style = layout.getLayoutInput().getStyle();
        FontWeight fontWeight = style.getFontWeight();
        int weight = fontWeight != null ? fontWeight.getWeight() : REGULAR;
        String family = familyOf(style.getFontFamily());
        float lineHeight = layout.getLineBottom(0) - layout.getLineTop(0);
        float statedSp = statedSizeSp(String.valueOf(style));
        float size = statedSp > 0 ? TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, statedSp, metrics) : sizeOf(layout, lineHeight, weight, family, measured);
        return new TextLook(size, lineHeight, weight, family, alignmentOf(layout), layout.getLineCount() == 1);
    }

    /** The node's text layout with at least one line, or null */
    @Nullable private static TextLayoutResult layoutOf(@NonNull SemanticsConfiguration config) {
        AccessibilityAction<Function1<List<TextLayoutResult>, Boolean>> action = ComposeContentReader.valueOf(config, SemanticsActions.INSTANCE.getGetTextLayoutResult());
        Function1<List<TextLayoutResult>, Boolean> getLayout = action != null ? action.getAction() : null;
        if (getLayout == null) {
            return null;
        }
        List<TextLayoutResult> layouts = new ArrayList<>(1);
        if (!Boolean.TRUE.equals(getLayout.invoke(layouts)) || layouts.isEmpty() || layouts.get(0).getLineCount() == 0) {
            return null;
        }
        return layouts.get(0);
    }

    /**
     * The font size a style states in sp, or 0 when it states none in sp. Java can not call the getter of the size, whose
     * name holds a character Java does not allow, so the size is read from what the style says of itself.
     *
     * @param style what the style says of itself
     * @return the size in sp, or 0
     */
    static float statedSizeSp(@NonNull String style) {
        int start = style.indexOf(FONT_SIZE);
        int end = start < 0 ? -1 : style.indexOf(".sp", start);
        // a style without a size in sp has another field in sp further on, which is never read as the size
        if (end < 0 || end - start > FONT_SIZE.length() + MAX_SIZE_DIGITS) {
            return 0;
        }
        try {
            float size = Float.parseFloat(style.substring(start + FONT_SIZE.length(), end));
            return size > 0 && size < MAX_SIZE_SP ? size : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A generic family, never the name of a font the app ships */
    @NonNull private static String familyOf(@Nullable FontFamily family) {
        if (FontFamily.Companion.getMonospace().equals(family)) {
            return MONOSPACE;
        }
        if (FontFamily.Companion.getSerif().equals(family)) {
            return SERIF;
        }
        return "system-ui";
    }

    /** Where the first line sits in the room the text has */
    @NonNull private static String alignmentOf(@NonNull TextLayoutResult layout) {
        float before = layout.getLineLeft(0);
        float after = layout.getMultiParagraph().getWidth() - layout.getLineRight(0);
        if (before > ALIGNMENT_TOLERANCE_PX && Math.abs(before - after) <= ALIGNMENT_TOLERANCE_PX) {
            return "center";
        }
        return before > after + ALIGNMENT_TOLERANCE_PX ? "right" : "left";
    }

    /**
     * The font size of a text whose style states none in sp. A text shown whole on one line is measured in the same family
     * and weight and scaled to the width it is drawn at; any other text takes a share of its line height.
     */
    private float sizeOf(@NonNull TextLayoutResult layout, float lineHeight, int weight, @NonNull String family, @Nullable String measured) {
        float fromLine = lineHeight * SIZE_OF_LINE;
        if (measured == null || isBlank(measured) || layout.getLineCount() != 1 || layout.isLineEllipsized(0)) {
            return fromLine;
        }
        measure.setTextSize(MEASURE_SIZE_PX);
        measure.setTypeface(typefaceOf(family, weight));
        float measuredWidth = measure.measureText(measured);
        float drawnWidth = layout.getLineRight(0) - layout.getLineLeft(0);
        if (measuredWidth <= 0 || drawnWidth <= 0) {
            return fromLine;
        }
        // a text drawn in a font of the app's own measures off, so the size stays within what its line can hold
        return Math.max(lineHeight / 2, Math.min(lineHeight, MEASURE_SIZE_PX * drawnWidth / measuredWidth));
    }

    /** The system typeface nearest to a font family and weight */
    @NonNull private static Typeface typefaceOf(@NonNull String family, int weight) {
        Typeface base = Typeface.DEFAULT;
        if (MONOSPACE.equals(family)) {
            base = Typeface.MONOSPACE;
        } else if (SERIF.equals(family)) {
            base = Typeface.SERIF;
        }
        return Typeface.create(base, weight >= BOLD ? Typeface.BOLD : Typeface.NORMAL);
    }

    /** Whether a text holds nothing but white space */
    private static boolean isBlank(@NonNull String text) {
        for (int index = 0; index < text.length(); index++) {
            if (!Character.isWhitespace(text.charAt(index))) {
                return false;
            }
        }
        return true;
    }
}
