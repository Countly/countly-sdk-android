package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONArray;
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

    static final String TRIGGER_CRASH = "crash";
    static final String TRIGGER_EVENT = "event";
    static final String TRIGGER_VIEW = "view";
    static final String TRIGGER_API = "api";


    /** How often the screen is read for changes, and how long a chunk is before the next one starts with a full scene */
    static final long CAPTURE_INTERVAL_MS = 250;
    static final long KEYFRAME_INTERVAL_MS = 8000;
    /** A study recording that reached its maximum duration starts again when the user was active this recently */
    private static final long RECENT_ACTIVITY_MS = 60_000;


        private static final String QUEUE_DIRECTORY_NAME = "queue";

    private final Context context;
    private final SessionReplayHost host;
    private final ScreenSource screens;
    private final SessionReplayUploader uploader;
    private final Handler handler;
    private final ExecutorService packExecutor;
    // the options of the app, by the keys of the settings of the server
    @Nullable private final JSONObject options;
    private final SessionReplayDayCount dayCount;
    private final SessionReplaySender sender;

    // the server takes all that names one stream for one user's, so each user has their own
    private String stream = SessionReplayRules.randomId("s");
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
    @Nullable private SessionReplayOpenChunk currentChunk;
    private final SessionReplayKeptChunks keptChunks = new SessionReplayKeptChunks();
    @Nullable private SessionReplayRecording studyRecording;
    // set while the last chunk of a study that is paused or deleted is sealed
    private boolean isStudyOver;
    // the app recorded for, and what is hidden, as the waiting chunks were last looked through for
    @Nullable private String capturedAppKey;
    @Nullable private String followedPrivacy;
    @Nullable private String lastViewName;
    // what the screen before hides, while recording starts on a new one
    private int hidesAtStart;
    private final SessionReplayHiddenScreens hiddenScreens = new SessionReplayHiddenScreens();
    private final SessionReplayShownNames shownNames = new SessionReplayShownNames();
    // the rules the frames read so far follow
    private List<SessionReplayHiddenScreens.Rule> hiddenScreensUsed = Collections.emptyList();
    // what waits a moment before it is sent, in case it shows a screen that turns out to be hidden
    private final List<WaitingChunks> waiting = new ArrayList<>();
    private long lastActivity;
    // a rage click that began before this is another user's, or can have words that are hidden by now
    private long clicksSince;
    private int generation;
    // where the finger was last, in dp
    private int fingerX;
    private int fingerY;

    private final SessionReplayTouches touches = new SessionReplayTouches(new SessionReplayTouches.Listener() {
        @Override public void onPointer(float x, float y, int kind, long timestamp) {
            fingerX = Math.round(x);
            fingerY = Math.round(y);
            addToCurrentChunk(currentChunk == null ? null : currentChunk.pointer, timestamp, fingerX, fingerY, kind);
        }
    });

    private final Runnable captureTick = new Runnable() {
        @Override public void run() {
            if (!capturing.get()) {
                return;
            }
            handler.postDelayed(this, CAPTURE_INTERVAL_MS);
            onCaptureTick();
        }
    };

    private final Runnable sealTick = new Runnable() {
        @Override public void run() {
            if (!capturing.get()) {
                return;
            }
            handler.postDelayed(this, KEYFRAME_INTERVAL_MS);
            sealOnTime();
        }
    };

    SessionReplayController(@NonNull Context context, @NonNull SessionReplayHost host, @NonNull ScreenSource screens, @NonNull File directory, @Nullable JSONObject options) {
        this.context = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        this.host = host;
        this.screens = screens;
        this.options = options;
        this.handler = new GuardedHandler();
        this.packExecutor = Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(work, "CountlySessionReplayPack");
            // a chunk that can not be packed is lost, and does not end the app
            thread.setUncaughtExceptionHandler((failed, error) -> host.log().w("[SessionReplayController] a recording chunk could not be packed, error: [" + error + "]"));
            return thread;
        });
        this.uploader = new SessionReplayUploader(new File(directory, QUEUE_DIRECTORY_NAME), host);
        this.dayCount = new SessionReplayDayCount(directory, packExecutor);
        this.sender = new SessionReplaySender(host, uploader, packExecutor);
        dayCount.restore();
    }

    /** A recorder that fails this often records no more until the app starts it again */
    private static final int MOST_FAILURES = 10;
    private int failures;

    /** Chunks that are sent, or clicks that are recorded, after a moment */
    private final class WaitingChunks implements Runnable {
        final List<SessionReplayChunk> chunks;
        private final Runnable send;

        WaitingChunks(@NonNull List<SessionReplayChunk> chunks, @NonNull Runnable send) {
            this.chunks = chunks;
            this.send = send;
        }

        @Override public void run() {
            if (waiting.remove(this)) {
                send.run();
            }
        }
    }

    /** The settings that apply now. Can be called on any thread. */
    @NonNull private SessionReplaySettings settings() {
        return currentSettings.get();
    }

    /** Runs work on the main thread: at once when called there, later otherwise */
    private void runOnMain(@NonNull Runnable work) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runGuarded(work);
        } else {
            handler.post(work);
        }
    }

    /** Runs work of the recorder: what goes wrong in it does not end the app, and a recorder that keeps failing stops */
    private void runGuarded(@NonNull Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | StackOverflowError error) {
            failures++;
            host.log().w("[SessionReplayController] the recorder failed, count: [" + failures + "], error: [" + error + "]");
            if (failures == MOST_FAILURES) {
                isStopped = true;
                try {
                    stopCapture();
                } catch (RuntimeException ignored) {
                    // it reads the screen no more
                }
            }
        }
    }

    /** The main thread's handler, with what it runs guarded */
    private final class GuardedHandler extends Handler {
        GuardedHandler() {
            super(Looper.getMainLooper());
        }

        @Override public void dispatchMessage(@NonNull Message message) {
            runGuarded(() -> super.dispatchMessage(message));
        }
    }

    // Start and stop

    /** Lets recording go on again after {@link #stop()} */
    void start() {
        runOnMain(new Runnable() {
            @Override public void run() {
                isStopped = false;
                failures = 0;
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

    /**
     * Starts recording when the consent is given. When it is withdrawn nothing more is recorded: the recordings in
     * progress are closed, and what was recorded until then is still sent.
     *
     * @param given true when the consent was given
     */
    void onConsentChanged(final boolean given) {
        runOnMain(new Runnable() {
            @Override public void run() {
                if (!given) {
                    closeOpenRecordings();
                    stopCapture();
                }
                applyCaptureState();
            }
        });
    }

    /** Sends what was recorded under a device ID merged into another one under that one, also what is still being packed */
    void onDeviceIdMerged(@NonNull final String oldDeviceId, @NonNull final DeviceIdentity newDeviceId) {
        runOnMain(new Runnable() {
            @Override public void run() {
                try {
                    packExecutor.execute(new Runnable() {
                        @Override public void run() {
                            uploader.mergeDeviceId(oldDeviceId, newDeviceId);
                        }
                    });
                } catch (RuntimeException ignored) {
                    // recording was shut down
                }
            }
        });
    }

    /**
     * Goes on under a new device ID. When it is the one of another user, what is open belongs to the user before: it ends
     * and is sent.
     *
     * @param withoutMerge true when another user goes on
     */
    void onDeviceIdChanged(final boolean withoutMerge) {
        runOnMain(new Runnable() {
            @Override public void run() {
                if (withoutMerge) {
                    // before what waits is sent, so that no click of the user before is recorded for the next one
                    stream = SessionReplayRules.randomId("s");
                    closeOpenRecordings();
                    stopCapture();
                    studyEndedIdle = false;
                }
                DeviceIdentity deviceId = host.deviceId();
                if (deviceId != null) {
                    // through the pack thread, as a merge, so that what was recorded before goes first
                    sender.onPackThread(() -> uploader.useDeviceId(deviceId.id));
                }
                applyCaptureState();
            }
        });
    }

    /** Looks again at whether the screen should be recorded: after new settings or the SDK start */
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
                handler.removeCallbacksAndMessages(null);
                if (removeChunks) {
                    dayCount.forget();
                    sender.onPackThread(uploader::deleteFiles);
                }
                packExecutor.shutdown();
                uploader.stop(removeChunks);
            }
        });
    }

    void onActivityResumed() {
        runOnMain(new Runnable() {
            @Override public void run() {
                isForeground = true;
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

                addToCurrentChunk(currentChunk == null ? null : currentChunk.visibility, System.currentTimeMillis(), 0);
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
        return settings().studyInScope(screens.currentViewName());
    }

    /** The device ID to record under, or null when nothing may be recorded now: no device ID, no consent, stopped or in the background */
    @Nullable private DeviceIdentity deviceIdToRecord() {
        boolean mayRecord = !isStopped && isForeground && host.isRecordingAllowed();
        return mayRecord ? host.deviceId() : null;
    }

    /** Starts or stops recording the screen as the consent, the settings, the device ID and the app being shown allow */
    private void applyCaptureState() {
        if (isShutDown) {
            return;
        }

        currentSettings.set(SessionReplaySettings.resolve(host.behaviorSettings(), options, System.currentTimeMillis()));

        DeviceIdentity deviceId = deviceIdToRecord();
        if (deviceId == null) {
            stopCapture();
            followPrivacy(host.appKey());
            return;
        }

        String appKey = host.appKey();
        if (capturing.get() && !Objects.equals(appKey, capturedAppKey)) {
            // what is recorded so far belongs to the app before
            closeOpenRecordings();
            stopCapture();
        }
        capturedAppKey = appKey;
        followPrivacy(appKey);

        bufferWanted.set(settings().enabled && SessionReplayRules.sampleUnit(deviceId.id) < settings().sampleRate);
        SessionReplayRecording recording = studyRecording;
        JSONObject current = settings().study;
        if (recording != null && (current == null || !current.optString("id").equals(recording.studyId))) {
            isStudyOver = true;
            seal();
            isStudyOver = false;
        }
        JSONObject study = studyEndedIdle ? null : studyInScope();
        if (!bufferWanted.get() && study == null && studyRecording == null) {
            stopCapture();
            return;
        }

        followCapture(deviceId);
        if (study != null && studyRecording == null) {
            startStudyRecording(study);
        }
    }

    /** Has the chunks that come say what is hidden in them, and drops the waiting ones that hide less */
    private void followPrivacy(@Nullable String appKey) {
        sender.follow(appKey, settings());
        String privacy = settings().privacy().toString();
        if (!privacy.equals(followedPrivacy)) {
            followedPrivacy = privacy;
            uploader.keepMaskedAs(settings());
        }
    }

    /** Starts reading the screen, or goes on with a new device ID and the masking the settings ask for */
    private void followCapture(@NonNull DeviceIdentity deviceId) {
        if (!capturing.get()) {
            startCapture();
        }
        SessionReplayOpenChunk open = currentChunk;
        if (open != null && (open.deviceId == null || !deviceId.id.equals(open.deviceId.id))) {
            // a chunk shows one user: the one captured under the device ID before ends here
            seal();
        }
        if (recorder != null && recorder.followTextSettings(settings())) {
            dropFramesWithUnmaskedText();
        } else if (!SessionReplayHiddenScreens.hideAsMuchAs(hiddenScreensUsed, settings().hiddenScreens)) {
            dropFramesWithUnmaskedText();
        }
        hiddenScreensUsed = settings().hiddenScreens;
        if (!bufferWanted.get()) {
            keptChunks.clearKept();
        }
    }

    /**
     * Drops the frames read before more was hidden: the kept chunks, the chunks of the open triggered recordings and
     * the current chunk, which starts again with a keyframe.
     */
    private void dropFramesWithUnmaskedText() {
        host.log().d("[SessionReplayController] more is hidden from now on, the frames read before are dropped, keptChunkCount: [" + keptChunks.keptCount() + "], openRecordingCount: [" + keptChunks.openCount() + "]");
        JSONObject told = settings().told(host.behaviorSettingsTime());
        keptChunks.dropFrames(told);
        if (studyRecording != null) {
            studyRecording.settings = told;
        }
        dropWaiting();
        clicksSince = System.currentTimeMillis();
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
        recorder.followTextSettings(settings());
        hiddenScreensUsed = settings().hiddenScreens;
        hiddenScreens.reset(hidesAtStart);
        lastActivity = System.currentTimeMillis();
        clicksSince = lastActivity;
        host.setRecordingStream(stream);

        beginChunk();
        addToCurrentChunk(currentChunk == null ? null : currentChunk.visibility, System.currentTimeMillis(), 1);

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
        keptChunks.clear();
        dropWaiting();
        host.setRecordingStream(null);
    }

    /** Sends what the open recordings hold: every triggered recording as it is, and the last chunk of a study recording */
    private void closeOpenRecordings() {
        if (!capturing.get()) {
            return;
        }

        isEnding = true;
        sendWaiting();
        seal();
        for (SessionReplayRecording recording : keptChunks.openRecordings()) {
            sendTriggeredRecording(recording);
        }
        isEnding = false;
    }

    // Chunks

    /** Adds an entry to a track of the current chunk, when there is one */
    private static void addToCurrentChunk(@Nullable JSONArray track, Object... values) {
        if (track != null) {
            SessionReplayOpenChunk.addEntry(track, values);
        }
    }

    /** Starts a chunk with the whole screen, so that it plays on its own */
    private void beginChunk() {
        long now = System.currentTimeMillis();
        SessionReplayOpenChunk chunk = SessionReplayOpenChunk.begin(now, host.deviceId(), SessionReplayScreen.describe(context), screens.currentViewName());
        currentChunk = chunk;
        if (recorder != null) {
            recorder.hiddenTouchAt = touches.hiddenTouchAt();
            recorder.hides = hidesNow(now);
            chunk.addFrame(recorder.captureFrame(screens.windowRoots(), true, now));
        }
    }

    /** What the project hides of what is on the screen */
    private int hidesNow(long now) {
        List<SessionReplayHiddenScreens.Rule> rules = settings().hiddenScreens;
        return hiddenScreens.follow(rules, rules.isEmpty() ? Collections.emptyList() : shownNames.of(screens, now), now);
    }

    /**
     * Looks at whether the screen shown now is one the project hides. When it hides more than the one before, what was
     * read since a moment before is dropped, as the screen can have been drawn before the app named it.
     */
    private void followHiddenScreens() {
        SessionReplayOpenChunk chunk = currentChunk;
        if (!capturing.get() || recorder == null || chunk == null) {
            return;
        }
        long now = System.currentTimeMillis();
        int before = recorder.hides;
        recorder.hides = hidesNow(now);
        if (recorder.hides <= before) {
            return;
        }

        host.log().d("[SessionReplayController] the screen is one the project hides, hides: [" + recorder.hides + "]");
        long since = now - SessionReplayHiddenScreens.CHANGE_MS;
        clicksSince = now;
        Set<SessionReplayChunk> recent = keptChunks.all();
        for (WaitingChunks chunks : waiting) {
            recent.addAll(chunks.chunks);
        }
        for (SessionReplayChunk kept : recent) {
            kept.hideSince(since, recorder);
        }
        chunk.dropSince(since);
        if (chunk.frames.isEmpty()) {
            beginChunk();
        } else {
            seal();
        }
    }

    /** Sends chunks, or records clicks: at once, or after a moment while the project hides screens, so that what turns out to show one can still be dropped */
    private void sendSoon(@NonNull List<SessionReplayChunk> chunks, @NonNull Runnable send) {
        if (isEnding || settings().hiddenScreens.isEmpty()) {
            sendWaiting();
            send.run();
            return;
        }
        WaitingChunks later = new WaitingChunks(chunks, send);
        waiting.add(later);
        handler.postDelayed(later, SessionReplayHiddenScreens.CHANGE_MS);
    }

    /** Sends what waits to be sent now */
    private void sendWaiting() {
        for (WaitingChunks chunks : new ArrayList<>(waiting)) {
            handler.removeCallbacks(chunks);
            chunks.run();
        }
    }

    /** Lets go of what waits to be sent */
    private void dropWaiting() {
        for (WaitingChunks chunks : waiting) {
            handler.removeCallbacks(chunks);
        }
        waiting.clear();
    }

    /** Reads the screen into the current chunk, with changes of its size and of the view shown */
    private void onCaptureTick() {
        followHiddenScreens();
        SessionReplayOpenChunk chunk = currentChunk;
        if (!capturing.get() || chunk == null || recorder == null) {
            return;
        }
        if (!Objects.equals(host.appKey(), capturedAppKey)) {
            applyCaptureState();
            return;
        }
        long now = System.currentTimeMillis();
        chunk.follow(now, SessionReplayScreen.describe(context), screens.currentViewName());
        // a chunk that could not start with the whole screen, as no window was shown yet, starts with it now
        recorder.hiddenTouchAt = touches.hiddenTouchAt();
        chunk.addFrame(recorder.captureFrame(screens.windowRoots(), chunk.frames.isEmpty(), now));
    }

    /** Closes the current chunk and starts the next one, after a look at the screen, which more can be hidden of */
    private void sealOnTime() {
        followHiddenScreens();
        seal();
    }

    /** Closes the current chunk and starts the next one */
    private void seal() {
        SessionReplayOpenChunk finished = currentChunk;
        if (!capturing.get() || finished == null || recorder == null) {
            return;
        }

        long sealedAt = System.currentTimeMillis();
        long captureMs = recorder.takeCaptureMs();
        beginChunk();
        SessionReplayChunk chunk = finished.seal(sealedAt, captureMs);
        if (chunk != null) {
            onChunk(chunk);
        }
    }

    /** Hands a sealed chunk to the kept chunks, the open triggered recordings and the study recording */
    private void onChunk(@NonNull SessionReplayChunk chunk) {
        keptChunks.add(chunk, bufferWanted.get(), settings().window);
        SessionReplayRecording recording = studyRecording;
        if (recording != null) {
            sendStudyChunk(recording, chunk);
        }
    }

    /** Sends a chunk of the study recording, and ends the recording when the chunk is its last */
    private void sendStudyChunk(@NonNull final SessionReplayRecording recording, @NonNull final SessionReplayChunk chunk) {
        final String ending = isEnding ? "closed" : isStudyOver ? "study ended" : recording.endingWith(chunk, lastActivity);
        final int sequence = recording.sequence;
        recording.sequence = sequence + 1;
        sendSoon(Collections.singletonList(chunk), new Runnable() {
            @Override public void run() {
                sender.sendChunk(chunk, recording, sequence, ending != null, SessionReplayScreen.describe(context));
            }
        });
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
            sendWaiting();
            stopCapture();
        }
    }

    // Recordings

    /** Records the event that tells the server a recording started */
    private void recordStartOfRecording(@NonNull SessionReplayRecording recording) {
        // the event is placed where the recording starts, which for a triggered one is before now
        host.recordEvent(EVENT_RECORDING_START, recording.startSegmentation(), recording.t0);
    }

    /** Starts a study recording with the limits the study gives */
    private void startStudyRecording(@NonNull JSONObject study) {
        SessionReplayRecording recording = SessionReplayRecording.study(study, stream, currentChunk != null ? currentChunk.t0 : System.currentTimeMillis(), host);
        recording.settings = settings().told(host.behaviorSettingsTime());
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

        sealOnTime();

        long now = System.currentTimeMillis();
        final SessionReplayRecording recording = SessionReplayRecording.triggered(recordingId != null ? recordingId : SessionReplayRules.randomId("r"), stream, type, key, now);
        recording.settings = settings().told(host.behaviorSettingsTime());
        int keptCount = keptChunks.keptCount();
        keptChunks.open(recording, now);
        host.log().d("[SessionReplayController] a recording was triggered, trigger: [" + type + "], recording: [" + recording.id + "], keptChunkCount: [" + keptCount + "]");
        recordStartOfRecording(recording);
        List<SessionReplayClick> clicks = new ArrayList<>();
        for (SessionReplayChunk chunk : recording.chunks) {
            clicks.addAll(chunk.clicks);
        }
        recordClicks(clicks);

        long after = Math.max(0, Math.min(settings().after, settings().maxDuration));
        final int scheduledGeneration = generation;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (scheduledGeneration != generation || !keptChunks.isOpen(recording)) {
                    return;
                }
                sealOnTime();
                sendTriggeredRecording(recording);
            }
        }, after * 1000);

        return recording.id;
    }

    /** Sends a triggered recording, which is then no longer open */
    private void sendTriggeredRecording(@NonNull final SessionReplayRecording recording) {
        keptChunks.close(recording);
        sendSoon(recording.chunks, new Runnable() {
            @Override public void run() {
                sender.sendTriggered(recording, settings().maxBytes, SessionReplayScreen.describe(context));
            }
        });
    }

    // Triggers

    /** Called for an event the app recorded, from any thread */
    void onEventRecorded(@NonNull final String key, @Nullable Map<String, Object> segmentation) {
        final Map<String, Object> values = segmentation != null ? new HashMap<>(segmentation) : null;
        handler.post(new Runnable() {
            @Override public void run() {
                if (capturing.get() && settings().triggersOnEvent(key, values)) {
                    trigger(TRIGGER_EVENT, key, null);
                }
            }
        });
    }

    /** Called when the user reaches a view, from any thread */
    void onViewStarted(@NonNull final String viewName) {
        handler.post(new Runnable() {
            @Override public void run() {
                String before = lastViewName;
                lastViewName = viewName;
                if (!capturing.get() && settings().study == null) {
                    return;
                }
                followHiddenScreens();
                // a study scoped to some screens starts when one of them is reached
                if (studyRecording == null) {
                    // the screen left behind can still be there when recording starts
                    hidesAtStart = before == null ? SessionReplayHiddenScreens.NOTHING : SessionReplayHiddenScreens.hiddenOn(settings().hiddenScreens, Collections.singletonList(before));
                    applyCaptureState();
                    hidesAtStart = SessionReplayHiddenScreens.NOTHING;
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
                if (settings().triggersOnError(isFatal)) {
                    trigger(TRIGGER_CRASH, isFatal ? "fatal" : "nonfatal", null);
                }
            }
        });
    }

    // Touches

    /**
     * Follows a touch the SDK got from a window of the app. Main thread only.
     *
     * @param event the touch
     * @param window the window
     * @return true when the SDK should look for a tap and for rage clicks with it, as what the user does is recorded
     */
    boolean onTouch(@NonNull MotionEvent event, @NonNull Window window) {
        try {
            return handleTouch(event, window);
        } catch (RuntimeException e) {
            host.log().w("[SessionReplayController] a touch could not be read");
            return false;
        }
    }

    /** Adds a touch to the pointer track, and starts again a study recording that ended idle */
    private boolean handleTouch(@NonNull MotionEvent event, @NonNull Window window) {
        if (studyEndedIdle) {
            // a study recording that ended while the user was idle starts again with the next touch
            studyEndedIdle = false;
            applyCaptureState();
        }
        if (!capturing.get()) {
            return false;
        }
        long now = System.currentTimeMillis();
        lastActivity = now;
        followHiddenScreens();
        if (recorder != null && recorder.hides == SessionReplayHiddenScreens.ALL) {
            // where a finger goes can tell what the screen shows
            return false;
        }
        touches.follow(event, window, context.getResources().getDisplayMetrics().density, now);
        SessionReplayRecording study = studyRecording;
        return !touches.isTouchHidden() && (bufferWanted.get() || study != null && study.collectsInteractions());
    }

    /**
     * Keeps a tap the SDK found, with the words the recording shows on what was tapped. Main thread only.
     *
     * @param element the tapped view
     * @param segmentation where it was and on what, as the SDK tells it
     * @param timestamp when, in milliseconds
     * @return the words, or null when the recording shows none
     */
    @Nullable String onTap(@NonNull final View element, @NonNull final Map<String, Object> segmentation, final long timestamp) {
        runGuarded(() -> {
            SessionReplayOpenChunk chunk = currentChunk;
            // while the screen can not be read, the scene read last can show what is hidden since then
            String words = recorder == null || chunk == null || chunk.frames.isEmpty() ? null : recorder.wordsOn(element, fingerX, fingerY);
            if (words != null) {
                segmentation.put("txt", words);
            }
            keepClick(segmentation, timestamp);
        });
        return (String) segmentation.get("txt");
    }

    /**
     * Keeps a rage click the SDK found and does not record itself. One it records leaves now, so it loses its words when they
     * may not be told, or when the screen can still turn out to be hidden. Main thread only.
     *
     * @param segmentation where it was, on what and with which words, as the SDK tells it
     * @param timestamp when its first tap was, in milliseconds
     * @param recordedBySdk whether the SDK records it
     */
    void onRageClick(@NonNull final Map<String, Object> segmentation, final long timestamp, final boolean recordedBySdk) {
        runGuarded(() -> {
            boolean mayBeTold = timestamp >= clicksSince;
            if (!recordedBySdk && mayBeTold) {
                keepClick(segmentation, timestamp);
            } else if (!mayBeTold || !settings().hiddenScreens.isEmpty()) {
                segmentation.remove("txt");
            }
        });
    }

    /** Keeps a click with what the current chunk shows, and records it at once while a recording wants it */
    private void keepClick(@NonNull Map<String, Object> segmentation, long timestamp) {
        SessionReplayOpenChunk chunk = currentChunk;
        if (!capturing.get() || chunk == null || chunk.clicks.size() >= SessionReplayClick.MOST_IN_CHUNK) {
            return;
        }
        SessionReplayClick click = new SessionReplayClick(segmentation, timestamp);
        chunk.clicks.add(click);
        SessionReplayRecording study = studyRecording;
        if (keptChunks.openCount() > 0 || study != null && study.collectsInteractions()) {
            recordClicks(Collections.singletonList(click));
        }
    }

    /** Records the clicks that are not recorded yet, when chunks can be sent and only for the user who made them, in the app they were made in */
    private void recordClicks(@NonNull final List<SessionReplayClick> clicks) {
        final String streamOfUser = stream;
        final String appKey = capturedAppKey;
        sendSoon(Collections.<SessionReplayChunk>emptyList(), () -> {
            if (streamOfUser.equals(stream) && Objects.equals(appKey, host.appKey())) {
                SessionReplayClick.record(clicks, host);
            }
        });
    }
}
