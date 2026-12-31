package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.StrictMode;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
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
        Assert.assertEquals("abc", SessionReplayTexts.cutTo("abc", 3));
        Assert.assertEquals("", SessionReplayTexts.cutTo("", 3));
    }

    @Test
    public void cutTo_cutsLongTextAtTheLimit() {
        Assert.assertEquals("abc", SessionReplayTexts.cutTo("abcdef", 3));
    }

    @Test
    public void cutTo_neverSplitsACharacterMadeOfTwoCodeUnits() {
        // the emoji takes two code units, so a cut after the first one would leave half of it
        String text = "ab😀cd";
        Assert.assertEquals("ab", SessionReplayTexts.cutTo(text, 3));
        Assert.assertEquals("ab😀", SessionReplayTexts.cutTo(text, 4));
    }

    @Test
    public void maskedText_replacesEveryVisibleCharacterAndKeepsSpaces() {
        Assert.assertEquals("*** **\n**", SessionReplayTexts.maskedText("abc de\nfg"));
        Assert.assertEquals("*", SessionReplayTexts.maskedText("😀"));
    }

    @Test
    public void color_isEmptyForNoColorAndRgbOrRgbaOtherwise() {
        Assert.assertEquals("", SessionReplayStyles.color(0x00FFFFFF, 1f));
        Assert.assertEquals("rgb(18, 175, 81)", SessionReplayStyles.color(0xFF12AF51, 1f));
        Assert.assertEquals("rgba(0, 0, 0, 0.50)", SessionReplayStyles.color(0x80000000, 1f));
    }

    // Settings of the server

    /** Without settings, or with those of a server that says nothing of recording, recording is off */
    @Test
    public void resolve_usesDefaultsWithoutSettings() {
        Assert.assertFalse(SessionReplaySettings.resolve(new JSONObject(), null, 0).enabled);
        SessionReplaySettings settings = SessionReplaySettings.resolve(null, null, 0);
        Assert.assertFalse(settings.enabled);
        Assert.assertEquals(1.0, settings.sampleRate, 0);
        Assert.assertEquals(40, settings.window);
        Assert.assertEquals(10, settings.after);
        Assert.assertEquals(300, settings.maxDuration);
        Assert.assertEquals(2_000_000, settings.maxBytes);
        Assert.assertEquals(10, settings.maxPerDay);
        Assert.assertTrue(settings.crashFatal);
        Assert.assertTrue(settings.crashNonfatal);
        Assert.assertFalse(settings.maskAllText);
        Assert.assertTrue(settings.maskSensitiveText);
        Assert.assertNull(settings.study);
    }

    @Test
    public void resolve_readsTheKeysOfTheServer() throws Exception {
        JSONObject server = new JSONObject("{\"rec\":false,\"rec_sr\":0.25,\"rec_w\":20,\"rec_a\":5,\"rec_md\":100,\"rec_mb\":1000,\"rec_pd\":3,\"rec_tcf\":false,\"rec_tcn\":0,"
            + "\"rec_te\":[\"purchase\"],\"rec_tv\":[\"Checkout\"],\"rec_mask\":\"strict\"}");
        SessionReplaySettings settings = SessionReplaySettings.resolve(server, null, 0);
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
        SessionReplaySettings settings = SessionReplaySettings.resolve(server, null, 0);
        Assert.assertEquals(40, settings.window);
        Assert.assertEquals(0, settings.events.length());
        Assert.assertFalse(settings.maskAllText);
        Assert.assertNull(settings.study);
    }

    @Test
    public void resolve_keepsAStudyOnlyWhileItLasts() throws Exception {
        JSONObject server = new JSONObject("{\"rec_st\":{\"id\":\"s1\",\"until\":2000,\"md\":60,\"idle\":60}}");
        Assert.assertNotNull(SessionReplaySettings.resolve(server, null, 1000).study);
        Assert.assertNull(SessionReplaySettings.resolve(server, null, 2000).study);
        Assert.assertNull(SessionReplaySettings.resolve(new JSONObject("{\"rec_st\":{\"until\":2000}}"), null, 1000).study);
    }

    // Matching

    @Test
    public void sampleUnit_isTheSameForADeviceAndBetweenZeroAndOne() {
        double first = SessionReplayRules.sampleUnit("device-1");
        Assert.assertEquals(first, SessionReplayRules.sampleUnit("device-1"), 0);
        Assert.assertTrue(first >= 0 && first < 1);
        Assert.assertNotEquals(first, SessionReplayRules.sampleUnit("device-2"), 0);
    }

    @Test
    public void matchesScopePattern_treatsAnAsteriskAsAnyText() {
        Assert.assertTrue(SessionReplayRules.matchesScopePattern("Checkout", "Checkout"));
        Assert.assertTrue(SessionReplayRules.matchesScopePattern("Checkout/Payment", "Checkout*"));
        Assert.assertTrue(SessionReplayRules.matchesScopePattern("A.B", "*.B"));
        Assert.assertFalse(SessionReplayRules.matchesScopePattern("CheckoutX", "Checkout"));
        Assert.assertFalse(SessionReplayRules.matchesScopePattern("AxB", "A.B"));
    }

    @Test
    public void eventMatchesRule_matchesAKeyAndConditionsOnTheSegmentation() throws Exception {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("amount", 50);
        segmentation.put("plan", "pro");

        Assert.assertTrue(SessionReplayRules.eventMatchesRule("buy", segmentation, "buy"));
        Assert.assertFalse(SessionReplayRules.eventMatchesRule("sell", segmentation, "buy"));
        Assert.assertTrue(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\"}")));
        Assert.assertTrue(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":\"pro\",\"amount\":{\"$gte\":50,\"$lt\":100}}}")));
        Assert.assertFalse(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"amount\":{\"$gt\":50}}}")));
        Assert.assertFalse(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"missing\":\"x\"}}")));
        Assert.assertFalse(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":{\"$regex\":\"p\"}}}")));
        Assert.assertTrue(SessionReplayRules.eventMatchesRule("buy", segmentation, new JSONObject("{\"key\":\"buy\",\"sg\":{\"plan\":{\"$ne\":\"free\"}}}")));
    }

    @Test
    public void randomId_hasItsPrefixAnd24HexadecimalDigits() {
        String id = SessionReplayRules.randomId("r");
        Assert.assertTrue(id, id.matches("r[0-9a-f]{24}"));
        Assert.assertNotEquals(id, SessionReplayRules.randomId("r"));
    }

    // Retrying

    /** Fails unless answers with each of the statuses mean the same */
    private static void assertOutcome(@NonNull SessionReplayUploader.Outcome expected, @Nullable JSONObject reply, int... statuses) {
        for (int status : statuses) {
            Assert.assertEquals(status + " " + reply, expected, SessionReplayUploader.outcomeOf(status, reply));
        }
    }

    /** Only a status that says it went well with a JSON object with "result" ends the wait of a chunk, and only 409 and 429 put off its recording */
    @Test
    public void outcomeOf_followsWhatTheServerAnswered() throws Exception {
        JSONObject ofTheServer = new JSONObject("{\"result\":\"text\"}");
        assertOutcome(SessionReplayUploader.Outcome.DELIVERED, ofTheServer, 200, 201);
        for (JSONObject reply : new JSONObject[] { new JSONObject("{\"error\":\"text\"}"), null }) {
            assertOutcome(SessionReplayUploader.Outcome.NO_ANSWER, reply, 0, 200, 204);
        }
        for (JSONObject reply : new JSONObject[] { ofTheServer, new JSONObject("{\"error\":\"text\"}"), null }) {
            assertOutcome(SessionReplayUploader.Outcome.PUT_OFF, reply, 409, 429);
            assertOutcome(SessionReplayUploader.Outcome.NO_ANSWER, reply, 302, 400, 401, 403, 404, 413, 500, 502, 503, 504);
        }
    }

    /** A recording waits as long as the server asks for, a minute when it does not say, twice as long as the last time, and at most an hour */
    @Test
    public void putOffSeconds_isWhatTheServerAskedForOrTwiceTheLastOne() throws Exception {
        JSONObject twoMinutes = new JSONObject("{\"result\":\"text\",\"retry_after\":120}");
        Assert.assertEquals(120, SessionReplayUploader.putOffSeconds(twoMinutes, 0));
        Assert.assertEquals(120, SessionReplayUploader.putOffSeconds(twoMinutes, 50));
        Assert.assertEquals(240, SessionReplayUploader.putOffSeconds(twoMinutes, 120));
        Assert.assertEquals(3600, SessionReplayUploader.putOffSeconds(twoMinutes, 1920));
        Assert.assertEquals(3600, SessionReplayUploader.putOffSeconds(new JSONObject("{\"retry_after\":999999}"), 0));
        for (JSONObject reply : new JSONObject[] { null, new JSONObject(), new JSONObject("{\"retry_after\":0}"), new JSONObject("{\"retry_after\":\"soon\"}") }) {
            Assert.assertEquals(60, SessionReplayUploader.putOffSeconds(reply, 0));
        }
    }

    // Reading the screen

    /** Shows no window */
    private static final class FakeScreens implements ScreenSource {
        @NonNull @Override public List<View> windowRoots() {
            return Collections.emptyList();
        }

        @NonNull @Override public String currentViewName() {
            return "";
        }

        @NonNull @Override public String namedScreen() {
            return "";
        }

        @Override public int namedScreenCount() {
            return 0;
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
            name.setText("Jane Smith");
            column.addView(name);

            EditText secret = new EditText(context);
            secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            secret.setText("hunter2hunter2");
            column.addView(secret);

            EditText empty = new EditText(context);
            empty.setHint("Your email");
            column.addView(empty);

            Point screen = SessionReplayScreen.sizePx(context);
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
            Assert.assertFalse(text, text.contains("Jane"));
            Assert.assertFalse(text, text.contains("hunter"));
        }
    }

    @Test
    public void captureFrame_masksEveryTextWhenAskedTo() throws Exception {
        ViewGroup screen = buildScreen();
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        recorder.hidesEverywhere = SessionReplayHiddenScreens.TEXT;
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
            SessionReplayMarks.setMasked(label, true);
            SessionReplayMarks.setBlocked(hinted, true);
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
            Point size = SessionReplayScreen.sizePx(context);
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

    /** An icon in a view taller than it is a box where the icon is drawn, not a box of the whole view */
    @Test
    public void captureFrame_recordsAnIconWhereItIsDrawnInsideALargerView() throws Exception {
        final FrameLayout screen = callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            ImageView like = new ImageView(context);
            android.graphics.drawable.ShapeDrawable icon = new android.graphics.drawable.ShapeDrawable();
            icon.setIntrinsicWidth(dp(18));
            icon.setIntrinsicHeight(dp(18));
            like.setImageDrawable(icon);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(18), dp(38));
            params.leftMargin = dp(60);
            params.topMargin = dp(100);
            frame.addView(like, params);
            Point size = SessionReplayScreen.sizePx(context);
            frame.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, size.x, size.y);
            return frame;
        });

        List<Object> icon = nodeOfSize(read(new SessionReplayRecorder(), screen), SessionReplayRecorder.KIND_IMAGE, 18, 18);
        Assert.assertEquals(60, icon.get(3));
        Assert.assertEquals(110, icon.get(4));
    }

    /** A drawable of a UI library, whose methods a minified app renames, is read from what it draws */
    @Test
    @SuppressWarnings("unchecked")
    public void captureFrame_readsTheFillBorderAndCornersADrawableOfALibraryDraws() throws Exception {
        final FrameLayout screen = callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            View card = new View(context);
            card.setBackground(new RoundedBoxDrawable(0xFFFFFFFF, 0xFF0000FF, dp(2), dp(12)));
            frame.addView(card, new FrameLayout.LayoutParams(dp(120), dp(48)));
            Point size = SessionReplayScreen.sizePx(context);
            frame.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, size.x, size.y);
            return frame;
        });

        List<String> style = (List<String>) nodeOfSize(read(new SessionReplayRecorder(), screen), SessionReplayRecorder.KIND_SURFACE, 120, 48).get(7);
        Assert.assertEquals("rgb(255, 255, 255)", style.get(0));
        Assert.assertTrue(style.get(2), style.get(2).endsWith(" solid rgb(0, 0, 255)"));
        float borderWidth = Float.parseFloat(style.get(2).substring(0, style.get(2).indexOf("px")));
        Assert.assertEquals(2f, borderWidth, 0.5f);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // the sizes were given in whole pixels, so they come back within a pixel of what was asked
            Assert.assertEquals(12f, Float.parseFloat(style.get(3).replace("px", "")), 0.5f);
        }
    }

    /** A box with a fill, a border and round corners, as UI libraries draw cards and buttons */
    private static final class RoundedBoxDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint fill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint stroke = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float radius;

        RoundedBoxDrawable(int fillColor, int strokeColor, float strokeWidth, float radius) {
            fill.setColor(fillColor);
            stroke.setColor(strokeColor);
            stroke.setStyle(android.graphics.Paint.Style.STROKE);
            stroke.setStrokeWidth(strokeWidth);
            this.radius = radius;
        }

        @Override public void draw(@NonNull android.graphics.Canvas canvas) {
            android.graphics.RectF box = new android.graphics.RectF(getBounds());
            canvas.drawRoundRect(box, radius, radius, fill);
            float half = stroke.getStrokeWidth() / 2;
            box.inset(half, half);
            canvas.drawRoundRect(box, radius, radius, stroke);
        }

        @Override public void getOutline(@NonNull android.graphics.Outline outline) {
            outline.setRoundRect(getBounds(), radius);
        }

        @Override public void setAlpha(int alpha) {
        }

        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter colorFilter) {
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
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
        Assert.assertTrue(SessionReplayViewKinds.isSecureWindow(screen));

        List<List<Object>> nodes = read(new SessionReplayRecorder(), screen);
        Assert.assertEquals(1, nodes.size());
        Assert.assertEquals(SessionReplayRecorder.KIND_BLOCKED, nodes.get(0).get(2));
        Assert.assertTrue(textsOf(nodes).isEmpty());
    }

    @Test
    public void isSecureWindow_isFalseForAWindowWithoutTheFlag() throws Exception {
        final ViewGroup screen = buildScreen();
        Assert.assertFalse(SessionReplayViewKinds.isSecureWindow(screen));
        callOnMain(() -> {
            screen.setLayoutParams(new WindowManager.LayoutParams());
            return null;
        });
        Assert.assertFalse(SessionReplayViewKinds.isSecureWindow(screen));
    }

    @Test
    public void captureFrame_sendsOnlyWhatChangedAfterAKeyframe() throws Exception {
        final ViewGroup screen = buildScreen();
        final SessionReplayRecorder recorder = new SessionReplayRecorder();
        final List<View> roots = Collections.singletonList((View) screen);

        Assert.assertFalse(callOnMain(() -> recorder.captureFrame(roots, true, 1000L)).isEmpty());
        // nothing changed
        Assert.assertTrue(callOnMain(() -> recorder.captureFrame(roots, false, 1250L)).isEmpty());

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

    private static View box(Context context, int color, int left, int top, int width, int height) {
        View view = new View(context);
        view.setBackgroundColor(color);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = left;
        params.topMargin = top;
        view.setLayoutParams(params);
        return view;
    }

    private static void layOut(View screen) {
        screen.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        screen.layout(0, 0, 400, 800);
    }

    private static List<Integer> idsOf(Object nodes) {
        List<Integer> ids = new ArrayList<>();
        for (Object node : (List<?>) nodes) {
            ids.add((Integer) ((List<?>) node).get(0));
        }
        return ids;
    }

    @Test
    public void captureFrame_sendsAgainTheViewsOverAViewAddedUnderThem() throws Exception {
        final SessionReplayRecorder recorder = new SessionReplayRecorder();
        final FrameLayout screen = callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            frame.setBackgroundColor(Color.WHITE);
            return frame;
        });
        final FrameLayout card = callOnMain(() -> {
            FrameLayout frame = new FrameLayout(context);
            frame.setBackgroundColor(Color.RED);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(300, 200);
            params.leftMargin = 20;
            params.topMargin = 100;
            frame.setLayoutParams(params);
            TextView title = new TextView(context);
            title.setText("Order total");
            frame.addView(title);
            screen.addView(frame);
            layOut(screen);
            return frame;
        });
        final List<View> roots = Collections.singletonList((View) screen);
        Assert.assertFalse(callOnMain(() -> recorder.captureFrame(roots, true, 1000L)).isEmpty());
        final int cardId = recorder.nodeIdForObject(card);
        final int titleId = recorder.nodeIdForObject(card.getChildAt(0));

        // a view added over the others is drawn last, which a change says by itself
        callOnMain(() -> {
            screen.addView(box(context, Color.BLUE, 0, 400, 400, 40));
            layOut(screen);
            return null;
        });
        List<Object> over = callOnMain(() -> recorder.captureFrame(roots, false, 1250L));
        Assert.assertEquals(1, ((List<?>) over.get(4)).size());
        Assert.assertEquals(0, ((List<?>) over.get(5)).size());

        // a view added under one it overlaps is not: the one over it is taken away and sent again after it
        final View backdrop = callOnMain(() -> {
            View view = box(context, Color.GREEN, 0, 0, 400, 300);
            screen.addView(view, 0);
            layOut(screen);
            return view;
        });
        List<Object> under = callOnMain(() -> recorder.captureFrame(roots, false, 1500L));
        Assert.assertEquals(0, under.get(1));
        Assert.assertTrue(((List<?>) under.get(5)).contains(cardId));
        List<Integer> ids = idsOf(under.get(4));
        Assert.assertTrue(ids.contains(recorder.nodeIdForObject(backdrop)));
        Assert.assertTrue(ids.indexOf(recorder.nodeIdForObject(backdrop)) < ids.indexOf(cardId));
        Assert.assertTrue(ids.contains(titleId));

        // a view added under views it does not overlap changes nothing that is seen
        callOnMain(() -> {
            screen.addView(box(context, Color.GRAY, 0, 460, 400, 40), 0);
            layOut(screen);
            return null;
        });
        List<Object> apart = callOnMain(() -> recorder.captureFrame(roots, false, 1750L));
        Assert.assertEquals(1, ((List<?>) apart.get(4)).size());
        Assert.assertEquals(0, ((List<?>) apart.get(5)).size());
    }

    @Test
    public void packChunk_listsEveryStyleOnceAndPointsToItByIndex() throws Exception {
        ViewGroup screen = buildScreen();
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        @SuppressWarnings("unchecked")
        List<Object> frame = callOnMain(() -> recorder.captureFrame(Collections.singletonList((View) screen), true, 1000L));
        JSONObject data = SessionReplayChunk.pack(Collections.singletonList(frame), 3);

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
        Assert.assertTrue(SessionReplayMarks.isSecretField(fields[0]));
        Assert.assertTrue(SessionReplayMarks.isSecretField(fields[1]));
        Assert.assertFalse(SessionReplayMarks.isSecretField(fields[2]));
    }

    /** A masking level this version does not know masks every text, and a missing one or what is no level hides what is sensitive */
    @Test
    public void unknownMaskingLevel_masksEveryText() throws Exception {
        for (String level : new String[] { "strict", "a level to come", "", "none" }) {
            Assert.assertEquals(level, SessionReplayHiddenScreens.TEXT, SessionReplaySettings.resolve(new JSONObject().put("rec_mask", level), null, 1000L).hidesEverywhere());
        }
        for (Object level : new Object[] { null, 5, true, JSONObject.NULL }) {
            Assert.assertEquals(String.valueOf(level), SessionReplayHiddenScreens.SENSITIVE, SessionReplaySettings.resolve(new JSONObject().put("rec_mask", level), null, 1000L).hidesEverywhere());
        }
        Assert.assertEquals("no settings", SessionReplayHiddenScreens.SENSITIVE, SessionReplaySettings.resolve(null, null, 1000L).hidesEverywhere());
        Assert.assertEquals(SessionReplayHiddenScreens.NOTHING, SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "inputs"), null, 1000L).hidesEverywhere());
        Assert.assertEquals(SessionReplayHiddenScreens.SENSITIVE, SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "sensitive"), null, 1000L).hidesEverywhere());
        Assert.assertEquals(SessionReplayHiddenScreens.PART, SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "partial"), null, 1000L).hidesEverywhere());
    }

    /** A field that says it takes a one-time code or a password is a secret, whatever its input type */
    @Test
    @SdkSuppress(minSdkVersion = 26)
    public void isSecretField_recognisesAutofillHints() throws Exception {
        for (String hint : new String[] { "smsOTPCode", "smsOTPCode1", "emailOTPCode", "2faAppOTPCode", "password", "newPassword" }) {
            Assert.assertTrue(hint, SessionReplayMarks.isSecretField(fieldWithHint(hint)));
        }
        Assert.assertFalse(SessionReplayMarks.isSecretField(fieldWithHint("emailAddress")));
    }

    private EditText fieldWithHint(String hint) throws Exception {
        return callOnMain(() -> {
            EditText field = new EditText(context);
            field.setInputType(InputType.TYPE_CLASS_NUMBER);
            field.setAutofillHints(hint);
            return field;
        });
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
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host, SessionReplayUploader.newExecutor(), 0);
        uploader.addChunk(new byte[] { 1, 2, 3 }, FakeHost.given("device-recorded"), "rec1", "stream1", 4, true, 10L, 20L, "{\"kind\":\"study\"}");

        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        synchronized (host.sentRequests) {
            FakeHost.SentRequest request = host.sentRequests.get(0);
            Assert.assertEquals("device-recorded", request.deviceId.id);
            Assert.assertEquals("rec1", request.fields.get("rid"));
            Assert.assertEquals("4", request.fields.get("seq"));
            Assert.assertEquals("1", request.fields.get("final"));
            Assert.assertEquals("/i/session-replays/chunk", request.endpoint);
            Assert.assertEquals("{\"kind\":\"study\"}", request.fields.get("meta"));
        }
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
        uploader.stop(true);
    }

    @Test
    public void uploader_sendsAChunkAfterTheDeviceIdChangedWithoutTheRecordedOneWhenNoneWasGiven() throws Exception {
        FakeHost host = new FakeHost();
        host.deviceId = "device-now";
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host, SessionReplayUploader.newExecutor(), 0);
        uploader.addChunk(new byte[] { 1 }, null, "rec1", "stream1", 0, false, 10L, 20L, "{}");

        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        synchronized (host.sentRequests) {
            Assert.assertEquals("device-now", host.sentRequests.get(0).deviceId.id);
        }
        uploader.stop(true);
    }

    /** A chunk waits on disk while networking is off and is sent once it is back on, without a restart */
    @Test
    public void uploader_sendsAWaitingChunkOnceNetworkingIsBackOn() throws Exception {
        FakeHost host = new FakeHost();
        host.networking = false;
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), host, SessionReplayUploader.newExecutor(), 200);
        uploader.addChunk(new byte[] { 1 }, FakeHost.given("device-1"), "rec1", "stream1", 0, true, 10L, 20L, "{}");

        Assert.assertFalse(host.sent.await(1, TimeUnit.SECONDS));
        Assert.assertEquals(1, srjobCount(directory));

        host.networking = true;
        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
        uploader.stop(true);
    }

    @Test
    public void uploader_keepsAChunkOnDiskUntilItIsSentAndSendsItAfterARestart() throws Exception {
        FakeHost offline = new FakeHost();
        offline.networking = false;
        SessionReplayUploader first = new SessionReplayUploader(new File(directory, "queue"), offline, SessionReplayUploader.newExecutor(), 0);
        first.addChunk(new byte[] { 9, 9 }, FakeHost.given("device-1"), "rec1", "stream1", 0, true, 10L, 20L, "{}");
        awaitIdle(first);
        Assert.assertEquals(1, srjobCount(directory));
        // the app closes: the chunk stays on disk for the next start
        first.stop(false);
        awaitIdle(first);
        Assert.assertEquals(1, srjobCount(directory));

        FakeHost online = new FakeHost();
        SessionReplayUploader second = new SessionReplayUploader(new File(directory, "queue"), online, SessionReplayUploader.newExecutor(), 0);
        Assert.assertTrue(online.sent.await(5, TimeUnit.SECONDS));
        synchronized (online.sentRequests) {
            Assert.assertEquals("device-1", online.sentRequests.get(0).deviceId.id);
        }
        awaitIdle(second);
        Assert.assertEquals(0, srjobCount(directory));
        second.stop(true);
    }

    @Test
    public void uploader_deletesWaitingChunksWhenStoppedWithRemoval() throws Exception {
        FakeHost offline = new FakeHost();
        offline.networking = false;
        SessionReplayUploader uploader = new SessionReplayUploader(new File(directory, "queue"), offline, SessionReplayUploader.newExecutor(), 0);
        uploader.addChunk(new byte[] { 1 }, FakeHost.given("device-1"), "rec1", "stream1", 0, false, 10L, 20L, "{}");
        uploader.addChunk(new byte[] { 2 }, FakeHost.given("device-1"), "rec1", "stream1", 1, true, 20L, 30L, "{}");
        awaitIdle(uploader);
        Assert.assertEquals(2, srjobCount(directory));

        uploader.stop(true);
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));

        // a chunk that comes after the stop is not taken
        uploader.addChunk(new byte[] { 3 }, FakeHost.given("device-1"), "rec1", "stream1", 2, true, 30L, 40L, "{}");
        awaitIdle(uploader);
        Assert.assertEquals(0, srjobCount(directory));
    }

    /** A halt deletes the waiting chunks at once, also while the server still has to answer to one, so that the next start sends none of them */
    @Test
    public void halt_deletesTheWaitingChunksWhileOneIsBeingSent() throws Exception {
        FakeHost offline = new FakeHost(directory);
        offline.networking = false;
        SessionReplayUploader earlier = new SessionReplayUploader(new File(directory, "queue"), offline, SessionReplayUploader.newExecutor(), 0);
        earlier.addChunk(new byte[] { 1 }, FakeHost.given("device-1"), "rec1", "stream1", 0, false, 10L, 20L, "{}");
        earlier.addChunk(new byte[] { 2 }, FakeHost.given("device-1"), "rec1", "stream1", 1, true, 20L, 30L, "{}");
        awaitIdle(earlier);
        earlier.stop(false);
        Assert.assertEquals(2, srjobCount(directory));

        FakeHost host = new FakeHost(directory);
        host.hold = new CountDownLatch(1);
        SessionReplayController controller = new SessionReplayController(context, host, new FakeScreens(), directory, null);
        Assert.assertTrue(host.started.await(SessionReplayUploader.RETRY_NOT_READY_SECONDS + 5, TimeUnit.SECONDS));
        shutdownOnMain(controller, true);
        Assert.assertEquals("the first one still waits for its answer", 0, host.sentCount());
        Assert.assertEquals(0, srjobCount(directory));

        host.hold.countDown();
        Thread.sleep(300);
        Assert.assertEquals("only the one that was on its way arrives", 1, host.attemptCount());
        Assert.assertEquals(0, srjobCount(directory));
    }

    // The recording ID

    @Test
    public void sendRecording_offTheMainThreadHandsOverTheIdAtOnceAndRecordsUnderIt() throws Exception {
        final SessionReplayController controller = new SessionReplayController(context, new FakeHost(), new FakeScreens(), directory, null);
        try {
            Assert.assertNull(controller.sendRecording("reason"));

            ((java.util.concurrent.atomic.AtomicBoolean) getField(controller, "capturing")).set(true);
            ((java.util.concurrent.atomic.AtomicBoolean) getField(controller, "bufferWanted")).set(true);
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
            List<?> recordings = ((SessionReplayKeptChunks) getField(controller, "keptChunks")).openRecordings();
            Assert.assertEquals(1, recordings.size());
            Assert.assertEquals(id, getField(recordings.get(0), "id"));
        } finally {
            controller.shutdown(true);
        }
    }

    // The device ID of a chunk

    /** Each chunk is sent under the device ID it was captured under, also when the ID changes before the recording is sent */
    @Test
    public void triggeredRecording_sendsEachChunkUnderTheDeviceIdItWasCapturedUnder() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.deviceId = "device-before";
        host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 1);
        SessionReplayController controller = null;
        try {
            harness.show(harness.onMain(() -> {
                TextView text = new TextView(harness.activity);
                text.setText("Checkout");
                return text;
            }));
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            Thread.sleep(600);
            Assert.assertNotNull(harness.onMain(() -> started.sendRecording("test")));

            // the user goes on with another device ID while the recording still goes on
            host.deviceId = "device-after";
            harness.onMain(() -> {
                started.onDeviceIdChanged(false);
                return null;
            });
            long deadline = System.currentTimeMillis() + SessionReplayUploader.RETRY_NOT_READY_SECONDS * 1000 + 10_000;
            while (!hasSentTheFinalChunk(host)) {
                Assert.assertTrue("the final chunk is not sent", System.currentTimeMillis() < deadline);
                Thread.sleep(100);
            }

            Map<Integer, String> deviceBySequence = new HashMap<>();
            synchronized (host.sentRequests) {
                for (FakeHost.SentRequest request : host.sentRequests) {
                    deviceBySequence.put(Integer.parseInt(request.fields.get("seq")), request.deviceId.id);
                }
            }
            int last = deviceBySequence.size() - 1;
            Assert.assertTrue(deviceBySequence.toString(), last >= 1);
            for (int sequence = 0; sequence < last; sequence++) {
                Assert.assertEquals(deviceBySequence.toString(), "device-before", deviceBySequence.get(sequence));
            }
            Assert.assertEquals(deviceBySequence.toString(), "device-after", deviceBySequence.get(last));
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
            TestFiles.deleteRecursively(host.directory);
        }
    }

    /** The device IDs the chunks of a recording wait to be sent under, or none before its last one is stored */
    @NonNull private static Set<String> waitingUnder(@NonNull FakeHost host, @Nullable String recording) {
        Set<String> deviceIds = new TreeSet<>();
        boolean isWhole = false;
        File[] files = new File(host.directory, "queue").listFiles((folder, name) -> name.endsWith(".srjob"));
        for (File file : files != null ? files : new File[0]) {
            JSONObject header = SessionReplayChunkFiles.readHeader(file);
            if (header != null && header.optString("rid").equals(recording)) {
                deviceIds.add(header.optString("device_id"));
                isWhole |= header.optBoolean("final");
            }
        }
        return isWhole ? deviceIds : Collections.<String>emptySet();
    }

    /**
     * A merge is over once its first device ID is in use again, also after the offline mode: what is recorded then is sent
     * under it, and what was recorded before the merge still under the second one
     */
    @Test
    public void merge_isOverOnceItsDeviceIdIsInUseAgain() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        try {
            for (boolean isOfflineBetween : new boolean[] { false, true }) {
                final FakeHost host = new FakeHost();
                host.deviceId = "guest";
                host.networking = false;
                host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 60);
                final SessionReplayController controller = harness.start(host);
                String before = harness.onMain(() -> controller.sendRecording("test"));
                String after = harness.onMain(() -> {
                    host.deviceId = "jane";
                    controller.onDeviceIdMerged("guest", FakeHost.given("jane"));
                    controller.onDeviceIdChanged(false);
                    if (isOfflineBetween) {
                        host.deviceId = null;
                        controller.onDeviceIdChanged(true);
                    }
                    host.deviceId = "guest";
                    controller.onDeviceIdChanged(true);
                    String recording = controller.sendRecording("test");
                    controller.stop();
                    return recording;
                });
                ReplayHarness.waitUntil("both recordings wait", () -> !waitingUnder(host, before).isEmpty() && !waitingUnder(host, after).isEmpty());
                Assert.assertEquals("offline between: " + isOfflineBetween, Collections.singleton("jane"), waitingUnder(host, before));
                Assert.assertEquals("offline between: " + isOfflineBetween, Collections.singleton("guest"), waitingUnder(host, after));
                shutdownOnMain(controller, true);
                TestFiles.deleteRecursively(host.directory);
            }
        } finally {
            harness.finish();
        }
    }

    /**
     * When another user goes on, the open recording ends and is sent as the user before and in their stream, nothing of it
     * is kept for the next one, and that one has a stream of their own
     */
    @Test
    public void anotherUser_endsTheOpenRecordingOfTheUserBefore() throws Exception {
        final AtomicReference<String> streamBefore = new AtomicReference<>();
        final FakeHost sentThrough = endsTheOpenRecordingAndSendsIt((host, controller) -> {
            streamBefore.set(host.currentStream());
            host.deviceId = "user-after";
            controller.onDeviceIdChanged(true);
            Assert.assertNotNull(host.currentStream());
            Assert.assertNotEquals(streamBefore.get(), host.currentStream());
        }, true);
        synchronized (sentThrough.sentRequests) {
            for (FakeHost.SentRequest request : sentThrough.sentRequests) {
                Assert.assertEquals(streamBefore.get(), request.fields.get("stream"));
            }
        }
    }

    /** A study that waits for a touch, as the user before was idle, records the next user at once */
    @Test
    public void anotherUser_isRecordedAtOnceForAStudyThatEndedIdle() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.settings = ReplayHarness.studySettings().put("rec", false);
        SessionReplayController controller = null;
        try {
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            setField(started, "lastActivity", 0L);
            long deadline = System.currentTimeMillis() + SessionReplayController.KEYFRAME_INTERVAL_MS + 5000;
            while (harness.onMain(started::isCapturing)) {
                Assert.assertTrue("the study goes on", System.currentTimeMillis() < deadline);
                Thread.sleep(100);
            }

            harness.onMain(() -> {
                started.onDeviceIdChanged(false);
                return null;
            });
            Assert.assertFalse("the same user still waits for a touch", harness.onMain(started::isCapturing));

            host.deviceId = "user-after";
            harness.onMain(() -> {
                started.onDeviceIdChanged(true);
                return null;
            });
            Assert.assertTrue(harness.onMain(started::isCapturing));
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
            TestFiles.deleteRecursively(host.directory);
        }
    }

    /** Without the consent nothing more is recorded, and what was recorded with it is still sent */
    @Test
    public void removedConsent_endsTheOpenRecordingAndStillSendsIt() throws Exception {
        endsTheOpenRecordingAndSendsIt((host, controller) -> {
            host.consent = false;
            controller.onConsentChanged(false);
        }, false);
    }

    /** A waiting chunk in which less is hidden than the settings ask for now is dropped, also in a run without the consent */
    @Test
    public void waitingChunkThatHidesLess_isDroppedWithoutTheConsentToo() throws Exception {
        final FakeHost host = new FakeHost();
        host.consent = false;
        host.networking = false;
        host.settings = new JSONObject().put("rec", true).put("rec_mask", "strict");
        JSONObject owner = new JSONObject().put("app_key", host.appKey).put("privacy", SessionReplaySettings.resolve(new JSONObject().put("rec_mask", "inputs"), null, 0).privacy());
        SessionReplayUploader earlier = new SessionReplayUploader(new File(host.directory, "queue"), host, SessionReplayUploader.newExecutor(), 0);
        earlier.addChunk(new byte[] { 1 }, FakeHost.given("device-1"), "rec1", "stream1", 0, true, 10L, 20L, "{}", owner);
        earlier.stop(false);
        awaitIdle(earlier);
        Assert.assertEquals(1, srjobCount(host.directory));

        final SessionReplayController controller = new SessionReplayController(context, host, new FakeScreens(), host.directory, null);
        try {
            controller.ensureCapture();
            ReplayHarness.waitUntil("the chunk is dropped", () -> srjobCount(host.directory) == 0);
        } finally {
            shutdownOnMain(controller, true);
            TestFiles.deleteRecursively(host.directory);
        }
    }

    /** What ends the recordings in progress */
    private interface Ending {
        void of(@NonNull FakeHost host, @NonNull SessionReplayController controller);
    }

    /**
     * Records a user, ends the recording in progress and waits until it is sent whole, as this user.
     *
     * @param ending what ends the recording
     * @param goesOn whether the screen is still read then
     * @return the host it was sent through
     */
    @NonNull private FakeHost endsTheOpenRecordingAndSendsIt(@NonNull Ending ending, boolean goesOn) throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.deviceId = "user-before";
        host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 60);
        SessionReplayController controller = null;
        try {
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            Thread.sleep(600);
            String recording = harness.onMain(() -> started.sendRecording("test"));
            Assert.assertNotNull(recording);

            harness.onMain(() -> {
                ending.of(host, started);
                return null;
            });
            SessionReplayKeptChunks kept = (SessionReplayKeptChunks) getField(started, "keptChunks");
            Assert.assertEquals("the recording is closed", 0, (int) harness.onMain(kept::openCount));
            Assert.assertEquals("nothing else is kept of the user", 0, (int) harness.onMain(kept::keptCount));
            Assert.assertEquals(goesOn, harness.onMain(started::isCapturing));

            long deadline = System.currentTimeMillis() + SessionReplayUploader.RETRY_NOT_READY_SECONDS * 1000 + 10_000;
            while (!hasSentTheFinalChunk(host)) {
                Assert.assertTrue("the final chunk is not sent", System.currentTimeMillis() < deadline);
                Thread.sleep(100);
            }
            synchronized (host.sentRequests) {
                for (FakeHost.SentRequest request : host.sentRequests) {
                    Assert.assertEquals("user-before " + recording, request.deviceId.id + " " + request.fields.get("rid"));
                }
            }
            return host;
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
            TestFiles.deleteRecursively(host.directory);
        }
    }

    /** Whether a chunk that ends its recording was sent */
    private static boolean hasSentTheFinalChunk(@NonNull FakeHost host) {
        synchronized (host.sentRequests) {
            for (FakeHost.SentRequest request : host.sentRequests) {
                if ("1".equals(request.fields.get("final"))) {
                    return true;
                }
            }
            return false;
        }
    }

    // The numbers of a study

    /** A study's max duration outside the 60 to 14400 seconds the dashboard allows is left out, so its first chunk does not end it */
    @Test
    public void study_withAMaxDurationOutOfRange_goesOnPastItsFirstChunk() throws Exception {
        Assert.assertEquals("0", finalFlagOfTheFirstStudyChunk("md", 0));
    }

    /** A study's idle time outside the 60 to 14400 seconds the dashboard allows is left out, so its first chunk does not end it */
    @Test
    public void study_withAnIdleTimeOutOfRange_goesOnPastItsFirstChunk() throws Exception {
        Assert.assertEquals("0", finalFlagOfTheFirstStudyChunk("idle", -5));
    }

    /**
     * Records a study whose answer carries the given number and waits for its first chunk.
     *
     * @return the final flag the first chunk was sent with
     */
    @NonNull private String finalFlagOfTheFirstStudyChunk(@NonNull String key, long value) throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        JSONObject settings = ReplayHarness.studySettings();
        settings.getJSONObject("rec_st").put(key, value);
        host.settings = settings;
        SessionReplayController controller = null;
        try {
            harness.show(harness.onMain(() -> {
                TextView text = new TextView(harness.activity);
                text.setText("Checkout");
                return text;
            }));
            controller = harness.start(host);
            Assert.assertTrue(host.sent.await(SessionReplayUploader.RETRY_NOT_READY_SECONDS * 1000 + SessionReplayController.KEYFRAME_INTERVAL_MS + 7000, TimeUnit.MILLISECONDS));
            synchronized (host.sentRequests) {
                return host.sentRequests.get(0).fields.get("final");
            }
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
            TestFiles.deleteRecursively(host.directory);
        }
    }

    // The limit of a day

    /** A recording past the daily limit is not made */
    @Test
    public void dailyLimit_refusesARecordingPastIt() throws Exception {
        final SessionReplayController controller = capturingController(2);
        try {
            Assert.assertNotNull(sendOnMain(controller, "one"));
            Assert.assertNotNull(sendOnMain(controller, "two"));
            Assert.assertNull(sendOnMain(controller, "three"));
        } finally {
            controller.shutdown(true);
        }
    }

    /** The recordings of the day count also after a restart */
    @Test
    public void dailyLimit_holdsForTheNextStart() throws Exception {
        final SessionReplayController first = capturingController(1);
        Assert.assertNotNull(sendOnMain(first, "one"));
        shutdownOnMain(first, false);

        final SessionReplayController second = capturingController(1);
        try {
            Assert.assertNull(sendOnMain(second, "two"));
        } finally {
            second.shutdown(true);
        }
    }

    /** A halt deletes the count of the day with the waiting chunks */
    @Test
    public void halt_forgetsTheCountOfTheDay() throws Exception {
        final SessionReplayController first = capturingController(1);
        Assert.assertNotNull(sendOnMain(first, "one"));
        shutdownOnMain(first, true);

        final SessionReplayController second = capturingController(1);
        try {
            Assert.assertNotNull(sendOnMain(second, "two"));
        } finally {
            second.shutdown(true);
        }
    }

    /** Strict masking from the server drops what was read with text before it: the kept chunks and those of open recordings */
    @Test
    public void strictMaskingFromTheServer_dropsTheFramesReadBefore() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 60).put("rec_mask", "inputs");
        SessionReplayController controller = null;
        try {
            harness.show(harness.onMain(() -> {
                TextView text = new TextView(harness.activity);
                text.setText("Card number");
                return text;
            }));
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            Thread.sleep(600);
            Assert.assertNotNull(harness.onMain(() -> started.sendRecording("test")));
            final SessionReplayKeptChunks kept = (SessionReplayKeptChunks) getField(started, "keptChunks");
            Assert.assertFalse(harness.onMain(() -> kept.openRecordings().get(0).chunks.isEmpty()));

            host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 60).put("rec_mask", "strict");
            harness.onMain(() -> {
                started.ensureCapture();
                return null;
            });
            Assert.assertTrue(harness.onMain(() -> kept.openRecordings().get(0).chunks.isEmpty()));
            Assert.assertEquals(0, (int) harness.onMain(kept::keptCount));
            Assert.assertEquals(SessionReplayHiddenScreens.TEXT, (int) harness.onMain(() -> ((SessionReplayRecorder) getField(started, "recorder")).hidesEverywhere));
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
        }
    }

    /** Going to the background ends the stream, so that requests sent meanwhile carry no recording */
    @Test
    public void background_endsTheRecordingStream() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.settings = new JSONObject().put("rec", true).put("rec_sr", 1);
        SessionReplayController controller = null;
        try {
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            Assert.assertNotNull(host.currentStream());

            harness.onMain(() -> {
                started.onAppBackgrounded();
                return null;
            });
            Assert.assertNull(host.currentStream());
            Assert.assertFalse(harness.onMain(started::isCapturing));
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
        }
    }

    /** The key of a trigger longer than the limit is cut to it in the event that starts the recording */
    @Test
    public void trigger_withAKeyPastTheLimit_isCutToIt() throws Exception {
        final ReplayHarness harness = new ReplayHarness();
        final FakeHost host = new FakeHost();
        host.settings = new JSONObject().put("rec", true).put("rec_sr", 1).put("rec_a", 60);
        SessionReplayController controller = null;
        try {
            final SessionReplayController started = harness.start(host);
            controller = started;
            ReplayHarness.waitUntil("capture", () -> harness.onMain(started::isCapturing));
            StringBuilder reason = new StringBuilder();
            for (int index = 0; index < 300; index++) {
                reason.append('k');
            }
            Assert.assertNotNull(harness.onMain(() -> started.sendRecording(reason.toString())));

            List<FakeHost.RecordedEvent> starts = host.eventsWithKey(SessionReplayController.EVENT_RECORDING_START);
            Assert.assertEquals(1, starts.size());
            Assert.assertEquals(256, ((String) starts.get(0).segmentation.get("trigger_key")).length());
        } finally {
            if (controller != null) {
                controller.shutdown(true);
            }
            harness.finish();
        }
    }

    /** Triggers and a halt on the main thread leave the file of the daily count to the pack thread */
    @Test
    public void countOfTheDay_isReadAndWrittenOffTheMainThread() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        final SessionReplayController controller = capturingController(5);
        final List<String> violations = new CopyOnWriteArrayList<>();
        final StrictMode.ThreadPolicy[] before = new StrictMode.ThreadPolicy[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            before[0] = StrictMode.getThreadPolicy();
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites()
                .penaltyListener(Runnable::run, violation -> {
                    String trace = Log.getStackTraceString(violation);
                    if (trace.contains(SessionReplayController.class.getName()) || trace.contains(SessionReplayDayCount.class.getName())) {
                        violations.add(trace);
                    }
                }).build());
            controller.sendRecording("one");
            controller.sendRecording("two");
            controller.shutdown(true);
        });
        // a violation on a thread with a looper reaches the listener of the policy in place at the next message
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> StrictMode.setThreadPolicy(before[0]));
        Assert.assertEquals(Collections.emptyList(), violations);
    }

    /** A triggered recording packs its chunks and measures their size on the pack thread, never on the main thread */
    @Test
    @SuppressWarnings("unchecked")
    public void triggeredRecording_packsAndMeasuresItsChunksOffTheMainThread() throws Exception {
        final SessionReplayController controller = capturingController(5);
        setField(((java.util.concurrent.atomic.AtomicReference<?>) getField(controller, "currentSettings")).get(), "after", 0L);
        final List<Thread> packedOn = new CopyOnWriteArrayList<>();
        final List<Thread> measuredOn = new CopyOnWriteArrayList<>();

        // a style that tells when it is looked up while packing, and a value that tells when it is written out to be measured
        ViewGroup screen = buildScreen();
        SessionReplayRecorder recorder = new SessionReplayRecorder();
        List<Object> frame = callOnMain(() -> recorder.captureFrame(Collections.singletonList((View) screen), true, System.currentTimeMillis()));
        List<Object> node = ((List<List<Object>>) frame.get(4)).get(0);
        node.set(7, new ArrayList<String>((List<String>) node.get(7)) {
            @Override public int hashCode() {
                packedOn.add(Thread.currentThread());
                return super.hashCode();
            }
        });
        frame.set(1, new Object() {
            @Override public String toString() {
                measuredOn.add(Thread.currentThread());
                return "0";
            }
        });

        SessionReplayOpenChunk open = new SessionReplayOpenChunk();
        open.t0 = System.currentTimeMillis() - 1000;
        open.screen = new JSONObject();
        open.frames.add(frame);
        setField(controller, "recorder", recorder);
        setField(controller, "currentChunk", open);

        try {
            Assert.assertNotNull(sendOnMain(controller, "spy"));
            // the recording is sent at the next message of the main thread, which hands its chunks to the pack thread
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> { });
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> { });
            ((ExecutorService) getField(controller, "packExecutor")).submit(() -> { }).get(5, TimeUnit.SECONDS);

            Thread main = context.getMainLooper().getThread();
            Assert.assertFalse(packedOn.isEmpty());
            Assert.assertFalse(measuredOn.isEmpty());
            Assert.assertFalse(packedOn.toString(), packedOn.contains(main));
            Assert.assertFalse(measuredOn.toString(), measuredOn.contains(main));
        } finally {
            shutdownOnMain(controller, true);
        }
    }

    // The screen

    /** The screen size comes from the application context without a window manager, at the size a window gets */
    @Test
    public void screen_fromTheApplicationContext_usesNoWindowManager() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S);
        final List<String> violations = new CopyOnWriteArrayList<>();
        StrictMode.VmPolicy before = StrictMode.getVmPolicy();
        StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().detectIncorrectContextUse()
            .penaltyListener(Runnable::run, violation -> violations.add(Log.getStackTraceString(violation))).build());
        JSONObject screen;
        try {
            screen = SessionReplayScreen.describe(context.getApplicationContext());
        } finally {
            StrictMode.setVmPolicy(before);
        }
        Assert.assertEquals(Collections.emptyList(), violations);

        // the size the window manager of a window context gives for the same display
        Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Rect bounds = context.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            .getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        float density = context.getResources().getDisplayMetrics().density;
        Assert.assertEquals(Math.round(bounds.width() / density), screen.getInt("w"));
        Assert.assertEquals(Math.round(bounds.height() / density), screen.getInt("h"));
    }

    /**
     * A controller that keeps the screen with the given daily limit, as some time after its start: its consent and settings
     * are there, and its pack thread has read what the last start stored.
     */
    @NonNull private SessionReplayController capturingController(long maxPerDay) throws Exception {
        SessionReplayController controller = new SessionReplayController(context, new FakeHost(), new FakeScreens(), directory, null);
        ((java.util.concurrent.atomic.AtomicBoolean) getField(controller, "capturing")).set(true);
        ((java.util.concurrent.atomic.AtomicBoolean) getField(controller, "bufferWanted")).set(true);
        setField(((java.util.concurrent.atomic.AtomicReference<?>) getField(controller, "currentSettings")).get(), "maxPerDay", maxPerDay);
        ((ExecutorService) getField(controller, "packExecutor")).submit(() -> { }).get(5, TimeUnit.SECONDS);
        return controller;
    }

    /** Asks for a recording on the main thread, where it is made at once */
    @Nullable private String sendOnMain(@NonNull SessionReplayController controller, @NonNull String reason) throws Exception {
        return callOnMain(() -> controller.sendRecording(reason));
    }

    /** Shuts a controller down on the main thread and waits until its background work is done */
    private static void shutdownOnMain(@NonNull SessionReplayController controller, boolean removeChunks) throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> controller.shutdown(removeChunks));
        ExecutorService packExecutor = (ExecutorService) getField(controller, "packExecutor");
        Assert.assertTrue(packExecutor.awaitTermination(5, TimeUnit.SECONDS));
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
}
