package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Point;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Decides when the screen is recorded and what becomes a recording.
 * <p>
 * While recording is wanted, the screen is read a few times a second into chunks of a few seconds, each starting with
 * the whole screen. Chunks of the last seconds are kept in memory. A trigger turns them into a recording that goes on
 * for a while and is then sent. A Behaviour study the server answers with is recorded and sent chunk by chunk.
 * <p>
 * Everything here runs on the main thread, except packing a chunk for the uploader.
 */
final class SessionReplayController {
    static final String EVENT_RECORDING_START = "[CLY]_recording_start";
    static final String EVENT_ACTION = "[CLY]_action";

    static final String TRIGGER_CRASH = "crash";
    static final String TRIGGER_EVENT = "event";
    static final String TRIGGER_VIEW = "view";
    static final String TRIGGER_API = "api";

    private static final String PLATFORM = "android";
    private static final String KIND_TRIGGERED = "triggered";
    private static final String KIND_STUDY = "study";

    /** How often the screen is read for changes, and how long a chunk is before the next one starts with a full scene */
    static final long CAPTURE_INTERVAL_MS = 250;
    static final long KEYFRAME_INTERVAL_MS = 8000;
    /** A study recording that reached its maximum duration starts again when the user was active this recently */
    private static final long RECENT_ACTIVITY_MS = 60_000;
    private static final long STUDY_SECONDS_DEFAULT = 300;
    private static final long STUDY_SECONDS_MIN = 60;
    private static final long STUDY_SECONDS_MAX = 4 * 60 * 60;
    private static final int MAX_TRIGGER_KEY_LENGTH = 256;


        private static final String QUEUE_DIRECTORY_NAME = "queue";

    /** The chunk that is being filled */
    private static final class OpenChunk {
        long t0;
        @Nullable String deviceId;
        JSONObject screen;
        final List<List<Object>> frames = new ArrayList<>();
        final JSONArray pointer = new JSONArray();
        final JSONArray viewport = new JSONArray();
        final JSONArray visibility = new JSONArray();
        final JSONArray location = new JSONArray();
    }

    private static final class Recording {
        String id;
        String kind;
        String studyId;
        JSONObject studyAnswer;
        long studyMaxDurationSeconds;
        long studyIdleSeconds;
        JSONObject trigger;
        long t0;
        int sequence;
        final List<SessionReplayChunk> chunks = new ArrayList<>();
    }

    private final Context context;
    private final SessionReplayHost host;
    private final ScreenSource screens;
    private final SessionReplayUploader uploader;
    private final Handler handler;
    private final ExecutorService packExecutor;
    private final boolean maskAllTextByDeveloper;
    private final String stream;
    private final SessionReplayDayCount dayCount;

    private boolean isStopped;
    private boolean isForeground;
    // read also off the main thread, by sendRecording
    private final AtomicBoolean capturing = new AtomicBoolean();
    private final AtomicBoolean bufferWanted = new AtomicBoolean();
    private boolean isEnding;
    private boolean studyEndedIdle;
    private boolean isShutDown;
    private final AtomicReference<SessionReplaySettings> currentSettings = new AtomicReference<>(new SessionReplaySettings());
    @Nullable private SessionReplayRecorder recorder;
    @Nullable private OpenChunk currentChunk;
    private final List<SessionReplayChunk> buffer = new ArrayList<>();
    private final List<Recording> triggeredRecordings = new ArrayList<>();
    @Nullable private Recording studyRecording;
    @Nullable private String lastLocation;
    private final Point lastScreenSize = new Point();
    private long lastActivity;
    private int generation;

