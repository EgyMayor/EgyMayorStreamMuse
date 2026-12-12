package com.egymayor.muse;

/**
 * Player aspect policy (v0.9.33, Ahmed: "Default aspect filled").
 *
 * One shared decision for preview + fullscreen, all media
 * (live / movies / series; Quran is audio-only):
 *  - Default is Fill (picture stretches to the whole surface,
 *    no black bars) when nothing was ever chosen.
 *  - A per-item choice made with the player's Aspect button
 *    wins for that item.
 *  - Otherwise the persisted Settings "Default aspect" wins.
 *  - Toggling Aspect in the player also updates the persisted
 *    default, so the choice carries to the next item instead
 *    of silently reverting.
 *  - One-time migration: installs from before v0.9.33 may hold
 *    a stored "Fit" default; the first v0.9.33 run sets the
 *    default to Fill once. After that, any Fit the user picks
 *    in Settings or the player persists untouched.
 */
final class AspectLogic {
    private AspectLogic() { }

    static final String FILL = "Fill";
    static final String FIT = "Fit";
    static final String DEFAULT = FILL;

    /** Stored setting -> canonical value; unknown/unset = Fill. */
    static String normalize(String stored) {
        return FIT.equals(stored) ? FIT : FILL;
    }

    /**
     * Effective aspect for one item.
     * learned = per-item Aspect-button choice ("Fill"/"Fit"/""),
     * stored  = Settings default (may be null/unset).
     */
    static boolean isFill(String learned, String stored) {
        if (FILL.equals(learned)) return true;
        if (FIT.equals(learned)) return false;
        return FILL.equals(normalize(stored));
    }

    /** Button label is the value itself: "Fill" / "Fit". */
    static String label(boolean fill) { return fill ? FILL : FIT; }

    /** One-time v0.9.33 migration decision. */
    static boolean migrateToFill(boolean alreadyMigrated) {
        return !alreadyMigrated;
    }

    /**
     * Surface size inside a parent box.
     * Fill (or unknown video size): whole parent.
     * Fit: largest video-aspect rect inside the parent.
     * Returns {w, h}; parent dims <= 0 give {0, 0} (retry later).
     */
    static int[] surfaceSize(boolean fill, int videoW, int videoH,
                             int parentW, int parentH) {
        if (parentW <= 0 || parentH <= 0) return new int[]{0, 0};
        if (fill || videoW <= 0 || videoH <= 0)
            return new int[]{parentW, parentH};
        float va = (float) videoW / videoH;
        float pa = (float) parentW / parentH;
        if (va > pa) return new int[]{parentW, Math.max(1, (int) (parentW / va))};
        return new int[]{Math.max(1, (int) (parentH * va)), parentH};
    }
}
