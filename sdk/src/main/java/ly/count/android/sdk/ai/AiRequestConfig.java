package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The settings a model call was made with. A setting left unset is not sent.
 */
public class AiRequestConfig {
    private Double temperature;
    private Double topP;
    private Integer maxTokens;
    private Double frequencyPenalty;
    private Double presencePenalty;
    private Boolean stream;

    /**
     * Sets the sampling temperature of the call.
     *
     * @param temperature a finite number
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setTemperature(@Nullable Double temperature) {
        this.temperature = temperature;
        return this;
    }

    /**
     * Sets the nucleus sampling value (top p) of the call.
     *
     * @param topP a finite number
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setTopP(@Nullable Double topP) {
        this.topP = topP;
        return this;
    }

    /**
     * Sets the most output tokens the call allowed.
     *
     * @param maxTokens token count
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setMaxTokens(@Nullable Integer maxTokens) {
        this.maxTokens = maxTokens;
        return this;
    }

    /**
     * Sets the frequency penalty of the call.
     *
     * @param frequencyPenalty a finite number
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setFrequencyPenalty(@Nullable Double frequencyPenalty) {
        this.frequencyPenalty = frequencyPenalty;
        return this;
    }

    /**
     * Sets the presence penalty of the call.
     *
     * @param presencePenalty a finite number
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setPresencePenalty(@Nullable Double presencePenalty) {
        this.presencePenalty = presencePenalty;
        return this;
    }

    /**
     * Sets whether the answer was streamed.
     *
     * @param stream true for a streamed answer
     * @return this object, for chaining calls
     */
    public @NonNull AiRequestConfig setStream(@Nullable Boolean stream) {
        this.stream = stream;
        return this;
    }

    /**
     * @return the temperature, or null when it was not set
     */
    public @Nullable Double getTemperature() {
        return temperature;
    }

    /**
     * @return the top p, or null when it was not set
     */
    public @Nullable Double getTopP() {
        return topP;
    }

    /**
     * @return the max tokens, or null when it was not set
     */
    public @Nullable Integer getMaxTokens() {
        return maxTokens;
    }

    /**
     * @return the frequency penalty, or null when it was not set
     */
    public @Nullable Double getFrequencyPenalty() {
        return frequencyPenalty;
    }

    /**
     * @return the presence penalty, or null when it was not set
     */
    public @Nullable Double getPresencePenalty() {
        return presencePenalty;
    }

    /**
     * @return the stream, or null when it was not set
     */
    public @Nullable Boolean getStream() {
        return stream;
    }
}
