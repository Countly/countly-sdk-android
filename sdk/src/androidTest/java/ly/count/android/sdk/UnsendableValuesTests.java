package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Every recording feature is given values that JSON can not hold, such as NaN, and texts the stored queue could misread. What
 * is next to them must be sent, and nothing may be thrown into the app. The requests are read from the stored request queue,
 * without mocks.
 */
@RunWith(AndroidJUnit4.class)
public class UnsendableValuesTests {
    private static final Object[] NOT_FINITE = { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Float.NaN, Float.POSITIVE_INFINITY };

    private CountlyStore store;
    private Countly countly;

    @Before
    public void setUp() {
        store = new CountlyStore(TestUtils.getContext(), new ModuleLog());
        store.clear();
        countly = new Countly().init(config());
    }

    @After
    public void tearDown() {
        countly.halt();
        store.clear();
    }

    /**
     * A number that is not finite in the segmentation of an exception, or in the one set for all crashes, is left out, and the
     * crash is sent.
     */
    @Test
    public void aNumberThatIsNotFinite_isLeftOutOfACrash() throws JSONException {
        for (Object number : NOT_FINITE) {
            countly.crashes().recordHandledException(new IllegalStateException("handled"), segmentation(number));
            countly.crashes().recordUnhandledException(new IllegalStateException("unhandled"), segmentation(number));

            List<String> crashes = sentValues("crash");
            Assert.assertEquals(2, crashes.size());
            assertSegmentation(new JSONObject(crashes.get(0)).getJSONObject("_custom"));
            assertSegmentation(new JSONObject(crashes.get(1)).getJSONObject("_custom"));
        }

        countly.halt();
        CountlyConfig config = config();
        config.crashes.setCustomCrashSegmentation(segmentation(Double.NaN));
        countly = new Countly().init(config);
        countly.crashes().recordHandledException(new IllegalStateException("handled"));
        assertSegmentation(new JSONObject(sentValues("crash").get(0)).getJSONObject("_custom"));
    }

    /**
     * A number that is not finite in the user properties is left out, and the other properties are sent.
     */
    @Test
    public void aNumberThatIsNotFinite_isLeftOutOfTheUserProperties() throws JSONException {
        for (Object number : NOT_FINITE) {
            Map<String, Object> properties = segmentation(number);
            properties.put("name", "Ada");
            countly.userProfile().setProperties(properties);
            countly.userProfile().save();

            List<String> users = sentValues("user_details");
            Assert.assertEquals(1, users.size());
            JSONObject user = new JSONObject(users.get(0));
            Assert.assertEquals("Ada", user.getString("name"));
            assertSegmentation(user.getJSONObject("custom"));
        }
    }

    /**
     * In a user property and in a crash a number that is not finite is also left out deep in a list, and everything next to it
     * is sent as it was given.
     */
    @Test
    public void aNumberThatIsNotFinite_isLeftOutHoweverDeepItIs() throws JSONException {
        List<Object> deep = Arrays.asList(map("id", 7, "price", Double.NaN), Arrays.asList(1, Float.POSITIVE_INFINITY, null), null, (short) 3);
        String expected = "[{\"id\":7},[1,null],null,3]";

        countly.userProfile().setProperty("cart", deep);
        countly.userProfile().save();
        Assert.assertEquals(expected, new JSONObject(sentValues("user_details").get(0)).getJSONObject("custom").getJSONArray("cart").toString());

        countly.crashes().recordHandledException(new IllegalStateException("handled"), map("cart", deep));
        Assert.assertEquals(expected, new JSONObject(sentValues("crash").get(0)).getJSONObject("_custom").getJSONArray("cart").toString());
        Assert.assertTrue(((Map<?, ?>) deep.get(0)).containsKey("price"));
    }

    /**
     * The stored events are joined with ":::". A text with it, in the key or in the segmentation, is a part of its event, and
     * the queue holds as many events as were recorded.
     */
    @Test
    public void aTextWithTheDelimiterOfTheQueue_staysInItsEvent() throws JSONException {
        String[] texts = { ":::", "a:::b", "::::::::", "c::", "::d", "\\:::\\", "\"::\":\"", "std::vector<int>:::x", ":" };
        for (String text : texts) {
            countly.events().recordEvent("key " + text, map("text", text, "list", Arrays.asList(text, "x")));
        }

        Assert.assertEquals(texts.length, store.getEventQueueSize());
        Map<String, JSONObject> events = byKey(sentEvents());
        Assert.assertEquals(texts.length, events.size());
        for (String text : texts) {
            JSONObject segmentation = events.get("key " + text).getJSONObject("segmentation");
            Assert.assertEquals(text, segmentation.getString("text"));
            Assert.assertEquals(text, segmentation.getJSONArray("list").getString(0));
        }
    }

