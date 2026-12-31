/*
Copyright (c) 2012, 2013, 2014 Countly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
package ly.count.android.sdk;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * This class provides a persistence layer for the local event &amp; connection queues.
 *
 * The "read" methods in this class are not synchronized, because the underlying data store
 * provides thread-safe reads.  The "write" methods in this class are synchronized, because
 * 1) they often read a list of items, modify the list, and then commit it back to the underlying
 * data store, and 2) while the Countly singleton is synchronized to ensure only a single writer
 * at a time from the public API side, the internal implementation has a background thread that
 * submits data to a Countly server, and it writes to this store as well.
 *
 * NOTE: This class is only public to facilitate unit testing, because
 * of this bug in dexmaker: https://code.google.com/p/dexmaker/issues/detail?id=34
 */
public class CountlyStore implements StorageProvider, EventQueueProvider {
    private static final String PREFERENCES = "COUNTLY_STORE";
    private static final String PREFERENCES_EXITS = "COUNTLY_EXITS";
    private static final String PREFERENCES_PUSH = "ly.count.android.api.messaging";
    static final String DELIMITER = ":::";
    private static final String REQUEST_PREFERENCE = "CONNECTIONS";
    private static final String EVENTS_PREFERENCE = "EVENTS";
    private static final String STAR_RATING_PREFERENCE = "STAR_RATING";
    private static final String CACHED_ADVERTISING_ID = "ADVERTISING_ID";
    private static final String REMOTE_CONFIG_VALUES = "REMOTE_CONFIG";
    private static final String STORAGE_SCHEMA_VERSION = "SCHEMA_VERSION";
    private static final String PREFERENCE_KEY_ID_ID = "ly.count.android.api.DeviceId.id";
    private static final String PREFERENCE_KEY_ID_TYPE = "ly.count.android.api.DeviceId.type";
    private static final String PREFERENCE_SERVER_CONFIG = "SERVER_CONFIG";
    private static final String PREFERENCE_CONTENT_TRIGGER_GAPS = "CONTENT_TRIGGER_GAPS";

    private static final String PREFERENCE_HEALTH_CHECK_STATE = "HEALTH_CHECK";
    private static final String PREFERENCE_HEALTH_CHECK_AUTOMATIC_CRASHES = "HEALTH_CHECK_AUTOMATIC_CRASHES";
    private static final String PREFERENCE_ANR_HANDLED_UNTIL = "ANR_HANDLED_UNTIL";
    private static final String PREFERENCE_ANR_APP_VERSION = "ANR_APP_VERSION";
    private static final String PREFERENCE_LOW_MEMORY_KILL_HANDLED_UNTIL = "LOW_MEMORY_KILL_HANDLED_UNTIL";
    private static final String PREFERENCE_LOW_MEMORY_KILL_APP_VERSION = "LOW_MEMORY_KILL_APP_VERSION";

    private static final String CACHED_PUSH_ACTION_ID = "PUSH_ACTION_ID";
    private static final String CACHED_PUSH_ACTION_INDEX = "PUSH_ACTION_INDEX";

    private static final String CACHED_PUSH_MESSAGING_PROVIDER = "PUSH_MESSAGING_PROVIDER";
    private static final int MAX_EVENTS = 1000;//the maximum amount of events that can be held in the event queue

    private final SharedPreferences preferences_;
    private final SharedPreferences preferencesPush_;
    //this instance's namespaced generated-UUID cache; only clear() touches it here, reads/writes
    //happen in ModuleDeviceId#getUUID
    private final SharedPreferences preferencesOpenUdid_;
    //what is known about the earlier runs Android ended, opened when it is first used, see exits()
    private SharedPreferences preferencesExits_ = null;
    private final Context applicationContext_;
    // True only for the default-instance store. The push preferences file is shared process-wide
    // (push is owned by the default/"primary" instance), so only the default instance may clear it -
    // otherwise halting a named instance would wipe the primary instance's push consent and cache.
    private final boolean ownsPushStorage;

    // One lock object per request-queue backing file, shared by every CountlyStore ever opened over
    // that file. The store's own methods are synchronized on the store INSTANCE, which suffices while a
    // namespace has exactly one live store - but removeInstance() keeps the data and documents that the
    // name is immediately reusable, while the removed instance's ConnectionProcessor may still be
    // draining the kept queue on its non-awaited executor. That drain and the successor's store are two
    // different objects over one file: without a common monitor their read-modify-writes of the joined
    // queue string lose each other's updates (a request silently dropped, or an acknowledged one
    // resurrected and sent twice). Entries are never removed - one small Object per namespace used in
    // the process lifetime, same order of magnitude as the instance registry itself.
    private static final ConcurrentHashMap<String, Object> requestQueueFileLocks = new ConcurrentHashMap<>();

    // This store's entry of requestQueueFileLocks. Always taken INSIDE the instance monitor (the
    // synchronized methods below), never the other way around, so the lock order instance -> file lock
    // is process-wide consistent and cannot deadlock.
    private final Object requestQueueLock;

    private static final String CONSENT_GCM_PREFERENCES = "ly.count.android.api.messaging.consent.gcm";

    ModuleLog L;

    ConfigurationProvider configurationProvider;
    @Nullable HealthTracker healthTracker;

    int maxRequestQueueSize = 1000;
    int dropAgeHours = 0;
    private final static int requestRemovalLoopLimit = 100;

    // If true, when cleaning request queue overflow remove all overflowing requests at once (plus one slot)
    // instead of gradually removing up to 'requestRemovalLoopLimit'
    boolean disableGradualRequestCleaner = false;

    //explicit storage fields
    boolean explicitStorageModeEnabled;
    boolean esDirtyFlag = false;
    String esRequestQueueCache = null;//'null' is a special value that indicates that it hasn't read what is in persistent storage
    String esEventQueueCache = null;//'null' is a special value that indicates that it hasn't read what is in persistent storage
    String esHealthCheckCache = null;//'null' is a special value that indicates that it hasn't read what is in persistent storage

