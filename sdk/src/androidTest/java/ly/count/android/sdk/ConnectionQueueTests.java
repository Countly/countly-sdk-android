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

import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@RunWith(AndroidJUnit4.class)
public class ConnectionQueueTests {
    ConnectionQueue connQ;
    ConnectionQueue freshConnQ;
    final static long timestampAllowance = 150;
    final String appKey = "abcDeFgHiJkLmNoPQRstuVWxyz";
    DeviceInfo regularDeviceInfo;

    @Before
    public void setUp() {
        regularDeviceInfo = new DeviceInfo(null);
        Countly.sharedInstance().halt();
        Countly.sharedInstance().setLoggingEnabled(true);
        freshConnQ = new ConnectionQueue();
        // A bare ConnectionQueue has no owning Countly; give it one so beginSession/common-request
        // data (which read the owner's SDK identity + session flag) behave as before.
        freshConnQ.cly = Countly.sharedInstance();
        Countly.sharedInstance().init(new CountlyConfig(TestUtils.getContext(), appKey, "http://countly.coupons.com"));
        connQ = Countly.sharedInstance().connectionQueue_;

        //connQ = new ConnectionQueue();
        //connQ.setAppKey("abcDeFgHiJkLmNoPQRstuVWxyz");
        //connQ.setServerURL("http://countly.coupons.com");
        //connQ.setContext(TestUtils.getContext());
        CountlyStore cs = mock(CountlyStore.class);
        when(cs.getCachedAdvertisingId()).thenReturn("");
        connQ.storageProvider = cs;
        final DeviceId deviceIdInstance = new DeviceId(TestUtils.commonDeviceId, mock(CountlyStore.class), mock(ModuleLog.class), mock(OpenUDIDProvider.class));
        connQ.setDeviceId(new DeviceIdProvider() {
            @Override public String getDeviceId() {
                return TestUtils.commonDeviceId;
            }

            @Override public DeviceId getDeviceIdInstance() {
                return deviceIdInstance;
            }

            @Override public boolean isTemporaryIdEnabled() {
                return false;
            }
        });
        connQ.setExecutor(mock(ExecutorService.class));
    }

    @Test
    public void testConstructor() {
        assertNull(freshConnQ.storageProvider);
        assertNull(freshConnQ.baseInfoProvider);
        assertNull(freshConnQ.getContext());
        assertNull(freshConnQ.getExecutor());
    }

    @Test
    public void testAppKey() {
        assertEquals(appKey, connQ.baseInfoProvider.getAppKey());
    }

    @Test
    public void testContext() {
        freshConnQ.setContext(TestUtils.getContext());
        assertSame(TestUtils.getContext(), freshConnQ.getContext());
    }

    @Test
    public void testServerURL() {
        final String serverURL = "http://countly.coupons.com";
        assertEquals(serverURL, connQ.baseInfoProvider.getServerURL());
    }

    @Test
    public void testCountlyStore() {
        final CountlyStore store = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        freshConnQ.storageProvider = store;
        assertSame(store, freshConnQ.storageProvider);
    }

