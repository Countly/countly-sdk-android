# Shipped inside the AAR and applied to the integrating app's R8 run.
#
# Platform classes the SDK touches only behind Build.VERSION.SDK_INT checks, so they are never loaded
# on devices that lack them. An app compiling against an older SDK (24 and up is supported) has none
# of them in its android.jar, and R8 fails such a build with "Missing class" unless told the
# references are expected. This tells it.
-dontwarn android.app.usage.StorageStatsManager
-dontwarn android.graphics.Insets
-dontwarn android.view.DisplayCutout
-dontwarn android.view.WindowInsets$Type
-dontwarn android.view.WindowInsetsController
-dontwarn android.view.WindowMetrics

# An override of a callback that came with API 29. An app compiling against an older SDK does not have it in its
# android.jar, and R8 would remove the override without a word: the link of an activity that Android restored would
# then be recorded again in apps that pass no saved state to super.onCreate.
-keepclassmembers class ly.count.android.sdk.CountlyLifecycleDispatcher {
    public void onActivityPreCreated(android.app.Activity, android.os.Bundle);
}

# Not one of ours: at compileSdk 25 or lower, AGP's core-lambda-stubs.jar declares this class but omits
# it, and R8 reports the dangling reference whenever any lambda (the SDK has some) is in the build. Lambdas
# are rewritten to plain classes, so nothing touches it at runtime; this only silences the bogus report.
-dontwarn java.lang.invoke.MethodHandleInfo

# The Play, HUAWEI and Samsung install referrer libraries are optional dependencies: their readers reference
# them only after checking at runtime that the app includes them. Apps without it would otherwise fail R8 with
# "Missing class".
-dontwarn com.android.installreferrer.**
-dontwarn com.huawei.hms.ads.installreferrer.**
-dontwarn com.samsung.android.sdk.sinstallreferrer.**
