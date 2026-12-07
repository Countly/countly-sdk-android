package ly.count.android.sdk;

import android.app.Application;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import ly.count.android.sdk.benchmark.BenchmarkConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The work the SDK does on its own while an app runs: one tick of its timer, which wakes once a minute by default
 * (sixty times an hour) to move recorded events into the request queue and keep the session up to date. The tick
 * itself is package private, which is why this benchmark sits in the SDK's package.
 */
@RunWith(AndroidJUnit4.class)
public class SdkTimerBenchmark {

    private static final int CYCLE = 100;

    @Rule
    public BenchmarkRule benchmarkRule = new BenchmarkRule();

    private final Application application = (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();

    /**
     * Starts the SDK from empty storage with a session running, as in an app in use.
     */
    @Before
    public void setUp() {
        Countly.sharedInstance().halt();
        Countly.sharedInstance().init(BenchmarkConfig.of(application));
        Countly.sharedInstance().sessions().beginSession();
    }

    /**
     * Stops the SDK, which clears what the benchmark queued.
     */
    @After
    public void tearDown() {
        Countly.sharedInstance().halt();
    }

    /**
     * One timer tick with an event waiting in the event queue; the queues are cleared every {@value #CYCLE} ticks,
     * untimed, so the request queue does not grow while the benchmark runs.
     */
    @Test
    public void timerTick() {
        BenchmarkState state = benchmarkRule.getState();
        int ticks = 0;
        while (state.keepRunning()) {
            state.pauseTiming();
            Countly.sharedInstance().events().recordEvent("waiting");
            ticks++;
            if (ticks % CYCLE == 0) {
                Countly.sharedInstance().requestQueue().flushQueues();
            }
            state.resumeTiming();
            Countly.sharedInstance().onTimer();
        }
    }
}
