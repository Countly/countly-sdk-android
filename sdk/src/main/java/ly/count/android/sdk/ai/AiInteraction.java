package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.Map;

/**
 * One generation: one call to a model. Every value is optional; a value left unset is not sent, and the SDK fills in what it
 * can work out (the provider from the model name, the cost from the token counts).
 */
public final class AiInteraction {
    private String model;
    private String modelRequested;
    private String provider;
    private String apiBaseUrl;
    private String apiHostType;
    private AiStatus status;
    private String finishReason;
    private String error;
    private AiUsage usage;
    private Double latencyMs;
    private Double timeToFirstTokenMs;
    private Double runLatencyMs;
    private Long endedAt;
    private String runId;
    private Integer generationIndex;
    private String threadId;
    private String parentRunId;
    private String agentName;
    private String workflowName;
    private Integer stepCount;
    private String traceId;
    private String spanId;
    private String parentSpanId;
    private String responseId;
    private String responseModel;
    private AiRequestConfig requestConfig;
    private List<AiToolCall> tools;
    private String textInput;
    private String textOutput;
    private String textReasoning;
    private Map<String, ?> providerMetadata;

    /**
     * Sets the model that answered, for example "gemini-2.5-flash". It also decides the price of the call.
     *
     * @param model model name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setModel(@Nullable String model) {
        this.model = model;
        return this;
    }

    /**
     * Sets the model the app asked for, when it differs from the one that answered.
     *
     * @param modelRequested model name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setModelRequested(@Nullable String modelRequested) {
        this.modelRequested = modelRequested;
        return this;
    }

    /**
     * Sets the provider of the model, for example "google". Its lower case root is sent (up to the first "." or "/"). Without
     * it, the provider is read from the model name where the name tells it.
     *
     * @param provider provider name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setProvider(@Nullable String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * Sets the base URL the call went to. Only its host name is sent, with the kind of endpoint it names.
     *
     * @param apiBaseUrl base URL, for example "https://api.openai.com/v1"
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setApiBaseUrl(@Nullable String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl;
        return this;
    }

    /**
     * Sets the kind of endpoint, in place of the one read from the base URL: "vendor_direct", "azure_openai", "gateway",
     * "local_infra" (for example a model that runs on the device) or "unknown".
     *
     * @param apiHostType kind of endpoint
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setApiHostType(@Nullable String apiHostType) {
        this.apiHostType = apiHostType;
        return this;
    }

    /**
     * Sets how the call ended.
     *
     * @param status outcome of the call
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setStatus(@Nullable AiStatus status) {
        this.status = status;
        return this;
    }

    /**
     * Sets why the model stopped, as the model reported it, for example "STOP" or "MAX_TOKENS". It is sent normalized.
     *
     * @param finishReason finish reason
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setFinishReason(@Nullable String finishReason) {
        this.finishReason = finishReason;
        return this;
    }

    /**
     * Sets the error of a failed call.
     *
     * @param error error text
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setError(@Nullable String error) {
        this.error = error;
        return this;
    }

    /**
     * Sets the token counts of the call.
     *
     * @param usage token counts
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setUsage(@Nullable AiUsage usage) {
        this.usage = usage;
        return this;
    }

    /**
     * Sets how long the call took.
     *
     * @param latencyMs milliseconds, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setLatencyMs(@Nullable Double latencyMs) {
        this.latencyMs = latencyMs;
        return this;
    }

    /**
     * Sets how long the first token of the answer took; a token of the reasoning counts too.
     *
     * @param timeToFirstTokenMs milliseconds, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTimeToFirstTokenMs(@Nullable Double timeToFirstTokenMs) {
        this.timeToFirstTokenMs = timeToFirstTokenMs;
        return this;
    }

    /**
     * Sets how long the whole run took, when the run made more than this call. Without it, the latency of the call is used.
     *
     * @param runLatencyMs milliseconds, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setRunLatencyMs(@Nullable Double runLatencyMs) {
        this.runLatencyMs = runLatencyMs;
        return this;
    }

    /**
     * Sets when the call ended. Without it, the time of recording is used.
     *
     * @param endedAt unix timestamp in milliseconds, above 0
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setEndedAt(@Nullable Long endedAt) {
        this.endedAt = endedAt;
        return this;
    }

    /**
     * Sets the run (one turn of a conversation) the call belongs to. Without it, the run ID provider of the config is asked,
     * then a new ID is generated.
     *
     * @param runId run ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setRunId(@Nullable String runId) {
        this.runId = runId;
        return this;
    }

    /**
     * Sets the position of the call in its run, 0 for the first.
     *
     * @param generationIndex position, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setGenerationIndex(@Nullable Integer generationIndex) {
        this.generationIndex = generationIndex;
        return this;
    }

    /**
     * Sets the conversation the call belongs to.
     *
     * @param threadId conversation ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setThreadId(@Nullable String threadId) {
        this.threadId = threadId;
        return this;
    }

    /**
     * Sets the run that started this one, for a run inside another.
     *
     * @param parentRunId run ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setParentRunId(@Nullable String parentRunId) {
        this.parentRunId = parentRunId;
        return this;
    }

    /**
     * Sets the agent that made the call.
     *
     * @param agentName agent name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setAgentName(@Nullable String agentName) {
        this.agentName = agentName;
        return this;
    }

    /**
     * Sets the workflow the call belongs to.
     *
     * @param workflowName workflow name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setWorkflowName(@Nullable String workflowName) {
        this.workflowName = workflowName;
        return this;
    }

    /**
     * Sets how many steps the run took. 0 is not sent.
     *
     * @param stepCount step count
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setStepCount(@Nullable Integer stepCount) {
        this.stepCount = stepCount;
        return this;
    }

    /**
     * Sets the trace the call belongs to.
     *
     * @param traceId trace ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTraceId(@Nullable String traceId) {
        this.traceId = traceId;
        return this;
    }

    /**
     * Sets the span of the call in its trace.
     *
     * @param spanId span ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setSpanId(@Nullable String spanId) {
        this.spanId = spanId;
        return this;
    }

    /**
     * Sets the span that contains the span of the call.
     *
     * @param parentSpanId span ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setParentSpanId(@Nullable String parentSpanId) {
        this.parentSpanId = parentSpanId;
        return this;
    }

    /**
     * Sets the ID the model gave its answer.
     *
     * @param responseId response ID
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setResponseId(@Nullable String responseId) {
        this.responseId = responseId;
        return this;
    }

    /**
     * Sets the model version the answer names.
     *
     * @param responseModel model name
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setResponseModel(@Nullable String responseModel) {
        this.responseModel = responseModel;
        return this;
    }

    /**
     * Sets the settings the call was made with.
     *
     * @param requestConfig call settings
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setRequestConfig(@Nullable AiRequestConfig requestConfig) {
        this.requestConfig = requestConfig;
        return this;
    }

    /**
     * Sets the tool calls the model asked for, each with its outcome when the app saw it. Their names are always sent; from
     * observability level 1 each call is also recorded as a tool event, and at level 2 its error text and each argument too. Do
     * not record them with {@link ly.count.android.sdk.ModuleAi.Ai#recordToolCalls(AiToolRun)} again, or they count twice.
     *
     * @param tools tool calls
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTools(@Nullable List<AiToolCall> tools) {
        this.tools = tools;
        return this;
    }

    /**
     * Sets the prompt. Only at observability level 2 a preview of it is sent, cut to the preview length of the config.
     *
     * @param textInput prompt text
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTextInput(@Nullable String textInput) {
        this.textInput = textInput;
        return this;
    }

    /**
     * Sets the answer. Only at observability level 2 a preview of it is sent, cut to the preview length of the config.
     *
     * @param textOutput answer text
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTextOutput(@Nullable String textOutput) {
        this.textOutput = textOutput;
        return this;
    }

    /**
     * Sets the reasoning text of the model. Only at observability level 2 a preview of it is sent.
     *
     * @param textReasoning reasoning text
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setTextReasoning(@Nullable String textReasoning) {
        this.textReasoning = textReasoning;
        return this;
    }

    /**
     * Sets other values the model reported, sent together as one JSON object. A value that is not a string, number,
     * boolean, map or list is left out.
     * <p>
     * They are sent at every observability level, so leave out what your users write. The SDK internal limits of a segmentation
     * apply, nested values included. By default names are cut to 128 characters and texts to 256, and 100 values fit, in the order
     * of their names. The values after that are left out, and a list that does not fit as a whole is left out too.
     *
     * @param providerMetadata names and values
     * @return this object, for chaining calls
     */
    public @NonNull AiInteraction setProviderMetadata(@Nullable Map<String, ?> providerMetadata) {
        this.providerMetadata = providerMetadata;
        return this;
    }