    @Test
    public void testExecutor() {
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        freshConnQ.setExecutor(executor);
        assertSame(executor, freshConnQ.getExecutor());
    }
/*
//todo think about these tests
    @Test
    public void testCheckInternalState_nullAppKey() {
        connQ.checkInternalState(); // shouldn't throw
        Countly.sharedInstance().moduleRequestQueue.appKey = null;
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testCheckInternalState_emptyAppKey() {
        connQ.checkInternalState(); // shouldn't throw
        Countly.sharedInstance().moduleRequestQueue.appKey = "";
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testCheckInternalState_nullStore() {
        connQ.checkInternalState(); // shouldn't throw
        connQ.storageProvider = null;
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testCheckInternalState_nullContext() {
        connQ.checkInternalState(); // shouldn't throw
        connQ.setContext(null);
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testCheckInternalState_nullServerURL() {
        connQ.checkInternalState(); // shouldn't throw
        Countly.sharedInstance().moduleRequestQueue.serverURL = null;
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testCheckInternalState_invalidServerURL() {
        connQ.checkInternalState(); // shouldn't throw
        Countly.sharedInstance().moduleRequestQueue.serverURL = "blahblahblah.com";
        try {
            freshConnQ.checkInternalState();
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }

    @Test
    public void testBeginSession_checkInternalState() {
        try {
            freshConnQ.beginSession(false, null, null, null, null, null);
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }
*/
    /*
    @Test
    public void testBeginSession() throws JSONException, UnsupportedEncodingException {
        connQ.beginSession(false, null, null, null, null);
        final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
        verify(connQ.storageProvider).addRequest(arg.capture());
        verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));

        // verify query parameters
        final String queryStr = arg.getValue();
        final Map<String, String> queryParams = parseQueryParams(queryStr);
        assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
        assertNull(queryParams.get("device_id"));
        final long curTimestamp = UtilsTime.currentTimestampMs();
        final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
        // this check attempts to account for minor time changes during this test
        assertTrue(((curTimestamp - 400) <= actualTimestamp) && ((curTimestamp + 400) >= actualTimestamp));
        assertEquals(Countly.sharedInstance().COUNTLY_SDK_VERSION_STRING, queryParams.get("sdk_version"));
        assertEquals("1", queryParams.get("begin_session"));
        // validate metrics
        final JSONObject actualMetrics = new JSONObject(queryParams.get("metrics"));
        final String metricsJsonStr = URLDecoder.decode(DeviceInfo.getMetrics(TestUtils.getContext(), null), "UTF-8");
        final JSONObject expectedMetrics = new JSONObject(metricsJsonStr);
        assertEquals(expectedMetrics.length(), actualMetrics.length());
        final Iterator actualMetricsKeyIterator = actualMetrics.keys();
        while (actualMetricsKeyIterator.hasNext()) {
            final String key = (String) actualMetricsKeyIterator.next();
            assertEquals(expectedMetrics.get(key), actualMetrics.get(key));
        }
    }*/

    /*
    @Test
    public void testUpdateSession_checkInternalState() {
        try {
            freshConnQ.updateSession(15);
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }
    */

    @Test
    public void testUpdateSession_zeroDuration() {
        connQ.updateSession(0);
        verifyNoInteractions(connQ.getExecutor(), connQ.storageProvider);
    }

    @Test
    public void testUpdateSession_negativeDuration() {
        connQ.updateSession(-1);
        verifyNoInteractions(connQ.getExecutor(), connQ.storageProvider);
    }

    //@Test
    //public void testUpdateSession_moreThanZeroDuration() {
    //    connQ.updateSession(60);
    //    final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
    //    verify(connQ.getStorageProvider()).addRequest(arg.capture());
    //    verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));
    //
    //    // verify query parameters
    //    final String queryStr = arg.getValue();
    //    final Map<String, String> queryParams = parseQueryParams(queryStr);
    //    assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
    //    assertNull(queryParams.get("device_id"));
    //    final long curTimestamp = UtilsTime.currentTimestampMs();
    //    final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
    //    // this check attempts to account for minor time changes during this test
    //    assertTrue(((curTimestamp - 400) <= actualTimestamp) && ((curTimestamp + 400) >= actualTimestamp));
    //    assertEquals("60", queryParams.get("session_duration"));
    //}

    /*
    @Test
    public void testEndSession_checkInternalState() {
        try {
            freshConnQ.endSession(15);
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }
    */

