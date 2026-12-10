package ly.count.android.sdk.sessionreplay;

import android.util.AtomicFile;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Executor;

/**
 * How many triggered recordings were made today, against the limit of a day. The count lives in memory and can be read
 * on any thread; its file only carries it to the next start and is read and written on the given background thread.
 */
final class SessionReplayDayCount {
    private static final String FILE_NAME = "day";

    private final Object lock = new Object();
    private final File directory;
    private final Executor background;
    @Nullable private String countedDay;
    private int countOfDay;

    /**
     * A count of the recordings of the day, kept on disk between starts.
     *
     * @param directory where the file of the count is kept
     * @param background the thread the file is read and written on
     */
    SessionReplayDayCount(@NonNull File directory, @NonNull Executor background) {
        this.directory = directory;
        this.background = background;
    }

    /** Adds the count the last start stored for today, read on the background thread */
    void restore() {
        onBackground(new Runnable() {
            @Override public void run() {
                addStoredCount();
            }
        });
    }

    /** How many recordings were made today. Can be called on any thread. */
    int madeToday() {
        String today = today();
        synchronized (lock) {
            return today.equals(countedDay) ? countOfDay : 0;
        }
    }

    /**
     * Counts a recording, when one more may be made today.
     *
     * @param maxPerDay how many recordings a day may have
     * @return whether the recording may be made
     */
    boolean take(long maxPerDay) {
        String today = today();
        synchronized (lock) {
            if (!today.equals(countedDay)) {
                countedDay = today;
                countOfDay = 0;
            }
            if (countOfDay >= maxPerDay) {
                return false;
            }
            countOfDay++;
        }

        onBackground(new Runnable() {
            @Override public void run() {
                store();
            }
        });
        return true;
    }

    /** Forgets the count of the day, and deletes the stored one on the background thread */
    void forget() {
        synchronized (lock) {
            countedDay = null;
            countOfDay = 0;
        }
        onBackground(new Runnable() {
            @Override public void run() {
                new AtomicFile(new File(directory, FILE_NAME)).delete();
            }
        });
    }

    /** Today as the limit of a day counts days, in UTC */
    @NonNull private static String today() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    /** Runs work on the background thread, unless it was shut down: the count in memory still holds then */
    private void onBackground(@NonNull Runnable work) {
        try {
            background.execute(work);
        } catch (RuntimeException ignored) {
            // recording was shut down, only the stored count is not changed
        }
    }

    /** Adds the count the last start stored for today to the recordings counted since */
    private void addStoredCount() {
        String today = today();
        int stored = 0;
        File file = new File(directory, FILE_NAME);
        if (file.isFile()) {
            try {
                String[] parts = new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8).split(":");
                if (parts.length == 2 && today.equals(parts[0])) {
                    stored = Integer.parseInt(parts[1]);
                }
            } catch (IOException | NumberFormatException ignored) {
                // a day that can not be read counts as a day without recordings
            }
        }

        synchronized (lock) {
            if (!today.equals(countedDay)) {
                countedDay = today;
                countOfDay = 0;
            }
            countOfDay += stored;
        }
    }

    /** Stores the count of the day for the next start */
    private void store() {
        String day;
        int count;
        synchronized (lock) {
            day = countedDay;
            count = countOfDay;
        }
        if (day == null || !directory.isDirectory() && !directory.mkdirs()) {
            return;
        }

        AtomicFile file = new AtomicFile(new File(directory, FILE_NAME));
        try (FileOutputStream output = file.startWrite()) {
            try {
                output.write((day + ":" + count).getBytes(StandardCharsets.UTF_8));
                file.finishWrite(output);
            } catch (IOException e) {
                file.failWrite(output);
            }
        } catch (IOException ignored) {
            // the recording is made, only the count of the day is not kept
        }
    }
}
