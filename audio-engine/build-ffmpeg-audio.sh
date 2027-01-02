#!/usr/bin/env bash
# Build libffmpegJNI.so (ExoPlayer2 ext.ffmpeg JNI, ported from Media3 1.4.1
# decoder_ffmpeg, + FFmpeg 6.0 audio-only). JNI symbols are
# Java_com_google_android_exoplayer2_ext_ffmpeg_* (see jni/ffmpeg_jni.cc).
# for arm64-v8a and armeabi-v7a. Adapted from androidx/media 1.4.1
# libraries/decoder_ffmpeg/src/main/jni/build_ffmpeg.sh (Apache-2.0),
# trimmed to the two ARM ABIs and extended decoder list.
#
# Usage:
#   NDK_PATH=/path/to/android-ndk-r26b FFMPEG_PATH=/path/to/ffmpeg-6.0 \
#     ./build-ffmpeg-audio.sh
# FFMPEG_PATH must be a clean FFmpeg release/6.0 checkout. The script
# configures/builds in that tree (make clean between ABIs) and writes
# jniLibs/<abi>/libffmpegJNI.so next to this script.
set -euo pipefail
cd "$(dirname "$0")"
AE="$(pwd)"
NDK_PATH="${NDK_PATH:?set NDK_PATH to Android NDK r26b}"
FFMPEG_PATH="${FFMPEG_PATH:?set FFMPEG_PATH to FFmpeg release/6.0 checkout}"
HOST_PLATFORM="${HOST_PLATFORM:-linux-x86_64}"
ANDROID_ABI="${ANDROID_ABI:-21}"   # = app minSdk 21; must not exceed it
TOOLCHAIN="${NDK_PATH}/toolchains/llvm/prebuilt/${HOST_PLATFORM}/bin"
JOBS="$(nproc 2>/dev/null || echo 4)"

# Decoders FfmpegLibrary can request, plus mp1/mp2/mlp helpers.
# All are native FFmpeg decoders under LGPL-2.1+ (no --enable-gpl,
# no --enable-nonfree, no external libraries).
# Audio decoders (EgyMayor FFmpeg audio) + video SW
# fallback decoders (Ahmed 2027-01-02: HW first,
# platform SW, then FFmpeg SW; never default).
DECODERS=(aac ac3 eac3 dca truehd mlp mp3 mp2 mp1 vorbis opus flac alac
          amrnb amrwb pcm_mulaw pcm_alaw
          h264 hevc vp8 vp9 av1 mpeg1video mpeg2video
          mpeg4 vc1 wmv3 mjpeg theora)
PARSERS=(h264 hevc vp9 av1 mpegvideo mpeg4video vc1 mjpeg
         aac ac3 dca mpegaudio opus vorbis flac)
# avformat demux (Ahmed 2027-01-02 rebuild core,
# Shamel-like): containers only, input via Java
# Range AVIO, no protocols/network in native.
DEMUXERS=(matroska mov avi mpegts mpegps mp3 aac flac
          ogg wav asf rm flv)
COMMON="--target-os=android --enable-static --disable-shared --disable-doc
  --disable-programs --disable-everything --disable-avdevice
  --enable-avformat --disable-swscale --disable-postproc --disable-avfilter
  --disable-symver --enable-swresample --extra-ldexeflags=-pie
  --disable-v4l2-m2m --disable-vulkan"
for d in "${DECODERS[@]}"; do COMMON="${COMMON} --enable-decoder=${d}"; done
for d in "${PARSERS[@]}"; do COMMON="${COMMON} --enable-parser=${d}"; done
for d in "${DEMUXERS[@]}"; do COMMON="${COMMON} --enable-demuxer=${d}"; done

build_abi() {
  local abi="$1" arch="$2" cpu="$3" triple="$4" extra_cflags="$5" extra_ldflags="$6"
  echo "=== ${abi} ==="
  cd "${FFMPEG_PATH}"
  ./configure --libdir="android-libs/${abi}" --arch="${arch}" --cpu="${cpu}" \
    --cross-prefix="${TOOLCHAIN}/${triple}${ANDROID_ABI}-" \
    --nm="${TOOLCHAIN}/llvm-nm" --ar="${TOOLCHAIN}/llvm-ar" \
    --ranlib="${TOOLCHAIN}/llvm-ranlib" --strip="${TOOLCHAIN}/llvm-strip" \
    ${extra_cflags:+--extra-cflags="${extra_cflags}"} \
    ${extra_ldflags:+--extra-ldflags="${extra_ldflags}"} \
    ${COMMON} > "configure-${abi}.log" 2>&1
  grep -E '^License:|^External libraries' "configure-${abi}.log" || true
  make -j"${JOBS}" > "make-${abi}.log" 2>&1
  make install-libs >> "make-${abi}.log" 2>&1
  make clean > /dev/null 2>&1
  mkdir -p "${AE}/jniLibs/${abi}"
  # Link the JNI shim against the static FFmpeg libs.
  local link_extra=""
  if [ "${abi}" = "arm64-v8a" ]; then
    # -Bsymbolic: required from NDK 23.1+ (ExoPlayer issue 9933).
    # max-page-size: 16 KB page-size devices (Android 15+).
    link_extra="-Wl,-Bsymbolic -Wl,-z,max-page-size=16384"
  fi
  "${TOOLCHAIN}/${triple}${ANDROID_ABI}-clang++" -shared -fPIC -O2 -static-libstdc++ \
    -std=c++11 -I"${FFMPEG_PATH}" \
    "${AE}/jni/ffmpeg_jni.cc" "${AE}/jni/ffmpeg_video_jni.cc" \
    "${AE}/jni/ffmpeg_demux_jni.cc" \
    -L"${FFMPEG_PATH}/android-libs/${abi}" \
    -Wl,--start-group -lavformat -lavcodec -lswresample -lavutil -Wl,--end-group \
    -landroid -llog -lm -lz ${link_extra} \
    -Wl,-soname,libffmpegJNI.so \
    -o "${AE}/jniLibs/${abi}/libffmpegJNI.so"
  "${TOOLCHAIN}/llvm-strip" "${AE}/jniLibs/${abi}/libffmpegJNI.so"
  ls -lh "${AE}/jniLibs/${abi}/libffmpegJNI.so"
}

build_abi armeabi-v7a arm armv7-a armv7a-linux-androideabi \
  "-march=armv7-a -mfloat-abi=softfp" "-Wl,--fix-cortex-a8"
build_abi arm64-v8a aarch64 armv8-a aarch64-linux-android "" ""
echo "Done: jniLibs/arm64-v8a/libffmpegJNI.so jniLibs/armeabi-v7a/libffmpegJNI.so"
