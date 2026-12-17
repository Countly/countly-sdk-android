package ly.count.android.sdk.otel;

import android.app.Application;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.sdk.common.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import ly.count.android.sdk.otel.TransportResult.Kind;
import org.junit.rules.ExternalResource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** An engine with a scripted server, a Countly SDK the test controls, and a clock that stands still until it is moved. */
final class Harness extends ExternalResource implements TelemetryHost, OtlpTransport, Clock {

    static final long NOW_MS = 1_765_800_000_123L;
    private static final long DEADLINE_MS = 10_000;

    /** A request as the server got it. */
    static final class Sent {
        final Signal signal;
        final byte[] body;
        final long atNanos = System.nanoTime();

        /** Keeps a request and when it came. */
        Sent(Signal signal, byte[] body) {
            this.signal = signal;
            this.body = body;
        }
    }

    volatile boolean consent = true;
    /** What the server can turn off. */
    volatile boolean tracking = true;
    volatile boolean networking = true;
    /** False for a Countly SDK that does not tell how the consent ended. */
    volatile boolean countsConsent = true;
    private HostState.ConsentCounts consentCounts = new HostState.ConsentCounts(0, 0, 0);
    /** Null in temporary device ID mode. */
    volatile String deviceId = "device-1";
    volatile long nowMs = NOW_MS;
    /** Runs while the server has a request and has not answered it. */
    volatile Runnable onSend = null;
    private final AtomicInteger consentChecks = new AtomicInteger();
    private final List<Sent> sent = new ArrayList<>();
    private final Deque<TransportResult> answers = new ArrayDeque<>();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final List<TelemetryEngine> engines = new ArrayList<>();
    private final List<String> openTelemetryLines = Collections.synchronizedList(new ArrayList<>());
    private final Handler openTelemetryLog = new Handler() {
        @Override public void publish(java.util.logging.LogRecord line) {
            if (line.getLevel().intValue() >= Level.INFO.intValue()) {
                openTelemetryLines.add(line.getMessage());
            }
        }

        @Override public void flush() {
        }

        @Override public void close() {
        }
    };

    /** A config with only the required values. */
    static CountlyOtelConfig config() {
        return new CountlyOtelConfig(new Application(), "app-key", "https://countly.example");
    }

    /** A config whose timer does not fire during a test, so that only a flush or a full batch sends. */
    static CountlyOtelConfig manualConfig() {
        return config().setScheduledDelayMillis(600_000);
    }

    /** Starts an engine that sends only when asked to. */
    TelemetryEngine start() {
        return start(manualConfig());
    }

    /** Starts an engine with a config. */
    TelemetryEngine start(CountlyOtelConfig config) {
        return start(config, TelemetryEngine.METRIC_INTERVAL_MS);
    }

    /** Starts an engine with a config and its own pause between metric collections. */
    TelemetryEngine start(CountlyOtelConfig config, long metricIntervalMs) {
        return start(config, metricIntervalMs, this);
    }

    /** Starts an engine that sends with another transport than this scripted one. */
    TelemetryEngine startWith(CountlyOtelConfig config, OtlpTransport transport) {
        return start(config, TelemetryEngine.METRIC_INTERVAL_MS, transport);
    }

    /** Starts an engine that this harness stops after the test. */
    private TelemetryEngine start(CountlyOtelConfig config, long metricIntervalMs, OtlpTransport transport) {
        Map<String, String> identity = new HashMap<>();
        identity.put("service.name", "com.example.app");
        identity.put("service.version", "1.2.3");
        identity.put("telemetry.sdk.version", "9.9.9");
        TelemetryEngine engine = new TelemetryEngine(config, identity, this, transport, this, metricIntervalMs);
        engines.add(engine);
        return engine;
    }

    /** Scripts the next answers. Without a script every request is accepted. */
    void answer(TransportResult... next) {
        synchronized (sent) {
            answers.addAll(Arrays.asList(next));
        }
    }

    /** The answer of a server that is busy. */
    static TransportResult retry(long retryAfterMs) {
        return new TransportResult(Kind.RETRY, retryAfterMs, "HTTP 503");
    }

    /** The answer of a server that refuses the request. */
    static TransportResult rejected() {
        return new TransportResult(Kind.REJECTED, 0, "HTTP 400");
    }

    /** Every request so far. */
    List<Sent> sent() {
        synchronized (sent) {
            return new ArrayList<>(sent);
        }
    }

    /** Flushes, and waits until the delivery has done everything asked before. */
    void flush(TelemetryEngine engine) {
        engine.flushAndWait(DEADLINE_MS);
    }

