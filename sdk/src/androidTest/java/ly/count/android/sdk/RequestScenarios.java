package ly.count.android.sdk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiRating;
import ly.count.android.sdk.ai.AiStatus;
import ly.count.android.sdk.ai.AiToolCall;
import ly.count.android.sdk.ai.AiToolRun;
import ly.count.android.sdk.ai.AiToolType;
import ly.count.android.sdk.ai.AiUsage;
import org.junit.Assert;

/**
 * The fixed scenarios every Countly SDK runs. The first five (parity, views, crash, consent and device-id) are the
 * request tests' scenarios: the request records (scRQ_RequestScenarioTests) and the work counts (scPF_WorkCountTests)
 * run the same calls. The next seven (user-change to ai) are for the request records only. The rest cover each
 * remaining feature once, for the work counts only.
 */
final class RequestScenarios {

    private static final int MAX_INT = 2147483647;

    private RequestScenarios() {
    }

    /**
     * The calls of a scenario.
     */
    interface Calls {
        /**
         * Makes the calls of the scenario.
         *
         * @param countly the initialized SDK
         * @throws InterruptedException when waiting for the SDK is interrupted
         */
        void run(Countly countly) throws InterruptedException;
    }

    /**
     * One scenario: its record name, whether it starts with consent required, and its calls.
     */
    static class Scenario {
        final String name;
        final boolean requiresConsent;
        final Calls calls;

        /**
         * @param name record name, the file name without .json
         * @param requiresConsent whether init requires consent
         * @param calls the calls
         */
        Scenario(String name, boolean requiresConsent, Calls calls) {
            this.name = name;
            this.requiresConsent = requiresConsent;
            this.calls = calls;
        }

        /**
         * The init config of this scenario.
         *
         * @return config
         */
        CountlyConfig config() {
            CountlyConfig config = RequestScenarios.config();
            if (requiresConsent) {
                config.setRequiresConsent(true);
            }
            return config;
        }
    }

    static final Scenario PARITY = new Scenario("parity", false, countly -> {
        countly.sessions().beginSession();
        countly.events().recordEvent("purchase", paritySegmentation(), 2, 9.99, 5);
        Map<String, Object> properties = new HashMap<>();
        properties.put("name", "John Doe");
        properties.put("username", "john_d");
        properties.put("email", "john@example.com");
        properties.put("organization", "Countly");
        properties.put("phone", "1234567890");
        properties.put("picture", "https://example.com/picture.jpg");
        properties.put("gender", "M");
        properties.put("byear", 1980);
        properties.put("tier", "gold");
        properties.put("age", 30);
        countly.userProfile().setProperties(properties);
        countly.userProfile().save();
        // a session update reports elapsed seconds, so at least one has to pass for it to be sent
        Thread.sleep(1100);
        countly.sessions().updateSession();
        countly.sessions().endSession();
    });

    static final Scenario VIEWS = new Scenario("views", false, countly -> {
        countly.sessions().beginSession();
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("source", "scenario");
        // the end of a view has a duration when a second begins between, however soon it ends
        TestUtils.alignToSecondBoundary();
        countly.views().startView("Home", segmentation);
        countly.views().stopViewWithName("Home");
        countly.views().startView("Settings");
        countly.sessions().endSession();
    });

    static final Scenario CRASH = new Scenario("crash", false, countly -> {
        countly.crashes().addCrashBreadcrumb("breadcrumb one");
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("tier", "gold");
        Exception exception = new Exception("parity crash");
        // a fixed trace, so a test runner, JUnit or D8 update cannot change the size of what the SDK stores
        exception.setStackTrace(new StackTraceElement[] { new StackTraceElement("ly.count.android.sdk.RequestScenarios", "crash", "RequestScenarios.java", 1) });
        countly.crashes().recordHandledException(exception, segmentation);
    });

    static final Scenario CONSENT = new Scenario("consent", true, countly -> {
        countly.consent().giveConsent(new String[] { "sessions", "events" });
        countly.sessions().beginSession();
        countly.events().recordEvent("consented");
        settle(countly);
        countly.consent().removeConsent(new String[] { "events" });
        countly.events().recordEvent("not_consented");
        countly.sessions().endSession();
    });

