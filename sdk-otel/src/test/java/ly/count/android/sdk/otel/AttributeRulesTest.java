package ly.count.android.sdk.otel;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AttributeRulesTest {

    @Rule public final Harness harness = new Harness();
    private final AttributeRules rules = new AttributeRules(3, 10);

    @Test public void everySupportedTypeKeepsItsType() {
        assertEquals(Attributes.of(AttributeKey.stringKey("k"), "text"), rules.toAttributes("k", "text"));
        assertEquals(Attributes.of(AttributeKey.stringKey("k"), ""), rules.toAttributes("k", ""));
        assertEquals(Attributes.of(AttributeKey.stringKey("k"), "c"), rules.toAttributes("k", 'c'));
        assertEquals(Attributes.of(AttributeKey.stringKey("k"), "built"), rules.toAttributes("k", new StringBuilder("built")));
        assertEquals(Attributes.of(AttributeKey.booleanKey("k"), false), rules.toAttributes("k", false));
        for (Object whole : new Object[] { 7, 7L, (short) 7, (byte) 7 }) {
            assertEquals(Attributes.of(AttributeKey.longKey("k"), 7L), rules.toAttributes("k", whole));
        }
        assertEquals(Attributes.of(AttributeKey.longKey("k"), Long.MIN_VALUE), rules.toAttributes("k", Long.MIN_VALUE));
        assertEquals(Attributes.of(AttributeKey.doubleKey("k"), 0.5), rules.toAttributes("k", 0.5));
        assertEquals(Attributes.of(AttributeKey.doubleKey("k"), 0.5), rules.toAttributes("k", 0.5f));
        assertTrue(harness.log().isEmpty());
    }

    @Test public void listsAndArraysKeepOneType() {
        Attributes longs = Attributes.of(AttributeKey.longArrayKey("k"), Arrays.asList(1L, 2L));
        assertEquals(longs, rules.toAttributes("k", Arrays.asList(1, 2)));
        assertEquals(longs, rules.toAttributes("k", new int[] { 1, 2 }));
        assertEquals(longs, rules.toAttributes("k", new long[] { 1, 2 }));
        assertEquals(longs, rules.toAttributes("k", new Object[] { 1, 2L }));
        Attributes doubles = Attributes.of(AttributeKey.doubleArrayKey("k"), Arrays.asList(1.0, 2.5));
        assertEquals(doubles, rules.toAttributes("k", new double[] { 1, 2.5 }));
        assertEquals(doubles, rules.toAttributes("k", new float[] { 1, 2.5f }));
        assertEquals(doubles, rules.toAttributes("k", Arrays.asList(1, 2.5)));
        assertEquals(Attributes.of(AttributeKey.booleanArrayKey("k"), Arrays.asList(true, false)), rules.toAttributes("k", new boolean[] { true, false }));
        assertEquals(Attributes.of(AttributeKey.stringArrayKey("k"), Arrays.asList("a", "1", "true")), rules.toAttributes("k", Arrays.asList("a", 1, true)));
        assertTrue(harness.log().isEmpty());
    }

    @Test public void unusableValuesAreLeftOutWithAWarning() {
        assertTrue(rules.toAttributes("k", new Object()).isEmpty());
        assertTrue(rules.toAttributes("k", Collections.singletonMap("a", 1)).isEmpty());
        assertTrue(rules.toAttributes("k", Double.NaN).isEmpty());
        assertTrue(rules.toAttributes("k", Float.POSITIVE_INFINITY).isEmpty());
        assertTrue(rules.toAttributes(null, "v").isEmpty());
        assertTrue(rules.toAttributes("", "v").isEmpty());
        assertEquals(6, harness.warnings("[AttributeRules]").size());

        assertEquals(Attributes.of(AttributeKey.longArrayKey("k"), Collections.singletonList(1L)),
            rules.toAttributes("k", Arrays.asList(null, 1, new Object(), Double.NaN)));
        assertEquals(9, harness.warnings("[AttributeRules]").size());
    }

    @Test public void aMissingValueMeansNotGiven() {
        assertTrue(rules.toAttributes("k", (Object) null).isEmpty());
        assertTrue(rules.toAttributes(null).isEmpty());
        assertTrue(harness.log().isEmpty());
    }

    @Test public void longTextIsCut() {
        assertEquals("0123456789", rules.cut("0123456789"));
        assertTrue(harness.log().isEmpty());
        assertEquals("0123456789", rules.toAttributes("k", "0123456789ABC").get(AttributeKey.stringKey("k")));
        assertEquals(Arrays.asList("0123456789", "b"), rules.toAttributes("k", Arrays.asList("0123456789ABC", "b")).get(AttributeKey.stringArrayKey("k")));
        assertEquals(2, harness.warnings("cut").size());
        assertEquals("a character of two is not split", "012345678", rules.cut("012345678😀"));

        char[] trace = new char[AttributeRules.LONG_TEXT_LIMIT + 1];
        Arrays.fill(trace, 'x');
        assertEquals(AttributeRules.LONG_TEXT_LIMIT, rules.toAttributes("exception.stacktrace", new String(trace)).get(AttributeKey.stringKey("exception.stacktrace")).length());
    }

    @Test public void attributesOverTheCountLimitAreCut() {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            values.put("k" + i, i);
        }
        assertEquals(3, rules.cut(rules.toAttributes(values)).size());
        assertEquals(1, harness.warnings("keeping 3 of 5 attributes").size());
    }

    @Test public void secretsAreTakenOutOfUrls() {
        String[][] cases = {
            { "https://a.example/p?q=1", "https://a.example/p?q=1" },
            { "https://user:pass@a.example/p", "https://REDACTED@a.example/p" },
            { "https://a.example/p?token=abc&q=1", "https://a.example/p?token=REDACTED&q=1" },
            { "https://a.example/p?q=1&Access_Token=abc#x", "https://a.example/p?q=1&Access_Token=REDACTED#x" },
            { "https://a.example/cb#access_token=abc&state=1", "https://a.example/cb#access_token=REDACTED&state=1" },
            { "https://a.example/p?app_key=a&api_key=b&apikey=c&password=d&secret=e&client_secret=f&sig=g&auth_token=h", "https://a.example/p?app_key=REDACTED&api_key=REDACTED&apikey=REDACTED&password=REDACTED&secret=REDACTED&client_secret=REDACTED&sig=REDACTED&auth_token=REDACTED" },
            { "https://s3.example/o?X-Amz-Signature=abc&X-Amz-Date=1", "https://s3.example/o?X-Amz-Signature=REDACTED&X-Amz-Date=1" },
            { "/p?user_access_token=a&access-token=b&x-api-key=c&new_password=d&passcode=e&SAMLResponse=f&jwt=g&id_token_hint=h&auth%5Fkey=i",
                "/p?user_access_token=REDACTED&access-token=REDACTED&x-api-key=REDACTED&new_password=REDACTED&passcode=REDACTED&SAMLResponse=REDACTED&jwt=REDACTED&id_token_hint=REDACTED&auth%5Fkey=REDACTED" },
            { "/p?monkey=1&tokens=2&author=3&100%=4&token=&token", "/p?monkey=1&tokens=2&author=3&100%=4&token=&token" },
            { "https://a.example/tokens/a?q=$1", "https://a.example/tokens/a?q=$1" },
            { "https://a.example/p?monkey=1&design=2&mail=me@b.example", "https://a.example/p?monkey=1&design=2&mail=me@b.example" },
        };
        for (String[] pair : cases) {
            assertEquals(pair[1], AttributeRules.redactUrl(pair[0]));
        }
        AttributeRules wide = new AttributeRules(10, 1000);
        List<String> urlKeys = Arrays.asList("url.full", "url.query", "url.original", "http.url", "http.target");
        for (String key : urlKeys) {
            assertEquals("/p?token=REDACTED", wide.toAttributes(key, "/p?token=abc").get(AttributeKey.stringKey(key)));
        }
        assertEquals("/p?token=abc", wide.toAttributes("note", "/p?token=abc").get(AttributeKey.stringKey("note")));
        assertEquals("token=REDACTED&q=1", wide.toAttributes("url.query", "token=abc&q=1").get(AttributeKey.stringKey("url.query")));
    }

    @Test public void secretsAreTakenOutOfEveryUrlInAText() {
        String[][] cases = {
            { "GET https://ann:pass@a.example/a?token=abc failed (/b?page=2&sig=abc).", "GET https://REDACTED@a.example/a?token=REDACTED failed (/b?page=2&sig=REDACTED)." },
            { "no URL here, a@b.c wrote: token=abc", "no URL here, a@b.c wrote: token=abc" },
            { "costs $1 \\ at https://a.example/?q=$2", "costs $1 \\ at https://a.example/?q=$2" },
            { "", "" },
        };
        for (String[] pair : cases) {
            assertEquals(pair[1], AttributeRules.redactText(pair[0]));
        }
        AttributeRules wide = new AttributeRules(10, 1000);
        for (String key : Arrays.asList("exception.message", "exception.stacktrace")) {
            assertEquals("at https://a.example/?token=REDACTED", wide.toAttributes(key, "at https://a.example/?token=abc").get(AttributeKey.stringKey(key)));
        }
        assertEquals("", wide.message(null));
        char[] many = new char[200_000];
        Arrays.fill(many, '?');
        long start = System.nanoTime();
        AttributeRules.redactText(new String(many));
        Arrays.fill(many, 'a');
        AttributeRules.redactText(new String(many) + "#");
        assertTrue("a long text takes no long time", System.nanoTime() - start < 2_000_000_000L);
    }
}
