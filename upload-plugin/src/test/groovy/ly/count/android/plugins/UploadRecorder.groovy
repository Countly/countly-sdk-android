package ly.count.android.plugins

import com.sun.net.httpserver.HttpServer
import org.junit.rules.ExternalResource

import java.util.concurrent.CopyOnWriteArrayList

/** A server on this machine that accepts every upload and keeps its body, one character per byte. */
class UploadRecorder extends ExternalResource {
  final List<String> bodies = new CopyOnWriteArrayList<>()
  private HttpServer server

  /** The address for the server value of the countly block. */
  String getUrl() {
    "http://127.0.0.1:${server.address.port}"
  }

  @Override
  protected void before() {
    server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
    server.createContext('/') { exchange ->
      bodies << exchange.requestBody.getText('ISO-8859-1')
      exchange.sendResponseHeaders(200, -1)
      exchange.close()
    }
    server.start()
  }

  @Override
  protected void after() {
    server.stop(0)
  }
}
