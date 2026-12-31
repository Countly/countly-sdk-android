package ly.count.android.sdk;

import android.util.Log;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;

import static ly.count.android.sdk.ModuleConfiguration.keyLGBatchSize;
import static ly.count.android.sdk.ModuleConfiguration.keyLGEnabled;
import static ly.count.android.sdk.ModuleConfiguration.keyLGId;
import static ly.count.android.sdk.ModuleConfiguration.keyLGLevels;
import static ly.count.android.sdk.ModuleConfiguration.keyRAutomaticCrashReporting;
import static ly.count.android.sdk.ModuleConfiguration.keyRAutomaticSessionTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRAutomaticViewTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRConfig;
import static ly.count.android.sdk.ModuleConfiguration.keyRConsentRequired;
import static ly.count.android.sdk.ModuleConfiguration.keyRContentZoneInterval;
import static ly.count.android.sdk.ModuleConfiguration.keyRCrashReporting;
import static ly.count.android.sdk.ModuleConfiguration.keyRCustomEventTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRDropOldRequestTime;
import static ly.count.android.sdk.ModuleConfiguration.keyREnterContentZone;
import static ly.count.android.sdk.ModuleConfiguration.keyREventBlacklist;
import static ly.count.android.sdk.ModuleConfiguration.keyREventQueueSize;
import static ly.count.android.sdk.ModuleConfiguration.keyREventSegmentationBlacklist;
import static ly.count.android.sdk.ModuleConfiguration.keyREventSegmentationWhitelist;
import static ly.count.android.sdk.ModuleConfiguration.keyREventWhitelist;
import static ly.count.android.sdk.ModuleConfiguration.keyRJourneyTriggerEvents;
import static ly.count.android.sdk.ModuleConfiguration.keyRJourneyTriggerViews;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitBreadcrumb;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitKeyLength;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitSegValues;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitTraceLength;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitTraceLine;
import static ly.count.android.sdk.ModuleConfiguration.keyRLimitValueSize;
import static ly.count.android.sdk.ModuleConfiguration.keyRLocationTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRLogGathering;
import static ly.count.android.sdk.ModuleConfiguration.keyRLogging;
import static ly.count.android.sdk.ModuleConfiguration.keyRNetworking;
import static ly.count.android.sdk.ModuleConfiguration.keyRRefreshContentZone;
import static ly.count.android.sdk.ModuleConfiguration.keyRReqQueueSize;
import static ly.count.android.sdk.ModuleConfiguration.keyRSegmentationBlacklist;
import static ly.count.android.sdk.ModuleConfiguration.keyRSegmentationWhitelist;
import static ly.count.android.sdk.ModuleConfiguration.keyRServerConfigUpdateInterval;
import static ly.count.android.sdk.ModuleConfiguration.keyRSessionTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRSessionUpdateInterval;
import static ly.count.android.sdk.ModuleConfiguration.keyRTimestamp;
import static ly.count.android.sdk.ModuleConfiguration.keyRTracking;
import static ly.count.android.sdk.ModuleConfiguration.keyRUserPropertyBlacklist;
import static ly.count.android.sdk.ModuleConfiguration.keyRUserPropertyCacheLimit;
import static ly.count.android.sdk.ModuleConfiguration.keyRUserPropertyWhitelist;
import static ly.count.android.sdk.ModuleConfiguration.keyRVersion;
import static ly.count.android.sdk.ModuleConfiguration.keyRViewTracking;

class ServerConfigBuilder {
    final Map<String, Object> config;
    /**
     * Keys that sit NEXT to 'c' in the response, not inside it. Holds both the ones this SDK supports, like the
     * 'lg' log gathering directive, and the ones it does not, like the 'ct' connection test flag.
     */
    final Map<String, Object> topLevelKeys;
    private long timestamp;
    private String version;

    public ServerConfigBuilder() {
        config = new HashMap<>();
        topLevelKeys = new HashMap<>();
        timestamp = System.currentTimeMillis();
        version = "1";
    }

    ServerConfigBuilder timestamp(long timestamp) {
        this.timestamp = timestamp;
        return this;
    }

    ServerConfigBuilder version(String version) {
        this.version = version;
        return this;
    }

    ServerConfigBuilder tracking(boolean enabled) {
        config.put(keyRTracking, enabled);
        return this;
    }

