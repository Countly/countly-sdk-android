# Countly Session Replay for Android

Session Replay for the [Countly Android SDK](https://github.com/Countly/countly-sdk-android). It records what the
screens of an app show as boxes, colors and text, never as pictures of the screen, together with touches, and sends a
recording for a Behaviour study or when a trigger fires.

It is a separate library, so an app that does not record its screens carries none of this code. The core SDK works the
same without it.

## Requirements

- Android 5.0 (API level 21) or newer. Before Android 10 only the window of the activity is read, so dialogs are not
  recorded there.
- The Countly Android SDK `ly.count.android:sdk`, which comes in as a dependency.
- A Countly server with Session Replay.
- The `session-replay` consent, when the app requires consent, and the `clicks` consent for the taps and rage clicks in a
  recording.

## Installation

The library is published at `https://maven.countly.com`, like the SDK. Add the repository once, next to `google()` and
`mavenCentral()` in `dependencyResolutionManagement` of `settings.gradle`:

```groovy
maven {
  url = 'https://maven.countly.com'
  content { includeGroupByRegex 'ly\\.count\\..*' }
}
```

Then add the library, replacing `LATEST_VERSION` with the version in its [CHANGELOG](CHANGELOG.md):

```groovy
dependencies {
  implementation 'ly.count.android:sdk-session-replay:LATEST_VERSION'
}
```

## Usage

Enable it on the config before the SDK is initialised, with the options you need, and ask for its consent with the others:

```java
CountlyConfig config = new CountlyConfig(application, COUNTLY_APP_KEY, COUNTLY_SERVER_URL)
    .setRequiresConsent(true)
    .setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay /* and the others the app asks for */ });

SessionReplayConfig replayConfig = new SessionReplayConfig()
    .enableRecording()
    .setMaskingLevel(SessionReplayConfig.MaskingLevel.STRICT);
CountlySessionReplay.sharedInstance().enable(config, replayConfig);

Countly.sharedInstance().init(config);
```

The SDK behavior settings on the server have a setting for each option. What is set there is used in place of the option,
also when it turns recording off. A value that is not valid is ignored with a warning in the log.

| Option | What it sets | Default |
|---|---|---|
| `enableRecording()` | Keeps the last seconds of the screen and sends them when a trigger fires. A Behaviour study records without it. | off |
| `setMaskingLevel(level)` | What is hidden of the texts | `SENSITIVE` |
| `setShownPart(part)` | The part of a text that shows at the level `PARTIAL`: `START` or `END` | `START` |
| `maskScreen(screen, level)`, `blockScreen(screen)` | The screens to hide more of, at most 50 | none |
| `setSampleRate(share)` | The share of the devices that keep the last seconds, from 0 to 1 | 1 |
| `setSecondsBeforeTrigger(seconds)`, `setSecondsAfterTrigger(seconds)` | The seconds a recording has from before its trigger, 5 to 600, and after it, 0 to 600 | 40, 10 |
| `setMaxDuration(seconds)` | The longest time after a trigger, 10 to 3600 seconds | 300 |
| `setMaxBytes(bytes)` | The size of a recording before it is compressed, 100000 to 50000000 bytes | 2000000 |
| `setMaxPerDay(recordings)` | The recordings a device makes in a day for its triggers, 1 to 1000 | 10 |
| `setTriggerCrashes(fatal, nonfatal)` | Whether unhandled and handled errors are triggers | both |
| `setTriggerEvents(keys)`, `setTriggerViews(names)` | The events and the views that are triggers | none |

The masking levels, from the one that hides the least:

- `INPUTS` hides what a user types.
- `SENSITIVE`, the default, also hides an email, a card number, an IBAN or a phone number, which is recorded only as what
  it is, such as `[email]`. Names, addresses, balances and other personal data are not found, so hide the views or name the
  screens that show them.
- `PARTIAL` shows only the start or the end of each text: at most a third of it and ten characters, no digits, and nothing
  of a text under six characters. The first letters of a name on its own show, so it hides less than masking every text.
- `STRICT` hides every text: it becomes one `*` per character, and only its place and its length are recorded. A level of
  the server that this version does not know does the same.

A screen can have a level of its own that hides more, or be blocked: it is then recorded as one empty box without touches.
It goes by the name of its view, or of its activity when views are not tracked, so name the views that show something
private. A `*` in the name stands for any text:

```java
replayConfig.maskScreen("Account*", SessionReplayConfig.MaskingLevel.STRICT).blockScreen("Pin");
```

Hide what a view shows:

```java
CountlySessionReplay replay = CountlySessionReplay.sharedInstance();
replay.maskView(cardNumberView);   // its text becomes placeholders
replay.blockView(avatarView);      // the view and everything in it becomes an empty box
```

Where every text is hidden, show the parts that say nothing private:

```java
replay.showView(priceListView);    // its texts, and those of the views in it, are recorded
```

What a user types, what is masked or blocked, and the screens that hide more stay hidden there, and an email, a card
number, an IBAN or a phone number is recorded only as what it is. `unshowView()` takes it back. The mark stays on the view:
for a list row that is used again for other content, set or take it back each time the row is filled.

A touch that starts on a masked or a blocked view is not recorded. Where a finger goes on a keypad can
tell what is entered, so mask or block a keypad of your own as a whole, also where every text is hidden. What is masked keeps
the look it was first recorded with, so a key does not tell that it is pressed; its texts and its place still change.

Send the last seconds as a recording when your own code decides, for example after a failed payment:

```java
String recordingId = CountlySessionReplay.sharedInstance().sendRecording("payment_failed");
```

`stop()` pauses recording until `start()` is called. An SDK instance created with `Countly.instance(name)` has its own
Session Replay, `CountlySessionReplay.instance(name)`, enabled on that instance's config.

## Jetpack Compose

Add `ly.count.android:sdk-session-replay-compose` to record Compose screens; without it a Compose
screen is one box. It needs Compose UI 1.0.0 or newer and raises no app's Compose version. Its
[README](../sdk-session-replay-compose/README.md) shows how to hide parts of a Compose screen.

## What is recorded

- The view tree of the app's windows as boxes with their positions, colors, borders, corner radius and text. On
  Android 10 and later every window of the app is read, dialogs and menus included.
- What is typed into a text field is never read: a field is recorded with one `*` per character, a password, a PIN
  or a one-time code with a fixed number of `*`. A one-time code field is known by its autofill hint, such as
  `smsOTPCode`, on Android 8.0 and later.
- Text of labels and buttons is recorded unless the masking level hides it or the view is masked with `maskView()`.
- Content drawn by something other than views is recorded as a box of its size: web views, maps, video, camera
  previews, `SurfaceView` and `TextureView`, Flutter screens, pictures and icons, and Jetpack Compose screens unless
  `sdk-session-replay-compose` is added.
- A window that sets `FLAG_SECURE` is recorded as one empty box, without the touches in it.
- Touches outside of what is hidden.
- Taps and rage clicks there with a triggered recording, and while a Behaviour study that collects interactions records: the
  place, the name of the tapped view and the words on it as the recording shows them. Taps in dialogs, menus and other windows
  over an activity are not recorded, and those in a Jetpack Compose screen have no words.
- With `enableRageClickTracking()`, rage clicks also without a recording. They have these words while the screen is recorded,
  unless screens are masked or blocked by their name.
