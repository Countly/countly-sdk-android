package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Has the SDK send recording chunks to the server one by one, in the order they were made. A chunk waits in a file until
 * it is sent, so chunks that were not sent before the app closed are sent by the next start. A recording the server puts
 * off waits on its own, for longer each time, while the others go on. While the server does not answer nothing is sent,
 * also for longer each time.
 */
final class SessionReplayUploader {
    static final String ENDPOINT_CHUNK = "/i/session-replays/chunk";
    static final int MAX_JOBS = 400;
    static final long RETRY_NOT_READY_SECONDS = 10;
    static final long RETRY_NO_ANSWER_SECONDS = 30;
    static final long RETRY_PUT_OFF_SECONDS = 60;
    static final long RETRY_MAX_SECONDS = 3600;
    static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;

    private static final String JOB_FILE_EXTENSION = ".srjob";

    private final File directory;
    private final SessionReplayHost host;
    private final ScheduledExecutorService executor;
    private final List<Job> jobs = new ArrayList<>();
    // until when each recording the server put off waits, by its ID
    private final Map<String, Long> putOffUntilMs = new HashMap<>();
    // how many seconds the last wait of each of them was, until a chunk of it arrives
    private final Map<String, Long> lastPutOffSeconds = new HashMap<>();
    // the recordings the server refused in this run, for chunks of them that come later
    private final Set<String> refused = new HashSet<>();
    // how long the last wait for the server was, 0 since it answered
    private long noAnswerSeconds;
    // the recordings that got no answer the last time, which go after the others
    private final Set<String> unanswered = new HashSet<>();
    // the device IDs merged into another one in this run, for chunks recorded before the merge that come after it
    private final Map<String, DeviceIdentity> mergedInto = new HashMap<>();
    private final long notReadyDelayMs;
    // nothing is sent before this time, so that the settings of this run can still drop a chunk that shows more than they allow
    private final long notBeforeMs;
    private boolean isSending;
    private int generation;
    // set at once by stop(), from any thread, so that the work already queued sends nothing more
    private final AtomicBoolean isStopped = new AtomicBoolean(false);
    // set at once by a stop that removes the chunks, so that a chunk still queued is not stored either
    private final AtomicBoolean isRemoving = new AtomicBoolean(false);
    private final AtomicReference<ScheduledFuture<?>> pendingRetry = new AtomicReference<>();

    /** What an answer means for the chunk that was sent */
    enum Outcome {
        /** The server has the chunk */
        DELIVERED,
        /** The recording of the chunk waits, the others go on */
        PUT_OFF,
        /** The recording is dropped, with every chunk of it */
        REFUSED,
        /** The server did not answer: nothing is sent for a while */
        NO_ANSWER
    }

    /** A chunk that waits to be sent; the chunk itself stays in its file */
    private static final class Job {
        String recordingId;
        String stream;
        int sequence;
        boolean isFinal;
        long chunkStart;
        long chunkEnd;
        String meta;
        // the device ID of the user who was recorded, null while it was a temporary one
        DeviceIdentity deviceId;
        // the app it was recorded for and what was hidden in it, or null when that is not known
        JSONObject owner;
        long created;
        File file;
    }

    SessionReplayUploader(@NonNull File directory, @NonNull SessionReplayHost host) {
        this(directory, host, newExecutor());
    }

    SessionReplayUploader(@NonNull File directory, @NonNull SessionReplayHost host, @NonNull ScheduledExecutorService executor) {
        this(directory, host, executor, RETRY_NOT_READY_SECONDS * 1000);
    }

    /**
     * An uploader that waits the given time before its first send and between the tries of a send that can not go yet.
     *
     * @param notReadyDelayMs how long to wait, in milliseconds
     */
    SessionReplayUploader(@NonNull File directory, @NonNull SessionReplayHost host, @NonNull ScheduledExecutorService executor, long notReadyDelayMs) {
        this.directory = directory;
        this.host = host;
        this.executor = executor;
        this.notReadyDelayMs = notReadyDelayMs;
        this.notBeforeMs = System.currentTimeMillis() + notReadyDelayMs;
        execute(new Runnable() {
            @Override public void run() {
                restoreJobs();
                sendNext();
            }
        });
    }

