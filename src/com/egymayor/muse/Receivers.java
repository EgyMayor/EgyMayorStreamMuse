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
 *    SQLite (respecting the 6h TTL), no UI, best-effort.
 *  - Boot autostart: launch MainActivity after BOOT_COMPLETED.
 * No WorkManager / exact-alarm permission needed.
 */
public class Receivers extends BroadcastReceiver {
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    private static final long TTL_MS = 6L * 60 * 60 * 1000;

    static boolean schedule(Context ctx, boolean enabled) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 7,
                new Intent(ctx, Receivers.class).setAction("com.egymayor.muse.DAILY"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (enabled) {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + DAY_MS, DAY_MS, pi);
        } else {
            am.cancel(pi);
        }
        return true;
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        Store store = new Store(ctx);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            if (store.settingBool("daily_update", false)) schedule(ctx, true);
            if (store.settingBool("boot_autostart", false)) {
                Intent i = new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            }
            return;
        }
        // Daily background list update: exact action only.
        // Exported receiver: any other broadcast must not
        // trigger a catalogue refresh.
        if (!"com.egymayor.muse.DAILY".equals(action)) return;
        if (!store.settingBool("daily_update", false)) return;
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                Db db = new Db(ctx);
                long now = System.currentTimeMillis();
                java.util.List<Account> stale = new java.util.ArrayList<>();
                for (Account a : store.accounts()) {
                    long updated = db.lastRefresh(a.id);
                    if (updated > 0 && updated <= now
                            && now - updated < TTL_MS && db.hasData(a.id))
                        continue; // fresh enough: respect TTL
                    stale.add(a);
                }
                // All stale servers concurrently (cap 4 in the
                // background), live stage of every server first.
                java.util.concurrent.ExecutorService pool =
                        java.util.concurrent.Executors.newFixedThreadPool(
                                Math.min(4, Math.max(1, stale.size())));
                java.util.Map<String, Boolean> okById =
                        new java.util.concurrent.ConcurrentHashMap<>();
                for (Account a : stale) okById.put(a.id, true);
                try {
                    for (int phase = 0; phase < 3; phase++) {
                        final int kind = phase;
                        java.util.List<Account> tasks =
                                new java.util.ArrayList<>();
                        for (Account a : stale) {
                            if (a.isM3u() && kind > 0) continue;
                            if (db.stageFresh(a.id,
                                    a.isM3u() ? -1 : kind, TTL_MS)
                                    && db.hasData(a.id)) continue;
                            tasks.add(a);
                        }
                        java.util.concurrent.CountDownLatch done =
                                new java.util.concurrent.CountDownLatch(
                                        tasks.size());
                        for (Account a : tasks) {
                            pool.submit(() -> {
                                try {
                                    if (a.isM3u()) {
                                        Db.Writer w = db.new Writer(a.id, -1);
                                        try {
                                            new Api(a).loadM3uInto(w);
                                            w.commit();
                                            db.markStage(a.id, -1);
                                        } catch (Exception e) {
                                            w.rollback();
                                            okById.put(a.id, false);
                                        }
                                    } else {
                                        Db.Writer w = db.new Writer(a.id, kind);
                                        try {
                                            new Api(a).loadStage(kind, w);
                                            w.commit();
                                            db.markStage(a.id, kind);
                                        } catch (Exception e) {
                                            w.rollback();
                                            okById.put(a.id, false);
                                        }
                                    }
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
        }, "daily-refresh").start();
    }
}
