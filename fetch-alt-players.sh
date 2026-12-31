#!/usr/bin/env bash
# Players, one version each, free software:
#  - ExoPlayer2 2.19.1 (Apache-2.0, platform audio, default)
#  - IJK GSY 16.0.0, FFmpeg 6.1.7 (LGPL obligations)
#  - Guava (Exo ListenableFuture) + annotation (compile only)
# Beside Built-in. No Media3. libs/ gitignored;
# pinned SHA-256 verified. Native x86 ABIs stripped:
# arm64 + armv7 only, same as the rest of the APK.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs/alt-src
# Drop removed alt versions so build.sh cannot dex them.
rm -rf libs/alt-src
rm -f libs/media3v181.aar libs/exoplayer2186.aar \
  libs/exoplayer2171.aar libs/fijkplayer-full-0.7.16.aar \
  libs/libmpv-1.5.1.aar libs/libmpv-1.5.1.aar.stamp \
  libs/kotlin-stdlib-2.2.10.jar \
  libs/kotlinx-coroutines-core-jvm-1.11.0.jar \
  libs/kotlin-annotations-jvm-2.2.10.jar \
  libs/core.aar libs/annotation-experimental.aar \
  libs/collection.jar libs/lifecycle-common.jar \
  libs/versionedparcelable.aar libs/checker-qual-3.33.0.jar \
  libs/jsr305.jar libs/listenablefuture.jar

fetch() { # url file sha (stripped AARs keep a stamp)
  local f="libs/$2"
  # Stamp = SHA-256 of the STRIPPED file, verified here.
  # A bare stamp file once trusted any replaced/corrupt
  # AAR forever; now a mismatch refetches and re-strips.
  if [ -f "$f" ] && [ -f "$f.stamp" ] \
      && echo "$(cat "$f.stamp")  $f" \
           | sha256sum -c - >/dev/null 2>&1; then
    return
  fi
  if [ -f "$f" ] && echo "$3  $f" | sha256sum -c - >/dev/null 2>&1; then
    return # pristine download; strip_aar stamps it below
  fi
  local tmp
  tmp="$(mktemp libs/.fetch.XXXXXX)"
  if ! curl -fsSL -o "$tmp" "$1" \
      || ! echo "$3  $tmp" | sha256sum -c -; then
    rm -f "$tmp"; return 1
  fi
  rm -f "$f.stamp"
  mv -f "$tmp" "$f"
}
strip_aar() { # file patterns...
  local f="libs/$1"; shift
  # Already stripped + stamped with matching SHA: no-op
  # (zip -d would rewrite the file and churn its hash).
  if [ -f "$f.stamp" ] \
      && echo "$(cat "$f.stamp")  $f" \
           | sha256sum -c - >/dev/null 2>&1; then
    return
  fi
  zip -q -d "$f" "$@" || true
  local tmp
  tmp="$(mktemp libs/.stamp.XXXXXX)"
  sha256sum "$f" | cut -d' ' -f1 > "$tmp"
  mv -f "$tmp" "$f.stamp"
}

BASE="https://dl.google.com/dl/android/maven2"
# ExoPlayer2 2.19.1 modules. Core res KEPT and linked
# (extra-packages com.google.android.exoplayer2.core):
# exo_* strings are real resources, no R stub.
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
# Force refetch of a previously stripped core AAR:
# stamp present = stripped copy, delete both.
if [ -f libs/exoplayer-core-2.19.1.aar.stamp ]; then
  rm -f libs/exoplayer-core-2.19.1.aar \
    libs/exoplayer-core-2.19.1.aar.stamp
  fetch "$BASE/com/google/android/exoplayer/exoplayer-core/2.19.1/exoplayer-core-2.19.1.aar" \
    exoplayer-core-2.19.1.aar \
    e89b76f0d496d10cef1b5ee0d7606052875fd23a56ae64a8083b3a614f2a530d
fi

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
# Mandatory libs beside Exo/IJK, pinned: Guava carries
# the real ListenableFuture (empty stub never dexed);
# annotation is compile-only (Exo signatures). Exif /
# concurrent-futures were Media3-only: deleted above,
# R8 dontwarn covers annotation references.
GM="https://dl.google.com/dl/android/maven2"
fetch "$GM/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar" \
  annotation.jar \
  97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553
fetch "https://repo1.maven.org/maven2/com/google/guava/guava/32.1.2-android/guava-32.1.2-android.jar" \
  guava.jar \
  78ef3d807fabda1817d1559a4d9ce0b6b197fa018dd63881247103c5536585ef
echo "Players OK (ExoPlayer2 2.19.1 default, IJK GSY FFmpeg 6.1.7, Guava)"
