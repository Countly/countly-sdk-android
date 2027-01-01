package ly.count.android.sdk;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.android.sdk.internal.RemoteConfigHelper;
import ly.count.android.sdk.internal.RemoteConfigValueStore;
import org.json.JSONException;
import org.json.JSONObject;

import static ly.count.android.sdk.ModuleConsent.ConsentChangeSource.ChangeConsentCall;

public class ModuleRemoteConfig extends ModuleBase {
    ImmediateRequestGenerator iRGenerator;
    boolean updateRemoteConfigAfterIdChange = false;
    Map<String, String[]> variantContainer = new HashMap<>(); // Stores the fetched A/B test variants
    Map<String, ExperimentInformation> experimentContainer = new HashMap<>(); // Stores the fetched A/B test information (includes exp ID, description etc.)
    RemoteConfig remoteConfigInterface;

    //set by halt(); a download still in flight checks it before writing anything
    private volatile boolean halted = false;
    // dedicated lock for remote config
    private final Object remoteConfigLock = new Object();
    //how often the device ID changed, which unlike the ID also shows a change and a change back. Written under remoteConfigLock and
    //read without it: a download call holds the instance lock, and storing an answer holds remoteConfigLock while the log listener runs
    private final AtomicInteger deviceIdChangeCount = new AtomicInteger(0);

    //set while an automatic download waits for the merge request of the current device ID. Written under the instance lock
    private final AtomicBoolean downloadHeldForMerge = new AtomicBoolean(false);
    //set once the download callbacks heard that networking is turned off while the download waits
    private final AtomicBoolean networkingOffReported = new AtomicBoolean(false);

    //how long after init a merge request that an earlier run left is sent, in milliseconds
    private static final long STORED_MERGE_REQUEST_DELAY_MS = 1000;

    //if set to true, it will automatically download remote configs on module startup
    boolean automaticDownloadTriggersEnabled;

    //an init that leaves temporary ID mode starts its download before this module's initFinished
    private boolean automaticDownloadStarted = false;

    // if set to true we should add 'oi=1' to our RC download call
    boolean autoEnrollEnabled;

    boolean remoteConfigValuesShouldBeCached;

    List<RCDownloadCallback> downloadCallbacks = new CopyOnWriteArrayList<>();

    public final static String variantObjectNameKey = "name";

    @Nullable
    Map<String, String> metricOverride;

    ModuleRemoteConfig(Countly cly, final CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleRemoteConfig] Initialising");

        metricOverride = config.metricOverride;
        iRGenerator = config.immediateRequestGenerator;

        L.d("[ModuleRemoteConfig] Setting if remote config Automatic triggers enabled, " + config.enableRemoteConfigAutomaticDownloadTriggers + ", caching enabled: " + config.enableRemoteConfigValueCaching + ", auto enroll enabled: " + config.enableAutoEnrollFlag);
        automaticDownloadTriggersEnabled = config.enableRemoteConfigAutomaticDownloadTriggers;
        remoteConfigValuesShouldBeCached = config.enableRemoteConfigValueCaching;
        autoEnrollEnabled = config.enableAutoEnrollFlag;

        downloadCallbacks.addAll(config.remoteConfigGlobalCallbackList);

