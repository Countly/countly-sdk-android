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
        return new CountlyConfig(application, "benchmark-app-key", "https://benchmark.example")
            .setDeviceId("benchmark-device")
            .enableManualSessionControl()
            .setTrackOrientationChanges(false)
            .disableHealthCheck()
            .disableSDKBehaviorSettingsUpdates()
            .setSDKBehaviorSettings(NETWORKING_OFF);
    }
}
