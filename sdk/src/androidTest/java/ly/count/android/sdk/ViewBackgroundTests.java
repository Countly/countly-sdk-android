package ly.count.android.sdk;

import android.app.Activity;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

/**
 * Manual views across the app going to the background and coming back, checked on the view events the SDK records.
 */
@RunWith(AndroidJUnit4.class)
public class ViewBackgroundTests {
    private Countly countly;
    private final Activity activity = mock(Activity.class);

    /**
     * Starts each test with no stored data and an instance whose sessions the test does not end. Without the
     * application class, the test reports the activity starts and stops itself.
     */
    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
        countly = new Countly().init(TestUtils.createBaseConfig(TestUtils.getContext()).setTrackOrientationChanges(false).enableManualSessionControl());
    }

    /** Stops the instance and clears the stored data. */
    @After
    public void tearDown() {
        countly.halt();
        TestUtils.getCountlyStore().clear();
    }

    /**
     * Segmentation added to a view stays with it through every background and foreground: each end and each restart
     * after it was added carries it, not only the first.
     */
    @Test
    public void addedSegmentation_staysWithTheViewThroughEveryRestart() throws JSONException {
        countly.onStart(activity);
        String viewId = countly.views().startView("kept_segmentation");
        countly.views().addSegmentationToViewWithID(viewId, TestUtils.map("added", "yes"));
        for (int a = 0; a < 2; a++) {
            countly.onStop();
            countly.onStart(activity);
        }
        countly.views().stopViewWithID(viewId);

        List<JSONObject> events = viewEvents("kept_segmentation");
        Assert.assertEquals(6, events.size());
        Assert.assertFalse(events.get(0).has("added"));
        for (int a = 1; a < events.size(); a++) {
            Assert.assertEquals("event " + a + ": " + events.get(a), "yes", events.get(a).optString("added"));
        }
    }

    /**
     * A view the app pauses after the background already ended it records nothing more, and it still comes back with
     * the foreground.
     */
    @Test
    public void pauseAfterTheBackgroundEndedTheView_recordsNothing() throws JSONException {
        countly.onStart(activity);
        String viewId = countly.views().startView("paused_in_background");
        countly.onStop();
        countly.views().pauseViewWithID(viewId);
        countly.onStart(activity);

        List<JSONObject> events = viewEvents("paused_in_background");
        Assert.assertEquals(3, events.size());
        Assert.assertTrue(events.get(0).has("visit"));
        Assert.assertFalse(events.get(1).has("visit"));
        Assert.assertTrue(events.get(2).has("visit"));
    }

    /**
     * The segmentation of every view event with the given name, from the request queue and then the event queue, in
     * the order recorded.
     */
    private static List<JSONObject> viewEvents(@NonNull String viewName) throws JSONException {
        List<JSONObject> found = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ()) {
            if (request == null || !request.containsKey("events")) {
                continue;
            }
            JSONArray events = new JSONArray(request.get("events"));
            for (int a = 0; a < events.length(); a++) {
                addIfView(events.getJSONObject(a), viewName, found);
            }
        }
        for (String event : TestUtils.getCountlyStore().getEvents()) {
            addIfView(new JSONObject(event), viewName, found);
        }
        return found;
    }

    /** Adds the segmentation of the event when it is a view event with the given name. */
    private static void addIfView(@NonNull JSONObject event, @NonNull String viewName, @NonNull List<JSONObject> found) throws JSONException {
        JSONObject segmentation = event.optJSONObject("segmentation");
        if (ModuleViews.VIEW_EVENT_KEY.equals(event.getString("key")) && segmentation != null && viewName.equals(segmentation.optString("name"))) {
            found.add(segmentation);
        }
    }
}
