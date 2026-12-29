package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import ly.count.android.sdk.sessionreplay.SessionReplayConfig.MaskingLevel;
import ly.count.android.sdk.sessionreplay.SessionReplayConfig.ShownPart;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

/** The options an app gives: which are in force, and which values are not valid */
@RunWith(AndroidJUnit4.class)
public class SessionReplayConfigTests {
    /** Every setting in force, by the key the server has for it */
    @NonNull private static Map<String, Object> inForce(@Nullable JSONObject server, @NonNull SessionReplayConfig config) {
        SessionReplaySettings settings = SessionReplaySettings.resolve(server, config.options, 0);
        List<String> screens = new ArrayList<>();
        for (SessionReplayHiddenScreens.Rule rule : settings.hiddenScreens) {
            screens.add(rule.pattern + " " + rule.hides);
        }
        Map<String, Object> values = new TreeMap<>();
        values.put("rec", settings.enabled);
        values.put("rec_mask", settings.hidesEverywhere());
        values.put("rec_part", settings.showsEnd ? "end" : "start");
        values.put("rec_scr", screens);
        values.put("rec_sr", settings.sampleRate);
        values.put("rec_w", settings.window);
        values.put("rec_a", settings.after);
        values.put("rec_md", settings.maxDuration);
        values.put("rec_mb", settings.maxBytes);
        values.put("rec_pd", settings.maxPerDay);
        values.put("rec_tcf", settings.crashFatal);
        values.put("rec_tcn", settings.crashNonfatal);
        values.put("rec_te", settings.events.toString());
        values.put("rec_tv", settings.views.toString());
        return values;
    }

    /**
     * Fails unless an option is in force while the server does not set the same, the setting of the server is once it does, and
     * every other setting stays as it is by default.
     *
     * @param config the config with the option
     * @param key the key the server has for it
     * @param byTheApp what is in force with the option
     * @param setting what the server sets
     * @param byTheServer what is in force then
     */
    private static void assertOption(@NonNull SessionReplayConfig config, @NonNull String key, @NonNull Object byTheApp, @NonNull Object setting, @NonNull Object byTheServer) throws Exception {
        Map<String, Object> expected = inForce(null, new SessionReplayConfig());
        Assert.assertNotEquals("the option changes something", byTheApp, expected.put(key, byTheApp));
        Assert.assertEquals("no settings of the server", expected, inForce(null, config));
        Assert.assertEquals("none for it", expected, inForce(new JSONObject().put("rec_r", new JSONObject()), config));
        Assert.assertNotEquals("the server changes something", byTheServer, expected.put(key, byTheServer));
        Assert.assertEquals("one for it", expected, inForce(new JSONObject().put(key, setting), config));
        Assert.assertEquals(Collections.emptyList(), config.warnings);
    }

    @NonNull private static JSONArray list(@NonNull String json) throws Exception {
        return new JSONArray(json);
    }

    /** Each option holds until the server sets the same, whatever that is */
    @Test
    public void eachOption_isInForceUntilTheServerSetsTheSame() throws Exception {
        assertOption(new SessionReplayConfig().enableRecording(), "rec", true, false, false);
        assertOption(new SessionReplayConfig().setMaskingLevel(MaskingLevel.INPUTS), "rec_mask", SessionReplayHiddenScreens.NOTHING, "strict", SessionReplayHiddenScreens.TEXT);
        assertOption(new SessionReplayConfig().setMaskingLevel(MaskingLevel.PARTIAL), "rec_mask", SessionReplayHiddenScreens.PART, "inputs", SessionReplayHiddenScreens.NOTHING);
        assertOption(new SessionReplayConfig().setShownPart(ShownPart.END), "rec_part", "end", "start", "start");
        assertOption(new SessionReplayConfig().maskScreen("Account*", MaskingLevel.STRICT).blockScreen("Pin"), "rec_scr", Arrays.asList("Account* 3", "Pin 4"), list("[{\"v\":\"Help\",\"m\":\"sensitive\"}]"), Collections.singletonList("Help 1"));
        assertOption(new SessionReplayConfig().setSampleRate(0.25), "rec_sr", 0.25, 0.5, 0.5);
        assertOption(new SessionReplayConfig().setSecondsBeforeTrigger(20), "rec_w", 20L, 30, 30L);
        assertOption(new SessionReplayConfig().setSecondsAfterTrigger(5), "rec_a", 5L, 0, 0L);
        assertOption(new SessionReplayConfig().setMaxDuration(60), "rec_md", 60L, 120, 120L);
        assertOption(new SessionReplayConfig().setMaxBytes(500_000), "rec_mb", 500_000L, 1_000_000, 1_000_000L);
        assertOption(new SessionReplayConfig().setMaxPerDay(3), "rec_pd", 3L, 4, 4L);
        assertOption(new SessionReplayConfig().setTriggerCrashes(false, true), "rec_tcf", false, true, true);
        assertOption(new SessionReplayConfig().setTriggerCrashes(true, false), "rec_tcn", false, true, true);
        assertOption(new SessionReplayConfig().setTriggerEvents(Arrays.asList("buy", "pay")), "rec_te", "[\"buy\",\"pay\"]", list("[\"sell\"]"), "[\"sell\"]");
        assertOption(new SessionReplayConfig().setTriggerViews(Collections.singletonList("Cart")), "rec_tv", "[\"Cart\"]", list("[]"), "[]");
    }

