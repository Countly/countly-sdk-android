package ly.count.android.sdk;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.mockito.ArgumentCaptor;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class TestUtils {
    //Useful call:
    //mockingDetails(mockObj).printInvocations()
    //
    //

    //convenience arrays for referencing during tests
    public static final String[] eKeys = { "eventKey1", "eventKey2", "eventKey3", "eventKey4", "eventKey5", "eventKey6", "eventKey7" };
    public static final String[] vNames = { "vienName1", "vienName2", "vienName3", "vienName4", "vienName5", "vienName6", "vienName7" };
    public static final String[] requestEntries = { "blah", "blah1", "blah2", "123", "456", "678", "890" };
    public static final String[] tooOldRequestEntries = { "&timestamp=1664273584000", "&timestamp=1664273554000", "&timestamp=1664272584000" };
    public static final String[] viewIDVals = { "idv1", "idv2", "idv3", "idv4", "idv5", "idv6", "idv7", "idv8", "idv9", "idv10" };
    public static final String[] eventIDVals = { "ide1", "ide2", "ide3", "ide4", "ide5", "ide6", "ide7", "ide8", "ide9", "ide10" };

    //common values used for SDK init during tests
    public final static String commonURL = "http://test.count.ly";
    public final static String commonAppKey = "appkey";
    public final static String commonDeviceId = "1234";
    public final static String SDK_NAME = "java-native-android";
    public final static String SDK_VERSION = "26.8.1";
    public static final int MAX_THREAD_COUNT_PER_STACK_TRACE = 50;

    public static class Activity2 extends Activity {
    }

    public static class Activity3 extends Activity {
    }

    static CountlyConfig createIRGeneratorConfig(ImmediateRequestGenerator irGen) {
        CountlyConfig cc = createBaseConfig();
        cc.immediateRequestGenerator = irGen;
        return cc;
    }

    public static CountlyConfig createConsentCountlyConfig(boolean requiresConsent, String[] givenConsent, ModuleBase testModuleListener, RequestQueueProvider rqp) {
        CountlyConfig cc = createBaseConfig();
        cc.setRequiresConsent(requiresConsent)
            .setConsentEnabled(givenConsent)
            .disableHealthCheck();//mocked tests fail without disabling this
        cc.testModuleListener = testModuleListener;
        cc.requestQueueProvider = rqp;
        cc.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        return cc;
    }

    public static CountlyConfig createConsentCountlyConfig(boolean requiresConsent, String[] givenConsent, ModuleBase testModuleListener) {
        return createConsentCountlyConfig(requiresConsent, givenConsent, testModuleListener, null);
    }

    public static CountlyConfig createAttributionCountlyConfig(boolean requiresConsent, String[] givenConsent, ModuleBase testModuleListener, RequestQueueProvider rqp, String daType, String daValue, Map<String, String> iaValues) {
        CountlyConfig cc = createBaseConfig();
        cc.setDirectAttribution(daType, daValue)
            .setIndirectAttribution(iaValues)
            .setRequiresConsent(requiresConsent)
            .setConsentEnabled(givenConsent)
            .disableHealthCheck();//mocked tests fail without disabling this
        cc.testModuleListener = testModuleListener;
        cc.requestQueueProvider = rqp;
        cc.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        return cc;
    }

    public static CountlyConfig createViewCountlyConfig(boolean orientationTracking, boolean useShortNames, boolean automaticViewTracking, SafeIDGenerator safeViewIDGenerator, Map<String, Object> globalViewSegms) {
        CountlyConfig cc = createBaseConfig();
        cc.setTrackOrientationChanges(orientationTracking);

        if (useShortNames) {
            cc.enableAutomaticViewShortNames();
        }

        cc.safeViewIDGenerator = safeViewIDGenerator;
        cc.setGlobalViewSegmentation(globalViewSegms);
        if (automaticViewTracking) {
            cc.enableAutomaticViewTracking();
        }
        return cc;
    }

    public static CountlyConfig createScenarioEventIDConfig(SafeIDGenerator safeViewIDGenerator, SafeIDGenerator safeEventIDGenerator) {
        CountlyConfig cc = createBaseConfig();

        cc.enableAutomaticViewShortNames();
        cc.safeViewIDGenerator = safeViewIDGenerator;
        cc.safeEventIDGenerator = safeEventIDGenerator;
        return cc;
    }

    public static CountlyConfig createBaseConfig() {
        return createBaseConfig(commonDeviceId);
    }

    public static CountlyConfig createBaseConfig(String deviceId) {
        return withCrashReporting(new CountlyConfig(getApplication(), commonAppKey, commonURL)
            .setDeviceId(deviceId)
            .setLoggingEnabled(true));
    }

    public static CountlyConfig createBaseConfig(Context context) {
        return withCrashReporting(new CountlyConfig(context, commonAppKey, commonURL)
            .setDeviceId(commonDeviceId)
            .setLoggingEnabled(true));
    }

    /**
     * Enables unhandled crash reporting on a config, so that a config can still be built in one expression.
     *
     * @param config the config to enable it on
     * @return the same config
     */
    public static CountlyConfig withCrashReporting(CountlyConfig config) {
        config.crashes.enableCrashReporting();
        return config;
    }

    public static String[] createStringArray(int count) {
        String[] sArr = new String[count];
        Random rnd = new Random();

        for (int a = 0; a < sArr.length; a++) {
            sArr[a] = "" + rnd.nextInt();
        }

        return sArr;
    }

    public static Map<String, Object> createMapString(int count) {
        Map<String, Object> mRes = new HashMap<>(count);
        Random rnd = new Random();

        for (int a = 0; a < count; a++) {
            mRes.put("" + rnd.nextInt(), "" + rnd.nextInt());
        }

        return mRes;
    }

    public static StorageProvider setStorageProviderToMock(Countly countly, StorageProvider sp) {
        for (ModuleBase module : countly.modules) {
            module.storageProvider = sp;
        }
        countly.config_.storageProvider = sp;

        return sp;
    }

    public static EventProvider setEventProviderToMock(Countly countly, EventProvider ep) {
        for (ModuleBase module : countly.modules) {
            module.eventProvider = ep;
        }
        countly.config_.eventProvider = ep;

        return ep;
    }

    public static EventQueueProvider setCreateEventQueueProviderMock(Countly countly) {
        return setEventQueueProviderToMock(countly, mock(EventQueueProvider.class));
    }

    public static EventQueueProvider setEventQueueProviderToMock(Countly countly, EventQueueProvider eqp) {
        countly.moduleEvents.eventQueueProvider = eqp;
        countly.config_.eventQueueProvider = eqp;
        return eqp;
    }

    public static RequestQueueProvider setRequestQueueProviderToMock(Countly countly, RequestQueueProvider rqp) {
        for (ModuleBase module : countly.modules) {
            module.requestQueueProvider = rqp;
        }
        countly.config_.requestQueueProvider = rqp;
        countly.requestQueueProvider = rqp;

        return rqp;
    }

    @SuppressWarnings("InfiniteRecursion")
    public static void stackOverflow() {
        stackOverflow();
    }

    @SuppressWarnings("ConstantConditions")
    public static Countly crashTest(int crashNumber) {

        if (crashNumber == 1) {
            stackOverflow();
        } else if (crashNumber == 2) {
            // noinspection divzero
            @SuppressWarnings("NumericOverflow") int test = 10 / 0;
        } else if (crashNumber == 3) {
            throw new RuntimeException("This is a crash");
        } else {
            String test = null;
            //noinspection ResultOfMethodCallIgnored
            test.charAt(1);
        }
        return Countly.sharedInstance();
    }

    public static void bothJSONObjEqual(@NonNull JSONObject jA, @NonNull JSONObject jB) throws JSONException {
        Assert.assertNotNull(jA);
        Assert.assertNotNull(jB);
        Assert.assertEquals(jA.length(), jB.length());

        Iterator<String> iter = jA.keys();
        while (iter.hasNext()) {
            String key = iter.next();

            Assert.assertEquals(jA.get(key), jB.get(key));
        }
    }

    public static List<String> getRequestsWithParam(String[] requests, String param) {
        List<String> filteredRequests = new ArrayList<>();
        String targetParamValue = "&" + param + "=";

        for (String entry : requests) {
            if (entry.contains(targetParamValue)) {
                filteredRequests.add(entry);
            }
        }

        return filteredRequests;
    }

    public static String getParamValueFromRequest(String request, String param) {
        String[] params = request.split("&");

        for (String entry : params) {
            String[] pair = entry.split("=");
            if (pair[0].equals(param)) {
                return pair[1];
            }
        }

        return null;
    }

    public static void validateThatRQContainsCorrectEntry(CountlyStore store, String param, String targetValue, int entryCount) {
        List<String> filteredVals = TestUtils.getRequestsWithParam(store.getRequests(), param);
        Assert.assertEquals(entryCount, filteredVals.size());

        if (entryCount != 0) {
            String paramValue = TestUtils.getParamValueFromRequest(filteredVals.get(0), param);
            Assert.assertEquals(targetValue, paramValue);
        }
    }

    public static String[] subtractConsentFromArray(String[] input, String[] subtraction) {
        ArrayList<String> res = new ArrayList<>();

        for (String v : input) {
            boolean contains = false;
            for (String sv : subtraction) {
                if (sv.equals(v)) {
                    contains = true;
                    break;
                }
            }

            if (!contains) {
                res.add(v);
            }
        }

        return res.toArray(new String[0]);
    }

    public static String[] getReminderConsent(String[] subtraction) {
        return subtractConsentFromArray(ModuleConsentTests.usedFeatureNames, subtraction);
    }

    public static void verifyLocationValuesInRQMockDisabled(RequestQueueProvider rqp) {
        verifyLocationValuesInRQMock(1, true, null, null, null, null, rqp);
    }

    public static void verifyLocationValuesInRQMockNotGiven(RequestQueueProvider rqp) {
        verifyLocationValuesInRQMock(0, true, null, null, null, null, rqp);
    }

    public static void verifyLocationValuesInRQMockValues(String countryCode, String city, String location, String ip, RequestQueueProvider rqp) {
        verifyLocationValuesInRQMock(1, false, countryCode, city, location, ip, rqp);
    }

    public static void verifyLocationValuesInRQMock(int count, Boolean enabled, String countryCode, String city, String location, String ip, RequestQueueProvider rqp) {
        ArgumentCaptor<Boolean> acLocationDisabled = ArgumentCaptor.forClass(Boolean.class);
        ArgumentCaptor<String> acCountryCode = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> acCity = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> acGps = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> acIp = ArgumentCaptor.forClass(String.class);
        verify(rqp, times(count)).sendLocation(acLocationDisabled.capture(), acCountryCode.capture(), acCity.capture(), acGps.capture(), acIp.capture());

        if (count == 0) {
            return;
        }

        Assert.assertEquals(enabled, acLocationDisabled.getValue());
        Assert.assertEquals(countryCode, acCountryCode.getValue());
        Assert.assertEquals(city, acCity.getValue());
        Assert.assertEquals(location, acGps.getValue());
        Assert.assertEquals(ip, acIp.getValue());
    }

    public static void verifyConsentValuesInRQMock(int count, String[] valuesTrue, String[] valuesFalse, RequestQueueProvider rqp) throws JSONException {
        ArgumentCaptor<String> consentChanges = ArgumentCaptor.forClass(String.class);
        verify(rqp, times(count)).sendConsentChanges(consentChanges.capture());

        String changes = consentChanges.getValue();
        Assert.assertNotNull(changes);

        JSONObject jObj = new JSONObject(changes);

        Assert.assertEquals(ModuleConsentTests.usedFeatureNames.length, jObj.length());
        Assert.assertEquals(ModuleConsentTests.usedFeatureNames.length, valuesTrue.length + valuesFalse.length);

        for (String v : valuesTrue) {
            Assert.assertTrue((Boolean) jObj.get(v));
        }

        for (String v : valuesFalse) {
            Assert.assertFalse((Boolean) jObj.get(v));
        }
    }

    public static void validateRecordEventInternalMock(EventProvider ep, String eventKey, Map<String, Object> segmentation, Integer count, Double sum, Double duration, UtilsTime.Instant instant, String idOverride) {
        validateRecordEventInternalMock(ep, eventKey, segmentation, count, sum, duration, instant, idOverride, 0, 1);
    }

    public static void validateRecordEventInternalMock(EventProvider ep, String eventKey) {
        validateRecordEventInternalMock(ep, eventKey, null, null, null, null, null, null, 0, 1);
    }

    public static void validateRecordEventInternalMock(EventProvider ep, String eventKey, Map<String, Object> segmentation) {
        validateRecordEventInternalMock(ep, eventKey, segmentation, 1, 0.0, 0.0, null, null, 0, 1);
    }

    /**
     * Waits until the current second of {@link UtilsTime#monotonicTimeMs()} has enough room left that a test
     * cannot accidentally cross a second boundary while it runs.
     * <p>
     * The SDK measures view durations with {@link UtilsTime#monotonicTimeSeconds()}, which truncates
     * ({@code monotonicTimeMs() / 1000}). A view started at x.999 and stopped at x+1.001 therefore
     * reports one whole second for two milliseconds of work, and a test that sleeps 1000ms starting from
     * x.900 reports two. Both are pure boundary luck, not slowness, and they are why the ModuleViews duration
     * tests failed intermittently - one of them carrying the comment "duration comes off sometimes".
     * <p>
     * Starting each duration-sensitive test just after a boundary removes the problem without a tolerance on
     * the assertions and without a clock hook in production code. It costs at most half a second, and only
     * for the tests that call it.
     */
    public static void alignToSecondBoundary() {
        long remainderMs = UtilsTime.monotonicTimeMs() % 1000L;
        //500ms of headroom: enough for a "no duration" test to start and stop a view, and enough that a
        //sleep(1000) plus its overshoot still lands inside the next second
        if (remainderMs <= 500L) {
            return;
        }
        try {
            Thread.sleep(1000L - remainderMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void validateRecordEventInternalMock(EventProvider ep, String eventKey, Map<String, Object> segmentation, String idOverride, int index, Integer interactionCount) {
        validateRecordEventInternalMock(ep, eventKey, segmentation, 1, 0.0, 0.0, null, idOverride, index, interactionCount);
    }

    public static void validateRecordEventInternalMock(EventProvider ep, String eventKey, double duration, Map<String, Object> segmentation, String idOverride, int index, Integer interactionCount) {
        validateRecordEventInternalMock(ep, eventKey, segmentation, 1, 0.0, duration, null, idOverride, index, interactionCount);
    }

    public static void validateRecordEventInternalMockInteractions(EventProvider ep, int interactionCount) {
        ArgumentCaptor<String> arg1 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map> arg2 = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Integer> arg3 = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Double> arg4 = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> arg5 = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<UtilsTime.Instant> arg6 = ArgumentCaptor.forClass(UtilsTime.Instant.class);
        ArgumentCaptor<String> arg7 = ArgumentCaptor.forClass(String.class);

        verify(ep, times(interactionCount)).recordEventInternal(arg1.capture(), arg2.capture(), arg3.capture(), arg4.capture(), arg5.capture(), arg6.capture(), arg7.capture());
    }

    public static void validateRecordEventInternalMock(final @NonNull EventProvider ep, final @NonNull String eventKey, final @Nullable Map<String, Object> segmentation, final @Nullable Integer count, final @Nullable Double sum, final @Nullable Double duration,
        final @Nullable UtilsTime.Instant instant, final @Nullable String idOverride, int index, int interactionCount) {

        ArgumentCaptor<String> arg1 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map> arg2 = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Integer> arg3 = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Double> arg4 = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> arg5 = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<UtilsTime.Instant> arg6 = ArgumentCaptor.forClass(UtilsTime.Instant.class);
        ArgumentCaptor<String> arg7 = ArgumentCaptor.forClass(String.class);
        verify(ep, times(interactionCount)).recordEventInternal(arg1.capture(), arg2.capture(), arg3.capture(), arg4.capture(), arg5.capture(), arg6.capture(), arg7.capture());
        //verify(ep).recordEventInternal(arg1.capture(), arg2.capture(), arg3.capture(), arg4.capture(), arg5.capture(), arg6.capture(), arg7.capture());

        if (interactionCount == 0) {
            return;
        }
        String cEventKey = arg1.getAllValues().get(index);
        Map cSegment = arg2.getAllValues().get(index);
        Integer cCount = arg3.getAllValues().get(index);
        Double cSum = arg4.getAllValues().get(index);
        Double cDuration = arg5.getAllValues().get(index);
        UtilsTime.Instant cInstant = arg6.getAllValues().get(index);
        String cIdOverride = arg7.getAllValues().get(index);

        Assert.assertNotNull(cEventKey);
        Assert.assertEquals(eventKey, cEventKey);

        if (segmentation != null) {
            Assert.assertEquals(segmentation, cSegment);
        }

        Assert.assertTrue(cCount > 0);
        if (count != null) {
            Assert.assertEquals(count, cCount);
        }

        if (sum != null) {
            Assert.assertEquals(sum, cSum);
        }

        Assert.assertTrue(cDuration >= 0);
        if (duration != null) {
            //Exact, deliberately. View durations come from UtilsTime.monotonicTimeSeconds(), which truncates
            //(monotonicTimeMs() / 1000), so a view spanning a second boundary reports a whole second
            //for microseconds of work. That is handled by starting these tests inside a fresh second - see
            //alignToSecondBoundary - rather than by loosening this assertion: "this view recorded no duration"
            //is exactly the kind of thing these tests exist to catch.
            Assert.assertEquals(duration, cDuration);
        }

        if (instant != null) {
            Assert.assertTrue(cInstant.timestampMs > 0);
            Assert.assertEquals(instant.timestampMs, cInstant.timestampMs);
            Assert.assertEquals(instant.hour, cInstant.hour);
            Assert.assertEquals(instant.dow, cInstant.dow);
        }

        if (cIdOverride != null) {
            Assert.assertTrue(cIdOverride.length() > 0);
        }
        if (idOverride != null) {
            Assert.assertEquals(idOverride, cIdOverride);
        }
    }

    public static void verifyBeginSessionNotCalled(RequestQueueProvider requestQueueProvider) {
        verifyBeginSessionTimes(requestQueueProvider, 0);
    }

    public static void verifyBeginSessionTimes(RequestQueueProvider requestQueueProvider, int count) {
        ArgumentCaptor<Boolean> arg1 = ArgumentCaptor.forClass(Boolean.class);
        ArgumentCaptor<String> arg2 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg3 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg4 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg5 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg6 = ArgumentCaptor.forClass(String.class);

        verify(requestQueueProvider, count == 0 ? never() : times(count)).beginSession(arg1.capture(), arg2.capture(), arg3.capture(), arg4.capture(), arg5.capture(), arg6.capture());
    }

    public static void verifyBeginSessionValues(RequestQueueProvider requestQueueProvider, Boolean v1, String v2, String v3, String v4, String v5) {
        ArgumentCaptor<Boolean> arg1 = ArgumentCaptor.forClass(Boolean.class);
        ArgumentCaptor<String> arg2 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg3 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg4 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg5 = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> arg6 = ArgumentCaptor.forClass(String.class);

        verify(requestQueueProvider, times(1)).beginSession(arg1.capture(), arg2.capture(), arg3.capture(), arg4.capture(), arg5.capture(), arg6.capture());

        Assert.assertEquals(v1, arg1.getAllValues().get(0));
        Assert.assertEquals(v2, arg2.getAllValues().get(0));
        Assert.assertEquals(v3, arg3.getAllValues().get(0));
        Assert.assertEquals(v4, arg4.getAllValues().get(0));
        Assert.assertEquals(v5, arg5.getAllValues().get(0));
    }

    public static void verifyCurrentPreviousViewID(ModuleViews mv, String current, String previous) {
        Assert.assertEquals(current, mv.getCurrentViewId());
        Assert.assertEquals(previous, mv.getPreviousViewId());
    }

    protected static CountlyStore getCountlyStore() {
        return new CountlyStore(getContext(), mock(ModuleLog.class), false);
    }

    /**
     * A CountlyStore bound to a specific instance's storage namespace, for verifying that named
     * instances persist their queues/device-id/config to isolated files.
     */
    protected static CountlyStore getCountlyStore(Countly countly) {
        // A real (silent) ModuleLog rather than a mock: this store is only read for verification and
        // never has its interactions verified, and a real logger keeps the helper usable on Android
        // runtimes where the Mockito/ByteBuddy mock maker cannot inject classes.
        return new CountlyStore(getContext(), new ModuleLog(), false, countly.storageNamespace_);
    }

    /**
     * Get current request queue from target folder
     *
     * @return array of request params
     */
    protected static @NonNull Map<String, String>[] getCurrentRQ() {
        return getCurrentRQ("");
    }

    /**
     * Get current request queue from target folder
     *
     * @param filter Filter by given string
     * @return array of request params
     */
    protected static @NonNull Map<String, String>[] getCurrentRQ(String filter) {
        return getCurrentRQ(filter, getCountlyStore());
    }

    /**
     * The queued requests that have a parameter, without empty places for the others.
     *
     * @param parameter the name of the parameter
     * @return the requests in the order of the queue
     */
    static @NonNull List<Map<String, String>> queuedRequestsWith(@NonNull String parameter) {
        List<Map<String, String>> found = new ArrayList<>();
        for (Map<String, String> request : getCurrentRQ()) {
            if (request.containsKey(parameter)) {
                found.add(request);
            }
        }
        return found;
    }

    /**
     * Get the request queue of a specific instance, read from that instance's namespaced storage.
     *
     * @return array of request params
     */
    protected static @NonNull Map<String, String>[] getCurrentRQ(Countly countly) {
        return getCurrentRQ("", getCountlyStore(countly));
    }

    protected static @NonNull Map<String, String>[] getCurrentRQ(String filter, CountlyStore store) {
        //get all request files from target folder
        String[] requests = store.getRequests();
        //create array of request params
        Map<String, String>[] resultMapArray = new ConcurrentHashMap[requests.length];

        for (int i = 0; i < requests.length; i++) {
            if (!requests[i].contains(filter)) {
                continue;
            }

            String[] params = requests[i].split("&");

            Map<String, String> paramMap = new ConcurrentHashMap<>();
            for (String param : params) {
                String[] pair = param.split("=");
                paramMap.put(UtilsNetworking.urlDecodeString(pair[0]), pair.length == 1 ? "" : UtilsNetworking.urlDecodeString(pair[1]));
            }
            resultMapArray[i] = paramMap;
        }

        return resultMapArray;
    }

    /**
     * The SDK parameters of a request a mock server received, read from its body, or from its query when the body has
     * none. The body is left unread for the caller.
     *
     * @param request the received request
     * @return the decoded parameters
     */
    protected static Map<String, String> sdkParams(RecordedRequest request) {
        String path = request.getPath();
        String query = "";
        if (path != null && path.contains("?")) {
            query = path.substring(path.indexOf('?') + 1);
        }
        String body = request.getBody().clone().readUtf8();
        return splitRequest(body.contains("app_key=") ? body : query);
    }

    /**
     * Splits the data of a request into its parameters.
     *
     * @param requestData the encoded parameters, joined with "&"
     * @return the decoded parameters
     */
    protected static Map<String, String> splitRequest(String requestData) {
        Map<String, String> params = new HashMap<>();
        for (String pair : requestData.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                params.put(UtilsNetworking.urlDecodeString(pair), "");
            } else {
                params.put(UtilsNetworking.urlDecodeString(pair.substring(0, eq)), UtilsNetworking.urlDecodeString(pair.substring(eq + 1)));
            }
        }
        return params;
    }

    protected static void removeRequestContains(String search) {
        for (String request : getCountlyStore().getRequests()) {
            if (request.contains(search)) {
                getCountlyStore().removeRequest(request);
            }
        }
    }

    protected static Map<String, Object> map(Object... args) {
        Map<String, Object> map = new ConcurrentHashMap<>();

        if (args.length < 1) {
            return map;
        }

        if (args.length % 2 != 0) {
            return map;
        }

        for (int a = 0; a < args.length; a += 2) {
            if (args[a] != null && args[a + 1] != null) {
                map.put(args[a].toString(), args[a + 1]);
            }
        }
        return map;
    }

    protected static JSONObject json(Object... args) {
        return new JSONObject(TestUtils.map(args));
    }

    public static Context getContext() {
        return ApplicationProvider.getApplicationContext();
    }

    public static Application getApplication() {
        return (Application) getContext();
    }

    /**
     * Validate sdk identity params which are sdk version and name
     *
     * @param params params to validate
     */
    public static void validateSdkIdentityParams(Map<String, String> params) {
        Assert.assertEquals(SDK_VERSION, params.get("sdk_version"));
        Assert.assertEquals(SDK_NAME, params.get("sdk_name"));
    }

    public static void validateRequiredParams(@NonNull Map<String, String> params) {
        validateRequiredParams(params, commonDeviceId);
    }

    public static void validateRequiredParams(Map<String, String> params, String deviceId) {
        int hour = Integer.parseInt(params.get("hour"));
        int dow = Integer.parseInt(params.get("dow"));
        int tz = Integer.parseInt(params.get("tz"));

        validateSdkIdentityParams(params);
        Assert.assertEquals(deviceId, params.get("device_id"));
        Assert.assertEquals(commonAppKey, params.get("app_key"));
        Assert.assertEquals(Countly.DEFAULT_APP_VERSION, params.get("av"));
        Assert.assertTrue(Long.parseLong(params.get("timestamp")) > 0);
        Assert.assertTrue(hour >= 0 && hour < 24);
        Assert.assertTrue(dow >= 0 && dow < 7);
        Assert.assertTrue(tz >= -720 && tz <= 840);
    }

    /**
     * Ignore JSONException thrown by JSONObject.put
     *
     * @param json target json object
     * @param key key to put
     * @param value value to put
     */
    protected static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (JSONException ignored) {
        }
    }

    public static void assertQueueSizes(int rqSize, int eqSize, CountlyStore cs) {
        Assert.assertEquals(rqSize, cs.getRequests().length);
        Assert.assertEquals(eqSize, cs.getEventQueueSize());
    }

    /**
     * A random text of so many characters of any script, control characters too. None of them takes two chars, so a limit
     * can cut the text anywhere.
     */
    protected static String generateRandomString(int length) {
        Random random = new Random();
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append((char) random.nextInt(Character.MIN_SURROGATE));
        }

        return text.toString();
    }

    protected static void validateRequest(String deviceId, Map<String, Object> expectedExtras, int idx) {
        Map<String, String> request = getCurrentRQ()[idx];

        validateRequiredParams(getCurrentRQ()[idx], deviceId);
        for (Map.Entry<String, Object> entry : expectedExtras.entrySet()) {
            if (entry.getValue() instanceof Map) {
                assertEqualsMap((Map<String, Object>) entry.getValue(), parseMap(request.get(entry.getKey())));
            } else {
                Assert.assertEquals(entry.getValue(), request.get(entry.getKey()));
            }
        }
    }

    private static Map<String, Object> parseMap(String mapCandidate) {
        Map<String, Object> map = new ConcurrentHashMap<>();
        try {
            JSONObject json = new JSONObject(mapCandidate);
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                map.put(key, json.get(key));
            }
        } catch (JSONException e) {
            Assert.fail(e.getMessage());
        }

        return map;
    }

    protected static void assertArraysEquals(Object arr1, Object arr2) {
        // Check if both are arrays
        if (!arr1.getClass().isArray() || !arr2.getClass().isArray()) {
            Assert.fail("Both parameters must be arrays.");
        }

        // Handle primitive arrays
        if (arr1 instanceof int[] && arr2 instanceof int[]) {
            Assert.assertTrue(Arrays.equals((int[]) arr1, (int[]) arr2));
        } else if (arr1 instanceof long[] && arr2 instanceof long[]) {
            Assert.assertTrue(Arrays.equals((long[]) arr1, (long[]) arr2));
        } else if (arr1 instanceof double[] && arr2 instanceof double[]) {
            Assert.assertTrue(Arrays.equals((double[]) arr1, (double[]) arr2));
        } else if (arr1 instanceof float[] && arr2 instanceof float[]) {
            Assert.assertTrue(Arrays.equals((float[]) arr1, (float[]) arr2));
        } else if (arr1 instanceof char[] && arr2 instanceof char[]) {
            Assert.assertTrue(Arrays.equals((char[]) arr1, (char[]) arr2));
        } else if (arr1 instanceof byte[] && arr2 instanceof byte[]) {
            Assert.assertTrue(Arrays.equals((byte[]) arr1, (byte[]) arr2));
        } else if (arr1 instanceof short[] && arr2 instanceof short[]) {
            Assert.assertTrue(Arrays.equals((short[]) arr1, (short[]) arr2));
        } else if (arr1 instanceof boolean[] && arr2 instanceof boolean[]) {
            Assert.assertTrue(Arrays.equals((boolean[]) arr1, (boolean[]) arr2));
        }
        // Handle reference type arrays (like String[], Object[])
        else if (arr1 instanceof Object[] && arr2 instanceof Object[]) {
            Assert.assertTrue(Arrays.equals((Object[]) arr1, (Object[]) arr2));
        }
        // If the arrays are of different types
        else {
            Assert.fail("Array types do not match.");
        }
    }

    protected static void assertEqualsMap(Map<String, Object> map1, Map<String, Object> map2) {
        Assert.assertEquals(map1.size(), map2.size());
        for (Map.Entry<String, Object> entry : map1.entrySet()) {
            if (entry.getValue().getClass().isArray()) {
                assertArraysEquals(entry.getValue(), map2.get(entry.getKey()));
            } else {
                Assert.assertEquals(entry.getValue(), map2.get(entry.getKey()));
            }
        }
    }

    protected static void assertRQSize(int size) {
        Assert.assertEquals(size, getCurrentRQ().length);
    }

    static SafeIDGenerator incrementalViewIdGenerator() {
        AtomicInteger counter = new AtomicInteger(0);
        return () -> "idv" + counter.incrementAndGet();
    }

    static SafeIDGenerator incrementalEventIdGenerator() {
        AtomicInteger counter = new AtomicInteger(0);
        return () -> "ide" + counter.incrementAndGet();
    }
}
