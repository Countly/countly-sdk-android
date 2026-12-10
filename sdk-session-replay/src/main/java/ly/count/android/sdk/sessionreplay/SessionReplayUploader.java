package ly.count.android.sdk.sessionreplay;

import android.net.TrafficStats;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONObject;

/**
 * Sends recording chunks to the server one by one, in the order they were made. A chunk waits in a file until it is
 * sent, so chunks that were not sent before the app closed are sent by the next start.
 */
final class SessionReplayUploader {
    static final String ENDPOINT_CHUNK = "/v2/session-replays/chunk";
    static final int MAX_JOBS = 400;
    static final long RETRY_NOT_READY_SECONDS = 10;
    static final long RETRY_NETWORK_ERROR_SECONDS = 30;
    static final long RETRY_DEFAULT_SECONDS = 60;
    static final long RETRY_MAX_SECONDS = 3600;

    private static final String JOB_FILE_EXTENSION = ".srjob";
    private static final String UTF_8 = "UTF-8";
    private static final String CRLF = "\r\n";

    private final File directory;
    private final SessionReplayHost host;
    private final ScheduledExecutorService executor;
    private final List<Job> jobs = new ArrayList<>();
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
    private volatile HttpURLConnection sending;
    private volatile int cancelCount;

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
    void addChunk(@NonNull final byte[] chunk, @Nullable String deviceId, @NonNull String recordingId, @NonNull String stream, int sequence, boolean isFinal, long chunkStart, long chunkEnd, @NonNull String meta) {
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
        job.created = System.currentTimeMillis();
        // the chunk belongs to the user who was recorded, also when the device ID changes before it is sent
        job.deviceId = deviceId != null && !deviceId.isEmpty() ? deviceId : null;

        execute(new Runnable() {
            @Override public void run() {
                if (isRemoving.get()) {
                    return;
                }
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
     * Drops every chunk that waits to be sent, also from disk, and cancels the one that is being sent. The uploader goes
     * on with chunks that come later.
     */
    void removeAll() {
        cancelSending();
        execute(new Runnable() {
            @Override public void run() {
                generation++;
                isSending = false;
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
        cancelCount++;
        HttpURLConnection connection = sending;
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
                deleteFile(file);
                continue;
            }
            jobs.add(job);
        }

        Collections.sort(jobs, new Comparator<Job>() {
            @Override public int compare(Job first, Job second) {
                if (first.created != second.created) {
                    return first.created < second.created ? -1 : 1;
                }
                return first.sequence - second.sequence;
            }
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
        File temporary = new File(directory, file.getName() + ".tmp");
        DataOutputStream output = null;
        try {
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

            byte[] headerBytes = header.toString().getBytes(UTF_8);
            output = new DataOutputStream(new FileOutputStream(temporary));
            output.writeInt(headerBytes.length);
            output.write(headerBytes);
            output.writeInt(chunk.length);
            output.write(chunk);
            output.close();
            output = null;
            if (!temporary.renameTo(file)) {
                deleteFile(temporary);
                return false;
            }
            job.file = file;
            return true;
        } catch (Exception e) {
            deleteFile(temporary);
            return false;
        } finally {
            closeQuietly(output);
        }
    }

    /** Reads what a waiting chunk is sent with, or null when its file is broken */
    @Nullable private Job readJob(@NonNull File file) {
        DataInputStream input = null;
        try {
            input = new DataInputStream(new FileInputStream(file));
            JSONObject header = new JSONObject(new String(readBlock(input, file.length()), UTF_8));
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
            job.file = file;
            return job;
        } catch (Exception e) {
            return null;
        } finally {
            closeQuietly(input);
        }
    }

    /** Reads the bytes of a waiting chunk, or null when its file is broken */
    @Nullable private byte[] readChunk(@NonNull Job job) {
        DataInputStream input = null;
        try {
            input = new DataInputStream(new FileInputStream(job.file));
            readBlock(input, job.file.length());
            return readBlock(input, job.file.length());
        } catch (Exception e) {
            return null;
        } finally {
            closeQuietly(input);
        }
    }

    /** Reads a block that starts with its length */
    @NonNull private static byte[] readBlock(@NonNull DataInputStream input, long fileLength) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > fileLength) {
            throw new IOException("Invalid block length");
        }
        byte[] block = new byte[length];
        input.readFully(block);
        return block;
    }

    /** Drops a waiting chunk and its file */
    private void forgetJob(int index) {
        if (index >= jobs.size()) {
            return;
        }
        deleteFile(jobs.get(index).file);
        jobs.remove(index);
    }

    /** Drops every waiting chunk of a recording */
    private void forgetRecording(@NonNull String recordingId) {
        for (int index = jobs.size() - 1; index >= 0; index--) {
            if (jobs.get(index).recordingId.equals(recordingId)) {
                forgetJob(index);
            }
        }
    }

    /** Deletes a file, or deletes it at exit when it can not be deleted now */
    private static void deleteFile(@Nullable File file) {
        if (file != null && file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    /** Closes a stream, ignoring an error */
    private static void closeQuietly(@Nullable java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // nothing left to do with a stream that does not close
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

    /** Tries the first waiting chunk again after the given seconds */
    private void retryAfter(long seconds) {
        retryAfterMs(seconds * 1000);
    }

    /**
     * Tries the first waiting chunk again after the given time.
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
            pendingRetry.set(retry);
            // a stop that came in between did not see this retry, so it is cancelled here
            if (isStopped.get()) {
                cancelRetry(pendingRetry.getAndSet(null));
            }
        } catch (RuntimeException ignored) {
            // the uploader was shut down
        }
    }

    /** Sends the first waiting chunk when the SDK is ready, and goes on with the next one */
    private void sendNext() {
        if (isStopped.get() || isSending || jobs.isEmpty()) {
            return;
        }
        isSending = true;

        long untilReady = notBeforeMs - System.currentTimeMillis();
        if (untilReady > 0) {
            retryAfterMs(untilReady);
            return;
        }

        Job job = jobs.get(0);
        String serverUrl = host.serverUrl();
        String appKey = host.appKey();
        String deviceId = job.deviceId != null ? job.deviceId : host.deviceId();
        if (isEmpty(serverUrl) || isEmpty(appKey) || isEmpty(deviceId) || !host.isNetworkingAllowed() || !host.isConsentGiven()) {
            retryAfterMs(notReadyDelayMs);
            return;
        }

        byte[] chunk = readChunk(job);
        if (chunk == null) {
            forgetJob(0);
            isSending = false;
            sendNext();
            return;
        }

        int status = 0;
        JSONObject reply = null;
        HttpURLConnection connection = null;
        final int cancelCountAtStart = cancelCount;
        int previousSocketTag = TrafficStats.getThreadStatsTag();
        TrafficStats.setThreadStatsTag(host.socketTag());
        try {
            String query = "app_key=" + encode(appKey) + "&device_id=" + encode(deviceId) + "&rid=" + encode(job.recordingId) + "&stream=" + encode(job.stream)
                + "&seq=" + job.sequence + "&final=" + (job.isFinal ? 1 : 0) + "&ct0=" + job.chunkStart + "&ct1=" + job.chunkEnd + "&t=" + System.currentTimeMillis();
            connection = host.openConnection(new URL(serverUrl + ENDPOINT_CHUNK + "?" + query));
            sending = connection;
            if (cancelCountAtStart != cancelCount) {
                throw new IOException("sending was cancelled");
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
            OutputStream output = connection.getOutputStream();
            body.writeTo(output);
            output.flush();
            output.close();

            status = connection.getResponseCode();
            reply = readReply(connection, status);
        } catch (Exception e) {
            status = 0;
        } finally {
            TrafficStats.setThreadStatsTag(previousSocketTag);
            sending = null;
            if (connection != null) {
                connection.disconnect();
            }
        }

        long delay = retryDelaySeconds(status, reply);
        if (delay > 0) {
            host.log().d("[SessionReplayUploader] recording chunk will be sent again, sequence: [" + job.sequence + "], statusCode: [" + status + "], retryInSeconds: [" + delay + "]");
            retryAfter(delay);
            return;
        }

        if (delay < 0) {
            String reason = reply != null ? reply.optString("error", "") : "";
            host.log().w("[SessionReplayUploader] the server refused the recording, its waiting chunks are dropped, statusCode: [" + status + "], reason: [" + reason + "]");
            forgetRecording(job.recordingId);
        } else {
            host.log().d("[SessionReplayUploader] recording chunk sent, sequence: [" + job.sequence + "], bytes: [" + chunk.length + "]");
            if (!jobs.isEmpty() && jobs.get(0) == job) {
                forgetJob(0);
            }
        }

        isSending = false;
        sendNext();
    }

    /** The JSON the server answered with, or null when there is none */
    @Nullable private static JSONObject readReply(@NonNull HttpURLConnection connection, int status) {
        InputStream input = null;
        try {
            input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (input == null) {
                return null;
            }
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int read;
            while ((read = input.read(buffer)) != -1 && text.size() < 65536) {
                text.write(buffer, 0, read);
            }
            return new JSONObject(text.toString(UTF_8));
        } catch (Exception e) {
            return null;
        } finally {
            closeQuietly(input);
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
