package ly.count.android.sdk;

import android.net.Uri;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.mockito.internal.util.collections.Sets;

@RunWith(AndroidJUnit4.class)
public class ModuleUserProfileTests {
    @Before
    public void setUp() {
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();
    }

    @After
    public void tearDown() {
        TestUtils.getCountlyStore().clear();
    }

    /**
     * Testing basic flow
     */
    @Test
    public void setAndSaveValues() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        Map<String, Object> userProperties = new ConcurrentHashMap<>();
        userProperties.put("name", "Test Test");
        userProperties.put("username", "test");
        userProperties.put("email", "test@gmail.com");
        userProperties.put("organization", "Tester");
        userProperties.put("phone", "+1234567890");
        userProperties.put("gender", "M");
        userProperties.put("picture", "http://domain.com/test.png");
        userProperties.put("byear", 2000);
        userProperties.put("key1", "value1");
        userProperties.put("key2", "value2");

        mCountly.userProfile().setProperties(userProperties);
        mCountly.userProfile().save();
        userProperties.remove("key1");
        userProperties.remove("key2");

        validateUserProfileRequest(userProperties, TestUtils.map("key1", "value1", "key2", "value2"));
    }

    /**
     * When recording an event, already not synced user profile data should be sent
     * before event sent, so event save will not be triggered
     */
    @Test
    public void SavingWritesEQIntoRQ() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        TestUtils.assertRQSize(0);
        mCountly.userProfile().setProperty("name", "Test Test");
        TestUtils.assertRQSize(0);

        mCountly.events().recordEvent("a");
        validateUserProfileRequest(TestUtils.map("name", "Test Test"), TestUtils.map());
    }

    /**
     * "increment" and "incrementBy" called again on the same key before a save add up
     */
    @Test
    public void combine_increment() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().increment("a");
        mCountly.userProfile().increment("a");
        mCountly.userProfile().incrementBy("b", 2);
        mCountly.userProfile().incrementBy("b", -5);
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map("a", json("{\"$inc\":2}"), "b", json("{\"$inc\":-3}")));
    }

    /**
     * "multiply" called again on the same key before a save multiplies the values
     */
    @Test
    public void combine_multiply() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().multiply("a", 2);
        mCountly.userProfile().multiply("a", 3);
        mCountly.userProfile().multiply("a", -1);
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map("a", json("{\"$mul\":-6}")));
    }

    /**
     * "saveMax" keeps the highest and "saveMin" the lowest value given before a save
     */
    @Test
    public void combine_saveMaxSaveMin() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().saveMax("max", 5);
        mCountly.userProfile().saveMax("max", 3);
        mCountly.userProfile().saveMax("max", 4);
        mCountly.userProfile().saveMin("min", 5);
        mCountly.userProfile().saveMin("min", 3);
        mCountly.userProfile().saveMin("min", 4);
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map("max", json("{\"$max\":5}"), "min", json("{\"$min\":3}")));
    }

    /**
     * "setOnce" called again on the same key before a save keeps the first value
     */
    @Test
    public void combine_setOnce() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().setOnce("a", "first");
        mCountly.userProfile().setOnce("a", "second");
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map("a", json("{\"$setOnce\":\"first\"}")));
    }

    /**
     * "push", "pushUnique" and "pull" called again on the same key before a save collect every value in call order
     */
    @Test
    public void combine_arrayModifiers() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().push("push", "a");
        mCountly.userProfile().push("push", "b");
        mCountly.userProfile().push("push", "a");
        mCountly.userProfile().pushUnique("unique", "c");
        mCountly.userProfile().pushUnique("unique", "d");
        mCountly.userProfile().pull("pull", "e");
        mCountly.userProfile().pull("pull", "f");
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map(
            "push", json("{\"$push\":[\"a\",\"b\",\"a\"]}"),
            "unique", json("{\"$addToSet\":[\"c\",\"d\"]}"),
            "pull", json("{\"$pull\":[\"e\",\"f\"]}")));
    }

    /**
     * Combined whole numbers are sent as whole numbers, and a decimal value makes the result a decimal
     */
    @Test
    public void combine_numberTypes() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().incrementBy("whole", 2);
        mCountly.userProfile().incrementBy("whole", 3);
        mCountly.moduleUserProfile.modifyCustomData("decimal", 1, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("decimal", 1.5, "$inc");
        mCountly.userProfile().save();

        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(1, RQ.length);
        JSONObject custom = new JSONObject(RQ[0].get("user_details")).getJSONObject("custom");
        Assert.assertEquals("{\"$inc\":5}", custom.getJSONObject("whole").toString());
        Assert.assertEquals(2.5, custom.getJSONObject("decimal").getDouble("$inc"), 0);
    }

    /**
     * Whole numbers are combined past the int range, up to 15 digits. A longer result, which the server would store as
     * text, is not combined: the pending change is saved first
     */
    @Test
    public void combine_outOfRange_savesPendingFirst() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().incrementBy("inc", Integer.MAX_VALUE);
        mCountly.userProfile().incrementBy("inc", Integer.MAX_VALUE);
        mCountly.userProfile().multiply("edge", 2_906_161);
        mCountly.userProfile().multiply("edge", 344_096_559);
        mCountly.userProfile().multiply("edge", -1);
        mCountly.userProfile().multiply("big", -1_000_000_000);
        mCountly.userProfile().multiply("big", 1_000_000);
        mCountly.userProfile().save();

        validateUserProfileRequest(0, 2, TestUtils.map(), TestUtils.map(
            "inc", json("{\"$inc\":4294967294}"),
            "edge", json("{\"$mul\":-999999999999999}"),
            "big", json("{\"$mul\":-1000000000}")));
        validateUserProfileRequest(1, 2, TestUtils.map(), TestUtils.map("big", json("{\"$mul\":1000000}")));
    }

    /**
     * A decimal result past 15 digits or past the range of a double is not combined: the pending change is saved first
     */
    @Test
    public void combine_decimalOutOfRange_savesPendingFirst() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.moduleUserProfile.modifyCustomData("long", 1e15, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("long", 0.5, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("infinite", 1e200, "$mul");
        mCountly.moduleUserProfile.modifyCustomData("infinite", 1e200, "$mul");
        mCountly.userProfile().save();

        validateUserProfileRequest(0, 3, TestUtils.map(), TestUtils.map("long", json("{\"$inc\":1.0E15}")));
        validateUserProfileRequest(1, 3, TestUtils.map(), TestUtils.map(
            "long", json("{\"$inc\":0.5}"),
            "infinite", json("{\"$mul\":1.0E200}")));
        validateUserProfileRequest(2, 3, TestUtils.map(), TestUtils.map("infinite", json("{\"$mul\":1.0E200}")));
    }

    /**
     * Changes made without the "users" consent are ignored, and the ones that are not saved when it is removed are dropped,
     * also when the views end with it. Giving the consent sends none of them
     */
    @Test
    public void changes_withoutConsent_areNotSentLater() throws JSONException {
        String[] usersAndViews = { Countly.CountlyFeatureNames.users, Countly.CountlyFeatureNames.views };
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig().setRequiresConsent(true));
        mCountly.userProfile().setProperty("name", "Jane");
        mCountly.userProfile().increment("k");

        mCountly.consent().giveConsent(usersAndViews);
        mCountly.views().startView("Home");
        mCountly.userProfile().setProperty("plan", "pro");
        mCountly.consent().removeConsent(usersAndViews);
        mCountly.consent().giveConsent(usersAndViews);
        mCountly.userProfile().save();
        Assert.assertEquals(0, TestUtils.queuedRequestsWith("user_details").size());

        mCountly.userProfile().setProperty("m", 1);
        mCountly.userProfile().save();
        Assert.assertEquals(1, TestUtils.queuedRequestsWith("user_details").size());
        Assert.assertEquals("{\"custom\":{\"m\":1}}", TestUtils.queuedRequestsWith("user_details").get(0).get("user_details"));
    }

    /**
     * A different modifier for a key with a pending modifier saves the pending changes first, then queues the new one
     */
    @Test
    public void differentModifier_savesPendingFirst() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().setProperty("name", "Name");
        mCountly.userProfile().increment("a");
        mCountly.userProfile().increment("b");
        TestUtils.assertRQSize(0);

        mCountly.userProfile().saveMax("a", 5);
        TestUtils.assertRQSize(1);
        mCountly.userProfile().save();

        validateUserProfileRequest(0, 2, TestUtils.map("name", "Name"), TestUtils.map("a", json("{\"$inc\":1}"), "b", json("{\"$inc\":1}")));
        validateUserProfileRequest(1, 2, TestUtils.map(), TestUtils.map("a", json("{\"$max\":5}")));
    }

    /**
     * A modifier for a key with a pending plain value saves the pending value first, then queues the modifier
     */
    @Test
    public void modifierAfterValue_savesPendingFirst() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().setProperty("a", 10);
        mCountly.userProfile().increment("a");
        mCountly.userProfile().save();

        validateUserProfileRequest(0, 2, TestUtils.map(), TestUtils.map("a", 10));
        validateUserProfileRequest(1, 2, TestUtils.map(), TestUtils.map("a", json("{\"$inc\":1}")));
    }

    /**
     * A plain value for a key with a pending modifier saves the pending modifier first, then queues the value,
     * and the other values given in the same call go with the value
     */
    @Test
    public void valueAfterModifier_savesPendingFirst() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().push("a", "x");
        mCountly.userProfile().setProperties(TestUtils.map("a", "plain", "b", "other", "name", "Name"));
        mCountly.userProfile().save();

        validateUserProfileRequest(0, 2, TestUtils.map(), TestUtils.map("a", json("{\"$push\":\"x\"}")));
        validateUserProfileRequest(1, 2, TestUtils.map("name", "Name"), TestUtils.map("a", "plain", "b", "other"));
    }

    /**
     * A new plain value for a key with a pending plain value replaces it, and changes of different keys go out
     * together in one request
     */
    @Test
    public void differentKeys_oneRequest() throws JSONException {
        Countly mCountly = new Countly().init(TestUtils.createBaseConfig());

        mCountly.userProfile().setProperty("v", "old");
        mCountly.userProfile().setProperty("v", "new");
        mCountly.userProfile().increment("inc");
        mCountly.userProfile().multiply("mul", 2);
        mCountly.userProfile().saveMax("max", 1);
        mCountly.userProfile().saveMin("min", 1);
        mCountly.userProfile().setOnce("once", "o");
        mCountly.userProfile().push("push", "p");
        mCountly.userProfile().pushUnique("unique", "u");
        mCountly.userProfile().pull("pull", "l");
        mCountly.userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map(
            "v", "new",
            "inc", json("{\"$inc\":1}"),
            "mul", json("{\"$mul\":2}"),
            "max", json("{\"$max\":1}"),
            "min", json("{\"$min\":1}"),
            "once", json("{\"$setOnce\":\"o\"}"),
            "push", json("{\"$push\":\"p\"}"),
            "unique", json("{\"$addToSet\":\"u\"}"),
            "pull", json("{\"$pull\":\"l\"}")));
    }

    /**
     * The combined and the split changes reach the server as the requests above, in call order
     */
    @Test
    public void combinedChanges_reachServerInOrder() throws Exception {
        final List<String> userDetails = new CopyOnWriteArrayList<>();
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                    String details = Uri.parse("http://h/?" + request.getBody().readUtf8()).getQueryParameter("user_details");
                    if (details == null) {
                        details = Uri.parse("http://h" + request.getPath()).getQueryParameter("user_details");
                    }
                    if (details != null) {
                        userDetails.add(details);
                    }
                    return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{\"result\":\"Success\"}");
                }
            });
            server.start();
            String serverUrl = server.url("/").toString();
            CountlyConfig config = new CountlyConfig(TestUtils.getApplication(), TestUtils.commonAppKey, serverUrl.substring(0, serverUrl.length() - 1))
                .setDeviceId(TestUtils.commonDeviceId).setLoggingEnabled(true);
            Countly mCountly = new Countly().init(config);

            mCountly.userProfile().increment("a");
            mCountly.userProfile().increment("a");
            mCountly.userProfile().saveMax("a", 5);
            mCountly.userProfile().saveMax("a", 3);
            mCountly.userProfile().save();
            mCountly.requestQueue().attemptToSendStoredRequests();

            for (int waited = 0; waited < 30_000 && userDetails.size() < 2; waited += 50) {
                Thread.sleep(50);
            }

            Assert.assertEquals(2, userDetails.size());
            Assert.assertEquals("{\"$inc\":2}", new JSONObject(userDetails.get(0)).getJSONObject("custom").getJSONObject("a").toString());
            Assert.assertEquals("{\"$max\":5}", new JSONObject(userDetails.get(1)).getJSONObject("custom").getJSONObject("a").toString());
        }
    }

    /**
     * Parses the text as a JSON object, to compare a modifier the request carries
     *
     * @param text the JSON text
     * @return the JSON object
     * @throws JSONException when the text is not a JSON object
     */
    private static JSONObject json(String text) throws JSONException {
        return new JSONObject(text);
    }

    // BELLOW TESTS THAT NEED TO BE REWORKED

    void assertAllValuesNull(ModuleUserProfile mup) {
        Assert.assertNull(mup.name);
        Assert.assertNull(mup.username);
        Assert.assertNull(mup.email);
        Assert.assertNull(mup.org);
        Assert.assertNull(mup.phone);
        Assert.assertNull(mup.gender);
        Assert.assertNull(mup.picture);
        Assert.assertEquals(0, mup.byear);
        Assert.assertNull(mup.custom);
        Assert.assertNull(mup.customMods);
    }

    void assertGivenCustomValues(Map<String, Object> data, ModuleUserProfile mup) {

        Assert.assertEquals(data.size(), mup.custom.size());

        for (Map.Entry<String, Object> entry : data.entrySet()) {
            String key = entry.getKey();
            String value = (String) entry.getValue();//todo rework to support more types

            Assert.assertEquals(value, mup.custom.get(key));
        }
    }

    void assertGivenValues(Map<String, Object> data, ModuleUserProfile mup) {

        if (data.containsKey("name")) {
            Assert.assertEquals(data.get("name"), mup.name);
        } else {
            Assert.assertNull(mup.name);
        }

        if (data.containsKey("username")) {
            Assert.assertEquals(data.get("username"), mup.username);
        } else {
            Assert.assertNull(mup.username);
        }

        if (data.containsKey("email")) {
            Assert.assertEquals(data.get("email"), mup.email);
        } else {
            Assert.assertNull(mup.email);
        }

        if (data.containsKey("organization")) {
            Assert.assertEquals(data.get("organization"), mup.org);
        } else {
            Assert.assertNull(mup.org);
        }

        if (data.containsKey("phone")) {
            Assert.assertEquals(data.get("phone"), mup.phone);
        } else {
            Assert.assertNull(mup.phone);
        }

        if (data.containsKey("picture")) {
            Assert.assertEquals(data.get("picture"), mup.picture);
        } else {
            Assert.assertNull(mup.picture);
        }

        if (data.containsKey("picturePath")) {
            Assert.assertEquals(data.get("picturePath"), mup.picturePath);
        } else {
            Assert.assertNull(mup.picturePath);
        }

        if (data.containsKey("gender")) {
            Assert.assertEquals(data.get("gender"), mup.gender);
        } else {
            Assert.assertNull(mup.gender);
        }

        if (data.containsKey("byear")) {
            Assert.assertEquals(Integer.parseInt((String) data.get("byear")), mup.byear);
        } else {
            Assert.assertEquals(0, mup.byear);
        }
    }

    HashMap<String, Object> createSetData_1() {
        Random rnd = new Random();
        HashMap<String, Object> data = new HashMap<>();
        data.put("name", "Test Test" + rnd.nextInt());
        data.put("username", "test" + rnd.nextInt());
        data.put("email", "test@gmail.com" + rnd.nextInt());
        data.put("organization", "Tester" + rnd.nextInt());
        data.put("phone", "+1234567890" + rnd.nextInt());
        data.put("gender", "M" + rnd.nextInt());
        data.put("picture", "http://domain.com/test.png" + rnd.nextInt());
        data.put("byear", "" + rnd.nextInt(100_000));

        return data;
    }

    HashMap<String, Object> createCustomSetData_1() {
        Random rnd = new Random();
        HashMap<String, Object> customdata = new HashMap<>();
        customdata.put("key" + rnd.nextInt(), "value" + rnd.nextInt());
        customdata.put("key" + rnd.nextInt(), "value2" + rnd.nextInt());
        customdata.put("key" + rnd.nextInt(), "value2" + rnd.nextInt());
        customdata.put("key" + rnd.nextInt(), "value2" + rnd.nextInt());
        customdata.put("key" + rnd.nextInt(), "value2" + rnd.nextInt());
        customdata.put("key" + rnd.nextInt(), "value2" + rnd.nextInt());

        return customdata;
    }

    @Test
    public void testSetData() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        HashMap<String, Object> data = new HashMap<>();
        data.put("name", "Test Test");
        data.put("username", "test");
        data.put("email", "test@gmail.com");
        data.put("organization", "Tester");
        data.put("phone", "+1234567890");
        data.put("gender", "M");
        data.put("picture", "http://domain.com/test.png");
        data.put("byear", "2000");
        data.put("key12", "value1");
        data.put("key22", "value2");
        mCountly.userProfile().setProperties(data);

        Assert.assertEquals("Test Test", mCountly.moduleUserProfile.name);
        Assert.assertEquals("test", mCountly.moduleUserProfile.username);
        Assert.assertEquals("test@gmail.com", mCountly.moduleUserProfile.email);
        Assert.assertEquals("Tester", mCountly.moduleUserProfile.org);
        Assert.assertEquals("+1234567890", mCountly.moduleUserProfile.phone);
        Assert.assertEquals("M", mCountly.moduleUserProfile.gender);
        Assert.assertEquals("http://domain.com/test.png", mCountly.moduleUserProfile.picture);
        Assert.assertEquals(2000, mCountly.moduleUserProfile.byear);
        Assert.assertEquals(false, mCountly.moduleUserProfile.isSynced);
        Assert.assertEquals(2, mCountly.moduleUserProfile.custom.size());
        Assert.assertEquals("value1", data.get("key12"));
        Assert.assertEquals("value2", data.get("key22"));
    }

    @Test
    public void testSetData_2() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        assertAllValuesNull(mCountly.moduleUserProfile);

        HashMap<String, Object> data = createSetData_1();
        HashMap<String, Object> customData = createCustomSetData_1();

        mCountly.userProfile().setProperties(data);
        mCountly.userProfile().setProperties(customData);

        assertGivenValues(data, mCountly.moduleUserProfile);
        assertGivenCustomValues(customData, mCountly.moduleUserProfile);
    }

    @Test
    public void testCustomData() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        HashMap<String, Object> data = new HashMap<>();
        data.put("key1", "value1");
        data.put("key2", "value2");
        mCountly.userProfile().setProperties(data);
        mCountly.userProfile().setProperty("key_prop", "value_prop");

        Assert.assertEquals("value1", mCountly.moduleUserProfile.custom.get("key1"));
        Assert.assertEquals("value2", mCountly.moduleUserProfile.custom.get("key2"));
        Assert.assertEquals("value_prop", mCountly.moduleUserProfile.custom.get("key_prop"));
    }

    @Test
    public void testCustomData_2() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        HashMap<String, Object> data = createCustomSetData_1();
        mCountly.userProfile().setProperties(data);

        assertGivenCustomValues(data, mCountly.moduleUserProfile);
    }

    @Test
    public void testCustomModifiers() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        mCountly.moduleUserProfile.modifyCustomData("key_inc", 1, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("key_mul", 2, "$mul");
        mCountly.moduleUserProfile.modifyCustomData("key_set", "test1", "$addToSet");
        mCountly.moduleUserProfile.modifyCustomData("key_set", "test2", "$addToSet");

        Assert.assertEquals(1, mCountly.moduleUserProfile.customMods.get("key_inc").getInt("$inc"));
        Assert.assertEquals(2, mCountly.moduleUserProfile.customMods.get("key_mul").getInt("$mul"));
        Assert.assertEquals("test1", mCountly.moduleUserProfile.customMods.get("key_set").getJSONArray("$addToSet").getString(0));
        Assert.assertEquals("test2", mCountly.moduleUserProfile.customMods.get("key_set").getJSONArray("$addToSet").getString(1));
    }

    @Test
    public void testClear() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        mCountly.userProfile().clear();
        assertAllValuesNull(mCountly.moduleUserProfile);

        HashMap<String, Object> data = createSetData_1();
        mCountly.userProfile().setProperties(data);
        assertGivenValues(data, mCountly.moduleUserProfile);

        mCountly.userProfile().clear();

        Assert.assertNull(mCountly.moduleUserProfile.name);
        Assert.assertNull(mCountly.moduleUserProfile.username);
        Assert.assertNull(mCountly.moduleUserProfile.email);
        Assert.assertNull(mCountly.moduleUserProfile.org);
        Assert.assertNull(mCountly.moduleUserProfile.phone);
        Assert.assertNull(mCountly.moduleUserProfile.gender);
        Assert.assertNull(mCountly.moduleUserProfile.picture);
        Assert.assertEquals(0, mCountly.moduleUserProfile.byear);
        Assert.assertNull(mCountly.moduleUserProfile.custom);
        Assert.assertNull(mCountly.moduleUserProfile.customMods);
    }

    @Test
    public void testJSON() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        HashMap<String, Object> data = new HashMap<>();
        data.put("name", "Test Test");
        data.put("username", "test");
        data.put("email", "test@gmail.com");
        data.put("organization", "Tester");
        data.put("phone", "+1234567890");
        data.put("gender", "M");
        data.put("picture", "http://domain.com/test.png");
        data.put("byear", "2000");
        mCountly.userProfile().setProperties(data);

        HashMap<String, Object> customdata = new HashMap<>();
        customdata.put("key1", "value1");
        customdata.put("key2", "value2");
        mCountly.userProfile().setProperties(customdata);

        mCountly.userProfile().setProperty("key_prop", "value_prop");
        mCountly.moduleUserProfile.modifyCustomData("key_inc", 1, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("key_mul", 2, "$mul");
        mCountly.moduleUserProfile.modifyCustomData("key_set", "test1", "$addToSet");
        mCountly.moduleUserProfile.modifyCustomData("key_set", "test2", "$addToSet");

        JSONObject json = mCountly.moduleUserProfile.toJSON();
        Assert.assertEquals("Test Test", json.getString("name"));
        Assert.assertEquals("test", json.getString("username"));
        Assert.assertEquals("test@gmail.com", json.getString("email"));
        Assert.assertEquals("Tester", json.getString("organization"));
        Assert.assertEquals("+1234567890", json.getString("phone"));
        Assert.assertEquals("M", json.getString("gender"));
        Assert.assertEquals("http://domain.com/test.png", json.getString("picture"));
        Assert.assertEquals(2000, json.getInt("byear"));
        Assert.assertEquals("value1", json.getJSONObject("custom").getString("key1"));
        Assert.assertEquals("value2", json.getJSONObject("custom").getString("key2"));
        Assert.assertEquals("value_prop", json.getJSONObject("custom").getString("key_prop"));
        Assert.assertEquals(1, json.getJSONObject("custom").getJSONObject("key_inc").getInt("$inc"));
        Assert.assertEquals(2, json.getJSONObject("custom").getJSONObject("key_mul").getInt("$mul"));
        Assert.assertEquals("test1", json.getJSONObject("custom").getJSONObject("key_set").getJSONArray("$addToSet").getString(0));
        Assert.assertEquals("test2", json.getJSONObject("custom").getJSONObject("key_set").getJSONArray("$addToSet").getString(1));
    }

    @Test
    public void testJSON_2() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        assertAllValuesNull(mCountly.moduleUserProfile);

        HashMap<String, Object> data = createSetData_1();
        HashMap<String, Object> customData = createCustomSetData_1();

        mCountly.userProfile().setProperties(data);
        mCountly.userProfile().setProperties(customData);

        assertGivenValues(data, mCountly.moduleUserProfile);
        assertGivenCustomValues(customData, mCountly.moduleUserProfile);

        JSONObject json = mCountly.moduleUserProfile.toJSON();

        mCountly.userProfile().clear();
        assertAllValuesNull(mCountly.moduleUserProfile);

        mCountly.moduleUserProfile.fromJSON(json);

        assertGivenValues(data, mCountly.moduleUserProfile);
        assertGivenCustomValues(customData, mCountly.moduleUserProfile);
    }

    @Test
    public void testJSON_3() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        assertAllValuesNull(mCountly.moduleUserProfile);

        JSONObject json = mCountly.moduleUserProfile.toJSON();

        mCountly.userProfile().clear();
        assertAllValuesNull(mCountly.moduleUserProfile);

        mCountly.moduleUserProfile.fromJSON(json);
        assertAllValuesNull(mCountly.moduleUserProfile);
    }

    @Test
    public void testGetDataForRequest() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        mCountly.init(config);

        assertAllValuesNull(mCountly.moduleUserProfile);

        HashMap<String, Object> data = createSetData_1();
        HashMap<String, Object> customData = createCustomSetData_1();

        mCountly.userProfile().setProperties(data);
        mCountly.userProfile().setProperties(customData);

        String req = mCountly.moduleUserProfile.getDataForRequest();

        Assert.assertTrue(req.contains("&user_details="));
        Assert.assertTrue(req.contains("username"));
        Assert.assertTrue(req.contains("email"));
        Assert.assertTrue(req.contains("organization"));
        Assert.assertTrue(req.contains("picture"));
        Assert.assertTrue(req.contains("gender"));
        Assert.assertTrue(req.contains("custom"));
        Assert.assertTrue(req.contains("byear"));
    }

    /**
     * Test that custom data keys are truncated to the maximum allowed length (10)
     * Due to truncation, the keys "hair_color_id" and "hair_color_tone" will be merged into "hair_color"
     * The value of "hair_color" will be the value of "hair_color_tone" since it was set last
     * The value of "hair_skin_tone" will be truncated to "hair_skin_"
     * Tha last value of "hair_color" will be "black"
     * And predefined key "picturePath" is not truncated
     */
    @Test
    public void internalLimit_testCustomData() {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.sdkInternalLimits.setMaxKeyLength(10);
        mCountly.init(config);

        HashMap<String, Object> data = new HashMap<>();
        data.put("hair_color_id", 4567);
        data.put("hair_color_tone", "bold");
        mCountly.userProfile().setProperties(data);
        Assert.assertEquals(1, mCountly.moduleUserProfile.custom.size());
        Assert.assertEquals("bold", mCountly.moduleUserProfile.custom.get("hair_color"));

        mCountly.userProfile().setProperty("hair_color", "black");
        mCountly.userProfile().setProperty("hair_skin_tone", "yellow");
        mCountly.userProfile().setProperty("picturePath", "Test Test");
        Assert.assertEquals(2, mCountly.moduleUserProfile.custom.size());
        Assert.assertNull(mCountly.moduleUserProfile.picturePath);
        Assert.assertEquals("black", mCountly.moduleUserProfile.custom.get("hair_color"));
        Assert.assertEquals("yellow", mCountly.moduleUserProfile.custom.get("hair_skin_"));
    }

    /**
     * Test that custom data keys are truncated to the maximum allowed length (10)
     * Due to truncation, for push keys, the keys "reminder" and "rock" will be merged into same key
     */
    @Test
    public void internalLimit_testCustomModifiers() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.sdkInternalLimits.setMaxKeyLength(10);
        mCountly.init(config);

        mCountly.moduleUserProfile.modifyCustomData("key_inc_with", 1, "$inc");
        mCountly.moduleUserProfile.modifyCustomData("key_mul_width", 2, "$mul");
        mCountly.userProfile().push("key_push_reminder", "test1");
        mCountly.userProfile().push("key_push_rock", "test3");

        Assert.assertEquals(1, mCountly.moduleUserProfile.customMods.get("key_inc_wi").getInt("$inc"));
        Assert.assertEquals(2, mCountly.moduleUserProfile.customMods.get("key_mul_wi").getInt("$mul"));
        Assert.assertEquals(2, mCountly.moduleUserProfile.customMods.get("key_push_r").getJSONArray("$push").length());
        Assert.assertEquals("test1", mCountly.moduleUserProfile.customMods.get("key_push_r").getJSONArray("$push").getString(0));
        Assert.assertEquals("test3", mCountly.moduleUserProfile.customMods.get("key_push_r").getJSONArray("$push").getString(1));
    }

    /**
     * "setProperties" with both custom and predefined properties
     * custom properties should be truncated but predefined properties should not be truncated
     * validate that the predefined properties are not truncated
     */
    @Test
    public void internalLimit_setProperties() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(ApplicationProvider.getApplicationContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.sdkInternalLimits.setMaxKeyLength(2);
        mCountly.init(config);

        Countly.sharedInstance().userProfile().setProperties(TestUtils.map(
            ModuleUserProfile.BYEAR_KEY, 2000,
            ModuleUserProfile.EMAIL_KEY, "email",
            ModuleUserProfile.GENDER_KEY, "Male",
            ModuleUserProfile.PHONE_KEY, "phone",
            ModuleUserProfile.ORG_KEY, "org",
            ModuleUserProfile.USERNAME_KEY, "username",
            ModuleUserProfile.NAME_KEY, "name",
            ModuleUserProfile.PICTURE_KEY, "picture",
            "custom1", "value1",
            "custom2", 23,
            "hair", "black"
        ));
        Countly.sharedInstance().userProfile().save();

        validateUserProfileRequest(TestUtils.map(
                ModuleUserProfile.BYEAR_KEY, 2000,
                ModuleUserProfile.EMAIL_KEY, "email",
                ModuleUserProfile.GENDER_KEY, "Male",
                ModuleUserProfile.PHONE_KEY, "phone",
                ModuleUserProfile.ORG_KEY, "org",
                ModuleUserProfile.USERNAME_KEY, "username",
                ModuleUserProfile.NAME_KEY, "name",
                ModuleUserProfile.PICTURE_KEY, "picture"
            ), TestUtils.map(
                "cu", 23, // because in user profiles, all values are stored as strings
                "ha", "black")
        );
    }

    /**
     * Given max value size truncates the values of the:
     * - Custom user property values
     * - user property values except picture
     * Validate all values are truncated to the max value size that is 2
     * And validate non-String values are not clipped
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_setProperties_maxValueSize() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxValueSize(2);
        mCountly.init(config);

        Object obj = new Object();
        Countly.sharedInstance().userProfile().setProperties(TestUtils.map(
            ModuleUserProfile.BYEAR_KEY, 2000,
            ModuleUserProfile.EMAIL_KEY, "email",
            ModuleUserProfile.GENDER_KEY, "Male",
            ModuleUserProfile.PHONE_KEY, "phone",
            ModuleUserProfile.ORG_KEY, "org",
            ModuleUserProfile.USERNAME_KEY, "username",
            ModuleUserProfile.NAME_KEY, "name",
            ModuleUserProfile.PICTURE_KEY, "picture",
            ModuleUserProfile.PICTURE_PATH_KEY, "TestTest",
            "custom1", "value1",
            "custom2", 23,
            "hair", "black",
            "custom3", 1234,
            "custom4", 1234.5,
            "custom5", true,
            "custom6", obj
        ));
        Countly.sharedInstance().userProfile().save();

        validateUserProfileRequest(TestUtils.map(
                ModuleUserProfile.BYEAR_KEY, 2000,
                ModuleUserProfile.EMAIL_KEY, "em",
                ModuleUserProfile.GENDER_KEY, "Ma",
                ModuleUserProfile.PHONE_KEY, "ph",
                ModuleUserProfile.ORG_KEY, "or",
                ModuleUserProfile.USERNAME_KEY, "us",
                ModuleUserProfile.NAME_KEY, "na",
                ModuleUserProfile.PICTURE_KEY, "picture"
            ), TestUtils.map(
                "custom1", "va", // because in user profiles, all values are stored as strings
                "custom2", 23,
                "hair", "bl",
                "custom3", 1234,
                "custom4", 1234.5,
                "custom5", true)
        );
    }

    /**
     * Given max value size for pictures 4096 truncates the value of the picture
     * and is not affected by the general max value size
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_setProperties_maxValueSizePicture() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxValueSize(2);
        mCountly.init(config);

        String picture = TestUtils.generateRandomString(6000);

        Countly.sharedInstance().userProfile().setProperties(TestUtils.map(ModuleUserProfile.PICTURE_KEY, picture));
        Countly.sharedInstance().userProfile().save();

        validateUserProfileRequest(TestUtils.map(ModuleUserProfile.PICTURE_KEY, picture.substring(0, 4096)), TestUtils.map());
    }

    /**
     * The limit set with setMaxValueSizePicture truncates the picture independently of the general
     * value size limit, and a limit below 1 is raised to 1 rather than dropping the picture.
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_setMaxValueSizePicture_truncatesAndClampsToOne() throws JSONException {
        String picture = TestUtils.generateRandomString(6000);
        int[][] limitAndExpectedLength = { { 100, 100 }, { 0, 1 }, { -5, 1 } };
        for (int[] testCase : limitAndExpectedLength) {
            Countly.sharedInstance().halt();
            TestUtils.getCountlyStore().clear();
            CountlyConfig config = TestUtils.createBaseConfig();
            config.sdkInternalLimits.setMaxValueSize(2).setMaxValueSizePicture(testCase[0]);
            Countly.sharedInstance().init(config);

            Countly.sharedInstance().userProfile().setProperties(TestUtils.map(ModuleUserProfile.PICTURE_KEY, picture));
            Countly.sharedInstance().userProfile().save();

            validateUserProfileRequest(TestUtils.map(ModuleUserProfile.PICTURE_KEY, picture.substring(0, testCase[1])), TestUtils.map());
        }
    }

    /**
     * Given max segmentation values will truncate custom user properties to the correct length
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_setProperties_maxSegmentationValues() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxSegmentationValues(2);
        mCountly.init(config);

        Countly.sharedInstance().userProfile().setProperties(TestUtils.map("a", "b", "c", "d", "f", 5, "level", 45, "age", 101));
        Countly.sharedInstance().userProfile().save();

        Map<String, Object> custom;
        if (Build.VERSION.SDK_INT >= 21 && Build.VERSION.SDK_INT <= 25) {
            custom = TestUtils.map("c", "d", "level", 45);
        } else {
            custom = TestUtils.map("f", 5, "age", 101);
        }

        validateUserProfileRequest(TestUtils.map(), custom);
    }

    /**
     * Given max segmentation values won't truncate custom mods
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_customMods_maxSegmentationValues() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxSegmentationValues(2);
        mCountly.init(config);

        Countly.sharedInstance().userProfile().incrementBy("inc", 1);
        Countly.sharedInstance().userProfile().multiply("mul", 2_456_789);
        Countly.sharedInstance().userProfile().push("rem", "ORIELY");
        Countly.sharedInstance().userProfile().push("rem", "HUH");
        Countly.sharedInstance().userProfile().save();

        validateUserProfileRequest(TestUtils.map(), TestUtils.map("mul", TestUtils.json("$mul", 2_456_789), "rem", TestUtils.json("$push", new String[] { "ORIELY", "HUH" }), "inc", TestUtils.json("$inc", 1)));
    }

    /**
     * Given max value size truncates the values of the:
     * - Custom user property values
     * - user property values
     * Validate all values are truncated to the max value size that is 2
     * And validate non-String values are not clipped
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void internalLimit_testCustomModifiers_setMaxValueSize() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxValueSize(2);
        mCountly.init(config);

        mCountly.userProfile().incrementBy("inc", 1);
        mCountly.userProfile().multiply("mul", 2_456_789);
        mCountly.userProfile().push("rem", "ORIELY");
        mCountly.userProfile().push("rem", "HUH");
        mCountly.userProfile().pull("pll", "PULL");
        mCountly.userProfile().pushUnique("pshu", "PUSH");
        mCountly.userProfile().saveMax("sm", 455);
        mCountly.userProfile().saveMin("smi", 6789);
        mCountly.userProfile().setOnce("stc", "ONCE");

        Assert.assertEquals(1, mCountly.moduleUserProfile.customMods.get("inc").getInt("$inc"));
        Assert.assertEquals(2_456_789, mCountly.moduleUserProfile.customMods.get("mul").getInt("$mul"));
        Assert.assertEquals(2, mCountly.moduleUserProfile.customMods.get("rem").getJSONArray("$push").length());
        Assert.assertEquals("OR", mCountly.moduleUserProfile.customMods.get("rem").getJSONArray("$push").getString(0));
        Assert.assertEquals("HU", mCountly.moduleUserProfile.customMods.get("rem").getJSONArray("$push").getString(1));
        Assert.assertEquals("PU", mCountly.moduleUserProfile.customMods.get("pll").getString("$pull"));
        Assert.assertEquals("PU", mCountly.moduleUserProfile.customMods.get("pshu").getString("$addToSet"));
        Assert.assertEquals("455", mCountly.moduleUserProfile.customMods.get("sm").getString("$max"));
        Assert.assertEquals("6789", mCountly.moduleUserProfile.customMods.get("smi").getString("$min"));
        Assert.assertEquals("ON", mCountly.moduleUserProfile.customMods.get("stc").getString("$setOnce"));
    }

    /**
     * Validate that null value is eliminated from the user profile data
     *
     * @throws JSONException if JSON parsing fails
     */
    @Test
    public void setUserProperties_null() throws JSONException {
        Countly mCountly = Countly.sharedInstance();
        mCountly.init(TestUtils.createBaseConfig());

        HashMap<String, Object> data = new HashMap<>();
        data.put("null", null);

        mCountly.userProfile().setProperties(data);
        mCountly.userProfile().save();

        validateUserProfileRequest(new HashMap<>(), new HashMap<>());
    }

    /**
     * "setProperties" with Array properties
     * Validate that all primitive types arrays are successfully recorded
     * And validate that Object arrays are not recorded
     * But Generic type of Object array which its values are only primitive types are recorded
     *
     * @throws JSONException if the JSON is not valid
     */
    @Test
    public void setProperties_validateSupportedArrays() throws JSONException {
        int[] arr = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
        boolean[] arrB = { true, false, true, false, true, false, true, false, true, false };
        String[] arrS = { "1", "2", "3", "4", "5", "6", "7", "8", "9", "10" };
        long[] arrL = { Long.MAX_VALUE, Long.MIN_VALUE };
        double[] arrD = { Double.MAX_VALUE, Double.MIN_VALUE };
        Long[] arrLO = { Long.MAX_VALUE, Long.MIN_VALUE };
        Double[] arrDO = { Double.MAX_VALUE, Double.MIN_VALUE };
        Boolean[] arrBO = { Boolean.TRUE, Boolean.FALSE };
        Integer[] arrIO = { Integer.MAX_VALUE, Integer.MIN_VALUE };
        Object[] arrObj = { "1", 1, 1.1d, true, 1.1f, Long.MAX_VALUE };
        Object[] arrObjStr = { "1", "1", "1.1d", "true", "1.1f", "Long.MAX_VALUE" };

        CountlyConfig countlyConfig = TestUtils.createBaseConfig();
        Countly countly = new Countly().init(countlyConfig);

        Map<String, Object> userProperties = TestUtils.map(
            "arr", arr,
            "arrB", arrB,
            "arrS", arrS,
            "arrL", arrL,
            "arrD", arrD,
            "arrLO", arrLO,
            "arrDO", arrDO,
            "arrBO", arrBO,
            "arrIO", arrIO,
            "arrObj", arrObj,
            "arrObjStr", arrObjStr
        );

        countly.userProfile().setProperties(userProperties);
        countly.userProfile().save();

        Map<String, Object> expectedCustomProperties = TestUtils.map(
            "arr", new JSONArray(arr),
            "arrB", new JSONArray(arrB),
            "arrS", new JSONArray(arrS),
            "arrL", new JSONArray(arrL),
            "arrD", new JSONArray(arrD),
            "arrLO", new JSONArray(arrLO),
            "arrDO", new JSONArray(arrDO),
            "arrBO", new JSONArray(arrBO),
            "arrIO", new JSONArray(arrIO)
        );

        validateUserProfileRequest(new HashMap<>(), expectedCustomProperties);
    }

    /**
     * "setProperties" with List properties
     * Validate that all primitive types Lists are successfully recorded
     * And validate that List of Objects is not recorded
     * But Generic type of Object list which its values are only primitive types are recorded
     *
     * @throws JSONException if the JSON is not valid
     */
    @Test
    public void setProperties_validateSupportedLists() throws JSONException {
        List<Integer> arr = Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        List<Boolean> arrB = Arrays.asList(true, false, true, false, true, false, true, false, true, false);
        List<String> arrS = Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        List<Long> arrLO = Arrays.asList(Long.MAX_VALUE, Long.MIN_VALUE);
        List<Double> arrDO = Arrays.asList(Double.MAX_VALUE, Double.MIN_VALUE);
        List<Boolean> arrBO = Arrays.asList(Boolean.TRUE, Boolean.FALSE);
        List<Integer> arrIO = Arrays.asList(Integer.MAX_VALUE, Integer.MIN_VALUE);
        List<Object> arrObj = Arrays.asList("1", 1, 1.1d, true, Long.MAX_VALUE);
        List<Object> arrObjStr = Arrays.asList("1", "1", "1.1d", "true", "Long.MAX_VALUE");

        CountlyConfig countlyConfig = TestUtils.createBaseConfig();
        Countly countly = new Countly().init(countlyConfig);

        Map<String, Object> userProperties = TestUtils.map(
            "arr", arr,
            "arrB", arrB,
            "arrS", arrS,
            "arrLO", arrLO,
            "arrDO", arrDO,
            "arrBO", arrBO,
            "arrIO", arrIO,
            "arrObj", arrObj,
            "arrObjStr", arrObjStr
        );

        countly.userProfile().setProperties(userProperties);
        countly.userProfile().save();

        Map<String, Object> expectedCustomProperties = TestUtils.map(
            "arr", new JSONArray(arr),
            "arrB", new JSONArray(arrB),
            "arrS", new JSONArray(arrS),
            "arrLO", new JSONArray(arrLO),
            "arrDO", new JSONArray(arrDO),
            "arrBO", new JSONArray(arrBO),
            "arrIO", new JSONArray(arrIO),
            "arrObjStr", new JSONArray(arrObjStr),
            "arrObj", new JSONArray(arrObj)
        );

        validateUserProfileRequest(new HashMap<>(), expectedCustomProperties);
    }

    /**
     * "setProperties" with JSONArray properties
     * Validate that all primitive types JSONArrays are successfully recorded
     * And validate and JSONArray of Objects is not recorded
     *
     * @throws JSONException if the JSON is not valid
     */
    @Test
    public void setProperties_validateSupportedJSONArrays() throws JSONException {
        JSONArray arr = new JSONArray(Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        JSONArray arrB = new JSONArray(Arrays.asList(true, false, true, false, true, false, true, false, true, false));
        JSONArray arrS = new JSONArray(Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9", "10"));
        JSONArray arrL = new JSONArray(Arrays.asList(Long.MAX_VALUE, Long.MIN_VALUE));
        JSONArray arrD = new JSONArray(Arrays.asList(Double.MAX_VALUE, Double.MIN_VALUE));
        JSONArray arrBO = new JSONArray(Arrays.asList(Boolean.TRUE, Boolean.FALSE));
        JSONArray arrIO = new JSONArray(Arrays.asList(Integer.MAX_VALUE, Integer.MIN_VALUE));
        JSONArray arrObj = new JSONArray(Arrays.asList("1", 1, 1.1d, true, Long.MAX_VALUE));

        CountlyConfig countlyConfig = TestUtils.createBaseConfig();
        Countly countly = new Countly().init(countlyConfig);

        Map<String, Object> userProperties = TestUtils.map(
            "arr", arr,
            "arrB", arrB,
            "arrS", arrS,
            "arrL", arrL,
            "arrD", arrD,
            "arrBO", arrBO,
            "arrIO", arrIO,
            "arrObj", arrObj
        );

        // Record event with the created segmentation
        countly.userProfile().setProperties(userProperties);
        countly.userProfile().save();

        // Prepare expected segmentation with JSONArrays
        Map<String, Object> expectedCustomProperties = TestUtils.map(
            "arr", arr,
            "arrB", arrB,
            "arrS", arrS,
            "arrL", arrL,
            "arrD", arrD,
            "arrBO", arrBO,
            "arrIO", arrIO,
            "arrObj", arrObj
        );

        validateUserProfileRequest(new HashMap<>(), expectedCustomProperties);
    }

    /**
     * "setProperties" with invalid data types
     * Validate that unsupported data types are not recorded
     *
     * @throws JSONException if the JSON is not valid
     */
    @Test
    public void setProperties_unsupportedDataTypes() throws JSONException {
        CountlyConfig countlyConfig = TestUtils.createBaseConfig();
        countlyConfig.setEventQueueSizeToSend(1);
        Countly countly = new Countly().init(countlyConfig);

        Map<String, Object> userProperties = TestUtils.map(
            "a", TestUtils.map(),
            "b", TestUtils.json(),
            "c", new Object(),
            "d", Sets.newSet(),
            "e", Mockito.mock(ModuleLog.class)
        );

        countly.userProfile().setProperties(userProperties);
        countly.userProfile().save();

        validateUserProfileRequest(new HashMap<>(), new HashMap<>());
    }

    protected static void validateUserProfileRequest(String deviceId, int idx, int size, Map<String, Object> predefined, Map<String, Object> custom) throws JSONException {
        Map<String, String>[] RQ = TestUtils.getCurrentRQ();
        Assert.assertEquals(size, RQ.length);
        TestUtils.validateRequiredParams(RQ[idx], deviceId);
        JSONObject userDetails = new JSONObject(RQ[idx].get("user_details"));
        Assert.assertEquals(userDetails.length(), predefined.size() + 1);
        JSONObject customData = userDetails.getJSONObject("custom");
        Assert.assertEquals(customData.length(), custom.size());
        userDetails.remove("custom");
        for (Map.Entry<String, Object> entry : predefined.entrySet()) {
            Assert.assertEquals(entry.getValue(), userDetails.get(entry.getKey()));
        }

        for (Map.Entry<String, Object> entry : custom.entrySet()) {
            if (entry.getValue() instanceof JSONObject) {
                Assert.assertEquals(entry.getValue().toString(), customData.get(entry.getKey()).toString());
            } else {
                Assert.assertEquals(entry.getValue(), customData.get(entry.getKey()));
            }
        }
    }

    protected static void validateUserProfileRequest(int idx, int size, Map<String, Object> predefined, Map<String, Object> custom) throws JSONException {
        validateUserProfileRequest(TestUtils.commonDeviceId, idx, size, predefined, custom);
    }

    protected static void validateUserProfileRequest(Map<String, Object> predefined, Map<String, Object> custom) throws JSONException {
        validateUserProfileRequest(0, 1, predefined, custom);
    }

    /**
     * NaN and infinity are removed from custom properties and modifiers, so saving the profile does not throw and the
     * other properties are sent
     */
    @Test
    public void setProperties_nonFiniteNumbers() throws JSONException {
        Countly countly = new Countly().init(TestUtils.createBaseConfig());

        countly.userProfile().setProperties(TestUtils.map("score", Double.NaN, "ratio", Float.POSITIVE_INFINITY, "level", 5,
            "scores", Arrays.asList(1.5d, Double.NaN), "ratios", new float[] { 2.5f, Float.NaN }));
        countly.userProfile().incrementBy("coins", 3);
        countly.userProfile().push("marks", "a");
        countly.userProfile().save();

        Assert.assertEquals(1, TestUtils.getCurrentRQ().length);
        JSONObject custom = new JSONObject(TestUtils.getCurrentRQ()[0].get("user_details")).getJSONObject("custom");
        Assert.assertEquals(5, custom.length());
        Assert.assertEquals(5, custom.getInt("level"));
        Assert.assertEquals("[1.5]", custom.getString("scores"));
        Assert.assertEquals("[2.5]", custom.getString("ratios"));
        Assert.assertEquals("{\"$inc\":3}", custom.getString("coins"));
        Assert.assertEquals("{\"$push\":\"a\"}", custom.getString("marks"));
    }

    /**
     * NaN or infinity in a custom property, alone or in a list, is reported with the code of an invalid user property
     * value, "w700", and never with the segmentation code "w206"
     */
    @Test
    public void setProperties_nonFiniteNumbers_reportedAsInvalidValues() {
        Countly countly = new Countly().init(TestUtils.createBaseConfig());
        HealthCheckCounter counter = countly.moduleHealthCheck.hCounter;
        int w700Before = logCode(counter, "w700");
        int w206Before = logCode(counter, "w206");

        countly.userProfile().setProperties(TestUtils.map("score", Double.NaN, "scores", Arrays.asList(1.5d, Double.NaN), "level", 5));

        Assert.assertEquals(w700Before + 2, logCode(counter, "w700"));
        Assert.assertEquals(w206Before, logCode(counter, "w206"));
    }

    /**
     * @return how often the counter counted the log code
     */
    private static int logCode(HealthCheckCounter counter, String code) {
        synchronized (counter) {
            Integer count = counter.logCodes.get(code);
            return count == null ? 0 : count;
        }
    }
}
