package ly.count.android.sdk.sessionreplay;

import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.ScrollView;
import androidx.annotation.NonNull;
import java.util.HashMap;
import java.util.Map;

/** Which views are read in a way of their own: by their class, as a scroll container, an icon or a secure window. Main thread only. */
final class SessionReplayViewKinds {
    static final String[] MEDIA_CLASS_NAMES = { "MapView", "PlayerView", "CameraView", "PreviewView" };
    static final String[] FOREIGN_TOOLKIT_CLASS_NAMES = { "ComposeView", "FlutterView", "FlutterSurfaceView", "FlutterTextureView" };
    static final String[] SCROLL_CLASS_NAMES = { "RecyclerView", "NestedScrollView", "ViewPager", "ViewPager2" };
    static final String[] PAGE_CLASS_NAMES = { "ViewPager" };
    static final String[] CHIP_CLASS_NAMES = { "Chip" };
    static final String[] SWITCH_CLASS_NAMES = { "Switch" };
    private static final Map<Class<?>, Integer> specialKinds = new HashMap<>();
    private static final Map<Class<?>, Boolean> scrollClasses = new HashMap<>();

    /** Holds only static methods */
    private SessionReplayViewKinds() {
    }

    /** Whether the window of a root view is one the app keeps out of screenshots, as it does for what is private */
    static boolean isSecureWindow(@NonNull View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        return params instanceof WindowManager.LayoutParams && (((WindowManager.LayoutParams) params).flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
    }

    /** Whether the root view of a window is that of a menu, a list or a tip that drops out of a view */
    static boolean isPopup(@NonNull View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        int type = params instanceof WindowManager.LayoutParams ? ((WindowManager.LayoutParams) params).type : 0;
        return type >= WindowManager.LayoutParams.FIRST_SUB_WINDOW && type <= WindowManager.LayoutParams.LAST_SUB_WINDOW;
    }

    /** Whether the root view of a window is that of an activity, and not one over it */
    static boolean isActivityWindow(@NonNull View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        return params instanceof WindowManager.LayoutParams && ((WindowManager.LayoutParams) params).type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION;
    }

    /** Whether the class of a view or a class above it has one of the given names in its name */
    static boolean classNameContains(@NonNull Class<?> viewClass, @NonNull String[] names) {
        for (Class<?> current = viewClass; current != null && current != View.class; current = current.getSuperclass()) {
            String simpleName = current.getSimpleName();
            for (String name : names) {
                if (simpleName.contains(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The kind of a view that is read as one box whatever is inside it, or surface for any other view */
    static int specialKindForView(@NonNull View view) {
        Class<?> viewClass = view.getClass();
        Integer known = specialKinds.get(viewClass);
        if (known != null) {
            return known;
        }

        int kind = SessionReplayRecorder.KIND_SURFACE;
        if (view instanceof WebView) {
            kind = SessionReplayRecorder.KIND_FRAME;
        } else if (classNameContains(viewClass, FOREIGN_TOOLKIT_CLASS_NAMES)) {
            // drawn by another UI toolkit, there are no views inside to read
            kind = SessionReplayRecorder.KIND_BLOCKED;
        } else if (view instanceof SurfaceView || view instanceof TextureView || classNameContains(viewClass, MEDIA_CLASS_NAMES)) {
            kind = SessionReplayRecorder.KIND_MEDIA;
        }

        specialKinds.put(viewClass, kind);
        return kind;
    }

    /** Whether a view shows one page at a time: the pages beside it are ones the user has not seen */
    static boolean showsPages(@NonNull View view) {
        return classNameContains(view.getClass(), PAGE_CLASS_NAMES);
    }

    /** Whether a view scrolls what it holds */
    static boolean isScrollContainer(@NonNull View view) {
        if (view instanceof ScrollView || view instanceof HorizontalScrollView || view instanceof AbsListView) {
            return true;
        }
        Class<?> viewClass = view.getClass();
        Boolean known = scrollClasses.get(viewClass);
        if (known == null) {
            known = classNameContains(viewClass, SCROLL_CLASS_NAMES);
            scrollClasses.put(viewClass, known);
        }
        return known;
    }

    /** Whether an image is an icon, which is recorded as a box, rather than a picture */
    static boolean isIcon(@NonNull ImageView image, float width, float height, float density) {
        if (image.getImageTintList() != null) {
            return true;
        }
        if (image.getDrawable().getClass().getSimpleName().contains("Vector")) {
            return true;
        }
        float small = 48 * density;
        return width <= small && height <= small;
    }
}
