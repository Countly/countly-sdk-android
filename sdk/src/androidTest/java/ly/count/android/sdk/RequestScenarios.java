package ly.count.android.sdk;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Assert;

/**
 * The five fixed scenarios every Countly SDK runs in its request tests: parity, views, crash, consent and device-id.
 * The request records (scRQ_RequestScenarioTests) and the work counts (scPF_WorkCountTests) run the same calls.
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
    static final class Scenario {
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

    /**
     * The init config every scenario starts from: manual sessions, the parity device ID and fixed device metrics.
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
     * Compares a record with the one committed under sdk/api/[folder]/[name].json and fails with the current record when they
     * differ. The failure prints the record in a block ./gradlew :sdk:requestsUpdate writes back to sdk/api/.
     *
     * @param folder folder under sdk/api/
     * @param name record name, the file name without .json
     * @param current the record this run produced
     * @param what what the record describes, for the failure message
     * @param also what else a deliberate change needs, for the failure message
     * @throws IOException when the committed record cannot be read
     */
    static void assertRecord(String folder, String name, String current, String what, String also) throws IOException {
        String path = folder + "/" + name + ".json";
        String committed = committedRecord(folder, name);
        if (committed.equals(current)) {
            return;
        }
        // test reports drop the leading spaces of each line, so the JSON is printed behind a prefix requestsUpdate removes
        StringBuilder printed = new StringBuilder();
        for (String line : current.split("\n")) {
            printed.append("| ").append(line).append("\n");
        }
        Assert.fail(what + " differ from sdk/api/" + path + ". If that is deliberate, run ./gradlew :sdk:requestsUpdate, check the difference and " + also + ".\n"
            + "----- " + path + " -----\n" + printed + "----- end -----");
    }

    /**
     * A committed record, from the androidTest assets that sdk/api/ provides.
     *
     * @param folder folder under sdk/api/
     * @param name record name
     * @return file content, or a note that it is missing
     * @throws IOException when the asset cannot be read
     */
    private static String committedRecord(String folder, String name) throws IOException {
        String path = folder + "/" + name + ".json";
        String[] listed = InstrumentationRegistry.getInstrumentation().getContext().getAssets().list(folder);
        if (listed == null || !Arrays.asList(listed).contains(name + ".json")) {
            return "(no sdk/api/" + path + ")\n";
        }
        try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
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
