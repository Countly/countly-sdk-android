package ly.count.android.sdk.otel;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Reads the memory, CPU, storage and battery of the device as gauges. A value the device does not offer is left out.
 *
 * <p>Android does not tell an app how busy the whole CPU is, so the CPU metrics are those of the app's own process.
 */
final class DeviceMetrics implements TelemetryEngine.DeviceMetricsReader {

    private static final String BYTES = "By";
    private static final String PERCENT = "%";

    @NonNull private final Application application;
    private long lastCpuMs = -1;
    private long lastReadAtMs = 0;

    /** @param application the app */
    DeviceMetrics(@NonNull Application application) {
        this.application = application;
    }

    @Override public boolean read(@NonNull TelemetryEngine engine, boolean hasSeenScreen) {
        if (!hasSeenScreen && !AppWatcher.isAppVisible()) {
            return false;
        }
        readMemory(engine);
        readCpu(engine);
        readStorage(engine);
        readBattery(engine);
        return true;
    }

    /**
     * Records the memory of the app and of the device.
     *
     * @param engine receives the readings
     */
    private void readMemory(@NonNull TelemetryEngine engine) {
        Runtime runtime = Runtime.getRuntime();
        gauge(engine, "device.memory.heap.used", BYTES, "Memory the app's objects use", runtime.totalMemory() - runtime.freeMemory());
        gauge(engine, "device.memory.heap.total", BYTES, "Memory reserved for the app's objects", runtime.totalMemory());
        gauge(engine, "device.memory.heap.limit", BYTES, "The most memory the app's objects can use", runtime.maxMemory());
        ActivityManager activityManager = (ActivityManager) application.getSystemService(Context.ACTIVITY_SERVICE);
        if (activityManager != null) {
            ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            activityManager.getMemoryInfo(memory);
            gauge(engine, "device.memory.total", BYTES, "Memory of the device", memory.totalMem);
            gauge(engine, "device.memory.available", BYTES, "Memory of the device that is free to use", memory.availMem);
        }
    }

    /**
     * Records the CPU time of the app, and its share since the last reading.
     *
     * @param engine receives the readings
     */
    private void readCpu(@NonNull TelemetryEngine engine) {
        int processors = Math.max(1, Runtime.getRuntime().availableProcessors());
        long cpuMs = Process.getElapsedCpuTime();
        long nowMs = SystemClock.elapsedRealtime();
        gauge(engine, "device.cpu.logical_count", "{cpu}", "Processors the app can use", processors);
        gauge(engine, "device.cpu.process_time", "ms", "CPU time the app used since its process started", cpuMs);
        if (lastCpuMs >= 0 && nowMs > lastReadAtMs) {
            double share = 100.0 * (cpuMs - lastCpuMs) / ((nowMs - lastReadAtMs) * (double) processors);
            gauge(engine, "device.cpu.usage", PERCENT, "Share of all processors the app used since the last reading", Math.min(100, share));
        }
        lastCpuMs = cpuMs;
        lastReadAtMs = nowMs;
    }

    /**
     * Records the size and use of the data partition.
     *
     * @param engine receives the readings
     */
    private void readStorage(@NonNull TelemetryEngine engine) {
        try {
            StatFs storage = new StatFs(Environment.getDataDirectory().getPath());
            gauge(engine, "device.storage.quota", BYTES, "Storage of the data partition", storage.getTotalBytes());
            gauge(engine, "device.storage.used", BYTES, "Used storage of the data partition", storage.getTotalBytes() - storage.getAvailableBytes());
        } catch (IllegalArgumentException e) {
            OtelLog.d("[DeviceMetrics] readStorage, the data partition cannot be read: " + e);
        }
    }

    /**
     * Records the charge of the battery and whether it charges.
     *
     * @param engine receives the readings
     */
    private void readBattery(@NonNull TelemetryEngine engine) {
        BatteryManager battery = (BatteryManager) application.getSystemService(Context.BATTERY_SERVICE);
        if (battery == null) {
            return;
        }
        int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        // a device without a battery gauge answers with the lowest integer, or with 0 before Android 9
        if (level > 0 && level <= 100) {
            gauge(engine, "device.battery.level", PERCENT, "Charge of the battery", level);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            gauge(engine, "device.battery.charging", "1", "1 while the battery charges, else 0", battery.isCharging() ? 1 : 0);
        }
    }

    /**
     * Records one reading.
     *
     * @param engine receives it
     * @param name the metric's name
     * @param unit its unit
     * @param description what it measures
     * @param value the reading
     */
    private static void gauge(@NonNull TelemetryEngine engine, @NonNull String name, @Nullable String unit, @NonNull String description, double value) {
        engine.recordMetric(name, value, new MetricOptions().setUnit(unit).setDescription(description));
    }
}
