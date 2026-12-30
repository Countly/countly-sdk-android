package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ly.count.android.sdk.ai.AiModelPrice;
import ly.count.android.sdk.ai.AiUsage;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The value rules of AI observability: names, endpoint kinds, cut text, previews, argument text, token parts and cost.
 */
@RunWith(AndroidJUnit4.class)
public class UtilsAiTests {
    private static final String MARKER = "\u2026";

    /**
     * Finish reasons map to the table ignoring case and hyphens; an unknown one maps to "other" and keeps the raw value.
     */
    @Test
    public void finishReasons_mapToTheTableIgnoringCaseAndHyphens() {
        String[][] cases = {
            { "stop", "stop", null }, { "end_turn", "stop", null }, { "stop_sequence", "stop", null }, { "COMPLETE", "stop", null },
            { "STOP", "stop", null }, { "length", "length", null }, { "MAX_TOKENS", "length", null }, { "tool_calls", "tool_calls", null },
            { "tool-calls", "tool_calls", null }, { "tool_use", "tool_calls", null }, { "function_call", "tool_calls", null },
            { "TOOL_CALL", "tool_calls", null }, { "content-filter", "content_filter", null }, { "SAFETY", "content_filter", null },
            { "RECITATION", "content_filter", null }, { "BLOCKLIST", "content_filter", null }, { "PROHIBITED_CONTENT", "content_filter", null },
            { "SPII", "content_filter", null }, { "ERROR", "error", null }, { "MALFORMED_FUNCTION_CALL", "error", null },
            { "FINISH_REASON_UNSPECIFIED", "other", "FINISH_REASON_UNSPECIFIED" }, { "pause_turn", "other", "pause_turn" },
            { null, "not_reported", null }, { "", "not_reported", null }
        };
        for (String[] c : cases) {
            Assert.assertArrayEquals(String.valueOf(c[0]), new String[] { c[1], c[2] }, UtilsAi.normalizeFinishReason(c[0]));
        }
    }

    /**
     * Provider IDs are reduced to their lower case root.
     */
    @Test
    public void providerIds_areReducedToTheirLowerCaseRoot() {
        String[][] cases = { { "openai.responses", "openai" }, { "OpenAI/chat", "openai" }, { " anthropic ", "anthropic" }, { "google.generative-ai", "google" }, { "", null }, { null, null } };
        for (String[] c : cases) {
            Assert.assertEquals(String.valueOf(c[0]), c[1], UtilsAi.normalizeProvider(c[0]));
        }
    }

    /**
     * The vendor is read from the start of the model name.
     */
    @Test
    public void theVendor_isReadFromTheModelName() {
        String[][] cases = {
            { "gpt-4o-mini", "openai" }, { "o3-mini", "openai" }, { "openai/gpt-4.1", "openai" }, { "text-embedding-3-small", "openai" },
            { "claude-sonnet-4-5", "anthropic" }, { "us.anthropic.claude-3-5-sonnet-20240620-v1:0", "anthropic" },
            { "models/gemini-2.5-flash", "google" }, { "gemini/gemini-2.5-flash", "google" }, { "command-r-plus", "cohere" }, { "mistral-large-latest", "mistral" },
            { "Meta-Llama-3.1-8B-Instruct", "meta" }, { "deepseek-chat", "deepseek" }, { "grok-3", "xai" }, { "qwen2.5-72b", "alibaba" },
            { "my-fine-tune", null }, { null, null }
        };
        for (String[] c : cases) {
            Assert.assertEquals(String.valueOf(c[0]), c[1], UtilsAi.providerFromModel(c[0]));
        }
    }

    /**
     * A Bedrock name is read without its region or its ARN: these regions have the vendor's own prices.
     */
    @Test
    public void aBedrockName_isReadWithoutItsRegionOrArn() {
        String[] prefixes = {
            "us.", "eu.", "apac.", "global.",
            "arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.",
            "bedrock/arn:aws:bedrock:eu-west-1:123456789012:inference-profile/eu.",
            "arn:aws:bedrock:us-east-1::foundation-model/"
        };
        for (String prefix : prefixes) {
            String model = prefix + "anthropic.claude-sonnet-4-5-20250929-v1:0";
            Assert.assertEquals(prefix, "claude-sonnet-4-5-20250929", UtilsAi.normalizeModelKey(model));
            Assert.assertEquals(prefix, "anthropic", UtilsAi.providerFromModel(model));
            Assert.assertSame(prefix, UtilsAiCost.PRICES.get("claude-sonnet-4-5"), UtilsAiCost.findPrice(model, new HashMap<>()));
        }
    }

    /**
     * A Bedrock region with higher prices names only the vendor: the call has no price until the developer sets one.
     */
    @Test
    public void aBedrockRegionWithHigherPrices_namesOnlyTheVendor() {
        String[] prefixes = {
            "jp.", "au.", "in.", "ca.", "us-gov.", "bedrock/jp.",
            "arn:aws-us-gov:bedrock:us-gov-west-1:123456789012:inference-profile/us-gov."
        };
        for (String prefix : prefixes) {
            String model = prefix + "anthropic.claude-sonnet-4-5-20250929-v1:0";
            Assert.assertEquals(prefix, "anthropic", UtilsAi.providerFromModel(model));
            Assert.assertEquals(prefix, "unpriced_model", UtilsAiCost.calculateCost(model, UtilsAi.splitUsage(new AiUsage().setInput(5).setOutput(5)), new HashMap<>()).priced);
        }
    }

