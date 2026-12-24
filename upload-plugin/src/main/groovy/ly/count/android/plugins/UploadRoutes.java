package ly.count.android.plugins;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the ways to connect to a server: through each proxy Java is set to use for it, or directly, and to each
 * address of that proxy or server, so that an upload gets through when one of them is down.
 */
final class UploadRoutes {
  /**
   * One way to connect to a server.
   */
  static final class Route {
    final Proxy proxy;
    final InetSocketAddress address;

    /**
     * Creates the way through {@code proxy} that connects to {@code address}: the one of an HTTP proxy itself, or
     * else the one of the server.
     */
    Route(Proxy proxy, InetSocketAddress address) {
      this.proxy = proxy;
      this.address = address;
    }
  }

  /**
   * Prevents instantiation of this static utility class.
   */
  private UploadRoutes() {
  }

  /**
   * Returns the ways to connect to {@code url} in the order to try them, at least one.
   */
  static List<Route> to(URL url) throws UnknownHostException {
    List<Route> routes = new ArrayList<>();
    UnknownHostException unknown = null;
    for (Proxy proxy : proxiesFor(url)) {
      try {
        addRoutes(routes, proxy, url);
      } catch (UnknownHostException e) {
        unknown = e;
      }
    }
    if (routes.isEmpty() && unknown != null) {
      throw unknown;
    }
    return routes;
  }

  /**
   * Adds the ways through {@code proxy} to {@code routes}.
   */
  private static void addRoutes(List<Route> routes, Proxy proxy, URL url) throws UnknownHostException {
    if (proxy.type() == Proxy.Type.SOCKS) {
      // The proxy looks the name up, since only it may know the server.
      routes.add(new Route(proxy, InetSocketAddress.createUnresolved(hostOf(url), portOf(url))));
      return;
    }
    InetSocketAddress httpProxy = (InetSocketAddress) proxy.address();
    String host = httpProxy == null ? hostOf(url) : httpProxy.getHostString();
    int port = httpProxy == null ? portOf(url) : httpProxy.getPort();
    for (InetAddress address : InetAddress.getAllByName(host)) {
      routes.add(new Route(proxy, new InetSocketAddress(address, port)));
    }
  }

  /**
   * Returns the proxies Java is set to use for {@code url}, {@link Proxy#NO_PROXY} when there is none.
   */
  private static List<Proxy> proxiesFor(URL url) {
    ProxySelector selector = ProxySelector.getDefault();
    List<Proxy> proxies = selector == null ? null : selector.select(URI.create(url.getProtocol() + "://" + url.getAuthority()));
    return proxies == null || proxies.isEmpty() ? Collections.singletonList(Proxy.NO_PROXY) : proxies;
  }

  /**
   * Returns the host of {@code url}, an IPv6 address without its brackets.
   */
  static String hostOf(URL url) {
    return url.getHost().replaceAll("[\\[\\]]", "");
  }

  /**
   * Returns the port of {@code url}, the usual one when it names none.
   */
  static int portOf(URL url) {
    return url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
  }
}
