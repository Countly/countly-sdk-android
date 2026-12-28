package ly.count.android.sdk;

import android.app.Activity;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;

/**
 * When the location of the config and "disableLocation" take effect, seen from the requests in the queue.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleLocationTests {

    private static final String SESSIONS = Countly.CountlyFeatureNames.sessions;
    private static final String LOCATION = Countly.CountlyFeatureNames.location;

    private final TestLifecycleObserver lifecycle = new TestLifecycleObserver();
    private Countly countly;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
    }

    @After
    public void tearDown() {
        countly.halt();
    }

    /**
     * No consent is required
     * - the first session carries the location of the config
     */
    @Test
    public void configLocation_noConsentRequired() throws JSONException {
        start(TestUtils.createBaseConfig().setLocation("DE", "Berlin", "52.5,13.4", null), false);

        openTheApp();
        checkSent("begin Berlin");
    }

    /**
     * The location of the config waits for its consent, which comes together with the one for sessions
     * - no request has the location before
     * - the session that begins carries it, and no second request does
     */
    @Test
    public void configLocation_consentTogetherWithSessions() throws JSONException {
        start(configWithLocation(), true);
        checkSent("location erased");

        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "begin Berlin");
    }

    /**
     * The consent for the location comes while a session runs
     * - the location has a request of its own
     * - removing the consent clears it, so giving the consent again sends nothing
     */
    @Test
    public void configLocation_consentDuringASession() throws JSONException {
        start(configWithLocation(SESSIONS), true);
        checkSent("begin erased", "location erased");

        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("begin erased", "location erased", "location Berlin");

        countly.consent().removeConsent(new String[] { LOCATION });
        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("begin erased", "location erased", "location Berlin", "location erased");
    }

    /**
     * No session begins without the consent for sessions
     * - the location has a request of its own
     * - a session that begins later carries it too
     */
    @Test
    public void configLocation_consentWithoutSessions() throws JSONException {
        start(configWithLocation(), true);

        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("location erased", "location Berlin");

        countly.consent().giveConsent(new String[] { SESSIONS });
        checkSent("location erased", "location Berlin", "begin Berlin");
    }

    /**
     * The first session is still to come when the consent for the location is given
     * - the session carries it, and no other request does
     */
    @Test
    public void configLocation_consentBeforeTheFirstSession() throws JSONException {
        start(configWithLocation(SESSIONS), false);

        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("location erased");

        openTheApp();
        checkSent("location erased", "begin Berlin");
    }

    /**
     * The app begins the sessions itself
     * - the location waits for the session that the app begins
     */
    @Test
    public void configLocation_manualSessions() throws JSONException {
        start(configWithLocation().enableManualSessionControl(), true);

        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased");

        countly.sessions().beginSession();
        checkSent("location erased", "begin Berlin");
    }

    /**
     * The consent for sessions is removed before the first session, while the location waits for its own consent
     * - nothing is sent about the location
     */
    @Test
    public void configLocation_sessionsConsentRemoved() throws JSONException {
        start(configWithLocation(SESSIONS), false);

        countly.consent().removeConsent(new String[] { SESSIONS });
        checkSent("location erased");
    }

    /**
     * The device ID changes with merge while the location waits for its consent
     * - it is still the same user, so the location is used
     */
    @Test
    public void configLocation_sameUser() throws JSONException {
        start(configWithLocation(), true);

        countly.deviceId().changeWithMerge("bob");
        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "begin Berlin");
    }

    /**
     * The device ID changes without merge while the location waits for its consent
     * - the consent of the next user does not send the location of the previous one
     */
    @Test
    public void configLocation_nextUser() throws JSONException {
        start(configWithLocation(), true);

        countly.deviceId().changeWithoutMerge("bob");
        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "begin without");
    }

    /**
     * The device ID changes without merge after the location was sent
     * - the server keeps the location of the previous user, and the next user does not get it
     */
    @Test
    public void configLocation_previousUserKeepsIt() throws JSONException {
        start(configWithLocation(), true);

        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        countly.deviceId().changeWithoutMerge("bob");
        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "begin Berlin", "begin without");
    }

    /**
     * The server lifts the consent requirement, which acts like giving every consent
     * - the session that begins carries the location
     */
    @Test
    public void configLocation_serverLiftsTheConsentRequirement() throws JSONException {
        start(configWithLocation(), true);

        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder().consentRequired(false));
        checkSent("location erased", "begin Berlin");
    }

    /**
     * The server turns the location off while it waits for its consent
     * - it is forgotten without a further request, also when the server allows the location again
     */
    @Test
    public void configLocation_serverTurnsTheLocationOff() throws JSONException {
        start(configWithLocation(SESSIONS), true);

        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder().locationTracking(false));
        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder());
        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("begin erased", "location erased");
    }

    /**
     * The server has turned the location off in an earlier run, and allows it again after this start
     * - the location of the config is ignored like a call of "setLocation", also after the consent
     */
    @Test
    public void configLocation_serverTurnedTheLocationOffEarlier() throws JSONException {
        lifecycle.bringToForeground();
        CountlyConfig config = configWithLocation(SESSIONS).setSDKBehaviorSettings(new ServerConfigBuilder().locationTracking(false).build());
        config.lifecycleObserver = lifecycle;
        countly = new Countly().init(config);

        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder());
        countly.consent().giveConsent(new String[] { LOCATION });
        checkSent("begin erased", "location erased");
    }

    /**
     * The server turns the location off and on again
     * - turned off, the location is erased, and the next session has an empty one, so that the server does not look it up
     * - turned on, the next session leaves it to the server again, and the app can set a new one
     */
    @Test
    public void serverTurnsTheLocationOffAndOnAgain() throws JSONException {
        start(TestUtils.createBaseConfig().setLocation("DE", "Berlin", "52.5,13.4", null), false);
        openTheApp();
        checkSent("begin Berlin");

        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder().locationTracking(false));
        countly.location().setLocation("TR", "Izmir", "38.4,27.1", null);
        openTheAppAgain();
        checkSent("begin Berlin", "location erased", "begin erased");

        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder());
        openTheAppAgain();
        checkSent("begin Berlin", "location erased", "begin erased", "begin without");

        countly.location().setLocation("TR", "Izmir", "38.4,27.1", null);
        checkSent("begin Berlin", "location erased", "begin erased", "begin without", "location Izmir");
    }

    /**
     * The app turns the location off while the server has turned it off too
     * - the choice of the app still counts when the server allows the location again
     */
    @Test
    public void disableLocation_whileTheServerHasItOff() throws JSONException {
        start(TestUtils.createBaseConfig(), false);
        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder().locationTracking(false));
        countly.location().disableLocation();
        ModuleConfigurationTests.answerSettings(countly, new ServerConfigBuilder());

        openTheApp();
        checkSent("location erased", "location erased", "begin erased");
    }

    /**
     * The server uses the IP address that the app gives only when a session begins, and reads it as "ip_address"
     * - the begin of a session has it, a request for the location alone does not
     * - an IP address alone waits for the next session
     */
    @Test
    public void ipAddress_goesWithTheBeginOfASession() throws JSONException {
        start(TestUtils.createBaseConfig().setLocation("DE", "Berlin", null, "first"), false);
        openTheApp();
        countly.location().setLocation("TR", "Izmir", null, "second");
        countly.location().setLocation(null, null, null, "third");
        openTheAppAgain();

        List<String> sent = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
            if (request.containsKey("begin_session") || request.containsKey("city") || request.containsKey("ip_address")) {
                sent.add(request.get("city") + " " + request.get("ip_address"));
            }
            Assert.assertFalse(request.containsKey("ip"));
        }
        Assert.assertEquals(Arrays.asList("Berlin first", "Izmir null", "null third"), sent);
    }

    /**
     * The app turns the location off before its consent is given
     * - a later consent does not turn it on
     * - a new location does
     */
    @Test
    public void disableLocation_beforeTheConsent() throws JSONException {
        start(configWithLocation(), true);

        countly.location().disableLocation();
        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "location erased", "begin erased");

        countly.location().setLocation("TR", "Izmir", "38.4,27.1", null);
        checkSent("location erased", "location erased", "begin erased", "location Izmir");
    }

    /**
     * The config turns the location off, and the consent for it is given later
     * - the location stays off, also when the config has one
     */
    @Test
    public void configDisableLocation_beforeTheConsent() throws JSONException {
        start(configWithLocation().setDisableLocation(), true);

        countly.consent().giveConsent(new String[] { SESSIONS, LOCATION });
        checkSent("location erased", "begin erased");
    }

    /**
     * A config with a location that requires consent.
     *
     * @param givenConsent the features that have consent from the start
     */
    private static CountlyConfig configWithLocation(String... givenConsent) {
        return TestUtils.createConsentCountlyConfig(true, givenConsent, null).setLocation("DE", "Berlin", "52.5,13.4", null);
    }

    private void start(CountlyConfig config, boolean inForeground) throws JSONException {
        config.lifecycleObserver = lifecycle;
        if (inForeground) {
            lifecycle.bringToForeground();
        }
        countly = ModuleConfigurationTests.initWithEmptySettings(config);
    }

    private void openTheApp() {
        lifecycle.bringToForeground();
        countly.dispatchActivityStarted(mock(Activity.class));
    }

    /** Ends the session, and begins the next one */
    private void openTheAppAgain() {
        countly.dispatchActivityStopped(mock(Activity.class));
        openTheApp();
    }

    /**
     * Checks the location in every queued request that begins a session or is about the location.
     *
     * @param expected per request, what it is and its city. "erased" is an empty location, "without" is none at all
     */
    private void checkSent(String... expected) {
        List<String> sent = new ArrayList<>();
        for (Map<String, String> request : TestUtils.getCurrentRQ(countly)) {
            String location = request.get("location");
            if (request.containsKey("begin_session")) {
                sent.add("begin " + (location == null ? "without" : cityOf(request)));
            } else if (location != null) {
                sent.add("location " + cityOf(request));
            }
        }
        Assert.assertEquals(Arrays.asList(expected), sent);
    }

    private static String cityOf(Map<String, String> request) {
        String city = request.get("city");
        return city == null ? "erased" : city;
    }
}
