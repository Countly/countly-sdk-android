package ly.count.android.sdk;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.compose.ui.geometry.Rect;
import androidx.compose.ui.node.RootForTest;
import androidx.compose.ui.semantics.AccessibilityAction;
import androidx.compose.ui.semantics.SemanticsNode;
import androidx.compose.ui.semantics.SemanticsPropertyKey;
import androidx.compose.ui.text.AnnotatedString;
import androidx.compose.ui.text.TextLayoutResult;
import androidx.compose.ui.text.font.FontWeight;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kotlin.jvm.functions.Function1;

/**
 * Reads what a Compose screen shows from its semantics tree, the one accessibility services and UI tests read. Only
 * this class touches Compose, which the SDK does not depend on: it is made in {@link SessionReplayRecorder} and is
 * never loaded in an app without Compose.
 */
final class SessionReplayComposeReader implements SessionReplayRecorder.ComposeSource {
    SessionReplayComposeReader() {
        // fails here, where the recorder expects it, in an app without Compose
        RootForTest.class.getName();
    }

    @Override public boolean isRoot(@NonNull View view) {
        return view instanceof RootForTest;
    }

    @Override public void read(@NonNull View root, @NonNull List<SessionReplayRecorder.ComposeElement> elements, int limit) {
        add(((RootForTest) root).getSemanticsOwner().getUnmergedRootSemanticsNode(), elements, limit);
    }

    private void add(@NonNull SemanticsNode node, @NonNull List<SessionReplayRecorder.ComposeElement> elements, int limit) {
        if (elements.size() >= limit) {
            return;
        }
        Rect bounds = node.getBoundsInWindow();
        if (bounds.getRight() > bounds.getLeft() && bounds.getBottom() > bounds.getTop()) {
            SessionReplayRecorder.ComposeElement element = new SessionReplayRecorder.ComposeElement();
            element.id = node.getId();
            element.left = bounds.getLeft();
            element.top = bounds.getTop();
            element.right = bounds.getRight();
            element.bottom = bounds.getBottom();
            for (Map.Entry<? extends SemanticsPropertyKey<?>, ?> entry : node.getConfig()) {
                try {
                    read(entry.getKey().getName(), entry.getValue(), element);
                } catch (RuntimeException e) {
                    // a value in a form this reader does not know is left out
                }
            }
            elements.add(element);
        }
        for (SemanticsNode child : node.getChildren()) {
            add(child, elements, limit);
        }
    }

    /**
     * The size of the font of a text style in sp, zero when it is not given in sp. Java cannot call the getter of the
     * size, whose name holds a character Java does not allow, so the size is taken from what the style says of itself.
     */
    static float fontSizeSp(@NonNull String style) {
        int start = style.indexOf("fontSize=");
        int end = start < 0 ? -1 : style.indexOf(".sp", start);
        if (end < 0 || end - start > 20) {
            return 0;
        }
        try {
            float size = Float.parseFloat(style.substring(start + "fontSize=".length(), end));
            return size > 0 && size < 500 ? size : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private static void read(@NonNull String name, Object value, @NonNull SessionReplayRecorder.ComposeElement element) {
        switch (name) {
            case "Text":
                if (value instanceof List) {
                    StringBuilder text = new StringBuilder();
                    for (Object part : (List<Object>) value) {
                        if (part instanceof AnnotatedString) {
                            if (text.length() > 0) {
                                text.append('\n');
                            }
                            text.append(((AnnotatedString) part).getText());
                        }
                    }
                    element.text = text.toString();
                }
                break;
            case "EditableText":
                // what was typed is never read, only how long it is
                element.editable = true;
                if (value instanceof AnnotatedString) {
                    element.typedLength = ((AnnotatedString) value).getText().length();
                }
                break;
            case "SetText":
                element.editable = true;
                break;
            case "Password":
                element.secret = true;
                break;
            case "Role":
                element.role = String.valueOf(value);
                break;
            case "ToggleableState":
                element.checked = "On".equals(String.valueOf(value));
                break;
            case "Selected":
                if (value instanceof Boolean && element.checked == null) {
                    element.selected = (Boolean) value;
                }
                break;
            case "GetTextLayoutResult":
                if (value instanceof AccessibilityAction && ((AccessibilityAction<?>) value).getAction() instanceof Function1) {
                    List<TextLayoutResult> results = new ArrayList<>(1);
                    ((Function1<List<TextLayoutResult>, Boolean>) ((AccessibilityAction<?>) value).getAction()).invoke(results);
                    if (!results.isEmpty()) {
                        TextLayoutResult layout = results.get(0);
                        element.lineCount = layout.getLineCount();
                        if (element.lineCount > 0) {
                            element.lineHeight = layout.getLineBottom(0) - layout.getLineTop(0);
                        }
                        FontWeight weight = layout.getLayoutInput().getStyle().getFontWeight();
                        if (weight != null) {
                            element.fontWeight = weight.getWeight();
                        }
                        element.fontSizeSp = fontSizeSp(String.valueOf(layout.getLayoutInput().getStyle()));
                    }
                }
                break;
            default:
                break;
        }
    }
}
