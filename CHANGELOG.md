## XX.XX.XX
* Added a new configuration option `setConnectionFactory(ConnectionFactory)` that sends the SDK's server requests through connections the app creates, for example to pass them to another app on the device that holds the network access, as the new "ly.count.android:sdk-hub" library does.
  Such a connection can answer with the `X-Countly-Final-Refusal` header (`ConnectionFactory.FINAL_REFUSAL_HEADER`) to have the SDK drop a request that can never be accepted instead of retrying it. The SDK ignores this header on connections it opens itself.
* Added new attribution signals. All need the `attribution` consent:
  * The Google Play Install Referrer is read on first launch and sent as is. This needs the optional `com.android.installreferrer:installreferrer` dependency in the app; without it nothing is read. Plain UTM referrers (Google Ads, partners) and Countly link click IDs are both attributed.
  * Links that open the app are captured from the launch intent of the activity, also when the SDK starts after that activity.
    * They are sent when they are Countly smart links (`/at/<app id>/<code>`) or carry `utm_*`, `cly_clk`, `cly_id`, `cly_uid`, `countly_cid`, `countly_cuid` or an ad click ID (`gclid`, `fbclid`, `msclkid`, `ttclid`, `twclid`, `li_fat_id`).
    * Smart links are sent whole. Of other links only the host and these parameters are sent, because the rest can hold a one time token.
    * Use "attribution().recordDeepLink(Uri)" for other links and for links delivered to `onNewIntent`. It sends the whole link.
    * Links the app starts itself while it is open are not captured.
  * "setAttributionChannel(String)" in "CountlyConfig" sends the channel a build is distributed through, again only when it changes.
  * The Play Install Referrer goes with Play's click and install-begin timestamps (the store's and the device's), which the server uses to flag click injection and click flooding, and with the install version.
  * "setFacebookAppId(String)" in "CountlyConfig" turns on the Meta Install Referrer. On first launch the SDK asks the Facebook, Instagram and Facebook Lite apps which Meta ad led to the install.
    * Their encrypted answer is sent once, in the same request as the Play referrer. The server decrypts it with the key set in the Attribution settings.
    * The SDK's manifest now declares these three apps in `<queries>`. The SDK reads them only when a Facebook app id is set.
  * The HUAWEI AppGallery install referrer is read on first launch on devices with HMS Core and sent with `store` set to `huawei`. This needs the optional `com.huawei.hms:ads-installreferrer` dependency in the app; without it nothing is read.
    * The SDK's manifest declares the HMS Core service it asks in `<queries>`.
  * The Samsung Galaxy Store install referrer is read on first launch on devices with Galaxy Store 4.5.20.1 or later and sent with `store` set to `samsung`.
    * This needs the optional `store.galaxy.samsung.installreferrer:samsung_galaxystore_install_referrer` dependency in the app; without it nothing is read.
    * A store link carries the referrer in its `referrer` parameter, URL-encoded, for example `https://apps.samsung.com/appquery/appDetail.as?appId=com.example.app&referrer=utm_source%3Dpartner%26utm_medium%3Dcpi%26utm_campaign%3Dspring`.
    * Its click time is when the install button on the store page was tapped, not the ad click. Samsung has no store-signed times as Play has, so both times are sent as Samsung gives them.
  * The Meta, HUAWEI, Samsung and Play referrers of a first launch go in one request. A store that does not answer within 5 seconds is left out and asked again on the next launch, on 3 launches at most.
  * When the app requires consent, each signal request also carries the `attribution` consent, so a server that stores campaign data only with that consent has it in the same request.
* Added "setDeepLinkCallback(DeepLinkCallback)" to "CountlyConfig". It tells the app where to route, on the main thread:
  * `OPENED`: a link opened the app. It is called also without the `attribution` consent.
  * `DEFERRED`: first launch, the app was installed from a link with a deep link, the `dl` value of the Play, HUAWEI or Samsung referrer.
  * `NONE`: first launch, no link.
  * The first launch is answered once, when the launch activity resumes and the `attribution` consent is given. The first launch after an update of an app that already used the SDK is none.
  * The path always starts with one `/`, and of a deep link that is a whole address only the part after the host is given. Anyone can write a link that opens the app, so check the given URL before opening it.
* Added "attribution().recordAdRevenue(amount, AdRevenueDetails)" to record the revenue of one paid ad impression from the ad mediation SDK's impression callback.
  * It records the `[CLY]_ad_revenue` event with the amount as its sum. The network, placement, format, currency and precision set on "AdRevenueDetails" are its segments, each optional. It needs the `events` consent.
  * Send the amount in the currency the app records purchases in, the SDK converts nothing. For AdMob, divide the micros by 1,000,000.

