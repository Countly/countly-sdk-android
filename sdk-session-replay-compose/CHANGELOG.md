## XX.XX.XX
* First release, together with Session Replay XX.XX.XX, added as the [README](README.md) shows.
* Added Jetpack Compose screens to Session Replay, in neutral grays, as their colors can not be read.
* Added `countlyMask()` and `countlyBlock()` on `CountlySessionReplayCompose` to hide the texts of a composable, or the whole composable, in recordings.
* Added `countlyShow()` on `CountlySessionReplayCompose` to record the texts of a composable where every text is masked.
* Typed text is never recorded, and touches that start on a masked or blocked composable are not either.
* It needs Compose UI 1.0.0 or newer and raises no app's Compose version.
* A Compose screen is recorded on the color it paints behind its content, taken from a small copy of the screen that is dropped at once (Android 8.0 or newer).
* A composable that describes itself and holds nothing that can be read, such as a drawing, is recorded as the box of a picture.