    ServerConfigBuilder networking(boolean enabled) {
        config.put(keyRNetworking, enabled);
        return this;
    }

    ServerConfigBuilder crashReporting(boolean enabled) {
        config.put(keyRCrashReporting, enabled);
        return this;
    }

    ServerConfigBuilder viewTracking(boolean enabled) {
        config.put(keyRViewTracking, enabled);
        return this;
    }

    ServerConfigBuilder sessionTracking(boolean enabled) {
        config.put(keyRSessionTracking, enabled);
        return this;
    }

    ServerConfigBuilder customEventTracking(boolean enabled) {
        config.put(keyRCustomEventTracking, enabled);
        return this;
    }

    ServerConfigBuilder automaticSessionTracking(boolean enabled) {
        config.put(keyRAutomaticSessionTracking, enabled);
        return this;
    }

    ServerConfigBuilder automaticViewTracking(boolean enabled) {
        config.put(keyRAutomaticViewTracking, enabled);
        return this;
    }

    ServerConfigBuilder automaticCrashReporting(boolean enabled) {
        config.put(keyRAutomaticCrashReporting, enabled);
        return this;
    }

    ServerConfigBuilder contentZone(boolean enabled) {
        config.put(keyREnterContentZone, enabled);
        return this;
    }

    ServerConfigBuilder locationTracking(boolean enabled) {
        config.put(keyRLocationTracking, enabled);
        return this;
    }

    ServerConfigBuilder refreshContentZone(boolean enabled) {
        config.put(keyRRefreshContentZone, enabled);
        return this;
    }

    /**
     * @param enabled whether the request queue backs off from a slow server
     * @return this builder
     */
    ServerConfigBuilder backoffMechanism(boolean enabled) {
        config.put(ModuleConfiguration.keyRBackoffMechanism, enabled);
        return this;
    }

    ServerConfigBuilder serverConfigUpdateInterval(int interval) {
        config.put(keyRServerConfigUpdateInterval, interval);
        return this;
    }

    ServerConfigBuilder requestQueueSize(int size) {
        config.put(keyRReqQueueSize, size);
        return this;
    }

    ServerConfigBuilder eventQueueSize(int size) {
        config.put(keyREventQueueSize, size);
        return this;
    }

    ServerConfigBuilder logging(boolean enabled) {
        config.put(keyRLogging, enabled);
        return this;
    }

    ServerConfigBuilder sessionUpdateInterval(int interval) {
        config.put(keyRSessionUpdateInterval, interval);
        return this;
    }

    ServerConfigBuilder contentZoneInterval(int interval) {
        config.put(keyRContentZoneInterval, interval);
        return this;
    }

    ServerConfigBuilder consentRequired(boolean required) {
        config.put(keyRConsentRequired, required);
        return this;
    }

    ServerConfigBuilder dropOldRequestTime(int hours) {
        config.put(keyRDropOldRequestTime, hours);
        return this;
    }

    ServerConfigBuilder keyLengthLimit(int limit) {
        config.put(keyRLimitKeyLength, limit);
        return this;
    }

    ServerConfigBuilder valueSizeLimit(int limit) {
        config.put(keyRLimitValueSize, limit);
        return this;
    }

    ServerConfigBuilder segmentationValuesLimit(int limit) {
        config.put(keyRLimitSegValues, limit);
        return this;
    }

    ServerConfigBuilder breadcrumbLimit(int limit) {
        config.put(keyRLimitBreadcrumb, limit);
        return this;
    }

    ServerConfigBuilder traceLengthLimit(int limit) {
        config.put(keyRLimitTraceLength, limit);
        return this;
    }

    ServerConfigBuilder traceLinesLimit(int limit) {
        config.put(keyRLimitTraceLine, limit);
        return this;
    }

    ServerConfigBuilder userPropertyCacheLimit(int limit) {
        config.put(keyRUserPropertyCacheLimit, limit);
        return this;
    }

    ServerConfigBuilder eventFilterList(Set<String> filterList, boolean isWhitelist) {
        // Remove the conflicting key to ensure mutual exclusivity
        if (isWhitelist) {
            config.remove(keyREventBlacklist);
            config.put(keyREventWhitelist, filterList);
        } else {
            config.remove(keyREventWhitelist);
            config.put(keyREventBlacklist, filterList);
        }
        return this;
    }

