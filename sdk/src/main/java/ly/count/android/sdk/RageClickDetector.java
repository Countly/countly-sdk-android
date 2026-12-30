package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Groups taps that come fast on one spot into rage clicks: 4 taps in a row within a second, each at most 30 dp from the
 * first of them. The taps that follow without a longer pause or a move belong to the same rage click.
 */
final class RageClickDetector {
    static final int RAGE_TAPS = 4;
    static final long RAGE_MS = 1000;
    static final float RAGE_DP = 30f;

    /** A tap, with where and when it happened */
    static final class Tap {
        final long timeMs;
        final long timestampMs;
        final float x;
        final float y;
        final String viewName;
        final String viewId;
        final String element;
        /** The words Session Replay shows on the element, or null when it shows none or did not ask for the tap */
        @Nullable String words;

        /**
         * @param timeMs when it happened, on the clock of touch events, which a change of the device clock does not move
         * @param timestampMs when it happened, in milliseconds since the epoch
         * @param x where across the window, in dp
         * @param y where down the window, in dp
         * @param viewName the view the user was on, or an empty string
         * @param viewId the ID of the user's stay on that view, or an empty string
         * @param element the name of the tapped element
         */
        Tap(long timeMs, long timestampMs, float x, float y, @NonNull String viewName, @NonNull String viewId, @NonNull String element) {
            this.timeMs = timeMs;
            this.timestampMs = timestampMs;
            this.x = x;
            this.y = y;
            this.viewName = viewName;
            this.viewId = viewId;
            this.element = element;
        }
    }

    //the times of the last taps in the row, the oldest first
    private final long[] lastTimes = new long[RAGE_TAPS];
    private int tapCount;
    @Nullable private Tap first;
    private boolean found;

    /**
     * Adds a tap to the row it continues, or starts a new row with it
     *
     * @param tap the tap
     * @return the first tap of the row when this tap makes the row a rage click, which happens once, or null
     */
    @Nullable Tap add(@NonNull Tap tap) {
        Tap start = first;
        if (start == null || tap.timeMs - lastTimes[RAGE_TAPS - 1] > RAGE_MS || Math.hypot(tap.x - start.x, tap.y - start.y) > RAGE_DP) {
            start = tap;
            first = tap;
            tapCount = 0;
            found = false;
        }

        System.arraycopy(lastTimes, 1, lastTimes, 0, RAGE_TAPS - 1);
        lastTimes[RAGE_TAPS - 1] = tap.timeMs;
        tapCount++;

        if (found || tapCount < RAGE_TAPS || tap.timeMs - lastTimes[0] > RAGE_MS) {
            return null;
        }
        found = true;
        return start;
    }

    /** Forgets the taps, so that the next one starts a new row */
    void reset() {
        first = null;
    }
}
