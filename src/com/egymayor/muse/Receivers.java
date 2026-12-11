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

    static void schedule(Context ctx, boolean enabled) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 7,
                new Intent(ctx, Receivers.class).setAction("com.egymayor.muse.DAILY"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (enabled) {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + DAY_MS, DAY_MS, pi);
        } else {
            am.cancel(pi);
        }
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
        // Daily background list update.
        if (!store.settingBool("daily_update", false)) return;
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                Db db = new Db(ctx);
                long now = System.currentTimeMillis();
                for (Account a : store.accounts()) {
                    long updated = db.lastRefresh(a.id);
                    if (updated > 0 && updated <= now && now - updated < TTL_MS && db.hasData(a.id))
                        continue; // fresh enough: respect TTL
                    boolean ok = true;
                    if (a.isM3u()) {
                        Db.Writer w = db.new Writer(a.id, -1);
                        try { new Api(a).loadM3uInto(w); w.commit(); }
                        catch (Exception e) { w.rollback(); ok = false; }
                    } else {
                        for (int kind = 0; kind < 3; kind++) {
                            Db.Writer w = db.new Writer(a.id, kind);
                            try { new Api(a).loadStage(kind, w); w.commit(); }
                            catch (Exception e) {
                                w.rollback(); ok = false;
                                if (kind == 0) break;
                            }
                        }
                    }
                    if (ok) db.markRefreshed(a.id);
                }
            } catch (Exception ignored) {
            } finally {
                pending.finish();
            }
        }, "daily-refresh").start();
    }
}
