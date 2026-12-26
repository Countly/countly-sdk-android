package ly.count.android.sdk;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;

/**
 * Rage clicks: which taps in the window of an activity record one, what the event has, and that the app gets its input as
 * if the SDK was not there.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleClicksTests {
    private static final int BUTTON_ID = android.R.id.button1;
    private static final String SECOND_INSTANCE = "rageClicks";

    /**
     * A screen with a button that has an ID, an image in a clickable frame without one, and a button that is tapped fast on
     * purpose. They are in the middle, away from the system bars, and small enough for any screen. Declared in
     * sdk/src/androidTest/AndroidManifest.xml.
     */
    public static class TapActivity extends Activity {
        private static final int WIDTH_PX = 100;
        private static final int HEIGHT_PX = 60;
        final List<Integer> touches = Collections.synchronizedList(new ArrayList<>());
        Button button;
        ImageView image;
        Button stepper;

        @Override
        protected void onCreate(@Nullable Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            button = new Button(this);
            button.setId(BUTTON_ID);
            image = new ImageView(this);
            FrameLayout frame = new FrameLayout(this);
            frame.setClickable(true);
            frame.addView(image, new FrameLayout.LayoutParams(WIDTH_PX, HEIGHT_PX));
            stepper = new Button(this);
            LinearLayout quantity = new LinearLayout(this);
            quantity.setTag("quantity " + TouchedView.IGNORE_TAG);
            quantity.addView(stepper, new LinearLayout.LayoutParams(WIDTH_PX, HEIGHT_PX));

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.addView(button, new LinearLayout.LayoutParams(WIDTH_PX, HEIGHT_PX));
            root.addView(frame, new LinearLayout.LayoutParams(WIDTH_PX, HEIGHT_PX));
            root.addView(quantity, new LinearLayout.LayoutParams(WIDTH_PX, HEIGHT_PX));
            setContentView(root);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            touches.add(event.getActionMasked());
            return super.dispatchTouchEvent(event);
        }
    }

    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final List<Countly> instances = new ArrayList<>();
    private ActivityScenario<TapActivity> scenario;
    private TapActivity activity;
    //when the next tap goes down, on the clock of touch events
    private long now;

    @Before
    public void setUp() {
        Countly.sharedInstance().halt();
        scenario = ActivityScenario.launch(TapActivity.class);
        AtomicReference<TapActivity> launched = new AtomicReference<>();
        scenario.onActivity(launched::set);
        activity = launched.get();
        instrumentation.waitForIdleSync();
        now = SystemClock.uptimeMillis();
    }

    @After
    public void tearDown() {
        for (Countly instance : instances) {
            instance.halt();
        }
        Countly.removeInstance(SECOND_INSTANCE);
        scenario.close();
    }

    /** Starts an instance while the activity is shown */
    private Countly start(@NonNull CountlyConfig config) {
        Countly countly = new Countly().init(config.setInitialActivity(activity));
        instances.add(countly);
        instrumentation.waitForIdleSync();
        return countly;
    }

    /** A config that records rage clicks */
    private static CountlyConfig rageClickConfig() {
        return TestUtils.createBaseConfig().enableRageClickTracking();
    }

    /** Hands touch events to the window as the system does, all on the main thread */
    private void send(@NonNull final MotionEvent... events) {
        instrumentation.runOnMainSync(() -> {
            for (MotionEvent event : events) {
                activity.getWindow().getCallback().dispatchTouchEvent(event);
                event.recycle();
            }
        });
    }

    /** The middle of a view in the window */
    private static int[] middleOf(@NonNull View view) {
        int[] place = new int[2];
        view.getLocationInWindow(place);
        return new int[] { place[0] + view.getWidth() / 2, place[1] + view.getHeight() / 2 };
    }

    /**
     * Taps the middle of a view, 100 ms after the tap before it
     *
     * @param times how many taps
     */
    private void tap(@NonNull View view, int times) {
        int[] place = middleOf(view);
        tapAt(place[0], place[1], times);
    }

    /** Taps a place in the window, 100 ms after the tap before it */
    private void tapAt(int x, int y, int times) {
        for (int i = 0; i < times; i++) {
            send(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0), MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, x, y, 0));
            now += 100;
        }
    }

    /** Puts a view over the whole screen of the activity */
    private void cover(@NonNull View view) {
        instrumentation.runOnMainSync(() -> activity.addContentView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)));
        instrumentation.waitForIdleSync();
    }

    /** The rage clicks an instance recorded and did not send yet */
    private static List<Event> rageClicksOf(@NonNull Countly countly) {
        return rageClicksIn(countly.countlyStore);
    }

    /** The rage clicks in the event queue of a store */
    private static List<Event> rageClicksIn(@NonNull CountlyStore store) {
        List<Event> found = new ArrayList<>();
        for (Event event : store.getEventList()) {
            if (ModuleEvents.ACTION_EVENT_KEY.equals(event.key)) {
                found.add(event);
            }
        }
        return found;
    }

    /** Without the config option the window keeps its callback, and fast taps record nothing */
    @Test
    public void offByDefault() {
        Window.Callback before = activity.getWindow().getCallback();
        Countly countly = start(TestUtils.createBaseConfig());
        Assert.assertSame(before, activity.getWindow().getCallback());
        tap(activity.button, 5);
        Assert.assertEquals(0, rageClicksOf(countly).size());
    }

    /** Four fast taps on a button record one event with the view, the place and time of the first tap, and the button */
    @Test
    public void recordsTheFirstTapOfFour() {
        Countly countly = start(rageClickConfig());
        countly.views().startView("Cart");
        //taps that the app gets 5 seconds late, as after a freeze
        now -= 5000;
        long firstTapEnd = now + 50;
        tap(activity.button, 6);

        List<Event> recorded = rageClicksOf(countly);
        Assert.assertEquals(1, recorded.size());
        Event event = recorded.get(0);
        float density = activity.getResources().getDisplayMetrics().density;
        int[] place = middleOf(activity.button);
        View decorView = activity.getWindow().getDecorView();
        Assert.assertEquals(TestUtils.map(
            "type", "rage_click",
            "x", Math.round(place[0] / density),
            "y", Math.round(place[1] / density),
            "width", Math.round(decorView.getWidth() / density),
            "height", Math.round(decorView.getHeight() / density),
            "view", "Cart",
            "sel", "Button#button1"
        ), event.segmentation);
        Assert.assertEquals(1, event.count);
        Assert.assertEquals(System.currentTimeMillis() - (SystemClock.uptimeMillis() - firstTapEnd), event.timestamp, 20);
        Assert.assertEquals(countly.moduleViews.getCurrentViewId(), event.cvid);
    }

    /** A view without an ID is named with the views it is in, starting at the one that reacts to the tap, and no view name is made up */
    @Test
    public void namesAViewWithoutAnId() {
        Countly countly = start(rageClickConfig());
        tap(activity.image, 4);
        Event event = rageClicksOf(countly).get(0);
        Assert.assertEquals("FrameLayout#content > LinearLayout > FrameLayout", event.segmentation.get("sel"));
        Assert.assertFalse(event.segmentation.containsKey("view"));
    }

    /** A drag, a long press, a second finger and a cancelled touch are no taps */
    @Test
    public void onlyTapsCount() {
        Countly countly = start(rageClickConfig());
        int[] place = middleOf(activity.button);
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        for (int i = 0; i < 5; i++) {
            send(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, place[0], place[1], 0),
                MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, place[0], place[1] + slop + 1, 0),
                MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, place[0], place[1], 0));
            now += 100;
        }
        now += 2000;
        for (int i = 0; i < 5; i++) {
            send(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, place[0], place[1], 0),
                MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_CANCEL, place[0], place[1], 0),
                MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, place[0], place[1], 0));
            now += 100;
        }
        now += 2000;
        for (int i = 0; i < 5; i++) {
            MotionEvent.PointerProperties[] fingers = { new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties() };
            MotionEvent.PointerCoords[] places = { new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords() };
            for (int finger = 0; finger < 2; finger++) {
                fingers[finger].id = finger;
                places[finger].x = place[0];
                places[finger].y = place[1];
            }
            send(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, place[0], place[1], 0),
                MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, 2, fingers, places, 0, 0, 1, 1, 0, 0, 0, 0),
                MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, place[0], place[1], 0));
            now += 100;
        }
        Assert.assertEquals(0, rageClicksOf(countly).size());

        //long presses can not be fast, so one that comes after three taps shows that it does not count
        now += 2000;
        tap(activity.button, 3);
        send(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, place[0], place[1], 0),
            MotionEvent.obtain(now, now + ViewConfiguration.getLongPressTimeout(), MotionEvent.ACTION_UP, place[0], place[1], 0));
        Assert.assertEquals(0, rageClicksOf(countly).size());

        now += 2000;
        tap(activity.button, 4);
        Assert.assertEquals(1, rageClicksOf(countly).size());
    }

    /** A view inside one that has the ignore text in its tag is left out, and taps on it do not count with one beside it */
    @Test
    public void leavesOutAViewTappedFastOnPurpose() {
        Countly countly = start(rageClickConfig());
        tap(activity.stepper, 8);
        now += 2000;
        int[] image = middleOf(activity.image);
        int border = (image[1] + middleOf(activity.stepper)[1]) / 2;
        tapAt(image[0], border + 5, 3);
        tapAt(image[0], border - 5, 1);
        Assert.assertEquals(0, rageClicksOf(countly).size());
    }

    /** A view that does not react to a tap, such as an empty container over the screen, hides neither the view below nor its tag */
    @Test
    public void looksThroughAViewThatDoesNotReact() {
        Countly countly = start(rageClickConfig());
        cover(new FrameLayout(activity));
        tap(activity.stepper, 8);
        now += 2000;
        //also a view with the tag that does not react itself, such as a drawn control
        instrumentation.runOnMainSync(() -> {
            ((View) activity.image.getParent()).setClickable(false);
            activity.image.setTag(TouchedView.IGNORE_TAG);
        });
        tap(activity.image, 8);
        Assert.assertEquals(0, rageClicksOf(countly).size());
        now += 2000;
        tap(activity.button, 4);
        Assert.assertEquals("Button#button1", rageClicksOf(countly).get(0).segmentation.get("sel"));
    }

    /** The view that is drawn over the others gets the tap, also when it is not the last one in its group */
    @Test
    public void followsTheHeightOfViews() {
        Countly countly = start(rageClickConfig());
        AtomicInteger clicks = new AtomicInteger();
        View panel = new View(activity);
        panel.setClickable(true);
        cover(panel);
        instrumentation.runOnMainSync(() -> {
            activity.button.setOnClickListener(view -> clicks.incrementAndGet());
            ((View) activity.button.getParent()).setZ(10);
        });
        tap(activity.button, 4);
        instrumentation.waitForIdleSync();
        Assert.assertEquals(4, clicks.get());
        Assert.assertEquals("Button#button1", rageClicksOf(countly).get(0).segmentation.get("sel"));
    }

    /** The event names the element of the first tap, also when that tap changed the screen */
    @Test
    public void namesTheElementOfTheFirstTap() {
        Countly countly = start(rageClickConfig());
        instrumentation.runOnMainSync(() -> activity.button.setOnClickListener(view -> view.setId(android.R.id.button2)));
        tap(activity.button, 4);
        Assert.assertEquals("Button#button1", rageClicksOf(countly).get(0).segmentation.get("sel"));
    }

    /** At most 10 are recorded while the user stays on a view. Counting starts again on another one, and when the user comes back */
    @Test
    public void recordsAtMostTenInAView() {
        Countly countly = start(rageClickConfig());
        countly.views().startView("Cart");
        for (int i = 0; i < 12; i++) {
            tap(activity.button, 4);
            now += 2000;
        }
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW, rageClicksOf(countly).size());
        countly.views().startView("Checkout");
        tap(activity.button, 4);
        List<Event> recorded = rageClicksOf(countly);
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW + 1, recorded.size());
        Assert.assertEquals("Checkout", recorded.get(recorded.size() - 1).segmentation.get("view"));
        now += 2000;
        countly.views().startView("Cart");
        for (int i = 0; i < 12; i++) {
            tap(activity.button, 4);
            now += 2000;
        }
        countly.views().startView("Checkout");
        countly.views().startView("Cart");
        tap(activity.button, 4);
        Assert.assertEquals(2 * ModuleClicks.MAX_PER_VIEW + 2, rageClicksOf(countly).size());
    }

    /** In an app that records no views, counting starts again when a screen is shown */
    @Test
    public void countsPerScreenWithoutViews() {
        Countly countly = start(rageClickConfig());
        for (int i = 0; i < 12; i++) {
            tap(activity.button, 4);
            now += 2000;
        }
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW, rageClicksOf(countly).size());
        instrumentation.runOnMainSync(() -> countly.onStartInternal(activity));
        tap(activity.button, 4);
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW + 1, rageClicksOf(countly).size());
        instrumentation.runOnMainSync(countly::onStopInternal);
    }

    /** The "clicks" consent is needed, the "scrolls" consent that the event key also stands for is not enough */
    @Test
    public void needsTheClicksConsent() {
        Countly countly = start(rageClickConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.scrolls }));
        tap(activity.button, 4);
        Assert.assertEquals(0, rageClicksOf(countly).size());
        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        tap(activity.button, 4);
        Assert.assertEquals(1, rageClicksOf(countly).size());
        now += 2000;
        countly.consent().removeConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        tap(activity.button, 4);
        Assert.assertEquals(1, rageClicksOf(countly).size());
    }

    /**
     * The window gets one callback however often its activity starts, each instance records its own events, and a stopped
     * instance records nothing while the app still gets its touches
     */
    @Test
    public void followsAWindowOnceUntilTheInstanceStops() {
        Countly countly = start(rageClickConfig());
        Window.Callback followed = activity.getWindow().getCallback();
        Assert.assertTrue(followed instanceof WindowTouchCallback);
        instrumentation.runOnMainSync(() -> {
            countly.onStartInternal(activity);
            countly.onStopInternal();
        });
        Assert.assertSame(followed, activity.getWindow().getCallback());

        Countly other = Countly.instance(SECOND_INSTANCE);
        other.init(new CountlyConfig(TestUtils.getContext(), "otherkey", "https://other.count.ly").setDeviceId("other").setInitialActivity(activity).enableRageClickTracking());
        instances.add(other);
        instrumentation.waitForIdleSync();
        tap(activity.button, 4);
        Assert.assertEquals(1, rageClicksOf(countly).size());
        Assert.assertEquals(1, rageClicksOf(other).size());

        CountlyStore store = countly.countlyStore;
        countly.stop();
        int storedAtStop = rageClicksIn(store).size();
        now += 2000;
        activity.touches.clear();
        tap(activity.button, 4);
        Assert.assertEquals(8, activity.touches.size());
        Assert.assertEquals(2, rageClicksOf(other).size());
        Assert.assertEquals(storedAtStop, rageClicksIn(store).size());
    }

    /** Real taps, from the system's input through the window, reach the module and the app */
    @Test
    public void followsRealTaps() {
        Countly countly = start(rageClickConfig());
        Rect frame = new Rect();
        activity.button.getGlobalVisibleRect(frame);
        activity.touches.clear();
        for (int i = 0; i < 4; i++) {
            //given times, as a busy device takes longer than a second to deliver four taps
            instrumentation.sendPointerSync(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, frame.centerX(), frame.centerY(), 0));
            instrumentation.sendPointerSync(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, frame.centerX(), frame.centerY(), 0));
            now += 100;
        }
        instrumentation.waitForIdleSync();
        Assert.assertEquals(8, activity.touches.size());
        List<Event> recorded = rageClicksOf(countly);
        Assert.assertEquals(1, recorded.size());
        Assert.assertEquals("Button#button1", recorded.get(0).segmentation.get("sel"));
    }

    /** Every call of the window reaches the callback it had, with its arguments, and the answer comes back */
    @Test
    public void windowCallbackPassesEveryCallOn() {
        Window.Callback original = Mockito.mock(Window.Callback.class);
        List<MotionEvent> seen = new ArrayList<>();
        Window.Callback callback = new WindowTouchCallback(original, seen::add);
        MotionEvent touch = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1, 2, 0);
        KeyEvent key = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
        View panel = new View(TestUtils.getContext());
        Mockito.when(original.dispatchTouchEvent(touch)).thenReturn(true);
        Mockito.when(original.dispatchKeyEvent(key)).thenReturn(true);
        Mockito.when(original.onCreatePanelView(7)).thenReturn(panel);

        Assert.assertTrue(callback.dispatchTouchEvent(touch));
        Assert.assertEquals(Collections.singletonList(touch), seen);
        Assert.assertTrue(callback.dispatchKeyEvent(key));
        Assert.assertFalse(callback.dispatchKeyShortcutEvent(key));
        Assert.assertFalse(callback.dispatchTrackballEvent(touch));
        Assert.assertFalse(callback.dispatchGenericMotionEvent(touch));
        Assert.assertFalse(callback.dispatchPopulateAccessibilityEvent(null));
        Assert.assertSame(panel, callback.onCreatePanelView(7));
        Assert.assertFalse(callback.onCreatePanelMenu(1, null));
        Assert.assertFalse(callback.onPreparePanel(2, panel, null));
        Assert.assertFalse(callback.onMenuOpened(3, null));
        Assert.assertFalse(callback.onMenuItemSelected(4, null));
        callback.onWindowAttributesChanged(null);
        callback.onContentChanged();
        callback.onWindowFocusChanged(true);
        callback.onAttachedToWindow();
        callback.onDetachedFromWindow();
        callback.onPanelClosed(5, null);
        Assert.assertFalse(callback.onSearchRequested());
        Assert.assertFalse(callback.onSearchRequested(null));
        Assert.assertNull(callback.onWindowStartingActionMode(null));
        Assert.assertNull(callback.onWindowStartingActionMode(null, 6));
        callback.onActionModeStarted(null);
        callback.onActionModeFinished(null);
        callback.onProvideKeyboardShortcuts(null, null, 8);
        callback.onPointerCaptureChanged(true);

        Mockito.verify(original).dispatchTouchEvent(touch);
        Mockito.verify(original).dispatchKeyEvent(key);
        Mockito.verify(original).dispatchKeyShortcutEvent(key);
        Mockito.verify(original).dispatchTrackballEvent(touch);
        Mockito.verify(original).dispatchGenericMotionEvent(touch);
        Mockito.verify(original).dispatchPopulateAccessibilityEvent(null);
        Mockito.verify(original).onCreatePanelView(7);
        Mockito.verify(original).onCreatePanelMenu(1, null);
        Mockito.verify(original).onPreparePanel(2, panel, null);
        Mockito.verify(original).onMenuOpened(3, null);
        Mockito.verify(original).onMenuItemSelected(4, null);
        Mockito.verify(original).onWindowAttributesChanged(null);
        Mockito.verify(original).onContentChanged();
        Mockito.verify(original).onWindowFocusChanged(true);
        Mockito.verify(original).onAttachedToWindow();
        Mockito.verify(original).onDetachedFromWindow();
        Mockito.verify(original).onPanelClosed(5, null);
        Mockito.verify(original).onSearchRequested();
        Mockito.verify(original).onSearchRequested(null);
        Mockito.verify(original).onWindowStartingActionMode(null);
        Mockito.verify(original).onWindowStartingActionMode(null, 6);
        Mockito.verify(original).onActionModeStarted(null);
        Mockito.verify(original).onActionModeFinished(null);
        Mockito.verify(original).onProvideKeyboardShortcuts(null, null, 8);
        Mockito.verify(original).onPointerCaptureChanged(true);
        Mockito.verifyNoMoreInteractions(original);
        touch.recycle();
    }
}
