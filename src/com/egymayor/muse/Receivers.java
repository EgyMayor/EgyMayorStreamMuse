package com.egymayor.muse;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Optional background behaviour (both OFF by default):
 *  - Daily list update: inexact alarm -> refresh stale accounts into
 *    SQLite (per-kind TTL, same as the foreground refresh), no UI,
 *    best-effort.
 *  - Boot autostart: launch MainActivity after BOOT_COMPLETED.
 * No WorkManager / exact-alarm permission needed.
 *
 * Exported in the manifest (the system must be able to deliver
 * BOOT_COMPLETED), so any app can send this receiver an explicit
 * intent. Guards, in order: exact action only (null/unknown
 * ignored before any Store/prefs work), the opt-in setting, and
 * for the daily alarm a per-install token extra that only our
 * own PendingIntent carries (a spoofed DAILY broadcast cannot
 * know it; it lives in private prefs, allowBackup=false).
 * BOOT_COMPLETED cannot carry a token (the system sends it),
 * so a spoofed boot can at most re-arm the alarm / launch the
 * app when the user opted into autostart.
 */
public class Receivers extends BroadcastReceiver {
    static final String DAILY_ACTION = "com.egymayor.muse.DAILY";
    private static final String TOKEN_EXTRA = "daily_token";
    private static final String TOKEN_SETTING = "daily_token";
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    // Account-level freshness gate: identical to the
    // foreground refresh (MainActivity.REFRESH_TTL_MS =
    // ttlForKind(0), 6h). Per-stage freshness below uses
    // CacheLogic.ttlForStage, also identical to foreground:
    // live/M3U 6h, movies/series 24h. The old flat 6h stage
    // TTL re-downloaded the whole VOD catalogue on a daily
    // run even when the foreground had refreshed it 12h ago.
    private static final long ACCOUNT_TTL_MS =
            CacheLogic.ttlForKind(0);

    // Pure action classification (host-tested in
    // tests/AuditTest.java).
    static final int ACTION_IGNORE = 0;
    static final int ACTION_BOOT = 1;
    static final int ACTION_DAILY = 2;

