/*
Copyright (c) 2012, 2013, 2014 Countly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
package ly.count.android.sdk;

import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;

import static ly.count.android.sdk.UtilsNetworking.sha256Hash;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(AndroidJUnit4.class)
public class ConnectionProcessorTests {
    ConnectionProcessor connectionProcessor;
    CountlyStore mockStore;
    DeviceIdProvider mockDeviceId;
    String testDeviceId;
    ModuleLog moduleLog;

    HealthTracker healthTrackerMock;
    ConfigurationProvider configurationProviderFake;

    RequestInfoProvider rip;

    String testSaltValue;

    String testSaltValueDefult = "123qwerty";

    @Before
    public void setUp() {
        configurationProviderFake = new ConfigurationProvider() {
            @Override public boolean getNetworkingEnabled() {
                return true;
            }

            @Override public boolean getTrackingEnabled() {
                return true;
            }

            @Override public boolean getSessionTrackingEnabled() {
                return false;
            }

            @Override public boolean getViewTrackingEnabled() {
                return false;
            }

            @Override public boolean getCustomEventTrackingEnabled() {
                return false;
            }

            @Override public boolean getContentZoneEnabled() {
                return false;
            }

            @Override public boolean getCrashReportingEnabled() {
                return true;
            }

            @Override public boolean getAutomaticSessionTrackingEnabled() {
                return true;
            }

            @Override public boolean getAutomaticViewTrackingEnabled() {
                return true;
            }

            @Override public boolean getAutomaticCrashReportingEnabled() {
                return true;
            }

            @Override public boolean getLocationTrackingEnabled() {
                return true;
            }

            @Override public boolean getRefreshContentZoneEnabled() {
                return true;
            }

            @Override public boolean getBOMEnabled() {
                return true;
            }

            @Override public int getBOMAcceptedTimeoutSeconds() {
                return 10;
            }

            @Override public double getBOMRQPercentage() {
                return 0.5;
            }

            @Override public int getBOMRequestAge() {
                return 24;
            }

            @Override public int getBOMDuration() {
                return 60;
            }

            @Override public int getRequestTimeoutDurationMillis() {
                return 30_000;
            }

            @Override public int getUserPropertyCacheLimit() {
                return 100;
            }

            @Override public FilterList<Set<String>> getEventFilterList() {
                return new FilterList<>(new HashSet<>(), false);
            }

            @Override public FilterList<Set<String>> getUserPropertyFilterList() {
                return new FilterList<>(new HashSet<>(), false);
            }

            @Override public FilterList<Set<String>> getSegmentationFilterList() {
                return new FilterList<>(new HashSet<>(), false);
            }

            @Override public FilterList<Map<String, Set<String>>> getEventSegmentationFilterList() {
                return new FilterList<>(new ConcurrentHashMap<>(), false);
            }

            @Override public Set<String> getJourneyTriggerEvents() {
                return Collections.emptySet();
            }

            @Override public Set<String> getJourneyTriggerViews() {
                return Collections.emptySet();
            }

            @Override public ContentTriggers getContentTriggers() {
                return null;
            }
        };

        Countly.sharedInstance().setLoggingEnabled(true);
        mockStore = mock(CountlyStore.class);
        mockDeviceId = mock(DeviceIdProvider.class);
        moduleLog = mock(ModuleLog.class);
        healthTrackerMock = mock(HealthTracker.class);
        testSaltValue = testSaltValueDefult;//in case a test wants to override the value

        rip = new RequestInfoProvider() {
            @Override public boolean isHttpPostForced() {
                return false;
            }

            @Override public boolean isDeviceAppCrawler() {
                return false;
            }

            @Override public boolean ifShouldIgnoreCrawlers() {
                return false;
            }

            @Override public int getRequestDropAgeHours() {
                return 0;
            }

            @Override public String getRequestSalt() {
                return testSaltValue;
            }
        };

        connectionProcessor = new ConnectionProcessor("http://server", mockStore, mockDeviceId, configurationProviderFake, rip, null, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());
        testDeviceId = "123";
    }

    /**
     * A request timeout whose milliseconds do not fit an int, here 30 days, becomes the longest timeout that does, so
     * requests still go out.
     */
    @Test
    public void requestTimeoutOverIntMilliseconds_isTheLongestThatFits() throws IOException {
        TestUtils.getCountlyStore().clear();
        Countly countly = new Countly().init(TestUtils.createBaseConfig().setRequestTimeoutDuration(30 * 24 * 60 * 60));

        URLConnection connection = countly.connectionQueue_.createConnectionProcessor().urlConnectionForServerRequest("a=b", null);

        assertEquals(Integer.MAX_VALUE, connection.getConnectTimeout());
        assertEquals(Integer.MAX_VALUE, connection.getReadTimeout());
        countly.halt();
    }

    @Test
    public void testConstructorAndGetters() {
        final String serverURL = "https://secureserver";
        final CountlyStore mockStore = mock(CountlyStore.class);
        final DeviceIdProvider mockDeviceId = mock(DeviceIdProvider.class);
        final ConnectionProcessor connectionProcessor1 = new ConnectionProcessor(serverURL, mockStore, mockDeviceId, configurationProviderFake, rip, null, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());
        assertEquals(serverURL, connectionProcessor1.getServerURL());
        assertSame(mockStore, connectionProcessor1.getCountlyStore());
    }

    /**
     * Make sure that a correct url is generated
     * No salt provided and no custom endpoint
     *
     * @throws IOException
     */
    @Test
    public void testUrlConnectionForEventData() throws IOException {
        testSaltValue = null;
        final String eventData = "blahblahblah";
        final URLConnection urlConnection = connectionProcessor.urlConnectionForServerRequest(eventData, null);
        assertEquals(30_000, urlConnection.getConnectTimeout());
        assertEquals(30_000, urlConnection.getReadTimeout());
        assertFalse(urlConnection.getUseCaches());
        assertTrue(urlConnection.getDoInput());
        assertFalse(urlConnection.getDoOutput());
        assertEquals(new URL(connectionProcessor.getServerURL() + "/i?" + eventData + "&checksum256=" + sha256Hash(eventData + null, new ModuleLog())), urlConnection.getURL());
    }

    /**
     * Make sure that a correct url is generated
     * With salt provided and no custom endpoint
     *
     * @throws IOException
     */
    @Test
    public void urlConnectionForEventDataWithSalt() throws IOException {
        final String eventData = "blahblahblahasd";
        final URLConnection urlConnection = connectionProcessor.urlConnectionForServerRequest(eventData, null);
        assertEquals(new URL(connectionProcessor.getServerURL() + "/i?" + eventData + "&checksum256=" + sha256Hash(eventData + testSaltValue, new ModuleLog())), urlConnection.getURL());
    }

    /**
     * Make sure that a correct url is generated
     * With salt provided and custom endpoint
     *
     * @throws IOException
     */
    @Test
    public void urlConnectionForEventDataWithSaltCustomEndpoint() throws IOException {
        final String eventData = "blahblahblah123";
        final String endpoint = "/thisthat";
        final URLConnection urlConnection = connectionProcessor.urlConnectionForServerRequest(eventData, endpoint);
        assertEquals(new URL(connectionProcessor.getServerURL() + endpoint + "?" + eventData + "&checksum256=" + sha256Hash(eventData + testSaltValue, new ModuleLog())), urlConnection.getURL());
    }

    /**
     * Making sure that custom header values are set correctly
     *
     * @throws IOException
     */
    @Test
    public void urlConnectionCustomHeaderValues() throws IOException {
        Map<String, String> customValues = new HashMap<>();
        customValues.put("aa", "bb");
        customValues.put("dd", "cc");
        customValues.put("11", "22");
        customValues.put(null, "33");
        customValues.put("", "44");
        customValues.put("5", "");
        customValues.put("6", null);

        ConnectionProcessor connectionProcessor = new ConnectionProcessor("http://server", mockStore, mockDeviceId, configurationProviderFake, rip, null, customValues, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());
        final URLConnection urlConnection = connectionProcessor.urlConnectionForServerRequest("eventData", null);

        assertEquals("bb", urlConnection.getRequestProperty("aa"));
        assertEquals("cc", urlConnection.getRequestProperty("dd"));
        assertEquals("22", urlConnection.getRequestProperty("11"));
        assertNull(urlConnection.getRequestProperty(""));
        assertEquals("", urlConnection.getRequestProperty("5"));
        assertNull(urlConnection.getRequestProperty("33"));
    }

    /**
     * A custom SSL socket factory is applied to an https server request, even when no
     * certificate/public-key pinning is configured. This is the key behavior the old pin-gated
     * code lacked: the factory used to be applied only when the pinning statics were set.
     */
    @Test
    public void urlConnectionForServerRequest_appliesCustomSSLSocketFactoryOnHttps() throws IOException {
        SSLSocketFactory customFactory = mock(SSLSocketFactory.class);
        ConnectionProcessor cp = new ConnectionProcessor("https://secureserver", mockStore, mockDeviceId, configurationProviderFake, rip, customFactory, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());

        final URLConnection urlConnection = cp.urlConnectionForServerRequest("eventData", null);

        assertTrue(urlConnection instanceof HttpsURLConnection);
        assertSame(customFactory, ((HttpsURLConnection) urlConnection).getSSLSocketFactory());
        assertEquals(30_000, urlConnection.getConnectTimeout());
        assertFalse(urlConnection.getDoOutput());
    }

    /**
     * The custom SSL socket factory is also applied to the preflight (HEAD) request path.
     */
    @Test
    public void urlConnectionForPreflightRequest_appliesCustomSSLSocketFactory() throws IOException {
        SSLSocketFactory customFactory = mock(SSLSocketFactory.class);
        ConnectionProcessor cp = new ConnectionProcessor("https://secureserver", mockStore, mockDeviceId, configurationProviderFake, rip, customFactory, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());

        final HttpURLConnection conn = (HttpURLConnection) cp.urlConnectionForPreflightRequest("https://secureserver/o/sdk?method=fetch");

        assertTrue(conn instanceof HttpsURLConnection);
        assertSame(customFactory, ((HttpsURLConnection) conn).getSSLSocketFactory());
        assertEquals("HEAD", conn.getRequestMethod());
    }

    /**
     * A plain http server URL has no TLS layer, so the custom factory cannot be applied. The
     * request must still be built without throwing.
     */
    @Test
    public void urlConnectionForServerRequest_customFactoryNotAppliedOnHttp() throws IOException {
        SSLSocketFactory customFactory = mock(SSLSocketFactory.class);
        ConnectionProcessor cp = new ConnectionProcessor("http://server", mockStore, mockDeviceId, configurationProviderFake, rip, customFactory, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());

        final URLConnection urlConnection = cp.urlConnectionForServerRequest("eventData", null);

        assertFalse(urlConnection instanceof HttpsURLConnection);
        assertEquals("http", urlConnection.getURL().getProtocol());
    }

    /**
     * With no custom factory (and no pinning), an https request falls back to the platform default
     * socket factory, never to a Countly-injected one.
     */
    @Test
    public void urlConnectionForServerRequest_noFactoryUsesPlatformDefaultOnHttps() throws IOException {
        SSLSocketFactory unusedFactory = mock(SSLSocketFactory.class);
        ConnectionProcessor cp = new ConnectionProcessor("https://secureserver", mockStore, mockDeviceId, configurationProviderFake, rip, null, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());

        final URLConnection urlConnection = cp.urlConnectionForServerRequest("eventData", null);

        assertTrue(urlConnection instanceof HttpsURLConnection);
        SSLSocketFactory used = ((HttpsURLConnection) urlConnection).getSSLSocketFactory();
        assertNotNull(used);
        assertNotSame(unusedFactory, used);
    }

    /**
     * With a connection factory set, a GET server request is opened through it with the full request
     * URL, checksum included, and the SDK configures the returned connection as it would its own.
     */
    @Test
    public void urlConnectionForServerRequest_usesConnectionFactory() throws IOException {
        final String eventData = "blahblahblah";
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final URL[] requestedUrl = new URL[1];
        connectionProcessor.connectionFactory = url -> {
            requestedUrl[0] = url;
            return factoryConnection;
        };

        final URLConnection urlConnection = connectionProcessor.urlConnectionForServerRequest(eventData, null);

        assertSame(factoryConnection, urlConnection);
        assertEquals(new URL(connectionProcessor.getServerURL() + "/i?" + eventData + "&checksum256=" + sha256Hash(eventData + testSaltValue, new ModuleLog())), requestedUrl[0]);
        verify(factoryConnection).setConnectTimeout(30_000);
        verify(factoryConnection).setReadTimeout(30_000);
        verify(factoryConnection).setRequestMethod("GET");
        verify(factoryConnection).setDoOutput(false);
    }

    /**
     * A posted request writes its form body, checksum included, into the connection the factory
     * created, and the URL carries no query.
     */
    @Test
    public void urlConnectionForServerRequest_connectionFactoryReceivesPostBody() throws IOException {
        final String eventData = "aa=bb&crash=cc";
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(factoryConnection.getOutputStream()).thenReturn(body);
        final URL[] requestedUrl = new URL[1];
        connectionProcessor.connectionFactory = url -> {
            requestedUrl[0] = url;
            return factoryConnection;
        };

        connectionProcessor.urlConnectionForServerRequest(eventData, null);

        assertEquals(new URL(connectionProcessor.getServerURL() + "/i"), requestedUrl[0]);
        verify(factoryConnection).setRequestMethod("POST");
        verify(factoryConnection).setDoOutput(true);
        assertEquals(eventData + "&checksum256=" + sha256Hash(eventData + testSaltValue, new ModuleLog()), body.toString("UTF-8"));
    }

    /**
     * Writes a picture file for a request.
     *
     * @param name the name of the file
     * @param content how the file starts
     * @return the file
     */
    private static File pictureFile(String name, int... content) throws IOException {
        final File file = new File(TestUtils.getContext().getCacheDir(), name);
        try (FileOutputStream output = new FileOutputStream(file)) {
            for (int value : content) {
                output.write(value);
            }
            output.write("the picture".getBytes("UTF-8"));
        }
        return file;
    }

    /**
     * @param picturePath the path of a picture
     * @return a request that sets it as the picture of the user, with a parameter that has no value
     */
    private static String pictureRequest(String picturePath) {
        return "app_key=1&av=&user_details=" + UtilsNetworking.urlEncodeString("{\"name\":\"Jane\"}") + "&picturePath=" + UtilsNetworking.urlEncodeString(picturePath);
    }

    /** @return the form a request is posted as, one character for each byte */
    private String formOf(String requestData) throws IOException {
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        when(factoryConnection.getOutputStream()).thenReturn(body);
        connectionProcessor.connectionFactory = url -> factoryConnection;

        connectionProcessor.urlConnectionForServerRequest(requestData, null);

        verify(factoryConnection).setRequestMethod("POST");
        return body.toString("ISO-8859-1");
    }

    /**
     * A picture is sent with the content type its name tells. When the name does not tell it, the start of the file does,
     * and when nothing does, it is sent as any data. The bytes of the picture are all there.
     */
    @Test
    public void urlConnectionForServerRequest_picture_isSentWhateverItsName() throws IOException {
        final String anyData = "application/octet-stream";
        // before Android 7 the system knows only a GIF by its content
        final boolean knowsAllPictures = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N;
        final Map<File, String> pictures = new HashMap<>();
        pictures.put(pictureFile("avatar.png", 1, 2), "image/png");
        pictures.put(pictureFile("avatar.jpg", 1, 2), "image/jpeg");
        pictures.put(pictureFile("avatar_png", 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'), knowsAllPictures ? "image/png" : anyData);
        pictures.put(pictureFile("avatar_jpg", 0xFF, 0xD8, 0xFF, 0xE0), knowsAllPictures ? "image/jpeg" : anyData);
        pictures.put(pictureFile("avatar_gif", 'G', 'I', 'F', '8', '9', 'a'), "image/gif");
        pictures.put(pictureFile("avatar_unknown", 1, 2), anyData);
        pictures.put(pictureFile("avatar.unknown", 1, 2), anyData);

        for (Map.Entry<File, String> picture : pictures.entrySet()) {
            final File file = picture.getKey();
            final byte[] content = new byte[(int) file.length()];
            try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
                input.readFully(content);
            }

            final String form = formOf(pictureRequest(file.getPath()));

            assertTrue(form, form.contains("name=\"file\"; filename=\"" + file.getName() + "\"\r\nContent-Type: " + picture.getValue() + "\r\n\r\n" + new String(content, "ISO-8859-1") + "\r\n--"));
            assertTrue(form, form.contains("name=\"user_details\"\r\n\r\n{\"name\":\"Jane\"}\r\n--"));
            assertTrue(form, form.contains("name=\"av\"\r\n\r\n\r\n--"));
            assertTrue(file.delete());
        }
    }

    /**
     * When the file of a picture is gone, the request is sent without it.
     */
    @Test
    public void urlConnectionForServerRequest_pictureFileIsGone_theRestIsSent() throws IOException {
        final File file = pictureFile("gone.png");
        assertTrue(file.delete());
        final String request = pictureRequest(file.getPath());

        final String form = formOf(request);

        assertFalse(form, form.contains("name=\"file\""));
        assertTrue(form, form.contains("name=\"user_details\"\r\n\r\n{\"name\":\"Jane\"}\r\n--"));
        final String checksum = sha256Hash(UtilsNetworking.urlDecodeString(request) + testSaltValue, new ModuleLog());
        assertTrue(form, form.contains("name=\"checksum256\"\r\n\r\n" + checksum + "\r\n--"));
    }

    /**
     * A request whose picture file is gone, or has a name that tells no type, does not hold back the requests behind it.
     */
    @Test
    public void testRun_pictureThatIsGoneOrUnknown_doesNotBlockTheQueue() throws IOException {
        final File unknown = pictureFile("avatar_unknown");
        final String[] requests = { pictureRequest(new File(unknown.getParentFile(), "gone.png").getPath()), pictureRequest(unknown.getPath()), "blahblahblah" };
        when(mockStore.getRequests()).thenReturn(requests, Arrays.copyOfRange(requests, 1, 3), Arrays.copyOfRange(requests, 2, 3), new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        connectionProcessor.connectionFactory = url -> {
            final HttpURLConnection connection = mock(HttpURLConnection.class);
            when(connection.getOutputStream()).thenReturn(new ByteArrayOutputStream());
            when(connection.getInputStream()).thenReturn(new CountlyResponseStream("Success"));
            when(connection.getResponseCode()).thenReturn(200);
            return connection;
        };

        connectionProcessor.run();

        for (String request : requests) {
            verify(mockStore).removeRequest(request);
        }
        assertTrue(unknown.delete());
    }

    /**
     * When the factory hands back an HTTPS connection, the resolved SSL socket factory is still
     * applied to it.
     */
    @Test
    public void urlConnectionForServerRequest_connectionFactoryHttpsGetsCustomSSLSocketFactory() throws IOException {
        SSLSocketFactory customFactory = mock(SSLSocketFactory.class);
        final HttpsURLConnection factoryConnection = mock(HttpsURLConnection.class);
        ConnectionProcessor cp = new ConnectionProcessor("https://secureserver", mockStore, mockDeviceId, configurationProviderFake, rip, customFactory, null, moduleLog, healthTrackerMock, Mockito.mock(Runnable.class), new ConcurrentHashMap<>());
        cp.connectionFactory = url -> factoryConnection;

        cp.urlConnectionForServerRequest("eventData", null);

        verify(factoryConnection).setSSLSocketFactory(customFactory);
    }

    /**
     * The preflight (HEAD) request is opened through the connection factory as well.
     */
    @Test
    public void urlConnectionForPreflightRequest_usesConnectionFactory() throws IOException {
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final URL[] requestedUrl = new URL[1];
        connectionProcessor.connectionFactory = url -> {
            requestedUrl[0] = url;
            return factoryConnection;
        };

        final URLConnection conn = connectionProcessor.urlConnectionForPreflightRequest("http://server/feedback/nps?widget_id=1");

        assertSame(factoryConnection, conn);
        assertEquals(new URL("http://server/feedback/nps?widget_id=1"), requestedUrl[0]);
        verify(factoryConnection).setRequestMethod("HEAD");
    }

    /**
     * The probes of a server-armed connection test are opened through the connection factory as well,
     * so the test measures the path the app's requests really take.
     */
    @Test
    public void urlConnectionForProbe_usesConnectionFactory() throws IOException {
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final URL[] requestedUrl = new URL[1];
        connectionProcessor.connectionFactory = url -> {
            requestedUrl[0] = url;
            return factoryConnection;
        };

        final HttpURLConnection conn = connectionProcessor.urlConnectionForProbe("http://server/o/ping", 5_000);

        assertSame(factoryConnection, conn);
        assertEquals(new URL("http://server/o/ping"), requestedUrl[0]);
        verify(factoryConnection).setRequestMethod("GET");
        verify(factoryConnection).setConnectTimeout(5_000);
    }

    /**
     * A queued request sent through a connection factory is removed from the queue once the
     * connection reports a successful response, the same as with a connection the SDK opened itself.
     */
    @Test
    public void testRun_connectionFactory_successRemovesRequest() throws IOException {
        final String eventData = "blahblahblah";
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection factoryConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream response = new CountlyResponseStream("Success");
        when(factoryConnection.getInputStream()).thenReturn(response);
        when(factoryConnection.getResponseCode()).thenReturn(200);
        connectionProcessor.connectionFactory = url -> factoryConnection;

        connectionProcessor.run();

        verify(mockStore).removeRequest(eventData);
        verify(factoryConnection).connect();
        verify(factoryConnection).disconnect();
        assertTrue(response.fullyRead());
        assertTrue(response.closed);
    }

    /**
     * When the connection factory cannot create a connection, the request stays in the queue for a
     * later attempt.
     */
    @Test
    public void testRun_connectionFactoryThrows_requestKept() {
        final String eventData = "blahblahblah";
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        connectionProcessor.connectionFactory = url -> {
            throw new IOException("transport unavailable");
        };

        connectionProcessor.run();

        verify(mockStore, times(1)).getRequests();
        verify(mockStore, times(0)).removeRequest(anyString());
    }

    /**
     * Creates a connection that answers with an error status and, when a reason is given, the header
     * that marks the request as refused for good. Like every real connection it reports its URL.
     */
    private static HttpURLConnection refusingConnection(int status, String finalRefusal) throws IOException {
        final HttpURLConnection connection = mock(HttpURLConnection.class);
        when(connection.getURL()).thenReturn(new URL("http://server/i"));
        when(connection.getInputStream()).thenThrow(new IOException("Server returned HTTP response code: " + status));
        when(connection.getErrorStream()).thenReturn(new ByteArrayInputStream("{\"error\":\"refused\"}".getBytes("UTF-8")));
        when(connection.getResponseCode()).thenReturn(status);
        when(connection.getHeaderField(ConnectionFactory.FINAL_REFUSAL_HEADER)).thenReturn(finalRefusal);
        return connection;
    }

    /**
     * The header keeps the name every connection factory transport sends, whichever SDK version it was
     * released with.
     */
    @Test
    public void finalRefusalHeader_keepsItsWireName() {
        assertEquals("X-Countly-Final-Refusal", ConnectionFactory.FINAL_REFUSAL_HEADER);
    }

    /**
     * A request the connection factory's transport refuses for good is dropped instead of retried, and
     * the requests queued after it are still sent rather than held back behind it.
     */
    @Test
    public void testRun_connectionFactoryFinalRefusal_dropsRequestAndContinues() throws IOException {
        final String refused = "refused_request";
        final String next = "next_request";
        when(mockStore.getRequests()).thenReturn(new String[] { refused, next }, new String[] { next }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection refusedConnection = refusingConnection(400, "path /x is not relayed");
        final HttpURLConnection nextConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream nextResponse = new CountlyResponseStream("Success");
        when(nextConnection.getInputStream()).thenReturn(nextResponse);
        when(nextConnection.getResponseCode()).thenReturn(200);
        connectionProcessor.connectionFactory = url -> url.toString().contains(refused) ? refusedConnection : nextConnection;

        connectionProcessor.run();

        verify(mockStore).removeRequest(refused);
        verify(mockStore).removeRequest(next);
        verify(healthTrackerMock).logFailedNetworkRequest(400, "{\"error\":\"refused\"}");
        verify(refusedConnection).disconnect();
        assertTrue(nextResponse.fullyRead());
    }

    /**
     * An error status from the connection factory's transport without the final refusal header is
     * retried later, like any server error, and holds back the requests after it.
     */
    @Test
    public void testRun_connectionFactoryErrorWithoutFinalRefusal_requestKept() throws IOException {
        final String kept = "kept_request";
        when(mockStore.getRequests()).thenReturn(new String[] { kept, "later_request" }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection connection = refusingConnection(403, null);
        connectionProcessor.connectionFactory = url -> connection;

        connectionProcessor.run();

        verify(mockStore, times(1)).getRequests();
        verify(mockStore, times(0)).removeRequest(anyString());
    }

    /**
     * The final refusal header is honoured only on connections a connection factory created, so a
     * server, or anything between the app and the server, cannot make the SDK drop requests.
     */
    @Test
    public void testRun_finalRefusalHeaderWithoutConnectionFactory_isIgnored() throws IOException {
        final String eventData = "blahblahblah";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection connection = refusingConnection(400, "refused");
        doReturn(connection).when(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);

        connectionProcessor.run();

        verify(mockStore, times(1)).getRequests();
        verify(mockStore, times(0)).removeRequest(anyString());
        verify(connection, times(0)).getHeaderField(ConnectionFactory.FINAL_REFUSAL_HEADER);
    }

    /**
     * When the connection factory cannot create the preflight connection of a feedback widget, the
     * widget is reported as unavailable instead of crashing the app on the main thread.
     */
    @Test
    public void preflight_connectionFactoryThrows_reportsNoResponse() {
        connectionProcessor.connectionFactory = url -> {
            throw new IOException("transport unavailable");
        };
        final PreflightRequestMaker maker = new PreflightRequestMaker();
        final boolean[] called = { false };
        final Object[] response = { new Object() };
        final ImmediateRequestMaker.InternalImmediateRequestCallback callback = checkResponse -> {
            called[0] = true;
            response[0] = checkResponse;
        };

        final Boolean result = maker.doInBackground("http://server/feedback/nps?widget_id=1", null, connectionProcessor, false, true, callback, moduleLog);
        maker.onPostExecute(result);

        assertEquals(Boolean.FALSE, result);
        assertTrue(called[0]);
        assertNull(response[0]);
    }

    /**
     * A feedback widget whose preflight request cannot be prepared, here because the widget URL is not
     * a valid URL, is reported as unavailable instead of crashing the app on the main thread.
     */
    @Test
    public void preflight_requestCannotBePrepared_reportsNoResponse() {
        final PreflightRequestMaker maker = new PreflightRequestMaker();
        final boolean[] called = { false };
        final Object[] response = { new Object() };
        final ImmediateRequestMaker.InternalImmediateRequestCallback callback = checkResponse -> {
            called[0] = true;
            response[0] = checkResponse;
        };

        final Boolean result = maker.doInBackground("not a widget url", null, connectionProcessor, false, true, callback, moduleLog);
        maker.onPostExecute(result);

        assertEquals(Boolean.FALSE, result);
        assertTrue(called[0]);
        assertNull(response[0]);
    }

    @Test
    public void testRun_storeReturnsNullConnections() throws IOException {
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(null);
        connectionProcessor.run();
        verify(mockStore).getRequests();
        verify(connectionProcessor, times(0)).urlConnectionForServerRequest(anyString(), isNull(String.class));
    }

    @Test
    public void testRun_storeReturnsEmptyConnections() throws IOException {
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[0]);
        connectionProcessor.run();
        verify(mockStore).getRequests();
        verify(connectionProcessor, times(0)).urlConnectionForServerRequest(anyString(), isNull(String.class));
    }

    private static class TestInputStream extends InputStream {
        int readCount = 0;

        boolean fullyRead() {
            return readCount >= 2;
        }

        boolean closed = false;

        @Override
        public int read() {
            return readCount++ < 1 ? 1 : -1;
        }

        @Override
        public void close() throws IOException {
            super.close();
            closed = true;
        }
    }

    private static class CountlyResponseStream extends ByteArrayInputStream {
        boolean closed = false;

        CountlyResponseStream(final String result) throws UnsupportedEncodingException {
            super(("{\"result\":\"" + result + "\"}").getBytes("UTF-8"));
        }

        boolean fullyRead() {
            return pos == buf.length;
        }

        @Override
        public void close() throws IOException {
            super.close();
            closed = true;
        }
    }

    /**
     * A processor asked to stop finishes the request in flight and stops before the next one, so a stopped instance's
     * sender does not keep draining the stored queue beside the processor of the next init.
     */
    @Test
    public void testRun_stopRequested_stopsBeforeTheNextRequest() throws IOException {
        final String first = "a=1&device_id=" + testDeviceId;
        final String second = "b=2&device_id=" + testDeviceId;
        final AtomicBoolean tornDown = new AtomicBoolean(false);
        connectionProcessor.stopRequested = tornDown;
        connectionProcessor = spy(connectionProcessor);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        when(mockStore.getRequests()).thenReturn(new String[] { first, second }, new String[] { second });
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        when(mockURLConnection.getInputStream()).thenReturn(new CountlyResponseStream("Success"));
        //the queue that takes over the storage starts while the first request is in flight
        when(mockURLConnection.getResponseCode()).thenAnswer(invocation -> {
            tornDown.set(true);
            return 200;
        });
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(anyString(), isNull(String.class));

        connectionProcessor.run();

        verify(connectionProcessor, times(1)).urlConnectionForServerRequest(anyString(), isNull(String.class));
        verify(mockStore).removeRequest(first);
        verify(mockStore, never()).removeRequest(second);
    }

    @Test
    public void testRun_storeHasSingleConnection() throws IOException {
        final String eventData = "blahblahblah";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream testInputStream = new CountlyResponseStream("Success");
        when(mockURLConnection.getInputStream()).thenReturn(testInputStream);
        when(mockURLConnection.getResponseCode()).thenReturn(200);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        connectionProcessor.run();

        verify(mockStore, times(2)).getRequests();
        verify(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        verify(mockURLConnection).connect();
        verify(mockURLConnection).getInputStream();
        verify(mockURLConnection).getResponseCode();
        assertTrue(testInputStream.fullyRead());
        verify(mockStore).removeRequest(eventData);
        assertTrue(testInputStream.closed);
        verify(mockURLConnection).disconnect();
    }

    @Test
    public void testRun_storeHasSingleConnection_butHTTPResponseCodeWasNot2xx() throws IOException {
        final String eventData = "blahblahblah";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream testInputStream = new CountlyResponseStream("Success");
        when(mockURLConnection.getInputStream()).thenReturn(testInputStream);
        when(mockURLConnection.getResponseCode()).thenReturn(300);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        connectionProcessor.run();

        verify(mockStore, times(1)).getRequests();
        verify(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        verify(mockURLConnection).connect();
        verify(mockURLConnection).getInputStream();
        verify(mockURLConnection).getResponseCode();
        assertTrue(testInputStream.fullyRead());
        verify(mockStore, times(0)).removeRequest(eventData);
        assertTrue(testInputStream.closed);
        verify(mockURLConnection).disconnect();
    }

    @Test
    public void testRun_storeHasSingleConnection_butResponseWasNotJSON() throws IOException {
        final String eventData = "blahblahblah";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        final TestInputStream testInputStream = new TestInputStream();
        when(mockURLConnection.getInputStream()).thenReturn(testInputStream);
        when(mockURLConnection.getResponseCode()).thenReturn(200);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        connectionProcessor.run();

        verify(mockStore, times(1)).getRequests();
        verify(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        verify(mockURLConnection).connect();
        verify(mockURLConnection).getInputStream();
        verify(mockURLConnection).getResponseCode();
        assertTrue(testInputStream.fullyRead());
        verify(mockStore, times(0)).removeRequest(eventData);
        assertTrue(testInputStream.closed);
        verify(mockURLConnection).disconnect();
    }

    @Test
    public void testRun_storeHasSingleConnection_butResponseJSONWasNotSuccess() throws IOException {
        final String eventData = "blahblahblah";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream testInputStream = new CountlyResponseStream("Failed");
        when(mockURLConnection.getInputStream()).thenReturn(testInputStream);
        when(mockURLConnection.getResponseCode()).thenReturn(200);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        connectionProcessor.run();
        verify(mockStore, times(2)).getRequests();
        verify(connectionProcessor).urlConnectionForServerRequest(eventData + "&rr=0", null);
        verify(mockURLConnection).connect();
        verify(mockURLConnection).getInputStream();
        assertTrue(testInputStream.fullyRead());
        verify(mockURLConnection).getResponseCode();
        verify(mockStore, times(1)).removeRequest(eventData);
        assertTrue(testInputStream.closed);
        verify(mockURLConnection).disconnect();
    }

    @Test
    public void testRun_storeHasTwoConnections() throws IOException {
        final String eventData1 = "blahblahblah";
        final String eventData2 = "123523523432";
        connectionProcessor = spy(connectionProcessor);
        when(mockStore.getRequests()).thenReturn(new String[] { eventData1, eventData2 }, new String[] { eventData2 }, new String[0]);
        when(mockDeviceId.getDeviceId()).thenReturn(testDeviceId);
        final HttpURLConnection mockURLConnection = mock(HttpURLConnection.class);
        final CountlyResponseStream testInputStream1 = new CountlyResponseStream("Success");
        final CountlyResponseStream testInputStream2 = new CountlyResponseStream("Success");
        when(mockURLConnection.getInputStream()).thenReturn(testInputStream1, testInputStream2);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData1 + "&rr=1", null);
        doReturn(mockURLConnection).when(connectionProcessor).urlConnectionForServerRequest(eventData2 + "&rr=0", null);
        when(mockURLConnection.getResponseCode()).thenReturn(200, 200);
        connectionProcessor.run();
        verify(mockStore, times(3)).getRequests();
        verify(connectionProcessor).urlConnectionForServerRequest(eventData1 + "&rr=1", null);
        verify(connectionProcessor).urlConnectionForServerRequest(eventData2 + "&rr=0", null);
        verify(mockURLConnection, times(2)).connect();
        verify(mockURLConnection, times(2)).getInputStream();
        verify(mockURLConnection, times(2)).getResponseCode();
        assertTrue(testInputStream1.fullyRead());
        assertTrue(testInputStream2.fullyRead());
        verify(mockStore).removeRequest(eventData1);
        verify(mockStore).removeRequest(eventData2);
        assertTrue(testInputStream1.closed);
        assertTrue(testInputStream2.closed);
        verify(mockURLConnection, times(2)).disconnect();
    }

    private static class TestInputStream2 extends InputStream {
        boolean closed = false;

        @Override
        public int read() throws IOException {
            throw new IOException();
        }

        @Override
        public void close() throws IOException {
            super.close();
            closed = true;
        }
    }
}
