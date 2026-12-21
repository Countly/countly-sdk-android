package ly.count.android.sdk;

import android.app.Activity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

@RunWith(AndroidJUnit4.class)
public class scAP_AppPerfomanceMonit {
    CountlyStore countlyStore;

    Activity act;
    Activity act2;

    CountlyConfig createAPMConfig() {
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), TestUtils.commonAppKey, TestUtils.commonURL).setDeviceId(TestUtils.commonDeviceId).setLoggingEnabled(true));
        config.setRequiresConsent(true);
        config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.apm, Countly.CountlyFeatureNames.location });
        return config;
    }

    @Before
    public void setUp() {
        countlyStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        countlyStore.clear();
        //every test starts as a new process, whose app start nothing has recorded yet
        ModuleAPM.appStartRecordedInstances.clear();

        act = mock(TestUtils.Activity2.class);
        act2 = mock(TestUtils.Activity3.class);
    }

    @Test
    public void AP_200_notEnabledNothingWorking() {
        CountlyConfig config = createAPMConfig();
        config.apm.appStartTimestampOverride = 10_000L;

        Assert.assertEquals(0, countlyStore.getRequests().length);

        Countly countly = new Countly().init(config);

        //enter foreground
        countly.apm().setAppIsLoaded();
        countly.onStart(act);

        //go to background and back
        countly.onStop();
        countly.onStart(act2);

        //there is only the consent request
        String[] req = countlyStore.getRequests();
        Assert.assertEquals(1, req.length);
        Assert.assertTrue(TestUtils.getParamValueFromRequest(req[0], "consent").length() > 0);
    }

    @Test
    public void AP_201A_automaticAppStart() {
        AP_201_automaticAppStart_base(false);
    }

    @Test
    public void AP_201B_automaticAppStart() {
        AP_201_automaticAppStart_base(true);
    }

    public void AP_201_automaticAppStart_base(boolean sdkInitsBeforeFirstScreen) {
        CountlyConfig config = createAPMConfig();
        config.apm.appStartTimestampOverride = 10000L;
        config.apm.enableAppStartTimeTracking();

        if (!sdkInitsBeforeFirstScreen) {
            config.lifecycleObserver = () -> true;
        }

        Assert.assertEquals(0, countlyStore.getRequests().length);

        Countly countly = (new Countly()).init(config);
        String[] req;

        if (sdkInitsBeforeFirstScreen) {
            //enter foreground
            req = countlyStore.getRequests();
            Assert.assertEquals(1, req.length);
            Assert.assertTrue(TestUtils.getParamValueFromRequest(req[0], "consent").length() > 0);
            countly.onStart(act);
            req = countlyStore.getRequests();
        } else {
            req = countlyStore.getRequests();
        }

        //there is only the consent request
        Assert.assertEquals(2, req.length);
        Assert.assertTrue(TestUtils.getParamValueFromRequest(req[0], "consent").length() > 0);
        String apmContent = TestUtils.getParamValueFromRequest(req[1], "apm");
        Assert.assertTrue(apmContent.startsWith("%7B%22type%22%3A%22device%22%2C%22name%22%3A%22app_start%22%2C+%22apm_metrics%22%3A%7B%22duration%22%3A+"));
        Assert.assertTrue(apmContent.contains("%7D%2C+%22stz%22%3A+10000%2C+%22etz%22%3A"));

        //go to background and back
        countly.onStop();
        countly.onStart(act2);

        countly.apm().setAppIsLoaded();
        countly.apm().setAppIsLoaded();

        Assert.assertEquals(2, req.length);
    }

    /**
     * The app start belongs to the process: an instance initialised again after a halt does not record a second one.
     */
    @Test
    public void AP_207_appStart_aLaterInitDoesNotRecordAnother() {
        CountlyConfig config = createAPMConfig();
        config.apm.appStartTimestampOverride = System.currentTimeMillis() - 5_000;
        config.apm.enableAppStartTimeTracking();
        config.lifecycleObserver = () -> true;
        Countly countly = new Countly().init(config);
        Assert.assertEquals(1, apmRequests("app_start").size());

        countly.halt();
        CountlyConfig laterConfig = createAPMConfig();
        laterConfig.apm.appStartTimestampOverride = System.currentTimeMillis() - 5_000;
        laterConfig.apm.enableAppStartTimeTracking();
        laterConfig.lifecycleObserver = () -> true;
        Countly later = new Countly().init(laterConfig);
        later.onStart(act);

        Assert.assertEquals(0, apmRequests("app_start").size());
        later.halt();
    }

    /**
     * A first screen more than a minute after the process started means the system started the process in the
     * background, so no automatic app start is recorded. Within the minute, or with a start the app gave, it is.
     */
    @Test
    public void AP_208_appStart_processStartedInTheBackground() {
        long processStart = Countly.applicationStart;
        try {
            Countly.applicationStart = System.currentTimeMillis() - 75_000;
            CountlyConfig config = createAPMConfig();
            config.apm.enableAppStartTimeTracking();
            Countly countly = new Countly().init(config);
            countly.onStart(act);
            Assert.assertEquals(0, apmRequests("app_start").size());
            countly.halt();

            ModuleAPM.appStartRecordedInstances.clear();
            Countly.applicationStart = System.currentTimeMillis() - 5_000;
            countly = new Countly().init(config);
            countly.onStart(act);
            Assert.assertEquals(1, apmRequests("app_start").size());
            countly.halt();

            ModuleAPM.appStartRecordedInstances.clear();
            CountlyConfig overrideConfig = createAPMConfig();
            overrideConfig.apm.enableAppStartTimeTracking();
            overrideConfig.apm.setAppStartTimestampOverride(System.currentTimeMillis() - 75_000);
            countly = new Countly().init(overrideConfig);
            countly.onStart(act);
            Assert.assertEquals(1, apmRequests("app_start").size());
            countly.halt();
        } finally {
            Countly.applicationStart = processStart;
        }
    }

    /**
     * With two activities started before init, the app leaves the foreground with the stop of the second: the stop of
     * the first, while the app is still in front, records no foreground time.
     */
    @Test
    public void AP_209_foregroundTime_twoActivitiesStartedBeforeInit() {
        CountlyLifecycleDispatcher dispatcher = CountlyLifecycleDispatcher.getInstance();
        Assume.assumeTrue("the count is exact only when the provider registered the dispatcher", dispatcher.hasExactActivityCount());
        dispatcher.resetForTests();
        //the test runner reports the app as in the background, which would leave the started activities uncounted
        Countly.lifecycleStateOverrideForTests = null;
        Countly countly = null;
        try {
            dispatcher.onActivityStarted(act);
            dispatcher.onActivityStarted(act2);
            CountlyConfig config = createAPMConfig();
            config.setApplication(TestUtils.getApplication());
            config.apm.enableForegroundBackgroundTracking();
            countly = new Countly().init(config);
            Assert.assertEquals(2, countly.getActivityCount());

            dispatcher.onActivityStopped(act);
            Assert.assertEquals(0, apmRequests("app_in_foreground").size());

            dispatcher.onActivityStopped(act2);
            Assert.assertEquals(1, apmRequests("app_in_foreground").size());
        } finally {
            if (countly != null) {
                countly.halt();
            }
            dispatcher.resetForTests();
        }
    }

    /**
     * A trace name or a custom metric key with a quote or a backslash is escaped, so the server gets valid JSON with
     * the name and the key as the app gave them.
     */
    @Test
    public void AP_210_traceNamesAndMetricKeys_areEscaped() throws JSONException {
        Countly countly = new Countly().init(createAPMConfig());
        String traceName = "say \"hi\" \\ now";
        countly.apm().startTrace(traceName);
        Map<String, Integer> metrics = new HashMap<>();
        metrics.put("q\"k", 5);
        countly.apm().endTrace(traceName, metrics);
        countly.apm().recordNetworkTrace("/path\"x", 200, 10, 20, 1_000L, 2_000L);

        List<JSONObject> traces = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request != null && request.containsKey("apm")) {
                traces.add(new JSONObject(request.get("apm")));
            }
        }
        Assert.assertEquals(2, traces.size());
        Assert.assertEquals(traceName, traces.get(0).getString("name"));
        Assert.assertEquals(5, traces.get(0).getJSONObject("apm_metrics").getInt("q\"k"));
        Assert.assertEquals("/path\"x", traces.get(1).getString("name"));
        countly.halt();
    }

    /**
     * A network trace name keeps its slashes as they are in the request, as before trace names were escaped.
     */
    @Test
    public void AP_211_networkTraceName_slashesAreNotEscaped() {
        Countly countly = new Countly().init(createAPMConfig());
        countly.apm().recordNetworkTrace("/a/b", 200, 1, 1, 1_000L, 2_000L);

        String apm = null;
        for (String request : countlyStore.getRequests()) {
            if (request.contains("&apm=")) {
                apm = TestUtils.getParamValueFromRequest(request, "apm");
            }
        }
        Assert.assertNotNull(apm);
        Assert.assertTrue("raw apm: " + apm, apm.contains("%22%2Fa%2Fb%22"));
        countly.halt();
    }

    /**
     * An init in the foreground more than a minute after the SDK was loaded, as after a login screen, records the app
     * start as it did before the background cutoff.
     */
    @Test
    public void AP_212_appStart_lateInitInTheForeground() {
        long processStart = Countly.applicationStart;
        try {
            Countly.applicationStart = System.currentTimeMillis() - 75_000;
            CountlyConfig config = createAPMConfig();
            config.apm.enableAppStartTimeTracking();
            config.lifecycleObserver = () -> true;
            Countly countly = new Countly().init(config);
            Assert.assertEquals(1, apmRequests("app_start").size());
            countly.halt();
        } finally {
            Countly.applicationStart = processStart;
        }
    }

    /**
     * Init and the first activity start can both report that the app came to the foreground, in either order when
     * init runs off the main thread: foreground time starts once, no background time is sent for it, and the app
     * leaves the foreground with its last activity.
     */
    @Test
    public void AP_213_foregroundReportedTwice_countsOnce() {
        CountlyConfig config = createAPMConfig();
        config.apm.enableForegroundBackgroundTracking();
        config.lifecycleObserver = () -> true;
        Countly countly = new Countly().init(config);

        countly.moduleAPM.onActivityStarted(act, 1);
        countly.moduleAPM.initFinished(countly.config_);
        countly.onStop();

        Assert.assertEquals(0, apmRequests("app_in_background").size());
        Assert.assertEquals(1, apmRequests("app_in_foreground").size());
        countly.halt();
    }

    /**
     * An app that reports its activities with onStart and onStop itself gets its foreground and background time.
     */
    @Test
    public void AP_214_foregroundTime_manualLifecycle() {
        CountlyConfig config = createAPMConfig();
        config.apm.enableForegroundBackgroundTracking();
        Countly countly = new Countly().init(config);

        countly.onStart(act);
        countly.onStop();
        countly.onStart(act2);
        countly.onStop();

        Assert.assertEquals(2, apmRequests("app_in_foreground").size());
        Assert.assertEquals(1, apmRequests("app_in_background").size());
        countly.halt();
    }

    /**
     * Each instance records the app start for its own app: an instance initialised after another one recorded its app
     * start still records its own, and initialised again it does not record a second one.
     */
    @Test
    public void AP_215_appStart_eachInstanceRecordsItsOwn() {
        String name = "ap215_second_app";
        CountlyStore secondStore = new CountlyStore(TestUtils.getContext(), new ModuleLog(), false, CountlyStore.sanitizeNamespace(name));
        secondStore.clear();
        try {
            CountlyConfig config = createAPMConfig();
            config.apm.enableAppStartTimeTracking();
            config.lifecycleObserver = () -> true;
            Countly first = new Countly().init(config);
            Assert.assertEquals(1, apmRequests("app_start").size());

            Countly second = Countly.instance(name);
            second.init(secondAppConfig());
            Assert.assertEquals(1, apmRequests(secondStore, "app_start").size());

            second.halt();
            second.init(secondAppConfig());
            Assert.assertEquals(0, apmRequests(secondStore, "app_start").size());
            Assert.assertEquals(1, apmRequests("app_start").size());
            first.halt();
        } finally {
            Countly.removeInstance(name);
            secondStore.clear();
        }
    }

    /** A config for a second app, initialised in the foreground with app start tracking. */
    private static CountlyConfig secondAppConfig() {
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey_second_app", TestUtils.commonURL).setDeviceId("device_second_app").setLoggingEnabled(true);
        config.apm.enableAppStartTimeTracking();
        config.lifecycleObserver = () -> true;
        return config;
    }

    /** The queued APM requests whose trace has the given name. */
    private List<String> apmRequests(String traceName) {
        return apmRequests(countlyStore, traceName);
    }

    /** The APM requests queued in the given store whose trace has the given name. */
    private static List<String> apmRequests(CountlyStore store, String traceName) {
        List<String> found = new ArrayList<>();
        for (String request : store.getRequests()) {
            String apm = TestUtils.getParamValueFromRequest(request, "apm");
            if (apm != null && apm.contains("%22name%22%3A%22" + traceName + "%22")) {
                found.add(request);
            }
        }
        return found;
    }

    @Test
    public void AP_202_manualAppStartTrigger_notUsed() {
    }

    @Test
    public void AP_203_manualAppStartTrigger_correct() {
    }

    @Test
    public void AP_204_FBTrackingEnabled_working() {
    }

    @Test
    public void AP_205_AppStatOverride_automatic() {
    }

    @Test
    public void AP_206_AppStartOverride_manual() {
    }
}
