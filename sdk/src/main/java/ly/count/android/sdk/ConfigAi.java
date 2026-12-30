package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.ai.AiModelPrice;
import ly.count.android.sdk.ai.AiPromptCallback;
import ly.count.android.sdk.ai.AiRunIdProvider;

/**
 * Options of AI observability, reached through {@link CountlyConfig#ai}. The SDK reads them once, during init. An invalid
 * value is ignored and the previous one stays; the SDK logs a warning for it during init.
 */
public class ConfigAi {
    static final int MAX_TEXT_LENGTH = 8192;

    int observabilityLevel = 0;
    int textPreviewLength = 200;
    int paramValueLength = 1024;
    String environment = "production";
    String source = "api";
    List<String> tags = new ArrayList<>();
    final Map<String, AiModelPrice> modelPrices = new LinkedHashMap<>();
    AiRunIdProvider runIdProvider;
    AiPromptCallback promptCallback;
    final List<String> warnings = new ArrayList<>();

    /**
     * Sets what leaves the app: 0 (default) the model calls only, 1 adds one event for each tool call, 2 adds the tool
     * argument values, the error texts of tools, and the text previews of prompts and answers. The error text of a model call,
     * the names of the tools it asked for, its provider metadata and the comment of a rating are sent at every level.
     *
     * @param level 0, 1 or 2
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setObservabilityLevel(int level) {
        if (level >= 0 && level <= 2) {
            observabilityLevel = level;
        } else {
            warnings.add("setObservabilityLevel, the level must be 0, 1 or 2, [" + level + "] is ignored");
        }
        return this;
    }

    /**
     * Sets the most characters a text preview keeps, the cut marker included.
     *
     * @param length 1 to 8192, 200 by default; a larger value is lowered to 8192
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setTextPreviewLength(int length) {
        Integer checked = checkedLength("setTextPreviewLength", length);
        if (checked != null) {
            textPreviewLength = checked;
        }
        return this;
    }

    /**
     * Sets the most characters one tool argument value keeps, the cut marker included. One large argument can make a request
     * the server refuses, with every event in it.
     *
     * @param length 1 to 8192, 1024 by default; a larger value is lowered to 8192
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setParamValueLength(int length) {
        Integer checked = checkedLength("setParamValueLength", length);
        if (checked != null) {
            paramValueLength = checked;
        }
        return this;
    }

    /**
     * Labels every AI event with the deployment.
     *
     * @param environment for example "production" (default) or "staging"
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setEnvironment(@Nullable String environment) {
        if (isNonEmpty(environment)) {
            this.environment = environment;
        } else {
            warnings.add("setEnvironment, the value must be a non-empty string, it is ignored");
        }
        return this;
    }

    /**
     * Labels every AI event with the kind of traffic.
     *
     * @param source for example "api" (default), "chat" or "agent"
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setSource(@Nullable String source) {
        if (isNonEmpty(source)) {
            this.source = source;
        } else {
            warnings.add("setSource, the value must be a non-empty string, it is ignored");
        }
        return this;
    }

    /**
     * Labels every AI event with tags, for example for cost attribution. An empty tag is left out.
     *
     * @param tags the tags
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setTags(@Nullable List<String> tags) {
        if (tags == null) {
            warnings.add("setTags, the tags must be a list of strings, the value is ignored");
            return this;
        }
        List<String> valid = new ArrayList<>();
        for (String tag : tags) {
            if (isNonEmpty(tag)) {
                valid.add(tag);
            }
        }
        if (valid.size() < tags.size()) {
            warnings.add("setTags, a tag that is not a non-empty string is left out");
        }
        this.tags = valid;
        return this;
    }

    /**
     * Adds or changes the price of a model. The name also covers every longer name, such as a dated version of the model. For
     * a model in the SDK's price table, the rates given replace the table's; for another model, a rate not given is 0.
     * <p>
     * The table has the public list prices, so the cost is an estimate: discounts, batch prices, service tiers, regional prices,
     * tool fees and the higher rates of some models for long prompts are not in it. A model that is neither in the table nor set
     * here has no cost.
     *
     * @param model model name
     * @param price the rates, at least one, each at least 0
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setModelPrice(@Nullable String model, @Nullable AiModelPrice price) {
        if (!isNonEmpty(model)) {
            warnings.add("setModelPrice, the model must be a non-empty string, the price is ignored");
            return this;
        }
        if (price == null || !isValidPrice(price)) {
            warnings.add("setModelPrice, the price needs at least one rate, each a number of at least 0, it is ignored");
            return this;
        }
        AiModelPrice copy = new AiModelPrice()
            .setInputPerMillion(price.getInputPerMillion())
            .setOutputPerMillion(price.getOutputPerMillion())
            .setCacheReadPerMillion(price.getCacheReadPerMillion())
            .setCacheWritePerMillion(price.getCacheWritePerMillion())
            .setReasoningPerMillion(price.getReasoningPerMillion());
        modelPrices.put(model, copy);
        return this;
    }

    /**
     * Sets the provider of the app's own ID of the current run. The SDK asks it once for each model call recorded without a
     * run ID, for a timer when the timer starts; null or an empty answer makes the SDK generate one.
     *
     * @param provider run ID provider
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setRunIdProvider(@Nullable AiRunIdProvider provider) {
        if (provider != null) {
            runIdProvider = provider;
        } else {
            warnings.add("setRunIdProvider, the provider is null, it is ignored");
        }
        return this;
    }

    /**
     * Sets a callback that gets the IDs of each recorded model call, for example to rate its answer later.
     *
     * @param callback prompt callback
     * @return this object, for chaining calls
     */
    public synchronized @NonNull ConfigAi setPromptCallback(@Nullable AiPromptCallback callback) {
        if (callback != null) {
            promptCallback = callback;
        } else {
            warnings.add("setPromptCallback, the callback is null, it is ignored");
        }
        return this;
    }

    /**
     * @param method the setter, for its warning
     * @param length the given length
     * @return the length to use, or null when it is ignored
     */
    private @Nullable Integer checkedLength(@NonNull String method, int length) {
        if (length < 1) {
            warnings.add(method + ", the length must be at least 1, [" + length + "] is ignored");
            return null;
        }
        if (length > MAX_TEXT_LENGTH) {
            warnings.add(method + ", the length is above " + MAX_TEXT_LENGTH + ", that maximum is used");
            return MAX_TEXT_LENGTH;
        }
        return length;
    }

    /**
     * @param price the rates to check
     * @return true when at least one rate is given and every given rate is a finite number of at least 0
     */
    private static boolean isValidPrice(@NonNull AiModelPrice price) {
        Double[] rates = { price.getInputPerMillion(), price.getOutputPerMillion(), price.getCacheReadPerMillion(), price.getCacheWritePerMillion(), price.getReasoningPerMillion() };
        boolean given = false;
        for (Double rate : rates) {
            if (rate == null) {
                continue;
            }
            if (rate.isNaN() || rate.isInfinite() || rate < 0) {
                return false;
            }
            given = true;
        }
        return given;
    }

    /**
     * @param value the value to check
     * @return true for a string with at least one character that is not white space
     */
    private static boolean isNonEmpty(@Nullable String value) {
        return value != null && !value.trim().isEmpty();
    }
}