    /**
     * An ARN that names no model has no vendor and no price.
     */
    @Test
    public void anArnThatNamesNoModel_isUnknown() {
        String[] models = {
            "arn:aws:bedrock:us-east-1:123456789012:application-inference-profile/a1b2c3d4e5f6",
            "arn:aws:sagemaker:us-east-1:123456789012:endpoint"
        };
        for (String model : models) {
            Assert.assertNull(model, UtilsAi.providerFromModel(model));
            Assert.assertNull(model, UtilsAiCost.findPrice(model, new HashMap<>()));
        }
    }

    /**
     * A model name with many prefixes is read at once, however long it is: it can come from a user of the app or from a model
     * server.
     */
    @Test(timeout = 60_000)
    public void aNameWithManyPrefixes_isReadAtOnce() {
        Assert.assertEquals("gpt-4o", UtilsAi.normalizeModelKey(repeat("us.", 1_000_000) + "gpt-4o"));
        Assert.assertEquals("gpt-4o", UtilsAi.normalizeModelKey(repeat("arn:x/", 500_000) + "gpt-4o"));
    }

    /**
     * The kind of endpoint and its host are read from the base URL.
     */
    @Test
    public void theEndpointKindAndHost_areReadFromTheBaseUrl() {
        String[][] cases = {
            { "https://api.openai.com/v1", "vendor_direct", "api.openai.com" },
            { "https://api.anthropic.com", "vendor_direct", "api.anthropic.com" },
            { "https://us-central1-aiplatform.googleapis.com/v1", "vendor_direct", "us-central1-aiplatform.googleapis.com" },
            { "https://bedrock-runtime.us-east-1.amazonaws.com", "vendor_direct", "bedrock-runtime.us-east-1.amazonaws.com" },
            { "https://runtime.sagemaker.eu-west-1.amazonaws.com", "vendor_direct", "runtime.sagemaker.eu-west-1.amazonaws.com" },
            { "https://proxy.eu-west-1.amazonaws.com", "gateway", "proxy.eu-west-1.amazonaws.com" },
            { "https://my-res.openai.azure.com/openai", "azure_openai", "my-res.openai.azure.com" },
            { "https://x.cognitiveservices.azure.com", "azure_openai", "x.cognitiveservices.azure.com" },
            { "https://user:secret@ai-gateway.example.com:8443/v1?key=abc", "gateway", "ai-gateway.example.com" },
            { "http://localhost:11434/v1", "local_infra", "localhost" },
            { "localhost:11434/v1", "local_infra", "localhost" },
            { "api.openai.com/v1", "vendor_direct", "api.openai.com" },
            { "http://ollama.local", "local_infra", "ollama.local" },
            { "http://models.internal/v1", "local_infra", "models.internal" },
            { "http://10.1.2.3:8000", "local_infra", "10.1.2.3" },
            { "http://172.20.0.5", "local_infra", "172.20.0.5" },
            { "http://172.32.0.5", "gateway", "172.32.0.5" },
            { "http://192.168.0.7:8000", "local_infra", "192.168.0.7" },
            { "http://169.254.1.1", "local_infra", "169.254.1.1" },
            { "http://127.0.0.1:1234", "local_infra", "127.0.0.1" },
            { "http://[::1]:8000", "local_infra", "::1" },
            { "http://[fd12:3456::1]/v1", "local_infra", "fd12:3456::1" },
            { "http://[fe80::1]/v1", "local_infra", "fe80::1" },
            { "HTTPS://API.OPENAI.COM/v1", "vendor_direct", "api.openai.com" },
            { "http://[broken", "unknown", null },
            { null, "unknown", null },
            { "", "unknown", null }
        };
        for (String[] c : cases) {
            Assert.assertArrayEquals(String.valueOf(c[0]), new String[] { c[1], c[2] }, UtilsAi.classifyApiHost(c[0]));
        }
    }

    /**
     * Text is cut with the marker inside the cap, by characters, never inside a character made of two code units.
     */
    @Test
    public void text_isCutWithAMarkerInsideTheCap() {
        assertCut("hello", false, UtilsAi.cutText("hello", 5));
        assertCut("hell" + MARKER, true, UtilsAi.cutText("hello!", 5));
        assertCut(MARKER, true, UtilsAi.cutText("hello", 1));
        assertCut("ab\uD83D\uDE00" + MARKER, true, UtilsAi.cutText("ab\uD83D\uDE00cd", 4));
        assertCut("", false, UtilsAi.cutText("", 3));
    }

    /**
     * A preview keeps a plain text as it is and a JSON text trimmed while it fits.
     */
    @Test
    public void previews_keepPlainTextAndTrimJson() {
        assertCut("  plain text  ", false, UtilsAi.preview("  plain text  ", 200));
        Assert.assertNull(UtilsAi.preview(null, 200));
        Assert.assertNull(UtilsAi.preview("", 200));
        assertCut("{\"a\": [1, 2]}", false, UtilsAi.preview(" {\"a\": [1, 2]} ", 20));
        assertCut("{\"a\": \"" + MARKER, true, UtilsAi.preview("{\"a\": \"long value\"}", 8));
        assertCut(" {not json ", false, UtilsAi.preview(" {not json ", 20));
    }

