package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** The chunks kept for a trigger, and the triggered recordings that are still open. Main thread only. */
final class SessionReplayKeptChunks {
    private final List<SessionReplayChunk> kept = new ArrayList<>();
    private final List<SessionReplayRecording> triggeredRecordings = new ArrayList<>();

    /** How many chunks are kept */
    int keptCount() {
        return kept.size();
    }

    /** How many triggered recordings are open */
    int openCount() {
        return triggeredRecordings.size();
    }

    /**
     * Hands a sealed chunk to the open triggered recordings, and keeps it for a trigger to come.
     *
     * @param chunk the sealed chunk
     * @param keep whether chunks are kept for a trigger
     * @param windowSeconds how far back a triggered recording reaches
     */
    void add(@NonNull SessionReplayChunk chunk, boolean keep, long windowSeconds) {
        if (keep) {
            kept.add(chunk);
            // the chunk that reaches past the start of the window is kept whole
            long windowStart = chunk.t1 - windowSeconds * 1000;
            while (kept.size() > 1 && kept.get(1).t0 <= windowStart) {
                kept.remove(0);
            }
        }
        for (SessionReplayRecording recording : triggeredRecordings) {
            recording.chunks.add(chunk);
        }
    }

    /**
     * Opens a triggered recording with the chunks kept, which it starts with.
     *
     * @param recording the recording
     * @param now when it was triggered, in milliseconds
     */
    void open(@NonNull SessionReplayRecording recording, long now) {
        recording.t0 = kept.isEmpty() ? now : kept.get(0).t0;
        recording.chunks.addAll(kept);
        triggeredRecordings.add(recording);
    }

    /** Whether a triggered recording is still open */
    boolean isOpen(@NonNull SessionReplayRecording recording) {
        return triggeredRecordings.contains(recording);
    }

    /** Closes a triggered recording, which takes no more chunks */
    void close(@NonNull SessionReplayRecording recording) {
        triggeredRecordings.remove(recording);
    }

    /** The open triggered recordings */
    @NonNull List<SessionReplayRecording> openRecordings() {
        return new ArrayList<>(triggeredRecordings);
    }

    /** The chunks kept and those of the open recordings, each once */
    @NonNull Set<SessionReplayChunk> all() {
        Set<SessionReplayChunk> chunks = new LinkedHashSet<>(kept);
        for (SessionReplayRecording recording : triggeredRecordings) {
            chunks.addAll(recording.chunks);
        }
        return chunks;
    }

    /**
     * Drops every frame read so far, as more is hidden from now on: the chunks kept and those of the open recordings,
     * which stay open.
     *
     * @param settings the settings the open recordings are made with from now on
     */
    void dropFrames(@NonNull JSONObject settings) {
        kept.clear();
        for (SessionReplayRecording recording : triggeredRecordings) {
            recording.chunks.clear();
            recording.settings = settings;
        }
    }

    /** Lets go of the chunks kept */
    void clearKept() {
        kept.clear();
    }

    /** Lets go of the chunks kept and of every open recording */
    void clear() {
        kept.clear();
        triggeredRecordings.clear();
    }
}
