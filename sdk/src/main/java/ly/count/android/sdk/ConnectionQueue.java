/*
Copyright (c) 2012, 2013, 2014 Countly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
package ly.count.android.sdk;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * ConnectionQueue queues session and event data and periodically sends that data to
 * a Count.ly server on a background thread.
 *
 * None of the methods in this class are synchronized because access to this class is
 * controlled by the Countly singleton, which is synchronized.
 *
 * NOTE: This class is only public to facilitate unit testing, because
 * of this bug in dexmaker: https://code.google.com/p/dexmaker/issues/detail?id=34
 */
class ConnectionQueue implements RequestQueueProvider {
    static final String GLOBAL_RC_CALLBACK = "global_request_callback";
    /** Only a request that merges the previous device ID into the new one has it: values are URL encoded, so none can hold it. */
    private static final String MERGE_REQUEST_TAG = "&old_device_id=";
    private ExecutorService executor_;
    private Context context_;
    private Future<?> connectionProcessorFuture_;
    private DeviceIdProvider deviceIdProvider_;
    private SSLSocketFactory sslSocketFactory_;
    private ConnectionFactory connectionFactory_;
    private final ScheduledExecutorService backoffScheduler_ = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean backoff_ = new AtomicBoolean(false);
    /** How long this queue sends nothing after a failed request, in seconds. */
    int failedRequestCooldownSeconds = 60;
    /** When the running cool-down ends, on the clock of {@link UtilsTime#monotonicTimeMs()}, null when none runs. Guarded by this. */
    private @Nullable Long failedRequestCooldownEndMs_ = null;
    /** Set once the owning instance tore this queue down; no processor starts on it after that. */
    private final AtomicBoolean tornDown_ = new AtomicBoolean(false);
    /** Set when this queue's processor has to stop before its next request, see {@link #claimStorage(String)}. */
    final AtomicBoolean processorStop_ = new AtomicBoolean(false);
    private static final ConcurrentMap<String, SharedSending> sharedSendingByNamespace = new ConcurrentHashMap<>();
    /** What this queue shares with the other queues over its storage, see {@link #claimStorage(String)}. */
    private SharedSending sharedSending = new SharedSending();
    //how long a processor waits for the answer to a request an earlier queue has on its way, in milliseconds: the default
    //connect and read timeouts together, so a transport that never answers does not hold the queue back; tests shorten it
    static long earlierQueueWaitMs = 60_000;
    //how long a push token request waits before it is queued, in milliseconds; tests shorten it
    static long tokenRequestDelayMs = 10_000;

    BaseInfoProvider baseInfoProvider;
    HealthTracker healthTracker;
    public PerformanceCounterCollector pcc;

    private Map<String, String> requestHeaderCustomValues;

    Map<String, String> metricOverride = null;

    protected ModuleLog L;
    protected ConsentProvider consentProvider;//link to the consent module
    protected ModuleRequestQueue moduleRequestQueue = null;//todo remove in the future
    protected DeviceInfo deviceInfo = null;//todo ?remove in the future?

    // Back-reference to the owning Countly instance. Used to read per-instance state (session
    // flags, SDK identity, init state) instead of reaching for Countly.sharedInstance(), which
    // would always resolve to the default instance and corrupt/misread it under multi-instance.
    protected Countly cly = null;

    // Per-instance certificate/public-key pinning material (moved off Countly's former statics).
    protected String[] publicKeyPinCertificates = null;
    protected String[] certificatePinCertificates = null;
    StorageProvider storageProvider;
    ConfigurationProvider configProvider;
    RequestInfoProvider requestInfoProvider;
    private final Map<String, InternalRequestCallback> internalRequestCallbacks = new ConcurrentHashMap<>();
    // Using CopyOnWriteArrayList for thread safety - allows iteration while modifications may occur from other threads
    private final List<Runnable> internalGlobalRequestCallbackActions = new CopyOnWriteArrayList<>();

    void setBaseInfoProvider(BaseInfoProvider bip) {
        baseInfoProvider = bip;
    }

    void setStorageProvider(StorageProvider sp) {
        storageProvider = sp;
    }

    StorageProvider getStorageProvider() {
        return storageProvider;
    }

    Context getContext() {
        return context_;
    }

    void setContext(final Context context) {
        context_ = context;
    }

    public ConnectionQueue() {
        // Register the global callback that executes all registered actions when the request queue finishes processing
        internalRequestCallbacks.put(GLOBAL_RC_CALLBACK, new InternalRequestCallback() {
            @Override public void onRQFinished() {
                // Execute each registered action with try-catch to prevent one failing action from blocking others
                for (Runnable r : internalGlobalRequestCallbackActions) {
                    try {
                        r.run();
                    } catch (Exception e) {
                        if (L != null) {
                            L.e("[ConnectionQueue] Exception while executing global request callback action: " + e.getMessage());
                        }
                    }
                }
                flushInternalGlobalRequestCallbackActions();
            }
        });
    }

    /**
     * Sets the factory that the connection processors open their server connections through.
     *
     * @param connectionFactory the factory to use, or null to open connections directly
     */
    void setConnectionFactory(ConnectionFactory connectionFactory) {
        connectionFactory_ = connectionFactory;
    }

