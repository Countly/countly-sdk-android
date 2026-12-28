package ly.count.android.sdk;

import android.app.Activity;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONException;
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
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults());
        String viewId = countly.views().startView("paused_by_server");
        Assert.assertEquals(1, viewEvents("paused_by_server").size());

        setViewTracking(false);
        countly.views().stopViewWithID(viewId);
        Assert.assertTrue(countly.moduleViews.viewDataMap.isEmpty());

        setViewTracking(true);
        countly.views().stopViewWithID(viewId);

        List<Event> events = viewEvents("paused_by_server");
        Assert.assertEquals(1, events.size());
        Assert.assertTrue(events.get(0).segmentation.containsKey("visit"));
    }

    /**
     * A view the background stopped while view tracking was off is not ended later with a duration that covers the
     * time view tracking was off and the app was in the background.
     */
    @Test
    public void viewTrackingOffInTheBackground_aLaterStopDoesNotCountTheGap() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(TestUtils.getContext()).enableManualSessionControl(), new ServerConfigBuilder().defaults());
        countly.onStart(mock(Activity.class));
        String viewId = countly.views().startView("gap_view");

        setViewTracking(false);
        countly.onStop();
        letTimePass(10);
        setViewTracking(true);
        countly.views().stopViewWithID(viewId);

        assertEndedAfter(0, "gap_view");
    }

    /**
     * A view left open while view tracking is turned off and on again counts the time before and after, not the time in
     * between, also when another setting changes while view tracking is off.
     */
    @Test
    public void viewTrackingOff_aViewLeftOpenCountsOnlyTheTimeItIsOn() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults());
        String viewId = countly.views().startView("left_open");
        letTimePass(4);

        setViewTracking(false);
        letTimePass(5);
        pushResponse(new ServerConfigBuilder().defaults().viewTracking(false).requestQueueSize(1500));
        letTimePass(5);
        setViewTracking(true);
        letTimePass(5);
        countly.views().stopViewWithID(viewId);

        assertEndedAfter(9, "left_open");
    }

    /** A view paused while view tracking is off stays paused once it is back on, so no time is counted for it. */
    @Test
    public void viewTrackingOff_aPausedViewStaysPaused() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults());
        String viewId = countly.views().startView("paused_while_off");

        setViewTracking(false);
        countly.views().pauseViewWithID(viewId);
        letTimePass(10);
        setViewTracking(true);
        letTimePass(5);
        countly.views().stopViewWithID(viewId);

        assertEndedAfter(0, "paused_while_off");
    }

    /** A paused view resumed while view tracking is off counts its time from the moment view tracking is back on. */
    @Test
    public void viewTrackingOff_aResumedViewRunsOnceItIsBackOn() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults());
        String viewId = countly.views().startView("resumed_while_off");
        countly.views().pauseViewWithID(viewId);
        assertEndedAfter(0, "resumed_while_off");

        setViewTracking(false);
        letTimePass(5);
        countly.views().resumeViewWithID(viewId);
        letTimePass(10);
        setViewTracking(true);
        letTimePass(5);
        countly.views().stopViewWithID(viewId);

        List<Event> events = viewEvents("resumed_while_off");
        Assert.assertEquals(3, events.size());
        Assert.assertEquals(5, events.get(2).dur, 2);
    }

    /**
     * The next screen ends the running auto-stopped view also while view tracking is off, without an event, so the time
     * on the screens after it is never counted for it. A start without a view name is no next screen.
     */
    @Test
    public void viewTrackingOff_theNextScreenEndsTheAutoStoppedView() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults());
        String firstId = countly.views().startAutoStoppedView("first_screen");

        setViewTracking(false);
        Assert.assertNull(countly.views().startAutoStoppedView(""));
        Assert.assertEquals(Collections.singleton(firstId), countly.moduleViews.viewDataMap.keySet());
        Assert.assertNull(countly.views().startAutoStoppedView("second_screen"));
        setViewTracking(true);
        letTimePass(5);
        String thirdId = countly.views().startAutoStoppedView("third_screen");

        Assert.assertEquals(1, viewEvents("first_screen").size());
        Assert.assertTrue(viewEvents("second_screen").isEmpty());
        Assert.assertEquals(Collections.singleton(thirdId), countly.moduleViews.viewDataMap.keySet());
    }

    /** With automatic view tracking, the view of a screen the user leaves while view tracking is off ends as well. */
    @Test
    public void viewTrackingOff_theNextActivityEndsTheAutomaticView() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig(TestUtils.getContext()).enableManualSessionControl().enableAutomaticViewTracking();
        countly = initWithResponse(config, new ServerConfigBuilder().defaults().automaticViewTracking(true));
        Activity first = mock(TestUtils.Activity2.class);
        countly.onStart(first);
        Assert.assertEquals(1, viewEvents(first.getClass().getName()).size());

        pushResponse(new ServerConfigBuilder().defaults().automaticViewTracking(true).viewTracking(false));
        countly.onStart(mock(TestUtils.Activity3.class));
        countly.onStop();
        Assert.assertTrue(countly.moduleViews.viewDataMap.isEmpty());
        countly.onStop();

        Assert.assertEquals(1, viewEvents(first.getClass().getName()).size());
        assertNoViewMisuseReported();
    }

    /**
     * While view tracking is off no automatic view is open that going to the background could stop. The app did nothing
     * wrong, so the health check reports no misuse of the view calls.
     */
    @Test
    public void viewTrackingOff_goingToTheBackgroundReportsNoMisuse() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig(TestUtils.getContext()).enableManualSessionControl().enableAutomaticViewTracking();
        countly = initWithResponse(config, new ServerConfigBuilder().defaults().automaticViewTracking(true).viewTracking(false));

        countly.onStart(mock(Activity.class));
        countly.onStop();

        assertNoViewMisuseReported();
    }

    /** An answer that arrives after "halt()" is ignored, so the settings "halt()" erased are not stored again. */
    @Test
    public void lateAnswer_isNotStoredAfterHalt() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> heldAnswers = new CopyOnWriteArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(heldAnswers);
        countly = new Countly().init(config);
        Assert.assertEquals(1, heldAnswers.size());

        countly.halt();
        heldAnswers.get(0).callback(new ServerConfigBuilder().defaults().buildJson());

        Assert.assertNull(TestUtils.getCountlyStore().getServerConfig());
    }

    /** A periodic update that waited for the app's "halt()" call to end requests nothing for the halted instance. */
    @Test
    public void periodicUpdate_requestsNothingAfterHalt() {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> heldAnswers = new CopyOnWriteArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(heldAnswers);
        countly = new Countly().init(config);
        Assert.assertEquals(1, heldAnswers.size());
        ModuleConfiguration haltedModule = countly.moduleConfiguration;

        countly.halt();
        haltedModule.fetchConfigFromServer(config);

        Assert.assertEquals(1, heldAnswers.size());
    }

    /** An answer for a run that was stopped changes neither the stored settings nor the limits of the next run. */
    @Test
    public void lateAnswer_ofAStoppedRunLeavesTheNextRunAlone() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> heldAnswers = new CopyOnWriteArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.immediateRequestGenerator = SdkLogGatheringTests.createHeldIRG(heldAnswers);
        countly = new Countly().init(config);
        Assert.assertEquals(1, heldAnswers.size());
        countly.stop();

        response[0] = new ServerConfigBuilder().defaults().keyLengthLimit(50).build();
        CountlyConfig nextConfig = TestUtils.createBaseConfig();
        nextConfig.immediateRequestGenerator = SdkLogGatheringTests.createMutableIRG(response);
        countly.init(nextConfig);
        String storedByTheNextRun = TestUtils.getCountlyStore().getServerConfig();
        heldAnswers.get(0).callback(new ServerConfigBuilder().defaults().keyLengthLimit(4).buildJson());

        Assert.assertEquals(storedByTheNextRun, TestUtils.getCountlyStore().getServerConfig());
        Assert.assertEquals(50, countly.sdkInternalLimits_.maxKeyLength.intValue());
    }

    /**
     * A listing filter the server changes is replaced whole: a thread that read the filter before the change keeps a
     * list and a type that belong together, and never the new list with the old type.
     */
    @Test
    public void filterChange_aFilterReadBeforeIsLeftAsItWas() throws JSONException {
        countly = initWithResponse(TestUtils.createBaseConfig(), new ServerConfigBuilder().defaults().eventFilterList(Collections.singleton("allowed_event"), true));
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
        config.immediateRequestGenerator = SdkLogGatheringTests.createPendingIRG();
        countly = new Countly().init(config);
        writeCachesOnWorkerThread();

        HealthTracker tracker = countly.config_.healthTracker;
        tracker.logFailedNetworkRequest(503, "unavailable");
        tracker.saveState();
        writeCachesOnWorkerThread();

        String stored = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class)).getHealthCheckCounterState();
        Assert.assertTrue("stored state: " + stored, stored.contains("503"));
    }

    /** Writes the explicit storage caches from a worker thread, as an app should, so the test thread does no disk I/O. */
    private void writeCachesOnWorkerThread() throws InterruptedException {
        Thread writer = new Thread(() -> countly.requestQueue().esWriteCachesToPersistence());
        writer.start();
        writer.join(5000);
        Assert.assertFalse("the cache write did not finish", writer.isAlive());
    }

    /** Initialises an instance whose behavior settings fetches are answered with the given response. */
    private Countly initWithResponse(@NonNull CountlyConfig config, @NonNull ServerConfigBuilder builder) throws JSONException {
        response[0] = builder.build();
        config.setTrackOrientationChanges(false);
        config.immediateRequestGenerator = SdkLogGatheringTests.createMutableIRG(response);
        return new Countly().init(config);
    }

    /** Answers the next behavior settings fetch with the given response, and fetches. */
    private void pushResponse(@NonNull ServerConfigBuilder builder) throws JSONException {
        response[0] = builder.build();
        countly.moduleConfiguration.fetchConfigFromServer(countly.config_);
    }

    /** Answers the next behavior settings fetch with view tracking turned on or off, and fetches. */
    private void setViewTracking(boolean enabled) throws JSONException {
        pushResponse(new ServerConfigBuilder().defaults().viewTracking(enabled));
    }

    /** Moves the start of the running views, and of the time view tracking is off, back as if the seconds had passed. */
    private void letTimePass(long seconds) {
        ModuleViews views = countly.moduleViews;
        for (ModuleViews.ViewData view : views.viewDataMap.values()) {
            if (view.viewStartTimeSeconds > 0) {
                view.viewStartTimeSeconds -= seconds;
            }
        }
        if (views.viewTrackingOffSinceSeconds > 0) {
            views.viewTrackingOffSinceSeconds -= seconds;
        }
    }

    /** Checks that the view with the given name has a start event and one end event, of about the given duration. */
    private static void assertEndedAfter(double seconds, @NonNull String viewName) {
        List<Event> startAndEnd = viewEvents(viewName);
        Assert.assertEquals(2, startAndEnd.size());
        Event end = startAndEnd.get(1);
        Assert.assertFalse(end.segmentation.containsKey("visit"));
        Assert.assertEquals(seconds, end.dur, 2);
    }

    /** Checks that the health check counted neither a missing view ID nor a view that does not exist. */
    private void assertNoViewMisuseReported() {
        Map<String, Integer> codes = ((HealthCheckCounter) countly.config_.healthTracker).logCodes;
        Assert.assertFalse("codes: " + codes, codes.containsKey("w700") || codes.containsKey("w730"));
    }

    /** The events of the view with the given name that the event queue holds, in the order recorded. */
    private static List<Event> viewEvents(@NonNull String viewName) {
        List<Event> events = new ArrayList<>();
        for (Event event : TestUtils.getCountlyStore().getEventList()) {
            if (ModuleViews.VIEW_EVENT_KEY.equals(event.key) && event.segmentation != null && viewName.equals(event.segmentation.get("name"))) {
                events.add(event);
            }
        }
        return events;
    }
}
