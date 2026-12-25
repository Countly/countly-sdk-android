package ly.count.android.sdk.sessionreplay;

import android.net.TrafficStats;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Sends recording chunks to the server one by one, in the order they were made. A chunk waits in a file until it is
 * sent, so chunks that were not sent before the app closed are sent by the next start. A recording the server puts off
 * waits on its own, while the others go on.
 */
final class SessionReplayUploader {
    static final String ENDPOINT_CHUNK = "/v2/session-replays/chunk";
    static final int MAX_JOBS = 400;
    static final long RETRY_NOT_READY_SECONDS = 10;
    static final long RETRY_NETWORK_ERROR_SECONDS = 30;
    static final long RETRY_DEFAULT_SECONDS = 60;
    static final long RETRY_MAX_SECONDS = 3600;
    static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;

    private static final String JOB_FILE_EXTENSION = ".srjob";
    private static final int MAX_REPLY_BYTES = 65_536;
    private static final String UTF_8 = "UTF-8";
    private static final String CRLF = "\r\n";

    private final File directory;
    private final SessionReplayHost host;
    private final ScheduledExecutorService executor;
    private final List<Job> jobs = new ArrayList<>();
    // until when each recording the server put off waits, by its ID
    private final Map<String, Long> putOffUntilMs = new HashMap<>();
    // the device IDs merged into another one in this run, for chunks recorded before the merge that come after it
    private final Map<String, String> mergedInto = new HashMap<>();
    private final long notReadyDelayMs;
    // nothing is sent before this time, so that the consent of this run reaches the server before a chunk does
    private final long notBeforeMs;
    private boolean isSending;
    private int generation;
    // set at once by stop(), from any thread, so that the work already queued sends nothing more
    private final AtomicBoolean isStopped = new AtomicBoolean(false);
    // set at once by a stop that removes the chunks, so that a chunk still queued is not stored either
    private final AtomicBoolean isRemoving = new AtomicBoolean(false);
    private final AtomicReference<ScheduledFuture<?>> pendingRetry = new AtomicReference<>();
    // the connection of the chunk that is being sent, and how many times sending was cancelled, read by the thread that cancels
    private final AtomicReference<HttpURLConnection> sending = new AtomicReference<>();
    private final AtomicInteger cancelCount = new AtomicInteger();

    /** A chunk that waits to be sent; the chunk itself stays in its file */
    private static final class Job {
        String recordingId;
        String stream;
        int sequence;
        boolean isFinal;
        long chunkStart;
        long chunkEnd;
        String meta;
        String deviceId;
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

    /**
     * How long to wait before a chunk is sent again.
     *
     * @return 0 when the chunk arrived, a number of seconds to wait, or -1 when the server refused the recording
     */
    static long retryDelaySeconds(int status, @Nullable JSONObject reply) {
        if (status >= 200 && status < 300) {
            return 0;
        }
        if (status == 0) {
            return RETRY_NETWORK_ERROR_SECONDS;
        }

        double retryAfter = reply != null ? reply.optDouble("retry_after", Double.NaN) : Double.NaN;
        boolean hasRetryAfter = !Double.isNaN(retryAfter);
        if (status == 429 || status >= 500 || (status == 409 && hasRetryAfter)) {
            double delay = hasRetryAfter && retryAfter > 0 ? retryAfter : RETRY_DEFAULT_SECONDS;
            return Math.max(1, Math.min(RETRY_MAX_SECONDS, Math.round(delay)));
        }
        return -1;
    }

    /**
     * Queues one chunk.
     *
     * @param chunk the gzip compressed chunk
     * @param deviceId the device ID of the user who was recorded, null while it is temporary; the chunk is sent under it
     * @param meta the fields of the recording, the same for each of its chunks
     */
    void addChunk(@NonNull byte[] chunk, @Nullable String deviceId, @NonNull String recordingId, @NonNull String stream, int sequence, boolean isFinal, long chunkStart, long chunkEnd, @NonNull String meta) {
        addChunk(chunk, deviceId, recordingId, stream, sequence, isFinal, chunkStart, chunkEnd, meta, null);
    }