    void setupSSLSocketFactory(SSLSocketFactory customSSLSocketFactory) {
        // A customer-provided SSL socket factory (for example a FIPS-validated provider) takes
        // precedence over the built-in pinning trust manager. The two cannot be combined here, so
        // when both are set the custom factory wins and pinning is expected to be baked into it.
        if (customSSLSocketFactory != null) {
            sslSocketFactory_ = customSSLSocketFactory;
            if (publicKeyPinCertificates != null || certificatePinCertificates != null) {
                L.w("[ConnectionQueue] A custom SSL socket factory is set, the built-in certificate/public key pinning trust manager will not be applied");
            }
            return;
        }

        if (publicKeyPinCertificates == null && certificatePinCertificates == null) {
            sslSocketFactory_ = null;
            return;
        }

        try {
            TrustManager[] tm = { new CertificateTrustManager(publicKeyPinCertificates, certificatePinCertificates) };
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tm, null);
            sslSocketFactory_ = sslContext.getSocketFactory();
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean isRefusedByPinning(@NonNull String url) {
        return (publicKeyPinCertificates != null || certificatePinCertificates != null) && !"https".equalsIgnoreCase(Uri.parse(url).getScheme());
    }

    public void setDeviceId(DeviceIdProvider deviceIdProvider) {
        this.deviceIdProvider_ = deviceIdProvider;
    }

    protected void setRequestHeaderCustomValues(Map<String, String> headerCustomValues) {
        requestHeaderCustomValues = headerCustomValues;
    }

    protected void setMetricOverride(Map<String, String> metricOverride) {
        if (L.logEnabled()) {
            if (metricOverride != null) {
                L.d("[Connection Queue] The following metric overrides are set:");

                for (String k : metricOverride.keySet()) {
                    L.d("[Connection Queue] key[" + k + "] val[" + metricOverride.get(k) + "]");
                }
            } else {
                L.d("[Connection Queue] No metric override is provided");
            }
        }
        this.metricOverride = metricOverride;
    }

    /**
     * Checks internal state and throws IllegalStateException if state is invalid to begin use.
     *
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    boolean checkInternalState() {
        //todo enable later
        //assert context_ != null;
        //assert baseInfoProvider.getAppKey() != null;
        //assert baseInfoProvider.getAppKey().length() != 0;
        //assert baseInfoProvider.getServerURL() != null;
        //assert UtilsNetworking.isValidURL(baseInfoProvider.getServerURL());
        //assert storageProvider != null;

        if (context_ == null) {
            if (L != null) {
                L.e("[Connection Queue] context has not been set");
            }
            return false;
        }
        if (baseInfoProvider.getAppKey() == null || baseInfoProvider.getAppKey().length() == 0) {
            if (L != null) {
                L.e("[Connection Queue] app key has not been set");
            }
            return false;
        }
        if (storageProvider == null) {
            if (L != null) {
                L.e("[Connection Queue] countly storage provider has not been set");
            }
            return false;
        }
        if (baseInfoProvider.getServerURL() == null || !UtilsNetworking.isValidURL(baseInfoProvider.getServerURL())) {
            if (L != null) {
                L.e("[Connection Queue] server URL is not valid");
            }
            return false;
        }

        return true;
    }

    /**
     * Records a session start event for the app and sends it to the server.
     *
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void beginSession(boolean locationDisabled, @Nullable String locationCountryCode, @Nullable String locationCity, @Nullable String locationGpsCoordinates, @Nullable String locationIpAddress, @NonNull String preparedMetrics) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] beginSession");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.sessions)) {
            L.d("[Connection Queue] request ignored, 'sessions' consent not given");
            return;
        }

        String data = prepareCommonRequestData()
            + "&begin_session=1"
            + "&metrics=" + preparedMetrics;//can be only sent with begin session

        //without an empty location, the server would look it up from the IP address
        boolean locationOff = locationDisabled || !configProvider.getLocationTrackingEnabled();
        String locationData = prepareLocationData(locationOff, locationCountryCode, locationCity, locationGpsCoordinates, locationIpAddress);

        cly.isBeginSessionSent = true;

        addRequestToQueue(data + locationData, false, null, ModuleAgents.RequestKind.SESSION_BEGIN);
        tick();
    }

    /**
     * Enrolls the user for given keys
     *
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void enrollToKeys(@NonNull String[] keys) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] enrollToKeys");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
            L.d("[Connection Queue] request ignored, 'remoteConfig' consent not given");
            return;
        }

        String data = prepareCommonRequestDataShort()
            + "&method=ab"
            + "&keys=" + UtilsNetworking.encodedArrayBuilder(keys)
            + "&new_end_point=/o/sdk";

        addRequestToQueue(data, false, null);
        tick();
    }

    /**
     * Exits/removes the user for given keys from A/B tests
     *
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void exitForKeys(@NonNull String[] keys) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] exitForKeys");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.remoteConfig)) {
            L.d("[Connection Queue] request ignored, 'remoteConfig' consent not given");
            return;
        }

        String data = prepareCommonRequestDataShort()
            + "&method=ab_opt_out";

        if (keys.length > 0) { // exits all otherwise
            data += "&keys=" + UtilsNetworking.encodedArrayBuilder(keys);
        }

        addRequestToQueue(data, false, null);
        tick();
    }

    /**
     * Records a session duration event for the app and sends it to the server. This method does nothing
     * if passed a negative or zero duration.
     *
     * @param duration duration in seconds to extend the current app session, should be more than zero
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void updateSession(final int duration) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] updateSession");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.sessions)) {
            L.d("[Connection Queue] request ignored, 'sessions' consent not given");
            return;
        }

        if (duration > 0) {
            String data = prepareCommonRequestData();
            data += "&session_duration=" + duration;

            addRequestToQueue(data, false, null, ModuleAgents.RequestKind.SESSION_UPDATE);
            tick();
        }
    }

    public void changeDeviceId(String deviceId, String oldDeviceId) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] changeDeviceId");

        //the merge is filed under the new ID, which is always one the developer gave
        String data = prepareCommonRequestData(new DeviceId.Snapshot(deviceId, DeviceIdType.DEVELOPER_SUPPLIED));

        data += MERGE_REQUEST_TAG + UtilsNetworking.urlEncodeString(oldDeviceId);

        addRequestToQueue(data, false, null, ModuleAgents.RequestKind.IDENTITY_OR_CONSENT);
        tick();
    }

    public void tokenSession(String token, Countly.CountlyMessagingProvider provider) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] tokenSession");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.push)) {
            L.d("[Connection Queue] request ignored, 'push' consent not given");
            return;
        }

        L.d("[Connection Queue] Waiting for [" + tokenRequestDelayMs + "] ms before adding token request to queue");

        // To ensure begin_session will be fully processed by the server before token_session.
        // Scheduled on this queue's own backoff scheduler, NOT a method-local executor: the local one
        // leaked a worker thread per token refresh and outlived shutdownExecutors(), so a teardown inside
        // the 10-second window let the task write a token request carrying the pre-teardown device id
        // into a store that halt() had just cleared. The backoff scheduler is shutdownNow()-ed on
        // teardown, which cancels a not-yet-started task - exactly the wanted lifecycle.
        try {
            backoffScheduler_.schedule(new Runnable() {
                @Override
                public void run() {
                    //built when queued, not when scheduled: the device ID and the push consent can change during the wait
                    if (!consentProvider.getConsent(Countly.CountlyFeatureNames.push)) {
                        L.d("[Connection Queue] tokenSession, 'push' consent was removed during the wait, dropping the token request");
                        return;
                    }
                    final String data = prepareCommonRequestData()
                        + "&token_session=1"
                        + "&android_token=" + UtilsNetworking.urlEncodeString(token)
                        + "&token_provider=" + provider
                        + "&locale=" + UtilsNetworking.urlEncodeString(deviceInfo.mp.getLocale());

                    L.d("[Connection Queue] Finished waiting, adding token request");
                    addRequestToQueue(data, false, null);
                    tick();
                }
            }, tokenRequestDelayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            //the scheduler is already shut down: this queue was discarded by a teardown, drop the token
            //request rather than writing into a store the owning instance no longer manages
            L.d("[Connection Queue] tokenSession, queue is already torn down, dropping the token request");
        }
    }

    /**
     * Records a session end event for the app and sends it to the server. Duration is only included in
     * the session end event if it is more than zero.
     *
     * @param duration duration in seconds to extend the current app session
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void endSession(final int duration) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] endSession");

        String data = prepareCommonRequestData() + "&end_session=1" + (duration > 0 ? "&session_duration=" + duration : "");

        addRequestToQueue(data, false, null, ModuleAgents.RequestKind.SESSION_END);
        tick();
    }

    /**
     * Send user location
     */
    public void sendLocation(boolean locationDisabled, String locationCountryCode, String locationCity, String locationGpsCoordinates, String locationIpAddress) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendLocation");

        //the server uses the IP address only when a session begins
        String locationData = prepareLocationData(locationDisabled, locationCountryCode, locationCity, locationGpsCoordinates, null);
        if (locationData.isEmpty()) {
            L.d("[Connection Queue] sendLocation, nothing to send now, the next session has the IP address");
            return;
        }

        addRequestToQueue(prepareCommonRequestData() + locationData, false, null);

        tick();
    }

