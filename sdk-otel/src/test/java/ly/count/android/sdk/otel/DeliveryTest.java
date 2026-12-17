package ly.count.android.sdk.otel;

import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.trace.v1.Span;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DeliveryTest {

    @Rule public final Harness harness = new Harness();

    /** Records spans named "s" and their number. */
    private static void record(TelemetryEngine engine, int from, int to) {
        for (int i = from; i < to; i++) {
            engine.startSpan("s" + i, null).end();
        }
    }

    /** The names of the spans of every request, in order. */
    private List<List<String>> requests() throws Exception {
        List<List<String>> requests = new ArrayList<>();
        for (Harness.Sent request : harness.sent()) {
            List<String> names = new ArrayList<>();
            for (Span span : Otlp.traces(request.body).getResourceSpans(0).getScopeSpans(0).getSpansList()) {
                names.add(span.getName());
            }
            requests.add(names);
        }
        return requests;
    }

    @Test public void aFullBatchIsSentAtOnce() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxBatchSize(3));
        record(engine, 0, 2);
        assertTrue(harness.sent().isEmpty());
        record(engine, 2, 3);
        harness.awaitSent(1);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1", "s2")), requests());
    }

    @Test public void aBatchThatIsNotFullIsSentAfterTheDelay() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(200));
        long start = System.nanoTime();
        record(engine, 0, 2);
        long sentAfterMs = TimeUnit.NANOSECONDS.toMillis(harness.awaitSent(1).get(0).atNanos - start);
        assertTrue("sent after " + sentAfterMs + " ms", sentAfterMs >= 200);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1")), requests());
    }

    @Test public void aFlushSendsEverythingInBatches() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxBatchSize(2));
        harness.answer(Harness.retry(0));
        record(engine, 0, 2);
        harness.awaitSent(1);
        record(engine, 2, 3);
        harness.flush(engine);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1"), Arrays.asList("s0", "s1"), Arrays.asList("s2")), requests());
        harness.flush(engine);
        assertEquals("nothing is sent twice", 3, harness.sent().size());
    }

    @Test public void aFullQueueDropsItsOldestEntries() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxQueueSize(3));
        harness.networking = false;
        record(engine, 0, 5);
        harness.networking = true;
        harness.flush(engine);
        assertEquals(Arrays.asList(Arrays.asList("s2", "s3", "s4")), requests());
        assertEquals(1, harness.warnings("dropped the 2 oldest spans").size());
    }

    @Test public void entriesOfAFailedRequestStayTheOldest() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxQueueSize(3));
        record(engine, 0, 2);
        harness.answer(Harness.retry(0));
        harness.flush(engine);
        record(engine, 2, 5);
        harness.flush(engine);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1"), Arrays.asList("s2", "s3", "s4")), requests());
        assertEquals(1, harness.warnings("dropped the 2 oldest spans").size());
    }

    @Test public void aRejectedRequestIsDroppedAndTheNextOneIsSent() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxBatchSize(2));
        harness.answer(Harness.retry(0), Harness.rejected());
        record(engine, 0, 2);
        harness.awaitSent(1);
        record(engine, 2, 4);
        harness.flush(engine);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1"), Arrays.asList("s0", "s1"), Arrays.asList("s2", "s3")), requests());
        assertEquals(1, harness.warnings("dropped 2 spans the server did not take: HTTP 400").size());
    }

    @Test public void aRequestThatFailsIsSentAgainByItself() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(10));
        harness.answer(Harness.retry(0), Harness.retry(0));
        record(engine, 0, 1);
        List<Harness.Sent> sent = harness.awaitSent(3);
        long first = TimeUnit.NANOSECONDS.toMillis(sent.get(1).atNanos - sent.get(0).atNanos);
        long second = TimeUnit.NANOSECONDS.toMillis(sent.get(2).atNanos - sent.get(1).atNanos);
        assertTrue("waited " + first + " ms before the first retry", first >= 500);
        assertTrue("waited " + second + " ms before the second retry", second >= 1000);
        harness.flush(engine);
        assertEquals(3, harness.sent().size());
    }

    @Test public void aWaitTheServerAskedForIsKept() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(10));
        harness.answer(Harness.retry(1_500));
        record(engine, 0, 1);
        harness.awaitSent(1);
        harness.flush(engine);
        engine.setForeground(false);
        harness.flush(engine);
        assertEquals("a flush does not shorten it", 1, harness.sent().size());
        List<Harness.Sent> sent = harness.awaitSent(2);
        long waited = TimeUnit.NANOSECONDS.toMillis(sent.get(1).atNanos - sent.get(0).atNanos);
        assertTrue("waited " + waited + " ms", waited >= 1_500);
        assertEquals(Arrays.asList(Arrays.asList("s0"), Arrays.asList("s0")), requests());
    }

    @Test public void aFailureOfOneSignalHoldsTheOthersBack() throws Exception {
        TelemetryEngine engine = harness.start();
        harness.answer(Harness.retry(0));
        engine.startSpan("a", null).end();
        engine.emitLog("b", null);
        harness.flush(engine);
        assertEquals("the server is not asked again at once", 1, harness.sent().size());
        harness.flush(engine);
        assertEquals(2, harness.spans().size());
        assertEquals(1, harness.logs().size());
    }

    @Test public void goingToTheBackgroundSendsEverything() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", null).end();
        engine.recordMetric("b", 1, null);
        engine.emitLog("c", null);
        engine.setForeground(false);
        harness.awaitSent(3);
        assertEquals(Signal.TRACES, harness.sent().get(0).signal);
        assertEquals(Signal.METRICS, harness.sent().get(1).signal);
        assertEquals(Signal.LOGS, harness.sent().get(2).signal);
    }

    @Test public void waitingForAFlushEndsInTime() throws Exception {
        TelemetryEngine engine = harness.start();
        CountDownLatch release = new CountDownLatch(1);
        harness.onSend = () -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        engine.startSpan("slow", null).end();
        long start = System.nanoTime();
        engine.flushAndWait(100);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        release.countDown();
        assertTrue("waited " + waited + " ms", waited >= 100 && waited < 5_000);
        assertEquals(1, harness.warnings("not everything was sent in 100 ms").size());
    }

    @Test public void nothingIsLostOrDoubledWithManyThreads() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(1).setMaxBatchSize(50).setMaxQueueSize(100_000));
        int threads = 8;
        int each = 500;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> running = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            Thread thread = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int i = 0; i < each; i++) {
                    engine.startSpan("s", null).end();
                    engine.recordMetric("count", 1, new MetricOptions().setType("counter"));
                    engine.emitLog("l", null);
                    if (i % 100 == 0) {
                        engine.flush();
                    }
                }
            });
            thread.start();
            running.add(thread);
        }
        go.countDown();
        for (Thread thread : running) {
            thread.join();
        }
        harness.flush(engine);
        assertEquals(threads * each, harness.spans().size());
        assertEquals(threads * each, harness.spans().stream().map(Span::getSpanId).distinct().count());
        assertEquals(threads * each, harness.logs().size());
        double counted = 0;
        for (Metric metric : harness.metrics()) {
            counted += metric.getSum().getDataPoints(0).getAsDouble();
        }
        assertEquals(threads * each, counted, 0);
    }

    @Test public void aFullQueueThatIsSmallerThanABatchIsSentAtOnce() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxQueueSize(3));
        record(engine, 0, 3);
        harness.awaitSent(1);
        assertEquals(Arrays.asList(Arrays.asList("s0", "s1", "s2")), requests());
    }

    @Test public void anEndingProcessSendsTheLogsFirst() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", null).end();
        engine.recordMetric("b", 1, null);
        engine.emitLog("the crash", null);
        engine.flushLogsFirstAndWait(5_000);
        List<Signal> order = new ArrayList<>();
        harness.sent().forEach(request -> order.add(request.signal));
        assertEquals(Arrays.asList(Signal.LOGS, Signal.TRACES, Signal.METRICS), order);
    }
}
