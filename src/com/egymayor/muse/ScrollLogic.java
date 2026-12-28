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

    /** Header Account button label (main + Quran, Ahmed
     *  2026-12-16 "Where account name"): the account name is
     *  always on the button, "Account X" / "Account All";
     *  no account yet = "Add account". */
    public static String accountButtonLabel(boolean hasAccount,
            boolean allMode, String accountName) {
        if (!hasAccount) return "Add account";
        if (allMode) return "Account All";
        String n = accountName == null ? "" : accountName.trim();
        return n.length() > 0 ? "Account " + n : "Account";
    }

    /** Server badge text in All-accounts / all-accounts search:
     *  the account name, trimmed; "" (no badge) for a single
     *  account or an unknown/blank name. Badge is separate from
     *  meta so it can never be ellipsized away (Ahmed v0.9.30:
     *  Movies grid showed no server name — it was last in meta). */
    /** Real quality from MEASURED video size only (Ahmed
     *  2026-12-26: beIN named 4K is not 4K; "Make it
     *  real"). Name/category tokens never tag: providers
     *  label marketing quality the stream does not carry.
     *  Width counts beside height so cropped movies
     *  (1920x800, 3840x1600) keep their real tier, and
     *  1920x1088 interlaced broadcast reads FHD.
     *  Unknown size = "" (no pill), never a guess. */
    public static String realQualityTag(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        if (w >= 7000 || h >= 4000) return "8K";
        if (w >= 3200 || h >= 1800) return "4K";
        if (w >= 1600 || h >= 900) return "FHD";
        if (w >= 1100 || h >= 650) return "HD";
        return "SD";
    }

    static boolean isRealQualityTag(String tag) {
        return "SD".equals(tag) || "HD".equals(tag)
                || "FHD".equals(tag) || "4K".equals(tag)
                || "8K".equals(tag);
    }

    /** Right-aligned quality/engine pill: proven engine
     *  need wins, else the measured quality tag (see
     *  realQualityTag). Anything else stored/old is
     *  dropped, so a name-derived tag can never return. */
    public static String rowTag(String measuredTag,
            String needsLabel) {
        if (needsLabel != null && !needsLabel.trim().isEmpty())
            return needsLabel.trim();
        return isRealQualityTag(measuredTag) ? measuredTag : "";
    }

    /** Preview status chip: player · format · buffer.
     *  bufferMs < 0 = unknown (Built-in platform buffer). */
    public static String previewChip(String engine, String format,
            long bufferMs) {
        String e = engine == null || engine.trim().isEmpty()
                ? "Preview" : engine.trim();
        String f = format == null || format.trim().isEmpty()
                ? "" : format.trim().toUpperCase(java.util.Locale.US);
        StringBuilder sb = new StringBuilder(e);
        if (!f.isEmpty()) sb.append(" \u00b7 ").append(f);
        sb.append(" \u00b7 buffer ");
        if (bufferMs < 0) sb.append("auto");
        else sb.append(Math.max(0, Math.round(bufferMs / 1000.0)))
                .append('s');
        return sb.toString();
    }

    public static String serverBadge(boolean allMode,
            boolean searchAllAccounts, String accountName) {
        if (!allMode && !searchAllAccounts) return "";
        if (accountName == null) return "";
        return accountName.trim();
    }

    // ---- Bigger Live preview (Ahmed: "Increase preview in
    // live"), list kept usable. Was 30% of the space right of
    // the 280dp categories (list 7 : preview 3), height capped
    // 340dp — on a 960dp-wide TV box that is only ~187x110dp.
    // Now 40% (list 6 : preview 4, +33% wide/tall, ~+78% area),
    // but never so wide that the channel list drops below
    // 360dp where that is achievable: long channel names plus
    // the server badge and favourite star must stay readable.
    // On narrow screens where 360dp list + a decent preview
    // cannot both fit, fall back to the old 30% split instead
    // of crushing the list. ----
    public static final int PREVIEW_MIN_LIST_DP = 360;
    /** Width right of categories: screen - 280 categories
     *  - 48 root padding - 10 preview gap. */
    public static int previewRemainingDp(int widthDp) {
        return widthDp - 280 - 48 - 10;
    }
    public static int previewWidthDp(int widthDp) {
        int rem = previewRemainingDp(widthDp);
        if (rem <= 0) return 160;
        int desired = rem * 2 / 5;               // 40%
        int capByList = rem - PREVIEW_MIN_LIST_DP;
        if (capByList >= desired) return desired;
        if (capByList >= 180) return capByList;  // list = 360dp
        return Math.max(120, rem * 3 / 10);      // narrow: old split
    }
    /** Channel-list width left beside the preview. */
    public static int previewListWidthDp(int widthDp) {
        return Math.max(0, previewRemainingDp(widthDp)
                - previewWidthDp(widthDp));
    }
    /** 16:9 preview height; cap raised 340 -> 440dp so wide
     *  screens actually get the taller picture, and never more
     *  than 60% of screen height (header/list stay usable). */
    public static int previewHeightDp(int previewWidthDp,
            int heightDp) {
        int cap = 440;
        if (heightDp > 0) cap = Math.min(cap, heightDp * 3 / 5);
        return Math.max(110, Math.min(cap,
                Math.max(0, previewWidthDp) * 9 / 16));
    }

    /** Selection outside the visible window while scrolled deep:
     *  a notify would sync-layout from the stale selection. */
    public static boolean needsRestore(int first, int last,
            int selected, int count) {
        if (count <= 0 || first <= 0) return false;
        return selected < first || selected > last;
    }

    // ---- Selected/highlighted item stays in place (Ahmed
    // 2026-12-18: category, channel, movie, series, season,
    // episode -- "Don't move selected item in top").
    // Plain AbsListView.setSelection(pos) scrolls pos to the
    // TOP of the list. Selecting a visible row must keep its
    // exact on-screen offset; selecting an off-screen row
    // (dialog opens on the playing channel / current season)
    // must land it with context rows above, never pinned to
    // the top. First row(s) have nothing above: offset 0. ----
    /** Offset from list top for an off-screen selected row:
     *  up to two context rows above it, capped so the row
     *  itself stays fully visible in a short viewport. */
    public static int contextOffset(int rowsAbove, int viewportH,
            int rowH) {
        if (rowsAbove <= 0 || rowH <= 0) return 0;
        int want = Math.min(rowsAbove, 2) * rowH;
        if (viewportH > rowH)
            want = Math.min(want, viewportH - rowH);
        return Math.max(0, want);
    }
    /** Offset of the selected row when restoring a saved
     *  window (first row at topOffset): the selected row
     *  keeps its place in that window, not the first row's
     *  offset (which pinned it near the top). */
    public static int restoreSelOffset(int first, int topOffset,
            int sel, int rowH, int viewportH) {
        return restoreSelOffsetCols(first, topOffset, sel, 1,
                rowH, viewportH);
    }
    /** Grid form: sel-first spans whole rows of {@code cols}
     *  cards, so the offset grows per row, not per card. */
    public static int restoreSelOffsetCols(int first,
            int topOffset, int sel, int cols, int rowH,
            int viewportH) {
        int c = Math.max(1, cols);
        if (sel < first || rowH <= 0)
            return contextOffset(sel / c, viewportH, rowH);
        int off = topOffset + ((sel - first) / c) * rowH;
        if (viewportH > rowH)
            off = Math.min(off, viewportH - rowH);
        return Math.max(0, off);
    }
    /** Saved selection was inside the saved visible window:
     *  restore it in place. Outside it (wheel-scrolled away,
     *  stale selection) restoring it would jump the scroll. */
    public static boolean selInWindow(int first, int last,
            int sel) {
        return sel >= 0 && first >= 0 && last >= first
                && sel >= first && sel <= last;
    }

    /** Row a notify must re-anchor at its exact offset:
     *  the selected row when it is in the visible window
     *  (notify sync-layout otherwise moves it up), else
     *  the first visible row (wheel-scrolled away). */
    public static int notifyAnchor(int first, int last,
            int selected, int count) {
        if (count <= 0) return -1;
        if (selInWindow(first, last, selected)
                && selected < count) return selected;
        return restoreFirst(first, count);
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
    // ---- ONE type scale for every tab (Ahmed v0.9.29: "Font
    // size in Quran not same like other tabs"). Quran had its
    // own larger sizes (categories 12.5/12sp in 33dp rows, list
    // title ~14.6sp, status 12.5sp) vs Live/Movies/Series
    // (11.5/10sp in 29dp, title 12.5sp, status 12sp). Both
    // screens now read these constants, so they cannot drift.
    // All sp values are at Size M (uiScale 1.0); S/L multiply
    // by the same uiScale on every tab, Quran included (no
    // Quran-only scale cap). Arabic stays visible: the Quran
    // row is still ONE wrap-content TextView with font padding,
    // so it grows past the minimum instead of clipping. ----
    /** Section tab label (Live/Movies/Series/Quran), selected
     *  or not, on home AND Quran screens. Was: home tabs
     *  repainted 13sp, Quran tab left at header 12.5sp bold. */
    public static float tabSp() { return 13f; }
    public static float listTitleSp() { return 12f; }
    public static float listMetaSp() { return 10f; }
    public static float catNameSp() { return 11f; }
    public static float catCountSp() { return 10f; }
    public static float statusSp() { return 12f; }
    public static float countSp() { return 13f; }
    // Ahmed 2026-12-20, more rows again: channel 25->22,
    // category 26->23 (fonts unchanged, thumb/padding
    // shrunk to fit). ~2 more rows per screen at Size M.
    public static int catRowDp() { return 23; }
    public static int listRowDp() { return 22; }
    /** Grid title/meta by column count, same on every tab. */
    public static float gridTitleSp(int cols) {
        return cols >= 7 ? 10f : cols >= 6 ? 10.5f : 12f;
    }
    public static float gridMetaSp(int cols) {
        return cols >= 6 ? 9.5f : 11f;
    }
    /** Grid title lines reserved on every card. Two lines
     *  ellipsized real names: provider prefix ("4K-AR:") took
     *  line one, title+year overflowed line two (Ahmed
     *  2026-12-18, "Can't read full movie series name").
     *  Three reserved lines show prefix + full title + year
     *  and keep meta aligned across the row. Ahmed
     *  2026-12-18: cards stay short, more text -- so the
     *  third line comes from smaller title/meta type and
     *  tight line spacing, not a taller card. */
    public static int gridTitleLines() { return 3; }
    /** Ahmed 2026-12-20 + 2026-12-29: decrease card
     *  height. The poster is the tall part, so it takes
     *  68% of the cell width (was 80%, centred, same 2:3
     *  shape, no extra crop) and its height cap drops
     *  240 -> 200dp for 1-2 column grids. */
    public static int gridPosterWidthPct() { return 68; }
    public static int gridPosterMaxDp() { return 200; }
    /** Card height below the poster (dp, unscaled): padding,
     *  resume bar, gridTitleLines title lines, meta line.
     *  64 -> 58 with 3dp cell padding; title/meta sizes and
     *  the 3 reserved lines are unchanged, so full names
     *  still fit (12sp x 0.88 x 3 + 11sp meta + bar/pad). */
    public static int gridBelowPosterDp() { return 58; }
    /** Quran row base size: title span is 1.0x of this, sub span
     *  is meta/title, so rendered sizes equal the home list /
     *  grid title+meta exactly. */
    public static float quranRowBaseSp(boolean grid, int cols) {
        return grid ? gridTitleSp(cols) : listTitleSp();
    }
    public static float quranTitleSpan() { return 1f; }
    public static float quranSubSpan(boolean grid, int cols) {
        float meta = grid ? gridMetaSp(cols) : listMetaSp();
        return meta / quranRowBaseSp(grid, cols);
    }
    /** Quran row height (dp, unscaled): same minimum as the
     *  home list row; wrap-content grows for Arabic metrics. */
    public static int quranRowDp(boolean grid) {
        // Grid card minimum 42 -> 38 (Ahmed 2026-12-29,
        // shorter cards); wrap-content still grows for
        // Arabic metrics, so nothing clips.
        return grid ? 38 : 34;
    }
    public static int quranTitleDp() { return 17; }
    public static int quranSubDp() { return 14; }
    /** v0.9.24 radical row: ONE TextView, two spanned lines,
     *  wrap-content height. No child views, no fixed child
     *  heights, no centre gravity pushing the Arabic title out
     *  of a fixed row (Ahmed: Arabic missing, v0.9.18-0.9.23). */
    public static boolean quranSingleViewRow() { return true; }
    public static int quranRowMinDp(boolean grid) {
        return quranRowDp(grid);
    }
    /** One-line list row (title + inline sub), same 34dp
     *  minimum as Live/Movies/Series list rows. */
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
    /** Single mouse/touch press on a tab must click on UP.
     *  Tabs are focusableInTouchMode (focus follows click, one
     *  highlight), so Android spends the first press on focus
     *  alone and never fires OnClick. Live/Movies/Series masked
     *  it via focus-select; Quran has no focus-select (D-pad
     *  must pass through it), so Quran needed two presses with
     *  Live content still showing (Ahmed 2026-12-16). A primary
     *  press released inside the tab clicks; right-click and
     *  release outside do not. */
    public static boolean tabPressClicksOnUp(boolean inside,
            boolean secondaryButton) {
        return inside && !secondaryButton;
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
    /** Clicking a server in Switch account opens this menu
     *  (Ahmed 2026-12-12): open / edit / order / delete in one
     *  place, no separate Manage screen to hunt for. */
    public static String[] serverMenuItems() {
        return new String[]{"Open", "Edit", "Delete"};
    }
    /** SQL order key honouring the USER's server order (Ahmed
     *  2026-12-12: server order affects category order
     *  everywhere). acctId holds short internal codes whose
     *  alphabetical order is NOT the user's order, so ORDER BY
     *  acctId grouped categories/items by code. Caller binds one
     *  code per WHEN, in server order. Single server: constant
     *  position, no sort cost. */
    public static String acctOrderCase(int count) {
        // Single account: constant position 0, so pageAfter can
        // compare it against the integer lastPos (acctId text
        // broke that). Must NOT be a bare "0": SQLite reads an
        // integer ORDER BY term as a result-column ordinal, and
        // 0 is out of range, so every single-account list died
        // with "1st ORDER BY term out of range" (v0.9.136 photo).
        // "(0)" and "+0" are ordinals too; "0+0" is an
        // expression, valid in ORDER BY and in pageAfter's
        // WHERE comparison alike.
        if (count <= 1) return "0+0";
        StringBuilder sb = new StringBuilder("CASE acctId");
        for (int i = 0; i < count; i++)
            sb.append(" WHEN ? THEN ").append(i);
        return sb.append(" ELSE ").append(count).append(" END")
                .toString();
    }
    /** "5 of 7" position label for the server menu title. */
    public static String serverPositionLabel(int pos, int count) {
        if (count <= 0) return "";
        int p = Math.max(0, Math.min(pos, count - 1));
        return (p + 1) + " of " + count;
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

    /** Rating 1 decimal without String.format (bind hot path). */
    public static String formatRating(double r) {
        long t = Math.round(r * 10);
        return (t / 10) + "." + Math.abs(t % 10);
    }
    /** Resume clock m:ss / h:mm:ss without String.format. */
    public static String formatClockMs(long ms) {
        long sec = Math.max(0, ms / 1000);
        long m = sec / 60, ss = sec % 60;
        String s2 = ss < 10 ? "0" + ss : "" + ss;
        if (m < 60) return m + ":" + s2;
        long mm = m % 60;
        return (m / 60) + ":" + (mm < 10 ? "0" + mm : "" + mm)
                + ":" + s2;
    }
    /**
     * Continue grouping (Ahmed 2026-12-16: E01 E02 E03 of the
     * same series filled Continue; one series, latest resume).
     * History is newest-first, so the FIRST row of each group is
     * the latest episode and wins; later episodes of the same
     * series are dropped from Continue (history/resume kept).
     * Group = linked series key when known; else the episode
     * name stem (DOCTOR.S1.E03 -> doctor) scoped to the account
     * in the key, so unlinked/imported history still collapses.
     * Non-episodes group by their own key (unchanged).
     */
    public static String continueGroupKey(int kind, String key,
            String seriesKey, String name) {
        if (kind != 3) return "key:" + key;
        if (seriesKey != null && !seriesKey.isEmpty())
            return "series:" + seriesKey;
        String acct = "";
        if (key != null) {
            String[] p = key.split(":", 3);
            if (p.length == 3) acct = p[0];
        }
        return "epstem:" + acct + ":" + episodeStem(name);
    }

    /** Series stem of an episode title: strip SxxExx / NxNN /
     *  "episode N" tail, lower-case, collapse separators. */
    public static String episodeStem(String name) {
        String s = name == null ? "" : name.trim().toLowerCase(
                java.util.Locale.ROOT);
        s = s.replaceFirst(
                "[ ._-]*s\\d{1,2}[ ._-]?e\\d{1,3}.*$", "");
        s = s.replaceFirst("[ ._-]*\\d{1,2}x\\d{1,3}.*$", "");
        s = s.replaceFirst(
                "[ ._-]*(episode|ep|part|e)[ ._-]*\\d{1,3}.*$",
                "");
        s = s.replaceAll("[^a-z0-9\\u0600-\\u06ff]+", " ").trim();
        return s;
    }

    /** Watch progress % (0-100), -1 when duration unknown. */
    public static int progressPct(long posMs, long durMs) {
        if (posMs <= 0 || durMs <= 0) return -1;
        long pct = posMs * 100 / durMs;
        return pct < 0 ? 0 : pct > 100 ? 100 : (int) pct;
    }
    /** Bar fill width %: unknown (-1) = track only, no fill
     *  (never invent progress); a started item shows at
     *  least 2% so the fill is visible at couch distance. */
    public static int progressFillPct(int pct) {
        if (pct < 0) return -1;
        return pct < 2 ? 2 : Math.min(100, pct);
    }
    /** Grouped count 402,097 without String.format. */
    public static String formatGrouped(long n) {
        if (n < 1000 && n > -1000) return "" + n;
        String digits = "" + Math.abs(n);
        StringBuilder sb = new StringBuilder();
        if (n < 0) sb.append('-');
        int first = digits.length() % 3;
        if (first > 0) sb.append(digits, 0, first);
        for (int i = first; i < digits.length(); i += 3) {
            if (sb.length() > (n < 0 ? 1 : 0)) sb.append(',');
            sb.append(digits, i, i + 3);
        }
        return sb.toString();
    }

    /** Paging should load the next page before the user reaches
     *  the end of the loaded window. */
    public static boolean nearWindowEnd(int first, int visible,
            int windowCount, int margin) {
        return windowCount > 0
                && first + Math.max(0, visible) >= windowCount - margin;
    }
}
