package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.CountlyConfig;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.ServerAnswer;
import ly.count.android.sdk.internal.SessionReplayHooks;
import ly.count.android.sdk.internal.SessionReplayHost;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** How the uploader sends, keeps and drops recording chunks */
@RunWith(AndroidJUnit4.class)
public class SessionReplayUploaderTests {
    /** A device ID of another type than the one the host has now */
    private static final DeviceIdentity RECORDED = new DeviceIdentity("device-recorded", DeviceIdType.OPEN_UDID);

    private FakeHost host;
    private File queue;

    @Before
    public void setUp() {
        host = new FakeHost();
        queue = new File(host.directory, "queue");
    }

    @After
    public void tearDown() {
        TestFiles.deleteRecursively(host.directory);
    }

    /** Adds a chunk of recording "r1" with the given sequence number */
    private static void addChunk(SessionReplayUploader uploader, int sequence) {
        addChunk(uploader, "r1", sequence);
    }

    /** Adds a chunk of the given recording */
    private static void addChunk(SessionReplayUploader uploader, String recordingId, int sequence) {
        uploader.addChunk(new byte[] { 1, 2, 3 }, RECORDED, recordingId, "s1", sequence, false, 10L, 20L, "{}");
    }

    /** The values of a field of the chunks that were sent, oldest first */
    private List<String> sentValues(String field) {
        List<String> values = new ArrayList<>();
        synchronized (host.sentRequests) {
            for (FakeHost.SentRequest request : host.sentRequests) {
                values.add(request.fields.get(field));
            }
        }
        return values;
    }

    /** The device IDs the chunks were sent under, each with its type, oldest first */
    private List<String> sentDeviceIds() {
        List<String> ids = new ArrayList<>();
        synchronized (host.sentRequests) {
            for (FakeHost.SentRequest request : host.sentRequests) {
                ids.add(request.deviceId.id + " " + request.deviceId.type);
            }
        }
        return ids;
    }

