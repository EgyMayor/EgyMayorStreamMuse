# FFmpeg audio engine for EgyMayorStreamMuse

> v0.9.172 decision (2027-01-01): Media3 removed, ExoPlayer2 2.19.1
> default. Ahmed approved the native rebuild ("ok Fix all", 2027-01-01).
> Native side DONE 2027-01-01: `libffmpegJNI.so` rebuilt for
> arm64-v8a + armeabi-v7a at ANDROID_ABI=21 (app minSdk 21; previous
> .so was ABI 24), JNI symbols renamed
> `Java_androidx_media3_decoder_ffmpeg_*` ->
> `Java_com_google_android_exoplayer2_ext_ffmpeg_*`, and JNI_OnLoad
> FindClass / growOutputBuffer signature updated to
> `com/google/android/exoplayer2/ext/ffmpeg/FfmpegAudioDecoder` /
> `(Lcom/google/android/exoplayer2/decoder/SimpleDecoderOutputBuffer;I)`
> (verified against exoplayer-core/decoder 2.19.1 AARs:
> DefaultRenderersFactory reflects
> `com.google.android.exoplayer2.ext.ffmpeg.FfmpegAudioRenderer`).
> Java port still pending: `src/` below is still the Media3 1.4.1
> sources; they must move to package
> `com.google.android.exoplayer2.ext.ffmpeg` and adapt to Exo2 2.19.1
> decoder APIs before packaging. The Integration section below is the
> old Media3 plan and is superseded by that port. Exo stays 2.19.1.

Fixes "no sound" on channels whose audio is AC3 / E-AC3 / DTS / TrueHD
(and other formats cheap TV boxes have no hardware decoder for), by
adding Media3's FFmpeg audio decoder extension, built from source.

## What is here

| Path | What |
|---|---|
| `jniLibs/arm64-v8a/libffmpegJNI.so` | 1,726,112 bytes, stripped, 16 KB page aligned, API 21, Exo2 JNI symbols |
| `jniLibs/armeabi-v7a/libffmpegJNI.so` | 1,609,556 bytes, stripped, API 21, Exo2 JNI symbols |
| `src/androidx/media3/decoder/ffmpeg/*.java` | Media3 1.4.1 `decoder_ffmpeg` Java sources (Apache-2.0 headers kept). `ExperimentalFfmpegVideoRenderer.java` intentionally omitted (audio only). |
| `jni/ffmpeg_jni.cc` | Media3 1.4.1 JNI shim (Apache-2.0), JNI names/FindClass renamed to Exo2 package |
| `libs/checker-qual-3.33.0.jar` | Compile-time annotation jar required by `FfmpegLibrary.java` (MIT) |
| `build-ffmpeg-audio.sh` | Reproducible rebuild script |
| `licenses/` | Apache-2.0 (Media3), FFmpeg LGPL-2.1 text + LICENSE.md |

SHA-256:
- arm64-v8a: `77e784b61171bec4104e6d5b553756f632bc0f4d98557d26ed723159c4833af1`
- armeabi-v7a: `a40c8a8a8497d7a9264841b0d0452877a4f8d8ff39e01a78904af22089be0cc0`

Verified: `file` reports aarch64 / ARM EABI5 ELF shared objects;
all 9 JNI symbols the Java classes declare are exported
(`FfmpegLibrary_ffmpeg{GetVersion,GetInputBufferPaddingSize,HasDecoder}`,
`FfmpegAudioDecoder_ffmpeg{Initialize,Decode,GetChannelCount,GetSampleRate,Reset,Release}`);
`DT_NEEDED` is only system libraries (libandroid, liblog, libm, libz,
libdl, libc) — C++ STL is statically linked, so no `libc++_shared.so`
needs packaging. `.note.android.ident` API level is 21 (0x15) in both
files and every undefined symbol exists in the NDK API-21 stubs.
Java sources compile against the app's existing
Media3 1.4.1 jars, and a test APK with the `.so` files packaged,
page-aligned (`zipalign -p`) and signed builds successfully.
Not device-tested (no TV box here).

