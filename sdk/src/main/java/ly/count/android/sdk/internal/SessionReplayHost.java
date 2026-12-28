package ly.count.android.sdk.internal;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import ly.count.android.sdk.ModuleLog;
import org.json.JSONObject;

/**
 * What the SDK offers the Countly Session Replay library, the one way the library reaches the SDK. Apps use the
 * library's own API and never call this.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public interface SessionReplayHost {
    /**
     * The context of the app.
     *
     * @return the application context, or the context the SDK was given when it has none
     */
    @NonNull Context context();

    /**
     * Whether the user may be recorded now: the "session-replay" consent is given, tracking is on and the device ID
     * is not a temporary one.
     *
     * @return true when recording is allowed
     */
    boolean isRecordingAllowed();

    /**
     * Whether the "session-replay" consent is given now. Recordings, also the ones kept from an earlier run, are sent
     * only while it is.
     *
     * @return true when it is given
     */
    boolean isConsentGiven();

    /**
     * The Session Replay settings ("rec" and the keys that start with "rec_") of the SDK behavior settings in use.
     *
     * @return the settings, or null when the behavior settings have none
     */
    @Nullable JSONObject behaviorSettings();

    /**
     * The name of the view the user is on, as the app gave it.
     *
     * @return the name, or an empty string when no view was started
     */
    @NonNull String currentViewName();

    /**
     * The name the app gave the screen last, also when it is not recorded as a view. It stays on the device: screens are
     * hidden by it.
     *
     * @return the name, or an empty string when none was given
     */
    @NonNull String namedScreen();

    /**
     * How many names the app has given its screens, to tell when one is given again.
     *
     * @return the count
     */
    int namedScreenCount();

    /**
     * Records an event of the library into the event queue, outside the chain of the app's own events, while the
     * "session-replay" consent is given. A tap, "[CLY]_action", also needs the "clicks" consent.
     *
     * @param key the key of the event
     * @param segmentation the segmentation of the event
     * @param timestampMs when it happened, in milliseconds since the epoch
     */
    void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs);

    /**
     * Names the stream that is recorded in the requests the SDK creates from now on.
     *
     * @param stream the stream, or null when nothing is recorded
     */
    void setRecordingStream(@Nullable String stream);

    /**
     * The "sdk", "app_version" and "device" fields a recording carries.
     *
     * @return the fields
     */
    @NonNull JSONObject recordingInfo();

    /**
     * The URL of the server the SDK sends to.
     *
     * @return the URL, or null when there is none
     */
    @Nullable String serverUrl();

    /**
     * The app key the SDK sends with.
     *
     * @return the app key, or null when there is none
     */
    @Nullable String appKey();

    /**
     * The device ID recordings belong to.
     *
     * @return the device ID, or null while it is a temporary one
     */
    @Nullable String deviceId();

    /**
     * Whether the SDK may send to the server now.
     *
     * @return false while networking is turned off and in the offline (temporary ID) mode
     */
    boolean isNetworkingAllowed();

    /**
     * The tag the SDK puts on the sockets of its own requests, so that the traffic counts as the SDK's and StrictMode
     * reports no untagged socket.
     *
     * @return the tag for TrafficStats
     */
    int socketTag();

    /**
     * Opens a connection to the server as the SDK does for its own requests: with its TLS settings, its timeouts and
     * its custom headers. Nothing is sent yet.
     *
     * @param url where to connect
     * @return the connection
     * @throws IOException when it can not be opened
     */
    @NonNull HttpURLConnection openConnection(@NonNull URL url) throws IOException;

    /**
     * Signs the query string of a request as the SDK does its own when it was given a salt for parameter tampering
     * protection.
     *
     * @param query the url encoded query string
     * @return the query string with its checksum, or as it was given when there is no salt
     */
    @NonNull String signedQuery(@NonNull String query);

    /**
     * The folder the library keeps its files in, separate for each SDK instance.
     *
     * @return the folder; it may not exist yet
     */
    @NonNull File storageDirectory();

    /**
     * The logger of the SDK instance.
     *
     * @return the logger
     */
    @NonNull ModuleLog log();
}
