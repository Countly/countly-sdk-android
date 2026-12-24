package ly.count.android.plugins;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.IDN;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.gradle.api.GradleException;

/**
 * Uploads symbol files and metadata to Countly's {@code /i/crash_symbols/upload_symbol} endpoint
 * as {@code multipart/form-data} over {@link HttpURLConnection} using fixed-length streaming.
 */
final class SymbolUploadClient {
  static final int DEFAULT_TIMEOUT_SECONDS = 300;
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_GRACE_MS = 2_000;
  private static final int REFUSAL_WAIT_MS = 10_000;
  private static final int HTTP_TEMPORARY_REDIRECT = 307;
  private static final int HTTP_PERMANENT_REDIRECT = 308;
  private static final int HTTP_EXPECTATION_FAILED = 417;
  private static final int MAX_FOLLOW_UPS = 20;
  private static final int BUFFER_SIZE = 8192;
  private static final String USER_AGENT = "countly-sdk-plugin";
  private static final String CRLF = "\r\n";

  /**
   * What the server answered: the HTTP status code and, when it refused the upload, the text it gave.
   */
  static final class Result {
    final int statusCode;
    final String body;
    private final URL next;

    /**
     * Creates the result of an answer. {@code next} is where the server wants the upload sent instead, or null
     * when the answer is final.
     */
    Result(int statusCode, String body, URL next) {
      this.statusCode = statusCode;
      this.body = body;
      this.next = next;
    }

    /**
     * Returns {@code true} when the server answered with a 2xx HTTP status code.
     */
    boolean isSuccessful() {
      return statusCode >= 200 && statusCode < 300;
    }
  }

