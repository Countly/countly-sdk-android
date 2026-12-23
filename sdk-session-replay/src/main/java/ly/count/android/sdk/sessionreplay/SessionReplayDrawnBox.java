package ly.count.android.sdk.sessionreplay;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Reads the fill, the borders and the corners of a drawable of a UI library from what it draws, as a minified app renames
 * its methods. The drawable is drawn down and across its middle into lines one pixel wide, and at its first corner into a
 * small square. Main thread only.
 */
final class SessionReplayDrawnBox {
    private static final int MAX_SIDE_PX = 4096;
    private static final int MAX_CORNER_PX = 160;
    /** The lines across and the corner are drawn again after this many reads in which the line down did not change */
    private static final int READS_KEPT = 8;
    /** Colors closer than this in each channel are the same color */
    private static final int SAME_COLOR = 10;
    private static final int CLEAR_ALPHA = 12;
    /** How many places beside the middle of a side are looked at for a border with a gap there, each a border further away: gaps are up to three borders long */
    private static final int PLACES_FOR_GAPS = 3;

    @Nullable private Bitmap line;
    @Nullable private Bitmap corner;
    @NonNull private int[] pixels = new int[256];
    private final Map<Drawable, Known> knownBoxes = new WeakHashMap<>();

    /** What a drawable was read to paint, for as long as it seems not to have changed */
    private static final class Known {
        int width;
        int height;
        int[] down = new int[0];
        /** The width, then the color, of the border on each side from the top on clockwise */
        int[] widths = new int[4];
        int[] colors = new int[4];
        boolean dashed;
        float radius;
        int reads;
    }

    /**
     * Reads what a drawable draws within its bounds.
     *
     * @param drawable the drawable, with its bounds set
     * @param paint gets the fill, the borders and the corners
     * @return false when it could not be drawn, and nothing was read
     */
    boolean read(@NonNull Drawable drawable, @NonNull SessionReplayPaint paint) {
        Rect bounds = drawable.getBounds();
        int width = bounds.width();
        int height = bounds.height();
        if (bounds.isEmpty() || height > MAX_SIDE_PX || width > MAX_SIDE_PX) {
            return false;
        }
        int[] down;
        Known known = knownBoxes.get(drawable);
        try {
            down = edgesOf(drawLine(drawable, bounds, true, 0), height);
            if (known == null || known.width != width || known.height != height || !Arrays.equals(known.down, down) || ++known.reads >= READS_KEPT) {
                known = new Known();
                known.width = width;
                known.height = height;
                known.down = down;
                int[] across = edgesOf(drawLine(drawable, bounds, false, 0), width);
                known.widths = new int[] { down[2], across[4], down[4], across[2] };
                known.colors = new int[] { down[1], across[3], down[3], across[1] };
                lookBesideGaps(drawable, bounds, known);
                known.radius = readRadius(drawable, bounds);
                knownBoxes.put(drawable, known);
            }
        } catch (RuntimeException e) {
            return false;
        }
        paint.hasColor = isSeen(down[0]);
        paint.color = down[0];
        paint.radius = known.radius;
        paint.dashed = known.dashed;
        setBorders(paint, known.widths, known.colors);
        return true;
    }

    /** Looks beside the middle of the sides that seem to have no border while others have one: it can be the gap of a dashed one */
    private void lookBesideGaps(@NonNull Drawable drawable, @NonNull Rect bounds, @NonNull Known known) {
        int found = 0;
        int widest = 0;
        for (int width : known.widths) {
            found += width > 0 ? 1 : 0;
            widest = Math.max(widest, width);
        }
        for (int place = 1; place <= PLACES_FOR_GAPS && found > 0 && found < 4; place++) {
            for (int isDown = 0; isDown < 2; isDown++) {
                int first = isDown == 1 ? 0 : 3;
                int second = isDown == 1 ? 2 : 1;
                if (known.widths[first] > 0 && known.widths[second] > 0) {
                    continue;
                }
                int length = isDown == 1 ? bounds.height() : bounds.width();
                int[] edges = edgesOf(drawLine(drawable, bounds, isDown == 1, place * widest), length);
                found += fillGap(known, first, edges[1], edges[2]) + fillGap(known, second, edges[3], edges[4]);
            }
        }
    }

    /** Takes over a border found beside the middle of a side that had none, and returns how many were taken over */
    private static int fillGap(@NonNull Known known, int side, int color, int width) {
        if (known.widths[side] > 0 || width == 0) {
            return 0;
        }
        known.widths[side] = width;
        known.colors[side] = color;
        known.dashed = true;
        return 1;
    }

