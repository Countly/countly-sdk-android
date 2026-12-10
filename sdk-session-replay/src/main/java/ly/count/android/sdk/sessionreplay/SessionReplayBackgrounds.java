package ly.count.android.sdk.sessionreplay;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Reads what the background of a view paints: its color, its corners and its border. Main thread only. */
final class SessionReplayBackgrounds {
    private static final int MAX_PAINT_COLUMN_PX = 4096;

    @Nullable private Bitmap paintColumn;

    /**
     * What the background of a view paints, with the tint the view sets on it.
     *
     * @param view the view
     * @return what it paints, nothing when it can not be read
     */
    @NonNull SessionReplayPaint read(@NonNull View view) {
        SessionReplayPaint paint = new SessionReplayPaint();
        readPaint(view.getBackground(), view, paint, 0);
        applyBackgroundTint(view, paint);
        return paint;
    }

    /** Gives a painted background the tint the view sets on it */
    private void applyBackgroundTint(@NonNull View view, @NonNull SessionReplayPaint paint) {
        if (!paint.hasColor) {
            return;
        }
        ColorStateList tint = view.getBackgroundTintList();
        if (tint != null) {
            paint.color = tint.getColorForState(view.getDrawableState(), tint.getDefaultColor());
        }
    }

    /** Reads the color, the corner radius and the border a drawable paints, through the drawables that wrap it */
    private void readPaint(@Nullable Drawable drawable, @NonNull View view, @NonNull SessionReplayPaint paint, int depth) {
        if (drawable == null || depth > 6 || !drawable.isVisible()) {
            return;
        }

        if (drawable instanceof ColorDrawable) {
            int color = ((ColorDrawable) drawable).getColor();
            if ((color >>> 24) != 0) {
                paint.hasColor = true;
                paint.color = color;
            }
            return;
        }

        if (drawable instanceof GradientDrawable) {
            readGradient((GradientDrawable) drawable, view, paint);
            return;
        }

        if (drawable instanceof LayerDrawable) {
            // a ripple and a layer list hold what is painted in their layers; the mask of a ripple paints nothing
            LayerDrawable layers = (LayerDrawable) drawable;
            for (int index = 0; index < layers.getNumberOfLayers() && !paint.hasColor; index++) {
                if (layers.getId(index) != android.R.id.mask) {
                    readPaint(layers.getDrawable(index), view, paint, depth + 1);
                }
            }
            return;
        }

        if (drawable instanceof InsetDrawable) {
            readPaint(((InsetDrawable) drawable).getDrawable(), view, paint, depth + 1);
            return;
        }

        if (drawable instanceof DrawableContainer) {
            readPaint(drawable.getCurrent(), view, paint, depth + 1);
            return;
        }

        readPaintByDrawing(drawable, view, paint);
    }

    /** Reads the fill and the corners of a gradient drawable */
    private void readGradient(@NonNull GradientDrawable drawable, @NonNull View view, @NonNull SessionReplayPaint paint) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }

        ColorStateList fill = drawable.getColor();
        int[] colors = drawable.getColors();
        if (fill != null) {
            setColor(paint, fill.getColorForState(view.getDrawableState(), fill.getDefaultColor()));
        } else if (colors != null && colors.length > 0) {
            setColor(paint, colors[0]);
        }

        try {
            float[] radii = drawable.getCornerRadii();
            if (radii != null && radii.length > 0) {
                paint.radius = radii[0];
            }
        } catch (RuntimeException ignored) {
            // thrown when the corners were not set one by one
            paint.radius = drawable.getCornerRadius();
        }
        if (drawable.getShape() == GradientDrawable.OVAL) {
            paint.radius = Math.min(view.getWidth(), view.getHeight()) / 2f;
        }
    }

    /** Sets the fill color, unless it is fully transparent */
    private static void setColor(@NonNull SessionReplayPaint paint, int color) {
        if ((color >>> 24) != 0) {
            paint.hasColor = true;
            paint.color = color;
        }
    }

    /**
     * Reads a drawable of a UI library from what it draws, as a minified app renames its methods: it is drawn down the
     * middle of its width into a column one pixel wide, whose middle gives the fill and whose top gives the border. The
     * corners come from its outline. A framework drawable left here, such as a picture, is not read.
     */
    private void readPaintByDrawing(@NonNull Drawable drawable, @NonNull View view, @NonNull SessionReplayPaint paint) {
        if (drawable.getClass().getName().startsWith("android.")) {
            return;
        }
        Rect bounds = drawable.getBounds();
        if (bounds.isEmpty() && view.getWidth() > 0 && view.getHeight() > 0) {
            // the view sizes its background when it draws, which a view read before its first draw has not done yet
            drawable.setBounds(0, 0, view.getWidth(), view.getHeight());
            bounds = drawable.getBounds();
        }
        int height = bounds.height();
        if (bounds.isEmpty() || height > MAX_PAINT_COLUMN_PX) {
            return;
        }

        if (paintColumn == null || paintColumn.getHeight() < height) {
            paintColumn = Bitmap.createBitmap(1, Math.max(height, 64), Bitmap.Config.ARGB_8888);
        }
        paintColumn.eraseColor(0);
        Canvas canvas = new Canvas(paintColumn);
        canvas.translate(-bounds.centerX(), -bounds.top);
        try {
            drawable.draw(canvas);
        } catch (RuntimeException e) {
            return;
        }

        int fill = paintColumn.getPixel(0, height / 2);
        setColor(paint, fill);
        int edge = 0;
        while (edge < height / 2 && paintColumn.getPixel(0, edge) != fill) {
            edge++;
        }
        if (edge > 0 && edge < height / 2) {
            int border = paintColumn.getPixel(0, edge / 2);
            if ((border >>> 24) != 0) {
                paint.hasBorder = true;
                paint.borderColor = border;
                paint.borderWidth = edge;
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Outline outline = new Outline();
            drawable.getOutline(outline);
            if (outline.getRadius() > 0) {
                paint.radius = outline.getRadius();
            }
        }
    }
}
