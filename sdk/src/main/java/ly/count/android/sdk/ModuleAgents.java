package ly.count.android.sdk;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Tells the server what the device shows about software or an AI agent driving the app, in the "_agent" metric of the
 * requests: "th" on a test device, "ij" after a touch that software injected, and "d:" followed by the app's own
 * verdict. The server decides the traffic type from it.
 */
public class ModuleAgents extends ModuleBase {
    static final String METRIC_KEY = "_agent";
    static final String TOKEN_TEST_DEVICE = "th";
    static final String TOKEN_INJECTED_TOUCH = "ij";
    static final String LABEL_PREFIX = "d:";
    static final String FIREBASE_TEST_LAB_SETTING = "firebase.test.lab";
    /** MotionEvent.FLAG_IS_ACCESSIBILITY_EVENT, which the platform sets on touches an accessibility service made or changed */
    static final int FLAG_IS_ACCESSIBILITY_EVENT = 0x800;
    /** Android 12, from which the platform gives every injected event the device id -1 */
    static final int INJECTED_DEVICE_ID_MIN_API = 31;

    /** What a queued request does, which decides whether it is kept while agents are ignored */
    enum RequestKind {
        /** Starts a session */
        SESSION_BEGIN,
        /** Reports the duration of a running session */
        SESSION_UPDATE,
        /** Ends a session */
        SESSION_END,
        /** Changes or merges the device ID, or changes consent */
        IDENTITY_OR_CONSENT,
        /** Anything else */
        OTHER
    }

    /** What the device says about being a test device; replaced in tests */
    interface TestDeviceProbe {
        /**
         * @param context the app's context
         * @return true on a Firebase Test Lab device
         */
        boolean isFirebaseTestLab(@NonNull Context context);

        /**
         * @return true while the device runs in Test Harness Mode
         */
        boolean isTestHarness();

        /**
         * @return true while the monkey drives the user interface
         */
        boolean isMonkey();
    }

    /** Reads the platform's own answers */
    static final TestDeviceProbe platformProbe = new TestDeviceProbe() {
        @Override public boolean isFirebaseTestLab(@NonNull Context context) {
            return "true".equals(Settings.System.getString(context.getContentResolver(), FIREBASE_TEST_LAB_SETTING));
        }

        @Override public boolean isTestHarness() {
            return Build.VERSION.SDK_INT >= 29 && ActivityManager.isRunningInUserTestHarness();
        }

        @Override public boolean isMonkey() {
            return ActivityManager.isUserAMonkey();
        }
    };

    Agents agentsInterface;
    final boolean testDevice;
    final AtomicReference<String> label = new AtomicReference<>(null);
    final AtomicBoolean injectedTouch = new AtomicBoolean(false);
    final AtomicBoolean inputWatchAllowed = new AtomicBoolean(false);
    private final AtomicBoolean halted = new AtomicBoolean(false);
    final List<WeakReference<Window>> watchedWindows = new CopyOnWriteArrayList<>();
    private final AtomicBoolean sessionOpenOnServer = new AtomicBoolean(false);
    private final AtomicReference<WeakReference<Activity>> resumedActivity = new AtomicReference<>(null);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    final WindowTouchCallback.TouchListener touchListener = new WindowTouchCallback.TouchListener() {
        @Override public void onTouch(@NonNull MotionEvent event, @NonNull Window window) {
            onTouchEvent(event);
        }
    };

