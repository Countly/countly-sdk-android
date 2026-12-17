package ly.count.android.sdk.otel;

import androidx.annotation.Nullable;

/** What the Countly SDK says at one moment, so that no change falls between two answers. */
final class HostState {

    /** The state without a running Countly SDK. */
    static final HostState NONE = new HostState(false, false, null);

    /** True when signals may be recorded: the SDK is initialized, tracking is on and the "apm" consent is given or not required. */
    final boolean mayRecord;
    /** True when requests may be sent. */
    final boolean mayRequest;
    /** The current device ID, or null when there is none to report, as in temporary device ID mode. */
    @Nullable final String deviceId;

    /**
     * @param mayRecord see the field
     * @param mayRequest see the field
     * @param deviceId see the field
     */
    HostState(boolean mayRecord, boolean mayRequest, @Nullable String deviceId) {
        this.mayRecord = mayRecord;
        this.mayRequest = mayRequest;
        this.deviceId = deviceId;
    }
}
