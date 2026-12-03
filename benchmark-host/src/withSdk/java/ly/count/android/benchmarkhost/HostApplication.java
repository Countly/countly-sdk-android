package ly.count.android.benchmarkhost;

import android.app.Application;
import android.os.Trace;
import java.util.HashMap;
import java.util.Map;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;

/**
 * Starts the SDK the way an integrator does, in Application.onCreate, with automatic sessions, automatic view
 * tracking and crash reporting. Networking is switched off by behavior settings, so no request leaves the device and
 * only the SDK's own work counts. The init call runs inside the trace section {@value #INIT_SECTION}, so the macro
 * benchmarks can tell how long it holds the main thread during a cold start.
 */
public class HostApplication extends Application {

    static final String INIT_SECTION = "Countly.init";
    private static final String NETWORKING_OFF = "{\"t\":1,\"v\":1,\"c\":{\"networking\":false}}";

    @Override
    public void onCreate() {
        super.onCreate();
        CountlyConfig config = new CountlyConfig(this, "benchmark-app-key", "https://benchmark.example")
            .enableAutomaticViewTracking()
            .disableHealthCheck()
            .disableSDKBehaviorSettingsUpdates()
            .setSDKBehaviorSettings(NETWORKING_OFF);
        config.crashes.enableCrashReporting();
        Trace.beginSection(INIT_SECTION);
        try {
            Countly.sharedInstance().init(config);
        } finally {
            Trace.endSection();
        }
    }

    /**
     * Queues requests until the stored request queue holds the given number, as an app that was offline for a while.
     * With networking off nothing is sent, so they stay stored for the next cold start.
     *
     * @param count how many requests to add
     */
    void prefill(int count) {
        Map<String, String> request = new HashMap<>();
        request.put("benchmark", "request");
        for (int i = 0; i < count; i++) {
            Countly.sharedInstance().requestQueue().addDirectRequest(request);
        }
    }
}
