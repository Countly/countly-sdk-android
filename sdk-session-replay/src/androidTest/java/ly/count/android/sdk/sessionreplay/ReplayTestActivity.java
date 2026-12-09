package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.os.Bundle;
import android.widget.FrameLayout;

/** A screen the tests put their views on */
public class ReplayTestActivity extends Activity {
    FrameLayout content;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        content = new FrameLayout(this);
        setContentView(content);
    }
}
