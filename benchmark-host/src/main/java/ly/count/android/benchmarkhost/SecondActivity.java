package ly.count.android.benchmarkhost;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/**
 * A second screen to move to and back, so the macro benchmarks can watch frames while the SDK tracks views.
 */
public class SecondActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("Second screen");
        setContentView(text);
    }
}
