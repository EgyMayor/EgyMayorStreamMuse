package com.egymayor.muse;

import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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
 * catalogue fetch, friendly errors. Original clean-room implementation.
 */
final class Api {
    private static final String UA = "EgyMayorStreamMuse/0.1 (Android)";
    private final Account acct;
    private String status = "", expiry = "", connections = "";

    Api(Account acct) { this.acct = acct; }

    private String apiUrl(String action) throws Exception {
        return acct.base() + "/player_api.php?username=" + enc(acct.user)
                + "&password=" + enc(acct.pass)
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
                case 0: return acct.base() + "/live/" + enc(acct.user) + "/" + enc(acct.pass) + "/" + it.id + ".m3u8";
                case 1: return acct.base() + "/movie/" + enc(acct.user) + "/" + enc(acct.pass) + "/" + it.id + "." + ext;
                default: return acct.base() + "/series/" + enc(acct.user) + "/" + enc(acct.pass) + "/" + it.id + "." + ext;
            }
        } catch (Exception e) { return ""; }
    }

    /** Streaming sink: rows go straight to SQLite, never a list. */
    interface Sink {
        void cat(int kind, Cat c);
        void item(Item it);
        void meta(String expiry, String connections);
    }

    private static final String[] CAT_ACTIONS =
            {"get_live_categories", "get_vod_categories", "get_series_categories"};
    private static final String[] STREAM_ACTIONS =
            {"get_live_streams", "get_vod_streams", "get_series"};

    /**
     * One stage (0=live, 1=movies, 2=series) of a refresh. The caller
     * wraps each stage in its own committed DB transaction and publishes
     * the UI after it, so live channels appear without waiting for the
     * (often huge) movie/series lists. Categories fetch in parallel with
     * the stream list; sink writes are synchronized by the sink.
     */
    void loadStage(int kind, Sink sink) throws Exception {
        if (kind == 0) auth(sink);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> cats = pool.submit(() -> {
                readCats(apiUrl(CAT_ACTIONS[kind]), kind, sink);
                return null;
            });
            readStreams(apiUrl(STREAM_ACTIONS[kind]), kind, sink);
            try { cats.get(); }
            catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw e;
            }
        } finally { pool.shutdownNow(); }
    }

    /** M3U is one interleaved file: single pass, caller chunk-commits. */
    void loadM3uInto(Sink sink) throws Exception { loadM3u(sink); }

    private void auth(Sink sink) throws Exception {
        try (JsonReader r = reader(apiUrl(null))) {
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                if (name.equals("user_info")) {
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        String v = str(r);
                        if (k.equals("status")) status = v;
                        else if (k.equals("exp_date") && v.length() > 0 && !v.equals("null")) {
                            try {
                                long ts = Long.parseLong(v) * 1000L;
                                expiry = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ts));
                            } catch (Exception ignored) { }
                        } else if (k.equals("max_connections")) connections = v;
                        else if (k.equals("active_cons") && v.length() > 0)
                            connections = v + " / " + connections;
                    }
                    r.endObject();
                } else r.skipValue();
            }
            r.endObject();
        }
        sink.meta(expiry, connections);
        if (status.length() > 0 && !status.equalsIgnoreCase("Active"))
            throw new IOException("Account status: " + status);
    }

    private void readCats(String url, int kind, Sink sink) throws Exception {
        try (JsonReader r = reader(url)) {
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
        try (JsonReader r = reader(url)) {
            r.beginArray();
            while (r.hasNext()) {
                Item it = new Item(); it.kind = kind;
                r.beginObject();
                while (r.hasNext()) {
                    String k = r.nextName();
                    switch (k) {
                        case "stream_id": case "series_id": it.id = str(r); break;
                        case "name": case "title": it.name = str(r); break;
                        case "stream_icon": case "cover": it.img = str(r); break;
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
                if (it.id.length() > 0 && it.name.length() > 0) sink.item(it);
            }
            r.endArray();
        }
    }

    /** Episodes of a series, flattened in season/episode order. */
    List<Item> episodes(String seriesId) throws Exception {
        List<Item> out = new ArrayList<>();
        String url = apiUrl("get_series_info") + "&series_id=" + enc(seriesId);
        try (JsonReader r = reader(url)) {
            r.beginObject();
            while (r.hasNext()) {
                if (!r.nextName().equals("episodes")) { r.skipValue(); continue; }
                if (r.peek() == JsonToken.BEGIN_ARRAY) { r.skipValue(); continue; }
                r.beginObject();
                while (r.hasNext()) {
                    r.nextName(); // season number
                    r.beginArray();
                    while (r.hasNext()) {
                        Item it = new Item(); it.kind = 3;
                        r.beginObject();
                        while (r.hasNext()) {
                            String k = r.nextName();
                            switch (k) {
                                case "id": it.id = str(r); break;
                                case "title": it.name = str(r); break;
                                case "container_extension": it.ext = str(r); break;
                                default: r.skipValue();
                            }
                        }
                        r.endObject();
                        out.add(it);
                    }
                    r.endArray();
                }
                r.endObject();
            }
            r.endObject();
        }
        return out;
    }

    /** Now/next programme titles for a live channel, or empty string. */
    String shortEpg(String streamId) {
        try {
            String url = apiUrl("get_short_epg") + "&stream_id=" + enc(streamId) + "&limit=2";
            List<String> titles = new ArrayList<>();
            try (JsonReader r = reader(url)) {
                r.beginObject();
                while (r.hasNext()) {
                    if (!r.nextName().equals("epg_listings")) { r.skipValue(); continue; }
                    r.beginArray();
                    while (r.hasNext()) {
                        r.beginObject();
                        while (r.hasNext()) {
                            String k = r.nextName();
                            if (k.equals("title")) {
                                String v = str(r);
                                try { v = new String(Base64.decode(v, Base64.DEFAULT), StandardCharsets.UTF_8); }
                                catch (Exception ignored) { }
                                titles.add(v);
                            } else r.skipValue();
                        }
                        r.endObject();
                    }
                    r.endArray();
                }
                r.endObject();
            }
            if (titles.isEmpty()) return "";
            return "Now: " + titles.get(0) + (titles.size() > 1 ? "   Next: " + titles.get(1) : "");
        } catch (Exception e) { return ""; }
    }

    /** Light speed test: auth/API latency + capped download throughput. */
    String speedTest() {
        StringBuilder sb = new StringBuilder();
        try {
            String url = acct.isM3u() ? acct.m3u : apiUrl("get_live_categories");
            long t0 = System.nanoTime();
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000); c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Encoding", "gzip");
            int code = c.getResponseCode();
            long ttfb = (System.nanoTime() - t0) / 1_000_000;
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
            sb.append("Response: HTTP ").append(code).append(" in ").append(ttfb).append(" ms\n");
            sb.append("Downloaded ").append(total / 1024).append(" KB in ").append(ms)
              .append(" ms  (~").append(String.format(Locale.US, "%.1f", mbps)).append(" Mbps)\n");
            sb.append(mbps >= 10 ? "Good for HD/4K streams."
                    : mbps >= 4 ? "OK for HD; 4K may buffer."
                    : "Slow: expect buffering on HD.");
        } catch (Exception e) {
            sb.append("Speed test failed: ").append(e.getMessage());
        }
        return sb.toString();
    }

    private void loadM3u(Sink sink) throws Exception {
        java.util.HashMap<String, Cat> cats = new java.util.HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(open(acct.m3u), StandardCharsets.UTF_8))) {
            String line, name = "", group = "Other", logo = "";
            int seq = 0;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("#EXTINF")) {
                    name = after(line, ",");
                    group = attr(line, "group-title");
                    if (group.length() == 0) group = "Other";
                    logo = attr(line, "tvg-logo");
                } else if (line.length() > 0 && !line.startsWith("#")) {
                    Item it = new Item();
                    it.id = "m" + (seq++);
                    it.name = name.length() > 0 ? name : line;
                    it.img = logo; it.url = line;
                    it.kind = line.contains("/movie/") ? 1 : line.contains("/series/") ? 2 : 0;
                    if (!cats.containsKey(it.kind + group)) {
                        Cat cat = new Cat(); cat.id = group; cat.name = group;
                        cats.put(it.kind + group, cat);
                        sink.cat(it.kind, cat);
                    }
                    it.cat = group;
                    sink.item(it);
                    name = ""; logo = "";
                }
            }
        }
    }

    private static String after(String s, String sep) {
        int i = s.lastIndexOf(sep);
        return i < 0 ? "" : s.substring(i + sep.length()).trim();
    }

    private static String attr(String s, String key) {
        String pat = key + "=\"";
        int i = s.indexOf(pat);
        if (i < 0) return "";
        int j = s.indexOf('"', i + pat.length());
        return j < 0 ? "" : s.substring(i + pat.length(), j);
    }

    private JsonReader reader(String url) throws Exception {
        JsonReader r = new JsonReader(new InputStreamReader(open(url), StandardCharsets.UTF_8));
        r.setLenient(true);
        return r;
    }

    private InputStream open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept-Encoding", "gzip");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) throw new IOException("Server answered HTTP " + code + ". Check your login.");
        InputStream in = conn.getInputStream();
        if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) in = new GZIPInputStream(in);
        return in;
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
            return acct.base() + "/timeshift/" + enc(acct.user) + "/" + enc(acct.pass)
                    + "/" + durationMin + "/" + start + "/" + it.id + ".ts";
        } catch (Exception e) { return ""; }
    }

    static final class Prog {
        String title = "", desc = "";
        long start, end;
    }

    /** EPG listings (now + upcoming, and recent past for catch-up). */
    java.util.List<Prog> epg(String streamId, int limit) {
        java.util.List<Prog> out = new ArrayList<>();
        try {
            String url = apiUrl("get_short_epg") + "&stream_id=" + enc(streamId)
                    + "&limit=" + limit;
            try (JsonReader r = reader(url)) {
                r.beginObject();
                while (r.hasNext()) {
                    if (!r.nextName().equals("epg_listings")) { r.skipValue(); continue; }
                    r.beginArray();
                    while (r.hasNext()) {
                        Prog p = new Prog();
                        r.beginObject();
                        while (r.hasNext()) {
                            String k = r.nextName();
                            String v = str(r);
                            switch (k) {
                                case "title": p.title = b64(v); break;
                                case "description": p.desc = b64(v); break;
                                case "start_timestamp":
                                    try { p.start = Long.parseLong(v) * 1000L; } catch (Exception ignored) { }
                                    break;
                                case "stop_timestamp":
                                    try { p.end = Long.parseLong(v) * 1000L; } catch (Exception ignored) { }
                                    break;
                            }
                        }
                        r.endObject();
                        out.add(p);
                    }
                    r.endArray();
                }
                r.endObject();
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static String b64(String v) {
        try { return new String(Base64.decode(v, Base64.DEFAULT), StandardCharsets.UTF_8); }
        catch (Exception e) { return v; }
    }
}
