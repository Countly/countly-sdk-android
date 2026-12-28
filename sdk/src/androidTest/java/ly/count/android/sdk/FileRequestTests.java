package ly.count.android.sdk;

import android.content.Context;
import android.net.TrafficStats;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;

/** Requests that carry a file, as a server gets them: one of a library of the SDK, and the picture of a user */
@RunWith(AndroidJUnit4.class)
public class FileRequestTests {
    private static final String ENDPOINT = "/i/files/part";
    private static final byte[] CONTENT = { 31, -117, 0, 13, 10, 45, 45, 1, 13, 10, 13, 10, -1, 0 };
    private static final List<String> PARAMETERS = Arrays.asList("app_key", "device_id", "timestamp", "sdk_version", "sdk_name", "av", "t", "hour", "dow", "tz", "rr");

    private final MockWebServer server = new MockWebServer();
    private final AtomicReference<MockResponse> answer = new AtomicReference<>(new MockResponse().setBody("{\"result\":\"Success\"}"));
    private Context context;
    private Countly countly;

    /** One field of a form, with the lines before its value */
    private static final class Field {
        final String name;
        final String head;
        final byte[] value;

        Field(@NonNull String part) {
            int end = part.indexOf("\r\n\r\n");
            head = part.substring(2, end);
            name = head.replaceAll("(?s)Content-Disposition: form-data; name=\"([^\"]*)\".*", "$1");
            value = part.substring(end + 4).getBytes(StandardCharsets.ISO_8859_1);
        }

        String text() {
            return new String(value, StandardCharsets.UTF_8);
        }
    }

