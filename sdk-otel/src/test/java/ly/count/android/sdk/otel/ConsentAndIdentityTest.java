package ly.count.android.sdk.otel;

import io.opentelemetry.proto.trace.v1.ResourceSpans;
import java.nio.charset.StandardCharsets;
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

    /** The name of every span that arrived, with the device ID it came with, in order. */
    private List<String> owners() throws Exception {
        List<String> seen = new ArrayList<>();
        for (Harness.Sent request : harness.sent()) {
            if (request.signal == Signal.TRACES) {
                for (ResourceSpans resource : Otlp.traces(request.body).getResourceSpansList()) {
                    Object id = Otlp.map(resource.getResource().getAttributesList()).get("device.id");
                    resource.getScopeSpans(0).getSpansList().forEach(span -> seen.add(span.getName() + "@" + id));
                }
            }
        }
        return seen;
    }

    @Test public void entriesKeepTheDeviceIdTheyWereRecordedWith() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", null).end();
        CountlySpan across = engine.startSpan("across", null);
        harness.deviceId = "device-2";
        across.end();
        harness.deviceId = "device-1";
        engine.startSpan("back", null).end();
        harness.flush(engine);
        assertEquals(Arrays.asList("a@device-1", "back@device-1", "across@device-2"), owners());
    }

    @Test public void temporaryModeHoldsEverythingAndItsEndGivesTheId() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("before", null).end();
        harness.deviceId = null;
        recordAll(engine, "temporary");
        harness.flush(engine);
        assertTrue("nothing is sent in this mode, also not what was recorded before it", harness.sent().isEmpty());

        harness.deviceId = "device-2";
        harness.flush(engine);
        assertEquals(Arrays.asList("before@device-1", "temporary@device-2"), owners());
        assertEquals("temporary", harness.onlyLog().getBody().getStringValue());
        assertEquals("temporary", harness.metrics().get(0).getName());
        for (Harness.Sent request : harness.sent()) {
            assertTrue(request.signal + " has the ID", new String(request.body, StandardCharsets.UTF_8).contains("device-2"));
        }

        harness.deviceId = null;
        engine.startSpan("again", null).end();
        harness.deviceId = "device-3";
        harness.flush(engine);
        assertEquals(Arrays.asList("before@device-1", "temporary@device-2", "again@device-3"), owners());
    }

    @Test public void theEndOfTemporaryModeIsNoticedByTheTimer() throws Exception {
        harness.deviceId = null;
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(20));
        engine.startSpan("temporary", null).end();
        harness.awaitConsentChecks(3);
        assertTrue(harness.sent().isEmpty());
        harness.deviceId = "device-1";
        harness.awaitSent(1);
        assertEquals(Arrays.asList("temporary@device-1"), owners());
    }

    @Test public void trackingTurnedOffByTheServerRecordsAndKeepsNothing() throws Exception {
        TelemetryEngine engine = harness.start();
        recordAll(engine, "before");
        harness.tracking = false;
        assertFalse(engine.isActive());
        recordAll(engine, "off");
        harness.flush(engine);
        harness.tracking = true;
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
        recordAll(engine, "on");
        harness.flush(engine);
        assertEquals("on", harness.onlySpan().getName());
    }

    @Test public void networkingTurnedOffByTheServerHoldsEverything() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(20));
        harness.networking = false;
        assertTrue(engine.isActive());
        recordAll(engine, "waits");
        harness.flush(engine);
        harness.awaitConsentChecks(3);
        assertTrue(harness.sent().isEmpty());
        harness.networking = true;
        harness.awaitSent(3);
        assertEquals("waits", harness.onlySpan().getName());
        assertEquals("waits", harness.onlyLog().getBody().getStringValue());
        assertEquals(1, harness.metrics().size());
    }

    @Test public void aSpanThatRanWhenTheConsentWasRemovedIsNotSent() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan open = engine.startSpan("of the first user", null);
        harness.consent = false;
        assertFalse(engine.isActive());
        harness.deviceId = "device-2";
        harness.consent = true;
        open.end();
        engine.startSpan("of the second user", null).end();
        harness.flush(engine);
        assertEquals(Arrays.asList("of the second user@device-2"), owners());
    }

    @Test public void whatTheEarlierUserAllowedIsStillSent() throws Exception {
        TelemetryEngine engine = harness.start();
        recordAll(engine, "first");
        CountlySpan open = engine.startSpan("running", null);
        harness.changeUser("device-2");
        assertFalse(engine.isActive());
        open.end();
        recordAll(engine, "not allowed");
        harness.flush(engine);
        assertEquals(Arrays.asList("first@device-1"), owners());
        assertEquals("first", harness.onlyLog().getBody().getStringValue());
        assertEquals(1, harness.metrics().size());

        harness.consent = true;
        recordAll(engine, "second");
        harness.flush(engine);
        assertEquals(Arrays.asList("first@device-1", "second@device-2"), owners());
    }

    @Test public void aRemovalDropsOnlyWhatItsUserAllowed() throws Exception {
        TelemetryEngine engine = harness.start();
        recordAll(engine, "first");
        harness.changeUser("device-2");
        harness.consent = true;
        recordAll(engine, "second");
        harness.removeConsent();
        harness.flush(engine);
        assertEquals(Arrays.asList("first@device-1"), owners());
        assertEquals(1, harness.metrics().size());
    }

    @Test public void aRemovalBeforeTheUserChangeStillDrops() throws Exception {
        TelemetryEngine engine = harness.start();
        recordAll(engine, "first");
        harness.removeConsent();
        harness.changeUser("device-2");
        harness.consent = true;
        recordAll(engine, "second");
        harness.flush(engine);
        assertEquals(Arrays.asList("second@device-2"), owners());
        assertEquals("second", harness.onlyLog().getBody().getStringValue());
        assertEquals(1, harness.metrics().size());
    }

    @Test public void aRemovalIsNoticedAlsoWhenTheConsentIsGivenAgainAtOnce() throws Exception {
        TelemetryEngine engine = harness.start();
        recordAll(engine, "before");
        CountlySpan open = engine.startSpan("running", null);
        harness.removeConsent();
        harness.consent = true;
        open.end();
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
        recordAll(engine, "after");
        harness.flush(engine);
        assertEquals(Arrays.asList("after@device-1"), owners());
    }

    @Test public void theEarlierUsersDataSurvivesAFailedRequest() throws Exception {
        TelemetryEngine engine = harness.start();
        harness.answer(Harness.retry(0));
        engine.startSpan("first", null).end();
        harness.flush(engine);
        harness.changeUser("device-2");
        harness.flush(engine);
        assertEquals("the failed one and the one that arrived", Arrays.asList("first@device-1", "first@device-1"), owners());
    }

    @Test public void theServersSwitchAlsoStopsTheEarlierUsersData() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("first", null).end();
        harness.changeUser("device-2");
        assertFalse(engine.isActive());
        harness.tracking = false;
        harness.flush(engine);
        harness.tracking = true;
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
    }

    @Test public void aSdkThatDoesNotTellHowTheConsentEndedDropsAtAUserChange() throws Exception {
        harness.countsConsent = false;
        TelemetryEngine engine = harness.start();
        engine.startSpan("first", null).end();
        harness.changeUser("device-2");
        harness.flush(engine);
        harness.consent = true;
        engine.startSpan("second", null).end();
        harness.flush(engine);
        assertEquals(Arrays.asList("second@device-2"), owners());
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
