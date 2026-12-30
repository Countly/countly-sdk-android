package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

/** Gives the requests to store in place of the stored ones, see {@link RequestQueueProvider#rewriteStoredRequests}. */
interface StoredRequestsRewrite {
    /**
     * @param storedRequests the requests the queue holds, oldest first
     * @return the requests to store instead, or null to keep the stored ones
     */
    @Nullable List<String> rewrite(@NonNull String[] storedRequests);
}
