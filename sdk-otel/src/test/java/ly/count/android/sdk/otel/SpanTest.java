package ly.count.android.sdk.otel;

import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class SpanTest {

    private static final long MS = 1_000_000L;

    @Rule public final Harness harness = new Harness();

    @Test public void aSpanIsSentWithEverythingItWasGiven() throws Exception {
        TelemetryEngine engine = harness.start();

        CountlySpan span = engine.startSpan("checkout", new SpanOptions().setKind("client").addAttribute("cart.items", 3).addAttributes(Collections.singletonMap("paid", true)));
        span.setAttribute("total", 12.5).setAttribute("tags", Arrays.asList("a", "b")).setAttributes(Collections.singletonMap("user.kind", "guest"));
        harness.nowMs += 5;
        span.addEvent("validated");
        span.addEvent("charged", Collections.singletonMap("attempt", 2), Harness.NOW_MS + 7);
        span.setStatus("ok");
        harness.nowMs += 5;
        span.end();
        harness.flush(engine);

        Span sent = harness.onlySpan();
        assertEquals("checkout", sent.getName());
        assertEquals(Span.SpanKind.SPAN_KIND_CLIENT, sent.getKind());
        assertEquals(Harness.NOW_MS * MS, sent.getStartTimeUnixNano());
        assertEquals((Harness.NOW_MS + 10) * MS, sent.getEndTimeUnixNano());
        assertEquals(span.getTraceId(), Otlp.hex(sent.getTraceId()));
        assertEquals(span.getSpanId(), Otlp.hex(sent.getSpanId()));
        assertTrue(sent.getParentSpanId().isEmpty());
        assertEquals(Status.StatusCode.STATUS_CODE_OK, sent.getStatus().getCode());
        assertEquals("", sent.getStatus().getMessage());
        Map<String, Object> expected = new HashMap<>();
        expected.put("cart.items", 3L);
        expected.put("paid", true);
        expected.put("total", 12.5);
        expected.put("tags", Arrays.asList("a", "b"));
        expected.put("user.kind", "guest");
        assertEquals(expected, Otlp.map(sent.getAttributesList()));
        assertEquals(2, sent.getEventsCount());
        assertEquals("validated", sent.getEvents(0).getName());
        assertEquals((Harness.NOW_MS + 5) * MS, sent.getEvents(0).getTimeUnixNano());
        assertEquals("charged", sent.getEvents(1).getName());
        assertEquals((Harness.NOW_MS + 7) * MS, sent.getEvents(1).getTimeUnixNano());
        assertEquals(Collections.singletonMap("attempt", 2L), Otlp.map(sent.getEvents(1).getAttributesList()));
        assertTrue(harness.warnings("").isEmpty());
    }

    @Test public void theResourceNamesTheServiceTheSdkAndTheDevice() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().addResourceAttribute("deployment.environment.name", "staging"));
        engine.startSpan("a", null).end();
        harness.flush(engine);

        ResourceSpans sent = Otlp.traces(harness.sent().get(0).body).getResourceSpans(0);
        Map<String, Object> expected = new HashMap<>();
        expected.put("service.name", "com.example.app");
        expected.put("service.version", "1.2.3");
        expected.put("deployment.environment.name", "staging");
        expected.put("device.id", "device-1");
        expected.put("telemetry.sdk.name", "countly-otel-android");
        expected.put("telemetry.sdk.language", "java");
        expected.put("telemetry.sdk.version", "9.9.9");
        assertEquals(expected, Otlp.map(sent.getResource().getAttributesList()));
        assertEquals("countly-otel-android", sent.getScopeSpans(0).getScope().getName());
        assertFalse(new String(harness.sent().get(0).body, "UTF-8").contains("app-key"));
    }

    @Test public void theServiceNameCanBeSet() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setServiceName("shop"));
        engine.startSpan("a", null).end();
        harness.flush(engine);
        assertEquals("shop", Otlp.map(Otlp.traces(harness.sent().get(0).body).getResourceSpans(0).getResource().getAttributesList()).get("service.name"));
    }

    @Test public void everyKindHasItsNumber() throws Exception {
        TelemetryEngine engine = harness.start();
        String[] kinds = { "internal", "server", "CLIENT", "producer", "consumer" };
        for (String kind : kinds) {
            engine.startSpan(kind, new SpanOptions().setKind(kind)).end();
        }
        engine.startSpan("none", null).end();
        engine.startSpan("unknown", new SpanOptions().setKind("other")).end();
        harness.flush(engine);

        List<Span> spans = harness.spans();
        int[] expected = { 1, 2, 3, 4, 5, 1, 1 };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(spans.get(i).getName(), expected[i], spans.get(i).getKindValue());
        }
        assertEquals(1, harness.warnings("is not a span kind").size());
    }

    @Test public void aChildBelongsToItsParent() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan parent = engine.startSpan("parent", null);
        CountlySpan child = engine.startSpan("child", new SpanOptions().setParent(parent));
        CountlySpan other = engine.startSpan("other", null);
        child.end();
        parent.end();
        other.end();
        harness.flush(engine);

        Span sent = harness.spans().get(0);
        assertEquals(parent.getTraceId(), Otlp.hex(sent.getTraceId()));
        assertEquals(parent.getSpanId(), Otlp.hex(sent.getParentSpanId()));
        assertEquals("sampled, and the parent is known to be local", 0x101, sent.getFlags());
        assertNotEquals(parent.getTraceId(), other.getTraceId());
        assertTrue(harness.spans().get(2).getParentSpanId().isEmpty());
    }

    @Test public void aSpanCanContinueARemoteTrace() throws Exception {
        TelemetryEngine engine = harness.start();
        String trace = "0af7651916cd43dd8448eb211c80319c";
        CountlySpan span = engine.startSpan("handle", new SpanOptions().setRemoteParent(trace.toUpperCase(Locale.ROOT), "b7ad6b7169203331"));
        span.end();
        for (String[] invalid : new String[][] { { "xyz", "b7ad6b7169203331" }, { trace, null }, { null, "b7ad6b7169203331" }, { "00000000000000000000000000000000", "b7ad6b7169203331" } }) {
            CountlySpan fresh = engine.startSpan("fresh", new SpanOptions().setRemoteParent(invalid[0], invalid[1]));
            assertNotEquals(trace, fresh.getTraceId());
            fresh.end();
        }
        harness.flush(engine);

        Span sent = harness.spans().get(0);
        assertEquals(trace, Otlp.hex(sent.getTraceId()));
        assertEquals("b7ad6b7169203331", Otlp.hex(sent.getParentSpanId()));
        assertEquals("sampled, and the parent is known to be remote", 0x301, sent.getFlags());
        assertTrue(harness.spans().get(1).getParentSpanId().isEmpty());
        assertEquals(4, harness.warnings("remote parent").size());
    }

    @Test public void traceparentHasTheW3cForm() {
        CountlySpan span = harness.start().startSpan("a", null);
        assertTrue(span.getTraceId().matches("[0-9a-f]{32}"));
        assertTrue(span.getSpanId().matches("[0-9a-f]{16}"));
        assertEquals("00-" + span.getTraceId() + "-" + span.getSpanId() + "-01", span.traceparent());
        assertEquals("", CountlySpan.NONE.traceparent());
        assertEquals("", CountlySpan.NONE.getTraceId());
        assertEquals("", CountlySpan.NONE.getSpanId());
    }

    @Test public void anExceptionBecomesAnEventAndAnError() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("load", null).recordException(new IOException("disk full", new IllegalStateException("root"))).end();
        harness.flush(engine);

        Span sent = harness.onlySpan();
        assertEquals(Status.StatusCode.STATUS_CODE_ERROR, sent.getStatus().getCode());
        assertEquals("disk full", sent.getStatus().getMessage());
        assertEquals("exception", sent.getEvents(0).getName());
        Map<String, Object> attributes = Otlp.map(sent.getEvents(0).getAttributesList());
        assertEquals("java.io.IOException", attributes.get("exception.type"));
        assertEquals("disk full", attributes.get("exception.message"));
        String stackTrace = (String) attributes.get("exception.stacktrace");
        assertTrue(stackTrace, stackTrace.startsWith("java.io.IOException: disk full\n\tat ly.count.android.sdk.otel.SpanTest."));
        assertTrue(stackTrace, stackTrace.contains("Caused by: java.lang.IllegalStateException: root"));
    }

    @Test public void theStatusSaysHowItWent() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("unset", null).end();
        engine.startSpan("error", null).setStatus("ERROR", "no stock").end();
        engine.startSpan("ok is final", null).setStatus("ok").setStatus("error", "late").end();
        engine.startSpan("invalid", null).setStatus("done").setStatus(null).end();
        harness.flush(engine);

        List<Span> spans = harness.spans();
        assertEquals(0, spans.get(0).getStatus().getCodeValue());
        assertEquals(2, spans.get(1).getStatus().getCodeValue());
        assertEquals("no stock", spans.get(1).getStatus().getMessage());
        assertEquals(1, spans.get(2).getStatus().getCodeValue());
        assertEquals(0, spans.get(3).getStatus().getCodeValue());
        assertEquals(2, harness.warnings("is not a status").size());
    }

    @Test public void explicitTimesAreKept() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("past", new SpanOptions().setStartTimeMs(Harness.NOW_MS - 2000)).end(Harness.NOW_MS - 500);
        engine.startSpan("zero", new SpanOptions().setStartTimeMs(Harness.NOW_MS)).end(Harness.NOW_MS);
        engine.startSpan("ends before its start", new SpanOptions().setStartTimeMs(Harness.NOW_MS - 10)).end(Harness.NOW_MS - 20);
        engine.startSpan("invalid start", new SpanOptions().setStartTimeMs(-1)).addEvent("e", null, 0).end();
        harness.flush(engine);

        long[][] expected = { { -2000, -500 }, { 0, 0 }, { -10, 0 }, { 0, 0 } };
        List<Span> spans = harness.spans();
        for (int i = 0; i < expected.length; i++) {
            assertEquals(spans.get(i).getName(), (Harness.NOW_MS + expected[i][0]) * MS, spans.get(i).getStartTimeUnixNano());
            assertEquals(spans.get(i).getName(), (Harness.NOW_MS + expected[i][1]) * MS, spans.get(i).getEndTimeUnixNano());
        }
        assertEquals(Harness.NOW_MS * MS, spans.get(3).getEvents(0).getTimeUnixNano());
        assertEquals(1, harness.warnings("is before the start").size());
        assertEquals(2, harness.warnings("is invalid, using the current time").size());
    }

    @Test public void onlyTheFirstEndCounts() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan span = engine.startSpan("once", null);
        span.end(Harness.NOW_MS + 1);
        span.setAttribute("late", 1).addEvent("late").setStatus("error").end(Harness.NOW_MS + 9);
        engine.startSpan("never ended", null);
        harness.flush(engine);

        Span sent = harness.onlySpan();
        assertEquals((Harness.NOW_MS + 1) * MS, sent.getEndTimeUnixNano());
        assertEquals(0, sent.getAttributesCount());
        assertEquals(0, sent.getEventsCount());
        assertEquals(0, sent.getStatus().getCodeValue());
    }

    @Test public void limitsCutAndCount() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setAttributeCountLimit(2).setAttributeValueLengthLimit(4));
        CountlySpan span = engine.startSpan("long name", new SpanOptions().addAttribute("a", "12345"));
        Map<String, Object> three = new HashMap<>();
        for (String key : new String[] { "x", "y", "z" }) {
            three.put(key, 1);
        }
        span.setAttribute("b", 1).setAttribute("c", 1).addEvent("e", three);
        for (int i = 0; i < 130; i++) {
            span.addEvent("f");
        }
        span.end();
        harness.flush(engine);

        Span sent = harness.onlySpan();
        assertEquals("long", sent.getName());
        assertEquals(2, sent.getAttributesCount());
        assertEquals("1234", Otlp.map(sent.getAttributesList()).get("a"));
        assertEquals(1, sent.getDroppedAttributesCount());
        assertEquals(2, sent.getEvents(0).getAttributesCount());
        assertEquals(1, sent.getEvents(0).getDroppedAttributesCount());
        assertEquals(128, sent.getEventsCount());
        assertEquals(3, sent.getDroppedEventsCount());
    }

    @Test public void theShareOfTracesIsSampled() throws Exception {
        TelemetryEngine none = harness.start(Harness.manualConfig().setSampleRate(0));
        CountlySpan unsampled = none.startSpan("a", null);
        assertTrue("other systems are told that the trace is not recorded", unsampled.traceparent().endsWith("-00"));
        none.startSpan("child", new SpanOptions().setParent(unsampled)).end();
        none.startSpan("remote", new SpanOptions().setRemoteParent("0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331")).end();
        unsampled.end();
        none.emitLog("logs are not sampled", null);
        harness.flush(none);
        assertTrue(harness.spans().isEmpty());
        assertEquals(1, harness.logs().size());

        TelemetryEngine half = harness.start(Harness.manualConfig().setSampleRate(0.5));
        for (int i = 0; i < 1000; i++) {
            CountlySpan parent = half.startSpan("parent", null);
            half.startSpan("child", new SpanOptions().setParent(parent)).end();
            parent.end();
        }
        harness.flush(half);
        Map<String, Integer> spansOfTrace = new HashMap<>();
        for (Span span : harness.spans()) {
            spansOfTrace.merge(Otlp.hex(span.getTraceId()), 1, Integer::sum);
        }
        assertTrue("about half of 1000 traces: " + spansOfTrace.size(), spansOfTrace.size() > 400 && spansOfTrace.size() < 600);
        assertEquals("a trace is kept whole", Collections.singleton(2), new java.util.HashSet<>(spansOfTrace.values()));
        for (Span span : harness.spans()) {
            assertEquals("a span in the share stands for 2", "ot=th:8", span.getTraceState());
        }
    }

    @Test public void aTraceThatWentWrongIsSentOutsideTheShare() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setSampleRate(0).setKeepSlowerThanMillis(1000));
        CountlySpan failed = engine.startSpan("failed", null);
        engine.startSpan("failed child", new SpanOptions().setParent(failed)).end();
        failed.setStatus("error").end();
        engine.startSpan("threw", null).recordException(new IllegalStateException("out of stock")).end();
        engine.startSpan("slow", new SpanOptions().setStartTimeMs(Harness.NOW_MS - 1500)).end();
        engine.startSpan("fine", null).end();
        CountlySpan running = engine.startSpan("running", null);
        assertTrue("other systems are told that the trace is not recorded", running.traceparent().endsWith("-00"));
        engine.startSpan("failed under a running span", new SpanOptions().setParent(running)).setStatus("error").end();
        harness.flush(engine);
        running.end();
        harness.flush(engine);
        List<String> names = new java.util.ArrayList<>();
        for (Span span : harness.spans()) {
            names.add(span.getName());
            assertEquals(span.getName() + " stands for itself", "ot=th:0", span.getTraceState());
            assertEquals(span.getName() + " is sampled", 1, span.getFlags() & 1);
        }
        Collections.sort(names);
        assertEquals(Arrays.asList("failed", "failed child", "failed under a running span", "running", "slow", "threw"), names);

        TelemetryEngine all = harness.start(Harness.manualConfig());
        all.startSpan("at 1", null).end();
        harness.flush(all);
        for (Span span : harness.spans()) {
            if (span.getName().equals("at 1")) {
                assertEquals("no trace state when every trace is sent", "", span.getTraceState());
            }
        }
    }

    @Test public void aFinishedTraceBecomesASpan() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.reportTrace("network", "GET /orders", Harness.NOW_MS - 350, Harness.NOW_MS, Collections.singletonMap("response_code", 200), Collections.singletonMap("region", "eu"));
        engine.reportTrace("device", "startup", Harness.NOW_MS - 1, Harness.NOW_MS, null, null);
        engine.reportTrace("device", "backwards", Harness.NOW_MS, Harness.NOW_MS - 1, null, null);
        engine.reportTrace("device", "no start", 0, Harness.NOW_MS, null, null);
        harness.flush(engine);

        List<Span> spans = harness.spans();
        assertEquals(2, spans.size());
        assertEquals(Span.SpanKind.SPAN_KIND_CLIENT, spans.get(0).getKind());
        assertEquals((Harness.NOW_MS - 350) * MS, spans.get(0).getStartTimeUnixNano());
        assertEquals(Harness.NOW_MS * MS, spans.get(0).getEndTimeUnixNano());
        Map<String, Object> expected = new HashMap<>();
        expected.put("apm.response_code", 200L);
        expected.put("region", "eu");
        assertEquals(expected, Otlp.map(spans.get(0).getAttributesList()));
        assertEquals(Span.SpanKind.SPAN_KIND_INTERNAL, spans.get(1).getKind());
        assertEquals(2, harness.warnings("reportTrace").size());
    }

    @Test public void aMissingNameIsIgnored() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan(null, null).end();
        engine.startSpan("", null).end();
        engine.startSpan("a", null).addEvent(null).addEvent("").recordException(null).end();
        harness.flush(engine);
        assertEquals(0, harness.onlySpan().getEventsCount());
        assertEquals(5, harness.warnings("missing").size());
    }

    @Test public void optionNamesAreReadTheSameInEveryLanguage() throws Exception {
        Locale before = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            TelemetryEngine engine = harness.start();
            engine.startSpan("a", new SpanOptions().setKind("CLIENT")).end();
            engine.emitLog("b", new LogOptions().setSeverity("INFO"));
            harness.flush(engine);
        } finally {
            Locale.setDefault(before);
        }
        assertEquals(Span.SpanKind.SPAN_KIND_CLIENT, harness.onlySpan().getKind());
        assertEquals("INFO", harness.onlyLog().getSeverityText());
        assertTrue(harness.warnings("").isEmpty());
    }

    @Test public void aSecondValueReplacesTheFirstAlsoWithAnotherType() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", new SpanOptions().addAttribute("price", 3).addAttribute("kept", "yes"))
            .setAttribute("price", 3.5).setAttribute("state", true).setAttribute("state", "open").end();
        engine.startSpan("b", null).setAttribute("price", 3).setAttribute("price", 3.5).setAttribute("price", 4).end();
        harness.flush(engine);
        Span first = harness.spans().get(0);
        Map<String, Object> expected = new HashMap<>();
        expected.put("price", 3.5);
        expected.put("kept", "yes");
        expected.put("state", "open");
        assertEquals(expected, Otlp.map(first.getAttributesList()));
        assertEquals("each name once", 3, first.getAttributesCount());
        assertEquals("nothing was dropped", 0, first.getDroppedAttributesCount());
        assertEquals(1, harness.spans().get(1).getAttributesCount());
        assertEquals(4L, Otlp.map(harness.spans().get(1).getAttributesList()).get("price"));
    }

    @Test public void theSecretsOfAFailedRequestAreTakenOutOfItsError() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.startSpan("a", null).recordException(new IOException("https://a.example/p?token=abc")).end();
        engine.startSpan("b", null).setStatus("error", "https://a.example/p?token=abc").end();
        harness.flush(engine);
        for (Span span : harness.spans()) {
            assertEquals("https://a.example/p?token=REDACTED", span.getStatus().getMessage());
            assertFalse(span.toString().contains("abc"));
        }
    }

    @Test public void aSpanIsSentOnceHoweverOftenItIsEnded() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan span = engine.startSpan("a", null);
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(span::end);
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        span.end(Harness.NOW_MS + 5);
        harness.flush(engine);
        assertEquals(1, harness.spans().size());
    }
}
