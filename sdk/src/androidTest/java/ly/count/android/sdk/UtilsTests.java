package ly.count.android.sdk;

import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

@RunWith(AndroidJUnit4.class)
public class UtilsTests {

    @Before
    public void setUp() {
        Countly.sharedInstance().setLoggingEnabled(true);
    }

    @After
    public void tearDown() {
    }

    @Test
    public void isEmpty() {
        Assert.assertTrue(Utils.isNullOrEmpty(""));
        Assert.assertTrue(Utils.isNullOrEmpty(null));

        Assert.assertFalse(Utils.isNullOrEmpty("aa"));
        Assert.assertFalse(Utils.isNullOrEmpty("1123āšē"));
    }

    @Test
    public void isNotEmpty() {
        Assert.assertFalse(Utils.isNotNullOrEmpty(""));
        Assert.assertFalse(Utils.isNotNullOrEmpty(null));

        Assert.assertTrue(Utils.isNotNullOrEmpty("aa"));
        Assert.assertTrue(Utils.isNotNullOrEmpty("1123āšē"));
    }

    /**
     * A simple verification that 'joinCountlyStore' is performing as expected
     */
    @Test
    public void joinCountlyStore() {
        List<String> a = new ArrayList<>();
        a.add("a");
        a.add("11b");
        a.add("cd22");
        String res = Utils.joinCountlyStore(a, ";");
        Assert.assertEquals(res, "a;11b;cd22");
    }

    @Test
    public void APITargeting() {
        //The supported versions should be above this value
        Assert.assertTrue(Build.VERSION.SDK_INT >= 21);
        Assert.assertTrue(Build.VERSION.SDK_INT <= 37);
    }

    /**
     * For verifying if formatTimeDifference returns correct time information from milliseconds
     */
    @Test
    public void timeFormatterTests() {
        Assert.assertEquals("-1 millisecond(s)", Utils.formatTimeDifference(-1));
        Assert.assertEquals("0 millisecond(s)", Utils.formatTimeDifference(0));
        Assert.assertEquals("5 millisecond(s)", Utils.formatTimeDifference(5));
        Assert.assertEquals("1 second(s)", Utils.formatTimeDifference(1000));
        Assert.assertEquals("2 second(s)", Utils.formatTimeDifference(2000));
        Assert.assertEquals("1 minute(s)", Utils.formatTimeDifference(60_000));
        Assert.assertEquals("20 minute(s)", Utils.formatTimeDifference(1_200_000));
        Assert.assertEquals("1 hour(s)", Utils.formatTimeDifference(3_600_000));
        Assert.assertEquals("2 hour(s)", Utils.formatTimeDifference(9_600_000)); // instead of ~2.5
        Assert.assertEquals("1 day(s) and 0 hour(s)", Utils.formatTimeDifference(86_400_000));
        Assert.assertEquals("9 day(s) and 7 hour(s)", Utils.formatTimeDifference(804_000_000));
        Assert.assertEquals("1 month(s) and 0 day(s)", Utils.formatTimeDifference(2_592_000_000L));
        Assert.assertEquals("2 month(s) and 27 day(s)", Utils.formatTimeDifference(7_522_090_000L));
    }

    /**
     * Verifying if the isRequestTooOld works correctly if a request has a timestamp
     */
    @Test
    public void isRequestTooOld_validRequest() {
        String request = "request&timestamp=1692963331000";
        boolean result = Utils.isRequestTooOld(request, 1, "Test", mock(ModuleLog.class));
        assertTrue(result);
    }

    /**
     * Verifying if the isRequestTooOld works correctly if a request does not have a timestamp
     */
    @Test
    public void isRequestTooOld_noTimestampInRequest() {
        String request = "request";
        boolean result = Utils.isRequestTooOld(request, 1, "Test", mock(ModuleLog.class));
        assertFalse(result);
    }

    /**
     * Verifying if the isRequestTooOld works correctly if a negative dropAge provided
     */
    @Test
    public void isRequestTooOld_negativeZeroDropAge() {
        String request = "request&timestamp=1692963331000";
        boolean result = Utils.isRequestTooOld(request, -1, "Test", mock(ModuleLog.class));
        assertFalse(result);

        result = Utils.isRequestTooOld(request, 0, "Test", mock(ModuleLog.class));
        assertFalse(result);
    }

    /**
     * Verifying if the isRequestTooOld works correctly if the request has an invalid timestamp
     */
    @Test
    public void isRequestTooOld_invalidTimestamp() {
        String request = "request&timestamp=invalid_timestamp";
        boolean result = Utils.isRequestTooOld(request, 1, "Test", mock(ModuleLog.class));
        assertFalse(result);
    }

