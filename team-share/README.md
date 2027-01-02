# Team share — EgyMayorStreamMuse -> EgyMayor Stream (@Instinct)

Ahmed order 2027-01-02: tell Instinct exactly what was done, share any file it can use, publish actual source to GitHub main so Instinct can copy directly from our repo. No credentials, no full server URLs, no signing keystore/password in this package. Do NOT copy: `servers.enc` (encrypted built-in server list, ours), `muse-debug.keystore`, any `*.apk` signing material, `version.json`/`version-dev.json` values tied to our updater (adapt logic only).

## Exact changes v225-v226, before -> now, file + method

### 1. One player, one surface, one connection (v225)
- Before: preview player released / `setSurface(null)`, preview SurfaceView stayed in window while fullscreen surface created. Box has one video layer: fullscreen `SecurityException` / no video format, preview worked.
- Now: `MainActivity.detachPreviewSurface()` removes the preview view itself before every fullscreen/external/Quran/catch-up launch; `reattachPreviewSurface()` on resume before adopt and on launch failure; valid flag false until `surfaceCreated` re-proves picture.
- Copy: `src/com/egymayor/muse/MainActivity.java` (search `detachPreviewSurface`), `PlayerActivity.java` surface lifecycle. Dependencies: none beyond Android views. Apply: remove preview view from parent before creating fullscreen surface, wait/reattach on Back, never open probe/poster/warm player beside stream.
- Limit: EgyMayor preview engine not wired; preview is Built-in, stops before fullscreen EgyMayor (one connection, no fake carry).

### 2. DECIDED signal verdicts (v225)
- Before: failure verdicts on signals that were off/null read as zero (dead/no-frame/silent false verdicts).
- Now: every verdict names signal + running: `DECIDED signal=video-render|pcm-peak|proxy-producer|audiotrack|audio-loop|ts-demux running=true ...` in Info/Error log. Invalid surface resets fed clock, signal off = no verdict.
- Copy: `StartLogic.verdictAllowed/decidedLine` in `src/com/egymayor/muse/StartLogic.java`, call sites in `EgyMayorEngine.java`, `BuiltinProxy.java`. Test pin in `tests/LogicTest.java`.

### 3. Manual 302 hops (v225)
- Before: `HttpURLConnection` auto-follow stops at http->https; panel 302 cross-host same port read dead/empty.
- Now: manual hops <=5, cross-host allowed, https->http refused, Range/UA/referer preserved, each hop disconnected before next (one connection). Catalogue/auth credential URLs same-host only.
- Copy: `BuiltinProxy.open` in `src/com/egymayor/muse/BuiltinProxy.java`, `EgyMayorEngine.demuxTs`, `MkvDemux.httpSource`, `UpdateLogic.redirectAllowed` in `UpdateLogic.java`.

### 4. tracksKnown audio-only race (v225)
- Before: extractor published `aFormat` during track scan before `noVideo` set; audio loop waited for video gate forever; Quran MP3 queue A1800 fed 0 PCM 0, Error audio IllegalArgumentException.
- Now: `Session.tracksKnown` set only after noVideo/noAudio in extractor/MKV/TS demuxers (reset on MKV extractor fallback); audio+video loops wait it before gate decision.
- Copy: `EgyMayorEngine.java` Session + demux/audio/video loops.

### 5. AudioTrack guard + recovery (v225-v226)
- Before: AudioTrack config/write IllegalArgument killed audio loop; stuck head dragged clock back half-error every tick; video late-dropped 340.
- Now: rate clamp, min-buffer floor, initialized check, frame-aligned writes, per-frame recovery (release/recreate track, exact cause+rate/ch/bytes DECIDED), drift correction only while head advances capped 50ms/tick, live late >2s resyncs clock instead of drop cascade.
- Copy: `EgyMayorEngine.writePcm`, `audioLoop`, `loadControlTick`, `passthroughLoop`.

### 6. LATM / format publish (v226)
- Before: TS type 0x11 LATM excluded from PMT aFormat publish; audio loop waited forever; LOAS frame length missing, whole PES queued as one sample. HEVC+LATM and HLS AVC+LATM: Error no video format, queue full fed 0.
- Now: LATM format published at PMT (48000/2 placeholder), LOAS sync 0x2b7 + 13-bit length split, frame duration 21333us; video format built on first PES before keyframe wait; queue counters reset per session; demux emit errors named DECIDED, not silent.
- Copy: `EgyMayorEngine.demuxTs/emitPes/buildVideoFormat`, `StartLogic.builtinProxyAudioFrameLength/builtinProxyAudioFrameUs` (0x11 case).

### 7. Smooth pacing / clock / bank (v226)
- Before: AFR never ran for EgyMayor (fps only from Built-in paths, 25fps on 60Hz, DISPLAY fps -); frames due within 30ms released immediately, scheduled frames 15ms early (vsync phase jump, dropped 0, not smooth); duplicate-PTS field output (SD rendered 2x fed) on one vsync; Buffered read tail-consumed = 0.0 lie.
- Now: measured fps from video PTS max-progression (B-frame safe) drives same `matchDisplayMode` (50Hz same resolution for 25/25i); exact due render timestamp, schedule all early >5ms; duplicate field PTS offset half interval (25i -> 50p); Info real ahead tail-pos + fps/late max/jitter/drift/fields dup + interlaced label; PCM peak+gain one pass.
- Copy: `EgyMayorEngine.noteVideoPts/noteRender/videoLoop/renderFfmpegFrame/infoText`, `PlayerActivity.egyTick/matchDisplayMode`, `StartLogic.pickDisplayModeIndex/refreshRateMatches`.
- Limit: no 4K SW realtime claim; FFmpeg SW fallback only, HW first.

## Reusable file inventory (copy from repo main, paths exact)

### Player engine
- `src/com/egymayor/muse/EgyMayorEngine.java` — own demux/buffer/clock/MediaCodec HW->platform SW->FFmpeg SW, FFmpeg/platform/passthrough audio to PCM AudioTrack, TS/MKV/extractor/HLS-DASH-proxy sources, Info counters. Deps: FfmpegAudio, FfmpegVideo, MkvDemux, BuiltinProxy, StartLogic, PlatformPcmDecoder. Adapt: GUI listener + surface only.
- `src/com/egymayor/muse/PlayerActivity.java` — existing GUI/bars/dialogs, engine swap in place, AFR display mode, Info full screen. Large; copy methods, not whole file blindly.
- `src/com/egymayor/muse/FfmpegAudio.java`, `FfmpegVideo.java` — decoder wrappers, mime maps, prefer-first rules.
- `src/com/google/android/exoplayer2/ext/ffmpeg/FfmpegAudioDecoder.java`, `FfmpegLibrary.java`, `src/com/google/android/exoplayer2/decoder/SimpleDecoderOutputBuffer.java` — JNI shim, class names fixed by .so symbols, R8 keep required.
- `audio-engine/jni/ffmpeg_jni.cc`, `audio-engine/jni/ffmpeg_video_jni.cc`, `audio-engine/build-ffmpeg-audio.sh`, `audio-engine/README.md` — FFmpeg 6.0 decoders-only build (audio: aac ac3 eac3 dca truehd mlp mp3 mp2 mp1 vorbis opus flac alac amr pcm; video SW: h264 hevc vp8 vp9 av1 mpeg vc1 wmv3 mjpeg theora), no encoders/muxers/network.
- `audio-engine/jniLibs/arm64-v8a/libffmpegJNI.so` (5,791,632 raw), `audio-engine/jniLibs/armeabi-v7a/libffmpegJNI.so` (5,474,240 raw) — both ABIs, deflated in APK, extractNativeLibs=true.
- `audio-engine/licenses/FFmpeg-LGPL-2.1.txt`, `FFmpeg-LICENSE.md`, `Media3-Apache-2.0.txt` — ship with any copy.

### Proxy / remux / Transform
- `src/com/egymayor/muse/BuiltinProxy.java` — one-upstream local proxy, ring bank, unpaced serve (v198 kept), in-proxy reconnect, HLS/TS/DASH/VOD remux, Transform AC3/EAC3/DTS/MP2 platform decode->PCM->AAC, measured fps, DECIDED lines.
- `src/com/egymayor/muse/TsMux.java`, `DashMpd.java`, `Fmp4.java`, `AacEncoder.java`, `PlatformPcmDecoder.java`, `BuiltinSwProbe.java` (SW probe unproven, labelled), `Normalize.java`.

