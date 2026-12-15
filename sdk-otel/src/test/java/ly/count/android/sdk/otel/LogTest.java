package ly.count.android.sdk.otel;

import io.opentelemetry.proto.logs.v1.LogRecord;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LogTest {

    private static final long MS = 1_000_000L;

    @Rule public final Harness harness = new Harness();

    @Test public void aLogIsSentWithEverythingItWasGiven() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.emitLog("payment \"refused\" ç😀\n", new LogOptions().setSeverity("warn").addAttribute("attempt", 2).addAttributes(Collections.singletonMap("card", "visa")));
        harness.flush(engine);

        LogRecord log = harness.onlyLog();
        assertEquals("payment \"refused\" ç😀\n", log.getBody().getStringValue());
        assertEquals(13, log.getSeverityNumberValue());
        assertEquals("WARN", log.getSeverityText());
        assertEquals(Harness.NOW_MS * MS, log.getTimeUnixNano());
        assertEquals(Harness.NOW_MS * MS, log.getObservedTimeUnixNano());
        assertEquals(2L, Otlp.map(log.getAttributesList()).get("attempt"));
        assertEquals("visa", Otlp.map(log.getAttributesList()).get("card"));
        assertTrue(log.getTraceId().isEmpty());
        assertTrue(log.getSpanId().isEmpty());
        assertEquals(Signal.LOGS, harness.sent().get(0).signal);
        assertEquals("device-1", Otlp.map(Otlp.logs(harness.sent().get(0).body).getResourceLogs(0).getResource().getAttributesList()).get("device.id"));
    }

    @Test public void everySeverityHasItsNumber() throws Exception {
        TelemetryEngine engine = harness.start();
        for (String severity : new String[] { "trace", "debug", "info", "WARN", "error", "fatal" }) {
            engine.emitLog(severity, new LogOptions().setSeverity(severity));
        }
        engine.emitLog("default", null);
        engine.emitLog("unknown", new LogOptions().setSeverity("loud"));
        engine.emitLog("number", new LogOptions().setSeverity("info").setSeverityNumber(18));
        engine.emitLog("invalid number", new LogOptions().setSeverity("error").setSeverityNumber(25));
        harness.flush(engine);

        List<LogRecord> logs = harness.logs();
        int[] numbers = { 1, 5, 9, 13, 17, 21, 9, 9, 18, 17 };
        String[] texts = { "TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL", "INFO", "INFO", "ERROR2", "ERROR" };
        for (int i = 0; i < numbers.length; i++) {
            assertEquals(numbers[i], logs.get(i).getSeverityNumberValue());
            assertEquals(texts[i], logs.get(i).getSeverityText());
        }
        assertEquals(1, harness.warnings("is not a severity").size());
        assertEquals(1, harness.warnings("is not between 1 and 24").size());
    }

    @Test public void aLogCanBelongToASpan() throws Exception {
        TelemetryEngine engine = harness.start();
        CountlySpan span = engine.startSpan("checkout", null);
        engine.emitLog("inside", new LogOptions().setSpan(span));
        span.end();
        engine.emitLog("after its end", new LogOptions().setSpan(span));
        harness.flush(engine);
        for (LogRecord log : harness.logs()) {
            assertEquals(span.getTraceId(), Otlp.hex(log.getTraceId()));
            assertEquals(span.getSpanId(), Otlp.hex(log.getSpanId()));
            assertEquals(1, log.getFlags());
        }
        assertEquals(2, harness.logs().size());
    }

    @Test public void limitsApply() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setAttributeCountLimit(1).setAttributeValueLengthLimit(3));
        char[] body = new char[AttributeRules.LONG_TEXT_LIMIT + 10];
        Arrays.fill(body, 'b');
        engine.emitLog(new String(body), new LogOptions().addAttribute("a", "12345").addAttribute("b", "12345"));
        engine.emitLog(null, null);
        engine.emitLog("", null);
        harness.flush(engine);

        LogRecord log = harness.onlyLog();
        assertEquals(AttributeRules.LONG_TEXT_LIMIT, log.getBody().getStringValue().length());
        assertEquals(1, log.getAttributesCount());
        assertEquals("123", log.getAttributes(0).getValue().getStringValue());
        assertEquals(1, log.getDroppedAttributesCount());
        assertEquals(2, harness.warnings("the body is missing").size());
    }
}
