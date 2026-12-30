package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The IDs of a recorded model call. Keep them with the answer to rate it later with
 * {@link ly.count.android.sdk.ModuleAi.Ai#recordFeedback(AiPromptInfo, AiRating)}.
 */
public final class AiPromptInfo {
    private final @NonNull String runId;
    private final @NonNull String eventId;
    private final int generationIndex;
    private final @NonNull String provider;
    private final @NonNull String model;
    private final @Nullable AiStatus status;
    private final @Nullable String threadId;

    /**
     * Creates the IDs of a recorded model call. The SDK creates them when it records a call.
     *
     * @param runId the run the call belongs to
     * @param eventId the ID of the call
     * @param generationIndex the position of the call in its run
     * @param provider the provider that was recorded
     * @param model the model that was recorded
     * @param status how the call ended, or null when that was not given
     * @param threadId the conversation of the call, or null
     */
    public AiPromptInfo(@NonNull String runId, @NonNull String eventId, int generationIndex, @NonNull String provider, @NonNull String model, @Nullable AiStatus status, @Nullable String threadId) {
        this.runId = runId;
        this.eventId = eventId;
        this.generationIndex = generationIndex;
        this.provider = provider;
        this.model = model;
        this.status = status;
        this.threadId = threadId;
    }

    /**
     * @return the run (one turn of a conversation) the call belongs to; a backend that records a call returns the same ID
     */
    public @NonNull String getRunId() {
        return runId;
    }

    /**
     * @return the ID of the recorded call, to rate this call alone
     */
    public @NonNull String getEventId() {
        return eventId;
    }

    /**
     * @return the position of the call in its run, 0 for the first
     */
    public int getGenerationIndex() {
        return generationIndex;
    }

    /**
     * @return the provider that was recorded, "unknown" when none was given or found
     */
    public @NonNull String getProvider() {
        return provider;
    }

    /**
     * @return the model that was recorded, "unknown" when none was given
     */
    public @NonNull String getModel() {
        return model;
    }

    /**
     * @return how the call ended, null when that was not given
     */
    public @Nullable AiStatus getStatus() {
        return status;
    }

    /**
     * @return the conversation the call belongs to, null when none was given
     */
    public @Nullable String getThreadId() {
        return threadId;
    }

    /**
     * @return the IDs of the call, its model and its status, for the log
     */
    @Override
    public @NonNull String toString() {
        return "AiPromptInfo{runId:[" + runId + "], eventId:[" + eventId + "], generationIndex:[" + generationIndex + "], provider:[" + provider
            + "], model:[" + model + "], status:[" + status + "], threadId:[" + threadId + "]}";
    }
}
