package ly.count.android.plugins;

import java.net.MalformedURLException;
import java.net.URL;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Verifies where an upload goes for the addresses that are typed into a build script and those that redirects give.
 */
public class UploadAddressTest {
  /**
   * Verifies that small mistakes in an address do not change where an upload goes.
   */
  @Test
  public void forgivesSmallMistakes() throws Exception {
    for (String address : new String[] { "https://try.count.ly/a", " HTTPS://Try.Count.ly/a\r\n", "https:/try.count.ly/a", "https:try.count.ly/a",
        "https:////try.count.ly/a", "https:\\\\try.count.ly\\a", "https://me@mail.test:p[w@try.count.ly/a" }) {
      assertEquals(address, "https://try.count.ly/a", UploadAddress.resolve(null, address).toString());
    }
  }

  /**
   * Verifies that every kind of host is taken, and written in ASCII.
   */
  @Test
  public void takesEveryKindOfHost() throws Exception {
    assertAddress("https://xn--mteri-kva70e.test/", "https://m\u00fc\u015fteri.test");
    assertAddress("https://xn--mteri-kva70e.test/", "https://m%C3%BC%C5%9Fteri.test");
    assertAddress("http://[::1]:8080/", "http://[::1]:8080");
    assertAddress("http://my_app-.test.:65535/", "http://my_app-.test.:65535");
  }

  /**
   * Verifies that a path reaches the server with its dots resolved and with spaces and umlauts encoded, and that one
   * that is encoded already stays as it is.
   */
  @Test
  public void writesThePathTheWayARequestNeedsIt() throws Exception {
    assertAddress("http://a.test/my%20server/%C3%B6?q=%22x%20y%22%5C", "http://a.test/my server/\u00f6?q=\"x y\"\\");
    assertAddress("http://a.test/my%20server/b@c:1//%zz?q=/../d?e", "http://a.test/my%20server/b@c:1//%zz?q=/../d?e");
    assertAddress("http://a.test/a/c", "http://a.test/a/./b/../c");
    assertAddress("http://a.test/c/", "http://a.test/../a/%2E%2e/b/../c/.");
    assertAddress("http://a.test/", "http://a.test/a/..");
  }

  /**
   * Verifies that the address of a redirect is seen from the one that gave it.
   */
  @Test
  public void followsARedirectFromWhereItIs() throws Exception {
    assertRedirect("http://old.test:8080/a/b?c=d", "");
    assertRedirect("http://old.test:8080/a/b?e=f", "?e=f");
    assertRedirect("http://old.test:8080/a/new", "new");
    assertRedirect("http://old.test:8080/new", "../../../new");
    assertRedirect("http://old.test:8080/new", "/new#top");
    assertRedirect("http://old.test:8080/new", "\\n\tew");
    assertRedirect("http://old.test:8080/new", "HTTP:/new");
    assertRedirect("http://new.test/a", "//new.test/a");
    assertRedirect("http://new.test/a", "///new.test/a");
    assertRedirect("https://new.test/a", "https:/new.test/a");
  }

  /**
   * Verifies that something that is not the address of an HTTP server is refused.
   */
  @Test
  public void refusesWhatIsNoServer() {
    for (String address : new String[] { "try.count.ly", "ftp://try.count.ly", "mailto:me@try.count.ly", "https://", "https://try..count.ly",
        "https://try count.ly", "https://try.count.ly:port", "https://try.count.ly:65536" }) {
      try {
        fail(address + " became " + UploadAddress.resolve(null, address));
      } catch (MalformedURLException expected) {
        // As it should be.
      }
    }
  }

  /**
   * Expects {@code address} to become {@code expected}.
   */
  private static void assertAddress(String expected, String address) throws Exception {
    assertEquals(expected, UploadAddress.resolve(null, address).toString());
  }

  /**
   * Expects a redirect to {@code location} to lead to {@code expected}.
   */
  private static void assertRedirect(String expected, String location) throws Exception {
    assertEquals(location, expected, UploadAddress.resolve(new URL("http://old.test:8080/a/b?c=d"), location).toString());
  }
}
