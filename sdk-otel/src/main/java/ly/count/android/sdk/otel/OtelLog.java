package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import ly.count.android.sdk.Countly;

/**
 * Writes the module's diagnostics to the Countly SDK's own log, so that they follow its logging switch and reach its
 * log listener.
 */
final class OtelLog {

    /** Receives every line this module logs. */
    interface Sink {
        /**
         * @param level 'd', 'i', 'w' or 'e'
         * @param message the line, starting with the class that logs it in brackets
         */
        void log(char level, @NonNull String message);
    }

    static final Sink COUNTLY = (level, message) -> {
        Countly countly = Countly.sharedInstance();
        switch (level) {
            case 'e':
                countly.L.e(message);
                break;
            case 'w':
                countly.L.w(message);
                break;
            case 'i':
                countly.L.i(message);
                break;
            default:
                countly.L.d(message);
                break;
        }
    };

    private static volatile Sink sink = COUNTLY;

    /** Set while a line that telemetry caused is being logged on the thread. */
    private static final ThreadLocal<Boolean> ownLine = new ThreadLocal<>();

    /** Not used: every method is static. */
    private OtelLog() {
    }

    /**
     * Replaces where the lines go, for tests.
     *
     * @param newSink the receiver
     */
    static void setSink(@NonNull Sink newSink) {
        sink = newSink;
    }

    /**
     * Marks what is logged on this thread as caused by telemetry, until {@link #endOwnLines(boolean)}.
     *
     * @return what to hand to that call
     */
    static boolean beginOwnLines() {
        boolean isFirst = !isOwnLine();
        ownLine.set(true);
        return isFirst;
    }

    /**
     * Ends what {@link #beginOwnLines()} began, unless it began inside another such part.
     *
     * @param isFirst what that call returned
     */
    static void endOwnLines(boolean isFirst) {
        if (isFirst) {
            ownLine.remove();
        }
    }

    /**
     * Tells a log listener's call to telemetry from the app's other calls. A listener that records every line it gets would
     * record the lines about its own records, without an end.
     *
     * @return true while a line that telemetry caused is being logged on this thread
     */
    static boolean isOwnLine() {
        return ownLine.get() != null;
    }

    /**
     * Logs a debug line.
     *
     * @param message the line
     */
    static void d(@NonNull String message) {
        log('d', message);
    }

    /**
     * Logs an info line.
     *
     * @param message the line
     */
    static void i(@NonNull String message) {
        log('i', message);
    }

    /**
     * Logs a warning.
     *
     * @param message the line
     */
    static void w(@NonNull String message) {
        log('w', message);
    }

    /**
     * Logs an error.
     *
     * @param message the line
     */
    static void e(@NonNull String message) {
        log('e', message);
    }

    /**
     * Hands a line to the sink. A log listener is app code and may throw, which must not reach the caller.
     *
     * @param level the level character
     * @param message the line
     */
    private static void log(char level, @NonNull String message) {
        boolean isFirst = beginOwnLines();
        try {
            sink.log(level, message);
        } catch (Throwable ignored) {
            // nothing is left to report it to
        } finally {
            endOwnLines(isFirst);
        }
    }
}
