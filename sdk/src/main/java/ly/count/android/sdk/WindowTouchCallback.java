package ly.count.android.sdk;

import android.os.Build;
import android.view.ActionMode;
import android.view.KeyEvent;
import android.view.KeyboardShortcutGroup;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The callback a window hands its input to, put in front of the app's own one: it shows each touch to the listeners
 * that follow the window and passes every call on unchanged. It stays in front once put there, so that a listener can
 * come and go without the window's callbacks changing again.
 */
final class WindowTouchCallback implements Window.Callback {
    /** Something that follows the touches of a window */
    interface TouchListener {
        /**
         * A touch reached the window, before the app handles it.
         *
         * @param event the touch
         * @param window the window
         */
        void onTouch(@NonNull MotionEvent event, @NonNull Window window);
    }

    private final Window.Callback original;
    private final Window window;
    private final List<TouchListener> listeners = new CopyOnWriteArrayList<>();

    /** Wraps the callback a window had */
    private WindowTouchCallback(@NonNull Window.Callback original, @NonNull Window window) {
        this.original = original;
        this.window = window;
    }

    /**
     * Lets a listener follow the touches of a window. The window keeps one such callback, which earlier listeners
     * share.
     *
     * @param window the window
     * @param listener the listener
     * @return false when the window has no callback to put this one in front of
     */
    static boolean watch(@NonNull Window window, @NonNull TouchListener listener) {
        Window.Callback current = window.getCallback();
        if (current == null) {
            return false;
        }
        WindowTouchCallback callback;
        if (current instanceof WindowTouchCallback) {
            callback = (WindowTouchCallback) current;
        } else {
            callback = new WindowTouchCallback(current, window);
            window.setCallback(callback);
        }
        if (!callback.listeners.contains(listener)) {
            callback.listeners.add(listener);
        }
        return true;
    }

    /**
     * Stops a listener following the touches of a window. The callback stays in front of the app's one and passes
     * calls on.
     *
     * @param window the window
     * @param listener the listener
     */
    static void unwatch(@NonNull Window window, @NonNull TouchListener listener) {
        Window.Callback current = window.getCallback();
        if (current instanceof WindowTouchCallback) {
            ((WindowTouchCallback) current).listeners.remove(listener);
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event != null) {
            for (TouchListener listener : listeners) {
                listener.onTouch(event, window);
            }
        }
        return original.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return original.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchKeyShortcutEvent(KeyEvent event) {
        return original.dispatchKeyShortcutEvent(event);
    }

    @Override public boolean dispatchTrackballEvent(MotionEvent event) {
        return original.dispatchTrackballEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return original.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) {
        return original.dispatchPopulateAccessibilityEvent(event);
    }

    @Nullable @Override public View onCreatePanelView(int featureId) {
        return original.onCreatePanelView(featureId);
    }

    @Override public boolean onCreatePanelMenu(int featureId, @NonNull Menu menu) {
        return original.onCreatePanelMenu(featureId, menu);
    }

    @Override public boolean onPreparePanel(int featureId, @Nullable View view, @NonNull Menu menu) {
        return original.onPreparePanel(featureId, view, menu);
    }

    @Override public boolean onMenuOpened(int featureId, @NonNull Menu menu) {
        return original.onMenuOpened(featureId, menu);
    }

    @Override public boolean onMenuItemSelected(int featureId, @NonNull MenuItem item) {
        return original.onMenuItemSelected(featureId, item);
    }

    @Override public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) {
        original.onWindowAttributesChanged(attrs);
    }

    @Override public void onContentChanged() {
        original.onContentChanged();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        original.onWindowFocusChanged(hasFocus);
    }

    @Override public void onAttachedToWindow() {
        original.onAttachedToWindow();
    }

    @Override public void onDetachedFromWindow() {
        original.onDetachedFromWindow();
    }

    @Override public void onPanelClosed(int featureId, @NonNull Menu menu) {
        original.onPanelClosed(featureId, menu);
    }

    @Override public boolean onSearchRequested() {
        return original.onSearchRequested();
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @Override public boolean onSearchRequested(SearchEvent searchEvent) {
        return original.onSearchRequested(searchEvent);
    }

    @Nullable @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) {
        return original.onWindowStartingActionMode(callback);
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @Nullable @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) {
        return original.onWindowStartingActionMode(callback, type);
    }

    @Override public void onActionModeStarted(ActionMode mode) {
        original.onActionModeStarted(mode);
    }

    @Override public void onActionModeFinished(ActionMode mode) {
        original.onActionModeFinished(mode);
    }

    @RequiresApi(Build.VERSION_CODES.N)
    @Override public void onProvideKeyboardShortcuts(List<KeyboardShortcutGroup> data, @Nullable Menu menu, int deviceId) {
        original.onProvideKeyboardShortcuts(data, menu, deviceId);
    }

    @RequiresApi(Build.VERSION_CODES.O)
    @Override public void onPointerCaptureChanged(boolean hasCapture) {
        original.onPointerCaptureChanged(hasCapture);
    }
}