* Mitigated an issue where a view stopped while SDK behavior settings turned view tracking off stayed open. Once view tracking was back on, stopping it again reported the time in between. Such a view now ends without an event.
* Mitigated an issue where an SDK behavior settings answer could start log gathering for the new user, when the app changed the device ID without merge while the settings were being requested or the answer was arriving. The change now comes before or after each of the two, as one step.
* Mitigated an issue where an event, user property or segmentation filter changed in SDK behavior settings could, for a moment, be read with the type of the filter before it. An allowed event could then be blocked, or a blocked one recorded.
* Mitigated an issue where log gathering dropped long log lines before they were sent, when the lines held reached the 128K character limit before the batch size. A batch is now also sent when its lines reach 64K characters.
* Mitigated an issue where, in explicit storage mode, health check counters were written only together with a change of the request or event queue, so they could be lost when the app closed, or reported again after they were sent.
* Mitigated an issue where a view left open while SDK behavior settings turned view tracking off and on again counted the time in between.
* Mitigated an issue where pausing or resuming a view was ignored while SDK behavior settings had view tracking turned off, so its duration was wrong once view tracking was back on.
* Mitigated an issue where, with automatic view tracking, going to the background with no view open was reported in the health check as a wrong use of the view calls.
* Mitigated an issue where an automatic or auto-stopped view that was open when SDK behavior settings turned view tracking off could count the time on the screens after it. It now ends when the next screen opens.
* Mitigated an issue where an SDK behavior settings answer that arrived after "halt()" or "stop()" was still stored and applied, so the next run could use the settings of the run before it. Such an answer is now ignored.
* Mitigated an issue where an SDK behavior settings request that failed after the app key or the server URL changed was taken as a failure for the new one. Log lines held until the new settings arrive were then dropped, and content triggered before that was not requested.
* Mitigated an issue where an empty blacklist in SDK behavior settings turned off the whitelist sent with it, so everything was recorded. An empty list is now ignored.
* Mitigated an issue where full screen content and feedback widgets were shifted toward the display cutout, or pushed against it, on devices with a cutout on the left or top of the screen.
* Mitigated an issue where requests recorded in temporary device ID mode were sent under a wrong device ID when the ID given later had characters such as "+", "&" or a space. The server then kept a separate user for them.
* Mitigated an issue where an initialization after "halt()" or "stop()" recorded a second app start, measured from the start of the process. Each instance now records the app start once per process.
* Mitigated an issue where an app the system started in the background recorded an app start that included the time until the user opened it. No automatic app start is recorded when the first screen comes over a minute after the SDK was loaded, unless "setAppStartTimestampOverride" gave the start.
* Mitigated an issue where, with several activities started before initialization, foreground and background tracking recorded the foreground time when the first of them stopped, while the app was still in the foreground, and nothing for the rest of the run.
* Mitigated an issue where foreground and background tracking recorded nothing when the app reported its activities with "onStart" and "onStop" itself.
* Mitigated an issue where a quote or a backslash in a trace name or a custom metric key made the performance monitoring request invalid, so the server could not read the trace.
* Mitigated an issue where segmentation added to a view with "addSegmentationToViewWithID" or "addSegmentationToViewWithName" was lost after the first time the view restarted on returning to the foreground.
* Mitigated an issue where "downloadSpecificKeys" or "downloadOmittingKeys" with an empty key array reported a full update but kept the stored values the server no longer returned. Such a download now replaces every stored value.
* Mitigated an issue where pausing a view after the app went to the background recorded a second end for it, with the time in the background counted.
* Mitigated an issue where content and feedback widgets could leave a thin strip uncovered at the right or bottom edge of the screen, or of the safe area when they are shown in the safe area.
* Mitigated an issue where remote config values requested for one user were stored for the next one when the device ID changed before the server answered. The answer is now dropped, and the download callbacks get an error.
* Mitigated an issue where content requested for one user could be shown to the next one when the device ID changed without merge before the server answered. Content that arrives after such a change, after "exitContentZone()" or after the "content" consent was removed is now dropped.
* Mitigated an issue where the star rating dialog brought back the status and navigation bars when shown over a full screen activity. The dialog now keeps hidden the bars the activity hides.
* Mitigated an issue where the dialog shown for a push with a picture while the app is in the foreground left out the push's text on a screen held sideways. The picture now takes at most half of the screen's height, and the dialog scrolls when its text does not fit.
* Mitigated an issue where a consent requirement the server turned on or off in SDK behavior settings took effect only in part while the SDK was running. Turning it on now also ends the session and the running views, and lifting it starts a session.
* Mitigated an issue where a running session did not end after the server turned session tracking or automatic session tracking off in SDK behavior settings. Once it was back on, the time in between was added to that session, also the time in the background.
* Mitigated an issue where "beginSession" was ignored after the server turned automatic session tracking off in SDK behavior settings, as the SDK's own session was still running. That session now ends at once, and turning the setting on in the foreground begins one at once.
* Mitigated an issue where a device ID change without merge kept the consents of the previous user while the server had lifted the consent requirement in SDK behavior settings. They applied to the new user once consent was required again.
* Mitigated an issue where timed events that were running when the "events" consent was removed, or when the device ID changed without merge, could still be recorded later, also for the next user. They are now dropped.
* Mitigated an issue where a timed event started without the "events" consent was recorded when it ended after the consent was given. "startEvent" is now ignored without the consent.
* Mitigated an issue where crash breadcrumbs stayed after the "crashes" consent was removed and were sent with a later crash report.
* Mitigated an issue where the breadcrumbs sent with a crash report were sent again with every later one. A crash report now carries only the breadcrumbs added since the previous one.
* Mitigated an issue where content and feedback widgets kept their size when the screen changed size without turning, as when a foldable folds or unfolds. They were cut off or covered only part of the screen.
* Mitigated an issue where "NaN" or infinity in the segmentation of an event or a handled exception, or in a custom user property, could crash the app or lose data. These values are now removed with a warning.
* Mitigated an issue where an event with a NaN or infinite sum lost its duration. A NaN or infinite sum or duration is now ignored with a warning.
* Mitigated an issue where events recorded within the same few milliseconds could get repeated timestamps and be sent out of order.
* Mitigated an issue where feature interfaces the app kept from before "stop()" or "halt()", such as the one "events()" returns, recorded events that the next run sent, changed the request and event queues of the next run, or crashed the app. These calls are now ignored.
* Mitigated an issue where a content zone interval of 15 seconds, set with "setZoneTimerInterval" or in SDK behavior settings, was ignored. 15 seconds is the smallest valid interval.
* Mitigated an issue where presenting a feedback widget could crash the app when its preflight request could not be prepared.
* Mitigated an issue where custom request headers and forced HTTP POST stayed in use after "halt()" or "stop()". The next initialization now takes both from its own config.
* Mitigated an issue where "disableSDKLoggingInProduction()" did not turn off console logging that the app turned on with "setLoggingEnabled" before initialization.
* Mitigated an issue where an initialization that ended temporary device ID mode downloaded the remote config values twice with automatic triggers, and called the download callbacks twice.
* Mitigated an issue where a request could be sent twice when "overwriteAppKeys()" or "eraseWrongAppKeyRequests()" ran, or temporary device ID mode ended, while requests were being sent. With "overwriteAppKeys()", the second copy went to the app of the new key.
* Mitigated an issue where a request timeout longer than about 24 days, set with "setRequestTimeoutDuration", overflowed: requests then failed, or timed out far too early. Such a timeout is now the longest one that fits.
* Mitigated an issue where an initialization after "stop()" could send a request again while the stopped run was still sending it. With a new app key and "overwriteAppKeys()", the second copy went to the new app. The new run now waits for the answer to that request.
* Mitigated an issue where events sent by content were recorded without their duration, which left the average visible time of in-app messages and the average completion time of surveys empty.

## 26.8.1
* Added content triggers. While the content zone is entered, an event, view, session, user property, handled exception or consent change that starts a journey or campaign with content now requests that content immediately. Turn them off with "disableAutoContentTriggers()" on the content config.
* Added "enableRequestCompression()" to the init config for sending requests gzip-compressed to servers that support it.
* Improved journey triggers set in SDK behavior settings. Their events and views now request content immediately, the same way as content triggers.

* Mitigated an issue where the "enter content zone" SDK behavior setting could exit a content zone the app entered. The setting now applies only when the SDK starts.
* Mitigated an issue where content and feedback widgets could keep their previous size after a rotation, leaving part of them off screen.

## 26.8.0
* !! Major breaking change !! New versions of the SDK, `sdk-native` and the symbol upload plugin are published at `https://maven.countly.com` instead of Maven Central.
  Add the repository once, next to `google()` and `mavenCentral()` in `dependencyResolutionManagement` of `settings.gradle` (or in `allprojects` of the root `build.gradle` in older projects):
  ```groovy
  maven {
    url = 'https://maven.countly.com'
    content { includeGroupByRegex 'ly\\.count\\..*' }
  }
  ```
  or, in `settings.gradle.kts`:
  ```kotlin
  maven {
    url = uri("https://maven.countly.com")
    content { includeGroupByRegex("ly\\.count\\..*") }
  }
  ```
  Older versions stay on Maven Central. The files are signed with the same key (`FC8DB0DE234A273BA45E562FB8C83A079A5BBD0C`).
  If you use the symbol upload plugin, also add the repository to `pluginManagement { repositories { } }` in `settings.gradle`, or to `buildscript { repositories { } }` when the plugin is on the buildscript classpath.
* ! Minor breaking change ! `sdk-native` and the symbol upload plugin now have their own version numbers and are released only when they change. Both are 26.8.0 in this release.
  Their own changes are in `sdk-native/CHANGELOG.md` and `upload-plugin/CHANGELOG.md`. Later, use the latest version of each instead of the SDK's version number.
* ! Minor breaking change ! "halt()" now also erases the generated device ID.
* ! Minor breaking change ! These `CountlyConfig` values are copied at initialization, so later changes to them are no longer picked up:
  * the custom network request headers, use "requestQueue().addCustomNetworkRequestHeaders(Map)" to change them later
  * the custom crash segmentation
  * the parameter tampering salt
* ! Minor breaking change ! Removed the unused `androidx.multidex:multidex` dependency. An app that uses it has to declare it itself.

* Added multi-instance support:
  * A named instance from "Countly.instance(name)" has its own storage, request queue and device ID. Manage instances with "Countly.getInstance(name)", "Countly.listInstances()" and "Countly.removeInstance(name)".
  * "Countly.sharedInstance()" is unchanged. A named instance starts with empty storage, so do not move an existing integration onto one.
  * Push notifications and native crash reporting stay with the default instance, and one content or feedback widget shows at a time. A named instance records unhandled crashes only when its own config enables them.
* Added server requested SDK log gathering. When the server asks, the SDK uploads its own log lines, even with logging disabled:
  * When consent is required, each line waits for its feature's consent, or for both `events` and `users` when it belongs to no single feature.
  * Gathered lines can contain whole requests and server replies.
  * Until the SDK knows whether the server asks for them, it holds its log lines in memory.
