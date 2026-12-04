package ly.count.android.sdk;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ConfigContent {

    int zoneTimerInterval = 30;
    ContentCallback globalContentCallback = null;
    Set<String> allowedIntentSchemes = new HashSet<>();
    ContentUrlHandler contentUrlHandler = null;
    boolean autoContentTriggersDisabled = false;

    /**
     * Set the interval for the automatic content update calls
     *
     * @param zoneTimerIntervalSeconds in seconds, at least 15; smaller values are ignored and the default of 30 stays
     * @return config content to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigContent setZoneTimerInterval(int zoneTimerIntervalSeconds) {
        if (zoneTimerIntervalSeconds >= 15) {
            this.zoneTimerInterval = zoneTimerIntervalSeconds;
        }
        return this;
    }

    /**
     * Listen for content updates
     *
     * @param callback to be called when content is updated
     * @return config content to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigContent setGlobalContentCallback(ContentCallback callback) {
        this.globalContentCallback = callback;
        return this;
    }

    /**
     * Set the URI schemes that content (and feedback widget) overlay links are allowed to open via
     * ACTION_VIEW. When a non-empty list is provided, only links whose scheme is in the list are
     * opened. When left empty (the default), any scheme except known-dangerous ones ("file",
     * "content", "javascript", "jar", "zip", "intent", "data") is allowed, so http(s) and deep links
     * keep working. Schemes are matched case-insensitively.
     * <p>
     * This same list also governs which schemes may load as sub-resources (images, fonts, styles)
     * inside the content and feedback web views, where "https" always loads.
     *
     * @param allowedIntentSchemes the URI schemes permitted for overlay links, for example ["https", "myapp"]
     * @return config content to chain calls
     */
    public synchronized ConfigContent setAllowedIntentSchemes(List<String> allowedIntentSchemes) {
        this.allowedIntentSchemes = Utils.normalizeSchemeSet(allowedIntentSchemes);
        return this;
    }

    /**
     * Set a handler that is called when a link is opened from the content (or feedback) web view,
     * letting the app take over instead of the SDK opening the link via an ACTION_VIEW intent. This
     * is how an app routes its own deep links (custom scheme or https) to the correct screen. The
     * handler receives the URL and returns true if it handled it; returning false (or not setting a
     * handler) makes the SDK open the URL as before.
     *
     * @param contentUrlHandler handler invoked for links opened from the content web view
     * @return config content to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigContent setContentUrlHandler(ContentUrlHandler contentUrlHandler) {
        this.contentUrlHandler = contentUrlHandler;
        return this;
    }

    /**
     * Stops the SDK from asking the server for the content triggers of the app's journeys and campaigns, and from
     * following them. By default, when the app records something that starts a journey or a campaign with content,
     * the SDK sends what it holds and asks for that content right away, instead of waiting for the content zone timer.
     * With this call, content comes only through the content zone timer and the app's own calls, and the deprecated
     * journey trigger events and views of the SDK behavior settings apply instead.
     *
     * @return config content to chain calls
     * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
     */
    public synchronized ConfigContent disableAutoContentTriggers() {
        this.autoContentTriggersDisabled = true;
        return this;
    }
}
