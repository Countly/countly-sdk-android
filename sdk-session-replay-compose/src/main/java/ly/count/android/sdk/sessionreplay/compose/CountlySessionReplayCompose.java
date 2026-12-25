package ly.count.android.sdk.sessionreplay.compose;

import androidx.annotation.NonNull;
import androidx.compose.ui.Modifier;
import ly.count.android.sdk.sessionreplay.compose.internal.ComposeMarks;

/**
 * Hides or shows parts of a Jetpack Compose screen in Session Replay recordings, as maskView, blockView and showView do for views. Adding
 * this library is enough for Compose screens to be recorded; these markers only change what the app chooses.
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
     * Records the texts of a composable and of everything inside it where every text is masked. What a user types, what is
     * masked or blocked, and the screens the SDK behavior settings name stay hidden, and an email, a card number, an IBAN
     * or a phone number is recorded only as what it is.
     *
     * @return the modifier to add to the composable's modifier
     */
    @NonNull public static Modifier countlyShow() {
        return ComposeMarks.SHOW;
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