* Added the SDK connection test. When the server asks, the SDK checks that it can reach every endpoint it uses and reports the results. The report needs no consent and, like every request, carries the device ID.
* Added push notification large icons and collapse keys, available through "CountlyPush.Message.largeIcon()" and "CountlyPush.Message.collapseKey()". A large icon given only by resource name needs a `tools:keep` entry to survive resource shrinking.
* Added "contents().setGlobalContentSegmentation(Map)" for adding segmentation to content events and to the feedback widget events the SDK records. Keys these events reserve are dropped from it. (Experimental!)
* Added SDK method usage and log codes to the health check. While consent is required, the calls of a feature are counted only with that feature's consent.
* Added "changeServerUrl(String)" to the request queue interface to change the server URL after init. The new URL is kept in memory only, the next init uses the one in the config.
* Added "changeAppKey(String)" to the request queue interface to change the app key after init. The new key is kept in memory only, the next init uses the one in the config.
  * Requests already in the queue keep the old key: move them with "requestQueue().overwriteAppKeys()" or drop them with "requestQueue().eraseWrongAppKeyRequests()".
* Improved internal logging: calls ignored because a value is missing or invalid are logged as warnings instead of errors, failed requests as debug lines instead of warnings or errors, and the segmentation passing through the internal limits as verbose lines instead of warnings.

* Mitigated an issue where SDK behavior settings were ignored when the server reply carried unknown fields, as every server from 26.01.8 on does.
* Mitigated an issue where an app that stayed in the foreground refreshed its SDK behavior settings only every 4,000 hours instead of every 4 hours.
* Mitigated an issue where "disableBackoffMechanism()" had no effect until SDK behavior settings arrived.
* Mitigated a crash when a content or feedback widget was closed from a background thread, for example by a device ID change without merge or by removing consent.
* Mitigated an issue where an auto-stopped view could stop being tracked when the app came back from the background.
* Mitigated an issue where, with automatic view tracking, coming back to an activity that had not been stopped, for example when a translucent activity closed, did not record that activity's view again. The view of the activity that was left kept counting, and events recorded meanwhile were attributed to it.
* Fixed an issue where a view ID stopped working after the app was backgrounded and foregrounded. The view was reopened under a new ID, so `stopViewWithID`, `pauseViewWithID`, `resumeViewWithID`, and `addSegmentationToViewWithID` no longer recognized the ID returned by `startView`, and the view stayed open.
* Mitigated an issue where the app was treated as being in the background after moving from one activity to another. Crash reports were marked as happening in the background, and with visibility tracking, events were marked as recorded in the background.
* Mitigated an issue where a setting removed from the SDK behavior settings in SDK Manager did not go back to the value set in `CountlyConfig`, or to the SDK default.
* Mitigated an issue where old requests kept being dropped from a full request queue after the SDK behavior settings turned the request age limit off.
* Mitigated push notification image issues that could show a notification late, or not at all:
  * A notification waits at most 8 seconds for its images and is shown without the ones that have not arrived.
  * Images over 5 MB are left out, and large ones are scaled down while decoding.
  * Images on the Countly server use the SDK's certificate pinning and custom SSL socket factory.
* Mitigated an issue where tapping a push notification action button left the notification visible, so a second tap recorded the action again.
* Mitigated a crash when a push notification dialog's screen closed before its image loaded. The dialog now shows on the current screen.
* Mitigated push token issues:
  * The token is sent again when push consent is given again, also on API level 34+ targets and within a minute.
  * The token is sent for the new user after a device ID change without merge.
  * The token request is filed under the device ID that is current when it is queued.
* Mitigated an issue where fatal crash reports were lost in explicit storage mode.
* Mitigated an issue where a remote config download that finished after "halt()" stored the previous user's values.
* Mitigated an issue where durations changed when the device clock was adjusted: sessions, views, timed events, custom and network APM traces, foreground and background time, and the running time in crash reports. Timestamps still follow the device clock.
* Mitigated an issue where "requestQueue().flushQueues()" kept the recorded events that were not in a request yet, so they were still sent.
* Mitigated health check issues:
  * Warnings, errors and backoffs counted while the health check was on its way were lost when it was delivered.
  * A health check that could not be sent counted its own failure as an SDK warning and error.
  * The counts were lost when the app was killed in the foreground.
  * The longest run of backoffs could be reported shorter than it was.
  * The health check sent its metrics without the metrics consent.
* Mitigated an issue where an event recorded with a negative duration kept that duration. The duration is now ignored.

* Removed the following deprecated calls from "CountlyConfig":
  * "setMaxSegmentationValues(int)", use "sdkInternalLimits.setMaxSegmentationValues(int)" instead
  * "setMaxBreadcrumbCount(int)", use "sdkInternalLimits.setMaxBreadcrumbCount(int)" instead
  * "enableCrashReporting()", use "crashes.enableCrashReporting()" instead
  * "setRecordAllThreadsWithCrash()", use "crashes.enableRecordAllThreadsWithCrash()" instead
  * "setCustomCrashSegment(Map)", use "crashes.setCustomCrashSegmentation(Map)" instead
  * "setCrashFilterCallback(CrashFilterCallback)", use "crashes.setGlobalCrashFilterCallback(GlobalCrashFilterCallback)" instead
  * "setViewTracking(boolean)", use "enableAutomaticViewTracking()" instead
  * "setAutoTrackingUseShortName(boolean)", use "enableAutomaticViewShortNames()" instead
  * "setAutomaticViewSegmentation(Map)", use "setGlobalViewSegmentation(Map)" instead
  * "setAutoTrackingExceptions(Class[])", use "setAutomaticViewTrackingExclusions(Class[])" instead
  * "setRemoteConfigAutomaticDownload(boolean, RemoteConfigCallback)", use "enableRemoteConfigAutomaticTriggers()" and "RemoteConfigRegisterGlobalCallback(RCDownloadCallback)" instead
  * "setRecordAppStartTime(boolean)", use "apm.enableAppStartTimeTracking()" instead
  * "setAppStartTimestampOverride(long)", use "apm.setAppStartTimestampOverride(long)" instead
  * "enableManualAppLoadedTrigger()", use "apm.enableManualAppLoadedTrigger()" instead
  * "enableManualForegroundBackgroundTriggerAPM()", there is no replacement, use "apm.enableForegroundBackgroundTracking()" for automatic tracking, which needs the "Application" in "CountlyConfig"
  * "setEnableAttribution(boolean)", there is no replacement, it had no effect. Use "setDirectAttribution(String, String)" or "setIndirectAttribution(Map)" for attribution
  * "checkForNativeCrashDumps(boolean)", there is no replacement, native crash dumps are always checked
  * "enableServerConfiguration()", there is no replacement, it had no effect
* Removed the following deprecated calls from the "RemoteConfig" interface:
  * "update(RemoteConfigCallback)", use "downloadAllKeys(RCDownloadCallback)" instead
  * "updateForKeysOnly(String[], RemoteConfigCallback)", use "downloadSpecificKeys(String[], RCDownloadCallback)" instead
  * "updateExceptKeys(String[], RemoteConfigCallback)", use "downloadOmittingKeys(String[], RCDownloadCallback)" instead
  * "getValueForKey(String)", use "getValue(String)" instead
  * "getAllValues()", use "getValues()" instead
  * "clearStoredValues()", use "clearAll()" instead
* Removed the following deprecated calls from the "Views" interface:
  * "recordView(String)", use "startAutoStoppedView(String)" instead
  * "recordView(String, Map)", use "startAutoStoppedView(String, Map)" instead
  * "isAutomaticViewTrackingEnabled()", there is no replacement
* Removed the following deprecated calls from the "Apm" interface:
  * "triggerForeground()" and "triggerBackground()", there is no replacement, use "apm.enableForegroundBackgroundTracking()" for automatic tracking, which needs the "Application" in "CountlyConfig"
* Removed the following deprecated calls from the "Ratings" interface:
  * "recordManualRating(String, int, String, String, boolean)", use "recordRatingWidgetWithID(String, int, String, String, boolean)" instead
  * "showFeedbackPopup(String, String, Activity, FeedbackRatingCallback)", use "presentRatingWidgetWithID(String, String, Activity, FeedbackRatingCallback)" instead
