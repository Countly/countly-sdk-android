package ly.count.android.sdk.sessionreplay;

import android.view.View;
import android.widget.Button;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.lang.reflect.Field;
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

/** The screens a project hides more of */
@RunWith(AndroidJUnit4.class)
public class SessionReplayHiddenScreenTests {
    private static final String RULES = "[{\"v\":\"Account*\",\"m\":\"text\"},{\"v\":\"AccountCard\",\"m\":\"all\"},{\"v\":\"Pin\",\"m\":\"a level to come\"}]";
    private ReplayHarness harness;
    private final FakeHost host = new FakeHost();
    private SessionReplayController controller;

    @Before
    public void setUp() throws Exception {
        harness = new ReplayHarness();
        host.settings = ReplayHarness.studySettings().put("rec_scr", new JSONArray(RULES));
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.shutdown(true);
        }
        harness.finish();
        TestFiles.deleteRecursively(host.directory);
    }

    @NonNull private Button show(@NonNull String text) throws Exception {
        Button button = harness.onMain(() -> {
            Button made = new Button(harness.activity);
            made.setAllCaps(false);
            made.setText(text);
            return made;
        });
        harness.show(button);
        return button;
    }

    /** The app names the screen shown */
    private void name(@NonNull String viewName) {
        harness.viewName = viewName;
        controller.onViewStarted(viewName);
        harness.instrumentation.waitForIdleSync();
    }

    @SuppressWarnings("unchecked") @NonNull private <T> T field(@NonNull Object owner, @NonNull String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(owner);
    }

    /** Everything recorded that is not sent yet: the chunks kept, those that wait to be sent, and the current one */
    @NonNull private String recorded() throws Exception {
        return harness.onMain(() -> {
            List<Object> shown = new ArrayList<>();
            for (SessionReplayChunk chunk : ((SessionReplayKeptChunks) field(controller, "keptChunks")).all()) {
                // a chunk that was sent holds its frames packed
                shown.add(chunk.frames != null ? chunk.frames : field(chunk, "packedData"));
                shown.add(chunk.overlay);
            }
            for (Object waiting : (List<?>) field(controller, "waiting")) {
                for (SessionReplayChunk chunk : (List<SessionReplayChunk>) field(waiting, "chunks")) {
                    shown.add(chunk.frames);
                }
            }
            SessionReplayOpenChunk current = field(controller, "currentChunk");
            shown.add(current.frames);
            shown.add(current.pointer);
            return shown.toString();
        });
    }

    @Test
    public void rules_theOneThatHidesTheMostHolds() throws Exception {
        List<SessionReplayHiddenScreens.Rule> rules = SessionReplayHiddenScreens.rulesOf(new JSONArray(RULES).put(5).put(new JSONObject()).put(new JSONObject().put("v", 7)));
        Assert.assertEquals(3, rules.size());
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("Home")));
        Assert.assertEquals(SessionReplayHiddenScreens.TEXT, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("AccountOrders")));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("AccountCard")));
        Assert.assertEquals("a level this version does not know", SessionReplayHiddenScreens.ALL, SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList("Pin")));
        Assert.assertEquals("a screen without a name", SessionReplayHiddenScreens.TEXT, SessionReplayHiddenScreens.hiddenOn(rules, Collections.emptyList()));
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplayHiddenScreens.hiddenOn(SessionReplayHiddenScreens.rulesOf(null), Collections.emptyList()));
        Assert.assertTrue(SessionReplayHiddenScreens.hideAsMuchAs(rules, rules));
        Assert.assertFalse(SessionReplayHiddenScreens.hideAsMuchAs(rules.subList(0, 1), rules));
    }

    /** The examples the server, the player and the other SDKs follow */
    @Test
    public void rulesNameScreens_asTheServerAndThePlayerReadThem() throws Exception {
        JSONArray screens = TestFiles.examples("screen-names.json", "screens");
        Assert.assertTrue(screens.length() > 0);
        for (int index = 0; index < screens.length(); index++) {
            JSONObject screen = screens.getJSONObject(index);
            Assert.assertEquals(screen.toString(), screen.getBoolean("holds"), SessionReplayRules.namesScreen(screen.getString("pattern"), screen.getString("name")));
        }
    }

    /** A name belongs to the window it was given on, for as long as that is there */
    @Test
    public void aWindowKeepsItsName_underOneWithANameOfItsOwn() throws Exception {
        View card = new View(host.context());
        View dialog = new View(host.context());
        List<View> roots = new ArrayList<>(Collections.singletonList(card));
        String[] name = { "Pin" };
        int[] count = { 1 };
        ScreenSource screens = new ScreenSource() {
            @NonNull @Override public List<View> windowRoots() {
                return roots;
            }

            @NonNull @Override public String currentViewName() {
                return name[0];
            }

            @NonNull @Override public String namedScreen() {
                return name[0];
            }

            @Override public int namedScreenCount() {
                return count[0];
            }
        };
        SessionReplayShownNames names = new SessionReplayShownNames();
        Assert.assertEquals(Collections.singletonList("Pin"), names.of(screens, 1000));

        // named a moment before it comes up
        name[0] = "Terms";
        count[0]++;
        Assert.assertEquals(Collections.singletonList("Terms"), names.of(screens, 5000));
        roots.add(dialog);
        Assert.assertEquals(Arrays.asList("Pin", "Terms"), names.of(screens, 5400));

        // closed right away: no new name is given
        roots.remove(dialog);
        Assert.assertEquals(Collections.singletonList("Pin"), names.of(screens, 5600));
        Assert.assertEquals(Collections.singletonList("Pin"), names.of(screens, 60000));

        name[0] = "Home";
        count[0]++;
        Assert.assertEquals(Collections.singletonList("Home"), names.of(screens, 61000));
        // a window of its own that nobody named
        roots.add(new View(host.context()));
        Assert.assertEquals(Collections.singletonList("Home"), names.of(screens, 70000));
        roots.clear();
        Assert.assertEquals(Collections.singletonList("Home"), names.of(screens, 71000));
    }

    @Test
    public void lessIsHiddenOnlyAMomentAfterTheScreenChanged() throws Exception {
        List<SessionReplayHiddenScreens.Rule> rules = SessionReplayHiddenScreens.rulesOf(new JSONArray(RULES));
        SessionReplayHiddenScreens screens = new SessionReplayHiddenScreens();
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, Collections.singletonList("Pin"), 1000));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, Collections.singletonList("Home"), 1100));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, Collections.singletonList("Home"), 2099));
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, screens.follow(rules, Collections.singletonList("Home"), 2100));
    }

    /** A hidden screen is one box, also when it was drawn before the app named it, and no rage click is asked for on it */
    @Test
    public void aScreenThatIsNotRecorded_leavesNothingOfWhatItShows() throws Exception {
        show("Welcome home");
        controller = harness.start(host);
        Thread.sleep(1600);
        Button card = show("Card 4242");
        Thread.sleep(500);
        Assert.assertTrue("drawn under the name of the screen before", recorded().contains("Card 4242"));

        name("Pin");
        harness.tap(card);
        Thread.sleep(600);
        String recorded = recorded();
        Assert.assertFalse(recorded, recorded.contains("Card 4242"));
        Assert.assertTrue("what came before stays", recorded.contains("Welcome home"));
        Assert.assertTrue("a box in its place", recorded.contains(", null, " + SessionReplayRecorder.FLAG_HIDDEN_SCREEN + "]"));
        Assert.assertEquals(Arrays.asList(false, false), harness.activity.tapsAskedFor);

        show("Back home");
        name("Home");
        Thread.sleep(1600);
        Assert.assertTrue(recorded().contains("Back home"));
    }

    /** On a screen whose texts are hidden the layout stays, and rage clicks are asked for */
    @Test
    public void aScreenWithHiddenTexts_keepsItsLayout() throws Exception {
        harness.viewName = "AccountOrders";
        Button order = show("Order 12500");
        controller = harness.start(host);
        Thread.sleep(600);
        harness.tap(order);
        Assert.assertEquals(Arrays.asList(true, true), harness.activity.tapsAskedFor);
        String recorded = recorded();
        Assert.assertFalse(recorded.contains("Order 12500"));
        Assert.assertTrue(recorded.contains("***** *****"));
    }

    /** While no masking level is named texts show, but for what is sensitive in them */
    @Test
    public void withoutAMaskingLevel_onlyWhatIsSensitiveIsHidden() throws Exception {
        host.settings = ReplayHarness.studySettings();
        host.settings.remove("rec_mask");
        show("Order 12500 for jane@example.com");
        controller = harness.start(host);
        Thread.sleep(600);
        String recorded = recorded();
        Assert.assertTrue(recorded, recorded.contains("Order 12500 for [email]"));
        Assert.assertFalse(recorded, recorded.contains("jane"));
    }

    /** At the level that hides every text, that of a view the app shows is not hidden */
    @Test
    public void atTheStrictLevel_everyTextIsHidden_butWhatTheAppShows() throws Exception {
        host.settings = ReplayHarness.studySettings().put("rec_mask", "strict");
        Button button = show("Order 12500");
        controller = harness.start(host);
        Thread.sleep(600);
        String recorded = recorded();
        Assert.assertFalse(recorded, recorded.contains("Order 12500"));
        Assert.assertTrue(recorded, recorded.contains("***** *****"));

        harness.onMain(() -> {
            CountlySessionReplay.sharedInstance().showView(button);
            return null;
        });
        Thread.sleep(600);
        Assert.assertTrue(recorded().contains("Order 12500"));
    }

    /** What a recording made with settings of the server tells of what it hides */
    @NonNull private static String toldHiding(@NonNull JSONObject settings) throws Exception {
        JSONObject told = SessionReplaySettings.resolve(settings, null, 1).told(0).getJSONObject("values");
        return told.get("rec_mask") + " " + told.get("rec_part") + " " + told.get("rec_scr");
    }

    /** What is hidden is told in the words of the server, also for a level this version does not know */
    @Test
    public void whatIsHidden_isToldInTheWordsOfTheServer() throws Exception {
        for (String level : new String[] { "inputs", "sensitive", "strict", "a level to come" }) {
            Assert.assertEquals((level.contains(" ") ? "strict" : level) + " start []", toldHiding(new JSONObject().put("rec_mask", level)));
        }
        JSONObject partial = new JSONObject().put("rec_mask", "partial").put("rec_part", "end").put("rec_scr", new JSONArray(RULES));
        JSONArray rules = new JSONArray("[{\"v\":\"Account*\",\"m\":\"text\"},{\"v\":\"AccountCard\",\"m\":\"all\"},{\"v\":\"Pin\",\"m\":\"all\"}]");
        Assert.assertEquals("partial end " + rules, toldHiding(partial));
    }

    /** The masking levels the open recordings tell the server, each with the seconds before a trigger: the triggered one, then the one of the study */
    @NonNull private List<String> toldLevels() throws Exception {
        return harness.onMain(() -> {
            SessionReplayRecording triggered = ((SessionReplayKeptChunks) field(controller, "keptChunks")).openRecordings().get(0);
            SessionReplayRecording study = field(controller, "studyRecording");
            List<String> levels = new ArrayList<>();
            for (SessionReplayRecording recording : Arrays.asList(triggered, study)) {
                JSONObject told = recording.settings.getJSONObject("values");
                levels.add(told.get("rec_mask") + " " + told.get("rec_w"));
            }
            return levels;
        });
    }

    /** A recording tells the settings it started with, and those that hide more once they do, as what it held until then is dropped */
    @Test
    public void aRecording_tellsWhatItHides() throws Exception {
        host.settings = ReplayHarness.studySettings();
        show("Order 12500");
        controller = harness.start(host);
        Assert.assertNotNull(harness.onMain(() -> controller.sendRecording("reason")));
        Assert.assertEquals(Arrays.asList("inputs 40", "inputs 40"), toldLevels());

        String[][] steps = { { "inputs", "20", "inputs 40" }, { "sensitive", "30", "sensitive 30" }, { "inputs", "20", "sensitive 30" } };
        for (String[] step : steps) {
            host.settings = ReplayHarness.studySettings().put("rec_mask", step[0]).put("rec_w", Integer.parseInt(step[1]));
            controller.ensureCapture();
            harness.instrumentation.waitForIdleSync();
            Assert.assertEquals("the settings are " + step[0] + " and " + step[1], Arrays.asList(step[2], step[2]), toldLevels());
        }
    }

    /** Rules that arrive while recording drop what was read without them */
    @Test
    public void rulesThatArriveLater_dropWhatWasReadBefore() throws Exception {
        host.settings = ReplayHarness.studySettings();
        harness.viewName = "AccountOrders";
        show("Order 12500");
        controller = harness.start(host);
        Thread.sleep(600);
        Assert.assertTrue(recorded().contains("Order 12500"));
        host.settings = ReplayHarness.studySettings().put("rec_scr", new JSONArray(RULES));
        controller.ensureCapture();
        harness.instrumentation.waitForIdleSync();
        Assert.assertFalse(recorded().contains("Order 12500"));
    }
}