    /** Waits for a number of requests, and fails when they do not come. */
    List<Sent> awaitSent(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MS);
        synchronized (sent) {
            while (sent.size() < count && System.nanoTime() < deadline) {
                sent.wait(50);
            }
            assertTrue("expected " + count + " requests, got " + sent.size(), sent.size() >= count);
            return new ArrayList<>(sent);
        }
    }

    /** Every span that arrived, in order. */
    List<Span> spans() throws Exception {
        List<Span> spans = new ArrayList<>();
        for (Sent request : sent()) {
            if (request.signal == Signal.TRACES) {
                Otlp.traces(request.body).getResourceSpansList().forEach(r -> r.getScopeSpansList().forEach(s -> spans.addAll(s.getSpansList())));
            }
        }
        return spans;
    }

    /** The span that arrived, when there is exactly one. */
    Span onlySpan() throws Exception {
        List<Span> spans = spans();
        assertEquals(1, spans.size());
        return spans.get(0);
    }

    /** Every metric that arrived, in order. */
    List<Metric> metrics() throws Exception {
        List<Metric> metrics = new ArrayList<>();
        for (Sent request : sent()) {
            if (request.signal == Signal.METRICS) {
                Otlp.metrics(request.body).getResourceMetricsList().forEach(r -> r.getScopeMetricsList().forEach(s -> metrics.addAll(s.getMetricsList())));
            }
        }
        return metrics;
    }

    /** Every log record that arrived, in order. */
    List<LogRecord> logs() throws Exception {
        List<LogRecord> logs = new ArrayList<>();
        for (Sent request : sent()) {
            if (request.signal == Signal.LOGS) {
                Otlp.logs(request.body).getResourceLogsList().forEach(r -> r.getScopeLogsList().forEach(s -> logs.addAll(s.getLogRecordsList())));
            }
        }
        return logs;
    }

    /** The log record that arrived, when there is exactly one. */
    LogRecord onlyLog() throws Exception {
        List<LogRecord> logs = logs();
        assertEquals(1, logs.size());
        return logs.get(0);
    }

    /** The warnings and errors logged so far that contain a text. */
    List<String> warnings(String text) {
        List<String> found = new ArrayList<>();
        synchronized (log) {
            for (String line : log) {
                if ((line.startsWith("w ") || line.startsWith("e ")) && line.contains(text)) {
                    found.add(line);
                }
            }
        }
        return found;
    }

    /** Every line the module logged, each after its level. */
    List<String> log() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    @Override protected void before() {
        Logger.getLogger("io.opentelemetry").addHandler(openTelemetryLog);
        OtelLog.setSink((level, message) -> log.add(level + " " + message));
    }

    @Override protected void after() {
        Logger.getLogger("io.opentelemetry").removeHandler(openTelemetryLog);
        assertEquals("OpenTelemetry's own log goes to the device log, past the SDK's logging switch", Collections.emptyList(), openTelemetryLines);
        onSend = null;
        for (TelemetryEngine engine : engines) {
            engine.shutdown();
        }
        awaitDeliveryThreads();
        OtelLog.setSink(OtelLog.COUNTLY);
    }

    /** Waits for the threads of stopped engines, whose last lines would reach the log of the next test. */
    private static void awaitDeliveryThreads() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if ("CountlyOtel".equals(thread.getName())) {
                try {
                    thread.join(DEADLINE_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** Waits until consent was asked for a number of times more, which every run of the delivery does. */
    void awaitConsentChecks(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MS);
        int target = consentChecks.get() + count;
        while (consentChecks.get() < target) {
            assertTrue("the delivery does not run", System.nanoTime() < deadline);
            Thread.sleep(5);
        }
    }

    /** Removes the consent as the app does. */
    synchronized void removeConsent() {
        consent = false;
        consentCounts = new HostState.ConsentCounts(consentCounts.removals + 1, consentCounts.userChanges, consentCounts.removalsAtUserChange);
    }

    /** Changes the device ID without merge, which takes the consent. */
    synchronized void changeUser(String newDeviceId) {
        consentCounts = new HostState.ConsentCounts(consentCounts.removals, consentCounts.userChanges + 1, consentCounts.removals);
        consent = false;
        deviceId = newDeviceId;
    }

    @Override public synchronized HostState state() {
        HostState state = new HostState(tracking, consent, networking, deviceId, countsConsent ? consentCounts : null);
        consentChecks.incrementAndGet();
        return state;
    }

    @Override public TransportResult send(Signal signal, byte[] body) {
        synchronized (sent) {
            sent.add(new Sent(signal, body));
            sent.notifyAll();
        }
        Runnable action = onSend;
        if (action != null) {
            action.run();
        }
        synchronized (sent) {
            TransportResult scripted = answers.poll();
            return scripted != null ? scripted : new TransportResult(Kind.ACCEPTED, 0, "");
        }
    }

    @Override public long now() {
        return TimeUnit.MILLISECONDS.toNanos(nowMs);
    }

    @Override public long nanoTime() {
        return TimeUnit.MILLISECONDS.toNanos(nowMs);
    }
}
