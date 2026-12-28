package com.egymayor.muse;

import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;

/**
 * Xtream Codes + M3U client. Streaming JSON (no DOM), gzip, parallel
 * catalogue fetch with retry/backoff, friendly errors. Original
 * clean-room implementation.
 *
 * M3U locator forms (Account.m3u): http(s):// URL, local file path
 * ("/storage/.../list.m3u", optionally .gz), or file:// URI.
 * content:// URIs are NOT readable here: Api has no Context, so
 * MainActivity must copy a picked content:// file into app storage
 * first and store the resulting file path as the account's m3u.
 */
final class Api {
    private static final String UA = "EgyMayorStreamMuse/0.1 (Android)";
    private final Account acct;
    private String status = "", expiry = "", connections = "", formats = "";
    // Catalogue downloads only (loadStage/loadM3uInto):
    // reads pause while a stream starts (Learn yield
    // deadline) and for the whole fullscreen watch
    // (in-progress stage resuming beside fullscreen was
    // a rebuffer cause). Episodes/speed-test Api
    // instances never set this: user asked for those now.
    private boolean yieldToPlayback;

    Api(Account acct) { this.acct = acct; }

    // Encoded credential prefixes cached per account fields: a
    // press builds ~301 sibling URLs, and URLEncoder.encode ran
    // twice per sibling on the click path. Keyed on the exact
    // server/user/pass, so an edited account can never reuse a
    // stale prefix; bounded (accounts are few) and never logged.
    // Value: {live, movie, series, api, timeshift} prefixes,
    // where the stream id / action is appended.
    private static final java.util.Map<String, String[]> PREFIX_CACHE =
            new java.util.LinkedHashMap<String, String[]>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, String[]> e) {
                    return size() > 8;
                }
            };

    private String[] prefixes() throws Exception {
        // Null fields keep the old failure (base()/enc() throw,
        // streamUrl returns "") and never alias a "null" string
        // account in the cache key.
        if (acct.server == null || acct.user == null
                || acct.pass == null) {
            String base = acct.base();
            String cred = enc(acct.user) + "/" + enc(acct.pass) + "/";
            return new String[]{base + "/live/" + cred,
                    base + "/movie/" + cred,
                    base + "/series/" + cred,
                    base + "/player_api.php?username=" + enc(acct.user)
                            + "&password=" + enc(acct.pass),
                    base + "/timeshift/" + cred};
        }
        String key = acct.server + "\0" + acct.user + "\0" + acct.pass;
        synchronized (PREFIX_CACHE) {
            String[] hit = PREFIX_CACHE.get(key);
            if (hit != null) return hit;
            String base = acct.base();
            String cred = enc(acct.user) + "/" + enc(acct.pass) + "/";
            String[] built = {
                    base + "/live/" + cred,
                    base + "/movie/" + cred,
                    base + "/series/" + cred,
                    base + "/player_api.php?username=" + enc(acct.user)
                            + "&password=" + enc(acct.pass),
                    base + "/timeshift/" + cred};
            PREFIX_CACHE.put(key, built);
            return built;
        }
    }

    private String apiUrl(String action) throws Exception {
        return prefixes()[3]
                + (action == null ? "" : "&action=" + action);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    String streamUrl(Item it) {
        if (it.url != null && it.url.length() > 0) return it.url;
        String ext = it.ext == null || it.ext.length() == 0 ? "ts" : it.ext;
        try {
            switch (it.kind) {
                case 0: return prefixes()[0] + it.id + ".m3u8";
                case 1: return prefixes()[1] + it.id + "." + ext;
                default: return prefixes()[2] + it.id + "." + ext;
            }
        } catch (Exception e) { return ""; }
    }

    /** Streaming sink: rows go straight to SQLite, never a list.
     *  meta() fires ONLY on successful auth (parsed
     *  user_info): formats is then authoritative, empty
     *  included (server now allows no ts/m3u8/mpeg --
     *  Db must clear stale formats). Failed auth never
     *  calls meta(), so stored formats survive it.
     *  Expiry/connections empty still means unknown. */
    interface Sink {
        void cat(int kind, Cat c);
        void item(Item it);
        void meta(String expiry, String connections, String formats,
                String status);
    }

    private static final String[] CAT_ACTIONS =
            {"get_live_categories", "get_vod_categories", "get_series_categories"};
    private static final String[] STREAM_ACTIONS =
            {"get_live_streams", "get_vod_streams", "get_series"};

    /** Counts rows a component emitted, to decide if retry is safe. */
    private static final class CountingSink implements Sink {
        private final Sink inner;
        volatile int rows;
        CountingSink(Sink inner) { this.inner = inner; }
        @Override public void cat(int kind, Cat c) { rows++; inner.cat(kind, c); }
        @Override public void item(Item it) { rows++; inner.item(it); }
        @Override public void meta(String e, String c, String f,
                String s) { inner.meta(e, c, f, s); }
    }

    private static boolean permanent(Exception e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("HTTP 401") || m.contains("HTTP 403")
                || m.contains("HTTP 404") || m.contains("Account status")
                // Junk auth body will be junk again on retry;
                // streams may still load (loadStage ignores
                // non-status auth failures).
                || m.contains("Auth response missing user_info");
    }

    private static void backoff(int attempt) throws Exception {
        // attempt 2 -> ~0.4 s, attempt 3 -> ~1 s, plus small jitter
        // so several accounts refreshing together don't retry in lockstep.
        long ms = (attempt == 2 ? 400 : 1000) + (long) (Math.random() * 300);
        try { Thread.sleep(ms); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    /**
     * One stage (0=live, 1=movies, 2=series) of a refresh. The caller
     * wraps each stage in its own committed DB transaction and publishes
     * the UI after it, so live channels appear without waiting for the
     * (often huge) movie/series lists. Categories fetch in parallel with
     * the stream list; sink writes are synchronized by the sink.
     *
     * Retry policy (3 attempts, backoff): attempt 1 is parallel;
     * retries are SEQUENTIAL, because single-connection panels reject
     * the second concurrent request. A component is only retried if it
     * emitted ZERO rows — rows already streamed into the caller's
     * staging tables cannot be un-sent, and re-streaming would
     * duplicate them. A mid-stream failure therefore still throws and
     * the caller rolls back to the previous catalogue, as before.
     */
    void loadStage(int kind, Sink sink) throws Exception {
        yieldToPlayback = true;
        CountingSink catSink = new CountingSink(sink);
        CountingSink streamSink = new CountingSink(sink);
        Exception catFailure = null, streamFailure = null;
        final Exception[] authFailure = {null};

        // Auth (live only), categories and streams all fetch in
        // parallel: auth used to serialise in front of live and a
        // slow auth endpoint delayed every server's channels. An
        // auth network failure does not fail the stage when the
        // streams loaded; an explicitly inactive account does.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> authF = kind == 0 ? pool.submit(() -> {
                try { authWithRetry(sink); }
                catch (Exception e) { authFailure[0] = e; }
                return null;
            }) : null;
            Future<?> cats = pool.submit(() -> {
                readCats(apiUrl(CAT_ACTIONS[kind]), kind, catSink);
                return null;
            });
            try {
                readStreams(apiUrl(STREAM_ACTIONS[kind]), kind, streamSink);
            } catch (Exception e) { streamFailure = e; }
            try {
                // Overall deadline: per-read timeouts alone let a
                // trickle server (1 byte inside the timeout) hang
                // the refresh — and the account claim — forever.
                awaitStage(cats, 240);
                if (authF != null) awaitStage(authF, 60);
            } catch (java.util.concurrent.TimeoutException e) {
                cats.cancel(true);
                if (authF != null) authF.cancel(true);
                throw new IOException(
                        "Server took too long to answer (stage deadline)");
            }
            catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                catFailure = cause instanceof Exception
                        ? (Exception) cause : e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            }
        } finally { pool.shutdownNow(); }

        for (int attempt = 2; attempt <= 3
                && (catFailure != null || streamFailure != null); attempt++) {
            boolean retryCats = catFailure != null && catSink.rows == 0
                    && !permanent(catFailure);
            boolean retryStreams = streamFailure != null
                    && streamSink.rows == 0 && !permanent(streamFailure);
            if (!retryCats && !retryStreams) break; // partial data: no safe retry
            backoff(attempt);
            if (retryCats) {
                try {
                    readCats(apiUrl(CAT_ACTIONS[kind]), kind, catSink);
                    catFailure = null;
                } catch (Exception e) { catFailure = e; }
            }
            if (retryStreams) {
                try {
                    readStreams(apiUrl(STREAM_ACTIONS[kind]), kind, streamSink);
                    streamFailure = null;
                } catch (Exception e) { streamFailure = e; }
            }
        }
        if (streamFailure != null) throw streamFailure;
        if (catFailure != null) throw catFailure;
        if (authFailure[0] != null
                && String.valueOf(authFailure[0].getMessage())
                        .contains("Account status"))
            throw authFailure[0];
        // Other auth failures: streams are in, expiry/connections
        // simply stay at their previously stored values.
    }

    /** Stage future wait: the deadline must not fire while
     *  catalogue reads are paused for fullscreen playback
     *  (a movie would kill the stage at 240s/60s even
     *  though the download is deliberately parked). */
    private static void awaitStage(Future<?> f, int seconds)
            throws Exception {
        while (true) {
            try {
                f.get(seconds,
                        java.util.concurrent.TimeUnit.SECONDS);
                return;
            } catch (java.util.concurrent.TimeoutException e) {
                if (!Learn.playbackActive()) throw e;
            }
        }
    }

    /**
     * M3U is one interleaved file: single pass, caller chunk-commits.
     * Remote playlists retry (3 attempts, backoff) only if the fetch
     * failed before emitting any row; local files fail fast (a missing
     * file will still be missing after a backoff).
     */
    void loadM3uInto(Sink sink) throws Exception {
        yieldToPlayback = true;
        CountingSink counting = new CountingSink(sink);
        boolean local = isLocalM3u(acct.m3u)
                || (acct.m3u != null && acct.m3u.trim().startsWith("content://"));
        for (int attempt = 1; ; attempt++) {
            try {
                loadM3u(counting);
                return;
            } catch (Exception e) {
                if (local || counting.rows > 0 || attempt >= 3) throw e;
                backoff(attempt + 1);
            }
        }
    }

    /** Auth with retry; an inactive account is permanent, never retried. */
    private void authWithRetry(Sink sink) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                auth(sink);
                break;
            } catch (Exception e) {
                if (attempt >= 3 || permanent(e)) throw e;
                backoff(attempt + 1);
            }
        }
        if (status.length() > 0 && !status.equalsIgnoreCase("Active"))
            throw new IOException("Account status: " + status);
    }

    private void auth(Sink sink) throws Exception {
        // Reset per attempt: a partial first parse must not
        // leak status/expiry/formats into a retry that
        // omits them (stale "Active"/formats decided the
        // retry), nor into a later loadStage on this Api.
        status = ""; expiry = ""; connections = ""; formats = "";
        String activeCons = "", maxCons = "";
        boolean sawUserInfo = false;
        try (JsonReader r = reader(apiUrl(null), 8000, 20000)) {
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                if (name.equals("user_info")) {
                    sawUserInfo = true;
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        if (k.equals("allowed_output_formats")) {
                            // The server's own list-type info:
                            // ["m3u8","ts"] etc. Was discarded
                            // (str() skips arrays), so both
                            // players invented .mpeg/.ts forms
                            // the panel never serves.
                            formats = StartLogic
                                    .normalizeServerFormats(
                                            readFormats(r));
                            continue;
                        }
                        String v = str(r);
                        if (k.equals("status")) status = v;
                        else if (k.equals("exp_date") && v.length() > 0 && !v.equals("null")) {
                            try {
                                long ts = Long.parseLong(v) * 1000L;
                                // exp_date 0 = no expiry, not 1970.
                                if (ts > 0) expiry = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ts));
                            } catch (Exception ignored) { }
                        } else if (k.equals("max_connections")) maxCons = v;
                        else if (k.equals("active_cons")) activeCons = v;
                    }
                    r.endObject();
                } else r.skipValue();
            }
            r.endObject();
        }
        // HTTP 200 junk with no user_info is a FAILED auth,
        // not a successful one with empty formats: no
        // meta() call, stored formats/expiry survive.
        // (Message must not contain "Account status":
        // loadStage would fail the whole stage on it.)
        if (!sawUserInfo)
            throw new IOException(
                    "Auth response missing user_info");
        connections = !activeCons.isEmpty() && !maxCons.isEmpty()
                ? activeCons + " / " + maxCons
                : !maxCons.isEmpty() ? maxCons : activeCons;
        sink.meta(expiry, connections, formats, status);
        // Inactive-account check lives in authWithRetry (never retried).
    }

    /**
     * Expiry warning for the status line, harvested from auth:
     * "⚠ Expires in N days" within 14 days, "⚠ Expired" past due,
     * "" when expiry is unknown or comfortably far away.
     * Static form takes the yyyy-MM-dd string stored in Db meta, so
     * Main can warn from cache without a fresh auth.
     */
    String expiryWarning() {
        return StartLogic.accountStatusLabel(status, expiry);
    }

    static String expiryWarning(String expiryYmd) {
        return StartLogic.accountStatusLabel("", expiryYmd);
    }

    static String accountLabel(String[] meta) {
        return meta == null ? "" : StartLogic.accountStatusLabel(
                meta.length > 3 ? meta[3] : "",
                meta.length > 0 ? meta[0] : "");
    }

    private void readCats(String url, int kind, Sink sink) throws Exception {
        try (JsonReader r = reader(url, 8000, 20000)) {
            r.beginArray();
            while (r.hasNext()) {
                Cat cat = new Cat();
                r.beginObject();
                while (r.hasNext()) {
                    String k = r.nextName();
                    if (k.equals("category_id")) cat.id = str(r);
                    else if (k.equals("category_name")) cat.name = str(r);
                    else if (k.equals("parent_id")) cat.parent = str(r);
                    else r.skipValue();
                }
                r.endObject();
                sink.cat(kind, cat);
            }
            r.endArray();
        }
    }

    private void readStreams(String url, int kind, Sink sink) throws Exception {
        try (JsonReader r = reader(url, 8000, 45000)) {
            r.beginArray();
            while (r.hasNext()) {
                Item it = new Item(); it.kind = kind;
                // Poster candidates by priority (lower wins), picked
                // regardless of field order: panels routinely send
                // several of these with all but one empty/null, and
                // the old unconditional assignment let a later empty
                // "cover" erase a good "stream_icon" (and vice versa).
                // backdrop_path is usually an ARRAY (series) and is
                // only a fallback: it is landscape fanart, not a poster.
                String backdrop = "";
                int imgRank = Integer.MAX_VALUE;
                r.beginObject();
                while (r.hasNext()) {
                    String k = r.nextName();
                    switch (k) {
                        case "stream_id": case "series_id": it.id = str(r); break;
                        case "name": case "title": it.name = str(r); break;
                        case "stream_icon": case "cover": case "movie_image":
                        case "cover_big": case "poster": case "poster_path":
                        case "logo": case "icon": case "image":
                        case "thumbnail": case "thumb": {
                            String v = strOrFirst(r);
                            // Bare TMDB path ("/abc.jpg"): expand it;
                            // a panel-relative path has more segments.
                            if (k.equals("poster_path") && v.startsWith("/")
                                    && v.indexOf('/', 1) < 0)
                                v = "https://image.tmdb.org/t/p/w500" + v;
                            int rank = imgRankOf(k);
                            if (v.length() > 0 && rank < imgRank) {
                                imgRank = rank; it.img = v;
                            }
                            break;
                        }
                        case "backdrop_path": case "backdrop":
                        case "fanart": case "cover_path": {
                            String v = strOrFirst(r);
                            if (k.equals("backdrop_path") && v.startsWith("/")
                                    && v.indexOf('/', 1) < 0)
                                v = "https://image.tmdb.org/t/p/w780" + v;
                            if (backdrop.length() == 0) backdrop = v;
                            break;
                        }
                        case "category_id": it.cat = str(r); break;
                        case "container_extension": it.ext = str(r); break;
                        case "tv_archive": if (str(r).equals("1")) it.archiveDays = Math.max(it.archiveDays, 1); break;
                        case "tv_archive_duration":
                            try { it.archiveDays = Integer.parseInt(str(r)); } catch (Exception ignored) { }
                            break;
                        case "rating":
                            try { it.rating = Double.parseDouble(str(r)); } catch (Exception ignored) { }
                            break;
                        case "releaseDate": case "release_date": it.year = str(r); break;
                        default: r.skipValue();
                    }
                }
                r.endObject();
                if (it.img.length() == 0) it.img = backdrop;
                it.img = normalizeImg(it.img);
                if (it.id.length() > 0 && it.name.length() > 0) sink.item(it);
            }
            r.endArray();
        }
    }

    private Item readEpisode(JsonReader r) throws Exception {
        Item it = new Item(); it.kind = 3;
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return it; }
        r.beginObject();
        while (r.hasNext()) {
            String k = r.nextName();
            switch (k) {
                case "id": it.id = str(r); break;
                case "title": case "name": it.name = str(r); break;
                case "container_extension": it.ext = str(r); break;
                case "movie_image": case "cover":
                case "stream_icon": case "backdrop_path": {
                    String v = strOrFirst(r);
                    if (it.img.length() == 0) it.img = v;
                    break;
                }
                case "info": {
                    if (r.peek() != JsonToken.BEGIN_OBJECT) {
                        r.skipValue(); break;
                    }
                    r.beginObject();
                    while (r.hasNext()) {
                        String ik = r.nextName();
                        if (ik.equals("movie_image") || ik.equals("cover")
                                || ik.equals("backdrop_path")
                                || ik.equals("stream_icon")) {
                            String v = strOrFirst(r);
                            if (it.img.length() == 0) it.img = v;
                        } else r.skipValue();
                    }
                    r.endObject();
                    break;
                }
                default: r.skipValue();
            }
        }
        r.endObject();
        return it;
    }

    /** Episodes of a series, flattened in season/episode order. */
    List<Item> episodes(String seriesId) throws Exception {
        List<Item> out = new ArrayList<>();
        String url = apiUrl("get_series_info") + "&series_id=" + enc(seriesId);
        String seriesImg = "";
        try (JsonReader r = reader(url, 8000, 30000)) {
            r.beginObject();
            while (r.hasNext()) {
                String top = r.nextName();
                if (top.equals("info")) {
                    // Series cover: fallback poster for episodes whose
                    // own info block has no still/movie_image.
                    if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue; }
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        if (k.equals("cover") || k.equals("movie_image")
                                || k.equals("stream_icon")
                                || k.equals("backdrop_path")) {
                            String v = strOrFirst(r);
                            if (seriesImg.length() == 0) seriesImg = v;
                        } else r.skipValue();
                    }
                    r.endObject();
                    continue;
                }
                if (!top.equals("episodes")) { r.skipValue(); continue; }
                if (r.peek() == JsonToken.BEGIN_ARRAY) {
                    // Some panels send a flat episode array.
                    r.beginArray();
                    while (r.hasNext()) out.add(readEpisode(r));
                    r.endArray();
                    continue;
                }
                if (r.peek() != JsonToken.BEGIN_OBJECT) {
                    r.skipValue(); continue;
                }
                r.beginObject();
                while (r.hasNext()) {
                    String season = r.nextName(); // season number
                    if (r.peek() != JsonToken.BEGIN_ARRAY) {
                        r.skipValue(); continue;
                    }
                    r.beginArray();
                    while (r.hasNext()) {
                        Item ep = readEpisode(r);
                        // Keep the panel season: titles often
                        // have no SxxExx, and without this the
                        // seasons screen / player Episodes
                        // dialog cannot group by season.
                        try {
                            int sn = Integer.parseInt(
                                    season.trim());
                            if (sn > 0) ep.cat = "Season " + sn;
                        } catch (Exception ignored) { }
                        out.add(ep);
                    }
                    r.endArray();
                }
                r.endObject();
            }
            r.endObject();
        }
        for (Item it : out) {
            if (it.img.length() == 0) it.img = seriesImg;
            it.img = normalizeImg(it.img);
        }
        return out;
    }

    
    /** Light speed test: auth/API latency + capped download throughput. */
    String speedTest() {
        StringBuilder sb = new StringBuilder();
        if (acct.isM3u() && isLocalM3u(acct.m3u)) {
            // Local playlist: report file size + read speed, no network.
            try {
                File f = new File(localPath(acct.m3u));
                long t0 = System.nanoTime();
                long total = 0;
                try (InputStream in = openM3u()) {
                    byte[] buf = new byte[16384];
                    int n;
                    while (total < 64L * 1024 * 1024 && (n = in.read(buf)) > 0)
                        total += n;
                }
                long ms = Math.max(1, (System.nanoTime() - t0) / 1_000_000);
                sb.append("Local playlist file\n");
                sb.append(f.getName()).append(": ").append(total / 1024)
                  .append(" KB read in ")
                  .append(StartLogic.formatSeconds(ms)).append("\n");
                sb.append("Streams still come from the network; "
                        + "this only checks the file.");
            } catch (Exception e) {
                sb.append("Speed test failed: ").append(e.getMessage());
            }
            return sb.toString();
        }
        if (acct.isM3u() && acct.m3u.trim().startsWith("content://")) {
            return "This playlist is a content:// link; import the file "
                    + "again so it can be copied into the app.";
        }
        try {
            String url = acct.isM3u() ? acct.m3u : apiUrl("get_live_categories");
            long t0 = System.nanoTime();
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000); c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Encoding", "gzip");
            int code = c.getResponseCode();
            long ttfb = (System.nanoTime() - t0) / 1_000_000;
            if (code < 200 || code >= 300) {
                c.disconnect();
                return "Speed test failed: server answered HTTP " + code
                        + " in " + StartLogic.formatSeconds(ttfb)
                    + ". Check the login/server.";
            }
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            byte[] buf = new byte[16384]; long total = 0; int n;
            long cap = 512 * 1024;
            while (total < cap && (n = in.read(buf, 0, (int) Math.min(buf.length, cap - total))) > 0)
                total += n;
            in.close(); c.disconnect();
            long ms = Math.max(1, (System.nanoTime() - t0) / 1_000_000);
            double mbps = total * 8.0 / ms / 1000.0;
            sb.append(acct.isM3u() ? "M3U playlist" : acct.base()).append("\n");
            sb.append("Response: HTTP ").append(code).append(" in ")
              .append(StartLogic.formatSeconds(ttfb)).append("\n");
            sb.append("Downloaded ").append(total / 1024).append(" KB in ")
              .append(StartLogic.formatSeconds(ms))
              .append("  (~").append(String.format(Locale.US, "%.1f", mbps)).append(" Mbps)\n");
            sb.append(mbps >= 10 ? "Good for HD/4K streams."
                    : mbps >= 4 ? "OK for HD; 4K may buffer."
                    : "Slow: expect buffering on HD.");
        } catch (Exception e) {
            sb.append("Speed test failed: ").append(e.getMessage());
        }
        return sb.toString();
    }

    /** M3U stream with gzip sniffing: local .m3u.gz files and servers
     *  that serve a gzipped playlist without a Content-Encoding header. */
    private InputStream openM3u() throws Exception {
        PushbackInputStream in = new PushbackInputStream(open(acct.m3u, 10000, 45000), 2);
        byte[] magic = new byte[2];
        int n = in.read(magic);
        if (n > 0) in.unread(magic, 0, n);
        if (n == 2 && (magic[0] & 0xFF) == 0x1F && (magic[1] & 0xFF) == 0x8B)
            return new GZIPInputStream(in);
        return in;
    }

    private void loadM3u(Sink sink) throws Exception {
        java.util.HashMap<String, Cat> cats = new java.util.HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(openM3u(), StandardCharsets.UTF_8), 65536)) {
            String line, name = "", group = "Other", logo = "", tvgId = "";
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("#EXTINF")) {
                    name = extinfName(line);
                    tvgId = attr(line, "tvg-id");
                    group = attr(line, "group-title");
                    if (group.length() == 0) group = "Other";
                    logo = attr(line, "tvg-logo");
                    if (logo.length() == 0) logo = attr(line, "logo");
                    if (logo.length() == 0) logo = attr(line, "cover");
                    if (logo.length() == 0) logo = attr(line, "poster");
                } else if (line.length() > 0 && !line.startsWith("#")) {
                    Item it = new Item();
                    // Stable id across refreshes (favourites/history
                    // keys must survive playlist reordering): tvg-id
                    // when present, else a hash of the stream URL.
                    it.id = tvgId.length() > 0 ? "t" + tvgId
                            : "m" + Integer.toHexString(
                                    (line + "|" + name).hashCode());
                    it.name = name.length() > 0 ? name : line;
                    it.img = normalizeImg(logo); it.url = line;
                    // No toLowerCase copy of every stream URL in
                    // a large playlist just to classify it.
                    it.kind = containsIgnoreCase(line, "/movie/") ? 1
                            : containsIgnoreCase(line, "/series/") ? 2
                            : (containsIgnoreCase(line, ".mp4")
                                    || containsIgnoreCase(line, ".mkv")
                                    || containsIgnoreCase(line, ".avi"))
                                    ? 1 : 0;
                    if (!cats.containsKey(it.kind + group)) {
                        Cat cat = new Cat(); cat.id = group; cat.name = group;
                        cats.put(it.kind + group, cat);
                        sink.cat(it.kind, cat);
                    }
                    it.cat = group;
                    sink.item(it);
                    name = ""; logo = ""; tvgId = ""; group = "Other";
                }
            }
        }
    }

    /** EXTINF display name: after the first comma OUTSIDE quotes
     *  (names themselves may contain commas). */
    private static String extinfName(String s) {
        boolean inQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inQuote = !inQuote;
            else if (c == ',' && !inQuote)
                return s.substring(i + 1).trim();
        }
        return "";
    }

    /** ASCII case-insensitive contains, no lowered copy. */
    private static boolean containsIgnoreCase(String s, String needle) {
        int n = needle.length(), max = s.length() - n;
        for (int i = 0; i <= max; i++) {
            int j = 0;
            while (j < n) {
                char a = s.charAt(i + j), b = needle.charAt(j);
                if (a >= 'A' && a <= 'Z') a += 32;
                if (a != b) break;
                j++;
            }
            if (j == n) return true;
        }
        return false;
    }

    private static String attr(String s, String key) {
        for (int qi = 0; qi < 2; qi++) {
            char q = qi == 0 ? '"' : '\'';
            String pat = key + "=" + q;
            int i = s.indexOf(pat);
            if (i < 0) continue;
            int j = s.indexOf(q, i + pat.length());
            if (j >= 0) return s.substring(i + pat.length(), j);
        }
        return "";
    }

    /** Poster field priority: real poster/logo beats generic image. */
    private static int imgRankOf(String k) {
        switch (k) {
            case "stream_icon": case "cover": return 0;
            case "movie_image": case "cover_big": case "poster":
            case "poster_path": return 1;
            case "logo": case "icon": return 2;
            default: return 3; // image / thumbnail / thumb
        }
    }

    /**
     * Clean a poster/logo URL from a panel or playlist: trim, drop
     * junk placeholders ("null", "0"), unescape slashes, and make
     * protocol-relative / server-relative / scheme-less values
     * absolute (relative to this account's server, or to the M3U
     * playlist URL). Spaces/unicode are percent-encoded later, at
     * fetch time in Posters, so the stored value stays readable.
     * data: URIs pass through (Posters decodes them directly).
     */
    String normalizeImg(String v) {
        if (v == null) return "";
        String s = v.trim().replace("\\/", "/");
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'"))))
            s = s.substring(1, s.length() - 1).trim();
        if (s.length() == 0 || s.equalsIgnoreCase("null")
                || s.equals("0") || s.equalsIgnoreCase("n/a"))
            return "";
        if (s.startsWith("data:")) return s;
        if (s.startsWith("//")) return "http:" + s;
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        // Relative to the playlist file (M3U) or the Xtream server.
        String base = "";
        if (acct.isM3u() && (acct.m3u.trim().startsWith("http://")
                || acct.m3u.trim().startsWith("https://"))) {
            String m = acct.m3u.trim();
            int slash = m.lastIndexOf('/');
            base = slash > 8 ? m.substring(0, slash) : m;
        } else if (!acct.isM3u()) {
            base = acct.base();
        }
        if (s.startsWith("/")) {
            if (base.length() == 0) return "";
            int scheme = base.indexOf("://");
            int hostEnd = scheme < 0 ? -1 : base.indexOf('/', scheme + 3);
            String origin = hostEnd < 0 ? base : base.substring(0, hostEnd);
            return origin + s;
        }
        if (!s.contains("://")
                && (s.indexOf('/') < 0
                    || s.substring(0, s.indexOf('/')).indexOf('.') < 0)) {
            // Bare path like images/poster.jpg: only usable with a
            // base to resolve against (local-file M3U has none).
            return base.length() > 0 ? base + "/" + s : "";
        }
        return "http://" + s; // scheme-less host/path
    }

    /** String value, or first non-empty string of an array value
     *  (backdrop_path), or "" for null/object. Always consumes. */
    private static String strOrFirst(JsonReader r) throws Exception {
        JsonToken t = r.peek();
        if (t == JsonToken.BEGIN_ARRAY) {
            String first = "";
            r.beginArray();
            while (r.hasNext()) {
                String v = str(r);
                if (first.length() == 0) first = v;
            }
            r.endArray();
            return first;
        }
        return str(r);
    }

    private JsonReader reader(String url, int connectMs, int readMs)
            throws Exception {
        // Buffered: JsonReader over a raw socket stream reads in
        // tiny pieces; 64 KB buffering is a large parse speedup on
        // 100k-row catalogues. Closing the reader closes the stream
        // fully, which returns the connection to the keep-alive pool.
        JsonReader r = new JsonReader(new BufferedReader(
                new InputStreamReader(open(url, connectMs, readMs),
                        StandardCharsets.UTF_8), 65536));
        r.setLenient(true);
        return r;
    }

    /** True for a local-file M3U locator (path or file:// URI). */
    static boolean isLocalM3u(String m3u) {
        if (m3u == null) return false;
        String s = m3u.trim();
        return s.startsWith("/") || s.startsWith("file://") || s.startsWith("file:");
    }

    /** Filesystem path for a local M3U locator, percent-decoded. */
    private static String localPath(String m3u) {
        String s = m3u.trim();
        if (s.startsWith("file://")) {
            s = s.substring(7);
            if (!s.startsWith("/")) {
                // file://host/path -> /path (host is meaningless locally)
                int slash = s.indexOf('/');
                s = slash < 0 ? "/" : s.substring(slash);
            }
        } else if (s.startsWith("file:")) {
            s = s.substring(5);
        }
        return percentDecode(s);
    }

    private static String percentDecode(String s) {
        if (s.indexOf('%') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try {
                    sb.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) { }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private InputStream open(String url, int connectMs, int readMs)
            throws Exception {
        String s = url == null ? "" : url.trim();
        if (s.startsWith("content://")) {
            // No Context here: Main must copy the picked file into app
            // storage and store that path instead (see class doc).
            throw new IOException("This playlist is a content:// link. "
                    + "Import the file again so it can be copied into the app.");
        }
        if (isLocalM3u(s)) {
            File f = new File(localPath(s));
            if (!f.isFile())
                throw new IOException("Playlist file not found: " + f.getName());
            return new FileInputStream(f);
        }
        // Catalogue yield BEFORE connecting, not only on
        // read: connecting + response headers already
        // compete with a starting stream (and can take a
        // 1-connection slot) even if body reads then park.
        // Uncapped like the read pause; the deadline stream
        // below starts its clock after connect, so yield
        // time is never counted as server slowness.
        awaitYieldBeforeConnect();
        // Manual redirects: HttpURLConnection follows only
        // same-protocol hops, so an http panel answering
        // 301 -> https (Cloudflare-fronted panels do this)
        // failed the whole catalogue. Follow same-host
        // hops only (same protocol, or http -> https
        // upgrade), capped, headers re-sent each hop.
        // https -> http downgrade hops are refused.
        URL cur = new URL(s);
        HttpURLConnection conn = null;
        int code = -1;
        for (int hop = 0; ; hop++) {
            conn = (HttpURLConnection) cur.openConnection();
            // Bounded timeouts: one slow/dead server must
            // not hold its pool slot (or the live-first
            // phase) for minutes. Read timeout is per-read
            // idle time, so large lists that keep flowing
            // are unaffected.
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Encoding",
                    "gzip, deflate");
            conn.setRequestProperty("Connection", "keep-alive");
            code = conn.getResponseCode();
            if (code != 301 && code != 302 && code != 303
                    && code != 307 && code != 308) break;
            String loc = conn.getHeaderField("Location");
            URL next = null;
            if (loc != null && hop < 5) {
                try { next = new URL(cur, loc); }
                catch (Exception ignored) { }
            }
            if (next == null || !redirectAllowed(cur, next)) {
                conn.disconnect();
                throw new IOException("Server answered HTTP "
                        + code + ". Check your login.");
            }
            conn.disconnect();
            cur = next;
            awaitYieldBeforeConnect();
        }
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new IOException("Server answered HTTP " + code + ". Check your login.");
        }
        InputStream in = new DeadlineInputStream(
                new java.io.BufferedInputStream(
                        conn.getInputStream(), 65536),
                yieldToPlayback);
        String enc = conn.getContentEncoding();
        if ("gzip".equalsIgnoreCase(enc)) in = new GZIPInputStream(in, 65536);
        else if ("deflate".equalsIgnoreCase(enc))
            in = new java.util.zip.InflaterInputStream(in,
                    new java.util.zip.Inflater(true), 65536);
        return in;
    }

    /** Redirect gate: same protocol (cross-host as
     *  HttpURLConnection always followed for panels), or
     *  the http -> https upgrade it refused. Never a TLS
     *  downgrade. */
    private static boolean redirectAllowed(URL from, URL to) {
        String th = to.getHost();
        if (th == null || th.isEmpty()) return false;
        String fp = from.getProtocol(), tp = to.getProtocol();
        return fp.equalsIgnoreCase(tp)
                || ("http".equalsIgnoreCase(fp)
                        && "https".equalsIgnoreCase(tp));
    }

    private void awaitYieldBeforeConnect() throws IOException {
        if (!yieldToPlayback) return;
        try {
            Learn.awaitStreamYield(0, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException(
                    "Catalogue download interrupted");
        }
    }

    /**
     * Overall + throughput deadline for catalogue downloads.
     * Per-read socket timeouts only catch a silent server; a
     * trickle (bytes just inside the timeout) streamed forever,
     * hanging the refresh phase and leaking the account claim.
     * Generous limits: a huge list on a slow-but-real connection
     * (avg >= 4 KB/s, done inside 20 min) is untouched.
     */
    private static final class DeadlineInputStream
            extends java.io.FilterInputStream {
        private final long startMs = System.currentTimeMillis();
        private final boolean yieldToPlayback;
        private long bytes;
        private long pausedMs; // yield time: not server slowness
        DeadlineInputStream(InputStream in,
                boolean yieldToPlayback) {
            super(in);
            this.yieldToPlayback = yieldToPlayback;
        }
        /** Catalogue read pause: hold this download (socket
         *  stays open, TCP window closes) while a stream
         *  starts (yield deadline: prepare cap 10s,
         *  first-frame tail 3s) and for the whole
         *  fullscreen watch. Paused time is excluded from
         *  the deadline/trickle checks below so yielding
         *  never fails the stage as "too slow". A server
         *  that drops the idle socket mid-movie fails this
         *  stage to the cached lists; next refresh redoes
         *  it. That beats stealing stream bandwidth. */
        private void awaitPlayback() throws IOException {
            if (!yieldToPlayback) return;
            long t0 = System.currentTimeMillis();
            try {
                Learn.awaitStreamYield(0, null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                pausedMs += System.currentTimeMillis() - t0;
                throw new java.io.InterruptedIOException(
                        "Catalogue download interrupted");
            }
            pausedMs += System.currentTimeMillis() - t0;
        }
        @Override public int read() throws IOException {
            awaitPlayback();
            int b = super.read();
            if (b >= 0) { bytes++; check(); }
            return b;
        }
        @Override public int read(byte[] buf, int off, int len)
                throws IOException {
            awaitPlayback();
            int n = super.read(buf, off, len);
            if (n > 0) { bytes += n; check(); }
            return n;
        }
        private void check() throws IOException {
            long elapsed = System.currentTimeMillis()
                    - startMs - pausedMs;
            if (elapsed > 20L * 60 * 1000)
                throw new IOException(
                        "Server took too long to answer (deadline)");
            if (elapsed > 120_000 && bytes < elapsed * 4)
                throw new IOException(
                        "Server is too slow (trickle) — try again");
        }
    }

    /** allowed_output_formats as array, string, or junk. */
    private static String readFormats(JsonReader r) throws Exception {
        StringBuilder sb = new StringBuilder();
        JsonToken t = r.peek();
        if (t == JsonToken.BEGIN_ARRAY) {
            r.beginArray();
            while (r.hasNext()) {
                String v = str(r);
                if (v.length() > 0) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(v);
                }
            }
            r.endArray();
        } else {
            sb.append(str(r));
        }
        return sb.toString();
    }

    private static String str(JsonReader r) throws Exception {
        JsonToken t = r.peek();
        if (t == JsonToken.NULL) { r.nextNull(); return ""; }
        if (t == JsonToken.BEGIN_OBJECT || t == JsonToken.BEGIN_ARRAY) { r.skipValue(); return ""; }
        return r.nextString();
    }

    /** Catch-up / timeshift URL for a live channel, starting at epoch millis. */
    String catchupUrl(Item it, long startMs, int durationMin) {
        try {
            String start = new SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US)
                    .format(new Date(startMs));
            return prefixes()[4] + durationMin + "/" + start
                    + "/" + it.id + ".ts";
        } catch (Exception e) { return ""; }
    }


    private static String b64(String v) {
        try { return new String(Base64.decode(v, Base64.DEFAULT), StandardCharsets.UTF_8); }
        catch (Exception e) { return v; }
    }
}
