package ly.count.android.sdk;

import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Reports of earlier runs that Android ended because the device ran out of memory. Each test starts the SDK twice or more on
 * the same storage, as an app does, and gives it the records Android would.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleCrashLowMemoryKillTests {
    private static final ExitRecord.Reason ANR = ExitRecord.Reason.ANR;
    private static final ExitRecord.Reason LOW_MEMORY_KILL = ExitRecord.Reason.LOW_MEMORY_KILL;

    private final RecordsOfAndroid android = new RecordsOfAndroid();
    private Countly countly;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
    }

    @After
    public void tearDown() {
        if (countly != null) {
            countly.halt();
        }
        TestUtils.getCountlyStore().clear();
    }

    /**
     * The start after a kill reports it as an unhandled crash of the run that ended, with its time and app version and none of
     * the values that describe the new run. Android gives the same record at every start, the SDK reports it at the first only.
     */
    @Test
    public void killIsReportedOnceAtTheNextStart() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        long killedAt = android.end(LOW_MEMORY_KILL, "", true);
        start(config("2.0", LOW_MEMORY_KILL));
        start(config("2.0", LOW_MEMORY_KILL));

        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(1, requests.size());
        Assert.assertEquals(String.valueOf(killedAt), requests.get(0).get("timestamp"));
        JSONObject crash = new JSONObject(requests.get(0).get("crash"));
        Assert.assertEquals("Low Memory Kill (LMK)", crash.getString("_error"));
        Assert.assertEquals("LMK", crash.getString("_type"));
        Assert.assertEquals("false", crash.getString("_nonfatal"));
        Assert.assertEquals("false", crash.getString("_background"));
        Assert.assertEquals("1.0", crash.getString("_app_version"));
        Assert.assertTrue(crash.has("_ram_total"));
        for (String notKnown : Arrays.asList("_logs", "_native_cpp", "_ram_current", "_disk_current", "_bat", "_run", "_orientation", "_online", "_muted")) {
            Assert.assertFalse(notKnown, crash.has(notKnown));
        }
        Assert.assertEquals(Arrays.asList(LOW_MEMORY_KILL, LOW_MEMORY_KILL), android.askedFor);
    }

    /**
     * When Android gives a reason in words, it goes into the log lines and not into the title, which groups the reports.
     */
    @Test
    public void descriptionIsSentAsLog() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "low swap", false);
        start(config("1.0", LOW_MEMORY_KILL));

        JSONObject crash = new JSONObject(crashRequests().get(0).get("crash"));
        Assert.assertEquals("Low Memory Kill (LMK)", crash.getString("_error"));
        Assert.assertEquals("low swap\n", crash.getString("_logs"));
    }

    /**
     * ANR reports alone do not turn it on. Turned on later, it reports the kills from then on and not the ones since the first
     * start with ANR reports.
     */
    @Test
    public void killsFromBeforeTheOptionAreNotReported() throws Exception {
        start(config("1.0", ANR));
        android.end(LOW_MEMORY_KILL, "", false);
        start(config("1.0", ANR));
        Assert.assertEquals(Collections.singletonList(ANR), android.askedFor);
        Assert.assertEquals(0, TestUtils.getCountlyStore().getLowMemoryKillHandledUntilMs());

        start(config("1.0", ANR, LOW_MEMORY_KILL));
        Assert.assertEquals(0, crashRequests().size());

        android.end(LOW_MEMORY_KILL, "", false);
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        Assert.assertEquals(Collections.singletonList("LMK"), crashTypes());
    }

    /**
     * With both options, a freeze and a kill before an update are both reported, each with the version that ended.
     */
    @Test
    public void freezeAndKillBeforeAnUpdateAreBothReported() throws Exception {
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", true);
        android.end(ANR, "", true);
        start(config("2.0", ANR, LOW_MEMORY_KILL));

        Assert.assertEquals(Arrays.asList("ANR", "LMK"), crashTypes());
        for (Map<String, String> request : crashRequests()) {
            Assert.assertEquals("1.0", new JSONObject(request.get("crash")).getString("_app_version"));
        }
    }

    /**
     * When the ANR records cannot be read, the low memory kills still are.
     */
    @Test
    public void failureOfOneReasonLeavesTheOther() throws Exception {
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", false);
        android.failingReason = ANR;
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        Assert.assertEquals(Collections.singletonList("LMK"), crashTypes());
    }

    /**
     * Without the crashes consent the record is dropped, also for a later start with consent.
     */
    @Test
    public void killIsDroppedWithoutConsent() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true));
        android.end(LOW_MEMORY_KILL, "", false);
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true));
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.crashes }));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * While the server has crash reporting turned off the record is dropped, also for the start after it is back on.
     */
    @Test
    public void killIsDroppedWhileTheServerTurnsCrashReportingOff() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", false);
        TestUtils.getCountlyStore().setServerConfig("{\"v\":1,\"t\":1,\"c\":{\"crt\":false}}");
        start(config("1.0", LOW_MEMORY_KILL));
        TestUtils.getCountlyStore().setServerConfig("{\"v\":1,\"t\":1,\"c\":{\"crt\":true}}");
        start(config("1.0", LOW_MEMORY_KILL));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * The crash filter sees a kill as a fatal crash and can drop it.
     */
    @Test
    public void crashFilterDropsKills() throws Exception {
        List<String> seen = new ArrayList<>();
        start(config("1.0", LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", false);
        CountlyConfig config = config("1.0", LOW_MEMORY_KILL);
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            seen.add(crash.getStackTrace() + ", fatal " + crash.getFatal());
            return true;
        });
        start(config);
        Assert.assertEquals(Collections.singletonList("Low Memory Kill (LMK), fatal true"), seen);
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * When the report of one kill or freeze ends in an error, here in the crash filter of the app, the same start still reports
     * the others, each with the version that ended, and no later start sends any of them again.
     */
    @Test
    public void failedReportNeitherRepeatsNorBlocksTheOthers() throws Exception {
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        android.end(ANR, "fails", true);
        long first = android.end(LOW_MEMORY_KILL, "first", true);
        android.end(LOW_MEMORY_KILL, "fails", true);
        long last = android.end(LOW_MEMORY_KILL, "last", true);
        for (int i = 0; i < 3; i++) {
            CountlyConfig config = config("2.0", ANR, LOW_MEMORY_KILL);
            config.crashes.setGlobalCrashFilterCallback(crash -> {
                if (crash.getBreadcrumbs().contains("fails")) {
                    throw new StackOverflowError("filter of the app");
                }
                return false;
            });
            start(config);

            List<Map<String, String>> requests = crashRequests();
            Assert.assertEquals("start " + i, 2, requests.size());
            Assert.assertEquals(String.valueOf(first), requests.get(0).get("timestamp"));
            Assert.assertEquals(String.valueOf(last), requests.get(1).get("timestamp"));
            Assert.assertEquals("1.0", new JSONObject(requests.get(1).get("crash")).getString("_app_version"));
        }
    }

    /**
     * While the user is undecided about the consent the kill waits, also when the app ends before the decision.
     */
    @Test
    public void killWaitsForTheConsentDecision() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", false);
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true).enableTempConsentMode());
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true).enableTempConsentMode());
        Assert.assertEquals(0, crashRequests().size());

        countly.consent().giveConsentAll();
        waitForBackgroundWork();
        Assert.assertEquals(Collections.singletonList("LMK"), crashTypes());
    }

    /**
     * When the user refuses the consent, the kill that waited is dropped, also for a later start with consent.
     */
    @Test
    public void killIsDroppedWhenTheUserRefuses() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        android.end(LOW_MEMORY_KILL, "", false);
        start(config("1.0", LOW_MEMORY_KILL).setRequiresConsent(true).enableTempConsentMode());
        countly.consent().removeConsentAll();
        waitForBackgroundWork();
        start(config("1.0", LOW_MEMORY_KILL));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * A version of the app without the option forgets the state, so a later one with it does not report the kills in between.
     */
    @Test
    public void killsWhileTheOptionWasOffAreNotReported() throws Exception {
        start(config("1.0", LOW_MEMORY_KILL));
        start(config("2.0"));
        android.end(LOW_MEMORY_KILL, "", true);
        start(config("3.0", LOW_MEMORY_KILL));
        Assert.assertEquals(0, crashRequests().size());

        android.end(LOW_MEMORY_KILL, "", false);
        start(config("3.0", LOW_MEMORY_KILL));
        Assert.assertEquals(Collections.singletonList("LMK"), crashTypes());
    }

    /**
     * A second process of the app that starts the SDK without the options has records of its own, so it leaves alone what the
     * first one stored about its freezes and kills.
     */
    @Test
    public void secondProcessWithoutTheOptionsLeavesTheStateAlone() throws Exception {
        start(config("1.0", ANR, LOW_MEMORY_KILL));
        android.end(ANR, "", true);
        android.end(LOW_MEMORY_KILL, "", true);
        countly.stop();
        Context context = TestUtils.getContext();
        context.getSharedPreferences("COUNTLY_STORE", Context.MODE_PRIVATE).edit().commit();
        SecondProcessService.runOnce(context);
        //what the second process wrote is read again, as a new start of the app does
        context.getSharedPreferences("COUNTLY_STORE", Context.MODE_MULTI_PROCESS);
        context.getSharedPreferences(CountlyStore.exitsFileName(), Context.MODE_MULTI_PROCESS);

        start(config("2.0", ANR, LOW_MEMORY_KILL));
        Assert.assertEquals(Arrays.asList("ANR", "LMK"), crashTypes());
        for (Map<String, String> request : crashRequests()) {
            Assert.assertEquals("1.0", new JSONObject(request.get("crash")).getString("_app_version"));
        }
    }

    /**
     * Starts with an undecided user count as starts with the option: kills in them wait for the decision, each with the version
     * that ended.
     */
    @Test
    public void killsWaitingAcrossUpdatesKeepTheirVersions() throws Exception {
        for (String version : new String[] { "1.0", "2.0", "3.0" }) {
            start(config(version, LOW_MEMORY_KILL).setRequiresConsent(true).enableTempConsentMode());
            if (!version.equals("3.0")) {
                android.end(LOW_MEMORY_KILL, "", true);
            }
        }
        countly.consent().giveConsentAll();
        waitForBackgroundWork();

        List<String> versions = new ArrayList<>();
        for (Map<String, String> request : crashRequests()) {
            versions.add(new JSONObject(request.get("crash")).getString("_app_version"));
        }
        Assert.assertEquals(Arrays.asList("1.0", "2.0"), versions);
    }

    /**
     * Only kills the user saw count: Android ends apps in the background to free memory all the time. An ANR counts always.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    public void onlyKillsOfAVisibleAppCount() {
        for (int seen : new int[] { RunningAppProcessInfo.IMPORTANCE_FOREGROUND, RunningAppProcessInfo.IMPORTANCE_VISIBLE }) {
            Assert.assertTrue(AndroidExitRecords.isFor(LOW_MEMORY_KILL, ApplicationExitInfo.REASON_LOW_MEMORY, seen));
            Assert.assertFalse(AndroidExitRecords.isFor(LOW_MEMORY_KILL, ApplicationExitInfo.REASON_SIGNALED, seen));
            Assert.assertFalse(AndroidExitRecords.isFor(LOW_MEMORY_KILL, ApplicationExitInfo.REASON_ANR, seen));
            Assert.assertFalse(AndroidExitRecords.isFor(ANR, ApplicationExitInfo.REASON_LOW_MEMORY, seen));
        }
        for (int notSeen : new int[] { RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE, RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            RunningAppProcessInfo.IMPORTANCE_SERVICE, RunningAppProcessInfo.IMPORTANCE_CACHED, RunningAppProcessInfo.IMPORTANCE_GONE }) {
            Assert.assertFalse(AndroidExitRecords.isFor(LOW_MEMORY_KILL, ApplicationExitInfo.REASON_LOW_MEMORY, notSeen));
            Assert.assertTrue(AndroidExitRecords.isFor(ANR, ApplicationExitInfo.REASON_ANR, notSeen));
        }
    }

    /**
     * Android is asked for real: the device did not run out of memory during the tests, so there is no record.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    public void androidHasNoRecordOfAProcessThatWasNotKilled() {
        Assert.assertEquals(Collections.emptyList(), new AndroidExitRecords(TestUtils.getContext(), new ModuleLog()).getRecordsAfter(LOW_MEMORY_KILL, 0, 3));
    }

    /**
     * Ends the run before, as the end of a process does, and starts the SDK on what it stored.
     */
    private void start(@NonNull CountlyConfig config) throws Exception {
        if (countly != null) {
            countly.stop();
        }
        countly = new Countly();
        countly.init(config);
        waitForBackgroundWork();
    }

    private static void waitForBackgroundWork() throws Exception {
        Utils.runInBackground((Callable<Void>) () -> null).get(10, TimeUnit.SECONDS);
    }

    private CountlyConfig config(@NonNull String appVersion, @NonNull ExitRecord.Reason... reported) {
        CountlyConfig config = TestUtils.createBaseConfig().setMetricOverride(Collections.singletonMap("_app_version", appVersion));
        config.crashes.exitRecordProvider = android;
        for (ExitRecord.Reason reason : reported) {
            if (reason == ANR) {
                config.crashes.enableANRReporting();
            } else {
                config.crashes.enableLowMemoryKillReporting();
            }
        }
        return config;
    }

    private static List<Map<String, String>> crashRequests() {
        List<Map<String, String>> requests = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("crash")) {
                requests.add(request);
            }
        }
        return requests;
    }

    private static List<String> crashTypes() throws Exception {
        List<String> types = new ArrayList<>();
        for (Map<String, String> request : crashRequests()) {
            types.add(new JSONObject(request.get("crash")).getString("_type"));
        }
        return types;
    }

    /** Stands in for the records Android keeps: they stay, and every start can read all of them. */
    private static class RecordsOfAndroid implements ExitRecordProvider {
        final Map<ExitRecord.Reason, List<ExitRecord>> records = new EnumMap<>(ExitRecord.Reason.class);
        final List<ExitRecord.Reason> askedFor = new ArrayList<>();
        ExitRecord.Reason failingReason = null;

        RecordsOfAndroid() {
            for (ExitRecord.Reason reason : ExitRecord.Reason.values()) {
                records.put(reason, new ArrayList<>());
            }
        }

        /**
         * Adds a record of a run the user saw and that ended now.
         *
         * @return when it ended
         */
        long end(@NonNull ExitRecord.Reason reason, @NonNull String description, boolean beforeAppUpdate) throws InterruptedException {
            Thread.sleep(2);
            long now = System.currentTimeMillis();
            Thread.sleep(2);
            records.get(reason).add(new ExitRecord(now, false, beforeAppUpdate, description, ""));
            return now;
        }

        @Override
        public @NonNull List<ExitRecord> getRecordsAfter(@NonNull ExitRecord.Reason reason, long timestampMs, int limit) {
            askedFor.add(reason);
            if (reason == failingReason) {
                throw new SecurityException("not allowed");
            }
            List<ExitRecord> newer = new ArrayList<>();
            for (ExitRecord record : records.get(reason)) {
                if (record.timestampMs > timestampMs) {
                    newer.add(record);
                }
            }
            return newer.subList(0, Math.min(limit, newer.size()));
        }
    }
}