    /** Every level hides on all screens what it says, and on one screen too, where a level that is missing hides all of it */
    @Test
    public void theMaskingLevels_hideWhatTheySay() {
        for (MaskingLevel level : MaskingLevel.values()) {
            Assert.assertEquals(level.name(), level.ordinal(), inForce(null, new SessionReplayConfig().setMaskingLevel(level)).get("rec_mask"));
        }
        SessionReplayConfig config = new SessionReplayConfig().maskScreen("Order*", MaskingLevel.SENSITIVE).maskScreen("OrderList", MaskingLevel.PARTIAL).maskScreen("OrderCard", MaskingLevel.STRICT)
            .maskScreen("OrderPin", null);
        List<SessionReplayHiddenScreens.Rule> rules = SessionReplaySettings.resolve(null, config.options, 0).hiddenScreens;
        List<Integer> hides = new ArrayList<>();
        for (String screen : new String[] { "Home", "OrderDone", "OrderList", "OrderCard", "OrderPin" }) {
            hides.add(SessionReplayHiddenScreens.hiddenOn(rules, Collections.singletonList(screen)));
        }
        Assert.assertEquals(Arrays.asList(0, 1, 2, 3, 4), hides);
        Assert.assertEquals("the level that is missing", 1, config.warnings.size());
    }

    /** A masking level of the server this version does not know hides every text, whatever the app asked for */
    @Test
    public void aLevelOfTheServerThatIsNotKnown_hidesMoreThanTheOption() throws Exception {
        SessionReplayConfig config = new SessionReplayConfig().setMaskingLevel(MaskingLevel.INPUTS);
        Assert.assertEquals(SessionReplayHiddenScreens.TEXT, inForce(new JSONObject().put("rec_mask", "a level to come"), config).get("rec_mask"));
    }

    /** A value of the server that is not valid counts as missing, so the option stays in force */
    @Test
    public void aValueOfTheServerThatIsNotValid_leavesTheOption() throws Exception {
        SessionReplayConfig config = new SessionReplayConfig().enableRecording().setMaskingLevel(MaskingLevel.INPUTS).setShownPart(ShownPart.END).blockScreen("Card").setSampleRate(0.5).setSecondsBeforeTrigger(20)
            .setTriggerCrashes(false, false).setTriggerEvents(Collections.singletonList("pay"));
        JSONObject server = new JSONObject().put("rec", "no").put("rec_mask", 5).put("rec_part", "middle").put("rec_scr", "Pin").put("rec_sr", "all").put("rec_w", "many").put("rec_tcf", "yes").put("rec_te", "buy");
        Assert.assertEquals(inForce(null, config), inForce(server, config));
    }

    /** A value that is not valid leaves the one before, with one warning */
    @Test
    public void aValueThatIsNotValid_leavesTheOneBefore() {
        SessionReplayConfig config = new SessionReplayConfig().enableRecording().setMaskingLevel(MaskingLevel.STRICT).setShownPart(ShownPart.END).maskScreen("Account", MaskingLevel.STRICT).setSampleRate(0.5)
            .setSecondsBeforeTrigger(20).setSecondsAfterTrigger(5).setMaxDuration(60).setMaxBytes(500_000).setMaxPerDay(3).setTriggerCrashes(true, false)
            .setTriggerEvents(Collections.singletonList("buy")).setTriggerViews(Collections.singletonList("Cart"));
        String before = config.options.toString();
        List<Runnable> calls = Arrays.asList(() -> config.setMaskingLevel(null), () -> config.setShownPart(null), () -> config.maskScreen(null, MaskingLevel.STRICT), () -> config.maskScreen("", MaskingLevel.STRICT),
            () -> config.maskScreen("Pin", MaskingLevel.INPUTS), () -> config.blockScreen(null), () -> config.blockScreen(""),
            () -> config.setSampleRate(Double.NaN), () -> config.setSampleRate(-0.01), () -> config.setSampleRate(1.01), () -> config.setSampleRate(Double.POSITIVE_INFINITY),
            () -> config.setSecondsBeforeTrigger(4), () -> config.setSecondsBeforeTrigger(601), () -> config.setSecondsAfterTrigger(-1), () -> config.setSecondsAfterTrigger(601),
            () -> config.setMaxDuration(9), () -> config.setMaxDuration(3601), () -> config.setMaxBytes(99_999), () -> config.setMaxBytes(50_000_001), () -> config.setMaxPerDay(0), () -> config.setMaxPerDay(1001),
            () -> config.setTriggerEvents(null), () -> config.setTriggerViews(null));
        for (int index = 0; index < calls.size(); index++) {
            calls.get(index).run();
            Assert.assertEquals("one warning for each: " + config.warnings, index + 1, config.warnings.size());
            Assert.assertEquals(config.warnings.get(index), before, config.options.toString());
        }
    }

