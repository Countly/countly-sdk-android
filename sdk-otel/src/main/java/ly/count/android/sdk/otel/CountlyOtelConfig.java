package ly.count.android.sdk.otel;

import android.app.Application;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.net.IDN;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocketFactory;

/**
 * Configuration of {@link CountlyOtel}. Every option has a default, so the three constructor values are enough.
 *
 * <p>An option given an invalid value logs a warning and keeps the value it had. A missing or invalid context, app key,
 * server URL or endpoint is logged as an error by {@link CountlyOtel#init(CountlyOtelConfig)}, which then does not start
 * telemetry.
 */
public class CountlyOtelConfig {

    static final String APP_KEY_HEADER = "X-Countly-App-Key";

    private static final List<String> HEADERS_OF_THE_BODY = Collections.unmodifiableList(java.util.Arrays.asList(
        "content-type", "content-encoding", "content-length", "transfer-encoding", "host"));

    private static final Pattern HAS_SPACE = Pattern.compile("\\s");

    @Nullable final Application application;
    @Nullable final String appKey;
    @Nullable final String serverURL;

    @Nullable String endpoint = null;
    @Nullable String serviceName = null;
    boolean enabled = true;
    double sampleRate = 1.0;
    int keepSlowerThanMillis = 3_000;
    int maxQueueSize = 2048;
    int maxBatchSize = 512;
    int scheduledDelayMillis = 5_000;
    int attributeCountLimit = 128;
    int attributeValueLengthLimit = 1024;
    boolean autoInstrument = false;
    boolean instrumentScreens = true;
    boolean captureErrors = true;
    boolean deviceMetrics = true;
    @Nullable SSLSocketFactory sslSocketFactory = null;

    final List<String> tracePropagationTargets = new ArrayList<>();
    final Map<String, String> resourceAttributes = new HashMap<>();
    final Map<String, String> headers = new HashMap<>();

    /**
     * @param context any context of the app
     * @param appKey the app key given to the Countly SDK. It is sent as a request header, never as telemetry data.
     * @param serverURL the server URL given to the Countly SDK
     */
    public CountlyOtelConfig(@NonNull Context context, @NonNull String appKey, @NonNull String serverURL) {
        this.application = applicationOf(context);
        this.appKey = appKey;
        this.serverURL = serverURL == null ? null : withoutTrailingSlashes(serverURL.trim());
    }

    /**
     * Sets another OTLP/HTTP base address, such as an OpenTelemetry Collector's. "/v1/traces", "/v1/metrics" and
     * "/v1/logs" are added to it. The default is the Countly server: "&lt;serverURL&gt;/v2".
     *
     * <p>The app key is sent only to the server of the server URL. For a Countly server behind another address, add it with
     * {@link #addHeader(String, String)} as "X-Countly-App-Key".
     *
     * @param endpoint the base address, or null for the default
     * @return this config
     */
    public CountlyOtelConfig setEndpoint(@Nullable String endpoint) {
        this.endpoint = endpoint == null ? null : withoutTrailingSlashes(endpoint.trim());
        return this;
    }

    /**
     * Sets the service name the telemetry is listed under. The default is the application ID.
     *
     * @param serviceName the name
     * @return this config
     */
    public CountlyOtelConfig setServiceName(@NonNull String serviceName) {
        if (serviceName == null || serviceName.trim().isEmpty()) {
            OtelLog.w("[CountlyOtelConfig] setServiceName, the name is missing, ignoring it");
            return this;
        }
        this.serviceName = serviceName;
        return this;
    }

    /**
     * Turns telemetry off without removing the calls to it: nothing is recorded or sent. On by default.
     *
     * @param enabled false to turn it off
     * @return this config
     */
    public CountlyOtelConfig setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    /**
     * Sets the share of traces that is sent, from 0 (none) to 1 (all, the default). The trace ID decides, so every
     * span of a trace is kept or left out together. Below 1, a trace outside the share is still sent when one of its
     * spans failed, recorded an exception or took longer than {@link #setKeepSlowerThanMillis(int)}. Metrics and logs are
     * not sampled.
     *
     * @param sampleRate a value from 0 to 1
     * @return this config
     */
    public CountlyOtelConfig setSampleRate(double sampleRate) {
        if (!(sampleRate >= 0 && sampleRate <= 1)) {
            OtelLog.w("[CountlyOtelConfig] setSampleRate, [" + sampleRate + "] is not between 0 and 1, ignoring it");
            return this;
        }
        this.sampleRate = sampleRate;
        return this;
    }

