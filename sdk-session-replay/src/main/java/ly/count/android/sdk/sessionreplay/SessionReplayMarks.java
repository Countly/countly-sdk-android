package ly.count.android.sdk.sessionreplay;

import android.os.Build;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** The views the app marked as masked, blocked or shown, and the views whose content a recording never shows */
final class SessionReplayMarks {
    static final int MARK_MASKED = 1;
    static final int MARK_BLOCKED = 2;
    static final int MARK_SHOWN = 4;
    private static final int MARKS_THAT_HIDE = MARK_MASKED | MARK_BLOCKED;
    private static final Map<View, Integer> marks = new WeakHashMap<>();

    /** Holds only static methods */
    private SessionReplayMarks() {
    }

    /** Marks a view to have its text masked, or takes the mark away */
    static void setMasked(@NonNull View view, boolean masked) {
        setMark(view, MARK_MASKED, masked);
    }

    /** Marks a view to be recorded as a blocked box, or takes the mark away */
    static void setBlocked(@NonNull View view, boolean blocked) {
        setMark(view, MARK_BLOCKED, blocked);
    }

    /** Marks a view to have its text shown where every text is masked, or takes the mark away */
    static void setShown(@NonNull View view, boolean shown) {
        setMark(view, MARK_SHOWN, shown);
    }

    /** Sets or clears a mark of a view */
    private static void setMark(@NonNull View view, int mark, boolean set) {
        synchronized (marks) {
            Integer current = marks.get(view);
            int updated = set ? (current == null ? 0 : current) | mark : (current == null ? 0 : current) & ~mark;
            if (updated == 0) {
                marks.remove(view);
            } else {
                marks.put(view, updated);
            }
        }
    }

    /** The marks a view was given */
    static int marksOf(@NonNull View view) {
        synchronized (marks) {
            if (marks.isEmpty()) {
                return 0;
            }
            Integer current = marks.get(view);
            return current == null ? 0 : current;
        }
    }

    /** Whether the app masked or blocked a view */
    static boolean isHidden(@NonNull View view) {
        return (marksOf(view) & MARKS_THAT_HIDE) != 0;
    }

    /** What a field is for, by its input type and what it tells autofill: "email", "phone", "card", or an empty string */
    @NonNull static String typedHintOf(@NonNull TextView field) {
        String[] hints = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? field.getAutofillHints() : null;
        String hint = hints != null && hints.length > 0 && hints[0] != null ? hints[0].toLowerCase(Locale.ROOT) : "";
        int inputType = field.getInputType();
        int inputClass = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        boolean isEmail = inputClass == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS);
        if (isEmail || hint.contains("email")) {
            return "email";
        }
        return hint.contains("creditcardnumber") ? "card" : inputClass == InputType.TYPE_CLASS_PHONE || hint.contains("phone") ? "phone" : "";
    }

    /** Whether a field tells autofill that it takes a one-time code */
    static boolean isCodeField(@NonNull View field) {
        String[] hints = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? field.getAutofillHints() : null;
        for (String hint : hints != null ? hints : new String[0]) {
            if (hint != null && hint.toLowerCase(Locale.ROOT).contains("otpcode")) {
                return true;
            }
        }
        return false;
    }

    /** Whether a view tells autofill that it takes a one-time code or a password. A code of several fields numbers them. */
    private static boolean autofillsASecret(@NonNull View view) {
        String[] hints = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? view.getAutofillHints() : null;
        if (hints == null) {
            return false;
        }
        for (String hint : hints) {
            String name = hint == null ? "" : hint.toLowerCase(Locale.ROOT);
            if (name.contains("otpcode") || name.contains("password")) {
                return true;
            }
        }
        return false;
    }

    /** Whether a text field holds a secret: a password, a PIN or a one-time code, also while its text is shown */
    static boolean isSecretField(@NonNull TextView field) {
        if (field.getTransformationMethod() instanceof PasswordTransformationMethod || autofillsASecret(field)) {
            return true;
        }
        int inputType = field.getInputType();
        int inputClass = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        return inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }
}
