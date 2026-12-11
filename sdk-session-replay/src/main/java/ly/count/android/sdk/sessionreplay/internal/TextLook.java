package ly.count.android.sdk.sessionreplay.internal;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;

/** How a text a {@link ContentReader} adds looks. Public only for Countly's own libraries. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class TextLook {
    private final float sizePx;
    private final float lineHeightPx;
    private final int weight;
    @NonNull private final String family;
    @NonNull private final String alignment;
    private final boolean singleLine;

    /**
     * The look of a text.
     *
     * @param sizePx the font size in pixels
     * @param lineHeightPx the height of a line in pixels
     * @param weight the font weight, 100 to 900
     * @param family "system-ui", "serif" or "monospace", never the name of a font the app ships
     * @param alignment "left", "center" or "right"
     * @param singleLine whether the text is shown on one line
     */
    public TextLook(float sizePx, float lineHeightPx, int weight, @NonNull String family, @NonNull String alignment, boolean singleLine) {
        this.sizePx = sizePx;
        this.lineHeightPx = lineHeightPx;
        this.weight = weight;
        this.family = family;
        this.alignment = alignment;
        this.singleLine = singleLine;
    }

    /**
     * The font size.
     *
     * @return the font size in pixels
     */
    public float getSizePx() {
        return sizePx;
    }

    /**
     * The height of a line.
     *
     * @return the height of a line in pixels
     */
    public float getLineHeightPx() {
        return lineHeightPx;
    }

    /**
     * The font weight.
     *
     * @return 100 to 900
     */
    public int getWeight() {
        return weight;
    }

    /**
     * The generic font family.
     *
     * @return "system-ui", "serif" or "monospace"
     */
    @NonNull public String getFamily() {
        return family;
    }

    /**
     * Where the lines sit.
     *
     * @return "left", "center" or "right"
     */
    @NonNull public String getAlignment() {
        return alignment;
    }

    /**
     * Whether the text is shown on one line.
     *
     * @return true for one line
     */
    public boolean isSingleLine() {
        return singleLine;
    }
}
