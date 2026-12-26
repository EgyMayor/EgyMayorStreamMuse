package com.egymayor.muse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password-encrypted backup envelope (accounts / history export).
 *
 * Format (JSON, one line):
 *   {"magic":"EGYMAYOR_MUSE_BACKUP","version":1,"iter":120000,
 *    "salt":"<b64>","iv":"<b64>","data":"<b64>"}
 * Key = PBKDF2-HMAC-SHA256(password, salt, iter, 32 bytes);
 * cipher = AES-256-GCM, 12-byte random IV, 128-bit tag.
 *
 * Pure Java on purpose: no android.* imports, so it runs in the
 * standalone JVM proof harness (tests/LogicTest.java) AND on
 * API 24/25 boxes, where java.util.Base64 and the
 * PBKDF2WithHmacSHA256 SecretKeyFactory do not exist yet
 * (both arrived in API 26). The Base64 codec and PBKDF2 below
 * are textbook implementations; PBKDF2 output is identical to
 * SecretKeyFactory "PBKDF2WithHmacSHA256" (RFC 7914 vector is
 * asserted in the test harness).
 *
 * Callers own the char[] password and should wipe it after use;
 * these methods never retain or log it, and error messages never
 * contain plaintext, password or envelope contents.
 */
final class BackupCrypto {
    private static final String MAGIC = "EGYMAYOR_MUSE_BACKUP";
    private static final int VERSION = 1;
    private static final int ITERATIONS = 120_000;
    /** Decrypt-side cap: a hostile/corrupt file must not hang the box. */
    private static final int MAX_ITERATIONS = 600_000;
    private static final int MIN_PASSWORD = 8;
    /** Old backups may use a 4-char password: decrypt keeps it. */
    private static final int MIN_PASSWORD_LEGACY = 4;
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int KEY_BYTES = 32;

    private BackupCrypto() { }

    public static String encrypt(String plain, char[] pass) throws Exception {
        if (plain == null) throw new IllegalArgumentException("Nothing to encrypt.");
        checkPassword(pass);
        SecureRandom rnd = new SecureRandom();
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        byte[] key = pbkdf2(pass, salt, ITERATIONS, KEY_BYTES);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "{\"magic\":\"" + MAGIC + "\",\"version\":" + VERSION
                    + ",\"iter\":" + ITERATIONS
                    + ",\"salt\":\"" + b64(salt) + "\""
                    + ",\"iv\":\"" + b64(iv) + "\""
                    + ",\"data\":\"" + b64(ct) + "\"}";
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public static String decrypt(String envelope, char[] pass) throws Exception {
        if (pass == null || pass.length < MIN_PASSWORD_LEGACY)
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD_LEGACY
                            + " characters.");
        if (!isEncrypted(envelope))
            throw new IllegalArgumentException("Not an encrypted EgyMayor backup.");
        int version = intField(envelope, "version", -1);
        if (version < 1 || version > VERSION)
            throw new IllegalArgumentException("Unsupported backup version.");
        int iter = intField(envelope, "iter", -1);
        if (iter < 1 || iter > MAX_ITERATIONS)
            throw new IllegalArgumentException("Unsupported backup parameters.");
        byte[] salt = unb64(strField(envelope, "salt"));
        byte[] iv = unb64(strField(envelope, "iv"));
        byte[] data = unb64(strField(envelope, "data"));
        if (salt.length < 8 || salt.length > 64
                || iv.length < 12 || iv.length > 16 || data.length == 0)
            throw new IllegalArgumentException("Corrupted backup file.");
        byte[] key = pbkdf2(pass, salt, iter, KEY_BYTES);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return new String(c.doFinal(data), StandardCharsets.UTF_8);
        } catch (javax.crypto.AEADBadTagException e) {
            // GCM tag mismatch: wrong password or tampered/corrupt data.
            // Deliberately indistinguishable, and no details leak.
            throw new SecurityException("Wrong password or corrupted backup.");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    /** True only for our envelope shape; plain JSON exports return false. */
    public static boolean isEncrypted(String s) {
        if (s == null) return false;
        String t = s.trim();
        return t.startsWith("{") && MAGIC.equals(strField(t, "magic"))
                && strField(t, "data") != null
                && strField(t, "salt") != null
                && strField(t, "iv") != null;
    }

    /**
     * Privacy fingerprint of an account for history/favourites backup:
     * first 16 hex chars of SHA-256(normalisedServer + "|" + user).
     * No password, no URL path, nothing reversible in the backup file.
     * Server normalisation (so the same account matches across boxes
     * however it was typed): trim, lowercase, strip http:// or
     * https://, strip trailing slashes. User is trimmed only
     * (usernames can be case-sensitive). Store.fingerprint(Account)
     * is the entry point the UI should call.
     */
    static String fingerprint(String server, String user) {
        String s = server == null ? "" : server.trim().toLowerCase(Locale.US);
        if (s.startsWith("https://")) s = s.substring(8);
        else if (s.startsWith("http://")) s = s.substring(7);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        String u = user == null ? "" : user.trim();
        return sha256Hex16(s + "|" + u);
    }

    /** Fingerprint for a local/remote M3U account (no server+user pair). */
    static String fingerprintM3u(String m3u) {
        return sha256Hex16("m3u|" + (m3u == null ? "" : m3u.trim()));
    }

    private static String sha256Hex16(String v) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(v.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return ""; // SHA-256 is guaranteed present; never expected
        }
    }