    //what is recorded while holding, guarded by this store's monitor, see startHolding()
    private final AtomicBoolean holding = new AtomicBoolean(false);
    private final List<String> heldRequests = new ArrayList<>();
    private String heldEventQueue = "";

    public PerformanceCounterCollector pcc;

    /**
     * Constructs a CountlyStore object.
     *
     * @param context used to retrieve storage meta data, must not be null.
     */
    public CountlyStore(final Context context, ModuleLog logModule) {
        this(context, logModule, false);
    }

    public CountlyStore(final Context context, ModuleLog logModule, boolean explicitStorageModeEnabled) {
        this(context, logModule, explicitStorageModeEnabled, null);
    }

    /**
     * @param storageNamespace suffix that isolates this instance's persisted state. A null or empty
     *                         namespace keeps the legacy file name (used by the default instance),
     *                         so an app upgrading from a single-instance SDK version keeps its
     *                         request queue, event queue, device id, and schema version intact.
     *                         Non-default instances get a suffixed file, isolating their storage.
     */
    public CountlyStore(final Context context, ModuleLog logModule, boolean explicitStorageModeEnabled, String storageNamespace) {
        if (context == null) {
            throw new IllegalArgumentException("must provide valid context");
        }
        this.explicitStorageModeEnabled = explicitStorageModeEnabled;
        this.ownsPushStorage = (storageNamespace == null || storageNamespace.isEmpty());
        String prefsFileName = namespacedName(PREFERENCES, storageNamespace);
        preferences_ = context.getSharedPreferences(prefsFileName, Context.MODE_PRIVATE);
        //not computeIfAbsent: that is API 24 and this SDK is minSdk 21 without core library desugaring
        //(same constraint as Countly.instance()). putIfAbsent is on ConcurrentMap since API 9.
        Object lock = requestQueueFileLocks.get(prefsFileName);
        if (lock == null) {
            requestQueueFileLocks.putIfAbsent(prefsFileName, new Object());
            lock = requestQueueFileLocks.get(prefsFileName);
        }
        requestQueueLock = lock;
        // Push preferences intentionally stay on the shared legacy file: push is owned by the
        // default ("primary") instance and there is a single push registration per process.
        preferencesPush_ = createPreferencesPush(context);
        // This instance's generated-UUID cache (see ModuleDeviceId#getUUID), opened here so clear()
        // can wipe it without retaining the caller's Context.
        preferencesOpenUdid_ = context.getSharedPreferences(namespacedName(ModuleDeviceId.PREFS_NAME, storageNamespace), Context.MODE_PRIVATE);
        applicationContext_ = context.getApplicationContext();
        L = logModule;
    }

    /**
     * What is known about the earlier runs Android ended. Android keeps these records per process, and two processes that write
     * one file overwrite each other's values, so every process of the app has its own. Only the default instance uses it.
     *
     * @return the preferences of this process
     */
    private synchronized @NonNull SharedPreferences exits() {
        if (preferencesExits_ == null) {
            preferencesExits_ = applicationContext_.getSharedPreferences(exitsFileName(), Context.MODE_PRIVATE);
        }
        return preferencesExits_;
    }

    /** @return the name of the preferences {@link #exits()} opens */
    static @NonNull String exitsFileName() {
        String process = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? Application.getProcessName() : "";
        return namespacedName(PREFERENCES_EXITS, sanitizeNamespace(process));
    }

    /**
     * Erases what is known about the earlier runs Android ended, for every process of the app: that of this one right away, the
     * files of the others in the background.
     */
    private void clearExits() {
        exits().edit().clear().apply();
        Utils.runInBackground(this::deleteExitsOfOtherProcesses);
    }

    /**
     * Deletes the files the other processes have for {@link #exits()}. They are not cleared as preferences: those that are open
     * here do not see what the other processes wrote since.
     */
    private void deleteExitsOfOtherProcesses() {
        File folder = new File(applicationContext_.getFilesDir().getParentFile(), "shared_prefs");
        String[] files = folder.list();
        if (files == null) {
            return;
        }
        String ownFile = exitsFileName() + ".xml";
        for (String file : files) {
            if (file.startsWith(PREFERENCES_EXITS) && !file.equals(ownFile) && !new File(folder, file).delete()) {
                L.w("[CountlyStore] deleteExitsOfOtherProcesses, could not delete [" + file + "]");
            }
        }
    }

    /**
     * Builds a SharedPreferences file name for a storage namespace. An empty or null namespace maps
     * to the legacy base name (default instance, backward compatible); otherwise base + "_" + ns.
     */
    static String namespacedName(String base, String storageNamespace) {
        if (storageNamespace == null || storageNamespace.isEmpty()) {
            return base;
        }
        return base + "_" + storageNamespace;
    }

    // Longest sanitized prefix kept before the hash suffix. The namespace ends up inside a
    // SharedPreferences file name ("COUNTLY_STORE_<ns>.xml"), and file names are capped at 255 bytes on
    // Android's filesystems. Past that limit SharedPreferences does not throw, it silently stops
    // persisting - so a long instance name would look like it works while losing every write. The hash
    // suffix still keeps truncated names distinct from each other.
    static final int MAX_NAMESPACE_PREFIX_LENGTH = 100;

    /**
     * Turns an instance name into a file-name-safe storage namespace. Non-alphanumeric characters
     * are replaced with '_', and a short deterministic FNV-1a hash of the raw name is appended so
     * two names that sanitize to the same string (e.g. "a.b" and "a-b") still get distinct files.
     * The readable part is capped at {@link #MAX_NAMESPACE_PREFIX_LENGTH} characters; the hash is
     * always computed over the full name, so two long names sharing a prefix still get distinct files.
     */
    public static String sanitizeNamespace(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        int prefixLength = Math.min(name.length(), MAX_NAMESPACE_PREFIX_LENGTH);
        StringBuilder sb = new StringBuilder(prefixLength + 9);
        for (int i = 0; i < prefixLength; i++) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        int hash = 0x811C9DC5; // FNV-1a 32-bit offset basis
        for (int i = 0; i < name.length(); i++) {
            hash ^= name.charAt(i);
            hash *= 0x01000193; // FNV prime
        }
        sb.append('_').append(Integer.toHexString(hash));
        return sb.toString();
    }

