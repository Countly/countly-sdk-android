package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/** Options of {@link CountlyOtel#startSpan(String, SpanOptions)}. */
public class SpanOptions {

    @Nullable String kind = null;
    @Nullable CountlySpan parent = null;
    @Nullable String traceId = null;
    @Nullable String parentSpanId = null;
    @Nullable Long startTimeMs = null;
    final Map<String, Object> attributes = new HashMap<>();

    /**
     * Sets what the span stands for. The default is "internal".
     *
     * @param kind "internal", "server", "client", "producer" or "consumer"
     * @return these options
     */
    public SpanOptions setKind(@NonNull String kind) {
        this.kind = kind;
        return this;
    }

    /**
     * Makes the span a part of another span of this app. It wins over {@link #setRemoteParent(String, String)}.
     *
     * @param parent the span it belongs to, or null for none
     * @return these options
     */
    public SpanOptions setParent(@Nullable CountlySpan parent) {
        this.parent = parent;
        return this;
    }

    /**
     * Makes the span a part of a trace another system started.
     *
     * @param traceId the trace's ID, 32 hexadecimal characters
     * @param parentSpanId the ID of the span it belongs to, 16 hexadecimal characters
     * @return these options
     */
    public SpanOptions setRemoteParent(@NonNull String traceId, @NonNull String parentSpanId) {
        this.traceId = traceId;
        this.parentSpanId = parentSpanId;
        return this;
    }

    /**
     * Sets when the span started. The default is now.
     *
     * @param startTimeMs milliseconds since 1970
     * @return these options
     */
    public SpanOptions setStartTimeMs(long startTimeMs) {
        this.startTimeMs = startTimeMs;
        return this;
    }

    /**
     * Adds an attribute.
     *
     * @param key the attribute's name
     * @param value a text, a number, a boolean, or a list or an array of those
     * @return these options
     */
    public SpanOptions addAttribute(@NonNull String key, @NonNull Object value) {
        attributes.put(key, value);
        return this;
    }

    /**
     * Adds attributes.
     *
     * @param attributes values by name, each as in {@link #addAttribute(String, Object)}
     * @return these options
     */
    public SpanOptions addAttributes(@Nullable Map<String, ?> attributes) {
        if (attributes != null) {
            this.attributes.putAll(attributes);
        }
        return this;
    }
}
