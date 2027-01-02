package com.egymayor.muse;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.KeyPairGeneratorSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.x500.X500Principal;

/**
 * Local state. Account credentials are encrypted AES-GCM.
 * API 23+: key is a non-exportable AndroidKeyStore AES key.
 * API 21/22: KeyGenParameterSpec/KeyProperties do not exist
 * (referencing them crashed accounts with an Error), so a
 * random AES key is wrapped by an AndroidKeyStore RSA key
 * (KeyPairGeneratorSpec) and only the wrapped key is stored
 * — never plaintext credentials or a plaintext key.
 * Favourites/history/resume are plain sets loaded once into
 * memory and written through on change.
 */
final class Store {
    private static final String ALIAS = "egymayor_muse_vault";
    private static final String RSA_ALIAS = ALIAS + "_rsa";
    private final Context appCtx;
    private final SharedPreferences sp;
    // Episode->series links in their OWN prefs file: the
    // JSON can reach ~20k links, and every main-prefs apply()
    // (settings, resume, speeds) rewrote it with the file.
    private final SharedPreferences epSp;
    private volatile SecretKey legacyKey; // API 21/22 unwrapped
    // Insertion-ordered: favourites "Provider order" = added order,
    // "Newest added" = reverse. Synchronized: UI toggles while
    // background threads iterate snapshots.
    // STATIC + loaded once: Main and Player each build a Store,
    // and re-parsing both JSON sets on every player open was
    // zap cost. Shared also means a watched mark made in the
    // player is what Main rebinds on return (per-instance sets
    // went stale). Every mutation writes through (saveSet).
    private static final Set<String> FAVS =
            java.util.Collections.synchronizedSet(
                    new java.util.LinkedHashSet<>());
    private static final Set<String> WATCHED =
            java.util.Collections.synchronizedSet(
                    new java.util.LinkedHashSet<>());
    private static boolean setsLoaded;
    // Bumped on every favourites mutation (shared static):
    // Main compares on resume so a star toggled in the
    // player refreshes Favourites count/rows on Back,
    // instead of showing the removed item until refresh.
    private static volatile int favVersion;
    // Bumped on any row-content mutation (fav/resume/watched/
    // history): Main onResume rebinds visible rows only when
    // it moved, instead of every Back from fullscreen.
    private static volatile int rowVersion;
    int rowVersion() { return rowVersion; }
    final Set<String> favs = FAVS;
    final Set<String> watched = WATCHED;

    Store(Context ctx) {
        appCtx = ctx.getApplicationContext();
        sp = ctx.getSharedPreferences("muse", Context.MODE_PRIVATE);
        epSp = ctx.getSharedPreferences("muse_ep",
                Context.MODE_PRIVATE);
        // One-time move out of main prefs (see epSp). Copy
        // first, then remove: a crash between the two leaves
        // both copies and the next open removes the legacy
        // one, ep file winning.
        String legacyEp = null;
        try { legacyEp = sp.getString("ep_series", null); }
        catch (Exception ignored) { }
        if (legacyEp != null) {
            if (!epSp.contains("ep_series"))
                epSp.edit().putString("ep_series", legacyEp)
                        .apply();
            sp.edit().remove("ep_series").apply();
        }
        // Parental PIN/category lock removed: purge old data so
        // previously locked categories are visible again. Hidden
        // categories (hidden_cats) are kept. Once only: the scan
        // copies the whole prefs map (getAll), and Store is built
        // on every Main/Player open. Nothing can re-create lock
        // data (backup import excludes lock_*).
        if (!safeBoolPref("pin_purged_v84", false)) {
            android.content.SharedPreferences.Editor e = sp.edit()
                    .remove("pin_hash")
                    .putBoolean("pin_purged_v84", true);
            for (String k : sp.getAll().keySet())
                if (k.startsWith("set_lock_")) e.remove(k);
            e.apply();
        }
        // v0.9.33: default aspect is Fill (Ahmed). One-time: set
        // the stored default to Fill on first run of this version
        // so existing installs switch too; afterwards any Fit
        // picked in Settings/player persists untouched.
        if (AspectLogic.migrateToFill(
                safeBoolPref("set_aspect_fill_v33", false))) {
            sp.edit().putString("set_aspect", AspectLogic.FILL)
                    .putBoolean("set_aspect_fill_v33", true).apply();
        }
        resetBadSettingsOnUpdate(ctx);
        synchronized (Store.class) {
            if (!setsLoaded) {
                loadSet("favs", favs);
                loadSet("watched", watched);
                setsLoaded = true;
            }
        }
    }

    /** Once per update (versionCode increase): drop only
     *  bad/stale machine-written playback state (see
     *  StartLogic.isBadSettingKey). Accounts, favourites,
     *  history, resume and explicit user settings are
     *  never touched. Marker is a plain prefs key, not
     *  set_*, so backup export/import cannot move it. */
    private static volatile int cachedVersionCode = -1;

