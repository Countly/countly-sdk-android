package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ly.count.android.sdk.ai.AiModelPrice;

/**
 * Cost of a model call: the SDK's price table and the formula that bills each token once.
 */
final class UtilsAiCost {
    private static final double PER_TOKEN = 1_000_000;
    private static final String[] OPTIONAL_PARTS = { "cost_cache_read", "cost_cache_write", "cost_reason", "cost_cache_saved" };
    /**
     * What may follow a name of the table: these versions and variants cost the same as the model they are named after. One
     * or two digits alone are no version but the next model: claude-opus-5-7 is not claude-opus-5. The possessive groups read
     * a name of any length in one pass.
     */
    private static final Pattern VERSION_SUFFIX = Pattern.compile("(?:[-@](?:\\d\\d-\\d{4}|\\d\\d-\\d\\d|\\d{3,8}|v\\d++(?:[.:]\\d++)*+"
        + "|preview|exp|latest|codex|max|chat|search|api|audio|customtools)(?![^-@]))++");

    /**
     * US dollars per 1,000,000 tokens, from the LiteLLM model price list.
     */
    static final Map<String, Price> PRICES = new HashMap<>();

    static {
        price("computer-use-preview", 3, 12, null, null, null);
        price("gpt-3.5-turbo", 0.5, 1.5, null, null, null);
        price("gpt-3.5-turbo-16k", 3, 4, null, null, null);
        price("gpt-3.5-turbo-1106", 1, 2, null, null, null);
        price("gpt-4", 30, 60, null, null, null);
        price("gpt-4-0125-preview", 10, 30, null, null, null);
        price("gpt-4-1106-preview", 10, 30, null, null, null);
        price("gpt-4-turbo", 10, 30, null, null, null);
        price("gpt-4.1", 2, 8, 0.5, null, null);
        price("gpt-4.1-mini", 0.4, 1.6, 0.1, null, null);
        price("gpt-4.1-nano", 0.1, 0.4, 0.025, null, null);
        price("gpt-4o", 2.5, 10, 1.25, null, null);
        price("gpt-4o-2024-05-13", 5, 15, null, null, null);
        price("gpt-4o-audio-preview-2024-12-17", 2.5, 10, null, null, null);
        price("gpt-4o-audio-preview-2025-06-03", 2.5, 10, null, null, null);
        price("gpt-4o-mini", 0.15, 0.6, 0.075, null, null);
        price("gpt-4o-mini-audio-preview-2024-12-17", 0.15, 0.6, null, null, null);
        price("gpt-5", 1.25, 10, 0.125, null, null);
        price("gpt-5-mini", 0.25, 2, 0.025, null, null);
        price("gpt-5-nano", 0.05, 0.4, 0.005, null, null);
        price("gpt-5-pro", 15, 120, null, null, null);
        price("gpt-5.1", 1.25, 10, 0.125, null, null);
        price("gpt-5.1-codex-mini", 0.25, 2, 0.025, null, null);
        price("gpt-5.2", 1.75, 14, 0.175, null, null);
        price("gpt-5.2-pro", 21, 168, null, null, null);
        price("gpt-5.3-chat-latest", 1.75, 14, 0.175, null, null);
        price("gpt-5.3-codex", 1.75, 14, 0.175, null, null);
        price("gpt-5.4", 2.5, 15, 0.25, null, null);
        price("gpt-5.4-mini", 0.75, 4.5, 0.075, null, null);
        price("gpt-5.4-nano", 0.2, 1.25, 0.02, null, null);
        price("gpt-5.4-pro", 30, 180, null, null, null);
        price("gpt-5.5", 5, 30, 0.5, null, null);
        price("gpt-5.5-cyber", 12.5, 75, 1.25, null, null);
        price("gpt-5.5-pro", 30, 180, null, null, null);
        price("gpt-5.6", 5, 30, 0.5, 6.25, null);
        price("gpt-5.6-cyber", 12.5, 75, 1.25, 15.625, null);
        price("gpt-5.6-luna", 0.2, 1.2, 0.02, 0.25, null);
        price("gpt-5.6-sol", 5, 30, 0.5, 6.25, null);
        price("gpt-5.6-terra", 2, 12, 0.2, 2.5, null);
        price("gpt-6-astra", 10, 50, 1.0, 12.5, null);
        price("gpt-6-astra-healthcare", 10, 50, 1.0, null, null);
        price("gpt-6-astra-law", 10, 50, 1.0, null, null);
        price("gpt-6-cyber", 20, 100, 2.0, 25.0, null);
        price("gpt-6-luna", 0.1, 0.5, 0.01, 0.125, null);
        price("gpt-6-luna-healthcare", 0.1, 0.5, 0.01, 0.125, null);
        price("gpt-6-rosalind", 10, 50, 1.0, 12.5, null);
        price("gpt-6-sol", 2, 10, 0.2, 2.5, null);
        price("gpt-6.1-sol", 2, 10, 0.1, 2.5, null);
        price("gpt-6.1-sol-healthcare", 2, 10, 0.1, null, null);
        price("gpt-6.1-terra", 1, 5, 0.05, 1.25, null);
        price("gpt-6.1-terra-healthcare", 1, 5, 0.05, 1.25, null);
        price("gpt-6.2-astra", 8, 40, 0.4, 10.0, null);
        price("gpt-6.2-astra-healthcare", 8, 40, 0.4, 10.0, null);
        price("gpt-6.2-astra-law", 8, 40, 0.4, 10.0, null);
        price("gpt-6.2-cyber", 40, 200, 2.0, 50.0, null);
        price("gpt-6.2-sol", 2, 10, 0.1, 2.5, null);
        price("gpt-6.2-sol-healthcare", 2, 10, 0.1, 2.5, null);
        price("gpt-6.3-astra", 8, 40, 0.4, 10.0, null);
        price("gpt-6.3-astra-healthcare", 8, 40, 0.4, 10.0, null);
        price("gpt-6.3-astra-law", 8, 40, 0.4, 10.0, null);
        price("gpt-audio", 2.5, 10, null, null, null);
        price("gpt-audio-1.5", 2.5, 10, null, null, null);
        price("gpt-audio-mini", 0.6, 2.4, null, null, null);
        price("gpt-rosalind-discovery", 5, 25, 0.5, null, null);
        price("gpt-rosalind-research", 5, 25, 0.5, null, null);
        price("o1", 15, 60, 7.5, null, null);
        price("o1-pro", 150, 600, null, null, null);
        price("o3", 2, 8, 0.5, null, null);
        price("o3-deep-research", 10, 40, 2.5, null, null);
        price("o3-mini", 1.1, 4.4, 0.55, null, null);
        price("o3-pro", 20, 80, null, null, null);
        price("o4-mini", 1.1, 4.4, 0.275, null, null);
        price("o4-mini-deep-research", 2, 8, 0.5, null, null);
        price("claude-3-7-sonnet-20250219", 3, 15, 0.3, 3.75, null);
        price("claude-3-haiku-20240307", 0.25, 1.25, 0.03, 0.3, null);
        price("claude-3-opus-20240229", 15, 75, 1.5, 18.75, null);
        price("claude-fable-5", 10, 50, 1.0, 12.5, null);
        price("claude-fable-5-1", 10, 50, 0.25, 12.5, null);
        price("claude-fable-5-2", 8, 40, 0.2, 10.0, null);
        price("claude-haiku-4-5", 1, 5, 0.1, 1.25, null);
        price("claude-haiku-5-5", 0.1, 0.5, 0.01, 0.125, null);
        price("claude-mythos-5", 10, 50, 1.0, 12.5, null);
        price("claude-mythos-5-1", 10, 50, 0.25, 12.5, null);
        price("claude-mythos-5-2", 8, 40, 0.2, 10.0, null);
        price("claude-mythos-preview", 10, 50, 1.0, 12.5, null);
        price("claude-opus-4-1", 15, 75, 1.5, 18.75, null);
        price("claude-opus-4-5", 5, 25, 0.5, 6.25, null);
        price("claude-opus-4-6", 5, 25, 0.5, 6.25, null);
        price("claude-opus-4-7", 5, 25, 0.5, 6.25, null);
        price("claude-opus-4-8", 5, 25, 0.5, 6.25, null);
        price("claude-opus-4-20250514", 15, 75, 1.5, 18.75, null);
        price("claude-opus-5", 5, 25, 0.5, 6.25, null);
        price("claude-opus-5-5", 4, 20, 0.2, 5.0, null);
        price("claude-opus-5-6", 4, 20, 0.2, 5.0, null);
        price("claude-sonnet-4-5", 3, 15, 0.3, 3.75, null);
        price("claude-sonnet-4-6", 3, 15, 0.3, 3.75, null);
        price("claude-sonnet-4-20250514", 3, 15, 0.3, 3.75, null);
        price("claude-sonnet-5", 2, 10, 0.2, 2.5, null);
        price("claude-sonnet-5-5", 2, 10, 0.1, 2.5, null);
        price("claude-sonnet-5-6", 2, 10, 0.1, 2.5, null);
        price("deep-research-max-preview-04-2026", 2, 12, null, null, null);
        price("deep-research-preview-04-2026", 2, 12, null, null, null);
        price("deep-research-pro-preview-12-2025", 2, 12, null, null, null);
        price("gemini-2.0-flash", 0.1, 0.4, 0.025, null, null);
        price("gemini-2.0-flash-lite", 0.075, 0.3, 0.01875, null, null);
        price("gemini-2.5-computer-use-preview-10-2025", 1.25, 10, null, null, null);
        price("gemini-2.5-flash", 0.3, 2.5, 0.03, null, 2.5);
        price("gemini-2.5-flash-lite", 0.1, 0.4, 0.01, null, 0.4);
        price("gemini-2.5-pro", 1.25, 10, 0.125, null, null);
        price("gemini-3-flash-preview", 0.5, 3, 0.05, null, 3.0);
        price("gemini-3-pro-preview", 2, 12, 0.2, null, null);
        price("gemini-3.1-flash-lite", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-flash-lite-preview", 0.25, 1.5, 0.025, null, 1.5);
        price("gemini-3.1-pro-preview", 2, 12, 0.2, null, null);
        price("gemini-3.5-flash", 1.5, 9, 0.15, null, 9.0);
        price("gemini-3.5-flash-lite", 0.3, 2.5, 0.03, null, 2.5);
        price("gemini-3.6-flash", 0.75, 3.75, 0.075, null, 3.75);
        price("gemini-3.7-flash", 0.75, 3.75, 0.075, null, 3.75);
        price("gemini-3.8-flash", 0.75, 3.75, 0.075, null, 3.75);
        price("gemini-4-argon", 4, 20, 0.2, null, 20.0);
        price("gemini-4-carbon", 4, 20, 0.2, null, 20.0);
        price("gemini-4-hydrogen", 1.5, 7.5, 0.075, null, 7.5);
        price("gemini-4-neon", 3, 15, 0.15, null, 15.0);
        price("gemini-exp-1206", 0.3, 2.5, 0.03, null, 2.5);
        price("gemini-helium", 1.5, 7.5, 0.075, null, 7.5);
        price("gemini-omni-1.1-flash", 1.5, 9, null, null, 9.0);
        price("gemini-omni-1.2-flash", 1.5, 9, null, null, 9.0);
        price("gemini-omni-flash-preview", 1.5, 9, null, null, 9.0);
        price("gemini-robotics-er-2-preview", 1, 5, 0.1, null, 5.0);
        price("gemini-robotics-er-2-streaming-preview", 1, 5, null, null, null);
        price("command-a-03-2025", 2.5, 10, null, null, null);
        price("command-r", 0.15, 0.6, null, null, null);
        price("command-r7b-12-2024", 0.0375, 0.15, null, null, null);
        price("command-r-plus", 2.5, 10, null, null, null);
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
            if (parts.containsKey("cost_output")) {
                fields.put("cost_output", parts.get("cost_output"));
            }
            for (String name : OPTIONAL_PARTS) {
                Double part = parts.get(name);
                if (part != null && part > 0) {
                    fields.put(name, part);
                }
            }
            fields.put("cost_total", parts.get("cost_total"));
            return fields;
        }
    }

