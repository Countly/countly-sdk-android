package ly.count.android.plugins;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.UnknownHostException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;

/**
 * Finds the ways to connect to a server. {@link HttpURLConnection} alone only tries the first address of the
 * server's name, or of the proxy's, so an upload would fail when that one is down and another one is not.
 */
final class UploadRoutes {
  /** The type of a host name among the subject alternative names of a certificate. */
  private static final Integer DNS_NAME = 2;

  /**
   * One way to connect to a server.
   */
  interface Route {
    /**
     * Returns a new connection that goes this way, without connecting yet.
     */
    HttpURLConnection open() throws IOException;
  }

  /**
   * Prevents instantiation of this static utility class.
   */
  private UploadRoutes() {
  }

  /**
   * Returns the ways to connect to {@code url} in the order to try them. The first is what Java does on its own.
   * The others go to the further addresses of the server, or of the proxy in front of it.
   */
  static List<Route> to(URL url) {
    List<Route> routes = new ArrayList<>();
    routes.add(() -> allowUnderscore(url.openConnection()));
    Proxy proxy = proxyFor(url);
    if (proxy.type() == Proxy.Type.HTTP) {
      InetSocketAddress server = (InetSocketAddress) proxy.address();
      for (InetSocketAddress address : furtherAddresses(server.getHostString(), server.getPort())) {
        routes.add(() -> allowUnderscore(url.openConnection(new Proxy(Proxy.Type.HTTP, address))));
      }
    } else if (proxy.type() == Proxy.Type.DIRECT) {
      boolean tls = "https".equals(url.getProtocol());
      for (InetSocketAddress address : furtherAddresses(url.getHost(), url.getPort() < 0 ? url.getDefaultPort() : url.getPort())) {
        routes.add(() -> tls ? openTls(address, url) : new AddressConnection(url, address));
      }
    }
    return routes;
  }

  /**
   * Returns the proxy Java uses for {@code url}, {@link Proxy#NO_PROXY} when there is none.
   */
  private static Proxy proxyFor(URL url) {
    ProxySelector selector = ProxySelector.getDefault();
    List<Proxy> proxies = selector == null ? null : selector.select(URI.create(url.getProtocol() + "://" + url.getAuthority()));
    return proxies == null || proxies.isEmpty() ? Proxy.NO_PROXY : proxies.get(0);
  }

  /**
   * Returns all addresses of {@code host} but the first, none when the name is unknown.
   */
  private static List<InetSocketAddress> furtherAddresses(String host, int port) {
    List<InetSocketAddress> further = new ArrayList<>();
    try {
      InetAddress[] all = InetAddress.getAllByName(host);
      for (int i = 1; i < all.length; i++) {
        // By number. Java would look a name up again and connect to the first address.
        further.add(new InetSocketAddress(all[i].getHostAddress(), port));
      }
    } catch (UnknownHostException ignored) {
      // The first route reports it.
    }
    return further;
  }

  /**
   * Opens a TLS connection for {@code url} that goes to {@code address}.
   */
  private static HttpURLConnection openTls(InetSocketAddress address, URL url) throws IOException {
    HttpsURLConnection conn = (HttpsURLConnection) allowUnderscore(url.openConnection(Proxy.NO_PROXY));
    conn.setSSLSocketFactory(new AddressSocketFactory(conn.getSSLSocketFactory(), address));
    return conn;
  }

  /**
   * Returns {@code conn}, ready for a server name with an underscore. Java refuses such a name over TLS, whatever
   * the certificate says, so that check is done here.
   */
  private static HttpURLConnection allowUnderscore(URLConnection conn) {
    if (conn instanceof HttpsURLConnection && conn.getURL().getHost().indexOf('_') >= 0) {
      ((HttpsURLConnection) conn).setHostnameVerifier(UploadRoutes::isNamedInCertificate);
    }
    return (HttpURLConnection) conn;
  }

  /**
   * Checks that the certificate of {@code session} is for {@code host}: it has to name the host itself, or have a
   * wildcard in the place of the host's first label.
   */
  static boolean isNamedInCertificate(String host, SSLSession session) {
    String wildcard = "*" + host.substring(Math.max(host.indexOf('.'), 0));
    try {
      Collection<List<?>> names = ((X509Certificate) session.getPeerCertificates()[0]).getSubjectAlternativeNames();
      for (List<?> name : names == null ? Collections.<List<?>>emptyList() : names) {
        boolean dnsName = name.get(0).equals(DNS_NAME);
        if (dnsName && (host.equalsIgnoreCase((String) name.get(1)) || wildcard.equalsIgnoreCase((String) name.get(1)))) {
          return true;
        }
      }
    } catch (SSLPeerUnverifiedException | CertificateParsingException ignored) {
      // Not proven to be the host.
    }
    return false;
  }

  /**
   * Gives an {@link HttpsURLConnection} sockets that connect to a fixed address, whatever address they are told.
   * The TLS on top of them still comes from {@code tls} and still checks the name of the server.
   */
  private static final class AddressSocketFactory extends SSLSocketFactory {
    private final SSLSocketFactory tls;
    private final InetSocketAddress address;

    /**
     * Creates the factory of a connection to {@code address}.
     */
    AddressSocketFactory(SSLSocketFactory tls, InetSocketAddress address) {
      super();
      this.tls = tls;
      this.address = address;
    }

    /**
     * Returns the socket that {@link HttpsURLConnection} connects before it adds TLS to it.
     */
    @Override
    public Socket createSocket() {
      return new Socket(Proxy.NO_PROXY) {
        @Override
        public void connect(SocketAddress first, int timeoutMs) throws IOException {
          super.connect(address, timeoutMs);
        }
      };
    }

    /**
     * Adds TLS to a connected socket.
     */
    @Override
    public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
      return tls.createSocket(socket, host, port, autoClose);
    }

    /**
     * Leaves a socket that is connected at once to {@code tls}.
     */
    @Override
    public Socket createSocket(String host, int port) throws IOException {
      return tls.createSocket(host, port);
    }

    /**
     * Leaves a socket that is connected at once to {@code tls}.
     */
    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
      return tls.createSocket(host, port, localHost, localPort);
    }

    /**
     * Leaves a socket that is connected at once to {@code tls}.
     */
    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
      return tls.createSocket(host, port);
    }

    /**
     * Leaves a socket that is connected at once to {@code tls}.
     */
    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort) throws IOException {
      return tls.createSocket(host, port, localHost, localPort);
    }

    /**
     * Returns the cipher suites of {@code tls}.
     */
    @Override
    public String[] getDefaultCipherSuites() {
      return tls.getDefaultCipherSuites();
    }

    /**
     * Returns the cipher suites of {@code tls}.
     */
    @Override
    public String[] getSupportedCipherSuites() {
      return tls.getSupportedCipherSuites();
    }
  }
}
