package com.egymayor.muse;

/**
 * ONE highlight, total, app-wide (Ahmed, repeated: v0.9.26
 * screenshot showed THREE at once — Live selected fill + Series
 * focus outline + Quran mouse-hover outline).
 *
 * Selected fill, D-pad focus, mouse hover and press are four
 * independent Android state systems; painting each on its own
 * view gives up to four red highlights on one screen. Instead a
 * single arbiter owns the NAVIGATION highlight: the view that
 * MOST RECENTLY gained focus/press is the only outlined view.
 * Applied state is different (Ahmed 2026-12-18, highlight
 * wrong/disappears in both lists): the applied category /
 * season / playing episode fill must stay visible while the
 * other list is being browsed, and the selected tab fill
 * must stay while a list/search owns focus. Only another
 * header pill (tab/control focus) suppresses a pill fill --
 * that was the original three-reds screenshot. When the
 * owner releases, the outline falls back to a still-focused
 * view if any, else nobody.
 *
 * Pure logic (ids are opaque view identities) so LogicTest can
 * prove the screenshot scenario: selected=Live, focus=Series,
 * hover=Quran -> exactly one visible highlight (Quran, latest).
 */
final class HighlightLogic {
    private HighlightLogic() { }

    /** Latest-claim arbiter. Owner id < 0 = nobody (selection shows). */
    // Kinds mirror Ui.HighlightDrawable kinds.
    static final int KIND_PILL = 0, KIND_CAT = 1, KIND_ROW = 2,
            KIND_FIELD = 3, KIND_DIALOG = 4, KIND_ARROW = 5;

    static final class Arbiter {
        private int owner = -1;
        private int ownerKind = -1;

        int owner() { return owner; }
        int ownerKind() { return ownerKind; }

        /** A view gained focus/press: it becomes THE outline. */
        int claim(int id) { return claim(id, -1); }
        int claim(int id, int kind) {
            if (id >= 0) { owner = id; ownerKind = kind; }
            return owner;
        }
        /** Owner view gone/hidden/no longer active: drop it so
         *  it cannot suppress every highlight on screen. */
        int clearStale(int fallback, int fallbackKind) {
            owner = fallback; ownerKind = fallbackKind;
            return owner;
        }

        /**
         * A view lost focus/hover/press. Only the owner releasing
         * matters; fall back to {@code stillFocused} (a view that
         * still holds D-pad focus, or -1) so the focus ring comes
         * back when the mouse leaves, else nobody (selected fill).
         */
        int release(int id, int stillFocused) {
            return release(id, stillFocused, -1);
        }
        int release(int id, int stillFocused, int focusedKind) {
            if (owner == id) {
                owner = stillFocused; ownerKind = focusedKind;
            }
            return owner;
        }

        /** Is {@code id} the one visible highlight right now? */
        boolean isHighlighted(int id) { return id >= 0 && owner == id; }

        /**
         * May a selected/checked fill paint? Only when nobody else
         * owns the highlight (owner is itself or nobody).
         */
        boolean selectionMayPaint(int selectedId) {
            return selectionMayPaint(selectedId, KIND_PILL);
        }
        /** Applied fill by kind: category/dialog (applied
         *  category, season, playing item) always paints, in
         *  BOTH lists at once; a header pill fill yields only
         *  to another pill; a plain row selection paints only
         *  as the navigation outline owner. */
        boolean selectionMayPaint(int selectedId, int kind) {
            return selectionMayPaint(selectedId, kind, false);
        }
        /** Applied row (previewing/playing item): explicit
         *  state, like applied category/episode. It paints
         *  even while another view owns the navigation
         *  outline and even in touch/mouse mode, where
         *  AbsListView never sets state_selected on the
         *  clicked row (preview played, no row highlight). */
        boolean selectionMayPaint(int selectedId, int kind,
                boolean applied) {
            if (applied) return true;
            if (owner < 0 || owner == selectedId) return true;
            if (kind == KIND_CAT || kind == KIND_DIALOG)
                return true;
            if (kind == KIND_PILL)
                return ownerKind != KIND_PILL;
            return false;
        }
    }

    /**
     * Which category entry is the playing item's category?
     * Exact identity (acctId|rawCat) first: category NAMES
     * repeat across servers, so name matching highlighted
     * the first same-named category of another server.
     * Name fallback only when no id was handed over
     * (catch-up/Quran/old launch), trimmed and allowing
     * the "X · " server prefix on either side. -1 = none
     * (All/Favourites list, unknown category).
     */
    static int currentCatEntry(java.util.List<String> ids,
            String curId, java.util.List<String> labels,
            String curLabel) {
        if (curId != null && !curId.isEmpty()) {
            // Identity known: exact only, never name, or a
            // same-named category elsewhere wins by order.
            if (ids != null)
                for (int i = 0; i < ids.size(); i++)
                    if (curId.equals(ids.get(i))) return i;
            return -1;
        }
        if (curLabel == null || labels == null) return -1;
        String cur = curLabel.trim();
        if (cur.isEmpty() || cur.equals("All")) return -1;
        for (int i = 0; i < labels.size(); i++) {
            String name = labels.get(i) == null ? ""
                    : labels.get(i).trim();
            // Strip the trailing "  ·  count" the dialog adds.
            int dot = name.lastIndexOf("  ·  ");
            if (dot > 0) name = name.substring(0, dot).trim();
            if (name.equals(cur)
                    || cur.endsWith(" · " + name)
                    || name.endsWith(" · " + cur)) return i;
        }
        return -1;
    }

    /**
     * Count visible highlights for a screen state, for tests:
     * selected fill paints iff selectionMayPaint, focus outline
     * paints iff focus is owner, hover outline iff hover is owner.
     * With the arbiter this is always exactly 1 when anything is
     * selected/focused/hovered.
     */
    static int visibleCount(Arbiter a, int selected, int focused,
            int hovered) {
        int n = 0;
        if (selected >= 0 && a.selectionMayPaint(selected)) n++;
        if (focused >= 0 && focused != selected
                && a.isHighlighted(focused)) n++;
        if (hovered >= 0 && hovered != selected && hovered != focused
                && a.isHighlighted(hovered)) n++;
        return n;
    }
}