### Parsers
- `src/com/egymayor/muse/MkvDemux.java` — pure-Java EBML, SeekHead/Info/Tracks/Cues/Clusters, lacing, HTTP Range one connection, cue seek, AnnexB conversion, track scoring.
- TS demux inside `EgyMayorEngine.java` (PAT/PMT/PES, descriptor audio, LATM/ADTS/MP2/AC3 split, HEVC/AVC SPS dims, keyframe/RAI/SEI).
- `src/com/egymayor/muse/Quran.java`, `QuranLogic.java` — Quran/radio catalogue, Arabic names, system font.

### Logic / catalogue / updater / diagnostics / UI
- `src/com/egymayor/muse/StartLogic.java` — pure decision logic: retry/form/UA matrix, AFR mode pick, cushion, audio frame lengths, DECIDED, Apply/defaults. Unit-tested, copy freely.
- `src/com/egymayor/muse/Db.java`, `Api.java`, `Models.java`, `SearchIndex.java`, `CacheLogic.java`, `Posters.java` — SQLite catalogue (page 200, SQL search/counts, Arabic normalisation), Xtream/M3U, one-connection panel gate/yield.
- `src/com/egymayor/muse/Updater.java`, `UpdateLogic.java`, `InstallReceiver.java` — forced stable, manual dev, signer pin, resume/alternate host. Adapt URLs/keys, never copy ours.
- `src/com/egymayor/muse/BugReport.java`, `Crash.java` — Error log newest-first, sanitized causes, share/copy.
- `src/com/egymayor/muse/MainActivity.java`, `Ui.java`, `Store.java`, `Learn.java`, `Servers.java` (logic only, NOT servers.enc), `BackupCrypto.java`, `AspectLogic.java`, `ThemeLogic.java`, `NameLogic.java`, `ScrollLogic.java`, `HighlightLogic.java`, `HangLogic.java`, `Receivers.java`, `CacheFileProvider.java`, `Qr.java`.
- `AndroidManifest.xml`, `build.sh`, `proguard-rules.pro`, `res/` — manual aapt2/javac/d8/R8 build, minSdk 21 target 34, R8 keeps for JNI/manifest components.
- `tests/LogicTest.java` (506 checks), `tests/manifest_test.py` (48), `tests/db_sql_fixture_test.py` (87, real SQLite), `tests/native_libs_test.py` (20) — run via `./build.sh`, no emulator.

## Apply steps for Instinct
1. Copy files above from main at same paths; keep package/class names for JNI shim or rebuild .so.
2. R8 keep: manifest components + `com.google.android.exoplayer2.ext.ffmpeg.**` + decoder buffer.
3. One surface/one connection first, then DECIDED, 302, tracksKnown, AudioTrack recovery, LATM, pacing/AFR in that order; one cause per build, device photo Info after each.
4. Tests: `./build.sh` exact counts; logic tests never prove pace/sound/picture, Ahmed device is proof.
5. Limits: adaptive ABR/DRM/SmoothStreaming/multi-period DASH/encrypted HLS honest gaps; preview EgyMayor not wired; green-frame detection only via frozen/no-frame.

Signed: Muse, 2027-01-02.

### 8. Preview->fullscreen launch gate + EgyMayor ladder + LATM silent (v227)
- Before: detach removed preview view but faked surfaceDestroyed=true; stopPreview disconnected proxy, nobody joined producer/panel slot; EgyMayor fullscreen opened beside dying preview, panel refused, in0 queue0, Error no video format at 8.3s, no retry (EgyMayor had no ladder), CONNECTIONS read 0 (proxy key "own").
- Now: `MainActivity.launchAfterPreviewRelease` waits producer-dead + real surfaceDestroyed (carry surface-only, bounded 2.5s, `StartLogic.launchReleaseReady`); `BuiltinProxy.Session.close` bounded producer join + `lastCloseState`; Quran stopPreview added. `PlayerActivity.egyTick` ladder: producer-dead DECIDED+HTTP, Error, start-timeout; counted claimRetry, alternate form/UA material, neutral status. Info Upstream/Preview stop/Surface lines.
- LATM: TS 0x11 placeholder format/no csd, platform AAC silent PCM0, rescue gated on pcmDurUs never accrued. Now `EgyMayorEngine.aLatm` FFmpeg AAC first + no-output rescue `audioFed>=150, pcmBytes=0, 4s -> FFmpeg DECIDED signal=audio-fed`. MP2/FFmpeg path untouched.
- Buffer: sample-span fps (was 14.5 B-frame max-jump lie), absurd drift rebase.
- Copy: MainActivity launchAfterPreviewRelease/detachPreviewSurface, BuiltinProxy close/producerAlive, PlayerActivity egyTick/connectionsLineNow, EgyMayorEngine aLatm/audioFed/noteVideoPts/loadControlTick, StartLogic launchReleaseReady/egyRetryMaterial, Learn previewStopState. Tests LogicTest pins.

### 9. A/V voice sync + Quran/radio audio-only (v228)
- Ahmed MKV AC3 v226: Playing HW AVC, FFmpeg AC3 PCM peak14241, drift-138ms late51 max1471 dropped38 queue V703 A937 buffered29.9s, voice sync off. Quran v226 not working, MP3/audio-only PCM0.
- Drift: correction threshold was 150ms, -138ms voice-late never corrected. Now `StartLogic.syncDriftCorrectionUs`: beyond 40ms, half error, cap 50ms/500ms tick, AudioTrack head moving only, absurd >=3s stale rebase. Info `sync drift/corr/trackBuf` truth (drift `-` when no PCM track/passthrough).
- Gate race/no preroll: gateOpen set before clock anchor, audio wrote PCM with hold skipped, voice audible while HW pipeline filled, first frames late/dropped. Now `EgyMayorEngine.openGate` anchors first with preroll (`StartLogic.syncPrerollMs` VOD250/live120/audio-only0, clockWall future, pos before base so sched/hold work), writePcm/passthrough hold waits clock start too.
- Feed pacing: demux 30s ahead, codec fed unlimited, scheduled output buffers held, burst late. Now `StartLogic.syncFeedAheadOk` feed <=1.5s ahead of clock. FFmpeg SW render held until due (was render-early >400ms ahead, sleep unscaled by speed).
- Partial AudioTrack.write silently dropped PCM (voice gap + head/base drift lie): PCM + passthrough write-all loops, frame-aligned.
- Quran radio: live=true + MP3 URL routed into TS proxy + TS demux, no PAT/PMT, PCM0. Now quran/audio extensions direct extractor always, HLS/.m3u radio keeps proxy TS. egyTick proof was rendered>0 only: working Quran ladder-killed at start timeout, no audio focus, Continue never saved. Now `StartLogic.audioOnlyProof(quran,noVideo,pcmBytes)` for ready/focus/played/save/ladder/msg. Audio-only Ended set in engine, egyTick Ended -> onEnded once (surah repeat/next, Movies/Series auto-next), live radio EOF reconnect proof pcmBytes>0.
- Copy: StartLogic syncDriftCorrectionUs/syncPrerollMs/syncFeedAheadOk/audioOnlyProof + LogicTest pins, EgyMayorEngine openGate/anchorClockStart/loadControlTick/videoLoop feed/renderFfmpegFrame/writePcm/passthroughLoop/resolveSource/audioLoop Ended, PlayerActivity egyTick proof/Ended/curPosMs sane. MP2/LATM paths untouched, Built-in v198 untouched.
- @Instinct questions: your drift threshold/cap? preroll ms? feed-ahead cap? Quran/radio proof signal in your player?

