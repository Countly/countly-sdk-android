package ly.count.android.sdk;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads the Meta Install Referrer from the content providers of the Facebook, Instagram and Facebook Lite apps,
 * {@code content://<authority>/<facebook app id>}. The provider must belong to the expected app. When more than
 * one app answers, the latest interaction wins. The SDK does not decrypt the referrer; the server does.
 * <p>
 * The app has to see these packages on Android 11 and later: the SDK's manifest declares them in {@code <queries>}.
 */
class ContentProviderMetaReferrerReader extends MetaReferrerReader {
    static final String COLUMN_INSTALL_REFERRER = "install_referrer";
    static final String COLUMN_IS_CT = "is_ct";
    static final String COLUMN_ACTUAL_TIMESTAMP = "actual_timestamp";

    //{authority, package that must own it}
    static final String[][] META_PROVIDERS = {
        { "com.facebook.katana.provider.InstallReferrerProvider", "com.facebook.katana" },
        { "com.instagram.contentprovider.InstallReferrerProvider", "com.instagram.android" },
        { "com.facebook.lite.provider.InstallReferrerProvider", "com.facebook.lite" },
    };

    //how long the providers may take together
    static final long DEFAULT_TIMEOUT_MS = 5000;

    final String[][] providers;
    final ModuleLog L;
    long timeoutMs = DEFAULT_TIMEOUT_MS;

    /**
     * Reads from the Facebook, Instagram and Facebook Lite apps
     *
     * @param L the log of the instance
     */
    ContentProviderMetaReferrerReader(@NonNull ModuleLog L) {
        this(META_PROVIDERS, L);
    }

    /**
     * @param providers pairs of a content provider authority and the package that must own it
     * @param L the log of the instance
     */
    ContentProviderMetaReferrerReader(@NonNull String[][] providers, @NonNull ModuleLog L) {
        super();
        this.providers = providers.clone();
        this.L = L;
    }

    @Override
    void read(@NonNull final Context context, @NonNull final String facebookAppId, @NonNull final Callback callback) {
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final AtomicReference<Result> answer = new AtomicReference<>();
        final AtomicBoolean allAnswered = new AtomicBoolean(false);
        final Thread query = new Thread(() -> {
            try {
                allAnswered.set(readNow(appContext, facebookAppId, answer));
            } catch (Exception e) {
                L.w("[ContentProviderMetaReferrerReader] read, reading failed: " + e);
            }
        }, "Countly-MetaReferrer-query");
        query.setDaemon(true);

        Thread waiter = new Thread(() -> {
            query.start();
            try {
                query.join(timeoutMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (query.isAlive()) {
                //the Play referrer is not held back by a provider that hangs, what the ones before it answered is used
                L.w("[ContentProviderMetaReferrerReader] read, not every provider answered in " + timeoutMs + " ms, going on with what was read");
            }
            //read before the answer: when all answered, the answer is final
            boolean complete = allAnswered.get();
            callback.onResult(answer.get(), complete);
        }, "Countly-MetaReferrer");
        waiter.setDaemon(true);
        waiter.start();
    }

    /**
     * Asks every provider, on the calling thread, keeping the best answer so far in {@code best} after each
     * provider, so a reader that gives up on a provider that hangs still has what the others answered
     *
     * @param context any context of the app
     * @param facebookAppId the app id the referrer is asked for
     * @param best holds the answer with the latest interaction so far
     * @return true when every provider on the device answered
     */
    boolean readNow(@NonNull Context context, @NonNull String facebookAppId, @NonNull AtomicReference<Result> best) {
        boolean allAnswered = true;
        for (String[] provider : providers) {
            if (ownedBy(context, provider[0], provider[1])) {
                allAnswered &= readProvider(context, provider[0], facebookAppId, best);
            }
        }
        return allAnswered;
    }

    /**
     * Asks one provider
     *
     * @param context any context of the app
     * @param authority the authority of the provider
     * @param facebookAppId the app id the referrer is asked for
     * @param best replaced with its answer when that has the latest interaction so far
     * @return true when it answered, also when it has no referrer
     */
    boolean readProvider(@NonNull Context context, @NonNull String authority, @NonNull String facebookAppId, @NonNull AtomicReference<Result> best) {
        Uri uri = Uri.parse("content://" + authority + "/" + facebookAppId);
        String[] projection = { COLUMN_INSTALL_REFERRER, COLUMN_IS_CT, COLUMN_ACTUAL_TIMESTAMP };
        try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
            if (cursor == null) {
                //Android gives no cursor also when the provider's process died
                L.d("[ContentProviderMetaReferrerReader] readProvider, [" + authority + "] gave no answer");
                return false;
            }
            Result result = cursor.moveToFirst() ? resultOf(cursor) : null;
            Result current = best.get();
            if (result != null && (current == null || result.actualTimestamp > current.actualTimestamp)) {
                best.set(result);
            }
            return true;
        } catch (Exception e) {
            //SecurityException when the provider refuses this app
            L.d("[ContentProviderMetaReferrerReader] readProvider, [" + authority + "] did not answer: " + e);
            return false;
        }
    }

    /**
     * Whether the provider is there and belongs to the expected app
     *
     * @param context any context of the app
     * @param authority the authority of the provider
     * @param expectedPackage the package that must own it
     * @return true when the provider can be asked
     */
    boolean ownedBy(@NonNull Context context, @NonNull String authority, @NonNull String expectedPackage) {
        ProviderInfo info;
        try {
            info = context.getPackageManager().resolveContentProvider(authority, 0);
        } catch (Exception e) {
            return false;
        }
        if (info == null) {
            //the app is not installed, or this app cannot see it
            return false;
        }
        if (!expectedPackage.equals(info.packageName)) {
            L.w("[ContentProviderMetaReferrerReader] ownedBy, [" + authority + "] belongs to [" + info.packageName + "], not to [" + expectedPackage + "], not read");
            return false;
        }
        return true;
    }

    /**
     * Reads the answer out of the provider's row
     *
     * @param cursor the cursor, on the row
     * @return the answer, null when the row has no referrer
     */
    @Nullable static Result resultOf(@NonNull Cursor cursor) {
        String referrer = stringOf(cursor, COLUMN_INSTALL_REFERRER);
        if (isBlank(referrer)) {
            return null;
        }
        //is_ct missing: the server counts it as a click, so send 1
        int isCt = longOf(cursor, COLUMN_IS_CT, 1) == 0 ? 0 : 1;
        return new Result(referrer, isCt, longOf(cursor, COLUMN_ACTUAL_TIMESTAMP, 0));
    }

    /**
     * @param cursor the cursor, on the row
     * @param column the column to read
     * @return the text, null when the column is missing or empty
     */
    @Nullable static String stringOf(@NonNull Cursor cursor, @NonNull String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? null : cursor.getString(index);
    }

    /**
     * @param cursor the cursor, on the row
     * @param column the column to read
     * @param fallback the value for a missing or empty column
     * @return the number
     */
    static long longOf(@NonNull Cursor cursor, @NonNull String column, long fallback) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getLong(index);
    }

    /**
     * @param value the text to check
     * @return true for null, an empty text, or only whitespace
     */
    static boolean isBlank(@Nullable String value) {
        if (value == null) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