    /**
     * The thread chunks are sent on: a send waiting to be retried does not outlive a stop.
     *
     * @return the executor
     */
    @NonNull static ScheduledExecutorService newExecutor() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /** Whether an answer is one of the server itself, and not of a proxy or a login page before it or of a server that is down */
    private static boolean isOfTheServer(int status, @Nullable JSONObject reply) {
        return status < 500 && reply != null && reply.has("result");
    }

    /**
     * What an answer means for the chunk that was sent.
     *
     * @param status the HTTP status, 0 when no answer came
     * @param reply the JSON object the server answered with, or null when there is none
     * @return what it means
     */
    @NonNull static Outcome outcomeOf(int status, @Nullable JSONObject reply) {
        if (status == 409 || status == 429) {
            return Outcome.PUT_OFF;
        }
        if (status == 413) {
            // a chunk that is too large for the server, or for a proxy before it, will be too large again
            return Outcome.REFUSED;
        }
        if (!isOfTheServer(status, reply)) {
            return Outcome.NO_ANSWER;
        }
        if (status >= 400) {
            return Outcome.REFUSED;
        }
        return status >= 200 && status < 300 ? Outcome.DELIVERED : Outcome.NO_ANSWER;
    }

    /**
     * How long a recording waits that the server put off.
     *
     * @param reply the JSON object the server answered with, or null when there is none
     * @param lastSeconds how long its last wait was, 0 when this is the first one
     * @return the time the server asked for, or twice the last one when that is longer, in seconds
     */
    static long putOffSeconds(@Nullable JSONObject reply, long lastSeconds) {
        double retryAfter = reply != null ? reply.optDouble("retry_after", 0) : 0;
        long asked = retryAfter > 0 ? Math.max(1, Math.round(retryAfter)) : RETRY_PUT_OFF_SECONDS;
        return Math.min(RETRY_MAX_SECONDS, Math.max(asked, 2 * lastSeconds));
    }

    /**
     * Queues one chunk.
     *
     * @param chunk the gzip compressed chunk
     * @param deviceId the device ID of the user who was recorded, null while it is temporary; the chunk is sent under it
     * @param meta the fields of the recording, the same for each of its chunks
     */
    void addChunk(@NonNull byte[] chunk, @Nullable DeviceIdentity deviceId, @NonNull String recordingId, @NonNull String stream, int sequence, boolean isFinal, long chunkStart, long chunkEnd, @NonNull String meta) {
        addChunk(chunk, deviceId, recordingId, stream, sequence, isFinal, chunkStart, chunkEnd, meta, null);
    }

    /**
     * Queues one chunk, as {@link #addChunk(byte[], DeviceIdentity, String, String, int, boolean, long, long, String)}.
     *
     * @param owner the "app_key" it was recorded for, and what was hidden in it as "privacy"
     */
    void addChunk(@NonNull final byte[] chunk, @Nullable DeviceIdentity deviceId, @NonNull String recordingId, @NonNull String stream, int sequence, boolean isFinal, long chunkStart, long chunkEnd, @NonNull String meta, @Nullable JSONObject owner) {
        if (chunk.length == 0) {
            return;
        }

        final Job job = new Job();
        job.recordingId = recordingId;
        job.stream = stream;
        job.sequence = sequence;
        job.isFinal = isFinal;
        job.chunkStart = chunkStart;
        job.chunkEnd = chunkEnd;
        job.meta = meta;
        job.owner = owner;
        job.created = System.currentTimeMillis();
        // the chunk belongs to the user who was recorded, also when the device ID changes before it is sent
        job.deviceId = deviceId;

        execute(new Runnable() {
            @Override public void run() {
                if (isRemoving.get() || refused.contains(job.recordingId)) {
                    return;
                }
                job.deviceId = currentIdOf(job.deviceId);
                while (jobs.size() >= MAX_JOBS) {
                    // the oldest waiting chunk makes room, unless it is the one being sent
                    int oldest = isSending ? 1 : 0;
                    if (oldest >= jobs.size()) {
                        break;
                    }
                    host.log().w("[SessionReplayUploader] too many recording chunks are waiting, the oldest one is dropped");
                    forgetJob(oldest);
                }

                if (!persistJob(job, chunk)) {
                    host.log().w("[SessionReplayUploader] a recording chunk could not be stored and is dropped, sequence: [" + job.sequence + "]");
                    return;
                }
                jobs.add(job);
                sendNext();
            }
        });
    }

