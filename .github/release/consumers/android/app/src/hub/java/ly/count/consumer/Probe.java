package ly.count.consumer;

import ly.count.android.sdk.hub.CountlyHubService;
import ly.count.android.sdk.hub.HubAllowedApp;
import ly.count.android.sdk.hub.HubConfig;

/**
 * Compile-time proof that the published hub library can be used from the app that runs the hub.
 */
public final class Probe extends CountlyHubService {
    /**
     * Returns the configuration of a hub that relays the requests of one app.
     */
    @Override
    protected HubConfig onCreateHubConfig() {
        return new HubConfig("https://countly.example.com").allowApp(new HubAllowedApp("com.example.app", "APP_KEY"));
    }
}
