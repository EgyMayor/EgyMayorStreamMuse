package com.egymayor.muse;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/**
 * EgyMayor brand: near-black neutral surfaces, ONE accent colour
 * (Settings > Theme colour; default EgyMayor red from the icon).
 * Focus is unmistakable from across the room in every theme.
 */
final class Ui {
    // Calm near-black + ONE accent (v0.9.9 polish; colour is
    // user-chosen since v0.9.17): neutral surfaces, no neon glow.
    // Selected = accent fill, focused/hover = accent outline,
    // neither changes size.
    static final int BG     = Color.rgb(10, 11, 14);
    static final int SURF   = Color.rgb(20, 22, 27);    // card / row
    static final int SURF2  = Color.rgb(29, 32, 39);    // focused / raised
    static final int SURF3  = Color.rgb(38, 42, 51);    // pressed
    static final int TXT    = Color.rgb(243, 244, 246);
    static final int DIM    = Color.rgb(166, 170, 179);
    static final int FAINT  = Color.rgb(116, 121, 132);
    // Mutable: applyTheme() recolours the whole app immediately.
    // Every accent use in the app goes through these fields
    // (audited: no hard-coded red outside the launcher icon,
    // which stays red as the brand mark).
    static int ACCENT = ThemeLogic.accent(0);      // EgyMayor red
    static int ACCENT_D = ThemeLogic.accentDark(0);
    static int ON_ACCENT = ThemeLogic.onAccent(0); // text on accent fill
    static int SEL_FILL = ThemeLogic.selFill(0);
    static String themeName = ThemeLogic.name(0);

