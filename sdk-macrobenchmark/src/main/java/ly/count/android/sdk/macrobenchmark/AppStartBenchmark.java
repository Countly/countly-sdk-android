package ly.count.android.sdk.macrobenchmark;

import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.MemoryUsageMetric;
import androidx.benchmark.macro.StartupMode;
import androidx.benchmark.macro.StartupTimingMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * What the SDK costs an app at start: the benchmark host started cold, measuring the time to its first frame and its
 * memory once started. The instrumentation argument {@code target} picks the flavor: {@code withSdk} (the default) or
 * {@code withoutSdk}. CI runs the two interleaved, round after round, and reports the difference as the SDK's cost.
 */
@RunWith(AndroidJUnit4.class)
public class AppStartBenchmark {

    private static final String HOST = "ly.count.android.benchmarkhost";
    private static final int ITERATIONS = 5;

    @Rule
    public MacrobenchmarkRule benchmarkRule = new MacrobenchmarkRule();

    /**
     * Cold starts of the chosen host flavor, fully compiled ahead of time as an app store install is after a while.
     */
    @Test
    public void coldStart() {
        String target = InstrumentationRegistry.getArguments().getString("target", "withSdk");
        String packageName = "withoutSdk".equals(target) ? HOST + ".nosdk" : HOST;
        benchmarkRule.measureRepeated(packageName,
            Arrays.asList(new StartupTimingMetric(), new MemoryUsageMetric(MemoryUsageMetric.Mode.Last)),
            new CompilationMode.Full(),
            StartupMode.COLD,
            ITERATIONS,
            scope -> {
                scope.pressHome();
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            });
    }
}
