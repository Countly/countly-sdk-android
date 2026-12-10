package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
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
    private static final long POINTER_INTERVAL_MS = 50;
    /** A study recording that reached its maximum duration starts again when the user was active this recently */
    private static final long RECENT_ACTIVITY_MS = 60_000;
    private static final long STUDY_SECONDS_DEFAULT = 300;
    private static final long STUDY_SECONDS_MIN = 60;
    private static final long STUDY_SECONDS_MAX = 4 * 60 * 60;
    private static final int MAX_TRIGGER_KEY_LENGTH = 256;
    private static final int MAX_LABEL_LENGTH = 64;
    private static final int MAX_SELECTOR_LENGTH = 128;
    private static final float TAP_SLOP_DP = 10f;
    private static final int RAGE_TAP_COUNT = 3;
    private static final long RAGE_WINDOW_MS = 1000;
    private static final float RAGE_DISTANCE_DP = 30f;

    private static final int POINTER_TOUCH_START = 3;
    private static final int POINTER_TOUCH_MOVE = 4;
    private static final int POINTER_TOUCH_END = 5;

    private static final String DAY_FILE_NAME = "day";
    private static final String QUEUE_DIRECTORY_NAME = "queue";

    /** The settings recording follows: the defaults with what the server sent on top */
    static final class Settings {
        boolean enabled = true;
        double sampleRate = 1;
        long window = 40;
        long after = 10;
        long maxDuration = 300;
        long maxBytes = 2_000_000;
        long maxPerDay = 10;
        boolean crashFatal = true;
        boolean crashNonfatal = true;
        @NonNull JSONArray events = new JSONArray();
        @NonNull JSONArray views = new JSONArray();
        boolean maskAllText;
        @Nullable JSONObject study;

        /** The settings that apply now: the defaults, with what the behavior settings give in their place */
        @NonNull static Settings resolve(@Nullable JSONObject behaviorSettings, boolean maskAllText, long now) {
            Settings settings = new Settings();
            settings.maskAllText = maskAllText;
            if (behaviorSettings == null) {
                return settings;
            }

            settings.sampleRate = number(behaviorSettings, "rec_sr", settings.sampleRate);
            settings.window = (long) number(behaviorSettings, "rec_w", settings.window);
            settings.after = (long) number(behaviorSettings, "rec_a", settings.after);
            settings.maxDuration = (long) number(behaviorSettings, "rec_md", settings.maxDuration);
            settings.maxBytes = (long) number(behaviorSettings, "rec_mb", settings.maxBytes);
            settings.maxPerDay = (long) number(behaviorSettings, "rec_pd", settings.maxPerDay);
            settings.enabled = flag(behaviorSettings, "rec", settings.enabled);
            settings.crashFatal = flag(behaviorSettings, "rec_tcf", settings.crashFatal);
            settings.crashNonfatal = flag(behaviorSettings, "rec_tcn", settings.crashNonfatal);

            JSONArray events = behaviorSettings.optJSONArray("rec_te");
            if (events != null) {
                settings.events = events;
            }
            JSONArray views = behaviorSettings.optJSONArray("rec_tv");
            if (views != null) {
                settings.views = views;
            }
            if ("strict".equals(behaviorSettings.opt("rec_mask"))) {
                settings.maskAllText = true;
            }

            JSONObject study = behaviorSettings.optJSONObject("rec_st");
            if (study != null && study.opt("id") instanceof String && study.opt("until") instanceof Number && study.optLong("until") > now) {
                settings.study = study;
            }
            return settings;
        }

        /** A number of the behavior settings, or the fallback when it is missing or not a number */
        private static double number(@NonNull JSONObject source, @NonNull String key, double fallback) {
            Object value = source.opt(key);
            return value instanceof Number ? ((Number) value).doubleValue() : fallback;
        }

        /** A flag of the behavior settings, given as a boolean or a number, or the fallback when it is missing */
        private static boolean flag(@NonNull JSONObject source, @NonNull String key, boolean fallback) {
            Object value = source.opt(key);
            if (value instanceof Boolean) {
                return (Boolean) value;
            }
            return value instanceof Number ? ((Number) value).doubleValue() != 0 : fallback;
        }
    }

    /** A stretch of a few seconds of the screen that plays on its own */
    private static final class Chunk {
        long t0;
        long t1;
        @Nullable String deviceId;
        JSONObject screen;
        JSONObject overlay;
        // the frames are packed and measured on the pack thread, the first time they are sent
        @Nullable List<List<Object>> frames;
        long captureMs;
        @Nullable JSONObject data;
        boolean isPacked;
        int dataBytes = -1;

        /** The packed frames, or null when they could not be packed. Pack thread only. */
        @Nullable JSONObject data() {
            if (!isPacked && frames != null) {
                isPacked = true;
                try {
                    data = SessionReplayRecorder.packChunk(frames, captureMs);
                } catch (JSONException e) {
                    data = null;
                }
                frames = null;
            }
            return data;
        }

        /** The size of the packed frames when written out. Pack thread only. */
        int dataBytes() {
            if (dataBytes < 0) {
                JSONObject packed = data();
                dataBytes = packed != null ? packed.toString().length() : 0;
            }
            return dataBytes;
        }
    }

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
        final List<Chunk> chunks = new ArrayList<>();
    }

    private static final class Tap {
        final long time;
        final float x;
        final float y;

        Tap(long time, float x, float y) {
            this.time = time;
            this.x = x;
            this.y = y;
        }
    }

    private final Context context;
    private final SessionReplayHost host;
    private final ScreenSource screens;
    private final File directory;
    private final SessionReplayUploader uploader;
    private final Handler handler;
    private final ExecutorService packExecutor;
    private final boolean maskAllTextByDeveloper;
    private final String stream;
    private final Object dayLock = new Object();
    // the count of the day lives here; its file only carries it to the next start, read and written on the pack thread
    @Nullable private String countedDay;
    private int countOfDay;

    private boolean isStopped;
    private boolean isForeground;
    // read also off the main thread, by sendRecording
    private volatile boolean isCapturing;
    private volatile boolean isBufferWanted;
    private boolean isEnding;
    private boolean studyEndedIdle;
    private boolean isShutDown;
    @NonNull private volatile Settings settings = new Settings();
    @Nullable private SessionReplayRecorder recorder;
    @Nullable private OpenChunk currentChunk;
    private final List<Chunk> buffer = new ArrayList<>();
    private final List<Recording> triggeredRecordings = new ArrayList<>();
    @Nullable private Recording studyRecording;
    @Nullable private String lastLocation;
    private final Point lastScreenSize = new Point();
    private long lastActivity;
    private long lastPointerMove;
    private int generation;

    // the one finger that is followed, and where it went down
    private int trackedPointerId = -1;
    @Nullable private WeakReference<View> trackedTouchView;
    private float trackedStartX;
    private float trackedStartY;
    private final List<Tap> recentTaps = new ArrayList<>();
    private boolean rageReported;
    private final List<WeakReference<Window>> watchedWindows = new ArrayList<>();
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
            if (!isCapturing) {
                return;
            }
            onCaptureTick();
            handler.postDelayed(this, CAPTURE_INTERVAL_MS);
        }
    };

    private final Runnable sealTick = new Runnable() {
        @Override public void run() {
            if (!isCapturing) {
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
        this.directory = directory;
        this.maskAllTextByDeveloper = maskAllText;
        this.handler = new Handler(Looper.getMainLooper());
        this.packExecutor = Executors.newSingleThreadExecutor();
        this.stream = randomId("s");
        this.uploader = new SessionReplayUploader(new File(directory, QUEUE_DIRECTORY_NAME), host);
        packExecutor.execute(new Runnable() {
            @Override public void run() {
                readStoredDayCount();
            }
        });
    }

    // Helpers without state

    /** A new random ID that starts with the given prefix */
    @NonNull static String randomId(@NonNull String prefix) {
        SecureRandom random = new SecureRandom();
        StringBuilder identifier = new StringBuilder(prefix);
        for (int index = 0; index < 3; index++) {
            identifier.append(String.format(Locale.US, "%08x", random.nextInt()));
        }
        return identifier.toString();
    }

    /** A number from 0 up to 1 that is always the same for a device ID, to decide whether a device is in a sample */
    static double sampleUnit(@NonNull String deviceId) {
        int hash = 0x811C9DC5;
        for (int index = 0; index < deviceId.length(); index++) {
            hash ^= deviceId.charAt(index);
            hash *= 16777619;
        }
        return (hash & 0xFFFFFFFFL) / 4294967296.0;
    }

    /** Whether a name matches a pattern in which "*" stands for any text */
    static boolean matchesScopePattern(@NonNull String name, @NonNull String pattern) {
        StringBuilder expression = new StringBuilder();
        String[] parts = pattern.split("\\*", -1);
        for (int index = 0; index < parts.length; index++) {
            if (index > 0) {
                expression.append(".*");
            }
            expression.append(Pattern.quote(parts[index]));
        }
        return Pattern.compile(expression.toString(), Pattern.DOTALL).matcher(name).matches();
    }

    /** Whether two values are equal, numbers by their value whatever their type */
    private static boolean valuesEqual(@Nullable Object value, @Nullable Object other) {
        if (value instanceof Number && other instanceof Number) {
            return ((Number) value).doubleValue() == ((Number) other).doubleValue();
        }
        return value != null && value.equals(other);
    }

    /** Whether a value meets a condition of a trigger rule: a value it equals, or an object of operators it all meets */
    static boolean matchesCondition(@Nullable Object value, @Nullable Object condition) {
        if (!(condition instanceof JSONObject)) {
            return valuesEqual(value, condition);
        }

        JSONObject operators = (JSONObject) condition;
        Iterator<String> names = operators.keys();
        while (names.hasNext()) {
            String operator = names.next();
            Object operand = operators.opt(operator);
            if ("$eq".equals(operator)) {
                if (!valuesEqual(value, operand)) {
                    return false;
                }
            } else if ("$ne".equals(operator)) {
                if (valuesEqual(value, operand)) {
                    return false;
                }
            } else if ("$lt".equals(operator) || "$lte".equals(operator) || "$gt".equals(operator) || "$gte".equals(operator)) {
                if (!(value instanceof Number) || !(operand instanceof Number)) {
                    return false;
                }
                int order = Double.compare(((Number) value).doubleValue(), ((Number) operand).doubleValue());
                boolean matches = ("$lt".equals(operator) && order < 0) || ("$lte".equals(operator) && order <= 0) || ("$gt".equals(operator) && order > 0) || ("$gte".equals(operator) && order >= 0);
                if (!matches) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    /** Whether an event is one a trigger rule names: an event key, or a key with conditions on the segmentation */
    static boolean eventMatchesRule(@NonNull String key, @Nullable Map<String, Object> segmentation, @Nullable Object rule) {
        if (rule instanceof String) {
            return key.equals(rule);
        }
        if (!(rule instanceof JSONObject) || !key.equals(((JSONObject) rule).opt("key"))) {
            return false;
        }

        Object conditions = ((JSONObject) rule).opt("sg");
        if (conditions == null) {
            return true;
        }
        if (!(conditions instanceof JSONObject)) {
            return false;
        }

        Iterator<String> names = ((JSONObject) conditions).keys();
        while (names.hasNext()) {
            String name = names.next();
            Object value = segmentation != null ? segmentation.get(name) : null;
            if (value == null || !matchesCondition(value, ((JSONObject) conditions).opt(name))) {
                return false;
            }
        }
        return true;
    }

    /** Whether a list holds a text */
    private static boolean contains(@NonNull JSONArray list, @NonNull String value) {
        for (int index = 0; index < list.length(); index++) {
            if (value.equals(list.opt(index))) {
                return true;
            }
        }
        return false;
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
                unwatchTouches();
                handler.removeCallbacksAndMessages(null);
                if (removeChunks) {
                    forgetDayCount();
                }
                packExecutor.shutdown();
                uploader.stop(removeChunks);
            }
        });
    }

    /** Forgets the count of the day, and deletes the stored one on the pack thread */
    private void forgetDayCount() {
        synchronized (dayLock) {
            countedDay = null;
            countOfDay = 0;
        }
        try {
            packExecutor.execute(new Runnable() {
                @Override public void run() {
                    deleteDayCount();
                }
            });
        } catch (RuntimeException ignored) {
            // recording was shut down before, and the stored count stays
        }
    }

    /** Deletes the file of the daily count. Pack thread only. */
    private void deleteDayCount() {
        File file = new File(directory, DAY_FILE_NAME);
        if (file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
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
                if (!isCapturing) {
                    return;
                }

                addOverlayEntry(currentChunk != null ? currentChunk.visibility : null, System.currentTimeMillis(), 0);
                closeOpenRecordings();
                handler.removeCallbacks(captureTick);
                handler.removeCallbacks(sealTick);
                isCapturing = false;
                currentChunk = null;
                releaseRecorder();
                studyRecording = null;
                host.setRecordingStream(null);
            }
        });
    }

    boolean isCapturing() {
        return isCapturing;
    }

    /** The study this user records for now: the one the server answered with, when the screen is in its scope */
    @Nullable private JSONObject studyInScope() {
        JSONObject study = settings.study;
        JSONArray scope = study != null ? study.optJSONArray("scope") : null;
        if (study == null || scope == null || scope.length() == 0) {
            return study;
        }

        String viewName = screens.currentViewName();
        for (int index = 0; index < scope.length(); index++) {
            Object pattern = scope.opt(index);
            if (pattern instanceof String && matchesScopePattern(viewName, (String) pattern)) {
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

        settings = Settings.resolve(host.behaviorSettings(), maskAllTextByDeveloper, System.currentTimeMillis());

        String deviceId = host.deviceId();
        boolean isAllowed = !isStopped && isForeground && host.isRecordingAllowed() && deviceId != null && !deviceId.isEmpty();
        if (!isAllowed) {
            stopCapture();
            return;
        }

        isBufferWanted = settings.enabled && sampleUnit(deviceId) < settings.sampleRate;
        JSONObject study = studyEndedIdle ? null : studyInScope();
        if (!isBufferWanted && study == null && studyRecording == null) {
            stopCapture();
            return;
        }

        if (!isCapturing) {
            startCapture();
        }
        OpenChunk open = currentChunk;
        if (open != null && !deviceId.equals(open.deviceId)) {
            // a chunk shows one user: the one captured under the device ID before ends here
            seal();
        }

        if (recorder != null) {
            if (settings.maskAllText && !recorder.maskAllText) {
                dropFramesWithUnmaskedText();
            }
            recorder.maskAllText = settings.maskAllText;
        }
        if (!isBufferWanted) {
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
        host.log().d("[SessionReplayController] recording the screen starts, bufferWanted: [" + isBufferWanted + "], study: [" + (settings.study != null) + "]");

        isCapturing = true;
        isEnding = false;
        generation++;
        recorder = new SessionReplayRecorder();
        recorder.maskAllText = settings.maskAllText;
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
        if (isCapturing) {
            host.log().d("[SessionReplayController] recording the screen stops");
        }

        isCapturing = false;
        generation++;
        handler.removeCallbacks(captureTick);
        handler.removeCallbacks(sealTick);
        releaseRecorder();
        currentChunk = null;
        studyRecording = null;
        buffer.clear();
        triggeredRecordings.clear();
        recentTaps.clear();
        host.setRecordingStream(null);
    }

    /** Sends what the open recordings hold: every triggered recording as it is, and the last chunk of a study recording */
    private void closeOpenRecordings() {
        if (!isCapturing) {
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
        if (!isCapturing || chunk == null || recorder == null) {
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
        if (!isCapturing || finished == null || recorder == null) {
            return;
        }

        long sealedAt = System.currentTimeMillis();
        long captureMs = recorder.takeCaptureMs();
        beginChunk();
        if (finished.frames.isEmpty()) {
            return;
        }

        try {
            Chunk chunk = new Chunk();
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
    private void onChunk(@NonNull Chunk chunk) {
        if (isBufferWanted) {
            buffer.add(chunk);
            // the chunk that reaches past the start of the window is kept whole
            long windowStart = chunk.t1 - settings.window * 1000;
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
        } else if (!isBufferWanted && !isEnding) {
            stopCapture();
        }
    }

    /** Why a study recording ends with this chunk, or null when it goes on */
    @Nullable private String endOfStudyRecording(@NonNull Recording recording, @NonNull Chunk chunk) {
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
        recording.id = randomId("r");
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

    /** Today as the limit of a day counts days, in UTC */
    @NonNull private static String today() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    /** How many recordings triggered today were made. Can be called on any thread. */
    private int recordingsMadeToday() {
        String today = today();
        synchronized (dayLock) {
            return today.equals(countedDay) ? countOfDay : 0;
        }
    }

    /** Counts a recording against the limit of a day, and says whether one more may be made today */
    private boolean takeDailyRecording() {
        String today = today();
        synchronized (dayLock) {
            if (!today.equals(countedDay)) {
                countedDay = today;
                countOfDay = 0;
            }
            if (countOfDay >= settings.maxPerDay) {
                return false;
            }
            countOfDay++;
        }

        try {
            packExecutor.execute(new Runnable() {
                @Override public void run() {
                    storeDayCount();
                }
            });
        } catch (RuntimeException ignored) {
            // recording was shut down, only the count of the day is not kept
        }
        return true;
    }

    /** Adds the count the last start stored for today to the recordings counted since. Runs on the pack thread. */
    private void readStoredDayCount() {
        String today = today();
        int stored = 0;
        File file = new File(directory, DAY_FILE_NAME);
        try {
            if (file.isFile()) {
                FileInputStream input = new FileInputStream(file);
                byte[] content = new byte[64];
                int read = input.read(content);
                input.close();
                String[] parts = read > 0 ? new String(content, 0, read, "UTF-8").split(":") : new String[0];
                if (parts.length == 2 && today.equals(parts[0])) {
                    stored = Integer.parseInt(parts[1]);
                }
            }
        } catch (Exception ignored) {
            // a day that can not be read counts as a day without recordings
        }

        synchronized (dayLock) {
            if (!today.equals(countedDay)) {
                countedDay = today;
                countOfDay = 0;
            }
            countOfDay += stored;
        }
    }

    /** Stores the count of the day for the next start. Runs on the pack thread. */
    private void storeDayCount() {
        String day;
        int count;
        synchronized (dayLock) {
            day = countedDay;
            count = countOfDay;
        }
        if (day == null) {
            return;
        }

        File file = new File(directory, DAY_FILE_NAME);
        try {
            if (directory.isDirectory() || directory.mkdirs()) {
                FileOutputStream output = new FileOutputStream(file);
                output.write((day + ":" + count).getBytes("UTF-8"));
                output.close();
            }
        } catch (Exception ignored) {
            // the recording is made, only the count of the day is not kept
        }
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
        if (!isCapturing || !isBufferWanted || recordingsMadeToday() >= settings.maxPerDay) {
            host.log().d("[SessionReplayController] no recording is made, the screen is not being kept or the daily limit is reached");
            return null;
        }

        final String recordingId = randomId("r");
        handler.post(new Runnable() {
            @Override public void run() {
                trigger(TRIGGER_API, key, recordingId);
            }
        });
        return recordingId;
    }

    /** Makes a recording of the last seconds, which goes on for a while and is then sent, under the given ID or a new one. Main thread only. */
    @Nullable private String trigger(@NonNull String type, @Nullable String key, @Nullable String recordingId) {
        if (!isCapturing || !isBufferWanted) {
            host.log().d("[SessionReplayController] no recording is made, the screen is not being kept, trigger: [" + type + "]");
            return null;
        }
        if (!takeDailyRecording()) {
            host.log().d("[SessionReplayController] no recording is made, the daily limit is reached, trigger: [" + type + "]");
            return null;
        }

        seal();

        long now = System.currentTimeMillis();
        final Recording recording = new Recording();
        recording.id = recordingId != null ? recordingId : randomId("r");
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

        long after = Math.max(0, Math.min(settings.after, settings.maxDuration));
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

        final List<Chunk> chunks = new ArrayList<>(recording.chunks);
        final JSONObject meta = meta(recording);
        if (chunks.isEmpty() || meta == null) {
            return;
        }
        final String recordingId = recording.id;
        final String deviceIdNow = host.deviceId();
        final long maxBytes = settings.maxBytes;
        onPackThread(new Runnable() {
            @Override public void run() {
                List<Chunk> kept = newestChunksWithin(chunks, maxBytes);
                long t0 = kept.get(0).t0;
                for (int index = 0; index < kept.size(); index++) {
                    writeChunk(kept.get(index), recordingId, meta, t0, deviceIdNow, index, index == kept.size() - 1);
                }
            }
        });
    }

    /** The newest chunks whose data fits in the size limit, at least the newest one. Pack thread only. */
    @NonNull private static List<Chunk> newestChunksWithin(@NonNull List<Chunk> chunks, long maxBytes) {
        long total = 0;
        int first = chunks.size();
        while (first > 0) {
            int bytes = chunks.get(first - 1).dataBytes();
            if (first < chunks.size() && total + bytes > maxBytes) {
                break;
            }
            total += bytes;
            first--;
        }
        return chunks.subList(first, chunks.size());
    }

    /** Sends one chunk of a study recording */
    private void sendChunk(@NonNull final Chunk chunk, @NonNull Recording recording, final int sequence, final boolean isFinal) {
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
            meta.put("recorder", recorderInfo());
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

    /** The name and version of the recorder that wrote the chunks */
    @NonNull private static JSONObject recorderInfo() throws JSONException {
        JSONObject recorderInfo = new JSONObject();
        recorderInfo.put("name", SessionReplayRecorder.RECORDER_NAME);
        recorderInfo.put("version", SessionReplayRecorder.RECORDER_VERSION);
        return recorderInfo;
    }

    /** Packs a chunk into its envelope and hands it to the uploader. Pack thread only. */
    private void writeChunk(@NonNull Chunk chunk, @NonNull String recordingId, @NonNull JSONObject meta, long t0, @Nullable String deviceIdNow, int sequence, boolean isFinal) {
        JSONObject data = chunk.data();
        String metaText;
        byte[] packed = null;
        if (data != null) {
            try {
                meta.put("t0", t0);
                metaText = meta.toString();
                JSONObject envelope = new JSONObject();
                envelope.put("v", 1);
                envelope.put("rid", recordingId);
                envelope.put("stream", stream);
                envelope.put("seq", sequence);
                envelope.put("format", SessionReplayRecorder.FORMAT);
                envelope.put("recorder", recorderInfo());
                envelope.put("t0", chunk.t0);
                envelope.put("t1", chunk.t1);
                envelope.put("keyframe", true);
                envelope.put("screen", chunk.screen);
                envelope.put("overlay", chunk.overlay);
                envelope.put("data", data);
                packed = gzip(envelope.toString());
            } catch (JSONException e) {
                metaText = null;
            }
        } else {
            metaText = null;
        }
        if (packed == null || metaText == null) {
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

    /** The text compressed with gzip, or null when it could not be */
    @Nullable private static byte[] gzip(@NonNull String text) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            GZIPOutputStream output = new GZIPOutputStream(bytes);
            output.write(text.getBytes("UTF-8"));
            output.close();
            return bytes.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    // Triggers

    /** Called for an event the app recorded, from any thread */
    void onEventRecorded(@NonNull final String key, @Nullable Map<String, Object> segmentation) {
        final Map<String, Object> values = segmentation != null ? new HashMap<>(segmentation) : null;
        handler.post(new Runnable() {
            @Override public void run() {
                if (!isCapturing) {
                    return;
                }
                for (int index = 0; index < settings.events.length(); index++) {
                    if (eventMatchesRule(key, values, settings.events.opt(index))) {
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
                if (!isCapturing && settings.study == null) {
                    return;
                }
                // a study scoped to some screens starts when one of them is reached
                if (studyRecording == null) {
                    applyCaptureState();
                }
                if (contains(settings.views, viewName)) {
                    trigger(TRIGGER_VIEW, viewName, null);
                }
            }
        });
    }

    /** Called for an error the running app recorded, from any thread */
    void onErrorRecorded(final boolean isFatal) {
        handler.post(new Runnable() {
            @Override public void run() {
                if (isFatal ? settings.crashFatal : settings.crashNonfatal) {
                    trigger(TRIGGER_CRASH, isFatal ? "fatal" : "nonfatal", null);
                }
            }
        });
    }

    // Touches

    /** Follows the touches a window gets, through the callback every window hands its input to */
    private void watchTouches(@Nullable Window window) {
        if (window == null) {
            return;
        }
        if (!WindowTouchCallback.watch(window, touchListener)) {
            host.log().w("[SessionReplayController] the touches of a window can not be followed");
            return;
        }
        for (WeakReference<Window> watched : watchedWindows) {
            if (watched.get() == window) {
                return;
            }
        }
        watchedWindows.add(new WeakReference<>(window));
    }

    /** Stops following the touches of every window this recording followed */
    private void unwatchTouches() {
        for (WeakReference<Window> watched : watchedWindows) {
            Window window = watched.get();
            if (window != null) {
                WindowTouchCallback.unwatch(window, touchListener);
            }
        }
        watchedWindows.clear();
    }

    /** Adds a touch to the pointer track and records a tap, and starts again a study recording that ended idle */
    private void handleTouch(@NonNull MotionEvent event, @Nullable Window window) {
        long now = System.currentTimeMillis();
        if (studyEndedIdle) {
            // a study recording that ended while the user was idle starts again with the next touch
            studyEndedIdle = false;
            applyCaptureState();
        }
        if (!isCapturing) {
            return;
        }
        lastActivity = now;

        float density = context.getResources().getDisplayMetrics().density;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            trackedPointerId = event.getPointerId(0);
            trackedStartX = event.getRawX() / density;
            trackedStartY = event.getRawY() / density;
            View target = window != null ? viewAt(window.getDecorView(), event.getRawX(), event.getRawY()) : null;
            trackedTouchView = target != null ? new WeakReference<>(target) : null;
            addPointer(trackedStartX, trackedStartY, POINTER_TOUCH_START, now);
            return;
        }

        int pointerIndex = event.findPointerIndex(trackedPointerId);
        if (trackedPointerId < 0 || pointerIndex < 0) {
            return;
        }

        float x = rawX(event, pointerIndex) / density;
        float y = rawY(event, pointerIndex) / density;
        if (action == MotionEvent.ACTION_MOVE) {
            if (now - lastPointerMove >= POINTER_INTERVAL_MS) {
                lastPointerMove = now;
                addPointer(x, y, POINTER_TOUCH_MOVE, now);
            }
            return;
        }

        boolean lifted = action == MotionEvent.ACTION_UP || (action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == pointerIndex);
        if (!lifted && action != MotionEvent.ACTION_CANCEL) {
            return;
        }

        addPointer(x, y, POINTER_TOUCH_END, now);
        boolean isTap = lifted && Math.hypot(x - trackedStartX, y - trackedStartY) <= TAP_SLOP_DP;
        View target = trackedTouchView != null ? trackedTouchView.get() : null;
        trackedPointerId = -1;
        trackedTouchView = null;
        if (isTap) {
            recordTap(x, y, target, now);
        }
    }

    /** Where a pointer is across the screen, also before Android 10 where only the first pointer gives it */
    private static float rawX(@NonNull MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return event.getRawX(pointerIndex);
        }
        return event.getRawX() - event.getX() + event.getX(pointerIndex);
    }

    /** Where a pointer is down the screen, also before Android 10 where only the first pointer gives it */
    private static float rawY(@NonNull MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return event.getRawY(pointerIndex);
        }
        return event.getRawY() - event.getY() + event.getY(pointerIndex);
    }

    /** Adds a pointer position to the current chunk */
    private void addPointer(float x, float y, int kind, long timestamp) {
        addOverlayEntry(currentChunk != null ? currentChunk.pointer : null, timestamp, Math.round(x), Math.round(y), kind);
    }

    /** The topmost view that is shown at a place on the screen */
    @Nullable private static View viewAt(@NonNull View view, float screenX, float screenY) {
        if (view.getVisibility() != View.VISIBLE) {
            return null;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        if (screenX < location[0] || screenY < location[1] || screenX >= location[0] + view.getWidth() || screenY >= location[1] + view.getHeight()) {
            return null;
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = group.getChildCount() - 1; index >= 0; index--) {
                View child = group.getChildAt(index);
                View found = child != null ? viewAt(child, screenX, screenY) : null;
                if (found != null) {
                    return found;
                }
            }
        }
        return view;
    }

    /** The control a touch on a view means: the nearest view above it that reacts to a click */
    @NonNull private static View actionTargetOf(@NonNull View view) {
        View current = view;
        while (current != null) {
            if (current.isClickable()) {
                return current;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return view;
    }

    /** The name of the resource ID of a view, or null when it has none */
    @Nullable private static String idNameOf(@NonNull View view) {
        if (view.getId() == View.NO_ID) {
            return null;
        }
        try {
            return view.getResources().getResourceEntryName(view.getId());
        } catch (Exception e) {
            return null;
        }
    }

    /** A selector of a view from its class and ID and those of up to two views above it */
    @NonNull private static String selectorOf(@NonNull View view) {
        List<String> parts = new ArrayList<>();
        View current = view;
        for (int level = 0; level < 3 && current != null; level++) {
            String name = current.getClass().getSimpleName();
            String idName = idNameOf(current);
            if (idName != null) {
                parts.add(0, name + "#" + idName);
                break;
            }
            parts.add(0, name);
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }

        StringBuilder selector = new StringBuilder();
        for (String part : parts) {
            if (selector.length() > 0) {
                selector.append(" > ");
            }
            selector.append(part);
        }
        return SessionReplayRecorder.cutTo(selector, MAX_SELECTOR_LENGTH);
    }

    /** The visible label of a control, never what a user typed, and nothing where the recording hides text */
    @Nullable private String labelOf(@NonNull View view) {
        if (settings.maskAllText || SessionReplayRecorder.isViewMasked(view) || SessionReplayRecorder.holdsHiddenContent(view)) {
            return null;
        }

        CharSequence label = view instanceof TextView ? ((TextView) view).getText() : null;
        if (label == null || label.length() == 0) {
            label = view.getContentDescription();
        }
        if (label == null) {
            return null;
        }

        String text = label.toString().split("\n", 2)[0].trim();
        if (text.isEmpty()) {
            return null;
        }
        return SessionReplayRecorder.cutTo(text, MAX_LABEL_LENGTH);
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
            View target = actionTargetOf(view);
            segmentation.put("sel", selectorOf(target));
            segmentation.put("tag", target.getClass().getSimpleName());
            String label = labelOf(target);
            if (label != null) {
                segmentation.put("txt", label);
            }
            int nodeId = recorder != null ? recorder.nodeIdForView(target) : 0;
            if (nodeId != 0) {
                segmentation.put("nid", nodeId);
            }
        }
        host.recordEvent(EVENT_ACTION, new HashMap<>(segmentation), timestamp);

        // several fast taps on one spot are reported once more, as a sign that nothing seemed to happen
        Tap first = recentTaps.isEmpty() ? null : recentTaps.get(0);
        boolean continuesBurst = first != null && timestamp - recentTaps.get(recentTaps.size() - 1).time <= RAGE_WINDOW_MS && Math.abs(x - first.x) <= RAGE_DISTANCE_DP
            && Math.abs(y - first.y) <= RAGE_DISTANCE_DP;
        if (!continuesBurst) {
            recentTaps.clear();
            rageReported = false;
        }

        recentTaps.add(new Tap(timestamp, x, y));
        while (!recentTaps.isEmpty() && timestamp - recentTaps.get(0).time > RAGE_WINDOW_MS) {
            recentTaps.remove(0);
        }

        if (recentTaps.size() >= RAGE_TAP_COUNT && !rageReported) {
            rageReported = true;
            segmentation.put("type", "rage_click");
            host.recordEvent(EVENT_ACTION, segmentation, timestamp);
        }
    }
}
