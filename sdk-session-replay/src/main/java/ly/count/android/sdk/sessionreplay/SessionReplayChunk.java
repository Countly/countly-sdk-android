package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A sealed stretch of a few seconds of the screen that plays on its own. It is built on the main thread; its frames are
 * packed, measured and written out on the pack thread, the first time it is sent.
 */
final class SessionReplayChunk {
    long t0;
    long t1;
    @Nullable String deviceId;
    JSONObject screen;
    JSONObject overlay;
    @Nullable List<List<Object>> frames;
    long captureMs;
    @Nullable private JSONObject packedData;
    private boolean isPacked;
    private int packedSize = -1;

    /** The packed frames, or null when they could not be packed. Pack thread only. */
    @Nullable JSONObject data() {
        if (!isPacked && frames != null) {
            isPacked = true;
            try {
                packedData = SessionReplayRecorder.packChunk(frames, captureMs);
            } catch (JSONException e) {
                packedData = null;
            }
            frames = null;
        }
        return packedData;
    }

    /** The size of the packed frames when written out. Pack thread only. */
    int dataBytes() {
        if (packedSize < 0) {
            JSONObject packed = data();
            packedSize = packed != null ? packed.toString().length() : 0;
        }
        return packedSize;
    }

    /**
     * The newest chunks whose data fits in a size limit, at least the newest one. Pack thread only.
     *
     * @param chunks the chunks, oldest first
     * @param maxBytes the size limit
     * @return the newest chunks that fit, oldest first
     */
    @NonNull static List<SessionReplayChunk> newestWithin(@NonNull List<SessionReplayChunk> chunks, long maxBytes) {
        long total = 0;
        int first = chunks.size();
        while (first > 0) {
            int bytes = chunks.get(first - 1).dataBytes();
            if (first < chunks.size() && total + bytes > maxBytes) {
                break;
            }
            total += bytes;
            first--;
        }
        return chunks.subList(first, chunks.size());
    }

    /** The name and version of the recorder that wrote the chunks */
    @NonNull static JSONObject recorderInfo() throws JSONException {
        JSONObject recorderInfo = new JSONObject();
        recorderInfo.put("name", SessionReplayRecorder.RECORDER_NAME);
        recorderInfo.put("version", SessionReplayRecorder.RECORDER_VERSION);
        return recorderInfo;
    }

    /**
     * The chunk in its envelope, compressed with gzip, as the server takes it. Pack thread only.
     *
     * @param recordingId the recording the chunk is part of
     * @param stream the stream of the recording
     * @param sequence the place of the chunk in the recording
     * @return the compressed envelope, or an empty array when the chunk could not be packed
     */
    @NonNull byte[] envelope(@NonNull String recordingId, @NonNull String stream, int sequence) {
        JSONObject data = data();
        if (data == null) {
            return new byte[0];
        }
        try {
            JSONObject envelope = new JSONObject();
            envelope.put("v", 1);
            envelope.put("rid", recordingId);
            envelope.put("stream", stream);
            envelope.put("seq", sequence);
            envelope.put("format", SessionReplayRecorder.FORMAT);
            envelope.put("recorder", recorderInfo());
            envelope.put("t0", t0);
            envelope.put("t1", t1);
            envelope.put("keyframe", true);
            envelope.put("screen", screen);
            envelope.put("overlay", overlay);
            envelope.put("data", data);
            return gzip(envelope.toString());
        } catch (JSONException | IOException e) {
            return new byte[0];
        }
    }

    /** The text compressed with gzip */
    @NonNull private static byte[] gzip(@NonNull String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream output = new GZIPOutputStream(bytes)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }
}