    private final SessionReplayTouches touches = new SessionReplayTouches(new SessionReplayTouches.Listener() {
        @Override public void onPointer(float x, float y, int kind, long timestamp) {
            addOverlayEntry(currentChunk != null ? currentChunk.pointer : null, timestamp, Math.round(x), Math.round(y), kind);
        }

        @Override public void onTap(float x, float y, @Nullable View target, long timestamp) {
            recordTap(x, y, target, timestamp);
        }
    });
    private final WindowTouchCallback.TouchListener touchListener = new WindowTouchCallback.TouchListener() {
        @Override public void onTouch(@NonNull MotionEvent event, @NonNull Window window) {
            try {
                handleTouch(event, window);
            } catch (RuntimeException e) {
                host.log().w("[SessionReplayController] a touch could not be read");
            }
        }
    };

    private final Runnable captureTick = new Runnable() {
        @Override public void run() {
            if (!capturing.get()) {
                return;
            }
            onCaptureTick();
            handler.postDelayed(this, CAPTURE_INTERVAL_MS);
        }
    };

    private final Runnable sealTick = new Runnable() {
        @Override public void run() {
            if (!capturing.get()) {
                return;
            }
            seal();
            handler.postDelayed(this, KEYFRAME_INTERVAL_MS);
        }
    };

    SessionReplayController(@NonNull Context context, @NonNull SessionReplayHost host, @NonNull ScreenSource screens, @NonNull File directory, boolean maskAllText) {
        this.context = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        this.host = host;
        this.screens = screens;
        this.maskAllTextByDeveloper = maskAllText;
        this.handler = new Handler(Looper.getMainLooper());
        this.packExecutor = Executors.newSingleThreadExecutor();
        this.stream = SessionReplayRules.randomId("s");
        this.uploader = new SessionReplayUploader(new File(directory, QUEUE_DIRECTORY_NAME), host);
        this.dayCount = new SessionReplayDayCount(directory, packExecutor);
        dayCount.restore();
    }

    /** The settings that apply now. Can be called on any thread. */
    @NonNull private SessionReplaySettings settings() {
        return currentSettings.get();
    }

