package ly.count.android.plugins;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/**
 * A request over plain http to one address of a server. Java's own connection always goes to the first address of a
 * name. It could take another one for a proxy, but a proxy is asked for the whole URL instead of the path, and not
 * every Countly server takes an upload that way.
 */
final class AddressConnection extends HttpURLConnection {
  private final InetSocketAddress address;
  private final Socket socket = new Socket(Proxy.NO_PROXY);
  private final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private final ByteArrayOutputStream smallBody = new ByteArrayOutputStream();
  private InputStream in;

  /**
   * Creates a request for {@code url} that goes to {@code address}, without connecting yet.
   */
  AddressConnection(URL url, InetSocketAddress address) {
    super(url);
    this.address = address;
  }

  /**
   * Connects and sends the head of the request, and the body as well when it was written without a stated length.
   */
  @Override
  public void connect() throws IOException {
    if (connected) {
      return;
    }
    long length = isStreamed() ? Math.max(fixedContentLength, fixedContentLengthLong) : smallBody.size();
    String path = url.getFile().startsWith("/") ? url.getFile() : "/" + url.getFile();
    String port = url.getPort() < 0 || url.getPort() == url.getDefaultPort() ? "" : ":" + url.getPort();
    StringBuilder head = new StringBuilder(256);
    head.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: ").append(url.getHost()).append(port)
        .append("\r\nConnection: close\r\nContent-Length: ").append(length).append("\r\n");
    getRequestProperties().forEach((name, values) -> head.append(name).append(": ").append(values.get(0)).append("\r\n"));
    socket.connect(address, getConnectTimeout());
    socket.setSoTimeout(getReadTimeout());
    connected = true;
    socket.getOutputStream().write(head.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
    smallBody.writeTo(socket.getOutputStream());
    in = new BufferedInputStream(socket.getInputStream());
  }

  /**
   * Returns whether the length of the body was stated up front, so that it goes to the server as it is written.
   */
  private boolean isStreamed() {
    return fixedContentLength >= 0 || fixedContentLengthLong >= 0;
  }

  /**
   * Returns where to write the body. A request with an "Expect" header fails here when the server answers it
   * without asking for the body.
   */
  @Override
  public OutputStream getOutputStream() throws IOException {
    if (!isStreamed()) {
      return smallBody;
    }
    boolean asksFirst = !connected && getRequestProperty("Expect") != null;
    connect();
    if (asksFirst && readHead() != 100) {
      throw new ProtocolException("the server did not ask for the body");
    }
    return new FilterOutputStream(socket.getOutputStream()) {
      /**
       * Writes the bytes at once, not one by one.
       */
      @Override
      public void write(byte[] bytes, int offset, int length) throws IOException {
        out.write(bytes, offset, length);
      }

      /**
       * Leaves the connection open, since the answer still has to come over it.
       */
      @Override
      public void close() throws IOException {
        flush();
      }
    };
  }

  /**
   * Returns the status of the final answer. Interim ones, such as a 103, are passed over.
   */
  @Override
  public int getResponseCode() throws IOException {
    connect();
    while (responseCode < HTTP_OK) {
      readHead();
    }
    return responseCode;
  }

  /**
   * Reads the head of the next answer and returns its status.
   */
  private int readHead() throws IOException {
    String status = readLine();
    if (!status.matches("HTTP/1\\.[01] \\d{3}.*")) {
      throw new ProtocolException("not an HTTP answer: " + status);
    }
    responseCode = Integer.parseInt(status.substring(9, 12));
    headers.clear();
    for (String line = readLine(); !line.isEmpty(); line = readLine()) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        headers.put(line.substring(0, colon), line.substring(colon + 1).trim());
      }
    }
    return responseCode;
  }

  /**
   * Reads one line and returns it without its end.
   */
  private String readLine() throws IOException {
    StringBuilder line = new StringBuilder();
    for (int c = in.read(); c != '\n'; c = in.read()) {
      if (c < 0) {
        throw new EOFException("no complete answer came");
      }
      if (c != '\r') {
        line.append((char) c);
      }
    }
    return line.toString();
  }

  /**
   * Returns the header {@code name} of the answer, or null when it has none.
   */
  @Override
  public String getHeaderField(String name) {
    return headers.get(name);
  }

  /**
   * Returns the text of the answer.
   */
  @Override
  public InputStream getInputStream() {
    return new Text();
  }

  /**
   * Returns the text of the answer, as {@link #getInputStream()} does.
   */
  @Override
  public InputStream getErrorStream() {
    return new Text();
  }

  /**
   * Returns {@code false}, since the request goes to the server itself.
   */
  @Override
  public boolean usingProxy() {
    return false;
  }

  /**
   * Closes the connection.
   */
  @Override
  public void disconnect() {
    try {
      socket.close();
    } catch (IOException ignored) {
      // It is of no more use either way.
    }
  }

  /**
   * The text of the answer. It ends where its length or its last chunk says so, or else with the connection.
   */
  private final class Text extends InputStream {
    private long left;
    private boolean last;

    /**
     * Returns the next byte, or -1 at the end.
     */
    @Override
    public int read() throws IOException {
      if (left == 0 && !last) {
        String length = headers.get("Content-Length");
        if ("chunked".equalsIgnoreCase(headers.get("Transfer-Encoding"))) {
          left = readChunkSize();
          last = left == 0;
        } else {
          left = length == null ? Long.MAX_VALUE : parse(length, 10);
          last = true;
        }
      }
      return left-- > 0 ? in.read() : -1;
    }

    /**
     * Reads the line that starts a chunk. The line end that closes the chunk before it comes first.
     */
    private long readChunkSize() throws IOException {
      String line = readLine();
      return parse((line.isEmpty() ? readLine() : line).split(";")[0], 16);
    }

    /**
     * Returns the number that {@code digits} stands for.
     */
    private long parse(String digits, int radix) throws IOException {
      try {
        return Long.parseLong(digits.trim(), radix);
      } catch (NumberFormatException e) {
        throw (IOException) new ProtocolException("not a length: " + digits).initCause(e);
      }
    }
  }
}
