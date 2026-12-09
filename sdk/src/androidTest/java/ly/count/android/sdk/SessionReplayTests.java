package ly.count.android.sdk;

import android.content.Context;
import android.graphics.Point;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SessionReplayTests {
    private Context context;
    private File directory;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        directory = new File(context.getCacheDir(), "session_replay_tests_" + System.nanoTime());
    }

    @After
    public void tearDown() {
        deleteRecursively(directory);
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    // Cutting text

    @Test
    public void cutTo_keepsShortTextWhole() {
        Assert.assertEquals("abc", SessionReplayRecorder.cutTo("abc", 3));
        Assert.assertEquals("", SessionReplayRecorder.cutTo("", 3));
    }

    @Test
    public void cutTo_cutsLongTextAtTheLimit() {
        Assert.assertEquals("abc", SessionReplayRecorder.cutTo("abcdef", 3));
    }

    @Test
    public void cutTo_neverSplitsACharacterMadeOfTwoCodeUnits() {
        // the emoji takes two code units, so a cut after the first one would leave half of it
        String text = "ab😀cd";
        Assert.assertEquals("ab", SessionReplayRecorder.cutTo(text, 3));
        Assert.assertEquals("ab😀", SessionReplayRecorder.cutTo(text, 4));
    }

    @Test
    public void maskedText_replacesEveryVisibleCharacterAndKeepsSpaces() {
        Assert.assertEquals("*** **\n**", SessionReplayRecorder.maskedText("abc de\nfg"));
        Assert.assertEquals("*", SessionReplayRecorder.maskedText("😀"));
    }

    @Test
    public void color_isEmptyForNoColorAndRgbOrRgbaOtherwise() {
        Assert.assertEquals("", SessionReplayRecorder.color(0x00FFFFFF, 1f));
        Assert.assertEquals("rgb(18, 175, 81)", SessionReplayRecorder.color(0xFF12AF51, 1f));
        Assert.assertEquals("rgba(0, 0, 0, 0.50)", SessionReplayRecorder.color(0x80000000, 1f));
    }

    // Settings of the server

    @Test
    public void resolve_usesDefaultsWithoutSettings() {
        SessionReplayController.Settings settings = SessionReplayController.Settings.resolve(null, false, 0);
        Assert.assertTrue(settings.enabled);
        Assert.assertEquals(1.0, settings.sampleRate, 0);
        Assert.assertEquals(40, settings.window);
        Assert.assertEquals(10, settings.after);
        Assert.assertEquals(300, settings.maxDuration);
        Assert.assertEquals(2_000_000, settings.maxBytes);
        Assert.assertEquals(10, settings.maxPerDay);
        Assert.assertTrue(settings.crashFatal);
        Assert.assertTrue(settings.crashNonfatal);
        Assert.assertFalse(settings.maskAllText);
        Assert.assertNull(settings.study);
    }

    @Test
    public void resolve_readsTheKeysOfTheServer() throws Exception {
        JSONObject server = new JSONObject("{\"rec\":false,\"rec_sr\":0.25,\"rec_w\":20,\"rec_a\":5,\"rec_md\":100,\"rec_mb\":1000,\"rec_pd\":3,\"rec_tcf\":false,\"rec_tcn\":0,"
            + "\"rec_te\":[\"purchase\"],\"rec_tv\":[\"Checkout\"],\"rec_mask\":\"strict\"}");
        SessionReplayController.Settings settings = SessionReplayController.Settings.resolve(server, false, 0);
        Assert.assertFalse(settings.enabled);
        Assert.assertEquals(0.25, settings.sampleRate, 0);
        Assert.assertEquals(20, settings.window);
        Assert.assertEquals(5, settings.after);
        Assert.assertEquals(100, settings.maxDuration);
        Assert.assertEquals(1000, settings.maxBytes);
        Assert.assertEquals(3, settings.maxPerDay);
        Assert.assertFalse(settings.crashFatal);
        Assert.assertFalse(settings.crashNonfatal);
        Assert.assertEquals("purchase", settings.events.getString(0));
        Assert.assertEquals("Checkout", settings.views.getString(0));
        Assert.assertTrue(settings.maskAllText);
    }

    @Test
    public void resolve_ignoresValuesOfTheWrongType() throws Exception {
        JSONObject server = new JSONObject("{\"rec_w\":\"many\",\"rec_te\":\"purchase\",\"rec_mask\":5,\"rec_st\":\"yes\"}");
        SessionReplayController.Settings settings = SessionReplayController.Settings.resolve(server, false, 0);
        Assert.assertEquals(40, settings.window);
        Assert.assertEquals(0, settings.events.length());
        Assert.assertFalse(settings.maskAllText);
        Assert.assertNull(settings.study);
    }

    @Test
    public void resolve_keepsTheDevelopersMaskingWhateverTheServerSays() throws Exception {
        SessionReplayController.Settings settings = SessionReplayController.Settings.resolve(new JSONObject("{\"rec_mask\":\"standard\"}"), true, 0);
        Assert.assertTrue(settings.maskAllText);
    }

    @Test
    public void resolve_keepsAStudyOnlyWhileItLasts() throws Exception {
        JSONObject server = new JSONObject("{\"rec_st\":{\"id\":\"s1\",\"until\":2000,\"md\":60,\"idle\":60}}");
        Assert.assertNotNull(SessionReplayController.Settings.resolve(server, false, 1000).study);
        Assert.assertNull(SessionReplayController.Settings.resolve(server, false, 2000).study);
        Assert.assertNull(SessionReplayController.Settings.resolve(new JSONObject("{\"rec_st\":{\"until\":2000}}"), false, 1000).study);
    }

    // Matching

    @Test
    public void sampleUnit_isTheSameForADeviceAndBetweenZeroAndOne() {
        double first = SessionReplayController.sampleUnit("device-1");
        Assert.assertEquals(first, SessionReplayController.sampleUnit("device-1"), 0);
        Assert.assertTrue(first >= 0 && first < 1);
        Assert.assertNotEquals(first, SessionReplayController.sampleUnit("device-2"), 0);
    }

    @Test
    public void matchesScopePattern_treatsAnAsteriskAsAnyText() {
        Assert.assertTrue(SessionReplayController.matchesScopePattern("Checkout", "Checkout"));
        Assert.assertTrue(SessionReplayController.matchesScopePattern("Checkout/Payment", "Checkout*"));
        Assert.assertTrue(SessionReplayController.matchesScopePattern("A.B", "*.B"));
        Assert.assertFalse(SessionReplayController.matchesScopePattern("CheckoutX", "Checkout"));
        Assert.assertFalse(SessionReplayController.matchesScopePattern("AxB", "A.B"));
    }

    @Test
    public void eventMatchesRule_matchesAKeyAndConditionsOnTheSegmentation() throws Exception {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("amount", 50);
        segmentation.put("plan", "pro");

        Assert.assertTrue(SessionReplayController.eventMatchesRule("buy", segmentation, "buy"));
        Assert.assertFalse(SessionReplayController.eventMatchesRule("sell", segmentation, "buy"));
        Assert.assertTrue(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\"}")));
        Assert.assertTrue(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":\"pro\",\"amount\":{\"$gte\":50,\"$lt\":100}}}")));
        Assert.assertFalse(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"amount\":{\"$gt\":50}}}")));
        Assert.assertFalse(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"missing\":\"x\"}}")));
        Assert.assertFalse(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":{\"$regex\":\"p\"}}}")));
        Assert.assertTrue(SessionReplayController.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":{\"$ne\":\"free\"}}}")));
    }

    @Test
    public void randomId_hasItsPrefixAnd24HexadecimalDigits() {
        String id = SessionReplayController.randomId("r");
        Assert.assertTrue(id, id.matches("r[0-9a-f]{24}"));
        Assert.assertNotEquals(id, SessionReplayController.randomId("r"));
    }

    // Retrying

    @Test
    public void retryDelaySeconds_followsWhatTheServerAnswered() throws Exception {
        Assert.assertEquals(0, SessionReplayUploader.retryDelaySeconds(200, null));
        Assert.assertEquals(SessionReplayUploader.RETRY_NETWORK_ERROR_SECONDS, SessionReplayUploader.retryDelaySeconds(0, null));
        Assert.assertEquals(SessionReplayUploader.RETRY_DEFAULT_SECONDS, SessionReplayUploader.retryDelaySeconds(503, null));
        Assert.assertEquals(SessionReplayUploader.RETRY_DEFAULT_SECONDS, SessionReplayUploader.retryDelaySeconds(429, null));
        Assert.assertEquals(120, SessionReplayUploader.retryDelaySeconds(409, new JSONObject("{\"retry_after\":120}")));
        Assert.assertEquals(SessionReplayUploader.RETRY_MAX_SECONDS, SessionReplayUploader.retryDelaySeconds(503, new JSONObject("{\"retry_after\":999999}")));
        // a refusal without a time to wait is final
        Assert.assertEquals(-1, SessionReplayUploader.retryDelaySeconds(409, null));
        Assert.assertEquals(-1, SessionReplayUploader.retryDelaySeconds(403, null));
        Assert.assertEquals(-1, SessionReplayUploader.retryDelaySeconds(400, null));
    }

    // Reading the screen

    /** A host that gives nothing and counts what the uploader asks for */
    private static final class FakeHost implements SessionReplayHost {
        final List<String> sentUrls = new ArrayList<>();
        final List<String> sentBodies = new ArrayList<>();
        volatile int status = 200;
        volatile String serverUrl = "http://localhost";
        volatile String deviceId = "device-now";
        volatile boolean networking = true;
        CountDownLatch sent = new CountDownLatch(1);
        // when set, a send waits for it, until the connection is disconnected, and then fails as a cancelled one does
        volatile CountDownLatch hold;
        final CountDownLatch started = new CountDownLatch(1);
        volatile boolean cancelled;

        @Override public boolean isRecordingAllowed() {
            return true;
        }

        @Nullable @Override public JSONObject behaviorSettings() {
            return null;
        }

        @NonNull @Override public List<View> windowRoots() {
            return Collections.emptyList();
        }

        @NonNull @Override public String currentViewName() {
            return "";
        }

        @Override public void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs) {
        }

        @Override public void onStreamChanged(@Nullable String stream) {
        }

        @NonNull @Override public JSONObject recordingInfo() {
            return new JSONObject();
        }

        @Nullable @Override public String serverUrl() {
            return serverUrl;
        }

        @Nullable @Override public String appKey() {
            return "key";
        }

        @Nullable @Override public String deviceId() {
            return deviceId;
        }

        @Override public boolean isNetworkingAllowed() {
            return networking;
        }

        @NonNull @Override public HttpURLConnection openConnection(@NonNull final URL url) {
            return new HttpURLConnection(url) {
                private final ByteArrayOutputStream output = new ByteArrayOutputStream();

                @Override public void disconnect() {
                    if (hold != null) {
                        cancelled = true;
                        hold.countDown();
                    }
                }

                @Override public boolean usingProxy() {
                    return false;
                }

                @Override public void connect() {
                }

                @Override public java.io.OutputStream getOutputStream() {
                    return output;
                }

                @Override public int getResponseCode() throws IOException {
                    CountDownLatch waiting = hold;
                    if (waiting != null) {
                        started.countDown();
                        try {
                            waiting.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            // the send ends
                        }
                        if (cancelled) {
                            throw new IOException("cancelled");
                        }
                    }
                    synchronized (sentUrls) {
                        sentUrls.add(url.toString());
                        sentBodies.add(output.toString("UTF-8"));
                    }
                    sent.countDown();
                    return status;
                }

                @Override public java.io.InputStream getInputStream() {
                    return new java.io.ByteArrayInputStream("{}".getBytes());
                }
            };
        }

        @Override public void logDebug(@NonNull String message) {
        }

        @Override public void logWarning(@NonNull String message) {
        }
    }

    private List<List<Object>> read(@NonNull SessionReplayRecorder recorder, @NonNull View root) throws Exception {
        @SuppressWarnings("unchecked")
        List<Object> frame = callOnMain(() -> recorder.captureFrame(Collections.singletonList(root), true, 1000L));
        Assert.assertNotNull(frame);
        @SuppressWarnings("unchecked")
        List<List<Object>> nodes = (List<List<Object>>) frame.get(4);
        return nodes;
    }

    private <T> T callOnMain(final Callable<T> work) throws Exception {
        final Object[] result = new Object[2];
        final CountDownLatch done = new CountDownLatch(1);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(new Runnable() {
            @Override public void run() {
                try {
                    result[0] = work.call();
                } catch (Exception e) {
                    result[1] = e;
                }
                done.countDown();
            }
        });
        Assert.assertTrue(done.await(5, TimeUnit.SECONDS));
        if (result[1] != null) {
            throw (Exception) result[1];
        }
        @SuppressWarnings("unchecked") T value = (T) result[0];
        return value;
    }

    /** A screen with a label, a text field with typed text, a password field with typed text and an empty field with a hint, laid out at a fixed size */
    private ViewGroup buildScreen() throws Exception {
        return callOnMain(() -> {
            LinearLayout column = new LinearLayout(context);
            column.setOrientation(LinearLayout.VERTICAL);

            TextView label = new TextView(context);
            label.setText("Order total");
            column.addView(label);

            EditText name = new EditText(context);
            name.setText("Pinar Genc");
            column.addView(name);

            EditText secret = new EditText(context);
            secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            secret.setText("hunter2hunter2");
            column.addView(secret);

            EditText empty = new EditText(context);
            empty.setHint("Your email");
            column.addView(empty);

            Point screen = SessionReplayRecorder.screenSizePx(context);
            column.measure(View.MeasureSpec.makeMeasureSpec(screen.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(screen.y, View.MeasureSpec.AT_MOST));
            column.layout(0, 0, column.getMeasuredWidth(), column.getMeasuredHeight());
            return column;
        });
    }

    private static List<String> textsOf(List<List<Object>> nodes) {
        List<String> texts = new ArrayList<>();
        for (List<Object> node : nodes) {
            if (node.get(8) != null) {
                texts.add((String) node.get(8));
            }
        }
        return texts;
    }

    @Test
    public void captureFrame_recordsALabelAndNeverWhatWasTyped() throws Exception {
        ViewGroup screen = buildScreen();
        List<String> texts = textsOf(read(new SessionReplayRecorder(), screen));

        Assert.assertTrue(texts.toString(), texts.contains("Order total"));
        // what was typed is recorded as one placeholder for each character, a secret as eight
        Assert.assertTrue(texts.toString(), texts.contains("**********"));
        Assert.assertTrue(texts.toString(), texts.contains("********"));
        Assert.assertTrue(texts.toString(), texts.contains("Your email"));
        for (String text : texts) {
            Assert.assertFalse(text, text.contains("Pinar"));
            Assert.assertFalse(text, text.contains("hunter"));
        }
    }

    @Test
    public void captureFrame_masksEveryTextWhenAskedTo() throws Exception {
        ViewGroup screen = buildScreen();
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.maskAllText = true;
        List<String> texts = textsOf(read(recorder, screen));

        Assert.assertFalse(texts.toString(), texts.contains("Order total"));
        Assert.assertFalse(texts.toString(), texts.contains("Your email"));
        Assert.assertTrue(texts.toString(), texts.contains("***** *****"));
    }

    @Test
    public void captureFrame_masksTheTextOfAMarkedViewAndBlocksABlockedOne() throws Exception {
        final ViewGroup screen = buildScreen();
        final TextView label = (TextView) screen.getChildAt(0);
        final EditText hinted = (EditText) screen.getChildAt(3);
        callOnMain(() -> {
            SessionReplayRecorder.setMasked(label, true);
            SessionReplayRecorder.setBlocked(hinted, true);
            return null;
        });

        List<List<Object>> nodes = read(new SessionReplayRecorder(), screen);
        List<String> texts = textsOf(nodes);
        Assert.assertFalse(texts.toString(), texts.contains("Order total"));
        Assert.assertTrue(texts.toString(), texts.contains("***** *****"));

        boolean hasBlocked = false;
        for (List<Object> node : nodes) {
            hasBlocked |= (Integer) node.get(2) == SessionReplayRecorder.KIND_BLOCKED;
        }
        Assert.assertTrue(hasBlocked);
        Assert.assertFalse(textsOf(nodes).contains("Your email"));
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> nodeOfSize(@NonNull List<List<Object>> nodes, int kind, int width, int height) {
        for (List<Object> node : nodes) {
            if ((int) node.get(2) == kind && (int) node.get(5) == width && (int) node.get(6) == height) {
                return node;
            }
        }
        Assert.fail("no node of kind " + kind + " and size " + width + "x" + height + " in " + nodes);
        return null;
    }

    @Test
    public void captureFrame_recordsTheIconOfATextViewThatHasNoText() throws Exception {
        final FrameLayout screen = callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            TextView action = new TextView(context);
            ColorDrawable icon = new ColorDrawable(0xFF0000FF);
            icon.setBounds(0, 0, dp(24), dp(24));
            action.setCompoundDrawables(icon, null, null, null);
            action.setPadding(dp(12), 0, dp(12), 0);
            frame.addView(action, new FrameLayout.LayoutParams(dp(48), dp(48)));
            Point size = SessionReplayRecorder.screenSizePx(context);
            frame.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, size.x, size.y);
            return frame;
        });

        List<List<Object>> nodes = read(new SessionReplayRecorder(), screen);
        List<Object> action = nodeOfSize(nodes, SessionReplayRecorder.KIND_SURFACE, 48, 48);
        List<Object> icon = nodeOfSize(nodes, SessionReplayRecorder.KIND_IMAGE, 24, 24);
        Assert.assertEquals(action.get(0), icon.get(1));
        Assert.assertEquals(12, icon.get(3));
        Assert.assertEquals(12, icon.get(4));
    }

    /** A Compose screen for the recorder to read, made of the elements a test gives it */
    private static final class FakeCompose implements SessionReplayRecorder.ComposeSource {
        View root;
        final List<SessionReplayRecorder.ComposeElement> elements = new ArrayList<>();
        int reads;
        boolean broken;

        @Override public boolean isRoot(@NonNull View view) {
            return view == root;
        }

        @Override public void read(@NonNull View view, @NonNull List<SessionReplayRecorder.ComposeElement> out, int limit) {
            reads++;
            if (broken) {
                throw new IllegalStateException("cannot be read");
            }
            out.addAll(elements);
        }

        SessionReplayRecorder.ComposeElement add(int id, int left, int top, int width, int height) {
            SessionReplayRecorder.ComposeElement element = new SessionReplayRecorder.ComposeElement();
            element.id = id;
            element.left = left;
            element.top = top;
            element.right = left + width;
            element.bottom = top + height;
            elements.add(element);
            return element;
        }
    }

    /** A screen whose only child stands for a Compose view, placed 10 by 20 from the corner */
    private FrameLayout composeScreen(@NonNull FakeCompose compose) throws Exception {
        return callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            FrameLayout root = new FrameLayout(context);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(300), dp(400));
            params.leftMargin = dp(10);
            params.topMargin = dp(20);
            frame.addView(root, params);
            Point size = SessionReplayRecorder.screenSizePx(context);
            frame.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, size.x, size.y);
            compose.root = root;
            return frame;
        });
    }

    private static List<Object> nodeOfKind(@NonNull List<List<Object>> nodes, int kind) {
        for (List<Object> node : nodes) {
            if ((int) node.get(2) == kind) {
                return node;
            }
        }
        Assert.fail("no node of kind " + kind + " in " + nodes);
        return null;
    }

    @Test
    public void captureFrame_recordsTheTextsFieldsTogglesButtonsAndImagesOfAComposeScreen() throws Exception {
        FakeCompose compose = new FakeCompose();
        FrameLayout screen = composeScreen(compose);
        // bounds are in the window, where a view that is not in one counts as being at its corner
        SessionReplayRecorder.ComposeElement label = compose.add(1, dp(16), dp(8), dp(120), dp(20));
        label.text = "Plant list";
        label.lineCount = 1;
        label.lineHeight = dp(20);
        label.fontWeight = 700;
        SessionReplayRecorder.ComposeElement field = compose.add(2, dp(26), dp(60), dp(200), dp(48));
        field.editable = true;
        field.typedLength = 5;
        SessionReplayRecorder.ComposeElement secret = compose.add(3, dp(26), dp(120), dp(200), dp(49));
        secret.editable = true;
        secret.secret = true;
        secret.typedLength = 14;
        SessionReplayRecorder.ComposeElement box = compose.add(4, dp(26), dp(180), dp(24), dp(24));
        box.role = "Checkbox";
        box.checked = true;
        SessionReplayRecorder.ComposeElement button = compose.add(5, dp(26), dp(220), dp(140), dp(40));
        button.role = "Button";
        SessionReplayRecorder.ComposeElement icon = compose.add(6, dp(26), dp(280), dp(25), dp(25));
        icon.role = "Image";
        compose.add(7, 0, 0, dp(300), dp(400));

        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.composeSource = compose;
        List<List<Object>> nodes = read(recorder, screen);

        List<Object> root = nodeOfSize(nodes, SessionReplayRecorder.KIND_SURFACE, 300, 400);
        List<Object> text = nodeOfKind(nodes, SessionReplayRecorder.KIND_TEXT);
        Assert.assertEquals("Plant list", text.get(8));
        Assert.assertEquals(root.get(0), text.get(1));
        Assert.assertEquals(16, text.get(3));
        Assert.assertEquals(8, text.get(4));
        @SuppressWarnings("unchecked") List<String> textStyle = (List<String>) text.get(7);
        // the size of the font is taken from the height of a line when the font size is not known
        Assert.assertTrue(textStyle.get(4), textStyle.get(4).startsWith("15"));
        Assert.assertEquals("700", textStyle.get(5));

        List<String> texts = textsOf(nodes);
        Assert.assertTrue(texts.toString(), texts.contains("*****"));
        Assert.assertTrue(texts.toString(), texts.contains("********"));
        Assert.assertEquals(SessionReplayRecorder.FLAG_FIELD | SessionReplayRecorder.FLAG_CHECKED, nodeOfSize(nodes, SessionReplayRecorder.KIND_FIELD, 24, 24).get(9));
        nodeOfSize(nodes, SessionReplayRecorder.KIND_BUTTON, 140, 40);
        nodeOfSize(nodes, SessionReplayRecorder.KIND_IMAGE, 25, 25);
        // the element that shows nothing the recorder knows is left out: the root, three fields, and one each of the rest
        Assert.assertEquals(8, nodes.size());
    }

    @Test
    public void composeReader_readsTheFontSizeFromWhatATextStyleSaysOfItself() {
        Assert.assertEquals(16f, SessionReplayComposeReader.fontSizeSp("TextStyle(color=Color(0.0, 0.0, 0.0, 1.0, sRGB), fontSize=16.0.sp, fontWeight=null, lineHeight=24.0.sp)"), 0.001f);
        Assert.assertEquals(0f, SessionReplayComposeReader.fontSizeSp("TextStyle(color=Unspecified, fontSize=Unspecified, lineHeight=24.0.sp)"), 0.001f);
        Assert.assertEquals(0f, SessionReplayComposeReader.fontSizeSp("TextStyle(fontSize=1.5.em)"), 0.001f);
        Assert.assertEquals(0f, SessionReplayComposeReader.fontSizeSp(""), 0.001f);
    }

    @Test
    public void captureFrame_masksTheTextsOfAComposeScreenWhenAskedTo() throws Exception {
        FakeCompose compose = new FakeCompose();
        FrameLayout screen = composeScreen(compose);
        compose.add(1, dp(26), dp(28), dp(120), dp(20)).text = "Plant list";

        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.composeSource = compose;
        recorder.maskAllText = true;
        List<String> texts = textsOf(read(recorder, screen));

        Assert.assertFalse(texts.toString(), texts.contains("Plant list"));
        Assert.assertTrue(texts.toString(), texts.contains("***** ****"));
    }

    @Test
    public void captureFrame_readsAComposeScreenAgainOnlyAfterItsWindowWasDrawn() throws Exception {
        FakeCompose compose = new FakeCompose();
        FrameLayout screen = composeScreen(compose);
        compose.add(1, dp(26), dp(28), dp(120), dp(20)).text = "Plant list";
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.composeSource = compose;
        List<View> roots = Collections.singletonList((View) screen);

        Assert.assertNotNull(callOnMain(() -> recorder.captureFrame(roots, true, 1000L)));
        Assert.assertNull(callOnMain(() -> recorder.captureFrame(roots, false, 1250L)));
        Assert.assertEquals(1, compose.reads);

        compose.elements.clear();
        compose.add(1, dp(26), dp(28), dp(120), dp(20)).text = "My garden";
        Assert.assertNull(callOnMain(() -> recorder.captureFrame(roots, false, 1500L)));
        callOnMain(() -> {
            compose.root.getViewTreeObserver().dispatchOnDraw();
            return null;
        });
        @SuppressWarnings("unchecked")
        List<Object> frame = callOnMain(() -> recorder.captureFrame(roots, false, 1750L));
        Assert.assertNotNull(frame);
        Assert.assertEquals(2, compose.reads);
        @SuppressWarnings("unchecked") List<List<Object>> changed = (List<List<Object>>) frame.get(4);
        Assert.assertEquals(Collections.singletonList("My garden"), textsOf(changed));
    }

    @Test
    public void captureFrame_recordsAComposeScreenThatCannotBeReadAsOneBlockedBox() throws Exception {
        FakeCompose compose = new FakeCompose();
        compose.broken = true;
        FrameLayout screen = composeScreen(compose);
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.composeSource = compose;
        List<View> roots = Collections.singletonList((View) screen);

        @SuppressWarnings("unchecked")
        List<Object> frame = callOnMain(() -> recorder.captureFrame(roots, true, 1000L));
        @SuppressWarnings("unchecked") List<List<Object>> nodes = (List<List<Object>>) frame.get(4);
        nodeOfSize(nodes, SessionReplayRecorder.KIND_BLOCKED, 300, 400);
        callOnMain(() -> recorder.captureFrame(roots, true, 1250L));
        Assert.assertEquals(1, compose.reads);
    }

    @Test
    public void captureFrame_recordsAWindowKeptOutOfScreenshotsAsOneBlockedBox() throws Exception {
        final ViewGroup screen = buildScreen();
        callOnMain(() -> {
            WindowManager.LayoutParams params = new WindowManager.LayoutParams();
            params.flags = WindowManager.LayoutParams.FLAG_SECURE;
            screen.setLayoutParams(params);
            return null;
        });
        Assert.assertTrue(SessionReplayRecorder.isSecureWindow(screen));

        List<List<Object>> nodes = read(new SessionReplayRecorder(), screen);
        Assert.assertEquals(1, nodes.size());
        Assert.assertEquals(SessionReplayRecorder.KIND_BLOCKED, nodes.get(0).get(2));
        Assert.assertTrue(textsOf(nodes).isEmpty());
    }

    @Test
    public void isSecureWindow_isFalseForAWindowWithoutTheFlag() throws Exception {
        final ViewGroup screen = buildScreen();
        Assert.assertFalse(SessionReplayRecorder.isSecureWindow(screen));
        callOnMain(() -> {
            screen.setLayoutParams(new WindowManager.LayoutParams());
            return null;
        });
        Assert.assertFalse(SessionReplayRecorder.isSecureWindow(screen));
    }

    @Test
    public void captureFrame_sendsOnlyWhatChangedAfterAKeyframe() throws Exception {
        final ViewGroup screen = buildScreen();
        final SessionReplayRecorder recorder = new SessionReplayRecorder();
        final List<View> roots = Collections.singletonList((View) screen);

        Assert.assertNotNull(callOnMain(() -> recorder.captureFrame(roots, true, 1000L)));
        // nothing changed
        Assert.assertNull(callOnMain(() -> recorder.captureFrame(roots, false, 1250L)));

        callOnMain(() -> {
            ((TextView) screen.getChildAt(0)).setText("Order total: 5");
            return null;
        });
        List<Object> frame = callOnMain(() -> recorder.captureFrame(roots, false, 1500L));
        Assert.assertNotNull(frame);
        Assert.assertEquals(0, frame.get(1));
        @SuppressWarnings("unchecked") List<List<Object>> changed = (List<List<Object>>) frame.get(4);
        Assert.assertEquals(1, changed.size());
        Assert.assertEquals("Order total: 5", changed.get(0).get(8));
    }

    @Test
    public void packChunk_listsEveryStyleOnceAndPointsToItByIndex() throws Exception {
        ViewGroup screen = buildScreen();
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        @SuppressWarnings("unchecked")
        List<Object> frame = callOnMain(() -> recorder.captureFrame(Collections.singletonList((View) screen), true, 1000L));
        JSONObject data = recorder.packChunk(Collections.singletonList(frame));

        JSONArray styles = data.getJSONArray("styles");
        JSONArray nodes = data.getJSONArray("frames").getJSONArray(0).getJSONArray(4);
        Assert.assertTrue(styles.length() > 0);
        Assert.assertTrue(styles.length() <= nodes.length());
        for (int index = 0; index < nodes.length(); index++) {
            int style = nodes.getJSONArray(index).getInt(7);
            Assert.assertTrue(style >= 0 && style < styles.length());
        }
    }

    @Test
    public void isSecretField_recognisesPasswordsAndPins() throws Exception {
        final EditText[] fields = callOnMain(() -> {
            EditText password = new EditText(context);
            password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            EditText pin = new EditText(context);
            pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            EditText plain = new EditText(context);
            return new EditText[] { password, pin, plain };
        });
        Assert.assertTrue(SessionReplayRecorder.isSecretField(fields[0]));
        Assert.assertTrue(SessionReplayRecorder.isSecretField(fields[1]));
        Assert.assertFalse(SessionReplayRecorder.isSecretField(fields[2]));
    }

    @Test
    public void isViewMasked_isTrueForAViewInsideAMarkedOne() throws Exception {
        final FrameLayout outer = callOnMain(() -> new FrameLayout(context));
        final TextView inner = callOnMain(() -> {
            TextView view = new TextView(context);
            outer.addView(view);
            return view;
        });
        Assert.assertFalse(SessionReplayRecorder.isViewMasked(inner));
        callOnMain(() -> {
            SessionReplayRecorder.setMasked(outer, true);
            return null;
        });
        Assert.assertTrue(SessionReplayRecorder.isViewMasked(inner));
        callOnMain(() -> {
            SessionReplayRecorder.setMasked(outer, false);
            return null;
        });
        Assert.assertFalse(SessionReplayRecorder.isViewMasked(inner));
    }

    // Sending

    private static void awaitIdle(SessionReplayUploader uploader) throws Exception {
        // the uploader works on its own thread; a removal queued behind its work returns when that work is done
        Thread.sleep(300);
    }

    private static int srjobCount(File directory) {
        File[] files = new File(directory, "queue").listFiles();
        int count = 0;
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".srjob")) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    public void uploader_sendsAChunkUnderTheDeviceItWasRecordedFor() throws Exception {
        FakeHost host = new FakeHost();
        host.deviceId = "device-now";
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host);
        uploader.addChunk(new byte[] { 1, 2, 3 }, "device-recorded", "rec1", "stream1", 4, true, 10L, 20L, "{\"kind\":\"study\"}");

        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        synchronized (host.sentUrls) {
            String url = host.sentUrls.get(0);
            Assert.assertTrue(url, url.contains("device_id=device-recorded"));
            Assert.assertTrue(url, url.contains("rid=rec1"));
            Assert.assertTrue(url, url.contains("seq=4"));
            Assert.assertTrue(url, url.contains("final=1"));
            Assert.assertTrue(url, url.contains("/v2/session-replays/chunk"));
            Assert.assertTrue(host.sentBodies.get(0).contains("{\"kind\":\"study\"}"));
        }
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
        uploader.stop(true);
    }

    @Test
    public void uploader_sendsAChunkAfterTheDeviceIdChangedWithoutTheRecordedOneWhenNoneWasGiven() throws Exception {
        FakeHost host = new FakeHost();
        host.deviceId = "device-now";
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host);
        uploader.addChunk(new byte[] { 1 }, null, "rec1", "stream1", 0, false, 10L, 20L, "{}");

        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        synchronized (host.sentUrls) {
            Assert.assertTrue(host.sentUrls.get(0), host.sentUrls.get(0).contains("device_id=device-now"));
        }
        uploader.stop(true);
    }

    @Test
    public void uploader_keepsAChunkOnDiskUntilItIsSentAndSendsItAfterARestart() throws Exception {
        FakeHost offline = new FakeHost();
        offline.networking = false;
        SessionReplayUploader first = new SessionReplayUploader(new File(directory, "queue"), offline);
        first.addChunk(new byte[] { 9, 9 }, "device-1", "rec1", "stream1", 0, true, 10L, 20L, "{}");
        awaitIdle(first);
        Assert.assertEquals(1, srjobCount(directory));
        // the app closes: the chunk stays on disk for the next start
        first.stop(false);
        awaitIdle(first);
        Assert.assertEquals(1, srjobCount(directory));

        FakeHost online = new FakeHost();
        SessionReplayUploader second = new SessionReplayUploader(new File(directory, "queue"), online);
        Assert.assertTrue(online.sent.await(5, TimeUnit.SECONDS));
        synchronized (online.sentUrls) {
            Assert.assertTrue(online.sentUrls.get(0), online.sentUrls.get(0).contains("device_id=device-1"));
        }
        awaitIdle(second);
        Assert.assertEquals(0, srjobCount(directory));
        second.stop(true);
    }

    @Test
    public void uploader_deletesWaitingChunksWhenStoppedWithRemoval() throws Exception {
        FakeHost offline = new FakeHost();
        offline.networking = false;
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), offline);
        uploader.addChunk(new byte[] { 1 }, "device-1", "rec1", "stream1", 0, false, 10L, 20L, "{}");
        uploader.addChunk(new byte[] { 2 }, "device-1", "rec1", "stream1", 1, true, 20L, 30L, "{}");
        awaitIdle(uploader);
        Assert.assertEquals(2, srjobCount(directory));

        uploader.stop(true);
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));

        // a chunk that comes after the stop is not taken
        uploader.addChunk(new byte[] { 3 }, "device-1", "rec1", "stream1", 2, true, 30L, 40L, "{}");
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
    }

    @Test
    public void uploader_removeAllCancelsTheChunkBeingSentAndDeletesTheWaitingOnes() throws Exception {
        FakeHost host = new FakeHost();
        host.hold = new CountDownLatch(1);
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host);
        uploader.addChunk(new byte[] { 1 }, "device-1", "rec1", "stream1", 0, false, 10L, 20L, "{}");
        uploader.addChunk(new byte[] { 2 }, "device-1", "rec1", "stream1", 1, true, 20L, 30L, "{}");
        Assert.assertTrue(host.started.await(5, TimeUnit.SECONDS));

        // the first chunk is on its way when the consent is withdrawn
        uploader.removeAll();
        awaitIdle(uploader);
        Assert.assertTrue(host.cancelled);
        Assert.assertEquals(0, srjobCount(directory));
        synchronized (host.sentUrls) {
            Assert.assertEquals(0, host.sentUrls.size());
        }

        // chunks that come later are sent
        host.hold = null;
        host.cancelled = false;
        uploader.addChunk(new byte[] { 3 }, "device-1", "rec2", "stream1", 0, true, 30L, 40L, "{}");
        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        synchronized (host.sentUrls) {
            Assert.assertTrue(host.sentUrls.get(0), host.sentUrls.get(0).contains("rid=rec2"));
        }
        uploader.stop(true);
    }

    @Test
    public void uploader_dropsTheWaitingChunksOfARecordingTheServerRefused() throws Exception {
        // two chunks of one recording wait on disk from an earlier run
        FakeHost offline = new FakeHost();
        offline.networking = false;
        SessionReplayUploader first = new SessionReplayUploader(new File(directory, "queue"), offline);
        first.addChunk(new byte[] { 1 }, "device-1", "rec1", "stream1", 0, false, 10L, 20L, "{}");
        first.addChunk(new byte[] { 2 }, "device-1", "rec1", "stream1", 1, true, 20L, 30L, "{}");
        awaitIdle(first);
        first.stop(false);
        awaitIdle(first);
        Assert.assertEquals(2, srjobCount(directory));

        // the server refuses the first one, so the second is not sent
        FakeHost host = new FakeHost();
        host.status = 403;
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host);
        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        awaitIdle(uploader);
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
        synchronized (host.sentUrls) {
            Assert.assertEquals(1, host.sentUrls.size());
        }
        uploader.stop(true);
    }

    // The recording ID

    @Test
    public void sendRecording_offTheMainThreadHandsOverTheIdAtOnceAndRecordsUnderIt() throws Exception {
        final SessionReplayController controller = new SessionReplayController(context, new FakeHost(), directory, false);
        try {
            Assert.assertNull(controller.sendRecording("reason"));

            setField(controller, "isCapturing", true);
            setField(controller, "isBufferWanted", true);
            long start = System.currentTimeMillis();
            String id = controller.sendRecording("reason");
            Assert.assertTrue(System.currentTimeMillis() - start < 1000);
            Assert.assertNotNull(id);
            Assert.assertTrue(id, id.startsWith("r"));

            // the recording is made on the main thread under that ID
            InstrumentationRegistry.getInstrumentation().runOnMainSync(new Runnable() {
                @Override public void run() {
                }
            });
            List<?> recordings = (List<?>) getField(controller, "triggeredRecordings");
            Assert.assertEquals(1, recordings.size());
            Assert.assertEquals(id, getField(recordings.get(0), "id"));
        } finally {
            controller.shutdown(true);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    // The settings of the server

    @Test
    public void serverSettings_numbersOutOfTheirRangeAreDropped() throws Exception {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
            JSONObject settings = new JSONObject("{\"rec_sr\":1.5,\"rec_w\":1000000,\"rec_a\":601,\"rec_md\":9,\"rec_mb\":99999,\"rec_pd\":0}");
            JSONObject atTheEdges = new JSONObject("{\"rec_sr\":0,\"rec_w\":5,\"rec_a\":0,\"rec_md\":3600,\"rec_mb\":50000000,\"rec_pd\":1000}");

            JSONObject outside = new JSONObject().put("v", 1).put("t", 1).put("c", settings);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(outside));
            Assert.assertEquals(0, outside.getJSONObject("c").length());

            JSONObject inside = new JSONObject().put("v", 1).put("t", 1).put("c", atTheEdges);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(inside));
            Assert.assertEquals(6, inside.getJSONObject("c").length());
        } finally {
            countly.halt();
        }
    }

    // The interface of the SDK

    @Test
    public void sessionReplayInterface_ignoresCallsWhenReplayIsNotEnabled() {
        Countly countly = new Countly();
        try {
            CountlyConfig config = new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true);
            countly.init(config);

            ModuleSessionReplay.SessionReplay replay = countly.sessionReplay();
            Assert.assertNotNull(replay);
            replay.start();
            replay.stop();
            replay.maskView(null);
            Assert.assertNull(replay.sendRecording("reason"));
            Assert.assertNull(countly.moduleSessionReplay.controller);
        } finally {
            countly.halt();
        }
    }

    @Test
    public void sessionReplayInterface_isNotAvailableBeforeInit() {
        Assert.assertNull(new Countly().sessionReplay());
    }

    @Test
    public void consent_sessionReplayIsAFeatureOfItsOwn() {
        Assert.assertEquals("session_replay", Countly.CountlyFeatureNames.sessionReplay);
        Assert.assertTrue(Arrays.asList(ModuleConsent.validFeatureNames).contains(Countly.CountlyFeatureNames.sessionReplay));
    }
}
