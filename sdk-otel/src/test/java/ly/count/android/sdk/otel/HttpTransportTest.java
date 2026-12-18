package ly.count.android.sdk.otel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import ly.count.android.sdk.otel.TransportResult.Kind;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import mockwebserver3.SocketEffect;
import okhttp3.Headers;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HttpTransportTest {

    private static final byte[] BODY = "{\"resourceSpans\":[]}".getBytes();

    @Rule public final Harness harness = new Harness();
    private final MockWebServer server = new MockWebServer();

    @Before public void startServer() throws IOException {
        server.start();
    }

    @After public void stopServer() {
        server.close();
    }

    /** A transport to the test server. */
    private HttpTransport transport() {
        return new HttpTransport(server.url("/v2").toString(), Collections.singletonMap("X-Countly-App-Key", "app-key"), null, 2_000);
    }

    /** An answer with a JSON body. */
    private static MockResponse answer(int status, String body) {
        return new MockResponse(status, Headers.of("Content-Type", "application/json"), body);
    }

    /** Decompresses a request's body. */
    static byte[] unzip(byte[] packed) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream in = new GZIPInputStream(new ByteArrayInputStream(packed));
        byte[] buffer = new byte[1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    @Test public void theRequestIsGzippedJsonWithTheAppKeyInItsHeader() throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Countly-App-Key", "app-key");
        headers.put("X-Tenant", "eu");
        HttpTransport transport = new HttpTransport(server.url("/v2").toString(), headers, null);
        for (Signal signal : Signal.values()) {
            server.enqueue(answer(200, "{}"));
            TransportResult result = transport.send(signal, BODY);
            assertEquals(Kind.ACCEPTED, result.kind);
            assertEquals("", result.detail);
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertEquals("POST /v2/v1/" + signal.path + " HTTP/1.1", request.getRequestLine());
            assertEquals("app-key", request.getHeaders().get("X-Countly-App-Key"));
            assertEquals("eu", request.getHeaders().get("X-Tenant"));
            assertEquals("application/json", request.getHeaders().get("Content-Type"));
            assertEquals("gzip", request.getHeaders().get("Content-Encoding"));
            assertEquals(new String(BODY), new String(unzip(request.getBody().toByteArray())));
        }
    }

    @Test public void theStatusDecidesWhatHappensToTheEntries() {
        for (int status : new int[] { 200, 202 }) {
            assertEquals(Kind.ACCEPTED, HttpTransport.resultOf(status, null, "{}").kind);
        }
        for (int status : new int[] { 400, 401, 403, 404, 413, 415, 500, 501 }) {
            assertEquals(String.valueOf(status), Kind.REJECTED, HttpTransport.resultOf(status, null, "").kind);
        }
        for (int status : new int[] { 429, 502, 503, 504 }) {
            TransportResult result = HttpTransport.resultOf(status, "10", "");
            assertEquals(String.valueOf(status), Kind.RETRY, result.kind);
            assertEquals(10_000, result.retryAfterMs);
            assertEquals(0, HttpTransport.resultOf(status, null, "").retryAfterMs);
        }
    }

    @Test public void aRejectedRequestTellsWhy() {
        server.enqueue(answer(400, "{\"code\":3,\"message\":\"unknown app key\"}"));
        TransportResult result = transport().send(Signal.TRACES, BODY);
        assertEquals(Kind.REJECTED, result.kind);
        assertEquals("HTTP 400 {\"code\":3,\"message\":\"unknown app key\"}", result.detail);
    }

    @Test public void whatTheServerLeftOutIsTold() {
        server.enqueue(answer(200, "{\"partialSuccess\":{\"rejectedSpans\":\"2\",\"errorMessage\":\"bad ids\"}}"));
        TransportResult result = transport().send(Signal.TRACES, BODY);
        assertEquals(Kind.ACCEPTED, result.kind);
        assertEquals("the server left out 2 of them: bad ids", result.detail);
        assertEquals("the server left out 1 of them: ", HttpTransport.resultOf(200, null, "{\"partialSuccess\":{\"rejectedDataPoints\":1}}").detail);
        assertEquals("the server left out 3 of them: ", HttpTransport.resultOf(200, null, "{\"partialSuccess\":{\"rejectedLogRecords\":3}}").detail);
        for (String nothing : new String[] { "{}", "", "{\"partialSuccess\":{}}", "{\"partialSuccess\":", "<html>partialSuccess" }) {
            assertEquals("", HttpTransport.resultOf(200, null, nothing).detail);
        }
    }

    @Test public void retryAfterIsSecondsOrADate() {
        long now = 1_765_800_000_000L;
        assertEquals(0, HttpTransport.retryAfterMs(null, now));
        assertEquals(10_000, HttpTransport.retryAfterMs(" 10 ", now));
        assertEquals(600_000, HttpTransport.retryAfterMs("86400", now));
        assertEquals(0, HttpTransport.retryAfterMs("-5", now));
        assertEquals(0, HttpTransport.retryAfterMs("soon", now));
        assertEquals(0, HttpTransport.retryAfterMs("NaN", now));
        assertEquals(30_000, HttpTransport.retryAfterMs("Mon, 15 Dec 2025 12:00:30 GMT", now));
        assertEquals(0, HttpTransport.retryAfterMs("Mon, 15 Dec 2025 11:00:00 GMT", now));
    }

    @Test public void theAppKeyDoesNotFollowARedirect() throws Exception {
        MockWebServer elsewhere = new MockWebServer();
        elsewhere.start();
        for (int status : new int[] { 302, 307 }) {
            server.enqueue(new MockResponse(status, Headers.of("Location", elsewhere.url("/v2/v1/traces").toString()), ""));
            assertEquals(Kind.REJECTED, transport().send(Signal.TRACES, BODY).kind);
        }
        assertNull(elsewhere.takeRequest(200, TimeUnit.MILLISECONDS));
        elsewhere.close();
    }

    @Test public void noAnswerMeansLater() throws Exception {
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.Stall.INSTANCE).build());
        TransportResult timeout = new HttpTransport(server.url("/v2").toString(), Collections.emptyMap(), null, 200).send(Signal.TRACES, BODY);
        assertEquals(Kind.RETRY, timeout.kind);
        assertEquals(0, timeout.retryAfterMs);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        TransportResult refused = new HttpTransport("http://127.0.0.1:" + closedPort + "/v2", Collections.emptyMap(), null, 500).send(Signal.TRACES, BODY);
        assertEquals(Kind.RETRY, refused.kind);
        assertTrue(refused.detail, refused.detail.startsWith("no answer: "));
    }

    @Test public void theWholePathWorksAgainstAServer() throws Exception {
        TelemetryEngine engine = harness.startWith(Harness.config().setScheduledDelayMillis(10), transport());
        server.enqueue(answer(503, ""));
        server.enqueue(answer(200, "{}"));
        engine.startSpan("checkout", null).end();
        byte[] first = server.takeRequest(5, TimeUnit.SECONDS).getBody().toByteArray();
        byte[] second = server.takeRequest(5, TimeUnit.SECONDS).getBody().toByteArray();
        assertEquals("checkout", Otlp.traces(unzip(second)).getResourceSpans(0).getScopeSpans(0).getSpans(0).getName());
        assertEquals(new String(unzip(first)), new String(unzip(second)));
    }
}