    /**
     * Verify if the extractValueFromString works correctly with different requests
     */
    @Test
    public void extractValuesFromString() {
        // extraction part is at the center
        String[] extractResult = Utils.extractValueFromString("sth&new_end_point=o/sdk&sthelse", "&new_end_point=", "&");
        Assert.assertEquals("sth&sthelse", extractResult[0]);
        Assert.assertEquals("o/sdk", extractResult[1]);

        // extraction part is at the center with double ending string
        extractResult = Utils.extractValueFromString("sth&new_end_point=o/sdk&sthelse&", "&new_end_point=", "&");
        Assert.assertEquals("sth&sthelse&", extractResult[0]);
        Assert.assertEquals("o/sdk", extractResult[1]);

        // extraction part does not exist
        extractResult = Utils.extractValueFromString("sth&", "&new_end_point=", "&");
        Assert.assertEquals("sth&", extractResult[0]);
        Assert.assertNull(extractResult[1]);

        // only starting string
        extractResult = Utils.extractValueFromString("&new_end_point=", "&new_end_point=", "&");
        Assert.assertEquals("", extractResult[0]);
        Assert.assertEquals("", extractResult[1]);
    }

    /**
     * "splitIntoParams" with null, empty, and junk values
     * Returned maps should be empty
     */
    @Test
    public void splitIntoParams_badValues() {
        Assert.assertTrue(Utils.splitIntoParams(null, new ModuleLog()).isEmpty());
        Assert.assertTrue(Utils.splitIntoParams("", new ModuleLog()).isEmpty());
        Assert.assertTrue(Utils.splitIntoParams(" ", new ModuleLog()).isEmpty());
    }

    /**
     * "splitIntoParams" with garbage params
     * Returned maps should contain only valid params
     */
    @Test
    public void splitIntoParams_junkValues() {
        Assert.assertTrue(Utils.splitIntoParams("aa,bbb", new ModuleLog()).isEmpty());
        Assert.assertTrue(Utils.splitIntoParams("aaa=", new ModuleLog()).isEmpty());
        Assert.assertTrue(Utils.splitIntoParams("bbb&", new ModuleLog()).isEmpty());

        Map<String, String> result = Utils.splitIntoParams("aaa=bbb=ccc&ddd=eee", new ModuleLog());
        Assert.assertEquals(1, result.size());
        Assert.assertEquals("eee", result.get("ddd"));
    }

    /**
     * "splitIntoParams" with valid params
     * Returned maps should contain all expected params
     */
    @Test
    public void splitIntoParams_validValues() {
        Map<String, String> result = Utils.splitIntoParams("aaa=bbb", new ModuleLog());
        Assert.assertEquals(1, result.size());
        Assert.assertEquals("bbb", result.get("aaa"));

        result = Utils.splitIntoParams("aaa=bbb&ccc=ddd", new ModuleLog());
        Assert.assertEquals(2, result.size());
        Assert.assertEquals("bbb", result.get("aaa"));
        Assert.assertEquals("ddd", result.get("ccc"));
    }

    /**
     * "combineParamsIntoRequest" with null
     * It gives an assertion error because function is not accepting null values
     */
    @Test(expected = AssertionError.class)
    public void combineParamsIntoRequest_badValues_assertionError() {
        Assert.assertNull(Utils.combineParamsIntoRequest(null));
    }

    /**
     * "combineParamsIntoRequest" with empty map
     * Returned string should be empty
     */
    @Test
    public void combineParamsIntoRequest_badValues() {
        Assert.assertTrue(Utils.combineParamsIntoRequest(new HashMap<>()).isEmpty());
    }

    /**
     * "combineParamsIntoRequest" with valid maps
     * Returned string should be constructed as expected
     */
    @Test
    public void combineParamsIntoRequest_validValues() {
        Map<String, String> params = new HashMap<>();
        params.put("aaa", "bbb");

        Assert.assertEquals("aaa=bbb", Utils.combineParamsIntoRequest(params));
        params.clear();

        params.put("aaa", "bbb");
        params.put("ccc", "ddd");
        Assert.assertEquals("aaa=bbb&ccc=ddd", Utils.combineParamsIntoRequest(params));
    }

    // ===== Scheme policy (shared chokepoint for content / feedback / push link + sub-resource security) =====

