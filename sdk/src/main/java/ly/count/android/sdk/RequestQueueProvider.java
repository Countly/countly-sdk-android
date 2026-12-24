package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Map;

interface RequestQueueProvider {
    void beginSession(boolean locationDisabled, @Nullable String locationCountryCode, @Nullable String locationCity, @Nullable String locationGpsCoordinates, @Nullable String locationIpAddress, @NonNull String preparedMetrics);

    void updateSession(final int duration);

    void changeDeviceId(String deviceId, String oldDeviceId);

    void tokenSession(String token, Countly.CountlyMessagingProvider provider);

    void endSession(final int duration);

    void sendLocation(boolean locationDisabled, String locationCountryCode, String locationCity, String locationGpsCoordinates, String locationIpAddress);

    void sendUserData(String userdata);

    void sendIndirectAttribution(@NonNull String attributionObj);

    void sendDirectAttributionLegacy(@NonNull String campaignID, @Nullable String userID);

    void sendDirectAttributionTest(@NonNull String attributionData);

    /**
     * Sends a raw attribution signal the server parses: attribution={"type":type,"value":value}
     *
     * @param type the signal type
     * @param value the raw value
     * @return false when the request was not queued (no consent, tracking disabled), so the caller keeps it for later
     */
    boolean sendAttributionSignal(@NonNull String type, @NonNull String value);

    /**
     * Sends a signal with fields beyond type and value, or a list of signals: attribution=signalsJson
     *
     * @param signalsJson one signal as a JSON object, or several as a JSON array
     * @return false when the request was not queued, as sendAttributionSignal
     */
    boolean sendAttributionSignals(@NonNull String signalsJson);

    void sendCrashReport(@NonNull final String crashData, final boolean nonFatalCrash);

    /**
     * @return true if the batch was queued, false if the queue refused it and the caller still owns the lines
     */
    boolean sendSdkLogs(@NonNull final String logBatch);

    /** @return true while the queue still holds an 'sdk_logs' request that has not been sent */
    boolean queueContainsSdkLogs();

    void recordEvents(final String events);

    void recordEvents(final String events, @Nullable InternalRequestCallback callback);

    void sendConsentChanges(String formattedConsentChanges);

    void sendAPMCustomTrace(String key, Long durationMs, Long startMs, Long endMs, String customMetrics);

    void sendAPMNetworkTrace(String networkTraceKey, Long responseTimeMs, int responseCode, int requestPayloadSize, int responsePayloadSize, Long startMs, Long endMs);

    void sendAPMAppStart(long durationMs, Long startMs, Long endMs);

    void sendAPMScreenTime(boolean recordForegroundTime, long durationMs, Long startMs, Long endMs);

    void sendDirectRequest(@NonNull final Map<String, String> requestData);

    void sendMetricsRequest(@NonNull String preparedMetrics);

    /**
     * Queues the connection test report as its own request.
     *
     * @param resultsJson the report
     * @param deviceId the device ID the test was armed for, null for the current one
     * @return false when the queue refused the report
     */
    boolean sendConnectionTestResults(@NonNull String resultsJson, @Nullable String deviceId);

    void enrollToKeys(@NonNull String[] keys);

    void exitForKeys(@NonNull String[] keys);

    //todo these should be moved or replaced in the future
    boolean queueContainsTemporaryIdItems();

    void tick();

    ConnectionProcessor createConnectionProcessor();

    String prepareRemoteConfigRequest(@Nullable String keysInclude, @Nullable String keysExclude, @NonNull String preparedMetrics, boolean autoEnroll);

    String prepareFetchAllVariants(); // for fetching all A/B test variants

    String prepareFetchAllExperiments(); // for fetching all A/B test information (like with exp ID, definition etc, including variants)

    String prepareEnrollVariant(String key, String Variant); // for enrolling to an A/B test variant

    String prepareRatingWidgetRequest(String widgetId);

    String prepareFeedbackListRequest();

    String prepareServerConfigRequest();

    String prepareHealthCheckRequest(String preparedMetrics);

    String prepareFetchContents(int portraitWidth, int portraitHeight, int landscapeWidth, int landscapeHeight, String[] categories, String language, String deviceType, @Nullable String contentId);

    void registerInternalGlobalRequestCallbackAction(Runnable runnable);

    /**
     * Replaces the stored requests with what the rewrite gives for them, as one step against the requests sent and
     * recorded meanwhile.
     *
     * @param rewrite gives the requests to store in place of the stored ones
     * @return true when the rewritten requests were stored, false when the rewrite gave null and nothing was written
     */
    boolean rewriteStoredRequests(@NonNull StoredRequestsRewrite rewrite);
}
