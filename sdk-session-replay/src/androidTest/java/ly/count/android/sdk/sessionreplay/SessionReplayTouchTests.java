package ly.count.android.sdk.sessionreplay;

import android.widget.Button;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What a recorder does with the touches the SDK hands it: it keeps where the finger is, and asks for taps and rage clicks */
@RunWith(AndroidJUnit4.class)
public class SessionReplayTouchTests {
    private static final List<Integer> A_TAP = Arrays.asList(SessionReplayTouches.POINTER_TOUCH_START, SessionReplayTouches.POINTER_TOUCH_END);
    private ReplayHarness harness;
    private FakeHost host;
    private SessionReplayController controller;

    @Before
    public void setUp() {
        harness = new ReplayHarness();
        host = new FakeHost();
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.shutdown(true);
        }
        harness.finish();
        TestFiles.deleteRecursively(host.directory);
    }

    /**
     * Taps a button with the given settings.
     *
     * @param settings the settings of the server
     * @param isAskedFor whether the SDK is to look for this tap and for rage clicks with it
     * @param pointer what the current chunk then has of the finger
     * @param recorded how many events the recorder makes of it at once
     */
    private void assertTap(@NonNull JSONObject settings, boolean isAskedFor, @NonNull List<Integer> pointer, int recorded) throws Exception {
        Button button = harness.onMain(() -> new Button(harness.activity));
        harness.show(button);
        host.settings = settings;
        controller = harness.start(host);
        harness.tap(button);

        Assert.assertEquals(Arrays.asList(isAskedFor, isAskedFor), harness.activity.tapsAskedFor);
        Assert.assertEquals(pointer, pointerKinds());
        Assert.assertEquals(recorded, host.eventsWithKey("[CLY]_action").size());
    }

    /** What the finger did in the current chunk, or nothing when the screen is not recorded */
    @NonNull private List<Integer> pointerKinds() throws Exception {
        Field field = SessionReplayController.class.getDeclaredField("currentChunk");
        field.setAccessible(true);
        return harness.onMain(() -> {
            List<Integer> kinds = new ArrayList<>();
            SessionReplayOpenChunk chunk = (SessionReplayOpenChunk) field.get(controller);
            JSONArray track = chunk != null ? chunk.pointer : new JSONArray();
            for (int index = 0; index < track.length(); index++) {
                kinds.add(track.getJSONArray(index).getInt(3));
            }
            return kinds;
        });
    }

    /** While the screen is kept for a trigger, its taps are asked for and wait with it */
    @Test
    public void aScreenKeptForATrigger_asksForTaps() throws Exception {
        assertTap(new JSONObject().put("rec", true).put("rec_sr", 1), true, A_TAP, 0);
    }

    /** While nothing is recorded, no touch is kept and no tap is asked for */
    @Test
    public void aScreenThatIsNotRecorded_asksForNothing() throws Exception {
        assertTap(new JSONObject().put("rec", false), false, Collections.emptyList(), 0);
    }

    /** A study that collects interactions asks for taps and records them */
    @Test
    public void aStudyOfInteractions_asksForTaps() throws Exception {
        assertTap(ReplayHarness.studySettings().put("rec", false), true, A_TAP, 1);
    }

    /** A study that does not collect them shows the touches, and asks for no tap */
    @Test
    public void aStudyWithoutInteractions_asksForNoTaps() throws Exception {
        JSONObject settings = ReplayHarness.studySettings().put("rec", false);
        settings.getJSONObject("rec_st").put("ia", false);
        assertTap(settings, false, A_TAP, 0);
    }
}
