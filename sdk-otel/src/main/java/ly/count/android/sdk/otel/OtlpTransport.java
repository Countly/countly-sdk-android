package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;

/** Sends the body of a telemetry request. */
interface OtlpTransport {

    /**
     * Sends a request and waits for the answer.
     *
     * @param signal the endpoint to send it to
     * @param body the request's body
     * @return what became of it
     */
    @NonNull TransportResult send(@NonNull Signal signal, @NonNull byte[] body);
}
