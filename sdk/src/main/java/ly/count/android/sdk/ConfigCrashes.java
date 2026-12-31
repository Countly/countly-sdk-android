package ly.count.android.sdk;

import java.util.Map;

public class ConfigCrashes {


    protected GlobalCrashFilterCallback globalCrashFilterCallback = null;
    protected boolean checkForNativeCrashDumps = true;
    protected Map<String, Object> customCrashSegment = null;
    protected boolean recordAllThreadsWithCrash = false;
    protected boolean enableUnhandledCrashReporting = false;
    boolean reportAnrs = false;
    boolean reportLowMemoryKills = false;
    ExitRecordProvider exitRecordProvider = null;

    /**
     * @param callback the callback that will be called for each crash, allowing you to filter it
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes setGlobalCrashFilterCallback(GlobalCrashFilterCallback callback) {
        globalCrashFilterCallback = callback;
        return this;
    }

    /**
     * Set custom crash segmentation which will be added to all recorded crashes
     *
     * @param crashSegment segmentation information. Accepted values are "Integer", "String", "Double", "Boolean"
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes setCustomCrashSegmentation(Map<String, Object> crashSegment) {
        customCrashSegment = crashSegment;
        return this;
    }

    /**
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes enableRecordAllThreadsWithCrash() {
        recordAllThreadsWithCrash = true;
        return this;
    }

    /**
     * Call to enable uncaught crash reporting
     *
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes enableCrashReporting() {
        this.enableUnhandledCrashReporting = true;
        return this;
    }

    /**
     * Reports when Android closed the app because it did not respond (ANR), with the stack of its main thread. Android keeps
     * the record, and the SDK sends it as an unhandled crash at the next start. Needs Android 11 (API level 30) or higher,
     * nothing is reported below that.
     * While consent is required, the "crashes" consent has to be given in the config, else the records are dropped at init. With
     * {@link CountlyConfig#enableTempConsentMode()} they wait until the user decides.
     *
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes enableANRReporting() {
        this.reportAnrs = true;
        return this;
    }

    /**
     * Reports when Android closed the app because the device ran out of memory while the user saw the app. Android keeps the
     * record, and the SDK sends it as an unhandled crash at the next start. The record has no stack trace, so all of these
     * reports are one crash on the server. Needs Android 11 (API level 30) or higher and a device that records low memory
     * kills, nothing is reported on others.
     * While consent is required, the "crashes" consent has to be given in the config, else the records are dropped at init. With
     * {@link CountlyConfig#enableTempConsentMode()} they wait until the user decides.
     *
     * @return Returns the same config object for convenient linking
     */
    public synchronized ConfigCrashes enableLowMemoryKillReporting() {
        this.reportLowMemoryKills = true;
        return this;
    }
}