    /** Runs work on the main thread: at once when called there, later otherwise */
    private void runOnMain(@NonNull Runnable work) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            work.run();
        } else {
            handler.post(work);
        }
    }

    // Start and stop

    /** Lets recording go on again after {@link #stop()} */
    void start() {
        runOnMain(new Runnable() {
            @Override public void run() {
                isStopped = false;
                applyCaptureState();
            }
        });
    }

    /** Stops recording until {@link #start()} is called. Recordings in progress are closed and sent. */
    void stop() {
        runOnMain(new Runnable() {
            @Override public void run() {
                isStopped = true;
                closeOpenRecordings();
                stopCapture();
            }
        });
    }

    void onConsentChanged(final boolean given) {
        runOnMain(new Runnable() {
            @Override public void run() {
                if (given) {
                    applyCaptureState();
                    return;
                }
                // nothing recorded before the consent was withdrawn is sent: neither what is kept in memory nor the chunks
                // that wait to be sent, also the ones still being packed, which reach the uploader first
                stopCapture();
                try {
                    packExecutor.execute(new Runnable() {
                        @Override public void run() {
                            uploader.removeAll();
                        }
                    });
                } catch (RuntimeException ignored) {
                    // recording was shut down
                }
            }
        });
    }

    /** Looks again at whether the screen should be recorded: after new settings, a device ID change or the SDK start */
    void ensureCapture() {
        runOnMain(new Runnable() {
            @Override public void run() {
                applyCaptureState();
            }
        });
    }

    /**
     * Ends recording for good.
     *
     * @param removeChunks true to delete the chunks that wait to be sent; false to leave them on disk for the next start
     */
    void shutdown(final boolean removeChunks) {
        runOnMain(new Runnable() {
            @Override public void run() {
                isShutDown = true;
                stopCapture();
                touches.unwatchAll(touchListener);
                handler.removeCallbacksAndMessages(null);
                if (removeChunks) {
                    dayCount.forget();
                }
                packExecutor.shutdown();
                uploader.stop(removeChunks);
            }
        });
    }

    void onActivityResumed(@NonNull final Activity activity) {
        runOnMain(new Runnable() {
            @Override public void run() {
                isForeground = true;
                watchTouches(activity.getWindow());
                applyCaptureState();
            }
        });
    }

    void onAppBackgrounded() {
        runOnMain(new Runnable() {
            @Override public void run() {
                isForeground = false;
                if (!capturing.get()) {
                    return;
                }

                addOverlayEntry(currentChunk != null ? currentChunk.visibility : null, System.currentTimeMillis(), 0);
                closeOpenRecordings();
                handler.removeCallbacks(captureTick);
                handler.removeCallbacks(sealTick);
                capturing.set(false);
                currentChunk = null;
                releaseRecorder();
                studyRecording = null;
                host.setRecordingStream(null);
            }
        });
    }

    boolean isCapturing() {
        return capturing.get();
    }

    /** The study this user records for now: the one the server answered with, when the screen is in its scope */
    @Nullable private JSONObject studyInScope() {
        JSONObject study = settings().study;
        JSONArray scope = study != null ? study.optJSONArray("scope") : null;
        if (study == null || scope == null || scope.length() == 0) {
            return study;
        }

        String viewName = screens.currentViewName();
        for (int index = 0; index < scope.length(); index++) {
            Object pattern = scope.opt(index);
            if (pattern instanceof String && SessionReplayRules.matchesScopePattern(viewName, (String) pattern)) {
                return study;
            }
        }
        return null;
    }

    /** Starts or stops recording the screen as the consent, the settings, the device ID and the app being shown allow */
    private void applyCaptureState() {
        if (isShutDown) {
            return;
        }

        currentSettings.set(SessionReplaySettings.resolve(host.behaviorSettings(), maskAllTextByDeveloper, System.currentTimeMillis()));

        String deviceId = host.deviceId();
        boolean isAllowed = !isStopped && isForeground && host.isRecordingAllowed() && deviceId != null && !deviceId.isEmpty();
        if (!isAllowed) {
            stopCapture();
            return;
        }

        bufferWanted.set(settings().enabled && SessionReplayRules.sampleUnit(deviceId) < settings().sampleRate);
        JSONObject study = studyEndedIdle ? null : studyInScope();
        if (!bufferWanted.get() && study == null && studyRecording == null) {
            stopCapture();
            return;
        }

        if (!capturing.get()) {
            startCapture();
        }
        OpenChunk open = currentChunk;
        if (open != null && !deviceId.equals(open.deviceId)) {
            // a chunk shows one user: the one captured under the device ID before ends here
            seal();
        }

        if (recorder != null) {
            if (settings().maskAllText && !recorder.maskAllText) {
                dropFramesWithUnmaskedText();
            }
            recorder.maskAllText = settings().maskAllText;
        }
        if (!bufferWanted.get()) {
            buffer.clear();
        }
        if (study != null && studyRecording == null) {
            startStudyRecording(study);
        }
    }

    /**
     * Masks every text from now on and drops the frames read before, which show it: the kept chunks, the chunks of
     * the open triggered recordings and the current chunk, which starts again with a masked keyframe.
     */
    private void dropFramesWithUnmaskedText() {
        host.log().d("[SessionReplayController] every text is masked from now on, the frames read before are dropped, keptChunkCount: [" + buffer.size() + "], openRecordingCount: [" + triggeredRecordings.size() + "]");
        if (recorder != null) {
            recorder.maskAllText = true;
        }
        buffer.clear();
        for (Recording recording : triggeredRecordings) {
            recording.chunks.clear();
        }
        if (currentChunk != null) {
            beginChunk();
        }
    }

    /** Starts reading the screen with a new recorder and a first chunk */
    private void startCapture() {
        host.log().d("[SessionReplayController] recording the screen starts, bufferWanted: [" + bufferWanted.get() + "], study: [" + (settings().study != null) + "]");

        capturing.set(true);
        isEnding = false;
        generation++;
        recorder = new SessionReplayRecorder();
        recorder.maskAllText = settings().maskAllText;
        lastActivity = System.currentTimeMillis();
        lastLocation = null;
        host.setRecordingStream(stream);

        beginChunk();
        addOverlayEntry(currentChunk != null ? currentChunk.visibility : null, System.currentTimeMillis(), 1);

        handler.removeCallbacks(captureTick);
        handler.removeCallbacks(sealTick);
        handler.postDelayed(captureTick, CAPTURE_INTERVAL_MS);
        handler.postDelayed(sealTick, KEYFRAME_INTERVAL_MS);
    }

    /** Lets go of the recorder, which stops following the windows it read */
    private void releaseRecorder() {
        if (recorder != null) {
            recorder.release();
            recorder = null;
        }
    }

    /** Stops reading the screen and drops what was kept and every open recording */
    private void stopCapture() {
        if (capturing.get()) {
            host.log().d("[SessionReplayController] recording the screen stops");
        }

        capturing.set(false);
        generation++;
        handler.removeCallbacks(captureTick);
        handler.removeCallbacks(sealTick);
        releaseRecorder();
        currentChunk = null;
        studyRecording = null;
        buffer.clear();
        triggeredRecordings.clear();
        touches.forgetTaps();
        host.setRecordingStream(null);
    }

    /** Sends what the open recordings hold: every triggered recording as it is, and the last chunk of a study recording */
    private void closeOpenRecordings() {
        if (!capturing.get()) {
            return;
        }

        isEnding = true;
        seal();
        for (Recording recording : new ArrayList<>(triggeredRecordings)) {
            sendTriggeredRecording(recording);
        }
        isEnding = false;
    }

    // Chunks

    /** Adds an entry to a track of the overlay of a chunk, when there is one */
    private static void addOverlayEntry(@Nullable JSONArray track, Object... values) {
        if (track == null) {
            return;
        }
        JSONArray entry = new JSONArray();
        for (Object value : values) {
            entry.put(value);
        }
        track.put(entry);
    }

    /** The size of the screen, or an empty object when it can not be read */
    @NonNull private JSONObject screen() {
        try {
            return SessionReplayRecorder.screen(context);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /** Starts a chunk with the whole screen, so that it plays on its own */
    private void beginChunk() {
        long now = System.currentTimeMillis();
        OpenChunk chunk = new OpenChunk();
        chunk.t0 = now;
        chunk.deviceId = host.deviceId();
        chunk.screen = screen();
        currentChunk = chunk;
        lastScreenSize.set(chunk.screen.optInt("w"), chunk.screen.optInt("h"));

        if (recorder != null) {
            List<Object> keyframe = recorder.captureFrame(screens.windowRoots(), true, now);
            if (keyframe != null) {
                chunk.frames.add(keyframe);
            }
        }

        lastLocation = screens.currentViewName();
        addOverlayEntry(chunk.location, now, lastLocation);
    }

    /** Reads the screen into the current chunk, with changes of its size and of the view shown */
    private void onCaptureTick() {
        OpenChunk chunk = currentChunk;
        if (!capturing.get() || chunk == null || recorder == null) {
            return;
        }

        long now = System.currentTimeMillis();
        JSONObject screen = screen();
        if (screen.optInt("w") != lastScreenSize.x || screen.optInt("h") != lastScreenSize.y) {
            lastScreenSize.set(screen.optInt("w"), screen.optInt("h"));
            addOverlayEntry(chunk.viewport, now, lastScreenSize.x, lastScreenSize.y);
        }

        String location = screens.currentViewName();
        if (!location.equals(lastLocation)) {
            lastLocation = location;
            addOverlayEntry(chunk.location, now, location);
        }

        // a chunk that could not start with the whole screen, as no window was shown yet, starts with it now
        List<Object> frame = recorder.captureFrame(screens.windowRoots(), chunk.frames.isEmpty(), now);
        if (frame != null) {
            chunk.frames.add(frame);
        }
    }

    /** Closes the current chunk and starts the next one */
    private void seal() {
        OpenChunk finished = currentChunk;
        if (!capturing.get() || finished == null || recorder == null) {
            return;
        }

        long sealedAt = System.currentTimeMillis();
        long captureMs = recorder.takeCaptureMs();
        beginChunk();
        if (finished.frames.isEmpty()) {
            return;
        }

        try {
            SessionReplayChunk chunk = new SessionReplayChunk();
            chunk.t0 = finished.t0;
            chunk.deviceId = finished.deviceId;
            chunk.t1 = Math.max(sealedAt, (Long) finished.frames.get(finished.frames.size() - 1).get(0));
            chunk.screen = finished.screen;
            chunk.overlay = new JSONObject();
            chunk.overlay.put("pointer", finished.pointer);
            chunk.overlay.put("scroll", new JSONArray());
            chunk.overlay.put("viewport", finished.viewport);
            chunk.overlay.put("visibility", finished.visibility);
            chunk.overlay.put("location", finished.location);
            chunk.frames = finished.frames;
            chunk.captureMs = captureMs;
            onChunk(chunk);
        } catch (JSONException e) {
            host.log().w("[SessionReplayController] a recording chunk could not be packed and is dropped");
        }
    }

    /** Hands a sealed chunk to the kept buffer, the open triggered recordings and the study recording */
    private void onChunk(@NonNull SessionReplayChunk chunk) {
        if (bufferWanted.get()) {
            buffer.add(chunk);
            // the chunk that reaches past the start of the window is kept whole
            long windowStart = chunk.t1 - settings().window * 1000;
            while (buffer.size() > 1 && buffer.get(1).t0 <= windowStart) {
                buffer.remove(0);
            }
        }

        for (Recording recording : triggeredRecordings) {
            recording.chunks.add(chunk);
        }

        Recording recording = studyRecording;
        if (recording == null) {
            return;
        }

        String ending = isEnding ? "closed" : endOfStudyRecording(recording, chunk);
        int sequence = recording.sequence;
        recording.sequence = sequence + 1;
        sendChunk(chunk, recording, sequence, ending != null);
        if (ending == null) {
            return;
        }

        host.log().d("[SessionReplayController] the study recording ended, reason: [" + ending + "], chunkCount: [" + (sequence + 1) + "]");
        studyRecording = null;
        if ("idle".equals(ending)) {
            studyEndedIdle = true;
        }

        JSONObject study = studyInScope();
        if ("max duration".equals(ending) && study != null && chunk.t1 - lastActivity < RECENT_ACTIVITY_MS) {
            startStudyRecording(study);
        } else if (!bufferWanted.get() && !isEnding) {
            stopCapture();
        }
    }

    /** Why a study recording ends with this chunk, or null when it goes on */
    @Nullable private String endOfStudyRecording(@NonNull Recording recording, @NonNull SessionReplayChunk chunk) {
        JSONObject study = recording.studyAnswer;
        if (chunk.t1 >= study.optLong("until")) {
            return "study ended";
        }

        if (chunk.t1 - recording.t0 >= recording.studyMaxDurationSeconds * 1000) {
            return "max duration";
        }
        if (chunk.t1 - lastActivity >= recording.studyIdleSeconds * 1000) {
            return "idle";
        }
        return null;
    }

    /** A limit of a study in seconds: the default when it is missing or outside the 60 to 14400 seconds the dashboard allows */
    private long studySeconds(@NonNull JSONObject study, @NonNull String key) {
        Object value = study.opt(key);
        if (!(value instanceof Number)) {
            return STUDY_SECONDS_DEFAULT;
        }
        long seconds = ((Number) value).longValue();
        if (seconds < STUDY_SECONDS_MIN || seconds > STUDY_SECONDS_MAX) {
            host.log().w("[SessionReplayController] the study's [" + key + "] is outside 60 to 14400 seconds and is left out, value: [" + value + "]");
            return STUDY_SECONDS_DEFAULT;
        }
        return seconds;
    }

    // Recordings

    /** Records the event that tells the server a recording started */
    private void recordStartOfRecording(@NonNull Recording recording) {
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("rid", recording.id);
        segmentation.put("kind", recording.kind);
        segmentation.put("fmt", SessionReplayRecorder.FORMAT);
        segmentation.put("rec_v", SessionReplayRecorder.RECORDER_NAME + "@" + SessionReplayRecorder.RECORDER_VERSION);
        if (recording.studyId != null) {
            segmentation.put("study", recording.studyId);
        }
        if (recording.trigger != null) {
            segmentation.put("trigger", recording.trigger.optString("type"));
            if (recording.trigger.has("key")) {
                segmentation.put("trigger_key", recording.trigger.optString("key"));
            }
        }

        // the event is placed where the recording starts, which for a triggered one is before now
        host.recordEvent(EVENT_RECORDING_START, segmentation, recording.t0);
    }

    /** Starts a study recording with the limits the study gives */
    private void startStudyRecording(@NonNull JSONObject study) {
        Recording recording = new Recording();
        recording.id = SessionReplayRules.randomId("r");
        recording.kind = KIND_STUDY;
        recording.studyId = study.optString("id");
        recording.studyAnswer = study;
        recording.studyMaxDurationSeconds = studySeconds(study, "md");
        recording.studyIdleSeconds = studySeconds(study, "idle");
        recording.t0 = currentChunk != null ? currentChunk.t0 : System.currentTimeMillis();
        studyRecording = recording;
        host.log().d("[SessionReplayController] a study recording starts, study: [" + recording.studyId + "], recording: [" + recording.id + "]");
        recordStartOfRecording(recording);
    }

    /**
     * Sends the last seconds of the screen as a recording, as a trigger from the settings would.
     *
     * @return the ID of the recording, or null when nothing is recorded now or the limit of the day is reached
     */
    @Nullable String sendRecording(@Nullable String reason) {
        final String key = reason != null && !reason.isEmpty() ? reason : TRIGGER_API;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return trigger(TRIGGER_API, key, null);
        }

        // The recording is made on the main thread, so its ID is chosen here to hand it to the caller at once. The checks
        // are made again there, and a recording stopped meanwhile leaves the ID unused.
        if (!capturing.get() || !bufferWanted.get() || dayCount.madeToday() >= settings().maxPerDay) {
            host.log().d("[SessionReplayController] no recording is made, the screen is not being kept or the daily limit is reached");
            return null;
        }

        final String recordingId = SessionReplayRules.randomId("r");
        handler.post(new Runnable() {
            @Override public void run() {
                trigger(TRIGGER_API, key, recordingId);
            }
        });
        return recordingId;
    }

    /** Makes a recording of the last seconds, which goes on for a while and is then sent, under the given ID or a new one. Main thread only. */
    @Nullable private String trigger(@NonNull String type, @Nullable String key, @Nullable String recordingId) {
        if (!capturing.get() || !bufferWanted.get()) {
            host.log().d("[SessionReplayController] no recording is made, the screen is not being kept, trigger: [" + type + "]");
            return null;
        }
        if (!dayCount.take(settings().maxPerDay)) {
            host.log().d("[SessionReplayController] no recording is made, the daily limit is reached, trigger: [" + type + "]");
            return null;
        }

        seal();

        long now = System.currentTimeMillis();
        final Recording recording = new Recording();
        recording.id = recordingId != null ? recordingId : SessionReplayRules.randomId("r");
        recording.kind = KIND_TRIGGERED;
        try {
            recording.trigger = new JSONObject();
            recording.trigger.put("type", type);
            recording.trigger.put("ts", now);
            if (key != null && !key.isEmpty()) {
                recording.trigger.put("key", SessionReplayRecorder.cutTo(key, MAX_TRIGGER_KEY_LENGTH));
            }
        } catch (JSONException ignored) {
            // a trigger without its details is still a trigger
        }
        recording.t0 = buffer.isEmpty() ? now : buffer.get(0).t0;
        recording.chunks.addAll(buffer);

        triggeredRecordings.add(recording);
        host.log().d("[SessionReplayController] a recording was triggered, trigger: [" + type + "], recording: [" + recording.id + "], keptChunkCount: [" + buffer.size() + "]");
        recordStartOfRecording(recording);

        long after = Math.max(0, Math.min(settings().after, settings().maxDuration));
        final int scheduledGeneration = generation;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (scheduledGeneration != generation || !triggeredRecordings.contains(recording)) {
                    return;
                }
                seal();
                sendTriggeredRecording(recording);
            }
        }, after * 1000);

        return recording.id;
    }

    /** Sends a triggered recording: its newest chunks up to the size limit, the oldest ones are left out */
    private void sendTriggeredRecording(@NonNull Recording recording) {
        triggeredRecordings.remove(recording);

        final List<SessionReplayChunk> chunks = new ArrayList<>(recording.chunks);
        final JSONObject meta = meta(recording);
        if (chunks.isEmpty() || meta == null) {
            return;
        }
        final String recordingId = recording.id;
        final String deviceIdNow = host.deviceId();
        final long maxBytes = settings().maxBytes;
        onPackThread(new Runnable() {
            @Override public void run() {
                List<SessionReplayChunk> kept = SessionReplayChunk.newestWithin(chunks, maxBytes);
                long t0 = kept.get(0).t0;
                for (int index = 0; index < kept.size(); index++) {
                    writeChunk(kept.get(index), recordingId, meta, t0, deviceIdNow, index, index == kept.size() - 1);
                }
            }
        });
    }

    /** Sends one chunk of a study recording */
    private void sendChunk(@NonNull final SessionReplayChunk chunk, @NonNull Recording recording, final int sequence, final boolean isFinal) {
        final JSONObject meta = meta(recording);
        if (meta == null) {
            host.log().w("[SessionReplayController] a recording chunk could not be packed and is dropped, sequence: [" + sequence + "]");
            return;
        }
        final String recordingId = recording.id;
        final long t0 = recording.t0;
        final String deviceIdNow = host.deviceId();
        onPackThread(new Runnable() {
            @Override public void run() {
                writeChunk(chunk, recordingId, meta, t0, deviceIdNow, sequence, isFinal);
            }
        });
    }

    /** What the server is told about a recording, read on the main thread: the app, the screen and why it was made */
    @Nullable private JSONObject meta(@NonNull Recording recording) {
        try {
            JSONObject meta = new JSONObject();
            JSONObject info = host.recordingInfo();
            Iterator<String> names = info.keys();
            while (names.hasNext()) {
                String name = names.next();
                meta.put(name, info.get(name));
            }
            meta.put("kind", recording.kind);
            meta.put("format", SessionReplayRecorder.FORMAT);
            meta.put("recorder", SessionReplayChunk.recorderInfo());
            meta.put("platform", PLATFORM);
            meta.put("screen", screen());
            if (recording.studyId != null) {
                meta.put("study", recording.studyId);
            }
            if (recording.trigger != null) {
                meta.put("trigger", recording.trigger);
            }
            return meta;
        } catch (JSONException e) {
            return null;
        }
    }

    /** Packs a chunk into its envelope and hands it to the uploader. Pack thread only. */
    private void writeChunk(@NonNull SessionReplayChunk chunk, @NonNull String recordingId, @NonNull JSONObject meta, long t0, @Nullable String deviceIdNow, int sequence, boolean isFinal) {
        byte[] packed = chunk.envelope(recordingId, stream, sequence);
        String metaText;
        try {
            metaText = meta.put("t0", t0).toString();
        } catch (JSONException e) {
            packed = new byte[0];
            metaText = "";
        }
        if (packed.length == 0) {
            host.log().w("[SessionReplayController] a recording chunk could not be packed and is dropped, sequence: [" + sequence + "]");
            return;
        }
        String recordedDeviceId = chunk.deviceId != null ? chunk.deviceId : deviceIdNow;
        uploader.addChunk(packed, recordedDeviceId, recordingId, stream, sequence, isFinal, chunk.t0, chunk.t1, metaText);
    }

    /** Runs work on the pack thread, unless recording was shut down */
    private void onPackThread(@NonNull Runnable work) {
        try {
            packExecutor.execute(work);
        } catch (RuntimeException ignored) {
            // recording was shut down
        }
    }

    // Triggers

    /** Called for an event the app recorded, from any thread */
    void onEventRecorded(@NonNull final String key, @Nullable Map<String, Object> segmentation) {
        final Map<String, Object> values = segmentation != null ? new HashMap<>(segmentation) : null;
        handler.post(new Runnable() {
            @Override public void run() {
                if (!capturing.get()) {
                    return;
                }
                for (int index = 0; index < settings().events.length(); index++) {
                    if (SessionReplayRules.eventMatchesRule(key, values, settings().events.opt(index))) {
                        trigger(TRIGGER_EVENT, key, null);
                        return;
                    }
                }
            }
        });
    }

    /** Called when the user reaches a view, from any thread */
    void onViewStarted(@NonNull final String viewName) {
        handler.post(new Runnable() {
            @Override public void run() {
                if (!capturing.get() && settings().study == null) {
                    return;
                }
                // a study scoped to some screens starts when one of them is reached
                if (studyRecording == null) {
                    applyCaptureState();
                }
                if (SessionReplayRules.contains(settings().views, viewName)) {
                    trigger(TRIGGER_VIEW, viewName, null);
                }
            }
        });
    }

    /** Called for an error the running app recorded, from any thread */
    void onErrorRecorded(final boolean isFatal) {
        handler.post(new Runnable() {
            @Override public void run() {
                if (isFatal ? settings().crashFatal : settings().crashNonfatal) {
                    trigger(TRIGGER_CRASH, isFatal ? "fatal" : "nonfatal", null);
                }
            }
        });
    }

    // Touches

    /** Follows the touches a window gets */
    private void watchTouches(@Nullable Window window) {
        if (!touches.watch(window, touchListener)) {
            host.log().w("[SessionReplayController] the touches of a window can not be followed");
        }
    }

    /** Adds a touch to the pointer track and records a tap, and starts again a study recording that ended idle */
    private void handleTouch(@NonNull MotionEvent event, @Nullable Window window) {
        long now = System.currentTimeMillis();
        if (studyEndedIdle) {
            // a study recording that ended while the user was idle starts again with the next touch
            studyEndedIdle = false;
            applyCaptureState();
        }
        if (!capturing.get()) {
            return;
        }
        lastActivity = now;
        touches.follow(event, window, context.getResources().getDisplayMetrics().density, now);
    }

    /** Records a tap as an event while a study that collects interactions is recording */
    private void recordTap(float x, float y, @Nullable View view, long timestamp) {
        Recording recording = studyRecording;
        if (recording == null || !recording.studyAnswer.optBoolean("ia", false)) {
            return;
        }

        JSONObject screen = screen();
        Map<String, Object> segmentation = new HashMap<>();
        segmentation.put("type", "click");
        segmentation.put("x", Math.round(x));
        segmentation.put("y", Math.round(y));
        segmentation.put("width", screen.optInt("w"));
        segmentation.put("height", screen.optInt("h"));
        segmentation.put("vw", screen.optInt("w"));
        segmentation.put("vh", screen.optInt("h"));
        segmentation.put("sx", 0);
        segmentation.put("sy", 0);
        segmentation.put("view", screens.currentViewName());
        if (view != null) {
            SessionReplayTouches.describeTarget(segmentation, view, settings().maskAllText, recorder);
        }
        host.recordEvent(EVENT_ACTION, new HashMap<>(segmentation), timestamp);

        // several fast taps on one spot are reported once more, as a sign that nothing seemed to happen
        if (touches.isRageTap(x, y, timestamp)) {
            segmentation.put("type", "rage_click");
            host.recordEvent(EVENT_ACTION, segmentation, timestamp);
        }
    }
}