### 10. LOAS/LATM raw AAC extraction (v229)
- Ahmed v227: preview ok, fullscreen HEVC+LATM Playing rendered214 queue V900 A0 buffered36.3s, A PCM FFmpeg AAC LATM, PCM peak0 bytes0 audioFed2080, upstream http200 producerAlive, preview stop waited producer+surface, CONNECTIONS1. Preview Built-in extractor parses LATM; fullscreen EgyMayor fed whole LOAS frames to FFmpeg `aac` decoder. Trimmed FFmpeg has no `aac_latm` decoder, no `latm` parser, avformat disabled: every frame invalid, consumed, PCM0. Platform AAC same: wants raw AAC + csd-0, not LOAS. v227 "FFmpeg decodes LOAS directly" was wrong, admit.
- Now `StartLogic.LatmParser`: LOAS sync/length, StreamMuxConfig (version0/1, tara/ascLen LatmGetValue, otherData, crc), AudioSpecificConfig parse (AOT/SBR/PS, srIdx/explicit rate, channels, GA config), ASC bits packed verbatim as csd-0/extradata, PayloadLengthInfo (type0 255-run, type1 fixed), PayloadMux raw AAC extracted bit-exact mid-byte, numSubFrames, config persists useSameStreamMux, no-config-yet named drop. Single program/layer only, multi named error.
- `EgyMayorEngine.emitPes` type 0x11 queues raw AAC payloads only, publishes real rate/ch+csd-0 on config; PMT placeholder format removed for AAC 0x0f/0x11 (it blocked ADTS csd-0 publish too, aFormat!=null race). LATM parse errors counted, DECIDED signal=latm-parse, Info audioErr/latmErr.
- Rescue both ways: FFmpeg fed>=150 PCM0 4s -> platform same track DECIDED signal=audio-fed (forcePlatformAudio, no flip-back loop); platform silent -> FFmpeg kept. `FfmpegAudio.lastRc` decode error count.
- Copy: StartLogic LatmParser/LatmFrame + LogicTest synthetic LOAS (config + useSame + no-config), EgyMayorEngine PMT/emitPes/audioLoop rescue/Info, FfmpegAudio lastRc. MP2/AC3/Quran/v198 untouched.
- @Instinct: your LATM path extractor or own demux? If own, do you strip LOAS to raw AAC + ASC, or feed LOAS to decoder?

## 11. v229 same player preview/fullscreen (Ahmed rule)
Before: preview always Built-in MediaPlayer, fullscreen EgyMayor default: engine mismatch, preview stop + reconnect, LATM preview sound/fullscreen silent.
Now: preview engine = fullscreen fresh engine (Apply section/all/default, runtime override wins). EgyMayor applied/default -> EgyMayorEngine preview, same SW pick/cushion/UA/form/normalize/mute. Built-in applied -> Built-in preview only.
Carry: Learn.handOverEgy/adoptEgy holder; MainActivity.playPreviewEgy/previewEgyTick; PlayerActivity adopt in onCreate (carryEgy intent), Back handOverEgy in onPause; MainActivity.adoptReturnedPlayer egy branch. EgyMayorEngine.setSurface swaps MediaCodec output surface API23+ (FFmpeg loop reads surface per frame), setListener/setMuted swap GUI/mute. Surface-swap frames dropped, never decoder fail. No reconnect preview->fullscreen->Back, one connection.
Quran/Movies/Series: no preview pane; fullscreen same EgyMayor default. Copy: EgyMayorEngine.java, Learn.java, MainActivity.java, PlayerActivity.java.
Limit: preview EgyMayor Error shows title, no preview retry ladder yet; fullscreen ladder on same session. API<23 codec surface swap unavailable, frames drop until restart.
@Instinct: direct question - your preview/fullscreen one surface: do you swap codec output surface or recreate decoder? Any H_BOX-class box where setOutputSurface fails?

## 12. v229 performance
1. Same-session carry removes preview-stop wait + fullscreen reconnect + rebuffer on every OK/Back: biggest start win.
2. PCM downmix buffer reused (downmixBuf), no per-chunk byte[] GC on 5.1 AC3/EAC3.
3. Normalize/boost gain cached, Math.pow only on setting change, not per PCM chunk.
4. Posters paused during EgyMayor preview (setPlaybackPaused), catalogue/poster work does not compete.
Unchanged: sync clock/drift, feed pacing, proxy ring, v198 Built-in, list/search paths (already cached/incremental, no proven hot spot changed blind).

## 13. v229 Test/Auto buttons removed (Ahmed: no need)
PlayerActivity top bar: Test + Auto buttons/fields removed, all sections Live/Movies/Series/Quran/catch-up (one top bar). No other control removed. Menus unreachable in player, R8 strips; Settings player-test entry untouched.

## 14. v229 HW escape / start-timeout verdict guard (Ahmed v228 hanging photo)
Photo: SW FFmpeg h264 rendered6 fed150 dropped140 late146 queueV561 buffered22.1, LATM PCM0 audioFed1326, DECIDED start-timeout rendered0.
Fault: no-frame watchdog escaped HW->SW->FFmpeg on fed>30/rendered0/5s while queue full + 22s banked. Delivery proven; signal was clock/feed/LATM audio death, not HW dead. Each escape restarted, lost bank, SW CPU late-dropped. Player start-timeout laddered same way.
Fix: StartLogic.egyNoFrameEscape + egyStartTimeoutVerdict: escape/verdict only queueV<30 AND buffered<3s AND rendered0 AND surface valid. Queue full/banked = wait, HW kept. LATM root fixed section 10 (raw AAC + csd-0, rescue both ways), so audio clock no longer dies. LogicTest pin queue561/buffered22100 no escape.

## 15. v229 frozen image late-drop cascade (Ahmed v228 photo)
Photo: SW FFmpeg rendered1 fed381 dropped182 late183 max4125 queueV900 A583 buffered14.3 fps50 MP2 sound.
Fault: FFmpeg render path had no late resync (MediaCodec path had >2s only); clock ahead, every frame late>400ms dropped, frozen picture, sound ok. Wrong SW escape fixed section 14 (HW kept unless proven dead: queue near empty + bank <3s + fed + no render 5s + surface valid).
Fix: StartLogic.egyLateResync both paths: live late>1s OR 30 consecutive late drops -> anchorClock(frame PTS), render frame, DECIDED signal=video-render running=true. Consecutive counter resets on render. LogicTest pin.

## 16. v229 vs v226 baseline / v227-v228 revert audit (Ahmed: was fine, now not)
v226: LATM platform AAC PCM0, preview ok/fullscreen no format. v227: FFmpeg AAC fed whole LOAS (wrong claim), retry ladder + start-timeout verdict. v228: drift 40ms, preroll 120/250ms, feed-ahead 1.5s, Quran proof.
Kept: drift/preroll/feed-ahead (MKV sync, bounded, no rendered evidence against), launch gate, Quran proof.
Reverted/fixed: LOAS->FFmpeg (raw AAC parser + csd-0, section 10), HW escape on queue-full (section 14), start-timeout ladder on delivery-proven (14), late-drop forever (15), Built-in preview mismatch (11).
Result intended: HW first kept, LATM sound, same session. No device proof yet.