    /**
     * Finds the price of a model under the name that matches the most of it, a developer's name before the table's. A
     * developer's name also matches every longer name, a name of the table only its versions: another variant can cost many
     * times more or less, so it has no price until the developer sets one. Names are compared as given and without their
     * vendor prefix, and only the part after the prefix counts for how much they match. The rates that a developer's price
     * leaves out come from the table.
     *
     * @param model model name, as the app gave it
     * @param overrides prices of the developer by model name, in the order they were set
     * @return the price of the model, or null when none matches
     */
    static @Nullable Price findPrice(@NonNull String model, @NonNull Map<String, AiModelPrice> overrides) {
        String name = UtilsAi.normalizeModelKey(model);
        String tableName = tableName(name);
        String typed = null;
        int bestPart = 0;
        int bestWhole = 0;
        for (String candidate : overrides.keySet()) {
            String own = UtilsAi.normalizeModelKey(candidate);
            int part = name.startsWith(own) ? own.length() : 0;
            int whole = model.startsWith(candidate) ? candidate.length() : 0;
            if (part > bestPart || (part == bestPart && whole > bestWhole)) {
                typed = candidate;
                bestPart = part;
                bestWhole = whole;
            }
        }
        if (typed == null || (tableName != null && tableName.length() > bestPart)) {
            return tableName == null ? null : PRICES.get(tableName);
        }
        String base = tableName(UtilsAi.normalizeModelKey(typed));
        if (base == null) {
            base = tableName;
        }
        return merge(base == null ? null : PRICES.get(base), overrides.get(typed));
    }

