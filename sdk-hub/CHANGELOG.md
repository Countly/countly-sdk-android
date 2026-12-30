## 26.8.0
* Added the "ly.count.android:sdk-hub" library, which lets apps without the INTERNET permission send their Countly requests through one host app on the same device.
  * An app turns it on with `CountlyHub.useHub(config, hubClientConfig)`. In the host app, a subclass of `CountlyHubService` names the apps and app keys it accepts.
  * It needs Android 5.0 (API level 21) or newer, `compileSdk` 29 or higher, and an SDK version that has `CountlyConfig.setConnectionFactory`.
  * Content and feedback widgets are not supported in apps that use it.
