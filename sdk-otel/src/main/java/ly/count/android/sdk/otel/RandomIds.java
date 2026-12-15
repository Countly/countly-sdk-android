package ly.count.android.sdk.otel;

import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.sdk.trace.IdGenerator;
import java.security.SecureRandom;

/** Makes trace and span IDs from the platform's secure random source, so that devices do not repeat each other's. */
final class RandomIds implements IdGenerator {

    private final SecureRandom random = new SecureRandom();

    @Override public String generateSpanId() {
        long id;
        do {
            id = random.nextLong();
        } while (id == 0);
        return SpanId.fromLong(id);
    }

    @Override public String generateTraceId() {
        long high = random.nextLong();
        long low;
        do {
            low = random.nextLong();
        } while (low == 0);
        return TraceId.fromLongs(high, low);
    }
}
