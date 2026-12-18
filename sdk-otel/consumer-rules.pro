# OpenTelemetry names classes of optional artifacts and annotations that this module does not bring. None is used at runtime.
-dontwarn com.google.auto.value.**
-dontwarn io.opentelemetry.api.incubator.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# CountlyOtelInterceptor needs OkHttp. An app without it can still keep all of Countly's classes.
-dontwarn okhttp3.Call,okhttp3.HttpUrl,okhttp3.Interceptor*,okhttp3.Request*,okhttp3.Response

# Java classes of Android 8.0, missing below compileSdk 26. CountlyOtel.init logs an error where a device lacks them.
-dontwarn java.time.Clock,java.time.Instant,java.util.Base64*
