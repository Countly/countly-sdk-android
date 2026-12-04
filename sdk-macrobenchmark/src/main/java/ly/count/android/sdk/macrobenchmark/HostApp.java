package ly.count.android.sdk.macrobenchmark;

import android.content.Intent;
import android.os.ParcelFileDescriptor;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * The benchmark host flavor a run measures, picked by the instrumentation argument {@code target}: {@code withSdk}
 * (the default) or {@code withoutSdk}.
 */
final class HostApp {

    private static final String PACKAGE = "ly.count.android.benchmarkhost";
    private static final String CLASSES = "ly.count.android.benchmarkhost.";

    private HostApp() {
    }

    /**
     * The package of the flavor this run measures.
     *
     * @return package name
     */
    static String packageName() {
        String target = InstrumentationRegistry.getArguments().getString("target", "withSdk");
        return "withoutSdk".equals(target) ? PACKAGE + ".nosdk" : PACKAGE;
    }

    /**
     * Clears the flavor's app data, so a cold start begins from empty storage whatever ran before it.
     */
    static void clearData() {
        ParcelFileDescriptor output = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand("pm clear " + packageName());
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(output)) {
            byte[] buffer = new byte[256];
            // reading to the end waits for the command to finish
            int read;
            do {
                read = in.read(buffer);
            } while (read != -1);
        } catch (IOException e) {
            throw new IllegalStateException("could not clear the data of " + packageName(), e);
        }
    }

    /**
     * An intent for one of the host's screens.
     *
     * @param activity simple name of the activity class
     * @return intent
     */
    static Intent screen(String activity) {
        return new Intent().setClassName(packageName(), CLASSES + activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