    /**
     * Sets how long a span of a trace outside the sampled share may take before the trace is sent anyway. The default is
     * 3000 ms. It applies only with a sample rate below 1.
     *
     * @param keepSlowerThanMillis a value above 0, in milliseconds
     * @return this config
     */
    public CountlyOtelConfig setKeepSlowerThanMillis(int keepSlowerThanMillis) {
        if (isPositive("setKeepSlowerThanMillis", keepSlowerThanMillis)) {
            this.keepSlowerThanMillis = keepSlowerThanMillis;
        }
        return this;
    }

    /**
     * Adds an attribute to the resource, which describes the app in all of its telemetry, such as
     * "deployment.environment.name". "device.id" and the "telemetry.sdk." attributes are set by the SDK and cannot be
     * replaced.
     *
     * @param key the attribute's name
     * @param value the attribute's value
     * @return this config
     */
    public CountlyOtelConfig addResourceAttribute(@NonNull String key, @NonNull String value) {
        if (key == null || key.isEmpty() || value == null) {
            OtelLog.w("[CountlyOtelConfig] addResourceAttribute, the key or the value is missing, ignoring the attribute");
            return this;
        }
        if ("device.id".equals(key) || key.startsWith("telemetry.sdk.")) {
            OtelLog.w("[CountlyOtelConfig] addResourceAttribute, [" + key + "] is set by the SDK, ignoring the attribute");
            return this;
        }
        resourceAttributes.put(key, value);
        return this;
    }

    /**
     * Adds a header to every telemetry request. Values are never logged.
     *
     * @param name the header's name
     * @param value the header's value
     * @return this config
     */
    public CountlyOtelConfig addHeader(@NonNull String name, @NonNull String value) {
        if (name == null || name.isEmpty() || value == null || !isHeaderText(name, '!') || !isHeaderText(value, ' ') || name.indexOf(':') >= 0) {
            OtelLog.w("[CountlyOtelConfig] addHeader, the name or the value is missing or has characters a header cannot carry, ignoring the header");
            return this;
        }
        if (HEADERS_OF_THE_BODY.contains(name.toLowerCase(Locale.ROOT))) {
            OtelLog.w("[CountlyOtelConfig] addHeader, [" + name + "] is set by the SDK, ignoring the header");
            return this;
        }
        headers.put(name, value);
        return this;
    }

    /**
     * Sets how many spans, how many log records and how many metrics wait to be sent at most. When one of them is full,
     * its oldest entries are dropped and counted in the log. The default is 2048 of each.
     *
     * @param maxQueueSize a value above 0
     * @return this config
     */
    public CountlyOtelConfig setMaxQueueSize(int maxQueueSize) {
        if (isPositive("setMaxQueueSize", maxQueueSize)) {
            this.maxQueueSize = maxQueueSize;
        }
        return this;
    }

    /**
     * Sets how many entries one request carries at most. As many waiting entries are sent at once, without waiting for
     * the scheduled delay. The default is 512.
     *
     * @param maxBatchSize a value above 0
     * @return this config
     */
    public CountlyOtelConfig setMaxBatchSize(int maxBatchSize) {
        if (isPositive("setMaxBatchSize", maxBatchSize)) {
            this.maxBatchSize = maxBatchSize;
        }
        return this;
    }

    /**
     * Sets how long a recorded span or log waits for others to be sent with. The default is 5000 ms. Metrics are sent once
     * a minute, and everything is sent when the app goes to the background.
     *
     * @param scheduledDelayMillis a value above 0, in milliseconds
     * @return this config
     */
    public CountlyOtelConfig setScheduledDelayMillis(int scheduledDelayMillis) {
        if (isPositive("setScheduledDelayMillis", scheduledDelayMillis)) {
            this.scheduledDelayMillis = scheduledDelayMillis;
        }
        return this;
    }

