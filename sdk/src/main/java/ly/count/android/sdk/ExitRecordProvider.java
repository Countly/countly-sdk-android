package ly.count.android.sdk;

import androidx.annotation.NonNull;
import java.util.List;

interface ExitRecordProvider {
    /**
     * Reads the records of the earlier runs of this process that ended for the given reason.
     *
     * @param reason why the runs ended
     * @param timestampMs only runs that ended after this time, in milliseconds since the epoch
     * @param limit the most records to return, the oldest ones, so that the others can follow with the next call
     * @return the records, the oldest first
     */
    @NonNull List<ExitRecord> getRecordsAfter(@NonNull ExitRecord.Reason reason, long timestampMs, int limit);
}
