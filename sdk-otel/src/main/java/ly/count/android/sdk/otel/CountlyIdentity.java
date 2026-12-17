package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.ModuleDeviceId;
import ly.count.android.sdk.OtelCoreState;

/**
 * Reads the state of the default Countly instance. Never call it while holding one of this module's locks: the calls take
 * the Countly instance's lock, and app code that holds that lock may be calling this module.
 */
final class CountlyIdentity implements TelemetryHost {

    @NonNull @Override public HostState state() {
        Countly countly = Countly.sharedInstance();
        try {
            OtelCoreState state = OtelCoreState.of(countly);
            if (state == null) {
                return HostState.NONE;
            }
            int[] counts = state.consentCounts;
            return new HostState(state.isTrackingEnabled, state.hasApmConsent, state.isNetworkingEnabled, state.deviceId,
                counts == null ? null : new HostState.ConsentCounts(counts[0], counts[1], counts[2]));
        } catch (LinkageError e) {
            return publicState(countly);
        } catch (Throwable t) {
            return HostState.NONE;
        }
    }

    /**
     * Reads the state with public calls only, for a Countly SDK whose inner parts changed after this version.
     *
     * @param countly the instance
     * @return its state, which cannot tell what the server turned off
     */
    private static @NonNull HostState publicState(@NonNull Countly countly) {
        boolean isFirst = OtelLog.beginOwnLines();
        try {
            synchronized (countly) {
                if (!countly.isInitialized()) {
                    return HostState.NONE;
                }
                ModuleDeviceId.DeviceId deviceId = countly.deviceId();
                return new HostState(true, countly.consent().getConsent(Countly.CountlyFeatureNames.apm), true,
                    deviceId.getType() == DeviceIdType.TEMPORARY_ID ? null : deviceId.getID(), null);
            }
        } catch (Throwable t) {
            // a halt between two of the calls ends here: without a running SDK there is no consent
            return HostState.NONE;
        } finally {
            OtelLog.endOwnLines(isFirst);
        }
    }
}
