package ly.count.android.sdk.sessionreplay;

import android.os.Handler;
import android.os.HandlerThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** The one thread small copies of the screen are read on, so that the main thread never waits for one */
final class SessionReplayCopyThread {
    @Nullable private static Handler handler;

    /** Holds only static methods */
    private SessionReplayCopyThread() {
    }

    /** The handler of the thread, which starts at the first copy */
    @NonNull static synchronized Handler handler() {
        if (handler == null) {
            HandlerThread thread = new HandlerThread("CountlySessionReplayCopy");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        return handler;
    }
}
