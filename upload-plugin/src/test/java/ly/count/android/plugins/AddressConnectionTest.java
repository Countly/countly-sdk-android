package ly.count.android.plugins;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies the request that {@link AddressConnection} sends and how it reads the answers a server can give.
 */
public class AddressConnectionTest {
  private static final String BODY = "0123456789";

  private final List<HttpURLConnection> connections = new ArrayList<>();
  private ServerSocket listener;

  /**
   * Opens the port the connections of a test go to.
   */
  @Before
  public void listen() throws IOException {
    listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
  }

  /**
   * Closes the connections and the port.
   */
  @After
  public void close() throws IOException {
    connections.forEach(HttpURLConnection::disconnect);
    listener.close();
  }

  /**
   * Verifies that the request asks the server for the path, by the name of the server and not by its address.
   */
  @Test
  public void asksTheServerForThePath() throws Exception {
    CompletableFuture<String> request = answer("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
    HttpURLConnection conn = open("http://countly.test:8080/my%20server/upload?a=b");
    conn.setRequestProperty("Content-Type", "text/plain");

    assertEquals(200, send(conn));
    assertEquals("POST /my%20server/upload?a=b HTTP/1.1\r\nHost: countly.test:8080\r\nConnection: close\r\n"
        + "Content-Length: 10\r\nContent-Type: text/plain\r\n\r\n" + BODY, request.get(30, TimeUnit.SECONDS));
  }

  /**
   * Verifies the request for an address without a path that names the usual port.
   */
  @Test
  public void leavesTheUsualPortOutOfTheHost() throws Exception {
    CompletableFuture<String> request = answer("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");

    assertEquals(200, send(open("http://countly.test:80?a=b")));
    assertTrue(request.get(30, TimeUnit.SECONDS).startsWith("POST /?a=b HTTP/1.1\r\nHost: countly.test\r\n"));
  }

  /**
   * Verifies that the text of an answer is read up to the end the server gives it, while the connection stays open.
   */
  @Test
  public void readsTheTextUpToItsEnd() throws Exception {
    assertText("no app", "HTTP/1.1 401 Unauthorized\r\ncontent-length: 6\r\n\r\nno app");
    assertText("no app", "HTTP/1.1 401 Unauthorized\r\nTRANSFER-ENCODING: Chunked\r\n\r\n3\r\nno \r\n3;name=value\r\napp\r\n0\r\n\r\n");
    assertText("", "HTTP/1.1 401\r\nContent-Length: 0\r\n\r\n");
  }

  /**
   * Verifies that a text that breaks off, or whose length makes no sense, is returned as far as it goes.
   */
  @Test
  public void returnsWhatThereIsOfABrokenText() throws Exception {
    String start = "HTTP/1.0 500 Internal Server Error\r\n";
    assertText("no disk", start + "\r\nno disk", true);
    assertText("no disk", start + "Content-Length: 100\r\n\r\nno disk", true);
    assertText("no disk", start + "Transfer-Encoding: chunked\r\n\r\n20\r\nno disk", true);
    assertText("no disk", start + "Transfer-Encoding: chunked\r\n\r\n7\r\nno disk\r\nmany\r\n", true);
    assertText("", start + "Content-Length: many\r\n\r\nno disk", true);
  }

  /**
   * Verifies that interim answers are passed over, together with their headers.
   */
  @Test
  public void passesOverInterimAnswers() throws Exception {
    answer("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 103 Early Hints\r\nLink: </style.css>\r\n\r\n"
        + "HTTP/1.1 503 Service Unavailable\r\nretry-after: 0\r\nContent-Length: 0\r\n\r\n");
    HttpURLConnection conn = open("http://countly.test/");

    assertEquals(503, send(conn));
    assertEquals("0", conn.getHeaderField("Retry-After"));
    assertNull(conn.getHeaderField("Link"));
  }

  /**
   * Verifies that a request that asks first only gets to send its body when the server wants it.
   */
  @Test
  public void sendsTheBodyOnlyWhenTheServerWantsIt() throws Exception {
    answer("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
    HttpURLConnection wanted = open("http://countly.test/");
    wanted.setRequestProperty("Expect", "100-continue");
    assertEquals(200, send(wanted));

    answer("HTTP/1.1 413 Request Entity Too Large\r\nContent-Length: 0\r\n\r\n");
    HttpURLConnection refused = open("http://countly.test/");
    refused.setRequestProperty("Expect", "100-continue");
    try {
      refused.getOutputStream();
      fail("expected the server not to want the body");
    } catch (ProtocolException e) {
      assertEquals(413, refused.getResponseCode());
    }
  }

  /**
   * Verifies that a body whose length was not stated up front is sent as a whole, with the length it has.
   */
  @Test
  public void statesTheLengthOfABodyItself() throws Exception {
    CompletableFuture<String> request = answer("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
    HttpURLConnection conn = new AddressConnection(new URL("http://countly.test/"), (InetSocketAddress) listener.getLocalSocketAddress());
    connections.add(conn);
    conn.setRequestMethod("POST");
    conn.setReadTimeout(30_000);

    assertEquals(200, send(conn));
    assertEquals("POST / HTTP/1.1\r\nHost: countly.test\r\nConnection: close\r\nContent-Length: 10\r\n\r\n" + BODY, request.get(30, TimeUnit.SECONDS));
  }

  /**
   * Verifies that something other than an HTTP answer, or none at all, is a failure.
   */
  @Test
  public void failsWithoutAnHttpAnswer() throws Exception {
    assertNoAnswer("not an HTTP answer: SSH-2.0-OpenSSH_9.0", "SSH-2.0-OpenSSH_9.0\r\n");
    assertNoAnswer("no complete answer came", "HTTP/1.1 200 OK\r\nContent-Le");
    assertNoAnswer("no complete answer came", "");
  }

  /**
   * Accepts one connection, sends it {@code answer} and leaves it open. Returns the request, once it is complete.
   */
  private CompletableFuture<String> answer(String answer) {
    return answer(answer, false);
  }

  /**
   * Accepts one connection and sends it {@code answer}, then closes it when {@code close} is set. Returns the
   * request, once it is complete or the client has left.
   */
  private CompletableFuture<String> answer(String answer, boolean close) {
    CompletableFuture<String> request = new CompletableFuture<>();
    Thread thread = new Thread(() -> {
      try (Socket socket = listener.accept()) {
        InputStream in = socket.getInputStream();
        socket.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
        StringBuilder text = new StringBuilder();
        for (int read = in.read(); read != -1; read = text.indexOf(BODY) < 0 ? in.read() : -1) {
          text.append((char) read);
        }
        request.complete(text.toString());
        if (!close) {
          in.read();
        }
      } catch (IOException e) {
        request.completeExceptionally(e);
      }
    });
    thread.setDaemon(true);
    thread.start();
    return request;
  }

  /**
   * Prepares a request for {@code url} that goes to the port of the test.
   */
  private HttpURLConnection open(String url) throws IOException {
    HttpURLConnection conn = new AddressConnection(new URL(url), (InetSocketAddress) listener.getLocalSocketAddress());
    connections.add(conn);
    conn.setRequestMethod("POST");
    conn.setDoOutput(true);
    conn.setFixedLengthStreamingMode(BODY.length());
    conn.setReadTimeout(30_000);
    return conn;
  }

  /**
   * Sends the body over {@code conn} and returns the status of the answer.
   */
  private static int send(HttpURLConnection conn) throws IOException {
    try (OutputStream out = conn.getOutputStream()) {
      out.write(BODY.getBytes(StandardCharsets.UTF_8));
    }
    return conn.getResponseCode();
  }

  /**
   * Expects {@code answer} to have the text {@code text}, and that text to end before the connection does.
   */
  private void assertText(String text, String answer) throws IOException {
    assertText(text, answer, false);
  }

  /**
   * Expects {@code answer} to have the text {@code text}. When it is {@code broken}, the server closes the
   * connection after it, and reading the text may fail once all of it was returned.
   */
  private void assertText(String text, String answer, boolean broken) throws IOException {
    answer(answer, broken);
    HttpURLConnection conn = open("http://countly.test/");
    send(conn);
    ByteArrayOutputStream read = new ByteArrayOutputStream();
    byte[] buffer = new byte[64];
    try (InputStream in = conn.getErrorStream()) {
      for (int count = in.read(buffer); count != -1; count = in.read(buffer)) {
        read.write(buffer, 0, count);
      }
    } catch (IOException e) {
      assertTrue(e.getMessage(), broken);
    }
    assertEquals(text, read.toString());
  }

  /**
   * Expects a request that gets {@code answer} to fail with {@code message}.
   */
  private void assertNoAnswer(String message, String answer) throws IOException {
    answer(answer, true);
    try {
      send(open("http://countly.test/"));
      fail("expected the answer to be refused");
    } catch (IOException e) {
      assertEquals(message, e.getMessage());
    }
  }
}