    /**
     * Send user data to the server.
     *
     * @throws java.lang.IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void sendUserData(String userdata) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendUserData");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.users)) {
            L.d("[Connection Queue] request ignored, 'users' consent not given");
            return;
        }

        String data = prepareCommonRequestData() + userdata;
        addRequestToQueue(data, false, null);
        tick();
    }

    public void sendIndirectAttribution(@NonNull String attributionObj) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendIndirectAttribution");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            L.d("[Connection Queue] request ignored, 'attribution' consent not given");
            return;
        }

        if (attributionObj.isEmpty()) {
            L.e("[Connection Queue] provided attribution ID is not valid, aborting");
            return;
        }

        String param = "&aid=" + UtilsNetworking.urlEncodeString(attributionObj);

        String data = prepareCommonRequestData() + param;
        addRequestToQueue(data, false, null);

        tick();
    }

    public void sendDirectAttributionTest(@NonNull String attributionData) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendDirectAttributionTest");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            L.d("[Connection Queue] request ignored, 'attribution' consent not given");
            return;
        }

        if (attributionData.isEmpty()) {
            L.w("[Connection Queue] sendDirectAttributionTest, attribution not sent, data is empty");
            return;
        }

        String res = "&attribution_data=" + UtilsNetworking.urlEncodeString(attributionData);

        String data = prepareCommonRequestData() + res;
        addRequestToQueue(data, false, null);

        tick();
    }

    public void sendDirectAttributionLegacy(@NonNull String campaignID, @Nullable String userID) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendDirectAttributionLegacy");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            L.d("[Connection Queue] request ignored, 'attribution' consent not given");
            return;
        }

        String res = (campaignID.isEmpty() ? "" : "&campaign_id=" + UtilsNetworking.urlEncodeString(campaignID))
            + (userID == null || userID.isEmpty() ? "" : "&campaign_user=" + UtilsNetworking.urlEncodeString(userID));

        if (res.length() == 0) {
            L.w("[Connection Queue] sendDirectAttributionLegacy, attribution not sent, both campaign ID and user ID are either null or empty");
            return;
        }

        String data = prepareCommonRequestData() + res;
        addRequestToQueue(data, false, null);

        tick();
    }

    /**
     * Reports a crash with device data to the server.
     *
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void sendCrashReport(@NonNull final String crashData, final boolean nonFatalCrash) {
        sendCrashReport(crashData, !nonFatalCrash, UtilsTime.getCurrentInstant(), null);
    }

    @Override
    public boolean sendCrashReport(@NonNull String crashData, long timestampMs, @Nullable DeviceId.Snapshot filedUnder) {
        return sendCrashReport(crashData, true, UtilsTime.Instant.get(timestampMs), filedUnder);
    }

    private boolean sendCrashReport(@NonNull String crashData, boolean writeInSync, @NonNull UtilsTime.Instant instant, @Nullable DeviceId.Snapshot filedUnder) {
        if (!checkInternalState()) {
            return false;
        }
        L.d("[Connection Queue] sendCrashReport");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.crashes)) {
            L.d("[Connection Queue] request ignored, 'crashes' consent not given");
            return true;
        }

        final String commonData = filedUnder == null ? prepareCommonRequestDataShort(instant) : prepareCommonRequestDataShort(instant, filedUnder);
        final String data = commonData + localTimeParams(instant) + "&crash=" + UtilsNetworking.urlEncodeString(crashData);

        //written in sync for a fatal crash, as the app is about to end
        addRequestToQueue(data, writeInSync, null);

        tick();
        return true;
    }

    /** Queues one 'sdk_logs' batch. Consent is checked by the caller, which holds the lines back until it is given. */
    public boolean sendSdkLogs(@NonNull final String logBatch) {
        return queueSingleParamRequest("sendSdkLogs", ModuleLog.keySdkLogs, logBatch, null);
    }

    /**
     * Queues the common parameters plus one URL encoded value and kicks the queue.
     *
     * @param filedUnder the device ID and type to file the request under, null for the current ones
     * @return false if the request was refused
     */
    private boolean queueSingleParamRequest(@NonNull final String caller, @NonNull final String key, @NonNull final String rawValue, @Nullable final DeviceId.Snapshot filedUnder) {
        if (!checkInternalState()) {
            return false;
        }
        if (!configProvider.getTrackingEnabled()) {
            //the store would drop it anyway, tell the caller so it can keep what it was about to send
            L.d("[ConnectionQueue] " + caller + ", tracking is disabled, request not queued");
            return false;
        }
        L.d("[ConnectionQueue] " + caller);

        String commonData = filedUnder == null ? prepareCommonRequestData() : prepareCommonRequestData(filedUnder);
        addRequestToQueue(commonData + "&" + key + "=" + UtilsNetworking.urlEncodeString(rawValue), false, null);
        tick();
        return true;
    }

    /**
     * Send a direct request to server
     * We have encoded each key and value as http url encoded.
     * You need to check the required consents by yourself before this call, we are just checking that if any consent is given.
     *
     * @param requestData key value pair for direct request
     */
    public void sendDirectRequest(@NonNull final Map<String, String> requestData) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendDirectRequest");

        if (!consentProvider.anyConsentGiven()) {
            L.d("[Connection Queue] request ignored, no consent given");
            return;
        }

        StringBuilder data = new StringBuilder(prepareCommonRequestData());

        data.append("&dr=1");

        for (Map.Entry<String, String> entry : requestData.entrySet()) {
            if (data.length() > 0) {
                data.append('&');
            }
            data.append(String.format("%s=%s",
                UtilsNetworking.urlEncodeString(entry.getKey()),
                UtilsNetworking.urlEncodeString(entry.getValue())
            ));
        }

