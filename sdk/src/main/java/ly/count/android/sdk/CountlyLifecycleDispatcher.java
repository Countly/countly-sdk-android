package ly.count.android.sdk;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The single process-wide bridge between Android's lifecycle callbacks and the SDK's instances.
 * <p>
 * Android delivers {@link Application.ActivityLifecycleCallbacks} on the main thread, while
 * {@code halt()} / {@code removeInstance()} can be called from any thread the app chooses. Before this
 * class each Countly instance registered its own callbacks and dispatched by iterating its mutable
 * {@code modules} list, which gave two race outcomes against a concurrent teardown: a
 * {@code ConcurrentModificationException} while the list was being cleared, or a
 * {@code NullPointerException} once the module fields had been nulled. The second one is not theoretical -
 * it killed a CI run at test 108 of 1023 with
 * {@code ModuleViews.resetFirstView() on a null object reference} thrown out of {@code Activity.onStop},
 * which Android turns into a host-app crash.
 * <p>
 * Two properties fix that, and neither needs a lock on the dispatch path:
 * <ol>
 *     <li>ONE registration for the whole process, holding instances in a {@link CopyOnWriteArrayList}.
 *     Iteration is over an immutable snapshot, so a teardown removing an instance mid-dispatch can never
 *     provoke a {@code ConcurrentModificationException}, and N instances no longer mean N registrations
 *     against the {@code Application}.</li>
 *     <li>Teardown deregisters as its FIRST act, before it nulls anything. An event already in flight is
 *     stopped by the instance's own {@code tearingDown} gate; every later event never reaches it.</li>
 * </ol>
 * Registration happens from {@link CountlyInitProvider} before {@code Application.onCreate}, and again
 * (idempotently) from {@code Countly.init} so an app that removed the provider from its manifest still
 * gets lifecycle events.
 */
class CountlyLifecycleDispatcher implements Application.ActivityLifecycleCallbacks, ComponentCallbacks {

    private static final CountlyLifecycleDispatcher instance = new CountlyLifecycleDispatcher();

    // Copy-on-write: the main thread iterates this while any thread may be tearing an instance down.
    private final CopyOnWriteArrayList<Countly> instances = new CopyOnWriteArrayList<>();

    // Guards the one-time registration. Volatile because init can run on any thread while the provider
    // has already registered on the main thread.
    private volatile boolean registered = false;

    // Makes {count mutation + instance-list capture} atomic per started/stopped event, and
    // {addInstance + count snapshot} atomic against it. Held for nanoseconds (an int and a list
    // reference) - dispatch into instances always happens OUTSIDE this lock, so the main thread never
    // meaningfully blocks here.
    private final Object stateLock = new Object();

    private int startedActivityCount = 0;

    // True only when register() ran from CountlyInitProvider, i.e. before any activity could have
    // started. Only then is startedActivityCount the exact process-wide truth; a late registration
    // (provider stripped from the manifest, first registration at init time) has missed events and
    // callers must fall back to the ProcessLifecycleOwner heuristic.
    private volatile boolean countExactSinceProcessStart = false;

    // the Application the callbacks are on; Robolectric builds a new one per test within one process
    private volatile Application registeredApplication;

    // The intents this process created activities with, true for one the system kept from an earlier process. Weak and
    // compared by identity: a rotation gives the new activity the same intent object. Also its own lock, init reads it.
    private final Map<Intent, Boolean> createdIntents = new WeakHashMap<>();

    private CountlyLifecycleDispatcher() {
    }

    static CountlyLifecycleDispatcher getInstance() {
        return instance;
    }

    /**
     * Registers this dispatcher against the Application once. Safe to call repeatedly and from any thread: later
     * calls with the same Application do nothing, and a different Application takes over the registration.
     */
    void register(@Nullable Context context) {
        register(context, false);
    }

