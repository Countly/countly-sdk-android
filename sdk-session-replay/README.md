# Countly Session Replay for Android

Session Replay for the [Countly Android SDK](https://github.com/Countly/countly-sdk-android). It records what the
screens of an app show as boxes, colors and text, never as pictures of the screen, together with touches, and sends a
recording for a Behaviour study or when a trigger set in the SDK behavior settings fires.

It is a separate library, so an app that does not record its screens carries none of this code. The core SDK works the
same without it.

## Requirements

- Android 5.0 (API level 21) or newer. Before Android 10 only the window of the activity is read, so dialogs are not
  recorded there.
- The Countly Android SDK `ly.count.android:sdk`, which comes in as a dependency.
- A Countly server whose SDK behavior settings turn recording on. Until then nothing is recorded.
- The `session-replay` consent, when the app requires consent.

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

Enable it on the config before the SDK is initialised, and ask for its consent with the others:

```java
CountlyConfig config = new CountlyConfig(application, COUNTLY_APP_KEY, COUNTLY_SERVER_URL)
    .setRequiresConsent(true)
    .setConsentEnabled(new String[] { Countly.CountlyFeatureNames.sessionReplay /* and the others the app asks for */ });

CountlySessionReplay.sharedInstance().enable(config);

Countly.sharedInstance().init(config);
```

What is recorded and when is decided by the SDK behavior settings on the server: the share of devices that record, the
seconds kept before and after a trigger, the triggers, the daily limit and the masking level.

Every text is hidden until the masking level shows it: it becomes one `*` per character, and only its place and its
length are recorded.

The settings can also name screens to hide more of: all their texts, or the whole screen, which is then recorded as one
empty box without touches. A screen goes by the name of its view, or of its activity when views are not tracked, so name the views that show something private.

They can also ask to hide only sensitive texts, for the whole app or for a screen: an email, a card number, an IBAN or a phone
number is then recorded only as what it is, such as `[email]`. Names, addresses, balances and other personal data are not
found, so hide the views or name the screens that show them.

Or they can show only the start or the end of each text: at most a third of it and ten characters, no digits, and nothing
of a text under six characters. The first letters of a name on its own show, so it hides less than masking every text.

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

What a user types, what is masked or blocked, and the screens the settings name stay hidden there, and an email, a card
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
- Text of labels and buttons is recorded as placeholders, unless the SDK behavior settings or `showView()` show it, and
  always when the view is masked with `maskView()`.
- Content drawn by something other than views is recorded as a box of its size: web views, maps, video, camera
  previews, `SurfaceView` and `TextureView`, Flutter screens, pictures and icons, and Jetpack Compose screens unless
  `sdk-session-replay-compose` is added.
- A window that sets `FLAG_SECURE` is recorded as one empty box, without the touches in it.
- Touches outside of what is hidden, and the rage clicks the SDK finds there, which need the `clicks` consent.
- Taps there while a Behaviour study that collects interactions or a triggered recording records: the place, the name of the
  tapped view and the words on it as the recording shows them. Taps in dialogs, menus and other windows over an activity
  are not recorded, and those in a Jetpack Compose screen have no words.
