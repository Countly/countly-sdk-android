package ly.count.android.sdk;

public class ConfigSessionReplay {
    boolean sessionReplayEnabled = false;
    boolean textMaskingEnabled = false;

    /**
     * Enable Session Replay. The screens of the app are recorded as boxes, colors and text, never as pictures of the
     * screen, for a Behaviour study or when a trigger set in the SDK behavior settings fires. Typed text is never
     * recorded. Recording needs the "session_replay" consent, also when consents are not required.
     *
     * @return config session replay to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigSessionReplay enableSessionReplay() {
        this.sessionReplayEnabled = true;
        return this;
    }

    /**
     * Hide every text in recordings. The place and the length of a text are still recorded.
     *
     * @return config session replay to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigSessionReplay enableTextMasking() {
        this.textMaskingEnabled = true;
        return this;
    }
}
