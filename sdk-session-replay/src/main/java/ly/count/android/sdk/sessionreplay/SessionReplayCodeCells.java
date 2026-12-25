package ly.count.android.sdk.sessionreplay;

import android.graphics.Color;
import android.view.View;
import android.view.ViewParent;
import android.widget.EditText;
import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Hides the cells an app shows a typed code in, a character in each, while it is typed in a field nobody sees or in one
 * for a one-time code. Main thread only.
 */
final class SessionReplayCodeCells {
    private static final int LONGEST_CODE = 12;
    /** A code this long is hidden also as one text */
    private static final int LEAST_CODE = 4;
    /** A field this small, in pixels, is one nobody sees */
    private static final int UNSEEN_SIZE = 2;
    private static final float UNSEEN_ALPHA = 0.05f;

    /** The fields a code was typed in: it is still in the cells once the field has lost the focus */
    private final Set<EditText> fields = Collections.newSetFromMap(new WeakHashMap<>());
    private final List<String> codes = new ArrayList<>();

    /** Looks for the codes typed in the windows shown */
    void read(@NonNull List<View> roots) {
        for (View root : roots) {
            View focused = root.findFocus();
            if (focused instanceof EditText) {
                fields.add((EditText) focused);
            }
        }
        codes.clear();
        for (EditText field : fields) {
            int length = field.length();
            if (length > 0 && length <= LONGEST_CODE && field.isAttachedToWindow() && (isUnseen(field) || SessionReplayMarks.isCodeField(field))) {
                codes.add(field.getText().toString());
            }
        }
    }

    private static boolean isUnseen(@NonNull EditText field) {
        if (Math.min(field.getWidth(), field.getHeight()) <= UNSEEN_SIZE || Color.alpha(field.getCurrentTextColor()) <= UNSEEN_ALPHA * 255) {
            return true;
        }
        View current = field;
        while (current != null) {
            if (current.getAlpha() < UNSEEN_ALPHA || current.getVisibility() != View.VISIBLE) {
                return true;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** Masks every text of a single character, not only the code's own, as which of them is hidden would tell, and the code itself */
    void hideIn(@NonNull List<List<Object>> scene) {
        for (int place = 0; place < scene.size() && !codes.isEmpty(); place++) {
            List<Object> node = scene.get(place);
            Object text = node.get(SessionReplayRecorder.NODE_TEXT);
            int flags = (Integer) node.get(SessionReplayRecorder.NODE_FLAGS);
            if (!(text instanceof String) || (flags & SessionReplayRecorder.FLAG_MASKED) != 0 || !isCell((String) text)) {
                continue;
            }
            List<Object> masked = new ArrayList<>(node);
            masked.set(SessionReplayRecorder.NODE_TEXT, SessionReplayTexts.maskedText((String) text));
            masked.set(SessionReplayRecorder.NODE_FLAGS, flags & ~SessionReplayRecorder.FLAG_PART | SessionReplayRecorder.FLAG_MASKED);
            scene.set(place, masked);
        }
    }

    private boolean isCell(@NonNull String text) {
        String plain = text.trim();
        boolean isCharacter = plain.length() == 1 && Character.isLetterOrDigit(plain.charAt(0));
        return isCharacter || plain.length() >= LEAST_CODE && codes.contains(plain.replaceAll("[\\s\\-]", ""));
    }
}
