package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import ly.count.android.sdk.internal.DeviceIdentity;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The chunk that is being filled: its frames and the tracks of its overlay. Main thread only. */
final class SessionReplayOpenChunk {
    long t0;
    @Nullable DeviceIdentity deviceId;
    JSONObject screen;
    List<List<Object>> frames = new ArrayList<>();
    JSONArray pointer = new JSONArray();
    final JSONArray viewport = new JSONArray();
    final JSONArray visibility = new JSONArray();
    final JSONArray location = new JSONArray();
    final List<SessionReplayClick> clicks = new ArrayList<>();
    private int screenWidth;
    private int screenHeight;
    @Nullable private String viewName;

    /**
     * Starts a chunk.
     *
     * @param now when it starts, in milliseconds
     * @param deviceId the device ID it is captured under, or null when there is none
     * @param screen the size of the screen
     * @param viewName the view the user is on
     * @return the chunk
     */
    @NonNull static SessionReplayOpenChunk begin(long now, @Nullable DeviceIdentity deviceId, @NonNull JSONObject screen, @NonNull String viewName) {
        SessionReplayOpenChunk chunk = new SessionReplayOpenChunk();
        chunk.t0 = now;
        chunk.deviceId = deviceId;
        chunk.screen = screen;
        chunk.screenWidth = screen.optInt("w");
        chunk.screenHeight = screen.optInt("h");
        chunk.viewName = viewName;
        // a chunk says where it starts, as a turn of the screen between two chunks is in neither
        addEntry(chunk.viewport, now, chunk.screenWidth, chunk.screenHeight);
        addEntry(chunk.location, now, viewName);
        return chunk;
    }

    /**
     * Notes a change of the size of the screen or of the view the user is on.
     *
     * @param now when, in milliseconds
     * @param screen the size of the screen now
     * @param currentViewName the view the user is on now
     */
    void follow(long now, @NonNull JSONObject screen, @NonNull String currentViewName) {
        if (screen.optInt("w") != screenWidth || screen.optInt("h") != screenHeight) {
            screenWidth = screen.optInt("w");
            screenHeight = screen.optInt("h");
            addEntry(viewport, now, screenWidth, screenHeight);
        }
        if (!currentViewName.equals(viewName)) {
            viewName = currentViewName;
            addEntry(location, now, currentViewName);
        }
    }

    /**
     * Adds a frame, when there is one.
     *
     * @param frame the frame, or an empty list for none
     */
    void addFrame(@NonNull List<Object> frame) {
        if (!frame.isEmpty()) {
            frames.add(frame);
        }
    }

    /**
     * Adds an entry to a track of the overlay.
     *
     * @param track the track
     * @param values the values of the entry
     */
    static void addEntry(@NonNull JSONArray track, Object... values) {
        JSONArray entry = new JSONArray();
        for (Object value : values) {
            entry.put(value);
        }
        track.put(entry);
    }

    /** The frames read until a time */
    @NonNull static List<List<Object>> framesUntil(@NonNull List<List<Object>> frames, long until) {
        List<List<Object>> kept = new ArrayList<>();
        for (List<Object> frame : frames) {
            if ((Long) frame.get(0) <= until) {
                kept.add(frame);
            }
        }
        return kept;
    }

    /** The entries of a track until a time */
    @NonNull static JSONArray entriesUntil(@Nullable JSONArray track, long until) {
        JSONArray kept = new JSONArray();
        for (int index = 0; track != null && index < track.length(); index++) {
            JSONArray entry = track.optJSONArray(index);
            if (entry != null && entry.optLong(0) <= until) {
                kept.put(entry);
            }
        }
        return kept;
    }

    /**
     * Drops what the chunk shows since a time.
     *
     * @param since the time, in milliseconds
     */
    void dropSince(long since) {
        frames = framesUntil(frames, since);
        pointer = entriesUntil(pointer, since);
        SessionReplayClick.dropSince(clicks, since);
    }

    /**
     * Closes the chunk.
     *
     * @param sealedAt when it is closed, in milliseconds
     * @param captureMs the time spent reading the screen for it, in milliseconds
     * @return the sealed chunk, or null when it holds no frame
     */
    @Nullable SessionReplayChunk seal(long sealedAt, long captureMs) {
        if (frames.isEmpty()) {
            return null;
        }
        try {
            SessionReplayChunk chunk = new SessionReplayChunk();
            chunk.t0 = t0;
            chunk.deviceId = deviceId;
            chunk.t1 = Math.max(sealedAt, (Long) frames.get(frames.size() - 1).get(0));
            chunk.screen = screen;
            chunk.overlay = new JSONObject();
            chunk.overlay.put("pointer", pointer);
            chunk.overlay.put("scroll", new JSONArray());
            chunk.overlay.put("viewport", viewport);
            chunk.overlay.put("visibility", visibility);
            chunk.overlay.put("location", location);
            chunk.frames = frames;
            chunk.clicks = clicks;
            chunk.captureMs = captureMs;
            return chunk;
        } catch (JSONException e) {
            return null;
        }
    }
}
