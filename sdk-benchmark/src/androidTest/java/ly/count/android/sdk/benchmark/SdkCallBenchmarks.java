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
     * The config every benchmark starts from.
     *
     * @return config
     */
    private CountlyConfig config() {
        return BenchmarkConfig.of(application);
    }
}
