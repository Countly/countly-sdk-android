package ly.count.android.sdk.benchmark;

import androidx.annotation.NonNull;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import javax.net.ServerSocketFactory;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * A local server in the test process that answers the SDK at once, the way every SDK's benchmarks answer it: behavior
 * settings with no overrides, remote config with two values, the feedback widget list with one widget of each type,
 * content with nothing to show, and every other request with success.
 */
public final class BenchmarkServer {

    static final String SETTINGS = "{}";
    static final String REMOTE_CONFIG = "{\"benchmark_key\":\"value\",\"benchmark_flag\":true}";
    static final String FEEDBACK_WIDGETS = "{\"result\":["
        + "{\"_id\":\"benchmark-nps\",\"type\":\"nps\",\"name\":\"NPS\",\"tg\":[]},"
        + "{\"_id\":\"benchmark-survey\",\"type\":\"survey\",\"name\":\"Survey\",\"tg\":[]},"
        + "{\"_id\":\"benchmark-rating\",\"type\":\"rating\",\"name\":\"Rating\",\"tg\":[]}]}";
    static final String CONTENT = "{\"html\":\"\",\"geo\":{}}";
    static final String SUCCESS = "{\"result\":\"Success\"}";

    private final MockWebServer server = new MockWebServer();

    /**
     * Starts the server on a free local port.
     *
     * @throws IOException when the server cannot start
     */
    public void start() throws IOException {
        server.setServerSocketFactory(new NoDelayServerSocketFactory());
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                String parameters = request.getPath() + "&" + request.getBody().readUtf8();
                return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(answer(parameters));
            }
        });
        server.start();
    }

    /**
     * Stops the server.
     *
     * @throws IOException when the server does not stop
     */
    public void shutdown() throws IOException {
        server.shutdown();
    }

    /**
     * The address to give the SDK as its server URL.
     *
     * @return the server's URL, without a trailing slash
     */
    public String url() {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    /**
     * How many requests the server has answered.
     *
     * @return the request count
     */
    public int requestCount() {
        return server.getRequestCount();
    }

    /**
     * The body that answers a request, chosen by the request's method parameter.
     *
     * @param parameters the request's path and body
     * @return the answer body
     */
    static String answer(String parameters) {
        if (parameters.contains("method=sc")) {
            return SETTINGS;
        }
        if (parameters.contains("method=rc")) {
            return REMOTE_CONFIG;
        }
        if (parameters.contains("method=feedback")) {
            return FEEDBACK_WIDGETS;
        }
        if (parameters.contains("method=queue")) {
            return CONTENT;
        }
        return SUCCESS;
    }

    /**
     * Server sockets whose connections send each write at once. Without it the server holds the response body until the
     * client acknowledges the headers, which the client delays by about 40 ms, and every request would wait for that.
     */
    private static final class NoDelayServerSocketFactory extends ServerSocketFactory {
        @Override
        public ServerSocket createServerSocket() throws IOException {
            return new NoDelayServerSocket();
        }

        @Override
        public ServerSocket createServerSocket(int port) throws IOException {
            ServerSocket socket = new NoDelayServerSocket();
            socket.bind(new InetSocketAddress(port));
            return socket;
        }

        @Override
        public ServerSocket createServerSocket(int port, int backlog) throws IOException {
            ServerSocket socket = new NoDelayServerSocket();
            socket.bind(new InetSocketAddress(port), backlog);
            return socket;
        }

        @Override
        public ServerSocket createServerSocket(int port, int backlog, InetAddress address) throws IOException {
            ServerSocket socket = new NoDelayServerSocket();
            socket.bind(new InetSocketAddress(address, port), backlog);
            return socket;
        }
    }

    /**
     * A server socket that turns off Nagle's algorithm on every connection it accepts.
     */
    private static final class NoDelayServerSocket extends ServerSocket {
        /**
         * @throws IOException when the socket cannot be created
         */
        NoDelayServerSocket() throws IOException {
            super();
        }

        @Override
        public Socket accept() throws IOException {
            Socket socket = super.accept();
            socket.setTcpNoDelay(true);
            return socket;
        }
    }
}