* Removed the deprecated function "presentFeedbackWidget(CountlyFeedbackWidget, Context, String, FeedbackCallback)" from the "Feedback" interface, use "presentFeedbackWidget(CountlyFeedbackWidget, Context, FeedbackCallback)" instead
* Removed the following deprecated push calls:
  * "CountlyPush.init(Application, CountlyMessagingMode)" and "CountlyPush.init(Application, CountlyMessagingMode, CountlyMessagingProvider)", use "CountlyPush.init(CountlyConfigPush)" instead, with "CountlyConfigPush.setProvider(CountlyMessagingProvider)" for the provider
  * "CountlyConfigPush(Application, CountlyMessagingMode)", use "CountlyConfigPush(Application)" instead
  * "CountlyPush.getLastMessagingMethod(Context)", there is no replacement, it always returned "0"
* Removed the deprecated function "Countly.hasBeenCalledOnStart()", there is no replacement
* Removed the deprecated function "Utils.API(int)", there is no replacement, compare against "Build.VERSION.SDK_INT" instead

* Deprecated the "RemoteConfigCallback" interface, replaced with "RCDownloadCallback"
* Deprecated the "CrashFilterCallback" interface, replaced with "GlobalCrashFilterCallback"
* Deprecated the "Countly.CountlyMessagingMode" enum, as the messaging mode is no longer used

## 26.1.6
* Added a new configuration option `enableClearStoredDeviceId()` that clears the stored device ID during init, so the SDK resolves a device ID from scratch instead of reusing the stored one.
* Added a new configuration option `setMaxValueSizePicture(int)` that defines maximum length of profile picture url.
* Improved the security of content, feedback widget, and push notification links by blocking the `data:`, `zip:`, and `intent:` URI schemes by default, both for opening links and for loading web view resources. They can be allowed with `setAllowedIntentSchemes(List)`.

* Fixed regressions where the SDK forced a newer build toolchain on integrators:
  * it could only be used from projects on Kotlin 2.4 or newer, as the AAR declared a dependency on the Kotlin standard library it does not use.
  * it was compiled to Java 11 bytecode instead of Java 8, which older Android Gradle Plugin versions cannot read.
  * it could only be used from projects compiling against SDK 34 or higher. `compileSdk` 24 is enough now, and the minimum Android version is unchanged at 5.0 (API level 21). To get there the `androidx.lifecycle` dependency is now 2.3.1 and `androidx.annotation` 1.3.0, the newest versions that impose no compile floor and bring no Kotlin standard library with them.
* Mitigated issues where the SDK caused StrictMode violations:
  * `IncorrectContextUseViolation` when collecting display metrics on Android 11, or on newer versions when no Activity was in the foreground.
  * `IncorrectContextUseViolation` when showing content or a feedback widget on Android 11.
  * `UntaggedSocketViolation` for its network requests, as their sockets were not tagged.
  * disk reads on the main thread for the root and total RAM metrics when a crash was recorded.

## 26.1.5
* The SDK now supports API level 37. Integrating apps must build with `compileSdk` 34 or higher.
* Added a new configuration option `setCustomSSLSocketFactory(SSLSocketFactory)` to send the SDK's HTTPS requests through a custom SSLSocketFactory.
* Added support for reporting the app's current theme (light or dark) when presenting feedback widgets, rating widgets, and content, so they are displayed in matching conditions.
* Improved link handling for content and feedback widgets, so links that carry their own query parameters, such as deep links, are parsed correctly.
* Added a content configuration option to provide a handler for links opened from the content web view, so the app can route its own deep links instead of the SDK opening the system browser, set via `setContentUrlHandler(ContentUrlHandler)`.
* Added one-call security convenience methods `CountlyConfig.enableRecommendedSecuritySettings()` and `CountlyConfigPush.enableRecommendedSecuritySettings(List)` that apply the recommended hardening in a single call.

* Mitigated an issue where content could fail to be displayed on some devices, as the content web view could stay hidden even after its resources had finished loading.
* Mitigated issues in "ly.count.android:sdk-native" where:
  * the native libraries were not laid out for 16 KB memory page sizes.
  * a failure to load the "countly_native" library would crash the app instead of disabling native crash reporting.
  * "CountlyNative.getBreakpadChecksum()" returned a stale revision instead of the Breakpad revision the native library was built from.

## 26.1.4
* ! Minor breaking change ! Deprecated the static field "CountlyPush.useAdditionalIntentRedirectionChecks". It is now a no-op; use "CountlyConfigPush.enableAdditionalIntentRedirectionChecks()" instead, otherwise the stricter push intent redirection checks stay disabled.

* Added support for SDK behavior settings that control the SDK's automatic session tracking, automatic view tracking, automatic crash reporting, and Journey Trigger Views.
* Added a new push configuration option "enableAdditionalIntentRedirectionChecks()" to enable stricter validation of the notification intent's target package and class.
* Added a new content configuration option "setAllowedIntentSchemes(List)" to restrict which URI schemes content and feedback widget links may open.
* Added a new push configuration option "setAllowedIntentSchemes(List)" to restrict which URI schemes notification links may open.
* Added a new configuration option "disableWebView()" to disable all WebView-based UI in the SDK.
* Added a new config option "disableSDKLoggingInProduction()" that keeps the SDK's console logging disabled in production (non-debuggable) builds, even when logging is enabled.
* Improved the security of the content, feedback widget, rating widget and push notifications.

* Mitigated an issue where a native crash dump was truncated by the stack trace line length limit when a global crash filter was set.
* Mitigated an issue where the rating feedback popup request could be sent while in temporary device ID mode, creating a `CLYTemporaryDeviceID` user on the server.
* Mitigated an issue where the content zone did not resume after exiting temporary device ID mode even when it was enabled by the server configuration.
* Mitigated an issue while sending health checks after SDK is halted.

## 26.1.3
* Added gradle configuration cache support to upload symbols plugin.
* Improved user properties auto-save conditions to flush event queue with every user property call.

* Mitigated `IncorrectContextUseViolation` StrictMode warnings from non-UI context use in display metrics and content overlay construction.
* Mitigated an issue where content overlays and feedback widgets blocked keyboard input on the host activity.
* Mitigated a memory retention issue where content overlays and feedback widgets were briefly held after closing.
* Mitigated a memory leak where the content overlay retained its initial host activity across activity transitions.
* Mitigated a memory leak where content overlays and feedback widgets remained referenced via lifecycle callbacks when the host activity finished.

## 26.1.2
* Added `CountlyInitProvider` ContentProvider to register activity lifecycle callbacks before `Application.onCreate()`. This ensures the SDK captures the current activity in single-activity frameworks (Flutter, React Native) and apps with deferred initialization.
* Added `CountlyConfig.setInitialActivity(Activity)` as an explicit way for wrapper SDKs to provide the host activity during initialization.
* Added a new config option `setMetricProvider(MetricProvider)` to allow overriding default device metrics with custom values.

## 26.1.1
* Added Content feature method `previewContent(String contentId)` (Experimental!).
* Improved content display and refresh mechanics.

* Mitigated an issue about health checks storage in explicit storage mode.

## 26.1.0
* Extended server configuration capabilities with server-controlled listing filters:
  * Event filters (blacklist/whitelist) to control which events are recorded.
  * User property filters (blacklist/whitelist) to control which user properties are recorded.
  * Segmentation filters (blacklist/whitelist) to control which segmentation keys are recorded.
  * Event-specific segmentation filters (blacklist/whitelist) to control segmentation keys per event.
* Added support for Journey Trigger Events that trigger a content zone refresh when recorded.
* Added a configurable user property cache limit through server configuration.

* Mitigated an issue where closing surveys that were presented via journeys was triggering an exception.
* Mitigated an issue where when a content started loading opening a new activity could have hide it.

## 25.4.9
* Added a new config option `disableViewRestartForManualRecording()` to disable auto close/restart behavior of manual views on app background/foreground actions.

## 25.4.8
* Mitigated an issue where push notifications were not shown when consent was not required and app was killed.

## 25.4.7
* Mitigated an issue where the navigation bar showed an unwanted shadow during content display.

