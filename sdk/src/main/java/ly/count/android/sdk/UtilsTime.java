package ly.count.android.sdk;

import android.os.SystemClock;
import java.util.Calendar;

public class UtilsTime {
    protected static int ONE_SECOND_IN_MS = 1000;

    public static class Instant {
        public final long timestampMs;
        public final int hour;
        public final int dow; //0-Sunday, 1-Monday, 2-Tuesday, 3-Wednesday, 4-Thursday, 5-Friday, 6-Saturday

        protected Instant(long timestampInMillis, int hour, int dow) {
            assert timestampInMillis >= 0L;
            assert hour >= 0 && hour <= 23;
            assert dow >= 0 && dow <= 6;

            this.timestampMs = timestampInMillis;
            this.hour = hour;
            this.dow = dow;
        }

        public static Instant get(long timestampInMillis) {
            assert timestampInMillis >= 0L;

            if (timestampInMillis < 0L) {
                //todo remove exception
                throw new IllegalArgumentException("timestampInMillis must be greater than or equal to zero");
            }
            Calendar calendar = Calendar.getInstance();
            calendar.setTimeInMillis(timestampInMillis);
            final int hour = calendar.get(Calendar.HOUR_OF_DAY);
            // Calendar days are 1-based, Countly days are 0-based
            final int dow = calendar.get(Calendar.DAY_OF_WEEK) - 1;
            return new Instant(timestampInMillis, hour, dow);
        }
    }

    /**
     * Get's a instant for the current moment
     *
     * @return
     */
    public static synchronized Instant getCurrentInstant() {
        long timestamp = currentTimestampMs();
        return Instant.get(timestamp);
    }

    /**
     * Get current timestamp in milliseconds
     *
     * @return
     */
    public static synchronized long currentTimestampMs() {
        return timeGenerator.uniqueTimestamp();
    }

    public static synchronized long getNanoTime() {
        return System.nanoTime();
    }

    /**
     * Milliseconds since boot, including deep sleep, on a clock that a change of the device clock
     * does not move. Only the difference between two values is meaningful, so durations are measured
     * with it while timestamps stay on {@link #currentTimestampMs()}.
     *
     * @return monotonic time in milliseconds
     */
    static long monotonicTimeMs() {
        return SystemClock.elapsedRealtime();
    }

    /**
     * Whole seconds of {@link #monotonicTimeMs()}, for durations reported in seconds.
     *
     * @return monotonic time in seconds
     */
    static long monotonicTimeSeconds() {
        return monotonicTimeMs() / 1000L;
    }

    /**
     * Utility method to return a current timestamp in seconds.
     */
    public static int currentTimestampSeconds() {
        return (int) (System.currentTimeMillis() / 1000L);
    }

    /**
     * Gives every caller its own millisecond, in the order of the calls. Many calls within one millisecond run ahead of
     * the clock by a millisecond each, until the clock passes them.
     */
    static class TimeUniquesEnsurer {
        //a clock that moves back by more than this was set back, by less it was only corrected
        static final long CLOCK_SET_BACK_MS = 1000;

        private long lastClockMs = 0;
        private long lastUniqueMs = 0;
        static final long addition = 0;

        long currentTimeMillis() {
            return System.currentTimeMillis() + addition;
        }

        synchronized long uniqueTimestamp() {
            long ms = currentTimeMillis();
            boolean clockWasSetBack = lastClockMs - ms > CLOCK_SET_BACK_MS;
            lastUniqueMs = clockWasSetBack ? ms : Math.max(ms, lastUniqueMs + 1);
            lastClockMs = ms;
            return lastUniqueMs;
        }
    }

    private static final TimeUniquesEnsurer timeGenerator = new TimeUniquesEnsurer();
}
