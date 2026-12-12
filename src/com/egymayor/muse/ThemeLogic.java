package com.egymayor.muse;

/**
 * Theme colour palettes (Ahmed: Settings option to change app
 * theme colours). Pure logic, no Android, so LogicTest can verify
 * names, cycling, persistence mapping and contrast.
 *
 * One accent drives the whole app (selected fill, focus ring,
 * sliders, settings values); near-black surfaces never change.
 * Each accent is chosen to read on the near-black background AND
 * to carry its on-accent text colour on a filled pill.
 */
final class ThemeLogic {
    /** Focus/hover/pressed fill alpha: 0 = outline only, never
     *  looks selected (Ahmed repeated). Selection fill is the
     *  only fill, on the selected item only. */
    static int focusFillAlpha() { return 0; }
    static final String[] NAMES = {
            "Red", "Blue", "Green", "Purple", "Orange", "Gold"};

    // Accent RGB per theme. Red is the original EgyMayor red.
    private static final int[][] ACCENT = {
            {217, 45, 62},    // Red
            {25, 118, 210},   // Blue (Material blue 700)
            {27, 135, 70},    // Green
            {142, 68, 173},   // Purple
            {211, 84, 0},     // Orange (burnt, carries white text)
            {245, 197, 66},   // Gold
    };
    // Pressed/darker accent per theme.
    private static final int[][] ACCENT_D = {
            {160, 32, 46},
            {13, 71, 161},
            {18, 95, 49},
            {104, 47, 130},
            {160, 62, 0},
            {196, 152, 32},
    };
    // Text on a filled accent pill: white except Gold (near-black).
    private static final int[][] ON_ACCENT = {
            {243, 244, 246}, {243, 244, 246}, {243, 244, 246},
            {243, 244, 246}, {243, 244, 246}, {20, 16, 4},
    };

    static int count() { return NAMES.length; }

    /** Stored name -> index; unknown/null falls back to Red (0). */
    static int indexOf(String name) {
        if (name != null) {
            for (int i = 0; i < NAMES.length; i++)
                if (NAMES[i].equalsIgnoreCase(name.trim())) return i;
        }
        return 0;
    }

    static String name(int i) {
        return NAMES[((i % NAMES.length) + NAMES.length) % NAMES.length];
    }

    /** Cyclic step (menus wrap): last -> first, first -> last. */
    static int cycle(int i, int delta) {
        int n = NAMES.length;
        return (((i + delta) % n) + n) % n;
    }

    static int accent(int i) { return rgb(ACCENT[clamp(i)]); }
    static int accentDark(int i) { return rgb(ACCENT_D[clamp(i)]); }
    static int onAccent(int i) { return rgb(ON_ACCENT[clamp(i)]); }

    /** Selected-category fill: accent blended into the near-black
     *  surface so it tints without shouting. Red keeps its exact
     *  historic fill rgb(52,24,29). */
    static int selFill(int i) {
        if (clamp(i) == 0) return rgb(52, 24, 29);
        int[] a = ACCENT[clamp(i)];
        // 24% accent over SURF rgb(20,22,27)
        return rgb(blend(a[0], 20), blend(a[1], 22), blend(a[2], 27));
    }

    private static int blend(int accent, int surf) {
        return Math.round(accent * 0.24f + surf * 0.76f);
    }

    private static int clamp(int i) {
        return i < 0 || i >= NAMES.length ? 0 : i;
    }

    static int rgb(int r, int g, int b) {
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int rgb(int[] c) { return rgb(c[0], c[1], c[2]); }

    /** WCAG contrast ratio between two opaque RGB colours. */
    static double contrast(int c1, int c2) {
        double l1 = luminance(c1), l2 = luminance(c2);
        double hi = Math.max(l1, l2), lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    private static double luminance(int c) {
        return 0.2126 * lin((c >> 16) & 0xFF)
                + 0.7152 * lin((c >> 8) & 0xFF)
                + 0.0722 * lin(c & 0xFF);
    }

    private static double lin(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92
                : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
