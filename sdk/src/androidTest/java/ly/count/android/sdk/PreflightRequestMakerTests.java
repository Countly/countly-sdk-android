package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

@RunWith(AndroidJUnit4.class)
public class PreflightRequestMakerTests {

    @Before
    public void setUp() {
        Countly.sharedInstance().halt();
    }

    @After
    public void tearDown() {
        Countly.sharedInstance().halt();
    }

    /**
     * A preflight request whose connection cannot be prepared answers false and reports no response,
     * instead of a null result that the main thread would unbox and crash on
     */
    @Test
    public void preflight_connectionCannotBePrepared_answersFalseWithoutCrashing() {
        Countly.sharedInstance().init(TestUtils.createBaseConfig());
        ConnectionProcessor cp = Countly.sharedInstance().connectionQueue_.createConnectionProcessor();
        AtomicBoolean called = new AtomicBoolean(false);
        AtomicReference<JSONObject> response = new AtomicReference<>(new JSONObject());

        PreflightRequestMaker maker = new PreflightRequestMaker();
        Boolean result = maker.doInBackground("not a url", null, cp, false, true, (ImmediateRequestMaker.InternalImmediateRequestCallback) checkResponse -> {
            called.set(true);
            response.set(checkResponse);
        }, mock(ModuleLog.class));
        Assert.assertEquals(Boolean.FALSE, result);

        maker.onPostExecute(result);
        Assert.assertTrue(called.get());
        Assert.assertNull(response.get());
    }
}
