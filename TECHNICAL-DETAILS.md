> Historical dossier (2026-12-13, v0.9.40). Current release v0.9.135; Media3 1.11.2 pinned for next build. Facts below may be stale.

# EgyMayor IPTV — Full Technical Details & Competitor Comparison

Date: 2026-12-13 · Performance first · One-file dossier
Apps studied: EgyMayor Stream (github.com/EgyMayor/EgyMayorStream, v1.1.81) ·
EgyMayorStreamMuse (github.com/EgyMayor/EgyMayorStreamMuse, v0.9.40) ·
IPTV Smarters Pro 2.2.2.4 · Shamel TV 1.4 · Leaders: TiviMate, OTT Navigator,
Sparkle TV, Televizo, IBO Player.
Method: static APK analysis (never executed Smarters/Shamel), source audit of
Muse, repo/APK inspection of EgyMayor Stream, prior teardowns 2026-12-11/12,
web research 2026-12-13. Web prices/features marked ~ are unverified
(affiliate SEO conflicts). Secrets found in competitor APKs are redacted.

---

## 1. EgyMayor Stream (Ahmed's app) — v1.1.81

- Repo: public, README + CHANGELOG, APKs 1.1.77/1.1.78 in root, latest
  1.1.81 via GitHub Releases (distribution-v1.1.81), version.json on
  github.io, SHA-256 verified (56966f6d…), size 2,561,155 B (~2.5 MB).
- Package com.egymayor.liteiptv, plain Java, programmatic UI, R8-shrunk,
  minSdk 19 (Android 4.4 — widest box support of all apps here),
  ABIs arm64 + armeabi-v7a only, FFmpeg audio .so per ABI.
- Engines: ExoPlayer 2.18.6 + FFmpeg software audio, Built-in MediaPlayer,
  external VLC/MX; MpvEng stub. HLS/progressive; learned engine/URL/UA/
  buffer per server+format, stall watchdog, dead-channel marking/zap-skip,
  silent-audio probe, no-picture detection, preview corner carry-over.
- Catalogue: in-memory lists + TSV cache (CatDb opt-in/off), streaming
  JSON, parallel fetch, poster prefetch/row-bind optimisation; v1.1.81
  notes: faster saved-catalogue opens, progress + categories while rows
  arrive, last good list kept during refresh.
- Accounts: Xtream + M3U (URL/file), multi-account + combined all-accounts,
  cross-account search, Keystore Vault (AES-GCM), password-encrypted
  export, history/favourites backup merge, expiry/connections panel.
- Player: AFR (refresh-rate matching), overscan, auto-next episode,
  sleep timer, diagnostics + crash report, audio/subtitle picker,
  volume boost, FPS handling, forced verified self-update
  (HTTPS host allow-list + SHA-256 + signature + monotonic version).
- Quran tab (mp3quran.net) also present in 1.1.81 strings.
- Gaps: ExoPlayer 2 (pre-Media3, no DASH/RTSP classes), no EPG/catch-up/
  parental PIN (by owner choice: EPG/recording/multiview vetoed),
  English-first UI, in-memory catalogue risk at 400k rows vs SQLite.

## 2. EgyMayorStreamMuse (our app) — v0.9.40

- Repo: public, full source (21,350 lines Java, MainActivity 8,735,
  PlayerActivity 3,342, Db 1,122, Updater 1,050, Api 864, Posters 687),
  tests/LogicTest (204 checks), build.sh lean manual build
  (aapt2+javac+d8+zipalign+apksigner, JDK17, SDK34), version.json +
  APK in repo root, keep-last-2-APKs rule.
- Package com.egymayor.muse, minSdk 24, targetSdk 34, ~6.5 MB,
  permissions only INTERNET / ACCESS_NETWORK_STATE /
  REQUEST_INSTALL_PACKAGES / RECEIVE_BOOT_COMPLETED, allowBackup=false,
  largeHeap=true, hardwareAccelerated, Leanback + launcher, PiP player.
