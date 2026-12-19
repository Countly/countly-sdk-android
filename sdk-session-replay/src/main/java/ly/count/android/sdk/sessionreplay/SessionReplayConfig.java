package ly.count.android.sdk.sessionreplay;

/**
 * How Session Replay records, given to {@link CountlySessionReplay#enable(ly.count.android.sdk.CountlyConfig, SessionReplayConfig)}.
 * What is recorded and when is decided by the SDK behavior settings on the server.
 */
public class SessionReplayConfig {
    boolean textMaskingEnabled = false;

    /**
     * Hides every text in recordings. The place and the length of a text are still recorded.
     *
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig enableTextMasking() {
        this.textMaskingEnabled = true;
        return this;
    }
}
