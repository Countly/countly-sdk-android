package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/** Options of {@link CountlyOtel#emitLog(String, LogOptions)}. */
public class LogOptions {

    @Nullable String severity = null;
    @Nullable Integer severityNumber = null;
    @Nullable CountlySpan span = null;
    final Map<String, Object> attributes = new HashMap<>();

    /**
     * Sets how serious the log is. The default is "info".
     *
     * @param severity "trace", "debug", "info", "warn", "error" or "fatal"
     * @return these options
     */
    public LogOptions setSeverity(@NonNull String severity) {
        this.severity = severity;
        return this;
    }

    /**
     * Sets the severity as an OpenTelemetry number, for the steps between the named ones. It wins over the name's number.
     *
     * @param severityNumber a value from 1 (trace) to 24 (the highest fatal)
     * @return these options
     */
    public LogOptions setSeverityNumber(int severityNumber) {
        this.severityNumber = severityNumber;
        return this;
    }

    /**
     * Ties the log to a span, so that it is listed with the span's trace.
     *
     * @param span the span, or null for none
     * @return these options
     */
    public LogOptions setSpan(@Nullable CountlySpan span) {
        this.span = span;
        return this;
    }

    /**
     * Adds an attribute.
     *
     * @param key the attribute's name
     * @param value a text, a number, a boolean, or a list or an array of those
     * @return these options
     */
    public LogOptions addAttribute(@NonNull String key, @NonNull Object value) {
        attributes.put(key, value);
        return this;
    }

    /**
     * Adds attributes.
     *
     * @param attributes values by name, each as in {@link #addAttribute(String, Object)}
     * @return these options
     */
    public LogOptions addAttributes(@Nullable Map<String, ?> attributes) {
        if (attributes != null) {
            this.attributes.putAll(attributes);
        }
        return this;
    }
}
