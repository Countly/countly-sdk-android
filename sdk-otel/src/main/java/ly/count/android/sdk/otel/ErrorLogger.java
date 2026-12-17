package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;

/**
 * Records an uncaught exception as a log before the process ends, and then hands it to the handler that was there before,
 * such as Countly's crash reporting or Android's own.
 *
 * <p>It stays in the chain of handlers when another one was added on top of it, so it holds the engine only weakly.
 */
final class ErrorLogger implements Thread.UncaughtExceptionHandler {

    /** How long the ending process waits for the log to be sent. Android reports an unresponsive app after 5 seconds. */
    static final long SEND_TIMEOUT_MS = 1_500;

    @NonNull private final WeakReference<TelemetryEngine> engine;
    @Nullable private final Thread.UncaughtExceptionHandler previous;
    private volatile boolean installed = true;

    /**
     * @param engine receives the logs
     * @param previous the handler to pass every exception on to, or null
     */
    private ErrorLogger(@NonNull TelemetryEngine engine, @Nullable Thread.UncaughtExceptionHandler previous) {
        this.engine = new WeakReference<>(engine);
        this.previous = previous;
    }

    /**
     * Adds the logger in front of the current handler.
     *
     * @param engine receives the logs
     * @return the logger
     */
    static @NonNull ErrorLogger install(@NonNull TelemetryEngine engine) {
        ErrorLogger logger = new ErrorLogger(engine, Thread.getDefaultUncaughtExceptionHandler());
        Thread.setDefaultUncaughtExceptionHandler(logger);
        return logger;
    }

    /** Stops logging. Leaves the chain of handlers when it is still the first one, else only passes exceptions on. */
    void uninstall() {
        installed = false;
        if (Thread.getDefaultUncaughtExceptionHandler() == this) {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    @Override public void uncaughtException(@NonNull Thread thread, @NonNull Throwable exception) {
        try {
            TelemetryEngine running = engine.get();
            if (installed && running != null && running.isActive()) {
                String message = exception.getMessage();
                running.emitLog(message == null || message.isEmpty() ? exception.getClass().getName() : AttributeRules.redactText(message), new LogOptions()
                    .setSeverity("fatal")
                    .addAttributes(CountlySpan.describe(exception))
                    .addAttribute("thread.name", thread.getName()));
                running.flushLogsFirstAndWait(SEND_TIMEOUT_MS);
            }
        } catch (Throwable failure) {
            // nothing may keep the exception from the next handler, or the process would live on without the thread
            OtelLog.e("[ErrorLogger] uncaughtException, failed to record the exception: " + failure);
        }
        if (previous != null) {
            previous.uncaughtException(thread, exception);
        }
    }
}
