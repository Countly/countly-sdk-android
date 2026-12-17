package ly.count.consumer;

import android.content.Context;
import ly.count.android.sdk.otel.CountlyOtel;
import ly.count.android.sdk.otel.CountlyOtelConfig;

/**
 * Compile-time proof that the published OpenTelemetry library can be used from an app.
 */
public final class Probe {
    private Probe() {
    }

    /**
     * Starts telemetry.
     */
    public static void start(Context context, String appKey, String serverUrl) {
        CountlyOtel.init(new CountlyOtelConfig(context, appKey, serverUrl));
    }
}
