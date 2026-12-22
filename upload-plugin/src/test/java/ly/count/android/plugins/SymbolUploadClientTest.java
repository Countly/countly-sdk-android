package ly.count.android.plugins;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link SymbolUploadClient} multipart framing, binary integrity, error bodies, and redirects.
 */
public class SymbolUploadClientTest {
  @Rule
  public TemporaryFolder temp = new TemporaryFolder();

  private HttpServer server;
  private String baseUrl;

  /**
   * Starts a local loopback HTTP server on an ephemeral port before each test.
   */
  @Before
  public void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /**
   * Stops the local loopback HTTP server after each test.
   */
  @After
  public void tearDown() {
    if (server != null) {
      server.stop(0);
    }
  }

  /**
   * Verifies trailing slash normalization when building the upload endpoint URL.
   */
  @Test
  public void endpointUrlNormalizesTrailingSlash() {
    assertEquals("https://try.count.ly/i/crash_symbols/upload_symbol", SymbolUploadClient.endpointUrl("https://try.count.ly"));
    assertEquals("https://try.count.ly/i/crash_symbols/upload_symbol", SymbolUploadClient.endpointUrl("https://try.count.ly/"));
  }

  /**
   * Verifies fixed-length streaming of a binary symbol archive and form fields without chunked encoding.
   */
  @Test
  public void streamsBinarySymbolFileAndFormFieldsWithFixedContentLength() throws Exception {
    byte[] binaryPayload = new byte[40_000];
    for (int i = 0; i < binaryPayload.length; i++) {
      binaryPayload[i] = (byte) ((i * 31 + 7) & 0xFF);
    }
    File archive = temp.newFile("symbols.tar.gz");
    Files.write(archive.toPath(), binaryPayload);

    AtomicReference<String> contentTypeHeader = new AtomicReference<>();
    AtomicReference<String> contentLengthHeader = new AtomicReference<>();
    AtomicReference<String> transferEncodingHeader = new AtomicReference<>();
    AtomicReference<byte[]> rawBody = new AtomicReference<>();

    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      contentTypeHeader.set(exchange.getRequestHeaders().getFirst("Content-Type"));
      contentLengthHeader.set(exchange.getRequestHeaders().getFirst("Content-Length"));
      transferEncodingHeader.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
      rawBody.set(readAll(exchange));
      respond(exchange, 200, "{\"result\":\"Success\"}");
    });
    server.start();

    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("platform", "android_native");
    fields.put("app_key", "key-123");
    fields.put("build", "26.8.1");
    fields.put("note", "native upload note");
    fields.put("sym_tool_ver", "0.1+bpd");

    SymbolUploadClient.Result result = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), archive, "application/gzip", fields, 5_000, 5_000);

    assertTrue(result.isSuccessful());
    assertEquals(200, result.statusCode);
    assertEquals("{\"result\":\"Success\"}", result.body);

    String ct = contentTypeHeader.get();
    assertNotNull(ct);
    assertTrue(ct.startsWith("multipart/form-data; boundary=countly-"));
    String boundary = ct.substring("multipart/form-data; boundary=".length());

    byte[] body = rawBody.get();
    assertEquals(String.valueOf(body.length), contentLengthHeader.get());
    assertNull(transferEncodingHeader.get());

    List<ParsedPart> parts = parseMultipart(body, boundary);
    assertEquals(6, parts.size());

    assertEquals("Content-Disposition: form-data; name=\"symbols\"; filename=\"symbols.tar.gz\"\r\nContent-Type: application/gzip", parts.get(0).headers);
    assertArrayEquals(binaryPayload, parts.get(0).content);

    assertEquals("Content-Disposition: form-data; name=\"platform\"", parts.get(1).headers);
    assertEquals("android_native", parts.get(1).text());
    assertEquals("key-123", parts.get(2).text());
    assertEquals("26.8.1", parts.get(3).text());
    assertEquals("native upload note", parts.get(4).text());
    assertEquals("0.1+bpd", parts.get(5).text());
  }

  /**
   * Verifies HTTP status and error body reporting when the server rejects an upload.
   */
  @Test
  public void returnsStatusAndErrorBodyWhenServerRejectsUpload() throws Exception {
    File mapping = temp.newFile("mapping.txt");
    Files.write(mapping.toPath(), "a.b.C -> a.a:\n".getBytes(StandardCharsets.UTF_8));

    server.createContext("/bad-request/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      respond(exchange, 400, "{\"error\":\"Invalid app_key\"}");
    });
    server.createContext("/unauthorized/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      respond(exchange, 401, "{\"error\":\"Unauthorized\"}");
    });
    server.start();

    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("platform", "android");
    fields.put("app_key", "bad");
    fields.put("build", "1.0");
    fields.put("note", "java note");

    SymbolUploadClient.Result badReq = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/bad-request"), mapping, "text/plain", fields, 5_000, 5_000);
    assertFalse(badReq.isSuccessful());
    assertEquals(400, badReq.statusCode);
    assertEquals("{\"error\":\"Invalid app_key\"}", badReq.body);

    // OpenJDK HttpURLConnection disconnects on 401 in fixed-length streaming mode, leaving errorStream empty.
    SymbolUploadClient.Result unauth = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/unauthorized"), mapping, "text/plain", fields, 5_000, 5_000);
    assertFalse(unauth.isSuccessful());
    assertEquals(401, unauth.statusCode);
    assertEquals("", unauth.body);
  }

  /**
   * Verifies that same-host 307/308 redirects re-stream the upload while cross-host redirects are refused.
   */
  @Test
  public void followsSameHost307And308RedirectsAndRefusesCrossHostRedirect() throws Exception {
    byte[] content = "symbol-data-line\n".getBytes(StandardCharsets.UTF_8);
    File mapping = temp.newFile("mapping \"v1\".txt");
    Files.write(mapping.toPath(), content);

    AtomicInteger targetHits = new AtomicInteger();
    AtomicReference<byte[]> redirectedBody = new AtomicReference<>();
    AtomicReference<String> redirectedCt = new AtomicReference<>();

    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      exchange.getResponseHeaders().add("Location", baseUrl + "/v2/upload_symbol");
      exchange.sendResponseHeaders(308, -1);
      exchange.close();
    });
    server.createContext("/v2/upload_symbol", exchange -> {
      targetHits.incrementAndGet();
      redirectedCt.set(exchange.getRequestHeaders().getFirst("Content-Type"));
      redirectedBody.set(readAll(exchange));
      respond(exchange, 200, "ok-redirected");
    });
    server.createContext("/cross-host/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      exchange.getResponseHeaders().add("Location", "http://localhost:9/leak");
      exchange.sendResponseHeaders(307, -1);
      exchange.close();
    });
    server.start();

    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("platform", "android");
    fields.put("app_key", "secret-key");

    SymbolUploadClient.Result ok = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), mapping, "text/plain", fields, 5_000, 5_000);
    assertTrue(ok.isSuccessful());
    assertEquals("ok-redirected", ok.body);
    assertEquals(1, targetHits.get());

    String boundary = redirectedCt.get().substring("multipart/form-data; boundary=".length());
    List<ParsedPart> parts = parseMultipart(redirectedBody.get(), boundary);
    assertTrue(parts.get(0).headers.contains("filename=\"mapping %22v1%22.txt\""));
    assertArrayEquals(content, parts.get(0).content);

    SymbolUploadClient.Result crossHost = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/cross-host"), mapping, "text/plain", fields, 5_000, 5_000);
    assertFalse(crossHost.isSuccessful());
    assertEquals(307, crossHost.statusCode);
  }

  /**
   * Drains the full request body from {@code exchange}.
   */
  private static byte[] readAll(HttpExchange exchange) throws IOException {
    try (InputStream in = exchange.getRequestBody(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buf = new byte[4096];
      int r;
      while ((r = in.read(buf)) != -1) {
        out.write(buf, 0, r);
      }
      return out.toByteArray();
    }
  }

  /**
   * Sends a UTF-8 response with the given HTTP status code.
   */
  private static void respond(HttpExchange exchange, int status, String text) throws IOException {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream os = exchange.getResponseBody()) {
      os.write(bytes);
    }
  }

  /**
   * Decoded multipart section captured by the test server.
   */
  private static final class ParsedPart {
    final String headers;
    final byte[] content;

    /**
     * Creates a decoded multipart section from its raw headers and body bytes.
     */
    ParsedPart(String headers, byte[] content) {
      this.headers = headers;
      this.content = content;
    }

    /**
     * Decodes the part payload as UTF-8 text.
     */
    String text() {
      return new String(content, StandardCharsets.UTF_8);
    }
  }

  /**
   * Splits a raw {@code multipart/form-data} payload along {@code boundary}.
   */
  private static List<ParsedPart> parseMultipart(byte[] body, String boundary) {
    byte[] dashBoundary = ("--" + boundary).getBytes(StandardCharsets.UTF_8);
    byte[] crlf = "\r\n".getBytes(StandardCharsets.UTF_8);
    byte[] doubleCrlf = "\r\n\r\n".getBytes(StandardCharsets.UTF_8);
    List<ParsedPart> parts = new ArrayList<>();

    int pos = indexOf(body, dashBoundary, 0);
    assertEquals("Opening boundary missing", 0, pos);
    while (true) {
      int afterBoundary = pos + dashBoundary.length;
      if (body[afterBoundary] == '-' && body[afterBoundary + 1] == '-') {
        assertEquals(body.length, afterBoundary + 4);
        break;
      }
      int headerStart = afterBoundary + crlf.length;
      int headerEnd = indexOf(body, doubleCrlf, headerStart);
      String headers = new String(Arrays.copyOfRange(body, headerStart, headerEnd), StandardCharsets.UTF_8);
      int contentStart = headerEnd + doubleCrlf.length;
      int nextBoundary = indexOf(body, dashBoundary, contentStart);
      int contentEnd = nextBoundary - crlf.length;
      parts.add(new ParsedPart(headers, Arrays.copyOfRange(body, contentStart, contentEnd)));
      pos = nextBoundary;
    }
    return parts;
  }

  /**
   * Finds the first byte offset of {@code needle} in {@code haystack} at or after {@code from}.
   */
  private static int indexOf(byte[] haystack, byte[] needle, int from) {
    outer:
    for (int i = from; i <= haystack.length - needle.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }
}
