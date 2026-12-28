package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import ly.count.android.sdk.DeviceIdType;
import ly.count.android.sdk.ModuleLog;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONObject;

/**
 * A host for tests: what it answers is set by the test, and it keeps what Session Replay asked of it. Connections are
 * fake unless {@link #realConnections} is set.
 */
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

    final List<String> sentUrls = new ArrayList<>();
    final List<String> attemptedUrls = new ArrayList<>();
    final List<String> sentBodies = new ArrayList<>();
    final List<RecordedEvent> events = new ArrayList<>();
    final List<String> streams = new ArrayList<>();
    volatile int status = 200;
    // when set, only the chunks of this recording are answered with the status, the others arrive
    @Nullable volatile String statusOnlyFor;
    volatile String reply = "{}";
    volatile String serverUrl = "http://localhost";
    volatile String deviceId = "device-now";
    volatile String appKey = "key";
    volatile boolean networking = true;
    volatile boolean consent = true;
    volatile boolean recordingAllowed = true;
    volatile boolean realConnections;
    @Nullable volatile JSONObject settings;
    volatile String viewName = "";
    // what the host adds to a query string to sign it
    volatile String querySuffix = "";
    volatile CountDownLatch sent = new CountDownLatch(1);
    // when set, a send waits for it until the connection is disconnected, and then fails as a cancelled one does
    @Nullable volatile CountDownLatch hold;
    final CountDownLatch started = new CountDownLatch(1);
    volatile boolean cancelled;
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
        synchronized (sentUrls) {
            return sentUrls.size();
        }
    }

    /**
     * How many sends were started so far, answered or not.
     *
     * @return the count
     */
    int attemptCount() {
        synchronized (attemptedUrls) {
            return attemptedUrls.size();
        }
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
        synchronized (events) {
            events.add(new RecordedEvent(key, new HashMap<>(segmentation), timestampMs));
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

    @Nullable @Override public String serverUrl() {
        return serverUrl;
    }

    @Nullable @Override public String appKey() {
        return appKey;
    }

    @Nullable @Override public DeviceIdentity deviceId() {
        return deviceId != null ? given(deviceId) : null;
    }

    @Override public boolean isNetworkingAllowed() {
        return networking;
    }

    @Override public int socketTag() {
        return 0x434C59;
    }

    @NonNull @Override public HttpURLConnection openConnection(@NonNull final URL url) throws IOException {
        if (realConnections) {
            return (HttpURLConnection) url.openConnection();
        }
        return new HttpURLConnection(url) {
            private final ByteArrayOutputStream output = new ByteArrayOutputStream();
            private volatile boolean answered;
            private volatile boolean disconnectedEarly;

            @Override public void disconnect() {
                if (answered) {
                    return;
                }
                disconnectedEarly = true;
                CountDownLatch waiting = hold;
                if (waiting != null) {
                    waiting.countDown();
                }
            }

            @Override public boolean usingProxy() {
                return false;
            }

            @Override public void connect() {
            }

            @Override public OutputStream getOutputStream() {
                return output;
            }

            @Override public int getResponseCode() throws IOException {
                synchronized (attemptedUrls) {
                    attemptedUrls.add(url.toString());
                }
                CountDownLatch waiting = hold;
                if (waiting != null) {
                    started.countDown();
                    try {
                        waiting.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        // the send ends
                    }
                }
                if (disconnectedEarly) {
                    cancelled = true;
                    throw new IOException("cancelled");
                }
                answered = true;
                synchronized (sentUrls) {
                    sentUrls.add(url.toString());
                    sentBodies.add(new String(output.toByteArray(), StandardCharsets.UTF_8));
                }
                sent.countDown();
                String only = statusOnlyFor;
                return only == null || url.toString().contains("&rid=" + only + "&") ? status : 200;
            }

            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
            }

            @Override public InputStream getErrorStream() {
                return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    @NonNull @Override public String signedQuery(@NonNull String query) {
        return query + querySuffix;
    }

    @NonNull @Override public File storageDirectory() {
        return directory;
    }

    @NonNull @Override public ModuleLog log() {
        return new ModuleLog();
    }
}
