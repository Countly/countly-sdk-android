package ly.count.android.sdk.internal;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;

/** A file that is sent as a field of a form */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class RequestFile {
    /** The name of the field */
    @NonNull public final String field;
    /** The name of the file */
    @NonNull public final String name;
    /** What the file is, such as "application/gzip" */
    @NonNull public final String contentType;
    /** What is in the file */
    @NonNull public final byte[] content;

    /**
     * A file to send.
     *
     * @param field the name of the field
     * @param name the name of the file
     * @param contentType what the file is, such as "application/gzip"
     * @param content what is in the file, which is not to be changed while it is sent
     */
    @SuppressWarnings("PMD.ArrayIsStoredDirectly") // files can be megabytes, so they are kept, not copied
    public RequestFile(@NonNull String field, @NonNull String name, @NonNull String contentType, @NonNull byte[] content) {
        this.field = field;
        this.name = name;
        this.contentType = contentType;
        this.content = content;
    }
}
