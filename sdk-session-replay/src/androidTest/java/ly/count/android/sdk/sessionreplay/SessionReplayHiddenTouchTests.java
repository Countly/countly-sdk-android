package ly.count.android.sdk.sessionreplay;

import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Touches where the app hides what is on the screen are not recorded, as where they are can tell what is hidden */
@RunWith(AndroidJUnit4.class)
public class SessionReplayHiddenTouchTests {
    private static final List<String> A_TAP = Arrays.asList("start", "end", "tap");
    private static final List<String> NOTHING = Collections.emptyList();

    private final List<String> told = new ArrayList<>();
    private final SessionReplayTouches touches = new SessionReplayTouches(new SessionReplayTouches.Listener() {
        @Override public void onPointer(float x, float y, int kind, long timestamp) {
            told.add(kind == SessionReplayTouches.POINTER_TOUCH_START ? "start" : kind == SessionReplayTouches.POINTER_TOUCH_MOVE ? "move" : "end");
        }

        @Override public void onTap(float x, float y, @Nullable View target, long timestamp) {
            told.add("tap");
        }
    });
    private ReplayHarness harness;
    private FrameLayout screen;
    private FrameLayout pad;
    private Button key;
    private Button other;

    /** Shows a pad with one key at the top, and a button of its own below it */
    @Before
    public void setUp() throws Exception {
        harness = new ReplayHarness();
        harness.onMain(() -> {
            screen = new FrameLayout(harness.activity);
            pad = new FrameLayout(harness.activity);
            key = new Button(harness.activity);
            key.setText("5");
            other = new Button(harness.activity);
            other.setText("Help");
            pad.addView(key, new FrameLayout.LayoutParams(200, 200));
            FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(400, 400);
            top.topMargin = 300;
            screen.addView(pad, top);
            FrameLayout.LayoutParams below = new FrameLayout.LayoutParams(400, 200);
            below.topMargin = 900;
            screen.addView(other, below);
            return null;
        });
        harness.show(screen);
    }

    @After
    public void tearDown() throws Exception {
        harness.finish();
    }

    /** Sends one touch event at the middle of a view to the followed touches */
    private void touch(int action, @NonNull View at) throws Exception {
        harness.onMain(() -> {
            int[] place = new int[2];
            at.getLocationOnScreen(place);
            MotionEvent event = MotionEvent.obtain(0, 0, action, place[0] + at.getWidth() / 2f, place[1] + at.getHeight() / 2f, 0);
            touches.follow(event, harness.activity.getWindow(), 1f, System.currentTimeMillis());
            event.recycle();
            return null;
        });
    }

    private void tap(@NonNull View view) throws Exception {
        touch(MotionEvent.ACTION_DOWN, view);
        touch(MotionEvent.ACTION_UP, view);
    }

    /** Lays a view over the whole screen */
    private void cover(@NonNull View cover) throws Exception {
        harness.onMain(() -> {
            screen.addView(cover, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            return null;
        });
        harness.instrumentation.waitForIdleSync();
    }

    /** Control: a tap on a view that is not hidden is recorded */
    @Test
    public void control_aTapOnAPlainView_isRecorded() throws Exception {
        tap(key);
        Assert.assertEquals(A_TAP, told);
    }

    /** A tap inside a masked view is not recorded, and the next one elsewhere is */
    @Test
    public void aTapInsideAMaskedView_isNotRecorded() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        tap(key);
        Assert.assertEquals(NOTHING, told);
        tap(other);
        Assert.assertEquals(A_TAP, told);
    }

    /** A tap inside a blocked view is not recorded */
    @Test
    public void aTapInsideABlockedView_isNotRecorded() throws Exception {
        SessionReplayMarks.setBlocked(pad, true);
        tap(key);
        Assert.assertEquals(NOTHING, told);
    }

