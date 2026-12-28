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

/** What Session Replay gets of the touches, the taps and the rage clicks, and that the rage clicks stay the SDK's own */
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

    /** The library gets each touch once and the app still does, and rage clicks are recorded only while the library asks for them */
    @Test
    public void rageClicks_areRecordedWhileTheLibraryAsks() {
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
        Assert.assertEquals(0, rageClicks().size());

        hooks.asksForTaps = true;
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
        Assert.assertEquals("rage_click", rageClicks().get(0).segmentation.get("type"));
        Assert.assertEquals(1, hooks.clicks.size());
        Assert.assertEquals(rageClicks().get(0).segmentation, hooks.clicks.get(0));

        hooks.asksForTaps = false;
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
    }

    /** A tap reaches the library before the app, with the view, the place and the name that a rage click on it has, and with its own time */
    @Test
    public void aTap_reachesTheLibraryAsAClickEventHasIt() {
        start(TestUtils.createBaseConfig());
        countly.views().startView("Cart");
        touchOn(activity.button);
        tapFourTimes();
        Assert.assertEquals("nobody asked", 0, hooks.taps.size());

        hooks.asksForTaps = true;
        List<Integer> seenByTheApp = new ArrayList<>();
        hooks.atTap = () -> seenByTheApp.add(activity.touches.size());
        activity.touches.clear();
        tapFourTimes();
        Assert.assertEquals(Collections.nCopies(4, (View) activity.button), hooks.tapped);
        Assert.assertEquals("the app had only the start of each tap", Arrays.asList(1, 3, 5, 7), seenByTheApp);
        long lastTapEnd = now - 50;
        Assert.assertEquals(System.currentTimeMillis() - (SystemClock.uptimeMillis() - lastTapEnd), hooks.tapTimes.get(3), 20);
        Assert.assertEquals(300, hooks.tapTimes.get(3) - hooks.tapTimes.get(0), 20);

        Map<String, Object> rageClick = new HashMap<>(rageClicks().get(0).segmentation);
        Assert.assertEquals("rage_click", rageClick.remove("type"));
        Assert.assertEquals("Button#button1", rageClick.get("sel"));
        Assert.assertEquals("Cart", rageClick.get("view"));
        Assert.assertEquals(Collections.nCopies(4, rageClick), hooks.taps);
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
        Assert.assertEquals(0, rageClicks().size());
    }

    /**
     * A touch the library asks for only when it goes down, or only when it goes up, is no tap for it. It is none at all
     * unless the app turned rage clicks on
     */
    @Test
    public void aTouchThatIsHalfAskedFor_isNoTap() {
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
            Assert.assertEquals(isTurnedOn ? 1 : 0, rageClicks().size());
            countly.halt();
        }
    }

    /** An app that turned rage clicks on gets the same ones whatever the library asks, and the library hears of them */
    @Test
    public void rageClicksOfTheApp_doNotNeedTheLibrary() {
        start(TestUtils.createBaseConfig().enableRageClickTracking());
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
        hooks.asksForTaps = true;
        tapFourTimes();
        Assert.assertEquals(2, rageClicks().size());
        Assert.assertEquals(2, hooks.clicks.size());
    }

    /** The "session-replay" consent does not stand in for the "clicks" consent, which the taps do not need */
    @Test
    public void rageClicks_needTheClicksConsent() {
        hooks.asksForTaps = true;
        start(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }));
        tapFourTimes();
        Assert.assertEquals(0, rageClicks().size());
        Assert.assertEquals(0, hooks.clicks.size());
        Assert.assertEquals(4, hooks.taps.size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
    }
}
