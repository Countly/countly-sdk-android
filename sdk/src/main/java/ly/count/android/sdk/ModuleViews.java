package ly.count.android.sdk;

import android.app.Activity;
import android.content.res.Configuration;
import android.content.res.Resources;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ModuleViews extends ModuleBase implements ViewIdProvider {
    private String currentViewID = null;
    private String previousViewID = null;

    String previousViewName = "";
    String currentViewName = "";
    private boolean firstView = true;
    boolean autoViewTracker = false;
    boolean restartManualViews = true;
    boolean automaticTrackingShouldUseShortName = false;

    //track orientation changes
    boolean trackOrientationChanges;

    int currentOrientation = -1;
    final static String ORIENTATION_EVENT_KEY = "[CLY]_orientation";

    final static String VIEW_EVENT_KEY = "[CLY]_view";

    Class[] autoTrackingActivityExceptions = null;//excluded activities from automatic view tracking

    WeakReference<Activity> automaticViewActivity = null;//the activity the last automatic view was started for

    Map<String, Object> automaticViewSegmentation = new HashMap<>();//automatic view segmentation

    final Map<String, ViewData> viewDataMap = new ConcurrentHashMap<>(); // map viewIDs to its viewData

    //Maps every view ID that was handed out to the host to the ID its view is open under now. A view closed on
    //background and reopened on foreground gets a fresh ID, so without this the ID the host saved stops resolving.
    final Map<String, String> restartedViewIDs = new ConcurrentHashMap<>();

    long viewTrackingOffSinceSeconds = 0; // on UtilsTime.monotonicTimeSeconds(); 0 while view tracking is on

    SafeIDGenerator safeViewIDGenerator;

    String[] reservedSegmentationKeysViews = { "name", "visit", "start", "segment" };

    public @NonNull String getCurrentViewId() {
        return currentViewID == null ? "" : currentViewID;
    }

    public @NonNull String getPreviousViewId() {
        return previousViewID == null ? "" : previousViewID;
    }

    static class ViewData {
        String viewID;
        long viewStartTimeSeconds; // on UtilsTime.monotonicTimeSeconds(); if this is 0 then the view is not started yet or was paused
        String viewName;
        boolean isAutoStoppedView = false;//views started with "startAutoStoppedView" would have this as "true". If set to "true" views should be automatically closed when another one is started.
        Map<String, Object> viewSegmentation = null; // segmentation that can be updated while a view is on
        boolean willStartAgain = false; // if this is true, the view will be started again when the app comes back to the foreground
    }

    //interface for SDK users
    final Views viewsInterface;

    /**
     * Checks the Countly config Object. Turns on/off the flags for view tracking accordingly.
     * And initiates the Views interface for the developer to interact with the SDK/ModuleViews.
     */
    ModuleViews(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleViews] Initializing");

        if (config.enableAutomaticViewTracking) {
            L.d("[ModuleViews] Enabling automatic view tracking");
            autoViewTracker = config.enableAutomaticViewTracking;
        }

        if (config.autoTrackingUseShortName) {
            L.d("[ModuleViews] Enabling automatic view tracking short names");
            automaticTrackingShouldUseShortName = config.autoTrackingUseShortName;
        }

        config.viewIdProvider = this;
        safeViewIDGenerator = config.safeViewIDGenerator;

        //Copy first: setGlobalViewSegmentationInternal truncates keys/values and drops entries past the
        //segmentation limit IN PLACE, and config.globalViewSegmentation is the developer's own map held by
        //reference. Truncating it would apply THIS instance's resolved limits to the shared config, so a
        //second instance built from the same config would only ever see the already-truncated entries.
        setGlobalViewSegmentationInternal(config.globalViewSegmentation == null ? null : new LinkedHashMap<>(config.globalViewSegmentation));
        autoTrackingActivityExceptions = config.automaticViewTrackingExceptions;
        trackOrientationChanges = config.trackOrientationChange;
        restartManualViews = !config.disableViewRestartForManualRecording;

        viewsInterface = new Views();
    }

    /**
     * Checks the provided Segmentation by the user. Sanitizes it
     * and transfers the data into an internal Segmentation Object.
     */
    void setGlobalViewSegmentationInternal(@Nullable Map<String, Object> segmentation) {
        L.d("[ModuleViews] Calling setGlobalViewSegmentationInternal with[" + (segmentation == null ? "null" : segmentation.size()) + "] entries");

        automaticViewSegmentation.clear();

        applyLimitsToViewSegmentation(segmentation, "setGlobalViewSegmentationInternal", automaticViewSegmentation);
    }

    public void updateGlobalViewSegmentationInternal(@NonNull Map<String, Object> segmentation) {
        applyLimitsToViewSegmentation(segmentation, "updateGlobalViewSegmentationInternal", automaticViewSegmentation);
    }

    /**
     * Checks if the current Activity is in the Activity Exception list
     *
     * @return boolean - true if in the list, false else
     */
    boolean isActivityInExceptionList(Activity act) {
        if (autoTrackingActivityExceptions == null) {
            return false;
        }

        for (Class autoTrackingActivityException : autoTrackingActivityExceptions) {
            if (act.getClass().equals(autoTrackingActivityException)) {
                return true;
            }
        }

        return false;
    }

    /**
     * This should be called in case a new session starts so that we could identify the new "first view"
     */
    public void resetFirstView() {
        firstView = true;
    }

    Map<String, Object> CreateViewEventSegmentation(@NonNull ViewData vd, boolean firstView, boolean visit, @NonNull Map<String, Object> customViewSegmentation) {
        Map<String, Object> viewSegmentation = new ConcurrentHashMap<>(customViewSegmentation);

        String truncatedViewName = UtilsInternalLimits.truncateKeyLength(vd.viewName, _cly.sdkInternalLimits_.maxKeyLength, L, "[ModuleViews] CreateViewEventSegmentation");
        viewSegmentation.put("name", truncatedViewName);
        if (visit) {
            viewSegmentation.put("visit", "1");
        }
        if (firstView) {
            viewSegmentation.put("start", "1");
        }
        viewSegmentation.put("segment", "Android");

        return viewSegmentation;
    }

    /**
     * Resolves a view ID the host is holding into the ID its view is open under now.
     *
     * @param viewID String - view ID as it was handed out to the host
     * @return String - the ID the view is currently tracked with, or the provided one if it was never restarted
     */
    @NonNull String currentIDFor(@NonNull String viewID) {
        String currentViewID = restartedViewIDs.get(viewID);

        if (currentViewID == null) {
            return viewID;
        }

        L.d("[ModuleViews] currentIDFor, view ID:[" + viewID + "] was restarted, resolving to:[" + currentViewID + "]");
        return currentViewID;
    }

    /**
     * Records that a view which was open under one ID is now open under another one, so that every ID the host
     * was ever given for that view keeps resolving.
     *
     * @param oldViewID String - ID the view was open under before it was restarted
     * @param newViewID String - ID the view is open under now
     */
    void rememberRestartedView(@NonNull String oldViewID, @NonNull String newViewID) {
        for (Map.Entry<String, String> entry : restartedViewIDs.entrySet()) {
            if (oldViewID.equals(entry.getValue())) {
                entry.setValue(newViewID);
            }
        }

        restartedViewIDs.put(oldViewID, newViewID);
    }

    /**
     * Drops every ID that resolves to the provided view ID, and the entry for the view ID itself. Called when a
     * view is finally stopped and none of its IDs should resolve any more.
     *
     * @param viewID String - ID the view was open under when it was stopped
     */
    void forgetRestartedView(@NonNull String viewID) {
        Iterator<Map.Entry<String, String>> iterator = restartedViewIDs.entrySet().iterator();

        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            if (viewID.equals(entry.getKey()) || viewID.equals(entry.getValue())) {
                iterator.remove();
            }
        }
    }

    void autoCloseRequiredViews(boolean closeAllViews, @Nullable Map<String, Object> customViewSegmentation) {
        L.d("[ModuleViews] autoCloseRequiredViews");
        List<ViewData> viewsToRemove = new ArrayList<>(1);

        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            if (closeAllViews || (!vd.willStartAgain && vd.isAutoStoppedView)) {
                viewsToRemove.add(vd);
            }
        }

        if (!viewsToRemove.isEmpty()) {
            L.d("[ModuleViews] autoCloseRequiredViews, about to close [" + viewsToRemove.size() + "] views");
        }

        for (ViewData vd : viewsToRemove) {
            if (!vd.willStartAgain) {
                stopViewWithIDInternal(vd.viewID, customViewSegmentation);
            } else if (closeAllViews) {
                //if we are closing all views, we should remove the view from the cache
                viewDataMap.remove(vd.viewID);
                forgetRestartedView(vd.viewID);
            }
        }
    }

    /**
     * Record a view manually, without automatic tracking
     * or tracks a view that is not automatically tracked
     * like a fragment, Message box or a transparent Activity
     * with segmentation if provided. (This is the internal function)
     *
     * @param viewName String - name of the view
     * @param customViewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
     * @return Returns link to Countly for call chaining
     */
    @Nullable String startViewInternal(@Nullable String viewName, @Nullable Map<String, Object> customViewSegmentation, boolean viewShouldBeAutomaticallyStopped) {
        if (!_cly.isInitialized()) {
            L.e("Countly.sharedInstance().init must be called before startViewInternal");
            return null;
        }

        if (viewName == null || viewName.isEmpty()) {
            L.w("[ModuleViews] startViewInternal, Trying to record view with null or empty view name, ignoring request");
            healthTracker.recordLogCode("w710", "views");
            return null;
        }

        if (!configProvider.getViewTrackingEnabled()) {
            L.d("[ModuleViews] startViewInternal, View tracking is disabled, ignoring call, view will not be started view name:[" + viewName + "]");
            //the user left the screen of the running auto-stopped view all the same, so it ends, without an event
            autoCloseRequiredViews(false, null);
            return null;
        }

        if (L.logEnabled()) {
            int segmCount = 0;
            if (customViewSegmentation != null) {
                segmCount = customViewSegmentation.size();
            }
            L.d("[ModuleViews] Recording view with name: [" + viewName + "], previous view ID:[" + currentViewID + "] custom view segment count:[" + segmCount + "], first:[" + firstView + "], autoStop:[" + viewShouldBeAutomaticallyStopped + "]");
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.views)) {
            L.d("[ModuleViews] startViewInternal, no consent given for views, the view will not be started, view name:[" + viewName + "]");
            //an ID all the same, as a Kotlin app can keep it in a variable that is never null
            return safeViewIDGenerator.GenerateValue();
        }

        //stop views that should be automatically stopped
        //no segmentation should be used in this case
        autoCloseRequiredViews(false, null);

        ViewData currentViewData = new ViewData();
        currentViewData.viewID = safeViewIDGenerator.GenerateValue();
        currentViewData.viewName = viewName;
        currentViewData.viewStartTimeSeconds = UtilsTime.monotonicTimeSeconds();
        currentViewData.isAutoStoppedView = viewShouldBeAutomaticallyStopped;

        viewDataMap.put(currentViewData.viewID, currentViewData);
        previousViewID = currentViewID;
        previousViewName = currentViewName;
        currentViewID = currentViewData.viewID;
        currentViewName = viewName;

        Map<String, Object> accumulatedEventSegm = new HashMap<>(automaticViewSegmentation);

        applyLimitsToViewSegmentation(customViewSegmentation, "startViewInternal", accumulatedEventSegm);

        //Read once into a local: teardown nulls moduleSessions, and this runs on the main thread via
        //onActivityStarted. A missing sessions module means there is no session, which is the same answer
        //sessionIsRunning() would give.
        ModuleSessions sessionsModule = sibling(_cly.moduleSessions);
        boolean firstViewInSession = firstView && sessionsModule != null && sessionsModule.sessionIsRunning();

        Map<String, Object> viewSegmentation = CreateViewEventSegmentation(currentViewData, firstViewInSession, true, accumulatedEventSegm);

        if (firstViewInSession) {
            L.d("[ModuleViews] Recording view as the first one in the session. [" + viewName + "]");
            firstView = false;
        }

        eventProvider.recordEventInternal(VIEW_EVENT_KEY, viewSegmentation, 1, 0, 0, null, currentViewData.viewID);

        return currentViewData.viewID;
    }

    /**
     * @param viewId the ID of a running view
     * @return the view's name as the app passed it, before the internal limits cut it, or null for an unknown view
     */
    @Nullable String viewNameFor(@Nullable String viewId) {
        if (viewId == null) {
            return null;
        }
        ViewData viewData = viewDataMap.get(viewId);
        return viewData != null ? viewData.viewName : null;
    }

    void stopViewWithNameInternal(@Nullable String viewName, @Nullable Map<String, Object> customViewSegmentation) {
        if (viewName == null || viewName.isEmpty()) {
            L.w("[ModuleViews] stopViewWithNameInternal, Trying to record view with null or empty view name, ignoring request");
            healthTracker.recordLogCode("w700", "views");
            return;
        }

        String viewID = null;

        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            if (vd != null && viewName.equals(vd.viewName)) {
                viewID = entry.getKey();
            }
        }

        if (viewID == null) {
            L.w("[ModuleViews] stopViewWithNameInternal, No view entry found with the provided name :[" + viewName + "]");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        stopViewWithIDInternal(viewID, customViewSegmentation);
    }

    void stopViewWithIDInternal(@Nullable String viewID, @Nullable Map<String, Object> customViewSegmentation) {
        if (viewID == null || viewID.isEmpty()) {
            L.w("[ModuleViews] stopViewWithIDInternal, Trying to record view with null or empty view ID, ignoring request");
            healthTracker.recordLogCode("w700", "views");
            return;
        }

        final String currentID = currentIDFor(viewID);

        //todo extract common checks
        if (!viewDataMap.containsKey(currentID)) {
            L.w("[ModuleViews] stopViewWithIDInternal, there is no view with the provided view id to close");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        ViewData vd = viewDataMap.get(currentID);
        if (vd == null) {
            L.e("[ModuleViews] stopViewWithIDInternal, view id:[" + currentID + "] has a 'null' value. This should not be happening");
            return;
        }

        L.d("[ModuleViews] View [" + vd.viewName + "], id:[" + vd.viewID + "] is getting closed, reporting duration: [" + (UtilsTime.monotonicTimeSeconds() - vd.viewStartTimeSeconds) + "] s, current timestamp: [" + UtilsTime.currentTimestampSeconds() + "]");

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.views)) {
            L.v("[ModuleViews] stopViewWithIDInternal, no consent given for views, ignoring call");
            return;
        }

        recordViewEndEvent(vd, customViewSegmentation, "stopViewWithIDInternal");

        if (!vd.willStartAgain) {
            viewDataMap.remove(vd.viewID);
            forgetRestartedView(vd.viewID);
        }
    }

    void recordViewEndEvent(ViewData vd, @Nullable Map<String, Object> customViewSegmentation, String viewRecordingSource) {
        if (!configProvider.getViewTrackingEnabled()) {
            //its time so far is not counted later either: an end recorded once view tracking is back on carries none of it
            L.d("[ModuleViews] " + viewRecordingSource + ", View tracking is disabled, no end event is recorded, view name:[" + vd.viewName + "]");
            vd.viewStartTimeSeconds = 0;
            return;
        }

        long lastElapsedDurationSeconds = 0;
        //we sanity check the time component and print error in case of problem
        if (vd.viewStartTimeSeconds < 0) {
            L.e("[ModuleViews] " + viewRecordingSource + ", view start time value is not normal: [" + vd.viewStartTimeSeconds + "], ignoring that duration");
        } else if (vd.viewStartTimeSeconds == 0) {
            L.i("[ModuleViews] " + viewRecordingSource + ", view is either paused or didn't run, ignoring start timestamp");
        } else {
            lastElapsedDurationSeconds = UtilsTime.monotonicTimeSeconds() - vd.viewStartTimeSeconds;
        }

        //only record view if the view name is not null
        if (vd.viewName == null) {
            L.e("[ModuleViews] recordViewEndEvent, view has no internal name, ignoring it");
            return;
        }

        Map<String, Object> accumulatedEventSegm = new HashMap<>(automaticViewSegmentation);
        if (vd.viewSegmentation != null) {
            accumulatedEventSegm.putAll(vd.viewSegmentation);
        }
        applyLimitsToViewSegmentation(customViewSegmentation, "recordViewEndEvent", accumulatedEventSegm);

        UtilsInternalLimits.truncateSegmentationValues(accumulatedEventSegm, _cly.sdkInternalLimits_.maxSegmentationValues, "[ModuleViews] recordViewEndEvent", L);

        long viewDurationSeconds = lastElapsedDurationSeconds;
        Map<String, Object> segments = CreateViewEventSegmentation(vd, false, false, accumulatedEventSegm);
        eventProvider.recordEventInternal(VIEW_EVENT_KEY, segments, 1, 0, viewDurationSeconds, null, vd.viewID);
    }

    void pauseViewWithIDInternal(String viewID) {
        if (viewID == null || viewID.isEmpty()) {
            L.w("[ModuleViews] pauseViewWithIDInternal, Trying to record view with null or empty view ID, ignoring request");
            healthTracker.recordLogCode("w700", "views");
            return;
        }

        final String currentID = currentIDFor(viewID);

        if (!viewDataMap.containsKey(currentID)) {
            L.w("[ModuleViews] pauseViewWithIDInternal, there is no view with the provided view id to pause");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        ViewData vd = viewDataMap.get(currentID);
        if (vd == null) {
            L.e("[ModuleViews] pauseViewWithIDInternal, view id:[" + currentID + "] has a 'null' value. This should not be happening");
            return;
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.views)) {
            return;
        }

        L.d("[ModuleViews] pauseViewWithIDInternal, pausing view for ID:[" + currentID + "], name:[" + vd.viewName + "]");

        if (vd.willStartAgain) {
            L.d("[ModuleViews] pauseViewWithIDInternal, the app went to the background, which already ended the view, nothing to pause. ID:[" + currentID + "], name:[" + vd.viewName + "]");
            return;
        }

        if (vd.viewStartTimeSeconds == 0) {
            L.w("[ModuleViews] pauseViewWithIDInternal, pausing a view that is already paused. ID:[" + currentID + "], name:[" + vd.viewName + "]");
            healthTracker.recordLogCode("w731", "views");
            return;
        }

        recordViewEndEvent(vd, null, "pauseViewWithIDInternal");

        vd.viewStartTimeSeconds = 0;
    }

    void resumeViewWithIDInternal(String viewID) {
        if (viewID == null || viewID.isEmpty()) {
            L.w("[ModuleViews] resumeViewWithIDInternal, Trying to record view with null or empty view ID, ignoring request");
            healthTracker.recordLogCode("w700", "views");
            return;
        }

        final String currentID = currentIDFor(viewID);

        if (!viewDataMap.containsKey(currentID)) {
            L.w("[ModuleViews] resumeViewWithIDInternal, there is no view with the provided view id to resume");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        ViewData vd = viewDataMap.get(currentID);
        if (vd == null) {
            L.e("[ModuleViews] resumeViewWithIDInternal, view id:[" + currentID + "] has a 'null' value. This should not be happening");
            return;
        }

        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.views)) {
            return;
        }

        L.d("[ModuleViews] resumeViewWithIDInternal, resuming view for ID:[" + currentID + "], name:[" + vd.viewName + "]");

        if (vd.viewStartTimeSeconds > 0) {
            L.w("[ModuleViews] resumeViewWithIDInternal, resuming a view that is already running. ID:[" + currentID + "], name:[" + vd.viewName + "]");
            healthTracker.recordLogCode("w731", "views");
            return;
        }

        vd.viewStartTimeSeconds = UtilsTime.monotonicTimeSeconds();
    }

    public void addSegmentationToViewWithIDInternal(@Nullable String viewID, @Nullable Map<String, Object> viewSegmentation) {
        if (viewID == null || viewSegmentation == null || viewID.isEmpty() || viewSegmentation.isEmpty()) {
            L.w("[Views] addSegmentationToViewWithID, null or empty parameters provided");
            healthTracker.recordLogCode("w700", "views");
            return;
        }

        final String currentID = currentIDFor(viewID);

        if (!viewDataMap.containsKey(currentID)) {
            L.w("[ModuleViews] addSegmentationToViewWithID, there is no view with the provided view id");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        ViewData vd = viewDataMap.get(currentID);
        if (vd == null) {
            L.e("[ModuleViews] addSegmentationToViewWithID, view id:[" + currentID + "] has a 'null' view data. This should not be happening");
            return;
        }

        if (vd.viewSegmentation == null) {
            vd.viewSegmentation = new HashMap<>();
        }

        applyLimitsToViewSegmentation(viewSegmentation, "addSegmentationToViewWithIDInternal", vd.viewSegmentation);
    }

    private void applyLimitsToViewSegmentation(@Nullable Map<String, Object> viewSegmentation, @NonNull String function, @NonNull Map<String, Object> source) {
        final Map<String, Object> segmentation = viewSegmentation == null ? new HashMap<>() : viewSegmentation;

        assert source != null;
        assert function != null;

        UtilsInternalLimits.removeReservedKeysFromSegmentation(segmentation, reservedSegmentationKeysViews, "[ModuleViews] " + function + ", ", L);
        UtilsInternalLimits.applySdkInternalLimitsToSegmentation(segmentation, _cly.sdkInternalLimits_, L, "[ModuleViews] " + function);
        source.putAll(segmentation);
        UtilsInternalLimits.truncateSegmentationValues(source, _cly.sdkInternalLimits_.maxSegmentationValues, "[ModuleViews] " + function, L);
    }

    public void addSegmentationToViewWithNameInternal(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
        String viewID = null;

        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            if (vd != null && viewName != null && viewName.equals(vd.viewName)) {
                viewID = entry.getKey();
            }
        }

        if (viewID == null) {
            L.w("[ModuleViews] addSegmentationToViewWithName, No view entry found with the provided name :[" + viewName + "]");
            healthTracker.recordLogCode("w730", "views");
            return;
        }

        L.i("[ModuleViews] Will add segmentation for view: [" + viewName + "] with ID:[" + viewID + "]");

        addSegmentationToViewWithIDInternal(viewID, viewSegmentation);
    }

    void stopAllViewsInternal(Map<String, Object> viewSegmentation) {
        L.d("[ModuleViews] stopAllViewsInternal");

        autoCloseRequiredViews(true, viewSegmentation);
    }

    void updateOrientation(int newOrientation, boolean forceSend) {
        L.d("[ModuleViews] updateOrientation,  forceSend: [" + forceSend + "]");
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.users)) {
            L.d("[ModuleViews] updateOrientation, no consent given for users, skipping orientation tracking");
            return;
        }

        if (!forceSend && currentOrientation == newOrientation) {
            L.d("[ModuleViews] updateOrientation, orientation did not change, skipping");
            return;
        }

        L.i("[ModuleViews] updateOrientation, new orientation:[" + newOrientation + "], current orientation:[" + currentOrientation + "], landscape:[" + Configuration.ORIENTATION_LANDSCAPE + "], portrait:[" + Configuration.ORIENTATION_PORTRAIT + "]");

        currentOrientation = newOrientation;

        Map<String, Object> segm = new HashMap<>();

        if (currentOrientation == Configuration.ORIENTATION_PORTRAIT) {
            segm.put("mode", "portrait");
        } else {
            segm.put("mode", "landscape");
        }

        eventProvider.recordEventInternal(ORIENTATION_EVENT_KEY, segm, 1, 0, 0, null, null);
    }

    void updateOrientation(int newOrientation) {
        updateOrientation(newOrientation, false);
    }

    void stopRunningViewsAndSend() {
        L.d("[ModuleViews] stopRunningViewsAndSend, going to the background and stopping views");
        for (Map.Entry<String, ViewData> entry : viewDataMap.entrySet()) {
            ViewData vd = entry.getValue();
            vd.willStartAgain = true;
            stopViewWithIDInternal(vd.viewID, null);
        }
    }

    /**
     * Whether views were stopped because the app went to the background and wait for the foreground to start again
     *
     * @return true when at least one view waits to start again
     */
    boolean hasViewsWaitingToStartAgain() {
        for (ViewData vd : viewDataMap.values()) {
            if (vd.willStartAgain) {
                return true;
            }
        }
        return false;
    }

    void startStoppedViews() {
        L.d("[ModuleViews] startStoppedViews, app is coming back to the foreground, starting views that were stopped");

        //auto-stopped views come back last: a regular view started after one would close it at once
        List<ViewData> autoStoppedViews = new ArrayList<>(1);
        Iterator<Map.Entry<String, ViewData>> iterator = viewDataMap.entrySet().iterator();
        while (iterator.hasNext()) {
            ViewData vd = iterator.next().getValue();
            if (!vd.willStartAgain) {
                continue;
            }
            iterator.remove();
            if (vd.isAutoStoppedView) {
                autoStoppedViews.add(vd);
            } else {
                restartStoppedView(vd);
            }
        }

        for (ViewData vd : autoStoppedViews) {
            restartStoppedView(vd);
        }
    }

    /**
     * Starts a view that was stopped on background again, and keeps every ID the host was given for it resolving
     * to the ID it is open under now.
     *
     * @param vd ViewData - the view that was stopped on background
     */
    private void restartStoppedView(@NonNull ViewData vd) {
        String restartedViewID = startViewInternal(vd.viewName, vd.viewSegmentation, vd.isAutoStoppedView);

        ViewData restartedView = restartedViewID == null ? null : viewDataMap.get(restartedViewID);
        if (restartedView != null && vd.viewSegmentation != null) {
            //the segmentation added to the view stays with it for its end and every later restart
            restartedView.viewSegmentation = new HashMap<>(vd.viewSegmentation);
        }

        if (restartedViewID == null) {
            //the view could not be reopened, so no ID the host holds for it points anywhere any more
            forgetRestartedView(vd.viewID);
        } else {
            rememberRestartedView(vd.viewID, restartedViewID);
        }
    }

    @Override
    void onConfigurationChanged(Configuration newConfig) {
        if (trackOrientationChanges) {
            Integer orient = getOrientationFromConfiguration(newConfig);
            if (orient != null) {
                updateOrientation(orient);
            }
        }
    }

    /**
     * Keeps the time view tracking is off out of the views that run through it: once it is back on, their start moves
     * forward by that time.
     */
    @Override
    void onSdkConfigurationChanged(@NonNull CountlyConfig config) {
        long now = UtilsTime.monotonicTimeSeconds();
        if (!configProvider.getViewTrackingEnabled()) {
            if (viewTrackingOffSinceSeconds == 0) {
                viewTrackingOffSinceSeconds = now;
            }
            return;
        }

        if (viewTrackingOffSinceSeconds == 0) {
            return;
        }

        for (ViewData vd : viewDataMap.values()) {
            if (vd.viewStartTimeSeconds > 0) {
                //a view resumed while view tracking was off started later than that
                vd.viewStartTimeSeconds += now - Math.max(viewTrackingOffSinceSeconds, vd.viewStartTimeSeconds);
            }
        }
        viewTrackingOffSinceSeconds = 0;
    }

    /**
     * Stops the running views before the "views" consent is removed. While the user is undecided nothing of them was sent, so
     * the last one is forgotten too, and later views and events do not name it.
     */
    @Override
    void consentWillChange(@NonNull List<String> consentThatWillChange, final boolean isConsentGiven) {
        if (consentThatWillChange.contains(Countly.CountlyFeatureNames.views) && !isConsentGiven) {
            stopAllViewsInternal(null);
            if (consentProvider.isConsentUndecided()) {
                currentViewID = null;
                currentViewName = "";
            }
        }
    }

    @Override
    void onActivityStopped(int updatedActivityCount) {
        //only for an app that is closed or minimised: from one activity to the next, the start of the next one ends the view
        if (configProvider.getAutomaticViewTrackingEnabled() && updatedActivityCount <= 0 && currentViewID != null && viewDataMap.containsKey(currentViewID)) {
            stopViewWithIDInternal(currentViewID, null);
        }

        if (updatedActivityCount <= 0 && (configProvider.getAutomaticViewTrackingEnabled() || restartManualViews)) {
            //if we go to the background, stop all running views
            stopRunningViewsAndSend();
        }
    }

    @Override
    void onActivityStarted(Activity activity, int updatedActivityCount) {
        //stopped views come back first: a regular view restarted after the activity's view would close it at once
        if (updatedActivityCount == 1 && (configProvider.getAutomaticViewTrackingEnabled() || restartManualViews)) {
            startStoppedViews();
        }

        //automatic view tracking, resolved through the SBS precedence chain (server can override the local setting)
        if (configProvider.getAutomaticViewTrackingEnabled()) {
            startAutomaticView(activity, "[onStart]");
        }

        //orientation tracking
        if (trackOrientationChanges) {
            Integer orient = getOrientationFromActivity(activity);
            if (orient != null) {
                updateOrientation(orient);
            }
        }
    }

    /**
     * Starts the automatic view of an activity that resumes while the last automatic view belongs to another one.
     * An activity that was not stopped, as below a translucent activity or on a quick return, resumes without
     * starting again.
     *
     * @param activity the activity that resumed
     */
    @Override
    void callbackOnActivityResumed(Activity activity) {
        if (activity != null && configProvider.getAutomaticViewTrackingEnabled() && (automaticViewActivity == null || automaticViewActivity.get() != activity)) {
            startAutomaticView(activity, "[onResume]");
        }
    }

    /**
     * Starts the automatic view of the activity on the screen, which does not start again itself when another user comes or
     * the "views" consent is given
     *
     * @param source what makes the view start, for the log
     */
    void startViewOfShownActivity(@NonNull String source) {
        Activity activity = automaticViewActivity == null ? null : automaticViewActivity.get();
        if (activity != null && _cly.getActivityCount() > 0 && configProvider.getAutomaticViewTrackingEnabled()) {
            startAutomaticView(activity, source);
        }
    }

    /**
     * Starts the automatic view of an activity that came into view, unless the activity is excluded from automatic
     * view tracking
     *
     * @param activity the activity that came into view
     * @param source the lifecycle callback it came into view with, for the log
     */
    private void startAutomaticView(@Nullable Activity activity, @NonNull String source) {
        if (isActivityInExceptionList(activity)) {
            L.d("[ModuleViews] " + source + " Ignoring activity because it's in the exception list");
            return;
        }

        String usedActivityName = "NULL ACTIVITY";

        if (activity != null) {
            if (automaticTrackingShouldUseShortName) {
                usedActivityName = activity.getClass().getSimpleName();
            } else {
                usedActivityName = activity.getClass().getName();
            }
        }

        automaticViewActivity = activity == null ? null : new WeakReference<>(activity);
        healthTracker.recordUsage("views", "start:a");
        startViewInternal(usedActivityName, automaticViewSegmentation, true);
    }

    /**
     * Needed for mocking test result
     *
     * @param conf
     * @return
     */
    Integer getOrientationFromConfiguration(@Nullable Configuration conf) {
        if (conf == null) {
            return null;
        }

        return conf.orientation;
    }

    /**
     * Needed for mocking test result
     *
     * @param act
     * @return
     */
    Integer getOrientationFromActivity(Activity act) {
        if (act == null) {
            return null;
        }

        Resources resources = act.getResources();
        if (resources != null) {
            return resources.getConfiguration().orientation;
        } else {
            return null;
        }
    }

    @Override
    void halt() {
        //emptied, not null: an interface the app kept still reaches this module
        automaticViewSegmentation.clear();
        autoTrackingActivityExceptions = null;
        automaticViewActivity = null;
    }

    public class Views {
        /**
         * Record a view manually, without automatic tracking
         * or tracks a view that is not automatically tracked
         * like a fragment, Message box or a transparent Activity
         *
         * @param viewName String - name of the view
         * @return Returns View ID
         */
        public String startAutoStoppedView(@Nullable String viewName) {
            synchronized (_cly) {
                // call the general function that has two parameters
                return startAutoStoppedView(viewName, null);
            }
        }

        /**
         * Record a view manually, without automatic tracking
         * or tracks a view that is not automatically tracked
         * like a fragment, Message box or a transparent Activity
         * with segmentation. (This is the main function that is used)
         *
         * @param viewName String - name of the view
         * @param viewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
         * @return String - view ID
         */
        public String startAutoStoppedView(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling startAutoStoppedView [" + viewName + "]");
                healthTracker.recordUsage("views", "startAuto");

                if (autoViewTracker) {
                    L.w("[Views] startAutoStoppedView, manual view call will be ignored since automatic tracking is enabled.");
                    healthTracker.recordLogCode("w740", "views");
                    return null;
                }

                return startViewInternal(viewName, viewSegmentation, true);
            }
        }

        /**
         * Updates the segmentation of a view
         *
         * @param viewID String - View ID of the view
         * @param viewSegmentation Map<String, Object> - New segmentation to update the segmentation of a view in memory
         */
        public void addSegmentationToViewWithID(@Nullable String viewID, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling addSegmentationToViewWithID for view ID: [" + viewID + "]");

                if (autoViewTracker) {
                    L.w("[Views] addSegmentationToViewWithID, manual view call will be ignored since automatic tracking is enabled.");
                    healthTracker.recordLogCode("w740", "views");
                    return;
                }

                addSegmentationToViewWithIDInternal(viewID, viewSegmentation);
            }
        }

        /**
         * Updates the segmentation of a view
         *
         * @param viewName String - Name of the view
         * @param viewSegmentation Map<String, Object> - New segmentation to update the segmentation of a view in memory
         */
        public void addSegmentationToViewWithName(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling addSegmentationToViewWithName for Name: [" + viewName + "]");

                if (autoViewTracker) {
                    L.w("[Views] addSegmentationToViewWithName, manual view call will be ignored since automatic tracking is enabled.");
                    healthTracker.recordLogCode("w740", "views");
                    return;
                }

                addSegmentationToViewWithNameInternal(viewName, viewSegmentation);
            }
        }

        /**
         * Starts a view which would not close automatically (For multi view tracking)
         *
         * @param viewName - String
         * @return String - View ID
         */
        public @Nullable String startView(@Nullable String viewName) {
            synchronized (_cly) {
                L.i("[Views] Calling startView vn[" + viewName + "]");
                healthTracker.recordUsage("views", "start");

                if (autoViewTracker) {
                    L.w("[Views] startView, manual view call will be ignored since automatic tracking is enabled.");
                    healthTracker.recordLogCode("w740", "views");
                    return null;
                }

                return startViewInternal(viewName, null, false);
            }
        }

        /**
         * Starts a view which would not close automatically (For multi view tracking)
         *
         * @param viewName String - name of the view
         * @param viewSegmentation Map<String, Object> - segmentation that will be added to the view, set 'null' if none should be added
         * @return String - View ID
         */
        public @Nullable String startView(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling startView vn[" + viewName + "] sg[" + (viewSegmentation == null ? viewSegmentation : viewSegmentation.size()) + "]");
                healthTracker.recordUsage("views", "start");

                if (autoViewTracker) {
                    L.w("[Views] startView, manual view call will be ignored since automatic tracking is enabled.");
                    healthTracker.recordLogCode("w740", "views");
                    return null;
                }

                return startViewInternal(viewName, viewSegmentation, false);
            }
        }

        /**
         * Stops a view with the given name if it was open
         *
         * @param viewName String - view name
         */
        public void stopViewWithName(@Nullable String viewName) {
            synchronized (_cly) {
                L.i("[Views] Calling stopViewWithName vn[" + viewName + "]");
                healthTracker.recordUsage("views", "stop");

                stopViewWithNameInternal(viewName, null);
            }
        }

        /**
         * Stops a view with the given name if it was open
         *
         * @param viewName String - view name
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopViewWithName(@Nullable String viewName, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling stopViewWithName vn[" + viewName + "] sg[" + (viewSegmentation == null ? viewSegmentation : viewSegmentation.size()) + "]");
                healthTracker.recordUsage("views", "stop");

                stopViewWithNameInternal(viewName, viewSegmentation);
            }
        }

        /**
         * Stops a view with the given ID if it was open
         *
         * @param viewID String - view ID
         */
        public void stopViewWithID(@Nullable String viewID) {
            synchronized (_cly) {
                L.i("[Views] Calling stopViewWithID vi[" + viewID + "]");
                healthTracker.recordUsage("views", "stop");

                stopViewWithIDInternal(viewID, null);
            }
        }

        /**
         * Stops a view with the given ID if it was open
         *
         * @param viewID String - view ID
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopViewWithID(@Nullable String viewID, @Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling stopViewWithID vi[" + viewID + "] sg[" + (viewSegmentation == null ? viewSegmentation : viewSegmentation.size()) + "]");
                healthTracker.recordUsage("views", "stop");

                stopViewWithIDInternal(viewID, viewSegmentation);
            }
        }

        /**
         * Pauses a view with the given ID
         *
         * @param viewID String - view ID
         */
        public void pauseViewWithID(@Nullable String viewID) {
            synchronized (_cly) {
                L.i("[Views] Calling pauseViewWithID vi[" + viewID + "]");
                healthTracker.recordUsage("views", "pause");

                pauseViewWithIDInternal(viewID);
            }
        }

        /**
         * Resumes a view with the given ID
         *
         * @param viewID String - view ID
         */
        public void resumeViewWithID(@Nullable String viewID) {
            synchronized (_cly) {
                L.i("[Views] Calling resumeViewWithID vi[" + viewID + "]");
                healthTracker.recordUsage("views", "resume");

                resumeViewWithIDInternal(viewID);
            }
        }

        /**
         * Set a segmentation to be recorded with all views
         *
         * @param segmentation Map<String, Object> - global view segmentation
         */
        public void setGlobalViewSegmentation(@Nullable Map<String, Object> segmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling setGlobalViewSegmentation sg[" + (segmentation == null ? segmentation : segmentation.size()) + "]");

                setGlobalViewSegmentationInternal(segmentation);
            }
        }

        /**
         * Updates the global segmentation for views
         *
         * @param segmentation Map<String, Object> - global view segmentation
         */
        public void updateGlobalViewSegmentation(@Nullable Map<String, Object> segmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling updateGlobalViewSegmentation sg[" + (segmentation == null ? segmentation : segmentation.size()) + "]");

                if (segmentation == null) {
                    L.w("[View] When updating segmentation values, they can't be 'null'.");
                    healthTracker.recordLogCode("w700", "views");
                    return;
                }

                updateGlobalViewSegmentationInternal(segmentation);
            }
        }

        /**
         * Stops all views and records a segmentation if set
         *
         * @param viewSegmentation Map<String, Object> - view segmentation
         */
        public void stopAllViews(@Nullable Map<String, Object> viewSegmentation) {
            synchronized (_cly) {
                L.i("[Views] Calling stopAllViews sg[" + (viewSegmentation == null ? viewSegmentation : viewSegmentation.size()) + "]");
                healthTracker.recordUsage("views", "stopAll");

                stopAllViewsInternal(viewSegmentation);
            }
        }
    }
}
