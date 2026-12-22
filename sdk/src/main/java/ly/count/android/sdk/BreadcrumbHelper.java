package ly.count.android.sdk;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

public class BreadcrumbHelper {

    private final @NonNull LinkedList<String> logs = new LinkedList<>();

    private final @NonNull ModuleLog L;

    protected BreadcrumbHelper(int maxBreadcrumbs, @NonNull ModuleLog L) {
        assert maxBreadcrumbs > 0;
        assert L != null;

        this.L = L;
    }

    protected void addBreadcrumb(@NonNull String breadcrumb, int valueSize, int maxBreadcrumbs) {
        assert breadcrumb != null;
        assert !breadcrumb.isEmpty();
        assert valueSize > 0;

        if (breadcrumb == null || breadcrumb.isEmpty()) {
            L.e("[BreadcrumbHelper] addBreadcrumb, Can't add a null or empty crash breadcrumb");
            return;
        }

        String truncatedBreadcrumb = UtilsInternalLimits.truncateValueSize(breadcrumb, valueSize, L, "[BreadcrumbHelper] addBreadcrumb");

        synchronized (logs) {
            //more than one when the server lowered the limit
            while (logs.size() >= maxBreadcrumbs && !logs.isEmpty()) {
                L.d("[BreadcrumbHelper] addBreadcrumb, Breadcrumb amount limit exceeded, deleting the oldest one");
                logs.removeFirst();
            }
            logs.add(truncatedBreadcrumb);
        }
    }

    /**
     * @return a copy of the breadcrumbs, as a crash is reported while other threads may add more
     */
    protected @NonNull List<String> getBreadcrumbs() {
        synchronized (logs) {
            return new ArrayList<>(logs);
        }
    }

    protected void clearBreadcrumbs() {
        synchronized (logs) {
            logs.clear();
        }
    }
}