    ServerConfigBuilder userPropertyFilterList(Set<String> filterList, boolean isWhitelist) {
        // Remove the conflicting key to ensure mutual exclusivity
        if (isWhitelist) {
            config.remove(keyRUserPropertyBlacklist);
            config.put(keyRUserPropertyWhitelist, filterList);
        } else {
            config.remove(keyRUserPropertyWhitelist);
            config.put(keyRUserPropertyBlacklist, filterList);
        }
        return this;
    }

    ServerConfigBuilder segmentationFilterList(Set<String> filterList, boolean isWhitelist) {
        // Remove the conflicting key to ensure mutual exclusivity
        if (isWhitelist) {
            config.remove(keyRSegmentationBlacklist);
            config.put(keyRSegmentationWhitelist, filterList);
        } else {
            config.remove(keyRSegmentationWhitelist);
            config.put(keyRSegmentationBlacklist, filterList);
        }
        return this;
    }

    ServerConfigBuilder eventSegmentationFilterMap(Map<String, Set<String>> filterMap, boolean isWhitelist) {
        // Remove the conflicting key to ensure mutual exclusivity
        if (isWhitelist) {
            config.remove(keyREventSegmentationBlacklist);
            config.put(keyREventSegmentationWhitelist, filterMap);
        } else {
            config.remove(keyREventSegmentationWhitelist);
            config.put(keyREventSegmentationBlacklist, filterMap);
        }
        return this;
    }

    ServerConfigBuilder journeyTriggerEvents(Set<String> journeyTriggerEvents) {
        config.put(keyRJourneyTriggerEvents, journeyTriggerEvents);
        return this;
    }

    ServerConfigBuilder journeyTriggerViews(Set<String> journeyTriggerViews) {
        config.put(keyRJourneyTriggerViews, journeyTriggerViews);
        return this;
    }

    /**
     * Sets any top level key of the response, a sibling of 'c' and not a member of it.
     * Use it for the keys this SDK does not support, for example the 'ct' connection test flag, to build a response
     * that the SDK has to tolerate.
     */
    ServerConfigBuilder topLevelKey(String key, Object value) {
        topLevelKeys.put(key, value);
        return this;
    }

    /**
     * Top level 'lg' directive that tells this device NOT to gather its SDK logs: {"e":false}
     */
    ServerConfigBuilder logGatheringOff() throws JSONException {
        return logGatheringDirective(false, null, null, null);
    }

    /**
     * Top level 'lg' directive that tells this device to gather its SDK logs, with every field filled in:
     * {"e":true,"i":gatherId,"l":levels,"b":batchSize}
     */
    ServerConfigBuilder logGatheringOn(String gatherId, String levels, int batchSize) throws JSONException {
        return logGatheringDirective(true, gatherId, levels, batchSize);
    }

    /**
     * Top level 'lg' directive assembled from raw values, so that the malformed shapes the server should never send
     * can be built too. Any value given as null is left out of the directive instead of being written as JSON null.
     */
    ServerConfigBuilder logGatheringDirective(Object enabled, Object gatherId, Object levels, Object batchSize) throws JSONException {
        JSONObject directive = new JSONObject();
        putIfNotNull(directive, keyLGEnabled, enabled);
        putIfNotNull(directive, keyLGId, gatherId);
        putIfNotNull(directive, keyLGLevels, levels);
        putIfNotNull(directive, keyLGBatchSize, batchSize);
        return topLevelKey(keyRLogGathering, directive);
    }

    /**
     * Builds a response that carries no 'lg' directive at all, which is a different case from one that carries a
     * directive saying no
     */
    ServerConfigBuilder withoutLogGathering() {
        topLevelKeys.remove(keyRLogGathering);
        return this;
    }

    private static void putIfNotNull(JSONObject target, String key, Object value) throws JSONException {
        if (value != null) {
            target.put(key, value);
        }
    }

    boolean refreshContentZone() {
        Object val = config.get(keyRRefreshContentZone);
        return val == null || (boolean) val;
    }

    boolean consentRequired() {
        Object val = config.get(keyRConsentRequired);
        return val != null && (boolean) val;
    }

    boolean networking() {
        Object val = config.get(keyRNetworking);
        return val == null || (boolean) val;
    }

