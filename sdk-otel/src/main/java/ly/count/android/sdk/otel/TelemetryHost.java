package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;

/** What the telemetry engine asks the Countly SDK for while it runs. */
interface TelemetryHost {

    /** @return the Countly SDK's current state */
    @NonNull HostState state();
}
