package com.egymayor.muse;

/** Pure caching/memory decisions (competitor study 2026-12-13):
 *  TiviMate/OTT refresh guide 12-24h, Smarters per-type freshness;
 *  nobody handled memory trim - that is our opening on 1-2GB boxes. */
final class CacheLogic {
    private CacheLogic() { }
    static final long HOUR = 3600000L;
    /** Live changes often (6h); movies/series barely (24h) - flat 6h
     *  re-imported 300k VOD rows 4x/day for almost no change. */
    static long ttlForKind(int kind) { return kind == 0 ? 6 * HOUR : 24 * HOUR; }
    static long ttlForStage(boolean m3u, int kind) {
        return m3u ? 6 * HOUR : ttlForKind(kind);
    }
    /** Poster memory LRU: heap/8, floor lower on low-RAM boxes. */
    static int posterMemBytes(long heap, boolean lowRam) {
        long floor = (lowRam ? 4 : 8) * 1024L * 1024;
        long cap = (lowRam ? 12 : 24) * 1024L * 1024;
        return (int) Math.max(floor, Math.min(cap, heap / 8));
    }
    /** Poster disk cap by free space: tight when storage is tight,
     *  roomier (less re-download churn) when it is not. */
    static long posterDiskCap(long freeBytes) {
        if (freeBytes < 500L * 1024 * 1024) return 8L * 1024 * 1024;
        if (freeBytes < 2L * 1024 * 1024 * 1024) return 16L * 1024 * 1024;
        return 32L * 1024 * 1024;
    }
    static long posterDiskTrimTo(long cap) { return cap * 3 / 4; }
    /** SQLite page cache KB (negative = KiB) + mmap by RAM class. */
    static int dbCacheKb(boolean lowRam) { return lowRam ? -4000 : -8000; }
    static long dbMmapBytes(boolean lowRam) {
        return (lowRam ? 32 : 64) * 1024L * 1024;
    }
    static int posterPrefetchMax(boolean lowRam) { return lowRam ? 12 : 30; }
    /** Poster URL already in final form: Posters.normalizeUrl
     *  would return it byte-identical (no trim/unescape/scheme
     *  fix, no percent-encoding, no TMDB downgrade), so the
     *  per-row-bind call can skip the StringBuilder copy.
     *  Conservative: anything doubtful returns false and the
     *  full normaliser runs exactly as before. */
    static boolean cleanPosterUrl(String s) {
        if (s == null || !(s.startsWith("http://")
                || s.startsWith("https://"))) return false;
        if (s.contains("image.tmdb.org/t/p/original/")) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()
                        || !isHex(s.charAt(i + 1))
                        || !isHex(s.charAt(i + 2))) return false;
                i += 2;
            } else if (c <= 0x20 || c >= 0x7F
                    || "\"<>\\^`{|}".indexOf(c) >= 0) return false;
        }
        return true;
    }
    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
    }
    // Trim actions for onTrimMemory levels (Android 14+ delivers
    // only UI_HIDDEN and BACKGROUND; compare with >=).
    static final int TRIM_NONE = 0, TRIM_HALF = 1, TRIM_ALL = 2;
    static int trimAction(int level) {
        // Foreground RUNNING_CRITICAL (15) / RUNNING_LOW
        // (10) were ignored: OEM boxes then LMK-killed the
        // process (sudden exit, no crash report). Shed
        // before the kill; selection/scroll untouched.
        // Exact 15 only: UI_HIDDEN (20) fires on fullscreen
        // entry and must stay HALF, never stop preview /
        // clear catalogue caches on every channel open.
        if (level == 15 || level >= 40) return TRIM_ALL;
        if (level >= 10) return TRIM_HALF;
        return TRIM_NONE;
    }
    /** Bounded session caches: evict eldest past cap (episodes/cats
     *  were unbounded HashMaps growing all session). */
    static final int EPISODE_CACHE_MAX = 24;
    static final int CATS_CACHE_MAX = 24;
}
