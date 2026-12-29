package ly.count.android.sdk.sessionreplay;

import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Which taps become events of a recording, when, and with which words */
@RunWith(AndroidJUnit4.class)
public class SessionReplayClickTests {
    private ReplayHarness harness;
    private FakeHost host;
    private SessionReplayController controller;

    @Before
    public void setUp() {
        harness = new ReplayHarness();
        host = new FakeHost();
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.shutdown(true);
        }
        harness.finish();
        TestFiles.deleteRecursively(host.directory);
    }

    /** Settings that keep the screen for a trigger, whose recording goes on for two seconds after it */
    @NonNull private static JSONObject triggerSettings() throws Exception {
        return new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_mask", "inputs").put("rec_a", 2);
    }

    /** Settings with a study that collects interactions, and nothing kept for a trigger */
    @NonNull private static JSONObject onlyAStudy() throws Exception {
        return ReplayHarness.studySettings().put("rec", false);
    }

    private void start(@NonNull JSONObject settings) throws Exception {
        host.settings = settings;
        controller = harness.start(host);
    }

    /**
     * Shows a button and lets the recorder read it, then taps it.
     *
     * @return the button
     */
    @NonNull private Button tap(@NonNull String text) throws Exception {
        Button button = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setAllCaps(false);
            made.setText(text);
            return made;
        });
        harness.show(button);
        Thread.sleep(2 * SessionReplayController.CAPTURE_INTERVAL_MS);
        harness.tap(button);
        return button;
    }

    /** Makes a recording, as the app or a trigger does */
    private void trigger() throws Exception {
        Assert.assertNotNull(harness.onMain(() -> controller.sendRecording("test")));
    }

    /** The words of the clicks recorded so far, oldest first */
    @NonNull private List<Object> clicks() {
        List<Object> words = new ArrayList<>();
        for (FakeHost.RecordedEvent event : host.eventsWithKey("[CLY]_recording_click")) {
            words.add(event.segmentation.get("txt"));
        }
        return words;
    }

    /** The app names the screen shown */
    private void name(@NonNull String viewName) {
        harness.viewName = viewName;
        controller.onViewStarted(viewName);
        harness.instrumentation.waitForIdleSync();
    }

    /** While a study collects interactions, each tap is recorded at once, with what the SDK says of it, the words and its time */
    @Test
    public void aStudyOfInteractions_recordsEachTapAtOnce() throws Exception {
        start(onlyAStudy());
        long before = System.currentTimeMillis();
        tap("Pay now");
        FakeHost.RecordedEvent click = host.eventsWithKey("[CLY]_recording_click").get(0);
        HashMap<String, Object> expected = new HashMap<>();
        expected.put("sel", "Button");
        expected.put("txt", "Pay now");
        Assert.assertEquals(expected, click.segmentation);
        Assert.assertTrue(click.timestampMs >= before && click.timestampMs <= System.currentTimeMillis());

        tap("Sign out");
        Assert.assertEquals(Arrays.<Object>asList("Pay now", "Sign out"), clicks());
    }

    /** A study that does not collect interactions records no tap, and nothing is recorded without a recording */
    @Test
    public void aStudyWithoutInteractions_recordsNoTap() throws Exception {
        JSONObject settings = onlyAStudy();
        settings.getJSONObject("rec_st").put("ia", false);
        start(settings);
        tap("Pay now");
        Assert.assertEquals(Collections.emptyList(), clicks());
    }

    /** A recording a trigger opens starts with the taps kept, each with its own time, takes the next ones at once, and none after its end */
    @Test
    public void aTrigger_recordsTheKeptTapsAndThenEachUntilTheEnd() throws Exception {
        start(triggerSettings());
        tap("First");
        Button second = tap("Second");
        Assert.assertEquals("nothing is recorded yet", Collections.emptyList(), clicks());

        long triggered = System.currentTimeMillis();
        trigger();
        Assert.assertEquals(Arrays.<Object>asList("First", "Second"), clicks());
        List<FakeHost.RecordedEvent> kept = host.eventsWithKey("[CLY]_recording_click");
        Assert.assertTrue(kept.get(0).timestampMs < kept.get(1).timestampMs && kept.get(1).timestampMs <= triggered);

        harness.tap(second);
        Assert.assertEquals(Arrays.<Object>asList("First", "Second", "Second"), clicks());

        SessionReplayKeptChunks chunks = field("keptChunks");
        ReplayHarness.waitUntil("the recording ends", () -> harness.onMain(chunks::openCount) == 0);
        harness.tap(second);
        Assert.assertEquals(Arrays.<Object>asList("First", "Second", "Second"), clicks());
    }

    /** A tap that is in a study and in two triggered recordings is recorded once */
    @Test
    public void aTapInSeveralRecordings_isRecordedOnce() throws Exception {
        start(ReplayHarness.studySettings().put("rec_a", 60));
        tap("Pay now");
        trigger();
        trigger();
        tap("Sign out");
        trigger();
        Assert.assertEquals(Arrays.<Object>asList("Pay now", "Sign out"), clicks());
    }

    /** A chunk takes fifty taps, and the next one takes taps again */
    @Test
    public void aChunk_takesFiftyTaps() throws Exception {
        start(ReplayHarness.studySettings());
        harness.onMain(() -> {
            View button = new Button(harness.activity);
            for (int count = 0; count < 60; count++) {
                controller.onTap(button, new HashMap<>(), System.currentTimeMillis());
            }
            return null;
        });
        Assert.assertEquals(50, clicks().size());
        trigger();
        tap("Pay now");
        Assert.assertEquals(51, clicks().size());
    }

    /** What was tapped before another user came is not recorded after: neither what a trigger would take nor what still waits */
    @Test
    public void anotherUser_getsNoTapsOfTheUserBefore() throws Exception {
        for (boolean isKept : new boolean[] { true, false }) {
            start((isKept ? triggerSettings() : onlyAStudy()).put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")));
            tap("Sign out");
            host.deviceId = "user-after";
            harness.onMain(() -> {
                controller.onDeviceIdChanged(true);
                return null;
            });
            if (isKept) {
                trigger();
            }
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
            Assert.assertEquals(Collections.emptyList(), clicks());
            controller.shutdown(true);
        }
    }

    /** Who wants the tap on a screen that turns out to be hidden */
    private enum Wanted { BY_A_STUDY, BY_A_TRIGGER_AFTER_THE_NAME, BY_A_TRIGGER_BEFORE_THE_NAME }

    /**
     * While the project hides screens, a tap waits as chunks do: one on a screen that turns out to be hidden goes with what
     * the recording showed of it, the others are recorded with their own time
     */
    @Test
    public void aTapOnAScreenThatTurnsOutToBeHidden_isNotRecorded() throws Exception {
        for (Wanted wanted : Wanted.values()) {
            harness.viewName = "Home";
            start((wanted == Wanted.BY_A_STUDY ? onlyAStudy() : triggerSettings()).put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")));
            tap("Open");
            long tapped = System.currentTimeMillis();
            Assert.assertEquals("it waits", Collections.emptyList(), clicks());
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);

            // drawn and tapped before the app names it
            tap("Digit 5");
            if (wanted == Wanted.BY_A_TRIGGER_BEFORE_THE_NAME) {
                trigger();
            }
            name("Pin");
            if (wanted == Wanted.BY_A_TRIGGER_AFTER_THE_NAME) {
                trigger();
            }
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
            Assert.assertEquals(Collections.<Object>singletonList("Open"), clicks());
            Assert.assertTrue(host.eventsWithKey("[CLY]_recording_click").get(0).timestampMs <= tapped);
            controller.shutdown(true);
            host.events.clear();
        }
    }

    /** Settings that hide more drop the taps kept with what was read without them */
    @Test
    public void settingsThatHideMore_dropTheKeptTaps() throws Exception {
        start(triggerSettings());
        tap("Order 12500");
        host.settings = triggerSettings().put("rec_mask", "strict");
        controller.ensureCapture();
        harness.instrumentation.waitForIdleSync();
        trigger();
        Assert.assertEquals(Collections.emptyList(), clicks());
    }

    /** While the screen can not be read again after settings hide more, a tap has no words, as the ones read before can be hidden now */
    @Test
    public void aTapWhileTheScreenCanNotBeRead_hasNoWords() throws Exception {
        start(onlyAStudy());
        Button button = tap("Order 12500");
        harness.hasNoWindows = true;
        host.settings = onlyAStudy().put("rec_mask", "strict");
        controller.ensureCapture();
        harness.instrumentation.waitForIdleSync();
        harness.tap(button);
        Assert.assertEquals(Arrays.asList("Order 12500", null), clicks());
    }

    /** A tap on something hidden or on a hidden screen is no event */
    @Test
    public void aTapOnSomethingHidden_isNotRecorded() throws Exception {
        start(onlyAStudy().put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")));
        name("Pin");
        tap("Digit 5");
        name("Home");
        Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
        for (int way = 0; way < 2; way++) {
            boolean isMasked = way == 0;
            Button key = harness.onMain(() -> {
                Button made = new Button(harness.activity);
                made.setText("6");
                SessionReplayMarks.setMasked(made, isMasked);
                SessionReplayMarks.setBlocked(made, !isMasked);
                return made;
            });
            harness.show(key);
            harness.tap(key);
        }
        Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
        Assert.assertEquals(Collections.emptyList(), clicks());
    }

    /** A clickable card without a look of its own: a title, an address, a masked text, a blocked one, and a field with typed text */
    @NonNull private LinearLayout card() throws Exception {
        return harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            made.setClickable(true);
            TextView masked = text("Secret");
            SessionReplayMarks.setMasked(masked, true);
            TextView blocked = text("Blocked");
            SessionReplayMarks.setBlocked(blocked, true);
            EditText typed = new EditText(harness.activity);
            typed.setText("Typed");
            for (View view : new View[] { text("Order shipped"), text("jane@example.com"), masked, blocked, typed }) {
                made.addView(view, new LinearLayout.LayoutParams(400, 100));
            }
            return made;
        });
    }

    @NonNull private TextView text(@NonNull String shown) {
        TextView made = new TextView(harness.activity);
        made.setText(shown);
        return made;
    }

    /** The words the recorder finds on a view of the screen, which it reads under the settings */
    @Nullable private String wordsOn(@NonNull View view, @NonNull JSONObject settings) throws Exception {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.followTextSettings(SessionReplaySettings.resolve(settings, null, 0));
        return harness.onMain(() -> {
            recorder.captureFrame(Collections.singletonList(harness.activity.getWindow().getDecorView()), true, 1000L);
            return recorder.wordsOn(view);
        });
    }

    /** The words are the texts of the control in their order, each as the recording shows it under the masking level */
    @Test
    public void theWords_areWhatTheRecordingShows() throws Exception {
        LinearLayout card = card();
        harness.show(card);
        Assert.assertEquals("Order shipped jane@example.com ****** *****", wordsOn(card, new JSONObject().put("rec_mask", "inputs")));
        Assert.assertEquals("Order shipped [email] ****** *****", wordsOn(card, new JSONObject().put("rec_mask", "sensitive")));
        Assert.assertEquals("Orde* ******* [email] ****** *****", wordsOn(card, new JSONObject().put("rec_mask", "partial")));
        Assert.assertNull("only placeholders", wordsOn(card, new JSONObject().put("rec_mask", "strict")));
        Assert.assertNull("typed", wordsOn(card.getChildAt(4), new JSONObject().put("rec_mask", "inputs")));
    }

    /** Without a masking level a tap has the words on what was tapped, but for what is sensitive in them */
    @Test
    public void withoutAMaskingLevel_aTapHasItsWords() throws Exception {
        JSONObject settings = onlyAStudy();
        settings.remove("rec_mask");
        start(settings);
        tap("Pay now");
        tap("Write to jane@example.com");
        Assert.assertEquals(Arrays.<Object>asList("Pay now", "Write to [email]"), clicks());
    }

    /** Where every text is hidden a tap is recorded without words, but not on a view the app shows */
    @Test
    public void whereEveryTextIsHidden_aTapHasWordsOnlyOnAShownView() throws Exception {
        start(onlyAStudy().put("rec_mask", "strict"));
        Button button = tap("Pay now");
        harness.onMain(() -> {
            CountlySessionReplay.sharedInstance().showView(button);
            return null;
        });
        Thread.sleep(2 * SessionReplayController.CAPTURE_INTERVAL_MS);
        harness.tap(button);
        Assert.assertEquals(Arrays.asList(null, "Pay now"), clicks());
    }

    /** The words come from the scene read last, also when the view shows other ones by now */
    @Test
    public void theWords_areNotReadFromTheView() throws Exception {
        TextView label = harness.onMain(() -> text(" Pay\n  now "));
        harness.show(label);
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        String words = harness.onMain(() -> {
            recorder.captureFrame(Collections.singletonList(harness.activity.getWindow().getDecorView()), true, 1000L);
            label.setText("Paid");
            return recorder.wordsOn(label);
        });
        Assert.assertEquals("Pay now", words);
        Assert.assertNull("a view the recording does not have", harness.onMain(() -> recorder.wordsOn(text("New"))));
    }

    /** At most 64 characters, and no half one at the end */
    @Test
    public void longWords_areCut() throws Exception {
        StringBuilder long63 = new StringBuilder();
        for (int index = 0; index < 63; index++) {
            long63.append('a');
        }
        TextView label = harness.onMain(() -> text(long63 + "\uD83D\uDE00 and more"));
        harness.show(label);
        Assert.assertEquals(long63.toString(), wordsOn(label, new JSONObject().put("rec_mask", "inputs")));
        harness.onMain(() -> {
            label.setText(long63 + "bcd");
            return null;
        });
        Assert.assertEquals(long63 + "b", wordsOn(label, new JSONObject().put("rec_mask", "inputs")));
    }

    /** A background or a list that is tapped has not the words of what is in it */
    @Test
    public void aBackground_hasNoWords() throws Exception {
        LinearLayout card = card();
        harness.show(card);
        harness.onMain(() -> {
            card.setClickable(false);
            return null;
        });
        Assert.assertNull(wordsOn(card, new JSONObject().put("rec_mask", "inputs")));
        Assert.assertEquals("Order shipped", wordsOn(card.getChildAt(0), new JSONObject().put("rec_mask", "inputs")));
    }

    @SuppressWarnings("unchecked") @NonNull private <T> T field(@NonNull String name) throws Exception {
        Field field = SessionReplayController.class.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(controller);
    }
}
