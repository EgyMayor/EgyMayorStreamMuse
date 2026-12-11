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

    Catalogue load() throws Exception {
        Catalogue c = new Catalogue();
        if (acct.isM3u()) { loadM3u(c); return c; }
        auth(c);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            jobs.add(pool.submit(() -> { readCats(apiUrl("get_live_categories"), c.liveCats); return null; }));
            jobs.add(pool.submit(() -> { readCats(apiUrl("get_vod_categories"), c.vodCats); return null; }));
            jobs.add(pool.submit(() -> { readCats(apiUrl("get_series_categories"), c.serCats); return null; }));
            jobs.add(pool.submit(() -> { readStreams(apiUrl("get_live_streams"), 0, c.live); return null; }));
            jobs.add(pool.submit(() -> { readStreams(apiUrl("get_vod_streams"), 1, c.vod); return null; }));
            jobs.add(pool.submit(() -> { readStreams(apiUrl("get_series"), 2, c.series); return null; }));
            for (Future<?> j : jobs) j.get();
        } finally { pool.shutdown(); }
        countCats(c.liveCats, c.live); countCats(c.vodCats, c.vod); countCats(c.serCats, c.series);
        return c;
    }

    private static void countCats(List<Cat> cats, List<Item> items) {
        java.util.HashMap<String, Integer> n = new java.util.HashMap<>();
        for (Item it : items) n.merge(it.cat, 1, Integer::sum);
        for (Cat cat : cats) cat.count = n.getOrDefault(cat.id, 0);
    }

    private void auth(Catalogue c) throws Exception {
        try (JsonReader r = reader(apiUrl(null))) {
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                if (name.equals("user_info")) {
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        String v = str(r);
                        if (k.equals("status")) c.status = v;
                        else if (k.equals("exp_date") && v.length() > 0 && !v.equals("null")) {
                            try {
                                long ts = Long.parseLong(v) * 1000L;
                                c.expiry = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ts));
                            } catch (Exception ignored) { }
                        } else if (k.equals("max_connections")) c.connections = v;
                        else if (k.equals("active_cons") && v.length() > 0)
                            c.connections = v + " / " + c.connections;
                    }
                    r.endObject();
                } else r.skipValue();
            }
            r.endObject();
        }
        if (c.status.length() > 0 && !c.status.equalsIgnoreCase("Active"))
            throw new IOException("Account status: " + c.status);
    }

    private void readCats(String url, List<Cat> out) throws Exception {
        try (JsonReader r = reader(url)) {
            r.beginArray();
            while (r.hasNext()) {
                Cat cat = new Cat();
                r.beginObject();
                while (r.hasNext()) {
                    String k = r.nextName();
                    if (k.equals("category_id")) cat.id = str(r);
                    else if (k.equals("category_name")) cat.name = str(r);
                    else r.skipValue();
                }
                r.endObject();
                out.add(cat);
            }
            r.endArray();
        }
    }

    private void readStreams(String url, int kind, List<Item> out) throws Exception {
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
                if (it.id.length() > 0 && it.name.length() > 0) out.add(it);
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

    private void loadM3u(Catalogue c) throws Exception {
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
                    Cat cat = cats.get(it.kind + group);
                    if (cat == null) {
                        cat = new Cat(); cat.id = group; cat.name = group;
                        cats.put(it.kind + group, cat);
                        (it.kind == 0 ? c.liveCats : it.kind == 1 ? c.vodCats : c.serCats).add(cat);
                    }
                    it.cat = group;
                    (it.kind == 0 ? c.live : it.kind == 1 ? c.vod : c.series).add(it);
                    name = ""; logo = "";
                }
            }
        }
        countCats(c.liveCats, c.live); countCats(c.vodCats, c.vod); countCats(c.serCats, c.series);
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
