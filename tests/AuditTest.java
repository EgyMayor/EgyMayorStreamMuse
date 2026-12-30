package com.egymayor.muse;

/**
 * Host tests for the audit-subset guards that LogicTest
 * cannot reach (AdaptiveLoadControl needs Media3,
 * Normalize/Receivers/InstallReceiver need android.jar
 * classes on the classpath -- loading only, no Android
 * runtime: every check below calls a pure decision helper
 * or the Media3 allocator, which runs on the host JVM).
 *
 * Not wired into build.sh / logic-test.yml: the pure-logic
 * gate has no Media3/android jars (fresh clone, CI). Run
 * locally after a build has populated libs/extracted:
 *
 *   export JAVA_HOME=~/workspace/toolchain/jdk-17.0.21.1+2
 *   export PATH=$JAVA_HOME/bin:$PATH
 *   CP=<android-34 android.jar>:<every libs/extracted classes.jar
 *        and libs jar, colon-joined>
 *   rm -rf /tmp/audit-test && mkdir -p /tmp/audit-test
 *   javac -encoding UTF-8 -nowarn -cp "$CP" -d /tmp/audit-test \
 *     build/gen/com/egymayor/muse/R.java \
 *     src/com/egymayor/muse/ (all .java) tests/AuditTest.java
 *   java -cp "/tmp/audit-test:$CP" com.egymayor.muse.AuditTest
 *
 * Exits non-zero if any check fails.
 */
