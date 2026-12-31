package com.egymayor.muse;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Local crash report + failed-start recovery counter + diagnostics.
 *
 * Privacy rule: the report contains exception CLASSES and stack
 * frames only. Exception messages are stripped because they can
 * embed stream URLs with usernames/passwords. No account names,
 * servers, or settings values that could identify a provider are
 * written either (diagnostics lists counts and fingerprints only).
 *
 * Wiring for MainActivity:
 *   onCreate, before anything risky:
 *       Crash.install(this);
 *       Crash.noteStart(this);
 *       if (Crash.shouldRecover(this)) { offer cache/settings reset }
 *   once the home screen has rendered successfully:
 *       Crash.noteCleanExit(this);
 *   Settings / About: show Crash.lastCrashReport(this) with a
 *   copy button, and Crash.diagnostics(this, store) for support.
 */
final class Crash {
    private static final String PREFS = "crash";
    private static final String KEY_FAILED_STARTS = "failed_starts";
    private static final int MAX_FRAMES = 60;
    private static final int MAX_CAUSES = 5;
    private static boolean installed;

    private Crash() { }

    /** Install the uncaught-exception handler. Idempotent.
     *  Throwable, not Exception: an Error here (missing class
     *  on an old API) must not crash onCreate before the
     *  handler even exists. Same for every catch below. */
    static synchronized void install(Context ctx) {
        if (installed || ctx == null) return;
        installed = true;
        final Context app;
        try { app = ctx.getApplicationContext(); }
        catch (Throwable ignored) { installed = false; return; }
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try { writeReport(app, thread, error); } catch (Throwable ignored) { }
            // Next launch auto-shows the bug report screen.
            try { BugReport.note("crash " + error.getClass().getSimpleName()); }
            catch (Throwable ignored) { }
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    private static void writeReport(Context ctx, Thread thread, Throwable error) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("EgyMayorStreamMuse crash report\n");
        sb.append("time: ").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("version: ").append(version(ctx)).append('\n');
        sb.append("device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" (Android ").append(Build.VERSION.RELEASE)
          .append(", API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("thread: ").append(thread == null ? "?" : thread.getName()).append('\n');
        sb.append("note: exception messages stripped (may contain logins)\n");
        Throwable t = error;
        for (int depth = 0; t != null && depth < MAX_CAUSES; depth++) {
            sb.append(depth == 0 ? "\n" : "\ncaused by: ")
              .append(t.getClass().getName()).append('\n');
            StackTraceElement[] frames = t.getStackTrace();
            int n = Math.min(frames.length, MAX_FRAMES);
            for (int i = 0; i < n; i++) {
                StackTraceElement f = frames[i];
                sb.append("  at ").append(f.getClassName()).append('.')
                  .append(f.getMethodName()).append('(')
                  .append(f.getFileName() == null ? "?" : f.getFileName())
                  .append(':').append(f.getLineNumber()).append(")\n");
            }
            if (frames.length > n)
                sb.append("  ... ").append(frames.length - n).append(" more\n");
            t = t.getCause();
        }
        // Atomic: synced temp file + rename, so a second
        // crash/power cut during this write cannot tear the
        // only crash report. Runs in the dying process:
        // every step guarded, no allocation-heavy helpers.
        File out = new File(ctx.getFilesDir(), "crash.txt");
        File tmp = null;
        try {
            tmp = File.createTempFile("crash-", ".tmp",
                    ctx.getFilesDir());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString()
                        .getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.getFD().sync();
            }
            if (!tmp.renameTo(out)) {
                out.delete();
                if (!tmp.renameTo(out)) tmp.delete();
            }
        } catch (Throwable ignored) {
            if (tmp != null) try { tmp.delete(); }
                    catch (Throwable ignored2) { }
        }
    }

    /** Last crash report text, or "" if none. For copy-to-clipboard UI. */
    static String lastCrashReport(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "crash.txt");
            if (!f.isFile()) return "";
            byte[] data = new byte[(int) Math.min(f.length(), 64 * 1024)];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < data.length
                        && (n = in.read(data, off, data.length - off)) > 0) off += n;
                return new String(data, 0, off, StandardCharsets.UTF_8);
            }
        } catch (Throwable e) {
            return "";
        }
    }

    static void clearCrashReport(Context ctx) {
        try { new File(ctx.getFilesDir(), "crash.txt").delete(); }
        catch (Throwable ignored) { }
    }

    // ---- Two-failed-starts recovery counter ----
    // noteStart() at launch, noteCleanExit() once the UI is up.
    // A crash (or kill) before noteCleanExit leaves the counter
    // raised; two in a row means "offer recovery" (clear catalogue
    // cache / reset settings) instead of crash-looping silently.
    // commit() not apply(): the value must survive an immediate crash.

    static void noteStart(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            sp.edit().putInt(KEY_FAILED_STARTS,
                    sp.getInt(KEY_FAILED_STARTS, 0) + 1).commit();
        } catch (Throwable ignored) { }
    }

    static void noteCleanExit(Context ctx) {
        try {
            prefs(ctx).edit().putInt(KEY_FAILED_STARTS, 0).commit();
        } catch (Throwable ignored) { }
    }

    static boolean shouldRecover(Context ctx) {
        try {
            return prefs(ctx).getInt(KEY_FAILED_STARTS, 0) >= 2;
        } catch (Throwable ignored) { return false; }
    }

    static int failedStarts(Context ctx) {
        try {
            return prefs(ctx).getInt(KEY_FAILED_STARTS, 0);
        } catch (Throwable ignored) { return 0; }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- Diagnostics (support / About screen) ----

    /**
     * Plain-text diagnostics safe to paste into a support message:
     * versions, device, memory, counts and non-sensitive settings.
     * No server, username, password, playlist URL or account name.
     * store may be null.
     */
    static String diagnostics(Context ctx, Store store) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("EgyMayorStreamMuse ").append(version(ctx)).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE)
          .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        Runtime rt = Runtime.getRuntime();
        sb.append("Heap: ").append((rt.totalMemory() - rt.freeMemory()) / 1048576)
          .append(" / ").append(rt.maxMemory() / 1048576).append(" MB\n");
        long posters = Posters.diskCacheBytes();
        sb.append("Posters: mode ").append(Posters.mode())
          .append(", disk cache ")
          .append(posters < 0 ? "not measured" : (posters / 1048576) + " MB")
          .append('\n');
        sb.append("Failed starts: ").append(failedStarts(ctx)).append('\n');
        sb.append("Crash report: ")
          .append(lastCrashReport(ctx).isEmpty() ? "none" : "present").append('\n');
        if (store != null) {
            try {
                java.util.List<Account> accts = store.accounts();
                sb.append("Accounts: ").append(accts.size()).append('\n');
                for (Account a : accts) {
                    sb.append("  ").append(a.isM3u() ? "M3U" : "Xtream")
                      .append(" fp=").append(Store.fingerprint(a)).append('\n');
                }
                sb.append("Favourites: ").append(store.favs.size())
                  .append(", watched: ").append(store.watched.size())
                  .append(", history: ").append(store.history().size()).append('\n');
                // Non-sensitive settings only. Never ua/ext_player_pkg
                // values beyond presence, never anything account-like.
                // Buffer always, normalized: Auto or the
                // exact manual step. Legacy "buffer" key
                // is dead and no longer reported.
                int bufMs = StartLogic.bufferSettingMs(
                        store.setting("buffer_cushion_ms", ""));
                sb.append("buffer: ").append(bufMs > 0
                        ? "manual " + (bufMs / 1000) + "s"
                        : "Auto").append('\n');
                String[] keys = {"decoder",
                        "video_decoder", "sort",
                        "layout", "poster_mode", "audio_lang", "text_lang",
                        "speed", "aspect"};
                for (String k : keys) {
                    String v = store.setting(k, "");
                    if (!v.isEmpty()) sb.append(k).append(": ").append(v).append('\n');
                }
            } catch (Throwable ignored) {
                sb.append("(store details unavailable)\n");
            }
        }
        return sb.toString();
    }

    private static String version(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable e) {
            return "unknown";
        }
    }
}