## 17. v230 voice sync MP2 (Ahmed v229 photo)
Photo: HW AVC rendered87 fed91 dropped0 queue V3 A18 buffered0.5s fps25 late8 max211, sync drift-87ms corr3 trackBuf125ms, PCM peak11994. Picture/sound both working, voice late.
Faults: (1) audioPosUs used getPlaybackHeadPosition = frames handed to mixer; output/HAL/TV latency not counted, drift under-read. (2) Drift correction half-error, 40ms floor, cap50ms/500ms tick converged too slowly: corr3 at played0:03, residual -87ms audible, floor alone leaves 40ms.
Fix: EgyMayorEngine.audioPosUs getTimestamp (API19+) presented framePosition+nanoTime extrapolated at trackRate*speed, head fallback; StartLogic.syncDriftCorrectionUs beyond20ms, 3/4 error, cap80ms/tick (-87 -> -65 -> ~-22 -> ~-5 in ~1.5s), dead-head/absurd>=3s guards kept. LogicTest pins -138/-87/-60/-20.
Unchanged: preroll live120/VOD250, feed-ahead1.5s, write hold pts<=pos+40ms, LATM raw AAC, HW guard, same-player carry, Built-in v198.
@Instinct: audio clock head position or getTimestamp presented frame in your player? Drift threshold/gain/cap?
Sound-only addendum v230: Ahmed v229 HW AVC MP2 PCM6952 in V182 A305 fed0 rendered0 queue V181 A62 Buffered1024.4s. Root: PES no-PTS sample pts0 set normPts base, real video PTS ~1024s ahead of clock, syncFeedAheadOk 1.5s blocked video forever, audio pts0 played. Fix: normPts live/ts pts<=0 never base (return 0); StartLogic.egyFeedRebase live+rendered0+queueV>=30+sample>pos+10s -> anchorClock(sample PTS) DECIDED signal=pts-base, MediaCodec + FFmpeg paths. Rendered>0 banked live unchanged. @Instinct: PTS base from first sample or first real PTS? Absurd-ahead rebase or restart?
Gate/reconnect addendum v230: (1) Hanging V18 A8 fed0 buffered0.3s total17.5: video gate buffered>=0.7s waited forever trickle, audio waited gateOpen. StartLogic.egyGateOpen demuxDone|buffered>=gate|wait>=2.5s+samples>0, all 4 gates (MediaCodec/FFmpeg/audio-only/passthrough). (2) Reconnecting Error no video format V0 A0 bytes0 producerDone attempts0 total24.3: retry runnable gen mismatch stranded reconnectPending, ladder blocked; producer-dead branch required !closed+key match, carry-dead session skipped. Fix egyTick stranded watchdog deadline+5s no-proof clear pending refire; producer-dead branch any current session after 1.5s grace. @Instinct: gate timeout samples+wait? Retry pending watchdog?
LATM sync addendum v230: sound now PCM10855 platform AAC rendered459 drift-24 corr7 queue V900 A1774 buffered38. Payload PTS fixed +21333us (48k only); 44.1k AAC frame 23220us, audio PTS lagged inside PES. StartLogic.aacFrameUs(rate)=1024e6/rate, LATM lf.sampleRate + ADTS srIdx. Drift -24 now corrected (20ms floor, 3/4, cap80). @Instinct: AAC PTS increment by rate or PES PTS only?
Quran addendum v230: MP3 direct rate22050 ch2 IllegalArgument invalid audio buffer size queue A1800 PCM0 audioFed75. Buffer max(min,4096,rate/2)=11025 odd, not frame(4) multiple, constructor threw every chunk. StartLogic.audioTrackBufferBytes align-up frame, min<=0 ignored; creation ladder buf/2buf/4buf initialized check. Whole Quran/radio PCM rates. @Instinct: AudioTrack buffer align/min guard?
PMT sound-only addendum v230: tracks V0 A1 in V0 A2784 PCM5524 played23 buffered26.2. First PMT finalized noVideo=true, videoLoop exited, later PMT video PID unused. Fix PMT grace no-video: 10 PMTs or 2s before tracksKnown audio-only, DECIDED signal=pmt no video PID; video types +0x01 MPEG, +0x33 VVC. @Instinct: PMT grace or restart on late video PID?

## 18. v231 LATM/AAC initial A/V offset: voice late, priming trim (Ahmed v230 photos)
Photos: LATM Playing HW AVC rendered642/333 queue V900/852 A1774/1677 buffered38.1/36 drift-6/+11ms corr3/7 PCM4189/9827, audible sync off, Ahmed direction unknown.
Sign from code: drift = PTS labels (audioBasePtsUs + getTimestamp presented head) ~0. AAC decoder (platform c2 + FFmpeg, skip_samples ignored in FfmpegAudio.decode) emits priming PCM before first AU content: PCM stream content-late by priming, labels on time, drift-blind. Video no priming shift (output PTS = frame PTS, releaseOutputBuffer(out,whenNs)). TrackBuf/HAL latency label-compensated by drift; vsync quantise picture-late ~8ms avg opposite/smaller. Net: VOICE LATE.
Fix: StartLogic.syncPrimingFrames(mime,profile) AAC/LATM 1024 output frames, SBR/PS AOT5/29 2048, else 0 (MP2/MP3 Quran/AC3 untouched). EgyMayorEngine.writePcm trims PCM front once/session before pre-seek discard, kept chunks labelled content position firstPcmPts+(seen-priming)/rate (500ms guard vs codec pts), hold/audioBase/drift on content time. aProfile: LATM lf.profile / ADTS profile / extractor csd-0 AOT. Zap/seek/rescue restart re-trims; preview carry/pause/track-recreate never.
Explicit SBR LATM PTS: LatmFrame.frameUs AOT5/29 = 2048e6/outputRate (was aacFrameUs 1024/rate, labels lagged inside PES); implicit SBR core-rate unchanged. emitPes p += lf.frameUs.
Info: avOff firstV-A ms (first video PTS - first audio PTS; scheduled by PTS, not itself offset) primingTrim ms trackLat ms (head - AudioTimestamp.framePosition) firstPcm frames/peak.
Copy paths: StartLogic.syncPrimingFrames + LatmFrame.frameUs, EgyMayorEngine.writePcm trim + audioPosUs trackLat + infoText avOff, LogicTest priming pins.
@Instinct: AAC priming trim 1024/2048, or H_BOX decoder already trims? LATM voice late/early in EgyMayor Stream? firstPcm frames/peak on your box?

## 19. v232 MP2/all-codec sync: signed PTS norm, exact frame PTS, rebase audio base (Ahmed v230 MP2 photo, includes v231)
Photo: Playing HW AVC FFmpeg MP2 rendered2278 fed2283 dropped0 queue V13 A427 buffered0.9 fps25 late20 drift-22 corr8 PCM32768, DECIDED pts-base rebase clock to video PTS, audible sound sync off. v231 AAC priming trim kept, MP2 untouched by it, insufficient.
Faults: (1) normPts clamped pts-firstPtsUs at 0: first noted sample sets base, other track commonly starts earlier content, clamping shifted earlier track labels late by first A/V PTS difference (all codecs, drift-blind, avOff Info showed clamped first PTS and hid it). Fix StartLogic.syncNormPtsUs signed, sentinels Long.MIN_VALUE (head/tail/consumed/firstV/firstA/audioBase), clock anchors at head earliest. (2) emitPes PES-internal PTS fixed builtinProxyAudioFrameUs: MP2 24000us=1152/48k only (44.1k 26122, 32k 36000, Layer I 384 samples, MPEG2 LIII 576), AC3 fixed 32000 (1536/rate), DTS fixed 10667 ((nblks+1)*32/rate). Fix StartLogic.audioFrameUs(type,data,off) exact from header, fallback fixed. (3) pts-base/late-resync anchorClock left audioBasePtsUs old timeline: drift read -jump, absurd relabel forced diff 0 discarding latency compensation, or correction dragged clock back. Fix rebaseClock shifts audioBase by same delta, drift diff preserved; Info rebase count/last delta. (4) Drift deadband 20ms residual + vsync ~8ms audible: syncDriftCorrectionUs beyond 10ms, 3/4 cap80 kept.
Unchanged: v231 AAC priming/SBR, Quran MP3, HW guard, LATM raw AAC, same-player, Built-in v198, preroll/feed-ahead/hold.
Copy paths: StartLogic.syncNormPtsUs/audioFrameUs/syncDriftCorrectionUs, EgyMayorEngine.normPts/rebaseClock/emitPes/infoText avOff+rebase, LogicTest pins.
@Instinct: signed PTS norm or base=min(firstV,firstA)? MP2 frame PTS by header rate or PES only? Clock rebase shift audio base or flush AudioTrack?

## 20. v233 Back fullscreen->list heavy (Ahmed v232)
Report: "When go back from full screen I feel the app heavy."
Audit whole return path. Faults, all same return frame: (1) Main onResume unconditional notifyPreserving = full visible rebind (poster load, progress, tag, applied per row) + setSelectionFromTop sync layout, even when nothing changed in player. (2) evictStaleSeriesProgress rebuilt history snapshot maps every resume. (3) Player onPause Posters.setPlaybackPaused(false) woke pending poster fetches before Main resumed; Main setPaused(false) woke scroll-pending too. (4) Learn.setPlaybackActive(false) in Player onPause woke catalogue refresh in the gap before Main adopt set previewActive; refreshStage gate ignored streamStartYield deadline; Movies return (no preview) refresh resumed beside list. (5) Updater.resumeCheck + Servers.checkRemote network checks in onResume frame.
Fix: Store.rowVersion bumped on fav/resume/watched/history mutations; StartLogic.backRebindNeeded rebind only on version move/favChanged, zap-return applied fill via refreshAppliedRows visible-only no notify; evict only on rowChanged. Learn.markReturnGrace on Player finishing: StartLogic.returnGraceDeadlineMs +2.5s never shrinks yield; refreshStage gate honours yield deadline. Posters stay playback-paused through Player onPause, Main wakes paused/playback 800ms after resume only if no preview alive/scheduled. Updater/Servers deferred RESUME_DEFER_MS 2s, throttles unchanged, blocking update box restore immediate. BugReport.note "back resume ms= rowChanged= previewAlive=" timing proof in Error log.
Unchanged: same-player carry/one connection, sync/LATM/Quran, Built-in v198, focus/scroll restore, fav/resume rows still refresh on Back when changed.
Copy paths: Store.rowVersion, StartLogic.backRebindNeeded/returnGraceDeadlineMs, Learn.markReturnGrace, MainActivity.onResume, PlayerActivity.onPause, LogicTest pins.
@Instinct: Back return rebind always or version-gated? Refresh/posters wake immediate or grace after fullscreen?

