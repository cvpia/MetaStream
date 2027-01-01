-keep class androidx.media3.decoder.ffmpeg.** { *; }
-dontwarn org.jellyfin.**

# Gson reflective models (release R8)
-keepattributes Signature,*Annotation*,EnclosingMethod,InnerClasses
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class app.metastream.core.Models { *; }
-keep class app.metastream.core.Models$* { *; }
-keep class app.metastream.core.CueGateway$* { *; }
-keep class app.metastream.core.SubtitleCtl$* { *; }
-dontwarn com.google.gson.**
