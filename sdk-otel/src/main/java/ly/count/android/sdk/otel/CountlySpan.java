package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A measured piece of work, from {@link CountlyOtel#startSpan(String)}. It is sent once it has ended. A span can be used
 * from any thread, and calls after its end are ignored.
 */
public class CountlySpan {

    /** Receives a span once it has ended. */
    interface EndListener {
        /** @param span what was recorded */
        void onEnd(@NonNull SpanData span);
    }

    /** The span of a call that was ignored. It records nothing. */
    static final CountlySpan NONE = new CountlySpan();

    @Nullable private final Span span;
    @Nullable private final AttributeRules rules;
    @Nullable private final EndListener endListener;
    private final long startTimeMs;
    private final AtomicBoolean ended = new AtomicBoolean(false);
    private final LatestTypes latestTypes = new LatestTypes();

    /** Creates a span that records nothing. */
    private CountlySpan() {
        span = null;
        rules = null;
        endListener = null;
        startTimeMs = 0;
    }

    /**
     * @param span the OpenTelemetry span
     * @param rules checks the attributes
     * @param startTimeMs when the span started, in milliseconds since 1970
     * @param attributes what it was started with
     * @param endListener receives it once it has ended, unless it is left out by sampling
     */
    CountlySpan(@NonNull Span span, @NonNull AttributeRules rules, long startTimeMs, @NonNull Attributes attributes, @NonNull EndListener endListener) {
        this.span = span;
        this.rules = rules;
        this.startTimeMs = startTimeMs;
        this.endListener = endListener;
        latestTypes.add(attributes, rules);
    }

    /** @return the context of an entry that belongs to this span */
    @NonNull Context asParent() {
        return span == null ? Context.root() : Context.root().with(span);
    }

    /**
     * Sets an attribute. A second value replaces the first.
     *
     * @param key the attribute's name
     * @param value a text, a number, a boolean, or a list or an array of those
     * @return this span
     */
    @NonNull public CountlySpan setAttribute(@NonNull String key, @NonNull Object value) {
        return guarded("setAttribute", (recording, checks) -> set(recording, checks, checks.toAttributes(key, value)));
    }

    /**
     * Sets attributes.
     *
     * @param attributes values by name, each as in {@link #setAttribute(String, Object)}
     * @return this span
     */
    @NonNull public CountlySpan setAttributes(@Nullable Map<String, ?> attributes) {
        return guarded("setAttributes", (recording, checks) -> set(recording, checks, checks.toAttributes(attributes)));
    }

    /**
     * Sets checked attributes.
     *
     * @param recording the OpenTelemetry span
     * @param checks the rules they were checked with
     * @param attributes the attributes
     */
    private void set(@NonNull Span recording, @NonNull AttributeRules checks, @NonNull Attributes attributes) {
        latestTypes.add(attributes, checks);
        recording.setAllAttributes(attributes);
    }

    /**
     * Sets how the work went.
     *
     * @param code "ok" or "error"
     * @return this span
     */
    @NonNull public CountlySpan setStatus(@NonNull String code) {
        return setStatus(code, null);
    }

    /**
     * Sets how the work went. "ok" is final, so an "error" after it is ignored.
     *
     * @param code "ok" or "error"
     * @param message what went wrong, kept only with "error", or null
     * @return this span
     */
    @NonNull public CountlySpan setStatus(@NonNull String code, @Nullable String message) {
        String name = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if ("ok".equals(name)) {
            return guarded("setStatus", (recording, checks) -> recording.setStatus(StatusCode.OK));
        }
        if ("error".equals(name)) {
            return guarded("setStatus", (recording, checks) -> recording.setStatus(StatusCode.ERROR, checks.message(message)));
        }
        OtelLog.w("[CountlySpan] setStatus, [" + code + "] is not a status, ignoring the call");
        return this;
    }

    /**
     * Records that something happened now.
     *
     * @param name what happened
     * @return this span
     */
    @NonNull public CountlySpan addEvent(@NonNull String name) {
        return addEvent(name, null);
    }

    /**
     * Records that something happened now.
     *
     * @param name what happened
     * @param attributes values by name, each as in {@link #setAttribute(String, Object)}, or null
     * @return this span
     */
    @NonNull public CountlySpan addEvent(@NonNull String name, @Nullable Map<String, ?> attributes) {
        if (name == null || name.isEmpty()) {
            OtelLog.w("[CountlySpan] addEvent, the name is missing, ignoring the call");
            return this;
        }
        return guarded("addEvent", (recording, checks) -> recording.addEvent(checks.cut(name), checks.toAttributes(attributes)));
    }

    /**
     * Records that something happened at a given time.
     *
     * @param name what happened
     * @param attributes values by name, each as in {@link #setAttribute(String, Object)}, or null
     * @param timeMs when it happened, in milliseconds since 1970
     * @return this span
     */
    @NonNull public CountlySpan addEvent(@NonNull String name, @Nullable Map<String, ?> attributes, long timeMs) {
        if (timeMs <= 0) {
            OtelLog.w("[CountlySpan] addEvent, the time [" + timeMs + "] is invalid, using the current time");
            return addEvent(name, attributes);
        }
        if (name == null || name.isEmpty()) {
            OtelLog.w("[CountlySpan] addEvent, the name is missing, ignoring the call");
            return this;
        }
        return guarded("addEvent", (recording, checks) -> recording.addEvent(checks.cut(name), checks.toAttributes(attributes), timeMs, TimeUnit.MILLISECONDS));
    }

    /**
     * Records an exception as an event with its type, message and stack trace, and sets the status to "error".
     *
     * @param exception the exception
     * @return this span
     */
    @NonNull public CountlySpan recordException(@NonNull Throwable exception) {
        if (exception == null) {
            OtelLog.w("[CountlySpan] recordException, the exception is missing, ignoring the call");
            return this;
        }
        return guarded("recordException", (recording, checks) -> {
            recording.addEvent("exception", checks.toAttributes(describe(exception)));
            recording.setStatus(StatusCode.ERROR, checks.message(exception.getMessage()));
        });
    }

    /**
     * @return the value of the W3C "traceparent" header that makes another system's spans part of this trace, or an empty
     * text when the span records nothing because telemetry is off
     */
    @NonNull public String traceparent() {
        SpanContext context = context();
        return context.isValid() ? "00-" + context.getTraceId() + "-" + context.getSpanId() + "-" + context.getTraceFlags().asHex() : "";
    }

    /** @return the trace's ID, 32 hexadecimal characters, or an empty text when telemetry is off */
    @NonNull public String getTraceId() {
        SpanContext context = context();
        return context.isValid() ? context.getTraceId() : "";
    }

    /** @return the span's ID, 16 hexadecimal characters, or an empty text when telemetry is off */
    @NonNull public String getSpanId() {
        SpanContext context = context();
        return context.isValid() ? context.getSpanId() : "";
    }

    /** Ends the span now. */
    public void end() {
        end(Span::end);
    }

    /**
     * Ends the span at a given time. A time before the start is ignored, and the span ends now.
     *
     * @param endTimeMs when the work ended, in milliseconds since 1970
     */
    public void end(long endTimeMs) {
        if (span != null && endTimeMs < startTimeMs) {
            OtelLog.w("[CountlySpan] end, the time [" + endTimeMs + "] is before the start, using the current time");
            end();
            return;
        }
        end(recording -> recording.end(endTimeMs, TimeUnit.MILLISECONDS));
    }

    /** Ends an OpenTelemetry span. */
    private interface Ending {
        /** @param recording the span */
        void end(@NonNull Span recording);
    }

    /**
     * Ends the span once and hands it on.
     *
     * @param ending ends it
     */
    private void end(@NonNull Ending ending) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        guarded("end", (recording, checks) -> {
            ending.end(recording);
            if (recording instanceof ReadableSpan && endListener != null) {
                endListener.onEnd(latestTypes.only(((ReadableSpan) recording).toSpanData()));
            }
        });
    }

    /**
     * @param exception an exception
     * @return its type, message and stack trace as attributes
     */
    @NonNull static Map<String, Object> describe(@NonNull Throwable exception) {
        StringWriter stackTrace = new StringWriter();
        exception.printStackTrace(new PrintWriter(stackTrace, true));
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("exception.type", exception.getClass().getName());
        if (exception.getMessage() != null) {
            description.put("exception.message", exception.getMessage());
        }
        description.put("exception.stacktrace", stackTrace.toString());
        return description;
    }

    /** @return the span's IDs, invalid ones when it records nothing */
    private @NonNull SpanContext context() {
        return span == null ? SpanContext.getInvalid() : span.getSpanContext();
    }

    /** A change to a span. */
    private interface Change {
        /**
         * @param recording the OpenTelemetry span
         * @param checks checks the attributes
         */
        void apply(@NonNull Span recording, @NonNull AttributeRules checks);
    }

    /**
     * Applies a change unless the span records nothing. No failure reaches the app.
     *
     * @param call the public call, for the log
     * @param change the change
     * @return this span
     */
    private @NonNull CountlySpan guarded(@NonNull String call, @NonNull Change change) {
        if (span == null || rules == null) {
            return this;
        }
        try {
            change.apply(span, rules);
        } catch (Throwable t) {
            OtelLog.e("[CountlySpan] " + call + ", failed: " + t);
        }
        return this;
    }
}
