package ly.count.android.plugins;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;

/**
 * Uploads symbol files and metadata to Countly's {@code /i/crash_symbols/upload_symbol} endpoint
 * as {@code multipart/form-data} over {@link HttpURLConnection} using fixed-length streaming.
 */
final class SymbolUploadClient {
  static final int DEFAULT_CONNECT_TIMEOUT_MS = 30_000;
  static final int DEFAULT_READ_TIMEOUT_MS = 300_000;
  private static final int MAX_REDIRECTS = 5;
  private static final int BUFFER_SIZE = 8192;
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
   * Streams {@code symbolFile} and {@code fields} to {@code url} with default timeouts.
   */
  static Result upload(String url, File symbolFile, String contentType, Map<String, String> fields) throws IOException {
    return upload(url, symbolFile, contentType, fields, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
  }

  /**
   * Streams {@code symbolFile} and {@code fields} to {@code url} as {@code multipart/form-data},
   * replaying same-host 307 and 308 redirects up to {@value #MAX_REDIRECTS} hops.
   */
  static Result upload(
      String url,
      File symbolFile,
      String contentType,
      Map<String, String> fields,
      int connectTimeoutMs,
      int readTimeoutMs
  ) throws IOException {
    URL current = new URL(url);
    for (int hop = 0; ; hop++) {
      String boundary = "countly-" + UUID.randomUUID().toString();
      byte[] preamble = buildFilePreamble(boundary, symbolFile.getName(), contentType);
      byte[] epilogue = buildFieldsAndClosing(boundary, fields);
      long contentLength = preamble.length + symbolFile.length() + epilogue.length;

      HttpURLConnection conn = (HttpURLConnection) current.openConnection();
      // Fixed-length streaming sends Content-Length without buffering large .tar.gz archives in heap,
      // and disables automatic redirect handling so 307/308 redirects can re-stream from disk.
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(connectTimeoutMs);
      conn.setReadTimeout(readTimeoutMs);
      conn.setUseCaches(false);
      conn.setDoInput(true);
      conn.setDoOutput(true);
      conn.setRequestMethod("POST");
      conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
      conn.setFixedLengthStreamingMode(contentLength);

      try {
        try (OutputStream out = conn.getOutputStream()) {
          out.write(preamble);
          try (InputStream in = Files.newInputStream(symbolFile.toPath())) {
            byte[] buffer = new byte[BUFFER_SIZE];
            for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
              out.write(buffer, 0, read);
            }
          }
          out.write(epilogue);
          out.flush();
        }

        int status = conn.getResponseCode();
        if ((status == 307 || status == 308) && hop < MAX_REDIRECTS) {
          String location = conn.getHeaderField("Location");
          if (location != null && !location.isEmpty()) {
            URL next = new URL(current, location);
            if (isSameHostHttp(current, next)) {
              readBody(conn, status);
              current = next;
              continue;
            }
          }
        }
        return new Result(status, readBody(conn, status));
      } finally {
        conn.disconnect();
      }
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
  private static String readBody(HttpURLConnection conn, int status) throws IOException {
    InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
    if (stream == null) {
      return "";
    }
    try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[BUFFER_SIZE];
      for (int read = in.read(buffer); read != -1; read = in.read(buffer)) {
        out.write(buffer, 0, read);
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
