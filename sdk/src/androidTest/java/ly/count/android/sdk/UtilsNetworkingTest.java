package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class UtilsNetworkingTest {

    @Before
    public void setUp() {
        Countly.sharedInstance().setLoggingEnabled(true);
    }

    @After
    public void tearDown() {
    }

    @Test
    public void testIsValidUrl() {
        Assert.assertFalse(UtilsNetworking.isValidURL(""));
        Assert.assertFalse(UtilsNetworking.isValidURL(null));
        Assert.assertFalse(UtilsNetworking.isValidURL("113"));
        Assert.assertFalse(UtilsNetworking.isValidURL("sdfsdfgdg dfsd sdf dsf sdf"));
        Assert.assertFalse(UtilsNetworking.isValidURL("www.d.dd"));

        Assert.assertTrue(UtilsNetworking.isValidURL("http:/www.d.dd"));
        Assert.assertTrue(UtilsNetworking.isValidURL("http://www.d.dd"));
        Assert.assertTrue(UtilsNetworking.isValidURL("https://www.d.dd"));
    }

    @Test
    public void testEncodeDecode() {
        String[] list = { "132", "āšēŗŗ", "&#(%^$(&#^@$%$&!_)@(*#_$", " ds fdsf 8ds7f0d&)(^ F*(D&F%S( SD%(F" };

        for (String item : list) {
            Assert.assertEquals(UtilsNetworking.urlDecodeString(UtilsNetworking.urlEncodeString(item)), item);
        }
    }

    @Test
    public void testEncode() {
        String a = "&#(%^$(&#^@$%$&!_)@(_$";
        String b = "%26%23%28%25%5E%24%28%26%23%5E%40%24%25%24%26%21_%29%40%28_%24";

        Assert.assertEquals(UtilsNetworking.urlEncodeString(a), b);
    }

    /**
     * Half of an emoji is encoded as U+FFFD, and a whole emoji as it is.
     */
    @Test
    public void urlEncodeString_replacesHalfACharacter() {
        Assert.assertEquals("a%EF%BF%BDb%F0%9F%98%80", UtilsNetworking.urlEncodeString("a\uD83Db\uD83D\uDE00"));
    }

    /**
     * Half of an emoji in any text the app gives is sent as U+FFFD: in an event, a user property, a crash, a metric and the
     * device ID.
     */
    @Test
    public void halfACharacter_isSentAsTheReplacementCharacter() {
        CountlyStore store = new CountlyStore(TestUtils.getContext(), new ModuleLog());
        store.clear();
        Countly countly = new Countly().init(new CountlyConfig(TestUtils.getApplication(), "appkey", "http://test.count.ly").setDeviceId("user\uD83D")
            .setMetricOverride(Collections.singletonMap("_app_version", "1\uD83D")).enableManualSessionControl());
        try {
            countly.sessions().beginSession();
            Map<String, Object> half = new HashMap<>();
            half.put("text", "a\uD83D");
            countly.events().recordEvent("half", half);
            countly.userProfile().setProperty("text", "a\uD83D");
            countly.userProfile().save();
            countly.crashes().recordHandledException(new IllegalStateException("a\uD83D"));

            String requests = store.getRequestQueueRaw();
            for (String param : new String[] { "events", "user_details", "crash", "metrics", "device_id", "av" }) {
                Matcher value = Pattern.compile("(?:^|[&:])" + param + "=([^&:]*)").matcher(requests);
                Assert.assertTrue(param, value.find());
                Assert.assertTrue(param + ": " + value.group(1), value.group(1).contains("%EF%BF%BD"));
            }
        } finally {
            countly.halt();
        }
    }

    @Test
    public void testDecode() {
        String a = "GFģšģīūŗģ($^#^$";
        String b = "GF%C4%A3%C5%A1%C4%A3%C4%AB%C5%AB%C5%97%C4%A3%28%24%5E%23%5E%24";

        Assert.assertEquals(UtilsNetworking.urlDecodeString(b), a);
    }

    @Test
    public void testSHA256() {
        String[] list_a = { "435687gyhfdgfdhg784engģšģģ€»€–’€’€’€–’€’–", "908hdg234-hbFDSFSREģšņēŗ", "908hdg sfdg 234-hbFdsfg D \"\"::$#F GF !@#$%^&*()+_ fdsh fghg" };
        String[] list_b = { "c641f7596a2959479d66f5b1ff9d11b5aaa24c185e27a636de242fab1e19d924", "3d8ad9c4c9194e2e1be44b408849bc4bad1c2624196440d016e14217ce2d5d24", "78cb302c277088418b8c91332eac2e336f6de107f3a336ddf05333b74778b92c" };

        for (int a = 0; a < list_a.length; a++) {
            Assert.assertEquals(UtilsNetworking.sha256Hash(list_a[a], new ModuleLog()), list_b[a]);
        }
    }

    /**
     * A resource on the default instance's server, such as a push image, goes through the SSL socket factory that
     * instance's requests use, so a server trusted only through a custom factory or pinning serves it as well. A resource
     * on another host gets a plain connection, and so does every resource while the instance is not running.
     */
    @Test
    public void openResourceConnection_usesTheInstanceFactoryForItsOwnHostOnly() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        SSLSocketFactory customFactory = context.getSocketFactory();
        Countly.sharedInstance().halt();
        try {
            HttpsURLConnection notRunning = (HttpsURLConnection) UtilsNetworking.openResourceConnection(new URL("https://test.count.ly/image.png"));
            Assert.assertNotSame(customFactory, notRunning.getSSLSocketFactory());

            Countly.sharedInstance().init(TestUtils.createBaseConfig().setCustomSSLSocketFactory(customFactory));

            HttpsURLConnection ownHost = (HttpsURLConnection) UtilsNetworking.openResourceConnection(new URL("https://TEST.count.ly/image.png"));
            Assert.assertSame(customFactory, ownHost.getSSLSocketFactory());

            HttpsURLConnection otherHost = (HttpsURLConnection) UtilsNetworking.openResourceConnection(new URL("https://cdn.example.com/image.png"));
            Assert.assertNotSame(customFactory, otherHost.getSSLSocketFactory());

            Assert.assertFalse(UtilsNetworking.openResourceConnection(new URL("http://test.count.ly/image.png")) instanceof HttpsURLConnection);
        } finally {
            Countly.sharedInstance().halt();
        }
    }

}
