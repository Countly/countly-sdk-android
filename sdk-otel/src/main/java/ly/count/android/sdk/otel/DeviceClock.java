package ly.count.android.sdk.otel;

import android.os.SystemClock;
import io.opentelemetry.sdk.common.Clock;
import java.util.concurrent.TimeUnit;

/** The device's time, with durations that go on while the device sleeps. The Java runtime's own stop then. */
final class DeviceClock implements Clock {

    @Override public long now() {
        return TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis());
    }

    @Override public long nanoTime() {
        return SystemClock.elapsedRealtimeNanos();
    }
}
