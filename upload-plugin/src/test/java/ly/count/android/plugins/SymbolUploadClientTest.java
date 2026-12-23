package ly.count.android.plugins;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import static org.junit.Assert.fail;

/**
 * Verifies {@link SymbolUploadClient} multipart framing, binary integrity, error bodies, redirects, the
 * progress limit, and answers that arrive before the body.
 */
public class SymbolUploadClientTest {
  @Rule
  public TemporaryFolder temp = new TemporaryFolder();

  private HttpServer server;
  private String baseUrl;
  private final CountDownLatch testOver = new CountDownLatch(1);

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
    testOver.countDown();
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
        SymbolUploadClient.endpointUrl(baseUrl), archive, "application/gzip", fields, 5);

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
        SymbolUploadClient.endpointUrl(baseUrl + "/bad-request"), mapping, "text/plain", fields, 5);
    assertFalse(badReq.isSuccessful());
    assertEquals(400, badReq.statusCode);
    assertEquals("{\"error\":\"Invalid app_key\"}", badReq.body);

    // OpenJDK HttpURLConnection disconnects on 401 in fixed-length streaming mode, leaving errorStream empty.
    SymbolUploadClient.Result unauth = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/unauthorized"), mapping, "text/plain", fields, 5);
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
        SymbolUploadClient.endpointUrl(baseUrl), mapping, "text/plain", fields, 5);
    assertTrue(ok.isSuccessful());
    assertEquals("ok-redirected", ok.body);
    assertEquals(1, targetHits.get());

    String boundary = redirectedCt.get().substring("multipart/form-data; boundary=".length());
    List<ParsedPart> parts = parseMultipart(redirectedBody.get(), boundary);
    assertTrue(parts.get(0).headers.contains("filename=\"mapping %22v1%22.txt\""));
    assertArrayEquals(content, parts.get(0).content);

    SymbolUploadClient.Result crossHost = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/cross-host"), mapping, "text/plain", fields, 5);
    assertFalse(crossHost.isSuccessful());
    assertEquals(307, crossHost.statusCode);
  }

  /**
   * Verifies that an upload fails once the server holds its answer back for longer than the limit.
   */
  @Test
  public void failsWhenServerDoesNotAnswerWithinTheLimit() throws Exception {
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      awaitTestOver();
    });
    server.start();

    assertNoProgressFailure(fileOfSize(1024));
  }

  /**
   * Verifies that an upload fails once the server stops reading the file for longer than the limit.
   */
  @Test
  public void failsWhenServerStopsReadingTheFile() throws Exception {
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> awaitTestOver());
    server.start();

    assertNoProgressFailure(fileOfSize(32L * 1024 * 1024));
  }

  /**
   * Verifies that an upload that keeps moving passes, even when it takes longer than the limit in total.
   */
  @Test
  public void passesWhenASlowUploadTakesLongerThanTheLimit() throws Exception {
    int steps = 12;
    int stepBytes = 4 * 1024 * 1024;
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      InputStream in = exchange.getRequestBody();
      byte[] buffer = new byte[64 * 1024];
      for (int step = 0; step < steps; step++) {
        pause(250);
        int left = stepBytes;
        for (int read = 0; left > 0 && read != -1; left -= Math.max(read, 0)) {
          read = in.read(buffer, 0, Math.min(buffer.length, left));
        }
      }
      readAll(exchange);
      respond(exchange, 200, "ok-slow");
    });
    server.start();

    long begin = System.nanoTime();
    SymbolUploadClient.Result result = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), fileOfSize((long) steps * stepBytes), "text/plain", Collections.emptyMap(), 2);

    assertEquals("ok-slow", result.body);
    assertTrue(System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(2));
  }

  /**
   * Verifies that a refusal the server gives from the headers alone is reported without sending the file.
   */
  @Test
  public void reportsARefusalGivenBeforeTheFileIsSent() throws Exception {
    try (EarlyServer early = new EarlyServer("413 Request Entity Too Large", null)) {
      SymbolUploadClient.Result result = SymbolUploadClient.upload(
          early.url(), fileOfSize(32L * 1024 * 1024), "text/plain", Collections.emptyMap(), 10);

      assertFalse(result.isSuccessful());
      assertEquals(413, result.statusCode);
      assertEquals("the server does not accept a file this large", result.body);
      assertEquals(1, early.requests.size());
      assertTrue(early.requests.get(0).contains("Expect: 100-continue"));
    }
  }

  /**
   * Verifies that the file is sent after all when the server only refuses to be asked first, or redirects
   * before it takes the file.
   */
  @Test
  public void sendsTheFileWhenTheEarlyAnswerIsNotARefusal() throws Exception {
    for (String status : new String[] { "417 Expectation Failed", "308 Permanent Redirect" }) {
      try (EarlyServer early = new EarlyServer(status, "200 OK")) {
        SymbolUploadClient.Result result = SymbolUploadClient.upload(
            early.url(), fileOfSize(1024), "text/plain", Collections.emptyMap(), 10);

        assertEquals(status, 200, result.statusCode);
        assertEquals(status, 2, early.requests.size());
        assertFalse(status, early.requests.get(1).contains("Expect:"));
      }
    }
  }

  /**
   * Verifies that a connection the server drops while the file is sent is reported as such.
   */
  @Test
  public void reportsAConnectionClosedWhileTheFileIsSent() throws Exception {
    try (EarlyServer early = new EarlyServer("100 Continue", null)) {
      SymbolUploadClient.upload(early.url(), fileOfSize(32L * 1024 * 1024), "text/plain", Collections.emptyMap(), 10);
      fail("expected the closed connection to fail the upload");
    } catch (SocketTimeoutException e) {
      throw e;
    } catch (IOException e) {
      assertTrue(e.getMessage(), e.getMessage().startsWith("the whole file could not be sent, the server may have closed the connection"));
    }
  }

  /**
   * Verifies that a file that cannot be read is reported as such, not as a problem with the server.
   */
  @Test
  public void reportsAFileThatCannotBeRead() {
    File missing = new File(temp.getRoot(), "missing.txt");
    try {
      SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(baseUrl), missing, "text/plain", Collections.emptyMap(), 5);
      fail("expected the missing file to fail the upload");
    } catch (IOException e) {
      assertEquals("cannot read " + missing, e.getMessage());
    }
  }

  /**
   * Verifies that a limit below one second is refused with the name of the option to correct.
   */
  @Test
  public void refusesALimitBelowOneSecond() throws Exception {
    for (int limit : new int[] { 0, -1 }) {
      try {
        SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1), "text/plain", Collections.emptyMap(), limit);
        fail("expected a limit of " + limit + " to be refused");
      } catch (IllegalArgumentException e) {
        assertEquals("countly { uploadTimeout } must be at least 1 second, but it is " + limit, e.getMessage());
      }
    }
  }

  /**
   * Uploads {@code file} with a limit of one second and expects the failure of an upload that is stuck.
   */
  private void assertNoProgressFailure(File file) throws IOException {
    try {
      SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(baseUrl), file, "text/plain", Collections.emptyMap(), 1);
      fail("expected the stuck upload to fail");
    } catch (SocketTimeoutException e) {
      assertEquals("no progress for 1 s, the limit set by countly { uploadTimeout }", e.getMessage());
    }
  }

  /**
   * Creates a file of {@code bytes} zero bytes.
   */
  private File fileOfSize(long bytes) throws IOException {
    File file = temp.newFile();
    try (RandomAccessFile content = new RandomAccessFile(file, "rw")) {
      content.setLength(bytes);
    }
    return file;
  }

  /**
   * Holds a request of the test server until the test is over.
   */
  private void awaitTestOver() {
    pause(TimeUnit.SECONDS.toMillis(30));
  }

  /**
   * Waits {@code millis}, or less when the test is over before that.
   */
  private void pause(long millis) {
    try {
      testOver.await(millis, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * A server that answers the first request from its headers alone, which {@link HttpServer} cannot do. It
   * takes the body of a second request and answers that one too, when it has a status for it.
   */
  private static final class EarlyServer implements AutoCloseable {
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final ServerSocket listener = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));

    /**
     * Starts answering with {@code firstStatus}, then with {@code secondStatus} unless it is null.
     */
    EarlyServer(String firstStatus, String secondStatus) throws IOException {
      Thread thread = new Thread(() -> {
        try {
          answer(firstStatus, false);
          if (secondStatus != null) {
            answer(secondStatus, true);
          }
        } catch (IOException ignored) {
          // The test sees the missing answer.
        }
      });
      thread.setDaemon(true);
      thread.start();
    }

    /**
     * Returns the address to upload to.
     */
    String url() {
      return "http://127.0.0.1:" + listener.getLocalPort() + "/i/crash_symbols/upload_symbol";
    }

    /**
     * Takes one connection, keeps its headers, answers with {@code status} and closes it.
     */
    private void answer(String status, boolean takeBody) throws IOException {
      try (Socket socket = listener.accept()) {
        InputStream in = socket.getInputStream();
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
          head.append((char) in.read());
        }
        requests.add(head.toString());
        if (takeBody) {
          String length = head.substring(head.indexOf("Content-Length: ") + "Content-Length: ".length());
          for (int left = Integer.parseInt(length.substring(0, length.indexOf("\r\n"))); left > 0; left--) {
            in.read();
          }
        }
        String fields = status.startsWith("100") ? "" : "Content-Length: 0\r\nConnection: close\r\n";
        socket.getOutputStream().write(("HTTP/1.1 " + status + "\r\n" + fields + "\r\n").getBytes(StandardCharsets.UTF_8));
      }
    }

    /**
     * Stops listening.
     */
    @Override
    public void close() throws IOException {
      listener.close();
    }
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
