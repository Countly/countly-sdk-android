package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

public class ModuleLocation extends ModuleBase {

    boolean locationDisabled = false;
    String locationCountryCode = null;
    String locationCity = null;
    String locationGpsCoordinates = null;
    String locationIpAddress = null;
    Location locationInterface = null;
    //whether the server's settings allowed the location the last time, apart from the choice of the app
    private boolean allowedByServer;

    ModuleLocation(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleLocation] Initialising");

        allowedByServer = configProvider.getLocationTrackingEnabled();
        locationInterface = new Location();
    }

    void resetLocationValues() {
        locationCity = null;
        locationCountryCode = null;
        locationGpsCoordinates = null;
        locationIpAddress = null;
    }

    void sendCurrentLocationIfValid() {
        L.d("[ModuleLocation] Calling 'sendCurrentLocationIfValid'");

        if (locationDisabled || !consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            return;
        }

        if (!configProvider.getLocationTrackingEnabled()) {
            return;
        }

        if (locationCountryCode != null || locationCity != null || locationIpAddress != null || locationGpsCoordinates != null) {
            requestQueueProvider.sendLocation(locationDisabled, locationCountryCode, locationCity, locationGpsCoordinates, locationIpAddress);
        }
    }

    void disableLocationInternal() {
        L.d("[ModuleLocation] Calling 'disableLocationInternal'");

        //also without the consent, so that giving it later does not turn the location on
        locationDisabled = true;
        performLocationErasure();
    }

    void performLocationErasure() {
        resetLocationValues();
        requestQueueProvider.sendLocation(true, null, null, null, null);
    }

    void setLocationInternal(@Nullable String country_code, @Nullable String city, @Nullable String gpsCoordinates, @Nullable String ipAddress) {
        L.d("[ModuleLocation] Calling 'setLocationInternal'");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            return;
        }

        if (!configProvider.getLocationTrackingEnabled()) {
            L.d("[ModuleLocation] setLocationInternal, location tracking is disabled by server config, the location is ignored");
            return;
        }

        L.d("[ModuleLocation] Setting location parameters, cc[" + country_code + "] cy[" + city + "] gps[" + gpsCoordinates + "] ip[" + ipAddress + "]");

        keepLocation(country_code, city, gpsCoordinates, ipAddress);

        if ((country_code == null && city != null) || (city == null && country_code != null)) {
            L.w("[ModuleLocation] In \"setLocation\" both city and country code need to be set at the same time to be sent");
            healthTracker.recordLogCode("w700");
        }

        if (country_code != null || city != null || gpsCoordinates != null || ipAddress != null) {
            locationDisabled = false;
        }

        if (needsOwnRequest()) {
            //send as a separate request if either begin session was already send and we missed our first opportunity
            //or if consent for sessions is not given and our only option to send this is as a separate request
            requestQueueProvider.sendLocation(locationDisabled, locationCountryCode, locationCity, locationGpsCoordinates, locationIpAddress);
        } else {
            //will be sent a part of begin session
        }
    }

    private void keepLocation(@Nullable String countryCode, @Nullable String city, @Nullable String gpsCoordinates, @Nullable String ipAddress) {
        locationCountryCode = countryCode;
        locationCity = city;
        locationGpsCoordinates = gpsCoordinates;
        locationIpAddress = ipAddress;
    }

    /**
     * @return true when no begin session request is still to come that would carry the location
     */
    private boolean needsOwnRequest() {
        return _cly.isBeginSessionSent || !consentProvider.getConsent(Countly.CountlyFeatureNames.sessions) || !configProvider.getSessionTrackingEnabled();
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        if (config.disableLocation) {
            //disable location if needed
            disableLocationInternal();
        } else if (consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            //if we are not disabling location, check for other set values
            if (config.locationIpAddress != null || config.locationLocation != null || config.locationCity != null || config.locationCountyCode != null) {
                setLocationInternal(config.locationCountyCode, config.locationCity, config.locationLocation, config.locationIpAddress);
            }
        } else {
            //if no consent is given, perform location erasure
            performLocationErasure();
            if (configProvider.getLocationTrackingEnabled()) {
                //the location waits for its consent, no request has it before
                keepLocation(config.locationCountyCode, config.locationCity, config.locationLocation, config.locationIpAddress);
            }
        }
    }

    @Override
    void deviceIdChanged(boolean withoutMerge) {
        if (withoutMerge && !consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            //a location that waits for its consent belongs to the previous user
            resetLocationValues();
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        boolean wasAllowed = allowedByServer;
        allowedByServer = configProvider.getLocationTrackingEnabled();
        if (allowedByServer || !wasAllowed || locationDisabled) {
            return;
        }

        if (consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            performLocationErasure();
        } else {
            //the server has no location to erase, only the one that waits for its consent goes
            resetLocationValues();
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (consentChangeDelta.contains(Countly.CountlyFeatureNames.location)) {
            //sessions that get their consent at the same time carry the location
            boolean sessionsStartToo = consentChangeDelta.contains(Countly.CountlyFeatureNames.sessions) && configProvider.getSessionTrackingEnabled();
            if (!newConsent) {
                if (changeSource == ModuleConsent.ConsentChangeSource.DeviceIDChangedNotMerged) {
                    //the previous user keeps the location the server has
                    resetLocationValues();
                } else {
                    //if consent is about to be removed
                    performLocationErasure();
                }
            } else if (!sessionsStartToo && needsOwnRequest()) {
                sendCurrentLocationIfValid();
            }
        }
    }

    @Override
    void halt() {
        locationInterface = null;
    }

    public class Location {
        /**
         * Disable sending of location data. Erases server side saved location information.
         * It stays disabled when the consent for the location is given later.
         */
        public void disableLocation() {
            synchronized (_cly) {
                L.i("[Location] Calling 'disableLocation'");

                disableLocationInternal();
            }
        }

        /**
         * Set location parameters. If they are set before begin_session, they will be sent as part of it.
         * If they are set after, then they will be sent as a separate request.
         * If this is called after disabling location, it will enable it.
         *
         * @param countryCode ISO Country code for the user's country
         * @param city Name of the user's city
         * @param gpsCoordinates comma separate lat and lng values. For example, "56.42345,123.45325"
         * @param ipAddress ipAddress like "192.168.88.33"
         */
        public void setLocation(@Nullable String countryCode, @Nullable String city, @Nullable String gpsCoordinates, @Nullable String ipAddress) {
            synchronized (_cly) {
                L.i("[Location] Calling 'setLocation'");

                setLocationInternal(countryCode, city, gpsCoordinates, ipAddress);
            }
        }
    }
}
