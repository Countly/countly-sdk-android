package ly.count.android.plugins;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
  private static final int CONNECT_TIMEOUT_MS = 30_000;
  private static final int READ_GRACE_MS = 2_000;
  private static final int REFUSAL_WAIT_MS = 10_000;
  private static final int HTTP_EXPECTATION_FAILED = 417;
  private static final int MAX_REDIRECTS = 5;
  private static final int BUFFER_SIZE = 8192;
  private static final String USER_AGENT = "countly-sdk-plugin";
  private static final String CRLF = "\r\n";

  /**
   * HTTP status code and UTF-8 response body returned by the upload endpoint.
   */
  static final class Result {
    final int statusCode;
    final String body;

    /**
     * Creates an upload result with the received HTTP status code and response body.
     */
    Result(int statusCode, String body) {
      this.statusCode = statusCode;
      this.body = body;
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
   * Builds the symbol upload endpoint URL from the configured Countly server base URL.
   */
  static String endpointUrl(String server) {
    return (server.endsWith("/") ? server : server + "/") + "i/crash_symbols/upload_symbol";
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
    FutureTask<Result> transfer = new FutureTask<>(() -> send(url, symbolFile, contentType, fields, progress));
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
   * Sends the request and reads the answer, replaying same-host 307 and 308 redirects up to
   * {@value #MAX_REDIRECTS} hops.
   */
  private static Result send(String url, File symbolFile, String contentType, Map<String, String> fields, Progress progress) throws IOException {
    URL current = new URL(url);
    for (int hop = 0; ; hop++) {
      String boundary = "countly-" + UUID.randomUUID().toString();
      byte[] preamble = buildFilePreamble(boundary, symbolFile.getName(), contentType);
      byte[] epilogue = buildFieldsAndClosing(boundary, fields);
      long contentLength = preamble.length + symbolFile.length() + epilogue.length;

      HttpURLConnection conn = prepareRequest(current, boundary, contentLength, progress);
      try {
        int status = exchange(conn, preamble, symbolFile, epilogue, progress);
        URL next = hop < MAX_REDIRECTS ? redirectTarget(conn, status, current) : null;
        String body = readBody(conn, status, progress);
        if (next == null) {
          return new Result(status, body);
        }
        current = next;
      } catch (CutOffException e) {
        Result refusal = askForRefusal(current, boundary, contentLength, progress);
        if (refusal == null) {
          throw e;
        }
        return refusal;
      } finally {
        conn.disconnect();
      }
    }
  }

  /**
   * Prepares a request to {@code url} with a body of {@code contentLength} bytes, without connecting yet.
   */
  private static HttpURLConnection prepareRequest(URL url, String boundary, long contentLength, Progress progress) throws IOException {
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    // Fixed-length streaming sends Content-Length without buffering large .tar.gz archives in heap,
    // and disables automatic redirect handling so 307/308 redirects can re-stream from disk.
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
    conn.setFixedLengthStreamingMode(contentLength);
    progress.use(conn);
    return conn;
  }

  /**
   * Sends the body over {@code conn} and returns the status the server answers with. Throws a
   * {@link CutOffException} when the connection ends before that, and other failures as they are.
   */
  private static int exchange(HttpURLConnection conn, byte[] preamble, File symbolFile, byte[] epilogue, Progress progress) throws IOException {
    try (InputStream in = Files.newInputStream(symbolFile.toPath()); OutputStream out = conn.getOutputStream()) {
      progress.advance();
      write(out, preamble, preamble.length, progress);
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
        write(out, buffer, read, progress);
      }
      write(out, epilogue, epilogue.length, progress);
    }
    int status;
    try {
      status = conn.getResponseCode();
    } catch (IOException e) {
      throw new CutOffException("the server answered", e);
    }
    progress.advance();
    return status;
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
   * Returns where a 307 or 308 answer sends the upload, or null for any other answer and for a target
   * on another host.
   */
  private static URL redirectTarget(HttpURLConnection conn, int status, URL current) throws IOException {
    String location = status == 307 || status == 308 ? conn.getHeaderField("Location") : null;
    if (location == null || location.isEmpty()) {
      return null;
    }
    URL next = new URL(current, location);
    return isSameHostHttp(current, next) ? next : null;
  }

  /**
   * Returns the refusal that got lost when the server cut an upload off, or null when there was none. Sends
   * the same headers again with "Expect: 100-continue", so that the server answers before there is a body to
   * cut off. An upload cannot ask that way itself: {@link HttpURLConnection} loses an answer that comes
   * right behind the "100 Continue".
   */
  private static Result askForRefusal(URL url, String boundary, long contentLength, Progress progress) throws IOException {
    HttpURLConnection conn = prepareRequest(url, boundary, contentLength, progress);
    conn.setRequestProperty("Expect", "100-continue");
    conn.setConnectTimeout(progress.refusalWaitMs());
    conn.setReadTimeout(progress.refusalWaitMs());
    int status;
    try {
      status = readEarlyStatus(conn);
    } catch (IOException noAnswer) {
      return null;
    } finally {
      conn.disconnect();
    }
    if (status < HttpURLConnection.HTTP_MULT_CHOICE || status == HTTP_EXPECTATION_FAILED) {
      return null;
    }
    return new Result(status, status == HttpURLConnection.HTTP_ENTITY_TOO_LARGE
        ? "the server does not accept a file this large"
        : "the server answered without taking the file");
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
   * Reads the response or error stream of {@code conn} as a UTF-8 string.
   */
  private static String readBody(HttpURLConnection conn, int status, Progress progress) throws IOException {
    InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
    if (stream == null) {
      return "";
    }
    try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
        out.write(buffer, 0, read);
        progress.advance();
      }
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  /**
   * Checks that a redirect target uses HTTP(S) on the same host before re-sending the app key and symbols.
   */
  private static boolean isSameHostHttp(URL from, URL to) {
    String protocol = to.getProtocol();
    if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
      return false;
    }
    return from.getHost() != null && from.getHost().equalsIgnoreCase(to.getHost());
  }
}
