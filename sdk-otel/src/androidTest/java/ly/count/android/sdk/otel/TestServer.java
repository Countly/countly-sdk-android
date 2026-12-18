package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import mockwebserver3.SocketEffect;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;

/** A Countly server on the device that takes SDK requests and telemetry, and keeps what it got. */
final class TestServer {

    private static final long DEADLINE_MS = 20_000;

    /** One span, log record or metric, with the request and the resource it came in. */
    static final class Entry {
        final RecordedRequest request;
        final Map<String, Object> resource;
        final JSONObject json;

        /** Keeps an entry with where it came from. */
        Entry(RecordedRequest request, Map<String, Object> resource, JSONObject json) {
            this.request = request;
            this.resource = resource;
            this.json = json;
        }

        /** The name of a span or a metric. */
        String name() {
            return json.optString("name");
        }

        /** The entry's attributes by name. */
        Map<String, Object> attributes() throws JSONException {
            return TestServer.attributes(json.getJSONArray("attributes"));
        }
    }

    private final MockWebServer server = new MockWebServer();
    private final List<RecordedRequest> requests = new ArrayList<>();
    /** While true, connections end without an answer and nothing is kept, as without a network. */
    volatile boolean offline = false;

    /** Starts the server on a free port. */
    void start() throws IOException {
        server.setDispatcher(new Dispatcher() {
            @Override public @NonNull MockResponse dispatch(@NonNull RecordedRequest request) {
                if (offline) {
                    return new MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection.INSTANCE).build();
                }
                synchronized (requests) {
                    requests.add(request);
                    requests.notifyAll();
                }
                boolean telemetry = request.getTarget().startsWith("/v2/");
                return new MockResponse.Builder().code(200).body(telemetry ? "{}" : "{\"result\":\"Success\"}").build();
            }
        });
        server.start();
    }

    /** Stops the server. */
    void stop() {
        server.close();
    }

    /** The address to give the SDKs. */
    String url() {
        return "http://127.0.0.1:" + server.getPort();
    }

    /** Every request that was answered so far. */
    List<RecordedRequest> requests() {
        synchronized (requests) {
            return new ArrayList<>(requests);
        }
    }

    /** What arrived for a signal. */
    List<Entry> entries(Signal signal) throws Exception {
        String[] keys = signal == Signal.TRACES ? new String[] { "resourceSpans", "scopeSpans", "spans" }
            : signal == Signal.METRICS ? new String[] { "resourceMetrics", "scopeMetrics", "metrics" }
                : new String[] { "resourceLogs", "scopeLogs", "logRecords" };
        List<Entry> entries = new ArrayList<>();
        for (RecordedRequest request : requests()) {
            if (!request.getTarget().equals("/v2/v1/" + signal.path)) {
                continue;
            }
            JSONArray resources = new JSONObject(unzip(request.getBody().toByteArray())).getJSONArray(keys[0]);
            for (int r = 0; r < resources.length(); r++) {
                Map<String, Object> resource = attributes(resources.getJSONObject(r).getJSONObject("resource").getJSONArray("attributes"));
                JSONArray scopes = resources.getJSONObject(r).getJSONArray(keys[1]);
                for (int s = 0; s < scopes.length(); s++) {
                    JSONArray items = scopes.getJSONObject(s).getJSONArray(keys[2]);
                    for (int i = 0; i < items.length(); i++) {
                        entries.add(new Entry(request, resource, items.getJSONObject(i)));
                    }
                }
            }
        }
        return entries;
    }

    /** Waits until a number of entries arrived for a signal, and fails when they do not come. */
    List<Entry> await(Signal signal, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MS);
        while (true) {
            List<Entry> entries = entries(signal);
            if (entries.size() >= count) {
                return entries;
            }
            Assert.assertTrue("expected " + count + " " + signal.entries + ", got " + entries.size(), System.nanoTime() < deadline);
            synchronized (requests) {
                requests.wait(100);
            }
        }
    }

    /** Waits for a request of the Countly SDK itself with a parameter, and returns the parameter's value. */
    String awaitCountlyParameter(String name) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MS);
        while (true) {
            for (RecordedRequest request : requests()) {
                if (request.getTarget().startsWith("/i")) {
                    String body = request.getBody() == null ? "" : request.getBody().utf8();
                    // a short request carries its parameters in the query, a long one in the body
                    for (String pair : (request.getTarget().substring(request.getTarget().indexOf('?') + 1) + "&" + body).split("&")) {
                        if (pair.startsWith(name + "=")) {
                            return URLDecoder.decode(pair.substring(name.length() + 1), "UTF-8");
                        }
                    }
                }
            }
            Assert.assertTrue("no SDK request has " + name, System.nanoTime() < deadline);
            synchronized (requests) {
                requests.wait(100);
            }
        }
    }

    /** Turns a list of KeyValue messages into a map. */
    private static Map<String, Object> attributes(JSONArray attributes) throws JSONException {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < attributes.length(); i++) {
            JSONObject value = attributes.getJSONObject(i).getJSONObject("value");
            map.put(attributes.getJSONObject(i).getString("key"), value.get(value.keys().next()));
        }
        return map;
    }

    /** Decompresses a request's body. */
    private static String unzip(byte[] packed) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
        return out.toString("UTF-8");
    }
}
