package ly.count.android.sdk.internal;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import ly.count.android.sdk.DeviceIdType;

/** A device ID with its type: what is sent for a user names both */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class DeviceIdentity {
    /** The device ID */
    @NonNull public final String id;
    /** What kind of device ID it is */
    @NonNull public final DeviceIdType type;

    /**
     * A device ID with its type.
     *
     * @param id the device ID
     * @param type what kind of device ID it is
     */
    public DeviceIdentity(@NonNull String id, @NonNull DeviceIdType type) {
        this.id = id;
        this.type = type;
    }
}
