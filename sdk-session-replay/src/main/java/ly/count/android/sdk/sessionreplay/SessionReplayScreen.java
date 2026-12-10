package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;
import androidx.annotation.NonNull;
import org.json.JSONException;
import org.json.JSONObject;

/** The size of the screen, read without a window, as recording has the application context */
final class SessionReplayScreen {
    /** Holds only static methods */
    private SessionReplayScreen() {
    }

    /** The size of the screen in pixels */
    @SuppressWarnings("deprecation")
    @NonNull static Point sizePx(@NonNull Context context) {
        Point size = new Point();
        // through the display: from Android 11 the window manager wants a visual context, and recording has the application
        DisplayManager displays = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display display = displays != null ? displays.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (display == null) {
            size.set(context.getResources().getDisplayMetrics().widthPixels, context.getResources().getDisplayMetrics().heightPixels);
            return size;
        }
        display.getRealSize(size);
        return size;
    }

    /** The screen as a recording describes it: its size in density independent pixels and its density */
    @NonNull static JSONObject describe(@NonNull Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        Point size = sizePx(context);
        JSONObject screen = new JSONObject();
        try {
            screen.put("w", Math.round(size.x / density));
            screen.put("h", Math.round(size.y / density));
            screen.put("dpr", density);
        } catch (JSONException e) {
            // a density that is not a number leaves the size out
            return new JSONObject();
        }
        return screen;
    }
}
