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
 *     src/com/egymayor/muse/QuranLogic.java \
 *     src/com/egymayor/muse/UpdateLogic.java \
 *     src/com/egymayor/muse/StartLogic.java \
 *     src/com/egymayor/muse/ThemeLogic.java \
 *     src/com/egymayor/muse/ScrollLogic.java \
 *     src/com/egymayor/muse/HighlightLogic.java \
     src/com/egymayor/muse/AspectLogic.java \
     src/com/egymayor/muse/StorageLogic.java \
     src/com/egymayor/muse/HangLogic.java \
     src/com/egymayor/muse/CacheLogic.java \
     src/com/egymayor/muse/NameLogic.java \
     src/com/egymayor/muse/Qr.java \
     src/com/egymayor/muse/Models.java \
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

    private static int[] greenSamples(int r, int g, int b) {
        return greenSamples(r, g, b, false);
    }

    private static int[] curtainSamples(int r, int g, int b) {
        int[] out = new int[32 * 18];
        for (int y = 0; y < 18; y++)
            for (int x = 0; x < 32; x++)
                out[y * 32 + x] = x % 2 == 0
                        ? 0xFF000000 | (r << 16) | (g << 8) | b
                        : 0xFF202830;
        return out;
    }

    private static int[] greenSamples(int r, int g, int b,
            boolean oneRealPixel) {
        int[] px = new int[40];
        Arrays.fill(px, 0xFF000000 | (r << 16) | (g << 8) | b);
        if (oneRealPixel) px[7] = 0xFFFFFFFF; // pitch line / player
        return px;
    }

    private interface Throwing { void run() throws Exception; }

    private static boolean throws_(Throwing t) {
        try { t.run(); return false; } catch (Exception e) { return true; }
    }

    private static boolean nextFmtSeq() {
        boolean[] tried = new boolean[4];
        int a = StartLogic.nextLiveFmt("http://h/1.m3u8",
                "TS first", 0, tried);
        int b = StartLogic.nextLiveFmt("http://h/1.m3u8",
                "TS first", a, tried);
        int c = StartLogic.nextLiveFmt("http://h/1.m3u8",
                "TS first", b, tried);
        int d = StartLogic.nextLiveFmt("http://h/1.m3u8",
                "TS first", c, tried);
        boolean[] only = new boolean[4];
        int e = StartLogic.nextLiveFmt("http://h/1.m3u8",
                "MPEG only", 0, only);
        return a == 1 && b == 2 && c == 3 && d == -1 && e == 1;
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
        check("refine typing forward",
                SearchIndex.refines(SearchIndex.tokenize("roof"),
                        SearchIndex.tokenize("roofman")));
        check("refine adding word",
                SearchIndex.refines(SearchIndex.tokenize("roof"),
                        SearchIndex.tokenize("roof man")));
        check("refine same query",
                SearchIndex.refines(SearchIndex.tokenize("roof"),
                        SearchIndex.tokenize("roof")));
        check("no refine backspace",
                !SearchIndex.refines(SearchIndex.tokenize("roofman"),
                        SearchIndex.tokenize("roof")));
        check("no refine different word",
                !SearchIndex.refines(SearchIndex.tokenize("roof"),
                        SearchIndex.tokenize("room")));
        check("wasla alef fold",
                SearchIndex.normalize("\u0671\u0644\u0642\u0646\u0627\u0629")
                .equals(SearchIndex.normalize("القناه")));
        check("superscript alef stripped",
                SearchIndex.normalize("ه\u0670ذا")
                .equals(SearchIndex.normalize("هذا")));
        check("arabic-indic digits fold",
                SearchIndex.normalize("قناة \u0661\u0662")
                .equals(SearchIndex.normalize("قناه 12")));
        check("persian yeh/kaf fold",
                SearchIndex.normalize("\u06CC\u06A9")
                .equals(SearchIndex.normalize("يك")));
        check("matches full name tokens",
                SearchIndex.matches("The Roofman 2025",
                        SearchIndex.tokenize("roofman 2025"))
                && !SearchIndex.matches("Bullet Proof",
                        SearchIndex.tokenize("roofman")));

        System.out.println("QuranLogic keys / URLs / search");
        String sk = QuranLogic.surahKey("mahmoud-husary/r1", 2);
        check("surah key roundtrip", QuranLogic.isQuranKey(sk)
                && QuranLogic.keyKind(sk) == 4
                && "mahmoud-husary/r1".equals(QuranLogic.recitationOf(sk))
                && QuranLogic.surahOf(sk) == 2);
        check("radio/reciter keys", QuranLogic.keyKind(
                QuranLogic.radioKey("74")) == 5
                && "74".equals(QuranLogic.idOf(QuranLogic.radioKey("74")))
                && QuranLogic.keyKind(QuranLogic.reciterKey("afs")) == 6
                && "afs".equals(QuranLogic.idOf(
                        QuranLogic.reciterKey("afs"))));
        check("non-quran key rejected", !QuranLogic.isQuranKey("acct:0:1")
                && QuranLogic.keyKind("acct:0:1") == -1
                && QuranLogic.surahOf("quran:4:x/999") == -1);
        check("original URL base+pattern", QuranLogic.audioUrl(
                "https://server13.mp3quran.net/husr", "{surah:03d}.mp3",
                "mahmoud-husary/r1", 2, "Original").equals(
                "https://server13.mp3quran.net/husr/002.mp3"));
        check("64k URL via CDN code path", QuranLogic.audioUrl(
                "https://server13.mp3quran.net/husr/", "{surah:03d}.mp3",
                "mahmoud-husary/r1", 114, "64k").equals(
                "https://cdn.mp3quran.net/audio/mahmoud-husary/r1/114-64k.mp3"));
        check("64k v3 fallback stays original", QuranLogic.audioUrl(
                "https://server8.mp3quran.net/afs/", "{surah:03d}.mp3",
                "v3/12/3", 1, "64k").equals(
                "https://server8.mp3quran.net/afs/001.mp3"));
        check("pad3", QuranLogic.pad3(1).equals("001")
                && QuranLogic.pad3(42).equals("042")
                && QuranLogic.pad3(114).equals("114"));
        check("style labels", QuranLogic.styleLabel("murattal")
                .equals("مرتل")
                && QuranLogic.styleLabel("mujawwad").equals("مجود")
                && QuranLogic.styleLabel("").equals(""));
        check("arabic search normalised", QuranLogic.matches("حصري",
                "محمود خليل الحصري", "Mahmoud Khalil Al-Hussary")
                && QuranLogic.matches("hussary", "محمود خليل الحصري",
                        "Mahmoud Khalil Al-Hussary")
                && !QuranLogic.matches("عفاسي", "محمود خليل الحصري"));
        check("surah number search", QuranLogic.matches("2", "البقرة",
                "baqarah", "2") && QuranLogic.matches("", "x"));
        check("quran tokens hoisted = matches",
                QuranLogic.matchesTokens(SearchIndex.tokenize("hussary"),
                        "Mahmoud Khalil Al-Hussary")
                && !QuranLogic.matchesTokens(
                        SearchIndex.tokenize("afasy"), "Al-Hussary")
                && QuranLogic.matchesTokens(
                        SearchIndex.tokenize(""), "x"));
        check("stale after 24h", QuranLogic.stale(0, 1000)
                && QuranLogic.stale(1000, 1000 + 25L * 3600 * 1000)
                && !QuranLogic.stale(1000, 1000 + 3600 * 1000));

        check("stale clock-backwards + null safety",
                QuranLogic.stale(5000, 1000)
                && SearchIndex.normalize(null).equals("")
                && SearchIndex.tokenize(null).isEmpty()
                && QuranLogic.matches(null, "x")
                && QuranLogic.surahOf(null) == -1
                && QuranLogic.idOf(null).equals(""));
        check("update name edges",
                UpdateLogic.compareNames("v0.9.14", "0.9.14") == 0
                && UpdateLogic.compareNames(null, "0.9.14") < 0
                && UpdateLogic.compareNames("0.9.14-beta", "0.9.14") == 0
                && !UpdateLogic.isNewer(34, "9.9.9", 34, "0.9.14")
                && UpdateLogic.isNewer(0, "0.9.15", 34, "0.9.14"));

        System.out.println("UpdateLogic version / cache / throttle");
        check("installer pinned, no chooser: platform preferred",
                "com.android.packageinstaller".equals(UpdateLogic.preferredInstaller(
                        Arrays.asList("com.example.files", "com.android.packageinstaller"))));
        check("installer pinned: google preferred over other",
                "com.google.android.packageinstaller".equals(UpdateLogic.preferredInstaller(
                        Arrays.asList("com.example.files", "com.google.android.packageinstaller"))));
        check("installer pinned: any packageinstaller handler",
                "com.oem.packageinstaller".equals(UpdateLogic.preferredInstaller(
                        Arrays.asList("com.example.files", "com.oem.packageinstaller"))));
        check("installer pinned: first handler fallback",
                "com.example.files".equals(UpdateLogic.preferredInstaller(
                        Arrays.asList("com.example.files"))));
        check("installer none -> null",
                UpdateLogic.preferredInstaller(Arrays.asList()) == null
                        && UpdateLogic.preferredInstaller(null) == null);
        check("code newer wins", UpdateLogic.isNewer(31, "0.9.11", 30, "0.9.10"));
        check("same code not newer", !UpdateLogic.isNewer(31, "0.9.11", 31, "0.9.11"));
        check("downgrade never offered",
                !UpdateLogic.isNewer(30, "9.9.9", 31, "0.9.11"));
        check("dev ahead of stable never forced down",
                !UpdateLogic.isNewer(182, "0.9.162", 194, "0.9.174")
                && !UpdateLogic.isNewer(0, "0.9.162", 194, "0.9.174"));
        check("mixed dev code + stable name never offered",
                !UpdateLogic.isNewer(195, "0.9.162", 194, "0.9.174"));
        check("stable newer than dev still forced",
                UpdateLogic.isNewer(196, "0.9.176", 194, "0.9.174")
                && UpdateLogic.isNewer(195, "0.9.174", 194, "0.9.174"));
        check("name fallback when code missing",
                UpdateLogic.isNewer(0, "0.9.11", 30, "0.9.10")
                && !UpdateLogic.isNewer(0, "0.9.10", 30, "0.9.10"));
        check("name compare numeric not lexical",
                UpdateLogic.compareNames("0.9.11", "0.9.9") > 0
                && UpdateLogic.compareNames("0.9.10", "0.9.9") > 0
                && UpdateLogic.compareNames("v0.9.11", "0.9.11") == 0
                && UpdateLogic.compareNames("0.9", "0.9.0") == 0
                && UpdateLogic.compareNames(null, "0.9.1") < 0);
        check("cache buster unique per attempt",
                UpdateLogic.cacheBusted("https://x/version.json", 123, 1)
                        .equals("https://x/version.json?t=123&r=1")
                && UpdateLogic.cacheBusted("https://x/v.json?a=1", 9, 2)
                        .equals("https://x/v.json?a=1&t=9&r=2")
                && !UpdateLogic.cacheBusted("https://x/v.json", 1, 1)
                        .equals(UpdateLogic.cacheBusted("https://x/v.json", 2, 1)));
        long t0u = 1_000_000L;
        check("resume recheck after 15 min",
                UpdateLogic.shouldRecheckOnResume(0, t0u)
                && !UpdateLogic.shouldRecheckOnResume(t0u, t0u + 60_000)
                && UpdateLogic.shouldRecheckOnResume(
                        t0u, t0u + UpdateLogic.RESUME_RECHECK_MS)
                && UpdateLogic.shouldRecheckOnResume(t0u + 999_999, t0u));
        check("retry backoff grows",
                UpdateLogic.retryDelayMs(1) < UpdateLogic.retryDelayMs(2)
                && UpdateLogic.retryDelayMs(2) < UpdateLogic.retryDelayMs(3)
                && UpdateLogic.maxAttempts(true) >= 3
                && UpdateLogic.maxAttempts(false) >= 3);
        check("stale file cannot clear known update",
                !UpdateLogic.mayClearKnown(30, 31)
                && UpdateLogic.mayClearKnown(31, 31)
                && UpdateLogic.mayClearKnown(30, 0)
                && UpdateLogic.newerCode(30, 31) == 31);
        check("one-click update auto-installs after verify, retry only on error",
                UpdateLogic.autoInstallAfterVerify(true, false)
                && !UpdateLogic.autoInstallAfterVerify(true, true)
                && !UpdateLogic.autoInstallAfterVerify(false, false)
                && UpdateLogic.versionLine("0.9.22", "0.9.23")
                        .equals("You have v0.9.22  \u00b7  Required v0.9.23"));

        System.out.println("StartLogic cyclic menus + fast start");
        check("speed cycle wraps max to min",
                StartLogic.nextSpeed(2f) == 2f
                && StartLogic.nextSpeed(0.75f) == 1f
                && StartLogic.nextSpeed(1f) == 1.25f
                && StartLogic.nextSpeed(1.5f) == 1.75f);
        check("player always starts 1.00x, menu values only",
                StartLogic.initialSpeed() == 1f
                && StartLogic.speedMenuLabel(0.5f).equals("0.50x")
                && StartLogic.speedMenuLabel(1f).equals("1.00x")
                && StartLogic.speedMenuLabel(1.5f).equals("1.50x"));
        check("speed nearest slot for stored values",
                StartLogic.speedIndex(0.5f) == 0
                && StartLogic.speedIndex(1.0f) == 2
                && StartLogic.nextSpeed(1.75f) == 2f);
        check("menu wrap down/up",
                StartLogic.cycleIndex(4, 1, 5) == 0
                && StartLogic.cycleIndex(0, -1, 5) == 4
                && StartLogic.cycleIndex(2, 1, 5) == 3
                && StartLogic.cycleIndex(0, 1, 1) == 0
                && StartLogic.cycleIndex(0, 1, 0) == -1);
        check("settings Updates bottom-right last all layouts",
                // 11 cards: 4x3, 3x4, 2x6, one spacer each,
                // Updates in final cell = bottom row, last col.
                StartLogic.settingsGridCells(11, 4) == 12
                && StartLogic.settingsGridCells(11, 3) == 12
                && StartLogic.settingsGridCells(11, 2) == 12
                && StartLogic.settingsUpdatesCell(11, 4) == 11
                && StartLogic.settingsUpdatesCell(11, 3) == 11
                && StartLogic.settingsUpdatesCell(11, 2) == 11
                && StartLogic.settingsUpdatesCell(11, 4) % 4 == 3
                && StartLogic.settingsUpdatesCell(11, 3) % 3 == 2
                && StartLogic.settingsUpdatesCell(11, 2) % 2 == 1
                && StartLogic.settingsSpacerCell(10, 11, 4)
                && StartLogic.settingsSpacerCell(10, 11, 3)
                && StartLogic.settingsSpacerCell(10, 11, 2)
                && !StartLogic.settingsSpacerCell(9, 11, 4)
                && !StartLogic.settingsSpacerCell(11, 11, 4));
        check("settings focus order skips spacer, Updates last",
                // Right: Data(9) -> Updates(11) -> Players(0);
                // Left reverses. Same in every layout.
                StartLogic.settingsGridNext(9,
                        StartLogic.SETTINGS_RIGHT, 11, 4) == 11
                && StartLogic.settingsGridNext(11,
                        StartLogic.SETTINGS_RIGHT, 11, 4) == 0
                && StartLogic.settingsGridNext(0,
                        StartLogic.SETTINGS_LEFT, 11, 4) == 11
                && StartLogic.settingsGridNext(11,
                        StartLogic.SETTINGS_LEFT, 11, 4) == 9
                && StartLogic.settingsGridNext(9,
                        StartLogic.SETTINGS_RIGHT, 11, 2) == 11
                && StartLogic.settingsGridNext(11,
                        StartLogic.SETTINGS_LEFT, 11, 3) == 9
                // Down/Up stay in column, wrap past spacer:
                // 4 cols col2: 6 ->(10 spacer)-> 2, 2 -> 6;
                // col3: 7 -> Updates, Updates -> 3.
                && StartLogic.settingsGridNext(6,
                        StartLogic.SETTINGS_DOWN, 11, 4) == 2
                && StartLogic.settingsGridNext(2,
                        StartLogic.SETTINGS_UP, 11, 4) == 6
                && StartLogic.settingsGridNext(7,
                        StartLogic.SETTINGS_DOWN, 11, 4) == 11
                && StartLogic.settingsGridNext(11,
                        StartLogic.SETTINGS_UP, 11, 4) == 7
                && StartLogic.settingsGridNext(11,
                        StartLogic.SETTINGS_DOWN, 11, 4) == 3
                // 2 cols col0: 8 ->(10 spacer)-> 0, 0 -> 8.
                && StartLogic.settingsGridNext(8,
                        StartLogic.SETTINGS_DOWN, 11, 2) == 0
                && StartLogic.settingsGridNext(0,
                        StartLogic.SETTINGS_UP, 11, 2) == 8
                // Stored spacer/out-of-range selection resets.
                && StartLogic.settingsGridSelection(10, 11, 4) == 0
                && StartLogic.settingsGridSelection(99, 11, 4) == 0
                && StartLogic.settingsGridSelection(11, 11, 4) == 11);
        check("settings 4 cols compact height one screen",
                // Columns never decreased: TV/landscape 4.
                StartLogic.settingsCols(962, 541) == 4
                && StartLogic.settingsCols(800, 360) == 4
                && StartLogic.settingsCols(640, 360) == 3
                && StartLogic.settingsCols(360, 700) == 2
                && StartLogic.settingsCols(600, 900) == 3
                && StartLogic.settingsCols(900, 1200) == 4
                // TV 962x541: 4x3, cards capped 84dp compact,
                // grid fits with room, no scroll, no stretch.
                && StartLogic.settingsCardHeightDp(541, 3) == 84
                && 3 * 84 + 2 * 8 + 48 + 52 <= 541
                // Short landscape shrinks, never scrolls.
                && StartLogic.settingsCardHeightDp(360, 3) == 81
                && StartLogic.settingsCardHeightDp(700, 6) == 84
                && StartLogic.settingsCardHeightDp(700, 11) == 47);
        check("columns clamp to 1..10",
                StartLogic.clampCols(0) == 1 && StartLogic.clampCols(1) == 1
                && StartLogic.clampCols(8) == 8 && StartLogic.clampCols(10) == 10
                && StartLogic.clampCols(11) == 10);
        check("columns effective: stored wins, Auto maps from size",
                StartLogic.effectiveCols(8, "L") == 8
                && StartLogic.effectiveCols(1, "S") == 1
                && StartLogic.effectiveCols(10, "M") == 10
                && StartLogic.effectiveCols(0, "S") == 5
                && StartLogic.effectiveCols(0, "M") == 4
                && StartLogic.effectiveCols(0, "L") == 3
                && StartLogic.effectiveCols(99, "M") == 4);
        check("size/columns picker NOT cyclic: stops at ends",
                StartLogic.clampedIndex(0, -1, 10) == 0
                && StartLogic.clampedIndex(9, 1, 10) == 9
                && StartLogic.clampedIndex(0, 1, 10) == 1
                && StartLogic.clampedIndex(9, -1, 10) == 8
                && StartLogic.clampedIndex(2, 1, 3) == 2
                && StartLogic.clampedIndex(0, -1, 3) == 0);
        check("live first press previews, second same channel fullscreen",
                StartLogic.livePressAction("", "a:0:1")
                        == StartLogic.PRESS_PREVIEW
                && StartLogic.livePressAction("a:0:1", "a:0:1")
                        == StartLogic.PRESS_FULLSCREEN
                && StartLogic.livePressAction("a:0:1", "a:0:2")
                        == StartLogic.PRESS_PREVIEW
                && StartLogic.livePressAction(null, "a:0:1")
                        == StartLogic.PRESS_PREVIEW);
        check("single player: preview carries even before first frame",
                StartLogic.carryPreviewToFullscreen(true, "a:0:1", "a:0:1")
                && !StartLogic.carryPreviewToFullscreen(true, "a:0:1", "a:0:2")
                && !StartLogic.carryPreviewToFullscreen(false, "a:0:1", "a:0:1")
                && !StartLogic.carryPreviewToFullscreen(true, null, "a:0:1"));
        check("single player: preview continues on Back, all states",
                StartLogic.handBackToPreview(true, false, true, 3, false, false)
                && StartLogic.handBackToPreview(true, false, true, 2, false, false)
                && StartLogic.handBackToPreview(true, false, true, 1, false, false)
                && StartLogic.handBackToPreview(true, false, true, 4, false, false)
                && StartLogic.handBackToPreview(true, false, true, 3, true, false)
                && StartLogic.handBackToPreview(true, false, true, 3, false, true)
                && StartLogic.handBackToPreview(true, false, false, 3, false, false)
                && !StartLogic.handBackToPreview(false, false, true, 3, false, false)
                && !StartLogic.handBackToPreview(true, true, true, 3, false, false)
                && !StartLogic.handBackRestart(false, false, false, 3)
                && !StartLogic.handBackRestart(false, false, false, 2)
                && StartLogic.handBackRestart(true, false, false, 3)
                && StartLogic.handBackRestart(false, true, false, 3)
                && StartLogic.handBackRestart(false, false, true, 3)
                && StartLogic.handBackRestart(false, false, false, 1)
                && StartLogic.handBackRestart(false, false, false, 4)
                && StartLogic.PREVIEW_RETURN_DELAY_MS >= 500);
        check("seek buttons clamp to stream bounds",
                StartLogic.seekTargetMs(5000, -30000, 60000) == 0
                && StartLogic.seekTargetMs(5000, -10000, 60000) == 0
                && StartLogic.seekTargetMs(5000, 10000, 60000) == 15000
                && StartLogic.seekTargetMs(50000, 30000, 60000) == 60000
                && StartLogic.seekTargetMs(5000, 30000, 0) == 35000);
        check("volume/brightness percent conversions",
                StartLogic.percentOf(0, 15) == 0
                && StartLogic.percentOf(15, 15) == 100
                && StartLogic.percentOf(99, 15) == 100
                && StartLogic.volumeForPercent(0, 15) == 0
                && StartLogic.volumeForPercent(100, 15) == 15
                && StartLogic.volumeForPercent(50, 10) == 5
                && StartLogic.clampBrightnessPercent(0) == 1
                && StartLogic.clampBrightnessPercent(101) == 100);
        check("reconnect backoff 2/4/8/16/30s then 30s",
                StartLogic.reconnectDelayMs(1, 0) == 2000
                && StartLogic.reconnectDelayMs(2, 0) == 4000
                && StartLogic.reconnectDelayMs(3, 0) == 8000
                && StartLogic.reconnectDelayMs(4, 0) == 16000
                && StartLogic.reconnectDelayMs(5, 0) == 30000
                && StartLogic.reconnectDelayMs(6, 0) == 30000
                && StartLogic.reconnectDelayMs(50, 0) == 30000);
        check("five retries, worked-before live forever",
                StartLogic.MAX_RECONNECTS == 5
                && StartLogic.shouldReconnect(4, false, false)
                && !StartLogic.shouldReconnect(5, false, false)
                && !StartLogic.shouldReconnect(6, false, false)
                && StartLogic.shouldReconnect(5, false, false, true)
                && StartLogic.shouldReconnect(500, false, false, true)
                && !StartLogic.shouldReconnect(500, true, false, true)
                && !StartLogic.shouldReconnect(500, false, true, true)
                && StartLogic.retryLogDue(4, true)
                && !StartLogic.retryLogDue(5, true)
                && !StartLogic.retryLogDue(9, true)
                && StartLogic.retryLogDue(10, true)
                && StartLogic.retryLogDue(99, false)
                && StartLogic.retryForever(true, false, true)
                && !StartLogic.retryForever(true, false, false)
                && !StartLogic.retryForever(false, false, true)
                && !StartLogic.retryForever(true, true, true));
        check("retry status names the try, no error text",
                "Loading\u2026".equals(StartLogic.retryStatus(false))
                && "Reconnecting\u2026".equals(
                        StartLogic.retryStatus(true))
                && "Reconnecting\u2026 try 3 of 5".equals(
                        StartLogic.retryStatus(true, 3, false))
                && "Reconnecting\u2026 try 7".equals(
                        StartLogic.retryStatus(false, 7, true)));
        check("http auth/limit exact schedule, 404 form first",
                StartLogic.httpAuthOrLimit(403)
                && StartLogic.httpAuthOrLimit(511)
                && StartLogic.httpAuthOrLimit(429)
                && !StartLogic.httpAuthOrLimit(404)
                && !StartLogic.httpAuthOrLimit(0)
                // Exact 2/4/8/16/30s for every code: no 3s
                // auth floor breaking the first wait.
                && StartLogic.retryDelayMs(403, 1, 0) == 2000
                && StartLogic.retryDelayMs(401, 1, 0) == 2000
                && StartLogic.retryDelayMs(429, 4, 0) == 16000
                && StartLogic.retryDelayMs(511, 5, 0) == 30000
                && StartLogic.retryDelayMs(403, 6, 0) == 30000
                && StartLogic.retryDelayMs(404, 1, 0) == 2000
                && StartLogic.retryDelayMs(0, 2, 0) == 4000);
        check("auth 403 repeat escapes form, remux transform",
                !StartLogic.authFormEscape(403, 0)
                && StartLogic.authFormEscape(403, 0, false)
                && !StartLogic.authFormEscape(403, 0, true)
                && StartLogic.authFormEscape(403, 1)
                && StartLogic.authFormEscape(401, 2)
                && !StartLogic.authFormEscape(404, 2)
                && !StartLogic.authFormEscape(0, 2)
                && StartLogic.remuxTransformAudio(
                        true, 0x81, true)
                && StartLogic.remuxTransformAudio(
                        true, 0x8a, true)
                && !StartLogic.remuxTransformAudio(
                        true, 0x81, false)
                && !StartLogic.remuxTransformAudio(
                        true, 0x0f, true)
                && !StartLogic.remuxTransformAudio(
                        false, 0x81, true)
                && StartLogic.remuxTransformAudio(
                        false, 0, true));
        check("built-in combo covers form x UA in 3 retries",
                StartLogic.builtInComboAction(0, true, false)
                        == StartLogic.COMBO_ALT_FORM
                && StartLogic.builtInComboAction(1, true, false)
                        == StartLogic.COMBO_START_NEXT_UA
                && StartLogic.builtInComboAction(2, true, true)
                        == StartLogic.COMBO_ALT_SAME_UA
                && StartLogic.builtInComboAction(0, false, false)
                        == StartLogic.COMBO_NONE
                && StartLogic.builtInComboAction(1, false, false)
                        == StartLogic.COMBO_NONE
                && StartLogic.builtInComboAction(2, true, false)
                        == StartLogic.COMBO_NONE
                && StartLogic.builtInComboAction(3, true, true)
                        == StartLogic.COMBO_NONE);
        check("built-in pre-ready exact schedule too",
                StartLogic.retryDelayMs(0, 1, 0, true) == 2000
                && StartLogic.retryDelayMs(0, 2, 0, true) == 4000
                && StartLogic.retryDelayMs(0, 3, 0, true) == 8000
                && StartLogic.retryDelayMs(0, 5, 0, true) == 30000
                && StartLogic.retryDelayMs(0, 2, 0, false) == 4000
                && StartLogic.retryDelayMs(403, 1, 0, true) == 2000
                && StartLogic.retryDelayMs(403, 2, 0, true) == 4000
                && StartLogic.retryDelayMs(403, 3, 0, true) == 8000);
        check("catch-up form-live never forever, real live only",
                StartLogic.formLive(false,
                        "http://h/timeshift/u/p/1.ts")
                && !StartLogic.retryForever(false, false, true)
                && StartLogic.retryForever(true, false, true)
                && !StartLogic.retryForever(true, true, true));
        check("worked only valid picture plus sustained healthy",
                StartLogic.workedEarned(true, true)
                && !StartLogic.workedEarned(true, false)
                && !StartLogic.workedEarned(false, true)
                && !StartLogic.workedEarned(false, false));
        check("migration only healthy-learned material/sw",
                StartLogic.workedMigrationProof(true, false)
                && StartLogic.workedMigrationProof(false, true)
                && !StartLogic.workedMigrationProof(false, false));
        check("fatal stops forever, dead text truthful",
                StartLogic.fatalStops(true, true)
                && !StartLogic.fatalStops(false, true)
                && "could not start".equals(
                        StartLogic.deadRetryText(true, 0))
                && "failed after 5 retries".equals(
                        StartLogic.deadRetryText(false, 5))
                && "".equals(StartLogic.deadSwitchTarget(
                        "Built-in", "decoder unsupported",
                        false, false, 34)));
        check("remaining backoff full, restore uncapped",
                StartLogic.remainingRetryMs(40000, 10000) == 30000
                && StartLogic.remainingRetryMs(10000, 40000) == 0
                && StartLogic.remainingRetryMs(0, 10000) == 0
                && StartLogic.restoreRetryDelayMs(30000, 400) == 30000
                && StartLogic.restoreRetryDelayMs(100, 400) == 400
                && StartLogic.restoreRetryDelayMs(0, 400) == 400);
        check("retain preview spent/pending/dead/fatal only",
                StartLogic.retainPreviewState(true, false, false, 0)
                && StartLogic.retainPreviewState(false, true, false, 0)
                && StartLogic.retainPreviewState(false, false, true, 0)
                && StartLogic.retainPreviewState(false, false, false, 3)
                && !StartLogic.retainPreviewState(false, false, false, 0));
        check("trace/log throttle after five, final log once",
                StartLogic.retryTraceDue(5, true)
                && !StartLogic.retryTraceDue(6, true)
                && !StartLogic.retryTraceDue(9, true)
                && StartLogic.retryTraceDue(10, true)
                && StartLogic.retryTraceDue(99, false)
                && StartLogic.finalLogDue(false, false)
                && !StartLogic.finalLogDue(true, false)
                && !StartLogic.finalLogDue(false, true));
        check("transient why never marks dead",
                StartLogic.isTransientWhy("network connection failed")
                && StartLogic.isTransientWhy("stream ended")
                && StartLogic.isTransientWhy("stall")
                && !StartLogic.isTransientWhy("decoder could not start")
                && !StartLogic.isTransientWhy("stream format not recognised"));
        check("dead detection disabled: never mark",
                !StartLogic.shouldMarkDead("decoder could not start")
                && !StartLogic.shouldMarkDead("no picture")
                && !StartLogic.shouldMarkDead("network failed"));
        check("auto resume movies/episodes: point kept, floor/last-min/live dropped",
                StartLogic.autoResumeMs(false, 1800000, 5400000) == 1800000
                && StartLogic.autoResumeMs(false, 1800000, 0) == 1800000
                && StartLogic.autoResumeMs(false, 5000, 5400000) == 0
                && StartLogic.autoResumeMs(false, 5350000, 5400000) == 0
                && StartLogic.autoResumeMs(true, 1800000, 5400000) == 0
                && StartLogic.autoResumeMs(false, 0, 5400000) == 0);
        check("resume landed/guard: 0:03 for 12:28 not landed, save blocked",
                !StartLogic.resumeLanded(3000, 748000)
                && StartLogic.resumeLanded(746000, 748000)
                && StartLogic.resumeLanded(800000, 748000)
                && StartLogic.resumeLanded(0, 0)
                && StartLogic.resumeSaveBlocked(3000, 748000)
                && StartLogic.resumeSaveBlocked(3000, 45000)
                && StartLogic.resumeSaveBlocked(35000, 90000)
                && !StartLogic.resumeSaveBlocked(746000, 748000)
                && !StartLogic.resumeSaveBlocked(3000, 0));
        check("restart resume: pending > current > stored, dead=stored",
                StartLogic.restartResumeMs(900000, 3000, 1800000) == 900000
                && StartLogic.restartResumeMs(0, 600000, 1800000) == 600000
                && StartLogic.restartResumeMs(0, 0, 1800000) == 1800000
                && StartLogic.restartResumeMs(0, 0, 0) == 0);
        check("EAC3-JOC recognised as EAC3 (Built-in line + bypass)",
                "EAC3".equals(StartLogic.ffmpegAudioCodec("audio/eac3-joc"))
                && StartLogic.passthroughBypassPossible(true, "audio/eac3-joc")
                && !StartLogic.passthroughBypassPossible(false, "audio/eac3-joc"));
        check("AC3/DTS passthrough: direct-verified API33+ only, else PCM",
                !StartLogic.passthroughClaimed(true, 32, 1)
                && StartLogic.passthroughClaimed(true, 33, 1)
                && !StartLogic.passthroughClaimed(true, 34, 0)
                && !StartLogic.passthroughClaimed(false, 34, 1)
                && !StartLogic.passthroughClaimed(true, 28, 1));
        check("context click: API23+ only (minSdk 21)",
                !StartLogic.contextClickSupported(21)
                && !StartLogic.contextClickSupported(22)
                && StartLogic.contextClickSupported(23)
                && StartLogic.contextClickSupported(34));
        check("formats: successful empty auth clears, failed keeps",
                StartLogic.formatsAfterAuth("ts,m3u8", "", true)
                        .isEmpty()
                && StartLogic.formatsAfterAuth("ts,m3u8", "rtmp",
                        true).equals("rtmp")
                && StartLogic.formatsAfterAuth("ts,m3u8", null,
                        true).isEmpty()
                && StartLogic.formatsAfterAuth("ts,m3u8", "",
                        false).equals("ts,m3u8")
                && StartLogic.formatsAfterAuth("", "m3u8,ts",
                        true).equals("ts,m3u8"));
        check("server byte-format: Built-in success item-only",
                !StartLogic.learnServerFmtOnSuccess(
                        "Built-in", "", ".m3u8")
                && !StartLogic.learnServerFmtOnSuccess(
                        "Built-in", ".ts", ".m3u8")
                && !StartLogic.learnServerFmtOnSuccess(
                        "External", "", ".ts")
                && StartLogic.learnServerFmtOnSuccess(
                        "ExoPlayer2 2.19.1", "", ".ts")
                && StartLogic.learnServerFmtOnSuccess(
                        "ExoPlayer2 2.19.1", ".ts", ".ts")
                // Sniffed bytes win over Exo winning form.
                && !StartLogic.learnServerFmtOnSuccess(
                        "ExoPlayer2 2.19.1", ".ts", ".m3u8")
                && !StartLogic.learnServerFmtOnSuccess(
                        "IJK", "", ".ts")
                && !StartLogic.learnServerFmtOnSuccess(
                        "ExoPlayer2 2.19.1", "", ""));
        check("EAC3 passthrough: HDMI claim alone never enough",
                !StartLogic.eac3PassthroughClaimed(true, 28, 1)
                // getDirectPlaybackSupport is API 33+: API
                // 29-32 must never claim (NoSuchMethodError
                // killed the sink build, Ahmed 2026-12-17)
                && !StartLogic.eac3PassthroughClaimed(true, 32, 1)
                && StartLogic.eac3PassthroughClaimed(true, 33, 1)
                && !StartLogic.eac3PassthroughClaimed(true, 34, 0)
                && StartLogic.eac3PassthroughClaimed(true, 34, 1)
                && !StartLogic.eac3PassthroughClaimed(false, 34, 1));
        check("series press: last episode direct, finished -> next, never watched -> list",
                StartLogic.seriesDirectIndex(2, false, 28) == 2
                && StartLogic.seriesDirectIndex(2, true, 28) == 3
                && StartLogic.seriesDirectIndex(27, true, 28) == 27
                && StartLogic.seriesDirectIndex(-1, false, 28) == -1
                && StartLogic.seriesDirectIndex(0, false, 0) == -1);
        check("reconnect resume: live edge, VOD/Quran position kept",
                StartLogic.reconnectResumeMs(true, 60000, 0) == 0
                && StartLogic.reconnectResumeMs(false, 60000, 0) == 60000
                && StartLogic.reconnectResumeMs(false, 0, 45000) == 45000
                && StartLogic.reconnectResumeMs(false, -5, 0) == 0);
        // Ahmed photo 2026-12-17: Built-in dead on a 4K .mkv
        // movie, position = duration = 92:28:44.
        long absurd = (92L * 3600 + 28 * 60 + 44) * 1000;
        check("absurd VOD pos/dur never trusted, saved or sought",
                StartLogic.saneDurationMs(absurd, false) == 0
                && StartLogic.saneDurationMs(8924000, false) == 8924000
                && StartLogic.sanePositionMs(absurd, absurd, false) == 0
                && StartLogic.sanePositionMs(9000000, 8924000, false)
                        == 8924000
                && StartLogic.resumeSeekMs(absurd, absurd) == 0
                && StartLogic.resumeSeekMs(8924000, 8924000) == 0
                && StartLogic.resumeSeekMs(3600000, 8924000) == 3600000
                && StartLogic.resumeSeekMs(3600000, absurd) == 3600000
                && StartLogic.autoResumeMs(false, absurd, 0) == 0
                && StartLogic.autoResumeMs(false, 3600000, absurd)
                        == 3600000
                && StartLogic.reconnectResumeMs(false, absurd, 0) == 0
                && StartLogic.reconnectResumeMs(false, 0, absurd) == 0);
        int[] liveSmall = StartLogic.bufferDurationsMs("Small", true, false);
        int[] liveAuto = StartLogic.bufferDurationsMs("Auto", true, false);
        int[] liveLarge = StartLogic.bufferDurationsMs("Large", true, false);
        int[] preview = StartLogic.previewBufferDurationsMs();
        int[] vodAuto = StartLogic.bufferDurationsMs("Auto", false, false);
        check("live first frame fast at any cushion (automatic)",
                liveSmall[2] == 400 && liveAuto[2] == 400
                && liveLarge[2] == 400 && preview[2] == 250
                && StartLogic.adaptiveDurationsMs(45000, true, false)[2] == 400);
        check("live cushion steady min==max behind picture",
                liveSmall[0] == liveSmall[1] && liveSmall[0] == 8000
                && liveAuto[0] == liveAuto[1] && liveAuto[0] == 12000
                && liveLarge[0] == liveLarge[1] && liveLarge[0] == 30000
                && preview[0] == preview[1]);
        check("rebuffer resume breaks loop, capped, grows with cushion",
                liveSmall[3] == 1333 && liveAuto[3] == 2000
                && liveLarge[3] == 5000
                && StartLogic.rebufferMs(45000) == 5000
                && StartLogic.rebufferMs(6000) == 1200
                && preview[3] == 1333);
        check("byte ceiling guard grows with cushion/bitrate, capped",
                StartLogic.targetBufferBytesFor(6000, 8000000, true)
                        < StartLogic.targetBufferBytesFor(30000, 8000000, true)
                && StartLogic.targetBufferBytesFor(45000, 100000000, true)
                        == 96 * 1024 * 1024
                // Seed capped at FHD 12Mbps (was 25Mbps:
                // ahead understated 2-3x, proxy gates
                // distorted until PTS measurement; cap
                // resizes when the real rate lands).
                && StartLogic.targetBufferBytesFor(20000, 0, true)
                        > 40 * 1024 * 1024
                && StartLogic.assumedBitrateForCushionMs(20000)
                        == 12000000L
                && StartLogic.assumedBitrateForCushionMs(30000)
                        == 12000000L
                && StartLogic.targetBufferBytesFor(20000, 25000000, false)
                        > 48 * 1024 * 1024
                && StartLogic.targetBufferBytesFor(6000, 1000000, true)
                        == 12 * 1024 * 1024
                && StartLogic.targetBufferBytesFor(12000, 0, false, true)
                        == 8 * 1024 * 1024
                && StartLogic.targetBufferBytesFor(12000, 0, false)
                        == 48 * 1024 * 1024);
        check("manual buffer size: Auto learned, size exact, label/index",
                StartLogic.bufferSettingMs("") == 0
                && StartLogic.bufferSettingMs("junk") == 0
                && StartLogic.bufferSettingMs("20000") == 20000
                && StartLogic.effectiveCushionMs(20000, 8000) == 20000
                && StartLogic.effectiveCushionMs(0, 8000) == 8000
                && "Auto 15s".equals(StartLogic.bufferLabel("", 15000))
                && "20s".equals(StartLogic.bufferLabel("20000", 8000))
                && StartLogic.bufferIndex("20000") == 5
                && StartLogic.bufferIndex("") == 0
                && StartLogic.adaptiveDurationsMs(20000, true, false)[0] == 20000
                && StartLogic.adaptiveDurationsMs(20000, false, true)[0] == 20000);
        check("manual buffer range to 100s, Auto still capped 30s",
                StartLogic.BUFFER_VALUES_MS.length
                        == StartLogic.BUFFER_LABELS.length
                && StartLogic.BUFFER_VALUES_MS[
                        StartLogic.BUFFER_VALUES_MS.length - 1] == 100000
                && "100s".equals(StartLogic.BUFFER_LABELS[
                        StartLogic.BUFFER_LABELS.length - 1])
                && StartLogic.bufferSettingMs("40000") == 40000
                && StartLogic.bufferSettingMs("100000") == 100000
                && StartLogic.bufferSettingMs("999999") == 100000
                && StartLogic.bufferIndex("100000")
                        == StartLogic.BUFFER_VALUES_MS.length - 1
                && "100s".equals(StartLogic.bufferLabel("100000", 8000))
                && StartLogic.effectiveCushionMs(100000, 8000) == 100000
                // Auto paths never pass 30s on their own.
                && StartLogic.clampCushionMs(100000) == 30000
                && StartLogic.growCushionOnStall(30000) == 30000
                && StartLogic.parseCushionMs("100000") == 30000
                // Durations honour the pick, min never over max,
                // startup stays fast at 100s.
                && StartLogic.adaptiveDurationsMs(100000, true, false)[0]
                        == 100000
                && StartLogic.adaptiveDurationsMs(100000, true, false)[1]
                        == 100000
                && StartLogic.adaptiveDurationsMs(100000, true, false)[2]
                        == 400
                && StartLogic.adaptiveDurationsMs(100000, false, false)[0]
                        == 100000
                && StartLogic.adaptiveDurationsMs(100000, false, false)[1]
                        == 100000
                && StartLogic.adaptiveDurationsMs(100000, false, true)[1]
                        == 100000
                && StartLogic.previewBufferDurationsMs(100000)[0] == 100000
                && StartLogic.rebufferMs(100000) == 5000
                // Byte guard: low bitrate sizes for 100s, high
                // bitrate still stops at the heap cap.
                && StartLogic.targetBufferBytesFor(100000, 1000000, true)
                        > StartLogic.targetBufferBytesFor(30000, 1000000, true)
                && StartLogic.targetBufferBytesFor(100000, 100000000, true)
                        == 96 * 1024 * 1024
                // Loading guarantee capped at 15s: past it the
                // byte cap governs a 100s pick.
                && StartLogic.shouldContinueLoadingMs(14000, 100000,
                        999999999, 1000, false, 600, 4000)
                && !StartLogic.shouldContinueLoadingMs(20000, 100000,
                        999999999, 1000, false, 600, 4000)
                && StartLogic.shouldContinueLoadingMs(60000, 100000,
                        0, 1000, false, 600, 4000));
        check("vod startup fast, cushion behind picture",
                vodAuto[2] == 350 && vodAuto[1] == 24000 && vodAuto[3] == 1800);
        check("cushion initial: channel > account > legacy seed, clamped",
                StartLogic.initialCushionMs(20000, 9000, "Large") == 20000
                && StartLogic.initialCushionMs(0, 9000, "Large") == 9000
                && StartLogic.initialCushionMs(0, 0, "Large") == 30000
                && StartLogic.initialCushionMs(999999, 0, "Auto") == 30000
                && StartLogic.initialCushionMs(10, 0, "Auto") == 6000
                && StartLogic.parseCushionMs("18000") == 18000
                && StartLogic.parseCushionMs("junk") == 0
                && StartLogic.parseCushionMs(null) == 0);
        check("stall/rebuffer grow cushion, capped",
                StartLogic.growCushionOnStall(12000) == 20000
                && StartLogic.growCushionOnStall(45000) == 30000
                && StartLogic.growCushionOnRebuffer(12000, 1000) == 16000
                && StartLogic.growCushionOnRebuffer(12000, 5000) == 19000
                && StartLogic.growCushionOnRebufferEntry(12000) == 16000
                && StartLogic.growCushionOnRebufferEntry(45000) == 30000);
        check("clean shrink only after long clean + plenty ahead",
                StartLogic.shrinkCushionOnClean(20000, 60000, 16000) == 18000
                && StartLogic.shrinkCushionOnClean(20000, 30000, 16000) == 20000
                && StartLogic.shrinkCushionOnClean(20000, 60000, 5000) == 20000
                && StartLogic.shrinkCushionOnClean(6000, 90000, 6000) == 6000);
        check("network headroom adjusts cushion, unknown = no change",
                StartLogic.adjustCushionForNetwork(12000, 10000000, 10000000) == 14800
                && StartLogic.adjustCushionForNetwork(12000, 50000000, 10000000) == 11400
                && StartLogic.adjustCushionForNetwork(12000, 20000000, 10000000) == 12000
                && StartLogic.adjustCushionForNetwork(12000, 0, 10000000) == 12000
                && StartLogic.adjustCushionForNetwork(12000, 50000000, 0) == 12000);
        check("slow start grows cushion only, startup stays near-zero",
                StartLogic.cushionAfterStart(12000, 1500) == 15400
                && StartLogic.cushionAfterStart(12000, 500) == 12000
                && StartLogic.adaptiveDurationsMs(
                        StartLogic.cushionAfterStart(12000, 1500), true, false)[2] == 400);
        check("account cushion EMA smooths one bad channel",
                StartLogic.emaCushionMs(0, 20000) == 20000
                && StartLogic.emaCushionMs(12000, 20000) == 14000);
        check("load control start/continue decisions",
                StartLogic.shouldStartPlaybackMs(80, false, 80, 600)
                && !StartLogic.shouldStartPlaybackMs(79, false, 80, 600)
                && StartLogic.shouldStartPlaybackMs(600, true, 80, 600)
                && !StartLogic.shouldStartPlaybackMs(300, true, 80, 600)
                && StartLogic.shouldContinueLoadingMs(100, 12000, 0, 1000, false, 80, 600)
                && !StartLogic.shouldContinueLoadingMs(12000, 12000, 0, 1000, false, 80, 600)
                && !StartLogic.shouldContinueLoadingMs(7000, 12000, 2000, 1000, false, 80, 600)
                && StartLogic.shouldContinueLoadingMs(5000, 12000, 999999, 1000, false, 80, 600)
                && StartLogic.shouldContinueLoadingMs(50, 12000, 999999, 1000, false, 80, 600));
        check("preview stall watchdog after first frame",
                StartLogic.previewStalled(true, true, 10001, false)
                && !StartLogic.previewStalled(true, true, 9000, false)
                && StartLogic.previewStalled(true, true, 8001, true)
                && !StartLogic.previewStalled(false, true, 99999, false)
                && !StartLogic.previewStalled(true, false, 99999, false));
        check("quality cushion SD8 HD12 FHD15 4K20, grown kept",
                StartLogic.cushionForHeight(480) == 8000
                && StartLogic.cushionForHeight(720) == 12000
                && StartLogic.cushionForHeight(1080) == 15000
                && StartLogic.cushionForHeight(2160) == 20000
                && StartLogic.applyQualityCushion(12000, 8000, false) == 12000
                && StartLogic.applyQualityCushion(24800, 20000, false) == 24800
                && StartLogic.applyQualityCushion(24800, 15000, false) == 24800
                && StartLogic.applyQualityCushion(12000, 20000, false) == 20000
                && StartLogic.applyQualityCushion(25000, 8000, false) == 25000
                && StartLogic.applyQualityCushion(18000, 8000, true) == 18000);
        check("old scene: stale/behind live jumps edge, VOD never",
                StartLogic.liveEdgeAction(true, false, 4000, 0, false, false)
                        == StartLogic.EDGE_RESTART
                && StartLogic.liveEdgeAction(true, false, 0, 13000, true, false)
                        == StartLogic.EDGE_SEEK
                && StartLogic.liveEdgeAction(true, false, 0, 0, false, true)
                        == StartLogic.EDGE_RESTART
                && StartLogic.liveEdgeAction(true, false, 0, 4000, true, false)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveEdgeAction(false, false, 99999, 99999, false, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveEdgeAction(true, true, 99999, 99999, false, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.staleBehindMs(20000, 5000) == 15000
                && StartLogic.staleBehindMs(5000, 9000) == 0);
        check("quality tier by bitrate/name, height wins",
                StartLogic.cushionForBitrate(1500000) == 8000
                && StartLogic.cushionForBitrate(5000000) == 12000
                && StartLogic.cushionForBitrate(10000000) == 15000
                && StartLogic.cushionForBitrate(25000000) == 20000
                && StartLogic.cushionForName("beIN FHD") == 15000
                && StartLogic.cushionForName("beIN HD") == 12000
                && StartLogic.cushionForName("beIN SD") == 8000
                && StartLogic.cushionForName("beIN 4K") == 20000
                && StartLogic.cushionForName("beIN") == 0
                && StartLogic.qualityCushionMs(720, 25000000, "x 4K")
                        == 12000
                && StartLogic.qualityCushionMs(0, 0, "x FHD") == 15000);
        check("tier durations live/VOD/preview, fast start all",
                StartLogic.adaptiveDurationsMs(8000, true, false)[0] == 8000
                && StartLogic.adaptiveDurationsMs(20000, true, false)[0] == 20000
                && StartLogic.adaptiveDurationsMs(20000, true, false)[2] == 400
                && StartLogic.adaptiveDurationsMs(20000, true, false)[3] == 3333
                && StartLogic.adaptiveDurationsMs(8000, false, false)[0] == 8000
                && StartLogic.adaptiveDurationsMs(8000, false, false)[1] == 16000
                && StartLogic.adaptiveDurationsMs(20000, false, false)[1] == 40000
                && StartLogic.adaptiveDurationsMs(20000, false, false)[2] == 350
                && StartLogic.previewBufferDurationsMs(20000)[0] == 20000
                && StartLogic.previewBufferDurationsMs(20000)[2] == 250
                && StartLogic.previewBufferDurationsMs(20000)[3] == 3333
                && StartLogic.previewBufferDurationsMs(20000, 4)[3] > 3333);
        check("shrink/network never below quality tier floor",
                StartLogic.shrinkCushionOnClean(20000, 60000, 16000,
                        20000) == 20000
                && StartLogic.shrinkCushionOnClean(30000, 60000, 25000,
                        20000) == 27000
                && StartLogic.adjustCushionForNetwork(20000, 50000000,
                        10000000, 20000) == 20000);
        check("adopted carry never restarts for cushion, HLS seek only",
                StartLogic.adoptedLiveEdgeAction(true, false, 20000, false)
                        == StartLogic.EDGE_NONE
                && StartLogic.adoptedLiveEdgeAction(true, false, 30000, false)
                        == StartLogic.EDGE_NONE
                && StartLogic.adoptedLiveEdgeAction(true, false, 13000, true)
                        == StartLogic.EDGE_SEEK
                && StartLogic.adoptedLiveEdgeAction(true, false, 4000, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.adoptedLiveEdgeAction(false, false, 99999, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.adoptedLiveEdgeAction(true, true, 99999, true)
                        == StartLogic.EDGE_NONE);
        check("live edge pause threshold, short pause keeps scene",
                StartLogic.liveEdgeAction(true, false, 2000, 0, true,
                        false) == StartLogic.EDGE_NONE
                && StartLogic.liveEdgeAction(true, false, 2001, 0, true,
                        false) == StartLogic.EDGE_SEEK);
        check("HLS offset = cushion bank, no speed stretch",
                StartLogic.liveOffsetMs(28300)[0] == 28300
                && StartLogic.liveOffsetMs(12000)[0] == 12000
                && StartLogic.liveOffsetMs(12000)[1] == 6000
                && StartLogic.liveOffsetMs(12000)[2] == 24000
                && StartLogic.liveOffsetMs(100000)[0] == 100000
                && StartLogic.liveOffsetMs(0)[0] == 6000
                && StartLogic.staleBehindThresholdMs(28300) == 34300
                && StartLogic.staleBehindThresholdMs(0) == 12000
                && StartLogic.adoptedLiveEdgeAction(true, false,
                        28300, true, 28300) == StartLogic.EDGE_NONE
                && StartLogic.adoptedLiveEdgeAction(true, false,
                        40000, true, 28300) == StartLogic.EDGE_SEEK
                && StartLogic.liveEdgeAction(true, false, 0,
                        28300, true, false, 28300)
                        == StartLogic.EDGE_NONE
                && StartLogic.rebufferMs(30000) == 5000
                && StartLogic.rebufferMs(12000) == 2000
                && StartLogic.liveMinSpeed() == 1f
                && StartLogic.liveMaxSpeed() == 1f);
        String[] cfgCur = StartLogic.playerTestCfg(
                "current", "auto", "auto", "auto", "auto",
                "auto", "on", "off");
        String[] cfg110 = StartLogic.playerTestCfg(
                "day_1217_v110", "auto", "auto", "auto",
                "auto", "auto", "on", "off");
        check("offset rebake defer playing, now rebuffer",
                StartLogic.liveOffsetRebakeAction(12000,
                        cfgCur, 30000, true, false)
                        == StartLogic.OFFSET_REBAKE_DEFER
                && StartLogic.liveOffsetRebakeAction(12000,
                        cfgCur, 30000, true, true)
                        == StartLogic.OFFSET_REBAKE_NOW
                && StartLogic.liveOffsetRebakeAction(30000,
                        cfgCur, 30000, true, true)
                        == StartLogic.OFFSET_REBAKE_NONE
                && StartLogic.liveOffsetRebakeAction(12000,
                        cfgCur, 30000, false, true)
                        == StartLogic.OFFSET_REBAKE_NONE
                // Stored daily preset = current now.
                && "current".equals(cfg110[0])
                && StartLogic.liveOffsetRebakeAction(4000,
                        cfg110, 30000, true, true)
                        == StartLogic.OFFSET_REBAKE_NOW);
        check("hand-back cushion learned kept manual exact",
                StartLogic.handBackCushionMs(cfg110, 0,
                        15000, 30000, 0, false) == 30000
                && StartLogic.handBackCushionMs(cfgCur, 0,
                        0, 0, 0, false)
                        == StartLogic.PREVIEW_CUSHION_MS
                && StartLogic.handBackCushionMs(cfgCur,
                        45000, 15000, 30000, 0, true)
                        == 45000);
        check("ABR cap by smaller display side, 4K TV uncapped",
                StartLogic.videoCapHeight(2467, 1280) == 1080
                && StartLogic.videoCapHeight(1280, 720) == 720
                && StartLogic.videoCapHeight(3840, 2160) == 0
                && StartLogic.videoCapHeight(0, 0) == 0
                && StartLogic.videoCapHeightForDisplay(
                        1280, 720, 3840, 2160) == 0
                && StartLogic.videoCapHeightForDisplay(
                        1280, 720, 1920, 1080) == 1080
                && StartLogic.videoCapHeightForDisplay(
                        1280, 720, 0, 0) == 720);
        check("stall limit: Built-in live reconnects sooner",
                StartLogic.stallLimitMs(true, true, true) == 8000
                && StartLogic.stallLimitMs(true, true, false) == 10000
                && StartLogic.stallLimitMs(false, true, true) == 12000
                // Rebuffer time is not stall time (v201:
                // 7.2s rebuffer, stall+restart at its end):
                // frozen capped at since-end; never-ended
                // rebuffer (-1) still stalls; frozen long
                // after end still stalls.
                && StartLogic.stallFrozenMs(9000, 0) == 0
                && StartLogic.stallFrozenMs(9000, 1000) == 1000
                && StartLogic.stallFrozenMs(9000, -1) == 9000
                && StartLogic.stallFrozenMs(20000, 9000) == 9000
                && StartLogic.stallFrozenMs(3000, 9000) == 3000);
        check("live start timeout fast failover, later shorter",
                StartLogic.startTimeoutMs(true, 1) == 6000
                && StartLogic.startTimeoutMs(true, 2) == 4000
                && StartLogic.startTimeoutMs(false, 1) == 12000);
        check("renderer hang: rendered, banked, never ready",
                StartLogic.rendererHang(true, false, 18000,
                        4000, 4000)
                && StartLogic.rendererHang(true, false, 2000,
                        2000, 2000)
                && !StartLogic.rendererHang(true, true, 18000,
                        4000, 4000)
                && !StartLogic.rendererHang(false, false, 18000,
                        4000, 4000)
                && !StartLogic.rendererHang(true, false, 500,
                        4000, 4000)
                && !StartLogic.rendererHang(true, false, 18000,
                        500, 4000)
                && !StartLogic.rendererHang(true, false, 18000,
                        4000, 500)
                && StartLogic.renderedNeverReady(true, false)
                && !StartLogic.renderedNeverReady(true, true)
                && !StartLogic.renderedNeverReady(false, false));
        check("audio renderer hang + stall material gate",
                StartLogic.audioRendererHang(true, false, 2000,
                        2000, 2000)
                && !StartLogic.audioRendererHang(true, true,
                        18000, 4000, 4000)
                && !StartLogic.audioRendererHang(false, false,
                        18000, 4000, 4000)
                && !StartLogic.audioRendererHang(true, false,
                        500, 4000, 4000)
                && !StartLogic.audioRendererHang(true, false,
                        18000, 500, 4000)
                && !StartLogic.audioRendererHang(true, false,
                        18000, 4000, 500)
                && StartLogic.stallMaterialAheadMs(8000, 0)
                        == 2000
                && StartLogic.stallMaterialAheadMs(30000, 2)
                        == 6000
                && StartLogic.stallMaterialAheadMs(30000, 10)
                        == 6000);
        check("hang label suppresses form/UA, safe final step",
                StartLogic.rendererHangLabel(
                        "preview picture rendered but playback "
                                + "never started (renderer hang)")
                && StartLogic.rendererHangLabel(
                        "preview audio stalled with buffer "
                                + "ahead (audio renderer hang)")
                && !StartLogic.rendererHangLabel("preview stall")
                && !StartLogic.rendererHangLabel(null)
                // tunneling+SW, audio flip spent: safe next
                && StartLogic.previewHangSafeStep(
                        true, true, false, false, false, false)
                // earlier material step still available: no safe yet
                && !StartLogic.previewHangSafeStep(
                        true, true, true, false, false, false)
                && !StartLogic.previewHangSafeStep(
                        true, true, false, true, false, false)
                && !StartLogic.previewHangSafeStep(
                        true, true, false, false, true, false)
                // safe spent: same-material reconnect, no form/UA
                && !StartLogic.previewHangSafeStep(
                        true, true, false, false, false, true)
                && !StartLogic.previewHangSafeStep(
                        false, true, false, false, false, false)
                && !StartLogic.previewHangSafeStep(
                        true, false, false, false, false, false));
        check("frozen picture voice only + absurd ahead",
                StartLogic.frozenPicture(true, true, 18000, 10000)
                && StartLogic.frozenPicture(true, true, 5000, 4000)
                && !StartLogic.frozenPicture(true, true, 4999, 10000)
                && !StartLogic.frozenPicture(true, true, 18000, 3999)
                && !StartLogic.frozenPicture(true, false, 18000, 10000)
                && !StartLogic.frozenPicture(false, true, 18000, 10000)
                && StartLogic.frameStampDue(0, 1000)
                && !StartLogic.frameStampDue(1000, 1400)
                && StartLogic.frameStampDue(1000, 1500)
                && StartLogic.frozenWatchdogArmed(true, false, false)
                && !StartLogic.frozenWatchdogArmed(false, false, false)
                && StartLogic.healthyBudgetProof(10000, 0, 3000, 2000, true)
                && !StartLogic.healthyBudgetProof(5000, 0, 3000, 2000, true)
                && !StartLogic.healthyBudgetProof(20000, 1, 3000, 2000, true)
                && !StartLogic.healthyBudgetProof(20000, 0, 1000, 2000, true)
                && !StartLogic.stallDue(11000, 10000, 3000, 0)
                && StartLogic.stallDue(11000, 10000, 0, 0)
                && StartLogic.stallDue(11000, 10000, 3000, 2)
                && !StartLogic.cushionGrowAllowed(-1)
                && StartLogic.cushionGrowAllowed(1000)
                && !StartLogic.cushionGrowAllowed(5000)
                && StartLogic.frozenPictureLabel(
                        "picture frozen, audio playing (frozen picture)")
                && !StartLogic.frozenPictureLabel("preview stall")
                && StartLogic.absurdAheadMs(3933900)
                && StartLogic.absurdAheadMs(180001)
                && !StartLogic.absurdAheadMs(180000)
                && !StartLogic.absurdAheadMs(30000)
                && !StartLogic.absurdAheadMs(-1)
                && StartLogic.builtinOldSceneFrozen(4, 8000, 6000)
                && StartLogic.builtinOldSceneFrozen(5, 10000, 9000)
                && !StartLogic.builtinOldSceneFrozen(3, 8000, 6000)
                && !StartLogic.builtinOldSceneFrozen(4, 7999, 6000)
                && !StartLogic.builtinOldSceneFrozen(4, 8000, 5999));
        check("stale frame cover zap retry switch carry",
                StartLogic.staleFrameCover(true, false, false, false)
                && !StartLogic.staleFrameCover(true, true, false, false)
                && !StartLogic.staleFrameCover(true, false, true, false)
                && !StartLogic.staleFrameCover(true, false, false, true)
                && !StartLogic.staleFrameCover(false, false, false, false)
                && StartLogic.surfaceSampleProvesPicture(true, false)
                && StartLogic.surfaceSampleProvesPicture(false, true)
                && !StartLogic.surfaceSampleProvesPicture(false, false));
        check("frozen route: form only when really available",
                !StartLogic.frozenMaterialFirst(true, false, true)
                && StartLogic.frozenMaterialFirst(true, true, true)
                && StartLogic.frozenMaterialFirst(true, false, false)
                && StartLogic.frozenMaterialFirst(false, false, true)
                && StartLogic.frozenMaterialFirst(
                        true, false, true, true)
                && !StartLogic.frozenMaterialFirst(
                        true, false, true, false)
                && StartLogic.frozenFormEscapeAvailable(
                        "http://h/live/u/p/1.ts", 1,
                        new boolean[6], true, "")
                && !StartLogic.frozenFormEscapeAvailable(
                        "http://h/live/u/p/1.ts", 1,
                        new boolean[6], false, "")
                && !StartLogic.frozenFormEscapeAvailable(
                        "http://h/live/u/p/1.ts", 0,
                        new boolean[] {true, true, true,
                                true, true, true}, true, "")
                && !StartLogic.frozenFormEscapeAvailable(
                        "http://h/live/u/p/1.ts", 0,
                        new boolean[6], true, "ts")
                && !StartLogic.frozenFormEscapeAvailable(
                        "http://h/movie/u/p/1.mkv", 0,
                        new boolean[6], true, ""));
        check("builtin absurd window gate only",
                StartLogic.builtinAbsurdWindowMs(
                        3944000, 10000, true)
                && !StartLogic.builtinAbsurdWindowMs(
                        70000, 10000, true)
                && !StartLogic.builtinAbsurdWindowMs(
                        3944000, 10000, false)
                && !StartLogic.builtinAbsurdWindowMs(-1, 0, true)
                && !StartLogic.builtinAbsurdWindowMs(
                        3944000, -1, true));
        check("colour label real: HDR only PQ/HLG",
                StartLogic.colorLabel(1, 2, 3, 8)
                        .equals("BT709 SDR limited 8-bit")
                && StartLogic.colorLabel(6, 2, 6, 10)
                        .equals("HDR BT2020 PQ limited 10-bit")
                && StartLogic.colorLabel(6, 2, 7, 10)
                        .equals("HDR BT2020 HLG limited 10-bit")
                && StartLogic.colorLabel(2, 1, 3, 8)
                        .equals("BT601 SDR full 8-bit")
                && StartLogic.colorLabel(0, 0, 0, 0).isEmpty());
        check("zap no dead bypass: neighbour + wrap",
                StartLogic.zapIndex(5, 1, 10) == 6
                && StartLogic.zapIndex(5, -1, 10) == 4
                && StartLogic.zapIndex(9, 1, 10) == 0
                && StartLogic.zapIndex(0, -1, 10) == 9
                && StartLogic.zapIndex(0, 1, 1) == 0
                && StartLogic.zapIndex(3, 1, 0) == 3);
        check("speed reset bundled into SW hang retry",
                StartLogic.bundleSpeedResetOnSwHang(
                        "picture rendered but playback never "
                                + "started (renderer hang)", 1.5f)
                && StartLogic.bundleSpeedResetOnSwHang(
                        "audio stalled (audio renderer hang)",
                        0.5f)
                && !StartLogic.bundleSpeedResetOnSwHang(
                        "picture rendered (renderer hang)", 1f)
                && !StartLogic.bundleSpeedResetOnSwHang(
                        "no picture", 1.5f));
        check("preview/ladder waits short, no silent hang",
                StartLogic.PREVIEW_DELAY_MS == 120
                && StartLogic.PREVIEW_TIMEOUT_MS == 6000
                && StartLogic.previewTimeoutMs(1) == 6000
                && StartLogic.previewTimeoutMs(2) == 4000
                && StartLogic.previewTimeoutMs(4) == 4000
                && StartLogic.LADDER_THROTTLE_MS == 300);
        check("same-origin referer, no credentials",
                "http://h.example:8080/".equals(
                        StartLogic.refererFor(
                        "http://h.example:8080/live/u/p/1.ts"))
                && "https://h.example/".equals(
                        StartLogic.refererFor(
                        "https://user:pass@h.example/x.m3u8"))
                // Trim + case-insensitive scheme, lowercase out.
                && "https://h.example:8443/".equals(
                        StartLogic.refererFor(
                        "  HTTPS://h.example:8443/x  "))
                // Authority stops at ? and #: no token leak.
                && "http://h.example/".equals(
                        StartLogic.refererFor(
                        "http://h.example?token=secret"))
                && "http://h.example:8080/".equals(
                        StartLogic.refererFor(
                        "http://u:p@h.example:8080#frag"))
                // Space/control/empty host is junk.
                && StartLogic.refererFor(
                        "http://h example/x").isEmpty()
                && StartLogic.refererFor(
                        "http://h\u0001.example/x").isEmpty()
                && StartLogic.refererFor("http:///x").isEmpty()
                && StartLogic.refererFor(
                        "http://user@/x").isEmpty()
                && StartLogic.refererFor("rtmp://h/x").isEmpty()
                && StartLogic.refererFor(null).isEmpty()
                && StartLogic.refererFor("junk").isEmpty());
        check("full URL scan never probes beside a stream",
                StartLogic.fullScanAllowed(false, false)
                && !StartLogic.fullScanAllowed(true, false)
                && !StartLogic.fullScanAllowed(false, true)
                && !StartLogic.fullScanAllowed(true, true));
        // Photo 2026-12-26: waiting 0.1s, ready 3.6s,
        // picture 3.8s, rebuffer at +5s beside refresh.
        // Catalogue pauses prepare..first frame + 3s tail;
        // no frame expires at the 10s cap, never parks.
        check("catalogue pauses while stream starts",
                StartLogic.catalogueYieldDeadlineMs(1000, false)
                        == 11000
                && StartLogic.catalogueYieldDeadlineMs(4800, true)
                        == 7800
                && StartLogic.cataloguePaused(4799, 11000)
                && StartLogic.cataloguePaused(7799, 7800)
                && !StartLogic.cataloguePaused(7800, 7800)
                && !StartLogic.cataloguePaused(11000, 11000)
                && !StartLogic.cataloguePaused(1000, 0));
        // Evening photo: picture 1.2s, rebuffers 10 / 49.0s.
        // In-progress catalogue reads pause the whole
        // fullscreen watch, not only stream start; preview
        // (fullscreenActive false) keeps the start yield.
        check("panel gate pauses beside any stream",
                !StartLogic.panelPaused(99999, 0, false, false)
                && StartLogic.panelPaused(99999, 0, true, false)
                && StartLogic.panelPaused(99999, 0, false, true)
                && StartLogic.panelPaused(1000, 7800, false, false)
                && !StartLogic.panelPaused(7800, 7800, false, false));
        check("catalogue pauses whole fullscreen watch",
                StartLogic.cataloguePaused(99999, 0, true)
                && StartLogic.cataloguePaused(99999, 7800, true)
                && !StartLogic.cataloguePaused(99999, 0, false)
                && StartLogic.cataloguePaused(1000, 7800, false));
        // Built-in cushion is fictional (platform buffer):
        // repeated rebuffers offer one-tap Media3, never
        // auto, never on old Android / Quran / dead.
        check("built-in rebuffer switch line threshold",
                !StartLogic.builtInRebufferSwitchLine(
                        1, 9000, true, true, false, false)
                && !StartLogic.builtInRebufferSwitchLine(
                        2, 9000, true, true, false, false)
                && StartLogic.builtInRebufferSwitchLine(
                        2, 10000, true, true, false, false)
                && StartLogic.builtInRebufferSwitchLine(
                        3, 1000, true, true, false, false)
                && StartLogic.builtInRebufferSwitchLine(
                        10, 49000, true, true, false, false)
                && !StartLogic.builtInRebufferSwitchLine(
                        10, 49000, false, true, false, false)
                && !StartLogic.builtInRebufferSwitchLine(
                        10, 49000, true, false, false, false)
                && !StartLogic.builtInRebufferSwitchLine(
                        10, 49000, true, true, true, false)
                && !StartLogic.builtInRebufferSwitchLine(
                        10, 49000, true, true, false, true));
        check("repeat rebuffer waits longer, smooth resume",
                StartLogic.rebufferResumeMs(30000, 0) == 5000
                && StartLogic.rebufferResumeMs(30000, 1) == 5000
                && StartLogic.rebufferResumeMs(30000, 2) == 6000
                && StartLogic.rebufferResumeMs(30000, 3) == 6000
                && StartLogic.rebufferResumeMs(30000, 10) == 6000
                && StartLogic.rebufferResumeMs(8000, 10) == 4000);
        check("live http patience, segment-only retry",
                StartLogic.connectTimeoutMs(true) == 5000
                && StartLogic.readTimeoutMs(true) == 12000
                && StartLogic.loadRetryCount(true) == 0
                && StartLogic.loadRetryCount(false) == 0
                // Segment (1) one internal retry; manifest
                // (4), init (2), progressive-live (7) none.
                && StartLogic.segmentLoadRetryCount(1) == 1
                && StartLogic.segmentLoadRetryCount(4) == 0
                && StartLogic.segmentLoadRetryCount(2) == 0
                && StartLogic.segmentLoadRetryCount(7) == 0
                // Dead detection unchanged: start watchdog
                // still caps live attempts at 6s/4s.
                && StartLogic.startTimeoutMs(true, 1) == 6000
                && StartLogic.startTimeoutMs(true, 2) == 4000);

        System.out.println("QuranLogic details / download (v0.9.15)");
        check("v3 server maps to recitation code",
                "muhammad-minshawi/r4".equals(QuranLogic.codeFromV3Server(
                    "https://cdn.mp3quran.net/audio/muhammad-minshawi/r4/"))
                && "".equals(QuranLogic.codeFromV3Server(
                    "https://server10.mp3quran.net/minsh1387/"))
                && "".equals(QuranLogic.codeFromV3Server(null)));
        check("duration label",
                "28h 55m".equals(QuranLogic.durationLabel(104129000L))
                && "45m".equals(QuranLogic.durationLabel(45L*60000))
                && "".equals(QuranLogic.durationLabel(0)));
        check("revelation/wajh labels",
                "مكية".equals(QuranLogic.revelationLabel("makki"))
                && "مدنية".equals(QuranLogic.revelationLabel("madani"))
                && "جمع الأوجه".equals(QuranLogic.wajhLabel("jam_al_awjuh"))
                && "".equals(QuranLogic.wajhLabel("")));
        check("join details skips empties",
                ("\u2068a\u2069  ·  \u2068b\u2069")
                        .equals(QuranLogic.joinDetails("a", "", null, " b "))
                && "".equals(QuranLogic.joinDetails("", null)));
        check("bidi isolate wraps Arabic and Latin parts",
                "\u2068حفص عن عاصم\u2069".equals(
                        QuranLogic.isolate(" حفص عن عاصم "))
                && "".equals(QuranLogic.isolate(null))
                && "".equals(QuranLogic.isolate("  ")));
        check("mixed meta line keeps parts isolated",
                QuranLogic.joinDetails("Ibrahim Al-Akdar",
                        "1 recitation", "حفص عن عاصم",
                        "114 surahs recorded")
                        .equals("\u2068Ibrahim Al-Akdar\u2069  ·  "
                                + "\u20681 recitation\u2069  ·  "
                                + "\u2068حفص عن عاصم\u2069  ·  "
                                + "\u2068114 surahs recorded\u2069"));
        check("search still matches isolated text",
                QuranLogic.matches("حفص",
                        QuranLogic.joinDetails("Ibrahim", "حفص عن عاصم"))
                && QuranLogic.matches("ibrahim",
                        QuranLogic.joinDetails("Ibrahim Al-Akdar",
                                "حفص عن عاصم")));
        check("archival style label",
                "تسجيل قديم".equals(QuranLogic.styleLabel("archival")));

        System.out.println("End-of-media / repeat (v0.9.15)");
        check("quran surah end -> next, last wraps repeat-all",
                StartLogic.endAction(false, StartLogic.REPEAT_ALL, 0, 114, true)
                        == StartLogic.END_NEXT
                && StartLogic.endAction(false, StartLogic.REPEAT_ALL, 113, 114, true)
                        == StartLogic.END_WRAP);
        check("repeat one / off finished / live ladder",
                StartLogic.endAction(false, StartLogic.REPEAT_ONE, 113, 114, true)
                        == StartLogic.END_REPEAT_ONE
                && StartLogic.endAction(false, StartLogic.REPEAT_OFF, 0, 1, false)
                        == StartLogic.END_FINISHED
                && StartLogic.endAction(true, StartLogic.REPEAT_ALL, 0, 5, false)
                        == StartLogic.END_LADDER);
        check("movie end never auto-plays next catalogue movie",
                StartLogic.endAction(false, StartLogic.REPEAT_OFF, 0, 301, false)
                        == StartLogic.END_FINISHED
                && StartLogic.endAction(false, StartLogic.REPEAT_OFF, 0, 28, true)
                        == StartLogic.END_NEXT);
        check("repeat cycle All->One->Off->All",
                StartLogic.nextRepeatMode(StartLogic.REPEAT_ALL)
                        == StartLogic.REPEAT_ONE
                && StartLogic.nextRepeatMode(StartLogic.REPEAT_ONE)
                        == StartLogic.REPEAT_OFF
                && StartLogic.nextRepeatMode(StartLogic.REPEAT_OFF)
                        == StartLogic.REPEAT_ALL
                && "Repeat: All".equals(
                        StartLogic.repeatLabel(StartLogic.REPEAT_ALL)));

        check("ui state restore clamps tab/level",
                StartLogic.clampTab(2) == 2 && StartLogic.clampTab(9) == 0
                && StartLogic.clampTab(-1) == 0
                && StartLogic.clampLevel(2) == 2
                && StartLogic.clampLevel(5) == 0);

        System.out.println("ThemeLogic colours / cycle / contrast");
        check("six themes in order", ThemeLogic.count() == 6
                && ThemeLogic.name(0).equals("Red")
                && ThemeLogic.name(1).equals("Blue")
                && ThemeLogic.name(5).equals("Gold"));
        check("stored name maps, unknown/null -> Red",
                ThemeLogic.indexOf("Blue") == 1
                && ThemeLogic.indexOf(" gold ") == 5
                && ThemeLogic.indexOf("Pink") == 0
                && ThemeLogic.indexOf(null) == 0);
        check("theme cycle wraps both ends",
                ThemeLogic.cycle(5, 1) == 0
                && ThemeLogic.cycle(0, -1) == 5
                && ThemeLogic.cycle(2, 1) == 3);
        check("red palette unchanged (brand)",
                ThemeLogic.accent(0) == ThemeLogic.rgb(217, 45, 62)
                && ThemeLogic.selFill(0) == ThemeLogic.rgb(52, 24, 29));
        boolean distinct = true, contrastOk = true;
        int bg = ThemeLogic.rgb(10, 11, 14);
        for (int i = 0; i < ThemeLogic.count(); i++) {
            for (int j = i + 1; j < ThemeLogic.count(); j++)
                if (ThemeLogic.accent(i) == ThemeLogic.accent(j))
                    distinct = false;
            // Accent must read on near-black (focus ring / text)
            // and carry its on-accent text on a filled pill.
            if (ThemeLogic.contrast(ThemeLogic.accent(i), bg) < 3.0)
                contrastOk = false;
            if (ThemeLogic.contrast(ThemeLogic.onAccent(i),
                    ThemeLogic.accent(i)) < 3.5)
                contrastOk = false;
            if (ThemeLogic.contrast(ThemeLogic.accentDark(i), bg) < 2.0)
                contrastOk = false;
        }
        check("all theme accents distinct", distinct);
        check("contrast: accent on bg >=3, on-accent >=3.5", contrastOk);
        check("gold uses dark on-accent text, others light",
                ThemeLogic.contrast(ThemeLogic.onAccent(5),
                        ThemeLogic.rgb(0, 0, 0)) < 3.0
                && ThemeLogic.contrast(ThemeLogic.onAccent(1),
                        ThemeLogic.rgb(255, 255, 255)) < 1.5);

        System.out.println("ScrollLogic deep-scroll preservation (v0.9.19)");
        // Ahmed: wheel-scrolled to ~76 of 245 reciters, selection
        // still 0; a publish/paging notify must restore 76, not 0.
        check("wheel deep + stale selection needs restore",
                ScrollLogic.needsRestore(76, 87, 0, 245)
                && ScrollLogic.restoreFirst(76, 245) == 76);
        check("dpad selection visible: notify alone preserves",
                !ScrollLogic.needsRestore(76, 87, 80, 245)
                && !ScrollLogic.needsRestore(76, 87, 76, 245)
                && !ScrollLogic.needsRestore(76, 87, 87, 245));
        check("at top / empty never restores",
                !ScrollLogic.needsRestore(0, 11, 0, 245)
                && !ScrollLogic.needsRestore(76, 87, 0, 0)
                && ScrollLogic.restoreFirst(76, 0) == 0);
        // Selected/highlighted stays in place, never top
        // (Ahmed 2026-12-18): off-screen selection lands with
        // up to two context rows above; first rows offset 0;
        // short viewport still shows the selected row.
        check("select context offset, never top-pinned",
                ScrollLogic.contextOffset(0, 600, 48) == 0
                && ScrollLogic.contextOffset(1, 600, 48) == 48
                && ScrollLogic.contextOffset(9, 600, 48) == 96
                && ScrollLogic.contextOffset(9, 120, 48) == 72
                && ScrollLogic.contextOffset(9, 0, 48) == 96);
        check("restore selected keeps place in saved window",
                ScrollLogic.restoreSelOffset(10, -5, 13, 31, 600)
                        == 88
                && ScrollLogic.restoreSelOffset(10, 0, 10, 31, 600)
                        == 0
                && ScrollLogic.restoreSelOffset(10, 0, 4, 31, 600)
                        == 62);
        check("grid restore selected offset grows per row",
                ScrollLogic.restoreSelOffsetCols(10, -5, 19, 4,
                        100, 600) == 195
                && ScrollLogic.restoreSelOffsetCols(10, 0, 13, 4,
                        100, 600) == 0
                && ScrollLogic.selInWindow(10, 21, 19)
                && !ScrollLogic.selInWindow(10, 21, 4)
                && !ScrollLogic.selInWindow(10, 21, 22)
                && !ScrollLogic.selInWindow(10, 21, -1));
        // Notify anchor: selected category/channel/episode in
        // window re-anchors itself (stay place, never moved
        // up); wheel-scrolled away anchors first visible.
        check("notify anchor selected in window",
                ScrollLogic.notifyAnchor(0, 11, 8, 97789) == 8
                && ScrollLogic.notifyAnchor(76, 87, 80, 245) == 80);
        check("notify anchor wheel away first visible",
                ScrollLogic.notifyAnchor(76, 87, 0, 245) == 76
                && ScrollLogic.notifyAnchor(0, 11, -1, 245) == 0
                && ScrollLogic.notifyAnchor(0, 11, 8, 0) == -1);
        check("short menu wraps, long list never jumps top",
                ScrollLogic.menuWraps(9, 9)
                && ScrollLogic.menuWraps(9, 12)
                && !ScrollLogic.menuWraps(21, 9)
                && !ScrollLogic.menuWraps(1, 9)
                && ScrollLogic.preserveWindow(76, 245)
                && !ScrollLogic.preserveWindow(0, 245)
                && !ScrollLogic.preserveWindow(76, 0));
        check("restore clamps when list shrank",
                ScrollLogic.restoreFirst(240, 114) == 113
                && ScrollLogic.restoreFirst(-5, 114) == 0);
        // Simulate wheel scrolling 0 -> 240 in steps, with a
        // publish notify (selection stale at 0) at every step:
        // position must never reset.
        boolean simOk = true;
        int first = 0;
        for (int step = 0; step < 120; step++) {
            first = Math.min(240, first + 2);
            int last = Math.min(244, first + 11);
            if (ScrollLogic.needsRestore(first, last, 0, 245))
                first = ScrollLogic.restoreFirst(first, 245);
            if (first != Math.min(240, (step + 1) * 2)) simOk = false;
        }
        check("simulated wheel scroll to 240 with publish notifies",
                simOk && first == 240);
        // Paging: window 200, trigger near end, append, trim.
        check("paging trigger near window end",
                ScrollLogic.nearWindowEnd(76, 24, 200, 100)
                && ScrollLogic.nearWindowEnd(88, 12, 200, 100)
                && !ScrollLogic.nearWindowEnd(50, 12, 200, 100)
                && !ScrollLogic.nearWindowEnd(0, 12, 0, 100));
        check("trim only over cap and past dropped chunk",
                ScrollLogic.trimDrop(300, 1600, 200, 1500) == 200
                && ScrollLogic.trimDrop(100, 1600, 200, 1500) == 0
                && ScrollLogic.trimDrop(300, 1400, 200, 1500) == 0
                && ScrollLogic.firstAfterDrop(300, 200) == 100
                && ScrollLogic.absoluteIndex(200, 100) == 300);
        check("prepend shifts first by added, absolute index kept",
                ScrollLogic.firstAfterPrepend(10, 200) == 210
                && ScrollLogic.absoluteIndex(0, 210) == 210
                && ScrollLogic.firstAfterPrepend(0, 0) == 0);
        // Simulate paging through 100k catalogue: absolute index
        // of the top visible row only ever moves forward by the
        // scroll step, across appends and trims.
        boolean pageOk = true;
        int base = 0, win = 200, winFirst = 0, abs = 0;
        for (int step = 0; step < 2000 && abs < 5000; step++) {
            winFirst += 3; abs += 3;
            if (ScrollLogic.nearWindowEnd(winFirst, 12, win, 100)) {
                win += 200; // append next page
                int drop = ScrollLogic.trimDrop(winFirst, win, 200,
                        1500);
                if (drop > 0) {
                    win -= drop; base += drop;
                    winFirst = ScrollLogic.firstAfterDrop(winFirst,
                            drop);
                }
            }
            if (ScrollLogic.absoluteIndex(base, winFirst) != abs)
                pageOk = false;
        }
        check("simulated paging to 5000 keeps absolute position",
                pageOk && abs >= 5000);
        // Rebuild anchor by key (publish/search-clear/refresh).
        java.util.List<String> oldKeys = new java.util.ArrayList<>();
        java.util.List<String> newKeys = new java.util.ArrayList<>();
        for (int i = 0; i < 245; i++) oldKeys.add("reciter" + i);
        for (int i = 0; i < 245; i++)
            if (i != 10) newKeys.add("reciter" + i); // one removed
        check("anchor follows same key after rebuild",
                ScrollLogic.anchorAfterRebuild(oldKeys, newKeys, 76)
                        == 75
                && ScrollLogic.anchorAfterRebuild(oldKeys, oldKeys, 76)
                        == 76);
        check("anchor falls back clamped / none at top",
                ScrollLogic.anchorAfterRebuild(oldKeys,
                        java.util.Arrays.asList("a", "b"), 76) == 1
                && ScrollLogic.anchorAfterRebuild(oldKeys, newKeys, 0)
                        == -1
                && ScrollLogic.anchorAfterRebuild(oldKeys,
                        java.util.Collections.<String>emptyList(), 76)
                        == -1);

        System.out.println("Click regression (v0.9.20)");
        check("stale press flag expires, fresh press does not",
                ScrollLogic.pressStale(true, 1000, 1000 + 1201)
                && !ScrollLogic.pressStale(true, 1000, 1000 + 500)
                && !ScrollLogic.pressStale(false, 0, 99999)
                && ScrollLogic.pressStale(true, 0, 5000));
        check("category selection only moves when focused",
                ScrollLogic.mayMoveCategorySelection(true)
                && !ScrollLogic.mayMoveCategorySelection(false));
        check("quran row fits arabic title + sub, no clipping",
                ScrollLogic.quranRowDp(false) <= 42
                && ScrollLogic.quranRowDp(true)
                        > ScrollLogic.quranRowDp(false));
        System.out.println("Click regression (v0.9.21)");
        check("row clickable only with direct listener",
                ScrollLogic.rowClickable(true)
                && !ScrollLogic.rowClickable(false));
        check("dialog list rows never clickable (ListView owns click)",
                !ScrollLogic.dialogRowClickable());
        System.out.println("Search click regression (v0.9.22)");
        check("clickable rows track press on row, not only list",
                ScrollLogic.rowPressTrackingRequired(true)
                && !ScrollLogic.rowPressTrackingRequired(false));
        check("quran rows slim, title+sub fit",
                ScrollLogic.quranRowSlim(false)
                && ScrollLogic.quranRowSlim(true)
                && ScrollLogic.quranRowDp(false) <= 42);

        System.out.println("Guaranteed press (v0.9.24)");
        check("press up inside = click, long = long, scroll = none",
                ScrollLogic.pressDecision(1000, 1200, 2, 2, 28)
                        == ScrollLogic.PRESS_CLICK
                && ScrollLogic.pressDecision(1000, 1700, 0, 0, 28)
                        == ScrollLogic.PRESS_LONG
                && ScrollLogic.pressDecision(1000, 1200, 90, 0, 28)
                        == ScrollLogic.PRESS_NONE
                && ScrollLogic.pressDecision(0, 1200, 0, 0, 28)
                        == ScrollLogic.PRESS_NONE);
        check("quran single-view slim row, 10+ per screen",
                ScrollLogic.quranSingleViewRow()
                && ScrollLogic.quranRowMinDp(false) <= 42
                && ScrollLogic.quranRowsPerScreen(460, false) >= 10
                && ScrollLogic.quranRowMinDp(true)
                        > ScrollLogic.quranRowMinDp(false));
        System.out.println("One type scale every tab (v0.9.30)");
        // Ahmed: "Font size in Quran not same like other tabs".
        // Rendered Quran title = base x titleSpan, sub = base x
        // subSpan; both must equal home list/grid sizes exactly,
        // at every Size scale and column count.
        boolean typeSame = true;
        for (float sc : new float[]{0.82f, 1f, 1.22f}) {
            typeSame &= Math.abs(ScrollLogic.quranRowBaseSp(false, 4)
                    * ScrollLogic.quranTitleSpan() * sc
                    - ScrollLogic.listTitleSp() * sc) < 0.001f;
            typeSame &= Math.abs(ScrollLogic.quranRowBaseSp(false, 4)
                    * ScrollLogic.quranSubSpan(false, 4) * sc
                    - ScrollLogic.listMetaSp() * sc) < 0.001f;
            for (int cols = 1; cols <= 10; cols++) {
                typeSame &= Math.abs(
                        ScrollLogic.quranRowBaseSp(true, cols)
                        * ScrollLogic.quranTitleSpan() * sc
                        - ScrollLogic.gridTitleSp(cols) * sc) < 0.001f;
                typeSame &= Math.abs(
                        ScrollLogic.quranRowBaseSp(true, cols)
                        * ScrollLogic.quranSubSpan(true, cols) * sc
                        - ScrollLogic.gridMetaSp(cols) * sc) < 0.001f;
            }
        }
        check("quran font sizes = live/movies/series, all sizes/cols",
                typeSame);
        check("quran tab font = other tabs (13sp selected or not)",
                ScrollLogic.tabSp() == 13f);
        check("grid title 3 lines, card shorter (58dp below)",
                ScrollLogic.gridTitleLines() == 3
                        && ScrollLogic.gridBelowPosterDp() == 58
                        && ScrollLogic.gridPosterWidthPct() == 68
                        && ScrollLogic.gridPosterMaxDp() == 200
                        && ScrollLogic.quranRowDp(true) == 38
                        && ScrollLogic.gridTitleSp(6) < 12f
                        && ScrollLogic.gridTitleSp(5) < 14f);
        check("quran density = other tabs (cat/list row heights)",
                ScrollLogic.quranRowMinDp(false) == 34
                        && ScrollLogic.listRowDp() == 22
                && ScrollLogic.catRowDp() == 23
                && ScrollLogic.quranRowsPerScreen(460, false) >= 10);
        check("only one highlight: tab focus selects tab",
                ScrollLogic.tabFocusSelects(1, 0)
                && !ScrollLogic.tabFocusSelects(0, 0)
                && !ScrollLogic.tabFocusSelects(-1, 0));
        check("quran entry focus never bounces to live",
                // Ahmed v0.9.27: select Quran (3), entry focus
                // falls on Live (0) during build -> no select;
                // genuine D-pad focus after entry still selects.
                !ScrollLogic.tabFocusSelects(0, 3, true)
                && !ScrollLogic.tabFocusSelects(3, 0, true)
                && ScrollLogic.tabFocusSelects(0, 3, false)
                && ScrollLogic.tabFocusSelects(3, 0, false)
                && ScrollLogic.tabEntryFocusIndex(3) == 3
                && ScrollLogic.tabEntryFocusIndex(0) == 0
                && ScrollLogic.tabEntryFocusIndex(99) == 3);

        check("tab single press clicks, no focus-only first press",
                // Ahmed 2026-12-16: Quran focused over Live
                // content, needed a second press. Primary press
                // released inside clicks on UP; right-click and
                // release outside never click.
                ScrollLogic.tabPressClicksOnUp(true, false)
                && !ScrollLogic.tabPressClicksOnUp(true, true)
                && !ScrollLogic.tabPressClicksOnUp(false, false)
                && !ScrollLogic.tabPressClicksOnUp(false, true));

        check("quran continue resume label first, pct/no pct",
                QuranLogic.resumeLabel(748_000, 2_992_000)
                        .equals("\u25b6 12:28 \u00b7 25%")
                && QuranLogic.resumeLabel(748_000, 0)
                        .equals("\u25b6 12:28")
                && QuranLogic.resumeLabel(0, 1000).isEmpty());
        check("quran continue latest per recitation, like series",
                QuranLogic.continueGroupKey(
                        QuranLogic.surahKey("ibrahim/r1", 2))
                        .equals(QuranLogic.continueGroupKey(
                                QuranLogic.surahKey("ibrahim/r1", 1)))
                && !QuranLogic.continueGroupKey(
                        QuranLogic.surahKey("ibrahim/r1", 2))
                        .equals(QuranLogic.continueGroupKey(
                                QuranLogic.surahKey("ibrahim/r2", 2)))
                && !QuranLogic.continueGroupKey(
                        QuranLogic.radioKey("74"))
                        .equals(QuranLogic.continueGroupKey(
                                QuranLogic.radioKey("75")))
                && QuranLogic.continueGroupKey(
                        QuranLogic.reciterKey("ibrahim")).isEmpty()
                && QuranLogic.continueGroupKey("acct:0:1").isEmpty()
                && QuranLogic.continueGroupKey(null).isEmpty());
        check("continue label number once, no 111.111",
                QuranLogic.dedupeNumberLabel("111. 111. سورة المسد")
                        .equals("111.  سورة المسد")
                && QuranLogic.numberedLabel(111, "111. سورة المسد")
                        .equals("111.  سورة المسد")
                && QuranLogic.numberedLabel(3, "Channel")
                        .equals("3.  Channel"));

        check("account reorder up/down bounds",
                ScrollLogic.accountMoveTarget(1, -1, 3) == 0
                && ScrollLogic.accountMoveTarget(1, 1, 3) == 2
                && ScrollLogic.accountMoveTarget(0, -1, 3) == -1
                && ScrollLogic.accountMoveTarget(2, 1, 3) == -1);
        check("server click menu open/edit/order/delete",
                java.util.Arrays.equals(ScrollLogic.serverMenuItems(),
                        new String[]{"Open", "Edit", "Delete"})
                && ScrollLogic.serverPositionLabel(4, 7).equals("5 of 7")
                && ScrollLogic.serverPositionLabel(0, 7).equals("1 of 7")
                && ScrollLogic.serverPositionLabel(6, 7).equals("7 of 7")
                && ScrollLogic.serverPositionLabel(9, 7).equals("7 of 7")
                && ScrollLogic.serverPositionLabel(0, 0).isEmpty());
        // Single account must be an expression, never a bare
        // integer: SQLite ORDER BY 0 is an out-of-range column
        // ordinal and killed every single-account list in
        // v0.9.136 ("Could not load list" photo). (0)/+0 too.
        check("server order drives category/item SQL order",
                ScrollLogic.acctOrderCase(1).equals("0+0")
                && ScrollLogic.acctOrderCase(0).equals("0+0")
                && ScrollLogic.acctOrderCase(3).equals(
                        "CASE acctId WHEN ? THEN 0 WHEN ? THEN 1"
                        + " WHEN ? THEN 2 ELSE 3 END"));
        check("focus outline only, transparent fill everywhere",
                ThemeLogic.focusFillAlpha() == 0);

        System.out.println("One highlight total (v0.9.27)");
        // Ahmed screenshot: Live=0 selected fill, Series=2 focus
        // outline, Quran=3 mouse-hover outline = three highlights.
        HighlightLogic.Arbiter arb = new HighlightLogic.Arbiter();
        check("selected alone paints (one)",
                HighlightLogic.visibleCount(arb, 0, -1, -1) == 1);
        arb.claim(2, HighlightLogic.KIND_PILL); // focus Series pill
        check("focus suppresses selected fill (one)",
                HighlightLogic.visibleCount(arb, 0, 2, -1) == 1
                && arb.isHighlighted(2)
                && !arb.selectionMayPaint(0));
        arb.claim(3, HighlightLogic.KIND_PILL); // Quran pill
        check("hover suppresses focus+selected (one, screenshot)",
                HighlightLogic.visibleCount(arb, 0, 2, 3) == 1
                && arb.isHighlighted(3));
        arb.release(3, 2, HighlightLogic.KIND_PILL); // mouse leaves
        check("hover release falls back to focus (one)",
                HighlightLogic.visibleCount(arb, 0, 2, -1) == 1
                && arb.isHighlighted(2));
        arb.release(2, -1); // focus leaves: selected fill returns
        check("focus release falls back to selected (one)",
                HighlightLogic.visibleCount(arb, 0, -1, -1) == 1
                && arb.selectionMayPaint(0));
        arb.claim(0, HighlightLogic.KIND_PILL); // selected tab
        check("focused selected tab is one highlight",
                HighlightLogic.visibleCount(arb, 0, 0, -1) == 1
                && arb.selectionMayPaint(0));
        arb.claim(5, HighlightLogic.KIND_PILL); arb.release(2, -1); // non-owner release: no-op
        // Both lists (Ahmed 2026-12-18): applied category /
        // season fill stays while the other list owns the
        // outline; selected tab fill stays while a list or
        // search owns it; only another pill suppresses it.
        HighlightLogic.Arbiter both =
                new HighlightLogic.Arbiter();
        both.claim(20, HighlightLogic.KIND_ROW); // browsing items
        check("category+tab fill stay, item outline (both)",
                both.selectionMayPaint(10, HighlightLogic.KIND_CAT)
                && both.selectionMayPaint(0,
                        HighlightLogic.KIND_PILL)
                && both.isHighlighted(20)
                && !both.selectionMayPaint(21,
                        HighlightLogic.KIND_ROW));
        both.claim(30, HighlightLogic.KIND_DIALOG); // episode nav
        check("season+episode checked fill stay (both)",
                both.selectionMayPaint(31,
                        HighlightLogic.KIND_DIALOG)
                && both.isHighlighted(30));
        both.claim(2, HighlightLogic.KIND_PILL); // Series focus
        check("pill focus suppresses selected tab fill only",
                !both.selectionMayPaint(0, HighlightLogic.KIND_PILL)
                && both.selectionMayPaint(10,
                        HighlightLogic.KIND_CAT));
        // Previewing channel row (Ahmed photo 2026-12-20):
        // applied fill paints while categories/focus own the
        // outline; plain row selection still yields.
        both.claim(40, HighlightLogic.KIND_CAT);
        check("previewing row applied fill stays",
                both.selectionMayPaint(41,
                        HighlightLogic.KIND_ROW, true)
                && !both.selectionMayPaint(42,
                        HighlightLogic.KIND_ROW, false));
        // Channels dialog current category (Ahmed photo
        // 2026-12-20): exact identity wins over a same-named
        // category on another server; name only with no id.
        java.util.List<String> catIdsT = java.util.Arrays.asList(
                null, "a1|9", "a2|9", "a2|10");
        java.util.List<String> catLabelsT = java.util.Arrays.asList(
                "All  ·  8", "X · Sports  ·  39",
                "N · Sports  ·  12", "N · Movies  ·  5");
        check("current category exact id, not same name",
                HighlightLogic.currentCatEntry(catIdsT, "a2|9",
                        catLabelsT, "X · Sports") == 2);
        check("current category id absent, no name steal",
                HighlightLogic.currentCatEntry(catIdsT, "a3|9",
                        catLabelsT, "Sports") == -1);
        check("current category name fallback trimmed/prefix",
                HighlightLogic.currentCatEntry(catIdsT, "",
                        catLabelsT, " Sports ") == 1
                && HighlightLogic.currentCatEntry(catIdsT, null,
                        catLabelsT, "All") == -1);
        both.clearStale(-1, -1); // owner vanished (dialog/hidden)
        check("stale owner cleared, fills return",
                both.owner() < 0
                && both.selectionMayPaint(0,
                        HighlightLogic.KIND_PILL));
        check("non-owner release keeps owner (one)",
                arb.isHighlighted(5)
                && HighlightLogic.visibleCount(arb, 0, -1, 5) == 1);

        System.out.println("Server badge in All accounts (v0.9.31)");
        check("badge in All accounts",
                ScrollLogic.serverBadge(true, false, "N").equals("N"));
        check("badge in all-accounts search",
                ScrollLogic.serverBadge(false, true, " MH ").equals("MH"));
        check("no badge single account",
                ScrollLogic.serverBadge(false, false, "N").isEmpty());
        check("no badge unknown/blank name",
                ScrollLogic.serverBadge(true, false, null).isEmpty()
                && ScrollLogic.serverBadge(true, false, "  ").isEmpty());
        check("account button shows name main+Quran",
                ScrollLogic.accountButtonLabel(true, false, "X")
                        .equals("Account X")
                && ScrollLogic.accountButtonLabel(true, true, "X")
                        .equals("Account All")
                && ScrollLogic.accountButtonLabel(false, false, "")
                        .equals("Add account")
                && ScrollLogic.accountButtonLabel(true, false, " ")
                        .equals("Account"));

        System.out.println("Default aspect Fill (v0.9.33)");
        check("unset default is Fill",
                AspectLogic.isFill("", null)
                && AspectLogic.isFill(null, "")
                && AspectLogic.DEFAULT.equals("Fill")
                && AspectLogic.normalize(null).equals("Fill")
                && AspectLogic.normalize("junk").equals("Fill"));
        check("stored Fit persists, stored Fill persists",
                !AspectLogic.isFill("", "Fit")
                && AspectLogic.isFill("", "Fill"));
        check("per-item choice wins over default",
                !AspectLogic.isFill("Fit", "Fill")
                && AspectLogic.isFill("Fill", "Fit"));
        check("one-time migration to Fill only once",
                AspectLogic.migrateToFill(false)
                && !AspectLogic.migrateToFill(true));
        check("button label is the value, not Aspect",
                AspectLogic.label(true).equals("Fill")
                && AspectLogic.label(false).equals("Fit"));
        int[] fillS = AspectLogic.surfaceSize(true, 640, 480, 1920, 1080);
        int[] fitS = AspectLogic.surfaceSize(false, 640, 480, 1920, 1080);
        int[] wideFit = AspectLogic.surfaceSize(false, 2560, 1080, 1920, 1080);
        int[] unknown = AspectLogic.surfaceSize(true, 0, 0, 1920, 1080);
        int[] wideFill = AspectLogic.surfaceSize(true, 1920, 816, 1280, 720);
        int[] tallFill = AspectLogic.surfaceSize(true, 720, 1280, 1280, 720);
        check("Fill = whole surface, Fit letterboxes",
                fillS[0] == 1920 && fillS[1] == 1080
                && fitS[0] == 1440 && fitS[1] == 1080
                && wideFit[0] == 1920 && wideFit[1] == 810
                && wideFill[0] == 1280 && wideFill[1] == 720
                && tallFill[0] == 1280 && tallFill[1] == 720
                && unknown[0] == 1920 && unknown[1] == 1080);
        // Fill crop-scales on real mismatch only (film
        // 1920x816 full screen, no bars); equal aspect
        // FIT; Fit always FIT. Cover-surface sizing
        // letterboxed again v195-v197, do not restore.
        check("Fill crops mismatch, equal aspect fits",
                AspectLogic.scalingMode(true) == 2
                && AspectLogic.scalingMode(false) == 1
                && AspectLogic.scalingMode(true,
                        1920, 1080, 1280, 720) == 1
                && AspectLogic.scalingMode(true,
                        1920, 1088, 1280, 720) == 1
                && AspectLogic.scalingMode(true,
                        1920, 816, 1280, 720) == 2
                && AspectLogic.scalingMode(false,
                        1920, 800, 1280, 720) == 1
                && AspectLogic.scalingMode(true,
                        0, 0, 1280, 720) == 2);

        System.out.println("Black screen + seconds (unbuilt, Ahmed)");
        check("duration in seconds not ms",
                StartLogic.formatSeconds(1038).equals("1.0s")
                && StartLogic.formatSeconds(250).equals("0.3s")
                && StartLogic.formatSeconds(0).equals("0.0s")
                && StartLogic.formatSeconds(12000).equals("12.0s")
                && StartLogic.formatSeconds(-5).equals("0.0s"));
        check("black live advancing fails over at 2.5s",
                StartLogic.shouldFailNoPicture(true, false, true, false,
                        true, false, true, 2501, true)
                && !StartLogic.shouldFailNoPicture(true, false, true, false,
                        true, false, true, 2499, true));
        check("uniform green frame is decoder failure, pitch is not",
                StartLogic.isUniformGreenFrame(greenSamples(0, 255, 0))
                && StartLogic.isUniformGreenFrame(greenSamples(4, 160, 8))
                // Dark green screen missed by old floor.
                && StartLogic.isUniformGreenFrame(greenSamples(10, 110, 10))
                && !StartLogic.isUniformGreenFrame(greenSamples(70, 140, 60))
                && !StartLogic.isUniformGreenFrame(greenSamples(0, 255, 0, true))
                && !StartLogic.isUniformGreenFrame(new int[4])
                && !StartLogic.isUniformGreenFrame(null)
                && StartLogic.isGreenCurtainFrame(
                        curtainSamples(0, 255, 0), 32, 18)
                && !StartLogic.isGreenCurtainFrame(
                        curtainSamples(70, 140, 60), 32, 18)
                && !StartLogic.isGreenCurtainFrame(null, 32, 18)
                // Green HW -> plain SW same audio; explicit
                // pick flips audio, never overridden.
                && StartLogic.greenMatrixStep(false, false,
                        false, "Auto", true)
                        == StartLogic.DECODE_STEP_PLAIN_SW
                && StartLogic.greenMatrixStep(true, false,
                        false, "Auto", true)
                        == StartLogic.DECODE_STEP_PLAIN_HW
                && StartLogic.greenMatrixStep(false, false,
                        false, "Hardware", true)
                        == StartLogic.DECODE_STEP_FLIP_AUDIO);
        check("no-picture never cuts before full five",
                !StartLogic.shouldExhaustNoPicture(999999, false, 0,
                        true, false)
                && !StartLogic.shouldExhaustNoPicture(999999, false, 2,
                        true, false)
                && !StartLogic.shouldExhaustNoPicture(999999, false, 4,
                        true, false)
                && !StartLogic.shouldExhaustNoPicture(999999, false, 4,
                        false, false)
                && StartLogic.shouldExhaustNoPicture(999999, false, 5,
                        true, false)
                && !StartLogic.shouldExhaustNoPicture(999999, true, 5,
                        true, false)
                && !StartLogic.shouldExhaustNoPicture(999999, false, 5,
                        true, true));
        check("black while buffering (not playing) still fails over",
                StartLogic.shouldFailNoPicture(true, false, true, false,
                        false, true, false, 5000, true));
        check("rendered / audio-only / paused never no-picture",
                !StartLogic.shouldFailNoPicture(true, true, true, false,
                        true, false, true, 60000, true)
                && !StartLogic.shouldFailNoPicture(true, false, false, false,
                        true, false, true, 60000, true)
                && !StartLogic.shouldFailNoPicture(true, false, true, true,
                        false, true, false, 60000, true)
                && !StartLogic.shouldFailNoPicture(false, false, true, false,
                        false, true, false, 60000, true));
        check("VOD black limit 5.0s",
                StartLogic.noPictureLimitMs(false) == 5000
                && StartLogic.shouldFailNoPicture(true, false, true, false,
                        true, false, true, 5001, false));
        check("built-in explicit video track select",
                StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{false, true, false}, -1) == 1
                && StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{true, false}, 0) == -1
                && StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{false, false}, -1) == -1
                && StartLogic.builtInVideoTrackToSelect(
                        null, -1) == -1);
        check("built-in audio-only HEVC suspect, radio exempt",
                StartLogic.builtInAudioOnlyNoPicture(true, false,
                        true, 0, "beIN SPORTS 1 8K", "")
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Channel", "Sports FHD")
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Movie", "")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Quran Radio HD", "")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Radio Station", "")
                && !StartLogic.builtInAudioOnlyNoPicture(false,
                        false, true, 0, "beIN SPORTS 1 8K", "")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        true, true, 0, "Radio", ""));
        check("video track select: stale index, supported first",
                StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{false, true}, 7) == 1
                && StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{false, true}, 0) == 1
                && StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{true, true}, -1,
                        new boolean[]{false, true}) == 1
                && StartLogic.builtInVideoTrackToSelect(
                        new boolean[]{true, true}, -1,
                        new boolean[]{false, false}) == 0);
        check("quality tag is a token, not substring/frequency",
                StartLogic.hasVideoQualityTag("beIN SPORTS 1 HD")
                && StartLogic.hasVideoQualityTag("[FHD] Channel")
                && StartLogic.hasVideoQualityTag("Channel 1080p")
                && StartLogic.hasVideoQualityTag("Channel HDTV")
                && StartLogic.hasVideoQualityTag("Channel 4KTV")
                && !StartLogic.hasVideoQualityTag("Al Mahdi")
                && !StartLogic.hasVideoQualityTag("720 AM")
                && !StartLogic.hasVideoQualityTag("1080 AM")
                && !StartLogic.hasVideoQualityTag("HDMI Channel")
                && !StartLogic.hasVideoQualityTag("Channel 24K"));
        check("audio-only suspect: catch-up, radio, audio file",
                // catch-up HD (liveFamily, kind 0) suspect,
                // catch-up radio exempt, Arabic radio exempt
                StartLogic.builtInAudioOnlyNoPicture(true, false,
                        true, 0, "beIN HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Quran Radio", "HD", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0,
                        "\u0627\u0630\u0627\u0639\u0629 HD",
                        "", ".ts")
                // Untagged Live TV is TV by section: suspect
                // (sound-only photo, tracks video 0 audio 1);
                // radio by category label still exempt
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Al Mahdi", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Al Mahdi", "Radio", ".ts")
                // audio file in movie catalogue: never suspect
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Audiobook", "", ".mp3")
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Movie", "", ".mkv")
                // movie named Radio is still a movie
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Radio", "", ".mp4"));
        check("manual switch carry: HW-bad survives Built-in",
                // HW decoding-failed + dropped 186, Built-in
                // played, return must be plain SW capped,
                // never full HW cushion 25s
                StartLogic.switchHwBad(true, 186, 186, false)
                && StartLogic.switchHwBad(false, 50, 0, false)
                && !StartLogic.switchHwBad(true, 186, 186, true)
                && !StartLogic.switchHwBad(false, 49, 49, false)
                && StartLogic.switchVideoSw("Auto", false,
                        false, true)
                && StartLogic.switchVideoSw("Auto", false,
                        true, false)
                && !StartLogic.switchVideoSw("Hardware",
                        false, true, true)
                && StartLogic.switchVideoSw("Software",
                        false, false, false)
                && !StartLogic.switchVideoSw("Auto", false,
                        false, false)
                && StartLogic.switchSafe(false, true, false)
                && StartLogic.switchSafe(false, false, true)
                && StartLogic.switchSafe(true, false, false)
                && !StartLogic.switchSafe(false, false, false)
                && StartLogic.switchCushionMs(25000, 0, true)
                        == StartLogic.CUSHION_DEFAULT_MS
                && StartLogic.switchCushionMs(25000, 30000,
                        true) == 25000
                && StartLogic.switchCushionMs(25000, 0,
                        false) == 25000);
        check("start timeout with bytes: form first, then material",
                // Photo: TS ahead 3.7s timeout (form escape),
                // HLS timeout again (material, not form/UA)
                !StartLogic.startTimeoutMaterial(false, false,
                        false, false, 3700, false, false, 0)
                && StartLogic.startTimeoutMaterial(false, false,
                        false, false, 3700, false, false, 1)
                && StartLogic.startTimeoutMaterial(false, false,
                        true, false, 0, false, false, 1)
                && StartLogic.startTimeoutMaterial(false, false,
                        false, true, 0, false, false, 2)
                // No bytes/tracks/decoder: network, unchanged
                && !StartLogic.startTimeoutMaterial(false, false,
                        false, false, 0, false, false, 1)
                && !StartLogic.startTimeoutMaterial(false, false,
                        false, false, 1999, false, false, 1)
                // Ready/rendered/Quran/radio: other paths own it
                && !StartLogic.startTimeoutMaterial(true, false,
                        true, true, 9000, false, false, 1)
                && !StartLogic.startTimeoutMaterial(false, true,
                        true, true, 9000, false, false, 1)
                && !StartLogic.startTimeoutMaterial(false, false,
                        true, true, 9000, true, false, 1)
                && !StartLogic.startTimeoutMaterial(false, false,
                        true, true, 9000, false, true, 1));
        check("tag/radio tokens: HDR, codec, Radiology, 1720P",
                StartLogic.hasVideoQualityTag("beIN HDR")
                && StartLogic.hasVideoQualityTag("Channel HEVC")
                && StartLogic.hasVideoQualityTag("Channel H265")
                && !StartLogic.hasVideoQualityTag("Channel 1720P")
                && StartLogic.hasVideoQualityTag("Channel 720p60")
                // Radiology is not radio: HD suspect stands
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Radiology HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "FM-Radio HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0,
                        "\u0625\u0630\u0627\u0639\u064a HD",
                        "", ".ts"));
        check("audio ext reachable via addressExt",
                ".wma".equals(StartLogic.addressExt(
                        "http://h/a.wma?x=1"))
                && ".amr".equals(StartLogic.addressExt(
                        "http://h/a.amr"))
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Audiobook", "",
                        StartLogic.addressExt("http://h/a.wma"))
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Audiobook", "",
                        StartLogic.addressExt("http://h/a.mp2")));
        check("built-in track summary line, old Android ?",
                StartLogic.builtInTrackSummaryLine(1, 2,
                        "video/hevc", 0, 1920, 1080).equals(
                        "built-in tracks video 1 video/hevc "
                        + "selected 0 \u00b7 audio 2 "
                        + "\u00b7 1920x1080")
                && StartLogic.builtInTrackSummaryLine(0, 1,
                        "", -2, 0, 0).contains("selected ?"));
        check("tag/radio/ext/cushion audit v0.9.134 follow-up",
                StartLogic.hasVideoQualityTag("beIN 1080i")
                && StartLogic.hasVideoQualityTag("Channel 720i")
                && StartLogic.hasVideoQualityTag("Channel FULLHD")
                && StartLogic.hasVideoQualityTag("Channel UltraHD")
                && StartLogic.hasVideoQualityTag("Channel H.265")
                && StartLogic.hasVideoQualityTag("Channel x265")
                && !StartLogic.hasVideoQualityTag("1080 AM")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Webradio HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Radios HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0,
                        "\u0627\u0630\u0627\u0639\u0627\u062a HD",
                        "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0,
                        "\u0627\u0630\u0627\u0639\u0647 HD",
                        "", ".ts")
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, 0, "Radiology HD", "", ".ts")
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Audiobook", "",
                        StartLogic.addressExt("http://h/a.m4b"))
                && !StartLogic.builtInAudioOnlyNoPicture(true,
                        false, false, 1, "Audiobook", "",
                        StartLogic.addressExt("http://h/a.3ga"))
                && StartLogic.externalMimeForUrl(
                        "http://h/a.wma", false)
                        .startsWith("audio/")
                && StartLogic.externalMimeForUrl(
                        "http://h/a.m4b", false)
                        .startsWith("audio/")
                && StartLogic.cushionForName("Al Mahdi") == 0
                && StartLogic.cushionForName("Thursday") == 0
                && StartLogic.cushionForName("720 AM") == 0
                && StartLogic.cushionForName("1080 AM") == 0
                && StartLogic.cushionForName("Channel 24K") == 0
                && StartLogic.cushionForName("beIN HD") == 12000
                && StartLogic.cushionForName("beIN 1080i") == 15000);
        check("only rendered frame (or Quran) proves picture",
                StartLogic.pictureProven(true, false)
                && !StartLogic.pictureProven(false, false)
                && StartLogic.pictureProven(false, true));

        System.out.println("Side arrows only (unbuilt, Ahmed)");
        check("side Previous is up arrow only, Next down arrow only",
                StartLogic.SIDE_PREV_LABEL.equals("\u25b2")
                && StartLogic.SIDE_NEXT_LABEL.equals("\u25bc")
                && StartLogic.SIDE_PREV_LABEL.length() == 1
                && StartLogic.SIDE_NEXT_LABEL.length() == 1);
        check("side arrows slim but tappable",
                StartLogic.SIDE_ARROW_W_DP < 108
                && StartLogic.SIDE_ARROW_W_DP >= 44
                && StartLogic.SIDE_ARROW_H_DP >= 40);

        System.out.println("Player Info (top bar + info box)");
        check("info button label is Info",
                StartLogic.INFO_LABEL.equals("Info"));
        check("Test beside Player, Auto beside Test, clear labels",
                StartLogic.TEST_LABEL.equals("Test")
                && StartLogic.AUTO_LABEL.equals("Auto")
                && StartLogic.PLAYER_LABEL.equals("Player \u25be"));
        check("top bar shrinks narrow, settled wide",
                StartLogic.topBarButtonTextSp(962) == 13
                && StartLogic.topBarButtonTextSp(640) == 12
                && StartLogic.topBarButtonTextSp(360) == 11
                && StartLogic.topBarButtonPadDp(962) == 10
                && StartLogic.topBarButtonPadDp(360) == 5
                && StartLogic.topBarButtonGapDp(962) == 6
                && StartLogic.topBarButtonGapDp(360) == 3
                && StartLogic.topBarFavWidthDp(962) == 40
                && StartLogic.topBarFavWidthDp(360) == 34);
        check("MENU duplicates removed, kept rows exact",
                java.util.Arrays.equals(
                        StartLogic.menuOpts(true, false),
                        new String[]{"own", "repeat", "boost",
                                "sleep", "pip", "retry",
                                "decoder", "normalize"})
                && java.util.Arrays.equals(
                        StartLogic.menuOpts(false, false),
                        new String[]{"own", "fromStart",
                                "repeat", "boost", "sleep",
                                "pip", "retry", "decoder",
                                "normalize"})
                && java.util.Arrays.equals(
                        StartLogic.menuOpts(false, true),
                        new String[]{"own", "favourite", "fromStart",
                                "repeat", "boost", "sleep",
                                "pip", "retry", "normalize"})
                && java.util.Arrays.equals(
                        StartLogic.menuOpts(true, true),
                        new String[]{"own", "favourite", "repeat",
                                "boost", "sleep", "pip", "retry",
                                "normalize"}));
        check("bitrate format Mb/s, kb/s, unknown",
                StartLogic.formatBitrate(8000000).equals("8.0 Mb/s")
                && StartLogic.formatBitrate(192000).equals("192 kb/s")
                && StartLogic.formatBitrate(0).equals("\u2014"));
        check("fps format whole, fractional, unknown",
                StartLogic.formatFps(25f).equals("25 fps")
                && StartLogic.formatFps(29.97f).equals("29.97 fps")
                && StartLogic.formatFps(0).equals("\u2014"));
        check("buffer MB format",
                StartLogic.formatMb(3L * 1048576).equals("3.0 MB")
                && StartLogic.formatMb(0).equals("0.0 MB")
                && StartLogic.formatMb(-5).equals("0.0 MB"));
        check("buffer state filling/full/byte limit",
                StartLogic.bufferStateLabel(8, 8000, 3, 12)
                        .equals("filling")
                && StartLogic.bufferStateLabel(8000, 8000, 3, 12)
                        .equals("full")
                && StartLogic.bufferStateLabel(7600, 8000, 3, 12)
                        .equals("full")
                && StartLogic.bufferStateLabel(20000, 100000,
                        96, 96).equals("byte limit")
                && StartLogic.bufferStateLabel(20000, 100000,
                        50, 96).equals("filling"));
        check("zap waiting/connect/ready/picture/total",
                StartLogic.zapLabel(180, 400, 1200, 1400,
                        9000, false).equals(
                        "Zap waiting 0.2s \u00b7 connect 0.4s"
                        + " \u00b7 ready 1.2s \u00b7 picture 1.4s"
                        + " \u00b7 total 1.4s"));
        check("zap unknown connect never faked, still waiting",
                StartLogic.zapLabel(0, -1, -1, -1, 2300, false)
                        .equals("Zap waiting 0.0s"
                        + " \u00b7 connect \u2014 \u00b7 ready \u2014"
                        + " \u00b7 picture \u2014"
                        + " \u00b7 total 2.3s so far"));
        check("zap audio-only total is ready, no picture",
                StartLogic.zapLabel(10, 300, 900, -1, 5000, true)
                        .equals("Zap waiting 0.0s"
                        + " \u00b7 connect 0.3s \u00b7 ready 0.9s"
                        + " \u00b7 total 0.9s"));
        check("zap carried unknown total is dash",
                StartLogic.zapLabel(-1, -1, -1, -1, -1, false)
                        .endsWith("total \u2014"));
        check("screen row like other app (Ahmed photo)",
                StartLogic.screenLabel(1280, 720, 1.3312501f)
                        .equals("SCREEN 1280x720"
                                + " @1.3312501dpi-scale"
                                + " 962x541 dp")
                && StartLogic.screenLabel(1920, 1080, 2f)
                        .equals("SCREEN 1920x1080"
                                + " @2.0dpi-scale 960x540 dp")
                && StartLogic.screenLabel(1280, 720, 0f)
                        .equals("SCREEN 1280x720"
                                + " @1.0dpi-scale 1280x720 dp"));
        check("old scene drift never seeks or restarts",
                StartLogic.liveDriftAction(true, false,
                        13000, 0, false, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        13000, 30000, true, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        600000, 600000, true, true, 21000, 30000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        600000, 0, false, true, 0, 30000)
                        == StartLogic.EDGE_NONE
                // Healthy long-segment HLS: live offset past
                // 12s with zero drift must never seek-loop.
                && StartLogic.liveDriftAction(true, false,
                        0, 30000, true, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        12000, 12000, true, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        60000, 0, false, false)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(false, false,
                        60000, 60000, true, true)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, true,
                        60000, 60000, true, true)
                        == StartLogic.EDGE_NONE);
        check("buffer trace clock/event/summary, unknown dash",
                StartLogic.traceClock(7000).equals("0:07")
                && StartLogic.traceClock(754000).equals("12:34")
                && StartLogic.traceClock(3723000)
                        .equals("1:02:03")
                && StartLogic.traceEvent(754000,
                        "rebuffer start", 400, 3200000,
                        8000000, 15000).equals(
                        "+12:34 rebuffer start \u00b7 ahead 0.4s"
                        + " \u00b7 net 3.2 Mb/s"
                        + " \u00b7 stream 8.0 Mb/s"
                        + " \u00b7 cushion 15.0s")
                && StartLogic.traceEvent(60000,
                        "rebuffer start", -1, 0, 0, 8000)
                        .contains("ahead \u2014 \u00b7 net \u2014")
                && StartLogic.traceSummary(754000, 2, 9000,
                        6000, 754000, 0, 12000, 3200000,
                        8000000, 30000, 0, 0).contains(
                        "rebuffers 2 (9.0s, longest 6.0s,"
                        + " last at +12:34)")
                && StartLogic.traceSummary(60000, 0, 0, 0,
                        -1, -1, 0, 0, 0, 0, 0, 0)
                        .contains("last never")
                && StartLogic.traceSummary(60000, 0, 0, 0,
                        -1, -1, 0, 0, 0, 0, 0, 0)
                        .contains("min ahead \u2014"));
        check("info long lines divide, no text lost",
                StartLogic.divideInfoLines(
                        "Player: Built-in \u00b7 Format: Auto"
                        + " \u00b7 server formats TS, HLS"
                        + " \u00b7 Stream: TS"
                        + " \u00b7 detected TS (bytes)",
                        40).equals(
                        "Player: Built-in \u00b7 Format: Auto\n"
                        + "  server formats TS, HLS"
                        + " \u00b7 Stream: TS\n"
                        + "  detected TS (bytes)")
                && StartLogic.divideInfoLines(
                        "short line", 40).equals("short line")
                && StartLogic.divideInfoLines(
                        "Last error: averyverylongsingleword"
                        + "thatkeepsgoingandgoing", 24)
                        .replace("\n", "").replace(" ", "")
                        .contains("averyverylongsingleword"
                                + "thatkeepsgoingandgoing")
                && StartLogic.infoLineCount(
                        "1234567890\n12345", 5) == 3
                && StartLogic.infoLineCount("", 5) == 0);
        // Info 2-3 columns, all data (Ahmed 2026-12-26):
        // wide screen 3 columns, small landscape 2,
        // portrait 1; balanced breaks keep every line.
        int[] breaks3 = StartLogic.infoColumnBreaks(
                new int[]{10, 10, 10, 10, 10, 10}, 3);
        int[] breaksTall = StartLogic.infoColumnBreaks(
                new int[]{50, 10, 10, 10, 10, 10}, 2);
        check("info columns 3/2/1, balanced, none dropped",
                StartLogic.infoColumnsForWidth(962) == 3
                && StartLogic.infoColumnsForWidth(640) == 2
                && StartLogic.infoColumnsForWidth(400) == 1
                && breaks3.length == 3 && breaks3[0] == 0
                && breaks3[1] == 2 && breaks3[2] == 4
                && breaksTall.length == 2
                && breaksTall[1] == 1
                && StartLogic.infoColumnBreaks(
                        new int[]{10}, 3).length == 1);
        // Built-in SW/FFmpeg dash = one tap Exo exact
        // material (platform player has no such choice);
        // IJK Platform dash likewise; supported/Quran
        // video cells never dash-switch.
        check("builtin alone SW FFmpeg real cells",
                StartLogic.playerGridDashSwitch(
                        "Built-in", 1, false, 0, 0) == null
                && StartLogic.playerGridDashSwitch(
                        "Built-in", 3, false, 0, 0) == null
                && Arrays.equals(StartLogic
                        .clampApplyVariant("Built-in",
                                false, new int[]{1, 1}),
                        new int[]{1, 1})
                && StartLogic.builtinProxyEligible(
                        true, false, ".ts")
                && StartLogic.builtinProxyEligible(
                        true, false, ".m3u8")
                && !StartLogic.builtinProxyEligible(
                        false, false, ".ts")
                && !StartLogic.builtinProxyEligible(
                        true, true, ".ts")
                && StartLogic.builtinProxyEligible(
                        true, false, ".mpeg")
                && !StartLogic.builtinProxyEligible(
                        true, false, ".mp4")
                && !StartLogic.builtinProxyEligible(
                        true, false, ".mpd")
                && !StartLogic.builtinDirectFirst(
                        true, false, ".ts", false, 0, false)
                && !StartLogic.builtinDirectFirst(
                        true, false, ".m3u8", false, 0, false)
                && !StartLogic.builtinDirectFirst(
                        true, false, ".ts", true, 0, false)
                && !StartLogic.builtinDirectFirst(
                        true, false, ".ts", false, 30000, false)
                && !StartLogic.builtinDirectFirst(
                        true, false, ".ts", false, 0, true)
                && !StartLogic.builtinDirectFirst(
                        false, false, ".ts", false, 0, false)
                && !StartLogic.builtinDirectFirst(
                        true, true, ".ts", false, 0, false)
                && !StartLogic.builtinDirectFirst(
                        true, false, ".mpd", false, 0, false)
                && StartLogic.builtinProxyByteCap(
                        100000, 40000000)
                        <= 64 * 1024 * 1024
                && StartLogic.builtinProxyPrebufferMs(
                        12000) == 800
                && StartLogic.builtinProxyResumeMs(
                        12000) == 6000
                && StartLogic.builtinProxyAheadMs(
                        1000000, 8000000) == 1000
                && StartLogic.builtinProxyAheadMs(
                        1000, 0) == -1
                && "audio/ac3".equals(StartLogic
                        .builtinProxyAudioMime(0x81))
                && "audio/eac3".equals(StartLogic
                        .builtinProxyAudioMime(0x87))
                && "audio/vnd.dts".equals(StartLogic
                        .builtinProxyAudioMime(0x8a))
                && "audio/mpeg-L2".equals(StartLogic
                        .builtinProxyAudioMime(0x04))
                && StartLogic.builtinProxyServe(
                        true, 1000, 12000, 0)
                && !StartLogic.builtinProxyServe(
                        true, 0, 12000, 1000)
                // Resume: drain-to-empty is normal realtime,
                // release 0.25s bank / 0.5s held (was
                // 1.5/3s, then 0.5/1s: burst starvation,
                // slow picture; v187 ahead 0.4s).
                && StartLogic.builtinProxyResumeReady(
                        250, 12000, 0)
                && !StartLogic.builtinProxyResumeReady(
                        200, 12000, 400)
                && StartLogic.builtinProxyResumeReady(
                        0, 12000, 500)
                // Pace ONLY while thin (<2.5s ahead) at
                // 1.25x (64KB at 8Mbps: 65ms*4/5=52ms);
                // a real bank serves UNPACED, player/
                // socket flow control paces it (v190:
                // slice pace withheld a 29.6s bank,
                // slow motion, rebuffers/lagging 0).
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 3000, 12000,
                        true) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 29600, 30000,
                        true) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 2499, 30000,
                        true) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 1000, 12000,
                        true) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 400, 30000,
                        true) == 0
                // Deadline pacing: overshoot subtracted,
                // big debt re-anchors, no pace = now.
                && StartLogic.builtinProxyPaceDeadline(
                        1000, 1000, 40) == 1040
                && StartLogic.builtinProxyPaceDeadline(
                        1040, 1055, 40) == 1080
                && StartLogic.builtinProxyPaceDeadline(
                        1000, 2000, 40) == 2040
                && StartLogic.builtinProxyPaceDeadline(
                        1000, 2000, 0) == 2000
                // Serve slices ~40ms, clamped 8-32KB.
                && StartLogic.builtinProxyServeSliceBytes(
                        4400000) == 22000
                && StartLogic.builtinProxyServeSliceBytes(
                        1000000) == 8192
                && StartLogic.builtinProxyServeSliceBytes(
                        40000000) == 32768
                && StartLogic.builtinProxyServeSliceBytes(
                        0) == 16384
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 20000, 12000,
                        true) == 0
                // Unmeasured seed pace bounded: paces a
                // thin bank, never a big one (seed may
                // understate 4K; drain unpaced instead).
                && StartLogic.builtinProxyPaceMs(
                        65536, 12000000, 1000, 30000,
                        false) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 12000000, 20000, 30000,
                        false) == 0
                && StartLogic.rebufferCushionGrowAllowed(-1)
                && StartLogic.rebufferCushionGrowAllowed(300)
                && !StartLogic.rebufferCushionGrowAllowed(26600)
                && StartLogic.builtinProxyCapFloor(
                        8000000, 15700000) == 15700000
                && StartLogic.builtinProxyCapFloor(
                        16000000, 1000000) == 16000000
                && StartLogic.builtinProxyUpstreamPaused(
                        false, 16000000, 16000000)
                && StartLogic.builtinProxyUpstreamPaused(
                        true, 15500000, 16000000)
                && !StartLogic.builtinProxyUpstreamPaused(
                        true, 15000000, 16000000)
                && StartLogic.builtinProxyPaceMs(
                        65536, 8000000, 300, 12000,
                        true) == 0
                && StartLogic.builtinProxyPaceMs(
                        65536, 0, 3000, 12000,
                        false) == 0
                // No setPlaybackParams(1.00x) call: it
                // engages vendor time-stretch (slow
                // motion v187-191). Real pick calls;
                // return to 1x calls only if player
                // reports non-1x; unreadable skips.
                && !StartLogic.builtinSpeedCallNeeded(
                        1f, 1f)
                && !StartLogic.builtinSpeedCallNeeded(
                        1f, Float.NaN)
                && StartLogic.builtinSpeedCallNeeded(
                        1f, 1.5f)
                && StartLogic.builtinSpeedCallNeeded(
                        1.5f, 1f)
                && StartLogic.builtinSpeedCallNeeded(
                        0.5f, Float.NaN)
                && !StartLogic.builtinSpeedCallNeeded(
                        0f, 1f)
                // Dead before first byte fails fast;
                // ready/rendered/bytes never this gate.
                && StartLogic.builtinProxyDeadBeforeFirstByte(
                        true, 0, false, false)
                && !StartLogic.builtinProxyDeadBeforeFirstByte(
                        true, 1000, false, false)
                && !StartLogic.builtinProxyDeadBeforeFirstByte(
                        false, 0, false, false)
                && !StartLogic.builtinProxyDeadBeforeFirstByte(
                        true, 0, true, false)
                && !StartLogic.builtinProxyDeadBeforeFirstByte(
                        true, 0, false, true)
                // Signal rule: off signal = no verdict,
                // decided line names signal + running.
                && StartLogic.verdictAllowed(true)
                && !StartLogic.verdictAllowed(false)
                && StartLogic.decidedLine("pcm-peak",
                        true, "pcmPeak=0").equals(
                        "DECIDED signal=pcm-peak "
                        + "running=true pcmPeak=0")
                && StartLogic.decidedLine("surface",
                        false, "").contains(
                        "running=false")
                // Launch gate: producer+surface gone,
                // carry surface only, bounded cap.
                && !StartLogic.launchReleaseReady(
                        true, true, true, 0)
                && !StartLogic.launchReleaseReady(
                        false, true, false, 0)
                && StartLogic.launchReleaseReady(
                        false, true, true, 0)
                && StartLogic.launchReleaseReady(
                        true, false, true, 0)
                && StartLogic.launchReleaseReady(
                        true, true, false, 2500)
                // EgyMayor retry material alternates.
                && StartLogic.egyRetryMaterial(1) == 1
                && StartLogic.egyRetryMaterial(2) == 0
                && StartLogic.egyRetryMaterial(3) == 1
                // A/V sync: -138ms drift corrects,
                // <=20ms jitter ignored, dead head and
                // absurd stale signal never correct.
                // v230 photo -87ms corr3: 3/4 error.
                && StartLogic.syncDriftCorrectionUs(
                        -138000, true) == -80000
                && StartLogic.syncDriftCorrectionUs(
                        -87000, true) == -65250
                && StartLogic.syncDriftCorrectionUs(
                        -60000, true) == -45000
                && StartLogic.syncDriftCorrectionUs(
                        -20000, true) == -15000
                && StartLogic.syncDriftCorrectionUs(
                        -10000, true) == 0
                && StartLogic.syncDriftCorrectionUs(
                        -138000, false) == 0
                && StartLogic.syncDriftCorrectionUs(
                        8501000, true) == 0
                && StartLogic.syncPrerollMs(false,
                        false) == 250
                && StartLogic.syncPrerollMs(true,
                        false) == 120
                && StartLogic.syncPrerollMs(true,
                        true) == 0
                // v231 AAC priming trim: LATM/AAC
                // 1024 frames, SBR/PS 2048, other
                // codecs (MP2/Quran MP3/AC3) 0.
                && StartLogic.syncPrimingFrames(
                        "audio/mp4a-latm", 2) == 1024
                && StartLogic.syncPrimingFrames(
                        "audio/mp4a-latm", 5) == 2048
                && StartLogic.syncPrimingFrames(
                        "audio/aac", 29) == 2048
                && StartLogic.syncPrimingFrames(
                        "audio/mpeg-L2", -1) == 0
                && StartLogic.syncPrimingFrames(
                        "audio/mpeg", -1) == 0
                && StartLogic.syncPrimingFrames(
                        "audio/ac3", -1) == 0
                // v233 Back heaviness: rebind only on
                // row-version move/fav, grace extends
                // never shrinks existing yield.
                && !StartLogic.backRebindNeeded(7, 7, false)
                && StartLogic.backRebindNeeded(8, 7, false)
                && StartLogic.backRebindNeeded(7, 7, true)
                && StartLogic.returnGraceDeadlineMs(
                        1000, 0) == 3500
                && StartLogic.returnGraceDeadlineMs(
                        1000, 9000) == 9000
                && StartLogic.syncPrimingFrames(
                        null, 2) == 0
                // v232 signed norm PTS: earlier
                // track keeps negative label, no
                // clamp shift (all codecs).
                && StartLogic.syncNormPtsUs(
                        1000000, 800000) == -200000
                && StartLogic.syncNormPtsUs(
                        1000000, 1000000) == 0
                && StartLogic.syncNormPtsUs(
                        800000, 1000000) == 200000
                // v232 exact frame PTS: MP2 1152
                // samples at 44.1k/32k/48k, Layer I
                // 384, MPEG2 Layer III 576, AC3
                // 1536/44.1k, DTS 512/48k.
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{(byte) 0xff,
                                (byte) 0xfd, 0x50, 0},
                        0) == 26122
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{(byte) 0xff,
                                (byte) 0xfd, 0x58, 0},
                        0) == 36000
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{(byte) 0xff,
                                (byte) 0xfd, 0x54, 0},
                        0) == 24000
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{(byte) 0xff,
                                (byte) 0xfe, 0x54, 0},
                        0) == 8000
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{(byte) 0xff,
                                (byte) 0xf3, 0x50, 0},
                        0) == 26122
                && StartLogic.audioFrameUs(0x81,
                        new byte[]{0x0b, 0x77, 0, 0,
                                0x40, 0x40}, 0) == 34829
                && StartLogic.audioFrameUs(0x8a,
                        new byte[]{0x7f, (byte) 0xfe,
                                (byte) 0x80, 0x01, 0,
                                0x3c, 0, 0, 0x34, 0},
                        0) == 10666
                && StartLogic.audioFrameUs(0x03,
                        new byte[]{0, 0, 0, 0}, 0) == 0
                && StartLogic.syncFeedAheadOk(
                        10000000, 9000000, true)
                && !StartLogic.syncFeedAheadOk(
                        11000000, 9000000, true)
                && StartLogic.syncFeedAheadOk(
                        11000000, 0, false)
                && StartLogic.audioOnlyProof(true,
                        true, 4096)
                && StartLogic.audioOnlyProof(false,
                        true, 4096)
                && !StartLogic.audioOnlyProof(true,
                        true, 0)
                && !StartLogic.audioOnlyProof(false,
                        false, 4096)
                // Starved lagging/low-ahead routing.
                && StartLogic.builtinStarvedLagging(
                        300, 3, 5000)
                && !StartLogic.builtinStarvedLagging(
                        3000, 3, 5000)
                && !StartLogic.builtinStarvedLagging(
                        300, 2, 5000)
                && !StartLogic.builtinStarvedLowAhead(
                        300, 1000, 7000, true)
                && !StartLogic.builtinStarvedLowAhead(
                        300, 1000, 6000, true)
                && !StartLogic.builtinStarvedLowAhead(
                        1500, 1000, 9000, true)
                // Thin ring alone, smooth play (no
                // lagging/rebuffer evidence): no hold.
                && !StartLogic.builtinStarvedLowAhead(
                        0, 1000, 60000, false)
                // Hold that cannot bank aborts at 3s;
                // growing bank / reached target holds.
                && StartLogic.builtinHoldNoGrowth(
                        100, 300, 2500, 3000)
                && !StartLogic.builtinHoldNoGrowth(
                        100, 900, 2500, 3000)
                && !StartLogic.builtinHoldNoGrowth(
                        100, 300, 2500, 2000)
                && !StartLogic.builtinHoldNoGrowth(
                        100, 2600, 2500, 3000)
                // In-proxy reconnect: never before the
                // first upstream byte (401/403/wrong
                // form reaches the ladder fast); after
                // bytes delivered, 0.5/1/2/2/2s for
                // failures 1-5 (5 reconnects), then give
                // up to the normal ladder.
                && StartLogic.builtinProxyReconnectDelayMs(
                        0, 1) == -1
                && StartLogic.builtinProxyReconnectDelayMs(
                        0, 3) == -1
                && StartLogic.builtinProxyReconnectDelayMs(
                        1, 1) == 500
                && StartLogic.builtinProxyReconnectDelayMs(
                        100000, 2) == 1000
                && StartLogic.builtinProxyReconnectDelayMs(
                        100000, 3) == 2000
                && StartLogic.builtinProxyReconnectDelayMs(
                        100000, 5) == 2000
                && StartLogic.builtinProxyReconnectDelayMs(
                        100000, 6) == -1
                && StartLogic.builtinProxyReconnectDelayMs(
                        100000, 0) == -1
                // Budget reset v211 = v198 exact:
                // BOTH 10s+ and 512KB+. Burst-close
                // short or long-but-thin never resets,
                // so flapping exhausts and the ladder
                // escapes form/UA instead of buffering
                // inside the proxy forever.
                && !StartLogic
                        .builtinProxyReconnectBudgetReset(
                                2000, 600 * 1024)
                && StartLogic
                        .builtinProxyReconnectBudgetReset(
                                27000, 5000000)
                && !StartLogic
                        .builtinProxyReconnectBudgetReset(
                                15000, 1)
                && !StartLogic
                        .builtinProxyReconnectBudgetReset(
                                2000, 100 * 1024)
                && !StartLogic
                        .builtinProxyReconnectBudgetReset(
                                15000, 0)
                && !StartLogic
                        .builtinProxyReconnectBudgetReset(
                                0, 0)
                // Replacement client + banked ring:
                // serve immediately, no prebuffer gate
                // reapplied; first client or empty ring
                // keeps the gate.
                && StartLogic.builtinProxyServeImmediately(
                        2, 1)
                && StartLogic.builtinProxyServeImmediately(
                        5, 1000000)
                && !StartLogic.builtinProxyServeImmediately(
                        1, 1000000)
                && !StartLogic.builtinProxyServeImmediately(
                        2, 0)
                // Transform frame splitting: validated
                // headers + exact lengths, false sync
                // inside data rejected. AC3 48kHz
                // frmsizecod 20 (192kbps) = 768 bytes;
                // EAC3 frmsiz 383 words-1 = 768 bytes;
                // MP2 MPEG1 LayerII 192kbps 48kHz =
                // 576 bytes; stuffing 0xff rejected.
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x81,
                                new byte[]{0x0b, 0x77, 0, 0,
                                        20, 8 << 3},
                                0, 6) == 768
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x81,
                                new byte[]{0x0b, 0x77, 0, 0,
                                        (byte) 0xc0, 8 << 3},
                                0, 6) == 0
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x87,
                                new byte[]{0x0b, 0x77, 0x01,
                                        0x7f, 0, (byte) (16 << 3)},
                                0, 6) == 768
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x04,
                                new byte[]{(byte) 0xff,
                                        (byte) 0xfd, (byte) 0xa4, 0},
                                0, 4) == 576
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x04,
                                new byte[]{(byte) 0xff,
                                        (byte) 0xff,
                                        (byte) 0xff,
                                        (byte) 0xff},
                                0, 4) == 0
                && StartLogic
                        .builtinProxyAudioFrameLength(
                                0x8a,
                                new byte[]{0x7f, (byte) 0xfe,
                                        (byte) 0x80, 0x01,
                                        0, 0, 0x3f,
                                        (byte) 0xf0},
                                0, 8) == 1024
                // Lag guard: realtime pipeline depth
                // never waits; burst lag does.
                && !StartLogic
                        .builtinProxyTransformLagHigh(
                                4, 128)
                && StartLogic
                        .builtinProxyTransformLagHigh(
                                25, 0)
                && StartLogic
                        .builtinProxyTransformLagHigh(
                                0, 1001)
                && StartLogic.builtinSwProbeLabel(
                        true, 4, true)
                        .contains("actual unreported")
                && StartLogic.builtinProxyInfoLine(
                        true, true, "AC3", 12000,
                        1000000, 8000000, 12000)
                        .contains("SW transform AC3"));

        // Info honesty lines (v0.9.186): CONNECTIONS
        // counts known holders only (fullscreen +
        // proxy upstream = 1, panel downloads add,
        // gate named, never a faked total), summary
        // dashes unknowns and shows HTTP only when
        // present, transform-missing names codec +
        // pass-through vs dropped, empty = no line.
        check("connections label truth",
                StartLogic.connectionsLabel(true, false,
                        false, true, true, false, 0, true)
                        .equals("CONNECTIONS 1 known:"
                                + " fullscreen (proxy"
                                + " upstream open) \u00b7"
                                + " panel gate closed \u00b7"
                                + " panel downloads 0")
                && StartLogic.connectionsLabel(true,
                        false, true, true, false, false,
                        2, true).startsWith(
                                "CONNECTIONS 3 known:"
                                + " fullscreen starting"
                                + " (proxy session, between")
                && StartLogic.connectionsLabel(true,
                        false, true, true, false, false,
                        2, true).contains(
                                "panel download x2")
                && StartLogic.connectionsLabel(false,
                        true, false, false, false, true,
                        0, true).contains(
                                "1 known: preview"
                                + " (direct player)")
                && StartLogic.connectionsLabel(false,
                        false, false, false, false,
                        false, 0, false).equals(
                                "CONNECTIONS 0 known:"
                                + " none known \u00b7 panel"
                                + " gate open \u00b7 panel"
                                + " downloads 0")
                && StartLogic.connectionsLabel(true,
                        false, false, false, false,
                        false, 0, true).contains(
                                "0 known: fullscreen"
                                + " (no upstream open)"));
        check("info summary line",
                StartLogic.infoSummaryLine(1400, 184000,
                        8000, 2000, 2, 4000, 403).equals(
                                "Summary: start 1.4s \u00b7"
                                + " played 3:04 \u00b7 ahead"
                                + " 8.0s (min 2.0s) \u00b7"
                                + " rebuffers 2 (4.0s)"
                                + " \u00b7 HTTP 403")
                && StartLogic.infoSummaryLine(-1, -1,
                        -1, -1, 0, 0, 0).equals(
                                "Summary: start \u2014 \u00b7"
                                + " played \u2014 \u00b7 ahead"
                                + " \u2014 \u00b7 rebuffers 0"
                                + " (0.0s)"));
        check("transform missing label",
                StartLogic.transformMissingLabel("AC3",
                        false).equals("Transform: no"
                        + " platform decoder for AC3 on"
                        + " this box (original audio"
                        + " passed through)")
                && StartLogic.transformMissingLabel(
                        "OPUS", true).contains(
                                "no platform decoder for"
                                + " OPUS on this box"
                                + " (audio track dropped)")
                && StartLogic.transformMissingLabel("",
                        false).isEmpty()
                && StartLogic.transformMissingLabel(null,
                        true).isEmpty());

        // Remux rescue gates: DASH always, VOD only
        // when armed, live/Quran never, Platform pick
        // wins over silent rescue.
        check("remux mode gates",
                StartLogic.remuxMode(true, false, ".mpd",
                        false) == StartLogic.REMUX_DASH
                && StartLogic.remuxMode(false, false,
                        ".mpd", false)
                        == StartLogic.REMUX_DASH
                && StartLogic.remuxMode(false, false,
                        ".mkv", false)
                        == StartLogic.REMUX_NONE
                && StartLogic.remuxMode(false, false,
                        ".mkv", true)
                        == StartLogic.REMUX_VOD
                && StartLogic.remuxMode(false, false,
                        ".m3u8", true)
                        == StartLogic.REMUX_VOD
                && StartLogic.remuxMode(true, false,
                        ".mkv", true)
                        == StartLogic.REMUX_NONE
                && StartLogic.remuxMode(false, true,
                        ".mpd", true)
                        == StartLogic.REMUX_NONE
                && StartLogic.vodSilentRemuxWorth(
                        false, false, false, -1)
                && !StartLogic.vodSilentRemuxWorth(
                        false, false, false, 0)
                && !StartLogic.vodSilentRemuxWorth(
                        true, false, false, -1)
                && StartLogic.vodContainerRemuxWorth(
                        false, false, false, true, false)
                && !StartLogic.vodContainerRemuxWorth(
                        false, false, true, true, true)
                && StartLogic.remuxSessionReusable(
                        StartLogic.REMUX_VOD,
                        StartLogic.REMUX_VOD, 3600000,
                        3600500)
                && !StartLogic.remuxSessionReusable(
                        StartLogic.REMUX_VOD,
                        StartLogic.REMUX_VOD, 3600000, 0));
        check("dash pick under cap else lowest",
                StartLogic.dashPickVideo(
                        new int[]{2160, 1080, 720},
                        new long[]{20000000, 8000000,
                                4000000}, 720) == 2
                && StartLogic.dashPickVideo(
                        new int[]{2160, 1080},
                        new long[]{20000000, 8000000},
                        720) == 1
                && StartLogic.dashPickVideo(
                        new int[]{720, 720},
                        new long[]{2000000, 5000000},
                        0) == 1
                && StartLogic.dashPickAudio(
                        new long[]{64000, 192000,
                                128000}) == 1);
        // TsMux bytes: PAT/PMT/video PES packets are
        // 188-aligned, sync byte, PMT carries AVC +
        // AC3 stream types, PCR on keyframe.
        {
            TsMux mux = new TsMux();
            mux.configure(TsMux.TYPE_AVC,
                    TsMux.TYPE_AC3);
            mux.writeTables();
            byte[] frame = new byte[500];
            frame[0] = 0; frame[1] = 0; frame[2] = 0;
            frame[3] = 1; frame[4] = 0x65;
            mux.writeVideo(frame, 0, frame.length,
                    1400000, 1400000, true);
            mux.writeAudio(new byte[100], 0, 100,
                    1400000);
            byte[] ts = mux.drain();
            boolean aligned = ts.length % 188 == 0
                    && ts.length >= 188 * 5;
            boolean syncs = true;
            boolean pmtTypes = false;
            boolean pcr = false;
            for (int o = 0; o + 188 <= ts.length;
                    o += 188) {
                if ((ts[o] & 0xff) != 0x47) syncs = false;
                int pid = ((ts[o + 1] & 0x1f) << 8)
                        | (ts[o + 2] & 0xff);
                if (pid == TsMux.PID_PMT) {
                    for (int i = o; i < o + 180; i++)
                        if (ts[i] == 0x1b
                                && ts[i + 5] == (byte) 0x81)
                            pmtTypes = true;
                }
                if (pid == TsMux.PID_VIDEO
                        && (ts[o + 1] & 0x40) != 0
                        && (ts[o + 3] & 0x20) != 0
                        && (ts[o + 5] & 0x10) != 0)
                    pcr = true;
            }
            check("tsmux tables pes pcr aligned",
                    aligned && syncs && pmtTypes && pcr);
        }
        check("tsmux annexb adts asc",
                TsMux.annexB(new byte[]{0, 0, 0, 3, 0x67,
                        1, 2, 0, 0, 0, 2, 0x68, 3}, 0, 13,
                        4).length == 13
                && TsMux.annexB(new byte[]{0, 0, 0, 9, 1},
                        0, 5, 4) == null
                && TsMux.adts(new byte[20], 0, 20, 2, 3,
                        2)[2] == (byte) ((1 << 6) | (3 << 2))
                && Arrays.equals(TsMux.parseAsc(
                        new byte[]{0x11, (byte) 0x90}, 0, 2),
                        new int[]{2, 3, 2}));
        // MPD: template + timeline + base resolution.
        {
            String mpd = "<MPD type=\"static\" "
                    + "mediaPresentationDuration=\"PT1H\" "
                    + "minBufferTime=\"PT1.5S\"><Period>"
                    + "<AdaptationSet mimeType=\"video/mp4\" "
                    + "codecs=\"avc1.640028\">"
                    + "<SegmentTemplate timescale=\"90000\" "
                    + "initialization=\"init-$RepresentationID$.m4s\" "
                    + "media=\"seg-$RepresentationID$-$Number%05d$.m4s\" "
                    + "startNumber=\"1\">"
                    + "<SegmentTimeline>"
                    + "<S t=\"0\" d=\"360000\" r=\"2\"/>"
                    + "<S d=\"360000\"/>"
                    + "</SegmentTimeline></SegmentTemplate>"
                    + "<Representation id=\"v1\" "
                    + "bandwidth=\"8000000\" width=\"1920\" "
                    + "height=\"1080\"/>"
                    + "<Representation id=\"v2\" "
                    + "bandwidth=\"2000000\" width=\"854\" "
                    + "height=\"480\"/>"
                    + "</AdaptationSet>"
                    + "<AdaptationSet mimeType=\"audio/mp4\" "
                    + "codecs=\"mp4a.40.2\" lang=\"en\">"
                    + "<SegmentTemplate timescale=\"48000\" "
                    + "duration=\"192000\" "
                    + "initialization=\"ainit.m4s\" "
                    + "media=\"aseg-$Number$.m4s\"/>"
                    + "<Representation id=\"a1\" "
                    + "bandwidth=\"128000\"/>"
                    + "</AdaptationSet></Period></MPD>";
            DashMpd.Manifest mf = DashMpd.parse(mpd,
                    "http://h.example.com/v/manifest.mpd");
            java.util.List<DashMpd.Segment> segs =
                    DashMpd.segments(mf.video.get(0), mf,
                            0, 0);
            check("mpd template timeline parse",
                    !mf.dynamic && mf.durationMs == 3600000
                    && mf.video.size() == 2
                    && mf.audio.size() == 1
                    && segs.size() == 4
                    && segs.get(1).url.equals(
                            "http://h.example.com/v/"
                                    + "seg-v1-00002.m4s")
                    && segs.get(1).startMs == 4000
                    && DashMpd.initUrl(mf.video.get(0))
                            .endsWith("init-v1.m4s")
                    && DashMpd.segments(mf.audio.get(0),
                            mf, 0, 0).size() == 900);
        }
        // fMP4: synthetic init (avc1+avcC) + segment
        // (moof/tfhd/tfdt/trun + mdat) sample slice.
        {
            byte[] init = fmp4Init();
            java.util.List<Fmp4.Track> tracks =
                    Fmp4.parseInit(init);
            byte[] seg = fmp4Segment();
            java.util.List<Fmp4.Sample> samples =
                    Fmp4.parseSegment(seg, tracks);
            check("fmp4 init segment samples",
                    tracks.size() == 1
                    && "video/avc".equals(
                            tracks.get(0).mime)
                    && tracks.get(0).trackId == 1
                    && tracks.get(0).timescale == 90000
                    && Fmp4.avcConfigAnnexB(
                            tracks.get(0).codecConfig)
                            .length == 13
                    && samples.size() == 2
                    && samples.get(0).size == 10
                    && samples.get(0).keyframe
                    && samples.get(0).dtsUs == 1000000
                    && samples.get(0).ptsUs == 1040000
                    && samples.get(1).dtsUs == 1040000);
        }
        check("info readable sizes floor",
                StartLogic.INFO_SIZES_SP[0] == 16f
                && StartLogic.INFO_MIN_READABLE_SP == 11f
                && StartLogic.INFO_SIZES_SP[
                        StartLogic.INFO_SIZES_SP.length - 1]
                        == 9f);
        check("headroom format + unknown",
                StartLogic.formatHeadroom(20000000, 8000000).equals("2.5x")
                && StartLogic.formatHeadroom(0, 8000000).equals("\u2014")
                && StartLogic.formatHeadroom(20000000, 0).equals("\u2014"));

        System.out.println("Bigger Live preview, list usable (unbuilt, Ahmed)");
        // 960dp TV box: was ~187dp wide, now 248dp (+33%),
        // list still 374dp (>= 360dp minimum).
        check("960dp preview bigger, list >= 360dp",
                ScrollLogic.previewWidthDp(960) == 248
                && ScrollLogic.previewWidthDp(960)
                        > (960 - 338) * 3 / 10
                && ScrollLogic.previewListWidthDp(960) >= 360);
        check("1280/1920dp preview is 40%, list usable",
                ScrollLogic.previewWidthDp(1280) == 376
                && ScrollLogic.previewListWidthDp(1280) == 566
                && ScrollLogic.previewWidthDp(1920) == 632
                && ScrollLogic.previewListWidthDp(1920) == 950);
        // 900dp: preview grows vs old 30% but list holds 360dp.
        check("900dp preview grows, list exactly 360dp",
                ScrollLogic.previewWidthDp(900) == 202
                && ScrollLogic.previewWidthDp(900)
                        > (900 - 338) * 3 / 10
                && ScrollLogic.previewListWidthDp(900) == 360);
        // Narrow 800dp: old split kept, list not crushed.
        check("800dp narrow keeps list usable",
                ScrollLogic.previewWidthDp(800) == 138
                && ScrollLogic.previewListWidthDp(800) >= 320);
        check("preview height 16:9, taller than old cap allows",
                ScrollLogic.previewHeightDp(248, 540) == 139
                && ScrollLogic.previewHeightDp(632, 1080) == 355
                && ScrollLogic.previewHeightDp(632, 1080) > 340
                && ScrollLogic.previewHeightDp(2000, 1080) == 440
                && ScrollLogic.previewHeightDp(632, 360) == 216
                && ScrollLogic.previewHeightDp(100, 540) == 110);

        System.out.println("Default player, runtime only, explicit apply-all");
        check("defaults EgyMayor all sections Quran (Ahmed 2027-01-02)",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "IJK")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false,
                        "ExoPlayer2 2.19.1", "Media3", 21)
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "IJK")
                        .equals("EgyMayor")
                && StartLogic.previewEngineFor("IJK")
                        .equals("Built-in")
                && StartLogic.normalizeEngine("Media3")
                        .isEmpty()
                && StartLogic.appliedAllEngine(
                        "External", 34).isEmpty()
                && StartLogic.enginePickToStore(0, false,
                        "Built-in", 34).isEmpty());
        check("old Android Exo API21 IJK API23 -> Built-in alone",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "IJK")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false,
                        "ExoPlayer2 2.19.1", "Media3", 21)
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "IJK")
                        .equals("EgyMayor")
                && StartLogic.previewEngineFor("IJK")
                        .equals("Built-in")
                && StartLogic.normalizeEngine("Media3")
                        .isEmpty()
                && StartLogic.appliedAllEngine(
                        "External", 34).isEmpty()
                && StartLogic.enginePickToStore(0, false,
                        "Built-in", 34).isEmpty());
        check("apply-all explicit, Media3 migrates Exo, runtime stores nothing -> Built-in alone",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "IJK")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false,
                        "ExoPlayer2 2.19.1", "Media3", 21)
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "IJK")
                        .equals("EgyMayor")
                && StartLogic.previewEngineFor("IJK")
                        .equals("Built-in")
                && StartLogic.normalizeEngine("Media3")
                        .isEmpty()
                && StartLogic.appliedAllEngine(
                        "External", 34).isEmpty()
                && StartLogic.enginePickToStore(0, false,
                        "Built-in", 34).isEmpty());
        check("apply current section only beats apply-all -> Built-in alone",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "IJK")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false,
                        "ExoPlayer2 2.19.1", "Media3", 21)
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "IJK")
                        .equals("EgyMayor")
                && StartLogic.previewEngineFor("IJK")
                        .equals("Built-in")
                && StartLogic.normalizeEngine("Media3")
                        .isEmpty()
                && StartLogic.appliedAllEngine(
                        "External", 34).isEmpty()
                && StartLogic.enginePickToStore(0, false,
                        "Built-in", 34).isEmpty());
        check("apply Exo/IJK defaults fresh start, sdk gates -> Built-in alone",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "IJK")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false,
                        "ExoPlayer2 2.19.1", "Media3", 21)
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "IJK")
                        .equals("EgyMayor")
                && StartLogic.previewEngineFor("IJK")
                        .equals("Built-in")
                && StartLogic.normalizeEngine("Media3")
                        .isEmpty()
                && StartLogic.appliedAllEngine(
                        "External", 34).isEmpty()
                && StartLogic.enginePickToStore(0, false,
                        "Built-in", 34).isEmpty());
        // Player menu: one IJK row, Apply rows never
        // hide, Quran no Apply, old Android no IJK.
        check("player menu Built-in alone",
                Arrays.equals(StartLogic.playerMenuOpts(
                        false, 34),
                        new String[]{"Built-in",
                                "ApplySection", "ApplyAll",
                                "UseDefaults"})
                && Arrays.equals(StartLogic.playerMenuOpts(
                        true, 34),
                        new String[]{"Built-in"})
                && StartLogic.playerMenuLabel("Built-in",
                        "Built-in", "Live", false, false)
                        .equals("Built-in (platform player)"));
        check("player grid Built-in + Own row",
                Arrays.equals(StartLogic.playerGridOpts(
                        false, 34),
                        new String[]{"Built-in", "EgyMayor"})
                && StartLogic.playerGridCaps("EgyMayor",
                        false) == (StartLogic.GRID_HW
                                | StartLogic.GRID_SW
                                | StartLogic.GRID_FFMPEG)
                && Arrays.equals(StartLogic
                        .playerGridClamp("EgyMayor", false,
                                1, 0), new int[]{1, 1})
                && Arrays.equals(StartLogic
                        .playerGridClamp("EgyMayor", false,
                                0, 1), new int[]{0, 1})
                && StartLogic.playerGridLabel("EgyMayor")
                        .equals("EgyMayor Player")
                && StartLogic.normalizeEngine("EgyMayor")
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, false,
                        "EgyMayor|v=sw|a=ffmpeg")
                        .equals("EgyMayor")
                && StartLogic.playerMenuLabel("ApplyAll",
                        "EgyMayor", "Live", false, false)
                        .equals("Apply EgyMayor Player"
                                + " to Live, Movies, Series")
                && StartLogic.applyRowCurrent("ApplyAll",
                        "EgyMayor", "EgyMayor", "", false, 34)
                && Arrays.equals(StartLogic.playerGridOpts(
                        true, 21),
                        new String[]{"Built-in"})
                && StartLogic.playerGridCaps("Built-in",
                        false) == (StartLogic.GRID_HW
                                | StartLogic.GRID_SW
                                | StartLogic.GRID_PLATFORM
                                | StartLogic.GRID_FFMPEG)
                && StartLogic.playerGridCaps("Built-in",
                        true) == StartLogic.GRID_PLATFORM
                && Arrays.equals(StartLogic
                        .playerGridClamp("Built-in", false,
                                1, 1), new int[]{1, 1}));
        // No scroll, fits screen: TV 541dp 5+5 rows,
        // short landscape 360dp, tall cap 44dp.
        check("player list fits screen no scroll",
                StartLogic.playerGridRowDp(541, 5, 5) == 37
                && 118 + StartLogic.playerGridHintDp(541)
                        + StartLogic.playerGridHeadDp(541)
                        + 10 * StartLogic.playerGridRowDp(
                                541, 5, 5) + 10 <= 541
                && StartLogic.playerGridRowDp(360, 5, 5) == 23
                && 96 + StartLogic.playerGridHintDp(360)
                        + StartLogic.playerGridHeadDp(360)
                        + 10 * StartLogic.playerGridRowDp(
                                360, 5, 5) + 10 <= 360
                && StartLogic.playerGridRowDp(800, 5, 5) == 44
                && StartLogic.playerGridRowDp(541, 1, 2) == 44
                // Short screen: rows shrink below the old
                // 22dp floor, total still fits, no clip.
                && StartLogic.playerGridChromeDp(240)
                        + StartLogic.playerGridHintDp(240)
                        + StartLogic.playerGridHeadDp(240)
                        + 9 * StartLogic.playerGridRowDp(
                                240, 4, 5) + 10 <= 240
                && StartLogic.playerGridRowDp(240, 4, 5)
                        < 22);
        check("per-player operation settings isolated",
                StartLogic.playerOpKey("Built-in",
                        "buffer_cushion_ms").equals(
                        "player_op_builtin_buffer_cushion_ms")
                && StartLogic.playerOpKey("ExoPlayer2",
                        "buffer_cushion_ms").equals(
                        "player_op_exo_buffer_cushion_ms")
                && !StartLogic.playerOpKey("IJK", "video_decoder")
                        .equals(StartLogic.playerOpKey(
                                "Built-in", "video_decoder"))
                && StartLogic.playerOpSetting("passthrough")
                && StartLogic.playerOpBool("normalize")
                && !StartLogic.playerOpSetting("audio_lang")
                && "buffer_cushion_ms".equals(
                        StartLogic.playerOpBase(
                        "player_op_custom_player_buffer_cushion_ms"))
                && StartLogic.playerOpBase("aspect") == null
                && StartLogic.playerOpBase(
                        "player_op_exo_audio_lang") == null);
        check("audit alt/auto/apply logic",
                // IJK API 23-25 not forced Built-in.
                StartLogic.engineAfterSdkGate("IJK", 23,
                        false).equals("EgyMayor")
                && StartLogic.engineAfterSdkGate(
                        "Media3", 21, false)
                        .equals("EgyMayor")
                // Source kind: mime wins, path ext only.
                && StartLogic.altSourceKind(
                        "http://h/x.mp4?next=.m3u8", "") == 0
                && StartLogic.altSourceKind(
                        "http://h/x.m3u8?token=.mp4", "") == 1
                && StartLogic.altSourceKind(
                        "http://h/live", "application/x-mpegURL")
                        == 1
                && StartLogic.altSourceKind(
                        "http://h/x.m3u8", "video/mp4") == 0
                && StartLogic.altSourceKind(
                        "rtsp://h/x", "") == 4
                && StartLogic.altSourceKind(
                        "http://h/x.ism/manifest", "") == 3
                // Exo live TIME_UNSET, VOD resume kept.
                && StartLogic.exoStartPositionMs(true, 0)
                        == Long.MIN_VALUE + 1
                && StartLogic.exoStartPositionMs(false,
                        60000) == 60000
                // IJK buffer map from durations.
                && java.util.Arrays.equals(
                        StartLogic.ijkBufferOptions(
                                new int[]{6000, 6000, 1000,
                                        2000}, 4_000_000),
                        new int[]{4_000_000, 25, 1000,
                                1333, 2000, 6000})
                && StartLogic.ijkBufferOptions(null, 0)[5]
                        == 15000
                // IJK sync: framedrop HW+SW, 60fps cap,
                // mediacodec-sync HW only (slow picture).
                && java.util.Arrays.equals(
                        StartLogic.ijkSyncOptions(false),
                        new int[]{1, 60, 1, 1})
                && java.util.Arrays.equals(
                        StartLogic.ijkSyncOptions(true),
                        new int[]{1, 60, 0, 1})
                // Player switch live edge: cushion 30s
                // switch starts 4s from edge, normal
                // start stays cushion-deep, daily 2.5s
                // preset keeps its shallower offset.
                && java.util.Arrays.equals(
                        StartLogic.switchLiveOffsetMs(
                                null, 30000, true),
                        new int[]{20000, 10000, 32000})
                && StartLogic.switchLiveOffsetMs(
                        null, 30000, false)[0] == 30000
                && StartLogic.ijkLiveStartIndex(true) == -2
                && StartLogic.ijkLiveStartIndex(false) == 0
                && StartLogic.builtinEdgeSeekMs(true,
                        true, true, 120000, 90000) == 112000
                && StartLogic.builtinEdgeSeekMs(true,
                        true, true, 120000, 114000) == -1
                && StartLogic.builtinEdgeSeekMs(true,
                        true, false, 120000, 0) == -1
                && StartLogic.builtinEdgeSeekMs(false,
                        true, true, 120000, 0) == -1
                && StartLogic.builtinEdgeSeekMs(true,
                        false, true, 120000, 0) == -1
                // Scene repeat: restart after rendered
                // frame starts at edge; first attempt and
                // never-rendered retry keep cushion-deep;
                // VOD/Quran never.
                && StartLogic.restartLiveEdge(true,
                        false, 1, true)
                && StartLogic.restartLiveEdge(true,
                        false, 5, true)
                && StartLogic.restartLiveEdge(true,
                        false, 0, true)
                && !StartLogic.restartLiveEdge(true,
                        false, 1, false)
                && !StartLogic.restartLiveEdge(false,
                        false, 1, true)
                && !StartLogic.restartLiveEdge(true,
                        true, 1, true)
                // IJK seek verify + extract cache.
                && StartLogic.ijkSeekLanded(60000, 61000,
                        120000)
                && !StartLogic.ijkSeekLanded(60000, 1000,
                        120000)
                && StartLogic.ijkExtractDirName(
                        "arm64-v8a", 170, 12345)
                        .equals("arm64-v8a-v170-12345")
                && StartLogic.ijkCacheValid(100, 7, 100, 7)
                && !StartLogic.ijkCacheValid(100, 7, 100, 8)
                // Alt silent / release-wait gate.
                && StartLogic.altSilentNoAudio("none",
                        true, false, false, true, true, 5000)
                && !StartLogic.altSilentNoAudio("FFmpeg",
                        true, false, false, true, true, 5000)
                && StartLogic.altReleaseWaitCanStart(
                        true, false, false)
                && !StartLogic.altReleaseWaitCanStart(
                        false, false, false)
                && !StartLogic.altReleaseWaitCanStart(
                        true, true, false)
                // Auto exactly five + actual label.
                && StartLogic.autoReconnectAllowed(4)
                && !StartLogic.autoReconnectAllowed(5)
                && StartLogic.autoRunLabel(1)
                        .contains("1 option,")
                && StartLogic.autoRunLabel(4)
                        .contains("4 options,")
                && StartLogic.autoTestOptions(34, false)
                        .size() == 5
                && StartLogic.autoTestOptions(34, false)
                        .get(0)[0].equals("Built-in")
                && StartLogic.autoTestOptions(34, false)
                        .get(4)[0].equals("Built-in")
                && StartLogic.autoTestOptions(34, true)
                        .size() == 1
                && StartLogic.autoTestOptions(21, false)
                        .size() == 5
                && StartLogic.autoTestOptions(21, true)
                        .size() == 1
                && StartLogic.autoMenuLabels(
                        StartLogic.autoTestOptions(34,
                                false), null,
                        "Built-in")[0]
                        .contains("5 options,")
                // Grid actual material + holds.
                && java.util.Arrays.equals(
                        StartLogic.gridActualMaterial(
                                "Built-in", "ffmpeg", "FFmpeg",
                                true, true, false),
                        new int[]{1, 1})
                && java.util.Arrays.equals(
                        StartLogic.gridActualMaterial(
                                "Built-in",
                                "omx.qcom.video.decoder.avc",
                                "OMX.mp3", false, false, true),
                        new int[]{0, 0})
                && StartLogic.gridSameMaterial("Built-in",
                        "Built-in", new int[]{0, 1},
                        new int[]{0, 1}, 0, 1)
                && !StartLogic.gridSameMaterial("Built-in",
                        "Built-in", new int[]{0, 1},
                        new int[]{0, 1}, 1, 1)
                && StartLogic.gridSameMaterial(
                        "Built-in", "Built-in",
                        new int[]{0, 1}, new int[]{0, 1},
                        -1, -1)
                // Apply marking: explicit Built-in marks
                // Built-in; stored removed engines = no
                // override, EgyMayor default row current.
                && StartLogic.applyRowCurrent("ApplyAll",
                        "Built-in", "Built-in", "", false, 25)
                && !StartLogic.applyRowCurrent("ApplyAll",
                        "Built-in", "Media3", "", false, 21)
                && !StartLogic.applyRowCurrent("ApplySection",
                        "Built-in", "", "IJK", true, 34)
                && StartLogic.appliedAllEngine(
                        "Built-in", 25).equals("Built-in"));
        check("update resets bad settings only, once",
                StartLogic.shouldResetBadSettings(129, 130)
                && StartLogic.shouldResetBadSettings(0, 130)
                && !StartLogic.shouldResetBadSettings(130, 130)
                && !StartLogic.shouldResetBadSettings(131, 130)
                && !StartLogic.shouldResetBadSettings(129, 0)
                // Obsolete per-type picks dropped on update;
                // explicit Apply-to-all is kept below.
                && StartLogic.isBadSettingKey(
                        "set_engine_live", 129)
                && StartLogic.isBadSettingKey(
                        "set_engine_movie", 0)
                && StartLogic.isBadSettingKey(
                        "set_engine_series", 130)
                && StartLogic.isBadSettingKey(
                        "set_engine_quran", 999)
                // Form/UA learning KEPT across updates
                // (2026-12-27): wiping it re-paid a wrong
                // first attempt per channel after every
                // forced update. Other stale state dropped.
                && !StartLogic.isBadSettingKey(
                        "set_learn_fmt_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_serverfmt_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_serverwin_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_ua_host_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_norange_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_videosw_x", 130)
                && !StartLogic.isBadSettingKey(
                        "set_learn_amode_x", 130)
                && StartLogic.isBadSettingKey(
                        "set_learn_dead", 130)
                && StartLogic.isBadSettingKey(
                        "set_resp_x", 130)
                && StartLogic.isBadSettingKey(
                        "set_urlspeed_x", 130)
                // Kept: accounts/data, explicit settings,
                // proven learning.
                && !StartLogic.isBadSettingKey("accts", 129)
                && !StartLogic.isBadSettingKey("favs", 129)
                && !StartLogic.isBadSettingKey("hist", 129)
                && !StartLogic.isBadSettingKey("pos_x", 129)
                && StartLogic.isBadSettingKey(
                        "set_live_format", 129)
                && !StartLogic.isBadSettingKey(
                        "set_engine_all", 129)
                && !StartLogic.isBadSettingKey(
                        "set_passthrough", 129)
                && !StartLogic.isBadSettingKey(
                        "set_theme_colour", 129)
                && !StartLogic.isBadSettingKey(
                        "set_learn_needs_x", 129)
                && !StartLogic.isBadSettingKey(
                        "set_learn_tunneling_broken", 129)
                && !StartLogic.isBadSettingKey(null, 129));
        System.out.println("Preview linked with live settings (Ahmed)");
        // Automatic format (Ahmed 2026-12-18): no user
        // control, a stored old pick is ignored, Auto order
        // TS, HLS, MPEG, bare live; query kept.
        check("format automatic: stored pick ignored, Auto order",
                StartLogic.liveVariant("http://h/live/1.m3u8?t=x",
                        "TS only", 0).equals("http://h/live/1.ts?t=x")
                && StartLogic.liveVariant("http://h/live/1.ts?t=x",
                        "HLS only", 0).equals("http://h/live/1.ts?t=x")
                && StartLogic.liveVariant("http://h/live/1.ts",
                        "MPEG only", 1).equals("http://h/live/1.m3u8")
                && StartLogic.liveVariant("http://h/live/1.ts",
                        "MPEG first", 2).equals("http://h/live/1.mpeg")
                && StartLogic.liveVariant("http://h/live/1.ts",
                        "HLS first", 5).equals("http://h/live/1")
                && StartLogic.liveVariant("http://h/chan",
                        "MPEG only", 0).equals("http://h/chan")
                && StartLogic.liveAltAllowed("TS only")
                && StartLogic.liveAltAllowed("Auto")
                && StartLogic.listTypeLabel("MPEG only")
                        .equals("Auto")
                && StartLogic.listTypeLabel("HLS only")
                        .equals("Auto")
                && !StartLogic.manualListType("TS only")
                && StartLogic.hlsFmtIndex("Auto") == 1
                && StartLogic.hlsFmtIndex("Auto", false) == 2);
        // Movies/series START on the original container for
        // every list type (Ahmed video 2026-12-16: Built-in
        // burned TS/original/HLS/MPEG retries dead on an MKV
        // movie, Media3 range/container-failed the invented
        // form then played the .mkv); picked form is retry 1.
        check("list type all: movies/series original first",
                StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mkv?t=x",
                        "TS only", 0, false)
                        .equals("http://h/movie/u/p/9.mkv?t=x")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mkv?t=x",
                        "TS only", 1, false)
                        .equals("http://h/movie/u/p/9.ts?t=x")
                && StartLogic.streamVariant(
                        "http://h/series/u/p/9.mp4",
                        "HLS only", 0, false)
                        .equals("http://h/series/u/p/9.mp4")
                && StartLogic.streamVariant(
                        "http://h/series/u/p/9.mp4",
                        "HLS only", 1, false)
                        .equals("http://h/series/u/p/9.ts")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mkv",
                        "MPEG first", 0, false)
                        .equals("http://h/movie/u/p/9.mkv")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mkv",
                        "MPEG first", 1, false)
                        .equals("http://h/movie/u/p/9.ts")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9",
                        "TS first", 0, false)
                        .equals("http://h/movie/u/p/9")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9",
                        "TS first", 1, false)
                        .equals("http://h/movie/u/p/9.ts")
                // Direct file, not Xtream: not applicable.
                && StartLogic.streamVariant(
                        "http://cdn.example/film.mkv",
                        "TS only", 0, false)
                        .equals("http://cdn.example/film.mkv")
                && StartLogic.nextStreamFmt(
                        "http://h/movie/u/p/9.mkv", "TS only",
                        0, new boolean[4], false) == -1);
        // Proven-bad form escapes within the retries: VOD
        // original container proven bad -> picked stream
        // form; forced stream form proven bad -> next form;
        // live -> next stream form. Normal retries still
        // only-means-only.
        check("proven-bad form rescue: original escapes to picked",
                StartLogic.isContainerParsingFailure(3003,
                        "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED")
                && StartLogic.isContainerParsingFailure(3001, null)
                && !StartLogic.isContainerParsingFailure(3002,
                        "ERROR_CODE_PARSING_MANIFEST_MALFORMED")
                && !StartLogic.forcedFormDiffers(
                        "http://h/series/u/p/9.mkv", "TS only", 0, false)
                && StartLogic.forcedFormDiffers(
                        "http://h/series/u/p/9.mkv", "TS only", 1, false)
                && StartLogic.formEscapeWorth(
                        "http://h/series/u/p/9.mkv", "TS only", 0, false)
                && !StartLogic.formEscapeWorth(
                        "http://h/live/1.ts", "TS only", 0, true)
                && StartLogic.streamVariant(
                        "http://h/series/u/p/9.mkv", "TS only", 1, false)
                        .equals("http://h/series/u/p/9.ts")
                && StartLogic.nextRescueFmt(
                        "http://h/series/u/p/9.mkv", "TS only",
                        0, new boolean[4], false) == 1
                && StartLogic.nextRescueFmt(
                        "http://h/movie/u/p/9.mp4", "HLS only",
                        0, new boolean[4], false) == 1
                && StartLogic.nextRescueFmt(
                        "http://h/live/1.ts", "TS only",
                        0, new boolean[4], true) == 1
                && StartLogic.liveVariant("http://h/live/1.ts",
                        "TS only", 1).equals("http://h/live/1.m3u8")
                && StartLogic.nextStreamFmt(
                        "http://h/live/1.ts", "TS only",
                        0, new boolean[4], true) == 1);
        // Built-in movie dead through invented forms:
        // original container is FIRST for every VOD list
        // type, picked form second, and any Built-in error
        // before ready on an escape-worthy form escapes it
        // (not only -38).
        check("VOD original first, Built-in form escape",
                StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mp4",
                        "TS first", 0, false)
                        .equals("http://h/movie/u/p/9.mp4")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/9.mp4",
                        "TS first", 1, false)
                        .equals("http://h/movie/u/p/9.ts")
                // Normal VOD error never cycles invented
                // forms (TS -> HLS malformed, Attempts 6);
                // rescue below still flips proven-bad.
                && StartLogic.nextStreamFmt(
                        "http://h/movie/u/p/9.mp4", "TS first",
                        0, new boolean[4], false) == -1
                && StartLogic.nextStreamFmt(
                        "http://h/movie/u/p/9.mp4", "TS first",
                        1, new boolean[4], false) == -1
                && StartLogic.nextRescueFmt(
                        "http://h/movie/u/p/9.mp4", "TS first",
                        0, new boolean[4], false) == 1
                && StartLogic.hlsFmtIndex("TS first", false) == 2
                && StartLogic.hlsFmtIndex("TS first", true) == 1
                && StartLogic.builtInFormSuspect(1, false, true)
                && StartLogic.builtInFormSuspect(-38, true, true)
                && !StartLogic.builtInFormSuspect(1, true, true)
                && !StartLogic.builtInFormSuspect(1, false, false));
        // Built-in state contract: no position/duration/
        // tracks/speed/start polling before onPrepared
        // (watchdog did it 4x/s while preparing = -38/0
        // invalid operation, every form/UA retry dead).
        check("built-in state calls only after prepared",
                !StartLogic.builtInStateCallAllowed(false)
                && StartLogic.builtInStateCallAllowed(true)
                && StartLogic.builtInErrorLabel(-38, 0)
                        .equals("Built-in player error -38/0"
                                + " (invalid operation)")
                && StartLogic.builtInErrorLabel(1, -1004)
                        .contains("I/O error")
                && StartLogic.builtInErrorLabel(1, -1007)
                        .contains("malformed stream")
                && StartLogic.builtInErrorLabel(1, -1010)
                        .contains("unsupported format")
                && StartLogic.builtInErrorLabel(1, -110)
                        .contains("timed out")
                && StartLogic.builtInErrorLabel(100, 0)
                        .contains("media server died"));
        // Learned form is an extension token, not a raw index:
        // VOD original (fmt 0) must still be the original
        // after switching list type, and live HLS learned
        // under TS only rescue must stay HLS under HLS
        // first / MPEG first.
        check("learned form token survives list type change",
                StartLogic.formExt("TS only", 0, false).equals("")
                && StartLogic.fmtForExt("TS first", "", false) == 0
                && StartLogic.fmtForExt("HLS only", ".ts", false) == 1
                && StartLogic.streamVariant(
                        "http://h/series/u/p/9.mkv", "TS first",
                        StartLogic.fmtForExt("TS first", "", false),
                        false).equals("http://h/series/u/p/9.mkv")
                && StartLogic.formExt("TS only", 1, true)
                        .equals(".m3u8")
                && StartLogic.fmtForExt("HLS first", ".m3u8", true)
                        == 1
                && StartLogic.fmtForExt("MPEG first", ".m3u8", true)
                        == 1
                && StartLogic.fmtForExt("TS only", ".junk", true)
                        == -1);
        // Catch-up archive: live form family even though it
        // plays seekable (live=false), so the channel learned
        // form and the ladder order match live, not VOD.
        check("catch-up timeshift uses live form family",
                StartLogic.isTimeshiftUrl(
                        "http://h/timeshift/u/p/720/2026-12-16:10-00/9.ts")
                && !StartLogic.isTimeshiftUrl(
                        "http://h/movie/u/p/9.mkv")
                && StartLogic.formLive(false,
                        "http://h/timeshift/u/p/720/x/9.ts")
                && !StartLogic.formLive(false,
                        "http://h/series/u/p/9.mkv")
                && StartLogic.streamVariant(
                        "http://h/timeshift/u/p/720/x/9.ts",
                        "TS only", 1, true)
                        .equals("http://h/timeshift/u/p/720/x/9.m3u8"));
        check("next live form tries all, identical skipped",
                nextFmtSeq());
        check("video decoder Auto Hardware Software",
                StartLogic.videoSwFor("Auto", true)
                && !StartLogic.videoSwFor("Auto", false)
                && !StartLogic.videoSwFor("Hardware", true)
                && StartLogic.videoSwFor("Software", false)
                && StartLogic.videoSwFlipAllowed("Auto")
                && !StartLogic.videoSwFlipAllowed("Hardware")
                && !StartLogic.videoSwFlipAllowed("Software")
                && StartLogic.videoDecoderLabel("junk")
                        .equals("Auto"));
        check("UA rotation skips own unknown name (403 photo), "
                + "dropped burst = decoder cannot keep up, "
                + "healthy/SW-learn gated on drops",
                StartLogic.nextUaIndex(0) == 4
                && StartLogic.nextUaIndex(4) == 1
                && StartLogic.nextUaIndex(1) == 3
                && StartLogic.nextUaIndex(3) == 2
                && StartLogic.nextUaIndex(2) == 5
                && StartLogic.nextUaIndex(5) == 4
                && StartLogic.defaultUaIndex("Smarters") == 4
                && StartLogic.defaultUaIndex("Dalvik") == 5
                && StartLogic.UAS[4].contains("Smarters")
                && StartLogic.UAS[5].contains("Dalvik")
                && StartLogic.decoderCannotKeepUp(511, 4000, 511, 6000)
                && StartLogic.decoderCannotKeepUp(53, 2000, 53, 4000)
                && StartLogic.decoderCannotKeepUp(10, 1000, 150, 30000)
                && !StartLogic.decoderCannotKeepUp(10, 1000, 150, 3600000)
                && !StartLogic.decoderCannotKeepUp(49, 1000, 49, 5000)
                && !StartLogic.decoderCannotKeepUp(50, 20000, 50, 5000)
                && !StartLogic.droppedHealthyOk(511, 1000, 5000)
                && StartLogic.droppedHealthyOk(511, 10000, 16000)
                && !StartLogic.droppedHealthyOk(49, 0, 5000)
                && StartLogic.droppedHealthyOk(49, 10000, 5000)
                && !StartLogic.swLearnOk(53)
                && StartLogic.swLearnOk(49)
                && !StartLogic.swLearnOk(49, 0, 20000, 1080)
                && !StartLogic.swLearnOk(5, 0, 5000, 1080)
                && StartLogic.swLearnOk(5, 0, 20000, 1080)
                && StartLogic.swLearnOk(49, 0, 20000, 720));
        check("drop recovery no ping-pong: HW->safe HW->safe SW"
                + "->form, explicit same decoder safe,"
                + " normalize bypass, cushion cap",
                StartLogic.dropRecoveryStep(true, false,
                        false, "Auto", false, true)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.dropRecoveryStep(true, false,
                        true, "Auto", true, false)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.dropRecoveryStep(true, false,
                        false, "Hardware", false, true)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.dropRecoveryStep(true, false,
                        true, "Software", true, false)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.dropRecoveryStep(false, false,
                        true, "Auto", true, false)
                        == StartLogic.DROP_STEP_NONE
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true, true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.materialRecoveryStep(true,
                        true, false, "Auto", true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.formPinned(1, 1)
                && !StartLogic.formPinned(1, 0)
                && !StartLogic.formPinned(-1, 0)
                && !StartLogic.materialFormFlipAllowed(
                        1, 1, false)
                && StartLogic.materialFormFlipAllowed(
                        1, 1, true)
                && StartLogic.materialFormFlipAllowed(
                        1, 0, false)
                && StartLogic.startProven(false, true)
                && StartLogic.startProven(true, false)
                && !StartLogic.startProven(false, false)
                && StartLogic.startProofMs(-1, 1200) == 1200
                && StartLogic.startProofMs(800, -1) == 800
                && StartLogic.startProofMs(800, 1200) == 800
                && StartLogic.startProofMs(-1, -1) == -1
                && StartLogic.normalizeEffective(true, false)
                && !StartLogic.normalizeEffective(true, true)
                && StartLogic.dropSafeCushionMs(30000, false)
                        == 12000
                && StartLogic.dropSafeCushionMs(30000, true)
                        == 30000
                && StartLogic.dropSafeCushionMs(8000, false)
                        == 8000);
        check("hanging frozen SW: safe HW, explicit SW"
                + " safe SW, safe form, audio hang excluded",
                StartLogic.materialRecoveryStep(true, false,
                        true, "Auto")
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.materialRecoveryStep(true,
                        false, true, "Software")
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.materialRecoveryStep(true,
                        true, false, "Auto")
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.materialRecoveryStep(true,
                        false, false, "Auto")
                        == StartLogic.DROP_STEP_SW
                && StartLogic.videoMaterialLabel(
                        "picture frozen, audio playing"
                        + " (frozen picture; renderer hang)")
                && StartLogic.videoMaterialLabel(
                        "picture rendered but playback never"
                        + " started (renderer hang)")
                && !StartLogic.videoMaterialLabel(
                        "audio buffered but playback never"
                        + " started (audio renderer hang)"));
        check("MP2 remap platform MP3, audio follows engine",
                StartLogic.mpegAudioMime("audio/mpeg-L2")
                && Arrays.equals(StartLogic
                        .decoderQueryAttempts(
                                "audio/mpeg-L2", false),
                        new String[]{"audio/mpeg-L2|0",
                                "audio/mpeg|0"})
                && Arrays.equals(StartLogic
                        .decoderQueryAttempts(
                                "audio/mpeg-L2", true),
                        new String[]{"audio/mpeg-L2|1",
                                "audio/mpeg-L2|0",
                                "audio/mpeg|1",
                                "audio/mpeg|0"})
                && "audio/mpeg".equals(StartLogic
                        .decoderQueryMime("audio/mpeg-L2"))
                && StartLogic.mpegLayer12Mime("audio/mpeg-L2")
                && !StartLogic.mpegLayer12Mime("audio/mpeg")
                && !StartLogic.safeAudioSw(
                        "audio/mpeg-L2", false, false)
                && StartLogic.safeAudioSw(
                        "audio/mpeg-L2", true, true)
                && " (platform audio)".equals(
                        StartLogic.audioModeLabel(false,
                                false, "audio/mpeg-L2"))
                && " (SW transform audio)".equals(
                        StartLogic.audioModeLabel(false,
                                true, "audio/mpeg-L2")));
        check("preview dropped MPEG flips audio once, "
                + "stereo keeps flipped platform, pinned "
                + "Built-in UA, safe cushion cap",
                // Dropped label reaches the MPEG flip in
                // preview, not only renderer hang.
                StartLogic.previewMpegAudioFlip(
                        "decoder cannot keep up (dropped 511)",
                        "audio/mpeg-L2", false)
                && StartLogic.previewMpegAudioFlip(
                        "picture rendered but playback never"
                                + " started (renderer hang)",
                        "audio/mpeg", false)
                && !StartLogic.previewMpegAudioFlip(
                        "decoder cannot keep up (dropped 511)",
                        "audio/mpeg-L2", true)
                && StartLogic.previewMpegAudioFlip(
                        "decoder cannot keep up (dropped 511)",
                        "audio/mp4a-latm", false)
                && !StartLogic.previewMpegAudioFlip(
                        "preview stall", "audio/mpeg", false)
                && !StartLogic.previewMpegAudioFlip(
                        null, "audio/mpeg", false)
                && StartLogic.droppedLabel(
                        "decoder cannot keep up")
                && !StartLogic.droppedLabel(null)
                // Stereo step: flipped MPEG on platform
                // stays platform; every other case FFmpeg.
                && !StartLogic.stereoStepSwAudio(
                        "audio/mpeg-L2", false, true)
                && StartLogic.stereoStepSwAudio(
                        "audio/mpeg-L2", true, true)
                && StartLogic.stereoStepSwAudio(
                        "audio/mpeg-L2", false, false)
                && StartLogic.stereoStepSwAudio(
                        "audio/ac3", false, true)
                && StartLogic.stereoStepSwAudio(
                        "", false, true)
                // Pinned Built-in preview UA rotation:
                // only Built-in + pinned + rotations left
                // + no hang/frozen/material step.
                && StartLogic.pinnedFormUaRotation(
                        true, true, 0, false, false, false)
                && StartLogic.pinnedFormUaRotation(
                        true, true, 2, false, false, false)
                && !StartLogic.pinnedFormUaRotation(
                        true, true, 3, false, false, false)
                && !StartLogic.pinnedFormUaRotation(
                        false, true, 0, false, false, false)
                && !StartLogic.pinnedFormUaRotation(
                        true, false, 0, false, false, false)
                && !StartLogic.pinnedFormUaRotation(
                        true, true, 0, true, false, false)
                && !StartLogic.pinnedFormUaRotation(
                        true, true, 0, false, true, false)
                && !StartLogic.pinnedFormUaRotation(
                        true, true, 0, false, false, true)
                // Safe cushion cap: safe + Auto only,
                // manual exact, non-safe untouched.
                && StartLogic.safePreviewCushionMs(
                        30000, true, 0) == 12000
                && StartLogic.safePreviewCushionMs(
                        20000, true, 0) == 12000
                && StartLogic.safePreviewCushionMs(
                        8000, true, 0) == 8000
                && StartLogic.safePreviewCushionMs(
                        30000, true, 30000) == 30000
                && StartLogic.safePreviewCushionMs(
                        30000, false, 0) == 30000);
        // v0.9.148 audit: eligible-only evidence, drip
        // window, speed/radio/grace gates, stale identity,
        // carry clock re-seed, bundled flip-back.
        StartLogic.DropWindow drip =
                new StartLogic.DropWindow();
        long dripTotal = 0;
        boolean dripEarly = false, dripLate = false;
        for (int k = 0; k < 8; k++) {
            long t = 120000 + k * 9000L; // after minute 1
            drip.add(t, 49);
            dripTotal += 49;
            boolean hit = StartLogic.decoderCannotKeepUp(
                    49, 9000, dripTotal, t,
                    drip.count(t, 30000),
                    drip.count(t, 60000));
            if (k < 1 && hit) dripEarly = true;
            if (k >= 1 && hit) dripLate = true;
        }
        StartLogic.DropWindow carried =
                new StartLogic.DropWindow();
        carried.restore(500000, drip.snapshot(183000));
        check("drip 49/9s after minute ladders via window, "
                + "residual burst counts, window carries",
                !dripEarly && dripLate
                && StartLogic.decoderCannotKeepUp(
                        60, 15000, 200, 3600000,
                        120, 120)
                && !StartLogic.decoderCannotKeepUp(
                        10, 1000, 150, 3600000, 20, 40)
                && carried.count(500000, 60000) > 0
                && carried.count(500000, 30000)
                        <= carried.count(500000, 60000));
        check("drop evidence eligible only ready/rendered/"
                + "playing/banked/1x/no-grace-window, "
                + "radio exempt, speed>1 never poisons",
                StartLogic.dropEvidenceEligible(true, true,
                        true, true, false, false, false,
                        false, true, true, false, false,
                        1f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(false,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        false, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, true, false,
                        false, false, true, true, false,
                        false, 1f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, true,
                        false, false, true, true, false,
                        false, 1f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1.5f, 8000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 1000, 20000, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 8000, 4000, 10000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        true, 1f, 8000, 20000, 4000)
                && StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 0.5f, 8000, 20000, 4000));
        check("genuine radio/audio-only exempt, untagged "
                + "video and Radio movie not exempt",
                StartLogic.genuineAudioOnly(false, 0,
                        "Nile Radio", "", ".ts")
                && StartLogic.genuineAudioOnly(false, 0,
                        "Station", "Radios", "")
                && StartLogic.genuineAudioOnly(false, 1,
                        "Song", "", ".mp3")
                && StartLogic.genuineAudioOnly(true, 0,
                        "Reciter", "", "")
                && !StartLogic.genuineAudioOnly(false, 0,
                        "beIN Sports", "Sports", ".ts")
                && !StartLogic.genuineAudioOnly(false, 1,
                        "Radio Days", "", ".mkv")
                && !StartLogic.genuineAudioOnly(false, 0,
                        "Radiology HD", "", ".ts"));
        check("healthy/learn blocked by recent drip, "
                + "clean stretch re-earns, stale callback "
                + "identity, carry age, bundled flip-back",
                !StartLogic.droppedHealthyOk(49, 1000,
                        20000, 49)
                && !StartLogic.droppedHealthyOk(200, 9000,
                        20000, 0)
                && StartLogic.droppedHealthyOk(200, 10000,
                        16000, 0)
                && !StartLogic.swLearnOk(49, 49, 1000)
                && !StartLogic.swLearnOk(49, 0, 1000)
                && StartLogic.swLearnOk(49, 0, 10000)
                && StartLogic.dropCallbackCurrent(3, 3,
                        1, 1, "k", "k", true)
                && !StartLogic.dropCallbackCurrent(2, 3,
                        1, 1, "k", "k", true)
                && !StartLogic.dropCallbackCurrent(3, 3,
                        0, 1, "k", "k", true)
                && !StartLogic.dropCallbackCurrent(3, 3,
                        1, 1, "old", "k", true)
                && !StartLogic.dropCallbackCurrent(3, 3,
                        1, 1, "k", "k", false)
                && StartLogic.clockAgeMs(10000, 4000)
                        == 6000
                && StartLogic.clockAgeMs(10000, 0) == 0
                && StartLogic.reseededClockMs(50000, 6000)
                        == 44000
                && StartLogic.bundledFlipBackAllowed(
                        true, false)
                && !StartLogic.bundledFlipBackAllowed(
                        true, true)
                && !StartLogic.bundledFlipBackAllowed(
                        false, false));
        check("preview UA: learned host wins, else Player name setting",
                StartLogic.userAgent("VLC", -1).contains("VLC")
                && StartLogic.userAgent("VLC", 1).contains("ExoPlayer")
                && StartLogic.userAgent("Browser", 99).contains("Mozilla")
                && StartLogic.userAgent("EgyMayorStreamMuse", -1)
                        .contains("EgyMayorStreamMuse"));
        check("carried player keeps its actual form, not stale fmt",
                StartLogic.fmtForLiveUrl("http://h/1.m3u8", "TS first",
                        "http://h/1.m3u8", 0) == 1
                && StartLogic.fmtForLiveUrl("http://h/1.m3u8", "TS first",
                        "http://h/1.ts", 1) == 0
                && StartLogic.fmtForLiveUrl("http://h/1.ts?t=x",
                        "HLS first", "http://h/1?t=x", 0) == 5
                && StartLogic.fmtForLiveUrl("http://h/1.ts", "TS only",
                        "http://other/9.ts", 1) == 1
                && StartLogic.fmtForLiveUrl("http://h/1.ts", "TS only",
                        "", 2) == 2);
        check("never auto-switches engine, any type",
                !StartLogic.shouldSwitchEngine(true, false)
                && !StartLogic.shouldSwitchEngine(true, true)
                && !StartLogic.shouldSwitchEngine(false, false)
                && !StartLogic.shouldSwitchEngine(false, true));
        check("Built-in AC3/EAC3/DTS no decoder needs FFmpeg line",
                StartLogic.audioNeedsFfmpeg("audio/ac3", false)
                && StartLogic.audioNeedsFfmpeg("audio/eac3", false)
                && StartLogic.audioNeedsFfmpeg("audio/vnd.dts", false)
                && StartLogic.audioNeedsFfmpeg("audio/vnd.dts.hd", false)
                && StartLogic.audioNeedsFfmpeg("audio/true-hd", false)
                && StartLogic.audioNeedsFfmpegLine("audio/ac3")
                        .equals("AC3 audio: no platform decoder")
                && StartLogic.audioNeedsFfmpegLine("audio/eac3")
                        .equals("EAC3 audio: no platform decoder")
                && StartLogic.audioNeedsFfmpegLine("")
                        .equals("Audio: no platform decoder")
                && StartLogic.audioNeedsFfmpeg("audio/mpeg-L2", false)
                && !StartLogic.audioNeedsFfmpeg("audio/mpeg-L2", true)
                && StartLogic.audioNeedsFfmpegLine("audio/mpeg-L2")
                        .equals("MP2 audio: no platform decoder"));
        check("speed verify: 2x kept 1x retries, 1x never",
                StartLogic.speedVerifyRetry(2f, 1f)
                && StartLogic.speedVerifyRetry(2f, Float.NaN)
                && !StartLogic.speedVerifyRetry(2f, 2f)
                && !StartLogic.speedVerifyRetry(1f, 1f));
        check("mkv unknown audio remux once, mp4/live no",
                StartLogic.mkvUnknownAudioRemuxWorth(false,
                        false, ".mkv", "", false, false)
                && !StartLogic.mkvUnknownAudioRemuxWorth(false,
                        false, ".mp4", "", false, false)
                && !StartLogic.mkvUnknownAudioRemuxWorth(true,
                        false, ".mkv", "", false, false)
                && !StartLogic.mkvUnknownAudioRemuxWorth(false,
                        false, ".mkv", "audio/mp4a-latm",
                        false, false)
                && !StartLogic.mkvUnknownAudioRemuxWorth(false,
                        false, ".mkv", "", true, false)
                && !StartLogic.mkvUnknownAudioRemuxWorth(false,
                        false, ".mkv", "", false, true));
        check("cadence effect bypass mismatch only",
                StartLogic.cadenceEffectBypass(24f, 60f)
                && !StartLogic.cadenceEffectBypass(25f, 50f)
                && !StartLogic.cadenceEffectBypass(30f, 60f)
                && !StartLogic.cadenceEffectBypass(0f, 60f));
        check("speed remux: VOD once only, live/1x no",
                StartLogic.speedRemuxWorth(false, false,
                        false, false, 2f)
                && !StartLogic.speedRemuxWorth(true, false,
                        false, false, 2f)
                && !StartLogic.speedRemuxWorth(false, true,
                        false, false, 2f)
                && !StartLogic.speedRemuxWorth(false, false,
                        true, false, 2f)
                && !StartLogic.speedRemuxWorth(false, false,
                        false, true, 2f)
                && !StartLogic.speedRemuxWorth(false, false,
                        false, false, 1f));
        check("804 rescue: unknown codec yes, no track no",
                StartLogic.audioNotPlayingRescue("")
                && StartLogic.audioNotPlayingRescue(
                        "AC3 audio: no platform decoder")
                && !StartLogic.audioNotPlayingRescue(null));
        check("platform decoder present or AAC: no FFmpeg line",
                !StartLogic.audioNeedsFfmpeg("audio/ac3", true)
                && !StartLogic.audioNeedsFfmpeg("audio/mp4a-latm", false)
                && !StartLogic.audioNeedsFfmpeg("audio/mpeg", false)
                && !StartLogic.audioNeedsFfmpeg(null, false)
                && StartLogic.ffmpegAudioCodec("audio/mp4a-latm")
                        .equals(""));
        System.out.println("Quran runtime-check recovery, no reconnect loop");
        check("runtime check recognised by code and name",
                StartLogic.isRuntimeCheck(1004, "x")
                && StartLogic.isRuntimeCheck(0,
                        "ERROR_CODE_FAILED_RUNTIME_CHECK")
                && !StartLogic.isRuntimeCheck(2001,
                        "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"));
        check("runtime recovery changes something each step, then stops",
                StartLogic.runtimeRecoveryStep(false, false, false, true,
                        true, false)
                        == StartLogic.RUNTIME_SPEED_RESET
                && StartLogic.runtimeRecoveryStep(false, false, false, true,
                        true, true)
                        == StartLogic.RUNTIME_SAFE_PLAYER
                && StartLogic.runtimeRecoveryStep(false, false, false, true,
                        false, false)
                        == StartLogic.RUNTIME_SAFE_PLAYER
                && StartLogic.runtimeRecoveryStep(true, false, false, true,
                        false, false)
                        == StartLogic.RUNTIME_SAFE_PLAYER
                && StartLogic.runtimeRecoveryStep(true, true, false, true,
                        false, false)
                        == StartLogic.RUNTIME_ALT_URL
                && StartLogic.runtimeRecoveryStep(true, true, true, true,
                        false, false)
                        == StartLogic.RUNTIME_GIVE_UP
                && StartLogic.runtimeRecoveryStep(true, true, false, false,
                        false, false)
                        == StartLogic.RUNTIME_GIVE_UP);
        check("tunneling opt-in default off, learn broken only when on",
                !StartLogic.TUNNELING_DEFAULT
                && StartLogic.learnTunnelingBroken(true, true)
                && !StartLogic.learnTunnelingBroken(true, false)
                && !StartLogic.learnTunnelingBroken(false, true));
        check("tunneling only 1.00x platform audio, cues for resume",
                StartLogic.tunnelingAllowed(true, 1f, false)
                && !StartLogic.tunnelingAllowed(true, 1.5f, false)
                && !StartLogic.tunnelingAllowed(false, 1f, false)
                && !StartLogic.tunnelingAllowed(true, 1f, true)
                // Software video cannot tunnel: selector would
                // return HW tunneling decoders only and silently
                // override the SW pick / learned SW flip.
                && StartLogic.tunnelingAllowed(true, 1f, false, false)
                && !StartLogic.tunnelingAllowed(true, 1f, false, true)
                // Zero tap bytes is silence only when the tap
                // cannot be bypassed: tunneling (any decoder,
                // incl. FFmpeg/unknown) and passthrough both
                // bypass it -- movie playing with sound must
                // never false-retry "Tunneling failed"/"No
                // sound" (Ahmed videos 2026-12-16).
                && !StartLogic.silentProbeApplicable(true, 1f, false,
                        false)
                && !StartLogic.silentProbeApplicable(false, 1f, false,
                        true)
                && !StartLogic.silentProbeApplicable(true, 1f, true,
                        true)
                && StartLogic.silentProbeApplicable(false, 1f, false,
                        false)
                && StartLogic.silentProbeApplicable(true, 1.5f, false,
                        false)
                && StartLogic.silentProbeApplicable(true, 1f, true,
                        false)
                && StartLogic.passthroughBypassPossible(true,
                        "audio/ac3")
                && StartLogic.passthroughBypassPossible(true, "")
                && !StartLogic.passthroughBypassPossible(true,
                        "audio/mp4a-latm")
                && !StartLogic.passthroughBypassPossible(false,
                        "audio/ac3")
                && !StartLogic.disableMatroskaCues(false, false, 0)
                && !StartLogic.disableMatroskaCues(false, false, 60000)
                && StartLogic.disableMatroskaCues(false, true, 60000)
                && StartLogic.disableMatroskaCues(true, false, 0));
        check("movie seek: TS/MPEG form to original, in-place else",
                // TS first VOD order: 0 original, 1 .ts, 2 .m3u8, 3 .mpeg
                StartLogic.seekNeedsOriginalContainer(false, false,
                        "http://h/movie/u/p/1.mkv", "TS first", 1)
                && StartLogic.seekNeedsOriginalContainer(false, false,
                        "http://h/movie/u/p/1.mkv", "TS first", 3)
                && !StartLogic.seekNeedsOriginalContainer(false, false,
                        "http://h/movie/u/p/1.mkv", "TS first", 0)
                && !StartLogic.seekNeedsOriginalContainer(false, false,
                        "http://h/movie/u/p/1.mkv", "TS first", 2)
                && !StartLogic.seekNeedsOriginalContainer(true, false,
                        "http://h/live/u/p/1.ts", "TS first", 1)
                && !StartLogic.seekNeedsOriginalContainer(false, true,
                        "http://h/quran/1.mp3", "TS first", 1)
                && !StartLogic.seekNeedsOriginalContainer(false, false,
                        "http://h/files/1.mkv", "TS first", 1)
                && StartLogic.seekToleranceUs(false) == 2_000_000L
                && StartLogic.seekToleranceUs(true) == 0
                && StartLogic.seekStallLimitMs(false) == 12000
                && StartLogic.shouldStartPlaybackMs(500, true, true,
                        500, 2500)
                && !StartLogic.shouldStartPlaybackMs(500, true, false,
                        500, 2500));
        check("seek reset + built-in vod forms",
                // No-Range learned only on explicit evidence:
                // generic Matroska/seek text must not disable
                // cues host-wide (unseekable -> invented HLS
                // malformed, Doctor E08 Attempts 6).
                StartLogic.noRangeEvidence(416, "")
                && StartLogic.noRangeEvidence(0,
                        "HTTP 416 range not satisfiable")
                && !StartLogic.noRangeEvidence(0,
                        "MatroskaExtractor seek failed")
                && !StartLogic.noRangeEvidence(404, "range")
                // HLS malformed: next UNTRIED non-HLS form,
                // never back to the form that just failed.
                // TS first VOD: 0 orig, 1 .ts, 2 .m3u8, 3 .mpeg
                && StartLogic.nextNonHlsFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 2,
                        new boolean[]{true, true, false, false},
                        false) == 3
                && StartLogic.nextNonHlsFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 2,
                        new boolean[]{true, true, false, true},
                        false) == -1
                && StartLogic.nextNonHlsFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 2,
                        new boolean[4], false) == 0
                // Live TS first: 0 .ts, 1 .m3u8, 2 .mpeg, 3 bare
                && StartLogic.nextNonHlsFmt(
                        "http://h/live/u/p/1.ts", "TS first", 1,
                        new boolean[]{true, false, false, false},
                        true) == 2
                && StartLogic.builtInVodFormAllowed("TS first", 0)
                && !StartLogic.builtInVodFormAllowed("TS first", 1)
                && StartLogic.builtInVodFormAllowed("TS first", 2)
                && !StartLogic.builtInVodFormAllowed("TS first", 3)
                // Built-in VOD rescue: original -> HLS -> TS
                // last, never MPEG. Invented TS movie form
                // -38 (Ahmed video) so TS is never first;
                // original+HLS both dead left no form and
                // name retries retested the dead original
                // (Built-in movies/series dead 2026-12-17).
                && StartLogic.nextBuiltInVodFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 0,
                        new boolean[4]) == 2
                && StartLogic.nextBuiltInVodFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 2,
                        new boolean[]{true, false, false, false}) == 1
                && StartLogic.nextBuiltInVodFmt(
                        "http://h/series/u/p/1.mkv", "TS first", 1,
                        new boolean[]{true, false, true, false}) == -1
                && StartLogic.nextBuiltInVodFmt(
                        "http://h/movie/u/p/1.ts", "Auto", 0,
                        new boolean[4]) == 2
                // TS rescue may start only after HLS tried;
                // a learned TS form never starts Built-in VOD.
                && !StartLogic.builtInVodStartAllowed(
                        "TS first", 1, "", new boolean[4])
                && StartLogic.builtInVodStartAllowed(
                        "TS first", 1, "",
                        new boolean[]{true, false, true, false})
                && !StartLogic.builtInVodStartAllowed(
                        "TS first", 3, "",
                        new boolean[]{true, true, true, false})
                // allowed_output_formats is LIVE only: a
                // ts-only panel must not remove the VOD HLS
                // rescue (Built-in movie/series dead).
                && StartLogic.nextBuiltInVodFmt(
                        "http://h/movie/u/p/1.mkv", "TS first", 0,
                        new boolean[4], "ts") == 2
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/1.mkv", "TS first", 2,
                        false, "ts")
                        .equals("http://h/movie/u/p/1.m3u8"));
        check("built-in live rescue skips MPEG loading form",
                StartLogic.nextBuiltInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "TS first", 0,
                        new boolean[4]) == 1
                && StartLogic.nextBuiltInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "TS first", 1,
                        new boolean[]{true, false, false, false,
                                false, false}) == 5);
        check("built-in live start MPEG label -> TS form",
                StartLogic.builtInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "MPEG first", 0) == 0
                && StartLogic.builtInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "Auto", 2) == 0
                && StartLogic.builtInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "TS first", 0) == 0);
        check("server formats normalize + label",
                StartLogic.normalizeServerFormats("m3u8,ts,rtmp")
                        .equals("ts,m3u8,rtmp")
                && StartLogic.normalizeServerFormats("HLS")
                        .equals("m3u8")
                && StartLogic.normalizeServerFormats("rtmp")
                        .equals("rtmp")
                && StartLogic.normalizeServerFormats(
                        "dash,mpegts,mpg,smoothstreaming")
                        .equals("ts,mpeg,mpd,ism")
                && StartLogic.serverFormatsLabel("ts,mpd,rtmp")
                        .equals("TS, DASH, RTMP")
                && StartLogic.normalizeServerFormats(null).isEmpty()
                && StartLogic.serverFormatsLabel("ts,m3u8")
                        .equals("TS, HLS")
                && StartLogic.serverFormatsLabel("").isEmpty());
        check("formats fast path: canonical + uppercase ext",
                StartLogic.normalizeServerFormats("ts,m3u8")
                        .equals("ts,m3u8")
                && StartLogic.normalizeServerFormats("m3u8,mpeg")
                        .equals("m3u8,mpeg")
                && StartLogic.liveVariant(
                        "http://H/live/U/P/1.M3U8?tok=AbC",
                        "TS first", 0, "ts,m3u8")
                        .equals("http://H/live/U/P/1.ts?tok=AbC")
                && StartLogic.addressExt("http://h/1.TS?x=1")
                        .equals(".ts")
                && StartLogic.serverAddressKey("a1",
                        "HTTP://User:Pass@Host.Example:8080/live/u/p/1.ts")
                        .equals("a1|http://host.example:8080")
                && StartLogic.streamVariant(
                        "http://h/MOVIE/u/p/1.MKV", "TS first", 1,
                        false, "ts")
                        .equals("http://h/MOVIE/u/p/1.ts"));
        check("server formats filter invented forms, both players",
                // TS first pick, HLS-only panel: start HLS.
                StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "TS first", 0, "m3u8")
                        .equals("http://h/live/u/p/1.m3u8")
                // ts+m3u8 panel: MPEG/bare never invented.
                && StartLogic.liveVariant("http://h/live/u/p/1.ts",
                        "MPEG first", 0, "ts,m3u8")
                        .equals("http://h/live/u/p/1.ts")
                && StartLogic.nextLiveFmt("http://h/live/u/p/1.ts",
                        "TS first", 1,
                        new boolean[]{true, true, false, false},
                        "ts,m3u8") == -1
                && StartLogic.hlsFmtIndex("TS first", true, "ts") == -1
                // Unknown server info: Auto order.
                && StartLogic.liveVariant("http://h/live/u/p/1.ts",
                        "MPEG first", 0, "")
                        .equals("http://h/live/u/p/1.ts")
                && StartLogic.fmtForExt("Auto", ".mpd", true, "")
                        == 3);
        check("server formats live-only, VOD forms unfiltered",
                StartLogic.streamVariant(
                        "http://h/movie/u/p/1.mkv", "TS first", 0,
                        false, "m3u8")
                        .equals("http://h/movie/u/p/1.mkv")
                // Live allowed list says nothing about VOD
                // serving: rescue order stays list-type order.
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/1.mkv", "TS first", 1,
                        false, "m3u8")
                        .equals("http://h/movie/u/p/1.ts")
                && StartLogic.streamVariant(
                        "http://h/movie/u/p/1.mkv", "TS first", 2,
                        false, "ts")
                        .equals("http://h/movie/u/p/1.m3u8")
                && StartLogic.fmtForExt("TS first", ".mpeg", true,
                        "ts,m3u8") == -1
                && StartLogic.formExt("TS first", 0, true, "m3u8")
                        .equals(".m3u8")
                && StartLogic.builtInLiveFmt(
                        "http://h/live/u/p/1.ts", "MPEG first", 0,
                        "m3u8") == 0);
        byte[] tsBytes = new byte[564];
        tsBytes[0] = 0x47; tsBytes[188] = 0x47; tsBytes[376] = 0x47;
        check("byte sniff: HLS TS MPEG MKV MP4, no probe",
                StartLogic.sniffFormat(
                        "#EXTM3U\n#EXT-X-VERSION:3"
                                .getBytes(java.nio.charset
                                        .StandardCharsets.UTF_8),
                        18).equals(".m3u8")
                && StartLogic.sniffFormat(tsBytes, tsBytes.length)
                        .equals(".ts")
                && StartLogic.sniffFormat(new byte[]{
                        0, 0, 1, (byte) 0xba, 0}, 5)
                        .equals(".mpeg")
                && StartLogic.sniffFormat(new byte[]{
                        0x1a, 0x45, (byte) 0xdf, (byte) 0xa3}, 4)
                        .equals(".mkv")
                && StartLogic.sniffFormat(new byte[]{
                        0, 0, 0, 24, 'f', 't', 'y', 'p'}, 8)
                        .equals(".mp4")
                && StartLogic.sniffFormat(new byte[]{0x47, 1, 2}, 3)
                        .isEmpty());
        check("all IPTV formats automatic: DASH RTSP direct",
                // DASH invented only when server says mpd.
                StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 2, "ts,mpd")
                        .equals("http://h/live/u/p/1.mpd")
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.m3u8", true,
                        "mpd", -1, "") == 0
                && StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 0, "mpd")
                        .equals("http://h/live/u/p/1.mpd")
                // RTMP-only panel: HTTP forms still tried.
                && StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 0, "rtmp")
                        .equals("http://h/live/u/p/1.ts")
                // Direct links never rewritten, any format.
                && StartLogic.liveVariant("http://h/chan.mpd?t=x",
                        "Auto", 0).equals("http://h/chan.mpd?t=x")
                && StartLogic.liveVariant("rtsp://h/chan",
                        "Auto", 0).equals("rtsp://h/chan")
                && StartLogic.liveVariant("http://h/chan.flv",
                        "Auto", 1).equals("http://h/chan.flv")
                && StartLogic.streamVariant(
                        "http://cdn.example/film.avi",
                        "Auto", 1, false)
                        .equals("http://cdn.example/film.avi")
                // Address + mime + label for every format.
                && StartLogic.addressExt("http://h/a.mpd?tok=1")
                        .equals(".mpd")
                && StartLogic.addressExt("rtsp://h/a")
                        .equals(".rtsp")
                && StartLogic.addressExt("http://h/a.webm")
                        .equals(".webm")
                && StartLogic.mimeTypeForUrl("http://h/a.mpd")
                        .equals("application/dash+xml")
                && StartLogic.mimeTypeForUrl("rtsp://h/a")
                        .equals("application/x-rtsp")
                && StartLogic.mimeTypeForUrl("http://h/a.mkv")
                        .isEmpty()
                && StartLogic.formLabelForUrl("http://h/a.mpd")
                        .equals("DASH (.mpd)")
                // Built-in rescue skips DASH (Media3 only).
                && StartLogic.nextBuiltInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "Auto", 0,
                        new boolean[StartLogic.FORM_COUNT],
                        "ts,mpd") == -1
                // Sniff: DASH, Smooth, FLV, AVI, MP3, AAC.
                && StartLogic.sniffFormat(
                        ("<?xml version=\"1.0\"?>"
                                + "<MPD xmlns=\"urn:mpeg:dash\">")
                                .getBytes(java.nio.charset
                                        .StandardCharsets.UTF_8),
                        40).equals(".mpd")
                && StartLogic.sniffFormat(
                        "<SmoothStreamingMedia>".getBytes(
                                java.nio.charset
                                        .StandardCharsets.UTF_8),
                        22).equals(".ism")
                && StartLogic.sniffFormat(new byte[]{
                        'F', 'L', 'V', 1}, 4).equals(".flv")
                && StartLogic.sniffFormat(new byte[]{
                        'R', 'I', 'F', 'F', 0, 0, 0, 0,
                        'A', 'V', 'I', ' '}, 12).equals(".avi")
                && StartLogic.sniffFormat(new byte[]{
                        'I', 'D', '3', 4}, 4).equals(".mp3")
                && StartLogic.sniffFormat(new byte[]{
                        (byte) 0xff, (byte) 0xf1}, 2)
                        .equals(".aac"));
        check("Auto initial: memory > server > address, pick ignored",
                // Server memory HLS beats .ts address.
                StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.ts", true, "ts,m3u8",
                        -1, ".m3u8") == 1
                && StartLogic.initialFmtSource("Auto",
                        "http://h/live/u/p/1.ts", true, "ts,m3u8",
                        -1, ".m3u8").equals("memory")
                // No memory: .m3u8 address starts HLS.
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.m3u8", true, "",
                        -1, "") == 1
                && StartLogic.initialFmtSource("Auto",
                        "http://h/live/u/p/1.m3u8", true, "",
                        -1, "").equals("address")
                // Bare panel address, HLS-only server: form
                // appended (bare variant = no escape at all).
                && StartLogic.liveVariant("http://h/live/u/p/1",
                        "Auto", StartLogic.initialFmt("Auto",
                                "http://h/live/u/p/1", true,
                                "m3u8", -1, ""), "m3u8")
                        .equals("http://h/live/u/p/1.m3u8")
                && StartLogic.liveVariant("http://h/chan",
                        "Auto", 0).equals("http://h/chan")
                // Stored old pick ignored: memory still wins.
                && StartLogic.initialFmt("TS only",
                        "http://h/live/u/p/1.m3u8", true, "",
                        -1, ".m3u8") == 1
                && StartLogic.initialFmt("TS only",
                        "http://h/live/u/p/1.m3u8", true, "",
                        1, "") == 1
                && StartLogic.initialFmt("HLS first",
                        "http://h/live/u/p/1.ts", true, "",
                        2, ".ts") == 2
                && StartLogic.initialFmtSource("TS only",
                        "http://h/live/u/p/1.m3u8", true, "",
                        1, "").equals("memory")
                && !StartLogic.manualListType("MPEG first")
                && !StartLogic.manualListType("Auto")
                && !StartLogic.manualListType(null)
                // Auto: server formats beat the synthetic
                // .m3u8 live address (ts-first panel).
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.m3u8", true,
                        "ts,m3u8", -1, "") == 0
                && StartLogic.initialFmtSource("Auto",
                        "http://h/live/u/p/1.m3u8", true,
                        "ts,m3u8", -1, "").equals("server")
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.ts", true,
                        "m3u8", -1, "") == 0
                // Item/server byte memory still beat formats.
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.m3u8", true,
                        "ts,m3u8", 1, "") == 1
                // Item memory still first; VOD original always.
                && StartLogic.initialFmt("Auto",
                        "http://h/live/u/p/1.ts", true, "",
                        2, ".m3u8") == 2
                && StartLogic.initialFmt("Auto",
                        "http://h/movie/u/p/1.mkv", false, "",
                        2, ".ts") == 0
                && StartLogic.liveAltAllowed("Auto"));
        check("server address key + detected label",
                StartLogic.serverAddressKey("a1",
                        "http://user:pass@H.Example:8080/live/u/p/1.ts")
                        .equals("a1|http://h.example:8080")
                && StartLogic.serverAddressKey("a1", "/local.ts")
                        .isEmpty()
                && StartLogic.detectedLabel(".ts", "bytes")
                        .equals("detected TS (bytes)")
                && StartLogic.detectedLabel(".m3u8", "memory")
                        .equals("detected HLS (memory)")
                && StartLogic.listTypeLabel("Auto").equals("Auto")
                && StartLogic.listTypeLabel("junk").equals("Auto"));
        // Built-in live TS-first on a ts/m3u8 panel: TS
        // fails, escape is HLS direct (no probe), then
        // name retries stay on HLS, never back to dead TS.
        boolean[] biTried = new boolean[4];
        int biNext = StartLogic.nextBuiltInLiveFmt(
                "http://h/live/u/p/1.m3u8", "TS first", 0,
                biTried, "ts,m3u8");
        check("built-in TS escape HLS, name retry keeps HLS",
                biNext == 1 && biTried[0]
                && StartLogic.liveVariant(
                        "http://h/live/u/p/1.m3u8", "TS first",
                        biNext, "ts,m3u8")
                        .endsWith("/1.m3u8")
                && StartLogic.nextBuiltInLiveFmt(
                        "http://h/live/u/p/1.m3u8", "TS first",
                        biNext, biTried, "ts,m3u8") == -1
                && StartLogic.keepAltFormForUa(true, 1, true)
                && !StartLogic.keepAltFormForUa(true, 1, false)
                && !StartLogic.keepAltFormForUa(true, 0, true)
                && !StartLogic.keepAltFormForUa(false, 1, true));
        check("info last error full, urls stripped only",
                StartLogic.infoErrorText(
                        " AudioSink$InitializationException: "
                        + "AudioTrack init failed 0 "
                        + "Config(44100,12,2,44100) Format(1, null)")
                        .contains("Format(1, null)")
                && StartLogic.infoErrorText(
                        "x http://h/movie/u/p/1.mkv y")
                        .equals("x [url] y")
                && StartLogic.infoErrorText(null).equals(""));
        check("audio init hold rides transient, then surfaces",
                StartLogic.holdAudioInitError(1000, 1000)
                && StartLogic.holdAudioInitError(1000, 2499)
                && !StartLogic.holdAudioInitError(1000, 2500)
                && !StartLogic.holdAudioInitError(0, 1000)
                && StartLogic.audioInitRetryDue(0, 1000)
                && !StartLogic.audioInitRetryDue(1000, 1049)
                && StartLogic.audioInitRetryDue(1000, 1050));
        check("runtime recovery plain player runs at 1x, pick kept",
                StartLogic.effectiveSpeed(1.5f, true) == 1f
                && StartLogic.effectiveSpeed(1.5f, false) == 1.5f
                && StartLogic.effectiveSpeed(0.5f, true) == 1f);
        check("video decoder failure codes, audio mime excluded",
                StartLogic.videoDecoderFailure(4001, "x", "video/avc")
                && StartLogic.videoDecoderFailure(4003, "x", "")
                && StartLogic.videoDecoderFailure(0,
                        "ERROR_CODE_DECODING_FAILED", "OMX.allwinner")
                && !StartLogic.videoDecoderFailure(4003, "x",
                        "audio/ac3 decoder")
                && !StartLogic.videoDecoderFailure(2004,
                        "ERROR_CODE_IO_BAD_HTTP_STATUS", "video/avc")
                && !StartLogic.isDecoderFailure(1004,
                        "ERROR_CODE_FAILED_RUNTIME_CHECK"));
        check("decoder order hardware first, software after failure",
                StartLogic.videoDecoderRank("OMX.allwinner.video.decoder",
                        false, true, true, false) == 0
                && StartLogic.videoDecoderRank("c2.android.avc.decoder",
                        true, false, false, false) == 3
                && StartLogic.videoDecoderRank("c2.android.avc.decoder",
                        true, false, false, true) == 0
                && StartLogic.videoDecoderRank("OMX.allwinner.video.decoder",
                        false, true, true, true) == 2
                && StartLogic.softwareVideoDecoder(
                        "omx.google.h264.decoder", false, true)
                && StartLogic.hardwareDecoderName(
                        "OMX.allwinner.video.decoder")
                && !StartLogic.hardwareDecoderName(
                        "c2.android.avc.decoder")
                && !StartLogic.hardwareDecoderName(""));
        check("decoder try order hardware first, fresh built-in retry",
                StartLogic.decoderTryRank(
                        "OMX.allwinner.video.decoder.hevc",
                        false, true, true, false)
                    < StartLogic.decoderTryRank(
                        "c2.android.hevc.decoder",
                        true, false, false, false)
                && StartLogic.decoderTryRank(
                        "c2.android.hevc.decoder",
                        true, false, false, true)
                    < StartLogic.decoderTryRank(
                        "OMX.allwinner.video.decoder.hevc",
                        false, true, true, true)
                && StartLogic.freshBuiltInOnRetry(true, true)
                && !StartLogic.freshBuiltInOnRetry(true, false)
                && !StartLogic.freshBuiltInOnRetry(false, true));
        check("decoder info label hardware/software actual",
                "Hardware".equals(StartLogic.decoderKind(
                        "OMX.allwinner.video.decoder.avc"))
                && "Software".equals(StartLogic.decoderKind(
                        "FfmpegAudioRenderer"))
                && "Software".equals(StartLogic.decoderKind(
                        "c2.android.aac.decoder"))
                && "Software".equals(StartLogic.decoderKind(
                        "OMX.google.aac.decoder"))
                && "Hardware".equals(StartLogic.decoderKind(
                        "c2.qti.avc.decoder"))
                && "".equals(StartLogic.decoderKind(""))
                && "".equals(StartLogic.decoderKind(null))
                && "OMX.allwinner.video.decoder.avc (Hardware)"
                        .equals(StartLogic.decoderLabel(
                                "OMX.allwinner.video.decoder.avc"))
                && "—".equals(StartLogic.decoderLabel("")));
        check("top bar fewer lines, V and A same line full",
                StartLogic.playerInfoLines("ExoPlayer2 2.19.1",
                        "OMX.allwinner.video.decoder.avc (Hardware)",
                        "mp4a-latm / c2.android.aac.decoder (Software)",
                        "1280x720", "Live").equals(
                        "1280x720 · ExoPlayer2 2.19.1 · Live\n"
                        + "V: OMX.allwinner.video.decoder.avc (Hardware)"
                        + " · A: mp4a-latm / c2.android.aac.decoder"
                        + " (Software)")
                && StartLogic.playerInfoLines("Built-in",
                        "OMX.allwinner.video.decoder.avc (Hardware)",
                        "", "1920x1080", "Live").equals(
                        "1920x1080 · Built-in · Live\n"
                        + "V: OMX.allwinner.video.decoder.avc (Hardware)")
                && StartLogic.playerInfoLines("ExoPlayer2 2.19.1", "",
                        "mp3 / c2.android.mp3.decoder (Software)",
                        "", "Quran").equals(
                        "ExoPlayer2 2.19.1 · Quran\n"
                        + "A: mp3 / c2.android.mp3.decoder (Software)")
                && StartLogic.playerInfoLines("ExoPlayer2 2.19.1", "", "",
                        "", "Quran").equals("ExoPlayer2 2.19.1 · Quran")
                && StartLogic.playerInfoLines("", "", "",
                        "", "").equals("")
                && "start 1.4s".equals(StartLogic.startLabel("1.4s"))
                && "".equals(StartLogic.startLabel(""))
                && "".equals(StartLogic.startLabel(null))
                // Played time top bar + Info (Ahmed).
                && "".equals(StartLogic.playedLabel(-1))
                && "played 0:00".equals(
                        StartLogic.playedLabel(0))
                && "played 1:05".equals(
                        StartLogic.playedLabel(65000))
                && "played 1:02:03".equals(
                        StartLogic.playedLabel(3723000))
                && "12:34".equals(
                        StartLogic.playedTime(754000)));
        check("top bar V A SW HW always shown, Built-in no name",
                "HW".equals(StartLogic.topBarVideoLabel("", false, 0))
                && "SW probe (8 HW held)".equals(
                        StartLogic.topBarVideoLabel("", true, 8))
                && "SW probe".equals(
                        StartLogic.topBarVideoLabel(null, true, 0))
                && "c2.android.avc.decoder (Software)".equals(
                        StartLogic.topBarVideoLabel(
                                "c2.android.avc.decoder", false, 0))
                && "SW transform MP2 \u2192 AAC".equals(
                        StartLogic.topBarAudioLabel("", "", true,
                                true, "MP2"))
                && "SW transform".equals(
                        StartLogic.topBarAudioLabel("", "", false,
                                true, ""))
                && "Platform".equals(
                        StartLogic.topBarAudioLabel("", "", false,
                                false, ""))
                && "Platform AC3".equals(
                        StartLogic.topBarAudioLabel("audio/ac3", "",
                                false, false, ""))
                && StartLogic.playerInfoLines("Built-in",
                        StartLogic.topBarVideoLabel("", true, 8),
                        StartLogic.topBarAudioLabel("", "", true,
                                true, "MP2"),
                        "720x576", "Live").equals(
                        "720x576 \u00b7 Built-in \u00b7 Live\n"
                        + "V: SW probe (8 HW held)"
                        + " \u00b7 A: SW transform MP2 \u2192 AAC"));
        check("transform silent watchdog rescue Platform",
                StartLogic.builtinTransformSilent(40, 0, 0, 3000)
                && StartLogic.builtinTransformSilent(100, 90, 0, 5000)
                && !StartLogic.builtinTransformSilent(39, 0, 0, 9000)
                && !StartLogic.builtinTransformSilent(100, 0, 0, 2999)
                && !StartLogic.builtinTransformSilent(100, 90, 1200,
                        5000));
        check("decoder name kept on same-item reuse, blank on rebuild/zap",
                "OMX.allwinner.video.decoder.avc".equals(
                        StartLogic.decoderNameAfterAttempt(
                                "OMX.allwinner.video.decoder.avc",
                                true, true))
                && "".equals(StartLogic.decoderNameAfterAttempt(
                        "OMX.allwinner.video.decoder.avc",
                        false, true))
                && "".equals(StartLogic.decoderNameAfterAttempt(
                        "OMX.allwinner.video.decoder.avc",
                        true, false))
                && "".equals(StartLogic.decoderNameAfterAttempt(
                        null, true, true))
                && StartLogic.afrSwitchNeeded(7, 0)
                && StartLogic.afrSwitchNeeded(7, 3)
                && !StartLogic.afrSwitchNeeded(7, 7)
                && !StartLogic.afrSwitchNeeded(0, 7));
        check("continue one series, episodes E01 E02 E03 collapse",
                ScrollLogic.continueGroupKey(3, "a:3:11",
                        "a:2:99", "DOCTOR.S1.E03").equals(
                        ScrollLogic.continueGroupKey(3, "a:3:10",
                                "a:2:99", "DOCTOR.S1.E01"))
                && ScrollLogic.continueGroupKey(3, "a:3:11", "",
                        "DOCTOR.S1.E03").equals(
                        ScrollLogic.continueGroupKey(3, "a:3:12", "",
                                "DOCTOR.S1.E02"))
                && !ScrollLogic.continueGroupKey(3, "a:3:11", "",
                        "DOCTOR.S1.E03").equals(
                        ScrollLogic.continueGroupKey(3, "b:3:11", "",
                                "DOCTOR.S1.E03"))
                && !ScrollLogic.continueGroupKey(3, "a:3:11", "",
                        "DOCTOR.S1.E03").equals(
                        ScrollLogic.continueGroupKey(3, "a:3:21", "",
                                "OTHER.S1.E03"))
                && ScrollLogic.continueGroupKey(1, "a:1:5", "",
                        "Movie").equals("key:a:1:5"));
        check("FFmpeg-first setting only, Auto platform-first",
                StartLogic.swAudioFor(true, "Transform first")
                && StartLogic.swAudioFor(true, "FFmpeg first")
                && !StartLogic.swAudioFor(false, "Auto")
                && !StartLogic.swAudioFor(false, null));
        check("Exo FFmpeg extension mode matrix",
                StartLogic.extensionRendererMode(true,
                        "audio/mp4a-latm", true)
                        == StartLogic.EXT_PREFER
                && StartLogic.extensionRendererMode(false,
                        "audio/ac3", true)
                        == StartLogic.EXT_ON
                && StartLogic.extensionRendererMode(false,
                        "audio/eac3", true)
                        == StartLogic.EXT_ON
                && StartLogic.extensionRendererMode(false,
                        "audio/vnd.dts", true)
                        == StartLogic.EXT_ON
                && StartLogic.extensionRendererMode(false,
                        "audio/true-hd", false)
                        == StartLogic.EXT_ON
                && StartLogic.extensionRendererMode(false,
                        "audio/mpeg-L2", true)
                        == StartLogic.EXT_OFF
                && StartLogic.extensionRendererMode(false,
                        "", true) == StartLogic.EXT_OFF
                && StartLogic.extensionRendererMode(false,
                        "audio/mp4a-latm", true)
                        == StartLogic.EXT_OFF
                && StartLogic.extensionRendererMode(false,
                        "", false) == StartLogic.EXT_ON
                && StartLogic.safeExtensionRendererMode(true)
                        == StartLogic.EXT_PREFER
                && StartLogic.safeExtensionRendererMode(false)
                        == StartLogic.EXT_OFF);
        check("manual switch audio material",
                StartLogic.manualSwitchSwAudio(
                        "ExoPlayer2 2.19.1", 1, false,
                        false, false)
                && !StartLogic.manualSwitchSwAudio(
                        "ExoPlayer2 2.19.1", 0, true,
                        true, true)
                && StartLogic.manualSwitchSwAudio("IJK",
                        -1, false, false, false)
                && StartLogic.manualSwitchSwAudio(
                        "ExoPlayer2 2.19.1", -1, true,
                        false, true)
                && !StartLogic.manualSwitchSwAudio(
                        "ExoPlayer2 2.19.1", -1, true,
                        false, false)
                && StartLogic.manualSwitchSwAudio(
                        "ExoPlayer2 2.19.1", -1, false,
                        true, false)
                && StartLogic.initialSwAudio("IJK", false)
                && StartLogic.initialSwAudio(
                        "ExoPlayer2 2.19.1", true)
                && !StartLogic.initialSwAudio(
                        "ExoPlayer2 2.19.1", false));
        check("learn FFmpeg audio actual decoder",
                StartLogic.learnFfmpegAudio(false,
                        "ffmpeg", "audio/ac3")
                && StartLogic.learnFfmpegAudio(true, "",
                        "audio/mpeg-L2")
                && !StartLogic.learnFfmpegAudio(false,
                        "c2.android.aac.decoder",
                        "audio/ac3")
                && !StartLogic.learnFfmpegAudio(true,
                        "ffmpeg", ""));
        check("sniff MKV/MP4 rescue maps to VOD original, not live",
                StartLogic.rescueExtForSniff(".mkv", false)
                        .isEmpty()
                && StartLogic.rescueExtForSniff(".mp4", false)
                        .isEmpty()
                && StartLogic.fmtForExt("TS first", ".mkv",
                        false, "") == 0
                && StartLogic.fmtForExt("HLS only", ".mp4",
                        false, "ts,m3u8") == 0
                && StartLogic.fmtForExt("Auto", ".mkv",
                        true, "") == -1
                && StartLogic.fmtForExt("Auto", ".mpg",
                        true, "") == 2
                && StartLogic.fmtForExt("Auto", ".ts",
                        false, "") == 1);
        check("MP2+tunneling selector ends remapped non-tunneling",
                java.util.Arrays.equals(
                        StartLogic.decoderQueryAttempts(
                                "audio/mpeg-L2", true),
                        new String[]{"audio/mpeg-L2|1",
                                "audio/mpeg-L2|0",
                                "audio/mpeg|1",
                                "audio/mpeg|0"})
                && java.util.Arrays.equals(
                        StartLogic.decoderQueryAttempts(
                                "audio/mpeg-L2", false),
                        new String[]{"audio/mpeg-L2|0",
                                "audio/mpeg|0"})
                && java.util.Arrays.equals(
                        StartLogic.decoderQueryAttempts(
                                "audio/mp4a-latm", true),
                        new String[]{"audio/mp4a-latm|1",
                                "audio/mp4a-latm|0"})
                && StartLogic.decoderQueryAttempts(null, true)
                        .length == 0);
        check("MP2 queries platform MP3 decoder, others as-is",
                "audio/mpeg".equals(
                        StartLogic.decoderQueryMime("audio/mpeg-L2"))
                && "audio/mpeg".equals(
                        StartLogic.decoderQueryMime("audio/mpeg-L1"))
                && "audio/mp4a-latm".equals(
                        StartLogic.decoderQueryMime("audio/mp4a-latm"))
                && "audio/ac3".equals(
                        StartLogic.decoderQueryMime("audio/ac3"))
                && "video/avc".equals(
                        StartLogic.decoderQueryMime("video/avc"))
                && StartLogic.decoderQueryMime(null) == null);
        check("audio decoder failure flips audio, not video",
                StartLogic.audioDecoderFailure(4001, "x",
                        "audio/mpeg-L2 decoder")
                && StartLogic.audioDecoderFailure(0,
                        "ERROR_CODE_DECODER_INIT_FAILED",
                        "OMX.allwinner.audio.decoder.mp3 audio/mpeg")
                && !StartLogic.audioDecoderFailure(4001, "x",
                        "video/avc decoder")
                && !StartLogic.audioDecoderFailure(4001, "x",
                        "audio/ac3 video/avc")
                && !StartLogic.audioDecoderFailure(2004,
                        "ERROR_CODE_IO_BAD_HTTP_STATUS",
                        "audio/mpeg-L2")
                // Name-only cause, no mime (photo
                // 2026-12-31 c2.mp3 IllegalState): audio,
                // never video; video name stays video.
                && StartLogic.audioDecoderFailure(4001, "x",
                        "MediaCodecDecoderException: Decoder "
                        + "failed: c2.android.mp3.decoder "
                        + "IllegalStateException")
                && !StartLogic.videoDecoderFailure(4001, "x",
                        "Decoder failed: "
                        + "c2.android.mp3.decoder")
                && StartLogic.videoDecoderFailure(4001, "x",
                        "Decoder failed: OMX.allwinner"
                        + ".video.decoder.avc")
                && !StartLogic.audioDecoderFailure(4001, "x",
                        "Decoder failed: OMX.allwinner"
                        + ".video.decoder.avc")
                // Plain bundled into MPEG flip on SW:
                // safe SW dropping still reaches safe HW;
                // explicit Software never overridden.
                && StartLogic.dropRecoveryStep(true, true,
                        true, "Auto", true, false, true)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.dropRecoveryStep(true, true,
                        true, "Software", true, false, true)
                        == StartLogic.DROP_STEP_NONE);
        check("AAC dropped: flip to FFmpeg safe, then safe SW, "
                + "AC3 never flips back to platform",
                StartLogic.audioClockFlipMime("audio/mp4a-latm")
                && StartLogic.hangAudioFlip("audio/mp4a-latm",
                        false, "c2.android.aac.decoder")
                && StartLogic.audioFlipToSwAudio(
                        "c2.android.aac.decoder",
                        "audio/mp4a-latm", false)
                && !StartLogic.audioFlipToSwAudio(
                        "ffmpegLavc60-aac",
                        "audio/mp4a-latm", true)
                && StartLogic.safeAudioSw("audio/mp4a-latm",
                        true, true)
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true, true, true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Hardware", false, true,
                        true, true)
                        == StartLogic.DROP_STEP_NONE
                && StartLogic.materialRecoveryStep(true, true,
                        false, "Auto", true, true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.hangAudioFlip("audio/ac3",
                        false, "c2.android.ac3.decoder")
                && !StartLogic.hangAudioFlip("audio/ac3",
                        false, "ffmpegLavc60-ac3")
                && StartLogic.audioFlipToSwAudio(
                        "ffmpegLavc60-ac3", "audio/ac3", true)
                && !StartLogic.stereoStepSwAudio(
                        "audio/mp4a-latm", false, true));
        check("MP3 decoder failure flips+safe at once, sink keeps step",
                StartLogic.previewAudioFlip(
                        "ERROR_CODE_DECODING_FAILED",
                        "audio/mpeg", false,
                        "c2.android.mp3.decoder", true, false)
                && StartLogic.previewAudioFlip(
                        "ERROR_CODE_DECODING_FAILED",
                        "audio/mpeg", false,
                        "ffmpegLavc60-mp3", true, false)
                && !StartLogic.previewAudioFlip(
                        "ERROR_CODE_DECODING_FAILED",
                        "audio/mpeg", true,
                        "c2.android.mp3.decoder", true, false)
                && !StartLogic.previewAudioFlip(
                        "ERROR_CODE_AUDIO_TRACK_INIT_FAILED",
                        "audio/mpeg", false,
                        "c2.android.mp3.decoder", true, true)
                && !StartLogic.previewAudioFlip(
                        "ERROR_CODE_DECODING_FAILED",
                        "audio/mpeg", false,
                        "c2.android.mp3.decoder", false, false));
        check("photos 02:09-02:11 early burst, SW-drop HW "
                + "same audio, unknown-mime MP3 flip, "
                + "flip-back fourth combo, no HW repeat",
                // 02:09: 184 dropped 1.3s after ready,
                // 12.8s banked, seek grace (attempt) 4s:
                // eligible now; seek-recent and ahead<2s
                // (02:10 attempt 1, ahead 0.6s) excluded.
                StartLogic.dropEvidenceEligible(true, true,
                        true, true, false, false, false,
                        false, true, true, false, false,
                        1f, 12800, 1300, 2000, 184, 4000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 12800, 1300, 2000, 184, 1000)
                && !StartLogic.dropEvidenceEligible(true,
                        true, true, true, false, false,
                        false, false, true, true, false,
                        false, 1f, 600, 1300, 2000, 50, 4000)
                && StartLogic.decoderCannotKeepUp(184, 2000,
                        184, 4000)
                // Healthy/learn gate reads Info total:
                // evidence 0 + total 184 blocks 5s proof
                // and SW learning.
                && StartLogic.dropGateTotal(0, 184) == 184
                && !StartLogic.droppedHealthyOk(
                        StartLogic.dropGateTotal(0, 184),
                        1000, 5000)
                && !StartLogic.swLearnOk(
                        StartLogic.dropGateTotal(0, 184))
                // Actual decoder wins over requested flag.
                && StartLogic.actualVideoSw(
                        "c2.android.avc.decoder", false)
                && !StartLogic.actualVideoSw(
                        "OMX.allwinner.video.decoder.avc", true)
                && StartLogic.actualVideoSw("", true)
                // SW dropping Auto preempts audio flip;
                // explicit picks never preempted.
                && StartLogic.swDropPreemptsAudioFlip(true,
                        true, true, "Auto")
                && !StartLogic.swDropPreemptsAudioFlip(true,
                        true, true, "Software")
                && !StartLogic.swDropPreemptsAudioFlip(true,
                        true, true, "Hardware")
                && !StartLogic.swDropPreemptsAudioFlip(true,
                        true, false, "Auto")
                // Matrix: safe SW pre-flip -> HW; safe HW
                // post-flip -> SW; safe SW post-flip ->
                // flip-back, never HW repeat.
                && StartLogic.dropRecoveryStep(true, true,
                        true, "Auto", true, false, true, false)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true, true, true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.dropRecoveryStep(true, true,
                        true, "Auto", true, false, true, true,
                        true)
                        == StartLogic.DROP_STEP_NONE
                // Encoded FFmpeg: no flip-back exists, so
                // plain HW flipped clock still untried.
                && StartLogic.dropRecoveryStep(true, true,
                        true, "Auto", true, false, true, true,
                        false)
                        == StartLogic.DROP_STEP_SAFE_HW
                && StartLogic.audioFlipBackStep(true, true,
                        true, true, false, "audio/mp4a-latm",
                        "c2.android.aac.decoder", false)
                && !StartLogic.audioFlipBackStep(true, true,
                        true, true, true, "audio/mp4a-latm",
                        "c2.android.aac.decoder", false)
                && !StartLogic.audioFlipBackStep(true, true,
                        true, true, false, "audio/ac3",
                        "ffmpegLavc60-ac3", true)
                // 02:10: mime unknown, decoder name mp3:
                // flip/crash flip still fire.
                && "audio/mpeg".equals(StartLogic
                        .effectiveAudioMime("",
                                "c2.android.mp3.decoder"))
                && StartLogic.hangAudioFlip("", false,
                        "c2.android.mp3.decoder")
                && StartLogic.previewAudioFlip(
                        "ERROR_CODE_DECODING_FAILED", "",
                        false, "c2.android.mp3.decoder",
                        true, false)
                && StartLogic.audioFlipToSwAudio(
                        "c2.android.mp3.decoder", "", false)
                // 02:11: absurd ahead + pinned rendered
                // form: no form flip; decoding-failed
                // classification by cause name.
                && StartLogic.absurdAheadMs(3890000)
                && !StartLogic.materialFormFlipAllowed(1, 1,
                        false)
                && StartLogic.videoDecoderFailure(4003,
                        "ERROR_CODE_DECODING_FAILED",
                        "Decoder failed: OMX.allwinner"
                                + ".video.decoder.avc")
                && StartLogic.audioDecoderFailure(4003,
                        "ERROR_CODE_DECODING_FAILED",
                        "Decoder failed: c2.android"
                                + ".mp3.decoder"));
        check("decoding failed matrix no UA repeat, HW drop plain SW",
                // 02:41: plain HW platform MP3 decoding
                // failed -> flip -> SW -> flip-back -> none.
                StartLogic.decodingFailedLabel(
                        "decoding failed")
                && StartLogic.decodingFailedLabel(
                        "ERROR_CODE_DECODING_FAILED (4003)")
                && !StartLogic.decodingFailedLabel(
                        "network timed out")
                && StartLogic.decodingMatrixStep(false,
                        false, false, false, "Auto", true)
                        == StartLogic.DECODE_STEP_PLAIN_SAME
                && StartLogic.decodingMatrixStep(true,
                        false, false, false, "Auto", true)
                        == StartLogic.DECODE_STEP_FLIP_AUDIO
                && StartLogic.decodingMatrixStep(true,
                        false, true, false, "Auto", true)
                        == StartLogic.DECODE_STEP_PLAIN_SW
                && StartLogic.decodingMatrixStep(true,
                        true, true, false, "Auto", true)
                        == StartLogic.DECODE_STEP_FLIP_BACK
                && StartLogic.decodingMatrixStep(true,
                        true, true, true, "Auto", true)
                        == StartLogic.DECODE_STEP_NONE
                // SW start: plain HW same, then flip/SW/back.
                && StartLogic.decodingMatrixStep(true,
                        true, false, false, "Auto", true)
                        == StartLogic.DECODE_STEP_PLAIN_HW
                // Explicit picks never overridden.
                && StartLogic.decodingMatrixStep(true,
                        false, true, false, "Hardware", true)
                        == StartLogic.DECODE_STEP_FLIP_BACK
                && StartLogic.decodingMatrixStep(true,
                        true, false, false, "Software", true)
                        == StartLogic.DECODE_STEP_FLIP_AUDIO
                // No flip available: video change, no loop.
                && StartLogic.decodingMatrixStep(true,
                        false, false, false, "Auto", false)
                        == StartLogic.DECODE_STEP_PLAIN_SW
                && StartLogic.decodingMatrixStep(true,
                        true, true, false, "Auto", false)
                        == StartLogic.DECODE_STEP_NONE
                // AAC photo: plain HW FFmpeg dropped 194 ->
                // plain SW same audio, not flip repeat HW.
                && StartLogic.hwDropPreemptsAudioFlip(true,
                        true, false, true, "Auto")
                && !StartLogic.hwDropPreemptsAudioFlip(true,
                        true, false, false, "Auto")
                && !StartLogic.hwDropPreemptsAudioFlip(true,
                        true, false, true, "Hardware")
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true, true,
                        false)
                        == StartLogic.DROP_STEP_SAFE_SW
                // HLS photo: SW + FFmpeg MP3 labelled
                // platform only; actual decoder wins.
                && " (SW transform audio)".equals(StartLogic
                        .audioModeLabelForBuiltMode(
                                0, "ffmpegLavc60.3.100-mp3"))
                && " (platform audio)".equals(StartLogic
                        .audioModeLabelForBuiltMode(
                                0, "c2.android.mp3.decoder"))
                // SW+FFmpeg renderer hang: flip-back to
                // platform inside safe SW, never HW repeat.
                && StartLogic.audioFlipBackStep(true, true,
                        true, true, false, "audio/mpeg-L2",
                        "ffmpegLavc60.3.100-mp3", true));
        check("dropped full: safe same audio first, flip inside safe",
                StartLogic.safeSameAudioFirst(false, false)
                && !StartLogic.safeSameAudioFirst(true, false)
                && !StartLogic.safeSameAudioFirst(false, true)
                // Renderer hang platform AAC: safe same
                // audio first, so all 4 safe tuples fit
                // the 5 retries, no identical repeat.
                && StartLogic.safeSameAudioFirst(false,
                        false, "c2.android.aac.decoder",
                        "audio/mp4a-latm")
                && StartLogic.safeSameAudioFirst(false,
                        false, "ffmpegLavc60.3.100-mp3",
                        "audio/mpeg")
                && StartLogic.safeSameAudioFirst(false,
                        false, "", "audio/mp4a-latm")
                && !StartLogic.safeSameAudioFirst(true,
                        false, "c2.android.aac.decoder",
                        "audio/mp4a-latm")
                // TS HW dropped 50 + renderer hang,
                // FFmpeg MP3: attempt 2 must not repeat
                // HW + FFmpeg MP3 plain-same. Bundle
                // plain + flip to platform; hang alone
                // keeps plain-same first.
                && !StartLogic.safeSameAudioFirst(false,
                        false, "ffmpegLavc60.3.100-mp3",
                        "audio/mpeg", true)
                && StartLogic.safeSameAudioFirst(false,
                        false, "ffmpegLavc60.3.100-mp3",
                        "audio/mpeg", false)
                && !StartLogic.audioFlipToSwAudio(
                        "ffmpegLavc60.3.100-mp3",
                        "audio/mpeg", true)
                // Then plain HW platform dropping ->
                // plain SW platform; SW platform hang
                // -> flip-back plain SW FFmpeg. No tuple
                // repeats inside the 5.
                && StartLogic.hwDropPreemptsAudioFlip(true,
                        true, false, true, "Auto")
                && StartLogic.dropRecoveryStep(true, true,
                        false, "Auto", false, true, true,
                        true)
                        == StartLogic.DROP_STEP_SAFE_SW
                && StartLogic.audioFlipBackStep(true, true,
                        true, true, false, "audio/mpeg",
                        "c2.android.mp3.decoder", false)
                // Actual clock preserved across rebuild:
                // FFmpeg running under platform label stays
                // FFmpeg in safe; platform stays platform.
                && StartLogic.actualSwAudio(
                        "ffmpegLavc60.3.100-mp3", false)
                && !StartLogic.actualSwAudio(
                        "c2.android.mp3.decoder", true)
                && StartLogic.actualSwAudio("", true)
                && !StartLogic.actualSwAudio(null, false)
                && !StartLogic.audioFlipToSwAudio(
                        "ffmpegLavc60.3.100-mp3",
                        "audio/mpeg-L2", true));
        check("audio track init rescues sink, HLS malformed marked",
                StartLogic.isAudioTrackFailure(5001, "x")
                && StartLogic.isAudioTrackFailure(5004, "x")
                && StartLogic.isAudioTrackFailure(0,
                        "ERROR_CODE_AUDIO_TRACK_INIT_FAILED")
                && !StartLogic.isAudioTrackFailure(4001, "x")
                && StartLogic.audioDecoderFailure(5001,
                        "ERROR_CODE_AUDIO_TRACK_INIT_FAILED", "")
                && StartLogic.isManifestMalformed(3002, "x")
                && StartLogic.isManifestMalformed(0,
                        "ERROR_CODE_PARSING_MANIFEST_MALFORMED")
                && !StartLogic.isManifestMalformed(3001, "x")
                && StartLogic.audioRescueStep(true, false,
                        false, false)
                        == StartLogic.AUDIO_RESCUE_SINK
                && StartLogic.audioRescueStep(true, true,
                        false, false)
                        == StartLogic.AUDIO_RESCUE_SAFE
                && StartLogic.audioRescueStep(false, false,
                        false, false)
                        == StartLogic.AUDIO_RESCUE_SAFE
                // Sink suspect: sink + flip spent 2 of 3, so
                // stereo is third (plain would make it a
                // 4th step, unreachable in the budget).
                && StartLogic.audioRescueStep(true, true,
                        true, false, false)
                        == StartLogic.AUDIO_RESCUE_STEREO
                && StartLogic.audioRescueStep(true, true,
                        true, false, true)
                        == StartLogic.AUDIO_RESCUE_SAFE
                // Sink never suspect: flip + plain spend 2,
                // third retry is stereo, never form/UA.
                && StartLogic.audioRescueStep(false, false,
                        true, true, false)
                        == StartLogic.AUDIO_RESCUE_STEREO
                && StartLogic.audioRescueStep(false, false,
                        true, true, true)
                        == StartLogic.AUDIO_RESCUE_NONE
                // Decoded PCM: stereo always (HDMI 8ch LPCM
                // AudioTrack rejected, audio track init
                // failed). Passthrough: device cap clamped.
                && StartLogic.audioMaxChannels(8, false) == 2
                && StartLogic.audioMaxChannels(6, false) == 2
                && StartLogic.audioMaxChannels(0, true) == 2
                && StartLogic.audioMaxChannels(2, true) == 2
                && StartLogic.audioMaxChannels(6, true) == 6
                && StartLogic.audioMaxChannels(8, true) == 8
                && StartLogic.audioMaxChannels(12, true) == 8);
        check("dead switch line none Built-in alone",
                "".equals(StartLogic.deadSwitchTarget(
                        "Built-in", "Built-in player error -38/0",
                        false))
                && "".equals(StartLogic.deadSwitchTarget(
                        "Built-in", "HTTP 403", false)));
        check("needs-engine marks gone Built-in alone",
                "".equals(StartLogic.needsEngineLabel("IJK"))
                && "".equals(StartLogic.needsAfterHealthy(
                        "IJK", "Built-in"))
                && "".equals(StartLogic.previewDeadLine(
                        "Built-in", "decoder unsupported",
                        34)));
        check("no dead switch Built-in alone",
                "".equals(StartLogic.deadSwitchTarget(
                        "Built-in", "decoder unsupported",
                        false, false, 34, "IJK"))
                && "".equals(StartLogic.audioSwitchTarget(
                        "Built-in", 34)));
        check("exo vod rescue original HLS TS MPEG",
                StartLogic.nextExoVodFmt(
                        "http://h/movie/u/p/1.mkv", "Auto", 0,
                        new boolean[6], "", false) == 2
                && StartLogic.nextExoVodFmt(
                        "http://h/movie/u/p/1.mkv", "Auto", 2,
                        new boolean[]{true, false, true,
                                false, false, false},
                        "", false) == 1
                && StartLogic.nextExoVodFmt(
                        "http://h/movie/u/p/1.mkv", "Auto", 1,
                        new boolean[]{true, true, true,
                                false, false, false},
                        "", false) == 3
                // Declared/sniffed TS keeps TS before HLS.
                && StartLogic.nextExoVodFmt(
                        "http://h/movie/u/p/1.mkv", "Auto", 0,
                        new boolean[6], "ts", true) == 1
                && StartLogic.declaredOrSniffedTs(
                        "http://h/movie/u/p/1.ts", "", "",
                        "")
                && StartLogic.declaredOrSniffedTs(
                        "http://h/movie/u/p/1.mkv", ".ts",
                        "bytes", "")
                && StartLogic.declaredOrSniffedTs(
                        "http://h/movie/u/p/1.mkv", "", "",
                        "ts")
                && !StartLogic.declaredOrSniffedTs(
                        "http://h/movie/u/p/1.mkv", "", "",
                        "ts,m3u8"));
        check("builtin frozen fresh form UA, manual keep, gates",
                StartLogic.builtinFrozenStep(0, true)
                        == StartLogic.BUILTIN_FROZEN_FRESH
                && StartLogic.builtinFrozenStep(1, true)
                        == StartLogic.BUILTIN_FROZEN_FORM
                && StartLogic.builtinFrozenStep(2, true)
                        == StartLogic.BUILTIN_FROZEN_UA
                && StartLogic.builtinFrozenStep(3, true)
                        == StartLogic.BUILTIN_FROZEN_NONE
                && StartLogic.manualSwitchKeepsFormUa(
                        false, true, false)
                && StartLogic.manualSwitchKeepsFormUa(
                        false, false, true)
                && !StartLogic.manualSwitchKeepsFormUa(
                        true, true, true)
                && !StartLogic.manualSwitchKeepsFormUa(
                        false, false, false)
                && StartLogic.boostEffective(5, false)
                && !StartLogic.boostEffective(5, true)
                && !StartLogic.boostEffective(0, false)
                && StartLogic.afrSeamlessAllowed(
                        true, false, true)
                && !StartLogic.afrSeamlessAllowed(
                        true, false, false)
                && !StartLogic.afrSeamlessAllowed(
                        true, true, true)
                && StartLogic.probeSilent(true, 1000, 0)
                && !StartLogic.probeSilent(true, 0, 0)
                && !StartLogic.probeSilent(true, 1000, 100)
                && !StartLogic.probeSilent(false, 1000, 0));
        check("AFR integer multiple, never up-switch resolution",
                StartLogic.saneFps(25f) == 25f
                && StartLogic.saneFps(0f) == 0f
                && StartLogic.saneFps(90000f) == 0f
                && StartLogic.fpsFromPtsSpan(51, 180000) == 25f
                && StartLogic.fpsFromPtsSpan(61, 180000) == 30f
                && StartLogic.fpsFromPtsSpan(101, 180000) == 50f
                && StartLogic.fpsFromPtsSpan(10, 36000) == 0f
                && StartLogic.fpsFromPtsSpan(51, 100000) == 0f
                && StartLogic.snapMeasuredFps(27f) == 0f
                && StartLogic.refreshRateMatches(25f, 50f)
                && StartLogic.refreshRateMatches(30f, 60f)
                && !StartLogic.refreshRateMatches(25f, 60f)
                && !StartLogic.refreshRateMatches(23.976f, 59.94f)
                && StartLogic.refreshRateMatches(23.976f, 47.952f)
                && StartLogic.refreshRateMatches(24f, 48f)
                && !StartLogic.refreshRateMatches(24f, 60f)
                && StartLogic.slowCadenceChannel(24f, 60f)
                && StartLogic.slowCadenceChannel(25f, 60f)
                && !StartLogic.slowCadenceChannel(24f, 48f)
                && !StartLogic.slowCadenceChannel(25f, 50f)
                && !StartLogic.slowCadenceChannel(30f, 60f)
                && !StartLogic.slowCadenceChannel(0f, 60f)
                && !StartLogic.slowCadenceChannel(24f, 0f)
                && StartLogic.pickRefreshModeIndex(24f,
                        new float[]{60f, 48f, 24f},
                        new int[]{1280, 1280, 1280},
                        new int[]{720, 720, 720},
                        1280, 720) == 1
                && StartLogic.pickRefreshModeIndex(24f,
                        new float[]{60f, 50f},
                        new int[]{1280, 1280},
                        new int[]{720, 720},
                        1280, 720) == -1
                && StartLogic.refreshModeScore(25f, 50f, 1920, 1080,
                        1920, 1080) >= 0
                && StartLogic.refreshModeScore(25f, 50f, 3840, 2160,
                        1920, 1080) == -1
                && StartLogic.refreshModeScore(25f, 60f, 1920, 1080,
                        1920, 1080) == -1
                && StartLogic.refreshModeScore(25f, 50f, 1920, 1080,
                        1920, 1080)
                    < StartLogic.refreshModeScore(25f, 25f, 1920, 1080,
                        1920, 1080)
                && StartLogic.refreshModeScore(23.976f, 47.952f,
                        1920, 1080, 1920, 1080) >= 0
                && StartLogic.refreshModeScore(23.976f, 59.94f,
                        1920, 1080, 1920, 1080) == -1);
        // Ahmed 2026-12-16: 720x576 Media3 flickering, Built-in
        // smooth. AFR must never land on an interlaced mode:
        // 1080i50 and 1080p50 are indistinguishable duplicates,
        // and a down-switch can land on 576i50 outright.
        check("AFR never down-switches resolution (576i trap)",
                StartLogic.refreshModeScore(25f, 50f, 720, 576,
                        1920, 1080) == -1
                && StartLogic.refreshModeScore(25f, 50f, 1280, 720,
                        1920, 1080) == -1
                && StartLogic.pickRefreshModeIndex(25f,
                        new float[]{60f, 50f},
                        new int[]{1920, 720},
                        new int[]{1080, 576}, 1920, 1080) == -1);
        check("AFR skips ambiguous i/p twin mode, stays progressive",
                StartLogic.pickRefreshModeIndex(25f,
                        new float[]{60f, 50f, 50f},
                        new int[]{1920, 1920, 1920},
                        new int[]{1080, 1080, 1080},
                        1920, 1080) == -1
                && StartLogic.pickRefreshModeIndex(25f,
                        new float[]{50f, 60f, 50f},
                        new int[]{1920, 1920, 1920},
                        new int[]{1080, 1080, 1080},
                        1920, 1080) == -1);
        check("AFR still switches to a unique same-resolution mode",
                StartLogic.pickRefreshModeIndex(25f,
                        new float[]{60f, 50f, 25f},
                        new int[]{1920, 1920, 1920},
                        new int[]{1080, 1080, 1080},
                        1920, 1080) == 1
                && StartLogic.pickRefreshModeIndex(30f,
                        new float[]{50f, 60f},
                        new int[]{1920, 1920},
                        new int[]{1080, 1080}, 1920, 1080) == 1
                && StartLogic.pickRefreshModeIndex(0f,
                        new float[]{50f}, new int[]{1920},
                        new int[]{1080}, 1920, 1080) == -1
                && StartLogic.pickRefreshModeIndex(25f, null,
                        null, null, 1920, 1080) == -1);
        // Ahmed 2026-12-19: HDMI AUTO 1080p60, TV/box 4K,
        // UI plane 1280x720, no manual box setting. Cover
        // only when video exceeds current mode; 1080p video
        // never up-switches; no covering mode = stay (app
        // cannot invent 4K Android does not expose).
        check("display cover: 4K video on 1080p AUTO requests 4K",
                StartLogic.pickDisplayModeIndex(25f,
                        new float[]{60f, 50f, 60f, 50f},
                        new int[]{1920, 1920, 3840, 3840},
                        new int[]{1080, 1080, 2160, 2160},
                        1920, 1080, 3840, 2160, true) == 3
                && StartLogic.pickDisplayModeIndex(0f,
                        new float[]{60f, 50f, 60f},
                        new int[]{1920, 3840, 3840},
                        new int[]{1080, 2160, 2160},
                        1920, 1080, 3840, 2160, false) == 2
                && StartLogic.pickDisplayModeIndex(25f,
                        new float[]{60f, 50f},
                        new int[]{1920, 1920},
                        new int[]{1080, 1080},
                        1920, 1080, 3840, 2160, true) == -1
                && StartLogic.pickDisplayModeIndex(25f,
                        new float[]{60f, 50f, 50f},
                        new int[]{1920, 1920, 3840},
                        new int[]{1080, 1080, 2160},
                        1920, 1080, 1920, 1080, true) == 1
                && StartLogic.pickDisplayModeIndex(25f,
                        new float[]{60f, 50f, 50f},
                        new int[]{1920, 1920, 3840},
                        new int[]{1080, 1080, 2160},
                        1920, 1080, 1920, 1080, false) == -1);
        check("DISPLAY row physical, SCREEN row UI plane",
                StartLogic.displayModeLabel(1920, 1080, 60f,
                        3840, 2160).equals(
                        "DISPLAY 1920x1080@60Hz"
                        + " \u00b7 max 3840x2160")
                && StartLogic.displayModeLabel(1920, 1080, 60f,
                        1920, 1080).equals(
                        "DISPLAY 1920x1080@60Hz")
                && StartLogic.displayModeLabel(0, 0, 0f, 0, 0)
                        .equals("DISPLAY unknown"));
        check("SD field rate, operating headroom, late frames kept",
                StartLogic.sdFieldRateHint(576, 25f)
                && StartLogic.sdFieldRateHint(480, 29.97f)
                && !StartLogic.sdFieldRateHint(1080, 25f)
                && !StartLogic.sdFieldRateHint(720, 25f)
                && !StartLogic.sdFieldRateHint(576, 50f)
                && !StartLogic.sdFieldRateHint(576, -1f)
                && StartLogic.decoderOperatingRate(25f, 576, 25f)
                    == 50f
                && StartLogic.decoderOperatingRate(25f, 1080, 25f)
                    == 50f
                && StartLogic.decoderOperatingRate(29.97f, 720,
                        29.97f) == 59.94f
                && StartLogic.decoderOperatingRate(50f, 1080, 50f)
                    == 60f
                && StartLogic.decoderOperatingRate(60f, 2160, 60f)
                    == 60f
                && StartLogic.decoderOperatingRate(-1f, 1080, -1f)
                    == -1f
                && !StartLogic.dropOutputBuffer(-30_000L, false)
                && !StartLogic.dropOutputBuffer(-99_000L, false)
                && StartLogic.dropOutputBuffer(-150_000L, false)
                && !StartLogic.dropOutputBuffer(-150_000L, true)
                && StartLogic.dropOutputBuffer(-40_000L, false, true)
                && !StartLogic.dropOutputBuffer(-40_000L, false, false)
                && !StartLogic.dropOutputBuffer(-40_000L, true, true)
                && StartLogic.decoderOperatingRate(100f, 576, 25f)
                    == 100f
                && StartLogic.decoderFrameRateHint(576, 25f) == 50
                && StartLogic.decoderFrameRateHint(480, 29.97f)
                    == 60
                && StartLogic.decoderFrameRateHint(1080, 25f) == 0
                && StartLogic.decoderFrameRateHint(576, 50f) == 0);
        check("only absolute http(s) audio links launch",
                StartLogic.playableAudioUrl(
                        "https://server8.mp3quran.net/x/001.mp3")
                && !StartLogic.playableAudioUrl("001.mp3")
                && !StartLogic.playableAudioUrl("")
                && !StartLogic.playableAudioUrl(null));
        check("missing quran base yields no link, not relative",
                QuranLogic.audioUrl("", "{surah:03d}.mp3",
                        "a/b", 1, "Original").equals(""));

        System.out.println("Catalogue recovery (no such table items)");
        check("items missing + items_new present renames it back",
                StorageLogic.recoveryAction(false, -1, true, 402097)
                        == StorageLogic.RECOVER_RENAME_NEW
                && StorageLogic.recoveryAction(false, -1, true, 0)
                        == StorageLogic.RECOVER_RENAME_NEW);
        check("neither table creates empty + forced refresh",
                StorageLogic.recoveryAction(false, -1, false, -1)
                        == StorageLogic.RECOVER_CREATE_EMPTY);
        check("empty items + full items_new swaps, else drop leftover",
                StorageLogic.recoveryAction(true, 0, true, 100)
                        == StorageLogic.RECOVER_RENAME_NEW
                && StorageLogic.recoveryAction(true, 100, true, 50)
                        == StorageLogic.RECOVER_DROP_NEW
                && StorageLogic.recoveryAction(true, 100, false, -1)
                        == StorageLogic.RECOVER_NONE);

        check("quran radio timeouts patient, live IPTV stays fast",
                StartLogic.startTimeoutMs(true, 1, true) == 12000
                && StartLogic.startTimeoutMs(true, 2, true) == 8000
                && StartLogic.startTimeoutMs(false, 1, true) == 12000
                && StartLogic.startTimeoutMs(true, 1, false) == 6000
                && StartLogic.connectTimeoutMs(true, true) == 8000
                && StartLogic.readTimeoutMs(true, true) == 15000
                && StartLogic.connectTimeoutMs(true, false) == 5000);
        check("catchup timeouts between live and VOD",
                StartLogic.connectTimeoutMs(false, false, true)
                        == 5000
                && StartLogic.readTimeoutMs(false, false, true)
                        == 12000
                && StartLogic.startTimeoutMs(false, 1, false, true)
                        == 8000
                && StartLogic.startTimeoutMs(false, 2, false, true)
                        == 5000
                && StartLogic.startTimeoutMs(false, 3, false, true)
                        == 5000
                // Existing signatures delegate unchanged.
                && StartLogic.connectTimeoutMs(false) == 10000
                && StartLogic.readTimeoutMs(false) == 20000
                && StartLogic.startTimeoutMs(false, 2) == 8000
                && StartLogic.connectTimeoutMs(true, true, false)
                        == 8000);
        check("learning keys account+host, bare-host fallback",
                "a1|h.example".equals(StartLogic.serverHostKey(
                        "a1", "http://h.example:8080/live/u/p/1.ts"))
                && "a1|h.example".equals(StartLogic.serverHostKey(
                        "a1", "https://u:p@H.Example/x.m3u8"))
                && StartLogic.serverHostKey("a1", "junk").isEmpty()
                && "h.example".equals(
                        StartLogic.bareHost("h.example:8080"))
                && "h.example".equals(
                        StartLogic.bareHost("H.Example"))
                && "[::1]".equals(StartLogic.bareHost("[::1]:8080"))
                && StartLogic.bareHost(null).isEmpty());

        System.out.println("Storage slimming (206 MB catalogue)");
        String tmdb = "https://image.tmdb.org/t/p/w500/abc123.jpg";
        String tmdb780 = "https://image.tmdb.org/t/p/w780/abc123.jpg";
        String https = "https://logo.example.com/ch/1.png";
        String http = "http://host:8080/live/u/p/123.ts";
        check("url prefixes compact + roundtrip exactly",
                StorageLogic.compactUrl(tmdb).length() == tmdb.length() - 35
                && StorageLogic.expandUrl(StorageLogic.compactUrl(tmdb)).equals(tmdb)
                && StorageLogic.expandUrl(StorageLogic.compactUrl(tmdb780)).equals(tmdb780)
                && StorageLogic.expandUrl(StorageLogic.compactUrl(https)).equals(https)
                && StorageLogic.expandUrl(StorageLogic.compactUrl(http)).equals(http));
        check("non-prefix + empty + null urls unchanged",
                StorageLogic.compactUrl("ftp://x/y").equals("ftp://x/y")
                && StorageLogic.expandUrl("ftp://x/y").equals("ftp://x/y")
                && StorageLogic.compactUrl("").equals("")
                && StorageLogic.compactUrl(null).equals("")
                && StorageLogic.expandUrl(null).equals(""));
        check("huge inline data poster dropped, small kept",
                StorageLogic.compactUrl("data:image/png;base64,"
                        + "A".repeat(2000)).equals("")
                && StorageLogic.compactUrl("data:image/png;base64,AAAA")
                        .startsWith("data:"));
        check("poster cap 8 MB trim 6 MB, sizes human",
                StorageLogic.POSTER_CAP_BYTES == 8L * 1024 * 1024
                && StorageLogic.POSTER_TRIM_TO_BYTES == 6L * 1024 * 1024
                && StorageLogic.POSTER_TRIM_TO_BYTES < StorageLogic.POSTER_CAP_BYTES
                && StorageLogic.formatBytes(206L * 1024 * 1024).equals("206 MB")
                && StorageLogic.formatBytes(-1).equals("?"));
        check("reclaim chunk until freelist small",
                StorageLogic.reclaimChunkPages(0) == 0
                && StorageLogic.reclaimChunkPages(256) == 0
                && StorageLogic.reclaimChunkPages(257) == 1
                && StorageLogic.reclaimChunkPages(512) == 256
                && StorageLogic.reclaimChunkPages(100000) == 1024);

        System.out.println("Storage v2 (target total <=56 MB)");
        check("sparse norm only Arabic/apostrophe",
                StorageLogic.sparseNorm("Dark Knight", "dark knight").equals("")
                && StorageLogic.sparseNorm("Ocean's Eleven", "oceans eleven")
                        .equals("oceans eleven")
                && StorageLogic.sparseNorm("\u0627\u0644\u0645\u0646\u0634\u0627\u0648\u064a", "x").equals("x")
                && !StorageLogic.needsNorm(null));
        check("ext codes + rating tenths roundtrip",
                StorageLogic.expandExt(StorageLogic.compactExt("MKV")).equals("mkv")
                && StorageLogic.expandExt(StorageLogic.compactExt("mp4")).equals("mp4")
                && StorageLogic.expandExt("xyz").equals("xyz")
                && StorageLogic.compactExt(null).equals("")
                && StorageLogic.ratingTenths(6.5) == 65
                && StorageLogic.ratingFromTenths(65) == 6.5
                && StorageLogic.ratingFromTenths(6.5) == 6.5
                && StorageLogic.ratingFromTenths(0) == 0);
        check("tmdb jpg stripped + roundtrip, png kept",
                StorageLogic.compactUrl(tmdb).length() == tmdb.length() - 35
                && StorageLogic.expandUrl(StorageLogic.compactUrl(tmdb)).equals(tmdb)
                && StorageLogic.expandUrl(StorageLogic.compactUrl(
                        "https://image.tmdb.org/t/p/w500/logo.png"))
                        .equals("https://image.tmdb.org/t/p/w500/logo.png"));

        System.out.println("Perf formatters + accent/confirm UX");
        check("rating/clock/grouped formatters exact",
                ScrollLogic.formatRating(6.04).equals("6.0")
                && ScrollLogic.formatRating(7.25).equals("7.3")
                && ScrollLogic.formatRating(10).equals("10.0")
                && ScrollLogic.formatClockMs(0).equals("0:00")
                && ScrollLogic.formatClockMs(65_000).equals("1:05")
                && ScrollLogic.formatClockMs(3_725_000).equals("1:02:05")
                && ScrollLogic.formatClockMs(-5).equals("0:00")
                && ScrollLogic.formatGrouped(402097).equals("402,097")
                && ScrollLogic.formatGrouped(999).equals("999")
                && ScrollLogic.formatGrouped(1000).equals("1,000")
                && ScrollLogic.formatGrouped(12345678).equals("12,345,678")
                && ScrollLogic.formatGrouped(-1234).equals("-1,234"));

        System.out.println("Hang watchdog + error log");
        check("capture only at/after hang threshold",
                !HangLogic.shouldCapture(2999, 100000, 0)
                && HangLogic.shouldCapture(8000, 100000, 0)
                && HangLogic.shouldCapture(80000, 100000, 0));
        check("capture cooldown stops wedge spam, then re-arms",
                !HangLogic.shouldCapture(9000, 100000, 90000)
                && HangLogic.shouldCapture(9000, 150000, 90000));
        check("error log auto-shows once per incident/process",
                HangLogic.autoShowErrorLog("hang:H-1", "", false)
                && !HangLogic.autoShowErrorLog("hang:H-1", "hang:H-1", false)
                && HangLogic.autoShowErrorLog("hang:H-2", "hang:H-1", false)
                && !HangLogic.autoShowErrorLog("hang:H-2", "hang:H-1", true)
                && !HangLogic.autoShowErrorLog("", "", false)
                && !HangLogic.autoShowErrorLog(null, "", false));
        check("same crash signature across launches, different differs",
                HangLogic.crashSignature("time: x\njava.lang.NoSuchMethodError\n  at a.B.c(B.java:1)\n")
                        .equals(HangLogic.crashSignature(
                                "time: y\njava.lang.NoSuchMethodError\n  at a.B.c(B.java:1)\n"))
                && !HangLogic.crashSignature(
                        "java.lang.NoSuchMethodError\n  at a.B.c(B.java:1)\n")
                        .equals(HangLogic.crashSignature(
                                "java.lang.NoSuchMethodError\n  at a.B.d(B.java:2)\n"))
                && HangLogic.crashSignature("").equals(""));
        check("player-start Error is fatal, Exception is not",
                StartLogic.fatalStartError(new UnsatisfiedLinkError())
                && StartLogic.fatalStartError(new NoSuchMethodError())
                && !StartLogic.fatalStartError(new Exception())
                && !StartLogic.fatalStartError(null)
                && StartLogic.startErrorLabel(
                        new UnsatisfiedLinkError("secret"))
                        .equals("UnsatisfiedLinkError")
                && StartLogic.startErrorLabel(
                        new UnsatisfiedLinkError(
                                "dlopen failed: library "
                                + "\"libijkffmpeg.so\" not found"))
                        .contains("libijkffmpeg.so")
                && StartLogic.startErrorLabel(
                        new UnsatisfiedLinkError(
                                "cannot locate symbol \"x\" "
                                + "referenced by \"/data/app/"
                                + "com.egymayor.muse/lib/arm64/"
                                + "libijkplayer.so\""))
                        .equals("UnsatisfiedLinkError: cannot "
                                + "locate symbol \"x\" referenced "
                                + "by \"libijkplayer.so\"")
                && !StartLogic.startErrorLabel(
                        new UnsatisfiedLinkError(
                                "dlopen http://h/u/p.so"))
                        .contains("http")
                && StartLogic.IJK_LIBS.length == 3
                && StartLogic.IJK_LIBS[0].equals("ijkffmpeg")
                && StartLogic.IJK_LIBS[1].equals("ijksdl")
                && StartLogic.IJK_LIBS[2].equals("ijkplayer")
                && StartLogic.packagedAbi("arm64-v8a")
                && StartLogic.packagedAbi("armeabi-v7a")
                && !StartLogic.packagedAbi("x86_64")
                && !StartLogic.packagedAbi(null));
        check("alt native destroy waits off-main, capped",
                HangLogic.altReleaseBlocksStart(true, 0)
                && HangLogic.altReleaseBlocksStart(true, 8000)
                && HangLogic.altReleaseBlocksStart(true, 29999)
                && !HangLogic.altReleaseBlocksStart(true, 30000)
                && !HangLogic.altReleaseBlocksStart(false, 0)
                && HangLogic.ALT_RELEASE_WAIT_CAP_MS == 30000);
        check("idle main / frozen watchdog are not hangs",
                HangLogic.isIdleMain("nativePollOnce")
                && !HangLogic.isIdleMain("applyFilter")
                && !HangLogic.isIdleMain(null)
                && HangLogic.watchdogWasFrozen(52300)
                && !HangLogic.watchdogWasFrozen(1000)
                && !HangLogic.watchdogWasFrozen(5000));
        check("sanitize strips urls and secrets whole",
                HangLogic.sanitize("open http://h:8080/live/u/p/1.ts ok")
                        .equals("open [url] ok")
                && !HangLogic.sanitize("password=secret user=bob")
                        .contains("secret")
                && !HangLogic.sanitize("password=secret user=bob")
                        .contains("bob")
                && HangLogic.sanitize(null).equals(""));
        check("sanitize strips bare host/IP/resolve-host, keeps frames",
                !HangLogic.sanitize("Unable to resolve host "
                        + "\"xyz.example.com\": No address")
                        .contains("example")
                && !HangLogic.sanitize("connect xyz.example.com:8080 failed")
                        .contains("example")
                && !HangLogic.sanitize("open xyz.example.xyz/live/u/p/1.ts")
                        .contains("xyz")
                && !HangLogic.sanitize("open myserver/live/u/p/1.ts")
                        .contains("myserver")
                && !HangLogic.sanitize("host 1.2.3.4:8080 down")
                        .contains("1.2.3.4")
                && !HangLogic.sanitize("server=xyz.example.com")
                        .contains("example")
                && HangLogic.sanitize("at com.egymayor.muse.MainActivity"
                        + ".onCreate(MainActivity.java:123) v0.9.107 "
                        + "java.net.UnknownHostException")
                        .contains("com.egymayor.muse.MainActivity")
                && HangLogic.sanitize("at com.egymayor.muse.MainActivity"
                        + ".onCreate(MainActivity.java:123) v0.9.107 "
                        + "java.net.UnknownHostException")
                        .contains("java.net.UnknownHostException"));
        check("auto-show key is version-scoped",
                HangLogic.autoShowKey("hang:H-1", 127)
                        .equals("hang:H-1@127")
                && !HangLogic.autoShowKey("hang:H-1", 128)
                        .equals(HangLogic.autoShowKey("hang:H-1", 127))
                && HangLogic.autoShowKey("", 127).equals("")
                && HangLogic.autoShowKey(null, 127).equals(""));
        check("crumb single line capped",
                HangLogic.crumb("a\nb").equals("a b")
                && HangLogic.crumb("x".repeat(500)).length()
                        == HangLogic.MAX_CRUMB_CHARS);
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            if (i > 0) many.append('\n');
            many.append("line").append(i);
        }
        check("crumbs trimmed to newest ring",
                HangLogic.trimCrumbs(many.toString())
                        .split("\n").length == HangLogic.MAX_CRUMBS
                && HangLogic.trimCrumbs(many.toString())
                        .endsWith("line199"));
        check("report capped, filename safe, hang seconds",
                HangLogic.capReport("x".repeat(200000)).length()
                        < 200000
                && HangLogic.reportFileName("2026-12-12 21:30:05")
                        .equals("EgyMayorStreamMuse-error-log"
                                + "-2026-12-12-21-30-05.txt")
                && HangLogic.formatHang(4200).equals("4.2s")
                && HangLogic.formatHang(0).equals("0.0s"));

        String errLog = HangLogic.errorEntry("2026-12-17 00:41:00",
                        "Playback error",
                        "Movie\ncause: http://h/movie/u/p/1.mkv dead")
                + HangLogic.errorEntry("2026-12-17 00:42:00",
                        "Seek failed", "target 10:00");
        StringBuilder bigLog = new StringBuilder();
        for (int i = 0; i < 80; i++)
            bigLog.append(HangLogic.errorEntry("t" + i, "Error",
                    "x".repeat(3000)));
        check("error log full cause, sanitized, newest first, trimmed",
                errLog.contains("[2026-12-17 00:41:00] Playback error")
                && errLog.contains("cause: [url] dead")
                && !errLog.contains("/movie/u/p/")
                && HangLogic.newestErrorsFirst(errLog)
                        .startsWith("[2026-12-17 00:42:00] Seek failed")
                && HangLogic.trimErrorLog(bigLog.toString()).length()
                        <= HangLogic.MAX_ERROR_LOG_CHARS
                && HangLogic.trimErrorLog(bigLog.toString())
                        .contains("[t79] Error")
                && HangLogic.newestErrorsFirst("").equals(""));

        System.out.println("QR summary (photo screen)");
        boolean[][] qr1 = Qr.encode("HELLO WORLD");
        boolean[][] qrBig = Qr.encode("x".repeat(200));
        check("qr sizes by version, too long refused",
                qr1 != null && qr1.length == 21
                && qrBig != null && qrBig.length == 57
                && Qr.encode("x".repeat(300)) == null
                && Qr.encode(null) == null);
        check("qr finder + timing + dark module",
                qr1[0][0] && qr1[0][6] && !qr1[0][7] && qr1[3][3]
                && qr1[6][8] && !qr1[6][9]
                && qr1[qr1.length - 8][8]);
        boolean[][] qr1b = Qr.encode("HELLO WORLD");
        boolean same = qr1b != null && qr1b.length == qr1.length;
        if (same) for (int y = 0; y < qr1.length && same; y++)
            same = Arrays.equals(qr1[y], qr1b[y]);
        check("qr deterministic", same);
        check("qr data codewords v1/v10 M",
                Qr.numDataCodewords(1) == 16
                && Qr.numDataCodewords(10) == 216);

        System.out.println("CacheLogic (caching/memory v0.9.39)");
        check("ttl live 6h vod/series 24h m3u 6h",
                CacheLogic.ttlForKind(0) == 6 * CacheLogic.HOUR
                && CacheLogic.ttlForKind(1) == 24 * CacheLogic.HOUR
                && CacheLogic.ttlForKind(2) == 24 * CacheLogic.HOUR
                && CacheLogic.ttlForStage(true, 1) == 6 * CacheLogic.HOUR);
        check("poster mem low-ram smaller",
                CacheLogic.posterMemBytes(512L*1024*1024, false) == 24*1024*1024
                && CacheLogic.posterMemBytes(512L*1024*1024, true) == 12*1024*1024
                && CacheLogic.posterMemBytes(32L*1024*1024, true) == 4*1024*1024);
        check("poster disk cap fixed 8 MB trim 6 MB any free space",
                CacheLogic.posterDiskCap(0) == 8L*1024*1024
                && CacheLogic.posterDiskCap(100L*1024*1024) == 8L*1024*1024
                && CacheLogic.posterDiskCap(1024L*1024*1024) == 8L*1024*1024
                && CacheLogic.posterDiskCap(8L*1024*1024*1024) == 8L*1024*1024
                && CacheLogic.posterDiskTrimTo(8L*1024*1024) == 6L*1024*1024);
        check("trim actions + db low-ram",
                CacheLogic.trimAction(5) == CacheLogic.TRIM_NONE
                && CacheLogic.trimAction(10) == CacheLogic.TRIM_HALF
                && CacheLogic.trimAction(15) == CacheLogic.TRIM_ALL
                && CacheLogic.trimAction(20) == CacheLogic.TRIM_HALF
                && CacheLogic.trimAction(40) == CacheLogic.TRIM_ALL
                && CacheLogic.trimAction(80) == CacheLogic.TRIM_ALL
                && CacheLogic.dbCacheKb(true) == -4000
                && CacheLogic.dbMmapBytes(true) < CacheLogic.dbMmapBytes(false)
                && CacheLogic.posterPrefetchMax(true) < CacheLogic.posterPrefetchMax(false));
        check("clean poster url fast path exact",
                CacheLogic.cleanPosterUrl("http://h/p.jpg")
                && CacheLogic.cleanPosterUrl(
                        "https://image.tmdb.org/t/p/w500/a%20b.jpg?x=1&y=2")
                && !CacheLogic.cleanPosterUrl(null)
                && !CacheLogic.cleanPosterUrl("http://h/a b.jpg")
                && !CacheLogic.cleanPosterUrl(" http://h/p.jpg")
                && !CacheLogic.cleanPosterUrl("http:\\/\\/h/p.jpg")
                && !CacheLogic.cleanPosterUrl("//h/p.jpg")
                && !CacheLogic.cleanPosterUrl("data:image/png;base64,AA")
                && !CacheLogic.cleanPosterUrl(
                        "https://image.tmdb.org/t/p/original/a.jpg")
                && !CacheLogic.cleanPosterUrl("http://h/100%.jpg")
                && !CacheLogic.cleanPosterUrl("http://h/%zz.jpg")
                && !CacheLogic.cleanPosterUrl("http://h/\u0633.jpg"));

        System.out.println("NameLogic (U, U2, U3...)");
        check("first U, then U2, U3, gap filled, case/space",
                "U".equals(NameLogic.unique("U", Arrays.asList("H")))
                && "U2".equals(NameLogic.unique("U", Arrays.asList("U")))
                && "U3".equals(NameLogic.unique("U", Arrays.asList("U", "U2")))
                && "U2".equals(NameLogic.unique("U", Arrays.asList(" u ", "U3")))
                && "MH2".equals(NameLogic.unique("MH", Arrays.asList("MH"))));
        check("variants U/U2/U10 yes, U home no",
                NameLogic.isVariant("U", "U") && NameLogic.isVariant("u2", "U")
                && NameLogic.isVariant("U10", "U")
                && !NameLogic.isVariant("U home", "U")
                && !NameLogic.isVariant("MH2", "M"));
        check("same stem keeps name on re-add",
                NameLogic.sameStem("U2", "U") && NameLogic.sameStem("MH3", "MH2")
                && !NameLogic.sameStem("U2", "H")
                && !NameLogic.sameStem("My 2", "My"));

        check("season from SxxExx / Season N / NxNN, else 0",
                NameLogic.seasonOf("DOCTOR.S1.E03") == 1
                && NameLogic.seasonOf("Show S02 E10") == 2
                && NameLogic.seasonOf("Show Season 3 Episode 1") == 3
                && NameLogic.seasonOf("Show 2x05") == 2
                && NameLogic.seasonOf("Episode 5") == 0
                && NameLogic.seasonOf(null) == 0);
        check("panel season cat wins, title fallback, label",
                NameLogic.seasonOf("Episode 5", "Season 2") == 2
                && NameLogic.seasonOf("DOCTOR.S1.E03", "Drama") == 1
                && NameLogic.seasonOf("Episode 5", "Drama") == 0
                && "Season 2".equals(
                        NameLogic.seasonLabel("Episode 5", "Season 2"))
                && "".equals(NameLogic.seasonLabel("Episode 5", "")));

        System.out.println("Watch progress");
        check("S/E label from title/cat/Arabic, never guessed",
                "S2 E2".equals(NameLogic.seLabel(
                        "Show S02E02", ""))
                && "S2 E2".equals(NameLogic.seLabel(
                        "Episode 2", "Season 2"))
                && "S2 E5".equals(NameLogic.seLabel(
                        "Show 2x05", ""))
                && "E2".equals(NameLogic.seLabel(
                        "\u0627\u0644\u062d\u0644\u0642\u0629 \u0662", ""))
                && "".equals(NameLogic.seLabel("Show", "Drama"))
                && NameLogic.episodeOf("September 5") == 0);
        check("bar fill unknown track-only, started visible",
                ScrollLogic.progressFillPct(-1) == -1
                && ScrollLogic.progressFillPct(0) == 2
                && ScrollLogic.progressFillPct(25) == 25
                && ScrollLogic.progressFillPct(140) == 100);
        check("progress pct known/unknown/clamped",
                ScrollLogic.progressPct(900_000, 3_600_000) == 25
                && ScrollLogic.progressPct(0, 3_600_000) == -1
                && ScrollLogic.progressPct(900_000, 0) == -1
                && ScrollLogic.progressPct(7_200_000, 3_600_000) == 100);
        // Normalize: 20 dB peak gap across items (0 vs -20)
        // narrows to about 8, quiet lifted, limiter caps hot.
        check("normalize is plain +6dB gain, merged boost, all Android",
                StartLogic.normalizeGainMb(true, 0) == 600
                && StartLogic.normalizeGainMb(true, 300) == 900
                && StartLogic.normalizeGainMb(false, 300) == 300
                && StartLogic.normalizeGainMb(false, 0) == 0
                && StartLogic.normalizeSupported(21)
                && !StartLogic.normalizeSupported(18));
        // No sound at start: restore system volume only
        // when our mute left it 0 in a previous process;
        // never unmute this session's mute on zap, never
        // touch a user-set 0 (no saved value).
        check("pre-mute restore only previous-process debt",
                StartLogic.restorePreMute(10, 0, -1)
                && !StartLogic.restorePreMute(10, 0, 10)
                && !StartLogic.restorePreMute(0, 0, -1)
                && !StartLogic.restorePreMute(10, 5, -1));

        System.out.println("v0.9.117 fault fixes");
        check("brief pause inside cushion resumes, long jumps",
                StartLogic.liveEdgeAction(true, false, 1000, 0,
                        false, false, 15000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveEdgeAction(true, false, 10000, 0,
                        false, false, 100000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveEdgeAction(true, false, 20000, 0,
                        false, false, 15000)
                        == StartLogic.EDGE_RESTART
                && StartLogic.liveEdgeAction(true, false, 0, 0,
                        false, true, 100000)
                        == StartLogic.EDGE_RESTART
                && StartLogic.liveEdgeAction(true, false, 1000,
                        120000, true, false, 100000)
                        == StartLogic.EDGE_SEEK
                && StartLogic.liveDriftAction(true, false,
                        32600, 0, true, true, 1200, 30000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        32600, 0, true, true, 15000, 30000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        61000, 0, true, true, 1200, 30000)
                        == StartLogic.EDGE_NONE);
        // Scene repeats (Ahmed): drift edge seek with
        // ahead 21s discarded the bank, rebuffered and
        // repeated. Cushion-deep disables the drift
        // return (preview restart and fullscreen seek
        // share this gate) until drift passes 60s, and
        // an HLS seek needs a real forward gain: behind
        // barely over the cushion target would land at
        // or behind the playing scene.
        check("drift seek removed no scene repeat",
                StartLogic.liveDriftAction(true, false,
                        20000, 24000, true, true, 21000, 15000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        20000, 0, false, true, 21000, 15000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        59000, 70000, true, true, 21000, 15000)
                        == StartLogic.EDGE_NONE
                // Past 60s still no drift seek/restart.
                && StartLogic.liveDriftAction(true, false,
                        61000, 70000, true, true, 21000, 15000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        61000, 0, false, true, 21000, 15000)
                        == StartLogic.EDGE_NONE
                // Forward-safe: gain 3s / negative = repeat.
                && StartLogic.liveDriftAction(true, false,
                        20000, 18000, true, true, 15000, 15000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        20000, 10000, true, true, 12000, 30000)
                        == StartLogic.EDGE_NONE
                && StartLogic.liveDriftAction(true, false,
                        61000, 18000, true, true, 15000, 15000)
                        == StartLogic.EDGE_NONE
                // Real forward gain, bank not deep: still none.
                && StartLogic.liveDriftAction(true, false,
                        20000, 30000, true, true, 15000, 15000)
                        == StartLogic.EDGE_NONE
                // Just under deep line: still none.
                && StartLogic.liveDriftAction(true, false,
                        20000, 40000, true, true, 19999, 15000)
                        == StartLogic.EDGE_NONE);
        check("buffer manual exact, auto banks, snap down",
                StartLogic.adaptiveDurationsMs(30000, false,
                        false, true)[1] == 30000
                && StartLogic.adaptiveDurationsMs(40000, false,
                        false, true)[1] == 40000
                && StartLogic.adaptiveDurationsMs(50000, false,
                        false, true)[1] == 50000
                && StartLogic.adaptiveDurationsMs(30000, false,
                        false, false)[1] == 60000
                && StartLogic.adaptiveDurationsMs(8000, false,
                        true, true)[1] == 8000
                && StartLogic.adaptiveDurationsMs(8000, false,
                        true, false)[1] == 30000
                && StartLogic.targetBufferBytesFor(40000,
                        8000000, false, false, true)
                        > StartLogic.targetBufferBytesFor(30000,
                                8000000, false, false, true)
                && StartLogic.bufferSettingMs("45000") == 40000
                && StartLogic.bufferIndex("45000")
                        == StartLogic.bufferIndex("40000")
                && StartLogic.bufferSettingMs("1000") == 6000);
        check("manifest-only panel: declared first, TS escape",
                StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 0, "mpd")
                        .equals("http://h/live/u/p/1.mpd")
                && StartLogic.nextNonManifestFmt(
                        "http://h/live/u/p/1.m3u8", "Auto", 0,
                        new boolean[StartLogic.FORM_COUNT],
                        true, "mpd") == 1
                && StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 1, "mpd")
                        .equals("http://h/live/u/p/1.ts")
                && StartLogic.liveVariant("http://h/live/u/p/1.m3u8",
                        "Auto", 0, "ism")
                        .equals("http://h/live/u/p/1.ism")
                && StartLogic.nextNonManifestFmt(
                        "http://h/live/u/p/1.m3u8", "Auto", 0,
                        new boolean[StartLogic.FORM_COUNT],
                        true, "ism") == 1
                && StartLogic.fmtForExt("Auto", ".ism", true, "")
                        == 4
                && StartLogic.liveVariant("http://h/chan.ism",
                        "Auto", 0).equals("http://h/chan.ism"));
        check("direct format actual, external mime, builtin dash",
                StartLogic.actualFormExt("http://h/chan.mpd",
                        "Auto", 0, true, "").equals(".mpd")
                && StartLogic.directUnrewritten(
                        "http://h/chan.mp4", "Auto", 0, true, "")
                && !StartLogic.directUnrewritten(
                        "http://h/live/u/p/1.m3u8", "Auto", 0,
                        true, "ts,m3u8")
                && StartLogic.externalMimeForUrl(
                        "http://h/a.mpd", false)
                        .equals("application/dash+xml")
                && StartLogic.externalMimeForUrl(
                        "http://h/a.mp3", false)
                        .equals("audio/mpeg")
                && StartLogic.externalMimeForUrl(
                        "http://h/a", true).equals("audio/*")
                && StartLogic.builtInDirectManifest(
                        "http://h/chan.mpd", "http://h/chan.mpd")
                && !StartLogic.builtInDirectManifest(
                        "http://h/live/u/p/1.mpd",
                        "http://h/live/u/p/1.ts")
                && StartLogic.pinnedDirectExt(
                        "http://h/chan.mpd", "ts,m3u8")
                        .equals(".mpd")
                && StartLogic.pinnedDirectExt(
                        "http://h/live/u/p/1.m3u8", "ts,m3u8")
                        .isEmpty()
                && StartLogic.initialFmtSource("Auto",
                        "http://h/chan.mpd", true, "ts,m3u8",
                        0, ".ts").equals("address")
                && StartLogic.fmtForLiveUrl("http://h/chan.mpd",
                        "Auto", "http://h/chan.mpd", 0, "") == 3
                && StartLogic.mimeTypeForExt(".ism")
                        .equals("application/vnd.ms-sstr+xml")
                && StartLogic.externalMimeForUrl("http://h/a",
                        false, ".mpd")
                        .equals("application/dash+xml"));

        check("player star: episode favourites series parent",
                StartLogic.favouriteKey(3, "a:3:9", "a:2:7")
                        .equals("a:2:7")
                && StartLogic.favouriteKey(3, "a:3:9", "")
                        .equals("a:3:9")
                && StartLogic.favouriteKey(0, "a:0:1", "a:2:7")
                        .equals("a:0:1")
                && StartLogic.favouriteKey(1, "a:1:2", "")
                        .equals("a:1:2")
                && StartLogic.favouriteKey(2, "a:2:7", "")
                        .equals("a:2:7")
                && StartLogic.favouriteStar(true).equals("\u2605")
                && StartLogic.favouriteStar(false).equals("\u2606"));

        long now = java.time.LocalDate.of(2026, 12, 20)
                .atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        check("expired label: panel status wins over future date",
                StartLogic.accountStatusLabel("Expired", "2027-06-01", now)
                        .equals("\u26a0 Expired")
                && StartLogic.accountStatusLabel("expired", "", now)
                        .equals("\u26a0 Expired")
                && StartLogic.accountStatusLabel("Banned", "", now)
                        .equals("\u26a0 Banned")
                && StartLogic.accountStatusLabel("Active", "2026-12-19", now)
                        .equals("\u26a0 Expired")
                && StartLogic.accountStatusLabel("Active", "2027-06-01", now)
                        .isEmpty()
                && StartLogic.accountStatusLabel("Active", "", now)
                        .isEmpty()
                && StartLogic.accountStatusLabel("", "", now)
                        .isEmpty()
                && StartLogic.accountStatusLabel("", "2026-12-20", now)
                        .equals("\u26a0 Expires today")
                && StartLogic.accountExpired("Expired", "2027-06-01"));

        check("connected URL row marked, pick only Selected",
                StartLogic.sameServerUrl(
                        "http://Host.Example.com:80/",
                        "host.example.com")
                && StartLogic.sameServerUrl(
                        "https://host.example.com",
                        "https://host.example.com:443/path")
                && !StartLogic.sameServerUrl(
                        "http://host.example.com:8080",
                        "http://host.example.com")
                && !StartLogic.sameServerUrl(
                        "http://a.example.com",
                        "http://b.example.com")
                && !StartLogic.sameServerUrl(null,
                        "http://a.example.com")
                && StartLogic.urlRowPrefix(true, false)
                        .equals("\u25cf ")
                && StartLogic.urlRowSuffix(true, true)
                        .contains("Connected")
                && StartLogic.urlRowPrefix(false, true)
                        .equals("\u2713 ")
                && StartLogic.urlRowSuffix(false, true)
                        .contains("Selected")
                && StartLogic.urlRowSuffix(false, false)
                        .isEmpty());

        // Ahmed photo 2026-12-26: beIN named 4K is not 4K.
        // Pill = measured size only; name never tags.
        check("row tag pill measured quality only, name never",
                ScrollLogic.realQualityTag(3840, 2160).equals("4K")
                && ScrollLogic.realQualityTag(1920, 1080)
                        .equals("FHD")
                && ScrollLogic.realQualityTag(1920, 1088)
                        .equals("FHD")
                && ScrollLogic.realQualityTag(1920, 800)
                        .equals("FHD")
                && ScrollLogic.realQualityTag(3840, 1600)
                        .equals("4K")
                && ScrollLogic.realQualityTag(1280, 720)
                        .equals("HD")
                && ScrollLogic.realQualityTag(720, 576)
                        .equals("SD")
                && ScrollLogic.realQualityTag(7680, 4320)
                        .equals("8K")
                && ScrollLogic.realQualityTag(0, 0).isEmpty()
                && ScrollLogic.realQualityTag(1920, 0).isEmpty()
                && ScrollLogic.rowTag("FHD", "").equals("FHD")
                && ScrollLogic.rowTag("4K", "Media3 only")
                        .equals("Media3 only")
                && ScrollLogic.rowTag("beIN Sport 1 4k", "")
                        .isEmpty()
                && ScrollLogic.rowTag("HEVC", "").isEmpty()
                && ScrollLogic.rowTag("", "").isEmpty()
                && ScrollLogic.rowTag(null, null).isEmpty());
        check("preview chip player format buffer",
                ScrollLogic.previewChip("Built-in", "ts", -1)
                        .equals("Built-in \u00b7 TS \u00b7 buffer auto")
                && ScrollLogic.previewChip("Media3", "HLS", 8200)
                        .equals("Media3 \u00b7 HLS \u00b7 buffer 8s")
                && ScrollLogic.previewChip("", "", 0)
                        .equals("Preview \u00b7 buffer 0s"));

        System.out.println("Models + ScrollLogic gaps (all-app unit test)");
        Item it = new Item();
        it.acctId = "a1"; it.kind = 1; it.id = "42";
        String k1 = it.key();
        it.id = "43";
        String k2 = it.key();
        it.acctId = ""; it.kind = 0; it.id = "7";
        check("item key cache invalidates on identity change",
                k1.equals("a1:1:42") && k2.equals("a1:1:43")
                && it.key().equals("0:7")
                && it.key() == it.key());
        Account ac = new Account();
        ac.server = " host.example:8080/// ";
        boolean baseOk = ac.base().equals("http://host.example:8080");
        ac.server = "https://host.example/";
        baseOk &= ac.base().equals("https://host.example");
        ac.server = "http://host.example";
        baseOk &= ac.base().equals("http://host.example");
        check("account base scheme + trailing slashes", baseOk);
        ac.m3u = null;
        boolean m3uOk = !ac.isM3u();
        ac.m3u = "";
        m3uOk &= !ac.isM3u();
        ac.m3u = "http://host.example/list.m3u";
        m3uOk &= ac.isM3u();
        check("account isM3u null/empty/set", m3uOk);
        check("episode stem SxxExx / NxNN / Episode / Part / Arabic",
                ScrollLogic.episodeStem("Show Name S01E02 Title")
                        .equals("show name")
                && ScrollLogic.episodeStem("Show.Name.1x02")
                        .equals("show name")
                && ScrollLogic.episodeStem("Show Name Episode 5")
                        .equals("show name")
                && ScrollLogic.episodeStem("Show-Name_Part 2")
                        .equals("show name")
                && ScrollLogic.episodeStem("\u0645\u0633\u0644\u0633\u0644 S01E03")
                        .equals("\u0645\u0633\u0644\u0633\u0644")
                && ScrollLogic.episodeStem(null).isEmpty()
                && ScrollLogic.episodeStem("  ").isEmpty());
        check("preview remaining width arithmetic",
                ScrollLogic.previewRemainingDp(1280) == 942
                && ScrollLogic.previewRemainingDp(338) == 0
                && ScrollLogic.previewRemainingDp(0) == -338);
        check("type scale constants ordered, quran lines fit row",
                ScrollLogic.catCountSp() < ScrollLogic.catNameSp()
                && ScrollLogic.catNameSp() < ScrollLogic.statusSp()
                && ScrollLogic.statusSp() < ScrollLogic.countSp()
                && ScrollLogic.quranTitleDp() > ScrollLogic.quranSubDp()
                && ScrollLogic.quranTitleDp()
                        + ScrollLogic.quranSubDp()
                        <= ScrollLogic.quranRowDp(false));

        // Audit 2026-12-30: redirect/credential gate. Catalogue
        // URLs carry credentials: cross-host hop refused, same
        // host http->https allowed, downgrade never, stream
        // (non-credential) cross-host token redirect allowed.
        check("redirect gate credential vs stream",
                !UpdateLogic.redirectAllowed(
                        "http://panel.example/player_api.php?username=u&password=p",
                        "http://other.example/player_api.php", true)
                && UpdateLogic.redirectAllowed(
                        "http://panel.example/player_api.php",
                        "https://panel.example/player_api.php", true)
                && !UpdateLogic.redirectAllowed(
                        "https://panel.example/x",
                        "http://panel.example/x", true)
                && UpdateLogic.redirectAllowed(
                        "http://panel.example/live/1.ts",
                        "http://token.example:2095/1.ts?t=x", false)
                && !UpdateLogic.redirectAllowed(
                        "http://panel.example/x",
                        "ftp://panel.example/x", false)
                && UpdateLogic.redirectAllowed(
                        "http://panel.example./x",
                        "http://panel.example/y", true));
        check("url carries credentials detection",
                UpdateLogic.urlCarriesCredentials(
                        "http://h/player_api.php?username=u&password=p")
                && UpdateLogic.urlCarriesCredentials("http://u:p@h/x")
                && !UpdateLogic.urlCarriesCredentials(
                        "http://h/live/1.ts?token=abc"));
        check("path segment encoding, space is %20 not +",
                UpdateLogic.encPathSegment("a b+c/d")
                        .equals("a%20b%2Bc%2Fd")
                && UpdateLogic.encPathSegment("clean-1_2.ts")
                        .equals("clean-1_2.ts"));
        check("percent decode UTF-8 Arabic, plus/stray literal",
                UpdateLogic.percentDecodeUtf8("%D8%A7")
                        .equals("\u0627")
                && UpdateLogic.percentDecodeUtf8("a+b%zz")
                        .equals("a+b%zz"));
        check("scheme check case-insensitive",
                UpdateLogic.hasHttpScheme("HTTP://h/x.jpg")
                && UpdateLogic.hasAbsoluteScheme("DATA:image/png;base64,AA")
                && !UpdateLogic.hasHttpScheme("ftp://h/x"));
        check("mask url reveals nothing usable",
                UpdateLogic.maskUrl("http://un420040.cfd:2095/live/u/p/1.ts")
                        .equals("un4****.cfd:2095")
                && UpdateLogic.maskUrl("http://192.168.1.5:8080/x")
                        .equals("****:8080")
                && UpdateLogic.maskUrl("https://localhost/x")
                        .equals("****")
                && UpdateLogic.maskUrl("HTTP://user:pass@panel.example:80/x?y=1")
                        .equals("p****.example")
                && UpdateLogic.maskUrl(null).equals("****")
                && UpdateLogic.maskUrl("ab.example").equals("****.example"));
        check("same server exact host+port+path",
                UpdateLogic.sameServerUrl("http://h.example:80/",
                        "http://h.example/")
                && !UpdateLogic.sameServerUrl("http://h.example:8080/",
                        "http://h.example/")
                && !UpdateLogic.sameServerUrl("http://h.example/a",
                        "http://h.example/b")
                && UpdateLogic.usableServerUrl("http://h.example")
                && !UpdateLogic.usableServerUrl("ftp://h.example")
                && !UpdateLogic.usableServerUrl("h.example"));
        check("probe classification branches",
                UpdateLogic.probeHttpClass(200) == 0
                && UpdateLogic.probeHttpClass(429) == -1
                && UpdateLogic.probeHttpClass(503) == -1
                && UpdateLogic.probeHttpClass(403) == -3
                && UpdateLogic.probeAuthClass(false, false, "") == -1
                && UpdateLogic.probeAuthClass(true, false, "") == -3
                && UpdateLogic.probeAuthClass(true, true, "Expired") == -2
                && UpdateLogic.probeAuthClass(true, true, "Active") == 0);
        check("range matches resume offset and total",
                UpdateLogic.rangeMatches("bytes 100-199/200", 100, 200)
                && UpdateLogic.rangeMatches("bytes 100-199/*", 100, 0)
                && !UpdateLogic.rangeMatches("bytes 0-199/200", 100, 200)
                && !UpdateLogic.rangeMatches("bytes 100-199/300", 100, 200)
                && !UpdateLogic.rangeMatches("junk", 100, 200)
                && !UpdateLogic.rangeMatches("bytes 100-200/200", 100, 200));
        check("update host allow-list exact only",
                UpdateLogic.allowedUpdateHost("api.github.com", true)
                && !UpdateLogic.allowedUpdateHost(
                        "objects.githubusercontent.com", true)
                && UpdateLogic.allowedUpdateHost(
                        "objects.githubusercontent.com", false)
                && !UpdateLogic.allowedUpdateHost("github.com.evil.example", false)
                && !UpdateLogic.allowedUpdateHost("github.com.", false)
                && !UpdateLogic.allowedUpdateHost("sub.github.com", false));
        String sha64 = "0123456789abcdef0123456789abcdef"
                + "0123456789abcdef0123456789abcdef";
        check("release tag/sha/apk name strict",
                "0.9.148".equals(UpdateLogic.releaseVersion(
                        "distribution-v0.9.148"))
                && UpdateLogic.releaseVersion("v0.9.148") == null
                && UpdateLogic.releaseVersion(
                        "distribution-v0.9.148-beta") == null
                && sha64.equals(UpdateLogic.releaseSha(
                        "notes SHA-256: " + sha64))
                && UpdateLogic.isSha256(sha64)
                && !UpdateLogic.isSha256(sha64.substring(1))
                && UpdateLogic.isReleaseApkName(
                        "EgyMayorStreamMuse-v0.9.148.apk", "0.9.148")
                && !UpdateLogic.isReleaseApkName(
                        "EgyMayorStreamMuse-v0.9.147.apk", "0.9.148"));
        check("error text strips addresses",
                !UpdateLogic.sanitizeError(
                        "Unable to resolve host panel.example:8080")
                        .contains("panel")
                && !UpdateLogic.sanitizeError(
                        "connect http://192.168.1.5:2095/x failed")
                        .contains("192")
                && UpdateLogic.friendlyError(
                        "java.net.UnknownHostException",
                        "Unable to resolve host x.example")
                        .equals("No internet connection.")
                && UpdateLogic.sanitizeError("Server returned an error.")
                        .equals("Server returned an error."));
        check("download TLS reset retries, cert validation does not",
                UpdateLogic.downloadAttempts() == 5
                && UpdateLogic.downloadRetryable(
                        "javax.net.ssl.SSLException",
                        "Read error: ssl=0x1234 I/O error during "
                                + "system call, Connection reset by peer")
                && UpdateLogic.downloadRetryable(
                        "javax.net.ssl.SSLHandshakeException",
                        "Handshake failed")
                && !UpdateLogic.downloadRetryable(
                        "javax.net.ssl.SSLHandshakeException",
                        "java.security.cert.CertPathValidatorException: "
                                + "Trust anchor for certification path not found")
                && !UpdateLogic.downloadRetryable(
                        "java.lang.Exception",
                        "Server answered HTTP 404")
                && UpdateLogic.downloadRetryable(
                        "java.lang.Exception",
                        "Server answered HTTP 503")
                && UpdateLogic.downloadRetryable(
                        "java.lang.Exception",
                        "Download incomplete (1.0 MB of 15.1 MB). "
                                + "Retry to resume.")
                && !UpdateLogic.downloadRetryable(
                        "java.lang.Exception",
                        "Update file is too big, rejected"));
        check("download attempts alternate primary and alternate",
                "https://a.example/x.apk".equals(
                        UpdateLogic.downloadUrlForAttempt(
                                "https://a.example/x.apk",
                                "https://b.example/x.apk", 1))
                && "https://b.example/x.apk".equals(
                        UpdateLogic.downloadUrlForAttempt(
                                "https://a.example/x.apk",
                                "https://b.example/x.apk", 2))
                && "https://a.example/x.apk".equals(
                        UpdateLogic.downloadUrlForAttempt(
                                "https://a.example/x.apk", "", 2))
                && "https://a.example/x.apk".equals(
                        UpdateLogic.downloadUrlForAttempt(
                                "https://a.example/x.apk",
                                "https://a.example/x.apk", 2)));
        check("tls protocols 1.2 and 1.3 only",
                Arrays.equals(UpdateLogic.tlsProtocols(
                        new String[]{"TLSv1", "TLSv1.2", "TLSv1.3",
                                "SSLv3"}),
                        new String[]{"TLSv1.2", "TLSv1.3"})
                && UpdateLogic.tlsProtocols(null).length == 0);
        check("signing certificate error not masked as TLS",
                UpdateLogic.friendlyError("java.lang.Exception",
                        "Signing certificate does not match, rejected")
                        .equals("Signing certificate does not match, rejected")
                && UpdateLogic.friendlyError(
                        "javax.net.ssl.SSLException",
                        "Read error: ssl=0x1234 Connection reset by peer")
                        .contains("Connection reset by peer")
                && !UpdateLogic.friendlyError(
                        "javax.net.ssl.SSLException",
                        "Read error: ssl=0x1234 Connection reset by peer")
                        .contains("0x1234"));
        check("m3u kind from path only, query cannot reclassify",
                UpdateLogic.m3uKind("http://h/live/1.ts?f=.mp4") == 0
                && UpdateLogic.m3uKind("http://h/live/1?next=/movie/2") == 0
                && UpdateLogic.m3uKind("http://h/movie/u/p/1.mp4") == 1
                && UpdateLogic.m3uKind("http://h/series/u/p/1.mkv") == 2
                && UpdateLogic.m3uKind("http://movie.example.com/live/1") == 0);
        check("m3u relative resolve and safe ext",
                UpdateLogic.resolveRelative(
                        "http://h/list/get.php", "ch/1.ts")
                        .equals("http://h/list/ch/1.ts")
                && UpdateLogic.resolveRelative(
                        "http://h/list.m3u", "//cdn.example/1.ts")
                        .equals("http://cdn.example/1.ts")
                && UpdateLogic.resolveRelative(
                        "http://h/list.m3u", "http://x.example/1.ts")
                        .equals("http://x.example/1.ts")
                && UpdateLogic.safeExt(".mkv").equals("mkv")
                && UpdateLogic.safeExt("ts?x=1").equals("ts")
                && UpdateLogic.safeExt("../x").equals("ts"));

        check("v224 EgyMayor default, Apply Built-in override, Apply applies",
                StartLogic.engineForType(0, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(1, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(2, false, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, true, "")
                        .equals("EgyMayor")
                && StartLogic.engineForType(0, false,
                        "Built-in").equals("Built-in")
                && StartLogic.engineForType(0, true,
                        "Built-in").equals("Built-in")
                && StartLogic.engineForType(1, false,
                        "EgyMayor", "Built-in", 34)
                        .equals("Built-in")
                && StartLogic.playerTestEngine(null, 0,
                        false, "EgyMayor")
                        .equals("EgyMayor")
                && StartLogic.playerTestEngine(null, 0,
                        false, "Built-in")
                        .equals("Built-in")
                && StartLogic.playerTestEngine(null, 0,
                        false, "").equals("EgyMayor"));

        // ---- Player test presets / custom overrides ----
        String[] ptCur = StartLogic.playerTestCfg(
                "current", "auto", "auto", "auto", "auto",
                "auto", "on", "off");
        check("player test current is normal, learning on",
                !StartLogic.playerTestIsTest(ptCur)
                && StartLogic.playerTestLearningAllowed(ptCur)
                && StartLogic.playerTestLadderOn(ptCur)
                && "Current (Auto matrix)".equals(
                        StartLogic.playerTestLabel(ptCur))
                && StartLogic.playerTestMaxReconnects(ptCur)
                        == StartLogic.MAX_RECONNECTS
                && StartLogic.playerTestRetryDelayMs(ptCur, 1,
                        2000) == 2000
                && StartLogic.playerTestRetryForever(ptCur,
                        true)
                && "Built-in".equals(StartLogic
                        .playerTestEngine(ptCur, 0, false,
                                "Built-in"))
                && StartLogic.playerTestPlain(ptCur, true)
                && !StartLogic.playerTestVideoSw(ptCur, false)
                && StartLogic.playerTestAudioFfmpeg(ptCur,
                        true)
                && StartLogic.playerTestFormatExt(ptCur)
                        .isEmpty()
                && Arrays.equals(StartLogic
                        .playerTestDurationsMs(ptCur, 12000,
                                true, false, false),
                        StartLogic.adaptiveDurationsMs(12000,
                                true, false, false))
                && Arrays.equals(StartLogic
                        .playerTestLiveOffsetMs(ptCur, 12000),
                        StartLogic.liveOffsetMs(12000)));
        check("player test junk values normalise to current",
                !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("junk", "x", null, "",
                                "?", "webm", "maybe", "yes"))
                && !StartLogic.playerTestIsTest(null));
        String[] ptPlain = StartLogic.playerTestCfg(
                "plain", "auto", "auto", "auto", "auto",
                "auto", "on", "off");
        check("player test plain, stored ffmpeg/daily -> current",
                StartLogic.playerTestIsTest(ptPlain)
                && !StartLogic.playerTestLearningAllowed(ptPlain)
                && "Built-in".equals(StartLogic
                        .playerTestEngine(ptPlain, 0, false,
                                "Built-in"))
                && StartLogic.playerTestPlain(ptPlain, false)
                && !StartLogic.playerTestAudioFfmpeg(ptPlain, true)
                && StartLogic.playerTestHoldPlain(ptPlain) < 0
                && !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("plain_ffmpeg", "auto",
                                "auto", "auto", "auto", "auto",
                                "on", "off"))
                && !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("software_ffmpeg", "auto",
                                "auto", "auto", "auto", "auto",
                                "on", "off"))
                && !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("ffmpeg_first", "auto",
                                "auto", "auto", "auto", "auto",
                                "on", "off"))
                && !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("day_1231", "auto",
                                "auto", "auto", "auto", "auto",
                                "on", "off")));
        String[] ptSoft = StartLogic.playerTestCfg(
                "software", "auto", "auto", "auto", "auto",
                "auto", "on", "on");
        check("player test software, learning opt-in",
                StartLogic.playerTestVideoSw(ptSoft, false)
                && !StartLogic.playerTestAudioFfmpeg(ptSoft, true)
                && StartLogic.playerTestLearningAllowed(ptSoft));
        String[] ptHw = StartLogic.playerTestCfg(
                "hardware_only", "auto", "auto", "auto",
                "auto", "auto", "on", "off");
        String[] ptPlat = StartLogic.playerTestCfg(
                "platform_only", "auto", "auto", "auto",
                "auto", "auto", "on", "off");
        check("player test hardware/platform only are held",
                !StartLogic.playerTestVideoSw(ptHw, true)
                && StartLogic.playerTestHoldVideoSw(ptHw) == 0
                && !StartLogic.playerTestAudioFfmpeg(ptPlat, true)
                && StartLogic.playerTestHoldAudioFfmpeg(ptPlat) == 0);
        check("player test engine real, format first",
                StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("current", "builtin",
                                "auto", "auto", "auto", "auto",
                                "on", "off"))
                && "EgyMayor".equals(StartLogic.playerTestEngine(
                        StartLogic.playerTestCfg("current",
                                "builtin", "auto", "auto", "auto",
                                "auto", "on", "off"),
                        0, false, "ExoPlayer2 2.19.1"))
                && "Built-in".equals(StartLogic.playerTestEngine(
                        StartLogic.playerTestCfg("current",
                                "ijk", "auto", "auto", "auto",
                                "auto", "on", "off"),
                        0, false, "Built-in"))
                && "Built-in".equals(StartLogic.playerTestEngine(
                        StartLogic.playerTestCfg("current",
                                "auto", "auto", "auto", "ffmpeg",
                                "auto", "on", "off"),
                        0, false, "Built-in"))
                && "Built-in".equals(
                        StartLogic.playerTestEngine(
                        StartLogic.playerTestCfg("ts_first",
                                "auto", "auto", "auto", "auto",
                                "auto", "on", "off"),
                        0, false, "Built-in"))
                && ".ts".equals(StartLogic.playerTestFormatExt(
                        StartLogic.playerTestCfg("ts_first",
                                "auto", "auto", "auto", "auto",
                                "auto", "on", "off")))
                && ".m3u8".equals(StartLogic.playerTestFormatExt(
                        StartLogic.playerTestCfg("hls_first",
                                "auto", "auto", "auto", "auto",
                                "auto", "on", "off"))));
        String[] ptCustom = StartLogic.playerTestCfg(
                "current", "builtin", "full", "hardware",
                "platform", "hls", "off", "off");
        check("player test custom overrides and holds",
                StartLogic.playerTestIsTest(ptCustom)
                && "EgyMayor".equals(StartLogic
                        .playerTestEngine(ptCustom, 0, false,
                                "ExoPlayer2 2.19.1"))
                && !StartLogic.playerTestPlain(ptCustom, true)
                && ".m3u8".equals(StartLogic
                        .playerTestFormatExt(ptCustom))
                && StartLogic.playerTestHoldPlain(ptCustom) == 0
                && StartLogic.playerTestLabel(ptCustom)
                        .contains("engine=builtin")
                && StartLogic.playerTestLabel(ptCustom)
                        .contains("ladder=off"));
        String[] ptFreeze = StartLogic.playerTestCfg(
                "freeze", "auto", "auto", "auto", "auto",
                "auto", "on", "off");
        check("player test freeze is ladder-off same material",
                StartLogic.playerTestIsTest(ptFreeze)
                && StartLogic.playerTestFreeze(ptFreeze)
                && !StartLogic.playerTestLadderOn(ptFreeze));
        check("player test presets list, no daily/ffmpeg",
                StartLogic.PLAYER_TEST_PRESETS.length == 8
                && "current".equals(
                        StartLogic.PLAYER_TEST_PRESETS[0])
                && "freeze".equals(
                        StartLogic.PLAYER_TEST_PRESETS[7])
                && !Arrays.toString(
                        StartLogic.PLAYER_TEST_PRESETS)
                        .contains("day_")
                && !Arrays.toString(
                        StartLogic.PLAYER_TEST_PRESETS)
                        .contains("ffmpeg"));
        String[] ptMenu = StartLogic.playerTestCfg(
                "plain", "ijk", "plain", "auto",
                "ffmpeg", "auto", "on", "off");
        String[] ptOpts = StartLogic.playerTestMenuLabels(ptMenu);
        check("player test menu labels active/custom/reset",
                ptOpts.length == StartLogic.PT_MENU_CUSTOM_AT
                        + 1 + 7
                && "Reset player test".equals(ptOpts[0])
                && ptOpts[StartLogic.PT_MENU_AUTO_AT]
                        .startsWith("Auto test")
                && ptOpts[StartLogic.PT_MENU_CUSTOM_AT]
                        .equals("\u2014 Custom \u2014")
                && ptOpts[StartLogic.PT_MENU_CUSTOM_AT + 1]
                        .equals("Engine: Ijk")
                && Arrays.toString(ptOpts).contains("Engine:")
                && StartLogic.PT_CUSTOM_KEYS.length == 7
                && "Engine".equals(StartLogic.PT_CUSTOM_TITLES[0]));
        java.util.ArrayList<String[]> autoOpts =
                StartLogic.autoTestOptions(34, false);
        String[] autoLabels = {
                "Built-in, hardware video, transform audio",
                "Built-in, software video (probe), transform audio",
                "Built-in, hardware video, platform audio",
                "Built-in, software video (probe), platform audio",
                "Built-in, hardware video, transform audio, alternate form"};
        boolean autoOrder = autoOpts.size() == 5;
        for (int i = 0; i < autoLabels.length
                && i < autoOpts.size(); i++)
            autoOrder &= autoLabels[i].equals(autoOpts.get(i)[1]);
        check("auto test five Built-in variants",
                autoOrder
                && autoOpts.stream().allMatch(o ->
                        "Built-in".equals(o[0])
                        && "auto".equals(o[6])
                        && "on".equals(o[7])
                        && "current".equals(o[2]))
                && StartLogic.AUTO_TEST_TRIES == 5
                && StartLogic.autoTestOptions(34, true)
                        .size() == 1
                && StartLogic.autoTestOptions(21, false)
                        .size() == 5);
        String[] autoMenu = StartLogic.autoMenuLabels(
                autoOpts,
                StartLogic.playerTestCfg("current", "builtin",
                        "auto", "hardware", "ffmpeg",
                        "auto", "on", "off"),
                "Built-in");
        check("auto menu run auto plus five manual current",
                autoMenu.length == 6
                && autoMenu[0].contains("5 options,")
                && autoMenu[1].equals(
                        "\u25cf 1. " + autoLabels[0]));
        // Real Built-in buffer: measured ahead from
        // platform percent, resume hold after repeats.
        check("builtin real ahead and auto hold",
                StartLogic.builtinAheadMs(
                        100000, 10000, 50, false) == 40000
                && StartLogic.builtinAheadMs(
                        100000, 10000, -1, false) == -1
                && StartLogic.builtinAheadMs(
                        10000000, 0, 100, true) == -1
                && StartLogic.builtinResumeAheadMs(
                        12000, 1) == 0
                && StartLogic.builtinResumeAheadMs(
                        12000, 2) == 6000
                && StartLogic.builtinResumeAheadMs(
                        100000, 4) == 15000
                && StartLogic.builtinResumeReady(
                        6000, 6000, false, 1000)
                && !StartLogic.builtinResumeReady(
                        1000, 6000, false, 1000)
                && !StartLogic.builtinResumeReady(
                        -1, 6000, true, 1000)
                && StartLogic.builtinResumeReady(
                        -1, 6000, true, 3000)
                && !StartLogic.builtinResumeReady(
                        1000, 6000, true, 3000)
                && StartLogic.builtinResumeReady(
                        -1, 6000, false, 8000));
        // Format choices: every supported form, filtered
        // by item family + server allowed formats.
        String liveUrl = "http://h/live/u/p/1.m3u8";
        String vodUrl = "http://h/movie/u/p/1.mkv";
        check("player test format choices server filtered",
                Arrays.equals(StartLogic
                        .playerTestFormatValues("", true,
                                false, liveUrl),
                        new String[]{"auto", "ts", "hls",
                                "mpeg", "dash", "smooth",
                                "bare"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("ts,m3u8",
                                true, false, liveUrl),
                        new String[]{"auto", "ts", "hls"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues(
                                "m3u8,mpeg,mpd,ism", true,
                                false, liveUrl),
                        new String[]{"auto", "hls", "mpeg",
                                "dash", "smooth"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("ts,m3u8",
                                false, false, vodUrl),
                        new String[]{"auto", "original",
                                "mp4", "mkv", "ts", "hls",
                                "mpeg", "dash", "smooth"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("", false,
                                true, vodUrl),
                        new String[]{"auto"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("", true,
                                false,
                                "http://h/direct/file.mp4"),
                        new String[]{"auto"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("", false,
                                false,
                                "http://h/direct/file.mkv"),
                        new String[]{"auto", "original"})
                && Arrays.equals(StartLogic
                        .playerTestFormatValues("", true,
                                false,
                                "http://h/timeshift/u/p/1.ts"),
                        new String[]{"auto", "ts"})
                && StartLogic.PT_CUSTOM_VALUES[4].length == 10
                && "TS".equals(StartLogic
                        .playerTestValueLabel("ts"))
                && "HLS".equals(StartLogic
                        .playerTestValueLabel("hls"))
                && "DASH".equals(StartLogic
                        .playerTestValueLabel("dash"))
                && "Smooth".equals(StartLogic
                        .playerTestValueLabel("smooth")));
        java.util.function.Function<String, String[]> fmtCfg =
                v -> StartLogic.playerTestCfg("freeze",
                        "auto", "auto", "auto", "auto", v,
                        "on", "off");
        check("player test format ext bare original slots",
                ".mpeg".equals(StartLogic
                        .playerTestFormatExt(fmtCfg.apply(
                                "mpeg")))
                && ".mpd".equals(StartLogic
                        .playerTestHoldFormatExt(
                                fmtCfg.apply("dash")))
                && ".ism".equals(StartLogic
                        .playerTestHoldFormatExt(
                                fmtCfg.apply("smooth")))
                && "bare".equals(StartLogic
                        .playerTestHoldFormatExt(
                                fmtCfg.apply("bare")))
                && "original".equals(StartLogic
                        .playerTestHoldFormatExt(
                                fmtCfg.apply("original")))
                // Bare live only when server formats
                // unknown; known list filters it out.
                && StartLogic.fmtForExt("Auto", "bare",
                        true, "") == 5
                && StartLogic.fmtForExt("Auto", "bare",
                        true, "ts,m3u8") == -1
                && StartLogic.fmtForExt("Auto", "mpeg",
                        true, "ts,m3u8") == -1
                && StartLogic.fmtForExt("Auto", "original",
                        false, "ts,m3u8") == 0
                && StartLogic.fmtForExt("Auto", ".mpd",
                        false, "") == 4
                && StartLogic.fmtForExt("Auto", ".ism",
                        false, "") == 5
                && StartLogic.streamVariant(vodUrl, "Auto",
                        4, false, "")
                        .equals("http://h/movie/u/p/1.mpd")
                && StartLogic.streamVariant(vodUrl, "Auto",
                        5, false, "")
                        .equals("http://h/movie/u/p/1.ism")
                // Normal VOD rescue still stops at MPEG;
                // escaping a test DASH may reach Original.
                && StartLogic.nextRescueFmt(vodUrl, "Auto",
                        3, new boolean[]{
                                true, true, true, false,
                                false, false},
                        false, "") == -1
                && StartLogic.nextRescueFmt(vodUrl, "Auto",
                        4, new boolean[]{
                                false, true, true, true,
                                false, true},
                        false, "") == 0);
        check("player test ladder off alone is test mode",
                StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("current", "auto",
                                "auto", "auto", "auto", "auto",
                                "off", "off"))
                && !StartLogic.playerTestIsTest(StartLogic
                        .playerTestCfg("current", "auto",
                                "auto", "auto", "auto", "auto",
                                "on", "on")));

        check("exo hls segment-first routing",
                StartLogic.hlsSourceFor(
                        "application/x-mpegURL",
                        "http://h/live/u/p/1")
                && StartLogic.hlsSourceFor("",
                        "http://h/live/u/p/1.m3u8?token=x")
                && !StartLogic.hlsSourceFor("video/MP2T",
                        "http://h/live/u/p/1.ts")
                && StartLogic.HLS_TIMESTAMP_ADJUSTER_TIMEOUT_MS
                        > 0
                && StartLogic.tsExtractorFlags() == 1);
        check("track prefs reapply only on change",
                !StartLogic.trackPrefsChanged("ar", "ar",
                        false, false, true, true, 1920, 1080,
                        Integer.MAX_VALUE, "ar", "ar", false,
                        false, 1920, 1080, Integer.MAX_VALUE)
                && StartLogic.trackPrefsChanged("ar", "ar",
                        false, false, true, true, 1920, 1080,
                        Integer.MAX_VALUE, "en", "ar", false,
                        false, 1920, 1080, Integer.MAX_VALUE)
                && StartLogic.trackPrefsChanged(null, null,
                        true, false, false, true, 1920, 1080,
                        Integer.MAX_VALUE, null, null, true,
                        false, 1920, 1080, Integer.MAX_VALUE));
        check("player test format family filter",
                StartLogic.fmtForExt("Auto", "original",
                        true, "") == -1
                && StartLogic.fmtForExt("Auto", "bare",
                        false, "") == -1
                && StartLogic.fmtForExt("Auto", "bare",
                        true, "") >= 0
                && StartLogic.fmtForExt("Auto", "original",
                        false, "") == 0
                && StartLogic.playerTestFormatValues("",
                        true, false, "").length == 1
                && StartLogic.playerTestFormatValues("",
                        true, false,
                        "http://h/live/u/p/123.mkv").length
                        == 1);
        check("test form carry mismatch only real rewrite",
                !StartLogic.testFormCarryMismatch(
                        "http://h/timeshift/u/p/1.ts",
                        "http://h/timeshift/u/p/1.ts",
                        ".mpd", false, true, "")
                && StartLogic.testFormCarryMismatch(
                        "http://h/live/u/p/1.ts",
                        "http://h/live/u/p/1.ts",
                        ".m3u8", false, true, "")
                && !StartLogic.testFormCarryMismatch(
                        "http://h/live/u/p/1.m3u8",
                        "http://h/live/u/p/1.m3u8",
                        ".m3u8", false, true, "")
                && StartLogic.testFormCarryMismatch(
                        "http://h/movie/u/p/1.mkv",
                        "http://h/movie/u/p/1.ts",
                        "", true, false, "")
                && !StartLogic.testFormCarryMismatch(
                        "http://h/movie/u/p/1.mkv",
                        "http://h/movie/u/p/1.mkv",
                        "", true, false, ""));

        check("apply feedback, SW auto, cushion grow/manual",
                // Apply current marking exact, section > all.
                StartLogic.applyRowCurrent("ApplySection",
                        "Built-in", "Built-in", "Built-in",
                        true, 34)
                && StartLogic.applyRowCurrent("UseDefaults",
                        "Built-in", "", "", false, 34)
                // SW auto: learned SW in Auto, explicit HW
                // never overridden, ladder flips HW failure.
                && StartLogic.videoSwFor("Auto", true)
                && !StartLogic.videoSwFor("Hardware", true)
                && StartLogic.videoSwFor("Software", false)
                && StartLogic.altDecoderFlip(
                        "ExoPlayer2 2.19.1",
                        "picture rendered but playback never "
                                + "started (renderer hang)",
                        false, "Auto", -1)
                && !StartLogic.altDecoderFlip("IJK",
                        "decoding failed", false,
                        "Hardware", -1)
                // Cushion: grows when network barely feeds,
                // manual exact durations, clean shrink floor.
                && StartLogic.adjustCushionForNetwork(
                        12000, 1000000, 2000000) > 12000
                && StartLogic.adaptiveDurationsMs(
                        45000, true, false, true)[0] == 45000
                && StartLogic.shrinkCushionOnClean(
                        30000, 120000, 30000, 30000) == 30000);


        check("avformat demux track score/lang",
                FfmpegDemux.trackScore("ara", false, 6,
                        "ar")
                        > FfmpegDemux.trackScore("eng",
                                true, 2, "ar")
                && FfmpegDemux.normLang("ara").equals("ar"));
        check("AC3/EAC3/DTS passthrough encoding map",
                FfmpegDemux.passthroughEncoding(
                        "audio/ac3") == 5
                && FfmpegDemux.passthroughEncoding(
                        "audio/eac3") == 6
                && FfmpegDemux.passthroughEncoding(
                        "audio/vnd.dts") == 7
                && FfmpegDemux.passthroughEncoding(
                        "audio/mp4a-latm") == 0
                && FfmpegDemux.passthroughEncoding(
                        null) == 0);

        check("avformat codec map + NAL convert",
                avformatMapOk());
        check("no SW escape queue full/banked, timeout verdict guard",
                !StartLogic.egyNoFrameEscape(150, 0, 0, 561,
                        22100, true, 9000, false)
                && StartLogic.egyNoFrameEscape(150, 0, 0, 0,
                        0, true, 9000, false)
                // v239: decoded-then-dropped / HW proven
                // never escape to SW 1080p50 hang.
                && !StartLogic.egyNoFrameEscape(294, 0, 140, 0,
                        0, true, 9000, false)
                && !StartLogic.egyNoFrameEscape(150, 0, 0, 0,
                        0, true, 9000, true)
                && !StartLogic.egyStartTimeoutVerdict(
                        561, 22100, 0)
                && StartLogic.egyStartTimeoutVerdict(
                        0, 0, 0));
        check("late resync only audio-confirmed clock ahead",
                // v234 photo: late1396 drift-420 audio
                // present = video stall, drop to edge,
                // never rebase clock back.
                !StartLogic.egyLateResync(true, 1396000, 0,
                        -420000, true, 0)
                && StartLogic.egyLateResync(true, 4125000, 0,
                        -2000000, true, 0)
                && StartLogic.egyLateResync(true, 500000, 30,
                        -900000, true, 0)
                && StartLogic.egyLateResync(true, 4125000, 0,
                        0, false, 0)
                && !StartLogic.egyLateResync(true, 500000, 3,
                        -900000, true, 0)
                && !StartLogic.egyLateResync(false, 4125000, 99,
                        -2000000, true, 0)
                // v239 queue450: no clock-back resync.
                && !StartLogic.egyLateResync(true, 9699000, 30,
                        -2000000, true, 450));
        check("cadence drop late banked, render late starved",
                !StartLogic.egyDropLateFrame(490000, 4, 0)
                && StartLogic.egyDropLateFrame(490000, 195, 0)
                && !StartLogic.egyDropLateFrame(490000, 195, 10)
                && StartLogic.egyDropLateFrame(150000, 195, 0)
                && !StartLogic.egyDropLateFrame(150000, 5, 0)
                && !StartLogic.egyDropLateFrame(150000, 195, 10)
                && !StartLogic.egyDropLateFrame(50000, 195, 0));
        check("v239 HW pin/edge drop/revert/zero-byte",
                !StartLogic.egyStageAdvance(0, true, 0, 0)
                && StartLogic.egyStageAdvance(0, true, 0, 1)
                && !StartLogic.egyStageAdvance(0, false, 140, 0)
                && StartLogic.egyStageAdvance(0, false, 0, 0)
                && !StartLogic.egyStageAdvance(2, false, 0, 9)
                && StartLogic.egyLiveEdgeDrop(true,
                        0, 9699000, 450)
                && StartLogic.egyLiveEdgeDrop(true,
                        0, 1500000, 100)
                && !StartLogic.egyLiveEdgeDrop(true,
                        0, 1500000, 10)
                && !StartLogic.egyLiveEdgeDrop(false,
                        0, 9699000, 450)
                && StartLogic.egyRevertHw(1, true, false,
                        450, 4000, 0)
                && !StartLogic.egyRevertHw(1, true, true,
                        450, 4000, 0)
                && !StartLogic.egyRevertHw(1, true, false,
                        450, 4000, 1)
                && StartLogic.upstreamConnectTimeoutMs()
                        == 4000
                && StartLogic.upstreamReadTimeoutMs()
                        == 8000
                && StartLogic.egyZeroByteTimeoutMs(1)
                        == 5000
                && StartLogic.egyZeroByteTimeoutMs(2)
                        == 3500);
        check("v240 surface recover + played delta",
                StartLogic.egySurfaceRecover(true, true, 80, 0)
                && StartLogic.egySurfaceRecover(true, true, 0, 2)
                && !StartLogic.egySurfaceRecover(true, false, 80, 0)
                && !StartLogic.egySurfaceRecover(false, true, 80, 0)
                && !StartLogic.egySurfaceRecover(true, true, 80, 3)
                && StartLogic.playedDeltaMs(0, 1790000000000L) == 0
                && StartLogic.playedDeltaMs(1000, 900) == 0
                && StartLogic.playedDeltaMs(1000, 1600) == 600
                && StartLogic.playedDeltaMs(1000, 999000) == 2000);
        check("v240 hold escape no 8s hang",
                // Ahmed v238 MP2 holds2 lastHold8020
                // resumeBank4 buffered0.4 queue7
                // drift-31: tiered escape resumes by 4s.
                !StartLogic.egyLiveResume(400000, 2500, 2000, false)
                && StartLogic.egyLiveResume(800000, 2500, 2500, false)
                && StartLogic.egyLiveResume(400000, 2500, 4000, false)
                && !StartLogic.egyLiveResume(100000, 2500, 9000, false)
                && StartLogic.egyLiveResume(2600000, 2500, 100, false)
                && !StartLogic.egyThinBankHold(true, 602,
                        400000, 7, -31000, false));
        check("thin bank live hold clock ahead media",
                StartLogic.egyThinBankHold(true, 7570,
                        400000, 4, -1993000, false)
                && !StartLogic.egyThinBankHold(true, 7570,
                        400000, 4, -100000, false)
                && !StartLogic.egyThinBankHold(true, 7570,
                        2000000, 4, -1993000, false)
                && !StartLogic.egyThinBankHold(true, 7570,
                        400000, 90, -1993000, false)
                && !StartLogic.egyThinBankHold(false, 7570,
                        400000, 4, -1993000, false)
                && !StartLogic.egyThinBankHold(true, 0,
                        400000, 4, -1993000, false));
        check("v238 starved hold + resume bank",
                // Ahmed v236 photo: ahead0 queueV2
                // drift-189 holds; thin alone no drift
                // evidence never holds (v186).
                StartLogic.egyThinBankHold(true, 706,
                        0, 2, -189000, false)
                && !StartLogic.egyThinBankHold(true,
                        706, 0, 2, -50000, false)
                && !StartLogic.egyThinBankHold(true,
                        706, 300000, 2, -189000, false)
                && StartLogic.egyLiveResumeBankMs(
                        30000, 1) == 2500
                && StartLogic.egyLiveResumeBankMs(
                        30000, 5) == 2500
                && StartLogic.egyLiveResumeBankMs(
                        6000, 1) == 1500
                && StartLogic.egyLiveResumeBankMs(
                        12000, 1) == 2000
                && !StartLogic.egyLiveResume(
                        1500000, 4000, 2000, false)
                && StartLogic.egyLiveResume(
                        4100000, 4000, 2000, false)
                && StartLogic.egyLiveResume(
                        1300000, 4000, 8000, false)
                && !StartLogic.egyLiveResume(
                        300000, 4000, 9000, false)
                && StartLogic.egyLiveResume(
                        0, 4000, 0, true));
        check("audio hold due or track starving",
                StartLogic.audioHoldRelease(1000000, 960000,
                        -1, 48000)
                && !StartLogic.audioHoldRelease(2000000, 960000,
                        -1, 48000)
                && !StartLogic.audioHoldRelease(2000000, 960000,
                        1000, 48000)
                && StartLogic.audioHoldRelease(1300000, 960000,
                        1000, 48000)
                && !StartLogic.audioHoldRelease(1300000, 960000,
                        6000, 48000));
        check("drift slew ppm continuous cap deadband",
                StartLogic.syncDriftSlewPpm(-1993000, true)
                        == -2000
                && StartLogic.syncDriftSlewPpm(-420000, true)
                        == -2000
                && StartLogic.syncDriftSlewPpm(-20000, true)
                        == -1000
                && StartLogic.syncDriftSlewPpm(20000, true)
                        == 1000
                && StartLogic.syncDriftSlewPpm(-10000, true) == 0
                && StartLogic.syncDriftSlewPpm(-420000, false) == 0
                && StartLogic.syncDriftSlewPpm(8501000, true) == 0);
        check("v243 smooth AFR apply early not race",
                StartLogic.egyAfrApply(25f, 0f, 0, 1920, 1080)
                && StartLogic.egyAfrApply(25f, 0f, 120,
                        1920, 1080)
                && !StartLogic.egyAfrApply(25f, 25f, 120,
                        1920, 1080)
                && !StartLogic.egyAfrApply(25f, 0f, 500,
                        1920, 1080)
                && !StartLogic.egyAfrApply(0f, 0f, 0,
                        1920, 1080)
                && !StartLogic.egyAfrApply(25f, 0f, 0, 0, 0));
        check("v236 drift realign audio master",
                StartLogic.driftRealignUs(-1750000,
                        true, 36600000, 60000)
                        == -1750000
                && StartLogic.driftRealignUs(-1750000,
                        true, 400000, 60000) == 0
                && StartLogic.driftRealignUs(-1750000,
                        false, 36600000, 60000) == 0
                && StartLogic.driftRealignUs(-300000,
                        true, 36600000, 60000) == 0
                && StartLogic.driftRealignUs(900000,
                        true, 0, 60000) == 900000
                && StartLogic.driftRealignUs(-1750000,
                        true, 36600000, 1000) == 0
                && StartLogic.driftRealignUs(-4000000,
                        true, 36600000, 60000) == 0);
        check("v240 flicker live banked no rebase loop",
                // MP2 queue450 buffered10.5 drift-1188
                // rebase8 last-1170: live banked no jump,
                // VOD same drift realigns, live starved ok.
                StartLogic.driftRealignUs(-1188000,
                        true, 10500000, 60000, true, 450) == 0
                && StartLogic.driftRealignUs(-1188000,
                        true, 10500000, 60000, false, 450)
                        == -1188000
                && StartLogic.driftRealignUs(-1188000,
                        true, 10500000, 60000, true, 7) == 0
                && StartLogic.driftRealignUs(-800000,
                        true, 1800000, 60000, true, 7)
                        == 0
                && StartLogic.driftRealignUs(-1728000,
                        true, 1800000, 60000, true, 79) == 0
                && StartLogic.driftRealignUs(2854000,
                        true, 1800000, 60000, true, 7) == 0
                && StartLogic.syncDriftSlewPpm(-1188000, true)
                        == -2000);
        check("v244 live thin realign no hold cycle",
                // Ahmed v242 MP2 drift-2041 holds6
                // last2502 pos10 played27: thin live
                // realigns to voice, banked/positive
                // never, VOD unchanged.
                StartLogic.driftRealignUs(-2041000,
                        true, 400000, 60000, true, 4)
                        == -2041000
                && StartLogic.driftRealignUs(-2041000,
                        true, 1500000, 60000, true, 61)
                        == 0
                && StartLogic.driftRealignUs(-2041000,
                        true, 400000, 60000, true, 61)
                        == 0
                && StartLogic.driftRealignUs(900000,
                        true, 400000, 60000, true, 4)
                        == 0
                && StartLogic.driftRealignUs(-2041000,
                        true, 400000, 1000, true, 4)
                        == 0);
        check("v236 pre-seek audio drop",
                StartLogic.seekDropPreTarget(
                        400000000L, 409000)
                && !StartLogic.seekDropPreTarget(
                        408900000L, 409000)
                && !StartLogic.seekDropPreTarget(
                        409000000L, 409000)
                && !StartLogic.seekDropPreTarget(
                        0, 0));
        check("v236 builtin seek remux fallback",
                StartLogic.builtinSeekRemuxFallback(
                        false, false, false, false)
                && !StartLogic
                        .builtinSeekRemuxFallback(
                                true, false, false,
                                false)
                && !StartLogic
                        .builtinSeekRemuxFallback(
                                false, true, false,
                                false)
                && !StartLogic
                        .builtinSeekRemuxFallback(
                                false, false, true,
                                false)
                && !StartLogic
                        .builtinSeekRemuxFallback(
                                false, false, false,
                                true));
        check("v236 switch position capture",
                StartLogic.switchPosMs(409000, 0,
                        100000) == 409000
                && StartLogic.switchPosMs(0, 409000,
                        100000) == 409000
                && StartLogic.switchPosMs(0, 0,
                        100000) == 100000
                && StartLogic.switchPosMs(0, 0, 0)
                        == 0);
        check("sound-only PTS base rebase",
                StartLogic.egyFeedRebase(true, 0,
                        1024400000L, 0, 181)
                && !StartLogic.egyFeedRebase(true, 5,
                        1024400000L, 0, 181)
                && !StartLogic.egyFeedRebase(true, 0,
                        2000000L, 0, 181)
                && !StartLogic.egyFeedRebase(false, 0,
                        1024400000L, 0, 181));
        check("v241 pts-base shift not clock",
                StartLogic.ptsBaseShiftUs(
                        1023041000L, 0) == 1023041000L
                && StartLogic.shiftedLabelUs(
                        1023041000L, 1023041000L) == 0
                && StartLogic.shiftedLabelUs(
                        0, 1023041000L) == 0
                && StartLogic.audioFramePtsUs(
                        false, 0, 24000) == 0
                && StartLogic.audioFramePtsUs(
                        true, 1023000000L, 24000)
                        == 1023024000L);
        check("v242 backpressure not drop + edge stall guard",
                !StartLogic.egyQueueFullDrop(true, false,
                        false, 3999)
                && StartLogic.egyQueueFullDrop(true, false,
                        false, 4000)
                && !StartLogic.egyQueueFullDrop(true, true,
                        false, 60000)
                && !StartLogic.egyQueueFullDrop(true, false,
                        true, 60000)
                && !StartLogic.egyQueueFullDrop(false, false,
                        false, 60000)
                && !StartLogic.egyLiveEdgeDrop(true,
                        0, 1500000, 100, 100)
                && StartLogic.egyLiveEdgeDrop(true,
                        0, 1500000, 100, 2000)
                && StartLogic.egyLiveEdgeDrop(true,
                        0, 6000000, 100, 100)
                && !StartLogic.egyLiveEdgeDrop(true,
                        0, 900000, 100, 99999));
        check("gate deadlock timeout opens",
                StartLogic.egyGateOpen(300000, 700000,
                        false, 2500, 25)
                && !StartLogic.egyGateOpen(300000,
                        700000, false, 1000, 25)
                && !StartLogic.egyGateOpen(300000,
                        700000, false, 9000, 0)
                && StartLogic.egyGateOpen(800000,
                        700000, false, 0, 25));
        check("AAC frame duration by rate",
                StartLogic.aacFrameUs(48000) == 21333
                && StartLogic.aacFrameUs(44100)
                        == 23219
                && StartLogic.aacFrameUs(0) == 21333);
        check("AudioTrack buffer frame aligned",
                StartLogic.audioTrackBufferBytes(
                        22050, 2, 4096) == 11028
                && StartLogic.audioTrackBufferBytes(
                        48000, 2, 8192) == 24000
                && StartLogic.audioTrackBufferBytes(
                        8000, 1, -2) == 4096);
        check("LOAS/LATM parse config+raw AAC payload",
                latmOk());

        check("v237 seek gate/preroll/debounce fast",
                StartLogic.egyGateUs(false, 409000)
                        == 400000
                && StartLogic.egyGateUs(false, 0)
                        == 1000000
                && StartLogic.egyGateUs(true, 409000)
                        == 700000
                && StartLogic.egyGateWaitMs(false,
                        409000) == 900
                && StartLogic.egyGateWaitMs(true, 0)
                        == 2500
                && StartLogic.egyGateOpen(300000,
                        400000, false, 900, 25, 900)
                && !StartLogic.egyGateOpen(300000,
                        400000, false, 899, 25, 900)
                && StartLogic.syncPrerollMs(false,
                        false, true) == 80
                && StartLogic.syncPrerollMs(false,
                        false, false) == 250
                && StartLogic.syncPrerollMs(true,
                        false, true) == 120
                && StartLogic.seekDebounceMs()
                        == 120);
        check("v237 reader seek action",
                StartLogic.readerSeekAction(1000,
                        1500, 0, 2000, true) == 0
                && StartLogic.readerSeekAction(1000,
                        3000000, 0, 2000, true) == 1
                && StartLogic.readerSeekAction(1000,
                        9000000, 0, 2000, true) == 2
                && StartLogic.readerSeekAction(5000,
                        1000, -1, -1, true) == 2
                && StartLogic.readerSeekAction(1000,
                        3000000, 0, 2000, false) == 2);

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }



    // ---- synthetic LOAS/LATM ----
    private static final class BitW {
        final java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        int cur, n;
        void put(int v, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                cur = (cur << 1) | ((v >> i) & 1);
                if (++n == 8) { out.write(cur); cur = 0; n = 0; }
            }
        }
        byte[] done() {
            if (n > 0) out.write(cur << (8 - n));
            return out.toByteArray();
        }
    }
    private static byte[] loasFrame(boolean useSame,
            byte[] payload) {
        BitW w = new BitW();
        w.put(useSame ? 1 : 0, 1);
        if (!useSame) {
            w.put(0, 1);      // audioMuxVersion
            w.put(1, 1);      // sameTimeFraming
            w.put(0, 6);      // numSubFrames
            w.put(0, 4);      // numProgram
            w.put(0, 3);      // numLayer
            w.put(2, 5);      // AOT AAC LC
            w.put(3, 4);      // 48000
            w.put(2, 4);      // stereo
            w.put(0, 3);      // GASpecificConfig
            w.put(0, 3);      // frameLengthType
            w.put(0x80, 8);   // latmBufferFullness
            w.put(0, 1);      // otherDataPresent
            w.put(0, 1);      // crcCheckPresent
        }
        int left = payload.length;
        while (left >= 255) { w.put(255, 8); left -= 255; }
        w.put(left, 8);
        for (byte bb : payload) w.put(bb & 0xff, 8);
        byte[] mux = w.done();
        byte[] frame = new byte[3 + mux.length];
        frame[0] = (byte) (0x2b7 >> 3);
        frame[1] = (byte) (((0x2b7 & 7) << 5)
                | (mux.length >> 8));
        frame[2] = (byte) mux.length;
        System.arraycopy(mux, 0, frame, 3, mux.length);
        return frame;
    }
    private static boolean latmOk() {
        StartLogic.LatmParser parser =
                new StartLogic.LatmParser();
        byte[] payload = {0x11, 0x22, 0x33, 0x44, 0x55};
        StartLogic.LatmFrame f1 = parser.parse(
                loasFrame(false, payload), 0,
                loasFrame(false, payload).length);
        byte[] payload2 = {(byte) 0xaa, (byte) 0xbb, 0x01};
        byte[] frame2 = loasFrame(true, payload2);
        StartLogic.LatmFrame f2 =
                parser.parse(frame2, 0, frame2.length);
        StartLogic.LatmParser fresh =
                new StartLogic.LatmParser();
        StartLogic.LatmFrame f3 =
                fresh.parse(frame2, 0, frame2.length);
        return f1.error.isEmpty() && f1.config
                && f1.sampleRate == 48000
                && f1.channels == 2 && f1.profile == 2
                && f1.asc != null && f1.asc.length == 2
                && f1.payloads.length == 1
                && Arrays.equals(f1.payloads[0], payload)
                && f2.error.isEmpty() && !f2.config
                && f2.payloads.length == 1
                && Arrays.equals(f2.payloads[0], payload2)
                && !f3.error.isEmpty();
    }

    private static boolean avformatMapOk() {
        FfmpegDemux.Track v = new FfmpegDemux.Track();
        v.type = 0; v.codec = "h264";
        v.extradata = new byte[]{1, 100, 0, 40,
                (byte) 0xff};
        FfmpegDemux.mapCodec(v);
        byte[] annex = FfmpegDemux.convertSample(v,
                new byte[]{0, 0, 0, 2, 0x65, 1,
                        0, 0, 0, 1, 0x41});
        FfmpegDemux.Track a = new FfmpegDemux.Track();
        a.type = 1; a.codec = "aac";
        a.extradata = new byte[]{0x11, (byte) 0x90};
        FfmpegDemux.mapCodec(a);
        FfmpegDemux.Track d = new FfmpegDemux.Track();
        d.type = 1; d.codec = "dts";
        FfmpegDemux.mapCodec(d);
        return "video/avc".equals(v.mime)
                && v.nalLenSize == 4
                && annex.length == 11
                && annex[4] == 0x65
                && "audio/mp4a-latm".equals(a.mime)
                && a.csd0 != null && a.csd0.length == 2
                && "audio/vnd.dts".equals(d.mime);
    }
    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] box(String type, byte[] body) {
        java.io.ByteArrayOutputStream o =
                new java.io.ByteArrayOutputStream();
        int size = body.length + 8;
        o.write(size >> 24); o.write(size >> 16);
        o.write(size >> 8); o.write(size);
        for (char c : type.toCharArray()) o.write(c);
        o.write(body, 0, body.length);
        return o.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream o =
                new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] u32b(long v) {
        return new byte[]{(byte) (v >> 24),
                (byte) (v >> 16), (byte) (v >> 8),
                (byte) v};
    }

    private static byte[] fmp4Init() {
        // avcC: SPS {67 01 02} PPS {68 03}
        byte[] avcC = box("avcC", new byte[]{1, 0x64, 0,
                0x28, (byte) 0xff, (byte) 0xe1, 0, 3,
                0x67, 1, 2, 1, 0, 2, 0x68, 3});
        byte[] visual = new byte[78];
        visual[24] = 0x07; visual[25] = (byte) 0x80;
        visual[26] = 0x04; visual[27] = 0x38;
        byte[] avc1 = box("avc1", concat(visual, avcC));
        byte[] stsd = box("stsd", concat(
                new byte[4], u32b(1), avc1));
        byte[] stbl = box("stbl", stsd);
        byte[] minf = box("minf", stbl);
        byte[] mdhd = box("mdhd", concat(new byte[4],
                u32b(0), u32b(0), u32b(90000), u32b(0)));
        byte[] hdlr = box("hdlr", concat(new byte[8],
                "vide".getBytes(StandardCharsets.US_ASCII),
                new byte[12]));
        byte[] mdia = box("mdia", concat(mdhd, hdlr,
                minf));
        byte[] tkhd = box("tkhd", concat(new byte[4],
                u32b(0), u32b(0), u32b(1), new byte[52]));
        byte[] trak = box("trak", concat(tkhd, mdia));
        byte[] trex = box("trex", concat(new byte[4],
                u32b(1), u32b(1), u32b(3600), u32b(0),
                u32b(0x02000000)));
        byte[] mvex = box("mvex", trex);
        byte[] moov = box("moov", concat(trak, mvex));
        byte[] ftyp = box("ftyp", "isom".getBytes(
                StandardCharsets.US_ASCII));
        return concat(ftyp, moov);
    }

    private static byte[] fmp4Segment() {
        // tfhd: default-base-is-moof, track 1
        byte[] tfhd = box("tfhd", concat(
                new byte[]{0, 0x02, 0, 0}, u32b(1)));
        byte[] tfdt = box("tfdt", concat(new byte[4],
                u32b(90000)));
        // trun: data-offset + duration/size/flags/cto
        java.io.ByteArrayOutputStream trunBody =
                new java.io.ByteArrayOutputStream();
        byte[] head = {1, 0x00, 0x0f, 0x01};
        trunBody.write(head, 0, 4);
        byte[] cnt = u32b(2);
        trunBody.write(cnt, 0, 4);
        // placeholder data offset, patched below
        trunBody.write(new byte[4], 0, 4);
        // sample 1: dur 3600 size 10 flags key cto 3600
        for (long v : new long[]{3600, 10, 0x02000000,
                3600}) {
            byte[] b = u32b(v);
            trunBody.write(b, 0, 4);
        }
        // sample 2: dur 3600 size 6 flags non-key cto 0
        for (long v : new long[]{3600, 6, 0x01010000,
                0}) {
            byte[] b = u32b(v);
            trunBody.write(b, 0, 4);
        }
        byte[] trun = box("trun", trunBody.toByteArray());
        byte[] traf = box("traf", concat(tfhd, tfdt,
                trun));
        byte[] mfhd = box("mfhd", concat(new byte[4],
                u32b(1)));
        byte[] moof = box("moof", concat(mfhd, traf));
        byte[] mdat = box("mdat", new byte[16]);
        byte[] seg = concat(moof, mdat);
        // data-offset = moof size + mdat header
        int dataOffset = moof.length + 8;
        // locate trun placeholder: search flags pattern
        for (int i = 0; i + 12 < seg.length; i++) {
            if (seg[i] == 1 && seg[i + 1] == 0
                    && seg[i + 2] == 0x0f
                    && seg[i + 3] == 0x01) {
                byte[] b = u32b(dataOffset);
                System.arraycopy(b, 0, seg, i + 8, 4);
                break;
            }
        }
        return seg;
    }

}