    static final Scenario DEVICE_ID = new Scenario("device-id", false, countly -> {
        countly.sessions().beginSession();
        countly.deviceId().changeWithMerge("parity-device-002");
        countly.events().recordEvent("after_merge");
        settle(countly);
        countly.deviceId().changeWithoutMerge("parity-device-003");
        countly.events().recordEvent("after_new_id");
        countly.sessions().endSession();
    });

    static final Scenario USER_CHANGE = new Scenario("user-change", false, countly -> {
        countly.sessions().beginSession();
        countly.views().startView("Home");
        countly.events().startEvent("timed");
        // the end of a view has no duration when less than a second passed
        Thread.sleep(1100);
        settle(countly);
        countly.crashes().addCrashBreadcrumb("step of the old user");
        countly.userProfile().setProperty("color", "red");
        countly.deviceId().changeWithoutMerge("parity-device-002");
        countly.events().endEvent("timed");
        countly.events().recordEvent("of_new_user");
        countly.userProfile().setProperty("size", 1);
        countly.userProfile().save();
        countly.crashes().recordHandledException(new Exception("of the new user"));
        countly.sessions().endSession();
    });

    static final Scenario USER_PROPERTIES = new Scenario("user-properties", false, countly -> {
        ModuleUserProfile.UserProfile user = countly.userProfile();
        user.setProperty("plan", "free");
        user.setProperty("plan", "pro");
        user.increment("visits");
        user.incrementBy("visits", 2);
        user.multiply("factor", 2);
        user.multiply("factor", 3);
        user.saveMax("highest", 5);
        user.saveMax("highest", 9);
        user.saveMax("highest", 7);
        user.saveMin("lowest", 5);
        user.saveMin("lowest", 2);
        user.saveMin("lowest", 3);
        user.setOnce("first", "a");
        user.setOnce("first", "b");
        user.push("colors", "red");
        user.push("colors", "blue");
        user.pushUnique("tags", "new");
        user.pushUnique("tags", "paid");
        user.pull("sizes", "small");
        user.pull("sizes", "large");
        user.setProperty("city", "");
        user.setProperty("nothing", null);
        user.setProperty("broken", Double.NaN);
        user.save();
        user.save();
        user.setProperty("score", 1);
        user.increment("score");
        user.setProperty("score", 5);
        user.save();
    });

    static final Scenario SECOND_SESSION = new Scenario("second-session", false, countly -> {
        countly.sessions().beginSession();
        // the end of a view has a duration when a second begins between, however soon it ends
        TestUtils.alignToSecondBoundary();
        countly.views().startView("First");
        countly.sessions().endSession();
        countly.sessions().beginSession();
        countly.views().startView("Second");
        countly.views().startView("Third");
        countly.sessions().endSession();
    });

    static final Scenario TWO_CRASHES = new Scenario("two-crashes", false, countly -> {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("tier", "gold");
        countly.crashes().addCrashBreadcrumb("step one");
        countly.crashes().recordHandledException(new Exception("first crash"), segmentation);
        countly.crashes().addCrashBreadcrumb("step two");
        countly.crashes().recordHandledException(new Exception("second crash"));
    });

    static final Scenario CONSENT_REMOVED = new Scenario("consent-removed", true, countly -> {
        String[] features = { "users", "events", "views", "crashes" };
        countly.crashes().addCrashBreadcrumb("before the consent");
        countly.userProfile().setProperty("early", 1);
        countly.views().startView("Early");
        countly.events().startEvent("early");
        settle(countly);
        countly.consent().giveConsent(new String[] { "sessions" });
        countly.consent().giveConsent(features);
        countly.events().endEvent("early");
        countly.sessions().beginSession();
        countly.views().startView("Home");
        countly.events().startEvent("timed");
        countly.crashes().addCrashBreadcrumb("with the consent");
        // the end of a view has no duration when less than a second passed
        Thread.sleep(1100);
        settle(countly);
        countly.userProfile().setProperty("late", 1);
        countly.consent().removeConsent(new String[] { "users" });
        countly.consent().removeConsent(features);
        countly.views().startView("After");
        countly.events().endEvent("timed");
        countly.userProfile().save();
        settle(countly);
        countly.consent().giveConsent(features);
        countly.events().recordEvent("after_all");
        countly.events().endEvent("timed");
        countly.userProfile().save();
        countly.crashes().recordHandledException(new Exception("after all"));
        countly.consent().removeConsent(new String[] { "sessions" });
        countly.consent().giveConsent(new String[] { "sessions" });
        countly.sessions().beginSession();
        // the end of a session has no duration when less than a second passed
        Thread.sleep(1100);
        countly.sessions().endSession();
    });

