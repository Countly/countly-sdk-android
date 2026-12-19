package ly.count.android.sdk;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * An accessibility service that taps the screen, as switch and voice access services do, for tests that check what an
 * app sees of such taps.
 */
public class AgentTapService extends AccessibilityService {
    static volatile AgentTapService running = null;

    @Override protected void onServiceConnected() {
        running = this;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override public void onInterrupt() {
    }

    @Override public void onDestroy() {
        running = null;
        super.onDestroy();
    }

    /**
     * Taps a point of the screen and waits until the gesture was dispatched
     *
     * @param x across the screen, in pixels
     * @param y down the screen, in pixels
     * @return true when the platform completed the gesture
     * @throws InterruptedException when the wait is interrupted
     */
    boolean tap(float x, float y) throws InterruptedException {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0, 50)).build();
        final CountDownLatch done = new CountDownLatch(1);
        final boolean[] completed = { false };
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gestureDescription) {
                completed[0] = true;
                done.countDown();
            }

            @Override public void onCancelled(GestureDescription gestureDescription) {
                done.countDown();
            }
        }, null);
        return dispatched && done.await(5, TimeUnit.SECONDS) && completed[0];
    }
}