  /**
   * Raised when the connection ends before the upload is over.
   */
  private static final class CutOffException extends IOException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the failure of a connection that ended before {@code missing} had happened.
     */
    CutOffException(String missing, IOException cause) {
      super("the connection closed before " + missing + " (" + cause.getMessage() + ")", cause);
    }
  }

  /**
   * The body of an upload: the symbol file and the fields as {@code multipart/form-data}.
   */
  private static final class Form {
    final String boundary = "countly-" + UUID.randomUUID().toString();
    final byte[] preamble;
    final File file;
    final byte[] epilogue;

    /**
     * Frames {@code file} and {@code fields}.
     */
    Form(File file, String contentType, Map<String, String> fields) {
      this.file = file;
      preamble = buildFilePreamble(boundary, file.getName(), contentType);
      epilogue = buildFieldsAndClosing(boundary, fields);
    }

    /**
     * Returns the size of the whole body in bytes.
     */
    long length() {
      return preamble.length + file.length() + epilogue.length;
    }
  }

  /**
   * What the thread that runs an upload shares with the thread that waits for it: when the upload counts
   * as stuck, the connection it uses, and whether it was given up.
   */
  private static final class Progress {
    private final long limitMs;
    private final AtomicLong stuckAt = new AtomicLong();
    private final AtomicReference<HttpURLConnection> connection = new AtomicReference<>();
    private final AtomicBoolean givenUp = new AtomicBoolean();

    /**
     * Starts the clock of an upload that may go {@code timeoutSeconds} without progress.
     */
    Progress(int timeoutSeconds) {
      limitMs = TimeUnit.SECONDS.toMillis(timeoutSeconds);
      restartClock();
    }

    /**
     * Gives the upload its full limit again.
     */
    private void restartClock() {
      stuckAt.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs));
    }

    /**
     * Notes that the upload moved on. Throws once the upload was given up, so that it ends here.
     */
    void advance() throws InterruptedIOException {
      if (givenUp.get()) {
        throw new InterruptedIOException("the upload was given up");
      }
      restartClock();
    }

    /**
     * Notes that the upload goes on over {@code conn}.
     */
    void use(HttpURLConnection conn) throws InterruptedIOException {
      connection.set(conn);
      advance();
    }

    /**
     * Returns how long the upload may still go without progress, zero or less when it is stuck.
     */
    long nanosLeft() {
      return stuckAt.get() - System.nanoTime();
    }

    /**
     * Returns how long a read may block: longer than the limit, so that the limit is what gets reported,
     * but not forever, so that an upload that was given up ends.
     */
    int readTimeoutMs() {
      return (int) Math.min(limitMs + READ_GRACE_MS, Integer.MAX_VALUE);
    }

    /**
     * Returns how long to wait for a refusal, short enough to be over before the upload counts as stuck.
     */
    int refusalWaitMs() {
      return (int) Math.min(limitMs / 3, REFUSAL_WAIT_MS);
    }

    /**
     * Ends the upload. Closes its connection in the background, since that can block as long as the upload does.
     */
    void giveUp() {
      givenUp.set(true);
      HttpURLConnection conn = connection.get();
      if (conn != null) {
        // A FutureTask keeps the exception the JDK can throw when the upload closes its connection at the same time.
        startDaemon(new FutureTask<>(conn::disconnect, null), "countly-symbol-upload-close");
      }
    }
  }

  /**
   * Prevents instantiation of this static utility class.
   */
  private SymbolUploadClient() {
  }

  /**
   * Builds the symbol upload endpoint URL from the configured Countly server base URL. Forgives what is easily typed
   * wrong or read along from a file: line ends, backslashes, and too few or too many slashes after the scheme.
   */
  static String endpointUrl(String server) {
    String base = server.replaceAll("[\t\n\f\r]", "").trim().replace('\\', '/').replaceFirst("^(?i)(https?):/*", "$1://");
    return (base.endsWith("/") ? base : base + "/") + "i/crash_symbols/upload_symbol";
  }

  /**
   * Fails the task {@code taskName} when its limit leaves an upload no time.
   */
  static void requireTimeout(String taskName, int timeoutSeconds) {
    if (timeoutSeconds < 1) {
      throw new GradleException(taskName + ": countly { uploadTimeout } is " + timeoutSeconds + ", but it has to be at least 1 second.");
    }
  }

  /**
   * Streams {@code symbolFile} and {@code fields} to {@code url} as {@code multipart/form-data}. The
   * upload as a whole may take as long as it needs, but it fails with a {@link SocketTimeoutException}
   * when the server takes no more of it, or does not answer, for {@code timeoutSeconds}.
   */
  static Result upload(String url, File symbolFile, String contentType, Map<String, String> fields, int timeoutSeconds) throws IOException {
    if (!symbolFile.canRead()) {
      throw new IOException("cannot read " + symbolFile);
    }
    Progress progress = new Progress(timeoutSeconds);
    Form form = new Form(symbolFile, contentType, fields);
    FutureTask<Result> transfer = new FutureTask<>(() -> send(url, form, progress));
    // On a thread of its own, since nothing ends a blocked socket write: closing a TLS socket waits for that write.
    startDaemon(transfer, "countly-symbol-upload");
    try {
      for (long left = progress.nanosLeft(); left > 0; left = progress.nanosLeft()) {
        try {
          return transfer.get(left, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ignored) {
          // The loop goes on when the upload has moved on in the meantime.
        }
      }
      throw new SocketTimeoutException("no progress for " + timeoutSeconds + " s, the limit set by countly { uploadTimeout }");
    } catch (ExecutionException e) {
      throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw (IOException) new InterruptedIOException("the upload was interrupted").initCause(e);
    } finally {
      if (!transfer.isDone()) {
        progress.giveUp();
      }
    }
  }

  /**
   * Runs {@code work} on a new thread that does not keep the JVM alive.
   */
  private static void startDaemon(Runnable work, String name) {
    Thread thread = new Thread(work, name);
    thread.setDaemon(true);
    thread.start();
  }

  /**
   * Sends {@code form} to {@code url}, and again when the answer asks for that, up to {@value #MAX_FOLLOW_UPS} times.
   */
  private static Result send(String url, Form form, Progress progress) throws IOException {
    Result result = sendTo(requestUrl(null, url), 0, form, progress);
    for (int followUps = 0; result.next != null && followUps < MAX_FOLLOW_UPS; followUps++) {
      result = sendTo(result.next, result.statusCode, form, progress);
    }
    return result;
  }

  /**
   * Sends {@code form} to {@code url} over the first route that gets it there. {@code lastStatus} is the status
   * that led here, or 0.
   */
  private static Result sendTo(URL url, int lastStatus, Form form, Progress progress) throws IOException {
    IOException failure = null;
    for (UploadRoutes.Route route : UploadRoutes.to(url)) {
      try {
        return sendOver(route, form, lastStatus, url, progress);
      } catch (IOException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    throw failure;
  }

  /**
   * Sends {@code form} over {@code route} and returns the answer, also one that came before the whole file was sent.
   */
  private static Result sendOver(UploadRoutes.Route route, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    HttpURLConnection conn = prepareRequest(route, form.boundary, progress);
    // Streams the file from disk with its length stated up front, so a large one is never held in memory.
    conn.setFixedLengthStreamingMode(form.length());
    try {
      Result result = readAnswer(conn, exchange(conn, form, progress), lastStatus, url, progress);
      if (result.statusCode == HttpURLConnection.HTTP_UNAUTHORIZED && result.body.isEmpty()) {
        // Java drops the text of a 401 when the request was streamed.
        Result withText = sendFields(route, form, lastStatus, url, progress);
        return withText != null && withText.statusCode == result.statusCode ? withText : result;
      }
      return result;
    } catch (CutOffException e) {
      Result lost = askForLostAnswer(route, form, lastStatus, url, progress);
      if (lost == null) {
        throw e;
      }
      return lost;
    } finally {
      conn.disconnect();
    }
  }

  /**
   * Prepares a request over {@code route} for a body with {@code boundary} in it, without connecting yet.
   */
  private static HttpURLConnection prepareRequest(UploadRoutes.Route route, String boundary, Progress progress) throws IOException {
    HttpURLConnection conn = route.open();
    // Java cannot follow a redirect with a streamed body, since the file has to be read from disk again.
    conn.setInstanceFollowRedirects(false);
    conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
    conn.setReadTimeout(progress.readTimeoutMs());
    conn.setUseCaches(false);
    conn.setDoInput(true);
    conn.setDoOutput(true);
    conn.setRequestMethod("POST");
    // Cloudflare's browser check refuses the default one of Java 8, for example "Java/1.8.0_392".
    conn.setRequestProperty("User-Agent", USER_AGENT);
    conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
    progress.use(conn);
    return conn;
  }

  /**
   * Prepares a request that only asks what the server had to say about an upload, so it does not wait long.
   */
  private static HttpURLConnection prepareQuestion(UploadRoutes.Route route, String boundary, Progress progress) throws IOException {
    HttpURLConnection conn = prepareRequest(route, boundary, progress);
    conn.setConnectTimeout(progress.refusalWaitMs());
    conn.setReadTimeout(progress.refusalWaitMs());
    return conn;
  }

  /**
   * Sends the body over {@code conn} and returns the status the server answers with. Throws a
   * {@link CutOffException} when the connection ends before that, and other failures as they are.
   */
  private static int exchange(HttpURLConnection conn, Form form, Progress progress) throws IOException {
    try (InputStream in = Files.newInputStream(form.file.toPath()); OutputStream out = conn.getOutputStream()) {
      progress.advance();
      write(out, form.preamble, form.preamble.length, progress);
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
        write(out, buffer, read, progress);
      }
      write(out, form.epilogue, form.epilogue.length, progress);
    }
    int status;
    try {
      status = conn.getResponseCode();
      if (status / 100 == 1) {
        status = readFinalStatus(conn.getInputStream());
      }
    } catch (IOException e) {
      throw new CutOffException("the server answered", e);
    }
    progress.advance();
    return status;
  }

  /**
   * Returns the status of the answer that follows an interim one, such as a 103. Java before 21 takes the interim
   * answer for the final one, and gives the final one as its text.
   */
  private static int readFinalStatus(InputStream text) throws IOException {
    BufferedReader lines = new BufferedReader(new InputStreamReader(text, StandardCharsets.UTF_8));
    for (String line = lines.readLine(); line != null; line = lines.readLine()) {
      if (line.matches("HTTP/1\\.[01] [2-5]\\d\\d.*")) {
        return Integer.parseInt(line.substring(9, 12));
      }
    }
    throw new EOFException("only an interim answer came");
  }

  /**
   * Writes the first {@code length} of {@code bytes} to the connection behind {@code out}.
   */
  private static void write(OutputStream out, byte[] bytes, int length, Progress progress) throws IOException {
    try {
      out.write(bytes, 0, length);
    } catch (IOException e) {
      throw new CutOffException("the whole file was sent", e);
    }
    progress.advance();
  }

  /**
   * Returns the result of the answer over {@code conn}, whose status is {@code status}.
   */
  private static Result readAnswer(HttpURLConnection conn, int status, int lastStatus, URL url, Progress progress) throws IOException {
    URL next = nextTarget(conn, status, lastStatus, url);
    return new Result(status, readRefusal(conn, status, progress), next);
  }

  /**
   * Returns where the upload has to be sent next, or null when the answer is final. A 307 or 308 points to
   * another address. A 408, or a 503 with "Retry-After: 0", asks for one more try at the same one.
   */
  private static URL nextTarget(HttpURLConnection conn, int status, int lastStatus, URL current) throws IOException {
    if (status == HTTP_TEMPORARY_REDIRECT || status == HTTP_PERMANENT_REDIRECT) {
      String location = conn.getHeaderField("Location");
      if (location == null || location.isEmpty()) {
        return null;
      }
      // Java reads headers as ISO 8859-1, servers write addresses in UTF-8.
      URL next = requestUrl(current, new String(location.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
      return next.getProtocol().startsWith("http") ? next : null;
    }
    boolean timedOut = status == HttpURLConnection.HTTP_CLIENT_TIMEOUT;
    if (status == lastStatus || !timedOut && status != HttpURLConnection.HTTP_UNAVAILABLE) {
      return null;
    }
    String retryAfter = conn.getHeaderField("Retry-After");
    return "0".equals(retryAfter) || timedOut && retryAfter == null ? current : null;
  }

  /**
   * Returns the address that {@code location} means when seen from {@code base}, the way a request has to write
   * it: a host name in small letters and with umlauts in their ASCII form, and a path with spaces or umlauts
   * percent-encoded.
   */
  private static URL requestUrl(URL base, String location) throws IOException {
    URL url = new URL(base, location);
    StringBuilder file = new StringBuilder(location.length());
    for (byte b : url.getFile().getBytes(StandardCharsets.UTF_8)) {
      if (b > ' ' && b < 0x7F && "\"<>\\^`{|}".indexOf(b) < 0) {
        file.append((char) b);
      } else {
        file.append(String.format("%%%02X", b));
      }
    }
    return new URL(url.getProtocol(), IDN.toASCII(url.getHost()).toLowerCase(Locale.ROOT), url.getPort(), file.toString());
  }

  /**
   * Returns the answer that got lost when the server cut an upload off, or null when none can be found. A refusal
   * for the size only shows with the headers of the whole upload. Every other answer shows without the file as well,
   * but a 400 is about the missing file then.
   */
  private static Result askForLostAnswer(UploadRoutes.Route route, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    Result early = sendHeaders(route, form, lastStatus, url, progress);
    if (early != null) {
      return early;
    }
    Result answer = sendFields(route, form, lastStatus, url, progress);
    boolean found = answer != null && answer.statusCode >= HttpURLConnection.HTTP_MULT_CHOICE && answer.statusCode != HttpURLConnection.HTTP_BAD_REQUEST;
    return found ? answer : null;
  }

  /**
   * Returns the answer to the headers of the upload, or null when the server asks for the body or does not answer.
   * Sends them with "Expect: 100-continue", so that the server answers before there is a body to cut off. An upload
   * cannot ask that way itself: {@link HttpURLConnection} loses an answer that comes right behind the "100 Continue".
   */
  private static Result sendHeaders(UploadRoutes.Route route, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    HttpURLConnection conn = prepareQuestion(route, form.boundary, progress);
    conn.setFixedLengthStreamingMode(form.length());
    conn.setRequestProperty("Expect", "100-continue");
    try {
      int status = readEarlyStatus(conn);
      if (status < HttpURLConnection.HTTP_MULT_CHOICE || status == HTTP_EXPECTATION_FAILED) {
        return null;
      }
      return new Result(status, status == HttpURLConnection.HTTP_ENTITY_TOO_LARGE
          ? "the server does not accept a file this large"
          : "the server answered without taking the file", nextTarget(conn, status, lastStatus, url));
    } catch (IOException noAnswer) {
      return null;
    } finally {
      conn.disconnect();
    }
  }

  /**
   * Returns the answer to the fields of the upload without the file, or null when none comes. They are too small to
   * be streamed or cut off, so {@link HttpURLConnection} gives that answer with everything in it.
   */
  private static Result sendFields(UploadRoutes.Route route, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    HttpURLConnection conn = prepareQuestion(route, form.boundary, progress);
    try (OutputStream out = conn.getOutputStream()) {
      out.write(form.epilogue, CRLF.length(), form.epilogue.length - CRLF.length());
      return readAnswer(conn, conn.getResponseCode(), lastStatus, url, progress);
    } catch (IOException noAnswer) {
      return null;
    } finally {
      conn.disconnect();
    }
  }

  /**
   * Sends the headers of {@code conn} and returns the status the server gives them, 100 when it asks for the body.
   */
  private static int readEarlyStatus(HttpURLConnection conn) throws IOException {
    try {
      conn.getOutputStream();
      return 100;
    } catch (ProtocolException notContinue) {
      return conn.getResponseCode();
    }
  }

  /**
   * Builds the opening multipart boundary and headers preceding the streamed file bytes.
   */
  private static byte[] buildFilePreamble(String boundary, String fileName, String contentType) {
    String header = "--" + boundary + CRLF
        + "Content-Disposition: form-data; name=\"symbols\"; filename=\"" + escapeQuoted(fileName) + "\"" + CRLF
        + "Content-Type: " + contentType + CRLF
        + CRLF;
    return header.getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Builds the trailing CRLF after the file bytes, all text form fields, and the closing boundary.
   */
  private static byte[] buildFieldsAndClosing(String boundary, Map<String, String> fields) {
    StringBuilder sb = new StringBuilder(256);
    sb.append(CRLF);
    for (Map.Entry<String, String> entry : fields.entrySet()) {
      String value = entry.getValue() != null ? entry.getValue() : "";
      sb.append("--").append(boundary).append(CRLF)
          .append("Content-Disposition: form-data; name=\"").append(escapeQuoted(entry.getKey())).append('"').append(CRLF)
          .append(CRLF)
          .append(value).append(CRLF);
    }
    sb.append("--").append(boundary).append("--").append(CRLF);
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Escapes quotes and line breaks in multipart quoted-string parameters per RFC 7578.
   */
  private static String escapeQuoted(String value) {
    StringBuilder sb = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\n') {
        sb.append("%0A");
      } else if (c == '\r') {
        sb.append("%0D");
      } else if (c == '"') {
        sb.append("%22");
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  /**
   * Returns the text that came with a refusal, as much of it as arrives before the connection ends. Nobody needs
   * the text of a 2xx answer, so an upload that passed does not wait for it.
   */
  private static String readRefusal(HttpURLConnection conn, int status, Progress progress) {
    if (status / 100 == 2) {
      return "";
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (InputStream in = status < HttpURLConnection.HTTP_BAD_REQUEST ? conn.getInputStream() : conn.getErrorStream()) {
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in == null ? -1 : in.read(buffer); read != -1; read = in.read(buffer)) {
        out.write(buffer, 0, read);
        progress.advance();
      }
    } catch (IOException ignored) {
      // The status is what counts.
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }
}