    /**
     * Prices a call from its split token counts: every token is billed in exactly one cost part. Without an input count there
     * is no cost; without an output count only the input is priced. A cost that no number can hold counts as no price.
     *
     * @param model model name, as the app gave it, or null
     * @param usage split token counts
     * @param overrides prices of the developer by model name
     * @return the cost parts and the marker
     */
    static @NonNull CostResult calculateCost(@Nullable String model, @NonNull UtilsAi.UsageSplit usage, @NonNull Map<String, AiModelPrice> overrides) {
        if (usage.input == null) {
            return new CostResult("no_usage", new HashMap<String, Double>());
        }
        Price price = model == null ? null : findPrice(model, overrides);
        if (price == null) {
            return new CostResult("unpriced_model", new HashMap<String, Double>());
        }
        double cacheReadRate = price.cacheRead != null ? price.cacheRead : price.input;
        double cacheWriteRate = price.cacheWrite != null ? price.cacheWrite : price.input;
        // the table has no audio or image rates, so those input tokens are billed at the text rate
        long textRateInput = usage.fresh + usage.part("input_audio") + usage.part("input_image");
        Map<String, Double> parts = new LinkedHashMap<>();
        parts.put("cost_input", textRateInput * price.input / PER_TOKEN);
        parts.put("cost_cache_read", usage.part("cache_read") * cacheReadRate / PER_TOKEN);
        parts.put("cost_cache_write", usage.part("cache_write") * cacheWriteRate / PER_TOKEN);
        if (usage.output != null) {
            long reasoning = price.reasoning != null ? usage.part("reasoning") : 0;
            parts.put("cost_output", (usage.output - reasoning) * price.output / PER_TOKEN);
            parts.put("cost_reason", reasoning * (price.reasoning != null ? price.reasoning : 0) / PER_TOKEN);
        }
        parts.put("cost_cache_saved", usage.part("cache_read") * Math.max(price.input - cacheReadRate, 0) / PER_TOKEN);
        double total = 0;
        for (Map.Entry<String, Double> part : parts.entrySet()) {
            if (!"cost_cache_saved".equals(part.getKey())) {
                total += part.getValue();
            }
        }
        parts.put("cost_total", total);
        for (Double part : parts.values()) {
            if (part.isNaN() || part.isInfinite()) {
                return new CostResult("unpriced_model", new HashMap<String, Double>());
            }
        }
        long modality = usage.part("input_audio") + usage.part("input_image") + usage.part("output_audio") + usage.part("output_image");
        return new CostResult(modality > 0 ? "priced_modality_approx" : "priced", parts);
    }

