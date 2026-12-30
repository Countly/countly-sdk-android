package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * A rating of an answer of a model.
 * <p>
 * To rate a whole run (one turn of a conversation), give its run ID as the prompt ID. To rate one model call, give the event
 * ID of the call as the prompt ID and its run ID with {@link #setRunId(String)}. Both come from {@link AiPromptInfo}, or
 * from the backend that recorded the call.
 * <p>
 * Only a thumbs up and a thumbs down count in the satisfaction that the server's AI analytics shows, not a label of its own.
 */
public final class AiFeedback {
    private final String promptId;
    private final String rating;
    private String runId;
    private String threadId;
    private Double score;
    private String category;
    private String comment;
    private String model;
    private String provider;
    private String agentName;
    private String workflowName;
    private String traceId;

    /**
     * Creates a thumbs up or thumbs down rating.
     *
     * @param promptId what is rated: a run ID, or the event ID of one model call together with {@link #setRunId(String)}
     * @param rating the rating, required
     */
    public AiFeedback(@Nullable String promptId, @Nullable AiRating rating) {
        this.promptId = promptId;
        this.rating = rating == null ? null : rating.getValue();
    }

    /**
     * Creates a rating with a label of its own, such as the name of a scorer together with {@link #setScore(Double)}.
     *
     * @param promptId what is rated: a run ID, or the event ID of one model call together with {@link #setRunId(String)}
     * @param rating the label of the rating, required
     */
    public AiFeedback(@Nullable String promptId, @Nullable String rating) {
        this.promptId = promptId;
        this.rating = rating;
    }

    /**
     * Sets the run of the rated model call, when the prompt ID is the event ID of that call.
     *
     * @param runId run ID
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setRunId(@Nullable String runId) {
        this.runId = runId;
        return this;
    }

    /**
     * Sets the conversation of the rated answer.
     *
     * @param threadId conversation ID
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setThreadId(@Nullable String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets a score, for example the 0 to 1 result of a scorer.
     *
     * @param score a finite number
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setScore(@Nullable Double score) {
        this.score = score;
        return this;
    }

    /**
     * Sets a category, for example why the user did not like the answer.
     *
     * @param category category
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setCategory(@Nullable String category) {
        this.category = category;
        return this;
    }

    /**
     * Sets the comment the user wrote.
     *
     * @param comment comment
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setComment(@Nullable String comment) {
        this.comment = comment;
        return this;
    }

    /**
     * Sets the model of the rated answer.
     *
     * @param model model name
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setModel(@Nullable String model) {
        this.model = model;
        return this;
    }

    /**
     * Sets the provider of the rated answer. Its lower case root is sent.
     *
     * @param provider provider name
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setProvider(@Nullable String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * Sets the agent of the rated answer.
     *
     * @param agentName agent name
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setAgentName(@Nullable String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow of the rated answer.
     *
     * @param workflowName workflow name
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setWorkflowName(@Nullable String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets the trace of the rated answer.
     *
     * @param traceId trace ID
     * @return this object, for chaining calls
     */
    public @NonNull AiFeedback setTraceId(@Nullable String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * @return what is rated: a run ID, or the event ID of one model call
     */
    public @Nullable String getPromptId() {
        return promptId;
    }

    /**
     * @return the label of the rating, "thumbs_up" or "thumbs_down" for a thumbs rating
     */
    public @Nullable String getRating() {
        return rating;
    }

    /**
     * @return the run id, or null when it was not set
     */
    public @Nullable String getRunId() {
        return runId;
    }

    /**
     * @return the thread id, or null when it was not set
     */
    public @Nullable String getThreadId() {
        return threadId;
    }

    /**
     * @return the score, or null when it was not set
     */
    public @Nullable Double getScore() {
        return score;
    }

    /**
     * @return the category, or null when it was not set
     */
    public @Nullable String getCategory() {
        return category;
    }

    /**
     * @return the comment, or null when it was not set
     */
    public @Nullable String getComment() {
        return comment;
    }

    /**
     * @return the model, or null when it was not set
     */
    public @Nullable String getModel() {
        return model;
    }

    /**
     * @return the provider, or null when it was not set
     */
    public @Nullable String getProvider() {
        return provider;
    }

    /**
     * @return the agent name, or null when it was not set
     */
    public @Nullable String getAgentName() {
        return agentName;
    }

    /**
     * @return the workflow name, or null when it was not set
     */
    public @Nullable String getWorkflowName() {
        return workflowName;
    }

    /**
     * @return the trace id, or null when it was not set
     */
    public @Nullable String getTraceId() {
        return traceId;
    }

    /**
     * @return what the rating is, for the log, without the comment, which a user wrote
     */
    @Override
    public @NonNull String toString() {
        return "AiFeedback{promptId:[" + promptId + "], runId:[" + runId + "], rating:[" + rating + "], score:[" + score + "], category:[" + category
            + "], commentProvided:[" + (comment != null) + "]}";
    }
}
