package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.trace.data.SpanData;

/**
 * A recorded entry with the stamp of the moment it was recorded. OpenTelemetry's providers keep one resource for their
 * whole life, while the device ID in it can change.
 *
 * @param <T> {@link SpanData}, {@link LogRecordData} or {@link MetricData}
 */
final class StampedData<T> {

    @NonNull final T data;
    @NonNull final Stamp stamp;

    /**
     * @param data the entry
     * @param stamp whose entry it is
     */
    StampedData(@NonNull T data, @NonNull Stamp stamp) {
        this.data = data;
        this.stamp = stamp;
    }
}
