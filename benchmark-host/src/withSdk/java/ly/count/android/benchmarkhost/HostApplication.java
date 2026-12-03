package ly.count.android.benchmarkhost;

import android.app.Application;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;

/**
 * Starts the SDK the way an integrator does, in Application.onCreate, with automatic sessions and crash reporting.
 * Networking is switched off by behavior settings, so no request leaves the device and only the SDK's own work counts.
 */
public class HostApplication extends Application {

    private static final String NETWORKING_OFF = "{\"t\":1,\"v\":1,\"c\":{\"networking\":false}}";

    @Override
    public void onCreate() {
        super.onCreate();
        CountlyConfig config = new CountlyConfig(this, "benchmark-app-key", "https://benchmark.example")
            .disableHealthCheck()
            .disableSDKBehaviorSettingsUpdates()
            .setSDKBehaviorSettings(NETWORKING_OFF);
        config.crashes.enableCrashReporting();
        Countly.sharedInstance().init(config);
    }
}
