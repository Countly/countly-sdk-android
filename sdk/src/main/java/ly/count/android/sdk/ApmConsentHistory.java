package ly.count.android.sdk;

/**
 * Counts how the performance monitoring consent ended: the app removed it, or a device ID change without merge took it, as
 * the new user has to be asked again. The telemetry library looks at the consent now and then, and tells by these counts
 * what it may still send. They go on after a halt, which counts as a removal: what was recorded before it does not belong to
 * the next start.
 *
 * <p>Guarded by the lock of the Countly instance.
 */
final class ApmConsentHistory {

    int removals = 0;
    int userChanges = 0;
    /** The removals there were at the last user change. */
    int removalsAtUserChange = 0;

    /** The app removed the consent, or the SDK was halted. */
    void onRemoved() {
        removals++;
    }

    /** A device ID change without merge took the consent. */
    void onUserChanged() {
        userChanges++;
        removalsAtUserChange = removals;
    }
}
