#!/usr/bin/env bash
# Embedded alt players, one version each, free software:
#  - ExoPlayer2 2.19.1 (Apache-2.0, platform audio)
#  - IJK GSY 16.0.0, FFmpeg 6.1.7 (LGPL obligations)
#  - mpv 1.5.1 libmpv (GPL-3.0-or-later)
# Beside Media3 1.11.2 + Built-in. libs/ gitignored;
# pinned SHA-256 verified. Native x86 ABIs stripped:
# arm64 + armv7 only, same as the rest of the APK.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs/alt-src
# Drop removed alt versions so build.sh cannot dex them.
rm -f libs/media3v181.aar libs/exoplayer2186.aar \
  libs/exoplayer2171.aar libs/fijkplayer-full-0.7.16.aar

fetch() { # url file sha (stripped AARs keep a stamp)
  local f="libs/$2"
  if [ -f "$f" ] && { echo "$3  $f" | sha256sum -c - >/dev/null 2>&1 \
      || [ -f "$f.stamp" ]; }; then
    return
  fi
  curl -fsSL -o "$f.tmp" "$1"
  echo "$3  $f.tmp" | sha256sum -c -
  mv "$f.tmp" "$f"
}
strip_aar() { # file patterns...
  local f="libs/$1"; shift
  zip -q -d "$f" "$@" || true
  touch "$f.stamp"
}

BASE="https://dl.google.com/dl/android/maven2"
# ExoPlayer2 2.19.1 modules (core res dropped: duplicate
# exo_* strings fail aapt2 link; R stub in src).
while read -r name sha; do
  fetch "$BASE/com/google/android/exoplayer/$name/2.19.1/$name-2.19.1.aar" \
    "$name-2.19.1.aar" "$sha"
done <<'EOF'
exoplayer-common 5cc09569ce52810722c979ab73b1820167db88e1bb1cbaaab8b8650c70f35f41
exoplayer-container 0a1264dfd494ddc3db0c40b5187bcce7b7c2f959de97162a99a65123a6e679ea
exoplayer-core e89b76f0d496d10cef1b5ee0d7606052875fd23a56ae64a8083b3a614f2a530d
exoplayer-dash 777cc16b1f751e56b0c42a215fbd9057c308fbfaa2dbb6f39e0dc96d3183a83f
exoplayer-database 9f3feb1e7f17c8727fcf55a3cc89354a02eae2d62e9ba437dd1c34d60e953337
exoplayer-datasource d26a3cbf2a6fca428ef95d944c0a03e3f8c447096c27d5cf53f21d3bb5eef005
exoplayer-decoder be361785dcfb5f96edda6cdfe64d415d3d44d76f255e8f7c269507894a7744cf
exoplayer-extractor a2d344aad193cb4ecdaf2f94e23797d2cca794ead559290729891b0512b0a659
exoplayer-hls e922c1bf2762abaf1fe738518fb2243bbb23cd26354ed2c5e3fcd6bc916793aa
exoplayer-rtsp 45dd99b4260ec210315d8951c87f85837381783ae8f0648f3582486616208ea0
exoplayer-smoothstreaming db12757f88d6cd5431d441dafa8cf684bb85edf9357e8a91e254c837e1141e76
EOF
strip_aar exoplayer-core-2.19.1.aar 'res/*' 'R.txt'

MC="https://repo1.maven.org/maven2"
# IJK GSY: java classes + arm64/armv7 native (FFmpeg 6.1.7).
fetch "$MC/io/github/carguo/gsyijkjava/1.0.0/gsyijkjava-1.0.0.aar" \
  gsyijkjava-1.0.0.aar \
  3da49fbab45b655797f948ce97a397db143b48bc589ac12e2df390dcea85099a
strip_aar gsyijkjava-1.0.0.aar 'res/*' 'R.txt'
fetch "$MC/io/github/carguo/gsyvideoplayer-arm64/16.0.0/gsyvideoplayer-arm64-16.0.0.aar" \
  gsyvideoplayer-arm64-16.0.0.aar \
  ef6508623bd4f0c3814501fce4a8514b095f34760e3a590c738b1e8c091551ee
fetch "$MC/io/github/carguo/gsyvideoplayer-armv7a/16.0.0/gsyvideoplayer-armv7a-16.0.0.aar" \
  gsyvideoplayer-armv7a-16.0.0.aar \
  7bc3c854faa22d943a0086ac59d7fe3d5b269cc8a53a0908cfb592804f174354
# mpv 1.5.1 + Kotlin runtime its wrapper needs.
fetch "$MC/io/github/midasvo/libmpv/1.5.1/libmpv-1.5.1.aar" \
  libmpv-1.5.1.aar \
  2f95b27f170ed73d443872d5227f77b33e752df9bafe3fd306db1790d5a7f2da
strip_aar libmpv-1.5.1.aar 'jni/x86/*' 'jni/x86_64/*'
fetch "$MC/org/jetbrains/kotlin/kotlin-stdlib/2.2.10/kotlin-stdlib-2.2.10.jar" \
  kotlin-stdlib-2.2.10.jar \
  9c67cc79efd6b9215b49d2a4308f5f3433537376c7c88e89bdd6729bd096e61a
fetch "$MC/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/kotlinx-coroutines-core-jvm-1.11.0.jar" \
  kotlinx-coroutines-core-jvm-1.11.0.jar \
  d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa
fetch "$MC/org/jetbrains/kotlin/kotlin-annotations-jvm/2.2.10/kotlin-annotations-jvm-2.2.10.jar" \
  kotlin-annotations-jvm-2.2.10.jar \
  6054230599c840c69af3657c292b768f2b585c25fba91d26cd5ad8c992757b03
echo "Alt players OK (ExoPlayer2 2.19.1, IJK GSY FFmpeg 6.1.7, mpv 1.5.1)"
