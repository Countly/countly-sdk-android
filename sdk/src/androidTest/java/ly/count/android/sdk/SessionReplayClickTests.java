package ly.count.android.sdk;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What Session Replay gets of the touches, the taps and the rage clicks, and that the ones an app turned on stay the SDK's own */
@RunWith(AndroidJUnit4.class)
public class SessionReplayClickTests {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final SessionReplayCoreTests.RecordingHooks hooks = new SessionReplayCoreTests.RecordingHooks();
    private ActivityScenario<ModuleClicksTests.TapActivity> scenario;
    private ModuleClicksTests.TapActivity activity;
    private Countly countly;
    //when the next tap goes down, on the clock of touch events, and where
    private long now;
    private int[] place = { 5, 5 };

    @Before
    public void setUp() {
        Countly.sharedInstance().halt();
        scenario = ActivityScenario.launch(ModuleClicksTests.TapActivity.class);
        scenario.onActivity(launched -> activity = launched);
        instrumentation.waitForIdleSync();
        now = SystemClock.uptimeMillis();
    }

    @After
    public void tearDown() {
        countly.halt();
        scenario.close();
    }

    /** Starts the SDK with the library while the activity is shown */
    private void start(@NonNull CountlyConfig config) {
        countly = new Countly().init(config.setSessionReplayHooks(hooks).setInitialActivity(activity));
        instrumentation.waitForIdleSync();
    }

    /** Hands a touch to the window as the system does */
    private void touch(int action, long time) {
        instrumentation.runOnMainSync(() -> {
            MotionEvent event = MotionEvent.obtain(now, time, action, place[0], place[1], 0);
            activity.getWindow().getCallback().dispatchTouchEvent(event);
            event.recycle();
        });
    }

    /** Taps one spot four times in quick succession, a while after the taps before */
    private void tapFourTimes() {
        now += 2000;
        for (int i = 0; i < 4; i++) {
            touch(MotionEvent.ACTION_DOWN, now);
            touch(MotionEvent.ACTION_UP, now + 50);
            now += 100;
        }
    }

    /** Lets the next touches be in the middle of a view */
    private void touchOn(@NonNull View view) {
        int[] corner = new int[2];
        view.getLocationInWindow(corner);
        place = new int[] { corner[0] + view.getWidth() / 2, corner[1] + view.getHeight() / 2 };
    }

    /** The rage clicks recorded and not sent yet */
    private List<Event> rageClicks() {
        List<Event> found = new ArrayList<>();
        for (Event event : countly.countlyStore.getEventList()) {
            if (ModuleEvents.ACTION_EVENT_KEY.equals(event.key)) {
                found.add(event);
            }
        }
        return found;
    }

    /**
     * The library gets each touch once and the app still does. While it asks, it also gets the rage clicks of an app that did
     * not turn them on, which the SDK records at no time
     */
    @Test
    public void rageClicksTheAppDidNotTurnOn_goToTheLibraryWhileItAsks() {
        start(TestUtils.createBaseConfig());
        Window.Callback followed = activity.getWindow().getCallback();
        instrumentation.runOnMainSync(() -> {
            countly.onStartInternal(activity);
            countly.onStopInternal();
        });
        Assert.assertSame(followed, activity.getWindow().getCallback());

        tapFourTimes();
        List<Integer> fourTaps = Arrays.asList(0, 1, 0, 1, 0, 1, 0, 1);
        Assert.assertEquals(fourTaps, hooks.touches);
        Assert.assertEquals(fourTaps, activity.touches);
        Assert.assertEquals(0, hooks.rageClicks.size());

        hooks.asksForTaps = true;
        tapFourTimes();
        Assert.assertEquals(Collections.singletonList(false), hooks.rageClicksRecordedBySdk);

        hooks.asksForTaps = false;
        tapFourTimes();
        Assert.assertEquals(1, hooks.rageClicks.size());
        Assert.assertEquals(0, rageClicks().size());
        Assert.assertEquals(0, hooks.clicks.size());
    }

    /**
     * A tap reaches the library before the app, with the view, the place and the name that a click event has, and with its own
     * time. A rage click has all of its first tap, also the words the library shows on it
     */
    @Test
    public void tapsAndRageClicks_reachTheLibraryAsAClickEventHasThem() {
        start(TestUtils.createBaseConfig());
        countly.views().startView("Cart");
        touchOn(activity.button);
        tapFourTimes();
        Assert.assertEquals("nobody asked", 0, hooks.taps.size());

        hooks.asksForTaps = true;
        hooks.words = "Pay";
        List<Integer> seenByTheApp = new ArrayList<>();
        hooks.atTap = () -> seenByTheApp.add(activity.touches.size());
        activity.touches.clear();
        tapFourTimes();
        Assert.assertEquals(Collections.nCopies(4, (View) activity.button), hooks.tapped);
        Assert.assertEquals("the app had only the start of each tap", Arrays.asList(1, 3, 5, 7), seenByTheApp);
        long lastTapEnd = now - 50;
        Assert.assertEquals(System.currentTimeMillis() - (SystemClock.uptimeMillis() - lastTapEnd), hooks.tapTimes.get(3), 20);
        Assert.assertEquals(300, hooks.tapTimes.get(3) - hooks.tapTimes.get(0), 20);

        float density = activity.getResources().getDisplayMetrics().density;
        View window = activity.getWindow().getDecorView();
        Map<String, Object> click = TestUtils.map("type", "click", "x", Math.round(place[0] / density), "y", Math.round(place[1] / density),
            "width", Math.round(window.getWidth() / density), "height", Math.round(window.getHeight() / density), "view", "Cart", "sel", "Button#button1");
        Assert.assertEquals(Collections.nCopies(4, click), hooks.taps);
        click.put("type", "rage_click");
        click.put("txt", "Pay 1");
        Assert.assertEquals(Collections.singletonList(click), hooks.rageClicks);
        Assert.assertEquals(hooks.tapTimes.subList(0, 1), hooks.rageClickTimes);
    }

