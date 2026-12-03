package ly.count.android.sdk;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The work each scenario costs the host app, counted exactly: the storage edits the SDK saves and their size, the requests
 * the calls add to its queue and their size, and the requests a server answers. Sizes count every run of digits as one
 * byte, so values that change from run to run keep the counts fixed. The five shared scenarios run offline, so the queue
 * keeps every request they add; queue_drain is the one scenario a server answers, and its queue is stored before the
 * counted calls. Each test writes its counts to work-[scenario].json in the additional test
 * output directory, in the result format every Countly SDK uses; CI runs these tests for the base and the head of a pull
 * request and fails on any count that grew.
 */
@RunWith(AndroidJUnit4.class)
public class scPF_WorkCountTests {

    private static final String TAG = "WorkCounts";
    private static final int DRAINED_REQUESTS = 100;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
        Countly.sharedInstance().halt();
    }

    @After
    public void tearDown() {
        TestUtils.getCountlyStore().clear();
        Countly.sharedInstance().halt();
    }

    @Test
    public void parity() throws Exception {
        countScenario(RequestScenarios.PARITY);
    }

    @Test
    public void views() throws Exception {
        countScenario(RequestScenarios.VIEWS);
    }

    @Test
    public void crash() throws Exception {
        countScenario(RequestScenarios.CRASH);
    }

    @Test
    public void consent() throws Exception {
        countScenario(RequestScenarios.CONSENT);
    }

    @Test
    public void deviceId() throws Exception {
        countScenario(RequestScenarios.DEVICE_ID);
    }

    /**
     * A request queue filled while offline and sent once a server answers: each request sent rewrites the stored queue.
     * Health checks and behavior setting updates are off, so only the queue talks to the server.
     *
     * @throws Exception when the server cannot start or the queue does not drain
     */
    @Test
    public void queueDrain() throws Exception {
        MockWebServer server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{\"result\":\"Success\"}");
            }
        });
        server.start();
        try {
            String[] queued = new String[DRAINED_REQUESTS];
            for (int i = 0; i < DRAINED_REQUESTS; i++) {
                queued[i] = "app_key=parity-app-key&device_id=parity-device-001&scenario=queue_drain&index=" + i;
            }
            TestUtils.getCountlyStore().replaceRequests(queued);
            String url = server.url("/").toString();
            CountlyConfig config = RequestScenarios.config()
                .setServerURL(url.substring(0, url.length() - 1))
                .disableHealthCheck()
                .disableSDKBehaviorSettingsUpdates();
            count("queue_drain", config, countly -> {
                countly.requestQueue().attemptToSendStoredRequests();
                waitUntilQueueEmpty();
            }, server);
        } finally {
            server.shutdown();
        }
    }

    /**
     * Counts one of the shared request scenarios.
     *
     * @param scenario the scenario
     * @throws Exception when the scenario is interrupted or the counts cannot be written
     */
    private void countScenario(RequestScenarios.Scenario scenario) throws Exception {
        count(scenario.name, scenario.config(), scenario.calls, null);
    }

    /**
     * Runs calls on a new SDK instance whose storage and immediate requests are counted, then writes the counts.
     *
     * @param scenario scenario name, the first part of each metric name
     * @param config the init config, which gets the counting context and fixed ID generators
     * @param calls the calls to count
     * @param server the server the queue is sent to, which answers every request, or null when the scenario is offline
     * @throws Exception when the calls are interrupted or the counts cannot be written
     */
    private void count(String scenario, CountlyConfig config, RequestScenarios.Calls calls, @Nullable MockWebServer server) throws Exception {
        WorkCounter counter = new WorkCounter();
        config.setContext(counter.wrap(TestUtils.getApplication()));
        config.immediateRequestGenerator = counter.immediateRequestGenerator();
        // the default IDs are random base64, whose length after JSON escaping changes from run to run
        AtomicInteger ids = new AtomicInteger();
        config.safeEventIDGenerator = () -> "work-event-" + ids.incrementAndGet();
        config.safeViewIDGenerator = () -> "work-view-" + ids.incrementAndGet();
        Countly countly = new Countly().init(config);
        calls.run(countly);
        RequestScenarios.settle(countly);

        String[] requests = TestUtils.getCountlyStore().getRequests();
        long requestBytes = 0;
        for (String request : requests) {
            requestBytes += WorkCounter.normalizedBytes(request);
        }
        int sent = counter.answeredImmediateRequests.get() + (server == null ? 0 : server.getRequestCount());
        countly.halt();

        write(scenario, "[\n"
            + metric(scenario + ".storage_writes", "", counter.writes.get()) + ",\n"
            + metric(scenario + ".storage_bytes", "bytes", counter.bytesWritten.get()) + ",\n"
            + metric(scenario + ".requests_queued", "", requests.length) + ",\n"
            + metric(scenario + ".request_bytes", "bytes", requestBytes) + ",\n"
            + metric(scenario + ".requests_sent", "", sent) + "\n"
            + "]\n");
    }

    /**
     * Waits until the stored request queue is empty.
     *
     * @throws InterruptedException when waiting is interrupted
     */
    private static void waitUntilQueueEmpty() throws InterruptedException {
        long started = System.currentTimeMillis();
        while (TestUtils.getCountlyStore().getRequests().length > 0) {
            if (System.currentTimeMillis() - started > 30_000) {
                Assert.fail("the request queue did not drain in 30 seconds");
            }
            Thread.sleep(50);
        }
    }

    /**
     * Logs the counts and writes them to work-[scenario].json in the additional test output directory, when the runner
     * was given one.
     *
     * @param scenario scenario name
     * @param counts the counts as a JSON array
     * @throws IOException when the file cannot be written
     */
    private static void write(String scenario, String counts) throws IOException {
        Log.i(TAG, scenario + " " + counts);
        String directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir");
        if (directory == null) {
            return;
        }
        File folder = new File(directory);
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("could not create " + folder);
        }
        try (Writer out = new OutputStreamWriter(new FileOutputStream(new File(folder, "work-" + scenario + ".json")), StandardCharsets.UTF_8)) {
            out.write(counts);
        }
    }

    /**
     * One entry in the result format every SDK uses: metric, unit, which direction is better, value.
     *
     * @param name metric name
     * @param unit unit of the value, empty for a count
     * @param value measured value
     * @return the entry as indented JSON
     */
    private static String metric(String name, String unit, long value) {
        return "  {\"metric\": \"" + name + "\", \"unit\": \"" + unit + "\", \"better\": \"lower\", \"value\": " + value + "}";
    }
}