    /**
     * @return the model, or null when it was not set
     */
    public @Nullable String getModel() {
        return model;
    }

    /**
     * @return the model requested, or null when it was not set
     */
    public @Nullable String getModelRequested() {
        return modelRequested;
    }

    /**
     * @return the provider, or null when it was not set
     */
    public @Nullable String getProvider() {
        return provider;
    }

    /**
     * @return the api base url, or null when it was not set
     */
    public @Nullable String getApiBaseUrl() {
        return apiBaseUrl;
    }

    /**
     * @return the api host type, or null when it was not set
     */
    public @Nullable String getApiHostType() {
        return apiHostType;
    }

    /**
     * @return the status, or null when it was not set
     */
    public @Nullable AiStatus getStatus() {
        return status;
    }

    /**
     * @return the finish reason, or null when it was not set
     */
    public @Nullable String getFinishReason() {
        return finishReason;
    }

    /**
     * @return the error, or null when it was not set
     */
    public @Nullable String getError() {
        return error;
    }

    /**
     * @return the usage, or null when it was not set
     */
    public @Nullable AiUsage getUsage() {
        return usage;
    }

    /**
     * @return the latency in milliseconds, or null when it was not set
     */
    public @Nullable Double getLatencyMs() {
        return latencyMs;
    }

