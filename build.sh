#!/usr/bin/env bash
# Lean manual build: aapt2 + javac + d8 + zipalign + apksigner.
# Requires JDK 17, Android SDK platform 34 / build-tools 34, libs/ AARs.
# Media3 1.11.2 latest stable: Android 8+ (API 26+) player.
# Older Android (API 21-25) uses Built-in; one APK, minSdk 21.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/toolchain/jdk-17.0.21.1+2}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$HOME/workspace/toolchain/sdk}"
BT="$SDK/build-tools/android-14"
AJAR="$SDK/platforms/android-34/android.jar"
T0=$SECONDS; stage() { echo "[build $((SECONDS-T0))s] $1"; }
# Test gate: pure-logic proofs must pass before R8/APK. Run in
# parallel with fetch/resources/javac (same checks, same order
# inside the job); waited on below, log shown, failure stops.
TESTLOG="$(mktemp /tmp/muse-test-log.XXXXXX)"
(
  set -e
  rm -rf /tmp/muse-test && mkdir -p /tmp/muse-test
  javac -proc:none -encoding UTF-8 -d /tmp/muse-test \
    src/com/egymayor/muse/BackupCrypto.java \
    src/com/egymayor/muse/SearchIndex.java \
    src/com/egymayor/muse/QuranLogic.java \
    src/com/egymayor/muse/UpdateLogic.java \
    src/com/egymayor/muse/StartLogic.java \
    src/com/egymayor/muse/ThemeLogic.java \
    src/com/egymayor/muse/ScrollLogic.java \
    src/com/egymayor/muse/HighlightLogic.java \
    src/com/egymayor/muse/AspectLogic.java \
    src/com/egymayor/muse/StorageLogic.java \
    src/com/egymayor/muse/HangLogic.java \
    src/com/egymayor/muse/CacheLogic.java \
    src/com/egymayor/muse/NameLogic.java \
    src/com/egymayor/muse/Qr.java \
    src/com/egymayor/muse/Models.java \
    tests/LogicTest.java
  java -cp /tmp/muse-test com.egymayor.muse.LogicTest
  # Static pins + host-SQLite fixture (audit): manifest/version/
  # permissions/defaults, and Db page/pageAfter/count/cats SQL
  # shapes executed against real SQLite. See tests/*.py headers.
  python3 tests/manifest_test.py
  python3 tests/db_sql_fixture_test.py
) >"$TESTLOG" 2>&1 &
TESTPID=$!
trap 'kill $TESTPID 2>/dev/null || true' EXIT
stage "tests running in parallel"
./fetch-media3.sh
./fetch-alt-players.sh
rm -rf build && mkdir -p build/classes build/dex build/gen
# Extract AARs + compile library resources, cached by exact
# hash of every libs/*.aar+jar and aapt2. Any lib change, add
# or removal changes the stamp and rebuilds clean (stale
# extracted AARs were once still dexed after removal).
STAMP="$( { sha256sum libs/*.aar libs/*.jar; stat -c '%s %Y' "$BT/aapt2"; } | sha256sum | cut -d' ' -f1 )"
if [ -f libs/extracted/.stamp ] && [ "$(cat libs/extracted/.stamp)" = "$STAMP" ] \
   && [ -d libs/extracted-res ]; then
  stage "library cache hit"
else
  rm -rf libs/extracted libs/extracted-res
  mkdir -p libs/extracted libs/extracted-res
  PIDS=""
  for a in libs/*.aar; do
    d="libs/extracted/$(basename "$a" .aar)"
    mkdir -p "$d"; unzip -q -o "$a" -d "$d" & PIDS="$PIDS $!"
  done
  for pid in $PIDS; do wait $pid; done
  # Library res: keep only zips whose compile succeeded, as before.
  PIDS=""
  for d in libs/extracted/*/res; do
    [ -d "$d" ] || continue
    name=$(basename "$(dirname "$d")")
    ( "$BT/aapt2" compile --dir "$d" -o "libs/extracted-res/res-$name.zip" 2>/dev/null       || rm -f "libs/extracted-res/res-$name.zip" ) & PIDS="$PIDS $!"
  done
  for pid in $PIDS; do wait $pid; done
  echo "$STAMP" > libs/extracted/.stamp
  stage "library cache rebuilt"
