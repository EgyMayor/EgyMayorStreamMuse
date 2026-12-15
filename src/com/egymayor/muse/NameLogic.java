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
