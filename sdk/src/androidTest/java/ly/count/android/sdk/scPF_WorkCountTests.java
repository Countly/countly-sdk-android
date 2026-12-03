package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The work each request scenario costs the host app, counted exactly: storage edits the SDK saves and their size, and the
 * requests it queues and their size. Sizes count every run of digits as one byte, so values that change from run to run
 * keep the counts fixed. Each scenario's counts must equal sdk/api/performance/[scenario].json; more work fails the test,
 * and so does less, so the record stays exact. A deliberate change: run the connected tests, then
 * ./gradlew :sdk:requestsUpdate, and check the difference.
 */
@RunWith(AndroidJUnit4.class)
public class scPF_WorkCountTests {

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
        assertWork(RequestScenarios.PARITY);
    }

    @Test
    public void views() throws Exception {
        assertWork(RequestScenarios.VIEWS);
    }

    @Test
    public void crash() throws Exception {
        assertWork(RequestScenarios.CRASH);
    }

    @Test
    public void consent() throws Exception {
        assertWork(RequestScenarios.CONSENT);
    }

    @Test
    public void deviceId() throws Exception {
        assertWork(RequestScenarios.DEVICE_ID);
    }

    /**
     * Runs a scenario on a new SDK instance whose storage is counted and compares the counts with the scenario's record.
     *
     * @param scenario the scenario
     * @throws Exception when the scenario is interrupted or the record cannot be read
     */
    private void assertWork(RequestScenarios.Scenario scenario) throws Exception {
        WorkCounter counter = new WorkCounter();
        CountlyConfig config = scenario.config();
        config.setContext(counter.wrap(TestUtils.getApplication()));
        // the default IDs are random base64, whose length after JSON escaping changes from run to run
        AtomicInteger ids = new AtomicInteger();
        config.safeEventIDGenerator = () -> "work-event-" + ids.incrementAndGet();
        config.safeViewIDGenerator = () -> "work-view-" + ids.incrementAndGet();
        Countly countly = new Countly().init(config);
        scenario.calls.run(countly);
        RequestScenarios.settle(countly);

        int writes = counter.writes.get();
        long bytesWritten = counter.bytesWritten.get();
        String[] requests = TestUtils.getCountlyStore().getRequests();
        long requestBytes = 0;
        for (String request : requests) {
            requestBytes += WorkCounter.normalizedBytes(request);
        }
        countly.halt();

        String record = "[\n"
            + metric("storage_writes", "count", writes) + ",\n"
            + metric("storage_bytes", "bytes, digit runs as one", bytesWritten) + ",\n"
            + metric("requests_queued", "count", requests.length) + ",\n"
            + metric("request_bytes", "bytes, digit runs as one", requestBytes) + "\n"
            + "]\n";
        RequestScenarios.assertRecord("performance", scenario.name, record, "the work counts of the " + scenario.name + " scenario", "explain the change in the pull request");
    }

    /**
     * One entry of a work count record, in the result format every SDK uses: metric, unit, which direction is better, value.
     *
     * @param name metric name
     * @param unit unit of the value
     * @param value measured value
     * @return the entry as indented JSON
     */
    private String metric(String name, String unit, long value) {
        return "  {\n"
            + "    \"better\": \"lower\",\n"
            + "    \"metric\": \"" + name + "\",\n"
            + "    \"unit\": \"" + unit + "\",\n"
            + "    \"value\": " + value + "\n"
            + "  }";
    }
}
