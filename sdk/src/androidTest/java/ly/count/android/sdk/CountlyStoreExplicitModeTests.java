package ly.count.android.sdk;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

@RunWith(AndroidJUnit4.class)
public class CountlyStoreExplicitModeTests {
    CountlyStore store;
    StorageProvider sp;
    final String countlyStoreName = "COUNTLY_STORE";

    //todo make sure temp ID requests don't get stuck in the queue

    // RQ notes
    // read
    // String[] getRequests()
    // String getRequestQueueRaw()

    // write
    // void addRequest(final String requestStr, final boolean writeInSync)
    // deleteOldestRequest()
    // removeRequest(final String requestStr)
    // replaceRequestList(final List<String> newConns)

    //EQ notes
    // read
    // getEvents

    // write
    // setEventData
    // addEvent

    @Before
    public void setUp() {
        // Reset the shared Countly singleton — without this, init() state from a prior
        // test class in the suite leaks into our new Countly() instances and dirties the
        // event/request caches before the "this should perform no write" assertions can
        // measure them. The other suites (ContentOverlayViewTests,
        // ModuleConfigurationTests, ...) do the same halt+clear in setUp; this test class
        // was the odd one out and produced ordering-dependent flakes.
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();

        Countly.sharedInstance().setLoggingEnabled(true);
        store = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), false);
        sp = store;
        store.clear();
    }

    @After
    public void tearDown() {
        store.clear();
    }

    void validateRQArrays(String[] targetReqArray, String[] targetESArray, CountlyStore storeRegular, CountlyStore storeExplicit) {
        String targetReg = Utils.joinCountlyStore(Arrays.asList(targetReqArray), CountlyStore.DELIMITER);
        String targetES = Utils.joinCountlyStore(Arrays.asList(targetESArray), CountlyStore.DELIMITER);

        assertEquals(targetReg, storeRegular.getRequestQueueRaw());
        assertEquals(targetReqArray, storeRegular.getRequests());
        assertEquals(targetES, storeExplicit.getRequestQueueRaw());
        assertEquals(targetESArray, storeExplicit.getRequests());
    }

    @Test
    public void rqAddRequestSetGetWriteCache() {
        CountlyStore emStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);

        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] {}, new String[] {}, store, emStore);

        //a synchronous add is a fatal crash report and the process ends right after, so it reaches storage at once
        emStore.addRequest("abc", true);
        validateRQArrays(new String[] { "abc" }, new String[] { "abc" }, store, emStore);

        emStore.addRequest("123", false);
        validateRQArrays(new String[] { "abc" }, new String[] { "abc", "123" }, store, emStore);

        esWriteCacheToStorageValidateWrite(emStore, true);
        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "abc", "123" }, new String[] { "abc", "123" }, store, emStore);
    }

    @Test
    public void rqDeleteOldestRequest() {
        store.addRequest("a", true);
        store.addRequest("b", false);
        store.addRequest("c", false);

        CountlyStore emStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);
        emStore.maxRequestQueueSize = 1;

        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "a", "b", "c" }, store, emStore);
        emStore.addRequest("d", false);

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "d" }, store, emStore);

        esWriteCacheToStorageValidateWrite(emStore, true);
        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "d" }, new String[] { "d" }, store, emStore);
    }

    @Test
    public void rqRemoveRequest() {
        store.addRequest("a", true);
        store.addRequest("b", false);
        store.addRequest("c", false);

        CountlyStore emStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);

        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "a", "b", "c" }, store, emStore);

        emStore.removeRequest("b");

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "a", "c" }, store, emStore);

        esWriteCacheToStorageValidateWrite(emStore, true);
        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "a", "c" }, new String[] { "a", "c" }, store, emStore);
    }

    @Test
    public void rqReplaceRequestList() {
        store.addRequest("a", true);
        store.addRequest("b", false);
        store.addRequest("c", false);

        CountlyStore emStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);

        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "a", "b", "c" }, store, emStore);

        List<String> newR = new ArrayList<>();
        newR.add("1");
        newR.add("2");
        newR.add("3");
        newR.add("4");

        emStore.replaceRequestList(newR);

        validateRQArrays(new String[] { "a", "b", "c" }, new String[] { "1", "2", "3", "4" }, store, emStore);

        esWriteCacheToStorageValidateWrite(emStore, true);
        esWriteCacheToStorageValidateWrite(emStore, false);//this should perform no write

        validateRQArrays(new String[] { "1", "2", "3", "4" }, new String[] { "1", "2", "3", "4" }, store, emStore);
    }

    void esWriteCacheToStorageValidateWrite(final CountlyStore emStore, final boolean valueWritten) {
        final Map<String, Boolean> valueHolder = new HashMap<>();
        valueHolder.put("v", false);

        emStore.esWriteCacheToStorage(new ExplicitStorageCallback() {
            @Override public void WriteToStorageFinished(boolean writeWasPerformed) {
                valueHolder.put("v", writeWasPerformed);
            }
        });

        assertEquals(valueWritten, valueHolder.get("v"));
    }

    void esWriteCachesToPersistenceValidateWrite(final Countly countly, final boolean valueWritten) {
        final Map<String, Boolean> valueHolder = new HashMap<>();
        valueHolder.put("v", false);

        countly.requestQueue().esWriteCachesToPersistence(new ExplicitStorageCallback() {
            @Override public void WriteToStorageFinished(boolean writeWasPerformed) {
                valueHolder.put("v", writeWasPerformed);
            }
        });

        assertEquals(valueWritten, valueHolder.get("v"));
    }

    void populateEvents(String[] events, CountlyStore store) {
        StringBuilder sb = new StringBuilder();
        for (int a = 0; a < events.length; a++) {
            if (a != 0) {
                sb.append(CountlyStore.DELIMITER);
            }

            sb.append(events[a]);
        }

        store.writeEventDataToStorage(sb.toString());
    }

    void validateEQArrays(String[] targetRegArray, String[] targetESArray, CountlyStore storeRegular, CountlyStore storeExplicit) {
        assertEquals(targetRegArray, storeRegular.getEvents());
        assertEquals(targetESArray, storeExplicit.getEvents());
    }

    @Test
    public void eqGetEvents() {
        populateEvents(new String[] { "1", "2", "3" }, store);

        CountlyStore emStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);

        validateEQArrays(new String[] { "1", "2", "3" }, new String[] { "1", "2", "3" }, store, emStore);

        populateEvents(new String[] { "a", "b", "c" }, emStore);

        validateEQArrays(new String[] { "1", "2", "3" }, new String[] { "a", "b", "c" }, store, emStore);
    }

    @Test
    public void basicFlow() {
        assertEquals(0, store.getEvents().length);
        assertEquals(0, store.getRequests().length);

        Countly countly = new Countly();
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).enableExplicitStorageMode();
        countly.init(config);

        esWriteCachesToPersistenceValidateWrite(countly, false);//this should perform no write

        countly.events().recordEvent("aa");
        countly.events().recordEvent("aabb");
        countly.events().recordEvent("aabbcc");

        assertEquals(0, store.getEvents().length);
        assertEquals(0, store.getRequests().length);

        countly.requestQueue().attemptToSendStoredRequests();

        countly.events().recordEvent("2aabb");
        countly.events().recordEvent("3aabbcc");

        assertEquals(0, store.getEvents().length);
        assertEquals(0, store.getRequests().length);

        esWriteCachesToPersistenceValidateWrite(countly, true);
        esWriteCachesToPersistenceValidateWrite(countly, false);//this should perform no write

        assertEquals(2, store.getEvents().length);
        assertEquals(1, store.getRequests().length);

        countly.requestQueue().attemptToSendStoredRequests();

        assertEquals(2, store.getEvents().length);
        assertEquals(1, store.getRequests().length);

        esWriteCachesToPersistenceValidateWrite(countly, true);
        esWriteCachesToPersistenceValidateWrite(countly, false);//this should perform no write

        assertEquals(0, store.getEvents().length);
        assertEquals(2, store.getRequests().length);
    }

    /**
     * Older Android versions can not write half of an emoji into a preferences file and then save nothing of that file. What
     * the explicit write puts there holds U+FFFD instead, so what is next to it is saved.
     */
    @Test
    public void halfACharacter_keepsNothingFromBeingSaved() {
        SharedPreferences file = TestUtils.getContext().getSharedPreferences(countlyStoreName, Context.MODE_PRIVATE);
        HashMap<String, Object> segmentation = new HashMap<>();
        segmentation.put("text", "a\uD83D");

        CountlyStore explicit = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class), true);
        explicit.recordEventToEventQueue("explicit", segmentation, 1, 0, 0, 1000L, 0, 0, "id", null, null, null);
        explicit.setHealthCheckCounterState("{\"b\":\"\uD83D\"}");
        explicit.esWriteCacheToStorage(null);
        assertTrue(file.edit().putString("probe", "1").commit());

        assertEquals("a\uFFFD", store.getEventList().get(0).segmentation.get("text"));
        assertEquals("{\"b\":\"\uFFFD\"}", store.getHealthCheckCounterState());
    }
}
