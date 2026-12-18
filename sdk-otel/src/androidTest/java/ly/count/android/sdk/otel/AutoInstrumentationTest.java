package ly.count.android.sdk.otel;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** What telemetry records without calls from the app. */
@RunWith(AndroidJUnit4.class)
public class AutoInstrumentationTest extends DeviceTest {

    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final List<Activity> opened = new ArrayList<>();
    private Thread.UncaughtExceptionHandler handlerBefore;
    private final List<String> handled = Collections.synchronizedList(new ArrayList<>());

    @Before public void replaceTheLastHandler() {
        handlerBefore = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> handled.add(thread.getName() + ": " + exception.getMessage()));
    }

    @After public void restore() {
        for (Activity activity : opened) {
            onMain(activity::finish);
        }
        long deadline = System.nanoTime() + 30_000_000_000L;
        for (Activity activity : opened) {
            while (!activity.isDestroyed() && System.nanoTime() < deadline) {
                idle();
            }
        }
        CountlyOtel.shutdown();
        Countly.sharedInstance().halt();
        Thread.setDefaultUncaughtExceptionHandler(handlerBefore);
    }

    /** Opens a screen and waits until it is shown. */
    private Activity open(Class<? extends Activity> screen) {
        Activity activity = instrumentation.startActivitySync(new Intent(app(), screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        opened.add(activity);
        instrumentation.waitForIdleSync();
        return activity;
    }

    /** Waits for screen changes and returns each as "previous>name". */
    private List<String> screens(int count) throws Exception {
        List<String> screens = new ArrayList<>();
        for (TestServer.Entry span : server.await(Signal.TRACES, count)) {
            assertEquals("screen_change", span.name());
            assertEquals(1, span.json.getInt("kind"));
            assertTrue(Long.parseLong(span.json.getString("endTimeUnixNano")) >= Long.parseLong(span.json.getString("startTimeUnixNano")));
            screens.add(span.attributes().get("screen.previous_name") + ">" + span.attributes().get("screen.name"));
        }
        return screens;
    }

    @Test public void nothingIsRecordedUnlessAskedFor() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig());
        assertFalse("no handler is added", Thread.getDefaultUncaughtExceptionHandler() instanceof ErrorLogger);
        open(FirstTestActivity.class);
        flush();
        for (Signal signal : Signal.values()) {
            assertTrue(signal.path, server.entries(signal).isEmpty());
        }
    }

    @Test public void eachPartCanBeLeftOut() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig().setAutoInstrument(true).setInstrumentScreens(false).setCaptureErrors(false).setDeviceMetrics(false));
        assertFalse(Thread.getDefaultUncaughtExceptionHandler() instanceof ErrorLogger);
        open(FirstTestActivity.class);
        flush();
        for (Signal signal : Signal.values()) {
            assertTrue(signal.path, server.entries(signal).isEmpty());
        }
    }

    @Test public void aScreenChangeIsASpan() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        open(FirstTestActivity.class);
        Activity second = open(SecondTestActivity.class);
        onMain(second::finish);
        assertEquals(Arrays.asList("null>FirstTestActivity", "FirstTestActivity>SecondTestActivity", "SecondTestActivity>FirstTestActivity"), screens(3));
    }

    @Test public void aRotationIsNotAScreenChange() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        Activity first = open(FirstTestActivity.class);
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(FirstTestActivity.class.getName(), null, false);
        onMain(first::recreate);
        Activity recreated = instrumentation.waitForMonitorWithTimeout(monitor, 10_000);
        instrumentation.removeMonitor(monitor);
        assertNotNull("the activity was recreated", recreated);
        opened.add(recreated);
        instrumentation.waitForIdleSync();
        open(SecondTestActivity.class);
        assertEquals(Arrays.asList("null>FirstTestActivity", "FirstTestActivity>SecondTestActivity"), screens(2));
    }

    @Test public void goingToTheBackgroundSendsEverything() throws Exception {
        startCountly();
        startManualTelemetry(otelConfig());
        Activity first = open(FirstTestActivity.class);
        CountlyOtel.startSpan("waiting").end();
        CountlyOtel.recordMetric("waiting", 1);
        onMain(() -> first.moveTaskToBack(true));
        assertEquals("waiting", server.await(Signal.TRACES, 1).get(0).name());
        server.await(Signal.METRICS, 1);
    }

    @Test public void deviceMetricsAreReadInTheForeground() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        open(FirstTestActivity.class);
        flush();
        flush();
        Map<String, Double> values = new HashMap<>();
        for (TestServer.Entry metric : server.entries(Signal.METRICS)) {
            values.put(metric.name(), metric.json.getJSONObject("gauge").getJSONArray("dataPoints").getJSONObject(0).getDouble("asDouble"));
            assertEquals("device-1", metric.resource.get("device.id"));
        }
        for (String name : new String[] { "device.memory.heap.used", "device.memory.heap.total", "device.memory.heap.limit", "device.memory.total",
            "device.memory.available", "device.cpu.logical_count", "device.cpu.process_time", "device.storage.quota", "device.storage.used" }) {
            assertTrue(name + " in " + values, values.containsKey(name) && values.get(name) > 0);
        }
        assertTrue(values.get("device.memory.heap.used") <= values.get("device.memory.heap.total"));
        assertTrue(values.get("device.memory.heap.total") <= values.get("device.memory.heap.limit"));
        assertTrue(values.get("device.memory.available") < values.get("device.memory.total"));
        assertTrue(values.get("device.storage.used") < values.get("device.storage.quota"));
        assertTrue(values.get("device.cpu.usage") >= 0 && values.get("device.cpu.usage") <= 100);
        assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M, values.containsKey("device.battery.charging"));
    }

    /** The app's own handler, Countly's crash reporting and telemetry all get the exception, in whichever order they were added. */
    private void crashWith(boolean countlyFirst) throws Exception {
        CountlyConfig config = countlyConfig();
        config.crashes.enableCrashReporting();
        CountlyOtelConfig otelConfig = otelConfig().setScheduledDelayMillis(600_000).setAutoInstrument(true);
        if (countlyFirst) {
            Countly.sharedInstance().init(config);
            CountlyOtel.init(otelConfig);
        } else {
            CountlyOtel.init(otelConfig);
            Countly.sharedInstance().init(config);
        }
        Thread crashing = new Thread(() -> {
            throw new IllegalStateException("out of stock");
        }, "checkout-thread");
        crashing.start();
        crashing.join(20_000);

        assertEquals(Collections.singletonList("checkout-thread: out of stock"), handled);
        TestServer.Entry log = server.await(Signal.LOGS, 1).get(0);
        assertEquals("out of stock", log.json.getJSONObject("body").getString("stringValue"));
        assertEquals(21, log.json.getInt("severityNumber"));
        assertEquals("java.lang.IllegalStateException", log.attributes().get("exception.type"));
        assertEquals("out of stock", log.attributes().get("exception.message"));
        assertEquals("checkout-thread", log.attributes().get("thread.name"));
        String stackTrace = (String) log.attributes().get("exception.stacktrace");
        assertTrue(stackTrace, stackTrace.contains("at ly.count.android.sdk.otel.AutoInstrumentationTest."));
        Countly.sharedInstance().requestQueue().attemptToSendStoredRequests();
        String crash = server.awaitCountlyParameter("crash");
        assertTrue(crash, crash.contains("out of stock"));
        assertEquals("one log", 1, server.entries(Signal.LOGS).size());
    }

    @Test public void anUncaughtExceptionReachesEveryHandlerWithCountlyInstalledFirst() throws Exception {
        crashWith(true);
    }

    @Test public void anUncaughtExceptionReachesEveryHandlerWithCountlyInstalledLast() throws Exception {
        crashWith(false);
    }

    @Test public void theHandlerLeavesTheChainAtTheShutdown() throws Exception {
        startCountly();
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        assertTrue(Thread.getDefaultUncaughtExceptionHandler() instanceof ErrorLogger);
        CountlyOtel.shutdown();
        assertSame(before, Thread.getDefaultUncaughtExceptionHandler());

        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        Thread.UncaughtExceptionHandler ours = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> ours.uncaughtException(thread, exception));
        CountlyOtel.shutdown();
        Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), new Exception("later"));
        assertEquals(1, handled.size());
        assertTrue(server.entries(Signal.LOGS).isEmpty());
    }

    @Test public void anUncaughtExceptionWithoutConsentIsOnlyPassedOn() throws Exception {
        Countly.sharedInstance().init(countlyConfig().setRequiresConsent(true));
        CountlyOtel.init(otelConfig().setAutoInstrument(true));
        long start = System.nanoTime();
        Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), new Exception("private"));
        assertTrue("does not wait", System.nanoTime() - start < 1_000_000_000L);
        assertEquals(1, handled.size());
        flush();
        assertTrue(server.entries(Signal.LOGS).isEmpty());
    }
}
