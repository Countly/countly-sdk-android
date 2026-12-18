package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.logs.LogRecordBuilder;
import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.metrics.DoubleCounter;
import io.opentelemetry.api.metrics.DoubleGauge;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.LogLimits;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.export.CollectionRegistration;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Records spans, metrics and logs with the OpenTelemetry SDK and queues them for {@link Delivery}. Uses nothing of the
 * Android framework itself.
 *
 * <p>Every call into OpenTelemetry names its context. Without one it would load the context storage through a
 * ServiceLoader, which reads the APK on the calling thread.
 */
final class TelemetryEngine implements Delivery.Source {

    static final String SDK_NAME = "countly-otel-android";

    /** How far apart the metrics are collected, unless the app flushes or goes to the background. */
    static final long METRIC_INTERVAL_MS = 60_000;

    /** How often the Countly SDK's state is read in a row when other threads change it meanwhile. */
    private static final int MOST_READS = 5;

    /** The most metric names of one run: each keeps memory until the process ends. */
    static final int MOST_METRICS = 1000;

    private static final Pattern METRIC_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_./-]{0,254}");

    /** Reads the device metrics into the engine. */
    interface DeviceMetricsReader {
        /**
         * Records one reading of every metric the device offers.
         *
         * @param engine receives them
         * @param hasSeenScreen false when the app is only assumed to be in the foreground
         * @return false when that assumption was wrong, so nothing was read
         */
        boolean read(@NonNull TelemetryEngine engine, boolean hasSeenScreen);
    }

    /** Where the app is. */
    private enum Place {
        BACKGROUND,
        /** In the foreground as far as Android tells, although no screen was seen to open. */
        ASSUMED_FOREGROUND,
        FOREGROUND
    }

    @Nullable private final URL endpoint;
    @Nullable private final URL server;
    @NonNull private final List<String> propagationTargets;
    @NonNull private final TelemetryHost host;
    @NonNull private final Clock clock;
    private final long metricIntervalNanos;
    @NonNull private final AttributeRules rules;
    @NonNull private final Attributes resourceAttributes;
    @NonNull private final Tracer tracer;
    /** The traces outside the sampled share, while they wait for their decision; null when every trace is kept. */
    @Nullable private final TraceHold hold;
    @NonNull private final Meter meter;
    @NonNull private final Logger logger;
    @NonNull private final CollectingReader metricReader = new CollectingReader();
    @NonNull private final SignalQueue<StampedData<SpanData>> spans;
    @NonNull private final SignalQueue<StampedData<MetricData>> metrics;
    @NonNull private final SignalQueue<StampedData<LogRecordData>> logs;
    @NonNull private final Delivery delivery;

    @Nullable private volatile DeviceMetricsReader deviceMetrics = null;
    private final AtomicReference<Place> place = new AtomicReference<>(Place.BACKGROUND);
    private volatile boolean stopped = false;
    private volatile boolean hasRecorded = false;

    private final Object stampLock = new Object();
    // guarded by stampLock
    @NonNull private ConsentPeriod period = new ConsentPeriod();
    @NonNull private Stamp stamp = new Stamp(period);
    @Nullable private HostState.ConsentCounts seenCounts = null;

    private final Object metricsLock = new Object();
    // guarded by metricsLock
    private final Map<String, Instrument> instruments = new HashMap<>();
    @Nullable private Stamp metricsStamp = null;
    private volatile boolean uncollectedMetrics = false;
    // used only on the delivery's thread
    private long lastCollectionNanos;
    private boolean missedDeviceReading = false;

    /**
     * @param config a config without a {@link CountlyOtelConfig#startProblem()}
     * @param identity "service.name", "service.version" and the SDK's own version, by attribute name
     * @param host gives consent and the device ID
     * @param transport sends the requests
     * @param clock gives the time
     * @param metricIntervalMs how far apart the metrics are collected
     */
    TelemetryEngine(@NonNull CountlyOtelConfig config, @NonNull Map<String, String> identity, @NonNull TelemetryHost host,
        @NonNull OtlpTransport transport, @NonNull Clock clock, long metricIntervalMs) {
        endpoint = CountlyOtelConfig.httpAddress(config.baseEndpoint());
        server = CountlyOtelConfig.httpAddress(config.serverURL);
        propagationTargets = new ArrayList<>(config.tracePropagationTargets);
        this.host = host;
        this.clock = clock;
        metricIntervalNanos = TimeUnit.MILLISECONDS.toNanos(metricIntervalMs);
        lastCollectionNanos = clock.nanoTime();
        rules = new AttributeRules(config.attributeCountLimit, config.attributeValueLengthLimit);

        AttributesBuilder resource = Attributes.builder();
        for (Map.Entry<String, String> entry : identity.entrySet()) {
            resource.put(entry.getKey(), entry.getValue());
        }
        resource.putAll(rules.toAttributes(config.resourceAttributes));
        if (config.serviceName != null) {
            resource.put("service.name", config.serviceName);
        }
        resource.put("telemetry.sdk.name", SDK_NAME);
        resource.put("telemetry.sdk.language", "java");
        resourceAttributes = resource.build();

        spans = new SignalQueue<>(Signal.TRACES, config.maxQueueSize, OtlpJson::traces);
        metrics = new SignalQueue<>(Signal.METRICS, config.maxQueueSize, OtlpJson::metrics);
        logs = new SignalQueue<>(Signal.LOGS, config.maxQueueSize, OtlpJson::logs);
        // a full queue has to be sent too, also when it holds less than a batch
        delivery = new Delivery(transport, this, Math.min(config.maxBatchSize, config.maxQueueSize), config.scheduledDelayMillis, spans, metrics, logs);

        int attributeCountLimit = config.attributeCountLimit;
        hold = config.sampleRate < 1 ? new TraceHold(config.keepSlowerThanMillis, clock, this::queue) : null;
        tracer = SdkTracerProvider.builder()
            .setClock(clock)
            .setIdGenerator(new RandomIds())
            .setSampler(new ShareSampler(config.sampleRate))
            .setSpanLimits(SpanLimits.builder()
                .setMaxNumberOfAttributes(attributeCountLimit)
                .setMaxNumberOfAttributesPerEvent(attributeCountLimit)
                .build())
            .build()
            .get(SDK_NAME);
        meter = SdkMeterProvider.builder()
            .setClock(clock)
            .registerMetricReader(metricReader)
            .build()
            .get(SDK_NAME);
        logger = SdkLoggerProvider.builder()
            .setClock(clock)
            .setLogLimits(() -> LogLimits.builder().setMaxNumberOfAttributes(attributeCountLimit).build())
            .addLogRecordProcessor(new QueueingLogProcessor())
            .build()
            .get(SDK_NAME);
    }

    /**
     * Tells whether a signal may be recorded now. When the consent is gone, what was recorded with it goes too.
     *
     * @return true while telemetry runs with consent
     */
    boolean isActive() {
        return activeState() != null;
    }

    /** @return the Countly SDK's state when a signal may be recorded now, else null, see {@link #isActive()} */
    private @Nullable HostState activeState() {
        HostState state = stopped ? null : currentState();
        return state != null && state.mayRecord() ? state : null;
    }

    /** @return the Countly SDK's state, after what it means for the recorded data was done, or null while it keeps changing */
    private @Nullable HostState currentState() {
        for (int tries = 0; tries < MOST_READS; tries++) {
            HostState state = host.state();
            if (follow(state)) {
                return state;
            }
        }
        return null;
    }

    /**
     * Ends the consent period when the consent ended since the last look. When the app removed the consent, what was recorded
     * with it is dropped. When a new user ended it, the earlier user still allows it, so it is kept.
     *
     * @param state the Countly SDK's state
     * @return false when another thread already followed a newer state, so that this one has to be read again
     */
    private boolean follow(@NonNull HostState state) {
        if (!state.isRunning) {
            discard();
            return true;
        }
        boolean isWithdrawn = false;
        synchronized (stampLock) {
            HostState.ConsentCounts counts = state.consentCounts;
            HostState.ConsentCounts seen = seenCounts;
            if (counts != null && seen != null) {
                if (counts.isBefore(seen)) {
                    return false;
                }
                if (counts.userChanges != seen.userChanges) {
                    isWithdrawn = endPeriod(counts.removalsAtUserChange != seen.removals);
                } else if (counts.removals != seen.removals) {
                    isWithdrawn = endPeriod(true);
                }
            }
            seenCounts = counts;
            if (!state.hasConsent && period.hasRecords()) {
                isWithdrawn |= endPeriod(true);
            }
        }
        if (isWithdrawn) {
            dropWithdrawn();
        }
        return true;
    }

    /**
     * Starts a new consent period. Called with the stamp lock.
     *
     * @param isWithdrawn true when nothing of the one before may be sent any more
     * @return true when there is something of it to drop
     */
    private boolean endPeriod(boolean isWithdrawn) {
        ConsentPeriod ended = period;
        period = new ConsentPeriod();
        stamp = new Stamp(period);
        if (isWithdrawn) {
            ended.withdraw();
        }
        return isWithdrawn && ended.hasRecords();
    }

    /** Frees what was recorded with a consent that was withdrawn. The queues would never give it out. */
    private void dropWithdrawn() {
        synchronized (metricsLock) {
            if (metricsStamp != null && metricsStamp.period.isWithdrawn()) {
                metricReader.collect();
                uncollectedMetrics = false;
            }
        }
        spans.removeWithdrawn();
        metrics.removeWithdrawn();
        logs.removeWithdrawn();
        OtelLog.d("[TelemetryEngine] dropWithdrawn, dropped what was waiting to be sent");
    }

    /**
     * @param deviceId the current device ID, or null when there is none
     * @return the stamp for something that is recorded now
     */
    private @NonNull Stamp recordingStamp(@Nullable String deviceId) {
        synchronized (stampLock) {
            hasRecorded = true;
            period.onRecord();
            return stampOf(deviceId);
        }
    }

    /**
     * Starts a span.
     *
     * @param name what the span measures
     * @param options its options, or null
     * @return the span, or one that records nothing when telemetry is off
     */
    @NonNull CountlySpan startSpan(@Nullable String name, @Nullable SpanOptions options) {
        if (name == null || name.isEmpty()) {
            OtelLog.w("[TelemetryEngine] startSpan, the name is missing, ignoring the call");
            return CountlySpan.NONE;
        }
        HostState state = activeState();
        if (state == null) {
            OtelLog.d("[TelemetryEngine] startSpan, telemetry is off or has no consent, ignoring the call");
            return CountlySpan.NONE;
        }
        ConsentPeriod startedIn = recordingStamp(state.deviceId).period;
        SpanOptions given = options == null ? new SpanOptions() : options;
        Attributes attributes = rules.toAttributes(given.attributes);
        SpanBuilder builder = tracer.spanBuilder(rules.cut(name))
            .setParent(parentOf(given))
            .setSpanKind(kindOf(given.kind))
            .setAllAttributes(attributes);
        long startMs = TimeUnit.NANOSECONDS.toMillis(clock.now());
        if (given.startTimeMs != null) {
            if (given.startTimeMs > 0) {
                startMs = given.startTimeMs;
                builder.setStartTimestamp(startMs, TimeUnit.MILLISECONDS);
            } else {
                OtelLog.w("[TelemetryEngine] startSpan, the start time [" + given.startTimeMs + "] is invalid, using the current time");
            }
        }
        return new CountlySpan(builder.startSpan(), rules, startMs, attributes, data -> ended(data, startedIn));
    }

    /**
     * Takes an ended span: one outside the sampled share waits for the decision about its trace, the others are queued.
     *
     * @param span the span
     * @param startedIn the consent period it was started in
     */
    private void ended(@NonNull SpanData span, @NonNull ConsentPeriod startedIn) {
        if (hold != null && !span.getSpanContext().isSampled()) {
            hold.add(span, startedIn);
        } else {
            queue(span, startedIn);
        }
    }

    /** Judges every trace held outside the sampled share as it stands, so that the ones that went wrong are sent too. */
    private void decideHeld() {
        if (hold != null) {
            hold.decideAll();
        }
    }

    /**
     * Queues an ended span, unless the consent it was started with has ended since.
     *
     * @param span the span
     * @param startedIn the consent period it was started in
     */
    private void queue(@NonNull SpanData span, @NonNull ConsentPeriod startedIn) {
        HostState state = activeState();
        Stamp ownStamp = state == null ? null : recordingStamp(state.deviceId);
        if (ownStamp == null || ownStamp.period != startedIn) {
            OtelLog.d("[TelemetryEngine] queue, telemetry is off or the consent ended while the span ran, dropping it");
            return;
        }
        delivery.onRecorded(spans.add(new StampedData<>(span, ownStamp)));
    }

    /**
     * Records a value of a metric.
     *
     * @param name the metric's name
     * @param value the value
     * @param options its options, or null
     */
    void recordMetric(@Nullable String name, double value, @Nullable MetricOptions options) {
        if (name == null || !METRIC_NAME.matcher(name).matches()) {
            OtelLog.w("[TelemetryEngine] recordMetric, [" + name + "] is not a metric name, ignoring the call. A name starts with a letter and has letters, digits and _ . / - after it, up to 255 characters");
            return;
        }
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            OtelLog.w("[TelemetryEngine] recordMetric, the value of [" + name + "] is not a finite number, ignoring the call");
            return;
        }
        MetricOptions given = options == null ? new MetricOptions() : options;
        String type = given.type == null ? "gauge" : given.type.toLowerCase(Locale.ROOT);
        if (!"gauge".equals(type) && !"counter".equals(type)) {
            OtelLog.w("[TelemetryEngine] recordMetric, [" + given.type + "] is not a metric type, ignoring the call");
            return;
        }
        if ("counter".equals(type) && value < 0) {
            OtelLog.w("[TelemetryEngine] recordMetric, the counter [" + name + "] cannot go down, ignoring the call");
            return;
        }
        HostState state = activeState();
        if (state == null) {
            OtelLog.d("[TelemetryEngine] recordMetric, telemetry is off or has no consent, ignoring the call");
            return;
        }
        Attributes attributes = rules.cut(rules.toAttributes(given.attributes));
        String unit = given.unit == null ? "" : given.unit;
        String description = given.description == null ? "" : rules.cut(given.description);
        String problem = record(name, type, unit, description, value, attributes, recordingStamp(state.deviceId));
        // logged without the lock, because a log listener is app code
        if (problem != null) {
            OtelLog.w("[TelemetryEngine] recordMetric, " + problem);
            return;
        }
        delivery.onRecorded(0);
    }

    /**
     * Adds a checked value to its metric.
     *
     * @return why it was ignored, or null when it was recorded
     */
    private @Nullable String record(@NonNull String name, @NonNull String type, @NonNull String unit, @NonNull String description,
        double value, @NonNull Attributes attributes, @NonNull Stamp valueStamp) {
        synchronized (metricsLock) {
            Instrument instrument = instruments.get(name);
            if (instrument == null) {
                if (instruments.size() >= MOST_METRICS) {
                    return "there are already " + MOST_METRICS + " metrics, ignoring [" + name + "]. Put what varies into an attribute";
                }
                instrument = new Instrument(meter, name, type, unit, description);
                instruments.put(name, instrument);
            }
            if (!instrument.type.equals(type) || !instrument.unit.equals(unit)) {
                return "[" + name + "] is a " + instrument.type + " in [" + instrument.unit + "], ignoring a " + type + " in [" + unit + "]";
            }
            if (uncollectedMetrics && valueStamp != metricsStamp) {
                queueMetrics();
            }
            metricsStamp = valueStamp;
            instrument.record(value, attributes);
            uncollectedMetrics = true;
            return null;
        }
    }

    /**
     * Records a log.
     *
     * @param body the text
     * @param options its options, or null
     */
    void emitLog(@Nullable String body, @Nullable LogOptions options) {
        if (body == null || body.isEmpty()) {
            OtelLog.w("[TelemetryEngine] emitLog, the body is missing, ignoring the call");
            return;
        }
        if (!isActive()) {
            OtelLog.d("[TelemetryEngine] emitLog, telemetry is off or has no consent, ignoring the call");
            return;
        }
        LogOptions given = options == null ? new LogOptions() : options;
        Severity severity = severityOf(given);
        LogRecordBuilder builder = logger.logRecordBuilder()
            .setContext(given.span == null ? Context.root() : given.span.asParent())
            .setTimestamp(clock.now(), TimeUnit.NANOSECONDS)
            .setSeverity(severity)
            .setSeverityText(severity.name())
            .setBody(AttributeRules.cut(body, AttributeRules.LONG_TEXT_LIMIT))
            .setAllAttributes(rules.toAttributes(given.attributes));
        builder.emit();
    }

    /**
     * Records a finished trace of Countly's performance monitoring as a span.
     *
     * @param type "network" for a client span, anything else for an internal one
     * @param name the trace's name
     * @param startTimeMs when it started, in milliseconds since 1970
     * @param endTimeMs when it ended, in milliseconds since 1970
     * @param traceMetrics numbers, which become attributes that start with "apm."
     * @param attributes other attributes
     */
    void reportTrace(@Nullable String type, @Nullable String name, long startTimeMs, long endTimeMs,
        @Nullable Map<String, Integer> traceMetrics, @Nullable Map<String, String> attributes) {
        if (startTimeMs <= 0 || endTimeMs < startTimeMs) {
            OtelLog.w("[TelemetryEngine] reportTrace, the times [" + startTimeMs + "] and [" + endTimeMs + "] are not a start and an end, ignoring the call");
            return;
        }
        SpanOptions options = new SpanOptions()
            .setKind("network".equals(type) ? "client" : "internal")
            .setStartTimeMs(startTimeMs)
            .addAttributes(attributes);
        if (traceMetrics != null) {
            for (Map.Entry<String, Integer> metric : traceMetrics.entrySet()) {
                options.addAttribute("apm." + metric.getKey(), metric.getValue());
            }
        }
        startSpan(name, options).end(endTimeMs);
    }

    /** Sends everything recorded so far, in the background. */
    void flush() {
        decideHeld();
        delivery.flush();
    }

    /**
     * Sends everything recorded so far and waits for it.
     *
     * @param timeoutMs how long to wait at most
     */
    void flushAndWait(long timeoutMs) {
        decideHeld();
        delivery.flushAndWait(timeoutMs, null);
    }

    /**
     * Sends everything recorded so far and waits for it, the logs first. For a process that ends with an error.
     *
     * @param timeoutMs how long to wait at most
     */
    void flushLogsFirstAndWait(long timeoutMs) {
        decideHeld();
        delivery.flushAndWait(timeoutMs, logs);
    }

    /** Sends what is left and ends telemetry. Spans that end later are not recorded. */
    void shutdown() {
        decideHeld();
        delivery.shutdown();
        stopped = true;
    }

    /**
     * Starts reading the device metrics while the app is in the foreground.
     *
     * @param reader reads them
     */
    void setDeviceMetrics(@NonNull DeviceMetricsReader reader) {
        deviceMetrics = reader;
        delivery.onRecorded(0);
    }

    /**
     * Follows the app into the foreground, where device metrics are read, and into the background, where everything is
     * sent because the process may end there.
     *
     * @param foreground true when the app has a visible screen
     */
    void setForeground(boolean foreground) {
        Place before = place.getAndSet(foreground ? Place.FOREGROUND : Place.BACKGROUND);
        if (!foreground) {
            decideHeld();
        }
        if (!foreground || before != Place.FOREGROUND) {
            delivery.flush();
        }
    }

    /** Takes the app for being in the foreground until a screen or a reading of the device metrics tells better. */
    void assumeForeground() {
        if (place.compareAndSet(Place.BACKGROUND, Place.ASSUMED_FOREGROUND)) {
            delivery.flush();
        }
    }

    /**
     * Tells whether a request of the app goes to Countly, so that it is not traced.
     *
     * @param requestHost the request's host
     * @param port its port
     * @param path its path, starting with a slash
     * @return true for the telemetry endpoint and for the Countly server's SDK endpoints
     */
    boolean isCountlyRequest(@NonNull String requestHost, int port, @NonNull String path) {
        return isUnder(endpoint, "/v1", requestHost, port, path)
            || isUnder(server, "/i", requestHost, port, path)
            || isUnder(server, "/o", requestHost, port, path);
    }

    /**
     * @param requestHost the host of a request
     * @return true when the app allowed the trace's ID to be sent to it
     */
    boolean isPropagationTarget(@NonNull String requestHost) {
        String name = requestHost.toLowerCase(Locale.ROOT);
        for (String target : propagationTargets) {
            if (name.equals(target) || name.endsWith("." + target)) {
                return true;
            }
        }
        return false;
    }

    @Override @NonNull public Delivery.Permission permission() {
        HostState state = currentState();
        if (state != null && !state.isRunning) {
            return Delivery.Permission.DROP;
        }
        if (state == null || state.deviceId == null) {
            return Delivery.Permission.WAIT;
        }
        // gives the ID that ended the temporary device ID mode to what was recorded in it
        stampOf(state.deviceId);
        return state.mayRequest ? Delivery.Permission.SEND : Delivery.Permission.WAIT;
    }

    @Override public boolean awaitsMetrics() {
        return uncollectedMetrics || (place.get() != Place.BACKGROUND && deviceMetrics != null);
    }

    @Override public void collectMetrics(boolean now) {
        if (!now && !missedDeviceReading && clock.nanoTime() - lastCollectionNanos < metricIntervalNanos) {
            return;
        }
        lastCollectionNanos = clock.nanoTime();
        readDeviceMetrics();
        synchronized (metricsLock) {
            if (uncollectedMetrics) {
                queueMetrics();
            }
        }
    }

    /** Reads the device metrics while the app is in the foreground. A reading the consent did not allow is made up for soon. */
    private void readDeviceMetrics() {
        DeviceMetricsReader reader = deviceMetrics;
        Place now = place.get();
        missedDeviceReading = reader != null && now != Place.BACKGROUND && !isActive();
        if (reader == null || now == Place.BACKGROUND || missedDeviceReading) {
            return;
        }
        try {
            if (!reader.read(this, now == Place.FOREGROUND)) {
                place.compareAndSet(Place.ASSUMED_FOREGROUND, Place.BACKGROUND);
            }
        } catch (Throwable t) {
            OtelLog.e("[TelemetryEngine] readDeviceMetrics, failed: " + t);
        }
    }

    @Override public void discard() {
        if (!hasRecorded) {
            return;
        }
        hasRecorded = false;
        synchronized (stampLock) {
            endPeriod(true);
        }
        synchronized (metricsLock) {
            metricReader.collect();
            uncollectedMetrics = false;
        }
        spans.clear();
        metrics.clear();
        logs.clear();
        OtelLog.d("[TelemetryEngine] discard, dropped what was waiting to be sent");
    }

    /** Moves the recorded metrics into their queue. Called with the metrics lock. */
    private void queueMetrics() {
        for (MetricData metric : metricReader.collect()) {
            if (!metric.isEmpty() && metricsStamp != null) {
                metrics.add(new StampedData<>(metric, metricsStamp));
            }
        }
        uncollectedMetrics = false;
    }

    /**
     * Gives the stamp for what is recorded now. The first ID after a time without one also becomes that of everything
     * recorded in between. Never call the host with the stamp lock, see {@link CountlyIdentity}.
     *
     * @param deviceId the current device ID, or null when there is none
     * @return its stamp
     */
    private @NonNull Stamp stampOf(@Nullable String deviceId) {
        synchronized (stampLock) {
            if (!stamp.isOf(deviceId)) {
                if (stamp.hasDeviceId()) {
                    stamp = new Stamp(period);
                }
                if (deviceId != null) {
                    stamp.setDeviceId(deviceId, Resource.create(resourceAttributes.toBuilder().put("device.id", deviceId).build()));
                }
            }
            return stamp;
        }
    }

    /**
     * @param options a span's options
     * @return the context of its parent, the root one when it has no valid parent
     */
    private @NonNull Context parentOf(@NonNull SpanOptions options) {
        if (options.parent != null) {
            return options.parent.asParent();
        }
        if (options.traceId == null && options.parentSpanId == null) {
            return Context.root();
        }
        String traceId = options.traceId == null ? "" : options.traceId.toLowerCase(Locale.ROOT);
        String spanId = options.parentSpanId == null ? "" : options.parentSpanId.toLowerCase(Locale.ROOT);
        if (!TraceId.isValid(traceId) || !SpanId.isValid(spanId)) {
            OtelLog.w("[TelemetryEngine] parentOf, the remote parent's IDs are invalid, starting a new trace");
            return Context.root();
        }
        return Context.root().with(Span.wrap(SpanContext.createFromRemoteParent(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault())));
    }

    /**
     * @param kind a span kind's name in any case, or null
     * @return the kind, internal when it is missing or unknown
     */
    private static @NonNull SpanKind kindOf(@Nullable String kind) {
        switch (kind == null ? "internal" : kind.toLowerCase(Locale.ROOT)) {
            case "internal":
                return SpanKind.INTERNAL;
            case "server":
                return SpanKind.SERVER;
            case "client":
                return SpanKind.CLIENT;
            case "producer":
                return SpanKind.PRODUCER;
            case "consumer":
                return SpanKind.CONSUMER;
            default:
                OtelLog.w("[TelemetryEngine] kindOf, [" + kind + "] is not a span kind, using internal");
                return SpanKind.INTERNAL;
        }
    }

    /**
     * @param options a log's options
     * @return its severity, info when it is missing or unknown
     */
    private static @NonNull Severity severityOf(@NonNull LogOptions options) {
        Integer number = options.severityNumber;
        if (number != null) {
            for (Severity severity : Severity.values()) {
                if (severity != Severity.UNDEFINED_SEVERITY_NUMBER && severity.getSeverityNumber() == number) {
                    return severity;
                }
            }
            OtelLog.w("[TelemetryEngine] severityOf, [" + number + "] is not between 1 and 24, ignoring it");
        }
        switch (options.severity == null ? "info" : options.severity.toLowerCase(Locale.ROOT)) {
            case "trace":
                return Severity.TRACE;
            case "debug":
                return Severity.DEBUG;
            case "info":
                return Severity.INFO;
            case "warn":
                return Severity.WARN;
            case "error":
                return Severity.ERROR;
            case "fatal":
                return Severity.FATAL;
            default:
                OtelLog.w("[TelemetryEngine] severityOf, [" + options.severity + "] is not a severity, using info");
                return Severity.INFO;
        }
    }

    /**
     * @param base a server's address, or null
     * @param below the start of a path on it
     * @param requestHost a request's host
     * @param port its port
     * @param path its path
     * @return true when the request goes to that path of the server, or below it
     */
    private static boolean isUnder(@Nullable URL base, @NonNull String below, @NonNull String requestHost, int port, @NonNull String path) {
        if (base == null || !CountlyOtelConfig.hostOf(base).equalsIgnoreCase(requestHost) || CountlyOtelConfig.portOf(base) != port) {
            return false;
        }
        String start = base.getPath() + below;
        return path.equals(start) || path.startsWith(start + "/");
    }

    /** A metric with the type and unit its first value gave it. */
    private static final class Instrument {

        @NonNull final String type;
        @NonNull final String unit;
        @Nullable private final DoubleCounter counter;
        @Nullable private final DoubleGauge gauge;

        /**
         * @param meter creates the OpenTelemetry instrument
         * @param name the metric's name
         * @param type "gauge" or "counter"
         * @param unit its unit, empty for none
         * @param description what it measures, empty when not given
         */
        Instrument(@NonNull Meter meter, @NonNull String name, @NonNull String type, @NonNull String unit, @NonNull String description) {
            this.type = type;
            this.unit = unit;
            boolean counts = "counter".equals(type);
            counter = counts ? meter.counterBuilder(name).ofDoubles().setUnit(unit).setDescription(description).build() : null;
            gauge = counts ? null : meter.gaugeBuilder(name).setUnit(unit).setDescription(description).build();
        }

        /**
         * @param value the reading, or the amount to add
         * @param attributes the value's attributes
         */
        void record(double value, @NonNull Attributes attributes) {
            if (counter != null) {
                counter.add(value, attributes, Context.root());
            } else if (gauge != null) {
                gauge.set(value, attributes, Context.root());
            }
        }
    }

    /** Hands out the metrics when asked, counters as the amount since the last time. */
    private static final class CollectingReader implements MetricReader {

        @NonNull private volatile CollectionRegistration registration = CollectionRegistration.noop();

        /** @return the metrics recorded since the last call */
        @NonNull Iterable<MetricData> collect() {
            return registration.collectAllMetrics();
        }

        @Override public void register(@NonNull CollectionRegistration registration) {
            this.registration = registration;
        }

        @Override public AggregationTemporality getAggregationTemporality(@NonNull InstrumentType instrumentType) {
            return AggregationTemporality.DELTA;
        }

        @Override public CompletableResultCode forceFlush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }

    /** Queues logs. */
    private final class QueueingLogProcessor implements LogRecordProcessor {

        @Override public void onEmit(@NonNull Context context, @NonNull ReadWriteLogRecord logRecord) {
            HostState state = activeState();
            if (state != null) {
                delivery.onRecorded(logs.add(new StampedData<>(logRecord.toLogRecordData(), recordingStamp(state.deviceId))));
            }
        }
    }
}
