package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;

/** The three kinds of telemetry, each with its own endpoint. */
enum Signal {
    TRACES("traces", "spans"),
    METRICS("metrics", "metrics"),
    LOGS("logs", "log records");

    /** The last part of the endpoint's path. */
    @NonNull final String path;
    /** What the log calls the entries. */
    @NonNull final String entries;

    /**
     * @param path the last part of the endpoint's path
     * @param entries what the log calls the entries
     */
    Signal(@NonNull String path, @NonNull String entries) {
        this.path = path;
        this.entries = entries;
    }
}