    /** Sets the borders read on the four sides, from the top on clockwise */
    private static void setBorders(@NonNull SessionReplayPaint paint, @NonNull int[] widths, @NonNull int[] colors) {
        boolean same = true;
        for (int side = 0; side < 4; side++) {
            paint.hasBorder |= widths[side] > 0;
            same &= Math.abs(widths[side] - widths[0]) <= 1 && (widths[side] > 0) == (widths[0] > 0) && isSame(colors[side], colors[0]);
        }
        paint.borderWidth = widths[0];
        paint.borderColor = colors[0];
        if (paint.hasBorder && !same) {
            paint.sideWidths = widths;
            paint.sideColors = colors;
        }
    }

    /** Draws a column or a row of a drawable, the given number of pixels beside its middle */
    @NonNull private int[] drawLine(@NonNull Drawable drawable, @NonNull Rect bounds, boolean isDown, int beside) {
        int length = isDown ? bounds.height() : bounds.width();
        if (line == null || line.getWidth() < length) {
            line = Bitmap.createBitmap(Math.max(length, 64), 1, Bitmap.Config.ARGB_8888);
        }
        line.eraseColor(0);
        Canvas canvas = new Canvas(line);
        canvas.clipRect(0, 0, length, 1);
        if (isDown) {
            // the column is drawn lying on its side
            canvas.rotate(-90);
            canvas.scale(-1, 1);
            canvas.translate(-bounds.centerX() - beside, -bounds.top);
        } else {
            canvas.translate(-bounds.left, -bounds.centerY() - beside);
        }
        drawable.draw(canvas);
        if (pixels.length < length) {
            pixels = new int[length];
        }
        line.getPixels(pixels, 0, length, 0, 0, length, 1);
        return pixels;
    }

    /** The color in the middle of a line, then the color and the width of the border at its start and at its end */
    @NonNull private static int[] edgesOf(@NonNull int[] line, int length) {
        int fill = line[length / 2];
        int[] edges = { fill, 0, 0, 0, 0 };
        for (int end = 0; end < 2; end++) {
            int first = end == 0 ? 0 : length - 1;
            int step = end == 0 ? 1 : -1;
            int width = 0;
            while (width < length / 2 && !isSame(line[first + step * width], fill)) {
                width++;
            }
            if (width == 0 || width >= length / 2) {
                continue;
            }
            // the outer and inner pixels can be mixed with what is beside them, so the most different one is the border
            int border = line[first];
            int alike = 0;
            for (int index = 0; index < width; index++) {
                int pixel = line[first + step * index];
                border = difference(pixel, fill) > difference(border, fill) ? pixel : border;
            }
            for (int index = 0; index < width; index++) {
                alike += isSame(line[first + step * index], border) ? 1 : 0;
            }
            // a color that runs into another one is no border, and neither is the soft edge of the fill
            boolean isSoftEdge = width == 1 && (border >>> 24) < 128;
            if (isSeen(border) && alike * 2 >= width - 2 && !isSoftEdge) {
                edges[1 + end * 2] = border;
                edges[2 + end * 2] = width > 2 && !isSame(line[first + step * (width - 1)], border) ? width - 1 : width;
            }
        }
        return edges;
    }

    /** How round the first corner is: what is drawn starts further along the diagonal the rounder it is */
    private float readRadius(@NonNull Drawable drawable, @NonNull Rect bounds) {
        int side = Math.min(MAX_CORNER_PX, Math.min(bounds.width(), bounds.height()) / 2);
        if (side < 2) {
            return 0;
        }
        if (corner == null) {
            corner = Bitmap.createBitmap(MAX_CORNER_PX, MAX_CORNER_PX, Bitmap.Config.ARGB_8888);
        }
        corner.eraseColor(0);
        Canvas canvas = new Canvas(corner);
        canvas.clipRect(0, 0, side, side);
        canvas.translate(-bounds.left, -bounds.top);
        drawable.draw(canvas);
        int start = 0;
        while (start < side && (corner.getPixel(start, start) >>> 24) < 128) {
            start++;
        }
        if (start == 0 || start == side) {
            return 0;
        }
        float covered = (corner.getPixel(start - 1, start - 1) >>> 24) / 255f;
        double radius = (start - covered) / (1 - Math.sqrt(0.5));
        return (float) Math.min(radius, Math.min(bounds.width(), bounds.height()) / 2f);
    }

    /** Whether a color is more than a trace */
    private static boolean isSeen(int color) {
        return (color >>> 24) >= CLEAR_ALPHA;
    }

    /** Whether two colors are close enough to be the same color */
    private static boolean isSame(int first, int second) {
        return isSeen(first) || isSeen(second) ? difference(first, second) <= SAME_COLOR : true;
    }

    /** The largest difference between two colors in any channel, where a clear color has no channels but its alpha */
    private static int difference(int first, int second) {
        int most = Math.abs((first >>> 24) - (second >>> 24));
        if (isSeen(first) && isSeen(second)) {
            for (int shift = 0; shift <= 16; shift += 8) {
                most = Math.max(most, Math.abs(((first >> shift) & 0xFF) - ((second >> shift) & 0xFF)));
            }
        }
        return most;
    }
}
