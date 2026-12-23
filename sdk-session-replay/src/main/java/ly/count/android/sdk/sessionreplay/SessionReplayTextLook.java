package ly.count.android.sdk.sessionreplay;

import android.graphics.Typeface;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.LineHeightSpan;
import android.text.style.ReplacementSpan;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * How most of the text of a text view looks: the view's own look, changed by the spans set on at least half of its text.
 * UI libraries such as React Native set the look of a text as spans and leave the view at its defaults. Main thread only.
 */
final class SessionReplayTextLook {
    int color;
    float size;
    @Nullable Typeface typeface;
    float lineHeight;

    /**
     * Reads how a text looks.
     *
     * @param view the view that draws the text
     * @param viewColor the color the view gives the text
     * @return how the text looks
     */
    @NonNull static SessionReplayTextLook of(@NonNull TextView view, int viewColor) {
        SessionReplayTextLook look = new SessionReplayTextLook();
        look.color = viewColor;
        look.size = view.getTextSize();
        look.typeface = view.getTypeface();
        look.lineHeight = view.getLineHeight();
        CharSequence text = view.getText();
        if (text instanceof Spanned && text.length() > 0) {
            look.applySpans(view, (Spanned) text);
        }
        return look;
    }

    /** Lets the spans on most of the text change a paint as they do when the text is drawn, and takes over what it became */
    private void applySpans(@NonNull TextView view, @NonNull Spanned text) {
        TextPaint paint = new TextPaint(view.getPaint());
        paint.setColor(color);
        boolean changed = false;
        for (CharacterStyle span : text.getSpans(0, text.length(), CharacterStyle.class)) {
            if (span instanceof ReplacementSpan || !isOnMost(text, span)) {
                continue;
            }
            try {
                span.updateDrawState(paint);
                changed = true;
            } catch (RuntimeException ignored) {
                // a span of the app that can not be asked outside a draw
            }
        }
        boolean resized = paint.getTextSize() != size;
        if (changed) {
            color = paint.getColor();
            size = paint.getTextSize();
            typeface = paint.getTypeface();
        }
        Layout layout = view.getLayout();
        if (layout != null && layout.getLineCount() > 0 && (resized || text.getSpans(0, text.length(), LineHeightSpan.class).length > 0)) {
            lineHeight = layout.getLineCount() > 1 ? layout.getLineBaseline(1) - layout.getLineBaseline(0) : layout.getLineBottom(0) - layout.getLineTop(0);
        }
    }

    /** Whether a span is set on at least half of a text */
    private static boolean isOnMost(@NonNull Spanned text, @NonNull Object span) {
        return (text.getSpanEnd(span) - text.getSpanStart(span)) * 2 >= text.length();
    }
}
