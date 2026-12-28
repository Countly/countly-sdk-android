package ly.count.android.sdk.internal;

import android.app.Activity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import java.util.Map;

/**
 * What the SDK tells the Countly Session Replay library. The library hands an implementation to
 * {@link ly.count.android.sdk.CountlyConfig#setSessionReplayHooks(SessionReplayHooks)}; the SDK knows nothing else of it. Apps use the
 * library's own API and never call this.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public interface SessionReplayHooks {
    /**
     * The SDK started with the config that holds these hooks.
     *
     * @param host what the SDK offers the library until {@link #onHalt(boolean)}
     */
    void onStart(@NonNull SessionReplayHost host);

    /**
     * An activity of the app was resumed, or was the one shown when the SDK started.
     *
     * @param activity the activity
     */
    void onActivityResumed(@NonNull Activity activity);

    /**
     * An activity of the app stopped.
     *
     * @param activity the activity
     */
    void onActivityStopped(@NonNull Activity activity);

    /**
     * An activity of the app was destroyed.
     *
     * @param activity the activity
     */
    void onActivityDestroyed(@NonNull Activity activity);

    /**
     * The window of an activity got a touch, which the app gets after this call. Called on the main thread.
     *
     * @param event the touch, which is not to be changed or kept
     * @param window the window
     * @return true when the SDK should find the tap this touch can be, for {@link #onTap(View, Map, long)} and for rage
     * clicks, also in an app that did not turn those on
     */
    boolean onTouch(@NonNull MotionEvent event, @NonNull Window window);

    /**
     * The user tapped a view, with a touch {@link #onTouch(MotionEvent, Window)} asked for from its start to its end. The
     * app gets the tap after this call. Called on the main thread.
     *
     * @param element the view that was meant: the one that reacts to the tap, or the topmost one when none does
     * @param segmentation the tap as a click event tells it: "x", "y", "width", "height", "view" and "sel"
     * @param timestampMs when it happened, in milliseconds since the epoch
     */
    void onTap(@NonNull View element, @NonNull Map<String, Object> segmentation, long timestampMs);

    /**
     * The "session-replay" consent was given or withdrawn.
     *
     * @param given true when it was given
     */
    void onConsentChanged(boolean given);

    /** The SDK behavior settings in use changed, also when a setting went back to its default */
    void onSettingsChanged();

    /**
     * The device ID changed, also when the offline (temporary ID) mode ends.
     *
     * @param withoutMerge true when another user goes on, false when it is the same one with another device ID
     */
    void onDeviceIdChanged(boolean withoutMerge);

    /**
     * The user goes on with another device ID, and the server merges the one they had into it. Called before
     * {@link #onDeviceIdChanged(boolean)}.
     *
     * @param oldDeviceId the device ID before the merge
     * @param newDeviceId the device ID now
     */
    void onDeviceIdMerged(@NonNull String oldDeviceId, @NonNull DeviceIdentity newDeviceId);

    /**
     * An event was recorded: one of the app, or a click event of the SDK, "[CLY]_action", such as a rage click.
     *
     * @param key the key as the app gave it, before it is cut to the key length limit
     * @param segmentation its segmentation, or null when it has none
     */
    void onEventRecorded(@NonNull String key, @Nullable Map<String, Object> segmentation);

    /**
     * The app started a view.
     *
     * @param viewName the name as the app gave it, before it is cut to the key length limit
     */
    void onViewStarted(@NonNull String viewName);

    /**
     * The app recorded an error.
     *
     * @param fatal true for an unhandled error
     */
    void onErrorRecorded(boolean fatal);

    /**
     * The SDK halted: the host serves the library no more.
     *
     * @param clearStoredData true when the data the SDK stored goes as well, false when it is kept for the next start
     */
    void onHalt(boolean clearStoredData);
}
