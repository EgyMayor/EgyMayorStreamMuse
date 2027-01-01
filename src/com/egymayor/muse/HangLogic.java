package com.egymayor.muse;

/**
 * Pure logic for hang (ANR) detection + shareable bug reports.
 * No Android here so LogicTest can prove it on the JVM.
 *
 * Privacy rule (same as Crash): a bug report is meant to be shared
 * with support, so it must never carry a stream URL, server,
 * username or password. Breadcrumbs are written by our own code
 * with counts/kinds only, and sanitize() is the belt-and-braces
 * pass over anything that reaches the report.
 */
final class HangLogic {
    private HangLogic() { }

    /** Main thread unresponsive this long = a hang worth capturing.
     *  Below Android's 5s ANR dialog, above any normal frame hitch
     *  on a cheap box (list bind / dialog open stay well under). */
    static final long HANG_MS = 8000;
    /** Watchdog heartbeat period. */
    static final long TICK_MS = 1000;
    /** At most one captured hang per this window (a wedged main
     *  thread must not spam the disk every tick). */
    static final long CAPTURE_COOLDOWN_MS = 60_000;
    /** Breadcrumb ring size kept in memory + on disk. */
    static final int MAX_CRUMBS = 120;
    /** Hard cap for one breadcrumb / the whole shared report. */
    static final int MAX_CRUMB_CHARS = 160;
    static final int MAX_REPORT_CHARS = 128 * 1024;
    /** Persistent error log: newest entries kept, old dropped. */
    static final int MAX_ERROR_LOG_CHARS = 96 * 1024;
    static final int MAX_ERROR_ENTRY_CHARS = 4000;

    /** Capture now? elapsed = how long the heartbeat has been
     *  unanswered; lastCaptureAt/cooldown stop repeat captures of
     *  the same wedge. A recovered-then-rehung app captures again. */
    static boolean shouldCapture(long elapsedMs, long nowMs,
                                 long lastCaptureAtMs) {
        if (elapsedMs < HANG_MS) return false;
        return lastCaptureAtMs <= 0
                || nowMs - lastCaptureAtMs >= CAPTURE_COOLDOWN_MS;
    }

    /** Main thread parked in nativePollOnce is idle, not hung:
     *  a heartbeat post would wake it. False 52.3s reports on
     *  Xiaomi/Android 16 had exactly this top frame. */
    static boolean isIdleMain(String topMethod) {
        return topMethod != null
                && topMethod.contains("nativePollOnce");
    }

    /** Watchdog itself did not tick for this long = process was
     *  frozen / device slept (background, screen off), so the
     *  heartbeat gap is not a main-thread hang. A real wedge
     *  leaves the watchdog ticking every TICK_MS. Reset the
     *  baseline instead of capturing. */
    static boolean watchdogWasFrozen(long tickGapMs) {
        return tickGapMs > TICK_MS * 5;
    }

    /** Native alt-engine destroy (IJK) runs off the main
     *  thread: on Ahmed's box it wedged the first catalogue
     *  draw in HardwareRenderer.nSyncAndDrawFrame for 8s
     *  after an alt error + Back (2026-12-31). A new start
     *  (preview or fullscreen, any engine) waits for that
     *  destroy so it never opens a decoder/connection beside
     *  the dying one. Cap was 5s: on a weak box a SW 1080p
     *  IJK destroy outlived it, the next engine opened on
     *  the same surface/decoder/connection, the late
     *  destroy detached it, and EVERY player stayed broken
     *  until exit fullscreen recreated the surface
     *  (Ahmed). Wait 30s: a wedged destroy shows
     *  "finishing previous player", Back still exits. */
    static final long ALT_RELEASE_WAIT_CAP_MS = 30000;
    static boolean altReleaseBlocksStart(boolean pending,
                                         long ageMs) {
        return pending && ageMs < ALT_RELEASE_WAIT_CAP_MS;
    }