    /*
       @Test
       public void testEndSession_zeroDuration() {
           connQ.endSession(0);
           final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
           verify(connQ.getStorageProvider()).addRequest(arg.capture());
           verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));

           // verify query parameters
           final String queryStr = arg.getValue();
           final Map<String, String> queryParams = parseQueryParams(queryStr);
           assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
           assertNull(queryParams.get("device_id"));
           final long curTimestamp = UtilsTime.currentTimestampMs();
           final long curTimestampBelow = curTimestamp - timestampAllowance;
           final long curTimestampAbove = curTimestamp + timestampAllowance;
           final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
           // this check attempts to account for minor time changes during this test
           assertTrue((curTimestampBelow <= actualTimestamp) && (curTimestampAbove >= actualTimestamp));
           assertFalse(queryParams.containsKey("session_duration"));
           assertEquals("1", queryParams.get("end_session"));
       }

       @Test
       public void testEndSession_negativeDuration() {
           connQ.endSession(-1);
           final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
           verify(connQ.getStorageProvider()).addRequest(arg.capture());
           verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));

           // verify query parameters
           final String queryStr = arg.getValue();
           final Map<String, String> queryParams = parseQueryParams(queryStr);
           assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
           assertNull(queryParams.get("device_id"));
           final long curTimestamp = UtilsTime.currentTimestampMs();
           final long curTimestampBelow = curTimestamp - timestampAllowance;
           final long curTimestampAbove = curTimestamp + timestampAllowance;
           final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
           // this check attempts to account for minor time changes during this test
           assertTrue((curTimestampBelow <= actualTimestamp) && (curTimestampAbove >= actualTimestamp));
           assertFalse(queryParams.containsKey("session_duration"));
           assertEquals("1", queryParams.get("end_session"));
       }

       @Test
       public void testEndSession_moreThanZeroDuration() {
           connQ.endSession(15);
           final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
           verify(connQ.getStorageProvider()).addRequest(arg.capture());
           verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));

           // verify query parameters
           final String queryStr = arg.getValue();
           final Map<String, String> queryParams = parseQueryParams(queryStr);
           assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
           assertNull(queryParams.get("device_id"));
           final long curTimestamp = UtilsTime.currentTimestampMs();
           final long curTimestampBelow = curTimestamp - timestampAllowance;
           final long curTimestampAbove = curTimestamp + timestampAllowance;
           final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
           // this check attempts to account for minor time changes during this test
           assertTrue((curTimestampBelow <= actualTimestamp) && (curTimestampAbove >= actualTimestamp));
           assertEquals("1", queryParams.get("end_session"));
           assertEquals("15", queryParams.get("session_duration"));
       }
       */
    /*
    @Test
    public void testRecordEvents_checkInternalState() {
        try {
            freshConnQ.recordEvents("blahblahblah");
            fail("expected IllegalStateException when internal state is not set up");
        } catch (IllegalStateException ignored) {
            // success!
        }
    }
    */

    /*
    @Test
    public void testRecordEvents() {
        final String eventData = "blahblahblah";
        connQ.recordEvents(eventData);
        final ArgumentCaptor<String> arg = ArgumentCaptor.forClass(String.class);
        verify(connQ.getStorageProvider()).addRequest(arg.capture());
        verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));

        // verify query parameters
        final String queryStr = arg.getValue();
        final Map<String, String> queryParams = parseQueryParams(queryStr);
        assertEquals(connQ.baseInfoProvider.getAppKey(), queryParams.get("app_key"));
        assertNull(queryParams.get("device_id"));
        final long curTimestamp = UtilsTime.currentTimestampMs();
        final long curTimestampBelow = curTimestamp - timestampAllowance;
        final long curTimestampAbove = curTimestamp + timestampAllowance;
        final long actualTimestamp = Long.parseLong(queryParams.get("timestamp"));
        // this check attempts to account for minor time changes during this test
        assertTrue((curTimestampBelow <= actualTimestamp) && (curTimestampAbove >= actualTimestamp));
        assertEquals(eventData, queryParams.get("events"));
    }
     */

    private Map<String, String> parseQueryParams(final String queryStr) {
        final String urlStr = "http://server?" + queryStr;
        final Uri uri = Uri.parse(urlStr);
        final Set<String> queryParameterNames = uri.getQueryParameterNames();
        final Map<String, String> queryParams = new HashMap<>(queryParameterNames.size());
        for (String paramName : queryParameterNames) {
            queryParams.put(paramName, uri.getQueryParameter(paramName));
        }
        return queryParams;
    }

    @Test
    public void testEnsureExecutor_nullExecutor() {
        assertNull(freshConnQ.getExecutor());
        freshConnQ.ensureExecutor();
        assertNotNull(freshConnQ.getExecutor());
    }