        ModuleAgents.RequestKind kind = requestData.containsKey("metrics") ? ModuleAgents.RequestKind.DIRECT_WITH_METRICS : ModuleAgents.RequestKind.OTHER;
        addRequestToQueue(data.toString(), false, null, kind);
        tick();
    }

    @Override
    public void sendMetricsRequest(@NonNull String preparedMetrics) {
        if (!checkInternalState()) {
            return;
        }

        L.d("[ConnectionQueue] sendMetricsRequest");
        addRequestToQueue(prepareCommonRequestData() + "&metrics=" + preparedMetrics, false, null);
        tick();
    }

    /**
     * Queues the connection test report as its own request. There is no consent gate, as the connection test spec
     * requires: the report holds probe results only, though like every request it carries the device ID.
     */
    @Override
    public boolean sendConnectionTestResults(@NonNull String resultsJson, @Nullable DeviceId.Snapshot armedFor) {
        return queueSingleParamRequest("sendConnectionTestResults", ModuleConnectionTest.keyResults, resultsJson, armedFor);
    }

    /**
     * Records the specified events and sends them to the server.
     *
     * @param events URL-encoded JSON string of event data
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void recordEvents(final String events) {
        recordEvents(events, null);
    }

    /**
     * Records the specified events and sends them to the server.
     *
     * @param events URL-encoded JSON string of event data
     * @param callback InternalRequestCallback to be called when request is finished
     * @throws IllegalStateException if context, app key, store, or server URL have not been set
     */
    public void recordEvents(final String events, InternalRequestCallback callback) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendConsentChanges");

        ////////////////////////////////////////////////////
        ///CONSENT FOR EVENTS IS CHECKED ON EVENT CREATION//
        ////////////////////////////////////////////////////

        final String data = prepareCommonRequestData()
            + "&events=" + events;

        addRequestToQueue(data, false, callback);
        tick();
    }

    public void sendConsentChanges(String formattedConsentChanges) {
        if (!checkInternalState()) {
            return;
        }
        L.d("[Connection Queue] sendConsentChanges");

        final String data = prepareCommonRequestData()
            + "&consent=" + UtilsNetworking.urlEncodeString(formattedConsentChanges);

        addRequestToQueue(data, false, null, ModuleAgents.RequestKind.IDENTITY_OR_CONSENT);

        tick();
    }

    public void sendAPMCustomTrace(String key, Long durationMs, Long startMs, Long endMs, String customMetrics) {
        if (!checkInternalState()) {
            return;
        }

        L.d("[Connection Queue] sendAPMCustomTrace");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.apm)) {
            L.d("[Connection Queue] request ignored, 'apm' consent not given");
            return;
        }

        // https://abc.count.ly/i?app_key=xyz&device_id=pts911
        // &apm={"type":"device","name":"forLoopProfiling_1","apm_metrics":{"duration": 10, "memory": 200}, "stz": 1584698900, "etz": 1584699900}
        // &timestamp=1584698900&count=1

        String apmData = "{\"type\":\"device\",\"name\":" + Utils.jsonQuote(key) + ", \"apm_metrics\":{\"duration\": " + durationMs + customMetrics + "}, \"stz\": " + startMs + ", \"etz\": " + endMs + "}";

        final String data = prepareCommonRequestData()
            + "&count=1"
            + "&apm=" + UtilsNetworking.urlEncodeString(apmData);

        addRequestToQueue(data, false, null);

        tick();
    }

    public void sendAPMNetworkTrace(String networkTraceKey, Long responseTimeMs, int responseCode, int requestPayloadSize, int responsePayloadSize, Long startMs, Long endMs) {
        if (!checkInternalState()) {
            return;
        }

        L.d("[Connection Queue] sendAPMNetworkTrace");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.apm)) {
            L.d("[Connection Queue] request ignored, 'apm' consent not given");
            return;
        }

        // https://abc.count.ly/i?app_key=xyz&device_id=pts911
        // &apm={"type":"network","name":"/count.ly/about","apm_metrics":{"response_time":1330,"response_payload_size":120, "response_code": 300, "request_payload_size": 70}, "stz": 1584698900, "etz": 1584699900}
        // &timestamp=1584698900&count=1

        String apmMetrics = "{\"response_time\": " + responseTimeMs + ", \"response_payload_size\":" + responsePayloadSize + ", \"response_code\":" + responseCode + ", \"request_payload_size\":" + requestPayloadSize + "}";
        String apmData = "{\"type\":\"network\",\"name\":" + Utils.jsonQuote(networkTraceKey) + ", \"apm_metrics\":" + apmMetrics + ", \"stz\": " + startMs + ", \"etz\": " + endMs + "}";

        final String data = prepareCommonRequestData()
            + "&count=1"
            + "&apm=" + UtilsNetworking.urlEncodeString(apmData);

        addRequestToQueue(data, false, null);

        tick();
    }

    public void sendAPMAppStart(long durationMs, Long startMs, Long endMs) {
        if (!checkInternalState()) {
            return;
        }

        L.d("[Connection Queue] sendAPMAppStart");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.apm)) {
            L.d("[Connection Queue] request ignored, 'apm' consent not given");
            return;
        }
        //https://abc.count.ly/i?app_key=xyz&device_id=pts911&apm={"type":"device","name":"app_start","apm_metrics":{"duration": 15000}, "stz": 1584698900, "etz": 1584699900}
        // &timestamp=1584698900&count=1

        String apmData = "{\"type\":\"device\",\"name\":\"app_start\", \"apm_metrics\":{\"duration\": " + durationMs + "}, \"stz\": " + startMs + ", \"etz\": " + endMs + "}";

        final String data = prepareCommonRequestData()
            + "&count=1"
            + "&apm=" + UtilsNetworking.urlEncodeString(apmData);

        addRequestToQueue(data, false, null);

        tick();
    }

    public void sendAPMScreenTime(boolean recordForegroundTime, long durationMs, Long startMs, Long endMs) {
        if (!checkInternalState()) {
            return;
        }

        L.d("[Connection Queue] sendAPMScreenTime, recording foreground time: [" + recordForegroundTime + "]");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.apm)) {
            L.d("[Connection Queue] request ignored, 'apm' consent not given");
            return;
        }

        final String eventName = recordForegroundTime ? "app_in_foreground" : "app_in_background";

        String apmData = "{\"type\":\"device\",\"name\":\"" + eventName + "\", \"apm_metrics\":{\"duration\": " + durationMs + "}, \"stz\": " + startMs + ", \"etz\": " + endMs + "}";

        final String data = prepareCommonRequestData()
            + "&count=1"
            + "&apm=" + UtilsNetworking.urlEncodeString(apmData);

        addRequestToQueue(data, false, null);

        tick();
    }

    @NonNull
    String prepareCommonRequestData() {
        UtilsTime.Instant instant = UtilsTime.getCurrentInstant();
        return prepareCommonRequestDataShort(instant) + localTimeParams(instant);
    }

    /**
     * The parameters every request carries, for a request filed under the given device ID
     *
     * @param filedUnder the device ID the request is filed under and its type, sent as "t"
     * @return the common parameters
     */
    @NonNull
    String prepareCommonRequestData(@NonNull DeviceId.Snapshot filedUnder) {
        UtilsTime.Instant instant = UtilsTime.getCurrentInstant();
        return prepareCommonRequestDataShort(instant, filedUnder) + localTimeParams(instant);
    }

    /**
     * @return the local hour, day of the week and time zone of a request recorded at the given time
     */
    @NonNull
    private String localTimeParams(@NonNull UtilsTime.Instant instant) {
        return "&hour=" + instant.hour
            + "&dow=" + instant.dow
            + "&tz=" + deviceInfo.mp.getTimezoneOffset();
    }

    @NonNull
    String prepareCommonRequestDataShort() {
        UtilsTime.Instant instant = UtilsTime.getCurrentInstant();
        return prepareCommonRequestDataShort(instant);
    }

    @NonNull
    String prepareCommonRequestDataShort(@NonNull UtilsTime.Instant instant) {
        return prepareCommonRequestDataShort(instant, deviceIdProvider_.getDeviceIdInstance().snapshot());
    }

    @NonNull
    String prepareCommonRequestDataShort(@NonNull UtilsTime.Instant instant, @NonNull DeviceId.Snapshot filedUnder) {
        return "app_key=" + UtilsNetworking.urlEncodeString(baseInfoProvider.getAppKey())
            + "&device_id=" + UtilsNetworking.urlEncodeString(filedUnder.id)
            + "&timestamp=" + instant.timestampMs
            + "&sdk_version=" + cly.COUNTLY_SDK_VERSION_STRING
            + "&sdk_name=" + cly.COUNTLY_SDK_NAME
            + "&av=" + UtilsNetworking.urlEncodeString(deviceInfo.getAppVersionWithOverride(context_, metricOverride))
            + "&t=" + filedUnder.type.requestValue;
    }

    private String prepareLocationData(boolean locationDisabled, String locationCountryCode, String locationCity, String locationGpsCoordinates, String locationIpAddress) {
        StringBuilder data = new StringBuilder(128);

        if (locationDisabled || !consentProvider.getConsent(Countly.CountlyFeatureNames.location)) {
            //if location is disabled or consent not given, send empty location info
            //this way it is cleared server side and geoip is not used
            //do this only if allowed
            data.append("&location=");
        } else {
            //if we get here, location consent was given
            //location should be sent, add all the fields we have

            if (locationGpsCoordinates != null && !locationGpsCoordinates.isEmpty()) {
                data.append("&location=").append(UtilsNetworking.urlEncodeString(locationGpsCoordinates));
            }

            if (locationCity != null && !locationCity.isEmpty()) {
                data.append("&city=").append(UtilsNetworking.urlEncodeString(locationCity));
            }

            if (locationCountryCode != null && !locationCountryCode.isEmpty()) {
                data.append("&country_code=").append(UtilsNetworking.urlEncodeString(locationCountryCode));
            }

            if (locationIpAddress != null && !locationIpAddress.isEmpty()) {
                data.append("&ip_address=").append(UtilsNetworking.urlEncodeString(locationIpAddress));
            }
        }
        return data.toString();
    }

    public String prepareRemoteConfigRequest(@Nullable String keysInclude, @Nullable String keysExclude, @NonNull String preparedMetrics, boolean autoEnroll) {
        StringBuilder data = new StringBuilder(prepareCommonRequestData()).append("&method=rc");
        if (consentProvider.getConsent(Countly.CountlyFeatureNames.sessions)) {
            //add session data if consent given
            data.append("&metrics=").append(preparedMetrics);
        }

        //add key filters
        if (keysInclude != null) {
            data.append("&keys=").append(UtilsNetworking.urlEncodeString(keysInclude));
        } else if (keysExclude != null) {
            data.append("&omit_keys=").append(UtilsNetworking.urlEncodeString(keysExclude));
        }

        // if auto enroll was enabled add oi=1 to the request
        if (autoEnroll) {
            data.append("&oi=1");
        }

        ModuleAgents agents = cly != null ? cly.moduleAgents : null;
        return agents != null ? agents.withAgentMetric(data.toString()) : data.toString();
    }

    /**
     * To fetch all variants from the server. Something like this should be formed: method=ab_fetch_variants&app_key="APP_KEY"&device_id=DEVICE_ID
     * API end point for this is /i/sdk (also o/sdk)
     *
     * @return
     */
    public String prepareFetchAllVariants() {
        return prepareCommonRequestDataShort() + "&method=ab_fetch_variants";
    }

    /**
     * To fetch all experiments from the server. Something like this should be formed: method=ab_fetch_experiments&app_key="APP_KEY"&device_id=DEVICE_ID
     * Provides detailed experiment and variant information
     * API end point for this is /o/sdk
     *
     * @return
     */
    public String prepareFetchAllExperiments() {
        return prepareCommonRequestDataShort() + "&method=ab_fetch_experiments";
    }

    public String prepareEnrollVariant(String key, String variant) {
        String data = prepareCommonRequestDataShort()
            + "&method=ab_enroll_variant"
            + "&key=" + UtilsNetworking.urlEncodeString(key)
            + "&variant=" + UtilsNetworking.urlEncodeString(variant);

        return data;
    }

    public String prepareRatingWidgetRequest(String widgetId) {
        return prepareCommonRequestData() + "&widget_id=" + UtilsNetworking.urlEncodeString(widgetId);
    }

    public String prepareFeedbackListRequest() {
        return prepareCommonRequestData() + "&method=feedback";
    }

    /**
     * The request for the data of a feedback widget. "shown" makes the server count an impression of the widget.
     *
     * @param widgetId the ID of the widget
     * @param appVersion the version of the app the widget is shown in
     * @return the request data
     */
    @Override
    public String prepareFeedbackWidgetDataRequest(@NonNull String widgetId, @NonNull String appVersion) {
        return prepareCommonRequestData()
            + "&widget_id=" + UtilsNetworking.urlEncodeString(widgetId)
            + "&shown=1"
            + "&platform=android"
            + "&app_version=" + UtilsNetworking.urlEncodeString(appVersion);
    }

    /**
     * The base of the health check request, with the app version metrics when they are given.
     *
     * @param preparedMetrics URL encoded metrics, or null to send none, as without the metrics consent
     * @return the request data without the "hc" parameter
     */
    public String prepareHealthCheckRequest(@Nullable String preparedMetrics) {
        if (preparedMetrics == null) {
            return prepareCommonRequestData();
        }
        return prepareCommonRequestData() + "&metrics=" + preparedMetrics;
    }

    public String prepareFetchContents(int portraitWidth, int portraitHeight, int landscapeWidth, int landscapeHeight, String[] categories, String language, String deviceType, @Nullable String contentId) {

        JSONObject json = new JSONObject();
        try {
            JSONObject landscapeJson = new JSONObject();
            landscapeJson.put("w", landscapeWidth);
            landscapeJson.put("h", landscapeHeight);

            JSONObject portraitJson = new JSONObject();
            portraitJson.put("w", portraitWidth);
            portraitJson.put("h", portraitHeight);

            json.put("l", landscapeJson);
            json.put("p", portraitJson);
        } catch (JSONException e) {
            L.e("Error while preparing fetch contents request");
        }

        String request = prepareCommonRequestData() + "&method=queue" + "&category=" + Arrays.asList(categories) + "&resolution=" + UtilsNetworking.urlEncodeString(json.toString()) + "&la=" + language + "&dt=" + deviceType;

        if (contentId != null) {
            request += "&content_id=" + UtilsNetworking.urlEncodeString(contentId) + "&preview=true";
        }

        return request;
    }

    @Override
    public String prepareServerConfigRequest() {
        return prepareCommonRequestDataShort() + "&method=sc";
    }

    /**
     * Ensures that an executor has been created for ConnectionProcessor instances to be submitted to.
     */
    void ensureExecutor() {
        if (executor_ == null || executor_.isShutdown()) {
            if (L != null) {
                L.v("[ConnectionQueue] ensureExecutor, Creating new executor");
            }
            executor_ = Executors.newSingleThreadExecutor();
        }
    }

    /**
     * Releases this queue's worker threads. Called when the owning instance is halted, which discards
     * the whole ConnectionQueue and builds a new one on the next init - without this, every halt/init
     * cycle and every instance would strand its request executor and backoff scheduler threads, which
     * are non-daemon and therefore live for the rest of the process.
     * <p>
     * {@code shutdown()} rather than {@code shutdownNow()}: a request already being sent is allowed to
     * finish rather than being interrupted mid-flight. The processor then stops before its next request, so it
     * does not keep draining a queue that a later init of the same instance reads as well.
     */
    void shutdownExecutors() {
        //only new processors stop: a running one sends what the teardown queued until a queue claims the same storage
        tornDown_.set(true);
        if (executor_ != null) {
            //shutdown(), not shutdownNow(): a request already on the wire is allowed to finish rather than
            //being interrupted mid-flight
            executor_.shutdown();
        }
        //shutdownNow() for the backoff scheduler: a retry that has not started yet must NOT fire after the
        //owning instance is gone, because tick() would then revive this discarded queue through
        //ensureExecutor() and drain with a context that teardown already cleared
        backoffScheduler_.shutdownNow();
    }

    /**
     * Makes this queue the sender for a storage namespace. A processor that an earlier queue started on the same storage,
     * such as a stopped instance's that is still sending what its teardown queued, stops before its next request, and
     * this queue's processor waits for the answer to the one it has on its way, so the two do not send the same stored
     * requests side by side.
     *
     * @param storageNamespace the namespace of the storage this queue sends from
     */
    void claimStorage(@NonNull String storageNamespace) {
        //ConcurrentMap's own putIfAbsent, as computeIfAbsent and the one of Map need API 24
        SharedSending shared = sharedSendingByNamespace.get(storageNamespace);
        if (shared == null) {
            sharedSendingByNamespace.putIfAbsent(storageNamespace, new SharedSending());
            shared = sharedSendingByNamespace.get(storageNamespace);
        }
        synchronized (shared) {
            if (shared.owner != null && !processorStop_.equals(shared.owner)) {
                shared.owner.set(true);
            }
            shared.owner = processorStop_;
        }
        sharedSending = shared;
    }

    /**
     * What the queues over one storage share, as a stopped instance's queue may still wait for an answer when the next
     * init builds a queue over the same stored requests. Its monitor guards the fields and is taken before the store's.
     * A queue is known by its stop flag, so that a discarded one is not kept in memory.
     */
    private static final class SharedSending {
        /** The queue that sends from the storage, see {@link #claimStorage(String)}. */
        @Nullable AtomicBoolean owner;
        /** The queue whose processor took the request on its way. */
        @Nullable AtomicBoolean sender;
        /** What the storage holds now for the request on its way, null when there is none or a rewrite removed it. */
        @Nullable String requestOnItsWay;
    }

    /**
     * Stops this queue's processor before its next request, for a teardown that can not let it finish the queue.
     */
    void stopProcessor() {
        processorStop_.set(true);
    }

    /**
     * Starts ConnectionProcessor instances running in the background to
     * process the local connection queue data.
     * Does nothing if there is connection queue data or if a ConnectionProcessor
     * is already running.
     * <br>
     * Should only be called if SDK is initialized.
     * Synchronized: the log delivery and connection test threads call it too, and a race would submit two processors.
     */
    public synchronized void tick() {
        //todo enable later
        //assert storageProvider != null;
        if (tornDown_.get()) {
            L.d("[ConnectionQueue] tick, this queue was torn down, skipping tick");
            return;
        }
        if (backoff_.get()) {
            L.i("[ConnectionQueue] tick, currently backed off, skipping tick");
            return;
        }

        boolean rqEmpty = isRequestQueueEmpty(); // this is a heavy operation, do it only once. Why heavy? reading storage
        boolean cpDoneIfOngoing = connectionProcessorFuture_ != null && connectionProcessorFuture_.isDone();
        L.v("[ConnectionQueue] tick, IsRQEmpty:[" + rqEmpty + "], HasOngoingProcess:[" + (connectionProcessorFuture_ == null) + "], OngoingProcess_Done:[" + cpDoneIfOngoing + "]");

        if (cly == null || !cly.isInitialized()) {
            L.e("[ConnectionQueue] tick, SDK is not initialized");
            //attempting to tick when the SDK is not initialized
            return;
        }

        //an empty queue has nothing to hold back, and what waits for it to be empty goes on
        if (!rqEmpty && failedRequestCooldownEndMs_ != null) {
            long remainingMs = failedRequestCooldownEndMs_ - UtilsTime.monotonicTimeMs();
            if (remainingMs > 0) {
                L.d("[ConnectionQueue] tick, the cool-down after a failed request runs for another [" + remainingMs + "] ms, skipping tick");
                return;
            }
            failedRequestCooldownEndMs_ = null;
        }

        if (!rqEmpty && (connectionProcessorFuture_ == null || cpDoneIfOngoing)) {
            L.d("[ConnectionQueue] tick, Starting ConnectionProcessor");
            ensureExecutor();
            connectionProcessorFuture_ = executor_.submit(createConnectionProcessor());
        } else if (rqEmpty) {
            // only fire callback when queue is genuinely empty
            InternalRequestCallback globalCallback = internalRequestCallbacks.get(GLOBAL_RC_CALLBACK);
            if (globalCallback != null) {
                globalCallback.onRQFinished();
            }
        }
    }

    /**
     * Holds this queue back after a failed request, and tries the same request again when the cool-down is over.
     */
    synchronized void startFailedRequestCooldown() {
        if (tornDown_.get()) {
            return;
        }
        L.d("[ConnectionQueue] startFailedRequestCooldown, a request failed, trying it again in [" + failedRequestCooldownSeconds + "] seconds");
        final Long endMs = UtilsTime.monotonicTimeMs() + failedRequestCooldownSeconds * 1000L;
        failedRequestCooldownEndMs_ = endMs;
        try {
            backoffScheduler_.schedule(() -> endFailedRequestCooldown(endMs), failedRequestCooldownSeconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            L.d("[ConnectionQueue] startFailedRequestCooldown, this queue is being torn down, no retry is scheduled");
        }
    }

    /**
     * Ends a cool-down and sends the queue again. The scheduler's clock stands still in deep sleep, so a tick may have
     * ended that cool-down already and a later failure started another one, which stays.
     *
     * @param endMs the end of the cool-down this call belongs to
     */
    private synchronized void endFailedRequestCooldown(@NonNull Long endMs) {
        if (endMs.equals(failedRequestCooldownEndMs_)) {
            failedRequestCooldownEndMs_ = null;
        }
        tick();
    }

    public ConnectionProcessor createConnectionProcessor() {

        ConnectionProcessor cp = new ConnectionProcessor(baseInfoProvider.getServerURL(), storageProvider, deviceIdProvider_, configProvider, requestInfoProvider, sslSocketFactory_, requestHeaderCustomValues, L, healthTracker, new Runnable() {
            @Override
            public void run() {
                L.d("[ConnectionQueue] createConnectionProcessor:run, backed off, countdown started for " + configProvider.getBOMDuration() + " seconds");
                backoff_.set(true);
                backoffScheduler_.schedule(new Runnable() {
                    @Override public void run() {
                        L.d("[ConnectionQueue] createConnectionProcessor:run, countdown finished, running tick in background thread");
                        backoff_.set(false);
                        tick();
                    }
                }, configProvider.getBOMDuration(), TimeUnit.SECONDS);
            }
        }, internalRequestCallbacks);
        cp.pcc = pcc;
        cp.stopRequested = processorStop_;
        cp.baseInfoProvider = baseInfoProvider;
        cp.connectionFactory = connectionFactory_;
        cp.queue = this;
        return cp;
    }

    /**
     * Reads the stored requests for a processor that sends the first of them, and notes that one as on its way, so a
     * rewrite of the queue before its answer can follow it. While an earlier queue over the same storage has a stored
     * request on its way, this waits for the answer: the request is sent again only when that attempt failed.
     *
     * @return the stored requests, oldest first
     */
    @Nullable String[] storedRequestsToSend() {
        final SharedSending shared = sharedSending;
        synchronized (shared) {
            final long waitingSince = UtilsTime.getNanoTime();
            String[] storedRequests = storageProvider.getRequests();
            while (isOnItsWayFromEarlierQueue(storedRequests)) {
                long waitMs = earlierQueueWaitMs - TimeUnit.NANOSECONDS.toMillis(UtilsTime.getNanoTime() - waitingSince);
                if (waitMs <= 0) {
                    L.w("[ConnectionQueue] storedRequestsToSend, no answer yet to the request an earlier queue has on its way, sending it again");
                    break;
                }
                L.d("[ConnectionQueue] storedRequestsToSend, an earlier queue has a stored request on its way, waiting for its answer");
                try {
                    shared.wait(waitMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                storedRequests = storageProvider.getRequests();
            }
            //a stopped queue sends no more, and the one that took over may have a request on its way already
            if (!processorStop_.get()) {
                shared.sender = processorStop_;
                shared.requestOnItsWay = storedRequests != null && storedRequests.length > 0 ? storedRequests[0] : null;
            }
            return storedRequests;
        }
    }

    /**
     * Tells whether an earlier queue over the same storage waits for the answer to one of the stored requests. The caller
     * holds the monitor of {@link #sharedSending}. A stopped queue has nothing to wait for, as it sends no more.
     */
    private boolean isOnItsWayFromEarlierQueue(@Nullable String[] storedRequests) {
        return !processorStop_.get() && storedRequests != null && sharedSending.requestOnItsWay != null
            && !processorStop_.equals(sharedSending.sender) && Arrays.asList(storedRequests).contains(sharedSending.requestOnItsWay);
    }

    /**
     * Removes the request the processor took from the queue, as the queue holds it now: a rewrite since then may have
     * changed it, or removed it already.
     */
    void removeSentRequest() {
        final SharedSending shared = sharedSending;
        final String removed;
        synchronized (shared) {
            if (!processorStop_.equals(shared.sender) || shared.requestOnItsWay == null) {
                return;
            }
            removed = shared.requestOnItsWay;
            storageProvider.removeRequest(removed);
            shared.requestOnItsWay = null;
        }

        if (cly == null || !removed.contains(MERGE_REQUEST_TAG)) {
            return;
        }
        tellThatMergeRequestWasSent(cly);
        //this instance can have been removed while its request was on its way, and the one created since then waits for it
        Countly registered = Countly.getInstance(cly.instanceName_);
        if (registered != null && registered != cly) {
            tellThatMergeRequestWasSent(registered);
        }
    }

    /**
     * Has the automatic remote config download of an instance started when it waited for a merge request.
     *
     * @param instance the instance to tell, which can be in its teardown
     */
    private static void tellThatMergeRequestWasSent(@NonNull Countly instance) {
        ModuleRemoteConfig remoteConfigModule = instance.moduleRemoteConfig;
        if (remoteConfigModule != null) {
            remoteConfigModule.checkDownloadHeldForMerge();
        }
    }

    /**
     * Called when this queue's processor ended, so it waits for no answer any more: a queue that took over the storage
     * goes on, with the request that was on its way when its attempt failed.
     */
    void processorEnded() {
        final SharedSending shared = sharedSending;
        synchronized (shared) {
            if (processorStop_.equals(shared.sender)) {
                shared.requestOnItsWay = null;
                shared.notifyAll();
            }
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * The store's methods lock on the store, so holding it keeps the read and the write together: a new request can not
     * come in between, and neither can a processor's removal, which takes the shared monitor. The request on its way,
     * this queue's or an earlier one's, is followed to what the rewrite stores for it.
     */
    @Override
    public boolean rewriteStoredRequests(@NonNull StoredRequestsRewrite rewrite) {
        final SharedSending shared = sharedSending;
        final StorageProvider store = storageProvider;
        synchronized (shared) {
            synchronized (store) {
                store.rewriteHeldRequests(rewrite);
                String[] storedRequests = store.getRequests();
                if (storedRequests == null) {
                    storedRequests = new String[0];
                }
                List<String> rewritten = rewrite.rewrite(storedRequests);
                if (rewritten == null) {
                    return false;
                }
                store.replaceRequestList(rewritten);
                if (shared.requestOnItsWay != null) {
                    int index = Arrays.asList(storedRequests).indexOf(shared.requestOnItsWay);
                    if (rewritten.size() == storedRequests.length && index >= 0) {
                        shared.requestOnItsWay = rewritten.get(index);
                    } else if (!rewritten.contains(shared.requestOnItsWay)) {
                        shared.requestOnItsWay = null;
                    }
                }
                return true;
            }
        }
    }

    /** @return the SSL socket factory this queue's requests go through, null for the platform default */
    @Nullable SSLSocketFactory getSslSocketFactory() {
        return sslSocketFactory_;
    }

    @Override
    public boolean queueContainsSdkLogs() {
        final String sdkLogsTag = "&" + ModuleLog.transportMarker;
        for (String storedRequest : storageProvider.getRequests()) {
            if (storedRequest.contains(sdkLogsTag)) {
                return true;
            }
        }
        return storageProvider.heldRequestsContain(sdkLogsTag);
    }

    public boolean queueContainsTemporaryIdItems() {
        String[] storedRequests = storageProvider.getRequests();
        String temporaryIdTag = "&device_id=" + DeviceId.temporaryCountlyDeviceId;

        for (String storedRequest : storedRequests) {
            if (storedRequest.contains(temporaryIdTag)) {
                return true;
            }
        }

        return storageProvider.heldRequestsContain(temporaryIdTag);
    }

    @Override
    public boolean queueContainsMergeRequest(@NonNull String deviceId) {
        String appKeyTag = "app_key=" + UtilsNetworking.urlEncodeString(baseInfoProvider.getAppKey()) + "&";
        String deviceIdTag = "&device_id=" + UtilsNetworking.urlEncodeString(deviceId) + "&";
        for (String storedRequest : storageProvider.getRequests()) {
            if (storedRequest.contains(MERGE_REQUEST_TAG) && storedRequest.contains(deviceIdTag) && storedRequest.contains(appKeyTag)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds a request to the queue with an optional callback.
     * <p>
     * The request gets the "_agent" metric when the agents module has something to report, unless it is a direct
     * request that brings metrics of its own. While agents are ignored and the app shows that software or an AI agent
     * drives it, only the requests the agents module admits are queued, see
     * {@link ModuleAgents#admitsRequest(ModuleAgents.RequestKind)}; a callback hears of a dropped one as a failed request.
     * <p>
     * When a callback is provided:
     * - A unique UUID is generated and stored with the callback in internalRequestCallbacks
     * - The callback_id is appended to the request data
     * - When the request completes (success, failure, or dropped), the callback is invoked and removed
     *
     * @param requestData The request data to queue
     * @param writeInSync Whether to write synchronously (used for crash reports)
     * @param callback Optional callback to be notified when the request completes. May be null.
     */
    void addRequestToQueue(final @NonNull String requestData, final boolean writeInSync, InternalRequestCallback callback) {
        addRequestToQueue(requestData, writeInSync, callback, ModuleAgents.RequestKind.OTHER);
    }

    /**
     * Adds a request to the queue, see {@link #addRequestToQueue(String, boolean, InternalRequestCallback)}
     *
     * @param requestData The request data to queue
     * @param writeInSync Whether to write synchronously (used for crash reports)
     * @param callback Optional callback to be notified when the request completes. May be null.
     * @param kind what the request does, which decides whether it is kept while agents are ignored and gets the metric
     */
    void addRequestToQueue(final @NonNull String requestData, final boolean writeInSync, InternalRequestCallback callback, @NonNull ModuleAgents.RequestKind kind) {
        String data = requestData;
        ModuleAgents agents = cly != null ? cly.moduleAgents : null;
        if (agents != null) {
            if (!agents.admitsRequest(kind)) {
                L.d("[ConnectionQueue] addRequestToQueue, software or an AI agent drives the app and agents are ignored, the request is not queued");
                if (callback != null) {
                    callback.onRequestCompleted("Requests are not sent while agents are ignored", false);
                }
                return;
            }
            if (kind != ModuleAgents.RequestKind.DIRECT_WITH_METRICS) {
                data = agents.withAgentMetric(data);
            }
        }

        if (callback == null) {
            storageProvider.addRequest(data, writeInSync);
        } else {
            String callbackID = UUID.randomUUID().toString();
            internalRequestCallbacks.put(callbackID, callback);
            String callbackParam = "&callback_id=" + UtilsNetworking.urlEncodeString(callbackID);
            storageProvider.addRequest(data + callbackParam, writeInSync);
        }
    }

    /**
     * Registers an action to be executed when the request queue finishes processing (becomes empty).
     * <p>
     * Important behaviors:
     * - Actions persist across multiple queue completions (they are NOT automatically cleared)
     * - Actions are executed in the order they were registered
     * - If an action throws an exception, it is logged but does not prevent other actions from running
     * - To clear all actions, call {@link #flushInternalGlobalRequestCallbackActions()}
     *
     * @param runnable The action to execute when the queue finishes
     */
    public void registerInternalGlobalRequestCallbackAction(Runnable runnable) {
        internalGlobalRequestCallbackActions.add(runnable);
    }

    /**
     * Clears all registered global request callback actions.
     * <p>
     * After calling this method, no actions will be executed on future queue completions
     * until new actions are registered via {@link #registerInternalGlobalRequestCallbackAction(Runnable)}.
     */
    void flushInternalGlobalRequestCallbackActions() {
        internalGlobalRequestCallbackActions.clear();
    }

    /**
     * Returns true if no requests are current stored, false otherwise.
     */
    boolean isRequestQueueEmpty() {
        String rawRequestQueue = storageProvider.getRequestQueueRaw();
        return rawRequestQueue.isEmpty();
    }

    // for unit testing
    ExecutorService getExecutor() {
        return executor_;
    }

    void setExecutor(final ExecutorService executor) {
        executor_ = executor;
    }

    Future<?> getConnectionProcessorFuture() {
        return connectionProcessorFuture_;
    }

    void setConnectionProcessorFuture(final Future<?> connectionProcessorFuture) {
        connectionProcessorFuture_ = connectionProcessorFuture;
    }
}