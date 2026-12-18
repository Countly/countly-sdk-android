package ly.count.android.sdk.otel;

import android.app.Application;
import android.content.pm.PackageInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * OpenTelemetry traces, metrics and logs for apps that use the Countly SDK.
 *
 * <pre>
 * Countly.sharedInstance().init(countlyConfig);
 * CountlyOtel.init(new CountlyOtelConfig(application, appKey, serverURL));
 *
 * CountlySpan span = CountlyOtel.startSpan("checkout", new SpanOptions().setKind("client"));
 * span.setAttribute("cart.items", 3);
 * span.end();
 * </pre>
 *
 * <p>Telemetry belongs to the default Countly instance, {@code Countly.sharedInstance()}: it carries that instance's device
 * ID, and it is recorded and sent only while that instance is initialized and, when consent is required, has the "apm"
 * consent. Without it the calls below are ignored, and removing it throws away what was not sent yet. What an earlier user
 * allowed is still sent under that user's device ID after {@code changeWithoutMerge}.
 *
 * <p>The methods can be called from any thread and never throw. What waits to be sent is kept in memory only, so what a
 * process recorded without a connection is lost when it ends.
 */
public class CountlyOtel {

    @Nullable private static volatile TelemetryEngine engine = null;
    @Nullable private static AppWatcher appWatcher = null;
    @Nullable private static ErrorLogger errorLogger = null;

    /** Not used: every method is static. */
    private CountlyOtel() {
    }

    /**
     * Starts telemetry. It can be called before or after the Countly SDK is initialized, and recording starts once both
     * are. Initialize the Countly SDK first to see this call in its log. While telemetry runs, another call is ignored: call
     * {@link #shutdown()} first to use another config.
     *
     * @param config the configuration. Later changes to it have no effect.
     */
    public static synchronized void init(@NonNull CountlyOtelConfig config) {
        if (config == null) {
            OtelLog.e("[CountlyOtel] init, the config is missing, telemetry stays off");
            return;
        }
        if (engine != null) {
            OtelLog.w("[CountlyOtel] init, telemetry already runs, ignoring the call");
            return;
        }
        if (!config.enabled) {
            OtelLog.i("[CountlyOtel] init, telemetry is turned off in the config");
            return;
        }
        String problem = config.startProblem();
        if (problem != null) {
            OtelLog.e("[CountlyOtel] init, " + problem + ", telemetry stays off");
            return;
        }
        try {
            start(config, config.application);
            OtelLog.i("[CountlyOtel] init, telemetry started");
        } catch (LinkageError e) {
            stop();
            OtelLog.e("[CountlyOtel] init, telemetry stays off because a class it needs is missing: " + e
                + ". On Android versions below 8.0 the app has to enable core library desugaring: set compileOptions.coreLibraryDesugaringEnabled to true");
        } catch (Throwable t) {
            stop();
            OtelLog.e("[CountlyOtel] init, telemetry stays off because it failed to start: " + t);
        }
    }

    /** @return true after a successful {@link #init(CountlyOtelConfig)}, until {@link #shutdown()} */
    public static boolean isInitialized() {
        return engine != null;
    }

    /** @return true when telemetry runs and has the "apm" consent, so that calls are recorded */
    public static boolean isActive() {
        TelemetryEngine running = engine;
        return running != null && running.isActive();
    }

    /**
     * Starts a span. End it with {@link CountlySpan#end()}, or it is never sent.
     *
     * @param name what the span measures. Keep what varies, such as an ID, out of it and in an attribute.
     * @return the span. It records nothing when telemetry is off.
     */
    @NonNull public static CountlySpan startSpan(@NonNull String name) {
        return startSpan(name, null);
    }

    /**
     * Starts a span. End it with {@link CountlySpan#end()}, or it is never sent.
     *
     * @param name what the span measures. Keep what varies, such as an ID, out of it and in an attribute.
     * @param options its kind, parent, start time and attributes, or null
     * @return the span. It records nothing when telemetry is off.
     */
    @NonNull public static CountlySpan startSpan(@NonNull String name, @Nullable SpanOptions options) {
        TelemetryEngine running = runningFor("startSpan");
        if (running != null) {
            try {
                return running.startSpan(name, options);
            } catch (Throwable t) {
                logFailure("startSpan", t);
            }
        }
        return CountlySpan.NONE;
    }

    /**
     * Records a reading of a metric.
     *
     * @param name the metric's name: a letter, then letters, digits and _ . / - up to 255 characters
     * @param value the reading
     */
    public static void recordMetric(@NonNull String name, double value) {
        recordMetric(name, value, null);
    }

    /**
     * Records a value of a metric.
     *
     * @param name the metric's name: a letter, then letters, digits and _ . / - up to 255 characters
     * @param value the reading of a gauge, or the amount a counter goes up by
     * @param options its type, unit, description and attributes, or null
     */
    public static void recordMetric(@NonNull String name, double value, @Nullable MetricOptions options) {
        TelemetryEngine running = runningFor("recordMetric");
        if (running != null) {
            try {
                running.recordMetric(name, value, options);
            } catch (Throwable t) {
                logFailure("recordMetric", t);
            }
        }
    }

