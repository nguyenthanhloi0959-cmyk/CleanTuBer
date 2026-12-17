# NewPipeExtractor / Rhino
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.mozilla.javascript.**

# OkHttp / Retrofit / Gson
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature
-keepattributes *Annotation*
-keep class retrofit2.** { *; }
-keep class com.google.gson.** { *; }
-keep class com.cleantuber.app.data.update.** { *; }
-keepclassmembers class com.cleantuber.app.data.update.** { *; }

# Haze
-dontwarn dev.chrisbanes.haze.**
