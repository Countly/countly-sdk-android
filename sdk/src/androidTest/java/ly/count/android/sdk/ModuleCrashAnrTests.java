package ly.count.android.sdk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Reports of earlier runs that Android ended because the app did not respond. Each test starts the SDK twice or more on the
 * same storage, as an app does, and gives it the records Android would.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleCrashAnrTests {
    private static final String REASON = "Input dispatching timed out (4f2 com.app/.CartActivity (server) is not responding. Waited 5002ms for MotionEvent)";

    /** The text Android keeps, shortened: a header, a thread without Java frames, the blocked main thread and the one it waits for. */
    private static final String TRACE = "----- pid 3249 at 2026-12-25 02:00:02.337044800+0900 -----\n"
        + "Cmd line: com.app\n"
        + "Build type: optimized\n"
        + "\n"
        + "DALVIK THREADS (3):\n"
        + "\"Signal Catcher\" daemon prio=10 tid=6 Runnable\n"
        + "  | group=\"system\" sCount=0 ucsCount=0 flags=0 obj=0x12c00288 self=0x7d9b85e14fc0\n"
        + "  native: #00 pc 00000000005a5fd1  /apex/com.android.art/lib64/libart.so (art::DumpNativeStack+129)\n"
        + "  (no managed stack frames)\n"
        + "\n"
        + "\"main\" prio=5 tid=1 Blocked\n"
        + "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x72f859c8 self=0x7d9b85e0a380\n"
        + "  | held mutexes=\n"
        + "  at com.app.Cart.total(Cart.java:41)\n"
        + "  - waiting to lock <0x0965b6a1> (a com.app.Cart) held by thread 12\n"
        + "  at com.app.CartActivity.onResume(CartActivity.java:88)\n"
        + "  at android.app.Activity.performResume(Activity.java:8225)\n"
        + "\n"
        + "\"sync\" prio=5 tid=12 Sleeping\n"
        + "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x12c80a48 self=0x7d9b85e41a90\n"
        + "  native: #00 pc 000000000009f1d8  /apex/com.android.runtime/lib64/bionic/libc.so (syscall+24)\n"
        + "  at java.lang.Thread.sleep(Native method)\n"
        + "  - sleeping on <0x0a1b2c3d> (a java.lang.Object)\n"
        + "  at com.app.Sync.run(Sync.java:17)\n"
        + "  - locked <0x0965b6a1> (a com.app.Cart)\n"
        + "\n"
        + "----- end 3249 -----\n";

    private static final String MAIN_STACK = "Application Not Responding (ANR) in CartActivity\n"
        + "\tat com.app.Cart.total(Cart.java:41)\n"
        + "\tat com.app.CartActivity.onResume(CartActivity.java:88)\n"
        + "\tat android.app.Activity.performResume(Activity.java:8225)";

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
     * The start after a freeze reports it as an unhandled crash of the run that froze: its time, its app version, the stack
     * of its main thread, and none of the values that describe the new run.
     */
    @Test
    public void freezeIsReportedAtTheNextStart() throws Exception {
        start(config("1.0"));
        long frozeAt = android.freezeBeforeUpdate(REASON, TRACE);
        start(config("2.0"));

        Map<String, String> request = onlyCrashRequest();
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(frozeAt);
        Assert.assertEquals(String.valueOf(frozeAt), request.get("timestamp"));
        Assert.assertEquals(String.valueOf(calendar.get(Calendar.HOUR_OF_DAY)), request.get("hour"));
        Assert.assertEquals(String.valueOf(calendar.get(Calendar.DAY_OF_WEEK) - 1), request.get("dow"));

        JSONObject crash = new JSONObject(request.get("crash"));
        Assert.assertEquals(MAIN_STACK, crash.getString("_error"));
        Assert.assertEquals("ANR", crash.getString("_type"));
        Assert.assertEquals("false", crash.getString("_nonfatal"));
        Assert.assertEquals("false", crash.getString("_background"));
        Assert.assertEquals("1.0", crash.getString("_app_version"));
        Assert.assertEquals(REASON + "\nmain thread: Blocked\nwaiting to lock <0x0965b6a1> (a com.app.Cart) held by thread 12\n", crash.getString("_logs"));
        Assert.assertTrue(crash.has("_ram_total"));
        for (String ofTheNewRun : Arrays.asList("_native_cpp", "_ram_current", "_disk_current", "_bat", "_run", "_orientation", "_online", "_muted")) {
            Assert.assertFalse(ofTheNewRun, crash.has(ofTheNewRun));
        }
    }

    /**
     * An app that freezes in the first start after an update, before it starts the SDK, froze in the new version, although the
     * SDK last ran in the old one.
     */
    @Test
    public void freezeAfterAnUpdateBelongsToTheNewVersion() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        start(config("2.0"));
        Assert.assertEquals("2.0", new JSONObject(onlyCrashRequest().get("crash")).getString("_app_version"));
    }

    /**
     * Android gives the same record at every start, the SDK reports it at the first one only. A later freeze is reported again.
     */
    @Test
    public void freezeIsReportedOnce() throws Exception {
        start(config("1.0"));
        long first = android.freezeBeforeUpdate(REASON, TRACE);
        start(config("2.0"));
        start(config("2.0"));
        Assert.assertEquals(1, crashRequests().size());
        Assert.assertEquals(2, android.askedAfter.size());
        Assert.assertEquals(first, (long) android.askedAfter.get(1));

        android.freeze(REASON, TRACE, true);
        start(config("2.0"));
        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(2, requests.size());
        JSONObject second = new JSONObject(requests.get(1).get("crash"));
        Assert.assertEquals("2.0", second.getString("_app_version"));
        Assert.assertEquals("true", second.getString("_background"));
    }

    /**
     * Records from before the first start with the option belong to app versions the SDK does not know, so they are not reported.
     */
    @Test
    public void recordsFromBeforeTheFirstStartAreNotReported() throws Exception {
        android.freeze(REASON, TRACE, false);
        start(config("1.0"));
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * Without the option Android is not asked and nothing is stored, crash reporting alone does not turn it on.
     */
    @Test
    public void nothingHappensWithoutTheOption() throws Exception {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.crashes.exitRecordProvider = android;
        start(config);
        android.freeze(REASON, TRACE, false);
        config = TestUtils.createBaseConfig();
        config.crashes.exitRecordProvider = android;
        start(config);

        Assert.assertEquals(Collections.emptyList(), android.askedAfter);
        Assert.assertEquals(0, crashRequests().size());
        Assert.assertEquals(0, TestUtils.getCountlyStore().getAnrHandledUntilMs());
    }

    /**
     * Without the crashes consent the record is dropped as a native crash dump is: also a later start with consent does not
     * report it.
     */
    @Test
    public void freezeIsDroppedWithoutConsent() throws Exception {
        start(config("1.0").setRequiresConsent(true));
        android.freeze(REASON, TRACE, false);
        start(config("1.0").setRequiresConsent(true));
        start(config("1.0").setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.crashes }));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * While the server has crash reporting turned off the record is dropped, also for the start after it is back on.
     */
    @Test
    public void freezeIsDroppedWhileTheServerTurnsCrashReportingOff() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        TestUtils.getCountlyStore().setServerConfig("{\"v\":1,\"t\":1,\"c\":{\"crt\":false}}");
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());
        TestUtils.getCountlyStore().setServerConfig("{\"v\":1,\"t\":1,\"c\":{\"crt\":true}}");
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * The crash filter sees a freeze as it sees a crash, and can change it or drop it.
     */
    @Test
    public void crashFilterChangesAndDropsFreezes() throws Exception {
        start(config("1.0"));
        android.freeze("keep", TRACE, false);
        android.freeze("drop", TRACE, false);
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            boolean drop = crash.getBreadcrumbs().get(0).equals("drop");
            crash.getBreadcrumbs().set(0, "changed");
            return drop;
        });
        start(config);

        JSONObject crash = new JSONObject(onlyCrashRequest().get("crash"));
        Assert.assertTrue(crash.getString("_logs").startsWith("changed\n"));
    }

    /**
     * The data of an intent in Android's reason can be a link with a token or a phone number, so it is left out.
     */
    @Test
    public void dataOfAnIntentIsNotSent() throws Exception {
        start(config("1.0"));
        android.freeze("Broadcast of Intent { act=android.intent.action.VIEW dat=https://shop.example/pay?token=42 flg=0x10 cmp=com.app/.PayReceiver }", "", false);
        start(config("1.0"));
        JSONObject crash = new JSONObject(onlyCrashRequest().get("crash"));
        Assert.assertEquals("Broadcast of Intent { act=android.intent.action.VIEW flg=0x10 cmp=com.app/.PayReceiver }\n", crash.getString("_logs"));
    }

    /**
     * An instance that is halted before its background work ran writes nothing into the storage it erased.
     */
    @Test
    public void haltedInstanceStoresNothing() throws Exception {
        CountDownLatch halted = new CountDownLatch(1);
        Utils.runInBackground((Callable<Boolean>) () -> halted.await(10, TimeUnit.SECONDS));
        countly = new Countly();
        countly.init(config("1.0"));
        countly.halt();
        halted.countDown();
        waitForBackgroundWork();
        Assert.assertEquals(0, TestUtils.getCountlyStore().getAnrHandledUntilMs());
    }

    /**
     * With all threads recorded, the other threads follow the main one, each with the ID locks name and without the threads
     * that have no Java frames.
     */
    @Test
    public void otherThreadsFollowWhenAllThreadsAreRecorded() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        CountlyConfig config = config("1.0");
        config.crashes.enableRecordAllThreadsWithCrash();
        start(config);

        JSONObject crash = new JSONObject(onlyCrashRequest().get("crash"));
        Assert.assertEquals(MAIN_STACK + "\n\nThread sync (12)\n\tat java.lang.Thread.sleep(Native method)\n\tat com.app.Sync.run(Sync.java:17)", crash.getString("_error"));
    }

    /**
     * The internal limits for threads hold for the other threads, and not for the main thread, as in a crash report.
     */
    @Test
    public void otherThreadsKeepTheInternalLimits() {
        ConfigSdkInternalLimits limits = new ConfigSdkInternalLimits();
        limits.maxStackTraceThreadCount = 1;
        limits.maxStackTraceLinesPerThread = 1;
        String trace = "\"main\" prio=5 tid=1 Native\n  at a.A.one(A.java:1)\n  at a.A.two(A.java:2)\n\n"
            + "\"RenderThread\" prio=7 (not attached)\n  native: #00 pc 0001  /system/lib64/libc.so (epoll_pwait+8)\n\n"
            + "\"main\" prio=5 tid=2 Waiting\n  at b.B.one(B.java:1)\n  at b.B.two(B.java:2)\n\n"
            + "\"third\" prio=5 tid=3 Waiting\n  at c.C.one(C.java:1)\n";

        AnrTrace parsed = new AnrTrace(new ExitRecord(1, false, false, "", trace));
        Assert.assertEquals("Application Not Responding (ANR)\n\tat a.A.one(A.java:1)\n\tat a.A.two(A.java:2)\n\nThread main (2)\n\tat b.B.one(B.java:1)", parsed.stackTrace(true, limits));
        Assert.assertEquals(Collections.singletonList("main thread: Native"), parsed.notes());
    }

    /**
     * The title names the screen, service or receiver that hung, as Android writes it for each kind of ANR. The server groups
     * by the title, and a minified app has no other name that stays the same from build to build.
     */
    @Test
    public void titleNamesWhatHung() {
        Map<String, String> titles = new LinkedHashMap<>();
        titles.put("Input dispatching timed out (4f2 com.app/com.app.ui.CartActivity (server) is not responding. Waited 5002ms for MotionEvent)", " in CartActivity");
        titles.put("user request after error: Input dispatching timed out (com.app/.CartActivity, Waiting to send key event)", " in CartActivity");
        titles.put("executing service com.app/.sync.SyncService", " in SyncService");
        titles.put("Broadcast of Intent { act=android.intent.action.BOOT_COMPLETED flg=0x10 cmp=com.app/.Receivers$Boot (has extras) }", " in Receivers$Boot");
        titles.put("Broadcast of Intent { act=android.intent.action.VIEW dat=https://shop.example/pay typ=image/png cmp=com.app/.PayReceiver }", " in PayReceiver");
        titles.put("Broadcast of Intent { act=android.intent.action.VIEW dat=https://shop.example/pay typ=image/png }", "");
        titles.put("Input dispatching timed out (window N/A)", "");
        titles.put("Input dispatching timed out (Application does not have a focused window)", "");
        titles.put("", "");
        for (Map.Entry<String, String> title : titles.entrySet()) {
            AnrTrace trace = new AnrTrace(new ExitRecord(1, false, false, title.getKey(), ""));
            Assert.assertEquals("Application Not Responding (ANR)" + title.getValue(), trace.stackTrace(false, new ConfigSdkInternalLimits()));
        }
    }

    /**
     * Android is asked for real: this process did not freeze, so there is no record, whatever else Android knows about it.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    public void androidHasNoRecordOfAProcessThatDidNotFreeze() {
        Assert.assertEquals(Collections.emptyList(), new AndroidExitRecords(TestUtils.getContext(), new ModuleLog()).getRecordsAfter(ExitRecord.Reason.ANR, 0, 3));
    }

    /**
     * A record without a trace, or with one that has no main thread, still says that the app froze.
     */
    @Test
    public void freezeWithoutATraceIsReported() throws Exception {
        start(config("1.0"));
        android.freeze("", "", false);
        android.freeze(REASON, "----- pid 1 -----\n\"other\" prio=5 tid=2 Runnable\n  at com.app.Other.run(Other.java:1)\n", false);
        start(config("1.0"));

        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(2, requests.size());
        JSONObject withoutTrace = new JSONObject(requests.get(0).get("crash"));
        Assert.assertEquals("Application Not Responding (ANR)", withoutTrace.getString("_error"));
        Assert.assertFalse(withoutTrace.has("_logs"));
        JSONObject withoutMainThread = new JSONObject(requests.get(1).get("crash"));
        Assert.assertEquals("Application Not Responding (ANR) in CartActivity", withoutMainThread.getString("_error"));
        Assert.assertEquals(REASON + "\n", withoutMainThread.getString("_logs"));
    }

    /**
     * The breadcrumbs of the new run stay for a crash of the new run, a freeze of the earlier run neither sends nor clears them.
     */
    @Test
    public void breadcrumbsOfTheNewRunAreNotTouched() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        android.holdBack = new CountDownLatch(1);
        countly.stop();
        countly = new Countly();
        countly.init(config("1.0"));
        countly.crashes().addCrashBreadcrumb("in the new run");
        android.holdBack.countDown();
        waitForBackgroundWork();
        countly.crashes().recordHandledException(new IllegalStateException("new run"));

        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(2, requests.size());
        Assert.assertFalse(new JSONObject(requests.get(0).get("crash")).getString("_logs").contains("in the new run"));
        Assert.assertEquals("in the new run\n", new JSONObject(requests.get(1).get("crash")).getString("_logs"));
    }

    /**
     * "NaN" deep in the crash segmentation of the config is left out of the report, and the report is sent.
     */
    @Test
    public void numberThatIsNotFiniteInTheSegmentationDoesNotLoseTheReport() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", 7);
        item.put("price", Double.NaN);
        CountlyConfig config = config("1.0");
        config.crashes.setCustomCrashSegmentation(Collections.<String, Object>singletonMap("cart", Collections.singletonList(item)));
        start(config);

        JSONObject crash = new JSONObject(onlyCrashRequest().get("crash"));
        Assert.assertEquals("[{\"id\":7}]", crash.getJSONObject("_custom").getJSONArray("cart").toString());
    }

    /**
     * The records belong to the whole process, so only the default instance reports them.
     */
    @Test
    public void namedInstanceDoesNotReport() throws Exception {
        Countly named = Countly.instance("anr");
        try {
            named.init(config("1.0"));
            waitForBackgroundWork();
            Assert.assertEquals(Collections.emptyList(), android.askedAfter);
        } finally {
            named.halt();
            Countly.removeInstance("anr");
        }
    }

    /**
     * After the clock of the device was set back, the time stored before lies in the future. Records are then read from now on
     * again instead of never.
     */
    @Test
    public void clockSetBackStartsAgainFromNow() throws Exception {
        long inTheFuture = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
        start(config("1.0"));
        Utils.runInBackground(() -> TestUtils.getCountlyStore().setAnrState(inTheFuture, "1.0"));
        waitForBackgroundWork();
        start(config("1.0"));
        Assert.assertTrue(TestUtils.getCountlyStore().getAnrHandledUntilMs() < inTheFuture);

        android.freeze(REASON, TRACE, false);
        start(config("1.0"));
        Assert.assertEquals(1, crashRequests().size());
    }

    /**
     * A failure while the records are read is not a failure of the app or of the SDK.
     */
    @Test
    public void failureOfAndroidIsHarmless() throws Exception {
        start(config("1.0"));
        android.failure = new SecurityException("not allowed");
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());
        countly.events().recordEvent("still works");
        Assert.assertEquals(1, countly.countlyStore.getEventQueueSize());
    }

    /**
     * When the report of one freeze fails, here in the crash filter of the app, the same start still reports the others, each
     * with the version that froze, and no later start sends any of them again.
     */
    @Test
    public void failedReportNeitherRepeatsNorBlocksTheOthers() throws Exception {
        start(config("1.0"));
        long first = android.freezeBeforeUpdate("first", TRACE);
        android.freezeBeforeUpdate("fails", TRACE);
        long last = android.freezeBeforeUpdate("last", TRACE);
        for (int i = 0; i < 3; i++) {
            CountlyConfig config = config("2.0");
            config.crashes.setGlobalCrashFilterCallback(crash -> {
                if (crash.getBreadcrumbs().contains("fails")) {
                    throw new IllegalStateException("filter of the app");
                }
                return false;
            });
            start(config);
            Assert.assertEquals("start " + i, Arrays.asList(String.valueOf(first), String.valueOf(last)), timesOfFreezes());
        }
        Assert.assertEquals(Arrays.asList("1.0", "1.0"), versionsOfFreezes());
    }

    /**
     * Up to when the freezes are handled is stored once the report is in the queue, and is on the disk right away. An app that
     * ends at any moment neither loses the report nor sends it at every start.
     */
    @Test
    public void handledTimeIsOnTheDiskRightAfterTheReport() throws Exception {
        start(config("1.0"));
        long frozeAt = android.freeze(REASON, TRACE, false);
        List<Integer> reportsBefore = new ArrayList<>();
        List<String> onDisk = new ArrayList<>();
        CountlyConfig config = config("1.0");
        config.setCountlyStore(new CountlyStore(TestUtils.getContext(), new ModuleLog(), false) {
            @Override
            public void setAnrState(long handledUntilMs, @NonNull String appVersions) {
                int reports = crashRequests().size();
                super.setAnrState(handledUntilMs, appVersions);
                if (handledUntilMs == frozeAt) {
                    reportsBefore.add(reports);
                    try {
                        onDisk.add(storedOnDisk());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        });
        start(config);
        Assert.assertEquals(Collections.singletonList(1), reportsBefore);
        Assert.assertTrue(onDisk.get(0), onDisk.get(0).contains("\"" + frozeAt + "\""));
    }

    /**
     * When the queue fails to take the report, as when the SDK is stopped at that moment, the next start sends it.
     */
    @Test
    public void freezeTheQueueFailedToTakeIsReportedAtTheNextStart() throws Exception {
        start(config("1.0"));
        long frozeAt = android.freeze(REASON, TRACE, false);
        CountlyConfig config = config("1.0");
        config.setCountlyStore(new CountlyStore(TestUtils.getContext(), new ModuleLog(), false) {
            @Override
            public synchronized void addRequest(@NonNull String requestStr, boolean writeInSync) {
                if (requestStr.contains("&crash=")) {
                    throw new IllegalStateException("stopped");
                }
                super.addRequest(requestStr, writeInSync);
            }
        });
        start(config);
        Assert.assertEquals(0, crashRequests().size());

        start(config("1.0"));
        Assert.assertEquals(Collections.singletonList(String.valueOf(frozeAt)), timesOfFreezes());
    }

    /**
     * A start reports every freeze that waits, the oldest first, also when there are more than are read at once.
     */
    @Test
    public void allWaitingFreezesAreReportedAtOnce() throws Exception {
        start(config("1.0"));
        List<String> frozeAt = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            frozeAt.add(String.valueOf(android.freeze(REASON, TRACE, false)));
        }
        start(config("1.0"));
        Assert.assertEquals(frozeAt, timesOfFreezes());
        start(config("1.0"));
        Assert.assertEquals(frozeAt, timesOfFreezes());
    }

    /**
     * A report is written to the disk before its freeze counts as handled, also when the crash filter made it a nonfatal one.
     */
    @Test
    public void nonfatalReportIsWrittenRightAway() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        List<Boolean> inSync = new ArrayList<>();
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            crash.setFatal(false);
            return false;
        });
        config.setCountlyStore(new CountlyStore(TestUtils.getContext(), new ModuleLog(), false) {
            @Override
            public synchronized void addRequest(@NonNull String requestStr, boolean writeInSync) {
                if (requestStr.contains("&crash=")) {
                    inSync.add(writeInSync);
                }
                super.addRequest(requestStr, writeInSync);
            }
        });
        start(config);
        Assert.assertEquals(Collections.singletonList(true), inSync);
    }

    /**
     * A start without a new freeze and without an update leaves the storage as it is.
     */
    @Test
    public void startWithoutNewsStoresNothing() throws Exception {
        start(config("1.0"));
        String versions = TestUtils.getCountlyStore().getAnrAppVersion();
        long handledUntilMs = TestUtils.getCountlyStore().getAnrHandledUntilMs();
        start(config("1.0"));
        Assert.assertEquals(versions, TestUtils.getCountlyStore().getAnrAppVersion());
        Assert.assertEquals(handledUntilMs, TestUtils.getCountlyStore().getAnrHandledUntilMs());
    }

    /**
     * The history of the versions keeps the last ten, however often the app is updated.
     */
    @Test
    public void historyKeepsTheLastVersions() {
        AppVersionHistory history = new AppVersionHistory("");
        for (int i = 1; i <= 30; i++) {
            history = new AppVersionHistory(history.add(i * 100, "v" + i).toString());
        }
        Assert.assertEquals("v21", history.versionAt(0));
        Assert.assertEquals("v21", history.versionAt(2199));
        Assert.assertEquals("v22", history.versionAt(2200));
        Assert.assertEquals("v30", history.versionAt(9999));
    }

    /**
     * Another user right after init does not get the freeze of the one before, also when reading the records takes time.
     */
    @Test
    public void freezeIsFiledUnderTheUserWhoHadIt() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(config("1.0"), () -> countly.deviceId().changeWithoutMerge("second"));
        Assert.assertEquals("first", onlyCrashRequest().get("device_id"));
    }

    /**
     * After a merge right after init the freeze goes to the merged user, as the old device ID no longer has one.
     */
    @Test
    public void freezeFollowsAMerge() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(config("1.0"), () -> countly.deviceId().changeWithMerge("second"));
        Assert.assertEquals("second", onlyCrashRequest().get("device_id"));
    }

    /**
     * When the consent is given and another user follows and accepts too, all right after init, the freeze stays with its user.
     */
    @Test
    public void freezeStaysWithItsUserWhenTheNextOneAcceptsToo() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(undecidedConfig("1.0"), () -> {
            countly.consent().giveConsentAll();
            countly.deviceId().changeWithoutMerge("second");
            countly.consent().giveConsentAll();
        });
        Assert.assertEquals("first", onlyCrashRequest().get("device_id"));
    }

    /**
     * A freeze from while the clock was ahead is not reported at every other start, and does not hide the ones after it.
     */
    @Test
    public void freezeInTheFutureWaitsForTheClock() throws Exception {
        start(config("1.0"));
        List<String> frozeAt = new ArrayList<>();
        ExitRecord future = new ExitRecord(System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1), false, false, REASON, TRACE);
        for (int i = 0; i < 3; i++) {
            android.records.remove(future);
            frozeAt.add(String.valueOf(android.freeze(REASON, TRACE, false)));
            android.records.add(future);
            start(config("1.0"));
        }
        Assert.assertEquals(frozeAt, timesOfFreezes());
    }

    /**
     * Once the clock reached the time of a freeze from while it was ahead, the freeze is reported.
     */
    @Test
    public void freezeInTheFutureIsReportedOnceTheClockIsThere() throws Exception {
        start(config("1.0"));
        long future = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        android.records.add(new ExitRecord(future, false, false, REASON, TRACE));
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());

        Thread.sleep(Math.max(0, future - System.currentTimeMillis()) + 10);
        start(config("1.0"));
        Assert.assertEquals(Collections.singletonList(String.valueOf(future)), timesOfFreezes());
    }

    /**
     * The user who gets a real device ID right after init, accepts and is followed by another one keeps the freeze.
     */
    @Test
    public void freezeStaysWithTheUserWhoFollowedTheTemporaryId() throws Exception {
        start(config("1.0").setDeviceId(null).enableTemporaryDeviceIdMode());
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(undecidedConfig("1.0").setDeviceId(null).enableTemporaryDeviceIdMode(), () -> {
            countly.deviceId().setID("first");
            countly.consent().giveConsentAll();
            countly.deviceId().changeWithoutMerge("second");
            countly.consent().giveConsentAll();
        });
        Assert.assertEquals("first", onlyCrashRequest().get("device_id"));
    }

    /**
     * A merge at the moment a freeze is queued goes behind it: a report under the old device ID after the merge would bring the
     * old user back.
     */
    @Test
    public void mergeWaitsForTheReportThatIsBeingQueued() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        List<Thread> merging = Collections.synchronizedList(new ArrayList<>());
        CountlyConfig config = config("1.0");
        config.setLogListener((message, level) -> {
            if (message.contains("[Connection Queue] sendCrashReport") && merging.isEmpty()) {
                Thread merge = new Thread(() -> countly.deviceId().changeWithMerge("second"));
                merging.add(merge);
                merge.start();
                try {
                    //ends early when nothing keeps the device ID from being changed now
                    merge.join(TimeUnit.SECONDS.toMillis(2));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        start(config);
        Assert.assertEquals(1, merging.size());
        merging.get(0).join(TimeUnit.SECONDS.toMillis(10));

        List<String> order = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request.containsKey("crash")) {
                order.add("freeze of " + request.get("device_id"));
            } else if (request.containsKey("old_device_id")) {
                order.add("merge of " + request.get("old_device_id"));
            }
        }
        Assert.assertEquals(Arrays.asList("freeze of first", "merge of first"), order);
    }

    /**
     * A crash filter that fails as the SDK was stopped meanwhile does not cost the report, the next start sends it.
     */
    @Test
    public void freezeIsKeptWhenTheFilterFailsAsTheSdkWasStopped() throws Exception {
        start(config("1.0"));
        long frozeAt = android.freeze(REASON, TRACE, false);
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            countly.stop();
            throw new IllegalStateException("the SDK is stopped");
        });
        start(config);
        Assert.assertEquals(0, crashRequests().size());

        start(config("1.0"));
        Assert.assertEquals(Collections.singletonList(String.valueOf(frozeAt)), timesOfFreezes());
    }

    /**
     * Android gives the newest record first. The SDK reads the oldest ones first, so that no later read skips one.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    public void oldestRecordsAreReadFirst() {
        Assert.assertEquals(Arrays.asList(1, 2, 3), AndroidExitRecords.oldestFirst(Arrays.asList(5, 4, 3, 2, 1), 3));
        Assert.assertEquals(Arrays.asList(4, 5), AndroidExitRecords.oldestFirst(Arrays.asList(5, 4), 3));
        Assert.assertEquals(Collections.emptyList(), AndroidExitRecords.oldestFirst(new ArrayList<Integer>(), 3));
    }

    /**
     * The merge of a later user does not take over the freeze of the user before.
     */
    @Test
    public void freezeStaysWithItsUserWhenALaterOneIsMerged() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(config("1.0"), () -> {
            countly.deviceId().changeWithoutMerge("second");
            countly.deviceId().changeWithMerge("third");
        });
        Assert.assertEquals("first", onlyCrashRequest().get("device_id"));
    }

    /**
     * After a merge the freeze stays with the merged user when another one follows.
     */
    @Test
    public void freezeStaysWithTheMergedUserWhenAnotherFollows() throws Exception {
        start(config("1.0").setDeviceId("first"));
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(config("1.0"), () -> {
            countly.deviceId().changeWithMerge("member");
            countly.deviceId().changeWithoutMerge("other");
        });
        Assert.assertEquals("member", onlyCrashRequest().get("device_id"));
    }

    /**
     * When the temporary device ID ends right after init, the freeze is not left behind under it.
     */
    @Test
    public void freezeIsNotFiledUnderATemporaryIdThatEnded() throws Exception {
        start(config("1.0").setDeviceId(null).enableTemporaryDeviceIdMode());
        android.freeze(REASON, TRACE, false);
        startAndMeanwhile(config("1.0").setDeviceId(null).enableTemporaryDeviceIdMode(), () -> countly.deviceId().changeWithoutMerge("real"));
        Assert.assertEquals("real", onlyCrashRequest().get("device_id"));
    }

    /**
     * A version of the app without the option forgets the state, so a later one with it does not report the freezes in between.
     */
    @Test
    public void freezesWhileTheOptionWasOffAreNotReported() throws Exception {
        start(config("1.0"));
        CountlyConfig withoutTheOption = TestUtils.createBaseConfig();
        withoutTheOption.crashes.exitRecordProvider = android;
        start(withoutTheOption);
        android.freezeBeforeUpdate(REASON, TRACE);
        start(config("3.0"));
        Assert.assertEquals(0, crashRequests().size());

        android.freeze(REASON, TRACE, false);
        start(config("3.0"));
        Assert.assertEquals("3.0", new JSONObject(onlyCrashRequest().get("crash")).getString("_app_version"));
    }

    /**
     * While the user is undecided about the consent the freeze waits, also when the app ends before the decision.
     */
    @Test
    public void freezeWaitsForTheConsentDecision() throws Exception {
        start(config("1.0"));
        long frozeAt = android.freezeBeforeUpdate(REASON, TRACE);
        start(undecidedConfig("2.0"));
        start(undecidedConfig("2.0"));
        Assert.assertEquals(0, crashRequests().size());
        Assert.assertEquals("Android is asked once the user decided", Collections.emptyList(), android.askedAfter);

        countly.consent().giveConsentAll();
        waitForBackgroundWork();
        Map<String, String> request = onlyCrashRequest();
        Assert.assertEquals(String.valueOf(frozeAt), request.get("timestamp"));
        Assert.assertEquals("1.0", new JSONObject(request.get("crash")).getString("_app_version"));

        start(config("2.0"));
        Assert.assertEquals(1, crashRequests().size());
    }

    /**
     * When the user refuses the consent, the freeze that waited is dropped, also for a later start with consent.
     */
    @Test
    public void freezeIsDroppedWhenTheUserRefuses() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        start(undecidedConfig("1.0"));
        countly.consent().removeConsentAll();
        waitForBackgroundWork();
        start(config("1.0"));
        Assert.assertEquals(0, crashRequests().size());
    }

    /**
     * Starts with an undecided user count as starts with the option: a freeze in the first of them is reported with the
     * decision, with the version that froze.
     */
    @Test
    public void freezeBeforeTheFirstConsentDecisionIsReported() throws Exception {
        start(undecidedConfig("1.0"));
        start(undecidedConfig("2.0"));
        android.freezeBeforeUpdate(REASON, TRACE);
        start(undecidedConfig("3.0"));
        countly.consent().giveConsentAll();
        waitForBackgroundWork();
        Assert.assertEquals("2.0", new JSONObject(onlyCrashRequest().get("crash")).getString("_app_version"));
    }

    /**
     * Freezes of two versions that wait for the consent decision are each reported with the version that froze.
     */
    @Test
    public void freezesWaitingAcrossUpdatesKeepTheirVersions() throws Exception {
        start(config("1.0"));
        android.freezeBeforeUpdate("first", TRACE);
        start(undecidedConfig("2.0"));
        start(undecidedConfig("2.0"));
        android.freezeBeforeUpdate("second", TRACE);
        start(undecidedConfig("3.0"));
        android.freeze("third", TRACE, false);
        start(undecidedConfig("3.0"));
        countly.consent().giveConsentAll();
        waitForBackgroundWork();

        Assert.assertEquals(Arrays.asList("1.0", "2.0", "3.0"), versionsOfFreezes());
    }

    /**
     * When the app stops the SDK while a freeze is being reported, the next start reports it, and those after it, once.
     */
    @Test
    public void freezeIsReportedAfterTheSdkWasStoppedDuringTheReport() throws Exception {
        start(config("1.0"));
        long first = android.freeze(REASON, TRACE, false);
        long second = android.freeze(REASON, TRACE, false);
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            countly.stop();
            return false;
        });
        start(config);
        Assert.assertEquals(0, crashRequests().size());

        start(config("1.0"));
        start(config("1.0"));
        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(2, requests.size());
        Assert.assertEquals(String.valueOf(first), requests.get(0).get("timestamp"));
        Assert.assertEquals(String.valueOf(second), requests.get(1).get("timestamp"));
    }

    /**
     * A version that was stopped while it reported an earlier freeze is known all the same, so its own freeze is not reported as
     * one of the version before.
     */
    @Test
    public void freezeOfARunThatWasStoppedDuringAReportKeepsItsVersion() throws Exception {
        start(config("1.0"));
        android.freezeBeforeUpdate("first", TRACE);
        CountlyConfig stopped = config("2.0");
        stopped.crashes.setGlobalCrashFilterCallback(crash -> {
            countly.stop();
            return false;
        });
        start(stopped);
        android.freezeBeforeUpdate("second", TRACE);
        start(config("3.0"));
        Assert.assertEquals(Arrays.asList("1.0", "2.0"), versionsOfFreezes());
    }

    /**
     * Once the app stopped the SDK its crash filter is not called for the freezes that are left, the next start reports them.
     */
    @Test
    public void crashFilterIsNotCalledAfterTheSdkWasStopped() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        long second = android.freeze(REASON, TRACE, false);
        List<CrashData> filtered = new ArrayList<>();
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            filtered.add(crash);
            countly.stop();
            return true;
        });
        start(config);
        Assert.assertEquals(1, filtered.size());

        start(config("1.0"));
        Assert.assertEquals(Collections.singletonList(String.valueOf(second)), timesOfFreezes());
    }

    /**
     * Every process of the app has its own file about its earlier runs, and halt() erases all of them.
     */
    @Test
    public void haltErasesWhatIsKnownAboutEveryProcess() throws Exception {
        start(config("1.0"));
        SharedPreferences ofAnotherProcess = TestUtils.getContext().getSharedPreferences("COUNTLY_EXITS_another_1", Context.MODE_PRIVATE);
        ofAnotherProcess.edit().putLong("ANR_HANDLED_UNTIL", 1).commit();
        Assert.assertTrue(storedOnDisk().contains("COUNTLY_EXITS_another_1"));
        countly.halt();
        waitForBackgroundWork();
        Assert.assertFalse(storedOnDisk().contains("COUNTLY_EXITS_another_1"));
        Assert.assertEquals(0, TestUtils.getCountlyStore().getAnrHandledUntilMs());
    }

    /**
     * When the app erases the SDK on another thread at the moment the background work stores its state, nothing is left of it.
     */
    @Test
    public void nothingIsLeftWhenTheSdkIsErasedWhileItStores() throws Exception {
        List<Thread> halting = Collections.synchronizedList(new ArrayList<>());
        CountlyConfig config = config("1.0");
        config.setCountlyStore(new CountlyStore(TestUtils.getContext(), new ModuleLog(), false) {
            @Override
            public void setAnrState(long handledUntilMs, @NonNull String appVersions) {
                Thread halt = new Thread(() -> countly.halt());
                halting.add(halt);
                halt.start();
                try {
                    //ends early when nothing keeps the storage from being erased now
                    halt.join(TimeUnit.SECONDS.toMillis(2));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                super.setAnrState(handledUntilMs, appVersions);
            }
        });
        start(config);
        Assert.assertEquals(1, halting.size());
        halting.get(0).join(TimeUnit.SECONDS.toMillis(10));
        Assert.assertEquals(0, TestUtils.getCountlyStore().getAnrHandledUntilMs());
    }

    /**
     * When the app erases the SDK while a freeze is being reported, nothing about it is stored again.
     */
    @Test
    public void nothingIsStoredAfterTheSdkWasErasedDuringTheReport() throws Exception {
        start(config("1.0"));
        android.freeze(REASON, TRACE, false);
        CountlyConfig config = config("1.0");
        config.crashes.setGlobalCrashFilterCallback(crash -> {
            countly.halt();
            return false;
        });
        start(config);
        Assert.assertEquals(0, crashRequests().size());
        Assert.assertEquals(0, TestUtils.getCountlyStore().getAnrHandledUntilMs());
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

    /**
     * Starts the SDK as {@link #start(CountlyConfig)} does, and does something before Android gives its records.
     */
    private void startAndMeanwhile(@NonNull CountlyConfig config, @NonNull Runnable meanwhile) throws Exception {
        android.holdBack = new CountDownLatch(1);
        countly.stop();
        countly = new Countly();
        countly.init(config);
        meanwhile.run();
        android.holdBack.countDown();
        waitForBackgroundWork();
    }

    private CountlyConfig config(@NonNull String appVersion) {
        CountlyConfig config = TestUtils.createBaseConfig().setMetricOverride(Collections.singletonMap("_app_version", appVersion));
        config.crashes.enableANRReporting();
        config.crashes.exitRecordProvider = android;
        return config;
    }

    /** The config of an app whose user still has to decide about the consent. */
    private CountlyConfig undecidedConfig(@NonNull String appVersion) {
        return config(appVersion).setRequiresConsent(true).enableTempConsentMode();
    }

    private static void waitForBackgroundWork() throws Exception {
        Utils.runInBackground((Callable<Void>) () -> null).get(10, TimeUnit.SECONDS);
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

    private static List<String> timesOfFreezes() {
        List<String> times = new ArrayList<>();
        for (Map<String, String> request : crashRequests()) {
            times.add(request.get("timestamp"));
        }
        return times;
    }

    private static List<String> versionsOfFreezes() throws JSONException {
        List<String> versions = new ArrayList<>();
        for (Map<String, String> request : crashRequests()) {
            versions.add(new JSONObject(request.get("crash")).getString("_app_version"));
        }
        return versions;
    }

    /** What the files about the earlier runs hold on the disk, which is all that is left when the process ends now. */
    private static String storedOnDisk() throws Exception {
        StringBuilder text = new StringBuilder();
        File[] files = new File(TestUtils.getContext().getFilesDir().getParentFile(), "shared_prefs").listFiles((dir, name) -> name.startsWith("COUNTLY_EXITS"));
        for (File file : files == null ? new File[0] : files) {
            try (Scanner scanner = new Scanner(file, "UTF-8").useDelimiter("\\A")) {
                text.append(file.getName()).append(": ").append(scanner.hasNext() ? scanner.next() : "").append('\n');
            }
        }
        return text.toString();
    }

    private static Map<String, String> onlyCrashRequest() throws JSONException {
        List<Map<String, String>> requests = crashRequests();
        Assert.assertEquals(1, requests.size());
        return requests.get(0);
    }

    /** Stands in for the records Android keeps: they stay, and every start can read all of them. */
    private static class RecordsOfAndroid implements ExitRecordProvider {
        final List<ExitRecord> records = new ArrayList<>();
        final List<Long> askedAfter = new ArrayList<>();
        CountDownLatch holdBack = null;
        RuntimeException failure = null;

        /**
         * Adds a record of a run that froze now, in the version of the app that is still installed at the next start.
         *
         * @return when it froze
         */
        long freeze(@NonNull String description, @NonNull String trace, boolean inBackground) throws InterruptedException {
            return add(description, trace, inBackground, false);
        }

        /**
         * Adds a record of a run that froze now, and updates the app after it.
         *
         * @return when it froze
         */
        long freezeBeforeUpdate(@NonNull String description, @NonNull String trace) throws InterruptedException {
            return add(description, trace, false, true);
        }

        private long add(String description, String trace, boolean inBackground, boolean beforeAppUpdate) throws InterruptedException {
            Thread.sleep(2);
            long now = System.currentTimeMillis();
            Thread.sleep(2);
            records.add(new ExitRecord(now, inBackground, beforeAppUpdate, description, trace));
            return now;
        }

        @Override
        public @NonNull List<ExitRecord> getRecordsAfter(@NonNull ExitRecord.Reason reason, long timestampMs, int limit) {
            Assert.assertEquals(ExitRecord.Reason.ANR, reason);
            askedAfter.add(timestampMs);
            if (failure != null) {
                throw failure;
            }
            if (holdBack != null) {
                try {
                    Assert.assertTrue(holdBack.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            List<ExitRecord> newer = new ArrayList<>();
            for (ExitRecord record : records) {
                if (record.timestampMs > timestampMs) {
                    newer.add(record);
                }
            }
            return newer.subList(0, Math.min(limit, newer.size()));
        }
    }
}
