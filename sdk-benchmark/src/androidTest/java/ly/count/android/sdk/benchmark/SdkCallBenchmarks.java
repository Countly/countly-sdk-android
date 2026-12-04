package ly.count.android.sdk.benchmark;

import android.app.Application;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import ly.count.android.sdk.CountlyStore;
import ly.count.android.sdk.ModuleLog;
import ly.count.android.sdk.messaging.CountlyPush;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * How long the SDK's public calls block the thread that makes them, through the API integrators use. Networking is
 * switched off by behavior settings and nothing else talks to a server, so only the SDK's own work is timed. With
 * nothing sent, the queues would grow while a benchmark runs and each call would cost more than the one before it, so
 * the benchmarks that record events clear the queues every {@value #CYCLE} calls, untimed, and every benchmark measures
 * the same repeating pattern however many calls it makes. CI runs these on the base and the head of a pull request,
 * interleaved on one emulator, and compares the two.
 */
@RunWith(AndroidJUnit4.class)
public class SdkCallBenchmarks {

    private static final int FULL_QUEUE = 1000;
    private static final int CYCLE = 100;

    @Rule
    public BenchmarkRule benchmarkRule = new BenchmarkRule();

    private final Application application = (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    private final Map<String, Object> segmentation = new HashMap<>();
    private final Map<String, String> request = new HashMap<>();

    /**
     * Fills the shared inputs and starts the SDK from empty storage.
     */
    @Before
    public void setUp() {
        segmentation.put("plan", "gold");
        segmentation.put("source", "benchmark");
        segmentation.put("count", 3);
        segmentation.put("price", 9.99);
        segmentation.put("trial", false);
        segmentation.put("screen", "checkout");
        request.put("benchmark", "request");
        start();
    }

    /**
     * Clears what the benchmark queued and stops the SDK.
     */
    @After
    public void tearDown() {
        Countly.sharedInstance().requestQueue().flushQueues();
        Countly.sharedInstance().halt();
    }

    /**
     * A first init with stored data cleared: what an app pays on every cold start.
     */
    @Test
    public void init() {
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            state.pauseTiming();
            tearDown();
            state.resumeTiming();
            Countly.sharedInstance().init(config());
        }
    }

    /**
     * A first init while storage already holds a full request queue, as after a long time offline. The stored queue is
     * cached in memory by then, so this is the SDK's own work on a full queue during init; reading it from disk on a
     * cold start is in the macro benchmarks.
     */
    @Test
    public void initWithFullQueue() {
        String[] full = new String[FULL_QUEUE];
        Arrays.fill(full, "benchmark=request");
        CountlyStore store = new CountlyStore(application, new ModuleLog());
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            state.pauseTiming();
            Countly.sharedInstance().halt();
            store.replaceRequests(full);
            state.resumeTiming();
            Countly.sharedInstance().init(config());
        }
    }

    /**
     * One event with six segmentation values; every hundredth call also moves the event queue into the request queue.
     */
    @Test
    public void recordEvent() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().events().recordEvent("purchase", segmentation, 1, 9.99, 0);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * One request added to a request queue that is already full, so each add also drops the oldest request and the
     * whole queue is written back to storage.
     */
    @Test
    public void addRequestToFullQueue() {
        for (int i = 0; i < FULL_QUEUE; i++) {
            Countly.sharedInstance().requestQueue().addDirectRequest(request);
        }
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            Countly.sharedInstance().requestQueue().addDirectRequest(request);
        }
    }

    /**
     * Two user properties set and saved, which queues a user details request.
     */
    @Test
    public void userProfileSave() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("tier", "gold");
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            properties.put("visits", calls);
            Countly.sharedInstance().userProfile().setProperties(properties);
            Countly.sharedInstance().userProfile().save();
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * Starting a view and stopping it again.
     */
    @Test
    public void startAndStopView() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().views().startView("Home");
            Countly.sharedInstance().views().stopViewWithName("Home");
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A manual session begun, updated and ended.
     */
    @Test
    public void sessionBeginUpdateEnd() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().sessions().beginSession();
            Countly.sharedInstance().sessions().updateSession();
            Countly.sharedInstance().sessions().endSession();
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * The device ID changed and merged into the new one, alternating between two IDs.
     */
    @Test
    public void deviceIdChangeWithMerge() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().deviceId().changeWithMerge(calls % 2 == 0 ? "benchmark-device-a" : "benchmark-device-b");
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * The device ID changed without a merge, which ends the session for the old ID, alternating between two IDs.
     */
    @Test
    public void deviceIdChangeWithoutMerge() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().deviceId().changeWithoutMerge(calls % 2 == 0 ? "benchmark-device-a" : "benchmark-device-b");
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * Every consent given at once, in an SDK that requires consent; the consents are removed again untimed.
     */
    @Test
    public void consentGiveAll() {
        startRequiringConsent();
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().consent().giveConsentAll();
            state.pauseTiming();
            Countly.sharedInstance().consent().removeConsentAll();
            state.resumeTiming();
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * Every consent removed at once, in an SDK that requires consent; the consents are given again untimed.
     */
    @Test
    public void consentRemoveAll() {
        startRequiringConsent();
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            state.pauseTiming();
            Countly.sharedInstance().consent().giveConsentAll();
            state.resumeTiming();
            Countly.sharedInstance().consent().removeConsentAll();
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A timed event started and ended with six segmentation values.
     */
    @Test
    public void recordEventTimed() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().events().startEvent("checkout");
            Countly.sharedInstance().events().endEvent("checkout", segmentation, 1, 9.99);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A handled exception recorded, the same exception every call so its stack trace is the same size.
     */
    @Test
    public void crashRecordHandled() {
        Exception exception = new IllegalStateException("benchmark exception");
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().crashes().recordHandledException(exception);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * One crash breadcrumb added; the SDK keeps a bounded number of them.
     */
    @Test
    public void crashAddBreadcrumb() {
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            Countly.sharedInstance().crashes().addCrashBreadcrumb("tapped checkout");
        }
    }

    /**
     * The location set with a country, a city and coordinates, which queues a location request.
     */
    @Test
    public void locationSet() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().location().setLocation("TR", "Istanbul", "41.0082,28.9784", null);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A rating widget's result recorded by its ID, without showing the widget.
     */
    @Test
    public void ratingRecord() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().ratings().recordRatingWidgetWithID("benchmark-rating", 4, "user@example.com", "benchmark comment", true);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A custom trace started and ended with one custom metric.
     */
    @Test
    public void apmCustomTrace() {
        Map<String, Integer> metrics = new HashMap<>();
        metrics.put("items", 3);
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().apm().startTrace("checkout");
            Countly.sharedInstance().apm().endTrace("checkout", metrics);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A network trace recorded after the request it describes finished.
     */
    @Test
    public void apmNetworkTrace() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().apm().recordNetworkTrace("/api/checkout", 200, 120, 340, 1_700_000_000_000L, 1_700_000_000_250L);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A direct attribution recorded for a campaign.
     */
    @Test
    public void attributionDirect() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().attribution().recordDirectAttribution("countly", "{\"cid\":\"benchmark-campaign\",\"cuid\":\"benchmark-user\"}");
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * An indirect attribution recorded with an advertising ID.
     */
    @Test
    public void attributionIndirect() {
        Map<String, String> attribution = new HashMap<>();
        attribution.put("adid", "benchmark-advertising-id");
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().attribution().recordIndirectAttribution(attribution);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * A push token handed to the SDK, as CountlyPush does when Firebase gives it one, alternating between two tokens so
     * each call is a new registration. CountlyPush itself needs Firebase, which this test app does not have. Each
     * registration schedules the token request for 10 seconds later, so the SDK is restarted every {@value #CYCLE}
     * calls, untimed, which drops the scheduled requests before they pile up.
     */
    @Test
    public void pushToken() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().onRegistrationId(calls % 2 == 0 ? "benchmark-token-a" : "benchmark-token-b", Countly.CountlyMessagingProvider.FCM);
            calls++;
            if (calls % CYCLE == 0) {
                state.pauseTiming();
                start();
                state.resumeTiming();
            }
        }
    }

    /**
     * The action on a push message recorded, as when the user taps its first button.
     */
    @Test
    public void pushAction() {
        Map<String, String> data = new HashMap<>();
        data.put("c.i", "benchmark-message");
        data.put("message", "Benchmark message");
        CountlyPush.Message message = CountlyPush.decodeMessage(data);
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            message.recordAction(application, 1);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * One request added to the request queue directly.
     */
    @Test
    public void directRequest() {
        BenchmarkState state = benchmarkRule.getState();
        int calls = 0;
        while (state.keepRunning()) {
            Countly.sharedInstance().requestQueue().addDirectRequest(request);
            calls = clearEveryCycle(state, calls);
        }
    }

    /**
     * Counts one call and, every {@value #CYCLE} calls, empties the event and request queues with timing paused.
     *
     * @param state the running benchmark
     * @param calls calls made so far
     * @return calls made, this one included
     */
    private int clearEveryCycle(BenchmarkState state, int calls) {
        int made = calls + 1;
        if (made % CYCLE == 0) {
            state.pauseTiming();
            Countly.sharedInstance().requestQueue().flushQueues();
            state.resumeTiming();
        }
        return made;
    }

    /**
     * Starts the SDK from empty storage.
     */
    private void start() {
        Countly.sharedInstance().halt();
        Countly.sharedInstance().init(config());
        Countly.sharedInstance().requestQueue().flushQueues();
    }

    /**
     * Starts the SDK again from empty storage, requiring consent and with none given.
     */
    private void startRequiringConsent() {
        Countly.sharedInstance().halt();
        Countly.sharedInstance().init(config().setRequiresConsent(true));
        Countly.sharedInstance().requestQueue().flushQueues();
    }

    /**
     * The config every benchmark starts from.
     *
     * @return config
     */
    private CountlyConfig config() {
        return BenchmarkConfig.of(application);
    }
}