    /**
     * @return the time to first token in milliseconds, or null when it was not set
     */
    public @Nullable Double getTimeToFirstTokenMs() {
        return timeToFirstTokenMs;
    }

    /**
     * @return the run latency in milliseconds, or null when it was not set
     */
    public @Nullable Double getRunLatencyMs() {
        return runLatencyMs;
    }

    /**
     * @return the ended at, or null when it was not set
     */
    public @Nullable Long getEndedAt() {
        return endedAt;
    }

    /**
     * @return the run id, or null when it was not set
     */
    public @Nullable String getRunId() {
        return runId;
    }

    /**
     * @return the generation index, or null when it was not set
     */
    public @Nullable Integer getGenerationIndex() {
        return generationIndex;
    }

    /**
     * @return the thread id, or null when it was not set
     */
    public @Nullable String getThreadId() {
        return threadId;
    }

    /**
     * @return the parent run id, or null when it was not set
     */
    public @Nullable String getParentRunId() {
        return parentRunId;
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
     * @return the step count, or null when it was not set
     */
    public @Nullable Integer getStepCount() {
        return stepCount;
    }

    /**
     * @return the trace id, or null when it was not set
     */
    public @Nullable String getTraceId() {
        return traceId;
    }

    /**
     * @return the span id, or null when it was not set
     */
    public @Nullable String getSpanId() {
        return spanId;
    }

    /**
     * @return the parent span id, or null when it was not set
     */
    public @Nullable String getParentSpanId() {
        return parentSpanId;
    }

    /**
     * @return the response id, or null when it was not set
     */
    public @Nullable String getResponseId() {
        return responseId;
    }

    /**
     * @return the response model, or null when it was not set
     */
    public @Nullable String getResponseModel() {
        return responseModel;
    }

    /**
     * @return the request config, or null when it was not set
     */
    public @Nullable AiRequestConfig getRequestConfig() {
        return requestConfig;
    }

    /**
     * @return the tools, or null when it was not set
     */
    public @Nullable List<AiToolCall> getTools() {
        return tools;
    }

    /**
     * @return the text input, or null when it was not set
     */
    public @Nullable String getTextInput() {
        return textInput;
    }

    /**
     * @return the text output, or null when it was not set
     */
    public @Nullable String getTextOutput() {
        return textOutput;
    }

    /**
     * @return the text reasoning, or null when it was not set
     */
    public @Nullable String getTextReasoning() {
        return textReasoning;
    }

    /**
     * @return the provider metadata, or null when it was not set
     */
    public @Nullable Map<String, ?> getProviderMetadata() {
        return providerMetadata;
    }

    /**
     * @return what the call is, for the log, without its texts, which can quote a user, and without the arguments of its tools
     */
    @Override
    public @NonNull String toString() {
        return "AiInteraction{model:[" + model + "], provider:[" + provider + "], status:[" + status + "], runId:[" + runId + "], threadId:[" + threadId
            + "], latencyMs:[" + latencyMs + "], usageProvided:[" + (usage != null) + "], toolCount:[" + AiToolCall.countOf(tools) + "]}";
    }
}
