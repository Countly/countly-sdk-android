package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.TaskCompletionSource;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import ly.count.android.sdk.messaging.CountlyConfigPush;
import ly.count.android.sdk.messaging.CountlyPush;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Giving the push consent in a process where the app has not handed a token to the SDK: the SDK asks Firebase for it.
 */
@RunWith(AndroidJUnit4.class)
public class PushTokenFallbackTests {
    private static final String[] PUSH = { Countly.CountlyFeatureNames.push };

    private final CountlyConfigPush pushConfig = new CountlyConfigPush(TestUtils.getApplication()).setProvider(Countly.CountlyMessagingProvider.FCM);
    private long delayBefore;

    @Before
    public void setUp() throws Exception {
        delayBefore = ConnectionQueue.tokenRequestDelayMs;
        ConnectionQueue.tokenRequestDelayMs = 0;
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();
        forgetCachedToken();
        CountlyPush.init(pushConfig);
        Countly.sharedInstance().init(TestUtils.createBaseConfig().setRequiresConsent(true));
    }

    /**
     * The consent receiver stays registered in the process, so the provider is taken away to keep it still in other tests.
     */
    @After
    public void tearDown() throws Exception {
        pushConfig.setProvider(null);
        FirebaseMessaging.respondWith(null);
        forgetCachedToken();
        setPushField("initFinished", false);
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();
        ConnectionQueue.tokenRequestDelayMs = delayBefore;
    }

    /**
     * Without a cached token the consent makes the SDK ask Firebase, and the token goes to the server once it arrives.
     */
    @Test
    public void consentGiven_noCachedToken_sendsTheTokenOfFirebase() throws Exception {
        TaskCompletionSource<String> pending = new TaskCompletionSource<>();
        giveConsentAndWaitForTheRequest(pending.getTask());
        Assert.assertEquals("nothing to send before Firebase answers", 0, TestUtils.queuedRequestsWith("token_session").size());

        pending.setResult("fetched-token");

        assertTokenSent("fetched-token");
    }

    /**
     * A token the app handed over before the consent is sent as it is, Firebase is not asked.
     */
    @Test
    public void consentGiven_cachedToken_doesNotAskFirebase() throws Exception {
        CountDownLatch asked = FirebaseMessaging.respondWith(Tasks.forResult("fetched-token"));
        CountlyPush.onTokenRefresh("cached-token", Countly.CountlyMessagingProvider.FCM);

        Countly.sharedInstance().consent().giveConsent(PUSH);

        assertTokenSent("cached-token");
        Assert.assertEquals("Firebase must not be asked", 1, asked.getCount());
    }

    /**
     * A token that arrives after the consent was taken back is not sent.
     */
    @Test
    public void consentRemovedBeforeTheTokenArrives_nothingIsSent() throws Exception {
        TaskCompletionSource<String> pending = new TaskCompletionSource<>();
        giveConsentAndWaitForTheRequest(pending.getTask());

        Countly.sharedInstance().consent().removeConsent(PUSH);
        pending.setResult("fetched-token");

        assertNoTokenAccepted();
    }

    /**
     * Whatever Firebase answers instead of a token, the app goes on, nothing is sent, and the next consent asks again.
     */
    @Test
    public void consentGiven_firebaseHasNoToken_isOnlyLogged() throws Exception {
        assertNoTokenAfterConsent(Tasks.forException(new IOException("SERVICE_NOT_AVAILABLE")));
        assertNoTokenAfterConsent(Tasks.forCanceled());
        assertNoTokenAfterConsent(Tasks.forResult(""));
        assertNoTokenAfterConsent(Tasks.forResult(null));
        //Firebase is in the app but not set up
        assertNoTokenAfterConsent(null);

        giveConsentAndWaitForTheRequest(Tasks.forResult("fetched-token"));
        assertTokenSent("fetched-token");
    }

    /**
     * Gives the push consent and waits until the SDK asks Firebase for the token.
     *
     * @param task what Firebase returns, null for a Firebase that is not set up
     */
    private void giveConsentAndWaitForTheRequest(Task<String> task) throws InterruptedException {
        CountDownLatch asked = FirebaseMessaging.respondWith(task);
        Countly.sharedInstance().consent().giveConsent(PUSH);
        Assert.assertTrue("the SDK must ask Firebase for the token", asked.await(10, TimeUnit.SECONDS));
    }

    /**
     * Gives the consent, checks that no token was accepted, and takes the consent back.
     *
     * @param task what Firebase returns, null for a Firebase that is not set up
     */
    private void assertNoTokenAfterConsent(Task<String> task) throws InterruptedException {
        giveConsentAndWaitForTheRequest(task);
        assertNoTokenAccepted();
        Countly.sharedInstance().consent().removeConsent(PUSH);
    }

    /**
     * Checks that no token reached the SDK, after the main thread has run the listeners of the task.
     */
    private void assertNoTokenAccepted() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Assert.assertNull(Countly.sharedInstance().lastRegistrationCallID);
        Assert.assertEquals(0, TestUtils.queuedRequestsWith("token_session").size());
    }

    /**
     * Waits for the token request and checks that it is the only one.
     *
     * @param token the token it carries
     */
    private void assertTokenSent(String token) throws InterruptedException {
        List<Map<String, String>> requests = TestUtils.queuedRequestsWith("token_session");
        for (int i = 0; i < 100 && requests.isEmpty(); i++) {
            Thread.sleep(100);
            requests = TestUtils.queuedRequestsWith("token_session");
        }
        Assert.assertEquals(1, requests.size());
        Assert.assertEquals(token, requests.get(0).get("android_token"));
        Assert.assertEquals("FCM", requests.get(0).get("token_provider"));
    }

    /**
     * Puts CountlyPush in the state of a fresh process, where the app has not handed over a token yet.
     */
    private static void forgetCachedToken() throws ReflectiveOperationException {
        setPushField("lastToken", null);
        setPushField("lastTokenProvider", null);
    }

    /**
     * Sets a static field of CountlyPush, which has no way to start over within a process.
     *
     * @param name name of the field
     * @param value value to set
     */
    private static void setPushField(String name, Object value) throws ReflectiveOperationException {
        Field field = CountlyPush.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }
}
