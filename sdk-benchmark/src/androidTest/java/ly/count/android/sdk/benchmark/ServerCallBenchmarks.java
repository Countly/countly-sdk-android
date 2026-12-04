package ly.count.android.sdk.benchmark;

import android.app.Application;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyStore;
import ly.count.android.sdk.ModuleLog;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The SDK calls that ask the server for something: remote config, the feedback widget list and content. A local server in
 * the test process answers at once (BenchmarkServer), so the time is the SDK's work plus a loopback round trip. The calls
 * that take a callback are timed until the callback runs.
 */
@RunWith(AndroidJUnit4.class)
public class ServerCallBenchmarks {

    private static final long ANSWER_LIMIT_SECONDS = 30;
    // the SDK holds the first content fetch until this long after it started
    private static final long CONTENT_START_DELAY_MS = 4500;

    @Rule
    public BenchmarkRule benchmarkRule = new BenchmarkRule();

    private final Application application = (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    private final BenchmarkServer server = new BenchmarkServer();

    /**
     * Starts the local server and the SDK, sending to it, from empty storage.
     *
     * @throws IOException when the server cannot start
     */
    @Before
    public void setUp() throws IOException {
        server.start();
        Countly.sharedInstance().halt();
        new CountlyStore(application, new ModuleLog()).clear();
        Countly.sharedInstance().init(BenchmarkConfig.sendingTo(application, server.url()));
    }

    /**
     * Stops the SDK and the server.
     *
     * @throws IOException when the server does not stop
     */
    @After
    public void tearDown() throws IOException {
        Countly.sharedInstance().halt();
        server.shutdown();
    }

    /**
     * Every remote config value downloaded, until the download callback runs.
     *
     * @throws InterruptedException when interrupted while waiting
     */
    @Test
    public void remoteConfigDownload() throws InterruptedException {
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            CountDownLatch answered = new CountDownLatch(1);
            Countly.sharedInstance().remoteConfig().downloadAllKeys((result, error, fullValueUpdate, values) -> answered.countDown());
            await(answered, "the remote config download");
        }
    }

    /**
     * The downloaded remote config values read back.
     *
     * @throws InterruptedException when interrupted while waiting
     */
    @Test
    public void remoteConfigGetValues() throws InterruptedException {
        CountDownLatch answered = new CountDownLatch(1);
        Countly.sharedInstance().remoteConfig().downloadAllKeys((result, error, fullValueUpdate, values) -> answered.countDown());
        await(answered, "the remote config download");
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            Countly.sharedInstance().remoteConfig().getValues();
        }
    }

    /**
     * The feedback widget list fetched, until its callback runs.
     *
     * @throws InterruptedException when interrupted while waiting
     */
    @Test
    public void feedbackGetWidgets() throws InterruptedException {
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            CountDownLatch answered = new CountDownLatch(1);
            Countly.sharedInstance().feedback().getAvailableFeedbackWidgets((widgets, error) -> answered.countDown());
            await(answered, "the feedback widget list");
        }
    }

    /**
     * The content zone entered and left again. The content it fetches has nothing to show.
     *
     * @throws InterruptedException when interrupted while settling
     */
    @Test
    public void contentEnterZone() throws InterruptedException {
        Thread.sleep(CONTENT_START_DELAY_MS);
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            Countly.sharedInstance().contents().enterContentZone();
            Countly.sharedInstance().contents().exitContentZone();
        }
    }

    /**
     * Waits for a callback, failing the benchmark when the server's answer never reaches it.
     *
     * @param answered counted down by the callback
     * @param what what is waited for, for the failure message
     * @throws InterruptedException when interrupted while waiting
     */
    private static void await(CountDownLatch answered, String what) throws InterruptedException {
        if (!answered.await(ANSWER_LIMIT_SECONDS, TimeUnit.SECONDS)) {
            throw new AssertionError(what + " got no answer in " + ANSWER_LIMIT_SECONDS + " seconds");
        }
    }
}
