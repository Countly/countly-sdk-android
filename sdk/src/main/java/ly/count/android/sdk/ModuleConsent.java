package ly.count.android.sdk;

import android.content.Intent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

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
        Countly.CountlyFeatureNames.metrics
    };

    //these need answers of the server, so they wait until the user has decided, while the other features record
    private static final List<String> waitingFeatureNames = Arrays.asList(
        Countly.CountlyFeatureNames.remoteConfig,
        Countly.CountlyFeatureNames.content,
        Countly.CountlyFeatureNames.feedback,
        Countly.CountlyFeatureNames.starRating,
        Countly.CountlyFeatureNames.push
    );

    public enum ConsentChangeSource {ChangeConsentCall, DeviceIDChangedNotMerged}

    private enum Decision {NONE, GIVEN, REFUSED}

    //read from every logging thread by the log gathering, through getConsentSilently
    protected volatile boolean requiresConsent = false;

    final Map<String, Boolean> featureConsentValues = new HashMap<>();
    private final Map<String, String[]> groupedFeatures = new HashMap<>();

    //until then init itself acts on the requirement, also when a new value arrives while the modules finish
    private boolean actsOnRequirementChanges = false;

    final boolean tempConsentMode;
    //what the current user decided about the consent for all features, by the config or by a call
    private Decision decision;
    //read on every thread that records
    private final AtomicBoolean undecided = new AtomicBoolean(false);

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

        tempConsentMode = config.tempConsentModeEnabled;
        decision = givesAllConsents(config) ? Decision.GIVEN : Decision.NONE;
        //set here, as the modules built after this one ask for the consent in their constructors
        undecided.set(tempConsentMode && resolvedRequiresConsent && decision == Decision.NONE);

        //react to given consent during init
        if (resolvedRequiresConsent) {
            requiresConsent = resolvedRequiresConsent;
            if (givesNoConsent(config)) {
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

    /**
     * @param featureNames names of features, in any order
     * @return true when no feature is missing
     */
    private static boolean namesEveryFeature(@Nullable final String[] featureNames) {
        return featureNames != null && Arrays.asList(featureNames).containsAll(Arrays.asList(validFeatureNames));
    }

    /**
     * @param config the config of this instance
     * @return true when the config gives the consent for all features
     */
    private static boolean givesAllConsents(@NonNull final CountlyConfig config) {
        return config.enableAllConsents || namesEveryFeature(config.enabledFeatureNames);
    }

    /**
     * Checks the consent of the config. A list that leaves a feature out is reported and ignored in temporary consent mode.
     *
     * @param config the config of this instance
     * @return true when the config gives no consent
     */
    private boolean givesNoConsent(@NonNull final CountlyConfig config) {
        if (decision == Decision.GIVEN) {
            return false;
        }
        if (tempConsentMode && config.enabledFeatureNames != null) {
            L.w("[ModuleConsent] constructor, with temporary consent mode consent is given for all features at once only, ignoring the features of the config: [" + Arrays.toString(config.enabledFeatureNames) + "]");
            L.trackLogCode("w402");
            return true;
        }
        return config.enabledFeatureNames == null;
    }

    public boolean getConsent(@NonNull final String featureName) {
        if (undecided.get()) {
            return !waitingFeatureNames.contains(featureName);
        }
        return getConsentInternal(featureName);
    }

    /** Reads the consent without logging, see {@link ConsentProvider#getConsentSilently(String)}. */
    @Override
    public boolean getConsentSilently(@NonNull final String featureName) {
        return !requiresConsent || getConsentTrue(featureName);
    }

    public boolean anyConsentGiven() {
        if (!requiresConsent || undecided.get()) {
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

    @Override
    public boolean isConsentUndecided() {
        return undecided.get();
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
     * Sends the current consent state, as init does, while consent is required and the user has decided
     */
    void sendConsentStateInternal() {
        if (!requiresConsent || undecided.get()) {
            return;
        }

        String formattedConsentState = formatConsentState(featureConsentValues);
        L.d("[ModuleConsent] sendConsentStateInternal, Sending the current consent state: [" + formattedConsentState + "]");
        requestQueueProvider.sendConsentChanges(formattedConsentState);
    }

    void setConsentInternal(@Nullable final String[] featureNames, final boolean isConsentGiven, final ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] setConsentInternal, featureNames: [" + Arrays.toString(featureNames) + "] to value: [" + isConsentGiven + "], changeSource: [" + changeSource + "]");
        if (ignoredOrSettled(featureNames, isConsentGiven, changeSource)) {
            return;
        }
        if (!requiresConsent) {
            if (changeSource == ConsentChangeSource.DeviceIDChangedNotMerged) {
                //the server can require consent again, and the consents of the previous user must not count for the new one
                for (String featureName : validFeatureNames) {
                    featureConsentValues.put(featureName, false);
                }
            }
            L.i("[ModuleConsent] setConsentInternal, Consent is not required, ignoring the call");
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

            ModuleContent contentModule = sibling(_cly.moduleContent);
            if (contentModule != null) {
                contentModule.onContentTrigger(ContentTriggers.Trigger.of(ContentTriggers.KEY_CONSENT));
            }
        }

        if (isConsentGiven) {
            startShownViewWith(consentThatWillChange);
        }
    }

    /**
     * Starts the automatic view of the activity on the screen when the "views" consent is given. Called once every module
     * reacted, so that a session that begins with the consent comes first.
     *
     * @param givenFeatures the features that got their consent
     */
    private void startShownViewWith(@NonNull final List<String> givenFeatures) {
        ModuleViews viewsModule = sibling(_cly.moduleViews);
        if (viewsModule != null && givenFeatures.contains(Countly.CountlyFeatureNames.views)) {
            viewsModule.startViewOfShownActivity("[onConsentGiven]");
        }
    }

    /**
     * Checks a consent call for reasons to ignore it. In temporary consent mode, where consent is given and removed for all
     * features at once only, that is a call that leaves a feature out. The first one that names them all is the decision.
     *
     * @param featureNames the features of the call
     * @param isConsentGiven true when their consent is given, false when it is removed
     * @param changeSource what changes the consent
     * @return true when nothing is left to do for the call
     */
    private boolean ignoredOrSettled(@Nullable final String[] featureNames, final boolean isConsentGiven, @NonNull final ConsentChangeSource changeSource) {
        //the change is announced to every module of the instance, which are those of the next run after a stop
        if (ignoredAfterStop("[ModuleConsent] setConsentInternal")) {
            return true;
        }
        if (!tempConsentMode || !requiresConsent || featureNames == null) {
            return false;
        }
        if (!namesEveryFeature(featureNames)) {
            L.w("[ModuleConsent] setConsentInternal, with temporary consent mode consent is given and removed for all features at once only, ignoring the call");
            healthTracker.recordLogCode("w402");
            return true;
        }

        return decide(isConsentGiven, changeSource);
    }

    /**
     * Notes the decision of the user and acts on it. A change of the user comes as a refusal here, and the decision ends with
     * the device ID.
     *
     * @param isConsentGiven true when the user gave the consent
     * @param changeSource what changes the consent
     * @return true when nothing is left to do, false when the call goes on like any other
     */
    private boolean decide(final boolean isConsentGiven, @NonNull final ConsentChangeSource changeSource) {
        if (decision == Decision.REFUSED && (isConsentGiven || changeSource == ConsentChangeSource.DeviceIDChangedNotMerged)) {
            //the features keep what is recorded without a consent, and would report it with this consent or for the next user
            startHolding();
            dropHeldData(changeSource);
        }
        decision = isConsentGiven ? Decision.GIVEN : Decision.REFUSED;
        return undecided.get() && settle(isConsentGiven, changeSource);
    }

    /**
     * Ends the undecided state with the decision of the user, or silently when another user comes.
     *
     * @param isConsentGiven true when the user gave the consent
     * @param changeSource what changes the consent
     * @return true when nothing is left to do, false when the consent state still has to be sent, as after any consent call
     */
    private boolean settle(final boolean isConsentGiven, @NonNull final ConsentChangeSource changeSource) {
        if (isConsentGiven) {
            for (String featureName : validFeatureNames) {
                featureConsentValues.put(featureName, true);
            }
            storeHeldData();
            return false;
        }

        dropHeldData(changeSource);
        if (changeSource == ConsentChangeSource.ChangeConsentCall) {
            sendRefusal();
        }
        return true;
    }

    /**
     * Has everything that is recorded from now on held in memory, when temporary consent mode is on, consent is required and
     * the user has not decided about it. What was recorded before goes into requests that are sent as usual.
     */
    void holdUntilDecided() {
        if (!tempConsentMode || !requiresConsent || decision != Decision.NONE) {
            return;
        }

        L.i("[ModuleConsent] holdUntilDecided, what is recorded stays in memory until the user decides about the consent");
        packRecordedData();
        startHolding();
    }

    /** Starts to hold what is recorded, and only then lets the features record without a consent. */
    private void startHolding() {
        _cly.countlyStore.startHolding();
        undecided.set(true);
    }

    /** Stores what was recorded while the user was undecided, and starts what waited for the consent. */
    private void storeHeldData() {
        L.i("[ModuleConsent] storeHeldData, storing what was recorded while the user was undecided about the consent");
        _cly.countlyStore.stopHolding();
        undecided.set(false);
        L.releaseConsentedLogLines();

        announceToWaitingFeatures(true);
        finishInit(_cly.moduleCrash, _cly.moduleEvents, _cly.moduleRatings, _cly.moduleContent);
        sendWaitingRequests();
    }

    /**
     * Deletes what was recorded without a decision or against it. The features react as to a removed consent, so that they
     * forget the user, and what they queue for it is deleted too.
     *
     * @param changeSource what removed the consent
     */
    private void dropHeldData(@NonNull final ConsentChangeSource changeSource) {
        L.i("[ModuleConsent] dropHeldData, deleting what was recorded without a consent");
        _cly.countlyStore.dropHeldData();
        ModuleUserProfile userProfileModule = sibling(_cly.moduleUserProfile);
        if (userProfileModule != null) {
            userProfileModule.clearInternal();
        }
        final List<String> allFeatures = Arrays.asList(validFeatureNames);
        for (ModuleBase module : _cly.modules) {
            module.consentWillChange(allFeatures, false);
        }
        for (ModuleBase module : _cly.modules) {
            module.onConsentChanged(allFeatures, false, changeSource);
        }

        undecided.set(false);
        _cly.countlyStore.dropHeldData();
        _cly.countlyStore.stopHolding();
        L.dropLinesAwaitingConsent();
        finishInit(_cly.moduleCrash, _cly.moduleEvents);
    }

    /** Packs the recorded events and the unsaved user profile changes into requests that are sent as usual. */
    private void packRecordedData() {
        ModuleRequestQueue requestQueueModule = sibling(_cly.moduleRequestQueue);
        if (requestQueueModule != null) {
            requestQueueModule.attemptToSendStoredRequestsInternal();
        }
    }

    /**
     * Has modules repeat the end of their init, for the part that waited until the user decided about the consent.
     *
     * @param waitingModules the modules, null for one that is gone
     */
    private void finishInit(@NonNull final ModuleBase... waitingModules) {
        for (ModuleBase module : waitingModules) {
            if (sibling(module) != null) {
                module.initFinished(_cly.config_);
            }
        }
    }

    /** Sends the settings request and the health check, when they waited until the user decided about the consent. */
    private void sendWaitingRequests() {
        ModuleConfiguration configurationModule = sibling(_cly.moduleConfiguration);
        if (configurationModule != null) {
            configurationModule.fetchConfigIfWaiting();
        }
        finishInit(_cly.moduleHealthCheck);
    }

    /** Sends what a run without consent sends, once the user has refused it. */
    private void sendRefusal() {
        sendWaitingRequests();
        sendConsentStateInternal();
        ModuleLocation locationModule = sibling(_cly.moduleLocation);
        if (locationModule != null) {
            locationModule.performLocationErasure();
        }
    }

    /**
     * Tells every module that the consent of the features that wait for the decision changed.
     *
     * @param isConsentGiven true when they start, false when they stop
     */
    private void announceToWaitingFeatures(final boolean isConsentGiven) {
        for (ModuleBase module : _cly.modules) {
            module.onConsentChanged(waitingFeatureNames, isConsentGiven, ConsentChangeSource.ChangeConsentCall);
        }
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
     * Remove consent for all features. A change of the user also ends their decision in temporary consent mode.
     */
    public void removeConsentAllInternal(final ConsentChangeSource changeSource) {
        L.d("[ModuleConsent] removeConsentAllInternal, changeSource: [" + changeSource + "]");
        removeConsentInternal(validFeatureNames, changeSource);

        if (tempConsentMode && changeSource == ConsentChangeSource.DeviceIDChangedNotMerged) {
            //the last words of the features belong to the previous user, whose device ID is still set
            packRecordedData();
            decision = Decision.NONE;
        }
    }

    /** Holds what the next user does, from the moment on that their device ID is set. */
    @Override
    void deviceIdChanged(final boolean withoutMerge) {
        if (withoutMerge) {
            holdUntilDecided();
        }
    }

    @Override
    void initFinished(@NonNull final CountlyConfig config) {
        L.d("[ModuleConsent] initFinished, requiresConsent: [" + requiresConsent + "]");
        actsOnRequirementChanges = true;
        if (requiresConsent) {
            //do appropriate action regarding the current consent state

            //remove persistent push flag if no push consent was set
            doPushConsentSpecialAction(getConsentTrue(Countly.CountlyFeatureNames.push));

            //send 'after init' consent state
            if (!undecided.get()) {
                String formattedConsentState = formatConsentState(featureConsentValues);
                L.d("[ModuleConsent] initFinished, Sending consent changes after init: [" + formattedConsentState + "]");
                requestQueueProvider.sendConsentChanges(formattedConsentState);
            }

            if (L.logEnabled()) {
                checkAllConsentInternal();
            }
        } else if (!config.disableStoringDefaultPushConsent) {
            //if consent is not required, we need to make sure that the push consent is set to true
            //so that the "getConsentPushNoInit" returns true
            doPushConsentSpecialAction(true);
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        //Reached on the main thread from the server-config response, so a teardown can have nulled
        //moduleConfiguration in between; keep the current value rather than crashing on a dying instance.
        ModuleConfiguration configurationModule = sibling(_cly.moduleConfiguration);
        if (configurationModule != null) {
            applyConsentRequirement(configurationModule.currentVRequiresConsent);
        } else {
            L.w("[ModuleConsent] onSdkConfigurationChanged, the configuration module is gone, keeping the current requiresConsent value");
        }
    }

    /**
     * Applies a consent requirement the server changed. While the SDK runs, turning it on acts like removing the consent
     * of every feature that has none, and lifting it acts like giving it. The consents the app gave stay as they are.
     *
     * @param nowRequired true when consent is required from now on
     */
    private void applyConsentRequirement(final boolean nowRequired) {
        if (nowRequired == requiresConsent || !actsOnRequirementChanges) {
            requiresConsent = nowRequired;
            return;
        }
        if (tempConsentMode && decision == Decision.NONE) {
            applyRequirementWithoutDecision(nowRequired);
            return;
        }

        L.i("[ModuleConsent] applyConsentRequirement, the server changed the consent requirement to: [" + nowRequired + "]");
        List<String> changedFeatures = new ArrayList<>();
        for (String featureName : validFeatureNames) {
            if (!getConsentTrue(featureName)) {
                changedFeatures.add(featureName);
            }
        }

        for (ModuleBase module : _cly.modules) {
            module.consentWillChange(changedFeatures, !nowRequired);
        }

        requiresConsent = nowRequired;

        for (ModuleBase module : _cly.modules) {
            module.onConsentChanged(changedFeatures, !nowRequired, ConsentChangeSource.ChangeConsentCall);
        }

        sendConsentStateInternal();
        if (!nowRequired) {
            startShownViewWith(changedFeatures);
        }
    }

    /**
     * Applies a consent requirement the server changed in temporary consent mode, for a user who has not decided. Turning it
     * on makes the user undecided: the features that record go on, and the others stop until the decision. Lifting it is
     * like a consent, but without a consent state to send.
     *
     * @param nowRequired true when consent is required from now on
     */
    private void applyRequirementWithoutDecision(final boolean nowRequired) {
        L.i("[ModuleConsent] applyRequirementWithoutDecision, the server changed the consent requirement to: [" + nowRequired + "]");
        if (nowRequired) {
            //as long as it needs no consent
            packRecordedData();
            requiresConsent = true;
            holdUntilDecided();
            announceToWaitingFeatures(false);
        } else {
            requiresConsent = false;
            storeHeldData();
            requestQueueProvider.tick();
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
