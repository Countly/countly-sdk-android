package ly.count.android.sdk.internal;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;

/** What the server answered to a request */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class ServerAnswer {
    /** The HTTP status, 0 when no answer came */
    public final int status;
    /** The text of the answer, empty when it has none */
    @NonNull public final String text;

    /**
     * An answer.
     *
     * @param status the HTTP status, 0 when no answer came
     * @param text the text of the answer, empty when it has none
     */
    public ServerAnswer(int status, @NonNull String text) {
        this.status = status;
        this.text = text;
    }
}
