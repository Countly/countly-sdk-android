package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;
import ly.count.android.sdk.sessionreplay.internal.ContentScene;
import ly.count.android.sdk.sessionreplay.internal.TextLook;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Views another UI toolkit draws, read by the reader a library registers, under the rules of every other view */
@RunWith(AndroidJUnit4.class)
public class SessionReplayContentReaderTests {
    /** A view only the fake reader reads */
    private static final class ForeignView extends View {
        ForeignView(@NonNull Context context) {
            super(context);
        }
    }

    /** What the fake reader adds, in density independent pixels from the top left corner of the view */
    private static final class FakeReader implements ContentReader {
        final AtomicReference<RuntimeException> failure = new AtomicReference<>();
        int reads;
        float density;
        long readMs;
        boolean addsAKeyTwice;

        @Override public boolean reads(@NonNull Class<? extends View> viewClass) {
            return ForeignView.class.isAssignableFrom(viewClass);
        }

        @Override public void read(@NonNull View view, @NonNull ContentScene scene) {
            reads++;
            int card = scene.addContainer(1, ContentScene.VIEW, dp(10, 10, 210, 110), true);
            scene.addText(2, card, dp(20, 20, 120, 40), "Jane Smith", false, false, new TextLook(14 * density, 20 * density, 400, "system-ui", "left", true));
            scene.addText(3, card, dp(20, 50, 120, 70), "Card holder", true, false, null);
            int field = scene.addField(4, ContentScene.VIEW, dp(10, 120, 210, 160), 5, false, null);
            scene.addText(5, field, dp(14, 124, 60, 140), "Email", false, false, null);
            scene.addField(6, ContentScene.VIEW, dp(10, 170, 210, 210), 3, true, null);
            scene.addBlocked(7, ContentScene.VIEW, dp(220, 10, 300, 90));
            scene.addButton(8, ContentScene.VIEW, dp(10, 215, 110, 255));
            scene.addImage(9, ContentScene.VIEW, dp(120, 215, 144, 239));
            scene.addImage(10, ContentScene.VIEW, dp(150, 215, 300, 300));
            scene.addToggle(11, ContentScene.VIEW, dp(10, 262, 34, 286), true, false);
            scene.addToggle(12, ContentScene.VIEW, dp(40, 262, 92, 294), false, true);
            if (addsAKeyTwice) {
                scene.addText(2, card, dp(20, 80, 120, 100), "Jane Smith again", false, false, null);
            }
            if (readMs > 0) {
                SystemClock.sleep(readMs);
            }
            RuntimeException fail = failure.get();
            if (fail != null) {
                throw fail;
            }
        }

        @Override public boolean hidesAt(@NonNull View view, float x, float y) {
            return dp(220, 10, 300, 90).contains(x, y);
        }

        RectF dp(float left, float top, float right, float bottom) {
            return new RectF(left * density, top * density, right * density, bottom * density);
        }
    }

    private static final FakeReader reader = new FakeReader();