    ModuleAgents(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleAgents] Initialising");
        TestDeviceProbe probe = config.agentTestDeviceProbe != null ? config.agentTestDeviceProbe : platformProbe;
        testDevice = isTestDevice(probe, cly.context_);
        agentsInterface = new Agents();
    }

    /**
     * Asks the probe whether this is a test device. A probe that fails counts as "no", so that nothing is claimed
     * without proof.
     *
     * @param probe what answers
     * @param context the app's context, null when the SDK has none
     * @return true when any answer says this is a test device
     */
    private boolean isTestDevice(@NonNull TestDeviceProbe probe, @Nullable Context context) {
        try {
            if (probe.isMonkey()) {
                L.d("[ModuleAgents] isTestDevice, the monkey drives the user interface");
                return true;
            }
            if (probe.isTestHarness()) {
                L.d("[ModuleAgents] isTestDevice, the device runs in Test Harness Mode");
                return true;
            }
            if (context != null && probe.isFirebaseTestLab(context)) {
                L.d("[ModuleAgents] isTestDevice, the device is a Firebase Test Lab device");
                return true;
            }
        } catch (RuntimeException e) {
            L.w("[ModuleAgents] isTestDevice, the device could not be checked, [" + e + "]");
        }
        return false;
    }

    /**
     * The "_agent" metric as requests built now carry it.
     *
     * @return the tokens, comma separated, or null when there is nothing to send, the metric is off or the "metrics"
     * consent is not given
     */
    @Nullable String agentMetric() {
        if (halted.get() || !configProvider.getAgentSignalsEnabled() || !consentProvider.getConsent(Countly.CountlyFeatureNames.metrics)) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        if (testDevice) {
            value.append(TOKEN_TEST_DEVICE);
        }
        if (injectedTouch.get()) {
            appendToken(value, TOKEN_INJECTED_TOUCH);
        }
        String currentLabel = label.get();
        if (currentLabel != null) {
            appendToken(value, LABEL_PREFIX + currentLabel);
        }
        return value.length() == 0 ? null : value.toString();
    }

    /**
     * Adds a token after the ones already there
     */
    private static void appendToken(@NonNull StringBuilder value, @NonNull String token) {
        if (value.length() > 0) {
            value.append(',');
        }
        value.append(token);
    }

    /**
     * Whether the requests built now are dropped: agents are ignored and this use shows evidence or a verdict
     *
     * @return true when nothing should be queued or sent
     */
    boolean ignoresRequests() {
        return !halted.get() && configProvider.getIgnoreAgentsEnabled() && (testDevice || injectedTouch.get() || label.get() != null);
    }

    /**
     * Decides whether a request is queued. While agents are ignored, only the requests that keep the server's records
     * right are: a change or merge of the device ID, a consent change, and the duration and end of a session whose
     * start was queued. A session that starts while agents are ignored is not queued, nor anything that follows it.
     *
     * @param kind what the request does
     * @return true to queue it
     */
    boolean admitsRequest(@NonNull RequestKind kind) {
        boolean ignoring = ignoresRequests();
        switch (kind) {
            case SESSION_BEGIN:
                sessionOpenOnServer.set(!ignoring);
                return !ignoring;
            case SESSION_UPDATE:
                return !ignoring || sessionOpenOnServer.get();
            case SESSION_END:
                return sessionOpenOnServer.getAndSet(false) || !ignoring;
            case IDENTITY_OR_CONSENT:
                return true;
            default:
                return !ignoring;
        }
    }

    /**
     * Moves the recorded events into a request before what the requests carry changes, so that each event goes out, or
     * is dropped while agents are ignored, by the state in which it was recorded
     */
    private void flushEventsBeforeChange() {
        ModuleRequestQueue requestQueue = _cly.moduleRequestQueue;
        if (requestQueue != null) {
            requestQueue.sendEventsIfNeeded(true);
        }
    }

    /**
     * Withdraws an injected touch that was seen, after sending the events recorded while it counted
     *
     * @param reason why it no longer counts, for the log
     */
    private void clearInjectedTouch(@NonNull String reason) {
        synchronized (_cly) {
            if (!injectedTouch.get()) {
                return;
            }
            flushEventsBeforeChange();
            injectedTouch.set(false);
        }
        L.d("[ModuleAgents] clearInjectedTouch, the injected touch no longer counts, " + reason);
    }

    /**
     * Gives a request the "_agent" metric when it has to carry one: added to its "metrics" parameter, or as a new
     * "metrics" parameter when it has none.
     *
     * @param requestData the URL encoded request
     * @return the request with the metric, or as it was
     */
    @NonNull String withAgentMetric(@NonNull String requestData) {
        String value = agentMetric();
        if (value == null) {
            return requestData;
        }
        return putMetric(requestData, value, L);
    }

    /**
     * Puts the "_agent" metric into the "metrics" parameter of a URL encoded request
     *
     * @param requestData the request
     * @param value the metric's value
     * @param L logger
     * @return the request with the metric, or as it was when its "metrics" parameter can not be read
     */
    @NonNull static String putMetric(@NonNull String requestData, @NonNull String value, @NonNull ModuleLog L) {
        final String param = "metrics=";
        int paramAt = requestData.startsWith(param) ? 0 : requestData.indexOf("&" + param);
        try {
            if (paramAt < 0) {
                JSONObject metrics = new JSONObject();
                metrics.put(METRIC_KEY, value);
                return requestData + "&" + param + UtilsNetworking.urlEncodeString(metrics.toString());
            }
            int valueStart = paramAt == 0 ? param.length() : paramAt + 1 + param.length();
            int valueEnd = requestData.indexOf('&', valueStart);
            if (valueEnd < 0) {
                valueEnd = requestData.length();
            }
            JSONObject metrics = new JSONObject(UtilsNetworking.urlDecodeString(requestData.substring(valueStart, valueEnd)));
            metrics.put(METRIC_KEY, value);
            return requestData.substring(0, valueStart) + UtilsNetworking.urlEncodeString(metrics.toString()) + requestData.substring(valueEnd);
        } catch (JSONException | IllegalArgumentException e) {
            L.w("[ModuleAgents] putMetric, the request's metrics could not be read, sending it without the agent metric, [" + e + "]");
            return requestData;
        }
    }

    /**
     * Looks at a touch that reached a watched window: a touch going down without an input device was injected by
     * software, unless an accessibility service made it
     *
     * @param event the touch
     */
    void onTouchEvent(@NonNull MotionEvent event) {
        if (!inputWatchAllowed.get() || event.getActionMasked() != MotionEvent.ACTION_DOWN || event.getDeviceId() >= 0 || (event.getFlags() & FLAG_IS_ACCESSIBILITY_EVENT) != 0) {
            return;
        }
        if (injectedTouch.get()) {
            return;
        }
        synchronized (_cly) {
            if (injectedTouch.get()) {
                return;
            }
            flushEventsBeforeChange();
            injectedTouch.set(true);
        }
        L.d("[ModuleAgents] onTouchEvent, a touch was injected by software, the requests of this visit carry [" + TOKEN_INJECTED_TOUCH + "]");
    }

    /**
     * Whether the touches may be watched now: the option or the behavior setting is on, the "clicks" and "sessions"
     * consents are given and the platform marks injected touches
     *
     * @return true when the watch may run
     */
    private boolean inputWatchMayRun() {
        return !halted.get() && Build.VERSION.SDK_INT >= INJECTED_DEVICE_ID_MIN_API && configProvider.getAgentBehaviorEnabled()
            && consentProvider.getConsent(Countly.CountlyFeatureNames.clicks) && consentProvider.getConsent(Countly.CountlyFeatureNames.sessions);
    }

    /**
     * Starts or stops the touch watch after something it depends on changed. Stopping withdraws an injected touch
     * that was seen, so that the requests built from then on no longer carry it.
     */
    private void updateInputWatch() {
        boolean allowed = inputWatchMayRun();
        if (inputWatchAllowed.getAndSet(allowed) == allowed) {
            return;
        }
        if (!allowed) {
            L.d("[ModuleAgents] updateInputWatch, the touches are no longer watched");
            unwatchAllWindows();
            clearInjectedTouch("the touches are no longer watched");
            return;
        }
        L.d("[ModuleAgents] updateInputWatch, the touches are watched");
        WeakReference<Activity> resumed = resumedActivity.get();
        final Activity activity = resumed != null ? resumed.get() : null;
        if (activity != null) {
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    watchActivity(activity);
                }
            });
        }
    }

    /**
     * Follows the touches of an activity's window while the watch may run. Main thread only.
     *
     * @param activity the activity
     */
    private void watchActivity(@NonNull Activity activity) {
        if (!inputWatchAllowed.get() || activity.isFinishing()) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        boolean known = false;
        for (WeakReference<Window> watched : watchedWindows) {
            Window followed = watched.get();
            if (followed == null) {
                watchedWindows.remove(watched);
            } else if (followed == window) {
                known = true;
            }
        }
        if (WindowTouchCallback.watch(window, touchListener) && !known) {
            watchedWindows.add(new WeakReference<>(window));
        }
    }

    /**
     * Stops following the touches of every window followed. The windows are changed only on the main thread, so that
     * this never runs in the middle of {@link #watchActivity(Activity)}.
     */
    private void unwatchAllWindows() {
        runOnMainThread(new Runnable() {
            @Override public void run() {
                for (WeakReference<Window> watched : watchedWindows) {
                    Window window = watched.get();
                    if (window != null) {
                        WindowTouchCallback.unwatch(window, touchListener);
                    }
                }
                watchedWindows.clear();
            }
        });
    }

    /**
     * Runs work now when called on the main thread, otherwise posts it there
     *
     * @param work the work
     */
    private void runOnMainThread(@NonNull Runnable work) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            work.run();
        } else {
            mainHandler.post(work);
        }
    }

    /**
     * Remembers the activity shown and watches its touches when the watch may run
     *
     * @param activity the activity shown
     */
    private void onActivityShown(@NonNull Activity activity) {
        resumedActivity.set(new WeakReference<>(activity));
        if (inputWatchAllowed.get()) {
            watchActivity(activity);
        }
    }

    /**
     * Records the app's own verdict that an AI agent drives it
     *
     * @param newLabel the verdict, null to clear it
     */
    void setAgentInternal(@Nullable String newLabel) {
        String cut = cleanLabel(newLabel);
        String previous = label.get();
        if (cut == null ? previous == null : cut.equals(previous)) {
            L.d("[ModuleAgents] setAgentInternal, the label is unchanged, [" + cut + "]");
            return;
        }
        flushEventsBeforeChange();
        label.set(cut);
        if (cut == null) {
            L.i("[ModuleAgents] setAgentInternal, cleared the app's agent label");
            return;
        }
        L.i("[ModuleAgents] setAgentInternal, the app labels its use as an agent's, [" + cut + "]");
        if (configProvider.getIgnoreAgentsEnabled()) {
            L.i("[ModuleAgents] setAgentInternal, agents are ignored, nothing more will be sent while the label is set");
        }
    }

    /**
     * Cleans the app's label: commas and control characters become single spaces, it is trimmed and cut to the value
     * size limit
     *
     * @param newLabel the label as given
     * @return the cleaned label, or null for null and for a label with nothing else
     */
    @Nullable
    private String cleanLabel(@Nullable String newLabel) {
        if (newLabel == null) {
            return null;
        }
        StringBuilder cleaned = new StringBuilder(newLabel.length());
        boolean spaceBefore = false;
        for (int i = 0; i < newLabel.length(); i++) {
            char c = newLabel.charAt(i);
            boolean separator = c == ',' || Character.isISOControl(c) || c == ' ';
            if (separator) {
                if (!spaceBefore && cleaned.length() > 0) {
                    cleaned.append(' ');
                }
                spaceBefore = true;
                continue;
            }
            cleaned.append(c);
            spaceBefore = false;
        }
        String trimmed = cleaned.toString().trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return UtilsInternalLimits.truncateValueSize(trimmed, _cly.sdkInternalLimits_.maxValueSize, L, "[ModuleAgents] setAgentInternal");
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        updateInputWatch();
        if (testDevice && configProvider.getIgnoreAgentsEnabled()) {
            L.i("[ModuleAgents] initFinished, agents are ignored and this is a test device, nothing will be sent");
        }
    }

    @Override
    void onInitialActivitySeeded(@NonNull Activity activity) {
        onActivityShown(activity);
    }

    @Override
    void callbackOnActivityResumed(Activity activity) {
        if (activity != null) {
            onActivityShown(activity);
        }
    }

    @Override
    void onActivityStopped(int updatedActivityCount) {
        if (updatedActivityCount <= 0) {
            clearInjectedTouch("the app went to the background");
        }
    }

    @Override
    void onActivityDestroyed(@NonNull Activity activity) {
        WeakReference<Activity> resumed = resumedActivity.get();
        if (resumed != null && resumed.get() == activity) {
            resumedActivity.compareAndSet(resumed, null);
        }
        Window window = activity.getWindow();
        for (WeakReference<Window> watched : watchedWindows) {
            Window followed = watched.get();
            if (followed == null || followed == window) {
                watchedWindows.remove(watched);
            }
        }
    }

    @Override
    void onConsentChanged(@NonNull List<String> consentChangeDelta, boolean newConsent, @NonNull ModuleConsent.ConsentChangeSource changeSource) {
        if (consentChangeDelta.contains(Countly.CountlyFeatureNames.clicks) || consentChangeDelta.contains(Countly.CountlyFeatureNames.sessions)) {
            updateInputWatch();
        }
    }

    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        updateInputWatch();
    }

    @Override
    void halt() {
        halted.set(true);
        inputWatchAllowed.set(false);
        unwatchAllWindows();
        injectedTouch.set(false);
        label.set(null);
        resumedActivity.set(null);
        agentsInterface = null;
    }

    public class Agents {
        /**
         * Reports the app's own verdict that an AI agent drives it, such as the name of the agent or its operator. The
         * requests that follow carry it in the "_agent" metric after "d:", so that the server counts this use as an
         * agent's. Commas and control characters become spaces, and the label is cut to the value size limit. The events
         * recorded before the call go out with the label that held when they were recorded.
         *
         * @param label the agent or its operator, such as "shopping-agent"; null, an empty label or one of only spaces,
         * commas and control characters clears it
         */
        public void setAgent(@Nullable String label) {
            synchronized (_cly) {
                L.i("[Agents] Calling setAgent, [" + label + "]");
                setAgentInternal(label);
            }
        }
    }
}
