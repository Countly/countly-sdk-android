package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import ly.count.android.sdk.internal.RemoteConfigHelper;
import ly.count.android.sdk.internal.RemoteConfigValueStore;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static ly.count.android.sdk.RemoteConfigValueStoreTests.rcArrIntoJSON;
import static ly.count.android.sdk.RemoteConfigValueStoreTests.rcEStr;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@RunWith(AndroidJUnit4.class)
public class ModuleRemoteConfigTests {
    CountlyStore countlyStore;

    @Before
    public void setUp() {
        Countly.sharedInstance().setLoggingEnabled(true);
        countlyStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));

        countlyStore.clear();
        countlyStore.setDataSchemaVersion(MigrationHelper.DATA_SCHEMA_VERSIONS);
    }

    /**
     * Consent removal shouldn't clear stored remote config values
     */
    @Test
    public void valuesClearedOnConsentRemoval() {
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.setRequiresConsent(true);
        config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.remoteConfig });
        config.enableRemoteConfigValueCaching();
        config.enableRemoteConfigAutomaticTriggers();
        Countly countly = new Countly().init(config);

        //set RC
        String[] rcArr = { rcEStr("a", 123), rcEStr("b", "fg") };
        countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());

        Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
        Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);

        countly.consent().removeConsentAll();

        Assert.assertEquals(2, countly.remoteConfig().getValues().size()); // values are cache cleared
        for (Map.Entry<String, RCData> kv : countly.remoteConfig().getValues().entrySet()) {
            Assert.assertTrue(kv.getValue().isCurrentUsersData);
        }
    }

    /**
     * A partial download given no key at all is a download of every value: the answer replaces every stored value, as
     * the callback's full update says.
     */
    @Test
    public void partialDownloadWithNoKeys_replacesEveryValue() throws JSONException {
        final JSONObject answer = new JSONObject("{\"c\":3}");
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if (requestData.contains("method=rc")) {
                        callback.callback(answer);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        Countly countly = new Countly().init(config);

        for (int a = 0; a < 2; a++) {
            String[] rcArr = { rcEStr("a", 123), rcEStr("b", "fg") };
            countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());
            final Boolean[] fullUpdate = { null };
            RCDownloadCallback callback = (rResult, rError, fullValueUpdate, downloadedValues) -> fullUpdate[0] = fullValueUpdate;
            if (a == 0) {
                countly.remoteConfig().downloadSpecificKeys(new String[] {}, callback);
            } else {
                countly.remoteConfig().downloadOmittingKeys(new String[] {}, callback);
            }

            Assert.assertEquals(Boolean.TRUE, fullUpdate[0]);
            Map<String, RCData> values = countly.remoteConfig().getValues();
            Assert.assertEquals(values.toString(), 1, values.size());
            Assert.assertEquals(3, values.get("c").value);
        }
        countly.halt();
    }

    /**
     * A partial download with keys changes only the values in the answer: every other stored value stays, and the
     * callback does not report a full update.
     */
    @Test
    public void partialDownloadWithKeys_keepsTheOtherValues() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new ArrayList<>();
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending);
        Countly countly = new Countly().init(config);

        for (int a = 0; a < 2; a++) {
            String[] rcArr = { rcEStr("a", 123), rcEStr("b", "fg") };
            countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());
            final Boolean[] fullUpdate = { null };
            RCDownloadCallback callback = (rResult, rError, fullValueUpdate, downloadedValues) -> fullUpdate[0] = fullValueUpdate;
            if (a == 0) {
                countly.remoteConfig().downloadSpecificKeys(new String[] { "a" }, callback);
            } else {
                countly.remoteConfig().downloadOmittingKeys(new String[] { "b" }, callback);
            }
            pending.get(a).callback(new JSONObject("{\"a\":3}"));

            Assert.assertEquals(Boolean.FALSE, fullUpdate[0]);
            Map<String, RCData> values = countly.remoteConfig().getValues();
            Assert.assertEquals(values.toString(), 2, values.size());
            Assert.assertEquals(3, values.get("a").value);
            Assert.assertEquals("fg", values.get("b").value);
        }
        countly.halt();
    }

    /**
     * Making sure that automatic RC is triggered on the right requests
     * Some differences apply depending on if consent is required or isn't
     */
    @Test
    public void automaticRCTriggers() {
        for (int a = 0; a < 2; a++) {
            countlyStore.clear();
            final int[] triggerCounter = { 0 }; // because we now have server config fetch
            int intendedCount = 0;

            CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true)).disableHealthCheck();
            config.disableHealthCheck();//mocked tests fail without disabling this
            config.enableRemoteConfigAutomaticTriggers();
            if (a == 0) {
                config.setRequiresConsent(true);
                config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.remoteConfig });
            }

            config.immediateRequestGenerator = new ImmediateRequestGenerator() {
                @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                    return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                        if (!requestData.contains("method=sc")) { // this is server config, disabling it for this test
                            triggerCounter[0]++;
                        }
                    };
                }

                @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                    return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                        if (!requestData.contains("method=sc")) { // this is server config, disabling it for this test
                            triggerCounter[0]++;
                        }
                    };
                }
            };

            Countly countly = (new Countly()).init(config);
            Assert.assertEquals(++intendedCount, triggerCounter[0]);//init should create a request

            countly.consent().removeConsentAll();
            Assert.assertEquals(intendedCount, triggerCounter[0]);//consent removal does nothing

            countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.remoteConfig });
            if (a == 0) {
                Assert.assertEquals(++intendedCount, triggerCounter[0]);//giving consent should create a request
            } else {
                Assert.assertEquals(intendedCount, triggerCounter[0]);//giving consent would not create a request if no consent is required
            }

            countly.deviceId().changeWithMerge("dd");
            Assert.assertEquals(intendedCount, triggerCounter[0]);//changing device ID with merging waits for the merge request
            countlyStore.replaceRequests(new String[0]);
            timerTick(countly);
            Assert.assertEquals(++intendedCount, triggerCounter[0]);//and creates a request once that one left the queue

            countly.deviceId().changeWithoutMerge("dd11");
            if (a == 0) {
                Assert.assertEquals(intendedCount, triggerCounter[0]);//changing device ID without merging won't create a request because all consents are revoked
            } else {
                Assert.assertEquals(++intendedCount, triggerCounter[0]);//changing device ID without merging would create a request because consent is not required
            }

            countly.deviceId().enableTemporaryIdMode();
            Assert.assertEquals(intendedCount, triggerCounter[0]);//entering tempID mode should not create a request

            countly.deviceId().changeWithMerge("dd");
            if (a == 0) {
                Assert.assertEquals(intendedCount, triggerCounter[0]);//exiting temp ID mode with "withMerge" should create a request, but would not since there is no consent
            } else {
                Assert.assertEquals(++intendedCount, triggerCounter[0]);//exiting temp ID mode with "withMerge" should create a request since consent mode is not prohibiting it
            }

            countly.deviceId().enableTemporaryIdMode();
            Assert.assertEquals(intendedCount, triggerCounter[0]);//entering tempID mode should not create a request

            countly.deviceId().changeWithoutMerge("dd");
            if (a == 0) {
                Assert.assertEquals(intendedCount, triggerCounter[0]);//exiting temp ID mode with "withoutMerge" should create a request, but would not since there is no consent
            } else {
                Assert.assertEquals(++intendedCount, triggerCounter[0]);//exiting temp ID mode with "withoutMerge" should create a request since consent mode is not prohibiting it
            }
        }
    }

    /**
     * Making sure that caching occurs on the required actions and with the required config options
     * Creating a "matrix" that goes over combinations of RC config flags and consent
     */
    @Test
    public void rcValueCaching() {
        boolean valuesAreCached = false;
        for (int a = 0; a < 4; a++) {
            countlyStore.clear();

            CountlyConfig config = TestUtils.createBaseConfig();
            config.enableRemoteConfigAutomaticTriggers();

            if (a == 0 || a == 1) {
                config.setRequiresConsent(true);
                config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.remoteConfig });
            }

            if (a == 0 || a == 2) {
                config.enableRemoteConfigValueCaching();
                valuesAreCached = true;
            }

            Countly countly = new Countly().init(config);

            Assert.assertEquals(0, countly.remoteConfig().getValues().size());

            String[] rcArr = new String[] { rcEStr("a", 123), rcEStr("b", "fg") };
            countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());
            Assert.assertEquals(2, countly.remoteConfig().getValues().size());
            assertCValueCachedState(countly.remoteConfig().getValues(), false);

            //changing with merging should trigger caching
            countly.deviceId().changeWithMerge("dd");
            assertCValueCachedState(countly.remoteConfig().getValues(), valuesAreCached);

            //changing without merging should trigger caching. Lack of consent should leave no impact on this
            assertCValueCachedState(countly.remoteConfig().getValues(), valuesAreCached);
            countly.deviceId().changeWithoutMerge("dd11");

            for (int b = 0; b < 2; b++) {
                if (b == 1) {
                    countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.remoteConfig });
                }
                if (a == 0 || a == 2) {
                    //we preserve
                    Assert.assertEquals(2, countly.remoteConfig().getValues().size());
                    assertCValueCachedState(countly.remoteConfig().getValues(), true);
                    Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
                    Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);
                } else {
                    Assert.assertEquals(0, countly.remoteConfig().getValues().size());
                }
            }

            //entering temp ID mode should trigger caching. Lack of consent should leave no impact on this
            countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());
            countly.deviceId().enableTemporaryIdMode();

            for (int b = 0; b < 2; b++) {
                if (b == 1) {
                    countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.remoteConfig });
                }
                if (a == 0 || a == 2) {
                    Assert.assertEquals(2, countly.remoteConfig().getValues().size());
                    assertCValueCachedState(countly.remoteConfig().getValues(), true);
                    Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
                    Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);
                } else {
                    Assert.assertEquals(0, countly.remoteConfig().getValues().size());
                }
            }

            valuesAreCached = false;
        }
    }

    @Test
    public void validateValuePersistence() {
        //set RC
        String[] rcArr = new String[] { rcEStr("a", 123), rcEStr("b", "fg") };
        countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());

        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.enableRemoteConfigValueCaching();
        Countly countly = new Countly().init(config);

        Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
        Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);

        Countly countly2 = new Countly().init(config);
        Assert.assertEquals(123, countly2.remoteConfig().getValue("a").value);
        Assert.assertEquals("fg", countly2.remoteConfig().getValue("b").value);
    }

    /**
     * Validate that "clearAll" clears values after they are directly put into storage
     */
    @Test
    public void validateClear() {
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.enableRemoteConfigValueCaching();
        Countly countly = new Countly().init(config);

        //set RC
        String[] rcArr = new String[] { rcEStr("a", 123), rcEStr("b", "fg") };
        countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());

        Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
        Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);

        countly.remoteConfig().clearAll();

        Assert.assertEquals(0, countly.remoteConfig().getValues().size());
    }

    RCDownloadCallback createCallback(int index, int[] resArray) {
        RCDownloadCallback ret = new RCDownloadCallback() {
            @Override public void callback(RequestResult downloadResult, String error, boolean fullValueUpdate, Map<String, RCData> downloadedValues) {
                resArray[index]++;
            }
        };

        return ret;
    }

    /**
     * Validating that the RC callbacks are called for the appropriate actions
     */
    @Test
    public void rcGlobalCallback() {
        int[] resArray = new int[10];
        int cIndex = 0;

        RCDownloadCallback c0 = createCallback(cIndex++, resArray);
        RCDownloadCallback c1 = createCallback(cIndex++, resArray);
        RCDownloadCallback c2 = createCallback(cIndex++, resArray);
        RCDownloadCallback c3 = createCallback(cIndex++, resArray);
        RCDownloadCallback c4 = createCallback(cIndex++, resArray);
        RCDownloadCallback c5 = createCallback(cIndex++, resArray);
        RCDownloadCallback c6 = createCallback(cIndex, resArray);

        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true).enableRemoteConfigAutomaticTriggers();
        config.RemoteConfigRegisterGlobalCallback(c1);
        config.RemoteConfigRegisterGlobalCallback(c2);
        config.RemoteConfigRegisterGlobalCallback(c0);
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> callback.callback(null);
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> callback.callback(null);
            }
        };

        Countly countly = new Countly().init(config);

        //check initial global ones
        Assert.assertEquals(1, resArray[0]);
        Assert.assertEquals(1, resArray[1]);
        Assert.assertEquals(1, resArray[2]);
        Assert.assertEquals(0, resArray[3]);

        countly.remoteConfig().removeDownloadCallback(c1);
        countly.remoteConfig().registerDownloadCallback(c3);

        countly.remoteConfig().downloadAllKeys(c4);
        Assert.assertEquals(2, resArray[0]);
        Assert.assertEquals(1, resArray[1]);
        Assert.assertEquals(2, resArray[2]);
        Assert.assertEquals(1, resArray[3]);
        Assert.assertEquals(1, resArray[4]);

        countly.remoteConfig().downloadSpecificKeys(new String[] {}, c5);
        Assert.assertEquals(3, resArray[0]);
        Assert.assertEquals(1, resArray[1]);
        Assert.assertEquals(3, resArray[2]);
        Assert.assertEquals(2, resArray[3]);
        Assert.assertEquals(1, resArray[4]);
        Assert.assertEquals(1, resArray[5]);

        countly.remoteConfig().removeDownloadCallback(c1);
        countly.remoteConfig().downloadOmittingKeys(new String[] {}, c6);
        Assert.assertEquals(4, resArray[0]);
        Assert.assertEquals(1, resArray[1]);
        Assert.assertEquals(4, resArray[2]);
        Assert.assertEquals(3, resArray[3]);
        Assert.assertEquals(1, resArray[4]);
        Assert.assertEquals(1, resArray[5]);
        Assert.assertEquals(1, resArray[6]);
    }

    /**
     * Validate that the getters return the correct values when putting them directly into storage
     *
     * @throws JSONException
     */
    @Test
    public void validateGetters() throws JSONException {
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.enableRemoteConfigValueCaching();
        Countly countly = new Countly().init(config);

        //set RC
        JSONArray jArrI = new JSONArray("[3,\"44\",5.1,7.7]");
        JSONObject jObjI = new JSONObject("{\"q\":6,\"w\":\"op\"}");
        String[] rcArr = new String[] { rcEStr("a", 123, false), rcEStr("b", "fg"), rcEStr("c", 222222222222L, false), rcEStr("d", 1.5d), rcEStr("e", jArrI, false), rcEStr("f", jObjI) };
        countlyStore.setRemoteConfigValues(RemoteConfigValueStore.dataFromString(rcArrIntoJSON(rcArr), false, new ModuleLog()).dataToString());

        Assert.assertEquals(123, countly.remoteConfig().getValue("a").value);
        Assert.assertEquals(123, countly.remoteConfig().getValueAndEnroll("a").value);
        Assert.assertFalse(countly.remoteConfig().getValue("a").isCurrentUsersData);

        Assert.assertEquals("fg", countly.remoteConfig().getValue("b").value);
        Assert.assertEquals("fg", countly.remoteConfig().getValueAndEnroll("b").value);
        Assert.assertTrue(countly.remoteConfig().getValue("b").isCurrentUsersData);

        Assert.assertEquals(222_222_222_222L, countly.remoteConfig().getValue("c").value);
        Assert.assertEquals(222_222_222_222L, countly.remoteConfig().getValueAndEnroll("c").value);
        Assert.assertFalse(countly.remoteConfig().getValue("c").isCurrentUsersData);

        Assert.assertEquals(1.5d, countly.remoteConfig().getValue("d").value);
        Assert.assertEquals(1.5d, countly.remoteConfig().getValueAndEnroll("d").value);
        Assert.assertTrue(countly.remoteConfig().getValue("d").isCurrentUsersData);

        Assert.assertEquals(jArrI.toString(), countly.remoteConfig().getValue("e").value.toString());
        Assert.assertEquals(jArrI.toString(), countly.remoteConfig().getValueAndEnroll("e").value.toString());
        Assert.assertFalse(countly.remoteConfig().getValue("e").isCurrentUsersData);

        Assert.assertEquals(jObjI.toString(), countly.remoteConfig().getValue("f").value.toString());
        Assert.assertEquals(jObjI.toString(), countly.remoteConfig().getValueAndEnroll("f").value.toString());
        Assert.assertTrue(countly.remoteConfig().getValue("f").isCurrentUsersData);

        Map<String, RCData> valsNew = countly.remoteConfig().getValues();
        Map<String, RCData> valsNewEnroll = countly.remoteConfig().getAllValuesAndEnroll();

        Assert.assertEquals(6, valsNew.size());
        Assert.assertEquals(valsNew.size(), valsNewEnroll.size());

        for (Map.Entry<String, RCData> entry : valsNewEnroll.entrySet()) {
            Object valE = entry.getValue().value;
            Object valN = valsNew.get(entry.getKey()).value;

            if (valE instanceof JSONObject || valE instanceof JSONArray) {
                Assert.assertEquals(valN.toString(), valE.toString());
            } else {
                Assert.assertEquals(valN, valE);
            }
        }
    }

    /**
     * Just making sure nothing explodes when passing bad values
     */
    @Test
    public void passingBadValues() {
        CountlyConfig config = TestUtils.withCrashReporting(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
        config.enableRemoteConfigValueCaching();
        config.enableRemoteConfigAutomaticTriggers();
        Countly countly = new Countly().init(config);

        countly.remoteConfig().getValue(null);
        countly.remoteConfig().getValue("");
        countly.remoteConfig().getValueAndEnroll(null);
        countly.remoteConfig().getValueAndEnroll("");

        countly.remoteConfig().downloadAllKeys(null);

        countly.remoteConfig().downloadOmittingKeys(null, null);
        countly.remoteConfig().downloadOmittingKeys(new String[] {}, null);

        countly.remoteConfig().downloadSpecificKeys(null, null);
        countly.remoteConfig().downloadSpecificKeys(new String[] {}, null);

        countly.remoteConfig().enrollIntoABTestsForKeys(null);
        countly.remoteConfig().enrollIntoABTestsForKeys(new String[] {});

        countly.remoteConfig().exitABTestsForKeys(null);
        countly.remoteConfig().exitABTestsForKeys(new String[] {});

        countly.remoteConfig().testingGetVariantsForKey(null);
        countly.remoteConfig().testingGetVariantsForKey("");

        countly.remoteConfig().testingEnrollIntoVariant(null, null, null);
        countly.remoteConfig().testingEnrollIntoVariant("", "", null);

        countly.remoteConfig().testingDownloadVariantInformation(null);

        countly.remoteConfig().registerDownloadCallback(null);
        countly.remoteConfig().removeDownloadCallback(null);
    }

    /**
     * A null download callback is ignored, in the config and when it is registered later. A finished download would have
     * to call it otherwise.
     */
    @Test
    public void nullDownloadCallback_isIgnored() {
        for (boolean inConfig : new boolean[] { true, false }) {
            CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
            config.immediateRequestGenerator = new ImmediateRequestGenerator() {
                @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                    return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                        if (requestData.contains("method=rc")) {
                            callback.callback(new JSONObject());
                        }
                    };
                }

                @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                    return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    };
                }
            };
            if (inConfig) {
                config.RemoteConfigRegisterGlobalCallback(null);
            }
            Countly countly = new Countly().init(config);
            if (!inConfig) {
                countly.remoteConfig().registerDownloadCallback(null);
            }

            final RequestResult[] result = { null };
            countly.remoteConfig().downloadAllKeys((downloadResult, error, fullValueUpdate, downloadedValues) -> result[0] = downloadResult);

            Assert.assertEquals("null in the config: " + inConfig, RequestResult.Success, result[0]);
            countly.halt();
        }
    }

    /**
     * validating that 'prepareKeysIncludeExclude' works as expected
     */
    @Test
    public void validateKeyIncludeExclude() {
        //first a few cases with empty or null values
        String[] res = RemoteConfigHelper.prepareKeysIncludeExclude(null, null, mock(ModuleLog.class));
        Assert.assertNull(res[0]);
        Assert.assertNull(res[1]);

        res = RemoteConfigHelper.prepareKeysIncludeExclude(new String[0], new String[0], mock(ModuleLog.class));
        Assert.assertNull(res[0]);
        Assert.assertNull(res[1]);

        //setting first
        res = RemoteConfigHelper.prepareKeysIncludeExclude(new String[] { "a", "b" }, null, mock(ModuleLog.class));
        Assert.assertEquals("[\"a\",\"b\"]", res[0]);
        Assert.assertNull(res[1]);

        //setting second
        res = RemoteConfigHelper.prepareKeysIncludeExclude(null, new String[] { "c", "d" }, mock(ModuleLog.class));
        Assert.assertNull(res[0]);
        Assert.assertEquals("[\"c\",\"d\"]", res[1]);

        //setting both (include takes precedence)
        res = RemoteConfigHelper.prepareKeysIncludeExclude(new String[] { "e", "f" }, new String[] { "g", "h" }, mock(ModuleLog.class));
        Assert.assertEquals("[\"e\",\"f\"]", res[0]);
        Assert.assertNull(res[1]);
    }

    /**
     * validating that 'mergeCheckResponseIntoCurrentValues' works as expected
     * Simulating a few data updates, with and without clearing
     */
    @Test
    public void validateMergeReceivedResponse() throws Exception {
        CountlyConfig cc = new CountlyConfig(TestUtils.getContext(), "aaa", "http://www.aa.bb");
        Countly countly = new Countly();
        countly.init(cc);

        RemoteConfigValueStore rcvs1 = RemoteConfigValueStore.dataFromString("{\"a\": 123,\"b\": \"fg\"}", false, new ModuleLog());
        RemoteConfigValueStore rcvs2 = RemoteConfigValueStore.dataFromString("{\"b\": 33.44,\"c\": \"ww\"}", false, new ModuleLog());
        RemoteConfigValueStore rcvs3 = RemoteConfigValueStore.dataFromString("{\"t\": {},\"87\": \"yy\"}", false, new ModuleLog());

        //check initial state
        Map<String, RCData> vals = countly.remoteConfig().getValues();
        Assert.assertNotNull(vals);
        Assert.assertEquals(0, vals.size());

        //add first values without clearing
        countly.moduleRemoteConfig.mergeCheckResponseIntoCurrentValues(false, RemoteConfigHelper.DownloadedValuesIntoMap(rcvs1.values, new ModuleLog()));

        vals = countly.remoteConfig().getValues();
        Assert.assertEquals(2, vals.size());
        Assert.assertEquals(123, vals.get("a").value);
        Assert.assertEquals("fg", vals.get("b").value);

        //add second pair of values without clearing
        countly.moduleRemoteConfig.mergeCheckResponseIntoCurrentValues(false, RemoteConfigHelper.DownloadedValuesIntoMap(rcvs2.values, new ModuleLog()));

        vals = countly.remoteConfig().getValues();
        Assert.assertEquals(3, vals.size());
        Assert.assertEquals(123, vals.get("a").value);
        Assert.assertEquals(33.44, vals.get("b").value);
        Assert.assertEquals("ww", vals.get("c").value);

        //add third pair with full clear
        countly.moduleRemoteConfig.mergeCheckResponseIntoCurrentValues(true, RemoteConfigHelper.DownloadedValuesIntoMap(rcvs3.values, new ModuleLog()));

        vals = countly.remoteConfig().getValues();
        Assert.assertEquals(2, vals.size());
        Assert.assertEquals("yy", vals.get("87").value);
        Assert.assertNotNull(vals.get("t").value);
        Assert.assertEquals(0, ((JSONObject) vals.get("t").value).length());
    }

    /**
     * Concurrency test: simulate rapid merge operations while concurrently reading values
     * to ensure no ConcurrentModificationException or data corruption occurs after introducing
     * fine-grained remoteConfigLock and CopyOnWriteArrayList for callbacks.
     */
    @Test
    public void concurrentMergeAndReads() throws Exception {
        CountlyConfig cc = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("dev1").setLoggingEnabled(true);
        cc.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() { return (a,b,c,d,e,f,g) -> { if (f!=null) f.callback(null); }; }
            @Override public ImmediateRequestI CreatePreflightRequestMaker() { return (a,b,c,d,e,f,g) -> { if (f!=null) f.callback(null); }; }
        };
        Countly countly = new Countly().init(cc);

        RemoteConfigValueStore rcvsA = RemoteConfigValueStore.dataFromString("{\"k1\":123,\"k2\":\"v2\"}", false, new ModuleLog());
        RemoteConfigValueStore rcvsB = RemoteConfigValueStore.dataFromString("{\"k2\":777,\"k3\":{}}", false, new ModuleLog());
        RemoteConfigValueStore rcvsC = RemoteConfigValueStore.dataFromString("{\"k4\":true,\"k5\":55.5}", false, new ModuleLog());

        RemoteConfigValueStore[] arr = new RemoteConfigValueStore[] { rcvsA, rcvsB, rcvsC };

        final int MERGE_THREADS = 3;
        final int READ_THREADS = 4;
        final int MERGE_OPS = 150;
        final int READ_OPS = 600;

        Thread[] mergers = new Thread[MERGE_THREADS];
        Thread[] readers = new Thread[READ_THREADS];
        final Exception[] failure = { null };

        for (int i = 0; i < MERGE_THREADS; i++) {
            final int idx = i;
            mergers[i] = new Thread(() -> {
                try {
                    for (int j = 0; j < MERGE_OPS; j++) {
                        RemoteConfigValueStore pick = arr[(idx + j) % arr.length];
                        boolean clear = (j % 10) == 0; // occasionally force a clear path
                        countly.moduleRemoteConfig.mergeCheckResponseIntoCurrentValues(clear, RemoteConfigHelper.DownloadedValuesIntoMap(pick.values, new ModuleLog()));
                    }
                } catch (Exception ex) {
                    failure[0] = ex;
                }
            }, "RC-Merger-" + i);
            mergers[i].start();
        }

        for (int i = 0; i < READ_THREADS; i++) {
            readers[i] = new Thread(() -> {
                try {
                    for (int j = 0; j < READ_OPS; j++) {
                        countly.remoteConfig().getValue("k1");
                        countly.remoteConfig().getValues();
                        countly.remoteConfig().getAllValuesAndEnroll();
                    }
                } catch (Exception ex) {
                    failure[0] = ex;
                }
            }, "RC-Reader-" + i);
            readers[i].start();
        }

        for (Thread t : mergers) { t.join(); }
        for (Thread t : readers) { t.join(); }

        if (failure[0] != null) {
            Assert.fail("Concurrency test failure: " + failure[0]);
        }

        // resulting map should not contain partially written entries 
        Map<String, RCData> finalVals = countly.remoteConfig().getValues();
        for (Map.Entry<String, RCData> e : finalVals.entrySet()) {
            Assert.assertNotNull("Null RCData encountered for key=" + e.getKey(), e.getValue());
        }
    }

    static void assertCValueCachedState(Map<String, RCData> rcValues, boolean valuesAreCached) {
        for (Map.Entry<String, RCData> entry : rcValues.entrySet()) {
            if (valuesAreCached) {
                Assert.assertFalse(entry.getValue().isCurrentUsersData);
            } else {
                Assert.assertTrue(entry.getValue().isCurrentUsersData);
            }
        }
    }

    /**
     * An init that gives a device ID after a run in temporary ID mode downloads the values once with automatic
     * triggers, and calls the download callback once.
     */
    @Test
    public void initLeavingTemporaryIdMode_downloadsOnce() throws JSONException {
        Countly previousRun = new Countly().init(new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").enableTemporaryDeviceIdMode());
        Assert.assertTrue(previousRun.moduleDeviceId.isTemporaryIdEnabled());
        previousRun.stop();

        final int[] downloads = { 0 };
        final int[] callbacks = { 0 };
        final JSONObject answer = new JSONObject("{\"a\":1}");
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.enableRemoteConfigAutomaticTriggers();
        config.RemoteConfigRegisterGlobalCallback(createCallback(0, callbacks));
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if (requestData.contains("method=rc")) {
                        downloads[0]++;
                        callback.callback(answer);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        Countly countly = new Countly().init(config);

        Assert.assertFalse(countly.moduleDeviceId.isTemporaryIdEnabled());
        Assert.assertEquals(1, downloads[0]);
        Assert.assertEquals(1, callbacks[0]);
        countly.halt();
    }

    /**
     * A download whose response arrives after halt() belongs to the user the instance had, and halt() erased the store.
     * The response is dropped and the caller is told, so nothing lands in the store the next init reads.
     */
    @Test
    public void downloadResponseAfterHalt_isDroppedAndReportedAsError() throws JSONException {
        final ImmediateRequestMaker.InternalImmediateRequestCallback[] pending = { null };
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if (requestData.contains("method=rc")) {
                        pending[0] = callback;
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
        Countly countly = new Countly().init(config);

        final RequestResult[] result = { null };
        final String[] error = { null };
        countly.remoteConfig().downloadAllKeys((rResult, rError, fullValueUpdate, downloadedValues) -> {
            result[0] = rResult;
            error[0] = rError;
        });
        Assert.assertNotNull("the download must still be in flight", pending[0]);
        Assert.assertNull(result[0]);

        countly.halt();
        pending[0].callback(new JSONObject("{\"a\":123}"));

        Assert.assertEquals(RequestResult.Error, result[0]);
        Assert.assertNotNull(error[0]);
        String stored = countlyStore.getRemoteConfigValues();
        Assert.assertTrue("nothing may land in the erased store, found:[" + stored + "]", stored == null || stored.isEmpty());
    }

    /**
     * A download whose response arrives after the device ID changed belongs to the previous user
     * - with and without merge, nothing is stored and the callbacks get an error without the values
     * - also when the ID was changed back meanwhile, as the stored values were cleared for the users in between
     * - a download started after the change is stored as usual
     */
    @Test
    public void downloadResponseAfterDeviceIdChange_isDroppedAndReportedAsError() throws JSONException {
        Map<String, Consumer<Countly>> idChanges = new LinkedHashMap<>();
        idChanges.put("without merge", countly -> countly.deviceId().changeWithoutMerge("bob"));
        idChanges.put("with merge", countly -> countly.deviceId().changeWithMerge("bob"));
        idChanges.put("and back", countly -> {
            countly.deviceId().changeWithoutMerge("bob");
            countly.deviceId().changeWithoutMerge("alice");
        });
        idChanges.put("to temporary ID mode", countly -> countly.deviceId().enableTemporaryIdMode());

        for (Map.Entry<String, Consumer<Countly>> idChange : idChanges.entrySet()) {
            countlyStore.clear();
            List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new ArrayList<>();
            CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true);
            config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending);
            List<String> globalResults = new ArrayList<>();
            config.RemoteConfigRegisterGlobalCallback((rResult, rError, fullValueUpdate, downloadedValues) -> globalResults.add(rResult + " " + downloadedValues));
            Countly countly = new Countly().init(config);

            final RequestResult[] result = { null };
            final String[] error = { null };
            countly.remoteConfig().downloadAllKeys((rResult, rError, fullValueUpdate, downloadedValues) -> {
                result[0] = rResult;
                error[0] = rError;
            });
            Assert.assertEquals(idChange.getKey(), 1, pending.size());

            idChange.getValue().accept(countly);
            pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));

            Assert.assertEquals(idChange.getKey(), RequestResult.Error, result[0]);
            Assert.assertNotNull(idChange.getKey(), error[0]);
            Assert.assertEquals(idChange.getKey(), Collections.singletonList("Error null"), globalResults);
            Assert.assertNull(idChange.getKey(), countly.remoteConfig().getValue("plan").value);

            if (!countly.deviceId().getID().equals(DeviceId.temporaryCountlyDeviceId)) {
                countly.remoteConfig().downloadAllKeys(null);
                pending.get(1).callback(new JSONObject("{\"plan\":\"free\"}"));
                Assert.assertEquals(idChange.getKey(), "free", countly.remoteConfig().getValue("plan").value);
                Assert.assertTrue(idChange.getKey(), countly.remoteConfig().getValue("plan").isCurrentUsersData);
            }
        }
    }

    /**
     * A download that starts while the device ID changes, after the stored values were cleared but before the new ID is
     * stored, still asks for the previous user, so its answer is dropped and reported as an error
     * - with and without merge, and when entering temporary ID mode
     * - the log listener starts it at the clearing step, where another thread could start one
     */
    @Test
    public void downloadStartedWhileTheDeviceIdChanges_isDropped() throws JSONException {
        Map<String, Consumer<Countly>> idChanges = new LinkedHashMap<>();
        idChanges.put("without merge", countly -> countly.deviceId().changeWithoutMerge("bob"));
        idChanges.put("with merge", countly -> countly.deviceId().changeWithMerge("bob"));
        idChanges.put("to temporary ID mode", countly -> countly.deviceId().enableTemporaryIdMode());

        for (Map.Entry<String, Consumer<Countly>> idChange : idChanges.entrySet()) {
            countlyStore.clear();
            List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new ArrayList<>();
            List<String> requests = new ArrayList<>();
            final Countly[] instance = { null };
            final boolean[] armed = { false };
            final RequestResult[] result = { null };
            CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true);
            config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending, requests);
            config.setLogListener((logMessage, logLevel) -> {
                if (armed[0] && logMessage.contains("CacheOrClearRCValuesIfNeeded")) {
                    armed[0] = false;
                    instance[0].remoteConfig().downloadAllKeys((rResult, rError, fullValueUpdate, downloadedValues) -> result[0] = rResult);
                }
            });
            instance[0] = new Countly().init(config);

            armed[0] = true;
            idChange.getValue().accept(instance[0]);
            Assert.assertEquals(idChange.getKey(), 1, pending.size());
            Assert.assertTrue(idChange.getKey() + ", the download must ask for the previous user:[" + requests.get(0) + "]", requests.get(0).contains("device_id=alice"));

            pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));

            Assert.assertEquals(idChange.getKey(), RequestResult.Error, result[0]);
            Assert.assertNull(idChange.getKey(), instance[0].remoteConfig().getValue("plan").value);
        }
    }

    /**
     * With automatic triggers, the download a device ID change starts belongs to the new user and is kept, and the
     * answer to the download init started for the previous user is dropped, in either order of arrival
     */
    @Test
    public void automaticDownloadAfterDeviceIdChange_isKept() throws JSONException {
        Map<String, Consumer<Countly>> idChanges = new LinkedHashMap<>();
        idChanges.put("without merge", countly -> countly.deviceId().changeWithoutMerge("bob"));
        idChanges.put("with merge", countly -> countly.deviceId().changeWithMerge("bob"));

        for (Map.Entry<String, Consumer<Countly>> idChange : idChanges.entrySet()) {
            for (boolean newUserAnswersFirst : new boolean[] { true, false }) {
                String label = idChange.getKey() + (newUserAnswersFirst ? ", new user's answer first" : ", previous user's answer first");
                countlyStore.clear();
                List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new ArrayList<>();
                List<String> requests = new ArrayList<>();
                CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true).enableRemoteConfigAutomaticTriggers();
                config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending, requests);
                List<String> globalResults = new ArrayList<>();
                config.RemoteConfigRegisterGlobalCallback((rResult, rError, fullValueUpdate, downloadedValues) -> globalResults.add(rResult + (downloadedValues == null ? " without values" : " " + downloadedValues.keySet())));
                Countly countly = new Countly().init(config);
                Assert.assertEquals(label + ", init starts a download", 1, pending.size());

                idChange.getValue().accept(countly);
                countlyStore.replaceRequests(new String[0]);
                timerTick(countly);
                Assert.assertEquals(label + ", the change starts a download", 2, pending.size());
                Assert.assertTrue(label + ":[" + requests.get(0) + "]", requests.get(0).contains("device_id=alice"));
                Assert.assertTrue(label + ":[" + requests.get(1) + "]", requests.get(1).contains("device_id=bob"));

                if (newUserAnswersFirst) {
                    pending.get(1).callback(new JSONObject("{\"plan\":\"free\"}"));
                    pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));
                    Assert.assertEquals(label, Arrays.asList("Success [plan]", "Error without values"), globalResults);
                } else {
                    pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));
                    pending.get(1).callback(new JSONObject("{\"plan\":\"free\"}"));
                    Assert.assertEquals(label, Arrays.asList("Error without values", "Success [plan]"), globalResults);
                }
                Assert.assertEquals(label, "free", countly.remoteConfig().getValue("plan").value);
                Assert.assertTrue(label, countly.remoteConfig().getValue("plan").isCurrentUsersData);
            }
        }
    }

    /**
     * With value caching, an answer dropped after a device ID change leaves the previous user's values as the change
     * marked them: cached, not current, and not replaced by the dropped values. The new user's download replaces them
     */
    @Test
    public void downloadResponseAfterDeviceIdChange_withCaching_leavesValuesCached() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new ArrayList<>();
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true).enableRemoteConfigValueCaching();
        config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending);
        Countly countly = new Countly().init(config);

        countly.remoteConfig().downloadAllKeys(null);
        pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));
        Assert.assertTrue(countly.remoteConfig().getValue("plan").isCurrentUsersData);

        final RequestResult[] result = { null };
        countly.remoteConfig().downloadAllKeys((rResult, rError, fullValueUpdate, downloadedValues) -> result[0] = rResult);
        countly.deviceId().changeWithoutMerge("bob");
        pending.get(1).callback(new JSONObject("{\"plan\":\"gold\"}"));

        Assert.assertEquals(RequestResult.Error, result[0]);
        RCData plan = countly.remoteConfig().getValue("plan");
        Assert.assertEquals("premium", plan.value);
        Assert.assertFalse(plan.isCurrentUsersData);

        countly.remoteConfig().downloadAllKeys(null);
        pending.get(2).callback(new JSONObject("{\"plan\":\"free\"}"));
        plan = countly.remoteConfig().getValue("plan");
        Assert.assertEquals("free", plan.value);
        Assert.assertTrue(plan.isCurrentUsersData);
    }

    /**
     * The automatic download waits only for the merge request of the current user
     * - it starts once, on the main thread, when that request left the queue
     * - a change without merge starts it right away, although the earlier merge request still waits
     * - so does a new app key, in the next loop of the main thread, as the merge request belongs to the app before
     */
    @Test
    public void automaticDownload_waitsForTheMergeRequestOfTheCurrentUser() {
        List<String> requests = new CopyOnWriteArrayList<>();
        Countly countly = new Countly().init(configThatHoldsDownloads(requests));
        Assert.assertEquals(1, requests.size());

        countly.deviceId().changeWithMerge("bob");
        timerTick(countly);
        Assert.assertEquals(1, requests.size());

        countly.deviceId().changeWithoutMerge("carol");
        Assert.assertEquals(2, requests.size());
        Assert.assertTrue(requests.get(1), requests.get(1).contains("device_id=carol&"));

        countly.deviceId().changeWithMerge("dave & co");
        timerTick(countly);
        Assert.assertEquals(2, requests.size());
        countly.requestQueue().flushQueues();
        timerTick(countly);
        timerTick(countly);
        Assert.assertEquals(3, requests.size());
        Assert.assertTrue(requests.get(2), requests.get(2).contains("device_id=" + UtilsNetworking.urlEncodeString("dave & co") + "&"));

        countly.deviceId().changeWithMerge("erin");
        Assert.assertEquals(3, requests.size());
        countly.requestQueue().changeAppKey("other_key");
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertEquals(4, requests.size());
        Assert.assertTrue(requests.get(3), requests.get(3).contains("app_key=other_key&device_id=erin&"));
        timerTick(countly);
        Assert.assertEquals(4, requests.size());
        countly.halt();
    }

    /**
     * A download that waits for the merge request does not start after the consent was removed or the instance was
     * halted. Consent given meanwhile waits too
     */
    @Test
    public void automaticDownload_waitingForTheMergeRequest_followsConsentAndHalt() {
        List<String> requests = new CopyOnWriteArrayList<>();
        String[] remoteConfig = { Countly.CountlyFeatureNames.remoteConfig };
        Countly countly = new Countly().init(configThatHoldsDownloads(requests).setRequiresConsent(true).setConsentEnabled(remoteConfig));
        Assert.assertEquals(1, requests.size());

        countly.deviceId().changeWithMerge("bob");
        countly.consent().removeConsentAll();
        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        Assert.assertEquals(1, requests.size());

        countly.deviceId().changeWithMerge("carol");
        countly.consent().giveConsent(remoteConfig);
        Assert.assertEquals(1, requests.size());
        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        Assert.assertEquals(2, requests.size());

        countly.deviceId().changeWithMerge("dave");
        ModuleRemoteConfig module = countly.moduleRemoteConfig;
        countly.halt();
        countlyStore.replaceRequests(new String[0]);
        module.checkDownloadHeldForMerge();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertEquals(2, requests.size());
    }

    /**
     * While networking is turned off, the download callbacks hear once that the download failed. It still waits for the
     * merge request, and starts when the server turned networking on again and that request was sent
     */
    @Test
    public void automaticDownload_withNetworkingOff_reportsOnceAndStillWaits() {
        for (boolean offAtTheChange : new boolean[] { true, false }) {
            countlyStore.clear();
            List<Boolean> networkingAtDownload = new CopyOnWriteArrayList<>();
            List<RequestResult> results = new CopyOnWriteArrayList<>();
            CountlyConfig config = configThatHoldsDownloads(new CopyOnWriteArrayList<>());
            config.immediateRequestGenerator = createIRGThatFailsDownloadsWithoutNetworking(networkingAtDownload);
            config.RemoteConfigRegisterGlobalCallback((rResult, rError, fullValueUpdate, downloadedValues) -> results.add(rResult));
            Countly countly = new Countly().init(config);
            //stubbed before the sending thread can call it
            ConfigurationProvider settings = mock(ConfigurationProvider.class, delegatesTo(countly.moduleRemoteConfig.configProvider));
            countly.moduleRemoteConfig.configProvider = settings;
            countly.connectionQueue_.configProvider = settings;
            networkingAtDownload.clear();

            AtomicBoolean networking = new AtomicBoolean(!offAtTheChange);
            doAnswer(invocation -> networking.get()).when(settings).getNetworkingEnabled();
            countly.deviceId().changeWithMerge("bob");
            networking.set(false);
            timerTick(countly);
            timerTick(countly);
            Assert.assertEquals(Collections.singletonList(false), networkingAtDownload);
            Assert.assertEquals(Collections.singletonList(RequestResult.Error), results);

            networking.set(true);
            countly.moduleRemoteConfig.checkDownloadHeldForMerge();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Assert.assertEquals(1, networkingAtDownload.size());

            networking.set(false);
            countlyStore.replaceRequests(new String[0]);
            timerTick(countly);
            Assert.assertEquals("no second error when the merge request left the queue", 1, results.size());

            networking.set(true);
            countly.moduleRemoteConfig.checkDownloadHeldForMerge();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Assert.assertEquals(Arrays.asList(false, true), networkingAtDownload);
            countly.halt();
        }
    }

    /**
     * A download that waited for the merge request goes on waiting when networking is turned off and that request leaves
     * the queue before the failure was reported, and when the server URL changes meanwhile
     */
    @Test
    public void automaticDownload_mergeRequestLeavesBeforeNetworkingOffIsReported_stillWaits() {
        List<Boolean> networkingAtDownload = new CopyOnWriteArrayList<>();
        List<RequestResult> results = new CopyOnWriteArrayList<>();
        CountlyConfig config = configThatHoldsDownloads(new CopyOnWriteArrayList<>());
        config.immediateRequestGenerator = createIRGThatFailsDownloadsWithoutNetworking(networkingAtDownload);
        config.RemoteConfigRegisterGlobalCallback((rResult, rError, fullValueUpdate, downloadedValues) -> results.add(rResult));
        Countly countly = new Countly().init(config);
        ConfigurationProvider settings = mock(ConfigurationProvider.class, delegatesTo(countly.moduleRemoteConfig.configProvider));
        AtomicBoolean networking = new AtomicBoolean(true);
        doAnswer(invocation -> networking.get()).when(settings).getNetworkingEnabled();
        countly.moduleRemoteConfig.configProvider = settings;
        countly.connectionQueue_.configProvider = settings;
        networkingAtDownload.clear();

        countly.deviceId().changeWithMerge("bob");
        networking.set(false);
        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        timerTick(countly);
        Assert.assertEquals(Collections.singletonList(RequestResult.Error), results);

        countly.requestQueue().changeServerUrl("http://other.test.count.ly");
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertEquals("one more error for the changed server URL", 2, results.size());

        networking.set(true);
        timerTick(countly);
        Assert.assertEquals(Arrays.asList(false, false, true), networkingAtDownload);
        countly.halt();
    }

    /**
     * A merge request that an earlier run left in the queue goes before the automatic download of init, and before the
     * one that leaving temporary ID mode starts
     */
    @Test
    public void automaticDownload_waitsForAStoredMergeRequest_atInitAndAfterTemporaryIdMode() {
        String merge = "app_key=appkey&device_id=bob&t=0&old_device_id=alice&timestamp=1";
        List<String> requests = new CopyOnWriteArrayList<>();
        countlyStore.replaceRequests(new String[] { merge });
        Countly countly = new Countly().init(configThatHoldsDownloads(requests).setDeviceId("bob"));
        timerTick(countly);
        Assert.assertTrue(requests.toString(), requests.isEmpty());
        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        Assert.assertEquals(1, requests.size());

        countly.deviceId().enableTemporaryIdMode();
        countlyStore.replaceRequests(new String[] { merge });
        countly.deviceId().changeWithoutMerge("bob");
        timerTick(countly);
        Assert.assertEquals(1, requests.size());
        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        Assert.assertEquals(2, requests.size());
        Assert.assertTrue(requests.get(1), requests.get(1).contains("device_id=bob&"));
        countly.halt();
    }

    /**
     * An app that moves its stored requests to the new app key right after changing it, takes a waiting merge request
     * along, so the download for the new app waits for it
     */
    @Test
    public void automaticDownload_afterAnAppKeyChange_waitsForAMergeRequestThatIsTakenAlong() {
        List<String> requests = new CopyOnWriteArrayList<>();
        Countly countly = new Countly().init(configThatHoldsDownloads(requests));
        countly.deviceId().changeWithMerge("bob");
        Assert.assertEquals(1, requests.size());

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            countly.requestQueue().changeAppKey("other_key");
            countly.requestQueue().overwriteAppKeys();
        });
        timerTick(countly);
        Assert.assertEquals(requests.toString(), 1, requests.size());

        countlyStore.replaceRequests(new String[0]);
        timerTick(countly);
        Assert.assertEquals(2, requests.size());
        Assert.assertTrue(requests.get(1), requests.get(1).contains("app_key=other_key&device_id=bob&"));
        countly.halt();
    }

    /** Creates a generator that answers a download with nothing while networking is off, and notes for each whether it was on. */
    private static ImmediateRequestGenerator createIRGThatFailsDownloadsWithoutNetworking(List<Boolean> networkingAtDownload) {
        return new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if (requestData.contains("method=rc")) {
                        networkingAtDownload.add(networkingIsEnabled);
                        if (!networkingIsEnabled) {
                            callback.callback(null);
                        }
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
    }

    /** A config with automatic download triggers that keeps the request data of the downloads instead of sending them. */
    private static CountlyConfig configThatHoldsDownloads(List<String> requests) {
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true).enableRemoteConfigAutomaticTriggers();
        config.immediateRequestGenerator = createIRGThatHoldsDownloads(new CopyOnWriteArrayList<>(), requests);
        return config;
    }

    /** Runs the update timer once, and what it posts to the main thread. */
    private static void timerTick(Countly countly) {
        countly.onTimer();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    /**
     * A download call must not wait for the lock that storing an answer holds. The thread storing it runs the app's
     * log listener meanwhile, and a listener that calls into the SDK waits for the instance lock that a download call
     * on another thread holds, so the two would wait for each other forever
     */
    @Test
    public void downloadCall_doesNotWaitWhileAnAnswerIsStored() throws JSONException {
        List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending = new CopyOnWriteArrayList<>();
        final Countly[] instance = { null };
        final boolean[] armed = { false };
        final boolean[] otherCallFinishedMeanwhile = { false };
        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("alice").setLoggingEnabled(true);
        config.immediateRequestGenerator = createIRGThatHoldsDownloads(pending);
        config.setLogListener((logMessage, logLevel) -> {
            if (armed[0] && logMessage.contains("Finished remote config processing")) {
                armed[0] = false;
                Thread other = new Thread(() -> instance[0].remoteConfig().downloadAllKeys(null));
                other.start();
                try {
                    other.join(5000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                otherCallFinishedMeanwhile[0] = !other.isAlive();
            }
        });
        instance[0] = new Countly().init(config);

        instance[0].remoteConfig().downloadAllKeys(null);
        armed[0] = true;
        pending.get(0).callback(new JSONObject("{\"plan\":\"premium\"}"));

        Assert.assertTrue("a download call on another thread waited until the answer was stored", otherCallFinishedMeanwhile[0]);
        Assert.assertEquals(2, pending.size());
        Assert.assertEquals("premium", instance[0].remoteConfig().getValue("plan").value);
    }

    /**
     * Creates a generator that keeps the callbacks of remote config downloads instead of answering them
     */
    private static ImmediateRequestGenerator createIRGThatHoldsDownloads(List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending) {
        return createIRGThatHoldsDownloads(pending, new CopyOnWriteArrayList<>());
    }

    /**
     * Creates a generator that keeps the callbacks of remote config downloads instead of answering them, and the request
     * data each download sent, in the same order
     */
    private static ImmediateRequestGenerator createIRGThatHoldsDownloads(List<ImmediateRequestMaker.InternalImmediateRequestCallback> pending, List<String> requests) {
        return new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if (requestData.contains("method=rc")) {
                        pending.add(callback);
                        requests.add(requestData);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
    }
}
