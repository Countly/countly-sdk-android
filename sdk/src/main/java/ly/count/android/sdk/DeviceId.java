package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class DeviceId {
    protected final static String temporaryCountlyDeviceId = "CLYTemporaryDeviceID";

    @Nullable
    private String id;

    @Nullable
    private DeviceIdType type;

    ModuleLog L;

    @NonNull
    StorageProvider storageProvider;

    @NonNull
    OpenUDIDProvider openUDIDProvider;

    protected DeviceId(@Nullable String providedId, @NonNull StorageProvider givenStorageProvider, @NonNull ModuleLog moduleLog, @NonNull OpenUDIDProvider openUDIDProvider) {
        assert givenStorageProvider != null;
        assert moduleLog != null;
        assert openUDIDProvider != null;

        if ("".equals(providedId)) {
            throw new IllegalStateException("Empty device ID is not a valid value, [" + providedId + "]");
        }

        storageProvider = givenStorageProvider;
        this.openUDIDProvider = openUDIDProvider;
        L = moduleLog;

        L.d("[DeviceId-int] initialising with values, device ID:[" + providedId + "]");

        //check if there wasn't a value set before. Read if from storage
        String storedId = storageProvider.getDeviceID();
        DeviceIdType storedType = retrieveStoredType();

        L.d("[DeviceId-int] The following values were stored, device ID:[" + storedId + "] type:[" + storedType + "]");

        if (storedId != null && storedType != null) {
            //values are set, just use them and ignore the provided ones
            id = storedId;
            type = storedType;
        } else {
            //if either the type or value are 'null'

            if (storedType == null && storedId != null) {
                // if we know that only the type is 'null'
                // that would mean that either there is no value or a old type is stored
                // In that case fallback to OPEN_UDID
                L.e("[DeviceId-int] init, device id type currently is 'null', falling back to OPEN_UDID");
                setAndStoreId(DeviceIdType.OPEN_UDID, storedId);
            }

            if (storedId == null) {
                // if we reach here then that means that either the value is 'null' or both value and type were 'null'
                // In this case we will regenerate the value and set the type accordingly

                if (providedId == null) {
                    //if the provided ID is 'null' then that means that a new ID must be generated
                    L.i("[DeviceId-int] Using UUID");
                    setAndStoreId(DeviceIdType.OPEN_UDID, openUDIDProvider.getUUID());
                } else if (providedId.equals(temporaryCountlyDeviceId)) {
                    L.i("[DeviceId-int] Entering temp ID mode");

                    setAndStoreId(DeviceIdType.TEMPORARY_ID, providedId);
                } else {
                    //it's a non null value that is not empty string
                    // use it as the developer provided device ID value

                    L.i("[DeviceId-int] Using dev provided ID");
                    setAndStoreId(DeviceIdType.DEVELOPER_SUPPLIED, providedId);
                }
            }
        }
    }

    /**
     * Retrieved stored device ID type
     *
     * @return The currently stored data type
     */
    @Nullable private DeviceIdType retrieveStoredType() {
        // Using strings is safer when it comes to extending Enum values list
        String typeString = storageProvider.getDeviceIDType();
        if (typeString == null) {
            return null;
        } else if (typeString.equals(DeviceIdType.DEVELOPER_SUPPLIED.toString())) {
            return DeviceIdType.DEVELOPER_SUPPLIED;
        } else if (typeString.equals(DeviceIdType.OPEN_UDID.toString())) {
            return DeviceIdType.OPEN_UDID;
        } else if (typeString.equals(DeviceIdType.TEMPORARY_ID.toString())) {
            return DeviceIdType.TEMPORARY_ID;
        } else {
            L.e("[DeviceId-int] device ID type can't be determined, [" + typeString + "]");
            return null;
        }
    }

    protected String getCurrentId() {
        assert id != null;
        assert type != null;

        if (id == null && type == DeviceIdType.OPEN_UDID) {
            //using UUID as a fallback
            id = openUDIDProvider.getUUID();
        }
        return id;
    }

    /**
     * Used only for tests
     *
     * @param setType
     * @param setId
     */
    @SuppressWarnings("SameParameterValue")
    protected void setId(@NonNull DeviceIdType setType, @NonNull String setId) {
        assert setId != null;
        assert setType != null;

        L.v("[DeviceId-int] setId, Device ID is " + setId + " (type " + setType + ")");
        this.type = setType;
        this.id = setId;
    }

    /**
     * If a value is provided, it will take precedence and will not matter what the type is
     *
     * @param deviceId
     */
    protected void changeToCustomId(@NonNull String deviceId) {
        assert deviceId != null;

        L.v("[DeviceId-int] changeToCustomId, current Device ID is [" + id + "] new ID is[" + deviceId + "]");
        setAndStoreId(DeviceIdType.DEVELOPER_SUPPLIED, deviceId);
    }

    protected void enterTempIDMode() {
        L.v("[DeviceId-int] enterTempIDMode");
        setAndStoreId(DeviceIdType.TEMPORARY_ID, ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId);
    }

    void setAndStoreId(@NonNull DeviceIdType setType, @NonNull String setDeviceId) {
        assert setType != null;
        assert setDeviceId != null;

        synchronized (this) {
            this.id = setDeviceId;
            this.type = setType;
        }

        storageProvider.setDeviceID(setDeviceId);
        storageProvider.setDeviceIDType(setType.toString());
    }

    /**
     * Returns the current type which would be returned to the developer
     *
     * @return Currently used device ID type
     */
    protected DeviceIdType getType() {
        assert type != null;

        return type;
    }

    /**
     * Returns the current device ID with its type. A change sets the two one after the other, so they are read together
     * under the same lock: a request never carries one user's ID with another's type.
     *
     * @return the current device ID and its type
     */
    synchronized Snapshot snapshot() {
        return new Snapshot(getCurrentId(), getType());
    }

    /**
     * A device ID together with its type, which a request is filed under
     */
    static final class Snapshot {
        @NonNull final String id;
        @NonNull final DeviceIdType type;

        /**
         * @param id the device ID
         * @param type the type of that device ID
         */
        Snapshot(@NonNull String id, @NonNull DeviceIdType type) {
            this.id = id;
            this.type = type;
        }
    }

    /**
     * Checks if temporary device ID mode is enabled by checking the currently set ID
     *
     * @return
     */
    protected boolean isTemporaryIdModeEnabled() {
        String id = getCurrentId();
        if (id == null) {
            return false;
        }

        return id.equals(temporaryCountlyDeviceId);
    }
}
