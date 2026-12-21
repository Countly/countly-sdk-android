package ly.count.android.sdk.sessionreplay.compose.internal;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;

/**
 * Registers the Compose reader with Session Replay when the app starts, so that adding this library is all an app does.
 * It holds no data. Public only because the system creates it from the manifest.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class SessionReplayComposeInitializer extends ContentProvider {
    @Override public boolean onCreate() {
        ContentReaders.register(new ComposeContentReader());
        return true;
    }

    @Nullable @Override public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection, @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        return null;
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