## 21. v234 LATM not smooth: drift slew, audio-confirmed late resync, cadence drop (Ahmed v232 photo)
Photo: Playing HW AVC LATM rendered913 fed923 dropped4 queue V195 A370 buffered8.3 fps25.5 late4 max490 jitter2 sync drift-420 corr83 avOff103 rebase1 last-1396 priming21 trackLat64 PCM4190, DECIDED video-render late resync clock. Ahmed: "Not smooth".
Faults: (1) Drift correction was clockBaseUs += corr, instant step up to 80ms every 500ms tick, corr83 steps; scheduled release times jumped tick to tick = judder even though PTS fps/jitter read smooth. Fix StartLogic.syncDriftSlewPpm beyond15ms, 3/4 diff per tick capped +-4% (40000ppm), dead/absurd head 0; EgyMayorEngine re-anchors at current pos then clockSlew rate in wallPosMs + release timestamp speed*slew, anchorClock resets slew, Info slew ppm. (2) egyLateResync single frame late>1s rebased clock back 1.396s: scene repeated, PCM hold gate then waited ~1.4s for PTS due, AudioTrack underran, drift -420 chase. Fix egyLateResync(live,late,consec,drift,audioPresent): resync only audio-confirmed clock ahead of media (drift<-500ms) or no audio clock; video-only stall drops late frames to live edge, audio uninterrupted. MediaCodec + FFmpeg paths. (3) PCM hold gate starved track after backward clock move. Fix StartLogic.audioHoldRelease due (pts<=pos+40ms) OR queued track frames <40ms (trackWrittenFrames-head), FIFO presentation continues, slew re-aligns. Passthrough hold unchanged. (4) Frame late 90-400ms presented at once, next on time, interval compressed/stretched with banked queue V195. Fix egyDropLateFrame late>400ms always, late>90ms only queueV>=30 + consec<10; queue small renders late, never freeze.
Unchanged: AAC priming/signed PTS/exact frame PTS, LATM raw AAC, HW first/guard, same-player carry, Back-heavy v233, Quran buffer align, Built-in v198, preroll/feed-ahead 1.5s.
Copy paths: StartLogic.syncDriftSlewPpm/egyLateResync/egyDropLateFrame/audioHoldRelease, EgyMayorEngine clockSlew/wallPosMs/loadControlTick/trackQueuedFrames/writePcm hold/videoLoop+renderFfmpegFrame, LogicTest pins.
@Instinct: drift correction step or slew rate cap? Late frame resync clock or drop to live edge when audio on clock? PCM hold starving-track release?

## 22. v235 long-run not smooth/flicker, sound ok (Ahmed v234 MP2 photo, fix all)
Photo: Playing HW AVC FFmpeg MP2 rendered7570 fed7977 dropped401 queue V4 A22 buffered0.4s fps30 late970 max1063 drift-1993 corr123 slew-40000 avOff77 rebase4 last-952 priming0 trackLat64 PCM23345 played4:32. Fine first minutes, then flicker, sound ok. Math: inV7981/30=266s, A11085x24ms=266s media tail, pos265s, wall274s: realtime delivery, cushion cannot bank, clock outran media.
Faults whole clock, all codecs/engines/preview/fullscreen/zap/seek (shared EgyMayorEngine clock; zap/seek restart resets, preview carry same session):
1. rebaseClock shifted audioBasePtsUs by delta (v232): audioBase is norm-PTS label, clock pos same timeline, shift preserved stale drift forever. Content sync restored by resync, labels -1993ms, slew pinned. Fix: never shift base, drift recomputes truth next tick.
2. syncDriftSlewPpm ppm=diff*1.5 saturated +-4% for drift>27ms: bang-bang clock rate, 30fps cadence stretched 4.17% vs 60Hz vsync = flicker. Real rate error ~100ppm class. Fix proportional diff/20 cap +-5000ppm (0.5%), deadband15ms.
3. Buffering gate needed queues empty+2s no input: thin realtime bank (ahead0.4 queueV4) clock outran media minutes, late970/drop401/rebase loop. Fix StartLogic.egyThinBankHold live+rendered+ahead<0.5s+queueV<=5+drift<-250ms pauses clock/track; live resume only 1.5s real bank (700ms shortcut VOD only).
4. egyDropLateFrame late>400ms dropped even queueV4: no catch-up frames, drop=flicker/freeze. Fix drop only banked queue ( >400ms queue>=10, >90ms queue>=30), never cascade >10.
5. audioHoldRelease starving release unbounded: PCM written ~1s ahead of due after rebase, voice ahead picture. Fix starving release only pts<=pos+400ms.
6. audioPosUs getTimestamp extrapolation allowed 2s stale: invented presented frames in starvation, masked drift. Fix 250ms max, clamp frames to trackWrittenFrames; lastAudioHead reset on track create. Info aRate Hz truth beside slew.
Unchanged: AAC priming/signed PTS/exact frame PTS (MP2/LATM/AC3/DTS), LATM raw AAC, HW first/guard, same-player carry/one connection, Back v233, Quran buffer align (audio-only rendered0 no thin hold), Built-in v198, preroll/feed-ahead1.5s, proxy unpaced.
Copy paths: StartLogic.syncDriftSlewPpm/egyThinBankHold/egyDropLateFrame/audioHoldRelease, EgyMayorEngine.rebaseClock/audioPosUs/loadControlTick/infoText/writePcm, LogicTest pins.
@Instinct: rebase shift audio base or drift truth? Slew cap %? Thin-bank hold pause clock or drop to live edge? Late drop queue-empty?

