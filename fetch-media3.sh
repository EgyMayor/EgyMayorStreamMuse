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
while read -r name sha; do
  f="libs/$name.aar"
  if [ -f "$f" ] && echo "$sha  $f" | sha256sum -c - >/dev/null 2>&1; then
    continue
  fi
  curl -fsSL -o "$f.tmp" "$BASE/$name/1.11.2/$name-1.11.2.aar"
  echo "$sha  $f.tmp" | sha256sum -c -
  mv "$f.tmp" "$f"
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
echo "Media3 1.11.2 libs OK"