    @Test
    public void testEnsureExecutor_alreadyHasExecutor() {
        ExecutorService executor = connQ.getExecutor();
        assertNotNull(executor);
        connQ.ensureExecutor();
        assertSame(executor, connQ.getExecutor());
    }

    /*

    @Test
    public void testTick_storeHasNoConnections() {
        when(connQ.getStorageProvider().ifNoRequestsAvailable()).thenReturn(true);
        connQ.tick();
        verifyZeroInteractions(connQ.getExecutor());
    }

     */

    //@Test
    //public void testTick_storeHasConnectionsAndFutureIsNull() {
    //    final Future mockFuture = mock(Future.class);
    //    when(connQ.getExecutor().submit(any(ConnectionProcessor.class))).thenReturn(mockFuture);
    //    connQ.tick();
    //    verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));
    //    assertSame(mockFuture, connQ.getConnectionProcessorFuture());
    //}

    /*
    @Test
    public void testTick_checkConnectionProcessor() {
        final ArgumentCaptor<Runnable> arg = ArgumentCaptor.forClass(Runnable.class);
        when(connQ.getExecutor().submit(arg.capture())).thenReturn(null);
        connQ.tick();
        assertEquals(((ConnectionProcessor) arg.getValue()).getServerURL(), connQ.baseInfoProvider.getServerURL());
        assertSame(((ConnectionProcessor) arg.getValue()).getCountlyStore(), connQ.getStorageProvider());
    }
*/
    //@Test
    //public void testTick_storeHasConnectionsAndFutureIsDone() {
    //    final Future<?> mockFuture = mock(Future.class);
    //    when(mockFuture.isDone()).thenReturn(true);
    //    connQ.setConnectionProcessorFuture(mockFuture);
    //    final Future mockFuture2 = mock(Future.class);
    //    when(connQ.getExecutor().submit(any(ConnectionProcessor.class))).thenReturn(mockFuture2);
    //    connQ.tick();
    //    verify(connQ.getExecutor()).submit(any(ConnectionProcessor.class));
    //    assertSame(mockFuture2, connQ.getConnectionProcessorFuture());
    //}

    //@Test
    //public void testTick_storeHasConnectionsButFutureIsNotDone() {
    //    final Future<?> mockFuture = mock(Future.class);
    //    connQ.setConnectionProcessorFuture(mockFuture);
    //    connQ.tick();
    //    verifyZeroInteractions(connQ.getExecutor());
    //}

    @Test
    public void testPrepareCommonRequest() {
        // 0 - test default common request
        // 1 - test common request with SDK_name and SDK_version override
        for (int a = 0; a < 2; a++) {
            if (a == 1) {
                Countly.sharedInstance().COUNTLY_SDK_NAME = "someBigNew123-+name";
                Countly.sharedInstance().COUNTLY_SDK_VERSION_STRING = "123sdf.v-213";
            }
            UtilsTime.Instant instant = UtilsTime.getCurrentInstant();
            String commonR = connQ.prepareCommonRequestData();
            Assert.assertTrue(commonR.contains("app_key="));
            Assert.assertTrue(commonR.contains("&timestamp="));
            Assert.assertTrue(commonR.contains("&hour="));
            Assert.assertTrue(commonR.contains("&dow="));
            Assert.assertTrue(commonR.contains("&tz="));
            Assert.assertTrue(commonR.contains("&sdk_version="));
            Assert.assertTrue(commonR.contains("&sdk_name="));
            Assert.assertTrue(commonR.contains("&device_id="));
            Assert.assertTrue(commonR.contains("&t=0&"));

            String[] parts = commonR.split("&");

            for (String part : parts) {
                String[] pair = part.split("=");
                switch (pair[0]) {
                    case "app_key":
                        assertEquals(appKey, pair[1]);
                        break;
                    case "tz":
                        assertEquals(pair[1], "" + regularDeviceInfo.mp.getTimezoneOffset());
                        break;
                    case "sdk_version":
                        if (a == 0) {
                            assertEquals(TestUtils.SDK_VERSION, pair[1]);
                        } else {
                            assertEquals("123sdf.v-213", pair[1]);
                        }
                        break;
                    case "sdk_name":
                        if (a == 0) {
                            assertEquals(TestUtils.SDK_NAME, pair[1]);
                        } else {
                            assertEquals("someBigNew123-+name", pair[1]);
                        }
                        break;
                    case "hour":
                        assertEquals(pair[1], "" + instant.hour);
                        break;
                    case "dow":
                        assertEquals(pair[1], "" + instant.dow);
                        break;
                    case "device_id":
                        assertEquals(pair[1], TestUtils.commonDeviceId);
                        break;
                }
            }
        }
    }

