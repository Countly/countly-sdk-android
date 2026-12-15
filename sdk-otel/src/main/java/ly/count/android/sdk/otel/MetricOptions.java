package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/** Options of {@link CountlyOtel#recordMetric(String, double, MetricOptions)}. */
public class MetricOptions {

    @Nullable String type = null;
    @Nullable String unit = null;
    @Nullable String description = null;
    final Map<String, Object> attributes = new HashMap<>();

    /**
     * Sets how the values of the metric add up. The default is "gauge".
     *
     * @param type "gauge" for a reading, of which the last one counts, or "counter" for an amount that is added up
     * @return these options
     */
    public MetricOptions setType(@NonNull String type) {
        this.type = type;
        return this;
    }

    /**
     * Sets the unit, such as "ms" or "By". A metric keeps the type and the unit of its first value.
     *
     * @param unit the unit, or null for none
     * @return these options
     */
    public MetricOptions setUnit(@Nullable String unit) {
        this.unit = unit;
        return this;
    }

    /**
     * Sets what the metric measures. A metric keeps the description of its first value.
     *
     * @param description the description, or null for none
     * @return these options
     */
    public MetricOptions setDescription(@Nullable String description) {
        this.description = description;
        return this;
    }

    /**
     * Adds an attribute. The values of a metric are kept apart by their attributes, so use only values that repeat.
     *
     * @param key the attribute's name
     * @param value a text, a number, a boolean, or a list or an array of those
     * @return these options
     */
    public MetricOptions addAttribute(@NonNull String key, @NonNull Object value) {
        attributes.put(key, value);
        return this;
    }

    /**
     * Adds attributes.
     *
     * @param attributes values by name, each as in {@link #addAttribute(String, Object)}
     * @return these options
     */
    public MetricOptions addAttributes(@Nullable Map<String, ?> attributes) {
        if (attributes != null) {
            this.attributes.putAll(attributes);
        }
        return this;
    }
}
