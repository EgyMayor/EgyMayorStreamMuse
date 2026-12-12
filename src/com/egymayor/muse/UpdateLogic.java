package com.egymayor.muse;

/**
 * Pure update-decision logic (no Android), unit-tested by LogicTest.
 *
 * Reliability rules learned from the v0.9.10 -> v0.9.11 miss: the app
 * was already running when the new version was published, the check
 * only ran on cold launch, and a manual check could silently agree
 * with a stale CDN copy. So: re-check on resume when the last check
 * is old, cache-bust every fetch, and never let a stale (older)
 * version file erase a newer version that is already known.
 */
final class UpdateLogic {
    private UpdateLogic() { }

    /** Resume re-check threshold: 15 minutes. */
    static final long RESUME_RECHECK_MS = 15L * 60 * 1000;

    /**
     * Is the remote build newer than the installed one?
     * versionCode is authoritative; versionName is only a fallback
     * when the version file carries no usable code. A remote code
     * lower than installed is never an update (no downgrades), even
     * if its name looks bigger.
     */
    static boolean isNewer(int remoteCode, String remoteName,
                           int currentCode, String currentName) {
        if (remoteCode > 0) return remoteCode > currentCode;
        return compareNames(remoteName, currentName) > 0;
    }

    /** Numeric dotted-name compare: 0.9.11 > 0.9.9, 0.9.10 > 0.9.9. */
    static int compareNames(String a, String b) {
        int[] x = parts(a), y = parts(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xv = i < x.length ? x[i] : 0;
            int yv = i < y.length ? y[i] : 0;
            if (xv != yv) return xv < yv ? -1 : 1;
        }
        return 0;
    }

    private static int[] parts(String name) {
        if (name == null) return new int[0];
        String s = name.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        if (s.isEmpty()) return new int[0];
        String[] tok = s.split("\\.");
        int[] out = new int[tok.length];
        for (int i = 0; i < tok.length; i++) {
            String t = tok[i].replaceAll("[^0-9].*$", "");
            try { out[i] = t.isEmpty() ? 0 : Integer.parseInt(t); }
            catch (NumberFormatException e) { out[i] = 0; }
        }
        return out;
    }

    /** Unique cache-busting URL for one fetch attempt. */
    static String cacheBusted(String base, long nowMs, int attempt) {
        String sep = base.contains("?") ? "&" : "?";
        return base + sep + "t=" + nowMs + "&r=" + attempt;
    }

    /**
     * Should onResume start a fresh check? Yes when no check has run
     * yet in this install/session record, or the last one is older
     * than the threshold. A clock that jumped backwards also counts
     * as stale (the recorded time cannot be trusted).
     */
    static boolean shouldRecheckOnResume(long lastCheckMs, long nowMs) {
        if (lastCheckMs <= 0) return true;
        long age = nowMs - lastCheckMs;
        return age < 0 || age >= RESUME_RECHECK_MS;
    }

    /** Backoff before retry attempt n (1-based retry index). */
    static long retryDelayMs(int retryIndex) {
        if (retryIndex <= 1) return 2000;
        if (retryIndex == 2) return 5000;
        return 12000;
    }

    /** Total fetch attempts: launch/manual both retry transient errors. */
    static int maxAttempts(boolean manual) {
        return manual ? 3 : 3;
    }

    /**
     * A fetched version file may clear the persisted "known update"
     * only when it is at least as new as the known one. An older
     * file is a stale CDN copy and must not unblock the old version.
     */
    static boolean mayClearKnown(int fetchedCode, int knownCode) {
        return knownCode <= 0 || fetchedCode >= knownCode;
    }

    /** One-click flow (other app): Update now -> download % ->
     *  verify -> Android Install prompt, with no extra in-app click.
     *  A button is offered again only after an error/cancel. */
    static boolean autoInstallAfterVerify(boolean verifyOk, boolean hasError) {
        return verifyOk && !hasError;
    }

    static String versionLine(String have, String required) {
        return "You have v" + have + "  ·  Required v" + required;
    }

    /**
     * Fallback installer choice: pin ACTION_VIEW to ONE package so
     * Android never shows the "Open with / Just once / Always"
     * chooser. Prefer the platform/Google package installer; else
     * the first handler; null when there is none. The primary route
     * is the PackageInstaller session API, which has no chooser at
     * all — this is only for boxes with a broken session API.
     */
    static String preferredInstaller(java.util.List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return null;
        String[] known = {"com.android.packageinstaller",
                "com.google.android.packageinstaller",
                "com.android.packageinstaller2"};
        for (String k : known) if (pkgs.contains(k)) return k;
        for (String p : pkgs) if (p != null && p.contains("packageinstaller")) return p;
        return pkgs.get(0);
    }

    /** Pick the newer of two fetched version codes (dual-path fetch). */
    static int newerCode(int a, int b) {
        return Math.max(a, b);
    }
}
