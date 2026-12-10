package ly.count.android.sdk.sessionreplay;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SessionReplaySampledPaintTests {
    private static final int FILL = 0xFF224466;

    private ReplayHarness harness;

    @Before
    public void setUp() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        harness = new ReplayHarness();
    }

    @After
    public void tearDown() {
        if (harness != null) {
            harness.finish();
        }
    }

    /** A picture of one color, which a background says nothing about but that it is a picture */
    @NonNull private Drawable picture() {
        Bitmap bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(FILL);
        return new BitmapDrawable(harness.activity.getResources(), bitmap);
    }

    @SuppressWarnings("unchecked")
    @Nullable private String backgroundOfTheBar(@NonNull SessionReplayRecorder recorder, @NonNull View root, int width, int height) throws Exception {
        List<Object> frame = harness.onMain(() -> recorder.captureFrame(Collections.singletonList(root), true, 1000L));
        for (List<Object> node : (List<List<Object>>) frame.get(4)) {
            if (((Integer) node.get(5)) == width && ((Integer) node.get(6)) == height) {
                return ((List<String>) node.get(7)).get(0);
            }
        }
        return null;
    }

    /** A view that holds others and paints behind them in a way that can not be read gets the color it shows */
    @Test
    public void viewWithAPaintedBackground_hasTheColorItShows() throws Exception {
        final float density = harness.activity.getResources().getDisplayMetrics().density;
        final FrameLayout bar = harness.onMain(() -> {
            FrameLayout group = new FrameLayout(harness.activity);
            group.setBackground(picture());
            TextView label = new TextView(harness.activity);
            label.setText("Tab");
            group.addView(label, new FrameLayout.LayoutParams(Math.round(40 * density), Math.round(20 * density), android.view.Gravity.CENTER));
            group.setLayoutParams(new FrameLayout.LayoutParams(Math.round(200 * density), Math.round(60 * density)));
            return group;
        });
        harness.show(bar);
        final View root = harness.activity.getWindow().getDecorView();
        final SessionReplayRecorder recorder = new SessionReplayRecorder();

        // nothing says what it paints, so it is not a box of its own until its color was read
        Assert.assertNull(backgroundOfTheBar(recorder, root, 200, 60));
        ReplayHarness.waitUntil("the color of the bar", () -> {
            Thread.sleep(50);
            return "rgb(34, 68, 102)".equals(backgroundOfTheBar(recorder, root, 200, 60));
        });
    }
}
