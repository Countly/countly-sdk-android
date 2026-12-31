package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** A screen the tests put their views on. It hands its touches and taps to a recorder controller, as the SDK does. */
public class ReplayTestActivity extends Activity {
    FrameLayout content;
    @Nullable volatile SessionReplayController controller;
    /** For each touch, whether the controller asked for the tap it can be */
    final List<Boolean> tapsAskedFor = new CopyOnWriteArrayList<>();
    /** The view the next tap is on */
    @Nullable volatile View tapped;
    /** What comes right after a tap, before anything else on the main thread */
    volatile Runnable afterTap = () -> { };
    /** For each tap, the words the controller gave for it */
    final List<String> words = new CopyOnWriteArrayList<>();
    private boolean isAskedFor;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        content = new FrameLayout(this);
        setContentView(content);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        SessionReplayController current = controller;
        if (current != null) {
            boolean isAskedForNow = current.onTouch(event, getWindow());
            tapsAskedFor.add(isAskedForNow);
            isAskedFor = isAskedForNow && (isAskedFor || event.getActionMasked() == MotionEvent.ACTION_DOWN);
            if (isAskedFor && tapped != null && event.getActionMasked() == MotionEvent.ACTION_UP) {
                Map<String, Object> segmentation = new HashMap<>();
                segmentation.put("type", "click");
                segmentation.put("sel", tapped.getClass().getSimpleName());
                words.add(current.onTap(tapped, segmentation, System.currentTimeMillis()));
                afterTap.run();
            }
        }
        return super.dispatchTouchEvent(event);
    }
}