    ServerConfigBuilder defaults() {
        // Feature flags
        tracking(true);
        networking(true);
        crashReporting(true);
        viewTracking(true);
        sessionTracking(true);
        customEventTracking(true);
        contentZone(false);
        locationTracking(true);
        refreshContentZone(true);

        // Intervals and sizes
        serverConfigUpdateInterval(4);
        requestQueueSize(1000);
        eventQueueSize(100);
        logging(false);
        sessionUpdateInterval(60);
        contentZoneInterval(30);
        consentRequired(false);
        dropOldRequestTime(0);

        // Set default limits
        keyLengthLimit(Countly.maxKeyLengthDefault);
        valueSizeLimit(Countly.maxValueSizeDefault);
        segmentationValuesLimit(Countly.maxSegmentationValuesDefault);
        breadcrumbLimit(Countly.maxBreadcrumbCountDefault);
        traceLengthLimit(Countly.maxStackTraceLineLengthDefault);
        traceLinesLimit(Countly.maxStackTraceLinesPerThreadDefault);
        userPropertyCacheLimit(100);

        eventFilterList(new HashSet<>(), false);
        userPropertyFilterList(new HashSet<>(), false);
        segmentationFilterList(new HashSet<>(), false);
        eventSegmentationFilterMap(new ConcurrentHashMap<>(), false);
        journeyTriggerEvents(new HashSet<>());
        journeyTriggerViews(new HashSet<>());

        return this;
    }

    /**
     * Adds the content triggers ("jt") next to 'c'
     *
     * @param contentTriggers the "jt" object, for example {"e": ["purchase"]}
     * @return the builder
     */
    ServerConfigBuilder contentTriggers(JSONObject contentTriggers) {
        topLevelKeys.put(ModuleConfiguration.keyRContentTriggers, contentTriggers);
        return this;
    }

    String build() throws JSONException {
        return buildJson().toString();
    }

    JSONObject buildJson() throws JSONException {
        JSONObject jsonObject = new JSONObject();
        jsonObject.put(keyRTimestamp, timestamp);
        jsonObject.put(keyRVersion, version);
        jsonObject.put(keyRConfig, new JSONObject(config));

        //everything that sits next to 'c' rather than inside it
        for (Map.Entry<String, Object> topLevelKey : topLevelKeys.entrySet()) {
            jsonObject.put(topLevelKey.getKey(), topLevelKey.getValue());
        }

        return jsonObject;
    }

    /**
     * Validates the configuration values against the provided Countly instance
     */
    void validateAgainst(Countly countly) {
        validateFeatureFlags(countly);
        validateIntervalsAndSizes(countly);
        validateLimits(countly);
        validateFilterSettings(countly);
    }

    private void validateFeatureFlags(Countly countly) {
        Assert.assertEquals(config.get(keyRTracking), countly.config_.configProvider.getTrackingEnabled());
        Assert.assertEquals(config.get(keyRNetworking), countly.config_.configProvider.getNetworkingEnabled());
        Assert.assertEquals(config.get(keyRCrashReporting), countly.config_.configProvider.getCrashReportingEnabled());
        Assert.assertEquals(config.get(keyRViewTracking), countly.config_.configProvider.getViewTrackingEnabled());
        Assert.assertEquals(config.get(keyRSessionTracking), countly.config_.configProvider.getSessionTrackingEnabled());
        Assert.assertEquals(config.get(keyRCustomEventTracking), countly.config_.configProvider.getCustomEventTrackingEnabled());
        Assert.assertEquals(config.get(keyREnterContentZone), countly.config_.configProvider.getContentZoneEnabled());
        Assert.assertEquals(config.get(keyRLocationTracking), countly.config_.configProvider.getLocationTrackingEnabled());
        Assert.assertEquals(config.get(keyRRefreshContentZone), countly.config_.configProvider.getRefreshContentZoneEnabled());
    }

