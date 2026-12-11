package com.egymayor.muse;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/** Brand palette: red accent carried from the icon into the UI. */
final class Ui {
    static final int BG = Color.rgb(15, 17, 21);
    static final int SURF = Color.rgb(27, 31, 39);
    static final int SURF2 = Color.rgb(40, 45, 56);
    static final int TXT = Color.rgb(236, 238, 242);
    static final int DIM = Color.rgb(160, 166, 178);
    static final int ACCENT = Color.rgb(233, 58, 75);
    static final int ERR = Color.rgb(255, 191, 94);

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    static GradientDrawable round(Context c, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(c, 10));
        if (stroke != 0) g.setStroke(dp(c, 2), stroke);
        return g;
    }

    /** Focus-visible background: accent ring + lighter surface when focused. */
    static StateListDrawable focusBg(Context c) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(c, SURF2, ACCENT));
        s.addState(new int[]{android.R.attr.state_pressed}, round(c, SURF2, ACCENT));
        s.addState(new int[]{}, round(c, SURF, 0));
        return s;
    }

    static Button button(Context c, String label) {
        Button b = new Button(c);
        b.setText(label); b.setTextColor(TXT); b.setTextSize(16);
        b.setBackground(focusBg(c));
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        b.setAllCaps(false);
        return b;
    }

    static EditText field(Context c, String hint, boolean password) {
        EditText e = new EditText(c);
        e.setHint(hint); e.setHintTextColor(DIM); e.setTextColor(TXT); e.setTextSize(17);
        e.setBackground(focusBg(c));
        e.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        e.setSingleLine(true);
        if (password) e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    static void pad(View v, Context c, int dp) {
        int p = dp(c, dp); v.setPadding(p, p, p, p);
    }
}
