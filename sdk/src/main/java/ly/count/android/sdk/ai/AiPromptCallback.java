package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;

/**
 * Receives the IDs of every model call that AI observability recorded, for example to rate its answer later.
 */
public interface AiPromptCallback {
    /**
     * Called on the thread that recorded the call, after the call was recorded.
     *
     * @param info the IDs of the recorded call
     */
    void onPrompt(@NonNull AiPromptInfo info);
}
