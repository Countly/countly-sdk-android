package ly.count.android.sdk.sessionreplay;

import android.os.Build;
import android.os.StrictMode;
import android.os.strictmode.UntaggedSocketViolation;
import android.os.strictmode.Violation;
import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.File;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** How the uploader sends, keeps and drops recording chunks */
@RunWith(AndroidJUnit4.class)
public class SessionReplayUploaderTests {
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
        uploader.addChunk(new byte[] { 1, 2, 3 }, "device-recorded", recordingId, "s1", sequence, false, 10L, 20L, "{}");
    }

    /** The values of a field in the URLs of the chunks that were sent, oldest first */
    private List<String> sentValues(String field) {
        List<String> values = new ArrayList<>();
        synchronized (host.sentUrls) {
            for (String url : host.sentUrls) {
                values.add(url.replaceAll(".*&" + field + "=([^&]*).*", "$1"));
            }
        }
        return values;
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
        return SessionReplaySettings.resolve(new JSONObject(behaviorSettings), false, 0);
    }

    /** Adds a chunk recorded for an app under settings */
    private static void addChunkOf(@NonNull SessionReplayUploader uploader, @NonNull String recordingId, @NonNull String appKey, @NonNull String behaviorSettings) throws Exception {
        JSONObject owner = new JSONObject().put("app_key", appKey).put("privacy", settings(behaviorSettings).privacy());
        uploader.addChunk(new byte[] { 1 }, "device", recordingId, "s1", 0, false, 10L, 20L, "{}", owner);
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

    /** A chunk is sent with the query string the SDK signed, which holds every field of the chunk */
    @Test
    public void send_usesTheQueryTheSdkSigned() throws Exception {
        host.querySuffix = "&checksum256=signed";
        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        addChunk(uploader, 0);
        Assert.assertTrue("the chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
        uploader.stop(true);

        synchronized (host.sentUrls) {
            String url = host.sentUrls.get(0);
            Assert.assertTrue(url, url.matches(".*\\?app_key=key&device_id=device-recorded&rid=r1&stream=s1&seq=0&final=0&ct0=10&ct1=20&t=\\d+&checksum256=signed"));
        }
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

    /** A chunk kept from an earlier run waits for this run's session_replay consent */
    @Test
    public void keptChunk_waitsForThisRunsConsent() throws Exception {
        leaveAChunkFromAnEarlierRun();
        host.consent = false;

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 100);
        try {
            Assert.assertFalse("nothing is sent without the consent", host.sent.await(1, TimeUnit.SECONDS));
            Assert.assertEquals(0, host.attemptCount());

            host.consent = true;
            Assert.assertTrue("the chunk is sent once the consent is given", host.sent.await(5, TimeUnit.SECONDS));
        } finally {
            uploader.stop(true);
        }
    }

    /** A chunk kept from an earlier run is not sent at once, so the consent request of this run reaches the server first */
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
            uploader.mergeDeviceId("device-recorded", "device-second");
            uploader.mergeDeviceId("device-second", "device-third");
            addChunk(uploader, 1);
            // the uploader works in order: with the second chunk stored, the merges are done
            long deadline = System.currentTimeMillis() + 5000;
            while (TestFiles.chunkCount(queue) < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            Assert.assertEquals("both chunks wait", 2, TestFiles.chunkCount(queue));

            host.networking = true;
            Assert.assertTrue("both chunks are sent", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(Arrays.asList("device-third", "device-third"), sentValues("device_id"));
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
        earlier.mergeDeviceId("device-recorded", "device-second");
        earlier.stop(false);
        Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        Assert.assertEquals(1, TestFiles.chunkCount(queue));

        SessionReplayUploader uploader = new SessionReplayUploader(queue, host, SessionReplayUploader.newExecutor(), 0);
        try {
            Assert.assertTrue("the chunk is sent", host.sent.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(Arrays.asList("device-second"), sentValues("device_id"));
            synchronized (host.sentUrls) {
                Assert.assertTrue(host.sentBodies.get(0).contains("\u0001\u0002\u0003"));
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
        JSONObject header = new JSONObject().put("rid", recordingId).put("stream", "s1").put("seq", 0).put("meta", "{}").put("created", created).put("device_id", "device-recorded");
        Assert.assertTrue(SessionReplayChunkFiles.write(new File(queue, recordingId + ".srjob"), header, new byte[] { 1, 2, 3 }));
    }

    /** Untagged socket violations StrictMode reported from the uploader's code */
    private static List<Violation> untaggedSocketsOfTheLibrary(List<Violation> violations) {
        List<Violation> found = new ArrayList<>();
        synchronized (violations) {
            for (Violation violation : violations) {
                if (!(violation instanceof UntaggedSocketViolation)) {
                    continue;
                }
                for (StackTraceElement frame : violation.getStackTrace()) {
                    String className = frame.getClassName();
                    if (className.equals(SessionReplayUploader.class.getName()) || className.startsWith(SessionReplayUploader.class.getName() + "$")) {
                        found.add(violation);
                        break;
                    }
                }
            }
        }
        return found;
    }

    /** A chunk is sent on a socket tagged as the SDK tags its own, so StrictMode's untagged socket check stays quiet */
    @Test
    public void send_tagsItsSocket() throws Exception {
        Assume.assumeTrue("StrictMode reports to a listener from Android 9", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        final List<Violation> violations = new ArrayList<>();
        StrictMode.VmPolicy before = StrictMode.getVmPolicy();
        MockWebServer server = new MockWebServer();
        // a pooled socket would be reused without a new connect, which hides an untagged one
        server.enqueue(new MockResponse().setResponseCode(200).addHeader("Connection", "close").setBody("{}"));
        server.enqueue(new MockResponse().setResponseCode(200).addHeader("Connection", "close").setBody("{}"));
        server.start();
        try {
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().detectUntaggedSockets().penaltyListener(Runnable::run, violation -> {
                synchronized (violations) {
                    violations.add(violation);
                }
            }).build());

            // control: a socket opened without a tag is reported
            try (Socket socket = new Socket(server.getHostName(), server.getPort())) {
                Assert.assertTrue(socket.isConnected());
            }
            long deadline = System.currentTimeMillis() + 5000;
            while (violations.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.yield();
            }
            Assert.assertFalse("the control socket is reported", violations.isEmpty());

            host.realConnections = true;
            host.serverUrl = server.url("/").toString().replaceAll("/$", "");
            ScheduledExecutorService executor = SessionReplayUploader.newExecutor();
            SessionReplayUploader uploader = new SessionReplayUploader(queue, host, executor, 0);
            addChunk(uploader, 0);
            Assert.assertNotNull("the chunk reached the server", server.takeRequest(5, TimeUnit.SECONDS));
            uploader.stop(false);
            Assert.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

            Assert.assertEquals("no untagged socket of the uploader", 0, untaggedSocketsOfTheLibrary(violations).size());
        } finally {
            StrictMode.setVmPolicy(before);
            server.shutdown();
        }
    }
}
