package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.internal.SessionReplayHost;

/** A tap on what is recorded. It stays with its chunk until a recording wants it. Main thread only. */
final class SessionReplayClick {
    static final String EVENT_KEY = "[CLY]_recording_click";
    /** A chunk holds at most this many */
    static final int MOST_IN_CHUNK = 50;

    private final Map<String, Object> segmentation;
    private final long timestamp;
    // recorded, or dropped with what the chunk shows
    private boolean isDone;

    /**
     * A tap that is not recorded yet.
     *
     * @param segmentation where it was and on what
     * @param timestamp when, in milliseconds
     */
    SessionReplayClick(@NonNull Map<String, Object> segmentation, long timestamp) {
        this.segmentation = segmentation;
        this.timestamp = timestamp;
    }

    /** Records the click as an event, unless it is already or was dropped */
    void record(@NonNull SessionReplayHost host) {
        if (!isDone) {
            isDone = true;
            host.recordEvent(EVENT_KEY, segmentation, timestamp);
        }
    }

    /** Drops the clicks since a time, in milliseconds, with the frames of their chunk */
    static void dropSince(@NonNull List<SessionReplayClick> clicks, long since) {
        for (SessionReplayClick click : clicks) {
            click.isDone |= click.timestamp > since;
        }
    }
}