    /** The first and the last number of each range are valid */
    @Test
    public void theEdgesOfTheRanges_areValid() {
        SessionReplayConfig least = new SessionReplayConfig().setSampleRate(0).setSecondsBeforeTrigger(5).setSecondsAfterTrigger(0).setMaxDuration(10).setMaxBytes(100_000).setMaxPerDay(1);
        SessionReplayConfig most = new SessionReplayConfig().setSampleRate(1).setSecondsBeforeTrigger(600).setSecondsAfterTrigger(600).setMaxDuration(3600).setMaxBytes(50_000_000).setMaxPerDay(1000);
        Assert.assertEquals(6, least.options.length());
        Assert.assertEquals(6, most.options.length());
        Assert.assertEquals(Collections.emptyList(), least.warnings);
        Assert.assertEquals(Collections.emptyList(), most.warnings);
    }

    /** Names that are empty or no names are left out of a list, with one warning, and a list replaces the one before */
    @Test
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public void aListOfNames_isTakenWithoutTheEmptyOnes() {
        SessionReplayConfig config = new SessionReplayConfig().setTriggerEvents(Arrays.asList("buy", null, "", "pay")).setTriggerViews((List) Arrays.asList(5, "Cart"));
        Assert.assertEquals(2, config.warnings.size());
        Assert.assertEquals("[\"buy\",\"pay\"]", inForce(null, config).get("rec_te"));
        Assert.assertEquals("[\"Cart\"]", inForce(null, config).get("rec_tv"));
        Assert.assertEquals("[]", inForce(null, config.setTriggerEvents(Collections.emptyList())).get("rec_te"));
    }

    /** As many screens can be named as the server can name */
    @Test
    public void theFiftyFirstScreen_isLeftOut() {
        SessionReplayConfig config = new SessionReplayConfig();
        for (int count = 1; count <= 51; count++) {
            config.blockScreen("Screen" + count);
        }
        Assert.assertEquals(50, ((List<?>) inForce(null, config).get("rec_scr")).size());
        Assert.assertEquals(1, config.warnings.size());
        Assert.assertTrue(config.warnings.get(0), config.warnings.get(0).contains("Screen51"));
    }

    /** What is set on a config later does not change the copy that Session Replay uses */
    @Test
    public void aCopy_isNotChangedByLaterCalls() {
        SessionReplayConfig config = new SessionReplayConfig().blockScreen("Pin").setSampleRate(5);
        SessionReplayConfig copy = config.copy();
        config.enableRecording().blockScreen("Card").setSampleRate(7);
        Assert.assertEquals("{\"rec_scr\":[{\"v\":\"Pin\",\"m\":\"all\"}]}", copy.options.toString());
        Assert.assertEquals(1, copy.warnings.size());
    }

    /** Fails unless a recording tells exactly these settings, given in the order they are told in */
    private static void assertTold(@NonNull String expected, @Nullable JSONObject server, @NonNull SessionReplayConfig config, long at) throws Exception {
        Assert.assertEquals(new JSONObject(expected).toString(), SessionReplaySettings.resolve(server, config.options, 0).told(at).toString());
    }

