package com.egymayor.muse;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Built-in server groups (H/X/MH/N/O/U), encrypted remote list.
 *  servers.enc on GitHub is AES-256-CBC ciphertext; URLs are never
 *  shown in UI/report/export (masked). Every launch: silent fetch,
 *  newer version replaces cache; offline uses cache/bundled. */
final class Servers {
    private Servers() { }

    static final class Group {
        String id = "", name = "";
        List<String> urls = new ArrayList<>();
    }

    private static List<Group> cache;
    private static int cacheVersion;

    private static byte[] key() throws Exception {
        String p = "Egy" + "Mayor" + "-srv-" + "2026" + "-x9q";
        return MessageDigest.getInstance("SHA-256")
                .digest(p.getBytes(StandardCharsets.UTF_8));
    }

    static String decrypt(String b64) throws Exception {
        byte[] raw = Base64.decode(b64.trim(), Base64.DEFAULT);
        if (raw.length < 32)
            throw new IllegalArgumentException("servers payload too short");
        byte[] iv = new byte[16];
        System.arraycopy(raw, 0, iv, 0, 16);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"),
                new IvParameterSpec(iv));
        return new String(c.doFinal(raw, 16, raw.length - 16),
                StandardCharsets.UTF_8);
    }

    private static List<Group> parse(String json, int[] verOut) {
        List<Group> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            if (verOut != null) verOut[0] = root.optInt("version", 0);
            JSONArray gs = root.optJSONArray("groups");
            if (gs != null) for (int i = 0; i < gs.length(); i++) {
                JSONObject o = gs.optJSONObject(i);
                if (o == null) continue;
                Group g = new Group();
                g.id = o.optString("id"); g.name = o.optString("name", g.id);
                JSONArray us = o.optJSONArray("urls");
                if (us != null) for (int j = 0; j < us.length(); j++) {
                    String u = us.optString(j, "");
                    if (!u.isEmpty()) g.urls.add(u);
                }
                if (!g.urls.isEmpty()) out.add(g);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("servers", Context.MODE_PRIVATE);
    }

    /** Cached/bundled groups, instant. Bundled blob injected at build. */
    static synchronized List<Group> groups(Context ctx) {
        if (cache != null) return cache;
        String enc = prefs(ctx).getString("enc", "");
        if (enc == null || enc.isEmpty()) enc = BUNDLED;
        try {
            int[] v = {0};
            cache = parse(decrypt(enc), v);
            cacheVersion = v[0];
        } catch (Exception e) { cache = new ArrayList<>(); }
        return cache;
    }

    /** Every-launch silent check for a newer encrypted list. */
    static void checkRemote(Context ctx) {
        new Thread(() -> {
            try {
                // Silent list check yields to a starting/
                // fullscreen stream, capped 30s: the bundled/
                // cached list already works, this only
                // refreshes it and must not steal bandwidth
                // from playback at launch.
                try {
                    Learn.awaitStreamYield(30_000, null);
                } catch (InterruptedException ignored) { }
                groups(ctx);
                URL url = new URL("https://raw.githubusercontent.com/"
                        + "EgyMayor/EgyMayorStreamMuse/main/servers.enc?t="
                        + System.currentTimeMillis());
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(6000); c.setReadTimeout(6000);
                if (c.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(c.getInputStream(),
                                StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                int[] v = {0};
                List<Group> fresh = parse(decrypt(sb.toString()), v);
                if (!fresh.isEmpty() && v[0] > cacheVersion) {
                    prefs(ctx).edit().putString("enc", sb.toString()).apply();
                    synchronized (Servers.class) {
                        cache = fresh; cacheVersion = v[0];
                    }
                }
            } catch (Exception ignored) { }
        }, "servers-check").start();
    }

    /** Match an existing account to a built-in group by its
     *  saved server URL, or by name (N, H, U2, MH...). */
    static Group groupFor(Context ctx, Account a) {
        if (a == null || a.isM3u()) return null;
        String host = "";
        try { host = new URL(a.base()).getHost().toLowerCase(); }
        catch (Exception ignored) { }
        String nm = a.name == null ? "" : a.name.trim().toUpperCase();
        for (Group g : groups(ctx)) {
            for (String u : g.urls) {
                try {
                    if (!host.isEmpty() && host.equals(
                            new URL(u).getHost().toLowerCase()))
                        return g;
                } catch (Exception ignored) { }
            }
        }
        for (Group g : groups(ctx)) {
            String id = g.id.toUpperCase();
            if (NameLogic.isVariant(nm, id)
                    || nm.startsWith(id + " ") || nm.startsWith(id + "-"))
                return g;
        }
        return null;
    }

    static String displayName(Group g) { return g.id; }

    /** Partial URL, middle masked, no http: pro****.shop.
     *  Short names and IPs are masked fully: "ab****.com"
     *  and "1.2****.4" gave the whole host away. */
    static String mask(String url) {
        try {
            URL u = new URL(url.startsWith("http") ? url : "http://" + url);
            String h = u.getHost();
            String port = u.getPort() > 0 && u.getPort() != 80
                    ? ":" + u.getPort() : "";
            if (h == null || h.isEmpty()) return "****" + port;
            if (h.matches("\\d{1,3}(\\.\\d{1,3}){3}")
                    || h.contains(":")) // IPv4 / IPv6 literal
                return "****" + port;
            int dot = h.lastIndexOf('.');
            String name = dot > 0 ? h.substring(0, dot) : h;
            String tld = dot > 0 ? h.substring(dot) : "";
            // Reveal scales with the FIRST label's length,
            // never most of it (ab.example.com must not show
            // "ab."): <=3 chars nothing, 4-6 one, longer three.
            int firstDot = name.indexOf('.');
            String first = firstDot > 0
                    ? name.substring(0, firstDot) : name;
            String head = first.length() <= 3 ? ""
                    : first.length() <= 6 ? first.substring(0, 1)
                    : first.substring(0, 3);
            return head + "****" + tld + port;
        } catch (Exception e) { return "****"; }
    }

    /** Fastest URL in group, probed one by one (Ahmed:
     *  never parallel). {url, ms, status, expiry}; url null when none accepted,
     *  status/expiry from the last parsed auth (Expired must
     *  be sayable at login, not "check username/password"). */
    static String[] fastest(Group g, String user, String pass) {
        String best = null; long bestMs = Long.MAX_VALUE;
        String status = "", expiry = "";
        for (String u : g.urls) {
            Probe pr = probeInfo(u, user, pass);
            if (!pr.status.isEmpty()) {
                status = pr.status; expiry = pr.expiry;
            }
            if (pr.ms >= 0 && pr.ms < bestMs) {
                bestMs = pr.ms; best = u;
            }
        }
        return new String[]{best,
                best == null ? "-1" : String.valueOf(bestMs),
                status, expiry};
    }

    static final class Probe {
        long ms = -1;
        String status = "", expiry = "";
    }

    /** Auth probe one URL; ms if login active, else -1 (-2 =
     *  inactive account). Sequential use only (accounts are
     *  usually 1 connection). One retry, transient failures
     *  only: a 401/403/auth-refused answer will not change
     *  0s later, and re-probing it doubles the wait (and can
     *  trip provider rate limits) for every dead URL. */
    static long probe(String base, String user, String pass) {
        return probeInfo(base, user, pass).ms;
    }

    static Probe probeInfo(String base, String user, String pass) {
        Probe pr = probeOnce(base, user, pass);
        if (pr.ms == -1) pr = probeOnce(base, user, pass);
        if (pr.ms == -3) pr.ms = -1; // permanent, internal
        return pr;
    }

    /** ms, -1 transient (retry), -2 inactive, -3 permanent. */
    private static Probe probeOnce(String base, String user, String pass) {
        Probe pr = new Probe();
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        boolean drained = false;
        try {
            String b = base.trim();
            while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
            if (!b.startsWith("http")) b = "http://" + b;
            URL url = new URL(b + "/player_api.php?username="
                    + URLEncoder.encode(user, "UTF-8") + "&password="
                    + URLEncoder.encode(pass, "UTF-8"));
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(8000); c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "EgyMayorStreamMuse/0.1 (Android)");
            int code = c.getResponseCode();
            if (code != 200) {
                // 401/403 (and other 4xx) are final; 408/429/5xx
                // may pass on the one retry.
                pr.ms = code == 408 || code == 429 || code >= 500
                        ? -1 : -3;
                return pr;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(),
                            StandardCharsets.UTF_8))) {
                char[] buf = new char[4096]; int n;
                while ((n = r.read(buf)) > 0 && sb.length() < 65536)
                    sb.append(buf, 0, n);
                drained = sb.length() < 65536;
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONObject ui = root.optJSONObject("user_info");
            // Auth refused in a 200 body is final, like 401/403.
            // (No user_info at all may be a transient error page.)
            if (ui != null && ui.optInt("auth", 0) != 1
                    && !"1".equals(ui.optString("auth", "")))
                { pr.ms = -3; return pr; }
            if (ui == null) { pr.ms = -1; return pr; }
            pr.status = ui.optString("status", "");
            String exp = ui.optString("exp_date", "");
            try {
                long ts = Long.parseLong(exp) * 1000L;
                if (ts > 0) pr.expiry = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd", java.util.Locale.US)
                        .format(new java.util.Date(ts));
            } catch (Exception ignored) { }
            if (!pr.status.isEmpty()
                    && !"Active".equalsIgnoreCase(pr.status)) {
                pr.ms = -2; return pr;
            }
            pr.ms = System.currentTimeMillis() - t0;
            return pr;
        } catch (java.net.MalformedURLException
                | IllegalArgumentException e) {
            pr.ms = -3; return pr; // bad URL, no retry
        } catch (Exception e) { pr.ms = -1; return pr; }
        // Fully-read body: keep alive for the one retry /
        // repeat probes of the same host. Unread: disconnect.
        finally { if (c != null && !drained) c.disconnect(); }
    }

    static final String BUNDLED = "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";
}
