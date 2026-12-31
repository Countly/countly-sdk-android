package ly.count.android.sdk;

import androidx.annotation.NonNull;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Which version of the app ran from when on, the oldest first. Tells the version of a run that ended before the app was updated.
 */
class AppVersionHistory {
    private static final int MAX_VERSIONS = 10;

    /** The time a version started, in milliseconds since the epoch, followed by the version, and so on for each version. */
    private final JSONArray starts;

    /**
     * @param stored what {@link #toString()} gave, anything else is an empty history
     */
    AppVersionHistory(@NonNull String stored) {
        JSONArray parsed;
        try {
            parsed = new JSONArray(stored);
        } catch (JSONException e) {
            parsed = new JSONArray();
        }
        starts = parsed;
    }

    /**
     * Adds a start of the app, unless the version is the one that ran before. Only the last versions are kept.
     *
     * @param sinceMs when the app started, in milliseconds since the epoch
     * @param version the version that started
     * @return this history
     */
    @NonNull AppVersionHistory add(long sinceMs, @NonNull String version) {
        if (starts.length() == 0 || !version.equals(starts.optString(starts.length() - 1))) {
            starts.put(sinceMs).put(version);
        }
        while (starts.length() > 2 * MAX_VERSIONS) {
            starts.remove(0);
        }
        return this;
    }

    /**
     * @param timestampMs a time in milliseconds since the epoch
     * @return the version that ran then, the oldest known one for a time before it, "" when none is known
     */
    @NonNull String versionAt(long timestampMs) {
        String version = starts.optString(1);
        for (int i = 2; i < starts.length() && starts.optLong(i) <= timestampMs; i += 2) {
            version = starts.optString(i + 1);
        }
        return version;
    }

    @Override
    public @NonNull String toString() {
        return starts.toString();
    }
}