public final class AuditTest {
    private static int passed, failed;

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else { failed++; System.out.println("FAIL: " + name); }
    }

    public static void main(String[] args) {
        adaptive();
        normalize();
        receivers();
        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void adaptive() {
        System.out.println("AdaptiveLoadControl validation");
        // Every shape StartLogic actually produces must pass
        // unchanged: Auto live 30s, manual exact 100s, Auto
        // VOD 2x bank, Quran, preview, resume ladder to 6s.
        check("valid: Auto live 30s",
                AdaptiveLoadControl.validUpdate(
                        StartLogic.adaptiveDurationsMs(
                                30000, true, false, false), 1));
        check("valid: manual exact 100s live+VOD+quran",
                AdaptiveLoadControl.validUpdate(
                        StartLogic.adaptiveDurationsMs(
                                100000, true, false, true), 1)
                && AdaptiveLoadControl.validUpdate(
                        StartLogic.adaptiveDurationsMs(
                                100000, false, false, true), 1)
                && AdaptiveLoadControl.validUpdate(
                        StartLogic.adaptiveDurationsMs(
                                100000, false, true, true), 1));
        check("valid: Auto VOD bank + preview + resume 6s",
                AdaptiveLoadControl.validUpdate(
                        StartLogic.adaptiveDurationsMs(
                                30000, false, false, false), 1)
                && AdaptiveLoadControl.validUpdate(
                        StartLogic.previewBufferDurationsMs(), 1)
                && AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, 400, 6000}, 1));
        check("invalid: null/short/empty durations",
                !AdaptiveLoadControl.validUpdate(null, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[0], 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, 400}, 1));
        check("invalid: zero/negative thresholds + byte cap",
                !AdaptiveLoadControl.validUpdate(
                        new int[]{-1, 30000, 400, 1200}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, -400, 1200}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, 400, -1200}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{0, 0, 0, 0}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, 400, 1200}, 0)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 30000, 400, 1200}, -5));
        check("invalid: cushion past 100s manual ceiling, "
                + "resume/startup past cushion",
                !AdaptiveLoadControl.validUpdate(
                        new int[]{100001, 100001, 400, 1200}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{6000, 6000, 6001, 1200}, 1)
                && !AdaptiveLoadControl.validUpdate(
                        new int[]{6000, 6000, 400, 6001}, 1));
        check("valid: extra elements ignored, min>max uses max",
                AdaptiveLoadControl.validUpdate(
                        new int[]{30000, 12000, 400, 1200, 99}, 1));

        // Constructor + update behaviour on the real class
        // (DefaultAllocator runs on the host JVM).
        AdaptiveLoadControl live = new AdaptiveLoadControl(
                new int[]{30000, 30000, 400, 2500},
                32 * 1024 * 1024, true);
        check("ctor applies valid update exactly",
                live.cushionMs() == 30000
                && live.startupMs() == 400
                && live.rebufferMs() == 2500
                && live.byteCap() == 32 * 1024 * 1024);
        live.update(null, -1);
        live.update(new int[]{100000}, 1);
        live.update(new int[]{100000, 100000, -1, 2500},
                64 * 1024 * 1024);
        check("invalid updates rejected whole, no half-mutation",
                live.cushionMs() == 30000
                && live.startupMs() == 400
                && live.rebufferMs() == 2500
                && live.byteCap() == 32 * 1024 * 1024);
        live.update(new int[]{100000, 100000, 400, 2500},
                64 * 1024 * 1024);
        check("manual 100s exact still applies in place",
                live.cushionMs() == 100000
                && live.byteCap() == 64 * 1024 * 1024);
        AdaptiveLoadControl bad = new AdaptiveLoadControl(
                null, 0, true);
        check("invalid ctor falls back to Auto 30s seed",
                bad.cushionMs() == 30000
                && bad.startupMs() == StartLogic.LIVE_STARTUP_MS
                && bad.rebufferMs() > 0
                && bad.byteCap() > 0);
        AdaptiveLoadControl badVod = new AdaptiveLoadControl(
                new int[]{1}, -1, false);
        check("invalid VOD ctor falls back to Auto VOD seed",
                badVod.cushionMs() == 60000
                && badVod.startupMs() == StartLogic.VOD_STARTUP_MS
                && badVod.byteCap() > 0);
        check("null Parameters guarded",
                !live.shouldContinueLoading(null)
                && !live.shouldStartPlayback(null));
    }

    private static void normalize() {
        System.out.println("Normalize session machine");
        check("off always releases (any session/sdk)",
                Normalize.decide(false, 7, 34, true, 7)
                        == Normalize.DECIDE_RELEASE
                && Normalize.decide(false, -1, 21, false, -1)
                        == Normalize.DECIDE_RELEASE);
        check("on + unknown session ignores, keeps live effect",
                Normalize.decide(true, 0, 34, true, 7)
                        == Normalize.DECIDE_IGNORE
                && Normalize.decide(true, -1, 34, true, 7)
                        == Normalize.DECIDE_IGNORE
                && Normalize.decide(true, 0, 34, false, -1)
                        == Normalize.DECIDE_IGNORE);
        check("Android <9 never creates (28 is the floor)",
                Normalize.decide(true, 7, 27, false, -1)
                        == Normalize.DECIDE_RELEASE
                && Normalize.decide(true, 7, 21, false, -1)
                        == Normalize.DECIDE_RELEASE
                && Normalize.decide(true, 7, 28, false, -1)
                        == Normalize.DECIDE_CREATE);
        check("same session re-enables, new session recreates",
                Normalize.decide(true, 7, 34, true, 7)
                        == Normalize.DECIDE_REENABLE
                && Normalize.decide(true, 8, 34, true, 7)
                        == Normalize.DECIDE_CREATE
                && Normalize.decide(true, 7, 34, false, -1)
                        == Normalize.DECIDE_CREATE);
        check("no effect + no session recorded: create",
                Normalize.decide(true, 7, 34, false, 7)
                        == Normalize.DECIDE_CREATE);
        check("activeOn with no effect is false, never crashes",
                !Normalize.activeOn(7) && !Normalize.activeOn(0)
                && !Normalize.activeOn(-1));
    }

    private static void receivers() {
        System.out.println("Receivers / InstallReceiver gates");
        check("exact actions only, null/unknown ignored",
                Receivers.actionKind(
                        "android.intent.action.BOOT_COMPLETED")
                        == Receivers.ACTION_BOOT
                && Receivers.actionKind("com.egymayor.muse.DAILY")
                        == Receivers.ACTION_DAILY
                && Receivers.actionKind(null)
                        == Receivers.ACTION_IGNORE
                && Receivers.actionKind("")
                        == Receivers.ACTION_IGNORE
                && Receivers.actionKind(
                        "com.egymayor.muse.DAILY ")
                        == Receivers.ACTION_IGNORE
                && Receivers.actionKind(
                        "android.intent.action.BOOT_COMPLETED2")
                        == Receivers.ACTION_IGNORE);
        check("daily token: exact match required",
                Receivers.tokenMatches("0123456789abcdef",
                        "0123456789abcdef")
                && !Receivers.tokenMatches("0123456789abcdef",
                        "0123456789abcde0")
                && !Receivers.tokenMatches("0123456789abcdef",
                        null)
                && !Receivers.tokenMatches(null,
                        "0123456789abcdef")
                && !Receivers.tokenMatches("", "")
                && !Receivers.tokenMatches("short", "short"));
        check("install status exact action only",
                InstallReceiver.accepts(
                        "com.egymayor.muse.INSTALL_STATUS")
                && !InstallReceiver.accepts(null)
                && !InstallReceiver.accepts("")
                && !InstallReceiver.accepts(
                        "com.egymayor.muse.DAILY"));
        check("per-kind TTL: live/M3U 6h, movies/series 24h",
                CacheLogic.ttlForStage(false, 0)
                        == 6 * CacheLogic.HOUR
                && CacheLogic.ttlForStage(true, 1)
                        == 6 * CacheLogic.HOUR
                && CacheLogic.ttlForStage(false, 1)
                        == 24 * CacheLogic.HOUR
                && CacheLogic.ttlForStage(false, 2)
                        == 24 * CacheLogic.HOUR);
    }
}
