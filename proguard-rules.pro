# R8 shrink, one universal APK. Keep app + reflection-loaded classes.
-keep class com.egymayor.muse.** { *; }
# FFmpeg JNI: native symbols + JNI_OnLoad FindClass bind by exact
# class/method name (FfmpegLibrary, FfmpegAudioDecoder, native
# callback setOutputBuffer). Keeping only the renderer renamed the
# rest, library load failed, FFmpeg silently unavailable (AC3
# episodes runtime-check, Ahmed 2026-12-16).
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(...); }
-keep class androidx.core.content.FileProvider { *; }
-keep class * extends android.app.Activity { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.content.ContentProvider { *; }
-dontwarn androidx.**
-dontwarn com.google.common.**
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontnote **
