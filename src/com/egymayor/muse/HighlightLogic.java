package com.egymayor.muse;

/**
 * ONE highlight, total, app-wide (Ahmed, repeated: v0.9.26
 * screenshot showed THREE at once — Live selected fill + Series
 * focus outline + Quran mouse-hover outline).
 *
 * Selected fill, D-pad focus, mouse hover and press are four
 * independent Android state systems; painting each on its own
 * view gives up to four red highlights on one screen. Instead a
 * single arbiter owns the highlight: the view that MOST RECENTLY
 * gained focus/hover/press is the only highlighted view, and
 * selected/checked fill is suppressed while another view owns
 * it. When the owner releases (focus moves, mouse leaves), the
 * highlight falls back to a still-focused view if any, else to
 * the selected/checked fill — never two at once.
 *
 * Pure logic (ids are opaque view identities) so LogicTest can
 * prove the screenshot scenario: selected=Live, focus=Series,
 * hover=Quran -> exactly one visible highlight (Quran, latest).
 */
final class HighlightLogic {
    private HighlightLogic() { }

    /** Latest-claim arbiter. Owner id < 0 = nobody (selection shows). */
    static final class Arbiter {
        private int owner = -1;

        int owner() { return owner; }

        /** A view gained focus/hover/press: it becomes THE highlight. */
        int claim(int id) {
            if (id >= 0) owner = id;
            return owner;
        }

        /**
         * A view lost focus/hover/press. Only the owner releasing
         * matters; fall back to {@code stillFocused} (a view that
         * still holds D-pad focus, or -1) so the focus ring comes
         * back when the mouse leaves, else nobody (selected fill).
         */
        int release(int id, int stillFocused) {
            if (owner == id) owner = stillFocused;
            return owner;
        }

        /** Is {@code id} the one visible highlight right now? */
        boolean isHighlighted(int id) { return id >= 0 && owner == id; }

        /**
         * May a selected/checked fill paint? Only when nobody else
         * owns the highlight (owner is itself or nobody).
         */
        boolean selectionMayPaint(int selectedId) {
            return owner < 0 || owner == selectedId;
        }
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
