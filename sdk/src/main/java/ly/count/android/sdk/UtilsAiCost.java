package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import ly.count.android.sdk.ai.AiModelPrice;

/**
 * Cost of a model call: the SDK's price table and the formula that bills each token once.
 */
final class UtilsAiCost {
    private static final double PER_TOKEN = 1_000_000;
    private static final String[] OPTIONAL_PARTS = { "cost_cache_read", "cost_cache_write", "cost_reason", "cost_cache_saved" };

    /**
     * US dollars per 1,000,000 tokens, the same table as the other Countly SDKs (from the LiteLLM model price list).
     */
    private static final Map<String, Price> PRICES = new HashMap<>();

    static {
        price("gpt-4o", 2.5, 10, 1.25, null, null);
        price("gpt-4o-mini", 0.15, 0.6, 0.075, null, null);
        price("gpt-4.1", 2, 8, 0.5, null, null);
        price("gpt-4.1-mini", 0.4, 1.6, 0.1, null, null);
        price("gpt-4.1-nano", 0.1, 0.4, 0.025, null, null);
        price("gpt-4-turbo", 10, 30, null, null, null);
        price("gpt-5", 1.25, 10, 0.125, null, null);
        price("gpt-5-mini", 0.25, 2, 0.025, null, null);
        price("gpt-5-nano", 0.05, 0.4, 0.005, null, null);
        price("gpt-5-pro", 15, 120, null, null, null);
        price("gpt-5.1", 1.25, 10, 0.125, null, null);
        price("gpt-5.2", 1.75, 14, 0.175, null, null);
        price("gpt-5.2-pro", 21, 168, null, null, null);
        price("gpt-5.4", 2.5, 15, 0.25, null, null);
        price("gpt-5.4-mini", 0.75, 4.5, 0.075, null, null);
        price("gpt-5.4-nano", 0.2, 1.25, 0.02, null, null);
        price("gpt-5.4-pro", 30, 180, 3.0, null, null);
        price("gpt-5.5", 5, 30, 0.5, null, null);
        price("gpt-5.5-pro", 30, 180, 3.0, null, null);
        price("o1", 15, 60, 7.5, null, null);
        price("o3", 2, 8, 0.5, null, null);
        price("o3-mini", 1.1, 4.4, 0.55, null, null);
        price("o3-pro", 20, 80, null, null, null);
        price("o4-mini", 1.1, 4.4, 0.275, null, null);
        price("claude-3-haiku-20240307", 0.25, 1.25, 0.03, 0.3, null);
        price("claude-3-opus-20240229", 15, 75, 1.5, 18.75, null);
        price("claude-3-7-sonnet-20250219", 3, 15, 0.3, 3.75, null);
        price("claude-sonnet-4-20250514", 3, 15, 0.3, 3.75, null);
        price("claude-opus-4-20250514", 15, 75, 1.5, 18.75, null);
        price("claude-opus-4-1", 15, 75, 1.5, 18.75, null);
        price("claude-sonnet-4-5", 3, 15, 0.3, 3.75, null);
        price("claude-haiku-4-5", 1, 5, 0.1, 1.25, null);
        price("gemini-2.0-flash", 0.1, 0.4, 0.025, null, null);
        price("gemini-2.0-flash-lite", 0.075, 0.3, 0.018_75, null, null);
        price("gemini-2.5-pro", 1.25, 10, 0.125, null, null);
        price("gemini-2.5-flash", 0.3, 2.5, 0.03, null, 2.5);
        price("gemini-2.5-flash-lite", 0.1, 0.4, 0.01, null, 0.4);
        price("gemini-3-flash-preview", 0.5, 3, 0.05, null, 3.0);
        price("gemini-3-pro-preview", 2, 12, 0.2, null, null);
        price("gemini-3.1-flash-lite", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-flash-lite-preview", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-pro-preview", 2, 12, 0.2, null, null);
        price("gemini-3.5-flash", 1.5, 9, 0.15, null, 9.0);
        price("command-r-plus", 2.5, 10, null, null, null);
        price("command-r", 0.15, 0.6, null, null, null);
        price("command-r7b-12-2024", 0.0375, 0.15, null, null, null);
        price("command-a-03-2025", 2.5, 10, null, null, null);
    }

    private UtilsAiCost() {
    }

    /**
     * The rates of one model in US dollars per 1,000,000 tokens; a missing optional rate is null.
     */
    static final class Price {
        final double input;
        final double output;
        final Double cacheRead;
        final Double cacheWrite;
        final Double reasoning;

        /**
         * @param input rate of input tokens from neither cache
         * @param output rate of output tokens
         * @param cacheRead rate of cache reads, null for the input rate
         * @param cacheWrite rate of cache writes, null for the input rate
         * @param reasoning rate of reasoning tokens, null for the output rate
         */
        Price(double input, double output, @Nullable Double cacheRead, @Nullable Double cacheWrite, @Nullable Double reasoning) {
            this.input = input;
            this.output = output;
            this.cacheRead = cacheRead;
            this.cacheWrite = cacheWrite;
            this.reasoning = reasoning;
        }
    }

    /**
     * The cost parts of one call in US dollars, and the marker that says whether and how it was priced.
     */
    static final class CostResult {
        final @NonNull String priced;
        final @NonNull Map<String, Double> parts;

        /**
         * @param priced the "cost_priced" marker
         * @param parts the cost parts, empty when the call was not priced
         */
        CostResult(@NonNull String priced, @NonNull Map<String, Double> parts) {
            this.priced = priced;
            this.parts = parts;
        }

