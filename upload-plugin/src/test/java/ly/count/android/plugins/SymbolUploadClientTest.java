package ly.count.android.plugins;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Assume;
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
 * progress limit, and uploads the server cuts off.
 */
public class SymbolUploadClientTest {
  /** Windows allows no quotes in a file name, and loses an answer when the connection breaks before it was read. */
  private static final boolean ON_WINDOWS = File.separatorChar == '\\';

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
    Thread.setDefaultUncaughtExceptionHandler(null);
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
   * Verifies that small mistakes in the configured server address do not change where an upload goes.
   */
  @Test
  public void endpointUrlForgivesSmallMistakes() {
    for (String server : new String[] { "https:/try.count.ly", "https:///try.count.ly/", "https:\\\\try.count.ly\\", " https://try.count.ly\r\n", "https://me:pw@try.count.ly" }) {
      assertEquals("https://try.count.ly/i/crash_symbols/upload_symbol", SymbolUploadClient.endpointUrl(server));
    }
    assertEquals("https://try.count.ly/a//b/i/crash_symbols/upload_symbol", SymbolUploadClient.endpointUrl("https://try.count.ly/a//b\n"));
    assertEquals("try.count.ly:8080/i/crash_symbols/upload_symbol", SymbolUploadClient.endpointUrl("try.count.ly:8080"));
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
   * Verifies that an upload names the plugin, since a firewall can refuse Java's default user agent.
   */
  @Test
  public void namesThePluginAsUserAgent() throws Exception {
    AtomicReference<String> userAgent = new AtomicReference<>();
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
      readAll(exchange);
      respond(exchange, 200, "ok");
    });
    server.start();

    SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1024), "text/plain", Collections.emptyMap(), 5);

    assertEquals("countly-sdk-plugin", userAgent.get());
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
    List<String> unauthorized = Collections.synchronizedList(new ArrayList<>());
    server.createContext("/unauthorized/i/crash_symbols/upload_symbol", exchange -> {
      unauthorized.add(new String(readAll(exchange), StandardCharsets.UTF_8));
      respond(exchange, 401, "{\"result\":\"App does not exist\"}");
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

    SymbolUploadClient.Result unauth = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/unauthorized"), mapping, "text/plain", fields, 5);
    assertFalse(unauth.isSuccessful());
    assertEquals(401, unauth.statusCode);
    assertEquals("{\"result\":\"App does not exist\"}", unauth.body);
    assertEquals(1, unauthorized.size());
  }

  /**
   * Verifies that a login the build has stored for its own servers never goes to the one an upload is for, nor to
   * one that server redirects to.
   */
  @Test
  public void keepsStoredLoginsToItself() throws Exception {
    List<String> logins = Collections.synchronizedList(new ArrayList<>());
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      logins.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
      readAll(exchange);
      exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"symbols\"");
      exchange.sendResponseHeaders(401, -1);
      exchange.close();
    });
    redirect("/moved", 307, "http://localhost:" + server.getAddress().getPort() + "/i/crash_symbols/upload_symbol");
    server.start();

    Authenticator.setDefault(new Authenticator() {
      @Override
      protected PasswordAuthentication getPasswordAuthentication() {
        return new PasswordAuthentication("user", "password".toCharArray());
      }
    });
    try {
      for (String from : new String[] { "", "/moved" }) {
        assertEquals(401, SymbolUploadClient.upload(
            SymbolUploadClient.endpointUrl(baseUrl + from), fileOfSize(1024), "text/plain", Collections.emptyMap(), 5).statusCode);
      }
    } finally {
      Authenticator.setDefault(null);
    }
    assertEquals(Arrays.asList("null", "null"), logins);
  }

  /**
   * Verifies that 307 and 308 redirects send the whole upload again, to a path as well as to another host.
   */
  @Test
  public void follows307And308RedirectsToAPathAndToAnotherHost() throws Exception {
    byte[] content = "symbol-data-line\n".getBytes(StandardCharsets.UTF_8);
    File mapping = temp.newFile(ON_WINDOWS ? "mapping v1.txt" : "mapping \"v1\".txt");
    Files.write(mapping.toPath(), content);

    String otherHost = "localhost:" + server.getAddress().getPort();
    AtomicInteger targetHits = new AtomicInteger();
    AtomicReference<String> redirectedHost = new AtomicReference<>();
    AtomicReference<byte[]> redirectedBody = new AtomicReference<>();
    AtomicReference<String> redirectedCt = new AtomicReference<>();

    redirect("/path", 308, "/v2/upload_symbol");
    redirect("/host", 307, "http://" + otherHost.toUpperCase(Locale.ROOT) + "/v2/upload_symbol");
    server.createContext("/v2/upload_symbol", exchange -> {
      targetHits.incrementAndGet();
      redirectedHost.set(exchange.getRequestHeaders().getFirst("Host"));
      redirectedCt.set(exchange.getRequestHeaders().getFirst("Content-Type"));
      redirectedBody.set(readAll(exchange));
      respond(exchange, 200, "ok");
    });
    server.start();

    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("platform", "android");
    fields.put("app_key", "secret-key");

    int hits = 0;
    for (String from : new String[] { "/path", "/host" }) {
      SymbolUploadClient.Result ok = SymbolUploadClient.upload(
          SymbolUploadClient.endpointUrl(baseUrl + from), mapping, "text/plain", fields, 5);
      assertTrue(ok.isSuccessful());
      assertEquals(++hits, targetHits.get());

      String boundary = redirectedCt.get().substring("multipart/form-data; boundary=".length());
      List<ParsedPart> parts = parseMultipart(redirectedBody.get(), boundary);
      assertTrue(parts.get(0).headers.contains("filename=\"" + mapping.getName().replace("\"", "%22") + "\""));
      assertArrayEquals(content, parts.get(0).content);
      assertEquals("secret-key", parts.get(2).text());
    }
    assertEquals(otherHost, redirectedHost.get());
  }

  /**
   * Verifies that a redirect to something that is not the address of an HTTP server is reported with its status.
   */
  @Test
  public void reportsARedirectThatLeadsNowhere() throws Exception {
    server.start();
    for (String nowhere : new String[] { "ftp", "http" }) {
      redirect("/" + nowhere, 307, nowhere + "://");
      assertEquals(nowhere, 307, SymbolUploadClient.upload(
          SymbolUploadClient.endpointUrl(baseUrl + "/" + nowhere), fileOfSize(16), "text/plain", Collections.emptyMap(), 5).statusCode);
    }
  }

  /**
   * Verifies that a chain of redirects is followed to its end, and that one without an end fails.
   */
  @Test
  public void followsUpTo20Redirects() throws Exception {
    for (int left = 21; left > 0; left--) {
      redirect("/hops" + left, 307, left == 1 ? "/end" : "/hops" + (left - 1) + "/i/crash_symbols/upload_symbol");
    }
    server.createContext("/end", exchange -> {
      readAll(exchange);
      respond(exchange, 200, "ok");
    });
    server.start();
    File file = fileOfSize(1024);

    assertEquals(200, SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/hops20"), file, "text/plain", Collections.emptyMap(), 5).statusCode);
    assertEquals(307, SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + "/hops21"), file, "text/plain", Collections.emptyMap(), 5).statusCode);
  }

  /**
   * Verifies that a redirect is followed even though the server closed the connection on the upload it redirected.
   */
  @Test
  public void followsARedirectOfAServerThatCutsTheUploadOff() throws Exception {
    AtomicInteger received = new AtomicInteger();
    server.createContext("/new", exchange -> {
      received.set(readAll(exchange).length);
      respond(exchange, 200, "ok");
    });
    server.start();
    File file = fileOfSize(32L * 1024 * 1024);

    String redirect = "308 Permanent Redirect\r\nLocation: " + baseUrl + "/new";
    try (CutOffServer old = new CutOffServer(redirect, redirect)) {
      assertEquals(200, SymbolUploadClient.upload(old.url(), file, "text/plain", Collections.emptyMap(), 10).statusCode);
    }
    assertTrue(received.get() > file.length());
  }

  /**
   * Verifies that a redirect is followed without waiting for its text, which may never come.
   */
  @Test
  public void followsARedirectWhoseTextNeverComes() throws Exception {
    ExecutorService threads = Executors.newCachedThreadPool();
    server.setExecutor(threads);
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      exchange.getResponseHeaders().add("Location", "/new");
      // Below 512 KB, closing the connection would take the JDK up to five seconds longer.
      exchange.sendResponseHeaders(307, 1024 * 1024);
      exchange.getResponseBody().flush();
      awaitTestOver();
    });
    server.createContext("/new", exchange -> {
      readAll(exchange);
      respond(exchange, 200, "ok");
    });
    server.start();
    try {
      assertEquals(200, SymbolUploadClient.upload(
          SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1024), "text/plain", Collections.emptyMap(), 3).statusCode);
    } finally {
      threads.shutdown();
    }
  }

  /**
   * Verifies that an upload is sent once more when the server asks for that, and that every other refusal stands.
   */
  @Test
  public void sendsTheUploadOnceMoreWhenTheServerAsksForIt() throws Exception {
    server.start();

    assertEquals("200 after 2", outcomeOf("408", "200"));
    assertEquals("200 after 2", outcomeOf("408 0", "200"));
    assertEquals("200 after 2", outcomeOf("503 0", "200"));
    assertEquals("200 after 2", outcomeOf("503 00", "200"));
    assertEquals("408 after 2", outcomeOf("408", "408"));
    assertEquals("503 after 2", outcomeOf("503 0", "503 0"));
    assertEquals("408 after 1", outcomeOf("408 5"));
    assertEquals("503 after 1", outcomeOf("503 5"));
    assertEquals("503 after 1", outcomeOf("503"));
  }

  /**
   * Verifies that spaces and umlauts in an address reach the server encoded, and that an address that is encoded
   * already stays as it is.
   */
  @Test
  public void encodesTheAddressItUploadsTo() throws Exception {
    List<String> paths = Collections.synchronizedList(new ArrayList<>());
    server.createContext("/", exchange -> {
      paths.add(exchange.getRequestURI().getRawPath());
      readAll(exchange);
      respond(exchange, 200, "ok");
    });
    // The server writes each of these characters as one byte.
    redirect("/moved", 307, new String("/new home/\"\u00f6|b\"".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1));
    server.start();
    File file = fileOfSize(1024);

    for (String base : new String[] { "/my server", "/my%20server", "/\u00f6l\u00e7\u00fcm", "/moved" }) {
      assertTrue(SymbolUploadClient.upload(
          SymbolUploadClient.endpointUrl(baseUrl + base), file, "text/plain", Collections.emptyMap(), 5).isSuccessful());
    }

    assertEquals(Arrays.asList(
        "/my%20server/i/crash_symbols/upload_symbol",
        "/my%20server/i/crash_symbols/upload_symbol",
        "/%C3%B6l%C3%A7%C3%BCm/i/crash_symbols/upload_symbol",
        "/new%20home/%22%C3%B6%7Cb%22"), paths);
  }

  /**
   * Verifies that an upload passes on the status of its answer, even when the text behind it breaks off or never
   * comes, and that a refusal is reported with the part of its text that came.
   */
  @Test
  public void judgesAnUploadByTheStatusOfItsAnswer() throws Exception {
    String chunked = "\r\nTransfer-Encoding: chunked\r\n\r\n";
    assertAnswer("HTTP/1.1 200 OK" + chunked + "20\r\n{}", 200, "");
    assertAnswer("HTTP/1.1 200 \u0423\u0441\u043f\u0435\u0445\r\nContent-Length: 0\r\n\r\n", 200, "");
    assertAnswer("HTTP/1.1 500 Internal Server Error" + chunked + "7\r\nno disk\r\n20\r\n", 500, "no disk");

    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      // Below 512 KB, closing the connection would take the JDK up to five seconds longer.
      exchange.sendResponseHeaders(200, 1024 * 1024);
      exchange.getResponseBody().flush();
      awaitTestOver();
    });
    server.start();
    assertTrue(SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1024), "text/plain", Collections.emptyMap(), 5).isSuccessful());
  }

  /**
   * Verifies that an upload waits for the final answer when the server sends interim ones first.
   */
  @Test
  public void waitsForTheAnswerBehindAnInterimOne() throws Exception {
    String interim = "HTTP/1.1 102 Processing\r\n\r\nHTTP/1.1 103 Early Hints\r\nLink: </style.css>\r\n\r\n";
    assertAnswer(interim + "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}", 200, "");
    assertAnswer(interim + "HTTP/1.1 403 Forbidden\r\nContent-Length: 6\r\n\r\nno app", 403, "no app");

    server.createContext("/new", exchange -> {
      readAll(exchange);
      respond(exchange, 200, "ok");
    });
    server.start();
    assertAnswer(interim + "HTTP/1.1 307 Temporary Redirect\r\nLocation: " + baseUrl + "/new\r\nContent-Length: 0\r\n\r\n", 200, "");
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
      respond(exchange, 200, "ok");
    });
    server.start();

    long begin = System.nanoTime();
    SymbolUploadClient.Result result = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), fileOfSize((long) steps * stepBytes), "text/plain", Collections.emptyMap(), 2);

    assertTrue(result.isSuccessful());
    assertTrue(System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(2));
  }

  /**
   * Verifies that a refusal whose text comes slowly, but keeps coming, is reported as a whole.
   */
  @Test
  public void waitsForARefusalThatComesSlowly() throws Exception {
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      exchange.sendResponseHeaders(500, 14);
      for (int i = 0; i < 14; i++) {
        exchange.getResponseBody().write('a' + i);
        exchange.getResponseBody().flush();
        pause(250);
      }
      exchange.close();
    });
    server.start();

    SymbolUploadClient.Result result = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1024), "text/plain", Collections.emptyMap(), 3);
    assertEquals(500, result.statusCode);
    assertEquals("abcdefghijklmn", result.body);
  }

  /**
   * Verifies that a refusal is reported, with what came of its text, when the server stops halfway through it.
   */
  @Test
  public void reportsARefusalThatStopsHalfway() throws Exception {
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      // Below 512 KB, closing the connection would take the JDK up to five seconds longer.
      exchange.sendResponseHeaders(500, 1024 * 1024);
      exchange.getResponseBody().write("no disk".getBytes(StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
      awaitTestOver();
    });
    server.start();

    SymbolUploadClient.Result result = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), fileOfSize(1024), "text/plain", Collections.emptyMap(), 2);
    assertEquals(500, result.statusCode);
    assertEquals("no disk", result.body);
  }

  /**
   * Verifies that connecting counts against the limit, and that the file is not sent after the upload failed.
   */
  @Test
  public void sendsNothingAfterTheUploadFailedWhileConnecting() throws Exception {
    AtomicInteger received = new AtomicInteger();
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      received.set(readAll(exchange).length);
      respond(exchange, 200, "too late");
    });
    server.start();

    ProxySelector original = ProxySelector.getDefault();
    SlowProxySelector slow = new SlowProxySelector();
    ProxySelector.setDefault(slow);
    try {
      assertNoProgressFailure(fileOfSize(1024), slow.answer::countDown);
    } finally {
      ProxySelector.setDefault(original);
    }
    assertEquals(0, received.get());
  }

  /**
   * Verifies that a refusal is reported even though the server closed the connection on the upload it refused.
   */
  @Test
  public void reportsTheRefusalOfAServerThatCutsTheUploadOff() throws Exception {
    for (String status : new String[] { "413 Request Entity Too Large", "301 Moved Permanently", "404 Not Found" }) {
      try (CutOffServer server = new CutOffServer(status, status)) {
        SymbolUploadClient.Result result = SymbolUploadClient.upload(
            server.url(), fileOfSize(32L * 1024 * 1024), "text/plain", Collections.emptyMap(), 10);

        assertEquals(Integer.parseInt(status.substring(0, 3)), result.statusCode);
        assertEquals("no", result.body);
        assertTrue("asked again", ON_WINDOWS || server.requests.size() == 1);
      }
      // The first answer got lost.
      try (CutOffServer server = new CutOffServer(null, "100 Continue\r\n\r\nHTTP/1.1 " + status)) {
        SymbolUploadClient.Result result = SymbolUploadClient.upload(
            server.url(), fileOfSize(32L * 1024 * 1024), "text/plain", Collections.emptyMap(), 10);

        assertEquals(Integer.parseInt(status.substring(0, 3)), result.statusCode);
        assertEquals("no", result.body);
        assertFalse(server.requests.get(0).contains("Expect: 100-continue"));
        assertTrue(server.requests.get(1).contains("Expect: 100-continue"));
      }
    }
  }

  /**
   * Verifies that an upload that is cut off for no stated reason is reported as such, with how far it came.
   */
  @Test
  public void reportsAConnectionTheServerClosesWithoutARefusal() throws Exception {
    long tooMuchToBuffer = 32L * 1024 * 1024;
    String sending = "the connection closed before the whole file was sent (";
    assertCutOff(new CutOffServer(null, null, null), tooMuchToBuffer, sending);
    assertCutOff(new CutOffServer(null, "417 Expectation Failed"), tooMuchToBuffer, sending);
    assertCutOff(new CutOffServer("200 OK", "200 OK"), tooMuchToBuffer, sending);
    try (ServerSocket listener = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
      takeWithoutAnswer(listener);
      SymbolUploadClient.upload("http://127.0.0.1:" + listener.getLocalPort() + "/", fileOfSize(1024), "text/plain", Collections.emptyMap(), 5);
      fail("expected the missing answer to fail the upload");
    } catch (IOException e) {
      assertEquals("the server did not answer properly (the connection closed too early)", e.getMessage());
    }
  }

  /**
   * Verifies the upload of a file whose name was typed with a space at the end. Windows finds the file, but has no
   * {@link java.nio.file.Path} for such a name.
   */
  @Test
  public void uploadsAFileWithASpaceAfterItsName() throws Exception {
    temp.newFile("mapping.txt");
    File typed = new File(temp.getRoot(), "mapping.txt ");
    // Outside Windows this is the name of another file. On Windows newer Java versions, such as 25, find none.
    Assume.assumeTrue(typed.exists() || !ON_WINDOWS && typed.createNewFile());
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      respond(exchange, 200, "");
    });
    server.start();

    assertEquals(200, SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl), typed, "text/plain", Collections.emptyMap(), 5).statusCode);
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
   * Uploads to a server that takes the upload and sends {@code answer} as it is, which {@link HttpServer} does not
   * do. Expects the upload to end with {@code statusCode} and {@code text}.
   */
  private void assertAnswer(String answer, int statusCode, String text) throws Exception {
    try (ServerSocket listener = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
      Thread thread = new Thread(() -> {
        try (Socket socket = listener.accept()) {
          readUpTo("--\r\n", socket.getInputStream());
          socket.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
          // The test sees the missing answer.
        }
      });
      thread.setDaemon(true);
      thread.start();

      SymbolUploadClient.Result result = SymbolUploadClient.upload("http://127.0.0.1:" + listener.getLocalPort() + "/", fileOfSize(16), "text/plain", Collections.emptyMap(), 5);
      assertEquals(statusCode, result.statusCode);
      assertEquals(text, result.body);
    }
  }

  /**
   * Uploads {@code bytes} to {@code server} and expects a failure whose message starts with {@code text}.
   */
  private void assertCutOff(CutOffServer server, long bytes, String text) throws IOException {
    try (CutOffServer open = server) {
      SymbolUploadClient.upload(open.url(), fileOfSize(bytes), "text/plain", Collections.emptyMap(), 10);
      fail("expected the closed connection to fail the upload");
    } catch (IOException e) {
      assertTrue(e.getMessage(), e.getMessage().startsWith(text));
    }
  }

  /**
   * Uploads {@code file} with a limit of one second and expects the failure of an upload that is stuck.
   */
  private void assertNoProgressFailure(File file) throws Exception {
    assertNoProgressFailure(file, () -> { });
  }

  /**
   * Uploads {@code file} with a limit of one second and expects the failure of an upload that is stuck. Runs
   * {@code afterwards}, then expects the threads of the upload to end without an exception of their own.
   */
  private void assertNoProgressFailure(File file, Runnable afterwards) throws Exception {
    List<Throwable> uncaught = Collections.synchronizedList(new ArrayList<>());
    Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> uncaught.add(failure));
    long begin = System.nanoTime();
    try {
      SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(baseUrl), file, "text/plain", Collections.emptyMap(), 1);
      fail("expected the stuck upload to fail");
    } catch (SocketTimeoutException e) {
      assertEquals("no progress for 1 s, the limit set by countly { uploadTimeout }", e.getMessage());
    }
    long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - begin);
    assertTrue("the upload failed after " + seconds + " s", seconds < 5);

    afterwards.run();
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      if (thread.getName().startsWith("countly-symbol-upload")) {
        thread.join(TimeUnit.SECONDS.toMillis(30));
        assertFalse(thread.getName() + " is still running", thread.isAlive());
      }
    }
    assertEquals(Collections.emptyList(), uncaught);
  }

  /**
   * Lets the test server answer uploads to the server address {@code base} with {@code status} and the
   * target {@code location}.
   */
  private void redirect(String base, int status, String location) {
    server.createContext(base + "/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      exchange.getResponseHeaders().add("Location", location);
      exchange.sendResponseHeaders(status, -1);
      exchange.close();
    });
  }

  /**
   * Uploads to a server that gives {@code answers} in turn, each a status and the "Retry-After" that comes with
   * it, if any. Returns the status the upload ended with and how many requests that took.
   */
  private String outcomeOf(String... answers) throws IOException {
    AtomicInteger requests = new AtomicInteger();
    String base = "/" + String.join("-", answers).replace(' ', '.');
    server.createContext(base + "/i/crash_symbols/upload_symbol", exchange -> {
      readAll(exchange);
      String[] answer = answers[requests.getAndIncrement()].split(" ");
      if (answer.length > 1) {
        exchange.getResponseHeaders().add("Retry-After", answer[1]);
      }
      respond(exchange, Integer.parseInt(answer[0]), "answer");
    });
    int status = SymbolUploadClient.upload(
        SymbolUploadClient.endpointUrl(baseUrl + base), fileOfSize(1024), "text/plain", Collections.emptyMap(), 5).statusCode;
    return status + " after " + requests.get();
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
   * Holds every connection back until {@code answer} is counted down.
   */
  private static final class SlowProxySelector extends ProxySelector {
    final CountDownLatch answer = new CountDownLatch(1);

    /**
     * Waits, then lets the connection go to the server directly.
     */
    @Override
    public List<Proxy> select(URI uri) {
      try {
        answer.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return Collections.singletonList(Proxy.NO_PROXY);
    }

    /**
     * Never called, since no proxy is ever selected.
     */
    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
    }
  }

  /**
   * Lets the first upload to {@code listener} arrive as a whole, then closes its connection without an answer.
   */
  private static void takeWithoutAnswer(ServerSocket listener) {
    Thread thread = new Thread(() -> {
      try (Socket socket = listener.accept()) {
        readUpTo("--\r\n", socket.getInputStream());
        listener.close();
      } catch (IOException ignored) {
        // The test sees the missing answer.
      }
    });
    thread.setDaemon(true);
    thread.start();
  }

  /**
   * A server that answers from the headers alone and then closes the connection on the body, which
   * {@link HttpServer} cannot do. It gives one status per connection, or none when that is null, and stops
   * listening after the last.
   */
  private static final class CutOffServer implements AutoCloseable {
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final ServerSocket listener = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));

    /**
     * Starts a server that answers with each of {@code statuses} in turn.
     */
    CutOffServer(String... statuses) throws IOException {
      Thread thread = new Thread(() -> {
        try (ServerSocket open = listener) {
          for (String status : statuses) {
            answer(open, status);
          }
        } catch (IOException ignored) {
          // The test sees the missing answer.
        }
      });
      thread.setDaemon(true);
      thread.start();
    }

    /**
     * Takes one connection from {@code open}, keeps its headers, answers with {@code status} and closes it.
     */
    private void answer(ServerSocket open, String status) throws IOException {
      try (Socket socket = open.accept()) {
        requests.add(readUpTo("\r\n\r\n", socket.getInputStream()));
        if (status != null) {
          socket.getOutputStream().write(("HTTP/1.1 " + status + "\r\nContent-Length: 2\r\nConnection: close\r\n\r\nno").getBytes(StandardCharsets.UTF_8));
        }
      }
    }

    /**
     * Returns the address to upload to.
     */
    String url() {
      return "http://127.0.0.1:" + listener.getLocalPort() + "/i/crash_symbols/upload_symbol";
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
   * Reads {@code in} up to the first {@code end}, or to its own end, and returns what came.
   */
  private static String readUpTo(String end, InputStream in) throws IOException {
    StringBuilder text = new StringBuilder();
    for (int read = in.read(); read != -1; read = text.indexOf(end) < 0 ? in.read() : -1) {
      text.append((char) read);
    }
    return text.toString();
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
