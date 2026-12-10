package ly.count.android.sdk.sessionreplay;

import android.util.AtomicFile;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The files of the chunks that wait to be sent. A file holds what the chunk is sent with, then the chunk, each after
 * its length. A file is written whole or not at all.
 */
final class SessionReplayChunkFiles {
    /** Holds only static methods */
    private SessionReplayChunkFiles() {
    }

    /**
     * Writes the file of a chunk.
     *
     * @param file the file to write
     * @param header what the chunk is sent with
     * @param chunk the chunk
     * @return whether the file was written
     */
    static boolean write(@NonNull File file, @NonNull JSONObject header, @NonNull byte[] chunk) {
        byte[] headerBytes = header.toString().getBytes(StandardCharsets.UTF_8);
        byte[] content = ByteBuffer.allocate(8 + headerBytes.length + chunk.length).putInt(headerBytes.length).put(headerBytes).putInt(chunk.length).put(chunk).array();
        AtomicFile atomicFile = new AtomicFile(file);
        try (FileOutputStream output = atomicFile.startWrite()) {
            try {
                output.write(content);
                atomicFile.finishWrite(output);
                return true;
            } catch (IOException e) {
                atomicFile.failWrite(output);
                return false;
            }
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Reads what a chunk is sent with.
     *
     * @param file the file of the chunk
     * @return what the chunk is sent with, or null when the file is broken
     */
    @Nullable static JSONObject readHeader(@NonNull File file) {
        try (FileInputStream stream = new AtomicFile(file).openRead(); DataInputStream input = new DataInputStream(stream)) {
            return new JSONObject(new String(readBlock(input, file.length()), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    /**
     * Reads a chunk.
     *
     * @param file the file of the chunk
     * @return the chunk, or an empty array when the file is broken
     */
    @NonNull static byte[] readChunk(@NonNull File file) {
        try (FileInputStream stream = new AtomicFile(file).openRead(); DataInputStream input = new DataInputStream(stream)) {
            readBlock(input, file.length());
            return readBlock(input, file.length());
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /**
     * Deletes the file of a chunk with what a write left of it.
     *
     * @param file the file of the chunk, or null for none
     */
    static void delete(@Nullable File file) {
        if (file != null) {
            new AtomicFile(file).delete();
        }
    }

    /** Reads a block that starts with its length */
    @NonNull private static byte[] readBlock(@NonNull DataInputStream input, long fileLength) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > fileLength) {
            throw new IOException("Invalid block length");
        }
        byte[] block = new byte[length];
        input.readFully(block);
        return block;
    }
}
