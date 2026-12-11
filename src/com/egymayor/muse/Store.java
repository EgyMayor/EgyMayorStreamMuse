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
    final Set<String> favs = new HashSet<>();
    final Set<String> watched = new HashSet<>();

    Store(Context ctx) {
        sp = ctx.getSharedPreferences("muse", Context.MODE_PRIVATE);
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
        for (String s : in) a.put(s);
        sp.edit().putString(k, a.toString()).apply();
    }

    boolean toggleFav(String key) {
        boolean now = !favs.contains(key);
        if (now) favs.add(key); else favs.remove(key);
        saveSet("favs", favs);
        return now;
    }

    long resume(String key) { return sp.getLong("pos_" + key, 0); }

    void setResume(String key, long pos, long dur) {
        SharedPreferences.Editor e = sp.edit();
        if (pos > 120_000 && (dur <= 0 || pos < dur - 60_000)) e.putLong("pos_" + key, pos);
        else e.remove("pos_" + key);
        if (dur > 0 && pos > dur * 0.9) { watched.add(key); saveSet("watched", watched); }
        e.apply();
    }

    void saveAccount(Account a) {
        try {
            JSONObject o = new JSONObject();
            o.put("name", a.name); o.put("server", a.server);
            o.put("user", a.user); o.put("pass", a.pass); o.put("m3u", a.m3u);
            sp.edit().putString("acct", encrypt(o.toString())).apply();
        } catch (Exception ignored) { }
    }

    Account account() {
        String enc = sp.getString("acct", null);
        if (enc == null) return null;
        try {
            JSONObject o = new JSONObject(decrypt(enc));
            Account a = new Account();
            a.name = o.optString("name", "My account");
            a.server = o.optString("server"); a.user = o.optString("user");
            a.pass = o.optString("pass"); a.m3u = o.optString("m3u");
            return a;
        } catch (Exception e) { return null; }
    }

    void clearAccount() { sp.edit().remove("acct").apply(); }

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
