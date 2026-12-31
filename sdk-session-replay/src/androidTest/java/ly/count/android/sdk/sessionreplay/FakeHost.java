package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.ModuleLog;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONObject;

/** A host for tests: what it answers is set by the test, and it keeps what Session Replay asked of it */
class FakeHost implements SessionReplayHost {
    /** An event Session Replay recorded through the host */
    static final class RecordedEvent {
        final String key;
        final Map<String, Object> segmentation;
        final long timestampMs;

        RecordedEvent(String key, Map<String, Object> segmentation, long timestampMs) {
            this.key = key;
            this.segmentation = segmentation;
            this.timestampMs = timestampMs;
        }
    }

    /** A request Session Replay sent through the host */
    static final class SentRequest {
        final String endpoint;
        final DeviceIdentity deviceId;
        final Map<String, String> fields;
        final RequestFile file;

        SentRequest(String endpoint, DeviceIdentity deviceId, Map<String, String> fields, RequestFile file) {
            this.endpoint = endpoint;
            this.deviceId = deviceId;
            this.fields = fields;
            this.file = file;
        }
    }

    final List<SentRequest> sentRequests = new ArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();
    final List<RecordedEvent> events = new ArrayList<>();
    /** How many events were recorded together each time, oldest first */
    final List<Integer> eventCounts = new ArrayList<>();
    final List<String> streams = new ArrayList<>();
    /** What a server answers that took a request */
    static final ServerAnswer TAKEN = new ServerAnswer(200, "{\"result\":\"Success\"}");

    // the answers to the next requests; after them each one is answered with the status and the reply
    final Queue<ServerAnswer> answers = new ConcurrentLinkedQueue<>();
    volatile int status = TAKEN.status;
    volatile String reply = TAKEN.text;
    // when set, only the chunks of this recording are answered as the test says, the others arrive
    @Nullable volatile String statusOnlyFor;
    volatile String deviceId = "device-now";
    volatile String appKey = "key";
    volatile boolean networking = true;
    volatile boolean consent = true;
    volatile boolean recordingAllowed = true;
    @Nullable volatile JSONObject settings;
    volatile long settingsTime;
    volatile String viewName = "";
    volatile CountDownLatch sent = new CountDownLatch(1);
    // when set, a send waits for it before it is answered
    @Nullable volatile CountDownLatch hold;
    final CountDownLatch started = new CountDownLatch(1);
    final File directory;

    FakeHost() {
        this(new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir(), "session_replay_host_" + System.nanoTime()));
    }

    FakeHost(@NonNull File directory) {
        this.directory = directory;
    }

    /**
     * A device ID that an app gave.
     *
     * @param id the device ID
     * @return it, with its type
     */
    @NonNull static DeviceIdentity given(@NonNull String id) {
        return new DeviceIdentity(id, DeviceIdType.DEVELOPER_SUPPLIED);
    }

    /**
     * How many chunks were sent so far.
     *
     * @return the count
     */
    int sentCount() {
        synchronized (sentRequests) {
            return sentRequests.size();
        }
    }

    /** Forgets the chunks that were sent so far */
    void forgetSent() {
        synchronized (sentRequests) {
            sentRequests.clear();
        }
    }

    /**
     * How many sends were started so far, answered or not.
     *
     * @return the count
     */
    int attemptCount() {
        return attempts.get();
    }

    /**
     * The events recorded so far with the given key.
     *
     * @param key the key to look for
     * @return the events, oldest first
     */
    List<RecordedEvent> eventsWithKey(@NonNull String key) {
        List<RecordedEvent> found = new ArrayList<>();
        synchronized (events) {
            for (RecordedEvent event : events) {
                if (event.key.equals(key)) {
                    found.add(event);
                }
            }
        }
        return found;
    }

    /**
     * The stream named last, null when recording stopped.
     *
     * @return the stream
     */
    @Nullable String currentStream() {
        synchronized (streams) {
            return streams.isEmpty() ? null : streams.get(streams.size() - 1);
        }
    }

    @NonNull @Override public Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Override public boolean isRecordingAllowed() {
        return recordingAllowed && consent;
    }

    @Nullable @Override public JSONObject behaviorSettings() {
        return settings;
    }

    @Override public long behaviorSettingsTime() {
        return settingsTime;
    }

    @NonNull @Override public String currentViewName() {
        return viewName;
    }

    @NonNull @Override public String namedScreen() {
        return viewName;
    }

    @Override public int namedScreenCount() {
        return viewName.isEmpty() ? 0 : 1;
    }

    @Override public void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs) {
        recordEvents(key, Collections.singletonList(segmentation), Collections.singletonList(timestampMs));
    }

    @Override public void recordEvents(@NonNull String key, @NonNull List<Map<String, Object>> segmentations, @NonNull List<Long> timestampsMs) {
        synchronized (events) {
            eventCounts.add(segmentations.size());
            for (int index = 0; index < segmentations.size(); index++) {
                events.add(new RecordedEvent(key, new HashMap<>(segmentations.get(index)), timestampsMs.get(index)));
            }
        }
    }

    @Override public void setRecordingStream(@Nullable String stream) {
        synchronized (streams) {
            streams.add(stream);
        }
    }

    @NonNull @Override public JSONObject recordingInfo() {
        return new JSONObject();
    }

    @Nullable @Override public String appKey() {
        return appKey;
    }

    @Nullable @Override public DeviceIdentity deviceId() {
        return deviceId != null ? given(deviceId) : null;
    }

    @Nullable @Override public ServerAnswer sendFile(@NonNull String endpoint, @NonNull DeviceIdentity id, @NonNull Map<String, String> fields, @NonNull RequestFile file) {
        if (!networking) {
            return null;
        }
        attempts.incrementAndGet();
        CountDownLatch waiting = hold;
        if (waiting != null) {
            started.countDown();
            try {
                waiting.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // the send goes on
            }
        }
        String only = statusOnlyFor;
        ServerAnswer next = only == null || only.equals(fields.get("rid")) ? answers.poll() : TAKEN;
        ServerAnswer answer = next != null ? next : new ServerAnswer(status, reply);
        synchronized (sentRequests) {
            sentRequests.add(new SentRequest(endpoint, id, fields, file));
        }
        // a test that waited for this send changes what the next one is answered
        sent.countDown();
        return answer;
    }

    @NonNull @Override public File storageDirectory() {
        return directory;
    }

    @NonNull @Override public ModuleLog log() {
        return new ModuleLog();
    }
}