    private Context context;
    private FrameLayout screen;
    private ForeignView foreign;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        reader.density = context.getResources().getDisplayMetrics().density;
        reader.failure.set(null);
        reader.reads = 0;
        reader.readMs = 0;
        reader.addsAKeyTwice = false;
        ContentReaders.register(reader);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            screen = new FrameLayout(context);
            foreign = new ForeignView(context);
            int size = Math.round(320 * reader.density);
            screen.addView(foreign, new FrameLayout.LayoutParams(size, size));
            screen.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY));
            screen.layout(0, 0, size, size);
        });
    }

    @After
    public void tearDown() {
        SessionReplayMarks.setMasked(foreign, false);
        SessionReplayMarks.setBlocked(foreign, false);
    }

    private List<List<Object>> read(@NonNull SessionReplayRecorder recorder) {
        AtomicReference<List<Object>> frame = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> frame.set(recorder.captureFrame(Collections.singletonList(screen), true, 1000L)));
        Assert.assertNotNull(frame.get());
        @SuppressWarnings("unchecked")
        List<List<Object>> nodes = (List<List<Object>>) frame.get().get(4);
        return nodes;
    }

    private static List<String> textsOf(@NonNull List<List<Object>> nodes) {
        List<String> texts = new ArrayList<>();
        for (List<Object> node : nodes) {
            if (node.get(8) != null) {
                texts.add((String) node.get(8));
            }
        }
        return texts;
    }

    private static List<Object> nodeWithText(@NonNull List<List<Object>> nodes, @NonNull String text) {
        for (List<Object> node : nodes) {
            if (text.equals(node.get(8))) {
                return node;
            }
        }
        throw new AssertionError("no node with " + text + " in " + textsOf(nodes));
    }

    private static List<Object> nodeWithId(@NonNull List<List<Object>> nodes, @NonNull Object id) {
        for (List<Object> node : nodes) {
            if (id.equals(node.get(0))) {
                return node;
            }
        }
        throw new AssertionError("no node " + id);
    }

    private static List<Object> nodeOfKind(@NonNull List<List<Object>> nodes, int kind) {
        for (List<Object> node : nodes) {
            if (node.get(2).equals(kind)) {
                return node;
            }
        }
        throw new AssertionError("no node of kind " + kind);
    }

    /** The reader's nodes sit below the view's node, each placed relative to its parent */
    @Test
    public void readerNodes_arePlacedBelowTheView() {
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        List<Object> text = nodeWithText(nodes, "Jane Smith");
        List<Object> card = nodeWithId(nodes, text.get(1));
        List<Object> view = nodeWithId(nodes, card.get(1));

        Assert.assertEquals(SessionReplayRecorder.KIND_TEXT, text.get(2));
        Assert.assertEquals(SessionReplayRecorder.KIND_SURFACE, card.get(2));
        Assert.assertEquals(SessionReplayRecorder.FLAG_CLIP, card.get(9));
        Assert.assertEquals(320, view.get(5));
        // the card at 10,10 in the view, the text at 20,20 in the view and so 10,10 in the card
        Assert.assertEquals(10, card.get(3));
        Assert.assertEquals(10, card.get(4));
        Assert.assertEquals(10, text.get(3));
        Assert.assertEquals(10, text.get(4));
        Assert.assertEquals("14px", ((List<?>) text.get(7)).get(4));
        Assert.assertEquals("20px", ((List<?>) text.get(7)).get(10));
    }

    /** What is typed is never recorded, a secret is always eight placeholders, the label of a field is a text */
    @Test
    public void readerFields_recordNoTypedText() {
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        List<String> texts = textsOf(nodes);
        Assert.assertTrue(texts.toString(), texts.contains("*****"));
        Assert.assertTrue(texts.toString(), texts.contains("********"));
        List<Object> label = nodeWithText(nodes, "Email");
        Assert.assertEquals(SessionReplayRecorder.KIND_FIELD, nodeWithId(nodes, label.get(1)).get(2));
    }

    /** A text the reader masks, and every text once the view is masked or all text is, is masked */
    @Test
    public void readerTexts_areMaskedByTheReaderMaskViewAndTextMasking() {
        List<String> texts = textsOf(read(new SessionReplayRecorder()));
        Assert.assertTrue(texts.toString(), texts.contains("Jane Smith"));
        Assert.assertTrue(texts.toString(), texts.contains("**** ******"));

        SessionReplayMarks.setMasked(foreign, true);
        texts = textsOf(read(new SessionReplayRecorder()));
        Assert.assertTrue(texts.toString(), texts.contains("**** *****"));
        Assert.assertFalse(texts.toString(), texts.contains("Jane Smith") || texts.contains("Email"));
        SessionReplayMarks.setMasked(foreign, false);

        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.hidesEverywhere = SessionReplayHiddenScreens.TEXT;
        texts = textsOf(read(recorder));
        Assert.assertFalse(texts.toString(), texts.contains("Jane Smith") || texts.contains("Email"));
    }

    /** A blocked element is one empty box; a blocked view is not read at all */
    @Test
    public void blocked_isOneEmptyBox() {
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        Assert.assertEquals(80, nodeOfKind(nodes, SessionReplayRecorder.KIND_BLOCKED).get(5));

        SessionReplayMarks.setBlocked(foreign, true);
        int readsBefore = reader.reads;
        nodes = read(new SessionReplayRecorder());
        Assert.assertEquals(readsBefore, reader.reads);
        Assert.assertTrue(textsOf(nodes).isEmpty());
        Assert.assertEquals(320, nodeOfKind(nodes, SessionReplayRecorder.KIND_BLOCKED).get(5));
    }

    /** A reader that fails leaves nothing it added, and the view is one empty box, as without a reader */
    @Test
    public void failingReader_leavesTheViewAsOneEmptyBox() {
        reader.failure.set(new IllegalStateException("the toolkit's tree is not ready"));
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        Assert.assertTrue(textsOf(nodes).toString(), textsOf(nodes).isEmpty());
        List<Object> view = nodeOfKind(nodes, SessionReplayRecorder.KIND_BLOCKED);
        Assert.assertEquals(320, view.get(5));
        for (List<Object> node : nodes) {
            Assert.assertNotEquals(view.get(0), node.get(1));
        }
    }

    /** Nodes keep their ids between reads, so an unchanged screen sends nothing new */
    @Test
    public void unchangedRead_sendsNothingNew() {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        List<View> roots = Collections.singletonList(screen);
        AtomicReference<List<Object>> first = new AtomicReference<>();
        AtomicReference<List<Object>> second = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            first.set(recorder.captureFrame(roots, true, 1000L));
            second.set(recorder.captureFrame(roots, false, 1250L));
        });
        Assert.assertFalse(first.get().isEmpty());
        Assert.assertTrue(second.get().isEmpty());
    }

    /** The label of a view another toolkit draws is never a tap's text, as it may say what is hidden inside */
    @Test
    public void viewOfAReader_holdsHiddenContent() {
        Assert.assertTrue(SessionReplayMarks.holdsHiddenContent(foreign));
        Assert.assertFalse(SessionReplayMarks.holdsHiddenContent(new View(context)));
    }

    /** Tells the view's window that it drew, as the system does after each frame */
    private void draw() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> foreign.getViewTreeObserver().dispatchOnDraw());
    }

    /** An element a reader adds twice in one read is recorded once, so that no two nodes share an id */
    @Test
    public void sameKeyTwice_isRecordedOnce() {
        reader.addsAKeyTwice = true;
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        Set<Object> ids = new HashSet<>();
        for (List<Object> node : nodes) {
            Assert.assertTrue("two nodes are " + node.get(0), ids.add(node.get(0)));
        }
        Assert.assertFalse(textsOf(nodes).contains("Jane Smith again"));
    }

    /** A view that did not draw since it was read is not read again, however long ago that was, and what it showed is recorded again */
    @Test
    public void undrawnView_isNotReadAgain() {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        read(recorder);
        SystemClock.sleep(1100);
        List<List<Object>> again = read(recorder);
        Assert.assertEquals(1, reader.reads);
        Assert.assertTrue(textsOf(again).contains("Jane Smith"));
    }

    /** A view whose window drew is read again, once the pause after a slow first read is over */
    @Test
    public void drawnView_isReadAgain() {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        read(recorder);
        SystemClock.sleep(1100);
        draw();
        read(recorder);
        Assert.assertEquals(2, reader.reads);
    }

    /** A read that took long is not repeated at once, even after the view drew, but it is after a pause */
    @Test
    public void slowRead_waitsBeforeTheNextOne() {
        reader.readMs = 20;
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        read(recorder);
        draw();
        read(recorder);
        Assert.assertEquals(1, reader.reads);

        SystemClock.sleep(1100);
        draw();
        read(recorder);
        Assert.assertEquals(2, reader.reads);
    }

    /** A reader that failed on a view is not asked again, and the view stays one empty box */
    @Test
    public void failingReader_isNotAskedAgain() {
        reader.failure.set(new IllegalStateException("the toolkit's tree is not ready"));
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        read(recorder);
        draw();
        List<List<Object>> nodes = read(recorder);
        Assert.assertEquals(1, reader.reads);
        Assert.assertTrue(textsOf(nodes).isEmpty());
        Assert.assertEquals(320, nodeOfKind(nodes, SessionReplayRecorder.KIND_BLOCKED).get(5));
    }

    /** Masking a view reads it again at once, so that no text kept from before it was masked is recorded */
    @Test
    public void maskingTheView_readsItAgain() {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        Assert.assertTrue(textsOf(read(recorder)).contains("Jane Smith"));
        SessionReplayMarks.setMasked(foreign, true);
        List<String> texts = textsOf(read(recorder));
        Assert.assertTrue(texts.toString(), texts.contains("**** *****"));
        Assert.assertFalse(texts.toString(), texts.contains("Jane Smith"));
    }

    private static List<Object> nodeAt(@NonNull List<List<Object>> nodes, int kind, int x, int y) {
        for (List<Object> node : nodes) {
            if (node.get(2).equals(kind) && node.get(3).equals(x) && node.get(4).equals(y)) {
                return node;
            }
        }
        throw new AssertionError("no node of kind " + kind + " at " + x + "," + y);
    }

    /** Controls a reader adds are drawn so that they can be seen, as their own colors can not be read */
    @Test
    public void readerControls_areDrawnWithoutTheirColors() {
        List<List<Object>> nodes = read(new SessionReplayRecorder());
        List<?> button = (List<?>) nodeAt(nodes, SessionReplayRecorder.KIND_BUTTON, 10, 215).get(7);
        Assert.assertEquals("1px solid rgba(128, 128, 128, 0.40)", button.get(2));
        Assert.assertEquals("8px", button.get(3));

        List<?> icon = (List<?>) nodeAt(nodes, SessionReplayRecorder.KIND_IMAGE, 120, 215).get(7);
        Assert.assertEquals("rgba(128, 128, 128, 0.35)", icon.get(0));
        Assert.assertEquals("6px", icon.get(3));
        Assert.assertEquals("", ((List<?>) nodeAt(nodes, SessionReplayRecorder.KIND_IMAGE, 150, 215).get(7)).get(0));

        List<Object> checkbox = nodeAt(nodes, SessionReplayRecorder.KIND_FIELD, 10, 262);
        Assert.assertEquals("3px", ((List<?>) checkbox.get(7)).get(3));
        Assert.assertEquals(SessionReplayRecorder.FLAG_CHECKED, (Integer) checkbox.get(9) & SessionReplayRecorder.FLAG_CHECKED);
        List<Object> toggle = nodeAt(nodes, SessionReplayRecorder.KIND_FIELD, 40, 262);
        Assert.assertEquals("16px", ((List<?>) toggle.get(7)).get(3));
        Assert.assertEquals(0, (Integer) toggle.get(9) & SessionReplayRecorder.FLAG_CHECKED);

        Assert.assertEquals("4px", ((List<?>) nodeWithText(nodes, "*****").get(7)).get(3));
        Assert.assertEquals("rgb(32, 33, 36)", ((List<?>) nodeWithText(nodes, "Jane Smith").get(7)).get(1));
        Assert.assertEquals("rgb(32, 33, 36)", ((List<?>) nodeWithText(nodes, "Email").get(7)).get(1));
    }
}
