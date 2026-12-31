package com.egymayor.muse;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * Hang watchdog + breadcrumbs + persistent error log +
 * one shareable report (Settings > Error log).
 *
 * Watchdog: a daemon thread posts a heartbeat to the main looper
 * every second. If the main thread does not answer for
 * HangLogic.HANG_MS, the watchdog (not the wedged thread) captures
 * every thread's stack to hang.txt, so the report exists even if
 * the app then has to be force-stopped. When the main thread
 * recovers, the foreground activity is told and shows the report
 * screen automatically; if it never recovers, the next launch
 * shows it (unseen flag). Same for a crash report.
 *
 * Breadcrumbs: short, credential-free notes (screen/tab/kind/
 * counts only — never names, servers or URLs) kept in a ring and
 * appended to a file on a background thread, rotated per process
 * so the previous session's last actions survive a hang/kill.
 *
 * Privacy: HangLogic.sanitize() runs over every breadcrumb and
 * the assembled report; stack frames carry class/method/line
 * only, exception messages are never included (see Crash).
 */
final class BugReport {
    private BugReport() { }

    interface Listener { void onHangRecovered(String summary); }

    private static Context app;
    private static volatile long lastAckMs;
    private static volatile long lastCaptureAtMs;
    private static volatile boolean capturePendingNotify;
    private static volatile String lastSummary = "";
    private static volatile Listener listener;
    private static boolean installed;
    private static volatile String ctxScreen = "?", ctxWork = "?",
            ctxPlayer = "none", ctxBefore = "";