    /** Auto-show the error log ONCE per incident, never
     *  many times (Ahmed 2026-12-17): the hang listener
     *  popped it on every capture (60s cooldown, main
     *  thread busy under catalogue/preview load, each
     *  show stopping preview and re-triggering the load),
     *  and the same crash re-showed it on every launch.
     *  key = incident signature (hang code / crash stack
     *  hash); same key again = already shown, stay quiet.
     *  At most one auto-show per process whatever the key.
     *  Settings > Error log always opens it manually. */
    static boolean autoShowErrorLog(String key,
            String lastShownKey, boolean shownThisProcess) {
        if (shownThisProcess) return false;
        if (key == null || key.isEmpty()) return false;
        return !key.equals(lastShownKey);
    }

    /** Auto-show key scoped to the app version: the same
     *  hang/crash on a NEWER build auto-shows once again
     *  (the fix may not have landed), while repeats on
     *  the same build stay quiet. Empty stays empty. */
    static String autoShowKey(String base, int versionCode) {
        if (base == null || base.isEmpty()) return "";
        return base + "@" + versionCode;
    }

    /** Stable signature of a crash report: exception class
     *  + stack frames only (time/device lines excluded, so
     *  the same crash tomorrow hashes the same). */
    static String crashSignature(String report) {
        if (report == null || report.isEmpty()) return "";
        int h = 0;
        for (String line : report.split("\n")) {
            String s = line.trim();
            if (s.startsWith("at ")
                    || s.startsWith("caused by:")
                    || (s.contains("Exception")
                        || s.contains("Error"))
                        && !s.contains(":")) {
                h = h * 31 + s.hashCode();
            }
        }
        return "crash:" + Integer.toString(h & 0x7fffffff, 36);
    }

    /** Strip anything credential-shaped from a line of text:
     *  whole URLs, bare hosts/IPs (incl. "Unable to resolve
     *  host" errors), user:pass@, and key=value secrets.
     *  Stack frames / file names / version numbers must
     *  survive: com.egymayor.muse.MainActivity, X.java:12
     *  and 0.9.107 are not hosts. */
    static String sanitize(String s) {
        if (s == null) return "";
        String out = s;
        // URLs first: http://host/live/user/pass/1.ts must vanish
        // whole, not leave the path (which holds the login).
        out = out.replaceAll("(?i)\\b[a-z][a-z0-9+.-]*://\\S+", "[url]");
        // DNS/connect errors carry the bare host, often quoted:
        // Unable to resolve host "xyz.example.com": ...
        out = out.replaceAll(
                "(?i)(unable to resolve host|failed to connect to"
                        + "|could not resolve host|unknown host)"
                        + "\\s+(\"[^\"]*\"|'[^']*'|\\S+)",
                "$1 [host]");
        // Bare IPv4, with optional port/path: 1.2.3.4:8080/u/p
        out = out.replaceAll(
                "\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?(?:/\\S*)?",
                "[host]");
        // Bare dotted host with a path (any TLD): the path
        // holds the login, so the whole thing goes.
        out = out.replaceAll(
                "(?i)\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}(?::\\d{1,5})?/\\S+",
                "[url]");
        // Bare host with a known TLD, no path: xyz.example.com
        // (TLD list excludes java/txt/json/apk/ts/... so stack
        // frames and file names are untouched).
        out = out.replaceAll(
                "(?i)\\b(?:[a-z0-9-]+\\.)+(?:com|net|org|io|tv|me|info"
                        + "|biz|xyz|top|site|online|store|shop|live"
                        + "|stream|cloud|app|dev|co|cc|gg|ws|bz|mn"
                        + "|asia|club|vip|pro|mobi|name|host|website"
                        + "|space|fun|life|world|today|network|digital"
                        + "|media|zone|group|company|systems|technology"
                        + "|solutions|services|international|global|one"
                        + "|link|click|download|uk|de|fr|nl|ru|su|pw"
                        + "|eg|sa|ae|qa|kw|om|bh|jo|lb|ma|dz|tn|iq|ye|ps|sy|sd|ly)"
                        // Not java.net.UnknownHostException: a TLD
                        // followed by .label is a class name.
                        + "\\b(?!\\.[a-zA-Z])(?::\\d{1,5})?",
                "[host]");
        // Bare host/path with credentials, e.g. example.com:8080/u/p
        out = out.replaceAll("(?i)\\b[\\w.-]+:\\d{2,5}/\\S+", "[url]");
        // Single-label host + Xtream path: myserver/live/u/p/1.ts
        out = out.replaceAll(
                "(?i)\\b[\\w.-]+/(?:live|movie|series)/\\S+", "[url]");
        // key=value / key: value secrets (host/server/url too:
        // their values are the provider address itself)
        out = out.replaceAll(
                "(?i)\\b(password|passwd|pass|pwd|username|user|token|api_key|apikey|host|server|url|m3u|playlist)\\s*[:=]\\s*\\S+",
                "$1=[hidden]");
        out = out.replaceAll("(?i)\\bbearer\\s+\\S+", "bearer [hidden]");
        // user:pass@host leftovers
        out = out.replaceAll("\\S+:\\S+@", "[hidden]@");
        return out;
    }

