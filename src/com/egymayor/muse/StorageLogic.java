package com.egymayor.muse;

/**
 * Pure storage-size decisions (no Android): URL prefix compaction
 * for the catalogue DB and poster-cache caps.
 *
 * Why: at ~400k catalogue rows every repeated byte is ~0.4 MB.
 * The TMDB poster prefix alone (32 chars on ~300k rows) was ~10 MB
 * of the 206 MB Ahmed saw; "https://" on every other row is the
 * same again. Stored values use a 1-char control-code prefix;
 * expand() restores the exact original URL on read, so nothing
 * outside Db ever sees the compact form. Control chars cannot
 * appear in a real URL (Posters.normalizeUrl percent-encodes
 * them), so the mapping is unambiguous and round-trips exactly.
 */
final class StorageLogic {
    private StorageLogic() { }

    // Longest first: TMDB prefixes also start with https://.
    private static final String[] PREFIXES = {
        "https://image.tmdb.org/t/p/w500/",
        "https://image.tmdb.org/t/p/w780/",
        "https://image.tmdb.org/t/p/original/",
        "https://",
        "http://",
    };
    private static final char[] CODES = {1, 2, 3, 4, 5};
    // TMDB poster with ".jpg" stripped (4 chars x ~300k rows):
    // codes 6/7/8 = w500/w780/original + path without suffix.
    private static final char[] JPG_CODES = {6, 7, 8};

    /** Poster disk-cache cap: 100 MB -> 24 MB -> 8 MB (Ahmed:
     *  total must beat the other app ~56 MB, data small). A grid
     *  cell needs ~10 KB stored, so 8 MB still holds ~800
     *  posters — many screens of browsing; memory LRU on top. */
    static final long POSTER_CAP_BYTES = 8L * 1024 * 1024;
    static final long POSTER_TRIM_TO_BYTES = 6L * 1024 * 1024;

    /** A data: URI poster is base64 image data inline in the row:
     *  kilobytes per row for one thumbnail. Past this, drop it and
     *  let the placeholder initial show (real URLs are < 700). */
    static final int MAX_INLINE_IMG_CHARS = 700;

    static String compactUrl(String url) {
        if (url == null) return "";
        String s = url.trim();
        if (s.length() == 0) return "";
        if (s.startsWith("data:"))
            return s.length() <= MAX_INLINE_IMG_CHARS ? s : "";
        for (int i = 0; i < 3; i++)
            if (s.startsWith(PREFIXES[i]) && s.endsWith(".jpg"))
                return JPG_CODES[i] + s.substring(
                        PREFIXES[i].length(), s.length() - 4);
        for (int i = 0; i < PREFIXES.length; i++)
            if (s.startsWith(PREFIXES[i]))
                return CODES[i] + s.substring(PREFIXES[i].length());
        return s;
    }

    static String expandUrl(String stored) {
        if (stored == null || stored.length() == 0) return "";
        char c = stored.charAt(0);
        for (int i = 0; i < JPG_CODES.length; i++)
            if (c == JPG_CODES[i])
                return PREFIXES[i] + stored.substring(1) + ".jpg";
        for (int i = 0; i < CODES.length; i++)
            if (c == CODES[i]) return PREFIXES[i] + stored.substring(1);
        return stored;
    }

    /** True when a stored value is already compact (migration-safe). */
    static boolean isCompact(String stored) {
        if (stored == null || stored.length() == 0) return true;
        char c = stored.charAt(0);
        for (char code : CODES) if (c == code) return true;
        for (char code : JPG_CODES) if (c == code) return true;
        return false;
    }

    /** Sparse search norm: nameNorm duplicated the whole name on
     *  every row (~12 MB at 400k). It is only needed when
     *  normalisation changes matching beyond lower-casing:
     *  non-ASCII (Arabic ة/ه, ى/ي, diacritics) or an apostrophe
     *  (ocean's -> oceans). Plain ASCII names store "" and search
     *  matches lower(name) instead — same results, no duplicate. */
    static boolean needsNorm(String name) {
        if (name == null) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c > 127 || c == '\'') return true;
        }
        return false;
    }
    static String sparseNorm(String name, String norm) {
        return needsNorm(name) ? (norm == null ? "" : norm) : "";
    }

    /** Container ext dictionary: mkv/mp4/ts/avi/mov/m4v/webm/flv
     *  are 3-4 chars on ~300k VOD rows; one char each. Unknown
     *  values pass through unchanged (never a single char that
     *  collides: codes are control chars). */
    private static final String[] EXTS = {
        "mkv", "mp4", "ts", "avi", "mov", "m4v", "webm", "flv",
        "mp3", "m3u8"};
    static String compactExt(String ext) {
        if (ext == null) return "";
        String e = ext.trim().toLowerCase(java.util.Locale.US);
        for (int i = 0; i < EXTS.length; i++)
            if (e.equals(EXTS[i])) return "" + (char) (11 + i);
        return ext;
    }
    static String expandExt(String stored) {
        if (stored != null && stored.length() == 1) {
            int i = stored.charAt(0) - 11;
            if (i >= 0 && i < EXTS.length) return EXTS[i];
        }
        return stored == null ? "" : stored;
    }

    /** Rating stored as tenths INT (65) not REAL (8 bytes/row). */
    static long ratingTenths(double r) { return Math.round(r * 10); }
    static double ratingFromTenths(double stored) {
        // Pre-migration rows held 6.5; migrated/new hold 65.
        return stored > 10 ? stored / 10.0 : stored;
    }

    /** Human size for Diagnostics, e.g. 206 MB -> "206 MB". */
    static String formatBytes(long bytes) {
        if (bytes < 0) return "?";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024)
            return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(java.util.Locale.US, "%.0f MB",
                    bytes / (1024.0 * 1024));
        return String.format(java.util.Locale.US, "%.1f GB",
                bytes / (1024.0 * 1024 * 1024));
    }
}
