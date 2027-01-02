# R8 shrink + obfuscate, one universal APK.
# EgyMayor default + FFmpeg audio JNI (Ahmed
# 2027-01-02): JNI class/method names are fixed by
# libffmpegJNI.so symbols and JNI_OnLoad FindClass,
# keep them exact. Manifest components keep names
# (system instantiates them). Everything else may
# shrink/obfuscate.
-keep class com.egymayor.muse.MainActivity { <init>(); }
-keep class com.egymayor.muse.PlayerActivity { <init>(); }
-keep class com.egymayor.muse.InstallReceiver { <init>(); }
-keep class com.egymayor.muse.Receivers { <init>(); }
-keep class com.egymayor.muse.CacheFileProvider { <init>(); }
-dontnote **

-keep class com.google.android.exoplayer2.ext.ffmpeg.FfmpegLibrary { *; }
-keep class com.google.android.exoplayer2.ext.ffmpeg.FfmpegAudioDecoder { *; }
-keep class com.google.android.exoplayer2.decoder.SimpleDecoderOutputBuffer { *; }
-keep class com.egymayor.muse.FfmpegVideo { native <methods>; }
-keep class com.egymayor.muse.FfmpegDemux { native <methods>; }
-keep class com.egymayor.muse.FfmpegDemux$Reader {
  public int read(java.nio.ByteBuffer,int);
  public long seek(long,int);
  public long size();
}
