package ly.count.android.sdknative;

import android.content.Context;
import android.util.Log;
import java.io.File;

public class CountlyNative {
    private static final String TAG = "Countly";
    private static String countlyNativeCrashFolderPath;

    static boolean loadBreakpadSuccess;

    static {
        try {
            System.loadLibrary("countly_native");
            loadBreakpadSuccess = true;
            Log.d(TAG, "countly_native library loaded.");
        } catch (Throwable t) {
            // System.loadLibrary signals a missing or unloadable library with UnsatisfiedLinkError,
            // which is an Error and not an Exception. Catching only Exception let it escape the static
            // initializer, so an app that stripped this ABI, or that ended up with a libc++_shared.so
            // from a different NDK, crashed on the first touch of this class instead of falling back
            // to loadBreakpadSuccess being false.
            loadBreakpadSuccess = false;
            Log.e(TAG, "fail to load countly_native library, native crash reporting is unavailable: " + t.getMessage());
        }
    }

    /**
     * init breakpad
     *
     * @return true: init success  false: init fail
     */
    public static boolean initNative(Context cxt) {
        // String basePath = Environment.getExternalStorageDirectory().getAbsolutePath();
        String basePath = cxt.getCacheDir().getAbsolutePath();
        String countlyFolderName = "Countly";
        String countlyNativeCrashFolderName = "CrashDumps";
        countlyNativeCrashFolderPath = basePath + File.separator + countlyFolderName + File.separator + countlyNativeCrashFolderName;

        File folder = new File(countlyNativeCrashFolderPath);
        if (!folder.exists() && !folder.mkdirs()) {
            Log.w(TAG, "The folder for native crash dumps could not be created.");
        }
        if (loadBreakpadSuccess) {
            return init(countlyNativeCrashFolderPath) > 0;
        }
        return false;
    }

    public static void crash() {
        testCrash();
    }

    public static native String getBreakpadVersion();

    public static native String getBreakpadChecksum();

    private static native int init(String dumpFileDir);

    private static native int testCrash();
}
