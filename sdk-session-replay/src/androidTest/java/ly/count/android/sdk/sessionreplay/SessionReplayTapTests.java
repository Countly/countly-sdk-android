package ly.count.android.sdk.sessionreplay;

import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.List;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What a tap records while a study collects interactions */
@RunWith(AndroidJUnit4.class)
public class SessionReplayTapTests {
    private static final String LABEL = "Card 4242 4242";
    private ReplayHarness harness;
    private FakeHost host;
    private SessionReplayController controller;

    @Before
    public void setUp() throws Exception {
        harness = new ReplayHarness();
        host = new FakeHost();
        host.settings = ReplayHarness.studySettings();
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.shutdown(true);
        }
        harness.finish();
        TestFiles.deleteRecursively(host.directory);
    }

    /** What a card holds: a text, or a field when withField is set */
    private enum Inside { TEXT, MASKED_TEXT, BLOCKED_TEXT, FIELD }

    /**
     * Shows a clickable card whose content description repeats what it holds, starts recording and taps the card.
     *
     * @param inside what the card holds
     * @return the action events the tap recorded
     */
    private List<FakeHost.RecordedEvent> tapACard(final Inside inside) throws Exception {
        LinearLayout card = harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setClickable(true);
            made.setContentDescription(LABEL);
            TextView text = inside == Inside.FIELD ? new EditText(harness.activity) : new TextView(harness.activity);
            text.setText("4242 4242");
            if (inside == Inside.MASKED_TEXT) {
                SessionReplayRecorder.setMasked(text, true);
            } else if (inside == Inside.BLOCKED_TEXT) {
                SessionReplayRecorder.setBlocked(text, true);
            }
            made.addView(text, new LinearLayout.LayoutParams(400, 150));
            return made;
        });
        harness.show(card);
        controller = harness.start(host);
        harness.tap(card);
        ReplayHarness.waitUntil("the tap", () -> !host.eventsWithKey("[CLY]_action").isEmpty());
        return host.eventsWithKey("[CLY]_action");
    }

    /** Control: the label of a card that holds only plain text is recorded */
    @Test
    public void control_aCardWithPlainText_givesItsLabel() throws Exception {
        Assert.assertEquals(LABEL, tapACard(Inside.TEXT).get(0).segmentation.get("txt"));
    }

    /** A card that holds masked text gives no label, as its description can say what is masked */
    @Test
    public void aCardWithMaskedText_givesNoLabel() throws Exception {
        Assert.assertNull(tapACard(Inside.MASKED_TEXT).get(0).segmentation.get("txt"));
    }

    /** A card that holds blocked content gives no label */
    @Test
    public void aCardWithBlockedContent_givesNoLabel() throws Exception {
        Assert.assertNull(tapACard(Inside.BLOCKED_TEXT).get(0).segmentation.get("txt"));
    }

    /** A card that holds a field gives no label, as its description can say what was typed */
    @Test
    public void aCardWithAField_givesNoLabel() throws Exception {
        Assert.assertNull(tapACard(Inside.FIELD).get(0).segmentation.get("txt"));
    }
}
