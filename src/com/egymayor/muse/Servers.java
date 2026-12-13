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
            if (nm.equals(id) || nm.startsWith(id + "2")
                    || nm.startsWith(id + " ") || nm.startsWith(id + "-"))
                return g;
        }
        return null;
    }

    static String displayName(Group g) { return g.id; }

    /** Partial URL, middle masked, no http: pro****.shop */
    static String mask(String url) {
        try {
            URL u = new URL(url.startsWith("http") ? url : "http://" + url);
            String h = u.getHost();
            int dot = h.lastIndexOf('.');
            String name = dot > 0 ? h.substring(0, dot) : h;
            String tld = dot > 0 ? h.substring(dot) : "";
            String head = name.length() > 3 ? name.substring(0, 3) : name;
            return head + "****" + tld
                    + (u.getPort() > 0 && u.getPort() != 80
                            ? ":" + u.getPort() : "");
        } catch (Exception e) { return "****"; }
    }

    /** Fastest URL in group, probed one by one (Ahmed:
     *  never parallel). Returns {url, ms} or null. */
    static String[] fastest(Group g, String user, String pass) {
        String best = null; long bestMs = Long.MAX_VALUE;
        for (String u : g.urls) {
            long ms = probe(u, user, pass);
            if (ms >= 0 && ms < bestMs) { bestMs = ms; best = u; }
        }
        return best == null ? null
                : new String[]{best, String.valueOf(bestMs)};
    }

    /** Auth probe one URL; ms if login active, else -1. Sequential
     *  use only (accounts are usually 1 connection). */
    static long probe(String base, String user, String pass) {
        long ms = probeOnce(base, user, pass);
        if (ms == -1) ms = probeOnce(base, user, pass); // no wrong results
        return ms;
    }

    private static long probeOnce(String base, String user, String pass) {
        long t0 = System.currentTimeMillis();
        try {
            String b = base.trim();
            while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
            if (!b.startsWith("http")) b = "http://" + b;
            URL url = new URL(b + "/player_api.php?username="
                    + URLEncoder.encode(user, "UTF-8") + "&password="
                    + URLEncoder.encode(pass, "UTF-8"));
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(8000); c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "EgyMayorStreamMuse/0.1 (Android)");
            if (c.getResponseCode() != 200) return -1;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(),
                            StandardCharsets.UTF_8))) {
                char[] buf = new char[4096]; int n;
                while ((n = r.read(buf)) > 0 && sb.length() < 65536)
                    sb.append(buf, 0, n);
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONObject ui = root.optJSONObject("user_info");
            if (ui == null || (ui.optInt("auth", 0) != 1
                    && !"1".equals(ui.optString("auth", "")))) return -1;
            String st = ui.optString("status", "");
            if (!st.isEmpty() && !"Active".equalsIgnoreCase(st)) return -2;
            return System.currentTimeMillis() - t0;
        } catch (Exception e) { return -1; }
    }

    static final String BUNDLED = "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";
}
