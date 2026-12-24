package ly.count.android.sdk.sessionreplay.internal;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The readers Countly's libraries register for views drawn by other UI toolkits, such as the Jetpack Compose library
 * when the app starts. Public only for Countly's own libraries.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class ContentReaders {
    private static final CopyOnWriteArrayList<ContentReader> readers = new CopyOnWriteArrayList<>();
    private static final Map<Class<?>, ContentReader> readerOfClass = new ConcurrentHashMap<>();
    private static final ContentReader NONE = new ContentReader() {
        @Override public boolean reads(@NonNull Class<? extends View> viewClass) {
            return false;
        }

        @Override public void read(@NonNull View view, @NonNull ContentScene scene) {
        }

        @Override public boolean hidesAt(@NonNull View view, float x, float y) {
            return false;
        }
    };

    /** Holds only static methods */
    private ContentReaders() {
    }

    /**
     * Adds a reader. Views of a class it reads are read by it from the next read of the screen on.
     *
     * @param reader the reader
     */
    public static void register(@NonNull ContentReader reader) {
        if (readers.addIfAbsent(reader)) {
            readerOfClass.clear();
        }
    }

    /**
     * The reader of a class of views.
     *
     * @param viewClass the class of a view
     * @return the first registered reader that reads it, or null
     */
    @Nullable public static ContentReader readerFor(@NonNull Class<? extends View> viewClass) {
        ContentReader known = readerOfClass.get(viewClass);
        if (known == null) {
            known = NONE;
            for (ContentReader reader : readers) {
                if (reader.reads(viewClass)) {
                    known = reader;
                    break;
                }
            }
            readerOfClass.put(viewClass, known);
        }
        return known == NONE ? null : known;
    }
}