    /**
     * Adds a model to the price table.
     */
    private static void price(@NonNull String model, double input, double output, @Nullable Double cacheRead, @Nullable Double cacheWrite, @Nullable Double reasoning) {
        PRICES.put(model, new Price(input, output, cacheRead, cacheWrite, reasoning));
    }

    /**
     * @param base the table's price, or null for a model outside the table
     * @param patch the developer's price
     * @return the table's price with the rates the developer gave in place of its own
     */
    private static @NonNull Price merge(@Nullable Price base, @NonNull AiModelPrice patch) {
        Price price = base != null ? base : new Price(0, 0, null, null, null);
        return new Price(
            patch.getInputPerMillion() != null ? patch.getInputPerMillion() : price.input,
            patch.getOutputPerMillion() != null ? patch.getOutputPerMillion() : price.output,
            patch.getCacheReadPerMillion() != null ? patch.getCacheReadPerMillion() : price.cacheRead,
            patch.getCacheWritePerMillion() != null ? patch.getCacheWritePerMillion() : price.cacheWrite,
            patch.getReasoningPerMillion() != null ? patch.getReasoningPerMillion() : price.reasoning);
    }

    /**
     * @param name a normalized model name
     * @return the table's name for the model: the longest one that nothing but a version follows, or null
     */
    private static @Nullable String tableName(@NonNull String name) {
        if (PRICES.containsKey(name)) {
            return name;
        }
        String found = null;
        Matcher suffix = VERSION_SUFFIX.matcher(name);
        for (String key : PRICES.keySet()) {
            boolean longer = found == null || key.length() > found.length();
            if (longer && name.startsWith(key) && suffix.region(key.length(), name.length()).matches()) {
                found = key;
            }
        }
        return found;
    }
}
