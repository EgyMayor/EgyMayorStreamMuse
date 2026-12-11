package com.egymayor.muse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Token-prefix search index with Arabic normalisation.
 * Build once after catalogue load (background thread); query per keystroke.
 * "bein spo" matches "beIN Sports"; ة/ه and ى/ي variants match each other.
 */
final class SearchIndex {
    private final List<Item> items;
    private final Map<String, List<Integer>> byToken = new HashMap<>();
    private final List<String> tokens = new ArrayList<>();

    SearchIndex(List<Item> items) {
        this.items = items;
        for (int i = 0; i < items.size(); i++) {
            for (String tok : tokenize(items.get(i).name)) {
                List<Integer> l = byToken.get(tok);
                if (l == null) { l = new ArrayList<>(); byToken.put(tok, l); tokens.add(tok); }
                if (l.isEmpty() || l.get(l.size() - 1) != i) l.add(i);
            }
        }
        Collections.sort(tokens);
    }

    List<Item> query(String q, int limit) {
        List<String> parts = tokenize(q);
        List<Item> out = new ArrayList<>();
        if (parts.isEmpty()) return out;
        List<Integer> cand = null;
        for (String p : parts) {
            List<Integer> hits = prefixHits(p);
            if (cand == null) cand = hits;
            else {
                java.util.HashSet<Integer> keep = new java.util.HashSet<>(hits);
                cand.removeIf(i -> !keep.contains(i));
            }
            if (cand.isEmpty()) break;
        }
        if (cand != null) {
            Collections.sort(cand);
            for (int i : cand) { out.add(items.get(i)); if (out.size() >= limit) break; }
        }
        return out;
    }

    private List<Integer> prefixHits(String prefix) {
        List<Integer> out = new ArrayList<>();
        int lo = Collections.binarySearch(tokens, prefix);
        if (lo < 0) lo = -lo - 1;
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        for (int i = lo; i < tokens.size(); i++) {
            String t = tokens.get(i);
            if (!t.startsWith(prefix)) break;
            for (int idx : byToken.get(t)) if (seen.add(idx)) out.add(idx);
        }
        return out;
    }

    static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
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

    private static char normalize(char c) {
        if (c >= '\u064B' && c <= '\u0652') return 0;      // Arabic diacritics
        if (c == '\u0640') return 0;                        // tatweel
        switch (c) {
            case 'آ': case 'أ': case 'إ': return 'ا';
            case 'ى': return 'ي';
            case 'ة': return 'ه';
            case 'ؤ': return 'و';
            case 'ئ': return 'ي';
            default: return Character.toLowerCase(c);
        }
    }
}