        remoteConfigInterface = new RemoteConfig();
    }

    /**
     * Internal call for updating remote config keys
     *
     * @param requestedKeysOnly set if these are the only keys to update
     * @param requestedKeysExcept set if these keys should be ignored from the update
     * @param devProvidedCallback dev provided callback that is called after the update is done
     */
    void updateRemoteConfigValues(@Nullable final String[] requestedKeysOnly, @Nullable final String[] requestedKeysExcept, @Nullable final RCDownloadCallback devProvidedCallback) {
        L.d("[ModuleRemoteConfig] Updating remote config values");
        //read before the device ID goes into the request, so a change that lands while the request is built is noticed
        final int requestedAtDeviceIdChangeCount = deviceIdChangeCount.get();

        String[] preparedKeys = RemoteConfigHelper.prepareKeysIncludeExclude(requestedKeysOnly, requestedKeysExcept, L);
        //no valid key left makes it a download of every value, which replaces them all
        boolean fullUpdate = (preparedKeys[0] == null || preparedKeys[0].length() == 0) && (preparedKeys[1] == null || preparedKeys[1].length() == 0);

        try {
            // checks
            if (deviceIdProvider.getDeviceId() == null) {
                //device ID is null, abort
                L.d("[ModuleRemoteConfig] RemoteConfig value update was aborted, deviceID is null");
                NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "Can't complete call, device ID is null", fullUpdate, null);
                return;
            }

            if (deviceIdProvider.isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems()) {
                //temporary id mode enabled, abort
                L.d("[ModuleRemoteConfig] RemoteConfig value update was aborted, temporary device ID mode is set");
                NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "Can't complete call, temporary device ID is set", fullUpdate, null);
                return;
            }

            ModuleAgents agents = _cly.moduleAgents;
            if (agents != null && agents.ignoresRequests()) {
                L.d("[ModuleRemoteConfig] RemoteConfig value update was aborted, software or an AI agent drives the app and agents are ignored");
                NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "Can't complete call, agents are ignored", fullUpdate, null);
                return;
            }

            //prepare metrics and request data
            String preparedMetrics = deviceInfo.getMetrics(_cly.context_, metricOverride, L);
            String requestData = requestQueueProvider.prepareRemoteConfigRequest(preparedKeys[0], preparedKeys[1], preparedMetrics, autoEnrollEnabled);
            L.d("[ModuleRemoteConfig] RemoteConfig requestData:[" + requestData + "]");

            ConnectionProcessor cp = requestQueueProvider.createConnectionProcessor();
            final boolean networkingIsEnabled = cp.configProvider_.getNetworkingEnabled();
            final String requestedForAppKey = baseInfoProvider.getAppKey();
            final String requestedFromServerUrl = baseInfoProvider.getServerURL();

            iRGenerator.CreateImmediateRequestMaker().doWork(requestData, "/o/sdk", cp, false, networkingIsEnabled, checkResponse -> {
                L.d("[ModuleRemoteConfig] Processing remote config received response, received response is null:[" + (checkResponse == null) + "]");
                if (checkResponse == null) {
                    NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "Encountered problem while trying to reach the server, possibly no internet connection", fullUpdate, null);
                    return;
                }

                //the values belong to the user before the halt, and writing them would hand them to the next one
                if (halted) {
                    L.d("[ModuleRemoteConfig] the instance was halted before the remote config response arrived, dropping it");
                    NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "The instance was stopped before the remote config response arrived", fullUpdate, null);
                    return;
                }

                if (!Objects.equals(requestedForAppKey, baseInfoProvider.getAppKey()) || !Objects.equals(requestedFromServerUrl, baseInfoProvider.getServerURL())) {
                    L.d("[ModuleRemoteConfig] the app key or the server URL changed before the remote config response arrived, dropping it");
                    NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "The app key or the server URL changed before the remote config response arrived", fullUpdate, null);
                    return;
                }

                storeDownloadedValuesAndNotify(checkResponse, requestedAtDeviceIdChangeCount, fullUpdate, devProvidedCallback);
            }, L);
        } catch (Exception ex) {
            L.e("[ModuleRemoteConfig] Encountered internal error while trying to perform a remote config update. " + ex.toString());
            healthTracker.recordLogCode("e901");
            NotifyDownloadCallbacks(devProvidedCallback, RequestResult.Error, "Encountered internal error while trying to perform a remote config update", fullUpdate, null);
        }
    }

    /**
     * Stores the values of a remote config response and reports the result to the download callbacks.
     * The values are dropped when the device ID changed after they were requested, they belong to the previous user then.
     *
     * @param checkResponse the response of the server
     * @param requestedAtDeviceIdChangeCount value of 'deviceIdChangeCount' when the values were requested
     * @param fullUpdate if true, every value was requested and the response replaces all stored values
     * @param devProvidedCallback dev provided callback that is called after the update is done
     */
    private void storeDownloadedValuesAndNotify(@NonNull JSONObject checkResponse, int requestedAtDeviceIdChangeCount, boolean fullUpdate, @Nullable RCDownloadCallback devProvidedCallback) {
        String error = null;
        Map<String, RCData> newRC = RemoteConfigHelper.DownloadedValuesIntoMap(checkResponse, L);

        try {
            synchronized (remoteConfigLock) {
                if (requestedAtDeviceIdChangeCount != deviceIdChangeCount.get()) {
                    L.d("[ModuleRemoteConfig] the device ID changed before the remote config response arrived, dropping it");
                    error = "The device ID changed before the remote config response arrived";
                    newRC = null;
                } else if (!mergeCheckResponseIntoCurrentValues(fullUpdate, newRC)) {
                    error = "The instance was stopped before the remote config response arrived";
                }
            }
        } catch (Exception ex) {
            L.e("[ModuleRemoteConfig] updateRemoteConfigValues - execute, Encountered internal issue while trying to download remote config information from the server, [" + ex.toString() + "]");
            error = "Encountered internal issue while trying to download remote config information from the server, [" + ex.toString() + "]";
        }

        NotifyDownloadCallbacks(devProvidedCallback, error == null ? RequestResult.Success : RequestResult.Error, error, fullUpdate, newRC);
    }

    /**
     * Internal function to form and send a request to enroll user for given keys
     *
     * @param keys
     */
    void enrollIntoABTestsForKeysInternal(@NonNull String[] keys) {
        L.d("[ModuleRemoteConfig] Enrolling user for the given keys:" + keys);

        if (deviceIdProvider.isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems() || deviceIdProvider.getDeviceId() == null) {
            L.d("[ModuleRemoteConfig] Enrolling user was aborted, temporary device ID mode is set or device ID is null.");
            return;
        }

        requestQueueProvider.enrollToKeys(keys);
    }

    /**
     * Internal function to form and send the request to remove user from A/B testes for given keys
     *
     * @param keys
     */
    void exitABTestsForKeysInternal(@NonNull String[] keys) {
        L.d("[ModuleRemoteConfig] Removing user for the tests with given keys:" + keys);

        if (deviceIdProvider.isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems() || deviceIdProvider.getDeviceId() == null) {
            L.d("[ModuleRemoteConfig] Removing user from tests was aborted, temporary device ID mode is set or device ID is null.");
            return;
        }

        requestQueueProvider.exitForKeys(keys);
    }

    /**
     * Internal call for fetching all variants of A/B test experiments
     * There are 2 endpoints that can be used:
     *
     * @param callback called after the fetch is done
     * @param shouldFetchExperimentInfo if true this call would fetch experiment information including the variants
     */
    void testingFetchVariantInformationInternal(@NonNull final RCVariantCallback callback, final boolean shouldFetchExperimentInfo) {
        try {
            L.d("[ModuleRemoteConfig] Fetching all A/B test variants/info");

            if (deviceIdProvider.isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems() || deviceIdProvider.getDeviceId() == null) {
                L.d("[ModuleRemoteConfig] Fetching all A/B test variants was aborted, temporary device ID mode is set or device ID is null.");
                callback.callback(RequestResult.Error, "Temporary device ID mode is set or device ID is null.");
                return;
            }

            // prepare request data
            String requestData = shouldFetchExperimentInfo ? requestQueueProvider.prepareFetchAllExperiments() : requestQueueProvider.prepareFetchAllVariants();

            L.d("[ModuleRemoteConfig] Fetching all A/B test variants/info requestData:[" + requestData + "]");

            ConnectionProcessor cp = requestQueueProvider.createConnectionProcessor();
            final boolean networkingIsEnabled = cp.configProvider_.getNetworkingEnabled();

            iRGenerator.CreateImmediateRequestMaker().doWork(requestData, "/o/sdk", cp, false, networkingIsEnabled, checkResponse -> {
                L.d("[ModuleRemoteConfig] Processing Fetching all A/B test variants/info received response, received response is null:[" + (checkResponse == null) + "]");
                if (checkResponse == null) {
                    callback.callback(RequestResult.NetworkIssue, "Encountered problem while trying to reach the server, possibly no internet connection");
                    return;
                }

                if (shouldFetchExperimentInfo) {
                    experimentContainer = RemoteConfigHelper.convertExperimentInfoJsonToMap(checkResponse, L);
                } else {
                    variantContainer = RemoteConfigHelper.convertVariantsJsonToMap(checkResponse, L);
                }

                callback.callback(RequestResult.Success, null);
            }, L);
        } catch (Exception ex) {
            L.e("[ModuleRemoteConfig] Encountered internal error while trying to fetch all A/B test variants/info. " + ex.toString());
            healthTracker.recordLogCode("e901");
            callback.callback(RequestResult.Error, "Encountered internal error while trying to fetch all A/B test variants/info.");
        }
    }

    void testingEnrollIntoVariantInternal(@NonNull final String key, @NonNull final String variant, @NonNull final RCVariantCallback callback) {
        try {
            L.d("[ModuleRemoteConfig] Enrolling A/B test variants, Key/Variant pairs:[" + key + "][" + variant + "]");

            if (deviceIdProvider.isTemporaryIdEnabled() || requestQueueProvider.queueContainsTemporaryIdItems() || deviceIdProvider.getDeviceId() == null) {
                L.d("[ModuleRemoteConfig] Enrolling A/B test variants was aborted, temporary device ID mode is set or device ID is null.");
                callback.callback(RequestResult.Error, "Temporary device ID mode is set or device ID is null.");
                return;
            }

            // check Key and Variant
            if (TextUtils.isEmpty(key) || TextUtils.isEmpty(variant)) {
                L.w("[ModuleRemoteConfig] Enrolling A/B test variants, Key/Variant pair is invalid. Aborting.");
                healthTracker.recordLogCode("w700");
                callback.callback(RequestResult.Error, "Provided key/variant pair is invalid.");
                return;
            }

            // prepare request data
            String requestData = requestQueueProvider.prepareEnrollVariant(key, variant);

            L.d("[ModuleRemoteConfig] Enrolling A/B test variants requestData:[" + requestData + "]");

            ConnectionProcessor cp = requestQueueProvider.createConnectionProcessor();
            final boolean networkingIsEnabled = cp.configProvider_.getNetworkingEnabled();

            iRGenerator.CreateImmediateRequestMaker().doWork(requestData, "/i", cp, false, networkingIsEnabled, checkResponse -> {
                L.d("[ModuleRemoteConfig] Processing Fetching all A/B test variants received response, received response is null:[" + (checkResponse == null) + "]");
                if (checkResponse == null) {
                    callback.callback(RequestResult.NetworkIssue, "Encountered problem while trying to reach the server, possibly no internet connection");
                    return;
                }

                try {
                    if (!isResponseValid(checkResponse)) {
                        callback.callback(RequestResult.NetworkIssue, "Bad response from the server:" + checkResponse.toString());
                        return;
                    }

                    RCAutomaticDownloadTrigger(true);//todo afterwards cache only that one key

                    callback.callback(RequestResult.Success, null);
                } catch (Exception ex) {
                    L.e("[ModuleRemoteConfig] testingEnrollIntoVariantInternal - execute, Encountered internal issue while trying to enroll to the variant, [" + ex.toString() + "]");
                    callback.callback(RequestResult.Error, "Encountered internal error while trying to take care of the A/B test variant enrolment.");
                }
            }, L);
        } catch (Exception ex) {
            L.e("[ModuleRemoteConfig] Encountered internal error while trying to enroll A/B test variants. " + ex.toString());
            healthTracker.recordLogCode("e901");
            callback.callback(RequestResult.Error, "Encountered internal error while trying to enroll A/B test variants.");
        }
    }

    /**
     * Merge the values acquired from the server into the current values.
     * Clear if needed.
     *
     * @return false when the instance was halted, nothing is stored then
     * @throws Exception it throws an exception so that it is escalated upwards
     */
    boolean mergeCheckResponseIntoCurrentValues(boolean clearOldValues, @NonNull Map<String, RCData> newRC) {
        //todo iterate over all response values and print a summary of the returned keys + ideally a summary of their payload.
        synchronized (remoteConfigLock) {
            if (halted) {
                L.d("[ModuleRemoteConfig] mergeCheckResponseIntoCurrentValues, the instance was halted, the values are not stored");
                return false;
            }
            RemoteConfigValueStore rcvs = loadConfig();
            rcvs.mergeValues(newRC, clearOldValues);
            L.d("[ModuleRemoteConfig] Finished remote config processing, starting saving");
            saveConfig(rcvs);
            L.d("[ModuleRemoteConfig] Finished remote config saving");
            return true;
        }
    }

    /**
     * Checks and evaluates the response from the server
     *
     * @param responseJson - JSONObject response
     * @return
     */
    boolean isResponseValid(@NonNull JSONObject responseJson) {
        boolean result = false;

        try {
            if ("Success".equals(responseJson.get("result"))) {
                result = true;
            }
        } catch (JSONException e) {
            L.e("[ModuleRemoteConfig] isResponseValid, encountered issue, " + e);
            return false;
        }

        return result;
    }

    RCData getRCValue(@NonNull String key) {
        try {
            RemoteConfigValueStore rcvs = loadConfig();
            return rcvs.getValue(key);
        } catch (Exception ex) {
            L.e("[ModuleRemoteConfig] getValue, Call failed:[" + ex.toString() + "]");
            healthTracker.recordLogCode("e901");
            return new RCData(null, true);
        }
    }

    void saveConfig(@NonNull RemoteConfigValueStore rcvs) {
        storageProvider.setRemoteConfigValues(rcvs.dataToString());
    }

    /**
     * @return
     * @throws Exception For some reason this might be throwing an exception
     */
    @NonNull RemoteConfigValueStore loadConfig() {
        String rcvsString = storageProvider.getRemoteConfigValues();
        //noinspection UnnecessaryLocalVariable
        RemoteConfigValueStore rcvs = RemoteConfigValueStore.dataFromString(rcvsString, remoteConfigValuesShouldBeCached, L);
        return rcvs;
    }

    void clearValueStoreInternal() {
        synchronized (remoteConfigLock) {
            storageProvider.setRemoteConfigValues("");
        }
    }

    @NonNull Map<String, RCData> getAllRemoteConfigValuesInternal() {
        synchronized (remoteConfigLock) {
            try {
                RemoteConfigValueStore rcvs = loadConfig();
                return rcvs.getAllValues();
            } catch (Exception ex) {
                L.e("[ModuleRemoteConfig] getAllRemoteConfigValuesInternal, Call failed:[" + ex.toString() + "]");
                healthTracker.recordLogCode("e901");
                return new HashMap<>();
            }
        }
    }

    /**
     * Gets all AB testing variants stored in the memory
     *
     * @return
     */
    @NonNull Map<String, String[]> testingGetAllVariantsInternal() {
        synchronized (remoteConfigLock) {
            return new HashMap<>(variantContainer);
        }
    }

    /**
     * Get all variants for a given key if exists. Else returns an empty array.
     *
     * @param key
     * @return
     */
    @Nullable String[] testingGetVariantsForKeyInternal(@NonNull String key) {
        synchronized (remoteConfigLock) {
            if (variantContainer.containsKey(key)) {
                String[] arr = variantContainer.get(key);
                return arr == null ? null : arr.clone();
            }
            return null;
        }
    }

    void clearAndDownloadAfterIdChange() {
        L.v("[RemoteConfig] Clearing remote config values and preparing to download after ID update");

        synchronized (remoteConfigLock) {
            deviceIdChangeCount.incrementAndGet();
            CacheOrClearRCValuesIfNeeded();
        }

        //what waited was for the previous ID
        downloadHeldForMerge.set(false);

        if (automaticDownloadTriggersEnabled && consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
            updateRemoteConfigAfterIdChange = true;
        }
    }

    void CacheOrClearRCValuesIfNeeded() {
        L.v("[RemoteConfig] CacheOrClearRCValuesIfNeeded, cacheclearing values");
        synchronized (remoteConfigLock) {
            RemoteConfigValueStore rc = loadConfig();
            rc.cacheClearValues();
            saveConfig(rc);
        }
    }

    void NotifyDownloadCallbacks(RCDownloadCallback devProvidedCallback, RequestResult requestResult, String message, boolean fullUpdate, Map<String, RCData> downloadedValues) {
        for (RCDownloadCallback callback : downloadCallbacks) {
            callback.callback(requestResult, message, fullUpdate, downloadedValues);
        }

        if (devProvidedCallback != null) {
            devProvidedCallback.callback(requestResult, message, fullUpdate, downloadedValues);
        }
    }

    void RCAutomaticDownloadTrigger(boolean cacheClearOldValues) {
        if (cacheClearOldValues) {
            CacheOrClearRCValuesIfNeeded();
        }

        if (automaticDownloadTriggersEnabled && consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
            L.d("[RemoteConfig] Automatically updating remote config values");
            automaticDownloadStarted = true;
            updateRemoteConfigValues(null, null, null);
        } else {
            L.v("[RemoteConfig] Automatic RC update trigger skipped");
        }
    }

    /**
     * Like {@link #RCAutomaticDownloadTrigger(boolean)} without clearing, but the download waits while the merge request
     * of the current device ID is in the queue. The server creates a user for the first request of an ID it does not know,
     * so a download that arrives first makes the merge join two users instead of moving one.
     */
    void automaticDownloadAfterMerge() {
        if (holdAutomaticDownload()) {
            startDownloadHeldForMerge(false);
        }
    }

    /**
     * Clears the values of the app before, or marks them as cached with value caching, and downloads the ones of the new
     * app. The download starts in the main thread's next loop: an app that moves its stored requests to the new key with
     * {@link ModuleRequestQueue.RequestQueue#overwriteAppKeys()} does so right after the change, and a merge request
     * among them has to go first.
     */
    void automaticDownloadAfterAppKeyChange() {
        CacheOrClearRCValuesIfNeeded();
        if (holdAutomaticDownload()) {
            new Handler(Looper.getMainLooper()).post(() -> startDownloadHeldForMerge(false));
        }
    }

    /**
     * Marks an automatic download as waiting, before the queue is read, so that a merge request that leaves the queue
     * meanwhile finds it.
     *
     * @return false when there is no automatic download, because the triggers are off or the consent is missing
     */
    private boolean holdAutomaticDownload() {
        if (!automaticDownloadTriggersEnabled || !consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
            L.v("[RemoteConfig] holdAutomaticDownload, no automatic download");
            return false;
        }
        networkingOffReported.set(false);
        downloadHeldForMerge.set(true);
        return true;
    }

    /** @return true while the merge request of the current device ID is in the queue */
    private boolean mergeRequestIsQueued() {
        String deviceId = deviceIdProvider.getDeviceId();
        return deviceId != null && requestQueueProvider.queueContainsMergeRequest(deviceId);
    }

    /**
     * Has the download that waits for a merge request started when that request left the queue, or report once that
     * networking is turned off. Called when a merge request was sent, and on every timer tick, as the queue can also be cleared or trimmed. The download starts on the main thread,
     * where the app gets its download callbacks: these calls come from the threads that send the queue and run the timer.
     */
    void checkDownloadHeldForMerge() {
        if (!downloadHeldForMerge.get()) {
            return;
        }
        if (configProvider.getNetworkingEnabled() ? mergeRequestIsQueued() : networkingOffReported.get()) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(() -> startDownloadHeldForMerge(true));
    }

    /**
     * Starts the waiting download, unless it still has to wait. While networking is turned off, the download callbacks
     * hear of the failure once, and the download goes on waiting, also when the merge request leaves the queue meanwhile,
     * as the server can turn networking on again. The instance lock is held, so that the device ID and the consent do not
     * change between the checks and the request.
     *
     * @param waitedBefore true when the download already waited, so it goes on waiting for networking without a merge request
     */
    private void startDownloadHeldForMerge(boolean waitedBefore) {
        synchronized (_cly) {
            if (!downloadHeldForMerge.get() || halted) {
                return;
            }

            boolean networkingOff = !configProvider.getNetworkingEnabled();
            boolean waits = mergeRequestIsQueued() || (networkingOff && (waitedBefore || networkingOffReported.get()));
            if (!waits) {
                downloadHeldForMerge.set(false);
                RCAutomaticDownloadTrigger(false);
            } else if (networkingOff && networkingOffReported.compareAndSet(false, true)) {
                RCAutomaticDownloadTrigger(false);
            } else {
                L.d("[RemoteConfig] startDownloadHeldForMerge, the download waits until networking is on and no device ID merge request is queued");
            }
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (consentChangeDelta.contains(Countly.CountlyFeatureNames.remoteConfig) && changeSource == ChangeConsentCall && newConsent) {
            L.d("[RemoteConfig] onConsentChanged, Consent given, will update RC values");
            //if consent was just given trigger automatic RC download if needed
            automaticDownloadAfterMerge();
        }
    }

    @Override
    void deviceIdChanged(boolean withoutMerge) {
        L.v("[RemoteConfig] Device ID changed will update values: [" + updateRemoteConfigAfterIdChange + "]");

        //counted and cleared once more now that the new ID is stored: a download that started during the change asked for
        //the previous ID, and its answer may already be stored
        synchronized (remoteConfigLock) {
            deviceIdChangeCount.incrementAndGet();
            CacheOrClearRCValuesIfNeeded();
        }

        if (updateRemoteConfigAfterIdChange) {
            updateRemoteConfigAfterIdChange = false;
            automaticDownloadAfterMerge();
        }
    }

    @Override
    public void initFinished(@NonNull CountlyConfig config) {
        //update remote config_ values if automatic update is enabled and we are not in temporary id mode
        if (automaticDownloadStarted) {
            L.d("[RemoteConfig] initFinished, an automatic download already started during init, not starting another");
        } else if (!deviceIdProvider.isTemporaryIdEnabled()) {
            automaticDownloadAfterMerge();
            if (downloadHeldForMerge.get()) {
                //init itself may queue nothing, and then only the update timer sends the merge request that an earlier run
                //left. Not at once, as the app can change the server URL or the request headers after init, on any thread
                new Handler(Looper.getMainLooper()).postDelayed(requestQueueProvider::tick, STORED_MERGE_REQUEST_DELAY_MS);
            }
        }
    }

    @Override
    public void halt() {
        //under the lock, so a merge that is already writing finishes first and every later one sees the flag
        synchronized (remoteConfigLock) {
            halted = true;
        }
        remoteConfigInterface = null;
    }

    // ==================================================================
    // ==================================================================
    // INTERFACE
    // ==================================================================
    // ==================================================================

    public class RemoteConfig {
        /**
         * Manual remote config call that will initiate a download of all except the given remote config keys.
         * If no keys are provided then it will download all available RC values
         *
         * @param keysToOmit A list of keys that need to be downloaded
         * @param callback This is called when the operation concludes
         */
        public void downloadOmittingKeys(@Nullable String[] keysToOmit, @Nullable RCDownloadCallback callback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] downloadOmittingKeys");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    if (callback != null) {
                        callback.callback(RequestResult.Error, null, false, null);
                    }
                    return;
                }
                if (keysToOmit == null) {
                    L.w("[RemoteConfig] downloadOmittingKeys passed 'keys to ignore' array is null");
                    healthTracker.recordLogCode("w700");
                }

                final RCDownloadCallback usedCallback = callback != null ? callback : (downloadResult, error, fullValueUpdate, downloadedValues) -> {
                };

                updateRemoteConfigValues(null, keysToOmit, usedCallback);
            }
        }

        /**
         * Manual remote config call that will initiate a download of only the given remote config keys.
         * If no keys are provided then it will download all available RC values
         *
         * @param keysToInclude Keys for which the RC should be initialized
         * @param callback This is called when the operation concludes
         */
        public void downloadSpecificKeys(@Nullable String[] keysToInclude, @Nullable RCDownloadCallback callback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] downloadSpecificKeys");
                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    if (callback != null) {
                        callback.callback(RequestResult.Error, null, false, null);
                    }
                    return;
                }
                if (keysToInclude == null) {
                    L.w("[RemoteConfig] downloadSpecificKeys passed 'keys to include' array is null");
                    healthTracker.recordLogCode("w700");
                }

                final RCDownloadCallback usedCallback = callback != null ? callback : (downloadResult, error, fullValueUpdate, downloadedValues) -> {
                };

                updateRemoteConfigValues(keysToInclude, null, usedCallback);
            }
        }

        /**
         * Manual remote config call that will initiate a download of all available remote config keys.
         *
         * @param callback This is called when the operation concludes
         */
        public void downloadAllKeys(@Nullable RCDownloadCallback callback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] downloadAllKeys");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    if (callback != null) {
                        callback.callback(RequestResult.Error, null, true, null);
                    }
                    return;
                }

                final RCDownloadCallback usedCallback = callback != null ? callback : (downloadResult, error, fullValueUpdate, downloadedValues) -> {
                };

                updateRemoteConfigValues(null, null, usedCallback);
            }
        }

        /**
         * Returns all available remote config values
         *
         * @return The available RC values
         */
        public @NonNull Map<String, RCData> getValues() {
            L.i("[RemoteConfig] getValues");
            synchronized (remoteConfigLock) {
                return getAllRemoteConfigValuesInternal();
            }
        }

        /**
         * Returns all available remote config values and enrolls to A/B tests for those values
         *
         * @return The available RC values
         */
        public @NonNull Map<String, RCData> getAllValuesAndEnroll() {
            L.i("[RemoteConfig] getAllValuesAndEnroll");
            Map<String, RCData> values;
            synchronized (remoteConfigLock) {
                values = getAllRemoteConfigValuesInternal();
            }

            if (!values.isEmpty()) {
                Set<String> setOfKeys = values.keySet();
                String[] arrayOfKeys = new String[setOfKeys.size()];
                int i = 0;
                for (String key : setOfKeys) {
                    arrayOfKeys[i++] = key;
                }
                enrollIntoABTestsForKeys(arrayOfKeys);
            } else {
                L.i("[RemoteConfig] getAllValuesAndEnroll, No value to enroll");
            }
            return values;
        }

        /**
         * Return the remote config value for a specific key
         *
         * @param key Key for which the remote config value needs to be returned
         * @return The returned value. If no value existed for the key then the inner object (value) will be returned as "null"
         */
        public @NonNull RCData getValue(final @Nullable String key) {
            L.i("[RemoteConfig] getValue, key:[" + key + "]");
            if (key == null || key.equals("")) {
                L.i("[RemoteConfig] getValue, A valid key should be provided to get its value.");
                return new RCData(null, true);
            }
            synchronized (remoteConfigLock) {
                return getRCValue(key);
            }
        }

        /**
         * Returns the remote config value for a specific key and enrolls to A/B tests for it
         *
         * @param key Key for which the remote config value needs to be returned
         * @return The returned value. If no value existed for the key then the inner object will be returned as "null"
         */
        public @NonNull RCData getValueAndEnroll(@Nullable String key) {
            L.i("[RemoteConfig] getValueAndEnroll, key:[" + key + "]");
            if (key == null || key.equals("")) {
                L.i("[RemoteConfig] getValueAndEnroll, A valid key should be provided to get its value.");
                return new RCData(null, true);
            }
            RCData data;
            synchronized (remoteConfigLock) {
                data = getRCValue(key);
            }
            if (data.value != null) {
                String[] arrayOfKeys = { key };
                enrollIntoABTestsForKeys(arrayOfKeys);
            } else {
                L.i("[RemoteConfig] getValueAndEnroll, No value to enroll");
            }
            return data;
        }

        /**
         * Enrolls user to AB tests of the given keys.
         *
         * @param keys - String array of keys (parameters)
         */
        public void enrollIntoABTestsForKeys(@Nullable String[] keys) {
            synchronized (_cly) {
                L.i("[RemoteConfig] enrollIntoABTestsForKeys");

                if (keys == null || keys.length == 0) {
                    L.w("[RemoteConfig] enrollIntoABTestsForKeys, A key should be provided to enroll the user.");
                    healthTracker.recordLogCode("w700");
                    return;
                }

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    return;
                }

                enrollIntoABTestsForKeysInternal(keys);
            }
        }

        /**
         * Removes user from A/B tests for the given keys. If no key provided would remove the user from all tests.
         *
         * @param keys - String array of keys (parameters)
         */
        public void exitABTestsForKeys(@Nullable String[] keys) {
            synchronized (_cly) {
                L.i("[RemoteConfig] exitABTestsForKeys");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    return;
                }

                exitABTestsForKeysInternal(keys == null ? new String[0] : keys);
            }
        }

        /**
         * Register a global callback for when download operations have finished
         *
         * @param callback The callback that should be added
         */
        public void registerDownloadCallback(@Nullable RCDownloadCallback callback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] registerDownloadCallback");
                if (callback == null) {
                    L.w("[RemoteConfig] registerDownloadCallback, passed callback is null");
                    healthTracker.recordLogCode("w700");
                    return;
                }
                downloadCallbacks.add(callback);
            }
        }

        /**
         * Unregister a global download callback
         *
         * @param callback The callback that should be removed
         */
        public void removeDownloadCallback(@Nullable RCDownloadCallback callback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] removeDownloadCallback");
                downloadCallbacks.remove(callback);
            }
        }

        /**
         * Clear all stored remote config values.
         */
        public void clearAll() {
            synchronized (_cly) {
                L.i("[RemoteConfig] clearAll");
                clearValueStoreInternal();
            }
        }

        /**
         * Returns all variant information as a Map<String, String[]>
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @return Return the information of all available variants
         */
        public @NonNull Map<String, String[]> testingGetAllVariants() {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingGetAllVariants");

                return testingGetAllVariantsInternal();
            }
        }

        /**
         * Returns all experiment information as a Map<String, ExperimentInformation>
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @return Return the information of all available variants
         */
        public @NonNull Map<String, ExperimentInformation> testingGetAllExperimentInfo() {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingGetAllExperimentInfo");

                return experimentContainer;
            }
        }

        /**
         * Returns variant information for a key as a String[]
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @param key - key value to get variant information for
         * @return If returns the stored variants for the given key. Returns "null" if there are no variants for that key.
         */
        public @Nullable String[] testingGetVariantsForKey(@Nullable String key) {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingGetVariantsForKey");

                if (key == null) {
                    L.i("[RemoteConfig] testingGetVariantsForKey, provided variant key can not be null");
                    return null;
                }

                return testingGetVariantsForKeyInternal(key);
            }
        }

        /**
         * Download all variants of A/B testing experiments
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @param completionCallback this callback will be called when the network request finished
         */
        public void testingDownloadVariantInformation(@Nullable RCVariantCallback completionCallback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingFetchVariantInformation");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    return;
                }

                final RCVariantCallback usedCallback = completionCallback != null ? completionCallback : (result, error) -> {
                };

                testingFetchVariantInformationInternal(usedCallback, false);
            }
        }

        /**
         * Download all A/B testing experiments information
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @param completionCallback this callback will be called when the network request finished
         */
        public void testingDownloadExperimentInformation(@Nullable RCVariantCallback completionCallback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingDownloadExperimentInformation");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    return;
                }

                final RCVariantCallback usedCallback = completionCallback != null ? completionCallback : (result, error) -> {
                };

                testingFetchVariantInformationInternal(usedCallback, true);
            }
        }

        /**
         * Enrolls user for a specific variant of A/B testing experiment
         *
         * This call is not meant for production. It should only be used to facilitate testing of A/B test experiments.
         *
         * @param keyName - key value retrieved from the fetched variants
         * @param variantName - name of the variant for the key to enroll
         * @param completionCallback
         */
        public void testingEnrollIntoVariant(@Nullable String keyName, String variantName, @Nullable RCVariantCallback completionCallback) {
            synchronized (_cly) {
                L.i("[RemoteConfig] testingEnrollIntoVariant");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
                    return;
                }

                if (keyName == null || variantName == null) {
                    L.w("[RemoteConfig] testEnrollIntoVariant, passed key or variant is null. Aborting.");
                    healthTracker.recordLogCode("w700");
                    return;
                }

                final RCVariantCallback usedCallback = completionCallback != null ? completionCallback : (result, error) -> {
                };

                testingEnrollIntoVariantInternal(keyName, variantName, usedCallback);
            }
        }
    }
}
