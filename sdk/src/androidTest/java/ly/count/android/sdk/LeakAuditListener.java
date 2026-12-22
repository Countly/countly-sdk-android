package ly.count.android.sdk;

import android.app.Application;
import android.os.Bundle;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import leakcanary.AppWatcher;
import leakcanary.LeakAssertions;
import leakcanary.NoLeakAssertionFailedError;
import org.junit.runner.Description;
import org.junit.runner.Result;
import org.junit.runner.notification.RunListener;
import shark.ApplicationLeak;
import shark.LeakTrace;

/**
 * Opt-in audit that runs LeakCanary after every test of the suite and records each leak it finds: activities, views,
 * fragments and services that should have been collected but are still reachable. The instrumentation artifact does
 * not install LeakCanary's watchers on its own, so only a run with this listener watches anything.
 * <p>
 * Records go, one tab separated line each (test, leak signature, short description, leak trace path), to
 * {@value #FILE_NAME} in the additional test output directory, which the Gradle connected test task pulls to
 * sdk/build/outputs/connected_android_test_additional_output. Enable it with
 * {@code -Pandroid.testInstrumentationRunnerArguments.listener=ly.count.android.sdk.LeakAuditListener} and check the
 * records with .github/scripts/leak_audit.py.
 */
public class LeakAuditListener extends RunListener {
    static final String FILE_NAME = "leaks.tsv";
    private static final String TAG = "CountlyLeakAudit";

    private BufferedWriter out;

    @Override
    public void testRunStarted(Description description) {
        open(outputFile());
        write("# started");
        Application application = (Application) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (!AppWatcher.INSTANCE.isInstalled()) {
                AppWatcher.INSTANCE.manualInstall(application);
            }
        });
    }

    @Override
    public void testFinished(Description description) {
        String test = description.getClassName() + "#" + description.getMethodName();
        try {
            LeakAssertions.INSTANCE.assertNoLeaks(test);
        } catch (NoLeakAssertionFailedError error) {
            for (ApplicationLeak leak : error.getHeapAnalysis().getApplicationLeaks()) {
                LeakTrace trace = leak.getLeakTraces().isEmpty() ? null : leak.getLeakTraces().get(0);
                String path = trace == null ? "" : trace.toSimplePathString().replace('\n', ' ').replace('\t', ' ');
                write(test + "\t" + leak.getSignature() + "\t" + leak.getShortDescription().replace('\t', ' ') + "\t" + path);
            }
        } catch (Throwable e) {
            // anything else thrown here would make JUnit drop this listener and leave the rest of the suite unchecked
            Log.w(TAG, "leak check failed after " + test, e);
            write(test + "\terror\t" + e.getClass().getSimpleName() + "\t" + String.valueOf(e.getMessage()).replace('\n', ' '));
        } finally {
            deleteHeapDumps();
        }
    }

    /**
     * Deletes the heap dumps LeakCanary leaves in the test app's files directory. Each is as large as the heap, and
     * a few dozen fill an emulator's disk, after which every later check fails.
     */
    private static void deleteHeapDumps() {
        File[] dumps = InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir().listFiles((dir, name) -> name.endsWith(".hprof"));
        if (dumps == null) {
            return;
        }
        for (File dump : dumps) {
            if (!dump.delete()) {
                Log.w(TAG, "could not delete " + dump);
            }
        }
    }

    @Override
    public void testRunFinished(Result result) {
        write("# finished\ttests=" + result.getRunCount());
        if (out != null) {
            try {
                out.close();
            } catch (IOException e) {
                Log.w(TAG, "could not close the record file", e);
            }
            out = null;
        }
    }

    /**
     * The record file inside the additional test output directory, or null when the runner was not given one, in which
     * case records only go to logcat.
     *
     * @return the file, or null
     */
    @Nullable
    private static File outputFile() {
        Bundle arguments = InstrumentationRegistry.getArguments();
        String directory = arguments.getString("additionalTestOutputDir");
        if (directory == null) {
            return null;
        }
        return new File(directory, FILE_NAME);
    }

    /**
     * Opens the record file for appending.
     *
     * @param outputFile the file, or null to only log
     */
    private void open(@Nullable File outputFile) {
        if (outputFile == null) {
            Log.w(TAG, "no additionalTestOutputDir argument, leaks are only logged");
            return;
        }
        try {
            File parent = outputFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                Log.w(TAG, "could not create " + parent);
            }
            out = new BufferedWriter(new FileWriter(outputFile, true));
        } catch (IOException e) {
            Log.w(TAG, "could not open " + outputFile, e);
        }
    }

    /**
     * Logs the line and appends it to the record file, flushing each line so a crash of the instrumentation process
     * keeps everything recorded before it.
     *
     * @param line the record
     */
    private void write(@NonNull String line) {
        Log.w(TAG, line);
        if (out == null) {
            return;
        }
        try {
            out.write(line);
            out.newLine();
            out.flush();
        } catch (IOException e) {
            Log.w(TAG, "could not write a record", e);
        }
    }
}
