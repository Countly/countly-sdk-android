package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.SpanData;

/**
 * A recorded entry with the resource of the moment it was recorded. OpenTelemetry's providers keep one resource for their
 * whole life, while the device ID in it can change.
 *
 * @param <T> {@link SpanData}, {@link LogRecordData} or {@link MetricData}
 */
final class StampedData<T> {

    @NonNull final T data;
    @NonNull final Resource resource;

    /**
     * @param data the entry
     * @param resource the resource it belongs to
     */
    StampedData(@NonNull T data, @NonNull Resource resource) {
        this.data = data;
        this.resource = resource;
    }
}
