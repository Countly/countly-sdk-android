package ly.count.android.sdk.sessionreplay;

import android.view.View;
import androidx.annotation.NonNull;
import java.util.List;

/** What the app shows now, as the recorder reads it */
interface ScreenSource {
    /**
     * The root views of the app's windows that are shown now.
     *
     * @return the roots, lowest first
     */
    @NonNull List<View> windowRoots();

    /**
     * The name of the view the user is on.
     *
     * @return the name the app gave it, else the name of the activity shown, else an empty string
     */
    @NonNull String currentViewName();
}
