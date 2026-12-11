package com.egymayor.muse;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Standalone JVM proof harness for pure-logic pieces (no Android).
 * Run from the repo root:
 *   javac -encoding UTF-8 -d /tmp/muse-test \
 *     src/com/egymayor/muse/BackupCrypto.java \
 *     src/com/egymayor/muse/SearchIndex.java \
 *     tests/LogicTest.java
 *   java -cp /tmp/muse-test com.egymayor.muse.LogicTest
 * Exits non-zero if any check fails.
 */
public final class LogicTest {
    private static int passed, failed;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ok   " + name); }
        else { failed++; System.out.println("  FAIL " + name); }
    }

    private interface Throwing { void run() throws Exception; }

    private static boolean throws_(Throwing t) {
        try { t.run(); return false; } catch (Exception e) { return true; }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("BackupCrypto");
        String plain = "{\"accounts\":[{\"name\":\"قنوات\",\"server\":\"http://x:8080\","
                + "\"user\":\"u\",\"pass\":\"p\"}]}";
        char[] pw = "correct horse".toCharArray();
        String env = BackupCrypto.encrypt(plain, pw);
        check("envelope recognised", BackupCrypto.isEncrypted(env));
        check("envelope has no plaintext", !env.contains("قنوات") && !env.contains("correct"));
        check("roundtrip", plain.equals(BackupCrypto.decrypt(env, pw)));
        check("roundtrip empty string",
                "".equals(BackupCrypto.decrypt(BackupCrypto.encrypt("", pw), pw)));
        check("wrong password rejected",
                throws_(() -> BackupCrypto.decrypt(env, "wrong horse".toCharArray())));
        check("short password rejected on encrypt",
                throws_(() -> BackupCrypto.encrypt(plain, "abc".toCharArray())));
        check("short password rejected on decrypt",
                throws_(() -> BackupCrypto.decrypt(env, "abc".toCharArray())));
        check("plain JSON is not encrypted",
                !BackupCrypto.isEncrypted(plain) && !BackupCrypto.isEncrypted(null)
                        && !BackupCrypto.isEncrypted("hello"));
        check("plain JSON decrypt rejected",
                throws_(() -> BackupCrypto.decrypt(plain, pw)));
        // Tamper: flip one Base64 char inside data -> GCM tag must catch it.
        int di = env.indexOf("\"data\":\"") + 8;
        char flipped = env.charAt(di) == 'A' ? 'B' : 'A';
        String tampered = env.substring(0, di) + flipped + env.substring(di + 1);
        check("tampered envelope rejected",
                throws_(() -> BackupCrypto.decrypt(tampered, pw)));
        // Hostile iteration count must be refused before any PBKDF2 work.
        String hostile = env.replace("\"iter\":120000", "\"iter\":999999999");
        long t0 = System.nanoTime();
        boolean rejected = throws_(() -> BackupCrypto.decrypt(hostile, pw));
        check("iteration cap enforced fast",
                rejected && (System.nanoTime() - t0) / 1_000_000 < 1000);
        check("unknown version rejected", throws_(() ->
                BackupCrypto.decrypt(env.replace("\"version\":1", "\"version\":99"), pw)));
        // Two encryptions of the same text differ (random salt/IV).
        check("random salt/iv", !env.equals(BackupCrypto.encrypt(plain, pw)));

        System.out.println("PBKDF2-HMAC-SHA256 (RFC 7914 vector)");
        byte[] dk = BackupCrypto.pbkdf2("password".toCharArray(),
                "salt".getBytes(StandardCharsets.UTF_8), 1, 32);
        check("c=1 vector", hex(dk).equals(
                "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"));
        byte[] dk2 = BackupCrypto.pbkdf2("password".toCharArray(),
                "salt".getBytes(StandardCharsets.UTF_8), 4096, 32);
        check("c=4096 vector", hex(dk2).equals(
                "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a"));

        System.out.println("Base64 codec vs java.util.Base64");
        Random rnd = new Random(42);
        boolean b64ok = true;
        for (int len = 0; len <= 66; len++) {
            byte[] data = new byte[len];
            rnd.nextBytes(data);
            String mine = BackupCrypto.b64(data);
            if (!mine.equals(java.util.Base64.getEncoder().encodeToString(data))
                    || !Arrays.equals(BackupCrypto.unb64(mine), data)) b64ok = false;
        }
        check("encode/decode lengths 0..66", b64ok);
        check("whitespace tolerated",
                Arrays.equals(BackupCrypto.unb64("aGVs\nbG8="),
                        "hello".getBytes(StandardCharsets.UTF_8)));

        System.out.println("Account fingerprint");
        String fp = BackupCrypto.fingerprint("http://Example.COM:8080/", "user1");
        check("stable across scheme/case/slash",
                fp.equals(BackupCrypto.fingerprint("example.com:8080", "user1"))
                        && fp.equals(BackupCrypto.fingerprint(
                                "https://example.com:8080///", " user1 ")));
        check("16 hex chars", fp.length() == 16 && fp.matches("[0-9a-f]{16}"));
        check("differs by user",
                !fp.equals(BackupCrypto.fingerprint("example.com:8080", "user2")));
        check("differs by server",
                !fp.equals(BackupCrypto.fingerprint("other.com:8080", "user1")));
        check("user case-sensitive",
                !fp.equals(BackupCrypto.fingerprint("example.com:8080", "User1")));
        check("m3u fingerprints distinct per playlist",
                !BackupCrypto.fingerprintM3u("/sdcard/a.m3u")
                        .equals(BackupCrypto.fingerprintM3u("/sdcard/b.m3u")));
        check("m3u fingerprint != empty xtream fingerprint",
                !BackupCrypto.fingerprintM3u("").equals(
                        BackupCrypto.fingerprint("", "")));

        System.out.println("SearchIndex title normalisation (dedupe/search key)");
        check("ة/ه fold", SearchIndex.normalize("القناة")
                .equals(SearchIndex.normalize("القناه")));
        check("ى/ي fold", SearchIndex.normalize("موسى")
                .equals(SearchIndex.normalize("موسي")));
        check("diacritics stripped",
                SearchIndex.normalize("قَنَاة").equals(SearchIndex.normalize("قناه")));
        check("tatweel stripped",
                SearchIndex.normalize("قنـــاة").equals(SearchIndex.normalize("قناه")));
        check("latin case folded",
                SearchIndex.normalize("BeIN Sports").equals("bein sports"));
        List<String> toks = SearchIndex.tokenize("BeIN Sports 1 HD");
        check("tokenize", toks.equals(Arrays.asList("bein", "sports", "1", "hd")));

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
