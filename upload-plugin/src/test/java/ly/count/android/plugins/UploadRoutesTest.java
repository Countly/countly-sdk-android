package ly.count.android.plugins;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies that {@link UploadRoutes} gets an upload to a server or proxy whose first address is down, and that it
 * never does so at the price of a server that is not who it should be.
 */
public class UploadRoutesTest {
  @ClassRule
  public static final TemporaryFolder TEMP = new TemporaryFolder();

  private static SSLContext tls;

  /** The host and the address each request was for. */
  private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
  private final List<HttpServer> servers = new ArrayList<>();
  private final SSLSocketFactory originalTls = HttpsURLConnection.getDefaultSSLSocketFactory();
  private final ProxySelector originalProxies = ProxySelector.getDefault();

  /**
   * Creates a certificate for some of the names in the test's hosts file, and a TLS context that trusts it.
   */
  @BeforeClass
  public static void createCertificate() throws Exception {
    // Java 8 has no way to give a name two addresses.
    Assume.assumeTrue("the names of the hosts file are unknown", isKnown("two-addresses.test"));
    File file = new File(TEMP.getRoot(), "certificate.p12");
    Process keytool = new ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair",
        "-keyalg", "EC", "-dname", "CN=test", "-ext", "san=dns:two-addresses.test,dns:*.in-certificate.test",
        "-storetype", "PKCS12", "-storepass", "changeit", "-keystore", file.getPath())
        .redirectErrorStream(true).redirectOutput(TEMP.newFile()).start();
    assertEquals(0, keytool.waitFor());

    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = new FileInputStream(file)) {
      store.load(in, "changeit".toCharArray());
    }
    KeyManagerFactory own = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    own.init(store, "changeit".toCharArray());
    TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trusted.init(store);
    tls = SSLContext.getInstance("TLS");
    tls.init(own.getKeyManagers(), trusted.getTrustManagers(), null);
  }

  /**
   * Makes uploads trust the certificate of the test.
   */
  @Before
  public void trustCertificate() {
    HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
  }

  /**
   * Stops the servers and puts Java's own settings back.
   */
  @After
  public void tearDown() {
    HttpsURLConnection.setDefaultSSLSocketFactory(originalTls);
    ProxySelector.setDefault(originalProxies);
    for (HttpServer server : servers) {
      server.stop(0);
    }
  }

  /**
   * Verifies that an upload goes to the second address of a server when nothing listens on the first.
   */
  @Test
  public void uploadsToTheSecondAddressWhenTheFirstIsDown() throws Exception {
    int port = start(false, "::1");

    assertEquals(200, uploadTo("http://two-addresses.test:" + port));
    assertEquals(Collections.singletonList("two-addresses.test:" + port + " /i/crash_symbols/upload_symbol"), requests);
  }

  /**
   * Verifies the same over TLS.
   */
  @Test
  public void uploadsToTheSecondAddressOverTls() throws Exception {
    int port = start(true, "::1");

    assertEquals(200, uploadTo("https://two-addresses.test:" + port));
    assertEquals(Collections.singletonList("two-addresses.test:" + port + " /i/crash_symbols/upload_symbol"), requests);
  }

  /**
   * Verifies that an upload goes to the second address when the first takes the connection but drops the upload.
   */
  @Test
  public void uploadsToTheSecondAddressWhenTheFirstDropsTheUpload() throws Exception {
    int port = start(false, "::1");
    try (ServerSocket dropping = new ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))) {
      Thread thread = new Thread(() -> {
        try {
          while (true) {
            dropping.accept().close();
          }
        } catch (IOException ignored) {
          // The test is over.
        }
      });
      thread.setDaemon(true);
      thread.start();

      assertEquals(200, uploadTo("http://two-addresses.test:" + port));
    }
    assertEquals(1, requests.size());
  }

  /**
   * Verifies that an upload goes through the second address of a proxy when nothing listens on the first.
   */
  @Test
  public void uploadsThroughTheSecondAddressOfAProxy() throws Exception {
    useProxy("two-addresses.test", start(false, "::1"));

    assertEquals(200, uploadTo("http://known-to-the-proxy.test"));
    assertEquals(Collections.singletonList("known-to-the-proxy.test http://known-to-the-proxy.test/i/crash_symbols/upload_symbol"), requests);
  }

  /**
   * Verifies that an upload that finds every address down fails with the reason of the first one.
   */
  @Test
  public void reportsTheFirstAddressWhenAllAreDown() throws Exception {
    try {
      uploadTo("http://two-addresses.test:" + freePort());
      fail("expected the upload to fail");
    } catch (ConnectException e) {
      assertEquals(1, e.getSuppressed().length);
    }
  }

  /**
   * Verifies that the second address of a server has to prove its name like the first.
   */
  @Test
  public void refusesASecondAddressWithACertificateForAnotherName() throws Exception {
    int port = start(true, "::1");

    assertRefused("https://not-in-certificate.test:" + port);
  }

  /**
   * Verifies that a server name with an underscore is accepted over TLS when the certificate is for it.
   */
  @Test
  public void acceptsAnUnderscoreInTheNameOfAServer() throws Exception {
    int port = start(true, "127.0.0.1");

    assertEquals(200, uploadTo("https://my_app.in-certificate.test:" + port));
  }

  /**
   * Verifies that a server name with an underscore is refused when the certificate is for another name.
   */
  @Test
  public void refusesAnUnderscoreInANameTheCertificateDoesNotHave() throws Exception {
    int port = start(true, "127.0.0.1");

    assertRefused("https://my_app.not-in-certificate.test:" + port);
    assertRefused("https://my_app.too.deep.in-certificate.test:" + port);
  }

  /**
   * Returns a port that nobody listens on at either address of the test's names.
   */
  private static int freePort() throws IOException {
    try (ServerSocket first = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
         ServerSocket second = new ServerSocket(first.getLocalPort(), 1, InetAddress.getByName("::1"))) {
      return second.getLocalPort();
    } catch (SocketException e) {
      Assume.assumeNoException("Java cannot listen on ::1 here", e);
      throw e;
    }
  }

  /**
   * Starts a server on {@code address} alone that takes uploads and keeps what they asked for. Returns its port.
   */
  private int start(boolean secure, String address) throws IOException {
    InetSocketAddress listenOn = new InetSocketAddress(InetAddress.getByName(address), freePort());
    HttpServer server = secure ? HttpsServer.create(listenOn, 0) : HttpServer.create(listenOn, 0);
    if (secure) {
      ((HttpsServer) server).setHttpsConfigurator(new HttpsConfigurator(tls));
    }
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      requests.add(exchange.getRequestHeaders().getFirst("Host") + " " + exchange.getRequestURI());
      byte[] buffer = new byte[4096];
      while (exchange.getRequestBody().read(buffer) != -1) {
        // The content does not matter here.
      }
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    });
    server.start();
    servers.add(server);
    return server.getAddress().getPort();
  }

  /**
   * Sends every connection through the proxy at {@code host} and {@code port}.
   */
  private static void useProxy(String host, int port) {
    ProxySelector.setDefault(new ProxySelector() {
      @Override
      public List<Proxy> select(URI uri) {
        return Collections.singletonList(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port)));
      }

      @Override
      public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        // The upload goes on to the next address by itself.
      }
    });
  }

  /**
   * Uploads a small file to {@code server} and returns the status of the answer.
   */
  private static int uploadTo(String server) throws IOException {
    File file = TEMP.newFile();
    Files.write(file.toPath(), new byte[1024]);
    return SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(server), file, "text/plain", Collections.emptyMap(), 30).statusCode;
  }

  /**
   * Expects an upload to {@code server} to fail before anything is sent.
   */
  private void assertRefused(String server) {
    try {
      uploadTo(server);
      fail("expected the certificate to be refused for " + server);
    } catch (IOException e) {
      assertTrue(requests.isEmpty());
    }
  }

  /**
   * Returns whether {@code host} can be looked up.
   */
  private static boolean isKnown(String host) {
    try {
      return InetAddress.getAllByName(host).length > 1;
    } catch (UnknownHostException e) {
      return false;
    }
  }
}
