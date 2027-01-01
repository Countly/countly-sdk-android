package ly.count.android.sdk;

import android.app.Activity;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Looper;
import android.util.DisplayMetrics;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(AndroidJUnit4.class)
public class ModuleContentTests {

    Countly mCountly;
    List<String> capturedRequests;
    List<String> capturedEndpoints;
    List<ImmediateRequestMaker.InternalImmediateRequestCallback> capturedCallbacks;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
        capturedRequests = new ArrayList<>();
        capturedEndpoints = new ArrayList<>();
        capturedCallbacks = new ArrayList<>();
    }

    @After
    public void tearDown() {
    }

    private ImmediateRequestGenerator createCapturingIRGenerator() {
        return new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    capturedRequests.add(requestData);
                    capturedEndpoints.add(customEndpoint);
                    capturedCallbacks.add(callback);
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                };
            }
        };
    }

    private Countly initWithConsent(boolean contentConsent) {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.setRequiresConsent(true);
        if (contentConsent) {
            config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.content });
        }
        config.disableHealthCheck();
        config.immediateRequestGenerator = createCapturingIRGenerator();

        mCountly = new Countly();
        mCountly.init(config);
        mCountly.moduleContent.countlyTimer = null;
        capturedRequests.clear();
        capturedEndpoints.clear();
        return mCountly;
    }

    private void setIsCurrentlyInContentZone(ModuleContent module, boolean value) throws Exception {
        java.lang.reflect.Field field = ModuleContent.class.getDeclaredField("isCurrentlyInContentZone");
        field.setAccessible(true);
        field.set(module, value);
    }

    private Activity getCurrentActivity(ModuleContent module) throws Exception {
        java.lang.reflect.Field field = ModuleContent.class.getDeclaredField("currentActivity");
        field.setAccessible(true);
        //the module holds the activity weakly (so an instance without lifecycle callbacks cannot pin
        //a destroyed activity); unwrap to keep these identity assertions meaningful
        java.lang.ref.WeakReference<?> ref = (java.lang.ref.WeakReference<?>) field.get(module);
        return ref != null ? (Activity) ref.get() : null;
    }

    // ======== previewContent public API tests ========

    /**
     * Null and empty contentId should be rejected at the public API level.
     * No request should be made.
     */
    @Test
    public void previewContent_invalidContentId() {
        Countly countly = initWithConsent(true);

        countly.contents().previewContent(null);
        Assert.assertEquals(0, capturedRequests.size());

        countly.contents().previewContent("");
        Assert.assertEquals(0, capturedRequests.size());
    }

    /**
     * Valid contentId with consent should make a request to /o/sdk/content
     * containing content_id and preview=true parameters
     */
    @Test
    public void previewContent_validContentId() {
        Countly countly = initWithConsent(true);

        countly.contents().previewContent("test_content_123");

        Assert.assertEquals(1, capturedRequests.size());
        Assert.assertEquals("/o/sdk/content", capturedEndpoints.get(0));

        String request = capturedRequests.get(0);
        Assert.assertTrue(request.contains("content_id=test_content_123"));
        Assert.assertTrue(request.contains("preview=true"));
    }

    /**
     * The global disableWebView() switch should disable the content feature,
     * even when content consent is granted.
     */
    @Test
    public void previewContent_webViewDisabledByConfig() {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.setRequiresConsent(true);
        config.setConsentEnabled(new String[] { Countly.CountlyFeatureNames.content });
        config.disableWebView();
        config.disableHealthCheck();
        config.immediateRequestGenerator = createCapturingIRGenerator();

        mCountly = new Countly();
        mCountly.init(config);
        mCountly.moduleContent.countlyTimer = null;
        capturedRequests.clear();

        mCountly.contents().previewContent("test_content_123");
        Assert.assertEquals(0, capturedRequests.size());
    }

    /**
     * Without content consent, no request should be made
     */
    @Test
    public void previewContent_noConsent() {
        Countly countly = initWithConsent(false);

        countly.contents().previewContent("test_content_id");

        Assert.assertEquals(0, capturedRequests.size());
    }

    /**
     * When content is already being displayed, no new request should be made
     */
    @Test
    public void previewContent_alreadyInContentZone() throws Exception {
        Countly countly = initWithConsent(true);
        setIsCurrentlyInContentZone(countly.moduleContent, true);

        countly.contents().previewContent("test_content_id");

        Assert.assertEquals(0, capturedRequests.size());
    }

    // ======== validateResponse tests ========

    /**
     * validateResponse returns true only when both "geo" and "html" are present,
     * false for missing geo, missing html, or empty response
     */
    @Test
    public void validateResponse() throws JSONException {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        // empty
        Assert.assertFalse(mc.validateResponse(new JSONObject()));

        // missing geo
        JSONObject noGeo = new JSONObject();
        noGeo.put("html", "<html></html>");
        Assert.assertFalse(mc.validateResponse(noGeo));

        // missing html
        JSONObject noHtml = new JSONObject();
        noHtml.put("geo", new JSONObject());
        Assert.assertFalse(mc.validateResponse(noHtml));

        // valid
        JSONObject valid = new JSONObject();
        valid.put("geo", new JSONObject());
        valid.put("html", "<html></html>");
        Assert.assertTrue(mc.validateResponse(valid));
    }

    // ======== Activity reference / leak prevention tests (issue #556) ========

    /**
     * onActivityDestroyed must null out currentActivity when the destroyed activity
     * is the one currently tracked. This is the core leak fix.
     */
    @Test
    public void onActivityDestroyed_clearsCurrentActivity_whenIdentityMatches() throws Exception {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity act = mock(Activity.class);
        mc.onActivityStarted(act, 1);
        Assert.assertSame(act, getCurrentActivity(mc));

        mc.onActivityDestroyed(act);
        Assert.assertNull(getCurrentActivity(mc));
    }

    /**
     * Destroying an activity other than the currently tracked one must NOT clear the field.
     * This protects against losing the active activity reference when an old, already-replaced
     * activity is finally destroyed.
     */
    @Test
    public void onActivityDestroyed_doesNotClear_whenDifferentActivity() throws Exception {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity tracked = mock(Activity.class);
        Activity unrelated = mock(Activity.class);
        mc.onActivityStarted(tracked, 1);

        mc.onActivityDestroyed(unrelated);
        Assert.assertSame(tracked, getCurrentActivity(mc));
    }

    /**
     * Rotation race regression: when onActivityStarted for the new activity fires before
     * onActivityDestroyed for the old one, destroying the old activity must not wipe out
     * the new tracked activity.
     */
    @Test
    public void onActivityDestroyed_doesNotClearNewerActivity_afterRotationRace() throws Exception {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity oldAct = mock(Activity.class);
        Activity newAct = mock(Activity.class);

        mc.onActivityStarted(oldAct, 1);
        mc.onActivityStarted(newAct, 2);
        Assert.assertSame(newAct, getCurrentActivity(mc));

        // Old activity is finally destroyed after the new one has already taken over.
        mc.onActivityDestroyed(oldAct);
        Assert.assertSame(newAct, getCurrentActivity(mc));
    }

    /**
     * onActivityDestroyed must not throw when no activity has been tracked yet.
     */
    @Test
    public void onActivityDestroyed_isSafe_whenNoActivityTracked() throws Exception {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity stray = mock(Activity.class);
        mc.onActivityDestroyed(stray);
        Assert.assertNull(getCurrentActivity(mc));
    }

    /**
     * The seeded activity path (onInitialActivitySeeded) must also be cleared on destroy.
     */
    @Test
    public void onActivityDestroyed_clearsSeededActivity() throws Exception {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity seeded = mock(Activity.class);
        mc.onInitialActivitySeeded(seeded);
        Assert.assertSame(seeded, getCurrentActivity(mc));

        mc.onActivityDestroyed(seeded);
        Assert.assertNull(getCurrentActivity(mc));
    }

    private boolean readShouldFetchContents(ModuleContent module) throws Exception {
        java.lang.reflect.Field field = ModuleContent.class.getDeclaredField("shouldFetchContents");
        field.setAccessible(true);
        return (boolean) field.get(module);
    }

    /**
     * Validation: the server-driven content zone (ecz) keeps working across a temporary-device-ID
     * toggle. When the SDK enters temporary mode the content zone is torn down, and when a real
     * device ID is assigned the server config is re-fetched and the content zone resumes.
     *
     * 1- Init with an immediate-request generator that returns ecz=true for the server config (/o/sdk)
     * 2- Verify the content zone is armed after the ecz=true server config is applied
     * 3- Enter temporary device ID mode and verify the content zone is torn down
     * 4- Leave temporary mode with a real device ID and verify the content zone resumes
     *    (the deferred-on-exit server config re-fetch re-applies ecz=true)
     */
    @Test
    public void contentZone_resumesAfterTemporaryDeviceIDToggle() throws Exception {
        final String serverConfigWithEcz = new ServerConfigBuilder().contentZone(true).build();

        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.disableHealthCheck();
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if ("/o/sdk".equals(customEndpoint)) {
                        try {
                            callback.callback(new JSONObject(serverConfigWithEcz));
                        } catch (JSONException e) {
                            callback.callback(null);
                        }
                    } else {
                        // content and any other immediate requests: no payload needed for this test
                        callback.callback(null);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> callback.callback(null);
            }
        };

        mCountly = new Countly().init(config);

        // ecz=true was applied at init, so the content zone should be armed
        Assert.assertTrue(readShouldFetchContents(mCountly.moduleContent));

        // entering temporary device ID mode tears the content zone down
        mCountly.deviceId().enableTemporaryIdMode();
        Assert.assertFalse(readShouldFetchContents(mCountly.moduleContent));

        // leaving temporary mode with a real ID re-fetches the server config (ecz=true) and resumes the zone
        mCountly.deviceId().changeWithoutMerge("real_user_after_temp");
        Assert.assertTrue(readShouldFetchContents(mCountly.moduleContent));
    }

    @Test
    public void contentZone_doesNotResumeAfterExplicitExit() throws Exception {
        final String serverConfigWithEcz = new ServerConfigBuilder().contentZone(true).build();

        CountlyConfig config = new CountlyConfig(TestUtils.getContext(), "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
        config.disableHealthCheck();
        config.immediateRequestGenerator = new ImmediateRequestGenerator() {
            @Override public ImmediateRequestI CreateImmediateRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> {
                    if ("/o/sdk".equals(customEndpoint)) {
                        try {
                            callback.callback(new JSONObject(serverConfigWithEcz));
                        } catch (JSONException e) {
                            callback.callback(null);
                        }
                    } else {
                        callback.callback(null);
                    }
                };
            }

            @Override public ImmediateRequestI CreatePreflightRequestMaker() {
                return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> callback.callback(null);
            }
        };

        mCountly = new Countly().init(config);

        // ecz=true armed the content zone at init
        Assert.assertTrue(readShouldFetchContents(mCountly.moduleContent));

        // the developer explicitly exits the content zone
        mCountly.contents().exitContentZone();
        Assert.assertFalse(readShouldFetchContents(mCountly.moduleContent));

        // a device ID change must NOT silently resume a zone the developer turned off
        mCountly.deviceId().changeWithoutMerge("real_user_after_exit");
        Assert.assertFalse(readShouldFetchContents(mCountly.moduleContent));
    }

    // ======== content that is on its way when something changes ========

    /** Initializes an instance without a consent requirement, whose content is only requested by the test */
    private Countly initForContentOnItsWay() {
        Countly countly = new Countly().init(TestUtils.createIRGeneratorConfig(createCapturingIRGenerator()).disableHealthCheck());
        countly.moduleContent.countlyTimer = null;
        return countly;
    }

    /**
     * Requests content, runs the given change while the request is on its way, and then answers the request with content.
     * No activity is in front, so content that is not dropped waits for the next one.
     */
    private void changeWhileContentIsOnItsWay(@NonNull Countly countly, @NonNull Runnable change) throws JSONException {
        countly.moduleContent.fetchContentsInternal(new String[] {}, null, null);
        Assert.assertEquals("/o/sdk/content", capturedEndpoints.get(capturedEndpoints.size() - 1));
        ImmediateRequestMaker.InternalImmediateRequestCallback contentCallback = capturedCallbacks.get(capturedCallbacks.size() - 1);

        change.run();

        contentCallback.callback(new JSONObject("{\"html\":\"https://test.count.ly/content\",\"geo\":{\"p\":{\"x\":0,\"y\":0,\"w\":100,\"h\":100},\"l\":{\"x\":0,\"y\":0,\"w\":100,\"h\":100}}}"));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    /** @return true when fetched content waits for an activity to be shown on */
    private boolean isContentWaitingToBeShown(@NonNull Countly countly) throws Exception {
        java.lang.reflect.Field field = ModuleContent.class.getDeclaredField("pendingContentConfigs");
        field.setAccessible(true);
        return field.get(countly.moduleContent) != null;
    }

    /**
     * Content requested for one user is not shown to the next one, when the device ID changes without merge before the
     * server answers.
     */
    @Test
    public void contentOnItsWay_isDropped_afterDeviceIdChangeWithoutMerge() throws Exception {
        Countly countly = initForContentOnItsWay();
        changeWhileContentIsOnItsWay(countly, () -> countly.deviceId().changeWithoutMerge("next_user"));
        Assert.assertEquals("next_user", countly.deviceId().getID());
        Assert.assertFalse(isContentWaitingToBeShown(countly));
    }

    /**
     * After a device ID change with merge the user is still the same one, so the content is shown.
     */
    @Test
    public void contentOnItsWay_isShown_afterDeviceIdChangeWithMerge() throws Exception {
        Countly countly = initForContentOnItsWay();
        changeWhileContentIsOnItsWay(countly, () -> countly.deviceId().changeWithMerge("same_user"));
        Assert.assertEquals("same_user", countly.deviceId().getID());
        Assert.assertTrue(isContentWaitingToBeShown(countly));
    }

    /**
     * Content that arrives after the app exited the content zone is not shown, also when the app entered the zone again
     * in between.
     */
    @Test
    public void contentOnItsWay_isDropped_afterExit() throws Exception {
        Countly countly = initForContentOnItsWay();
        changeWhileContentIsOnItsWay(countly, () -> countly.contents().exitContentZone());
        Assert.assertFalse(isContentWaitingToBeShown(countly));

        changeWhileContentIsOnItsWay(countly, () -> {
            countly.contents().exitContentZone();
            countly.contents().enterContentZone();
        });
        Assert.assertFalse(isContentWaitingToBeShown(countly));
        Assert.assertTrue(readShouldFetchContents(countly.moduleContent));
    }

    /**
     * Content that arrives after the "content" consent was removed is not shown.
     */
    @Test
    public void contentOnItsWay_isDropped_afterConsentRemoval() throws Exception {
        Countly countly = initWithConsent(true);
        changeWhileContentIsOnItsWay(countly, () -> countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.content }));
        Assert.assertFalse(isContentWaitingToBeShown(countly));
    }

    /**
     * A refresh exits the content zone only to enter it again, so content that was on its way is still shown.
     */
    @Test
    public void contentOnItsWay_isShown_afterRefresh() throws Exception {
        Countly countly = initForContentOnItsWay();
        changeWhileContentIsOnItsWay(countly, () -> countly.contents().refreshContentZone());
        Assert.assertTrue(isContentWaitingToBeShown(countly));
    }

    /**
     * An exit from another thread, at the moment a waiting refresh enters the zone, comes after it and is not undone. The
     * consent check is the step of the entry where the other thread starts here.
     */
    @Test
    public void exitWhileARefreshEntersTheZone_isNotUndone() throws Exception {
        Countly countly = initForContentOnItsWay();
        ModuleContent module = countly.moduleContent;
        Thread exit = new Thread(() -> countly.contents().exitContentZone());
        AtomicBoolean armed = new AtomicBoolean(false);
        ConsentProvider consent = mock(ConsentProvider.class);
        when(consent.getConsent(anyString())).thenAnswer(invocation -> {
            if (armed.compareAndSet(true, false)) {
                exit.start();
                exit.join(1000);
            }
            return true;
        });
        List<Runnable> actions = new ArrayList<>();
        RequestQueueProvider queue = mock(RequestQueueProvider.class);
        doAnswer(invocation -> {
            actions.add(invocation.getArgument(0));
            return null;
        }).when(queue).registerInternalGlobalRequestCallbackAction(any(Runnable.class));
        module.consentProvider = consent;
        module.requestQueueProvider = queue;

        countly.contents().refreshContentZone();
        Assert.assertEquals(1, actions.size());
        armed.set(true);
        actions.get(0).run();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        exit.join(5000);

        Assert.assertFalse("the refresh did not enter the zone", armed.get());
        Assert.assertFalse(readShouldFetchContents(module));
        java.lang.reflect.Field exited = ModuleContent.class.getDeclaredField("contentZoneExited");
        exited.setAccessible(true);
        Assert.assertTrue("the exit was forgotten", ((AtomicBoolean) exited.get(module)).get());
    }

    /**
     * A preview that is closed after the app left the zone is no new entry, so a refresh that still waits for the stored
     * requests does not bring the zone back.
     */
    @Test
    public void exitAndAClosedPreviewDuringARefresh_keepTheZoneExited() throws Exception {
        Countly countly = initForContentOnItsWay();
        ModuleContent module = countly.moduleContent;
        List<Runnable> actions = new ArrayList<>();
        RequestQueueProvider queue = mock(RequestQueueProvider.class);
        doAnswer(invocation -> {
            actions.add(invocation.getArgument(0));
            return null;
        }).when(queue).registerInternalGlobalRequestCallbackAction(any(Runnable.class));
        module.requestQueueProvider = queue;

        countly.contents().refreshContentZone();
        countly.contents().exitContentZone();
        module.notifyAfterContentIsClosed();
        Assert.assertEquals(1, actions.size());
        actions.get(0).run();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        java.lang.reflect.Field wanted = ModuleContent.class.getDeclaredField("contentZoneWanted");
        wanted.setAccessible(true);
        Assert.assertFalse(((AtomicBoolean) wanted.get(module)).get());
    }

    /**
     * The "ecz" entry of the first settings answer waits while another thread holds the instance lock, as init does. An
     * exit that the app makes meanwhile is not undone.
     */
    @Test
    public void exitWhileTheFirstAnswerEntersTheZone_isNotUndone() throws Exception {
        Countly countly = initForContentOnItsWay();
        whileTheFirstAnswerEntersTheZone(countly, new ServerConfigBuilder().contentZone(true), () -> countly.contents().exitContentZone());

        Assert.assertFalse(readShouldFetchContents(countly.moduleContent));
    }

    /**
     * A content trigger that another thread records while that entry waits starts a round.
     */
    @Test
    public void triggerWhileTheFirstAnswerEntersTheZone_counts() throws Exception {
        Countly countly = initForContentOnItsWay();
        JSONObject triggers = new JSONObject("{\"e\":[\"purchase\"]}");
        whileTheFirstAnswerEntersTheZone(countly, new ServerConfigBuilder().contentZone(true).contentTriggers(triggers), () -> countly.events().recordEvent("purchase"));

        String gaps = TestUtils.getCountlyStore().getContentTriggerGaps();
        Assert.assertTrue(gaps, gaps.contains("purchase"));
    }

    /**
     * Answers the settings request while this thread holds the instance lock, and runs a call once the main thread waits
     * for that lock to enter the zone.
     *
     * @param settings the first settings answer, which has "ecz" on
     * @param call what the app calls meanwhile
     */
    private void whileTheFirstAnswerEntersTheZone(@NonNull Countly countly, @NonNull ServerConfigBuilder settings, @NonNull Runnable call) throws Exception {
        ImmediateRequestMaker.InternalImmediateRequestCallback settingsCallback = capturedCallbacks.get(capturedEndpoints.indexOf("/o/sdk"));
        Thread mainThread = Looper.getMainLooper().getThread();
        synchronized (countly) {
            settingsCallback.callback(new JSONObject(settings.build()));
            for (int i = 0; i < 500 && mainThread.getState() != Thread.State.BLOCKED; i++) {
                Thread.sleep(10);
            }
            Assert.assertEquals("the entry does not wait for the lock", Thread.State.BLOCKED, mainThread.getState());
            call.run();
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    /**
     * Two threads that enter the zone restart its timer one after the other, so an entry waits for the instance lock
     */
    @Test
    public void enterContentZone_waitsForTheInstanceLock() throws Exception {
        Countly countly = initForContentOnItsWay();
        Thread enter = new Thread(() -> countly.contents().enterContentZone());
        synchronized (countly) {
            enter.start();
            enter.join(500);
            Assert.assertFalse(readShouldFetchContents(countly.moduleContent));
        }
        enter.join(5000);
        Assert.assertTrue(readShouldFetchContents(countly.moduleContent));
    }

    /**
     * A device ID change from another thread, while content is about to be shown, waits until the content is in place and
     * removes it then. Otherwise it would find nothing to remove, and the content would stay for the next user.
     */
    @Test
    public void contentAboutToBeShown_isRemoved_byDeviceIdChangeFromAnotherThread() throws Exception {
        Countly countly = initForContentOnItsWay();
        Thread change = new Thread(() -> countly.deviceId().changeWithoutMerge("next_user"));
        Activity closingActivity = mock(Activity.class);
        when(closingActivity.isFinishing()).thenAnswer(invocation -> {
            change.start();
            change.join(1000);
            return true;
        });

        changeWhileContentIsOnItsWay(countly, () -> countly.moduleContent.onActivityStarted(closingActivity, 1));
        change.join(5000);
        Assert.assertEquals("next_user", countly.deviceId().getID());
        Assert.assertFalse(isContentWaitingToBeShown(countly));
    }

    // ======== theme ("th") param on the content URL ========

    /**
     * parseContent must append the app theme ("th") to the content URL that gets loaded into the
     * WebView, so the content is rendered matching the theme. A dark foreground Activity is set so
     * the resolved theme is deterministic ("d"); the URL already has a query, so "&th=d" is used.
     * The l/d mapping and separator logic themselves are covered by UtilsDeviceTests.
     */
    @Test
    public void parseContent_appendsThemeParamToContentUrl() throws JSONException {
        Countly countly = initWithConsent(true);
        ModuleContent mc = countly.moduleContent;

        Activity darkActivity = mock(Activity.class);
        Resources darkResources = mock(Resources.class);
        Configuration darkCfg = new Configuration();
        darkCfg.uiMode = Configuration.UI_MODE_NIGHT_YES;
        when(darkActivity.getResources()).thenReturn(darkResources);
        when(darkResources.getConfiguration()).thenReturn(darkCfg);
        CountlyActivityHolder.getInstance().setActivity(darkActivity);

        try {
            String html = "https://content.example/page?cid=1";
            JSONObject placement = new JSONObject();
            placement.put("x", 0);
            placement.put("y", 0);
            placement.put("w", 100);
            placement.put("h", 100);
            JSONObject geo = new JSONObject();
            geo.put("p", placement);
            JSONObject response = new JSONObject();
            response.put("html", html);
            response.put("geo", geo);

            DisplayMetrics dm = TestUtils.getContext().getResources().getDisplayMetrics();
            Map<Integer, TransparentActivityConfig> configs = mc.parseContent(response, dm);

            TransparentActivityConfig portrait = configs.get(Configuration.ORIENTATION_PORTRAIT);
            Assert.assertNotNull(portrait);
            Assert.assertEquals(html + "&th=d", portrait.url);
        } finally {
            CountlyActivityHolder.getInstance().clearActivity(darkActivity);
        }
    }

    // ======== global content segmentation ========

    /**
     * Initializes an instance with manual session control whose immediate requests are captured
     * instead of sent.
     */
    private Countly initForGlobalSegmentation() {
        CountlyConfig config = TestUtils.createIRGeneratorConfig(createCapturingIRGenerator());
        config.disableHealthCheck().enableManualSessionControl();
        return new Countly().init(config);
    }

    /**
     * The global content segmentation is added to a feedback widget event, the widget's own keys and
     * the answers it reports win over a global value with the same key, and setting 'null' clears it.
     */
    @Test
    public void globalContentSegmentation_stampsFeedbackWidgetEventsWithoutOverridingTheirKeys() {
        Countly countly = initForGlobalSegmentation();
        EventProvider ep = TestUtils.setEventProviderToMock(countly, mock(EventProvider.class));
        ModuleFeedback.CountlyFeedbackWidget widget = ModuleFeedbackTests.createFeedbackWidget(ModuleFeedback.FeedbackWidgetType.nps);
        Map<String, Object> widgetResult = TestUtils.map("rating", 4);

        countly.contents().setGlobalContentSegmentation(TestUtils.map("screen", "checkout", "step", 3, "rating", "should lose to the answer"));
        countly.feedback().reportFeedbackWidgetManually(widget, null, widgetResult);

        Map<String, Object> expected = TestUtils.map("screen", "checkout", "step", 3, "rating", 4);
        ModuleFeedbackTests.fillFeedbackWidgetSegmentationParams(expected, "1234");
        verify(ep).recordEventInternal(ModuleFeedback.NPS_EVENT_KEY, expected, 1, 0, 0, null, null);

        countly.contents().setGlobalContentSegmentation(null);
        countly.feedback().reportFeedbackWidgetManually(widget, null, widgetResult);

        expected.remove("screen");
        expected.remove("step");
        verify(ep).recordEventInternal(ModuleFeedback.NPS_EVENT_KEY, expected, 1, 0, 0, null, null);
    }

    /**
     * A global value never overrides a key the events build themselves, the caller's own map is left
     * untouched by the sanitisation, a later call replaces the whole segmentation rather than merging
     * into it, and neither a session ending nor a new one starting forgets what was set.
     */
    @Test
    public void globalContentSegmentation_neverOverridesTheEventsOwnKeysAndSurvivesASessionRestart() {
        Countly countly = initForGlobalSegmentation();
        EventProvider ep = TestUtils.setEventProviderToMock(countly, mock(EventProvider.class));
        ModuleFeedback.CountlyFeedbackWidget widget = ModuleFeedbackTests.createFeedbackWidget(ModuleFeedback.FeedbackWidgetType.nps);

        Map<String, Object> globalSegmentation = TestUtils.map("widget_id", "hijacked", "platform", "hijacked", "app_version", "hijacked", "screen", "settings", "user", new Object());
        countly.contents().setGlobalContentSegmentation(globalSegmentation);
        Assert.assertEquals(5, globalSegmentation.size());

        countly.feedback().reportFeedbackWidgetManually(widget, null, TestUtils.map("rating", 4));

        Map<String, Object> expected = TestUtils.map("screen", "settings", "rating", 4);
        ModuleFeedbackTests.fillFeedbackWidgetSegmentationParams(expected, "1234");
        verify(ep).recordEventInternal(ModuleFeedback.NPS_EVENT_KEY, expected, 1, 0, 0, null, null);

        countly.contents().setGlobalContentSegmentation(TestUtils.map("state", "logged_in"));

        countly.sessions().beginSession();
        countly.sessions().endSession();
        countly.sessions().beginSession();
        Assert.assertTrue(countly.moduleSessions.sessionIsRunning());

        countly.moduleFeedback.reportFeedbackWidgetCancelButton(widget);

        expected = TestUtils.map("state", "logged_in", "closed", "1");
        ModuleFeedbackTests.fillFeedbackWidgetSegmentationParams(expected, "1234");
        verify(ep).recordEventInternal(ModuleFeedback.NPS_EVENT_KEY, expected, 1, 0, 0, null, null);
    }

    /**
     * The global content segmentation is limited when it is set, and a feedback widget event is not
     * limited again, so it keeps every key of its own next to the global keys.
     */
    @Test
    public void globalContentSegmentation_isLimitedWhenSetAndWidgetEventsKeepAllOfTheirKeys() {
        CountlyConfig config = TestUtils.createIRGeneratorConfig(createCapturingIRGenerator());
        config.disableHealthCheck().enableManualSessionControl();
        config.sdkInternalLimits.setMaxSegmentationValues(4);
        Countly countly = new Countly().init(config);
        EventProvider ep = TestUtils.setEventProviderToMock(countly, mock(EventProvider.class));
        ModuleFeedback.CountlyFeedbackWidget widget = ModuleFeedbackTests.createFeedbackWidget(ModuleFeedback.FeedbackWidgetType.nps);

        countly.contents().setGlobalContentSegmentation(TestUtils.map("g1", "a", "g2", "b", "g3", "c", "g4", "d", "g5", "e", "g6", "f"));
        countly.moduleFeedback.reportFeedbackWidgetCancelButton(widget);

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(ep).recordEventInternal(eq(ModuleFeedback.NPS_EVENT_KEY), captor.capture(), eq(1), eq(0.0), eq(0.0), isNull(), isNull());
        Map<String, Object> recorded = captor.getValue();
        Assert.assertEquals("1", recorded.get("closed"));
        Assert.assertEquals("1234", recorded.get("widget_id"));
        Assert.assertEquals("android", recorded.get("platform"));
        Assert.assertTrue(recorded.containsKey("app_version"));
        Assert.assertEquals(8, recorded.size());
    }

    /**
     * Reserved feedback widget and content keys are dropped from the global content segmentation
     * before it is limited, so they neither reach an event that lacks them nor use up the limit,
     * while an event's own reserved keys are kept and the caller's map is left untouched.
     */
    @Test
    public void globalContentSegmentation_dropsReservedKeysOnlyFromTheGlobalSegmentation() {
        CountlyConfig config = TestUtils.createIRGeneratorConfig(createCapturingIRGenerator());
        config.disableHealthCheck().enableManualSessionControl();
        config.sdkInternalLimits.setMaxSegmentationValues(2);
        Countly countly = new Countly().init(config);
        EventProvider ep = TestUtils.setEventProviderToMock(countly, mock(EventProvider.class));
        ModuleFeedback.CountlyFeedbackWidget widget = ModuleFeedbackTests.createFeedbackWidget(ModuleFeedback.FeedbackWidgetType.nps);

        //ordered so a limit applied before the reserved keys are dropped would trim the two kept ones
        Map<String, Object> globalSegmentation = new LinkedHashMap<>();
        globalSegmentation.put("screen", "home");
        globalSegmentation.put("tier", "gold");
        globalSegmentation.put("closed", "1");
        globalSegmentation.put("comment", "global");
        globalSegmentation.put("answ-1611570700-0", "ch1");
        globalSegmentation.put("dismissed", 1);
        globalSegmentation.put("content_id", "global");
        globalSegmentation.put("journeyId", "global");
        countly.contents().setGlobalContentSegmentation(globalSegmentation);
        Assert.assertEquals(8, globalSegmentation.size());

        countly.feedback().reportFeedbackWidgetManually(widget, null, TestUtils.map("rating", 4));

        Map<String, Object> expected = TestUtils.map("screen", "home", "tier", "gold", "rating", 4);
        ModuleFeedbackTests.fillFeedbackWidgetSegmentationParams(expected, "1234");
        verify(ep).recordEventInternal(ModuleFeedback.NPS_EVENT_KEY, expected, 1, 0, 0, null, null);

        Map<String, Object> contentEvent = ModuleContent.withGlobalContentSegmentation(countly, TestUtils.map("content_id", "own", "element_id", "buy"));
        Assert.assertEquals(TestUtils.map("screen", "home", "tier", "gold", "content_id", "own", "element_id", "buy"), contentEvent);
    }
}
