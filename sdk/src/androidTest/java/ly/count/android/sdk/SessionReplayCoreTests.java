package ly.count.android.sdk;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** What the SDK itself does for Session Replay: the consent, the settings and the hooks the library registers */
@RunWith(AndroidJUnit4.class)
public class SessionReplayCoreTests {
    private Context context;

    @Before
    public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    /** Numbers outside the ranges the dashboard allows are dropped, the edges of the ranges are kept */
    @Test
    public void serverSettings_numbersOutOfTheirRangeAreDropped() throws Exception {
        Countly countly = new Countly();
        try {
            countly.init(new CountlyConfig(context, "appkey", "http://test.count.ly").setDeviceId("1234").setLoggingEnabled(true));
            JSONObject settings = new JSONObject("{\"rec_sr\":1.5,\"rec_w\":1000000,\"rec_a\":601,\"rec_md\":9,\"rec_mb\":99999,\"rec_pd\":0}");
            JSONObject atTheEdges = new JSONObject("{\"rec_sr\":0,\"rec_w\":5,\"rec_a\":0,\"rec_md\":3600,\"rec_mb\":50000000,\"rec_pd\":1000}");

            JSONObject outside = new JSONObject().put("v", 1).put("t", 1).put("c", settings);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(outside));
            Assert.assertEquals(0, outside.getJSONObject("c").length());

            JSONObject inside = new JSONObject().put("v", 1).put("t", 1).put("c", atTheEdges);
            Assert.assertTrue(countly.moduleConfiguration.validateServerConfig(inside));
            Assert.assertEquals(6, inside.getJSONObject("c").length());
        } finally {
            countly.halt();
        }
    }

    /** "session_replay" is a consent feature of its own */
    @Test
    public void consent_sessionReplayIsAFeatureOfItsOwn() {
        Assert.assertEquals("session_replay", Countly.CountlyFeatureNames.sessionReplay);
        Assert.assertTrue(Arrays.asList(ModuleConsent.validFeatureNames).contains(Countly.CountlyFeatureNames.sessionReplay));
    }
}