    /**
     * The server merges a user into another one: the chunks waiting under the first device ID are sent under the second.
     *
     * @param oldDeviceId the device ID before the merge
     * @param newDeviceId the device ID the user goes on with
     */
    void mergeDeviceId(@NonNull final String oldDeviceId, @NonNull final DeviceIdentity newDeviceId) {
        execute(new Runnable() {
            @Override public void run() {
                for (Map.Entry<String, DeviceIdentity> merged : mergedInto.entrySet()) {
                    if (merged.getValue().id.equals(oldDeviceId)) {
                        merged.setValue(newDeviceId);
                    }
                }
                mergedInto.put(oldDeviceId, newDeviceId);
                mergedInto.remove(newDeviceId.id);

                for (Job job : jobs) {
                    if (job.deviceId != null && job.deviceId.id.equals(oldDeviceId)) {
                        job.deviceId = newDeviceId;
                        rewriteHeader(job);
                    }
                }
            }
        });
    }

    /**
     * Drops the waiting chunks of this app in which less is hidden than the settings ask for now.
     *
     * @param settings the settings
     */
    void keepMaskedAs(@NonNull final SessionReplaySettings settings) {
        execute(new Runnable() {
            @Override public void run() {
                for (int index = jobs.size() - 1; index >= 0; index--) {
                    Job job = jobs.get(index);
                    JSONObject privacy = job.owner != null ? job.owner.optJSONObject("privacy") : null;
                    if (privacy != null && isOfThisApp(job) && !settings.hidesNoMoreThan(privacy)) {
                        host.log().d("[SessionReplayUploader] more is hidden than when a recording chunk was made, it is dropped, sequence: [" + job.sequence + "]");
                        forgetJob(index);
                    }
                }
            }
        });
    }

    /** Whether a chunk was recorded for the app the SDK sends to now. One of another app waits for that one. */
    private boolean isOfThisApp(@NonNull Job job) {
        String appKey = job.owner != null ? job.owner.optString("app_key") : "";
        return appKey.isEmpty() || appKey.equals(host.appKey());
    }

    /** The device ID the user of the given one goes on with after the merges of this run */
    @Nullable private DeviceIdentity currentIdOf(@Nullable DeviceIdentity deviceId) {
        DeviceIdentity merged = deviceId != null ? mergedInto.get(deviceId.id) : null;
        return merged != null ? merged : deviceId;
    }

    /**
     * Stops sending and takes no more chunks. One that is being sent still arrives.
     *
     * @param removeChunks true to delete the chunks that wait, also from disk; false to leave them on disk for the
     * uploader of the next start
     */
    void stop(final boolean removeChunks) {
        isStopped.set(true);
        if (removeChunks) {
            isRemoving.set(true);
        }
        cancelRetry(pendingRetry.getAndSet(null));
        execute(new Runnable() {
            @Override public void run() {
                generation++;
                isSending = false;
                if (removeChunks) {
                    while (!jobs.isEmpty()) {
                        forgetJob(0);
                    }
                } else {
                    jobs.clear();
                }
            }
        });
        try {
            executor.shutdown();
        } catch (RuntimeException ignored) {
            // already shut down
        }
    }

    /** Runs work on the upload thread, unless the uploader was shut down */
    private void execute(@NonNull Runnable work) {
        try {
            executor.execute(work);
        } catch (RuntimeException ignored) {
            // the uploader was shut down
        }
    }

    // Storage

