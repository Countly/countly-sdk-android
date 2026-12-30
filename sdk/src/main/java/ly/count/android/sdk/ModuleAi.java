package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.android.sdk.ai.AiFeedback;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiModelPrice;
import ly.count.android.sdk.ai.AiPromptCallback;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiRating;
import ly.count.android.sdk.ai.AiRequestConfig;
import ly.count.android.sdk.ai.AiRunIdProvider;
import ly.count.android.sdk.ai.AiStatus;
import ly.count.android.sdk.ai.AiToolCall;
import ly.count.android.sdk.ai.AiToolRun;
import ly.count.android.sdk.ai.AiToolType;
import ly.count.android.sdk.ai.AiUsage;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * AI observability: records model calls, tool calls and ratings of answers as the four AI events the server's AI analytics
 * reads. The events are internal events under the "events" consent; developer strings follow the internal value limit,
 * while previews and tool argument values have caps of their own. Run and prompt IDs are never cut: the server joins the
 * events of a run by them.
 */
public class ModuleAi extends ModuleBase {
    static final String EVENT_KEY_PREFIX = "[CLY]_llm_";
    static final String INTERACTION = "[CLY]_llm_interaction";
    static final String TOOL_USED = "[CLY]_llm_tool_used";
    static final String TOOL_PARAMETER = "[CLY]_llm_tool_usage_parameter";
    static final String FEEDBACK = "[CLY]_llm_interaction_feedback";
    static final int SCHEMA_VERSION = 2;
    static final String MANUAL = "manual";
    static final String RUN = "run";
    private static final String TAG = "[ModuleAi] ";
    private static final int MAX_ARGUMENTS = 100;
    private static final int NO_CONSENT = -1;
    // the last millisecond of the year 9999, a later time names no date
    private static final long LAST_DATE_MS = 253_402_300_799_999L;
    private static final String[] HOST_TYPES = { "vendor_direct", "azure_openai", "gateway", "local_infra", UtilsAi.UNKNOWN };

    final Ai aiInterface;
    final int level;
    final int previewLength;
    final int paramLength;
    final @NonNull String environment;
    final @NonNull String source;
    final @NonNull List<String> tags;
    final @NonNull Map<String, AiModelPrice> prices;
    final @Nullable AiRunIdProvider runIdProvider;
    final @Nullable AiPromptCallback promptCallback;
    // weak, so a timer that the app drops goes away
    private final Set<AiInteractionTimer> openTimers = Collections.newSetFromMap(new WeakHashMap<AiInteractionTimer, Boolean>());
    // grows when a call that started before can not be recorded any more
    private final AtomicInteger period = new AtomicInteger();

    ModuleAi(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        L.v(TAG + "Initialising");

        ConfigAi options = config.ai;
        synchronized (options) {
            level = options.observabilityLevel;
            previewLength = options.textPreviewLength;
            paramLength = options.paramValueLength;
            environment = options.environment;
            source = options.source;
            tags = Collections.unmodifiableList(new ArrayList<>(options.tags));
            prices = Collections.unmodifiableMap(new LinkedHashMap<>(options.modelPrices));
            runIdProvider = options.runIdProvider;
            promptCallback = options.promptCallback;
            for (String warning : options.warnings) {
                L.w("[ConfigAi] " + warning);
                healthTracker.recordLogCode("w121");
            }
        }
        L.i(TAG + "the options are applied, observabilityLevel:[" + level + "], textPreviewLength:[" + previewLength + "], paramValueLength:[" + paramLength
            + "], environment:[" + environment + "], source:[" + source + "], tagCount:[" + tags.size() + "], modelPriceCount:[" + prices.size()
            + "], runIdProviderProvided:[" + (runIdProvider != null) + "], promptCallbackProvided:[" + (promptCallback != null) + "]");

        aiInterface = new Ai();
    }

