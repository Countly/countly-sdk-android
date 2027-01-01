package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The cool-down after a failed request, against a local server: nothing starts an earlier attempt, the same request is
 * tried again after it, and a success leaves no wait behind.
 */
@RunWith(AndroidJUnit4.class)
public class FailedRequestCooldownTests {
    private static final MockResponse SUCCESS = new MockResponse().setResponseCode(200).setBody("{\"result\":\"Success\"}");
    private static final MockResponse SERVER_ERROR = new MockResponse().setResponseCode(500).setBody("Internal Server Error");

    private final List<Attempt> attempts = new CopyOnWriteArrayList<>();
    private volatile MockResponse answer = SUCCESS;
    private volatile boolean failNextMerge = false;
    private MockWebServer server;
    private Countly countly;

    @Before
    public void setUp() throws IOException {
        Countly.sharedInstance().halt();
        TestUtils.getCountlyStore().clear();
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                Attempt attempt = new Attempt(request.getBody().readUtf8());
                attempts.add(attempt);
                if (failNextMerge && attempt.body.contains("&old_device_id=")) {
                    failNextMerge = false;
                    return SERVER_ERROR;
                }
                return answer;
            }
        });
        server.start();
    }

    @After
    public void tearDown() throws IOException {
        if (countly != null) {
            countly.halt();
        }
        server.shutdown();
    }

    /**
     * Newly queued requests and timer ticks leave a failing server alone until the cool-down is over. Then the request
     * that failed goes first, on its own, without a new request or a tick.
     */
    @Test
    public void queuedRequestsAndTimerTicks_waitForTheCooldown() throws Exception {
        answer = SERVER_ERROR;
        init(config().setFailedRequestCooldown(4));

        countly.events().recordEvent("first");
        waitForAttempts(1);

        for (int i = 0; i < 5; i++) {
            Thread.sleep(300);
            countly.events().recordEvent("queued_" + i);
            countly.onTimer();
        }
        Assert.assertEquals(attempts.toString(), 1, attempts.size());
        Assert.assertEquals(6, TestUtils.getCountlyStore().getRequests().length);

        answer = SUCCESS;
        waitForAttempts(7);

        long waitedMs = attempts.get(1).timeMs - attempts.get(0).timeMs;
        Assert.assertTrue("tried again after " + waitedMs + " ms", waitedMs >= 4000 && waitedMs < 8000);
        Assert.assertTrue(attempts.get(0).body.contains("first"));
        Assert.assertTrue(attempts.get(1).body.contains("first"));
        for (int i = 0; i < 5; i++) {
            Assert.assertTrue(attempts.get(i + 2).body.contains("queued_" + i));
        }
    }

    /**
     * A second failure starts a cool-down of its own
     */
    @Test
    public void everyFailure_startsACooldown() throws Exception {
        answer = SERVER_ERROR;
        init(config().setFailedRequestCooldown(2));

        countly.events().recordEvent("first");
        for (int i = 0; i < 25; i++) {
            Thread.sleep(200);
            countly.onTimer();
        }

        Assert.assertTrue(attempts.toString(), attempts.size() == 2 || attempts.size() == 3);
        for (int i = 1; i < attempts.size(); i++) {
            Assert.assertTrue(attempts.toString(), attempts.get(i).timeMs - attempts.get(i - 1).timeMs >= 2000);
        }
    }

    /**
     * After a success requests go out right away again, with the cool-down long enough to show a leftover
     */
    @Test
    public void afterASuccess_requestsAreSentRightAway() throws Exception {
        answer = SERVER_ERROR;
        init(config().setFailedRequestCooldown(3));
        countly.events().recordEvent("first");
        waitForAttempts(1);
        answer = SUCCESS;
        waitForAttempts(2);
        waitUntil("the queue is not empty", () -> TestUtils.getCountlyStore().getRequests().length == 0);

        for (int i = 0; i < 3; i++) {
            Thread.sleep(200);
            long recordedMs = UtilsTime.monotonicTimeMs();
            countly.events().recordEvent("next_" + i);
            waitForAttempts(3 + i);
            long tookMs = attempts.get(2 + i).timeMs - recordedMs;
            Assert.assertTrue("sent after " + tookMs + " ms", tookMs < 1500);
        }
    }

    /**
     * Everything the guide counts as a failure starts the cool-down: a status outside 2xx, 4xx included, a body that is
     * not a JSON object with "result", and a timeout
     */
    @Test
    public void everyKindOfFailure_startsTheCooldown() throws Exception {
        List<MockResponse> failures = Arrays.asList(
            new MockResponse().setResponseCode(302),
            new MockResponse().setResponseCode(400).setBody("{\"result\":\"App does not exist\"}"),
            new MockResponse().setResponseCode(503),
            new MockResponse().setResponseCode(200),
            new MockResponse().setResponseCode(200).setBody("<html></html>"),
            new MockResponse().setResponseCode(200).setBody("{\"other\":1}"),
            new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));

        for (MockResponse failure : failures) {
            attempts.clear();
            answer = failure;
            init(config().setRequestTimeoutDuration(1));

            countly.events().recordEvent("first");
            waitForAttempts(1);
            for (int i = 0; i < 5; i++) {
                Thread.sleep(400);
                countly.onTimer();
            }

            Assert.assertEquals(failure.getStatus() + " " + attempts, 1, attempts.size());
            Assert.assertEquals(1, TestUtils.getCountlyStore().getRequests().length);
            countly.halt();
        }
    }

    /**
     * A halted instance tries nothing again when its cool-down would be over
     */
    @Test
    public void halt_endsTheCooldownWithoutARetry() throws Exception {
        answer = SERVER_ERROR;
        init(config().setFailedRequestCooldown(1));
        countly.events().recordEvent("first");
        waitForAttempts(1);

        countly.halt();
        Thread.sleep(2000);

        Assert.assertEquals(attempts.toString(), 1, attempts.size());
    }

    /**
     * The server creates a user for the first request of an ID it does not know, so the automatic remote config download
     * after a change with merge waits for the merge request, through a cool-down and through a failure of that request
     */
    @Test
    public void remoteConfigDownload_waitsForTheMergeRequest() throws Exception {
        init(config().setFailedRequestCooldown(2).enableRemoteConfigAutomaticTriggers());
        waitForAttempts(1);
        answer = SERVER_ERROR;
        countly.events().recordEvent("first");
        waitForAttempts(2);

        failNextMerge = true;
        countly.deviceId().changeWithMerge("merged_user");
        Thread.sleep(500);
        countly.onTimer();
        answer = SUCCESS;
        waitUntil("no download for the merged user", () -> !indexesOf("&device_id=merged_user&", "&method=rc").isEmpty());
        Thread.sleep(500);

        List<Integer> merges = indexesOf("&device_id=merged_user&", "&old_device_id=");
        List<Integer> downloads = indexesOf("&device_id=merged_user&", "&method=rc");
        Assert.assertEquals(attempts.toString(), 2, merges.size());
        Assert.assertEquals(attempts.toString(), 1, downloads.size());
        Assert.assertTrue(attempts.toString(), downloads.get(0) > merges.get(1));
        Assert.assertEquals(attempts.toString(), merges.get(0), indexesOf("&device_id=merged_user&").get(0));
    }

    /**
     * Init sends a merge request that an earlier run left, before the automatic download, without a timer tick. It does
     * so after the app's next call, so a server URL changed right after init is the one in use, on the main thread and on
     * another one
     */
    @Test
    public void mergeRequestOfAnEarlierRun_isSentAfterInit() throws Exception {
        for (boolean onMainThread : new boolean[] { true, false }) {
            try (MockWebServer oldServer = new MockWebServer()) {
                oldServer.start();
                storeMergeRequestOfAnEarlierRun();
                Runnable initAndChangeUrl = () -> {
                    init(config().setDeviceId("merged_user").enableRemoteConfigAutomaticTriggers().setServerURL("http://localhost:" + oldServer.getPort()));
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    countly.requestQueue().changeServerUrl("http://localhost:" + server.getPort());
                };
                if (onMainThread) {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(initAndChangeUrl);
                } else {
                    initAndChangeUrl.run();
                }
                waitUntil("no download", () -> !indexesOf("&method=rc").isEmpty());

                Assert.assertEquals("on main thread: " + onMainThread, 0, oldServer.getRequestCount());
                Assert.assertEquals(Collections.singletonList(0), indexesOf("&old_device_id=before"));
                Assert.assertEquals(1, indexesOf("&method=rc").size());
            }
            countly.halt();
            attempts.clear();
        }

        storeMergeRequestOfAnEarlierRun();
        init(config().setDeviceId("merged_user").enableRemoteConfigAutomaticTriggers());
        waitUntil("no download", () -> !indexesOf("&method=rc").isEmpty());
        Assert.assertEquals(Collections.singletonList(0), indexesOf("&old_device_id=before"));
    }

    /**
     * An instance that is removed and created again, while its merge request is on its way, downloads once the answer
     * arrived and does not wait for the timer, also while the one before is still in its teardown
     */
    @Test
    public void instanceCreatedAgain_downloadsWhenTheMergeRequestOfTheOneBeforeIsAnswered() throws Exception {
        for (boolean inTeardown : new boolean[] { false, true }) {
            attempts.clear();
            createInstanceAgainDuringItsMerge(inTeardown);
        }
    }

    /**
     * Removes a named instance while its merge request is on its way, creates it again and expects its download.
     *
     * @param inTeardown true to leave the remote config module of the removed one in place, as in the middle of a teardown
     */
    private void createInstanceAgainDuringItsMerge(boolean inTeardown) throws Exception {
        String name = "created_again";
        try {
            Countly before = Countly.instance(name).init(config().setDeviceId("before").enableRemoteConfigAutomaticTriggers());
            ModuleRemoteConfig moduleBefore = before.moduleRemoteConfig;
            waitForAttempts(1);
            answer = new MockResponse().setResponseCode(200).setBody("{\"result\":\"Success\"}").setHeadersDelay(4, TimeUnit.SECONDS);
            Countly.instance(name).deviceId().changeWithMerge("merged_user");
            waitUntil("no merge request", () -> !indexesOf("&old_device_id=before").isEmpty());
            answer = SUCCESS;

            Countly.removeInstance(name);
            if (inTeardown) {
                before.moduleRemoteConfig = moduleBefore;
            }
            Countly again = Countly.instance(name).init(config().enableRemoteConfigAutomaticTriggers());
            Assert.assertEquals("the merge request was answered too early", 1, again.countlyStore.getRequests().length);
            waitUntil("no download", () -> !indexesOf("&device_id=merged_user&", "&method=rc").isEmpty());
            Assert.assertEquals(attempts.toString(), 1, indexesOf("&old_device_id=before").size());
        } finally {
            Countly.instance(name).halt();
            Countly.removeInstance(name);
        }
    }

    /**
     * A refresh enters the content zone once the stored requests are sent, unless the app exited the zone or another user
     * came meanwhile. When the app entered the zone again after the exit, content is asked for then and by the refresh
     */
    @Test
    public void refreshContentZone_doesNotUndoAnExitDuringTheCooldown() throws Exception {
        List<Runnable> meanwhile = Arrays.asList(
            () -> {
            },
            () -> countly.contents().exitContentZone(),
            () -> countly.deviceId().changeWithoutMerge("next_user"),
            () -> {
                countly.contents().exitContentZone();
                countly.contents().enterContentZone();
            });
        List<Integer> contentRequests = Arrays.asList(1, 0, 0, 2);

        for (int i = 0; i < meanwhile.size(); i++) {
            attempts.clear();
            TestUtils.getCountlyStore().clear();
            answer = SERVER_ERROR;
            init(config().setFailedRequestCooldown(2));
            countly.moduleContent.CONTENT_START_DELAY_MS = 0;
            countly.events().recordEvent("first");
            waitForAttempts(1);

            countly.contents().refreshContentZone();
            meanwhile.get(i).run();
            answer = SUCCESS;
            waitUntil("the queue is not empty", () -> TestUtils.getCountlyStore().getRequests().length == 0);
            Thread.sleep(1500);

            Assert.assertEquals(i + " " + attempts, (int) contentRequests.get(i), indexesOf("&method=queue").size());
            countly.halt();
        }
    }

    /**
     * With nothing to send there is nothing to wait for, so a refresh enters the content zone right away. The cool-down
     * goes on for what is recorded next
     */
    @Test
    public void refreshContentZone_withAnEmptyQueue_doesNotWaitForTheCooldown() throws Exception {
        answer = SERVER_ERROR;
        init(config());
        countly.moduleContent.CONTENT_START_DELAY_MS = 0;
        countly.events().recordEvent("first");
        waitForAttempts(1);
        Thread.sleep(300);

        countly.requestQueue().flushQueues();
        countly.contents().refreshContentZone();
        waitUntil("no content request", () -> !indexesOf("&method=queue").isEmpty());

        countly.events().recordEvent("next");
        Thread.sleep(500);
        Assert.assertTrue(attempts.toString(), indexesOf("next").isEmpty());
        Assert.assertEquals(1, TestUtils.getCountlyStore().getRequests().length);
    }

    /**
     * 60 seconds unless the app says otherwise, and a value below 1 is ignored with a warning that names it: the value
     * from before stays. Init logs the value in use
     */
    @Test
    public void config_defaultAndInvalidValues() {
        Assert.assertEquals(60, new CountlyConfig().failedRequestCooldown);
        Assert.assertEquals(1, new CountlyConfig().setFailedRequestCooldown(1).failedRequestCooldown);
        Assert.assertEquals(60, new CountlyConfig().setFailedRequestCooldown(0).failedRequestCooldown);
        Assert.assertEquals(5, new CountlyConfig().setFailedRequestCooldown(5).setFailedRequestCooldown(-1).failedRequestCooldown);

        String log = logOfInit(config().setFailedRequestCooldown(-3));
        Assert.assertTrue(log, log.contains("Warning [Init] setFailedRequestCooldown, the provided [-3] seconds"));
        Assert.assertTrue(log, log.contains("Info [Init] failed request cool-down set to [60] seconds"));
        Assert.assertEquals(60, countly.connectionQueue_.failedRequestCooldownSeconds);
        countly.halt();
        log = logOfInit(config().setFailedRequestCooldown(7));
        Assert.assertFalse(log, log.contains("setFailedRequestCooldown"));
        Assert.assertTrue(log, log.contains("Info [Init] failed request cool-down set to [7] seconds"));
        Assert.assertEquals(7, countly.connectionQueue_.failedRequestCooldownSeconds);
    }

    /** Starts the instance under test with the given config and returns what its init logged, each line after its level. */
    private @NonNull String logOfInit(@NonNull CountlyConfig config) {
        final List<String> lines = Collections.synchronizedList(new ArrayList<>());
        init(config.setLogListener((message, level) -> lines.add(level + " " + message)));
        return lines.toString();
    }

    /** Where in the order of arrival the requests are that contain all the given texts. */
    private @NonNull List<Integer> indexesOf(@NonNull String... texts) {
        List<Integer> indexes = new ArrayList<>();
        for (int i = 0; i < attempts.size(); i++) {
            boolean containsAll = true;
            for (String text : texts) {
                containsAll &= attempts.get(i).body.contains(text);
            }
            if (containsAll) {
                indexes.add(i);
            }
        }
        return indexes;
    }

    /** Leaves a merge request in the store, with the current data version, as a migration would rewrite the request. */
    private void storeMergeRequestOfAnEarlierRun() {
        TestUtils.getCountlyStore().setDataSchemaVersion(MigrationHelper.DATA_SCHEMA_VERSIONS);
        TestUtils.getCountlyStore().replaceRequests(new String[] { "app_key=" + TestUtils.commonAppKey + "&device_id=merged_user&t=0&old_device_id=before&timestamp=1" });
    }

    private void init(@NonNull CountlyConfig config) {
        countly = new Countly().init(config);
    }

    /** A config that sends every event as its own POST request to the local server, and nothing else. */
    private @NonNull CountlyConfig config() {
        return TestUtils.createBaseConfig().setServerURL("http://localhost:" + server.getPort()).setHttpPostForced(true).setEventQueueSizeToSend(1)
            .enableManualSessionControl().setTrackOrientationChanges(false).disableHealthCheck().disableSDKBehaviorSettingsUpdates();
    }

    private void waitForAttempts(int count) throws Exception {
        waitUntil("expected " + count + " attempts", () -> attempts.size() >= count);
    }

    /** Waits up to 15 seconds for the condition to hold. */
    private void waitUntil(@NonNull String message, @NonNull Callable<Boolean> condition) throws Exception {
        for (int i = 0; i < 300; i++) {
            if (condition.call()) {
                return;
            }
            Thread.sleep(50);
        }
        Assert.fail(message + ", got " + attempts);
    }

    /** A request as it reached the local server, with the time it did. */
    private static class Attempt {
        final long timeMs = UtilsTime.monotonicTimeMs();
        final String body;

        Attempt(@NonNull String body) {
            this.body = body;
        }

        @NonNull @Override public String toString() {
            return "{" + timeMs + " ms, " + body + "}";
        }
    }
}
