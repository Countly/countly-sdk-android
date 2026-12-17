package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.HashMap;
import java.util.Map;

/**
 * The type each attribute of a span was last set with. OpenTelemetry takes a name with another type for another attribute
 * and keeps both, while a name may be sent only once.
 */
final class LatestTypes {

    // guarded by itself
    private final Map<String, AttributeKey<?>> keys = new HashMap<>();
    private volatile boolean hasReplaced = false;

    /**
     * @param attributes attributes that are set now
     * @param rules their rules, which limit how many names are kept as they limit the span's attributes
     */
    void add(@NonNull Attributes attributes, @NonNull AttributeRules rules) {
        if (attributes.isEmpty()) {
            return;
        }
        synchronized (keys) {
            attributes.forEach((key, value) -> {
                AttributeKey<?> before = keys.get(key.getKey());
                if (before != null || keys.size() < rules.countLimit()) {
                    keys.put(key.getKey(), key);
                }
                if (before != null && !before.equals(key)) {
                    hasReplaced = true;
                }
            });
        }
    }

    /**
     * @param span an ended span
     * @return it with the latest value of each name only
     */
    @NonNull SpanData only(@NonNull SpanData span) {
        if (!hasReplaced) {
            return span;
        }
        AttributesBuilder latest = Attributes.builder();
        synchronized (keys) {
            span.getAttributes().forEach((key, value) -> {
                AttributeKey<?> last = keys.get(key.getKey());
                if (last == null || last.equals(key)) {
                    AttributeRules.putTyped(latest, key, value);
                }
            });
        }
        return new WithAttributes(span, latest.build());
    }

    /** A span with other attributes than it recorded. */
    private static final class WithAttributes extends DelegatingSpanData {

        @NonNull private final Attributes attributes;
        private final int totalCount;

        /**
         * @param span the span
         * @param attributes the attributes it has instead
         */
        WithAttributes(@NonNull SpanData span, @NonNull Attributes attributes) {
            super(span);
            this.attributes = attributes;
            totalCount = span.getTotalAttributeCount() - span.getAttributes().size() + attributes.size();
        }

        @Override public Attributes getAttributes() {
            return attributes;
        }

        @Override public int getTotalAttributeCount() {
            return totalCount;
        }
    }
}
