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
# Version single source: AndroidManifest.xml (gradle reads
# it too). Output APK name derives from it, never hardcoded.
VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)"
[ -n "$VERSION" ] || { echo "versionName not found in AndroidManifest.xml"; exit 1; }
APK="EgyMayorStreamMuse-v$VERSION.apk"
# Pinned release signer (same digest Updater pins): a wrong
# or regenerated keystore must fail here, not ship an APK
# no installed copy can update to.
SIGNER_SHA256="12f44e6b121ab47a87e182372daead916f30452ab949cccb991382907deaae3d"
# Test gate: pure-logic proofs must pass before R8/APK. Run in
# parallel with fetch/resources/javac (same checks, same order
# inside the job); waited on below, log shown, failure stops.
TESTLOG="$(mktemp /tmp/muse-test-log.XXXXXX)"
TESTDIR="$(mktemp -d /tmp/muse-test.XXXXXX)"
(
  set -e
  javac -proc:none -encoding UTF-8 -d "$TESTDIR" \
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
  java -cp "$TESTDIR" com.egymayor.muse.LogicTest
  # Static pins + host-SQLite fixture (audit): manifest/version/
  # permissions/defaults, and Db page/pageAfter/count/cats SQL
  # shapes executed against real SQLite. See tests/*.py headers.
  python3 tests/manifest_test.py
  python3 tests/db_sql_fixture_test.py
) >"$TESTLOG" 2>&1 &
TESTPID=$!
trap 'kill $TESTPID 2>/dev/null || true; rm -rf "$TESTDIR" "$TESTLOG"' EXIT
stage "tests running in parallel"
./fetch-media3.sh
./fetch-alt-players.sh
# Mandatory libraries only. Anything else in libs/ is ignored
# by the build (and deleted by fetch-alt-players.sh cleanup):
# Media3 + ExoPlayer2 + IJK GSY + ExifInterface (Media3
# datasource reference), Guava (real ListenableFuture; the
# empty listenablefuture stub jar is never dexed) +
# concurrent-futures (player runtime), annotation (compile
# only). All pinned+fetched by fetch-media3.sh.
AARS="media3-common media3-container media3-database
  media3-datasource media3-decoder media3-exoplayer
  media3-exoplayer-hls media3-exoplayer-dash
  media3-exoplayer-rtsp media3-exoplayer-smoothstreaming
  media3-extractor exoplayer-common-2.19.1
  exoplayer-container-2.19.1 exoplayer-core-2.19.1
  exoplayer-dash-2.19.1 exoplayer-database-2.19.1
  exoplayer-datasource-2.19.1 exoplayer-decoder-2.19.1
  exoplayer-extractor-2.19.1 exoplayer-hls-2.19.1
  exoplayer-rtsp-2.19.1 exoplayer-smoothstreaming-2.19.1
  gsyijkjava-1.0.0 gsyvideoplayer-arm64-16.0.0
  gsyvideoplayer-armv7a-16.0.0 exifinterface"
JARS="libs/guava.jar libs/concurrent-futures.jar"
rm -rf build && mkdir -p build/classes build/dex build/gen
# Extract AARs + compile library resources, cached by exact
# hash of every libs/*.aar+jar and aapt2. Any lib change, add
# or removal changes the stamp and rebuilds clean (stale
# extracted AARs were once still dexed after removal).
STAMP="$( { for n in $AARS; do sha256sum "libs/$n.aar"; done; sha256sum $JARS libs/annotation.jar; stat -c '%s %Y' "$BT/aapt2"; } | sha256sum | cut -d' ' -f1 )"
if [ -f libs/extracted/.stamp ] && [ "$(cat libs/extracted/.stamp)" = "$STAMP" ] \
   && [ -d libs/extracted-res ]; then
  stage "library cache hit"