    /** One breadcrumb: sanitized, single line, length-capped. */
    static String crumb(String s) {
        String out = sanitize(s == null ? "" : s)
                .replace('\n', ' ').replace('\r', ' ').trim();
        if (out.length() > MAX_CRUMB_CHARS)
            out = out.substring(0, MAX_CRUMB_CHARS - 1) + "…";
        return out;
    }

    /** Keep only the newest MAX_CRUMBS lines of a crumb log. */
    static String trimCrumbs(String log) {
        if (log == null || log.isEmpty()) return "";
        String[] lines = log.split("\n");
        if (lines.length <= MAX_CRUMBS) return log;
        StringBuilder sb = new StringBuilder();
        for (int i = lines.length - MAX_CRUMBS; i < lines.length; i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /** Cap a report for sharing (WhatsApp/email friendly); the
     *  head (summary + hang stack) is kept, tail is cut. */
    static String capReport(String report) {
        if (report == null) return "";
        if (report.length() <= MAX_REPORT_CHARS) return report;
        return report.substring(0, MAX_REPORT_CHARS)
                + "\n…[report truncated]\n";
    }

    /** One persistent error-log entry. Full cause kept (the
     *  160-char breadcrumb cut it), URLs/secrets stripped. */
    static String errorEntry(String stamp, String category,
                             String details) {
        String head = "[" + (stamp == null ? "?" : stamp) + "] "
                + sanitize(category == null || category.trim().isEmpty()
                        ? "Error" : category.trim());
        String body = sanitize(details == null ? "" : details)
                .replace("\r", "").trim();
        String out = body.isEmpty() ? head : head + "\n" + body;
        if (out.length() > MAX_ERROR_ENTRY_CHARS)
            out = out.substring(0, MAX_ERROR_ENTRY_CHARS - 1) + "…";
        return out + "\n\n";
    }

    /** Keep newest complete entries within the log cap. */
    static String trimErrorLog(String log) {
        if (log == null || log.isEmpty()) return "";
        if (log.length() <= MAX_ERROR_LOG_CHARS) return log;
        String tail = log.substring(log.length()
                - MAX_ERROR_LOG_CHARS);
        int cut = tail.indexOf("\n\n[");
        return cut >= 0 ? tail.substring(cut + 2) : tail;
    }

    /** Display/share newest first; storage stays chronological. */
    static String newestErrorsFirst(String log) {
        if (log == null || log.trim().isEmpty()) return "";
        String[] entries = log.trim().split("\n\n(?=\\[)");
        StringBuilder sb = new StringBuilder(log.length());
        for (int i = entries.length - 1; i >= 0; i--)
            sb.append(entries[i].trim()).append("\n\n");
        return sb.toString();
    }

    /** Safe share-file name from a yyyy-MM-dd HH:mm:ss stamp. */
    static String reportFileName(String stamp) {
        String safe = stamp == null ? ""
                : stamp.replaceAll("[^0-9A-Za-z]+", "-")
                       .replaceAll("^-+|-+$", "");
        return "EgyMayorStreamMuse-error-log"
                + (safe.isEmpty() ? "" : "-" + safe) + ".txt";
    }

    /** Human hang duration, seconds with one decimal (Ahmed: s). */
    static String formatHang(long ms) {
        if (ms < 0) ms = 0;
        long tenths = (ms + 50) / 100;
        return (tenths / 10) + "." + (tenths % 10) + "s";
    }
}
