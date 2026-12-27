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

    /** Label number ONCE: "111. 111. سورة المسد" -> "111. سورة
     *  المسد" (Ahmed Continue dialog duplicate). Also strips a
     *  repeated prefix when a list adds its own index. */
    private static final java.util.regex.Pattern DEDUPE_NUM =
            java.util.regex.Pattern.compile(
                    "^(\\d{1,4})\\.\\s+\\1\\.\\s+(.*)$");
    private static final java.util.regex.Pattern NUM_PREFIX =
            java.util.regex.Pattern.compile("^(\\d{1,4})\\.\\s+");
    static String dedupeNumberLabel(String label) {
        if (label == null) return "";
        String t = label.trim();
        // Fast path: most labels do not start with a digit.
        if (t.isEmpty() || t.charAt(0) < '0' || t.charAt(0) > '9')
            return t;
        java.util.regex.Matcher m = DEDUPE_NUM.matcher(t);
        return m.matches() ? m.group(1) + ".  " + m.group(2) : t;
    }
    /** "111. name" unless name already starts with a number. */
    static String numberedLabel(int n, String name) {
        String t = dedupeNumberLabel(name == null ? "" : name);
        java.util.regex.Matcher nm = NUM_PREFIX.matcher(t);
        if (nm.find()) return nm.replaceFirst("$1.  ");
        return n + ".  " + t;
    }

    /** Resume offer first in Continue rows: "▶ 12:28 · 25%".
     *  It was last in a long Arabic sub and ellipsized away
     *  (Ahmed Quran Continue screenshot 2026-12-17). */
    static String resumeLabel(long posMs, long durMs) {
        if (posMs <= 0) return "";
        int pct = ScrollLogic.progressPct(posMs, durMs);
        return "\u25b6 " + ScrollLogic.formatClockMs(posMs)
                + (pct >= 0 ? " \u00b7 " + pct + "%" : "");
    }

    /** Continue grouping, same rule as Series (Ahmed
     *  2026-12-17: Quran Continue showed surah 2 then surah 1
     *  of one recitation; display latest only). The recitation
     *  is the parent, like a series: history is newest-first,
     *  so the first surah of each recitation is the latest and
     *  wins, older surahs of it are dropped from Continue
     *  (history/resume kept). A different recitation of the
     *  same reciter is a different parent. Radios group by
     *  their own key; reciters are not Continue rows (""). */
    static String continueGroupKey(String key) {
        int kind = keyKind(key);
        if (kind == KIND_SURAH) {
            String rc = recitationOf(key);
            return rc.isEmpty() ? "key:" + key : "recitation:" + rc;
        }
        if (kind == KIND_RADIO) return "key:" + key;
        return "";
    }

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
        String b = base == null ? "" : base.trim();
        // Missing base (stale/partial cached catalogue) must not
        // become a relative "001.mp3" link: Media3 fails that as
        // ERROR_CODE_FAILED_RUNTIME_CHECK and reconnect-loops.
        // Empty = caller refuses to launch and asks for a refresh.
        if (b.isEmpty()) return "";
        if (!b.endsWith("/")) b += "/";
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
        return matchesTokens(SearchIndex.tokenize(query), haystacks);
    }
    /** Tokens hoisted by the caller: rebuilding rows tokenised
     *  the same query once per candidate (245 reciters). */
    static boolean matchesTokens(java.util.List<String> toks,
            String... haystacks) {
        if (toks == null || toks.isEmpty()) return true;
        StringBuilder hb = new StringBuilder();
        for (String h : haystacks)
            if (h != null) hb.append(' ').append(h);
        String hay = SearchIndex.normalize(hb.toString());
        for (String tok : toks)
            if (!hay.contains(tok)) return false;
        return true;
    }

    /** Catalogue is stale after a day (API cache guidance is generous). */
    static boolean stale(long updatedAt, long now) {
        return updatedAt <= 0 || now < updatedAt
                || now - updatedAt > 24L * 60 * 60 * 1000;
    }

    /** Recitation code from a v3 server URL (.../audio/<code>/). */
    static String codeFromV3Server(String server) {
        if (server == null) return "";
        String v = server.trim();
        int i = v.indexOf("/audio/");
        if (i < 0) return "";
        String rest = v.substring(i + 7);
        while (rest.endsWith("/")) rest = rest.substring(0, rest.length() - 1);
        return rest.contains("/") ? rest : "";
    }

    /** "28h 55m" / "45m" for a total duration, "" when unknown. */
    static String durationLabel(long ms) {
        if (ms <= 0) return "";
        long m = ms / 60000;
        if (m < 60) return m + "m";
        return (m / 60) + "h " + String.format(java.util.Locale.US,
                "%02dm", m % 60);
    }

    static String revelationLabel(String rev) {
        if ("makki".equals(rev)) return "مكية";
        if ("madani".equals(rev)) return "مدنية";
        return rev == null ? "" : rev;
    }

    static String wajhLabel(String wajh) {
        if (wajh == null || wajh.isEmpty()) return "";
        switch (wajh) {
            case "qasr": return "قصر";
            case "qasr_sukun": return "قصر مع السكون";
            case "qasr_silah": return "قصر مع الصلة";
            case "tawassut": return "توسط";
            case "jam_al_awjuh": return "جمع الأوجه";
            default: return wajh.replace('_', ' ');
        }
    }

    /**
     * Bidi-isolate one mixed-direction part (FSI..PDI) so Arabic
     * riwayah names inside a Latin meta line (or Latin inside an
     * Arabic line) render in their own order instead of garbling
     * into the surrounding text (Ahmed: text not clear).
     */
    static String isolate(String part) {
        if (part == null) return "";
        String t = part.trim();
        return t.isEmpty() ? "" : "\u2068" + t + "\u2069";
    }

    /** Join non-empty detail parts, each bidi-isolated. */
    static String joinDetails(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(isolate(p));
        }
        return sb.toString();
    }
}