    /**
     * Tool argument values are sent as text: a string as it is, any other value as JSON, nothing for a value JSON can not
     * hold.
     */
    @Test
    public void toolArgumentValues_areSentAsJsonText() {
        Map<String, Object> nested = new HashMap<>();
        nested.put("b", Arrays.asList(1, "x"));
        Assert.assertEquals("C-1042", UtilsAi.paramText("C-1042"));
        Assert.assertEquals("42", UtilsAi.paramText(42));
        Assert.assertEquals("true", UtilsAi.paramText(true));
        Assert.assertEquals("null", UtilsAi.paramText(null));
        Assert.assertEquals("{\"b\":[1,\"x\"]}", UtilsAi.paramText(nested));
        Assert.assertEquals("\u00e7ok", UtilsAi.paramText("\u00e7ok"));
        Assert.assertEquals("{\"url\":\"https://x.example/a\"}", UtilsAi.paramText(Collections.singletonMap("url", "https://x.example/a")));
        Assert.assertNull(UtilsAi.paramText(new Object()));
        Assert.assertNull(UtilsAi.paramText(Double.NaN));
        Assert.assertNull(UtilsAi.paramText(Collections.singletonMap("n", Double.NaN)));
    }

    /**
     * Names with commas keep the list readable, because the server splits the list at commas.
     */
    @Test
    public void namesWithCommas_keepTheListReadable() {
        Assert.assertEquals("search\uff0corders,refund", UtilsAi.joinNames(Arrays.asList("search,orders", "refund")));
    }

    /**
     * Token parts never add up to more than their total: each part is cut to what the earlier ones left.
     */
    @Test
    public void usageParts_neverAddUpToMoreThanTheirTotal() {
        UtilsAi.UsageSplit split = UtilsAi.splitUsage(new AiUsage().setInput(100).setOutput(10).setCacheRead(80).setCacheWrite(30).setReasoning(4).setOutputAudio(9));
        Map<String, Object> expected = new HashMap<>();
        expected.put("usage_input", 100L);
        expected.put("usage_input_fresh", 0L);
        expected.put("usage_cache_read", 80L);
        expected.put("usage_cache_write", 20L);
        expected.put("usage_output", 10L);
        expected.put("usage_reasoning", 4L);
        expected.put("usage_output_audio", 6L);
        expected.put("usage_output_text", 0L);
        expected.put("usage_total", 110L);
        Assert.assertEquals(expected, split.asFields());
        Assert.assertTrue(split.clamped);

        UtilsAi.UsageSplit whole = UtilsAi.splitUsage(new AiUsage().setInput(10).setOutput(5).setCacheRead(0));
        Map<String, Object> expectedWhole = new HashMap<>();
        expectedWhole.put("usage_input", 10L);
        expectedWhole.put("usage_input_fresh", 10L);
        expectedWhole.put("usage_cache_read", 0L);
        expectedWhole.put("usage_output", 5L);
        expectedWhole.put("usage_total", 15L);
        Assert.assertEquals(expectedWhole, whole.asFields());
        Assert.assertFalse(whole.clamped);

        Assert.assertFalse(UtilsAi.splitUsage(new AiUsage()).reported);
        Assert.assertFalse(UtilsAi.splitUsage(null).reported);
    }

    /**
     * Model keys lose vendor and region prefixes and version suffixes.
     */
    @Test
    public void modelKeys_loseVendorAndRegionPrefixesAndVersionSuffixes() {
        String[][] cases = {
            { "gpt-4o-mini-2024-07-18", "gpt-4o-mini-2024-07-18" }, { "openai/gpt-4o", "gpt-4o" },
            { "us.anthropic.claude-3-5-sonnet-20240620-v1:0", "claude-3-5-sonnet-20240620" }, { "models/gemini-2.5-flash", "gemini-2.5-flash" },
            { "gemini/gemini-2.5-flash", "gemini-2.5-flash" },
            { "Azure/GPT-4o", "gpt-4o" }, { "llama3:8", "llama3" }
        };
        for (String[] c : cases) {
            Assert.assertEquals(c[0], c[1], UtilsAi.normalizeModelKey(c[0]));
        }
    }

    /**
     * The longest matching price wins, and prices of the developer merge into the table's.
     */
    @Test
    public void theLongestMatchingPriceWins_andDeveloperPricesMerge() {
        Map<String, AiModelPrice> none = new HashMap<>();
        Assert.assertEquals(0.15, UtilsAiCost.findPrice("gpt-4o-mini-2024-07-18", none).input, 0);
        Assert.assertEquals(2.5, UtilsAiCost.findPrice("gpt-4o-2024-11-20", none).input, 0);
        Assert.assertNull(UtilsAiCost.findPrice("unknown-model", none));

        Map<String, AiModelPrice> contract = Collections.singletonMap("gpt-4o", new AiModelPrice().setInputPerMillion(2.0));
        UtilsAiCost.Price merged = UtilsAiCost.findPrice("gpt-4o-2024-11-20", contract);
        Assert.assertEquals(2.0, merged.input, 0);
        Assert.assertEquals(10, merged.output, 0);
        Assert.assertEquals(1.25, merged.cacheRead, 0);

        Map<String, AiModelPrice> custom = Collections.singletonMap("my-model", new AiModelPrice().setOutputPerMillion(4.0));
        UtilsAiCost.Price own = UtilsAiCost.findPrice("my-model-v2", custom);
        Assert.assertEquals(0, own.input, 0);
        Assert.assertEquals(4.0, own.output, 0);
    }

