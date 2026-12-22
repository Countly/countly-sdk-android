package ly.count.android.sdk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Stands in for the install referrer provider of a Meta app: answers content://<authority>/<facebook app id>
 * with the columns Meta documents. Each authority answers what the test put in {@link #answers}.
 */
public class FakeMetaReferrerProvider extends ContentProvider {
    static final String AUTHORITY_A = "ly.count.android.sdk.test.metareferrer.a";
    static final String AUTHORITY_B = "ly.count.android.sdk.test.metareferrer.b";

    //authority -> {install_referrer, is_ct, actual_timestamp}; null row values are null columns, an empty row is no row
    static final Map<String, Object[]> answers = new HashMap<>();
    //authority -> the last path asked for
    static final Map<String, String> asked = new HashMap<>();
    static volatile long delayMs = 0;
    //when set, no authority answers before the test opens it
    static volatile CountDownLatch gate = null;
    //authority -> how long that authority alone takes to answer, on top of delayMs
    static final Map<String, Long> delays = new HashMap<>();

    /**
     * Forgets the answers, the delays and what was asked
     */
    static synchronized void reset() {
        answers.clear();
        asked.clear();
        delays.clear();
        delayMs = 0;
        gate = null;
    }

    @Override public boolean onCreate() {
        return true;
    }

    /**
     * Answers with the row the test set for the authority, after its delay and once the gate is open
     */
    @Nullable @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection, @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        String authority = uri.getAuthority();
        Long ownDelay = delays.get(authority);
        long delay = delayMs + (ownDelay == null ? 0 : ownDelay);
        CountDownLatch opened = gate;
        try {
            if (delay > 0) {
                Thread.sleep(delay);
            }
            if (opened != null) {
                opened.await(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        List<String> segments = uri.getPathSegments();
        asked.put(authority, segments.isEmpty() ? null : segments.get(0));
        Object[] row = answers.get(authority);
        if (row == null) {
            return null;
        }
        MatrixCursor cursor = new MatrixCursor(new String[] { "install_referrer", "is_ct", "actual_timestamp" });
        if (row.length > 0) {
            cursor.addRow(row);
        }
        return cursor;
    }

    @Nullable @Override public String getType(@NonNull Uri uri) {
        return null;
    }

    @Nullable @Override public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        return null;
    }

    @Override public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }

    @Override public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }
}
