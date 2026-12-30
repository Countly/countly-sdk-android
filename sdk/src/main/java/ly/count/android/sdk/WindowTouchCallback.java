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

/**
 * The callback a window hands its input to, put in front of the one it had: it shows each touch to a listener and passes
 * every call on unchanged
 */
final class WindowTouchCallback implements Window.Callback {
    /** Sees the touches of a window */
    interface TouchListener {
        /**
         * A touch reached the window, before the app handles it
         *
         * @param event the touch, which the listener must not change
         */
        void onTouch(@NonNull MotionEvent event);
    }

    private final Window.Callback original;
    private final TouchListener listener;

    /**
     * @param original the callback the window had, which gets every call
     * @param listener sees each touch first
     */
    WindowTouchCallback(@NonNull Window.Callback original, @NonNull TouchListener listener) {
        this.original = original;
        this.listener = listener;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event != null) {
            listener.onTouch(event);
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
