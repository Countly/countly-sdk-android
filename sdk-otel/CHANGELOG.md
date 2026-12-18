## XX.XX.XX
* First release (Experimental!). Add it as `ly.count.android:sdk-otel` next to the Android SDK to record OpenTelemetry traces, metrics and logs.
* "CountlyOtel.init(CountlyOtelConfig)" starts it, and "startSpan", "recordMetric", "emitLog" and "reportTrace" of "CountlyOtel" record with it.
* It sends to the Countly server, or to another OTLP/HTTP address set with "setEndpoint(String)".
* It needs the "apm" consent when consent is required. Removing the consent drops what was not sent yet. After a device ID change without merge, what the earlier user allowed is still sent under their device ID, with an SDK later than 26.8.1.
* "setSampleRate(double)" below 1 still sends a trace outside the share when one of its spans failed, recorded an exception or took longer than "setKeepSlowerThanMillis(int)" (3000 ms by default), and each sent span says in its trace state how many spans it stands for.
* It follows the SDK behavior settings: with tracking turned off it records nothing, and with networking turned off it sends nothing. In temporary device ID mode it waits and then sends with the new device ID.
* "setAutoInstrument(true)" records screen changes, uncaught exceptions, and memory, CPU, storage and battery metrics. It is off by default.
* "CountlyOtelInterceptor" records the requests of the OkHttpClient it is added to. Requests made with HttpURLConnection are not traced automatically.
* It declares OpenTelemetry 1.55.0, which Android Gradle Plugin 7.4 can build. With 8.1 or later, an app can raise it: `implementation 'io.opentelemetry:opentelemetry-sdk:1.69.0'`.
* An app with a `minSdk` below 26 has to enable core library desugaring to use it. Without desugaring, telemetry logs an error and stays off on Android versions below 8.0.
