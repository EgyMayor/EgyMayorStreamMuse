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
    // Trim actions for onTrimMemory levels (Android 14+ delivers
    // only UI_HIDDEN and BACKGROUND; compare with >=).
    static final int TRIM_NONE = 0, TRIM_HALF = 1, TRIM_ALL = 2;
    static int trimAction(int level) {
        if (level >= 40) return TRIM_ALL;   // BACKGROUND and worse
        if (level >= 20) return TRIM_HALF;  // UI_HIDDEN / RUNNING_LOW
        return TRIM_NONE;
    }
    /** Bounded session caches: evict eldest past cap (episodes/cats
     *  were unbounded HashMaps growing all session). */
    static final int EPISODE_CACHE_MAX = 24;
    static final int CATS_CACHE_MAX = 24;
}