## 25.4.6
* Improved content error handling and display mechanics.
* Updated user properties caching mechanism according to sessions.

## 25.4.5
* Added a new config flag `setUseSerialExecutor(boolean useSerial)` for selecting immediate request executor type.
* Added a new config option `setWebviewDisplayOption(WebViewDisplayOption)` to control how Content and Feedback Widgets are displayed. 
  * `IMMERSIVE` mode (default): Full-screen display (except cutouts).
  * `SAFE_AREA` mode: Omits status bar, navigation bar and cutouts when displaying webviews.
* Added a new config option `disableGradualRequestCleaner()` to change request queue overflow behavior. When enabled, all overflowing requests are removed at once instead of in batches.
* Added a new method `requestQueue().addCustomNetworkRequestHeaders(Map<String,String>)` for providing or overriding custom headers after init .

* Mitigated a potential issue where Remote Config calls could have blocked the main UI thread processes.

* Immediate requests now will be run by parallel executor instead of serial by default.

## 25.4.4
* Improved disk size calculation in crash reports.
  
* Added a new function "recordMetrics(metricsOverride)" to send a device metrics request, accessible through the requestQueue interface.
* Added a new Consent option "metrics" for controlling "recordMetrics" method. (This has no effect on Session metrics.)
* Added "setRequestTimeoutDuration(requestTimeoutDuration)" init config method to change request timeout duration in seconds.

* Mitigated an issue displaying Content on API level 35 and above.

## 25.4.3
* Improved Health Check metric information.
* Improved Content display mechanics.

* Mitigated an issue that could have happened when navigating back from a Content.
* Mitigated a persistency issue with configuration provided SBS and its initial state.
* Mitigated an issue where SBS could have been fetched twice.

## 25.4.2
* Mitigated an issue where latest fetched behavior settings were replacing the current settings instead of merging.

## 25.4.1
* Improved request queue handling with a built-in backoff mechanism which is enabled by default.
* Added "disableBackoffMechanism()" init config method to disable backoff behavior.
* Added "disableSDKBehaviorSettingsUpdates()" init config method to disable server config updates.
* Added fullscreen support for feedback widgets.
* Extended the notification button URL handler to allow custom handling of URLs when notification buttons are clicked in the background.

* Deprecated "presentFeedbackWidget(widgetInfo, context, closeButtonText, devCallback)", replaced with "presentFeedbackWidget(widgetInfo, context, devCallback)" in the feedbacks.

## 25.4.0
* ! Minor breaking change ! Removed Secure.ANDROID_ID usage in device id generation. The SDK now exclusively uses random UUIDs for device id generation.
* ! Minor breaking change ! Server Configuration is now enabled by default. Changes made on SDK Manager > SDK Configuration on your server will affect SDK behavior directly.

* Added a Content feature method "refreshContentZone" that does a manual refresh.
* Extended server configuration capabilities of the SDK.
* Added a config method to provide server config in the initialization "setSDKBehaviorSettings(String)".
* Added a new interface "CountlyNotificationButtonURLHandler" to allow custom handling of URLs when notification buttons are clicked. Could be set by "CountlyConfigPush.setNotificationButtonURLHandler"

* Mitigated an issue that caused PN message data collision if two message with same ID was received.

* Removed the deprecated function "CountlyConfig.setIdMode(idMode)"

* Deprecated the experimental configuration function enableServerConfiguration.

## 25.1.1
* Mitigated an issue where after closing a content, they were not being fetched again.

## 25.1.0
* Improved content size management of content blocks.

* Mitigated an issue where, the action bar was overlapping with the content display.
* Improved the custom CertificateTrustManager to handle domain-specific configurations by supporting hostname-aware checkServerTrusted calls.

## 24.7.8
* Added a config option to content (setZoneTimerInterval) to set content zone timer. (Experimental!)

## 24.7.7
* Mitigated an issue where an automatically closed autostopped view's duration could have increased when opening new views
* Mitigated an issue where, on Android 35 and above, the navigation bar was overlapping with the content display.

## 24.7.6
* Added support for localization of content blocks.
* Mitigated an issue where visibility could have been wrongly assigned if a view was closed while going to background. (Experimental!)
* Fixed a bug where passing the global content callback was not possible.
* Mitigated an issue related to content actions navigation.
* Mitigated an issue that parsing internal content event segmentation.

## 24.7.5
* ! Minor breaking change ! All active views will now automatically stop when consent for "views" is revoked.

* The Android SDK now supports Android 15 (API level 35)
* The views will be stopped and restarted now while going to the background or foreground instead of resuming and pausing.
* Added further intent redirection vulnarability checks.
* Added new functions to ease the presenting the feedback widgets. Functions present the first matching feedback widget from the list.
  * presentNPS(Context)
  * presentNPS(Context, String)
  * presentNPS(Context, String, FeedbackCallback)
  * presentSurvey(Context)
  * presentSurvey(Context, String)
  * presentSurvey(Context, String, FeedbackCallback)
  * presentRating(Context)
  * presentRating(Context, String)
  * presentRating(Context, String, FeedbackCallback)

* Mitigated an issue where content communication was done twice.
* Mititgated an issue where a segmentation key was removed if it included a list with an unsupported value instead of sanitizing.
* Mitigated a concurrency issue while restarting stopped views.
* Fixed an issue where SDK was not able to set experimental visibility flag correctly by adding additional foreground state capture.

## 24.7.4
* Disabled caching for webviews.
* Expanded the flag (enablePreviousNameRecording) to add current view name as segmentation to custom events. (Experimental!)

* Fixed an issue where the validation of the parameters during content retrieval was improper.
* Mitigated an issue where a session could have started while the app was in the background when the device ID was changed (non-merge).
* Mitigated an issue that density calculation was missing while resizing content.
* Mitigated an issue where content fetching was enabled after initialization of the SDK.

## 24.7.3
* Automatic view pause/resumes are changed with stop/start for better data consistency.
* Added the config interface 'experimental' to group experimental features.
* Added a flag (enablePreviousNameRecording) to add previous event and view names as segmentation. (Experimental!)
* Added a flag (enableVisibilityTracking) to add app visibility info to views and events. (Experimental!)
* Added Content feature methods:
  * enterContentZone, to start Content checks (Experimental!)
  * exitContentZone, to stop Content checks (Experimental!)

## 24.7.2
* Mitigated an issue in the upload plugin that prevented the upload of a symbol file

## 24.7.1
* ! Minor breaking change ! Unsupported types for user properties will now be omitted, they won't be converted to strings.

* Added support for mixed type of immutable lists, arrays to client given segmentations and user properties.
* Added array, list and JSONArray support to the user properties.

* Mitigated issues where:
  * session was ending with device ID change without merge, when consent was not required and manual session control was enabled.
  * session was not starting after device ID change without merge, when consent was not required and automatic sessions were enabled.

## 24.7.0
* ! Minor breaking change ! User properties will now be automatically saved under the following conditions:
  * When an event is recorded
  * During an internal timer tick
  * Upon flushing the event queue
 
* Updated the internal request mechanism. Downgrading from this version is not recommended.

* Added support for array, List and JSONArray to all user given segmentations. They will support only mutable and ummutable versions of the primitive types. Which are:
  * String, Integer, int, Boolean, bool, Float, float, Double, double, Long, long
  * Keep in mind that float array will be converted to the double array by the JSONArray

* Mitigated an issue where remote config values caching was changing by device id change, not anymore. It is linked to the configuration "enableRemoteConfigValueCaching" now.
* Mitigated an issue related to the device ID by creating an internal migration.
* Resolved a problem where revoked consents were sent after changes without merging.
* Fixed a bug that caused the device ID to be incorrectly set after changes with merging.
* Mitigated an issue where on consent revoke, remote config values were cleared, not anymore.

* Change device id with merge not reporting session duration anymore.

## 24.4.1
* ! Minor breaking change ! Mitigated an issue where internal SDK limits did not apply

* Added support for Feedback Widget terms and conditions
* Added a new function "setID(newDeviceId)" which internally handles merge/non-merge selection while changing the device ID

