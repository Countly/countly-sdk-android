package ly.count.android.sdk;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.RatingBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

public class ModuleRatings extends ModuleBase {
    //star rating
    StarRatingCallback starRatingCallback_;// saved callback that is used for automatic star rating
    boolean showStarRatingDialogOnFirstActivity = false;
    //the session of this run is counted for the current user
    private boolean appSessionRegistered = false;
    ImmediateRequestGenerator iRGenerator;

    final Ratings ratingsInterface;

    ModuleRatings(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleRatings] Initialising");

        iRGenerator = config.immediateRequestGenerator;
        starRatingCallback_ = config.starRatingCallback;
        setStarRatingInitConfig(config.starRatingSessionLimit, config.starRatingTextTitle, config.starRatingTextMessage, config.starRatingTextDismiss);
        setIfRatingDialogIsCancellableInternal(config.starRatingDialogIsCancellable);
        setShowDialogAutomatically(config.starRatingShownAutomatically);
        setStarRatingDisableAskingForEachAppVersion(config.starRatingDisableAskingForEachAppVersion);

        ratingsInterface = new Ratings();
    }

    void recordManualRatingInternal(String widgetId, int rating, String email, String comment, boolean userCanBeContacted) {
        L.d("[ModuleRatings] Calling recordManualRatingInternal");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.starRating)) {
            return;
        }

        if (widgetId == null) {
            L.w("[ModuleRatings] recordManualRatingInternal, provided widget ID is null, returning");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (widgetId.isEmpty()) {
            L.w("[ModuleRatings] recordManualRatingInternal, provided widget ID is empty, returning");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (rating < 1) {
            L.d("[ModuleRatings] recordManualRatingInternal, given rating too low, defaulting to 1");
        }

        if (rating > 5) {
            L.d("[ModuleRatings] recordManualRatingInternal, given rating too high, defaulting to 5");
        }

        String truncatedEmail = UtilsInternalLimits.truncateValueSize(email, _cly.sdkInternalLimits_.maxValueSize, L, "[ModuleRatings] recordManualRatingInternal");
        String truncatedComment = UtilsInternalLimits.truncateValueSize(comment, _cly.sdkInternalLimits_.maxValueSize, L, "[ModuleRatings] recordManualRatingInternal");

        Map<String, Object> segm = new HashMap<>();
        segm.put("platform", "android");
        segm.put("app_version", deviceInfo.mp.getAppVersion(_cly.context_));
        segm.put("rating", String.valueOf(Math.min(Math.max(rating, 1), 5)));
        segm.put("widget_id", widgetId);
        segm.put("contactMe", userCanBeContacted);

        if (truncatedEmail != null && !truncatedEmail.isEmpty()) {
            segm.put("email", truncatedEmail);
        }

        if (truncatedComment != null && !truncatedComment.isEmpty()) {
            segm.put("comment", truncatedComment);
        }

        eventProvider.recordEventInternal(ModuleFeedback.RATING_EVENT_KEY, segm, 1, 0, 0, null, null);
    }

    /**
     * Save the star rating preferences object
     *
     * @param srp
     */
    private void saveStarRatingPreferences(final StarRatingPreferences srp) {
        storageProvider.setStarRatingPreferences(srp.toJSON(L).toString());
    }

    /**
     * Setting things that would be provided during initial config
     *
     * @param limit limit for automatic rating
     * @param starRatingTextTitle provided title
     * @param starRatingTextMessage provided message
     * @param starRatingTextDismiss provided dismiss text
     */
    void setStarRatingInitConfig(final int limit, final String starRatingTextTitle, final String starRatingTextMessage, final String starRatingTextDismiss) {
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);

        if (limit >= 0) {
            srp.sessionLimit = limit;
        }

        if (starRatingTextTitle != null) {
            srp.dialogTextTitle = starRatingTextTitle;
        }

        if (starRatingTextMessage != null) {
            srp.dialogTextMessage = starRatingTextMessage;
        }

        if (starRatingTextDismiss != null) {
            srp.dialogTextDismiss = starRatingTextDismiss;
        }

        saveStarRatingPreferences(srp);
    }

    /**
     * Set if the star rating dialog should be shown automatically
     *
     * @param shouldShow
     */
    void setShowDialogAutomatically(final boolean shouldShow) {
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
        srp.automaticRatingShouldBeShown = shouldShow;
        saveStarRatingPreferences(srp);
    }

    boolean getIfStarRatingShouldBeShownAutomatically() {
        StarRatingPreferences srp = loadStarRatingPreferences(_cly.countlyStore, L);
        return srp.automaticRatingShouldBeShown;
    }

    /**
     * Set if automatic star rating should be disabled for each new version.
     * By default automatic star rating will be shown for every new app version.
     * If this is set to true, star rating will be shown only once over apps lifetime
     *
     * @param disableAsking if set true, will not show star rating for every new app version
     */
    void setStarRatingDisableAskingForEachAppVersion(final boolean disableAsking) {
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
        srp.disabledAutomaticForNewVersions = disableAsking;
        saveStarRatingPreferences(srp);
    }

    /**
     * Register that a apps session has transpired. Will increase session counter and show automatic star rating if needed.
     *
     * @param context android context
     * @param starRatingCallback
     */
    void registerAppSession(final Context context, final StarRatingCallback starRatingCallback) {
        appSessionRegistered = true;
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);

        String currentAppVersion = deviceInfo.mp.getAppVersion(context);

        //a new app version is released, reset all counters
        //if we show the rating once per apps lifetime, don't reset the counters
        if (currentAppVersion != null && !currentAppVersion.equals(srp.appVersion) && !srp.disabledAutomaticForNewVersions) {
            srp.appVersion = currentAppVersion;
            srp.isShownForCurrentVersion = false;
            srp.sessionAmount = 0;
        }

        srp.sessionAmount++;
        if (srp.sessionAmount >= srp.sessionLimit && !srp.isShownForCurrentVersion && srp.automaticRatingShouldBeShown && !(srp.disabledAutomaticForNewVersions && srp.automaticHasBeenShown)) {
            showStarRatingDialogOnFirstActivity = true;
        }

        saveStarRatingPreferences(srp);
    }

    /**
     * Returns the session limit set for automatic star rating
     */
    static int getAutomaticStarRatingSessionLimitInternal(final StorageProvider sp, @NonNull ModuleLog L) {
        StarRatingPreferences srp = loadStarRatingPreferences(sp, L);
        return srp.sessionLimit;
    }

    /**
     * Returns how many sessions has star rating counted internally
     *
     * @return
     */
    int getCurrentVersionsSessionCountInternal(final StorageProvider sp) {
        StarRatingPreferences srp = loadStarRatingPreferences(sp, L);
        return srp.sessionAmount;
    }

    /**
     * Set the automatic star rating session count back to 0
     */
    void clearAutomaticStarRatingSessionCountInternal() {
        appSessionRegistered = false;
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
        srp.sessionAmount = 0;
        saveStarRatingPreferences(srp);
    }

    /**
     * Set if the star rating dialog is cancellable
     *
     * @param isCancellable
     */
    void setIfRatingDialogIsCancellableInternal(final boolean isCancellable) {
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
        srp.isDialogCancellable = isCancellable;
        saveStarRatingPreferences(srp);
    }

    /**
     * Class that handles star rating internal state
     */
    static class StarRatingPreferences {
        String appVersion = ""; //the name of the current version that we keep track of
        int sessionLimit = 5; //session limit for the automatic star rating
        int sessionAmount = 0; //session amount for the current version
        boolean isShownForCurrentVersion = false; //if automatic star rating has been shown for the current version
        boolean automaticRatingShouldBeShown = false; //if the automatic star rating should be shown
        boolean disabledAutomaticForNewVersions = false; //if the automatic star star should not be shown for every new apps version
        boolean automaticHasBeenShown = false; //if automatic star rating has been shown for any app's version
        boolean isDialogCancellable = true; //if star rating dialog is cancellable
        String dialogTextTitle = "App rating";
        String dialogTextMessage = "Please rate this app";
        String dialogTextDismiss = "Cancel";

        private static final String KEY_APP_VERSION = "sr_app_version";
        private static final String KEY_SESSION_LIMIT = "sr_session_limit";
        private static final String KEY_SESSION_AMOUNT = "sr_session_amount";
        private static final String KEY_IS_SHOWN_FOR_CURRENT = "sr_is_shown";
        private static final String KEY_AUTOMATIC_RATING_IS_SHOWN = "sr_is_automatic_shown";
        private static final String KEY_DISABLE_AUTOMATIC_NEW_VERSIONS = "sr_is_disable_automatic_new";
        private static final String KEY_AUTOMATIC_HAS_BEEN_SHOWN = "sr_automatic_has_been_shown";
        private static final String KEY_DIALOG_IS_CANCELLABLE = "sr_automatic_dialog_is_cancellable";
        private static final String KEY_DIALOG_TEXT_TITLE = "sr_text_title";
        private static final String KEY_DIALOG_TEXT_MESSAGE = "sr_text_message";
        private static final String KEY_DIALOG_TEXT_DISMISS = "sr_text_dismiss";

        /**
         * Create a JSONObject from the current state
         *
         * @return
         */
        JSONObject toJSON(@NonNull ModuleLog L) {
            final JSONObject json = new JSONObject();

            try {
                json.put(KEY_APP_VERSION, appVersion);
                json.put(KEY_SESSION_LIMIT, sessionLimit);
                json.put(KEY_SESSION_AMOUNT, sessionAmount);
                json.put(KEY_IS_SHOWN_FOR_CURRENT, isShownForCurrentVersion);
                json.put(KEY_AUTOMATIC_RATING_IS_SHOWN, automaticRatingShouldBeShown);
                json.put(KEY_DISABLE_AUTOMATIC_NEW_VERSIONS, disabledAutomaticForNewVersions);
                json.put(KEY_AUTOMATIC_HAS_BEEN_SHOWN, automaticHasBeenShown);
                json.put(KEY_DIALOG_IS_CANCELLABLE, isDialogCancellable);
                json.put(KEY_DIALOG_TEXT_TITLE, dialogTextTitle);
                json.put(KEY_DIALOG_TEXT_MESSAGE, dialogTextMessage);
                json.put(KEY_DIALOG_TEXT_DISMISS, dialogTextDismiss);
            } catch (JSONException e) {
                L.w("Got exception converting an StarRatingPreferences to JSON", e);
            }

            return json;
        }

        /**
         * Load the preference state from a JSONObject
         *
         * @param json
         * @return
         */
        static StarRatingPreferences fromJSON(final JSONObject json, @NonNull ModuleLog L) {

            StarRatingPreferences srp = new StarRatingPreferences();

            if (json != null) {
                try {
                    srp.appVersion = json.getString(KEY_APP_VERSION);
                    srp.sessionLimit = json.optInt(KEY_SESSION_LIMIT, 5);
                    srp.sessionAmount = json.optInt(KEY_SESSION_AMOUNT, 0);
                    srp.isShownForCurrentVersion = json.optBoolean(KEY_IS_SHOWN_FOR_CURRENT, false);
                    srp.automaticRatingShouldBeShown = json.optBoolean(KEY_AUTOMATIC_RATING_IS_SHOWN, true);
                    srp.disabledAutomaticForNewVersions = json.optBoolean(KEY_DISABLE_AUTOMATIC_NEW_VERSIONS, false);
                    srp.automaticHasBeenShown = json.optBoolean(KEY_AUTOMATIC_HAS_BEEN_SHOWN, false);
                    srp.isDialogCancellable = json.optBoolean(KEY_DIALOG_IS_CANCELLABLE, true);

                    if (!json.isNull(KEY_DIALOG_TEXT_TITLE)) {
                        srp.dialogTextTitle = json.getString(KEY_DIALOG_TEXT_TITLE);
                    }

                    if (!json.isNull(KEY_DIALOG_TEXT_MESSAGE)) {
                        srp.dialogTextMessage = json.getString(KEY_DIALOG_TEXT_MESSAGE);
                    }

                    if (!json.isNull(KEY_DIALOG_TEXT_DISMISS)) {
                        srp.dialogTextDismiss = json.getString(KEY_DIALOG_TEXT_DISMISS);
                    }
                } catch (JSONException e) {
                    L.w("Got exception converting JSON to a StarRatingPreferences", e);
                }
            }

            return srp;
        }
    }

    /**
     * Call to manually show star rating dialog
     *
     * @param context android context
     * @param callback
     */
    void showStarRatingInternal(final Context context, final StarRatingCallback callback) {
        StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
        showStarRatingCustom(context, srp.dialogTextTitle, srp.dialogTextMessage, srp.dialogTextDismiss, srp.isDialogCancellable, callback);
    }

    /**
     * Returns a object with the loaded preferences
     * TODO make this non static
     *
     * @return
     */
    static StarRatingPreferences loadStarRatingPreferences(final StorageProvider sp, @NonNull ModuleLog L) {
        String srpString = sp.getStarRatingPreferences();
        StarRatingPreferences srp;

        if (!"".equals(srpString)) {
            JSONObject srJSON;
            try {
                srJSON = new JSONObject(srpString);
                srp = StarRatingPreferences.fromJSON(srJSON, L);
            } catch (JSONException e) {
                L.w("[ModuleRatings] loadStarRatingPreferences, the stored preferences could not be read, " + e);
                srp = new StarRatingPreferences();
            }
        } else {
            srp = new StarRatingPreferences();
        }
        return srp;
    }

    /**
     * Method that created the star rating dialog
     *
     * @param context android context
     * @param title
     * @param message
     * @param cancelText
     * @param isCancellable
     * @param callback
     * @return the dialog shown, or null when the context is not an activity
     */
    @Nullable AlertDialog showStarRatingCustom(@NonNull final Context context, final String title, final String message, final String cancelText, final boolean isCancellable, @Nullable final StarRatingCallback callback) {
        if (!(context instanceof Activity)) {
            L.w("[ModuleRatings] Can't show star rating dialog, the provided context is not based off a activity");
            healthTracker.recordLogCode("w700");

            return null;
        }

        LayoutInflater inflater = (LayoutInflater) context.getSystemService(Context.LAYOUT_INFLATER_SERVICE);
        View dialogLayout = inflater.inflate(R.layout.star_rating_layout, null);
        RatingBar ratingBar = dialogLayout.findViewById(R.id.ratingBar);

        final AlertDialog.Builder builder = new AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(isCancellable)
            .setView(dialogLayout)
            .setOnCancelListener(new DialogInterface.OnCancelListener() {
                @Override
                public void onCancel(DialogInterface dialogInterface) {
                    if (callback != null) {
                        //call the dismiss callback ir the user clicks the back button or clicks outside the dialog
                        callback.onDismiss();
                    }
                }
            })
            .setPositiveButton(cancelText, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialogInterface, int i) {
                    if (callback != null) {
                        //call the dismiss callback if the user clicks the "dismiss" button
                        callback.onDismiss();
                    }
                }
            });

        final AlertDialog dialog = builder.create();
        keepHostSystemBarsHidden((Activity) context, dialog);
        dialog.show();

        ratingBar.setOnRatingBarChangeListener(new RatingBar.OnRatingBarChangeListener() {
            @Override
            public void onRatingChanged(RatingBar ratingBar, float v, boolean b) {
                int rating = (int) v;

                if (consentProvider.getConsent(Countly.CountlyFeatureNames.starRating)) {
                    Map<String, Object> segm = new HashMap<>();
                    segm.put("platform", "android");
                    segm.put("app_version", deviceInfo.mp.getAppVersion(context));
                    segm.put("rating", String.valueOf(rating));

                    eventProvider.recordEventInternal(ModuleFeedback.RATING_EVENT_KEY, segm, 1, 0, 0, null, null);
                }

                dialog.dismiss();
                if (callback != null) {
                    callback.onRate(rating);
                }
            }
        });
        return dialog;
    }

    /**
     * Hides on a dialog's window the system bars its host activity hides, so a dialog shown over a
     * full screen activity keeps the activity full screen. A dialog takes the window focus, and the
     * focused window decides which system bars are shown. Over an activity that shows its bars,
     * nothing changes. Call it before the dialog is shown.
     *
     * @param host the activity the dialog is shown over
     * @param dialog the dialog, not shown yet
     */
    static void keepHostSystemBarsHidden(@NonNull Activity host, @NonNull Dialog dialog) {
        Window dialogWindow = dialog.getWindow();
        HiddenBars hidden = readHiddenBars(host.getWindow());
        if (dialogWindow == null || hidden == null || !hidden.any()) {
            return;
        }
        applyHiddenBars(dialog, dialogWindow, hidden);
    }

    /**
     * The system bars a host activity hides, as {@link #readHiddenBars} reads them before a dialog
     * is shown over it.
     */
    static final class HiddenBars {
        /** The host's system UI flags when they hide a bar, to copy as they are; 0 otherwise. */
        int flags;
        /** Whether the host hides its status bar, by a system UI flag or by a full screen window. */
        boolean statusBar;
        /** From Android 11, the WindowInsets types of the bars the host's window sees hidden. */
        int insetTypes;
        /** From Android 11, how the host lets its hidden bars come back. */
        int behavior;

        /**
         * Whether the host hides any bar.
         *
         * @return true when there is something to keep hidden on the dialog
         */
        boolean any() {
            return flags != 0 || statusBar || insetTypes != 0;
        }
    }

    /**
     * Reads which system bars a host window hides: by its system UI flags, by a full screen window
     * and, from Android 11, as its window insets see them.
     *
     * @param hostWindow the host activity's window
     * @return the hidden bars, or null when there is no window, or no decor view yet, to read
     */
    @SuppressWarnings("deprecation")
    @Nullable
    static HiddenBars readHiddenBars(@Nullable Window hostWindow) {
        // peekDecorView leaves the decor view unbuilt: building it early makes a later requestWindowFeature of the host throw on older Android versions
        View hostDecor = hostWindow == null ? null : hostWindow.peekDecorView();
        if (hostDecor == null) {
            return null;
        }
        HiddenBars hidden = new HiddenBars();
        int hostFlags = hostDecor.getSystemUiVisibility();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // the window's flags also hold those set on other views of the host, such as its content view
            hostFlags |= hostDecor.getWindowSystemUiVisibility();
        }
        if ((hostFlags & (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)) != 0) {
            hidden.flags = hostFlags;
        }
        hidden.statusBar = (hostFlags & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0 || (hostWindow.getAttributes().flags & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0;
        readHiddenInsets(hostDecor, hidden);
        return hidden;
    }

    /**
     * From Android 11, adds the bars a host's window insets see hidden, as an app can hide them
     * through its WindowInsetsController, which leaves no flags to copy.
     *
     * @param hostDecor the host window's decor view
     * @param hidden the hidden bars read so far, which this adds to
     */
    private static void readHiddenInsets(@NonNull View hostDecor, @NonNull HiddenBars hidden) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        WindowInsets hostInsets = hostDecor.getRootWindowInsets();
        WindowInsetsController hostController = hostDecor.getWindowInsetsController();
        if (hostInsets == null || hostController == null) {
            return;
        }
        if (!hostInsets.isVisible(WindowInsets.Type.statusBars())) {
            hidden.insetTypes |= WindowInsets.Type.statusBars();
        }
        if (!hostInsets.isVisible(WindowInsets.Type.navigationBars())) {
            hidden.insetTypes |= WindowInsets.Type.navigationBars();
        }
        hidden.behavior = hostController.getSystemBarsBehavior();
    }

    /**
     * Hides the given bars on a dialog's window before it is shown.
     *
     * @param dialog the dialog, not shown yet
     * @param dialogWindow the dialog's window
     * @param hidden the bars its host hides
     */
    @SuppressWarnings("deprecation")
    private static void applyHiddenBars(@NonNull Dialog dialog, @NonNull Window dialogWindow, @NonNull HiddenBars hidden) {
        // Older Android versions refuse the dialog's window features once its decor view exists, so the dialog builds its content first
        dialog.create();
        View dialogDecor = dialogWindow.getDecorView();
        if (hidden.flags != 0) {
            dialogDecor.setSystemUiVisibility(hidden.flags);
        }
        // On older Android versions the status bar flag alone does not keep the status bar hidden while a dialog has the focus
        if (hidden.statusBar) {
            dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        if (hidden.insetTypes != 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController dialogController = dialogDecor.getWindowInsetsController();
            if (dialogController != null) {
                dialogController.setSystemBarsBehavior(hidden.behavior);
                dialogController.hide(hidden.insetTypes);
            }
        }
    }

    /// Countly webDialog user rating

    synchronized void showFeedbackPopupInternal(@Nullable final String widgetId, @Nullable final String closeButtonText, @Nullable final Activity activity, @Nullable final FeedbackRatingCallback devCallback) {
        L.d("[ModuleRatings] Showing Feedback popup for widget id: [" + widgetId + "]");

        if (widgetId == null || widgetId.isEmpty()) {
            if (devCallback != null) {
                devCallback.callback("Countly widgetId cannot be null or empty");
            }
            L.w("[ModuleRatings] Countly widgetId cannot be null or empty");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (activity == null) {
            if (devCallback != null) {
                devCallback.callback("When showing feedback popup, Activity can't be null");
            }
            L.w("[ModuleRatings] When showing feedback popup, Activity can't be null");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (!_cly.config_.webViewEnabled) {
            L.w("[ModuleRatings] showFeedbackPopupInternal, WebView is disabled via configuration, skipping");
            if (devCallback != null) {
                devCallback.callback("WebView is disabled via configuration");
            }
            return;
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.starRating)) {
            if (devCallback != null) {
                devCallback.callback("Consent is not granted");
            }
            return;
        }

        if (deviceIdProvider.isTemporaryIdEnabled()) {
            L.e("[ModuleRatings] feedback popup can't be shown when in temporary device ID mode");
            if (devCallback != null) {
                devCallback.callback("[ModuleRatings] feedback popup can't be shown when in temporary device ID mode");
            }
            return;
        }

        //check the device type
        final boolean deviceIsPhone;
        final boolean deviceIsTablet;
        final boolean deviceIsTv;

        deviceIsTv = Utils.isDeviceTv(activity);

        if (!deviceIsTv) {
            deviceIsPhone = !Utils.isDeviceTablet(activity);
            deviceIsTablet = Utils.isDeviceTablet(activity);
        } else {
            deviceIsTablet = false;
            deviceIsPhone = false;
        }

        String requestData = requestQueueProvider.prepareRatingWidgetRequest(widgetId);
        final String ratingWidgetUrl = UtilsDevice.appendThemeParam(baseInfoProvider.getServerURL() + "/feedback?widget_id=" + widgetId +
            "&device_id=" + UtilsNetworking.urlEncodeString(deviceIdProvider.getDeviceId()) +
            "&app_key=" + UtilsNetworking.urlEncodeString(baseInfoProvider.getAppKey()), activity);

        L.d("[ModuleRatings] rating widget url :[" + ratingWidgetUrl + "]");

        ConnectionProcessor cp = requestQueueProvider.createConnectionProcessor();
        final boolean networkingIsEnabled = cp.configProvider_.getNetworkingEnabled();

        iRGenerator.CreateImmediateRequestMaker().doWork(requestData, "/o/feedback/widget", cp, false, networkingIsEnabled, new ImmediateRequestMaker.InternalImmediateRequestCallback() {
            @Override
            public void callback(JSONObject checkResponse) {
                if (checkResponse == null) {
                    L.d("[ModuleRatings] Not possible to show Feedback popup for widget id: [" + widgetId + "], probably a lack of connection to the server");
                    if (devCallback != null) {
                        devCallback.callback("Not possible to show Rating popup, probably no internet connection or wrong widget id");
                    }
                    return;
                }

                if (!checkResponse.has("target_devices")) {
                    L.d("[ModuleRatings] Not possible to show Feedback popup for widget id: [" + widgetId + "], probably using a widget_id not intended for the rating widget");
                    if (devCallback != null) {
                        devCallback.callback("Not possible to show Rating popup, probably using a widget_id not intended for the rating widget");
                    }
                    return;
                }

                try {
                    JSONObject jDevices = checkResponse.getJSONObject("target_devices");

                    boolean showOnTv = jDevices.optBoolean("desktop", false);
                    boolean showOnPhone = jDevices.optBoolean("phone", false);
                    boolean showOnTablet = jDevices.optBoolean("tablet", false);

                    if ((deviceIsPhone && showOnPhone) || (deviceIsTablet && showOnTablet) || (deviceIsTv && showOnTv)) {
                        //it's possible to show the rating window on this device
                        L.d("[ModuleRatings] Showing Feedback popup for widget id: [" + widgetId + "]");

                        Handler handler = new Handler(Looper.getMainLooper());
                        handler.post(new Runnable() {
                            public void run() {
                                L.d("[ModuleRatings] Calling on main thread");

                                RatingDialogWebView webView = new RatingDialogWebView(activity);
                                webView.clearCache(true);
                                webView.clearHistory();
                                webView.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
                                webView.getSettings().setJavaScriptEnabled(true);
                                Utils.applyWebViewSecurityDefaults(webView.getSettings());
                                webView.setWebViewClient(new FeedbackDialogWebViewClient(_cly.config_.content.allowedIntentSchemes, L));
                                webView.loadUrl(ratingWidgetUrl);

                                AlertDialog.Builder builder = new AlertDialog.Builder(activity);
                                builder.setView(webView);
                                if (closeButtonText != null && !closeButtonText.isEmpty()) {
                                    builder.setNeutralButton(closeButtonText, new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface dialog, int which) {
                                            L.d("[ModuleRatings] Calling callback from 'close' button");
                                            if (devCallback != null) {
                                                devCallback.callback(null);
                                            }
                                        }
                                    });
                                }
                                builder.show();
                            }
                        });
                    } else {
                        if (devCallback != null) {
                            devCallback.callback("Rating dialog is not meant for this form factor");
                        }
                    }
                } catch (JSONException e) {
                    L.e("[ModuleRatings] Encountered a issue while trying to parse the results of the widget config", e);
                }
            }
        }, L);
    }

    static class RatingDialogWebView extends WebView {
        public RatingDialogWebView(Context context) {
            super(context);
        }

        /**
         * Without this override, the keyboard is not showing
         */
        @Override
        public boolean onCheckIsTextEditor() {
            return true;
        }
    }

    static class FeedbackDialogWebViewClient extends WebViewClient {

        WebViewUrlListener listener;
        // Scheme policy for outbound links / sub-resources, shared with the content overlay. Empty or
        // null -> default denylist; non-empty -> allow-list mode (sourced from config.content).
        private final Set<String> allowedSchemes;

        // Logger of the instance that opened this dialog. Blocked-scheme decisions are security
        // relevant, so they must reach that instance's log listener, not the default instance's.
        @NonNull private final ModuleLog L;

        FeedbackDialogWebViewClient(Set<String> allowedSchemes, @NonNull ModuleLog L) {
            super();
            this.allowedSchemes = allowedSchemes;
            this.L = L;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();

            if (listener != null && listener.onUrl(url, view)) {
                return true;
            }

            // Filter out outgoing calls
            if (url.endsWith("cly_x_int=1")) {
                Uri link = Uri.parse(url);
                // Apply the shared scheme policy so dangerous schemes such as file/content/javascript
                // are not dispatched to ACTION_VIEW from server content, honoring any configured
                // allow-list the same way the content overlay does.
                if (!Utils.isExternalSchemeAllowed(link.getScheme(), allowedSchemes)) {
                    L.w("[FeedbackDialogWebViewClient] Blocked link with disallowed scheme: [" + link.getScheme() + "]");
                    return true;
                }
                Intent intent = new Intent(Intent.ACTION_VIEW, link);
                view.getContext().startActivity(intent);
                return true;
            }
            return false;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
            return interceptScheme(url == null ? null : Uri.parse(url));
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return interceptScheme(request.getUrl());
        }

        // Blocks dangerous sub-resource schemes (file/content/javascript/jar/zip/intent/data),
        // mirroring CountlyWebViewClient. https (the content itself) always loads; other schemes
        // follow the configured allow-list / default denylist.
        private WebResourceResponse interceptScheme(Uri uri) {
            String scheme = uri == null ? null : uri.getScheme();
            if (!Utils.isWebContentSchemeAllowed(scheme, allowedSchemes)) {
                L.v("[FeedbackDialogWebViewClient] Blocked sub-resource with disallowed scheme: [" + uri + "]");
                return Utils.blankWebResourceResponse();
            }
            return null;
        }
    }

    @Override
    void callbackOnActivityResumed(Activity activity) {
        if (showStarRatingDialogOnFirstActivity) {
            StarRatingPreferences srp = loadStarRatingPreferences(storageProvider, L);
            srp.isShownForCurrentVersion = true;
            srp.automaticHasBeenShown = true;

            showStarRatingInternal(activity, starRatingCallback_);

            saveStarRatingPreferences(srp);
            showStarRatingDialogOnFirstActivity = false;
        }
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        //do star rating related things
        if (!appSessionRegistered && consentProvider.getConsent(Countly.CountlyFeatureNames.starRating)) {
            registerAppSession(config.context, starRatingCallback_);
        }
    }

    @Override
    void halt() {

    }

    public class Ratings {
        /**
         * Record user rating widget manually without showing any message dialog.
         *
         * @param widgetId widget ID to which this rating will be tied. You get it from the dashboard
         * @param rating value from 1 to 5 that will be set as the rating value
         * @param email email of the user
         * @param comment comment set by the user
         * @param userCanBeContacted set true if the user wants you to contact him
         */
        public void recordRatingWidgetWithID(String widgetId, int rating, String email, String comment, boolean userCanBeContacted) {
            synchronized (_cly) {
                L.i("[Ratings] Calling recordRatingWidgetWithID");

                if (widgetId == null || widgetId.isEmpty()) {
                    throw new IllegalStateException("A valid widgetID must be provided. The current one is either null or empty");
                }

                recordManualRatingInternal(widgetId, rating, email, comment, userCanBeContacted);
            }
        }

        /**
         * Show the rating widget dialog to the user
         *
         * @param widgetId ID that identifies this dialog
         */
        public void presentRatingWidgetWithID(final String widgetId, final String closeButtonText, final Activity activity, final FeedbackRatingCallback callback) {
            synchronized (_cly) {
                L.i("[Ratings] Calling presentRatingWidgetWithID");

                showFeedbackPopupInternal(widgetId, closeButtonText, activity, callback);
            }
        }

        /**
         * Shows the star rating dialog
         *
         * @param activity the activity that will own the dialog
         * @param callback callback for the star rating dialog "rate" and "dismiss" events
         */
        public void showStarRating(Activity activity, StarRatingCallback callback) {
            synchronized (_cly) {
                L.i("[Ratings] Calling showStarRating");

                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.starRating)) {
                    return;
                }

                showStarRatingInternal(activity, callback);
            }
        }

        /**
         * Returns how many sessions has star rating counted internally for the current apps version
         *
         * @return
         */
        public int getCurrentVersionsSessionCount() {
            synchronized (_cly) {
                int sessionCount = getCurrentVersionsSessionCountInternal(_cly.countlyStore);

                L.i("[Ratings] Getting star rating current version session count: [" + sessionCount + "]");

                return sessionCount;
            }
        }

        /**
         * Set the automatic star rating session count back to 0
         */
        public void clearAutomaticStarRatingSessionCount() {
            synchronized (_cly) {
                L.i("[Ratings] Clearing star rating session count");

                clearAutomaticStarRatingSessionCountInternal();
            }
        }

        /**
         * Returns the session limit set for automatic star rating
         */
        public int getAutomaticStarRatingSessionLimit() {
            synchronized (_cly) {
                int sessionLimit = ModuleRatings.getAutomaticStarRatingSessionLimitInternal(_cly.countlyStore, L);

                L.i("[Ratings] Getting automatic star rating session limit: [" + sessionLimit + "]");

                return sessionLimit;
            }
        }
    }
}
