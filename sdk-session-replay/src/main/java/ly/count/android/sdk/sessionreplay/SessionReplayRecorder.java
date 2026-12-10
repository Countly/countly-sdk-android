package ly.count.android.sdk.sessionreplay;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.text.Layout;
import android.text.method.PasswordTransformationMethod;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;
import ly.count.android.sdk.sessionreplay.internal.ContentScene;
import ly.count.android.sdk.sessionreplay.internal.TextLook;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Reads what the screen shows as a list of boxes, colors and text ("cly-wire/2"), never as a picture of the screen.
 * A full read is a keyframe, a later read holds only what changed since the read before it.
 * <p>
 * A node is [id, parent, kind, x, y, width, height, style, text, flags] with positions relative to its parent, and a
 * scroll container adds [scrollX, scrollY]. A frame is [timestamp, isKeyframe, screenWidth, screenHeight, nodes,
 * removedIds]. Lengths are in density independent pixels.
 * <p>
 * Uses the Android framework only and has to be called on the main thread.
 */
final class SessionReplayRecorder {
    static final String FORMAT = "cly-wire/2";
    static final String RECORDER_NAME = "countly-wire-android";
    static final String RECORDER_VERSION = "0.1.0";

    static final int KIND_SURFACE = 0;
    static final int KIND_TEXT = 1;
    static final int KIND_BUTTON = 2;
    static final int KIND_FIELD = 3;
    static final int KIND_IMAGE = 4;
    static final int KIND_MEDIA = 5;
    static final int KIND_BLOCKED = 6;
    static final int KIND_FRAME = 7;
    static final int KIND_SCROLL = 8;

    static final int FLAG_MASKED = 2;
    static final int FLAG_FIELD = 4;
    static final int FLAG_CHECKED = 8;
    static final int FLAG_CLIP = 16;

    static final int MAX_NODES = 1500;
    static final int MAX_TEXT = 300;
    /** A field that holds a secret is recorded with this many placeholders whatever its length */
    static final int SECRET_MASK_LENGTH = 8;
    /** Views this far outside the visible area are still read, so a scroll does not uncover blanks between two reads */
    private static final float CULL_BAND_DP = 100f;

    private static final int NODE_ID = 0;
    private static final int NODE_PARENT = 1;
    private static final int NODE_KIND = 2;
    private static final int NODE_STYLE = 7;

    private static final int SLOT_TEXT = 0;
    private static final int SLOT_TOGGLE = 1;
    /** The first of four slots for the icons a text view draws next to its text, in the order left, top, right, bottom */
    private static final int SLOT_ICON = 2;
    private static final int SLOT_COUNT = SLOT_ICON + 4;

    private static final int MARK_MASKED = 1;
    private static final int MARK_BLOCKED = 2;

    /** A read of a view another toolkit draws that takes longer than this is done less often, and twice as long still less */
    private static final float SLOW_READ_MS = 8f;
    private static final long SLOW_READ_PAUSE_MS = 500;
    /** The outline of a control a reader adds, whose own colors can not be read */
    static final int READER_OUTLINE_COLOR = 0x66808080;
    /** An icon a reader adds is a light box, as the icons of views are */
    static final int READER_ICON_COLOR = 0x59808080;
    static final float READER_ICON_MAX_DP = 48f;
    /** The color of a text a reader adds, whose own color can not be read */
    static final String READER_TEXT_COLOR = "rgb(32, 33, 36)";

    static final List<String> NO_PAINT_STYLE = Collections.unmodifiableList(Arrays.asList("", "", "", "", "", "", "", "", "1", "", ""));
    private static final String[] MEDIA_CLASS_NAMES = { "MapView", "PlayerView", "CameraView", "PreviewView" };
    private static final String[] FOREIGN_TOOLKIT_CLASS_NAMES = { "ComposeView", "FlutterView", "FlutterSurfaceView", "FlutterTextureView" };
    private static final String[] SCROLL_CLASS_NAMES = { "RecyclerView", "NestedScrollView", "ViewPager", "ViewPager2" };
    private static final String[] CHIP_CLASS_NAMES = { "Chip" };
    private static final String[] SWITCH_CLASS_NAMES = { "Switch" };
    private static final int MAX_PAINT_COLUMN_PX = 4096;

    private static final Map<View, Integer> marks = new WeakHashMap<>();

    boolean maskAllText;

    /**
     * Masks every text, or stops masking what the developer did not mask.
     *
     * @param maskAll whether every text is masked from now on
     * @return true when every text is masked from now on and was not before
     */
    boolean setMaskAllText(boolean maskAll) {
        boolean switchedOn = maskAll && !maskAllText;
        maskAllText = maskAll;
        return switchedOn;
    }

    private final Map<Object, Integer> ids = new WeakHashMap<>();
    private final Map<View, int[]> extraIds = new WeakHashMap<>();
    final Map<View, Map<Integer, Integer>> readerIds = new WeakHashMap<>();
    private final Map<View, ReadState> readStates = new WeakHashMap<>();
    private final Map<Class<?>, Integer> specialKinds = new HashMap<>();
    private final Map<Class<?>, Boolean> scrollClasses = new HashMap<>();
    @Nullable private Bitmap paintColumn;
    private final Object keyboardKey = new Object();
    private final int[] location = new int[2];
    int nextId = 1;
    private Map<Integer, List<Object>> lastScene;
    private List<Integer> lastOrder;
    private double captureMs;
    float density = 1f;

    /** What a drawable paints behind a view, as far as it can be read */
    private static final class Paint {
        boolean hasColor;
        int color;
        float radius;
        boolean hasBorder;
        int borderColor;
        float borderWidth;
    }

    // Marking views

    /** Marks a view to have its text masked, or takes the mark away */
    static void setMasked(@NonNull View view, boolean masked) {
        setMark(view, MARK_MASKED, masked);
    }

    /** Marks a view to be recorded as a blocked box, or takes the mark away */
    static void setBlocked(@NonNull View view, boolean blocked) {
        setMark(view, MARK_BLOCKED, blocked);
    }

    /** Sets or clears a mark of a view */
    private static void setMark(@NonNull View view, int mark, boolean set) {
        synchronized (marks) {
            Integer current = marks.get(view);
            int updated = set ? (current == null ? 0 : current) | mark : (current == null ? 0 : current) & ~mark;
            if (updated == 0) {
                marks.remove(view);
            } else {
                marks.put(view, updated);
            }
        }
    }