- Catalogue: SQLite WITHOUT ROWID (PK = acct,kind,seq,id — table B-tree
  is the index), WAL, synchronous=NORMAL, cache_size 8MB (4MB low-RAM),
  mmap 64MB (32MB low-RAM), temp_store=MEMORY, incremental auto-vacuum,
  journal cap, busy_timeout 8s, PRAGMA optimize/ANALYZE after import
  (v0.9.40). Paging 200/window, SQL search with Arabic normalisation
  (sparse nameNorm), URL-prefix/ext/rating compaction (~400k rows in
  ~41MB data), totals/per-server counts cached, categories cached
  (bounded LRU 24), episodes bounded LRU 24.
- Refresh: cache-first instant lists, background parallel all servers
  (cap 8, live→movies→series phases), per-stage stamps, split TTL
  Live 6h / Movies+Series 24h (v0.9.39), batched short transactions,
  generation guards so refresh never resets selection/scroll/press,
  manual Refresh forces, failure banner, per-server progress.
- Accounts: Xtream + M3U URL/file, multi-account combined + switch,
  server order drives category order, import/export JSON many accounts,
  encrypted export, history/favourites import/export merge,
  Keystore AES-256-GCM credentials, expiry/connections.
- Player: Media3 1.4.1 (HLS/DASH/RTSP/SmoothStreaming/progressive) +
  FFmpeg 6.0.2 audio-only SW decode (AC3/EAC3/DTS/TrueHD/Opus/FLAC…,
  LGPL, built from source, arm64+v7a), Built-in engine + Auto,
  external + user-added player, per-type player choice, learned
  URL/UA/buffer/dead marks, silent-audio probe, no-picture detection,
  stall watchdog + auto-reconnect all media, preview-first (right
  column) with fullscreen carry-over, AFR, tunneling, passthrough
  opt-in, audio/subtitle picker (Arabic preferred), speed cyclic menu,
  volume/brightness edge sliders, seek ±10s pills, numeric zap,
  sleep timer, PiP, stream info (start seconds, buffer, codecs).
- UI: framework views (no Compose overhead), near-black/red themes
  (6 colours), one-row text-labelled controls, one-row search
  (categories + list, Enter = all accounts), per-section
  Favourites/Continue, list/grid per section + columns 1–10,
  Movies/Series grid + Live list defaults, sort menu, PIN locks with
  search-leak fix, dashboard optional, settings one screen no scroll,
  mouse + remote + touch everywhere, Quran tab (245 reciters,
  114 surahs, 188 radios, ETag cache, Arabic font, zero-account use).
