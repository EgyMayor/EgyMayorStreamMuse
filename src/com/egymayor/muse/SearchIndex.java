package com.egymayor.muse;

import java.util.ArrayList;
import java.util.List;

/**
 * Arabic-aware normalisation for SQL search: nameNorm is stored in
 * SQLite, queries LIKE-match normalised tokens. ة/ه and ى/ي match.
 */
final class SearchIndex {
    /** String.join needs API 26+; minSdk is 21 (Android 5). */
    static String join(String sep, Iterable<?> parts) {
        StringBuilder sb = new StringBuilder();
        for (Object o : parts) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(o);
        }
        return sb.toString();
    }

    static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = normalize(s.charAt(i));
            if (c == 0) continue;
            if (Character.isLetterOrDigit(c)) cur.append(c);
            else if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /**
     * True when every name matching {@code next} also matched
     * {@code prev}: each old token is a substring of some new
     * token (typing forward: "roof" -> "roofm", adding a word).
     * Then the previous COMPLETE result set can be filtered in
     * memory instead of rescanning the whole catalogue.
     * Backspace never refines.
     */
    static boolean refines(List<String> prev, List<String> next) {
        if (prev == null || next == null || prev.isEmpty()
                || next.isEmpty()) return false;
        for (String p : prev) {
            boolean covered = false;
            for (String n : next)
                if (n.contains(p)) { covered = true; break; }
            if (!covered) return false;
        }
        return true;
    }

    /** All tokens substring-match the normalised name (SQL twin). */
    static boolean matches(String name, List<String> tokens) {
        String n = normalize(name == null ? "" : name);
        for (String t : tokens)
            if (!n.contains(t)) return false;
        return true;
    }

    static String normalize(String s) {
        if (s == null) return "";
        // Fast path: already normalised (most Latin names) --
        // return as-is, no copy. Category search + refine
        // call this per name per keystroke.
        boolean clean = true;
        for (int i = 0; i < s.length(); i++)
            if (normalize(s.charAt(i)) != s.charAt(i)) {
                clean = false; break;
            }
        if (clean) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = normalize(s.charAt(i));
            if (c != 0) b.append(c);
        }
        return b.toString();
    }

    private static char normalize(char c) {
        // Arabic vowel/Quranic marks: tanwin, harakat, shadda,
        // madda/hamza marks, superscript alef, small high/low
        // marks -- all dropped so vocalised and plain spellings
        // match (stored nameNorm rebuilt once, Db namenorm_v2).
        if (c >= '\u064B' && c <= '\u065F') return 0;
        if (c == '\u0640' || c == '\u0670' || c == '\u0674'
                || (c >= '\u06D6' && c <= '\u06DC')
                || (c >= '\u06DF' && c <= '\u06E4')
                || c == '\u06E7' || c == '\u06E8'
                || (c >= '\u06EA' && c <= '\u06ED')) return 0;
        // Arabic-Indic / Eastern digits fold to ASCII digits.
        if (c >= '\u0660' && c <= '\u0669')
            return (char) ('0' + c - '\u0660');
        if (c >= '\u06F0' && c <= '\u06F9')
            return (char) ('0' + c - '\u06F0');
        switch (c) {
            case 'آ': case 'أ': case 'إ': case 'ٱ': case 'ٲ':
            case 'ٳ': case 'ٵ': return 'ا';
            case 'ى': case 'ی': case 'ے': case 'ئ': return 'ي';
            case 'ة': case 'ۀ': case 'ھ': return 'ه';
            case 'ؤ': case 'ٶ': case 'ٷ': return 'و';
            case 'ک': return 'ك';
            case 'گ': return 'ك';
            case 'پ': return 'ب';
            case 'چ': return 'ج';
            case 'ڤ': return 'ف';
            default: return Character.toLowerCase(c);
        }
    }
}
