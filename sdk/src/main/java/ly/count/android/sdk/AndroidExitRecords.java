package ly.count.android.sdk;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The records Android keeps since Android 11 of why it ended a process. Reading them is a call to another process and can
 * take a second, so never on the main thread.
 */
@RequiresApi(Build.VERSION_CODES.R)
class AndroidExitRecords implements ExitRecordProvider {
    private static final int MAX_TRACE_LENGTH = 1_000_000;

    private final Context context;
    private final ModuleLog L;

    AndroidExitRecords(@NonNull Context context, @NonNull ModuleLog log) {
        this.context = context;
        L = log;
    }

    @Override
    public @NonNull List<ExitRecord> getRecordsAfter(@NonNull ExitRecord.Reason reason, long timestampMs, int limit) {
        List<ExitRecord> records = new ArrayList<>();
        if (reason == ExitRecord.Reason.LOW_MEMORY_KILL && !ActivityManager.isLowMemoryKillReportSupported()) {
            L.i("[AndroidExitRecords] getRecordsAfter, this device does not record low memory kills");
            return records;
        }
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) {
            return records;
        }
        String process = Application.getProcessName();
        List<ApplicationExitInfo> exits = new ArrayList<>();
        //Android returns the newest record first
        for (ApplicationExitInfo exit : manager.getHistoricalProcessExitReasons(null, 0, 0)) {
            if (exit.getTimestamp() <= timestampMs) {
                break;
            }
            if (isFor(reason, exit.getReason(), exit.getImportance()) && process.equals(exit.getProcessName())) {
                exits.add(exit);
            }
        }

        long appUpdatedAtMs = appUpdatedAtMs();
        for (ApplicationExitInfo exit : oldestFirst(exits, limit)) {
            String description = exit.getDescription();
            records.add(new ExitRecord(exit.getTimestamp(), !wasVisible(exit.getImportance()), exit.getTimestamp() < appUpdatedAtMs, description == null ? "" : description, readTrace(exit)));
        }
        return records;
    }

    /**
     * @param newestFirst records in the order of Android
     * @param limit the most records to return
     * @return the oldest ones of them, the oldest first
     */
    static @NonNull <T> List<T> oldestFirst(@NonNull List<T> newestFirst, int limit) {
        List<T> oldest = new ArrayList<>(newestFirst.subList(Math.max(0, newestFirst.size() - limit), newestFirst.size()));
        Collections.reverse(oldest);
        return oldest;
    }

    private long appUpdatedAtMs() {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /**
     * Whether a record of Android is one to report for the reason. Android ends apps in the background to free memory all the
     * time and the user does not notice, so a low memory kill counts only when the user saw the app.
     *
     * @param reason the reason to report
     * @param exitReason the reason in the record of Android
     * @param importance the importance of the process in the record of Android
     * @return true when the record is one to report
     */
    static boolean isFor(@NonNull ExitRecord.Reason reason, int exitReason, int importance) {
        if (reason == ExitRecord.Reason.ANR) {
            return exitReason == ApplicationExitInfo.REASON_ANR;
        }
        return exitReason == ApplicationExitInfo.REASON_LOW_MEMORY && wasVisible(importance);
    }

    private static boolean wasVisible(int importance) {
        return importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND || importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
    }

    private @NonNull String readTrace(@NonNull ApplicationExitInfo exit) {
        StringBuilder text = new StringBuilder();
        try (InputStream trace = exit.getTraceInputStream();
             Reader reader = trace == null ? new StringReader("") : new InputStreamReader(trace, StandardCharsets.UTF_8)) {
            char[] buffer = new char[8192];
            int read = reader.read(buffer);
            while (read != -1 && text.length() < MAX_TRACE_LENGTH) {
                text.append(buffer, 0, read);
                read = reader.read(buffer);
            }
        } catch (IOException e) {
            L.w("[AndroidExitRecords] readTrace, could not read the whole trace, [" + e + "]");
        }
        return text.toString();
    }
}