    private void resetBadSettingsOnUpdate(Context ctx) {
        // PackageManager IPC per Store build (Main + every
        // player open); the version cannot change in-process.
        int current = cachedVersionCode;
        if (current < 0) {
            current = 0;
            try {
                android.content.pm.PackageInfo pi = ctx
                        .getPackageManager().getPackageInfo(
                                ctx.getPackageName(), 0);
                current = (int) (Build.VERSION.SDK_INT >= 28
                        ? pi.getLongVersionCode() : pi.versionCode);
            } catch (Throwable ignored) { }
            // Only cache a real version: a transient failure
            // must retry on the next Store, not skip the
            // update reset for the whole process.
            if (current > 0) cachedVersionCode = current;
        }
        if (current <= 0) return;
        int stored = 0;
        try {
            stored = sp.getInt("bad_settings_reset_version", 0);
        } catch (Throwable ignored) { }
        if (!StartLogic.shouldResetBadSettings(stored, current))
            return;
        android.content.SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet())
            if (StartLogic.isBadSettingKey(k, stored))
                e.remove(k);
        e.putInt("bad_settings_reset_version", current);
        e.apply();
    }

    private void loadSet(String k, Set<String> out) {
        try {
            JSONArray a = new JSONArray(sp.getString(k, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (Exception ignored) { }
    }

    private void saveSet(String k, Set<String> in) {
        JSONArray a = new JSONArray();
        synchronized (in) { for (String s : in) a.put(s); }
        sp.edit().putString(k, a.toString()).apply();
    }

    /** Snapshot under the set lock: iterating the synchronized
     *  set (or copying it) unlocked can throw CME when the UI
     *  toggles a favourite during a background search/export. */
    java.util.List<String> favsSnapshot() {
        synchronized (favs) { return new java.util.ArrayList<>(favs); }
    }

    boolean toggleFav(String key) {
        boolean now = !favs.contains(key);
        if (now) favs.add(key); else favs.remove(key);
        favVersion++; rowVersion++;
        saveSet("favs", favs);
        return now;
    }

    /** Set one favourite state; no-op (no write/version
     *  bump) when already in that state. */
    void setFav(String key, boolean favourite) {
        if (key == null || key.isEmpty()) return;
        boolean changed = favourite
                ? favs.add(key) : favs.remove(key);
        if (!changed) return;
        favVersion++; rowVersion++;
        saveSet("favs", favs);
    }

    int favVersion() { return favVersion; }

    // Resume/duration bind cache: every poster/row bind did
    // two prefs lookups with a fresh "pos_"+key string.
    // Static (Main + Player Stores share it, so a point saved
    // in the player is what Main binds on Back); entries are
    // replaced whole, never mutated, and every write path
    // below (setResume/markWatched/remove/clear) updates it.
    private static final java.util.Map<String, long[]>
            RESUME_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private long[] resumeEntry(String key) {
        long[] e = RESUME_CACHE.get(key);
        if (e != null) return e;
        e = new long[]{sp.getLong("pos_" + key, 0),
                sp.getLong("dur_" + key, 0)};
        if (RESUME_CACHE.size() > 5000) RESUME_CACHE.clear();
        RESUME_CACHE.put(key, e);
        return e;
    }

    long resume(String key) {
        return key == null ? 0 : resumeEntry(key)[0];
    }

    /** Stored duration (ms) for progress %, 0 = unknown. */
    long duration(String key) {
        return key == null ? 0 : resumeEntry(key)[1];
    }

    void setResume(String key, long pos, long dur) {
        // Broken vendor timestamps (92:28:44 pos = dur on an
        // unparseable MKV) must not mark watched, wipe the
        // Continue point, or store an absurd duration the
        // next open resumes against. Keep the stored point.
        dur = StartLogic.saneDurationMs(dur, false);
        if (pos > StartLogic.MAX_VOD_MS) {
            if (dur > 0) {
                sp.edit().putLong("dur_" + key, dur).apply();
                RESUME_CACHE.put(key,
                        new long[]{resumeEntry(key)[0], dur});
            }
            return;
        }
        SharedPreferences.Editor e = sp.edit();
        boolean watchedNow = dur > 0 && pos * 10 >= dur * 9;
        long storedPos = resumeStoredPos(pos, dur);
        if (storedPos > 0)
            e.putLong("pos_" + key, pos);
        else e.remove("pos_" + key);
        if (dur > 0) e.putLong("dur_" + key, dur);
        e.apply();
        RESUME_CACHE.put(key, new long[]{storedPos,
                dur > 0 ? dur : resumeEntry(key)[1]});
        rowVersion++;
        // Watched mark only, no pos_ removal (markWatched
        // removes it — that is for true end-of-media). After
        // the editor above, as before.
        if (watchedNow && watched.add(key))
            saveSet("watched", watched);
    }

    /** Resume point to store, or 0 for "no point" (near the
     *  start, or near the end where restarting is right).
     *  Resume from 10 s for everything (Ahmed: episodes showed
     *  no continue mark — the old 120 s floor meant a short
     *  watch stored nothing); >=90% marks watched (caller) but
     *  must NOT delete the point before dur-60s: 90% of a 2h
     *  movie still has 12 min left. Those fixed 10s/60s edges
     *  made every clip under ~70s unstorable (pos>10s and
     *  pos<dur-60s cannot both hold), so each edge is capped
     *  at 10% of the duration: long VOD/Quran keep exactly
     *  10s/60s, a 30s clip stores its middle (3s..27s).
     *  Unknown duration keeps the plain 10s start edge. */
    static long resumeStoredPos(long pos, long dur) {
        if (pos <= 0) return 0;
        long startEdge = dur > 0
                ? Math.min(10_000L, dur / 10) : 10_000L;
        if (pos <= startEdge) return 0;
        if (dur > 0) {
            long endEdge = Math.min(60_000L, dur / 10);
            if (pos >= dur - endEdge) return 0;
        }
        return pos;
    }

    /** Finished: watched check + no resume point. Called on true
     *  end-of-media too, where duration is often unknown (the
     *  old 90%-of-known-duration rule left watched count at 0). */
    void markWatched(String key) {
        if (key == null || key.isEmpty()) return;
        rowVersion++;
        if (watched.add(key)) saveSet("watched", watched);
        if (sp.contains("pos_" + key))
            sp.edit().remove("pos_" + key).apply();
        long[] e = RESUME_CACHE.get(key);
        if (e != null)
            RESUME_CACHE.put(key, new long[]{0, e[1]});
    }

    // ---- Episode -> series link (poster resume/watched marks) ----
    // Episodes (kind 3) carry no series id, so opening a series
    // records which episode keys belong to it. One JSON object
    // in its own prefs file (epSp), loaded once into a STATIC
    // cache: Main and Player Stores used to parse it separately
    // and could overwrite each other's links.
    private static final Object EP_LOCK = new Object();
    private static java.util.Map<String, String> epSeriesCache;

    private java.util.Map<String, String> epSeries() {
        synchronized (EP_LOCK) {
            if (epSeriesCache != null) return epSeriesCache;
            java.util.Map<String, String> m =
                    new java.util.HashMap<>();
            try {
                JSONObject o = new JSONObject(
                        epSp.getString("ep_series", "{}"));
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    m.put(k, o.optString(k));
                }
            } catch (Exception ignored) { }
            epSeriesCache = m;
            return m;
        }
    }

    void linkEpisodes(String seriesKey,
            java.util.Collection<String> epKeys) {
        if (seriesKey == null || epKeys == null) return;
        synchronized (EP_LOCK) {
            java.util.Map<String, String> m = epSeries();
            boolean changed = false;
            for (String k : epKeys)
                if (!seriesKey.equals(m.put(k, seriesKey)))
                    changed = true;
            if (!changed) return;
            // Cap: a few hundred series is plenty; drop oldest
            // links wholesale rather than growing without bound.
            if (m.size() > 20000) m.clear();
            try {
                JSONObject o = new JSONObject();
                for (java.util.Map.Entry<String, String> e
                        : m.entrySet())
                    o.put(e.getKey(), e.getValue());
                epSp.edit().putString("ep_series", o.toString())
                        .apply();
            } catch (Exception ignored) { }
        }
    }

    /** Linked series key for an episode key, or "" if unknown. */
    String seriesKeyForEpisode(String epKey) {
        if (epKey == null) return "";
        synchronized (EP_LOCK) {
            String s = epSeries().get(epKey);
            return s == null ? "" : s;
        }
    }

    java.util.List<String> episodeKeysForSeries(String seriesKey) {
        java.util.List<String> out = new java.util.ArrayList<>();
        synchronized (EP_LOCK) {
            for (java.util.Map.Entry<String, String> e
                    : epSeries().entrySet())
                if (e.getValue().equals(seriesKey))
                    out.add(e.getKey());
        }
        return out;
    }

    // ---- Multiple accounts, encrypted as one JSON array ----
    // Blob-keyed cache (other app lesson): accounts() was
    // decrypting AES-GCM + re-opening KeyStore + JSON-parsing on
    // EVERY call (~40 sites, incl. twice per status refresh).
    // Static: blob-keyed, so cross-instance sharing can never
    // serve stale accounts, and a fresh Store (player open)
    // skips the AES-GCM decrypt + KeyStore open entirely.
    private static volatile String acctsCacheBlob;
    private static volatile java.util.List<Account> acctsCache;
    // Static cache needs a static lock: instance synchronized
    // let Main's and Player's Stores interleave blob/cache
    // writes and pair a new blob with the old account list.
    private static final Object ACCTS_LOCK = new Object();

    // Deep copies both ways: a shallow copy let callers mutate
    // cached Account objects (edit screen) without saving, and
    // let post-save mutation rewrite the cache behind the blob.
    private static Account copyAccount(Account a) {
        if (a == null) return null;
        Account c = new Account();
        c.id = a.id; c.name = a.name; c.server = a.server;
        c.user = a.user; c.pass = a.pass; c.m3u = a.m3u;
        return c;
    }

    private static java.util.List<Account> copyAccounts(
            java.util.List<Account> in) {
        java.util.List<Account> out = new java.util.ArrayList<>(
                in == null ? 0 : in.size());
        if (in != null)
            for (Account a : in) if (a != null) out.add(copyAccount(a));
        return out;
    }

    java.util.List<Account> accounts() {
        synchronized (ACCTS_LOCK) { return accountsLocked(); }
    }

    private java.util.List<Account> accountsLocked() {
        java.util.List<Account> out = new java.util.ArrayList<>();
        String enc = sp.getString("accts", null);
        if (enc != null && enc.equals(acctsCacheBlob)
                && acctsCache != null)
            return copyAccounts(acctsCache);
        if (enc != null) {
            // Throwable: API 21/22 keystore class errors are
            // Errors, and they escaped this catch and crashed.
            try {
                JSONArray arr = new JSONArray(decrypt(enc));
                for (int i = 0; i < arr.length(); i++) out.add(fromJson(arr.getJSONObject(i)));
                acctsCacheBlob = enc;
                acctsCache = copyAccounts(out);
                return out;
            } catch (Throwable ignored) { }
        }
        Account single = accountLegacy();
        if (single != null) { out.add(single); saveAccounts(out); }
        return out;
    }

    void saveAccounts(java.util.List<Account> list) {
        synchronized (ACCTS_LOCK) { saveAccountsLocked(list); }
    }

    private void saveAccountsLocked(java.util.List<Account> list) {
        try {
            // If the stored blob no longer decrypts (keystore reset),
            // keep a copy before overwriting it, never silently
            // destroy the only copy of the user's accounts.
            // Rotate, do not skip when a backup exists: the old
            // "only if absent" rule kept the FIRST dead blob
            // forever and discarded every newer one.
            String enc = sp.getString("accts", null);
            if (enc != null) {
                try { decrypt(enc); }
                catch (Throwable bad) {
                    String prev = sp.getString("accts_backup", null);
                    if (!enc.equals(prev)) {
                        SharedPreferences.Editor be = sp.edit()
                                .putString("accts_backup", enc);
                        if (prev != null)
                            be.putString("accts_backup2", prev);
                        be.apply();
                    }
                }
            }
            java.util.List<Account> copy = copyAccounts(list);
            JSONArray arr = new JSONArray();
            for (Account a : copy) arr.put(toJson(a));
            String blob = encrypt(arr.toString());
            sp.edit().putString("accts", blob).apply();
            acctsCacheBlob = blob;
            acctsCache = copy;
        } catch (Throwable ignored) { }
    }

    private static JSONObject toJson(Account a) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", a.id); o.put("name", a.name); o.put("server", a.server);
        o.put("user", a.user); o.put("pass", a.pass); o.put("m3u", a.m3u);
        return o;
    }

    private static Account fromJson(JSONObject o) {
        Account a = new Account();
        a.id = o.optString("id");
        if (a.id.length() == 0) a.id = newId();
        a.name = o.optString("name", "My account");
        a.server = o.optString("server"); a.user = o.optString("user");
        a.pass = o.optString("pass"); a.m3u = o.optString("m3u");
        return a;
    }

    static String newId() {
        return Long.toString(System.nanoTime(), 36)
                + Integer.toString((int) (Math.random() * 1_000_000), 36);
    }

    /** Add or replace (same server+user, or same m3u) an account. Returns it. */
    Account upsertAccount(Account a) {
        a.server = normalizeServer(a.server);
        if (a.name == null || a.name.trim().isEmpty())
            a.name = "My account";
        java.util.List<Account> list = accounts();
        for (Account e : list) {
            boolean same = sameAccountIdentity(a, e);
            if (same) {
                a.id = e.id;
                // Re-login/import must not erase a custom name.
                if (e.name != null && !e.name.isEmpty()
                        && ("My account".equals(a.name)
                            || NameLogic.sameStem(a.name, e.name)))
                    a.name = e.name;
                list.set(list.indexOf(e), a);
                saveAccounts(list);
                return a;
            }
        }
        if (a.id.length() == 0) a.id = newId();
        list.add(a); saveAccounts(list);
        return a;
    }

    /** Strip a pasted /player_api.php suffix and trailing slashes. */
    static String normalizeServer(String s) {
        if (s == null) return "";
        String v = s.trim();
        int q = v.indexOf('?');
        if (q > 0 && v.contains("player_api.php")) v = v.substring(0, q);
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        if (v.endsWith("/player_api.php"))
            v = v.substring(0, v.length() - "/player_api.php".length());
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    /** Canonical identity: same panel (host + effective
     *  port + path, scheme/case/default-port insensitive)
     *  and same user, or the same trimmed M3U locator.
     *  String equality missed http://HOST:80/ vs
     *  https://host spellings and duplicated the account. */
    static boolean sameAccountIdentity(Account a, Account e) {
        if (a == null || e == null) return false;
        if (a.isM3u() || e.isM3u())
            return a.isM3u() && e.isM3u()
                    && a.m3u.trim().equals(e.m3u.trim());
        String au = a.user == null ? "" : a.user.trim();
        String eu = e.user == null ? "" : e.user.trim();
        return au.equals(eu)
                && UpdateLogic.sameServerUrl(
                        normalizeServer(a.server),
                        normalizeServer(e.server));
    }

    /** Edit in place: same id, same position in the order.
     *  An edit that lands on ANOTHER account's identity
     *  merges into the edited account (the other row is
     *  removed) instead of leaving two accounts that are
     *  canonically the same server+user. */
    Account updateAccount(Account a) {
        a.server = normalizeServer(a.server);
        if (a.name == null || a.name.trim().isEmpty())
            a.name = "My account";
        java.util.List<Account> list = accounts();
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).id.equals(a.id)) {
                list.set(i, a);
                for (int j = list.size() - 1; j >= 0; j--)
                    if (j != i && sameAccountIdentity(
                            a, list.get(j)))
                        list.remove(j);
                saveAccounts(list); return a;
            }
        return upsertAccount(a);
    }

    /** Reorder up/down, persisted (JSON array order). */
    boolean moveAccount(String id, int dir) {
        java.util.List<Account> list = accounts();
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).id.equals(id)) {
                int j = i + (dir < 0 ? -1 : 1);
                if (j < 0 || j >= list.size()) return false;
                java.util.Collections.swap(list, i, j);
                saveAccounts(list);
                return true;
            }
        return false;
    }

    void removeAccount(String id) {
        java.util.List<Account> list = accounts();
        for (java.util.Iterator<Account> it = list.iterator();
                it.hasNext();) if (it.next().id.equals(id)) it.remove();
        saveAccounts(list);
        if (id.equals(activeId())) setActiveId(list.isEmpty() ? "" : list.get(0).id);
    }

    String activeId() {
        try {
            String v = sp.getString("active", "");
            return v == null ? "" : v;
        } catch (ClassCastException e) { return ""; }
    }
    void setActiveId(String id) { sp.edit().putString("active", id).apply(); }

    Account account() {
        java.util.List<Account> list = accounts();
        String id = activeId();
        for (Account a : list) if (a.id.equals(id)) return a;
        return list.isEmpty() ? null : list.get(0);
    }

    void saveAccount(Account a) { upsertAccount(a); setActiveId(a.id); }

    void clearAccount() {
        Account a = account();
        if (a != null) removeAccount(a.id);
        sp.edit().remove("acct").apply();
    }

    private Account accountLegacy() {
        String enc = sp.getString("acct", null);
        if (enc == null) return null;
        try { return fromJson(new JSONObject(decrypt(enc))); }
        catch (Throwable e) { return null; }
    }


    // Watch history: newest first, capped at 200 entries.
    static final class Hist {
        String key = "", name = ""; int kind; long at;
    }

    // Static like the accounts cache (blob-keyed): history()
    // runs on Continue/favourites binds and player zap.
    private static volatile String histCacheBlob;
    private static volatile java.util.List<Hist> histCache;
    // Guards blob/cache pairing only (parse stays outside):
    // unsynchronised publishes could pair a new blob with the
    // old list and serve it until the next save.
    private static final Object HIST_LOCK = new Object();
    java.util.List<Hist> history() {
        String blob = sp.getString("hist", "[]");
        java.util.List<Hist> seen;
        synchronized (HIST_LOCK) {
            if (blob.equals(histCacheBlob) && histCache != null)
                return new java.util.ArrayList<>(histCache);
            seen = histCache;
        }
        java.util.List<Hist> out = new java.util.ArrayList<>();
        try {
            JSONArray a = new JSONArray(blob);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Hist h = new Hist();
                h.key = o.optString("key"); h.name = o.optString("name");
                h.kind = o.optInt("kind"); h.at = o.optLong("at");
                out.add(h);
            }
        } catch (Exception ignored) { }
        synchronized (HIST_LOCK) {
            // A save that landed while parsing is newer: keep
            // it, do not overwrite it with this older parse.
            if (histCache == seen) {
                histCacheBlob = blob;
                histCache = new java.util.ArrayList<>(out);
            } else if (histCache != null) {
                return new java.util.ArrayList<>(histCache);
            }
        }
        return out;
    }

    void addHistory(String key, String name, int kind) {
        java.util.List<Hist> list = history();
        for (java.util.Iterator<Hist> it = list.iterator();
                it.hasNext();) if (it.next().key.equals(key)) it.remove();
        Hist h = new Hist();
        h.key = key; h.name = name; h.kind = kind; h.at = System.currentTimeMillis();
        list.add(0, h);
        rowVersion++;
        saveHistory(list);
    }

    private static final java.util.concurrent.ExecutorService HIST_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "history-io");
                t.setDaemon(true); return t;
            });

    void saveHistory(java.util.List<Hist> list) {
        // Cache first (callers read it back immediately), JSON +
        // prefs write off the main thread: zap must never wait on
        // serialising 200 history rows (external report 2026-12-13).
        final java.util.List<Hist> copy = new java.util.ArrayList<>(
                list.subList(0, Math.min(list.size(), 200)));
        synchronized (HIST_LOCK) { histCache = copy; }
        HIST_IO.execute(() -> saveHistoryNow(copy));
    }

    private void saveHistoryNow(java.util.List<Hist> list) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < Math.min(list.size(), 200); i++) {
            Hist h = list.get(i);
            JSONObject o = new JSONObject();
            try {
                o.put("key", h.key); o.put("name", h.name);
                o.put("kind", h.kind); o.put("at", h.at);
            } catch (Exception ignored) { }
            a.put(o);
        }
        String blob = a.toString();
        sp.edit().putString("hist", blob).apply();
        synchronized (HIST_LOCK) {
            // Only publish if no newer save already replaced
            // the cache while this write was queued/running.
            if (histCache == list) {
                histCacheBlob = blob;
                histCache = new java.util.ArrayList<>(
                        list.subList(0, Math.min(list.size(), 200)));
            }
        }
    }

    boolean inHistory(String key) {
        for (Hist h : history()) if (h.key.equals(key)) return true;
        return false;
    }

    /** Remove history + resume for every key; returns rows removed.
     *  A series needs this: Continue holds its EPISODES (kind 3),
     *  never the series row itself (kind 2), so removing only the
     *  series key removed nothing. */
    int removeHistoryKeys(java.util.Set<String> keys) {
        java.util.List<Hist> list = history();
        int removed = 0;
        for (java.util.Iterator<Hist> it = list.iterator(); it.hasNext();)
            if (keys.contains(it.next().key)) { it.remove(); removed++; }
        if (removed > 0) saveHistory(list);
        SharedPreferences.Editor e = sp.edit();
        for (String k : keys) {
            e.remove("pos_" + k); e.remove("dur_" + k);
            RESUME_CACHE.remove(k);
            watched.remove(k);
        }
        e.apply();
        saveSet("watched", watched);
        rowVersion++;
        return removed;
    }

    void mergeFavsWatched(java.util.Set<String> f, java.util.Set<String> w) {
        if (favs.addAll(f)) favVersion++;
        rowVersion++;
        watched.addAll(w);
        saveSet("favs", favs); saveSet("watched", watched);
    }

    // Cached: hiddenCats() runs on every list query build.
    // Copy out (callers iterate while unhiding), write through.
    private static volatile java.util.Set<String> hiddenCache;
    private static final Object HIDDEN_LOCK = new Object();

    java.util.Set<String> hiddenCats() {
        synchronized (HIDDEN_LOCK) {
            java.util.Set<String> hit = hiddenCache;
            if (hit == null) {
                hit = new java.util.HashSet<>(sp.getStringSet(
                        "hidden_cats", new java.util.HashSet<>()));
                hiddenCache = hit;
            }
            return new java.util.HashSet<>(hit);
        }
    }
    void setCatHidden(String catId, boolean hidden) {
        // Same lock as the loader: a background query-build
        // load must not publish the old set over this write.
        synchronized (HIDDEN_LOCK) {
            java.util.Set<String> s = hiddenCats();
            if (hidden) s.add(catId); else s.remove(catId);
            hiddenCache = new java.util.HashSet<>(s);
            sp.edit().putStringSet("hidden_cats", s).apply();
        }
    }

    void clearHistory() {
        // Also clear resume points + watched marks, or "cleared"
        // history still prompts to resume everywhere.
        SharedPreferences.Editor e = sp.edit().remove("hist");
        for (String k : sp.getAll().keySet())
            if (k.startsWith("pos_") || k.startsWith("dur_"))
                e.remove(k);
        e.apply();
        RESUME_CACHE.clear();
        synchronized (HIST_LOCK) {
            histCacheBlob = "[]";
            histCache = new java.util.ArrayList<>();
        }
        watched.clear();
        saveSet("watched", watched);
        rowVersion++;
    }
    void clearFavs() {
        if (!favs.isEmpty()) favVersion++;
        rowVersion++;
        favs.clear(); saveSet("favs", favs);
    }

    /**
     * Privacy fingerprint for history/favourites backup: identifies
     * the account in an exported file without server/user/pass/URL.
     * Xtream: SHA-256(normalisedServer|user), first 16 hex chars
     * (see BackupCrypto.fingerprint for the normalisation rules).
     * M3U accounts have no server+user pair, so the playlist locator
     * is hashed instead — otherwise every M3U account would share
     * one fingerprint and histories would cross-contaminate.
     */
    public static String fingerprint(Account a) {
        if (a == null) return "";
        return a.isM3u() ? BackupCrypto.fingerprintM3u(a.m3u)
                : BackupCrypto.fingerprint(a.server, a.user);
    }

    // ---- Settings ----
    // Crash-safe typed reads: a wrong-typed value already in
    // prefs (old backup import stored a Boolean under a string
    // key, a String under a boolean key) made getString/
    // getBoolean throw ClassCastException on every read.
    // Coerce what is unambiguous (number -> canonical string,
    // "true"/"false"/1/0 -> boolean), else the default. The
    // getAll() copy runs only on the wrong-type path, never
    // on a normal read.
    private Object rawPref(String key) {
        try { return sp.getAll().get(key); }
        catch (Exception e) { return null; }
    }

    private boolean safeBoolPref(String key, boolean def) {
        try { return sp.getBoolean(key, def); }
        catch (ClassCastException e) {
            Boolean b = coerceBoolSetting(rawPref(key));
            return b == null ? def : b;
        }
    }

    String setting(String k, String def) {
        try {
            String v = sp.getString("set_" + k, def);
            return v == null ? def : v;
        } catch (ClassCastException e) {
            String v = coerceStringSetting(rawPref("set_" + k));
            return v == null ? def : v;
        }
    }

    /** Boolean for a backup/import value, or null when the
     *  value cannot mean one (caller keeps the old value /
     *  default instead of storing a crash). */
    static Boolean coerceBoolSetting(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) {
            String s = ((String) v).trim();
            if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
            return null;
        }
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d == 1.0) return Boolean.TRUE;
            if (d == 0.0) return Boolean.FALSE;
        }
        return null;
    }

    /** String for a backup/import value, or null when storing
     *  it would poison a string setting (Boolean, map, list,
     *  NaN...). Numbers canonicalise: 4.0 -> "4" (grid_cols),
     *  0.5 -> "0.5" (brightness), never "45000.0". */
    static String coerceStringSetting(Object v) {
        if (v instanceof String) return (String) v;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d))
                return null;
            if (d == Math.rint(d)
                    && Math.abs(d) < 9.0e15)
                return Long.toString((long) d);
            return String.valueOf(v);
        }
        return null;
    }

    /** Poster network mode: "Off" / "Idle" (default) / "Always". */
    String posterMode() {
        String m = setting("poster_mode", "Idle");
        return "Off".equals(m) || "Always".equals(m) ? m : "Idle";
    }

    /** Persist poster mode and apply it live. */
    void setPosterMode(String m) {
        String v = "Off".equals(m) || "Always".equals(m) ? m : "Idle";
        setSetting("poster_mode", v);
        Posters.setMode(v);
    }
    void setSetting(String k, String v) {
        // No-op writes still rewrite the whole prefs file on
        // apply(); zap/preview re-save the same learned values.
        String key = "set_" + k;
        try {
            if (v == null ? !sp.contains(key)
                    : v.equals(sp.getString(key, null))) return;
        } catch (Exception ignored) { }
        sp.edit().putString(key, v).apply();
    }
    /** Many settings, ONE apply (saveUiState did ~20 separate
     *  applies in onPause, each rewriting the whole prefs file;
     *  QueuedWork could stall the pause transition). */
    void setSettings(java.util.Map<String, String> kv) {
        SharedPreferences.Editor e = null;
        for (java.util.Map.Entry<String, String> en : kv.entrySet()) {
            String key = "set_" + en.getKey();
            try {
                if (en.getValue() != null && en.getValue()
                        .equals(sp.getString(key, null))) continue;
            } catch (Exception ignored) { }
            if (e == null) e = sp.edit();
            e.putString(key, en.getValue());
        }
        if (e != null) e.apply();
    }
    /** Remove every setting whose key starts with prefix (migration). */
    void removeSettingsWithPrefix(String prefix) {
        android.content.SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet())
            if (k.startsWith("set_" + prefix)) e.remove(k);
        e.apply();
    }
    // Backup allowlist: user-chosen settings only. Device/
    // account-derived state never leaves or enters via a
    // backup file: learn_* (per-host/account learning),
    // resp_*/urlspeed_* (per-account/server speeds), ui_*
    // (screen/scroll/search state), lock_* (removed PIN),
    // quran_etag_*, migration flags, hint_shown.
    private static final java.util.Set<String> BACKUP_SETTINGS =
            new HashSet<>(java.util.Arrays.asList(
                    "afr", "aspect", "audio_lang", "boot_autostart",
                    "brightness", "buffer_cushion_ms",
                    "daily_update", "dashboard", "decoder",
                    "dedupe_titles",
                    "ext_player_label", "ext_player_pkg",
                    "layout", "live_preview",
                    "normalize",
                    "passthrough", "player_live", "player_movie",
                    "player_series", "poster_mode", "quran_cols",
                    "quran_quality", "quran_sort", "quran_view",
                    "resume_prompt", "sort", "speed", "text_lang",
                    "theme_colour", "tunneling", "ua",
                    "video_decoder",
                    // Apply-to-all / per-section player choice
                    // and UI size are user settings: a backup
                    // that dropped them silently reset them.
                    "engine_all", "ui_size"));

    // The boolean-typed backup settings (every other
    // allowlisted key, incl. view_*/grid_cols_*, is a string
    // setting). Import must store each key in its real type:
    // a Boolean under a string key (or the reverse) crashed
    // every later getter with ClassCastException.
    private static final java.util.Set<String> BOOLEAN_SETTINGS =
            new HashSet<>(java.util.Arrays.asList(
                    "afr", "boot_autostart", "daily_update",
                    "dashboard", "dedupe_titles", "live_preview",
                    "normalize", "passthrough", "resume_prompt",
                    "tunneling"));

    private static boolean backupSetting(String k) {
        if (k == null) return false;
        // ui_size is a user setting, not ui_* screen state:
        // the prefix block below used to swallow it even
        // though it is allowlisted.
        if ("ui_size".equals(k)) return true;
        if (k.startsWith("learn_") || k.startsWith("resp_")
                || k.startsWith("urlspeed_") || k.startsWith("ui_")
                || k.startsWith("lock_")) return false;
        if (BACKUP_SETTINGS.contains(k)) return true;
        // Per-player operation settings travel namespaced, so
        // restoring one player's tuning never overwrites
        // another player's.
        if (StartLogic.playerOpBase(k) != null) return true;
        // Per-tab view/grid size: view_0..2, grid_cols_0..2;
        // per-section player: engine_apply_live/movie/series.
        return k.matches("(view|grid_cols)_[0-9]+")
                || k.matches("engine_apply_(live|movie|series)");
    }

    /** Allowlisted set_* settings for backup (never credentials). */
    java.util.Map<String, Object> exportSettings() {
        java.util.Map<String, Object> out = new java.util.TreeMap<>();
        for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet())
            if (e.getKey().startsWith("set_")
                    && backupSetting(e.getKey().substring(4)))
                out.put(e.getKey().substring(4), e.getValue());
        return out;
    }
    void importSettings(java.util.Map<String, Object> in) {
        android.content.SharedPreferences.Editor ed = sp.edit();
        for (java.util.Map.Entry<String, Object> e : in.entrySet()) {
            if (!backupSetting(e.getKey())) continue;
            Object v = e.getValue();
            String ikey = e.getKey();
            // Old backup, bare operation key: it was Built-in's.
            if (StartLogic.playerOpSetting(ikey))
                ikey = StartLogic.playerOpKey("Built-in", ikey);
            if ("buffer_cushion_ms".equals(
                    StartLogic.playerOpBase(ikey))) {
                // Typed: boolean stored here crashed every
                // reader (getString ClassCast); 45000.0
                // silently became Auto. Accept number or
                // numeric string, store canonical snapped
                // step; ignore anything else.
                int ms = 0;
                if (v instanceof Number)
                    ms = (int) Math.round(
                            ((Number) v).doubleValue());
                else if (v instanceof String) {
                    try { ms = (int) Math.round(
                            Double.parseDouble(
                                    ((String) v).trim())); }
                    catch (Exception ignored) { }
                }
                int canon = StartLogic.bufferSettingMs(
                        ms > 0 ? String.valueOf(ms) : "");
                ed.putString("set_" + ikey,
                        canon > 0 ? String.valueOf(canon) : "");
                if (ikey.equals(StartLogic.playerOpKey(
                        "Built-in", "buffer_cushion_ms")))
                    ed.putString("set_buffer_cushion_ms",
                            canon > 0 ? String.valueOf(canon) : "");
                continue;
            }
            // Store in the key's real type or not at all: a
            // value that cannot coerce (Boolean for a string
            // key, "yes"/map/list for a boolean key) is
            // skipped, keeping the current good value,
            // instead of poisoning prefs for every reader.
            if (BOOLEAN_SETTINGS.contains(e.getKey())
                    || StartLogic.playerOpBool(
                            StartLogic.playerOpBase(ikey))) {
                Boolean b = coerceBoolSetting(v);
                if (b != null) {
                    ed.putBoolean("set_" + ikey, b);
                    String base = StartLogic.playerOpBase(ikey);
                    if (base != null && ikey.equals(
                            StartLogic.playerOpKey(
                                    "Built-in", base)))
                        ed.putBoolean("set_" + base, b);
                }
            } else {
                String s = coerceStringSetting(v);
                if (s != null) {
                    ed.putString("set_" + ikey, s);
                    String base = StartLogic.playerOpBase(ikey);
                    if (base != null && ikey.equals(
                            StartLogic.playerOpKey(
                                    "Built-in", base)))
                        ed.putString("set_" + base, s);
                }
            }
        }
        ed.apply();
    }

    boolean settingBool(String k, boolean def) {
        return safeBoolPref("set_" + k, def);
    }

    // Per-player operation settings: each engine reads/writes
    // only its own namespace (StartLogic.playerOpKey), so a
    // future player's buffer/decoder/audio tuning cannot
    // corrupt Built-in's, or the reverse. Legacy bare keys are
    // Built-in's alone: read as its migration fallback, kept
    // mirrored on Built-in writes for downgrade, never read
    // or written for any other engine.
    String playerSetting(String engine, String k, String def) {
        if (!StartLogic.playerOpSetting(k)) return setting(k, def);
        String key = StartLogic.playerOpKey(engine, k);
        if (sp.contains("set_" + key)) return setting(key, def);
        if ("builtin".equals(StartLogic.playerOpSlug(engine)))
            return setting(k, def);
        return def;
    }
    void setPlayerSetting(String engine, String k, String v) {
        if (!StartLogic.playerOpSetting(k)) {
            setSetting(k, v); return;
        }
        setSetting(StartLogic.playerOpKey(engine, k), v);
        if ("builtin".equals(StartLogic.playerOpSlug(engine)))
            setSetting(k, v);
    }
    boolean playerSettingBool(String engine, String k,
            boolean def) {
        if (!StartLogic.playerOpSetting(k))
            return settingBool(k, def);
        String key = StartLogic.playerOpKey(engine, k);
        if (sp.contains("set_" + key))
            return settingBool(key, def);
        if ("builtin".equals(StartLogic.playerOpSlug(engine)))
            return settingBool(k, def);
        return def;
    }
    void setPlayerSettingBool(String engine, String k,
            boolean v) {
        if (!StartLogic.playerOpSetting(k)) {
            setSettingBool(k, v); return;
        }
        setSettingBool(StartLogic.playerOpKey(engine, k), v);
        if ("builtin".equals(StartLogic.playerOpSlug(engine)))
            setSettingBool(k, v);
    }
    void setSettingBool(String k, boolean v) {
        String key = "set_" + k;
        try {
            if (sp.contains(key) && sp.getBoolean(key, !v) == v)
                return;
        } catch (Exception ignored) { }
        sp.edit().putBoolean(key, v).apply();
    }

    // --- Keystore AES-GCM ---
    // API 23+ and API 21/22 paths are separate methods so the
    // API-23 classes (KeyGenParameterSpec/KeyProperties) are
    // only ever resolved on devices that have them.
    private SecretKey key(boolean create) throws Exception {
        return Build.VERSION.SDK_INT >= 23
                ? key23() : keyLegacy(create);
    }

    private SecretKey key23() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    /** API 21/22: random AES-256 key wrapped by an
     *  AndroidKeyStore RSA key; only the wrapped key is
     *  persisted (vault_wrapped_key). create=false on
     *  decrypt: a missing wrapped key means the blob is
     *  undecryptable, and minting a fresh key there would
     *  hide that from the backup-rotation path. */
    private synchronized SecretKey keyLegacy(boolean create)
            throws Exception {
        if (legacyKey != null) return legacyKey;
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        String wrapped = sp.getString("vault_wrapped_key", null);
        if (wrapped != null && ks.containsAlias(RSA_ALIAS)) {
            PrivateKey priv = (PrivateKey) ks.getKey(RSA_ALIAS, null);
            Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(Cipher.DECRYPT_MODE, priv);
            byte[] raw = c.doFinal(
                    Base64.decode(wrapped, Base64.NO_WRAP));
            legacyKey = new SecretKeySpec(raw, "AES");
            java.util.Arrays.fill(raw, (byte) 0);
            return legacyKey;
        }
        if (!create)
            throw new IllegalStateException("no wrapped vault key");
        if (!ks.containsAlias(RSA_ALIAS)) {
            long now = System.currentTimeMillis();
            KeyPairGenerator g = KeyPairGenerator.getInstance(
                    "RSA", "AndroidKeyStore");
            g.initialize(new KeyPairGeneratorSpec.Builder(appCtx)
                    .setAlias(RSA_ALIAS)
                    .setSubject(new X500Principal(
                            "CN=EgyMayorStreamMuse"))
                    .setSerialNumber(BigInteger.ONE)
                    .setStartDate(new Date(now - 86_400_000L))
                    .setEndDate(new Date(
                            now + 25L * 365 * 86_400_000L))
                    .build());
            g.generateKeyPair();
            ks.load(null);
        }
        PublicKey pub = ks.getCertificate(RSA_ALIAS).getPublicKey();
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, pub);
        String blob = Base64.encodeToString(
                c.doFinal(raw), Base64.NO_WRAP);
        // Commit, not apply: the wrapped key must be on disk
        // before any ciphertext written with it can survive.
        if (!sp.edit().putString("vault_wrapped_key", blob).commit())
            throw new IllegalStateException("vault key not saved");
        legacyKey = new SecretKeySpec(raw, "AES");
        java.util.Arrays.fill(raw, (byte) 0);
        return legacyKey;
    }

    private String encrypt(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] iv = c.getIV();
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return Base64.encodeToString(out, Base64.NO_WRAP);
    }

    private String decrypt(String enc) throws Exception {
        byte[] all = Base64.decode(enc, Base64.NO_WRAP);
        byte[] iv = new byte[12];
        System.arraycopy(all, 0, iv, 0, 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
}