else
  rm -rf libs/extracted libs/extracted-res
  mkdir -p libs/extracted libs/extracted-res
  PIDS=""
  for n in $AARS; do
    a="libs/$n.aar"
    d="libs/extracted/$n"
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
  STAMPTMP="$(mktemp libs/extracted/.stamp.XXXXXX)"
  echo "$STAMP" > "$STAMPTMP" && mv -f "$STAMPTMP" libs/extracted/.stamp
  stage "library cache rebuilt"
fi
# Compile app resources; library res zips come from cache.
"$BT/aapt2" compile --dir res -o build/res-app.zip
# Only library resource actually referenced: Media3 exo strings.
RESZIPS="build/res-app.zip libs/extracted-res/res-media3-exoplayer.zip"
stage "resources done"
"$BT/aapt2" link -o build/unsigned.apk -I "$AJAR" \
  --no-version-vectors --no-version-transitions \
  --manifest AndroidManifest.xml $RESZIPS \
  --java build/gen --min-sdk-version 21 --target-sdk-version 34 \
  --extra-packages androidx.media3.exoplayer
# Classpath: android.jar + every library classes.jar / jar
CP="$AJAR"
for n in $AARS; do CP="$CP:libs/extracted/$n/classes.jar"; done
for j in $JARS libs/annotation.jar; do CP="$CP:$j"; done
find src build/gen -name '*.java' > build/sources.txt
javac -proc:none -encoding UTF-8 -source 17 -target 17 -cp "$CP" -d build/classes @build/sources.txt
stage "javac done"
# AuditTest gate: needs android.jar + library classes, so it
# runs here (after javac) instead of the pure-logic gate.
# Same checks gradle `check` runs via auditTest.
AUDITDIR="$(mktemp -d /tmp/muse-audit.XXXXXX)"
javac -proc:none -encoding UTF-8 -nowarn -cp "build/classes:$CP" \
  -d "$AUDITDIR" tests/AuditTest.java
java -cp "$AUDITDIR:build/classes:$CP" com.egymayor.muse.AuditTest
rm -rf "$AUDITDIR"
stage "audit tests passed"
# Test gate must pass before R8/APK.
if wait $TESTPID; then cat "$TESTLOG"; else cat "$TESTLOG"; echo "TESTS FAILED"; exit 1; fi
rm -rf "$TESTDIR" "$TESTLOG"
trap - EXIT
stage "tests passed"
# Dex app + libraries
INPUTS="$(find build/classes -name '*.class')"
for n in $AARS; do INPUTS="$INPUTS libs/extracted/$n/classes.jar"; done
for j in $JARS; do INPUTS="$INPUTS $j"; done
# R8 shrink (Media3 1.11.2, gated to API 26+ at runtime)
# Consumer rules shipped in each AAR (reflection constructors)
# must reach R8; manual build previously dropped them.
PG="--pg-conf proguard-rules.pro"
for n in $AARS; do f="libs/extracted/$n/proguard.txt"; [ -f "$f" ] && PG="$PG --pg-conf $f"; done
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
         "Ltv/danmaku/ijk/media/player/ffmpeg/FFmpegApi;" \
         "Ltv/danmaku/ijk/media/player/exceptions/IjkMediaException;" \
         "Ltv/danmaku/ijk/media/player/misc/IAndroidIO;" \
         "Ltv/danmaku/ijk/media/player/misc/IMediaDataSource;" \
         "Lcom/egymayor/muse/AltR;" \
         "Lcom/egymayor/muse/CacheFileProvider;" \
         "Landroidx/media3/exoplayer/R\$string;" \
         "Lcom/google/android/exoplayer2/core/R;" \
         "Lcom/google/common/util/concurrent/ListenableFuture;" \
         "setOutputBuffer"; do
  grep -aqF "$c" build/dex/classes*.dex || { echo "R8 stripped $c"; exit 1; }
