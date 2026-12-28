package ly.count.android.plugins;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
 * as {@code multipart/form-data}, straight from disk and with the length stated up front.
 */
final class SymbolUploadClient {
  static final int DEFAULT_TIMEOUT_SECONDS = 300;
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_GRACE_MS = 2_000;
  private static final int HTTP_TEMPORARY_REDIRECT = 307;
  private static final int HTTP_PERMANENT_REDIRECT = 308;
  private static final int HTTP_EXPECTATION_FAILED = 417;
  private static final int MAX_FOLLOW_UPS = 20;
  private static final int BUFFER_SIZE = 8192;
  private static final String CRLF = "\r\n";

  /**
   * Something that can be tried in several ways.
   */
  private interface Attempt<T> {
    /**
     * Tries it the given way.
     */
    Result by(T way) throws IOException;
  }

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
     * Creates the failure of an upload in which {@code what} happened because of {@code cause}.
     */
    CutOffException(String what, IOException cause) {
      super(what + " (" + cause.getMessage() + ")", cause);
    }
  }

  /**
   * The body of an upload: the symbol file and the fields as {@code multipart/form-data}.
   */
  private static final class Form {
    final String boundary = "countly-" + UUID.randomUUID().toString();
    final byte[] preamble;
    final File file;
    final long fileLength;
    final byte[] epilogue;

    /**
     * Frames {@code file} and {@code fields}.
     */
    Form(File file, String contentType, Map<String, String> fields) {
      this.file = file;
      fileLength = file.length();
      preamble = buildFilePreamble(boundary, file.getName(), contentType);
      epilogue = buildFieldsAndClosing(boundary, fields);
    }

    /**
     * Returns the type of the body, which names the boundary in it.
     */
    String contentType() {
      return "multipart/form-data; boundary=" + boundary;
    }

    /**
     * Returns the size of the whole body in bytes.
     */
    long length() {
      return preamble.length + fileLength + epilogue.length;
    }
  }

  /**
   * What the thread that runs an upload shares with the thread that waits for it: when the upload counts
   * as stuck, the connection it uses, and whether it was given up.
   */
  private static final class Progress {
    private final long limitMs;
    private final AtomicLong stuckAt = new AtomicLong();
    private final AtomicReference<UploadConnection> connection = new AtomicReference<>();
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
    void use(UploadConnection conn) throws InterruptedIOException {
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
     * Returns how long each step of connecting may take, short enough to leave time for the next address before
     * the upload counts as stuck.
     */
    int connectTimeoutMs() {
      return (int) Math.min(limitMs / 5 * 4, CONNECT_TIMEOUT_MS);
    }

    /**
     * Returns how long to wait for something that may never come, well before the upload counts as stuck.
     */
    int questionTimeoutMs() {
      return (int) Math.min(limitMs / 3, CONNECT_TIMEOUT_MS);
    }

    /**
     * Ends the upload by closing its connection.
     */
    void giveUp() {
      givenUp.set(true);
      UploadConnection conn = connection.get();
      if (conn != null) {
        conn.close();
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
    String base = UploadAddress.withTwoSlashes(UploadAddress.tidy(server));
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
    // On a thread of its own, since a socket write has no timeout.
    Thread thread = new Thread(transfer, "countly-symbol-upload");
    thread.setDaemon(true);
    thread.start();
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
   * Sends {@code form} to {@code url}, and again when the answer asks for that, up to {@value #MAX_FOLLOW_UPS} times.
   */
  private static Result send(String url, Form form, Progress progress) throws IOException {
    Result result = sendTo(UploadAddress.resolve(null, url), 0, form, progress);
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
    // The addresses of a proxy are only looked up when it is its turn, since a lookup can take long.
    return firstResult(UploadRoutes.proxiesFor(url), progress, proxy ->
        firstResult(UploadRoutes.through(proxy, url), progress, route -> sendOver(route, form, lastStatus, url, progress)));
  }

  /**
   * Returns the result of the first of {@code ways} that has one. Throws the failure of the first when none has.
   */
  private static <T> Result firstResult(List<T> ways, Progress progress, Attempt<T> attempt) throws IOException {
    IOException failure = null;
    for (T way : ways) {
      try {
        progress.advance();
        return attempt.by(way);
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
   * Sends {@code form} over {@code route} and returns the answer. When the connection ends without one, the server is
   * asked for it once more.
   */
  private static Result sendOver(UploadRoutes.Route route, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    CutOffException cutOff;
    try (UploadConnection conn = connect(route, url, progress)) {
      return exchange(conn, form, lastStatus, url, progress);
    } catch (CutOffException e) {
      cutOff = e;
    }
    // Windows throws an answer away when the connection breaks before it was read.
    try (UploadConnection conn = connect(route, url, progress)) {
      conn.askWithoutBody(form.contentType(), form.length(), progress.questionTimeoutMs());
      Result answer = readRefusalOf(conn, lastStatus, url, progress);
      // A 417 is only about the question.
      if (answer != null && answer.statusCode != HTTP_EXPECTATION_FAILED) {
        return answer;
      }
    } catch (IOException e) {
      cutOff.addSuppressed(e);
    }
    throw cutOff;
  }

  /**
   * Sends {@code form} over {@code conn} and returns the answer, also one that came before the whole file was sent.
   */
  private static Result exchange(UploadConnection conn, Form form, int lastStatus, URL url, Progress progress) throws IOException {
    try {
      sendForm(conn, form, progress);
    } catch (CutOffException e) {
      Result early = readRefusalOf(conn, lastStatus, url, progress);
      if (early == null) {
        throw e;
      }
      return early;
    }
    return readAnswer(conn, lastStatus, url, progress);
  }

  /**
   * Returns a connection to the server of {@code url} over {@code route} that is ready for a request.
   */
  private static UploadConnection connect(UploadRoutes.Route route, URL url, Progress progress) throws IOException {
    UploadConnection conn = new UploadConnection(url, route);
    try {
      progress.use(conn);
      conn.connect(progress.connectTimeoutMs());
      progress.advance();
      conn.openTunnel();
      progress.advance();
      conn.secure();
      progress.advance();
      return conn;
    } catch (IOException e) {
      conn.close();
      throw e;
    }
  }

  /**
   * Sends {@code form} over {@code conn}. Throws a {@link CutOffException} when the connection ends before that.
   */
  private static void sendForm(UploadConnection conn, Form form, Progress progress) throws IOException {
    // Not by its path, since Windows has none for a name with a space at the end, although it finds the file.
    try (RandomAccessFile in = new RandomAccessFile(form.file, "r")) {
      try {
        conn.startRequest(form.contentType(), form.length(), progress.readTimeoutMs());
      } catch (IOException e) {
        throw new CutOffException("the connection closed before the whole file was sent", e);
      }
      write(conn, form.preamble, form.preamble.length, progress);
      byte[] buffer = new byte[BUFFER_SIZE];
      long left = form.fileLength;
      while (left > 0) {
        int read = in.read(buffer, 0, (int) Math.min(left, buffer.length));
        if (read < 0) {
          throw new IOException(form.file + " became shorter during the upload");
        }
        write(conn, buffer, read, progress);
        left -= read;
      }
      write(conn, form.epilogue, form.epilogue.length, progress);
    }
  }

  /**
   * Sends the first {@code length} of {@code bytes} over {@code conn}.
   */
  private static void write(UploadConnection conn, byte[] bytes, int length, Progress progress) throws IOException {
    try {
      conn.write(bytes, length);
    } catch (IOException e) {
      throw new CutOffException("the connection closed before the whole file was sent", e);
    }
    progress.advance();
  }

  /**
   * Returns the answer that comes over {@code conn}. Throws a {@link CutOffException} when none comes.
   */
  private static Result readAnswer(UploadConnection conn, int lastStatus, URL url, Progress progress) throws IOException {
    int status;
    try {
      status = conn.readStatus();
    } catch (IOException e) {
      throw new CutOffException("the server did not answer properly", e);
    }
    progress.advance();
    URL next = nextTarget(conn, status, lastStatus, url);
    // The text of an answer that sends the upload on does not matter, and may never come.
    return new Result(status, next == null ? readRefusal(conn, status, progress) : "", next);
  }

  /**
   * Returns the answer of a server that did not take the whole upload, or null when it gives none. A 2xx is none,
   * since the server does not have the file.
   */
  private static Result readRefusalOf(UploadConnection conn, int lastStatus, URL url, Progress progress) throws IOException {
    try {
      Result answer = readAnswer(conn, lastStatus, url, progress);
      return answer.isSuccessful() ? null : answer;
    } catch (CutOffException noAnswer) {
      return null;
    }
  }

  /**
   * Returns where the upload has to be sent next, or null when the answer is final. A 307 or 308 points to
   * another address. A 408, or a 503 with "Retry-After: 0", asks for one more try at the same one.
   */
  private static URL nextTarget(UploadConnection conn, int status, int lastStatus, URL current) {
    if (status == HTTP_TEMPORARY_REDIRECT || status == HTTP_PERMANENT_REDIRECT) {
      String location = conn.header("Location");
      try {
        // Headers are read byte by byte, servers write addresses in UTF-8.
        return location == null ? null
            : UploadAddress.resolve(current, new String(location.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
      } catch (MalformedURLException notAServer) {
        return null;
      }
    }
    boolean timedOut = status == HttpURLConnection.HTTP_CLIENT_TIMEOUT;
    if (status == lastStatus || !timedOut && status != HttpURLConnection.HTTP_UNAVAILABLE) {
      return null;
    }
    String retryAfter = conn.header("Retry-After");
    boolean atOnce = retryAfter == null ? timedOut : retryAfter.matches("0+");
    return atOnce ? current : null;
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
   * Returns the text that came with a refusal, as much of it as arrives before the connection ends or goes silent.
   * Nobody needs the text of a 2xx answer, so an upload that passed does not wait for it.
   */
  private static String readRefusal(UploadConnection conn, int status, Progress progress) {
    if (status / 100 == 2) {
      return "";
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (InputStream in = conn.text(progress.questionTimeoutMs())) {
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
        out.write(buffer, 0, read);
        progress.advance();
      }
    } catch (IOException ignored) {
      // The status is what counts.
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }
}
