package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.internal.SessionReplayHost;

/** A tap or a rage click on what is recorded. It stays with its chunk until a recording wants it. Main thread only. */
final class SessionReplayClick {
    static final String EVENT_KEY = "[CLY]_action";
    /** A chunk holds at most this many */
    static final int MOST_IN_CHUNK = 50;

    private final Map<String, Object> segmentation;
    private final long timestamp;
    // a rage click is kept at its last tap, and has the time of its first one
    private final long keptAt = System.currentTimeMillis();
    // recorded, or dropped with what the chunk shows
    private boolean isDone;

    /**
     * A click that is not recorded yet. Its event says that the recorder found it, and not the app.
     *
     * @param segmentation where it was and on what
     * @param timestamp when, in milliseconds
     */
    SessionReplayClick(@NonNull Map<String, Object> segmentation, long timestamp) {
        segmentation.put("source", "session-replay");
        this.segmentation = segmentation;
        this.timestamp = timestamp;
    }

    /** Records clicks as events, all at once, but for those that are recorded already or were dropped */
    static void record(@NonNull List<SessionReplayClick> clicks, @NonNull SessionReplayHost host) {
        List<Map<String, Object>> segmentations = new ArrayList<>();
        List<Long> timestamps = new ArrayList<>();
        for (SessionReplayClick click : clicks) {
            if (!click.isDone) {
                click.isDone = true;
                segmentations.add(click.segmentation);
                timestamps.add(click.timestamp);
            }
        }
        if (!segmentations.isEmpty()) {
            host.recordEvents(EVENT_KEY, segmentations, timestamps);
        }
    }

    /** Drops the clicks kept since a time, in milliseconds, with the frames of their chunk */
    static void dropSince(@NonNull List<SessionReplayClick> clicks, long since) {
        for (SessionReplayClick click : clicks) {
            click.isDone |= click.keptAt > since;
        }
    }
}