    /**
     * Deletes the files of the chunks that wait at once, also while the thread of the uploader still waits for an answer, so
     * that the next start does not find them. For a background thread, with a stop that removes the chunks.
     */
    void deleteFiles() {
        File[] files = directory.listFiles();
        for (File file : files != null ? files : new File[0]) {
            if (file.getName().endsWith(JOB_FILE_EXTENSION)) {
                SessionReplayChunkFiles.delete(file);
            }
        }
    }

    /** Reads the chunks waiting on disk from an earlier run, oldest first */
    private void restoreJobs() {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            return;
        }
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }

        for (File file : files) {
            if (!file.getName().endsWith(JOB_FILE_EXTENSION)) {
                continue;
            }
            Job job = readJob(file);
            if (job == null) {
                SessionReplayChunkFiles.delete(file);
                continue;
            }
            jobs.add(job);
        }

        Collections.sort(jobs, (first, second) -> {
            if (first.created != second.created) {
                return first.created < second.created ? -1 : 1;
            }
            return first.sequence - second.sequence;
        });

        if (!jobs.isEmpty()) {
            host.log().d("[SessionReplayUploader] recording chunks kept from an earlier run will be sent, count: [" + jobs.size() + "]");
        }
    }

    /** Writes a chunk and what it is sent with to disk, whole or not at all */
    private boolean persistJob(@NonNull Job job, @NonNull byte[] chunk) {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            return false;
        }
        File file = new File(directory, job.created + "-" + job.recordingId + "-" + job.sequence + JOB_FILE_EXTENSION);
        try {
            if (!SessionReplayChunkFiles.write(file, headerOf(job), chunk)) {
                return false;
            }
        } catch (JSONException e) {
            return false;
        }
        job.file = file;
        return true;
    }

    /** Stores again what a waiting chunk is sent with, after it changed */
    private static void rewriteHeader(@NonNull Job job) {
        byte[] chunk = SessionReplayChunkFiles.readChunk(job.file);
        if (chunk.length == 0) {
            return;
        }
        try {
            SessionReplayChunkFiles.write(job.file, headerOf(job), chunk);
        } catch (JSONException ignored) {
            // the file keeps what it had
        }
    }

    /** What a waiting chunk is sent with, as it is stored before the chunk */
    @NonNull private static JSONObject headerOf(@NonNull Job job) throws JSONException {
        JSONObject header = new JSONObject();
        header.put("rid", job.recordingId);
        header.put("stream", job.stream);
        header.put("seq", job.sequence);
        header.put("final", job.isFinal);
        header.put("ct0", job.chunkStart);
        header.put("ct1", job.chunkEnd);
        header.put("meta", job.meta);
        header.put("created", job.created);
        if (job.deviceId != null) {
            header.put("device_id", job.deviceId.id);
            header.put("device_id_type", job.deviceId.type.name());
        }
        if (job.owner != null) {
            header.put("owner", job.owner);
        }
        return header;
    }

    /** Reads what a waiting chunk is sent with, or null when its file is broken */
    @Nullable private static Job readJob(@NonNull File file) {
        JSONObject header = SessionReplayChunkFiles.readHeader(file);
        if (header == null) {
            return null;
        }
        try {
            Job job = new Job();
            job.recordingId = header.getString("rid");
            job.stream = header.getString("stream");
            job.sequence = header.getInt("seq");
            job.isFinal = header.optBoolean("final", false);
            job.chunkStart = header.optLong("ct0", 0);
            job.chunkEnd = header.optLong("ct1", 0);
            job.meta = header.getString("meta");
            job.created = header.getLong("created");
            job.deviceId = header.has("device_id") ? new DeviceIdentity(header.getString("device_id"), DeviceIdType.valueOf(header.getString("device_id_type"))) : null;
            job.owner = header.optJSONObject("owner");
            job.file = file;
            return job;
        } catch (JSONException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Drops a waiting chunk and its file */
    private void forgetJob(int index) {
        if (index >= jobs.size()) {
            return;
        }
        SessionReplayChunkFiles.delete(jobs.get(index).file);
        jobs.remove(index);
    }

    /** Drops every waiting chunk of a recording */
    private void forgetRecording(@NonNull String recordingId) {
        for (int index = jobs.size() - 1; index >= 0; index--) {
            if (jobs.get(index).recordingId.equals(recordingId)) {
                forgetJob(index);
            }
        }
        putOffUntilMs.remove(recordingId);
        lastPutOffSeconds.remove(recordingId);
    }

    /** Drops the chunks that waited for too long */
    private void forgetOldJobs() {
        long oldest = System.currentTimeMillis() - MAX_AGE_MS;
        for (int index = jobs.size() - 1; index >= 0; index--) {
            if (jobs.get(index).created < oldest) {
                host.log().w("[SessionReplayUploader] a recording chunk waited for too long and is dropped, sequence: [" + jobs.get(index).sequence + "]");
                forgetJob(index);
            }
        }
    }

    // Sending

    /**
     * Cancels a send waiting to be retried, so that it does not keep the thread of the uploader alive after a stop.
     *
     * @param retry the waiting send, or null when there is none
     */
    private static void cancelRetry(@Nullable ScheduledFuture<?> retry) {
        if (retry != null) {
            retry.cancel(false);
        }
    }

    /**
     * Goes on with the waiting chunks after the given time, instead of a send that waits already.
     *
     * @param delayMs how long to wait, in milliseconds
     */
    private void retryAfterMs(long delayMs) {
        final int scheduledGeneration = generation;
        try {
            ScheduledFuture<?> retry = executor.schedule(new Runnable() {
                @Override public void run() {
                    if (scheduledGeneration != generation) {
                        return;
                    }
                    isSending = false;
                    sendNext();
                }
            }, delayMs, TimeUnit.MILLISECONDS);
            cancelRetry(pendingRetry.getAndSet(retry));
            // a stop that came in between did not see this retry, so it is cancelled here
            if (isStopped.get()) {
                cancelRetry(pendingRetry.getAndSet(null));
            }
        } catch (RuntimeException ignored) {
            // the uploader was shut down
        }
    }

    /**
     * The first waiting chunk of this app whose recording the server did not put off, or null when every one waits. A
     * recording that got no answer goes after the others, as what stands before the server can hold back only that one.
     */
    @Nullable private Job nextJob() {
        long now = System.currentTimeMillis();
        for (Iterator<Long> until = putOffUntilMs.values().iterator(); until.hasNext(); ) {
            if (until.next() <= now) {
                until.remove();
            }
        }
        Job unansweredJob = null;
        for (Job job : jobs) {
            if (putOffUntilMs.containsKey(job.recordingId) || !isOfThisApp(job)) {
                continue;
            }
            if (!unanswered.contains(job.recordingId)) {
                return job;
            }
            if (unansweredJob == null) {
                unansweredJob = job;
            }
        }
        // each of them had its turn
        unanswered.clear();
        return unansweredJob;
    }

    /** Sends the first chunk that can go when the SDK is ready, and goes on with the next one */
    private void sendNext() {
        if (isStopped.get() || isSending) {
            return;
        }
        forgetOldJobs();
        if (jobs.isEmpty()) {
            return;
        }
        isSending = true;

        long untilReady = notBeforeMs - System.currentTimeMillis();
        if (untilReady > 0) {
            retryAfterMs(untilReady);
            return;
        }

        Job job = nextJob();
        if (job == null) {
            // a chunk of another recording that comes meanwhile is sent at once
            isSending = false;
            retryAfterMs(putOffUntilMs.isEmpty() ? Math.max(1, notReadyDelayMs) : Math.max(1, Collections.min(putOffUntilMs.values()) - System.currentTimeMillis()));
            return;
        }

        byte[] chunk = SessionReplayChunkFiles.readChunk(job.file);
        if (chunk.length == 0) {
            forgetJob(jobs.indexOf(job));
            isSending = false;
            sendNext();
            return;
        }

        ServerAnswer answer = send(job, chunk);
        if (answer == null) {
            // the SDK may send nothing now
            retryAfterMs(notReadyDelayMs);
            return;
        }
        if (onAnswer(job, chunk.length, answer)) {
            isSending = false;
            sendNext();
        }
    }

    /**
     * Acts on the answer to a chunk: forgets the chunk that arrived, puts off its recording or drops it, or waits for the
     * server. Each wait is at least twice as long as the one before it.
     *
     * @return true when the next chunk can be sent now
     */
    private boolean onAnswer(@NonNull Job job, int chunkBytes, @NonNull ServerAnswer answer) {
        JSONObject reply = jsonOf(answer);
        if (isOfTheServer(answer.status, reply)) {
            noAnswerSeconds = 0;
            // the server is there, so something holds back only the recordings that got no answer
            for (String recordingId : unanswered) {
                putOff(recordingId, null);
            }
            unanswered.clear();
        }

        switch (outcomeOf(answer.status, reply)) {
            case DELIVERED:
                host.log().d("[SessionReplayUploader] recording chunk sent, sequence: [" + job.sequence + "], bytes: [" + chunkBytes + "]");
                forgetJob(jobs.indexOf(job));
                lastPutOffSeconds.remove(job.recordingId);
                return true;
            case PUT_OFF:
                long delay = putOff(job.recordingId, reply);
                host.log().d("[SessionReplayUploader] the server puts the recording off, sequence: [" + job.sequence + "], statusCode: [" + answer.status + "], retryInSeconds: [" + delay + "]");
                return true;
            case REFUSED:
                String reason = reply != null ? reply.optString("error", reply.optString("result")) : "";
                host.log().w("[SessionReplayUploader] the server refused the recording, its chunks are dropped, statusCode: [" + answer.status + "], reason: [" + reason + "]");
                refused.add(job.recordingId);
                forgetRecording(job.recordingId);
                return true;
            default:
                unanswered.add(job.recordingId);
                noAnswerSeconds = noAnswerSeconds == 0 ? RETRY_NO_ANSWER_SECONDS : Math.min(RETRY_MAX_SECONDS, noAnswerSeconds * 2);
                host.log().d("[SessionReplayUploader] the server did not answer, statusCode: [" + answer.status + "], retryInSeconds: [" + noAnswerSeconds + "]");
                retryAfterMs(noAnswerSeconds * 1000);
                return false;
        }
    }

    /**
     * Lets a recording wait on its own while the others go on, for longer each time until a chunk of it arrives.
     *
     * @param reply the JSON object the server answered with, or null when there is none
     * @return how long it waits, in seconds
     */
    private long putOff(@NonNull String recordingId, @Nullable JSONObject reply) {
        Long lastSeconds = lastPutOffSeconds.get(recordingId);
        long seconds = putOffSeconds(reply, lastSeconds != null ? lastSeconds : 0);
        lastPutOffSeconds.put(recordingId, seconds);
        putOffUntilMs.put(recordingId, System.currentTimeMillis() + seconds * 1000);
        return seconds;
    }

    /**
     * Has the SDK send one chunk, and waits for the answer of the server.
     *
     * @return the answer, or null when the SDK may send nothing now
     */
    @Nullable private ServerAnswer send(@NonNull Job job, @NonNull byte[] chunk) {
        DeviceIdentity deviceId = job.deviceId != null ? job.deviceId : host.deviceId();
        if (deviceId == null) {
            return null;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("rid", job.recordingId);
        fields.put("stream", job.stream);
        fields.put("seq", String.valueOf(job.sequence));
        fields.put("final", job.isFinal ? "1" : "0");
        fields.put("ct0", String.valueOf(job.chunkStart));
        fields.put("ct1", String.valueOf(job.chunkEnd));
        fields.put("meta", job.meta);
        return host.sendFile(ENDPOINT_CHUNK, deviceId, fields, new RequestFile("chunk", "chunk.gz", "application/gzip", chunk));
    }

    /** The JSON the server answered with, or null when there is none */
    @Nullable private static JSONObject jsonOf(@NonNull ServerAnswer answer) {
        try {
            return new JSONObject(answer.text);
        } catch (JSONException e) {
            return null;
        }
    }
}