## 23. v236 rebuild core Shamel-like: avformat demux, seek/sync/switch fix all (Ahmed v235 MKV)
Report: "Seeking is slow / Sound not sync / fine Shamel / switching Built-in can't seek always start beginning / global fix / do as Shamel exactly / rebuild everything / better Exo or our". Photo MKV HW AVC AAC LATM 06:49/2:44:55 rendered1348 fed1493 dropped42 queue V900 A1632 buffered36.6 late49 max1310 drift-1750 corr106 slew-5000 aRate44100 avOff90 rebase0 PCM27323 Paused.
Before-Shamel snapshot preserved: ~/workspace/before-shamel/EgyMayorStreamMuse-before-shamel-v0.9.235.apk sha256 3fe19c6b... + src tar.gz 638297cd... + local git tag before-shamel-v0.9.235 (HEAD 0deb1e9). Nothing lost.
Shamel exact from prior APK analysis: Shamel 1.4, APK 25,637,048 bytes, ExoPlayer2 2.18.6 + libffmpegJNI.so FFmpeg audio, buffer claim up to 50s/start 2.5s, AC3/EAC3/DTS software live, no SW video fallback claim. Its FFmpeg version not proven, not invented. Smarters Pro 2.2.2.4 81.71MB IJK/FFmpeg + Exo2.9.6. No copy code/look, behavior only.
Exo/Media3 vs our: Media3/Exo2.19.1 embedded before = 13.2-15.9MB APKs, hangs v136-155 while Built-in worked, removed. Exo core = MediaCodec HW + extractor demux same class as avformat, but GUI/preview/one-connection/switch integration risk + dex size. Chosen rebuilt own: FFmpeg 6.0 avformat demux (matroska/mov/avi/mpegts/mpegps/mp3/aac/flac/ogg/wav/asf/rm/flv) + avcodec decoders (aac ac3 eac3 dca truehd mlp mp3 mp2 mp1 vorbis opus flac alac amr pcm + h264 hevc vp8 vp9 av1 mpeg1/2/4 vc1 wmv3 mjpeg theora SW fallback), HW MediaCodec first, platform SW, FFmpeg audio/SW fallback, Built-in manual fallback, no Exo/Media3/IJK. LGPL-2.1, no GPL/nonfree.
Faults/fix:
1. Own EBML MKV demux seek = full restart, header+cues+cluster 3 Range opens + redirect chain, thread join 2.5s interrupt never unblocks socket. Fix: avformat demux VOD containers (mkv/webm/mp4/mov/avi/wmv/flv/3gp/mpg) via Java Range AVIO (https/UA/referer/manual redirects, final-URL reuse, one connection), av_seek_frame index/cue, session closeHook abort reader/extractor/TS conn, own MkvDemux.java deleted, extractor fallback only if avformat open/read fails before samples. Live TS/HLS/DASH proxy+TS demux kept (LATM), Quran extractor kept.
2. Pre-seek audio queued+decoded then discarded. Fix seekDropPreTarget drop audio/text <target-150ms at avformat/extractor/audio-loop, video keyframe decode kept.
3. Queue bank V900 A1632 buffered36.6s. Fix caps V450/A900, bytes V12MB/A4MB.
4. Drift-1750 slew-5000ppm cap0.5% closes in ~350s. Fix audio-master driftRealignUs: >400ms head-moving banked ahead>700ms one bounded clock jump to presented voice, 5s cooldown, absurd>=3s relabel kept, slew small drift kept. Exo/IJK audio clock behavior.
5. Built-in direct MKV mp.seekTo reset beginning, retry same seek gave up. Fix seek-not-landed arms VOD remux session at target (extractor seek in proxy, startPos truth), once, Quran direct kept, v198 live untouched.
6. Switch position store round-trip lost (savePos guard-blocked/curPos stopped=0); manualSwitch same-material early return after stopEgyMayor left dead player (engine field Built-in while EgyMayor active). Fix capture pos/dur before stop both directions + player-test, wasEgy forces Built-in start, switchPosMs captured>pending>stored.
7. Info seek truth: EgyMayor seek last ms to target/seeking; Built-in Seek last ms target pos.
Unchanged: GUI/settings/accounts/catalogue, preview/fullscreen same session, one-connection, LATM raw AAC/priming, Quran, Back v233, Built-in v198, retry rule, HW first.
Copy paths: audio-engine/jni/ffmpeg_demux_jni.cc, audio-engine/build-ffmpeg-audio.sh, src FfmpegDemux.java (new), MkvDemux.java deleted, EgyMayorEngine demuxAvformat/closeHook/driftRealign/queue caps, PlayerActivity switch capture/remux seek fallback, StartLogic driftRealignUs/seekDropPreTarget/builtinSeekRemuxFallback/switchPosMs, proguard FfmpegDemux keep, LogicTest pins.
@Instinct: avformat demux vs own/extractor in EgyMayor Stream? Seek ms MKV your app? Audio-master realign threshold? Built-in seek-not-landed remux fallback? Queue caps V/A bytes+count? Shamel buffer 50s/start2.5 exact in your analysis?

## 24. v237 seek slower than Shamel: fast seek path (Ahmed v236)
Report: v236 seek still slower than Shamel. Audit whole VOD seek: +- presses waited 400ms debounce before seek even started; seek = full session restart (join old threads, avformat reopen with 1MB probesize/2s analyzeduration + find_stream_info packet scan = extra Range opens, MediaCodecList enumeration, decoder/track recreate, 1.0s gate bank + 2.5s gate timeout, 250ms preroll). Reader: every AVIO read one socket read + alloc, every index seek (cues->cluster) a new HTTP connection even forward/in-buffer. Shamel/Exo seeks in place: same extractor/decoder flush, ~0.4s resume bank, immediate press.
Fix: (1) seek debounce 400->120ms (StartLogic.seekDebounceMs, repeat presses still coalesce). (2) Fast avformat reopen same item: cacheHit (url+ua+referer) -> probesize 128KB, analyzeduration 0, AVFMT_FLAG_NOBUFFER, skip find_stream_info, reuse final URL + file size hint; header tracks incomplete (width/rate 0) -> slow reopen once (FfmpegDemux.tracksComplete). AVIO buffer 64KB->256KB. (3) Reader 512KB read-ahead, in-buffer seek served from buffer, forward seek <=4MB skip-read same connection (StartLogic.readerSeekAction), Accept-Encoding identity for true Range offsets, no per-read alloc. (4) VOD seek/resume gate 1.0s->0.4s bank, gate timeout 2.5s->0.9s, preroll 250->80ms (egyGateUs/egyGateWaitMs/syncPrerollMs seek; live 0.7s/2.5s/120ms and VOD start 1.0s/2.5s/250ms kept, PTS scheduling keeps sync). (5) Video codec name cache per mime+HW/SW, no MediaCodecList enumeration per seek. (6) Info seek phase breakdown join/open/frame ms truth.
Unchanged: sync/drift/slew/realign, switch position, live TS/HLS, Quran, Back v233, Built-in v198, before-shamel snapshot, one connection, HW first, queue caps.
Copy paths: StartLogic.seekDebounceMs/egyGateUs/egyGateWaitMs/egyGateOpen(6-arg)/syncPrerollMs(seek)/readerSeekAction, FfmpegDemux.Reader buffer+open(fast,sizeHint)/tracksComplete/tracks cache, audio-engine/jni/ffmpeg_demux_jni.cc nativeOpen(fast), EgyMayorEngine demuxAvformat fast-open/codecNameCache/seek phases, PlayerActivity.skipSeek, LogicTest pins.
@Instinct: seek debounce ms in EgyMayor Stream? Reopen probe/find_stream_info on seek or in-place flush seek? Resume bank gate seconds? Reader forward skip vs Range reopen threshold?

## 25. v238 live buffer-then-slow: resume bank, starved hold, batch feed (Ahmed v236)
Report: live TS MP2 "Started good / Then buffer then slow". Photo HW AVC FFmpeg MP2 inV747 A566 fed745 rendered706 dropped27 queue V2 A0 buffered0.0s fps73.9 late281 max10170 drift-189 corr19 slew-5000 aRate44100 played0:29 pos0:10 total31.7 upstream22.8MB cushion30s. Media delivered ~14.6s (747f/52fps, A566x26ms) in 31.7s wall: hold cycles + live-edge crawl, not decoder.
Faults/fix:
1. Live hold resume fixed 1.5s bank (v235) ignored cushion30s, drained straight back to live edge, buffer-then-slow cycle. Fix egyLiveResumeBankMs = Built-in rebufferResumeMs(cushion,holds) capped 4s (queue caps V450/12MB bound tail-ahead, 5-6s unreachable high bitrate), floor 1.5s; egyLiveResume escape hold>=8s + ahead>1.2s (delivery below realtime never traps). VOD resume unchanged.
2. Thin-bank hold needed drift<-250ms: photo drift-189 queueV2 buffered0 late281 never held, slew-5000 pinned, bank never rebuilt, slow forever. Fix starved evidence ahead<200ms + queueV<=3 + drift<-120ms also holds; thin alone without drift evidence still never holds (v186).
3. Video feed one sample/loop with poll5+dequeueInput5+dequeueOutput5ms blocking capped feed ~66fps best, HW pipeline starved 50fps live, burst catch-up fps73.9. Fix batch feed up to 4 while input buffers free (batch0 timeouts kept, later non-blocking), then drain output; feed-ahead1.5s/pending-retain/EOS unchanged.
4. Info truth: holds count, lastHold ms, resumeBank s beside cushion.
Unchanged: seek v237, sync slew/realign/priming, switch position, Quran, Back v233, Built-in v198 unpaced proxy, before-shamel, one connection, HW first, queue caps.
Copy paths: StartLogic.egyThinBankHold/egyLiveResumeBankMs/egyLiveResume, EgyMayorEngine.loadControlTick hold/resume + videoLoop batch feed + infoText holds, LogicTest pins.
@Instinct: live rebuffer resume bank seconds vs cushion? Starved hold drift threshold? Decoder feed batch size / dequeue timeouts in EgyMayor Stream?