    /** A recording tells every setting in force, wherever it is from, the share in percent, and when the server gave its settings */
    @Test
    public void everySettingInForce_isTold() throws Exception {
        assertTold("{\"values\":{\"rec\":false,\"rec_mask\":\"sensitive\",\"rec_part\":\"start\",\"rec_scr\":[],\"rec_sr\":100,\"rec_w\":40,\"rec_a\":10,\"rec_md\":300,\"rec_mb\":2000000,\"rec_pd\":10,"
            + "\"rec_tcf\":true,\"rec_tcn\":true,\"rec_te\":[],\"rec_tv\":[]}}", null, new SessionReplayConfig(), 0);

        SessionReplayConfig config = new SessionReplayConfig().enableRecording().setMaskingLevel(MaskingLevel.PARTIAL).setShownPart(ShownPart.END).maskScreen("Account*", MaskingLevel.STRICT).blockScreen("Pin")
            .setSampleRate(0.995).setSecondsBeforeTrigger(20).setSecondsAfterTrigger(5).setMaxDuration(60).setMaxBytes(500_000).setMaxPerDay(3).setTriggerCrashes(true, false)
            .setTriggerEvents(Arrays.asList("buy", "pay")).setTriggerViews(Collections.singletonList("Cart"));
        assertTold("{\"values\":{\"rec\":true,\"rec_mask\":\"partial\",\"rec_part\":\"end\",\"rec_scr\":[{\"v\":\"Account*\",\"m\":\"text\"},{\"v\":\"Pin\",\"m\":\"all\"}],\"rec_sr\":99.5,\"rec_w\":20,\"rec_a\":5,\"rec_md\":60,\"rec_mb\":500000,\"rec_pd\":3,"
            + "\"rec_tcf\":true,\"rec_tcn\":false,\"rec_te\":[\"buy\",\"pay\"],\"rec_tv\":[\"Cart\"]}}", null, config, 0);

        JSONObject server = new JSONObject("{\"rec_mask\":\"inputs\",\"rec_sr\":0.5,\"rec_w\":30,\"rec_te\":[{\"key\":\"sell\",\"sg\":{\"amount\":1}},7,\"sold\"]}");
        assertTold("{\"at\":1681808287464,\"values\":{\"rec\":true,\"rec_mask\":\"inputs\",\"rec_part\":\"end\",\"rec_scr\":[{\"v\":\"Account*\",\"m\":\"text\"},{\"v\":\"Pin\",\"m\":\"all\"}],\"rec_sr\":50,\"rec_w\":30,\"rec_a\":5,\"rec_md\":60,\"rec_mb\":500000,\"rec_pd\":3,"
            + "\"rec_tcf\":true,\"rec_tcn\":false,\"rec_te\":[\"sell\",\"sold\"],\"rec_tv\":[\"Cart\"]}}", server, config, 1681808287464L);
    }

    /** The server takes lists of fifty names of 256 characters, and no settings at all with a longer one */
    @Test
    public void longLists_areToldAsFarAsTheServerTakesThem() throws Exception {
        StringBuilder name = new StringBuilder();
        for (int length = 0; length < 255; length++) {
            name.append('a');
        }
        List<String> names = new ArrayList<>(Collections.nCopies(60, name + "\uD83D\uDE00 and more"));
        SessionReplayConfig config = new SessionReplayConfig().setTriggerEvents(names).setTriggerViews(names).blockScreen(names.get(0));
        JSONObject told = SessionReplaySettings.resolve(null, config.options, 0).told(0).getJSONObject("values");
        for (String key : new String[] { "rec_te", "rec_tv" }) {
            Assert.assertEquals(50, told.getJSONArray(key).length());
            Assert.assertEquals(name.toString(), told.getJSONArray(key).getString(49));
        }
        Assert.assertEquals(name.toString(), told.getJSONArray("rec_scr").getJSONObject(0).getString("v"));
        Assert.assertEquals("all of them are in force", 60, SessionReplaySettings.resolve(null, config.options, 0).events.length());
    }

    /** An app that turns recording on is recorded until the server turns it off, and again when the server says nothing of it any more */
    @Test
    public void recordingTurnedOnByTheApp_followsTheServer() throws Exception {
        ReplayHarness harness = new ReplayHarness();
        FakeHost host = new FakeHost();
        harness.options = new SessionReplayConfig().enableRecording().options;
        SessionReplayController controller = harness.start(host);
        try {
            Assert.assertTrue("before the server answered", harness.onMain(controller::isCapturing));
            for (JSONObject settings : new JSONObject[] { new JSONObject().put("rec", false), new JSONObject().put("rec_w", 20) }) {
                host.settings = settings;
                harness.onMain(() -> {
                    controller.ensureCapture();
                    return null;
                });
                Assert.assertEquals(settings.toString(), !settings.has("rec"), harness.onMain(controller::isCapturing));
            }
        } finally {
            controller.shutdown(true);
            harness.finish();
            TestFiles.deleteRecursively(host.directory);
        }
    }
}