    /**
     * Drops the open calls once the consent for events is removed, like the running timed events, so that none of them is
     * recorded after the consent is given again.
     */
    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (!newConsent && consentChangeDelta.contains(Countly.CountlyFeatureNames.events)) {
            L.d(TAG + "onConsentChanged, the consent for events was removed, the open calls are dropped");
            period.incrementAndGet();
        }
    }

    /**
     * Nothing to stop: a stop that keeps the stored data has recorded the open timers before.
     */
    @Override
    void halt() {
    }

    /**
     * What every event of one call shares.
     */
    private static final class Call {
        final @NonNull String method;
        final @NonNull UtilsTime.Instant instant;
        final @NonNull String runId;
        final @Nullable String threadId;

        /**
         * @param method the public method, for the log
         * @param instant the time of every event of the call
         * @param runId the run of the call
         * @param threadId the conversation of the call, or null
         */
        Call(@NonNull String method, @NonNull UtilsTime.Instant instant, @NonNull String runId, @Nullable String threadId) {
            this.method = method;
            this.instant = instant;
            this.runId = runId;
            this.threadId = threadId;
        }

        /**
         * @param key one of the AI event keys
         * @param fields the segmentation
         * @return an event of the call
         */
        @NonNull Event event(@NonNull String key, @NonNull Map<String, Object> fields) {
            Event event = new Event(key, instant.timestampMs, instant.hour, instant.dow);
            event.segmentation = fields;
            return event;
        }
    }

    /**
     * What a timer measured and was started with, used for each value the app's interaction leaves unset.
     */
    static final class TimerValues {
        final @Nullable String model;
        final @Nullable String provider;
        final @NonNull String runId;
        final int period;
        final @NonNull Double latencyMs;
        final @Nullable Double timeToFirstTokenMs;

        /**
         * @param model the model the timer was started with
         * @param provider the provider the timer was started with
         * @param runId the run that was open when the timer was started
         * @param period the period the timer was started in, from {@link #currentPeriod()}
         * @param latencyMs the measured latency
         * @param timeToFirstTokenMs the measured time to first token, or null when no first token was marked
         */
        TimerValues(@Nullable String model, @Nullable String provider, @NonNull String runId, int period, @NonNull Double latencyMs, @Nullable Double timeToFirstTokenMs) {
            this.model = model;
            this.provider = provider;
            this.runId = runId;
            this.period = period;
            this.latencyMs = latencyMs;
            this.timeToFirstTokenMs = timeToFirstTokenMs;
        }
    }

    /**
     * Records one model call and the tool events its level allows.
     *
     * @param interaction the call
     * @param method the public method, for the log
     * @param timer what a timer measured, or null for a call the app recorded itself
     * @return the IDs of the recorded call, or null when nothing was recorded
     */
    @Nullable AiPromptInfo recordInteractionInternal(@Nullable AiInteraction interaction, @NonNull String method, @Nullable TimerValues timer) {
        if (interaction == null) {
            warn(method, "the interaction is missing, the call is ignored", "w700");
            return null;
        }
        if (!mayRecord(method)) {
            return null;
        }
        int startedIn = timer != null ? timer.period : currentPeriod();
        String runId = rawText(interaction.getRunId());
        if (runId == null) {
            runId = timer != null ? timer.runId : runIdForNewCall(method);
        }
        // asked after the run ID provider, which is code of the app and can change the consent or the user
        if (startedIn != currentPeriod()) {
            L.d(TAG + method + ", the consent for events was not given for the whole call or the user has changed, nothing is recorded");
            return null;
        }
        Call call = new Call(method, instant(interaction.getEndedAt(), method), runId, text(interaction.getThreadId(), method));
        List<AiToolCall> tools = validTools(interaction.getTools(), method);
        Map<String, Object> fields = interactionFields(interaction, call, tools, timer);
        String eventId = (String) fields.get("event_id");
        List<Event> events = new ArrayList<>();
        events.add(call.event(INTERACTION, fields));
        events.addAll(toolEvents(tools, call, eventId, INTERACTION, context(interaction.getAgentName(), interaction.getWorkflowName(), interaction.getTraceId(), method)));
        if (!emit(events, method)) {
            return null;
        }
        return new AiPromptInfo(runId, eventId, (Integer) fields.get("generation_index"), (String) fields.get("provider"), (String) fields.get("model"), interaction.getStatus(), call.threadId);
    }

    /**
     * Records the tool calls of a run that called no model, with the run as their parent.
     *
     * @param run the run
     * @param method the public method, for the log
     */
    void recordToolCallsInternal(@Nullable AiToolRun run, @NonNull String method) {
        if (run == null) {
            warn(method, "the run is missing, the call is ignored", "w700");
            return;
        }
        String runId = rawText(run.getRunId());
        List<AiToolCall> tools = validTools(run.getTools(), method);
        if (runId == null || tools.isEmpty()) {
            warn(method, "a run ID and at least one tool are required, the call is ignored", "w700");
            return;
        }
        if (level < 1) {
            L.d(TAG + method + ", observability level 0 records no tool events");
            return;
        }
        if (!mayRecord(method)) {
            return;
        }
        Call call = new Call(method, instant(run.getEndedAt(), method), runId, text(run.getThreadId(), method));
        emit(toolEvents(tools, call, runId, RUN, context(run.getAgentName(), run.getWorkflowName(), run.getTraceId(), method)), method);
    }

    /**
     * Records one rating of a run, or of one model call when a run ID different from the prompt ID is given.
     *
     * @param feedback the rating
     * @param method the public method, for the log
     */
    void recordFeedbackInternal(@Nullable AiFeedback feedback, @NonNull String method) {
        if (feedback == null) {
            warn(method, "the feedback is missing, the call is ignored", "w700");
            return;
        }
        String promptId = rawText(feedback.getPromptId());
        String rating = text(feedback.getRating(), method);
        if (promptId == null || rating == null) {
            warn(method, "a prompt ID and a rating are required, the call is ignored", "w700");
            return;
        }
        if (!mayRecord(method)) {
            return;
        }
        String runId = rawText(feedback.getRunId());
        if (runId == null) {
            runId = promptId;
        }
        Call call = new Call(method, UtilsTime.getCurrentInstant(), runId, text(feedback.getThreadId(), method));
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", promptId);
        fields.put("parent_event_key", runId.equals(promptId) ? RUN : INTERACTION);
        fields.put("rating", rating);
        Double score = feedback.getScore();
        if (score != null && (score.isNaN() || score.isInfinite())) {
            warn(method, "the score must be a finite number, it is ignored", "w750");
            score = null;
        }
        String category = text(feedback.getCategory(), method);
        if (rating.equals(AiRating.THUMBS_UP.getValue()) || rating.equals(AiRating.THUMBS_DOWN.getValue())) {
            fields.put("rating_kind", "binary");
        } else if (score != null) {
            fields.put("rating_kind", "score");
        } else {
            fields.put("rating_kind", category != null ? "category" : "other");
        }
        put(fields, "score", score);
        put(fields, "category", category);
        put(fields, "comment", text(feedback.getComment(), method));
        put(fields, "model", text(feedback.getModel(), method));
        put(fields, "provider", UtilsAi.normalizeProvider(text(feedback.getProvider(), method)));
        fields.putAll(context(feedback.getAgentName(), feedback.getWorkflowName(), feedback.getTraceId(), method));
        emit(Collections.singletonList(call.event(FEEDBACK, fields)), method);
    }

    /**
     * Calls the prompt callback of the config, if any, with the IDs of a recorded call. The app's exception is logged.
     *
     * @param info the IDs of the recorded call, or null when nothing was recorded
     */
    void notifyPrompt(@Nullable AiPromptInfo info) {
        if (info == null || promptCallback == null) {
            return;
        }
        try {
            promptCallback.onPrompt(info);
        } catch (Exception e) {
            L.w(TAG + "the prompt callback threw, [" + e + "]");
        }
    }

    /**
     * @param method the public method, for the log
     * @return true while this module belongs to a running SDK, the events consent is given and the server allows tracking
     */
    boolean mayRecord(@NonNull String method) {
        if (ignoredAfterStop("[Ai] " + method)) {
            return false;
        }
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.events)) {
            L.v(TAG + method + ", the consent for events is not given, nothing is recorded");
            return false;
        }
        if (!configProvider.getTrackingEnabled()) {
            warn(method, "tracking is turned off by the server, nothing is recorded", "w505");
            return false;
        }
        return true;
    }

    /**
     * The period a call that starts now belongs to. The call is recorded only when it ends in the same one: a new period begins
     * when the consent for events is removed, when the SDK changes to another user and when it stops.
     *
     * @return the period, or {@link #NO_CONSENT} while the consent for events is not given
     */
    int currentPeriod() {
        // read before the consent, so that a removal on another thread is seen in one of the two
        int current = period.get();
        return consentProvider.getConsent(Countly.CountlyFeatureNames.events) ? current : NO_CONSENT;
    }

    /**
     * @return the fields of the interaction event of a call
     */
    private @NonNull Map<String, Object> interactionFields(@NonNull AiInteraction it, @NonNull Call call, @NonNull List<AiToolCall> tools, @Nullable TimerValues timer) {
        String method = call.method;
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", fields.get("event_id"));
        fields.put("parent_event_key", INTERACTION);
        fields.put("generation_index", index(it.getGenerationIndex(), method));
        put(fields, "parent_prompt_id", rawText(it.getParentRunId()));
        String model = rawText(it.getModel());
        if (model == null && timer != null) {
            model = rawText(timer.model);
        }
        String givenProvider = rawText(it.getProvider());
        if (givenProvider == null && timer != null) {
            givenProvider = rawText(timer.provider);
        }
        String provider = UtilsAi.normalizeProvider(givenProvider);
        if (provider == null) {
            provider = UtilsAi.providerFromModel(model);
        }
        if (provider == null) {
            provider = UtilsAi.UNKNOWN;
        }
        fields.put("model", model != null ? cut(model, method) : UtilsAi.UNKNOWN);
        fields.put("provider", cut(provider, method));
        String[] host = UtilsAi.classifyApiHost(it.getApiBaseUrl());
        String hostType = host[0];
        if (it.getApiHostType() != null) {
            if (isHostType(it.getApiHostType())) {
                hostType = it.getApiHostType();
            } else {
                warn(method, "apiHostType is not a known kind of endpoint, it is ignored", "w700");
            }
        }
        fields.put("api_host_type", hostType);
        fields.put("status", it.getStatus() != null ? it.getStatus().getValue() : UtilsAi.UNKNOWN);
        String[] finishReason = UtilsAi.normalizeFinishReason(it.getFinishReason());
        fields.put("finish_reason", finishReason[0]);
        UtilsAi.UsageSplit usage = UtilsAi.splitUsage(validUsage(it.getUsage(), method));
        if (usage.clamped) {
            warn(method, "the token parts add up to more than their total and were cut", "w700");
        }
        fields.put("usage_state", usage.reported ? "reported" : UtilsAi.NOT_REPORTED);
        UtilsAiCost.CostResult cost = UtilsAiCost.calculateCost(model, usage, prices);
        fields.put("cost_priced", cost.priced);
        JSONObject metadata = metadata(it.getProviderMetadata(), method);
        if (givenProvider != null && !givenProvider.equals(provider)) {
            putJson(metadata, "provider_id", cut(givenProvider, method));
        }
        if (metadata.length() > 0) {
            fields.put("provider_metadata", metadata);
        }
        put(fields, "api_host", host[1] != null ? cut(host[1], method) : null);
        Double latency = number(it.getLatencyMs(), "latencyMs", method);
        if (latency == null && timer != null) {
            latency = timer.latencyMs;
        }
        Double runLatency = number(it.getRunLatencyMs(), "runLatencyMs", method);
        put(fields, "latency_total", latency);
        put(fields, "run_latency_total", runLatency != null ? runLatency : latency);
        fields.putAll(usage.asFields());
        fields.putAll(cost.fields());
        fields.putAll(context(it.getAgentName(), it.getWorkflowName(), it.getTraceId(), method));
        Integer stepCount = it.getStepCount();
        if (stepCount != null && stepCount < 0) {
            warn(method, "stepCount must be a number of at least 0, it is ignored", "w750");
        } else if (stepCount != null && stepCount > 0) {
            fields.put("step_count", stepCount);
        }
        put(fields, "span_id", text(it.getSpanId(), method));
        put(fields, "parent_span_id", text(it.getParentSpanId(), method));
        put(fields, "response_id", text(it.getResponseId(), method));
        put(fields, "response_model", text(it.getResponseModel(), method));
        String requested = rawText(it.getModelRequested());
        if (requested != null && !requested.equals(model)) {
            fields.put("model_requested", cut(requested, method));
        }
        if (finishReason[1] != null) {
            fields.put("finish_reason_raw", cut(finishReason[1], method));
        }
        Double timeToFirstToken = number(it.getTimeToFirstTokenMs(), "timeToFirstTokenMs", method);
        if (timeToFirstToken == null && timer != null) {
            timeToFirstToken = timer.timeToFirstTokenMs;
        }
        put(fields, "latency_ttft", timeToFirstToken);
        fields.putAll(requestFields(it.getRequestConfig(), method));
        put(fields, "error", text(it.getError(), method));
        if (!tools.isEmpty()) {
            Set<String> names = new LinkedHashSet<>();
            for (AiToolCall tool : tools) {
                names.add(cut(tool.getName(), method));
            }
            fields.put("tools_requested", UtilsAi.joinNames(names));
            fields.put("tool_request_count", tools.size());
        }
        if (level >= 2) {
            preview(fields, "text_input_preview", it.getTextInput());
            preview(fields, "text_output_preview", it.getTextOutput());
            preview(fields, "text_reasoning_preview", it.getTextReasoning());
        }
        return fields;
    }

    /**
     * @return one tool event for each tool call from observability level 1, and at level 2 its error text and one event for each
     * argument, up to the limit: the model picks the arguments
     */
    private @NonNull List<Event> toolEvents(@NonNull List<AiToolCall> tools, @NonNull Call call, @NonNull String parentId, @NonNull String parentKey, @NonNull Map<String, Object> context) {
        List<Event> events = new ArrayList<>();
        if (level < 1) {
            return events;
        }
        String method = call.method;
        for (AiToolCall tool : tools) {
            Map<String, Object> fields = child(call, parentId, parentKey, tool, context);
            if (tool.getType() == null) {
                warn(method, "the tool type is missing, function_call is used", "w700");
            }
            fields.put("type", tool.getType() != null ? tool.getType().getValue() : AiToolType.FUNCTION_CALL.getValue());
            String status = null;
            if (tool.getStatus() == AiStatus.SUCCESS || tool.getStatus() == AiStatus.ERROR) {
                status = tool.getStatus().getValue();
            } else if (tool.getStatus() != null) {
                warn(method, "the tool status must be SUCCESS or ERROR, unknown is used", "w700");
            }
            fields.put("status", status != null ? status : UtilsAi.UNKNOWN);
            put(fields, "latency", number(tool.getLatencyMs(), "latencyMs", method));
            if (level >= 2) {
                put(fields, "error", text(tool.getError(), method));
            }
            events.add(call.event(TOOL_USED, fields));
        }
        if (level < 2) {
            return events;
        }
        int most = Math.min(MAX_ARGUMENTS, _cly.sdkInternalLimits_.maxSegmentationValues);
        for (AiToolCall tool : tools) {
            List<Map.Entry<String, Object>> arguments = arguments(tool.getArguments(), method);
            if (arguments.size() > most) {
                warn(method, "a tool call has [" + arguments.size() + "] arguments, more than the limit of [" + most + "], the rest is left out", "w203");
                arguments = arguments.subList(0, most);
            }
            for (Map.Entry<String, Object> argument : arguments) {
                String text = UtilsAi.paramText(argument.getValue());
                if (text == null) {
                    L.d(TAG + method + ", an argument value can not be written as JSON and is left out");
                    continue;
                }
                UtilsAi.CutText value = UtilsAi.cutText(text, paramLength);
                Map<String, Object> fields = child(call, parentId, parentKey, tool, context);
                fields.put("param_name", cut(argument.getKey(), method));
                fields.put("param_value", value.text);
                fields.put("param_value_state", value.truncated ? "truncated" : "complete");
                if (value.truncated) {
                    fields.put("param_value_length", UtilsAi.length(text));
                }
                events.add(call.event(TOOL_PARAMETER, fields));
            }
        }
        return events;
    }

    /**
     * @return the named arguments of a tool call: the entries of a map or a JSON object, or any other value under the name
     * "input", nothing when there are none or when the app's map throws while it is read
     */
    private @NonNull List<Map.Entry<String, Object>> arguments(@Nullable Object arguments, @NonNull String method) {
        List<Map.Entry<String, Object>> named = new ArrayList<>();
        try {
            if (arguments instanceof Map) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) arguments).entrySet()) {
                    named.add(new AbstractMap.SimpleEntry<>(String.valueOf(entry.getKey()), entry.getValue()));
                }
            } else if (arguments instanceof JSONObject) {
                for (Iterator<String> names = ((JSONObject) arguments).keys(); names.hasNext(); ) {
                    String name = names.next();
                    named.add(new AbstractMap.SimpleEntry<>(name, ((JSONObject) arguments).opt(name)));
                }
            } else if (arguments != null && arguments != JSONObject.NULL && !"".equals(arguments)) {
                named.add(new AbstractMap.SimpleEntry<>("input", arguments));
            }
            return named;
        } catch (RuntimeException e) {
            warn(method, "the arguments of a tool can not be read and are left out, [" + e + "]", "w206");
            return Collections.emptyList();
        }
    }

    /**
     * @return the fields every tool and argument event of a tool call shares
     */
    private @NonNull Map<String, Object> child(@NonNull Call call, @NonNull String parentId, @NonNull String parentKey, @NonNull AiToolCall tool, @NonNull Map<String, Object> context) {
        Map<String, Object> fields = envelope(call);
        fields.put("prompt_id", parentId);
        fields.put("parent_event_key", parentKey);
        fields.put("tool_name", cut(tool.getName(), call.method));
        put(fields, "call_id", text(tool.getCallId(), call.method));
        fields.putAll(context);
        return fields;
    }

    /**
     * @return the fields every AI event carries, with a new event ID
     */
    private @NonNull Map<String, Object> envelope(@NonNull Call call) {
        Map<String, Object> fields = new HashMap<>();
        fields.put("event_id", newId());
        fields.put("run_id", call.runId);
        fields.put("schema_version", SCHEMA_VERSION);
        fields.put("sdk_version", _cly.COUNTLY_SDK_VERSION_STRING);
        fields.put("sdk_core_version", _cly.DEFAULT_COUNTLY_SDK_VERSION_STRING);
        fields.put("sdk_adapter", MANUAL);
        fields.put("environment", cut(environment, call.method));
        fields.put("source", cut(source, call.method));
        put(fields, "thread_id", call.threadId);
        if (!tags.isEmpty()) {
            List<String> cutTags = new ArrayList<>();
            for (String tag : tags) {
                cutTags.add(cut(tag, call.method));
            }
            fields.put("tags", UtilsAi.joinNames(cutTags));
        }
        return fields;
    }

    /**
     * Records the events of one call through the event queue. Everything the app passed is read before, so that an exception of
     * the app's objects can not leave a call half recorded.
     *
     * @return false when the events module is gone, because the SDK is being stopped
     */
    private boolean emit(@NonNull List<Event> events, @NonNull String method) {
        ModuleEvents eventsModule = sibling(_cly.moduleEvents);
        if (eventsModule == null) {
            L.w(TAG + method + ", the events module is gone, the call is not recorded");
            return false;
        }
        eventsModule.recordAiEventsInternal(events);
        return true;
    }

    /**
     * The run of a model call that starts now and that the app gave no run ID.
     *
     * @param method the public method, for the log
     * @return the answer of the run ID provider of the config, or a new ID when there is none or it failed
     */
    @NonNull String runIdForNewCall(@NonNull String method) {
        String provided = null;
        if (runIdProvider != null) {
            try {
                provided = rawText(runIdProvider.getRunId());
            } catch (Exception e) {
                L.w(TAG + method + ", the run ID provider threw, a new run ID is used, [" + e + "]");
            }
        }
        return provided != null ? provided : newId();
    }

    /**
     * @return the time of the events of a call: its end time when it names a date, else now
     */
    private @NonNull UtilsTime.Instant instant(@Nullable Long endedAt, @NonNull String method) {
        if (endedAt == null) {
            return UtilsTime.getCurrentInstant();
        }
        if (endedAt <= 0 || endedAt > LAST_DATE_MS) {
            warn(method, "endedAt is not a valid millisecond timestamp, the current time is used", "w750");
            return UtilsTime.getCurrentInstant();
        }
        return UtilsTime.Instant.get(endedAt);
    }

    /**
     * @return the agent, workflow and trace fields that were given
     */
    private @NonNull Map<String, Object> context(@Nullable String agent, @Nullable String workflow, @Nullable String trace, @NonNull String method) {
        Map<String, Object> context = new HashMap<>();
        put(context, "agent_name", text(agent, method));
        put(context, "workflow_name", text(workflow, method));
        put(context, "trace_id", text(trace, method));
        return context;
    }

    /**
     * @return the tool calls that have a name, in their order, none when the app's list throws while it is read
     */
    private @NonNull List<AiToolCall> validTools(@Nullable List<AiToolCall> tools, @NonNull String method) {
        List<AiToolCall> valid = new ArrayList<>();
        if (tools == null) {
            return valid;
        }
        try {
            for (AiToolCall tool : tools) {
                if (tool != null && rawText(tool.getName()) != null) {
                    valid.add(tool);
                }
            }
            if (valid.size() < tools.size()) {
                warn(method, "a tool that is missing or has no name is left out", "w700");
            }
            return valid;
        } catch (RuntimeException e) {
            warn(method, "the tools can not be read and are left out, [" + e + "]", "w206");
            return new ArrayList<>();
        }
    }

    /**
     * @return a copy of the token counts without the counts below 0, or null for none
     */
    private @Nullable AiUsage validUsage(@Nullable AiUsage usage, @NonNull String method) {
        if (usage == null) {
            return null;
        }
        return new AiUsage()
            .setInput(count(usage.getInput(), method))
            .setOutput(count(usage.getOutput(), method))
            .setCacheRead(count(usage.getCacheRead(), method))
            .setCacheWrite(count(usage.getCacheWrite(), method))
            .setReasoning(count(usage.getReasoning(), method))
            .setInputAudio(count(usage.getInputAudio(), method))
            .setInputImage(count(usage.getInputImage(), method))
            .setOutputAudio(count(usage.getOutputAudio(), method))
            .setOutputImage(count(usage.getOutputImage(), method));
    }

    /**
     * @return the token count, or null when it is below 0
     */
    private @Nullable Integer count(@Nullable Integer value, @NonNull String method) {
        if (value != null && value < 0) {
            warn(method, "a token count must be a number of at least 0, it is ignored", "w750");
            return null;
        }
        return value;
    }

    /**
     * @return the fields of the settings a call was made with
     */
    private @NonNull Map<String, Object> requestFields(@Nullable AiRequestConfig config, @NonNull String method) {
        Map<String, Object> fields = new HashMap<>();
        if (config == null) {
            return fields;
        }
        finite(fields, "config_temperature", config.getTemperature(), method);
        finite(fields, "config_top_p", config.getTopP(), method);
        put(fields, "config_max_tokens", config.getMaxTokens());
        finite(fields, "config_frequency_penalty", config.getFrequencyPenalty(), method);
        finite(fields, "config_presence_penalty", config.getPresencePenalty(), method);
        put(fields, "config_stream", config.getStream());
        return fields;
    }

    /**
     * Puts a setting that is a finite number.
     */
    private void finite(@NonNull Map<String, Object> fields, @NonNull String name, @Nullable Double value, @NonNull String method) {
        if (value == null) {
            return;
        }
        if (value.isNaN() || value.isInfinite()) {
            warn(method, "a request setting must be a finite number, it is ignored", "w750");
            return;
        }
        fields.put(name, value);
    }

    /**
     * @return a copy of the provider metadata values that JSON can hold, within the limits of a segmentation, nothing when the
     * app's map throws while it is read
     */
    private @NonNull JSONObject metadata(@Nullable Map<String, ?> metadata, @NonNull String method) {
        JSONObject kept = new JSONObject();
        if (metadata == null) {
            return kept;
        }
        try {
            for (Map.Entry<String, ?> entry : metadata.entrySet()) {
                Object value = UtilsAi.jsonValue(entry.getValue());
                if (entry.getKey() == null || value == null) {
                    warn(method, "a providerMetadata value can not be written as JSON and is left out", "w206");
                    continue;
                }
                putJson(kept, entry.getKey(), value);
            }
        } catch (RuntimeException e) {
            warn(method, "providerMetadata can not be read and is left out, [" + e + "]", "w206");
            return new JSONObject();
        }
        int most = _cly.sdkInternalLimits_.maxSegmentationValues;
        // the count holds the object itself
        int given = UtilsAi.countOfValues(kept) - 1;
        if (given > most) {
            warn(method, "providerMetadata has [" + given + "] values, more than the limit of [" + most + "], the rest is left out", "w203");
        }
        return entriesThatFit(kept, new AtomicInteger(most), method);
    }

    /**
     * Copies the entries of a JSON object that fit into the places left, with names and texts cut to the limits of a
     * segmentation. The entries are read in the order of their names. Every value takes one place, nested ones included. A nested
     * object keeps the entries that fit, any other value fits as a whole or is left out, because a part of a list can say something
     * else.
     *
     * @param entries values from {@link UtilsAi#jsonValue(Object)}
     * @param places how many values fit, lowered by the ones that are kept
     * @param method the public method, for the log
     * @return the entries that fit
     */
    private @NonNull JSONObject entriesThatFit(@NonNull JSONObject entries, @NonNull AtomicInteger places, @NonNull String method) {
        List<String> names = new ArrayList<>();
        for (Iterator<String> given = entries.keys(); given.hasNext(); ) {
            names.add(given.next());
        }
        Collections.sort(names);
        JSONObject kept = new JSONObject();
        for (String name : names) {
            Object value = entries.opt(name);
            boolean isObject = value instanceof JSONObject;
            int needed = isObject ? 1 : UtilsAi.countOfValues(value);
            if (needed > places.get()) {
                continue;
            }
            places.addAndGet(-needed);
            putJson(kept, cutName(name, method), isObject ? entriesThatFit((JSONObject) value, places, method) : cutTexts(value, method));
        }
        return kept;
    }

    /**
     * @param value a value from {@link UtilsAi#jsonValue(Object)}
     * @param method the public method, for the log
     * @return the value with its names and texts, nested ones included, cut to the limits of a segmentation
     */
    private @NonNull Object cutTexts(@NonNull Object value, @NonNull String method) {
        if (value instanceof String) {
            return cut((String) value, method);
        }
        if (value instanceof JSONArray) {
            JSONArray items = new JSONArray();
            for (int i = 0; i < ((JSONArray) value).length(); i++) {
                items.put(cutTexts(((JSONArray) value).opt(i), method));
            }
            return items;
        }
        if (value instanceof JSONObject) {
            JSONObject fields = new JSONObject();
            for (Iterator<String> names = ((JSONObject) value).keys(); names.hasNext(); ) {
                String name = names.next();
                putJson(fields, cutName(name, method), cutTexts(((JSONObject) value).opt(name), method));
            }
            return fields;
        }
        return value;
    }

    /**
     * Puts the preview of a text and whether it was cut.
     */
    private void preview(@NonNull Map<String, Object> fields, @NonNull String name, @Nullable String value) {
        UtilsAi.CutText cut = UtilsAi.preview(value, previewLength);
        if (cut != null) {
            fields.put(name, cut.text);
            fields.put(name + "_state", cut.truncated ? "truncated" : "complete");
        }
    }

    /**
     * @return the position of a call in its run, 0 when it is missing or below 0
     */
    private int index(@Nullable Integer index, @NonNull String method) {
        if (index == null) {
            return 0;
        }
        if (index < 0) {
            warn(method, "generationIndex must be a whole number of at least 0, 0 is used", "w750");
            return 0;
        }
        return index;
    }

    /**
     * @return the value when it is a finite number of at least 0, else null
     */
    private @Nullable Double number(@Nullable Double value, @NonNull String name, @NonNull String method) {
        if (value == null) {
            return null;
        }
        if (value.isNaN() || value.isInfinite() || value < 0) {
            warn(method, name + " must be a number of at least 0, it is ignored", "w750");
            return null;
        }
        return value;
    }

    /**
     * @return the value cut to the internal value limit, or null for a missing or blank value
     */
    private @Nullable String text(@Nullable String value, @NonNull String method) {
        String raw = rawText(value);
        return raw == null ? null : cut(raw, method);
    }

    /**
     * @return the value, or null for a missing or blank value
     */
    private static @Nullable String rawText(@Nullable String value) {
        return value == null || value.trim().isEmpty() ? null : value;
    }

    /**
     * @return the value cut to the internal value limit
     */
    private @NonNull String cut(@NonNull String value, @NonNull String method) {
        int limit = _cly.sdkInternalLimits_.maxValueSize;
        String cut = UtilsInternalLimits.cut(value, limit);
        if (cut.length() < value.length()) {
            warn(method, "a value of [" + value.length() + "] characters is longer than the value size limit of [" + limit + "], it is truncated", "w202");
        }
        return cut;
    }

    /**
     * @return the name of a value cut to the internal key limit
     */
    private @NonNull String cutName(@NonNull String name, @NonNull String method) {
        int limit = _cly.sdkInternalLimits_.maxKeyLength;
        String cut = UtilsInternalLimits.cut(name, limit);
        if (cut.length() < name.length()) {
            // without the name itself, because the model or the app can put what a user wrote into one
            warn(method, "a name of [" + name.length() + "] characters is longer than the key length limit of [" + limit + "], it is truncated", "w201");
        }
        return cut;
    }

    /**
     * Logs a warning of a public method and records its log code under the events area.
     */
    private void warn(@NonNull String method, @NonNull String reason, @NonNull String code) {
        L.w("[Ai] " + method + ", " + reason);
        healthTracker.recordLogCode(code, "events");
    }

    /**
     * @return true for one of the kinds of endpoint the server knows
     */
    private static boolean isHostType(@NonNull String value) {
        for (String type : HOST_TYPES) {
            if (type.equals(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Puts a value that is not null.
     */
    private static void put(@NonNull Map<String, Object> fields, @NonNull String name, @Nullable Object value) {
        if (value != null) {
            fields.put(name, value);
        }
    }

    /**
     * Puts a value into a JSON object.
     */
    private void putJson(@NonNull JSONObject object, @NonNull String name, @NonNull Object value) {
        try {
            object.put(name, value);
        } catch (JSONException e) {
            L.w(TAG + "a providerMetadata value was left out, [" + e + "]");
        }
    }

    /**
     * @return a new random ID
     */
    private static @NonNull String newId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Logs an unexpected error caught in a public method, so that it never reaches the app.
     *
     * @param method the public method
     * @param e the error
     */
    void internalError(@NonNull String method, @NonNull Exception e) {
        L.e("[Ai] " + method + ", an unexpected error was caught, [" + e + "]");
        healthTracker.recordLogCode("e901");
    }

    /**
     * Records a model call for a public method: under the SDK's lock, with unexpected errors caught, and then tells the
     * prompt callback.
     *
     * @param interaction the call
     * @param method the public method, for the log
     * @param timer what a timer measured, or null for a call the app recorded itself
     * @return the IDs of the recorded call, or null when nothing was recorded
     */
    @Nullable AiPromptInfo record(@Nullable AiInteraction interaction, @NonNull String method, @Nullable TimerValues timer) {
        AiPromptInfo info = null;
        synchronized (_cly) {
            try {
                info = recordInteractionInternal(interaction, method, timer);
            } catch (Exception e) {
                internalError(method, e);
            }
        }
        notifyPrompt(info);
        return info;
    }

    /**
     * Keeps a timer in the list of the open ones until it ends or the app drops it.
     *
     * @param timer the timer that was started
     */
    void timerStarted(@NonNull AiInteractionTimer timer) {
        synchronized (openTimers) {
            openTimers.add(timer);
        }
    }

    /**
     * Takes a timer out of the list of the open ones.
     *
     * @param timer the timer that has ended
     */
    void timerEnded(@NonNull AiInteractionTimer timer) {
        synchronized (openTimers) {
            openTimers.remove(timer);
        }
    }

    /**
     * @return the timers that the app started, still holds and has not ended, in no order
     */
    @NonNull List<AiInteractionTimer> openTimers() {
        synchronized (openTimers) {
            return new ArrayList<>(openTimers);
        }
    }

    /**
     * Records the call of every open timer as incomplete, for the moments after which such a call can not be recorded any more:
     * the SDK stops, or it changes to another user, who did not make the call.
     */
    void recordOpenTimers() {
        List<AiInteractionTimer> timers = openTimers();
        L.d(TAG + "recordOpenTimers, open timers:[" + timers.size() + "]");
        for (AiInteractionTimer timer : timers) {
            timerEnded(timer);
            timer.recordAsIncomplete();
        }
        period.incrementAndGet();
    }

    /**
     * Logs a timer that is ended again.
     *
     * @param method the timer method that was called
     */
    void timerEndedTwice(@NonNull String method) {
        warn(method, "the timer has already ended, the call is ignored", "w700");
    }

    /**
     * The AI observability interface of the SDK, from {@link Countly#ai()}.
     */
    public class Ai {
        /**
         * Records one model call, and from observability level 1 its tool calls. The prompt callback of the config gets the
         * IDs of the call.
         *
         * @param interaction the call
         * @return the IDs of the recorded call, to rate its answer later; null when nothing was recorded (no consent, the
         * server turned tracking off, or the call was invalid)
         */
        public @Nullable AiPromptInfo recordInteraction(@Nullable AiInteraction interaction) {
            L.i("[Ai] Calling recordInteraction, interaction:[" + interaction + "]");
            return record(interaction, "recordInteraction", null);
        }

        /**
         * Starts timing a model call. End the timer with {@link AiInteractionTimer#end(AiUsage, AiStatus)}, or with
         * {@link AiInteractionTimer#fail(String)} when the call failed; mark the first token of a streamed answer with
         * {@link AiInteractionTimer#firstToken()}.
         *
         * @param model the model that is called, for example "gemini-2.5-flash"
         * @param provider the provider of the model, for example "google", or null to read it from the model name
         * @return the timer of the call
         */
        public @NonNull AiInteractionTimer startInteraction(@Nullable String model, @Nullable String provider) {
            L.i("[Ai] Calling startInteraction, model:[" + model + "], provider:[" + provider + "]");
            AiInteractionTimer timer = new AiInteractionTimer(ModuleAi.this, model, provider);
            timerStarted(timer);
            return timer;
        }

        /**
         * Records the tool calls of a run that called no model. Observability level 0 records none. The tool calls a model asked
         * for belong into its call, see {@link AiInteraction#setTools(List)}: a tool call recorded both ways counts twice.
         *
         * @param run the run and its tool calls
         */
        public void recordToolCalls(@Nullable AiToolRun run) {
            synchronized (_cly) {
                L.i("[Ai] Calling recordToolCalls, run:[" + run + "]");
                try {
                    recordToolCallsInternal(run, "recordToolCalls");
                } catch (Exception e) {
                    internalError("recordToolCalls", e);
                }
            }
        }

        /**
         * Records a rating of an answer: of a whole run, or of one model call when the feedback names its run too.
         *
         * @param feedback the rating
         */
        public void recordFeedback(@Nullable AiFeedback feedback) {
            synchronized (_cly) {
                L.i("[Ai] Calling recordFeedback, feedback:[" + feedback + "]");
                try {
                    recordFeedbackInternal(feedback, "recordFeedback");
                } catch (Exception e) {
                    internalError("recordFeedback", e);
                }
            }
        }

        /**
         * Records a thumbs up or thumbs down for the answer of a recorded call. It rates the whole run of the call, and names
         * the model, provider and conversation of the call.
         *
         * @param info the IDs {@link #recordInteraction(AiInteraction)} or a timer returned
         * @param rating the rating
         */
        public void recordFeedback(@Nullable AiPromptInfo info, @Nullable AiRating rating) {
            synchronized (_cly) {
                L.i("[Ai] Calling recordFeedback with prompt info, info:[" + info + "], rating:[" + rating + "]");
                try {
                    if (info == null) {
                        warn("recordFeedback", "the prompt info is missing, the call is ignored", "w700");
                        return;
                    }
                    AiFeedback feedback = new AiFeedback(info.getRunId(), rating).setThreadId(info.getThreadId());
                    if (!UtilsAi.UNKNOWN.equals(info.getModel())) {
                        feedback.setModel(info.getModel());
                    }
                    if (!UtilsAi.UNKNOWN.equals(info.getProvider())) {
                        feedback.setProvider(info.getProvider());
                    }
                    recordFeedbackInternal(feedback, "recordFeedback");
                } catch (Exception e) {
                    internalError("recordFeedback", e);
                }
            }
        }

        /**
         * Records a thumbs up or thumbs down with the IDs a backend returned for a call it recorded.
         *
         * @param promptId the run ID to rate the whole run, or the event ID of one call together with its run ID
         * @param runId the run ID of the call when the prompt ID is its event ID, else null
         * @param rating the rating
         */
        public void recordFeedback(@Nullable String promptId, @Nullable String runId, @Nullable AiRating rating) {
            synchronized (_cly) {
                L.i("[Ai] Calling recordFeedback with IDs, promptId:[" + promptId + "], runId:[" + runId + "], rating:[" + rating + "]");
                try {
                    recordFeedbackInternal(new AiFeedback(promptId, rating).setRunId(runId), "recordFeedback");
                } catch (Exception e) {
                    internalError("recordFeedback", e);
                }
            }
        }
    }
}
