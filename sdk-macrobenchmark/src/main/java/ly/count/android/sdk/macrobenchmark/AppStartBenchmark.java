package ly.count.android.sdk.macrobenchmark;

import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.MemoryUsageMetric;
import androidx.benchmark.macro.StartupMode;
import androidx.benchmark.macro.StartupTimingMetric;
import androidx.benchmark.macro.TraceSectionMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Arrays;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * What the SDK costs an app at start: the benchmark host started cold, measuring the time to its first frame, the time
 * the SDK's init holds the main thread (the host traces it), and the memory once started. CI runs each flavor of the
 * host, interleaved round after round, and reports the difference as the SDK's cost.
 */
@RunWith(AndroidJUnit4.class)
public class AppStartBenchmark {

    private static final int ITERATIONS = 5;
    private static final int FULL_QUEUE = 1000;
    /** The host's trace section around Countly.init, reported as sdkInit. */
    private static final TraceSectionMetric INIT_ON_MAIN_THREAD = new TraceSectionMetric("Countly.init", TraceSectionMetric.Mode.First.INSTANCE, "sdkInit");

    @Rule
    public MacrobenchmarkRule benchmarkRule = new MacrobenchmarkRule();

    /**
     * Cold starts from empty app data, as the first start after an install, fully compiled ahead of time as an app store
     * install is after a while. Clearing the data keeps what other benchmarks stored out of these starts.
     */
    @Test
    public void coldStart() {
        benchmarkRule.measureRepeated(HostApp.packageName(),
            Arrays.asList(new StartupTimingMetric(), INIT_ON_MAIN_THREAD, new MemoryUsageMetric(MemoryUsageMetric.Mode.Last)),
            new CompilationMode.Full(),
            StartupMode.COLD,
            ITERATIONS,
            scope -> {
                HostApp.clearData();
                return Unit.INSTANCE;
            },
            scope -> {
                scope.pressHome();
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            });
    }

    /**
     * Cold starts while the SDK's stored request queue is full, as after a long time offline: before each start the
     * host fills the queue, then the process is killed and the page cache dropped, so init reads it back from disk.
     */
    @Test
    public void coldStartWithFullQueue() {
        benchmarkRule.measureRepeated(HostApp.packageName(),
            Arrays.asList(new StartupTimingMetric(), INIT_ON_MAIN_THREAD, new MemoryUsageMetric(MemoryUsageMetric.Mode.Last)),
            new CompilationMode.Full(),
            StartupMode.COLD,
            ITERATIONS,
            scope -> {
                scope.startActivityAndWait(HostApp.screen("MainActivity").putExtra("prefill", FULL_QUEUE));
                return Unit.INSTANCE;
            },
            scope -> {
                scope.pressHome();
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            });
    }
}