    /**
     * Queues one chunk, as {@link #addChunk(byte[], String, String, String, int, boolean, long, long, String)}.
     *
     * @param owner the "app_key" it was recorded for, and what was hidden in it as "privacy"
     */
    void addChunk(@NonNull final byte[] chunk, @Nullable String deviceId, @NonNull String recordingId, @NonNull String stream, int sequence, boolean isFinal, long chunkStart, long chunkEnd, @NonNull String meta, @Nullable JSONObject owner) {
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
        job.deviceId = deviceId != null && !deviceId.isEmpty() ? deviceId : null;

        execute(new Runnable() {
            @Override public void run() {
                if (isRemoving.get()) {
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
    void mergeDeviceId(@NonNull final String oldDeviceId, @NonNull final String newDeviceId) {
        execute(new Runnable() {
            @Override public void run() {
                for (Map.Entry<String, String> merged : mergedInto.entrySet()) {
                    if (merged.getValue().equals(oldDeviceId)) {
                        merged.setValue(newDeviceId);
                    }
                }
                mergedInto.put(oldDeviceId, newDeviceId);
                mergedInto.remove(newDeviceId);

                for (Job job : jobs) {
                    if (oldDeviceId.equals(job.deviceId)) {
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
    @Nullable private String currentIdOf(@Nullable String deviceId) {
        String merged = mergedInto.get(deviceId);
        return merged != null ? merged : deviceId;
    }

    /**
     * Drops every chunk that waits to be sent, also from disk, and cancels the one that is being sent. The uploader goes
     * on with chunks that come later.
     */
    void removeAll() {
        cancelSending();
        execute(new Runnable() {
            @Override public void run() {
                generation++;
                isSending = false;
                mergedInto.clear();
                putOffUntilMs.clear();
                while (!jobs.isEmpty()) {
                    forgetJob(0);
                }
            }
        });
    }

    /**
     * Stops sending and takes no more chunks.
     *
     * @param removeChunks true to delete the chunks that wait, also from disk; false to leave them on disk for the
     * uploader of the next start
     */
    void stop(final boolean removeChunks) {
        isStopped.set(true);
        if (removeChunks) {
            isRemoving.set(true);
            cancelSending();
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

    /** Ends the connection of the chunk that is being sent, whose answer is then not waited for. Can be called from any thread. */
    private void cancelSending() {
        cancelCount.incrementAndGet();
        HttpURLConnection connection = sending.get();
        if (connection != null) {
            connection.disconnect();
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
            header.put("device_id", job.deviceId);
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
            job.deviceId = header.has("device_id") ? header.getString("device_id") : null;
            job.owner = header.optJSONObject("owner");
            job.file = file;
            return job;
        } catch (JSONException e) {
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

    /** Goes on with the waiting chunks after the given seconds */
    private void retryAfter(long seconds) {
        retryAfterMs(seconds * 1000);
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

    /** The first waiting chunk of this app whose recording the server did not put off, or null when every one waits */
    @Nullable private Job nextJob() {
        long now = System.currentTimeMillis();
        for (Iterator<Long> until = putOffUntilMs.values().iterator(); until.hasNext(); ) {
            if (until.next() <= now) {
                until.remove();
            }
        }
        for (Job job : jobs) {
            if (!putOffUntilMs.containsKey(job.recordingId) && isOfThisApp(job)) {
                return job;
            }
        }
        return null;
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

        String deviceId = job.deviceId != null ? job.deviceId : host.deviceId();
        if (!isReadyToSend(deviceId)) {
            retryAfterMs(notReadyDelayMs);
            return;
        }

        byte[] chunk = SessionReplayChunkFiles.readChunk(job.file);
        if (chunk.length == 0) {
            forgetJob(jobs.indexOf(job));
            isSending = false;
            sendNext();
            return;
        }

        if (onAnswer(job, chunk.length, send(job, chunk, deviceId))) {
            isSending = false;
            sendNext();
        }
    }

    /**
     * Acts on what the server answered to a chunk: waits to send it again, puts off its recording, drops a refused recording, or forgets the sent chunk.
     *
     * @return true when the next chunk can be sent now
     */
    private boolean onAnswer(@NonNull Job job, int chunkBytes, @NonNull Answer answer) {
        long delay = retryDelaySeconds(answer.status, answer.reply);
        if (delay > 0) {
            host.log().d("[SessionReplayUploader] recording chunk will be sent again, sequence: [" + job.sequence + "], statusCode: [" + answer.status + "], retryInSeconds: [" + delay + "]");
            if (answer.status == 409 || answer.status == 429) {
                // only this recording has to wait
                putOffUntilMs.put(job.recordingId, System.currentTimeMillis() + delay * 1000);
                return true;
            }
            retryAfter(delay);
            return false;
        }

        if (delay < 0) {
            String reason = answer.reply != null ? answer.reply.optString("error", "") : "";
            host.log().w("[SessionReplayUploader] the server refused the recording, its waiting chunks are dropped, statusCode: [" + answer.status + "], reason: [" + reason + "]");
            forgetRecording(job.recordingId);
        } else {
            host.log().d("[SessionReplayUploader] recording chunk sent, sequence: [" + job.sequence + "], bytes: [" + chunkBytes + "]");
            int index = jobs.indexOf(job);
            if (index >= 0) {
                forgetJob(index);
            }
        }
        return true;
    }

    /** Whether the SDK can send a chunk of the given user now: it knows the server, networking is on and the consent is given */
    private boolean isReadyToSend(@Nullable String deviceId) {
        return !isEmpty(host.serverUrl()) && !isEmpty(host.appKey()) && !isEmpty(deviceId) && host.isNetworkingAllowed() && host.isConsentGiven();
    }

    /** What the server answered to a chunk: its status, 0 when there was no answer, and its JSON */
    private static final class Answer {
        final int status;
        @Nullable final JSONObject reply;

        Answer(int status, @Nullable JSONObject reply) {
            this.status = status;
            this.reply = reply;
        }
    }

    /** Sends one chunk and waits for the answer of the server */
    @NonNull private Answer send(@NonNull Job job, @NonNull byte[] chunk, @NonNull String deviceId) {
        HttpURLConnection connection = null;
        final int cancelCountAtStart = cancelCount.get();
        int previousSocketTag = TrafficStats.getThreadStatsTag();
        TrafficStats.setThreadStatsTag(host.socketTag());
        try {
            String query = "app_key=" + encode(host.appKey()) + "&device_id=" + encode(deviceId) + "&rid=" + encode(job.recordingId) + "&stream=" + encode(job.stream)
                + "&seq=" + job.sequence + "&final=" + (job.isFinal ? 1 : 0) + "&ct0=" + job.chunkStart + "&ct1=" + job.chunkEnd + "&t=" + System.currentTimeMillis();
            connection = host.openConnection(new URL(host.serverUrl() + ENDPOINT_CHUNK + "?" + host.signedQuery(query)));
            sending.set(connection);
            if (cancelCountAtStart != cancelCount.get()) {
                return new Answer(0, null);
            }

            String boundary = "cly" + UUID.randomUUID().toString().replace("-", "");
            ByteArrayOutputStream body = new ByteArrayOutputStream(chunk.length + job.meta.length() + 512);
            body.write(("--" + boundary + CRLF + "Content-Disposition: form-data; name=\"meta\"" + CRLF + CRLF).getBytes(UTF_8));
            body.write(job.meta.getBytes(UTF_8));
            body.write((CRLF + "--" + boundary + CRLF + "Content-Disposition: form-data; name=\"chunk\"; filename=\"chunk.gz\"" + CRLF + "Content-Type: application/gzip" + CRLF + CRLF).getBytes(UTF_8));
            body.write(chunk);
            body.write((CRLF + "--" + boundary + "--" + CRLF).getBytes(UTF_8));

            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setFixedLengthStreamingMode(body.size());
            try (OutputStream output = connection.getOutputStream()) {
                body.writeTo(output);
                output.flush();
            }

            int status = connection.getResponseCode();
            return new Answer(status, readReply(connection, status));
        } catch (Exception e) {
            return new Answer(0, null);
        } finally {
            TrafficStats.setThreadStatsTag(previousSocketTag);
            sending.set(null);
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** The JSON the server answered with, or null when there is none */
    @Nullable private static JSONObject readReply(@NonNull HttpURLConnection connection, int status) {
        try (InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
            if (input == null) {
                return null;
            }
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int read = input.read(buffer);
            while (read != -1 && text.size() < MAX_REPLY_BYTES) {
                text.write(buffer, 0, read);
                read = input.read(buffer);
            }
            return new JSONObject(text.toString(UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether a text is missing or empty */
    private static boolean isEmpty(@Nullable String value) {
        return value == null || value.isEmpty();
    }

    /** A value encoded for a URL */
    @NonNull private static String encode(@NonNull String value) throws IOException {
        return URLEncoder.encode(value, UTF_8);
    }
}
