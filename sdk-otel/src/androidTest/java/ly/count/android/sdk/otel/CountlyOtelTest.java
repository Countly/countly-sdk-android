package ly.count.android.sdk.otel;

import android.os.Build;
import android.os.StrictMode;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import ly.count.android.sdk.DeviceIdType;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okhttp3.Headers;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The public API on a device, with the real Countly SDK. */
@RunWith(AndroidJUnit4.class)
public class CountlyOtelTest extends DeviceTest {

    /** Records one entry of every signal. */
    private static void recordAll(String name) {
        CountlyOtel.startSpan(name).end();
        CountlyOtel.recordMetric(name, 1);
        CountlyOtel.emitLog(name);
    }

    /** The names of the spans that arrived, in order. */
    private List<String> spanNames() throws Exception {
        List<String> names = new ArrayList<>();
        for (TestServer.Entry span : server.entries(Signal.TRACES)) {
            names.add(span.name());
        }
        return names;
    }

    @Test public void everySignalReachesTheServer() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig());
        assertTrue(CountlyOtel.isInitialized());
        assertTrue(CountlyOtel.isActive());
        CountlySpan span = CountlyOtel.startSpan("checkout", new SpanOptions().setKind("client").addAttribute("items", 3));
        CountlyOtel.emitLog("paying", new LogOptions().setSeverity("warn").setSpan(span));
        CountlyOtel.recordMetric("clicks", 2, new MetricOptions().setType("counter").setUnit("{click}"));
        CountlyOtel.reportTrace("network", "GET /orders", 1000, 1350, Collections.singletonMap("response_code", 200), null);
        span.end();
        CountlyOtel.flush();

        List<TestServer.Entry> spans = server.await(Signal.TRACES, 2);
        TestServer.Entry log = server.await(Signal.LOGS, 1).get(0);
        TestServer.Entry metric = server.await(Signal.METRICS, 1).get(0);

        assertEquals("GET /orders", spans.get(0).name());
        assertEquals("200", spans.get(0).attributes().get("apm.response_code"));
        assertEquals("1000000000", spans.get(0).json.getString("startTimeUnixNano"));
        assertEquals("1350000000", spans.get(0).json.getString("endTimeUnixNano"));
        assertEquals("checkout", spans.get(1).name());
        assertEquals(3, spans.get(1).json.getInt("kind"));
        assertEquals("3", spans.get(1).attributes().get("items"));
        assertEquals(span.getTraceId(), spans.get(1).json.getString("traceId"));
        assertEquals(span.getSpanId(), log.json.getString("spanId"));
        assertEquals("paying", log.json.getJSONObject("body").getString("stringValue"));
        assertEquals(13, log.json.getInt("severityNumber"));
        assertEquals(2, metric.json.getJSONObject("sum").getJSONArray("dataPoints").getJSONObject(0).getDouble("asDouble"), 0);

        for (TestServer.Entry entry : Arrays.asList(spans.get(0), log, metric)) {
            assertEquals(new HashSet<>(Arrays.asList("service.name", "device.id", "telemetry.sdk.name", "telemetry.sdk.language", "telemetry.sdk.version")), withoutVersion(entry));
            assertEquals(app().getPackageName(), entry.resource.get("service.name"));
            assertEquals("device-1", entry.resource.get("device.id"));
            assertEquals("countly-otel-android", entry.resource.get("telemetry.sdk.name"));
            assertEquals(BuildConfig.SDK_VERSION, entry.resource.get("telemetry.sdk.version"));
            assertEquals("POST", entry.request.getMethod());
            assertEquals(APP_KEY, entry.request.getHeaders().get("X-Countly-App-Key"));
            assertFalse(entry.request.getTarget().contains(APP_KEY));
            assertFalse(entry.json.toString().contains(APP_KEY));
        }
    }

    /** The resource's attribute names. The test app may or may not have a version name. */
    private static HashSet<String> withoutVersion(TestServer.Entry entry) {
        HashSet<String> names = new HashSet<>(entry.resource.keySet());
        names.remove("service.version");
        return names;
    }

    @Test public void telemetryCanStartBeforeTheCountlySdk() throws Exception {
        CountlyOtel.init(otelConfig());
        assertTrue(CountlyOtel.isInitialized());
        assertFalse(CountlyOtel.isActive());
        recordAll("early");
        startCountly();
        assertTrue(CountlyOtel.isActive());
        recordAll("late");
        flush();
        assertEquals(Collections.singletonList("late"), spanNames());
        assertEquals(1, server.entries(Signal.LOGS).size());
        assertEquals(1, server.entries(Signal.METRICS).size());
    }

    @Test public void callsWithoutTelemetryAreIgnored() {
        startCountly();
        CountlyOtel.init(null);
        CountlyOtel.init(new CountlyOtelConfig(null, null, null));
        CountlyOtel.init(new CountlyOtelConfig(app(), APP_KEY, "not a url"));
        CountlyOtel.init(otelConfig().setEnabled(false));
        assertFalse(CountlyOtel.isInitialized());
        assertFalse(CountlyOtel.isActive());
        CountlySpan span = CountlyOtel.startSpan(null, null);
        span.setAttribute("a", 1).setAttributes(null).setStatus("ok").addEvent("e").recordException(new Exception()).end();
        span.end(5);
        assertEquals("", span.traceparent());
        recordAll(null);
        CountlyOtel.reportTrace(null, null, 0, 0, null, null);
        CountlyOtel.flush();
        CountlyOtel.shutdown();
        assertTrue(logged("e [CountlyOtel] init, the config is missing"));
        assertTrue(logged("e [CountlyOtel] init, the context is missing"));
        assertTrue(logged("e [CountlyOtel] init, the server URL is missing or invalid"));
        assertTrue(logged("w [CountlyOtel] startSpan, telemetry does not run"));
    }

    @Test public void aSecondInitIsIgnoredUntilAShutdown() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig().setServiceName("first"));
        CountlyOtel.init(otelConfig().setServiceName("second"));
        CountlyOtel.startSpan("a").end();
        assertEquals("first", server.await(Signal.TRACES, 1).get(0).resource.get("service.name"));

        CountlyOtel.startSpan("waiting at the shutdown").end();
        CountlyOtel.shutdown();
        assertFalse(CountlyOtel.isInitialized());
        CountlyOtel.startSpan("between").end();
        CountlyOtel.init(otelConfig().setServiceName("second"));
        CountlyOtel.startSpan("b").end();
        server.await(Signal.TRACES, 3);
        List<String> names = spanNames();
        Collections.sort(names);
        assertEquals(Arrays.asList("a", "b", "waiting at the shutdown"), names);
        for (TestServer.Entry span : server.entries(Signal.TRACES)) {
            assertEquals(span.name().equals("b") ? "second" : "first", span.resource.get("service.name"));
        }
    }

    @Test public void telemetryFollowsTheApmConsent() throws Exception {
        Countly.sharedInstance().init(countlyConfig().setRequiresConsent(true));
        startManualTelemetry(otelConfig());
        Countly.sharedInstance().consent().giveConsent(new String[] { Countly.CountlyFeatureNames.events });
        assertFalse("another feature's consent is not enough", CountlyOtel.isActive());
        recordAll("without");

        Countly.sharedInstance().consent().giveConsent(new String[] { Countly.CountlyFeatureNames.apm });
        assertTrue(CountlyOtel.isActive());
        recordAll("waiting");
        Countly.sharedInstance().consent().removeConsent(new String[] { Countly.CountlyFeatureNames.apm });
        assertFalse(CountlyOtel.isActive());
        recordAll("revoked");
        flush();

        Countly.sharedInstance().consent().giveConsent(new String[] { Countly.CountlyFeatureNames.apm });
        recordAll("again");
        flush();
        assertEquals(Collections.singletonList("again"), spanNames());
        assertEquals(1, server.entries(Signal.LOGS).size());
        assertEquals("again", server.entries(Signal.METRICS).get(0).name());
    }

    @Test public void telemetryFollowsTheDeviceId() throws Exception {
        startCountly();
        startManualTelemetry(otelConfig());
        CountlyOtel.startSpan("a").end();
        Countly.sharedInstance().deviceId().changeWithMerge("device-2");
        CountlyOtel.startSpan("b").end();
        Countly.sharedInstance().deviceId().changeWithoutMerge("device-3");
        CountlyOtel.startSpan("c").end();
        Countly.sharedInstance().deviceId().enableTemporaryIdMode();
        assertEquals(DeviceIdType.TEMPORARY_ID, Countly.sharedInstance().deviceId().getType());
        CountlyOtel.startSpan("d").end();
        flush();
        assertTrue("nothing is sent in temporary device ID mode", server.entries(Signal.TRACES).isEmpty());
        Countly.sharedInstance().deviceId().setID("device-4");
        CountlyOtel.startSpan("e").end();
        flush();

        List<String> seen = new ArrayList<>();
        for (TestServer.Entry span : server.entries(Signal.TRACES)) {
            seen.add(span.name() + "@" + span.resource.get("device.id"));
        }
        assertEquals(Arrays.asList("a@device-1", "b@device-2", "c@device-3", "d@device-4", "e@device-4"), seen);
    }

    @Test public void aNewUserStartsWithoutConsentAndTheEarlierOnesDataIsSent() throws Exception {
        String[] apm = { Countly.CountlyFeatureNames.apm };
        Countly.sharedInstance().init(countlyConfig().setRequiresConsent(true).setConsentEnabled(apm));
        startManualTelemetry(otelConfig());
        CountlyOtel.startSpan("first").end();
        Countly.sharedInstance().deviceId().changeWithoutMerge("device-2");
        assertFalse(CountlyOtel.isActive());
        CountlyOtel.startSpan("not allowed").end();
        flush();
        assertEquals(Collections.singletonList("first"), spanNames());
        assertEquals("device-1", server.entries(Signal.TRACES).get(0).resource.get("device.id"));

        Countly.sharedInstance().consent().giveConsent(apm);
        CountlyOtel.startSpan("second").end();
        Countly.sharedInstance().consent().removeConsent(apm);
        Countly.sharedInstance().deviceId().changeWithoutMerge("device-3");
        Countly.sharedInstance().consent().giveConsent(apm);
        CountlyOtel.startSpan("third").end();
        flush();
        assertEquals("the second user withdrew before the change", Arrays.asList("first", "third"), spanNames());
    }

    @Test public void aRemovedConsentDropsWhatWaitsAlsoWhenGivenAgainAtOnce() throws Exception {
        String[] apm = { Countly.CountlyFeatureNames.apm };
        Countly.sharedInstance().init(countlyConfig().setRequiresConsent(true).setConsentEnabled(apm));
        startManualTelemetry(otelConfig());
        recordAll("before");
        Countly.sharedInstance().consent().removeConsentAll();
        Countly.sharedInstance().consent().giveConsentAll();
        recordAll("after");
        flush();
        assertEquals(Collections.singletonList("after"), spanNames());
        assertEquals(1, server.entries(Signal.LOGS).size());
    }

    @Test public void whatWasRecordedBeforeAHaltIsNotSentByTheNextStart() throws Exception {
        startCountly();
        startManualTelemetry(otelConfig());
        CountlyOtel.startSpan("before").end();
        Countly.sharedInstance().halt();
        startCountly();
        CountlyOtel.startSpan("after").end();
        flush();
        assertEquals(Collections.singletonList("after"), spanNames());
    }

    /** A config with the SDK behavior settings the server would send. */
    private CountlyConfig configWithSettings(String settings) {
        return countlyConfig().disableSDKBehaviorSettingsUpdates().setSDKBehaviorSettings("{\"v\":1,\"t\":1,\"c\":" + settings + "}");
    }

    @Test public void trackingTurnedOffByTheServerStopsTelemetry() throws Exception {
        Countly.sharedInstance().init(configWithSettings("{\"tracking\":false}"));
        startManualTelemetry(otelConfig());
        assertFalse(CountlyOtel.isActive());
        recordAll("off");
        flush();
        assertEquals(0, server.entries(Signal.TRACES).size() + server.entries(Signal.METRICS).size() + server.entries(Signal.LOGS).size());
    }

    @Test public void networkingTurnedOffByTheServerHoldsTelemetry() throws Exception {
        Countly.sharedInstance().init(configWithSettings("{\"networking\":false}"));
        startManualTelemetry(otelConfig());
        assertTrue(CountlyOtel.isActive());
        recordAll("waits");
        flush();
        assertEquals(0, server.entries(Signal.TRACES).size() + server.entries(Signal.METRICS).size() + server.entries(Signal.LOGS).size());
    }

    @Test public void aLogListenerCanRecordTheLinesOfTheSdk() throws Exception {
        AtomicInteger lines = new AtomicInteger();
        OtelLog.setSink(OtelLog.COUNTLY);
        Countly.sharedInstance().init(countlyConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.apm }).setLogListener((message, level) -> {
            lines.incrementAndGet();
            CountlyOtel.emitLog(message);
        }));
        startManualTelemetry(otelConfig());
        Countly.sharedInstance().events().recordEvent("an event");
        CountlyOtel.startSpan("one").end();
        int before = lines.get();
        flush();
        server.await(Signal.TRACES, 1);
        List<TestServer.Entry> logs = server.await(Signal.LOGS, 1);
        for (TestServer.Entry log : logs) {
            String line = log.json.getJSONObject("body").getString("stringValue");
            assertFalse(line, line.contains("[Delivery]") || line.contains("[TelemetryEngine]"));
        }
        flush();
        flush();
        assertTrue("the lines about the sending cause no more of them: " + (lines.get() - before), lines.get() - before < 50);
        assertEquals("nothing new waits", logs.size(), server.entries(Signal.LOGS).size());
    }

    @Test public void aHaltedSdkStopsTelemetry() throws Exception {
        startCountly();
        startManualTelemetry(otelConfig());
        CountlyOtel.startSpan("before").end();
        Countly.sharedInstance().halt();
        assertFalse(CountlyOtel.isActive());
        CountlyOtel.startSpan("after").end();
        flush();
        assertTrue(server.entries(Signal.TRACES).isEmpty());
    }

    @Test public void whatWasRecordedOfflineIsSentOnceOnline() throws Exception {
        startCountly();
        CountlyOtel.init(otelConfig());
        server.offline = true;
        recordAll("offline");
        flush();
        assertTrue(logged("keeping 1 spans to send them again"));
        server.offline = false;
        assertEquals("offline", server.await(Signal.TRACES, 1).get(0).name());
        server.await(Signal.METRICS, 1);
        server.await(Signal.LOGS, 1);
        flush();
        assertEquals("nothing is sent twice", 1, server.entries(Signal.TRACES).size());
    }

    @Test public void aRedirectIsNotFollowed() throws Exception {
        MockWebServer redirecting = new MockWebServer();
        redirecting.start();
        redirecting.enqueue(new MockResponse(302, Headers.of("Location", server.url() + "/v2/v1/traces"), ""));
        TransportResult result = new HttpTransport(redirecting.url("/v2").toString(), Collections.singletonMap("X-Countly-App-Key", APP_KEY), null)
            .send(Signal.TRACES, "{}".getBytes());
        redirecting.close();
        assertEquals(TransportResult.Kind.REJECTED, result.kind);
        assertTrue("the app key stays with the configured address", server.requests().isEmpty());
    }

    @Test public void performanceMonitoringWorksAsBefore() throws Exception {
        Countly.sharedInstance().init(countlyConfig());
        CountlyOtel.init(otelConfig());
        Countly.sharedInstance().apm().startTrace("legacy");
        Countly.sharedInstance().apm().endTrace("legacy", Collections.singletonMap("size", 3));
        String trace = server.awaitCountlyParameter("apm");
        assertTrue(trace, trace.contains("\"name\":\"legacy\"") && trace.contains("\"type\":\"device\"") && trace.contains("\"size\":3"));
        flush();
        assertTrue("a trace is not also a span", server.entries(Signal.TRACES).isEmpty());
    }

    @Test public void theMainThreadDoesNoDiskOrNetworkWork() throws Exception {
        Assume.assumeTrue("the violation listener is there since Android 9", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        startCountly();
        List<String> violations = new CopyOnWriteArrayList<>();
        StrictMode.ThreadPolicy[] before = new StrictMode.ThreadPolicy[1];
        StrictMode.VmPolicy beforeVm = StrictMode.getVmPolicy();
        onMain(() -> {
            before[0] = StrictMode.getThreadPolicy();
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder().detectAll()
                .penaltyListener(Runnable::run, violation -> violations.add(Log.getStackTraceString(violation))).build());
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().detectAll()
                .penaltyListener(Runnable::run, violation -> violations.add(Log.getStackTraceString(violation))).build());
        });
        try {
            onMain(() -> new File(app().getFilesDir(), "deliberate").exists());
            idle();
            assertFalse("the policy reports what it should", violations.isEmpty());
            violations.clear();
            onMain(() -> {
                CountlyOtel.init(otelConfig().setAutoInstrument(true));
                recordAll("main");
                CountlyOtel.startSpan("failing").recordException(new Exception("x")).end();
                CountlyOtel.flush();
            });
            server.await(Signal.TRACES, 2);
            server.await(Signal.LOGS, 1);
            onMain(CountlyOtel::shutdown);
            idle();
        } finally {
            onMain(() -> StrictMode.setThreadPolicy(before[0]));
            StrictMode.setVmPolicy(beforeVm);
        }
        List<String> own = new ArrayList<>();
        for (String violation : violations) {
            if (violation.contains("at ly.count.android.sdk.otel.") && !violation.contains("TestServer")) {
                own.add(violation);
            }
        }
        assertEquals(Collections.emptyList(), own);
    }
}
