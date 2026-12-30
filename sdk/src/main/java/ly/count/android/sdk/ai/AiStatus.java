package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;

/**
 * How a model call or a tool call ended, as AI observability records it.
 */
public enum AiStatus {
    /**
     * The call returned its answer.
     */
    SUCCESS("success"),
    /**
     * The call failed.
     */
    ERROR("error"),
    /**
     * The call started but never ended, for example a streamed answer the app stopped reading. Only for model calls.
     */
    INCOMPLETE("incomplete");

    private final @NonNull String value;

    AiStatus(@NonNull String value) {
        this.value = value;
    }

    /**
     * @return the value the AI events carry for this outcome
     */
    public @NonNull String getValue() {
        return value;
    }
}
