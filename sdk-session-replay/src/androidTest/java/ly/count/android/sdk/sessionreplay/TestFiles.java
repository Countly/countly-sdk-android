package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import java.io.File;

/** Files Session Replay tests look at */
final class TestFiles {
    private TestFiles() {
    }

    /**
     * Deletes a file or a folder with everything in it.
     *
     * @param file what to delete
     */
    static void deleteRecursively(@NonNull File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    /**
     * How many chunks wait in a queue folder.
     *
     * @param queue the folder of the uploader
     * @return the count of chunk files
     */
    static int chunkCount(@NonNull File queue) {
        File[] files = queue.listFiles();
        int count = 0;
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".srjob")) {
                    count++;
                }
            }
        }
        return count;
    }
}