    /** Default (no allow-list) mode: dangerous local/script schemes are denied, everything else allowed. */
    @Test
    public void isExternalSchemeAllowed_defaultDenylist() {
        // allowed (not dangerous)
        Assert.assertTrue(Utils.isExternalSchemeAllowed("https", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("http", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("myapp", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("market", new HashSet<>()));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("tel", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("mailto", null));
        // blob is a runtime-generated asset of the page itself, not a link target -> not denylisted
        Assert.assertTrue(Utils.isExternalSchemeAllowed("blob", null));
        // denied (dangerous), case-insensitive
        Assert.assertFalse(Utils.isExternalSchemeAllowed("file", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("content", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("javascript", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("jar", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("zip", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("intent", null));
        // data: is denied for dispatch, but not as a sub-resource
        Assert.assertFalse(Utils.isExternalSchemeAllowed("data", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("DATA", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("FILE", null));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("JavaScript", null));
        // null scheme is never allowed
        Assert.assertFalse(Utils.isExternalSchemeAllowed(null, null));
    }

    /** The denylist is the same at both sinks: outbound links and WebView sub-resources. */
    @Test
    public void schemePolicy_sameDenylistAtBothSinks() {
        for (String dangerous : Arrays.asList("file", "content", "javascript", "jar", "zip", "intent", "data")) {
            Assert.assertFalse(Utils.isExternalSchemeAllowed(dangerous, null));
            Assert.assertFalse(Utils.isWebContentSchemeAllowed(dangerous, null));
        }
        // blob is a runtime-generated asset of the page itself -> not denylisted at either sink
        Assert.assertTrue(Utils.isExternalSchemeAllowed("blob", null));
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("blob", null));
        // https and deep links are unaffected at both sinks
        Assert.assertTrue(Utils.isExternalSchemeAllowed("https", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("myapp", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("tel", null));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("market", null));
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("https", null));
        // an explicit allow-list still overrides the dispatch denylist (documented escape hatch)
        Assert.assertTrue(Utils.isExternalSchemeAllowed("data", new HashSet<>(Arrays.asList("data"))));
    }

    /** Allow-list mode: only listed schemes pass (case-insensitive), the default denylist is omitted. */
    @Test
    public void isExternalSchemeAllowed_allowlistMode() {
        Set<String> allow = new HashSet<>(Arrays.asList("https", "myapp"));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("https", allow));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("HTTPS", allow));
        Assert.assertTrue(Utils.isExternalSchemeAllowed("myapp", allow));
        Assert.assertFalse(Utils.isExternalSchemeAllowed("http", allow));   // not listed
        Assert.assertFalse(Utils.isExternalSchemeAllowed("market", allow)); // not listed
        Assert.assertFalse(Utils.isExternalSchemeAllowed("file", allow));   // not listed
        // an explicit allow-list can even opt a normally-dangerous scheme back in
        Assert.assertTrue(Utils.isExternalSchemeAllowed("content", new HashSet<>(Arrays.asList("content"))));
    }

    /** Sub-resource policy: https always loads (serves the content); other schemes follow the link policy. */
    @Test
    public void isWebContentSchemeAllowed_httpsAlwaysAllowed_httpOptIn() {
        // https always allowed, even in allow-list mode that omits it
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("https", null));
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("HTTPS", new HashSet<>(Arrays.asList("myapp"))));
        // http: allowed in default denylist mode, but NOT auto-allowed in allow-list mode (opt-in)
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("http", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("http", new HashSet<>(Arrays.asList("myapp"))));
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("http", new HashSet<>(Arrays.asList("http"))));
        // data: is denied as a sub-resource too, unless an allow-list opts it back in
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("data", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("DATA", new HashSet<>(Arrays.asList("myapp"))));
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("data", new HashSet<>(Arrays.asList("data"))));
        // blob is not denylisted, but an allow-list still governs it
        Assert.assertTrue(Utils.isWebContentSchemeAllowed("blob", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("blob", new HashSet<>(Arrays.asList("myapp"))));
        // dangerous schemes still blocked
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("file", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("javascript", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed("content", null));
        Assert.assertFalse(Utils.isWebContentSchemeAllowed(null, null));
    }

    /** normalizeSchemeSet lower-cases, tolerates nulls, and never returns null. */
    @Test
    public void normalizeSchemeSet_nullSafeLowercased() {
        Assert.assertTrue(Utils.normalizeSchemeSet(null).isEmpty());
        Set<String> out = Utils.normalizeSchemeSet(Arrays.asList("HTTPS", "MyApp", null, "tel"));
        Assert.assertEquals(3, out.size());
        Assert.assertTrue(out.contains("https"));
        Assert.assertTrue(out.contains("myapp"));
        Assert.assertTrue(out.contains("tel"));
        Assert.assertFalse(out.contains("HTTPS"));
    }

    /**
     * An emoji is two chars in Java. One of them alone, as a cut in the middle leaves it, can not be written as UTF-8 and becomes
     * U+FFFD; both together stay the emoji, and a text without a half is returned as it is.
     */
    @Test
    public void wholeCharacters_replacesHalves() {
        for (String whole : new String[] { "", "plain", "\u00e7\uff0c", "a\uD83D\uDE00b", "\uD83D\uDE00\uD83D\uDE00" }) {
            Assert.assertSame(whole, Utils.wholeCharacters(whole));
        }
        Assert.assertEquals("a\uFFFD", Utils.wholeCharacters("a\uD83D"));
        Assert.assertEquals("\uFFFDa", Utils.wholeCharacters("\uDE00a"));
        Assert.assertEquals("\uFFFD\uFFFD", Utils.wholeCharacters("\uDE00\uD83D"));
        Assert.assertEquals("\uFFFD\uD83D\uDE00\uFFFD", Utils.wholeCharacters("\uD83D\uD83D\uDE00\uDE00"));
    }
}
