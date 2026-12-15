package ly.count.android.sdk.otel;

import androidx.annotation.Nullable;

/** What the telemetry engine asks the Countly SDK for while it runs. */
interface TelemetryHost {

    /** @return true when the Countly SDK is initialized and the "apm" consent is given or not required */
    boolean isConsentGiven();

    /** @return the current device ID, or null when there is none to report, as in temporary device ID mode */
    @Nullable String getDeviceId();
}
