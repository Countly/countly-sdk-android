package ly.count.android.sdk.sessionreplay.internal;

import android.graphics.RectF;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

/**
 * Where a {@link ContentReader} adds what a view shows. Bounds are in pixels from the top left corner of the view and
 * are read where they are drawn now. The scene keeps the recording's rules: it masks text and never records what is
 * typed. Each node names a key that stays the same for the same element between reads of the view, and a parent that
 * is either {@link #VIEW} or a node added before in the same read. Public only for Countly's own libraries.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public interface ContentScene {
    /** The parent of a node that sits right inside the view */
    int VIEW = 0;

    /**
     * Whether the scene holds as many nodes as a read may record, so that the reader can stop.
     *
     * @return true when every further node is left out
     */
    boolean isFull();

    /**
     * Adds a box that holds nodes inside it and shows nothing itself.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the box is
     * @param clips whether what is inside is cut at the box's edges
     * @return the node, to be named as the parent of what is inside, or the parent when the node is left out
     */
    int addContainer(int key, int parent, @NonNull RectF bounds, boolean clips);

    /**
     * Adds a button, which can hold nodes inside it.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the button is
     * @return the node, or the parent when the node is left out
     */
    int addButton(int key, int parent, @NonNull RectF bounds);

    /**
     * Adds a scroll container, which cuts what is inside it at its edges.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the container is
     * @return the node, or the parent when the node is left out
     */
    int addScroll(int key, int parent, @NonNull RectF bounds);

    /**
     * Adds a picture or an icon, recorded as a box of its size.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the picture is
     */
    void addImage(int key, int parent, @NonNull RectF bounds);

    /**
     * Adds an element the app blocked, recorded as one empty box. Nothing inside it may be added.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the element is
     */
    void addBlocked(int key, int parent, @NonNull RectF bounds);

    /**
     * Adds a text. It is cut to the recording's limit and masked when the reader or the scene masks it, also when it is
     * marked to be shown, unless the scene only masks what is not.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the text is
     * @param text the text shown
     * @param masked whether the reader masks it, as a marker of the app asks
     * @param shown whether a marker of the app asks to show it where every text is masked
     * @param look how the text looks, or null when it can not be read
     */
    void addText(int key, int parent, @NonNull RectF bounds, @NonNull CharSequence text, boolean masked, boolean shown, @Nullable TextLook look);

    /**
     * Adds a text field. What is typed is never recorded, only how long it is, and not even that for a secret.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where the field is
     * @param typedLength how many characters are typed
     * @param secret whether it holds a password or a PIN
     * @param look how the typed text looks, or null when it can not be read
     * @return the node, to be named as the parent of what the field shows besides the typed text, such as its label
     */
    int addField(int key, int parent, @NonNull RectF bounds, int typedLength, boolean secret, @Nullable TextLook look);

    /**
     * Notes what a field holds, but not a password: it is looked for in the other texts of the screen where sensitive
     * ones are hidden, and never recorded.
     *
     * @param typed what is typed
     */
    void noteTyped(@NonNull CharSequence typed);

    /**
     * Adds a checkbox, a switch or a radio button without the text beside it.
     *
     * @param key the element's key
     * @param parent the parent node
     * @param bounds where it is
     * @param checked whether it is on
     * @param round whether it is drawn round, as a switch or a radio button, or square, as a checkbox
     */
    void addToggle(int key, int parent, @NonNull RectF bounds, boolean checked, boolean round);
}
