package com.egymayor.muse;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.HashSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Local state. Account credentials are encrypted with an AndroidKeyStore
 * AES-GCM key (non-exportable). Favourites/history/resume are plain sets
 * loaded once into memory and written through on change.
 */
final class Store {
    private static final String ALIAS = "egymayor_muse_vault";
    private final SharedPreferences sp;
    // Insertion-ordered: favourites "Provider order" = added order,
    // "Newest added" = reverse. Synchronized: UI toggles while
    // background threads iterate snapshots.
    final Set<String> favs = java.util.Collections.synchronizedSet(
            new java.util.LinkedHashSet<>());
    final Set<String> watched = java.util.Collections.synchronizedSet(
            new java.util.LinkedHashSet<>());

    Store(Context ctx) {
        sp = ctx.getSharedPreferences("muse", Context.MODE_PRIVATE);
        // Parental PIN/category lock removed: purge old data so
        // previously locked categories are visible again. Hidden
        // categories (hidden_cats) are kept.
        boolean stalePinData = sp.contains("pin_hash");
        if (!stalePinData)
            for (String k : sp.getAll().keySet())
                if (k.startsWith("set_lock_")) { stalePinData = true; break; }
        if (stalePinData) {
            android.content.SharedPreferences.Editor e = sp.edit()
                    .remove("pin_hash");
            for (String k : sp.getAll().keySet())
                if (k.startsWith("set_lock_")) e.remove(k);
            e.apply();
        }
        // v0.9.33: default aspect is Fill (Ahmed). One-time: set
        // the stored default to Fill on first run of this version
        // so existing installs switch too; afterwards any Fit
        // picked in Settings/player persists untouched.
        if (AspectLogic.migrateToFill(
                sp.getBoolean("set_aspect_fill_v33", false))) {
            sp.edit().putString("set_aspect", AspectLogic.FILL)
                    .putBoolean("set_aspect_fill_v33", true).apply();
        }
        // v0.9.100: Movies/Series default is Media3 (Built-in
        // cannot parse MKV movies). One-time reset of the
        // stored VOD picks so existing installs get the
        // default too; a manual Built-in pick afterwards
        // persists. Live pick untouched.
        if (StartLogic.migrateVodMedia3Default(
                sp.getBoolean("set_vod_media3_default_v100", false))) {
            sp.edit().putString("set_engine_movie", "Media3")
                    .putString("set_engine_series", "Media3")
                    .putBoolean("set_vod_media3_default_v100", true)
                    .apply();
        }
        loadSet("favs", favs);
        loadSet("watched", watched);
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

    boolean toggleFav(String key) {
        boolean now = !favs.contains(key);
        if (now) favs.add(key); else favs.remove(key);
        saveSet("favs", favs);
        return now;
    }

    long resume(String key) { return sp.getLong("pos_" + key, 0); }

    /** Stored duration (ms) for progress %, 0 = unknown. */
    long duration(String key) { return sp.getLong("dur_" + key, 0); }

    void setResume(String key, long pos, long dur) {
        // Broken vendor timestamps (92:28:44 pos = dur on an
        // unparseable MKV) must not mark watched, wipe the
        // Continue point, or store an absurd duration the
        // next open resumes against. Keep the stored point.
        dur = StartLogic.saneDurationMs(dur, false);
        if (pos > StartLogic.MAX_VOD_MS) {
            if (dur > 0)
                sp.edit().putLong("dur_" + key, dur).apply();
            return;
        }
        SharedPreferences.Editor e = sp.edit();
        // Resume from 10 s for everything (Ahmed: episodes showed
        // no continue mark — the old 120 s floor meant a short
        // watch stored nothing). Movies/episodes auto-resume
        // from it with no prompt (Ahmed); storing early is
        // what makes a short watch continue correctly.
        boolean watchedNow = dur > 0 && pos * 10 >= dur * 9;
        if (!watchedNow && pos > 10_000
                && (dur <= 0 || pos < dur - 60_000))
            e.putLong("pos_" + key, pos);
        else e.remove("pos_" + key);
        if (dur > 0) e.putLong("dur_" + key, dur);
        e.apply();
        // Watched AFTER the editor above: markWatched used
        // to run before e.apply(), so the pending putLong
        // re-stored the resume point it had just removed
        // (>=90% of a long movie stayed in Continue).
        if (watchedNow) markWatched(key);
    }

    /** Finished: watched check + no resume point. Called on true
     *  end-of-media too, where duration is often unknown (the
     *  old 90%-of-known-duration rule left watched count at 0). */
    void markWatched(String key) {
        if (key == null || key.isEmpty()) return;
        if (watched.add(key)) saveSet("watched", watched);
        sp.edit().remove("pos_" + key).apply();
    }

    // ---- Episode -> series link (poster resume/watched marks) ----
    // Episodes (kind 3) carry no series id, so opening a series
    // records which episode keys belong to it. One JSON object,
    // loaded once; reverse lookup is a scan of that map only.
    private java.util.Map<String, String> epSeriesCache;

    private synchronized java.util.Map<String, String> epSeries() {
        if (epSeriesCache != null) return epSeriesCache;
        java.util.Map<String, String> m = new java.util.HashMap<>();
        try {
            JSONObject o = new JSONObject(
                    sp.getString("ep_series", "{}"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, o.optString(k));
            }
        } catch (Exception ignored) { }
        epSeriesCache = m;
        return m;
    }

    synchronized void linkEpisodes(String seriesKey,
            java.util.Collection<String> epKeys) {
        if (seriesKey == null || epKeys == null) return;
        java.util.Map<String, String> m = epSeries();
        boolean changed = false;
        for (String k : epKeys)
            if (!seriesKey.equals(m.put(k, seriesKey)))
                changed = true;
        if (!changed) return;
        // Cap: a few hundred series is plenty; drop oldest links
        // wholesale rather than growing prefs without bound.
        if (m.size() > 20000) m.clear();
        try {
            JSONObject o = new JSONObject();
            for (java.util.Map.Entry<String, String> e
                    : m.entrySet()) o.put(e.getKey(), e.getValue());
            sp.edit().putString("ep_series", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Linked series key for an episode key, or "" if unknown. */
    synchronized String seriesKeyForEpisode(String epKey) {
        if (epKey == null) return "";
        String s = epSeries().get(epKey);
        return s == null ? "" : s;
    }

    synchronized java.util.List<String> episodeKeysForSeries(
            String seriesKey) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, String> e
                : epSeries().entrySet())
            if (e.getValue().equals(seriesKey)) out.add(e.getKey());
        return out;
    }

    // ---- Multiple accounts, encrypted as one JSON array ----
    // Blob-keyed cache (other app lesson): accounts() was
    // decrypting AES-GCM + re-opening KeyStore + JSON-parsing on
    // EVERY call (~40 sites, incl. twice per status refresh).
    private volatile String acctsCacheBlob;
    private volatile java.util.List<Account> acctsCache;
    synchronized java.util.List<Account> accounts() {
        java.util.List<Account> out = new java.util.ArrayList<>();
        String enc = sp.getString("accts", null);
        if (enc != null && enc.equals(acctsCacheBlob)
                && acctsCache != null)
            return new java.util.ArrayList<>(acctsCache);
        if (enc != null) {
            try {
                JSONArray arr = new JSONArray(decrypt(enc));
                for (int i = 0; i < arr.length(); i++) out.add(fromJson(arr.getJSONObject(i)));
                acctsCacheBlob = enc;
                acctsCache = new java.util.ArrayList<>(out);
                return out;
            } catch (Exception ignored) { }
        }
        Account single = accountLegacy();
        if (single != null) { out.add(single); saveAccounts(out); }
        return out;
    }

    synchronized void saveAccounts(java.util.List<Account> list) {
        try {
            // If the stored blob no longer decrypts (keystore reset),
            // keep a copy before overwriting it, never silently
            // destroy the only copy of the user's accounts.
            String enc = sp.getString("accts", null);
            if (enc != null && !sp.contains("accts_backup")) {
                try { decrypt(enc); }
                catch (Exception bad) {
                    sp.edit().putString("accts_backup", enc).apply();
                }
            }
            JSONArray arr = new JSONArray();
            for (Account a : list) arr.put(toJson(a));
            String blob = encrypt(arr.toString());
            sp.edit().putString("accts", blob).apply();
            acctsCacheBlob = blob;
            acctsCache = new java.util.ArrayList<>(list);
        } catch (Exception ignored) { }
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
            boolean same = a.isM3u() ? a.m3u.equals(e.m3u)
                    : normalizeServer(a.server).equals(
                            normalizeServer(e.server))
                            && a.user.equals(e.user);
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

    /** Edit in place: same id, same position in the order. */
    Account updateAccount(Account a) {
        a.server = normalizeServer(a.server);
        if (a.name == null || a.name.trim().isEmpty())
            a.name = "My account";
        java.util.List<Account> list = accounts();
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).id.equals(a.id)) {
                list.set(i, a); saveAccounts(list); return a;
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

    String activeId() { return sp.getString("active", ""); }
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
        catch (Exception e) { return null; }
    }


    // Watch history: newest first, capped at 200 entries.
    static final class Hist {
        String key = "", name = ""; int kind; long at;
    }

    private String histCacheBlob;
    private java.util.List<Hist> histCache;
    java.util.List<Hist> history() {
        String blob = sp.getString("hist", "[]");
        if (blob.equals(histCacheBlob) && histCache != null)
            return new java.util.ArrayList<>(histCache);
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
        histCacheBlob = blob;
        histCache = new java.util.ArrayList<>(out);
        return out;
    }

    void addHistory(String key, String name, int kind) {
        java.util.List<Hist> list = history();
        for (java.util.Iterator<Hist> it = list.iterator();
                it.hasNext();) if (it.next().key.equals(key)) it.remove();
        Hist h = new Hist();
        h.key = key; h.name = name; h.kind = kind; h.at = System.currentTimeMillis();
        list.add(0, h);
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
        histCache = copy;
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
        histCacheBlob = blob;
        histCache = new java.util.ArrayList<>(
                list.subList(0, Math.min(list.size(), 200)));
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
            watched.remove(k);
        }
        e.apply();
        saveSet("watched", watched);
        return removed;
    }

    void mergeFavsWatched(java.util.Set<String> f, java.util.Set<String> w) {
        favs.addAll(f); watched.addAll(w);
        saveSet("favs", favs); saveSet("watched", watched);
    }

    java.util.Set<String> hiddenCats() {
        return new java.util.HashSet<>(sp.getStringSet("hidden_cats", new java.util.HashSet<>()));
    }
    void setCatHidden(String catId, boolean hidden) {
        java.util.Set<String> s = hiddenCats();
        if (hidden) s.add(catId); else s.remove(catId);
        sp.edit().putStringSet("hidden_cats", s).apply();
    }

    void clearHistory() {
        // Also clear resume points + watched marks, or "cleared"
        // history still prompts to resume everywhere.
        SharedPreferences.Editor e = sp.edit().remove("hist");
        for (String k : sp.getAll().keySet())
            if (k.startsWith("pos_") || k.startsWith("dur_"))
                e.remove(k);
        e.apply();
        watched.clear();
        saveSet("watched", watched);
    }
    void clearFavs() { favs.clear(); saveSet("favs", favs); }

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
    String setting(String k, String def) { return sp.getString("set_" + k, def); }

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
    void setSetting(String k, String v) { sp.edit().putString("set_" + k, v).apply(); }
    /** Many settings, ONE apply (saveUiState did ~20 separate
     *  applies in onPause, each rewriting the whole prefs file;
     *  QueuedWork could stall the pause transition). */
    void setSettings(java.util.Map<String, String> kv) {
        SharedPreferences.Editor e = sp.edit();
        for (java.util.Map.Entry<String, String> en : kv.entrySet())
            e.putString("set_" + en.getKey(), en.getValue());
        e.apply();
    }
    /** Remove every setting whose key starts with prefix (migration). */
    void removeSettingsWithPrefix(String prefix) {
        android.content.SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet())
            if (k.startsWith("set_" + prefix)) e.remove(k);
        e.apply();
    }
    /** All set_* settings for full backup (never credentials). */
    java.util.Map<String, Object> exportSettings() {
        java.util.Map<String, Object> out = new java.util.TreeMap<>();
        for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet())
            if (e.getKey().startsWith("set_")
                    && !e.getKey().startsWith("set_lock_"))
                out.put(e.getKey().substring(4), e.getValue());
        return out;
    }
    void importSettings(java.util.Map<String, Object> in) {
        android.content.SharedPreferences.Editor ed = sp.edit();
        for (java.util.Map.Entry<String, Object> e : in.entrySet()) {
            if (e.getKey() == null || e.getKey().startsWith("lock_"))
                continue; // category lock removed; old backups ignored
            Object v = e.getValue();
            if (v instanceof Boolean) ed.putBoolean("set_" + e.getKey(), (Boolean) v);
            else if (v != null) ed.putString("set_" + e.getKey(), String.valueOf(v));
        }
        ed.apply();
    }

    boolean settingBool(String k, boolean def) { return sp.getBoolean("set_" + k, def); }
    void setSettingBool(String k, boolean v) { sp.edit().putBoolean("set_" + k, v).apply(); }

    // --- Keystore AES-GCM ---
    private SecretKey key() throws Exception {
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

    private String encrypt(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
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
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
}
