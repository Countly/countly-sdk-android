package ly.count.android.sdk.sessionreplay;

import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What reads as an email, a card number, an IBAN or a phone number, in projects that hide it */
@RunWith(AndroidJUnit4.class)
public class SessionReplaySensitiveTextTests {
    private ReplayHarness harness;
    private final FakeHost host = new FakeHost();
    private SessionReplayController controller;

    @Before
    public void setUp() {
        harness = new ReplayHarness();
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.shutdown(true);
        }
        harness.finish();
        TestFiles.deleteRecursively(host.directory);
    }

    /** The same for texts of which only a part shows */
    @Test
    public void theSharedExamplesOfParts() throws Exception {
        JSONArray examples = TestFiles.examples("partial-texts.json", "texts");
        Assert.assertTrue(examples.length() > 10);
        for (int index = 0; index < examples.length(); index++) {
            JSONObject example = examples.getJSONObject(index);
            Assert.assertEquals(example.getString("start"), SessionReplaySensitiveTexts.partIn(example.getString("text"), false));
            Assert.assertEquals(example.getString("end"), SessionReplaySensitiveTexts.partIn(example.getString("text"), true));
        }
    }

    /** Only the start or the end of the texts shows, but of what the app marked, what is typed and what a rule hides */
    @Test
    public void aPartOfTheTexts_showsWhereTheProjectAsksForIt() throws Exception {
        CountlySessionReplay replay = CountlySessionReplay.sharedInstance();
        host.settings = ReplayHarness.studySettings().put("rec_mask", "partial");
        Button buy = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setAllCaps(false);
            made.setText("Continue to payment");
            return made;
        });
        LinearLayout screen = harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            TextView shown = text("Shown in whole");
            replay.showView(shown);
            TextView masked = text("Private words");
            replay.maskView(masked);
            EditText typed = new EditText(harness.activity);
            typed.setText("Typed words");
            EditText empty = new EditText(harness.activity);
            empty.setHint("Search the shop");
            for (android.view.View view : new android.view.View[] { text("Your order is on its way"), text("Balance 98765"), text("Write to jane@example.com"), shown, masked, typed, empty, buy }) {
                made.addView(view);
            }
            return made;
        });
        harness.show(screen);
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.followTextSettings(SessionReplaySettings.resolve(host.settings, false, 0));
        String shown = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 1).toString());
        for (String text : new String[] { "Your or*** ** ** *** ***", "Bala*** *****", "Write to [email]", "Shown in whole", "Sear** *** ****", "Conti*** ** *******" }) {
            Assert.assertTrue(text + " in " + shown, shown.contains(text));
        }
        for (String text : new String[] { "98765", "jane", "Private", "Typed" }) {
            Assert.assertFalse(shown, shown.contains(text));
        }

        host.settings.put("rec_part", "end");
        Assert.assertTrue("what showed before is dropped", recorder.followTextSettings(SessionReplaySettings.resolve(host.settings, false, 0)));
        String end = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 2).toString());
        Assert.assertTrue(end, end.contains("**** ***** ** ** its way") && end.contains("******* *****"));
        recorder.hides = SessionReplayHiddenScreens.TEXT;
        String ruled = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 3).toString());
        Assert.assertFalse(ruled, ruled.contains("way") || ruled.contains("whole"));

        host.settings.remove("rec_part");
        controller = harness.start(host);
        Thread.sleep(600);
        harness.tap(buy);
        ReplayHarness.waitUntil("the tap", () -> !host.eventsWithKey("[CLY]_action").isEmpty());
        Assert.assertEquals("Conti*** ** *******", host.eventsWithKey("[CLY]_action").get(0).segmentation.get("txt"));
    }

    /** The examples every SDK that records shares */
    @Test
    public void theSharedExamples() throws Exception {
        JSONArray examples = TestFiles.examples("sensitive-texts.json", "texts");
        Assert.assertTrue(examples.length() > 40);
        for (int index = 0; index < examples.length(); index++) {
            JSONObject example = examples.getJSONObject(index);
            Assert.assertEquals(example.getString("text"), example.getString("shown"), SessionReplaySensitiveTexts.hideIn(example.getString("text")));
        }
    }

    @NonNull private static List<Object> node(int id, int parent, String text) {
        return new ArrayList<>(Arrays.<Object>asList(id, parent, SessionReplayRecorder.KIND_TEXT, 0, 0, 10, 10, SessionReplayRecorder.NO_PAINT_STYLE, text, 0));
    }

    /** A row of texts, each this far from the one before */
    @NonNull private static List<List<Object>> row(int gap, @NonNull String... texts) {
        List<List<Object>> nodes = new ArrayList<>();
        for (String text : texts) {
            List<Object> node = node(nodes.size() + 1, 0, text);
            node.set(SessionReplayRecorder.NODE_LEFT, nodes.size() * (40 + gap));
            node.set(SessionReplayRecorder.NODE_LEFT + 2, 40);
            node.set(SessionReplayRecorder.NODE_LEFT + 3, 20);
            nodes.add(node);
        }
        return nodes;
    }

    @NonNull private static List<Object> textsAfterHiding(@NonNull List<List<Object>> scene) {
        return textsAfterHiding(scene, "", "");
    }

    @NonNull private static List<Object> textsAfterHiding(@NonNull List<List<Object>> scene, @NonNull String typed, @NonNull String hint) {
        SessionReplaySensitiveTexts sensitiveTexts = new SessionReplaySensitiveTexts();
        sensitiveTexts.begin();
        sensitiveTexts.noteTyped(typed, hint);
        sensitiveTexts.hideInScene(scene, false);
        List<Object> texts = new ArrayList<>();
        for (List<Object> node : scene) {
            texts.add(node.get(SessionReplayRecorder.NODE_TEXT));
        }
        return texts;
    }

    /** An app often shows what is typed a second time, also while it is typed */
    @Test
    public void aCopyOfWhatIsTyped_isHiddenWholeOrInParts_andNoOtherText() {
        List<List<Object>> card = new ArrayList<>();
        for (String text : new String[] { "Card 4111-1111-111", "1111", "Total 1111", "2026", "411111111112" }) {
            card.add(node(card.size() + 1, 0, text));
        }
        Assert.assertEquals(Arrays.asList("Card [card]", "[card]", "Total 1111", "2026", "411111111112"), textsAfterHiding(card, "41111111111", ""));
        List<List<Object>> email = new ArrayList<>(Arrays.asList(node(1, 0, "Hello Jan!"), node(2, 0, "January")));
        Assert.assertEquals(Arrays.asList("Hello [email]!", "January"), textsAfterHiding(email, "jan", "email"));
        List<List<Object>> amount = new ArrayList<>(Arrays.asList(node(1, 0, "Pay 12500 TL")));
        Assert.assertEquals(Arrays.asList("Pay 12500 TL"), textsAfterHiding(amount, "12500", ""));
    }


    @Test
    public void aCardInFourBoxes_isHiddenInAllOfThem_andATableIsNot() {
        List<List<Object>> card = row(30, "Card", "4111", "1111", "1111", "1111");
        Assert.assertEquals(Arrays.asList("Card", "[card]", null, null, null), textsAfterHiding(card));
        Assert.assertEquals(SessionReplayRecorder.FLAG_SENSITIVE, card.get(1).get(SessionReplayRecorder.NODE_FLAGS));
        Assert.assertEquals(Arrays.asList("4111", "1111", "1111", "1111"), textsAfterHiding(row(90, "4111", "1111", "1111", "1111")));
    }

    @Test
    public void theStartOfANumberThatWasCut_isHidden() {
        Assert.assertEquals(Collections.<Object>singletonList("Card\u2026"), textsAfterHiding(new ArrayList<>(Collections.singletonList(node(1, 0, "Card 4111 1111 11\u2026")))));
        Assert.assertEquals(Collections.<Object>singletonList("Order 12\u2026"), textsAfterHiding(new ArrayList<>(Collections.singletonList(node(1, 0, "Order 12\u2026")))));
        StringBuilder text = new StringBuilder();
        while (text.length() < SessionReplayRecorder.MAX_TEXT - 9) {
            text.append('a').append(text.length() % 10 == 9 ? " " : "a");
        }
        text.append(" 4111 1111 1111");
        String shown = (String) textsAfterHiding(new ArrayList<>(Collections.singletonList(node(1, 0, SessionReplayTexts.cutText(text))))).get(0);
        Assert.assertFalse(shown, shown.contains("4111"));
        Assert.assertTrue(shown.length() > 200);
    }

    /** What a recording and a tap say of a screen, by the privacy setting and by a rule of the screen */
    @Test
    public void aScreen_showsOnlyWhatItWas() throws Exception {
        List<JSONObject> ways = Arrays.asList(ReplayHarness.studySettings().put("rec_mask", "sensitive"),
            ReplayHarness.studySettings().put("rec_scr", new JSONArray("[{\"v\":\"Order*\",\"m\":\"sensitive\"}]")));
        for (JSONObject way : ways) {
            FakeHost started = new FakeHost();
            started.settings = way;
            harness.viewName = "OrderDone";
            Button call = harness.onMain(() -> {
                Button made = new Button(harness.activity);
                made.setAllCaps(false);
                made.setText("Call 0532 123 45 67");
                return made;
            });
            LinearLayout screen = harness.onMain(() -> {
                LinearLayout made = new LinearLayout(harness.activity);
                made.setOrientation(LinearLayout.VERTICAL);
                TextView sent = new TextView(harness.activity);
                sent.setText("Order 12500 was sent to jane@example.com");
                EditText field = new EditText(harness.activity);
                field.setHint("you@example.com");
                LinearLayout card = new LinearLayout(harness.activity);
                for (String part : new String[] { "4111", "1111", "1111", "1111" }) {
                    TextView box = new TextView(harness.activity);
                    box.setText(part);
                    box.setPadding(20, 10, 20, 10);
                    card.addView(box);
                }
                made.addView(sent);
                made.addView(card);
                made.addView(field);
                made.addView(call);
                return made;
            });
            harness.show(screen);
            SessionReplayRecorder recorder = new SessionReplayRecorder();
            recorder.followTextSettings(SessionReplaySettings.resolve(way, false, System.currentTimeMillis()));
            recorder.hides = SessionReplayHiddenScreens.hiddenOn(SessionReplaySettings.resolve(way, false, 0).hiddenScreens, Collections.singletonList("OrderDone"));
            String shown = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 1).toString());
            Assert.assertTrue(shown, shown.contains("Order 12500 was sent to [email]"));
            Assert.assertTrue(shown, shown.contains("Call [phone]"));
            Assert.assertTrue(shown, shown.contains("[card]"));
            Assert.assertFalse(shown, shown.contains("@") || shown.contains("1111"));

            controller = harness.start(started);
            Thread.sleep(600);
            harness.tap(call);
            ReplayHarness.waitUntil("the tap", () -> !started.eventsWithKey("[CLY]_action").isEmpty());
            Assert.assertEquals("Call [phone]", started.eventsWithKey("[CLY]_action").get(0).segmentation.get("txt"));
            controller.shutdown(true);
            TestFiles.deleteRecursively(started.directory);
        }
    }

    /** A text on a screen, and one inside a view on it */
    @NonNull private TextView text(@NonNull String shown) {
        TextView made = new TextView(harness.activity);
        made.setText(shown);
        return made;
    }

    /** Where every text is masked, a marked view shows its texts, but nothing a mask, a rule or the person typing hides */
    @Test
    public void aMarkedView_isShownWhereEveryTextIsMasked() throws Exception {
        CountlySessionReplay replay = CountlySessionReplay.sharedInstance();
        host.settings = ReplayHarness.studySettings().put("rec_mask", "strict");
        Button buy = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setAllCaps(false);
            made.setText("Buy now");
            return made;
        });
        LinearLayout prices = harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            made.addView(text("Our prices"));
            made.addView(text("Write to jane@example.com"));
            TextView masked = text("Secret one");
            replay.maskView(masked);
            replay.showView(masked);
            made.addView(masked);
            EditText typed = new EditText(harness.activity);
            typed.setText("Typed");
            made.addView(typed);
            made.addView(buy);
            replay.showView(made);
            return made;
        });
        LinearLayout screen = harness.onMain(() -> {
            LinearLayout made = new LinearLayout(harness.activity);
            made.setOrientation(LinearLayout.VERTICAL);
            made.addView(prices);
            made.addView(text("Balance 512"));
            LinearLayout hidden = new LinearLayout(harness.activity);
            TextView inside = text("Secret two");
            replay.showView(inside);
            hidden.addView(inside);
            replay.maskView(hidden);
            made.addView(hidden);
            return made;
        });
        harness.show(screen);
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.followTextSettings(SessionReplaySettings.resolve(host.settings, false, 0));
        String shown = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 1).toString());
        for (String text : new String[] { "Our prices", "Write to [email]", "Buy now" }) {
            Assert.assertTrue(shown, shown.contains(text));
        }
        for (String text : new String[] { "Secret", "Typed", "Balance", "jane" }) {
            Assert.assertFalse(shown, shown.contains(text));
        }

        recorder.hides = SessionReplayHiddenScreens.TEXT;
        String ruled = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 2).toString());
        Assert.assertFalse(ruled, ruled.contains("prices") || ruled.contains("Buy"));
        recorder.hides = SessionReplayHiddenScreens.NOTHING;
        replay.unshowView(prices);
        String again = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(screen.getRootView()), true, 3).toString());
        Assert.assertFalse(again, again.contains("prices") || again.contains("Buy"));
        replay.showView(prices);

        controller = harness.start(host);
        Thread.sleep(600);
        harness.tap(buy);
        ReplayHarness.waitUntil("the tap", () -> !host.eventsWithKey("[CLY]_action").isEmpty());
        Assert.assertEquals("Buy now", host.eventsWithKey("[CLY]_action").get(0).segmentation.get("txt"));
    }

    @Test
    public void hidingMoreFromNowOn_saysSo() throws Exception {
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        SessionReplaySettings open = new SessionReplaySettings();
        SessionReplaySettings sensitive = SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "sensitive"), false, 0);
        SessionReplaySettings strict = SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "strict"), false, 0);
        Assert.assertFalse(recorder.followTextSettings(open));
        Assert.assertTrue(recorder.followTextSettings(sensitive));
        Assert.assertFalse(recorder.followTextSettings(sensitive));
        Assert.assertTrue(recorder.followTextSettings(strict));
        Assert.assertFalse(recorder.followTextSettings(sensitive));
        Assert.assertEquals(SessionReplayHiddenScreens.SENSITIVE, recorder.hidesOfTexts());
        Assert.assertTrue("a developer who masks every text keeps it", SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "sensitive"), true, 0).maskAllText);
    }

    @Test
    public void aScreenWithoutAName_hidesOfTextsWhatTheRulesDo() throws Exception {
        List<SessionReplayHiddenScreens.Rule> rules = SessionReplayHiddenScreens.rulesOf(new JSONArray("[{\"v\":\"Help\",\"m\":\"sensitive\"}]"));
        Assert.assertEquals(SessionReplayHiddenScreens.SENSITIVE, SessionReplayHiddenScreens.hiddenOn(rules, Collections.emptyList()));
        Assert.assertEquals(SessionReplayHiddenScreens.SENSITIVE, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("Help")));
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("Home")));
    }
}
