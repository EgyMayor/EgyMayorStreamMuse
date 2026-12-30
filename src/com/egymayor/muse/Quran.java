package com.egymayor.muse;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MP3Quran catalogue (mp3quran.net): reciters, recitations, surahs,
 * radios. Independent of IPTV accounts — no account is ever required.
 *
 * Source: official v4 API (api.mp3quran.net/v4, read-only, no key):
 *   /reciters?all=true  /recitations?all=true  /surahs?all=true
 *   /radios?all=true
 * Verified live 2026-12-12: 245 reciters, 300 recitations, 114
 * surahs, 188 radios. If v4 fails entirely, the older v3 API
 * (www.mp3quran.net/api/v3/reciters|radios|suwar?language=ar) is the
 * fallback so the tab is never dead.
 *
 * The parsed catalogue is cached as one small JSON file in the app's
 * files dir with a timestamp; the UI shows it instantly (offline
 * included) and refreshes in the background at most daily, or on
 * manual Refresh. ETags are kept per endpoint and sent back as
 * If-None-Match; a 304 keeps the cached body.
 */
final class Quran {
    static final class Reciter {
        String code = "", name = "", latin = "";
        int recitations;
    }

    static final class Recitation {
        String code = "";          // mahmoud-husary/r1
        String reciterCode = "", reciterName = "";
        String riwayah = "", riwayahCode = "", style = "";
        // Full display name from mp3quran v3 moshaf.name, e.g.
        // "حفص عن عاصم - تسجيل عام 1387 هـ - 1967م" — v4 has no
        // name/year field, so this is merged in by recitation code.
        String name = "", tariq = "", wajh = "";
        long durationMs;
        boolean hasTimings, complete;
        String base = "", pattern = "{surah:03d}.mp3";
        final boolean[] surahs = new boolean[115]; // 1..114
        int surahCount;

        String label() {
            if (!name.isEmpty()) return name;
            StringBuilder sb = new StringBuilder();
            if (!riwayah.isEmpty()) sb.append(riwayah);
            String st = QuranLogic.styleLabel(style);
            if (!st.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(st);
            }
            if (sb.length() == 0) sb.append(code);
            return sb.toString();
        }
    }

    static final class Radio {
        String id = "", name = "", url = "", category = "";
        String riwayah = "", reciterName = "";
        boolean playlist;
    }

    static final class Surah {
        int number, ayahs;
        String name = "", code = "", revelation = "";
        int juzStart, juzEnd, hizbStart, hizbEnd;
    }

    static final class Catalogue {
        final List<Reciter> reciters = new ArrayList<>();
        final List<Recitation> recitations = new ArrayList<>();
        final List<Radio> radios = new ArrayList<>();
        final List<Surah> surahs = new ArrayList<>(); // mushaf order
        final Map<String, Reciter> reciterByCode = new LinkedHashMap<>();
        final Map<String, Recitation> recitationByCode =
                new LinkedHashMap<>();
        final Map<String, List<Recitation>> byReciter =
                new LinkedHashMap<>();
        long updatedAt;
        String source = ""; // "v4" or "v3"

        void index() {
            reciterByCode.clear(); recitationByCode.clear();
            byReciter.clear();
            for (Reciter r : reciters) reciterByCode.put(r.code, r);
            for (Recitation rc : recitations) {
                recitationByCode.put(rc.code, rc);
                List<Recitation> bl = byReciter.get(rc.reciterCode);
                if (bl == null) { bl = new ArrayList<>();
                    byReciter.put(rc.reciterCode, bl); }
                bl.add(rc);
            }
            for (Reciter r : reciters) {
                List<Recitation> l = byReciter.get(r.code);
                r.recitations = l == null ? 0 : l.size();
            }
        }

        /** Cached catalogue predates detail fields: refetch. */
        boolean needsDetailRefresh() {
            for (Recitation rc : recitations)
                if (rc.name.isEmpty()) return true;
            return false;
        }