* Mitigated an issue where the session duration could have been calculated wrongly after a device ID change without merge
* Mitigated an issue where a session could have continued after a device ID change without merge

## 24.4.0
* ! Minor breaking change ! If a manual session is already started, it will not be possible to call "BeginSession" without stopping the previous one 
* ! Minor breaking change ! If a manual session has not been started, it will not be possible to call "UpdateSession"
* ! Minor breaking change ! If a manual session has not been started, it will not be possible to call "EndSession"
* ! Minor breaking change ! Setting for enabling/disabling for native crash dumps will be always enabled

* Added an extended way of crash filtering
* Added SDK internal limits configuration interface

* Deprecated the following calls from "CountlyConfig":
  * "setMaxSegmentationValues(maxSegmentationValues)" instead use "sdkInternalLimits.setMaxSegmentationValues(maxSegmentationValues)"
  * "setMaxBreadcrumbCount(maxBreadcrumbCount)" instead use "sdkInternalLimits.setMaxBreadcrumbCount(maxBreadcrumbCount)"
  * "setCrashFilterCallback(crashFilterCallback)" instead use "crashes.setGlobalCrashFilterCallback(globalCrashFilterCallback)"
  * "enableCrashReporting()" instead use "crashes.enableCrashReporting()"
  * "setCustomCrashSegment(crashSegmentation)" instead use "crashes.setCustomCrashSegmentation(crashSegmentation)"
  * "setRecordAllThreadsWithCrash()" instead use "crashes.enableRecordAllThreadsWithCrash()"
  * "checkForNativeCrashDumps(checkForDumps)", it will be removed in the future, there is no replacement

## 24.1.1
* Added a new metric for detecting whether or not a device has a hinge

## 24.1.0
* ! Minor breaking change ! Tracking of foreground and background reporting for APM is now disabled by default
  
* Added a way to enable tracking of foreground and background reporting for APM

* Fixed a bug where sending a local picture with checksum was not possible
  
* Deprecated the following calls from "Apm" interface:
    * "triggerBackground"
    * "triggerForeground"
* Deprecated following functions from "CountlyConfig":
    * "setRecordAppStartTime(recordAppStartTime)" instead use "apm.enableAppStartTimeTracking()"
    * "setAppStartTimestampOverride(appStartTimestampOverride)" instead use "apm.setAppStartTimestampOverride(appStartTimestampOverride)"
    * "enableManualAppLoadedTrigger()" instead use "apm.enableManualAppLoadedTrigger()"
    * "enableManualForegroundBackgroundTriggerAPM()" will be deleted in the future

## 23.12.0
* Mitigated a rare issue related to handling request headers
* Added 'addSegmentationToViewWithID' method for adding segmentation to an ongoing view
* Added 'addSegmentationToViewWithName' method for adding segmentation to an ongoing view
  
## 23.8.4
* Mitigated an issue where the device ID was changed after exiting an AB experiment

## 23.8.3
* Added a config method to set a time limit after which the requests would be removed if not sent to the server: 'setRequestDropAgeHours'
* Added a call to enroll users to A/B tests when getting a remote config value: 'getValueAndEnroll'
* Added a call to enroll users to A/B tests when getting all remote config values: 'getAllValuesAndEnroll'
* Adding app version to every request

* Fixed crash for SDK34 BroadcastReceivers, now declared broadcast receiver not exported if API is 34 and up.

* Mitigated an issue where users could not enroll to an A/B tests if enrollment request has failed
* Mitigated an issue where users could not exit from A/B tests if removal request has failed

## 23.8.2
* Fixed APM bug where automatic foreground, background tracking would track wrong if the SDK was not initialized while the app was not in the foreground

## 23.8.1
* Adding an additional testing call for retrieving AB test experiment information

## 23.8.0
* ! Minor breaking change ! Manual view recording calls are now ignored when in automatic view recording mode.
* ! Minor breaking change ! If a manual session is already started, it will not be possible to call "BeginSession" without stopping the previous one 
* ! Minor breaking change ! If a manual session has not been started, it will not be possible to call "UpdateSession"
* ! Minor breaking change ! If a manual session has not been started, it will not be possible to call "EndSession"
* ! Minor breaking change ! If Application class is provided, the SDK will use the Application Activity lifecycle callbacks to react to "onStart", "onStop" and "onConfigurationChanged" callbacks. The manual calls will be ignored.

* Adding remaining request queue size information to every request
* Adding SDK health check requests after init
* Added protection for updating the push token. The same value can't be sent within 10 minutes it was sent last time.
* View duration moved from segmentation to the event body
* Added support for recording multiple views at the same time
* First view flag is now reset when a session ends and not when a session starts

* Push messaging mode is not reported anymore. Related calls have been deprecated.
* Deprecated the following calls:
  * Countly.sharedInstance().views().recordView(viewName)
  * Countly.sharedInstance().views().recordView(viewName, viewSegmentation)
  * Countly.sharedInstance().views().isAutomaticViewTrackingEnabled()

* Deprecated the init time configuration of 'setViewTracking(enable)'. Introduced replacement 'enableAutomaticViewTracking()'
* Deprecated the init time configuration of 'setAutoTrackingUseShortName(enable)'. Introduced replacement 'enableAutomaticViewShortNames()'
* Deprecated the init time configuration of 'setAutomaticViewSegmentation(segmentation)'. Introduced replacement 'setGlobalViewSegmentation(segmentation)'
* Deprecated the init time configuration of 'setAutoTrackingExceptions(exceptions)'. Introduced replacement 'setAutomaticViewTrackingExclusions(exclusions)'

## 23.6.0
* !! Major breaking change !! Automatically downloaded remote config values will no longer be automatically enrolled in their AB tests.
* ! Minor breaking change ! Remote config will now return previously downloaded values when remote-config consent is not given

* Introduced a new set of remote config methods
* Deprecated old remote config methods

* Fixed bug where recording views would force send all stored events
* Fixed bug where exiting temporary ID mode would create unintended requests

* Removed the deprecated enum "DeviceId.Type"
* Removed the deprecated value "ADVERTISING_ID" from the enum "DeviceIdType"
* Removed the deprecated function "Countly.changeDeviceIdWithoutMerge(type, deviceID)"
* Removed the deprecated function "Countly.changeDeviceIdWithMerge(deviceID)"
* Removed the deprecated function "Countly.getDeviceID()"
* Removed the deprecated function "Countly.getDeviceIDType()"
* Removed the deprecated function "Countly.enableTemporaryIdMode()"
* Removed the deprecated function "Countly.onCreate(activity)"
* Removed the deprecated function "Countly.isHttpPostForced()"
* Removed the deprecated function "Countly.isDeviceAppCrawler()"
* Removed the deprecated function "Countly.ifShouldIgnoreCrawlers()"
* Removed the deprecated function "Countly.flushRequestQueues()"
* Removed the deprecated function "Countly.doStoredRequests()"
* Removed the deprecated function "Countly.requestQueueOverwriteAppKeys()"
* Removed the deprecated function "Countly.requestQueueEraseAppKeysRequests()"
* Removed the deprecated function "CountlyConfig.setRemoteConfigAutomaticDownload(enabled, callback)"
* Removed the deprecated user profile interface accessed on "Countly.userData"


## 22.09.4
* Added server side configuration functionality. This is an experimental feature.
* Default max segmentation value count changed from 30 to 100
* Fixing bug that prevented device ID to be changed when there is no consent given

## 22.09.3
* Added "previous event ID" logic for non-internal events

## 22.09.2
* Deprecated the init time configuration of 'setEnableAttribution'
* Session update interval upper limit (10 minutes) has been lifted

## 22.09.1
* Fixed a bug where metric override values were not applying to crash metrics
* Fixed a bug where crash metrics sent the "manufacturer" value under the wrong key
* Fixed a bug where orientation events would have the same view ID as the previous view event
* Fixed a bug where automatic view tracking reported view duration with a duration of "0"
* Fixed a bug where view ID's were being reported incorrectly

