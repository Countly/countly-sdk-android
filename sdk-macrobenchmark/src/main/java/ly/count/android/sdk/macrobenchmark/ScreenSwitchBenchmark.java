package ly.count.android.sdk.macrobenchmark;

import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.FrameTimingMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Collections;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Whether the SDK costs frames while a user moves between screens: the host switches between its two screens while
 * the SDK, in the withSdk flavor, tracks each one as a view and keeps the session. Frame times are compared with the
 * host without the SDK.
 */
@RunWith(AndroidJUnit4.class)
public class ScreenSwitchBenchmark {

    private static final int ITERATIONS = 5;
    private static final int SWITCHES = 3;

    @Rule
    public MacrobenchmarkRule benchmarkRule = new MacrobenchmarkRule();

    /**
     * Three moves to the second screen and back per iteration, measuring the frame times of all of them.
     */
    @Test
    public void screenSwitch() {
        benchmarkRule.measureRepeated(HostApp.packageName(),
            Collections.singletonList(new FrameTimingMetric()),
            new CompilationMode.Full(),
            null,
            ITERATIONS,
            scope -> {
                scope.startActivityAndWait(HostApp.screen("MainActivity"));
                return Unit.INSTANCE;
            },
            scope -> {
                for (int i = 0; i < SWITCHES; i++) {
                    scope.startActivityAndWait(HostApp.screen("SecondActivity"));
                    scope.startActivityAndWait(HostApp.screen("MainActivity"));
                }
                return Unit.INSTANCE;
            });
    }
}
