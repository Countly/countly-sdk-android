package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.sdk.resources.Resource;

/**
 * The resource of everything that is recorded under one device ID and one consent. What is recorded without an ID, as in
 * temporary device ID mode, shares a stamp too, and gets the ID that ends the mode.
 */
final class Stamp {

    /** The device ID and the resource that has it. */
    private static final class Identity {
        @NonNull final String deviceId;
        @NonNull final Resource resource;

        /**
         * @param deviceId the device ID
         * @param resource the resource that has it
         */
        Identity(@NonNull String deviceId, @NonNull Resource resource) {
            this.deviceId = deviceId;
            this.resource = resource;
        }
    }

    @NonNull final ConsentPeriod period;
    @Nullable private volatile Identity identity = null;

    /** @param period the consent it is recorded with */
    Stamp(@NonNull ConsentPeriod period) {
        this.period = period;
    }

    /** @return true once it has a device ID */
    boolean hasDeviceId() {
        return identity != null;
    }

    /**
     * @param deviceId a device ID, or null for none
     * @return true when it is the stamp's, or when neither has one
     */
    boolean isOf(@Nullable String deviceId) {
        Identity known = identity;
        return known == null ? deviceId == null : known.deviceId.equals(deviceId);
    }

    /**
     * Gives the stamp its device ID, once.
     *
     * @param deviceId the device ID
     * @param resource the resource that has it
     */
    void setDeviceId(@NonNull String deviceId, @NonNull Resource resource) {
        identity = new Identity(deviceId, resource);
    }

    /** @return the resource. Nothing is sent before it has one. */
    @NonNull Resource resource() {
        Identity known = identity;
        if (known == null) {
            throw new IllegalStateException("the entry has no device ID yet");
        }
        return known.resource;
    }
}
