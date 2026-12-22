package ly.count.android.sdk;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.os.Bundle;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.messaging.CountlyPush;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The raw attribution signals: install referrer, deep links and build channel, sent as
 * attribution={"type":..,"value":..} on /i, and the deep link callback.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleAttributionSignalsTests {
    static final String RAW_REFERRER = "utm_source=google&utm_medium=cpc&utm_campaign=spring&cly_clk=c1a2b3&dl=%2Fproduct%2F42";
    static final String APP_ID = "5f2a0c3b9d1e4a6b7c8d9e0f";
    static final String SMART_LINK = "https://links.example.com/at/" + APP_ID + "/spring24";

    final CountlyLifecycleDispatcher dispatcher = CountlyLifecycleDispatcher.getInstance();
    CountlyStore countlyStore;
    List<String> received;

    /**
     * Stands in for the Play Install Referrer library.
     */
    static class FakeReader extends InstallReferrerReader {
        boolean available = true;
        //false for a store that connects and then says nothing
        boolean answers = true;
        int status = STATUS_OK;
        String referrer = RAW_REFERRER;
        int reads = 0;
        Callback lastCallback;

        @Override boolean isAvailable() {
            return available;
        }

        @Override void read(@NonNull Context context, @NonNull Callback callback) {
            reads++;
            lastCallback = callback;
            if (answers) {
                callback.onResult(status, referrer);
            }
        }
    }

    /**
     * Starts every test from empty storage
     */
    @Before
    public void setUp() {
        countlyStore = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        countlyStore.clear();
        received = new CopyOnWriteArrayList<>();
    }

    /**
     * A config with a fake Play reader that records the deep link callback, see {@link #callbacks()}
     *
     * @param rqp a mocked request queue, null for the real one
     * @param reader the Play reader
     */
    CountlyConfig config(RequestQueueProvider rqp, InstallReferrerReader reader) {
        CountlyConfig cc = TestUtils.createAttributionCountlyConfig(false, null, null, rqp, null, null, null);
        cc.installReferrerReader = reader;
        cc.setDeepLinkCallback((type, path, url) -> received.add(type + "|" + path + "|" + url));
        return cc;
    }

    /**
     * What the deep link callback was called with so far. It is posted to the main thread, so that has to run it first.
     */
    List<String> callbacks() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
        });
        return received;
    }

    /**
     * The same config with consent required
     *
     * @param consent the consents given at init
     */
    CountlyConfig consentConfig(RequestQueueProvider rqp, InstallReferrerReader reader, String[] consent) {
        CountlyConfig cc = config(rqp, reader);
        cc.setRequiresConsent(true).setConsentEnabled(consent);
        return cc;
    }

    /**
     * The attribution params of every request in the real queue, as parsed JSON.
     */
    List<JSONObject> queuedSignals() throws Exception {
        List<JSONObject> signals = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request != null && request.containsKey("attribution")) {
                signals.add(new JSONObject(request.get("attribution")));
            }
        }
        return signals;
    }

    /**
     * A mocked request queue that queues every signal, as the real one does with consent and tracking on
     */
    static RequestQueueProvider acceptingQueue() {
        RequestQueueProvider rqp = mock(RequestQueueProvider.class);
        when(rqp.sendAttributionSignal(anyString(), anyString())).thenReturn(true);
        when(rqp.sendAttributionSignals(anyString())).thenReturn(true);
        return rqp;
    }

    /**
     * An activity that was started with this intent
     */
    Activity activityWith(Intent intent) {
        Activity activity = mock(Activity.class);
        when(activity.getIntent()).thenReturn(intent);
        return activity;
    }

    /**
     * The intent of a link
     */
    static Intent view(String url) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(url));
    }

    /**
     * Starts the SDK in a new process: the instances and activities of the one before are gone, the storage stays
     */
    Countly start(CountlyConfig cc) {
        dispatcher.resetForTests();
        return new Countly().init(cc);
    }

    /**
     * An activity is created with this intent and shown
     */
    Activity show(Intent intent) {
        Activity activity = activityWith(intent);
        dispatcher.onActivityCreated(activity, null);
        dispatcher.onActivityResumed(activity);
        return activity;
    }

    /**
     * The launcher activity is shown without a link, as when the user taps the app icon.
     */
    Countly launch(Countly countly) {
        show(new Intent(Intent.ACTION_MAIN));
        return countly;
    }

    /**
     * On first launch the raw referrer is sent once, as {"type":"referrer","value":<raw>} in the real request
     * queue; a second launch does not read or send it again.
     */
    @Test
    public void referrer_sentOnceWithRawValue() throws Exception {
        FakeReader reader = new FakeReader();
        start(config(null, reader));

        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(1, signals.size());
        Assert.assertEquals("referrer", signals.get(0).getString("type"));
        Assert.assertEquals(RAW_REFERRER, signals.get(0).getString("value"));
        Assert.assertEquals(2, signals.get(0).length());
        Assert.assertEquals(1, reader.reads);

        //second launch, same storage
        start(config(null, reader));
        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(1, queuedSignals().size());
    }

    /**
     * The referrer's dl is reported once as a deferred deep link on first launch, never on later launches.
     */
    @Test
    public void referrer_deferredDeepLinkCallback() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        launch(start(config(rqp, reader)));

        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));

        launch(start(config(rqp, reader)));
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * The dl of a HUAWEI or a Samsung referrer is a deferred deep link too, whatever Play says: without its library, on a
     * device without the Play Store, and with an organic referrer.
     */
    @Test
    public void referrer_otherStores_deferredDeepLinkCallback() {
        FakeReader missing = new FakeReader();
        missing.available = false;
        FakeReader notSupported = new FakeReader();
        notSupported.status = InstallReferrerReader.STATUS_NOT_SUPPORTED;
        FakeReader organic = new FakeReader();
        organic.referrer = "utm_source=google-play&utm_medium=organic";

        for (String store : new String[] { ModuleAttribution.STORE_HUAWEI, ModuleAttribution.STORE_SAMSUNG }) {
            for (FakeReader play : new FakeReader[] { missing, notSupported, organic }) {
                setUp();
                CountlyConfig cc = config(acceptingQueue(), play);
                if (store.equals(ModuleAttribution.STORE_HUAWEI)) {
                    cc.huaweiReferrerReader = new FakeReader();
                } else {
                    cc.samsungReferrerReader = new FakeReader();
                }
                launch(start(cc));
                Assert.assertEquals(store, Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());

                launch(start(config(acceptingQueue(), play)));
                Assert.assertEquals(store, 1, callbacks().size());
            }
        }
    }

    /**
     * A HUAWEI referrer without a dl leaves the first launch to the Play referrer.
     */
    @Test
    public void referrer_otherStoreWithoutDeepLink_playAnswers() {
        FakeReader huawei = new FakeReader();
        huawei.referrer = "utm_source=huawei";
        CountlyConfig cc = config(acceptingQueue(), new FakeReader());
        cc.huaweiReferrerReader = huawei;
        launch(start(cc));
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * A plain UTM referrer (Google Ads, partners) is sent; with no dl, the first launch reports NONE.
     */
    @Test
    public void referrer_utmOnly_noneCallback() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.referrer = "utm_source=google-play&utm_medium=organic";
        launch(start(config(rqp, reader)));

        verify(rqp, times(1)).sendAttributionSignal("referrer", "utm_source=google-play&utm_medium=organic");
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("NONE|null|null", callbacks().get(0));
    }

    /**
     * Without the installreferrer library in the app (the case in this test APK: the SDK only compiles
     * against it), the default reader reports it unavailable, init runs, nothing is sent and the first
     * launch reports NONE.
     */
    @Test
    public void referrer_libraryAbsent() {
        Assert.assertFalse(new PlayInstallReferrerReader().isAvailable());

        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = launch(start(config(rqp, null)));

        Assert.assertTrue(countly.moduleAttribution.installReferrerReader instanceof PlayInstallReferrerReader);
        verify(rqp, never()).sendAttributionSignal(anyString(), anyString());
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("NONE|null|null", callbacks().get(0));

        //later launches stay quiet
        launch(start(config(rqp, null)));
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * A store that can never answer is not asked again.
     */
    @Test
    public void referrer_notSupported() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.status = InstallReferrerReader.STATUS_NOT_SUPPORTED;
        launch(start(config(rqp, reader)));
        launch(start(config(rqp, reader)));

        Assert.assertEquals(1, reader.reads);
        verify(rqp, never()).sendAttributionSignal(anyString(), anyString());
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("NONE|null|null", callbacks().get(0));
    }

    /**
     * A store that keeps saying "try later" is asked on 3 launches, then no more; the first launch is
     * resolved (NONE) when it gives up.
     */
    @Test
    public void referrer_retryThenGiveUp() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.status = InstallReferrerReader.STATUS_RETRY;

        launch(start(config(rqp, reader)));
        launch(start(config(rqp, reader)));
        Assert.assertEquals(2, reader.reads);
        Assert.assertEquals(0, callbacks().size());

        launch(start(config(rqp, reader)));
        Assert.assertEquals(3, reader.reads);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("NONE|null|null", callbacks().get(0));

        launch(start(config(rqp, reader)));
        Assert.assertEquals(3, reader.reads);
        verify(rqp, never()).sendAttributionSignal(anyString(), anyString());
    }

    /**
     * A retry that later succeeds sends the referrer.
     */
    @Test
    public void referrer_retryThenSuccess() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.status = InstallReferrerReader.STATUS_RETRY;
        start(config(rqp, reader));

        reader.status = InstallReferrerReader.STATUS_OK;
        launch(start(config(rqp, reader)));
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));
    }

    /**
     * A Play reader that connects and then says nothing, with a time limit that is over at once
     */
    static FakeReader silentReader() {
        FakeReader reader = new FakeReader();
        reader.answers = false;
        reader.timeoutMs = 0;
        return reader;
    }

    /**
     * A store that connects and then says nothing is like one that says "try later": asked on 3 launches, and the first launch
     * is resolved (NONE) when it gives up.
     */
    @Test
    public void referrer_neverAnswered_isAskedOnThreeLaunches() {
        FakeReader reader = silentReader();
        for (int launch = 1; launch <= 5; launch++) {
            launch(start(config(acceptingQueue(), reader)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Assert.assertEquals(Math.min(launch, 3), reader.reads);
            Assert.assertEquals(launch < 3 ? Collections.emptyList() : Collections.singletonList("NONE|null|null"), callbacks());
        }
    }

    /**
     * A store library that throws is like a store that says "try later", and the SDK starts.
     */
    @Test
    public void referrer_readingThrows_isAskedOnThreeLaunches() {
        FakeReader reader = new FakeReader() {
            @Override void read(@NonNull Context context, @NonNull Callback callback) {
                reads++;
                throw new IllegalStateException("store library");
            }
        };
        for (int launch = 1; launch <= 5; launch++) {
            Assert.assertTrue(launch(start(config(acceptingQueue(), reader))).isInitialized());
            Assert.assertEquals(Math.min(launch, 3), reader.reads);
        }
        Assert.assertEquals(Collections.singletonList("NONE|null|null"), callbacks());
    }

    /**
     * A store that answers after the time limit while the app still runs: the referrer is sent and routed, and not read again.
     */
    @Test
    public void referrer_answeredLate_isSent() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = silentReader();
        launch(start(config(rqp, reader)));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertEquals(0, callbacks().size());

        reader.lastCallback.onResult(InstallReferrerReader.STATUS_OK, RAW_REFERRER);
        launch(start(config(rqp, reader)));
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * A connection that breaks after the time limit counts the launch once, so the store is still asked on 3 launches.
     */
    @Test
    public void referrer_connectionLostLate_countsOnce() {
        FakeReader reader = silentReader();
        for (int launch = 1; launch <= 5; launch++) {
            launch(start(config(acceptingQueue(), reader)));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            reader.lastCallback.onResult(InstallReferrerReader.STATUS_RETRY, (InstallReferrerReader.Details) null);
            Assert.assertEquals(Math.min(launch, 3), reader.reads);
        }
    }

    /**
     * The consent is removed while the store says nothing: that launch is not counted, and the store is asked again when the
     * consent is given again.
     */
    @Test
    public void referrer_neverAnswered_consentRemoved() {
        FakeReader reader = silentReader();
        reader.timeoutMs = 200;
        String[] attribution = { Countly.CountlyFeatureNames.attribution };
        Countly countly = start(consentConfig(acceptingQueue(), reader, attribution));
        countly.consent().removeConsent(attribution);
        SystemClock.sleep(400);
        Assert.assertEquals("", countlyStore.getAttributionState());

        countly.consent().giveConsent(attribution);
        Assert.assertEquals(2, reader.reads);
    }

    /**
     * recordDeepLink sends the full URL as a deeplink signal (real queue) and reports OPENED with the path
     * after the campaign code.
     */
    @Test
    public void deepLink_recorded_realQueue() throws Exception {
        FakeReader reader = new FakeReader();
        reader.referrer = "";
        Countly countly = start(config(null, reader));
        callbacks().clear();

        String url = SMART_LINK + "/product/42?utm_source=newsletter";
        countly.attribution().recordDeepLink(Uri.parse(url));

        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(1, signals.size());
        Assert.assertEquals("deeplink", signals.get(0).getString("type"));
        Assert.assertEquals(url, signals.get(0).getString("value"));
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/product/42|" + url, callbacks().get(0));
    }

    /**
     * An opened link with a dl parameter routes to dl, also over the path after the campaign code; the full
     * URL is sent unchanged.
     */
    @Test
    public void deepLink_openedWithDl() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.referrer = "";
        Countly countly = start(config(rqp, reader));
        callbacks().clear();

        String url = SMART_LINK + "/ignored?dl=%2Fpromo%2Fspring&utm_source=ig";
        countly.attribution().recordDeepLink(Uri.parse(url));

        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/promo/spring|" + url, callbacks().get(0));
    }

    /**
     * A link in the launch intent goes into the real request queue as the full URL.
     */
    @Test
    public void deepLink_launchIntent_realQueue() throws Exception {
        FakeReader reader = new FakeReader();
        reader.referrer = "";
        Countly countly = start(config(null, reader));

        String url = SMART_LINK + "/product/7?cly_clk=k1&utm_campaign=spring";
        show(view(url));

        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(1, signals.size());
        Assert.assertEquals("deeplink", signals.get(0).getString("type"));
        Assert.assertEquals(url, signals.get(0).getString("value"));
        Assert.assertTrue(callbacks().contains("OPENED|/product/7|" + url));
    }

    /**
     * recordDeepLink sends whatever link the app passes, also one that is not an attribution link.
     */
    @Test
    public void deepLink_manualSendsAnyLink() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));

        countly.attribution().recordDeepLink(Uri.parse("myapp://settings/profile"));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", "myapp://settings/profile");
        Assert.assertTrue(callbacks().contains("OPENED|/profile|myapp://settings/profile"));

        countly.attribution().recordDeepLink(null);
        verify(rqp, times(1)).sendAttributionSignal(eq("deeplink"), anyString());
    }

    /**
     * The deep link callback is the app's code: it runs on the main thread, also when the call that led to it did not, and
     * the SDK holds no lock meanwhile, so another thread the callback waits for can use the SDK.
     */
    @Test
    public void callback_onTheMainThreadWithoutTheLock() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        AtomicReference<Countly> started = new AtomicReference<>();
        CountDownLatch called = new CountDownLatch(1);
        CountlyConfig cc = config(acceptingQueue(), new FakeReader());
        cc.setDeepLinkCallback((type, path, url) -> {
            CountDownLatch recorded = new CountDownLatch(1);
            new Thread(() -> {
                started.get().events().recordEvent("deep_link_opened");
                recorded.countDown();
            }).start();
            boolean finished = false;
            try {
                finished = recorded.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            seen.set("main:" + (Looper.myLooper() == Looper.getMainLooper()) + " lock:" + Thread.holdsLock(started.get()) + " other thread:" + finished);
            called.countDown();
        });
        started.set(start(cc));
        started.get().attribution().recordDeepLink(Uri.parse(SMART_LINK));

        Assert.assertTrue(called.await(10, TimeUnit.SECONDS));
        Assert.assertEquals("main:true lock:false other thread:true", seen.get());
    }

    /**
     * A callback that was not called before the instance is halted is not called after it
     */
    @Test
    public void callback_notCalledAfterHalt() {
        Countly countly = start(config(acceptingQueue(), new FakeReader()));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
            countly.halt();
        });

        Assert.assertEquals(0, callbacks().size());
    }

    /**
     * The launch intent of an activity opened by a smart link is captured once: resuming the same
     * activity (or a recreated one with the same intent) does not record it again. On first launch it
     * replaces the DEFERRED / NONE report.
     */
    @Test
    public void deepLink_launchIntentCapturedOnce() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        String url = SMART_LINK + "/checkout?cly_clk=zz9";
        Intent intent = view(url);

        CountlyConfig cc = config(rqp, reader);
        cc.setInitialActivity(activityWith(intent));
        Countly countly = start(cc);

        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        //the referrer is still sent, but the link that opened the app wins the callback
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/checkout|" + url, callbacks().get(0));

        dispatcher.onActivityResumed(activityWith(intent));
        dispatcher.onActivityResumed(activityWith(intent));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * An activity that only forwards a link finishes in its onCreate and is never shown. Its link is recorded all the
     * same, and the screen it opens does not answer the first launch again.
     */
    @Test
    public void deepLink_forwardingActivity() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        String url = SMART_LINK + "/product/7";
        dispatcher.onActivityCreated(activityWith(view(url)), null);
        show(new Intent());

        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());
    }

    /**
     * The system stops the app in the background and restores its activity later, in a new process and with the link that
     * opened it. That is no new opening: nothing is sent or reported, however late the SDK starts.
     */
    @Test
    public void deepLink_restoredActivity_isNotRecordedAgain() {
        RequestQueueProvider rqp = acceptingQueue();

        Countly early = start(config(rqp, new FakeReader()));
        Activity restored = activityWith(view(SMART_LINK + "/early"));
        dispatcher.onActivityCreated(restored, new Bundle());
        dispatcher.onActivityResumed(restored);
        early.halt();

        restored = activityWith(view(SMART_LINK + "/late"));
        dispatcher.onActivityCreated(restored, new Bundle());
        new Countly().init(config(rqp, new FakeReader()));
        dispatcher.onActivityResumed(restored);

        //some activities hand super.onCreate null, from API 29 the system tells the real state before that
        restored = activityWith(view(SMART_LINK + "/null_state"));
        dispatcher.onActivityPreCreated(restored, new Bundle());
        dispatcher.onActivityCreated(restored, null);
        dispatcher.onActivityResumed(restored);

        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        for (String callback : callbacks()) {
            Assert.assertFalse(callback, callback.startsWith("OPENED"));
        }
    }

    /**
     * An app that was closed and is opened again from the list of recent apps gets the intent of the link that opened it
     * before, with a flag of the system
     */
    @Test
    public void deepLink_openedFromRecents_isNotRecordedAgain() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        show(view(SMART_LINK).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY));

        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * A real activity, opened by a link and rotated before the app starts the SDK, for example after a consent screen. The
     * system hands the new activity a saved state as it does after a restore, but this process was opened by the link.
     */
    @Test
    public void deepLink_rotatedBeforeInit_isRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        String url = SMART_LINK + "/product/7";
        Intent link = view(url).setClass(TestUtils.getContext(), ContentOverlayViewTests.OverlayTestActivity.class);
        try (ActivityScenario<Activity> scenario = ActivityScenario.launch(link)) {
            scenario.recreate();
            Countly countly = new Countly().init(config(rqp, new FakeReader()));
            verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
            Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());

            //neither the running SDK nor its next run in this process records it again
            scenario.recreate();
            countly.halt();
            new Countly().init(config(rqp, new FakeReader()));
            verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        }
    }

    /**
     * The app starts the SDK after its splash or consent screen. The link that opened the app is recorded although the
     * activity that got it is gone by then.
     */
    @Test
    public void deepLink_lateStart_linkOfAClosedActivity_isRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        String url = SMART_LINK + "/product/7";
        dispatcher.resetForTests();
        Activity splash = show(view(url));
        show(new Intent());
        dispatcher.onActivityDestroyed(splash);

        new Countly().init(config(rqp, new FakeReader()));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());

        //the next screens do not bring it back
        show(new Intent());
        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * The same with real activities: the first one opens the next screen and closes before the app starts the SDK
     */
    @Test
    public void deepLink_lateStart_realActivities() {
        RequestQueueProvider rqp = acceptingQueue();
        String url = SMART_LINK + "/product/7";
        Class<? extends Activity> screenClass = ContentOverlayViewTests.OverlayTestActivity.class;
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        dispatcher.resetForTests();
        try (ActivityScenario<Activity> scenario = ActivityScenario.launch(view(url).setClass(TestUtils.getContext(), screenClass))) {
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(screenClass.getName(), null, false);
            scenario.onActivity(activity -> {
                activity.startActivity(new Intent(activity, screenClass));
                activity.finish();
            });
            Activity screen = monitor.waitForActivityWithTimeout(10_000);
            instrumentation.removeMonitor(monitor);
            Assert.assertNotNull("the second screen did not open", screen);
            instrumentation.waitForIdleSync();

            new Countly().init(config(rqp, new FakeReader()));
            instrumentation.runOnMainSync(screen::finish);
            verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
            Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());
        }
    }

    /**
     * The app was opened from its icon and shows a screen it opened by a link of its own when it starts the SDK. That link
     * did not open the app, so the first launch is answered with the referrer.
     */
    @Test
    public void deepLink_lateStart_ownNavigation_isNotRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        dispatcher.resetForTests();
        show(new Intent(Intent.ACTION_MAIN));
        Activity screen = ownActivityWith(view(SMART_LINK));
        dispatcher.onActivityCreated(screen, null);
        dispatcher.onActivityResumed(screen);

        new Countly().init(config(rqp, new FakeReader()));
        dispatcher.onActivityResumed(screen);
        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * The user leaves a consent screen, to read the privacy policy in the browser for example, and accepts after coming back.
     * The link that opened the app is still recorded.
     */
    @Test
    public void deepLink_lateStart_afterTheBackground_isRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        String url = SMART_LINK + "/product/7";
        dispatcher.resetForTests();
        Activity splash = show(view(url));
        Activity consentScreen = activityWith(new Intent());
        dispatcher.onActivityCreated(consentScreen, null);
        dispatcher.onActivityDestroyed(splash);
        dispatcher.onActivityStarted(consentScreen);
        dispatcher.onActivityResumed(consentScreen);
        dispatcher.onActivityPaused(consentScreen);
        dispatcher.onActivityStopped(consentScreen);
        dispatcher.onActivityStarted(consentScreen);
        dispatcher.onActivityResumed(consentScreen);

        new Countly().init(config(rqp, new FakeReader()));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());
    }

    /**
     * A splash screen hands a copy of its intent to the next screen, with everything the browser put into it. That is the
     * same link, not another one from outside.
     */
    @Test
    public void deepLink_handedToTheNextScreen_isRecordedOnce() {
        RequestQueueProvider rqp = acceptingQueue();
        start(config(rqp, new FakeReader()));
        String url = SMART_LINK + "/product/7";
        Activity splash = show(view(url));

        Activity next = activityWith(new Intent(splash.getIntent()));
        when(next.getReferrer()).thenReturn(Uri.parse("https://news.example.com"));
        dispatcher.onActivityCreated(next, null);
        dispatcher.onActivityResumed(next);

        verify(rqp, times(1)).sendAttributionSignal("deeplink", url);
        Assert.assertEquals(Collections.singletonList("OPENED|/product/7|" + url), callbacks());
    }

    /**
     * An activity that the app itself started with this intent
     */
    Activity ownActivityWith(Intent intent) {
        Activity activity = activityWith(intent);
        when(activity.getPackageName()).thenReturn(TestUtils.getContext().getPackageName());
        when(activity.getReferrer()).thenReturn(Uri.parse("android-app://" + TestUtils.getContext().getPackageName()));
        return activity;
    }

    /**
     * An app opens one of its own screens by a link, from the callback for example. While the app is open that is its own
     * navigation: nothing is sent or reported, so a callback that routes with a link does not call itself for ever.
     */
    @Test
    public void deepLink_ownNavigation_isNotRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = launch(start(config(rqp, new FakeReader())));
        callbacks().clear();

        Activity screen = ownActivityWith(view(SMART_LINK));
        dispatcher.onActivityCreated(screen, null);
        dispatcher.onActivityResumed(screen);
        //an activity that is already running gets the link in onNewIntent and sets it
        when(screen.getIntent()).thenReturn(view(SMART_LINK));
        dispatcher.onActivityResumed(screen);

        //later the app is opened again from its icon, with those links still in the activity
        dispatcher.onActivityStarted(screen);
        dispatcher.onActivityStopped(screen);
        dispatcher.onActivityResumed(screen);

        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals(0, callbacks().size());
    }

    /**
     * The same with real activities: Android names this app as the one that started the second one
     */
    @Test
    public void deepLink_ownNavigation_realActivities() {
        RequestQueueProvider rqp = acceptingQueue();
        start(config(rqp, new FakeReader()));
        Class<? extends Activity> screenClass = ContentOverlayViewTests.OverlayTestActivity.class;
        Intent icon = new Intent(Intent.ACTION_MAIN).setClass(TestUtils.getContext(), screenClass);
        try (ActivityScenario<Activity> scenario = ActivityScenario.launch(icon)) {
            Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());

            Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(screenClass.getName(), null, false);
            scenario.onActivity(activity -> activity.startActivity(view(SMART_LINK).setClass(activity, screenClass)));
            Activity screen = monitor.waitForActivityWithTimeout(10_000);
            instrumentation.removeMonitor(monitor);
            Assert.assertNotNull("the screen did not open", screen);
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(screen::finish);

            verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
            Assert.assertEquals(1, callbacks().size());
        }
    }

    /**
     * The launcher activity opens the first screen by a link before it is shown itself, as a splash screen can: the app was
     * opened from its icon, so the first launch is answered as one without a link
     */
    @Test
    public void deepLink_startedByTheLauncherActivity_isNotRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        dispatcher.onActivityCreated(activityWith(new Intent(Intent.ACTION_MAIN)), null);
        Activity screen = ownActivityWith(view(SMART_LINK));
        dispatcher.onActivityCreated(screen, null);
        dispatcher.onActivityResumed(screen);

        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * Links that come from outside are recorded also while the app is open: one another app started, and one of a push the
     * SDK showed, which Android ascribes to this app
     */
    @Test
    public void deepLink_fromOutsideWhileOpen_isRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = launch(start(config(rqp, new FakeReader())));
        callbacks().clear();

        Activity fromBrowser = activityWith(view(SMART_LINK + "/browser"));
        when(fromBrowser.getReferrer()).thenReturn(Uri.parse("android-app://com.android.chrome"));
        dispatcher.onActivityCreated(fromBrowser, null);
        dispatcher.onActivityResumed(fromBrowser);

        Activity fromPush = ownActivityWith(view(SMART_LINK + "/push").putExtra(CountlyPush.EXTRA_ACTION_INDEX, 0));
        dispatcher.onActivityCreated(fromPush, null);
        dispatcher.onActivityResumed(fromPush);

        Assert.assertEquals(Arrays.asList("OPENED|/browser|" + SMART_LINK + "/browser", "OPENED|/push|" + SMART_LINK + "/push"), callbacks());
        verify(rqp, times(2)).sendAttributionSignal(eq("deeplink"), anyString());
    }

    /**
     * The app is in the background. A link opens it, whoever Android names as the starter (a notification or a widget is the
     * app itself), and also when it reaches an activity that is already there through onNewIntent and setIntent.
     */
    @Test
    public void deepLink_fromTheBackground_isRecorded() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        Activity screen = show(new Intent(Intent.ACTION_MAIN));
        dispatcher.onActivityStarted(screen);
        dispatcher.onActivityStopped(screen);
        callbacks().clear();

        Activity fromNotification = ownActivityWith(view(SMART_LINK + "/notification"));
        dispatcher.onActivityCreated(fromNotification, null);
        dispatcher.onActivityStarted(fromNotification);
        dispatcher.onActivityResumed(fromNotification);
        dispatcher.onActivityStopped(fromNotification);

        when(screen.getIntent()).thenReturn(view(SMART_LINK + "/set"));
        dispatcher.onActivityStarted(screen);
        dispatcher.onActivityResumed(screen);

        Assert.assertEquals(Arrays.asList("OPENED|/notification|" + SMART_LINK + "/notification", "OPENED|/set|" + SMART_LINK + "/set"), callbacks());
        verify(rqp, times(2)).sendAttributionSignal(eq("deeplink"), anyString());
    }

    /**
     * An app that reports the links of its activities itself, as it has to in onNewIntent, and keeps the new intent with
     * setIntent: the link is recorded once, in whatever order the SDK and the app come
     */
    @Test
    public void deepLink_reportedByTheAppToo_isRecordedOnce() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));

        //in onCreate, after super.onCreate
        Activity screen = activityWith(view(SMART_LINK + "/after"));
        dispatcher.onActivityCreated(screen, null);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/after"));
        dispatcher.onActivityResumed(screen);

        //in onNewIntent of an activity that is shown
        dispatcher.onActivityPaused(screen);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/new_intent"));
        when(screen.getIntent()).thenReturn(view(SMART_LINK + "/new_intent"));
        dispatcher.onActivityResumed(screen);

        //a push that the SDK showed, in onNewIntent too
        dispatcher.onActivityPaused(screen);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/push"));
        when(screen.getIntent()).thenReturn(view(SMART_LINK + "/push").putExtra(CountlyPush.EXTRA_ACTION_INDEX, 0));
        dispatcher.onActivityResumed(screen);

        //in the screen that comes after the splash screen
        Activity splash = show(view(SMART_LINK + "/splash"));
        dispatcher.onActivityPaused(splash);
        dispatcher.onActivityCreated(activityWith(new Intent()), null);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/splash"));

        List<String> expected = new ArrayList<>();
        for (String path : new String[] { "/after", "/new_intent", "/push", "/splash" }) {
            expected.add("OPENED|" + path + "|" + SMART_LINK + path);
            verify(rqp, times(1)).sendAttributionSignal("deeplink", SMART_LINK + path);
        }
        Assert.assertEquals(expected, callbacks());
    }

    /**
     * A link the SDK reported without sending it, because it names no campaign, is sent when the app reports it
     */
    @Test
    public void deepLink_heldBackAndReportedByTheApp_isSentOnce() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        String own = "https://app.example.com/news/7";
        dispatcher.onActivityCreated(activityWith(view(own)), null);
        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());

        countly.attribution().recordDeepLink(Uri.parse(own));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", own);
        Assert.assertEquals(Collections.singletonList("OPENED|/news/7|" + own), callbacks());
    }

    /**
     * The same link opened again is a new opening, and an app that reports a link twice means two
     */
    @Test
    public void deepLink_openedAgain_isRecordedAgain() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        Activity screen = show(view(SMART_LINK));
        dispatcher.onActivityPaused(screen);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
        verify(rqp, times(2)).sendAttributionSignal("deeplink", SMART_LINK);

        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
        verify(rqp, times(3)).sendAttributionSignal("deeplink", SMART_LINK);

        //a new activity gets it
        dispatcher.onActivityPaused(screen);
        screen = show(view(SMART_LINK));
        verify(rqp, times(4)).sendAttributionSignal("deeplink", SMART_LINK);

        //after the background another screen, for example one of the app's own pushes, reports it
        dispatcher.onActivityStarted(screen);
        dispatcher.onActivityStopped(screen);
        dispatcher.onActivityCreated(activityWith(new Intent()), null);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
        verify(rqp, times(5)).sendAttributionSignal("deeplink", SMART_LINK);
        Assert.assertEquals(5, callbacks().size());
    }

    /**
     * An app's own link opened from the launch intent fires the callback but is not sent: it could carry a
     * one time token. Links with utm_* or cly_clk are sent. Non-link intents are ignored.
     */
    @Test
    public void deepLink_launchIntentFiltering() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.referrer = "";
        Countly countly = start(config(rqp, reader));
        callbacks().clear();

        String own = "https://app.example.com/reset-password?token=secret";
        show(view(own));
        verify(rqp, never()).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals("OPENED|/reset-password|" + own, callbacks().get(0));

        String utm = "https://app.example.com/sale?utm_source=mail&utm_campaign=bf";
        show(view(utm));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", "https://app.example.com/?utm_source=mail&utm_campaign=bf");
        Assert.assertEquals("OPENED|/sale|" + utm, callbacks().get(1));

        show(view("content://media/external/images/1"));
        launch(countly);
        show(null);
        Assert.assertEquals(2, callbacks().size());
        verify(rqp, times(1)).sendAttributionSignal(eq("deeplink"), anyString());
    }

    /**
     * A mail tool adds UTM tags to every link of a mail, a password reset too. The SDK sends of such a link only what names
     * the campaign: the rest can hold a one time token. The app still gets the whole link.
     */
    @Test
    public void deepLink_captured_isSentWithoutTheAppsOwnParts() {
        RequestQueueProvider rqp = acceptingQueue();
        start(config(rqp, null));

        String reset = "https://user:pw@app.example.com:8443/reset/SECRET?token=SECRET&utm_source=mail&utm_campaign=spring%20sale%26more&utm_id=7#access_token=SECRET";
        show(view(reset));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", "https://app.example.com/?utm_source=mail&utm_campaign=spring%20sale%26more&utm_id=7");

        String ownScheme = "myapp://settings/SECRET?gclid=g1&session=SECRET";
        show(view(ownScheme));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", "myapp://settings/?gclid=g1");

        //a smart link is the campaign's own
        String smart = SMART_LINK + "/product/7?color=red&utm_source=ig";
        show(view(smart));
        verify(rqp, times(1)).sendAttributionSignal("deeplink", smart);

        verify(rqp, times(3)).sendAttributionSignal(eq("deeplink"), anyString());
        Assert.assertEquals(Arrays.asList("OPENED|/reset/SECRET|" + reset, "OPENED|/SECRET|" + ownScheme, "OPENED|/product/7|" + smart), callbacks());
    }

    /**
     * The log can be uploaded, so it holds no link that is not sent: neither one the SDK captured, nor one the app reports
     * without the consent
     */
    @Test
    public void deepLink_notSent_isNotInTheLog() {
        List<String> log = new CopyOnWriteArrayList<>();
        CountlyConfig cc = consentConfig(acceptingQueue(), null, new String[] { Countly.CountlyFeatureNames.sessions });
        cc.setLogListener((message, level) -> log.add(message));
        Countly countly = start(cc);

        show(view("https://app.example.com/reset/SECRET?token=SECRET&utm_source=mail#SECRET"));
        countly.attribution().recordDeepLink(Uri.parse("https://app.example.com/sign-in/SECRET"));
        countly.attribution().recordDeepLink(Uri.parse("otpauth:SECRET"));

        Assert.assertEquals(3, callbacks().size());
        Assert.assertTrue(log.toString(), log.toString().contains("https://app.example.com/?utm_source=mail"));
        for (String line : log) {
            Assert.assertFalse(line, line.contains("SECRET"));
        }
    }

    /**
     * Where a link routes to.
     */
    @Test
    public void deepLink_paths() {
        Assert.assertEquals("/product/42", ModuleAttribution.deepLinkPath(Uri.parse("https://h/at/" + APP_ID + "/code1/product/42")));
        Assert.assertNull(ModuleAttribution.deepLinkPath(Uri.parse("https://h/at/" + APP_ID + "/code1")));
        Assert.assertEquals("/promo", ModuleAttribution.deepLinkPath(Uri.parse("https://h/at/" + APP_ID + "/code1/product?dl=%2Fpromo")));
        Assert.assertEquals("/shop/item", ModuleAttribution.deepLinkPath(Uri.parse("https://h/shop/item?x=1")));
        Assert.assertNull(ModuleAttribution.deepLinkPath(Uri.parse("mailto:a@b.c")));

        Assert.assertEquals("/product/42", ModuleAttribution.deepLinkFromReferrer(RAW_REFERRER));
        Assert.assertNull(ModuleAttribution.deepLinkFromReferrer("utm_source=x"));
        Assert.assertNull(ModuleAttribution.deepLinkFromReferrer(""));

        Assert.assertTrue(ModuleAttribution.isAttributionLink(Uri.parse("https://h/at/" + APP_ID + "/code1")));
        for (String name : new String[] { "utm_source", "cly_clk", "cly_id", "countly_cid", "countly_cuid", "gclid", "fbclid", "msclkid", "ttclid", "twclid", "li_fat_id" }) {
            Assert.assertTrue(name, ModuleAttribution.isAttributionLink(Uri.parse("https://h/x?a=1&" + name + "=1")));
        }
        Assert.assertFalse(ModuleAttribution.isAttributionLink(Uri.parse("https://h/attic/x")));
        Assert.assertFalse(ModuleAttribution.isAttributionLink(Uri.parse("https://h/x?dl=%2Fy")));
    }

    /**
     * Anybody can write a link that opens the app, so the path the app routes to is always one of its own: it starts with one
     * slash and never names another site. Of a dl that is a whole address the scheme and the host are left out.
     */
    @Test
    public void deepLink_pathStaysInTheApp() {
        String[][] paths = {
            { "/promo", "/promo" },
            { "/promo?color=red#top", "/promo?color=red#top" },
            { "/item:42", "/item:42" },
            { "promo/summer", "/promo/summer" },
            { "https://shop.example.com/product/42?color=red", "/product/42?color=red" },
            { "myapp://product/42", "/42" },
            { "https://other.example/login", "/login" },
            { "HTTPS://other.example\\login", "/login" },
            { " https://other.example/login", "/login" },
            { "https://other.example//third.example/login", "/third.example/login" },
            { "//other.example/login", "/other.example/login" },
            { "/\\other.example/login", "/other.example/login" },
            { "\\\\other.example/login", "/other.example/login" },
            { "/\t/other.example/login", "/other.example/login" },
            { "@other.example/login", "/@other.example/login" },
            { ".other.example/login", "/.other.example/login" },
            { "javascript:alert(1)", "/javascript:alert(1)" },
        };
        String smartLink = "https://h/at/" + APP_ID + "/code1";
        for (String[] path : paths) {
            String dl = "dl=" + Uri.encode(path[0]);
            Assert.assertEquals(path[0], path[1], ModuleAttribution.deepLinkPath(Uri.parse("https://h/shop?" + dl)));
            Assert.assertEquals(path[0], path[1], ModuleAttribution.deepLinkPath(Uri.parse(smartLink + "?" + dl)));
            Assert.assertEquals(path[0], path[1], ModuleAttribution.deepLinkFromReferrer("utm_source=x&" + dl));
        }

        //an address without a path routes nowhere
        String noPath = "dl=" + Uri.encode("https://other.example");
        Assert.assertEquals("/shop", ModuleAttribution.deepLinkPath(Uri.parse("https://h/shop?" + noPath)));
        Assert.assertNull(ModuleAttribution.deepLinkPath(Uri.parse(smartLink + "?" + noPath)));
        Assert.assertNull(ModuleAttribution.deepLinkFromReferrer("utm_source=x&" + noPath));

        //a path can hide a second slash too
        Assert.assertEquals("/other.example/login", ModuleAttribution.deepLinkPath(Uri.parse("https://h//other.example/login")));
        Assert.assertEquals("/other.example/login", ModuleAttribution.deepLinkPath(Uri.parse("https://h/%2Fother.example/login")));
        Assert.assertEquals("/other.example/login", ModuleAttribution.deepLinkPath(Uri.parse(smartLink + "/%2Fother.example/login")));
    }

    /**
     * A page of any site can live under /at/, the Austrian pages of a shop for example. Without the app id such a link
     * keeps its whole path and is no attribution link, so it is not sent with what it carries.
     */
    @Test
    public void deepLink_withoutAppId_isNoSmartLink() {
        for (String path : new String[] { "/at/de", "/at/de/product/42", "/at/reset-password", "/at/" + APP_ID }) {
            Uri link = Uri.parse("https://shop.example.com" + path + "?token=secret");
            Assert.assertFalse(path, ModuleAttribution.isAttributionLink(link));
            Assert.assertEquals(path, ModuleAttribution.deepLinkPath(link));
        }
    }

    /**
     * The build channel is sent once (real queue), and again only when it changes.
     */
    @Test
    public void channel_sentOnce() throws Exception {
        FakeReader reader = new FakeReader();
        reader.referrer = "";

        start(config(null, reader).setAttributionChannel("huawei_appgallery"));
        start(config(null, reader).setAttributionChannel("huawei_appgallery"));

        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(1, signals.size());
        Assert.assertEquals("channel", signals.get(0).getString("type"));
        Assert.assertEquals("huawei_appgallery", signals.get(0).getString("value"));

        start(config(null, reader).setAttributionChannel("xiaomi"));
        signals = queuedSignals();
        Assert.assertEquals(2, signals.size());
        Assert.assertEquals("xiaomi", signals.get(1).getString("value"));

        //no channel: nothing
        start(config(null, reader));
        Assert.assertEquals(2, queuedSignals().size());
    }

    /**
     * Init in Application.onCreate, before any activity, without the referrer library: the first launch is not
     * reported until the launch activity was looked at, so a launch link gives exactly one OPENED and no NONE.
     */
    @Test
    public void firstLaunch_waitsForLaunchIntent_opened() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, null));
        Assert.assertEquals(0, callbacks().size());

        String url = SMART_LINK + "/checkout?cly_clk=zz9";
        show(view(url));
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/checkout|" + url, callbacks().get(0));

        launch(countly);
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * A referrer that answers before any activity: DEFERRED is reported when the launch activity resumes
     * without a link, and only then.
     */
    @Test
    public void firstLaunch_waitsForLaunchIntent_deferred() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(0, callbacks().size());

        launch(countly);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));
    }

    /**
     * A referrer that answers before any activity, and the app was opened by a link: only OPENED.
     */
    @Test
    public void firstLaunch_deferredThenLaunchLink_onlyOpened() {
        RequestQueueProvider rqp = acceptingQueue();
        Countly countly = start(config(rqp, new FakeReader()));

        String url = SMART_LINK + "/sale";
        show(view(url));
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/sale|" + url, callbacks().get(0));
    }

    /**
     * A first process with no activity (started for a push, say) keeps the first launch pending; the next
     * process reports it once its launch activity resumes.
     */
    @Test
    public void firstLaunch_pendingAcrossProcesses() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        start(config(rqp, reader));
        Assert.assertEquals(0, callbacks().size());

        Countly second = start(config(rqp, reader));
        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(0, callbacks().size());
        launch(second);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));

        launch(start(config(rqp, reader)));
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * A link opens the app on first launch while the store says "try later": OPENED answers the first launch,
     * and that is stored, so the referrer read in a later process reports no DEFERRED.
     */
    @Test
    public void firstLaunch_openedLinkAnswersItAcrossProcesses() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        reader.status = InstallReferrerReader.STATUS_RETRY;
        Countly first = start(config(rqp, reader));
        String url = SMART_LINK + "/checkout?cly_clk=zz9";
        show(view(url));
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/checkout|" + url, callbacks().get(0));

        //the next process reads the referrer: it is sent, the first launch is not answered again
        reader.status = InstallReferrerReader.STATUS_OK;
        launch(start(config(rqp, reader)));
        Assert.assertEquals(2, reader.reads);
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * An app that used the SDK before updates to this version. Its users installed it long ago, so there is no first launch
     * to answer, with or without a deep link in the referrer. The referrer itself is sent.
     */
    @Test
    public void firstLaunch_appUpdate_isNone() {
        countlyStore.setDataSchemaVersion(MigrationHelper.DATA_SCHEMA_VERSIONS);
        RequestQueueProvider rqp = acceptingQueue();
        launch(start(config(rqp, new FakeReader())));
        launch(start(config(rqp, null)));

        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        Assert.assertEquals(0, callbacks().size());
    }

    /**
     * A new install whose user gives the consent on the second launch: the first launch is still open. The app sets up push
     * before the SDK, so there is push data in the storage already when the SDK starts for the first time.
     */
    @Test
    public void firstLaunch_consentOnTheSecondLaunch_isAnswered() {
        CountlyStore.storeMessagingProvider(1, TestUtils.getContext());
        RequestQueueProvider rqp = acceptingQueue();
        launch(start(consentConfig(rqp, new FakeReader(), new String[] { Countly.CountlyFeatureNames.sessions })));
        Assert.assertEquals(0, callbacks().size());

        launch(start(consentConfig(rqp, new FakeReader(), new String[] { Countly.CountlyFeatureNames.attribution })));
        Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
    }

    /**
     * The first launch result waits for the attribution consent: removed after the referrer was read, nothing is
     * reported when the launch activity resumes; given again, DEFERRED is reported once, although the referrer was
     * already sent and is not read again.
     */
    @Test
    public void firstLaunch_pendingResultWaitsForConsent() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        Countly countly = start(consentConfig(rqp, reader, new String[] { Countly.CountlyFeatureNames.attribution }));
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);

        countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.attribution });
        launch(countly);
        Assert.assertEquals(0, callbacks().size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.attribution });
        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));

        launch(countly);
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * With tracking disabled in the SDK behavior settings the queue drops the signals, so nothing is marked sent
     * (real queue): once tracking is on again, the next launch sends the referrer and the channel.
     */
    @Test
    public void trackingDisabled_signalsSentOnceTrackingIsOn() throws Exception {
        FakeReader reader = new FakeReader();
        String trackingOff = new ServerConfigBuilder().tracking(false).build();
        launch(start(config(null, reader).setAttributionChannel("partner_x").setSDKBehaviorSettings(trackingOff)));

        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(0, queuedSignals().size());
        JSONObject state = new JSONObject(countlyStore.getAttributionState());
        Assert.assertFalse(state.has(ModuleAttribution.STATE_REFERRER_DONE));
        Assert.assertFalse(state.has(ModuleAttribution.STATE_CHANNEL));
        //the first launch is still answered, the routing does not wait for tracking
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));

        //the server turns tracking on again
        countlyStore.setServerConfig(new ServerConfigBuilder().tracking(true).build());
        launch(start(config(null, reader).setAttributionChannel("partner_x")));
        Assert.assertEquals(2, reader.reads);
        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(2, signals.size());
        Assert.assertEquals("channel", signals.get(0).getString("type"));
        Assert.assertEquals("partner_x", signals.get(0).getString("value"));
        Assert.assertEquals("referrer", signals.get(1).getString("type"));
        Assert.assertEquals(RAW_REFERRER, signals.get(1).getString("value"));
        Assert.assertEquals(1, callbacks().size());

        //sent: a third launch sends nothing more
        launch(start(config(null, reader).setAttributionChannel("partner_x")));
        Assert.assertEquals(2, reader.reads);
        Assert.assertEquals(2, queuedSignals().size());
    }

    /**
     * A link that the app reports while tracking is turned off is not sent, and the health check counts that call. A link that
     * the SDK finds itself is no call. The callback is called either way.
     */
    @Test
    public void trackingDisabled_reportedLinkIsCounted() throws Exception {
        String trackingOff = new ServerConfigBuilder().tracking(false).build();
        Countly countly = start(config(null, new FakeReader()).setSDKBehaviorSettings(trackingOff));
        HealthCheckCounter counter = countly.moduleHealthCheck.hCounter;
        counter.clearAndSave();

        show(view(SMART_LINK + "/found"));
        Assert.assertNull(counter.logCodes.get("w505"));

        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/reported"));
        Assert.assertEquals(Integer.valueOf(1), counter.logCodes.get("w505"));
        Assert.assertEquals(0, queuedSignals().size());
        Assert.assertEquals(Arrays.asList("OPENED|/found|" + SMART_LINK + "/found", "OPENED|/reported|" + SMART_LINK + "/reported"), callbacks());
    }

    /**
     * A stored state that can not be read is reset: the referrer is read again, and the health check counts the reset once.
     */
    @Test
    public void state_notReadable_isReset() throws Exception {
        countlyStore.setAttributionState("{not json");
        FakeReader reader = new FakeReader();
        Countly countly = start(config(null, reader));

        Assert.assertEquals(Integer.valueOf(1), countly.moduleHealthCheck.hCounter.logCodes.get("e503"));
        Assert.assertEquals(1, reader.reads);
        Assert.assertEquals(1, queuedSignals().size());
        Assert.assertTrue(new JSONObject(countlyStore.getAttributionState()).getBoolean(ModuleAttribution.STATE_REFERRER_DONE));
    }

    /**
     * In explicit storage mode the send-once markers are stored together with the queued signals: before the
     * write both are only in memory, so a process death loses both and the next launch sends them again;
     * after the write both are stored.
     */
    @Test
    public void explicitStorage_markersStoredWithSignals() throws Exception {
        FakeReader reader = new FakeReader();
        Countly first = start(config(null, reader).setAttributionChannel("partner_x").enableExplicitStorageMode());
        Assert.assertEquals(1, reader.reads);

        //what a new process would find on disk now
        CountlyStore disk = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        Assert.assertEquals("", disk.getAttributionState());
        Assert.assertEquals(0, queuedSignals().size());

        //the process dies before the write: the next launch reads and sends again
        Countly second = start(config(null, reader).setAttributionChannel("partner_x").enableExplicitStorageMode());
        Assert.assertEquals(2, reader.reads);

        second.requestQueue().esWriteCachesToPersistence();
        disk = new CountlyStore(TestUtils.getContext(), mock(ModuleLog.class));
        JSONObject state = new JSONObject(disk.getAttributionState());
        Assert.assertTrue(state.getBoolean(ModuleAttribution.STATE_REFERRER_DONE));
        Assert.assertEquals("partner_x", state.getString(ModuleAttribution.STATE_CHANNEL));
        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(2, signals.size());

        //stored: a third launch sends nothing more
        start(config(null, reader).setAttributionChannel("partner_x").enableExplicitStorageMode());
        Assert.assertEquals(2, reader.reads);
        Assert.assertEquals(2, queuedSignals().size());
    }

    /**
     * In explicit storage mode every process ends before the app writes. The first one has no consent, so the first launch is
     * still open for the second one. The third one finds it answered, although it reads the referrer again.
     */
    @Test
    public void explicitStorage_firstLaunchIsAnsweredOnce() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        launch(start(consentConfig(rqp, reader, new String[] { Countly.CountlyFeatureNames.sessions }).enableExplicitStorageMode()));
        Assert.assertEquals(0, callbacks().size());

        for (int reads = 1; reads <= 2; reads++) {
            launch(start(consentConfig(rqp, reader, new String[] { Countly.CountlyFeatureNames.attribution }).enableExplicitStorageMode()));
            Assert.assertEquals(reads, reader.reads);
            Assert.assertEquals(Collections.singletonList("DEFERRED|/product/42|" + RAW_REFERRER), callbacks());
        }
    }

    /**
     * Without the attribution consent nothing is read or sent (deep links still reach the callback); giving
     * the consent later sends the referrer and the channel.
     */
    @Test
    public void consent_gatesEverything() {
        RequestQueueProvider rqp = acceptingQueue();
        FakeReader reader = new FakeReader();
        CountlyConfig cc = consentConfig(rqp, reader, new String[] { Countly.CountlyFeatureNames.sessions });
        cc.setAttributionChannel("partner_x");
        Countly countly = start(cc);

        Assert.assertEquals(0, reader.reads);
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK + "/p"));
        verify(rqp, never()).sendAttributionSignal(anyString(), anyString());
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("OPENED|/p|" + SMART_LINK + "/p", callbacks().get(0));

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.attribution });
        Assert.assertEquals(1, reader.reads);
        verify(rqp, times(1)).sendAttributionSignal("referrer", RAW_REFERRER);
        verify(rqp, times(1)).sendAttributionSignal("channel", "partner_x");
        //the link that opened the app in this process wins over the deferred one
        Assert.assertEquals(1, callbacks().size());
    }

    /**
     * The request queue itself drops attribution signals without consent (real queue).
     */
    @Test
    public void consent_realQueueDropsSignal() throws Exception {
        FakeReader reader = new FakeReader();
        Countly countly = start(consentConfig(null, reader, new String[] { Countly.CountlyFeatureNames.sessions }));
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
        Assert.assertEquals(0, queuedSignals().size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.attribution });
        countly.attribution().recordDeepLink(Uri.parse(SMART_LINK));
        //the referrer and the deep link
        Assert.assertEquals(2, queuedSignals().size());
    }

    /**
     * The existing calls produce exactly the requests they did before, and no attribution param.
     */
    @Test
    public void oldCalls_unchanged_realQueue() {
        FakeReader reader = new FakeReader();
        reader.available = false;
        Countly countly = start(config(null, reader));

        countly.attribution().recordDirectAttribution("countly", "{\"cid\":\"abc\",\"cuid\":\"123\"}");
        Map<String, String> indirect = new java.util.HashMap<>();
        indirect.put(AttributionIndirectKey.AdvertisingID, "gaid-1");
        countly.attribution().recordIndirectAttribution(indirect);

        Map<String, String>[] rq = TestUtils.getCurrentRQ();
        Assert.assertEquals(2, rq.length);
        Assert.assertEquals("abc", rq[0].get("campaign_id"));
        Assert.assertEquals("123", rq[0].get("campaign_user"));
        Assert.assertFalse(rq[0].containsKey("attribution"));
        Assert.assertEquals("{\"adid\":\"gaid-1\"}", rq[1].get("aid"));
        Assert.assertFalse(rq[1].containsKey("attribution"));
    }

    /**
     * A link given to an interface kept from before halt() is not sent, not reported and not stored, so the first
     * launch of the next run is still answered by its own referrer
     */
    @Test
    public void recordDeepLink_afterHalt_isIgnored() throws Exception {
        Countly countly = start(config(null, new FakeReader()));
        ModuleAttribution.Attribution kept = countly.attribution();
        countly.halt();
        countlyStore.clear();
        countly.init(config(null, new FakeReader()));

        kept.recordDeepLink(Uri.parse(SMART_LINK + "/product/7"));
        Assert.assertEquals(0, callbacks().size());
        List<JSONObject> signals = queuedSignals();
        Assert.assertEquals(1, signals.size());
        Assert.assertEquals("referrer", signals.get(0).getString("type"));

        launch(countly);
        Assert.assertEquals(1, callbacks().size());
        Assert.assertEquals("DEFERRED|/product/42|" + RAW_REFERRER, callbacks().get(0));
    }

    /**
     * A referrer that arrives after halt() is not sent and not stored for the next run
     */
    @Test
    public void referrer_answeredAfterHalt_isIgnored() throws Exception {
        List<InstallReferrerReader.Callback> waiting = new ArrayList<>();
        InstallReferrerReader slowReader = new InstallReferrerReader() {
            @Override boolean isAvailable() {
                return true;
            }

            @Override void read(@NonNull Context context, @NonNull Callback callback) {
                waiting.add(callback);
            }
        };
        Countly countly = start(config(null, slowReader));
        Assert.assertEquals(1, waiting.size());
        countly.halt();

        waiting.get(0).onResult(InstallReferrerReader.STATUS_OK, RAW_REFERRER);

        Assert.assertEquals(0, queuedSignals().size());
        Assert.assertEquals("", countlyStore.getAttributionState());
    }
}
