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

    /**
     * The name the app gave the screen last, also when it is not recorded as a view. It stays on the device: screens are
     * hidden by it.
     *
     * @return the name, or an empty string when none was given
     */
    @NonNull String namedScreen();

    /**
     * How many names the app has given its screens, to tell when one is given again.
     *
     * @return the count
     */
    int namedScreenCount();
}