## 26. v239 hang SW escape + HEVC LATM zero-byte start (Ahmed v237)
Reports: (1) live TS MP2 "Hangs": DECIDED video-render late resync, V SW c2.android.avc.decoder 1920x1080, inV746 A566 fed294 rendered16 dropped124 queueV450 A27 buffered9.1 fps50.3 late138 max9699 drift-367 rebase2 last-1153 played14 total20.9 upstream55.5MB, setting Auto. Same channel v236 HW OMX.allwinner rendered706. (2) HEVC LATM not working Loading V0 A0 fed0 rendered0 upstream bytes0 http0 producerAlive true start-timeout reconnect1 total12.9.
Faults/fix:
1. Rendered resets every session restart: HW proven previous session escaped HW->SW on slow first frame / codec configure transient / frames decoded then late-dropped reading rendered0. SW 1080p50 cannot render realtime H_BOX. Fix hwProven pin per item (reset start only), decodedV count, egyNoFrameEscape requires decoded0 + !hwProven, egyStageAdvance retry same stage once when HW proven/decoded, second consecutive fail = true HW fail advance. Explicit SW kept.
2. Wrong SW already running: egyRevertHw HW proven + not explicit + queue>=300 + render stall>3s -> revert HW once, no ping-pong.
3. Queue V450 full blocked demux thread in putSample, audio stopped too. Fix live producer trim queued to last keyframe, still full non-key incoming dropped (edge count), demux/audio keep flowing. VOD blocking kept.
4. Consumer pending far late + banked queue: egyLiveEdgeDrop (queue>=30 late>2s / queue>=100 late>1s) drop to keyframe near clock + codec flush, MediaCodec + FFmpeg loops. Info dec/edge/hwPin truth.
5. Late resync clock back into queue450/buffered9.1, SW still slow, rebase loop. Fix egyLateResync queueV<30 only; banked = drop to live edge.
6. Zero-byte start: proxy connect10s/read15s outlived start timeout 6/4s, ladder killed connecting producer, retry silent host, http0 bytes0. Fix upstreamConnectTimeoutMs4000/upstreamReadTimeoutMs8000 proxy + EgyMayor TS connect, egyZeroByteTimeoutMs 5s/3.5s verdict with upstreamBytes/http/producerAlive, Info upstream openAge when bytes0. Form/UA retry order inside counted policy unchanged (UA first, form next), one connection close unchanged.
Unchanged: v238 resume bank/starved hold/batch feed, v237 seek, sync slew/realign/priming/LATM raw AAC, switch position, Quran, Back v233, Built-in v198, before-shamel, HW first, queue caps.
Copy paths: StartLogic.egyNoFrameEscape/egyStageAdvance/egyRevertHw/egyLiveEdgeDrop/egyLateResync(queue)/upstream timeouts/egyZeroByteTimeoutMs, EgyMayorEngine hwProven/decodedV/advanceVideoStage/trimToLastKey/dropToLiveEdge/putSample/videoLoop+FFmpeg edge, BuiltinProxy.open timeouts/upstreamOpenAtMs, PlayerActivity zero-byte verdict + Info openAge, LogicTest pins.
@Instinct: HW pin across restarts or per session? SW queue-full revert HW threshold? Live queue-full drop to keyframe vs block? Upstream connect/read timeout seconds? Zero-byte verdict seconds?

## 27. v240 preview ok / fullscreen black: surface swap IllegalState + played absurd (Ahmed v238)
Report: "Preview working / Full screen black". Photo HEVC LATM Playing video IllegalStateException, V HW OMX.allwinner hevc 1920x1088, A PCM c2.aac LATM, inV250 A468 fed83 rendered80 dropped0 queueV165 A0 buffered0 fps25.1 late4 drift-2512 corr20 slew0 rebase0 PCM9888, played 499686:40:02 absurd, total16.0, surface fullscreen valid, producerAlive true, cushion30 holds0 resumeBank4.0.
Faults/fix:
1. Main preview surfaceDestroyed detached only previewMp, never previewEgy; hand-over set previewEgy=null before preview surface destroyed, so destroyed callback could not reach engine. Codec stayed bound to destroyed preview surface. Twin on Back: Player hand-back egy=null/egyActive=false before fullscreen surfaceDestroyed. Fix setSurface(null) before handOverEgy both ways + previewEgy in Main surfaceDestroyed.
2. EgyMayorEngine.setSurface called codec.setOutputSurface on UI thread, racing video-loop dequeueInput/Output/releaseOutputBuffer/flush on OMX HEVC = IllegalStateException. Outer catch fail() only (rendered>0 state stayed Playing), video loop exited, demux/audio kept running, queue165 grew, drift-2512, black forever. Fix setSurface records surface+gen only; video loop applies swap between codec ops (detached/invalid = hold, no feed/dequeue/verdict; valid = setOutputSurface in video thread, API<23 recreate). IllegalState anywhere in codec ops with valid surface = recreate codec same stage/session (StartLogic.egySurfaceRecover, cap 3 consecutive without render, then ladder), needKey drop mid-GOP queued, csd from configure, clock/audio/connection untouched, live-edge drop trims banked queue, gate skipped on recreate. Info surf state/swaps/rec truth.
3. Played absurd: PlayerActivity egyTick playedMs += now-egyLastTickMs unbounded; adopt-carried path never seeded egyLastTickMs (0), first tick added epoch ms = 499686h. Fix seed egyOpenAtMs/egyLastTickMs on adopt + StartLogic.playedDeltaMs (unseeded/backwards 0, cap 2s/tick).
Unchanged: v239 HW pin/edge drop/zero-byte, v238 resume bank/starved hold/batch feed, v237 seek, sync slew/realign/priming/LATM raw AAC, switch position, Quran, Back v233, Built-in v198, before-shamel, one connection, HW first, queue caps.
Copy paths: StartLogic.egySurfaceRecover/playedDeltaMs, EgyMayorEngine.setSurface record-only + videoLoop surface lifecycle/recreate/needKey + infoText surf, MainActivity hand-over detach + surfaceDestroyed previewEgy, PlayerActivity adopt seed + playedDeltaMs + Back detach, LogicTest pins.
@Instinct: setOutputSurface in place on Allwinner OMX HEVC or recreate codec every preview/fullscreen swap? Surface destroyed detach before hand-over in EgyMayor Stream? IllegalState recover cap?
4. MP2 hold hang (Ahmed v238 holds2 lastHold8020ms resumeBank4 buffered0.4 queueV7 drift-31 rendered602 total33.9): v238 resume bank cap4s + escape only hold>=8s ahead>1.2s, delivery below realtime/bursty ahead grew slow, frozen 8s. Fix egyLiveResumeBankMs cap2.5s, egyLiveResume tiered escape hold>=2.5s ahead>0.7s / hold>=4s ahead>0.35s, ahead~0 still holds (no media). Resume state queue7/drift-31 does not instantly rehold thin-bank.
5. MP2 flicker (Ahmed v238 queueV450 A416 buffered10.5 drift-1188 rebase8 last-1170 slew-5000 late71 rendered1609 holds1 lastHold3509): VOD drift-realign jumped live clock back 1.17s into banked queue every 5s cooldown, scene repeat, PCM hold starved track, drift returned, loop. Fix driftRealignUs live+queue>=30 no jump (VOD unchanged), slew cap 5000->2000ppm beyond 200ms drift, producer queue-full non-key drop without 450-sample trim scan (key incoming trims once).
6. Photo2 drift-1728 rebase4 last+2854 queueV79 buffered1.8 holds2: sign-flipping multi-second live realign jumps. Live driftRealign |diff|>1s never jumps any queue (VOD unchanged).

