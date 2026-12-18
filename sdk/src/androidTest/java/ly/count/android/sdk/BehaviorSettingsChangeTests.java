package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

/**
 * SDK behavior settings that change while the SDK runs, checked on what the SDK records and keeps afterwards.
 */
@RunWith(AndroidJUnit4.class)
public class BehaviorSettingsChangeTests {
    private Countly countly;
    private final String[] response = { null };

    /** Starts each test with no stored data. */
    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
    }

    /** Stops the instance of the test and clears the stored data. */
    @After
    public void tearDown() {
        if (countly != null) {
            countly.halt();
            countly = null;
        }
        TestUtils.getCountlyStore().clear();
    }

    /**
     * A view stopped while view tracking is turned off ends without an event, so it is not left open to be stopped
     * again once view tracking is back on with the time in between counted.
     */
    @Test
    public void viewTrackingOff_aStoppedViewEndsWithoutAnEvent() throws JSONException {
        countly = initWithResponse(new ServerConfigBuilder().defaults());
        String viewId = countly.views().startView("paused_by_server");
        Assert.assertEquals(1, viewEvents("paused_by_server").size());

        pushResponse(new ServerConfigBuilder().defaults().viewTracking(false));
        countly.views().stopViewWithID(viewId);
        Assert.assertTrue(countly.moduleViews.viewDataMap.isEmpty());

        pushResponse(new ServerConfigBuilder().defaults().viewTracking(true));
        countly.views().stopViewWithID(viewId);

        List<Map<String, Object>> events = viewEvents("paused_by_server");
        Assert.assertEquals(1, events.size());
        Assert.assertTrue(events.get(0).containsKey("visit"));
    }

    /**
     * A view the background stopped while view tracking was off is not ended later with a duration that covers the
     * time view tracking was off and the app was in the background.
     */
    @Test
    public void viewTrackingOffInTheBackground_aLaterStopDoesNotCountTheGap() throws Exception {
        response[0] = new ServerConfigBuilder().defaults().build();
        CountlyConfig config = TestUtils.createBaseConfig(TestUtils.getContext()).setTrackOrientationChanges(false).enableManualSessionControl();
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    try {
                        callback.callback("/o/sdk".equals(customEndpoint) && requestData.contains("method=sc") ? new JSONObject(response[0]) : null);
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        countly = new Countly().init(config);
        android.app.Activity activity = mock(android.app.Activity.class);
        countly.onStart(activity);
        String viewId = countly.views().startView("gap_view");

        pushResponse(new ServerConfigBuilder().defaults().viewTracking(false));
        countly.onStop();
        Thread.sleep(2500);
        pushResponse(new ServerConfigBuilder().defaults().viewTracking(true));
        countly.views().stopViewWithID(viewId);

        for (Event event : TestUtils.getCountlyStore().getEventList()) {
            if (ModuleViews.VIEW_EVENT_KEY.equals(event.key) && event.segmentation != null && "gap_view".equals(event.segmentation.get("name"))) {
                Assert.assertTrue("an end counted the gap: dur=" + event.dur, event.dur < 2);
            }
        }
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request != null && request.containsKey("events")) {
                org.json.JSONArray events = new org.json.JSONArray(request.get("events"));
                for (int a = 0; a < events.length(); a++) {
                    JSONObject event = events.getJSONObject(a);
                    if ("gap_view".equals(event.optJSONObject("segmentation") == null ? null : event.getJSONObject("segmentation").optString("name"))) {
                        Assert.assertTrue("an end counted the gap: " + event, event.optDouble("dur", 0) < 2);
                    }
                }
            }
        }
    }

    /**
     * A listing filter the server changes is replaced whole: a thread that read the filter before the change keeps a
     * list and a type that belong together, and never the new list with the old type.
     */
    @Test
    public void filterChange_aFilterReadBeforeIsLeftAsItWas() throws JSONException {
        countly = initWithResponse(new ServerConfigBuilder().defaults().eventFilterList(Collections.singleton("allowed_event"), true));
        ConfigurationProvider.FilterList<Set<String>> readBefore = countly.moduleConfiguration.getEventFilterList();
        Assert.assertTrue(readBefore.isWhitelist);

        pushResponse(new ServerConfigBuilder().defaults().eventFilterList(Collections.singleton("blocked_event"), false));

        Assert.assertTrue(readBefore.isWhitelist);
        Assert.assertEquals(Collections.singleton("allowed_event"), readBefore.filterList);
        ConfigurationProvider.FilterList<Set<String>> readAfter = countly.moduleConfiguration.getEventFilterList();
        Assert.assertFalse(readAfter.isWhitelist);
        Assert.assertEquals(Collections.singleton("blocked_event"), readAfter.filterList);
        Assert.assertTrue(UtilsListingFilters.applyEventFilter("allowed_event", countly.moduleConfiguration));
        Assert.assertFalse(UtilsListingFilters.applyEventFilter("blocked_event", countly.moduleConfiguration));
    }

    /**
     * In explicit storage mode a change of the health check counters is written by the next cache write, also when
     * nothing else changed, so a failed request is still reported after the process ends.
     */
    @Test
    public void explicitStorage_healthCheckCountersAreWrittenByTheNextCacheWrite() throws InterruptedException {
        CountlyConfig config = TestUtils.createBaseConfig().enableExplicitStorageMode();
        //no answer ever comes, so a health check answer can not change the counters between the two writes
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        countly = new Countly().init(config);
        writeCachesOnWorkerThread(countly);

        HealthTracker tracker = countly.config_.healthTracker;
        tracker.logFailedNetworkRequest(503, "unavailable");
        tracker.saveState();
        writeCachesOnWorkerThread(countly);

        String stored = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class)).getHealthCheckCounterState();
        Assert.assertTrue("stored state: " + stored, stored.contains("503"));
    }

    /**
     * Writes the explicit storage caches from a worker thread, as an app should, so the test thread does no disk I/O.
     *
     * @param countly the instance whose caches are written
     */
    private static void writeCachesOnWorkerThread(@NonNull Countly countly) throws InterruptedException {
        Thread writer = new Thread(() -> countly.requestQueue().esWriteCachesToPersistence());
        writer.start();
        writer.join(5000);
        Assert.assertFalse("the cache write did not finish", writer.isAlive());
    }

    /** Initialises an instance whose behavior settings fetches are answered with the given response. */
    private Countly initWithResponse(@NonNull ServerConfigBuilder builder) throws JSONException {
        response[0] = builder.build();
        CountlyConfig config = TestUtils.createBaseConfig().setTrackOrientationChanges(false);
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    try {
                        callback.callback("/o/sdk".equals(customEndpoint) && requestData.contains("method=sc") ? new JSONObject(response[0]) : null);
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        return new Countly().init(config);
    }

    /** Answers the next behavior settings fetch with the given response, and fetches. */
    private void pushResponse(@NonNull ServerConfigBuilder builder) throws JSONException {
        response[0] = builder.build();
        countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
    }

    /** The segmentation of every recorded event of the view with the given name, in the order recorded. */
    private static List<Map<String, Object>> viewEvents(@NonNull String viewName) {
        List<Map<String, Object>> events = new ArrayList<>();
        for (Event event : TestUtils.getCountlyStore().getEventList()) {
            if (ModuleViews.VIEW_EVENT_KEY.equals(event.key) && event.segmentation != null && viewName.equals(event.segmentation.get("name"))) {
                events.add(event.segmentation);
            }
        }
        return events;
    }
}
