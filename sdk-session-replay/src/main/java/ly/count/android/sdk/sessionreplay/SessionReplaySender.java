package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Hands the chunks of recordings to the uploader. What a chunk is sent with is read on the main thread; the chunk is
 * packed, measured and compressed on the pack thread.
 */
final class SessionReplaySender {
    private static final String PLATFORM = "android";

    private final SessionReplayHost host;
    private final SessionReplayUploader uploader;
    private final Executor packThread;
    private final String stream;
    // the app that is recorded for, and what is hidden, as each chunk is sent with
    @Nullable private JSONObject owner;

    /**
     * A sender for the recordings of one run.
     *
     * @param host the SDK the recordings are sent for
     * @param uploader where the chunks go
     * @param packThread the thread chunks are packed on
     * @param stream the stream of this run
     */
    SessionReplaySender(@NonNull SessionReplayHost host, @NonNull SessionReplayUploader uploader, @NonNull Executor packThread, @NonNull String stream) {
        this.host = host;
        this.uploader = uploader;
        this.packThread = packThread;
        this.stream = stream;
    }

    /**
     * Names the app the next chunks are recorded for, and what is hidden in them. Main thread only.
     *
     * @param appKey the app key
     * @param settings the settings in use
     */
    void follow(@Nullable String appKey, @NonNull SessionReplaySettings settings) {
        try {
            owner = new JSONObject().put("app_key", appKey != null ? appKey : "").put("privacy", settings.privacy());
        } catch (JSONException e) {
            owner = null;
        }
    }

    /**
     * Sends a triggered recording: its newest chunks up to the size limit, the oldest ones are left out. Main thread only.
     *
     * @param recording the recording
     * @param maxBytes the size limit of the recording
     * @param screen the size of the screen now
     */
    void sendTriggered(@NonNull SessionReplayRecording recording, long maxBytes, @NonNull JSONObject screen) {
        final List<SessionReplayChunk> chunks = new ArrayList<>(recording.chunks);
        final JSONObject meta = meta(recording, screen);
        if (chunks.isEmpty() || meta == null) {
            return;
        }
        final String recordingId = recording.id;
        final String deviceIdNow = host.deviceId();
        final JSONObject ownerNow = owner;
        onPackThread(new Runnable() {
            @Override public void run() {
                List<SessionReplayChunk> kept = SessionReplayChunk.newestWithin(chunks, maxBytes);
                long t0 = kept.get(0).t0;
                startOn(meta, kept.get(0));
                for (int index = 0; index < kept.size(); index++) {
                    write(kept.get(index), recordingId, meta, t0, deviceIdNow, ownerNow, index, index == kept.size() - 1);
                }
            }
        });
    }

    /**
     * Sends one chunk of a study recording. Main thread only.
     *
     * @param chunk the chunk
     * @param recording the recording it is part of
     * @param sequence its place in the recording
     * @param isFinal whether it ends the recording
     * @param screen the size of the screen now
     */
    void sendChunk(@NonNull final SessionReplayChunk chunk, @NonNull SessionReplayRecording recording, final int sequence, final boolean isFinal, @NonNull JSONObject screen) {
        final JSONObject meta = meta(recording, screen);
        if (meta != null) {
            startOn(meta, chunk);
        }
        if (meta == null) {
            host.log().w("[SessionReplayController] a recording chunk could not be packed and is dropped, sequence: [" + sequence + "]");
            return;
        }
        final String recordingId = recording.id;
        final long t0 = recording.t0;
        final String deviceIdNow = host.deviceId();
        final JSONObject ownerNow = owner;
        onPackThread(new Runnable() {
            @Override public void run() {
                write(chunk, recordingId, meta, t0, deviceIdNow, ownerNow, sequence, isFinal);
            }
        });
    }

    /**
     * Names the screen a chunk starts with as the screen of what is sent, so that a recording made while the screen is
     * turned is not said to start on the screen it was sent on.
     */
    private static void startOn(@NonNull JSONObject meta, @NonNull SessionReplayChunk chunk) {
        if (chunk.screen != null) {
            try {
                meta.put("screen", chunk.screen);
            } catch (JSONException ignored) {
                // the screen at the time of sending stays
            }
        }
    }

    /** What the server is told about a recording, read on the main thread: the app, the screen and why it was made */
    @Nullable private JSONObject meta(@NonNull SessionReplayRecording recording, @NonNull JSONObject screen) {
        try {
            JSONObject meta = new JSONObject();
            JSONObject info = host.recordingInfo();
            Iterator<String> names = info.keys();
            while (names.hasNext()) {
                String name = names.next();
                meta.put(name, info.get(name));
            }
            meta.put("kind", recording.kind);
            meta.put("format", SessionReplayRecorder.FORMAT);
            meta.put("recorder", SessionReplayChunk.recorderInfo());
            meta.put("platform", PLATFORM);
            meta.put("screen", screen);
            if (recording.studyId != null) {
                meta.put("study", recording.studyId);
            }
            if (recording.trigger != null) {
                meta.put("trigger", recording.trigger);
            }
            return meta;
        } catch (JSONException e) {
            return null;
        }
    }

    /** Packs a chunk into its envelope and hands it to the uploader. Pack thread only. */
    private void write(@NonNull SessionReplayChunk chunk, @NonNull String recordingId, @NonNull JSONObject meta, long t0, @Nullable String deviceIdNow, @Nullable JSONObject ownerNow, int sequence, boolean isFinal) {
        byte[] packed = chunk.envelope(recordingId, stream, sequence);
        String metaText;
        try {
            metaText = meta.put("t0", t0).toString();
        } catch (JSONException e) {
            packed = new byte[0];
            metaText = "";
        }
        if (packed.length == 0) {
            host.log().w("[SessionReplayController] a recording chunk could not be packed and is dropped, sequence: [" + sequence + "]");
            return;
        }
        String recordedDeviceId = chunk.deviceId != null ? chunk.deviceId : deviceIdNow;
        uploader.addChunk(packed, recordedDeviceId, recordingId, stream, sequence, isFinal, chunk.t0, chunk.t1, metaText, ownerNow);
    }

    /** Runs work on the pack thread, unless recording was shut down */
    private void onPackThread(@NonNull Runnable work) {
        try {
            packThread.execute(work);
        } catch (RuntimeException ignored) {
            // recording was shut down
        }
    }
}