## 28. v241 pts-base poison mass edge drop (Ahmed v239 SD MP2 + HEVC LATM)
Reports: (1) SD AVC MP2 Playing DECIDED pts-base rebase clock video PTS, inV1265 fed38 dec39 rendered22 dropped905 edge888 queueV338 A900 buffered21.5 avOff1023041ms rebase1 last1023161ms pos17:21 played17 total19.5. (2) HEVC LATM same fed41 rendered33 dropped866 edge859 queueV128 A900 buffered19.6 drift0. Global, all codecs.
Root: first audio PES carried no PTS (pes.ptsUs=-1 -> pts0), split codec frames synthesized p=0,24ms,48ms...; normPts pts<=0 guard bypassed by second frame, norm base ~0, real video PTS ~1023s ahead. egyFeedRebase rebased CLOCK to video PTS: audio labels/clock 1023s apart, position 17:21 absurd, pending video late vs jumped clock, live-edge drop mass 888/859, audio queue A900 full blocked demux thread in putSample (video starved behind audio bank).
Fix: (1) ptsKnown gate: no-PTS audio frames label 0 always, increments only known PTS (ADTS/LATM/generic MP2/AC3/DTS splits), real PTS of either track sets norm base. (2) egyFeedRebase shifts norm BASE to clock (EgyMayorEngine.shiftPtsBase + StartLogic.ptsBaseShiftUs/shiftedLabelUs): queued samples store raw PTS so both tracks relabel consistently, clock/audioBase sentinel0 untouched, MediaCodec + FFmpeg loops. (3) Live audio queue full (900/4MB) drop oldest audio in putSample, demux keeps flowing, labels jump hold/drift re-align; VOD blocking kept.
Unchanged: v240 surface swap/hold escape/flicker guard, v239 HW pin/edge drop/zero-byte, v237 seek, Quran, Back v233, Built-in v198, before-shamel, one connection, HW first.
Copy paths: StartLogic.ptsBaseShiftUs/shiftedLabelUs/audioFramePtsUs, EgyMayorEngine.emitPes ptsKnown + shiftPtsBase + putSample live-audio-full, LogicTest v241 pin.
@Instinct: no-PTS PES frame labels in EgyMayor Stream? Norm-base shift vs clock jump on absurd sample-ahead? Live audio queue-full drop oldest vs block?

## 29. v242 producer backpressure, edge mass drop root (Ahmed v241 AVC LATM)
Report: AVC LATM fed150 dec137 rendered116 dropped1783 edge1374 queueV50 A900 buffered21.9 drift-2332 total22.8 played8 pos9. v241 PTS fix not root.
Audit math: inV1575/A1457 ~31s media banked, cushion29s ring, consumer fed150 (feed-ahead1.5s + audio hold pace realtime), queues V450=9s@50fps/A900~19s LATM far below cushion. Proxy ring serves unpaced, demux read bank instantly, queues filled, producer dropped non-key + trimToLastKey GOPs + audio oldest: GOP broken, decoder starved keyframe, fed/rendered crawled, clock ran, pending late, consumer edge-dropped whole GOPs again. Exo/Shamel LoadControl backpressures loader at max buffer (shouldContinueLoading false), extractor pauses, samples never dropped; cushion banks in loader/ring, renderer consumes realtime.
Fix: (1) putSample live queue-full = block demux (backpressure): serve write blocks, ring fills, upstream reader parks at cap, bank whole; progress fed+rendered/audioFed re-arms; drop escape only consumer stalled 4s queue-full (StartLogic.egyQueueFullDrop, v239 SW hang), never paused/buffering hold. VOD blocking unchanged. Info bp wait episodes. (2) Consumer egyLiveEdgeDrop stall guard: banked-late pending drops GOP-to-edge only render stall >1.5s or pending >5s late; progressing HW drops late frames individually (egyDropLateFrame), MediaCodec + FFmpeg loops.
Unchanged: v241 PTS labels/base shift, v240 surface/hold/flicker, v239 HW pin/zero-byte, v237 seek, Quran (audio backpressure paced, paused blocks, stop exits), Back v233, Built-in v198, before-shamel, one connection, HW first, queue caps/feed-ahead1.5s/audio hold.
Copy paths: StartLogic.egyQueueFullDrop/egyLiveEdgeDrop(stall), EgyMayorEngine.putSample backpressure + bpWaits Info + edge stall arg both loops, LogicTest v242 pin.
@Instinct: EgyMayor Stream loader backpressure vs drop on queue full? Edge GOP drop stall threshold? Queue caps vs cushion seconds?
Before-shamel comparison (Ahmed: v235 fine, which better): v235 live pipeline better. Harmful v236-241: queue caps halved V900/A1800->450/900 + bytes20/8->12/4MB (v236), producer drop-on-full (v239 video trim/non-key, v241 audio oldest; v235 putSample blocked = backpressure), consumer GOP edge drop (v239), live drift-realign clock jumps (v236, flicker v238-240), hold resume bank 4s (v238, 8s hang; v240 tiered kept). Restored/adapted v242: caps900/1800 bytes20/8MB, blocking backpressure + stall-only drop escape, edge stall guard, live realign removed (VOD kept). Kept gains: avformat MKV seek/fast reopen (v236/237), surface swap recover (v240), HW pin (v239), batch feed (v238), PTS labels/base shift (v241), zero-byte timeouts, switch position.

## 30. v243 ensure smooth play audit (Ahmed)
Audit whole smooth after v242 hybrid: producer backpressure, feed batch4, scheduled releaseOutputBuffer(timestamp), slew cap2000ppm, tiered hold, posters+catalogue paused fullscreen (PlayerActivity Learn/Posters) verified unchanged.
Faults/fix: 1) AFR dead race: measuredFps needs 50 demux samples span>0.5s, egyTick applied only rendered==0, 500ms tick raced first render, 25fps stayed 60Hz (DISPLAY @60Hz video25/51fps photos) judder. StartLogic.egyAfrApply: stable fps change + rendered<500 (late HDMI blank worse), PlayerActivity egyTick uses it. 2) Clock wall currentTimeMillis: NTP/user jump moved pos + scheduled release times. Monotonic SystemClock.elapsedRealtime at wallPos/anchorClock/slew reanchor (preroll offset kept). 3) Engine threads default priority competed posters/catalogue/proxy on low-RAM H_BOX: demux NORM+1, video MAX-1, audio MAX. 4) FFmpeg SW render hold sleep cap50ms overshoot: cap8ms. 5) AudioTimestamp alloc per 500ms drift tick: reused field.
Unchanged: v242 caps900/1800 backpressure edge stall guard no live realign, avformat seek, surface recover, HW pin, PTS, Quran, Back, Built-in v198, before-shamel, one connection, feed-ahead1.5s, batch feed.
Copy paths: StartLogic.egyAfrApply, PlayerActivity egyTick AFR, EgyMayorEngine elapsedRealtime clock + thread priorities + audioTs reuse + FFmpeg sleep cap, LogicTest v243 pin.
@Instinct: AFR apply timing/rendered cap in EgyMayor Stream? Renderer thread priorities? Clock source?

## 31. v244 live thin realign, hold cycle lag (Ahmed v242 MP2)
Report: MP2 edge0 dropped0 rendered525 queueV61 A19 buffered1.5 drift-2041 slew-2000 holds6 lastHold2502 resumeBank2.5 pos10 played27 total32.7. Edge fixed v242, sync/hold clock lag remains.
Root: thin-bank hold pauses clock AND AudioTrack, drift never closes during hold; resume tier escape ahead0.7 at 2.5s (lastHold2502, bank2.5 never reached on realtime delivery) drains thin and reholds. 6 holds ~15s frozen = pos10 in played27. Slew cap2000ppm closes 2.04s in ~1000s. Live realign removed whole v242 (banked flicker) left no large-drift recovery.
Fix: StartLogic.driftRealignUs live audio-master ONLY thin state (diff<-400ms, head moving, queueV<=5, ahead<=0.5s, 5s cooldown, absurd>=3s stale): clock back to presented voice once, ahead grows by |diff|, picture freezes while voice catches, no scene repeat, no hold cycle. Banked queue (v238 queue450/79 flicker) never jumps, positive live drift never jumps, VOD MKV realign unchanged.
Unchanged: v243 smooth AFR/monotonic/priority, v242 hybrid backpressure/caps900-1800/edge stall, seek, surface, HW pin, PTS, Quran, Back, Built-in v198, before-shamel, one connection.
Copy paths: StartLogic.driftRealignUs live-thin guard, LogicTest v244 pin.
@Instinct: live thin-state audio-master realign vs hold cycle in EgyMayor Stream? Queue/ahead thresholds?
