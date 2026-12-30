package ly.count.android.sdk;

import androidx.annotation.NonNull;

/**
 * What Android recorded about an earlier run it ended.
 */
class ExitRecord {
    /** Why Android ended the run. */
    enum Reason {
        /** The app did not respond. */
        ANR,
        /** The device ran out of memory while the user saw the app. */
        LOW_MEMORY_KILL
    }

    /** When the run ended, in milliseconds since the epoch. */
    final long timestampMs;
    /** Whether the user did not see the app when it ended. */
    final boolean inBackground;
    /** Whether the app was updated since, so that the run had an older version than the app has now. */
    final boolean beforeAppUpdate;
    /** Android's reason in one sentence, "" when it gave none. */
    final String description;
    /** The stacks of all threads as Android wrote them, "" when it kept none, as for every low memory kill. */
    final String trace;

    ExitRecord(long timestampMs, boolean inBackground, boolean beforeAppUpdate, @NonNull String description, @NonNull String trace) {
        this.timestampMs = timestampMs;
        this.inBackground = inBackground;
        this.beforeAppUpdate = beforeAppUpdate;
        this.description = description;
        this.trace = trace;
    }
}
