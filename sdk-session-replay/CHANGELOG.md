## XX.XX.XX
* First release, together with the Android SDK XX.XX.XX, added as the [README](README.md) shows.
* Added Session Replay, which records the screens of the app as boxes, colors and text, never as pictures, together with the touches.
* Recording is off until `enableRecording()` or the SDK behavior settings of the server turn it on.
* Added `SessionReplayConfig` to set in the app what is recorded and when. An SDK behavior setting of the server is used in place of its option.
* Texts are recorded, but an email, a card number, an IBAN or a phone number only as what it is, such as "[email]".
* Added `setMaskingLevel` to hide every text, to record only the start or the end of each, or to hide only what a user types.
* Added `maskView` and `blockView` to hide the text of a view, or a whole view, in recordings.
* Added `showView` to record the texts of a view where every text is masked.
* Typed text is recorded as one placeholder per character, and a password, a PIN or a one-time code always as the same number of them.
* Touches that start on a masked or blocked view, or in a window that sets "FLAG_SECURE", are not recorded.
* What is masked keeps the look it was first recorded with, so that a masked keypad does not tell which key is pressed.
* Added `maskScreen` and `blockScreen` to hide more of the texts on a screen, or to record only an empty box of it.
* Recording needs the "session-replay" consent when consent is required.
* The taps and rage clicks in a recording are sent as click events, also without `enableRageClickTracking()`, with the words the recording shows on what was tapped. They need the "clicks" consent too.
* While the screen is recorded, the rage clicks of `enableRageClickTracking()` have these words as well.
* Recordings are sent with the checksum of the parameter tampering protection when the SDK is given a salt.
* Recordings that wait to be sent take at most 20 MB on the device, and wait for at most 7 days.
* React Native screens are recorded with the look of their texts, their borders and round corners, and their modals.
* Web views, maps, video, camera previews, Flutter screens, pictures, icons and windows that set "FLAG_SECURE" are recorded as boxes of their size.
* Jetpack Compose screens are recorded as one box without `ly.count.android:sdk-session-replay-compose` ([CHANGELOG](../sdk-session-replay-compose/CHANGELOG.md)).
* A background that can not be read is recorded by the color it shows, taken from a small copy of the screen that is dropped at once (Android 8.0 or newer).