    /**
     * A dated, numbered or named version of a model costs what the model costs.
     */
    @Test
    public void aVersionOfAModel_hasThePriceOfTheModel() {
        Object[][] cases = {
            { "gpt-4o-2024-08-06", 2.5, 10.0 }, { "gemini-2.5-flash-preview-05-20", 0.3, 2.5 }, { "claude-sonnet-4-5@20250929", 3.0, 15.0 },
            { "us.anthropic.claude-sonnet-4-5-20250929-v1:0", 3.0, 15.0 }, { "claude-sonnet-4-5-v2.1", 3.0, 15.0 }, { "o1-preview", 15.0, 60.0 },
            { "gpt-5-codex", 1.25, 10.0 }, { "gpt-5.1-codex-max", 1.25, 10.0 }, { "gpt-5-chat-latest", 1.25, 10.0 },
            { "gpt-5-search-api-2025-10-14", 1.25, 10.0 }, { "gpt-4o-audio-preview", 2.5, 10.0 }, { "gemini-3.1-pro-preview-customtools", 2.0, 12.0 },
            { "gemini-2.0-flash-exp", 0.1, 0.4 }, { "gemini-2.0-flash-001", 0.1, 0.4 }, { "command-r-08-2024", 0.15, 0.6 },
            { "OpenAI/GPT-4o-Mini-2024-07-18", 0.15, 0.6 }
        };
        for (Object[] c : cases) {
            assertRates((String) c[0], new HashMap<>(), (Double) c[1], (Double) c[2]);
        }
    }

    /**
     * Another variant can cost many times more or less, so it has no price until the developer sets one.
     */
    @Test
    public void aVariantWithoutAPriceOfItsOwn_isNotPricedAsItsShorterName() {
        String[] models = {
            "o1-mini", "gpt-4o-prod", "gpt-4o-", "gpt-4o2", "gpt-5-32k", "gpt-4.1-2", "gpt-4.1-10", "gpt-4o-2024-08", "gpt-4o-123456789",
            "claude-opus-4-1-2", "claude-sonnet-4-5-6@20250929", "openai/", ""
        };
        for (String model : models) {
            Assert.assertNull(model, UtilsAiCost.findPrice(model, new HashMap<>()));
            Assert.assertEquals(model, "unpriced_model", UtilsAiCost.calculateCost(model, UtilsAi.splitUsage(new AiUsage().setInput(5).setOutput(5)), new HashMap<>()).priced);
        }
    }

    /**
     * A name with many versions is read at once, however long it is: it can come from a user of the app or from a model
     * server.
     */
    @Test(timeout = 60_000)
    public void aNameWithManyVersions_isReadAtOnce() {
        for (String version : new String[] { "-2024-08-06", "-08-06", "-12345678", "-v1", "-v1.2:3", "-preview" }) {
            String name = "gpt-4o" + repeat(version, 20_000);
            assertRates(name, new HashMap<>(), 2.5, 10.0);
            Assert.assertNull(version, UtilsAiCost.findPrice(name + "X", new HashMap<>()));
        }
        assertRates("gpt-4o-v1" + repeat(".1", 50_000), new HashMap<>(), 2.5, 10.0);
        Assert.assertNull(UtilsAiCost.findPrice("gpt-4o-v1" + repeat(".1", 50_000) + ".", new HashMap<>()));
    }

    /**
     * Every name in the price table is the one its models are looked up with.
     */
    @Test
    public void everyNameInThePriceTable_isAlreadyNormalized() {
        for (String name : UtilsAiCost.PRICES.keySet()) {
            Assert.assertEquals(name, UtilsAi.normalizeModelKey(name));
        }
    }

    /**
     * The name that matches the most of a model decides, a developer's before the table's, and the first one given wins
     * between two that match the same.
     */
    @Test
    public void theMostExactName_decidesBetweenDeveloperPricesAndTheTable() {
        Object[][] cases = {
            { "gpt-5.3-2026-02-10", 7.0, 8.0, "gpt-5.3", 7.0, 8.0 },
            { "gpt-4o-prod", 7.0, 8.0, "gpt-4o", 7.0, 8.0 },
            { "gpt-5-mini", 0.25, 2.0, "gpt-5", 7.0, 8.0 },
            { "gpt-5-mini-2025-08-07", 0.25, 2.0, "gpt-5", 7.0, 8.0 },
            { "openai/gpt-5-mini-2025-08-07", 0.25, 2.0, "openai/gpt-5", 7.0, 8.0 },
            { "gpt-5-mini-2025-08-07", 7.0, 8.0, "gpt-5-mini-2025", 7.0, 8.0 },
            { "gpt-4o-2024-08-06", 7.0, 8.0, "gpt-4o", 1.0, 2.0, "gpt-4o-2024", 3.0, 4.0, "gpt-4o-2024-08-06", 7.0, 8.0 },
            { "gpt-5.3", 7.0, 8.0, "openai/gpt-5.3", 7.0, 8.0 },
            { "gpt-5.3-2026-02-10", 7.0, 8.0, "OpenAI/GPT-5.3", 7.0, 8.0 },
            { "azure/gpt-5.3", 7.0, 8.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "azure/gpt-5.3-2026-02-10", 7.0, 8.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "gpt-5.3", 1.0, 2.0, "openai/gpt-5.3", 1.0, 2.0, "azure/gpt-5.3", 7.0, 8.0 },
            { "My-Model-2", 7.0, 8.0, "My-Model", 7.0, 8.0 },
            { "openai/house-model", 7.0, 8.0, "openai/", 7.0, 8.0 },
            { "gpt-4o-2024-08-06", 2.5, 10.0, "openai/", 7.0, 8.0 }
        };
        for (Object[] c : cases) {
            Map<String, AiModelPrice> prices = new LinkedHashMap<>();
            for (int i = 3; i < c.length; i += 3) {
                prices.put((String) c[i], new AiModelPrice().setInputPerMillion((Double) c[i + 1]).setOutputPerMillion((Double) c[i + 2]));
            }
            assertRates((String) c[0], prices, (Double) c[1], (Double) c[2]);
        }
        Assert.assertNull(UtilsAiCost.findPrice("other-model", Collections.singletonMap("openai/", new AiModelPrice().setInputPerMillion(7.0))));
    }

