package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import ly.count.android.sdk.internal.DeviceIdentity;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;
import ly.count.android.sdk.internal.SessionReplayHooks;
import ly.count.android.sdk.internal.SessionReplayHost;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Connects the Countly Session Replay library to the SDK when the app enabled it: tells it what happens through the
 * {@link SessionReplayHooks} it registered and serves it through {@link SessionReplayHost}. Without the library this
 * module does nothing.
 */
final class ModuleSessionReplay extends ModuleBase {
    private static final String DIRECTORY_NAME = "countly_session_replay";

    @Nullable private final SessionReplayHooks hooks;
    @Nullable private final Context context;
    @Nullable private final Map<String, String> metricOverride;
    private final AtomicBoolean clearStoredDataOnHalt = new AtomicBoolean();

    ModuleSessionReplay(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        hooks = config.sessionReplayHooks;
        context = config.context != null ? config.context : cly.context_;
        metricOverride = config.metricOverride;
        L.v("[ModuleSessionReplay] Initialising, library registered: [" + (hooks != null) + "]");
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        if (hooks != null && context != null) {
            hooks.onStart(new Host(context));
        }
    }

    /**
     * Whether the data the library stored goes when this module is halted: true for halt(), false for closing the SDK.
     *
     * @param clearStoredData true when stored data is deleted
     */
    void setClearStoredDataOnHalt(boolean clearStoredData) {
        clearStoredDataOnHalt.set(clearStoredData);
    }

    @Override
    void halt() {
        if (hooks != null) {
            hooks.onHalt(clearStoredDataOnHalt.get());
        }
    }

    @Override
    void onInitialActivitySeeded(@NonNull Activity activity) {
        if (hooks != null) {
            hooks.onActivityResumed(activity);
        }
    }

    @Override
    void callbackOnActivityResumed(Activity activity) {
        if (hooks != null && activity != null) {
            hooks.onActivityResumed(activity);
        }
    }

    @Override
    void callbackOnActivityStopped(Activity activity) {
        if (hooks != null && activity != null) {
            hooks.onActivityStopped(activity);
        }
    }

    @Override
    void onActivityDestroyed(@NonNull Activity activity) {
        if (hooks != null) {
            hooks.onActivityDestroyed(activity);
        }
    }

    /**
     * Tells the library of a touch in the window of an activity.
     *
     * @param event the touch
     * @param window the window
     * @return true when the library asks for the tap and the rage clicks, false also without the library
     */
    boolean onTouch(@NonNull MotionEvent event, @NonNull Window window) {
        return hooks != null && hooks.onTouch(event, window);
    }

    /** Tells the library of a tap, see {@link SessionReplayHooks#onTap(View, Map, long)}. */
    @Nullable String onTap(@NonNull View element, @NonNull Map<String, Object> segmentation, long timestampMs) {
        return hooks != null ? hooks.onTap(element, segmentation, timestampMs) : null;
    }

    /** Tells the library of a rage click, see {@link SessionReplayHooks#onRageClick(Map, long, boolean)}. */
    void onRageClick(@NonNull Map<String, Object> segmentation, long timestampMs, boolean recordedBySdk) {
        if (hooks != null) {
            hooks.onRageClick(segmentation, timestampMs, recordedBySdk);
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (hooks != null && consentChangeDelta.contains(Countly.CountlyFeatureNames.sessionReplay)) {
            hooks.onConsentChanged(newConsent);
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        if (hooks != null) {
            hooks.onSettingsChanged();
        }
    }

    /** Called before the device ID of another user is set: what that user does is no part of the stream recorded until now. */
    void onUserLeaves() {
        ConnectionQueue connectionQueue = _cly.connectionQueue_;
        if (hooks != null && connectionQueue != null) {
            connectionQueue.recordingStreamId.set(null);
        }
    }

    @Override
    void deviceIdChanged(boolean withoutMerge) {
        if (hooks != null) {
            hooks.onDeviceIdChanged(withoutMerge);
        }
    }

    /**
     * Tells the library that the server merges the user's device ID into a new one.
     *
     * @param oldDeviceId the device ID before the merge
     * @param newDeviceId the device ID now, with its type
     */
    void onDeviceIdMerged(@NonNull String oldDeviceId, @NonNull DeviceId.Snapshot newDeviceId) {
        if (hooks != null) {
            hooks.onDeviceIdMerged(oldDeviceId, new DeviceIdentity(newDeviceId.id, newDeviceId.type));
        }
    }

    /**
     * Tells the library of an event the app recorded, or of a click event of the SDK.
     *
     * @param key the key as the app gave it
     * @param segmentation its segmentation, or null
     */
    void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation) {
        if (hooks != null) {
            hooks.onEventRecorded(key, segmentation);
        }
    }

    /**
     * Tells the library of a view the app started.
     *
     * @param viewName the name as the app gave it
     */
    void onViewStarted(@NonNull String viewName) {
        if (hooks != null) {
            hooks.onViewStarted(viewName);
        }
    }

    /**
     * Tells the library of an error the app recorded.
     *
     * @param isFatal true for an unhandled error
     */
    void onErrorRecorded(boolean isFatal) {
        if (hooks != null) {
            hooks.onErrorRecorded(isFatal);
        }
    }

    /** What the library may use of this SDK instance */
    private final class Host implements SessionReplayHost {
        @NonNull private final Context hostContext;

        Host(@NonNull Context hostContext) {
            this.hostContext = hostContext.getApplicationContext() != null ? hostContext.getApplicationContext() : hostContext;
        }

        @Override @NonNull public Context context() {
            return hostContext;
        }

        /**
         * Whether this host belongs to the start of the SDK that runs now. A host of a halted start reaches nothing,
         * so the library's work that ends late can not change the next start.
         *
         * @return true while this module is the SDK's own
         */
        private boolean isLive() {
            return _cly.moduleSessionReplay == ModuleSessionReplay.this;
        }

        @Override public boolean isRecordingAllowed() {
            return isLive() && consentProvider.getConsent(Countly.CountlyFeatureNames.sessionReplay) && configProvider.getTrackingEnabled() && deviceId() != null;
        }

        @Override @Nullable public JSONObject behaviorSettings() {
            ModuleConfiguration configurationModule = _cly.moduleConfiguration;
            return configurationModule != null ? configurationModule.sessionReplaySettings.get() : null;
        }

        @Override public long behaviorSettingsTime() {
            ModuleConfiguration configurationModule = _cly.moduleConfiguration;
            return configurationModule != null ? configurationModule.sessionReplaySettingsTime.get() : 0;
        }

        @Override @NonNull public String currentViewName() {
            ModuleViews viewsModule = _cly.moduleViews;
            String name = viewsModule != null ? viewsModule.currentViewName : null;
            return name != null ? name : "";
        }

        @Override @NonNull public String namedScreen() {
            ModuleViews viewsModule = _cly.moduleViews;
            return viewsModule != null ? viewsModule.namedScreen : "";
        }

        @Override public int namedScreenCount() {
            ModuleViews viewsModule = _cly.moduleViews;
            return viewsModule != null ? viewsModule.namedScreenCount.get() : 0;
        }

        @Override public void recordEvent(@NonNull String key, @NonNull Map<String, Object> segmentation, long timestampMs) {
            recordEvents(key, Collections.singletonList(segmentation), Collections.singletonList(timestampMs));
        }

        @Override public void recordEvents(@NonNull String key, @NonNull List<Map<String, Object>> segmentations, @NonNull List<Long> timestampsMs) {
            if (!isLive() || !consentProvider.getConsent(Countly.CountlyFeatureNames.sessionReplay)) {
                return;
            }
            // the taps of a recording are clicks, which have a consent of their own
            if (ModuleEvents.ACTION_EVENT_KEY.equals(key) && !consentProvider.getConsent(Countly.CountlyFeatureNames.clicks)) {
                return;
            }

            SafeIDGenerator idGenerator = _cly.config_ != null ? _cly.config_.safeEventIDGenerator : null;
            ModuleRequestQueue requestQueueModule = _cly.moduleRequestQueue;
            if (idGenerator == null || requestQueueModule == null) {
                return;
            }

            List<Event> events = new ArrayList<>();
            for (int index = 0; index < segmentations.size(); index++) {
                UtilsTime.Instant instant = UtilsTime.Instant.get(Math.max(0, timestampsMs.get(index)));
                Event event = new Event(key, instant.timestampMs, instant.hour, instant.dow);
                event.segmentation = segmentations.get(index);
                event.count = 1;
                event.id = idGenerator.GenerateValue();
                event.cvid = viewIdProvider.getCurrentViewId();
                events.add(event);
            }
            L.d("[ModuleSessionReplay] recordEvents, key: [" + key + "], count: [" + events.size() + "]");
            requestQueueModule.addToEventQueue(events);
        }

        @Override public void setRecordingStream(@Nullable String stream) {
            if (!isLive()) {
                return;
            }
            ConnectionQueue connectionQueue = _cly.connectionQueue_;
            if (connectionQueue != null) {
                connectionQueue.recordingStreamId.set(stream);
            }
        }

        @Override @NonNull public JSONObject recordingInfo() {
            JSONObject info = new JSONObject();
            try {
                JSONObject sdk = new JSONObject();
                sdk.put("name", _cly.COUNTLY_SDK_NAME);
                sdk.put("version", _cly.COUNTLY_SDK_VERSION_STRING);
                info.put("sdk", sdk);

                String appVersion = deviceInfo.getAppVersionWithOverride(hostContext, metricOverride);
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

        @Override @Nullable public String appKey() {
            return baseInfoProvider.getAppKey();
        }

        @Override @Nullable public DeviceIdentity deviceId() {
            DeviceId.Snapshot current = deviceIdProvider.getDeviceIdInstance().snapshot();
            boolean isOfAUser = Utils.isNotNullOrEmpty(current.id) && !DeviceId.temporaryCountlyDeviceId.equals(current.id);
            return isOfAUser ? new DeviceIdentity(current.id, current.type) : null;
        }

        @Override @Nullable public ServerAnswer sendFile(@NonNull String endpoint, @NonNull DeviceIdentity deviceId, @NonNull Map<String, String> fields, @NonNull RequestFile file) {
            return requestQueueProvider.sendFile(endpoint, new DeviceId.Snapshot(deviceId.id, deviceId.type), fields, file);
        }

        @Override @NonNull public File storageDirectory() {
            String namespace = _cly.storageNamespace_ == null || _cly.storageNamespace_.isEmpty() ? "" : "_" + _cly.storageNamespace_;
            return new File(hostContext.getNoBackupFilesDir(), DIRECTORY_NAME + namespace);
        }

        @Override @NonNull public ModuleLog log() {
            return L;
        }
    }
}