    static final Scenario LIMITS = new Scenario("limits", false, countly -> {
        countly.events().recordEvent("special", segmentation("quotes", "a'\"b\\c", "signs", "a&b=c+d%20e", "lines", "a\nb", "time", "2026-01-02T03:04Z", "emoji", "\uD83D\uDE00"));
        countly.events().recordEvent("a_long_key_of_an_event", segmentation("a_long_name_of_a_value", "a text of 20 letters and more"));
        countly.events().recordEvent("many", segmentation("s1", 1, "s2", 2, "s3", 3, "s4", 4, "s5", 5, "s6", 6, "s7", 7));
        countly.events().recordEvent("partly", segmentation("good", "yes", "nothing", null, "broken", Double.NaN));
        countly.events().recordEvent("negative", null, -2, -1.5, -3);
        countly.events().recordEvent("zero", 0);
        countly.events().recordEvent("");
    }) {
        @Override CountlyConfig config() {
            CountlyConfig config = super.config();
            config.sdkInternalLimits.setMaxKeyLength(10).setMaxValueSize(20).setMaxSegmentationValues(5);
            return config;
        }
    };

    static final Scenario AI = new Scenario("ai", false, countly -> {
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("customer_id", "C-1042");
        AiPromptInfo info = countly.ai().recordInteraction(new AiInteraction()
            .setModel("gemini-2.5-flash")
            .setProvider("google")
            .setApiBaseUrl("https://generativelanguage.googleapis.com/v1beta")
            .setStatus(AiStatus.SUCCESS)
            .setFinishReason("STOP")
            .setUsage(new AiUsage().setInput(1200).setOutput(310).setCacheRead(200).setReasoning(60))
            .setLatencyMs(1840.0)
            .setTimeToFirstTokenMs(420.0)
            .setRunId("run-1")
            .setThreadId("thread-1")
            .setTextInput("Where is my order?")
            .setTextOutput("It ships today.")
            .setTools(Arrays.asList(new AiToolCall("search_orders").setCallId("call-1").setArguments(arguments).setStatus(AiStatus.SUCCESS).setLatencyMs(95.0), new AiToolCall("refund").setType(AiToolType.MCP_TOOL_CALL))));
        countly.ai().recordToolCalls(new AiToolRun("run-2", Arrays.asList(new AiToolCall("fetch").setStatus(AiStatus.ERROR).setError("timeout"))));
        countly.ai().recordFeedback(info, AiRating.THUMBS_UP);
        countly.ai().recordFeedback("evt-1", "run-3", AiRating.THUMBS_DOWN);
    });

    static final Scenario EVENTS = new Scenario("events", false, countly -> {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("tier", "gold");
        countly.events().recordEvent("opened");
        countly.events().recordEvent("purchase", segmentation, 2, 9.99, 5);
        countly.events().startEvent("checkout");
        // a duration under a millisecond is left out of the event, which would change its size from run to run
        Thread.sleep(50);
        countly.events().endEvent("checkout", segmentation, 1, 19.99);
    });

    static final Scenario USER_PROFILE = new Scenario("user-profile", false, countly -> {
        countly.userProfile().setProperty("tier", "gold");
        countly.userProfile().increment("visits");
        countly.userProfile().push("tags", "benchmark");
        // a pull from "tags" would save the push first, in a request of its own
        countly.userProfile().pull("old_tags", "old");
        countly.userProfile().saveMax("score", 42);
        countly.userProfile().save();
    });

    static final Scenario LOCATION = new Scenario("location", false, countly -> {
        countly.location().setLocation("TR", "Istanbul", "41.0082,28.9784", null);
        countly.location().disableLocation();
    });

    static final Scenario APM = new Scenario("apm", false, countly -> {
        Map<String, Integer> metrics = new HashMap<>();
        metrics.put("items", 3);
        countly.apm().startTrace("checkout");
        countly.apm().endTrace("checkout", metrics);
        countly.apm().recordNetworkTrace("/api/checkout", 200, 120, 340, 1_700_000_000_000L, 1_700_000_000_250L);
    });

