package ly.count.android.sdk;

import android.app.Activity;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Bundle;
import android.graphics.Insets;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import java.io.FileInputStream;
import org.junit.Assume;
import android.os.SystemClock;
import android.view.Gravity;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSocketFactory;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Instrumented tests for ContentOverlayView.
 *
 * These tests cover logic that is hard or impossible to verify manually:
 * - URL parsing (splitQuery) via contentUrlAction/widgetUrlAction
 * - Action routing (event, resize_me, close, widget commands)
 * - Close/destroy lifecycle and cleanup verification
 * - WindowManager.LayoutParams creation (type, flags, offsets)
 * - Initial state and configuration selection
 *
 * Maps to test plan sections: 10 (Token/WM), 12 (Actions/Communication), 13 (Cleanup/Memory)
 */
@RunWith(AndroidJUnit4.class)
public class ContentOverlayViewTests {

    private ContentOverlayView overlay;
    private ActivityScenario<OverlayTestActivity> scenario;
    //every overlay createOverlay() hands out, so tearDown can release them all - see createOverlay
    private final List<ContentOverlayView> createdOverlays = new ArrayList<>();

    /**
     * Default content URL handler for overlays built here: it takes web links so a link action never
     * opens a real browser, which on a physical phone covers the test activity and stalls the run.
     */
    private static final ContentUrlHandler NO_EXTERNAL_BROWSER =
        url -> url != null && (url.startsWith("http://") || url.startsWith("https://"));

    /**
     * Bare activity used as a host for ContentOverlayView in tests.
     * Declared in sdk/src/androidTest/AndroidManifest.xml.
     */
    public static class OverlayTestActivity extends Activity {
        @Override
        protected void onCreate(@Nullable Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
        }
    }

    /**
     * A host activity that hands out no WindowManager, or fails the lookup, so ContentOverlayView's window
     * attach fails after the presentation guard has already been claimed. A real Activity subclass rather than a mock:
     * mocking Activity from inside ActivityScenario.onActivity (the main thread) deadlocks.
     * Declared in sdk/src/androidTest/AndroidManifest.xml.
     */
    public static class NoWindowManagerActivity extends Activity {
        static final String LOOKUP_FAILURE = "WindowManager lookup failed";

        // Off until the activity is up: the framework itself needs the WindowManager to build the
        // activity's window, so withholding it from the start would break the launch.
        volatile boolean withholdWindowManager = false;
        volatile boolean failWindowManagerLookup = false;

        @Override
        public Object getSystemService(@NonNull String name) {
            if (failWindowManagerLookup && Context.WINDOW_SERVICE.equals(name)) {
                throw new IllegalStateException(LOOKUP_FAILURE);
            }
            if (withholdWindowManager && Context.WINDOW_SERVICE.equals(name)) {
                return null;
            }
            return super.getSystemService(name);
        }
    }

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
        Countly.sharedInstance().halt();

