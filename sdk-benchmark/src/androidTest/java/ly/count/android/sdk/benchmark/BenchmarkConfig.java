package ly.count.android.sdk.benchmark;

import android.app.Application;
import ly.count.android.sdk.CountlyConfig;

/**
 * The config every benchmark starts the SDK with.
 */
public final class BenchmarkConfig {

    private static final String NETWORKING_OFF = "{\"t\":1,\"v\":1,\"c\":{\"networking\":false}}";

    private BenchmarkConfig() {
    }

    /**
     * Manual sessions, a fixed device ID, and networking, health checks and behavior setting updates off, with logging
     * off as in a release app. Networking is off so no request leaves the device and only the SDK's own work is timed.
     *
     * @param application the test application
     * @return config
     */
    public static CountlyConfig of(Application application) {
        return sendingTo(application, "https://benchmark.example").setSDKBehaviorSettings(NETWORKING_OFF);
    }

    /**
     * The same config with networking on, for the benchmarks that send requests to a local server.
     *
     * @param application the test application
     * @param serverUrl the server the request queue is sent to
     * @return config
     */
    public static CountlyConfig sendingTo(Application application, String serverUrl) {
        return new CountlyConfig(application, "benchmark-app-key", serverUrl)
            .setDeviceId("benchmark-device")
            .enableManualSessionControl()
            .setTrackOrientationChanges(false)
            .disableHealthCheck()
            .disableSDKBehaviorSettingsUpdates();
    }
}
