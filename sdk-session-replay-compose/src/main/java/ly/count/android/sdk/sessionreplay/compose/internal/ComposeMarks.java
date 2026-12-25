package ly.count.android.sdk.sessionreplay.compose.internal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.semantics.SemanticsModifierKt;
import androidx.compose.ui.semantics.SemanticsPropertyKey;
import kotlin.Unit;

/**
 * The semantics properties the markers of Session Replay set on a composable, which the Compose reader looks for. Public
 * only for Countly's own libraries.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public final class ComposeMarks {
    /** Set by countlyMask(): the texts of the composable and of everything inside it are masked */
    @NonNull public static final SemanticsPropertyKey<Boolean> MASKED = new SemanticsPropertyKey<>("CountlySessionReplayMask", ComposeMarks::parentFirst);

    /** Set by countlyBlock(): the composable is recorded as one empty box, with nothing inside it */
    @NonNull public static final SemanticsPropertyKey<Boolean> BLOCKED = new SemanticsPropertyKey<>("CountlySessionReplayBlock", ComposeMarks::parentFirst);

    /** Set by countlyShow(): the texts of the composable and of everything inside it are shown where every text is masked */
    @NonNull public static final SemanticsPropertyKey<Boolean> SHOWN = new SemanticsPropertyKey<>("CountlySessionReplayShow", ComposeMarks::parentFirst);

    /** One modifier for each marker, so that a composable that recomposes keeps an equal modifier */
    @NonNull public static final Modifier MASK = marker(MASKED);

    /** The modifier that blocks a composable */
    @NonNull public static final Modifier BLOCK = marker(BLOCKED);

    /** The modifier that shows a composable's texts */
    @NonNull public static final Modifier SHOW = marker(SHOWN);

    /** Holds only static methods */
    private ComposeMarks() {
    }

    /**
     * How the property merges when Compose merges a node into the one above it: the value above wins.
     *
     * @param parent the value of the node above, or null
     * @param child the value of the node merged into it
     * @return the merged value
     */
    @Nullable private static Boolean parentFirst(@Nullable Boolean parent, @Nullable Boolean child) {
        return parent != null ? parent : child;
    }

    /**
     * A modifier that sets a marker on the composable it is applied to. It adds no meaning for accessibility services.
     *
     * @param key the marker
     * @return the modifier
     */
    @NonNull private static Modifier marker(@NonNull SemanticsPropertyKey<Boolean> key) {
        return SemanticsModifierKt.semantics(Modifier.Companion, false, receiver -> {
            receiver.set(key, Boolean.TRUE);
            return Unit.INSTANCE;
        });
    }
}
