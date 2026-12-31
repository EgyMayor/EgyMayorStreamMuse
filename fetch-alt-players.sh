#!/usr/bin/env bash
# Fast old-version players beside Media3 1.11.2 (dev
# prototype, performance first):
#  - Media3 1.8.1 shaded at build time to
#    com.egymayor.muse.media3v181.* (same class names
#    cannot dex twice; shading = zero runtime cost,
#    only the selected version's classes load).
#  - ExoPlayer2 2.19.1 as-is (different package).
# Platform audio only in both: no second FFmpeg native
# stack, no JNI rename. Alt res/ is dropped (duplicate
# exo_* strings fail aapt2 link); the two R$string
# classes in src copy current Media3 resource IDs.
# libs/ is gitignored; pinned SHA-256 verified.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchain/jdk-17.0.21.1+2}"
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p libs/alt-src
BASE="https://dl.google.com/dl/android/maven2"

fetch() { # group-path name version sha
  local f="libs/alt-src/$2-$3.aar"
  if [ -f "$f" ] && echo "$4  $f" | sha256sum -c - >/dev/null 2>&1; then
    return
  fi
  curl -fsSL -o "$f.tmp" "$BASE/$1/$2/$3/$2-$3.aar"
  echo "$4  $f.tmp" | sha256sum -c -
  mv "$f.tmp" "$f"
}

# Media3 1.8.1 modules (same set as 1.11.2).
while read -r name sha; do
  fetch androidx/media3 "$name" 1.8.1 "$sha"
done <<'EOF'
media3-common 0e0144f8d0ff5c7f53055b5f37bed4517a87bfdf73601c801d1da1a65829fb6c
media3-container 3860a15aa5b2a2baf2dcde38c3b638a384a84daf4855ac47867714c9dac0368d
media3-database 13bf4ccce6bc9e8ef8e04a62e90fa6c1589b89bee8633f0db9f61ae2c23f6ef6
media3-datasource 9bb676ab1f259b822b30f00755879c6111d7e88466622f9041d588fc7aeb6915
media3-decoder ffa96597c2418de39d6b24975c788d3aa4bdab00fb89e6b5b22aef2a49a919e8
media3-exoplayer c484f5d03f56f59700bd42b006f8e50d64bf7919a2ffed78a25bc06c4e9ddf12
media3-exoplayer-hls cc7fe465f7e35c5992946ea257b6014b722d29d4cd0d2d1ac39dc712817879f7
media3-exoplayer-dash b95b1c4be81148af7c33bf7689a748b036a7763ef537aba38eb48cdaeff99f6a
media3-exoplayer-rtsp 4cdc135545d604e7c0d1ccbc357ef79fffe49f193489fc06c3274b74e92d2bed
media3-exoplayer-smoothstreaming d56c09edb6733ff30123ce1fe8e55bef4524ffceb6431c48c202aca9954600b9
media3-extractor 778312cd8a9975debd50c86a20ae4ed7b0770ff43e9b72acfb6664b6ed36d3ae
EOF

# ExoPlayer2 2.19.1 modules.
while read -r name sha; do
  fetch com/google/android/exoplayer "$name" 2.19.1 "$sha"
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

# ExoPlayer2 into libs/ (core res dropped, see header).
for f in libs/alt-src/exoplayer-*-2.19.1.aar; do
  out="libs/$(basename "$f")"
  if [ "$(basename "$f")" = "exoplayer-core-2.19.1.aar" ]; then
    rm -rf /tmp/muse-exo2core && mkdir -p /tmp/muse-exo2core
    unzip -q -o "$f" -d /tmp/muse-exo2core
    rm -rf /tmp/muse-exo2core/res
    (cd /tmp/muse-exo2core && zip -q -r "$OLDPWD/$out.tmp" .)
    mv "$out.tmp" "$out"
  else
    cp "$f" "$out"
  fi
done

