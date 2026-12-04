package ly.count.android.benchmarkhost;

import android.app.Application;
import android.os.Trace;
import java.util.HashMap;
import java.util.Map;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;

/**
 * Starts the SDK the way most apps do, in Application.onCreate, with automatic sessions, crash reporting, automatic
 * view tracking, remote config automatic triggers and app start time. It sends to {@value #SERVER_URL}, the machine
 * running the emulator, where CI runs a server that answers every request at once, so the SDK's own requests are part
 * of the start without a real network. On a phone that address leads nowhere, and the SDK keeps its requests as it
 * would offline. The init call runs inside the trace section {@value #INIT_SECTION}, so the
 * macro benchmarks can tell how long it holds the main thread during a cold start.
 */
public class HostApplication extends Application {

    static final String INIT_SECTION = "Countly.init";
    static final String SERVER_URL = "http://10.0.2.2:18080";

    @Override
    public void onCreate() {
        super.onCreate();
        CountlyConfig config = new CountlyConfig(this, "benchmark-app-key", SERVER_URL)
            .enableAutomaticViewTracking()
            .enableRemoteConfigAutomaticTriggers();
        config.crashes.enableCrashReporting();
        config.apm.enableAppStartTimeTracking();
        Trace.beginSection(INIT_SECTION);
        try {
            Countly.sharedInstance().init(config);
        } finally {
            Trace.endSection();
        }
    }

    /**
     * Queues requests until the stored request queue holds the given number, as an app that was offline for a while.
     * The CI server drops these requests unanswered, as a device without a network would, so they stay stored for the
     * next cold start.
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
