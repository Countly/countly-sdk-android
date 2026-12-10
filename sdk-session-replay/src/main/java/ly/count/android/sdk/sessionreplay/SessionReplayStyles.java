package ly.count.android.sdk.sessionreplay;

import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** How what a view looks like is written for the player: colors, lengths, fonts and alignment */
final class SessionReplayStyles {
    /** Holds only static methods */
    private SessionReplayStyles() {
    }

    /** A color as the player reads it, or an empty string for no color */
    @NonNull static String color(int color, float alphaScale) {
        float alpha = (color >>> 24) / 255f * alphaScale;
        if (alpha <= 0.001f) {
            return "";
        }
        int red = (color >> 16) & 0xFF;
        int green = (color >> 8) & 0xFF;
        int blue = color & 0xFF;
        if (alpha >= 0.999f) {
            return "rgb(" + red + ", " + green + ", " + blue + ")";
        }
        return String.format(Locale.US, "rgba(%d, %d, %d, %.2f)", red, green, blue, alpha);
    }

    /**
     * A length as the player reads it.
     *
     * @param valuePx the length in pixels
     * @param density the pixels of a dp
     * @return the length in dp, with "px" after it
     */
    @NonNull static String pixels(float valuePx, float density) {
        float value = Math.round(valuePx / density * 100) / 100f;
        if (value == Math.round(value)) {
            return Math.round(value) + "px";
        }
        return String.format(Locale.US, "%spx", value);
    }

    /** [background, color, border, radius, fontSize, fontWeight, fontFamily, textAlign, opacity, shadow, lineHeight] */
    @NonNull static List<String> style(@NonNull SessionReplayPaint paint, @Nullable TextView textSource, int textColor, float alpha, float elevation, float density) {
        String border = "";
        if (paint.hasBorder) {
            String borderColor = color(paint.borderColor, 1f);
            if (!borderColor.isEmpty()) {
                border = pixels(paint.borderWidth, density) + " solid " + borderColor;
            }
        }

        String shadow = "";
        if (elevation > 0) {
            shadow = "0px " + pixels(elevation / 2, density) + " " + pixels(elevation, density) + " rgba(0, 0, 0, 0.2)";
        }

        List<String> style = new ArrayList<>(11);
        style.add(paint.hasColor ? color(paint.color, 1f) : "");
        style.add(textSource != null ? color(textColor, 1f) : "");
        style.add(border);
        style.add(paint.radius > 0 ? pixels(paint.radius, density) : "");
        style.add(textSource != null ? pixels(textSource.getTextSize(), density) : "");
        style.add(textSource != null ? fontWeight(textSource.getTypeface()) : "");
        style.add(textSource != null ? fontFamily(textSource.getTypeface()) : "");
        style.add(textSource != null ? alignment(textSource) : "");
        style.add(alpha >= 0.999f ? "1" : String.format(Locale.US, "%.2f", alpha));
        style.add(shadow);
        style.add(textSource != null ? pixels(textSource.getLineHeight(), density) : "");
        return style;
    }

    /** The CSS font weight of a typeface */
    @NonNull private static String fontWeight(@Nullable Typeface typeface) {
        if (typeface == null) {
            return "400";
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            int weight = Math.max(100, Math.min(900, Math.round(typeface.getWeight() / 100f) * 100));
            return String.valueOf(weight);
        }
        return typeface.isBold() ? "700" : "400";
    }

    /** A generic family, never the name of a font the app ships */
    @NonNull private static String fontFamily(@Nullable Typeface typeface) {
        if (Typeface.MONOSPACE.equals(typeface)) {
            return "monospace";
        }
        if (Typeface.SERIF.equals(typeface)) {
            return "serif";
        }
        return "system-ui";
    }

    // The gravity is made absolute inside, so left and right are intended
    /** The CSS text alignment of a text view */
    @SuppressLint("RtlHardcoded") @NonNull static String alignment(@NonNull TextView view) {
        switch (view.getTextAlignment()) {
            case View.TEXT_ALIGNMENT_CENTER:
                return "center";
            case View.TEXT_ALIGNMENT_TEXT_END:
            case View.TEXT_ALIGNMENT_VIEW_END:
                return "end";
            case View.TEXT_ALIGNMENT_TEXT_START:
            case View.TEXT_ALIGNMENT_VIEW_START:
                return "start";
            default:
                break;
        }

        int gravity = Gravity.getAbsoluteGravity(view.getGravity(), view.getLayoutDirection()) & Gravity.HORIZONTAL_GRAVITY_MASK;
        if (gravity == Gravity.CENTER_HORIZONTAL) {
            return "center";
        }
        if (gravity == Gravity.RIGHT) {
            return "right";
        }
        if (gravity == Gravity.LEFT) {
            return "left";
        }
        return "start";
    }
}
