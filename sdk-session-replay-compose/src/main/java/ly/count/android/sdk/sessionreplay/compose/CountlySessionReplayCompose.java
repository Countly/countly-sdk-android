package ly.count.android.sdk.sessionreplay.compose;

import androidx.annotation.NonNull;
import androidx.compose.ui.Modifier;
import ly.count.android.sdk.sessionreplay.compose.internal.ComposeMarks;

/**
 * Hides parts of a Jetpack Compose screen in Session Replay recordings, as maskView and blockView do for views. Adding
 * this library is enough for Compose screens to be recorded; these markers only hide what the app chooses.
 * <p>
 * In Kotlin: {@code Text(name, modifier = Modifier.then(CountlySessionReplayCompose.countlyMask()))}
 */
public final class CountlySessionReplayCompose {
    /** Holds only static methods */
    private CountlySessionReplayCompose() {
    }

    /**
     * Masks the texts of a composable and of everything inside it: each character is recorded as '*'. Where the
     * composable is and how large it is are still recorded.
     *
     * @return the modifier to add to the composable's modifier
     */
    @NonNull public static Modifier countlyMask() {
        return ComposeMarks.MASK;
    }

    /**
     * Blocks a composable: it is recorded as one empty box of its size, and nothing inside it is read.
     *
     * @return the modifier to add to the composable's modifier
     */
    @NonNull public static Modifier countlyBlock() {
        return ComposeMarks.BLOCK;
    }
}
