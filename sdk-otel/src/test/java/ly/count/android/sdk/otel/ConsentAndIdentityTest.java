package ly.count.android.sdk.otel;

import io.opentelemetry.proto.trace.v1.ResourceSpans;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConsentAndIdentityTest {

    @Rule public final Harness harness = new Harness();

    /** Records one entry of every signal. */
    private static void recordAll(TelemetryEngine engine, String name) {
        engine.startSpan(name, null).end();
        engine.recordMetric(name, 1, new MetricOptions().setType("counter"));
        engine.emitLog(name, null);
    }

    @Test public void nothingIsRecordedWithoutConsent() throws Exception {
        harness.consent = false;
        TelemetryEngine engine = harness.start();
        assertFalse(engine.isActive());
        CountlySpan early = engine.startSpan("early", null);
        assertEquals("", early.traceparent());
        recordAll(engine, "early");
        harness.flush(engine);

        harness.consent = true;
        assertTrue(engine.isActive());
        early.end();
        recordAll(engine, "late");
        harness.flush(engine);

        assertEquals("late", harness.onlySpan().getName());
        assertEquals("late", harness.onlyLog().getBody().getStringValue());
        assertEquals(1, harness.metrics().size());
        assertEquals(3, harness.sent().size());
    }

    @Test public void revokingDropsWhatWaits() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan open = engine.startSpan("open", null);
        recordAll(engine, "before");
        harness.consent = false;
        open.end();
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());

        harness.consent = true;
        harness.flush(engine);
        assertTrue("given again, it does not bring the old data back", harness.sent().isEmpty());

        recordAll(engine, "after");
        harness.flush(engine);
        assertEquals("after", harness.onlySpan().getName());
        assertEquals("after", harness.onlyLog().getBody().getStringValue());
        assertEquals(1, harness.metrics().get(0).getSum().getDataPoints(0).getAsDouble(), 0);
        assertEquals("after", harness.metrics().get(0).getName());
    }

    @Test public void revokingIsNoticedByTheTimerWithoutACall() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(20));
        harness.answer(Harness.retry(60_000));
        engine.startSpan("waits for the server", null).end();
        harness.awaitSent(1);
        harness.consent = false;
        harness.awaitConsentChecks(1);
        harness.consent = true;
        harness.flush(engine);
        assertEquals(1, harness.sent().size());
        assertEquals(1, count("dropped what was waiting"));
    }

    @Test public void consentRevokedDuringARequestKeepsNothing() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setMaxBatchSize(1));
        harness.onSend = () -> harness.consent = false;
        harness.answer(Harness.retry(0));
        engine.startSpan("a", null).end();
        engine.startSpan("b", null).end();
        harness.awaitSent(1);
        harness.flush(engine);
        harness.onSend = null;
        harness.consent = true;
        harness.flush(engine);
        assertEquals(1, harness.sent().size());
    }

    @Test public void entriesKeepTheDeviceIdTheyWereRecordedWith() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", null).end();
        CountlySpan across = engine.startSpan("across", null);
        harness.deviceId = "device-2";
        across.end();
        harness.deviceId = null;
        engine.startSpan("temporary", null).end();
        harness.deviceId = "device-1";
        engine.startSpan("back", null).end();
        harness.flush(engine);

        List<String> seen = new ArrayList<>();
        for (ResourceSpans resource : Otlp.traces(harness.sent().get(0).body).getResourceSpansList()) {
            Object id = Otlp.map(resource.getResource().getAttributesList()).get("device.id");
            resource.getScopeSpans(0).getSpansList().forEach(span -> seen.add(span.getName() + "@" + id));
        }
        assertEquals(Arrays.asList("a@device-1", "back@device-1", "across@device-2", "temporary@null"), seen);
    }

    @Test public void nothingIsRecordedAfterShutdown() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan open = engine.startSpan("open", null);
        recordAll(engine, "before");
        engine.shutdown();
        harness.awaitSent(3);
        open.end();
        recordAll(engine, "after");
        long start = System.nanoTime();
        engine.flushAndWait(5_000);
        assertTrue("does not wait for a thread that ended", System.nanoTime() - start < 4_000_000_000L);
        assertFalse(engine.isActive());
        assertEquals(3, harness.sent().size());
        assertEquals("before", harness.onlySpan().getName());
    }

    /** How many logged lines contain a text. */
    private int count(String text) {
        int found = 0;
        for (String line : harness.log()) {
            found += line.contains(text) ? 1 : 0;
        }
        return found;
    }
}
