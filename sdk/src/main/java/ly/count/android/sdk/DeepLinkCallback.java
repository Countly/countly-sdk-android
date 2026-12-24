package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Tells the app where a link wants to take the user. Set it with
 * {@link CountlyConfig#setDeepLinkCallback(DeepLinkCallback)}.
 * <p>
 * The SDK calls it on the main thread, never inside {@code init} or another call of the app. When the link came to an
 * activity that finishes at once, for example one that only forwards links, no other activity may be shown yet.
 * <p>
 * Anybody can write a link that opens the app, so route only to screens that are safe to open from outside, and do not open
 * the {@code url} without a check, in a web view for example.
 */
public interface DeepLinkCallback {
    enum Type {
        /**
         * The app was opened by a link: automatically from the launch intent, or through
         * {@code attribution().recordDeepLink(Uri)}. A link the app starts itself while it is open is not reported, so the
         * callback can route with such a link.
         */
        OPENED,
        /**
         * First launch after an install from a link: the install referrer carried a {@code dl} deep link. The first launch
         * after an update of an app that already used the SDK is none.
         */
        DEFERRED,
        /**
         * First launch, and no link opened the app and the install referrer carried no deep link.
         */
        NONE
    }

    /**
     * @param type what happened
     * @param path where to route: the {@code dl} parameter when present, otherwise for a Countly smart link
     * ({@code /at/<app id>/<code>/<path>}) the path after the campaign code, otherwise the link's path.
     * It always starts with one {@code /}; of a {@code dl} that is a whole address only what follows the host is left.
     * Null when there is nothing to route to (always null for {@link Type#NONE}).
     * @param url the full link that opened the app for {@link Type#OPENED}, the raw install referrer for
     * {@link Type#DEFERRED}, null for {@link Type#NONE}
     */
    void onDeepLink(@NonNull Type type, @Nullable String path, @Nullable String url);
}
