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

    /** Parse + validate a decrypted list. Junk entries
     *  are dropped, provider order preserved: a group
     *  needs a non-empty id (first of a duplicated id
     *  wins) and at least one usable http(s) URL;
     *  duplicate URLs inside a group collapse. */
    private static List<Group> parse(String json, int[] verOut) {
        List<Group> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            if (verOut != null)
                verOut[0] = Math.max(0, root.optInt("version", 0));
            JSONArray gs = root.optJSONArray("groups");
            if (gs != null) for (int i = 0; i < gs.length(); i++) {
                JSONObject o = gs.optJSONObject(i);
                if (o == null) continue;
                Group g = new Group();
                g.id = o.optString("id").trim();
                g.name = o.optString("name", g.id).trim();
                if (g.id.isEmpty()) continue;
                boolean dupId = false;
                for (Group seen : out)
                    if (seen.id.equalsIgnoreCase(g.id)) dupId = true;
                if (dupId) continue;
                JSONArray us = o.optJSONArray("urls");
                if (us != null) for (int j = 0; j < us.length(); j++) {
                    String u = us.optString(j, "").trim();
                    if (UpdateLogic.usableServerUrl(u)
                            && !g.urls.contains(u)) g.urls.add(u);
                }
                if (!g.urls.isEmpty()) out.add(g);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("servers", Context.MODE_PRIVATE);
    }

    /** Cached/bundled groups, instant. Bundled blob
     *  injected at build. A corrupt cached blob (bad
     *  decrypt, junk JSON, empty groups) falls back to
     *  the bundled list and the bad cache entry is
     *  dropped, so one corrupt write cannot blank the
     *  built-in servers for the whole process (or every
     *  launch). A total failure is NOT cached: the next
     *  call retries, and checkRemote can still heal it. */
    static synchronized List<Group> groups(Context ctx) {
        if (cache != null && !cache.isEmpty()) return cache;
        String enc = prefs(ctx).getString("enc", "");
        boolean fromCache = enc != null && !enc.isEmpty();
        if (!fromCache) enc = BUNDLED;
        try {
            int[] v = {0};
            List<Group> parsed = parse(decrypt(enc), v);
            if (!parsed.isEmpty()) {
                cache = parsed; cacheVersion = v[0];
                return cache;
            }
        } catch (Exception ignored) { }
        if (fromCache) {
            // Corrupt cache: drop it, use bundled. The
            // remote check re-fetches a newer list because
            // cacheVersion falls back to the bundled one.
            try { prefs(ctx).edit().remove("enc").apply(); }
            catch (Exception ignored) { }
            try {
                int[] v = {0};
                List<Group> parsed = parse(decrypt(BUNDLED), v);
                if (!parsed.isEmpty()) {
                    cache = parsed; cacheVersion = v[0];
                    return cache;
                }
            } catch (Exception ignored) { }
        }
        return new ArrayList<>();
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
                String cur = "https://raw.githubusercontent.com/"
                        + "EgyMayor/EgyMayorStreamMuse/main/servers.enc?t="
                        + System.currentTimeMillis();
                HttpURLConnection c = null;
                // Manual redirects pinned to the one host:
                // the blob has no MAC (format decision
                // pending), so a redirect must never swap
                // in a list from another host.
                for (int hop = 0; ; hop++) {
                    URL url = new URL(cur);
                    if (!"https".equalsIgnoreCase(url.getProtocol())
                            || !"raw.githubusercontent.com"
                                    .equalsIgnoreCase(url.getHost()))
                        return;
                    c = (HttpURLConnection) url.openConnection();
                    c.setConnectTimeout(6000); c.setReadTimeout(6000);
                    c.setInstanceFollowRedirects(false);
                    int code = c.getResponseCode();
                    if (code == 301 || code == 302 || code == 303
                            || code == 307 || code == 308) {
                        String loc = c.getHeaderField("Location");
                        c.disconnect();
                        if (loc == null || hop >= 5) return;
                        cur = new URL(url, loc).toString();
                        continue;
                    }
                    if (code != 200) { c.disconnect(); return; }
                    break;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(c.getInputStream(),
                                StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192]; int n;
                    while ((n = r.read(buf)) > 0) {
                        sb.append(buf, 0, n);
                        if (sb.length() > 262144) return;
                    }
                } finally { c.disconnect(); }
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

    /** Match an existing account to a built-in group.
     *  Primary: EXACT server identity (host + effective
     *  port + path). Host-only matching could claim a
     *  custom account on the same host (other port/path,
     *  another panel) for a built-in group and hide its
     *  real server in Edit. If the exact URL belongs to
     *  more than one group the match is ambiguous: return
     *  null (custom, masked) rather than guess.
     *  Fallback: account name (N, H, U2, MH...) for an
     *  old-app account whose URL has rotated out of the
     *  list -- but only when its host is not a known
     *  built-in host at all; a known host with a
     *  non-matching port/path is a different server. */
    static Group groupFor(Context ctx, Account a) {
        if (a == null || a.isM3u()) return null;
        String base = "";
        try { base = a.base(); } catch (Exception ignored) { }
        Group exact = null;
        boolean ambiguous = false, knownHost = false;
        for (Group g : groups(ctx)) {
            for (String u : g.urls) {
                if (!base.isEmpty()
                        && UpdateLogic.sameServerUrl(base, u)) {
                    if (exact != null && exact != g) ambiguous = true;
                    exact = g;
                } else if (!base.isEmpty()
                        && UpdateLogic.sameHost(base, u)) {
                    knownHost = true;
                }
            }
        }
        if (ambiguous) return null;
        if (exact != null) return exact;
        if (knownHost) return null;
        String nm = a.name == null ? "" : a.name.trim().toUpperCase();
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
     *  Short names, IPs and single-label hosts are masked
     *  fully. Pure logic in UpdateLogic.maskUrl (tested);
     *  path/query/userinfo are never shown. */
    static String mask(String url) {
        return UpdateLogic.maskUrl(url);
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
            if (!UpdateLogic.hasHttpScheme(b)) b = "http://" + b;
            String cur = b + "/player_api.php?username="
                    + URLEncoder.encode(user, "UTF-8") + "&password="
                    + URLEncoder.encode(pass, "UTF-8");
            int code = -1;
            // Manual redirects, same host only: the probe
            // URL carries the credentials in its query, and
            // auto-follow would forward them cross-host.
            // http -> https upgrade on the same host (the
            // Cloudflare panel case) still works.
            for (int hop = 0; ; hop++) {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", "EgyMayorStreamMuse/0.1 (Android)");
                code = c.getResponseCode();
                if (code != 301 && code != 302 && code != 303
                        && code != 307 && code != 308) break;
                String loc = c.getHeaderField("Location");
                String next = null;
                if (loc != null && hop < 5) {
                    try { next = new URL(new URL(cur), loc).toString(); }
                    catch (Exception ignored) { }
                }
                c.disconnect(); c = null;
                if (next == null || !UpdateLogic.redirectAllowed(
                        cur, next, true)) {
                    pr.ms = -3; // refused hop: final, no retry
                    return pr;
                }
                cur = next;
            }
            if (code != 200) {
                // 401/403 (and other 4xx) are final; 408/429/5xx
                // may pass on the one retry.
                pr.ms = UpdateLogic.probeHttpClass(code);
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
            boolean authOk = ui != null && (ui.optInt("auth", 0) == 1
                    || "1".equals(ui.optString("auth", "")));
            // Auth refused in a 200 body is final, like 401/403.
            // (No user_info at all may be a transient error page.)
            int cls = UpdateLogic.probeAuthClass(ui != null, authOk,
                    ui == null ? "" : ui.optString("status", ""));
            if (cls == -3 || cls == -1) { pr.ms = cls; return pr; }
            pr.status = ui.optString("status", "");
            String exp = ui.optString("exp_date", "");
            try {
                long ts = Long.parseLong(exp) * 1000L;
                if (ts > 0) pr.expiry = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd", java.util.Locale.US)
                        .format(new java.util.Date(ts));
            } catch (Exception ignored) { }
            if (cls == -2) { pr.ms = -2; return pr; }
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