    /** A stop while a chunk is being sent lets that send finish, deletes that chunk and sends nothing else */
    @Test
    public void stop_whileAChunkIsSent_sendsNoOtherChunk() throws Exception {
        host.hold = new CountDownLatch(1);
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        addChunk(uploader, 0);
        addChunk(uploader, 1);
        addChunk(uploader, 2);
        Assert.assertTrue("the first chunk is being sent", host.started.await(5, TimeUnit.SECONDS));

        uploader.stop(false);
        host.hold.countDown();

        Assert.assertTrue("the uploader ends its work", executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals("no other chunk was tried", 1, host.attemptCount());
        Assert.assertEquals("only the chunk in flight was sent", 1, host.sentCount());
        Assert.assertEquals("the chunk the server took is gone, the others wait for the next start", 2, TestFiles.chunkCount(queue));
    }

    @NonNull private static SessionReplaySettings settings(@NonNull String behaviorSettings) throws Exception {
        return SessionReplaySettings.resolve(new JSONObject(behaviorSettings), null, 0);
    }

    /** Adds a chunk recorded for an app under settings */
    private static void addChunkOf(@NonNull SessionReplayUploader uploader, @NonNull String recordingId, @NonNull String appKey, @NonNull String behaviorSettings) throws Exception {
        JSONObject owner = new JSONObject().put("app_key", appKey).put("privacy", settings(behaviorSettings).privacy());
        uploader.addChunk(new byte[] { 1 }, FakeHost.given("device"), recordingId, "s1", 0, false, 10L, 20L, "{}", owner);
    }

    /** What waits is dropped once more is hidden than in it, but not what another app recorded, also after a restart */
    @Test
    public void whatHidesLess_isDropped_onceMoreIsHidden() throws Exception {
        host.networking = false;
        SessionReplayUploader first = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        addChunkOf(first, "open", "key", "{\"rec_mask\":\"inputs\"}");
        addChunkOf(first, "strict", "key", "{\"rec_mask\":\"strict\",\"rec_scr\":[{\"v\":\"Pin\",\"m\":\"all\"}]}");
        addChunkOf(first, "noRule", "key", "{\"rec_mask\":\"strict\"}");
        addChunkOf(first, "other", "other-app", "{\"rec_mask\":\"inputs\"}");
        ReplayHarness.waitUntil("the chunks are stored", () -> TestFiles.chunkCount(queue) == 4);
        first.stop(false);

        SessionReplayUploader next = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        next.keepMaskedAs(settings("{\"rec_mask\":\"sensitive\",\"rec_scr\":[{\"v\":\"Pin\",\"m\":\"text\"}]}"));
        ReplayHarness.waitUntil("what hides less is gone", () -> TestFiles.chunkCount(queue) == 2);
        next.stop(true);
    }

    /** A chunk of another app waits for that one, and holds no other back */
    @Test
    public void aChunkOfAnotherApp_waitsForIt() throws Exception {
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        addChunkOf(uploader, "other", "other-app", "{}");
        addChunkOf(uploader, "own", "key", "{}");
        Assert.assertTrue(host.sent.await(5, TimeUnit.SECONDS));
        ReplayHarness.waitUntil("only the other one waits", () -> TestFiles.chunkCount(queue) == 1);
        Assert.assertEquals(Collections.singletonList("own"), sentValues("rid"));
        uploader.stop(true);
    }

    /** The SDK gets a chunk with every field the server needs, in their order, and as a file with a name and a type */
    @Test
    public void send_givesTheSdkEveryFieldOfTheChunk() throws Exception {
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        uploader.addChunk(new byte[] { 1, 2, 3 }, RECORDED, "r1", "s1", 4, true, 10L, 20L, "{\"kind\":\"study\"}");
        Assert.assertTrue("the chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
        uploader.stop(true);

        synchronized (host.sentRequests) {
            FakeHost.SentRequest request = host.sentRequests.get(0);
            Assert.assertEquals("/i/session-replays/chunk", request.endpoint);
            Assert.assertEquals("{rid=r1, stream=s1, seq=4, final=1, ct0=10, ct1=20, meta={\"kind\":\"study\"}}", request.fields.toString());
            Assert.assertEquals("chunk chunk.gz application/gzip", request.file.field + " " + request.file.name + " " + request.file.contentType);
            Assert.assertArrayEquals(new byte[] { 1, 2, 3 }, request.file.content);
        }
        Assert.assertEquals(Collections.singletonList("device-recorded OPEN_UDID"), sentDeviceIds());
    }

    /** Control: without a stop every chunk is sent and none is left on disk */
    @Test
    public void control_withoutAStop_everyChunkIsSent() throws Exception {
        host.sent = new CountDownLatch(3);
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        addChunk(uploader, 0);
        addChunk(uploader, 1);
        addChunk(uploader, 2);

        Assert.assertTrue("every chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
        uploader.stop(false);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals(3, host.sentCount());
        Assert.assertEquals(0, TestFiles.chunkCount(queue));
    }

    /** A stop drops the send waiting for the server's retry_after, so no thread is left waiting for it */
    @Test
    public void stop_dropsTheWaitingRetryAndEndsItsThread() throws Exception {
        host.status = 429;
        host.reply = "{\"retry_after\":3600}";
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        addChunk(uploader, 0);
        Assert.assertTrue("the chunk was sent once", host.sent.await(5, TimeUnit.SECONDS));

        uploader.stop(true);

        Assert.assertTrue("no retry keeps the uploader's thread alive", executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals(0, TestFiles.chunkCount(queue));
    }

    /** Stores one chunk on disk as an earlier run would leave it, through an uploader that can not send */
    private void leaveAChunkFromAnEarlierRun() throws Exception {
        FakeHost offline = new FakeHost(host.directory);
        offline.networking = false;
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader earlier = new SessionReplayUploader(queue, offline, executor, 0);
        addChunk(earlier, 0);
        earlier.stop(false);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals(1, TestFiles.chunkCount(queue));
    }

    /** A chunk was recorded with the consent, so it is sent also when the next run does not have it */
    @Test
    public void keptChunk_isSentWithoutTheConsentOfThisRun() throws Exception {
        leaveAChunkFromAnEarlierRun();
        host.consent = false;

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        try {
            Assert.assertTrue("the chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals("with the type it was recorded under", Collections.singletonList("device-recorded OPEN_UDID"), sentDeviceIds());
        } finally {
            uploader.stop(true);
        }
    }

    /** A chunk kept from an earlier run is not sent at once, so the settings of this run can still drop it */
    @Test
    public void keptChunk_isNotSentAtOnce() throws Exception {
        leaveAChunkFromAnEarlierRun();

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 1500);
        try {
            Assert.assertFalse("not sent during the wait", host.sent.await(700, TimeUnit.MILLISECONDS));
            Assert.assertTrue("sent after the wait", host.sent.await(5, TimeUnit.SECONDS));
        } finally {
            uploader.stop(true);
        }
    }

    /** After a merge the waiting chunks are sent under the new device ID, also those recorded before it that come after */
    @Test
    public void mergeDeviceId_sendsWaitingChunksUnderTheNewId() throws Exception {
        host.networking = false;
        host.sent = new CountDownLatch(2);
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 50);
        try {
            addChunk(uploader, 0);
            uploader.mergeDeviceId("device-recorded", FakeHost.given("device-second"));
            uploader.mergeDeviceId("device-second", FakeHost.given("device-third"));
            addChunk(uploader, 1);
            // the uploader works in order: with the second chunk stored, the merges are done
            long deadline = System.currentTimeMillis() + 5000;
            while (TestFiles.chunkCount(queue) < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            Assert.assertEquals("both chunks wait", 2, TestFiles.chunkCount(queue));

            host.networking = true;
            Assert.assertTrue("both chunks are sent", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(Arrays.asList("device-third DEVELOPER_SUPPLIED", "device-third DEVELOPER_SUPPLIED"), sentDeviceIds());
        } finally {
            uploader.stop(true);
        }
    }

    /** A merge is kept for the next start, with the chunk itself */
    @Test
    public void mergeDeviceId_isKeptOnDisk() throws Exception {
        FakeHost offline = new FakeHost(host.directory);
        offline.networking = false;
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader earlier = new SessionReplayUploader(queue, offline, executor, 0);
        addChunk(earlier, 0);
        earlier.mergeDeviceId("device-recorded", FakeHost.given("device-second"));
        earlier.stop(false);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals(1, TestFiles.chunkCount(queue));

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        try {
            Assert.assertTrue("the chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(Arrays.asList("device-second DEVELOPER_SUPPLIED"), sentDeviceIds());
            synchronized (host.sentRequests) {
                Assert.assertArrayEquals(new byte[] { 1, 2, 3 }, host.sentRequests.get(0).file.content);
            }
        } finally {
            uploader.stop(true);
        }
    }

    /** A recording the server puts off waits on its own, the chunks of another one are sent */
    @Test
    public void putOffRecording_doesNotHoldTheOthers() throws Exception {
        host.status = 409;
        host.statusOnlyFor = "r1";
        host.reply = "{\"retry_after\":3600}";
        host.sent = new CountDownLatch(3);
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        addChunk(uploader, "r1", 0);
        addChunk(uploader, "r1", 1);
        addChunk(uploader, "r2", 0);
        addChunk(uploader, "r2", 1);
        Assert.assertTrue("the other recording is sent", host.sent.await(5, TimeUnit.SECONDS));
        uploader.stop(false);

        Assert.assertEquals(Arrays.asList("r1", "r2", "r2"), sentValues("rid"));
    }

    /** A recording the server puts off is sent when its time has come */
    @Test
    public void putOffRecording_isSentAfterItsWait() throws Exception {
        host.status = 409;
        host.reply = "{\"retry_after\":1}";
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        try {
            addChunk(uploader, 0);
            Assert.assertTrue("the chunk was put off", host.sent.await(5, TimeUnit.SECONDS));
            host.sent = new CountDownLatch(1);
            host.status = 200;
            Assert.assertTrue("the chunk is sent again", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(2, host.sentCount());
        } finally {
            uploader.stop(true);
        }
    }

    /** Keeps how many seconds each piece of work was to wait, and does it at once unless it is told to wait */
    private static final class ImpatientExecutor extends ScheduledThreadPoolExecutor {
        final List<Long> waits = new CopyOnWriteArrayList<>();
        private final boolean isPatient;

        ImpatientExecutor() {
            this(false);
        }

        ImpatientExecutor(boolean isPatient) {
            super(1);
            this.isPatient = isPatient;
        }

        /** The longest of the waits so far, 0 when there was none */
        long longestWait() {
            return waits.isEmpty() ? 0 : Collections.max(waits);
        }

        @NonNull @Override public ScheduledFuture<?> schedule(@NonNull Runnable work, long delay, @NonNull TimeUnit unit) {
            if (delay > 0) {
                waits.add(Math.round(unit.toMillis(delay) / 1000.0));
            }
            return super.schedule(work, isPatient ? delay : 0, unit);
        }
    }

    /** An uploader that gets a chunk of each recording before the server answers to the first of them, with these answers and then as always */
    @NonNull private SessionReplayUploader uploaderOf(@NonNull ImpatientExecutor executor, @NonNull List<ServerAnswer> answers, @NonNull String... recordingIds) {
        host.forgetSent();
        host.answers.addAll(answers);
        host.hold = new CountDownLatch(1);
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        for (int sequence = 0; sequence < recordingIds.length; sequence++) {
            addChunk(uploader, recordingIds[sequence], sequence);
        }
        host.hold.countDown();
        return uploader;
    }

    /** Waits until so many chunks were sent, and ends the uploader */
    private void stopAfter(int count, @NonNull SessionReplayUploader uploader, @NonNull ImpatientExecutor executor) throws Exception {
        ReplayHarness.waitUntil(count + " chunks are sent", () -> host.sentCount() >= count);
        uploader.stop(true);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }

    /** While the server takes nothing, whatever it answers, nothing is sent for a while, twice as long each time, up to an hour, and the chunk is kept */
    @Test
    public void noAnswer_waitsTwiceAsLongEachTime() throws Exception {
        List<ServerAnswer> answers = Arrays.asList(new ServerAnswer(0, ""), new ServerAnswer(500, FakeHost.TAKEN.text), new ServerAnswer(503, "{\"retry_after\":5}"), new ServerAnswer(502, "<html>"),
            new ServerAnswer(200, "<html>sign in</html>"), new ServerAnswer(200, "[]"), new ServerAnswer(400, FakeHost.TAKEN.text), new ServerAnswer(302, ""), new ServerAnswer(413, FakeHost.TAKEN.text));
        ImpatientExecutor executor = new ImpatientExecutor();
        stopAfter(10, uploaderOf(executor, answers, "r1", "r2"), executor);
        Assert.assertEquals(Arrays.asList(30L, 60L, 120L, 240L, 480L, 960L, 1920L, 3600L, 3600L), executor.waits.subList(0, 9));
        Assert.assertEquals("the other recording waits too, and each has its turn", Arrays.asList("r1", "r2", "r1", "r2", "r1", "r2", "r1", "r2", "r1", "r2"), sentValues("rid"));
    }

    /**
     * Recordings that something before the server does not let through, such as a firewall, let the others go first. Once the
     * server answers for another one they wait on their own, as after an answer that puts them off
     */
    @Test
    public void blockedRecordings_doNotHoldTheOthers() throws Exception {
        ServerAnswer page = new ServerAnswer(403, "<html>");
        ImpatientExecutor executor = new ImpatientExecutor();
        SessionReplayUploader uploader = uploaderOf(executor, Arrays.asList(page, page), "r1", "r2", "r3");
        ReplayHarness.waitUntil("the blocked ones wait", () -> executor.waits.size() >= 3);
        stopAfter(3, uploader, executor);
        Assert.assertEquals(Arrays.asList("r1", "r2", "r3"), sentValues("rid"));
        Assert.assertEquals(Arrays.asList(30L, 60L, 60L), executor.waits.subList(0, 3));
    }

    /** An answer that takes a chunk or puts off its recording ends the longer waits, whoever puts it off, and no other answer does */
    @Test
    public void anAnswerThatTakesOrPutsOff_endsTheLongerWaits() throws Exception {
        ServerAnswer none = new ServerAnswer(0, "");
        for (int status : new int[] { 200, 400, 403, 409, 413, 429, 500 }) {
            for (String text : new String[] { FakeHost.TAKEN.text, "<html>" }) {
                boolean ends = status == 409 || status == 429 || status == 200 && text.equals(FakeHost.TAKEN.text);
                ImpatientExecutor executor = new ImpatientExecutor();
                List<String> order = ends ? Arrays.asList("r1", "r2", "r1", "r2", "r2") : Arrays.asList("r1", "r2", "r1", "r2", "r1", "r2");
                stopAfter(order.size(), uploaderOf(executor, Arrays.asList(none, none, new ServerAnswer(status, text), none), "r1", "r2"), executor);
                Assert.assertEquals(status + " " + text, Arrays.asList(30L, 60L, ends ? 30L : 120L), executor.waits.subList(0, 3));
                Assert.assertEquals(status + " " + text, order, sentValues("rid"));
            }
        }
    }

    /** A recording waits a minute when the server puts it off without a time, as its general limit does, and the others are sent */
    @Test
    public void putOffWithoutATime_waitsAMinute() throws Exception {
        ImpatientExecutor executor = new ImpatientExecutor();
        SessionReplayUploader uploader = uploaderOf(executor, Collections.singletonList(new ServerAnswer(429, "Too many requests")), "r1", "r2");
        ReplayHarness.waitUntil("the wait begins", () -> !executor.waits.isEmpty());
        stopAfter(2, uploader, executor);
        Assert.assertEquals(Arrays.asList("r1", "r2"), sentValues("rid"));
        Assert.assertEquals(60L, (long) executor.waits.get(0));
    }

    /** A recording that is put off again waits twice as long as the last time, until a chunk of it arrives */
    @Test
    public void putOffAgain_waitsTwiceAsLong() throws Exception {
        ServerAnswer later = new ServerAnswer(409, "{\"result\":\"User not known yet\",\"retry_after\":1}");
        ImpatientExecutor executor = new ImpatientExecutor(true);
        SessionReplayUploader uploader = uploaderOf(executor, Arrays.asList(later, FakeHost.TAKEN, later, FakeHost.TAKEN, later), "r1", "r2", "r1");
        ReplayHarness.waitUntil("the second wait is over", () -> host.sentCount() >= 4);
        stopAfter(6, uploader, executor);
        Assert.assertEquals(Arrays.asList("r1", "r2", "r1", "r1", "r1", "r1"), sentValues("rid"));
        Assert.assertEquals("the second of three waits is the longest one", 2, executor.longestWait());
    }

    /** What the SDK offers the library, of an SDK that sends to a server */
    @NonNull private static SessionReplayHost hostOf(@NonNull Countly countly, @NonNull MockWebServer server) {
        AtomicReference<SessionReplayHost> started = new AtomicReference<>();
        SessionReplayHooks hooks = (SessionReplayHooks) Proxy.newProxyInstance(SessionReplayHooks.class.getClassLoader(), new Class<?>[] { SessionReplayHooks.class }, (proxy, method, arguments) -> {
            if ("onStart".equals(method.getName())) {
                started.set((SessionReplayHost) arguments[0]);
            }
            return method.getReturnType() == boolean.class ? false : null;
        });
        countly.init(new CountlyConfig(InstrumentationRegistry.getInstrumentation().getTargetContext(), "appkey", "http://127.0.0.1:" + server.getPort()).setDeviceId("1234")
            .enableManualSessionControl().setSessionReplayHooks(hooks));
        return started.get();
    }

    /**
     * Has the SDK send the chunks of two recordings to a server, which answers the first one as given and takes the others.
     *
     * @return what waits when the second recording comes to the server and for how many seconds nothing was sent before it, then
     * what still waits at the end and the longest wait there was, in seconds
     */
    @NonNull private String afterAnswer(@NonNull MockResponse answer) throws Exception {
        long now = System.currentTimeMillis();
        Assert.assertTrue(queue.isDirectory() || queue.mkdirs());
        writeChunkFile("r1", now - 2000);
        writeChunkFile("r2", now - 1000);
        ImpatientExecutor executor = new ImpatientExecutor();
        AtomicReference<String> atTheSecond = new AtomicReference<>();
        Countly countly = Countly.instance("session_replay_uploader_tests");
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @NonNull @Override public MockResponse dispatch(@NonNull RecordedRequest request) {
                    String form = request.getBody().readUtf8();
                    if (form.contains("\r\n\r\nr1\r\n")) {
                        return answer;
                    }
                    if (form.contains("\r\n\r\nr2\r\n")) {
                        atTheSecond.compareAndSet(null, waitingChunks() + " after " + executor.waits);
                    }
                    return new MockResponse().setBody(FakeHost.TAKEN.text);
                }
            });
            SessionReplayUploader uploader = new SessionReplayUploader(queue, hostOf(countly, server), executor, 0);
            ReplayHarness.waitUntil("the second recording arrived", () -> atTheSecond.get() != null && !waitingChunks().contains("r2"));
            ReplayHarness.waitUntil("the first one is gone or waits on its own", () -> waitingChunks().equals("[]") || executor.longestWait() > SessionReplayUploader.RETRY_NO_ANSWER_SECONDS);
            uploader.stop(false);
            Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            return atTheSecond.get() + ", then " + waitingChunks() + " for " + executor.longestWait();
        } finally {
            countly.halt();
            TestFiles.deleteRecursively(queue);
        }
    }

    /** The recordings of the chunks that wait, by the names of their files */
    @NonNull private String waitingChunks() {
        List<String> names = new ArrayList<>();
        for (String name : new String[] { "r1", "r2" }) {
            if (new File(queue, name + ".srjob").exists()) {
                names.add(name);
            }
        }
        return names.toString();
    }

    /**
     * A chunk goes only once the server says it is done with it. With 409 and 429 its recording waits on its own, a minute
     * when no time comes with it. After anything else nothing is sent for half a minute, and then the other recording goes first
     */
    @Test
    public void anAnswerOfARealServer_saysWhatWaitsAndForHowLong() throws Exception {
        String taken = "[r2] after [], then [] for 0";
        String waits = "[r1, r2] after [30], then [r1] for 60";
        Object[][] answers = {
            { 200, "{\"result\":\"Success\"}", taken }, { 200, "{\"result\":\"Success\",\"info\":\"Recording ignored: the study is paused\"}", taken }, { 201, "{\"result\":\"Success\"}", taken },
            { 409, "{\"result\":\"User not known yet\",\"retry_after\":120}", "[r1, r2] after [], then [r1] for 120" }, { 409, "{\"result\":\"User not known yet\"}", "[r1, r2] after [], then [r1] for 60" },
            { 429, "{\"retry_after\":300}", "[r1, r2] after [], then [r1] for 300" }, { 429, "<html>Too many requests</html>", "[r1, r2] after [], then [r1] for 60" },
            { 200, "<html>Sign in</html>", waits }, { 200, "{}", waits }, { 200, "", waits },
            { 400, "{\"result\":\"App does not exist\"}", waits }, { 400, "<html>", waits }, { 403, "{\"result\":\"no\"}", waits }, { 403, "<html>", waits },
            { 413, "{\"result\":\"too large\"}", waits }, { 413, "<html>", waits }, { 500, "{\"result\":\"error\"}", waits }, { 503, "{\"retry_after\":5}", waits } };
        for (Object[] answer : answers) {
            Assert.assertEquals(answer[0] + " " + answer[1], answer[2], afterAnswer(new MockResponse().setResponseCode((Integer) answer[0]).setBody((String) answer[1])));
        }
        Assert.assertEquals("no answer", waits, afterAnswer(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)));
    }

    /** Adds a chunk of this size, and tells which chunks wait then, by the names of their files */
    @NonNull private String waitingAfter(@NonNull SessionReplayUploader uploader, @NonNull ScheduledExecutorService executor, int sequence, long bytes) throws Exception {
        uploader.addChunk(new byte[(int) bytes], RECORDED, "r1", "s1", sequence, false, 10L, 20L, "{}");
        executor.submit(() -> { }).get(30, TimeUnit.SECONDS);
        List<Integer> sequences = new ArrayList<>();
        for (File file : queue.listFiles()) {
            sequences.add(Integer.parseInt(file.getName().replaceAll(".*-|\\.srjob", "")));
        }
        Collections.sort(sequences);
        return sequences.toString();
    }

    /** The oldest chunks go once those that wait are together larger than 20 MB, also those of an earlier run, and the newest one never does */
    @Test
    public void moreThanMayWaitInBytes_pushesOutTheOldest() throws Exception {
        long quarter = SessionReplayUploader.MAX_BYTES / 4;
        host.status = 500;
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        for (int sequence = 0; sequence < 3; sequence++) {
            waitingAfter(uploader, executor, sequence, quarter);
        }
        Assert.assertEquals("exactly 20 MB", "[0, 1, 2, 3]", waitingAfter(uploader, executor, 3, quarter));
        Assert.assertEquals("one byte more, while nothing is sent for half a minute", "[1, 2, 3, 4]", waitingAfter(uploader, executor, 4, 1));
        uploader.stop(false);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

        ScheduledExecutorService nextExecutor = SessionReplayUploader.newExecutor();
        SessionReplayUploader next = new SessionReplayUploader(queue, host, nextExecutor, 0);
        Assert.assertEquals("after a restart", "[2, 3, 4, 5]", waitingAfter(next, nextExecutor, 5, quarter));
        Assert.assertEquals("larger on its own", "[6]", waitingAfter(next, nextExecutor, 6, SessionReplayUploader.MAX_BYTES + 1));
        next.stop(true);
    }

    /** The oldest chunk goes once more than 400 wait, also while nothing is sent for a while */
    @Test
    public void moreThanMayWait_pushesOutTheOldest() throws Exception {
        host.status = 500;
        ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
        for (int sequence = 0; sequence < 399; sequence++) {
            addChunk(uploader, sequence);
        }
        String waiting = waitingAfter(uploader, executor, 399, 3);
        Assert.assertTrue(waiting, waiting.startsWith("[0, 1, ") && waiting.endsWith(", 398, 399]"));
        waiting = waitingAfter(uploader, executor, 400, 3);
        Assert.assertTrue(waiting, waiting.startsWith("[1, 2, ") && waiting.endsWith(", 399, 400]"));
        Assert.assertEquals(400, TestFiles.chunkCount(queue));
        Assert.assertEquals("one was tried", 1, host.sentCount());
        uploader.stop(true);
    }

    /** A chunk that waited for more than a week is dropped, a younger one is sent */
    @Test
    public void oldChunk_isDropped() throws Exception {
        long now = System.currentTimeMillis();
        Assert.assertTrue(queue.mkdirs());
        writeChunkFile("old", now - SessionReplayUploader.MAX_AGE_MS - 60_000);
        writeChunkFile("young", now - SessionReplayUploader.MAX_AGE_MS + 60_000);

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        Assert.assertTrue("the younger chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
        uploader.stop(false);

        Assert.assertEquals(Arrays.asList("young"), sentValues("rid"));
        Assert.assertFalse(new File(queue, "old.srjob").exists());
    }

    /** Leaves the file of a chunk made at the given time */
    private void writeChunkFile(String recordingId, long created) throws Exception {
        JSONObject header = new JSONObject().put("rid", recordingId).put("stream", "s1").put("seq", 0).put("meta", "{}").put("created", created)
            .put("device_id", "device-recorded").put("device_id_type", "OPEN_UDID");
        Assert.assertTrue(SessionReplayChunkFiles.write(new File(queue, recordingId + ".srjob"), header, new byte[] { 1, 2, 3 }));
    }
}