## 22.09.0
* Fixed a race condition bug where a recorded event would have the wrong user properties in the drill database on the server. Now event queue is emptied (formed into a request) before recording any user profile changes.
* Events are now recorded with an internal ID.
* Added a variant of "esWriteCachesToPersistence" that has a callback to indicate if any writes were performed
* When calling "esWriteCachesToPersistence", no write to storage is performed if the same data would be written
* Expanded feedback widget functionality. Added ability to use rating widgets.
* Added functionality to access tags for feedback widgets.

## 22.06.2
* Fixed a bug that would throw a null pointer exception when calling "CountlyPush.displayNotification " and CountlyPush was not initialized 

## 22.06.1
* Fixed a bug that would throw a null pointer exception when calling "CountlyPush.onTokenRefresh" and CountlyPush was not initialized 

## 22.06.0
* Fatal crash reports will now be written in sync mode to shared preferences 
* Added explicit storage mode where the event queue and request queue are not written to persistent storage until a signal is given

* Added mitigations for rare crashes while updating remote config values
* Adding a init time cleanup procedure to remove any leftover temporary id requests

* Removed the deprecated "disableLocation" method
* Removed the deprecated "setLocation" method

## 22.02.3
* Added CountlyConfigPush object which is used during CountlyPush init.
* Added a way to add allowed package names for push notification intent security.
* Added a way to add allowed class names for push notification intent security.

## 22.02.2
* Added ability to record direct requests.

## 22.02.1
* Fixed bug that would be opening two intents for MainActivity when clicking on a push notification with a deep-link.

## 22.02.0
* Fixed notification trampoline restrictions in Android 12 using reverse activity trampolining implementation.
* Adding a call to provide user properties during initialization.

## 21.11.2
* Fixed bug that caused crashes when migrating from older versions that don't have a device ID type stored. When migrating from no device ID and no type, SDK will fall back to a generated ID. 
When migrating from device ID and no type, SDK will set id type to 'DEVELOPER_SUPPLIED' if a custom ID was provided during init. Otherwise the new type will be 'OPEN_UDID'. Adding handling for additional edge cases.

## 21.11.1
* Made 'ModuleDeviceId' public so that it would eliminate access issues for kotlin projects.

## 21.11.0
* !! Major breaking change !! Deprecating "ADVERTISING_ID" as device ID generation strategy. SDK will fall back to 'OPEN_UDID'. All "ADVERTISING_ID" device ID's will have their type changed to "OPEN_UDID". If the device will have a "null" device ID, a random one will be generated.
* !! Major breaking change !! Changing device ID without merging will now clear all consent. It has to be given again after this operation.
* !! Major breaking change !! Entering temporary ID mode will now clear all consent. It has to be given again after this operation.
* ! Minor breaking change ! Feedback widget callback has an additional callback. This will cause a compilation error that is trivial to fix by adding the override for the missing call.
* ! Minor breaking change ! Automatic "AdvertisingId" attribution has been removed from the SDK. A call is added for recording provided attribution values.
* ! Minor breaking change ! Automatic install referrer attribution in play stores has been removed. A call is added for recording such provided values.
* ! Minor breaking change ! Orientation tracking is now enabled by default. Can be turned off during init.
* ! Minor breaking change ! A few internal SDK limits are now introduced. The following limits are adjustable at initialization:
  * Maximum amount of provided segmentation in now 30 entries by default.
  * Maximum amount of breadcrumbs that can be recorded at once is now 100 by default.

* Device ID can now be changed when no consent is given
* Push notification now display/use the sent badge number. It's visualization depends on the launcher.
* Added new calls to report attribution.
* When recording internal events with 'recordEvent', the respective feature consent will now be checked instead of the 'events' consent. 
* Consent changes will now send the whole consent state and not just the "delta"
* Deprecated old user profile calls. Introduced a new API by which to change them.
* Added platform information to push actioned events

* Fixed bug where, on the start of a new session, the first view was not identified correctly
* Fixed bug where the rating widget callback would not be called when the widget is closed and there is no error
* Fixed potential deadlock issue

* Removed the deprecated "init" methods
* Removed the deprecated "recordEvent" methods
* Removed the deprecated "changeDeviceId" methods
* Removed the deprecated "setViewTracking" method
* Removed the deprecated "isViewTrackingEnabled" method
* Removed the deprecated "recordView" methods
* Removed the deprecated "setCustomCrashSegments" method
* Removed the deprecated "addCrashBreadcrumb" method
* Removed the deprecated "recordHandledException" methods
* Removed the deprecated "recordUnhandledException" methods
* Removed the deprecated "enableCrashReporting" method
* Removed the deprecated "startEvent" method
* Removed the deprecated "endEvent" methods
* Removed the deprecated "setDisableUpdateSessionRequests" method
* Removed the deprecated "enableParameterTamperingProtection" method
* Removed the deprecated "enablePublicKeyPinning" method
* Removed the deprecated "enableCertificatePinning" method
* Removed the deprecated "setPushIntentAddMetadata" method
* Removed the deprecated "setEnableAttribution" method
* Removed the deprecated "setEventQueueSizeToSend" method
* Removed the deprecated "setStarRatingDialogTexts" method
* Removed the deprecated "setIfStarRatingShownAutomatically" method
* Removed the deprecated "setStarRatingDisableAskingForEachAppVersion" method
* Removed the deprecated "setAutomaticStarRatingSessionLimit" method
* Removed the deprecated "getAutomaticStarRatingSessionLimit" method
* Removed the deprecated "getStarRatingsCurrentVersionsSessionCount" method
* Removed the deprecated "clearAutomaticStarRatingSessionCount" method
* Removed the deprecated "setIfStarRatingDialogIsCancellable" method
* Removed the deprecated "setHttpPostForced" method
* Removed the deprecated "setShouldIgnoreCrawlers" method
* Removed the deprecated "addAppCrawlerName" method
* Removed the deprecated "setRequiresConsent" method
* Removed the deprecated "createFeatureGroup" method
* Removed the deprecated "setConsentFeatureGroup" method
* Removed the deprecated "setConsent" method
* Removed the deprecated "giveConsent" method
* Removed the deprecated "removeConsent" method
* Removed the deprecated "removeConsentAll" method
* Removed the deprecated "getConsent" method
* Removed the deprecated "checkAllConsent" method
* Removed the deprecated "showFeedbackPopup" method
* Removed the deprecated "setRemoteConfigAutomaticDownload" method
* Removed the deprecated "remoteConfigUpdate" method
* Removed the deprecated "updateRemoteConfigForKeysOnly" method
* Removed the deprecated "updateRemoteConfigExceptKeys" method
* Removed the deprecated "getRemoteConfigValueForKey" method
* Removed the deprecated "remoteConfigClearValues" method
* Removed the deprecated "addCustomNetworkRequestHeaders" method
* Removed the deprecated "setLoggingEnabled" method

## 20.11.12
* Fixed bug due to "CLOSE_SYSTEM_DIALOGS" permission denial
* Adding an init time configuration option to set the maximum request queue size
* Updating the "compileSdkVersion" and "targetSdkVersion" to "31".
* Updating the "buildToolsVersion" to "31.0.0".

## 20.11.11
* Fixed a bug where events would be sent with a larger delay if SDK callbacks are not called
* Fixed a bug where "platform" and "app_version" were provided incorectly when retrieving the feedback widget data

## 20.11.10
* Fixed bug that would close manually recorded views early when automatic view recording is disabled

## 20.11.9
* Moving a push related broadcast receiver decleration to the manifest to comply with 'PendingIntent' checks
* Fixed issue with star rating lowest allowed value. Changing it from 0 to 1.
* Fixed bug that would prevent certain codepath to be executed if the Application class was not provided during init.
* Added additional protections in remote config logic to protect against rare crashes
* Increasing default event threshold to 100.
* Printing approximate data usage in logs when sending requests

## 20.11.8
* Minor tweaks. Changes related to publishing to MavenCentral

## 20.11.7
* Adding metric for the device manufacturer.
* Fixing potential issues by sending all available events before the "end session" request
  
