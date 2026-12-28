package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

/**
 * The tool calls of a run that called no model, such as a step of a workflow that ran tools only.
 */
public final class AiToolRun {
    private final String runId;
    private final List<AiToolCall> tools;
    private String threadId;
    private String agentName;
    private String workflowName;
    private String traceId;
    private Long endedAt;

    /**
     * Creates the tool calls of a run.
     *
     * @param runId ID of the run the tools belong to, required
     * @param tools the tool calls, at least one
     */
    public AiToolRun(@Nullable String runId, @Nullable List<AiToolCall> tools) {
        this.runId = runId;
        this.tools = tools;
    }

    /**
     * Sets the conversation the run belongs to.
     *
     * @param threadId conversation ID
     * @return this object, for chaining calls
     */
    public @NonNull AiToolRun setThreadId(@Nullable String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets the agent that made the calls.
     *
     * @param agentName agent name
     * @return this object, for chaining calls
     */
    public @NonNull AiToolRun setAgentName(@Nullable String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow the run belongs to.
     *
     * @param workflowName workflow name
     * @return this object, for chaining calls
     */
    public @NonNull AiToolRun setWorkflowName(@Nullable String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets the trace the run belongs to.
     *
     * @param traceId trace ID
     * @return this object, for chaining calls
     */
    public @NonNull AiToolRun setTraceId(@Nullable String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * Sets when the run ended. Without it, the time of recording is used.
     *
     * @param endedAt unix timestamp in milliseconds, above 0
     * @return this object, for chaining calls
     */
    public @NonNull AiToolRun setEndedAt(@Nullable Long endedAt) {
        this.endedAt = endedAt;
        return this;
    }

    /**
     * @return the ID of the run the tools belong to
     */
    public @Nullable String getRunId() {
        return runId;
    }

    /**
     * @return the tool calls of the run
     */
    public @Nullable List<AiToolCall> getTools() {
        return tools;
    }

    /**
     * @return the thread id, or null when it was not set
     */
    public @Nullable String getThreadId() {
        return threadId;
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
     * @return the ended at, or null when it was not set
     */
    public @Nullable Long getEndedAt() {
        return endedAt;
    }

    /**
     * @return what the run is, for the log, without the arguments of its tools
     */
    @Override
    public @NonNull String toString() {
        return "AiToolRun{runId:[" + runId + "], threadId:[" + threadId + "], toolCount:[" + AiToolCall.countOf(tools) + "]}";
    }
}
