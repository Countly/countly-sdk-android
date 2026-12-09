package ly.count.consumer;

import androidx.compose.ui.Modifier;
import ly.count.android.sdk.sessionreplay.CountlySessionReplay;
import ly.count.android.sdk.sessionreplay.compose.CountlySessionReplayCompose;

/**
 * Compile-time proof that the published Compose library of Session Replay, and the libraries it brings, can be used from
 * an app.
 */
public final class Probe {
    private Probe() {
    }

    /**
     * Returns the Session Replay of the SDK's default instance.
     */
    public static CountlySessionReplay replay() {
        return CountlySessionReplay.sharedInstance();
    }

    /**
     * Returns the modifier that masks a composable's texts.
     */
    public static Modifier mask() {
        return CountlySessionReplayCompose.countlyMask();
    }
}