    /**
     * Sets how many attributes a span, a span event, a log record or a metric value keeps at most. The default is 128.
     *
     * @param attributeCountLimit a value above 0
     * @return this config
     */
    public CountlyOtelConfig setAttributeCountLimit(int attributeCountLimit) {
        if (isPositive("setAttributeCountLimit", attributeCountLimit)) {
            this.attributeCountLimit = attributeCountLimit;
        }
        return this;
    }

    /**
     * Sets how many characters of a text attribute are kept at most. The default is 1024. Stack traces and log bodies have
     * their own limit of 16384.
     *
     * @param attributeValueLengthLimit a value above 0
     * @return this config
     */
    public CountlyOtelConfig setAttributeValueLengthLimit(int attributeValueLengthLimit) {
        if (isPositive("setAttributeValueLengthLimit", attributeValueLengthLimit)) {
            this.attributeValueLengthLimit = attributeValueLengthLimit;
        }
        return this;
    }

    /**
     * Records telemetry without calls from the app: a span per screen change, a log per uncaught exception, and the
     * device metrics. Off by default. The options below leave one of them out.
     *
     * <p>HTTP requests are not among them, because Android has no hook for them: add a {@link CountlyOtelInterceptor} to
     * the app's OkHttpClient.
     *
     * @param autoInstrument true to turn it on
     * @return this config
     */
    public CountlyOtelConfig setAutoInstrument(boolean autoInstrument) {
        this.autoInstrument = autoInstrument;
        return this;
    }

    /**
     * Chooses whether automatic telemetry has a span per screen change. On by default, once
     * {@link #setAutoInstrument(boolean)} is on.
     *
     * @param instrumentScreens false to leave the spans out
     * @return this config
     */
    public CountlyOtelConfig setInstrumentScreens(boolean instrumentScreens) {
        this.instrumentScreens = instrumentScreens;
        return this;
    }

    /**
     * Chooses whether automatic telemetry has a log per uncaught exception. On by default, once
     * {@link #setAutoInstrument(boolean)} is on. It is separate from Countly's crash reporting, and both can be on.
     *
     * @param captureErrors false to leave the logs out
     * @return this config
     */
    public CountlyOtelConfig setCaptureErrors(boolean captureErrors) {
        this.captureErrors = captureErrors;
        return this;
    }

    /**
     * Chooses whether automatic telemetry has the memory, CPU, storage and battery metrics. On by default, once
     * {@link #setAutoInstrument(boolean)} is on. They are read once a minute while the app is in the foreground.
     *
     * @param deviceMetrics false to leave the metrics out
     * @return this config
     */
    public CountlyOtelConfig setDeviceMetrics(boolean deviceMetrics) {
        this.deviceMetrics = deviceMetrics;
        return this;
    }

    /**
     * Adds a host whose requests carry the trace's ID in a "traceparent" header, when they go through a
     * {@link CountlyOtelInterceptor}. No host gets it by default. A host also covers its subdomains. When such a host
     * redirects a request, OkHttp sends the header on to the address it names, as it does with every header of the app.
     *
     * @param host a host name, such as "api.example.com"
     * @return this config
     */
    public CountlyOtelConfig addTracePropagationTarget(@NonNull String host) {
        if (host == null || host.trim().isEmpty() || host.indexOf('/') >= 0 || host.indexOf(':') >= 0 || host.indexOf('*') >= 0) {
            OtelLog.w("[CountlyOtelConfig] addTracePropagationTarget, [" + host + "] is not a host name, ignoring it");
            return this;
        }
        tracePropagationTargets.add(host.trim().toLowerCase(Locale.ROOT));
        return this;
    }

    /**
     * Sends telemetry through a custom SSLSocketFactory, for example one that pins certificates. The pinning and the
     * factory given to the Countly SDK do not cover telemetry, so an app that uses either sets this too.
     *
     * @param sslSocketFactory the factory, or null for the platform's
     * @return this config
     */
    public CountlyOtelConfig setCustomSSLSocketFactory(@Nullable SSLSocketFactory sslSocketFactory) {
        this.sslSocketFactory = sslSocketFactory;
        return this;
    }

