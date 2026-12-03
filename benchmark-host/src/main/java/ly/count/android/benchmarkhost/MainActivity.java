package ly.count.android.benchmarkhost;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/**
 * The one screen of the benchmark host: a line of text, so the first frame costs as little as an app's can.
 */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("Countly benchmark host");
        setContentView(text);
    }
}
