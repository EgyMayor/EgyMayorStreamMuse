package com.egymayor.muse;

import java.util.List;

/**
 * Pure scroll-preservation decisions for every AbsListView surface
 * (home items/grid/categories, Quran rows/grid/categories).
 *
 * Root cause of "scroll after about 76 items goes back to the
 * beginning" (Ahmed, v0.9.18): mouse-wheel / touch scrolling moves
 * the first visible row but NOT the AbsListView selection, which
 * stays where D-pad last left it (usually 0). On
 * notifyDataSetChanged(), AbsListView remembers its sync position
 * as the SELECTED position when the list has focus, then lays out
 * from there — so any rebind landing while scrolled deep (paging
 * append at first+visible >= count-100, background publish, Quran
 * catalogue publish, favourite toggle, size change, onResume)
 * snapped the list back to the stale selection at the top.
 *
 * Fix contract: capture first/last/selected/top before a notify;
 * if the selection is outside the visible window, restore
 * first/top after the notify (which also re-syncs selection to
 * the visible window). If the selection is visible (D-pad
 * scrolling), notify alone already preserves position — touch
 * nothing.
 */
public final class ScrollLogic {
    private ScrollLogic() { }

    /** Selection outside the visible window while scrolled deep:
     *  a notify would sync-layout from the stale selection. */
    public static boolean needsRestore(int first, int last,
            int selected, int count) {
        if (count <= 0 || first <= 0) return false;
        return selected < first || selected > last;
    }

    /** First-visible row to restore, clamped into the new data. */
    public static int restoreFirst(int first, int count) {
        if (count <= 0) return 0;
        return Math.max(0, Math.min(first, count - 1));
    }

    /**
     * Anchor row after a rebuild whose rows may have been
     * reordered/filtered: follow the same key if it still exists,
     * else keep the same index clamped. -1 when there is nothing
     * to restore (was at top, or new list empty).
     */
    public static int anchorAfterRebuild(List<String> oldKeys,
            List<String> newKeys, int oldFirst) {
        if (newKeys == null || newKeys.isEmpty() || oldFirst <= 0)
            return -1;
        if (oldKeys != null && oldFirst < oldKeys.size()) {
            String key = oldKeys.get(oldFirst);
            if (key != null && !key.isEmpty()) {
                int idx = newKeys.indexOf(key);
                if (idx >= 0) return idx;
            }
        }
        return restoreFirst(oldFirst, newKeys.size());
    }

    /** Sliding-window trim for paging append: rows to drop from
     *  the front (one page) once the window is over cap and the
     *  user is well past the dropped chunk. */
    public static int trimDrop(int first, int shownSize, int page,
            int cap) {
        if (page <= 0) return 0;
        return shownSize > cap && first > page + 50 ? page : 0;
    }

    /** First-visible index after dropping {@code drop} front rows
     *  or prepending {@code added} rows (added may be negative
     *  drop expressed as -drop by callers using prependFirst). */
    public static int firstAfterDrop(int first, int drop) {
        return Math.max(0, first - Math.max(0, drop));
    }

    public static int firstAfterPrepend(int first, int added) {
        return Math.max(0, first) + Math.max(0, added);
    }

    /** Absolute catalogue index of a window row. */
    public static int absoluteIndex(int baseOffset, int windowPos) {
        return Math.max(0, baseOffset) + Math.max(0, windowPos);
    }