    /** @return the base address telemetry is sent to */
    @NonNull String baseEndpoint() {
        return endpoint != null ? endpoint : serverURL + "/v2";
    }

    /** @return the headers of every request, with the app key when the request goes to the server of the server URL */
    @NonNull Map<String, String> requestHeaders() {
        Map<String, String> all = new HashMap<>();
        URL server = httpAddress(serverURL);
        URL target = httpAddress(baseEndpoint());
        if (server != null && target != null && isSameOrigin(server, target)) {
            all.put(APP_KEY_HEADER, appKey);
        }
        for (Map.Entry<String, String> header : headers.entrySet()) {
            if (APP_KEY_HEADER.equalsIgnoreCase(header.getKey())) {
                all.remove(APP_KEY_HEADER);
            }
            all.put(header.getKey(), header.getValue());
        }
        return all;
    }

    /** @return why telemetry cannot start with this config, or null when it can */
    @Nullable String startProblem() {
        if (application == null) {
            return "the context is missing";
        }
        if (appKey == null || appKey.trim().isEmpty() || !isHeaderText(appKey, '!')) {
            return "the app key is missing or invalid";
        }
        if (httpAddress(serverURL) == null) {
            return "the server URL is missing or invalid";
        }
        if (httpAddress(baseEndpoint()) == null) {
            return "the endpoint is invalid";
        }
        return null;
    }

    /**
     * @param url an address
     * @return it parsed, or null when it is not an http or https address with a host and without a query
     */
    @Nullable static URL httpAddress(@Nullable String url) {
        if (url == null) {
            return null;
        }
        try {
            // not a URI, which knows no host with an underscore or with letters outside ASCII
            URL address = new URL(url);
            boolean http = "http".equalsIgnoreCase(address.getProtocol()) || "https".equalsIgnoreCase(address.getProtocol());
            boolean isPlain = address.getQuery() == null && address.getRef() == null && !HAS_SPACE.matcher(url).find();
            return http && isPlain && !hostOf(address).isEmpty() && address.getPort() <= 65_535 ? address : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @param address an http or https address
     * @return its host as it is on the network: in ASCII, and an IPv6 address without its brackets
     */
    static @NonNull String hostOf(@NonNull URL address) {
        String host = address.getHost();
        return host.startsWith("[") ? host.substring(1, host.length() - 1) : IDN.toASCII(host, IDN.ALLOW_UNASSIGNED);
    }

    /**
     * @param address an http or https address
     * @return its port, the protocol's own when it names none
     */
    static int portOf(@NonNull URL address) {
        return address.getPort() != -1 ? address.getPort() : address.getDefaultPort();
    }

    /**
     * @param one an address
     * @param other another address
     * @return true when scheme, host and port are the same
     */
    private static boolean isSameOrigin(@NonNull URL one, @NonNull URL other) {
        return one.getProtocol().equalsIgnoreCase(other.getProtocol()) && hostOf(one).equalsIgnoreCase(hostOf(other)) && portOf(one) == portOf(other);
    }

    /**
     * @param option the option's method, for the log
     * @param value its new value
     * @return true when it is above 0, false after a warning when it is not
     */
    private static boolean isPositive(@NonNull String option, int value) {
        if (value > 0) {
            return true;
        }
        OtelLog.w("[CountlyOtelConfig] " + option + ", [" + value + "] is not above 0, ignoring it");
        return false;
    }

    /**
     * @param text a header's name or value
     * @param lowest the lowest character it may have
     * @return true when every character is printable ASCII
     */
    private static boolean isHeaderText(@NonNull String text, char lowest) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < lowest || text.charAt(i) > '~') {
                return false;
            }
        }
        return true;
    }

    /**
     * @param url an address
     * @return it without the slashes at its end
     */
    private static @NonNull String withoutTrailingSlashes(@NonNull String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }

    /**
     * @param context any context, or null
     * @return the app it belongs to, or null when there is none
     */
    private static @Nullable Application applicationOf(@Nullable Context context) {
        if (context instanceof Application) {
            return (Application) context;
        }
        Context application = context == null ? null : context.getApplicationContext();
        return application instanceof Application ? (Application) application : null;
    }
}
