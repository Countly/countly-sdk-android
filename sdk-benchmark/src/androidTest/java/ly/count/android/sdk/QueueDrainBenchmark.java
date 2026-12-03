package ly.count.android.sdk;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ServerSocketFactory;
import ly.count.android.sdk.benchmark.BenchmarkConfig;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Sending a request queue filled while offline once a server answers: each request sent is removed from the stored queue,
 * which is written back. The server is a local one in the same process, so the time is the SDK's work plus a loopback
 * round trip. CI reports the time per request, the time of each iteration divided by {@value #QUEUED}. The queue is
 * refilled through the SDK's own store, which unlike adding requests does not start sending, which is why this
 * benchmark sits in the SDK's package.
 */
@RunWith(AndroidJUnit4.class)
public class QueueDrainBenchmark {

    static final int QUEUED = 100;
    private static final long DRAIN_LIMIT_SECONDS = 30;

    @Rule
    public BenchmarkRule benchmarkRule = new BenchmarkRule();

    private final Application application = (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    private final MockWebServer server = new MockWebServer();

    /**
     * Starts the local server and the SDK, sending to it, from empty storage. The storage is cleared before init, since
     * behavior settings another benchmark left behind would switch networking off and the queue would never drain.
     *
     * @throws IOException when the server cannot start
     */
    @Before
    public void setUp() throws IOException {
        server.setServerSocketFactory(new NoDelayServerSocketFactory());
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{\"result\":\"Success\"}");
            }
        });
        server.start();
        String url = server.url("/").toString();
        Countly.sharedInstance().halt();
        new CountlyStore(application, new ModuleLog()).clear();
        Countly.sharedInstance().init(BenchmarkConfig.sendingTo(application, url.substring(0, url.length() - 1)));
    }

    /**
     * Stops the SDK and the server.
     *
     * @throws IOException when the server does not stop
     */
    @After
    public void tearDown() throws IOException {
        Countly.sharedInstance().halt();
        server.shutdown();
    }

    /**
     * {@value #QUEUED} stored requests sent until the queue is empty.
     *
     * @throws Exception when sending fails, stops early or takes longer than {@value #DRAIN_LIMIT_SECONDS} seconds
     */
    @Test
    public void queueDrain() throws Exception {
        String[] queued = new String[QUEUED];
        Arrays.fill(queued, "app_key=benchmark-app-key&device_id=benchmark-device&benchmark=queued");
        CountlyStore store = Countly.sharedInstance().countlyStore;
        BenchmarkState state = benchmarkRule.getState();
        while (state.keepRunning()) {
            state.pauseTiming();
            store.replaceRequests(queued);
            state.resumeTiming();
            Countly.sharedInstance().requestQueue().attemptToSendStoredRequests();
            awaitSending(store);
        }
    }

    /**
     * Waits until the SDK's sending task has finished, not only until the queue is empty: a task still finishing when the
     * next iteration refills the queue would make that iteration's send attempt a no-op, and the queue would wait for
     * the SDK's timer.
     *
     * @param store the SDK's store
     * @throws InterruptedException when waiting is interrupted
     * @throws ExecutionException when the sending task threw
     * @throws TimeoutException when sending takes longer than {@value #DRAIN_LIMIT_SECONDS} seconds
     */
    private static void awaitSending(CountlyStore store) throws InterruptedException, ExecutionException, TimeoutException {
        Future<?> sending = Countly.sharedInstance().connectionQueue_.getConnectionProcessorFuture();
        if (sending != null) {
            sending.get(DRAIN_LIMIT_SECONDS, TimeUnit.SECONDS);
        }
        int left = store.getRequests().length;
        if (left > 0) {
            throw new AssertionError("sending stopped with " + left + " requests left in the queue");
        }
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