    /** A press flag with no UP/CANCEL for this long is stale:
     *  the UP was consumed by a clickable row child, so the
     *  AbsListView touch listener never saw it. A stale flag must
     *  never defer opening/rebuilds forever (Ahmed v0.9.19:
     *  reciter "Can't open"). */
    public static final long PRESS_STALE_MS = 1200;
    public static boolean pressStale(boolean down, long downAt,
            long now) {
        return down && (downAt <= 0 || now - downAt > PRESS_STALE_MS);
    }
    /** Programmatic category selection may only move the list
     *  when it has D-pad focus; otherwise setSelection(applied)
     *  scrolls Favourites/Continue off the top (Ahmed v0.9.19). */
    public static boolean mayMoveCategorySelection(boolean hasFocus) {
        return hasFocus;
    }
    /** Quran row height (dp, unscaled) that always fits the
     *  Naskh Arabic title + Latin sub-line without clipping. */
    public static int quranRowDp(boolean grid) { return grid ? 52 : 40; }
    public static int quranTitleDp() { return 22; }
    public static int quranSubDp() { return 14; }
    /** v0.9.24 radical row: ONE TextView, two spanned lines,
     *  wrap-content height. No child views, no fixed child
     *  heights, no centre gravity pushing the Arabic title out
     *  of a fixed row (Ahmed: Arabic missing, v0.9.18-0.9.23). */
    public static boolean quranSingleViewRow() { return true; }
    public static int quranRowMinDp(boolean grid) {
        return grid ? 52 : 40;
    }
    /** v0.9.26 slim: one-line list row (title + inline sub),
     *  40dp at M / ~49dp at L => 10+ rows per screen. */
    public static int quranRowsPerScreen(int viewportDp, boolean grid) {
        return viewportDp / Math.max(1, quranRowMinDp(grid) + 2);
    }
    /** Only ONE highlight: focusing a tab selects it, so the
     *  focused tab IS the selected (red) tab, never two reds. */
    public static boolean tabFocusSelects(int focused, int selected) {
        return tabFocusSelects(focused, selected, false);
    }
    /** Entry focus is programmatic, not user navigation: while a
     *  screen is being built / entry focus placed, a tab gaining
     *  focus must NOT select itself. Root cause Ahmed v0.9.27:
     *  selecting Quran rebuilt the screen, entry focus fell to
     *  the first tab (Live), and its focus listener clicked it,
     *  bouncing straight back to Live. Tabs: 0 Live 1 Movies
     *  2 Series 3 Quran. */
    public static boolean tabFocusSelects(int focused, int selected,
            boolean entryFocus) {
        return !entryFocus && focused >= 0 && focused != selected;
    }
    /** Tab that must receive entry focus: the selected tab,
     *  Quran (3) included, never a Live default. */
    public static int tabEntryFocusIndex(int selected) {
        return selected < 0 ? 0 : Math.min(selected, 3);
    }
    /** Account reorder target index, -1 = cannot move. */
    public static int accountMoveTarget(int pos, int dir, int count) {
        int j = pos + (dir < 0 ? -1 : 1);
        return pos >= 0 && j >= 0 && j < count ? j : -1;
    }
    /** Guaranteed press decision on ACTION_UP, by identity
     *  captured at ACTION_DOWN: 0 none (scroll/cancel),
     *  1 click, 2 long-press. Android's own click delivery was
     *  repeatedly cancelled by rebinds under the press. */
    public static final int PRESS_NONE = 0, PRESS_CLICK = 1,
            PRESS_LONG = 2;
    public static int pressDecision(long downAt, long upAt,
            float dx, float dy, float slopPx) {
        if (downAt <= 0 || upAt < downAt) return PRESS_NONE;
        if (Math.abs(dx) > slopPx || Math.abs(dy) > slopPx)
            return PRESS_NONE;
        return upAt - downAt >= 550 ? PRESS_LONG : PRESS_CLICK;
    }
    /** AdapterView row rule (Ahmed v0.9.20, whole-app audit):
     *  a row child may be clickable ONLY when it carries its own
     *  direct click listener. Clickable-without-listener rows
     *  (themed dialog CheckedTextViews, season/episode rows)
     *  swallowed mouse/touch clicks so onItemClick never fired:
     *  surah resume, Continue surahs, episodes, all menus. */
    public static boolean rowClickable(boolean hasDirectListener) {
        return hasDirectListener;
    }
    /** Dialog list rows never carry a direct listener (the
     *  AlertController owns it), so they are never clickable. */
    public static boolean dialogRowClickable() { return false; }

    /** Press tracking must live on the clickable row, not only
     *  the AbsListView: the row consumes DOWN/UP, so a list-level
     *  listener never sets the flag and a delayed search/API
     *  rebuild cancels the click (Ahmed v0.9.21). */
    public static boolean rowPressTrackingRequired(
            boolean rowClickable) { return rowClickable; }
    /** Quran rows stay slim even at Size L. */
    public static boolean quranRowSlim(boolean grid) {
        return quranRowDp(grid) <= (grid ? 76 : 56)
                && quranTitleDp() + quranSubDp() <= quranRowDp(false);
    }

    /** Paging should load the next page before the user reaches
     *  the end of the loaded window. */
    public static boolean nearWindowEnd(int first, int visible,
            int windowCount, int margin) {
        return windowCount > 0
                && first + Math.max(0, visible) >= windowCount - margin;
    }
}