    /** The marks a view was given */
    private static int marksOf(@NonNull View view) {
        synchronized (marks) {
            if (marks.isEmpty()) {
                return 0;
            }
            Integer current = marks.get(view);
            return current == null ? 0 : current;
        }
    }

    /** Whether a view or one above it is masked or blocked, so that nothing it says may be recorded */
    static boolean isViewMasked(@Nullable View view) {
        View current = view;
        while (current != null) {
            if (marksOf(current) != 0) {
                return true;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** How many views a label check looks at inside a view before it treats the view as one that hides something */
    private static final int MAX_LABEL_CHECK_VIEWS = 300;

    /**
     * Whether a view or one inside it is masked, blocked or a field, so that a label of the view, such as its content
     * description, could say what the recording hides. A view with more views inside than are checked counts as one.
     *
     * @param view the view whose label would be recorded
     * @return true when its label may not be recorded
     */
    static boolean holdsHiddenContent(@NonNull View view) {
        List<View> waiting = new ArrayList<>();
        waiting.add(view);
        int checked = 0;
        while (!waiting.isEmpty()) {
            View current = waiting.remove(waiting.size() - 1);
            if (++checked > MAX_LABEL_CHECK_VIEWS) {
                return true;
            }
            if (marksOf(current) != 0 || current instanceof EditText || (current instanceof TextView && isSecretField((TextView) current))
                || ContentReaders.readerFor(current.getClass()) != null) {
                return true;
            }
            if (current instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) current;
                for (int index = 0; index < group.getChildCount(); index++) {
                    View child = group.getChildAt(index);
                    if (child != null) {
                        waiting.add(child);
                    }
                }
            }
        }
        return false;
    }

    // Screen

    /** The size of the screen in pixels */
    @SuppressWarnings("deprecation")
    @NonNull static Point screenSizePx(@NonNull Context context) {
        Point size = new Point();
        // through the display: from Android 11 the window manager wants a visual context, and recording has the application
        DisplayManager displays = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display display = displays != null ? displays.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (display == null) {
            size.set(context.getResources().getDisplayMetrics().widthPixels, context.getResources().getDisplayMetrics().heightPixels);
            return size;
        }
        display.getRealSize(size);
        return size;
    }

    /** The screen as a recording describes it: its size in density independent pixels and its density */
    @NonNull static JSONObject screen(@NonNull Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        Point size = screenSizePx(context);
        JSONObject screen = new JSONObject();
        try {
            screen.put("w", Math.round(size.x / density));
            screen.put("h", Math.round(size.y / density));
            screen.put("dpr", density);
        } catch (JSONException e) {
            // a density that is not a number leaves the size out
            return new JSONObject();
        }
        return screen;
    }

    // Reading the screen

    /**
     * Reads the given windows, lowest first.
     *
     * @return the frame, or null when nothing changed since the read before
     */
    @Nullable List<Object> captureFrame(@NonNull List<View> roots, boolean keyframe, long timestamp) {
        if (roots.isEmpty()) {
            return null;
        }

        long started = SystemClock.elapsedRealtimeNanos();
        Context context = roots.get(0).getContext();
        density = context.getResources().getDisplayMetrics().density;
        Point screenPx = screenSizePx(context);

        List<List<Object>> scene = new ArrayList<>();
        RectF screenRect = new RectF(0, 0, screenPx.x, screenPx.y);
        for (View root : roots) {
            root.getLocationOnScreen(location);
            float rootLeft = root.getLeft() + root.getTranslationX();
            float rootTop = root.getTop() + root.getTranslationY();
            if (isSecureWindow(root)) {
                addBlockedWindow(root, location[0], location[1], scene);
                continue;
            }
            visit(root, 0, location[0] - rootLeft, location[1] - rootTop, offsetRect(screenRect, rootLeft - location[0], rootTop - location[1]), false, scene);
        }
        addKeyboard(roots.get(roots.size() - 1), screenPx, scene);

        Map<Integer, List<Object>> current = new HashMap<>(scene.size() * 2);
        List<Integer> order = new ArrayList<>(scene.size());
        for (List<Object> node : scene) {
            Integer id = (Integer) node.get(NODE_ID);
            current.put(id, node);
            order.add(id);
        }

        boolean full = keyframe || lastScene == null;
        List<List<Object>> upserts = scene;
        List<Integer> removes = new ArrayList<>();
        if (!full) {
            for (Integer id : lastOrder) {
                if (current.containsKey(id)) {
                    continue;
                }
                // a removal takes the nodes under it along, so only the topmost one is listed
                Integer parent = (Integer) lastScene.get(id).get(NODE_PARENT);
                if (lastScene.containsKey(parent) && !current.containsKey(parent)) {
                    continue;
                }
                removes.add(id);
            }

            List<List<Object>> changed = new ArrayList<>();
            for (List<Object> node : scene) {
                List<Object> before = lastScene.get(node.get(NODE_ID));
                if (before == null || !before.equals(node) || (!removes.isEmpty() && wasUnderRemovedNode(before, current))) {
                    changed.add(node);
                }
            }
            upserts = changed;
        }

        lastScene = current;
        lastOrder = order;
        captureMs += (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;

        if (!full && upserts.isEmpty() && removes.isEmpty()) {
            return null;
        }

        List<Object> frame = new ArrayList<>(6);
        frame.add(timestamp);
        frame.add(full ? 1 : 0);
        frame.add(Math.round(screenPx.x / density));
        frame.add(Math.round(screenPx.y / density));
        frame.add(upserts);
        frame.add(removes);
        return frame;
    }

    /** Whether a node that is still there sat under one that is gone, and so has to be sent again */
    private boolean wasUnderRemovedNode(@NonNull List<Object> node, @NonNull Map<Integer, List<Object>> current) {
        Integer parent = (Integer) node.get(NODE_PARENT);
        while (parent != 0) {
            List<Object> ancestor = lastScene.get(parent);
            if (ancestor == null) {
                return false;
            }
            if (!current.containsKey(parent)) {
                return true;
            }
            parent = (Integer) ancestor.get(NODE_PARENT);
        }
        return false;
    }

    /** Packs frames into the data of a chunk: every style is listed once and nodes refer to it by its index */
    @SuppressWarnings("unchecked")
    @NonNull static JSONObject packChunk(@NonNull List<List<Object>> frames, long captureMs) throws JSONException {
        JSONArray styles = new JSONArray();
        Map<List<String>, Integer> styleIndexes = new HashMap<>();
        JSONArray packedFrames = new JSONArray();

        for (List<Object> frame : frames) {
            JSONArray packedNodes = new JSONArray();
            for (List<Object> node : (List<List<Object>>) frame.get(4)) {
                List<String> style = (List<String>) node.get(NODE_STYLE);
                Integer styleIndex = styleIndexes.get(style);
                if (styleIndex == null) {
                    styleIndex = styles.length();
                    styleIndexes.put(style, styleIndex);
                    styles.put(new JSONArray(style));
                }

                JSONArray packedNode = new JSONArray();
                for (int index = 0; index < node.size(); index++) {
                    Object value = node.get(index);
                    if (index == NODE_STYLE) {
                        packedNode.put(styleIndex.intValue());
                    } else if (value == null) {
                        packedNode.put(JSONObject.NULL);
                    } else if (value instanceof ScrollOffset) {
                        packedNode.put(new JSONArray().put(((ScrollOffset) value).x).put(((ScrollOffset) value).y));
                    } else {
                        packedNode.put(value);
                    }
                }
                packedNodes.put(packedNode);
            }

            JSONArray packedFrame = new JSONArray();
            packedFrame.put(frame.get(0)).put(frame.get(1)).put(frame.get(2)).put(frame.get(3));
            packedFrame.put(packedNodes);
            packedFrame.put(new JSONArray((List<Integer>) frame.get(5)));
            packedFrames.put(packedFrame);
        }

        JSONObject data = new JSONObject();
        data.put("styles", styles);
        data.put("frames", packedFrames);
        data.put("captureMs", captureMs);
        return data;
    }

    /** The time spent reading the screen since the last call, in whole milliseconds */
    long takeCaptureMs() {
        long taken = Math.round(captureMs);
        captureMs = 0;
        return taken;
    }

    /** The node a view was last recorded as, or the node of the nearest view above it that was recorded, or 0 */
    int nodeIdForView(@Nullable View view) {
        View current = view;
        while (current != null) {
            Integer id = ids.get(current);
            if (id != null && lastScene != null && lastScene.containsKey(id)) {
                return id;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return 0;
    }

    /** The node ID of a view or other object, the same one every frame */
    private int nodeIdForObject(@NonNull Object object) {
        Integer id = ids.get(object);
        if (id == null) {
            id = nextId++;
            ids.put(object, id);
        }
        return id;
    }

    /** The id of a node a view is recorded as besides its own, as the text inside a box with a background */
    private int extraNodeId(@NonNull View view, int slot) {
        int[] slots = extraIds.get(view);
        if (slots == null) {
            slots = new int[SLOT_COUNT];
            extraIds.put(view, slots);
        }
        if (slots[slot] == 0) {
            slots[slot] = nextId++;
        }
        return slots[slot];
    }

    /** Whether the window of a root view is one the app keeps out of screenshots, as it does for what is private */
    static boolean isSecureWindow(@NonNull View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        return params instanceof WindowManager.LayoutParams && (((WindowManager.LayoutParams) params).flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
    }

    /** A window the app keeps out of screenshots is recorded as one empty box, whatever is in it */
    private void addBlockedWindow(@NonNull View root, int screenX, int screenY, @NonNull List<List<Object>> scene) {
        if (scene.size() >= MAX_NODES || root.getWidth() <= 0 || root.getHeight() <= 0) {
            return;
        }

        List<Object> node = new ArrayList<>(10);
        node.add(nodeIdForObject(root));
        node.add(0);
        node.add(KIND_BLOCKED);
        node.add(Math.round(screenX / density));
        node.add(Math.round(screenY / density));
        node.add(Math.round(root.getWidth() / density));
        node.add(Math.round(root.getHeight() / density));
        node.add(NO_PAINT_STYLE);
        node.add(null);
        node.add(0);
        scene.add(node);
    }

    /** The on screen keyboard belongs to another app, so it is recorded as a box where it covers the screen */
    private void addKeyboard(@NonNull View root, @NonNull Point screenPx, @NonNull List<List<Object>> scene) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || scene.size() >= MAX_NODES) {
            return;
        }
        WindowInsets insets = root.getRootWindowInsets();
        if (insets == null) {
            return;
        }

        int height;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            height = insets.isVisible(WindowInsets.Type.ime()) ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
        } else {
            height = insets.getSystemWindowInsetBottom() - insets.getStableInsetBottom();
            if (height < 100 * density) {
                height = 0;
            }
        }
        if (height <= 0) {
            return;
        }

        List<Object> node = new ArrayList<>(10);
        node.add(nodeIdForObject(keyboardKey));
        node.add(0);
        node.add(KIND_BLOCKED);
        node.add(0);
        node.add(Math.round((screenPx.y - height) / density));
        node.add(Math.round(screenPx.x / density));
        node.add(Math.round(height / density));
        node.add(NO_PAINT_STYLE);
        node.add(null);
        node.add(0);
        scene.add(node);
    }

    /** Whether the class of a view or a class above it has one of the given names in its name */
    private static boolean classNameContains(@NonNull Class<?> viewClass, @NonNull String[] names) {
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
    private int specialKindForView(@NonNull View view) {
        Class<?> viewClass = view.getClass();
        Integer known = specialKinds.get(viewClass);
        if (known != null) {
            return known;
        }

        int kind = KIND_SURFACE;
        if (view instanceof WebView) {
            kind = KIND_FRAME;
        } else if (classNameContains(viewClass, FOREIGN_TOOLKIT_CLASS_NAMES)) {
            // drawn by another UI toolkit, there are no views inside to read
            kind = KIND_BLOCKED;
        } else if (view instanceof SurfaceView || view instanceof TextureView || classNameContains(viewClass, MEDIA_CLASS_NAMES)) {
            kind = KIND_MEDIA;
        }

        specialKinds.put(viewClass, kind);
        return kind;
    }

    /** Whether a view scrolls what it holds */
    private boolean isScrollContainer(@NonNull View view) {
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

    /** Whether a text field holds a secret: a password or a PIN, also while its text is shown */
    static boolean isSecretField(@NonNull TextView field) {
        if (field.getTransformationMethod() instanceof PasswordTransformationMethod) {
            return true;
        }
        int inputType = field.getInputType();
        int inputClass = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        return inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    /** The text with every character but spaces masked */
    @NonNull static String maskedText(@NonNull String text) {
        return text.replaceAll("\\S", "*");
    }

    /** The text cut to the longest text a node keeps */
    @NonNull static String cutText(@NonNull CharSequence text) {
        return cutTo(text, MAX_TEXT);
    }

    /** The text cut to at most the given length, never inside a character made of two code units, such as an emoji */
    @NonNull static String cutTo(@NonNull CharSequence text, int limit) {
        if (text.length() <= limit) {
            return text.toString();
        }
        int end = limit;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1)) && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.subSequence(0, end).toString();
    }

    /** A text of the given number of masking characters */
    @NonNull static String placeholders(int count) {
        char[] stars = new char[count];
        Arrays.fill(stars, '*');
        return new String(stars);
    }

    /** A color as the player reads it, or an empty string for no color */
    @NonNull static String color(int color, float alphaScale) {
        float alpha = (color >>> 24) / 255f * alphaScale;
        if (alpha <= 0.001f) {
            return "";
        }
        int red = (color >> 16) & 0xFF;
        int green = (color >> 8) & 0xFF;
        int blue = color & 0xFF;
        if (alpha >= 0.999f) {
            return "rgb(" + red + ", " + green + ", " + blue + ")";
        }
        return String.format(Locale.US, "rgba(%d, %d, %d, %.2f)", red, green, blue, alpha);
    }

    @NonNull String pixels(float valuePx) {
        float value = Math.round(valuePx / density * 100) / 100f;
        if (value == Math.round(value)) {
            return Math.round(value) + "px";
        }
        return String.format(Locale.US, "%spx", value);
    }

    /** A copy of the rectangle moved by the given distance */
    @NonNull private static RectF offsetRect(@NonNull RectF rect, float dx, float dy) {
        RectF moved = new RectF(rect);
        moved.offset(dx, dy);
        return moved;
    }

    /** Reads a view and the views it holds into nodes of the scene, within the clip of the views above it */
    private void visit(@NonNull View view, int parentId, float offsetX, float offsetY, @NonNull RectF clip, boolean maskedAbove, @NonNull List<List<Object>> scene) {
        if (scene.size() >= MAX_NODES || view.getVisibility() != View.VISIBLE || view.getAlpha() < 0.01f) {
            return;
        }

        float width = view.getWidth();
        float height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }

        // a view is read where it is drawn now: its place in the layout moved by its translation
        float left = view.getLeft() + view.getTranslationX();
        float top = view.getTop() + view.getTranslationY();
        float band = CULL_BAND_DP * density;
        if (left > clip.right + band || left + width < clip.left - band || top > clip.bottom + band || top + height < clip.top - band) {
            return;
        }

        int viewMarks = marksOf(view);
        boolean masked = maskedAbove || maskAllText || (viewMarks & MARK_MASKED) != 0;

        int kind = KIND_SURFACE;
        int flags = 0;
        String text = null;
        TextView textSource = null;
        TextView iconSource = null;
        int textColor = 0;
        boolean leaf = false;
        boolean splitText = false;
        boolean toggle = false;
        Paint paint = new Paint();
        readPaint(view.getBackground(), view, paint, 0);
        applyBackgroundTint(view, paint);

        int special;
        ContentReader reader = (viewMarks & MARK_BLOCKED) != 0 ? null : ContentReaders.readerFor(view.getClass());
        if ((viewMarks & MARK_BLOCKED) != 0) {
            kind = KIND_BLOCKED;
            leaf = true;
        } else if (reader != null) {
            // drawn by another UI toolkit, whose reader adds what the view shows below the view's node
            leaf = true;
            flags |= FLAG_CLIP;
        } else if ((special = specialKindForView(view)) != KIND_SURFACE) {
            kind = special;
            leaf = true;
        } else if (view instanceof EditText) {
            EditText field = (EditText) view;
            iconSource = field;
            kind = KIND_FIELD;
            flags |= FLAG_FIELD | FLAG_CLIP;
            leaf = true;
            textSource = field;
            textColor = field.getCurrentTextColor();
            int length = field.length();
            CharSequence hint = field.getHint();
            if (length > 0) {
                // what was typed is never read, only how long it is, and not even that for a secret
                text = placeholders(isSecretField(field) ? SECRET_MASK_LENGTH : Math.min(length, MAX_TEXT));
                flags |= FLAG_MASKED;
            } else if (hint != null && hint.length() > 0) {
                text = masked ? maskedText(cutText(hint)) : cutText(hint);
                textColor = field.getCurrentHintTextColor();
                if (masked) {
                    flags |= FLAG_MASKED;
                }
            }
        } else if (view instanceof Spinner || view instanceof DatePicker || view instanceof TimePicker || view instanceof NumberPicker) {
            // the chosen value can be personal, so the picker is a field without its content
            kind = KIND_FIELD;
            flags |= FLAG_FIELD;
            leaf = true;
        } else if (view instanceof TextView) {
            TextView label = (TextView) view;
            iconSource = label;
            leaf = true;
            CharSequence shown = shownText(label);
            boolean hasText = shown != null && shown.length() > 0;
            if (hasText) {
                textSource = label;
                textColor = label.getCurrentTextColor();
                text = cutText(shown);
                if (masked) {
                    text = maskedText(text);
                    flags |= FLAG_MASKED;
                }
            }

            if (view instanceof CompoundButton && classNameContains(view.getClass(), CHIP_CLASS_NAMES)) {
                // a chip is a checkable button that is drawn as a pill with its label
                kind = KIND_BUTTON;
                if (((CompoundButton) view).isChecked()) {
                    flags |= FLAG_CHECKED;
                }
            } else if (view instanceof CompoundButton) {
                toggle = true;
                splitText = hasText;
                if (!hasText) {
                    kind = KIND_FIELD;
                    flags |= FLAG_FIELD;
                    if (((CompoundButton) view).isChecked()) {
                        flags |= FLAG_CHECKED;
                    }
                    paint.radius = Math.max(paint.radius, height / 2);
                }
            } else if (view instanceof Button) {
                kind = KIND_BUTTON;
            } else if (hasText) {
                // a text with a background is a box with the text inside it, placed where the text is drawn
                boolean isBox = paint.hasColor || paint.hasBorder || label.getTotalPaddingLeft() > 0 || label.getTotalPaddingTop() > 0 || label.getTotalPaddingRight() > 0
                    || label.getTotalPaddingBottom() > 0;
                if (isBox && label.getLayout() != null) {
                    splitText = true;
                } else {
                    kind = KIND_TEXT;
                    if (!isSingleLine(label)) {
                        flags |= FLAG_CLIP;
                    }
                }
            }
        } else if (view instanceof ImageView && ((ImageView) view).getDrawable() != null) {
            ImageView image = (ImageView) view;
            kind = KIND_IMAGE;
            leaf = true;
            // an icon is a light box in its tint color, any other picture is a box
            if (isIcon(image, width, height)) {
                ColorStateList tint = image.getImageTintList();
                int tintColor = tint != null ? tint.getColorForState(image.getDrawableState(), tint.getDefaultColor()) : 0xFF808080;
                paint.hasColor = true;
                paint.color = (tintColor & 0x00FFFFFF) | (Math.round((tintColor >>> 24) * 0.35f) << 24);
                paint.radius = Math.min(width, height) / 4;
            }
        } else if (isScrollContainer(view)) {
            kind = KIND_SCROLL;
            flags |= FLAG_CLIP;
        }

        if (view.getClipToOutline()) {
            flags |= FLAG_CLIP;
        }
        boolean clips = (flags & FLAG_CLIP) != 0;

        float alpha = view.getAlpha();
        boolean hasPaint = paint.hasColor || paint.hasBorder;
        boolean hasIcons = iconSource != null && kind != KIND_BLOCKED && hasCompoundDrawable(iconSource);
        boolean emitted = kind != KIND_SURFACE || hasPaint || parentId == 0 || clips || alpha < 0.999f || splitText || hasIcons;

        int nodeId = parentId;
        float scrollX = view.getScrollX();
        float scrollY = view.getScrollY();
        float childOffsetX = offsetX + left - scrollX;
        float childOffsetY = offsetY + top - scrollY;
        if (emitted) {
            boolean inlineText = text != null && !splitText;
            List<String> style = style(paint, inlineText ? textSource : null, textColor, alpha, hasPaint ? view.getElevation() : 0);

            nodeId = nodeIdForObject(view);
            List<Object> node = new ArrayList<>(11);
            node.add(nodeId);
            node.add(parentId);
            node.add(kind);
            float nodeX = offsetX + left;
            float nodeWidth = width;
            if (kind == KIND_TEXT && textSource != null && isSingleLine(textSource)) {
                float room = singleLineRoom(width);
                nodeX -= roomBefore(textSource, room);
                nodeWidth += room;
            }
            node.add(Math.round(nodeX / density));
            node.add(Math.round((offsetY + top) / density));
            node.add(Math.round(nodeWidth / density));
            node.add(Math.round(height / density));
            node.add(style);
            node.add(inlineText ? text : null);
            node.add(flags);

            if (kind == KIND_SCROLL) {
                // children are placed in the content, and the node carries how far the content is scrolled
                node.add(new ScrollOffset(Math.round(scrollX / density), Math.round(scrollY / density)));
                childOffsetX = 0;
                childOffsetY = 0;
            } else {
                childOffsetX = -scrollX;
                childOffsetY = -scrollY;
            }
            scene.add(node);

            if (toggle && splitText) {
                addToggle((CompoundButton) view, nodeId, width, height, scene);
            }
            if (splitText) {
                addTextInside(textSource, text, textColor, flags & FLAG_MASKED, nodeId, width, scene);
            }
            if (hasIcons) {
                addCompoundIcons(iconSource, nodeId, width, height, scene);
            }
            if (reader != null) {
                readContent(reader, view, node, masked, scene);
            }
        }

        if (leaf || !(view instanceof ViewGroup)) {
            return;
        }

        RectF childClip = offsetRect(clip, scrollX - left, scrollY - top);
        if (clips) {
            if (!childClip.intersect(scrollX, scrollY, scrollX + width, scrollY + height)) {
                return;
            }
        }

        ViewGroup group = (ViewGroup) view;
        int count = group.getChildCount();
        for (int index = 0; index < count; index++) {
            View child = group.getChildAt(index);
            if (child != null) {
                visit(child, nodeId, childOffsetX, childOffsetY, childClip, masked, scene);
            }
        }
    }

    /**
     * What is kept of a view another toolkit draws between reads of the screen, so that it is read again only after its
     * window drew, as nothing it shows changes without a draw.
     */
    private static final class ReadState implements ViewTreeObserver.OnDrawListener, View.OnAttachStateChangeListener {
        boolean drawn = true;
        boolean failed;
        boolean masked;
        long readAfter;
        @Nullable List<List<Object>> nodes;

        /** Starts listening for the draws of the view's window, also after the view moves to another window */
        void watch(@NonNull View view) {
            view.addOnAttachStateChangeListener(this);
            onViewAttachedToWindow(view);
        }

        /** Stops listening, as the recording that read the view ended */
        void unwatch(@NonNull View view) {
            view.removeOnAttachStateChangeListener(this);
            onViewDetachedFromWindow(view);
        }

        @Override public void onDraw() {
            drawn = true;
        }

        @Override public void onViewAttachedToWindow(@NonNull View view) {
            drawn = true;
            ViewTreeObserver observer = view.getViewTreeObserver();
            if (observer.isAlive()) {
                // a view seen before it was attached was registered with the observer its window took over
                observer.removeOnDrawListener(this);
                observer.addOnDrawListener(this);
            }
        }

        @Override public void onViewDetachedFromWindow(@NonNull View view) {
            ViewTreeObserver observer = view.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnDrawListener(this);
            }
        }
    }

    /** Stops following the draws of the views read by readers. Called when the recording that uses this recorder ends. */
    void release() {
        for (Map.Entry<View, ReadState> entry : readStates.entrySet()) {
            entry.getValue().unwatch(entry.getKey());
        }
        readStates.clear();
    }

    /**
     * Lets a reader of another UI toolkit add what a view shows below the view's node. The view is read again only after
     * its window drew or its masking changed, and less often when reading it takes long; in between, what the last read
     * added is recorded again. When the reader fails, what it added is dropped, and the view is recorded as one empty box
     * from then on, as it is without a reader.
     */
    private void readContent(@NonNull ContentReader reader, @NonNull View view, @NonNull List<Object> viewNode, boolean masked, @NonNull List<List<Object>> scene) {
        ReadState state = readStates.get(view);
        if (state == null) {
            state = new ReadState();
            readStates.put(view, state);
            state.watch(view);
        }
        if (state.failed) {
            viewNode.set(NODE_KIND, KIND_BLOCKED);
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (state.nodes != null && state.masked == masked && (!state.drawn || now < state.readAfter)) {
            for (List<Object> node : state.nodes) {
                if (scene.size() >= MAX_NODES) {
                    break;
                }
                scene.add(node);
            }
            return;
        }

        state.drawn = false;
        int before = scene.size();
        long started = SystemClock.elapsedRealtimeNanos();
        ReaderScene readerScene = new ReaderScene(view, (Integer) viewNode.get(NODE_ID), masked, scene);
        try {
            reader.read(view, readerScene);
            readerIds.put(view, readerScene.keptIds);
            state.nodes = new ArrayList<>(scene.subList(before, scene.size()));
            state.masked = masked;
        } catch (RuntimeException e) {
            scene.subList(before, scene.size()).clear();
            viewNode.set(NODE_KIND, KIND_BLOCKED);
            state.failed = true;
            state.nodes = null;
            return;
        }
        float tookMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000f;
        state.readAfter = tookMs > SLOW_READ_MS ? now + (tookMs > 2 * SLOW_READ_MS ? 2 : 1) * SLOW_READ_PAUSE_MS : 0;
    }

    /** Where a {@link ContentReader} adds what a view shows, under the rules every other view is read by */
    private final class ReaderScene implements ContentScene {
        @NonNull private final List<List<Object>> scene;
        @NonNull private final Map<Integer, Integer> earlierIds;
        @NonNull final Map<Integer, Integer> keptIds = new HashMap<>();
        @NonNull private final Set<Integer> addedKeys = new HashSet<>();
        @NonNull private final Map<Integer, RectF> boundsOfNode = new HashMap<>();
        private final int viewNodeId;
        private final boolean masksText;

        ReaderScene(@NonNull View view, int viewNodeId, boolean masksText, @NonNull List<List<Object>> scene) {
            Map<Integer, Integer> earlier = readerIds.get(view);
            this.earlierIds = earlier != null ? earlier : Collections.<Integer, Integer>emptyMap();
            this.viewNodeId = viewNodeId;
            this.masksText = masksText;
            this.scene = scene;
            boundsOfNode.put(viewNodeId, new RectF());
        }

        @Override public boolean isFull() {
            return scene.size() >= MAX_NODES;
        }

        /**
         * The node of an element: the one it had in the read before, so that an element that did not change is not sent
         * again, or a new one.
         */
        private int idOf(int key) {
            Integer id = keptIds.get(key);
            if (id == null) {
                id = earlierIds.get(key);
                if (id == null) {
                    id = nextId++;
                }
                keptIds.put(key, id);
            }
            return id;
        }

        /**
         * Adds a node of the reader, placed relative to its parent.
         *
         * @return the node, or null when the scene is full or the parent is not a node of this read
         */
        @Nullable private List<Object> add(int key, int parent, int kind, @NonNull RectF bounds, @NonNull List<String> style, @Nullable String text, int flags) {
            int parentId = parent == VIEW ? viewNodeId : parent;
            RectF parentBounds = boundsOfNode.get(parentId);
            if (isFull() || parentBounds == null || bounds.width() <= 0 || bounds.height() <= 0 || !addedKeys.add(key)) {
                return null;
            }
            int id = idOf(key);
            boundsOfNode.put(id, new RectF(bounds));

            List<Object> node = new ArrayList<>(11);
            node.add(id);
            node.add(parentId);
            node.add(kind);
            node.add(Math.round((bounds.left - parentBounds.left) / density));
            node.add(Math.round((bounds.top - parentBounds.top) / density));
            node.add(Math.round(bounds.width() / density));
            node.add(Math.round(bounds.height() / density));
            node.add(style);
            node.add(text);
            node.add(flags);
            if (kind == KIND_SCROLL) {
                // the reader places what is inside where it is shown, so the content counts as not scrolled
                node.add(new ScrollOffset(0, 0));
            }
            scene.add(node);
            return node;
        }

        /** The node a box was added as, or the parent when it was left out */
        private int idOrParent(@Nullable List<Object> node, int parent) {
            return node != null ? (Integer) node.get(NODE_ID) : parent;
        }

        @Override public int addContainer(int key, int parent, @NonNull RectF bounds, boolean clips) {
            return idOrParent(add(key, parent, KIND_SURFACE, bounds, NO_PAINT_STYLE, null, clips ? FLAG_CLIP : 0), parent);
        }

        @Override public int addButton(int key, int parent, @NonNull RectF bounds) {
            String outline = pixels(density) + " solid " + color(READER_OUTLINE_COLOR, 1f);
            return idOrParent(add(key, parent, KIND_BUTTON, bounds, boxStyle("", outline, Math.min(bounds.height() / 2, 8 * density)), null, 0), parent);
        }

        @Override public int addScroll(int key, int parent, @NonNull RectF bounds) {
            return idOrParent(add(key, parent, KIND_SCROLL, bounds, NO_PAINT_STYLE, null, FLAG_CLIP), parent);
        }

        @Override public void addImage(int key, int parent, @NonNull RectF bounds) {
            float iconMax = READER_ICON_MAX_DP * density;
            boolean icon = bounds.width() <= iconMax && bounds.height() <= iconMax;
            List<String> style = icon ? boxStyle(color(READER_ICON_COLOR, 1f), "", Math.min(bounds.width(), bounds.height()) / 4) : NO_PAINT_STYLE;
            add(key, parent, KIND_IMAGE, bounds, style, null, 0);
        }

        @Override public void addBlocked(int key, int parent, @NonNull RectF bounds) {
            add(key, parent, KIND_BLOCKED, bounds, NO_PAINT_STYLE, null, 0);
        }

        @Override public void addText(int key, int parent, @NonNull RectF bounds, @NonNull CharSequence text, boolean masked, @Nullable TextLook look) {
            if (text.length() == 0) {
                return;
            }
            boolean hidden = masked || masksText;
            String shown = hidden ? maskedText(cutText(text)) : cutText(text);
            boolean singleLine = look != null && look.isSingleLine();
            RectF placed = new RectF(bounds);
            if (singleLine) {
                // the same room a text view on one line gets, so that the player does not break the text
                float room = singleLineRoom(placed.width());
                placed.left -= roomBefore(look.getAlignment(), room);
                placed.right = placed.left + bounds.width() + room;
            }
            add(key, parent, KIND_TEXT, placed, textStyle(look, 0, bounds), shown, (singleLine ? 0 : FLAG_CLIP) | (hidden ? FLAG_MASKED : 0));
        }

        @Override public int addField(int key, int parent, @NonNull RectF bounds, int typedLength, boolean secret, @Nullable TextLook look) {
            String typed = null;
            int flags = FLAG_FIELD | FLAG_CLIP;
            if (secret || typedLength > 0) {
                typed = placeholders(secret ? SECRET_MASK_LENGTH : Math.min(typedLength, MAX_TEXT));
                flags |= FLAG_MASKED;
            }
            return idOrParent(add(key, parent, KIND_FIELD, bounds, textStyle(look, 4 * density, bounds), typed, flags), parent);
        }

        @Override public void addToggle(int key, int parent, @NonNull RectF bounds, boolean checked, boolean round) {
            List<String> style = boxStyle("", "", round ? bounds.height() / 2 : 3 * density);
            add(key, parent, KIND_FIELD, bounds, style, null, FLAG_FIELD | (checked ? FLAG_CHECKED : 0));
        }

        /**
         * The style of a box a reader adds, which shows no text.
         *
         * @param background its color as the player reads it, or an empty string for none
         * @param border its border as the player reads it, or an empty string for none
         * @param radiusPx the radius of its corners in pixels, 0 for none
         */
        @NonNull private List<String> boxStyle(@NonNull String background, @NonNull String border, float radiusPx) {
            List<String> style = new ArrayList<>(NO_PAINT_STYLE);
            style.set(0, background);
            style.set(2, border);
            style.set(3, radiusPx > 0 ? pixels(radiusPx) : "");
            return style;
        }

        /**
         * The style of a text or a field a reader adds. Its color can not be read, so it is a dark gray; without a look the
         * font size is taken from the height of the text's box.
         */
        @NonNull private List<String> textStyle(@Nullable TextLook look, float radiusPx, @NonNull RectF bounds) {
            List<String> style = boxStyle("", "", radiusPx);
            style.set(1, READER_TEXT_COLOR);
            style.set(4, pixels(look != null ? look.getSizePx() : Math.min(bounds.height() * 0.75f, 16 * density)));
            style.set(5, look != null ? String.valueOf(look.getWeight()) : "400");
            style.set(6, look != null ? look.getFamily() : "system-ui");
            style.set(7, look != null ? look.getAlignment() : "");
            style.set(10, look != null ? pixels(look.getLineHeightPx()) : "");
            return style;
        }
    }

    /** How far a scroll container is scrolled; a value type so that two reads of the same place are equal */
    private static final class ScrollOffset {
        final int x;
        final int y;

        ScrollOffset(int x, int y) {
            this.x = x;
            this.y = y;
        }

        @Override public boolean equals(Object other) {
            return other instanceof ScrollOffset && ((ScrollOffset) other).x == x && ((ScrollOffset) other).y == y;
        }

        @Override public int hashCode() {
            return 31 * x + y;
        }
    }

    /** The text of a view that is recorded as a box, as a node of its own where the text is drawn */
    private void addTextInside(@NonNull TextView source, @NonNull String text, int textColor, int maskedFlag, int parentId, float width, @NonNull List<List<Object>> scene) {
        if (scene.size() >= MAX_NODES) {
            return;
        }
        Layout layout = source.getLayout();
        float paddingLeft = source.getTotalPaddingLeft();
        float paddingTop = source.getTotalPaddingTop();
        float textWidth = Math.max(1, width - paddingLeft - source.getTotalPaddingRight());
        float textHeight = layout != null ? layout.getHeight() : source.getLineHeight();
        boolean singleLine = isSingleLine(source);
        if (singleLine) {
            float room = singleLineRoom(textWidth);
            paddingLeft -= roomBefore(source, room);
            textWidth += room;
        }

        List<Object> node = new ArrayList<>(10);
        node.add(extraNodeId(source, SLOT_TEXT));
        node.add(parentId);
        node.add(KIND_TEXT);
        node.add(Math.round(paddingLeft / density));
        node.add(Math.round(paddingTop / density));
        node.add(Math.round(textWidth / density));
        node.add(Math.round(textHeight / density));
        node.add(style(new Paint(), source, textColor, 1f, 0));
        node.add(text);
        node.add((singleLine ? 0 : FLAG_CLIP) | maskedFlag);
        scene.add(node);
    }

    /** The text a view shows, which is its text after what the view does to it, as turning it to capital letters */
    @Nullable private static CharSequence shownText(@NonNull TextView view) {
        CharSequence text = view.getText();
        if (text == null || view.getTransformationMethod() == null) {
            return text;
        }
        try {
            CharSequence shown = view.getTransformationMethod().getTransformation(text, view);
            return shown != null ? shown : text;
        } catch (RuntimeException e) {
            return text;
        }
    }

    /** Whether a text view shows its text on one line */
    private static boolean isSingleLine(@NonNull TextView view) {
        Layout layout = view.getLayout();
        return layout != null && layout.getLineCount() <= 1;
    }

    /**
     * The room a text on one line gets besides its measured width. The player draws it in another font, in which the
     * same text can be wider, and would otherwise break it into two lines.
     */
    float singleLineRoom(float width) {
        return width * 0.15f + 4 * density;
    }

    /** How much of the room of a text on one line goes before it, so that it stays where its alignment puts it */
    private static float roomBefore(@NonNull TextView view, float room) {
        return roomBefore(alignment(view), room);
    }

    /** How much of the room of a text on one line goes before it, for the alignment the player reads */
    static float roomBefore(@NonNull String alignment, float room) {
        if ("center".equals(alignment)) {
            return room / 2;
        }
        return "right".equals(alignment) || "end".equals(alignment) ? room : 0;
    }

    /** Whether a text view shows an icon beside its text */
    private static boolean hasCompoundDrawable(@NonNull TextView view) {
        for (Drawable drawable : view.getCompoundDrawables()) {
            if (drawable != null && drawable.getBounds().width() > 0 && drawable.getBounds().height() > 0) {
                return true;
            }
        }
        return false;
    }

    /** The icons a text view draws beside its text, as light boxes where the view draws them */
    private void addCompoundIcons(@NonNull TextView source, int parentId, float width, float height, @NonNull List<List<Object>> scene) {
        Drawable[] drawables = source.getCompoundDrawables();
        float verticalSpace = height - source.getCompoundPaddingTop() - source.getCompoundPaddingBottom();
        float horizontalSpace = width - source.getCompoundPaddingLeft() - source.getCompoundPaddingRight();
        for (int index = 0; index < drawables.length; index++) {
            Drawable drawable = drawables[index];
            if (drawable == null || scene.size() >= MAX_NODES) {
                continue;
            }
            float iconWidth = drawable.getBounds().width();
            float iconHeight = drawable.getBounds().height();
            if (iconWidth <= 0 || iconHeight <= 0) {
                continue;
            }

            float x;
            float y;
            if (index == 0 || index == 2) {
                x = index == 0 ? source.getPaddingLeft() : width - source.getPaddingRight() - iconWidth;
                y = source.getCompoundPaddingTop() + (verticalSpace - iconHeight) / 2;
            } else {
                x = source.getCompoundPaddingLeft() + (horizontalSpace - iconWidth) / 2;
                y = index == 1 ? source.getPaddingTop() : height - source.getPaddingBottom() - iconHeight;
            }

            Paint paint = new Paint();
            paint.hasColor = true;
            paint.color = 0x808080 | (Math.round(255 * 0.35f) << 24);
            paint.radius = Math.min(iconWidth, iconHeight) / 4;

            List<Object> node = new ArrayList<>(10);
            node.add(extraNodeId(source, SLOT_ICON + index));
            node.add(parentId);
            node.add(KIND_IMAGE);
            node.add(Math.round(x / density));
            node.add(Math.round(y / density));
            node.add(Math.round(iconWidth / density));
            node.add(Math.round(iconHeight / density));
            node.add(style(paint, null, 0, 1f, 0));
            node.add(null);
            node.add(0);
            scene.add(node);
        }
    }

    /** The box or the switch of a checkbox, a radio button or a switch that has a label next to it */
    private void addToggle(@NonNull CompoundButton button, int parentId, float width, float height, @NonNull List<List<Object>> scene) {
        if (scene.size() >= MAX_NODES) {
            return;
        }
        float size = Math.min(height, 24 * density);
        boolean isSwitch = classNameContains(button.getClass(), SWITCH_CLASS_NAMES);
        float toggleWidth = isSwitch ? size * 1.8f : size;
        boolean atEnd = isSwitch != (button.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
        float x = atEnd ? width - toggleWidth - button.getPaddingRight() : button.getPaddingLeft();

        Paint paint = new Paint();
        paint.radius = isSwitch ? size / 2 : 3 * density;
        List<Object> node = new ArrayList<>(10);
        node.add(extraNodeId(button, SLOT_TOGGLE));
        node.add(parentId);
        node.add(KIND_FIELD);
        node.add(Math.round(x / density));
        node.add(Math.round((height - size) / 2 / density));
        node.add(Math.round(toggleWidth / density));
        node.add(Math.round(size / density));
        node.add(style(paint, null, 0, 1f, 0));
        node.add(null);
        node.add(FLAG_FIELD | (button.isChecked() ? FLAG_CHECKED : 0));
        scene.add(node);
    }

    /** Whether an image is an icon, which is recorded as a box, rather than a picture */
    private boolean isIcon(@NonNull ImageView image, float width, float height) {
        if (image.getImageTintList() != null) {
            return true;
        }
        if (image.getDrawable().getClass().getSimpleName().contains("Vector")) {
            return true;
        }
        float small = 48 * density;
        return width <= small && height <= small;
    }

    /** [background, color, border, radius, fontSize, fontWeight, fontFamily, textAlign, opacity, shadow, lineHeight] */
    @NonNull private List<String> style(@NonNull Paint paint, @Nullable TextView textSource, int textColor, float alpha, float elevation) {
        String border = "";
        if (paint.hasBorder) {
            String borderColor = color(paint.borderColor, 1f);
            if (!borderColor.isEmpty()) {
                border = pixels(paint.borderWidth) + " solid " + borderColor;
            }
        }

        String shadow = "";
        if (elevation > 0) {
            shadow = "0px " + pixels(elevation / 2) + " " + pixels(elevation) + " rgba(0, 0, 0, 0.2)";
        }

        List<String> style = new ArrayList<>(11);
        style.add(paint.hasColor ? color(paint.color, 1f) : "");
        style.add(textSource != null ? color(textColor, 1f) : "");
        style.add(border);
        style.add(paint.radius > 0 ? pixels(paint.radius) : "");
        style.add(textSource != null ? pixels(textSource.getTextSize()) : "");
        style.add(textSource != null ? fontWeight(textSource.getTypeface()) : "");
        style.add(textSource != null ? fontFamily(textSource.getTypeface()) : "");
        style.add(textSource != null ? alignment(textSource) : "");
        style.add(alpha >= 0.999f ? "1" : String.format(Locale.US, "%.2f", alpha));
        style.add(shadow);
        style.add(textSource != null ? pixels(textSource.getLineHeight()) : "");
        return style;
    }

    /** The CSS font weight of a typeface */
    @NonNull private static String fontWeight(@Nullable Typeface typeface) {
        if (typeface == null) {
            return "400";
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            int weight = Math.max(100, Math.min(900, Math.round(typeface.getWeight() / 100f) * 100));
            return String.valueOf(weight);
        }
        return typeface.isBold() ? "700" : "400";
    }

    /** A generic family, never the name of a font the app ships */
    @NonNull private static String fontFamily(@Nullable Typeface typeface) {
        if (Typeface.MONOSPACE.equals(typeface)) {
            return "monospace";
        }
        if (Typeface.SERIF.equals(typeface)) {
            return "serif";
        }
        return "system-ui";
    }

    // The gravity is made absolute inside, so left and right are intended
    /** The CSS text alignment of a text view */
    @SuppressLint("RtlHardcoded") @NonNull private static String alignment(@NonNull TextView view) {
        switch (view.getTextAlignment()) {
            case View.TEXT_ALIGNMENT_CENTER:
                return "center";
            case View.TEXT_ALIGNMENT_TEXT_END:
            case View.TEXT_ALIGNMENT_VIEW_END:
                return "end";
            case View.TEXT_ALIGNMENT_TEXT_START:
            case View.TEXT_ALIGNMENT_VIEW_START:
                return "start";
            default:
                break;
        }

        int gravity = Gravity.getAbsoluteGravity(view.getGravity(), view.getLayoutDirection()) & Gravity.HORIZONTAL_GRAVITY_MASK;
        if (gravity == Gravity.CENTER_HORIZONTAL) {
            return "center";
        }
        if (gravity == Gravity.RIGHT) {
            return "right";
        }
        if (gravity == Gravity.LEFT) {
            return "left";
        }
        return "start";
    }

    // Backgrounds

    /** Gives a painted background the tint the view sets on it */
    private void applyBackgroundTint(@NonNull View view, @NonNull Paint paint) {
        if (!paint.hasColor) {
            return;
        }
        ColorStateList tint = view.getBackgroundTintList();
        if (tint != null) {
            paint.color = tint.getColorForState(view.getDrawableState(), tint.getDefaultColor());
        }
    }

    /** Reads the color, the corner radius and the border a drawable paints, through the drawables that wrap it */
    private void readPaint(@Nullable Drawable drawable, @NonNull View view, @NonNull Paint paint, int depth) {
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
    private void readGradient(@NonNull GradientDrawable drawable, @NonNull View view, @NonNull Paint paint) {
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
    private static void setColor(@NonNull Paint paint, int color) {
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
    private void readPaintByDrawing(@NonNull Drawable drawable, @NonNull View view, @NonNull Paint paint) {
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