    /**
     * The theme ("th") parameter is reported on the URLs loaded into the WebView (feedback/rating
     * widget and content URLs), not on the feedback-list or content-fetch data requests. These
     * requests must therefore never carry "th" regardless of the device theme. The actual "th"
     * append logic is validated in UtilsDeviceTests, its wiring into content in ModuleContentTests.
     */
    @Test
    public void testThemeParam_notOnFeedbackListNorFetchContents() {
        final String feedbackRequest = connQ.prepareFeedbackListRequest();
        final String contentRequest = connQ.prepareFetchContents(100, 200, 200, 100, new String[] {}, "en", "mobile", null);

        Assert.assertFalse(feedbackRequest.contains("th="));
        Assert.assertFalse(contentRequest.contains("th="));
    }

    /**
     * A queue that takes over a storage namespace stops the processor an earlier queue may still be sending it with,
     * and only that one: another namespace's processor and its own keep going. Until then a stopped instance's
     * processor sends what its teardown queued.
     */
    @Test
    public void claimStorage_stopsOnlyTheProcessorOfTheQueueItTakesOverFrom() {
        ConnectionQueue stopped = new ConnectionQueue();
        ConnectionQueue successor = new ConnectionQueue();
        ConnectionQueue otherInstance = new ConnectionQueue();
        try {
            stopped.claimStorage("claimTest");
            otherInstance.claimStorage("claimTestOther");
            stopped.shutdownExecutors();
            Assert.assertFalse("a teardown alone lets the processor finish the queue", stopped.processorStop_.get());

            successor.claimStorage("claimTest");
            Assert.assertTrue(stopped.processorStop_.get());
            Assert.assertFalse(successor.processorStop_.get());
            Assert.assertFalse(otherInstance.processorStop_.get());

            successor.claimStorage("claimTest");
            Assert.assertFalse("claiming again must not stop the claimer itself", successor.processorStop_.get());
        } finally {
            successor.shutdownExecutors();
            otherInstance.shutdownExecutors();
        }
    }

    /**
     * The request on its way is followed through a rewrite of the queue: replaced, its sender removes the new form;
     * erased, its sender removes nothing, so no other request goes with it.
     */
    @Test
    public void rewriteWhileARequestIsOnItsWay_theSenderRemovesWhatTheQueueHoldsForIt() {
        CountlyStore store = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        store.clear();
        ConnectionQueue queue = new ConnectionQueue();
        queue.setStorageProvider(store);

        store.addRequest("app_key=old&n=1", false);
        store.addRequest("app_key=old&n=2", false);
        String[] sent = queue.storedRequestsToSend();
        Assert.assertEquals("app_key=old&n=1", sent[0]);
        Assert.assertTrue(queue.rewriteStoredRequests(requests -> {
            java.util.List<String> replaced = new java.util.ArrayList<>();
            for (String request : requests) {
                replaced.add(request.replace("app_key=old", "app_key=new"));
            }
            return replaced;
        }));
        queue.removeSentRequest();
        Assert.assertArrayEquals(new String[] { "app_key=new&n=2" }, store.getRequests());

        store.clear();
        store.addRequest("app_key=old&n=1", false);
        store.addRequest("app_key=new&n=2", false);
        queue.storedRequestsToSend();
        Assert.assertTrue(queue.rewriteStoredRequests(requests -> {
            java.util.List<String> kept = new java.util.ArrayList<>();
            for (String request : requests) {
                if (request.contains("app_key=new")) {
                    kept.add(request);
                }
            }
            return kept;
        }));
        store.addRequest("app_key=old&n=1", false);
        queue.removeSentRequest();
        Assert.assertArrayEquals(new String[] { "app_key=new&n=2", "app_key=old&n=1" }, store.getRequests());

        Assert.assertFalse(queue.rewriteStoredRequests(requests -> null));
        store.clear();
    }

