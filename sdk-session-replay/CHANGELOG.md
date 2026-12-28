## XX.XX.XX
* First release, together with the Android SDK XX.XX.XX, added as the [README](README.md) shows.
* Added Session Replay (Experimental!), which records the screens of the app as boxes, colors and text, never as pictures, together with the touches.
* Every text is hidden in recordings until the SDK behavior settings of the server show it.
* Added `maskView` and `blockView` to hide the text of a view, or a whole view, in recordings.
* Added `showView` to record the texts of a view where every text is masked.
* Typed text is recorded as one placeholder per character, and a password, a PIN or a one-time code always as the same number of them.
* Touches that start on a masked or blocked view, or in a window that sets "FLAG_SECURE", are not recorded.
* What is masked keeps the look it was first recorded with, so that a masked keypad does not tell which key is pressed.
* On the screens the SDK behavior settings name, every text is hidden, or nothing is recorded but an empty box.
* SDK behavior settings can ask to record an email, a card number, an IBAN or a phone number only as what it is, such as "[email]".
* SDK behavior settings can ask to record only the start or the end of each text.
* Recording is off until the SDK behavior settings of the server turn it on.
* Recording needs the "session-replay" consent when consent is required.
* The taps in a recording are sent as events, with the words the recording shows on what was tapped.
* Rage clicks are recorded while the screen is, also without `enableRageClickTracking()`, and need the "clicks" consent.
* Recordings are sent with the checksum of the parameter tampering protection when the SDK is given a salt.
* React Native screens are recorded with the look of their texts, their borders and round corners, and their modals.
* Web views, maps, video, camera previews, Flutter screens, pictures, icons and windows that set "FLAG_SECURE" are recorded as boxes of their size.
* Jetpack Compose screens are recorded as one box without `ly.count.android:sdk-session-replay-compose` ([CHANGELOG](../sdk-session-replay-compose/CHANGELOG.md)).
* A background that can not be read is recorded by the color it shows, taken from a small copy of the screen that is dropped at once (Android 8.0 or newer).
