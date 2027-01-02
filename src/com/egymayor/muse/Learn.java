package com.egymayor.muse;

import java.util.ArrayList;
import java.util.List;

/**
 * Learned playback state, persisted through Store settings (set_learn_*).
 *
 * Everything the player discovers about a channel / host / account that
 * actually worked is remembered here so the next open starts from the
 * winning combination instead of re-running the whole fallback ladder:
 * URL form, User-Agent, audio decoder mode, buffer level,
 * no-Range safe mode, track languages, aspect, and dead-channel marks.
 *
 * Keys are item keys (acctId:kind:id); hosts are bare host names.
 * Both are sanitised before becoming setting-key suffixes, so a hostile
 * or odd key can never collide with a real setting name.
 *
 * MainActivity contracts:
 *  - isDead/markDead/clearDead/resetDead/deadCount for list ✕ marks and
 *    a Settings "reset dead channels" row.
 *  - Preview carry-over: build the preview ExoPlayer, then call
 *    handOver(player, itemKey, url) and launch PlayerActivity with
 *    intent extras "carryKey" = itemKey and "acctId" = account id.
 *    PlayerActivity adopts the running player (no reconnect) when the
 *    key matches, and releases the holder otherwise. After handOver,
 *    Main must not touch or release the player.
 */
final class Learn {
    private Learn() { }

    static final String ENGINE_EXO =
            StartLogic.ENGINE_EXOPLAYER2;
    static final String ENGINE_BUILTIN = "Built-in";
    static final String ENGINE_IJK = StartLogic.ENGINE_IJK;

    private static final int DEAD_CAP = 500;