    /** Apply a theme colour by name (unknown = Red). Clears the
     *  cached drawable templates so rebuilt screens use the new
     *  accent; callers rebuild their screen right after. */
    static void applyTheme(String name) {
        int i = ThemeLogic.indexOf(name);
        themeName = ThemeLogic.name(i);
        ACCENT = ThemeLogic.accent(i);
        ACCENT_D = ThemeLogic.accentDark(i);
        ON_ACCENT = ThemeLogic.onAccent(i);
        SEL_FILL = ThemeLogic.selFill(i);
        focusTpl = catSelTpl = catTpl = pillSelTpl = pillTpl = null;
    }
    static final int GOLD   = Color.rgb(245, 197, 66);
    static final int ERR    = Color.rgb(255, 191, 94);
    static final int LINE   = Color.rgb(38, 41, 50);

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    static GradientDrawable round(Context c, int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    static GradientDrawable round(Context c, int fill, int stroke) {
        return round(c, fill, stroke, 12);
    }

    // Drawable templates are built ONCE and cloned via ConstantState:
    // building StateList+Ripple+Gradient drawables per row bind (the
    // category adapter did it for every visible row, every scroll
    // frame) is allocation + invalidation churn = visible flicker.
    private static android.graphics.drawable.Drawable.ConstantState
            focusTpl, catSelTpl, catTpl, pillSelTpl, pillTpl;

    private static android.graphics.drawable.Drawable clone(
            android.graphics.drawable.Drawable.ConstantState cs) {
        return cs == null ? null : cs.newDrawable();
    }

    /** Row/card background: focus/hover/pressed = accent OUTLINE
     *  ONLY, transparent fill (Ahmed repeated: focused Movies
     *  looked selected while Live was selected). Selection fill
     *  is separate and only on the selected tab/category. */
    static android.graphics.drawable.Drawable focusBg(Context c) {
        if (focusTpl != null) return clone(focusTpl);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered}, round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_pressed}, round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{}, round(c, SURF, LINE, 10));
        android.graphics.drawable.Drawable d = ripple(c, s, 10);
        focusTpl = d.getConstantState();
        return d;
    }

    static android.graphics.drawable.Drawable ripple(
            Context c, android.graphics.drawable.Drawable content, int radiusDp) {
        // No ripple: it is a fill on press and made focused/
        // pressed controls look selected (Ahmed). Outline only.
        return content;
    }

    /** Pill button background (tabs, top bar, player controls). */
    static android.graphics.drawable.Drawable pillBg(Context c, boolean selected) {
        if (selected && pillSelTpl != null) return clone(pillSelTpl);
        if (!selected && pillTpl != null) return clone(pillTpl);
        StateListDrawable s = new StateListDrawable();
        if (selected) {
            s.addState(new int[]{android.R.attr.state_focused}, round(c, ACCENT, ON_ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_hovered}, round(c, ACCENT, ON_ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_pressed}, round(c, ACCENT, ON_ACCENT, 10));
            s.addState(new int[]{}, round(c, ACCENT, 0, 10));
        } else {
            s.addState(new int[]{android.R.attr.state_focused}, round(c, Color.TRANSPARENT, ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_hovered}, round(c, Color.TRANSPARENT, ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_pressed}, round(c, Color.TRANSPARENT, ACCENT, 10));
            s.addState(new int[]{}, round(c, SURF, LINE, 10));
        }
        android.graphics.drawable.Drawable d = ripple(c, s, 10);
        if (selected) pillSelTpl = d.getConstantState();
        else pillTpl = d.getConstantState();
        return d;
    }

    /** Selected category: persistent accent-tinted surface, focus adds ring. */
    static android.graphics.drawable.Drawable catBg(Context c, boolean selected) {
        if (selected && catSelTpl != null) return clone(catSelTpl);
        if (!selected && catTpl != null) return clone(catTpl);
        int selFill = SEL_FILL;
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                round(c, selected ? selFill : Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered},
                round(c, selected ? selFill : Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_pressed},
                round(c, selected ? selFill : Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{}, selected ? round(c, selFill, ACCENT_D, 10)
                : round(c, Color.TRANSPARENT, 0, 10));
        android.graphics.drawable.Drawable d = ripple(c, s, 10);
        if (selected) catSelTpl = d.getConstantState();
        else catTpl = d.getConstantState();
        return d;
    }

    /** Slim text-labelled control: fixed 38dp height so every
     *  control in a row aligns; label never wraps. */
    static Button button(Context c, String label) {
        Button b = new Button(c);
        b.setText(label); b.setTextColor(TXT); b.setTextSize(14);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setBackground(pillBg(c, false));
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinHeight(dp(c, 38)); b.setMinimumHeight(dp(c, 38));
        b.setMinWidth(0); b.setMinimumWidth(0);
        return b;
    }

    static Button primaryButton(Context c, String label) {
        Button b = button(c, label);
        b.setBackground(pillBg(c, true));
        b.setTextColor(ON_ACCENT);
        b.setTextSize(15);
        return b;
    }

    static EditText field(Context c, String hint, boolean password) {
        EditText e = new EditText(c);
        e.setHint(hint); e.setHintTextColor(FAINT); e.setTextColor(TXT); e.setTextSize(15);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered}, round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{}, round(c, SURF, LINE, 10));
        e.setBackground(s);
        e.setPadding(dp(c, 16), dp(c, 7), dp(c, 16), dp(c, 7));
        e.setMinHeight(dp(c, 38)); e.setMinimumHeight(dp(c, 38));
        e.setSingleLine(true);
        if (password) e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    /** Tint a SeekBar/ProgressBar with the theme accent (their
     *  platform default is a fixed teal/blue that would clash). */
    static void tintBar(android.widget.ProgressBar bar) {
        android.content.res.ColorStateList a =
                android.content.res.ColorStateList.valueOf(ACCENT);
        bar.setProgressTintList(a);
        bar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(LINE));
        bar.setIndeterminateTintList(a);
        if (bar instanceof android.widget.SeekBar)
            ((android.widget.SeekBar) bar).setThumbTintList(a);
    }

    /** Vertical scrim gradient for player overlays. */
    static GradientDrawable scrim(boolean top) {
        GradientDrawable g = new GradientDrawable(
                top ? GradientDrawable.Orientation.TOP_BOTTOM
                    : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.argb(200, 0, 0, 0), Color.TRANSPARENT});
        return g;
    }

    // Bundled Arabic font (Noto Naskh Arabic, OFL, subset) for Quran
    // rows: some TV boxes ship a font without Arabic glyphs and
    // reciter/surah names would render as boxes. Loaded once from
    // res/raw via a cache file (Typeface.createFromFile, API 24+).
    private static android.graphics.Typeface quranRegular, quranBold;
    private static boolean quranFontTried;

    static android.graphics.Typeface quranFont(Context c, boolean bold) {
        if (!quranFontTried) {
            quranFontTried = true;
            quranRegular = loadRawFont(c, "quran_arabic_regular");
            quranBold = loadRawFont(c, "quran_arabic_bold");
        }
        android.graphics.Typeface t = bold ? quranBold : quranRegular;
        if (t != null) return t;
        return bold ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT;
    }

    private static android.graphics.Typeface loadRawFont(Context c,
            String name) {
        try {
            int id = c.getResources().getIdentifier(name, "raw",
                    c.getPackageName());
            if (id == 0) return null;
            java.io.File f = new java.io.File(c.getCacheDir(),
                    name + ".ttf");
            if (!f.isFile() || f.length() == 0) {
                try (java.io.InputStream in =
                        c.getResources().openRawResource(id);
                     java.io.FileOutputStream out =
                        new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            return android.graphics.Typeface.createFromFile(f);
        } catch (Exception e) {
            return null;
        }
    }

    static void pad(View v, Context c, int dp) {
        int p = dp(c, dp); v.setPadding(p, p, p, p);
    }

    /**
     * Every dialog/menu builder in the app (season/episode, sort,
     * account, settings pickers, player MENU, updater...): themed
     * near-black + accent via R.style.AppDialog, then re-tinted at
     * show time to the user's chosen Theme colour. No platform
     * blue/white dialog anywhere.
     */
    /** Smooth scroll everywhere (Ahmed): wheel = eased
     *  smoothScrollBy, touch fling + D-pad untouched, no
     *  fading-edge/cache flash, no overscroll jump. */
    static void smoothList(android.widget.AbsListView lv) {
        if (lv == null) return;
        lv.setSmoothScrollbarEnabled(true);
        lv.setFastScrollEnabled(false);
        lv.setFadingEdgeLength(0);
        lv.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);
        lv.setScrollingCacheEnabled(false);
        lv.setAnimationCacheEnabled(false);
        lv.setOnGenericMotionListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_SCROLL) {
                float dy = e.getAxisValue(
                        android.view.MotionEvent.AXIS_VSCROLL);
                if (dy != 0) {
                    lv.smoothScrollBy((int) (-dy * dp(lv.getContext(), 90)), 140);
                    return true;
                }
            }
            return false;
        });
    }

    static android.app.AlertDialog.Builder dialog(Context c) {
        return new ThemedBuilder(c);
    }

    private static final class ThemedBuilder
            extends android.app.AlertDialog.Builder {
        ThemedBuilder(Context c) { super(c, R.style.AppDialog); }

        @Override public android.app.AlertDialog show() {
            android.app.AlertDialog d = super.show();
            styleDialog(d);
            return d;
        }

        @Override public android.app.AlertDialog create() {
            android.app.AlertDialog d = super.create();
            d.setOnShowListener(x -> styleDialog(d));
            return d;
        }
    }

    /** Dialog list-row background: checked = accent-tinted fill,
     *  focus/hover = accent ring, neither changes size. */
    static android.graphics.drawable.Drawable dialogRowBg(Context c) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_checked,
                android.R.attr.state_focused},
                round(c, SEL_FILL, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_checked},
                round(c, SEL_FILL, ACCENT_D, 10));
        s.addState(new int[]{android.R.attr.state_focused},
                round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered},
                round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_pressed},
                round(c, Color.TRANSPARENT, ACCENT, 10));
        s.addState(new int[]{}, round(c, Color.TRANSPARENT, 0, 10));
        return ripple(c, s, 10);
    }

    /**
     * Restyle a shown dialog to the app theme: near-black rounded
     * window, clear title/message text, accent buttons, themed
     * list selector/divider, accent-tinted radio/check indicators
     * with clear 16sp rows (mouse/remote/touch all clickable,
     * 48dp targets). Custom-view dialogs keep their own themed
     * content; only platform parts (title/message/buttons/list/
     * checked rows) are touched.
     */
    static void styleDialog(android.app.AlertDialog d) {
        if (d == null) return;
        Context c = d.getContext();
        try {
            android.view.Window w = d.getWindow();
            if (w != null) {
                android.graphics.drawable.Drawable bg =
                        w.getDecorView().getBackground();
                boolean transparent = bg instanceof
                        android.graphics.drawable.ColorDrawable
                        && ((android.graphics.drawable.ColorDrawable) bg)
                                .getAlpha() == 0;
                if (!transparent)
                    w.setBackgroundDrawable(round(c, SURF, LINE, 16));
                int screenW = c.getResources().getDisplayMetrics()
                        .widthPixels;
                int want = Math.min(dp(c, 640),
                        (int) (screenW * 0.92f));
                w.setLayout(want,
                        android.view.ViewGroup.LayoutParams
                                .WRAP_CONTENT);
            }
        } catch (Exception ignored) { }
        android.view.View decor = d.getWindow() == null ? null
                : d.getWindow().getDecorView();
        if (decor != null) styleDialogTree(c, decor, d.getListView());
        // List rows may bind after show; restyle once laid out so
        // recycled checked rows carry the accent tint too.
        android.widget.ListView lv = d.getListView();
        if (lv != null) {
            lv.setSelector(dialogRowBg(c));
            lv.setDivider(new android.graphics.drawable
                    .ColorDrawable(LINE));
            lv.setDividerHeight(Math.max(1, dp(c, 1)));
            lv.setCacheColorHint(SURF);
            lv.setBackgroundColor(SURF);
            lv.setItemsCanFocus(false);
            smoothList(lv);
            lv.setPadding(0, 0, 0, dp(c, 12));
            lv.setClipToPadding(false);
            lv.post(() -> styleDialogTree(c, lv, lv));
        }
    }

    private static void styleDialogTree(Context c, android.view.View v,
            android.widget.ListView dialogList) {
        int id = v.getId();
        if (v instanceof android.widget.CheckedTextView) {
            android.widget.CheckedTextView ct =
                    (android.widget.CheckedTextView) v;
            ct.setTextColor(TXT);
            ct.setTextSize(16);
            ct.setMinHeight(dp(c, 44));
            ct.setGravity(android.view.Gravity.CENTER_VERTICAL);
            ct.setPadding(dp(c, 20), dp(c, 6), dp(c, 20),
                    dp(c, 6));
            ct.setCheckMarkTintList(
                    android.content.res.ColorStateList.valueOf(ACCENT));
            ct.setBackground(dialogRowBg(c));
            // NEVER clickable: a clickable row child consumes the
            // mouse/touch ACTION_UP, so the dialog ListView never
            // fires onItemClick (Ahmed v0.9.20: surah resume /
            // Continue surahs / episode / every menu "can't
            // click" with mouse, D-pad OK still worked). The
            // ListView owns item clicks; rows only paint state.
            // Only the dialog's OWN list rows: custom-view lists
            // (seasons/episodes) carry direct row listeners and
            // must stay clickable.
            if (v.getParent() == dialogList) {
                ct.setClickable(false);
                ct.setFocusable(false);
            }
        } else if (v instanceof TextView
                && v.getParent() == dialogList) {
            // Plain dialog list row: same rule as CheckedTextView
            // above — ListView owns the click.
            v.setClickable(false);
            v.setFocusable(false);
            ((TextView) v).setTextColor(TXT);
        } else if (id == android.R.id.title
                && v instanceof TextView) {
            TextView t = (TextView) v;
            t.setTextColor(TXT);
            t.setTextSize(18);
            t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            t.setSingleLine(false);
            t.setMaxLines(2);
        } else if (id == android.R.id.message
                && v instanceof TextView) {
            TextView t = (TextView) v;
            t.setTextColor(DIM);
            t.setTextSize(15);
        } else if ((id == android.R.id.button1
                || id == android.R.id.button2
                || id == android.R.id.button3)
                && v instanceof Button) {
            Button b = (Button) v;
            b.setTextColor(ACCENT);
            b.setTextSize(15);
            b.setAllCaps(false);
            b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            b.setBackground(pillBg(c, false));
            b.setMinHeight(dp(c, 44));
            b.setMinimumHeight(dp(c, 44));
            b.setPadding(dp(c, 18), dp(c, 6), dp(c, 18), dp(c, 6));
        } else if (v instanceof android.widget.SeekBar) {
            tintBar((android.widget.SeekBar) v);
        } else if (v instanceof android.widget.ProgressBar) {
            tintBar((android.widget.ProgressBar) v);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                styleDialogTree(c, g.getChildAt(i), dialogList);
        }
    }

    /**
     * Show a menu dialog whose list wraps cyclically on the D-pad:
     * Down on the last item goes to the first, Up on the first goes
     * to the last (Ahmed: menus must be cyclic). Mouse/touch/wheel
     * behaviour is unchanged. Long content lists do NOT use this.
     */
    static android.app.AlertDialog showCyclic(
            android.app.AlertDialog.Builder b) {
        android.app.AlertDialog d = b.create();
        d.show();
        android.widget.ListView lv = d.getListView();
        if (lv != null) {
            lv.setOnKeyListener((v, key, ev) -> {
                if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN)
                    return false;
                if (key != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                        && key != android.view.KeyEvent.KEYCODE_DPAD_UP)
                    return false;
                int count = lv.getAdapter() == null ? 0
                        : lv.getAdapter().getCount();
                if (count <= 1) return false;
                int sel = lv.getSelectedItemPosition();
                if (sel < 0) sel = lv.getCheckedItemPosition();
                if (sel < 0) return false;
                int next = StartLogic.cycleIndex(sel,
                        key == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                                ? 1 : -1, count);
                boolean wraps = (key == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                        && sel == count - 1)
                        || (key == android.view.KeyEvent.KEYCODE_DPAD_UP
                        && sel == 0);
                if (!wraps) return false; // normal step: let ListView do it
                lv.setSelection(next);
                return true;
            });
        }
        return d;
    }
}