    static int actionKind(String action) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(action))
            return ACTION_BOOT;
        if (DAILY_ACTION.equals(action)) return ACTION_DAILY;
        return ACTION_IGNORE;
    }

    /** Pure token check: both sides must be present and
     *  equal. An empty stored token (alarm scheduled by a
     *  pre-token build, prefs cleared) never matches, so
     *  that one fire is skipped; the next launch/boot
     *  re-arms the alarm with a token. */
    static boolean tokenMatches(String stored, String provided) {
        return stored != null && stored.length() >= 16
                && stored.equals(provided);
    }

    private static String dailyToken(Store store) {
        String token = store.setting(TOKEN_SETTING, "");
        if (token == null || token.length() < 16) {
            byte[] raw = new byte[16];
            new java.security.SecureRandom().nextBytes(raw);
            StringBuilder sb = new StringBuilder(32);
            for (byte b : raw)
                sb.append(String.format("%02x", b & 0xff));
            token = sb.toString();
            store.setSetting(TOKEN_SETTING, token);
        }
        return token;
    }

    static boolean schedule(Context ctx, boolean enabled) {
        if (ctx == null) return false;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(
                    Context.ALARM_SERVICE);
            if (am == null) return false;
            Intent intent = new Intent(ctx, Receivers.class)
                    .setAction(DAILY_ACTION);
            if (enabled)
                intent.putExtra(TOKEN_EXTRA,
                        dailyToken(new Store(ctx)));
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 7,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            if (enabled) {
                am.setInexactRepeating(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + DAY_MS,
                        DAY_MS, pi);
            } else {
                am.cancel(pi);
            }
            return true;
        } catch (Exception e) {
            // OEM alarm service quirks must not crash the
            // caller (Settings toggle / boot / launch);
            // false lets the toggle report it.
            return false;
        }
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        int kind = actionKind(intent.getAction());
        if (kind == ACTION_IGNORE) return;
        Store store = new Store(ctx);
        if (kind == ACTION_BOOT) {
            // Each half isolated: a failing alarm re-arm
            // must not eat the autostart, and vice versa.
            try {
                if (store.settingBool("daily_update", false))
                    schedule(ctx, true);
            } catch (Throwable ignored) { }
            try {
                if (store.settingBool("boot_autostart", false)) {
                    Intent i = new Intent(ctx, MainActivity.class)
                            .addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK);
                    // Android 10+ background-activity rules
                    // silently block this on stock builds
                    // (some TV boxes/OEMs allow it, which is
                    // who autostart is for); either way it
                    // must never crash the boot receiver.
                    ctx.startActivity(i);
                }
            } catch (Throwable ignored) { }
            return;
        }
        // Daily background list update: exact action (above),
        // our token, and the opt-in setting, all required.
        if (!tokenMatches(store.setting(TOKEN_SETTING, ""),
                intent.getStringExtra(TOKEN_EXTRA))) return;
        if (!store.settingBool("daily_update", false)) return;
        final PendingResult pending = goAsync();
        Thread worker = new Thread(() -> {
            try {
                Db db = new Db(ctx);
                long now = System.currentTimeMillis();
                java.util.List<Account> stale = new java.util.ArrayList<>();
                for (Account a : store.accounts()) {
                    if (a == null || a.id == null) continue;
                    long updated = db.lastRefresh(a.id);
                    if (updated > 0 && updated <= now
                            && now - updated < ACCOUNT_TTL_MS
                            && db.hasData(a.id))
                        continue; // fresh enough: respect TTL
                    stale.add(a);
                }
                if (stale.isEmpty()) return;
                // All stale servers concurrently (cap 4 in the
                // background), live stage of every server first.
                java.util.concurrent.ExecutorService pool =
                        java.util.concurrent.Executors.newFixedThreadPool(
                                Math.min(4, stale.size()));
                java.util.Map<String, Boolean> okById =
                        new java.util.concurrent.ConcurrentHashMap<>();
                for (Account a : stale) okById.put(a.id, true);
                try {
                    for (int phase = 0; phase < 3; phase++) {
                        final int stageKind = phase;
                        java.util.List<Account> tasks =
                                new java.util.ArrayList<>();
                        for (Account a : stale) {
                            if (a.isM3u() && stageKind > 0) continue;
                            if (db.stageFresh(a.id,
                                    a.isM3u() ? -1 : stageKind,
                                    CacheLogic.ttlForStage(
                                            a.isM3u(), stageKind))
                                    && db.hasData(a.id)) continue;
                            tasks.add(a);
                        }
                        java.util.concurrent.CountDownLatch done =
                                new java.util.concurrent.CountDownLatch(
                                        tasks.size());
                        for (Account a : tasks) {
                            pool.submit(() -> {
                                Db.Writer w = null;
                                try {
                                    w = db.new Writer(a.id,
                                            a.isM3u() ? -1 : stageKind);
                                    if (a.isM3u())
                                        new Api(a).loadM3uInto(w);
                                    else
                                        new Api(a).loadStage(
                                                stageKind, w);
                                    w.commit();
                                    db.markStage(a.id,
                                            a.isM3u() ? -1 : stageKind);
                                } catch (Exception e) {
                                    // Mark failed BEFORE rollback:
                                    // a throwing rollback used to
                                    // leave ok=true, stamping the
                                    // account refreshed after a
                                    // failed stage.
                                    okById.put(a.id, false);
                                    if (w != null) try {
                                        w.rollback();
                                    } catch (Exception ignored) { }
                                } finally {
                                    done.countDown();
                                }
                                return null;
                            });
                        }
                        done.await();
                    }
                } finally {
                    pool.shutdown();
                }
                for (Account a : stale)
                    if (Boolean.TRUE.equals(okById.get(a.id)))
                        db.markRefreshed(a.id);
            } catch (Exception ignored) {
                // Best-effort background work; the next launch or
                // daily run retries whatever is still stale.
            } finally {
                pending.finish();
            }
        }, "daily-refresh");
        try {
            worker.start();
        } catch (Throwable t) {
            pending.finish(); // never leak the async result
        }
    }
}
