package ly.count.android.sdk.ai;

import androidx.annotation.Nullable;

/**
 * Gives the app's own ID of the current run (one turn of a conversation) to AI observability.
 */
public interface AiRunIdProvider {
    /**
     * Called once for each model call recorded without a run ID. It runs on the thread that records the call and should
     * return quickly.
     *
     * @return the run ID, or null to let the SDK generate one
     */
    @Nullable String getRunId();
}
