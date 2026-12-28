package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.Map;

/**
 * One tool call: one the model asked for, or one a run made.
 */
public class AiToolCall {
    private final String name;
    private AiToolType type = AiToolType.FUNCTION_CALL;
    private Object arguments;
    private AiStatus status;
    private String error;
    private Double latencyMs;
    private String callId;

    /**
     * Creates a tool call of the type {@link AiToolType#FUNCTION_CALL}.
     *
     * @param name name of the tool, required
     */
    public AiToolCall(@Nullable String name) {
        this.name = name;
    }

    /**
     * Sets the kind of the tool.
     *
     * @param type kind of the tool, {@link AiToolType#FUNCTION_CALL} by default
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setType(@Nullable AiToolType type) {
        this.type = type;
        return this;
    }

    /**
     * Sets the named arguments of the call. Their values are sent only at observability level 2, each as text: a string
     * as it is, any other value (number, boolean, map, list) as JSON. At most 100 of them are sent for one call.
     *
     * @param arguments argument names and values
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setArguments(@Nullable Map<String, ?> arguments) {
        this.arguments = arguments;
        return this;
    }

    /**
     * Sets the arguments of the call as one value. The entries of a map or a JSONObject are named arguments, as in
     * {@link #setArguments}; any other value is sent under the name "input", only at observability level 2.
     *
     * @param argument the argument value: a string, number, boolean, map, list, JSONObject or JSONArray
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setArgument(@Nullable Object argument) {
        this.arguments = argument;
        return this;
    }

    /**
     * Sets the outcome of the tool, when the app saw it.
     *
     * @param status {@link AiStatus#SUCCESS} or {@link AiStatus#ERROR}
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setStatus(@Nullable AiStatus status) {
        this.status = status;
        return this;
    }

    /**
     * Sets the error the tool returned. It can quote the arguments, so it is sent only at observability level 2.
     *
     * @param error error text
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setError(@Nullable String error) {
        this.error = error;
        return this;
    }

    /**
     * Sets how long the tool ran.
     *
     * @param latencyMs milliseconds, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setLatencyMs(@Nullable Double latencyMs) {
        this.latencyMs = latencyMs;
        return this;
    }

    /**
     * Sets the ID the model gave the call.
     *
     * @param callId call ID
     * @return this object, for chaining calls
     */
    public @NonNull AiToolCall setCallId(@Nullable String callId) {
        this.callId = callId;
        return this;
    }

    /**
     * @return the name of the tool
     */
    public @Nullable String getName() {
        return name;
    }

    /**
     * @return the kind of the tool, {@link AiToolType#FUNCTION_CALL} unless another one was set
     */
    public @Nullable AiToolType getType() {
        return type;
    }

    /**
     * @return the named arguments (a map) or the single argument, or null when none was set
     */
    public @Nullable Object getArguments() {
        return arguments;
    }

    /**
     * @return the status, or null when it was not set
     */
    public @Nullable AiStatus getStatus() {
        return status;
    }

    /**
     * @return the error, or null when it was not set
     */
    public @Nullable String getError() {
        return error;
    }

    /**
     * @return the latency in milliseconds, or null when it was not set
     */
    public @Nullable Double getLatencyMs() {
        return latencyMs;
    }

    /**
     * @return the call id, or null when it was not set
     */
    public @Nullable String getCallId() {
        return callId;
    }

    /**
     * @param tools the tool calls of the app, or null
     * @return how many there are, for a log line, 0 also when the app's list throws while it is read
     */
    static int countOf(@Nullable List<AiToolCall> tools) {
        try {
            return tools == null ? 0 : tools.size();
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