done
cd build && zip -q -9 unsigned.apk -j dex/classes*.dex && cd ..
# FFmpeg software-audio engine (AC3/E-AC3/DTS/TrueHD...): stored, page-aligned
mkdir -p build/lib/arm64-v8a build/lib/armeabi-v7a
cp audio-engine/jniLibs/arm64-v8a/libffmpegJNI.so build/lib/arm64-v8a/
cp audio-engine/jniLibs/armeabi-v7a/libffmpegJNI.so build/lib/armeabi-v7a/
# IJK GSY native: arm64 + armv7 from AARs.
cp libs/extracted/gsyvideoplayer-arm64-16.0.0/jni/arm64-v8a/*.so build/lib/arm64-v8a/
cp libs/extracted/gsyvideoplayer-armv7a-16.0.0/jni/armeabi-v7a/*.so build/lib/armeabi-v7a/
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
# Alignment is verified (-c), not assumed, on the aligned
# file and again on the signed APK below.
if "$BT/zipalign" 2>&1 | grep -q -- "-P"; then
  ALIGN="-P 16 4"
else
  echo "zipalign has no -P: 4 KB .so alignment only"
  ALIGN="-p 4"
fi
"$BT/zipalign" -f $ALIGN build/unsigned.apk build/aligned.apk
"$BT/zipalign" -c $ALIGN build/aligned.apk
# Signer gate: never silently generate a new key (every
# installed copy would refuse the update). First-ever setup
# is explicit: ALLOW_NEW_KEYSTORE=1 ./build.sh
if [ ! -f muse-debug.keystore ]; then
  if [ "${ALLOW_NEW_KEYSTORE:-}" != "1" ]; then
    echo "muse-debug.keystore missing: refusing to generate a new signer"
    echo "restore the release keystore, or ALLOW_NEW_KEYSTORE=1 for first setup"
    exit 1
  fi
  keytool -genkeypair -keystore muse-debug.keystore -alias muse \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=EgyMayorStreamMuse"
fi
# Sign to a mktemp file in this directory; gates run on the
# SIGNED bytes, then one atomic rename publishes $APK. A
# failed gate never replaces the previous good APK.
SIGNED="$(mktemp ./.signed.XXXXXX.apk)"
trap 'rm -f "$SIGNED" "$SIGNED.idsig"' EXIT
"$BT/apksigner" sign --ks muse-debug.keystore --ks-pass pass:android \
  --out "$SIGNED" build/aligned.apk
CERTS="$("$BT/apksigner" verify --print-certs "$SIGNED")"
echo "$CERTS" | head -n 2
echo "$CERTS" | grep -qi "Signer #1 certificate SHA-256 digest: $SIGNER_SHA256" \
  || { echo "signer mismatch: expected $SIGNER_SHA256"; exit 1; }
"$BT/zipalign" -c $ALIGN "$SIGNED"
# Native/JNI/size gates on the signed APK (what ships),
# not only on the unsigned intermediate.
python3 tests/native_libs_test.py "$SIGNED"
for c in "Landroidx/media3/decoder/ffmpeg/FfmpegLibrary;" \
         "Ltv/danmaku/ijk/media/player/IjkMediaPlayer;" \
         "Lcom/egymayor/muse/AltR;" \
         "Landroidx/media3/exoplayer/R\$string;"; do
  python3 - "$SIGNED" "$c" <<'PYEOF' || { echo "signed APK missing $c"; exit 1; }
import sys, zipfile
z=zipfile.ZipFile(sys.argv[1]); needle=sys.argv[2].encode()
sys.exit(0 if any(n.startswith('classes') and n.endswith('.dex') and needle in z.read(n) for n in z.namelist()) else 1)
PYEOF
done
SIZE="$(stat -c %s "$SIGNED")"
# Updater rejects >60 MB downloads; a tiny APK means dex or
# native libs were lost. Both must fail here, not on device.
if [ "$SIZE" -gt 62914560 ] || [ "$SIZE" -lt 1048576 ]; then
  echo "APK size gate failed: $SIZE bytes"; exit 1
fi
mv -f "$SIGNED" "$APK"
[ -f "$SIGNED.idsig" ] && mv -f "$SIGNED.idsig" "$APK.idsig"
trap - EXIT
ls -lh "$APK"
sha256sum "$APK"
stage "done"
