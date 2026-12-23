package ly.count.android.sdk.sessionreplay;

import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;

/** How texts are cut and masked before they are recorded */
final class SessionReplayTexts {
    /** Holds only static methods */
    private SessionReplayTexts() {
    }

    /** The text with every character but spaces masked */
    @NonNull static String maskedText(@NonNull String text) {
        return text.replaceAll("\\S", "*");
    }

    /** The text cut to the longest text a node keeps */
    @NonNull static String cutText(@NonNull CharSequence text) {
        return cutTo(text, SessionReplayRecorder.MAX_TEXT);
    }

    /** The text cut to at most the given length, never inside a character made of two code units, such as an emoji */
    @NonNull static String cutTo(@NonNull CharSequence text, int limit) {
        if (text.length() <= limit) {
            return text.toString();
        }
        int end = limit;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1)) && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.subSequence(0, end).toString();
    }

    /** A text of the given number of masking characters */
    @NonNull static String placeholders(int count) {
        char[] stars = new char[count];
        Arrays.fill(stars, '*');
        return new String(stars);
    }

    /** The text a view shows, which is its text after what the view does to it, as turning it to capital letters */
    @Nullable static CharSequence shownText(@NonNull TextView view) {
        CharSequence text = view.getText();
        if (text == null || view.getTransformationMethod() == null) {
            return text;
        }
        try {
            CharSequence shown = view.getTransformationMethod().getTransformation(text, view);
            return shown != null ? shown : text;
        } catch (RuntimeException e) {
            return text;
        }
    }

    /**
     * The text a view shows, as far as it shows it: a text on one line the view ends in dots is cut there, and a view a UI
     * library draws between the words has room in it.
     */
    @Nullable static CharSequence visibleText(@NonNull TextView view) {
        CharSequence shown = shownText(view);
        Layout layout = view.getLayout();
        if (shown == null || layout == null || layout.getLineCount() != 1) {
            return withRoomForViews(view, shown);
        }
        int cutAt = layout.getEllipsisCount(0) > 0 ? layout.getLineStart(0) + layout.getEllipsisStart(0) : shown.length();
        if (cutAt <= 0 || cutAt >= shown.length()) {
            return withRoomForViews(view, shown);
        }
        return cutTo(shown, cutAt) + "\u2026";
    }

    /** The text with spaces as wide as the views React Native draws between its words, which are read as views */
    @Nullable private static CharSequence withRoomForViews(@NonNull TextView view, @Nullable CharSequence shown) {
        if (!(shown instanceof Spanned)) {
            return shown;
        }
        Spanned text = (Spanned) shown;
        StringBuilder words = null;
        ReplacementSpan[] spans = text.getSpans(0, text.length(), ReplacementSpan.class);
        for (int index = spans.length - 1; index >= 0; index--) {
            if (!spans[index].getClass().getSimpleName().contains("InlineViewPlaceholder")) {
                continue;
            }
            int start = text.getSpanStart(spans[index]);
            int end = text.getSpanEnd(spans[index]);
            Paint paint = new Paint(view.getPaint());
            paint.setTextSize(SessionReplayTextLook.of(view, 0).size);
            float space = paint.measureText("\u00A0");
            int spaces = space > 0 ? Math.min(SessionReplayRecorder.MAX_TEXT, Math.round(spans[index].getSize(view.getPaint(), text, start, end, null) / space)) : 1;
            char[] room = new char[Math.max(1, spaces)];
            Arrays.fill(room, '\u00A0');
            words = words == null ? new StringBuilder(text) : words;
            words.replace(start, end, new String(room));
        }
        return words == null ? shown : words;
    }

    /** Whether a text view shows its text on one line */
    static boolean isSingleLine(@NonNull TextView view) {
        Layout layout = view.getLayout();
        return layout != null && layout.getLineCount() <= 1;
    }

    /** How much of the room of a text on one line goes before it, so that it stays where its alignment puts it */
    static float roomBefore(@NonNull TextView view, float room) {
        return roomBefore(SessionReplayStyles.alignment(view), room);
    }

    /** How much of the room of a text on one line goes before it, for the alignment the player reads */
    static float roomBefore(@NonNull String alignment, float room) {
        if ("center".equals(alignment)) {
            return room / 2;
        }
        return "right".equals(alignment) || "end".equals(alignment) ? room : 0;
    }

    /** Whether a text view shows an icon beside its text */
    static boolean hasCompoundDrawable(@NonNull TextView view) {
        for (Drawable drawable : view.getCompoundDrawables()) {
            if (drawable != null && drawable.getBounds().width() > 0 && drawable.getBounds().height() > 0) {
                return true;
            }
        }
        return false;
    }
}
