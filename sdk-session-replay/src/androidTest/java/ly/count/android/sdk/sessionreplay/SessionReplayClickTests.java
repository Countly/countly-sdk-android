package ly.count.android.sdk.sessionreplay;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Which taps and rage clicks become events of a recording, when, and with which words */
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
        return tap(text, () -> { });
    }

    /**
     * Taps a new button, see {@link #tap(String)}.
     *
     * @param next what comes with the tap, in the same moment however slow the device is. It is run on the main thread
     * @return the button
     */
    @NonNull private Button tap(@NonNull String text, @NonNull Runnable next) throws Exception {
        harness.activity.afterTap = next;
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

    /**
     * Tells the controller of a rage click, as the SDK does at its last tap.
     *
     * @param words the words of its first tap
     * @param firstTap when that was, in milliseconds
     * @param recordedBySdk whether the SDK records it
     * @return what it tells after the call
     */
    @NonNull private Map<String, Object> rageClick(@NonNull String words, long firstTap, boolean recordedBySdk) throws Exception {
        Map<String, Object> segmentation = rageClickWith(words);
        harness.onMain(() -> {
            controller.onRageClick(segmentation, firstTap, recordedBySdk);
            return null;
        });
        return segmentation;
    }

    /** What the SDK tells of a rage click whose first tap has these words */
    @NonNull private static Map<String, Object> rageClickWith(@NonNull String words) {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", "rage_click");
        segmentation.put("txt", words);
        return segmentation;
    }

    /** The words of the clicks recorded so far, oldest first */
    @NonNull private List<Object> clicks() {
        List<Object> words = new ArrayList<>();
        for (FakeHost.RecordedEvent event : host.eventsWithKey("[CLY]_action")) {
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
        FakeHost.RecordedEvent click = host.eventsWithKey("[CLY]_action").get(0);
        HashMap<String, Object> expected = new HashMap<>();
        expected.put("type", "click");
        expected.put("sel", "Button");
        expected.put("txt", "Pay now");
        expected.put("source", "session-replay");
        Assert.assertEquals(expected, click.segmentation);
        Assert.assertTrue(click.timestampMs >= before && click.timestampMs <= System.currentTimeMillis());

        tap("Sign out");
        Assert.assertEquals(Arrays.<Object>asList("Pay now", "Sign out"), clicks());
    }

    /**
     * A rage click the SDK leaves to the recorder is recorded as a tap is, once, with the time and the words of its first tap: a
     * kept one when a trigger opens a recording, the next ones at once, and none after its end. In a study each one at once
     */
    @Test
    public void aRageClick_isRecordedAsATapIs() throws Exception {
        start(triggerSettings());
        long first = System.currentTimeMillis();
        rageClick("Kept", first, false);
        Assert.assertEquals("nothing is recorded yet", Collections.emptyList(), clicks());
        trigger();
        trigger();
        rageClick("At once", System.currentTimeMillis(), false);
        Assert.assertEquals(Arrays.<Object>asList("Kept", "At once"), clicks());

        FakeHost.RecordedEvent click = host.eventsWithKey("[CLY]_action").get(0);
        HashMap<String, Object> expected = new HashMap<>();
        expected.put("type", "rage_click");
        expected.put("txt", "Kept");
        expected.put("source", "session-replay");
        Assert.assertEquals(expected, click.segmentation);
        Assert.assertEquals(first, click.timestampMs);

        SessionReplayKeptChunks chunks = field("keptChunks");
        ReplayHarness.waitUntil("the recordings end", () -> harness.onMain(chunks::openCount) == 0);
        rageClick("After the end", System.currentTimeMillis(), false);
        Assert.assertEquals(2, clicks().size());

        controller.shutdown(true);
        start(onlyAStudy());
        rageClick("In a study", System.currentTimeMillis(), false);
        Assert.assertEquals(Arrays.<Object>asList("Kept", "At once", "In a study"), clicks());
    }

    /**
     * A rage click the SDK records is none of the recorder. It keeps the words of its first tap, but not where the project hides
     * screens, as it does not wait until it is sure that this is none of them
     */
    @Test
    public void aRageClickTheSdkRecords_onlyLosesItsWordsWhereScreensAreHidden() throws Exception {
        for (boolean isHiding : new boolean[] { false, true }) {
            start(isHiding ? ReplayHarness.studySettings().put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")) : ReplayHarness.studySettings());
            Map<String, Object> told = rageClick("Pay now", System.currentTimeMillis(), true);
            Assert.assertEquals(isHiding ? null : "Pay now", told.get("txt"));
            Assert.assertEquals("rage_click", told.get("type"));
            Assert.assertFalse(told.containsKey("source"));
            trigger();
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
            Assert.assertEquals(Collections.emptyList(), clicks());
            controller.shutdown(true);
        }
    }

    /** What comes between the first and the last tap of a rage click */
    private enum Change { ANOTHER_USER, SETTINGS_THAT_HIDE_MORE, THE_NAME_OF_A_SCREEN_WITH_HIDDEN_TEXTS }

    /**
     * A rage click that began before another user came, or before its words turned out to be hidden, is not recorded, and one
     * the SDK records loses its words. One that begins after that is recorded
     */
    @Test
    public void aRageClickThatBeganBeforeAChange_isNotTold() throws Exception {
        for (Change change : Change.values()) {
            harness.viewName = "Home";
            boolean isNamed = change == Change.THE_NAME_OF_A_SCREEN_WITH_HIDDEN_TEXTS;
            start(isNamed ? onlyAStudy().put("rec_scr", new JSONArray("[{\"v\":\"Account\",\"m\":\"text\"}]")) : onlyAStudy());
            tap("Order 12500");
            long first = System.currentTimeMillis();
            Thread.sleep(20);
            if (isNamed) {
                name("Account");
            } else {
                boolean isAnotherUser = change == Change.ANOTHER_USER;
                host.deviceId = isAnotherUser ? "user-after" : host.deviceId;
                host.settings = isAnotherUser ? host.settings : onlyAStudy().put("rec_mask", "partial");
                harness.onMain(() -> {
                    controller.onDeviceIdChanged(isAnotherUser);
                    return null;
                });
            }
            rageClick("Order 12500", first, false);
            Assert.assertEquals(change.name(), Collections.singletonMap("type", "rage_click"), rageClick("Order 12500", first, true));
            rageClick("Begun later", System.currentTimeMillis(), false);
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
            Assert.assertEquals(change.name(), isNamed ? Collections.<Object>singletonList("Begun later") : Arrays.<Object>asList("Order 12500", "Begun later"), clicks());
            controller.shutdown(true);
            host.events.clear();
        }
    }

    /** The words a tap gives back are those its event has, also while it is only kept, and none when the recording shows none */
    @Test
    public void aTap_givesItsWordsBack() throws Exception {
        start(triggerSettings());
        tap("Pay now");
        tap("");
        Assert.assertEquals(Arrays.asList("Pay now", null), harness.activity.words);
        trigger();
        Assert.assertEquals(harness.activity.words, clicks());
    }

    /** A study that does not collect interactions records no tap, also not one that is kept for a trigger */
    @Test
    public void aStudyWithoutInteractions_recordsNoTap() throws Exception {
        for (boolean isKept : new boolean[] { false, true }) {
            JSONObject settings = onlyAStudy().put("rec", isKept);
            settings.getJSONObject("rec_st").put("ia", false);
            start(settings);
            tap("Pay now");
            Assert.assertEquals(Collections.emptyList(), clicks());
            controller.shutdown(true);
        }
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
        List<FakeHost.RecordedEvent> kept = host.eventsWithKey("[CLY]_action");
        Assert.assertTrue(kept.get(0).timestampMs < kept.get(1).timestampMs && kept.get(1).timestampMs <= triggered);

        harness.tap(second);
        Assert.assertEquals(Arrays.<Object>asList("First", "Second", "Second"), clicks());

        SessionReplayKeptChunks chunks = field("keptChunks");
        ReplayHarness.waitUntil("the recording ends", () -> harness.onMain(chunks::openCount) == 0);
        harness.tap(second);
        Assert.assertEquals(Arrays.<Object>asList("First", "Second", "Second"), clicks());
    }

    /** The taps of all the chunks a trigger takes are recorded together, so that the main thread writes them once and not one by one */
    @Test
    public void aTrigger_recordsTheKeptTapsTogether() throws Exception {
        start(triggerSettings());
        tap("First");
        tap("Second");
        // the same user goes on, and the chunk ends
        host.deviceId = "device-after";
        harness.onMain(() -> {
            controller.onDeviceIdChanged(false);
            return null;
        });
        tap("Third");
        trigger();
        Assert.assertEquals(Arrays.<Object>asList("First", "Second", "Third"), clicks());
        Assert.assertEquals("the start of the recording, then its taps", Arrays.asList(1, 3), host.eventCounts);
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

    /** A chunk takes fifty taps and rage clicks, and the next one takes them again. The words of a tap it does not take are still given back */
    @Test
    public void aChunk_takesFiftyClicks() throws Exception {
        start(ReplayHarness.studySettings());
        Button button = tap("Pay now");
        Assert.assertEquals("Pay now", harness.onMain(() -> {
            String words = null;
            for (int count = 0; count < 60; count++) {
                words = controller.onTap(button, new HashMap<>(), System.currentTimeMillis());
            }
            return words;
        }));
        rageClick("Pay now", System.currentTimeMillis(), false);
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

    /** What was tapped before the app key changed is not recorded for the other app: neither what a trigger takes at once nor what still waits */
    @Test
    public void anotherApp_getsNoTapsOfTheAppBefore() throws Exception {
        for (boolean isKept : new boolean[] { true, false }) {
            host.appKey = "app-before";
            start((isKept ? triggerSettings() : onlyAStudy()).put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")));
            tap("Other app", () -> {
                host.appKey = "app-after";
                if (isKept) {
                    controller.sendRecording("test");
                }
            });
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);
            Assert.assertEquals("kept: " + isKept, Collections.emptyList(), clicks());
            controller.shutdown(true);
        }
    }

    /** Who wants the tap on a screen that turns out to be hidden */
    private enum Wanted { BY_A_STUDY, BY_A_TRIGGER_AFTER_THE_NAME, BY_A_TRIGGER_BEFORE_THE_NAME }

    /**
     * While the project hides screens, a tap and a rage click wait as chunks do: one on a screen that turns out to be hidden goes
     * with what the recording showed of it, also when only the last tap of a rage click was there. The others are recorded with
     * their own time
     */
    @Test
    public void aTapOnAScreenThatTurnsOutToBeHidden_isNotRecorded() throws Exception {
        for (Wanted wanted : Wanted.values()) {
            harness.viewName = "Home";
            start((wanted == Wanted.BY_A_STUDY ? onlyAStudy() : triggerSettings()).put("rec_scr", new JSONArray("[{\"v\":\"Pin\",\"m\":\"all\"}]")));
            List<Object> recordedAtOnce = new ArrayList<>();
            tap("Open", () -> {
                controller.onRageClick(rageClickWith("Open fast"), System.currentTimeMillis(), false);
                recordedAtOnce.addAll(clicks());
            });
            Assert.assertEquals("they wait", Collections.emptyList(), recordedAtOnce);
            long tapped = System.currentTimeMillis();
            Thread.sleep(SessionReplayHiddenScreens.CHANGE_MS + 300);

            // drawn and tapped before the app names it
            tap("Digit 5", () -> {
                controller.onRageClick(rageClickWith("Open and digit 5"), tapped, false);
                if (wanted == Wanted.BY_A_TRIGGER_BEFORE_THE_NAME) {
                    controller.sendRecording("test");
                }
                harness.viewName = "Pin";
                controller.onViewStarted("Pin");
            });
            if (wanted == Wanted.BY_A_TRIGGER_AFTER_THE_NAME) {
                trigger();
            }
            List<?> waiting = field("waiting");
            ReplayHarness.waitUntil("nothing waits any more", () -> harness.onMain(waiting::isEmpty));
            Assert.assertEquals(wanted.name(), Arrays.<Object>asList("Open", "Open fast"), clicks());
            Assert.assertTrue(host.eventsWithKey("[CLY]_action").get(0).timestampMs <= tapped);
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

    /** A small clickable card without a look of its own: a title, an address, a masked text, a blocked one, and a field with typed text */
    @NonNull private LinearLayout card() throws Exception {
        return harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setLayoutParams(new FrameLayout.LayoutParams(400, 500));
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

    /** A text that stands in the middle of its height, where a tap on it is */
    @NonNull private TextView text(@NonNull String shown) {
        TextView made = new TextView(harness.activity);
        made.setGravity(Gravity.CENTER_VERTICAL);
        made.setText(shown);
        return made;
    }

    /** The words the recorder finds on a view of the screen, which it reads under the settings */
    @Nullable private String wordsOn(@NonNull View view, @NonNull JSONObject settings) throws Exception {
        return wordsOn(view, view, settings);
    }

    /** The same when the finger is on the middle of another view */
    @Nullable private String wordsOn(@NonNull View view, @NonNull View finger, @NonNull JSONObject settings) throws Exception {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.followTextSettings(SessionReplaySettings.resolve(settings, null, 0));
        return harness.onMain(() -> {
            recorder.captureFrame(Collections.singletonList(harness.activity.getWindow().getDecorView()), true, 1000L);
            int[] corner = new int[2];
            finger.getLocationOnScreen(corner);
            return recorder.wordsOn(view, Math.round((corner[0] + finger.getWidth() / 2f) / recorder.density), Math.round((corner[1] + finger.getHeight() / 2f) / recorder.density));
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
            return recorder.wordsOn(label, 0, 0);
        });
        Assert.assertEquals("Pay now", words);
        Assert.assertNull("a view the recording does not have", harness.onMain(() -> recorder.wordsOn(text("New"), 0, 0)));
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

    /**
     * A group that takes taps is a background when it covers half of the window, as one that closes the keyboard does: a tap has the
     * words of the text under the finger, and none beside it. A tap on a smaller one is on all that is in it, and one on a group
     * that takes no taps is on nothing in it
     */
    @Test
    public void aBackground_hasOnlyTheWordsUnderTheFinger() throws Exception {
        start(onlyAStudy());
        LinearLayout group = harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            for (View view : new View[] { text("Order shipped"), new View(harness.activity), text("Details") }) {
                made.addView(view, new LinearLayout.LayoutParams(400, 100));
            }
            return made;
        });
        String all = "Order shipped Details";
        int half = (harness.activity.getWindow().getDecorView().getHeight() + 1) / 2;
        Object[][] ways = { { true, half, Arrays.asList("Order shipped", null, "Details") }, { true, half - 1, Arrays.asList(all, all, all) }, { false, half, Arrays.asList(null, null, null) } };
        for (Object[] way : ways) {
            harness.onMain(() -> {
                group.setClickable((boolean) way[0]);
                group.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) way[1]));
                return null;
            });
            harness.show(group);
            SessionReplayRecorder recorder = field("recorder");
            ReplayHarness.waitUntil("the texts are read", () -> harness.onMain(() -> recorder.wordsOn(group.getChildAt(2), 0, 0)) != null);
            for (int index = 0; index < group.getChildCount(); index++) {
                harness.tap(group.getChildAt(index), group);
            }
            Assert.assertEquals("takes taps: " + way[0] + ", height: " + way[1], way[2], clicks());
            host.events.clear();
        }
    }

    /**
     * The text under the finger is as the recording shows it, and in a list the one that is scrolled there. One that is scrolled out
     * of the list is not under a finger beside the list
     */
    @Test
    public void theTextUnderTheFinger_isTheOneTheRecordingShowsThere() throws Exception {
        JSONObject settings = new JSONObject().put("rec_mask", "inputs");
        LinearLayout background = card();
        background.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        harness.show(background);
        List<String> words = new ArrayList<>();
        for (int index = 0; index < background.getChildCount(); index++) {
            words.add(wordsOn(background, background.getChildAt(index), settings));
        }
        Assert.assertEquals(Arrays.asList("Order shipped", "jane@example.com", null, null, null), words);

        View above = harness.onMain(() -> new View(harness.activity));
        ScrollView list = harness.onMain(() -> new ScrollView(harness.activity));
        LinearLayout screen = harness.onMain(() -> {
            LinearLayout rows = new LinearLayout(harness.activity);
            rows.setOrientation(LinearLayout.VERTICAL);
            for (int row = 0; row < 20; row++) {
                rows.addView(text("Row " + row), new LinearLayout.LayoutParams(400, 200));
            }
            list.addView(rows);
            list.setClickable(true);
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            made.setClickable(true);
            made.addView(above, new LinearLayout.LayoutParams(400, 200));
            made.addView(list, new LinearLayout.LayoutParams(400, 600));
            return made;
        });
        harness.show(screen);
        harness.onMain(() -> {
            list.scrollTo(0, 400);
            return null;
        });
        Assert.assertEquals("Row 3", wordsOn(list, settings));
        Assert.assertNull("Row 1 would be there", wordsOn(screen, above, settings));
    }

    @SuppressWarnings("unchecked") @NonNull private <T> T field(@NonNull String name) throws Exception {
        Field field = SessionReplayController.class.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(controller);
    }
}
