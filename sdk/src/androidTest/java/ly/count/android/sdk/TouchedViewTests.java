package ly.count.android.sdk;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.test.annotation.UiThreadTest;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Which view a touch is for: the one Android gives it to. The views are laid out by hand, 300 x 300 pixels, without a screen
 */
@RunWith(AndroidJUnit4.class)
public class TouchedViewTests {
    private Context context;
    private FrameLayout root;

    @Before
    public void setUp() {
        context = TestUtils.getContext();
        root = place(new FrameLayout(context), 0, 0, 300, 300);
    }

    /** Gives a view its place in its parent */
    private static <T extends View> T place(@NonNull T view, int left, int top, int right, int bottom) {
        view.layout(left, top, right, bottom);
        return view;
    }

    /** Puts a view into a group */
    private static <T extends View> T add(@NonNull ViewGroup group, @NonNull T view, int left, int top, int right, int bottom) {
        group.addView(view);
        return place(view, left, top, right, bottom);
    }

    /** A view that is moved, turned, mirrored or enlarged is found where it is drawn, and not where it was laid out */
    @Test
    @UiThreadTest
    public void findsAViewWhereItIsDrawn() {
        //60 x 30 around (130, 115)
        Button button = add(root, new Button(context), 100, 100, 160, 130);
        Assert.assertSame(button, TouchedView.find(root, 105, 105));
        Assert.assertSame(root, TouchedView.find(root, 130, 90));

        button.setRotation(90);
        Assert.assertSame(button, TouchedView.find(root, 130, 90));
        Assert.assertSame(root, TouchedView.find(root, 105, 105));

        button.setRotation(0);
        button.setScaleX(-2);
        Assert.assertSame(button, TouchedView.find(root, 75, 105));
        Assert.assertSame(button, TouchedView.find(root, 185, 105));

        button.setScaleX(1);
        button.setTranslationY(100);
        Assert.assertSame(button, TouchedView.find(root, 105, 205));
        Assert.assertSame(root, TouchedView.find(root, 105, 105));

        button.setTranslationY(0);
        button.setScaleX(0);
        Assert.assertSame(root, TouchedView.find(root, 130, 115));

        button.setScaleX(1);
        button.setVisibility(View.INVISIBLE);
        Assert.assertSame(root, TouchedView.find(root, 130, 115));
    }

    /** A view that scrolls keeps the touch, so what it covers is not found. One that does not scroll or react lets it through */
    @Test
    @UiThreadTest
    public void aViewThatScrollsKeepsTheTouch() {
        Button covered = add(root, new Button(context), 0, 0, 300, 300);
        ScrollView sheet = add(root, new ScrollView(context), 0, 0, 300, 300);
        FrameLayout content = add(sheet, new FrameLayout(context), 0, 0, 300, 600);
        TextView text = add(content, new TextView(context), 0, 0, 300, 100);
        Button inside = add(content, new Button(context), 0, 400, 300, 500);
        Assert.assertSame(text, TouchedView.find(root, 150, 50));

        sheet.scrollTo(0, 300);
        Assert.assertSame(inside, TouchedView.find(root, 150, 150));

        root.removeView(sheet);
        add(root, new FrameLayout(context), 0, 0, 300, 300);
        Assert.assertSame(covered, TouchedView.find(root, 150, 50));
    }
}
