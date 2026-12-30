package ly.count.android.sdk;

import androidx.annotation.NonNull;
import java.util.List;

interface ExitRecordProvider {
    /**
     * Reads the records of the earlier runs of this process that ended because the app did not respond.
     *
     * @param timestampMs only runs that ended after this time, in milliseconds since the epoch
     * @param limit the most records to return, the newest ones
     * @return the records, the oldest first
     */
    @NonNull List<ExitRecord> getRecordsAfter(long timestampMs, int limit);
}
