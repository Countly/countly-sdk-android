package ly.count.android.sdk.sessionreplay;

import android.content.Context;
import android.graphics.Point;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.CompoundButton;
import android.widget.EditText;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import ly.count.android.sdk.sessionreplay.internal.ContentReader;
import ly.count.android.sdk.sessionreplay.internal.ContentReaders;
import ly.count.android.sdk.sessionreplay.internal.ContentScene;
import ly.count.android.sdk.sessionreplay.internal.TextLook;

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
    /** The box is the on screen keyboard, so that it is not drawn as a part of the app kept out of the recording */
    static final int FLAG_KEYBOARD = 32;
    /** The box stands for a whole screen the project does not record */
    static final int FLAG_HIDDEN_SCREEN = 2048;
    /** What was sensitive in the text is there as its kind, as "[email]" */
    static final int FLAG_SENSITIVE = 4096;
    /** Only the start or the end of the text shows */
    static final int FLAG_PART = 8192;

    static final int MAX_NODES = 1500;
    static final int MAX_TEXT = 300;
    /** A field that holds a secret is recorded with this many placeholders whatever its length */
    static final int SECRET_MASK_LENGTH = 8;
    /** Views this far outside the visible area are still read, so a scroll does not uncover blanks between two reads */
    private static final float CULL_BAND_DP = 100f;

    static final int NODE_ID = 0;
    static final int NODE_PARENT = 1;
    static final int NODE_KIND = 2;
    static final int NODE_LEFT = 3;
    static final int NODE_STYLE = 7;
    static final int NODE_TEXT = 8;
    static final int NODE_FLAGS = 9;

    /** A read of a view another toolkit draws that takes longer than this is done less often, and twice as long still less */
    private static final float SLOW_READ_MS = 8f;
    private static final long SLOW_READ_PAUSE_MS = 500;
    /** How long what such a view shows is held back for the color behind it, so that it is not shown on the color of the window first */
    long backdropWaitMs = 500;
    /** The outline of a control a reader adds, whose own colors can not be read */
    static final int READER_OUTLINE_COLOR = 0x66808080;
    /** An icon a reader adds is a light box, as the icons of views are */
    static final int READER_ICON_COLOR = 0x59808080;
    static final float READER_ICON_MAX_DP = 48f;
    /** The color of a text a reader adds, whose own color can not be read */
    static final String READER_TEXT_COLOR = "rgb(32, 33, 36)";
    /** The same on a dark color */
    static final String READER_TEXT_COLOR_ON_DARK = "rgb(232, 234, 237)";

    static final List<String> NO_PAINT_STYLE = Collections.unmodifiableList(Arrays.asList("", "", "", "", "", "", "", "", "1", "", ""));

    /** What is hidden of the texts of every screen, one of the values of {@link SessionReplayHiddenScreens} */
    int hidesEverywhere = SessionReplayHiddenScreens.NOTHING;
    /** Where a part of a text shows, it is the end */
    boolean showsEnd;
    private final SessionReplaySensitiveTexts sensitiveTexts = new SessionReplaySensitiveTexts();
    /** What the project hides on the screen shown now, one of the values of {@link SessionReplayHiddenScreens} */
    int hides = SessionReplayHiddenScreens.NOTHING;
    /** What is hidden of the texts where the view being read is */
    private int hidesHere;
    /** Whether what is read is in a view that shows one page at a time, where nothing outside the clip is read */
    private boolean inPages;
    private final Object hiddenScreenKey = new Object();

    /**
     * Hides the texts the settings ask to hide.
     *
     * @param settings the settings that apply from now on
     * @return true when they hide something that was not hidden before
     */
    boolean followTextSettings(@NonNull SessionReplaySettings settings) {
        int hidesFromNow = settings.hidesEverywhere();
        boolean showsOther = hidesEverywhere < SessionReplayHiddenScreens.TEXT && settings.showsParts() && showsEnd != settings.showsEnd;
        boolean hidesMore = hidesFromNow > hidesEverywhere || showsOther;
        hidesEverywhere = hidesFromNow;
        showsEnd = settings.showsEnd;
        return hidesMore;
    }

    /** What is hidden of the texts of the screen shown now, one of the values of {@link SessionReplayHiddenScreens} */
    int hidesOfTexts() {
        return Math.max(hidesEverywhere, hides);
    }

    /** The same of a text the app marked as shown: what is hidden everywhere no longer is, but for what is sensitive */
    int hidesOfShownTexts() {
        return Math.max(Math.min(hidesEverywhere, SessionReplayHiddenScreens.SENSITIVE), hides);
    }

    private final Map<Object, Integer> ids = new WeakHashMap<>();
    private final Map<View, int[]> extraIds = new WeakHashMap<>();
    final Map<View, Map<Integer, Integer>> readerIds = new WeakHashMap<>();
    private final Map<View, ReadState> readStates = new WeakHashMap<>();
    private final SessionReplayBackgrounds backgrounds = new SessionReplayBackgrounds();
    private final SessionReplayInnerNodes innerNodes = new SessionReplayInnerNodes(this);
    private final SessionReplaySampledPaint sampledPaint = new SessionReplaySampledPaint();
    private final SessionReplaySceneDiff sceneDiff = new SessionReplaySceneDiff();
    private final SessionReplayHeldLooks heldLooks = new SessionReplayHeldLooks();
    private final SessionReplayCodeCells codeCells = new SessionReplayCodeCells();
    private static final long MENU_OPENS_MS = 1000;
    /** When a finger was last on something hidden, in milliseconds */
    long hiddenTouchAt = Long.MIN_VALUE / 2;
    /** The windows seen, and whether each is a menu of something hidden */
    private final Map<View, Boolean> menus = new WeakHashMap<>();
    @Nullable private View readRoot;
    private final int[] location = new int[2];
    int nextId = 1;
    private double captureMs;
    float density = 1f;

    // Marking views

    // Screen

    // Reading the screen

    /**
     * Reads the given windows, lowest first.
     *
     * @return the frame, or an empty list when nothing changed since the read before
     */
    @NonNull List<Object> captureFrame(@NonNull List<View> roots, boolean keyframe, long timestamp) {
        if (roots.isEmpty()) {
            return Collections.emptyList();
        }

        long started = SystemClock.elapsedRealtimeNanos();
        Context context = roots.get(0).getContext();
        density = context.getResources().getDisplayMetrics().density;
        Point screenPx = SessionReplayScreen.sizePx(context);
        heldLooks.begin();
        int width = Math.round(screenPx.x / density);
        int height = Math.round(screenPx.y / density);
        boolean hidden = hides == SessionReplayHiddenScreens.ALL;
        List<List<Object>> scene = hidden ? hiddenScene(width, height) : heldLooks.hold(readScene(roots, screenPx, timestamp), sceneDiff.sentScene());
        List<Object> frame = sceneDiff.frameOf(scene, keyframe, timestamp, width, height);
        sampledPaint.end(!frame.isEmpty());
        captureMs += (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;
        return frame;
    }

    /** A screen that is not recorded: one box in its place */
    @NonNull private List<List<Object>> hiddenScene(int width, int height) {
        List<List<Object>> scene = new ArrayList<>();
        scene.add(new ArrayList<>(Arrays.<Object>asList(nodeIdForObject(hiddenScreenKey), 0, KIND_BLOCKED, 0, 0, width, height, NO_PAINT_STYLE, null, FLAG_HIDDEN_SCREEN)));
        return scene;
    }

    /**
     * A whole frame that shows a screen that is not recorded.
     *
     * @param timestamp when, in milliseconds
     * @param width the width of the screen in dp
     * @param height the height of the screen in dp
     * @return the frame
     */
    @NonNull List<Object> hiddenFrame(long timestamp, int width, int height) {
        return new ArrayList<>(Arrays.<Object>asList(timestamp, 1, width, height, hiddenScene(width, height), new ArrayList<Integer>()));
    }

    /** Reads every window into one scene, with a secure window as one blocked box and the keyboard on top */
    @NonNull private List<List<Object>> readScene(@NonNull List<View> roots, @NonNull Point screenPx, long timestamp) {
        List<List<Object>> scene = new ArrayList<>();
        RectF screenRect = new RectF(0, 0, screenPx.x, screenPx.y);
        sampledPaint.begin();
        hidesHere = hidesOfTexts();
        inPages = false;
        sensitiveTexts.begin();
        codeCells.read(roots);
        boolean isSecure = false;
        for (View root : roots) {
            root.getLocationOnScreen(location);
            float rootLeft = root.getLeft() + root.getTranslationX();
            float rootTop = root.getTop() + root.getTranslationY();
            // a dialog or a menu over a screen the app keeps out of screenshots is part of what it shows
            isSecure = SessionReplayViewKinds.isSecureWindow(root) || isSecure && !SessionReplayViewKinds.isActivityWindow(root);
            if (isSecure) {
                innerNodes.addBlockedWindow(root, location[0], location[1], scene);
                continue;
            }
            sampledPaint.enter(root);
            readRoot = root;
            visit(root, 0, location[0] - rootLeft, location[1] - rootTop, offsetRect(screenRect, rootLeft - location[0], rootTop - location[1]), isMenuOfHidden(root, timestamp), scene);
        }
        innerNodes.addKeyboard(roots.get(roots.size() - 1), screenPx, scene);
        codeCells.hideIn(scene);
        if (hidesOfTexts() != SessionReplayHiddenScreens.NOTHING) {
            sensitiveTexts.hideInScene(scene, showsEnd);
        }
        return scene;
    }

    /** Whether a window is a menu that came up right after a touch on something hidden */
    private boolean isMenuOfHidden(@NonNull View root, long now) {
        Boolean known = menus.get(root);
        if (known == null) {
            known = SessionReplayViewKinds.isPopup(root) && now - hiddenTouchAt < MENU_OPENS_MS;
            menus.put(root, known);
        }
        return known;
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
            if (id != null && sceneDiff.wasSent(id)) {
                return id;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return 0;
    }

    /** The node ID of a view or other object, the same one every frame */
    int nodeIdForObject(@NonNull Object object) {
        Integer id = ids.get(object);
        if (id == null) {
            id = nextId++;
            ids.put(object, id);
        }
        return id;
    }

    /** The id of a node a view is recorded as besides its own, as the text inside a box with a background */
    int extraNodeId(@NonNull View view, int slot) {
        int[] slots = extraIds.get(view);
        if (slots == null) {
            slots = new int[SessionReplayInnerNodes.SLOT_COUNT];
            extraIds.put(view, slots);
        }
        if (slots[slot] == 0) {
            slots[slot] = nextId++;
        }
        return slots[slot];
    }

    /** A length as the player reads it, in dp with "px" after it */
    @NonNull String pixels(float valuePx) {
        return SessionReplayStyles.pixels(valuePx, density);
    }

    /** A copy of the rectangle moved by the given distance */
    @NonNull private static RectF offsetRect(@NonNull RectF rect, float dx, float dy) {
        RectF moved = new RectF(rect);
        moved.offset(dx, dy);
        return moved;
    }

    /** Reads a view and the views it holds, and notes what is masked or blocked, whose look is held */
    private void visit(@NonNull View view, int parentId, float offsetX, float offsetY, @NonNull RectF clip, boolean maskedAbove, @NonNull List<List<Object>> scene) {
        int first = scene.size();
        int hidesAround = hidesHere;
        if ((SessionReplayMarks.marksOf(view) & SessionReplayMarks.MARK_SHOWN) != 0) {
            hidesHere = hidesOfShownTexts();
        }
        readView(view, parentId, offsetX, offsetY, clip, maskedAbove, scene);
        hidesHere = hidesAround;
        if (scene.size() > first && SessionReplayMarks.isHidden(view)) {
            heldLooks.hide(scene, first);
        }
    }

    /** Reads a view and the views it holds into nodes of the scene, within the clip of the views above it */
    private void readView(@NonNull View view, int parentId, float offsetX, float offsetY, @NonNull RectF clip, boolean maskedAbove, @NonNull List<List<Object>> scene) {
        if (!isShown(view, scene)) {
            return;
        }
        // a view is read where it is drawn now: its place in the layout moved by its translation
        float left = view.getLeft() + view.getTranslationX();
        float top = view.getTop() + view.getTranslationY();
        if (isOutside(clip, left, top, view.getWidth(), view.getHeight())) {
            return;
        }

        int viewMarks = SessionReplayMarks.marksOf(view);
        // (a view of the app's own that is typed in shows what is typed as its texts)
        boolean isTypedIn = !(view instanceof EditText) && ContentReaders.readerFor(view.getClass()) == null && view.onCheckIsTextEditor();
        boolean masked = maskedAbove || isTypedIn || (viewMarks & SessionReplayMarks.MARK_MASKED) != 0;
        SessionReplayPaint paint = backgrounds.read(view);
        if (readRoot != null && (viewMarks & SessionReplayMarks.MARK_BLOCKED) == 0) {
            sampledPaint.consider(view, readRoot, paint, density);
        }
        SessionReplayViewRead read = SessionReplayViewRead.of(view, viewMarks, masked ? SessionReplayHiddenScreens.TEXT : hidesHere, paint, density);
        read.left = left;
        read.top = top;
        if (read.typedSource != null && hidesHere < SessionReplayHiddenScreens.TEXT) {
            sensitiveTexts.noteTyped(read.typedSource.getText(), SessionReplayMarks.typedHintOf(read.typedSource));
        }
        if (!read.isEmitted(parentId, view.getAlpha())) {
            visitChildren(view, read, parentId, offsetX + left, offsetY + top, clip, masked, scene);
            return;
        }
        int nodeId = emit(view, read, parentId, offsetX + left, offsetY + top, masked, scene);
        // children of a scroll container are placed in its content, and its node carries how far it is scrolled
        boolean scrolls = read.kind == KIND_SCROLL;
        visitChildren(view, read, nodeId, scrolls ? view.getScrollX() : 0, scrolls ? view.getScrollY() : 0, clip, masked, scene);
    }

    /** Whether a view is shown and the scene has room for it */
    private static boolean isShown(@NonNull View view, @NonNull List<List<Object>> scene) {
        return scene.size() < MAX_NODES && view.getVisibility() == View.VISIBLE && view.getAlpha() >= 0.01f && view.getWidth() > 0 && view.getHeight() > 0;
    }

    /**
     * Reads the views a view group holds, within the clip it gives them. A leaf view holds none that are read.
     *
     * @param baseX where the children are placed across, before the scroll of the view is taken off
     * @param baseY where the children are placed down, before the scroll of the view is taken off
     * @param clip the clip of the views above the view
     */
    private void visitChildren(@NonNull View view, @NonNull SessionReplayViewRead read, int nodeId, float baseX, float baseY, @NonNull RectF clip, boolean masked,
        @NonNull List<List<Object>> scene) {
        if (read.leaf || !(view instanceof ViewGroup)) {
            return;
        }
        float scrollX = view.getScrollX();
        float scrollY = view.getScrollY();
        RectF childClip = offsetRect(clip, scrollX - read.left, scrollY - read.top);
        if (read.clips() && !childClip.intersect(scrollX, scrollY, scrollX + read.width, scrollY + read.height)) {
            return;
        }
        boolean inPagesAround = inPages;
        inPages |= SessionReplayViewKinds.showsPages(view);
        ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++) {
            View child = group.getChildAt(index);
            // a view group can name the views of another window as its own, which are read in that window
            if (child != null && child.getParent() == group) {
                visit(child, nodeId, baseX - scrollX, baseY - scrollY, childClip, masked, scene);
            }
        }
        inPages = inPagesAround;
    }

    /** Whether a view lies far enough outside the visible area to be left out: in pages, a view there is on one the user has not seen */
    private boolean isOutside(@NonNull RectF clip, float left, float top, float width, float height) {
        float band = inPages ? -1 : CULL_BAND_DP * density;
        return left > clip.right + band || left + width < clip.left - band || top > clip.bottom + band || top + height < clip.top - band;
    }

    /**
     * Adds the node of a view, with what is drawn inside it: the text and the toggle of a box, its icons, and what
     * another toolkit draws in it.
     *
     * @return the ID of the node
     */
    private int emit(@NonNull View view, @NonNull SessionReplayViewRead read, int parentId, float x, float y, boolean masked, @NonNull List<List<Object>> scene) {
        boolean inlineText = read.text != null && !read.splitText;
        float alpha = view.getAlpha();
        List<String> style = SessionReplayStyles.style(read.paint, inlineText ? read.textSource : null, read.textColor, alpha, read.hasPaint() ? view.getElevation() : 0, density);

        int nodeId = nodeIdForObject(view);
        float nodeX = x + read.insetLeft;
        float nodeY = y + read.insetTop;
        float nodeWidth = read.width;
        if (read.kind == KIND_TEXT && read.textSource != null && SessionReplayTexts.isSingleLine(read.textSource)) {
            float room = singleLineRoom(read.width);
            nodeX -= SessionReplayTexts.roomBefore(read.textSource, room);
            nodeWidth += room;
        }
        List<Object> node = new ArrayList<>(11);
        node.add(nodeId);
        node.add(parentId);
        node.add(read.kind);
        node.add(Math.round(nodeX / density));
        node.add(Math.round(nodeY / density));
        node.add(Math.round(nodeWidth / density));
        node.add(Math.round(read.height / density));
        node.add(style);
        node.add(inlineText ? read.text : null);
        node.add(read.flags);
        if (read.kind == KIND_SCROLL) {
            node.add(new ScrollOffset(Math.round(view.getScrollX() / density), Math.round(view.getScrollY() / density)));
        }
        scene.add(node);
        addInside(view, read, node, masked, scene);
        return nodeId;
    }

    /** Adds what a view draws inside its node: the text and the toggle of a box, its icons, and what another toolkit draws in it */
    private void addInside(@NonNull View view, @NonNull SessionReplayViewRead read, @NonNull List<Object> node, boolean masked, @NonNull List<List<Object>> scene) {
        int nodeId = (Integer) node.get(NODE_ID);
        if (read.toggle && read.splitText) {
            innerNodes.addToggle((CompoundButton) view, nodeId, read.width, read.height, scene);
        }
        if (read.splitText && read.textSource != null && read.text != null) {
            innerNodes.addTextInside(read.textSource, read.text, read.textColor, read.flags & (FLAG_MASKED | FLAG_PART), nodeId, read.width, scene);
        }
        if (read.hasIcons() && read.iconSource != null) {
            innerNodes.addCompoundIcons(read.iconSource, nodeId, read.width, read.height, scene);
        }
        if (read.reader != null) {
            readContent(read.reader, view, node, masked, scene);
        }
    }

    /**
     * What is kept of a view another toolkit draws between reads of the screen, so that it is read again only after its
     * window drew, as nothing it shows changes without a draw.
     */
    private static final class ReadState implements ViewTreeObserver.OnDrawListener, View.OnAttachStateChangeListener {
        boolean drawn = true;
        boolean failed;
        int hides;
        int hidesOfShown;
        boolean dark;
        boolean backdropWaits;
        final long since = SystemClock.uptimeMillis();
        long readAfter;
        final SessionReplayBackdrop backdrop = new SessionReplayBackdrop();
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
     * Adds what a view another toolkit draws shows, read by its reader. A view whose window has not drawn since it was
     * read is not read again, and a reader that reads slowly is asked less often.
     */
    private void readContent(@NonNull ContentReader reader, @NonNull View view, @NonNull List<Object> viewNode, boolean masked, @NonNull List<List<Object>> scene) {
        ReadState state = readStateOf(view);
        if (state.failed) {
            viewNode.set(NODE_KIND, KIND_BLOCKED);
            return;
        }
        paintBackdrop(view, viewNode, state);
        long now = SystemClock.uptimeMillis();
        if (!state.backdrop.isAnswered() && now - state.since < backdropWaitMs) {
            return;
        }
        boolean dark = state.backdrop.isDark();
        int[] hidden = masked ? new int[] { SessionReplayHiddenScreens.TEXT, SessionReplayHiddenScreens.TEXT } : new int[] { hidesHere, Math.min(hidesHere, hidesOfShownTexts()) };
        if (state.nodes != null && state.hides == hidden[0] && state.hidesOfShown == hidden[1] && state.dark == dark && (!state.drawn || now < state.readAfter)) {
            addKeptNodes(state.nodes, scene);
            return;
        }
        readAgain(reader, view, viewNode, hidden, dark, state, scene);
    }

    /** The state of the reads of a view, which starts to follow the draws of its window at the first read */
    @NonNull private ReadState readStateOf(@NonNull View view) {
        ReadState state = readStates.get(view);
        if (state == null) {
            state = new ReadState();
            readStates.put(view, state);
            state.watch(view);
        }
        return state;
    }

    /** Gives the node of a view the color it paints behind its content, when one was read and the view paints none it says */
    private void paintBackdrop(@NonNull View view, @NonNull List<Object> viewNode, @NonNull ReadState state) {
        state.backdropWaits = state.backdrop.refresh(view, state.drawn || state.backdropWaits);
        @SuppressWarnings("unchecked") List<String> viewStyle = (List<String>) viewNode.get(NODE_STYLE);
        if (state.backdrop.hasColor() && viewStyle.get(0).isEmpty()) {
            viewStyle.set(0, SessionReplayStyles.color(state.backdrop.color(), 1f));
        }
    }

    /** Adds the nodes read the last time, as long as the scene has room */
    private static void addKeptNodes(@NonNull List<List<Object>> nodes, @NonNull List<List<Object>> scene) {
        for (List<Object> node : nodes) {
            if (scene.size() >= MAX_NODES) {
                return;
            }
            scene.add(node);
        }
    }

    /**
     * Reads a view through its reader and keeps what it added. A reader that fails is not asked again.
     *
     * @param hidden what is hidden of its texts, then of those its markers show
     * @param dark whether the view paints a dark color
     */
    private void readAgain(@NonNull ContentReader reader, @NonNull View view, @NonNull List<Object> viewNode, @NonNull int[] hidden, boolean dark, @NonNull ReadState state,
        @NonNull List<List<Object>> scene) {
        state.drawn = false;
        int before = scene.size();
        long started = SystemClock.elapsedRealtimeNanos();
        ReaderScene readerScene = new ReaderScene(view, (Integer) viewNode.get(NODE_ID), hidden, dark, scene);
        try {
            reader.read(view, readerScene);
            readerIds.put(view, readerScene.keptIds);
            state.nodes = new ArrayList<>(scene.subList(before, scene.size()));
            state.hides = hidden[0];
            state.hidesOfShown = hidden[1];
            state.dark = dark;
            float tookMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000f;
            state.readAfter = tookMs > SLOW_READ_MS ? SystemClock.uptimeMillis() + (tookMs > 2 * SLOW_READ_MS ? 2 : 1) * SLOW_READ_PAUSE_MS : 0;
        } catch (RuntimeException e) {
            scene.subList(before, scene.size()).clear();
            viewNode.set(NODE_KIND, KIND_BLOCKED);
            state.failed = true;
            state.nodes = null;
        }
    }

    /** Where a {@link ContentReader} adds what a view shows, under the rules every other view is read by */
    private final class ReaderScene implements ContentScene {
        @NonNull private final List<List<Object>> scene;
        @NonNull private final Map<Integer, Integer> earlierIds;
        @NonNull final Map<Integer, Integer> keptIds = new HashMap<>();
        @NonNull private final Set<Integer> addedKeys = new HashSet<>();
        @NonNull private final Map<Integer, RectF> boundsOfNode = new HashMap<>();
        private final int viewNodeId;
        private final int[] hidden;
        private final boolean onDark;

        ReaderScene(@NonNull View view, int viewNodeId, @NonNull int[] hidden, boolean onDark, @NonNull List<List<Object>> scene) {
            this.onDark = onDark;
            Map<Integer, Integer> earlier = readerIds.get(view);
            this.earlierIds = earlier != null ? earlier : Collections.<Integer, Integer>emptyMap();
            this.viewNodeId = viewNodeId;
            this.hidden = hidden;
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
         * @return the node, or an empty list when the scene is full or the parent is not a node of this read
         */
        @NonNull private List<Object> add(int key, int parent, int kind, @NonNull RectF bounds, @NonNull List<String> style, @Nullable String text, int flags) {
            int parentId = parent == VIEW ? viewNodeId : parent;
            RectF parentBounds = boundsOfNode.get(parentId);
            if (isFull() || parentBounds == null || bounds.width() <= 0 || bounds.height() <= 0 || !addedKeys.add(key)) {
                return Collections.emptyList();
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
        private int idOrParent(@NonNull List<Object> node, int parent) {
            return node.isEmpty() ? parent : (Integer) node.get(NODE_ID);
        }

        @Override public int addContainer(int key, int parent, @NonNull RectF bounds, boolean clips) {
            return idOrParent(add(key, parent, KIND_SURFACE, bounds, NO_PAINT_STYLE, null, clips ? FLAG_CLIP : 0), parent);
        }

        @Override public int addButton(int key, int parent, @NonNull RectF bounds) {
            String outline = pixels(density) + " solid " + SessionReplayStyles.color(READER_OUTLINE_COLOR, 1f);
            return idOrParent(add(key, parent, KIND_BUTTON, bounds, boxStyle("", outline, Math.min(bounds.height() / 2, 8 * density)), null, 0), parent);
        }

        @Override public int addScroll(int key, int parent, @NonNull RectF bounds) {
            return idOrParent(add(key, parent, KIND_SCROLL, bounds, NO_PAINT_STYLE, null, FLAG_CLIP), parent);
        }

        @Override public void addImage(int key, int parent, @NonNull RectF bounds) {
            float iconMax = READER_ICON_MAX_DP * density;
            boolean icon = bounds.width() <= iconMax && bounds.height() <= iconMax;
            List<String> style = icon ? boxStyle(SessionReplayStyles.color(READER_ICON_COLOR, 1f), "", Math.min(bounds.width(), bounds.height()) / 4) : NO_PAINT_STYLE;
            add(key, parent, KIND_IMAGE, bounds, style, null, 0);
        }

        @Override public void addBlocked(int key, int parent, @NonNull RectF bounds) {
            add(key, parent, KIND_BLOCKED, bounds, NO_PAINT_STYLE, null, 0);
        }

        @Override public void addText(int key, int parent, @NonNull RectF bounds, @NonNull CharSequence text, boolean masked, boolean shown, @Nullable TextLook look) {
            if (text.length() == 0) {
                return;
            }
            int hides = masked ? SessionReplayHiddenScreens.TEXT : hidden[shown ? 1 : 0];
            boolean isMasked = hides >= SessionReplayHiddenScreens.TEXT;
            String drawn = isMasked ? SessionReplayTexts.maskedText(SessionReplayTexts.cutText(text)) : SessionReplayTexts.cutText(text);
            boolean singleLine = look != null && look.isSingleLine();
            RectF placed = new RectF(bounds);
            if (singleLine) {
                // the same room a text view on one line gets, so that the player does not break the text
                float room = singleLineRoom(placed.width());
                placed.left -= SessionReplayTexts.roomBefore(look.getAlignment(), room);
                placed.right = placed.left + bounds.width() + room;
            }
            add(key, parent, KIND_TEXT, placed, textStyle(look, 0, bounds), drawn, (singleLine ? 0 : FLAG_CLIP) | SessionReplayViewRead.flagOf(hides));
        }

        @Override public int addField(int key, int parent, @NonNull RectF bounds, int typedLength, boolean secret, @Nullable TextLook look) {
            String typed = null;
            int flags = FLAG_FIELD | FLAG_CLIP;
            if (secret || typedLength > 0) {
                typed = SessionReplayTexts.placeholders(secret ? SECRET_MASK_LENGTH : Math.min(typedLength, MAX_TEXT));
                flags |= FLAG_MASKED;
            }
            return idOrParent(add(key, parent, KIND_FIELD, bounds, textStyle(look, 4 * density, bounds), typed, flags), parent);
        }

        @Override public void noteTyped(@NonNull CharSequence typed) {
            sensitiveTexts.noteTyped(typed, "");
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
            style.set(1, onDark ? READER_TEXT_COLOR_ON_DARK : READER_TEXT_COLOR);
            style.set(4, pixels(look != null ? look.getSizePx() : Math.min(bounds.height() * 0.75f, 16 * density)));
            style.set(5, look != null ? String.valueOf(look.getWeight()) : "400");
            style.set(6, look != null ? look.getFamily() : "system-ui");
            style.set(7, look != null ? look.getAlignment() : "");
            style.set(10, look != null ? pixels(look.getLineHeightPx()) : "");
            return style;
        }
    }

    /**
     * The room a text on one line gets besides its measured width. The player draws it in another font, in which the
     * same text can be wider, and would otherwise break it into two lines.
     */
    float singleLineRoom(float width) {
        return width * 0.15f + 4 * density;
    }

    /** How far a scroll container is scrolled; a value type so that two reads of the same place are equal */
    static final class ScrollOffset {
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
}