- Caching/memory (v0.9.39): onTrimMemory/onLowMemory shed poster/
  episode/category caches (competitors don't), poster memory LRU
  heap/8 clamped (low-RAM 4–12MB), poster disk LRU by free space
  8/16/32MB with true-LRU touch, RGB_565 opaque posters, expiring
  failure cache, downsampled decode, scroll-pause, prefetch cap
  low-RAM 12 vs 30.
- Update: silent check, forced latest, blocking progress box with
  resume, HTTPS host allow-list, SHA-256 + signer verification,
  cache-buster, cached APK deleted when up to date.
- Diagnostics: crash report, hang/bug report shareable, breadcrumbs
  (secrets stripped), storage sizes, speed test.
- Gaps: no QR/web onboarding, no profiles, no custom groups/rename
  (hide + order exist), no Arabic UI/RTL full, no Stalker/MAG,
  no Chromecast, no VOD SimpleCache, OFFSET paging (keyset planned),
  MainActivity monolith, debug signing key (owner release key needed
  before wide distribution), not Play-distributed.

## 3. IPTV Smarters Pro 2.2.2.4 (static)

- 85.7 MB, 7 ABIs, minSdk 17/targetSdk 28, Leanback, 104 activities,
  12,194 classes, repacked generic cert (caution).
- SQLite catalogue DB-per-concern, freshness/status tables,
  categories-first, daily background import — but SELECT * unpaged,
  no catalogue indexes, all-TEXT columns.
- IJKPlayer+FFmpeg default (full SW video+audio), ExoPlayer 2,
  MediaPlayer, VLC/MX + user-added external, per-type choice,
  HW/SW, Chromecast, resume prompt, sort, search every surface,
  sub-categories, parental PIN, catch-up, TMDB/trailer/cast,
  OpenVPN, speed test, announcements/FCM, WHMCS billing, ads/analytics.
- Multi-user switch only (no combined), plain-text passwords/PIN,
  cleartext, excess permissions. Lesson adopted: freshness tables,
  search everywhere, sort, resume prompt, per-type player, dashboard.

## 4. Shamel TV 1.4 (static, IBO family)

- 24.4 MB, app.shamel.tv, minSdk 21/targetSdk 34, 4 ABIs,
  ~15,591 classes, unobfuscated, largeHeap, cleartext, allowBackup.
- Realm MTV.realm parse-once DB queries; refresh clears+reloads,
  favourites re-applied by name (fragile). Xtream/M3U/web-upload/QR
  onboarding via MAC+key backend, trial→paid device activation.
- ExoPlayer 2.18.6 + FFmpeg 4.2.5 audio preferred, HW video only,
  Cronet, 9 duplicated player screens, new player per play, default
  buffering, retry ×3, dead PiP, Fit/Fill only, no RTSP.
- EPG/catch-up/TMDB/external subtitles, parental PIN default 0000,
  server-driven localisation ~180 strings, in-app APK update unverified.
- Security: plain-text creds/PIN/tokens, embedded third-party secrets,
  trust-all TLS for images, spoofable device-ID auth, HTTP logging.
  Do not copy any of that. Lesson adopted: DB-backed lists, QR demand.

## 5. Leaders

| App | Strength | Weakness vs us |
|---|---|---|
| TiviMate | Cable-box feel, best grid EPG, AFR, custom groups | TV-only, premium paywall, EPG-centric (vetoed), cache bloat |
| OTT Navigator | Configure everything, profiles, per-channel decoder memory, parallel load | Complex, premium, EPG-heavy |
| Sparkle TV | DVR/PVR, many sources, AFR free | Recording focus (vetoed), subscription |
| Televizo | Light/fast cheap boxes, Chromecast | ~30MB, ads/premium, fewer engines |
| IBO Player | QR/web MAC onboarding everywhere | Per-device fee, backend custody, plain security |
| Smarters | Every platform, easy login, SW decode | 85MB, unpaged, plain-text, ads |
| Shamel | QR onboarding, Arabic demand | 24MB, Realm fragile, insecure, Exo2 |

## 6. Comparison matrix (● yes ◐ partial ○ no)

| Area | EgyMayor 1.1.81 | Muse 0.9.40 | Smarters | Shamel | TiviMate | OTT |
|---|---|---|---|---|---|---|
| Size | **2.5MB** | 6.5MB | 85.7MB | 24.4MB | ~? | ~? |
| minSdk | **19** | 24 | 17 | 21 | TV | ? |
| Xtream/M3U file+URL | ● | ● | ● | ● | ● | ● |
| Combined multi-account | ● | ● | ○ switch | ○ switch | ◐ | ◐ |
| Cross-account search | ● | ● | ◐ | ● | ◐ | ● |
| Catalogue | memory+TSV | **SQLite paged+indexed** | SQLite unpaged | Realm | DB cache | per-provider DB |
| Arabic search | ◐ | ● normalised | ○ | ◐ | ○ | ○ |
| Quran | ● | ● | ○ | ○ | ○ | ○ |
| Player | Exo2+FFmpeg audio+Built-in | **Media3+FFmpeg audio+Built-in** | IJK full SW | Exo2+FFmpeg audio | Exo HW/SW | multi-engine |
| DASH/RTSP | ○ | ● | ◐ | ○ | ◐ | ◐ |
| SW audio AC3/DTS | ● | ● | ● | ● | ◐ | ● |
| Preview-first | ● corner | ● right column | ○ | ○ | ◐ | ◐ |
| Catch-up | ○ | ● | ● | ● | ◐ | ● |
| EPG/recording/multiview | ○ veto | ○ veto | ◐ | ◐/○/○ | ● premium | ● premium |
| Parental PIN | ○ | ● | ● plain | ● 0000 | ◐ | ● profiles |
| Poster grid/metadata | ● TMDB | ● posters | ● TMDB | ● TMDB key | ● | ● |
| QR onboarding | ○ | ○ | ○ | ● | ○ | ○ |
| Encrypted creds | ● Vault | ● Keystore | ○ plain | ○ plain | ? | ? |
| Verified forced update | ● | ● | ○ | ○ unverified | Play | Play |
| Memory trim/low-RAM | ◐ | **●** | ○ | ○ | ○ | ○ |
| Mouse+remote+touch | ● | ● | ◐ | ◐ | remote | ● |
| Backup encrypted | ● | ● | ◐ | ◐ server | ◐ premium | ● |

## 7. Performance budgets & where we stand

Budgets (cheap 1–2GB box): cold start to cached catalogue <800ms,
zap to first frame <1.5s (target <1s), 60fps D-pad scroll,
search <100ms at 20k (SQL at 400k), memory <25% RAM low-RAM,
rebuffer <0.5%, footprint ≤56MB total.
Proven on Ahmed's device: 402,097 items / 7 servers shown, posters/grid,
Quran working. Not yet device-proven: v0.9.39 trim/TTL, v0.9.40 optimize.
Techniques: cache-first + background refresh, parallel servers,
streaming JSON+gzip, batched DB writes, paging, indexes+ANALYZE,
compaction, poster LRU+disk+RGB565, learned buffer/URL/UA/engine,
preview carry-over, generation guards, bounded caches, low-RAM profile.

## 8. Ranked roadmap (performance first, lean scope)

P0 done v0.9.39/40: trim handling, split TTL, low-RAM scaling,
poster cap by free space, RGB565, bounded caches, PRAGMA optimize.
P1 next: QR onboarding without credential custody (local network),
keyset pagination deep scroll, custom groups/hide/reorder/rename +
duplicate folding, profiles on PIN, per-channel learned decoder/track,
audio delay/downmix clarity, full backup incl. settings/groups,
home rows/TV home, subtitle side-load SRT/VTT, Xtream metadata
(get_vod_info, no embedded TMDB key), Arabic UI+RTL offline.
P2: VOD-only Media3 SimpleCache (never live), cheap freshness probe,
Stalker only if demanded, Chromecast/voice, R8 shrink, Baseline
Profiles, ABI splits, owner release signing, signed version feed.
Never copy: EPG/recording/multiview (owner veto), plain-text creds,
embedded keys, trust-all TLS, unverified updates, activation servers,
ads/analytics/billing/VPN bloat, unpaged SELECT *, Realm clear-reload.

## 9. Verdict

EgyMayor Stream wins size/minSdk/simplicity. Muse wins catalogue scale,
Media3 formats, combined accounts, Arabic search, Quran, security,
update integrity, memory management. Smarters wins platform reach +
full SW video. Shamel/IBO win QR onboarding. TiviMate/OTT win EPG/
profiles/groups (partly vetoed). Our moat: lean + fast + combined +
Arabic + Quran + secure, at 6.5MB, on cheap boxes, mouse/remote/touch.

## 10. External report review (2026-12-13, learned + verified)

A second study (store pages only, no APK inspection) claimed:
1. EgyMayor Stream keeps whole lists in memory — true (see §1), main
   risk at large providers; Muse already paged SQLite.
2. Muse redraws full list per page / on player return — partly true:
   notifyDataSetChanged rebinds only visible rows, but onResume
   notified cats+list+grid. Fixed v0.9.40: only visible surface.
3. Muse searches whole catalogue per key press — search is debounced
   150ms, background SQL, generation-guarded; LIKE '%token%' still
   scans the kind partition (no index can serve leading wildcard).
   Token-prefix/FTS index is the future fix, weighed vs DB size.
4. History saved on main thread per zap — true (JSON of ≤200 rows +
   apply()). Fixed v0.9.40: cache sync, serialise/write on IO thread.
Targets proposed there (open <2s, zap <1.5s, 50k scroll no stutter,
<150MB at 100k items, APK <5MB) are adopted as budgets except APK:
6.5MB includes FFmpeg SW audio for AC3/DTS silence — worth the bytes;
EgyMayor Stream proves 2.5MB possible without Media3/DASH/RTSP.
Smarters/Shamel store-page claims in that report are weaker than our
static APK analysis (§3/§4) — EPG/catch-up/PIN verified in code.
