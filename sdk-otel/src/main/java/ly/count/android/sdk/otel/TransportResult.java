package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;

/** What became of a request. */
final class TransportResult {

    enum Kind {
        /** The server took it, perhaps without some of its entries. */
        ACCEPTED,
        /** Sending it again would end the same way. */
        REJECTED,
        /** It can be sent again later. */
        RETRY
    }

    @NonNull final Kind kind;
    /** How long the server asked to wait before the next request, or 0 when it did not. */
    final long retryAfterMs;
    /** What happened, for the log. */
    @NonNull final String detail;

    /**
     * @param kind what became of the request
     * @param retryAfterMs how long the server asked to wait, or 0
     * @param detail what happened, empty when there is nothing to tell
     */
    TransportResult(@NonNull Kind kind, long retryAfterMs, @NonNull String detail) {
        this.kind = kind;
        this.retryAfterMs = retryAfterMs;
        this.detail = detail;
    }
}
