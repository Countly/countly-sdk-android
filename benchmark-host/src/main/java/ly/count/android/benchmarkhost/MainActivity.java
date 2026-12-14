package ly.count.android.benchmarkhost;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/**
 * The first screen of the benchmark host: a line of text, so the first frame costs as little as an app's can. Started
 * with the extra {@value #EXTRA_PREFILL}, it first fills the SDK's request queue with that many requests.
 */
public class MainActivity extends Activity {

    static final String EXTRA_PREFILL = "prefill";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int prefill = getIntent().getIntExtra(EXTRA_PREFILL, 0);
        if (prefill > 0) {
            ((HostApplication) getApplication()).prefill(prefill);
        }
        TextView text = new TextView(this);
        text.setText("Countly benchmark host");
        setContentView(text);
    }
}
