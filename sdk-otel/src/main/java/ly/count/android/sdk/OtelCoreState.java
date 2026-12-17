package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * What the telemetry library has to know about a Countly instance, read at one moment. The instance's public calls log a
 * line each time, and none of them tells what the server turned off.
 *
 * <p>It is public only because telemetry is in another package. It is not meant for apps and can change in any version.
 */
public final class OtelCoreState {

    /** True unless the server turned tracking off in the SDK behavior settings. */
    public final boolean isTrackingEnabled;
    /** True unless the server turned networking off in the SDK behavior settings. */
    public final boolean isNetworkingEnabled;
    /** True when the "apm" consent is given or not required. */
    public final boolean hasApmConsent;
    /** The device ID, null in temporary device ID mode. */
    @Nullable public final String deviceId;

    /**
     * @param isTrackingEnabled see the field
     * @param isNetworkingEnabled see the field
     * @param hasApmConsent see the field
     * @param deviceId see the field
     */
    private OtelCoreState(boolean isTrackingEnabled, boolean isNetworkingEnabled, boolean hasApmConsent, @Nullable String deviceId) {
        this.isTrackingEnabled = isTrackingEnabled;
        this.isNetworkingEnabled = isNetworkingEnabled;
        this.hasApmConsent = hasApmConsent;
        this.deviceId = deviceId;
    }

    /**
     * Reads the state under the instance's lock, so that no change falls between two of its parts.
     *
     * @param countly the instance
     * @return its state, or null while it is not initialized
     */
    @Nullable public static OtelCoreState of(@NonNull Countly countly) {
        synchronized (countly) {
            ModuleConfiguration configuration = countly.moduleConfiguration;
            ModuleConsent consent = countly.moduleConsent;
            ModuleDeviceId deviceId = countly.moduleDeviceId;
            if (!countly.isInitialized() || configuration == null || consent == null || deviceId == null) {
                return null;
            }
            return new OtelCoreState(configuration.getTrackingEnabled(), configuration.getNetworkingEnabled(),
                consent.getConsentSilently(Countly.CountlyFeatureNames.apm), deviceId.isTemporaryIdEnabled() ? null : deviceId.getDeviceId());
        }
    }
}
