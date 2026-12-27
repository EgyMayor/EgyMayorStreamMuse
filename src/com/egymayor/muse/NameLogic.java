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
    private static final java.util.regex.Pattern SEASON_SE =
            java.util.regex.Pattern.compile(
                    "(?i)\\bS(\\d{1,2})[ ._-]?E\\d{1,3}\\b");
    private static final java.util.regex.Pattern SEASON_WORD =
            java.util.regex.Pattern.compile(
                    "(?i)season\\s*(\\d{1,2})");
    private static final java.util.regex.Pattern SEASON_NXN =
            java.util.regex.Pattern.compile(
                    "\\b(\\d{1,2})x\\d{1,3}\\b");
    static int seasonOf(String name) {
        if (name == null) return 0;
        java.util.regex.Matcher m = SEASON_SE.matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = SEASON_WORD.matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = SEASON_NXN.matcher(name);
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

    private static final java.util.regex.Pattern SE_PAT =
            java.util.regex.Pattern.compile(
                    "(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})\\b");
    private static final java.util.regex.Pattern NXN_PAT =
            java.util.regex.Pattern.compile(
                    "\\b(\\d{1,2})x(\\d{1,3})\\b");
    private static final java.util.regex.Pattern EP_PAT =
            java.util.regex.Pattern.compile(
                    "(?i)(?<![a-z])(?:episode|ep|\\u0627\\u0644\\u062d\\u0644\\u0642\\u0629|\\u062d\\u0644\\u0642\\u0629)[ ._-]*(\\d{1,3})");
    private static final java.util.regex.Pattern E_PAT =
            java.util.regex.Pattern.compile(
                    "(?i)(?<![a-z0-9])E[ ._-]?(\\d{1,3})\\b");

    /** Arabic-Indic digits -> ASCII, so S/E parsing works on
     *  Arabic episode titles too. */
    private static String asciiDigits(String name) {
        if (name == null) return "";
        StringBuilder b = null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            char d = c;
            if (c >= '\u0660' && c <= '\u0669')
                d = (char) ('0' + c - '\u0660');
            else if (c >= '\u06f0' && c <= '\u06f9')
                d = (char) ('0' + c - '\u06f0');
            if (d != c && b == null) {
                b = new StringBuilder(name.length());
                b.append(name, 0, i);
            }
            if (b != null) b.append(d);
        }
        return b == null ? name : b.toString();
    }

    /** Episode number from SxxExx / NxNN / "Episode N" /
     *  Arabic episode word / standalone E N, else 0. */
    static int episodeOf(String name) {
        String n = asciiDigits(name);
        java.util.regex.Matcher m = SE_PAT.matcher(n);
        if (m.find()) return Integer.parseInt(m.group(2));
        m = NXN_PAT.matcher(n);
        if (m.find()) return Integer.parseInt(m.group(2));
        m = EP_PAT.matcher(n);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = E_PAT.matcher(n);
        if (m.find()) return Integer.parseInt(m.group(1));
        return 0;
    }

    /** "S2 E2" continue label (Ahmed screenshot 2026-12-17:
     *  S/E above the progress bar), "E2" when only the
     *  episode is known, "" when neither is. Never guessed. */
    static String seLabel(String name, String cat) {
        String n = asciiDigits(name);
        java.util.regex.Matcher m = SE_PAT.matcher(n);
        if (m.find())
            return "S" + Integer.parseInt(m.group(1))
                    + " E" + Integer.parseInt(m.group(2));
        m = NXN_PAT.matcher(n);
        if (m.find())
            return "S" + Integer.parseInt(m.group(1))
                    + " E" + Integer.parseInt(m.group(2));
        int season = seasonOf(name, cat);
        int ep = episodeOf(name);
        if (season > 0 && ep > 0) return "S" + season + " E" + ep;
        return ep > 0 ? "E" + ep : "";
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
