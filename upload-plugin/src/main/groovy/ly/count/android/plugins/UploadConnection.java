package ly.count.android.plugins;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A single HTTP/1.1 POST over a connection of its own. {@link java.net.HttpURLConnection} does not fit an upload: it
 * only tries the first address of a name, gives no answer once the server has cut the body off, drops the text of a
 * 401, and can send a login that the build has stored for other servers.
 */
final class UploadConnection implements Closeable {
  private static final String USER_AGENT = "countly-sdk-plugin";
  /** The type of a host name among the subject alternative names of a certificate. */
  private static final Integer DNS_NAME = 2;
  /** What makes Java refuse a host name whatever the certificate says, such as an underscore or a hyphen before a dot. */
  private static final Pattern REFUSED_BY_JAVA = Pattern.compile("[^a-z0-9.:-]|(^|\\.)-|-(\\.|$)");

  private final URL url;
  private final UploadRoutes.Route route;
  /** The connection itself, which closes at once. Closing the TLS on top of it can block as long as a write does. */
  private final Socket plain;
  private final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private Socket socket;
  private InputStream in;

  /**
   * Creates a request for {@code url} that goes over {@code route}, without connecting yet.
   */
  UploadConnection(URL url, UploadRoutes.Route route) {
    this.url = url;
    this.route = route;
    // A plain socket goes through the SOCKS proxy Java is set to use, if any, also on the way to an HTTP proxy.
    plain = route.proxy.type() == Proxy.Type.SOCKS ? new Socket(route.proxy) : new Socket();
    socket = plain;
  }

  /**
   * Connects to the server or its proxy. This, and each step up to {@link #startRequest}, may take {@code timeoutMs}.
   */
  void connect(int timeoutMs) throws IOException {
    // Before connecting, since macOS refuses it once the other side has reset the connection.
    plain.setTcpNoDelay(true);
    plain.connect(route.address, timeoutMs);
    plain.setSoTimeout(timeoutMs);
    // Unbuffered, so that nothing of what follows the answer of a proxy is taken away from TLS.
    in = plain.getInputStream();
  }

  /**
   * Asks an HTTP proxy for a tunnel when TLS has to go through one.
   */
  void openTunnel() throws IOException {
    if (!isSecure() || route.proxy.type() != Proxy.Type.HTTP) {
      return;
    }
    String server = url.getHost() + ":" + UploadRoutes.portOf(url);
    write(ascii("CONNECT " + server + " HTTP/1.1\r\nHost: " + server + "\r\nProxy-Connection: Keep-Alive\r\nUser-Agent: "
        + USER_AGENT + "\r\n\r\n"));
    int status = readStatus();
    if (status / 100 != 2) {
      throw new IOException("the proxy refused the connection to " + server + " with HTTP " + status);
    }
  }

  /**
   * Adds TLS to the connection of an https request, and checks that the server is who it should be.
   */
  void secure() throws IOException {
    if (!isSecure()) {
      return;
    }
    String host = UploadRoutes.hostOf(url);
    socket = newTls().createSocket(plain, host, UploadRoutes.portOf(url), true);
    shakeHands((SSLSocket) socket, host);
  }

