package ly.count.consumer;

import ly.count.android.sdk.Countly;
import ly.count.android.sdk.sessionreplay.CountlySessionReplay;

/**
 * Compile-time proof that the published Session Replay library and the SDK it brings can be used from an app.
 */
public final class Probe {
    private Probe() {
    }

    /**
     * Returns the SDK's default instance.
     */
    public static Countly sdk() {
        return Countly.sharedInstance();
    }

    /**
     * Returns the Session Replay of the SDK's default instance.
     */
    public static CountlySessionReplay replay() {
        return CountlySessionReplay.sharedInstance();
    }
}
