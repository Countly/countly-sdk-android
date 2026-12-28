## XX.XX.XX
* First release, together with the Android SDK XX.XX.XX. Add it as `ly.count.android:sdk-session-replay` and enable it on the config with `CountlySessionReplay.sharedInstance().enable(config)`, as the [README](README.md) shows.
* Added Session Replay (Experimental!). It records what the screens of the app show as boxes, colors and text, never as pictures of the screen, together with touches, and sends a recording for a Behaviour study or when a trigger set in the SDK behavior settings fires.
* Typed text is never recorded. A text field is recorded with one placeholder per character, and a password, PIN or one-time code field with the same number of placeholders whatever its length.
* Added `maskView` and `blockView` to hide the text of a view, or the whole view, in recordings, and `enableTextMasking()` on `SessionReplayConfig` to hide every text.
* Added `showView` to record the texts of a view where every text is masked. Typed text, masked and blocked views and the screens the SDK behavior settings name stay hidden, and an email, a card number, an IBAN or a phone number is recorded only as what it is.
* Touches that start on a masked or blocked view, or in a window that sets "FLAG_SECURE", are not recorded.
* What is masked keeps the look it was first recorded with, so that a key of a masked keypad does not tell that it is pressed. Its texts, as placeholders, and its place still follow the screen.
* On the screens the SDK behavior settings name, every text is hidden, or nothing is recorded but an empty box.
* When the SDK behavior settings ask for it, for the app or for a screen, an email, a card number, an IBAN or a phone number in the texts of the screen is recorded only as what it is, such as "[email]". Other personal data, such as names, is not found.
* When the SDK behavior settings ask for it, for the app or for a screen, only the start or the end of a text is recorded: at most a third of it and ten characters, no digits, and nothing of a text under six characters.
* Recording is off until the SDK behavior settings of the server turn it on.
* Recording needs the "session-replay" consent when consent is required.
* Rage clicks are recorded while the screen is, also without `enableRageClickTracking()`. They need the "clicks" consent.
* Recordings are sent with the checksum of the parameter tampering protection when the SDK is given a salt.
* React Native screens are recorded with the look of their texts, their borders and round corners, and their modals.
* A window that sets "FLAG_SECURE", web views, maps, video, camera previews, Flutter screens, pictures and icons, and Jetpack Compose screens without `ly.count.android:sdk-session-replay-compose` ([CHANGELOG](../sdk-session-replay-compose/CHANGELOG.md)), are recorded as boxes of their size.
* A view that holds views and paints a background that can not be read, such as a tab bar that draws its own, is recorded on the color it shows, read from a small copy of the screen that is dropped at once. Needs Android 8.0 or newer, never for dialogs or windows that set "FLAG_SECURE".
