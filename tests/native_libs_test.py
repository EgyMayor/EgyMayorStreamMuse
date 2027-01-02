#!/usr/bin/env python3
"""APK packaging gate: FFmpeg audio native libs.

EgyMayor Player default + FFmpeg decoders (Ahmed
2027-01-02, supersedes under-500,000/no-native
gate): APK carries exactly libffmpegJNI.so for
arm64-v8a + armeabi-v7a (deflated, extracted
at install), JNI shim classes in dex, no
Exo/IJK/Media3/Guava player, manifest components
survive R8, size 4,000,000-6,500,000 bytes (v236 avformat demux both ABIs, Ahmed rebuild core; Shamel 25.6MB).
Run: python3 tests/native_libs_test.py <apk>
Wired into build.sh on unsigned and signed APKs.
"""
import os
import sys
import zipfile

passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
    else:
        failed += 1
        print(f"FAIL: {name} {detail}")


def main():
    apk = sys.argv[1] if len(sys.argv) > 1 else \
        "build/unsigned.apk"
    size = os.path.getsize(apk)
    check("APK 4,000,000-6,500,000 bytes (FFmpeg avformat both ABIs)",
          4_000_000 < size < 6_500_000, str(size))
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        check("classes.dex present", "classes.dex" in names)
        libs = sorted(n for n in names
                      if n.startswith("lib/"))
        check("exactly FFmpeg .so both ARM ABIs",
              libs == ["lib/arm64-v8a/libffmpegJNI.so",
                       "lib/armeabi-v7a/libffmpegJNI.so"],
              str(libs))
        for lib, machine in (
                ("lib/arm64-v8a/libffmpegJNI.so", 183),
                ("lib/armeabi-v7a/libffmpegJNI.so", 40)):
            if lib in names:
                head = z.read(lib)[:20]
                check(f"{lib} ELF machine {machine}",
                      head[:4] == b"\x7fELF"
                      and int.from_bytes(
                          head[18:20], "little")
                      == machine)
                info = z.getinfo(lib)
                check(f"{lib} deflated in APK",
                      info.compress_type
                      == zipfile.ZIP_DEFLATED)
        check("no bundled fonts",
              not any(n.lower().endswith(
                  (".ttf", ".otf")) for n in names),
              str(sorted(n for n in names
                         if n.lower().endswith(
                             (".ttf", ".otf")))))
        dex = b"".join(z.read(n) for n in names
                        if n.startswith("classes")
                        and n.endswith(".dex"))
        for label, needle in [
                ("no Media3 in dex", b"Landroidx/media3/"),
                ("no Exo player in dex",
                 b"Lcom/google/android/exoplayer2/"
                 b"ExoPlayer;"),
                ("no IJK in dex",
                 b"Ltv/danmaku/ijk/media/player/"
                 b"IjkMediaPlayer;"),
                ("no Guava in dex",
                 b"Lcom/google/common/util/concurrent/"
                 b"ListenableFuture;")]:
            check(label, needle not in dex)
        for label, needle in [
                ("FFmpeg JNI decoder in dex",
                 b"Lcom/google/android/exoplayer2/ext/"
                 b"ffmpeg/FfmpegAudioDecoder;"),
                ("FFmpeg JNI library in dex",
                 b"Lcom/google/android/exoplayer2/ext/"
                 b"ffmpeg/FfmpegLibrary;"),
                ("FFmpeg output buffer in dex",
                 b"Lcom/google/android/exoplayer2/"
                 b"decoder/SimpleDecoderOutputBuffer;")]:
            check(label, needle in dex)
        for comp in ("MainActivity", "PlayerActivity",
                     "InstallReceiver", "Receivers",
                     "CacheFileProvider"):
            check(f"manifest component {comp} in dex",
                  f"Lcom/egymayor/muse/{comp};"
                  .encode() in dex)
    print(f"native libs: {passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
