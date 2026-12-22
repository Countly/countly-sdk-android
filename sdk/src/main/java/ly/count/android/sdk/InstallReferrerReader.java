package ly.count.android.sdk;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Reads the install referrer once. The default implementation is {@link PlayInstallReferrerReader};
 * tests provide their own through {@code CountlyConfig.installReferrerReader}.
 */
abstract class InstallReferrerReader {
    //the referrer was read; the value may be null or empty when the install had none
    static final int STATUS_OK = 0;
    //the store service could not answer now; try again on a later launch
    static final int STATUS_RETRY = 1;
    //this device or store can never answer
    static final int STATUS_NOT_SUPPORTED = 2;

    /**
     * What the store answered. Timestamps are in seconds, 0 when the store did not give them.
     */
    static final class Details {
        @Nullable final String referrer;
        final long clickTs;
        final long installTs;
        final long clickTsServer;
        final long installTsServer;
        @Nullable final String installVersion;

        /**
         * An answer without times
         *
         * @param referrer the raw referrer
         */
        Details(@Nullable String referrer) {
            this(referrer, 0, 0, 0, 0, null);
        }

        /**
         * @param referrer the raw referrer
         * @param clickTs when the store link was clicked, by the device's clock
         * @param installTs when the install began, by the device's clock
         * @param clickTsServer when the store link was clicked, by the store's clock
         * @param installTsServer when the install began, by the store's clock
         * @param installVersion the app version that was installed first
         */
        Details(@Nullable String referrer, long clickTs, long installTs, long clickTsServer, long installTsServer, @Nullable String installVersion) {
            this.referrer = referrer;
            this.clickTs = clickTs;
            this.installTs = installTs;
            this.clickTsServer = clickTsServer;
            this.installTsServer = installTsServer;
            this.installVersion = installVersion;
        }
    }

    interface Callback {
        /**
         * @param status a STATUS_ value
         * @param details what the store answered, null without an answer
         */
        void onResult(int status, @Nullable Details details);

        /**
         * Answers with a referrer that has no times
         *
         * @param status a STATUS_ value
         * @param referrer the raw referrer, null for none
         */
        default void onResult(int status, @Nullable String referrer) {
            onResult(status, referrer == null ? null : new Details(referrer));
        }
    }

    /**
     * @return false when the reading library is not part of the app
     */
    abstract boolean isAvailable();

    /**
     * Reads the referrer and calls the callback exactly once, possibly on another thread.
     *
     * @param context any context of the app
     * @param callback gets the status and the answer
     */
    abstract void read(@NonNull Context context, @NonNull Callback callback);
}
