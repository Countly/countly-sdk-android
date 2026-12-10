package ly.count.android.sdk.sessionreplay;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

/**
 * The color most of a view another toolkit draws is filled with, which is what it paints behind its content. Such a view
 * does not say what it paints, so a small copy of where it is in its window is taken off the main thread, the color
 * most of it has is kept, and the copy is dropped. Nothing is read from a window the app keeps out of screenshots.
 */
final class SessionReplayBackdrop {
    /** The copy is this small, so that no text or picture can be told from it */
    private static final int COPY_WIDTH = 32;
    private static final int COPY_HEIGHT = 64;
    /** A view is copied at most this often */
    private static final long PAUSE_MS = 1000;
    /** The share of the copy one color must fill to count as what is behind the content */
    private static final float MIN_SHARE = 0.25f;
    /** Colors closer than this in each channel are the same color, so that a color that wavers is not sent again */
    private static final int SAME_COLOR = 8;
    private static final int BUCKET_BITS = 4;

    @Nullable private static Handler worker;

    /** The color read last, and whether one was read at all */
    volatile int color;
    volatile boolean hasColor;
    /** Whether the first copy was answered, or no copy can be taken at all */
    volatile boolean answered;

    private long copiedAt;
    private volatile boolean copying;
    private final int[] location = new int[2];

    /** Whether the color is dark, so that what is drawn on it is drawn light */
    boolean isDark() {
        int value = color;
        return hasColor && (0.299f * ((value >> 16) & 0xFF) + 0.587f * ((value >> 8) & 0xFF) + 0.114f * (value & 0xFF)) < 128;
    }

    /**
     * Asks for the color behind a view again when the view may have changed and the last copy is not too new.
     *
     * @param view the view
     * @param changed whether the view's window drew since the read before
     * @return true when no copy was asked for although the view changed, so that it is to be asked again
     */
    boolean refresh(@NonNull View view, boolean changed) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            answered = true;
            return false;
        }
        if (!changed) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if (copying || now - copiedAt < PAUSE_MS) {
            return true;
        }
        try {
            copy(view);
        } catch (RuntimeException e) {
            copying = false;
        }
        if (!copying) {
            answered = true;
        }
        copiedAt = now;
        return false;
    }

    @RequiresApi(Build.VERSION_CODES.O) private void copy(@NonNull View view) {
        View root = view.getRootView();
        ViewGroup.LayoutParams params = root.getLayoutParams();
        if (!view.isAttachedToWindow() || view.getWidth() <= 0 || view.getHeight() <= 0 || !(params instanceof WindowManager.LayoutParams)
            || (((WindowManager.LayoutParams) params).flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            return;
        }
        view.getLocationInWindow(location);
        Rect area = new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight());
        if (!area.intersect(0, 0, root.getWidth(), root.getHeight())) {
            return;
        }

        final Bitmap bitmap = Bitmap.createBitmap(COPY_WIDTH, COPY_HEIGHT, Bitmap.Config.ARGB_8888);
        PixelCopy.OnPixelCopyFinishedListener done = new PixelCopy.OnPixelCopyFinishedListener() {
            @Override public void onPixelCopyFinished(int result) {
                if (result == PixelCopy.SUCCESS) {
                    keep(bitmap);
                }
                bitmap.recycle();
                answered = true;
                copying = false;
            }
        };
        Window window = windowOf(view, root);
        if (window == null) {
            bitmap.recycle();
            return;
        }
        copying = true;
        PixelCopy.request(window, area, bitmap, done, worker());
    }

    /** The window of a view when it is the window of its activity; a dialog or a popup has no window that can be asked for */
    @Nullable private static Window windowOf(@NonNull View view, @NonNull View root) {
        Context context = view.getContext();
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                Window window = ((Activity) context).getWindow();
                return window != null && window.peekDecorView() == root ? window : null;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /** Keeps the color most of the copy has, when one color fills enough of it */
    private void keep(@NonNull Bitmap bitmap) {
        int[] pixels = new int[COPY_WIDTH * COPY_HEIGHT];
        bitmap.getPixels(pixels, 0, COPY_WIDTH, 0, 0, COPY_WIDTH, COPY_HEIGHT);
        int shift = 8 - BUCKET_BITS;
        int[] counts = new int[1 << (3 * BUCKET_BITS)];
        int best = 0;
        for (int pixel : pixels) {
            int bucket = bucketOf(pixel, shift);
            if (++counts[bucket] > counts[best]) {
                best = bucket;
            }
        }
        if (counts[best] < pixels.length * MIN_SHARE) {
            hasColor = false;
            return;
        }
        long red = 0;
        long green = 0;
        long blue = 0;
        for (int pixel : pixels) {
            if (bucketOf(pixel, shift) == best) {
                red += (pixel >> 16) & 0xFF;
                green += (pixel >> 8) & 0xFF;
                blue += pixel & 0xFF;
            }
        }
        int count = counts[best];
        int found = 0xFF000000 | ((int) (red / count) << 16) | ((int) (green / count) << 8) | (int) (blue / count);
        if (!hasColor || !isSame(found, color)) {
            color = found;
            hasColor = true;
        }
    }

    private static int bucketOf(int pixel, int shift) {
        return ((((pixel >> 16) & 0xFF) >> shift) << (2 * BUCKET_BITS)) | ((((pixel >> 8) & 0xFF) >> shift) << BUCKET_BITS) | ((pixel & 0xFF) >> shift);
    }

    private static boolean isSame(int first, int second) {
        return Math.abs(((first >> 16) & 0xFF) - ((second >> 16) & 0xFF)) <= SAME_COLOR && Math.abs(((first >> 8) & 0xFF) - ((second >> 8) & 0xFF)) <= SAME_COLOR
            && Math.abs((first & 0xFF) - (second & 0xFF)) <= SAME_COLOR;
    }

    @NonNull private static synchronized Handler worker() {
        if (worker == null) {
            HandlerThread thread = new HandlerThread("CountlySessionReplayBackdrop");
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        return worker;
    }
}
