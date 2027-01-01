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

    void sendCrashReport(@NonNull final String crashData, final boolean nonFatalCrash);

    /**
     * Queues the report of a crash that did not happen now, such as one of an earlier run. It is written to the disk
     * before the call returns, unless the SDK records nothing now or holds it in memory until the user decided about the consent.
     *
     * @param crashData the crash as a JSON object
     * @param timestampMs when it happened, in milliseconds since the epoch
     * @param filedUnder the device ID and type to file the report under, null for the current ones
     * @return false if the queue refused it because the SDK was stopped, and the caller still owns the report. True also when it
     * is dropped, as the consent is missing or tracking is off
     */
    boolean sendCrashReport(@NonNull String crashData, long timestampMs, @Nullable DeviceId.Snapshot filedUnder);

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
     * @param armedFor the device ID the test was armed for and its type, null for the current ones
     * @return false when the queue refused the report
     */
    boolean sendConnectionTestResults(@NonNull String resultsJson, @Nullable DeviceId.Snapshot armedFor);

    void enrollToKeys(@NonNull String[] keys);

    void exitForKeys(@NonNull String[] keys);

    //todo these should be moved or replaced in the future
    boolean queueContainsTemporaryIdItems();

    /**
     * @param deviceId the ID the previous one is merged into
     * @return true while a request that merges a previous device ID into the given one, for the current app key, is stored
     */
    boolean queueContainsMergeRequest(@NonNull String deviceId);

    void tick();

    ConnectionProcessor createConnectionProcessor();

    /**
     * Tells whether certificate or public key pinning keeps requests from going to a URL. Only an https server has a
     * certificate to check, so with pins configured nothing is sent to any other one.
     *
     * @param url the server URL, or the URL of a request
     * @return true when pins are configured and the URL is not an https one
     */
    boolean isRefusedByPinning(@NonNull String url);

    String prepareRemoteConfigRequest(@Nullable String keysInclude, @Nullable String keysExclude, @NonNull String preparedMetrics, boolean autoEnroll);

    String prepareFetchAllVariants(); // for fetching all A/B test variants

    String prepareFetchAllExperiments(); // for fetching all A/B test information (like with exp ID, definition etc, including variants)

    String prepareEnrollVariant(String key, String Variant); // for enrolling to an A/B test variant

    String prepareRatingWidgetRequest(String widgetId);

    String prepareFeedbackListRequest();

    String prepareFeedbackWidgetDataRequest(@NonNull String widgetId, @NonNull String appVersion);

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
