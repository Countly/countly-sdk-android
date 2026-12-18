package ly.count.android.sdk.otel;

import androidx.annotation.Nullable;

/** What the Countly SDK says at one moment, so that no change falls between two answers. */
final class HostState {

    /** The state without a running Countly SDK. */
    static final HostState NONE = new HostState(false, false, false, null, null);

    /** True when the SDK is initialized and the server did not turn tracking off. */
    final boolean isRunning;
    /** True when the "apm" consent is given or not required. */
    final boolean hasConsent;
    /** True when requests may be sent. */
    final boolean mayRequest;
    /** The current device ID, or null when there is none to report, as in temporary device ID mode. */
    @Nullable final String deviceId;
    /** How the consent ended so far, or null when the SDK does not tell. */
    @Nullable final ConsentCounts consentCounts;

    /** How often the consent ended, and why. */
    static final class ConsentCounts {
        final int removals;
        final int userChanges;
        final int removalsAtUserChange;

        /**
         * @param removals how often the app removed it
         * @param userChanges how often a device ID change without merge took it
         * @param removalsAtUserChange the removals at the last of those changes
         */
        ConsentCounts(int removals, int userChanges, int removalsAtUserChange) {
            this.removals = removals;
            this.userChanges = userChanges;
            this.removalsAtUserChange = removalsAtUserChange;
        }

        /**
         * @param other other counts of the same SDK
         * @return true when these were read before the others
         */
        boolean isBefore(ConsentCounts other) {
            return removals < other.removals || userChanges < other.userChanges;
        }
    }

    /**
     * @param isRunning see the field
     * @param hasConsent see the field
     * @param mayRequest see the field
     * @param deviceId see the field
     * @param consentCounts see the field
     */
    HostState(boolean isRunning, boolean hasConsent, boolean mayRequest, @Nullable String deviceId, @Nullable ConsentCounts consentCounts) {
        this.isRunning = isRunning;
        this.hasConsent = hasConsent;
        this.mayRequest = mayRequest;
        this.deviceId = deviceId;
        this.consentCounts = consentCounts;
    }

    /** @return true when signals may be recorded */
    boolean mayRecord() {
        return isRunning && hasConsent;
    }
}
