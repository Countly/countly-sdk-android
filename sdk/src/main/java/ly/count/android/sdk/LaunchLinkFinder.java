package ly.count.android.sdk;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import ly.count.android.sdk.messaging.CountlyPush;

/**
 * Finds the link that opened the app, in the intents of its activities. {@link CountlyLifecycleDispatcher} shows it every
 * activity from the start of the process, so an instance that starts later still gets the link when the activity that was
 * opened by it is gone.
 * <p>
 * A link that arrives while the app comes from a stopped state opens it, whoever started the activity. While the app is
 * open only a link from outside does: the app's own links are its navigation.
 */
class LaunchLinkFinder {
    //marks the intent of a link as looked at. A splash screen can hand a copy of it to the next screen, the mark goes along
    static final String LOOKED_AT_EXTRA = "ly.count.android.sdk.deeplink_handled";

    //the intents looked at, weak and compared by identity: a rotation gives the new activity the same intent object
    private final Set<Intent> lookedAt = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<String> takenBy = new HashSet<>();
    private boolean appOpening = true;
    private Uri launchLink = null;

    /**
     * Looks at the intent of an activity for a link that opens the app, once per intent
     *
     * @param activity the activity
     * @param created true for the intent the activity was created with, false when the activity is shown again and the
     * intent can be one that the app got in onNewIntent and set
     */
    void look(@NonNull Activity activity, boolean created) {
        Intent intent = intentOf(activity);
        //an app that is opened from the list of recent apps gets the intent again that opened it before it was closed
        if (intent == null || !firstLook(intent) || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            return;
        }
        Uri link = linkOf(intent);
        if (link != null) {
            keepWhenItOpensTheApp(link, comesFromOutside(activity, intent, created));
        } else if (Intent.ACTION_MAIN.equals(intent.getAction())) {
            //the app icon opened the app, a link that follows before a screen is shown is started by the app itself
            opened();
        }
    }

    /**
     * Keeps a link for the instances when it opens the app
     *
     * @param link the link
     * @param fromOutside whether it comes from outside, such a link counts also while the app is open
     */
    private synchronized void keepWhenItOpensTheApp(@NonNull Uri link, boolean fromOutside) {
        if (appOpening || fromOutside) {
            launchLink = link;
            takenBy.clear();
            appOpening = false;
        }
    }

    /**
     * Passes over an activity that Android restored: its intent opened the app in an earlier process
     *
     * @param activity the activity
     */
    void skip(@NonNull Activity activity) {
        Intent intent = intentOf(activity);
        if (intent != null) {
            firstLook(intent);
        }
    }

    /**
     * The app is open from now on
     */
    synchronized void opened() {
        appOpening = false;
    }

    /**
     * The app is in the background, the next link opens it
     */
    synchronized void closed() {
        appOpening = true;
    }

    /**
     * Hands out the link that opened the app last, once to each instance
     *
     * @param instanceName the name of the instance that asks
     * @return the link, null when no link opened the app or the instance got it before
     */
    synchronized @Nullable Uri take(@NonNull String instanceName) {
        return launchLink != null && takenBy.add(instanceName) ? launchLink : null;
    }

    /**
     * Forgets everything, for a new Application in the same process
     */
    synchronized void reset() {
        lookedAt.clear();
        takenBy.clear();
        appOpening = true;
        launchLink = null;
    }

    /**
     * Marks an intent as looked at
     *
     * @param intent the intent
     * @return true when neither it nor the one it was copied from was looked at before
     */
    private boolean firstLook(@NonNull Intent intent) {
        synchronized (this) {
            if (!lookedAt.add(intent)) {
                return false;
            }
        }
        try {
            if (linkOf(intent) != null) {
                if (intent.getBooleanExtra(LOOKED_AT_EXTRA, false)) {
                    return false;
                }
                intent.putExtra(LOOKED_AT_EXTRA, true);
            }
        } catch (Exception ignored) {
            //extras of another app that can not be read: the intent itself is remembered
        }
        return true;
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
     * Reads the link an intent opens
     *
     * @param intent the intent of an activity, null for none
     * @return the link, null for an intent that opens none
     */
    static @Nullable Uri linkOf(@Nullable Intent intent) {
        Uri data = intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) ? intent.getData() : null;
        return data != null && isLinkScheme(data.getScheme()) ? data : null;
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
     * Tells whether a link that arrives while the app is open comes from outside it: from another app, or from a push the
     * SDK showed. Android names who started an activity only when it is created, and from API 22 on.
     *
     * @param activity the activity that got the link
     * @param intent the intent with the link
     * @param created see look
     * @return false for a link the app started itself, and when Android does not tell
     */
    static boolean comesFromOutside(@NonNull Activity activity, @NonNull Intent intent, boolean created) {
        try {
            if (intent.hasExtra(CountlyPush.EXTRA_ACTION_INDEX)) {
                return true;
            }
            if (!created || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
                return false;
            }
            Uri starter = activity.getReferrer();
            return starter == null || !"android-app".equals(starter.getScheme()) || !activity.getPackageName().equals(starter.getHost());
        } catch (Exception e) {
            //extras that can not be read belong to another app
            return true;
        }
    }
}
