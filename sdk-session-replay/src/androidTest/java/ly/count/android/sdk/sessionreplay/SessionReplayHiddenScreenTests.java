package ly.count.android.sdk.sessionreplay;

import android.widget.Button;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.lang.reflect.Field;
import java.util.ArrayList;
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
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplayHiddenScreens.hiddenOn(rules, "Home"));
        Assert.assertEquals(SessionReplayHiddenScreens.TEXT, SessionReplayHiddenScreens.hiddenOn(rules, "AccountOrders"));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, SessionReplayHiddenScreens.hiddenOn(rules, "AccountCard"));
        Assert.assertEquals("a level this version does not know", SessionReplayHiddenScreens.ALL, SessionReplayHiddenScreens.hiddenOn(rules, "Pin"));
        Assert.assertEquals("a screen without a name", SessionReplayHiddenScreens.TEXT, SessionReplayHiddenScreens.hiddenOn(rules, ""));
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplayHiddenScreens.hiddenOn(SessionReplayHiddenScreens.rulesOf(null), ""));
        Assert.assertTrue(SessionReplayHiddenScreens.hideAsMuchAs(rules, rules));
        Assert.assertFalse(SessionReplayHiddenScreens.hideAsMuchAs(rules.subList(0, 1), rules));
    }

    @Test
    public void lessIsHiddenOnlyAMomentAfterTheScreenChanged() throws Exception {
        List<SessionReplayHiddenScreens.Rule> rules = SessionReplayHiddenScreens.rulesOf(new JSONArray(RULES));
        SessionReplayHiddenScreens screens = new SessionReplayHiddenScreens();
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, "Pin", 1000));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, "Home", 1100));
        Assert.assertEquals(SessionReplayHiddenScreens.ALL, screens.follow(rules, "Home", 2099));
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, screens.follow(rules, "Home", 2100));
    }

    /** A hidden screen is one box, also when it was drawn before the app named it, and touches on it are not recorded */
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
        Assert.assertFalse(recorded, recorded.contains("4242"));
        Assert.assertTrue("what came before stays", recorded.contains("Welcome home"));
        Assert.assertTrue("a box in its place", recorded.contains(", null, " + SessionReplayRecorder.FLAG_HIDDEN_SCREEN + "]"));
        Assert.assertTrue(host.eventsWithKey("[CLY]_action").isEmpty());

        show("Back home");
        name("Home");
        Thread.sleep(1600);
        Assert.assertTrue(recorded().contains("Back home"));
    }

    /** On a screen whose texts are hidden the layout stays, and a tap says no label */
    @Test
    public void aScreenWithHiddenTexts_keepsItsLayout() throws Exception {
        harness.viewName = "AccountOrders";
        Button order = show("Order 12500");
        controller = harness.start(host);
        Thread.sleep(600);
        harness.tap(order);
        ReplayHarness.waitUntil("the tap", () -> !host.eventsWithKey("[CLY]_action").isEmpty());
        Assert.assertNull(host.eventsWithKey("[CLY]_action").get(0).segmentation.get("txt"));
        String recorded = recorded();
        Assert.assertFalse(recorded.contains("12500"));
        Assert.assertTrue(recorded.contains("***** *****"));
    }

    /** Rules that arrive while recording drop what was read without them */
    @Test
    public void rulesThatArriveLater_dropWhatWasReadBefore() throws Exception {
        host.settings = ReplayHarness.studySettings();
        harness.viewName = "AccountOrders";
        show("Order 12500");
        controller = harness.start(host);
        Thread.sleep(600);
        Assert.assertTrue(recorded().contains("12500"));
        host.settings = ReplayHarness.studySettings().put("rec_scr", new JSONArray(RULES));
        controller.ensureCapture();
        harness.instrumentation.waitForIdleSync();
        Assert.assertFalse(recorded().contains("12500"));
    }
}