## 20.11.6
* Fixed init time bug where the context from the provided application class was not used.
* Fixed init time bug which happened when location was disabled during init.

## 20.11.5
* Added option to enable additional push redirection protections

## 20.11.4
* Added a way to retrieve feedback widget data and manually report them
* Fixed bug where network request were retried too soon after a failed request

## 20.11.3
* Removed thrown exceptions in places where that is possible

## 20.11.2
* Added SDK log listener
* Refactored all logs to use the new logging mechanism
* Fixed bug where manual session control calls were working even when not enabled

## 20.11.1
* Lessened push notification security restrictions
* Added a default way to acquire app start timestamp for APM
* Added a way to override the current app start timestamp for APM
* Added manual trigger for when app has finished loading for APM
* Added manual foreground/background triggers for APM

## 20.11.0
* !! Consent change !! To record orientation you now need to give "user" consent
* !! Consent change !! To use remote config, you now need to give "remote-config" consent
* !! Push breaking changes !! Due to a security vulnerability the following permission need to be added to your app manifest:
  '
  <uses-permission android:name="${applicationId}.CountlyPush.BROADCAST_PERMISSION" />
  '
  To make these breaking changes noticable, the broadcast listener id 'NOTIFICATION_BROADCAST' has been replaced with 'SECURE_NOTIFICATION_BROADCAST'

* Added survey, nps feature
* Added retries to push media download
* Added call that removes all server requests that don't have the currently set appKey
* Added call that updates all server requests so that all of them have the currently set appKey
* Update breakpad for native exception catching
* Symbol upload tool now sends the used breakpad version
* Reworked openID device ID to not be a separate service  
* Sending device type (phone, tablet, tv) as part of metrics
* Reworked location data persistence and when it is sent. It's recommended to recheck your app to see if it's still behaving as expected.
* Deprecated CountlyConfig constructor that takes 'Context'. Added new constructor that also takes the Application class instead of 'Context'
* Initialising the SDK without providing the application class is not deprecated
* Fixed a push consent edge case bug where it would have been counted when set in the past
* Fixed a push consent bug where 'anyConsent' would have returned true when no consent would have been set
* Fixed a bug regarding temporary ID mode transitioning device ID's which would merge it to the previous value
* Fixed init time openUDID bug which made it less persistent than required
* Fixed potential multithreaded synchronization issues
* Fixed location url encoding bug
* Fixed init issue where the device ID was not saved and could be changed by changing it's value during next init

## 20.04.5
* Replacing sha-1 hash with sha-256 hash for requests.
* Adding apm calls for cancelTrace, cancelAllTraces, recordNetworkTrace
* Adding option to use Huawei push notifications
* making tweaks to APM key validation logic

## 20.04.4
* Adding metric override feature
* Adding functionality to override SDK name and SDK version strings
* Fixed an issue in the network request retry logic
* Removed requirement for any consent to be set before device ID can be changed.
* Mitigating issue which would happen if push token is refreshed before SDK is initialized.
* Fixed the sending of empty event collections in cases where event sending was forced.

## 20.04.3
* Adding fallback cache to CountlyPush for cases where the SDK is not initialised
* Fixed bug which happened when consent was required but no consent was provided during init

## 20.04.2
* Fixed bug where data was not removed from the URL in case of forced http POST
* Fixed HTTP post issue with remote config and rating widget

## 20.04.1
* Changing permissions for modules so that they are accessible from kotlin

## 20.04
* Adding functionality for filtering crashes
* Adding functionality to set segmentation for automatic and manual views
* Adding functionality to ignore activities for automatic view tracking
* Adding functionality to track orientation changes
* Adding call to manually record user rating without showing any UI
* Adding call to record an event with a given timestamp
* Adding call to cancel a timed event
* Adding manual session control
* Adding option to set tamper protection salt in config object
* Adding calls to give and remove consent to all features at the same time
* Adding a way to change the session update timer interval
* Adding call to set notification accent color
* Adding APM functionality to record app start time
* Adding APM functionality to record custom traces
* Adding APM functionality to record network request traces
* Adding APM functionality to record app time spent in foreground and background
* Adding remote config call to get all saved values
* Moving crash, event, view, rating related calls to a separate modules
* Deprecating functions that are being put into modules
* Migrated to AndroidX
* Improved internal time management which fixes inconsistencies that could arrise on day changes
* Fixed a bug where deep links from notifications did not include the sent message as part of the intent
* Removing deprecated "addCrashLog" call
* Removing deprecated "logException" call
* Removing deprecated "setCustomUserData" call
* Removing deprecated "setUserData" call

## 19.09.3
* Fixed a bug that did not add the link to the push dialog button.
  
## 19.09.2
* Fixed a bug that did not add links to push buttons.

## 19.09.1
* Applying null pointer exception mitigations to immediate request maker.

## 19.09
* Adding feature to flush all requests in the queue
* Adding CountlyConfig object which is used during init
* Added call to try to complete stored requests
* Merging Push module with SDK module
* Fixing a potential 'null' bug for push
* Fixing a consent bug which disabled features when consent was not enabled
* Fixed a race condition bug when sending push token to server
* Fixed remote config bug during init when no device ID was available
* Fixed bug with events not using the provided event duration.
* Fixing issue that automated star rating session count was not cleared when changing device ID
* Removing GCM push support

## 19.02.3
* Adding support for native crash handling and symbolication

## 19.02.2
* Fixing bug with location data not being erased during begin_session
* Fix potential issue with push Activity

## 19.02.1
* fixing endEvent bug that ignores provided "count" and "sum" values

## 19.02
* Added remote config
* Star rating requests now use the same urlConnection as other requests
* Added functionality for adding custom header key/value pairs to every request

## 18.08.1
* Fixed bug with events getting unrelated segmentation fields added
* Added flags to push action intent
* Refactored push URL action handling

## 18.08
* Added functionality for webView user rating popup dialog
* Added call for recording unhandled exceptions
* Added 10 second delay before merging device Id's
* Added functionality for sending integers and doubles with segmentation, instead of just strings
* Added call to record exception with a throwable
* Improved Countly SDK logging messages
* SDK now tries to send messages in it's timer event when in the background
* Limited the size of crash logs to 10k characters
* Limited the size of breadcrumbs to 1000 characters
* Limited the amount of breadcrumbs to 1000 entries. If a newer one is added, the oldest one is discarded
* Fixed a deviceId changing related bug
* Fixed a bug for setting push consent before init

## 18.04
* Added functionality for GDPR (giving and removing consent for features)
* Added separate module for FCM push notifications

## 18.01.2
* Fixing a crash in messaging because of null context 
  
## 18.01.1
* Fixing small push notification accent color bug
* Properly deleting cached location data 
* Improving debug and log messages

## 18.01
* Changes made how location data is passed and handled
* Adding option to disable sending of location data (it can be reenabled later)
* Adding option to add a large icon and accent color to push notifications
* Adding option to add meta information to push notification intents

## 17.09.2
* Adding option to override the icon for push notifications

## 17.09.1
* Adding additional calls for manipulating the star rating dialog

## 17.09
* Fixed app crawler filtering & ANR if substantially changing device date back in time

## 17.05
* Added Rich Push Notifications support (attachments and custom action buttons)
* Added functionality to ignore app crawlers
* Added calls to retrieve device ID and ID type
* Added call see if onStart has been called at least once

## 16.12.3
* Adding certificate pinning in addition to public key pinning

## 16.12.02
* Changing automatic star rating default behaviour (disabling it)
* Removing Context as a needed field from some function calls

## 16.12.01
* Added additional meta data to each API request
* Added support for the star rating plugin
* Added option to force HTTP POST for all requests
* Added support for optional parameters during initialization

## 16.02
* Views support
* User data part updated

## 15.08.01
* Lowering required API level back to 9

## 15.08
* Bug fixes:
  * Incorrect handling of empty review message #50
  * Change GCM registration ID whenever sender ID changed #51

## 15.06
* Bug fixes & other improvements
* Attribution analytics
* Crash reports
