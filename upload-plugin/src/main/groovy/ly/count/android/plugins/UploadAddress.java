package ly.count.android.plugins;

import java.io.UnsupportedEncodingException;
import java.net.IDN;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads the address of a server the way browsers do, as it is typed into a build script or as a redirect gives it.
 * {@link URL} alone refuses some of these addresses, or takes them for another one.
 */
final class UploadAddress {
  private static final int MAX_PORT = 65_535;
  /** A host name with any character that may stand in one, or an IPv6 address in its brackets. */
  private static final Pattern HOST = Pattern.compile("[\\w.~!$&'()*+,;=-]+|\\[[\\w:.%]+]");

  /**
   * Prevents instantiation of this static utility class.
   */
  private UploadAddress() {
  }

  /**
   * Returns {@code address} without what is easily read along or typed wrong: line ends, backslashes for slashes, and
   * more than two of them before the host. A login goes as well, since it is never sent.
   */
  static String tidy(String address) {
    String whole = address.replaceAll("[\t\n\f\r]", "").trim();
    String path = whole.split("[?#]", 2)[0];
    return path.replace('\\', '/').replaceFirst("^(?i)(https?:)?//+([^/]*@)?", "$1//") + whole.substring(path.length());
  }

  /**
   * Returns {@code address} with two slashes after the scheme, also where it has fewer.
   */
  static String withTwoSlashes(String address) {
    return address.replaceFirst("^(?i)(https?):/*", "$1://");
  }

  /**
   * Returns the address that {@code address} means when seen from {@code base}, the way a request has to write it: a
   * host name in small letters and with umlauts in their ASCII form, and a path with its dots resolved and with
   * spaces or umlauts percent-encoded. Throws when it is not the address of an HTTP server.
   */
  static URL resolve(URL base, String address) throws MalformedURLException {
    String tidy = tidy(address);
    // Java would drop the end of the path for an address that only has a query.
    URL url = new URL(base, base != null && tidy.indexOf('?') == 0 ? base.getPath() + tidy : tidy);
    if (url.getHost().isEmpty()) {
      // What follows fewer than two slashes is still meant to be a host.
      url = new URL(withTwoSlashes(tidy));
    }
    String host = asciiName(url.getHost());
    if (!url.getProtocol().startsWith("http") || !HOST.matcher(host).matches() || url.getPort() > MAX_PORT) {
      throw new MalformedURLException("not the address of an HTTP server");
    }
    String port = url.getPort() < 0 ? "" : ":" + url.getPort();
    String query = url.getQuery() == null ? "" : "?" + url.getQuery();
    return new URL(url.getProtocol() + "://" + host + port + encode(withoutDots(url.getPath()) + query));
  }

  /**
   * Returns the host name {@code name} in small letters and with umlauts in their ASCII form, or an empty one when no
   * host can have that name.
   */
  private static String asciiName(String name) {
    try {
      return IDN.toASCII(URLDecoder.decode(name.replace("+", "%2B"), "UTF-8")).toLowerCase(Locale.ROOT);
    } catch (IllegalArgumentException | UnsupportedEncodingException impossible) {
      return "";
    }
  }

  /**
   * Returns {@code path} with its dots resolved. Those that lead above the root lead to the root.
   */
  private static String withoutDots(String path) {
    Deque<String> parts = new ArrayDeque<>();
    String last = "";
    for (String part : path.replaceFirst("^/", "").split("/", -1)) {
      last = part.replaceAll("(?i)%2e", ".");
      if ("..".equals(last)) {
        parts.pollLast();
      } else if (!".".equals(last)) {
        parts.add(part);
      }
    }
    boolean endsWithDots = ".".equals(last) || "..".equals(last);
    return "/" + String.join("/", parts) + (endsWithDots && !parts.isEmpty() ? "/" : "");
  }

  /**
   * Returns {@code file} with everything percent-encoded that cannot stand in a request as it is.
   */
  private static String encode(String file) {
    StringBuilder encoded = new StringBuilder(file.length());
    for (byte b : file.getBytes(StandardCharsets.UTF_8)) {
      if (b > ' ' && b < 0x7F && "\"<>\\^`{|}".indexOf(b) < 0) {
        encoded.append((char) b);
      } else {
        encoded.append(String.format("%%%02X", b));
      }
    }
    return encoded.toString();
  }
}
