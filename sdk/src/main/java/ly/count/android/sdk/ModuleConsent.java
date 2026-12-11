package ly.count.android.sdk;

import android.content.Intent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ModuleConsent extends ModuleBase implements ConsentProvider {
    Consent consentInterface = null;

    //a list of valid feature names that are used for checking
    protected static final String[] validFeatureNames = {
        Countly.CountlyFeatureNames.sessions,
        Countly.CountlyFeatureNames.events,
        Countly.CountlyFeatureNames.views,
        Countly.CountlyFeatureNames.location,
        Countly.CountlyFeatureNames.crashes,
        Countly.CountlyFeatureNames.attribution,
        Countly.CountlyFeatureNames.users,
        Countly.CountlyFeatureNames.push,
        Countly.CountlyFeatureNames.starRating,
        Countly.CountlyFeatureNames.remoteConfig,
        Countly.CountlyFeatureNames.apm,
        Countly.CountlyFeatureNames.feedback,
        Countly.CountlyFeatureNames.clicks,
        Countly.CountlyFeatureNames.scrolls,
        Countly.CountlyFeatureNames.content,
        Countly.CountlyFeatureNames.metrics,
        Countly.CountlyFeatureNames.sessionReplay
    };

    public enum ConsentChangeSource {ChangeConsentCall, DeviceIDChangedNotMerged}

    //read from every logging thread by the log gathering, through getConsentSilently
    protected volatile boolean requiresConsent = false;

    final Map<String, Boolean> featureConsentValues = new HashMap<>();
    private final Map<String, String[]> groupedFeatures = new HashMap<>();

    ModuleConsent(@NonNull final Countly cly, @NonNull final CountlyConfig config) {
        super(cly, config);
        consentProvider = this;
        config.consentProvider = this;
        L.v("[ModuleConsent] constructor, Initialising");
        //the value ModuleConfiguration resolved for THIS instance (developer config plus the stored server
        //behaviour settings), not the shared config object, which the SDK no longer writes to
        final boolean resolvedRequiresConsent = cly.moduleConfiguration.currentVRequiresConsent;
        L.i("[ModuleConsent] Is consent required? [" + resolvedRequiresConsent + "]");

        //setup initial consent data structure
        //initialize all features to "false"
        for (String featureName : validFeatureNames) {
            featureConsentValues.put(featureName, false);
        }

        //Session Replay's consent is given in the init config also when consent is not required
        if (!resolvedRequiresConsent && (config.enableAllConsents || (config.enabledFeatureNames != null && Arrays.asList(config.enabledFeatureNames).contains(Countly.CountlyFeatureNames.sessionReplay)))) {
            featureConsentValues.put(Countly.CountlyFeatureNames.sessionReplay, true);
        }

        //react to given consent during init
        if (resolvedRequiresConsent) {
            requiresConsent = resolvedRequiresConsent;
            if (config.enabledFeatureNames == null && !config.enableAllConsents) {
                L.i("[ModuleConsent] constructor, Consent has been required but no consent was given during init");
            } else {

                if (config.enableAllConsents) {
                    //set all consent values to "true"
                    L.i("[ModuleConsent] constructor, Giving consent for all features");
                    for (String featureName : validFeatureNames) {
                        featureConsentValues.put(featureName, true);
                    }
                } else {
                    //set provided consent values
                    L.i("[ModuleConsent] constructor, Giving consent for features named: [" + Arrays.toString(config.enabledFeatureNames) + "]");
                    for (String providedFeature : config.enabledFeatureNames) {
                        featureConsentValues.put(providedFeature, true);
                    }
                }
            }
        }

        consentInterface = new Consent();
    }

    public boolean getConsent(@NonNull final String featureName) {
        return getConsentInternal(featureName);
    }

    /** Reads the consent without logging, see {@link ConsentProvider#getConsentSilently(String)}. */
    @Override
    public boolean getConsentSilently(@NonNull final String featureName) {
        if (Countly.CountlyFeatureNames.sessionReplay.equals(featureName)) {
            // never implied: Session Replay records only after its own consent, also when consent is not required
            return getConsentTrue(featureName);
        }
        return !requiresConsent || getConsentTrue(featureName);
    }

    public boolean anyConsentGiven() {
        if (!requiresConsent) {
            //no consent required - all consent given
            return true;
        }

        for (String key : featureConsentValues.keySet()) {
            if (getConsentTrue(key)) {
                return true;
            }
        }
        return false;
    }

    boolean getConsentInternal(@Nullable final String featureName) {
        if (featureName == null) {
            L.e("[ModuleConsent] getConsentInternal, Can't call this with a 'null' feature name!");
            return false;
        }

        final boolean returnValue = getConsentSilently(featureName);
        if (requiresConsent) {
            L.v("[ModuleConsent] getConsentInternal, Returning consent for feature named: [" + featureName + "] [" + returnValue + "]");
        }
        return returnValue;
    }

    /**
     * Returns the true internally set value
     *
     * @param featureName
     */
    private boolean getConsentTrue(@NonNull final String featureName) {
        Boolean returnValue = featureConsentValues.get(featureName);

        if (returnValue == null) {
            returnValue = false;
        }

        return returnValue;
    }

    /**
     * Print the consent values of all features
     */
    public void checkAllConsentInternal() {
        L.d("[ModuleConsent] checkAllConsentInternal, consentRequired: [" + requiresConsent + "]");
        //make sure push consent has been added to the feature map
        getConsent(Countly.CountlyFeatureNames.push);

        StringBuilder sb = new StringBuilder();

        for (String key : featureConsentValues.keySet()) {
            sb.append("Feature named [").append(key).append("], consent value: [").append(featureConsentValues.get(key)).append("]\n");
        }

        L.d("[ModuleConsent] checkAllConsentInternal, Current consent state: [" + sb + "]");
    }

    /**
     * Special things needed to be done during setting push consent
     *
     * @param consentValue The value of push consent
     */
    void doPushConsentSpecialAction(final boolean consentValue) {
        L.d("[ModuleConsent] doPushConsentSpecialAction, consentValue: [" + consentValue + "]");
        // Push is owned process-wide by the default instance. setConsentPush gates the store write; the
        // broadcast is gated here because CountlyPush reacts to it by registering the DEFAULT's token.
        _cly.countlyStore.setConsentPush(consentValue);
        if (!_cly.storageNamespace_.isEmpty()) {
            L.d("[ModuleConsent] doPushConsentSpecialAction, named instance does not own push, skipping the process-global consent broadcast");
            return;
        }
        //addressed to this app: an implicit broadcast never reaches the not exported receiver when the app targets API 34+
        Intent consentIntent = new Intent(Countly.CONSENT_BROADCAST);
        consentIntent.setPackage(_cly.context_.getPackageName());
        _cly.context_.sendBroadcast(consentIntent);
    }

    /**
     * Check if the given name is a valid feature name
     *
     * @param name the name of the feature to be tested if it is valid
     * @return returns true if value is contained in feature name array
     */
    private boolean isValidFeatureName(@Nullable final String name) {
        for (String fName : validFeatureNames) {
            if (fName.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Prepare the current feature state into a json format
     *
     * @param features the names of features that are about to be changed
     * @return provided consent changes in json format
     */
    private @NonNull String formatConsentState(@NonNull final Map<String, Boolean> features) {
        StringBuilder preparedConsent = new StringBuilder();
        preparedConsent.append("{");

        boolean commaAdded = false;

        for (Map.Entry<String, Boolean> entry : features.entrySet()) {
            if (commaAdded) {
                preparedConsent.append(",");
            } else {
                commaAdded = true;
            }

            preparedConsent.append('"');
            preparedConsent.append(entry.getKey());
            preparedConsent.append('"');
            preparedConsent.append(':');
            preparedConsent.append(entry.getValue());
        }

        preparedConsent.append("}");

        return preparedConsent.toString();
    }

    /**
     * Sends the current consent state, as init does, while consent is required
     */
    void sendConsentStateInternal() {
        if (!requiresConsent) {
            return;
        }

        String formattedConsentState = formatConsentState(featureConsentValues);
        L.d("[ModuleConsent] sendConsentStateInternal, Sending the current consent state: [" + formattedConsentState + "]");
        requestQueueProvider.sendConsentChanges(formattedConsentState);
    }

    void setConsentInternal(@Nullable final String[] featureNames, final boolean isConsentGiven, final ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] setConsentInternal, featureNames: [" + Arrays.toString(featureNames) + "] to value: [" + isConsentGiven + "], changeSource: [" + changeSource + "]");
        if (!requiresConsent) {
            setSessionReplayConsentNotRequired(featureNames, isConsentGiven, changeSource);
            L.i("[ModuleConsent] setConsentInternal, Consent is not required, ignoring the call for the other features");
            return;
        }

        if (featureNames == null) {
            L.w("[ModuleConsent] setConsentInternal, Calling setConsent with null featureNames!");
            healthTracker.recordLogCode("w402");
            return;
        }

        List<String> consentThatWillChange = new ArrayList<>(featureNames.length);
        Map<String, Boolean> consentUpdateMap = new ConcurrentHashMap<>();

        for (String featureName : featureNames) {
            if (!isValidFeatureName(featureName)) {
                L.w("[ModuleConsent] setConsentInternal, Given feature: [" + featureName + "] is not a valid name, ignoring it");
                healthTracker.recordLogCode("w402");
                continue;
            }

            if (getConsentTrue(featureName) != isConsentGiven) {
                //if the current consent does not match the one give, add it to the list
                consentThatWillChange.add(featureName);
                //set new consent values later because some modules need to do operation before changing consent
                consentUpdateMap.put(featureName, isConsentGiven);
            }
        }

        for (ModuleBase module : _cly.modules) {
            module.consentWillChange(consentThatWillChange, isConsentGiven);
        }

        featureConsentValues.putAll(consentUpdateMap);

        if (isConsentGiven && !consentThatWillChange.isEmpty()) {
            L.releaseConsentedLogLines();
        }

        for (ModuleBase module : _cly.modules) {
            module.onConsentChanged(consentThatWillChange, isConsentGiven, changeSource);
        }

        if (isConsentGiven || !changeSource.equals(ConsentChangeSource.DeviceIDChangedNotMerged)) {
            //send consent changes
            String formattedConsentState = formatConsentState(featureConsentValues);
            L.v("[ModuleConsent] setConsentInternal, Sending consent changes: [" + formattedConsentState + "]");
            requestQueueProvider.sendConsentChanges(formattedConsentState);

            ModuleContent contentModule = _cly.moduleContent;
            if (contentModule != null) {
                contentModule.onContentTrigger(ContentTriggers.Trigger.of(ContentTriggers.KEY_CONSENT));
            }
        }
    }

    /**
     * Gives or withdraws Session Replay's consent while consent is not required, as it is never implied, and tells the
     * server its new value
     *
     * @param featureNames the features the call names; nothing happens unless they name Session Replay
     * @param isConsentGiven true to give the consent
     * @param changeSource why the consent changes; a new device ID without a merge sends nothing
     */
    private void setSessionReplayConsentNotRequired(@Nullable final String[] featureNames, final boolean isConsentGiven, final ConsentChangeSource changeSource) {
        String sessionReplay = Countly.CountlyFeatureNames.sessionReplay;
        if (featureNames == null || !Arrays.asList(featureNames).contains(sessionReplay) || getConsentTrue(sessionReplay) == isConsentGiven) {
            return;
        }

        L.d("[ModuleConsent] setSessionReplayConsentNotRequired, consent is not required, setting the Session Replay consent to: [" + isConsentGiven + "]");
        List<String> delta = Collections.singletonList(sessionReplay);
        for (ModuleBase module : _cly.modules) {
            module.consentWillChange(delta, isConsentGiven);
        }
        featureConsentValues.put(sessionReplay, isConsentGiven);
        for (ModuleBase module : _cly.modules) {
            module.onConsentChanged(delta, isConsentGiven, changeSource);
        }
        if (isConsentGiven || !changeSource.equals(ConsentChangeSource.DeviceIDChangedNotMerged)) {
            requestQueueProvider.sendConsentChanges(sessionReplayConsentState());
        }
    }

    /**
     * Session Replay's consent alone, as it is sent while consent is not required
     *
     * @return the consent state in json format
     */
    private @NonNull String sessionReplayConsentState() {
        return "{\"" + Countly.CountlyFeatureNames.sessionReplay + "\":" + getConsentTrue(Countly.CountlyFeatureNames.sessionReplay) + "}";
    }

    /**
     * Remove the consent of a feature
     *
     * @param featureNames the names of features for which consent should be removed
     */
    public void removeConsentInternal(@Nullable final String[] featureNames, final ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] removeConsentInternal, featureNames: [" + Arrays.toString(featureNames) + "], changeSource: [" + changeSource + "]");
        setConsentInternal(featureNames, false, changeSource);
    }

    /**
     * Remove consent for all features
     */
    public void removeConsentAllInternal(final ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] removeConsentAllInternal, changeSource: [" + changeSource + "]");
        removeConsentInternal(validFeatureNames, changeSource);
    }

    @Override
    void initFinished(@NonNull final CountlyConfig config) {
        L.d("[ModuleConsent] initFinished, requiresConsent: [" + requiresConsent + "]");
        if (requiresConsent) {
            //do appropriate action regarding the current consent state

            //remove persistent push flag if no push consent was set
            doPushConsentSpecialAction(getConsentTrue(Countly.CountlyFeatureNames.push));

            //send 'after init' consent state
            String formattedConsentState = formatConsentState(featureConsentValues);
            L.d("[ModuleConsent] initFinished, Sending consent changes after init: [" + formattedConsentState + "]");
            requestQueueProvider.sendConsentChanges(formattedConsentState);

            if (L.logEnabled()) {
                checkAllConsentInternal();
            }
        } else {
            if (!config.disableStoringDefaultPushConsent) {
                //if consent is not required, we need to make sure that the push consent is set to true
                //so that the "getConsentPushNoInit" returns true
                doPushConsentSpecialAction(true);
            }
            if (getConsentTrue(Countly.CountlyFeatureNames.sessionReplay)) {
                L.d("[ModuleConsent] initFinished, consent is not required, sending the Session Replay consent given in the init config");
                requestQueueProvider.sendConsentChanges(sessionReplayConsentState());
            }
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        //Reached on the main thread from the server-config response, so a teardown can have nulled
        //moduleConfiguration in between; keep the current value rather than crashing on a dying instance.
        ModuleConfiguration configurationModule = _cly.moduleConfiguration;
        if (configurationModule != null) {
            requiresConsent = configurationModule.currentVRequiresConsent;
        } else {
            L.w("[ModuleConsent] onSdkConfigurationChanged, the configuration module is gone, keeping the current requiresConsent value");
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] onConsentChanged, consentChangeDelta: [" + consentChangeDelta + "], newConsent: [" + newConsent + "], changeSource: [" + changeSource + "]");
        if (consentChangeDelta.contains(Countly.CountlyFeatureNames.push)) {
            //handle push consent changes
            if (!newConsent) {
                //the server drops the token with the consent, so giving it again must send the token again
                _cly.resetPushTokenDebounce();
            }
            doPushConsentSpecialAction(newConsent);
        }
    }

    @Override
    void halt() {
        consentInterface = null;
    }

    public class Consent {
        /**
         * Print the consent values of all features
         */
        public void checkAllConsent() {
            L.i("[Countly] checkAllConsent");
            synchronized (_cly) {
                L.i("[Consent] calling checkAllConsent");

                checkAllConsentInternal();
            }
        }

        /**
         * Get the current consent state of a feature
         *
         * @param featureName the name of a feature for which consent should be checked
         * @return the consent value
         */
        public boolean getConsent(@Nullable final String featureName) {
            L.i("[Countly] getConsent, featureName: [" + featureName + "]");
            synchronized (_cly) {
                return getConsentInternal(featureName);
            }
        }

        /**
         * Remove consent for all features
         */
        public void removeConsentAll() {
            L.i("[Countly] removeConsentAll");
            synchronized (_cly) {
                removeConsentAllInternal(ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Remove the consent of a feature
         *
         * @param featureNames the names of features for which consent should be removed
         */
        public void removeConsent(@Nullable final String[] featureNames) {
            L.i("[Countly] removeConsent");
            synchronized (_cly) {
                removeConsentInternal(featureNames, ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Gives consent for all features
         */
        public void giveConsentAll() {
            synchronized (_cly) {
                L.i("[Consent] Giving consent for all features");

                setConsentInternal(validFeatureNames, true, ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Give the consent to a feature
         *
         * @param featureNames the names of features for which consent should be given
         */
        public void giveConsent(@Nullable final String[] featureNames) {
            L.i("[Countly] giveConsent");
            synchronized (_cly) {
                setConsentInternal(featureNames, true, ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Set the consent of a feature
         *
         * @param featureNames feature names for which consent should be changed
         * @param isConsentGiven the consent value that should be set
         */
        public void setConsent(@Nullable final String[] featureNames, final boolean isConsentGiven) {
            L.i("[Countly] setConsent");
            synchronized (_cly) {
                setConsentInternal(featureNames, isConsentGiven, ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Set the consent of a feature group
         *
         * @param groupName name of the consent group
         * @param isConsentGiven the value that should be set for this consent group
         */
        public void setConsentFeatureGroup(@Nullable final String groupName, final boolean isConsentGiven) {
            L.i("[Countly] setConsentFeatureGroup, groupName: [" + groupName + "], isConsentGiven: [" + isConsentGiven + "]");
            synchronized (_cly) {
                if (!groupedFeatures.containsKey(groupName)) {
                    L.d("[Countly] setConsentFeatureGroup, Trying to set consent for a unknown feature group: [" + groupName + "]");

                    return;
                }

                setConsentInternal(groupedFeatures.get(groupName), isConsentGiven, ConsentChangeSource.ChangeConsentCall);
            }
        }

        /**
         * Group multiple features into a feature group
         *
         * @param groupName name of the consent group
         * @param features array of feature to be added to the consent group
         */
        public void createFeatureGroup(@Nullable final String groupName, @Nullable final String[] features) {
            L.i("[Countly] createFeatureGroup, groupName: [" + groupName + "], features: [" + Arrays.toString(features) + "]");
            synchronized (_cly) {
                groupedFeatures.put(groupName, features);
            }
        }
    }
}
