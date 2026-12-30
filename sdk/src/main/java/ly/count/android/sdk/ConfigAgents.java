package ly.count.android.sdk;

/**
 * Settings for telling the server when software or an AI agent drives the app. The SDK reports what it can see on the
 * device in the "_agent" metric, and the server decides the traffic type. The SDK behavior settings "ags", "iga" and
 * "agb" override these when the server sends them.
 */
public class ConfigAgents {
    boolean agentSignalsEnabled = true;
    boolean ignoreAgentsEnabled = false;
    boolean agentBehaviorEnabled = false;

    /**
     * Turns the "_agent" metric on or off. While it is on, requests carry what the SDK found: "th" on a test device
     * (Firebase Test Lab, Test Harness Mode, the monkey), "ij" for touches that software injected (see
     * {@link #setAgentBehavior(boolean)}) and the app's own verdict given with "setAgent". It is on by default.
     *
     * @param enabled false to send no "_agent" metric
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigAgents setAgentSignals(boolean enabled) {
        agentSignalsEnabled = enabled;
        return this;
    }

    /**
     * Makes the SDK queue and send nothing while the app is driven by software or an AI agent, as far as the SDK can
     * tell: on a test device, after a touch that software injected, or once the app gave its own verdict with
     * "setAgent". What keeps the server's records right still goes out: a change or merge of the device ID, a consent
     * change, the removal of the location, and the duration and end of a session that started before, as well as the SDK behavior settings fetch.
     * Requests queued before are still sent, and events and user properties go out or are dropped by the state in which
     * they were recorded. Off by default.
     *
     * @param enabled true to send nothing from such use
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigAgents setIgnoreAgents(boolean enabled) {
        ignoreAgentsEnabled = enabled;
        return this;
    }

    /**
     * Makes the SDK watch the touches of the app's activities, on Android 12 and later, for touches that software
     * injected, such as those of test frameworks, "adb" and agents that drive the phone through it, and screen mirroring
     * tools. Such a touch adds "ij" to the "_agent" metric until the app goes to the background. Touches from the
     * screen, a stylus, a mouse and accessibility services are never counted. Only the activities' own windows are
     * watched: dialogs, popups and bottom sheets have windows of their own, so touches on them add nothing. It needs
     * the "clicks" and "sessions" consents, and "ij" goes out only while the "_agent" metric is on. Off by default.
     *
     * @param enabled true to watch the touches
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigAgents setAgentBehavior(boolean enabled) {
        agentBehaviorEnabled = enabled;
        return this;
    }
}
