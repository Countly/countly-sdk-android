package ly.count.android.sdk.sessionreplay;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The color behind the content of a view that paints its background in a way that can not be read, such as a tab of a
 * tab bar that draws it in its own code. A small copy of the window is taken off the main thread, the color along the
 * inner edges of each such view is kept when the edges agree on one, and the copy is dropped. Only a view that holds
 * other views is asked about, as one that holds none can lie over content it does not hide. Main thread only, besides
 * the reading of the copy.
 */
final class SessionReplaySampledPaint {
    /** The copy is this many times smaller than the window on each side */
    private static final int COPY_DIVISOR = 4;
    private static final int MAX_VIEWS = 64;
    private static final float MIN_SIDE_DP = 24f;
    /** A window is copied at most this often, and this often while it shows a view not asked about yet */
    private static final long PAUSE_MS = 1000;
    private static final long PAUSE_FOR_NEW_MS = 250;
    /** Colors closer than this in each channel are the same color */
    private static final int SAME_COLOR = 10;
    private static final int POINTS = 10;
    private static final int POINTS_TO_AGREE = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<View, Integer> colors = new WeakHashMap<>();
    private final Set<View> asked = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private final List<Asked> views = new ArrayList<>();
    private final int[] location = new int[2];
    @Nullable private View window;
    private boolean hasNew;
    private boolean copying;
    private long copiedAt;

    /** A view asked about in one read of the screen, with where it is in its window */
    private static final class Asked {
        final WeakReference<View> view;
        final Rect area;
        @Nullable Integer color;

        Asked(@NonNull View view, @NonNull Rect area) {
            this.view = new WeakReference<>(view);
            this.area = area;
        }
    }

    /** Starts a read of the screen */
    void begin() {
        views.clear();
        window = null;
        hasNew = false;
    }

    /** Names the window whose views are read next; only the first window of a read is copied */
    void enter(@NonNull View root) {
        if (window == null) {
            window = root;
        }
    }

    /**
     * Gives a view the color read for it before, and asks about it in the next copy.
     *
     * @param view the view
     * @param root the root of its window
     * @param paint what its background was read to paint, which gets the color when it has none
     * @param density the pixels of a dp
     */
    void consider(@NonNull View view, @NonNull View root, @NonNull SessionReplayPaint paint, float density) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || root != window || paint.hasColor || paint.hasBorder || !isAskable(view, density)) {
            return;
        }
        Integer color = colors.get(view);
        if (color != null) {
            paint.hasColor = true;
            paint.color = color;
        } else if (!asked.contains(view)) {
            hasNew = true;
        }
        if (views.size() < MAX_VIEWS) {
            view.getLocationInWindow(location);
            views.add(new Asked(view, new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight())));
        }
    }

    /** Whether a view is one to ask about: one that holds views, paints a background that can not be read, and is large and opaque */
    private static boolean isAskable(@NonNull View view, float density) {
        if (view.getBackground() == null || view.getBackground() instanceof ColorDrawable || !(view instanceof ViewGroup) || ((ViewGroup) view).getChildCount() == 0) {
            return false;
        }
        float minSide = MIN_SIDE_DP * density;
        return view.getWidth() >= minSide && view.getHeight() >= minSide && view.getAlpha() >= 0.999f;
    }

    /**
     * Ends a read of the screen, and copies the window when a view is new or the screen changed.
     *
     * @param changed whether the read found the screen changed
     */
    void end(boolean changed) {
        View root = window;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || root == null || views.isEmpty() || copying) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (!(hasNew && now - copiedAt >= PAUSE_FOR_NEW_MS) && !(changed && now - copiedAt >= PAUSE_MS)) {
            return;
        }
        copiedAt = now;
        try {
            copy(root, new ArrayList<>(views));
        } catch (RuntimeException e) {
            copying = false;
        }
    }

    /** Asks for a small copy of the window, whose colors the copy thread reads for the views asked about */
    @RequiresApi(Build.VERSION_CODES.O) private void copy(@NonNull View root, @NonNull final List<Asked> askedNow) {
        // the root of a window does not name its activity, a view inside it does
        View inside = askedNow.get(0).view.get();
        Window activityWindow = inside != null ? SessionReplayBackdrop.windowOf(inside, root) : null;
        int width = root.getWidth() / COPY_DIVISOR;
        int height = root.getHeight() / COPY_DIVISOR;
        if (activityWindow == null || width <= 0 || height <= 0 || SessionReplayViewKinds.isSecureWindow(root)) {
            return;
        }
        final Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        copying = true;
        PixelCopy.request(activityWindow, new Rect(0, 0, root.getWidth(), root.getHeight()), bitmap, new PixelCopy.OnPixelCopyFinishedListener() {
            @Override public void onPixelCopyFinished(int result) {
                if (result == PixelCopy.SUCCESS) {
                    for (Asked one : askedNow) {
                        one.color = colorOf(bitmap, one.area);
                    }
                }
                bitmap.recycle();
                main.post(new Runnable() {
                    @Override public void run() {
                        keep(askedNow);
                    }
                });
            }
        }, SessionReplayCopyThread.handler());
    }

    /** Keeps what a copy said. A view the copy found no color for keeps the one it had. */
    private void keep(@NonNull List<Asked> askedNow) {
        copying = false;
        for (Asked one : askedNow) {
            View view = one.view.get();
            if (view == null) {
                continue;
            }
            asked.add(view);
            Integer before = colors.get(view);
            if (one.color != null && (before == null || !isSame(before, one.color))) {
                colors.put(view, one.color);
            }
        }
    }

    /** The color the inner edges of an area of the copy agree on, or null when they do not */
    @Nullable private static Integer colorOf(@NonNull Bitmap bitmap, @NonNull Rect area) {
        int left = area.left / COPY_DIVISOR;
        int top = area.top / COPY_DIVISOR;
        int right = area.right / COPY_DIVISOR - 1;
        int bottom = area.bottom / COPY_DIVISOR - 1;
        if (left < 0 || top < 0 || right >= bitmap.getWidth() || bottom >= bitmap.getHeight() || right - left < 5 || bottom - top < 5) {
            // a view partly outside its window is not asked about
            return null;
        }
        int inset = 1;
        int width = right - left;
        int height = bottom - top;
        int[] colors = new int[POINTS];
        int count = 0;
        for (int quarter = 1; quarter <= 3; quarter++) {
            colors[count++] = bitmap.getPixel(left + inset, top + height * quarter / 4);
            colors[count++] = bitmap.getPixel(right - inset, top + height * quarter / 4);
        }
        colors[count++] = bitmap.getPixel(left + width / 4, top + inset);
        colors[count++] = bitmap.getPixel(left + width * 3 / 4, top + inset);
        colors[count++] = bitmap.getPixel(left + width / 4, bottom - inset);
        colors[count] = bitmap.getPixel(left + width * 3 / 4, bottom - inset);

        for (int candidate : colors) {
            int agree = 0;
            for (int other : colors) {
                if (isSame(candidate, other)) {
                    agree++;
                }
            }
            if (agree >= POINTS_TO_AGREE) {
                return candidate | 0xFF000000;
            }
        }
        return null;
    }

    /** Whether two colors are close enough in each channel to be the same color */
    private static boolean isSame(int first, int second) {
        return Math.abs(((first >> 16) & 0xFF) - ((second >> 16) & 0xFF)) <= SAME_COLOR && Math.abs(((first >> 8) & 0xFF) - ((second >> 8) & 0xFF)) <= SAME_COLOR
            && Math.abs((first & 0xFF) - (second & 0xFF)) <= SAME_COLOR;
    }
}