fi
# Compile app resources; library res zips come from cache.
"$BT/aapt2" compile --dir res -o build/res-app.zip
RESZIPS="build/res-app.zip"
for z in libs/extracted-res/*.zip; do [ -f "$z" ] && RESZIPS="$RESZIPS $z"; done
stage "resources done"
"$BT/aapt2" link -o build/unsigned.apk -I "$AJAR" \
  --no-version-vectors --no-version-transitions \
  --manifest AndroidManifest.xml $RESZIPS \
  --java build/gen --min-sdk-version 21 --target-sdk-version 34 \
  --extra-packages androidx.media3.exoplayer:androidx.core:androidx.annotation.experimental
# Classpath: android.jar + every library classes.jar / jar
CP="$AJAR"
for j in libs/extracted/*/classes.jar libs/*.jar; do CP="$CP:$j"; done
find src build/gen -name '*.java' > build/sources.txt
javac -proc:none -encoding UTF-8 -source 17 -target 17 -cp "$CP" -d build/classes @build/sources.txt
stage "javac done"
# Test gate must pass before R8/APK.
if wait $TESTPID; then cat "$TESTLOG"; else cat "$TESTLOG"; echo "TESTS FAILED"; exit 1; fi
trap - EXIT
stage "tests passed"
# Dex app + libraries
INPUTS="$(find build/classes -name '*.class')"
for j in libs/extracted/*/classes.jar libs/*.jar; do INPUTS="$INPUTS $j"; done
# R8 shrink (Media3 1.11.2, gated to API 26+ at runtime)
# Consumer rules shipped in each AAR (reflection constructors)
# must reach R8; manual build previously dropped them.
PG="--pg-conf proguard-rules.pro"
for f in libs/extracted/*/proguard.txt; do [ -f "$f" ] && PG="$PG --pg-conf $f"; done
java -Xms256m -Xmx3g -XX:+UseParallelGC -cp "$HOME/workspace/toolchain/cmdline-tools/lib/r8.jar" com.android.tools.r8.R8 --release --min-api 21 --lib "$AJAR" $PG --output build/dex $INPUTS
stage "R8 done"
# JNI/reflection names must survive R8 or FFmpeg/HLS die silently.
# Media3 names generally must survive (see proguard-rules.pro:
# renamed/optimized Media3 played nothing, v0.9.82-v0.9.87).
for c in "Landroidx/media3/decoder/ffmpeg/FfmpegLibrary;" \
         "Landroidx/media3/decoder/ffmpeg/FfmpegAudioDecoder;" \
         "Landroidx/media3/decoder/ffmpeg/FfmpegAudioRenderer;" \
         "Landroidx/media3/exoplayer/ExoPlayer;" \
         "Landroidx/media3/exoplayer/DefaultRenderersFactory;" \
         "Landroidx/media3/exoplayer/source/DefaultMediaSourceFactory;" \
         "Landroidx/media3/extractor/DefaultExtractorsFactory;" \
         "Landroidx/media3/datasource/DefaultHttpDataSource;" \
         "Landroidx/media3/exoplayer/hls/HlsMediaSource\$Factory;" \
         "Landroidx/media3/exoplayer/dash/DashMediaSource\$Factory;" \
         "Landroidx/media3/exoplayer/rtsp/RtspMediaSource\$Factory;" \
         "Landroidx/media3/exoplayer/smoothstreaming/SsMediaSource\$Factory;" \
         "Lcom/google/android/exoplayer2/ExoPlayer;" \
         "Ltv/danmaku/ijk/media/player/IjkMediaPlayer;" \
         "Ldev/jdtech/mpv/MPVLib;"; do
  grep -aqF "$c" build/dex/classes.dex || { echo "R8 stripped $c"; exit 1; }
done
cd build && zip -q -9 unsigned.apk -j dex/classes*.dex && cd ..
# FFmpeg software-audio engine (AC3/E-AC3/DTS/TrueHD...): stored, page-aligned
mkdir -p build/lib/arm64-v8a build/lib/armeabi-v7a
cp audio-engine/jniLibs/arm64-v8a/libffmpegJNI.so build/lib/arm64-v8a/
cp audio-engine/jniLibs/armeabi-v7a/libffmpegJNI.so build/lib/armeabi-v7a/
# IJK GSY + mpv native: arm64 + armv7 from AARs.
cp libs/extracted/gsyvideoplayer-arm64-16.0.0/jni/arm64-v8a/*.so build/lib/arm64-v8a/
cp libs/extracted/gsyvideoplayer-armv7a-16.0.0/jni/armeabi-v7a/*.so build/lib/armeabi-v7a/
cp libs/extracted/libmpv-1.5.1/jni/arm64-v8a/*.so build/lib/arm64-v8a/
cp libs/extracted/libmpv-1.5.1/jni/armeabi-v7a/*.so build/lib/armeabi-v7a/
# Compressed .so + extractNativeLibs: half APK size,
# same extracted runtime files (IJK native is large).
# Native libs ship already stripped (no symtab/debug);
# deflate-9 is the remaining APK compression lever.
cd build && zip -q -9 -r unsigned.apk lib && cd ..
# Native packaging gate: both ABIs carry the full IJK
# set, ELF machine matches ABI dir, DT_NEEDED closure
# is packaged or system (IJK UnsatisfiedLinkError
# v0.9.167 must fail here, not on Ahmed's box).
python3 tests/native_libs_test.py build/unsigned.apk
# 16 KB page alignment for .so when zipalign supports -P
# (newer build-tools); older zipalign only page-aligns 4 KB.
if "$BT/zipalign" 2>&1 | grep -q -- "-P"; then
  "$BT/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk
else
  echo "zipalign has no -P: 4 KB .so alignment only"
  "$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
fi
if [ ! -f muse-debug.keystore ]; then
  keytool -genkeypair -keystore muse-debug.keystore -alias muse \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=EgyMayorStreamMuse"
fi
"$BT/apksigner" sign --ks muse-debug.keystore --ks-pass pass:android \
  --out EgyMayorStreamMuse-v0.9.168.apk build/aligned.apk
"$BT/apksigner" verify --print-certs EgyMayorStreamMuse-v0.9.168.apk | head -n 2
ls -lh EgyMayorStreamMuse-v0.9.168.apk
sha256sum EgyMayorStreamMuse-v0.9.168.apk
stage "done"