    /**
     * The rates a developer price leaves out come from the table, also when its name is dated, prefixed or capitalized.
     */
    @Test
    public void theRatesADeveloperPriceLeavesOut_comeFromTheTable() {
        String[][] cases = {
            { "openai/gpt-4o", "openai/gpt-4o" }, { "openai/gpt-4o", "gpt-4o-2024-11-20" }, { "gpt-4o-2024-08-06", "gpt-4o-2024-08-06" },
            { "GPT-4o", "gpt-4o" }, { "GPT-4o", "GPT-4o" }, { "gpt-4o", "gpt-4o-prod" }, { "gpt-4o-", "gpt-4o-2024-11-20" }
        };
        for (String[] c : cases) {
            Map<String, AiModelPrice> prices = Collections.singletonMap(c[0], new AiModelPrice().setOutputPerMillion(8.0));
            UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost(c[1], UtilsAi.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000)), prices);
            assertCosts(map("cost_input", 2.5, "cost_output", 8.0, "cost_total", 10.5), cost.fields());
        }
    }

    /**
     * A rate a developer price leaves out is 0 only for a model that the table does not know.
     */
    @Test
    public void aRateLeftOut_is0OnlyForAModelTheTableDoesNotKnow() {
        Map<String, AiModelPrice> prices = Collections.singletonMap("gpt-5.3", new AiModelPrice().setOutputPerMillion(8.0));
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost("gpt-5.3-2026-02-10", UtilsAi.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000)), prices);
        assertCosts(map("cost_input", 0.0, "cost_output", 8.0, "cost_total", 8.0), cost.fields());
    }

    /**
     * An output count nobody reported is left out with its parts and its cost, and the input is priced.
     */
    @Test
    public void aMissingOutputCount_leavesItsPartsAndItsCostOut_andPricesTheInput() {
        UtilsAi.UsageSplit split = UtilsAi.splitUsage(new AiUsage().setInput(1000).setCacheRead(400).setReasoning(7).setOutputAudio(3));

        assertCounts(split, "usage_input", 1000, "usage_input_fresh", 600, "usage_cache_read", 400, "usage_total", 1000);
        Assert.assertTrue(split.reported);
        Assert.assertFalse(split.clamped);
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost("gpt-4o", split, new HashMap<>());
        Assert.assertEquals("priced", cost.priced);
        assertCosts(map("cost_input", 0.0015, "cost_cache_read", 0.0005, "cost_total", 0.002, "cost_cache_saved", 0.0005), cost.fields());
    }

    /**
     * Without an input count there is no cost, and the input's parts are left out.
     */
    @Test
    public void aMissingInputCount_leavesTheCallWithoutACost() {
        UtilsAi.UsageSplit split = UtilsAi.splitUsage(new AiUsage().setOutput(50).setReasoning(20).setCacheRead(5).setInputAudio(4));

        assertCounts(split, "usage_output", 50, "usage_reasoning", 20, "usage_output_text", 30, "usage_total", 50);
        Assert.assertTrue(split.reported);
        Assert.assertFalse(split.clamped);
        for (String model : new String[] { "gpt-4o", "no-such-model" }) {
            UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost(model, split, new HashMap<>());
            Assert.assertEquals(model, "no_usage", cost.priced);
            Assert.assertTrue(model, cost.fields().isEmpty());
        }
    }

    /**
     * A reported count of 0 is a count.
     */
    @Test
    public void aReportedCountOf0_isACount() {
        UtilsAi.UsageSplit split = UtilsAi.splitUsage(new AiUsage().setInput(10).setOutput(0));

        assertCounts(split, "usage_input", 10, "usage_input_fresh", 10, "usage_output", 0, "usage_total", 10);
        assertCosts(map("cost_input", 0.000_025, "cost_output", 0.0, "cost_total", 0.000_025), UtilsAiCost.calculateCost("gpt-4o", split, new HashMap<>()).fields());
    }

    /**
     * A reasoning rate of 0 bills the reasoning tokens at 0 instead of as output, also when it replaces the table's.
     */
    @Test
    public void aReasoningRateOf0_billsReasoningAt0() {
        UtilsAi.UsageSplit split = UtilsAi.splitUsage(new AiUsage().setInput(1_000_000).setOutput(1_000_000).setReasoning(400_000));

        Map<String, AiModelPrice> free = Collections.singletonMap("m", new AiModelPrice().setInputPerMillion(1.0).setOutputPerMillion(2.0).setReasoningPerMillion(0.0));
        assertCosts(map("cost_input", 1.0, "cost_output", 1.2, "cost_total", 2.2), UtilsAiCost.calculateCost("m", split, free).fields());
        Map<String, AiModelPrice> tableRateReplaced = Collections.singletonMap("gemini-2.5-flash", new AiModelPrice().setReasoningPerMillion(0.0));
        assertCosts(map("cost_input", 0.3, "cost_output", 1.5, "cost_total", 1.8), UtilsAiCost.calculateCost("gemini-2.5-flash", split, tableRateReplaced).fields());
    }

    /**
     * A model or a user can write any text, so a text is JSON up to 100 levels and with numbers of 100 digits: more than that
     * could exhaust the stack or block the app. The preview of JSON is trimmed, the one of any other text is not.
     */
    @Test(timeout = 60_000)
    public void aText_isJsonUpTo100Levels_andNumbersOf100Digits() {
        Object[][] cases = {
            { "{\"a\": [1, -2.5e+3, true, false, null, \"x\"]}", true },
            { repeat("[", 100) + repeat("]", 100), true },
            { repeat("[", 101) + repeat("]", 101), false },
            { repeat("{\"a\":", 101) + "1" + repeat("}", 101), false },
            { "[" + repeat("\"[{\",", 500) + "1]", true },
            { "[" + repeat("\"\\\"[[\",", 500) + "1]", true },
            { "[" + repeat("[],", 500) + "1]", true },
            { "[" + repeat("7", 100) + "]", true },
            { "[" + repeat("7", 101) + "]", false },
            { "[-0." + repeat("7", 100) + "]", false },
            { "[" + repeat("7", 3_000_000) + "]", false },
            { "[\"" + repeat("7", 5000) + "\"]", true },
            { repeat("[", 100_000), false },
            { "['\"'," + repeat("[", 100_000), false },
            { "[/*\"*/" + repeat("[", 100_000), false },
            { "[#\"\n" + repeat("[", 100_000), false },
            { "[1] [2]", false },
            { "[\"open", false },
            { "[\"open\\", false },
            { "{a: 1}", false },
            { "not json", false }
        };
        for (Object[] c : cases) {
            String text = (String) c[0];
            String preview = UtilsAi.preview(" " + text, 10_000_000).text;
            Assert.assertEquals(text.substring(0, Math.min(12, text.length())), (Boolean) c[1] ? text : " " + text, preview);
        }
    }

    /**
     * A value the app nested deeper than 100 levels, one that holds itself and a number of more than 100 digits have no text;
     * nothing is thrown.
     */
    @Test(timeout = 60_000)
    public void valuesTooDeepOrTooLongToBeJson_haveNoText() throws JSONException {
        Assert.assertEquals(repeat("[", 100) + repeat("]", 100), UtilsAi.paramText(nested(100)));
        Assert.assertEquals(repeat("[", 100) + repeat("]", 100), UtilsAi.paramText(new JSONArray(repeat("[", 100) + repeat("]", 100))));
        Assert.assertNull(UtilsAi.paramText(nested(101)));
        Assert.assertNull(UtilsAi.paramText(nested(100_000)));
        JSONObject deep = new JSONObject();
        for (int i = 0; i < 100_000; i++) {
            deep = new JSONObject().put("a", deep);
        }
        Assert.assertNull(UtilsAi.paramText(deep));
        JSONObject itself = new JSONObject();
        itself.put("a", itself).put("b", itself);
        Assert.assertNull(UtilsAi.paramText(itself));
        List<Object> list = new ArrayList<>();
        list.add(list);
        list.add(list);
        Assert.assertNull(UtilsAi.paramText(list));
        BigInteger digits100 = new BigInteger(repeat("7", 100));
        Assert.assertEquals(repeat("7", 100), UtilsAi.paramText(digits100));
        Assert.assertEquals("[" + repeat("7", 100) + ",0.5]", UtilsAi.paramText(Arrays.asList(digits100, new BigDecimal("0.5"))));
        Assert.assertNull(UtilsAi.paramText(digits100.multiply(BigInteger.TEN)));
        Assert.assertNull(UtilsAi.paramText(new BigDecimal("0." + repeat("7", 101))));
        Assert.assertNull(UtilsAi.paramText(new BigDecimal("1e400")));
        Assert.assertNull(UtilsAi.paramText(BigInteger.ONE.shiftLeft(3_000_000)));
    }

    /**
     * A map of the app that throws while it is read, as one that another thread changes does, has no text.
     */
    @Test
    public void aMapThatThrowsWhileItIsRead_hasNoText() {
        Map<String, Object> changing = new HashMap<String, Object>() {
            @Override
            public Set<Entry<String, Object>> entrySet() {
                throw new ConcurrentModificationException();
            }
        };
        Assert.assertNull(UtilsAi.paramText(changing));
        Assert.assertNull(UtilsAi.paramText(Collections.singletonList(changing)));
    }

    /**
     * A JSON object with an empty value keeps it, the same list twice is no list that holds itself, and a name that is not a
     * text is written as one.
     */
    @Test
    public void jsonValues_areWrittenWithTheirEmptyValues() throws JSONException {
        List<Object> twice = Arrays.asList(1, 2);
        Assert.assertEquals("{\"a\":null}", UtilsAi.paramText(new JSONObject().put("a", JSONObject.NULL)));
        Assert.assertEquals("[null,{\"b\":[1.5,true]}]", UtilsAi.paramText(new JSONArray().put(JSONObject.NULL).put(new JSONObject().put("b", new JSONArray().put(1.5).put(true)))));
        Assert.assertEquals("[[1,2],[1,2]]", UtilsAi.paramText(Arrays.asList(twice, twice)));
        Assert.assertEquals("{\"7\":[2,3]}", UtilsAi.paramText(Collections.singletonMap(7, new int[] { 2, 3 })));
    }

    /**
     * The first gpt-4o costs twice as much as the ones after it, and its cached input has no discount.
     */
    @Test
    public void theFirstGpt4o_hasItsOwnPrice() {
        AiUsage usage = new AiUsage().setInput(1_000_000).setOutput(1_000_000).setCacheRead(400_000);
        for (String model : new String[] { "gpt-4o-2024-05-13", "azure/gpt-4o-2024-05-13" }) {
            UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost(model, UtilsAi.splitUsage(usage), new HashMap<>());
            assertCosts(map("cost_input", 3.0, "cost_cache_read", 2.0, "cost_output", 15.0, "cost_total", 20.0), cost.fields());
        }
    }

    /**
     * The current models have the prices of the shared list, a rate the vendor does not have is left out.
     */
    @Test
    public void aCurrentModel_hasItsListedPrice() {
        Object[][] cases = {
            { "gpt-6.2-sol", 2.0, 10.0, 0.1, 2.5, null },
            { "gpt-5.6", 5.0, 30.0, 0.5, 6.25, null },
            { "o1-pro", 150.0, 600.0, null, null, null },
            { "gpt-4-0613", 30.0, 60.0, null, null, null },
            { "gpt-4-0125-preview", 10.0, 30.0, null, null, null },
            { "claude-opus-5-6", 4.0, 20.0, 0.2, 5.0, null },
            { "claude-opus-5-6-20261201", 4.0, 20.0, 0.2, 5.0, null },
            { "us.anthropic.claude-haiku-5-5-v1:0", 0.1, 0.5, 0.01, 0.125, null },
            { "gemini-4-carbon", 4.0, 20.0, 0.2, null, 20.0 },
            { "gemini/gemini-3.8-flash", 0.75, 3.75, 0.075, null, 3.75 },
            { "command-r-plus-08-2024", 2.5, 10.0, null, null, null }
        };
        for (Object[] c : cases) {
            UtilsAiCost.Price price = UtilsAiCost.findPrice((String) c[0], new HashMap<>());
            Assert.assertNotNull((String) c[0], price);
            Object[] rates = { price.input, price.output, price.cacheRead, price.cacheWrite, price.reasoning };
            Assert.assertArrayEquals((String) c[0], Arrays.copyOfRange(c, 1, c.length), rates);
        }
    }

    /**
     * A model that is not listed yet has no price, not the one of the model before it.
     */
    @Test
    public void aModelThatIsNotListedYet_isNotPricedAsTheOneBeforeIt() {
        String[] models = { "claude-opus-5-7", "claude-fable-5-3", "gpt-5.7", "gpt-6-sol-2", "gpt-4-32k", "jp.anthropic.claude-opus-5-6-v1:0" };
        for (String model : models) {
            Assert.assertNull(model, UtilsAiCost.findPrice(model, new HashMap<>()));
        }
    }

    /**
     * Cached input costs the input rate where the vendor gives no discount.
     */
    @Test
    public void cachedInput_costsTheInputRate_whereTheVendorGivesNoDiscount() {
        AiUsage usage = new AiUsage().setInput(1_000_000).setOutput(0).setCacheRead(1_000_000);
        for (String model : new String[] { "gpt-5.4-pro", "gpt-5.5-pro" }) {
            UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost(model, UtilsAi.splitUsage(usage), new HashMap<>());
            assertCosts(map("cost_input", 0.0, "cost_cache_read", 30.0, "cost_output", 0.0, "cost_total", 30.0), cost.fields());
        }
    }

    /**
     * The price table has the models and rates of the shared price list.
     */
    @Test
    public void thePriceTable_hasTheModelsOfThePriceList() {
        Assert.assertEquals(134, UtilsAiCost.PRICES.size());
        UtilsAiCost.Price flash = UtilsAiCost.findPrice("gemini-2.5-flash", new HashMap<>());
        Assert.assertEquals(0.3, flash.input, 0);
        Assert.assertEquals(2.5, flash.output, 0);
        Assert.assertEquals(0.03, flash.cacheRead, 0);
        Assert.assertEquals(2.5, flash.reasoning, 0);
        UtilsAiCost.Price command = UtilsAiCost.findPrice("command-a-03-2025", new HashMap<>());
        Assert.assertEquals(2.5, command.input, 0);
        Assert.assertNull(command.cacheRead);
    }

    /**
     * Cost parts bill each token once.
     */
    @Test
    public void costParts_billEachTokenOnce() {
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost("gpt-4o-mini-2024-07-18", UtilsAi.splitUsage(new AiUsage().setInput(1200).setOutput(310).setCacheRead(1024)), new HashMap<>());
        Assert.assertEquals("priced", cost.priced);
        assertCosts(map("cost_input", 0.0000264, "cost_cache_read", 0.0000768, "cost_output", 0.000186, "cost_total", 0.0002892, "cost_cache_saved", 0.0000768), cost.fields());
    }

    /**
     * Cache writes are a part of the input, not an extra.
     */
    @Test
    public void cacheWrites_areAPartOfTheInputNotAnExtra() {
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost("claude-sonnet-4-5", UtilsAi.splitUsage(new AiUsage().setInput(10_000).setOutput(1_000).setCacheWrite(8_000)), new HashMap<>());
        assertCosts(map("cost_input", 0.006, "cost_cache_write", 0.03, "cost_output", 0.015, "cost_total", 0.051), cost.fields());
    }

    /**
     * Reasoning has a rate of its own only where the model has one.
     */
    @Test
    public void reasoning_hasItsOwnRateOnlyWhereTheModelHasOne() {
        UtilsAiCost.CostResult gemini = UtilsAiCost.calculateCost("gemini-2.5-flash", UtilsAi.splitUsage(new AiUsage().setInput(1000).setOutput(1000).setReasoning(600)), new HashMap<>());
        assertCosts(map("cost_input", 0.0003, "cost_output", 0.001, "cost_reason", 0.0015, "cost_total", 0.0028), gemini.fields());
        UtilsAiCost.CostResult o3 = UtilsAiCost.calculateCost("o3-mini", UtilsAi.splitUsage(new AiUsage().setInput(1000).setOutput(1000).setReasoning(600)), new HashMap<>());
        Assert.assertFalse(o3.fields().containsKey("cost_reason"));
    }

    /**
     * Audio and image input tokens have no rate of their own, so they are billed at the text rate, and the fresh input count
     * still leaves them out.
     */
    @Test
    public void audioAndImageInput_isBilledAtTheTextRate() {
        UtilsAi.UsageSplit usage = UtilsAi.splitUsage(new AiUsage().setInput(100).setOutput(5).setCacheRead(20).setInputAudio(30).setInputImage(10));
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost("gpt-4o", usage, new HashMap<>());
        Assert.assertEquals("priced_modality_approx", cost.priced);
        assertCosts(map("cost_input", 0.0002, "cost_cache_read", 0.000025, "cost_output", 0.00005, "cost_total", 0.000275, "cost_cache_saved", 0.000025), cost.fields());
        Assert.assertEquals(40, usage.fresh);
    }

    /**
     * The cost marker says why a cost is missing.
     */
    @Test
    public void theCostMarker_saysWhyACostIsMissing() {
        Map<String, AiModelPrice> none = new HashMap<>();
        Assert.assertEquals("no_usage", UtilsAiCost.calculateCost("gpt-4o", UtilsAi.splitUsage(new AiUsage()), none).priced);
        Assert.assertEquals("unpriced_model", UtilsAiCost.calculateCost(null, UtilsAi.splitUsage(new AiUsage().setInput(5).setOutput(5)), none).priced);
        Assert.assertEquals("unpriced_model", UtilsAiCost.calculateCost("my-model", UtilsAi.splitUsage(new AiUsage().setInput(5).setOutput(5)), none).priced);
        Assert.assertEquals("priced_modality_approx", UtilsAiCost.calculateCost("gpt-4o", UtilsAi.splitUsage(new AiUsage().setInput(50).setOutput(5).setInputAudio(20)), none).priced);
        Assert.assertEquals(0, UtilsAiCost.calculateCost("gpt-4o", UtilsAi.splitUsage(new AiUsage()), none).fields().size());
    }

    /**
     * Provider metadata values become JSON values; a value JSON can not hold gives null.
     */
    @Test
    public void providerMetadataValues_becomeJsonValues() throws Exception {
        Assert.assertEquals("fp_1", UtilsAi.jsonValue("fp_1"));
        Assert.assertEquals(3, UtilsAi.jsonValue(3));
        Assert.assertEquals(org.json.JSONObject.NULL, UtilsAi.jsonValue(null));
        Assert.assertEquals("{\"a\":[1,true]}", UtilsAi.jsonValue(Collections.singletonMap("a", Arrays.asList(1, true))).toString());
        Assert.assertNull(UtilsAi.jsonValue(new Object()));
        Assert.assertNull(UtilsAi.jsonValue(Double.POSITIVE_INFINITY));
    }

    /**
     * Asserts the exact set of usage fields and their values.
     */
    private static void assertCounts(UtilsAi.UsageSplit split, Object... expected) {
        Map<String, Object> counts = new HashMap<>();
        for (int i = 0; i < expected.length; i += 2) {
            counts.put((String) expected[i], ((Integer) expected[i + 1]).longValue());
        }
        Assert.assertEquals(counts, split.asFields());
    }

    /**
     * Asserts the input and output rate a model is priced with.
     */
    private static void assertRates(String model, Map<String, AiModelPrice> prices, double input, double output) {
        String name = model.length() > 60 ? model.substring(0, 60) : model;
        UtilsAiCost.Price price = UtilsAiCost.findPrice(model, prices);
        Assert.assertNotNull(name + " has a price", price);
        Assert.assertEquals(name, input, price.input, 0);
        Assert.assertEquals(name, output, price.output, 0);
    }

    /**
     * Lists inside lists, as many as the levels.
     */
    private static Object nested(int levels) {
        List<Object> value = Collections.emptyList();
        for (int i = 1; i < levels; i++) {
            value = Collections.singletonList(value);
        }
        return value;
    }

    /**
     * A text repeated.
     */
    private static String repeat(String text, int times) {
        StringBuilder out = new StringBuilder(text.length() * times);
        for (int i = 0; i < times; i++) {
            out.append(text);
        }
        return out.toString();
    }

    /**
     * Asserts a cut text and whether it was cut.
     */
    private static void assertCut(String text, boolean truncated, UtilsAi.CutText cut) {
        Assert.assertNotNull(cut);
        Assert.assertEquals(text, cut.text);
        Assert.assertEquals(truncated, cut.truncated);
    }

    /**
     * A map of cost names and values, in their order.
     */
    private static Map<String, Double> map(Object... pairs) {
        Map<String, Double> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Double) pairs[i + 1]);
        }
        return map;
    }

    /**
     * Asserts the cost fields, each within a relative billionth.
     */
    private static void assertCosts(Map<String, Double> expected, Map<String, Object> actual) {
        Assert.assertEquals(expected.keySet(), actual.keySet());
        for (Map.Entry<String, Double> entry : expected.entrySet()) {
            Assert.assertEquals(entry.getKey(), entry.getValue(), ((Number) actual.get(entry.getKey())).doubleValue(), entry.getValue() * 1e-9);
        }
    }
}
