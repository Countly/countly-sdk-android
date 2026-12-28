package ly.count.android.sdk;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What Session Replay gets of the touches and the rage clicks, and that they stay the SDK's own */
@RunWith(AndroidJUnit4.class)
public class SessionReplayClickTests {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final SessionReplayCoreTests.RecordingHooks hooks = new SessionReplayCoreTests.RecordingHooks();
    private ActivityScenario<ModuleClicksTests.TapActivity> scenario;
    private ModuleClicksTests.TapActivity activity;
    private Countly countly;
    //when the next tap goes down, on the clock of touch events
    private long now;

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
            MotionEvent event = MotionEvent.obtain(now, time, action, 5, 5, 0);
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

        hooks.asksForRageClicks = true;
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
        Assert.assertEquals("rage_click", rageClicks().get(0).segmentation.get("type"));
        Assert.assertEquals(1, hooks.clicks.size());
        Assert.assertEquals(rageClicks().get(0).segmentation, hooks.clicks.get(0));

        hooks.asksForRageClicks = false;
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
    }

    /** A touch the library asks for only when it goes down, or only when it goes up, is no tap */
    @Test
    public void aTouchThatIsHalfAskedFor_isNoTap() {
        start(TestUtils.createBaseConfig());
        for (int i = 0; i < 8; i++) {
            hooks.asksForRageClicks = i % 2 == 0;
            touch(MotionEvent.ACTION_DOWN, now);
            hooks.asksForRageClicks = i % 2 == 1;
            touch(MotionEvent.ACTION_UP, now + 50);
            now += 100;
        }
        Assert.assertEquals(0, rageClicks().size());
    }

    /** An app that turned rage clicks on gets the same ones whatever the library asks, and the library hears of them */
    @Test
    public void rageClicksOfTheApp_doNotNeedTheLibrary() {
        start(TestUtils.createBaseConfig().enableRageClickTracking());
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
        hooks.asksForRageClicks = true;
        tapFourTimes();
        Assert.assertEquals(2, rageClicks().size());
        Assert.assertEquals(2, hooks.clicks.size());
    }

    /** The "session-replay" consent does not stand in for the "clicks" consent */
    @Test
    public void rageClicks_needTheClicksConsent() {
        hooks.asksForRageClicks = true;
        start(TestUtils.createBaseConfig().setRequiresConsent(true).setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay }));
        tapFourTimes();
        Assert.assertEquals(0, rageClicks().size());
        Assert.assertEquals(0, hooks.clicks.size());

        countly.consent().giveConsent(new String[] { Countly.CountlyFeatureNames.clicks });
        tapFourTimes();
        Assert.assertEquals(1, rageClicks().size());
    }
}
