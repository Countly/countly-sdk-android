package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Records a span per HTTP request of an OkHttpClient, for OkHttp 3.11 and later:
 *
 * <pre>
 * OkHttpClient client = new OkHttpClient.Builder().addInterceptor(new CountlyOtelInterceptor()).build();
 * </pre>
 *
 * <p>The span is named by the method and the path, such as "GET /orders/{id}", and has the address without its secrets and
 * the status or the error. It ends when the response's headers have arrived. Requests to the Countly server are left out. To make it part of another span, tag the request:
 * {@code new Request.Builder().url(url).tag(CountlySpan.class, span)}.
 *
 * <p>Only requests of clients that have the interceptor are recorded. Requests made with HttpURLConnection, with another
 * library or by a WebView are not traced automatically: record them with {@link CountlyOtel#startSpan(String, SpanOptions)}
 * and the kind "client".
 *
 * <p>The client's requests go on unchanged when telemetry is off, with one exception when it is on: a request to a host of
 * {@link CountlyOtelConfig#addTracePropagationTarget(String)} gets a "traceparent" header, unless it has one.
 */
public class CountlyOtelInterceptor implements Interceptor {

    /** Gives the engine that records the requests. */
    interface EngineSource {
        /** @return the running engine, or null */
        @Nullable TelemetryEngine get();
    }

    private static final Pattern NUMBER = Pattern.compile("[0-9]+");
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_~%.-]{16,}");
    private static final Pattern FILE = Pattern.compile("\\.[A-Za-z]{1,5}$");
    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{8,}");
    private static final Pattern DIGIT = Pattern.compile("[0-9]");

    @NonNull private final EngineSource engineSource;

    /** Creates an interceptor. One can serve any number of clients, and it can be added before telemetry starts. */
    public CountlyOtelInterceptor() {
        this(CountlyOtel::engine);
    }

    /** @param engineSource gives the engine of each request */
    CountlyOtelInterceptor(@NonNull EngineSource engineSource) {
        this.engineSource = engineSource;
    }

    @Override public @NonNull Response intercept(@NonNull Chain chain) throws IOException {
        Request request = chain.request();
        CountlySpan span = CountlySpan.NONE;
        long startNanos = System.nanoTime();
        try {
            TelemetryEngine engine = engineSource.get();
            if (engine != null && engine.isActive() && !isCountlyRequest(engine, request.url())) {
                span = startSpan(engine, request);
                request = withTraceparent(engine, request, span);
            }
        } catch (Throwable t) {
            OtelLog.e("[CountlyOtelInterceptor] intercept, the request is not recorded: " + t);
        }
        try {
            Response response = chain.proceed(request);
            finish(span, response.code());
            return response;
        } catch (IOException | RuntimeException | Error e) {
            finish(span, e, chain.call(), System.nanoTime() - startNanos);
            throw e;
        }
    }

    /**
     * @param engine the running engine
     * @param url the request's address
     * @return true for a request to Countly itself
     */
    private static boolean isCountlyRequest(@NonNull TelemetryEngine engine, @NonNull HttpUrl url) {
        return engine.isCountlyRequest(url.host(), url.port(), url.encodedPath());
    }

    /**
     * @param engine the running engine
     * @param request the request
     * @return its started span
     */
    private static @NonNull CountlySpan startSpan(@NonNull TelemetryEngine engine, @NonNull Request request) {
        HttpUrl url = request.url();
        return engine.startSpan(request.method() + " " + pathTemplate(url.encodedPath()), new SpanOptions()
            .setKind("client")
            .setParent(request.tag(CountlySpan.class))
            .addAttribute("http.request.method", request.method())
            .addAttribute("url.full", url.toString())
            .addAttribute("server.address", url.host())
            .addAttribute("server.port", url.port()));
    }

    /**
     * A path that is the same for every record of a kind: numbers, UUIDs and long keys in it become "{id}".
     *
     * @param path the path of a request's address
     * @return the path to name a span with
     */
    static @NonNull String pathTemplate(@NonNull String path) {
        StringBuilder template = new StringBuilder();
        for (String part : path.split("/", -1)) {
            template.append('/').append(isId(part) ? "{id}" : part);
        }
        return template.substring(1);
    }

    /**
     * @param part a part of a path
     * @return true when it names one record and not a kind of records
     */
    private static boolean isId(@NonNull String part) {
        if (NUMBER.matcher(part).matches() || UUID.matcher(part).matches()) {
            return true;
        }
        boolean isKey = KEY.matcher(part).matches() && !FILE.matcher(part).find();
        return (isKey || HEX.matcher(part).matches()) && DIGIT.matcher(part).find();
    }

    /**
     * @param engine the running engine
     * @param request the request
     * @param span the request's span
     * @return the request, with a "traceparent" header when its host may have one
     */
    private static @NonNull Request withTraceparent(@NonNull TelemetryEngine engine, @NonNull Request request, @NonNull CountlySpan span) {
        String traceparent = span.traceparent();
        if (traceparent.isEmpty() || request.header("traceparent") != null || !engine.isPropagationTarget(request.url().host())) {
            return request;
        }
        return request.newBuilder().header("traceparent", traceparent).build();
    }

    /**
     * Ends the span of a request that was answered.
     *
     * @param span the span
     * @param status the answer's HTTP status
     */
    private static void finish(@NonNull CountlySpan span, int status) {
        span.setAttribute("http.response.status_code", status);
        if (status >= 400) {
            span.setAttribute("error.type", String.valueOf(status)).setStatus("error");
        }
        span.end();
    }

    /**
     * Ends the span of a request that got no answer. One the app cancelled is not an error.
     *
     * @param span the span
     * @param failure why it got none
     * @param call the request's call
     * @param durationNanos how long it ran
     */
    private static void finish(@NonNull CountlySpan span, @NonNull Throwable failure, @NonNull Call call, long durationNanos) {
        if (!call.isCanceled()) {
            span.setAttribute("error.type", failure.getClass().getName()).recordException(failure);
        } else if (isTimedOut(call, durationNanos)) {
            InterruptedIOException timeout = new InterruptedIOException("timeout");
            timeout.initCause(failure);
            span.setAttribute("error.type", timeout.getClass().getName()).recordException(timeout);
        } else {
            span.setAttribute("error.type", "cancelled");
        }
        span.end();
    }

    /**
     * Tells a call that OkHttp cancelled at its call timeout from one the app cancelled. OkHttp says it only after its
     * interceptors, so the time has to: the timeout started before them, which is why a little less than all of it counts.
     *
     * @param call a cancelled call
     * @param durationNanos how long the request ran
     * @return true when the timeout ended it
     */
    private static boolean isTimedOut(@NonNull Call call, long durationNanos) {
        try {
            long timeoutNanos = call.timeout().timeoutNanos();
            return timeoutNanos > 0 && durationNanos >= timeoutNanos - timeoutNanos / 10;
        } catch (LinkageError olderOkHttp) {
            // a call has a timeout since OkHttp 3.12
            return false;
        }
    }
}
