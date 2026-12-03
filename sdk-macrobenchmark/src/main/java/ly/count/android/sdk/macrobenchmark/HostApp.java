package ly.count.android.sdk.macrobenchmark;

import android.content.Intent;
import androidx.test.platform.app.InstrumentationRegistry;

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
     * An intent for one of the host's screens.
     *
     * @param activity simple name of the activity class
     * @return intent
     */
    static Intent screen(String activity) {
        return new Intent().setClassName(packageName(), CLASSES + activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