    private void validateIntervalsAndSizes(Countly countly) {
        Assert.assertEquals(config.get(keyRServerConfigUpdateInterval), countly.moduleConfiguration.serverConfigUpdateInterval);
        // These are asserted on the instance's own resolved settings, not on the CountlyConfig: the SDK no
        // longer writes them back onto the config, so that a config shared by two instances can not carry one
        // instance's server-resolved settings into the other. This is also the stronger assertion - these are
        // the values the SDK actually acts on.
        Assert.assertEquals(config.get(keyRReqQueueSize), countly.moduleConfiguration.currentVMaxRequestQueueSize);
        Assert.assertEquals(config.get(keyREventQueueSize), countly.EVENT_QUEUE_SIZE_THRESHOLD);
        Assert.assertEquals(config.get(keyRLogging), countly.moduleConfiguration.currentVLoggingEnabled);

        try {
            Assert.assertEquals(config.get(keyRSessionUpdateInterval), countly.moduleConfiguration.currentVSessionUpdateTimerDelay);
        } catch (AssertionError _ignored) {
            // This is a workaround for the issue where sessionUpdateTimerDelay is null by default
            Assert.assertNull(countly.moduleConfiguration.currentVSessionUpdateTimerDelay);
        }

        Assert.assertEquals(config.get(keyRContentZoneInterval), countly.moduleConfiguration.currentVZoneTimerInterval);
        Assert.assertEquals(config.get(keyRConsentRequired), countly.moduleConfiguration.currentVRequiresConsent);
        Assert.assertEquals(config.get(keyRDropOldRequestTime), countly.moduleConfiguration.currentVDropAgeHours);
    }

    private void validateLimits(Countly countly) {
        Assert.assertEquals(config.get(keyRLimitKeyLength), countly.sdkInternalLimits_.maxKeyLength);
        Assert.assertEquals(config.get(keyRLimitValueSize), countly.sdkInternalLimits_.maxValueSize);
        Assert.assertEquals(config.get(keyRLimitSegValues), countly.sdkInternalLimits_.maxSegmentationValues);
        Assert.assertEquals(config.get(keyRLimitBreadcrumb), countly.sdkInternalLimits_.maxBreadcrumbCount);
        Assert.assertEquals(config.get(keyRLimitTraceLength), countly.sdkInternalLimits_.maxStackTraceLineLength);
        Assert.assertEquals(config.get(keyRLimitTraceLine), countly.sdkInternalLimits_.maxStackTraceLinesPerThread);
        Assert.assertEquals(config.get(keyRUserPropertyCacheLimit), countly.moduleConfiguration.getUserPropertyCacheLimit());
    }

    private void validateFilterSettings(Countly countly) {
        Set<String> eventFilterList = (Set<String>) config.get(keyREventBlacklist);
        if (eventFilterList == null) {
            eventFilterList = (Set<String>) config.get(keyREventWhitelist);
        }
        Assert.assertEquals(Objects.requireNonNull(eventFilterList).toString(), countly.moduleConfiguration.getEventFilterList().filterList.toString());

        Set<String> userPropertyFilterList = (Set<String>) config.get(keyRUserPropertyBlacklist);
        if (userPropertyFilterList == null) {
            userPropertyFilterList = (Set<String>) config.get(keyRUserPropertyWhitelist);
        }
        Assert.assertEquals(Objects.requireNonNull(userPropertyFilterList).toString(), countly.moduleConfiguration.getUserPropertyFilterList().filterList.toString());

        Set<String> segmentationFilterList = (Set<String>) config.get(keyRSegmentationBlacklist);
        if (segmentationFilterList == null) {
            segmentationFilterList = (Set<String>) config.get(keyRSegmentationWhitelist);
        }
        Assert.assertEquals(Objects.requireNonNull(segmentationFilterList).toString(), countly.moduleConfiguration.getSegmentationFilterList().filterList.toString());

        Map<String, Set<String>> eventSegmentationFilterMap = (Map<String, Set<String>>) config.get(keyREventSegmentationBlacklist);
        if (eventSegmentationFilterMap == null) {
            eventSegmentationFilterMap = (Map<String, Set<String>>) config.get(keyREventSegmentationWhitelist);
        }
        Assert.assertEquals(Objects.requireNonNull(eventSegmentationFilterMap).toString(), countly.moduleConfiguration.getEventSegmentationFilterList().filterList.toString());

        Set<String> journeyTriggerEvents = (Set<String>) config.get(keyRJourneyTriggerEvents);
        Assert.assertEquals(Objects.requireNonNull(journeyTriggerEvents).toString(), countly.moduleConfiguration.getJourneyTriggerEvents().toString());

        Set<String> journeyTriggerViews = (Set<String>) config.get(keyRJourneyTriggerViews);
        Assert.assertEquals(Objects.requireNonNull(journeyTriggerViews).toString(), countly.moduleConfiguration.getJourneyTriggerViews().toString());
    }
} 