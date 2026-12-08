package ly.count.android.sdk;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * What Session Replay needs from the SDK around it. The recorder, the controller and the uploader reach the SDK only
 * through this interface.
 */
interface SessionReplayHost {
    /** Whether the user may be recorded now: consent is given, tracking is on and the device ID is a real one */
    boolean isRecordingAllowed();

    /** The SDK behavior settings the server sent, or null when there are none */
    @Nullable JSONObject behaviorSettings();

    /** The root views of the app's windows that are shown now, lowest first */
    @NonNull List<View> windowRoots();

    /** The name of the view the user is on */
    @NonNull String currentViewName();

    /** Records an event of the SDK itself at the given time */
    void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs);

    /** Called with the stream that is recorded, and with null when recording stops */
    void onStreamChanged(@Nullable String stream);

    /** "sdk", "app_version" and "device" as a recording carries them */
    @NonNull JSONObject recordingInfo();

    @Nullable String serverUrl();

    @Nullable String appKey();

    /** The device ID recordings belong to, or null while it is a temporary one */
    @Nullable String deviceId();

    boolean isNetworkingAllowed();

    /** Opens a connection to the server as the SDK does for its own requests */
    @NonNull HttpURLConnection openConnection(@NonNull URL url) throws IOException;

    void logDebug(@NonNull String message);

    void logWarning(@NonNull String message);
}
