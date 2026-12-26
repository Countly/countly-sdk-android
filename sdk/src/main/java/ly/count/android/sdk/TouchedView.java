package ly.count.android.sdk;

import android.content.res.Resources;
import android.graphics.Matrix;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds and names the view a touch is for. It looks for it as Android hands a touch out: from the topmost view to the ones
 * below it, until one reacts, with the place in the coordinates of each view
 */
final class TouchedView {
    /** A view with this text in its tag is tapped fast on purpose, so it and the views inside it are left out */
    static final String IGNORE_TAG = "cly_frustration_ignore";
    private static final int MAX_NAME_LENGTH = 128;
    private static final int NAME_LEVELS = 3;
    /** What every ID is named in an app whose build shortens resource names */
    private static final String SHORTENED_ID_NAME = "0_resource_name_obfuscated";

    private TouchedView() {
    }

    /**
     * Finds the view that gets a touch
     *
     * @param root the view the touch is in
     * @param x where across the root, in its own pixels
     * @param y where down the root, in its own pixels
     * @return the view that reacts to the touch, or the topmost one at that place when none does
     */
    @NonNull static View find(@NonNull View root, float x, float y) {
        View reacting = reactingAt(root, x, y);
        return reacting == null ? topmostAt(root, x, y) : reacting;
    }

    /**
     * The view that reacts to a touch, or null when the touch goes on to the views below. A view with the
     * {@link #IGNORE_TAG} counts as one that reacts. A list or another view that scrolls keeps the touch, so what it covers
     * does not get it: the view is then the topmost one inside
     */
    @Nullable private static View reactingAt(@NonNull View view, float x, float y) {
        for (Child child : childrenAt(view, x, y)) {
            View found = reactingAt(child.view, child.x, child.y);
            if (found != null) {
                return found;
            }
        }
        if (view.isClickable() || view.isLongClickable() || hasIgnoreTag(view)) {
            return view;
        }
        return scrolls(view) ? topmostAt(view, x, y) : null;
    }

    /** The view that is drawn over all others at a place */
    @NonNull private static View topmostAt(@NonNull View view, float x, float y) {
        List<Child> children = childrenAt(view, x, y);
        return children.isEmpty() ? view : topmostAt(children.get(0).view, children.get(0).x, children.get(0).y);
    }

    /** A view in a group, with a place in the view's own coordinates */
    private static final class Child {
        final View view;
        final float x;
        final float y;

        Child(@NonNull View view, float x, float y) {
            this.view = view;
            this.x = x;
            this.y = y;
        }
    }

    /** The views of a group that are shown at a place, those that are drawn over the others first */
    @NonNull private static List<Child> childrenAt(@NonNull View view, float x, float y) {
        if (!(view instanceof ViewGroup)) {
            return Collections.emptyList();
        }
        ViewGroup group = (ViewGroup) view;
        List<Child> found = new ArrayList<>();
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            View child = group.getChildAt(i);
            float[] place = { x + group.getScrollX() - child.getLeft(), y + group.getScrollY() - child.getTop() };
            if (child.getVisibility() == View.VISIBLE && undoTransformation(child, place)
                && place[0] >= 0 && place[1] >= 0 && place[0] < child.getWidth() && place[1] < child.getHeight()) {
                found.add(new Child(child, place[0], place[1]));
            }
        }
        Collections.sort(found, (one, other) -> Float.compare(other.view.getZ(), one.view.getZ()));
        return found;
    }

    /**
     * Turns a place on the screen into the place in a view that is moved, turned or enlarged
     *
     * @param view the view
     * @param place the place, which is changed
     * @return false when the view is flat, so that nothing can touch it
     */
    private static boolean undoTransformation(@NonNull View view, @NonNull float[] place) {
        Matrix matrix = view.getMatrix();
        if (matrix.isIdentity()) {
            return true;
        }
        Matrix inverse = new Matrix();
        boolean canBeTouched = matrix.invert(inverse);
        inverse.mapPoints(place);
        return canBeTouched;
    }

    /** Whether a view scrolls what is in it, so that it handles touches itself */
    private static boolean scrolls(@NonNull View view) {
        return view.isScrollContainer() || view.canScrollVertically(1) || view.canScrollVertically(-1) || view.canScrollHorizontally(1) || view.canScrollHorizontally(-1);
    }

    /** The view a view is in, or null for the topmost one */
    @Nullable private static View parentOf(@NonNull View view) {
        ViewParent parent = view.getParent();
        return parent instanceof View ? (View) parent : null;
    }

    /** Whether a view or one it is in has the {@link #IGNORE_TAG} in its tag */
    static boolean isIgnored(@NonNull View view) {
        for (View current = view; current != null; current = parentOf(current)) {
            if (hasIgnoreTag(current)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a view has the {@link #IGNORE_TAG} in its own tag */
    private static boolean hasIgnoreTag(@NonNull View view) {
        Object tag = view.getTag();
        return tag instanceof CharSequence && tag.toString().contains(IGNORE_TAG);
    }

    /**
     * Names a view by its class and ID, such as "Button#pay", or without an ID by its class and up to two views it is in,
     * such as "LinearLayout > FrameLayout > ImageView"
     */
    @NonNull static String nameOf(@NonNull View view) {
        StringBuilder name = new StringBuilder();
        View current = view;
        for (int level = 0; level < NAME_LEVELS && current != null; level++) {
            String className = current.getClass().getName();
            String simpleName = className.substring(className.lastIndexOf('.') + 1);
            String idName = idNameOf(current);
            name.insert(0, (idName == null ? simpleName : simpleName + "#" + idName) + (level == 0 ? "" : " > "));
            current = idName == null ? parentOf(current) : null;
        }
        return name.substring(0, Math.min(name.length(), MAX_NAME_LENGTH));
    }

    /** The name of the ID of a view, or null when it has none that says something */
    @Nullable private static String idNameOf(@NonNull View view) {
        if (view.getId() == View.NO_ID) {
            return null;
        }
        try {
            String name = view.getResources().getResourceEntryName(view.getId());
            return SHORTENED_ID_NAME.equals(name) ? null : name;
        } catch (Resources.NotFoundException e) {
            //an ID made at run time has no name
            return null;
        }
    }
}
