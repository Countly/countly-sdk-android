package ly.count.android.sdk;

import android.app.Activity;
import android.content.res.Configuration;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

abstract class ModuleBase {
    final Countly _cly;
    ModuleLog L;
    ConsentProvider consentProvider;
    StorageProvider storageProvider;
    EventProvider eventProvider;
    RequestQueueProvider requestQueueProvider;
    DeviceIdProvider deviceIdProvider;
    BaseInfoProvider baseInfoProvider;
    ViewIdProvider viewIdProvider;
    ConfigurationProvider configProvider;

    HealthTracker healthTracker;

    DeviceInfo deviceInfo;

    PerformanceCounterCollector pcc;

    //set by the teardown of the instance that created this module, a later init creates new modules
    final AtomicBoolean instanceStopped = new AtomicBoolean(false);

    ModuleBase(@NonNull Countly cly, @NonNull CountlyConfig config) {
        _cly = cly;
        L = cly.L;
        consentProvider = config.consentProvider;
        storageProvider = config.storageProvider;
        eventProvider = config.eventProvider;
        requestQueueProvider = config.requestQueueProvider;
        deviceIdProvider = config.deviceIdProvider;
        baseInfoProvider = config.baseInfoProvider;
        viewIdProvider = config.viewIdProvider;
        configProvider = config.configProvider;
        healthTracker = config.healthTracker;

        deviceInfo = config.deviceInfo;

        pcc = config.pcc;
    }

    void halt() {
        throw new UnsupportedOperationException();
    }

    /**
     * Reads a sibling module of this module's instance. After that instance was stopped or halted the field holds
     * nothing or a module of the next run, so a module reached through a kept interface gets null and skips the step,
     * as every caller already does for a sibling that is gone.
     *
     * @param sibling the field of the instance, read once by the caller
     * @return the sibling, or null for a module of a stopped instance
     */
    @Nullable <T extends ModuleBase> T sibling(@Nullable T sibling) {
        return instanceStopped.get() ? null : sibling;
    }

    /**
     * Checks for a call that reaches this module through an interface the app kept from before its instance was
     * stopped or halted. Such a call would act on torn down state, or on the storage and modules of the next run.
     *
     * @param call the module tag and the call, for the log
     * @return true when the call has to be ignored
     */
    boolean ignoredAfterStop(@NonNull String call) {
        if (!instanceStopped.get()) {
            return false;
        }
        L.w(call + ", the instance was stopped or halted since this interface was obtained, the call is ignored. Get the interface from the instance again.");
        L.trackLogCode("w101");
        return true;
    }

    /**
     * Called manually by a countly call from the developer
     *
     * @param newConfig
     */
    /*
     * Every lifecycle hook in this class is delivered by iterating Countly's `modules` list, in the order init adds
     * the modules. The list is copy on write, so a teardown on another thread can not break an iteration in
     * progress, and the dispatch gate together with the quiesce in teardown keeps events away from a dying instance.
     * A module reads a sibling once with sibling(_cly.moduleX) into a local and checks it for null.
     */
    void onConfigurationChanged(Configuration newConfig) {
    }

    /**
     * Called manually by a countly call from the developer
     */
    void onActivityStarted(Activity activity, int updatedActivityCount) {
    }

    /**
     * Called during init when the app is already in the foreground and an initial activity
     * was provided via CountlyConfig.setInitialActivity(). This only sets the activity
     * reference without triggering counters, sessions, or view tracking.
     */
    void onInitialActivitySeeded(@NonNull Activity activity) {
    }

    /**
     * Called manually by a countly call from the developer
     */
    void onActivityStopped(int updatedActivityCount) {
    }

    /**
     * Called when an Activity is destroyed. Modules that hold Activity references must
     * clear them here (using identity comparison) to prevent leaking destroyed activities
     * through the Countly singleton.
     */
    void onActivityDestroyed(@NonNull Activity activity) {
    }

    /**
     * Called when an activity is created, before it is started. An activity that finishes in its onCreate gets no other
     * call than this one and onActivityDestroyed.
     */
    void callbackOnActivityCreated(Activity activity) {
    }

    //
    //void callbackOnActivityStarted(Activity activity) {
    //}
    //
    void callbackOnActivityResumed(Activity activity) {
    }

    /**
     * Called when an activity is paused, also right before a running activity gets a new intent
     */
    void callbackOnActivityPaused(Activity activity) {
    }

    void callbackOnActivityStopped(Activity activity) {
    }
    //
    //void callbackOnActivitySaveInstanceState(Activity activity) {
    //}
    //
    //void callbackOnActivityDestroyed(Activity activity) {
    //}

    //notify the SDK modules that the device ID has changed
    void deviceIdChanged(boolean withoutMerge) {
    }

    //notify the SDK modules that consent was updated
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
    }

    void consentWillChange(@NonNull List<String> consentThatWillChange, final boolean isConsentGiven) {
    }

    //notify the SDK modules that internal configuration was updated
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {

    }

    void initFinished(@NonNull CountlyConfig config) {
    }
}
