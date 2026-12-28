package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.internal.DeviceIdentity;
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
        return SessionReplaySettings.resolve(new JSONObject(behaviorSettings), 0);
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
