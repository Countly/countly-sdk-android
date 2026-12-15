package ly.count.android.sdk.otel;

import androidx.annotation.Nullable;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.ModuleDeviceId;

/**
 * Reads consent and the device ID from the default Countly instance. Never call it while holding one of this module's
 * locks: the calls take the Countly instance's lock, and app code that holds that lock may be calling this module.
 */
final class CountlyIdentity implements TelemetryHost {

    @Override public boolean isConsentGiven() {
        try {
            Countly countly = Countly.sharedInstance();
            return countly.isInitialized() && countly.consent().getConsent(Countly.CountlyFeatureNames.apm);
        } catch (Throwable t) {
            // a halt between the two calls ends here: without a running SDK there is no consent
            return false;
        }
    }

    @Nullable @Override public String getDeviceId() {
        try {
            Countly countly = Countly.sharedInstance();
            if (!countly.isInitialized()) {
                return null;
            }
            ModuleDeviceId.DeviceId deviceId = countly.deviceId();
            // the instance's own lock, so that the mode cannot change between the two reads and pass on the placeholder ID
            synchronized (countly) {
                return deviceId.getType() == DeviceIdType.TEMPORARY_ID ? null : deviceId.getID();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
