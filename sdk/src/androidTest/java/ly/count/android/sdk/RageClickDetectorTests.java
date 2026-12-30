package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The rule of a rage click: 4 taps in a row within a second, each at most 30 dp from the first of them, once for the row.
 */
@RunWith(AndroidJUnit4.class)
public class RageClickDetectorTests {
    private final RageClickDetector detector = new RageClickDetector();

    /** Adds a tap at a time and a place across the screen */
    @Nullable private RageClickDetector.Tap tap(long timeMs, float x) {
        return detector.add(new RageClickDetector.Tap(timeMs, 5000 + timeMs, x, 0, "view", "stay", "element at " + timeMs));
    }

    /** Checks that a row of taps on one spot at the given times is no rage click */
    private void assertNone(@NonNull long... timesMs) {
        detector.reset();
        for (long time : timesMs) {
            Assert.assertNull("a tap at " + time, tap(time, 0));
        }
    }

    /**
     * The fourth tap within a second gives the first tap, with its time and place. More taps in the same row give nothing,
     * and taps after a longer pause are another rage click
     */
    @Test
    public void fourTapsWithinASecondGiveTheFirstOnce() {
        Assert.assertNull(tap(0, 0));
        Assert.assertNull(tap(300, 30));
        Assert.assertNull(tap(600, -30));
        RageClickDetector.Tap first = tap(1000, 5);
        Assert.assertNotNull(first);
        Assert.assertEquals(5000, first.timestampMs);
        Assert.assertEquals(0f, first.x, 0f);
        Assert.assertEquals("view", first.viewName);
        Assert.assertEquals("stay", first.viewId);
        Assert.assertEquals("element at 0", first.element);

        Assert.assertNull(tap(1100, 0));
        Assert.assertNull(tap(2100, 0));
        Assert.assertNull(tap(2200, 0));
        Assert.assertNull(tap(2300, 0));
        Assert.assertNull(tap(2400, 0));

        Assert.assertNull(tap(3401, 0));
        Assert.assertNull(tap(3402, 0));
        Assert.assertNull(tap(3403, 0));
        first = tap(3404, 0);
        Assert.assertNotNull(first);
        Assert.assertEquals(8401, first.timestampMs);
    }

    /** Three taps, or four that take a millisecond more than a second, are none */
    @Test
    public void slowOrFewTapsAreNone() {
        assertNone(0, 100, 200);
        assertNone(0, 333, 667, 1001);
        assertNone(0, 900, 1800, 2700, 3600);
    }

    /** A slow start does not matter once four taps in a row are fast enough, and the row still starts with its first tap */
    @Test
    public void theLastFourTapsCount() {
        assertNone(0, 900);
        Assert.assertNull(tap(1100, 0));
        Assert.assertNull(tap(1300, 0));
        RageClickDetector.Tap first = tap(1500, 0);
        Assert.assertNotNull(first);
        Assert.assertEquals(5000, first.timestampMs);
    }

    /** A tap more than 30 dp from the first one starts a new row, also when it is near the one before it */
    @Test
    public void tapsThatWanderAreNone() {
        Assert.assertNull(tap(0, 0));
        Assert.assertNull(tap(100, 16));
        Assert.assertNull(tap(200, 31));
        Assert.assertNull(tap(300, 31));
        Assert.assertNull(tap(400, 31));
        RageClickDetector.Tap first = tap(500, 31);
        Assert.assertNotNull(first);
        Assert.assertEquals(31f, first.x, 0f);
    }

    /** After a reset the taps before it do not count */
    @Test
    public void resetForgetsTheTaps() {
        assertNone(0, 100, 200);
        assertNone(300);
    }
}
