package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.View;
import android.view.inspector.WindowInspector;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Connects Session Replay to the rest of the SDK: consent, the SDK behavior settings, the app's activities, events and
 * the request queue. Recording itself is in {@link SessionReplayController}, {@link SessionReplayRecorder} and
 * {@link SessionReplayUploader}, which reach the SDK only through {@link SessionReplayHost}.
 */
public class ModuleSessionReplay extends ModuleBase {
    private static final String DIRECTORY_NAME = "countly_session_replay";

    final SessionReplay sessionReplayInterface;
    @Nullable SessionReplayController controller;
    private final Context context;
    @Nullable private WeakReference<Activity> resumedActivity;
    private volatile boolean clearStoredDataOnHalt;

    ModuleSessionReplay(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleSessionReplay] Initialising, enabled: [" + config.sessionReplay.sessionReplayEnabled + "]");

        context = config.context != null ? config.context : cly.context_;
        sessionReplayInterface = new SessionReplay();
        if (config.sessionReplay.sessionReplayEnabled && context != null) {
            String namespace = cly.storageNamespace_ == null || cly.storageNamespace_.isEmpty() ? "" : "_" + cly.storageNamespace_;
            File directory = new File(context.getFilesDir(), DIRECTORY_NAME + namespace);
            controller = new SessionReplayController(context, new Host(), directory, config.sessionReplay.textMaskingEnabled);
        }
    }

    // Lifecycle

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        if (controller != null) {
            controller.ensureCapture();
        }
    }

    /** Whether the chunks that wait to be sent are deleted when this module is halted: for halt() and not for stop() */
    void setClearStoredDataOnHalt(boolean clearStoredData) {
        clearStoredDataOnHalt = clearStoredData;
    }

    @Override
    void halt() {
        if (controller != null) {
            controller.shutdown(clearStoredDataOnHalt);
            controller = null;
        }
        resumedActivity = null;
    }

    @Override
    void onInitialActivitySeeded(@NonNull Activity activity) {
        activityShown(activity);
    }

    @Override
    void callbackOnActivityResumed(Activity activity) {
        if (activity != null) {
            activityShown(activity);
        }
    }

    @Override
    void callbackOnActivityStopped(Activity activity) {
        Activity resumed = resumedActivity != null ? resumedActivity.get() : null;
        // when another activity of the app took over, it was resumed before this one stopped
        if (activity != null && activity == resumed) {
            resumedActivity = null;
            if (controller != null) {
                controller.onAppBackgrounded();
            }
        }
    }

    @Override
    void onActivityDestroyed(@NonNull Activity activity) {
        if (resumedActivity != null && resumedActivity.get() == activity) {
            resumedActivity = null;
        }
    }

    private void activityShown(@NonNull Activity activity) {
        resumedActivity = new WeakReference<>(activity);
        if (controller != null) {
            controller.onActivityResumed(activity);
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (controller != null && consentChangeDelta.contains(Countly.CountlyFeatureNames.sessionReplay)) {
            controller.onConsentChanged(newConsent);
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        if (controller != null) {
            controller.ensureCapture();
        }
    }

    @Override
    void deviceIdChanged(boolean withoutMerge) {
        if (controller != null) {
            controller.ensureCapture();
        }
    }

    // What the SDK records

    void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation) {
        if (controller != null) {
            controller.onEventRecorded(key, segmentation);
        }
    }

    void onViewStarted(@NonNull String viewName) {
        if (controller != null) {
            controller.onViewStarted(viewName);
        }
    }

    void onErrorRecorded(boolean isFatal) {
        if (controller != null) {
            controller.onErrorRecorded(isFatal);
        }
    }

    /** What Session Replay needs from the SDK around it. Not part of the public API. */
    private final class Host implements SessionReplayHost {

        @Override public boolean isRecordingAllowed() {
            return consentProvider.getConsent(Countly.CountlyFeatureNames.sessionReplay) && configProvider.getTrackingEnabled() && deviceId() != null;
        }

        @Override @Nullable public JSONObject behaviorSettings() {
            ModuleConfiguration configurationModule = _cly.moduleConfiguration;
            return configurationModule != null ? configurationModule.sessionReplaySettings : null;
        }

        @Override @NonNull public List<View> windowRoots() {
            List<View> roots = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // every window of the app, dialogs and menus too, in the order they were added
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (root != null && root.isAttachedToWindow() && root.getWindowVisibility() == View.VISIBLE && root.getVisibility() == View.VISIBLE) {
                        roots.add(root);
                    }
                }
                return roots;
            }

            Activity activity = resumedActivity != null ? resumedActivity.get() : null;
            if (activity != null && activity.getWindow() != null) {
                roots.add(activity.getWindow().getDecorView());
            }
            return roots;
        }

        @Override @NonNull public String currentViewName() {
            ModuleViews viewsModule = _cly.moduleViews;
            String name = viewsModule != null ? viewsModule.currentViewName : null;
            if (name != null && !name.isEmpty()) {
                return name;
            }
            Activity activity = resumedActivity != null ? resumedActivity.get() : null;
            return activity != null ? activity.getClass().getSimpleName() : "";
        }

        @Override public void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs) {
            if (!consentProvider.getConsent(Countly.CountlyFeatureNames.sessionReplay)) {
                return;
            }

            EventQueueProvider eventQueue = _cly.config_ != null ? _cly.config_.eventQueueProvider : null;
            SafeIDGenerator idGenerator = _cly.config_ != null ? _cly.config_.safeEventIDGenerator : null;
            if (eventQueue == null || idGenerator == null) {
                return;
            }

            UtilsTime.Instant instant = UtilsTime.Instant.get(Math.max(0, timestampMs));
            eventQueue.recordEventToEventQueue(key, segmentation, 1, 0, 0, instant.timestampMs, instant.hour, instant.dow, idGenerator.GenerateValue(), null, viewIdProvider.getCurrentViewId(), null);
            ModuleRequestQueue requestQueueModule = _cly.moduleRequestQueue;
            if (requestQueueModule != null) {
                requestQueueModule.sendEventsIfNeeded(false);
            }
        }

        @Override public void onStreamChanged(@Nullable String stream) {
            ConnectionQueue connectionQueue = _cly.connectionQueue_;
            if (connectionQueue != null) {
                connectionQueue.recordingStreamId = stream;
            }
        }

        @Override @NonNull public JSONObject recordingInfo() {
            JSONObject info = new JSONObject();
            try {
                JSONObject sdk = new JSONObject();
                sdk.put("name", _cly.COUNTLY_SDK_NAME);
                sdk.put("version", _cly.COUNTLY_SDK_VERSION_STRING);
                info.put("sdk", sdk);

                String appVersion = context != null ? deviceInfo.mp.getAppVersion(context) : null;
                if (appVersion != null && !appVersion.isEmpty()) {
                    info.put("app_version", appVersion);
                }

                JSONObject device = new JSONObject();
                device.put("os", deviceInfo.mp.getOS());
                device.put("os_version", deviceInfo.mp.getOSVersion());
                device.put("model", deviceInfo.mp.getDevice());
                info.put("device", device);
            } catch (JSONException e) {
                L.w("[ModuleSessionReplay] recordingInfo, the details of the recording could not be put together");
            }
            return info;
        }

        @Override @Nullable public String serverUrl() {
            return baseInfoProvider.getServerURL();
        }

        @Override @Nullable public String appKey() {
            return baseInfoProvider.getAppKey();
        }

        @Override @Nullable public String deviceId() {
            if (deviceIdProvider.isTemporaryIdEnabled()) {
                return null;
            }
            String deviceId = deviceIdProvider.getDeviceId();
            return deviceId == null || deviceId.isEmpty() ? null : deviceId;
        }

        @Override public boolean isNetworkingAllowed() {
            return configProvider.getNetworkingEnabled();
        }

        @Override @NonNull public HttpURLConnection openConnection(@NonNull URL url) throws IOException {
            return requestQueueProvider.createConnectionProcessor().openConnection(url);
        }

        @Override public void logDebug(@NonNull String message) {
            L.d(message);
        }

        @Override public void logWarning(@NonNull String message) {
            L.w(message);
        }
    }

    public class SessionReplay {
        /**
         * Lets Session Replay record again after {@link #stop()}. It records by itself after the SDK starts, so this
         * is only needed after a stop call.
         *
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void start() {
            L.i("[SessionReplay] Calling 'start'");
            SessionReplayController current = controller;
            if (current == null) {
                logNotEnabled("start");
                return;
            }
            current.start();
        }

        /**
         * Stops recording until {@link #start()} is called. Recordings in progress are closed and sent.
         *
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void stop() {
            L.i("[SessionReplay] Calling 'stop'");
            SessionReplayController current = controller;
            if (current == null) {
                logNotEnabled("stop");
                return;
            }
            current.stop();
        }

        /**
         * Sends the last seconds of the screen as a recording, as a trigger set in the SDK behavior settings would.
         *
         * @param reason a short name for why the recording is sent, shown with it on the dashboard
         * @return the ID of the recording, or null when nothing is recorded now or the daily limit is reached
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        @Nullable public String sendRecording(@Nullable String reason) {
            L.i("[SessionReplay] Calling 'sendRecording', reason: [" + reason + "]");
            SessionReplayController current = controller;
            if (current == null) {
                logNotEnabled("sendRecording");
                return null;
            }
            return current.sendRecording(reason);
        }

        /**
         * Hides the text of a view and of the views inside it in recordings. The view is still drawn.
         *
         * @param view the view to mask. A null view is ignored with a warning.
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void maskView(@Nullable View view) {
            if (canMarkView(view, "maskView")) {
                SessionReplayRecorder.setMasked(view, true);
            }
        }

        /**
         * Records the text of a view masked with {@link #maskView(View)} again. A view inside a masked view stays masked.
         *
         * @param view the view to unmask. A null view is ignored with a warning.
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void unmaskView(@Nullable View view) {
            if (canMarkView(view, "unmaskView")) {
                SessionReplayRecorder.setMasked(view, false);
            }
        }

        /**
         * Replaces a view and everything inside it with an empty box in recordings.
         *
         * @param view the view to block. A null view is ignored with a warning.
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void blockView(@Nullable View view) {
            if (canMarkView(view, "blockView")) {
                SessionReplayRecorder.setBlocked(view, true);
            }
        }

        /**
         * Records a view blocked with {@link #blockView(View)} again. A view inside a blocked view stays blocked.
         *
         * @param view the view to unblock. A null view is ignored with a warning.
         * @apiNote This is an EXPERIMENTAL feature, and it can have breaking changes
         */
        public void unblockView(@Nullable View view) {
            if (canMarkView(view, "unblockView")) {
                SessionReplayRecorder.setBlocked(view, false);
            }
        }

        private boolean canMarkView(@Nullable View view, @NonNull String caller) {
            L.i("[SessionReplay] Calling '" + caller + "', viewClass: [" + (view != null ? view.getClass().getSimpleName() : "null") + "]");
            if (view == null) {
                L.w("[SessionReplay] " + caller + ", omitting the call, the view is null");
                return false;
            }
            return true;
        }

        private void logNotEnabled(@NonNull String caller) {
            L.w("[SessionReplay] " + caller + ", omitting the call, Session Replay is not enabled, call enableSessionReplay on the config");
        }
    }
}
