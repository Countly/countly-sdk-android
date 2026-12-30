package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.android.sdk.ai.AiFeedback;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiModelPrice;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiRating;
import ly.count.android.sdk.ai.AiRequestConfig;
import ly.count.android.sdk.ai.AiStatus;
import ly.count.android.sdk.ai.AiToolCall;
import ly.count.android.sdk.ai.AiToolRun;
import ly.count.android.sdk.ai.AiToolType;
import ly.count.android.sdk.ai.AiUsage;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * AI observability: the four AI events a call records, field for field, and what makes the SDK leave a call or a value out.
 * The events are read from the request the SDK builds from its event queue.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleAiTests {
    private static final String INTERACTION = "[CLY]_llm_interaction";
    private static final String TOOL_USED = "[CLY]_llm_tool_used";
    private static final String PARAM = "[CLY]_llm_tool_usage_parameter";
    private static final String FEEDBACK = "[CLY]_llm_interaction_feedback";
    private static final List<String> AI_KEYS = Arrays.asList(INTERACTION, TOOL_USED, PARAM, FEEDBACK);
    private static final List<String> ENVELOPE = Arrays.asList("event_id", "run_id", "schema_version", "sdk_version", "sdk_core_version", "sdk_adapter", "environment", "source", "thread_id", "tags");
    private static final String MARKER = "\u2026";

    private Countly countly;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
    }

    @After
    public void tearDown() {
        if (countly != null) {
            countly.halt();
        }
        TestUtils.getCountlyStore().clear();
    }

    /**
     * A model call becomes one interaction event that carries the contract fields: the envelope, the normalized names, the
     * split usage and the disjoint cost parts, and nothing that was not measured.
     */
    @Test
    public void modelCall_becomesOneInteractionEventWithTheContractFields() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setSource("chat");
        init(config);

        AiPromptInfo info = countly.ai().recordInteraction(interaction());

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(events));
        JSONObject event = events.get(0);
        JSONObject segmentation = event.getJSONObject("segmentation");
        Assert.assertNotNull(info);
        Assert.assertEquals(segmentation.getString("run_id"), info.getRunId());
        Assert.assertEquals(segmentation.getString("event_id"), info.getEventId());
        Assert.assertNotEquals(UUID.fromString(info.getRunId()), UUID.fromString(info.getEventId()));
        Assert.assertEquals(0, info.getGenerationIndex());
        Assert.assertEquals("openai", info.getProvider());
        Assert.assertEquals("gpt-4o-mini-2024-07-18", info.getModel());
        Assert.assertEquals(AiStatus.SUCCESS, info.getStatus());
        Assert.assertEquals("support-chat-91c2", info.getThreadId());

        Map<String, Object> expected = TestUtils.map(
            "event_id", info.getEventId(),
            "run_id", info.getRunId(),
            "schema_version", 2,
            "sdk_version", TestUtils.SDK_VERSION,
            "sdk_core_version", TestUtils.SDK_VERSION,
            "sdk_adapter", "manual",
            "environment", "production",
            "source", "chat",
            "thread_id", "support-chat-91c2",
            "prompt_id", info.getEventId(),
            "parent_event_key", INTERACTION,
            "generation_index", 0,
            "model", "gpt-4o-mini-2024-07-18",
            "provider", "openai",
            "api_host_type", "vendor_direct",
            "api_host", "api.openai.com",
            "status", "success",
            "finish_reason", "tool_calls",
            "usage_state", "reported",
            "cost_priced", "priced",
            "latency_total", 1840,
            "run_latency_total", 1840,
            "latency_ttft", 420,
            "usage_input", 1200,
            "usage_input_fresh", 176,
            "usage_cache_read", 1024,
            "usage_output", 310,
            "usage_total", 1510,
            "tools_requested", "search_orders",
            "tool_request_count", 1);
        expected.putAll(sampleCosts());
        assertSegmentation(expected, segmentation);
        Assert.assertEquals(1, event.getInt("count"));
        Assert.assertFalse(event.has("peid"));
        Assert.assertFalse(event.has("dur"));
    }

    /**
     * Observability level 1 adds one tool event for each tool call, under the interaction.
     */
    @Test
    public void level1_addsOneEventForEachToolCall() throws JSONException {
        initWithLevel(1, null);
        List<AiToolCall> tools = Arrays.asList(
            new AiToolCall("search_orders").setCallId("call_7Qx2").setArguments(TestUtils.map("q", 1)).setStatus(AiStatus.SUCCESS).setLatencyMs(95.0),
            new AiToolCall("refund").setType(AiToolType.MCP_TOOL_CALL),
            new AiToolCall("search_orders").setCallId("call_8"));

        AiPromptInfo info = countly.ai().recordInteraction(interaction().setTools(tools));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, TOOL_USED), keys(events));
        JSONObject parent = byKey(events, INTERACTION).get(0);
        Assert.assertEquals("search_orders,refund", parent.getString("tools_requested"));
        Assert.assertEquals(3, parent.getInt("tool_request_count"));
        List<JSONObject> rows = byKey(events, TOOL_USED);
        for (JSONObject row : rows) {
            Assert.assertEquals(info.getRunId(), row.getString("run_id"));
            Assert.assertEquals("support-chat-91c2", row.getString("thread_id"));
            Assert.assertNotEquals(info.getEventId(), row.getString("event_id"));
            Assert.assertNotNull(UUID.fromString(row.getString("event_id")));
        }
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "call_7Qx2", "type", "function_call", "status", "success", "latency", 95), withoutEnvelope(rows.get(0)));
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "refund", "type", "mcp_tool_call", "status", "unknown"), withoutEnvelope(rows.get(1)));
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "call_8", "type", "function_call", "status", "unknown"), withoutEnvelope(rows.get(2)));
    }

    /**
     * Observability level 2 adds one event for each argument value, and the text previews, each cut to its cap with the
     * marker inside it.
     */
    @Test
    public void level2_addsArgumentValuesAndTextPreviews() throws JSONException {
        initWithLevel(2, config -> config.ai.setTextPreviewLength(12).setParamValueLength(8));
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("customer_id", "C-1042");
        arguments.put("filters", TestUtils.map("open", true));
        List<AiToolCall> tools = Arrays.asList(new AiToolCall("search_orders").setCallId("c1").setArguments(arguments), new AiToolCall("lookup").setArgument("plain-input"));

        AiPromptInfo info = countly.ai().recordInteraction(interaction().setTools(tools).setTextInput("Where is my order?").setTextOutput("It ships today.").setTextReasoning("Look it up"));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, PARAM, PARAM, PARAM), keys(events));
        JSONObject parent = byKey(events, INTERACTION).get(0);
        assertSegmentation(TestUtils.map(
            "text_input_preview", "Where is my" + MARKER,
            "text_input_preview_state", "truncated",
            "text_output_preview", "It ships to" + MARKER,
            "text_output_preview_state", "truncated",
            "text_reasoning_preview", "Look it up",
            "text_reasoning_preview_state", "complete"), only(parent, "text_"));
        List<JSONObject> params = byKey(events, PARAM);
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "c1", "param_name", "customer_id", "param_value", "C-1042", "param_value_state", "complete"), withoutEnvelope(params.get(0)));
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "search_orders", "call_id", "c1", "param_name", "filters", "param_value", "{\"open\"" + MARKER, "param_value_state", "truncated", "param_value_length", 13), withoutEnvelope(params.get(1)));
        assertSegmentation(TestUtils.map("prompt_id", info.getEventId(), "parent_event_key", INTERACTION, "tool_name", "lookup", "param_name", "input", "param_value", "plain-i" + MARKER, "param_value_state", "truncated", "param_value_length", 11), withoutEnvelope(params.get(2)));
    }

    /**
     * Levels 0 and 1 send no prompt or answer text and no argument values.
     */
    @Test
    public void levels0And1_sendNoText() throws JSONException {
        for (int level = 0; level <= 1; level++) {
            initWithLevel(level, null);
            countly.ai().recordInteraction(interaction().setTextInput("secret prompt").setTextOutput("secret answer"));
            List<JSONObject> events = aiEvents();
            Assert.assertFalse(keys(events).contains(PARAM));
            Assert.assertEquals(0, only(byKey(events, INTERACTION).get(0), "text_").length());
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * A value nobody measured is left out, and the markers say why: no usage, no cost, no finish reason.
     */
    @Test
    public void valuesNobodyMeasured_areLeftOutAndTheMarkersSayWhy() throws JSONException {
        init(TestUtils.createBaseConfig());

        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o"));

        assertSegmentation(TestUtils.map(
            "prompt_id", info.getEventId(),
            "parent_event_key", INTERACTION,
            "generation_index", 0,
            "model", "gpt-4o",
            "provider", "openai",
            "api_host_type", "unknown",
            "status", "unknown",
            "finish_reason", "not_reported",
            "usage_state", "not_reported",
            "cost_priced", "no_usage"), withoutEnvelope(byKey(aiEvents(), INTERACTION).get(0)));
        Assert.assertNull(info.getStatus());
    }

    /**
     * A model without a price sends no cost; a price of the developer fills it in, for its own model and over the table.
     */
    @Test
    public void modelWithoutPrice_sendsNoCost_andADeveloperPriceFillsIt() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setModelPrice("acme-large", new AiModelPrice().setInputPerMillion(1.0).setOutputPerMillion(2.0));
        config.ai.setModelPrice("gpt-4o", new AiModelPrice().setInputPerMillion(2.0));
        init(config);

        for (String model : new String[] { "acme-small", "acme-large-2", "gpt-4o-2024-11-20" }) {
            countly.ai().recordInteraction(new AiInteraction().setModel(model).setUsage(new AiUsage().setInput(1000).setOutput(500)));
        }

        List<JSONObject> rows = byKey(aiEvents(), INTERACTION);
        Assert.assertEquals("unknown", rows.get(0).getString("provider"));
        Assert.assertEquals("unpriced_model", rows.get(0).getString("cost_priced"));
        Assert.assertEquals("unknown", rows.get(1).getString("provider"));
        Assert.assertEquals("priced", rows.get(1).getString("cost_priced"));
        Assert.assertEquals("openai", rows.get(2).getString("provider"));
        Assert.assertEquals("priced", rows.get(2).getString("cost_priced"));
        Assert.assertEquals(0, costs(rows.get(0)).length());
        Assert.assertEquals(1500, rows.get(0).getInt("usage_total"));
        assertSegmentation(TestUtils.map("cost_input", 0.001, "cost_output", 0.001, "cost_total", 0.002), costs(rows.get(1)));
        assertSegmentation(TestUtils.map("cost_input", 0.002, "cost_output", 0.005, "cost_total", 0.007), costs(rows.get(2)));
    }

    /**
     * A call with only an input count is priced for its input, and the output is left out, not sent as 0.
     */
    @Test
    public void aCallWithOnlyAnInputCount_isPricedForItsInput() throws JSONException {
        init(TestUtils.createBaseConfig());

        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(1000).setReasoning(7)));

        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        assertSegmentation(TestUtils.map("usage_state", "reported", "usage_input", 1000, "usage_input_fresh", 1000, "usage_total", 1000), only(row, "usage_"));
        Assert.assertEquals("priced", row.getString("cost_priced"));
        assertSegmentation(TestUtils.map("cost_input", 0.0025, "cost_total", 0.0025), costs(row));
        Assert.assertEquals(0, code("w700"));
    }

    /**
     * A call with only an output count has no cost, and the input is left out, not sent as 0.
     */
    @Test
    public void aCallWithOnlyAnOutputCount_hasNoCost() throws JSONException {
        init(TestUtils.createBaseConfig());

        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setOutput(50).setCacheRead(9)));

        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        assertSegmentation(TestUtils.map("usage_state", "reported", "usage_output", 50, "usage_total", 50), only(row, "usage_"));
        Assert.assertEquals("no_usage", row.getString("cost_priced"));
        Assert.assertEquals(0, costs(row).length());
    }

    /**
     * A price is copied when it is set: a later change of the object the app keeps reaches no call.
     */
    @Test
    public void aPrice_isCopiedWhenItIsSet() throws JSONException {
        AiModelPrice price = new AiModelPrice().setInputPerMillion(1.0).setOutputPerMillion(2.0);
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setModelPrice("house-model", price);
        price.setCacheReadPerMillion(500.0);
        init(config);

        price.setInputPerMillion(1000.0).setOutputPerMillion(1000.0);
        countly.ai().recordInteraction(new AiInteraction().setModel("house-model").setUsage(new AiUsage().setInput(1000).setOutput(500).setCacheRead(400)));

        assertSegmentation(TestUtils.map("cost_input", 0.0006, "cost_cache_read", 0.0004, "cost_output", 0.001, "cost_total", 0.002), costs(byKey(aiEvents(), INTERACTION).get(0)));
    }

    /**
     * Of developer prices that match a model equally well, the one that was set first wins.
     */
    @Test
    public void ofPricesThatMatchEqually_theFirstOneSetWins() throws JSONException {
        List<String> prefixes = Arrays.asList("openai/", "azure/", "azure_ai/", "anthropic/", "bedrock/", "google/", "vertex_ai/", "models/");
        for (int first = 0; first < prefixes.size(); first++) {
            CountlyConfig config = TestUtils.createBaseConfig();
            for (int i = 0; i < prefixes.size(); i++) {
                config.ai.setModelPrice(prefixes.get((first + i) % prefixes.size()) + "house-model", new AiModelPrice().setInputPerMillion(i == 0 ? 7.0 : 1.0));
            }
            init(config);

            countly.ai().recordInteraction(new AiInteraction().setModel("house-model").setUsage(new AiUsage().setInput(1_000_000).setOutput(0)));

            Assert.assertEquals(prefixes.get(first), 7.0, byKey(aiEvents(), INTERACTION).get(0).getDouble("cost_input"), 0);
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * Provider IDs, finish reasons, endpoint kinds and request settings are normalized; a provider name that was reduced is
     * kept in the provider metadata, and a metadata value that is not JSON is left out with a log code.
     */
    @Test
    public void providerIdsReasonsHostsAndRequestSettings_areNormalized() throws JSONException {
        init(TestUtils.createBaseConfig());
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("system_fingerprint", "fp_1");
        metadata.put("bad", new Object());
        int w206 = code("w206");

        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction()
            .setModel("llama-3.1-8b")
            .setModelRequested("llama3")
            .setProvider("Meta.Local")
            .setApiHostType("local_infra")
            .setStatus(AiStatus.INCOMPLETE)
            .setFinishReason("pause_turn")
            .setError("stream stopped")
            .setLatencyMs(1200.0)
            .setRunLatencyMs(5000.0)
            .setGenerationIndex(2)
            .setParentRunId("run-0")
            .setAgentName("support-agent")
            .setWorkflowName("refunds")
            .setStepCount(3)
            .setTraceId("t-1")
            .setSpanId("s-1")
            .setParentSpanId("p-1")
            .setResponseId("resp-1")
            .setResponseModel("llama-3.1-8b-q4")
            .setRequestConfig(new AiRequestConfig().setTemperature(0.2).setTopP(0.9).setMaxTokens(256).setFrequencyPenalty(-0.5).setPresencePenalty(0.0).setStream(true))
            .setProviderMetadata(metadata));

        assertSegmentation(TestUtils.map(
            "prompt_id", info.getEventId(),
            "parent_event_key", INTERACTION,
            "generation_index", 2,
            "parent_prompt_id", "run-0",
            "model", "llama-3.1-8b",
            "provider", "meta",
            "api_host_type", "local_infra",
            "status", "incomplete",
            "finish_reason", "other",
            "finish_reason_raw", "pause_turn",
            "usage_state", "not_reported",
            "cost_priced", "no_usage",
            "provider_metadata", TestUtils.map("system_fingerprint", "fp_1", "provider_id", "Meta.Local"),
            "latency_total", 1200,
            "run_latency_total", 5000,
            "agent_name", "support-agent",
            "workflow_name", "refunds",
            "step_count", 3,
            "trace_id", "t-1",
            "span_id", "s-1",
            "parent_span_id", "p-1",
            "response_id", "resp-1",
            "response_model", "llama-3.1-8b-q4",
            "model_requested", "llama3",
            "config_temperature", 0.2,
            "config_top_p", 0.9,
            "config_max_tokens", 256,
            "config_frequency_penalty", -0.5,
            "config_presence_penalty", 0,
            "config_stream", true,
            "error", "stream stopped"), withoutEnvelope(byKey(aiEvents(), INTERACTION).get(0)));
        Assert.assertEquals(w206 + 1, code("w206"));
    }

    /**
     * Token parts that add up to more than their total are cut to what is left, with a log code.
     */
    @Test
    public void tokenPartsLargerThanTheirTotal_areCutWithAWarning() throws JSONException {
        init(TestUtils.createBaseConfig());
        int w700 = code("w700");

        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(100).setOutput(10).setCacheRead(150)));

        JSONObject segmentation = byKey(aiEvents(), INTERACTION).get(0);
        Assert.assertEquals(100, segmentation.getInt("usage_cache_read"));
        Assert.assertEquals(0, segmentation.getInt("usage_input_fresh"));
        Assert.assertEquals(w700 + 1, code("w700"));
    }

    /**
     * AI events need the events consent: without it nothing is recorded, with it the call is recorded.
     */
    @Test
    public void aiEvents_needTheEventsConsent() throws JSONException {
        init(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.views, Countly.CountlyFeatureNames.crashes }));

        Assert.assertNull(countly.ai().recordInteraction(interaction()));
        countly.ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP));
        countly.ai().recordToolCalls(new AiToolRun("run-1", Collections.singletonList(new AiToolCall("fetch"))));
        Assert.assertEquals(0, aiEvents().size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.events });
        Assert.assertNotNull(countly.ai().recordInteraction(interaction()));
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(aiEvents()));
    }

    /**
     * AI events recorded through the AI interface are internal: the server's custom event switch and event filter do not drop
     * them. A raw event with the same key stays a custom event and is dropped.
     */
    @Test
    public void aiEvents_areInternal_serverSwitchesAndFiltersDoNotDropThem() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig()
            .setSDKBehaviorSettings(new ServerConfigBuilder().defaults().customEventTracking(false).eventFilterList(new HashSet<>(Collections.singletonList(INTERACTION)), false).build())
            .disableSDKBehaviorSettingsUpdates();
        init(config);

        countly.events().recordEvent("custom");
        countly.events().recordEvent(INTERACTION);
        countly.ai().recordInteraction(interaction());

        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(allEvents()));
        Assert.assertEquals("manual", byKey(allEvents(), INTERACTION).get(0).getString("sdk_adapter"));
    }

    /**
     * A raw event with an AI key keeps the custom event path: the value limit cuts it and it joins the chain of custom
     * events.
     */
    @Test
    public void rawEventWithAnAiKey_keepsTheCustomEventPath() throws JSONException {
        init(TestUtils.createBaseConfig());
        StringBuilder longValue = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longValue.append('a');
        }

        countly.events().recordEvent(INTERACTION, TestUtils.map("model", longValue.toString()));

        JSONObject raw = allEvents().get(0);
        Assert.assertEquals(INTERACTION, raw.getString("key"));
        Assert.assertEquals(Countly.maxValueSizeDefault, raw.getJSONObject("segmentation").getString("model").length());
        Assert.assertEquals("", raw.getString("peid"));
    }

    /**
     * AI events do not move the chain of custom events: they carry no previous event ID and the next custom event points at
     * the custom event before them.
     */
    @Test
    public void aiEvents_doNotMoveTheChainOfCustomEvents() throws JSONException {
        init(TestUtils.createBaseConfig());

        countly.events().recordEvent("first");
        countly.ai().recordInteraction(interaction());
        countly.events().recordEvent("second");

        List<JSONObject> events = allEvents();
        Assert.assertEquals(3, events.size());
        Assert.assertEquals(INTERACTION, events.get(1).getString("key"));
        Assert.assertFalse(events.get(1).has("peid"));
        Assert.assertEquals(events.get(0).getString("id"), events.get(2).getString("peid"));
    }

    /**
     * The internal limits cut the strings the app gives, but not the SDK's own keys and values, not the previews (they have
     * caps of their own) and not the number of fields.
     */
    @Test
    public void limits_cutGivenTextButKeepOwnValuesPreviewsAndEveryField() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(2);
        config.sdkInternalLimits.setMaxValueSize(10).setMaxSegmentationValues(2).setMaxKeyLength(5);
        init(config);
        int w202 = code("w202");

        countly.ai().recordInteraction(interaction()
            .setTextInput(repeat('a', 250))
            .setError(repeat('x', 50))
            .setTools(Collections.singletonList(new AiToolCall("search_orders_by_customer").setArguments(TestUtils.map("query", repeat('y', 40))))));

        List<JSONObject> events = aiEvents();
        JSONObject parent = byKey(events, INTERACTION).get(0);
        Assert.assertEquals("gpt-4o-min", parent.getString("model"));
        Assert.assertEquals(repeat('x', 10), parent.getString("error"));
        Assert.assertEquals("support-ch", parent.getString("thread_id"));
        Assert.assertEquals("api.openai", parent.getString("api_host"));
        assertSegmentation(sampleCosts(), costs(parent));
        Assert.assertEquals(INTERACTION, parent.getString("parent_event_key"));
        Assert.assertEquals(176, parent.getInt("usage_input_fresh"));
        Assert.assertEquals("search_ord", parent.getString("tools_requested"));
        Assert.assertEquals(repeat('a', 199) + MARKER, parent.getString("text_input_preview"));
        Assert.assertNotNull(UUID.fromString(parent.getString("run_id")));
        JSONObject param = byKey(events, PARAM).get(0);
        Assert.assertEquals("query", param.getString("param_name"));
        Assert.assertEquals(repeat('y', 40), param.getString("param_value"));
        Assert.assertTrue(code("w202") - w202 >= 6);
    }

    /**
     * The IDs that join the events of a run are never cut by the value size limit: the server joins ratings and tool calls to
     * their model call by them.
     */
    @Test
    public void theIdsThatJoinEvents_areNeverCut() throws JSONException {
        initWithLevel(2, config -> config.sdkInternalLimits.setMaxValueSize(20));
        String runId = UUID.randomUUID().toString();
        String parentId = UUID.randomUUID().toString();
        List<AiToolCall> tools = Collections.singletonList(new AiToolCall("search").setArguments(TestUtils.map("q", "x")));

        AiPromptInfo info = countly.ai().recordInteraction(interaction().setRunId(runId).setParentRunId(parentId).setTools(tools));
        countly.ai().recordToolCalls(new AiToolRun(runId, tools));
        countly.ai().recordFeedback(new AiFeedback(runId, AiRating.THUMBS_UP));
        countly.ai().recordFeedback(new AiFeedback(info.getEventId(), AiRating.THUMBS_DOWN).setRunId(runId));

        List<JSONObject> events = allEvents();
        Assert.assertEquals(runId, info.getRunId());
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM, TOOL_USED, PARAM, FEEDBACK, FEEDBACK), keys(events));
        List<String> promptIds = new ArrayList<>();
        for (JSONObject event : events) {
            Assert.assertEquals(event.getString("key"), runId, event.getJSONObject("segmentation").getString("run_id"));
            promptIds.add(event.getJSONObject("segmentation").getString("prompt_id"));
        }
        Assert.assertEquals(Arrays.asList(info.getEventId(), info.getEventId(), info.getEventId(), runId, runId, runId, info.getEventId()), promptIds);
        Assert.assertEquals(parentId, byKey(events, INTERACTION).get(0).getString("parent_prompt_id"));
    }

    /**
     * An ID from the run ID provider is not cut either.
     */
    @Test
    public void anIdOfTheRunIdProvider_isNeverCut() throws JSONException {
        String runId = UUID.randomUUID().toString();
        initWithLevel(1, config -> {
            config.ai.setRunIdProvider(() -> runId);
            config.sdkInternalLimits.setMaxValueSize(20);
        });

        AiPromptInfo info = countly.ai().recordInteraction(interaction());

        Assert.assertEquals(runId, info.getRunId());
        Assert.assertEquals(runId, byKey(aiEvents(), INTERACTION).get(0).getString("run_id"));
    }

    /**
     * Every event of one call gets the same time, and a valid end time of the app wins over the time of recording.
     */
    @Test
    public void everyEventOfOneCall_getsTheSameTime_andEndedAtWins() throws JSONException {
        initWithLevel(2, null);
        long ended = System.currentTimeMillis() - 3_600_000L;
        long before = System.currentTimeMillis();

        countly.ai().recordInteraction(interaction().setEndedAt(ended));
        countly.ai().recordInteraction(interaction());

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(6, events.size());
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(ended);
        for (JSONObject event : events.subList(0, 3)) {
            Assert.assertEquals(ended, event.getLong("timestamp"));
            Assert.assertEquals(calendar.get(Calendar.HOUR_OF_DAY), event.getInt("hour"));
            Assert.assertEquals(calendar.get(Calendar.DAY_OF_WEEK) - 1, event.getInt("dow"));
        }
        long second = events.get(3).getLong("timestamp");
        Assert.assertTrue(second >= before);
        for (JSONObject event : events.subList(3, 6)) {
            Assert.assertEquals(second, event.getLong("timestamp"));
        }
    }

    /**
     * The run ID provider names the run of a call without one, a failing or empty answer gives a generated ID, and the prompt
     * callback gets the IDs of each recorded call even when it throws.
     */
    @Test
    public void runIdProviderAndPromptCallback() throws JSONException {
        final Iterator<Object> answers = Arrays.<Object>asList("turn-7", null, new RuntimeException("app bug")).iterator();
        final List<AiPromptInfo> seen = new ArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setRunIdProvider(() -> {
            Object answer = answers.next();
            if (answer instanceof RuntimeException) {
                throw (RuntimeException) answer;
            }
            return (String) answer;
        }).setPromptCallback(info -> {
            seen.add(info);
            throw new IllegalStateException("app bug");
        });
        init(config);

        List<AiPromptInfo> infos = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            infos.add(countly.ai().recordInteraction(interaction()));
        }
        infos.add(countly.ai().recordInteraction(interaction().setRunId("given-run")));

        Assert.assertEquals("turn-7", infos.get(0).getRunId());
        Assert.assertNotNull(UUID.fromString(infos.get(1).getRunId()));
        Assert.assertNotNull(UUID.fromString(infos.get(2).getRunId()));
        Assert.assertEquals("given-run", infos.get(3).getRunId());
        Assert.assertEquals(infos, seen);
        List<String> runIds = new ArrayList<>();
        for (JSONObject row : byKey(aiEvents(), INTERACTION)) {
            runIds.add(row.getString("run_id"));
        }
        List<String> expected = new ArrayList<>();
        for (AiPromptInfo info : infos) {
            expected.add(info.getRunId());
        }
        Assert.assertEquals(expected, runIds);
    }

    /**
     * A rating names what it rates (a run, or one call of a run) and its kind: binary, score, category or other.
     */
    @Test
    public void feedback_namesWhatItRatesAndItsKind() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setEnvironment("staging").setTags(Arrays.asList("team,support", "beta"));
        init(config);
        ModuleAi.Ai ai = countly.ai();

        ai.recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_DOWN).setCategory("irrelevant_answer").setComment("Wrong order").setModel("gpt-4o").setProvider("openai.chat").setThreadId("th-1").setAgentName("support-agent"));
        ai.recordFeedback(new AiFeedback("gen-2", "answer_relevancy").setRunId("run-1").setScore(0.8));
        ai.recordFeedback(new AiFeedback("run-1", "flagged").setCategory("harmful"));
        ai.recordFeedback(new AiFeedback("run-1", "flagged"));

        List<JSONObject> rows = byKey(aiEvents(), FEEDBACK);
        Assert.assertEquals(4, rows.size());
        assertLink(rows.get(0), "run-1", "run-1", "run", "binary");
        assertLink(rows.get(1), "gen-2", "run-1", INTERACTION, "score");
        assertLink(rows.get(2), "run-1", "run-1", "run", "category");
        assertLink(rows.get(3), "run-1", "run-1", "run", "other");
        JSONObject first = rows.get(0);
        JSONObject envelope = new JSONObject();
        for (String key : ENVELOPE) {
            if (first.has(key) && !key.equals("event_id")) {
                envelope.put(key, first.get(key));
            }
        }
        assertSegmentation(TestUtils.map(
            "run_id", "run-1",
            "schema_version", 2,
            "sdk_version", TestUtils.SDK_VERSION,
            "sdk_core_version", TestUtils.SDK_VERSION,
            "sdk_adapter", "manual",
            "environment", "staging",
            "source", "api",
            "thread_id", "th-1",
            "tags", "team\uff0csupport,beta"), envelope);
        assertSegmentation(TestUtils.map(
            "prompt_id", "run-1",
            "parent_event_key", "run",
            "rating", "thumbs_down",
            "rating_kind", "binary",
            "category", "irrelevant_answer",
            "comment", "Wrong order",
            "model", "gpt-4o",
            "provider", "openai",
            "agent_name", "support-agent"), withoutEnvelope(first));
        Assert.assertEquals(0.8, rows.get(1).getDouble("score"), 0);
    }

    /**
     * Rating by the IDs of a recorded call rates its run and names the model, provider and conversation of the call.
     */
    @Test
    public void feedbackByPromptInfo_ratesTheRunOfTheCall() throws JSONException {
        init(TestUtils.createBaseConfig());
        AiPromptInfo info = countly.ai().recordInteraction(interaction());

        countly.ai().recordFeedback(info, AiRating.THUMBS_UP);

        JSONObject row = byKey(aiEvents(), FEEDBACK).get(0);
        Assert.assertEquals(info.getRunId(), row.getString("run_id"));
        Assert.assertEquals("support-chat-91c2", row.getString("thread_id"));
        assertSegmentation(TestUtils.map(
            "prompt_id", info.getRunId(),
            "parent_event_key", "run",
            "rating", "thumbs_up",
            "rating_kind", "binary",
            "model", "gpt-4o-mini-2024-07-18",
            "provider", "openai"), withoutEnvelope(row));
    }

    /**
     * Rating by the IDs a backend returned: an event ID with its run rates one call, a run ID alone rates the run.
     */
    @Test
    public void feedbackByRawIds_ratesACallOrARun() throws JSONException {
        init(TestUtils.createBaseConfig());

        countly.ai().recordFeedback("evt-1", "run-1", AiRating.THUMBS_DOWN);
        countly.ai().recordFeedback("run-2", null, AiRating.THUMBS_UP);

        List<JSONObject> rows = byKey(aiEvents(), FEEDBACK);
        Assert.assertEquals(2, rows.size());
        assertSegmentation(TestUtils.map("prompt_id", "evt-1", "parent_event_key", INTERACTION, "rating", "thumbs_down", "rating_kind", "binary"), withoutEnvelope(rows.get(0)));
        Assert.assertEquals("run-1", rows.get(0).getString("run_id"));
        assertSegmentation(TestUtils.map("prompt_id", "run-2", "parent_event_key", "run", "rating", "thumbs_up", "rating_kind", "binary"), withoutEnvelope(rows.get(1)));
        Assert.assertEquals("run-2", rows.get(1).getString("run_id"));
    }

    /**
     * The error text of a tool can quote its arguments, so it is sent only at level 2. The status of the tool and the error of
     * the model call are sent below it too.
     */
    @Test
    public void theErrorTextOfATool_isSentOnlyAtLevel2() throws JSONException {
        List<AiToolCall> failed = Collections.singletonList(
            new AiToolCall("search_orders").setStatus(AiStatus.ERROR).setError("no order for customer C-1042").setLatencyMs(5.0));
        for (int level = 1; level <= 2; level++) {
            initWithLevel(level, null);

            countly.ai().recordInteraction(interaction().setTools(failed).setStatus(AiStatus.ERROR).setError("model overloaded"));
            countly.ai().recordToolCalls(new AiToolRun("run-9", failed));

            List<JSONObject> events = aiEvents();
            List<JSONObject> rows = byKey(events, TOOL_USED);
            Assert.assertEquals(2, rows.size());
            for (JSONObject row : rows) {
                Assert.assertEquals("error", row.getString("status"));
                Assert.assertEquals(level == 2 ? "no order for customer C-1042" : null, row.opt("error"));
            }
            Assert.assertEquals("model overloaded", byKey(events, INTERACTION).get(0).getString("error"));
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * The model picks the arguments of a tool, so one tool call sends at most 100 argument events, and the rest is left out
     * with a warning.
     */
    @Test
    public void aToolCall_sendsAtMost100Arguments() throws JSONException {
        initWithLevel(2, null);
        Map<String, Object> arguments = new LinkedHashMap<>();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            arguments.put("a" + i, 1);
            if (i < 100) {
                expected.add("a" + i);
            }
        }
        AiToolCall wide = new AiToolCall("wide").setArguments(arguments);

        countly.ai().recordToolCalls(new AiToolRun("run-1", Arrays.asList(wide, wide, new AiToolCall("next").setArguments(TestUtils.map("q", "x")))));

        expected.addAll(new ArrayList<>(expected));
        expected.add("q");
        Assert.assertEquals(expected, values(byKey(aiEvents(), PARAM), "param_name"));
        Assert.assertEquals(2, code("w203"));
    }

    /**
     * A lower limit for the values of a segmentation also limits the argument events, and exactly 100 arguments are no reason
     * for a warning.
     */
    @Test
    public void aLowerSegmentationLimit_alsoLimitsTheArguments() throws JSONException {
        for (int limit : new int[] { 3, 500 }) {
            initWithLevel(2, config -> config.sdkInternalLimits.setMaxSegmentationValues(limit));
            Map<String, Object> arguments = new LinkedHashMap<>();
            for (int i = 0; i < 100; i++) {
                arguments.put("a" + i, i);
            }

            countly.ai().recordToolCalls(new AiToolRun("run-1", Collections.singletonList(new AiToolCall("wide").setArguments(arguments))));

            Assert.assertEquals(Math.min(limit, 100), byKey(aiEvents(), PARAM).size());
            Assert.assertEquals(limit < 100 ? 1 : 0, code("w203"));
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * No prompt, answer or argument text loses its call: what is nested too deep or has too many digits is plain text.
     */
    @Test(timeout = 120_000)
    public void noPromptOrAnswer_canLoseItsCall() throws JSONException {
        String[] texts = {
            repeat('[', 100_000), repeat('[', 5000) + repeat(']', 5000), "[" + repeat('7', 1_000_000) + "]", "['\"', " + repeat('[', 100_000)
        };
        for (String text : texts) {
            initWithLevel(2, config -> config.ai.setTextPreviewLength(10));

            AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTextInput(text).setTextOutput(text)
                .setTools(Collections.singletonList(new AiToolCall("search").setArguments(TestUtils.map("q", text)))));

            List<JSONObject> events = aiEvents();
            JSONObject row = byKey(events, INTERACTION).get(0);
            Assert.assertEquals(info.getEventId(), row.getString("event_id"));
            Assert.assertEquals(text.substring(0, 9) + MARKER, row.getString("text_input_preview"));
            Assert.assertEquals(text.substring(0, 9) + MARKER, row.getString("text_output_preview"));
            Assert.assertEquals(text.length(), byKey(events, PARAM).get(0).getInt("param_value_length"));
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * Values nested too deep or with too many digits are left out, and the call is recorded with the rest.
     */
    @Test(timeout = 60_000)
    public void valuesTooDeepOrTooLongToBeJson_areLeftOut_andTheCallIsRecorded() throws JSONException {
        initWithLevel(2, null);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("whole", nested(100));
        metadata.put("deep", nested(101));
        metadata.put("deeper", nested(100_000));
        metadata.put("digits", BigInteger.TEN.pow(100));
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("deep", nested(100_000));
        arguments.put("q", "x");

        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setUsage(new AiUsage().setInput(7).setOutput(5))
            .setProviderMetadata(metadata).setTools(Collections.singletonList(new AiToolCall("search").setArguments(arguments))));

        List<JSONObject> events = aiEvents();
        JSONObject row = byKey(events, INTERACTION).get(0);
        Assert.assertEquals(info.getEventId(), row.getString("event_id"));
        Assert.assertEquals(1, row.getJSONObject("provider_metadata").length());
        Assert.assertTrue(row.getJSONObject("provider_metadata").has("whole"));
        Assert.assertEquals(12, row.getInt("usage_total"));
        Assert.assertEquals(Collections.<Object>singletonList("q"), values(byKey(events, PARAM), "param_name"));
        Assert.assertEquals(3, code("w206"));
    }

    /**
     * A map of the app that throws while it is read, as one that another thread changes does, is left out: the call is recorded
     * and the app gets its IDs.
     */
    @Test
    public void aMapThatThrowsWhileItIsRead_doesNotLoseTheCall() throws JSONException {
        initWithLevel(2, null);
        Map<String, Object> changing = new HashMap<String, Object>() {
            @Override
            public Set<Entry<String, Object>> entrySet() {
                throw new ConcurrentModificationException();
            }
        };

        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(changing)
            .setTools(Arrays.asList(new AiToolCall("search").setArguments(changing), new AiToolCall("next").setArguments(TestUtils.map("q", "x")))));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, PARAM), keys(events));
        Assert.assertEquals(info.getEventId(), byKey(events, INTERACTION).get(0).getString("event_id"));
        Assert.assertFalse(byKey(events, INTERACTION).get(0).has("provider_metadata"));
        Assert.assertEquals("next", byKey(events, PARAM).get(0).getString("tool_name"));
        Assert.assertEquals(2, code("w206"));
    }

    /**
     * A tool list of the app that throws while it is read is left out too, and the call is recorded.
     */
    @Test
    public void aToolListThatThrowsWhileItIsRead_doesNotLoseTheCall() throws JSONException {
        initWithLevel(2, null);
        List<AiToolCall> changing = new ArrayList<AiToolCall>(Collections.singletonList(new AiToolCall("search"))) {
            @Override
            public Iterator<AiToolCall> iterator() {
                throw new ConcurrentModificationException();
            }
        };

        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTools(changing)));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(INTERACTION), keys(events));
        Assert.assertFalse(events.get(0).getJSONObject("segmentation").has("tools_requested"));
        Assert.assertEquals(1, code("w206"));
    }

    /**
     * The entries of a JSON object are the named arguments of a call, like the ones of a map.
     */
    @Test
    public void theEntriesOfAJsonObject_areNamedArguments() throws JSONException {
        initWithLevel(2, null);

        countly.ai().recordToolCalls(new AiToolRun("run-1", Collections.singletonList(
            new AiToolCall("search").setArgument(new JSONObject().put("q", "x").put("none", JSONObject.NULL).put("filter", new JSONObject().put("open", true))))));

        Map<Object, Object> sent = new HashMap<>();
        for (JSONObject row : byKey(aiEvents(), PARAM)) {
            sent.put(row.get("param_name"), row.get("param_value"));
        }
        Assert.assertEquals(TestUtils.map("q", "x", "none", "null", "filter", "{\"open\":true}"), sent);
    }

    /**
     * A missing, empty or null argument says that there are none, so it adds no argument event.
     */
    @Test
    public void noArguments_addNoArgumentEvent() throws JSONException {
        initWithLevel(2, null);

        countly.ai().recordToolCalls(new AiToolRun("run-1", Arrays.asList(new AiToolCall("a"), new AiToolCall("b").setArgument(null), new AiToolCall("c").setArgument(""),
            new AiToolCall("d").setArgument(JSONObject.NULL), new AiToolCall("e").setArguments(new HashMap<>()), new AiToolCall("f").setArgument(new JSONObject()))));

        Assert.assertEquals(Collections.nCopies(6, TOOL_USED), keys(aiEvents()));
    }

    /**
     * What the app passes is copied when the call is recorded, nested values too: a later change by the app reaches no event
     * that waits.
     */
    @Test
    public void whatTheAppPasses_isCopiedWhenTheCallIsRecorded() throws JSONException {
        initWithLevel(2, null);
        List<Object> parts = new ArrayList<>(Collections.singletonList("a"));
        JSONObject json = new JSONObject().put("list", new JSONArray().put("a"));
        JSONArray array = new JSONArray().put(json);
        Map<String, Object> metadata = new LinkedHashMap<>();
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("parts", parts);
        usage.put("none", null);
        metadata.put("usage", usage);
        metadata.put("json", json);
        metadata.put("array", array);
        List<Object> filters = new ArrayList<>(Collections.singletonList("open"));

        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(metadata)
            .setTools(Collections.singletonList(new AiToolCall("search").setArguments(TestUtils.map("filters", filters)))));
        Event queued = countly.countlyStore.getEventList().get(0);
        parts.add("added later");
        json.put("later", true).getJSONArray("list").put("added later");
        array.put("added later");
        metadata.put("later", true);
        filters.add("added later");

        String expected = "{\"array\":[{\"list\":[\"a\"]}],\"json\":{\"list\":[\"a\"]},\"usage\":{\"none\":null,\"parts\":[\"a\"]}}";
        Assert.assertEquals(INTERACTION, queued.key);
        Assert.assertEquals(expected, String.valueOf(queued.segmentation.get("provider_metadata")));
        List<JSONObject> events = aiEvents();
        Assert.assertEquals(expected, byKey(events, INTERACTION).get(0).getJSONObject("provider_metadata").toString());
        Assert.assertEquals("[\"open\"]", byKey(events, PARAM).get(0).getString("param_value"));
    }

    /**
     * Provider metadata has the limits of a segmentation at every depth: names and texts are cut to them.
     */
    @Test
    public void theNamesAndTextsOfTheProviderMetadata_areCut() throws JSONException {
        initWithLevel(0, config -> {
            config.sdkInternalLimits.setMaxKeyLength(4).setMaxValueSize(6);
            config.ai.setEnvironment("test");
        });
        Map<String, Object> metadata = TestUtils.map(
            "short", "whole",
            "text", "longer than six",
            "list", Arrays.asList("first text", 7, TestUtils.map("nested", "second text")),
            "map", TestUtils.map("inner", TestUtils.map("deepest", "third text")));

        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(metadata)));

        Assert.assertEquals("{\"list\":[\"first \",7,{\"nest\":\"second\"}],\"map\":{\"inne\":{\"deep\":\"third \"}},\"shor\":\"whole\",\"text\":\"longer\"}",
            sentMetadata().toString());
        Assert.assertEquals(4, code("w201"));
        Assert.assertEquals(4, code("w202"));
    }

    /**
     * Provider metadata holds no more values than a segmentation, nested ones included. A list that is too long is left out whole
     * and takes no place from the values beside it.
     */
    @Test
    public void aListThatIsTooLongForTheProviderMetadata_isLeftOut() throws JSONException {
        initWithLevel(0, null);
        Map<String, Object> metadata = TestUtils.map(
            "openai", TestUtils.map("logprobs", Collections.nCopies(100_000, 0.5), "service_tier", "default"),
            "region", "eu");

        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setProvider("OpenAI.Local").setProviderMetadata(metadata)));

        assertSegmentation(TestUtils.map("openai", TestUtils.map("service_tier", "default"), "region", "eu", "provider_id", "OpenAI.Local"), sentMetadata());
        Assert.assertEquals(1, code("w203"));
    }

    /**
     * Each value of the provider metadata takes one of the places a segmentation has, a list or a map one more than its content.
     * The places go to the entries in the order of their names, and one warning tells that some are left out.
     */
    @Test
    public void thePlacesOfTheProviderMetadata_goByTheOrderOfTheNames() throws JSONException {
        Map<String, Object> given = new LinkedHashMap<>();
        given.put("d", null);
        given.put("c", TestUtils.map("x", 1, "y", 2));
        given.put("b", Arrays.asList(1, Collections.singletonList(2)));
        given.put("a", 1);
        Map<Integer, String> expected = new LinkedHashMap<>();
        expected.put(1, "{\"a\":1}");
        expected.put(4, "{\"a\":1,\"c\":{\"x\":1,\"y\":2}}");
        expected.put(5, "{\"a\":1,\"b\":[1,[2]]}");
        expected.put(6, "{\"a\":1,\"b\":[1,[2]],\"c\":{}}");
        expected.put(7, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1}}");
        expected.put(8, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1,\"y\":2}}");
        expected.put(9, "{\"a\":1,\"b\":[1,[2]],\"c\":{\"x\":1,\"y\":2},\"d\":null}");

        for (Map.Entry<Integer, String> places : expected.entrySet()) {
            initWithLevel(0, config -> config.sdkInternalLimits.setMaxSegmentationValues(places.getKey()));

            Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setProviderMetadata(given)));

            Assert.assertEquals(places.getValue(), sentMetadata().toString());
            Assert.assertEquals(places.getKey() < 9 ? 1 : 0, code("w203"));
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * Half of an emoji in any text of a call is sent as U+FFFD, and everything recorded is sent.
     */
    @Test
    public void halfACharacter_isReplaced_andEverythingRecordedIsSent() throws JSONException {
        initWithLevel(2, null);

        countly.ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setComment("half \uD83D"));
        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTextOutput("both halves \uD83D\uDE00")
            .setProviderMetadata(Collections.singletonMap("note", "\uD83D"))
            .setTools(Collections.singletonList(new AiToolCall("say").setArguments(TestUtils.map("text", "\uDE00 half")))));
        countly.ai().recordFeedback(new AiFeedback("run-2", AiRating.THUMBS_UP).setComment("after"));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Arrays.asList(FEEDBACK, INTERACTION, TOOL_USED, PARAM, FEEDBACK), keys(events));
        Assert.assertEquals("half \uFFFD", events.get(0).getJSONObject("segmentation").getString("comment"));
        JSONObject interaction = events.get(1).getJSONObject("segmentation");
        Assert.assertEquals("both halves \uD83D\uDE00", interaction.getString("text_output_preview"));
        Assert.assertEquals("\uFFFD", interaction.getJSONObject("provider_metadata").getString("note"));
        Assert.assertEquals("\uFFFD half", events.get(3).getJSONObject("segmentation").getString("param_value"));
        Assert.assertEquals("after", events.get(4).getJSONObject("segmentation").getString("comment"));
    }

    /**
     * A call is sent once: when its events are in a request, or the app drops the queues, the event queue is empty, also when the
     * call has provider metadata.
     */
    @Test
    public void aCallWithProviderMetadata_leavesTheEventQueue() throws JSONException {
        init(TestUtils.createBaseConfig());
        AiInteraction call = interaction().setProviderMetadata(Collections.<String, Object>singletonMap("region", "eu"));

        countly.ai().recordInteraction(call);
        Assert.assertEquals(1, aiEvents().size());
        Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
        Assert.assertEquals(1, aiEvents().size());

        countly.ai().recordInteraction(call);
        countly.requestQueue().flushQueues();
        Assert.assertEquals(0, countly.countlyStore.getEventQueueSize());
        Assert.assertEquals(0, aiEvents().size());
    }

    /**
     * An end time that names no date, one in nanoseconds for example, is replaced by the current time with a warning. The last
     * millisecond of the year 9999 is still a date.
     */
    @Test
    public void anEndTimeThatIsNoDate_isReplacedByTheCurrentTime() throws JSONException {
        long lastDate = 253_402_300_799_999L;
        for (long endedAt : new long[] { 1_767_225_600_000_000_000L, Long.MAX_VALUE, lastDate + 1, lastDate }) {
            initWithLevel(0, null);
            long now = System.currentTimeMillis();

            countly.ai().recordInteraction(interaction().setEndedAt(endedAt));

            long time = aiEvents().get(0).getLong("timestamp");
            Assert.assertTrue(endedAt + " became " + time, endedAt == lastDate ? time == lastDate : Math.abs(time - now) < 10_000);
            Assert.assertEquals(endedAt == lastDate ? 0 : 1, code("w750"));
            countly.halt();
            TestUtils.getCountlyStore().clear();
        }
    }

    /**
     * A count and a rate can each be a number while the cost is none. The event is recorded with the counts and without a price.
     */
    @Test
    public void aCostThatNoNumberCanHold_isLeftOut() throws JSONException {
        initWithLevel(0, config -> config.ai.setModelPrice("huge", new AiModelPrice().setInputPerMillion(1.7e308).setOutputPerMillion(1.0)));

        countly.ai().recordInteraction(new AiInteraction().setModel("huge").setUsage(new AiUsage().setInput(2_000_000_000).setOutput(2_000_000_000)));

        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        Assert.assertEquals(2_000_000_000, row.getLong("usage_input"));
        Assert.assertEquals(4_000_000_000L, row.getLong("usage_total"));
        Assert.assertEquals("unpriced_model", row.getString("cost_priced"));
        Assert.assertEquals(0, only(row, "cost_").length() - 1);
    }

    /**
     * The events of one call are stored with one write, because each write holds the whole queue: with one write for each of the
     * 100 arguments a call would block the app for a second.
     */
    @Test
    public void aCall_isStoredWithOneWrite() throws JSONException {
        AtomicInteger writes = new AtomicInteger();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(2);
        config.setCountlyStore(new CountlyStore(TestUtils.getContext(), new ModuleLog()) {
            @Override
            void writeEventDataToStorage(String eventData) {
                writes.incrementAndGet();
                super.writeEventDataToStorage(eventData);
            }
        });
        init(config);
        writes.set(0);

        countly.ai().recordInteraction(interaction().setTools(Collections.singletonList(new AiToolCall("search").setArguments(TestUtils.map("a", 1, "b", 2, "c", 3)))));

        Assert.assertEquals(1, writes.get());
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, PARAM, PARAM, PARAM), keys(aiEvents()));
    }

    /**
     * A call with more events than the event queue sends at once fills several requests, as custom events do, and loses none.
     */
    @Test
    public void aCallWithManyEvents_fillsSeveralRequests() throws JSONException {
        initWithLevel(2, config -> config.setEventQueueSizeToSend(4));
        countly.events().recordEvent("before");

        countly.ai().recordInteraction(interaction().setTools(Arrays.asList(
            new AiToolCall("first").setArguments(TestUtils.map("a", 1, "b", 2, "c", 3)), new AiToolCall("second").setArguments(TestUtils.map("d", 4, "e", 5)))));

        List<Integer> sizes = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("events")) {
                sizes.add(new JSONArray(request.get("events")).length());
            }
        }
        Assert.assertEquals(Arrays.asList(4, 4), sizes);
        Assert.assertEquals(1, countly.countlyStore.getEventQueueSize());
        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Arrays.asList(INTERACTION, TOOL_USED, TOOL_USED, PARAM, PARAM, PARAM, PARAM, PARAM), keys(events));
        Assert.assertEquals(new HashSet<Object>(Arrays.asList("a", "b", "c", "d", "e")), new HashSet<>(values(byKey(events, PARAM), "param_name")));
        Set<String> ids = new HashSet<>();
        for (JSONObject event : events) {
            ids.add(event.getString("id"));
        }
        Assert.assertEquals(events.size(), ids.size());
    }

    /**
     * The tool calls of a run without a model call point at the run; observability level 0 records none.
     */
    @Test
    public void toolCallsOfARunWithoutAModelCall_pointAtTheRun() throws JSONException {
        init(TestUtils.createBaseConfig());
        countly.ai().recordToolCalls(new AiToolRun("run-9", Collections.singletonList(new AiToolCall("fetch"))));
        Assert.assertEquals(0, aiEvents().size());
        countly.halt();
        TestUtils.getCountlyStore().clear();

        initWithLevel(1, null);
        countly.ai().recordToolCalls(new AiToolRun("run-9", Collections.singletonList(new AiToolCall("fetch").setStatus(AiStatus.ERROR).setError("timeout").setLatencyMs(30.0)))
            .setAgentName("router").setWorkflowName("wf").setTraceId("tr"));

        List<JSONObject> events = aiEvents();
        Assert.assertEquals(Collections.singletonList(TOOL_USED), keys(events));
        JSONObject row = events.get(0).getJSONObject("segmentation");
        Assert.assertEquals("run-9", row.getString("run_id"));
        assertSegmentation(TestUtils.map(
            "prompt_id", "run-9",
            "parent_event_key", "run",
            "tool_name", "fetch",
            "type", "function_call",
            "status", "error",
            "latency", 30,
            "agent_name", "router",
            "workflow_name", "wf",
            "trace_id", "tr"), withoutEnvelope(row));
    }

    /**
     * The timer measures the latency and the time to first token, and fills in the model and provider it was started with.
     */
    @Test
    public void timer_measuresLatencyAndTimeToFirstToken() throws JSONException {
        init(TestUtils.createBaseConfig());

        AiInteractionTimer timer = countly.ai().startInteraction("gemini-2.5-flash", "google");
        timer.firstToken();
        AiPromptInfo info = timer.end(new AiUsage().setInput(1000).setOutput(200), AiStatus.SUCCESS);

        Assert.assertNotNull(info);
        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        Assert.assertEquals("gemini-2.5-flash", row.getString("model"));
        Assert.assertEquals("google", row.getString("provider"));
        Assert.assertEquals("success", row.getString("status"));
        Assert.assertEquals("priced", row.getString("cost_priced"));
        long latency = row.getLong("latency_total");
        long ttft = row.getLong("latency_ttft");
        Assert.assertTrue(ttft >= 0 && ttft <= latency);
        Assert.assertEquals(latency, row.getLong("run_latency_total"));
    }

    /**
     * The run of a timed call is settled when the call starts, because the next run can have begun when it ends: the run ID
     * provider is asked then, once. A run ID the app gives at the end wins.
     */
    @Test
    public void timer_belongsToTheRunThatWasOpenWhenItStarted() throws JSONException {
        Iterator<Object> answers = Arrays.<Object>asList("turn-1", "turn-1", "turn-2", null, new RuntimeException("app bug")).iterator();
        initWithLevel(0, config -> config.ai.setRunIdProvider(() -> {
            Object answer = answers.next();
            if (answer instanceof RuntimeException) {
                throw (RuntimeException) answer;
            }
            return (String) answer;
        }));

        AiInteractionTimer first = countly.ai().startInteraction("gpt-4o", null);
        AiInteractionTimer given = countly.ai().startInteraction("gpt-4o", null);
        AiInteractionTimer second = countly.ai().startInteraction("gpt-4o", null);
        AiInteractionTimer unnamed = countly.ai().startInteraction("gpt-4o", null);
        AiInteractionTimer failed = countly.ai().startInteraction("gpt-4o", null);
        Assert.assertFalse(answers.hasNext());

        Assert.assertEquals("turn-2", second.fail(null).getRunId());
        Assert.assertEquals("turn-1", first.end(null, AiStatus.SUCCESS).getRunId());
        Assert.assertEquals("own-run", given.end(new AiInteraction().setRunId("own-run")).getRunId());
        Assert.assertNotNull(UUID.fromString(unnamed.end(null, AiStatus.SUCCESS).getRunId()));
        Assert.assertNotNull(UUID.fromString(failed.end(null, AiStatus.SUCCESS).getRunId()));
        Assert.assertEquals(Arrays.asList("turn-2", "turn-1", "own-run"), values(byKey(aiEvents(), INTERACTION), "run_id").subList(0, 3));
    }

    /**
     * Values the app gives at the end win over the timer's, the rest comes from the timer; a timer ends once.
     */
    @Test
    public void timer_endsOnce_andTheAppsValuesWin() throws JSONException {
        init(TestUtils.createBaseConfig());
        int w700 = code("w700");

        AiInteractionTimer timer = countly.ai().startInteraction("m-1", "Acme.Cloud");
        AiPromptInfo info = timer.end(new AiInteraction().setModel("gpt-4o").setFinishReason("stop").setThreadId("t-1").setLatencyMs(77.0));
        AiPromptInfo again = timer.end(new AiUsage().setInput(1), AiStatus.SUCCESS);
        AiPromptInfo failed = timer.fail("late");

        Assert.assertNotNull(info);
        Assert.assertNull(again);
        Assert.assertNull(failed);
        Assert.assertEquals(w700 + 2, code("w700"));
        List<JSONObject> rows = byKey(aiEvents(), INTERACTION);
        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("gpt-4o", rows.get(0).getString("model"));
        Assert.assertEquals("acme", rows.get(0).getString("provider"));
        Assert.assertEquals("stop", rows.get(0).getString("finish_reason"));
        Assert.assertEquals("t-1", rows.get(0).getString("thread_id"));
        Assert.assertEquals(77, rows.get(0).getInt("latency_total"));
        Assert.assertFalse(rows.get(0).has("latency_ttft"));
    }

    /**
     * A failed call records the error status and text, with the measured latency.
     */
    @Test
    public void timer_fail_recordsTheErrorStatusAndText() throws JSONException {
        init(TestUtils.createBaseConfig());

        AiPromptInfo info = countly.ai().startInteraction("gpt-4o", null).fail("timeout");

        Assert.assertEquals(AiStatus.ERROR, info.getStatus());
        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        Assert.assertEquals("error", row.getString("status"));
        Assert.assertEquals("timeout", row.getString("error"));
        Assert.assertEquals("openai", row.getString("provider"));
        Assert.assertTrue(row.getLong("latency_total") >= 0);
    }

    /**
     * A value the module ignores, such as a blank model or a negative latency, counts as missing: the timer's own value is used.
     */
    @Test
    public void timer_fillsInForValuesThatAreIgnored() throws JSONException {
        init(TestUtils.createBaseConfig());

        AiInteractionTimer timer = countly.ai().startInteraction("gemini-2.5-flash", "google");
        timer.firstToken();
        timer.end(new AiInteraction().setModel(" ").setProvider("").setLatencyMs(-5.0).setTimeToFirstTokenMs(Double.NaN));

        JSONObject row = byKey(aiEvents(), INTERACTION).get(0);
        Assert.assertEquals("gemini-2.5-flash", row.getString("model"));
        Assert.assertEquals("google", row.getString("provider"));
        Assert.assertTrue(row.getLong("latency_total") >= 0);
        Assert.assertTrue(row.getLong("latency_ttft") >= 0);
    }

    /**
     * A timer of an SDK that was stopped since it started records nothing, also after the SDK was started again.
     */
    @Test
    public void timer_afterHalt_recordsNothing() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        init(config);
        AiInteractionTimer timer = countly.ai().startInteraction("gpt-4o", "openai");
        countly.halt();
        countly.init(config);

        Assert.assertNull(timer.end(new AiUsage().setInput(1).setOutput(1), AiStatus.SUCCESS));
        Assert.assertEquals(0, aiEvents().size());
    }

    /**
     * The calls that are still open when the SDK stops are recorded as incomplete, without an error, with what their timers know
     * until then, because nothing can be recorded after it. A call that ended adds none.
     */
    @Test
    public void stop_recordsTheCallsThatAreStillOpen() throws JSONException {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(2).setRunIdProvider(() -> "turn-1");
        init(config);
        AiInteractionTimer answering = countly.ai().startInteraction("gpt-4o", "Acme.Cloud");
        answering.firstToken();
        AiInteractionTimer waiting = countly.ai().startInteraction("gemini-2.5-flash", null);
        Assert.assertNotNull(countly.ai().startInteraction("ended", null).end(null, AiStatus.SUCCESS));

        countly.stop();
        countly.init(config);

        Map<String, JSONObject> rows = new HashMap<>();
        for (JSONObject row : byKey(aiEvents(), INTERACTION)) {
            rows.put(row.getString("model"), row);
        }
        Assert.assertEquals(new HashSet<>(Arrays.asList("gpt-4o", "gemini-2.5-flash", "ended")), rows.keySet());
        Assert.assertEquals("success", rows.get("ended").getString("status"));
        Assert.assertEquals("acme", rows.get("gpt-4o").getString("provider"));
        Assert.assertEquals("google", rows.get("gemini-2.5-flash").getString("provider"));
        Assert.assertTrue(rows.get("gpt-4o").has("latency_ttft"));
        Assert.assertFalse(rows.get("gemini-2.5-flash").has("latency_ttft"));
        for (String model : Arrays.asList("gpt-4o", "gemini-2.5-flash")) {
            JSONObject row = rows.get(model);
            Assert.assertEquals("incomplete", row.getString("status"));
            Assert.assertEquals("turn-1", row.getString("run_id"));
            Assert.assertEquals("not_reported", row.getString("usage_state"));
            Assert.assertTrue(row.has("latency_total"));
            Assert.assertFalse(row.has("error"));
        }
        Assert.assertNull(answering.end(null, AiStatus.SUCCESS));
        Assert.assertNull(waiting.fail("late"));
        Assert.assertEquals(3, byKey(aiEvents(), INTERACTION).size());
    }

    /**
     * A call that is open when the app changes to another user belongs to the user who started it: it is recorded as incomplete
     * before the change, so no text of one user reaches the next. The same user with a new ID keeps the call open.
     */
    @Test
    public void aChangeOfTheUser_recordsTheOpenCallsForTheUserWhoStartedThem() throws JSONException {
        initWithLevel(0, config -> config.setDeviceId("user-1"));
        AiInteractionTimer open = countly.ai().startInteraction("gpt-4o", null);

        countly.deviceId().changeWithMerge("user-1b");
        Assert.assertEquals(0, aiEvents().size());
        countly.deviceId().changeWithoutMerge("user-2");
        Assert.assertNull(open.end(null, AiStatus.SUCCESS));

        Assert.assertEquals(Collections.singletonList("incomplete"), values(byKey(aiEvents(), INTERACTION), "status"));
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("events") && request.get("events").contains(INTERACTION)) {
                Assert.assertEquals("user-1b", request.get("device_id"));
            }
        }
    }

    /**
     * A call that starts with a temporary ID belongs to the user who gets a name later, so it stays open.
     */
    @Test
    public void theEndOfTheTemporaryId_keepsACallOpen() throws JSONException {
        init(TestUtils.createBaseConfig());
        countly.deviceId().enableTemporaryIdMode();
        AiInteractionTimer open = countly.ai().startInteraction("gpt-4o", null);

        countly.deviceId().changeWithoutMerge("user-2");

        Assert.assertEquals(0, aiEvents().size());
        Assert.assertNotNull(open.end(null, AiStatus.SUCCESS));
        Assert.assertEquals(Collections.singletonList("success"), values(byKey(aiEvents(), INTERACTION), "status"));
    }

    /**
     * An open call is not recorded once the consent for events was removed, also when it is given again before the call ends:
     * neither at its end nor as incomplete when the user changes. That is no mistake of the app, so it gives no warning.
     */
    @Test
    public void aRemovedEventsConsent_dropsTheOpenCalls() throws JSONException {
        String[] events = { Countly.CountlyFeatureNames.events };
        init(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(events));
        AiInteractionTimer ended = countly.ai().startInteraction("ended", null);
        AiInteractionTimer failed = countly.ai().startInteraction("failed", null);
        AiInteractionTimer open = countly.ai().startInteraction("open", null);
        int w700 = code("w700");

        countly.consent().removeConsent(events);
        countly.consent().giveConsent(events);

        Assert.assertNull(ended.end(new AiUsage().setInput(1).setOutput(1), AiStatus.SUCCESS));
        Assert.assertNull(failed.fail("late"));
        Assert.assertEquals(w700, code("w700"));
        Assert.assertNotNull(countly.ai().startInteraction("next", null).end(null, AiStatus.SUCCESS));
        countly.deviceId().changeWithoutMerge("user-2");
        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        Assert.assertEquals(Collections.singletonList("next"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * What the user allows begins with the yes: a call that starts before it is not recorded, like a timed event.
     */
    @Test
    public void aCallThatStartsWithoutTheEventsConsent_isNotRecorded() throws JSONException {
        init(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.views }));
        AiInteractionTimer before = countly.ai().startInteraction("before", null);
        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.events });
        AiInteractionTimer after = countly.ai().startInteraction("after", null);

        Assert.assertNull(before.end(null, AiStatus.SUCCESS));
        Assert.assertNotNull(after.end(null, AiStatus.SUCCESS));
        Assert.assertEquals(Collections.singletonList("after"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * The consent of another feature, a yes that was given already and a new ID of the same user keep a call open. A change of
     * the user takes the consent away, but only after the open call was recorded for the user who allowed it.
     */
    @Test
    public void otherConsentChanges_keepACallOpen() throws JSONException {
        String[] events = { Countly.CountlyFeatureNames.events };
        String[] views = { Countly.CountlyFeatureNames.views };
        init(TestUtils.createBaseConfig().setDeviceId("user-1").setRequiresConsent(true).setConsentEnabled(new String[] { events[0], views[0] }));
        AiInteractionTimer ended = countly.ai().startInteraction("ended", null);
        AiInteractionTimer open = countly.ai().startInteraction("open", null);

        countly.consent().removeConsent(views);
        countly.consent().giveConsent(events);
        countly.deviceId().changeWithMerge("user-1b");

        Assert.assertNotNull(ended.end(null, AiStatus.SUCCESS));
        countly.deviceId().changeWithoutMerge("user-2");
        Assert.assertNull(open.end(null, AiStatus.SUCCESS));
        List<JSONObject> rows = byKey(aiEvents(), INTERACTION);
        Assert.assertEquals(Arrays.asList("ended", "open"), values(rows, "model"));
        Assert.assertEquals(Arrays.asList("success", "incomplete"), values(rows, "status"));
    }

    /**
     * The run ID provider is code of the app and runs inside the call: when it takes the consent away, the call is not
     * recorded, also when it gives it again. A timer starts after the provider, so what that changes does not matter there.
     */
    @Test
    public void aRunIdProviderThatRemovesTheConsent_endsTheCallThatAsksIt() throws JSONException {
        String[] events = { Countly.CountlyFeatureNames.events };
        AtomicInteger asked = new AtomicInteger();
        initWithLevel(0, config -> config.setRequiresConsent(true).setConsentEnabled(events).ai.setRunIdProvider(() -> {
            if (asked.incrementAndGet() < 3) {
                countly.consent().removeConsent(events);
                countly.consent().giveConsent(events);
            }
            return "turn-1";
        }));

        Assert.assertNull(countly.ai().recordInteraction(new AiInteraction().setModel("removed")));
        Assert.assertNotNull(countly.ai().startInteraction("timer", null).end(null, AiStatus.SUCCESS));
        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("direct")));

        Assert.assertEquals(3, asked.get());
        Assert.assertEquals(Arrays.asList("timer", "direct"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * A call that is being recorded when the run ID provider changes the user is not recorded for the next one.
     */
    @Test
    public void aRunIdProviderThatChangesTheUser_endsTheCallThatAsksIt() throws JSONException {
        initWithLevel(0, config -> config.setDeviceId("user-1").ai.setRunIdProvider(() -> {
            countly.deviceId().changeWithoutMerge("user-2");
            return "turn-1";
        }));

        Assert.assertNull(countly.ai().recordInteraction(new AiInteraction().setModel("user-1")));
        Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("user-2")));

        Assert.assertEquals(Collections.singletonList("user-2"), values(byKey(aiEvents(), INTERACTION), "model"));
    }

    /**
     * The SDK keeps no timer alive, and forgets one that ended.
     */
    @Test
    public void timers_areForgottenWhenTheyEndOrTheAppDropsThem() {
        init(TestUtils.createBaseConfig());
        for (int i = 0; i < 1000; i++) {
            countly.ai().startInteraction("dropped", null);
        }
        AiInteractionTimer open = countly.ai().startInteraction("gpt-4o", null);
        Assert.assertNotNull(countly.ai().startInteraction("ended", null).end(null, AiStatus.SUCCESS));

        List<AiInteractionTimer> timers = countly.moduleAi.openTimers();
        for (int i = 0; i < 50 && timers.size() > 1; i++) {
            timers = null;
            Runtime.getRuntime().gc();
            System.runFinalization();
            timers = countly.moduleAi.openTimers();
        }

        Assert.assertEquals(Collections.singletonList(open), timers);
    }

    /**
     * Before init there is no AI interface.
     */
    @Test
    public void beforeInit_thereIsNoAiInterface() {
        Assert.assertNull(new Countly().ai());
    }

    /**
     * Calls that miss what they need are ignored with one log code each.
     */
    @Test
    public void invalidCalls_areIgnoredWithAWarning() throws JSONException {
        init(TestUtils.createBaseConfig());
        ModuleAi.Ai ai = countly.ai();
        int w700 = code("w700");

        Assert.assertNull(ai.recordInteraction(null));
        ai.recordFeedback((AiFeedback) null);
        ai.recordFeedback(new AiFeedback("", AiRating.THUMBS_UP));
        ai.recordFeedback(new AiFeedback("run-1", (AiRating) null));
        ai.recordToolCalls(new AiToolRun("", Collections.singletonList(new AiToolCall("x"))));
        ai.recordToolCalls(new AiToolRun("run-1", new ArrayList<>()));
        ai.recordToolCalls(null);
        ai.recordFeedback((AiPromptInfo) null, AiRating.THUMBS_UP);
        ai.recordFeedback(" ", null, AiRating.THUMBS_UP);

        Assert.assertEquals(0, aiEvents().size());
        Assert.assertEquals(w700 + 9, code("w700"));
    }

    /**
     * Invalid values are left out, each with a log code, and the rest of the call is recorded.
     */
    @Test
    public void invalidValues_areLeftOutAndTheRestIsRecorded() throws JSONException {
        init(TestUtils.createBaseConfig());
        int w700 = code("w700");
        int w750 = code("w750");

        countly.ai().recordInteraction(new AiInteraction()
            .setModel("  ")
            .setUsage(new AiUsage().setInput(-1).setOutput(-5))
            .setLatencyMs(-3.0)
            .setTools(Arrays.asList(new AiToolCall("ok"), null, new AiToolCall(" ")))
            .setGenerationIndex(-1)
            .setApiHostType("cloud")
            .setEndedAt(-5L));

        JSONObject segmentation = byKey(aiEvents(), INTERACTION).get(0);
        assertSegmentation(TestUtils.map(
            "prompt_id", segmentation.getString("event_id"),
            "parent_event_key", INTERACTION,
            "generation_index", 0,
            "model", "unknown",
            "provider", "unknown",
            "api_host_type", "unknown",
            "status", "unknown",
            "finish_reason", "not_reported",
            "usage_state", "not_reported",
            "cost_priced", "no_usage",
            "tools_requested", "ok",
            "tool_request_count", 1), withoutEnvelope(segmentation));
        Assert.assertEquals(w700 + 2, code("w700"));
        Assert.assertEquals(w750 + 5, code("w750"));
    }

    /**
     * Values out of range are left out with one log code each: a score or request setting that is not finite, a tool without
     * a type, a tool status a tool can not have, an argument that can not be written as JSON.
     */
    @Test
    public void valuesOutOfRange_areLeftOutWithOneWarningEach() throws JSONException {
        initWithLevel(2, null);
        int w700 = code("w700");
        int w750 = code("w750");
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("bad", new Object());
        arguments.put("good", 1);

        countly.ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_UP).setScore(Double.NaN));
        countly.ai().recordInteraction(new AiInteraction()
            .setModel("gpt-4o")
            .setRequestConfig(new AiRequestConfig().setTemperature(Double.POSITIVE_INFINITY))
            .setTools(Collections.singletonList(new AiToolCall("t").setType(null).setStatus(AiStatus.INCOMPLETE).setArguments(arguments))));

        List<JSONObject> events = aiEvents();
        JSONObject feedback = byKey(events, FEEDBACK).get(0);
        Assert.assertEquals("binary", feedback.getString("rating_kind"));
        Assert.assertFalse(feedback.has("score"));
        Assert.assertEquals(0, only(byKey(events, INTERACTION).get(0), "config_").length());
        JSONObject tool = byKey(events, TOOL_USED).get(0);
        Assert.assertEquals("function_call", tool.getString("type"));
        Assert.assertEquals("unknown", tool.getString("status"));
        List<JSONObject> params = byKey(events, PARAM);
        Assert.assertEquals(1, params.size());
        Assert.assertEquals("good", params.get(0).getString("param_name"));
        Assert.assertEquals("1", params.get(0).getString("param_value"));
        Assert.assertEquals(w700 + 2, code("w700"));
        Assert.assertEquals(w750 + 2, code("w750"));
    }

    /**
     * Invalid options keep their defaults and are reported at init; changing the config after init changes nothing.
     */
    @Test
    public void invalidOptions_keepTheirDefaultsAndWarnAtInit() {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(3).setObservabilityLevel(-1).setTextPreviewLength(0)
            .setParamValueLength(9000).setEnvironment("").setTags(Arrays.asList("ok", "", null))
            .setModelPrice("", new AiModelPrice().setInputPerMillion(1.0)).setModelPrice("m", new AiModelPrice())
            .setModelPrice("m", new AiModelPrice().setInputPerMillion(-1.0)).setRunIdProvider(null).setPromptCallback(null);
        init(config);
        config.ai.setObservabilityLevel(2);

        ModuleAi module = countly.moduleAi;
        Assert.assertEquals(0, module.level);
        Assert.assertEquals(200, module.previewLength);
        Assert.assertEquals(8192, module.paramLength);
        Assert.assertEquals("production", module.environment);
        Assert.assertEquals(Collections.singletonList("ok"), module.tags);
        Assert.assertEquals(0, module.prices.size());
        Assert.assertEquals(11, code("w121"));
    }

    /**
     * While the server turns tracking off nothing is recorded, with one log code for the call.
     */
    @Test
    public void serverTrackingOff_recordsNothing() throws JSONException {
        init(TestUtils.createBaseConfig().setSDKBehaviorSettings(new ServerConfigBuilder().defaults().tracking(false).build()).disableSDKBehaviorSettingsUpdates());
        int w505 = code("w505");

        Assert.assertNull(countly.ai().recordInteraction(interaction()));
        countly.ai().recordFeedback("run-1", null, AiRating.THUMBS_UP);

        Assert.assertEquals(0, TestUtils.getCountlyStore().getEventQueueSize());
        Assert.assertEquals(w505 + 2, code("w505"));
    }

    /**
     * Starts a new SDK instance with the config.
     */
    private void init(CountlyConfig config) {
        countly = new Countly().init(config);
    }

    /**
     * A change to a test config.
     */
    private interface ConfigStep {
        /**
         * Applies the change.
         */
        void apply(CountlyConfig config);
    }

    /**
     * Starts a new SDK instance at the observability level, with an optional further change of the config.
     */
    private void initWithLevel(int level, ConfigStep more) {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(level);
        if (more != null) {
            more.apply(config);
        }
        init(config);
    }

    /**
     * The model call most tests record: one tool call with one argument, cache reads, a thread.
     */
    private static AiInteraction interaction() {
        return new AiInteraction()
            .setModel("gpt-4o-mini-2024-07-18")
            .setProvider("openai")
            .setApiBaseUrl("https://api.openai.com/v1")
            .setStatus(AiStatus.SUCCESS)
            .setFinishReason("tool_calls")
            .setUsage(new AiUsage().setInput(1200).setOutput(310).setCacheRead(1024))
            .setLatencyMs(1840.0)
            .setTimeToFirstTokenMs(420.0)
            .setThreadId("support-chat-91c2")
            .setTools(Collections.singletonList(new AiToolCall("search_orders").setCallId("call_7Qx2").setArguments(TestUtils.map("customer_id", "C-1042"))));
    }

    /**
     * The cost parts of the sample call.
     */
    private static Map<String, Object> sampleCosts() {
        return TestUtils.map("cost_input", 0.0000264, "cost_cache_read", 0.0000768, "cost_output", 0.000186, "cost_total", 0.0002892, "cost_cache_saved", 0.0000768);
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
     * A text of count times the character.
     */
    private static String repeat(char c, int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) {
            builder.append(c);
        }
        return builder.toString();
    }

    /**
     * How often the health check counted the log code so far.
     */
    private int code(String code) {
        HealthCheckCounter counter = countly.moduleHealthCheck.hCounter;
        synchronized (counter) {
            Integer count = counter.logCodes.get(code);
            return count == null ? 0 : count;
        }
    }

    /**
     * The provider metadata of the one call that was recorded, as it is sent.
     */
    private JSONObject sentMetadata() throws JSONException {
        List<JSONObject> rows = byKey(aiEvents(), INTERACTION);
        Assert.assertEquals(1, rows.size());
        return rows.get(0).getJSONObject("provider_metadata");
    }

    /**
     * Moves the event queue into a request, the way the SDK sends it, and returns every event of every queued request.
     */
    private List<JSONObject> allEvents() throws JSONException {
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        List<JSONObject> events = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("events")) {
                JSONArray array = new JSONArray(request.get("events"));
                for (int i = 0; i < array.length(); i++) {
                    events.add(array.getJSONObject(i));
                }
            }
        }
        return events;
    }

    /**
     * The AI events of every queued request, after moving the event queue into a request.
     */
    private List<JSONObject> aiEvents() throws JSONException {
        List<JSONObject> events = new ArrayList<>();
        for (JSONObject event : allEvents()) {
            if (AI_KEYS.contains(event.getString("key"))) {
                events.add(event);
            }
        }
        return events;
    }

    /**
     * The keys of the events, in their order.
     */
    private static List<String> keys(List<JSONObject> events) throws JSONException {
        List<String> keys = new ArrayList<>();
        for (JSONObject event : events) {
            keys.add(event.getString("key"));
        }
        return keys;
    }

    /**
     * The segmentation of each event with the key.
     */
    private static List<JSONObject> byKey(List<JSONObject> events, String key) throws JSONException {
        List<JSONObject> found = new ArrayList<>();
        for (JSONObject event : events) {
            if (key.equals(event.getString("key"))) {
                found.add(event.getJSONObject("segmentation"));
            }
        }
        return found;
    }

    /**
     * The segmentation without the fields every AI event carries.
     */
    private static JSONObject withoutEnvelope(JSONObject segmentation) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> names = segmentation.keys();
        while (names.hasNext()) {
            String name = names.next();
            if (!ENVELOPE.contains(name)) {
                copy.put(name, segmentation.get(name));
            }
        }
        return copy;
    }

    /**
     * The values of one field, one for each segmentation, null where it is missing.
     */
    private static List<Object> values(List<JSONObject> rows, String name) {
        List<Object> values = new ArrayList<>();
        for (JSONObject row : rows) {
            values.add(row.opt(name));
        }
        return values;
    }

    /**
     * The fields of the segmentation whose name starts with the prefix.
     */
    private static JSONObject only(JSONObject segmentation, String prefix) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> names = segmentation.keys();
        while (names.hasNext()) {
            String name = names.next();
            if (name.startsWith(prefix)) {
                copy.put(name, segmentation.get(name));
            }
        }
        return copy;
    }

    /**
     * The cost parts of an interaction, without the cost marker.
     */
    private static JSONObject costs(JSONObject segmentation) throws JSONException {
        JSONObject copy = only(segmentation, "cost_");
        copy.remove("cost_priced");
        return copy;
    }

    /**
     * Asserts what a rating rates and its kind.
     */
    private static void assertLink(JSONObject row, String promptId, String runId, String parent, String kind) throws JSONException {
        Assert.assertEquals(promptId, row.getString("prompt_id"));
        Assert.assertEquals(runId, row.getString("run_id"));
        Assert.assertEquals(parent, row.getString("parent_event_key"));
        Assert.assertEquals(kind, row.getString("rating_kind"));
    }

    /**
     * Asserts that the segmentation holds exactly the expected keys and values; numbers are compared as numbers.
     */
    private static void assertSegmentation(Map<String, Object> expected, JSONObject actual) throws JSONException {
        List<String> actualKeys = new ArrayList<>();
        Iterator<String> names = actual.keys();
        while (names.hasNext()) {
            actualKeys.add(names.next());
        }
        List<String> expectedKeys = new ArrayList<>(expected.keySet());
        Collections.sort(actualKeys);
        Collections.sort(expectedKeys);
        Assert.assertEquals("keys of " + actual, expectedKeys, actualKeys);
        for (Map.Entry<String, Object> entry : expected.entrySet()) {
            assertValue(entry.getKey(), entry.getValue(), actual.get(entry.getKey()));
        }
    }

    /**
     * Asserts one value; numbers are compared as numbers, maps as JSON objects.
     */
    private static void assertValue(String key, Object expected, Object actual) throws JSONException {
        if (expected instanceof Number) {
            Assert.assertTrue(key + " is not a number: " + actual, actual instanceof Number);
            double want = ((Number) expected).doubleValue();
            Assert.assertEquals(key, want, ((Number) actual).doubleValue(), Math.abs(want) * 1e-9);
        } else if (expected instanceof Map) {
            Assert.assertTrue(key + " is not an object: " + actual, actual instanceof JSONObject);
            @SuppressWarnings("unchecked") Map<String, Object> map = (Map<String, Object>) expected;
            assertSegmentation(new HashMap<>(map), (JSONObject) actual);
        } else {
            Assert.assertEquals(key, expected, actual);
        }
    }
}