    @Before
    public void setUp() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestUtils.getCountlyStore().clear();
        // what the queue sends is not taken, so that it stays in the queue
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                return ENDPOINT.equals(request.getPath()) ? answer.get() : new MockResponse().setResponseCode(500);
            }
        });
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        if (countly != null) {
            countly.halt();
        }
        server.shutdown();
    }

    @NonNull private CountlyConfig config() {
        return new CountlyConfig(context, "app & key", server.url("/").toString()).setDeviceId("device now").setLoggingEnabled(true).disableHealthCheck().enableManualSessionControl();
    }

    private void start(@NonNull CountlyConfig config) {
        countly = new Countly().init(config);
    }

    /** Two fields of a caller, one of them with all that has to be encoded in a URL */
    @NonNull private static Map<String, String> fields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("second", "2");
        fields.put("first", "{\"text\":\"a & b = 100 % +1 \u00fc \uD83D\uDE00\"}");
        return fields;
    }

    @Nullable private ServerAnswer send(@NonNull String deviceId, @NonNull DeviceIdType type) {
        return countly.connectionQueue_.sendFile(ENDPOINT, new DeviceId.Snapshot(deviceId, type), fields(), new RequestFile("part", "part.gz", "application/gzip", CONTENT));
    }

    /** The next request with a form the server got, or null when none comes in a while */
    @Nullable private RecordedRequest nextForm() throws Exception {
        RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
        while (request != null && (request.getHeader("Content-Type") == null || !request.getHeader("Content-Type").startsWith("multipart/form-data; boundary="))) {
            request = server.takeRequest(2, TimeUnit.SECONDS);
        }
        return request;
    }

    /** The fields of a form in the order they were sent in, each with its bytes as they were sent */
    @NonNull private static List<Field> fieldsOf(@NonNull RecordedRequest request) {
        String type = request.getHeader("Content-Type");
        String[] parts = ("\r\n" + request.getBody().readString(StandardCharsets.ISO_8859_1)).split("\r\n--" + type.substring(type.indexOf('=') + 1), -1);
        Assert.assertEquals("nothing before the first field", "", parts[0]);
        Assert.assertEquals("the end of the form", "--\r\n", parts[parts.length - 1]);
        List<Field> fields = new ArrayList<>();
        for (String part : Arrays.asList(parts).subList(1, parts.length - 1)) {
            fields.add(new Field(part));
        }
        return fields;
    }

    @NonNull private static List<String> namesOf(@NonNull List<Field> fields) {
        List<String> names = new ArrayList<>();
        for (Field field : fields) {
            names.add(field.name);
        }
        return names;
    }

    @NonNull private static String valueOf(@NonNull List<Field> fields, @NonNull String name) {
        return fields.get(namesOf(fields).indexOf(name)).text();
    }

    /** The names of the parameters of every request, then the given ones */
    @NonNull private static List<String> parametersAnd(@NonNull String... names) {
        List<String> all = new ArrayList<>(PARAMETERS);
        all.addAll(Arrays.asList(names));
        return all;
    }

    /** What the checksum of a form has to be: SHA-256 of the fields before it as they were sent, joined, with the salt */
    @NonNull private static String checksumOf(@NonNull List<Field> fields, @NonNull String salt) throws Exception {
        StringBuilder joined = new StringBuilder();
        for (Field field : fields.subList(0, namesOf(fields).indexOf("checksum256"))) {
            joined.append(joined.length() > 0 ? "&" : "").append(field.name).append('=').append(field.text());
        }
        StringBuilder hash = new StringBuilder();
        for (byte part : java.security.MessageDigest.getInstance("SHA-256").digest((joined + salt).getBytes(StandardCharsets.UTF_8))) {
            hash.append(String.format("%02x", part));
        }
        return hash.toString();
    }

    /** Nothing is in the URL: the parameters of every request come first, for the given device ID, then the fields, then the file */
    @Test
    public void aFile_isSentAfterTheParametersOfEveryRequestAndItsFields() throws Exception {
        start(config().setMetricOverride(Collections.singletonMap("_app_version", "9.9 beta")));
        Map<String, String> waiting = Collections.singletonMap("waits", "1");
        countly.requestQueue().addDirectRequest(waiting);
        countly.requestQueue().addDirectRequest(waiting);
        countly.connectionQueue_.recordingStreamId.set("stream-now");
        Assert.assertTrue("control: other requests name the stream", countly.connectionQueue_.prepareCommonRequestData().contains("&rsid=stream-now"));

        long before = System.currentTimeMillis();
        ServerAnswer answered = send("device & before", DeviceIdType.OPEN_UDID);
        Assert.assertEquals(200, answered.status);
        Assert.assertEquals("{\"result\":\"Success\"}", answered.text);

        RecordedRequest request = nextForm();
        Assert.assertEquals("POST " + ENDPOINT + " HTTP/1.1", request.getRequestLine());
        List<Field> sent = fieldsOf(request);
        Assert.assertEquals(parametersAnd("second", "first", "part"), namesOf(sent));

        Assert.assertEquals("app & key", valueOf(sent, "app_key"));
        Assert.assertEquals("device & before", valueOf(sent, "device_id"));
        Assert.assertEquals("1", valueOf(sent, "t"));
        Assert.assertEquals("9.9 beta", valueOf(sent, "av"));
        Assert.assertEquals("2", valueOf(sent, "rr"));
        Assert.assertEquals(countly.COUNTLY_SDK_NAME, valueOf(sent, "sdk_name"));
        Assert.assertEquals(countly.COUNTLY_SDK_VERSION_STRING, valueOf(sent, "sdk_version"));
        long timestamp = Long.parseLong(valueOf(sent, "timestamp"));
        Assert.assertTrue(timestamp >= before && timestamp <= System.currentTimeMillis());
        UtilsTime.Instant instant = UtilsTime.Instant.get(timestamp);
        Assert.assertEquals(instant.hour + " " + instant.dow, valueOf(sent, "hour") + " " + valueOf(sent, "dow"));
        Assert.assertEquals(String.valueOf(new DeviceInfo(null).mp.getTimezoneOffset()), valueOf(sent, "tz"));
        Assert.assertEquals(fields().get("first"), valueOf(sent, "first"));

        for (Field field : sent.subList(0, sent.size() - 1)) {
            // a server takes a field with a type of its own for a file
            Assert.assertEquals("Content-Disposition: form-data; name=\"" + field.name + "\"", field.head);
        }
        Field file = sent.get(sent.size() - 1);
        Assert.assertEquals("Content-Disposition: form-data; name=\"part\"; filename=\"part.gz\"\r\nContent-Type: application/gzip", file.head);
        Assert.assertArrayEquals(CONTENT, file.value);
    }

    /** With a salt the checksum of the fields is the last one before the file, and there is none without one */
    @Test
    public void aFile_isSignedWhenThereIsASalt() throws Exception {
        for (String salt : new String[] { "salt & 100%", "", null }) {
            start(config().setParameterTamperingProtectionSalt(salt));
            send("device & before", DeviceIdType.DEVELOPER_SUPPLIED);
            List<Field> sent = fieldsOf(nextForm());
            boolean isSigned = salt != null && !salt.isEmpty();
            Assert.assertEquals(isSigned ? parametersAnd("second", "first", "checksum256", "part") : parametersAnd("second", "first", "part"), namesOf(sent));
            if (isSigned) {
                Assert.assertEquals(checksumOf(sent, salt), valueOf(sent, "checksum256"));
            }
            countly.halt();
        }
    }

    /** A file that is sent again carries the time of that attempt, and the checksum of it */
    @Test
    public void aFileThatIsSentAgain_isANewRequest() throws Exception {
        start(config().setParameterTamperingProtectionSalt("salt"));
        send("device", DeviceIdType.DEVELOPER_SUPPLIED);
        List<Field> first = fieldsOf(nextForm());
        Thread.sleep(50);
        long before = System.currentTimeMillis();
        send("device", DeviceIdType.DEVELOPER_SUPPLIED);
        List<Field> again = fieldsOf(nextForm());

        Assert.assertTrue(Long.parseLong(valueOf(first, "timestamp")) < before);
        Assert.assertTrue(Long.parseLong(valueOf(again, "timestamp")) >= before);
        Assert.assertNotEquals(valueOf(first, "checksum256"), valueOf(again, "checksum256"));
        Assert.assertEquals(checksumOf(again, "salt"), valueOf(again, "checksum256"));
    }

    /** The connection is the one the app asked for: from its factory, with its headers and its timeout, on a tagged socket */
    @Test
    public void aFile_goesThroughTheConnectionTheAppAskedFor() throws Exception {
        List<HttpURLConnection> opened = new ArrayList<>();
        List<Integer> tags = new ArrayList<>();
        start(config().addCustomNetworkRequestHeaders(Collections.singletonMap("X-App", "yes")).setRequestTimeoutDuration(7).setConnectionFactory(url -> {
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            if (ENDPOINT.equals(url.getPath())) {
                opened.add(connection);
                tags.add(TrafficStats.getThreadStatsTag());
            }
            return connection;
        }));
        TrafficStats.setThreadStatsTag(5);
        try {
            send("device", DeviceIdType.DEVELOPER_SUPPLIED);
            Assert.assertEquals("the thread has its own tag again", 5, TrafficStats.getThreadStatsTag());
        } finally {
            TrafficStats.clearThreadStatsTag();
        }
        Assert.assertEquals("yes", nextForm().getHeader("X-App"));
        Assert.assertEquals(1, opened.size());
        Assert.assertEquals(7000, opened.get(0).getConnectTimeout());
        Assert.assertEquals(7000, opened.get(0).getReadTimeout());
        Assert.assertEquals(Collections.singletonList(UtilsNetworking.SOCKET_TAG), tags);
    }

    /** A server with TLS is reached with the socket factory of the app */
    @Test
    public void aFile_isSentWithTheTlsSettingsOfTheApp() {
        SSLSocketFactory tls = Mockito.mock(SSLSocketFactory.class);
        HttpsURLConnection secure = Mockito.mock(HttpsURLConnection.class);
        start(config().setServerURL("https://secure.server").setCustomSSLSocketFactory(tls).setConnectionFactory(url -> {
            if (!ENDPOINT.equals(url.getPath())) {
                throw new IOException("only the file is sent");
            }
            return secure;
        }));
        send("device", DeviceIdType.DEVELOPER_SUPPLIED);
        Mockito.verify(secure).setSSLSocketFactory(tls);
    }

    /** Nothing is sent while networking is off or the device ID is a temporary one, and the caller is told */
    @Test
    public void aFile_isNotSentWhileNothingMayBe() throws Exception {
        start(config());
        countly.moduleConfiguration.currentVNetworking = false;
        Assert.assertNull(send("device", DeviceIdType.DEVELOPER_SUPPLIED));
        countly.moduleConfiguration.currentVNetworking = true;
        countly.deviceId().enableTemporaryIdMode();
        Assert.assertNull(send("device", DeviceIdType.DEVELOPER_SUPPLIED));
        Assert.assertNull(nextForm());

        countly.deviceId().setID("device after");
        Assert.assertEquals(200, send("device", DeviceIdType.DEVELOPER_SUPPLIED).status);
        Assert.assertNotNull(nextForm());
    }

    /** The caller gets the status and the text of every answer, and the status 0 when none came */
    @Test
    public void theAnswer_isGivenBackAsItCame() throws Exception {
        start(config());
        for (int status : new int[] { 200, 409, 413, 500 }) {
            answer.set(new MockResponse().setResponseCode(status).setBody("<html>\n" + status + "</html>"));
            ServerAnswer answered = send("device", DeviceIdType.DEVELOPER_SUPPLIED);
            Assert.assertEquals(status, answered.status);
            Assert.assertEquals("<html>\n" + status + "</html>", answered.text);
        }
        answer.set(new MockResponse().setResponseCode(500));
        Assert.assertEquals("", send("device", DeviceIdType.DEVELOPER_SUPPLIED).text);

        server.shutdown();
        ServerAnswer none = send("device", DeviceIdType.DEVELOPER_SUPPLIED);
        Assert.assertEquals(0, none.status);
        Assert.assertEquals("", none.text);
    }

    /** A parameter without a value is sent as an empty field */
    @Test
    public void anEmptyParameter_isAnEmptyField() throws Exception {
        start(config());
        countly.connectionQueue_.createConnectionProcessor().sendFile("empty=&other=1", ENDPOINT, new RequestFile("part", "part.gz", "application/gzip", CONTENT));
        List<Field> sent = fieldsOf(nextForm());
        Assert.assertEquals(Arrays.asList("empty", "other", "part"), namesOf(sent));
        Assert.assertEquals("", valueOf(sent, "empty"));
    }

    /** The picture of a user comes before the parameter with its path, and the checksum is the last field, also without a salt */
    @Test
    public void aPicture_isSentWithTheParametersOfItsRequest() throws Exception {
        File picture = new File(context.getCacheDir(), "me.png");
        try (FileOutputStream output = new FileOutputStream(picture)) {
            output.write(CONTENT);
        }
        for (String salt : new String[] { "salt & 100%", null }) {
            TestUtils.getCountlyStore().clear();
            start(config().setParameterTamperingProtectionSalt(salt));
            countly.userProfile().setProperty("name", "Jane & Co = 1");
            countly.userProfile().setProperty("picturePath", picture.getPath());
            countly.userProfile().save();

            RecordedRequest request = nextForm();
            Assert.assertEquals("POST /i HTTP/1.1", request.getRequestLine());
            List<Field> sent = fieldsOf(request);
            List<String> expected = new ArrayList<>(PARAMETERS.subList(0, PARAMETERS.size() - 1));
            expected.addAll(Arrays.asList("user_details", "file", "picturePath", "rr", "checksum256"));
            Assert.assertEquals(expected, namesOf(sent));
            Field file = sent.remove(expected.indexOf("file"));
            Assert.assertEquals("Content-Disposition: form-data; name=\"file\"; filename=\"me.png\"\r\nContent-Type: image/png", file.head);
            Assert.assertArrayEquals(CONTENT, file.value);
            Assert.assertEquals(picture.getPath(), valueOf(sent, "picturePath"));
            Assert.assertEquals("Content-Disposition: form-data; name=\"app_key\"", sent.get(0).head);
            Assert.assertEquals(checksumOf(sent, String.valueOf(salt)), valueOf(sent, "checksum256"));
            countly.halt();
        }
    }
}
