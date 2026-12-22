## 26.8.0
* Added the "ly.count.android:sdk-hub" library. It has its own version number and is released only when it changes.
  It lets apps without the INTERNET permission send their Countly requests to one host app on the same device, which relays them over a single connection to the server configured in the host app.
  Apps enable it with `CountlyHub.useHub(config, hubClientConfig)`, and the host app runs it by subclassing `CountlyHubService`.
  It works with `ly.count.android:sdk` and `ly.count.android:sdk-nw`, from the versions that add `CountlyConfig.setConnectionFactory`.
  The hub is meant for apps that show no Countly UI: content and feedback widgets are not supported, and `useHub` turns the SDK's WebView-based UI off.
  The hub relays only requests that carry an app key allowed for the sending app. Requests that the SDK compresses reach the server compressed.
  It supports Android 5.0 (API level 21) and newer, and integrating apps must build with `compileSdk` 29 or higher.
