#!/usr/bin/env bash
# Lean manual build: aapt2 + javac + R8 + zipalign + apksigner.
# Requires JDK 17, Android SDK platform 34 / build-tools 34.
# EgyMayor Player default all + FFmpeg audio decoders
# inside (Ahmed 2027-01-02, supersedes under-500,000
# gate): libffmpegJNI.so arm64+armv7 stored in APK.
# No Exo/IJK/Guava/annotation, no libs/, no fetch.
# One APK, minSdk 21.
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
# parallel with resources/javac (same checks, same order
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
    src/com/egymayor/muse/TsMux.java \
    src/com/egymayor/muse/Fmp4.java \
    src/com/egymayor/muse/DashMpd.java \
    src/com/egymayor/muse/FfmpegDemux.java \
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
rm -rf build && mkdir -p build/classes build/dex build/gen
# App resources only.
"$BT/aapt2" compile --dir res -o build/res-app.zip
RESZIPS="build/res-app.zip"
stage "resources done"
# Locale filter en+ar (Ahmed size review).
"$BT/aapt2" link -o build/unsigned.apk -I "$AJAR" \
  -c en,ar \
  --no-version-vectors --no-version-transitions \
  --manifest AndroidManifest.xml $RESZIPS \
  --java build/gen --min-sdk-version 21 --target-sdk-version 34
# Classpath: android.jar only.
CP="$AJAR"
find src build/gen -name '*.java' > build/sources.txt
javac -proc:none -encoding UTF-8 -source 17 -target 17 -cp "$CP" -d build/classes @build/sources.txt
stage "javac done"
# AuditTest gate: needs android.jar + app classes, so it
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
# Dex app classes only.
INPUTS="$(find build/classes -name '*.class')"
PG="--pg-conf proguard-rules.pro"
java -Xms256m -Xmx3g -XX:+UseParallelGC -cp "$HOME/workspace/toolchain/cmdline-tools/lib/r8.jar" com.android.tools.r8.R8 --release --min-api 21 --lib "$AJAR" $PG --output build/dex $INPUTS
stage "R8 done"
# Manifest component names must survive R8 (system
# instantiates by name); dormant players and the old
# FFmpeg JNI shim must stay out of dex.
for c in "Lcom/egymayor/muse/MainActivity;" \
         "Lcom/egymayor/muse/PlayerActivity;" \
         "Lcom/egymayor/muse/InstallReceiver;" \
         "Lcom/egymayor/muse/Receivers;" \
         "Lcom/egymayor/muse/CacheFileProvider;"; do
  grep -aqF "$c" build/dex/classes*.dex || { echo "R8 stripped $c"; exit 1; }
done
for c in "Lcom/google/android/exoplayer2/ext/ffmpeg/FfmpegAudioDecoder;" \
         "Lcom/google/android/exoplayer2/ext/ffmpeg/FfmpegLibrary;" \
         "Lcom/google/android/exoplayer2/decoder/SimpleDecoderOutputBuffer;"; do
  grep -aqF "$c" build/dex/classes*.dex || { echo "R8 stripped JNI $c"; exit 1; }
done
for c in "Lcom/google/android/exoplayer2/ExoPlayer;" \
         "Ltv/danmaku/ijk/media/player/IjkMediaPlayer;" \
         "Lcom/google/common/util/concurrent/ListenableFuture;" \
         "Landroidx/media3/"; do
  if grep -aqF "$c" build/dex/classes*.dex; then
    echo "dormant player in dex: $c"; exit 1
  fi
done
if grep -rq "androidx/media3" src/; then
  echo "Media3 in src"; exit 1
fi
cd build && zip -q -9 unsigned.apk -j dex/classes*.dex && cd ..
# FFmpeg decoders: both ARM ABIs, deflated in APK
# (extractNativeLibs=true, extracted at install):
# stored would double update download size.
mkdir -p build/lib/arm64-v8a build/lib/armeabi-v7a
cp audio-engine/jniLibs/arm64-v8a/libffmpegJNI.so build/lib/arm64-v8a/
cp audio-engine/jniLibs/armeabi-v7a/libffmpegJNI.so build/lib/armeabi-v7a/
cd build && zip -q -9 unsigned.apk \
  lib/arm64-v8a/libffmpegJNI.so \
  lib/armeabi-v7a/libffmpegJNI.so && cd ..
python3 tests/native_libs_test.py build/unsigned.apk
# zipalign (no .so to page-align; -P harmless if present).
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
# No-native/size gates on the signed APK (what ships),
# not only on the unsigned intermediate.
python3 tests/native_libs_test.py "$SIGNED"
for c in "Lcom/egymayor/muse/MainActivity;" \
         "Lcom/egymayor/muse/CacheFileProvider;"; do
  python3 - "$SIGNED" "$c" <<'PYEOF' || { echo "signed APK missing $c"; exit 1; }
import sys, zipfile
z=zipfile.ZipFile(sys.argv[1]); needle=sys.argv[2].encode()
sys.exit(0 if any(n.startswith('classes') and n.endswith('.dex') and needle in z.read(n) for n in z.namelist()) else 1)
PYEOF
done
for c in "Lcom/google/android/exoplayer2/ExoPlayer;" \
         "Ltv/danmaku/ijk/media/player/IjkMediaPlayer;"; do
  python3 - "$SIGNED" "$c" <<'PYEOF' && { echo "signed APK has dormant $c"; exit 1; } || true
import sys, zipfile
z=zipfile.ZipFile(sys.argv[1]); needle=sys.argv[2].encode()
sys.exit(0 if any(n.startswith('classes') and n.endswith('.dex') and needle in z.read(n) for n in z.namelist()) else 1)
PYEOF
done
SIZE="$(stat -c %s "$SIGNED")"
# Ahmed 2027-01-02: FFmpeg decoders added, under-
# 500,000 gate superseded. New gate from measured
# v224 APK: dex+res ~0.44MB + deflated FFmpeg
# audio+video+avformat demux .so both ABIs (v236
# rebuild core, +0.65MB measured); gate 4-6.5MB catches a
# missing ABI/lib or bloat. Measured in report.
if [ "$SIZE" -ge 6500000 ] || [ "$SIZE" -lt 4000000 ]; then
  echo "APK size gate failed: $SIZE bytes"; exit 1
fi
mv -f "$SIGNED" "$APK"
[ -f "$SIGNED.idsig" ] && mv -f "$SIGNED.idsig" "$APK.idsig"
trap - EXIT
ls -lh "$APK"
sha256sum "$APK"
stage "done"