  /**
   * Returns what adds TLS to a connection. It trusts what Java is set up to trust, and not what a build has made
   * {@link javax.net.ssl.HttpsURLConnection} trust for connections of its own.
   */
  private static SSLSocketFactory newTls() throws IOException {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, null, null);
      return context.getSocketFactory();
    } catch (GeneralSecurityException e) {
      throw new IOException("Java has no TLS", e);
    }
  }

  /**
   * Starts {@code tls}. Throws when the certificate of the server is not trusted, or not for {@code host}.
   */
  private static void shakeHands(SSLSocket tls, String host) throws IOException {
    // Old servers prefer these with a key that Java finds too weak, and the connection ends although others would do.
    tls.setEnabledCipherSuites(Stream.of(tls.getEnabledCipherSuites()).filter(cipher -> !cipher.contains("_DHE_")).toArray(String[]::new));
    boolean checkedHere = REFUSED_BY_JAVA.matcher(host).find();
    if (!checkedHere) {
      SSLParameters parameters = tls.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      tls.setSSLParameters(parameters);
    }
    tls.startHandshake();
    if (checkedHere && !isNamedInCertificate(host, tls.getSession())) {
      throw new SSLPeerUnverifiedException("the certificate of the server is not for " + host);
    }
  }

  /**
   * Sends the head of a request whose body has {@code length} bytes. From here on a read may take {@code timeoutMs}.
   */
  void startRequest(String contentType, long length, int timeoutMs) throws IOException {
    sendHead(contentType, length, timeoutMs, "");
  }

  /**
   * Sends the same head as {@link #startRequest}, but for a request that lets the server answer before the body.
   */
  void askWithoutBody(String contentType, long length, int timeoutMs) throws IOException {
    sendHead(contentType, length, timeoutMs, "Expect: 100-continue\r\n");
  }

  /**
   * Sends the head of a request with the header lines {@code more} at its end.
   */
  private void sendHead(String contentType, long length, int timeoutMs, String more) throws IOException {
    plain.setSoTimeout(timeoutMs);
    in = new BufferedInputStream(socket.getInputStream());
    String host = UploadRoutes.serverOf(url);
    // A proxy without a tunnel has to be told the server. Others get the path alone, not every server takes more.
    String target = route.proxy.type() == Proxy.Type.HTTP && !isSecure() ? "http://" + host + url.getFile() : url.getFile();
    write(ascii("POST " + target + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: Keep-Alive\r\nUser-Agent: " + USER_AGENT
        + "\r\nContent-Type: " + contentType + "\r\nContent-Length: " + length + "\r\n" + more + "\r\n"));
  }

  /**
   * Sends the first {@code length} of {@code bytes}.
   */
  void write(byte[] bytes, int length) throws IOException {
    socket.getOutputStream().write(bytes, 0, length);
  }

  /**
   * Sends {@code bytes}.
   */
  private void write(byte[] bytes) throws IOException {
    write(bytes, bytes.length);
  }

  /**
   * Returns the status of the final answer. Interim ones, such as a 103, are passed over.
   */
  int readStatus() throws IOException {
    int status = readHead();
    while (status / 100 == 1) {
      status = readHead();
    }
    return status;
  }

  /**
   * Returns the header {@code name} of the answer, or null when it has none.
   */
  String header(String name) {
    return headers.get(name);
  }

  /**
   * Returns the text of the answer. A read of it may take {@code timeoutMs}.
   */
  InputStream text(int timeoutMs) throws IOException {
    plain.setSoTimeout(timeoutMs);
    return new Text();
  }

  /**
   * Closes the connection, also while another thread uses it.
   */
  @Override
  public void close() {
    try {
      plain.close();
    } catch (IOException ignored) {
      // It is of no more use either way.
    }
  }

  /**
   * Checks that the certificate of {@code session} is for {@code host}: it has to name the host itself, or have a
   * wildcard in the place of the host's first label.
   */
  private static boolean isNamedInCertificate(String host, SSLSession session) {
    // A dot at the end is no part of the name.
    String name = host.replaceFirst("\\.$", "");
    String wildcard = "*" + name.substring(Math.max(name.indexOf('.'), 0));
    try {
      Collection<List<?>> names = ((X509Certificate) session.getPeerCertificates()[0]).getSubjectAlternativeNames();
      for (List<?> entry : names == null ? Collections.<List<?>>emptyList() : names) {
        boolean dnsName = entry.get(0).equals(DNS_NAME);
        if (dnsName && (name.equalsIgnoreCase((String) entry.get(1)) || wildcard.equalsIgnoreCase((String) entry.get(1)))) {
          return true;
        }
      }
    } catch (SSLPeerUnverifiedException | CertificateParsingException ignored) {
      // Not proven to be the host.
    }
    return false;
  }

  /**
   * Returns whether the request goes over TLS.
   */
  private boolean isSecure() {
    return "https".equals(url.getProtocol());
  }

  /**
   * Returns the bytes of {@code head}.
   */
  private static byte[] ascii(String head) {
    return head.getBytes(StandardCharsets.US_ASCII);
  }

  /**
   * Reads the head of the next answer and returns its status.
   */
  private int readHead() throws IOException {
    String status = readLine();
    // With (?s), since the reason can be in any language and have a byte that Java would take for a line end.
    if (!status.matches("(?s)HTTP/1\\.[01] \\d{3}( .*)?")) {
      throw new ProtocolException("not an HTTP answer: " + status);
    }
    headers.clear();
    for (String line = readLine(); !line.isEmpty(); line = readLine()) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        headers.put(line.substring(0, colon), line.substring(colon + 1).trim());
      }
    }
    return Integer.parseInt(status.substring(9, 12));
  }

  /**
   * Reads one line and returns it without its end.
   */
  private String readLine() throws IOException {
    StringBuilder line = new StringBuilder();
    for (int c = in.read(); c != '\n'; c = in.read()) {
      if (c < 0) {
        throw new EOFException("the connection closed too early");
      }
      if (c != '\r') {
        line.append((char) c);
      }
    }
    return line.toString();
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
      byte[] single = new byte[1];
      return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
    }

    /**
     * Reads what has arrived already, up to {@code length} bytes, and only waits when there is nothing yet.
     */
    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      if (left == 0 && !last) {
        startPart();
      }
      if (left <= 0) {
        return -1;
      }
      int read = in.read(bytes, offset, (int) Math.min(left, length));
      left -= Math.max(read, 0);
      return read;
    }

    /**
     * Finds out how long the next part of the text is: a chunk, or all of it.
     */
    private void startPart() throws IOException {
      String length = headers.get("Content-Length");
      if ("chunked".equalsIgnoreCase(headers.get("Transfer-Encoding"))) {
        left = readChunkSize();
        last = left == 0;
      } else {
        left = length != null && length.matches("\\d{1,18}") ? Long.parseLong(length) : Long.MAX_VALUE;
        last = true;
      }
    }

    /**
     * Reads the line that starts a chunk. The line end that closes the chunk before it comes first.
     */
    private long readChunkSize() throws IOException {
      String line = readLine();
      String size = (line.isEmpty() ? readLine() : line).split(";", 2)[0].trim();
      if (!size.matches("[0-9a-fA-F]{1,15}")) {
        throw new ProtocolException("not a length: " + size);
      }
      return Long.parseLong(size, 16);
    }
  }
}
