package ly.count.android.sdk;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ModuleDeviceId extends ModuleBase implements OpenUDIDProvider, DeviceIdProvider {
    boolean exitTempIdAfterInit = false;
    boolean cleanupTempIdAfterInit = false;

    ly.count.android.sdk.DeviceId deviceIdInstance;

    DeviceId deviceIdInterface;

    ModuleDeviceId(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleDeviceId] Initialising");

        boolean customIDWasProvided = config.deviceID != null;

        if (config.clearStoredDeviceId) {
            clearStoredDeviceId();
        }

        if (config.temporaryDeviceIdEnabled && !customIDWasProvided) {
            //if we want to use temporary ID mode and no developer custom ID is provided
            //then we override that custom ID to set the temporary mode
            config.deviceID = ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId;
        }

        deviceIdInstance = new ly.count.android.sdk.DeviceId(config.deviceID, config.storageProvider, L, this);

        config.deviceIdProvider = this;

        boolean temporaryDeviceIdIsCurrentlyEnabled = deviceIdInstance.isTemporaryIdModeEnabled();
        L.d("[ModuleDeviceId] [TemporaryDeviceId] Temp ID should be enabled[" + config.temporaryDeviceIdEnabled + "] Currently enabled: [" + temporaryDeviceIdIsCurrentlyEnabled + "]");

        if (temporaryDeviceIdIsCurrentlyEnabled && customIDWasProvided) {
            //if a custom ID was provided and we are still in temporary ID mode
            //it means the we had tempID mode at the previous app end
            //exit tempID after init finished
            L.d("[ModuleDeviceId] [TemporaryDeviceId] Decided we have to exit temporary device ID mode, mode enabled: [" + config.temporaryDeviceIdEnabled + "], custom Device ID Set: [" + customIDWasProvided + "]");

            exitTempIdAfterInit = true;
        } else {
            if (!temporaryDeviceIdIsCurrentlyEnabled) {
                //if temp ID mode is not enabled then there should also be no temp ID requests in the RQ
                //note to perform queue cleanup
                cleanupTempIdAfterInit = true;
            }
        }

        deviceIdInterface = new DeviceId();
    }

    /**
     * Forgets the device ID that previous SDK runs stored. The generated ID cache is cleared as well, otherwise a
     * regenerated OPEN_UDID would come back with the same value as before and the clearing would look like it did
     * nothing.
     */
    private void clearStoredDeviceId() {
        L.w("[ModuleDeviceId] clearStoredDeviceId, clearing the stored device ID, a new one will be resolved for this init");

        storageProvider.setDeviceIDAndType(null, null);
        _cly.context_.getSharedPreferences(CountlyStore.namespacedName(PREFS_NAME, _cly.storageNamespace_), Context.MODE_PRIVATE).edit().remove(PREF_KEY).apply();
    }

    /**
     * Gives the requests that were recorded in temporary ID mode the real device ID and its type, as one step against
     * the requests sent and recorded meanwhile.
     *
     * @param targetDeviceId the real device ID, not encoded. Stored requests hold it percent-encoded, like every other value
     */
    private void replaceTempIDWithRealIDinRQ(@NonNull String targetDeviceId) {
        final String temporaryIdTag = "&device_id=" + ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId;
        final String newIdTag = "&device_id=" + UtilsNetworking.urlEncodeString(targetDeviceId);
        final String temporaryTypeTag = "&t=" + DeviceIdType.TEMPORARY_ID.requestValue;
        final String newTypeTag = "&t=" + deviceIdInstance.getType().requestValue;

        requestQueueProvider.rewriteStoredRequests(storedRequests -> {
            boolean foundOne = false;
            List<String> rewritten = new ArrayList<>(storedRequests.length);
            for (String storedRequest : storedRequests) {
                if (!storedRequest.contains(temporaryIdTag)) {
                    rewritten.add(storedRequest);
                    continue;
                }

                L.d("[ModuleDeviceId] [exitTemporaryIdMode] Found a tag to replace in: [" + storedRequest + "]");
                foundOne = true;
                String withRealId = storedRequest.replace(temporaryIdTag, newIdTag);
                //a request that an SDK version without the type stored gets it here
                rewritten.add(withRealId.contains(temporaryTypeTag) ? withRealId.replace(temporaryTypeTag, newTypeTag) : withRealId + newTypeTag);
            }
            return foundOne ? rewritten : null;
        });
    }

    void exitTemporaryIdMode(@NonNull String deviceId) {
        L.d("[ModuleDeviceId] Calling exitTemporaryIdMode");

        if (!_cly.isInitialized()) {
            throw new IllegalStateException("init must be called before exitTemporaryIdMode");
        }

        //Sibling modules come through _cly and teardown nulls those fields. Each is read once into a local -
        //reading the field twice could return null after the check - and a module that is already gone only
        //costs its own follow-up step. Exiting temporary mode itself still happens, because the stored ID is
        //what the developer asked to change.
        ModuleConfiguration configurationModule = sibling(_cly.moduleConfiguration);
        ModuleRemoteConfig remoteConfigModule = sibling(_cly.moduleRemoteConfig);
        ModuleHealthCheck healthCheckModule = sibling(_cly.moduleHealthCheck);

        //start by changing stored ID
        deviceIdInstance.changeToCustomId(deviceId);

        // trigger fetching if the temp id given on init
        if (configurationModule != null) {
            configurationModule.fetchConfigFromServer(_cly.config_);
        } else {
            L.w("[ModuleDeviceId] exitTemporaryIdMode, the configuration module is gone, not re-fetching the server config");
        }

        // Resume the content zone now that a real device ID is set again. The config re-fetch above
        // only notifies modules when a value changes, so an unchanged (still enabled) content-zone
        // value would otherwise leave the zone torn down after exiting temporary mode. This runs only
        // here (not on a generic device ID change), so a plain changeWithoutMerge does not re-arm it.
        ModuleContent contentModule = sibling(_cly.moduleContent);
        if (contentModule != null) {
            contentModule.resumeContentZoneAfterTemporaryIdExit();
        }

        //update stored request for ID change to use this new ID
        replaceTempIDWithRealIDinRQ(deviceId);

        //update remote config_ values if automatic update is enabled
        if (remoteConfigModule != null) {
            remoteConfigModule.RCAutomaticDownloadTrigger(false);
        } else {
            L.w("[ModuleDeviceId] exitTemporaryIdMode, the remote config module is gone, not triggering a download");
        }

        _cly.requestQueue().attemptToSendStoredRequests();

        // trigger sending if the temp id given on init
        if (healthCheckModule != null) {
            healthCheckModule.sendHealthCheck();
        } else {
            L.w("[ModuleDeviceId] exitTemporaryIdMode, the health check module is gone, not sending a health check");
        }
    }

    /**
     * Changes current device id type to the one specified in parameter. Closes current session and
     * reopens new one with new id. Doesn't merge user profiles on the server
     *
     * @param deviceId Optional device ID for a case when type = DEVELOPER_SPECIFIED
     */
    void changeDeviceIdWithoutMergeInternal(@NonNull String deviceId) {
        if (isTemporaryIdEnabled() && deviceId.equals(ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId)) {
            // we already are in temporary mode and we want to set temporary mode
            // in this case we just ignore the request since nothing has to be done
            return;
        }

        if (deviceIdInstance.getCurrentId().equals(deviceId)) {
            //if we are attempting to change the device ID to the same ID, do nothing
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMergeInternal, We are attempting to change the device ID to the same ID, request will be ignored");
            return;
        }

        if (isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems()) {
            // we are about to exit temporary ID mode
            // because of the previous check, we know that the new type is a different one
            // we just call our method for exiting it
            // we don't end the session, we just update the device ID and connection queue
            exitTemporaryIdMode(deviceId);
            return;
        }

        // we are either making a simple ID change or entering temporary mode
        // in both cases we act the same as the temporary ID requests will be updated with the final ID later

        //an open model call belongs to the user who started it
        ModuleAi aiModule = sibling(_cly.moduleAi);
        if (aiModule != null) {
            aiModule.recordOpenTimers();
        }

        //Every sibling module is read once into a local - reading a field twice could return null after the
        //check - and each step is skipped on its own. The device ID change itself still goes through, because
        //that is what the developer asked for; only the follow-up work a missing module owned is dropped.
        ModuleViews viewsModule = sibling(_cly.moduleViews);
        ModuleRequestQueue requestQueueModule = sibling(_cly.moduleRequestQueue);
        ModuleUserProfile userProfileModule = sibling(_cly.moduleUserProfile);
        ModuleRemoteConfig remoteConfigModule = sibling(_cly.moduleRemoteConfig);
        ModuleSessions sessionsModule = sibling(_cly.moduleSessions);
        ModuleConsent consentModule = sibling(_cly.moduleConsent);
        ModuleRatings ratingsModule = sibling(_cly.moduleRatings);
        ModuleConfiguration configurationModule = sibling(_cly.moduleConfiguration);

        //the running views are the ones of the previous user, and their ends are flushed with the other events
        if (viewsModule != null) {
            viewsModule.stopAllViewsInternal(null);
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the views module is gone, not stopping the running views");
        }

        //force flush events so that they are associated correctly
        if (requestQueueModule != null) {
            requestQueueModule.sendEventsIfNeeded(true);
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the request queue module is gone, not flushing events");
        }

        //send user profile data because we are flushing the event queue
        if (userProfileModule != null) {
            userProfileModule.saveInternal();
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the user profile module is gone, not saving pending profile changes");
        }

        //update remote config_ values after id change if automatic update is enabled
        if (remoteConfigModule != null) {
            remoteConfigModule.clearAndDownloadAfterIdChange();
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the remote config module is gone, not clearing remote config");
        }

        if (sessionsModule != null && sessionsModule.automaticSessionTrackingEnabled()) {
            //if automatic session tracking is active, end the current session
            sessionsModule.endSessionInternal(); // this will check consent
        }

        if (configurationModule != null) {
            configurationModule.stopLogGatheringForDeviceIdChange();
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the configuration module is gone, not stopping log gathering");
        }

        //remove all consent
        if (consentModule != null) {
            consentModule.removeConsentAllInternal(ModuleConsent.ConsentChangeSource.DeviceIDChangedNotMerged);
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the consent module is gone, not removing consent");
        }

        if (deviceId.equals(ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId)) {
            // entering temp ID mode
            deviceIdInstance.enterTempIDMode();
        } else {
            // setting a custom device ID
            deviceIdInstance.changeToCustomId(deviceId);
        }

        //clear automated star rating session values because now we have a new user
        if (ratingsModule != null) {
            ratingsModule.clearAutomaticStarRatingSessionCountInternal();
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the ratings module is gone, not clearing the star rating session count");
        }
        _cly.notifyDeviceIdChange(true);

        //the server can have other settings for the new user. They wait for the decision of a user who is undecided, which the consent
        //module knows only now
        if (configurationModule != null) {
            configurationModule.fetchConfigFromServer(_cly.config_);
        } else {
            L.w("[ModuleDeviceId] changeDeviceIdWithoutMerge, the configuration module is gone, not fetching the settings of the new user");
        }

        //after the session of the new user began, as this is its first view
        if (viewsModule != null) {
            viewsModule.startViewOfShownActivity("[deviceIdChanged]");
        }
    }

    /**
     * Changes current device id to the one specified in parameter. Merges user profile with new id
     * (if any) with old profile.
     *
     * @param deviceId new device id
     */
    void changeDeviceIdWithMergeInternal(@NonNull String deviceId) {
        if (deviceId.isEmpty()) {
            L.w("[ModuleDeviceId] changeDeviceIdWithMergeInternal, provided device ID can't be empty string");
            healthTracker.recordLogCode("w601");
            return;
        }

        if (deviceIdInstance.getCurrentId().equals(deviceId)) {
            //if we are attempting to change the device ID to the same ID, do nothing
            L.w("[ModuleDeviceId] changeDeviceIdWithMergeInternal, We are attempting to change the device ID to the same ID, request will be ignored");
            return;
        }

        if (isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems()) {
            //if we are in temporary ID mode or
            //at some moment have enabled temporary mode

            if (deviceId.equals(ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId)) {
                //if we want to enter temporary ID mode
                //just exit, nothing to do

                L.w("[ModuleDeviceId, changeDeviceId] About to enter temporary ID mode when already in it");

                return;
            }

            // if a developer supplied ID is provided
            //we just exit this mode and set the id to the provided one
            exitTemporaryIdMode(deviceId);
        } else {
            //we are not in temporary mode, nothing special happens
            // we are either making a simple ID change or entering temporary mode
            // in both cases we act the same as the temporary ID requests will be updated with the final ID later

            //update remote config_ values after id change if automatic update is enabled
            ModuleRemoteConfig remoteConfigModule = sibling(_cly.moduleRemoteConfig);
            if (remoteConfigModule != null) {
                remoteConfigModule.clearAndDownloadAfterIdChange();
            } else {
                L.w("[ModuleDeviceId] changeDeviceIdWithMerge, the remote config module is gone, not clearing remote config");
            }
            requestQueueProvider.changeDeviceId(deviceId, deviceIdInstance.getCurrentId());
            deviceIdInstance.changeToCustomId(deviceId);
            _cly.notifyDeviceIdChange(false);
        }
    }

    private void setIDInternal(String newDeviceID) {
        if (Utils.isNullOrEmpty(newDeviceID)) {
            L.w("[ModuleDeviceId] setID, Empty id passed to setID method");
            healthTracker.recordLogCode("w601");
            return;
        }

        if (deviceIdInstance.getCurrentId() != null && deviceIdInstance.getCurrentId().equals(newDeviceID)) {
            L.w("[ModuleDeviceId] setID, Same id passed to setID method, ignoring");
            return;
        }

        DeviceIdType currentType = deviceIdInstance.getType();

        if (currentType.equals(DeviceIdType.DEVELOPER_SUPPLIED)) {
            // an ID was provided by the host app previously
            // we can assume that a device ID change with merge was executed previously
            // now we change it without merging
            changeDeviceIdWithoutMergeInternal(newDeviceID);
        } else {
            // SDK generated ID
            // we change device ID with merge so that data is combined
            changeDeviceIdWithMergeInternal(newDeviceID);
        }
    }

    @Override
    public void initFinished(@NonNull CountlyConfig config) {
        if (exitTempIdAfterInit) {
            L.i("[ModuleDeviceId, initFinished] Exiting temp ID at the end of init");
            exitTemporaryIdMode(config.deviceID);
        } else if (cleanupTempIdAfterInit) {
            L.i("[ModuleDeviceId, initFinished] Cleaning up potentially left temp ID requests in queue");
            String storedDevId = getDeviceId();

            if (storedDevId != null && !storedDevId.isEmpty()) {
                replaceTempIDWithRealIDinRQ(storedDevId);
            } else {
                L.w("[ModuleDeviceId, initFinished] Can't cleanup RQ, device ID is either null or empty [" + storedDevId + "]");
            }
        }
    }

    @Override
    void halt() {

    }

    public final static String PREF_KEY = "openudid"; // key of old impl, keeping because needs migration
    public final static String PREFS_NAME = "openudid_prefs";

    @Override @NonNull public String getUUID() {
        String retrievedID;

        // Namespace the legacy OpenUDID file the same way as the main store, so two instances do
        // not share (and regenerate over) one another's generated UUID. Default instance keeps the
        // legacy "openudid_prefs" file.
        SharedPreferences mPreferences = _cly.context_.getSharedPreferences(CountlyStore.namespacedName(PREFS_NAME, _cly.storageNamespace_), Context.MODE_PRIVATE);
        //Try to get the stored UUID from local preferences
        retrievedID = mPreferences.getString(PREF_KEY, null);
        if (retrievedID == null) //Not found if temp storage
        {
            L.d("[ModuleDeviceId] getUUID, Generating UUID");
            retrievedID = UUID.randomUUID().toString();

            final SharedPreferences.Editor e = mPreferences.edit();
            e.putString(PREF_KEY, retrievedID);
            e.apply();
        }

        L.d("[ModuleDeviceId] getUUID, retrievedID:[" + retrievedID + "]");

        return retrievedID;
    }

    @Override public @Nullable String getDeviceId() {
        return deviceIdInstance.getCurrentId();
    }

    @Override public boolean isTemporaryIdEnabled() {
        return deviceIdInstance.isTemporaryIdModeEnabled();
    }

    @Override public @NonNull ly.count.android.sdk.DeviceId getDeviceIdInstance() {
        return deviceIdInstance;
    }

    public class DeviceId {
        /**
         * Changes current device id to the one specified in parameter. Closes current session and
         * reopens new one with new id. Doesn't merge user profiles on the server
         *
         * @param deviceId New device ID
         */
        public void changeWithoutMerge(@Nullable String deviceId) {
            synchronized (_cly) {
                L.d("[DeviceId] Calling 'changeDeviceIdWithoutMerge'");

                if (ignoredAfterStop("[DeviceId] changeWithoutMerge")) {
                    return;
                }

                if (deviceId == null) {
                    L.w("[DeviceId] changeDeviceIdWithoutMerge, provided device ID value was 'null'. Request will be ignored");
                    healthTracker.recordLogCode("w601");
                    return;
                }

                changeDeviceIdWithoutMergeInternal(deviceId);
            }
        }

        /**
         * Changes current device id to the one specified in parameter. Merges user profile with new id
         * (if any) with old profile.
         *
         * @param deviceId new device id
         */
        public void changeWithMerge(@Nullable String deviceId) {
            synchronized (_cly) {
                L.d("[DeviceId] Calling 'changeDeviceIdWithMerge'");

                if (ignoredAfterStop("[DeviceId] changeWithMerge")) {
                    return;
                }

                if (deviceId == null) {
                    L.w("[DeviceId] changeDeviceIdWithMerge, provided device ID value was 'null'. Request will be ignored");
                    healthTracker.recordLogCode("w601");
                    return;
                }

                changeDeviceIdWithMergeInternal(deviceId);
            }
        }

        /**
         * Returns the device id used by countly for this device
         *
         * @return device ID
         */
        public String getID() {
            synchronized (_cly) {
                L.d("[DeviceId] Calling 'getDeviceID'");

                return getDeviceId();
            }
        }

        /**
         * Sets device ID according to the device ID Type.
         * If previous ID was Developer Supplied sets it without merge, otherwise with merge.
         *
         * @param newDeviceID device id to set
         */
        public void setID(String newDeviceID) {
            synchronized (_cly) {
                L.d("[DeviceId] Calling 'setID'");

                if (ignoredAfterStop("[DeviceId] setID")) {
                    return;
                }

                setIDInternal(newDeviceID);
            }
        }

        /**
         * Returns the type of the device ID used by countly for this device.
         *
         * @return device ID type
         */
        public DeviceIdType getType() {
            synchronized (_cly) {
                L.d("[DeviceId] Calling 'getDeviceIDType'");

                return deviceIdInstance.getType();
            }
        }

        /**
         * Go into temporary device ID mode
         */
        public void enableTemporaryIdMode() {
            synchronized (_cly) {
                L.i("[DeviceId] Calling 'enableTemporaryIdMode'");

                if (ignoredAfterStop("[DeviceId] enableTemporaryIdMode")) {
                    return;
                }

                changeDeviceIdWithoutMergeInternal(ly.count.android.sdk.DeviceId.temporaryCountlyDeviceId);
            }
        }
    }
}
