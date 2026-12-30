package ly.count.android.sdk;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiStatus;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ModuleAgentsTests {
    private static final String TEST_LAB_SETTING = "firebase.test.lab";
    private static final String TAP_SERVICE = "ly.count.android.sdk.test/ly.count.android.sdk.AgentTapService";

    private ActivityScenario<TouchActivity> scenario;
    private CapturingIRG irg;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
        Countly.sharedInstance().halt();
        irg = new CapturingIRG(null);
        waitForNoStartedActivity();
    }

    @After
    public void tearDown() throws IOException {
        if (scenario != null) {
            scenario.close();
            scenario = null;
        }
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();
        shell("settings delete system " + TEST_LAB_SETTING);
    }

    /** An activity with one view that fills it, for touches */
    public static class TouchActivity extends Activity {
        @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            setContentView(new View(this));
        }
    }

    /** Answers the behavior settings fetch with the given settings and records every immediate request */
    private static class CapturingIRG implements ImmediateRequestGenerator {
        final List<String> requests = new CopyOnWriteArrayList<>();
        @Nullable final String behaviorSettings;

        CapturingIRG(@Nullable String behaviorSettings) {
            this.behaviorSettings = behaviorSettings;
        }

        @Override public ImmediateRequestI CreateImmediateRequestMaker() {
            return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                requests.add(requestData);
                JSONObject answer = null;
                if (behaviorSettings != null && requestData.contains("method=sc")) {
                    try {
                        answer = new JSONObject(behaviorSettings);
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                }
                callback.callback(answer);
            };
        }

        @Override public ImmediateRequestI CreatePreflightRequestMaker() {
            return CreateImmediateRequestMaker();
        }

        /**
         * @param marker a part of the request
         * @return how many requests had it
         */
        int count(@NonNull String marker) {
            int n = 0;
            for (String request : requests) {
                if (request.contains(marker)) {
                    n++;
                }
            }
            return n;
        }
    }

    /**
     * A probe that answers as given
     *
     * @param testLab answer for Firebase Test Lab
     * @param harness answer for Test Harness Mode
     * @param monkey answer for the monkey
     * @return the probe
     */
    private static ModuleAgents.TestDeviceProbe probe(final boolean testLab, final boolean harness, final boolean monkey) {
        return new ModuleAgents.TestDeviceProbe() {
            @Override public boolean isFirebaseTestLab(@NonNull android.content.Context context) {
                return testLab;
            }

            @Override public boolean isTestHarness() {
                return harness;
            }

            @Override public boolean isMonkey() {
                return monkey;
            }
        };
    }

    /**
     * The base config with manual sessions, a probe that finds a normal device, and the capturing request generator
     *
     * @return the config
     */
    private CountlyConfig config() {
        CountlyConfig config = TestUtils.createBaseConfig().enableManualSessionControl();
        config.agentTestDeviceProbe = probe(false, false, false);
        config.immediateRequestGenerator = irg;
        return config;
    }

    /**
     * @param settings the inner "c" object of a behavior settings answer
     * @return the whole answer
     */
    private static String behaviorSettings(@NonNull String settings) {
        return "{\"v\":1,\"t\":1700000000000,\"c\":" + settings + "}";
    }

    /**
     * The "_agent" metric of every queued request, null for a request without one
     *
     * @return one entry per queued request
     * @throws JSONException when a request's metrics are not JSON
     */
    private static List<String> agentMetrics() throws JSONException {
        List<String> values = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            String metrics = request.get("metrics");
            values.add(metrics == null ? null : new JSONObject(metrics).optString(ModuleAgents.METRIC_KEY, null));
        }
        return values;
    }

    /**
     * The metrics of the queued request that has the given parameter
     *
     * @param param a parameter of the request, such as "begin_session"
     * @return its metrics, null when it has none
     * @throws JSONException when the metrics are not JSON
     */
    @Nullable
    private static JSONObject metricsOf(@NonNull String param) throws JSONException {
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey(param)) {
                String metrics = request.get("metrics");
                return metrics == null ? null : new JSONObject(metrics);
            }
        }
        Assert.fail("no queued request has [" + param + "]");
        return null;
    }

    /**
     * Begins a session, records an event and sends it, so that the queue holds a begin_session and an events request
     *
     * @param countly the instance
     */
    private static void sessionAndEvent(@NonNull Countly countly) {
        countly.sessions().beginSession();
        countly.events().recordEvent("agent_test_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
    }

    /**
     * Runs a shell command as the shell user and waits for it to finish. The connection leaves accessibility services
     * running, which a plain one would stop.
     *
     * @param command the command
     * @return what it printed
     * @throws IOException when its output can not be read
     */
    private static String shell(@NonNull String command) throws IOException {
        UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        ParcelFileDescriptor out = automation.executeShellCommand(command);
        StringBuilder printed = new StringBuilder();
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(out)) {
            byte[] buffer = new byte[1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                printed.append(new String(buffer, 0, read));
            }
        }
        return printed.toString();
    }

    /**
     * Launches the touch activity and waits until its window has the focus, so that injected touches reach it
     *
     * @return the activity
     */
    private TouchActivity launchActivity() {
        scenario = ActivityScenario.launch(new Intent(TestUtils.getContext(), TouchActivity.class));
        AtomicReference<TouchActivity> shown = new AtomicReference<>();
        scenario.onActivity(shown::set);
        long until = SystemClock.uptimeMillis() + 5000;
        while (!hasFocus(shown.get()) && SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(50);
        }
        Assert.assertTrue("the touch activity never got the focus", hasFocus(shown.get()));
        return shown.get();
    }

    /**
     * @param activity the activity
     * @return whether its window has the focus, read on the main thread
     */
    private static boolean hasFocus(@NonNull Activity activity) {
        AtomicReference<Boolean> focused = new AtomicReference<>(false);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> focused.set(activity.hasWindowFocus()));
        return focused.get();
    }

    /**
     * @param activity the activity
     * @return the middle of its window on the screen, in pixels
     */
    private static float[] middleOf(@NonNull Activity activity) {
        AtomicReference<float[]> middle = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View decor = activity.getWindow().getDecorView();
            int[] at = new int[2];
            decor.getLocationOnScreen(at);
            middle.set(new float[] { at[0] + decor.getWidth() / 2f, at[1] + decor.getHeight() / 2f });
        });
        return middle.get();
    }

    /**
     * Injects a tap through the instrumentation, the path test frameworks use
     *
     * @param activity the activity to tap
     */
    private static void instrumentationTap(@NonNull Activity activity) {
        float[] at = middleOf(activity);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, at[0], at[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, at[0], at[1], 0);
        instrumentation.sendPointerSync(down);
        instrumentation.sendPointerSync(up);
        down.recycle();
        up.recycle();
        instrumentation.waitForIdleSync();
    }

    /**
     * Builds a touch event as a given input device would send it
     *
     * @param action the action
     * @param deviceId the device, -1 for none
     * @param source the source, such as touchscreen or mouse
     * @param toolType the tool, such as finger or stylus
     * @param flags the event flags
     * @return the event
     */
    private static MotionEvent touch(int action, int deviceId, int source, int toolType, int flags) {
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0;
        properties.toolType = toolType;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = 100;
        coords.y = 100;
        coords.pressure = 1;
        coords.size = 1;
        long now = SystemClock.uptimeMillis();
        return MotionEvent.obtain(now, now, action, 1, new MotionEvent.PointerProperties[] { properties }, new MotionEvent.PointerCoords[] { coords }, 0, 0, 1, 1, deviceId, 0, source, flags);
    }

    /**
     * @return the id of an input device with a touchscreen, or 1 when the device has none
     */
    private static int touchscreenDeviceId() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                return id;
            }
        }
        return 1;
    }

    /**
     * Hands a touch to the activity's window, as the platform does with a touch from that device
     *
     * @param activity the activity
     * @param event the touch
     */
    private static void dispatchToWindow(@NonNull Activity activity, @NonNull MotionEvent event) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> activity.getWindow().getCallback().dispatchTouchEvent(event));
        event.recycle();
    }

    /**
     * With nothing to report, the requests are as they were: no "_agent" anywhere, and no "metrics" added to requests
     * that had none.
     */
    @Test
    public void normalDevice_requestsCarryNoAgentMetric() throws JSONException {
        Countly countly = new Countly().init(config());
        sessionAndEvent(countly);
        countly.sessions().endSession();

        Assert.assertNull(countly.moduleAgents.agentMetric());
        Map<String, String>[] rq = TestUtils.getCurrentRQ();
        Assert.assertEquals(3, rq.length);
        Assert.assertTrue(rq[0].containsKey("begin_session"));
        Assert.assertFalse(new JSONObject(rq[0].get("metrics")).has(ModuleAgents.METRIC_KEY));
        Assert.assertFalse(rq[1].containsKey("metrics"));
        Assert.assertFalse(rq[2].containsKey("metrics"));
    }

    /**
     * On a test device, for each way the platform tells it, every queued request carries "th": merged into the session
     * start's metrics, and as the only metric of the others.
     */
    @Test
    public void testDevice_everySource_everyRequestCarriesTh() throws JSONException {
        ModuleAgents.TestDeviceProbe[] probes = { probe(true, false, false), probe(false, true, false), probe(false, false, true) };
        for (ModuleAgents.TestDeviceProbe probe : probes) {
            TestUtils.getCountlyStore().clear();
            CountlyConfig config = config();
            config.agentTestDeviceProbe = probe;
            Countly countly = new Countly().init(config);
            sessionAndEvent(countly);

            JSONObject begin = metricsOf("begin_session");
            Assert.assertEquals("th", begin.getString(ModuleAgents.METRIC_KEY));
            Assert.assertEquals("Android", begin.getString("_os"));
            JSONObject events = metricsOf("events");
            Assert.assertEquals(1, events.length());
            Assert.assertEquals("th", events.getString(ModuleAgents.METRIC_KEY));
            countly.halt();
        }
    }

    /**
     * The Firebase Test Lab setting, written as Test Lab writes it, is readable by the app and makes it a test device
     */
    @Test
    public void testDevice_realTestLabSetting() throws IOException, JSONException {
        shell("settings put system " + TEST_LAB_SETTING + " true");
        CountlyConfig config = config();
        config.agentTestDeviceProbe = null;
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();

        Assert.assertTrue(countly.moduleAgents.testDevice);
        Assert.assertEquals("th", metricsOf("begin_session").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * Without the setting, the platform's own answers make no test device of the emulator
     */
    @Test
    public void testDevice_platformProbe_normalEmulator() throws IOException {
        shell("settings delete system " + TEST_LAB_SETTING);
        CountlyConfig config = config();
        config.agentTestDeviceProbe = null;
        Countly countly = new Countly().init(config);

        Assert.assertFalse(countly.moduleAgents.testDevice);
        Assert.assertNull(countly.moduleAgents.agentMetric());
    }

    /**
     * The app's label: commas and control characters become single spaces, the label is trimmed and cut to the value
     * size limit, null clears it, and it comes after the device's tokens.
     */
    @Test
    public void setAgent_label() throws JSONException {
        CountlyConfig config = config();
        config.sdkInternalLimits.setMaxValueSize(16);
        Countly countly = new Countly().init(config);

        countly.agents().setAgent("  shop,agent\n\tv2 ");
        Assert.assertEquals("d:shop agent v2", countly.moduleAgents.agentMetric());

        countly.agents().setAgent("a-very-long-agent-name");
        Assert.assertEquals("d:a-very-long-agen", countly.moduleAgents.agentMetric());

        countly.agents().setAgent(null);
        Assert.assertNull(countly.moduleAgents.agentMetric());

        countly.halt();
        TestUtils.getCountlyStore().clear();
        CountlyConfig onTestDevice = config();
        onTestDevice.agentTestDeviceProbe = probe(false, false, true);
        countly = new Countly().init(onTestDevice);
        countly.agents().setAgent("buyer");
        countly.sessions().beginSession();
        Assert.assertEquals("th,d:buyer", metricsOf("begin_session").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * An empty label and one that cleans to nothing change nothing, and each is counted as an ignored value, "w700". A
     * valid label and null, which clears it, are not counted.
     */
    @Test
    public void setAgent_emptyLabel_ignoredAndCounted() {
        Countly countly = new Countly().init(config());
        HealthCheckCounter counter = countly.moduleHealthCheck.hCounter;
        int before = logCode(counter, "w700");

        countly.agents().setAgent("shop");
        countly.agents().setAgent("");
        Assert.assertEquals("d:shop", countly.moduleAgents.agentMetric());
        Assert.assertEquals(before + 1, logCode(counter, "w700"));

        countly.agents().setAgent(",,\n ");
        Assert.assertEquals("d:shop", countly.moduleAgents.agentMetric());
        Assert.assertEquals(before + 2, logCode(counter, "w700"));

        countly.agents().setAgent(null);
        Assert.assertNull(countly.moduleAgents.agentMetric());
        Assert.assertEquals(before + 2, logCode(counter, "w700"));
    }

    /**
     * @param counter the health check counter
     * @param code the log code
     * @return how often the counter counted it
     */
    private static int logCode(@NonNull HealthCheckCounter counter, @NonNull String code) {
        synchronized (counter) {
            Integer count = counter.logCodes.get(code);
            return count == null ? 0 : count;
        }
    }

    /**
     * The agents interface is null before init, like every other interface
     */
    @Test
    public void agents_beforeInit_null() {
        Assert.assertNull(new Countly().agents());
    }

    /**
     * agent signals off in the config sends nothing, and the server's "ags" wins over the config in both directions
     */
    @Test
    public void agentSignals_configAndServerSetting() throws JSONException {
        CountlyConfig off = config();
        off.agentTestDeviceProbe = probe(true, false, false);
        off.agents.setAgentSignals(false);
        Countly countly = new Countly().init(off);
        sessionAndEvent(countly);
        Assert.assertNull(metricsOf("begin_session").optString(ModuleAgents.METRIC_KEY, null));
        Assert.assertNull(metricsOf("events"));
        countly.halt();

        TestUtils.getCountlyStore().clear();
        irg = new CapturingIRG(behaviorSettings("{\"ags\":true}"));
        CountlyConfig offButServerOn = config();
        offButServerOn.agentTestDeviceProbe = probe(true, false, false);
        offButServerOn.agents.setAgentSignals(false);
        countly = new Countly().init(offButServerOn);
        countly.sessions().beginSession();
        Assert.assertEquals("th", metricsOf("begin_session").getString(ModuleAgents.METRIC_KEY));
        countly.halt();

        TestUtils.getCountlyStore().clear();
        irg = new CapturingIRG(behaviorSettings("{\"ags\":false}"));
        CountlyConfig onButServerOff = config();
        onButServerOff.agentTestDeviceProbe = probe(true, false, false);
        countly = new Countly().init(onButServerOff);
        countly.sessions().beginSession();
        Assert.assertEquals(1, irg.count("method=sc"));
        Assert.assertNull(metricsOf("begin_session").optString(ModuleAgents.METRIC_KEY, null));
    }

    /**
     * Behavior settings of the wrong type are ignored, so the developer's values stay
     */
    @Test
    public void behaviorSettings_wrongTypes_ignored() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true).setAgentBehavior(true);
        config.setSDKBehaviorSettings(behaviorSettings("{\"ags\":\"false\",\"iga\":0,\"agb\":\"no\"}"));
        config.disableSDKBehaviorSettingsUpdates();
        Countly countly = new Countly().init(config);

        Assert.assertTrue(countly.moduleConfiguration.getAgentSignalsEnabled());
        Assert.assertTrue(countly.moduleConfiguration.getIgnoreAgentsEnabled());
        Assert.assertTrue(countly.moduleConfiguration.getAgentBehaviorEnabled());
    }

    /**
     * With consent required, "_agent" goes out only with the "metrics" consent
     */
    @Test
    public void metricsConsent_required() throws JSONException {
        CountlyConfig config = config();
        config.agentTestDeviceProbe = probe(true, false, false);
        config.setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessions, Countly.CountlyFeatureNames.events });
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();
        Assert.assertNull(metricsOf("begin_session").optString(ModuleAgents.METRIC_KEY, null));
        Assert.assertNull(metricsOf("consent"));

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.metrics });
        countly.events().recordEvent("after_metrics_consent");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        Assert.assertEquals("th", metricsOf("events").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * Ignoring agents on a test device queues nothing at all, sends no health check and downloads no remote config,
     * while the behavior settings are still fetched
     */
    @Test
    public void ignoreAgents_testDevice_nothingSent() {
        CountlyConfig config = config();
        config.agentTestDeviceProbe = probe(false, true, false);
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        sessionAndEvent(countly);
        countly.userProfile().setProperty("name", "x");
        countly.userProfile().save();
        final RequestResult[] rcResult = { null };
        countly.remoteConfig().downloadAllKeys((result, error, full, values) -> rcResult[0] = result);

        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
        Assert.assertEquals(1, irg.count("method=sc"));
        Assert.assertEquals(0, irg.count("&hc="));
        Assert.assertEquals(0, irg.count("method=rc"));
        Assert.assertEquals(RequestResult.Error, rcResult[0]);
    }

    /**
     * Positive control of the test above: on a normal device with agents ignored, everything is sent
     */
    @Test
    public void ignoreAgents_normalDevice_everythingSent() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        sessionAndEvent(countly);
        countly.remoteConfig().downloadAllKeys(null);

        Assert.assertEquals(2, TestUtils.getCurrentRQ().length);
        Assert.assertEquals(1, irg.count("&hc="));
        Assert.assertEquals(1, irg.count("method=rc"));
    }

    /**
     * The server's "iga" turns ignoring on over the config
     */
    @Test
    public void ignoreAgents_serverSetting() {
        irg = new CapturingIRG(behaviorSettings("{\"iga\":true}"));
        CountlyConfig config = config();
        config.agentTestDeviceProbe = probe(true, false, false);
        Countly countly = new Countly().init(config);
        sessionAndEvent(countly);

        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
    }

    /**
     * With agents ignored, the requests queued before the app's verdict stay, the ones after it are not queued, and
     * clearing the verdict queues again
     */
    @Test
    public void ignoreAgents_labelSetLater() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();
        Assert.assertEquals(1, requestsWith("begin_session").size());

        countly.agents().setAgent("agent");
        countly.events().recordEvent("dropped");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        for (Map<String, String> events : requestsWith("events")) {
            Assert.assertFalse(events.get("events").contains("\"dropped\""));
        }

        countly.agents().setAgent(null);
        countly.events().recordEvent("kept");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        List<Map<String, String>> events = requestsWith("events");
        Assert.assertTrue(events.get(events.size() - 1).get("events").contains("\"kept\""));
        Assert.assertEquals(1, requestsWith("begin_session").size());
    }

    /**
     * A device ID change keeps what the device and the app said
     */
    @Test
    public void deviceIdChange_keepsEvidence() throws JSONException {
        CountlyConfig config = config();
        config.agentTestDeviceProbe = probe(true, false, false);
        Countly countly = new Countly().init(config);
        countly.agents().setAgent("agent");
        countly.deviceId().changeWithoutMerge("android_agent_other");
        countly.sessions().beginSession();

        Assert.assertEquals("th,d:agent", metricsOf("begin_session").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * Without the option the windows are left alone, and an injected touch reports nothing
     */
    @Test
    public void inputWatch_offByDefault() {
        Countly countly = new Countly().init(config());
        TouchActivity activity = launchActivity();

        Assert.assertFalse(activity.getWindow().getCallback() instanceof WindowTouchCallback);
        instrumentationTap(activity);
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
        Assert.assertNull(countly.moduleAgents.agentMetric());
    }

    /**
     * A touch injected through the instrumentation, as test frameworks inject them, adds "ij"
     */
    @Test
    public void inputWatch_instrumentationTouch_ij() throws JSONException {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();

        Assert.assertTrue(activity.getWindow().getCallback() instanceof WindowTouchCallback);
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
        instrumentationTap(activity);
        Assert.assertTrue(countly.moduleAgents.injectedTouch.get());
        countly.sessions().beginSession();
        Assert.assertEquals("ij", metricsOf("begin_session").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * A tap from the shell's "input" command, the path of adb driven agents and screen mirroring tools, adds "ij"
     */
    @Test
    public void inputWatch_shellInputTap_ij() throws IOException {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        float[] at = middleOf(activity);

        shell("input tap " + (int) at[0] + " " + (int) at[1]);
        long until = SystemClock.uptimeMillis() + 5000;
        while (!countly.moduleAgents.injectedTouch.get() && SystemClock.uptimeMillis() < until) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
        Assert.assertTrue(countly.moduleAgents.injectedTouch.get());
    }

    /**
     * Input that people make never adds "ij": a finger, a stylus and a mouse with their input device, a touch an
     * accessibility service made, a key from the soft keyboard and a game controller's stick. A touch without a device
     * and without the accessibility flag, handed over the same way, does.
     */
    @Test
    public void inputWatch_peoplesInput_noIj() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        int hardware = touchscreenDeviceId();

        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, hardware, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER, 0));
        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, hardware, InputDevice.SOURCE_STYLUS, MotionEvent.TOOL_TYPE_STYLUS, 0));
        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, hardware, InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_MOUSE, 0));
        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, hardware, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER, ModuleAgents.FLAG_IS_ACCESSIBILITY_EVENT));
        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, KeyCharacterMap.VIRTUAL_KEYBOARD, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_UNKNOWN, ModuleAgents.FLAG_IS_ACCESSIBILITY_EVENT));
        dispatchToWindow(activity, touch(MotionEvent.ACTION_MOVE, KeyCharacterMap.VIRTUAL_KEYBOARD, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER, 0));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Window.Callback callback = activity.getWindow().getCallback();
            long now = SystemClock.uptimeMillis();
            callback.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD));
            MotionEvent stick = touch(MotionEvent.ACTION_MOVE, KeyCharacterMap.VIRTUAL_KEYBOARD, InputDevice.SOURCE_JOYSTICK, MotionEvent.TOOL_TYPE_UNKNOWN, 0);
            callback.dispatchGenericMotionEvent(stick);
            stick.recycle();
        });
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());

        dispatchToWindow(activity, touch(MotionEvent.ACTION_DOWN, KeyCharacterMap.VIRTUAL_KEYBOARD, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER, 0));
        Assert.assertTrue(countly.moduleAgents.injectedTouch.get());
    }

    /**
     * A tap that a real accessibility service makes, as switch and voice access services do, adds no "ij", although the
     * platform gives it no input device
     */
    @Test
    public void inputWatch_accessibilityServiceTap_noIj() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        List<int[]> seen = new CopyOnWriteArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> alsoWatch(activity.getWindow(), event -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                seen.add(new int[] { event.getDeviceId(), event.getFlags() });
            }
        }));

        String before = shell("settings get secure enabled_accessibility_services").trim();
        try {
            shell("settings put secure enabled_accessibility_services " + TAP_SERVICE);
            shell("settings put secure accessibility_enabled 1");
            long until = SystemClock.uptimeMillis() + 10_000;
            while (AgentTapService.running == null && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(100);
            }
            Assert.assertNotNull("the test accessibility service did not start", AgentTapService.running);
            float[] at = middleOf(activity);
            Assert.assertTrue(AgentTapService.running.tap(at[0], at[1]));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        } finally {
            shell("null".equals(before) || before.isEmpty() ? "settings delete secure enabled_accessibility_services" : "settings put secure enabled_accessibility_services " + before);
        }

        Assert.assertEquals(1, seen.size());
        Assert.assertTrue("the platform gives an accessibility tap no input device", seen.get(0)[0] < 0);
        Assert.assertNotEquals(0, seen.get(0)[1] & ModuleAgents.FLAG_IS_ACCESSIBILITY_EVENT);
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
    }

    /**
     * Removing the "clicks" consent stops the watch and withdraws "ij"; giving it again watches again, and only a new
     * injected touch brings "ij" back
     */
    @Test
    public void inputWatch_clicksConsent() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        config.setRequiresConsent(true).giveAllConsents();
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        instrumentationTap(activity);
        Assert.assertEquals("ij", countly.moduleAgents.agentMetric());

        countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        Assert.assertNull(countly.moduleAgents.agentMetric());
        instrumentationTap(activity);
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertNull(countly.moduleAgents.agentMetric());
        instrumentationTap(activity);
        Assert.assertEquals("ij", countly.moduleAgents.agentMetric());
    }

    /**
     * The server's "agb" turns the watch on over the config
     */
    @Test
    public void inputWatch_serverSetting() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        irg = new CapturingIRG(behaviorSettings("{\"agb\":true}"));
        Countly countly = new Countly().init(config());
        TouchActivity activity = launchActivity();
        instrumentationTap(activity);

        Assert.assertTrue(countly.moduleAgents.injectedTouch.get());
    }

    /**
     * "ij" holds for the visit: the session's end carries it, and once the app is in the background it no longer counts
     */
    @Test
    public void inputWatch_visitEnds() throws JSONException {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        countly.sessions().beginSession();
        instrumentationTap(activity);
        countly.sessions().endSession();
        Assert.assertEquals("ij", metricsOf("end_session").getString(ModuleAgents.METRIC_KEY));

        scenario.close();
        scenario = null;
        long until = SystemClock.uptimeMillis() + 5000;
        while (CountlyLifecycleDispatcher.getInstance().getStartedActivityCount() > 0 && SystemClock.uptimeMillis() < until) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            SystemClock.sleep(50);
        }
        Assert.assertEquals("the test runner's own activity is still started", 0, CountlyLifecycleDispatcher.getInstance().getStartedActivityCount());
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
        Assert.assertNull(countly.moduleAgents.agentMetric());
    }

    /**
     * After a halt the first run counts no touch of a window it still follows, and the next run's watch works
     */
    @Test
    public void inputWatch_haltThenInit() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig first = config();
        first.agents.setAgentBehavior(true);
        Countly firstRun = new Countly().init(first);
        TouchActivity activity = launchActivity();
        Assert.assertTrue(activity.getWindow().getCallback() instanceof WindowTouchCallback);
        ModuleAgents firstAgents = firstRun.moduleAgents;
        firstRun.halt();

        CountlyConfig second = config();
        second.agents.setAgentBehavior(true);
        Countly secondRun = new Countly().init(second);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        instrumentationTap(activity);
        Assert.assertTrue(secondRun.moduleAgents.injectedTouch.get());
        Assert.assertFalse(firstAgents.injectedTouch.get());
    }

    /**
     * Below Android 12 the platform does not mark injected touches, so the windows are left alone
     */
    @Test
    public void inputWatch_belowAndroid12_notInstalled() {
        Assume.assumeTrue(Build.VERSION.SDK_INT < ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        Assert.assertFalse(activity.getWindow().getCallback() instanceof WindowTouchCallback);

        List<Integer> devices = new CopyOnWriteArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> alsoWatch(activity.getWindow(), event -> devices.add(event.getDeviceId())));
        instrumentationTap(activity);
        Assert.assertEquals(2, devices.size());
        Assert.assertTrue("an injected touch keeps the device id it was built with below Android 12", devices.get(0) >= 0);
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
    }

    /**
     * Puts another listener in front of a window's callback
     *
     * @param window the window
     * @param listener gets the touches first
     */
    private static void alsoWatch(@NonNull Window window, @NonNull WindowTouchCallback.TouchListener listener) {
        window.setCallback(new WindowTouchCallback(window.getCallback(), listener));
    }

    /**
     * The queued requests that have the given parameter
     *
     * @param param a parameter, such as "events"
     * @return those requests, in queue order
     */
    private static List<Map<String, String>> requestsWith(@NonNull String param) {
        List<Map<String, String>> found = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey(param)) {
                found.add(request);
            }
        }
        return found;
    }

    /**
     * The "_agent" metric of the queued events request that holds the given event
     *
     * @param eventKey the event's key
     * @return the metric, null when that request has none
     * @throws JSONException when the metrics are not JSON
     */
    @Nullable
    private static String agentOfEvent(@NonNull String eventKey) throws JSONException {
        for (Map<String, String> request : requestsWith("events")) {
            if (request.get("events").contains("\"" + eventKey + "\"")) {
                String metrics = request.get("metrics");
                return metrics == null ? null : new JSONObject(metrics).optString(ModuleAgents.METRIC_KEY, null);
            }
        }
        Assert.fail("no queued request holds the event [" + eventKey + "]");
        return null;
    }

    /**
     * A visit that the app labels midway, with agents ignored: the device ID merge, the consent change and the end of
     * the session that started before are still queued, anything else is not
     */
    @Test
    public void ignoreAgents_flaggedMidVisit_keepsIdentityConsentAndSessionEnd() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        config.setRequiresConsent(true).giveAllConsents();
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();
        Assert.assertEquals(1, requestsWith("begin_session").size());
        int consentRequests = requestsWith("consent").size();

        countly.agents().setAgent("agent");
        countly.deviceId().changeWithMerge("android_agent_merged");
        countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.attribution });
        countly.events().recordEvent("dropped_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        countly.sessions().endSession();

        Assert.assertEquals(1, requestsWith("old_device_id").size());
        Assert.assertEquals(consentRequests + 1, requestsWith("consent").size());
        Assert.assertEquals(1, requestsWith("end_session").size());
        for (Map<String, String> events : requestsWith("events")) {
            Assert.assertFalse(events.get("events").contains("dropped_event"));
        }
    }

    /**
     * With agents ignored on a test device, a session never reaches the queue, so neither does its end
     */
    @Test
    public void ignoreAgents_sessionStartedWhileIgnored_endNotQueued() {
        CountlyConfig config = config();
        config.agentTestDeviceProbe = probe(true, false, false);
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();
        countly.sessions().endSession();

        Assert.assertEquals(0, TestUtils.getCurrentRQ().length);
    }

    /**
     * With agents ignored, nothing of a session that began under the app's label is sent once the label is cleared: the
     * server would count its duration or its end as a new session. The next session is sent again.
     */
    @Test
    public void ignoreAgents_sessionStartedWhileIgnored_labelCleared_restNotQueued() throws InterruptedException {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.agents().setAgent("agent");
        countly.sessions().beginSession();
        countly.agents().setAgent(null);
        Thread.sleep(1100);
        countly.sessions().updateSession();
        countly.sessions().endSession();

        Assert.assertEquals(0, requestsWith("session_duration").size());
        Assert.assertEquals(0, requestsWith("end_session").size());

        countly.sessions().beginSession();
        countly.sessions().endSession();

        Assert.assertEquals(1, requestsWith("begin_session").size());
        Assert.assertEquals(1, requestsWith("end_session").size());
    }

    /**
     * With agents ignored, a person's events recorded before the app's label still go out, the agent's after it do not
     */
    @Test
    public void ignoreAgents_eventsBeforeLabel_stillSent() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.events().recordEvent("person_event");
        countly.agents().setAgent("agent");
        countly.events().recordEvent("agent_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        List<Map<String, String>> events = requestsWith("events");
        Assert.assertEquals(1, events.size());
        Assert.assertTrue(events.get(0).get("events").contains("person_event"));
        Assert.assertFalse(events.get(0).get("events").contains("agent_event"));
    }

    /**
     * Events recorded while the app's label held go out with it, also when they are sent after the label is cleared
     */
    @Test
    public void eventsBeforeLabelCleared_carryTheLabel() throws JSONException {
        Countly countly = new Countly().init(config());
        countly.agents().setAgent("agent");
        countly.events().recordEvent("agent_event");
        countly.agents().setAgent(null);
        countly.events().recordEvent("person_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        Assert.assertEquals("d:agent", agentOfEvent("agent_event"));
        Assert.assertNull(agentOfEvent("person_event"));
    }

    /**
     * With agents ignored, the agent's events recorded before the label is cleared are dropped, the person's after it go
     * out
     */
    @Test
    public void ignoreAgents_eventsBeforeLabelCleared_dropped() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.agents().setAgent("agent");
        countly.events().recordEvent("agent_event");
        countly.agents().setAgent(null);
        countly.events().recordEvent("person_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        List<Map<String, String>> events = requestsWith("events");
        Assert.assertEquals(1, events.size());
        Assert.assertTrue(events.get(0).get("events").contains("person_event"));
        Assert.assertFalse(events.get(0).get("events").contains("agent_event"));
    }

    /**
     * Events recorded before an injected touch go out without "ij", the ones after it with it
     */
    @Test
    public void inputWatch_eventsBeforeInjectedTouch_noIj() throws JSONException {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        countly.events().recordEvent("person_event");
        instrumentationTap(activity);
        countly.events().recordEvent("agent_event");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        Assert.assertNull(agentOfEvent("person_event"));
        Assert.assertEquals("ij", agentOfEvent("agent_event"));
    }

    /**
     * Events recorded during a visit with an injected touch go out with "ij", also when they are sent after the app
     * went to the background
     */
    @Test
    public void inputWatch_eventsOfTheVisit_keepIj() throws JSONException {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        instrumentationTap(activity);
        countly.events().recordEvent("agent_event");

        scenario.close();
        scenario = null;
        waitForNoStartedActivity();
        Assert.assertFalse(countly.moduleAgents.injectedTouch.get());
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        Assert.assertEquals("ij", agentOfEvent("agent_event"));
    }

    /**
     * Waits until no activity of the test process is started any more, as the test runner starts one of its own when an
     * activity scenario closes
     */
    private static void waitForNoStartedActivity() {
        long until = SystemClock.uptimeMillis() + 5000;
        while (CountlyLifecycleDispatcher.getInstance().getStartedActivityCount() > 0 && SystemClock.uptimeMillis() < until) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            SystemClock.sleep(50);
        }
        Assert.assertEquals("the test runner's own activity is still started", 0, CountlyLifecycleDispatcher.getInstance().getStartedActivityCount());
    }

    /** Records the requests a mock server gets and answers every one */
    private static class RecordingDispatcher extends Dispatcher {
        final List<String> requests = new CopyOnWriteArrayList<>();

        @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
            String body = request.getBody().readUtf8();
            requests.add(request.getPath() + (body.isEmpty() ? "" : "|" + body));
            if (String.valueOf(request.getPath()).contains("method=sc") || body.contains("method=sc")) {
                return new MockResponse().setResponseCode(200).setBody(behaviorSettings("{}"));
            }
            return new MockResponse().setResponseCode(200).setBody("{\"result\":\"Success\"}");
        }

        /**
         * @param marker a part of the request
         * @return how many requests had it
         */
        int count(@NonNull String marker) {
            int n = 0;
            for (String request : requests) {
                if (request.contains(marker)) {
                    n++;
                }
            }
            return n;
        }
    }

    /**
     * Makes the immediate requests of A/B testing, content, the feedback widget list and a rating widget's data through
     * the SDK's own request makers against a mock server, and waits until their callbacks ran
     *
     * @param ignore whether agents are ignored on a test device
     * @return what the server got
     * @throws Exception when the server fails or the wait is interrupted
     */
    private static RecordingDispatcher immediateRequests(boolean ignore) throws Exception {
        RecordingDispatcher dispatcher = new RecordingDispatcher();
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(dispatcher);
            server.start();
            String url = server.url("/").toString();
            CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getApplication(), TestUtils.commonAppKey, url.substring(0, url.length() - 1))
                .setDeviceId("android_agent_immediate").setLoggingEnabled(true).enableManualSessionControl().disableHealthCheck());
            config.agentTestDeviceProbe = probe(ignore, false, false);
            config.agents.setIgnoreAgents(ignore);
            Countly countly = new Countly().init(config);
            long until = SystemClock.uptimeMillis() + 5000;
            while (dispatcher.count("method=sc") == 0 && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(50);
            }

            ModuleFeedback.CountlyFeedbackWidget widget = new ModuleFeedback.CountlyFeedbackWidget();
            widget.name = "agent_widget";
            widget.widgetId = "agent_widget";
            widget.type = ModuleFeedback.FeedbackWidgetType.rating;
            CountDownLatch done = new CountDownLatch(4);
            countly.remoteConfig().testingEnrollIntoVariant("key", "variant", (result, error) -> done.countDown());
            countly.remoteConfig().testingDownloadVariantInformation((result, error) -> done.countDown());
            countly.feedback().getAvailableFeedbackWidgets((widgets, error) -> done.countDown());
            countly.feedback().getFeedbackWidgetData(widget, (data, error) -> done.countDown());
            countly.contents().previewContent("agent_content");
            Assert.assertTrue(done.await(10, TimeUnit.SECONDS));
            until = SystemClock.uptimeMillis() + 2000;
            while (dispatcher.count("/o/sdk/content") == 0 && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(50);
            }
            countly.halt();
        }
        return dispatcher;
    }

    /**
     * With agents ignored on a test device, the immediate requests of A/B testing, content, feedback and rating widgets
     * are not sent; only the behavior settings fetch goes out
     */
    @Test
    public void ignoreAgents_immediateRequests_onlyBehaviorSettings() throws Exception {
        RecordingDispatcher server = immediateRequests(true);

        Assert.assertEquals(server.requests.toString(), 1, server.count("method=sc"));
        Assert.assertEquals(server.requests.toString(), 1, server.requests.size());
    }

    /**
     * Positive control of the test above: on a normal device the same calls reach the server
     */
    @Test
    public void immediateRequests_normalDevice_sent() throws Exception {
        RecordingDispatcher server = immediateRequests(false);

        Assert.assertEquals(server.requests.toString(), 1, server.count("method=ab_fetch_variants"));
        Assert.assertEquals(server.requests.toString(), 1, server.count("method=feedback"));
        Assert.assertEquals(server.requests.toString(), 1, server.count("/o/surveys/rating/widget"));
        Assert.assertTrue(server.requests.toString(), server.count("/o/sdk/content") >= 1);
        Assert.assertTrue(server.requests.toString(), server.count("variant=variant") >= 1);
    }

    /**
     * The touch watch and rage click tracking work on the same window: injected taps on one spot add "ij" and are
     * recorded as a rage click
     */
    @Test
    public void inputWatch_withRageClicks_bothWork() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= ModuleAgents.INJECTED_DEVICE_ID_MIN_API);
        CountlyConfig config = config();
        config.agents.setAgentBehavior(true);
        config.enableRageClickTracking();
        Countly countly = new Countly().init(config);
        TouchActivity activity = launchActivity();
        for (int i = 0; i < 4; i++) {
            instrumentationTap(activity);
        }
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        Assert.assertTrue(countly.moduleAgents.injectedTouch.get());
        int rageClicks = 0;
        for (Map<String, String> request : requestsWith("events")) {
            if (request.get("events").contains(ModuleClicks.TYPE_RAGE_CLICK)) {
                rageClicks++;
            }
        }
        Assert.assertEquals(1, rageClicks);
    }

    /**
     * With agents ignored, a person's user properties set before the app's label still go out, the agent's do not, also
     * when they are saved after the label is cleared
     */
    @Test
    public void ignoreAgents_userPropertiesAroundLabel() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.userProfile().setProperty("person_property", "a");
        countly.agents().setAgent("agent");
        countly.userProfile().setProperty("agent_property", "b");
        countly.agents().setAgent(null);
        countly.userProfile().save();

        List<Map<String, String>> details = requestsWith("user_details");
        Assert.assertEquals(1, details.size());
        Assert.assertTrue(details.get(0).get("user_details").contains("person_property"));
        Assert.assertFalse(details.get(0).get("user_details").contains("agent_property"));
    }

    /**
     * With agents ignored, the requests that are still queued carry no "_agent", as the server would label a user whose
     * agent use is not recorded
     */
    @Test
    public void ignoreAgents_keptRequests_carryNoMetric() throws JSONException {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.sessions().beginSession();
        countly.agents().setAgent("agent");
        countly.deviceId().changeWithMerge("android_agent_merged");
        countly.sessions().endSession();

        Assert.assertEquals(1, requestsWith("old_device_id").size());
        Assert.assertEquals(1, requestsWith("end_session").size());
        for (String metric : agentMetrics()) {
            Assert.assertNull(metric);
        }
    }

    /**
     * A label given through an interface kept from before a halt does nothing to the next run
     */
    @Test
    public void setAgent_keptInterfaceAfterHalt_ignored() {
        Countly countly = new Countly().init(config());
        ModuleAgents stopped = countly.moduleAgents;
        ModuleAgents.Agents kept = countly.agents();
        countly.halt();
        countly.init(config());
        countly.events().recordEvent("next_run_event");
        kept.setAgent("agent");

        Assert.assertNull(stopped.label.get());
        Assert.assertEquals(0, requestsWith("events").size());
        Assert.assertNull(countly.moduleAgents.agentMetric());
    }

    /**
     * With agents ignored, a connection test the server asks for makes no requests; without the label it does
     */
    @Test
    public void ignoreAgents_connectionTest_notRun() throws Exception {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        CountDownLatch probed = new CountDownLatch(1);
        countly.moduleConnectionTest.transport = (url, formBody, timeoutMs, cp) -> {
            probed.countDown();
            throw new IllegalStateException("no network in this test");
        };
        countly.agents().setAgent("agent");
        countly.moduleConnectionTest.startBattery(-1);
        Assert.assertFalse(probed.await(1, TimeUnit.SECONDS));

        countly.agents().setAgent(null);
        countly.moduleConnectionTest.startBattery(-1);
        Assert.assertTrue(probed.await(5, TimeUnit.SECONDS));
    }

    /**
     * A direct request that brings its own metrics is queued with them as given; one without metrics carries "_agent"
     */
    @Test
    public void directRequest_ownMetrics_sentAsGiven() throws JSONException {
        Countly countly = new Countly().init(config());
        countly.agents().setAgent("shop");
        String given = "{\"_os\": \"Custom\"}";
        Map<String, String> withMetrics = new HashMap<>();
        withMetrics.put("own", "1");
        withMetrics.put("metrics", given);
        countly.requestQueue().addDirectRequest(withMetrics);
        countly.requestQueue().addDirectRequest(Collections.singletonMap("plain", "1"));

        Assert.assertEquals(given, TestUtils.queuedRequestsWith("own").get(0).get("metrics"));
        Assert.assertEquals("d:shop", metricsOf("plain").getString(ModuleAgents.METRIC_KEY));
    }

    /**
     * Records one model call
     *
     * @param countly the instance
     * @param model the model, which the recorded events name
     */
    private static void recordModelCall(@NonNull Countly countly, @NonNull String model) {
        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel(model).setStatus(AiStatus.SUCCESS)));
    }

    /**
     * Model calls go out with the label that held when they were recorded. One that is still open when the user changes is
     * recorded for the user who started it, with the label.
     */
    @Test
    public void modelCalls_aroundTheLabel_carryTheRightAgent() throws JSONException {
        Countly countly = new Countly().init(config());
        recordModelCall(countly, "person-model");
        AiInteractionTimer open = countly.ai().startInteraction("open-model", null);
        countly.agents().setAgent("shop");
        recordModelCall(countly, "agent-model");
        countly.deviceId().changeWithoutMerge("android_agent_other");
        countly.agents().setAgent(null);
        recordModelCall(countly, "next-model");
        countly.moduleRequestQueue.sendEventsIfNeeded(true);

        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        Assert.assertNull(agentOfEvent("person-model"));
        Assert.assertEquals("d:shop", agentOfEvent("agent-model"));
        Assert.assertEquals("d:shop", agentOfEvent("open-model"));
        Assert.assertNull(agentOfEvent("next-model"));
    }

    /**
     * With agents ignored, only the model calls recorded before the label are queued: neither the agent's own nor the one
     * that is still open when the SDK stops
     */
    @Test
    public void ignoreAgents_modelCalls_onlyThePersonsQueued() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        recordModelCall(countly, "person-model");
        countly.agents().setAgent("shop");
        recordModelCall(countly, "agent-model");
        AiInteractionTimer open = countly.ai().startInteraction("open-model", null);
        countly.sessions().beginSession();
        countly.stop();

        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        List<Map<String, String>> events = requestsWith("events");
        Assert.assertEquals(1, events.size());
        Assert.assertTrue(events.get(0).get("events").contains("person-model"));
        Assert.assertFalse(events.get(0).get("events").contains("agent-model"));
        Assert.assertFalse(events.get(0).get("events").contains("open-model"));
        Assert.assertEquals(0, TestUtils.getCountlyStore().getEvents().length);
    }

    /**
     * With agents ignored, a direct request that brings its own metrics is not queued either
     */
    @Test
    public void ignoreAgents_directRequestWithMetrics_notQueued() {
        CountlyConfig config = config();
        config.agents.setIgnoreAgents(true);
        Countly countly = new Countly().init(config);
        countly.agents().setAgent("shop");
        int before = TestUtils.getCurrentRQ().length;
        countly.requestQueue().addDirectRequest(Collections.singletonMap("metrics", "{}"));
        Assert.assertEquals(before, TestUtils.getCurrentRQ().length);
    }

    /**
     * The metric is put into a request's metrics wherever the parameter is, and a request whose metrics can not be read
     * is left as it was
     */
    @Test
    public void putMetric_requestShapes() throws JSONException {
        ModuleLog L = new ModuleLog();
        String added = ModuleAgents.putMetric("app_key=a&events=%5B%5D", "th", L);
        Assert.assertEquals("app_key=a&events=%5B%5D&metrics=" + UtilsNetworking.urlEncodeString("{\"_agent\":\"th\"}"), added);

        String merged = ModuleAgents.putMetric("app_key=a&metrics=" + UtilsNetworking.urlEncodeString("{\"_os\":\"Android\"}") + "&begin_session=1", "ij", L);
        Assert.assertTrue(merged.endsWith("&begin_session=1"));
        Map<String, String> params = new HashMap<>();
        for (String pair : merged.split("&")) {
            String[] kv = pair.split("=");
            params.put(kv[0], UtilsNetworking.urlDecodeString(kv[1]));
        }
        JSONObject metrics = new JSONObject(params.get("metrics"));
        Assert.assertEquals("Android", metrics.getString("_os"));
        Assert.assertEquals("ij", metrics.getString("_agent"));

        String first = ModuleAgents.putMetric("metrics=" + UtilsNetworking.urlEncodeString("{}"), "th", L);
        Assert.assertEquals("metrics=" + UtilsNetworking.urlEncodeString("{\"_agent\":\"th\"}"), first);

        String broken = "app_key=a&metrics=not-json&x=1";
        Assert.assertEquals(broken, ModuleAgents.putMetric(broken, "th", L));
    }
}
