package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Map;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;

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
     * Queues the report of a crash that did not happen now, such as one of an earlier run.
     *
     * @param crashData the crash as a JSON object
     * @param nonFatalCrash false when the crash ended the app
     * @param timestampMs when it happened, in milliseconds since the epoch
     */
    void sendCrashReport(@NonNull String crashData, boolean nonFatalCrash, long timestampMs);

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
     * Sends a file with some fields at once, as a request outside the queue, and waits for the answer. The common parameters
     * are made at each call, so a file that is sent again carries the time of that attempt.
     *
     * @param endpoint the path on the server
     * @param filedUnder the device ID the request is filed under and its type
     * @param fields the fields that follow the common parameters, in the order they are sent in
     * @param file the file
     * @return the answer, with the status 0 when none came, or null when nothing may be sent now: networking is off, the
     * device ID is a temporary one, or the SDK halted
     */
    @Nullable ServerAnswer sendFile(@NonNull String endpoint, @NonNull DeviceId.Snapshot filedUnder, @NonNull Map<String, String> fields, @NonNull RequestFile file);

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

    void tick();

    ConnectionProcessor createConnectionProcessor();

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
