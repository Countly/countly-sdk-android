package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.MetricDataType;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Writes the JSON bodies of OTLP/HTTP export requests. As OTLP asks, trace and span IDs are hexadecimal text, 64-bit whole
 * numbers and nanosecond times are text, and enum values are numbers.
 *
 * <p>OpenTelemetry's own exporter is not used: from 1.62 on it shares a META-INF file with org.jspecify:jspecify, and an app
 * that has both does not build with Android Gradle Plugin 8.11 and older.
 */
final class OtlpJson {

    private static final Charset UTF_8 = StandardCharsets.UTF_8;

    private static final int DELTA = 1;
    /** Marks that the next flag tells whether the parent is in another process. */
    private static final int KNOWS_IF_PARENT_IS_REMOTE = 0x100;
    private static final int PARENT_IS_REMOTE = 0x200;

    /** Not used: every method is static. */
    private OtlpJson() {
    }

    /** Writes one entry. */
    private interface Writer<T> {
        /**
         * @param data the entry
         * @return its JSON form
         * @throws JSONException when a value has none
         */
        @NonNull JSONObject write(@NonNull T data) throws JSONException;
    }

    /**
     * @param entries spans
     * @return an ExportTraceServiceRequest
     * @throws JSONException when a value has no JSON form
     */
    @NonNull static byte[] traces(@NonNull List<StampedData<SpanData>> entries) throws JSONException {
        return request(entries, "resourceSpans", "scopeSpans", "spans", OtlpJson::span);
    }

    /**
     * @param entries gauges and counters with fractional values
     * @return an ExportMetricsServiceRequest
     * @throws JSONException when a value has no JSON form
     */
    @NonNull static byte[] metrics(@NonNull List<StampedData<MetricData>> entries) throws JSONException {
        return request(entries, "resourceMetrics", "scopeMetrics", "metrics", OtlpJson::metric);
    }

    /**
     * @param entries log records
     * @return an ExportLogsServiceRequest
     * @throws JSONException when a value has no JSON form
     */
    @NonNull static byte[] logs(@NonNull List<StampedData<LogRecordData>> entries) throws JSONException {
        return request(entries, "resourceLogs", "scopeLogs", "logRecords", OtlpJson::logRecord);
    }

    /**
     * Writes entries grouped by their resource.
     *
     * @param entries what to write
     * @param resources the name of the list of resources
     * @param scopes the name of the list of scopes in a resource
     * @param items the name of the list of entries in a scope
     * @param writer writes one entry
     * @return the request's body
     */
    private static @NonNull <T> byte[] request(@NonNull List<StampedData<T>> entries, @NonNull String resources, @NonNull String scopes,
        @NonNull String items, @NonNull Writer<T> writer) throws JSONException {
        Map<Resource, JSONArray> byResource = new LinkedHashMap<>();
        for (StampedData<T> entry : entries) {
            Resource resource = entry.stamp.resource();
            JSONArray ofResource = byResource.get(resource);
            if (ofResource == null) {
                ofResource = new JSONArray();
                byResource.put(resource, ofResource);
            }
            ofResource.put(writer.write(entry.data));
        }
        JSONArray all = new JSONArray();
        for (Map.Entry<Resource, JSONArray> ofResource : byResource.entrySet()) {
            JSONObject scope = new JSONObject()
                .put("scope", new JSONObject().put("name", TelemetryEngine.SDK_NAME))
                .put(items, ofResource.getValue());
            all.put(new JSONObject()
                .put("resource", new JSONObject().put("attributes", attributes(ofResource.getKey().getAttributes())))
                .put(scopes, new JSONArray().put(scope)));
        }
        return new JSONObject().put(resources, all).toString().getBytes(UTF_8);
    }

    /**
     * @param state a trace state
     * @return it as the W3C tracestate header writes it, empty when it has no entry
     */
    private static @NonNull String w3c(@NonNull TraceState state) {
        StringBuilder text = new StringBuilder();
        state.forEach((key, value) -> text.append(text.length() == 0 ? "" : ",").append(key).append('=').append(value));
        return text.toString();
    }

    /**
     * @param span a span
     * @return it as a Span message
     */
    private static @NonNull JSONObject span(@NonNull SpanData span) throws JSONException {
        JSONObject json = new JSONObject()
            .put("traceId", span.getTraceId())
            .put("spanId", span.getSpanId())
            .put("name", span.getName())
            .put("kind", kind(span.getKind()))
            .put("startTimeUnixNano", String.valueOf(span.getStartEpochNanos()))
            .put("endTimeUnixNano", String.valueOf(span.getEndEpochNanos()))
            .put("attributes", attributes(span.getAttributes()))
            .put("status", status(span));
        int flags = span.getSpanContext().getTraceFlags().asByte() & 0xff;
        SpanContext parent = span.getParentSpanContext();
        if (parent.isValid()) {
            json.put("parentSpanId", parent.getSpanId());
            flags |= KNOWS_IF_PARENT_IS_REMOTE | (parent.isRemote() ? PARENT_IS_REMOTE : 0);
        }
        json.put("flags", flags);
        String traceState = w3c(span.getSpanContext().getTraceState());
        if (!traceState.isEmpty()) {
            json.put("traceState", traceState);
        }
        putDropped(json, "droppedAttributesCount", span.getTotalAttributeCount() - span.getAttributes().size());
        if (!span.getEvents().isEmpty()) {
            JSONArray events = new JSONArray();
            for (EventData event : span.getEvents()) {
                JSONObject item = new JSONObject()
                    .put("timeUnixNano", String.valueOf(event.getEpochNanos()))
                    .put("name", event.getName())
                    .put("attributes", attributes(event.getAttributes()));
                putDropped(item, "droppedAttributesCount", event.getDroppedAttributesCount());
                events.put(item);
            }
            json.put("events", events);
        }
        putDropped(json, "droppedEventsCount", span.getTotalRecordedEvents() - span.getEvents().size());
        return json;
    }

