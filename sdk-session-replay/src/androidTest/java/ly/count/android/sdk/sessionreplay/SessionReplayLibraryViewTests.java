package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineHeightSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** How the recorder reads views that a UI library such as React Native draws in its own way */
@RunWith(AndroidJUnit4.class)
public class SessionReplayLibraryViewTests {
    private static final int BLUE = 0xFF0000FF;

    private Context context;
    private float density;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        density = context.getResources().getDisplayMetrics().density;
    }

    private int dp(float value) {
        return Math.round(value * density);
    }

    /** Reads one view on an otherwise empty screen, at 10, 20 */
    @SuppressWarnings("unchecked")
    @NonNull private List<List<Object>> read(@NonNull View view, int width, int height) {
        AtomicReference<List<List<Object>>> nodes = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            FrameLayout screen = new FrameLayout(context);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(width), dp(height));
            params.leftMargin = dp(10);
            params.topMargin = dp(20);
            screen.addView(view, params);
            Point size = SessionReplayScreen.sizePx(context);
            screen.measure(View.MeasureSpec.makeMeasureSpec(size.x, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.y, View.MeasureSpec.EXACTLY));
            screen.layout(0, 0, size.x, size.y);
            nodes.set((List<List<Object>>) new SessionReplayRecorder().captureFrame(Collections.singletonList((View) screen), true, 1000L).get(4));
        });
        return nodes.get();
    }

    /** The last node, which is the view or what is inside it */
    @NonNull private static List<Object> last(@NonNull List<List<Object>> nodes) {
        return nodes.get(nodes.size() - 1);
    }

    @SuppressWarnings("unchecked")
    @NonNull private static List<String> styleOf(@NonNull List<Object> node) {
        return (List<String>) node.get(7);
    }

    private static float length(@NonNull String css) {
        return Float.parseFloat(css.substring(0, css.indexOf("px")));
    }

    @NonNull private TextView label(@NonNull CharSequence text) {
        TextView[] made = new TextView[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            made[0] = new TextView(context);
            made[0].setTextColor(Color.GRAY);
            made[0].setText(text);
        });
        return made[0];
    }

    /** Draws a box with round corners and a border on each side as thick as given */
    private static final class BoxDrawable extends Drawable {
        private final int fill;
        private final float radius;
        private final int[] borders;

        BoxDrawable(int fill, float radius, int... borders) {
            this.fill = fill;
            this.radius = radius;
            this.borders = borders;
        }

        @Override public void draw(@NonNull Canvas canvas) {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            RectF box = new RectF(getBounds());
            canvas.save();
            Path shape = new Path();
            shape.addRoundRect(box, radius, radius, Path.Direction.CW);
            canvas.clipPath(shape);
            if (fill != 0) {
                paint.setColor(fill);
                canvas.drawRect(box, paint);
            }
            paint.setColor(BLUE);
            canvas.drawRect(box.left, box.top, box.right, box.top + borders[0], paint);
            canvas.drawRect(box.right - borders[1], box.top, box.right, box.bottom, paint);
            canvas.drawRect(box.left, box.bottom - borders[2], box.right, box.bottom, paint);
            canvas.drawRect(box.left, box.top, box.left + borders[3], box.bottom, paint);
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) {
        }

        @Override public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** One background in layers, as React Native draws it */
    private static final class LayeredBox extends LayerDrawable {
        LayeredBox(@NonNull Drawable... layers) {
            super(layers);
        }
    }

    @NonNull private List<String> boxStyle(@NonNull Drawable background) {
        View box = new View(context);
        box.setBackground(background);
        return styleOf(last(read(box, 120, 48)));
    }

    @Test
    public void text_hasTheLookOfTheSpansOnIt() {
        SpannableString text = new SpannableString("Add to cart");
        text.setSpan(new ForegroundColorSpan(BLUE), 0, text.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, text.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        text.setSpan(new AbsoluteSizeSpan(dp(20)), 0, text.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        text.setSpan((LineHeightSpan) (source, start, end, top, height, metrics) -> {
            metrics.ascent = -dp(30);
            metrics.descent = dp(10);
            metrics.top = metrics.ascent;
            metrics.bottom = metrics.descent;
        }, 0, text.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);

        List<String> style = styleOf(last(read(label(text), 200, 60)));

        Assert.assertEquals("rgb(0, 0, 255)", style.get(1));
        Assert.assertEquals(20f, length(style.get(4)), 0.5f);
        Assert.assertEquals("700", style.get(5));
        Assert.assertEquals(40f, length(style.get(10)), 1f);
    }

    @Test
    public void text_keepsItsLookWhenOnlyAWordHasAnother() {
        SpannableString text = new SpannableString("Read the terms before you go on");
        text.setSpan(new ForegroundColorSpan(BLUE), 9, 14, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), 9, 14, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        List<String> style = styleOf(last(read(label(text), 300, 40)));

        Assert.assertEquals("rgb(136, 136, 136)", style.get(1));
        Assert.assertEquals("400", style.get(5));
    }

    @Test
    public void text_onOneLineIsCutWhereTheViewCutsIt() {
        TextView label = label("One line only, cut at the end because it is much longer than its view");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            label.setMaxLines(1);
            label.setEllipsize(TextUtils.TruncateAt.END);
        });

        String text = (String) last(read(label, 150, 24)).get(8);

        Assert.assertTrue(text, text.startsWith("One line"));
        Assert.assertTrue(text, text.endsWith("…"));
        Assert.assertFalse(text, text.contains("longer than its view"));
    }

    /** Named as the span React Native keeps the room of a view between words with */
    private static final class TextInlineViewPlaceholderSpan extends ReplacementSpan {
        @Override public int getSize(@NonNull Paint paint, CharSequence text, int start, int end, @Nullable Paint.FontMetricsInt metrics) {
            return Math.round(paint.measureText(" ") * 5);
        }

        @Override public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, @NonNull Paint paint) {
        }
    }

    @Test
    public void text_hasRoomForAViewBetweenItsWords() {
        SpannableString text = new SpannableString("Rated 0 today");
        text.setSpan(new TextInlineViewPlaceholderSpan(), 6, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        Assert.assertEquals("Rated       today", last(read(label(text), 300, 40)).get(8));
    }

    @Test
    public void background_inLayersIsReadAsOneBox() {
        List<String> style = boxStyle(new LayeredBox(new BoxDrawable(Color.WHITE, dp(12), 0, 0, 0, 0), new BoxDrawable(0, dp(12), dp(2), dp(2), dp(2), dp(2))));

        Assert.assertEquals("rgb(255, 255, 255)", style.get(0));
        Assert.assertTrue(style.get(2), style.get(2).endsWith(" solid rgb(0, 0, 255)"));
        Assert.assertEquals(2f, length(style.get(2)), 0.5f);
        Assert.assertEquals(12f, length(style.get(3)), 1.5f);
        Assert.assertEquals(11, style.size());
    }

    @Test
    public void background_withABorderOnOneSideHasItOnThatSide() {
        List<String> style = boxStyle(new LayeredBox(new ColorDrawable(Color.WHITE), new BoxDrawable(0, 0, 0, 0, 0, dp(5))));

        Assert.assertEquals("rgb(255, 255, 255)", style.get(0));
        Assert.assertEquals("", style.get(2));
        Assert.assertEquals("", style.get(3));
        String[] sides = style.get(13).split(";", -1);
        Assert.assertEquals(4, sides.length);
        Assert.assertEquals("", sides[0] + sides[1] + sides[2]);
        Assert.assertEquals(5f, length(sides[3]), 0.5f);
        Assert.assertTrue(sides[3], sides[3].endsWith(" solid rgb(0, 0, 255)"));
    }

    /** Draws a dashed line around a box, with a gap in the middle of two of its sides */
    private static final class DashedBox extends Drawable {
        private final float line;

        DashedBox(float line) {
            this.line = line;
        }

        @Override public void draw(@NonNull Canvas canvas) {
            Paint paint = new Paint();
            paint.setColor(BLUE);
            float width = getBounds().width();
            float height = getBounds().height();
            float gap = line * 1.5f;
            canvas.drawRect(0, 0, width, line, paint);
            canvas.drawRect(0, 0, line, height, paint);
            canvas.drawRect(0, height - line, width / 2 - gap, height, paint);
            canvas.drawRect(width / 2 + gap, height - line, width, height, paint);
            canvas.drawRect(width - line, 0, width, height / 2 - gap, paint);
            canvas.drawRect(width - line, height / 2 + gap, width, height, paint);
        }

        @Override public void setAlpha(int alpha) {
        }

        @Override public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    @Test
    public void background_withADashedBorderHasItOnEverySide() {
        List<String> style = boxStyle(new DashedBox(dp(2)));

        Assert.assertEquals("2px dashed rgb(0, 0, 255)", style.get(2));
        Assert.assertEquals(11, style.size());
    }

    @Test
    public void background_withNoBorderHasNone() {
        List<String> style = boxStyle(new BoxDrawable(Color.RED, dp(24), 0, 0, 0, 0));

        Assert.assertEquals("rgb(255, 0, 0)", style.get(0));
        Assert.assertEquals("", style.get(2));
        Assert.assertEquals(24f, length(style.get(3)), 1.5f);
        Assert.assertEquals(11, style.size());
    }

    @Test
    public void spinner_isADottedRing() {
        ProgressBar[] made = new ProgressBar[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            made[0] = new ProgressBar(context);
            made[0].setPadding(0, 0, 0, 0);
            made[0].setIndeterminateTintList(android.content.res.ColorStateList.valueOf(BLUE));
        });

        List<Object> ring = last(read(made[0], 60, 40));

        Assert.assertEquals(20, ring.get(3));
        Assert.assertEquals(40, ring.get(5));
        Assert.assertEquals(40, ring.get(6));
        Assert.assertTrue(styleOf(ring).get(2), styleOf(ring).get(2).endsWith(" dotted rgb(0, 0, 255)"));
    }

    /** Names a view of another window as its own, as the view of a React Native modal does */
    private static final class ModalHost extends FrameLayout {
        private final View shownElsewhere;

        ModalHost(@NonNull Context context, @NonNull View shownElsewhere) {
            super(context);
            this.shownElsewhere = shownElsewhere;
        }

        @Override public int getChildCount() {
            return shownElsewhere == null ? 0 : 1;
        }

        @Override public View getChildAt(int index) {
            return shownElsewhere;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        }
    }

    @Test
    public void view_ofAnotherWindowIsNotReadInTheOneThatNamesIt() {
        TextView title = label("Modal title");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            FrameLayout dialog = new FrameLayout(context);
            dialog.addView(title);
            dialog.measure(View.MeasureSpec.makeMeasureSpec(dp(200), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dp(100), View.MeasureSpec.EXACTLY));
            dialog.layout(0, 0, dp(200), dp(100));
        });

        for (List<Object> node : read(new ModalHost(context, title), 200, 100)) {
            Assert.assertNotEquals("Modal title", node.get(8));
        }
    }

    /** Shows one page at a time, by its name as the pagers of the support libraries do */
    private static final class TestViewPager extends FrameLayout {
        TestViewPager(@NonNull Context context) {
            super(context);
        }
    }

    /** A page fills the pager; what is in a card at its top, which cuts what it holds to its shape, is read, and the page beside it is not */
    @Test
    public void captureFrame_readsCardsAtTheEdgeOfAPageAndNotThePageBesideIt() {
        TestViewPager pager = new TestViewPager(context);
        pager.setClipToOutline(true);
        for (int index = 0; index < 2; index++) {
            FrameLayout page = new FrameLayout(context);
            FrameLayout card = new FrameLayout(context);
            card.setBackgroundColor(BLUE);
            card.setClipToOutline(true);
            TextView label = new TextView(context);
            label.setText(index == 0 ? "Search" : "Not seen");
            card.addView(label);
            page.addView(card, new FrameLayout.LayoutParams(dp(200), dp(48)));
            page.setTranslationX(dp(300) * index);
            pager.addView(page);
        }
        String nodes = read(pager, 300, 500).toString();
        Assert.assertTrue(nodes, nodes.contains("Search"));
        Assert.assertFalse(nodes, nodes.contains("Not seen"));
    }
}
