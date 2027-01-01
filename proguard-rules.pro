# R8 shrink, one universal APK. Keep app + reflection/JNI classes.
-keep,allowshrinking class com.egymayor.muse.* { *; }
-dontoptimize
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.egymayor.muse.CacheFileProvider { *; }
-keep class * extends android.app.Activity { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.content.ContentProvider { *; }
# ExoPlayer2 names kept (allowshrinking): reflection/source
# factories + R$string resource IDs bind by exact name.
-keep,allowshrinking class com.google.android.exoplayer2.** { *; }
-keep,allowshrinking interface com.google.android.exoplayer2.** { *; }
-keep class com.google.android.exoplayer2.core.R { *; }
-keep class com.google.android.exoplayer2.core.R$* { *; }
# IJK JNI_OnLoad FindClass/RegisterNatives binds exact
# classes unused from Java (FFmpegApi, IjkMediaException,
# IAndroidIO, IMediaDataSource...). allowshrinking removed
# them: JNI_OnLoad failed (v0.9.168). Keep whole package.
-keep class tv.danmaku.ijk.** { *; }
-keep interface tv.danmaku.ijk.** { *; }
# Guava ListenableFuture is the real class (empty stub
# never dexed); Exo binds it by exact name.
-keep class com.google.common.util.concurrent.ListenableFuture { *; }
-dontwarn androidx.annotation.**
-dontwarn androidx.core.**
-dontwarn com.google.common.**
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontnote **
# Exo FFmpeg audio: DefaultRenderersFactory loads
# FfmpegAudioRenderer by reflection only; JNI binds
# FfmpegLibrary/FfmpegAudioDecoder native names.
# allowshrinking above would drop the whole package.
-keep class com.google.android.exoplayer2.ext.ffmpeg.** { *; }