    /**
     * Records a log with the severity "info".
     *
     * @param body the text
     */
    public static void emitLog(@NonNull String body) {
        emitLog(body, null);
    }

    /**
     * Records a log. A log listener of the Countly SDK can call it, and the lines telemetry logs itself are left out then.
     *
     * @param body the text
     * @param options its severity, span and attributes, or null
     */
    public static void emitLog(@NonNull String body, @Nullable LogOptions options) {
        TelemetryEngine running = runningFor("emitLog");
        if (running != null) {
            try {
                running.emitLog(body, options);
            } catch (Throwable t) {
                logFailure("emitLog", t);
            }
        }
    }

    /**
     * Records a finished trace of Countly's performance monitoring as a span. Traces recorded with
     * {@code Countly.sharedInstance().apm()} are not turned into spans by themselves.
     *
     * @param type "network" for a client span, anything else for an internal one
     * @param name the trace's name
     * @param startTimeMs when it started, in milliseconds since 1970
     * @param endTimeMs when it ended, in milliseconds since 1970
     * @param metrics the trace's metrics, which become the span's "apm." attributes, or null
     * @param attributes other attributes, or null
     */
    public static void reportTrace(@NonNull String type, @NonNull String name, long startTimeMs, long endTimeMs,
        @Nullable Map<String, Integer> metrics, @Nullable Map<String, String> attributes) {
        TelemetryEngine running = runningFor("reportTrace");
        if (running != null) {
            try {
                running.reportTrace(type, name, startTimeMs, endTimeMs, metrics, attributes);
            } catch (Throwable t) {
                logFailure("reportTrace", t);
            }
        }
    }

    /** Sends everything recorded so far, in the background. The app does not need to call it: telemetry sends by itself. */
    public static void flush() {
        TelemetryEngine running = runningFor("flush");
        if (running != null) {
            running.flush();
        }
    }

    /** Sends what is left, in the background, and stops telemetry until the next {@link #init(CountlyOtelConfig)}. */
    public static synchronized void shutdown() {
        if (engine == null) {
            OtelLog.d("[CountlyOtel] shutdown, telemetry does not run, ignoring the call");
            return;
        }
        stop();
        OtelLog.i("[CountlyOtel] shutdown, telemetry stopped");
    }

    /** @return the running engine, or null */
    @Nullable static TelemetryEngine engine() {
        return engine;
    }

    /**
     * Starts an engine and what feeds it.
     *
     * @param config a config without a problem
     * @param application the app
     */
    private static void start(@NonNull CountlyOtelConfig config, @NonNull Application application) {
        Map<String, String> identity = new HashMap<>();
        identity.put("service.name", application.getPackageName());
        identity.put("telemetry.sdk.version", BuildConfig.SDK_VERSION);
        String appVersion = versionOf(application);
        if (appVersion != null) {
            identity.put("service.version", appVersion);
        }
        TelemetryEngine started = new TelemetryEngine(config, identity, new CountlyIdentity(),
            new HttpTransport(config.baseEndpoint(), config.requestHeaders(), config.sslSocketFactory),
            new DeviceClock(), TelemetryEngine.METRIC_INTERVAL_MS);
        engine = started;

        if (config.autoInstrument && config.deviceMetrics) {
            started.setDeviceMetrics(new DeviceMetrics(application));
        }
        appWatcher = new AppWatcher(application, started, config.autoInstrument && config.instrumentScreens);
        appWatcher.start();
        if (config.autoInstrument && config.captureErrors) {
            errorLogger = ErrorLogger.install(started);
        }
    }

    /** Stops the engine and what feeds it, as far as they were started. */
    private static void stop() {
        if (errorLogger != null) {
            errorLogger.uninstall();
            errorLogger = null;
        }
        if (appWatcher != null) {
            appWatcher.stop();
            appWatcher = null;
        }
        TelemetryEngine running = engine;
        engine = null;
        if (running != null) {
            running.shutdown();
        }
    }

    /**
     * @param call the public call, for the log
     * @return the running engine, or null when there is none or when a log listener makes the call for one of telemetry's
     * own lines
     */
    private static @Nullable TelemetryEngine runningFor(@NonNull String call) {
        if (OtelLog.isOwnLine()) {
            return null;
        }
        TelemetryEngine running = engine;
        if (running == null) {
            OtelLog.w("[CountlyOtel] " + call + ", telemetry does not run, ignoring the call");
        }
        return running;
    }

    /**
     * Logs a failure that must not reach the app.
     *
     * @param call the public call
     * @param failure what it threw
     */
    private static void logFailure(@NonNull String call, @NonNull Throwable failure) {
        OtelLog.e("[CountlyOtel] " + call + ", failed: " + failure);
    }

    /**
     * @param application the app
     * @return its version name, or null when it has none
     */
    private static @Nullable String versionOf(@NonNull Application application) {
        try {
            PackageInfo info = application.getPackageManager().getPackageInfo(application.getPackageName(), 0);
            return info.versionName;
        } catch (Exception e) {
            return null;
        }
    }
}
