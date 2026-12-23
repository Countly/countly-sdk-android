package ly.count.android.sdk.sessionreplay;

import androidx.annotation.Nullable;

/** What a drawable paints behind a view, as far as it can be read */
final class SessionReplayPaint {
    boolean hasColor;
    int color;
    float radius;
    boolean hasBorder;
    int borderColor;
    float borderWidth;
    /** The width and the color of the border on each side, from the top on clockwise, when the sides are not the same */
    @Nullable int[] sideWidths;
    @Nullable int[] sideColors;
    /** Whether the border is dotted, as a sign that something loads is drawn */
    boolean dotted;
    boolean dashed;
}
