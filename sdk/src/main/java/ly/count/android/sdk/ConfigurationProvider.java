package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Map;
import java.util.Set;

interface ConfigurationProvider {
    boolean getNetworkingEnabled();

    boolean getTrackingEnabled();

    boolean getSessionTrackingEnabled();

    boolean getViewTrackingEnabled();

    boolean getCustomEventTrackingEnabled();

    boolean getContentZoneEnabled();

    boolean getCrashReportingEnabled();

    boolean getAutomaticSessionTrackingEnabled();

    boolean getAutomaticViewTrackingEnabled();

    boolean getAutomaticCrashReportingEnabled();

    boolean getLocationTrackingEnabled();

    boolean getRefreshContentZoneEnabled();

    // BACKOFF MECHANISM
    boolean getBOMEnabled();

    int getBOMAcceptedTimeoutSeconds();

    double getBOMRQPercentage();

    int getBOMRequestAge();

    int getBOMDuration();

    int getRequestTimeoutDurationMillis();

    int getUserPropertyCacheLimit();

    // LISTING FILTERS

    FilterList<Set<String>> getEventFilterList();

    FilterList<Set<String>> getUserPropertyFilterList();

    FilterList<Set<String>> getSegmentationFilterList();

    FilterList<Map<String, Set<String>>> getEventSegmentationFilterList();

    Set<String> getJourneyTriggerEvents();

    Set<String> getJourneyTriggerViews();

    /**
     * @return the content triggers ("jt") of the behavior settings in use, null when they have none or when
     * disableAutoContentTriggers is set
     */
    @Nullable ContentTriggers getContentTriggers();

    // REQUEST COMPRESSION

    /**
     * @return whether a request body may be sent gzip-compressed now: the developer enabled it, the current server
     * said in its SDK behavior settings answer that it reads compressed bodies, and no compressed request was refused
     * since that answer
     */
    default boolean getRequestCompressionEnabled() {
        return false;
    }

    /**
     * Stops request compression until the next SDK behavior settings answer says that the server reads compressed
     * bodies, or the SDK starts again; called after the server or something in front of it answered a compressed
     * request without accepting it
     */
    default void blockRequestCompression() {
    }

    // AGENT SIGNALS

    /**
     * @return whether requests carry the "_agent" metric ("ags")
     */
    default boolean getAgentSignalsEnabled() {
        return true;
    }

    /**
     * @return whether nothing is queued while software or an AI agent drives the app ("iga")
     */
    default boolean getIgnoreAgentsEnabled() {
        return false;
    }

    /**
     * @return whether the touches are watched for ones that software injected ("agb")
     */
    default boolean getAgentBehaviorEnabled() {
        return false;
    }

    // PER USER LOG GATHERING

    // The defaults below are the "no directive seen yet" state, so a provider that does not deal with log
    // gathering (test fakes included) does not have to spell them out.

    /**
     * @return whether a log gathering directive has been seen at all and, if it has, what it decided
     */
    default @NonNull ModuleConfiguration.LogGatheringState getLogGatheringState() {
        return ModuleConfiguration.LogGatheringState.UNDECIDED;
    }

    /**
     * @return the gather id that every uploaded batch has to carry, null while log gathering is not on
     */
    default @Nullable String getLogGatheringId() {
        return null;
    }

    /**
     * @return the level characters to gather, a subset of "ewidv" (e=Error w=Warning i=Info d=Debug v=Verbose), never empty
     */
    default @NonNull String getLogGatheringLevels() {
        return ModuleConfiguration.logGatheringAllLevels;
    }

    /**
     * @return how many lines to buffer before uploading a batch, always within [10, 500]
     */
    default int getLogGatheringBatchSize() {
        return ModuleConfiguration.logGatheringDefaultBatchSize;
    }

    class FilterList<T> {
        final T filterList;
        final boolean isWhitelist;

        FilterList(T filterList, boolean isWhitelist) {
            this.filterList = filterList;
            this.isWhitelist = isWhitelist;
        }
    }
}
