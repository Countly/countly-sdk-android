## XX.XX.XX
* First release, together with Session Replay XX.XX.XX. Add it as `ly.count.android:sdk-session-replay-compose` next to `ly.count.android:sdk-session-replay`, as the [README](README.md) shows.
* Added Jetpack Compose screens to Session Replay. Their texts, fields, buttons, toggles, pictures that describe themselves and scroll containers are recorded where they are drawn, in neutral grays, as their colors can not be read. Typed text is never recorded.
* Added `countlyMask()` and `countlyBlock()` on `CountlySessionReplayCompose` to hide the texts of a composable, or the whole composable, in recordings: `Modifier.then(CountlySessionReplayCompose.countlyMask())`.
* It needs Compose UI 1.0.0 or newer and raises no app's Compose version.
* Composables that are not on the screen, because Compose has not placed them or draws them fully transparent, such as a label that is left out or fades out, are no longer recorded.
* A Compose screen is recorded on the color it paints behind its content, read from a small copy of the screen that is dropped at once, and its texts are light when that color is dark. Needs Android 8.0 or newer and is left out for dialogs and for windows that set "FLAG_SECURE".
* A tab of a Compose bar is no longer drawn as an outlined box.
* A composable that describes itself and has nothing inside it that can be read, such as a drawing or an animation, is recorded as a picture.
