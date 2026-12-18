package ly.count.android.sdk.otel;

import android.app.Application;
import io.opentelemetry.proto.trace.v1.Span;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.SocketEffect;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CountlyOtelInterceptorTest {

    @Rule public final Harness harness = new Harness();
    private final MockWebServer server = new MockWebServer();
    private TelemetryEngine engine;
    private OkHttpClient client;

    @Before public void start() throws IOException {
        server.start();
        use(Harness.manualConfig());
    }

    @After public void stop() {
        server.close();
    }

    /** Starts an engine with a config and a client that reports to it. */
    private void use(CountlyOtelConfig config) {
        engine = harness.start(config);
        client = new OkHttpClient.Builder().addInterceptor(new CountlyOtelInterceptor(() -> engine)).build();
    }

    /** Sends a request and returns the "traceparent" header it arrived with, or null. */
    private String header(Request request) throws Exception {
        server.enqueue(new MockResponse.Builder().code(200).build());
        client.newCall(request).execute().close();
        return server.takeRequest(5, TimeUnit.SECONDS).getHeaders().get("traceparent");
    }

    /** A GET request to a path of the test server. */
    private Request request(String path) {
        return new Request.Builder().url(server.url(path)).build();
    }

    /** Sends what waits and returns the only span. */
    private Span span() throws Exception {
        harness.flush(engine);
        return harness.onlySpan();
    }

    @Test public void anAnsweredRequestIsAClientSpan() throws Exception {
        server.enqueue(new MockResponse.Builder().code(201).body("created").build());
        try (Response response = client.newCall(request("/orders?token=abc&page=2")).execute()) {
            assertEquals("created", response.body().string());
        }
        assertEquals("the request itself keeps its secrets", "/orders?token=abc&page=2", server.takeRequest().getTarget());

        Span span = span();
        assertEquals("GET /orders", span.getName());
        assertEquals(Span.SpanKind.SPAN_KIND_CLIENT, span.getKind());
        assertEquals(0, span.getStatus().getCodeValue());
        Map<String, Object> expected = new HashMap<>();
        expected.put("http.request.method", "GET");
        expected.put("http.response.status_code", 201L);
        expected.put("url.full", "http://" + server.getHostName() + ":" + server.getPort() + "/orders?token=REDACTED&page=2");
        expected.put("server.address", server.getHostName());
        expected.put("server.port", (long) server.getPort());
        assertEquals(expected, Otlp.map(span.getAttributesList()));
    }

    @Test public void aRequestIsNamedByItsKindAndNotByItsRecord() throws Exception {
        server.enqueue(new MockResponse.Builder().code(200).build());
        client.newCall(request("/orders/7841/items?page=2")).execute().close();
        assertEquals("GET /orders/{id}/items", span().getName());

        String[][] named = {
            { "/", "/" }, { "/v2/cart/", "/v2/cart/" }, { "/users/3f2504e0-4f89-11d3-9a0c-0305e82c3301", "/users/{id}" },
            { "/o/5f3a9c21d4", "/o/{id}" }, { "/deadbeef", "/deadbeef" }, { "/t/eyJhbGciOiJIUzI1NiJ9", "/t/{id}" },
            { "/assets/checkout-page-v12.min.js", "/assets/checkout-page-v12.min.js" }, { "/products/garden-furniture-sale", "/products/garden-furniture-sale" }
        };
        for (String[] one : named) {
            assertEquals(one[0], one[1], CountlyOtelInterceptor.pathTemplate(one[0]));
        }
    }

    @Test public void anHttpErrorIsAnError() throws Exception {
        server.enqueue(new MockResponse.Builder().code(404).build());
        client.newCall(request("/missing")).execute().close();
        Span span = span();
        assertEquals(2, span.getStatus().getCodeValue());
        assertEquals(404L, Otlp.map(span.getAttributesList()).get("http.response.status_code"));
        assertEquals("404", Otlp.map(span.getAttributesList()).get("error.type"));
        assertEquals(0, span.getEventsCount());
    }

    @Test public void aTransportErrorIsAnErrorAndReachesTheApp() throws Exception {
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection.INSTANCE).build());
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection.INSTANCE).build());
        IOException thrown = null;
        try {
            client.newBuilder().retryOnConnectionFailure(false).build().newCall(request("/")).execute();
            fail("the app has to see the failure");
        } catch (IOException e) {
            thrown = e;
        }
        Span span = span();
        assertEquals(2, span.getStatus().getCodeValue());
        assertEquals(thrown.getClass().getName(), Otlp.map(span.getAttributesList()).get("error.type"));
        assertEquals("exception", span.getEvents(0).getName());
        assertNull(Otlp.map(span.getAttributesList()).get("http.response.status_code"));
    }

    @Test public void aCancelledRequestIsNotAnError() throws Exception {
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.Stall.INSTANCE).build());
        CountDownLatch failed = new CountDownLatch(1);
        Call call = client.newCall(request("/slow"));
        call.enqueue(new Callback() {
            @Override public void onFailure(Call failedCall, IOException e) {
                failed.countDown();
            }

            @Override public void onResponse(Call answered, Response response) {
                response.close();
            }
        });
        server.takeRequest(5, TimeUnit.SECONDS);
        call.cancel();
        assertTrue(failed.await(5, TimeUnit.SECONDS));
        Span span = span();
        assertEquals(0, span.getStatus().getCodeValue());
        assertEquals(0, span.getEventsCount());
        assertEquals("cancelled", Otlp.map(span.getAttributesList()).get("error.type"));
    }

    @Test public void aRequestThatTakesLongerThanTheCallTimeoutIsAnError() throws Exception {
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.Stall.INSTANCE).build());
        try {
            client.newBuilder().callTimeout(300, TimeUnit.MILLISECONDS).build().newCall(request("/slow")).execute();
            fail("the app has to see the failure");
        } catch (InterruptedIOException e) {
            assertEquals("timeout", e.getMessage());
        }
        Span span = span();
        assertEquals(2, span.getStatus().getCodeValue());
        assertEquals("java.io.InterruptedIOException", Otlp.map(span.getAttributesList()).get("error.type"));
        assertEquals("timeout", Otlp.map(span.getEvents(0).getAttributesList()).get("exception.message"));
    }

    @Test public void aRequestTheAppCancelsBeforeTheCallTimeoutIsNotAnError() throws Exception {
        server.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.Stall.INSTANCE).build());
        Call call = client.newBuilder().callTimeout(60, TimeUnit.SECONDS).build().newCall(request("/slow"));
        new Thread(() -> {
            try {
                server.takeRequest(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            call.cancel();
        }).start();
        try {
            call.execute();
            fail("the app has to see the failure");
        } catch (IOException expected) {
            assertEquals("cancelled", Otlp.map(span().getAttributesList()).get("error.type"));
        }
        assertEquals(0, harness.onlySpan().getStatus().getCodeValue());
    }

    @Test public void aTaggedRequestBelongsToItsSpan() throws Exception {
        CountlySpan screen = engine.startSpan("checkout", null);
        server.enqueue(new MockResponse.Builder().code(200).build());
        client.newCall(request("/").newBuilder().tag(CountlySpan.class, screen).build()).execute().close();
        assertEquals(screen.getSpanId(), Otlp.hex(span().getParentSpanId()));
    }

    @Test public void traceparentGoesOnlyToAllowedHosts() throws Exception {
        assertNull("off by default", header(request("/")));

        use(Harness.manualConfig().addTracePropagationTarget("other.example"));
        assertNull(header(request("/")));

        use(Harness.manualConfig().addTracePropagationTarget(server.getHostName()));
        String sent = header(request("/"));
        harness.flush(engine);
        Span span = harness.spans().get(0);
        assertEquals("00-" + Otlp.hex(span.getTraceId()) + "-" + Otlp.hex(span.getSpanId()) + "-01", sent);
        assertEquals("the app's own header stays", "mine", header(request("/").newBuilder().header("traceparent", "mine").build()));

        assertTrue(engine.isPropagationTarget("a." + server.getHostName()));
        assertTrue(engine.isPropagationTarget(server.getHostName().toUpperCase(Locale.ROOT)));
        assertFalse(engine.isPropagationTarget("not" + server.getHostName()));
    }

    @Test public void requestsToCountlyAreNotTraced() throws Exception {
        use(new CountlyOtelConfig(new Application(), "k", server.url("/countly").toString()).setScheduledDelayMillis(600_000)
            .addTracePropagationTarget(server.getHostName()));
        for (String path : new String[] { "/countly/i", "/countly/i?app_key=k", "/countly/o/sdk?method=sc", "/countly/v2/v1/traces" }) {
            assertNull(path, header(request(path)));
        }
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
        for (String path : new String[] { "/countly/images", "/countly/orders", "/i" }) {
            assertNotNull(path, header(request(path)));
        }
        harness.flush(engine);
        assertEquals(3, harness.spans().size());
    }

    @Test public void theClientWorksWithoutTelemetry() throws Exception {
        harness.consent = false;
        assertNull(header(request("/")));
        TelemetryEngine stopped = engine;
        engine = null;
        assertNull(header(request("/")));
        engine = stopped;
        engine.shutdown();
        harness.consent = true;
        assertNull(header(request("/")));
        assertTrue(harness.sent().isEmpty());
    }
}