        /**
         * @return the cost fields of an interaction event: none unless the call was priced
         */
        @NonNull Map<String, Object> fields() {
            Map<String, Object> fields = new HashMap<>();
            if (!"priced".equals(priced) && !"priced_modality_approx".equals(priced)) {
                return fields;
            }
            fields.put("cost_input", parts.get("cost_input"));
            fields.put("cost_output", parts.get("cost_output"));
            for (String name : OPTIONAL_PARTS) {
                if (parts.get(name) > 0) {
                    fields.put(name, parts.get(name));
                }
            }
            fields.put("cost_total", parts.get("cost_total"));
            return fields;
        }
    }

    /**
     * @param model model name, as the app gave it
     * @param overrides prices of the developer by model name
     * @return the price of the model: an exact match first, then the longest key the model name starts with, or null
     */
    static @Nullable Price findPrice(@NonNull String model, @NonNull Map<String, AiModelPrice> overrides) {
        String[] candidates = { model, UtilsAi.normalizeModelKey(model) };
        for (String candidate : candidates) {
            if (overrides.containsKey(candidate) || PRICES.containsKey(candidate)) {
                return merge(PRICES.get(candidate), overrides.get(candidate));
            }
        }
        for (String candidate : candidates) {
            String key = longestPrefix(PRICES, candidate);
            if (key != null) {
                return merge(PRICES.get(key), overrides.get(key));
            }
        }
        for (String candidate : candidates) {
            String key = longestPrefix(overrides, candidate);
            if (key != null) {
                return merge(null, overrides.get(key));
            }
        }
        return null;
    }

    /**
     * Prices a call from its split token counts: every token is billed in exactly one cost part.
     *
     * @param model model name, as the app gave it, or null
     * @param usage split token counts
     * @param overrides prices of the developer by model name
     * @return the cost parts and the marker
     */
    static @NonNull CostResult calculateCost(@Nullable String model, @NonNull UtilsAi.UsageSplit usage, @NonNull Map<String, AiModelPrice> overrides) {
        if (!usage.reported) {
            return new CostResult("no_usage", new HashMap<String, Double>());
        }
        Price price = model == null ? null : findPrice(model, overrides);
        if (price == null) {
            return new CostResult("unpriced_model", new HashMap<String, Double>());
        }
        double cacheReadRate = price.cacheRead != null ? price.cacheRead : price.input;
        double cacheWriteRate = price.cacheWrite != null ? price.cacheWrite : price.input;
        boolean ownReasoningRate = price.reasoning != null && price.reasoning != 0;
        long reasoning = ownReasoningRate ? usage.part("reasoning") : 0;
        // the table has no audio or image rates, so those input tokens are billed at the text rate
        long textRateInput = usage.fresh + usage.part("input_audio") + usage.part("input_image");
        Map<String, Double> parts = new LinkedHashMap<>();
        parts.put("cost_input", textRateInput * price.input / PER_TOKEN);
        parts.put("cost_cache_read", usage.part("cache_read") * cacheReadRate / PER_TOKEN);
        parts.put("cost_cache_write", usage.part("cache_write") * cacheWriteRate / PER_TOKEN);
        parts.put("cost_output", Math.max(usage.output - reasoning, 0) * price.output / PER_TOKEN);
        parts.put("cost_reason", reasoning * (ownReasoningRate ? price.reasoning : 0) / PER_TOKEN);
        parts.put("cost_cache_saved", usage.part("cache_read") * Math.max(price.input - cacheReadRate, 0) / PER_TOKEN);
        double total = 0;
        for (Map.Entry<String, Double> part : parts.entrySet()) {
            if (!"cost_cache_saved".equals(part.getKey())) {
                total += part.getValue();
            }
        }
        parts.put("cost_total", total);
        long modality = usage.part("input_audio") + usage.part("input_image") + usage.part("output_audio") + usage.part("output_image");
        return new CostResult(modality > 0 ? "priced_modality_approx" : "priced", parts);
    }

    /**
     * @return how many models the price table holds
     */
    static int priceCount() {
        return PRICES.size();
    }

    /**
     * Adds a model to the price table.
     */
    private static void price(@NonNull String model, double input, double output, @Nullable Double cacheRead, @Nullable Double cacheWrite, @Nullable Double reasoning) {
        PRICES.put(model, new Price(input, output, cacheRead, cacheWrite, reasoning));
    }

    /**
     * @param base the table's price, or null for a model outside the table
     * @param patch the developer's price, or null
     * @return the table's price with the rates the developer gave in place of its own
     */
    private static @NonNull Price merge(@Nullable Price base, @Nullable AiModelPrice patch) {
        Price price = base != null ? base : new Price(0, 0, null, null, null);
        if (patch == null) {
            return price;
        }
        return new Price(
            patch.getInputPerMillion() != null ? patch.getInputPerMillion() : price.input,
            patch.getOutputPerMillion() != null ? patch.getOutputPerMillion() : price.output,
            patch.getCacheReadPerMillion() != null ? patch.getCacheReadPerMillion() : price.cacheRead,
            patch.getCacheWritePerMillion() != null ? patch.getCacheWritePerMillion() : price.cacheWrite,
            patch.getReasoningPerMillion() != null ? patch.getReasoningPerMillion() : price.reasoning);
    }

    /**
     * @param keys model names
     * @param model a model name
     * @return the longest of the names that the model name starts with, or null
     */
    private static @Nullable String longestPrefix(@NonNull Map<String, ?> keys, @NonNull String model) {
        String found = null;
        for (String key : keys.keySet()) {
            if (model.startsWith(key) && (found == null || key.length() > found.length())) {
                found = key;
            }
        }
        return found;
    }
}