    /**
     * @param fromProvider true when called by {@link CountlyInitProvider} (before any activity can
     * exist), which is what makes the started-activity count exact from process start
     */
    void register(@Nullable Context context, boolean fromProvider) {
        if (context == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        if (!(appContext instanceof Application)) {
            return;
        }
        Application application = (Application) appContext;
        if (registered && registeredApplication == application) {
            return;
        }
        synchronized (instance) {
            if (registered && registeredApplication == application) {
                return;
            }
            Application previous = registeredApplication;
            if (previous != null) {
                previous.unregisterActivityLifecycleCallbacks(this);
                previous.unregisterComponentCallbacks(this);
                synchronized (stateLock) {
                    startedActivityCount = 0;
                }
            }
            application.registerActivityLifecycleCallbacks(this);
            application.registerComponentCallbacks(this);
            registeredApplication = application;
            countExactSinceProcessStart = fromProvider;
            registered = true;
        }
    }

    boolean isRegistered() {
        return registered;
    }

    /**
     * Adds the instance and returns the started-activity count, taken atomically with joining: the instance receives
     * exactly the events after this snapshot, never one that is also included in it. When asked to, the instance's own
     * activity counter is seeded with the snapshot in the same step, before any event can reach it: an activity stop
     * delivered between joining and a later seed would find a counter of zero, be dropped, and leave the count one too
     * high for good.
     *
     * @param countly the instance joining
     * @param seedActivityCount whether to add the exact count to the instance's activity counter
     * @return the exact number of currently started activities, or -1 when the dispatcher was not
     * registered before the first activity and the count is therefore not trustworthy
     */
    int addInstance(@NonNull Countly countly, boolean seedActivityCount) {
        synchronized (stateLock) {
            if (!instances.contains(countly)) {
                instances.add(countly);
                if (seedActivityCount && countExactSinceProcessStart) {
                    countly.seedActivityCount(startedActivityCount);
                }
            }
            return countExactSinceProcessStart ? startedActivityCount : -1;
        }
    }

    /** True when {@link #register} ran before any activity could have started (provider path). */
    boolean hasExactActivityCount() {
        return countExactSinceProcessStart;
    }

    /** The number of currently started activities; only meaningful when {@link #hasExactActivityCount()}. */
    int getStartedActivityCount() {
        synchronized (stateLock) {
            return startedActivityCount;
        }
    }

    // Test support only: instrumented tests share one process and one dispatcher, so a test that
    // simulates lifecycle events must start from a known state without depending on every other test
    // having halted its instances.
    void resetForTests() {
        synchronized (stateLock) {
            instances.clear();
            startedActivityCount = 0;
        }
    }

    /**
     * Removes the instance and does not return until no lifecycle event can still be in flight toward it, so
     * its owner may tear state down without racing the main thread. This is what turns the teardown race from
     * "guarded" into "closed": {@code tearingDown} and the per-dereference null checks stop the crash, but
     * only this stops the event from arriving at all.
     * <p>
     * Dispatch runs on the main thread, so the guarantee is "the main thread has moved past any dispatch that
     * could still see this instance". Called ON the main thread that is already true - we are the dispatch
     * thread. From any other thread it costs one posted no-op to the main looper: by the time it runs, any
     * dispatch that captured the instance before its removal has finished, because both run on that thread.
     * <p>
     * The caller MUST NOT hold a lock the main thread might want - the teardown path calls this before it
     * takes the instance monitor for exactly that reason, since the main thread could be blocked on that
     * monitor inside a dispatch and the two would deadlock until the timeout. If the looper cannot run the
     * hop within a second (wedged main thread) this gives up: the instance is already removed, and the
     * per-dispatch gate still stops a straggler.
     */
    void removeInstanceAndQuiesce(@NonNull Countly countly, @NonNull ModuleLog L) {
        instances.remove(countly);
        quiesce(L);
    }

    /**
     * Waits until the main thread has moved past every dispatch that started before this call, the second half of
     * {@link #removeInstanceAndQuiesce}. Instances removed with {@link #removeInstance} before one call are all
     * covered by it, so tearing several down costs one hop rather than one each. Same rules and same one second
     * bound as {@link #removeInstanceAndQuiesce}.
     */
    void quiesce(@NonNull ModuleLog L) {
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            return;
        }

        final CountDownLatch drained = new CountDownLatch(1);
        if (!new Handler(mainLooper).post(new Runnable() {
            @Override public void run() {
                drained.countDown();
            }
        })) {
            L.w("[CountlyLifecycleDispatcher] quiesce, the main looper refused the drain hop, proceeding with teardown");
            return;
        }
        try {
            if (!drained.await(1, TimeUnit.SECONDS)) {
                L.w("[CountlyLifecycleDispatcher] quiesce, the main thread did not drain within 1s, proceeding with teardown");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            L.w("[CountlyLifecycleDispatcher] quiesce, interrupted while waiting for the main thread to drain");
        }
    }

    /**
     * Stops delivering lifecycle events to this instance, without waiting for a dispatch already under way; pair it
     * with {@link #quiesce} before tearing the instance down.
     */
    void removeInstance(@NonNull Countly countly) {
        instances.remove(countly);
    }

    /**
     * Reads the intent of an activity. An app can override {@code getIntent}, and one that fails must not stop the
     * activity from opening.
     *
     * @param activity the activity
     * @return its intent, null when there is none
     */
    static @Nullable Intent intentOf(@NonNull Activity activity) {
        try {
            return activity.getIntent();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Remembers the intent an activity is created with. An intent this process already knows keeps its first answer: a
     * rotation creates the activity again with a saved state, but in the same process.
     *
     * @param activity the activity that is being created
     * @param restored whether the system kept a state for it
     */
    private void rememberIntent(@NonNull Activity activity, boolean restored) {
        Intent intent = intentOf(activity);
        if (intent == null) {
            return;
        }
        synchronized (createdIntents) {
            if (!createdIntents.containsKey(intent)) {
                createdIntents.put(intent, restored);
            }
        }
    }

    /**
     * Tells whether an activity came back with this intent from an earlier process, after the system stopped the app in
     * the background.
     *
     * @param intent the intent of an activity
     * @return true when an earlier process was already opened with it
     */
    boolean isFromEarlierProcess(@NonNull Intent intent) {
        synchronized (createdIntents) {
            return Boolean.TRUE.equals(createdIntents.get(intent));
        }
    }

    /**
     * Called on API 29 and later, with the state the system kept. {@link #onActivityCreated} only gets what the activity
     * passes to {@code super.onCreate}, which is null in some apps, those with React Native screens for example.
     */
    @Override public void onActivityPreCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
        rememberIntent(activity, savedInstanceState != null);
    }

    @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
        rememberIntent(activity, savedInstanceState != null);
        CountlyActivityHolder.getInstance().setActivity(activity);
        for (Countly countly : instances) {
            countly.dispatchActivityCreated(activity);
        }
    }

    @Override public void onActivityStarted(@NonNull Activity activity) {
        CountlyActivityHolder.getInstance().setActivity(activity);
        //count and list snapshot move together: an instance added concurrently either is in the
        //snapshot and gets this event (its addInstance() count predates the increment) or is not and
        //has the event in its seeded count - never both, never neither
        Object[] toNotify;
        synchronized (stateLock) {
            startedActivityCount++;
            toNotify = instances.toArray();
        }
        for (Object countly : toNotify) {
            ((Countly) countly).dispatchActivityStarted(activity);
        }
    }

    @Override public void onActivityResumed(@NonNull Activity activity) {
        CountlyActivityHolder.getInstance().setActivity(activity);
        for (Countly countly : instances) {
            countly.dispatchActivityResumed(activity);
        }
    }

    @Override public void onActivityPaused(@NonNull Activity activity) {
        for (Countly countly : instances) {
            countly.dispatchActivityPaused(activity);
        }
    }

    @Override public void onActivityStopped(@NonNull Activity activity) {
        //see onActivityStarted for the count/snapshot pairing
        Object[] toNotify;
        synchronized (stateLock) {
            if (startedActivityCount > 0) {
                startedActivityCount--;
            }
            toNotify = instances.toArray();
        }
        for (Object countly : toNotify) {
            ((Countly) countly).dispatchActivityStopped(activity);
        }
    }

    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
        for (Countly countly : instances) {
            countly.dispatchActivitySaveInstanceState(activity);
        }
    }

    @Override public void onActivityDestroyed(@NonNull Activity activity) {
        CountlyActivityHolder.getInstance().clearActivity(activity);
        for (Countly countly : instances) {
            countly.dispatchActivityDestroyed(activity);
        }
    }

    @Override public void onConfigurationChanged(@NonNull Configuration newConfig) {
        for (Countly countly : instances) {
            countly.dispatchConfigurationChanged(newConfig);
        }
    }

    @Override public void onLowMemory() {
        for (Countly countly : instances) {
            countly.dispatchLowMemory();
        }
    }
}
