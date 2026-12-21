package ly.count.android.sdk.sessionreplay;

import android.graphics.drawable.Drawable;
import android.text.Layout;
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
