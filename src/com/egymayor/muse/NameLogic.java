package com.egymayor.muse;

/** Account naming: same server again is U, then U2, U3... */
final class NameLogic {
    private NameLogic() { }

    static String unique(String base, Iterable<String> taken) {
        String b = base == null ? "" : base.trim();
        java.util.Set<String> used = new java.util.HashSet<>();
        if (taken != null) for (String t : taken)
            if (t != null) used.add(t.trim().toUpperCase(java.util.Locale.US));
        if (!used.contains(b.toUpperCase(java.util.Locale.US))) return b;
        String stem = b.replaceAll("\\d+$", "");
        for (int n = 2; ; n++) {
            String cand = stem + n;
            if (!used.contains(cand.toUpperCase(java.util.Locale.US)))
                return cand;
        }
    }

    /** Season number from SxxExx / "Season N" / NxNN in the
     *  title, else 0. Shared by the seasons screen and the
     *  player Episodes dialog (Ahmed 2026-12-16: seasons
     *  missing there, left pane only "All"). */
    static int seasonOf(String name) {
        if (name == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\bS(\\d{1,2})[ ._-]?E\\d{1,3}\\b")
                .matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = java.util.regex.Pattern
                .compile("(?i)season\\s*(\\d{1,2})").matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = java.util.regex.Pattern
                .compile("\\b(\\d{1,2})x\\d{1,3}\\b").matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        return 0;
    }

    /** Season for an episode: the panel's season key (carried
     *  in cat as "Season N" by Api.episodes) wins, because
     *  episode titles often carry no SxxExx at all; the title
     *  is the fallback. 0 = unknown. */
    static int seasonOf(String name, String cat) {
        int fromCat = seasonOf(cat);
        return fromCat > 0 ? fromCat : seasonOf(name);
    }

    /** "Season N" label for the player cats list, "" unknown. */
    static String seasonLabel(String name, String cat) {
        int n = seasonOf(name, cat);
        return n > 0 ? "Season " + n : "";
    }

    /** U, U2, U3... are variants of base U (not "U home"). */
    static boolean isVariant(String name, String base) {
        if (name == null || base == null) return false;
        String n = name.trim().toUpperCase(java.util.Locale.US);
        String b = base.trim().toUpperCase(java.util.Locale.US);
        if (!n.startsWith(b)) return false;
        String rest = n.substring(b.length());
        return rest.isEmpty() || rest.matches("\\d+");
    }

    /** U and U2 share a stem; used so re-adding the same
     *  account does not rename U to U2. */
    static boolean sameStem(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.trim().replaceAll("\\d+$", "");
        String y = b.trim().replaceAll("\\d+$", "");
        return !x.isEmpty() && x.equalsIgnoreCase(y)
                && a.trim().matches("(?i)[a-z]+\\d*")
                && b.trim().matches("(?i)[a-z]+\\d*");
    }
}
