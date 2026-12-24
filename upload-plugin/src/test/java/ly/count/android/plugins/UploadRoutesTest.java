package ly.count.android.plugins;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.DataInputStream;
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
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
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

  private static File certificate;
  private static SSLContext tls;

  /** The host and the address each request was for. */
  private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
  /** The cipher each request over TLS came with. */
  private final List<String> ciphers = Collections.synchronizedList(new ArrayList<>());
  private final List<HttpServer> servers = new ArrayList<>();
  private final Properties originalProperties = (Properties) System.getProperties().clone();
  private final SSLSocketFactory originalTls = HttpsURLConnection.getDefaultSSLSocketFactory();
  private final ProxySelector originalProxies = ProxySelector.getDefault();

  /**
   * Creates a certificate for some of the names in the test's hosts file, and a TLS context that trusts it.
   */
  @BeforeClass
  public static void createCertificate() throws Exception {
    // Java 8 has no way to give a name two addresses.
    Assume.assumeTrue("the names of the hosts file are unknown", isKnown("two-addresses.test"));
    certificate = new File(TEMP.getRoot(), "certificate.p12");
    Process keytool = new ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair",
        "-keyalg", "RSA", "-dname", "CN=test", "-ext", "san=dns:two-addresses.test,dns:*.in-certificate.test",
        "-storetype", "PKCS12", "-storepass", "changeit", "-keystore", certificate.getPath())
        .redirectErrorStream(true).redirectOutput(TEMP.newFile()).start();
    assertEquals(0, keytool.waitFor());

    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = new FileInputStream(certificate)) {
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
   * Makes Java trust the certificate of the test, the way a build is told to trust one of a company's own.
   */
  @Before
  public void trustCertificate() {
    System.setProperty("javax.net.ssl.trustStore", certificate.getPath());
    System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
    System.setProperty("javax.net.ssl.trustStorePassword", "changeit");
  }

  /**
   * Stops the servers and puts Java's own settings back.
   */
  @After
  public void tearDown() {
    System.setProperties(originalProperties);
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
   * Verifies that an upload goes to the second address when the first takes the connection but never gets to TLS,
   * also when the limit leaves less time than connecting usually may take.
   */
  @Test
  public void uploadsToTheSecondAddressWhenTheFirstNeverGetsToTls() throws Exception {
    int port = start(true, "::1");
    try (ServerSocket silent = new ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))) {
      assertEquals(200, uploadTo("https://two-addresses.test:" + port, 2));
      assertTrue(silent.isBound());
    }
    assertEquals(1, requests.size());
  }

  /**
   * Verifies that an upload goes through the next proxy when the first is down or unknown.
   */
  @Test
  public void uploadsThroughTheNextProxy() throws Exception {
    int port = start(false, "127.0.0.1");
    useProxies(proxy("unknown.test", port), proxy("127.0.0.1", freePort()), proxy("127.0.0.1", port));

    assertEquals(200, uploadTo("http://known-to-the-proxy.test"));
    assertEquals(1, requests.size());
  }

  /**
   * Verifies that a proxy that is set for a pattern of addresses, such as "https://*.count.ly/*", is found.
   */
  @Test
  public void uploadsThroughTheProxyOfAnAddressPattern() throws Exception {
    useProxiesFor("http://known-to-the-proxy.test/.*", proxy("127.0.0.1", start(false, "127.0.0.1")));

    assertEquals(200, uploadTo("http://known-to-the-proxy.test"));
    assertEquals(200, uploadTo("http://known-to-the-proxy.test:80"));
    assertEquals(2, requests.size());
  }

  /**
   * Verifies that the name of a further proxy is only looked up when it is that proxy's turn.
   */
  @Test
  public void looksUpAProxyOnlyWhenItIsItsTurn() throws Exception {
    URL url = new URL("http://known-to-the-proxy.test");
    Proxy unknown = proxy("unknown.test", 80);
    useProxies(proxy("127.0.0.1", 80), unknown);

    assertEquals(2, UploadRoutes.proxiesFor(url).size());
    try {
      UploadRoutes.through(unknown, url);
      fail("expected the name to be unknown");
    } catch (UnknownHostException e) {
      assertTrue(e.getMessage(), e.getMessage().startsWith("unknown.test"));
    }
  }

  /**
   * Verifies that a proxy that is given with its address is not looked up by its name.
   */
  @Test
  public void takesTheAddressAProxyIsGivenWith() throws Exception {
    InetSocketAddress given = new InetSocketAddress(InetAddress.getByAddress("unknown.test", new byte[] { 127, 0, 0, 1 }), start(false, "127.0.0.1"));
    useProxies(new Proxy(Proxy.Type.HTTP, given));

    assertEquals(200, uploadTo("http://known-to-the-proxy.test"));
    assertEquals(1, requests.size());
  }

  /**
   * Verifies that a server whose name Java cannot read, such as one with an underscore, is reached without a proxy.
   */
  @Test
  public void uploadsWithoutAProxyToANameWithAnUnderscore() throws Exception {
    useProxies(proxy("127.0.0.1", freePort()));

    assertEquals(200, uploadTo("http://my_app.in-certificate.test:" + start(false, "127.0.0.1")));
  }

  /**
   * Verifies that the SOCKS proxy that Java uses for every connection is also used on the way to an HTTP proxy, and to
   * a server that needs no HTTP proxy.
   */
  @Test
  public void connectsThroughTheSocksProxyOfJava() throws Exception {
    int port = start(false, "127.0.0.1");
    List<String> asked = Collections.synchronizedList(new ArrayList<>());
    try (ServerSocket socks = startSocks(port, asked)) {
      Proxy behindSocks = proxy("127.0.0.1", port);
      for (Proxy next : new Proxy[] { Proxy.NO_PROXY, behindSocks }) {
        ProxySelector.setDefault(new SocksSelector(new Proxy(Proxy.Type.SOCKS, socks.getLocalSocketAddress()), next));
        assertEquals(200, uploadTo("http://127.0.0.1:" + port));
      }
    }
    assertEquals(Arrays.asList("127.0.0.1:" + port, "127.0.0.1:" + port), asked);
    assertEquals(2, requests.size());
  }

  /**
   * Verifies that an upload over TLS goes through a tunnel of the proxy, where the server still has to prove its name.
   */
  @Test
  public void opensATunnelThroughAProxyForTls() throws Exception {
    int port = start(true, "127.0.0.1");
    List<String> asked = Collections.synchronizedList(new ArrayList<>());
    try (ServerSocket tunnel = startTunnel("HTTP/1.1 200 Connection established\r\nVia: test\r\n\r\n", port, asked)) {
      useProxies(proxy("127.0.0.1", tunnel.getLocalPort()));

      assertEquals(200, uploadTo("https://app.in-certificate.test:" + port));
      assertEquals(Collections.singletonList("CONNECT app.in-certificate.test:" + port + " HTTP/1.1"), asked);
      assertEquals(Collections.singletonList("app.in-certificate.test:" + port + " /i/crash_symbols/upload_symbol"), requests);
      requests.clear();
      assertRefused("https://other-name.test:" + port);
    }
  }

  /**
   * Verifies that an upload fails with the status of a proxy that does not open a tunnel.
   */
  @Test
  public void reportsAProxyThatRefusesATunnel() throws Exception {
    try (ServerSocket tunnel = startTunnel("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n", 0, new ArrayList<>())) {
      useProxies(proxy("127.0.0.1", tunnel.getLocalPort()));
      uploadTo("https://app.in-certificate.test");
      fail("expected the proxy to refuse the tunnel");
    } catch (IOException e) {
      assertEquals("the proxy refused the connection to app.in-certificate.test:443 with HTTP 407", e.getMessage());
    }
  }

  /**
   * Verifies that an upload goes through the second address of a proxy when nothing listens on the first.
   */
  @Test
  public void uploadsThroughTheSecondAddressOfAProxy() throws Exception {
    useProxies(proxy("two-addresses.test", start(false, "::1")));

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
   * Verifies that an upload does not trust a certificate only because the build trusts it for its own connections.
   */
  @Test
  public void refusesACertificateThatOnlyTheBuildTrusts() throws Exception {
    int port = start(true, "127.0.0.1");
    HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
    System.setProperties(originalProperties);

    assertRefused("https://app.in-certificate.test:" + port);
  }

  /**
   * Verifies that a server name that Java itself refuses is accepted over TLS when the certificate is for it.
   */
  @Test
  public void acceptsANameThatOnlyJavaRefuses() throws Exception {
    int port = start(true, "127.0.0.1");

    assertEquals(200, uploadTo("https://my_app.in-certificate.test:" + port));
    assertEquals(200, uploadTo("https://my_app.in-certificate.test.:" + port));
    assertEquals(200, uploadTo("https://app-.in-certificate.test:" + port));
  }

  /**
   * Verifies that such a name is refused when the certificate is for another one.
   */
  @Test
  public void refusesANameThatIsNotInTheCertificate() throws Exception {
    int port = start(true, "127.0.0.1");

    assertRefused("https://my_app.not-in-certificate.test:" + port);
    assertRefused("https://my_app.too.deep.in-certificate.test:" + port);
  }

  /**
   * Verifies that a server gets no cipher to choose for which old ones have a key that Java finds too weak, since such
   * a server prefers it to the others it has.
   */
  @Test
  public void leavesOutCiphersThatOldServersHaveWeakKeysFor() throws Exception {
    int port = start(new HttpsConfigurator(tls) {
      @Override
      public void configure(HttpsParameters params) {
        SSLParameters old = getSSLContext().getDefaultSSLParameters();
        old.setProtocols(new String[] { "TLSv1.2" });
        old.setCipherSuites(new String[] { "TLS_DHE_RSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256" });
        old.setUseCipherSuitesOrder(true);
        params.setSSLParameters(old);
      }
    }, "127.0.0.1");

    assertEquals(200, uploadTo("https://app.in-certificate.test:" + port));
    assertEquals(200, uploadTo("https://my_app.in-certificate.test:" + port));
    assertEquals(Collections.nCopies(2, "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), ciphers);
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
    return start(secure ? new HttpsConfigurator(tls) : null, address);
  }

  /**
   * Starts the same server with TLS set up by {@code configurator}, or without TLS when that is null.
   */
  private int start(HttpsConfigurator configurator, String address) throws IOException {
    InetSocketAddress listenOn = new InetSocketAddress(InetAddress.getByName(address), freePort());
    HttpServer server = configurator == null ? HttpServer.create(listenOn, 0) : HttpsServer.create(listenOn, 0);
    if (configurator != null) {
      ((HttpsServer) server).setHttpsConfigurator(configurator);
    }
    server.createContext("/i/crash_symbols/upload_symbol", exchange -> {
      requests.add(exchange.getRequestHeaders().getFirst("Host") + " " + exchange.getRequestURI());
      if (exchange instanceof HttpsExchange) {
        ciphers.add(((HttpsExchange) exchange).getSSLSession().getCipherSuite());
      }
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
   * Starts a proxy that gives every request for a tunnel {@code answer}, then passes the connection on to
   * {@code port}. Adds the first line of each request to {@code asked}.
   */
  private static ServerSocket startTunnel(String answer, int port, List<String> asked) throws IOException {
    ServerSocket listener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    inBackground(() -> {
      while (true) {
        Socket client = listener.accept();
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
          head.append((char) client.getInputStream().read());
        }
        asked.add(head.substring(0, head.indexOf("\r\n")));
        client.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
        if (port == 0) {
          client.close();
        } else {
          Socket server = new Socket(InetAddress.getByName("127.0.0.1"), port);
          inBackground(() -> copy(client, server));
          inBackground(() -> copy(server, client));
        }
      }
    });
    return listener;
  }

  /**
   * Starts a SOCKS proxy that passes every connection on to {@code port}. Adds the IPv4 address and the port each was
   * asked for to {@code asked}.
   */
  private static ServerSocket startSocks(int port, List<String> asked) throws IOException {
    ServerSocket listener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    inBackground(() -> {
      while (true) {
        Socket client = listener.accept();
        DataInputStream in = new DataInputStream(client.getInputStream());
        in.readByte();
        in.readFully(new byte[in.readByte()]);
        client.getOutputStream().write(new byte[] { 5, 0 });
        in.readFully(new byte[4]);
        byte[] address = new byte[4];
        in.readFully(address);
        asked.add(InetAddress.getByAddress(address).getHostAddress() + ":" + in.readUnsignedShort());
        client.getOutputStream().write(new byte[] { 5, 0, 0, 1, 0, 0, 0, 0, 0, 0 });
        Socket server = new Socket(Proxy.NO_PROXY);
        server.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
        inBackground(() -> copy(client, server));
        inBackground(() -> copy(server, client));
      }
    });
    return listener;
  }

  /**
   * Passes on what comes from {@code from} until it ends, then closes both connections.
   */
  private static Void copy(Socket from, Socket to) throws IOException {
    try (Socket in = from; Socket out = to) {
      byte[] buffer = new byte[4096];
      for (int read = in.getInputStream().read(buffer); read != -1; read = in.getInputStream().read(buffer)) {
        out.getOutputStream().write(buffer, 0, read);
      }
    }
    return null;
  }

  /**
   * Runs {@code work} until it is done or its connection is closed.
   */
  private static void inBackground(Callable<Void> work) {
    Thread thread = new Thread(new FutureTask<>(work));
    thread.setDaemon(true);
    thread.start();
  }

  /**
   * Selects one proxy for requests, and a SOCKS proxy for the connections they need.
   */
  private static final class SocksSelector extends ProxySelector {
    private final Proxy socks;
    private final Proxy next;

    /**
     * Creates a selector that gives {@code next} for requests and {@code socks} for connections.
     */
    SocksSelector(Proxy socks, Proxy next) {
      this.socks = socks;
      this.next = next;
    }

    /**
     * Returns the proxy for {@code uri}.
     */
    @Override
    public List<Proxy> select(URI uri) {
      return Collections.singletonList("socket".equals(uri.getScheme()) ? socks : next);
    }

    /**
     * Never needed, since the proxies of a test are up.
     */
    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
    }
  }

  /**
   * Returns the HTTP proxy at {@code host} and {@code port}.
   */
  private static Proxy proxy(String host, int port) {
    return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port));
  }

  /**
   * Sets {@code proxies} as the ones to try for every connection.
   */
  private static void useProxies(Proxy... proxies) {
    useProxiesFor(".*", proxies);
  }

  /**
   * Sets {@code proxies} as the ones to try for every address that matches {@code pattern}, and none for others.
   */
  private static void useProxiesFor(String pattern, Proxy... proxies) {
    ProxySelector.setDefault(new ProxySelector() {
      @Override
      public List<Proxy> select(URI uri) {
        return uri.toString().matches(pattern) ? Arrays.asList(proxies) : Collections.singletonList(Proxy.NO_PROXY);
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
    return uploadTo(server, 30);
  }

  /**
   * Uploads a small file to {@code server} with a limit of {@code timeoutSeconds} and returns the status of the answer.
   */
  private static int uploadTo(String server, int timeoutSeconds) throws IOException {
    File file = TEMP.newFile();
    Files.write(file.toPath(), new byte[1024]);
    return SymbolUploadClient.upload(SymbolUploadClient.endpointUrl(server), file, "text/plain", Collections.emptyMap(), timeoutSeconds).statusCode;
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
