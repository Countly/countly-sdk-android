package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONException;
import org.json.JSONObject;

/** A recording the server gets: the chunks of a trigger, sent once, or those of a study, sent as they are sealed */
final class SessionReplayRecording {
    static final String KIND_TRIGGERED = "triggered";
    static final String KIND_STUDY = "study";

    private static final long STUDY_SECONDS_DEFAULT = 300;
    private static final long STUDY_SECONDS_MIN = 60;
    private static final long STUDY_SECONDS_MAX = 4 * 60 * 60;
    private static final int MAX_TRIGGER_KEY_LENGTH = 256;

    String id;
    String stream;
    String kind;
    @Nullable String studyId;
    @Nullable JSONObject studyAnswer;
    long studyMaxDurationSeconds;
    long studyIdleSeconds;
    @Nullable JSONObject trigger;
    /** The settings it is made with, as {@link SessionReplaySettings#told(long)} says them */
    @Nullable JSONObject settings;
    long t0;
    int sequence;
    final List<SessionReplayChunk> chunks = new ArrayList<>();

    /**
     * A recording of the last seconds of the screen that a trigger asked for.
     *
     * @param id the ID of the recording
     * @param stream the stream of the user it shows
     * @param type what triggered it
     * @param key the event key or view name that triggered it, or null for none
     * @param now when it was triggered, in milliseconds
     * @return the recording
     */
    @NonNull static SessionReplayRecording triggered(@NonNull String id, @NonNull String stream, @NonNull String type, @Nullable String key, long now) {
        SessionReplayRecording recording = new SessionReplayRecording();
        recording.id = id;
        recording.stream = stream;
        recording.kind = KIND_TRIGGERED;
        try {
            JSONObject trigger = new JSONObject();
            trigger.put("type", type);
            trigger.put("ts", now);
            if (key != null && !key.isEmpty()) {
                trigger.put("key", SessionReplayTexts.cutTo(key, MAX_TRIGGER_KEY_LENGTH));
            }
            recording.trigger = trigger;
        } catch (JSONException ignored) {
            // a trigger without its details is still a trigger
            recording.trigger = new JSONObject();
        }
        recording.t0 = now;
        return recording;
    }

    /**
     * A recording of a study, with the limits the study gives.
     *
     * @param study what the server answered for the study
     * @param stream the stream of the user it shows
     * @param t0 when the recording starts, in milliseconds
     * @param host where a limit that is left out is logged
     * @return the recording
     */
    @NonNull static SessionReplayRecording study(@NonNull JSONObject study, @NonNull String stream, long t0, @NonNull SessionReplayHost host) {
        SessionReplayRecording recording = new SessionReplayRecording();
        recording.id = SessionReplayRules.randomId("r");
        recording.stream = stream;
        recording.kind = KIND_STUDY;
        recording.studyId = study.optString("id");
        recording.studyAnswer = study;
        recording.studyMaxDurationSeconds = studySeconds(study, "md", host);
        recording.studyIdleSeconds = studySeconds(study, "idle", host);
        recording.t0 = t0;
        return recording;
    }

    /** A limit of a study in seconds: the default when it is missing or outside the 60 to 14400 seconds the dashboard allows */
    private static long studySeconds(@NonNull JSONObject study, @NonNull String key, @NonNull SessionReplayHost host) {
        Object value = study.opt(key);
        if (!(value instanceof Number)) {
            return STUDY_SECONDS_DEFAULT;
        }
        long seconds = ((Number) value).longValue();
        if (seconds < STUDY_SECONDS_MIN || seconds > STUDY_SECONDS_MAX) {
            host.log().w("[SessionReplayController] the study's [" + key + "] is outside 60 to 14400 seconds and is left out, value: [" + value + "]");
            return STUDY_SECONDS_DEFAULT;
        }
        return seconds;
    }

    /**
     * Why a study recording ends with a chunk.
     *
     * @param chunk the chunk just sealed
     * @param lastActivity when the user last touched the screen, in milliseconds
     * @return why it ends, or null when it goes on
     */
    @Nullable String endingWith(@NonNull SessionReplayChunk chunk, long lastActivity) {
        if (studyAnswer != null && chunk.t1 >= studyAnswer.optLong("until")) {
            return "study ended";
        }
        if (chunk.t1 - t0 >= studyMaxDurationSeconds * 1000) {
            return "max duration";
        }
        if (chunk.t1 - lastActivity >= studyIdleSeconds * 1000) {
            return "idle";
        }
        return null;
    }

    /** Whether the study collects interactions, so that taps and rage clicks are recorded */
    boolean collectsInteractions() {
        return studyAnswer != null && studyAnswer.optBoolean("ia", false);
    }

    /** The segmentation of the event that tells the server the recording started */
    @NonNull Map<String, Object> startSegmentation() {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("rid", id);
        segmentation.put("kind", kind);
        segmentation.put("fmt", SessionReplayRecorder.FORMAT);
        segmentation.put("rec_v", SessionReplayRecorder.RECORDER_NAME + "@" + SessionReplayRecorder.RECORDER_VERSION);
        if (studyId != null) {
            segmentation.put("study", studyId);
        }
        if (trigger != null) {
            segmentation.put("trigger", trigger.optString("type"));
            if (trigger.has("key")) {
                segmentation.put("trigger_key", trigger.optString("key"));
            }
        }
        return segmentation;
    }
}