## Decoders included (17)

`aac ac3 eac3 dca truehd mlp mp3 mp2 mp1 vorbis opus flac alac
amrnb amrwb pcm_mulaw pcm_alaw`

These cover every MIME type Media3 1.4.1's `FfmpegLibrary.getCodecName`
maps (AAC, MPEG L1/L2/L3, AC3, E-AC3 incl. JOC, TrueHD, DTS/DTS-HD,
Vorbis, Opus, AMR-NB/WB, FLAC, ALAC, µ-law/A-law). Note DTS is the
`dca` decoder. No video decoders, no encoders, no formats/filters —
audio decoding only, same approach as EgyMayor Stream / Shamel.

## How it was built (exact)

- Media3: `git clone --depth 1 --branch 1.4.1 https://github.com/androidx/media.git`
  (commit `c35a9d62baec57118ea898e271ac66819399649b`), module
  `libraries/decoder_ffmpeg`. This module is not on Google Maven by
  design (ExoPlayer issue 2781), hence building from source.
- FFmpeg: `git clone --depth 1 --branch release/6.0 https://github.com/FFmpeg/FFmpeg.git`
  (6.0.2, commit `573f2b8`), the version Media3 1.4.1's README recommends.
- NDK: r26b from `https://dl.google.com/android/repository/android-ndk-r26b-linux.zip`
  (the version Media3 1.4.1's README says the build was tested with).
- Configure (per ABI, adapted from upstream `build_ffmpeg.sh`, trimmed
  to the two ARM ABIs; upstream also builds x86/x86_64):
  `--target-os=android --enable-static --disable-shared
  --disable-everything --enable-swresample` + `--enable-decoder=<each above>`,
  `ANDROID_ABI=21` (= app minSdk 21; rebuilt 2027-01-01, was 24), armv7-a/softfp and armv8-a.
  Configure reports `License: LGPL version 2.1 or later`, no external
  libraries.
- JNI link: `clang++ -shared -fPIC -O2 -static-libstdc++ ffmpeg_jni.cc`
  against static `libavcodec/libswresample/libavutil`, `-landroid -llog
  -lm -lz`; arm64 also `-Wl,-Bsymbolic` (required NDK 23.1+, ExoPlayer
  issue 9933) and `-Wl,-z,max-page-size=16384` (16 KB page devices);
  then `llvm-strip`.

To rebuild: download NDK r26b + FFmpeg release/6.0 as above, then
`NDK_PATH=... FFMPEG_PATH=... ./build-ffmpeg-audio.sh` (~3 min).

## Integration (for the main agent — not yet applied)

1. Copy Java sources into the app source tree (build.sh already
   compiles everything under `src/`):
   `cp -r audio-engine/src/* src/`
2. Copy the annotation jar so javac/d8 see it:
   `cp audio-engine/libs/checker-qual-3.33.0.jar libs/`
   (219 KB jar; only annotation classes. Without it javac fails on
   `org.checkerframework.checker.nullness.qual.MonotonicNonNull`.)
3. Package native libs in `build.sh`, after the dex is added and
   before zipalign. Stored (uncompressed) + page alignment lets
   Android mmap the `.so` directly from the APK:
   ```bash
   mkdir -p build/lib/arm64-v8a build/lib/armeabi-v7a
   cp audio-engine/jniLibs/arm64-v8a/libffmpegJNI.so build/lib/arm64-v8a/
   cp audio-engine/jniLibs/armeabi-v7a/libffmpegJNI.so build/lib/armeabi-v7a/
   cd build && zip -q -0 unsigned.apk lib/arm64-v8a/libffmpegJNI.so \
       lib/armeabi-v7a/libffmpegJNI.so && cd ..
   ```
   and change zipalign to `"$BT/zipalign" -f -p 4 ...` (`-p` page-aligns
   stored `.so` files). No manifest change needed.
4. PlayerActivity: `DefaultRenderersFactory` already sets
   `EXTENSION_RENDERER_MODE_ON`, which loads
   `androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer` by reflection
   once the class + `.so` are present — so strictly, no code change is
   required. **Recommended:** switch to
   `EXTENSION_RENDERER_MODE_PREFER`. Reason: many TV boxes *claim*
   AC3/E-AC3 support via a passthrough-only MediaCodec that then
   produces silence on TV speakers; with `MODE_ON` Media3 trusts that
   claim and never tries FFmpeg. `PREFER` puts FFmpeg first (it
   downmixes to PCM, always audible) — this is what EgyMayor Stream
   and Shamel do. Trade-off: AAC/MP3 also decode in software
   (negligible CPU on any box that can decode video).
   Optional diagnostics: log `FfmpegLibrary.isAvailable()` /
   `getVersion()` in the player/settings about screen.
   Harmless log line to expect: DefaultRenderersFactory also probes
   for `ExperimentalFfmpegVideoRenderer`, which we omit; it logs
   "Error instantiating FFmpeg extension" for the video renderer only
   and still loads the audio renderer (verified in the 1.4.1
   `DefaultRenderersFactory` bytecode: separate reflection loads).

## APK size impact

Current v0.5.0 APK: 2.5 MB. With both ABIs stored uncompressed:
**5.7 MB** (+3.2 MB). Alternatives:
- Deflate the `.so` files in the APK (drop `-0`/`-p`): ~4.3 MB total
  (each `.so` deflates to ~0.88 MB), at the cost of extraction at
  install time and disk space.
- Per-ABI APKs: ~4.2 MB (arm64) / ~4.1 MB (armv7) stored.
Universal stored is simplest for the GitHub self-updater (one APK).

## Licences / compliance

- Media3 `decoder_ffmpeg` Java + JNI code: Apache-2.0 (headers kept,
  full text in `licenses/Media3-Apache-2.0.txt`).
- FFmpeg: built **LGPL-2.1-or-later only** — no `--enable-gpl`, no
  `--enable-nonfree`, no external libraries (configure confirms).
  All 17 decoders are native FFmpeg decoders under LGPL.
  LGPL obligations when shipping the APK: include the LGPL text and
  attribution (e.g. in an About/Licences screen and/or repo), state
  that FFmpeg is used and where its source can be obtained
  (ffmpeg.org / this build script + exact version 6.0.2), and allow
  relinking — practically satisfied by the `.so` being a separate,
  replaceable file in the APK plus publishing the build script.
  Do not add GPL/nonfree components (e.g. libfdk-aac, x264) without
  re-licensing the whole app.
- checker-qual: MIT.
- Codec patent pools (AAC, AC3/E-AC3, DTS, TrueHD) are a separate
  matter from copyright licences; every IPTV player shipping FFmpeg
  decoders faces the same position. Flagging, not legal advice.

## Risks / notes

- Not device-tested: first test on Ahmed's slowest box, ideally a
  channel known to be AC3/E-AC3 and one DTS movie. Watch for A/V sync
  drift on long VOD (FFmpeg renderer handles timestamps; TrueHD
  flush recreates the codec context upstream).
- `MODE_PREFER` means software audio decode for everything; if a very
  weak box stutters on AAC, fall back to `MODE_ON` plus a settings
  toggle ("FFmpeg audio: Prefer / Only when needed").
- x86/x86_64 (emulators, some Chromebooks) have no `.so`; the
  renderer simply reports unavailable there and MediaCodec is used.
  Add those ABIs via the upstream script if ever needed (+~1.7 MB each).
- Keep FFmpeg/Media3 versions paired: this JNI shim is Media3 1.4.1
  against FFmpeg 6.0; upgrading Media3 may require rebuilding.
