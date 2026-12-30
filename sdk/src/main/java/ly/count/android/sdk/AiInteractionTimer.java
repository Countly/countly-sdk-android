package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiStatus;
import ly.count.android.sdk.ai.AiUsage;

/**
 * Times one model call, from {@link ModuleAi.Ai#startInteraction(String, String)} to {@link #end(AiUsage, AiStatus)} or
 * {@link #fail(String)}, and records it then. It measures on a clock that a change of the device time does not move, like the
 * timed events. A timer ends once; its methods can be called from any thread.
 * <p>
 * A call that is still open when the SDK is stopped or the device ID changes without merge is recorded then, as
 * {@link AiStatus#INCOMPLETE}. A timer that the app drops without ending it records nothing, and neither does one that ran
 * without the consent for events, even if only for a part of its time.
 */
public class AiInteractionTimer {
    private final @NonNull ModuleAi module;
    private final @Nullable String model;
    private final @Nullable String provider;
    private final @NonNull String runId;
    private final int period;
    private final long startedAt;
    private Long firstTokenAt;
    private boolean ended;

    /**
     * Starts the timer. The run of the call is settled here, because the next run can have begun when the call ends.
     *
     * @param module the AI module of the SDK that starts the timer
     * @param model the model that is called
     * @param provider the provider of the model, or null
     */
    AiInteractionTimer(@NonNull ModuleAi module, @Nullable String model, @Nullable String provider) {
        this.module = module;
        this.model = model;
        this.provider = provider;
        this.runId = module.runIdForNewCall("startInteraction");
        this.period = module.currentPeriod();
        this.startedAt = UtilsTime.monotonicTimeMs();
    }

    /**
     * Marks the moment the first token of the answer or of its reasoning arrived, for the time to first token. Only the first
     * call counts.
     *
     * @return this timer, for chaining calls
     */
    public @NonNull AiInteractionTimer firstToken() {
        synchronized (this) {
            if (ended || firstTokenAt != null) {
                return this;
            }
            firstTokenAt = UtilsTime.monotonicTimeMs();
        }
        // only the call that counts, because an app can report every token of an answer
        module.L.i("[Ai] Calling firstToken, " + about());
        return this;
    }

    /**
     * Ends the timer and records the call with its token counts and status.
     *
     * @param usage token counts of the call, or null when the model reported none
     * @param status how the call ended
     * @return the IDs of the recorded call, to rate its answer later; null when nothing was recorded or the timer had ended
     */
    public @Nullable AiPromptInfo end(@Nullable AiUsage usage, @Nullable AiStatus status) {
        module.L.i("[Ai] Calling end, " + about() + ", status:[" + status + "], usageProvided:[" + (usage != null) + "]");
        return finish(new AiInteraction().setUsage(usage).setStatus(status), "end");
    }

    /**
     * Ends the timer and records the call with every value the interaction gives: finish reason, tools, text, conversation.
     * A value the interaction leaves unset comes from the timer: the model and provider it was started with, the latency and
     * the time to first token it measured.
     *
     * @param interaction the values of the call
     * @return the IDs of the recorded call, to rate its answer later; null when nothing was recorded or the timer had ended
     */
    public @Nullable AiPromptInfo end(@Nullable AiInteraction interaction) {
        module.L.i("[Ai] Calling end with an interaction, " + about() + ", interaction:[" + interaction + "]");
        return finish(interaction != null ? interaction : new AiInteraction(), "end");
    }

    /**
     * Ends the timer and records the call as failed.
     *
     * @param error the error of the call, or null when there is no text
     * @return the IDs of the recorded call; null when nothing was recorded or the timer had ended
     */
    public @Nullable AiPromptInfo fail(@Nullable String error) {
        module.L.i("[Ai] Calling fail, " + about() + ", errorProvided:[" + (error != null) + "]");
        return finish(new AiInteraction().setStatus(AiStatus.ERROR).setError(error), "fail");
    }

    /**
     * @return what the timer was started with, for the log line of each public call
     */
    private @NonNull String about() {
        return "model:[" + model + "], provider:[" + provider + "], runId:[" + runId + "]";
    }

    /**
     * Ends the timer once and records the call; the timer's values fill what the app's values leave unset.
     *
     * @param interaction the values of the app
     * @param method the public method, for the log
     * @return the IDs of the recorded call, or null
     */
    private @Nullable AiPromptInfo finish(@NonNull AiInteraction interaction, @NonNull String method) {
        ModuleAi.TimerValues measured = endAndMeasure();
        if (measured == null) {
            module.timerEndedTwice(method);
            return null;
        }
        module.timerEnded(this);
        return module.record(interaction, method, measured);
    }

    /**
     * Ends the timer and records its call as incomplete with what the timer knows; does nothing when the timer has ended.
     */
    void recordAsIncomplete() {
        ModuleAi.TimerValues measured = endAndMeasure();
        if (measured != null) {
            module.record(new AiInteraction().setStatus(AiStatus.INCOMPLETE), "startInteraction", measured);
        }
    }

    /**
     * Ends the timer.
     *
     * @return what the timer measured and was started with, or null when it has ended before
     */
    private synchronized @Nullable ModuleAi.TimerValues endAndMeasure() {
        if (ended) {
            return null;
        }
        ended = true;
        long now = UtilsTime.monotonicTimeMs();
        return new ModuleAi.TimerValues(model, provider, runId, period, (double) (now - startedAt), firstTokenAt == null ? null : (double) (firstTokenAt - startedAt));
    }
}
