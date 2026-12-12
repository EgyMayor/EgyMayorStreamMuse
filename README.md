# EgyMayorStreamMuse v0.9.7

Clean-room IPTV player built from studying EgyMayor Stream and
applying the enhancement + performance plans. Original code
throughout; no code, assets or keys copied. Ships no content —
bring your own Xtream Codes login or M3U playlist.

~5.9 MB APK, framework UI (no Compose/AppCompat), minSdk 24,
targetSdk 34. Performance first: it is built to stay fast on cheap
1–2 GB Android TV boxes with 100k+ item catalogues.

## What it does

- **Accounts:** Xtream Codes and M3U (remote URL or local file,
  including `.m3u.gz`); many accounts at once — switch on the main
  page or browse **All accounts combined** (categories/search
  labelled by account, each stream uses its own credentials, one
  failing account does not block the rest). Credentials encrypted
  at rest with an AndroidKeyStore AES-GCM key. Account
  expiry/connections shown, with a warning when expiry is near.
- **SQLite catalogue:** large lists never live in RAM. Rows stream
  from each server into SQLite staging tables in short transactions
  (a failed refresh keeps the previous catalogue); the UI shows
  stored data instantly and refreshes in the background (6 h
  freshness, manual refresh forces). Lists page 200 rows at a time;
  categories, counts and search are SQL. Catalogue fetches retry
  with backoff and fall back to sequential requests for
  single-connection panels.
- **Sections:** Live / Movies / Series, each with its own
  favourites and continue-watching rows, categories with counts
  (including sub-categories), list or poster-grid layout, sort by
  provider order / A–Z / Z–A / channel number / newest.
- **Search:** always-visible global search plus a category filter,
  Arabic-normalised (ة/ه, ى/ي, diacritics, tatweel) SQL token
  matching over the whole catalogue, debounced, off the main thread.
- **Live preview:** muted corner preview of the focused channel
  while browsing the live list.
- **Posters:** memory + ~100 MB on-disk LRU cache of downsampled
  thumbnails, prefetch ahead of scrolling, modes Off / Idle
  (fetch only when not scrolling) / Always.
- **Parental PIN** with locked/hidden categories, catch-up
  (archive channels), resume positions, watched marks, auto-next
  episode, optional dashboard, speed test.
- **Import/export:** many accounts at once as JSON
  (`{"accounts":[{"name","server","user","pass","m3u"}]}`),
  optionally **password-encrypted** (PBKDF2-HMAC-SHA256 +
  AES-256-GCM envelope); watch history + favourites export/import
  is merge-safe (nothing on the box is removed) and identifies
  accounts by a privacy fingerprint — no server, username,
  password or playlist URL in the history file.
- **Forced updates:** every launch checks for a newer version;
  when one exists a non-cancelable update box downloads and
  installs it (HTTPS host allow-list, SHA-256 and signing
  certificate verified) — old versions do not stay usable.
- **Diagnostics:** local crash report with exception messages
  stripped (they can contain logins), two-failed-starts recovery,
  and a copyable diagnostics summary with no credentials in it.
- Deliberately **no EPG guide, no recording, no multiview** —
  lean, fast, focused on playback.
- Look & feel: near-black surfaces with EgyMayor red accent, pill
  tabs, poster rows with initial-letter placeholders, settings as
  cards fitting one screen (no scrolling), centred login card.
  Input: D-pad remote, mouse (hover, wheel, right-click menus)
  and touch are all supported everywhere.

## Playback — built for real providers

- **Two engines:** Media3 ExoPlayer 1.4.1 (HLS, DASH, RTSP,
  SmoothStreaming, progressive MPEG-TS/MP4/MKV/AVI/FLV…) and the
  platform **Built-in** MediaPlayer, which plays many live
  channels that hang or go green on Exo. Auto policy picks per
  content type, remembers what worked per channel/server, and
  switches engine automatically when playback stalls, produces
  no picture, or produces silent audio. External player
  (VLC/MX/custom) handoff per type as a last resort.
- **FFmpeg software audio** (built from source, LGPL): AAC, AC3,
  E-AC3, DTS/DTS-HD, TrueHD, MP3/MP2, Vorbis, Opus, FLAC, ALAC,
  AMR, PCM — silent channels on boxes without licensed decoders
  play with sound. Audio passthrough toggle for TV/AVR.
- Live format fallback chain (`.m3u8` → `.ts` → bare URL),
  User-Agent rotation when a provider refuses a client,
  cross-protocol redirects, stall watchdog with bounded retries
  and plain-language errors, dead-channel marking.
- Audio/subtitle track picker (Arabic preferred, subtitles
  rendered), speed control, aspect fit/fill, D-pad zapping with
  one reused player, AFR refresh-rate matching, tunneling toggle,
  PiP, sleep timer, volume boost past system max, stream
  diagnostics, zap/start time shown on screen.

## Build

Needs JDK 17 and Android SDK platform 34 / build-tools 34, plus
the AAR/JAR dependencies in `libs/` (Media3 1.4.1 modules and
AndroidX/Guava jars; the FFmpeg audio engine is prebuilt under
`audio-engine/`). Then:

```sh
./build.sh
```

This runs a manual aapt2 + javac + d8 + zipalign + apksigner
pipeline and produces the signed APK in the repo root. It signs
with a local debug key (`muse-debug.keystore`, created on first
build) — generate your own release key before distributing, and
keep the same key for every release or forced updates will not
install over the old version.

Pure-logic proof harness (backup crypto, fingerprints, Arabic
title normalisation), runnable on any JVM:

```sh
javac -encoding UTF-8 -d /tmp/muse-test \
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
  tests/LogicTest.java
java -cp /tmp/muse-test com.egymayor.muse.LogicTest
```