    /** A tap on a view that was unmasked is recorded again */
    @Test
    public void aTapInsideAnUnmaskedView_isRecorded() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        SessionReplayMarks.setMasked(pad, false);
        tap(key);
        Assert.assertEquals(A_TAP, told);
    }

    /** A finger that goes down on a hidden view is not recorded where it moves to either */
    @Test
    public void aDragOutOfAHiddenView_isNotRecorded() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        touch(MotionEvent.ACTION_DOWN, key);
        touch(MotionEvent.ACTION_MOVE, other);
        touch(MotionEvent.ACTION_UP, other);
        Assert.assertEquals(NOTHING, told);
    }

    /** An empty layer over a hidden view, such as the container of messages, lets touches through and hides them too */
    @Test
    public void aTapThroughAnEmptyLayer_isNotRecorded() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        cover(harness.onMain(() -> new FrameLayout(harness.activity)));
        tap(key);
        Assert.assertEquals(NOTHING, told);
    }

    /** A tap on a sheet that covers a hidden view is recorded: it is the sheet that is touched */
    @Test
    public void aTapOnWhatCoversAHiddenView_isRecorded() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        cover(harness.onMain(() -> {
            View sheet = new View(harness.activity);
            sheet.setBackgroundColor(Color.WHITE);
            return sheet;
        }));
        tap(key);
        Assert.assertEquals(A_TAP, told);
    }

    /** A tap in a window that is kept out of screenshots is not recorded */
    @Test
    public void aTapInASecureWindow_isNotRecorded() throws Exception {
        harness.onMain(() -> {
            harness.activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            return null;
        });
        harness.instrumentation.waitForIdleSync();
        tap(key);
        Assert.assertEquals(NOTHING, told);
    }

    /** A study records no action for a tap on a hidden view, and one for a tap beside it */
    @Test
    public void aStudy_getsNoActionForAHiddenTap() throws Exception {
        FakeHost host = new FakeHost();
        host.settings = ReplayHarness.studySettings();
        SessionReplayMarks.setMasked(pad, true);
        SessionReplayController controller = harness.start(host);
        try {
            harness.tap(key);
            harness.tap(other);
            ReplayHarness.waitUntil("the tap beside the hidden view", () -> !host.eventsWithKey("[CLY]_action").isEmpty());
            Assert.assertEquals(1, host.eventsWithKey("[CLY]_action").size());
            Assert.assertEquals("Help", host.eventsWithKey("[CLY]_action").get(0).segmentation.get("txt"));
        } finally {
            controller.shutdown(true);
            TestFiles.deleteRecursively(host.directory);
        }
    }

    /** What a recorder reads of the screen, as a whole */
    @NonNull private Object read(@NonNull SessionReplayRecorder recorder) throws Exception {
        return harness.onMain(() -> recorder.captureFrame(Collections.singletonList((View) screen), true, 1000L).get(4));
    }

    /** Whether the screen is recorded the same before and after the key looks pressed: in another color, dimmed and with a box in it */
    private boolean isUnchangedByAPress() throws Exception {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        harness.onMain(() -> {
            key.setBackgroundColor(Color.WHITE);
            return null;
        });
        Object before = read(recorder);
        harness.onMain(() -> {
            key.setBackgroundColor(Color.BLUE);
            key.setTextColor(Color.RED);
            key.setAlpha(0.5f);
            return null;
        });
        return before.equals(read(recorder));
    }

    /** Control: a key that is not hidden is recorded as it looks */
    @Test
    public void control_aPressedKey_looksPressed() throws Exception {
        Assert.assertFalse(isUnchangedByAPress());
    }

    /** A key that is masked, itself or with its pad, does not tell that it is pressed */
    @Test
    public void aPressedKeyThatIsMasked_keepsItsLook() throws Exception {
        SessionReplayMarks.setMasked(pad, true);
        Assert.assertTrue(isUnchangedByAPress());
        SessionReplayMarks.setMasked(pad, false);
        SessionReplayMarks.setMasked(key, true);
        harness.onMain(() -> {
            key.setAlpha(1f);
            return null;
        });
        Assert.assertTrue(isUnchangedByAPress());
    }

    /** The nodes of a scene in which a key, a letter without a box, gets one, is made again, or gets its letter drawn large */
    @Test
    public void aKeyMadeOfSeveralViews_doesNotTellThatItIsPressed() {
        List<Object> root = nodeAt(1, 0, SessionReplayRecorder.KIND_SURFACE, new int[] { 0, 0, 390, 800 }, null, "white");
        List<Object> letter = nodeAt(2, 1, SessionReplayRecorder.KIND_TEXT, new int[] { 40, 300, 12, 18 }, "*", "");
        List<Object> key = nodeAt(3, 1, SessionReplayRecorder.KIND_SURFACE, new int[] { 140, 290, 60, 40 }, null, "grey");
        List<List<Object>> before = Arrays.asList(root, letter, key);
        Assert.assertEquals(before, heldAfter(before, root, nodeAt(9, 1, SessionReplayRecorder.KIND_SURFACE, new int[] { 16, 290, 60, 40 }, null, "blue"),
            nodeAt(2, 9, SessionReplayRecorder.KIND_TEXT, new int[] { 24, 10, 12, 18 }, "*", ""), key));
        Assert.assertEquals(before, heldAfter(before, root, letter, nodeAt(12, 1, SessionReplayRecorder.KIND_SURFACE, new int[] { 141, 291, 60, 40 }, null, "blue")));
        Assert.assertEquals(before, heldAfter(before, root, letter, key, nodeAt(15, 1, SessionReplayRecorder.KIND_TEXT, new int[] { 30, 280, 30, 40 }, "*", "")));
        List<Object> other = nodeAt(20, 1, SessionReplayRecorder.KIND_TEXT, new int[] { 40, 300, 12, 18 }, "*****", "");
        Assert.assertEquals("another screen", Arrays.asList(root, other), heldAfter(before, root, other));
    }

    @NonNull private static List<Object> nodeAt(int id, int parent, int kind, @NonNull int[] box, @Nullable String text, @NonNull String background) {
        List<String> style = Arrays.asList(background, "", "", "", "", "", "", "", "1", "");
        return new ArrayList<>(Arrays.<Object>asList(id, parent, kind, box[0], box[1], box[2], box[3], style, text, 0));
    }

    @SafeVarargs @NonNull private static List<List<Object>> heldAfter(@NonNull List<List<Object>> before, @NonNull List<Object>... scene) {
        SessionReplayHeldLooks looks = new SessionReplayHeldLooks();
        Map<Integer, List<Object>> last = new HashMap<>();
        for (List<Object> node : before) {
            last.put((Integer) node.get(SessionReplayRecorder.NODE_ID), node);
        }
        looks.begin();
        looks.hide(new ArrayList<>(before), 1);
        looks.begin();
        List<List<Object>> now = new ArrayList<>(Arrays.asList(scene));
        looks.hide(now, 1);
        return looks.hold(now, last);
    }

    /** A blocked key does not tell that it is pressed either */
    @Test
    public void aPressedKeyThatIsBlocked_keepsItsLook() throws Exception {
        SessionReplayMarks.setBlocked(key, true);
        Assert.assertTrue(isUnchangedByAPress());
    }

    /** What is masked still follows the screen: its text, its place and a fade in */
    @Test
    public void whatIsMasked_followsItsTextItsPlaceAndAFadeIn() throws Exception {
        SessionReplayMarks.setMasked(key, true);
        harness.onMain(() -> {
            key.setAlpha(0.3f);
            return null;
        });
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        List<Object> before = nodeOfKey(recorder);
        harness.onMain(() -> {
            key.setAlpha(1f);
            key.setText("12345");
            key.setTranslationY(200f);
            return null;
        });
        List<Object> after = nodeOfKey(recorder);
        Assert.assertEquals("*****", after.get(SessionReplayRecorder.NODE_TEXT));
        Assert.assertTrue((Integer) after.get(4) > (Integer) before.get(4));
        Assert.assertEquals("1", ((List<?>) after.get(SessionReplayRecorder.NODE_STYLE)).get(8));
    }

    @SuppressWarnings("unchecked") @NonNull private List<Object> nodeOfKey(@NonNull SessionReplayRecorder recorder) throws Exception {
        for (List<Object> node : (List<List<Object>>) read(recorder)) {
            if (node.get(SessionReplayRecorder.NODE_ID).equals(recorder.nodeIdForView(key))) {
                return node;
            }
        }
        throw new AssertionError("the key is not recorded");
    }
}
