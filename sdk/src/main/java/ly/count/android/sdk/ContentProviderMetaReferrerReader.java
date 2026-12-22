package ly.count.android.sdk;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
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
        final Thread query = new Thread(() -> {
            try {
                readNow(appContext, facebookAppId, answer);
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
            callback.onResult(answer.get());
        }, "Countly-MetaReferrer");
        waiter.setDaemon(true);
        waiter.start();
    }

    /**
     * Asks every provider, on the calling thread
     *
     * @param context any context of the app
     * @param facebookAppId the app id the referrer is asked for
     * @return the answer with the latest interaction, null when no provider has one
     */
    @Nullable Result readNow(@NonNull Context context, @NonNull String facebookAppId) {
        return readNow(context, facebookAppId, new AtomicReference<>());
    }

    /**
     * Asks every provider, on the calling thread, keeping the best answer so far in {@code best} after each
     * provider, so a reader that gives up on a provider that hangs still has what the others answered
     *
     * @param context any context of the app
     * @param facebookAppId the app id the referrer is asked for
     * @param best holds the answer with the latest interaction so far
     * @return the answer with the latest interaction, null when no provider has one
     */
    @Nullable Result readNow(@NonNull Context context, @NonNull String facebookAppId, @NonNull AtomicReference<Result> best) {
        for (String[] provider : providers) {
            Result result = readProvider(context, provider[0], provider[1], facebookAppId);
            Result current = best.get();
            if (result != null && (current == null || result.actualTimestamp > current.actualTimestamp)) {
                best.set(result);
            }
        }
        return best.get();
    }

    /**
     * Asks one provider
     *
     * @param context any context of the app
     * @param authority the authority of the provider
     * @param expectedPackage the package that must own it
     * @param facebookAppId the app id the referrer is asked for
     * @return its answer, null when it has none, is not there or belongs to another app
     */
    @Nullable Result readProvider(@NonNull Context context, @NonNull String authority, @NonNull String expectedPackage, @NonNull String facebookAppId) {
        if (!ownedBy(context, authority, expectedPackage)) {
            return null;
        }
        Uri uri = Uri.parse("content://" + authority + "/" + facebookAppId);
        String[] projection = { COLUMN_INSTALL_REFERRER, COLUMN_IS_CT, COLUMN_ACTUAL_TIMESTAMP };
        try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? resultOf(cursor) : null;
        } catch (Exception e) {
            //SecurityException when the provider refuses this app, or a provider process that died
            L.d("[ContentProviderMetaReferrerReader] readProvider, [" + authority + "] did not answer: " + e);
            return null;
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