    public void setLimits(final int maxRequestQueueSize) {
        this.maxRequestQueueSize = maxRequestQueueSize;
    }

    /**
     * For testing purposes. Sets the dropAgeHours
     *
     * @param dropAgeHours
     */
    public void setRequestAgeLimit(final int dropAgeHours) {
        this.dropAgeHours = dropAgeHours;
    }

    public void setConfigurationProvider(ConfigurationProvider configurationProvider) {
        this.configurationProvider = configurationProvider;
    }

    static SharedPreferences createPreferencesPush(Context context) {
        return context.getSharedPreferences(PREFERENCES_PUSH, Context.MODE_PRIVATE);
    }

    private @NonNull String storageReadRequestQueue() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        String ret;
        if (explicitStorageModeEnabled) {
            //L.v("[CountlyStore] Returning RQ from cache");
            if (esRequestQueueCache == null) {
                L.v("[CountlyStore] Reading initial RQ from storage");
                esRequestQueueCache = preferences_.getString(REQUEST_PREFERENCE, "");
            }
            ret = esRequestQueueCache;
        } else {
            //L.v("[CountlyStore] Returning RQ from preferences");
            ret = preferences_.getString(REQUEST_PREFERENCE, "");
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_storageReadRequestQueue", UtilsTime.getNanoTime() - tsStart);
        }
        return ret;
    }

    private void storageWriteRequestQueue(@Nullable String requestQueue, boolean writeInSync) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (explicitStorageModeEnabled) {
            //L.v("[CountlyStore] Writing RQ to cache");
            esRequestQueueCache = requestQueue;
            esDirtyFlag = true;
            //a synchronous write is a crash report that must not be lost, and nothing persists the cache once the process ends
            if (writeInSync) {
                esWriteCacheToStorage(null);
            }
        } else {
            //L.v("[CountlyStore] Writing RQ to preferences");
            SharedPreferences.Editor editor = preferences_.edit().putString(REQUEST_PREFERENCE, requestQueue);

            if (writeInSync) {
                editor.commit();
            } else {
                editor.apply();
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_storageWriteRequestQueue", UtilsTime.getNanoTime() - tsStart);
        }
    }

    private @NonNull String storageReadEventQueue() {
        if (holding.get()) {
            return heldEventQueue;
        }

        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        String ret;

        if (explicitStorageModeEnabled) {
            //L.v("[CountlyStore] Returning EQ from cache");
            if (esEventQueueCache == null) {
                L.v("[CountlyStore] Reading initial EQ from storage");
                esEventQueueCache = preferences_.getString(EVENTS_PREFERENCE, "");
            }

            ret = esEventQueueCache;
        } else {
            //L.v("[CountlyStore] Returning EQ from preferences");
            ret = preferences_.getString(EVENTS_PREFERENCE, "");
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_storageReadEventQueue", UtilsTime.getNanoTime() - tsStart);
        }
        return ret;
    }

    private void storageWriteEventQueue(@NonNull String events, boolean writeInSync) {
        String eventQueue = Utils.wholeCharacters(events);
        if (holding.get()) {
            heldEventQueue = eventQueue;
            return;
        }

        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (explicitStorageModeEnabled) {
            L.v("[CountlyStore] Writing EQ to cache");
            esEventQueueCache = eventQueue;
            esDirtyFlag = true;
        } else {
            L.v("[CountlyStore] Writing EQ to preferences");
            SharedPreferences.Editor editor = preferences_.edit().putString(EVENTS_PREFERENCE, eventQueue);

            if (writeInSync) {
                editor.commit();
            } else {
                editor.apply();
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_storageWriteEventQueue", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * Keeps new requests and events in memory from now on, apart from the stored ones, until {@link #stopHolding()}. The
     * health check counters are not stored either.
     */
    synchronized void startHolding() {
        holding.set(true);
    }

    /**
     * Stores new requests and events again. The held ones go behind the stored ones with one write for each queue, and the
     * oldest requests are dropped when the request queue can not take all of them.
     */
    synchronized void stopHolding() {
        holding.set(false);
        if (!heldRequests.isEmpty()) {
            synchronized (requestQueueLock) {
                List<String> requests = new ArrayList<>(Arrays.asList(getRequests()));
                requests.addAll(heldRequests);
                while (requests.size() > maxRequestQueueSize) {
                    deleteOldestRequests(requests);
                }
                replaceRequestList(requests);
            }
        }
        if (!heldEventQueue.isEmpty()) {
            final String storedEventQueue = storageReadEventQueue();
            storageWriteEventQueue(storedEventQueue.isEmpty() ? heldEventQueue : storedEventQueue + DELIMITER + heldEventQueue, false);
        }
        dropHeldData();
    }

    /** Deletes the held requests and events. Holding goes on when it is on. */
    synchronized void dropHeldData() {
        heldRequests.clear();
        heldEventQueue = "";
    }

    @Override
    public synchronized void rewriteHeldRequests(@NonNull StoredRequestsRewrite rewrite) {
        if (heldRequests.isEmpty()) {
            return;
        }
        List<String> rewritten = rewrite.rewrite(heldRequests.toArray(new String[0]));
        if (rewritten != null) {
            heldRequests.clear();
            heldRequests.addAll(rewritten);
        }
    }

    @Override
    public synchronized boolean heldRequestsContain(@NonNull String text) {
        for (String request : heldRequests) {
            if (request.contains(text)) {
                return true;
            }
        }
        return false;
    }

    public synchronized void esWriteCacheToStorage(@Nullable ExplicitStorageCallback callback) {
        L.v("[CountlyStore] Trying to write ES cache to storage[" + explicitStorageModeEnabled + "], is dirty flag:[" + esDirtyFlag + "]");
        if (explicitStorageModeEnabled) {
            if (esDirtyFlag) {
                boolean writePerformed = false;//flag for indicating if anything will be written
                SharedPreferences.Editor spe = preferences_.edit();

                //if it's not 'null' then it means that it is written to
                if (esRequestQueueCache != null) {
                    //check if the cached request queue matches the one in persistent memory
                    String currentRQValue = preferences_.getString(REQUEST_PREFERENCE, "");
                    if (!esRequestQueueCache.equals(currentRQValue)) {
                        writePerformed = true;
                        spe.putString(REQUEST_PREFERENCE, esRequestQueueCache);
                    }
                }

                //if it's not 'null' then it means that it is written to
                if (esEventQueueCache != null) {
                    //check if the cached event queue matches the one in persistent memory
                    String currentEQValue = preferences_.getString(EVENTS_PREFERENCE, "");
                    if (!esEventQueueCache.equals(currentEQValue)) {
                        writePerformed = true;
                        spe.putString(EVENTS_PREFERENCE, esEventQueueCache);
                    }
                }

                //if it's not 'null' then it means that it is written to
                if (esHealthCheckCache != null) {
                    //check if the cached health check state matches the one in persistent memory
                    String currentHCValue = preferences_.getString(PREFERENCE_HEALTH_CHECK_STATE, "");
                    if (!esHealthCheckCache.equals(currentHCValue)) {
                        writePerformed = true;
                        spe.putString(PREFERENCE_HEALTH_CHECK_STATE, Utils.wholeCharacters(esHealthCheckCache));
                    }
                }

                if (writePerformed) {
                    //commit the changes if needed
                    spe.commit();
                }
                esDirtyFlag = false;//clear the dirty flag

                //signal the caller about the write that was potentially done
                if (callback != null) {
                    callback.WriteToStorageFinished(writePerformed);
                }
            } else {
                if (callback != null) {
                    callback.WriteToStorageFinished(false);
                }
            }
        }
    }

    /**
     * Stores a text, see {@link #putText}.
     *
     * @param key the name of the preference
     * @param text the text, null to remove the preference
     */
    private void storageWriteText(@NonNull String key, @Nullable String text) {
        putText(preferences_.edit(), key, text).apply();
    }

    /**
     * Puts a text into a write. Half of a character is replaced before: older Android versions can not write it, and then nothing
     * of the file is saved.
     *
     * @param editor the write
     * @param key the name of the preference
     * @param text the text, null to remove the preference
     * @return the write
     */
    private static @NonNull SharedPreferences.Editor putText(@NonNull SharedPreferences.Editor editor, @NonNull String key, @Nullable String text) {
        return editor.putString(key, text == null ? null : Utils.wholeCharacters(text));
    }

    @Override
    public void setServerConfig(String config) {
        //PREFERENCE_SERVER_CONFIG
        storageWriteText(PREFERENCE_SERVER_CONFIG, config);
    }

    @Override
    public String getServerConfig() {
        return preferences_.getString(PREFERENCE_SERVER_CONFIG, null);
    }

    @Override
    public void setContentTriggerGaps(@NonNull String gaps) {
        storageWriteText(PREFERENCE_CONTENT_TRIGGER_GAPS, gaps);
    }

    @Override
    public @NonNull String getContentTriggerGaps() {
        return preferences_.getString(PREFERENCE_CONTENT_TRIGGER_GAPS, "");
    }

    /**
     * Returns an unsorted array of the current stored connections.
     */
    public synchronized String[] getRequests() {
        //TODO this executes too long
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final String joinedConnStr = storageReadRequestQueue();
        //L.v("[CountlyStore] getRequests, size:" + joinedConnStr.length());

        String[] ret = joinedConnStr.length() == 0 ? new String[0] : joinedConnStr.split(DELIMITER);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_getRequests", UtilsTime.getNanoTime() - tsStart);
        }
        return ret;
    }

    /**
     * Returns an unsorted array of the current stored event JSON strings.
     */
    public synchronized String[] getEvents() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final String joinedEventsStr = storageReadEventQueue();
        String[] ret = joinedEventsStr.length() == 0 ? new String[0] : joinedEventsStr.split(DELIMITER);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_getEvents", UtilsTime.getNanoTime() - tsStart);
        }
        return ret;
    }

    /**
     * Returns a list of the current stored events, sorted by timestamp from oldest to newest.
     */
    public synchronized List<Event> getEventList() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final String[] array = getEvents();
        final List<Event> events = new ArrayList<>(array.length);
        for (String s : array) {
            try {
                final Event event = Event.fromJSON(new JSONObject(s), L);
                if (event != null) {
                    events.add(event);
                }
            } catch (JSONException ignored) {
                // should not happen since JSONObject is being constructed from previously stringified JSONObject
                // events -> json objects -> json strings -> storage -> json strings -> here
            }
        }
        // order the events from least to most recent
        Collections.sort(events, new Comparator<Event>() {
            @Override
            public int compare(final Event e1, final Event e2) {
                return Long.compare(e1.timestamp, e2.timestamp);
            }
        });

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_getEventList", UtilsTime.getNanoTime() - tsStart);
        }
        return events;
    }

    /**
     * Returns the number of events in the local event queue.
     *
     * @return the number of events in the local event queue
     */
    public synchronized int getEventQueueSize() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        int ret = getEvents().length;

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_getEventQueueSize", UtilsTime.getNanoTime() - tsStart);
        }
        return ret;
    }

    /**
     * Removes all current events from the local queue and returns them as a
     * URL-encoded JSON string that can be submitted to a ConnectionQueue.
     *
     * @return URL-encoded JSON string of event data from the local event queue
     */
    public synchronized String getEventsForRequestAndEmptyEventQueue() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final List<Event> events = getEventList();//todo could rework to use the string array

        final JSONArray eventArray = new JSONArray();//todo: possibly transform to json array by hand
        for (Event e : events) {
            eventArray.put(e.toJSON(L));
        }

        String result = UtilsNetworking.urlEncodeString(eventArray.toString());

        writeEventDataToStorage("");

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_getEventsForRequestAndEmptyEventQueue", UtilsTime.getNanoTime() - tsStart);
        }
        return result;
    }

    @NonNull public synchronized String getRequestQueueRaw() {
        return storageReadRequestQueue();
    }

    /**
     * Adds a connection to the local store, or to the held requests while holding.
     *
     * @param requestStr the connection to be added, ignored if null or empty
     */
    @SuppressLint("ApplySharedPref")
    public synchronized void addRequest(@NonNull final String requestStr, final boolean writeInSync) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (configurationProvider != null && !configurationProvider.getTrackingEnabled()) {
            L.w("[CountlyStore] addRequest, Tracking config is disabled, request will not be added to the request queue.");
            recordLogCode("w505", 1);
            return;
        }

        if (requestStr.isEmpty()) {
            L.w("[CountlyStore] addRequest, providing null or empty request string");
            return;
        }

        //the read-modify-write below must be atomic against every other store over the same file,
        //not just against this store's own methods - see requestQueueLock
        synchronized (requestQueueLock) {
            List<String> requests = requestsToJoin();

            L.v("[CountlyStore] addRequest, s:[" + writeInSync + "] new q size:[" + (requests.size() + 1) + "] r:[" + requestStr + "]");
            if (requests.size() >= maxRequestQueueSize) {
                checkAndRemoveTooOldRequests(requests); // remove too old requests
                if (requests.size() >= maxRequestQueueSize) { // remove oldest if nothing is too old
                    deleteOldestRequests(requests);
                }
            }

            requests.add(requestStr);
            storeUnlessHeld(requests, writeInSync);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_addRequest", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /** @return the requests a new one goes behind: the held ones themselves while holding, else a copy of the stored ones */
    private @NonNull List<String> requestsToJoin() {
        return holding.get() ? heldRequests : new ArrayList<>(Arrays.asList(getRequests()));
    }

    /**
     * Stores the requests of {@link #requestsToJoin()} with the new one behind them. The held ones stay in memory.
     *
     * @param requests the requests, oldest first
     * @param writeInSync true to wait until they are written
     */
    private void storeUnlessHeld(@NonNull List<String> requests, boolean writeInSync) {
        if (!holding.get()) {
            storageWriteRequestQueue(Utils.joinCountlyStore(requests, DELIMITER), writeInSync);
        }
    }

    /**
     * Removes the oldest requests:
     * 1. Gets the current requests from storage
     * 2. Copies it to a List
     * 3. Removes the first X entry
     * 4. Saves the list to the storage
     */
    synchronized void deleteOldestRequests(List<String> requests) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (requests.size() < maxRequestQueueSize) {
            L.i("[CountlyStore] deleteOldestRequests, Request queue is already under the limit, no need to remove anything");
            return;
        }

        int overflow = requests.size() - maxRequestQueueSize;
        int requestsToRemove;
        if (disableGradualRequestCleaner) {
            requestsToRemove = overflow + 1;
            L.w("[CountlyStore] deleteOldestRequests, the request queue is full, gradual cleaner disabled. Removing all overflow: " + requestsToRemove + " request");
        } else {
            requestsToRemove = Math.min(requestRemovalLoopLimit, overflow) + 1; // +1 because it should open a new place for newcomer
            L.w("[CountlyStore] deleteOldestRequests, the request queue is full, will remove the oldest " + requestsToRemove + " request");
        }
        requests.subList(0, requestsToRemove).clear(); // sublist reflects all changes to the main list
        recordLogCode("w310", requestsToRemove);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_deleteOldestRequest", UtilsTime.getNanoTime() - tsStart);
        }
    }

    void setDisableGradualRequestCleaner(boolean disable) {
        disableGradualRequestCleaner = disable;
    }

    synchronized void deleteOldestRequest_reworked() {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        //atomic against other stores over the same file - see requestQueueLock
        synchronized (requestQueueLock) {
            //todo rework to not need an array and joining by removing the first substring until the delimiter
            String[] requests = getRequests();

            L.i("[CountlyStore] deleteOldestRequest, Will remove the oldest request");

            storageWriteRequestQueue(Utils.joinCountlyStoreArray_reworked(requests, DELIMITER, 1), false);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_deleteOldestRequest", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * Removes too old requests from the queue:
     * 1. Checks if there is a request age limit set
     * - If not returns 0
     * - If there is:
     * 1. Gets the current requests from storage
     * 2. Copies it to a List
     * 3. Iterates over it and removes the old ones
     * 4. Saves the list to the storage
     * 5. Returns the number of removed requests
     */
    synchronized void checkAndRemoveTooOldRequests(List<String> requestList) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }
        if (dropAgeHours <= 0) {
            if (pcc != null) {
                pcc.TrackCounterTimeNs("CountlyStore_checkAndRemoveTooOldRequests", UtilsTime.getNanoTime() - tsStart);
            }

            return;
        }

        int removedRequests = 0;

        L.i("[CountlyStore] checkAndRemoveTooOldRequests, will remove outdated requests from the queue");
        Iterator<String> iterator = requestList.iterator();
        while (iterator.hasNext()) {
            String request = iterator.next();

            // check if the request is too old, and remove it from the list
            if (Utils.isRequestTooOld(request, dropAgeHours, "[CountlyStore]", L)) {
                L.v("[CountlyStore] checkAndRemoveTooOldRequests, removing:" + request);
                iterator.remove();
                removedRequests++;
            }
        }

        // save the new request queue
        if (removedRequests > 0) {
            L.w("[CountlyStore] checkAndRemoveTooOldRequests, removed " + removedRequests + " outdated requests");
            recordLogCode("w330", removedRequests);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_checkAndRemoveTooOldRequests", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * Removes a request from the local store.
     *
     * @param requestStr the request to be removed, ignored if null or empty,
     * or if a matching request cannot be found
     */
    public synchronized void removeRequest(final String requestStr) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (requestStr != null && requestStr.length() > 0) {
            //atomic against other stores over the same file - see requestQueueLock
            synchronized (requestQueueLock) {
                final List<String> requests = new ArrayList<>(Arrays.asList(getRequests()));
                if (requests.remove(requestStr)) {
                    storageWriteRequestQueue(Utils.joinCountlyStore(requests, DELIMITER), false);
                }
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_removeRequest", UtilsTime.getNanoTime() - tsStart);
        }
    }

    public synchronized void replaceRequests(@NonNull final String[] newRequests) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (newRequests != null) {
            final List<String> requests = new ArrayList<>(Arrays.asList(newRequests));
            replaceRequestList(requests);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_replaceRequests", UtilsTime.getNanoTime() - tsStart);
        }
    }

    public synchronized void replaceRequests_reworked(@NonNull final String[] newRequests) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (newRequests != null) {
            //atomic against other stores over the same file - see requestQueueLock
            synchronized (requestQueueLock) {
                storageWriteRequestQueue(Utils.joinCountlyStoreArray_reworked(newRequests, DELIMITER), false);
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_replaceRequests", UtilsTime.getNanoTime() - tsStart);
        }
    }

    public synchronized void replaceRequestList(@NonNull final List<String> newRequests) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (newRequests != null) {
            //atomic against other stores over the same file - see requestQueueLock
            synchronized (requestQueueLock) {
                storageWriteRequestQueue(Utils.joinCountlyStore(newRequests, DELIMITER), false);
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_replaceRequestList", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * Adds a custom event to the local store.
     *
     * @param event event to be added to the local store, must not be null
     */
    void addEvent(final Event event) {
        addEvents(Collections.singletonList(event));
    }

    /**
     * Adds events to the local store with one write.
     *
     * @param added events to be added to the local store
     */
    private synchronized void addEvents(@NonNull List<Event> added) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (configurationProvider != null && !configurationProvider.getTrackingEnabled()) {
            L.w("[CountlyStore] addEvents, Tracking config is disabled, events will not be added to the event queue.");
            recordLogCode("w505", 1);
            return;
        }

        final List<Event> events = getEventList();
        final int room = MAX_EVENTS - events.size();
        if (room > 0) {
            events.addAll(added.subList(0, Math.min(room, added.size())));
            writeEventDataToStorage(joinEvents(events, DELIMITER, pcc, L));
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_addEvent", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * set the new value in event data storage
     *
     * @param eventData
     */
    void writeEventDataToStorage(String eventData) {
        storageWriteEventQueue(eventData, false);
    }

    /**
     * Set the preferences that are used for the star rating
     */
    public synchronized void setStarRatingPreferences(String prefs) {
        storageWriteText(STAR_RATING_PREFERENCE, prefs);
    }

    /**
     * Get the preferences that are used for the star rating
     */
    public synchronized String getStarRatingPreferences() {
        return preferences_.getString(STAR_RATING_PREFERENCE, "");
    }

    public synchronized void setRemoteConfigValues(String values) {
        storageWriteText(REMOTE_CONFIG_VALUES, values);
    }

    public synchronized String getRemoteConfigValues() {
        return preferences_.getString(REMOTE_CONFIG_VALUES, "");
    }

    public synchronized void setCachedAdvertisingId(String advertisingId) {
        preferences_.edit().putString(CACHED_ADVERTISING_ID, advertisingId).apply();
    }

    public synchronized String getCachedAdvertisingId() {
        return preferences_.getString(CACHED_ADVERTISING_ID, "");
    }

    void setConsentPush(boolean consentValue) {
        // The push file is shared and owned by the default instance. ModuleConsent calls this on every
        // init, so without the gate creating a named instance would re-grant the owner's push consent.
        if (!ownsPushStorage) {
            L.d("[CountlyStore] setConsentPush, this instance does not own the shared push storage, skipping the push consent write");
            return;
        }
        preferencesPush_.edit().putBoolean(CONSENT_GCM_PREFERENCES, consentValue).apply();
    }

    Boolean getConsentPush() {
        // Symmetry with setConsentPush: a named instance has no push, so it must not read the owner's
        // consent either.
        if (!ownsPushStorage) {
            return false;
        }
        return preferencesPush_.getBoolean(CONSENT_GCM_PREFERENCES, false);
    }

    public synchronized static Boolean getConsentPushNoInit(Context context) {
        SharedPreferences sp = createPreferencesPush(context);
        return sp.getBoolean(CONSENT_GCM_PREFERENCES, false);
    }

    /**
     * Adds a custom event to the local store.
     *
     * @param key name of the custom event, required, must not be the empty string
     * @param segmentation segmentation values for the custom event, may be null
     * @param timestamp timestamp (seconds since 1970) in GMT when the event occurred
     * @param hour current local hour on device
     * @param dow current day of the week on device
     * @param count count associated with the custom event, should be more than zero
     * @param sum sum associated with the custom event, if not used, pass zero.
     * NaN and infinity values will be quietly ignored.
     */
    public void recordEventToEventQueue(@NonNull final String key, @Nullable final Map<String, Object> segmentation, final int count, final double sum, final double dur, final long timestamp, final int hour, final int dow, final @NonNull String eventID, final @Nullable String previousViewId,
        final @Nullable String currentViewId, final @Nullable String previousEventId) {

        L.d("[CountlyStore] recordEventToEventQueue, key[" + key + "], segmentation[" + segmentation + "], count[" + count + "], sum[" + sum + "], dur[" + dur + "], timestamp[" + timestamp + "], hour[" + hour + "], dow[" + dow + "]");
        L.d("[CountlyStore] recordEventToEventQueue, eventID[" + eventID + "], previousViewId[" + previousViewId + "], currentViewId[" + currentViewId + "], previousEventId[" + previousEventId + "]");

        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final Event event = new Event();
        event.key = key;
        event.segmentation = segmentation;
        event.timestamp = timestamp;
        event.hour = hour;
        event.dow = dow;
        event.count = count;
        event.sum = sum;
        event.dur = dur;
        event.id = eventID;
        event.pvid = previousViewId;
        event.cvid = currentViewId;
        event.peid = previousEventId;

        addEvent(event);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_recordEventToEventQueue", UtilsTime.getNanoTime() - tsStart);
        }
    }

    @Override
    public void recordEventsToEventQueue(@NonNull List<Event> events) {
        // without what is in them, because they can hold prompts and answers
        L.d("[CountlyStore] recordEventsToEventQueue, event count:[" + events.size() + "]");
        addEvents(events);
    }

    /**
     * Removes the specified events from the local store. Does nothing if the event collection
     * is null or empty.
     *
     * @param eventsToRemove collection containing the events to remove from the local store
     */
    public synchronized void removeEvents(final List<Event> eventsToRemove) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        if (eventsToRemove != null && !eventsToRemove.isEmpty()) {
            final List<Event> events = getEventList();
            if (events.removeAll(eventsToRemove)) {
                storageWriteEventQueue(joinEvents(events, DELIMITER, pcc, L), false);
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_removeEvents", UtilsTime.getNanoTime() - tsStart);
        }
    }

    /**
     * Converts a collection of Event objects to a string, with each event JSON string delimited by the specified delimiter.
     * Two colons in a row are written as ":\\u003a", which JSON reads as the same text, so a text of an event never contains the
     * delimiter of the stored queue.
     *
     * @param collection events to join into a delimited string
     * @param delimiter delimiter to use
     */
    @SuppressWarnings("SameParameterValue")
    static String joinEvents(final List<Event> collection, final String delimiter, PerformanceCounterCollector pcc, @NonNull ModuleLog L) {
        long tsStart = 0L;
        if (pcc != null) {
            tsStart = UtilsTime.getNanoTime();
        }

        final List<String> strings = new ArrayList<>(collection.size());
        for (Event e : collection) {
            strings.add(Utils.jsonText(e.toJSON(L), L).replace("::", ":\\u003a"));
        }
        String ret = Utils.joinCountlyStore(strings, delimiter);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("CountlyStore_joinEvents", UtilsTime.getNanoTime() - tsStart);
        }

        return ret;
    }

    public static synchronized void cachePushData(String id_key, String index_key, Context context) {
        SharedPreferences sp = createPreferencesPush(context);
        SharedPreferences.Editor spe = sp.edit();

        spe.putString(CACHED_PUSH_ACTION_ID, id_key);
        spe.putString(CACHED_PUSH_ACTION_INDEX, index_key);

        spe.apply();
    }

    String[] getCachedPushData() {
        String[] res = new String[2];
        // ModuleEvents reads and clears this on EVERY instance, so without the gate the first instance
        // to init would record the owner's push click under its own app key and then delete it.
        if (!ownsPushStorage) {
            return res;
        }
        res[0] = preferencesPush_.getString(CACHED_PUSH_ACTION_ID, null);
        res[1] = preferencesPush_.getString(CACHED_PUSH_ACTION_INDEX, null);
        return res;
    }

    void clearCachedPushData() {
        // Only the owner may drain the shared push click cache; see getCachedPushData.
        if (!ownsPushStorage) {
            L.d("[CountlyStore] clearCachedPushData, this instance does not own the shared push storage, skipping");
            return;
        }
        SharedPreferences.Editor spe = preferencesPush_.edit();

        spe.remove(CACHED_PUSH_ACTION_ID);
        spe.remove(CACHED_PUSH_ACTION_INDEX);
        spe.apply();
    }

    public static void storeMessagingProvider(int provider, Context context) {
        SharedPreferences sp = createPreferencesPush(context);
        sp.edit().putInt(CACHED_PUSH_MESSAGING_PROVIDER, provider).apply();
    }

    public static int getMessagingProvider(Context context) {
        SharedPreferences sp = createPreferencesPush(context);
        return sp.getInt(CACHED_PUSH_MESSAGING_PROVIDER, 0);
    }

    // used by halt(): erases everything this instance persisted
    public synchronized void clear() {
        //under the file lock so a still-draining processor of a removed sibling store cannot interleave
        //its read-modify-write with the wipe
        synchronized (requestQueueLock) {
            final SharedPreferences.Editor prefsEditor = preferences_.edit();
            prefsEditor.remove(EVENTS_PREFERENCE);
            prefsEditor.remove(REQUEST_PREFERENCE);
            prefsEditor.clear();
            prefsEditor.apply();
        }

        //clear explicit storage things
        esDirtyFlag = false;
        esRequestQueueCache = null;
        esEventQueueCache = null;

        //The generated-UUID cache lives in its own (namespaced) file, not in the main store. Without
        //wiping it too, a halt-then-init would silently re-adopt the pre-halt device id through
        //ModuleDeviceId#getUUID - and halt()/haltAllInstances() promise that erasing stored data makes
        //the next session start as a new user (which is also what a privacy-driven erase expects).
        preferencesOpenUdid_.edit().clear().apply();

        // Only the default instance owns the shared push preferences file and what is known about the runs
        // Android ended; a named instance must not wipe the primary instance's when it is halted or cleared.
        if (ownsPushStorage) {
            preferencesPush_.edit().clear().apply();
            clearExits();
        }
    }

    @Nullable
    public String getDeviceID() {
        return preferences_.getString(PREFERENCE_KEY_ID_ID, null);
    }

    @Nullable
    public String getDeviceIDType() {
        return preferences_.getString(PREFERENCE_KEY_ID_TYPE, null);
    }

    public void setDeviceID(String id) {
        storageWriteText(PREFERENCE_KEY_ID_ID, id);
    }

    public void setDeviceIDType(String type) {
        if (type == null) {
            preferences_.edit().remove(PREFERENCE_KEY_ID_TYPE).apply();
        } else {
            preferences_.edit().putString(PREFERENCE_KEY_ID_TYPE, type).apply();
        }
    }

    @Override
    public void setDeviceIDAndType(@Nullable String id, @Nullable String type) {
        //putting null removes the value
        putText(preferences_.edit(), PREFERENCE_KEY_ID_ID, id).putString(PREFERENCE_KEY_ID_TYPE, type).apply();
    }

    public int getDataSchemaVersion() {
        return preferences_.getInt(STORAGE_SCHEMA_VERSION, -1);
    }

    public void setDataSchemaVersion(int version) {
        preferences_.edit().putInt(STORAGE_SCHEMA_VERSION, version).apply();
    }

    /**
     * Check all used preferences to see if any one of the has set some data
     * This would be an indicator that the SDK had been started before
     *
     * @return
     */
    @Override public boolean anythingSetInStorage() {
        if (preferences_.getString(REQUEST_PREFERENCE, null) != null) {
            return true;
        }

        if (preferences_.getString(EVENTS_PREFERENCE, null) != null) {
            return true;
        }

        if (preferences_.getString(STAR_RATING_PREFERENCE, null) != null) {
            return true;
        }

        if (preferences_.getString(CACHED_ADVERTISING_ID, null) != null) {
            return true;
        }

        if (preferences_.getString(REMOTE_CONFIG_VALUES, null) != null) {
            return true;
        }

        if (preferences_.getString(PREFERENCE_KEY_ID_ID, null) != null) {
            return true;
        }

        if (preferences_.getString(PREFERENCE_KEY_ID_TYPE, null) != null) {
            return true;
        }

        if (preferences_.getInt(STORAGE_SCHEMA_VERSION, -100) != -100) {
            return true;
        }

        if (preferences_.getString(PREFERENCE_SERVER_CONFIG, null) != null) {
            return true;
        }

        if (preferences_.getString(PREFERENCE_HEALTH_CHECK_STATE, null) != null) {
            return true;
        }

        // The push preferences file is shared process-wide and owned by the default ("primary")
        // instance. Only the owning instance may treat push data as evidence that ITS storage has
        // been used before. For a named instance the shared push file is not its own data, so
        // counting it here would misdetect a brand-new named store as a legacy install and trigger
        // a schema migration - which, on a fresh store, overrides a developer-supplied device ID
        // with a generated OPEN_UDID. A named instance's freshness is judged by its own store only.
        if (ownsPushStorage) {
            if (preferencesPush_.getInt(CACHED_PUSH_MESSAGING_PROVIDER, -100) != -100) {
                return true;
            }

            if (preferencesPush_.getString(CACHED_PUSH_ACTION_ID, null) != null) {
                return true;
            }

            //noinspection RedundantIfStatement
            if (preferencesPush_.getString(CACHED_PUSH_ACTION_INDEX, null) != null) {
                return true;
            }
        }

        return false;
    }

    public @NonNull String getHealthCheckCounterState() {
        if (explicitStorageModeEnabled) {
            //L.v("[CountlyStore] Returning health check state from cache");
            if (esHealthCheckCache == null) {
                L.v("[CountlyStore] Reading initial health check state from storage");
                esHealthCheckCache = preferences_.getString(PREFERENCE_HEALTH_CHECK_STATE, "");
            }

            return esHealthCheckCache;
        } else {
            //L.v("[CountlyStore] Returning health check state from preferences");
            return preferences_.getString(PREFERENCE_HEALTH_CHECK_STATE, "");
        }
    }

    public void setHealthCheckCounterState(@NonNull String counterState) {
        if (holding.get()) {
            L.v("[CountlyStore] The health check state stays in memory for now");
            return;
        }

        if (explicitStorageModeEnabled) {
            L.v("[CountlyStore] Writing health check state to cache");
            //the cache write clears the dirty flag after its commit, a change in between would never be written
            synchronized (this) {
                esHealthCheckCache = counterState;
                esDirtyFlag = true;
            }
        } else {
            L.v("[CountlyStore] Writing health check state to preferences");
            storageWriteText(PREFERENCE_HEALTH_CHECK_STATE, counterState);
        }
    }

    /**
     * Records a log code for the health check, once the health check module exists.
     *
     * @param code the log code
     * @param count how many times the condition occurred
     */
    private void recordLogCode(@NonNull String code, int count) {
        HealthTracker tracker = healthTracker;
        if (tracker != null) {
            tracker.recordLogCode(code, count);
        }
    }

    /**
     * Adds one automatically detected crash to the stored count. It is applied to the preferences in memory only: the
     * synchronous save of the crash report that follows writes it to storage together with the report, also in explicit
     * storage mode, so reporting a crash costs one write.
     */
    public synchronized void incrementAutomaticCrashCount() {
        int count = preferences_.getInt(PREFERENCE_HEALTH_CHECK_AUTOMATIC_CRASHES, 0);
        preferences_.edit().putInt(PREFERENCE_HEALTH_CHECK_AUTOMATIC_CRASHES, count + 1).apply();
    }

    @SuppressLint("ApplySharedPref")
    @Override
    public void setAnrState(long handledUntilMs, @NonNull String appVersions) {
        putText(exits().edit(), PREFERENCE_ANR_APP_VERSION, appVersions).putLong(PREFERENCE_ANR_HANDLED_UNTIL, handledUntilMs).commit();
    }

    @Override
    public long getAnrHandledUntilMs() {
        return exits().getLong(PREFERENCE_ANR_HANDLED_UNTIL, 0);
    }

    @Override
    public @NonNull String getAnrAppVersion() {
        return exits().getString(PREFERENCE_ANR_APP_VERSION, "");
    }

    @SuppressLint("ApplySharedPref")
    @Override
    public void setLowMemoryKillState(long handledUntilMs, @NonNull String appVersions) {
        putText(exits().edit(), PREFERENCE_LOW_MEMORY_KILL_APP_VERSION, appVersions).putLong(PREFERENCE_LOW_MEMORY_KILL_HANDLED_UNTIL, handledUntilMs).commit();
    }

    @Override
    public long getLowMemoryKillHandledUntilMs() {
        return exits().getLong(PREFERENCE_LOW_MEMORY_KILL_HANDLED_UNTIL, 0);
    }

    @Override
    public @NonNull String getLowMemoryKillAppVersion() {
        return exits().getString(PREFERENCE_LOW_MEMORY_KILL_APP_VERSION, "");
    }

    /**
     * Returns the stored count of automatically detected crashes and sets it back to 0.
     *
     * @return the stored count
     */
    public synchronized int takeAutomaticCrashCount() {
        int count = preferences_.getInt(PREFERENCE_HEALTH_CHECK_AUTOMATIC_CRASHES, 0);
        if (count != 0) {
            preferences_.edit().remove(PREFERENCE_HEALTH_CHECK_AUTOMATIC_CRASHES).apply();
        }
        return count;
    }

    public int getMaxRequestQueueSize() {
        return maxRequestQueueSize;
    }
}