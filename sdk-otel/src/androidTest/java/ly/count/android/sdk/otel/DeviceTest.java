package ly.count.android.sdk.otel;

import android.app.Application;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import org.junit.After;
import org.junit.Before;

/** What the connected tests share: the real Countly SDK, a server on the device, and a clean state before and after. */
public abstract class DeviceTest {

    static final String APP_KEY = "telemetry-test-key";

    final TestServer server = new TestServer();
    final List<String> log = Collections.synchronizedList(new ArrayList<>());

    @Before public void startClean() throws Exception {
        CountlyOtel.shutdown();
        Countly.sharedInstance().halt();
        server.start();
        OtelLog.setSink((level, message) -> {
            log.add(level + " " + message);
            OtelLog.COUNTLY.log(level, message);
        });
    }

    @After public void stopEverything() {
        CountlyOtel.shutdown();
        Countly.sharedInstance().halt();
        OtelLog.setSink(OtelLog.COUNTLY);
        server.stop();
    }

    /** The test app. */
    static Application app() {
        return (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    }

    /** Runs something on the main thread and waits for it. */
    static void onMain(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    /** Waits until the main thread has nothing left to do. StrictMode reports what it saw there only then. */
    static void idle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    /** A config of the Countly SDK for the test server. */
    CountlyConfig countlyConfig() {
        return new CountlyConfig(app(), APP_KEY, server.url()).setDeviceId("device-1");
    }

    /** A telemetry config for the test server that sends soon. */
    CountlyOtelConfig otelConfig() {
        return new CountlyOtelConfig(app(), APP_KEY, server.url()).setScheduledDelayMillis(100);
    }

    /** Initializes the Countly SDK without required consent. */
    void startCountly() {
        Countly.sharedInstance().init(countlyConfig());
    }

    /** Starts telemetry that sends only when asked to. The start itself sends once, and this waits for it. */
    void startManualTelemetry(CountlyOtelConfig config) {
        CountlyOtel.init(config.setScheduledDelayMillis(600_000));
        flush();
    }

    /** Sends everything and waits until it was answered. */
    static void flush() {
        TelemetryEngine engine = CountlyOtel.engine();
        if (engine != null) {
            engine.flushAndWait(20_000);
        }
    }

    /** Tells whether the module logged a line with a text. */
    boolean logged(String text) {
        synchronized (log) {
            for (String line : log) {
                if (line.contains(text)) {
                    return true;
                }
            }
        }
        return false;
    }
}
