package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Prices of a model in US dollars per 1,000,000 tokens. For a model in the SDK's price table, a rate left unset keeps the
 * table's rate; for another model, it is 0.
 */
public class AiModelPrice {
    private Double inputPerMillion;
    private Double outputPerMillion;
    private Double cacheReadPerMillion;
    private Double cacheWritePerMillion;
    private Double reasoningPerMillion;

    /**
     * Sets the price of input tokens that came from neither cache.
     *
     * @param inputPerMillion US dollars per 1,000,000 tokens, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiModelPrice setInputPerMillion(@Nullable Double inputPerMillion) {
        this.inputPerMillion = inputPerMillion;
        return this;
    }

    /**
     * Sets the price of output tokens.
     *
     * @param outputPerMillion US dollars per 1,000,000 tokens, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiModelPrice setOutputPerMillion(@Nullable Double outputPerMillion) {
        this.outputPerMillion = outputPerMillion;
        return this;
    }

    /**
     * Sets the price of input tokens read from the cache. Unset, the input price is used.
     *
     * @param cacheReadPerMillion US dollars per 1,000,000 tokens, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiModelPrice setCacheReadPerMillion(@Nullable Double cacheReadPerMillion) {
        this.cacheReadPerMillion = cacheReadPerMillion;
        return this;
    }

    /**
     * Sets the price of input tokens written to the cache. Unset, the input price is used.
     *
     * @param cacheWritePerMillion US dollars per 1,000,000 tokens, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiModelPrice setCacheWritePerMillion(@Nullable Double cacheWritePerMillion) {
        this.cacheWritePerMillion = cacheWritePerMillion;
        return this;
    }

    /**
     * Sets a price of its own for reasoning tokens. Unset, reasoning tokens cost the output price.
     *
     * @param reasoningPerMillion US dollars per 1,000,000 tokens, at least 0
     * @return this object, for chaining calls
     */
    public @NonNull AiModelPrice setReasoningPerMillion(@Nullable Double reasoningPerMillion) {
        this.reasoningPerMillion = reasoningPerMillion;
        return this;
    }

    /**
     * @return the input per million, or null when it was not set
     */
    public @Nullable Double getInputPerMillion() {
        return inputPerMillion;
    }

    /**
     * @return the output per million, or null when it was not set
     */
    public @Nullable Double getOutputPerMillion() {
        return outputPerMillion;
    }

    /**
     * @return the cache read per million, or null when it was not set
     */
    public @Nullable Double getCacheReadPerMillion() {
        return cacheReadPerMillion;
    }

    /**
     * @return the cache write per million, or null when it was not set
     */
    public @Nullable Double getCacheWritePerMillion() {
        return cacheWritePerMillion;
    }

    /**
     * @return the reasoning per million, or null when it was not set
     */
    public @Nullable Double getReasoningPerMillion() {
        return reasoningPerMillion;
    }
}
