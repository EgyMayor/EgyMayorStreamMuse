# R8 shrink, one universal APK. Keep app + reflection-loaded classes.
# App classes are direct-package only.
-keep,allowshrinking class com.egymayor.muse.* { *; }
# Media3 must not be renamed/optimized by our old R8 (8.2.33):
# since R8 + Media3 1.8.1 (v0.9.82) nothing played on Media3
# (Live/Movies/Series/Quran/preview/safe player), Built-in fine.
# Shrinking unused Media3 classes is still allowed; names and
# members of everything kept stay exact. Playback > 0.5 MB.
-keep,allowshrinking class androidx.media3.** { *; }
-keep,allowshrinking interface androidx.media3.** { *; }
-dontoptimize
# FFmpeg JNI: native symbols + JNI_OnLoad FindClass bind by exact
# class/method name (FfmpegLibrary, FfmpegAudioDecoder, native
# callback setOutputBuffer). Keeping only the renderer renamed the
# rest, library load failed, FFmpeg silently unavailable (AC3
# episodes runtime-check, Ahmed 2026-12-16).
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.smoothstreaming.SsMediaSource$Factory { <init>(...); }
-keep class com.egymayor.muse.CacheFileProvider { *; }
-keep class * extends android.app.Activity { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.content.ContentProvider { *; }
-keep,allowshrinking class com.google.android.exoplayer2.** { *; }
-keep,allowshrinking interface com.google.android.exoplayer2.** { *; }
-dontwarn androidx.**
-dontwarn com.google.common.**
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontnote **
# Media3 1.8.1 loudness controller is API 35+, gated at
# runtime; android.jar 34 lacks it.
-dontwarn android.media.LoudnessCodecController**
# IJK JNI_OnLoad FindClass/RegisterNatives binds exact
# classes unused from Java (FFmpegApi, IjkMediaException,
# IAndroidIO, IMediaDataSource...). allowshrinking removed
# them: JNI_OnLoad failed, then every retry in the process
# said "failed on a previous attempt" (GSY, Android 14
# Allwinner, v0.9.168). Keep the whole package unshrunk.
-keep class tv.danmaku.ijk.** { *; }
-keep interface tv.danmaku.ijk.** { *; }
# AltR reflection: ExoPlayer2 R stub reads Media3 R$string
# fields by name (AltR.id). Shrinking/renaming either side
# silently zeroes every alt string ID.
-keep class com.egymayor.muse.AltR { *; }
-keep class androidx.media3.exoplayer.R$string { *; }
-keep class com.google.android.exoplayer2.core.R { *; }
-keep class com.google.android.exoplayer2.core.R$* { *; }
# Guava ListenableFuture is the real class (empty
# listenablefuture stub jar is no longer dexed); Media3/Exo
# bind it by exact name across engines.
-keep class com.google.common.util.concurrent.ListenableFuture { *; }
