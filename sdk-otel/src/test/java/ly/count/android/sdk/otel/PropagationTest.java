package ly.count.android.sdk.otel;

import io.opentelemetry.proto.trace.v1.Span;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The module parses no trace headers. OpenTelemetry's parsers of "baggage" and "tracestate" have known weaknesses in the
 * version the module declares, so nothing may hand them a header.
 */
public class PropagationTest {

    @Rule public final Harness harness = new Harness();

    /** Registering or calling a propagator takes one of these names. */
    private static final String[] PARSERS = {
        "io/opentelemetry/context/propagation/", "io/opentelemetry/api/trace/propagation/", "io/opentelemetry/api/baggage/",
        "io/opentelemetry/sdk/OpenTelemetrySdk", "io/opentelemetry/api/GlobalOpenTelemetry", "io/opentelemetry/api/OpenTelemetry",
    };

    @Test public void noClassOfTheModuleNamesAPropagator() throws Exception {
        List<String> found = new ArrayList<>();
        int classes = 0;
        File module = new File(TelemetryEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (module.isDirectory()) {
            List<File> files = new ArrayList<>();
            Files.walk(module.toPath()).filter(path -> path.toString().endsWith(".class")).forEach(path -> files.add(path.toFile()));
            for (File file : files) {
                classes++;
                collect(file.getName(), Files.readAllBytes(file.toPath()), found);
            }
        } else {
            try (ZipFile jar = new ZipFile(module)) {
                for (ZipEntry entry : Collections.list(jar.entries())) {
                    if (entry.getName().endsWith(".class")) {
                        classes++;
                        collect(entry.getName(), bytes(jar.getInputStream(entry)), found);
                    }
                }
            }
        }
        assertTrue("looked at " + classes + " classes in " + module, classes > 20);
        assertEquals(Collections.emptyList(), found);
    }

    /** Adds every parser name that a class file contains. */
    private static void collect(String name, byte[] classFile, List<String> found) {
        String text = new String(classFile, StandardCharsets.ISO_8859_1);
        for (String parser : PARSERS) {
            if (text.contains(parser)) {
                found.add(name + " names " + parser);
            }
        }
    }

    /** Reads a stream to its end. */
    private static byte[] bytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    @Test public void traceHeadersOfARequestAndItsAnswerAreNotRead() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        TelemetryEngine engine = harness.start(Harness.manualConfig().addTracePropagationTarget(server.getHostName()));
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(new CountlyOtelInterceptor(() -> engine)).build();
        String trace = "0af7651916cd43dd8448eb211c80319c";
        server.enqueue(new MockResponse.Builder().code(200).addHeader("baggage", "answer=1").addHeader("tracestate", "answer=1").build());
        client.newCall(new Request.Builder().url(server.url("/"))
            .header("traceparent", "00-" + trace + "-b7ad6b7169203331-01").header("tracestate", "app=1").header("baggage", "user=1").build()).execute().close();
        server.enqueue(new MockResponse.Builder().code(200).build());
        client.newCall(new Request.Builder().url(server.url("/")).build()).execute().close();
        harness.flush(engine);

        RecordedRequest own = server.takeRequest(5, TimeUnit.SECONDS);
        assertEquals("the app's own headers pass through", "app=1", own.getHeaders().get("tracestate"));
        assertEquals("user=1", own.getHeaders().get("baggage"));
        RecordedRequest plain = server.takeRequest(5, TimeUnit.SECONDS);
        assertNull(plain.getHeaders().get("tracestate"));
        assertNull(plain.getHeaders().get("baggage"));
        server.close();
        assertEquals(2, harness.spans().size());
        for (Span span : harness.spans()) {
            assertEquals("", span.getTraceState());
            assertTrue("no parent is taken from a header", span.getParentSpanId().isEmpty());
            assertNotEquals(trace, Otlp.hex(span.getTraceId()));
        }
    }
}
