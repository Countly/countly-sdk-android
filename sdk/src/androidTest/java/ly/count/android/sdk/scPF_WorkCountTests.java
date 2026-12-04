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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
 * byte, so values that change from run to run keep the counts fixed. Most scenarios run offline, so the queue keeps every
 * request they add. remote-config, feedback, content and queue_drain need a server: a local one answers them as every
 * SDK's benchmarks do, and queue_drain's queue is stored before the counted calls. Each test writes its counts to
 * work-[scenario].json in the additional test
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

    @Test
    public void events() throws Exception {
        countScenario(RequestScenarios.EVENTS);
    }

    @Test
    public void userProfile() throws Exception {
        countScenario(RequestScenarios.USER_PROFILE);
    }

    @Test
    public void location() throws Exception {
        countScenario(RequestScenarios.LOCATION);
    }

    @Test
    public void apm() throws Exception {
        countScenario(RequestScenarios.APM);
    }

    @Test
    public void attribution() throws Exception {
        countScenario(RequestScenarios.ATTRIBUTION);
    }

    @Test
    public void push() throws Exception {
        countScenario(RequestScenarios.PUSH);
    }

    @Test
    public void directRequest() throws Exception {
        countScenario(RequestScenarios.DIRECT_REQUEST);
    }

    /**
     * Every remote config value downloaded, then read back.
     *
     * @throws Exception when the server cannot start or does not answer
     */
    @Test
    public void remoteConfig() throws Exception {
        countOnline("remote-config", (countly, server) -> {
            CountDownLatch answered = new CountDownLatch(1);
            countly.remoteConfig().downloadAllKeys((result, error, fullValueUpdate, values) -> answered.countDown());
            Assert.assertTrue("the remote config download got no answer", answered.await(30, TimeUnit.SECONDS));
            countly.remoteConfig().getValues();
        });
    }

    /**
     * The feedback widget list fetched.
     *
     * @throws Exception when the server cannot start or does not answer
     */
    @Test
    public void feedback() throws Exception {
        countOnline("feedback", (countly, server) -> {
            CountDownLatch answered = new CountDownLatch(1);
            countly.feedback().getAvailableFeedbackWidgets((widgets, error) -> answered.countDown());
            Assert.assertTrue("the feedback widget list got no answer", answered.await(30, TimeUnit.SECONDS));
        });
    }

    /**
     * The content zone entered until its first fetch is answered, then left. The content has nothing to show.
     *
     * @throws Exception when the server cannot start or no content is fetched
     */
    @Test
    public void content() throws Exception {
        countOnline("content", (countly, server) -> {
            countly.contents().enterContentZone();
            long started = System.currentTimeMillis();
            while (!server.answeredContent) {
                Assert.assertTrue("the content zone fetched nothing in 15 seconds", System.currentTimeMillis() - started < 15_000);
                Thread.sleep(50);
            }
            countly.contents().exitContentZone();
        });
    }

    /**
     * A request queue filled while offline and sent once a server answers: each request sent rewrites the stored queue.
     * Health checks and behavior setting updates are off, so only the queue talks to the server.
     *
     * @throws Exception when the server cannot start or the queue does not drain
     */
    @Test
    public void queueDrain() throws Exception {
        String[] queued = new String[DRAINED_REQUESTS];
        for (int i = 0; i < DRAINED_REQUESTS; i++) {
            queued[i] = "app_key=parity-app-key&device_id=parity-device-001&scenario=queue_drain&index=" + i;
        }
        TestUtils.getCountlyStore().replaceRequests(queued);
        countOnline("queue_drain", (countly, server) -> {
            countly.requestQueue().attemptToSendStoredRequests();
            waitUntilQueueEmpty();
        });
    }

    /**
     * Counts calls made against a local server that answers as every SDK's benchmarks do. Health checks and behavior
     * setting updates are off, so only the calls talk to the server.
     *
     * @param scenario scenario name
     * @param calls the calls, given the server
     * @throws Exception when the server cannot start or the calls fail
     */
    private void countOnline(String scenario, OnlineCalls calls) throws Exception {
        AnsweringServer server = new AnsweringServer();
        server.start();
        try {
            CountlyConfig config = RequestScenarios.config()
                .setServerURL(server.url())
                .disableHealthCheck()
                .disableSDKBehaviorSettingsUpdates();
            count(scenario, config, countly -> calls.run(countly, server), server.server);
        } finally {
            server.server.shutdown();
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
     * @param server the local server the scenario talks to, or null when the scenario is offline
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
        // a scenario with a server counts every answer there, its immediate requests included
        int sent = server == null ? counter.answeredImmediateRequests.get() : server.getRequestCount();
        stop(countly);

        write(scenario, "[\n"
            + metric(scenario + ".storage_writes", "", counter.writes.get()) + ",\n"
            + metric(scenario + ".storage_bytes", "bytes", counter.bytesWritten.get()) + ",\n"
            + metric(scenario + ".requests_queued", "", requests.length) + ",\n"
            + metric(scenario + ".request_bytes", "bytes", requestBytes) + ",\n"
            + metric(scenario + ".requests_sent", "", sent) + "\n"
            + "]\n");
    }

    /**
     * Halts the instance and waits for its send task to finish, so the task cannot rewrite the stored queue while the
     * next test runs.
     *
     * @param countly the instance
     * @throws Exception when the send task fails or does not finish in 30 seconds
     */
    private static void stop(Countly countly) throws Exception {
        Future<?> sending = countly.connectionQueue_.getConnectionProcessorFuture();
        countly.halt();
        if (sending != null) {
            sending.get(30, TimeUnit.SECONDS);
        }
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

    /**
     * Calls that talk to the local server.
     */
    private interface OnlineCalls {
        /**
         * Makes the calls.
         *
         * @param countly the initialized SDK
         * @param server the server answering it
         * @throws InterruptedException when waiting for an answer is interrupted
         */
        void run(Countly countly, AnsweringServer server) throws InterruptedException;
    }

    /**
     * A local server answering as every SDK's benchmarks do: behavior settings with no overrides, remote config with two
     * values, the feedback widget list with one widget of each type, content with nothing to show, and every other request
     * with success.
     */
    private static final class AnsweringServer {
        final MockWebServer server = new MockWebServer();
        volatile boolean answeredContent;

        /**
         * Starts the server on a free local port.
         *
         * @throws IOException when the server cannot start
         */
        void start() throws IOException {
            server.setDispatcher(new Dispatcher() {
                @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                    String parameters = request.getPath() + "&" + request.getBody().readUtf8();
                    String body = "{\"result\":\"Success\"}";
                    if (parameters.contains("method=sc")) {
                        body = "{}";
                    } else if (parameters.contains("method=rc")) {
                        body = "{\"benchmark_key\":\"value\",\"benchmark_flag\":true}";
                    } else if (parameters.contains("method=feedback")) {
                        body = "{\"result\":[{\"_id\":\"benchmark-nps\",\"type\":\"nps\",\"name\":\"NPS\",\"tg\":[]},"
                            + "{\"_id\":\"benchmark-survey\",\"type\":\"survey\",\"name\":\"Survey\",\"tg\":[]},"
                            + "{\"_id\":\"benchmark-rating\",\"type\":\"rating\",\"name\":\"Rating\",\"tg\":[]}]}";
                    } else if (parameters.contains("method=queue")) {
                        body = "{\"html\":\"\",\"geo\":{}}";
                        answeredContent = true;
                    }
                    return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
                }
            });
            server.start();
        }

        /**
         * The address to give the SDK as its server URL.
         *
         * @return the server's URL, without a trailing slash
         */
        String url() {
            String url = server.url("/").toString();
            return url.substring(0, url.length() - 1);
        }
    }
}
