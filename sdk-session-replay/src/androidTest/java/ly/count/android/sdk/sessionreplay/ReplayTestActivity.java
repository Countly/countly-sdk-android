package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A screen the tests put their views on. It hands its touches to a recorder controller, as the SDK does. */
public class ReplayTestActivity extends Activity {
    FrameLayout content;
    @Nullable volatile SessionReplayController controller;
    /** For each touch, whether the controller asked for rage clicks */
    final List<Boolean> rageClicksAskedFor = new CopyOnWriteArrayList<>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        content = new FrameLayout(this);
        setContentView(content);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        SessionReplayController current = controller;
        if (current != null) {
            rageClicksAskedFor.add(current.onTouch(event, getWindow()));
        }
        return super.dispatchTouchEvent(event);
    }
}
