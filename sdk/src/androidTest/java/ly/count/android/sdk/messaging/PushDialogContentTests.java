package ly.count.android.sdk.messaging;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.HashMap;
import java.util.Map;
import ly.count.android.sdk.TestUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The content of the dialog the SDK shows for a message with media while the app is in the
 * foreground ({@link CountlyPush#mediaDialogContent}): its title, picture and text stay in view on a
 * screen held sideways, and an upright screen shows the picture at the dialog's full width.
 */
@RunWith(AndroidJUnit4.class)
public class PushDialogContentTests {
    /** A phone held sideways: the screen's height and the width of the dialog's content on it, in dp. */
    private static final int SIDEWAYS_SCREEN_HEIGHT_DP = 411;
    private static final int SIDEWAYS_DIALOG_WIDTH_DP = 530;
    /** The same phone upright. */
    private static final int UPRIGHT_SCREEN_HEIGHT_DP = 915;
    private static final int UPRIGHT_DIALOG_WIDTH_DP = 358;

    private Context context;
    private float density;

    @Before
    public void setUp() {
        context = TestUtils.getContext();
        density = context.getResources().getDisplayMetrics().density;
    }

    /**
     * Held sideways, a square picture takes the share of the screen's height it is given, whole and
     * not cropped, and the text follows it.
     */
    @Test
    public void sideways_pictureKeepsToItsShareOfTheScreen() {
        Context sideways = screen(SIDEWAYS_SCREEN_HEIGHT_DP, Configuration.ORIENTATION_LANDSCAPE);
        View content = measured(sideways, message("A push with a picture."), square(), px(SIDEWAYS_DIALOG_WIDTH_DP), View.MeasureSpec.UNSPECIFIED, 0);
        ImageView picture = child(content, ImageView.class, 0);
        TextView text = child(content, TextView.class, 1);

        int screenHeight = (int) (SIDEWAYS_SCREEN_HEIGHT_DP * density + 0.5f);
        Assert.assertEquals((int) (screenHeight * CountlyPush.DIALOG_MEDIA_MAX_SCREEN_SHARE), picture.getHeight());
        Assert.assertEquals(px(SIDEWAYS_DIALOG_WIDTH_DP), picture.getWidth());

        RectF shown = shownArea(picture);
        float innerHeight = picture.getHeight() - picture.getPaddingTop() - picture.getPaddingBottom();
        Assert.assertEquals(innerHeight, shown.height(), 1f);
        Assert.assertEquals(shown.height(), shown.width(), 1f);
        Assert.assertTrue("the picture is cropped: " + shown, shown.left >= picture.getPaddingLeft() - 1f && shown.right <= picture.getWidth() - picture.getPaddingRight() + 1f);

        Assert.assertEquals("A push with a picture.", text.getText().toString());
        Assert.assertTrue(text.getTop() >= picture.getBottom());
    }

    /**
     * Upright, the picture fits the dialog's width with its own proportions: its share of the
     * screen's height leaves it whole there.
     */
    @Test
    public void upright_pictureFillsTheDialogsWidth() {
        Context upright = screen(UPRIGHT_SCREEN_HEIGHT_DP, Configuration.ORIENTATION_PORTRAIT);
        View content = measured(upright, message("A push with a picture."), square(), px(UPRIGHT_DIALOG_WIDTH_DP), View.MeasureSpec.UNSPECIFIED, 0);
        ImageView picture = child(content, ImageView.class, 0);

        Assert.assertEquals(px(UPRIGHT_DIALOG_WIDTH_DP), picture.getWidth());
        Assert.assertEquals(picture.getWidth(), picture.getHeight());
        RectF shown = shownArea(picture);
        Assert.assertEquals(picture.getWidth() - picture.getPaddingLeft() - picture.getPaddingRight(), shown.width(), 1f);
    }

    /**
     * Text too long for the room the dialog has scrolls, so all of it can be read.
     */
    @Test
    public void longText_scrolls() {
        StringBuilder longText = new StringBuilder();
        for (int line = 0; line < 60; line++) {
            longText.append("A line of a long push text.\n");
        }
        Context sideways = screen(SIDEWAYS_SCREEN_HEIGHT_DP, Configuration.ORIENTATION_LANDSCAPE);
        View content = measured(sideways, message(longText.toString()), square(), px(SIDEWAYS_DIALOG_WIDTH_DP), View.MeasureSpec.AT_MOST, px(200));

        Assert.assertEquals(px(200), content.getHeight());
        Assert.assertTrue("the dialog's content does not scroll", content.canScrollVertically(1));
    }

    /**
     * Without a picture, because it could not be loaded, the dialog shows the title and the text.
     */
    @Test
    public void noPicture_titleAndText() {
        Context sideways = screen(SIDEWAYS_SCREEN_HEIGHT_DP, Configuration.ORIENTATION_LANDSCAPE);
        View content = measured(sideways, message("No picture arrived."), null, px(SIDEWAYS_DIALOG_WIDTH_DP), View.MeasureSpec.UNSPECIFIED, 0);
        ViewGroup column = (ViewGroup) ((ViewGroup) content).getChildAt(0);

        Assert.assertEquals(2, column.getChildCount());
        Assert.assertEquals("Pixel push", ((TextView) column.getChildAt(0)).getText().toString());
        Assert.assertEquals("No picture arrived.", ((TextView) column.getChildAt(1)).getText().toString());
    }

    /**
     * A context whose screen has the given height and orientation, the rest as the device's.
     *
     * @param heightDp the screen's height
     * @param orientation portrait or landscape
     * @return the context
     */
    private Context screen(int heightDp, int orientation) {
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.screenHeightDp = heightDp;
        configuration.orientation = orientation;
        return context.createConfigurationContext(configuration);
    }

    /**
     * The dialog's content for a message, measured and laid out at a width, on the main thread as a
     * dialog lays it out.
     *
     * @param screen the context the content is made in
     * @param msg the message
     * @param bitmap its picture, or null
     * @param width the dialog's width for its content, in pixels
     * @param heightMode how the dialog bounds the content's height
     * @param height the bound, in pixels, for a bounded mode
     * @return the content
     */
    private View measured(Context screen, CountlyPush.Message msg, Bitmap bitmap, int width, int heightMode, int height) {
        View[] content = new View[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View view = CountlyPush.mediaDialogContent(screen, msg, bitmap);
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, heightMode));
            view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
            content[0] = view;
        });
        return content[0];
    }

    /**
     * The view of a type at a place in the content's column.
     *
     * @param content the dialog's content
     * @param type the view's type
     * @param index its place after the title
     * @param <T> the view's type
     * @return the view
     */
    private static <T extends View> T child(View content, Class<T> type, int index) {
        ViewGroup column = (ViewGroup) ((ViewGroup) content).getChildAt(0);
        return type.cast(column.getChildAt(index + 1));
    }

    /**
     * Where a picture's image is drawn inside its view.
     *
     * @param picture the picture's view, laid out
     * @return the area, in the view's pixels
     */
    private static RectF shownArea(ImageView picture) {
        RectF area = new RectF(0, 0, picture.getDrawable().getIntrinsicWidth(), picture.getDrawable().getIntrinsicHeight());
        Matrix matrix = new Matrix(picture.getImageMatrix());
        matrix.postTranslate(picture.getPaddingLeft(), picture.getPaddingTop());
        matrix.mapRect(area);
        return area;
    }

    /**
     * A message with a title, a text and a picture's address.
     *
     * @param text the message's text
     * @return the message
     */
    private static CountlyPush.Message message(String text) {
        Map<String, String> data = new HashMap<>();
        data.put("c.i", "0123456789abcdef01234567");
        data.put("title", "Pixel push");
        data.put("message", text);
        data.put("c.m", "https://server.example/picture.png");
        return CountlyPush.decodeMessage(data);
    }

    /**
     * A square picture, larger than any dialog shows it.
     *
     * @return the picture
     */
    private static Bitmap square() {
        Bitmap bitmap = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.GRAY);
        return bitmap;
    }

    /**
     * A length in pixels on this device.
     *
     * @param dp the length in dp
     * @return the pixels
     */
    private int px(int dp) {
        return (int) (dp * density + 0.5f);
    }
}