        Surah surah(int n) {
            for (Surah s : surahs) if (s.number == n) return s;
            return null;
        }
    }

    private static final String V4 = "https://api.mp3quran.net/v4";
    private static final String V3 = "https://www.mp3quran.net/api/v3";
    private static final String[] V4_PATHS = {
            "/reciters?all=true", "/recitations?all=true",
            "/surahs?all=true", "/radios?all=true"};

    // ---------------- cache file ----------------
    private static File cacheFile(Context c) {
        return new File(c.getFilesDir(), "quran_catalogue.json");
    }

    /** Load the cached catalogue, or null. Fast: one ~300 KB file. */
    static Catalogue loadCache(Context c) {
        try {
            File f = cacheFile(c);
            if (!f.isFile() || f.length() == 0) return null;
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while ((n = in.read(buf, off, buf.length - off)) > 0)
                    off += n;
            }
            Catalogue cat = fromCacheJson(
                    new JSONObject(new String(buf, StandardCharsets.UTF_8)));
            return cat.reciters.isEmpty() ? null : cat;
        } catch (Exception e) {
            return null;
        }
    }

    /** True only when the cache file was actually replaced:
     *  callers must not persist ETags for a catalogue that
     *  never landed, or the next fetch gets a 304 against
     *  the old cache and the new data never arrives. */
    private static boolean saveCache(Context c, Catalogue cat) {
        try {
            File tmp = new File(c.getFilesDir(), "quran_catalogue.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(toCacheJson(cat).toString()
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(cacheFile(c))) {
                tmp.delete();
                return false;
            }
            return true;
        } catch (Exception ignored) { return false; }
    }

    private static JSONObject toCacheJson(Catalogue cat) throws Exception {
        JSONObject root = new JSONObject();
        root.put("updatedAt", cat.updatedAt);
        root.put("source", cat.source);
        JSONArray rs = new JSONArray();
        for (Reciter r : cat.reciters) {
            JSONObject o = new JSONObject();
            o.put("code", r.code); o.put("name", r.name);
            o.put("latin", r.latin);
            rs.put(o);
        }
        root.put("reciters", rs);
        JSONArray rcs = new JSONArray();
        for (Recitation rc : cat.recitations) {
            JSONObject o = new JSONObject();
            o.put("code", rc.code); o.put("reciter", rc.reciterCode);
            o.put("reciterName", rc.reciterName);
            o.put("riwayah", rc.riwayah);
            o.put("riwayahCode", rc.riwayahCode);
            o.put("style", rc.style); o.put("name", rc.name);
            o.put("tariq", rc.tariq); o.put("wajh", rc.wajh);
            o.put("dur", rc.durationMs);
            o.put("timings", rc.hasTimings);
            o.put("complete", rc.complete);
            o.put("base", rc.base); o.put("pattern", rc.pattern);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= 114; i++)
                if (rc.surahs[i]) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(i);
                }
            o.put("surahs", sb.toString());
            rcs.put(o);
        }
        root.put("recitations", rcs);
        JSONArray radios = new JSONArray();
        for (Radio r : cat.radios) {
            JSONObject o = new JSONObject();
            o.put("id", r.id); o.put("name", r.name);
            o.put("url", r.url); o.put("cat", r.category);
            o.put("riwayah", r.riwayah);
            o.put("reciter", r.reciterName);
            o.put("playlist", r.playlist);
            radios.put(o);
        }
        root.put("radios", radios);
        JSONArray surahs = new JSONArray();
        for (Surah s : cat.surahs) {
            JSONObject o = new JSONObject();
            o.put("n", s.number); o.put("name", s.name);
            o.put("code", s.code); o.put("ayahs", s.ayahs);
            o.put("rev", s.revelation);
            o.put("juz", s.juzStart + "-" + s.juzEnd);
            o.put("hizb", s.hizbStart + "-" + s.hizbEnd);
            surahs.put(o);
        }
        root.put("surahs", surahs);
        return root;
    }

    private static Catalogue fromCacheJson(JSONObject root) {
        Catalogue cat = new Catalogue();
        cat.updatedAt = root.optLong("updatedAt");
        cat.source = root.optString("source");
        JSONArray rs = root.optJSONArray("reciters");
        if (rs != null) for (int i = 0; i < rs.length(); i++) {
            JSONObject o = rs.optJSONObject(i);
            if (o == null) continue;
            Reciter r = new Reciter();
            r.code = o.optString("code"); r.name = o.optString("name");
            r.latin = o.optString("latin");
            if (!r.code.isEmpty()) cat.reciters.add(r);
        }
        JSONArray rcs = root.optJSONArray("recitations");
        if (rcs != null) for (int i = 0; i < rcs.length(); i++) {
            JSONObject o = rcs.optJSONObject(i);
            if (o == null) continue;
            Recitation rc = new Recitation();
            rc.code = o.optString("code");
            rc.reciterCode = o.optString("reciter");
            rc.reciterName = o.optString("reciterName");
            rc.riwayah = o.optString("riwayah");
            rc.riwayahCode = o.optString("riwayahCode");
            rc.style = o.optString("style");
            rc.name = o.optString("name");
            rc.tariq = o.optString("tariq");
            rc.wajh = o.optString("wajh");
            rc.durationMs = o.optLong("dur");
            rc.hasTimings = o.optBoolean("timings");
            rc.complete = o.optBoolean("complete");
            rc.base = o.optString("base");
            rc.pattern = o.optString("pattern", "{surah:03d}.mp3");
            fillSurahs(rc, o.optString("surahs"));
            if (!rc.code.isEmpty()) cat.recitations.add(rc);
        }
        JSONArray radios = root.optJSONArray("radios");
        if (radios != null) for (int i = 0; i < radios.length(); i++) {
            JSONObject o = radios.optJSONObject(i);
            if (o == null) continue;
            Radio r = new Radio();
            r.id = o.optString("id"); r.name = o.optString("name");
            r.url = o.optString("url"); r.category = o.optString("cat");
            r.riwayah = o.optString("riwayah");
            r.reciterName = o.optString("reciter");
            r.playlist = o.optBoolean("playlist");
            if (!r.url.isEmpty()) cat.radios.add(r);
        }
        JSONArray surahs = root.optJSONArray("surahs");
        if (surahs != null) for (int i = 0; i < surahs.length(); i++) {
            JSONObject o = surahs.optJSONObject(i);
            if (o == null) continue;
            Surah s = new Surah();
            s.number = o.optInt("n"); s.name = o.optString("name");
            s.code = o.optString("code"); s.ayahs = o.optInt("ayahs");
            s.revelation = o.optString("rev");
            int[] jz = parseRange(o.optString("juz"));
            s.juzStart = jz[0]; s.juzEnd = jz[1];
            int[] hz = parseRange(o.optString("hizb"));
            s.hizbStart = hz[0]; s.hizbEnd = hz[1];
            if (s.number >= 1 && s.number <= 114) cat.surahs.add(s);
        }
        cat.index();
        return cat;
    }

    private static int[] parseRange(String v) {
        int[] out = {0, 0};
        if (v == null) return out;
        String[] p = v.split("-");
        try {
            out[0] = Integer.parseInt(p[0].trim());
            out[1] = p.length > 1 ? Integer.parseInt(p[1].trim()) : out[0];
        } catch (Exception ignored) { }
        return out;
    }

    /** Replace (not merge) the surah set: clearing first
     *  makes a second call idempotent — before, the count
     *  reset to 0 while the flags stayed set, so re-filling
     *  the same csv undercounted to 0 and a different csv
     *  kept stale surahs from the first. */
    private static void fillSurahs(Recitation rc, String csv) {
        java.util.Arrays.fill(rc.surahs, false);
        rc.surahCount = 0;
        if (csv == null) return;
        for (String p : csv.split(",")) {
            try {
                int n = Integer.parseInt(p.trim());
                if (n >= 1 && n <= 114 && !rc.surahs[n]) {
                    rc.surahs[n] = true;
                    rc.surahCount++;
                }
            } catch (Exception ignored) { }
        }
    }

    // ---------------- network ----------------
    private static final class Resp {
        int code; String body = "", etag = "";
    }

    private static Resp get(String url, String etag) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url)
                .openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "EgyMayorStreamMuse");
        c.setRequestProperty("Accept", "application/json");
        if (etag != null && !etag.isEmpty())
            c.setRequestProperty("If-None-Match", etag);
        Resp r = new Resp();
        r.code = c.getResponseCode();
        r.etag = c.getHeaderField("ETag");
        if (r.etag == null) r.etag = "";
        if (r.code == 200) {
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bos =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 8 * 1024 * 1024) {
                    c.disconnect();
                    throw new Exception("response too large");
                }
            }
            in.close();
            r.body = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
        // Body fully read (or 304): keep the connection for
        // the next same-host endpoint instead of paying
        // fresh TCP/TLS per request. Unread bodies disconnect.
        if (r.code != 200 && r.code != 304) c.disconnect();
        return r;
    }

    /** Between-endpoint yield: catalogue endpoints are
     *  background beside a starting/fullscreen stream
     *  (Quran radio/surah or IPTV), capped 5s per gap so
     *  a user Refresh still completes during a watch. */
    private static void yieldBetweenEndpoints() {
        try {
            Learn.awaitStreamYield(5_000, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Fetch a fresh catalogue (v4, v3 fallback), save it to cache and
     * return it. Throws with a user-readable message if both fail.
     * Runs on the caller's (background) thread. ETags from the last
     * v4 fetch are kept in settings; a 304 on every endpoint means
     * "unchanged" and the cached catalogue is re-stamped.
     */
    static Catalogue fetch(Context ctx, Store store,
            Catalogue cached) throws Exception {
        try {
            return fetchV4(ctx, store, cached);
        } catch (Exception v4err) {
            try {
                Catalogue cat = fetchV3();
                cat.updatedAt = System.currentTimeMillis();
                saveCache(ctx, cat);
                return cat;
            } catch (Exception v3err) {
                if (isTlsError(v4err) || isTlsError(v3err))
                    throw new Exception("Secure connection to "
                            + "mp3quran.net failed (certificate). "
                            + "Check the device date & time in "
                            + "Android Settings, then press Refresh.");
                throw new Exception("Connection to mp3quran.net "
                        + "failed (" + shortMsg(v4err) + "). Check "
                        + "internet and press Refresh.");
            }
        }
    }

    private static boolean isTlsError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String n = t.getClass().getName();
            String m = t.getMessage() == null ? "" : t.getMessage();
            if (n.contains("SSL") || n.contains("Certificate")
                    || m.contains("certificate")
                    || m.contains("CertPath")
                    || m.contains("Trust anchor")) return true;
        }
        return false;
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m.length() > 70 ? m.substring(0, 70) + "…" : m;
    }

    private static Catalogue fetchV4(Context ctx, Store store,
            Catalogue cached) throws Exception {
        String[] bodies = new String[V4_PATHS.length];
        // New ETags are held, NOT stored, until the bodies
        // they describe have parsed and the catalogue is in
        // the cache file. Storing one early meant a parse
        // failure left the new ETag beside the old cache:
        // every later fetch got 304, re-stamped the old
        // catalogue, and the new data never landed.
        String[] newEtags = new String[V4_PATHS.length];
        // Stored ETags are trusted only beside the v4 cache
        // they were stored with, proven by the marker written
        // in the same step. Installs poisoned by the old
        // store-before-parse order (or holding a v3 fallback
        // cache under v4 ETags) have no marker: one
        // unconditional fetch heals them instead of 304ing
        // against a cache that lacks the new data forever.
        boolean etagsTrusted = cached != null
                && "v4".equals(cached.source)
                && "1".equals(store.setting("quran_etag_ok", ""));
        boolean allUnchanged = etagsTrusted;
        for (int i = 0; i < V4_PATHS.length; i++) {
            if (i > 0) yieldBetweenEndpoints();
            String etagKey = "quran_etag_" + i;
            Resp r = get(V4 + V4_PATHS[i],
                    etagsTrusted ? store.setting(etagKey, "") : "");
            if (r.code == 304 && etagsTrusted) {
                bodies[i] = null; // unchanged
                continue;
            }
            if (r.code != 200 || r.body.isEmpty())
                throw new Exception("HTTP " + r.code + " on "
                        + V4_PATHS[i]);
            bodies[i] = r.body;
            allUnchanged = false;
            newEtags[i] = r.etag;
        }
        if (allUnchanged) {
            cached.updatedAt = System.currentTimeMillis();
            saveCache(ctx, cached);
            return cached;
        }
        // Some endpoints changed, some 304: we cannot merge raw bodies
        // we did not keep, so refetch the 304 ones without ETag.
        for (int i = 0; i < V4_PATHS.length; i++) {
            if (bodies[i] != null) continue;
            yieldBetweenEndpoints();
            Resp r = get(V4 + V4_PATHS[i], "");
            if (r.code != 200 || r.body.isEmpty())
                throw new Exception("HTTP " + r.code + " on "
                        + V4_PATHS[i]);
            bodies[i] = r.body;
            newEtags[i] = r.etag;
        }
        Catalogue cat = parseV4(bodies[0], bodies[1], bodies[2],
                bodies[3]);
        if (cat.reciters.isEmpty() || cat.recitations.isEmpty())
            throw new Exception("empty catalogue");
        enrichNamesFromV3(cat);
        cat.source = "v4";
        cat.updatedAt = System.currentTimeMillis();
        // Parse succeeded; store ETags only once the new
        // catalogue is actually in the cache file. If the
        // store failed, the old ETags stay, so the next
        // fetch re-downloads instead of 304ing against a
        // cache that does not hold this data. (The parsed
        // catalogue is still returned for this session.)
        if (saveCache(ctx, cat)) {
            for (int i = 0; i < V4_PATHS.length; i++)
                if (newEtags[i] != null)
                    store.setSetting("quran_etag_" + i,
                            newEtags[i]);
            store.setSetting("quran_etag_ok", "1");
        }
        return cat;
    }

    private static JSONArray data(String body) throws Exception {
        JSONArray a = new JSONObject(body).optJSONArray("data");
        if (a == null) throw new Exception("unexpected API shape");
        return a;
    }

    private static Catalogue parseV4(String reciters, String recitations,
            String surahs, String radios) throws Exception {
        Catalogue cat = new Catalogue();
        JSONArray rs = data(reciters);
        for (int i = 0; i < rs.length(); i++) {
            JSONObject o = rs.optJSONObject(i);
            if (o == null) continue;
            Reciter r = new Reciter();
            r.code = o.optString("code");
            r.name = o.optString("name");
            r.latin = o.optString("name_latin");
            if (!r.code.isEmpty()) cat.reciters.add(r);
        }
        JSONArray rcs = data(recitations);
        for (int i = 0; i < rcs.length(); i++) {
            JSONObject o = rcs.optJSONObject(i);
            if (o == null) continue;
            Recitation rc = new Recitation();
            rc.code = o.optString("code");
            JSONObject rec = o.optJSONObject("reciter");
            if (rec != null) {
                rc.reciterCode = rec.optString("code");
                rc.reciterName = rec.optString("name");
            }
            JSONArray riw = o.optJSONArray("riwayahs");
            if (riw != null && riw.length() > 0) {
                StringBuilder names = new StringBuilder();
                StringBuilder codes = new StringBuilder();
                for (int j = 0; j < riw.length(); j++) {
                    JSONObject w = riw.optJSONObject(j);
                    if (w == null) continue;
                    if (names.length() > 0) names.append(" + ");
                    names.append(w.optString("name"));
                    if (codes.length() > 0) codes.append('+');
                    codes.append(w.optString("code"));
                }
                rc.riwayah = names.toString();
                rc.riwayahCode = codes.toString();
            }
            rc.style = o.optString("style");
            JSONObject tq = o.optJSONObject("tariq");
            if (tq != null) rc.tariq = tq.optString("name");
            rc.wajh = o.optString("wajh");
            rc.durationMs = o.optLong("total_duration_ms");
            rc.hasTimings = o.optBoolean("has_ayah_timings");
            JSONObject cov = o.optJSONObject("coverage");
            if (cov != null) rc.complete = cov.optBoolean("complete");
            if (cov != null) {
                JSONArray ss = cov.optJSONArray("surahs");
                if (ss != null) for (int j = 0; j < ss.length(); j++) {
                    int n = ss.optInt(j);
                    if (n >= 1 && n <= 114 && !rc.surahs[n]) {
                        rc.surahs[n] = true;
                        rc.surahCount++;
                    }
                }
            }
            JSONObject audio = o.optJSONObject("audio");
            if (audio != null) {
                rc.base = audio.optString("base");
                JSONObject files = audio.optJSONObject("files");
                if (files != null)
                    rc.pattern = files.optString("original",
                            "{surah:03d}.mp3");
            }
            if (!rc.code.isEmpty() && !rc.base.isEmpty())
                cat.recitations.add(rc);
        }
        JSONArray ss = data(surahs);
        for (int i = 0; i < ss.length(); i++) {
            JSONObject o = ss.optJSONObject(i);
            if (o == null) continue;
            Surah s = new Surah();
            s.number = o.optInt("number");
            s.name = o.optString("name");
            s.code = o.optString("code");
            s.ayahs = o.optInt("ayah_count");
            s.revelation = o.optString("revelation");
            JSONObject jz = o.optJSONObject("juzs");
            if (jz != null) {
                s.juzStart = jz.optInt("start");
                s.juzEnd = jz.optInt("end");
            }
            JSONObject hz = o.optJSONObject("hizbs");
            if (hz != null) {
                s.hizbStart = hz.optInt("start");
                s.hizbEnd = hz.optInt("end");
            }
            if (s.number >= 1 && s.number <= 114) cat.surahs.add(s);
        }
        JSONArray radiosArr = data(radios);
        for (int i = 0; i < radiosArr.length(); i++) {
            JSONObject o = radiosArr.optJSONObject(i);
            if (o == null) continue;
            Radio r = new Radio();
            r.id = String.valueOf(o.optInt("id"));
            r.name = o.optString("name");
            r.url = o.optString("stream_url");
            JSONObject c = o.optJSONObject("category");
            if (c != null) r.category = c.optString("name");
            JSONObject rw = o.optJSONObject("riwayah");
            if (rw != null) r.riwayah = rw.optString("name");
            JSONObject rr2 = o.optJSONObject("reciter");
            if (rr2 != null) r.reciterName = rr2.optString("name");
            r.playlist = o.optBoolean("is_playlist");
            if (!r.url.isEmpty()) cat.radios.add(r);
        }
        java.util.Collections.sort(cat.surahs,
                (a, b) -> Integer.compare(a.number, b.number));
        cat.index();
        return cat;
    }

    /**
     * Merge full recitation names from v3 (moshaf.name carries the
     * details v4 omits: المصحف المجود / المعلم / تسجيل عام 1387 هـ).
     * v3 server is cdn.mp3quran.net/audio/<recitationCode>/, which
     * maps 1:1 onto v4 codes. Best-effort: failure keeps v4 labels.
     */
    private static void enrichNamesFromV3(Catalogue cat) {
        try {
            yieldBetweenEndpoints();
            Resp rr = get(V3 + "/reciters?language=ar", "");
            if (rr.code != 200) return;
            JSONArray rs = new JSONObject(rr.body)
                    .optJSONArray("reciters");
            if (rs == null) return;
            java.util.Map<String, String> names =
                    new java.util.HashMap<>();
            for (int i = 0; i < rs.length(); i++) {
                JSONObject o = rs.optJSONObject(i);
                if (o == null) continue;
                JSONArray moshaf = o.optJSONArray("moshaf");
                if (moshaf == null) continue;
                for (int j = 0; j < moshaf.length(); j++) {
                    JSONObject m = moshaf.optJSONObject(j);
                    if (m == null) continue;
                    String code = QuranLogic.codeFromV3Server(
                            m.optString("server"));
                    String nm = m.optString("name");
                    if (!code.isEmpty() && !nm.isEmpty())
                        names.put(code, nm);
                }
            }
            for (Recitation rc : cat.recitations) {
                String nm = names.get(rc.code);
                if (nm != null) rc.name = nm;
            }
        } catch (Exception ignored) { /* v4 labels stand */ }
    }

    /** v3 fallback: reciters carry moshaf[] (server + surah_list). */
    private static Catalogue fetchV3() throws Exception {
        Catalogue cat = new Catalogue();
        Resp rr = get(V3 + "/reciters?language=ar", "");
        if (rr.code != 200) throw new Exception("v3 HTTP " + rr.code);
        JSONArray rs = new JSONObject(rr.body).optJSONArray("reciters");
        if (rs == null) throw new Exception("v3 shape");
        for (int i = 0; i < rs.length(); i++) {
            JSONObject o = rs.optJSONObject(i);
            if (o == null) continue;
            Reciter r = new Reciter();
            r.code = "v3/" + o.optInt("id");
            r.name = o.optString("name");
            cat.reciters.add(r);
            JSONArray moshaf = o.optJSONArray("moshaf");
            if (moshaf == null) continue;
            for (int j = 0; j < moshaf.length(); j++) {
                JSONObject m = moshaf.optJSONObject(j);
                if (m == null) continue;
                Recitation rc = new Recitation();
                rc.code = "v3/" + o.optInt("id") + "/" + m.optInt("id");
                rc.reciterCode = r.code;
                rc.reciterName = r.name;
                rc.name = m.optString("name");
                rc.riwayah = rc.name;
                rc.base = m.optString("server");
                fillSurahs(rc, m.optString("surah_list"));
                if (!rc.base.isEmpty()) cat.recitations.add(rc);
            }
        }
        yieldBetweenEndpoints();
        Resp sr = get(V3 + "/suwar?language=ar", "");
        if (sr.code == 200) {
            JSONArray ss = new JSONObject(sr.body).optJSONArray("suwar");
            if (ss != null) for (int i = 0; i < ss.length(); i++) {
                JSONObject o = ss.optJSONObject(i);
                if (o == null) continue;
                Surah s = new Surah();
                s.number = o.optInt("id");
                s.name = o.optString("name");
                if (s.number >= 1 && s.number <= 114) cat.surahs.add(s);
            }
        }
        yieldBetweenEndpoints();
        Resp rad = get(V3 + "/radios?language=ar", "");
        if (rad.code == 200) {
            JSONArray arr = new JSONObject(rad.body)
                    .optJSONArray("radios");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Radio r = new Radio();
                r.id = String.valueOf(o.optInt("id"));
                r.name = o.optString("name");
                r.url = o.optString("url");
                if (!r.url.isEmpty()) cat.radios.add(r);
            }
        }
        java.util.Collections.sort(cat.surahs,
                (a, b) -> Integer.compare(a.number, b.number));
        cat.source = "v3";
        cat.index();
        if (cat.reciters.isEmpty() || cat.recitations.isEmpty())
            throw new Exception("v3 empty");
        return cat;
    }
}
