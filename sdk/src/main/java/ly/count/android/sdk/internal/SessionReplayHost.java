package ly.count.android.sdk.internal;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import java.io.File;
import java.util.List;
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
     * The Session Replay settings ("rec" and the keys that start with "rec_") of the SDK behavior settings in use.
     *
     * @return the settings, or null when the behavior settings have none
     */
    @Nullable JSONObject behaviorSettings();

    /**
     * When the server gave the SDK behavior settings in use, the "t" of its answer.
     *
     * @return the time in milliseconds since the epoch, or 0 when no answer is in use
     */
    long behaviorSettingsTime();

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
     * "session-replay" consent is given. A click event, "[CLY]_action", needs the "clicks" consent as well.
     *
     * @param key the key of the event
     * @param segmentation the segmentation of the event
     * @param timestampMs when it happened, in milliseconds since the epoch
     */
    void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs);

    /**
     * Records several events of one key as {@link #recordEvent(String, Map, long)} records each of them, but written together.
     *
     * @param key the key of the events
     * @param segmentations the segmentation of each event, in the order they are recorded in
     * @param timestampsMs when each of them happened, in milliseconds since the epoch
     */
    void recordEvents(@NonNull String key, @NonNull List<Map<String, Object>> segmentations, @NonNull List<Long> timestampsMs);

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
     * The app key the SDK sends with.
     *
     * @return the app key, or null when there is none
     */
    @Nullable String appKey();

    /**
     * The device ID recordings belong to, with its type.
     *
     * @return the device ID, or null while it is a temporary one
     */
    @Nullable DeviceIdentity deviceId();

    /**
     * Sends a file with some fields as a request of the SDK, and waits for the answer: not for the main thread. The
     * parameters every request has come before the fields and are made at each call.
     *
     * @param endpoint the path on the server
     * @param deviceId the device ID the request is filed under
     * @param fields the fields, in the order they are sent in
     * @param file the file
     * @return the answer, with the status 0 when none came, or null when the SDK may send nothing now: networking is turned
     * off, the offline (temporary ID) mode is on, or the SDK halted
     */
    @Nullable ServerAnswer sendFile(@NonNull String endpoint, @NonNull DeviceIdentity deviceId, @NonNull Map<String, String> fields, @NonNull RequestFile file);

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
