package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;

/**
 * A user's thumbs up or thumbs down for an answer of a model.
 */
public enum AiRating {
    /**
     * The user liked the answer.
     */
    THUMBS_UP("thumbs_up"),
    /**
     * The user did not like the answer.
     */
    THUMBS_DOWN("thumbs_down");

    private final @NonNull String value;

    AiRating(@NonNull String value) {
        this.value = value;
    }

    /**
     * @return the value the AI events carry for this rating
     */
    public @NonNull String getValue() {
        return value;
    }
}
