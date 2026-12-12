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
 * EgyMayor brand: near-black neutral surfaces, red accent from the icon.
 * No blue tint anywhere; focus is unmistakable from across the room.
 */
final class Ui {
    // Calm near-black + ONE red accent (v0.9.9 polish): neutral
    // surfaces, no blue/purple tint, no neon glow. Selected = red
    // fill, focused/hover = red outline, neither changes size.
    static final int BG     = Color.rgb(10, 11, 14);
    static final int SURF   = Color.rgb(20, 22, 27);    // card / row
    static final int SURF2  = Color.rgb(29, 32, 39);    // focused / raised
    static final int SURF3  = Color.rgb(38, 42, 51);    // pressed
    static final int TXT    = Color.rgb(243, 244, 246);
    static final int DIM    = Color.rgb(166, 170, 179);
    static final int FAINT  = Color.rgb(116, 121, 132);
    static final int ACCENT = Color.rgb(217, 45, 62);   // EgyMayor red
    static final int ACCENT_D = Color.rgb(160, 32, 46);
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

    /** Row/card background: red ring + raised surface on focus/hover,
     *  ripple on touch/mouse press. */
    static android.graphics.drawable.Drawable focusBg(Context c) {
        if (focusTpl != null) return clone(focusTpl);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(c, SURF2, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered}, round(c, SURF2, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_pressed}, round(c, SURF3, ACCENT, 10));
        s.addState(new int[]{}, round(c, SURF, LINE, 10));
        android.graphics.drawable.Drawable d = ripple(c, s, 10);
        focusTpl = d.getConstantState();
        return d;
    }

    static android.graphics.drawable.Drawable ripple(
            Context c, android.graphics.drawable.Drawable content, int radiusDp) {
        android.content.res.ColorStateList tint =
                android.content.res.ColorStateList.valueOf(Color.argb(70, 233, 58, 75));
        return new android.graphics.drawable.RippleDrawable(
                tint, content, round(c, Color.WHITE, 0, radiusDp));
    }

    /** Pill button background (tabs, top bar, player controls). */
    static android.graphics.drawable.Drawable pillBg(Context c, boolean selected) {
        if (selected && pillSelTpl != null) return clone(pillSelTpl);
        if (!selected && pillTpl != null) return clone(pillTpl);
        StateListDrawable s = new StateListDrawable();
        if (selected) {
            s.addState(new int[]{android.R.attr.state_focused}, round(c, ACCENT, TXT, 10));
            s.addState(new int[]{android.R.attr.state_hovered}, round(c, ACCENT, TXT, 10));
            s.addState(new int[]{android.R.attr.state_pressed}, round(c, ACCENT_D, TXT, 10));
            s.addState(new int[]{}, round(c, ACCENT, 0, 10));
        } else {
            s.addState(new int[]{android.R.attr.state_focused}, round(c, SURF2, ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_hovered}, round(c, SURF2, ACCENT, 10));
            s.addState(new int[]{android.R.attr.state_pressed}, round(c, SURF3, ACCENT, 10));
            s.addState(new int[]{}, round(c, SURF, LINE, 10));
        }
        android.graphics.drawable.Drawable d = ripple(c, s, 10);
        if (selected) pillSelTpl = d.getConstantState();
        else pillTpl = d.getConstantState();
        return d;
    }

    /** Selected category: persistent red-tinted surface, focus adds ring. */
    static android.graphics.drawable.Drawable catBg(Context c, boolean selected) {
        if (selected && catSelTpl != null) return clone(catSelTpl);
        if (!selected && catTpl != null) return clone(catTpl);
        int selFill = Color.rgb(52, 24, 29);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                round(c, selected ? selFill : SURF2, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered},
                round(c, selected ? selFill : SURF2, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_pressed}, round(c, SURF3, ACCENT, 10));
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
        b.setTextSize(15);
        return b;
    }

    static EditText field(Context c, String hint, boolean password) {
        EditText e = new EditText(c);
        e.setHint(hint); e.setHintTextColor(FAINT); e.setTextColor(TXT); e.setTextSize(15);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(c, SURF2, ACCENT, 10));
        s.addState(new int[]{android.R.attr.state_hovered}, round(c, SURF2, ACCENT, 10));
        s.addState(new int[]{}, round(c, SURF, LINE, 10));
        e.setBackground(s);
        e.setPadding(dp(c, 16), dp(c, 7), dp(c, 16), dp(c, 7));
        e.setMinHeight(dp(c, 38)); e.setMinimumHeight(dp(c, 38));
        e.setSingleLine(true);
        if (password) e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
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
