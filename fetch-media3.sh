#!/usr/bin/env bash
# Pinned Media3 1.11.2 (latest stable, Android 8+ in this app;
# HLS + DASH + RTSP + SmoothStreaming sources: every IPTV
# manifest/scheme format, automatic, no user control;
# older Android uses Built-in). libs/ is gitignored, so a fresh
# checkout fetches exactly these AARs from Google Maven and
# verifies SHA-256 before use.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs
BASE="https://dl.google.com/dl/android/maven2/androidx/media3"
# Atomic fetch: unique mktemp in libs/ (same filesystem),
# SHA-256 verified, then rename over the target. A killed
# or parallel fetch can never leave a half-written lib.
fetch_pin() { # url file sha
  local f="libs/$2"
  if [ -f "$f" ] && echo "$3  $f" | sha256sum -c - >/dev/null 2>&1; then
    return
  fi
  local tmp
  tmp="$(mktemp libs/.fetch.XXXXXX)"
  if ! curl -fsSL -o "$tmp" "$1" \
      || ! echo "$3  $tmp" | sha256sum -c -; then
    rm -f "$tmp"; return 1
  fi
  mv -f "$tmp" "$f"
}
while read -r name sha; do
  fetch_pin "$BASE/$name/1.11.2/$name-1.11.2.aar" "$name.aar" "$sha"
done <<'EOF'
media3-common 0a0a63a7b8a04373dcec765d9172c3b5013f3945ffe5dc98192bbadc4f9f6d8e
media3-container 930fca2f018f06f1d08c12599f8c97f31eddbd728edee5de06eb53a882f8fc54
media3-database 520e6f814e42a7d428db187ac073b453c0fcba0f4f5f4edd1cf33fafd2cfb740
media3-datasource 490fd23c7562a6a1183d63bf854b291ae3a77dce5a151450aa1937148c80c60b
media3-decoder c3bcd704959026e0d644b0260f9e682a2e26e7357c2cf82d990bcb323f800d49
media3-exoplayer 80f9c174ffd0fbdda8aa0078cd48c756a1954ec11b289a1e6fac41f6d02c8f17
media3-exoplayer-hls bd7aeac8dc60b3ee926eddbe05e29f27dc53c81514cae3271b2edab693f34262
media3-exoplayer-dash eda5ca5879d1016b2f6cb7a79fd8bef864017a3e62e8ece8c25b3a595373920c
media3-exoplayer-rtsp 423cacbcf44d493c39d0b7ef27a1fda7f88d1bddfe01444f0b6c452b750bba67
media3-exoplayer-smoothstreaming 00e9716fed7b43d30024c32b79e08e12a5a73e66eb8b236eafd3d5c293fa44e9
media3-extractor 6b2d58d23a0c53425249d8b7c945600019d61a8b404c8fb8cd9ca860c5738508
EOF
# Mandatory runtime/compile libs beside Media3, pinned the
# same way (were unpinned local files: a fresh clone could
# not build, a swapped jar was never noticed). Guava carries
# the real ListenableFuture; the empty listenablefuture stub
# jar is deliberately NOT fetched/dexed.
GM="https://dl.google.com/dl/android/maven2"
fetch_pin "$GM/androidx/exifinterface/exifinterface/1.3.6/exifinterface-1.3.6.aar" \
  exifinterface.aar \
  1804105e9e05fdd8f760413bad5de498c381aa329f4f9d94c851bc891ac654c6
fetch_pin "$GM/androidx/concurrent/concurrent-futures/1.1.0/concurrent-futures-1.1.0.jar" \
  concurrent-futures.jar \
  0ce067c514a0d1049d1bebdf709e344ed3266fe9744275682937cdcb13334e9e
fetch_pin "$GM/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar" \
  annotation.jar \
  97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553
fetch_pin "https://repo1.maven.org/maven2/com/google/guava/guava/32.1.2-android/guava-32.1.2-android.jar" \
  guava.jar \
  78ef3d807fabda1817d1559a4d9ce0b6b197fa018dd63881247103c5536585ef
rm -f libs/listenablefuture.jar
echo "Media3 1.11.2 + mandatory libs OK"