    /** The checks for a waiting log batch and for requests of temporary device ID mode see the held requests too. */
    @Test
    public void queueContains_seesHeldRequests() {
        CountlyStore store = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        store.clear();
        ConnectionQueue queue = new ConnectionQueue();
        queue.setStorageProvider(store);
        store.startHolding();
        store.addRequest("app_key=a&device_id=1234&" + ModuleLog.transportMarker + "lines", false);
        Assert.assertTrue(queue.queueContainsSdkLogs());
        Assert.assertFalse(queue.queueContainsTemporaryIdItems());

        store.addRequest("app_key=a&device_id=" + DeviceId.temporaryCountlyDeviceId, false);
        Assert.assertTrue(queue.queueContainsTemporaryIdItems());

        store.dropHeldData();
        Assert.assertFalse(queue.queueContainsSdkLogs());
        Assert.assertFalse(queue.queueContainsTemporaryIdItems());
    }

    /**
     * A stopped queue reads the stored requests once more before its processor ends. The request the queue after it has
     * on its way stays that queue's, so it is removed with its answer.
     */
    @Test
    public void storedRequestsToSend_stoppedQueue_leavesTheRequestOfTheNextQueueAlone() {
        CountlyStore store = storeWithTwoRequests();
        ConnectionQueue stopped = queueThatSendsFrom(store);
        ConnectionQueue next = queueThatSendsFrom(store);
        try {
            Assert.assertEquals("n=1", next.storedRequestsToSend()[0]);
            stopped.storedRequestsToSend();
            stopped.processorEnded();

            next.removeSentRequest();
            Assert.assertArrayEquals(new String[] { "n=2" }, store.getRequests());
        } finally {
            stopped.shutdownExecutors();
            next.shutdownExecutors();
            store.clear();
        }
    }

    /**
     * A request of an earlier queue that gets no answer holds the next queue back for a limited time. The next queue
     * then sends it itself, and an answer the earlier one still gets removes nothing.
     */
    @Test
    public void storedRequestsToSend_noAnswerForAnEarlierQueue_goesOnAfterTheWait() {
        long originalWaitMs = ConnectionQueue.earlierQueueWaitMs;
        CountlyStore store = storeWithTwoRequests();
        ConnectionQueue earlier = queueThatSendsFrom(store);
        earlier.storedRequestsToSend();
        ConnectionQueue next = queueThatSendsFrom(store);
        try {
            ConnectionQueue.earlierQueueWaitMs = 100;
            Assert.assertEquals("n=1", next.storedRequestsToSend()[0]);

            earlier.removeSentRequest();
            earlier.processorEnded();
            Assert.assertEquals(2, store.getRequests().length);
            next.removeSentRequest();
            Assert.assertArrayEquals(new String[] { "n=2" }, store.getRequests());
        } finally {
            ConnectionQueue.earlierQueueWaitMs = originalWaitMs;
            earlier.shutdownExecutors();
            next.shutdownExecutors();
            store.clear();
        }
    }

    /** The default storage with the requests "n=1" and "n=2" only. */
    private static CountlyStore storeWithTwoRequests() {
        CountlyStore store = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        store.clear();
        store.addRequest("n=1", false);
        store.addRequest("n=2", false);
        return store;
    }

    /** A new queue that takes over sending from the given store, all under one namespace. */
    private static ConnectionQueue queueThatSendsFrom(CountlyStore store) {
        ConnectionQueue queue = new ConnectionQueue();
        queue.L = mock(ModuleLog.class);
        queue.setStorageProvider(store);
        queue.claimStorage("sharedSendingTest");
        return queue;
    }
}
