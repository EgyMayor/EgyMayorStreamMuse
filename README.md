# EgyMayorStreamMuse v0.9.0

Clean-room IPTV player built 2026-12-11 from studying EgyMayor Stream
(v1.1.25 / v1.1.26 / v1.1.34) and Shamel TV, applying the enhancement +
performance plans in `../egymayor-analysis/`. Original code throughout;
no code, assets or keys copied from either app. Ships no content —
bring your own Xtream Codes login or M3U playlist.

## What it does
- Xtream Codes + M3U (URL) accounts; credentials encrypted at rest with
  an AndroidKeyStore AES-GCM key; account expiry/connections shown.
- **SQLite catalogue (v0.8.0):** large lists never live in RAM. Rows
  stream from each server into SQLite (WAL, one transaction per
  account, rollback keeps old data); UI shows stored data instantly,
  refreshes in background, lists page 200 at a time in a <=600-row
  sliding window, search is SQL LIKE over Arabic-normalised names.
- Tabs: Live / Movies / Series / Favourites; categories with counts.
- Arabic-aware token-prefix search index (ة/ه, ى/ي, diacritics) over
  the whole catalogue, debounced, off the main thread.
- Multiple accounts: switch on the main page, or open **All accounts
  combined** to browse/search/play every account's content at once
  (categories and search results are labelled by account; each stream
  uses its own account's credentials; one failing account does not
  block the rest)
- **FFmpeg software audio** (built from source, LGPL): AAC, AC3,
  E-AC3, DTS/DTS-HD, TrueHD, MP3/MP2, Vorbis, Opus, FLAC, ALAC, AMR,
  PCM — silent channels on boxes without licensed decoders now play
  with sound. Audio passthrough toggle for TV/AVR.
- Video: AFR refresh-rate matching, tunneling toggle, PiP, sleep
  timer, stream diagnostics, honest codec warnings
- Catch-up (archive channels), continue watching, poster/logo
  thumbnails, channel numbers, ratings, A-Z sort, parental PIN with
  locked/hidden categories
- Deliberately **no EPG, no recording, no multiview** — lean, fast,
  focused on playback. See COMPETITORS.md for the market analysis.
- Look & feel (v0.9.0): near-black neutral surfaces with EgyMayor
  red brand accent, pill tabs with red selected state, poster rows
  with title/meta/favourite star and initial-letter placeholders,
  settings as two-column cards on one screen, centred login card,
  player scrims. Two-row header keeps global search always visible,
  plus a category filter field (Arabic-normalised). Input: D-pad,
  mouse (hover highlight, wheel scroll, right-click menus, ⋮ row
  affordance) and touch (ripple, fling) all supported.
- Settings: search for updates, automatic update check on/off,
  buffer size, live format (HLS/TS first), preferred audio/subtitle
  language, default speed, default aspect, User-Agent, clear
  history/favourites, about
- Import/export many accounts at once as JSON
  (`{"accounts":[{"name","server","user","pass","m3u"}]}`), and
  import/export watch history + favourites as JSON (merge-safe:
  nothing on the box is removed). Combined files are accepted.
- EPG now/next for the focused live channel (`get_short_epg`).
- Series episodes, resume positions, watched marks, favourites,
  auto-next episode.
- Red brand accent carried from icon into focus rings/selection;
  dark 10-foot UI, overscan-safe margins, D-pad first.

## Playback — built for real providers
- Media3 ExoPlayer 1.4.1: HLS, DASH, RTSP, SmoothStreaming and
  progressive (MPEG-TS, MP4, MKV, AVI, FLV…), adaptive bitrate,
  decoder fallback, extension-renderer mode on (FFmpeg audio slot).
- Live format fallback chain: `.m3u8` → `.ts` → bare URL.
- User-Agent rotation when a provider refuses a client.
- Cross-protocol redirects, 15 s connect / 30 s read timeouts.
- Stall watchdog, bounded retries with plain-language errors,
  external-player (VLC/MX) handoff as last resort.
- Audio/subtitle track picker (Arabic preferred), speed control,
  aspect fit/fill, D-pad zapping, one reused player across zaps.
- Zap/start time shown on screen so performance is measurable.

## Performance choices
- ~2.5 MB APK (framework UI, no Compose/AppCompat), minSdk 24,
  targetSdk 34, manual aapt2+javac+d8 build (see `build.sh`).
- Streaming parsers, in-memory favourite/watched sets, search index
  built once, zero catalogue re-parse per keystroke.
- Next: R8 shrink (Guava/Media3), Baseline Profiles, catalogue
  SQLite cache + cache-first startup, poster grid, FFmpeg audio
  extension build, parental PIN, catch-up, recording, multiview.

## Build
Needs JDK 17 + Android SDK platform 34/build-tools 34 and the AAR/JAR
dependencies in `libs/` (Media3 1.4.1 modules: common, container,
datasource, decoder, extractor, database, exoplayer, hls, dash, rtsp,
smoothstreaming; AndroidX annotation/collection/core/exifinterface/
lifecycle-common/concurrent-futures/versionedparcelable/
annotation-experimental; Guava android). Then `./build.sh`.
Signed with a local debug key — generate your own release key before
distributing.