    /**
     * @param span a span
     * @return its Status message
     */
    private static @NonNull JSONObject status(@NonNull SpanData span) throws JSONException {
        StatusCode code = span.getStatus().getStatusCode();
        JSONObject status = new JSONObject().put("code", code == StatusCode.OK ? 1 : code == StatusCode.ERROR ? 2 : 0);
        if (!span.getStatus().getDescription().isEmpty()) {
            status.put("message", span.getStatus().getDescription());
        }
        return status;
    }

    /**
     * @param metric a gauge or a counter
     * @return it as a Metric message
     */
    private static @NonNull JSONObject metric(@NonNull MetricData metric) throws JSONException {
        JSONObject json = new JSONObject().put("name", metric.getName());
        if (!metric.getDescription().isEmpty()) {
            json.put("description", metric.getDescription());
        }
        if (!metric.getUnit().isEmpty()) {
            json.put("unit", metric.getUnit());
        }
        if (metric.getType() == MetricDataType.DOUBLE_SUM) {
            return json.put("sum", new JSONObject()
                .put("aggregationTemporality", DELTA)
                .put("isMonotonic", metric.getDoubleSumData().isMonotonic())
                .put("dataPoints", points(metric.getName(), metric.getDoubleSumData().getPoints())));
        }
        return json.put("gauge", new JSONObject().put("dataPoints", points(metric.getName(), metric.getDoubleGaugeData().getPoints())));
    }

    /**
     * @param metric the metric's name, for the log
     * @param points its values
     * @return them as NumberDataPoint messages, without the ones that are not finite
     */
    private static @NonNull JSONArray points(@NonNull String metric, @NonNull Collection<DoublePointData> points) throws JSONException {
        JSONArray json = new JSONArray();
        for (DoublePointData point : points) {
            double value = point.getValue();
            if (Double.isInfinite(value) || Double.isNaN(value)) {
                OtelLog.w("[OtlpJson] points, the values of [" + metric + "] add up to more than a number can hold, leaving them out");
                continue;
            }
            json.put(new JSONObject()
                .put("startTimeUnixNano", String.valueOf(point.getStartEpochNanos()))
                .put("timeUnixNano", String.valueOf(point.getEpochNanos()))
                .put("asDouble", value)
                .put("attributes", attributes(point.getAttributes())));
        }
        return json;
    }

    /**
     * @param log a log record
     * @return it as a LogRecord message
     */
    private static @NonNull JSONObject logRecord(@NonNull LogRecordData log) throws JSONException {
        Value<?> body = log.getBodyValue();
        JSONObject json = new JSONObject()
            .put("timeUnixNano", String.valueOf(log.getTimestampEpochNanos()))
            .put("observedTimeUnixNano", String.valueOf(log.getObservedTimestampEpochNanos()))
            .put("severityNumber", log.getSeverity().getSeverityNumber())
            .put("severityText", log.getSeverityText())
            .put("body", new JSONObject().put("stringValue", body == null ? "" : body.asString()))
            .put("attributes", attributes(log.getAttributes()));
        putDropped(json, "droppedAttributesCount", log.getTotalAttributeCount() - log.getAttributes().size());
        SpanContext span = log.getSpanContext();
        if (span.isValid()) {
            json.put("traceId", span.getTraceId()).put("spanId", span.getSpanId()).put("flags", span.getTraceFlags().asByte() & 0xff);
        }
        return json;
    }

    /**
     * @param attributes attributes
     * @return them as KeyValue messages
     */
    private static @NonNull JSONArray attributes(@NonNull Attributes attributes) throws JSONException {
        JSONArray json = new JSONArray();
        for (Map.Entry<AttributeKey<?>, Object> entry : attributes.asMap().entrySet()) {
            json.put(new JSONObject().put("key", entry.getKey().getKey()).put("value", value(entry.getValue())));
        }
        return json;
    }

    /**
     * @param value a text, a boolean, a long, a finite double, or a list of those
     * @return it as an AnyValue
     */
    private static @NonNull JSONObject value(@NonNull Object value) throws JSONException {
        if (value instanceof Boolean) {
            return new JSONObject().put("boolValue", ((Boolean) value).booleanValue());
        }
        if (value instanceof Long) {
            return new JSONObject().put("intValue", value.toString());
        }
        if (value instanceof Double) {
            return new JSONObject().put("doubleValue", ((Double) value).doubleValue());
        }
        if (value instanceof List) {
            JSONArray values = new JSONArray();
            for (Object item : (List<?>) value) {
                values.put(value(item));
            }
            return new JSONObject().put("arrayValue", new JSONObject().put("values", values));
        }
        return new JSONObject().put("stringValue", value.toString());
    }

    /**
     * @param kind a span kind
     * @return its number in the protocol, which is not the enum's position
     */
    private static int kind(@NonNull SpanKind kind) {
        switch (kind) {
            case SERVER:
                return 2;
            case CLIENT:
                return 3;
            case PRODUCER:
                return 4;
            case CONSUMER:
                return 5;
            default:
                return 1;
        }
    }

    /**
     * Adds a count of what was dropped, unless it is 0.
     *
     * @param json receives it
     * @param name the field's name
     * @param count the count
     */
    private static void putDropped(@NonNull JSONObject json, @NonNull String name, int count) throws JSONException {
        if (count > 0) {
            json.put(name, count);
        }
    }
}