    private static void checkPassword(char[] pass) {
        if (pass == null || pass.length < MIN_PASSWORD)
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD + " characters.");
    }

    // ---- PBKDF2-HMAC-SHA256 (RFC 2898), identical to the JCE factory ----

    static byte[] pbkdf2(char[] pass, byte[] salt, int iter, int dkLen) throws Exception {
        byte[] pw = new String(pass).getBytes(StandardCharsets.UTF_8);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pw, "HmacSHA256"));
            int hLen = mac.getMacLength();
            byte[] dk = new byte[dkLen];
            byte[] block = new byte[salt.length + 4];
            System.arraycopy(salt, 0, block, 0, salt.length);
            int done = 0;
            for (int i = 1; done < dkLen; i++) {
                block[salt.length]     = (byte) (i >>> 24);
                block[salt.length + 1] = (byte) (i >>> 16);
                block[salt.length + 2] = (byte) (i >>> 8);
                block[salt.length + 3] = (byte) i;
                byte[] u = mac.doFinal(block);
                byte[] t = u.clone();
                for (int n = 1; n < iter; n++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < hLen; j++) t[j] ^= u[j];
                }
                int take = Math.min(hLen, dkLen - done);
                System.arraycopy(t, 0, dk, done, take);
                done += take;
            }
            return dk;
        } finally {
            Arrays.fill(pw, (byte) 0);
        }
    }

    // ---- Minimal envelope field extraction (no JSON library) ----
    // Safe here because every value we write is Base64 / digits / the
    // fixed magic string: no escapes can occur. Foreign input that
    // does not match this shape is rejected by the checks above.

    private static String strField(String json, String key) {
        int i = fieldStart(json, key);
        if (i < 0 || i >= json.length() || json.charAt(i) != '"') return null;
        int j = json.indexOf('"', i + 1);
        return j < 0 ? null : json.substring(i + 1, j);
    }

    private static int intField(String json, String key, int def) {
        int i = fieldStart(json, key);
        if (i < 0) return def;
        int j = i;
        while (j < json.length() && Character.isDigit(json.charAt(j))) j++;
        if (j == i) return def;
        try { return Integer.parseInt(json.substring(i, j)); }
        catch (NumberFormatException e) { return def; }
    }

    /** Index of the value for "key", skipping whitespace and ':', or -1. */
    private static int fieldStart(String json, String key) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) return -1;
        i += pat.length();
        while (i < json.length()
                && (json.charAt(i) == ' ' || json.charAt(i) == ':'
                    || json.charAt(i) == '\t' || json.charAt(i) == '\n'
                    || json.charAt(i) == '\r')) i++;
        return i;
    }

    // ---- Base64 (RFC 4648, standard alphabet, padded) ----

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
                    .toCharArray();

    static String b64(byte[] in) {
        StringBuilder sb = new StringBuilder((in.length + 2) / 3 * 4);
        for (int i = 0; i < in.length; i += 3) {
            int b0 = in[i] & 0xFF;
            int b1 = i + 1 < in.length ? in[i + 1] & 0xFF : 0;
            int b2 = i + 2 < in.length ? in[i + 2] & 0xFF : 0;
            sb.append(B64[b0 >>> 2]);
            sb.append(B64[((b0 & 3) << 4) | (b1 >>> 4)]);
            sb.append(i + 1 < in.length ? B64[((b1 & 0xF) << 2) | (b2 >>> 6)] : '=');
            sb.append(i + 2 < in.length ? B64[b2 & 0x3F] : '=');
        }
        return sb.toString();
    }

    static byte[] unb64(String s) {
        if (s == null) throw new IllegalArgumentException("Corrupted backup file.");
        // Tolerate whitespace/newlines from file round-trips.
        StringBuilder clean = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') clean.append(c);
        }
        String t = clean.toString();
        if (t.length() % 4 != 0)
            throw new IllegalArgumentException("Corrupted backup file.");
        int pad = t.endsWith("==") ? 2 : t.endsWith("=") ? 1 : 0;
        byte[] out = new byte[t.length() / 4 * 3 - pad];
        int o = 0;
        for (int i = 0; i < t.length(); i += 4) {
            int v = 0;
            for (int j = 0; j < 4; j++) {
                char c = t.charAt(i + j);
                int d;
                if (c >= 'A' && c <= 'Z') d = c - 'A';
                else if (c >= 'a' && c <= 'z') d = c - 'a' + 26;
                else if (c >= '0' && c <= '9') d = c - '0' + 52;
                else if (c == '+') d = 62;
                else if (c == '/') d = 63;
                else if (c == '=') d = 0;
                else throw new IllegalArgumentException("Corrupted backup file.");
                v = (v << 6) | d;
            }
            if (o < out.length) out[o++] = (byte) (v >>> 16);
            if (o < out.length) out[o++] = (byte) (v >>> 8);
            if (o < out.length) out[o++] = (byte) v;
        }
        return out;
    }
}
