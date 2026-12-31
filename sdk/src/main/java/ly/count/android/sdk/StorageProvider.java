package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

interface StorageProvider {
    String[] getRequests();

    String[] getEvents();

    List<Event> getEventList();

    @NonNull String getRequestQueueRaw();

    void addRequest(final String requestStr, final boolean writeInSync);

    void removeRequest(final String requestStr);

    void replaceRequests(final String[] newConns);

    void replaceRequestList(final List<String> newConns);

    /**
     * Rewrites the requests that are held in memory apart from the stored ones, in one step against new requests.
     *
     * @param rewrite gives the requests to hold in place of the held ones, or null to leave them. Not called when none are held
     */
    void rewriteHeldRequests(@NonNull StoredRequestsRewrite rewrite);

    /**
     * @param text the text to look for
     * @return true when a request that is held in memory apart from the stored ones has the text
     */
    boolean heldRequestsContain(@NonNull String text);

    void removeEvents(final List<Event> eventsToRemove);

    int getEventQueueSize();

    int getMaxRequestQueueSize();

    String getEventsForRequestAndEmptyEventQueue();

    @Nullable String getDeviceID();

    @Nullable String getDeviceIDType();

    void setDeviceID(String id);

    void setDeviceIDType(String type);

    /**
     * Stores the device ID and its type in one write, so that a stored ID never has the type of the one before it.
     *
     * @param id the device ID, null to remove the stored one
     * @param type the type of the device ID, null to remove the stored one
     */
    void setDeviceIDAndType(@Nullable String id, @Nullable String type);

    void setStarRatingPreferences(String preferences);//not integrated

    String getStarRatingPreferences();//not integrated

    void setCachedAdvertisingId(String advertisingId);//not integrated

    String getCachedAdvertisingId();//not integrated

    void setRemoteConfigValues(String values);//not integrated

    String getRemoteConfigValues();//not integrated

    void esWriteCacheToStorage(@Nullable ExplicitStorageCallback callback);//required for explicit storage

    void setServerConfig(String config);

    String getServerConfig();

    //fields for data migration
    int getDataSchemaVersion();

    void setDataSchemaVersion(int version);

    boolean anythingSetInStorage();

    /**
     * Stores when each content trigger last started a round, so that its gap holds after a restart
     *
     * @param gaps a JSON object of gap key to milliseconds
     */
    void setContentTriggerGaps(@NonNull String gaps);

    /**
     * @return the times content triggers last started a round, a JSON object of gap key to milliseconds, "" when none
     */
    @NonNull String getContentTriggerGaps();

    @NonNull String getHealthCheckCounterState();

    void setHealthCheckCounterState(String counterState);

    /**
     * Adds one automatically detected crash to the count the next start reports in the health check, without the health
     * check counters, because it runs while the crash is reported. Call it before the crash report is queued: the
     * synchronous save of the report writes the count to storage too.
     */
    void incrementAutomaticCrashCount();

    /**
     * Returns the automatically detected crashes counted since the last call, and sets the stored count back to 0.
     *
     * @return the stored count of automatically detected crashes
     */
    int takeAutomaticCrashCount();

    /**
     * Stores up to when the ANR records of Android were handled and which versions of the app ran, in one write that is on the
     * disk when the call returns.
     *
     * @param handledUntilMs records up to this time are handled, in milliseconds since the epoch
     * @param appVersions the {@link AppVersionHistory} that later records belong to
     */
    void setAnrState(long handledUntilMs, @NonNull String appVersions);

    /**
     * @return up to when the ANR records were handled, in milliseconds since the epoch, 0 before the first start that reads them
     */
    long getAnrHandledUntilMs();

    /**
     * @return the {@link AppVersionHistory} stored with the ANR records, "" when there is none
     */
    @NonNull String getAnrAppVersion();

    /**
     * Stores up to when the low memory kills Android recorded were handled and which versions of the app ran, in one write that
     * is on the disk when the call returns.
     *
     * @param handledUntilMs records up to this time are handled, in milliseconds since the epoch
     * @param appVersions the {@link AppVersionHistory} that later records belong to
     */
    void setLowMemoryKillState(long handledUntilMs, @NonNull String appVersions);

    /**
     * @return up to when the low memory kills were handled, in milliseconds since the epoch, 0 before the first start that reads them
     */
    long getLowMemoryKillHandledUntilMs();

    /**
     * @return the {@link AppVersionHistory} stored with the low memory kills, "" when there is none
     */
    @NonNull String getLowMemoryKillAppVersion();
}