    static final Scenario ATTRIBUTION = new Scenario("attribution", false, countly -> {
        countly.attribution().recordDirectAttribution("countly", "{\"cid\":\"parity-campaign\",\"cuid\":\"parity-user\"}");
        Map<String, String> attribution = new HashMap<>();
        attribution.put("adid", "parity-advertising-id");
        countly.attribution().recordIndirectAttribution(attribution);
    });

    // The push token handed over as CountlyPush does once Firebase gives it one (CountlyPush itself needs Firebase). The
    // SDK queues the token request 10 seconds later, after the session start. A push action always records through the
    // shared instance, which this scenario's counted instance is not, so it is timed in the call cost benchmarks only.
    static final Scenario PUSH = new Scenario("push", false, countly -> {
        countly.onRegistrationId("parity-push-token", Countly.CountlyMessagingProvider.FCM);
        Thread.sleep(ConnectionQueue.tokenRequestDelayMs + 500);
    });

    static final Scenario DIRECT_REQUEST = new Scenario("direct-request", false, countly -> {
        Map<String, String> request = new HashMap<>();
        request.put("scenario", "direct_request");
        countly.requestQueue().addDirectRequest(request);
    });

    /**
     * The init config every scenario starts from: manual sessions, the parity device ID, fixed device metrics and AI
     * observability at level 2.
     *
     * @return config
     */
    static CountlyConfig config() {
        CountlyConfig config = new CountlyConfig(TestUtils.getApplication(), "parity-app-key", "https://parity.example")
            .setDeviceId("parity-device-001")
            .enableManualSessionControl()
            .setTrackOrientationChanges(false)
            .setLoggingEnabled(true);
        config.metricProviderOverride = new MockedMetricProvider();
        config.ai.setObservabilityLevel(2);
        return config;
    }

    /**
     * Moves the recorded events into the request queue and waits until the queue stops growing, so that what the calls
     * before queued stays apart from what follows.
     *
     * @param countly the SDK
     * @throws InterruptedException when waiting is interrupted
     */
    static void settle(Countly countly) throws InterruptedException {
        countly.moduleRequestQueue.sendEventsIfNeeded(true);
        int count = -1;
        long quietSince = System.currentTimeMillis();
        long started = quietSince;
        while (System.currentTimeMillis() - started < 10_000) {
            Thread.sleep(50);
            int queued = TestUtils.getCountlyStore().getRequests().length;
            if (queued != count) {
                count = queued;
                quietSince = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - quietSince > 500) {
                return;
            }
        }
        Assert.fail("the request queue kept changing for 10 seconds");
    }

    /**
     * A segmentation of names and values.
     *
     * @param namesAndValues a name, its value, the next name and so on
     * @return segmentation
     */
    private static Map<String, Object> segmentation(Object... namesAndValues) {
        Map<String, Object> segmentation = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            segmentation.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return segmentation;
    }

    /**
     * The event segmentation of the parity scenario, with one value of every type.
     *
     * @return segmentation
     */
    private static Map<String, Object> paritySegmentation() {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("nar", "uto");
        segmentation.put("sasuke", MAX_INT);
        segmentation.put("sakura", false);
        segmentation.put("itachi", Double.MAX_VALUE);
        segmentation.put("kakaski", Double.MIN_VALUE);
        segmentation.put("hashirama", -MAX_INT);
        Map<String, Object> tobi = new HashMap<>();
        tobi.put("obito", "uchiha");
        tobi.put("zetsu", "white");
        segmentation.put("tobi", tobi);
        segmentation.put("stringList", Arrays.asList("value1", "value2", "value3"));
        segmentation.put("intList", Arrays.asList(1, 2, 3));
        segmentation.put("doubleList", Arrays.asList(1.1, 2.2, 3.3));
        segmentation.put("boolList", Arrays.asList(true, false, true));
        segmentation.put("mixedList", Arrays.asList("value1", 2, 3.3, true));
        List<Map<String, Object>> mapList = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            Map<String, Object> entry = new HashMap<>();
            entry.put("key1", "value" + i);
            entry.put("key2", i + 1);
            mapList.add(entry);
        }
        segmentation.put("mapList", mapList);
        return segmentation;
    }
}