    /** What is no tap for a rage click is none for the library: a drag and a long press */
    @Test
    public void onlyTapsReachTheLibrary() {
        hooks.asksForTaps = true;
        start(TestUtils.createBaseConfig());
        touch(MotionEvent.ACTION_DOWN, now);
        place[1] += 500;
        touch(MotionEvent.ACTION_MOVE, now + 10);
        touch(MotionEvent.ACTION_UP, now + 20);
        touch(MotionEvent.ACTION_DOWN, now);
        touch(MotionEvent.ACTION_UP, now + ViewConfiguration.getLongPressTimeout());
        Assert.assertEquals(0, hooks.taps.size());
    }

    /** A view that is tapped fast on purpose has taps, and no rage clicks */
    @Test
    public void aViewWithTheIgnoreTag_hasTapsAndNoRageClicks() {
        hooks.asksForTaps = true;
        start(TestUtils.createBaseConfig());
        touchOn(activity.stepper);
        tapFourTimes();
        Assert.assertEquals(4, hooks.taps.size());
        Assert.assertEquals(0, hooks.rageClicks.size());
    }

    /** The library gets at most 10 rage clicks while the user stays on a view, as an app does that turned them on */
    @Test
    public void theLibraryGetsAtMostTenRageClicksInAView() {
        hooks.asksForTaps = true;
        start(TestUtils.createBaseConfig());
        countly.views().startView("Cart");
        for (int i = 0; i < 12; i++) {
            tapFourTimes();
        }
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW, hooks.rageClicks.size());
        countly.views().startView("Checkout");
        tapFourTimes();
        Assert.assertEquals(ModuleClicks.MAX_PER_VIEW + 1, hooks.rageClicks.size());
    }

    /**
     * A touch the library asks for only when it goes down, or only when it goes up, is no tap for it. It is none at all
     * unless the app turned rage clicks on, which then have no words
     */
    @Test
    public void aTouchThatIsHalfAskedFor_isNoTap() {
        hooks.words = "Pay";
        for (boolean isTurnedOn : new boolean[] { false, true }) {
            CountlyConfig config = TestUtils.createBaseConfig();
            start(isTurnedOn ? config.enableRageClickTracking() : config);
            now += 2000;
            for (int i = 0; i < 8; i++) {
                hooks.asksForTaps = i % 2 == 0;
                touch(MotionEvent.ACTION_DOWN, now);
                hooks.asksForTaps = i % 2 == 1;
                touch(MotionEvent.ACTION_UP, now + 50);
                now += 100;
            }
            Assert.assertEquals(0, hooks.taps.size());
            Assert.assertEquals(0, hooks.rageClicks.size());
            Assert.assertEquals(isTurnedOn ? 1 : 0, rageClicks().size());
            Assert.assertFalse(isTurnedOn && rageClicks().get(0).segmentation.containsKey("txt"));
            countly.halt();
        }
    }

    /**
     * An app that turned rage clicks on gets the same ones whatever the library asks, at once and one time, and the library
     * hears of them as events. While it asks they also have the words of their first tap, which it can take out
     */
    @Test
    public void rageClicksOfTheApp_doNotNeedTheLibrary() {
        start(TestUtils.createBaseConfig().enableRageClickTracking());
        hooks.words = "Pay";
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
        Map<String, Object> withoutWords = rageClicks().get(0).segmentation;
        Assert.assertEquals("rage_click", withoutWords.get("type"));
        Assert.assertFalse(withoutWords.containsKey("txt"));

        hooks.asksForTaps = true;
        tapFourTimes();
        hooks.takesOutWords = true;
        tapFourTimes();
        Map<String, Object> withWords = new HashMap<>(withoutWords);
        withWords.put("txt", "Pay 1");
        List<Map<String, Object>> recorded = new ArrayList<>();
        for (Event event : rageClicks()) {
            recorded.add(event.segmentation);
        }
        Assert.assertEquals(Arrays.asList(withoutWords, withWords, withoutWords), recorded);
        Assert.assertEquals(recorded, hooks.clicks);
        Assert.assertEquals(Arrays.asList(true, true), hooks.rageClicksRecordedBySdk);
    }

    /** The words of the first tap are not told once the library asks no more, as when its recording stopped meanwhile */
    @Test
    public void aRageClickOfTheApp_hasNoWordsWhenItsLastTapIsNotAskedFor() {
        start(TestUtils.createBaseConfig().enableRageClickTracking());
        hooks.words = "Pay";
        hooks.asksForTaps = true;
        hooks.atTap = () -> hooks.asksForTaps = false;
        tapFourTimes();
        Assert.assertEquals(1, hooks.taps.size());
        Assert.assertEquals(1, rageClicks().size());
        Assert.assertFalse(rageClicks().get(0).segmentation.containsKey("txt"));
    }

    /** The "session-replay" consent does not stand in for the "clicks" consent: without it the library gets neither taps nor rage clicks */
    @Test
    public void tapsAndRageClicks_needTheClicksConsent() {
        hooks.asksForTaps = true;
        start(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }));
        tapFourTimes();
        Assert.assertEquals(8, hooks.touches.size());
        Assert.assertEquals(0, hooks.taps.size());
        Assert.assertEquals(0, hooks.rageClicks.size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        tapFourTimes();
        Assert.assertEquals(4, hooks.taps.size());
        Assert.assertEquals(1, hooks.rageClicks.size());
    }
}
