# EgyMayorStreamMuse v0.9.178 (dev)

Clean-room IPTV player built from studying EgyMayor Stream and
applying the enhancement + performance plans. Original code
throughout; no code, assets or keys copied. Ships no content —
bring your own Xtream Codes login or M3U playlist.

13.2 MB APK, framework UI (no Compose/AppCompat), minSdk 21
(Android 5+; ExoPlayer2 default, IJK on Android 6+),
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
- **Live preview:** corner preview with sound of the focused
  channel while browsing the live list (Mute/Unmute remembered).
- **Posters:** memory + ~100 MB on-disk LRU cache of downsampled
  thumbnails, prefetch ahead of scrolling, modes Off / Idle
  (fetch only when not scrolling) / Always.
- **Hidden categories**, catch-up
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

- **Engines:** ExoPlayer2 2.19.1 (default for Live, Movies,
  Series and Quran; HLS, DASH, RTSP, SmoothStreaming, progressive
  MPEG-TS/MP4/MKV/AVI/FLV…), one **IJK** player (GSY FFmpeg 6.1.7,
  Android 6+, hardware/software video columns, OpenSL audio with
  internal AudioTrack fallback), the platform **Built-in**
  MediaPlayer, and External handoff. Apply per section or to all
  sections (section wins); a runtime pick is current item only.
  No auto-switch while playing; bounded retries changing material,
  then a one-tap switch line.
- **Audio:** Exo/Built-in use platform decoders (MP2 remapped to
  platform MP3). AC3/E-AC3/DTS/TrueHD with no platform decoder is
  silent on Exo and shows a one-tap switch to IJK, whose FFmpeg
  audio decodes them (LGPL; see `audio-engine/` for the kept
  FFmpeg-audio extension sources and licences). Audio passthrough
  and tunneling toggles for TV/AVR.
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

### Test / debug build (Gradle)

Needs JDK 17 and Android SDK platform 34. From a fresh clone:

```sh
./gradlew test           # pure-logic tests, 473 checks, no emulator
./gradlew assembleDebug  # debug APK: app/build/outputs/apk/debug/
```

The app module (`app/build.gradle`) compiles the existing layout
in place: sources in `src/`, resources in `res/`, manifest in
`AndroidManifest.xml` (also the single source for versionCode /
versionName). Dependencies (ExoPlayer2 2.19.1 + GSY IJK AARs,
Guava) are fetched into `libs/` by `fetch-alt-players.sh`. The debug APK uses your own debug key; it is not the
release build and will not install over a release install.

`./gradlew test` runs `tests/LogicTest.java`, a plain `main()`
harness (not JUnit) over the pure-logic classes, exactly like
the `build.sh` test gate. It needs no device, emulator, account
or credentials, and exits non-zero if any check fails.

### Release build (manual pipeline)

Needs JDK 17 and Android SDK platform 34 / build-tools 34, plus
the AAR/JAR dependencies in `libs/` (ExoPlayer2 2.19.1 and GSY
IJK modules plus Guava/annotation, fetched and SHA-256 verified
by `fetch-alt-players.sh`). Then:

```sh
./build.sh
```

This runs the logic tests in parallel with a manual aapt2 + javac
pipeline (test gate must pass before R8), caches extracted
library AARs/resources by hash, then R8 + zipalign + apksigner
and produces the signed APK in the repo root. It signs with a local debug key
(`muse-debug.keystore`, created on first build, never in the
repo) — generate your own release key before distributing, and
keep the same key for every release or forced updates will not
install over the old version.