    private static final ArrayDeque<String> crumbs = new ArrayDeque<>();
    private static final ArrayDeque<String> timings = new ArrayDeque<>();
    private static final java.util.concurrent.ExecutorService crumbIo =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "breadcrumbs");
                t.setDaemon(true);
                return t;
            });

    // ---- Install / watchdog ----

    static synchronized void install(Context ctx) {
        if (installed || ctx == null) return;
        installed = true;
        app = ctx.getApplicationContext();
        rotateCrumbs();
        lastAckMs = System.currentTimeMillis();
        Handler main = new Handler(Looper.getMainLooper());
        Runnable ack = () -> lastAckMs = System.currentTimeMillis();
        Thread watchdog = new Thread(() -> {
            long lastTickMs = System.currentTimeMillis();
            while (true) {
                try { Thread.sleep(HangLogic.TICK_MS); }
                catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                long tickGap = now - lastTickMs;
                lastTickMs = now;
                if (HangLogic.watchdogWasFrozen(tickGap)) {
                    // Process frozen / device slept: heartbeat gap
                    // is not a hang. Re-baseline, capture nothing,
                    // and do not auto-show any old report.
                    lastAckMs = now;
                    capturePendingNotify = false;
                    main.post(ack);
                    continue;
                }
                main.post(ack);
                long elapsed = now - lastAckMs;
                if (HangLogic.shouldCapture(elapsed, now,
                        lastCaptureAtMs)) {
                    // Only a real capture may auto-show a report;
                    // an idle main thread captures nothing.
                    if (captureHang(elapsed)) {
                        lastCaptureAtMs = now;
                        capturePendingNotify = true; // auto-show once
                    } else {
                        lastAckMs = now;
                        capturePendingNotify = false;
                    }
                } else if (capturePendingNotify
                        && elapsed < HangLogic.TICK_MS * 2) {
                    // Main thread answered again: show the report
                    // automatically, once, on the foreground screen.
                    capturePendingNotify = false;
                    Listener l = listener;
                    if (l != null) {
                        String summary = lastSummary;
                        main.post(() -> l.onHangRecovered(summary));
                    }
                }
            }
        }, "hang-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        note("app start");
    }

    static void setListener(Listener l) { listener = l; }
    /** Current screen/work for diagnostic header (photo format). */
    static void setContext(String screen, String work, String player) {
        ctxBefore = "screen=" + ctxScreen + " work=" + ctxWork
                + " player=" + ctxPlayer;
        if (screen != null) ctxScreen = screen;
        if (work != null) ctxWork = work;
        if (player != null) ctxPlayer = player;
    }
    static void clearListener(Listener l) {
        if (listener == l) listener = null;
    }

    /** @return true only if a hang report was actually captured. */
    private static boolean captureHang(long elapsedMs) {
        try {
            Thread mainThread = Looper.getMainLooper().getThread();
            Map<Thread, StackTraceElement[]> all =
                    Thread.getAllStackTraces();
            StackTraceElement[] mainStack = all.get(mainThread);
            // Idle main thread is not a hang (false 52s reports).
            if (mainStack != null && mainStack.length > 0
                    && HangLogic.isIdleMain(
                            mainStack[0].getMethodName()))
                return false;
            String top = topFrame(mainStack);
            String code = codeFor(mainStack);
            String stamp = stamp();
            lastSummary = "HANG " + code + " duration="
                    + HangLogic.formatHang(elapsedMs)
                    + " screen=" + ctxScreen + "\n" + stamp
                    + " work=" + ctxWork + " player=" + ctxPlayer
                    + "\nBefore it: " + ctxBefore + "\n" + top;
            StringBuilder sb = new StringBuilder(8192);
            sb.append("Hang report\n");
            sb.append(stamp).append(" Hang duration=")
              .append(HangLogic.formatHang(elapsedMs))
              .append(" screen=").append(ctxScreen).append('\n');
            sb.append("work=").append(ctxWork)
              .append(" player=").append(ctxPlayer).append('\n');
            sb.append("Before it: ").append(ctxBefore).append('\n');
            sb.append("code: ").append(code).append('\n');
            sb.append("time: ").append(stamp).append('\n');
            sb.append("main thread unresponsive: ")
              .append(HangLogic.formatHang(elapsedMs)).append('\n');
            sb.append("top: ").append(top).append('\n');
            sb.append("\n-- main thread --\n");
            appendStack(sb, mainStack);
            int others = 0;
            for (Map.Entry<Thread, StackTraceElement[]> e
                    : all.entrySet()) {
                if (e.getKey() == mainThread || others >= 24) continue;
                others++;
                sb.append("\n-- ").append(e.getKey().getName())
                  .append(" (").append(e.getKey().getState())
                  .append(") --\n");
                appendStack(sb, e.getValue());
            }
            sb.append("\n-- slow loads --\n").append(timingLog());
            sb.append("\n-- last actions --\n")
              .append(crumbLog());
            writeFile(new File(app.getFilesDir(), "hang.txt"),
                    HangLogic.sanitize(sb.toString()));
            prefs().edit()
                    .putBoolean("hang_unseen", true)
                    .putString("hang_code", code)
                    .putString("hang_summary", lastSummary)
                    .putInt("hang_count",
                            prefs().getInt("hang_count", 0) + 1)
                    .apply();
            note("hang captured " + code);
            return true;
        } catch (Throwable ignored) {
            // The watchdog must never die or worsen a hang.
            return false;
        }
    }

    private static void appendStack(StringBuilder sb,
                                    StackTraceElement[] frames) {
        if (frames == null) { sb.append("  (no stack)\n"); return; }
        int n = Math.min(frames.length, 40);
        for (int i = 0; i < n; i++) {
            StackTraceElement f = frames[i];
            sb.append("  at ").append(f.getClassName()).append('.')
              .append(f.getMethodName()).append('(')
              .append(f.getFileName() == null ? "?" : f.getFileName())
              .append(':').append(f.getLineNumber()).append(")\n");
        }
        if (frames.length > n)
            sb.append("  ... ").append(frames.length - n).append(" more\n");
    }

    /** First frame in our own code, short form for the photo screen. */
    static String topFrame(StackTraceElement[] frames) {
        if (frames != null)
            for (StackTraceElement f : frames)
                if (f.getClassName().startsWith("com.egymayor.muse."))
                    return f.getClassName().substring(
                            "com.egymayor.muse.".length())
                            + "." + f.getMethodName()
                            + ":" + f.getLineNumber();
        return frames != null && frames.length > 0
                ? frames[0].getClassName() + "."
                        + frames[0].getMethodName()
                : "unknown";
    }

    /** Short stable code for a hang site: same stack = same code,
     *  so Ahmed can read it off a photo and we can match reports. */
    static String codeFor(StackTraceElement[] frames) {
        int h = 0;
        if (frames != null) {
            int n = 0;
            for (StackTraceElement f : frames) {
                if (!f.getClassName().startsWith("com.egymayor.muse."))
                    continue;
                h = h * 31 + f.getClassName().hashCode();
                h = h * 31 + f.getMethodName().hashCode();
                h = h * 31 + f.getLineNumber();
                if (++n >= 4) break;
            }
        }
        String s = Integer.toString(h & 0x7fffffff, 36)
                .toUpperCase(Locale.US);
        while (s.length() < 6) s = "0" + s;
        return "H-" + s.substring(s.length() - 6);
    }

    /** Slow-operation timing for diagnostic report (seconds).
     *  Only >=0.3s kept, last 20, no names/queries/URLs. */
    static void timing(String what, long ms, long count) {
        if (ms < 300) return;
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date()) + " " + what + " "
                + HangLogic.formatHang(ms) + " count=" + count
                + " screen=" + ctxScreen;
        synchronized (timings) {
            timings.addLast(line);
            while (timings.size() > 20) timings.removeFirst();
            if (app != null) {
                StringBuilder keep = new StringBuilder();
                for (String t : timings) keep.append(t).append('\n');
                prefs().edit().putString("slow_loads", keep.toString()).apply();
            }
        }
        note("slow " + what + " " + HangLogic.formatHang(ms));
    }
    static String timingLog() {
        StringBuilder sb = new StringBuilder();
        synchronized (timings) {
            for (String t : timings) sb.append(t).append('\n');
        }
        if (sb.length() == 0 && app != null) {
            String saved = prefs().getString("slow_loads", "");
            if (saved != null && !saved.isEmpty())
                return saved + "(previous session)\n";
        }
        return sb.length() == 0 ? "(none >=0.3s)\n" : sb.toString();
    }

    // ---- Breadcrumbs ----

    /** Record a credential-free action note. Cheap, never blocks:
     *  memory ring now, file append on a background thread. */
    static void note(String what) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date()) + " " + HangLogic.crumb(what);
        synchronized (crumbs) {
            crumbs.addLast(line);
            while (crumbs.size() > HangLogic.MAX_CRUMBS)
                crumbs.removeFirst();
        }
        if (app == null) return;
        crumbIo.execute(() -> {
            try {
                File f = new File(app.getFilesDir(), "breadcrumbs.txt");
                try (FileOutputStream out =
                             new FileOutputStream(f, true)) {
                    out.write((line + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                }
                if (f.length() > 32 * 1024)
                    writeFile(f, HangLogic.trimCrumbs(readFile(f)));
            } catch (Exception ignored) { }
        });
    }

    // ---- Persistent error log (Settings > Error log) ----

    /** Record one real error with its full cause. Playback,
     *  preview, catalogue and Quran failures all land here;
     *  breadcrumbs alone cut causes at 160 chars and rotated
     *  away, so Ahmed could not show WHY playback died.
     *  Sanitized: no stream URL, username or password.
     *  Queued on the breadcrumb thread: never blocks playback,
     *  and flushLogWrites() before reading keeps order. */
    static void error(String category, String details) {
        if (app == null) return;
        String entry = HangLogic.errorEntry(stamp(), category,
                details);
        crumbIo.execute(() -> {
            try {
                File f = new File(app.getFilesDir(), "errors.txt");
                try (FileOutputStream out =
                             new FileOutputStream(f, true)) {
                    out.write(entry.getBytes(StandardCharsets.UTF_8));
                }
                if (f.length() > HangLogic.MAX_ERROR_LOG_CHARS)
                    writeFile(f, HangLogic.trimErrorLog(
                            readFile(f, HangLogic.MAX_ERROR_LOG_CHARS
                                    + HangLogic.MAX_ERROR_ENTRY_CHARS)));
            } catch (Exception ignored) { }
        });
        note("error " + category);
    }

    /** Wait (briefly) for queued error/breadcrumb writes so
     *  opening the log right after a failure shows it. */
    static void flushLogWrites() {
        try {
            crumbIo.submit(() -> { })
                    .get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }

    /** Newest errors first, or a plain empty line. */
    static String errorLogText(Context ctx) {
        flushLogWrites();
        String log = HangLogic.newestErrorsFirst(
                HangLogic.trimErrorLog(readFile(
                new File(ctx.getFilesDir(), "errors.txt"),
                HangLogic.MAX_ERROR_LOG_CHARS
                        + HangLogic.MAX_ERROR_ENTRY_CHARS)));
        return log.isEmpty() ? "No errors recorded yet.\n" : log;
    }

    static void clearErrorLog(Context ctx) {
        // Queued with the writes: a just-recorded error must
        // not resurrect the log after Delete.
        Context appCtx = ctx.getApplicationContext();
        crumbIo.execute(() -> {
            try {
                new File(appCtx.getFilesDir(), "errors.txt").delete();
            } catch (Exception ignored) { }
        });
    }

    private static void rotateCrumbs() {
        try {
            File cur = new File(app.getFilesDir(), "breadcrumbs.txt");
            File prev = new File(app.getFilesDir(),
                    "breadcrumbs.prev.txt");
            if (prev.exists()) prev.delete();
            if (cur.exists()) cur.renameTo(prev);
        } catch (Exception ignored) { }
    }

    static String crumbLog() {
        StringBuilder sb = new StringBuilder();
        synchronized (crumbs) {
            for (String c : crumbs) sb.append(c).append('\n');
        }
        return sb.toString();
    }

    // ---- Unseen hang/crash (auto-show on next launch) ----

    // One auto-show per process, once per incident signature
    // (HangLogic.autoShowErrorLog): repeated hangs / the
    // same crash on every launch must not pop the error
    // log many times. Manual Settings open always works.
    private static volatile boolean autoShownThisProcess;

    private static int versionCode(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0)
                    .versionCode;
        } catch (Throwable ignored) { return 0; }
    }

    // Keys include versionCode (HangLogic.autoShowKey): the
    // same hang/crash on a newer build auto-shows once more,
    // repeats on the same build stay quiet. Old stored keys
    // without "@code" cannot spuriously re-show: hang needs
    // hang_unseen, crash needs a file newer than seen-at.
    private static String hangKey(Context ctx) {
        String code = ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE).getString("hang_code", "");
        return HangLogic.autoShowKey(
                code == null || code.isEmpty() ? "hang:unknown"
                        : "hang:" + code,
                versionCode(ctx));
    }

    private static String crashKey(Context ctx) {
        return HangLogic.autoShowKey(HangLogic.crashSignature(
                Crash.lastCrashReport(ctx)), versionCode(ctx));
    }

    static boolean hasUnseenHang(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE);
        return sp.getBoolean("hang_unseen", false)
                && HangLogic.autoShowErrorLog(hangKey(ctx),
                        sp.getString("last_hang_key", ""),
                        autoShownThisProcess);
    }

    static boolean hasUnseenCrash(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE);
        File f = new File(ctx.getFilesDir(), "crash.txt");
        return f.isFile()
                && f.lastModified() > sp.getLong("crash_seen_at", 0)
                && HangLogic.autoShowErrorLog(crashKey(ctx),
                        sp.getString("last_crash_key", ""),
                        autoShownThisProcess);
    }

    /** Claim the one auto-show for an unseen hang/crash.
     *  False = already shown (this process or same
     *  incident before): caller must not pop the log. */
    static boolean claimAutoShow(Context ctx) {
        if (!hasUnseenHang(ctx) && !hasUnseenCrash(ctx))
            return false;
        autoShownThisProcess = true;
        markSeen(ctx);
        return true;
    }

    static void markSeen(Context ctx) {
        autoShownThisProcess = true;
        SharedPreferences sp = ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE);
        SharedPreferences.Editor e = sp.edit()
                .putBoolean("hang_unseen", false)
                .putLong("crash_seen_at", System.currentTimeMillis());
        if (sp.getBoolean("hang_unseen", false))
            e.putString("last_hang_key", hangKey(ctx));
        String ck = crashKey(ctx);
        if (!ck.isEmpty()) e.putString("last_crash_key", ck);
        e.commit();
    }

    static String hangSummary(Context ctx) {
        String s = ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE).getString("hang_summary", "");
        return s == null ? "" : s;
    }

    static int hangCount(Context ctx) {
        return ctx.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE).getInt("hang_count", 0);
    }

    static String lastHangReport(Context ctx) {
        return readFile(new File(ctx.getFilesDir(), "hang.txt"));
    }

    static void clearHangReport(Context ctx) {
        try { new File(ctx.getFilesDir(), "hang.txt").delete(); }
        catch (Exception ignored) { }
        markSeen(ctx);
    }

    private static SharedPreferences prefs() {
        return app.getSharedPreferences("bugreport",
                Context.MODE_PRIVATE);
    }

    // ---- Full shareable report ----

    /**
     * One short summary (photo/QR) + the full report text.
     * extra = caller diagnostics lines (catalogue/storage counts).
     * Call off the UI thread (reads files, counts accounts).
     */
    static String summary(Context ctx, Store store) {
        flushLogWrites();
        String hang = hangSummary(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("EgyMayorStreamMuse v").append(versionName(ctx));
        if (!hang.isEmpty()) sb.append('\n').append(hang);
        else if (hasUnseenCrash(ctx)
                || !Crash.lastCrashReport(ctx).isEmpty())
            sb.append("\nCRASH report saved");
        else sb.append("\nNo hang/crash captured");
        String errors = readFile(new File(ctx.getFilesDir(),
                "errors.txt"), HangLogic.MAX_ERROR_LOG_CHARS);
        int errorCount = 0;
        for (String line : errors.split("\n"))
            if (line.startsWith("[")) errorCount++;
        sb.append("\nErrors recorded: ").append(errorCount);
        String exit = lastExitInfo(ctx);
        if (!exit.isEmpty()) sb.append('\n').append(exit);
        sb.append('\n').append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" · Android ")
          .append(Build.VERSION.RELEASE);
        if (store != null) {
            try {
                sb.append(" · ").append(store.accounts().size())
                  .append(" accounts");
            } catch (Exception ignored) { }
        }
        sb.append("\nShare: Settings > Error log");
        return HangLogic.sanitize(sb.toString());
    }

    /** Why the previous process died (API 30+): ANR vs
     *  low-memory kill vs native/Java crash. Sudden exit
     *  to launcher left no crash.txt and no cause; this
     *  names it in the next error-log photo. Guarded
     *  Throwable: OEM ActivityManager quirks must not
     *  break the report itself. */
    private static String lastExitInfo(Context ctx) {
        if (Build.VERSION.SDK_INT < 30) return "";
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                    ctx.getSystemService(
                            Context.ACTIVITY_SERVICE);
            if (am == null) return "";
            java.util.List<android.app
                    .ApplicationExitInfo> list =
                    am.getHistoricalProcessExitReasons(
                            ctx.getPackageName(), 0, 1);
            if (list == null || list.isEmpty()) return "";
            android.app.ApplicationExitInfo e = list.get(0);
            return "Last exit: reason=" + e.getReason()
                    + " status=" + e.getStatus()
                    + " importance=" + e.getImportance()
                    + " at " + new SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", Locale.US)
                            .format(new Date(
                                    e.getTimestamp()));
        } catch (Throwable t) {
            return "";
        }
    }

    static String fullReport(Context ctx, Store store, String extra) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append("Error log\n");
        sb.append("time: ").append(stamp()).append('\n');
        sb.append(summary(ctx, store)).append("\n\n");
        sb.append("-- errors (newest first) --\n");
        sb.append(errorLogText(ctx));
        sb.append("-- diagnostics --\n");
        sb.append(Crash.diagnostics(ctx, store));
        if (extra != null && !extra.isEmpty())
            sb.append(extra).append('\n');
        sb.append("Hangs captured: ").append(hangCount(ctx))
          .append('\n');
        String hang = lastHangReport(ctx);
        if (!hang.isEmpty())
            sb.append("\n-- hang --\n").append(hang);
        String crash = Crash.lastCrashReport(ctx);
        if (!crash.isEmpty())
            sb.append("\n-- crash --\n").append(crash);
        sb.append("\n-- slow loads (>=0.3s) --\n").append(timingLog());
        sb.append("\n-- last actions (this session) --\n")
          .append(crumbLog());
        String prev = readFile(new File(ctx.getFilesDir(),
                "breadcrumbs.prev.txt"));
        if (!prev.isEmpty())
            sb.append("\n-- last actions (previous session) --\n")
              .append(HangLogic.trimCrumbs(prev));
        sb.append("\nNo server, username, password or stream URL "
                + "is included in this report.\n");
        return HangLogic.capReport(HangLogic.sanitize(sb.toString()));
    }

    /** Share the report as a .txt file (WhatsApp/email friendly),
     *  falling back to plain text when no file provider/app. */
    static void share(Activity act, String report, String summary) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT,
                "EgyMayorStreamMuse error log");
        i.putExtra(Intent.EXTRA_TEXT, summary);
        try {
            File dir = new File(act.getCacheDir(), "bugreport");
            dir.mkdirs();
            File f = new File(dir,
                    HangLogic.reportFileName(stamp()));
            writeFile(f, report);
            Uri uri = CacheFileProvider.uriForFile(act, f);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            // ClipData carries the read grant through the
            // chooser to the receiving app (EXTRA_STREAM +
            // flag alone loses it on Android 11+ / OEMs).
            i.setClipData(ClipData.newUri(
                    act.getContentResolver(), "error log", uri));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            i.putExtra(Intent.EXTRA_TEXT, report);
        }
        try {
            Intent chooser = Intent.createChooser(i,
                    "Share error log");
            if (i.getClipData() != null) {
                chooser.setClipData(i.getClipData());
                chooser.addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            act.startActivity(chooser);
        } catch (Exception e) {
            android.widget.Toast.makeText(act, "No app to share with",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** QR bitmap of the short summary, white quiet zone included.
     *  Null when the summary somehow exceeds QR capacity. */

    // ---- Small helpers ----

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
    }

    private static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) { return "?"; }
    }

    private static String readFile(File f) {
        return readFile(f, 64 * 1024);
    }

    private static String readFile(File f, int maxBytes) {
        try {
            if (!f.isFile()) return "";
            byte[] data = new byte[(int) Math.min(f.length(),
                    maxBytes)];
            try (FileInputStream in = new FileInputStream(f)) {
                // Newest tail, not the oldest head: a log over
                // its cap must keep the latest errors.
                long skip = f.length() - data.length;
                while (skip > 0) {
                    long skipped = in.skip(skip);
                    if (skipped <= 0) break;
                    skip -= skipped;
                }
                int off = 0, n;
                while (off < data.length
                        && (n = in.read(data, off,
                                data.length - off)) > 0) off += n;
                return new String(data, 0, off,
                        StandardCharsets.UTF_8);
            }
        } catch (Exception e) { return ""; }
    }

    /** Atomic write: unique temp file in the same directory,
     *  fsync, rename over the target. A crash/power cut mid-
     *  write leaves the previous complete report, never a
     *  torn half-report as the only copy. */
    private static void writeFile(File f, String text) {
        File tmp = null;
        try {
            File dir = f.getParentFile();
            if (dir != null) dir.mkdirs();
            tmp = File.createTempFile("muse-", ".tmp", dir);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                // Some filesystems refuse rename-over: fall
                // back to replace, still from the synced tmp.
                f.delete();
                if (!tmp.renameTo(f)) tmp.delete();
            }
        } catch (Exception ignored) {
            if (tmp != null) try { tmp.delete(); }
                    catch (Exception ignored2) { }
        }
    }
}