    // ---- key hygiene -------------------------------------------------
    static String san(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'
                    ? c : '_');
        }
        return sb.toString();
    }

    /** Injective key encoding: san() maps every punctuation
     *  char to '_', so "a:b", "a/b" and "a_b" shared learned
     *  state. enc() hex-escapes every non-alphanumeric char
     *  (underscore included), so distinct keys never collide.
     *  New per-item UA learning uses enc(); old san() keys are
     *  still read as fallback where they existed. */
    static String enc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')) sb.append(c);
            else sb.append('_').append(
                    String.format("%04x", (int) c));
        }
        return sb.toString();
    }

    /** Host key for UA/no-Range learning: host + explicit
     *  non-default port ("h.example:8080"). The same host
     *  on :8080 and :80 can be two different panels (UA
     *  block / Range behaviour differs); bare-host keys
     *  merged their proof. Default ports (http 80, https
     *  443) are dropped so explicit/implicit spellings of
     *  one address share a key. Readers fall back to the
     *  old bare-host key (migration). Also shown in Info
     *  and used as the no-account buffer key. */
    static String hostOf(String url) {
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            String h = u.getHost();
            if (h == null) return "";
            h = h.toLowerCase(java.util.Locale.US);
            int port = u.getPort();
            String scheme = u.getScheme();
            boolean dflt = port < 0
                    || (port == 80 && "http".equalsIgnoreCase(scheme))
                    || (port == 443 && "https".equalsIgnoreCase(scheme));
            return dflt ? h : h + ":" + port;
        } catch (Exception e) {
            return "";
        }
    }

    // ---- engine ------------------------------------------------------
    static boolean isEngine(String e) {
        // Stored Exo / IJK variants are NOT engines:
        // Exo needs drop, variants read as one IJK
        // only through StartLogic.normalizeEngine.
        return ENGINE_EXO.equals(e)
                || ENGINE_BUILTIN.equals(e)
                || ENGINE_IJK.equals(e);
    }
    private static String workedSuffix(String engine) {
        if (ENGINE_EXO.equals(engine)) return "exo";
        if (ENGINE_IJK.equals(engine)) return "ijk";
        return "bi";
    }

    /** Player-test cfg from settings (StartLogic contract):
     *  one reader for fullscreen, preview and this gate,
     *  so every surface tests the same material. */
    static String[] playerTestCfg(Store st) {
        if (st == null)
            return StartLogic.playerTestCfg(null, null, null,
                    null, null, null, null, null);
        return StartLogic.playerTestCfg(
                st.setting(StartLogic.PT_PRESET, "current"),
                st.setting(StartLogic.PT_ENGINE, "auto"),
                st.setting(StartLogic.PT_PLAYER, "auto"),
                st.setting(StartLogic.PT_VIDEO, "auto"),
                st.setting(StartLogic.PT_AUDIO, "auto"),
                st.setting(StartLogic.PT_FORMAT, "auto"),
                st.setting(StartLogic.PT_LADDER, "on"),
                st.setting(StartLogic.PT_LEARNING, "off"));
    }

    /** Learning writes allowed: always in Current (Auto
     *  matrix); in any Player test mode only when
     *  player_test_learning=on. Every remember/forget writer
     *  below gates on this, so a test run cannot poison
     *  form/UA/material/cushion/worked/quality/needs/
     *  tracks/aspect/no-Range/tunneling learning for the
     *  next normal open. Reads are unchanged (initial
     *  material still starts from proof, except the
     *  old-default presets, which ignore it at the call
     *  site). User-initiated resets (resetDead,
     *  clearTunnelingBroken from Settings) stay ungated:
     *  they are his explicit action, not learning. */
    static boolean learningAllowed(Store st) {
        return st != null && StartLogic
                .playerTestLearningAllowed(playerTestCfg(st));
    }

    // ---- proven engine need per item (row mark only) -------
    // "Exo"/"Built-in" = confirmed (see StartLogic);
    // "try:X" = other engine died engine-specifically, X not
    // yet proven. The mark never picks the engine: Ahmed's
    // per-type player pick still decides every start.
    // Confirmed-mark cache: needsEngine() runs on EVERY row bind
    // (metaFor), and san()+concat+prefs lookup per bind was
    // scroll cost for a value that changes only on the three
    // writers below, which keep this cache exact. Bounded:
    // cleared whole past the cap, re-derived from prefs.
    private static final java.util.Map<String, String>
            needsCache = new java.util.concurrent.ConcurrentHashMap<>();

    private static void cacheNeeds(String key, String confirmed) {
        synchronized (needsCache) {
            if (needsCache.size() > 4096) needsCache.clear();
            needsCache.put(key, confirmed);
        }
    }

    static String needsEngine(Store st, String key) {
        if (key == null || key.isEmpty()) return "";
        String hit = needsCache.get(key);
        if (hit != null) return hit;
        String v = st.setting("learn_needs_" + san(key), "");
        String confirmed = isEngine(v) ? v : "";
        // Derived value only: a writer that landed while prefs
        // were read must win, never be overwritten by the stale
        // read (and the cap-clear must not wipe its entry).
        synchronized (needsCache) {
            String now = needsCache.get(key);
            if (now != null) return now;
            if (needsCache.size() > 4096) needsCache.clear();
            needsCache.put(key, confirmed);
        }
        return confirmed;
    }

    static void rememberNeedsEngine(Store st, String key,
            String engine) {
        if (!learningAllowed(st)) return;
        if (key != null && !key.isEmpty() && isEngine(engine)) {
            st.setSetting("learn_needs_" + san(key), engine);
            cacheNeeds(key, engine);
        }
    }

    /** Dead on one engine: candidate only, never a row mark
     *  until the other engine plays this item healthy. A
     *  confirmed mark is never downgraded to a candidate. */
    static void rememberNeedsCandidate(Store st, String key,
            String engine) {
        if (!learningAllowed(st)) return;
        if (key == null || key.isEmpty() || !isEngine(engine))
            return;
        if (isEngine(st.setting("learn_needs_" + san(key), "")))
            return;
        st.setSetting("learn_needs_" + san(key), "try:" + engine);
    }

    static void confirmNeedsOnHealthy(Store st, String key,
            String engine) {
        if (!learningAllowed(st)) return;
        if (key == null || key.isEmpty() || !isEngine(engine))
            return;
        String cur = st.setting("learn_needs_" + san(key), "");
        String next = StartLogic.needsAfterHealthy(cur, engine);
        if (!next.equals(cur))
            st.setSetting("learn_needs_" + san(key), next);
        cacheNeeds(key, isEngine(next) ? next : "");
    }

    // ---- measured quality per item (row pill only) -------
    // Real video size seen while THIS item played (preview
    // or fullscreen, either engine). Never probed in bulk:
    // accounts often allow one connection, probing the list
    // would kick the playing stream and take forever. An
    // item never played shows no quality pill. Every play
    // overwrites, so a provider changing the stream is
    // followed. Same bind cache contract as needsEngine.
    private static final java.util.Map<String, String>
            qualityCache = new java.util.concurrent.ConcurrentHashMap<>();

    static String measuredQuality(Store st, String key) {
        if (key == null || key.isEmpty()) return "";
        String hit = qualityCache.get(key);
        if (hit != null) return hit;
        String v = st.setting("learn_quality_" + san(key), "");
        String tag = ScrollLogic.isRealQualityTag(v) ? v : "";
        synchronized (qualityCache) {
            String now = qualityCache.get(key);
            if (now != null) return now;
            if (qualityCache.size() > 4096) qualityCache.clear();
            qualityCache.put(key, tag);
        }
        return tag;
    }

    /** Record measured size; true when the pill changed.
     *  Episode keys also mark their linked series row,
     *  the surface that carries the pill. */
    static boolean rememberMeasuredQuality(Store st,
            String key, int w, int h) {
        if (!learningAllowed(st)) return false;
        String tag = ScrollLogic.realQualityTag(w, h);
        if (key == null || key.isEmpty() || tag.isEmpty())
            return false;
        boolean changed = rememberQualityTag(st, key, tag);
        String series = st.seriesKeyForEpisode(key);
        if (!series.isEmpty())
            changed |= rememberQualityTag(st, series, tag);
        return changed;
    }

    private static boolean rememberQualityTag(Store st,
            String key, String tag) {
        if (tag.equals(measuredQuality(st, key))) return false;
        st.setSetting("learn_quality_" + san(key), tag);
        synchronized (qualityCache) {
            if (qualityCache.size() > 4096) qualityCache.clear();
            qualityCache.put(key, tag);
        }
        return true;
    }

    // ---- URL form + User-Agent --------------------------------------
    /** Winning form for an item as an index into the CURRENT
     *  list type's order; -1 when unknown. Stored as the
     *  extension token ("ext:.ts", "ext:" = bare/original):
     *  a raw index changes meaning when Ahmed changes List
     *  type. Legacy numeric values (pre-token, <=v0.9.97) are
     *  IGNORED, never reinterpreted: old VOD 0 meant original
     *  container and 1 meant .m3u8, old live 0/1/2 meant
     *  preferred/alt/bare -- reading them as indices into the
     *  new order started proven-original movies on forced
     *  .ts and proven-HLS items on the wrong form after
     *  upgrade. Unknown (-1) starts on the default order and
     *  the next proven play rewrites a token. */
    static int learnedFmt(Store st, String key, String format,
            boolean live) {
        return learnedFmt(st, key, format, live, "");
    }

    /** Learned form in the server-filtered order: a form
     *  this server does not allow (learned .mpeg, panel
     *  says ts/m3u8) reads back -1 and the start form is
     *  the first allowed one, never the invented form. */
    static int learnedFmt(Store st, String key, String format,
            boolean live, String allowed) {
        String v = st.setting("learn_fmt_" + san(key), "");
        if (v.startsWith("ext:"))
            return StartLogic.fmtForExt(format, v.substring(4), live,
                    allowed);
        return -1;
    }

    static void rememberFmt(Store st, String key, String format,
            int fmtIdx, boolean live) {
        rememberFmt(st, key, format, fmtIdx, live, "");
    }

    static void rememberFmt(Store st, String key, String format,
            int fmtIdx, boolean live, String allowed) {
        if (!learningAllowed(st)) return;
        st.setSetting("learn_fmt_" + san(key),
                "ext:" + StartLogic.formExt(format, fmtIdx, live,
                        allowed));
    }

    // ---- server-address format memory -------------------------
    /** Byte format this server ADDRESS actually served
     *  last time (sniffed from the playing response on
     *  Exo), as an extension token; "" unknown. Auto
     *  starts from it so zapping pays no check; a failure
     *  re-sniffs the new response and overwrites it, so a
     *  panel that changes what it serves is followed,
     *  never insisted on. A successful play alone is NOT
     *  byte evidence (see rememberSuccessFmt). */
    static String serverFmtExt(Store st, String acctId,
            String url) {
        return readServerExt(st, "learn_serverfmt_", acctId, url);
    }

    /** Form-memory read: account+host key first, old
     *  account+scheme/host/port key as migration fallback
     *  (proof learned before the key change still counts;
     *  the next write lands on the new key). */
    private static String readServerExt(Store st, String prefix,
            String acctId, String url) {
        String key = StartLogic.serverHostKey(acctId, url);
        if (key.isEmpty()) return "";
        String v = st.setting(prefix + san(key), "");
        if (!v.startsWith("ext:")) {
            String old = StartLogic.serverAddressKey(acctId, url);
            if (!old.isEmpty() && !old.equals(key))
                v = st.setting(prefix + san(old), "");
        }
        return v.startsWith("ext:") ? v.substring(4) : "";
    }

    private static void writeServerExt(Store st, String prefix,
            String acctId, String url, String ext) {
        if (!learningAllowed(st)) return;
        String key = StartLogic.serverHostKey(acctId, url);
        if (key.isEmpty() || ext == null) return;
        st.setSetting(prefix + san(key), "ext:" + ext);
    }

    /** Sniffed bytes only: the one writer allowed to
     *  overwrite server byte-format memory. */
    static void rememberServerByteFmt(Store st, String acctId,
            String url, String ext) {
        if (ext == null || ext.isEmpty()) return;
        writeServerExt(st, "learn_serverfmt_", acctId, url, ext);
    }

    /** Legacy name, same byte-only contract as
     *  rememberServerByteFmt. Success paths must use
     *  rememberSuccessFmt, never this directly. */
    /** Server WINNING form (2026-12-27): the address form
     *  that really rendered on this server, written by
     *  either engine. Separate from byte-format memory
     *  above: Built-in cannot sniff, so it never writes
     *  byte truth, but its winning address form is still
     *  the best first try for the next never-played
     *  channel on the same panel (TS-first on an
     *  HLS-only panel burned a full failed attempt per
     *  channel). Read only when byte memory is empty;
     *  item memory still wins; a later rendered success
     *  on the other form overwrites it. */
    static String serverWinExt(Store st, String acctId,
            String url) {
        return readServerExt(st, "learn_serverwin_", acctId, url);
    }

    static void rememberServerWin(Store st, String acctId,
            String url, String ext) {
        if (!".ts".equals(ext) && !".m3u8".equals(ext)
                && !".mpeg".equals(ext)) return;
        writeServerExt(st, "learn_serverwin_", acctId, url, ext);
    }

    /** Byte memory first, winning form as fallback. */
    static String serverStartExt(Store st, String acctId,
            String url) {
        String b = serverFmtExt(st, acctId, url);
        return b.isEmpty() ? serverWinExt(st, acctId, url) : b;
    }

    static void rememberServerFmt(Store st, String acctId,
            String url, String ext) {
        rememberServerByteFmt(st, acctId, url, ext);
    }

    /** A form really rendered: learn the ITEM always.
     *  Learn the server address only under
     *  StartLogic.learnServerFmtOnSuccess: Built-in
     *  success is item-only (it cannot sniff, and TS
     *  bytes on a .m3u8 address generalised to the whole
     *  server poisoned Auto); Exo success fills an
     *  empty server memory but never overwrites a
     *  different sniffed byte format. Callers replace
     *  their rememberFmt + rememberServerFmt pair with
     *  this one call, passing the playing engine. */
    static void rememberSuccessFmt(Store st, String itemKey,
            String acctId, String url, String format,
            int fmtIdx, boolean live, String allowed,
            String engine) {
        if (!learningAllowed(st)) return;
        // Direct link as given: learn ITS format, never
        // the form slot (direct .mpd learned as TS, then
        // Info/next start reported the wrong format).
        String actual = StartLogic.actualFormExt(url, format,
                fmtIdx, live, allowed);
        boolean direct = StartLogic.directUnrewritten(url, format,
                fmtIdx, live, allowed);
        if (direct)
            st.setSetting("learn_fmt_" + san(itemKey),
                    "ext:" + actual);
        else rememberFmt(st, itemKey, format, fmtIdx, live,
                allowed);
        if (!live) return; // VOD container is per-file
        // Server-address memory only for a real live form:
        // a direct .mp4 success must not teach the whole
        // server address "mp4".
        boolean liveForm = ".ts".equals(actual)
                || ".m3u8".equals(actual)
                || ".mpeg".equals(actual)
                || ".mpd".equals(actual)
                || ".ism".equals(actual) || actual.isEmpty();
        if (liveForm && StartLogic.learnServerFmtOnSuccess(
                engine, serverFmtExt(st, acctId, url), actual))
            rememberServerByteFmt(st, acctId, url, actual);
        // Winning address form, both engines (rendered
        // success only: callers gate on first frame /
        // green verdict). Never byte truth. Catch-up
        // (timeshift archive is always .ts) and direct
        // unrewritten links prove nothing about the
        // panel's live form: learning them taught the
        // whole server ".ts" from one archive/direct play.
        if (liveForm && !direct
                && !StartLogic.isTimeshiftUrl(url))
            rememberServerWin(st, acctId, url, actual);
    }

    /** Start form + source in one place, preview and
     *  fullscreen identical. Manual list type overrides
     *  all memory; Auto: item, server-address bytes,
     *  server formats, address, setting (StartLogic). */
    static int initialFmt(Store st, String itemKey,
            String acctId, String url, String format,
            boolean live, String allowed) {
        return StartLogic.initialFmt(format, url, live, allowed,
                learnedFmt(st, itemKey, format, live, allowed),
                serverStartExt(st, acctId, url));
    }

    /** Start form + source with ONE learned/server prefs
     *  read each: callers used to call initialFmt then
     *  initialFmtSource, re-reading both memories (and
     *  re-deriving the form order) on every preview/zap. */
    static int initialFmtAndSource(Store st, String itemKey,
            String acctId, String url, String format,
            boolean live, String allowed, String[] sourceOut) {
        int learned = learnedFmt(st, itemKey, format, live, allowed);
        String serverExt = serverStartExt(st, acctId, url);
        if (sourceOut != null && sourceOut.length > 0)
            sourceOut[0] = StartLogic.initialFmtSource(format, url,
                    live, allowed, learned, serverExt);
        return StartLogic.initialFmt(format, url, live, allowed,
                learned, serverExt);
    }

    static String initialFmtSource(Store st, String itemKey,
            String acctId, String url, String format,
            boolean live, String allowed) {
        return StartLogic.initialFmtSource(format, url, live,
                allowed,
                learnedFmt(st, itemKey, format, live, allowed),
                serverStartExt(st, acctId, url));
    }

    /** Winning UA index for a host[:port]; -1 when
     *  unknown. Falls back to the old bare-host key
     *  (migration: proof from before host+port keys). */
    /** Winning UA for one item first, host as fallback.
     *  U test 2026-12-30: UA whitelist is per CHANNEL on
     *  one host (one channel Smarters-only, the next
     *  Mozilla-only, 401 otherwise); host-only learning
     *  overwrote itself and the next open started on the
     *  wrong name, burning exactly-3 retries. */
    static int learnedUa(Store st, String itemKey, String host) {
        if (itemKey != null && itemKey.length() > 0) {
            int v = parseUa(st.setting(
                    "learn_ua_item_" + enc(itemKey), "-1"));
            if (v >= 0) return v;
        }
        return learnedUa(st, host);
    }

    static int learnedUa(Store st, String host) {
        int v = parseUa(st.setting(
                "learn_ua_host_" + san(host), "-1"));
        if (v >= 0) return v;
        String bare = StartLogic.bareHost(host);
        if (!bare.isEmpty() && !bare.equals(host))
            return parseUa(st.setting(
                    "learn_ua_host_" + san(bare), "-1"));
        return -1;
    }

    private static int parseUa(String v) {
        try { return Integer.parseInt(v); }
        catch (Exception e) { return -1; }
    }

    static void rememberUa(Store st, String host, int uaIdx) {
        if (!learningAllowed(st)) return;
        if (host != null && host.length() > 0)
            st.setSetting("learn_ua_host_" + san(host), Integer.toString(uaIdx));
    }

    /** Proven (rendered-frame / radio-healthy) UA: remember
     *  per item, and per host as the fallback seed for
     *  never-played items on that host. Item always wins
     *  on read, so host overwrite cannot hurt a proven
     *  channel. */
    static void rememberUa(Store st, String itemKey,
            String host, int uaIdx) {
        if (!learningAllowed(st)) return;
        if (itemKey != null && itemKey.length() > 0)
            st.setSetting("learn_ua_item_" + enc(itemKey),
                    Integer.toString(uaIdx));
        rememberUa(st, host, uaIdx);
    }

    // ---- worked before per item (retry-forever) ----------
    /** This item actually played here once: valid frame
     *  (or genuine audio) plus sustained healthy proof,
     *  persisted by rememberWorked at that proof only.
     *  A live channel with it retries forever while
     *  selected; one without stops after five tries.
     *  Migration: only pre-flag learning that was itself
     *  written after sustained healthy proof counts
     *  (hang material, software video decoder, both
     *  healthy-gated). Per-item UA/form (first frame),
     *  measured quality (size only) and needs-engine
     *  (candidate/dead) were false positives: a channel
     *  that only ever showed size/green or died on the
     *  other engine retried forever. */
    static boolean workedBefore(Store st, String key) {
        if (key == null || key.isEmpty()) return false;
        if ("1".equals(st.setting(
                "learn_worked_" + enc(key), ""))) return true;
        return StartLogic.workedMigrationProof(
                !st.setting("learn_mat_" + enc(key), "")
                        .isEmpty(),
                "1".equals(st.setting(
                        "learn_videosw_" + san(key), "")));
    }

    static void rememberWorked(Store st, String key) {
        if (!learningAllowed(st)) return;
        if (key != null && !key.isEmpty()
                && !"1".equals(st.setting(
                        "learn_worked_" + enc(key), "")))
            st.setSetting("learn_worked_" + enc(key), "1");
    }

    /** Sustained healthy proof ON THIS ENGINE (same
     *  gated sites as rememberWorked): dead on the other
     *  engine then always offers the one-tap switch to
     *  the proven engine. Row/engine choice untouched:
     *  never a pre-pick, never an auto-switch. */
    static void rememberWorkedEngine(Store st, String key,
            String engine) {
        if (!learningAllowed(st)) return;
        if (key == null || key.isEmpty()
                || !isEngine(engine)) return;
        String k = "learn_worked_" + enc(key) + "_"
                + workedSuffix(engine);
        if (!"1".equals(st.setting(k, "")))
            st.setSetting(k, "1");
    }

    static boolean workedOnEngine(Store st, String key,
            String engine) {
        if (key == null || key.isEmpty()
                || !isEngine(engine)) return false;
        return "1".equals(st.setting("learn_worked_"
                + enc(key) + "_"
                + workedSuffix(engine),
                ""));
    }

    /** Other engine proven for this item: confirmed
     *  needs mark wins, else worked-on proof; "" none. */
    static String provenOtherEngine(Store st, String key,
            String engine) {
        String cur = StartLogic.normalizeEngine(engine);
        String needs = needsEngine(st, key);
        if (!needs.isEmpty() && !needs.equals(cur))
            return needs;
        for (String other : new String[]{ENGINE_EXO,
                ENGINE_BUILTIN, ENGINE_IJK})
            if (!other.equals(cur)
                    && workedOnEngine(st, key, other))
                return other;
        return "";
    }

    // ---- audio decoder mode per mime --------------------------------
    /** "SW" (FFmpeg) or "HW" (platform MediaCodec); "" when unknown. */


    // ---- software video decoder per item ----------------------------
    /** This exact file/channel proved its hardware video decoder
     *  fails (decoder error / black screen): start it on the
     *  software video decoder. Per file only, never global: other
     *  files still try fast hardware first. */
    static boolean learnedVideoSw(Store st, String key) {
        return key != null && key.length() > 0
                && "1".equals(st.setting(
                        "learn_videosw_" + san(key), ""));
    }

    static void rememberVideoSw(Store st, String key) {
        if (!learningAllowed(st)) return;
        if (key != null && key.length() > 0)
            st.setSetting("learn_videosw_" + san(key), "1");
    }

    /** Software decoder proved it cannot keep up on this
     *  item (dropped-frame burst): unlearn it, or every
     *  open starts on the dropping decoder forever and
     *  hardware is never retried (photo 2026-12-30). */
    // ---- learned hang material (four changes) ----------
    // Dropped / frozen SW / renderer hang -> safe player;
    // hanging MP3 -> FFmpeg audio. Learned only after
    // healthy advancing, per item, so next open starts
    // on the proven material instead of re-hanging.
    // SW video itself is learn_videosw_ above.
    static boolean learnedSafe(Store st, String key) {
        return key != null && key.length() > 0
                && st.setting("learn_mat_" + enc(key), "")
                        .contains("safe");
    }

    static boolean learnedFfmpeg(Store st, String key) {
        return key != null && key.length() > 0
                && st.setting("learn_mat_" + enc(key), "")
                        .contains("ffmpeg");
    }

    /** Healthy material is authoritative, not additive:
     *  a channel proven healthy on platform audio /
     *  full player must unlearn FFmpeg / safe, or the
     *  stale token starts every later open on the mode
     *  that now hangs (photo 2026-12-30 23:38). Callers
     *  pass ffmpeg only with a known MPEG mime; an
     *  unknown mime keeps the old ffmpeg token. */
    static void rememberMaterial(Store st, String key,
            boolean safe, boolean ffmpeg,
            boolean audioKnown) {
        if (!learningAllowed(st)) return;
        if (key == null || key.length() == 0) return;
        String old = st.setting(
                "learn_mat_" + enc(key), "");
        boolean keepFfmpeg = audioKnown ? ffmpeg
                : old.contains("ffmpeg");
        st.setSetting("learn_mat_" + enc(key),
                (safe ? "safe " : "")
                        + (keepFfmpeg ? "ffmpeg" : ""));
    }


    static void forgetVideoSw(Store st, String key) {
        if (!learningAllowed(st)) return;
        if (key != null && key.length() > 0)
            st.setSetting("learn_videosw_" + san(key), "");
    }

    // ---- tunneling broken on THIS box -------------------------------
    /** AudioTrack init failed while tunneling was allowed and
     *  passthrough off: this box's tunneled AudioTrack (HW AV
     *  sync) is rejected, whatever the decoder advertises.
     *  Per-item tunnelingOff repeated the same retry 1/3 on
     *  every movie (Ahmed screenshot 2026-12-16); learned
     *  device-wide, next items start untunneled. Settings
     *  toggle clears it (tap to retry tunneling). */
    static boolean tunnelingBroken(Store st) {
        return "1".equals(st.setting("learn_tunneling_broken", ""));
    }

    /** ONE tunneling setting for fullscreen, preview and
     *  Settings: opt-in (default off, StartLogic), and off
     *  on a box that already rejected a tunneled AudioTrack.
     *  Duplicate copies with different defaults are how a
     *  surface keeps tunneling after another learned it
     *  broken. */
    static boolean tunnelingSetting(Store st) {
        return st.playerSettingBool("Built-in", "tunneling",
                StartLogic.TUNNELING_DEFAULT)
                && !tunnelingBroken(st);
    }

    static void rememberTunnelingBroken(Store st) {
        if (!learningAllowed(st)) return;
        st.setSetting("learn_tunneling_broken", "1");
    }

    static void clearTunnelingBroken(Store st) {
        st.setSetting("learn_tunneling_broken", "");
    }

    // ---- no-Range safe mode per host --------------------------------
    static boolean noRange(Store st, String host) {
        if (host == null || host.length() == 0) return false;
        if ("1".equals(st.setting(
                "learn_norange_" + san(host), ""))) return true;
        // Migration fallback: old bare-host key.
        String bare = StartLogic.bareHost(host);
        return !bare.isEmpty() && !bare.equals(host)
                && "1".equals(st.setting(
                        "learn_norange_" + san(bare), ""));
    }

    static void rememberNoRange(Store st, String host) {
        if (!learningAllowed(st)) return;
        if (host != null && host.length() > 0)
            st.setSetting("learn_norange_" + san(host), "1");
    }

    /** Host proved seekable (cues read / seek landed): a
     *  stale no-Range mark from the old broad error match
     *  must not keep every VOD on that host unseekable. */
    static void clearNoRange(Store st, String host) {
        if (!learningAllowed(st)) return;
        if (host == null || host.length() == 0) return;
        st.setSetting("learn_norange_" + san(host), "");
        // Clear the migration-fallback key too, or the
        // stale bare-host mark would resurrect on read.
        String bare = StartLogic.bareHost(host);
        if (!bare.isEmpty() && !bare.equals(host))
            st.setSetting("learn_norange_" + san(bare), "");
    }

    // ---- buffer cushion: Auto learned, or manual size ---------------
    /** Manual buffer size ms from the player top bar; 0 = Auto. */
    static int manualBufferMs(Store st) {
        return StartLogic.bufferSettingMs(
                st.playerSetting("Built-in", "buffer_cushion_ms", ""));
    }

    /**
     * Learned cushion ms for this channel, else its account, else the
     * legacy Small/Auto/Large level as a one-time seed. Auto manages
     * this itself (grow on stall/rebuffer, shrink on clean playback);
     * a manual size from the top bar wins exactly everywhere
     * (fullscreen + preview, same player).
     */
    static int learnedCushionMs(Store st, String key, String acct) {
        int manual = manualBufferMs(st);
        if (manual > 0) return manual;
        int channel = StartLogic.parseCushionMs(
                st.setting("learn_cushion_" + san(key), ""));
        int account = StartLogic.parseCushionMs(
                st.setting("learn_cushion_acct_" + san(acct), ""));
        return StartLogic.initialCushionMs(channel, account,
                learnedBuffer(st, acct));
    }

    /** Auto cushion ignoring any manual size (picking Auto again). */
    static int autoCushionMs(Store st, String key, String acct) {
        int channel = StartLogic.parseCushionMs(
                st.setting("learn_cushion_" + san(key), ""));
        int account = StartLogic.parseCushionMs(
                st.setting("learn_cushion_acct_" + san(acct), ""));
        return StartLogic.initialCushionMs(channel, account,
                learnedBuffer(st, acct));
    }

    /** Remember cushion for the exact channel; account value is an EMA
     *  so other channels inherit a smoothed version. */
    static void rememberCushionMs(Store st, String key, String acct, int ms) {
        if (!learningAllowed(st)) return;
        int v = StartLogic.clampCushionMs(ms);
        if (key != null && key.length() > 0)
            st.setSetting("learn_cushion_" + san(key), Integer.toString(v));
        if (acct != null && acct.length() > 0) {
            int old = StartLogic.parseCushionMs(
                    st.setting("learn_cushion_acct_" + san(acct), ""));
            st.setSetting("learn_cushion_acct_" + san(acct),
                    Integer.toString(StartLogic.emaCushionMs(old, v)));
        }
    }

    /** Legacy level, kept only as the automatic cushion's seed. */
    static String learnedBuffer(Store st, String acct) {
        String b = st.setting("learn_buf_" + san(acct), "");
        return "Small".equals(b) || "Auto".equals(b) || "Large".equals(b) ? b : "";
    }

    // ---- track language + aspect per item ---------------------------
    /** "audioLang|textLang" ("off" = subtitles off); "" when unknown. */
    static String learnedTracks(Store st, String key) {
        return st.setting("learn_track_" + san(key), "");
    }

    static void rememberTracks(Store st, String key, String audioLang, String textLang) {
        if (!learningAllowed(st)) return;
        st.setSetting("learn_track_" + san(key),
                (audioLang == null ? "" : audioLang) + "|"
                        + (textLang == null ? "" : textLang));
    }

    /** "Fill" / "Fit"; "" when unknown. */
    static String learnedAspect(Store st, String key) {
        String a = st.setting("learn_aspect_" + san(key), "");
        return "Fill".equals(a) || "Fit".equals(a) ? a : "";
    }

    static void rememberAspect(Store st, String key, boolean fill) {
        if (!learningAllowed(st)) return;
        st.setSetting("learn_aspect_" + san(key), fill ? "Fill" : "Fit");
    }

    // ---- dead channels ----------------------------------------------
    // Stored as one comma-separated setting (learn_dead), FIFO-capped.
    // Item keys are acctId:kind:id and never contain commas; any comma
    // in a foreign key is stripped before storage.
    private static String deadKey(String key) {
        return key == null ? "" : key.replace(",", "_");
    }

    // Parsed dead set, cached: isDead() runs on EVERY live row
    // bind. The only writers are markDead/clearDead/resetDead
    // below (backup import excludes learn_*; the update reset
    // runs in the first Store constructor, before any bind, in
    // a fresh process), and they invalidate this cache, so the
    // bind path needs no prefs read and no lock at all.
    private static volatile java.util.Set<String> deadSetCache;

    private static java.util.Set<String> deadSet(Store st) {
        java.util.Set<String> hit = deadSetCache;
        if (hit != null) return hit;
        synchronized (Learn.class) {
            if (deadSetCache != null) return deadSetCache;
            String raw = st.setting("learn_dead", "");
            java.util.Set<String> set = new java.util.HashSet<>();
            if (raw.length() > 0)
                for (String k : raw.split(","))
                    if (k.length() > 0) set.add(k);
            deadSetCache = set;
            return set;
        }
    }

    private static void invalidateDead() {
        // Same lock as the loader's publish: a loader that read
        // the old pref must not publish it after the writer's
        // invalidation and stick stale for the process.
        synchronized (Learn.class) { deadSetCache = null; }
    }

    static List<String> deadKeys(Store st) {
        return new ArrayList<>(deadSet(st));
    }

    static boolean isDead(Store st, String key) {
        // Dead detection disabled (Ahmed 2026-12-30):
        // no dead marks, existing marks ignored.
        return false;
    }

    static int deadCount(Store st) { return deadKeys(st).size(); }

    static void markDead(Store st, String key) {
        if (!learningAllowed(st)) return;
        if (true) return; // dead detection disabled
        String k = deadKey(key);
        if (k.length() == 0) return;
        List<String> list = new ArrayList<>();
        String raw = st.setting("learn_dead", "");
        if (raw.length() > 0)
            for (String x : raw.split(",")) if (x.length() > 0) list.add(x);
        list.remove(k);
        list.add(k);
        while (list.size() > DEAD_CAP) list.remove(0);
        st.setSetting("learn_dead", join(list));
        invalidateDead();
    }

    static void clearDead(Store st, String key) {
        if (!learningAllowed(st)) return;
        if (!isDead(st, key)) return;
        List<String> list = new ArrayList<>();
        String raw = st.setting("learn_dead", "");
        if (raw.length() > 0)
            for (String x : raw.split(",")) if (x.length() > 0) list.add(x);
        if (list.remove(deadKey(key))) {
            st.setSetting("learn_dead", join(list));
            invalidateDead();
        }
    }

    static void resetDead(Store st) {
        st.setSetting("learn_dead", "");
        invalidateDead();
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String k : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(k);
        }
        return sb.toString();
    }

    // ---- fullscreen playback gate for background work -----------
    // While fullscreen media plays, catalogue refresh stages
    // wait between stages instead of competing for bandwidth
    // (parallel multi-server downloads during playback were a
    // buffering cause). Cached lists already show; refresh
    // resumes on return. Never gates the player itself.
    private static volatile boolean playbackActive;
    private static volatile boolean previewActive;
    static void setPlaybackActive(boolean v) {
        playbackActive = v;
        // Stream owns the one panel connection now:
        // disconnect any catalogue/M3U/episodes
        // download already in flight instead of
        // parking its socket open beside the stream.
        if (v) Api.abortPanelDownloads();
    }
    static boolean playbackActive() { return playbackActive; }
    static void setPreviewActive(boolean v) {
        previewActive = v;
        if (v) Api.abortPanelDownloads();
    }
    static boolean previewActive() { return previewActive; }
    private static volatile String previewStopState =
            "none";
    static void setPreviewStopState(String s) {
        previewStopState = s == null ? "none" : s;
    }
    static String previewStopState() {
        return previewStopState;
    }
    /** Any stream (preview or fullscreen) owns the
     *  one panel connection: panel work gates before
     *  connecting and in-flight downloads abort. */

    // Stream-start yield deadline (StartLogic): catalogue
    // reads pause until this time so a starting Built-in /
    // Exo stream (preview or fullscreen, every attempt)
    // does not compete with multi-server catalogue
    // downloads for bandwidth during prepare + first frame.
    private static volatile long streamStartYieldUntilMs;
    static void markStreamPreparing() {
        streamStartYieldUntilMs = StartLogic
                .catalogueYieldDeadlineMs(
                        System.currentTimeMillis(), false);
        // Covers the schedule debounce and fullscreen
        // before onResume sets playbackActive.
        Api.abortPanelDownloads();
    }
    static void markStreamFirstFrame() {
        // Tail only: first frame at 3.8s ends the yield at
        // 6.8s, not at the 10s prepare cap; a late frame
        // still gets its 3s of quiet to build cushion.
        streamStartYieldUntilMs = StartLogic
                .catalogueYieldDeadlineMs(
                        System.currentTimeMillis(), true);
    }
    static long streamStartYieldUntilMs() {
        return streamStartYieldUntilMs;
    }
    /** Back fullscreen->list: keep catalogue/probes parked
     *  a short grace while the list + preview settle, so
     *  refresh does not wake in the Player-onPause ->
     *  Main-adopt gap (or beside a Movies list with no
     *  preview) and make the return feel heavy. */
    static void markReturnGrace() {
        streamStartYieldUntilMs = StartLogic
                .returnGraceDeadlineMs(
                        System.currentTimeMillis(),
                        streamStartYieldUntilMs);
    }
    /** Stream abandoned/dead: background work resumes now,
     *  not after the prepare cap. */
    static void clearStreamStartYield() {
        streamStartYieldUntilMs = 0;
    }

    /** Background-work yield: wait while catalogue work
     *  is paused for a stream (stream-start deadline or
     *  whole fullscreen watch, StartLogic.cataloguePaused)
     *  so silent checks / catalogue fetches do not compete
     *  with playback for bandwidth. capMs bounds the wait
     *  (<=0 = uncapped, catalogue downloads); abort, when
     *  non-null and true, ends the wait at once (a manual
     *  update check must never sit behind a movie).
     *  Background threads only. */
    static void awaitStreamYield(long capMs,
            java.util.function.BooleanSupplier abort)
            throws InterruptedException {
        long t0 = System.currentTimeMillis();
        while (StartLogic.panelPaused(
                System.currentTimeMillis(),
                streamStartYieldUntilMs, previewActive,
                playbackActive)) {
            if (abort != null && abort.getAsBoolean()) return;
            long waited = System.currentTimeMillis() - t0;
            if (capMs > 0 && waited >= capMs) return;
            long nap = 100;
            if (capMs > 0) nap = Math.min(nap, capMs - waited);
            Thread.sleep(Math.max(1, nap));
        }
    }

    /** Any stream owns the one panel connection now. */
    static boolean streamOwnsConnection() {
        return StartLogic.panelPaused(
                System.currentTimeMillis(),
                streamStartYieldUntilMs, previewActive,
                playbackActive);
    }

    /** Panel gate: wait until no preview/fullscreen/starting
     *  stream owns the connection before opening a panel
     *  request (auth probe, catalogue, speed test).
     *  capMs <=0 waits uncapped (background probes);
     *  abort ends the wait at once. Background threads only.
     *  Returns false when interrupted/aborted/capped out
     *  while still paused: caller must not open then. */
    static boolean awaitPanelGate(long capMs,
            java.util.function.BooleanSupplier abort)
            throws InterruptedException {
        long t0 = System.currentTimeMillis();
        while (streamOwnsConnection()) {
            if (abort != null && abort.getAsBoolean())
                return false;
            long waited = System.currentTimeMillis() - t0;
            if (capMs > 0 && waited >= capMs) return false;
            long nap = 100;
            if (capMs > 0) nap = Math.min(nap, capMs - waited);
            Thread.sleep(Math.max(1, nap));
        }
        return true;
    }

    // ---- preview carry-over holder ----------------------------------
    // Main hands a running preview player over; PlayerActivity adopts it
    // when the intent's carryKey matches. Exactly one holder at a time;
    // handing over a new player releases any previous un-adopted one.
    private static String carryEngine = "";
    private static android.media.MediaPlayer carryMp;
    private static EgyMayorEngine carryEgy; // same session preview/fullscreen
    private static boolean carryMpPrepared; // onPrepared fired
    // Built-in carry is actually preparing/playing, not a
    // reset/error/dead player left by preview retry backoff:
    // prepared=false alone cannot tell those apart, and
    // adopting a reset player as "preparing" waited for an
    // onPrepared that never fires until the start-timeout
    // error/retry message in fullscreen.
    private static boolean carryMpLive;
    // A frame already rendered on the carried player: init/
    // first-frame callbacks never refire for the adopter, so
    // without this a buffering-at-press carry read as
    // never-ready/never-rendered and the start-timeout /
    // black-screen watchers fired their error messages.
    private static boolean carryRendered;
    private static String carryKey = "";
    private static String carryUrl = "";
    private static boolean carryVideoSw; // carried player decoder mode
    private static boolean carrySwAudio = true; // carried audio mode
    private static boolean carryTunnelingOff; // tunneling failed this item
    private static boolean carryPassthroughOff; // passthrough sink failed
    private static boolean carryForceStereo; // stereo-track rescue won
    // Actual material of the carried player (Ahmed:
    // preview follows the fullscreen player, fullscreen
    // follows preview, no reconnect to re-decide). These
    // were declared but never set: adopt re-seeded
    // defaults/Apply, so the next retry/flip check ran
    // different material and reconnected. Set AFTER
    // handOverMp via setCarryMaterial.
    private static boolean carryPlatformExplicit;
    private static boolean carryTransformFlipDone;
    private static boolean carryTransformSilentFlipDone;
    private static int carryHoldVideoSw = -1;
    private static int carryHoldAudioFfmpeg = -1;
    private static int carryCushionMs;
    private static boolean carryAudioFlip;
    private static int carryAttempt;
    private static boolean carryFormBad;
    private static boolean carryManifestMalformed;
    private static boolean carryContainerBad;
    private static boolean carryUnsupportedFlipDone;
    private static boolean carryLagFlipDone;
    private static boolean carrySafeSameAudioDone;
    private static boolean carryEverRendered;
    private static String carryDetectedExt = "";
    private static String carryDetectedSource = "";
    private static int carrySwProbeHeld;
    // Decoder names of the carried player: analytics init events
    // fired on the OTHER side (preview/fullscreen) never refire
    // for the adopter, so without carrying the names the top
    // bar V/A lines vanish on every preview->fullscreen open
    // (Ahmed: flickering videos, no video decoder info).
    private static String carryVideoDecoder = "";
    private static String carryAudioDecoder = "";
    private static String carryAudioMime = "";
    // Zap timings of the carried stream {waiting, connect,
    // ready, picture, openAtNano}: ready/first-frame callbacks
    // fired on the other side never refire for the adopter, so
    // without carrying them Info showed Start \u2014 on every
    // preview-carried channel. openAtNano is process-wide
    // nanoTime, valid across the two activities. -1 unknown.
    private static long[] carryZap = { -1, -1, -1, -1, 0 };
    // Old-scene drift of the carried stream (wall minus
    // position advance): preview/fullscreen carry must
    // not forgive drift accumulated on the other side,
    // or press-fullscreen/Back kept the old scene.
    private static long carryDriftMs;
    // Hand-back player is dead/error/retry-pending: adopter
    // restarts it at once instead of adopting as preparing.
    private static boolean carryRestart;
    // True ready-once of the carried stream (STATE_READY /
    // Built-in prepared fired on the other side), kept
    // separate from carryRendered: a rendered-but-never-
    // ready hang must not adopt as ready-once, and a
    // ready-then-buffering stream must not adopt as
    // never-ready. Set AFTER handOver, like carryZap.
    private static boolean carryReadyOnce;
    // Next-step identity of the incident: UA index +
    // rotations, tried-form mask, Built-in combo slots.
    // Adopt/reset otherwise re-ran the form/UA steps the
    // other side already spent retries on.
    private static int carryUaIdx = -1;
    private static int carryUaRotations;
    private static int carryFmtTriedMask;
    private static int carryComboStart = -1;
    private static int carryComboAlt = -1;
    // Plain/safe identity of the carried player + whether
    // the safe step / audio flip was already spent on it:
    // adopter must label builtSafe truthfully (zap/fresh
    // rebuilds full) and never re-flip the audio decoder
    // back to the rejected mode. Set AFTER handOver.
    private static boolean carrySafePlayer;
    private static boolean carrySafeDone;
    private static boolean carryAudioFlipDone;
    private static boolean carryMpegFlipDone;
    // Frozen-picture form escape already spent on the
    // carried stream: other side must not spend it again
    // inside the same 3-retry budget. Set AFTER handOver.
    private static boolean carryFrozenFormDone;
    private static int carryBuiltinFrozenStep;
    // Form that rendered a picture this incident
    // (pin transport): material retries on the other
    // surface keep it. -1 = nothing rendered yet.
    // Set AFTER handOver/handOverMp.
    private static int carryPinnedFmt = -1;
    // Dropped-frame evidence of the carried attempt
    // (eligible total, info total, significant-drop age,
    // ladder spent/pending, SW-drop suspect, attempt age,
    // rolling-window snapshot) plus bundled-audio-flip
    // flip-back state: carry wiped all of it, so a
    // dropping SW decoder earned a fresh healthy/learn
    // verdict and a second dropped ladder on the other
    // surface (audit 2026-12-30). Ages, not wall stamps:
    // the adopter re-seeds at its own clock. Set AFTER
    // handOver/handOverMp, like carryZap.
    private static long carryDropEvidence;
    private static long carryDropInfoTotal;
    private static long carryDropBurstAgeMs = -1;
    private static boolean carryDropLadderDone;
    private static boolean carryDropPending;
    private static boolean carrySwDropSuspect;
    private static long carryDropAttemptAgeMs;
    private static long[] carryDropWindow;
    private static boolean carryBundledAudioFlip;
    private static boolean carryAudioFlipBackDone;
    // Identity of the live item fullscreen finished on,
    // even when no player could hand back (external/dead
    // instance gone): preview restarts THAT channel,
    // never the pre-fullscreen one.
    private static String returnKey = "";
    static synchronized void setReturnKey(String k) {
        returnKey = k == null ? "" : k;
    }
    static synchronized String takeReturnKey() {
        String k = returnKey; returnKey = ""; return k;
    }
    private static boolean suppressPreviewReturn;
    static synchronized void setSuppressPreviewReturn() {
        suppressPreviewReturn = true; returnKey = "";
    }
    static synchronized boolean takeSuppressPreviewReturn() {
        boolean v = suppressPreviewReturn;
        suppressPreviewReturn = false; return v;
    }

    /** One reset for every carry meta field. handOver and
     *  handOverMp call it so drift/zap can never leak from
     *  the previous stream when a caller forgets the
     *  set-after-handOver setters; adopt/adoptMp/release
     *  call it plus identity clearing. Callers that carry
     *  fresh values set them AFTER handOver, as before. */
    private static void resetCarryMetaLocked() {
        carryZap = new long[] { -1, -1, -1, -1, 0 };
        carryDriftMs = 0;
        carryRestart = false;
        carryReadyOnce = false;
        carryUaIdx = -1; carryUaRotations = 0;
        carryFmtTriedMask = 0;
        carryComboStart = carryComboAlt = -1;
        carryRetries = 0; carryDead = false; carryWorked = false;
        carryRetryRemainingMs = 0; carryFatal = false;
        carrySafePlayer = false; carrySafeDone = false;
        carryAudioFlipDone = false;
        carryMpegFlipDone = false;
        carryVideoSw = false; carrySwAudio = true;
        carryTunnelingOff = false;
        carryPassthroughOff = false;
        carryForceStereo = false;
        carryPlatformExplicit = false;
        carryTransformFlipDone = false;
        carryTransformSilentFlipDone = false;
        carryHoldVideoSw = -1;
        carryHoldAudioFfmpeg = -1;
        carryCushionMs = 0;
        carryAudioFlip = false;
        carryAttempt = 0;
        carryFormBad = false;
        carryManifestMalformed = false;
        carryContainerBad = false;
        carryUnsupportedFlipDone = false;
        carryLagFlipDone = false;
        carrySafeSameAudioDone = false;
        carryEverRendered = false;
        carryDetectedExt = "";
        carryDetectedSource = "";
        carrySwProbeHeld = 0;
        carryVideoDecoder = "";
        carryAudioDecoder = "";
        carryAudioMime = "";
        carryFrozenFormDone = false;
        carryBuiltinFrozenStep = 0;
        carryPinnedFmt = -1;
        clearCarryDropLocked();
    }


    static synchronized String carryEngine() {
        return carryEngine;
    }

    /** Decoder names of the carried player (call before adopt). */
    static synchronized String carryVideoDecoder() {
        return carryVideoDecoder;
    }
    static synchronized String carryAudioDecoder() {
        return carryAudioDecoder;
    }
    static synchronized String carryAudioMime() {
        return carryAudioMime;
    }

    /** Decoder modes of the carried player (call before adopt). */
    static synchronized boolean carryVideoSw() { return carryVideoSw; }
    static synchronized boolean carrySwAudio() { return carrySwAudio; }
    static synchronized boolean carryTunnelingOff() {
        return carryTunnelingOff;
    }
    static synchronized boolean carryPassthroughOff() {
        return carryPassthroughOff;
    }
    static synchronized boolean carryForceStereo() {
        return carryForceStereo;
    }

    static synchronized boolean hasCarry(String key) {
        return carryMp != null
                && key != null && key.equals(carryKey);
    }

    /** Built-in preview player hand-over: same one-player /
     *  one-connection rule as the Exo carry. */
    static synchronized void handOverMp(
            android.media.MediaPlayer player, String key, String url,
            boolean prepared, boolean live, boolean rendered) {
        if (carryMp != player || carryEgy != null) releaseCarryLocked();
        carryMp = player;
        carryMpPrepared = prepared;
        carryMpLive = live;
        carryRendered = rendered;
        resetCarryMetaLocked();
        carryKey = key == null ? "" : key;
        carryUrl = url == null ? "" : url;
    }

    /** Carried Built-in player is preparing/playing (read
     *  before adoptMp clears the holder); false = reset/
     *  error/dead, adopter must restart it at once. */
    static synchronized boolean carryMpLive() {
        return carryMpLive;
    }

    /** Frame already rendered on the carried player (read
     *  before adopt/adoptMp clears the holder). */
    static synchronized boolean carryRendered() {
        return carryRendered;
    }

    /** Zap timings of the carried stream (read before
     *  adopt/adoptMp clears the holder). */
    static synchronized long[] carryZap() {
        return carryZap.clone();
    }

    /** Set AFTER handOver/handOverMp: handing over a
     *  different player releases (and clears) the old
     *  holder first, which would wipe timings set before. */
    static synchronized long carryDrift() {
        return carryDriftMs;
    }

    /** Set AFTER handOver/handOverMp, like setCarryZap. */
    static synchronized void setCarryDrift(long driftMs) {
        carryDriftMs = Math.max(0, driftMs);
    }

    private static int carryRetries;
    private static boolean carryDead;
    private static boolean carryWorked;
    // Remaining counted-retry backoff at hand-back: Back
    // during backoff restarted preview at once, throwing
    // away the exact wait. Set AFTER handOver.
    private static long carryRetryRemainingMs;
    // Fatal identical-build stop carried with the dead
    // state, so preview stays stopped (switch line)
    // instead of resurrecting as a forever retry.
    private static boolean carryFatal;
    static synchronized void setCarryRestart(boolean r) {
        carryRestart = r;
    }
    static synchronized void setCarryRetryState(
            int retries, boolean dead, boolean worked) {
        carryRetries = retries; carryDead = dead;
        carryWorked = worked;
    }
    static synchronized boolean carryWorked() {
        return carryWorked;
    }
    static synchronized int carryRetries() {
        return carryRetries;
    }
    static synchronized boolean carryDead() {
        return carryDead;
    }
    static synchronized void setCarryRetryRemainingMs(
            long ms) {
        carryRetryRemainingMs = Math.max(0, ms);
    }
    static synchronized long carryRetryRemainingMs() {
        return carryRetryRemainingMs;
    }
    static synchronized void setCarryFatal(boolean f) {
        carryFatal = f;
    }
    static synchronized boolean carryFatal() {
        return carryFatal;
    }
    static synchronized boolean carryRestart() {
        return carryRestart;
    }
    /** Set AFTER handOver/handOverMp, like setCarryZap. */
    static synchronized void setCarryReadyOnce(boolean r) {
        carryReadyOnce = r;
    }
    static synchronized boolean carryReadyOnce() {
        return carryReadyOnce;
    }
    static synchronized void setCarryUa(int idx,
            int rotations) {
        carryUaIdx = idx; carryUaRotations = rotations;
    }
    static synchronized int carryUaIdx() { return carryUaIdx; }
    static synchronized int carryUaRotations() {
        return carryUaRotations;
    }
    static synchronized void setCarryFmtState(int triedMask,
            int comboStart, int comboAlt) {
        carryFmtTriedMask = triedMask;
        carryComboStart = comboStart;
        carryComboAlt = comboAlt;
    }
    static synchronized int carryFmtTriedMask() {
        return carryFmtTriedMask;
    }
    static synchronized int carryComboStart() {
        return carryComboStart;
    }
    static synchronized int carryComboAlt() {
        return carryComboAlt;
    }
    /** Set AFTER handOver, like setCarryZap. */
    static synchronized void setCarrySafe(boolean safe,
            boolean safeDone, boolean audioFlipDone,
            boolean mpegFlipDone) {
        carrySafePlayer = safe;
        carrySafeDone = safeDone || safe;
        carryAudioFlipDone = audioFlipDone;
        carryMpegFlipDone = mpegFlipDone;
    }
    static synchronized boolean carrySafePlayer() {
        return carrySafePlayer;
    }
    static synchronized boolean carrySafeDone() {
        return carrySafeDone;
    }
    static synchronized boolean carryAudioFlipDone() {
        return carryAudioFlipDone;
    }
    static synchronized boolean carryMpegFlipDone() {
        return carryMpegFlipDone;
    }
    /** Actual material, set AFTER handOverMp. */
    static synchronized void setCarryMaterial(
            boolean videoSw, boolean swAudio,
            boolean platformExplicit,
            boolean transformFlipDone,
            boolean transformSilentFlipDone,
            int holdVideoSw, int holdAudioFfmpeg,
            int cushionMs, boolean audioFlip,
            boolean tunnelingOff, boolean passthroughOff,
            boolean forceStereo, String videoDecoder,
            String audioDecoder, String audioMime) {
        carryVideoSw = videoSw;
        carrySwAudio = swAudio;
        carryPlatformExplicit = platformExplicit;
        carryTransformFlipDone = transformFlipDone;
        carryTransformSilentFlipDone =
                transformSilentFlipDone;
        carryHoldVideoSw = holdVideoSw;
        carryHoldAudioFfmpeg = holdAudioFfmpeg;
        carryCushionMs = Math.max(0, cushionMs);
        carryAudioFlip = audioFlip;
        carryTunnelingOff = tunnelingOff;
        carryPassthroughOff = passthroughOff;
        carryForceStereo = forceStereo;
        carryVideoDecoder = videoDecoder == null
                ? "" : videoDecoder;
        carryAudioDecoder = audioDecoder == null
                ? "" : audioDecoder;
        carryAudioMime = audioMime == null
                ? "" : audioMime;
    }
    static synchronized boolean carryPlatformExplicit() {
        return carryPlatformExplicit;
    }
    static synchronized boolean carryTransformFlipDone() {
        return carryTransformFlipDone;
    }
    static synchronized boolean
            carryTransformSilentFlipDone() {
        return carryTransformSilentFlipDone;
    }
    static synchronized int carryHoldVideoSw() {
        return carryHoldVideoSw;
    }
    static synchronized int carryHoldAudioFfmpeg() {
        return carryHoldAudioFfmpeg;
    }
    static synchronized int carryCushionMs() {
        return carryCushionMs;
    }
    static synchronized boolean carryAudioFlip() {
        return carryAudioFlip;
    }

    static synchronized void setCarryIncident(
            int attempt, boolean formBad,
            boolean manifestMalformed,
            boolean containerBad,
            boolean unsupportedFlipDone,
            boolean lagFlipDone,
            boolean safeSameAudioDone,
            boolean everRendered, String detectedExt,
            String detectedSource, int swProbeHeld) {
        carryAttempt = Math.max(0, attempt);
        carryFormBad = formBad;
        carryManifestMalformed = manifestMalformed;
        carryContainerBad = containerBad;
        carryUnsupportedFlipDone =
                unsupportedFlipDone;
        carryLagFlipDone = lagFlipDone;
        carrySafeSameAudioDone = safeSameAudioDone;
        carryEverRendered = everRendered;
        carryDetectedExt = detectedExt == null
                ? "" : detectedExt;
        carryDetectedSource = detectedSource == null
                ? "" : detectedSource;
        carrySwProbeHeld = Math.max(0, swProbeHeld);
    }
    static synchronized int carryAttempt() {
        return carryAttempt;
    }
    static synchronized boolean carryFormBad() {
        return carryFormBad;
    }
    static synchronized boolean
            carryManifestMalformed() {
        return carryManifestMalformed;
    }
    static synchronized boolean carryContainerBad() {
        return carryContainerBad;
    }
    static synchronized boolean
            carryUnsupportedFlipDone() {
        return carryUnsupportedFlipDone;
    }
    static synchronized boolean carryLagFlipDone() {
        return carryLagFlipDone;
    }
    static synchronized boolean
            carrySafeSameAudioDone() {
        return carrySafeSameAudioDone;
    }
    static synchronized boolean carryEverRendered() {
        return carryEverRendered;
    }
    static synchronized String carryDetectedExt() {
        return carryDetectedExt;
    }
    static synchronized String carryDetectedSource() {
        return carryDetectedSource;
    }
    static synchronized int carrySwProbeHeld() {
        return carrySwProbeHeld;
    }

    static synchronized void setCarryFrozenFormDone(
            boolean done) {
        carryFrozenFormDone = done;
    }
    static synchronized boolean carryFrozenFormDone() {
        return carryFrozenFormDone;
    }
    static synchronized void setCarryBuiltinFrozenStep(
            int step) {
        carryBuiltinFrozenStep = step;
    }
    static synchronized int carryBuiltinFrozenStep() {
        return carryBuiltinFrozenStep;
    }
    static synchronized void setCarryPinnedFmt(int fmt) {
        carryPinnedFmt = fmt;
    }
    static synchronized int carryPinnedFmt() {
        return carryPinnedFmt;
    }

    private static void clearCarryDropLocked() {
        carryDropEvidence = 0;
        carryDropInfoTotal = 0;
        carryDropBurstAgeMs = -1;
        carryDropLadderDone = false;
        carryDropPending = false;
        carrySwDropSuspect = false;
        carryDropAttemptAgeMs = 0;
        carryDropWindow = null;
        carryBundledAudioFlip = false;
        carryAudioFlipBackDone = false;
    }

    /** Set AFTER handOver/handOverMp, like setCarryZap. */
    static synchronized void setCarryDropState(
            long evidence, long infoTotal, long burstAgeMs,
            boolean ladderDone, boolean pending,
            boolean swDropSuspect, long attemptAgeMs,
            long[] window, boolean bundledAudioFlip,
            boolean flipBackDone) {
        carryDropEvidence = Math.max(0, evidence);
        carryDropInfoTotal = Math.max(0, infoTotal);
        carryDropBurstAgeMs = burstAgeMs;
        carryDropLadderDone = ladderDone;
        carryDropPending = pending;
        carrySwDropSuspect = swDropSuspect;
        carryDropAttemptAgeMs = Math.max(0, attemptAgeMs);
        carryDropWindow = window == null ? null
                : window.clone();
        carryBundledAudioFlip = bundledAudioFlip;
        carryAudioFlipBackDone = flipBackDone;
    }
    static synchronized long carryDropEvidence() {
        return carryDropEvidence;
    }
    static synchronized long carryDropInfoTotal() {
        return carryDropInfoTotal;
    }
    static synchronized long carryDropBurstAgeMs() {
        return carryDropBurstAgeMs;
    }
    static synchronized boolean carryDropLadderDone() {
        return carryDropLadderDone;
    }
    static synchronized boolean carryDropPending() {
        return carryDropPending;
    }
    static synchronized boolean carrySwDropSuspect() {
        return carrySwDropSuspect;
    }
    static synchronized long carryDropAttemptAgeMs() {
        return carryDropAttemptAgeMs;
    }
    static synchronized long[] carryDropWindow() {
        return carryDropWindow == null ? null
                : carryDropWindow.clone();
    }
    static synchronized boolean carryBundledAudioFlip() {
        return carryBundledAudioFlip;
    }
    static synchronized boolean carryAudioFlipBackDone() {
        return carryAudioFlipBackDone;
    }

    static synchronized void setCarryZap(long waitingMs,
            long connectMs, long readyMs, long pictureMs,
            long openAtNano) {
        carryZap = new long[] { waitingMs, connectMs,
                readyMs, pictureMs, openAtNano };
    }

    /** Prepared state of the carried Built-in player
     *  (read before adoptMp clears the holder): the
     *  adopter must not start()/poll a still-preparing
     *  player, that is the -38/0 invalid-state error. */
    static synchronized boolean carryMpPrepared() {
        return carryMpPrepared;
    }

    /** EgyMayor same-session hand-over (Ahmed: preview
     *  and fullscreen follow same player). One holder,
     *  one connection; surface swaps, never reconnect. */
    static synchronized void handOverEgy(
            EgyMayorEngine e, String key, String url,
            boolean rendered) {
        if (carryEgy != e || carryMp != null)
            releaseCarryLocked();
        carryEgy = e;
        carryRendered = rendered;
        resetCarryMetaLocked();
        carryKey = key == null ? "" : key;
        carryUrl = url == null ? "" : url;
        carryEngine = StartLogic.ENGINE_EGYMAYOR;
    }
    static synchronized boolean hasCarryEgy(String key) {
        return carryEgy != null && key != null
                && key.equals(carryKey);
    }
    static synchronized EgyMayorEngine adoptEgy(String key) {
        if (!hasCarryEgy(key)) return null;
        EgyMayorEngine e = carryEgy;
        carryEgy = null; carryRendered = false;
        carryKey = ""; carryUrl = ""; carryEngine = "";
        resetCarryMetaLocked();
        return e;
    }
    static synchronized boolean hasCarryMp(String key) {
        return carryMp != null && key != null && key.equals(carryKey);
    }

    static synchronized android.media.MediaPlayer adoptMp(String key) {
        if (!hasCarryMp(key)) return null;
        android.media.MediaPlayer p = carryMp;
        carryMp = null;
        carryMpPrepared = false;
        carryMpLive = false;
        carryRendered = false;
        carryKey = "";
        carryUrl = "";
        carryVideoSw = false;
        carrySwAudio = true;
        carryTunnelingOff = false;
        carryPassthroughOff = false;
        carryForceStereo = false;
        carryVideoDecoder = "";
        carryAudioDecoder = "";
        carryAudioMime = "";
        resetCarryMetaLocked();
        return p;
    }

    static synchronized String carryUrl() { return carryUrl; }

    static synchronized String carryKey() { return carryKey; }

    /** Take the held player if the key matches (holder cleared), else null. */

    static synchronized void releaseCarry() { releaseCarryLocked(); }

    private static void releaseCarryLocked() {
        if (carryEgy != null) {
            try { carryEgy.stop(); } catch (Throwable ignored) { }
            BuiltinProxy.closeCurrentIf(carryKey);
            carryEgy = null;
        }
        if (carryMp != null) {
            Ui.parkBuiltIn(carryMp);
            // Rejected/leaked carry must not hold the one
            // upstream slot while gates think nothing
            // plays -- but only ITS session: a newer
            // channel may already own the current one.
            BuiltinProxy.closeCurrentIf(carryKey);
        }
        carryMp = null;
        carryMpPrepared = false;
        carryMpLive = false;
        carryRendered = false;
        carryEngine = "";
        carryKey = "";
        carryUrl = "";
        carryVideoSw = false;
        carrySwAudio = true;
        carryTunnelingOff = false;
        carryPassthroughOff = false;
        carryForceStereo = false;
        carryVideoDecoder = "";
        carryAudioDecoder = "";
        carryAudioMime = "";
        resetCarryMetaLocked();
    }
}
