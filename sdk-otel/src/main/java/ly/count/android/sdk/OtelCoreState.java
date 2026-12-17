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
     * How often the app removed the "apm" consent, how often a new user took it, and how often it had been removed at the last
     * of those user changes. Null with a Countly SDK that does not count them.
     */
    @Nullable public final int[] consentCounts;

    private static volatile boolean isCounted = true;

    /**
     * @param isTrackingEnabled see the field
     * @param isNetworkingEnabled see the field
     * @param hasApmConsent see the field
     * @param deviceId see the field
     * @param consentCounts see the field
     */
    private OtelCoreState(boolean isTrackingEnabled, boolean isNetworkingEnabled, boolean hasApmConsent, @Nullable String deviceId, @Nullable int[] consentCounts) {
        this.isTrackingEnabled = isTrackingEnabled;
        this.isNetworkingEnabled = isNetworkingEnabled;
        this.hasApmConsent = hasApmConsent;
        this.deviceId = deviceId;
        this.consentCounts = consentCounts;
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
                consent.getConsentSilently(Countly.CountlyFeatureNames.apm), deviceId.isTemporaryIdEnabled() ? null : deviceId.getDeviceId(),
                isCounted ? countsOf(countly) : null);
        }
    }

    /**
     * @param countly the instance
     * @return its consent counts, or null when the app has a Countly SDK without them
     */
    @Nullable private static int[] countsOf(@NonNull Countly countly) {
        try {
            ApmConsentHistory history = countly.apmConsentHistory;
            return new int[] { history.removals, history.userChanges, history.removalsAtUserChange };
        } catch (LinkageError olderCore) {
            isCounted = false;
            return null;
        }
    }
}