# Shaded Media3 1.8.1: merge classes.jars, relocate,
# pack as one AAR (no res, see header). Rebuilt only
# when inputs/tool change.
STAMP="$( { sha256sum libs/alt-src/media3-*-1.8.1.aar \
  tools/ShadeMedia3.java; } | sha256sum | cut -d' ' -f1 )"
if [ -f libs/media3v181.aar ] \
    && [ -f libs/alt-src/.shade-stamp ] \
    && [ "$(cat libs/alt-src/.shade-stamp)" = "$STAMP" ]; then
  echo "Media3 1.8.1 shaded cache hit"
else
  ASM="$HOME/workspace/toolchain/gradle-8.9/lib"
  rm -rf /tmp/muse-shade && mkdir -p /tmp/muse-shade/jars
  for f in libs/alt-src/media3-*-1.8.1.aar; do
    unzip -q -o "$f" classes.jar \
      -d "/tmp/muse-shade/jars/$(basename "$f" .aar)"
  done
  javac -cp "$ASM/asm-9.7.jar:$ASM/asm-commons-9.7.jar" \
    -d /tmp/muse-shade tools/ShadeMedia3.java
  java -cp "/tmp/muse-shade:$ASM/asm-9.7.jar:$ASM/asm-commons-9.7.jar" \
    ShadeMedia3 /tmp/muse-shade/classes.jar \
    /tmp/muse-shade/jars/*/classes.jar
  # No androidx/media3 reference may survive shading.
  if python3 -c "import zipfile,sys; z=zipfile.ZipFile('/tmp/muse-shade/classes.jar'); sys.exit(0 if any(b'androidx/media3/' in z.read(n) for n in z.namelist()) else 1)"; then
    echo "shading leaked androidx/media3 references"
    exit 1
  fi
  mkdir -p /tmp/muse-shade/aar
  cat > /tmp/muse-shade/aar/AndroidManifest.xml <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.egymayor.muse.media3v181.exoplayer">
    <uses-sdk android:minSdkVersion="21" />
</manifest>
XML
  cp /tmp/muse-shade/classes.jar /tmp/muse-shade/aar/
  # Consumer rules from every module, names shaded.
  : > /tmp/muse-shade/aar/proguard.txt
  for f in libs/alt-src/media3-*-1.8.1.aar; do
    unzip -p "$f" proguard.txt 2>/dev/null \
      | sed 's/androidx\.media3\./com.egymayor.muse.media3v181./g' \
      >> /tmp/muse-shade/aar/proguard.txt || true
  done
  (cd /tmp/muse-shade/aar \
    && zip -q -r "$OLDPWD/libs/media3v181.aar.tmp" .)
  mv libs/media3v181.aar.tmp libs/media3v181.aar
  echo "$STAMP" > libs/alt-src/.shade-stamp
  echo "Media3 1.8.1 shaded -> libs/media3v181.aar"
fi
# IJK via fijkplayer-full 0.7.16 (FFmpeg + OpenSSL,
# HTTPS works; original 0.8.8 has no TLS). Maven
# Central, pinned. Strip x86 ABIs + res/.
f="libs/fijkplayer-full-0.7.16.aar"
sha="73e81aceaf8107da6eb73cae475ab1c4e9a0a5350e8c959a352c4cf57c5c93f4"
if [ ! -f "$f" ]; then
  curl -fsSL -o "$f.tmp" "https://repo1.maven.org/maven2/com/befovy/fijkplayer/fijkplayer-full/0.7.16/fijkplayer-full-0.7.16.aar"
  echo "$sha  $f.tmp" | sha256sum -c -
  zip -q -d "$f.tmp" 'jni/x86/*' 'jni/x86_64/*' 'res/*' 'R.txt' || true
  mv "$f.tmp" "$f"
fi
echo "Alt players OK (Media3 1.8.1 shaded, ExoPlayer2 2.19.1, IJK fijk 0.7.16)"
