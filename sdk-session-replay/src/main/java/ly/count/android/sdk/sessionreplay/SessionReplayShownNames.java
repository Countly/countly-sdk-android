package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * The names of what is on the screen. The name the app gives goes to the window on top, which keeps it for as long as it
 * is there: a dialog over a screen can have a name of its own. Main thread only.
 */
final class SessionReplayShownNames {
    private final WeakHashMap<View, String> names = new WeakHashMap<>();
    // the last name the app gave: how many it had given, when, to which window, and the name that one had
    private int namedCount;
    private long namedAt;
    @NonNull private WeakReference<View> namedRoot = new WeakReference<>(null);
    @Nullable private String nameBefore;

    /**
     * The names of the windows shown: for each the one the app gave it, and its activity's class.
     *
     * @param screens what the app shows
     * @param now the time, in milliseconds
     * @return the names, empty when nothing shown has one
     */
    @NonNull List<String> of(@NonNull ScreenSource screens, long now) {
        List<View> roots = screens.windowRoots();
        List<String> shown = new ArrayList<>();
        if (roots.isEmpty()) {
            addName(shown, screens.namedScreen());
            addName(shown, screens.currentViewName());
            return shown;
        }

        follow(roots.get(roots.size() - 1), screens, now);
        for (View root : roots) {
            addName(shown, names.get(root));
            Activity activity = activityOf(root);
            if (activity != null) {
                addName(shown, activity.getClass().getName());
            }
        }
        return shown;
    }

    private static void addName(@NonNull List<String> shown, @Nullable String name) {
        if (name != null && !name.isEmpty() && !shown.contains(name)) {
            shown.add(name);
        }
    }

    private void follow(@NonNull View top, @NonNull ScreenSource screens, long now) {
        View last = namedRoot.get();
        boolean isNew = screens.namedScreenCount() != namedCount;
        if (!isNew && (top == last || now - namedAt >= SessionReplayHiddenScreens.CHANGE_MS || names.containsKey(top))) {
            return;
        }

        if (isNew) {
            namedCount = screens.namedScreenCount();
            namedAt = now;
        } else if (last != null) {
            // it was named a moment before it came up: the one below it has the name it had
            if (nameBefore != null) {
                names.put(last, nameBefore);
            } else {
                names.remove(last);
            }
        }
        namedRoot = new WeakReference<>(top);
        nameBefore = names.get(top);
        if (!screens.namedScreen().isEmpty()) {
            names.put(top, screens.namedScreen());
        }
    }

    /** The activity a window belongs to; a window's own root holds only the application's context */
    @Nullable private static Activity activityOf(@NonNull View root) {
        View content = root.findViewById(android.R.id.content);
        Context context = (content != null ? content : root).getContext();
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                return (Activity) context;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }
}
