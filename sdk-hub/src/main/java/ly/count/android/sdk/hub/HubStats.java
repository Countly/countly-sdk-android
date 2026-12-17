package ly.count.android.sdk.hub;

import androidx.annotation.NonNull;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Counts what the hub did for each app, for "adb shell dumpsys activity service" and for tests. It
 * records no request data, only counts, sizes and the reason of the latest problem.
 */
final class HubStats {
    private final Map<String, long[]> perApp = new LinkedHashMap<>();
    private long unknownCallerCount = 0;
    private String lastProblem = null;

    private static final int DELIVERED_INDEX = 0;
    private static final int REFUSED_INDEX = 1;
    private static final int FAILED_INDEX = 2;
    private static final int BUSY_INDEX = 3;
    private static final int BYTES_UP_INDEX = 4;
    private static final int BYTES_DOWN_INDEX = 5;
    private static final int EXPIRED_INDEX = 6;

    /**
     * A request was sent to the server and answered.
     *
     * @param packageName the app it came from
     * @param bytesUp the size of the request body
     * @param bytesDown the size of the response body
     */
    synchronized void onDelivered(@NonNull String packageName, long bytesUp, long bytesDown) {
        long[] counters = countersOf(packageName);
        counters[DELIVERED_INDEX]++;
        counters[BYTES_UP_INDEX] += bytesUp;
        counters[BYTES_DOWN_INDEX] += bytesDown;
    }

    /**
     * A request of an allowed app was refused without being sent.
     *
     * @param packageName the app it came from
     * @param reason why
     */
    synchronized void onRefused(@NonNull String packageName, @NonNull String reason) {
        countersOf(packageName)[REFUSED_INDEX]++;
        lastProblem = packageName + ": refused, " + reason;
    }

    /**
     * A request could not get a server response.
     *
     * @param packageName the app it came from
     * @param reason why
     */
    synchronized void onFailed(@NonNull String packageName, @NonNull String reason) {
        countersOf(packageName)[FAILED_INDEX]++;
        lastProblem = packageName + ": failed, " + reason;
    }

    /**
     * A request was turned away for now, for example because too many were already waiting for the
     * uplink, and the app's SDK retries it later.
     *
     * @param packageName the app it came from
     */
    synchronized void onBusy(@NonNull String packageName) {
        countersOf(packageName)[BUSY_INDEX]++;
        lastProblem = packageName + ": busy";
    }

    /**
     * A request waited longer than its caller's budget and was not sent.
     *
     * @param packageName the app it came from
     */
    synchronized void onExpired(@NonNull String packageName) {
        countersOf(packageName)[EXPIRED_INDEX]++;
        lastProblem = packageName + ": expired before it could be sent";
    }

    /**
     * @param packageName the app
     * @return how many of its requests expired before they could be sent
     */
    synchronized long expired(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        return counters == null ? 0 : counters[EXPIRED_INDEX];
    }

    /**
     * @param packageName the app
     * @return how many of its requests were turned away for now
     */
    synchronized long busy(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        return counters == null ? 0 : counters[BUSY_INDEX];
    }

    /**
     * A caller that is not an allowed app tried to use the hub.
     *
     * @param uid the caller's user id
     */
    synchronized void onUnknownCaller(int uid) {
        unknownCallerCount++;
        lastProblem = "uid " + uid + ": not an allowed app";
    }

    /**
     * @param packageName the app
     * @return how many of its requests were delivered
     */
    synchronized long delivered(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        return counters == null ? 0 : counters[DELIVERED_INDEX];
    }

    /**
     * @param packageName the app
     * @return how many of its requests were refused
     */
    synchronized long refused(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        return counters == null ? 0 : counters[REFUSED_INDEX];
    }

    /**
     * @param packageName the app
     * @return how many of its requests were sent but got no server response
     */
    synchronized long failed(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        return counters == null ? 0 : counters[FAILED_INDEX];
    }

    /**
     * @return how many calls came from callers that are not allowed apps
     */
    synchronized long unknownCallers() {
        return unknownCallerCount;
    }

    /**
     * Prints the counters.
     *
     * @param writer where to print
     */
    synchronized void dump(@NonNull PrintWriter writer) {
        writer.println("Countly hub");
        for (Map.Entry<String, long[]> app : perApp.entrySet()) {
            long[] c = app.getValue();
            writer.println("  " + app.getKey() + ": delivered=" + c[DELIVERED_INDEX] + " refused=" + c[REFUSED_INDEX] + " failed=" + c[FAILED_INDEX]
                + " busy=" + c[BUSY_INDEX] + " expired=" + c[EXPIRED_INDEX] + " bytesUp=" + c[BYTES_UP_INDEX] + " bytesDown=" + c[BYTES_DOWN_INDEX]);
        }
        writer.println("  unknown callers: " + unknownCallerCount);
        writer.println("  last problem: " + (lastProblem == null ? "none" : lastProblem));
    }

    /**
     * @param packageName the app
     * @return its counters, created on first use
     */
    private @NonNull long[] countersOf(@NonNull String packageName) {
        long[] counters = perApp.get(packageName);
        if (counters == null) {
            counters = new long[7];
            perApp.put(packageName, counters);
        }
        return counters;
    }
}