    /**
     * Stored events are ordered by their time, also when they are weeks apart, as events recorded offline or with a time of the
     * app can be.
     */
    @Test
    public void eventsThatAreWeeksApart_areInTheOrderOfTheirTime() {
        long day = 86_400_000L;
        for (int i = 0; i < 90; i++) {
            store.recordEventToEventQueue("event", null, 1, 0, 0, 1_700_000_000_000L + (i * 37L % 90) * day, 0, 0, "id" + i, null, null, null);
        }

        List<Event> events = store.getEventList();
        Assert.assertEquals(90, events.size());
        for (int i = 0; i < 90; i++) {
            Assert.assertEquals(1_700_000_000_000L + i * day, events.get(i).timestamp);
        }
    }

    /**
     * Events that several threads add at the same time are all stored. The event of a closed feedback widget is added on the
     * main thread while the app can record on another one.
     */
    @Test
    public void eventsOfSeveralThreads_areAllStored() throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            String thread = "thread " + t;
            threads.add(new Thread(() -> {
                for (int i = 0; i < 25; i++) {
                    store.recordEventToEventQueue(thread, null, 1, 0, 0, i, 0, 0, thread + " " + i, null, null, null);
                }
            }));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        Assert.assertEquals(100, store.getEventList().size());
    }

    /**
     * The config of every test. No consent is needed and nothing is sent, because the server does not exist.
     */
    private static CountlyConfig config() {
        CountlyConfig config = new CountlyConfig(TestUtils.getApplication(), "appkey", "http://test.count.ly").setDeviceId("user");
        config.setTrackOrientationChanges(false);
        return config;
    }

    /**
     * A segmentation with the number as a value, in a list, in a JSON array and in arrays, and with values next to it.
     */
    private static Map<String, Object> segmentation(Object number) {
        double asDouble = ((Number) number).doubleValue();
        return map("x", number, "y", 1, "list", new ArrayList<>(Arrays.asList(1.5, number, "a")), "json", new JSONArray(Arrays.asList(number, 2)),
            "doubles", new double[] { asDouble, 3.5 }, "floats", new Float[] { (float) asDouble, 4.5f }, "whole", new int[] { 7 });
    }

    /**
     * Checks that only the number that is not finite is missing in what {@link #segmentation} gave.
     */
    private static void assertSegmentation(JSONObject sent) throws JSONException {
        Assert.assertFalse(sent.has("x"));
        Assert.assertEquals(1, sent.getInt("y"));
        Assert.assertEquals("[1.5,\"a\"]", sent.getJSONArray("list").toString());
        Assert.assertEquals("[2]", sent.getJSONArray("json").toString());
        Assert.assertEquals("[3.5]", sent.getJSONArray("doubles").toString());
        Assert.assertEquals("[4.5]", sent.getJSONArray("floats").toString());
        Assert.assertEquals("[7]", sent.getJSONArray("whole").toString());
    }

    /**
     * The events of all requests, after the queued ones were moved into a request. The request queue is empty afterwards.
     */
    private List<JSONObject> sentEvents() throws JSONException {
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        List<JSONObject> events = new ArrayList<>();
        for (String value : sentValues("events")) {
            JSONArray array = new JSONArray(value);
            for (int i = 0; i < array.length(); i++) {
                events.add(array.getJSONObject(i));
            }
        }
        return events;
    }

    /**
     * The events by their keys.
     */
    private static Map<String, JSONObject> byKey(List<JSONObject> events) throws JSONException {
        Map<String, JSONObject> byKey = new HashMap<>();
        for (JSONObject event : events) {
            byKey.put(event.getString("key"), event);
        }
        return byKey;
    }

    /**
     * The decoded values of one parameter in the stored requests. The request queue is empty afterwards.
     */
    private List<String> sentValues(String param) {
        List<String> values = new ArrayList<>();
        for (String request : store.getRequests()) {
            for (String pair : request.split("&")) {
                if (pair.startsWith(param + "=")) {
                    values.add(UtilsNetworking.urlDecodeString(pair.substring(param.length() + 1)));
                }
            }
        }
        store.replaceRequests(new String[0]);
        return values;
    }

    /**
     * A map that keeps any value.
     */
    private static Map<String, Object> map(Object... namesAndValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return map;
    }
}
