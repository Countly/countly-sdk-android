package ly.count.android.sdk;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Reads the Meta Install Referrer once. The default implementation is {@link ContentProviderMetaReferrerReader};
 * tests provide their own through {@code CountlyConfig.metaReferrerReader}.
 */
abstract class MetaReferrerReader {

    /**
     * What a Meta app answered: the raw (encrypted) install referrer, whether the ad was clicked
     * (is_ct, 1 click, 0 view) and Meta's time of the interaction in seconds (0 when not given).
     */
    static final class Result {
        @NonNull final String installReferrer;
        final int isCt;
        final long actualTimestamp;

        /**
         * @param installReferrer the raw (encrypted) install referrer
         * @param isCt 1 for a click, 0 for a view
         * @param actualTimestamp the time of the interaction in seconds, 0 for none
         */
        Result(@NonNull String installReferrer, int isCt, long actualTimestamp) {
            this.installReferrer = installReferrer;
            this.isCt = isCt;
            this.actualTimestamp = actualTimestamp;
        }
    }

    interface Callback {
        /**
         * @param result the referrer, or null when no Meta app gave one
         * @param complete whether every Meta app on the device answered; when not, a later read can still find a referrer
         */
        void onResult(@Nullable Result result, boolean complete);
    }

    /**
     * Reads the referrer of this Facebook app id and calls the callback exactly once, on another thread.
     * It never blocks the calling thread.
     *
     * @param context any context of the app
     * @param facebookAppId the app id the referrer is asked for
     * @param callback gets the answer
     */
    abstract void read(@NonNull Context context, @NonNull String facebookAppId, @NonNull Callback callback);
}
