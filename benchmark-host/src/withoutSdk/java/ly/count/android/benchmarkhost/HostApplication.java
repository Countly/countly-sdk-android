package ly.count.android.benchmarkhost;

import android.app.Application;

/**
 * The same app without the SDK: the baseline the withSdk flavor is compared with.
 */
public class HostApplication extends Application {

    /**
     * Does nothing: without the SDK there is no request queue to fill.
     *
     * @param count ignored
     */
    void prefill(int count) {
    }
}
