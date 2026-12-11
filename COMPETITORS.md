# Competitor feature matrix — EgyMayorStreamMuse vs the field

Compiled 2026-12-11 from public sources (see Sources) plus local static
analysis: `../shameltv-analysis/EVERYTHING.md` (Shamel TV v1.4, IBO-family)
and `../egymayor-analysis/ENHANCEMENTS.md` (EgyMayor Stream v1.1.26).
Current Muse state = v0.5.0 README.

**Source-quality warning:** most public IPTV-player "reviews" are SEO
affiliate pages; prices/feature splits conflict between them and change
often. Figures below are ranges marked ~ and must be re-verified on the
official store/product page before being quoted to users. Where sources
disagree, that is noted rather than hidden.

**The headline lesson (Ahmed's test: "many channels had no sound"):**
every serious competitor ships a software audio decoder (FFmpeg) or
multiple engines. Shamel: ExoPlayer 2.18.6 + FFmpeg 4.2.5 audio
*preferred* over platform audio. EgyMayor: ExoPlayer + FFmpeg 4.2.9 audio
+ MediaPlayer + external VLC/MX + engine auto-switching. Muse v0.5.0:
Media3 with extension-renderer mode ON but **no FFmpeg extension actually
bundled** (not published on Google Maven; needs a native build). Channels
whose audio is AC3/E-AC3/DTS/TrueHD on a box/TV without a licensed
hardware decoder therefore play video with silence. This is the #1 gap —
before any new UI feature.

---

## 1. At a glance

| App | Platforms | Price model (~) | Positioning |
|---|---|---|---|
| TiviMate | Android TV/Google TV/Fire TV (TV-first, not touch) | Free (1 playlist) / Premium ~$9.99/yr or ~$33.99–34.99 lifetime, 5 devices, via Companion app | The benchmark: cable-box feel, best grid EPG |
| OTT Navigator | Android phone/tablet/TV/Fire TV | Generous free / Premium ~$0.99/mo or ~$19.99 lifetime, ~5 devices (sources conflict: per-device vs 5) | Power-user: customise everything, multi-source EPG |
| IPTV Smarters Pro | Android, iOS, Apple TV, Samsung/LG, Win/Mac | Free (small iOS ad-removal IAP) | Runs everywhere, easiest Xtream login, menu-driven |
| Sparkle TV | Android TV/Google TV/Fire TV (+phone) | Free / Plus $1.49/mo, $7.99/yr, $20.99 one-time | DVR/PVR-first; many source types (Plex/Jellyfin/HDHomeRun/Tvheadend/Enigma2/Stalker) |
| Televizo | Android phone/tablet/TV; Fire TV sideload | Free with ads / Premium ~€9.99 one-off, 5 devices, 1-hour trial | Light/fast TiviMate alternative for cheap boxes (~22–30 MB) |
| IBO Player (+Pro, Shamel family) | Samsung/LG stores, Android/Fire TV APK, Apple TV, Win/Mac | 7-day trial → ~€5/yr or €10 lifetime **per device** | MAC+device-key web playlist upload; simple, poster UI |
| Shamel TV (analysed) | Android TV/Fire TV/mobile, 24.4 MB | 7-day trial → ~€7.9/device activation | IBO-family rebrand; QR/web onboarding, TMDB, subtitles |
| EgyMayor Stream (Ahmed's) | Android TV/mobile, **2.2 MB** | Free, GitHub self-update | Lean, multi-account combined, engine auto-switch |
| **EgyMayorStreamMuse v0.5.0** | Android TV/mobile, **~2.5 MB** | Free, GitHub self-update (SHA-256+signature verified) | Clean-room Media3, multi-account combined, Arabic search |

Pricing takeaway: the market charges ~€10–35 lifetime or ~$8–10/yr for
premium features (recording, multiview, catch-up, multi-playlist,
parental). Muse giving these free is a real differentiator — *if* the
features exist and playback never fails.

## 2. Feature matrix

Legend: ● yes · ◐ partial/premium/provider-dependent · ○ no · ? not documented

### EPG / guide / recording
| Feature | TiviMate | OTT Nav | Smarters | Sparkle | Televizo | IBO/Shamel | Muse v0.5 |
|---|---|---|---|---|---|---|---|
| Grid EPG (multi-day) | ● best-in-class | ● multi-view | ◐ basic/slow | ● | ● fast | ◐ neat, basic | ○ now/next only |
| EPG sources: Xtream + XMLTV (+.gz) | ● multiple XMLTV + offset | ● multi-source merge, per-channel mapping | ◐ | ● | ● incl. .gz | ◐ provider/XMLTV | ◐ short EPG only |
| EPG time offset / server clock | ● | ● | ? | ? | ● time shift | ● server offset (Shamel) | ○ |
| Programme reminders / auto-switch | ● premium auto-play | ● remind/auto-switch | ◐ | ? | ? | ○ | ○ |
| Catch-up / archive / restart | ● premium | ● | ● | ● Plus (VOD) | ● | ● Shamel timeshift screen; IBO ◐ | ○ |
| Local timeshift (pause/rewind live) | ◐ via recording | ◐ | ? | ● Plus | ○ | ○ | ○ |
| Recording (instant+scheduled, USB/SMB) | ● premium, USB/SMB | ● premium | ◐ documented, sources conflict | ● Plus DVR, series record | ○ | ○ (IBO Pro ◐) | ○ |
| EPG auto-refresh schedule | ● | ● | ◐ | ● | ● | ● launch/daily/2-day | ○ |

### Player engines / codecs / playback
| Feature | TiviMate | OTT Nav | Smarters | Sparkle | Televizo | IBO/Shamel | Muse v0.5 |
|---|---|---|---|---|---|---|---|
| Engine(s) | ExoPlayer-based, HW/SW decoder choice, external player (premium) | ExoPlayer + system/VLC-style, per-channel decoder memory | Built-in + external (VLC) | ExoPlayer-based | Built-in + external + Chromecast | ExoPlayer 2.18.6 (Shamel) | Media3 1.4.1 only |
| Software audio AC3/EAC3/DTS/TrueHD | ◐ HW/SW audio decoder + passthrough toggle | ● FFmpeg-style SW decoding, passthrough AC3/EAC3/DTS | ◐ | ◐ multi-track | ◐ track choice | ● FFmpeg audio preferred (Shamel) | **○ ← no-sound bug** |
| Audio passthrough / downmix / offset | ● passthrough, audio delay | ● passthrough, output drivers | ? | ? | ? | ◐ | ○ |
| AFR (refresh-rate matching) | ● premium | ● (via tvQuickActions on some builds) | ? | ● free | ● premium | ○ | ○ |
| Tunneling | ◐ device-dependent | ◐ | ? | ? | ? | ○ | ○ |
| PiP | ● premium | ● premium | ◐ | ? | ◐ compact mode | ○ dead code (Shamel) | ○ |
| Multiview | ● up to 9 (premium) | ● 4 (some sources 9/20 "studio") | ◐ up to 4, sources conflict | ● Plus | ○ | ○ | ○ |
| Formats HLS/TS/DASH/RTSP | ● | ● | ● | ● | ● | HLS+DASH, no RTSP (Shamel) | ● HLS/DASH/RTSP/SS/progressive |
| Subtitles: embedded + styling | ● | ● | ● | ● CC/DVB/teletext | ● | ● styling + external OpenSubtitles (Shamel) | ◐ picker, no styling/external |
| Sleep timer / speed / aspect | ● | ● | ● | ● | ● | ◐ aspect only | ◐ speed/aspect, no sleep timer |
| Corner preview while browsing | ◐ | ● preview modes | ◐ | ? | ◐ | ● preview (Shamel); EgyMayor carries engine to fullscreen | ○ |

### Playlists / accounts
| Feature | TiviMate | OTT Nav | Smarters | Sparkle | Televizo | IBO/Shamel | Muse v0.5 |
|---|---|---|---|---|---|---|---|
| Xtream / M3U(+file) | ●/● | ●/● + XSPF/Enigma2/txt | ●/● | ●/● | ●/● | ●/● | ●/◐ URL only |
| Stalker/MAC portal | ● | ● | ? not claimed | ● | ○ | ◐ MAC-key model (own backend) | ○ |
| Multiple playlists/accounts | ● premium, merged guide | ● free, merge/split, dedupe | ● profiles per playlist | ● Plus multi-source | ● free | ● switch, protected playlists | ● switch + **all combined** |
| Combined cross-account search | ◐ | ● | ◐ | ● search all | ● | ● global (Shamel) | ● Arabic-aware |
| QR / web playlist onboarding | ○ | ○ | ○ | ○ | ○ | ● **their killer feature** | ○ |
| Account expiry/connections panel | ◐ | ◐ | ● | ◐ | ◐ | ● | ● |
| Auto playlist refresh | ● | ● per-provider interval | ◐ | ● | ● | ● | ○ manual |
| Per-provider UA/headers/format | ◐ | ● UA, Referer, headers, codec | ? | ◐ | ◐ | ◐ TS/HLS setting | ◐ global UA + format fallback |

### UI/UX
| Feature | TiviMate | OTT Nav | Smarters | Sparkle | Televizo | IBO/Shamel | Muse v0.5 |
|---|---|---|---|---|---|---|---|
| Poster grid VOD + metadata | ● | ● filters genre/year/country | ● | ● programme images | ◐ | ● TMDB plot/cast/trailer (Shamel) | ○ list only, no posters/metadata |
| Custom groups, hide/reorder/rename | ● premium | ● tags, editor, renames, own logos | ◐ | ● Plus hide/sort | ◐ playlist editor premium | ● custom groups, hide cats, sort | ○ |
| Favourites / recents / continue | ● | ● + TV home rows | ● | ● Plus favourites | ● | ● | ● favourites/history/resume |
| Search (global, EPG search) | ● | ● everything | ● | ● channels+programmes+VOD | ● fast full search | ● | ● catalogue only |
| Parental PIN / profiles | ● PIN premium | ● PIN + **user profiles** | ● PIN | ● Plus PIN | ● PIN premium | ● PIN (default 0000 — bad), adult detection | ○ |
| Themes / appearance | ● accent/transparency | ● deep theming, wallpaper, layouts | ◐ | ● themes, remote remap | ◐ | ◐ grid/list, server languages | ○ one dark theme |
| Arabic / RTL | ◐ localisation varies | ◐ many languages | ● multi-language | ● multi-language | ◐ | ● server-driven ~180 strings | ◐ Arabic search; UI English-only |
| Home-screen integration (TV rows) | ◐ | ● Play Next/fav/recent rows | ○ | ● recent channels | ○ | ○ | ○ |
| Voice search / Chromecast | ◐ | ● Chromecast | ◐ | ? | ● Chromecast | ○ | ○ |

### Backup / updates / performance
| Feature | TiviMate | OTT Nav | Smarters | Sparkle | Televizo | IBO/Shamel | Muse v0.5 |
|---|---|---|---|---|---|---|---|
| Full backup/restore (settings+playlists+favs) | ● premium .tmb | ● export/import + account | ◐ | ◐ account | ● premium | ◐ server-side playlists | ◐ accounts+history+favs JSON, no settings/groups |
| Encrypted credential storage | ◐ | ◐ | ? | ? | ? | ○ plain prefs (Shamel) | ● Keystore AES-GCM |
| Self-update (sideload builds) | Play/Companion | Play | APK/site | Play + APK | Play/Downloader code | ● in-app APK, **unverified** (Shamel) | ● **verified SHA-256+signature, host allow-list** |
| Size / speed on cheap boxes | Medium; fast zap | Medium; parallel loading, image cache | Heavier, slower guide | Medium | Light (~22–30 MB), fast | 24.4 MB (Shamel) | **~2.5 MB**, parallel fetch, search index |
| Dead-channel / stall handling | ◐ | ◐ | ○ | ◐ | ◐ | ◐ retry ×3 | ● stall watchdog, format/UA fallback (EgyMayor: dead marking, learned buffers) |

## 3. Per-competitor notes — what to steal, what to avoid

- **TiviMate** — steal: grid EPG as the home screen, reminders with
  auto-switch, custom groups + hide/reorder, recording to USB/SMB,
  AFR, audio passthrough + delay, full backup file. Avoid: paywalling
  basics (multi-playlist, favourites management, external player).
- **OTT Navigator** — steal: multi-source EPG merge + offset, per-channel
  decoder/format memory, provider options (UA/headers), duplicate-channel
  folding, profiles, tags/custom categories, reminders, backup of
  *everything*, TV home rows. Avoid: settings sprawl that scares users;
  copy the depth, not the clutter — sane defaults + advanced section.
- **IPTV Smarters Pro** — steal: dead-simple Xtream login, expiry panel,
  poster VOD, multi-screen, free-everything model. Avoid: slow guide,
  menu-driven (non-grid) navigation, inconsistent feature claims.
- **Sparkle TV** — steal: DVR/timeshift as first-class, series recording,
  AFR free, themes + remote remapping, sleep timer, home-screen recents,
  extra sources later (Jellyfin/Plex/HDHomeRun). Avoid: paywalling
  favourites/VOD.
- **Televizo** — steal: light+fast on cheap boxes, XMLTV .gz, EPG time
  shift, Chromecast, clean phone+TV UI, cheap one-off premium. Avoid:
  ads in free tier; no recording/multiview is their known gap.
- **IBO/Shamel family** — steal: QR + web playlist upload (typing URLs by
  remote is the worst setup step), protected playlists, TMDB metadata +
  trailers, external subtitles, adult-category detection, demo mode.
  Avoid (from static analysis): plain-text credentials/PIN default 0000,
  embedded API keys, trust-all TLS for images, unverified APK updates,
  device-ID harvesting activation, 24 MB bloat, nine duplicated players.
- **EgyMayor Stream (Ahmed's own)** — already ahead on: 2.2 MB, combined
  multi-account, engine auto-switch with per-server memory, dead-channel
  marking, learned buffer step-up, corner preview carrying the engine
  into fullscreen, secure updater, no analytics/keys. Muse must reach
  parity here, not regress: FFmpeg audio, dead marking, preview.

## 4. "Beat them" feature list for Muse (lightweight Java/Media3)

Difficulty: S = days, M = 1–2 weeks, L = multi-week/native build.
Class: **must** = table stakes users will judge missing · **diff** =
differentiator vs the field · **skip** = don't build (yet).

### P0 — playback correctness (the no-sound fix and friends)
| # | Feature | Class | Diff. | Notes |
|---|---|---|---|---|
| 1 | **FFmpeg audio extension** (ac3/eac3/dca/truehd/mlp/aac/opus/flac…), HW first, FFmpeg fallback | must | L | Media3 doesn't publish it; native NDK build vs Media3 1.4.1 + FFmpeg 6.0, LGPL decoders only, notices in About. Alternatives: prebuilt NextLib/Jellyfin artifacts — check licence (Jellyfin build is GPL-3; avoid relabelling). This fixes "many channels no sound". |
| 2 | Audio settings: passthrough on/off, stereo downmix, audio delay ±, per-channel track/decoder memory | must | M | TiviMate/OTT parity; silence often = passthrough to a TV that can't decode. |
| 3 | Engine fallback chain + diagnostics: Media3 → format/UA variants → external VLC/MX, with on-screen reason ("AC3 audio — software decoder") | diff | M | EgyMayor parity; honest errors beat generic dialogs. |
| 4 | AFR (refresh-rate matching) + tunneling toggle | must | M | Sparkle gives AFR free; sports judder is a top complaint. |
| 5 | PiP + MediaSession + audio focus | must | S–M | Table stakes on mobile/TV. |

### P1 — guide & organisation (where TiviMate/OTT win)
| # | Feature | Class | Diff. | Notes |
|---|---|---|---|---|
| 6 | **Full EPG**: XMLTV (incl. .gz) + Xtream `xmltv.php`/`get_simple_data_table`, SQLite cache, background refresh, time offset, multi-account merge | must | L | Prerequisite for 7–9. Cache-first so guide opens instantly. |
| 7 | **Grid EPG** home screen: now-line, progress bars, day jump, programme search, channel logos | must | L | The single most-judged screen. Virtualised rows for 10k+ channels. |
| 8 | Catch-up/timeshift from grid (`/timeshift/…`, archive duration), restart programme | must | M | Needs 6; provider-dependent, surface only where `tv_archive` set. |
| 9 | Reminders + auto-switch to channel | diff | S–M | Cheap once EPG exists; TiviMate paywalls it. |
| 10 | Recording: instant + scheduled from EPG, USB/internal, series record later | must | L | Foreground service, storage design, connection-limit warning. Sparkle/TiviMate headline. |
| 11 | Custom groups + hide/reorder/rename categories & channels, duplicate folding across accounts | must | M | OTT/TiviMate parity; essential at 20k channels. |
| 12 | Parental PIN (hashed, forced change, backoff), lock/hide categories, adult detection, profiles | must | M | Do it properly — not Shamel's default-0000 plain text. |
| 13 | Poster grid + metadata (Xtream `get_vod_info`/`get_series_info`: plot/cast/rating; trailer link), image cache at display size | must | M | No embedded TMDB key; Xtream data is free. |
| 14 | Arabic UI + full RTL, Arabic search already done; more languages via `values-xx` | diff | M | Ahmed's audience; Shamel proves demand, standard localisation is offline-safe. |
| 15 | QR onboarding (phone web page → import) + M3U file import | diff | M | IBO/Shamel's killer feature without their backend/credential custody: local-network or GitHub-Pages + polling, credentials never on a server. |
| 16 | Corner preview carrying engine into fullscreen; dead-channel marking; learned per-account buffer | diff | M | EgyMayor parity — competitors restart playback. |
| 17 | Subtitle styling + side-load SRT/VTT; external subtitles via user account later | must | S–M | No embedded OpenSubtitles credentials (Shamel's mistake). |
| 18 | Full backup/restore: accounts+settings+groups+favs+history+EPG config, optional password-encrypted export | diff | S–M | Extends current JSON; TiviMate/OTT/Televizo paywall or limit this. |
| 19 | Home rows: Continue Watching, Favourites, Recently Added, Live Now (EPG progress); Android TV home integration | diff | M | OTT/Sparkle parity. |
| 20 | Multiview 2×2 (cap by decoder count + connection limit warning) | must | L | Sports headline; TiviMate 9 / OTT 4 / Sparkle Plus. |
| 21 | Sleep timer, remote-key remapping, themes/accent, font size | diff | S | Cheap polish competitors charge for. |
| 22 | Catalogue/EPG cache-first startup + Baseline Profiles + R8; keep APK <5 MB | diff | M | Protect the size/speed identity vs 22–30 MB rivals. |

### Skip / later
| Feature | Class | Why |
|---|---|---|
| Stalker/MAC portal | skip→later | Real demand (OTT/Sparkle) but support-heavy; add only if users ask. |
| Plex/Jellyfin/HDHomeRun/Tvheadend sources | skip | Sparkle's niche; dilutes IPTV focus. |
| Cloud sync / accounts backend | skip | Privacy + cost; encrypted file backup covers migration. |
| Activation/licence server, device-ID tracking | skip | IBO/Shamel model; trust + security liability. Free+verified updates is the brand. |
| Embedded TMDB/OpenSubtitles keys | skip | Extractable secrets (Shamel); use Xtream metadata + user keys. |
| Ads / paywalling basics | skip | Televizo/TiviMate friction; free completeness is the wedge. |
| Samsung/LG/iOS ports | skip | Smarters/IBO territory; Android TV depth first. |
| Chromecast / voice search | later | Nice (Televizo/OTT), not decisive on TV boxes. |

## 5. Top 20 to build, in priority order

1. FFmpeg software audio (AC3/EAC3/DTS/TrueHD) — fixes no-sound
2. Audio passthrough/downmix/delay + per-channel track memory
3. Playback fallback chain with honest on-screen diagnostics
4. AFR + tunneling toggle
5. PiP + MediaSession + audio focus
6. Full EPG engine (XMLTV .gz + Xtream, cache, offset, refresh)
7. Grid EPG home screen with programme search
8. Catch-up / restart from grid
9. Reminders with auto-switch
10. Recording (instant + scheduled, USB)
11. Custom groups, hide/reorder/rename, duplicate folding
12. Parental PIN + profiles
13. Poster grid + Xtream metadata
14. Arabic UI + RTL
15. QR onboarding + M3U file import
16. Corner preview + dead-channel marking + learned buffers
17. Subtitle styling + side-load
18. Full encrypted backup/restore (incl. settings/groups)
19. Home rows + Android TV home integration
20. Multiview 2×2

Sequencing: 1–5 make every channel play with sound (trust), 6–10 match
the guide/DVR benchmark, 11–15 match organisation/family/setup, 16–20
are the differentiators competitors charge for or do badly. Throughout:
keep the ~2.5 MB, no-analytics, Keystore-encrypted, verified-update
identity — that combination (complete + free + tiny + private) is how
Muse beats apps that are bigger, paywalled, or harvesting device IDs.

## Sources (accessed 2026-12-11; SEO-heavy, verify before quoting)
- Local: `../shameltv-analysis/EVERYTHING.md`, `../egymayor-analysis/ENHANCEMENTS.md`, Muse `README.md` (v0.5.0)
- TiviMate: https://playlistm3u.com/iptv-guides/tivimate-premium/ · https://tivimategolden.com/blog/tivimate-premium-vs-free/ · https://www.zerobuffering.com/blog/tivimate-premium-lifetime-account-guide-2026 · https://tivimateelite.com/blog/how-to-organize-tivimate-channels/ · https://watchmyiptv.com/blog/tivimate-backup-restore-guide
- OTT Navigator: https://www.genovatv.net/en/iptv-apps/ott-navigator · https://iptv4ksubscriptions.com/en/blog/ott-navigator-guide/ · https://ottnav.github.io/faq.html · https://www.apkmirror.com/apk/scillarium-studio/ott-navigator-iptv/
- IPTV Smarters Pro: https://www.genovatv.net/en/iptv-apps/iptv-smarters-pro · https://eu-iptvbox.com/iptv-smarters-pro-review-setup/ · https://www.chaipa.net/en/compare/
- Sparkle TV: https://sparkle.co.com/download/ · https://sparkle.co.com/sparkle-tv-plus-features/ · https://sparkle.co.com/faq/
- Televizo: https://www.genovatv.net/en/iptv-apps/televizo · https://playlistm3u.com/iptv-apps/televizo-review/ · https://iptvguidedaily.com/how-to-install-televizo-on-firestick/
- IBO Player: https://www.genovatv.net/en/iptv-apps/ibo-player · https://www.zynplayer.com/blog/zyn-player-vs-ibo-player
- Audio/FFmpeg: https://ptiptv.com/topic/176-how-to-fix-audio-desync-lag-no-sound-issues-in-media-players-2026-guide/ · https://github.com/mr-bhavya/db-world/blob/HEAD/db-world-frontend/android/FFMPEG_AUDIO_DECODER.md
