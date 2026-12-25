package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;

/** Files Session Replay tests look at */
final class TestFiles {
    private TestFiles() {
    }

    /**
     * The examples in a file every SDK that records shares.
     *
     * @param name the file
     * @param list the list in it
     * @return the examples
     */
    @NonNull static JSONArray examples(@NonNull String name, @NonNull String list) throws Exception {
        try (InputStream file = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(name)) {
            byte[] bytes = new byte[file.available()];
            Assert.assertEquals(bytes.length, file.read(bytes));
            return new JSONObject(new String(bytes, StandardCharsets.UTF_8)).getJSONArray(list);
        }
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
