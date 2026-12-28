# Countly Session Replay for Jetpack Compose

Records Jetpack Compose screens in [Session Replay](../sdk-session-replay/README.md) of the
[Countly Android SDK](https://github.com/Countly/countly-sdk-android). Without it Session Replay records a Compose screen
as one box.

## Requirements

- `ly.count.android:sdk-session-replay`, which comes in as a dependency, enabled as its README shows.
- Compose UI 1.0.0 or newer. The library raises no app's Compose version.

## Installation

From `https://maven.countly.com`, like the SDK, replacing `LATEST_VERSION` with the version in its
[CHANGELOG](CHANGELOG.md):

```groovy
dependencies {
  implementation 'ly.count.android:sdk-session-replay-compose:LATEST_VERSION'
}
```

Adding it is all it takes: it registers itself with Session Replay when the app starts and reads nothing until a
recording runs.

## Hiding part of a screen

```kotlin
import ly.count.android.sdk.sessionreplay.compose.CountlySessionReplayCompose.countlyBlock
import ly.count.android.sdk.sessionreplay.compose.CountlySessionReplayCompose.countlyMask

Text(cardHolder, modifier = Modifier.then(countlyMask()))     // its text becomes placeholders
Box(modifier = Modifier.size(64.dp).then(countlyBlock())) {   // an empty box, nothing inside is read
  Avatar(user)
}
```

`maskView()` and `blockView()` on the view that holds the Compose screen hide the whole screen's texts or the whole
screen in the same way.

Where every text is hidden, as it is until the SDK behavior settings of the server show it, `Modifier.then(countlyShow())`
records the texts of a composable and of what is in it, as `showView()` does for views. What a user types and what is
masked or blocked stay hidden.

A touch that starts on a composable hidden with either is not recorded. Block a keypad of your own as a
whole: masking hides its texts, but not that a key gets smaller while it is pressed.

## What is recorded

Compose keeps a description of each screen for accessibility services and tests, its semantics tree, and the library
reads it through public API only:

- Texts, where they are drawn, with their size and weight, as placeholders where they are hidden.
- Text fields as fields: what is typed is never read, only how many characters it has, and a password field always
  shows the same number of `*`. Their labels and placeholders are texts.
- Buttons and other elements that react to a click, checkboxes, switches and radio buttons with whether they are on,
  scroll containers, and pictures and icons that have a content description, as boxes of their size.

Colors, backgrounds and shapes are not part of the semantics tree and are not recorded, so buttons get a light outline,
icons are light boxes and texts are dark gray. A Compose screen is read again only after it is drawn. Pictures and icons
without a content description, text drawn on a `Canvas`, and views put into a Compose screen with `AndroidView` are not
recorded.