        CountlyConfig config = TestUtils.createBaseConfig();
        Countly.sharedInstance().init(config);
    }

    @After
    public void tearDown() {
        if (overlay != null && scenario != null) {
            try {
                scenario.onActivity(activity -> overlay.destroy());
            } catch (Exception ignored) {
            }
            overlay = null;
        }
        overlay = null;
        // Destroy every overlay this test created, not just the one the `overlay` field happens to hold:
        // each one registered process-global orientation and activity-lifecycle callbacks in its
        // constructor, and any that survives keeps receiving events for the rest of the instrumentation
        // process, perturbing later classes that assert exact request-queue contents. destroy() is
        // idempotent, so overlays a test already released are unaffected.
        if (!createdOverlays.isEmpty()) {
            final List<ContentOverlayView> stranded = new ArrayList<>(createdOverlays);
            createdOverlays.clear();
            try {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    for (ContentOverlayView view : stranded) {
                        try {
                            view.destroy();
                        } catch (Exception ignored) {
                        }
                    }
                });
            } catch (Exception ignored) {
            }
        }
        if (scenario != null) {
            try {
                scenario.close();
            } catch (Exception ignored) {
            }
            scenario = null;
        }
        TestUtils.getCountlyStore().clear();
        Countly.sharedInstance().halt();
    }

    // ===================== Helpers =====================

    private ContentOverlayView createOverlay(Activity activity) {
        return createOverlay(activity, null, null);
    }

    private ContentOverlayView createOverlay(Activity activity,
        @Nullable ContentCallback callback, @Nullable Runnable onClose) {
        return createOverlay(activity, callback, onClose, NO_EXTERNAL_BROWSER);
    }

    private ContentOverlayView createOverlay(Activity activity,
        @Nullable ContentCallback callback, @Nullable Runnable onClose,
        @Nullable ContentUrlHandler contentUrlHandler) {
        TransparentActivityConfig portrait = new TransparentActivityConfig(0, 0, 300, 500);
        portrait.url = "about:blank";
        portrait.useSafeArea = false;

        TransparentActivityConfig landscape = new TransparentActivityConfig(0, 0, 500, 300);
        landscape.url = "about:blank";
        landscape.useSafeArea = false;

        ContentOverlayView created = new ContentOverlayView(
            Countly.sharedInstance(), activity, portrait, landscape,
            activity.getResources().getConfiguration().orientation,
            callback,
            onClose != null ? onClose : () -> {
            },
            null,
            contentUrlHandler
        );
        //Every ContentOverlayView constructor registers process-global orientation and activity-lifecycle
        //callbacks, so one that is never destroyed keeps receiving events for the rest of the instrumentation
        //process and perturbs later test classes that assert exact request-queue contents. Most tests here
        //keep their overlay in a local, which tearDown can not see, so track them all centrally.
        createdOverlays.add(created);
        return created;
    }

    private Object getField(String fieldName) throws Exception {
        Field field = ContentOverlayView.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(overlay);
    }

    private WindowManager.LayoutParams invokeCreateWindowParams(
        Activity activity, TransparentActivityConfig config) throws Exception {
        Method method = ContentOverlayView.class.getDeclaredMethod(
            "createWindowParams", Activity.class, TransparentActivityConfig.class);
        method.setAccessible(true);
        return (WindowManager.LayoutParams) method.invoke(overlay, activity, config);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invokeSplitQuery(String url) throws Exception {
        Method method = ContentOverlayView.class.getDeclaredMethod("splitQuery", String.class);
        method.setAccessible(true);
        return (Map<String, Object>) method.invoke(overlay, url);
    }

    /**
     * Launches the test activity, runs the given action on the main thread,
     * and stores the scenario for cleanup.
     */
    private void withActivity(ActivityAction action) {
        scenario = ActivityScenario.launch(OverlayTestActivity.class);
        scenario.onActivity(action::run);
    }

    @FunctionalInterface
    interface ActivityAction {
        void run(Activity activity);
    }

    // ===================== contentUrlHandler =====================

    /**
     * When a content URL handler is set and returns true, startSafeExternalIntent hands the URL to
     * it and short-circuits before dispatching an ACTION_VIEW intent (so the app can route its own
     * deep link).
     */
    @Test
    public void startSafeExternalIntent_contentUrlHandler_takesOverAndSkipsIntent() {
        withActivity(activity -> {
            final String[] captured = { null };
            ContentUrlHandler handler = url -> {
                captured[0] = url;
                return true; // app handled it -> SDK must not dispatch an intent
            };
            overlay = createOverlay(activity, null, null, handler);
            try {
                Method m = ContentOverlayView.class.getDeclaredMethod("startSafeExternalIntent", String.class);
                m.setAccessible(true);
                m.invoke(overlay, "myapp://deeplink/screen?id=42");
            } catch (Exception e) {
                Assert.fail("startSafeExternalIntent invoke failed: " + e);
            }
            // Handler received the URL; returning true short-circuits before the ACTION_VIEW intent.
            Assert.assertEquals("myapp://deeplink/screen?id=42", captured[0]);
        });
    }

    // ===================== contentUrlAction — URL Parsing & Routing =====================

    /**
     * Valid event action URL is recognized and returns true.
     * Tests splitQuery parsing of JSON array in "event" parameter.
     */
    @Test
    public void contentUrlAction_eventAction_returnsTrue() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"test_key\",\"sg\":{\"color\":\"blue\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Event with "segmentation" field (alternative to "sg") is parsed.
     */
    @Test
    public void contentUrlAction_eventWithSegmentationField_returnsTrue() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"click\",\"segmentation\":{\"button\":\"submit\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * A content event is recorded with the global content segmentation underneath its own entries.
     * When the merged map is over the segmentation limit, the global entries are dropped first, even
     * one that shares a key with the event and was put in first.
     */
    @Test
    public void contentUrlAction_eventAction_addsGlobalContentSegmentation() {
        Countly.sharedInstance().halt();
        CountlyConfig config = TestUtils.createBaseConfig();
        config.sdkInternalLimits.setMaxSegmentationValues(3);
        Countly.sharedInstance().init(config);
        EventProvider ep = TestUtils.setEventProviderToMock(Countly.sharedInstance(), mock(EventProvider.class));

        Map<String, Object> globalSegmentation = new LinkedHashMap<>();
        globalSegmentation.put("color", "global");
        globalSegmentation.put("screen", "home");
        globalSegmentation.put("tier", "gold");
        Countly.sharedInstance().contents().setGlobalContentSegmentation(globalSegmentation);

        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"test_key\",\"sg\":{\"color\":\"blue\",\"button\":\"buy\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });

        verify(ep).recordEventInternal("test_key", TestUtils.map("tier", "gold", "color", "blue", "button", "buy"), 1, 0, 0, null, null);
    }

    /**
     * A content event keeps the duration the page sent with it ("dur", in seconds): how long a message
     * was on screen, or how long a survey took. An event without one, or with a negative one, is
     * recorded without a duration.
     */
    @Test
    public void contentUrlAction_eventAction_keepsTheDurationThePageSent() {
        EventProvider ep = TestUtils.setEventProviderToMock(Countly.sharedInstance(), mock(EventProvider.class));

        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"[CLY]_content_interacted\",\"dur\":12,\"segmentation\":{\"dismissed\":1}},"
                + "{\"key\":\"[CLY]_survey\",\"dur\":7.5,\"sg\":{\"answered\":1}},"
                + "{\"key\":\"no_duration\",\"sg\":{\"a\":1}},"
                + "{\"key\":\"negative_duration\",\"dur\":-3,\"sg\":{\"b\":1}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });

        verify(ep).recordEventInternal("[CLY]_content_interacted", TestUtils.map("dismissed", 1), 1, 0, 12, null, null);
        verify(ep).recordEventInternal("[CLY]_survey", TestUtils.map("answered", 1), 1, 0, 7.5, null, null);
        verify(ep).recordEventInternal("no_duration", TestUtils.map("a", 1), 1, 0, 0, null, null);
        verify(ep).recordEventInternal("negative_duration", TestUtils.map("b", 1), 1, 0, 0, null, null);
    }

    /**
     * Multiple events in a single JSON array are all processed without error.
     */
    @Test
    public void contentUrlAction_multipleEvents_returnsTrue() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"e1\",\"sg\":{\"k\":\"v1\"}},{\"key\":\"e2\",\"sg\":{\"k\":\"v2\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Malformed "event" JSON must not crash. When the payload fails to validate, splitQuery stores
     * it as a raw String (not a JSONArray) and still routes action=event to eventAction. eventAction
     * must guard the cast instead of letting a ClassCastException propagate out of
     * shouldOverrideUrlLoading. The URL is still a consumed countly action URL (returns true) and
     * simply records nothing. Regression test for the unguarded (JSONArray) cast.
     */
    @Test
    public void contentUrlAction_malformedEventJson_doesNotThrow() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Truncated JSON array: new JSONArray(...) throws, so "event" is not stored as a JSONArray.
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event&event=[{\"key\":\"oops\"";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Same guard with reversed param order: a valid action=event verb paired with a malformed event
     * payload that appears before it. The event value lands in splitQuery's fallback prefix as a
     * String, so eventAction must not cast-crash.
     */
    @Test
    public void contentUrlAction_malformedEventJson_reversedOrder_doesNotThrow() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&event=[oops&action=event";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * resize_me action parses JSON and updates portrait/landscape configs.
     */
    @Test
    public void contentUrlAction_resizeMe_updatesConfig() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            float density = activity.getResources().getDisplayMetrics().density;

            String resizeJson = "{\"p\":{\"x\":5,\"y\":10,\"w\":200,\"h\":400},\"l\":{\"x\":10,\"y\":5,\"w\":400,\"h\":200}}";
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=resize_me&resize_me=" + resizeJson;
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));

            // Verify portrait config was updated with density scaling
            Assert.assertEquals((int) Math.ceil(5 * density), (int) overlay.configPortrait.x);
            Assert.assertEquals((int) Math.ceil(10 * density), (int) overlay.configPortrait.y);
            Assert.assertEquals((int) Math.ceil(200 * density), (int) overlay.configPortrait.width);
            Assert.assertEquals((int) Math.ceil(400 * density), (int) overlay.configPortrait.height);

            // Verify landscape config was updated with density scaling
            Assert.assertEquals((int) Math.ceil(10 * density), (int) overlay.configLandscape.x);
            Assert.assertEquals((int) Math.ceil(5 * density), (int) overlay.configLandscape.y);
            Assert.assertEquals((int) Math.ceil(400 * density), (int) overlay.configLandscape.width);
            Assert.assertEquals((int) Math.ceil(200 * density), (int) overlay.configLandscape.height);
        });
    }

    /**
     * close=1 in the URL triggers overlay close.
     */
    @Test
    public void contentUrlAction_closeAction_closesOverlay() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&close=1";
            overlay.contentUrlAction(url, overlay.webView);

            try {
                Assert.assertTrue("isClosed should be true", (Boolean) getField("isClosed"));
            } catch (Exception e) {
                Assert.fail("Failed to read isClosed: " + e);
            }
        });
    }

    /**
     * Combined action + close=1: both the event action and the close are executed.
     */
    @Test
    public void contentUrlAction_combinedEventAndClose_bothExecute() {
        AtomicBoolean closeCalled = new AtomicBoolean(false);

        withActivity(activity -> {
            overlay = createOverlay(activity, null, () -> closeCalled.set(true));
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"t\",\"sg\":{\"k\":\"v\"}}]&close=1";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });

        Assert.assertTrue("onClose should have been called", closeCalled.get());
    }

    /**
     * Unknown action type still returns true (it IS a valid countly action URL).
     */
    @Test
    public void contentUrlAction_unknownAction_returnsTrue() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=unknown_xyz";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * URL with wrong prefix (not COMM_URL) is not recognized — returns false.
     */
    @Test
    public void contentUrlAction_wrongPrefix_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = "https://example.com/?cly_x_action_event=1&action=event";
            Assert.assertFalse(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Missing cly_x_action_event parameter — returns false.
     */
    @Test
    public void contentUrlAction_missingActionFlag_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?action=event";
            Assert.assertFalse(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * cly_x_action_event=0 (not "1") — returns false.
     */
    @Test
    public void contentUrlAction_actionFlagNotOne_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=0&action=event";
            Assert.assertFalse(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    @Test
    public void contentUrlAction_nullUrl_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertFalse(overlay.contentUrlAction(null, overlay.webView));
        });
    }

    @Test
    public void contentUrlAction_nullWebView_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event";
            Assert.assertFalse(overlay.contentUrlAction(url, null));
        });
    }

    /**
     * After close(), contentUrlAction returns false (isClosed guard).
     */
    @Test
    public void contentUrlAction_whenClosed_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Save webView reference before close destroys it
            android.webkit.WebView wv = overlay.webView;
            overlay.close(new HashMap<>());

            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event";
            Assert.assertFalse(overlay.contentUrlAction(url, wv));
        });
    }

    // ===================== widgetUrlAction =====================

    /**
     * Widget close command triggers both close and the cancel runnable.
     */
    @Test
    public void widgetUrlAction_closeCommand_closesAndRunsCancel() {
        AtomicBoolean closeCalled = new AtomicBoolean(false);
        AtomicBoolean cancelCalled = new AtomicBoolean(false);

        withActivity(activity -> {
            overlay = createOverlay(activity, null, () -> closeCalled.set(true));
            overlay.setOnWidgetCancelRunnable(() -> cancelCalled.set(true));

            String url = Utils.COMM_URL + "/?cly_widget_command=1&close=1";
            Assert.assertTrue(overlay.widgetUrlAction(url, overlay.webView));
        });

        Assert.assertTrue("onClose should have been called", closeCalled.get());
        Assert.assertTrue("cancel runnable should have been called", cancelCalled.get());
    }

    /**
     * Non-widget URL returns false.
     */
    @Test
    public void widgetUrlAction_nonWidgetUrl_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?action=event";
            Assert.assertFalse(overlay.widgetUrlAction(url, overlay.webView));
        });
    }

    @Test
    public void widgetUrlAction_nullUrl_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertFalse(overlay.widgetUrlAction(null, overlay.webView));
        });
    }

    @Test
    public void widgetUrlAction_nullWebView_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertFalse(overlay.widgetUrlAction(null, null));
        });
    }

    // ===================== link parsing — query param preservation =====================

    /**
     * A link with a single query param is preserved intact (the raw, unencoded form the server
     * sends). Regression guard: previously the naive '&' split truncated it at the first '&'.
     */
    @Test
    public void splitQuery_linkWithSingleQueryParam_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?foo=bar";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertEquals("link", q.get("action"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A link whose own query string has MULTIPLE '&'-separated params keeps all of them. This is
     * the core fix: everything after "link=" is captured verbatim instead of being split on '&'.
     */
    @Test
    public void splitQuery_linkWithMultipleQueryParams_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?foo=bar&baz=qux&n=42";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                // The link's own params must NOT leak in as separate top-level entries.
                Assert.assertFalse(q.containsKey("baz"));
                Assert.assertFalse(q.containsKey("n"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A deeplink with query params (custom scheme) is preserved intact.
     */
    @Test
    public void splitQuery_deeplinkWithQueryParams_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "myapp://open?screen=home&id=42&ref=push";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * "event" appearing AFTER the link is separated out: the reserved marker is validated as JSON,
     * so it is peeled from the tail while the link (with its own query params) stays intact.
     */
    @Test
    public void splitQuery_eventAfterLink_separatedFromLink() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://x.com/p?a=b&c=d";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link
                    + "&event=[{\"key\":\"e\",\"sg\":{\"x\":\"y\"}}]";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertTrue(q.get("event") instanceof org.json.JSONArray);
                Assert.assertEquals("e", ((org.json.JSONArray) q.get("event")).getJSONObject(0).getString("key"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A "&event=" that appears inside the link but does NOT validate as JSON is treated as ordinary
     * link text (not a real param) and stays part of the link.
     */
    @Test
    public void splitQuery_invalidReservedMarkerInLink_staysInLink() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://x.com/p?a=b&event=notjson";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertFalse(q.containsKey("event"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A decoded "event" JSON whose segmentation value literally contains "&close=1" is parsed whole:
     * the inner "&close=" fails close validation, so it is absorbed into the JSON value rather than
     * being mistaken for a real close param.
     */
    @Test
    public void splitQuery_eventJsonContainingReservedText_parsedWhole() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                    + "&event=[{\"key\":\"k\",\"sg\":{\"u\":\"a&close=1\"}}]";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertTrue(q.get("event") instanceof org.json.JSONArray);
                Assert.assertEquals("a&close=1",
                    ((org.json.JSONArray) q.get("event")).getJSONObject(0).getJSONObject("sg").getString("u"));
                Assert.assertFalse(q.containsKey("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A link with no query params still works (no "link=" trailing content edge case).
     */
    @Test
    public void splitQuery_linkWithoutQueryParams_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/landing";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Non-regression: an "event" JSON value (already decoded by the WebView client) is parsed into a
     * JSONArray. The event does not co-occur with a link, so the whole query splits cleanly.
     */
    @Test
    public void splitQuery_eventValue_parsed() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                    + "&event=[{\"key\":\"test_key\",\"sg\":{\"color\":\"blue\"}}]";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertTrue(q.get("event") instanceof org.json.JSONArray);
                org.json.JSONArray arr = (org.json.JSONArray) q.get("event");
                Assert.assertEquals("test_key", arr.getJSONObject(0).getString("key"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * When a "close" flag is appended after a link (with the link carrying its own query params),
     * the link is preserved intact AND the trailing close flag is peeled off and parsed separately
     * rather than being swallowed into the link value.
     */
    @Test
    public void splitQuery_linkWithTrailingClose_separatesLinkAndClose() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?foo=bar&baz=qux";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link + "&close=1";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertEquals("1", q.get("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * "close" may also precede the link. In that case it stays in the head and is parsed normally,
     * while the link (with its own query params) is still captured intact.
     */
    @Test
    public void splitQuery_closeBeforeLink_separatesLinkAndClose() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?foo=bar&baz=qux";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&close=1&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertEquals("1", q.get("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Documented reserved-name limitation: because "close" is a reserved param, a link that itself
     * ends with "&close=1" (a valid close value) has that segment consumed as the close flag. The
     * link keeps everything up to it. Integrators are told these param names are reserved.
     */
    @Test
    public void splitQuery_linkEndingInReservedClose_consumedAsFlag() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=https://x.com?a=b&c=d&close=1&close=1";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals("https://x.com?a=b&c=d", q.get("link"));
                Assert.assertEquals("1", q.get("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A trailing "close=0" after a link is also peeled off (link kept open).
     */
    @Test
    public void splitQuery_linkWithTrailingCloseZero_separatesLinkAndClose() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?a=1&b=2";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link + "&close=0";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertEquals("0", q.get("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * End-to-end: a link action with query params AND a trailing close is recognized (returns true),
     * dispatches the external intent, and closes the overlay.
     */
    @Test
    public void contentUrlAction_linkWithQueryParamsAndClose_closesOverlay() {
        AtomicBoolean closeCalled = new AtomicBoolean(false);
        withActivity(activity -> {
            overlay = createOverlay(activity, null, () -> closeCalled.set(true));
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link"
                + "&link=https://example.com/path?foo=bar&baz=qux&close=1";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
        Assert.assertTrue("overlay should close when close=1 trails the link", closeCalled.get());
    }

    /**
     * End-to-end: a link action with query params (no close) is recognized and handled (returns
     * true), and does not throw while dispatching the external intent.
     */
    @Test
    public void contentUrlAction_linkWithQueryParams_returnsTrue() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link"
                + "&link=https://example.com/path?foo=bar&baz=qux";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * A link fragment ("#...") is preserved verbatim.
     */
    @Test
    public void splitQuery_linkWithFragment_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/path?a=b#section";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A link containing more than one "?" is preserved verbatim (the "?" characters after the first
     * are part of the link value, not new query separators).
     */
    @Test
    public void splitQuery_linkWithRepeatedQuestionMark_preserved() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://example.com/p?a=b?c=d";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * All three of link, event and close in one URL are each separated correctly, with the link
     * (carrying its own query params) kept intact.
     */
    @Test
    public void splitQuery_linkEventAndClose_allSeparated() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://x.com/p?a=b&c=d";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link
                    + "&event=[{\"key\":\"e\"}]&close=1";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertEquals("1", q.get("close"));
                Assert.assertTrue(q.get("event") instanceof org.json.JSONArray);
                Assert.assertEquals("e", ((org.json.JSONArray) q.get("event")).getJSONObject(0).getString("key"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * A "close" whose value is not "0"/"1" (e.g. "close=2") fails validation, so it is treated as
     * ordinary link text and absorbed into the link rather than parsed as the close flag.
     */
    @Test
    public void splitQuery_invalidCloseValue_staysInLink() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String link = "https://x.com/p?a=b&close=2";
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=" + link;
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals(link, q.get("link"));
                Assert.assertFalse(q.containsKey("close"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Documents the fallback: a schemeless link fails link validation (no URI scheme), so the whole
     * query falls back to the plain '&' split, which truncates a multi-param link. The server always
     * prepends "https://", so this is an edge case; the test pins the current behavior.
     */
    @Test
    public void splitQuery_schemelessLink_fallbackTruncates() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link=example.com/p?a=b&c=d";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals("example.com/p?a=b", q.get("link"));
                Assert.assertEquals("d", q.get("c"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    // ===================== Close & Destroy Lifecycle =====================

    /**
     * close() fires both the ContentCallback (with CLOSED status) and the onClose runnable.
     */
    @Test
    public void close_runsCallbacksAndCloseRunnable() {
        AtomicBoolean closeCalled = new AtomicBoolean(false);
        AtomicBoolean callbackCalled = new AtomicBoolean(false);
        AtomicReference<ContentStatus> callbackStatus = new AtomicReference<>();

        withActivity(activity -> {
            ContentCallback callback = (status, data) -> {
                callbackCalled.set(true);
                callbackStatus.set(status);
            };
            overlay = createOverlay(activity, callback, () -> closeCalled.set(true));
            overlay.close(new HashMap<>());
        });

        Assert.assertTrue("onClose should have been called", closeCalled.get());
        Assert.assertTrue("contentCallback should have been called", callbackCalled.get());
        Assert.assertEquals(ContentStatus.CLOSED, callbackStatus.get());
    }

    /**
     * Calling close() twice does not run callbacks a second time.
     */
    @Test
    public void close_isIdempotent() {
        AtomicInteger closeCount = new AtomicInteger(0);

        withActivity(activity -> {
            overlay = createOverlay(activity, null, closeCount::incrementAndGet);
            overlay.close(new HashMap<>());
            overlay.close(new HashMap<>()); // second call — should be no-op
        });

        Assert.assertEquals("onClose should be called exactly once", 1, closeCount.get());
    }

    /**
     * close() destroys the WebView (sets it to null).
     */
    @Test
    public void close_destroysWebView() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertNotNull("webView should exist before close", overlay.webView);
            overlay.close(new HashMap<>());
            Assert.assertNull("webView should be null after close", overlay.webView);
        });
    }

    /**
     * close() passes content data to the callback.
     */
    @Test
    public void close_passesContentDataToCallback() {
        AtomicReference<Map<String, Object>> receivedData = new AtomicReference<>();

        withActivity(activity -> {
            ContentCallback callback = (status, data) -> receivedData.set(data);
            overlay = createOverlay(activity, callback, () -> {
            });

            Map<String, Object> closeData = new HashMap<>();
            closeData.put("close", "1");
            closeData.put("action", "event");
            overlay.close(closeData);
        });

        Assert.assertNotNull("data should not be null", receivedData.get());
        Assert.assertEquals("1", receivedData.get().get("close"));
        Assert.assertEquals("event", receivedData.get().get("action"));
    }

    /**
     * destroy() nulls all internal references (memory leak prevention).
     * Verifies: webView, contentCallback, onCloseRunnable, onWidgetCancelRunnable,
     * currentHostActivity, windowManager, orientationCallback are all null.
     */
    @Test
    public void destroy_clearsAllReferences() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            overlay.setOnWidgetCancelRunnable(() -> {
            });
            overlay.destroy();

            Assert.assertNull("webView should be null", overlay.webView);
            try {
                Assert.assertNull("contentCallback", getField("contentCallback"));
                Assert.assertNull("onCloseRunnable", getField("onCloseRunnable"));
                Assert.assertNull("onWidgetCancelRunnable", getField("onWidgetCancelRunnable"));
                Assert.assertNull("currentHostActivity", getField("currentHostActivity"));
                Assert.assertNull("windowManager", getField("windowManager"));
                Assert.assertNull("orientationCallback", getField("orientationCallback"));
                Assert.assertTrue("isClosed should be true", (Boolean) getField("isClosed"));
            } catch (Exception e) {
                Assert.fail("Failed to verify destroy cleanup: " + e);
            }
        });
    }

    /**
     * destroy() reached off the main thread, as a halt on a worker thread does, must not touch the WebView there, which
     * throws. It moves itself to the main thread and releases the same references.
     */
    @Test
    public void destroy_offMainThread_runsOnTheMainThread() throws Exception {
        withActivity(activity -> overlay = createOverlay(activity));
        Assert.assertNotNull(overlay.webView);

        overlay.destroy();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        Assert.assertNull("webView should be null", overlay.webView);
        Assert.assertTrue("isClosed should be true", (Boolean) getField("isClosed"));
        Assert.assertNull("currentHostActivity", getField("currentHostActivity"));
        Assert.assertNull("windowManager", getField("windowManager"));
    }

    /**
     * destroy() does not crash when overlay was never attached to WindowManager.
     */
    @Test
    public void destroy_safeWhenNotAttached() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Don't attach — just destroy. Should not crash.
            overlay.destroy();
        });
    }

    // ===================== Configuration Selection =====================

    /**
     * Configs are stored correctly and match constructor inputs.
     */
    @Test
    public void configs_storedCorrectly() {
        withActivity(activity -> {
            TransparentActivityConfig portrait = new TransparentActivityConfig(10, 20, 300, 500);
            portrait.url = "about:blank";
            portrait.useSafeArea = false;

            TransparentActivityConfig landscape = new TransparentActivityConfig(30, 40, 500, 300);
            landscape.url = "about:blank";
            landscape.useSafeArea = false;

            overlay = new ContentOverlayView(
                Countly.sharedInstance(), activity, portrait, landscape,
                Configuration.ORIENTATION_PORTRAIT, null, () -> {
            }, null, null);

            // Note: setupConfig may modify width/height if < 1, but ours are > 0
            Assert.assertEquals(10, (int) overlay.configPortrait.x);
            Assert.assertEquals(20, (int) overlay.configPortrait.y);
            Assert.assertEquals(300, (int) overlay.configPortrait.width);
            Assert.assertEquals(500, (int) overlay.configPortrait.height);

            Assert.assertEquals(30, (int) overlay.configLandscape.x);
            Assert.assertEquals(40, (int) overlay.configLandscape.y);
            Assert.assertEquals(500, (int) overlay.configLandscape.width);
            Assert.assertEquals(300, (int) overlay.configLandscape.height);
        });
    }

    // ===================== WindowManager.LayoutParams =====================

    /**
     * Verifies TYPE_APPLICATION, correct flags, gravity, format, and dimensions.
     */
    @Test
    public void createWindowParams_correctTypeAndFlags() {
        withActivity(activity -> {
            overlay = createOverlay(activity);

            TransparentActivityConfig config = new TransparentActivityConfig(10, 20, 300, 500);
            config.useSafeArea = false;

            try {
                WindowManager.LayoutParams params = invokeCreateWindowParams(activity, config);

                Assert.assertEquals("Type should be TYPE_APPLICATION",
                    WindowManager.LayoutParams.TYPE_APPLICATION, params.type);

                // Expected base flags match the production set in createWindowParams:
                //   FLAG_NOT_FOCUSABLE + FLAG_WATCH_OUTSIDE_TOUCH let the host
                //   activity keep IME focus while still receiving outside-touch
                //   events the overlay routes back via dispatchTouchEvent.
                // FLAG_NOT_TOUCHABLE is added only while content is still loading
                // (gates touches until the WebView is visible). The test
                // constructs the overlay with about:blank and never waits for
                // afterPageFinished, so isContentLoaded stays false here.
                int expectedFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                Assert.assertEquals("Flags should match", expectedFlags, params.flags);

                Assert.assertEquals("Gravity should be TOP|START",
                    Gravity.TOP | Gravity.START, params.gravity);
                Assert.assertEquals("Format should be TRANSLUCENT",
                    PixelFormat.TRANSLUCENT, params.format);
                Assert.assertEquals("Width should match", 300, params.width);
                Assert.assertEquals("Height should match", 500, params.height);
                Assert.assertEquals("X should match", 10, params.x);
                Assert.assertEquals("Y should match", 20, params.y);
            } catch (Exception e) {
                Assert.fail("createWindowParams failed: " + e);
            }
        });
    }

    /**
     * When useSafeArea is true, x and y are adjusted by leftOffset and topOffset.
     */
    @Test
    public void createWindowParams_safeAreaOffsets_applied() {
        withActivity(activity -> {
            overlay = createOverlay(activity);

            TransparentActivityConfig config = new TransparentActivityConfig(10, 20, 300, 500);
            config.useSafeArea = true;
            config.topOffset = 50;
            config.leftOffset = 30;

            try {
                WindowManager.LayoutParams params = invokeCreateWindowParams(activity, config);
                Assert.assertEquals("X should include leftOffset", 10 + 30, params.x);
                Assert.assertEquals("Y should include topOffset", 20 + 50, params.y);
            } catch (Exception e) {
                Assert.fail("createWindowParams failed: " + e);
            }
        });
    }

    /**
     * In full screen too, x and y are adjusted by the offsets, where the reported area starts.
     */
    @Test
    public void createWindowParams_offsetsApplied_whenNotSafeArea() {
        withActivity(activity -> {
            overlay = createOverlay(activity);

            TransparentActivityConfig config = new TransparentActivityConfig(10, 20, 300, 500);
            config.useSafeArea = false;
            config.topOffset = 50;
            config.leftOffset = 30;

            try {
                WindowManager.LayoutParams params = invokeCreateWindowParams(activity, config);
                Assert.assertEquals("X should include leftOffset", 10 + 30, params.x);
                Assert.assertEquals("Y should include topOffset", 20 + 50, params.y);
            } catch (Exception e) {
                Assert.fail("createWindowParams failed: " + e);
            }
        });
    }

    /**
     * Zero offsets produce no adjustment even with useSafeArea=true.
     */
    @Test
    public void createWindowParams_zeroOffsets_noAdjustment() {
        withActivity(activity -> {
            overlay = createOverlay(activity);

            TransparentActivityConfig config = new TransparentActivityConfig(15, 25, 300, 500);
            config.useSafeArea = true;
            config.topOffset = 0;
            config.leftOffset = 0;

            try {
                WindowManager.LayoutParams params = invokeCreateWindowParams(activity, config);
                Assert.assertEquals("X unchanged with zero offset", 15, params.x);
                Assert.assertEquals("Y unchanged with zero offset", 25, params.y);
            } catch (Exception e) {
                Assert.fail("createWindowParams failed: " + e);
            }
        });
    }

    // ===================== Initial State =====================

    /**
     * After construction: webView exists, isClosed=false, orientationCallback registered.
     */
    @Test
    public void creation_setsCorrectInitialState() {
        withActivity(activity -> {
            overlay = createOverlay(activity);

            Assert.assertNotNull("webView should exist", overlay.webView);
            Assert.assertNotNull("configPortrait should exist", overlay.configPortrait);
            Assert.assertNotNull("configLandscape should exist", overlay.configLandscape);

            try {
                Assert.assertFalse("isClosed should be false", (Boolean) getField("isClosed"));
                Assert.assertNotNull("orientationCallback should be registered",
                    getField("orientationCallback"));
            } catch (Exception e) {
                Assert.fail("Failed to verify initial state: " + e);
            }
        });
    }

    /**
     * WebView starts INVISIBLE (becomes visible only after page load).
     */
    @Test
    public void creation_webViewStartsInvisible() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertEquals("WebView should start invisible",
                View.INVISIBLE, overlay.webView.getVisibility());
        });
    }

    // ===================== attachToActivity =====================

    /**
     * attachToActivity is a no-op after close() — does not add to window.
     */
    @Test
    public void attachToActivity_skipsWhenClosed() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            overlay.close(new HashMap<>());
            overlay.attachToActivity(activity);

            try {
                Assert.assertFalse("should not be added to window",
                    (Boolean) getField("isAddedToWindow"));
            } catch (Exception e) {
                Assert.fail("Failed to verify: " + e);
            }
        });
    }

    /**
     * attachToActivity adds the overlay to WindowManager.
     */
    @Test
    public void attachToActivity_addsToWindow() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            overlay.attachToActivity(activity);

            try {
                Assert.assertTrue("should be added to window",
                    (Boolean) getField("isAddedToWindow"));
                Assert.assertNotNull("windowManager should be set",
                    getField("windowManager"));
            } catch (Exception e) {
                Assert.fail("Failed to verify: " + e);
            }
        });
    }

    /**
     * Process-global presentation guard: only one content/feedback overlay may be presented at a
     * time across all instances. attachToActivity claims it, close() releases it, and the presenting
     * overlay is not "other" to itself (so it can still refresh in place).
     */
    @Test
    public void presentationGuard_isProcessGlobal_releasedOnClose() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            ContentOverlayView other = createOverlay(activity); // created but never attached

            overlay.attachToActivity(activity);
            Assert.assertTrue("attach claims the presentation guard", ContentOverlayView.isOverlayPresented());
            Assert.assertTrue("a different overlay must see one already presented", ContentOverlayView.isOtherOverlayPresented(other));
            Assert.assertFalse("the presenting overlay is not 'other' to itself", ContentOverlayView.isOtherOverlayPresented(overlay));

            overlay.close(null);
            Assert.assertFalse("close releases the guard", ContentOverlayView.isOverlayPresented());
            Assert.assertFalse(ContentOverlayView.isOtherOverlayPresented(other));

            // the constructor registers process-global orientation and lifecycle callbacks, so an
            // overlay that is never attached still has to be destroyed or it keeps receiving events
            // for the rest of the test run
            other.destroy();
        });
    }

    /**
     * The guard is claimed before the window attach, so an attach that then FAILS must hand it back.
     * Otherwise nothing ever releases it - the overlay was never shown, so no close()/destroy() follows -
     * and every later content and feedback overlay in the process is silently blocked for good.
     */
    @Test
    public void presentationGuard_isReleasedWhenTheWindowAttachFails() {
        ActivityScenario<NoWindowManagerActivity> brokenScenario = ActivityScenario.launch(NoWindowManagerActivity.class);
        try {
            brokenScenario.onActivity(activity -> {
                overlay = createOverlay(activity);
                ContentOverlayView other = createOverlay(activity); // created but never attached

                // measuring falls back to the display, then addToWindow finds no WindowManager after the guard was claimed
                activity.withholdWindowManager = true;
                overlay.attachToActivity(activity);

                Assert.assertFalse("a failed attach must not leave the process-global guard claimed",
                    ContentOverlayView.isOverlayPresented());
                Assert.assertFalse("an overlay that never attached must not block the next one",
                    ContentOverlayView.isOtherOverlayPresented(other));

                // Both overlays registered process-global callbacks in their constructors. tearDown cannot
                // reach either one - it destroys `overlay` only through the `scenario` field, and this test
                // runs in a locally scoped scenario - so release both here, while the host activity is
                // still alive and destroy() can remove a window on the main thread.
                other.destroy();
                overlay.destroy();
                overlay = null;
            });
        } finally {
            brokenScenario.close();
        }
    }

    /**
     * An attach that throws while measuring the window hands the guard back before rethrowing, so the
     * caller's error handling is unchanged and no later content or feedback overlay is blocked.
     */
    @Test
    public void presentationGuard_isReleasedWhenTheAttachThrows() {
        ActivityScenario<NoWindowManagerActivity> brokenScenario = ActivityScenario.launch(NoWindowManagerActivity.class);
        try {
            brokenScenario.onActivity(activity -> {
                overlay = createOverlay(activity);
                ContentOverlayView other = createOverlay(activity);

                activity.failWindowManagerLookup = true;
                try {
                    overlay.attachToActivity(activity);
                    Assert.fail("the failed WindowManager lookup must be rethrown");
                } catch (IllegalStateException expected) {
                    Assert.assertEquals(NoWindowManagerActivity.LOOKUP_FAILURE, expected.getMessage());
                } finally {
                    activity.failWindowManagerLookup = false;
                }

                Assert.assertFalse("a failed attach must not leave the process-global guard claimed",
                    ContentOverlayView.isOverlayPresented());
                Assert.assertFalse("an overlay that never attached must not block the next one",
                    ContentOverlayView.isOtherOverlayPresented(other));

                other.destroy();
                overlay.destroy();
                overlay = null;
            });
        } finally {
            brokenScenario.close();
        }
    }

    /**
     * When the presentation guard blocks a feedback widget, the developer's callback must still be
     * resolved. Every other early exit in the present path reports back, so a caller that awaits
     * onFinished/onClosed before continuing would otherwise wait forever.
     */
    @Test
    public void feedbackWidgetBlockedByPresentationGuard_reportsToTheDeveloperCallback() {
        withActivity(activity -> {
            // a foreign overlay holds the process-global guard
            overlay = createOverlay(activity);
            overlay.attachToActivity(activity);
            Assert.assertTrue(ContentOverlayView.isOverlayPresented());

            ModuleFeedback.CountlyFeedbackWidget widget = new ModuleFeedback.CountlyFeedbackWidget();
            widget.widgetId = "widgetBlockedByGuard";
            widget.type = ModuleFeedback.FeedbackWidgetType.survey;
            //a non-empty version takes the overlay path directly, with no preflight network call
            widget.widgetVersion = "1";

            final AtomicReference<String> reportedError = new AtomicReference<>(null);
            final AtomicBoolean finishedCalled = new AtomicBoolean(false);
            final AtomicBoolean closedCalled = new AtomicBoolean(false);

            Countly.sharedInstance().feedback().presentFeedbackWidget(widget, activity,
                new ModuleFeedback.FeedbackCallback() {
                    @Override public void onClosed() {
                        closedCalled.set(true);
                    }

                    @Override public void onFinished(String error) {
                        finishedCalled.set(true);
                        reportedError.set(error);
                    }
                });

            Assert.assertTrue("the blocked widget must report back to the developer callback", finishedCalled.get());
            Assert.assertNotNull("the callback must be told why the widget was not shown", reportedError.get());
            Assert.assertFalse("the widget was never shown, so it must not report as closed", closedCalled.get());
        });
    }

    /**
     * With certificate or public key pinning and an http server URL nothing is sent, the page of a feedback widget
     * included: the widget is not shown and the developer's callback is told why. The page of a widget with a version
     * is loaded without a request before it that could be refused.
     */
    @Test
    public void feedbackWidget_pinningWithHttpUrl_pageIsNotLoaded() throws Exception {
        for (final boolean publicKeyPins : new boolean[] { false, true }) {
            try (MockWebServer server = new MockWebServer()) {
                server.start();
                Countly.sharedInstance().halt();
                String[] pins = { "never parsed, the socket factory below takes their place" };
                CountlyConfig config = new CountlyConfig(TestUtils.getContext(), TestUtils.commonAppKey, "http://localhost:" + server.getPort())
                    .setCustomSSLSocketFactory((SSLSocketFactory) SSLSocketFactory.getDefault());
                Countly.sharedInstance().init(publicKeyPins ? config.enablePublicKeyPinning(pins) : config.enableCertificatePinning(pins));

                withActivity(activity -> {
                    ModuleFeedback.CountlyFeedbackWidget widget = new ModuleFeedback.CountlyFeedbackWidget();
                    widget.widgetId = "widgetRefusedByPinning";
                    widget.type = ModuleFeedback.FeedbackWidgetType.nps;
                    widget.widgetVersion = "1";
                    final List<String> reported = new ArrayList<>();

                    Countly.sharedInstance().feedback().presentFeedbackWidget(widget, activity, new ModuleFeedback.FeedbackCallback() {
                        @Override public void onClosed() {
                            reported.add("closed");
                        }

                        @Override public void onFinished(String error) {
                            reported.add(error);
                        }
                    });
                    overlay = Countly.sharedInstance().moduleFeedback.feedbackOverlay;

                    Assert.assertNull("the widget must not be shown", overlay);
                    Assert.assertEquals(1, reported.size());
                    Assert.assertTrue(reported.get(0), reported.get(0).contains("needs an https server URL"));
                });
                Assert.assertEquals(0, server.getRequestCount());
            }
        }
    }

    /**
     * An instance that sees no activity starts, neither through the Application class nor through manual onStart calls,
     * has nothing to reattach the overlay to the next activity, so the presentation ends with its host. An app that
     * calls onStart itself reattaches it, so there the overlay outlives its host, as on a rotation.
     */
    @Test
    public void hostDestroyed_closesTheOverlayOnlyWhenNothingCanReattachIt() throws Exception {
        for (final boolean manualOnStart : new boolean[] { false, true }) {
            Countly.sharedInstance().halt();
            Countly.sharedInstance().init(new CountlyConfig(TestUtils.getContext(), TestUtils.commonAppKey, TestUtils.commonURL)
                .setDeviceId("overlayHost").setLoggingEnabled(true));
            Assert.assertFalse(Countly.sharedInstance().applicationClassProvided);

            scenario = ActivityScenario.launch(OverlayTestActivity.class);
            scenario.onActivity(activity -> {
                if (manualOnStart) {
                    Countly.sharedInstance().onStart(activity);
                }
                overlay = createOverlay(activity);
                overlay.attachToActivity(activity);
            });
            scenario.close();
            scenario = null;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();

            Assert.assertEquals("closed when nothing reattaches it, manual onStart:[" + manualOnStart + "]", !manualOnStart, getField("isClosed"));
            Assert.assertEquals(manualOnStart, ContentOverlayView.isOverlayPresented());

            final ContentOverlayView shown = overlay;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(shown::destroy);
            Assert.assertFalse(ContentOverlayView.isOverlayPresented());
        }
    }

    /**
     * A teardown on another thread stops the instance before the overlay's destroy reaches the main thread. A tap on an
     * event action in that window finds no running instance and is ignored instead of crashing the app.
     */
    @Test
    public void eventActionAfterTheInstanceStopped_isIgnored() {
        withActivity(activity -> overlay = createOverlay(activity));
        Countly.sharedInstance().halt();

        final String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event&event=[{\"key\":\"t\",\"sg\":{\"k\":\"v\"}}]";
        scenario.onActivity(activity -> Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView)));
        Assert.assertEquals(0, TestUtils.getCountlyStore().getEventQueueSize());
    }

    /**
     * Calling attachToActivity with the same activity twice is safe (idempotent).
     */
    @Test
    public void attachToActivity_sameActivity_idempotent() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            overlay.attachToActivity(activity);
            // Second call with same activity should not crash
            overlay.attachToActivity(activity);

            try {
                Assert.assertTrue("should still be added to window",
                    (Boolean) getField("isAddedToWindow"));
            } catch (Exception e) {
                Assert.fail("Failed to verify: " + e);
            }
        });
    }

    // ===================== Size in the safe area =====================

    /**
     * A safe area window the server sizes to the whole safe area, which the SDK reports in whole dp
     * rounded down, still covers the whole safe area and leaves no strip of it uncovered.
     */
    @Test
    public void safeArea_windowServerSizedToTheSafeAreaCoversIt() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            SafeAreaDimensions safeArea = SafeAreaCalculator.calculateSafeAreaDimensions(activity, new ModuleLog());
            boolean landscape = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            int safeWidth = landscape ? safeArea.landscapeWidth : safeArea.portraitWidth;
            int safeHeight = landscape ? safeArea.landscapeHeight : safeArea.portraitHeight;
            float density = activity.getResources().getDisplayMetrics().density;
            int serverWidth = serverLength(AREA_IN_DP, safeWidth, density);
            int serverHeight = serverLength(AREA_IN_DP, safeHeight, density);
            Assume.assumeTrue("the safe area is a whole number of dp on this screen, so no strip can show", serverWidth < safeWidth || serverHeight < safeHeight);

            TransparentActivityConfig config = new TransparentActivityConfig(0, 0, serverWidth, serverHeight);
            config.useSafeArea = true;
            try {
                TransparentActivityConfig placed = invokeSetupConfig(activity, config);
                Assert.assertEquals("the window's size, server size " + serverWidth + "x" + serverHeight, safeWidth + "x" + safeHeight, placed.width + "x" + placed.height);
            } catch (Exception e) {
                Assert.fail("setupConfig failed: " + e);
            }
        });
    }

    /**
     * Calls the overlay's setupConfig, which turns the server's config into the one the window is placed with.
     * @param context the context the overlay measures the screen with
     * @param config the server's config
     * @return the config the window is placed with
     */
    private TransparentActivityConfig invokeSetupConfig(Context context, TransparentActivityConfig config) throws Exception {
        Method method = ContentOverlayView.class.getDeclaredMethod("setupConfig", Context.class, TransparentActivityConfig.class);
        method.setAccessible(true);
        return (TransparentActivityConfig) method.invoke(overlay, context, config);
    }

    // ===================== Placement in full screen =====================

    /** A cutout overlay every emulator image has, which puts a tall notch on the upright top side. */
    private static final String EMULATED_CUTOUT = "com.android.internal.display.cutout.emulation.tall";

    /**
     * Held sideways with the display cutout on the left, a full screen window starts as far from the
     * cutout's edge as the server put it from the left edge of the area the SDK reported, which leaves the
     * cutout out, and not from the screen's corner.
     */
    @Test
    public void fullScreen_landscape_windowStartsWhereTheReportedAreaStarts() throws Exception {
        assertPlacedInReportedArea(true, 0.05f, 0.1f, 0.8f, 0.6f);
    }

    /**
     * Upright, with the display cutout on top, a full screen window starts as far below the cutout as the
     * server put it from the top edge of the area the SDK reported.
     */
    @Test
    public void fullScreen_portrait_windowStartsWhereTheReportedAreaStarts() throws Exception {
        assertPlacedInReportedArea(false, 0.1f, 0.05f, 0.6f, 0.8f);
    }

    /** A full screen window the SDK sizes itself covers exactly the area the SDK reported. */
    @Test
    public void fullScreen_landscape_windowSizedBySdkCoversTheReportedArea() throws Exception {
        assertPlacedInReportedArea(true, 0, 0, 0, 0);
    }

    /**
     * A full screen window the server sizes to the whole reported area, which the SDK reports in whole dp
     * rounded down, still covers the whole area and leaves no strip of the screen uncovered.
     */
    @Test
    public void fullScreen_landscape_windowServerSizedToTheReportedAreaCoversIt() throws Exception {
        assertPlacedInReportedArea(true, 0, 0, AREA_IN_DP, AREA_IN_DP);
    }

    /** Stands for the reported area's length in whole dp, turned back into pixels as the SDK does with the server's size. */
    private static final float AREA_IN_DP = -1f;

    /**
     * Shows a full screen overlay over a host turned one way, on a display with a cutout, and checks the
     * overlay window's place and size on the screen against the area the SDK reports to the server: the
     * window bounds without the display cutout. The server's place and size are given as shares of the
     * reported area, so the window fits on any screen and Android never moves it back inside.
     * @param landscape true to turn the host sideways
     * @param x the server's x as a share of the area's width
     * @param y the server's y as a share of the area's height
     * @param width the server's width as a share of the area's width, 0 for the SDK to size the window, or AREA_IN_DP
     * @param height the server's height as a share of the area's height, 0 for the SDK to size the window, or AREA_IN_DP
     */
    private void assertPlacedInReportedArea(boolean landscape, float x, float y, float width, float height) throws Exception {
        Assume.assumeTrue("the reported area is read from window metrics from API 30", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        boolean emulated = ensureDisplayCutout();
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, landscape);

            AtomicReference<Insets> cutout = new AtomicReference<>();
            AtomicReference<Rect> area = new AtomicReference<>();
            AtomicReference<String> reported = new AtomicReference<>();
            AtomicReference<Float> density = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                WindowMetrics metrics = host.getWindowManager().getCurrentWindowMetrics();
                Insets insets = metrics.getWindowInsets().getInsets(WindowInsets.Type.displayCutout());
                cutout.set(insets);
                area.set(new Rect(insets.left, insets.top, metrics.getBounds().width() - insets.right, metrics.getBounds().height() - insets.bottom));
                DisplayMetrics sent = UtilsDevice.getDisplayMetrics(host.getApplicationContext());
                reported.set(sent.widthPixels + "x" + sent.heightPixels);
                density.set(sent.density);
            });
            Assert.assertEquals("the area the SDK reports", area.get().width() + "x" + area.get().height(), reported.get());
            Assert.assertTrue("the display cutout is not on the side under test: " + cutout.get(), landscape ? cutout.get().left > 0 : cutout.get().top > 0);

            int serverX = Math.round(x * area.get().width());
            int serverY = Math.round(y * area.get().height());
            int serverWidth = serverLength(width, area.get().width(), density.get());
            int serverHeight = serverLength(height, area.get().height(), density.get());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                TransparentActivityConfig config = new TransparentActivityConfig(serverX, serverY, serverWidth, serverHeight);
                config.url = "about:blank";
                overlay = new ContentOverlayView(Countly.sharedInstance(), host, config, config.copy(),
                    host.getResources().getConfiguration().orientation, null, () -> {
                }, null, NO_EXTERNAL_BROWSER);
                createdOverlays.add(overlay);
                overlay.attachToActivity(host);
            });

            String expected = "at " + (area.get().left + serverX) + "," + (area.get().top + serverY) + " size "
                + (serverWidth < 1 || width == AREA_IN_DP ? area.get().width() : serverWidth) + "x" + (serverHeight < 1 || height == AREA_IN_DP ? area.get().height() : serverHeight);
            boolean placed = waitOnMain(5_000, () -> expected.equals(overlayOnScreen()));
            AtomicReference<String> actual = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> actual.set(overlayOnScreen()));
            Assert.assertTrue("the overlay window is " + actual.get() + ", expected " + expected + " (server size " + serverWidth + "x" + serverHeight
                + ") in the reported area " + reported.get(), placed);
        } finally {
            if (emulated) {
                removeEmulatedCutout();
            }
        }
    }

    /**
     * The length the server gives a window, in pixels.
     * @param share the share of the area's length, 0 for the SDK to size the window, or AREA_IN_DP
     * @param areaLength the reported area's length in pixels
     * @param density the display density
     * @return the length in pixels, 0 when the SDK sizes the window
     */
    private static int serverLength(float share, int areaLength, float density) {
        if (share == AREA_IN_DP) {
            return Math.round((int) Math.floor(areaLength / density) * density);
        }
        return Math.round(share * areaLength);
    }

    /**
     * Turns the emulated display cutout off again and waits until the display has none, so a failing
     * test never leaves the cutout on the emulator for the tests after it.
     */
    private static void removeEmulatedCutout() throws Exception {
        shell("cmd overlay disable " + EMULATED_CUTOUT);
        long end = SystemClock.uptimeMillis() + 10_000;
        while (displayCutout() != null && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(100);
        }
        Assert.assertNull("the display kept the cutout of " + EMULATED_CUTOUT, displayCutout());
    }

    /**
     * The overlay's place and size on the screen.
     * @return "at X,Y size WxH" in pixels
     */
    private String overlayOnScreen() {
        int[] at = new int[2];
        overlay.getLocationOnScreen(at);
        return "at " + at[0] + "," + at[1] + " size " + overlay.getWidth() + "x" + overlay.getHeight();
    }

    /**
     * Gives the display the emulator's tall cutout when it has no cutout of its own, and waits until the
     * display has it.
     * @return true when the emulated cutout was turned on, so the caller turns it off again
     */
    private static boolean ensureDisplayCutout() throws Exception {
        if (displayCutout() != null) {
            return false;
        }
        shell("cmd overlay enable " + EMULATED_CUTOUT);
        long end = SystemClock.uptimeMillis() + 10_000;
        while (displayCutout() == null && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(100);
        }
        Assert.assertNotNull("the display got no cutout from " + EMULATED_CUTOUT, displayCutout());
        return true;
    }

    /**
     * The default display's cutout.
     * @return the cutout, or null when the display has none
     */
    @Nullable
    private static DisplayCutout displayCutout() {
        DisplayManager displays = (DisplayManager) InstrumentationRegistry.getInstrumentation().getTargetContext().getSystemService(Context.DISPLAY_SERVICE);
        return displays.getDisplay(Display.DEFAULT_DISPLAY).getCutout();
    }

    /**
     * Runs a shell command as the shell user and waits until it ends.
     * @param command the command
     */
    private static void shell(String command) throws Exception {
        try (ParcelFileDescriptor out = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
             FileInputStream in = new FileInputStream(out.getFileDescriptor())) {
            byte[] buffer = new byte[1024];
            while (in.read(buffer) != -1) {
                // drained, so the command has ended when the stream closes
            }
        }
    }

    // ===================== Rotation =====================

    /** How long the host window must go without a layout pass to count as settled. */
    private static final long HOST_QUIET_MS = 1_000;

    /**
     * A host that handles orientation changes itself, as the demo app's activities do, so rotating the
     * device keeps the activity and the overlay window and only lays the activity out again.
     * Declared in sdk/src/androidTest/AndroidManifest.xml.
     */
    public static class RotatingTestActivity extends Activity {
    }

    /**
     * The overlay follows its host into landscape and back when the application's configuration callback
     * arrives only after the host window has been laid out in the new orientation. The callback is held
     * back and delivered once the host has settled, so no later layout pass of the host comes after it.
     */
    @Test
    public void rotation_callbackAfterHostRelayout_overlayFollowsHost() throws Exception {
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, false);
            attachOverlay(host);
            Assert.assertEquals("the overlay size before rotating", "300x500", overlayWindowSize());
            ComponentCallbacks callback = holdBackConfigurationCallback();

            turnHost(host, true);
            deliverHostConfiguration(callback, host);
            Assert.assertTrue("the overlay size in landscape is " + overlayWindowSize(), waitForOverlaySize("500x300"));

            turnHost(host, false);
            deliverHostConfiguration(callback, host);
            Assert.assertTrue("the overlay size back in portrait is " + overlayWindowSize(), waitForOverlaySize("300x500"));
        }
    }

    /**
     * The overlay stays in portrait while its host does, and then follows the host into landscape, when the
     * application's configuration callback announces landscape before the host has it and an unrelated
     * layout pass of the host comes in between.
     */
    @Test
    public void rotation_callbackBeforeHostRelayout_overlayFollowsHost() throws Exception {
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, false);
            attachOverlay(host);
            ComponentCallbacks callback = holdBackConfigurationCallback();

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                Configuration landscape = new Configuration(host.getResources().getConfiguration());
                landscape.orientation = Configuration.ORIENTATION_LANDSCAPE;
                callback.onConfigurationChanged(landscape);
                host.getWindow().getDecorView().requestLayout();
            });
            awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
            Assert.assertEquals("the overlay size while the host is still in portrait", "300x500", overlayWindowSize());

            turnHost(host, true);
            Assert.assertTrue("the overlay size in landscape is " + overlayWindowSize(), waitForOverlaySize("500x300"));
        }
    }

    /**
     * Has the host ask for an orientation, which turns the display for it, and waits until the host has
     * settled in that orientation.
     * @param host the host activity
     * @param landscape true for landscape, false for portrait
     */
    private static void turnHost(Activity host, boolean landscape) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> host.setRequestedOrientation(
            landscape ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        awaitHostSettled(host, landscape ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT);
    }

    /**
     * The activity of a scenario.
     * @param rotating the scenario
     * @return its activity
     */
    private static Activity hostOf(ActivityScenario<RotatingTestActivity> rotating) {
        AtomicReference<Activity> host = new AtomicReference<>();
        rotating.onActivity(host::set);
        return host.get();
    }

    /**
     * Shows a new overlay over an activity.
     * @param host the activity
     */
    private void attachOverlay(Activity host) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            overlay = createOverlay(host);
            overlay.attachToActivity(host);
        });
    }

    /**
     * Unregisters the overlay's application configuration callback, so the test decides when the overlay
     * hears of a configuration change.
     * @return the callback, to deliver configurations to
     */
    private ComponentCallbacks holdBackConfigurationCallback() throws Exception {
        ComponentCallbacks callback = (ComponentCallbacks) getField("orientationCallback");
        Assert.assertNotNull("the overlay registered no configuration callback", callback);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(
            () -> overlay.getContext().getApplicationContext().unregisterComponentCallbacks(callback));
        return callback;
    }

    /**
     * Delivers the host's current configuration to a held back configuration callback.
     * @param callback the callback
     * @param host the host activity
     */
    private static void deliverHostConfiguration(ComponentCallbacks callback, Activity host) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(
            () -> callback.onConfigurationChanged(new Configuration(host.getResources().getConfiguration())));
    }

    /**
     * Waits until the host has an orientation, its window is laid out for it, and no layout pass has come
     * for a while, so nothing lays the host out again afterwards unless the test asks for it.
     * @param host the host activity
     * @param orientation the Configuration orientation to wait for
     */
    private static void awaitHostSettled(Activity host, int orientation) {
        View decor = host.getWindow().getDecorView();
        AtomicLong lastLayout = new AtomicLong(SystemClock.uptimeMillis());
        ViewTreeObserver.OnGlobalLayoutListener layouts = () -> lastLayout.set(SystemClock.uptimeMillis());
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> decor.getViewTreeObserver().addOnGlobalLayoutListener(layouts));
        try {
            boolean landscape = orientation == Configuration.ORIENTATION_LANDSCAPE;
            boolean settled = waitOnMain(20_000, () -> host.getResources().getConfiguration().orientation == orientation
                && (decor.getWidth() > decor.getHeight()) == landscape
                && !decor.isLayoutRequested()
                && SystemClock.uptimeMillis() - lastLayout.get() >= HOST_QUIET_MS);
            AtomicReference<String> state = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> state.set("orientation " + host.getResources().getConfiguration().orientation
                + ", window " + decor.getWidth() + "x" + decor.getHeight() + ", layout requested " + decor.isLayoutRequested()
                + ", last layout " + (SystemClock.uptimeMillis() - lastLayout.get()) + " ms ago"));
            Assert.assertTrue("the host did not settle in orientation " + orientation + ": " + state.get(), settled);
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> decor.getViewTreeObserver().removeOnGlobalLayoutListener(layouts));
        }
    }

    /**
     * The overlay window's size as WindowManager last laid it out.
     * @return the width and height in pixels, as "WxH"
     */
    private String overlayWindowSize() {
        AtomicReference<String> size = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) overlay.getLayoutParams();
            size.set(params.width + "x" + params.height);
        });
        return size.get();
    }

    /**
     * Waits until the overlay window has a size.
     * @param size the width and height in pixels, as "WxH"
     * @return true when the window had that size within three seconds
     */
    private boolean waitForOverlaySize(String size) {
        return waitOnMain(3_000, () -> {
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) overlay.getLayoutParams();
            return size.equals(params.width + "x" + params.height);
        });
    }

    /**
     * Waits until the overlay window covers an area. The page is told the area in whole dp, rounded, so the
     * window it asks for may end up to one pixel past the area's edge.
     * @param width the area's width in pixels
     * @param height the area's height in pixels
     * @return true when the window covered the area, by at most one pixel more each way, within three seconds
     */
    private boolean waitForOverlayCovering(int width, int height) {
        return waitOnMain(3_000, () -> {
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) overlay.getLayoutParams();
            return params.width >= width && params.width <= width + 1 && params.height >= height && params.height <= height + 1;
        });
    }

    /** A condition checked on the main thread. */
    @FunctionalInterface
    interface MainCondition {
        boolean holds();
    }

    /** A condition checked on the test thread. */
    @FunctionalInterface
    interface TestCondition {
        boolean holds();
    }

    /**
     * Checks a condition on the main thread every 100 ms until it holds.
     * @param timeoutMs how long to keep checking
     * @param condition the condition
     * @return true when it held within the time
     */
    private static boolean waitOnMain(long timeoutMs, MainCondition condition) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        AtomicBoolean held = new AtomicBoolean(false);
        while (SystemClock.uptimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> held.set(condition.holds()));
            if (held.get()) {
                return true;
            }
            SystemClock.sleep(100);
        }
        return false;
    }

    // ===================== Screen size =====================

    /**
     * When the host's screen changes size and keeps its orientation, as when a foldable folds or unfolds, the
     * overlay tells its page the new size and takes the size the page answers with. The host handles the change
     * itself, so the activity and the overlay window stay.
     */
    @Test
    public void screenResize_sameOrientation_hostKept_pageIsToldTheNewSize() throws Exception {
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, false);
            attachOverlay(host);
            recordResizeMessages();
            try {
                int widthDp = narrowDisplay(host);
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
                String told = waitForResizeMessage(widthDp);
                Assert.assertTrue("the page was not told the new width " + widthDp + " dp, it was told [" + told + "]", told.startsWith(widthDp + "x"));

                int heightDp = Integer.parseInt(told.substring(told.indexOf('x') + 1));
                answerResize(widthDp, heightDp);
                AtomicReference<DisplayMetrics> area = new AtomicReference<>();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> area.set(UtilsDevice.getDisplayMetrics(host)));
                Assert.assertTrue("the overlay size after the answer is " + overlayWindowSize() + ", expected it to cover the reported area "
                    + area.get().widthPixels + "x" + area.get().heightPixels, waitForOverlayCovering(area.get().widthPixels, area.get().heightPixels));
            } finally {
                shell("wm size reset");
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
            }
        }
    }

    /**
     * When the host's screen changes size and keeps its orientation, and the host is created again for it, the
     * overlay reattached to the new host tells its page the new size. The overlay is out of the window while
     * the host is created again, as the content module takes it out when its host stops, so only the reattach
     * can tell the page. The test creates the host again itself: Android does so only when the change crosses
     * a size the app has resources for.
     */
    @Test
    public void screenResize_sameOrientation_hostRecreated_pageIsToldTheNewSize() throws Exception {
        scenario = ActivityScenario.launch(OverlayTestActivity.class);
        AtomicReference<Activity> first = new AtomicReference<>();
        scenario.onActivity(activity -> {
            first.set(activity);
            overlay = createOverlay(activity);
            overlay.attachToActivity(activity);
        });
        recordResizeMessages();
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> overlay.detachFromWindow());
            int widthDp = narrowDisplay(first.get());
            scenario.recreate();
            AtomicReference<Activity> second = new AtomicReference<>();
            scenario.onActivity(second::set);
            Assert.assertNotSame("the host was not created again", first.get(), second.get());
            scenario.onActivity(activity -> overlay.attachToActivity(activity));
            String told = waitForResizeMessage(widthDp);
            Assert.assertTrue("the page was not told the new width " + widthDp + " dp, it was told [" + told + "]", told.startsWith(widthDp + "x"));
        } finally {
            shell("wm size reset");
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
    }

    /**
     * A feedback widget fills the screen. When the screen changes size and keeps its orientation, as when a
     * foldable folds or unfolds, the widget's window takes the new width without any answer from its page.
     */
    @Test
    public void feedbackWidget_screenResize_sameOrientation_fillsTheNewScreen() throws Exception {
        assertWidgetFollowsAResize(false);
    }

    /** As feedbackWidget_screenResize_sameOrientation_fillsTheNewScreen, for a widget kept inside the safe area. */
    @Test
    public void feedbackWidget_safeArea_screenResize_sameOrientation_fillsTheNewScreen() throws Exception {
        assertWidgetFollowsAResize(true);
    }

    /** A feedback widget follows its host into landscape and back, filling the area the SDK reports each way. */
    @Test
    public void feedbackWidget_rotation_fillsTheReportedArea() throws Exception {
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, false);
            attachWidget(host, false);
            for (boolean landscape : new boolean[] { true, false }) {
                turnHost(host, landscape);
                AtomicReference<DisplayMetrics> area = new AtomicReference<>();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> area.set(UtilsDevice.getDisplayMetrics(host)));
                String expected = area.get().widthPixels + "x" + area.get().heightPixels;
                Assert.assertTrue("the widget in " + (landscape ? "landscape" : "portrait") + " is " + overlayWindowSize() + ", expected " + expected,
                    waitForOverlaySize(expected));
            }
        }
    }

    /**
     * Shows a feedback widget over an upright host on a narrowed display, widens the display, as a foldable
     * unfolding, and narrows it again, as it folding, and checks that the widget's window is as wide as the
     * host's each time.
     * @param useSafeArea whether the widget stays inside the safe area
     */
    private void assertWidgetFollowsAResize(boolean useSafeArea) throws Exception {
        try (ActivityScenario<RotatingTestActivity> rotating = ActivityScenario.launch(RotatingTestActivity.class)) {
            Activity host = hostOf(rotating);
            turnHost(host, false);
            try {
                narrowDisplay(host);
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
                attachWidget(host, useSafeArea);
                Assert.assertTrue("the widget shown narrow is " + overlayWidth() + " wide, the host " + hostWidth(host), waitForWidgetAsWideAsHost(host));
                shell("wm size reset");
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
                Assert.assertTrue("the widget after widening is " + overlayWidth() + " wide, the host " + hostWidth(host), waitForWidgetAsWideAsHost(host));
                narrowDisplay(host);
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
                Assert.assertTrue("the widget after narrowing again is " + overlayWidth() + " wide, the host " + hostWidth(host), waitForWidgetAsWideAsHost(host));
            } finally {
                shell("wm size reset");
                awaitHostSettled(host, Configuration.ORIENTATION_PORTRAIT);
            }
        }
    }

    /**
     * Shows a feedback widget over an activity, configured the way the feedback module configures one.
     * @param host the activity
     * @param useSafeArea whether the widget stays inside the safe area
     */
    private void attachWidget(Activity host, boolean useSafeArea) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            overlay = new ContentOverlayView(Countly.sharedInstance(), host,
                ModuleFeedback.widgetConfig("about:blank", useSafeArea), ModuleFeedback.widgetConfig("about:blank", useSafeArea),
                host.getResources().getConfiguration().orientation, null, () -> {
            }, null, NO_EXTERNAL_BROWSER);
            createdOverlays.add(overlay);
            overlay.attachToActivity(host);
        });
    }

    /**
     * Waits until the overlay window is as wide as the host's window.
     * @param host the host activity
     * @return true when it was within three seconds
     */
    private boolean waitForWidgetAsWideAsHost(Activity host) {
        return waitOnMain(3_000, () -> ((WindowManager.LayoutParams) overlay.getLayoutParams()).width == host.getWindow().getDecorView().getWidth());
    }

    /** @return the overlay window's width as WindowManager last laid it out, in pixels */
    private int overlayWidth() {
        AtomicInteger width = new AtomicInteger();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> width.set(((WindowManager.LayoutParams) overlay.getLayoutParams()).width));
        return width.get();
    }

    /**
     * The host window's width.
     * @param host the host activity
     * @return the width in pixels
     */
    private static int hostWidth(Activity host) {
        AtomicInteger width = new AtomicInteger();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> width.set(host.getWindow().getDecorView().getWidth()));
        return width.get();
    }

    /**
     * Makes the display a quarter narrower, still upright, and waits until the host's configuration has the new
     * width.
     * @param host the host activity
     * @return the width the overlay is expected to tell its page, in dp
     */
    private static int narrowDisplay(Activity host) throws Exception {
        Point real = new Point();
        host.getWindowManager().getDefaultDisplay().getRealSize(real);
        int width = Math.min(real.x, real.y) * 3 / 4;
        int height = Math.max(real.x, real.y);
        int before = host.getResources().getConfiguration().screenWidthDp;
        float density = host.getResources().getDisplayMetrics().density;
        shell("wm size " + width + "x" + height);
        waitOnTest(10_000, () -> host.isDestroyed() || host.getResources().getConfiguration().screenWidthDp != before);
        return Math.round(width / density);
    }

    /** Has the overlay's page keep every resize message the SDK posts to it, as "WxH" in dp. */
    private void recordResizeMessages() {
        Assert.assertTrue("the overlay's page did not load", waitOnMain(5_000, () -> overlay.webView.getProgress() == 100));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> overlay.webView.evaluateJavascript(
            "window.clyResizes = []; window.addEventListener('message', function (m) {"
                + " if (m.data && m.data.type === 'resize') { window.clyResizes.push(m.data.width + 'x' + m.data.height); } });", null));
    }

    /**
     * Waits until the page has received a resize message for a width.
     * @param widthDp the width in dp
     * @return the last resize message the page received, "WxH" in dp, or "" when it received none
     */
    private String waitForResizeMessage(int widthDp) {
        AtomicReference<String> last = new AtomicReference<>("");
        waitOnTest(5_000, () -> {
            AtomicReference<String> value = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> overlay.webView.evaluateJavascript(
                "window.clyResizes.length ? window.clyResizes[window.clyResizes.length - 1] : ''", value::set));
            waitOnTest(1_000, () -> value.get() != null);
            String told = value.get() == null ? "" : value.get().replace("\"", "");
            last.set(told);
            return told.startsWith(widthDp + "x");
        });
        return last.get();
    }

    /**
     * Answers a resize the way the content page does: the size for both orientations, at the screen's corner.
     * @param widthDp the width in dp
     * @param heightDp the height in dp
     */
    private void answerResize(int widthDp, int heightDp) {
        String rect = "{\"x\":0,\"y\":0,\"w\":" + widthDp + ",\"h\":" + heightDp + "}";
        String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=resize_me&resize_me={\"p\":" + rect + ",\"l\":" + rect + "}";
        AtomicBoolean handled = new AtomicBoolean(false);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> handled.set(overlay.contentUrlAction(url, overlay.webView)));
        Assert.assertTrue("the overlay did not take the resize_me answer", handled.get());
    }

    /**
     * Checks a condition on the test thread every 100 ms until it holds.
     * @param timeoutMs how long to keep checking
     * @param condition the condition
     * @return true when it held within the time
     */
    private static boolean waitOnTest(long timeoutMs, TestCondition condition) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            if (condition.holds()) {
                return true;
            }
            SystemClock.sleep(100);
        }
        return false;
    }

    // ===================== Edge Cases =====================

    /**
     * Malformed event JSON does not crash — action still returns true
     * (the URL is recognized as a countly action even if JSON parsing fails).
     */
    @Test
    public void contentUrlAction_malformedEventJson_doesNotCrash() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event&event=not_valid_json";
            // Should return true (valid countly URL) but log a JSON parse error
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Malformed resize_me JSON does not crash.
     */
    @Test
    public void contentUrlAction_malformedResizeJson_doesNotCrash() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=resize_me&resize_me={broken}";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Empty event array is handled gracefully.
     */
    @Test
    public void contentUrlAction_emptyEventArray_doesNotCrash() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event&event=[]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * Event with missing segmentation data is skipped gracefully (no crash).
     */
    @Test
    public void contentUrlAction_eventMissingSegmentation_doesNotCrash() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"test_key\"}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    /**
     * URL with no query parameters after the prefix returns false
     * (splitQuery returns empty map, no cly_x_action_event key).
     */
    @Test
    public void contentUrlAction_noQueryParams_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/";
            Assert.assertFalse(overlay.contentUrlAction(url, overlay.webView));
        });
    }

    // ===================== Memory leak prevention (issue #556) =====================

    /**
     * Structural invariant: the overlay's View.mContext must not pin the
     * constructing Activity. The overlay outlives activity transitions, and
     * View.mContext can never be swapped after construction — if it's the
     * Activity, that Activity stays GC-pinned for the overlay's full lifetime.
     *
     * The exact context type is API-dependent (see ContentOverlayView#resolveOverlayContext):
     *   - Pre-API 30: Application context.
     *   - API 30+: createConfigurationContext from the Activity, a ContextImpl
     *     wrapper that holds an IBinder token, not the Activity instance, so
     *     GC isn't blocked. Required for StrictMode#detectIncorrectContextUse.
     *
     * In both cases, getApplicationContext() resolves to the same Application.
     * The test asserts both that the context is NOT the Activity and that it
     * routes back to the right Application — which is the actual leak-avoidance
     * contract independent of API level.
     */
    @Test
    public void constructor_usesApplicationContext_notActivity() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertNotSame(
                "ContentOverlayView.mContext must not be the constructing Activity — "
                    + "View.mContext can never be swapped, so binding it to an Activity leaks "
                    + "that Activity for the lifetime of the overlay.",
                activity, overlay.getContext());
            Assert.assertSame(
                "ContentOverlayView.mContext must resolve to the same Application as the "
                    + "constructing Activity (Application directly on <API 30, "
                    + "ConfigurationContext-of-Activity on API 30+).",
                activity.getApplicationContext(),
                overlay.getContext().getApplicationContext());
        });
    }

    /**
     * Same invariant for the embedded WebView. Even with the wrapper View not
     * pinning the Activity, a WebView constructed with the Activity directly
     * would still pin it via its own mContext. See
     * constructor_usesApplicationContext_notActivity for the API-level rationale.
     */
    @Test
    public void webView_usesApplicationContext_notActivity() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            Assert.assertNotNull("WebView should be created during construction", overlay.webView);
            Assert.assertNotSame(
                "ContentOverlayView's WebView.mContext must not be the constructing Activity.",
                activity, overlay.webView.getContext());
            Assert.assertSame(
                "ContentOverlayView's WebView.mContext must resolve to the same Application "
                    + "as the constructing Activity.",
                activity.getApplicationContext(),
                overlay.webView.getContext().getApplicationContext());
        });
    }

    // ===================== Plan verification (URL_EDGE_CASE_TESTS.md) — behavior gaps =====================
    // Empirically confirms plan behaviors that were not already covered by a dedicated test: actual
    // event recording, malformed-payload safety, routing/parsing edge cases, and content-URL-handler
    // fallthrough. (Scheme allow/deny decisions are covered in UtilsTests / CountlyWebViewClientTests /
    // FeedbackDialogWebViewClientTests; percent-decoding in CountlyWebViewClientTests.)

    private void invokeStartSafeExternalIntent(String url) {
        try {
            Method m = ContentOverlayView.class.getDeclaredMethod("startSafeExternalIntent", String.class);
            m.setAccessible(true);
            m.invoke(overlay, url);
        } catch (Exception e) {
            Assert.fail("startSafeExternalIntent must not propagate an exception: " + e);
        }
    }

    /** §1.1 A valid event action actually records the event with its segmentation. */
    @Test
    public void planEvent_validSingleEvent_isRecorded() {
        EventProvider ep = TestUtils.setEventProviderToMock(Countly.sharedInstance(), mock(EventProvider.class));
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Starting the test Activity makes ModuleViews record an incidental [CLY]_orientation
            // event; drop it so this verification is scoped to the overlay action under test.
            clearInvocations(ep);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"button_click\",\"sg\":{\"btn\":\"buy\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
        Map<String, Object> expected = new HashMap<>();
        expected.put("btn", "buy");
        TestUtils.validateRecordEventInternalMock(ep, "button_click", expected);
    }

    /** §1.2 When an event carries both "sg" and "segmentation", "sg" wins. */
    @Test
    public void planEvent_sgOverridesSegmentation_isRecorded() {
        EventProvider ep = TestUtils.setEventProviderToMock(Countly.sharedInstance(), mock(EventProvider.class));
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Starting the test Activity makes ModuleViews record an incidental [CLY]_orientation
            // event; drop it so this verification is scoped to the overlay action under test.
            clearInvocations(ep);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event"
                + "&event=[{\"key\":\"e1\",\"sg\":{\"a\":\"1\"},\"segmentation\":{\"b\":\"2\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
        Map<String, Object> expected = new HashMap<>();
        expected.put("a", "1"); // taken from sg, "segmentation" ignored
        TestUtils.validateRecordEventInternalMock(ep, "e1", expected);
    }

    /** §1.4 An event object missing "key" records nothing (get("key") throws, caught) and does not crash. */
    @Test
    public void planEvent_missingKey_recordsNothing() {
        EventProvider ep = TestUtils.setEventProviderToMock(Countly.sharedInstance(), mock(EventProvider.class));
        withActivity(activity -> {
            overlay = createOverlay(activity);
            // Starting the test Activity makes ModuleViews record an incidental [CLY]_orientation
            // event; drop it so this verification is scoped to the overlay action under test.
            clearInvocations(ep);
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=event&event=[{\"sg\":{\"a\":\"1\"}}]";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
        });
        TestUtils.validateRecordEventInternalMockInteractions(ep, 0);
    }

    /** §5.4 The sentinel host appearing twice yields an empty parse (pairs != 2) -> not handled. */
    @Test
    public void planRouting_sentinelTwice_emptyMapNotHandled() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&link="
                    + Utils.COMM_URL + "/?x=1";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertTrue("map must be empty when the sentinel appears twice", q.isEmpty());
                Assert.assertFalse(overlay.contentUrlAction(url, overlay.webView));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** §5/§6 An extra path segment before the query fuses into the key, so the marker is unrecognized. */
    @Test
    public void planRouting_extraPathSegment_markerNotRecognized() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/foo?cly_widget_command=1&close=1";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertNull("bare ?cly_widget_command must not be a key", q.get("?cly_widget_command"));
                Assert.assertFalse(overlay.widgetUrlAction(url, overlay.webView));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** §5.2 A query token with no '=' is skipped; surrounding params still parse. */
    @Test
    public void planRouting_tokenWithoutEquals_skipped() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            try {
                String url = Utils.COMM_URL + "/?cly_x_action_event=1&action=link&flagonly&link=https://example.com";
                Map<String, Object> q = invokeSplitQuery(url);
                Assert.assertEquals("link", q.get("action"));
                Assert.assertFalse("a bare token must not appear as a key", q.containsKey("flagonly"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** §5.5 On the content path the widget cancel runnable is never fired (only widgetUrlAction fires it). */
    @Test
    public void planRouting_contentPathDoesNotFireWidgetCancel() {
        AtomicBoolean cancelCalled = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);
        withActivity(activity -> {
            overlay = createOverlay(activity);
            overlay.setOnWidgetCancelRunnable(() -> cancelCalled.set(true));
            String url = Utils.COMM_URL + "/?cly_x_action_event=1&cly_widget_command=1&close=1";
            Assert.assertTrue(overlay.contentUrlAction(url, overlay.webView));
            try {
                closed.set((Boolean) getField("isClosed"));
            } catch (Exception e) {
                Assert.fail("read isClosed: " + e);
            }
        });
        Assert.assertTrue("overlay should be closed", closed.get());
        Assert.assertFalse("widget cancel must NOT fire on the content path", cancelCalled.get());
    }

    /** §6.10 A widget command value other than "1" is not handled. */
    @Test
    public void planWidget_commandValueNotOne_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?cly_widget_command=2&close=1";
            Assert.assertFalse(overlay.widgetUrlAction(url, overlay.webView));
        });
    }

    /** §6.16 Marker matching is case-sensitive: an uppercase command key is not recognized. */
    @Test
    public void planWidget_uppercaseKey_returnsFalse() {
        withActivity(activity -> {
            overlay = createOverlay(activity);
            String url = Utils.COMM_URL + "/?CLY_WIDGET_COMMAND=1&close=1";
            Assert.assertFalse(overlay.widgetUrlAction(url, overlay.webView));
        });
    }

    /** §8/handler A content URL handler returning false lets the SDK proceed; a denylisted scheme means
     * no dispatch and no crash, and the handler is consulted exactly once. */
    @Test
    public void planHandler_returnsFalse_fallsThroughNoCrash() {
        AtomicBoolean called = new AtomicBoolean(false);
        withActivity(activity -> {
            ContentUrlHandler handler = url -> {
                called.set(true);
                return false;
            };
            overlay = createOverlay(activity, null, null, handler);
            invokeStartSafeExternalIntent("file:///blocked");
        });
        Assert.assertTrue("handler must be consulted", called.get());
    }

    /** §8/handler A throwing content URL handler is caught; startSafeExternalIntent must not propagate it. */
    @Test
    public void planHandler_throws_caughtNoCrash() {
        withActivity(activity -> {
            ContentUrlHandler handler = url -> {
                throw new RuntimeException("handler boom");
            };
            overlay = createOverlay(activity, null, null, handler);
            invokeStartSafeExternalIntent("file:///blocked"); // reaching the next line proves it was caught
        });
    }
}
