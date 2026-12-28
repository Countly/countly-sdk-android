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
   * Returns the ways to connect to {@code url} through {@code proxy} in the order to try them, at least one.
   */
  static List<Route> through(Proxy proxy, URL url) throws UnknownHostException {
    InetSocketAddress next = proxy.type() == Proxy.Type.HTTP ? (InetSocketAddress) proxy.address()
        : InetSocketAddress.createUnresolved(hostOf(url), portOf(url));
    // A SOCKS proxy looks the name of the server up, since only it may know the server.
    if (proxy.type() == Proxy.Type.SOCKS || !next.isUnresolved()) {
      return Collections.singletonList(new Route(proxy, next));
    }
    List<Route> routes = new ArrayList<>();
    for (InetAddress address : InetAddress.getAllByName(next.getHostString())) {
      routes.add(new Route(proxy, new InetSocketAddress(address, next.getPort())));
    }
    return routes;
  }

  /**
   * Returns the proxies Java is set to use for {@code url}, {@link Proxy#NO_PROXY} when there is none.
   */
  static List<Proxy> proxiesFor(URL url) {
    ProxySelector selector = ProxySelector.getDefault();
    // With a slash at the end, since a proxy can be set for a pattern such as "https://*.count.ly/*".
    URI server = URI.create(url.getProtocol() + "://" + serverOf(url) + "/");
    // Java finds no host in a name with an underscore. Such a name is an internal one, which a proxy would not know.
    List<Proxy> proxies = selector == null || server.getHost() == null ? null : selector.select(server);
    return proxies == null || proxies.isEmpty() ? Collections.singletonList(Proxy.NO_PROXY) : proxies;
  }

  /**
   * Returns the host of {@code url} together with its port, unless that is the usual one.
   */
  static String serverOf(URL url) {
    return url.getHost() + (portOf(url) == url.getDefaultPort() ? "" : ":" + url.getPort());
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
