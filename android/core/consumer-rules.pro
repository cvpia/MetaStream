# FSPlayer (ijkplayer + FFmpeg) — AAR 自带 proguard.txt 已保留原生入口类，
# 这里额外保留给 native 回调的 IMediaDataSource 实现与播放容器。
-keep class app.metastream.core.IsoMediaSource { *; }
-keep interface com.debugly.fsplayer.player.misc.IMediaDataSource { *; }
-keep class com.debugly.fsplayer.player.FSPlayer { *; }
-keep class com.debugly.fsplayer.player.FSTrackInfo { *; }
-keep class com.debugly.fsplayer.player.FSMeta { *; }
-keep class com.debugly.fsplayer.player.FSMeta$* { *; }
-dontwarn com.debugly.fsplayer.**

# Gson reflective models (release R8)
-keepattributes Signature,*Annotation*,EnclosingMethod,InnerClasses
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class app.metastream.core.Models { *; }
-keep class app.metastream.core.Models$* { *; }
-keep class app.metastream.core.CueGateway$* { *; }
-keep class app.metastream.core.SubtitleCtl$* { *; }
-dontwarn com.google.gson.**
