package com.egymayor.muse;

/**
 * Pure MP3Quran logic (no Android, no JSON) so LogicTest can prove it
 * on the JVM: audio URL building, favourite/history keys, Arabic-aware
 * matching and display labels.
 *
 * Keys live in the same favourites/history/resume store as IPTV items:
 *   quran:4:<recitationCode>/<surah>   a surah (kind 4)
 *   quran:5:<radioId>                  a radio station (kind 5)
 *   quran:6:<reciterCode>              a reciter (kind 6)
 * They need no account, so backup export/import passes them through
 * unchanged (no fingerprint remap).
 */
final class QuranLogic {
    static final int KIND_SURAH = 4, KIND_RADIO = 5, KIND_RECITER = 6;

    static String surahKey(String recitationCode, int surah) {
        return "quran:" + KIND_SURAH + ":" + recitationCode + "/" + surah;
    }

    static String radioKey(String radioId) {
        return "quran:" + KIND_RADIO + ":" + radioId;
    }

    static String reciterKey(String reciterCode) {
        return "quran:" + KIND_RECITER + ":" + reciterCode;
    }

    static boolean isQuranKey(String key) {
        return key != null && key.startsWith("quran:");
    }

    /** Kind of a quran key, or -1. */
    static int keyKind(String key) {
        if (!isQuranKey(key)) return -1;
        String[] p = key.split(":", 3);
        if (p.length < 3) return -1;
        try { return Integer.parseInt(p[1]); }
        catch (Exception e) { return -1; }
    }

    /** Recitation code from a surah key ("mahmoud-husary/r1"), or "". */
    static String recitationOf(String surahKey) {
        if (keyKind(surahKey) != KIND_SURAH) return "";
        String rest = surahKey.substring(surahKey.indexOf(':', 6) + 1);
        int slash = rest.lastIndexOf('/');
        return slash > 0 ? rest.substring(0, slash) : "";
    }

    /** Surah number from a surah key, or -1. */
    static int surahOf(String surahKey) {
        if (keyKind(surahKey) != KIND_SURAH) return -1;
        int slash = surahKey.lastIndexOf('/');
        if (slash < 0) return -1;
        try {
            int n = Integer.parseInt(surahKey.substring(slash + 1));
            return n >= 1 && n <= 114 ? n : -1;
        } catch (Exception e) { return -1; }
    }

    /** Id/code part of a radio or reciter key, or "". */
    static String idOf(String key) {
        int k = keyKind(key);
        if (k != KIND_RADIO && k != KIND_RECITER) return "";
        return key.substring(key.indexOf(':', 6) + 1);
    }

    /**
     * Audio URL for one surah. Original quality uses the recitation's
     * own base + file pattern from the API (serverN.mp3quran.net/...).
     * 64k exists only on the CDN mirror as
     * cdn.mp3quran.net/audio/<recitationCode>/NNN-64k.mp3 (verified
     * live); v3-fallback recitations have no code path there, so they
     * fall back to original. Unknown quality = original.
     */
    static String audioUrl(String base, String pattern,
            String recitationCode, int surah, String quality) {
        String padded = pad3(surah);
        if ("64k".equals(quality) && recitationCode != null
                && recitationCode.contains("/")
                && !recitationCode.startsWith("v3/")) {
            return "https://cdn.mp3quran.net/audio/" + recitationCode
                    + "/" + padded + "-64k.mp3";
        }
        String b = base == null ? "" : base;
        if (!b.isEmpty() && !b.endsWith("/")) b += "/";
        String p = pattern == null || pattern.isEmpty()
                ? "{surah:03d}.mp3" : pattern;
        return b + p.replace("{surah:03d}", padded)
                .replace("{surah}", String.valueOf(surah));
    }

    static String pad3(int n) {
        if (n < 10) return "00" + n;
        if (n < 100) return "0" + n;
        return String.valueOf(n);
    }

    /** Arabic label for an API style code. */
    static String styleLabel(String style) {
        if (style == null) return "";
        switch (style) {
            case "murattal": return "مرتل";
            case "mujawwad": return "مجود";
            case "muallim": return "معلم";
            case "featured": return "تلاوة مميزة";
            case "archival": return "تسجيل قديم";
            default: return style;
        }
    }

    /**
     * Search match: every query token must appear (Arabic-normalised)
     * in the joined haystacks. Empty query matches everything. Surah
     * numbers match as plain digits via the haystack the caller adds.
     */
    static boolean matches(String query, String... haystacks) {
        if (query == null || query.trim().isEmpty()) return true;
        StringBuilder hb = new StringBuilder();
        for (String h : haystacks)
            if (h != null) hb.append(' ').append(h);
        String hay = SearchIndex.normalize(hb.toString());
        for (String tok : SearchIndex.tokenize(query))
            if (!hay.contains(tok)) return false;
        return true;
    }

    /** Catalogue is stale after a day (API cache guidance is generous). */
    static boolean stale(long updatedAt, long now) {
        return updatedAt <= 0 || now < updatedAt
                || now - updatedAt > 24L * 60 * 60 * 1000;
    }
}
