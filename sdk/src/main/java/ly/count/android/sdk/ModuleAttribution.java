package ly.count.android.sdk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;
import ly.count.android.sdk.messaging.CountlyPush;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class ModuleAttribution extends ModuleBase {

    Attribution attributionInterface;

    static final String TYPE_REFERRER = "referrer";
    static final String TYPE_DEEPLINK = "deeplink";
    static final String TYPE_CHANNEL = "channel";
    static final String TYPE_META_REFERRER = "meta_referrer";

    /** The reserved event of an ad impression's revenue */
    static final String AD_REVENUE_EVENT_KEY = "[CLY]_ad_revenue";

    //keys of the persisted attribution state, the other stores add <store>_referrer_done and <store>_referrer_attempts
    static final String STATE_REFERRER_DONE = "referrer_done";
    static final String STATE_REFERRER_ATTEMPTS = "referrer_attempts";
    //true once the first launch was answered, with a deep link callback it is false from the first run on
    static final String STATE_FIRST_LAUNCH_RESOLVED = "first_launch_resolved";
    //the first launch result, kept until the launch activity was looked at
    static final String STATE_FIRST_LAUNCH_PENDING = "first_launch_pending";
    static final String STATE_DEFERRED_PATH = "deferred_path";
    static final String STATE_DEFERRED_URL = "deferred_url";
    static final String STATE_CHANNEL = "channel";
    static final String STATE_META_DONE = "meta_referrer_done";
    static final String STATE_META_ATTEMPTS = "meta_referrer_attempts";
    //the store field of the HUAWEI AppGallery and Samsung Galaxy Store referrer signals
    static final String STORE_HUAWEI = "huawei";
    static final String STORE_SAMSUNG = "samsung";

    //a store that keeps saying "try later", or a Meta app that does not answer, is asked on this many launches only
    static final int MAX_REFERRER_ATTEMPTS = 3;

    final Context context;
    final InstallReferrerReader installReferrerReader;
    final String attributionChannel;
    final DeepLinkCallback deepLinkCallback;
    final String handledIntentExtra;
    final String facebookAppId;
    final MetaReferrerReader metaReferrerReader;
    //the other stores' referrers, read after Meta and before Play, in this order
    final List<StoreSource> storeSources = new ArrayList<>();
    //the deep link callback is posted to it, so the app's code never runs while the SDK holds its lock
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    boolean referrerReadInProgress = false;
    boolean metaReadInProgress = false;
    //the Meta referrer was looked at in this process; the Play referrer is read after it
    boolean metaResolvedThisProcess = false;
    //signals read in this process and not sent yet (Meta, HUAWEI, Samsung): they go with the Play referrer when that is read now
    final List<JSONObject> pendingSignals = new ArrayList<>();
    //the state keys that mark the pending signals sent
    final List<String> pendingDoneKeys = new ArrayList<>();
    //a link opened the app in this process; then the first launch reports no DEFERRED or NONE
    boolean linkOpenedThisProcess = false;
    //the app comes from a stopped state and nothing opened it yet: a link that arrives now opens it, whoever started it
    boolean appOpening = true;
    //the last link recorded, until the app is in the background or the same link came from the other side, see recordDeepLinkInternal
    String lastLink = null;
    boolean lastLinkAutomatic = false;
    boolean lastLinkSent = false;
    //an activity was paused after the last link and none was created since, only then a running activity can get the same link again
    boolean lastLinkCanComeAgain = false;
    //until the first activity's intent was looked at the first launch is not reported, a link may have opened it
    boolean launchIntentInspected = false;
    //a first launch result known only in this process (the referrer library is missing, so every launch finds it again)
    boolean firstLaunchPendingInMemory = false;

    ModuleAttribution(Countly cly, CountlyConfig config) {
        super(cly, config);
        L.v("[ModuleAttribution] Initialising");

        context = config.context;
        installReferrerReader = config.installReferrerReader != null ? config.installReferrerReader : new PlayInstallReferrerReader();
        attributionChannel = config.attributionChannel;
        deepLinkCallback = config.deepLinkCallback;
        handledIntentExtra = "ly.count.android.sdk.deeplink_handled." + cly.instanceName_;
        facebookAppId = config.facebookAppId;
        metaReferrerReader = config.metaReferrerReader != null ? config.metaReferrerReader : new ContentProviderMetaReferrerReader(L);
        storeSources.add(new StoreSource(STORE_HUAWEI, config.huaweiReferrerReader != null ? config.huaweiReferrerReader : new HuaweiInstallReferrerReader(), "com.huawei.hms:ads-installreferrer"));
        storeSources.add(new StoreSource(STORE_SAMSUNG, config.samsungReferrerReader != null ? config.samsungReferrerReader : new SamsungInstallReferrerReader(),
            "store.galaxy.samsung.installreferrer:samsung_galaxystore_install_referrer"));

        attributionInterface = new ModuleAttribution.Attribution();
    }

    /**
     * Tells whether the first launch was answered. An app update that brings this version finds an install that ran the SDK
     * before, whose first launch is long over, so it counts as answered.
     *
     * @param state the stored state
     * @return true when there is nothing left to answer
     */
    boolean firstLaunchAnswered(@NonNull JSONObject state) {
        return state.optBoolean(STATE_FIRST_LAUNCH_RESOLVED, !_cly.newInstall);
    }

    /**
     * Stores in the first run of a new install that its first launch is not answered yet. The answer can take several
     * launches, until the store answered and the consent is given. Without a deep link callback nobody gets it, so init
     * stores nothing.
     */
    void keepFirstLaunchOpen() {
        if (deepLinkCallback != null && _cly.newInstall && !readState().has(STATE_FIRST_LAUNCH_RESOLVED)) {
            putState(STATE_FIRST_LAUNCH_RESOLVED, false);
        }
    }

    /**
     * Reads the persisted attribution state
     *
     * @return the stored state, empty when nothing valid is stored
     */
    @NonNull JSONObject readState() {
        String raw = storageProvider.getAttributionState();
        if (raw != null && !raw.isEmpty()) {
            try {
                return new JSONObject(raw);
            } catch (JSONException e) {
                L.w("[ModuleAttribution] readState, stored state is not valid, starting over");
            }
        }
        return new JSONObject();
    }

    /**
     * Replaces the persisted attribution state
     *
     * @param state the whole state to store
     */
    void writeState(@NonNull JSONObject state) {
        storageProvider.setAttributionState(state.toString());
    }

    /**
     * Stores one value of the attribution state and keeps the others
     *
     * @param key a STATE_ key, or a key of a StoreSource
     * @param value the value to store
     */
    void putState(@NonNull String key, @NonNull Object value) {
        JSONObject state = readState();
        try {
            state.put(key, value);
        } catch (JSONException ignored) {
        }
        writeState(state);
    }

    /**
     * Sends what is sent once per install: the build channel and the install referrer. Runs at init and
     * again when the attribution consent is given.
     */
    void processInstallSignals() {
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            L.d("[ModuleAttribution] processInstallSignals, no 'attribution' consent, waiting for it");
            return;
        }
        sendChannelIfNeeded();
        //the store referrers are read one after another (Meta, HUAWEI, Samsung, Play), so a first launch's signals go in one request
        if (metaReferrerNeeded()) {
            readMetaReferrer();
            return;
        }
        readStoreReferrers();
    }

    /**
     * After Meta: the HUAWEI AppGallery and Samsung Galaxy Store referrers, then the Play referrer
     */
    void readStoreReferrers() {
        for (StoreSource source : storeSources) {
            if (source.needed()) {
                source.read();
                return;
            }
        }
        readInstallReferrerAndFlush();
    }

    /**
     * Reads the Play referrer last, and sends the held signals when none of them can go with it
     */
    void readInstallReferrerAndFlush() {
        readInstallReferrerIfNeeded();
        if (!referrerReadInProgress) {
            //the Play referrer was already sent, cannot be read, or was answered in the call
            flushPendingSignals();
        }
    }

    /**
     * Keeps a signal read in this process until the Play referrer goes, or until it is clear it will not
     *
     * @param signal the signal
     * @param doneKey the state key marking it sent
     */
    void holdSignal(@NonNull JSONObject signal, @NonNull String doneKey) {
        pendingSignals.add(signal);
        pendingDoneKeys.add(doneKey);
    }

    /**
     * Sends the held signals: with the Play referrer first when there is one, as a list when more than one.
     * The held signals are marked sent only when the request was queued: with tracking disabled the queue drops
     * it, and a later launch reads them again.
     *
     * @param first the Play referrer signal, or null to send only the held ones
     * @return true when the request was queued, or there was nothing to send
     */
    boolean sendWithPending(@Nullable JSONObject first) {
        List<JSONObject> signals = new ArrayList<>();
        if (first != null) {
            signals.add(first);
        }
        signals.addAll(pendingSignals);
        if (signals.isEmpty()) {
            return true;
        }
        String signalsJson = signals.size() == 1 ? signals.get(0).toString() : new JSONArray(signals).toString();
        boolean queued = requestQueueProvider.sendAttributionSignals(signalsJson);
        if (queued) {
            markPendingSent();
        } else {
            L.d("[ModuleAttribution] sendWithPending, the request was not queued, the signals are read again on a later launch");
        }
        pendingSignals.clear();
        pendingDoneKeys.clear();
        return queued;
    }

    /**
     * Stores that the held signals were sent, so they are never read again
     */
    void markPendingSent() {
        if (pendingDoneKeys.isEmpty()) {
            return;
        }
        JSONObject state = readState();
        for (String key : pendingDoneKeys) {
            try {
                state.put(key, true);
            } catch (JSONException ignored) {
            }
        }
        writeState(state);
    }

    /**
     * Sends the signals that did not go with the Play referrer
     */
    void flushPendingSignals() {
        if (pendingSignals.isEmpty()) {
            return;
        }
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            //read again when the consent is given
            pendingSignals.clear();
            pendingDoneKeys.clear();
            metaResolvedThisProcess = false;
            for (StoreSource source : storeSources) {
                source.resolvedThisProcess = false;
            }
            return;
        }
        sendWithPending(null);
    }

    /**
     * Tells whether the Meta referrer still has to be read in this process
     *
     * @return true when a Facebook app id is set and the referrer was not read before
     */
    boolean metaReferrerNeeded() {
        if (facebookAppId == null || facebookAppId.isEmpty() || metaResolvedThisProcess) {
            return false;
        }
        return !readState().optBoolean(STATE_META_DONE, false);
    }

    /**
     * Starts reading the Meta referrer, onMetaReferrerResult goes on with the other stores
     */
    void readMetaReferrer() {
        if (metaReadInProgress) {
            return;
        }
        if (context == null) {
            L.w("[ModuleAttribution] readMetaReferrer, no context, the Meta install referrer is not read");
            metaResolvedThisProcess = true;
            readStoreReferrers();
            return;
        }
        metaReadInProgress = true;
        L.d("[ModuleAttribution] readMetaReferrer, reading the Meta install referrer");
        try {
            metaReferrerReader.read(context, facebookAppId, this::onMetaReferrerResult);
        } catch (Exception e) {
            L.w("[ModuleAttribution] readMetaReferrer, reading failed: " + e);
            onMetaReferrerResult(null, false);
        }
    }

    /**
     * Holds the Meta referrer for the request of this first launch and reads the next store
     *
     * @param result what a Meta app answered, null when none gave a referrer
     * @param complete whether every Meta app answered, otherwise they are asked again on a later launch
     */
    void onMetaReferrerResult(@Nullable MetaReferrerReader.Result result, boolean complete) {
        synchronized (_cly) {
            metaReadInProgress = false;
            if (instanceStopped.get() || metaResolvedThisProcess) {
                return;
            }
            if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
                //consent was removed while reading: read again when it is given
                L.d("[ModuleAttribution] onMetaReferrerResult, 'attribution' consent was removed meanwhile, not sending");
                return;
            }
            metaResolvedThisProcess = true;
            if (result == null) {
                L.d("[ModuleAttribution] onMetaReferrerResult, no referrer, every Meta app answered:[" + complete + "]");
                if (complete) {
                    putState(STATE_META_DONE, true);
                } else {
                    countFailedRead(STATE_META_DONE, STATE_META_ATTEMPTS);
                }
            } else {
                L.d("[ModuleAttribution] onMetaReferrerResult, is_ct:[" + result.isCt + "], actual_timestamp:[" + result.actualTimestamp + "]");
                JSONObject signal = new JSONObject();
                try {
                    signal.put("type", TYPE_META_REFERRER);
                    signal.put("value", result.installReferrer);
                    signal.put("ct", result.isCt == 0 ? 0 : 1);
                    if (result.actualTimestamp > 0) {
                        signal.put("ts", result.actualTimestamp);
                    }
                    holdSignal(signal, STATE_META_DONE);
                } catch (JSONException e) {
                    putState(STATE_META_DONE, true);
                }
            }
            readStoreReferrers();
        }
    }

    /**
     * Counts a read without an answer. The referrer is read again on the next launches, on MAX_REFERRER_ATTEMPTS at most.
     *
     * @param doneKey the state key that marks the referrer as done
     * @param attemptsKey the state key of the count
     */
    void countFailedRead(@NonNull String doneKey, @NonNull String attemptsKey) {
        int attempts = readState().optInt(attemptsKey, 0) + 1;
        if (attempts >= MAX_REFERRER_ATTEMPTS) {
            putState(doneKey, true);
        } else {
            putState(attemptsKey, attempts);
        }
    }

    /**
     * Another store's install referrer: read once on first launch, sent as {"type":"referrer","store":store,
     * "value":raw,"click_ts":s,"install_ts":s}
     */
    final class StoreSource {
        final String store;
        final InstallReferrerReader reader;
        final String library;
        final String doneKey;
        final String attemptsKey;
        boolean readInProgress = false;
        boolean resolvedThisProcess = false;

        /**
         * @param store the store field of the signal, also the prefix of its state keys
         * @param reader reads the store's referrer
         * @param library the optional dependency the app needs for it, for the log
         */
        StoreSource(@NonNull String store, @NonNull InstallReferrerReader reader, @NonNull String library) {
            this.store = store;
            this.reader = reader;
            this.library = library;
            doneKey = store + "_referrer_done";
            attemptsKey = store + "_referrer_attempts";
        }

        /**
         * Tells whether this store's referrer still has to be read in this process
         *
         * @return true when it was not read before and the app includes the store's library
         */
        boolean needed() {
            if (resolvedThisProcess || readState().optBoolean(doneKey, false)) {
                return false;
            }
            if (!reader.isAvailable()) {
                //not marked as done: an app update that adds the library still reads it once
                L.v("[ModuleAttribution] StoreSource, the " + store + " install referrer library ('" + library + "') is not in the app");
                return false;
            }
            return true;
        }

        /**
         * Starts reading the referrer, onResult goes on with the next store
         */
        void read() {
            if (readInProgress) {
                return;
            }
            if (context == null) {
                resolvedThisProcess = true;
                readStoreReferrers();
                return;
            }
            readInProgress = true;
            L.d("[ModuleAttribution] StoreSource, reading the " + store + " install referrer");
            try {
                reader.read(context, this::onResult);
            } catch (Exception e) {
                L.w("[ModuleAttribution] StoreSource, reading the " + store + " install referrer failed: " + e);
                onResult(InstallReferrerReader.STATUS_RETRY, (InstallReferrerReader.Details) null);
            }
        }

        /**
         * Holds the referrer for the request of this first launch, or stores that there is none, and reads the next store
         *
         * @param status a STATUS_ value of InstallReferrerReader
         * @param details what the store answered, null without an answer
         */
        void onResult(int status, @Nullable InstallReferrerReader.Details details) {
            synchronized (_cly) {
                readInProgress = false;
                if (instanceStopped.get() || resolvedThisProcess) {
                    return;
                }
                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
                    L.d("[ModuleAttribution] StoreSource, 'attribution' consent was removed meanwhile, not sending the " + store + " referrer");
                    return;
                }
                resolvedThisProcess = true;
                String referrer = details == null ? null : details.referrer;
                L.d("[ModuleAttribution] StoreSource, " + store + " status:[" + status + "], referrer:[" + referrer + "]");
                if (status == InstallReferrerReader.STATUS_RETRY) {
                    countFailedRead(doneKey, attemptsKey);
                } else if (status == InstallReferrerReader.STATUS_OK && referrer != null && !referrer.isEmpty()) {
                    holdStoreSignal(referrer, details);
                } else {
                    //no referrer, or a device without the store or with one too old: never asked again
                    putState(doneKey, true);
                }
                readStoreReferrers();
            }
        }

        /**
         * Builds the store's signal and holds it for the request of this first launch
         *
         * @param referrer the raw referrer, not empty
         * @param details the times that came with it
         */
        void holdStoreSignal(@NonNull String referrer, @NonNull InstallReferrerReader.Details details) {
            JSONObject signal = new JSONObject();
            try {
                signal.put("type", TYPE_REFERRER);
                signal.put("store", store);
                signal.put("value", referrer);
                putSeconds(signal, "click_ts", details.clickTs);
                putSeconds(signal, "install_ts", details.installTs);
                holdSignal(signal, doneKey);
            } catch (JSONException e) {
                putState(doneKey, true);
            }
        }
    }

    /**
     * The Play referrer with its timestamps, and the Meta, HUAWEI and Samsung referrers read in this process, in one request.
     * A Play referrer without timestamps alone is sent as before: {"type":"referrer","value":raw}.
     *
     * @param details what Play answered
     * @return false when the request was not queued, so the referrer is read again on a later launch
     */
    boolean sendInstallReferrer(@NonNull InstallReferrerReader.Details details) {
        String referrer = details.referrer;
        if (referrer == null || referrer.isEmpty()) {
            return true;
        }
        JSONObject signal = new JSONObject();
        try {
            signal.put("type", TYPE_REFERRER);
            signal.put("value", referrer);
            putSeconds(signal, "click_ts", details.clickTs);
            putSeconds(signal, "install_ts", details.installTs);
            putSeconds(signal, "click_ts_server", details.clickTsServer);
            putSeconds(signal, "install_ts_server", details.installTsServer);
            if (details.installVersion != null && !details.installVersion.isEmpty()) {
                signal.put("install_version", details.installVersion);
            }
        } catch (JSONException e) {
            L.w("[ModuleAttribution] sendInstallReferrer, could not build the signal: " + e);
            return true;
        }

        if (pendingSignals.isEmpty() && signal.length() == 2) {
            return requestQueueProvider.sendAttributionSignal(TYPE_REFERRER, referrer);
        }
        return sendWithPending(signal);
    }

    /**
     * Adds a time to a signal, leaving out one the store did not give
     *
     * @param signal the signal to add to
     * @param name the field name
     * @param seconds the time in seconds, 0 for none
     * @throws JSONException when the value can not be added
     */
    static void putSeconds(@NonNull JSONObject signal, @NonNull String name, long seconds) throws JSONException {
        if (seconds > 0) {
            signal.put(name, seconds);
        }
    }

    /**
     * Sends the build channel unless this same channel was sent before
     */
    void sendChannelIfNeeded() {
        if (attributionChannel == null || attributionChannel.isEmpty()) {
            return;
        }
        String sent = readState().optString(STATE_CHANNEL, "");
        if (attributionChannel.equals(sent)) {
            L.v("[ModuleAttribution] sendChannelIfNeeded, channel already sent");
            return;
        }
        L.d("[ModuleAttribution] sendChannelIfNeeded, sending channel [" + attributionChannel + "]");
        if (requestQueueProvider.sendAttributionSignal(TYPE_CHANNEL, attributionChannel)) {
            putState(STATE_CHANNEL, attributionChannel);
        }
    }

    /**
     * Starts reading the Play referrer unless it was read before. Without the library the first launch is answered as one
     * without a deferred deep link.
     */
    void readInstallReferrerIfNeeded() {
        JSONObject state = readState();
        if (state.optBoolean(STATE_REFERRER_DONE, false)) {
            return;
        }
        if (referrerReadInProgress) {
            return;
        }
        if (!installReferrerReader.isAvailable()) {
            //nothing is stored, so an app update that adds the library still reads it once and no init writes for it
            L.i("[ModuleAttribution] readInstallReferrerIfNeeded, the install referrer library ('com.android.installreferrer:installreferrer') is not in the app, the install referrer is not read");
            if (!firstLaunchAnswered(state)) {
                firstLaunchPendingInMemory = true;
                deliverFirstLaunchIfReady();
            }
            return;
        }
        if (context == null) {
            L.w("[ModuleAttribution] readInstallReferrerIfNeeded, no context, the install referrer is not read");
            return;
        }

        referrerReadInProgress = true;
        L.d("[ModuleAttribution] readInstallReferrerIfNeeded, reading the install referrer");
        try {
            installReferrerReader.read(context, this::onInstallReferrerResult);
        } catch (Exception t) {
            L.w("[ModuleAttribution] readInstallReferrerIfNeeded, reading failed: " + t);
            onInstallReferrerResult(InstallReferrerReader.STATUS_RETRY, (InstallReferrerReader.Details) null);
        }
    }

    /**
     * Handles the Play referrer and sends the held signals that did not go with it
     *
     * @param status a STATUS_ value of InstallReferrerReader
     * @param details what Play answered, null without an answer
     */
    void onInstallReferrerResult(int status, @Nullable InstallReferrerReader.Details details) {
        synchronized (_cly) {
            referrerReadInProgress = false;
            if (instanceStopped.get()) {
                return;
            }
            handleInstallReferrerResult(status, details);
            //the Meta, HUAWEI and Samsung referrers that did not go with it go on their own
            flushPendingSignals();
        }
    }

    /**
     * Sends the Play referrer, answers the first launch with it, and stores what has to be tried again
     *
     * @param status a STATUS_ value of InstallReferrerReader
     * @param details what Play answered, null without an answer
     */
    void handleInstallReferrerResult(int status, @Nullable InstallReferrerReader.Details details) {
        String referrer = details == null ? null : details.referrer;
        L.d("[ModuleAttribution] onInstallReferrerResult, status:[" + status + "], referrer:[" + referrer + "]");

        JSONObject state = readState();
        if (state.optBoolean(STATE_REFERRER_DONE, false)) {
            return;
        }

        if (status == InstallReferrerReader.STATUS_OK) {
            if (referrer != null && !referrer.isEmpty()) {
                if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
                    //consent was removed while reading: keep it for the next time consent is given
                    L.d("[ModuleAttribution] onInstallReferrerResult, 'attribution' consent was removed meanwhile, not sending");
                    return;
                }
                if (sendInstallReferrer(details)) {
                    putState(STATE_REFERRER_DONE, true);
                }
            } else {
                putState(STATE_REFERRER_DONE, true);
            }
            //the first launch is answered also when the referrer was not queued: the next launch only sends it
            resolveFirstLaunch(referrer == null ? null : deepLinkFromReferrer(referrer), referrer);
            return;
        }

        if (status == InstallReferrerReader.STATUS_NOT_SUPPORTED) {
            putState(STATE_REFERRER_DONE, true);
            resolveFirstLaunch(null, null);
            return;
        }

        int attempts = state.optInt(STATE_REFERRER_ATTEMPTS, 0) + 1;
        if (attempts >= MAX_REFERRER_ATTEMPTS) {
            L.w("[ModuleAttribution] onInstallReferrerResult, the install referrer could not be read in " + attempts + " launches, giving up");
            putState(STATE_REFERRER_DONE, true);
            resolveFirstLaunch(null, null);
        } else {
            putState(STATE_REFERRER_ATTEMPTS, attempts);
        }
    }

    /**
     * Records the first launch result, DEFERRED or NONE. It is reported once the launch activity was looked at
     * (deliverFirstLaunchIfReady): init usually runs in Application.onCreate, before that activity exists, and a
     * link that opened the app replaces it. Kept in storage, so a process without any activity (a push, a
     * service) leaves it for the next one.
     *
     * @param deferredPath the deep link of the referrer, null for none
     * @param referrer the raw referrer the deep link came from
     */
    void resolveFirstLaunch(@Nullable String deferredPath, @Nullable String referrer) {
        JSONObject state = readState();
        if (firstLaunchAnswered(state) || state.optBoolean(STATE_FIRST_LAUNCH_PENDING, false)) {
            return;
        }
        try {
            state.put(STATE_FIRST_LAUNCH_PENDING, true);
            if (deferredPath != null && !deferredPath.isEmpty()) {
                state.put(STATE_DEFERRED_PATH, deferredPath);
                state.putOpt(STATE_DEFERRED_URL, referrer);
            }
        } catch (JSONException ignored) {
        }
        writeState(state);
        deliverFirstLaunchIfReady();
    }

    /**
     * Reports the recorded first launch result once the launch activity was looked at and the consent is given. A link
     * that opened the app was already reported and replaces it.
     */
    void deliverFirstLaunchIfReady() {
        if (!launchIntentInspected) {
            return;
        }
        if (!consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
            //kept pending: delivered when the consent is given (onConsentChanged)
            return;
        }
        JSONObject state = readState();
        boolean pending = firstLaunchPendingInMemory || state.optBoolean(STATE_FIRST_LAUNCH_PENDING, false);
        if (!pending || firstLaunchAnswered(state)) {
            return;
        }
        firstLaunchPendingInMemory = false;
        state.remove(STATE_FIRST_LAUNCH_PENDING);
        String deferredPath = (String) state.remove(STATE_DEFERRED_PATH);
        String referrer = (String) state.remove(STATE_DEFERRED_URL);
        try {
            state.put(STATE_FIRST_LAUNCH_RESOLVED, true);
        } catch (JSONException ignored) {
        }
        writeState(state);

        if (!linkOpenedThisProcess) {
            if (deferredPath != null && !deferredPath.isEmpty()) {
                notifyDeepLink(DeepLinkCallback.Type.DEFERRED, deferredPath, referrer);
            } else {
                notifyDeepLink(DeepLinkCallback.Type.NONE, null, null);
            }
        }
    }

    /**
     * Records the reserved ad revenue event
     *
     * @param amount the impression's revenue, a negative or not finite one is ignored with a warning
     * @param details the event's segments, null for none
     */
    void recordAdRevenueInternal(double amount, @Nullable AdRevenueDetails details) {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) {
            L.w("[ModuleAttribution] recordAdRevenueInternal, the amount must be a number of zero or more, not [" + amount + "], the ad revenue is not recorded");
            healthTracker.recordLogCode("w700");
            return;
        }
        Map<String, Object> segmentation = new HashMap<>();
        if (details != null) {
            putSegment(segmentation, "network", details.network);
            putSegment(segmentation, "placement", details.placement);
            putSegment(segmentation, "format", details.format);
            putSegment(segmentation, "currency", details.currency);
            putSegment(segmentation, "precision", details.precision);
        }
        eventProvider.recordEventInternal(AD_REVENUE_EVENT_KEY, segmentation, 1, amount, 0, null, null);
    }

    /**
     * Adds a value of the app to the segmentation, cut to the value limit, unless it is null or empty
     *
     * @param segmentation the segmentation to add to
     * @param name the segment name, one of the SDK's own that no limit applies to
     * @param value the segment value
     */
    void putSegment(@NonNull Map<String, Object> segmentation, @NonNull String name, @Nullable String value) {
        if (value != null && !value.isEmpty()) {
            segmentation.put(name, UtilsInternalLimits.truncateValueSize(value, _cly.sdkInternalLimits_.maxValueSize, L, "[ModuleAttribution] putSegment"));
        }
    }

    /**
     * Sends a link that opened the app, answers the first launch with it and reports it to the deep link callback. An app can
     * report the link of an intent that the SDK captures too, in either order. That is one link: the second time it is only
     * sent, and only when it was not sent the first time.
     *
     * @param uri the link, a null or empty one is ignored with a warning
     * @param automatic true for a link read from a launch intent, which is sent only when it is an attribution link
     */
    void recordDeepLinkInternal(@Nullable Uri uri, boolean automatic) {
        if (uri == null || uri.toString().isEmpty()) {
            L.w("[ModuleAttribution] recordDeepLinkInternal, provided link is not valid. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }
        String url = uri.toString();
        L.d("[ModuleAttribution] recordDeepLinkInternal, link:[" + url + "], automatic:[" + automatic + "]");

        boolean repeated = url.equals(lastLink) && automatic != lastLinkAutomatic && !lastLinkCanComeAgain;
        boolean sent = repeated && lastLinkSent;
        //an app's own links can carry one time tokens (password resets, sign in links), so they are not sent automatically
        if (!sent && (!automatic || isAttributionLink(uri))) {
            if (consentProvider.getConsent(Countly.CountlyFeatureNames.attribution)) {
                sent = requestQueueProvider.sendAttributionSignal(TYPE_DEEPLINK, url);
            } else {
                L.d("[ModuleAttribution] recordDeepLinkInternal, no 'attribution' consent, the link is not sent");
            }
        }
        lastLink = repeated ? null : url;
        lastLinkAutomatic = automatic;
        lastLinkSent = sent;
        lastLinkCanComeAgain = false;
        if (repeated) {
            L.d("[ModuleAttribution] recordDeepLinkInternal, this link was reported already");
            return;
        }

        appOpening = false;
        linkOpenedThisProcess = true;
        markFirstLaunchAnswered();
        notifyDeepLink(DeepLinkCallback.Type.OPENED, deepLinkPath(uri), url);
    }

    /**
     * A link opened the app: that answers the first launch, so a referrer read in a later process reports no
     * DEFERRED or NONE. Stored, unlike linkOpenedThisProcess.
     */
    void markFirstLaunchAnswered() {
        firstLaunchPendingInMemory = false;
        JSONObject state = readState();
        if (firstLaunchAnswered(state)) {
            return;
        }
        state.remove(STATE_FIRST_LAUNCH_PENDING);
        state.remove(STATE_DEFERRED_PATH);
        state.remove(STATE_DEFERRED_URL);
        try {
            state.put(STATE_FIRST_LAUNCH_RESOLVED, true);
        } catch (JSONException ignored) {
        }
        writeState(state);
    }

    /**
     * Looks at the intent of an activity that is shown for a link, and then reports a first launch result that waited for it
     *
     * @param activity the activity that is shown
     * @param created see recordLaunchLinkIfAny
     */
    void captureLaunchLink(@NonNull Activity activity, boolean created) {
        recordLaunchLinkIfAny(activity, created);
        appOpening = false;
        launchIntentInspected = true;
        deliverFirstLaunchIfReady();
    }

    /**
     * Records the link in the activity's intent when it opened the app, looking once at each intent. A link the app starts
     * itself while it is open is its own navigation.
     *
     * @param activity the activity
     * @param created true for the intent the activity was created with, false when the activity is shown again and the
     * intent can be one that the app got in onNewIntent and set
     */
    void recordLaunchLinkIfAny(@NonNull Activity activity, boolean created) {
        Intent intent = CountlyLifecycleDispatcher.intentOf(activity);
        if (intent == null) {
            return;
        }
        Uri link = linkOf(intent);
        if (link == null && Intent.ACTION_MAIN.equals(intent.getAction()) && !cameBack(intent)) {
            //the app icon opened the app, a link that follows before a screen is shown is started by the app itself
            appOpening = false;
        }
        if (link == null || !markHandled(intent, created)) {
            return;
        }
        if (cameBack(intent)) {
            L.d("[ModuleAttribution] recordLaunchLinkIfAny, the activity came back with a link it was opened with before, not recording it again");
            return;
        }
        if (!appOpening && !comesFromOutside(activity, intent, created)) {
            L.d("[ModuleAttribution] recordLaunchLinkIfAny, the app was already open and can have started this link itself, not recording it. A link from outside is recorded with 'recordDeepLink'");
            return;
        }
        recordDeepLinkInternal(link, true);
    }

    /**
     * Reads the link an intent opens
     *
     * @param intent the intent of an activity
     * @return the link, null for an intent that opens none
     */
    static @Nullable Uri linkOf(@NonNull Intent intent) {
        Uri data = Intent.ACTION_VIEW.equals(intent.getAction()) ? intent.getData() : null;
        return data != null && isLinkScheme(data.getScheme()) ? data : null;
    }

    /**
     * Marks an intent as looked at. The mark stays with the intent on a rotation and in a later run of this instance in the
     * same process.
     *
     * @param intent the intent
     * @param created see recordLaunchLinkIfAny
     * @return true when the intent was not looked at before
     */
    boolean markHandled(@NonNull Intent intent, boolean created) {
        try {
            if (intent.getBooleanExtra(handledIntentExtra, false)) {
                return false;
            }
            intent.putExtra(handledIntentExtra, true);
            return true;
        } catch (Exception e) {
            //extras of another app that can not be read: an activity is created once, but every return to it would look again
            L.w("[ModuleAttribution] markHandled, could not mark the intent: " + e);
            return created;
        }
    }

    /**
     * Tells whether an activity is back with the intent it was opened with before: the system stopped the app in the
     * background and restored it, or the user opened it from the list of recent apps after it was closed.
     *
     * @param intent the intent of the activity
     * @return true when the intent did not open the app now
     */
    static boolean cameBack(@NonNull Intent intent) {
        return (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0 || CountlyLifecycleDispatcher.getInstance().isFromEarlierProcess(intent);
    }

    /**
     * Tells whether a link that arrives while the app is open comes from outside it: from another app, or from a push the
     * SDK showed. Android names who started an activity only when it is created, and from API 22 on.
     *
     * @param activity the activity that got the link
     * @param intent the intent with the link
     * @param created see recordLaunchLinkIfAny
     * @return false for a link the app started itself, and when Android does not tell
     */
    boolean comesFromOutside(@NonNull Activity activity, @NonNull Intent intent, boolean created) {
        try {
            if (intent.hasExtra(CountlyPush.EXTRA_ACTION_INDEX)) {
                return true;
            }
            if (!created || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
                return false;
            }
            Uri referrer = activity.getReferrer();
            return referrer == null || !"android-app".equals(referrer.getScheme()) || !context.getPackageName().equals(referrer.getHost());
        } catch (Exception e) {
            //extras that can not be read belong to another app
            return true;
        }
    }

    /**
     * Calls the app's deep link callback on the main thread, once the call that led to it is over. An exception it throws
     * is only logged.
     *
     * @param type what happened
     * @param path where to route, null for nowhere
     * @param url the link or the raw referrer, null for none
     */
    void notifyDeepLink(@NonNull DeepLinkCallback.Type type, @Nullable String path, @Nullable String url) {
        if (deepLinkCallback == null) {
            return;
        }
        mainHandler.post(() -> {
            if (instanceStopped.get()) {
                return;
            }
            try {
                deepLinkCallback.onDeepLink(type, path, url);
            } catch (Exception e) {
                L.e("[ModuleAttribution] notifyDeepLink, the deep link callback threw: " + e);
            }
        });
    }

    /**
     * Tells links apart from intents that open a document or a resource
     *
     * @param scheme the scheme of the intent's data
     * @return true for a link
     */
    static boolean isLinkScheme(@Nullable String scheme) {
        if (scheme == null || scheme.isEmpty()) {
            return false;
        }
        String s = scheme.toLowerCase(Locale.ROOT);
        return !"content".equals(s) && !"file".equals(s) && !"android.resource".equals(s) && !"data".equals(s) && !"javascript".equals(s);
    }

    /**
     * Tells whether a link is a Countly smart link that opens the app, {@code /at/<app id>/<code>}. A link without the app
     * id can be any page of any site, for example the Austrian pages of a shop.
     *
     * @param uri the link
     * @return true for a smart link
     */
    static boolean isSmartLink(@NonNull Uri uri) {
        List<String> segments = uri.isHierarchical() ? uri.getPathSegments() : null;
        return segments != null && segments.size() >= 3 && "at".equals(segments.get(0)) && isObjectId(segments.get(1));
    }

    /**
     * Tells whether a link names a campaign: a smart link, or one with UTM tags or Countly click parameters
     *
     * @param uri the link
     * @return true when the link is an attribution link
     */
    static boolean isAttributionLink(@NonNull Uri uri) {
        if (!uri.isHierarchical()) {
            return false;
        }
        if (isSmartLink(uri)) {
            return true;
        }
        for (String name : uri.getQueryParameterNames()) {
            String n = name.toLowerCase(Locale.ROOT);
            if (n.startsWith("utm_") || "cly_clk".equals(n) || "countly_cid".equals(n) || "countly_cuid".equals(n)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells whether a path segment is an app id
     *
     * @param s the segment
     * @return true for 24 hexadecimal characters
     */
    static boolean isObjectId(@NonNull String s) {
        return s.matches("[0-9a-fA-F]{24}");
    }

    /**
     * Where a link wants to take the user: its {@code dl} parameter, otherwise for a smart link
     * {@code /at/<app id>/<code>/<path>} the path after the code, otherwise the link's path.
     *
     * @param uri the link
     * @return the path, null when there is none
     */
    static @Nullable String deepLinkPath(@NonNull Uri uri) {
        if (!uri.isHierarchical()) {
            return null;
        }
        String dl = uri.getQueryParameter("dl");
        if (dl != null && !dl.isEmpty()) {
            return dl;
        }
        if (isSmartLink(uri)) {
            return smartLinkPath(uri.getPathSegments());
        }
        String path = uri.getPath();
        return path == null || path.isEmpty() ? null : path;
    }

    /**
     * The path after the campaign code of a smart link's segments ("at", app id, code, path...)
     *
     * @param segments the path segments of the smart link
     * @return the path with a leading slash, null when there is none
     */
    static @Nullable String smartLinkPath(@NonNull List<String> segments) {
        if (segments.size() <= 3) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String segment : segments.subList(3, segments.size())) {
            sb.append('/').append(segment);
        }
        return sb.toString();
    }

    /**
     * The {@code dl} parameter of a raw install referrer ("utm_source=x&cly_clk=y&dl=%2Fproduct")
     *
     * @param referrer the raw referrer
     * @return the deep link, null when there is none
     */
    static @Nullable String deepLinkFromReferrer(@NonNull String referrer) {
        try {
            String dl = Uri.parse("https://referrer.invalid/?" + referrer).getQueryParameter("dl");
            return dl == null || dl.isEmpty() ? null : dl;
        } catch (Exception t) {
            return null;
        }
    }

    void recordDirectAttributionInternal(@Nullable String campaignType, @Nullable String campaignData) {
        L.d("[ModuleAttribution] recordDirectAttributionInternal, campaign id:[" + campaignType + "], user id:[" + campaignData + "]");

        if (campaignType == null || campaignType.isEmpty()) {
            L.w("[ModuleAttribution] recordDirectAttributionInternal, provided campaign type value is not valid. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (campaignData == null || campaignData.isEmpty()) {
            L.w("[ModuleAttribution] recordDirectAttributionInternal, provided campaign data value is not valid. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (!campaignType.equals("countly") && !campaignType.equals("_special_test")) {
            //stop execution if the type is not "countly"
            //this is a temporary exception
            L.w("[ModuleAttribution] recordDirectAttributionInternal, recording direct attribution with a type other than 'countly' is currently not supported. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (campaignType.equals("_special_test")) {
            reportSpecialTestAttribution(campaignData);
        }

        if (campaignType.equals("countly")) {
            reportLegacyInstallAttribution(campaignData);
        }
    }

    void reportLegacyInstallAttribution(@NonNull String campaignData) {
        JSONObject jObj;

        try {
            jObj = new JSONObject(campaignData);
        } catch (JSONException e) {
            L.w("[ModuleAttribution] recordDirectAttributionInternal, recording direct attribution data is not in the correct format. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        if (!jObj.has("cid")) {
            L.w("[ModuleAttribution] recordDirectAttributionInternal, direct attribution can't be recorded because the data does not contain the 'cid' value. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        String campaignId = null;
        try {
            campaignId = jObj.getString("cid");

            if (campaignId.isEmpty()) {
                L.w("[ModuleAttribution] recordDirectAttributionInternal, 'cid' value can't be empty string. Execution will be aborted.");
                healthTracker.recordLogCode("w700");
                return;
            }
        } catch (JSONException e) {
            L.e("[ModuleAttribution] recordDirectAttributionInternal, encountered issue while accessing 'cid'. Execution will be aborted.");
            return;
        }

        String campaignUserId = null;

        try {
            if (jObj.has("cuid")) {
                campaignUserId = jObj.getString("cuid");

                if (campaignUserId.isEmpty()) {
                    L.w("[ModuleAttribution] recordDirectAttributionInternal, 'cuid' value can't be empty string. value will be ignored.");
                    healthTracker.recordLogCode("w700");
                    campaignUserId = null;
                }
            }
        } catch (JSONException e) {
            L.e("[ModuleAttribution] recordDirectAttributionInternal, encountered issue while accessing 'cuid'. Execution will be aborted.");
            return;
        }

        requestQueueProvider.sendDirectAttributionLegacy(campaignId, campaignUserId);
    }

    void reportSpecialTestAttribution(@NonNull String attributionData) {
        requestQueueProvider.sendDirectAttributionTest(attributionData);
    }

    void recordIndirectAttributionInternal(@Nullable Map<String, String> attributionId) {
        L.d("[ModuleAttribution] recordIndirectAttributionInternal, attribution id:[" + attributionId + "]");

        if (attributionId == null || attributionId.isEmpty()) {
            L.w("[ModuleAttribution] recordIndirectAttributionInternal, provided id values are not valid. Execution will be aborted.");
            healthTracker.recordLogCode("w700");
            return;
        }

        JSONObject jObj = new JSONObject();
        for (Map.Entry<String, String> entry : attributionId.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();

            if (key == null || key.isEmpty()) {
                L.w("[ModuleAttribution] recordIndirectAttributionInternal, provided key is not valid [" + key + "].");
                healthTracker.recordLogCode("w700");
                continue;
            }

            if (value == null || value.isEmpty()) {
                L.w("[ModuleAttribution] recordIndirectAttributionInternal, for the key[" + key + "] the provided value is not valid [" + value + "].");
                healthTracker.recordLogCode("w700");
                continue;
            }

            try {
                jObj.putOpt(key, value);
            } catch (JSONException e) {
                L.e("[ModuleAttribution] recordIndirectAttributionInternal, an issue happened while trying to add a value: " + e.toString());
            }
        }

        if (jObj.length() == 0) {
            L.w("[ModuleAttribution] recordIndirectAttributionInternal, no valid attribution values were provided");
            healthTracker.recordLogCode("w700");
            return;
        }

        String attributionObj = jObj.toString();

        requestQueueProvider.sendIndirectAttribution(attributionObj);
    }

    @Override
    void onInitialActivitySeeded(@NonNull Activity activity) {
        captureLaunchLink(activity, true);
    }

    /**
     * Records the link an activity is created with. Here and not when it is shown, an activity that only forwards links
     * finishes before that.
     *
     * @param activity the activity, not started yet
     */
    void onActivityCreated(@NonNull Activity activity) {
        synchronized (_cly) {
            recordLaunchLinkIfAny(activity, true);
            //the screen after a splash screen can report the link that opened the splash screen
            lastLinkCanComeAgain = false;
        }
    }

    @Override
    void callbackOnActivityResumed(Activity activity) {
        synchronized (_cly) {
            captureLaunchLink(activity, false);
        }
    }

    /**
     * A running activity is paused before it gets another link, which can be the same one opened again
     */
    void onActivityPaused() {
        synchronized (_cly) {
            lastLinkCanComeAgain = true;
        }
    }

    @Override
    void callbackOnActivityStopped(Activity activity) {
        //a rotation stops the activity too, but the app stays open
        if (_cly.getActivityCount() == 0 && !activity.isChangingConfigurations()) {
            synchronized (_cly) {
                appOpening = true;
                lastLink = null;
            }
        }
    }

    @Override
    void onConsentChanged(@NonNull final List<String> consentChangeDelta, final boolean newConsent, @NonNull final ModuleConsent.ConsentChangeSource changeSource) {
        if (newConsent && consentChangeDelta.contains(Countly.CountlyFeatureNames.attribution)) {
            processInstallSignals();
            //a first launch result that waited for the consent, also when the referrer was already sent
            deliverFirstLaunchIfReady();
        }
    }

    @Override
    void initFinished(@NonNull CountlyConfig config) {
        //check if any indirect attribution value is set
        if (config.iaAttributionValues != null) {
            if (config.iaAttributionValues.isEmpty()) {
                L.w("[ModuleAttribution] provided attribution ID for indirect attribution is empty string.");
                healthTracker.recordLogCode("w700");
            } else {
                recordIndirectAttributionInternal(config.iaAttributionValues);
            }
        }

        //checking if any direct attribution value is set
        if (config.daCampaignData != null || config.daCampaignType != null) {
            if (config.daCampaignType == null || config.daCampaignType.isEmpty()) {
                L.w("[ModuleAttribution] Can't record direct attribution can't be recorded with an invalid campaign id.");
                healthTracker.recordLogCode("w700");
            } else {
                if (config.daCampaignData != null && config.daCampaignData.isEmpty()) {
                    L.w("[ModuleAttribution] For direct attribution the provided Campaign user ID can't be empty string.");
                    healthTracker.recordLogCode("w700");
                }
                recordDirectAttributionInternal(config.daCampaignType, config.daCampaignData);
            }
        }

        keepFirstLaunchOpen();
        processInstallSignals();
    }

    @Override
    public void halt() {
        mainHandler.removeCallbacksAndMessages(null);
        attributionInterface = null;
    }

    public class Attribution {

        /**
         * Report direct user attribution
         */
        public void recordDirectAttribution(String campaignType, String campaignData) {
            synchronized (_cly) {
                L.i("[Attribution] calling 'recordCampaign'");

                recordDirectAttributionInternal(campaignType, campaignData);
            }
        }

        /**
         * Report indirect user attribution
         *
         * @param attributionValues
         */
        public void recordIndirectAttribution(Map<String, String> attributionValues) {
            synchronized (_cly) {
                L.i("[Attribution] calling 'recordIndirectAttribution'");

                recordIndirectAttributionInternal(attributionValues);
            }
        }

        /**
         * Report a link that opened the app, for example from {@code onNewIntent} of an activity that is already
         * running. The link an activity is started with is captured automatically, unless the app itself started
         * the activity while it was open. Reporting a captured link as well does not count it twice.
         * The link is sent when the "attribution" consent is given; the deep link callback is called either way.
         *
         * @param uri the link that opened the app
         */
        public void recordDeepLink(Uri uri) {
            synchronized (_cly) {
                L.i("[Attribution] calling 'recordDeepLink'");

                if (!ignoredAfterStop("[Attribution] recordDeepLink")) {
                    recordDeepLinkInternal(uri, false);
                }
            }
        }

        /**
         * Record the revenue of one paid ad impression, from the impression callback of the ad mediation SDK
         * (AppLovin MAX {@code onAdRevenuePaid}, Google AdMob {@code OnPaidEventListener}, LevelPlay
         * {@code onImpressionSuccess}). Call it once per impression. It is recorded as the event
         * {@code [CLY]_ad_revenue} with the amount as its sum and the details as segments, and Attribution
         * counts it as ad revenue.
         * <p>
         * Send the amount in the currency the app records purchases in: the SDK converts nothing. AdMob reports
         * micros, so divide by 1,000,000 ({@code adValue.getValueMicros() / 1_000_000.0}).
         * Needs the "events" consent.
         *
         * @param amount the impression's revenue, zero or more
         * @param details network, placement, format, currency and precision, each optional; null for none
         */
        public void recordAdRevenue(double amount, @Nullable AdRevenueDetails details) {
            synchronized (_cly) {
                L.i("[Attribution] calling 'recordAdRevenue'");

                if (!ignoredAfterStop("[Attribution] recordAdRevenue")) {
                    recordAdRevenueInternal(amount, details);
                }
            }
        }

        /**
         * Record the revenue of one paid ad impression, without details.
         *
         * @param amount the impression's revenue, zero or more
         * @see #recordAdRevenue(double, AdRevenueDetails)
         */
        public void recordAdRevenue(double amount) {
            recordAdRevenue(amount, null);
        }
    }
}
