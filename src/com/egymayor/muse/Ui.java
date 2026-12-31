package com.egymayor.muse;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
    // Own callbacks: java.util.function needs API 24+.
    interface StrAction { void run(String s); }
    interface StrFn { String get(); }
    interface IntAction { void run(int i); }
    interface LongAction { void run(long v); }
    interface CharAction { void run(char[] c); }

    /** Sample the video surface for a uniform green frame
     *  (decoder colour/stride failure: rendering-start
     *  fires, so every no-picture watchdog counted the
     *  green screen as picture and learned the form as a
     *  winner). Result: 1 = uniform green, 0 = real
     *  picture, -1 = no verdict (old Android, hardware
     *  overlay copy refused, surface gone). No verdict
     *  changes nothing. API 26+ PixelCopy of the
     *  SurfaceView into a small bitmap, grid-sampled;
     *  one copy per call, never per frame. */
    static void sampleGreenFrame(android.view.SurfaceView sv,
            android.os.Handler handler, IntAction done) {
        if (sv == null || android.os.Build.VERSION.SDK_INT < 26
                || sv.getWidth() <= 0 || sv.getHeight() <= 0) {
            done.run(-1);
            return;
        }
        final android.graphics.Bitmap bmp;
        try {
            bmp = android.graphics.Bitmap.createBitmap(
                    128, 72, android.graphics.Bitmap.Config.ARGB_8888);
        } catch (Throwable t) { done.run(-1); return; }
        try {
            android.view.PixelCopy.request(sv, bmp, result -> {
                int verdict = -1;
                try {
                    if (result == android.view.PixelCopy.SUCCESS) {
                        // Dense grid: green curtains are
                        // narrow vertical stripes a sparse
                        // 8x5 grid blended/missed.
                        int[] samples = new int[32 * 18];
                        int n = 0;
                        for (int gy = 0; gy < 18; gy++)
                            for (int gx = 0; gx < 32; gx++)
                                samples[n++] = bmp.getPixel(
                                        2 + gx * 4, 2 + gy * 4);
                        verdict = StartLogic
                                .isUniformGreenFrame(samples)
                                || StartLogic.isGreenCurtainFrame(
                                        samples, 32, 18)
                                ? 1 : 0;
                    }
                } catch (Throwable ignored) { verdict = -1; }
                try { bmp.recycle(); } catch (Throwable ignored) { }
                done.run(verdict);
            }, handler);
        } catch (Throwable t) {
            try { bmp.recycle(); } catch (Throwable ignored) { }
            done.run(-1);
        }
    }

    /** Coarse frame hash for Built-in old-scene proof:
     *  MediaPlayer has no frame callback, so a frozen
     *  picture with advancing audio tripped no watchdog
     *  (stall needs frozen position, drift needs lag).
     *  PixelCopy 96x54, 24x12 grid, colours quantised
     *  >>3 so encoder dither does not fake motion.
     *  0 = no verdict (API<26, copy refused). */
    static void sampleFrameHash(android.view.SurfaceView sv,
            android.os.Handler handler, LongAction done) {
        if (sv == null || android.os.Build.VERSION.SDK_INT < 26
                || sv.getWidth() <= 0 || sv.getHeight() <= 0) {
            done.run(0);
            return;
        }
        final android.graphics.Bitmap bmp;
        try {
            bmp = android.graphics.Bitmap.createBitmap(
                    96, 54, android.graphics.Bitmap.Config.ARGB_8888);
        } catch (Throwable t) { done.run(0); return; }
        try {
            android.view.PixelCopy.request(sv, bmp, result -> {
                long hash = 0;
                try {
                    if (result == android.view.PixelCopy.SUCCESS) {
                        hash = 1469598103934665603L;
                        for (int gy = 0; gy < 12; gy++)
                            for (int gx = 0; gx < 24; gx++) {
                                int px = bmp.getPixel(
                                        2 + gx * 4, 2 + gy * 4);
                                int q = ((px >> 19) & 0x1F) << 10
                                        | ((px >> 11) & 0x1F) << 5
                                        | ((px >> 3) & 0x1F);
                                hash ^= q;
                                hash *= 1099511628211L;
                            }
                        if (hash == 0) hash = 1;
                    }
                } catch (Throwable ignored) { hash = 0; }
                try { bmp.recycle(); } catch (Throwable ignored) { }
                done.run(hash);
            }, handler);
        } catch (Throwable t) {
            try { bmp.recycle(); } catch (Throwable ignored) { }
            done.run(0);
        }
    }

    // Calm near-black + ONE accent (v0.9.9 polish; colour is
    // user-chosen since v0.9.17): neutral surfaces, no neon glow.
    // Selected = accent fill, focused = white ring (sample),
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
        HighlightDrawable.invalidateAll();
    }
    static final int GOLD   = Color.rgb(245, 197, 66);
    static final int ERR    = Color.rgb(255, 191, 94);
    static final int LINE   = Color.rgb(38, 41, 50);

    private static float cachedDensity;
    static int dp(Context c, int v) {
        // Density only changes with a config change, which
        // recreates the activity; the metrics lookup per call
        // ran in slider draw/drag and every control build.
        float d = cachedDensity;
        if (d <= 0) {
            d = c.getResources().getDisplayMetrics().density;
            cachedDensity = d;
        }
        return (int) (v * d + 0.5f);
    }

    /** Largest physical display mode Android exposes, or
     *  {0,0} (API <23 / no list / vendor failure). This is
     *  the HDMI-side truth the UI metrics are not: Ahmed's
     *  box renders UI at 1280x720 while HDMI AUTO is
     *  1080p60 and the TV/box support 4K. */
    static int[] displayMaxSize(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 23)
            return new int[]{0, 0};
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) c.getSystemService(
                            Context.WINDOW_SERVICE);
            android.view.Display.Mode[] modes = wm
                    .getDefaultDisplay().getSupportedModes();
            int bw = 0, bh = 0;
            for (android.view.Display.Mode m : modes) {
                int w = m.getPhysicalWidth();
                int h = m.getPhysicalHeight();
                if ((long) w * h > (long) bw * bh) {
                    bw = w; bh = h;
                }
            }
            return new int[]{bw, bh};
        } catch (Throwable ignored) {
            return new int[]{0, 0};
        }
    }

    /** DISPLAY row (physical current mode + max supported)
     *  for Info / Error log / Diagnostics, beside SCREEN
     *  (UI plane). A photo then proves whether Android
     *  exposes a 4K mode to the app at all. */
    static String displayModeLabel(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 23)
            return "DISPLAY unknown";
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) c.getSystemService(
                            Context.WINDOW_SERVICE);
            android.view.Display.Mode cur =
                    wm.getDefaultDisplay().getMode();
            int[] max = displayMaxSize(c);
            return StartLogic.displayModeLabel(
                    cur.getPhysicalWidth(),
                    cur.getPhysicalHeight(),
                    cur.getRefreshRate(), max[0], max[1]);
        } catch (Throwable ignored) {
            return "DISPLAY unknown";
        }
    }

    /** True fullscreen (Ahmed 2026-12-14, photo: status + nav
     *  bars over the player on Android 16). The deprecated
     *  SYSTEM_UI flags alone no longer hide the bars on new
     *  Android, so API 30+ goes through WindowInsetsController
     *  (swipe shows them transiently), API 28+ lays out into
     *  the display cutout, and the flags stay as the pre-30
     *  path. Called on window-focus gain and for every dialog
     *  window, so opening a menu never brings the bars back. */
    static void immersive(android.view.Window w) {
        immersive(w, true);
    }

    static void immersive(android.view.Window w,
            boolean decorFits) {
        if (w == null) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                android.view.WindowManager.LayoutParams lp =
                        w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams
                                .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                if (decorFits) w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController ctl =
                        w.getInsetsController();
                if (ctl != null) {
                    ctl.hide(android.view.WindowInsets.Type
                            .statusBars()
                            | android.view.WindowInsets.Type
                                    .navigationBars());
                    ctl.setSystemBarsBehavior(
                            android.view.WindowInsetsController
                                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } catch (Exception ignored) { }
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

    /** Kill platform default focus highlight (cyan ring): it is a
     *  SECOND highlight beside our one arbitrated accent outline
     *  (other app U.noGlow). API 26+; older boxes have no ring. */
    static void noGlow(View v) {
        if (v != null && android.os.Build.VERSION.SDK_INT >= 26)
            v.setDefaultFocusHighlightEnabled(false);
    }

    /** Right-click / context-click (mouse Back, row menu),
     *  API 23+ only: setOnContextClickListener does not
     *  exist on API 21-22 (minSdk 21) and calling it there
     *  throws NoSuchMethodError while building the screen.
     *  Every context-click site goes through here; on
     *  Android 5.0/5.1 the gesture is simply absent and
     *  Back key / long-press still work. */
    static void contextClick(View v, Runnable r) {
        if (v == null || r == null
                || !StartLogic.contextClickSupported(
                        android.os.Build.VERSION.SDK_INT))
            return;
        v.setOnContextClickListener(view -> {
            r.run();
            return true;
        });
    }

    static GradientDrawable round(Context c, int fill, int stroke) {
        return round(c, fill, stroke, 12);
    }

    // ---- ONE highlight, total, app-wide (Ahmed, repeated) ----
    // Selected fill + D-pad focus outline + mouse-hover outline
    // are independent Android states; painting each gave THREE
    // red highlights at once (v0.9.26: Live fill, Series focus,
    // Quran hover). Every background below is a HighlightDrawable
    // arbitrated by HighlightLogic: the view that most recently
    // gained focus/hover/press owns the ONLY highlight, selected/
    // checked fill is suppressed while another view owns it, and
    // releasing falls back to still-focused, else selected fill.
    static final class HighlightDrawable
            extends android.graphics.drawable.Drawable {
        static final int PILL = 0, CAT = 1, ROW = 2, FIELD = 3,
                DIALOG = 4, ARROW = 5;
        private static final HighlightLogic.Arbiter ARBITER =
                new HighlightLogic.Arbiter();
        private static final java.util.Set<HighlightDrawable> LIVE =
                java.util.Collections.newSetFromMap(
                        new java.util.WeakHashMap<>());
        // Small registries so a focus move is O(selected), not
        // O(every row ever created): only selected fills can
        // change paint when the owner changes (suppression),
        // and only a focused view can be the release fallback.
        // Weak keys: a discarded screen's drawables drop out
        // with their views. Membership is maintained at every
        // selected/checked/listSel/focused transition below.
        private static final java.util.Set<HighlightDrawable> SELECTED =
                java.util.Collections.newSetFromMap(
                        new java.util.WeakHashMap<>());
        private static final java.util.Set<HighlightDrawable> FOCUSED =
                java.util.Collections.newSetFromMap(
                        new java.util.WeakHashMap<>());
        private static int nextId = 1;
        private static long claimSeqCounter;
        // validateOwner() runs per row draw; the shown/attached
        // parent walk only needs redoing once per frame-ish,
        // not once per row. Owner changes reset this.
        private static int validatedOwnerId = -1;
        private static long validatedAtMs;

        private static void track(
                java.util.Set<HighlightDrawable> set,
                HighlightDrawable d, boolean in) {
            synchronized (set) {
                if (in) set.add(d); else set.remove(d);
            }
        }

        private final int id = nextId++;
        private final int kind;
        private boolean selected;
        private final float radiusPx, strokePx;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);
        private boolean focused, checked, pressed, listSel;
        private boolean applied; // previewing/playing row
        private boolean activeClaim; // focus/press/list-sel now
        private static java.lang.ref.WeakReference<HighlightDrawable>
                ownerRef;
        private long claimSeq;
        private int alpha = 255;
        // Reused in draw(): allocating RectF per row per frame
        // was pure GC churn on cheap boxes. UI thread only,
        // one drawable per view, so no sharing hazard.
        private final android.graphics.RectF rect =
                new android.graphics.RectF();
        private final android.graphics.RectF rectInner =
                new android.graphics.RectF();

        HighlightDrawable(Context c, int kind, boolean selected) {
            this.kind = kind;
            this.selected = selected;
            radiusPx = dp(c, kind == CAT || kind == ROW ? 6 : 10);
            strokePx = Math.max(2f, dp(c, 2));
            synchronized (LIVE) { LIVE.add(this); }
            if (isSelected()) track(SELECTED, this, true);
        }

        static void invalidateAll() {
            java.util.List<HighlightDrawable> copy;
            synchronized (LIVE) { copy = new java.util.ArrayList<>(LIVE); }
            for (HighlightDrawable d : copy) {
                d.syncText();
                d.invalidateSelf();
            }
        }

        void setApplied(boolean app) {
            if (applied == app) return;
            applied = app;
            track(SELECTED, this, isSelected());
            invalidateSelf();
        }

        void setSelected(boolean sel) {
            validateOwner(true);
            if (selected == sel) return;
            selected = sel;
            track(SELECTED, this, isSelected());
            syncText();
            invalidateSelf();
            // No arbiter change: no other drawable's paint
            // depends on this one's selected flag, so nobody
            // else needs repainting (was: every selected fill
            // plus the owner, on every category rebind).
        }

        private boolean attachClaimDone;
        @Override protected void onBoundsChange(
                android.graphics.Rect bounds) {
            super.onBoundsChange(bounds);
            if (attachClaimDone) return;
            attachClaimDone = true;
            View v = host();
            if (v == null) return;
            // Assigned to an already focused/pressed/selected view:
            // claim after layout, never during draw (draw-time
            // claim + text-colour change ghosted double text).
            v.post(() -> {
                if (host() != v) return;
                focused = v.isFocused();
                track(FOCUSED, this, focused);
                // Category applied row never claims: its fill
                // paints anyway and must not steal the outline
                // from the item list being browsed (both).
                if (focused || v.isPressed()
                        || (v.isSelected() && kind != CAT))
                    claim();
            });
        }

        private View host() {
            Callback cb = getCallback();
            return cb instanceof View ? (View) cb : null;
        }

        private void claim() {
            claimSeq = ++claimSeqCounter;
            activeClaim = true;
            int prev = ARBITER.owner();
            int prevKind = ARBITER.ownerKind();
            HighlightDrawable prevD = ownerRef == null
                    ? null : ownerRef.get();
            if (prevD != null && prevD.id != prev) prevD = null;
            ownerRef = new java.lang.ref.WeakReference<>(this);
            if (prev != id) {
                ARBITER.claim(id, kind);
                validatedOwnerId = -1;
                invalidateChanged(prevD, prev, prevKind,
                        this, id, kind);
            }
        }

        /** Owner must be a live, shown, still-active view.
         *  A dialog row / hidden list / rebuilt screen kept
         *  owning the arbiter after it vanished, suppressing
         *  every highlight on the new screen (both lists).
         *  Drop a stale owner to the still-focused fallback. */
        private static void validateOwner(boolean repaint) {
            int owner = ARBITER.owner();
            if (owner < 0) return;
            // Fast path: same owner verified within the last
            // frame-ish. draw() calls this per row; the
            // isShown() parent walk per row was the cost, and
            // a stale owner is still dropped <=16ms later.
            long nowMs = android.os.SystemClock.uptimeMillis();
            if (owner == validatedOwnerId
                    && nowMs - validatedAtMs < 16)
                return;
            HighlightDrawable o = ownerRef == null
                    ? null : ownerRef.get();
            View h = o == null ? null : o.host();
            if (o != null && o.id == owner
                    && o.activeClaim && h != null
                    && h.isAttachedToWindow() && h.isShown()) {
                validatedOwnerId = owner;
                validatedAtMs = nowMs;
                return;
            }
            int staleKind = ARBITER.ownerKind();
            HighlightDrawable fb = fallbackDrawable(o);
            ARBITER.clearStale(fb == null ? -1 : fb.id,
                    fb == null ? -1 : fb.kind);
            ownerRef = fb == null ? null
                    : new java.lang.ref.WeakReference<>(fb);
            validatedOwnerId = -1;
            if (repaint)
                invalidateChanged(
                        o != null && o.id == owner ? o : null,
                        owner, staleKind,
                        fb, fb == null ? -1 : fb.id,
                        fb == null ? -1 : fb.kind);
        }

        private static HighlightDrawable fallbackDrawable(
                HighlightDrawable exclude) {
            HighlightDrawable best = null;
            long bestSeq = -1;
            // Only focused views can fall back: scan that small
            // set, not every drawable ever created (LIVE).
            synchronized (FOCUSED) {
                java.util.Iterator<HighlightDrawable> it =
                        FOCUSED.iterator();
                while (it.hasNext()) {
                    HighlightDrawable d = it.next();
                    View h = d.host();
                    if (h == null) { it.remove(); continue; }
                    if (d != exclude && d.focused
                            && h.isAttachedToWindow() && h.isShown()
                            && d.claimSeq > bestSeq) {
                        bestSeq = d.claimSeq; best = d;
                    }
                }
            }
            return best;
        }

        // May a NON-owner selected fill of this class paint
        // under an owner of the given id/kind? Mirrors
        // HighlightLogic.selectionMayPaint for id != owner:
        // pill yields only to another pill; plain row/field
        // paints only when nobody owns; CAT/DIALOG always
        // paint, so they never need a suppression repaint.
        private static boolean pillFillPaints(int ownerId,
                int ownerKind) {
            return ownerId < 0 || ownerKind != PILL;
        }
        private static boolean rowFillPaints(int ownerId) {
            return ownerId < 0;
        }

        /** Repaint only what can actually change paint: the
         *  old/new owner, plus selected fills whose
         *  suppression toggled. A row->row focus move (the
         *  common D-pad step) repaints exactly two drawables;
         *  the selected tab / applied category keep their
         *  paint and are not invalidated. Never every row. */
        private static void invalidateChanged(
                HighlightDrawable prevD, int prevId, int prevKind,
                HighlightDrawable nowD, int nowId, int nowKind) {
            if (prevD != null && prevD != nowD) {
                prevD.syncText();
                prevD.invalidateSelf();
            }
            if (nowD != null) {
                nowD.syncText();
                nowD.invalidateSelf();
            }
            boolean pillToggle = pillFillPaints(prevId, prevKind)
                    != pillFillPaints(nowId, nowKind);
            boolean rowToggle = rowFillPaints(prevId)
                    != rowFillPaints(nowId);
            if (!pillToggle && !rowToggle) return;
            java.util.List<HighlightDrawable> copy;
            synchronized (SELECTED) {
                copy = new java.util.ArrayList<>(SELECTED);
            }
            for (HighlightDrawable d : copy) {
                if (d == prevD || d == nowD) continue;
                if (!d.isSelected()) {
                    track(SELECTED, d, false); // stale entry
                    continue;
                }
                boolean repaint = d.applied ? false
                        : d.kind == PILL ? pillToggle
                        : d.kind == CAT || d.kind == DIALOG
                                ? false : rowToggle;
                if (repaint) {
                    d.syncText();
                    d.invalidateSelf();
                }
            }
        }

        private void release() {
            activeClaim = false;
            if (ARBITER.owner() != id) return;
            // Fall back to a view still holding D-pad focus and
            // actually shown, else nobody = applied fills only.
            HighlightDrawable fb = fallbackDrawable(this);
            int fallback = fb == null ? -1 : fb.id;
            ARBITER.release(id, fallback,
                    fb == null ? -1 : fb.kind);
            ownerRef = fb == null ? null
                    : new java.lang.ref.WeakReference<>(fb);
            validatedOwnerId = -1;
            invalidateChanged(this, id, kind,
                    fb, fallback, fb == null ? -1 : fb.kind);
        }


        @Override public boolean isStateful() { return true; }

        @Override protected boolean onStateChange(int[] state) {
            boolean f = false, active = false;
            checked = false; pressed = false; listSel = false;
            for (int st : state) {
                if (st == android.R.attr.state_focused) {
                    f = true; active = true;
                } else if (st == android.R.attr.state_pressed) {
                    // Hover never claims the highlight (Ahmed:
                    // mouse pointer must not select by hovering,
                    // click selects). Only focus/press claim.
                    active = true;
                    if (st == android.R.attr.state_pressed)
                        pressed = true;
                } else if (st == android.R.attr.state_checked) {
                    checked = true;
                } else if (st == android.R.attr.state_selected) {
                    // AbsListView D-pad selection: row itself is
                    // non-focusable, selection state is the only
                    // signal. Claim the one highlight (hover never).
                    listSel = true; active = true;
                }
            }
            focused = f;
            track(FOCUSED, this, focused);
            track(SELECTED, this, isSelected());
            // CAT: list selection = applied category, fill
            // only, never the navigation outline owner.
            boolean claims = f || pressed
                    || (listSel && kind != CAT);
            if (claims && host() != null) claim();
            else release();
            syncText();
            invalidateSelf();
            return true;
        }

        private boolean isSelected() {
            return applied || (kind == DIALOG ? checked
                    : (selected || listSel));
        }

        /** Selected pill text must follow its fill: dark on-accent
         *  text on a suppressed (dark) pill would vanish. */
        private void syncText() {
            View v = host();
            if (!(v instanceof TextView)) return;
            int want;
            if (kind == ARROW) {
                // Only the arrow (Ahmed): no box/fill/outline.
                // Focus/press shows as accent-coloured arrow,
                // still under the one-highlight arbiter.
                want = ARBITER.isHighlighted(id) ? TXT : DIM;
            } else if (kind == PILL && (selected || applied)) {
                // Applied (current player) fill always paints,
                // so its text stays on-accent even while focus
                // (white ring) is on another pill.
                want = ARBITER.selectionMayPaint(id, kind,
                        applied) ? ON_ACCENT : DIM;
            } else return;
            TextView t = (TextView) v;
            if (t.getCurrentTextColor() != want) t.setTextColor(want);
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            if (kind == ARROW) return; // arrow only, no box
            // Pure paint: no claim, no setTextColor, no invalidate
            // here. Mutating during draw repainted tabs with old +
            // new text/weight overlaid (ghost double text).
            // Fast path: if I am the active owner and I am being
            // drawn, the owner is by construction live/shown.
            if (!(activeClaim && ARBITER.owner() == id))
                validateOwner(false); // stale owner never suppresses
            boolean mine = ARBITER.isHighlighted(id);
            boolean sel = isSelected();
            boolean selPaints = sel
                    && ARBITER.selectionMayPaint(id, kind, applied);
            int fill, stroke;
            // Sample 2026-12-26: focus = white ring,
            // selected/playing = accent fill, never confused.
            if (mine && kind == PILL && sel) {
                fill = ACCENT; stroke = TXT;
            } else if (mine && (kind == CAT || kind == DIALOG) && sel) {
                fill = SEL_FILL; stroke = TXT;
            } else if (mine) {
                fill = Color.TRANSPARENT; stroke = TXT;
            } else if (selPaints && kind == PILL) {
                fill = ACCENT; stroke = 0;
            } else if (selPaints) {
                fill = SEL_FILL; stroke = 0;
            } else if (kind == CAT || kind == DIALOG) {
                fill = Color.TRANSPARENT; stroke = 0;
            } else {
                fill = SURF; stroke = LINE;
            }
            // Pressed feedback distinct from hover/focus outline
            // (SURF3 fill, never selected fill/ripple): a press must
            // visibly answer (other app pressed state).
            if (pressed && mine && !(kind == PILL && sel))
                fill = SURF3;
            android.graphics.Rect b = getBounds();
            float inset = stroke == 0 ? 0 : strokePx / 2f;
            android.graphics.RectF r = rect;
            r.set(b.left + inset, b.top + inset,
                    b.right - inset, b.bottom - inset);
            if (fill != Color.TRANSPARENT) {
                paint.setStyle(android.graphics.Paint.Style.FILL);
                paint.setColor(fill);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(r, radiusPx, radiusPx, paint);
            }
            if (stroke != 0 && mine) {
                // Dark inner edge: accent outline stays readable
                // over white logos / bright posters (other app).
                float in2 = inset + strokePx;
                android.graphics.RectF r2 = rectInner;
                r2.set(b.left + in2, b.top + in2,
                        b.right - in2, b.bottom - in2);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, strokePx / 2f));
                paint.setColor(Color.argb(160, 0, 0, 0));
                paint.setAlpha(alpha);
                canvas.drawRoundRect(r2, radiusPx, radiusPx, paint);
            }
            if (stroke != 0) {
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(strokePx);
                paint.setColor(stroke);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(r, radiusPx, radiusPx, paint);
            }
        }

        @Override public void setAlpha(int a) {
            alpha = a; invalidateSelf();
        }

        @Override public void setColorFilter(
                android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf); invalidateSelf();
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** Row/card background under the one-highlight arbiter. */
    static android.graphics.drawable.Drawable focusBg(Context c) {
        return new HighlightDrawable(c, HighlightDrawable.ROW, false);
    }

    static android.graphics.drawable.Drawable ripple(
            Context c, android.graphics.drawable.Drawable content, int radiusDp) {
        // No ripple: it is a fill on press and made focused/
        // pressed controls look selected (Ahmed). Outline only.
        return content;
    }

    /** Pill button background (tabs, top bar, player controls). */
    static android.graphics.drawable.Drawable pillBg(Context c, boolean selected) {
        return new HighlightDrawable(c, HighlightDrawable.PILL, selected);
    }

    /** Side Previous/Next: arrow only, no box background
     *  (Ahmed). View keeps its full click/focus area; focus
     *  recolours the arrow via the one-highlight arbiter. */
    static android.graphics.drawable.Drawable arrowBg(Context c) {
        return new HighlightDrawable(c, HighlightDrawable.ARROW, false);
    }

    /** Reuse the view's HighlightDrawable (same arbiter id):
     *  replacing it on every paint/bind orphaned the owner id,
     *  leaving selected fill + focus outline = two highlights. */
    /** Applied (previewing/playing) row fill: explicit, so
     *  mouse/touch selection shows without AbsListView
     *  state_selected and while focus is elsewhere. */
    static void setApplied(View v, boolean applied) {
        if (v == null) return;
        android.graphics.drawable.Drawable bg = v.getBackground();
        if (bg instanceof HighlightDrawable)
            ((HighlightDrawable) bg).setApplied(applied);
        else if (applied) {
            HighlightDrawable d = new HighlightDrawable(
                    v.getContext(), HighlightDrawable.ROW, false);
            d.setApplied(true);
            v.setBackground(d);
        }
    }

    static void setBg(View v, int kind, boolean selected) {
        android.graphics.drawable.Drawable bg = v.getBackground();
        if (bg instanceof HighlightDrawable
                && ((HighlightDrawable) bg).kind == kind) {
            ((HighlightDrawable) bg).setSelected(selected);
        } else {
            v.setBackground(new HighlightDrawable(
                    v.getContext(), kind, selected));
        }
    }

    /** Category background; selected fill yields to the one highlight. */
    static android.graphics.drawable.Drawable catBg(Context c, boolean selected) {
        return new HighlightDrawable(c, HighlightDrawable.CAT, selected);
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
        noGlow(b);
        b.setFocusable(true);
        // Mouse hover never selects/focuses (Ahmed): click only.
        return b;
    }

    /** HTTP status behind a Media3 error (403/404/511...),
     *  0 = not HTTP. Shared: fullscreen ladder and preview
     *  retry both need the code (auth/limit waits longer). */
    static int httpCodeOf(
            androidx.media3.common.PlaybackException e) {
        Throwable c = e;
        int depth = 0;
        while (c != null && depth++ < 6) {
            if (c instanceof androidx.media3.datasource
                    .HttpDataSource.InvalidResponseCodeException)
                return ((androidx.media3.datasource
                        .HttpDataSource
                        .InvalidResponseCodeException) c)
                        .responseCode;
            c = c.getCause();
        }
        return 0;
    }

    /** Shared Media3 decoder order for fullscreen, safe
     *  player and preview (Ahmed: preview = fullscreen). Normal:
     *  vendor hardware first, software last (vendor-first fixes
     *  green-cast/no-picture where software was picked ahead of
     *  the box's own; same for audio, whose clock paces video).
     *  softwareFirst (per-file hardware failure): hardware
     *  video decoders are excluded when a software one exists,
     *  so the retry really decodes in software instead of
     *  re-picking the failing Allwinner/vendor decoder; with no
     *  software decoder the full list stays (never unplayable).
     *  MP1/MP2 audio: no platform codec declares audio/mpeg-L2,
     *  so Media3 fell to FFmpeg software audio (SD live flicker,
     *  Built-in smooth); fall back to the platform MP3 decoder
     *  infos (StartLogic.decoderQueryMime), configured as
     *  audio/mpeg exactly like Built-in. Direct L2 decoders,
     *  where a box declares them, still win. FFmpeg preference
     *  itself is the extension renderer mode. */
    static androidx.media3.exoplayer.mediacodec.MediaCodecSelector
            decoderSelector(boolean softwareFirst) {
        return (mimeType, requiresSecureDecoder,
                requiresTunnelingDecoder) -> {
            // Query plan (StartLogic.decoderQueryAttempts):
            // exact, exact non-tunneling, remapped (MP2 ->
            // audio/mpeg), FINAL remapped non-tunneling.
            // Empty at any step = keep asking, never return
            // empty while a later query can answer (empty =
            // track unsupported = black screen / no audio).
            // MP2 + tunneling used to stop at the remapped
            // tunneling query, which platform MP3 decoders
            // never satisfy. The renderer then plays
            // untunneled; smooth where supported, never
            // unplayable where not.
            java.util.List<androidx.media3.exoplayer.mediacodec
                    .MediaCodecInfo> infos =
                    java.util.Collections.emptyList();
            for (String attempt : StartLogic
                    .decoderQueryAttempts(mimeType,
                            requiresTunnelingDecoder)) {
                int bar = attempt.lastIndexOf('|');
                infos = androidx.media3.exoplayer.mediacodec
                        .MediaCodecSelector.DEFAULT
                        .getDecoderInfos(
                                attempt.substring(0, bar),
                                requiresSecureDecoder,
                                "1".equals(attempt
                                        .substring(bar + 1)));
                if (!infos.isEmpty()) break;
            }
            if (mimeType == null || infos.size() < 2)
                return infos;
            if (mimeType.startsWith("audio/")) {
                java.util.List<androidx.media3.exoplayer.mediacodec
                        .MediaCodecInfo> sorted =
                        new java.util.ArrayList<>(infos);
                java.util.Collections.sort(sorted, (a, b) ->
                        Integer.compare(
                                StartLogic.videoDecoderRank(a.name,
                                        a.softwareOnly,
                                        a.hardwareAccelerated, a.vendor,
                                        false),
                                StartLogic.videoDecoderRank(b.name,
                                        b.softwareOnly,
                                        b.hardwareAccelerated, b.vendor,
                                        false)));
                return sorted;
            }
            if (!mimeType.startsWith("video/"))
                return infos;
            java.util.List<androidx.media3.exoplayer.mediacodec
                    .MediaCodecInfo> sorted =
                    new java.util.ArrayList<>(infos);
            if (softwareFirst) {
                java.util.List<androidx.media3.exoplayer.mediacodec
                        .MediaCodecInfo> sw =
                        new java.util.ArrayList<>();
                for (androidx.media3.exoplayer.mediacodec
                        .MediaCodecInfo i : infos)
                    if (StartLogic.softwareVideoDecoder(i.name,
                            i.softwareOnly, i.hardwareAccelerated))
                        sw.add(i);
                if (!sw.isEmpty()) sorted = sw;
            }
            java.util.Collections.sort(sorted, (a, b) ->
                    Integer.compare(
                            StartLogic.videoDecoderRank(a.name,
                                    a.softwareOnly,
                                    a.hardwareAccelerated, a.vendor,
                                    softwareFirst),
                            StartLogic.videoDecoderRank(b.name,
                                    b.softwareOnly,
                                    b.hardwareAccelerated, b.vendor,
                                    softwareFirst)));
            return sorted;
        };
    }

    /** Media3 video renderer with SD field-rate decoder hints
     *  (see StartLogic.sdFieldRateHint): 576i25/480i29.97 must
     *  reach the decoder as 50/59.94 fields, not 25/29.97
     *  frames, or Allwinner OMX deinterlace/output can run at
     *  frame rate (Ahmed: 720x576 Media3 flickering, Built-in
     *  smooth, audio fine). Everything else is Media3's own:
     *  same decoder selector, fallback, joining time and
     *  adapter factory the default factory would have used.
     *  Preview and fullscreen share it via media3Renderers.
     *  Plain (safe player): stock operating rate, stock
     *  drop threshold, no frame-rate hint -- only the
     *  hardware-first try order stays, so safe recovery
     *  removes our pacing suspects (photo 2026-12-31:
     *  safe still carried the 2x operating-rate hint). */
    static final class FieldRateVideoRenderer extends
            androidx.media3.exoplayer.video.MediaCodecVideoRenderer {
        private final boolean softwareFirst;
        private final boolean plain;

        FieldRateVideoRenderer(Context c,
                androidx.media3.exoplayer.mediacodec
                        .MediaCodecAdapter.Factory adapterFactory,
                androidx.media3.exoplayer.mediacodec
                        .MediaCodecSelector selector,
                long allowedJoiningMs, boolean decoderFallback,
                android.os.Handler handler,
                androidx.media3.exoplayer.video
                        .VideoRendererEventListener listener,
                int maxDroppedToNotify, boolean softwareFirst,
                boolean plain) {
            super(c, adapterFactory, selector, allowedJoiningMs,
                    decoderFallback, handler, listener,
                    maxDroppedToNotify);
            this.softwareFirst = softwareFirst;
            this.plain = plain;
        }

        /** Hardware first at init, bypassing Media3's
         *  declared-capability demotion (see
         *  StartLogic.decoderTryRank): super sorts by
         *  isFormatSupported, which put c2.android software
         *  HEVC ahead of the vendor hardware decoder on a
         *  Main L4.1 HDR channel and dropped 580 frames.
         *  Same list, reordered only; decoder fallback to
         *  software on init failure stays. Software pick /
         *  per-file fallback keeps super's order. */
        @Override protected java.util.List<androidx.media3
                .exoplayer.mediacodec.MediaCodecInfo>
                getDecoderInfos(
                        androidx.media3.exoplayer.mediacodec
                                .MediaCodecSelector selector,
                        androidx.media3.common.Format format,
                        boolean requiresSecureDecoder)
                throws androidx.media3.exoplayer.mediacodec
                        .MediaCodecUtil.DecoderQueryException {
            java.util.List<androidx.media3.exoplayer
                    .mediacodec.MediaCodecInfo> infos =
                    super.getDecoderInfos(selector, format,
                            requiresSecureDecoder);
            if (softwareFirst || infos.size() < 2) return infos;
            java.util.List<androidx.media3.exoplayer
                    .mediacodec.MediaCodecInfo> sorted =
                    new java.util.ArrayList<>(infos);
            java.util.Collections.sort(sorted, (a, b) ->
                    Integer.compare(
                            StartLogic.decoderTryRank(a.name,
                                    a.softwareOnly,
                                    a.hardwareAccelerated,
                                    a.vendor, false),
                            StartLogic.decoderTryRank(b.name,
                                    b.softwareOnly,
                                    b.hardwareAccelerated,
                                    b.vendor, false)));
            return sorted;
        }

        @Override protected float getCodecOperatingRateV23(
                float operatingRate,
                androidx.media3.common.Format format,
                androidx.media3.common.Format[] streamFormats) {
            float base = super.getCodecOperatingRateV23(
                    operatingRate, format, streamFormats);
            return plain ? base
                    : StartLogic.decoderOperatingRate(base,
                            format.height, format.frameRate);
        }

        private volatile boolean softwareDecoder;

        @Override protected void onCodecInitialized(
                String decoderName,
                androidx.media3.exoplayer.mediacodec
                        .MediaCodecAdapter.Configuration config,
                long initializedTimestampMs,
                long initializationDurationMs) {
            super.onCodecInitialized(decoderName, config,
                    initializedTimestampMs,
                    initializationDurationMs);
            softwareDecoder = StartLogic.softwareVideoDecoder(
                    decoderName, false, true);
        }

        @Override protected boolean shouldDropOutputBuffer(
                long earlyUs, long elapsedRealtimeUs,
                boolean isLastBuffer) {
            // Hardware: present late frames like Built-in
            // (100ms). Software: framedrop at 30ms so a CPU
            // decoder behind resyncs instead of bursting
            // (Smarters/IJK framedrop; StartLogic).
            return plain
                    ? super.shouldDropOutputBuffer(earlyUs,
                            elapsedRealtimeUs, isLastBuffer)
                    : StartLogic.dropOutputBuffer(earlyUs,
                            isLastBuffer, softwareDecoder);
        }

        @Override protected androidx.media3.exoplayer.mediacodec
                .MediaCodecAdapter.Configuration
                getMediaCodecConfiguration(
                androidx.media3.exoplayer.mediacodec.MediaCodecInfo
                        codecInfo,
                androidx.media3.common.Format format,
                android.media.MediaCrypto crypto,
                float codecMaxInputSize) {
            androidx.media3.exoplayer.mediacodec
                    .MediaCodecAdapter.Configuration cfg =
                    super.getMediaCodecConfiguration(codecInfo,
                            format, crypto, codecMaxInputSize);
            int hint = plain ? 0
                    : StartLogic.decoderFrameRateHint(
                            format.height, format.frameRate);
            if (hint > 0 && cfg.mediaFormat != null)
                cfg.mediaFormat.setInteger(
                        android.media.MediaFormat.KEY_FRAME_RATE,
                        hint);
            return cfg;
        }
    }


    /** AudioSink wrapper: hold a transient AudioTrack init
     *  failure inside the sink instead of surfacing it as a
     *  player error. Media3 retries init for only 200ms;
     *  Ahmed's box rejected a plain stereo PCM16 track once
     *  and played the same config on the counted retry
     *  (Attempts 2, Stream info 2026-12-16) -- previous
     *  track still releasing / HDMI renegotiating. Retrying
     *  the same unconsumed buffer (init throws before the
     *  buffer is taken, verified in Media3 1.8.1) for up to
     *  StartLogic.AUDIO_INIT_HOLD_MS rides that out with no
     *  restart, no counted retry, no backoff. A config the
     *  box truly rejects still throws after the window and
     *  the ladder (sink-off/flip/plain/stereo) runs as
     *  before. Shared preview + fullscreen + safe player. */
    static androidx.media3.exoplayer.audio.AudioSink retryingSink(
            androidx.media3.exoplayer.audio.AudioSink delegate) {
        return new RetryingAudioSink(delegate);
    }

    static final class RetryingAudioSink implements
            androidx.media3.exoplayer.audio.AudioSink {
        private final androidx.media3.exoplayer.audio.AudioSink d;
        private long initFailSinceMs, initLastTryMs;

        RetryingAudioSink(
                androidx.media3.exoplayer.audio.AudioSink d) {
            this.d = d;
        }

        private void clearHold() {
            initFailSinceMs = 0;
            initLastTryMs = 0;
        }

        @Override public boolean handleBuffer(
                java.nio.ByteBuffer buffer,
                long presentationTimeUs, int encodedAccessUnitCount)
                throws androidx.media3.exoplayer.audio.AudioSink
                        .InitializationException,
                androidx.media3.exoplayer.audio.AudioSink
                        .WriteException {
            long now = android.os.SystemClock.elapsedRealtime();
            if (initFailSinceMs > 0
                    && !StartLogic.audioInitRetryDue(
                            initLastTryMs, now))
                return false; // throttled: buffer not consumed
            try {
                boolean done = d.handleBuffer(buffer,
                        presentationTimeUs,
                        encodedAccessUnitCount);
                clearHold();
                return done;
            } catch (androidx.media3.exoplayer.audio.AudioSink
                    .InitializationException e) {
                now = android.os.SystemClock.elapsedRealtime();
                if (initFailSinceMs == 0) initFailSinceMs = now;
                initLastTryMs = now;
                if (StartLogic.holdAudioInitError(
                        initFailSinceMs, now))
                    return false;
                clearHold();
                throw e;
            }
        }

        @Override public void setListener(
                androidx.media3.exoplayer.audio.AudioSink
                        .Listener listener) {
            d.setListener(listener);
        }
        @Override public void setPlayerId(
                androidx.media3.exoplayer.analytics.PlayerId id) {
            d.setPlayerId(id);
        }
        @Override public void setClock(
                androidx.media3.common.util.Clock clock) {
            d.setClock(clock);
        }
        @Override public boolean supportsFormat(
                androidx.media3.common.Format format) {
            return d.supportsFormat(format);
        }
        @Override public int getFormatSupport(
                androidx.media3.common.Format format) {
            return d.getFormatSupport(format);
        }
        @Override public androidx.media3.exoplayer.audio
                .AudioOffloadSupport getFormatOffloadSupport(
                androidx.media3.common.Format format) {
            return d.getFormatOffloadSupport(format);
        }
        @Override public long getCurrentPositionUs(
                boolean sourceEnded) {
            return d.getCurrentPositionUs(sourceEnded);
        }
        @Override public void configure(
                androidx.media3.common.Format inputFormat,
                int specifiedBufferSize, int[] outputChannels)
                throws androidx.media3.exoplayer.audio.AudioSink
                        .ConfigurationException {
            clearHold(); // new format: fresh hold window
            d.configure(inputFormat, specifiedBufferSize,
                    outputChannels);
        }
        @Override public void play() { d.play(); }
        @Override public void handleDiscontinuity() {
            d.handleDiscontinuity();
        }
        @Override public void playToEndOfStream()
                throws androidx.media3.exoplayer.audio.AudioSink
                        .WriteException {
            d.playToEndOfStream();
        }
        @Override public boolean isEnded() { return d.isEnded(); }
        @Override public boolean hasPendingData() {
            return d.hasPendingData();
        }
        @Override public void setPlaybackParameters(
                androidx.media3.common.PlaybackParameters params) {
            d.setPlaybackParameters(params);
        }
        @Override public androidx.media3.common
                .PlaybackParameters getPlaybackParameters() {
            return d.getPlaybackParameters();
        }
        @Override public void setSkipSilenceEnabled(
                boolean enabled) {
            d.setSkipSilenceEnabled(enabled);
        }
        @Override public boolean getSkipSilenceEnabled() {
            return d.getSkipSilenceEnabled();
        }
        @Override public void setAudioAttributes(
                androidx.media3.common.AudioAttributes attrs) {
            d.setAudioAttributes(attrs);
        }
        @Override public androidx.media3.common.AudioAttributes
                getAudioAttributes() {
            return d.getAudioAttributes();
        }
        @Override public void setAudioSessionId(int sessionId) {
            d.setAudioSessionId(sessionId);
        }
        @Override public void setAuxEffectInfo(
                androidx.media3.common.AuxEffectInfo info) {
            d.setAuxEffectInfo(info);
        }
        @Override public void setPreferredDevice(
                android.media.AudioDeviceInfo device) {
            d.setPreferredDevice(device);
        }
        @Override public void setOutputStreamOffsetUs(
                long offsetUs) {
            d.setOutputStreamOffsetUs(offsetUs);
        }
        @Override public long getAudioTrackBufferSizeUs() {
            return d.getAudioTrackBufferSizeUs();
        }
        @Override public void enableTunnelingV21() {
            clearHold();
            d.enableTunnelingV21();
        }
        @Override public void disableTunneling() {
            clearHold();
            d.disableTunneling();
        }
        @Override public void setOffloadMode(int mode) {
            d.setOffloadMode(mode);
        }
        @Override public void setOffloadDelayPadding(
                int delay, int padding) {
            d.setOffloadDelayPadding(delay, padding);
        }
        @Override public void setVolume(float volume) {
            d.setVolume(volume);
        }
        @Override public void pause() {
            clearHold(); // resume gets a fresh window
            d.pause();
        }
        @Override public void flush() {
            clearHold();
            d.flush();
        }
        @Override public void reset() {
            clearHold();
            d.reset();
        }
        @Override public void release() {
            clearHold();
            d.release();
        }
    }

    /** ONE Media3 renderers setup for preview AND fullscreen
     *  (Ahmed: preview and players use same player): preview
     *  built a bare DefaultRenderersFactory, so it had no
     *  passthrough/forced-PCM audio sink and no PCM tap, and a
     *  preview player carried into fullscreen kept that bare
     *  sink for the whole session (passthrough setting ignored,
     *  silent-audio probe dead). sink = fullscreen probe tap;
     *  preview passes a no-op sink, same chain either way. */
    /** Shared silent-audio probe counters. Preview's tee
     *  sink was a no-op, so a preview player carried into
     *  fullscreen had probeInstalled=false and silent
     *  detection was dead for the whole watch. ONE holder
     *  both surfaces' sinks write (one player/one
     *  connection, never both at once): preview counts
     *  real bytes/peak, adopt seeds fullscreen from it,
     *  and the carried sink keeps writing it after adopt
     *  (fullscreen tick syncs its fields from here). */
    static final class ProbeHolder {
        volatile long bytes;
        volatile int peak, encoding;
        volatile boolean installed;
        void reset(boolean teeInstalled) {
            bytes = 0; peak = 0; encoding = 0;
            installed = teeInstalled;
        }
        androidx.media3.exoplayer.audio.TeeAudioProcessor
                .AudioBufferSink sink() {
            return new androidx.media3.exoplayer.audio
                    .TeeAudioProcessor.AudioBufferSink() {
                @Override public void flush(int sampleRate,
                        int channelCount, int enc) {
                    encoding = enc;
                }
                @Override public void handleBuffer(
                        java.nio.ByteBuffer buf) {
                    java.nio.ByteBuffer b = buf.duplicate();
                    int n = b.remaining();
                    bytes += n;
                    // Peak proven: stop scanning every
                    // buffer on the renderer thread.
                    if (peak >= 32) return;
                    int scanned = 0;
                    if (encoding == android.media.AudioFormat
                            .ENCODING_PCM_16BIT) {
                        while (b.remaining() >= 2
                                && scanned++ < 4096) {
                            int v = Math.abs(
                                    (int) b.getShort());
                            if (v > peak) peak = v;
                        }
                    } else if (encoding
                            == android.media.AudioFormat
                                    .ENCODING_PCM_FLOAT) {
                        while (b.remaining() >= 4
                                && scanned++ < 4096) {
                            int v = (int) (Math.abs(
                                    b.getFloat()) * 32768f);
                            if (v > peak) peak = v;
                        }
                    } else if (n > 0 && peak == 0) {
                        peak = 32768; // encoded flowing
                    }
                }
            };
        }
    }

    static final ProbeHolder PROBE = new ProbeHolder();

    /** Segment-only internal retry policy
     *  (StartLogic.segmentLoadRetryCount): one retry
     *  for DATA_TYPE_MEDIA segments, none for manifest/
     *  init/progressive loads the visible ladder owns. */
    static androidx.media3.exoplayer.upstream
            .LoadErrorHandlingPolicy segmentRetryPolicy() {
        return new androidx.media3.exoplayer.upstream
                .DefaultLoadErrorHandlingPolicy(0) {
            @Override public int getMinimumLoadableRetryCount(
                    int dataType) {
                return StartLogic.segmentLoadRetryCount(
                        dataType);
            }
        };
    }

    static androidx.media3.exoplayer.DefaultRenderersFactory
            media3Renderers(Context ctx, boolean swAudio,
                    boolean videoSw, boolean passthrough,
                    androidx.media3.exoplayer.audio
                            .TeeAudioProcessor.AudioBufferSink sink,
                    String audioMime) {
        return media3Renderers(ctx, swAudio, videoSw,
                passthrough, sink, audioMime, false);
    }

    static androidx.media3.exoplayer.DefaultRenderersFactory
            media3Renderers(Context ctx, boolean swAudio,
                    boolean videoSw, boolean passthrough,
                    androidx.media3.exoplayer.audio
                            .TeeAudioProcessor.AudioBufferSink sink,
                    String audioMime, boolean liveFamily) {
        final androidx.media3.exoplayer.audio.TeeAudioProcessor tee =
                new androidx.media3.exoplayer.audio.TeeAudioProcessor(sink);
        androidx.media3.exoplayer.DefaultRenderersFactory renderers =
                new androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink
                    buildAudioSink(Context c, boolean floatOut,
                            boolean playbackParams) {
                // Float output OFF always: DefaultAudioSink's
                // float pipeline (high-resolution PCM input)
                // drops the whole audio-processor chain, tee
                // tap included, so the silent probe read
                // 0 bytes on a movie playing with sound and
                // false-retried (same bypass family as
                // tunneling/passthrough, Ahmed 2026-12-16).
                // 16-bit PCM out is what our forced-PCM
                // capabilities claim anyway.
                // Media3 1.11.1: Builder(context) DISCARDS
                // setAudioCapabilities (build() passes null
                // when context != null, provider then uses
                // device/HDMI caps). That made forced-PCM and
                // the EAC3 passthrough gate dead code: EAC3
                // went encoded to a sink that lied, silent
                // (Ahmed 2026-12-17). No-arg Builder is the
                // custom-capabilities route; offload provider
                // keeps the context explicitly.
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder b =
                        new androidx.media3.exoplayer.audio
                                .DefaultAudioSink.Builder()
                                .setAudioOffloadSupportProvider(
                                        new androidx.media3.exoplayer
                                                .audio
                                                .DefaultAudioOffloadSupportProvider(c))
                                .setEnableFloatOutput(false)
                                .setEnableAudioTrackPlaybackParams(
                                        playbackParams)
                                .setAudioProcessors(
                                        new androidx.media3.common.audio
                                                .AudioProcessor[]{tee});
                // Device-true capabilities: we override the
                // encodings (forced PCM, or passthrough list),
                // but the channel cap and surround encodings
                // must be what THIS box/HDMI sink really
                // supports. Claiming 8 channels + every
                // surround encoding on a stereo box made the
                // sink open a 5.1/7.1 or encoded AudioTrack
                // the box rejects: ERROR_CODE_AUDIO_TRACK_
                // INIT_FAILED, movie dead, while Built-in
                // (platform downmix) played it.
                androidx.media3.exoplayer.audio.AudioCapabilities
                        device = androidx.media3.exoplayer.audio
                                .AudioCapabilities
                                .getCapabilities(c);
                int maxCh = StartLogic.audioMaxChannels(
                        device.getMaxChannelCount(), passthrough);
                if (passthrough) {
                    // User explicitly wants AC3/E-AC3/DTS
                    // passthrough -- only encodings the device
                    // actually reports, PCM always as floor.
                    int[] want = new int[]{
                            android.media.AudioFormat.ENCODING_AC3,
                            android.media.AudioFormat.ENCODING_E_AC3,
                            android.media.AudioFormat.ENCODING_DTS,
                            android.media.AudioFormat.ENCODING_DTS_HD,
                            android.media.AudioFormat
                                    .ENCODING_PCM_16BIT};
                    java.util.ArrayList<Integer> enc =
                            new java.util.ArrayList<>();
                    for (int e : want) {
                        if (e == android.media.AudioFormat
                                .ENCODING_PCM_16BIT) {
                            enc.add(e);
                            continue;
                        }
                        // AC3/EAC3/DTS/DTS-HD alike: HDMI
                        // claim alone lied (EAC3 track
                        // opened, 4K EAC3 silent, PCM tap
                        // cannot see encoded silence, Ahmed
                        // 2026-12-17). Claim an encoding
                        // only with verified direct playback
                        // (API 33+: getDirectPlaybackSupport
                        // arrived in 33; the old 29 guard
                        // threw NoSuchMethodError on API
                        // 29-32 and killed this sink build);
                        // otherwise FFmpeg decodes it to PCM
                        // stereo, which sounds.
                        int direct = 0;
                        if (android.os.Build.VERSION.SDK_INT
                                >= 33
                                && device.supportsEncoding(e)) {
                            try {
                                direct = android.media
                                        .AudioManager
                                        .getDirectPlaybackSupport(
                                        new android.media
                                                .AudioFormat.Builder()
                                                .setEncoding(e)
                                                .setChannelMask(
                                                        android.media.AudioFormat
                                                                .CHANNEL_OUT_5POINT1)
                                                .setSampleRate(48000)
                                                .build(),
                                        new android.media
                                                .AudioAttributes.Builder()
                                                .setUsage(android.media
                                                        .AudioAttributes
                                                        .USAGE_MEDIA)
                                                .setContentType(
                                                        android.media
                                                                .AudioAttributes
                                                                .CONTENT_TYPE_MOVIE)
                                                .build());
                            } catch (Throwable ignored) {
                                // NoSuchMethodError is an
                                // Error, not an Exception:
                                // a vendor ROM without the
                                // method must fall back to
                                // FFmpeg PCM, never kill
                                // the sink build.
                                direct = 0;
                            }
                        }
                        if (StartLogic.passthroughClaimed(
                                device.supportsEncoding(e),
                                android.os.Build.VERSION.SDK_INT,
                                direct))
                            enc.add(e);
                    }
                    int[] encodings = new int[enc.size()];
                    for (int i = 0; i < enc.size(); i++)
                        encodings[i] = enc.get(i);
                    b.setAudioCapabilities(
                            new androidx.media3.exoplayer.audio
                                    .AudioCapabilities(
                                            encodings, maxCh));
                } else {
                    // Auto: force AC3/E-AC3/DTS/TrueHD to decoded PCM;
                    // passthrough played silent on real boxes.
                    // Surround PCM downmixes to STEREO (maxCh=2):
                    // HDMI-reported 8ch LPCM AudioTracks are
                    // rejected by real boxes (audio track init
                    // failed); encoded surround = passthrough.
                    b.setAudioCapabilities(
                            new androidx.media3.exoplayer.audio
                                    .AudioCapabilities(new int[]{
                                    android.media.AudioFormat
                                            .ENCODING_PCM_16BIT},
                                    maxCh));
                }
                return retryingSink(b.build());
            }

            @Override protected void buildVideoRenderers(
                    Context c, int extensionMode,
                    androidx.media3.exoplayer.mediacodec
                            .MediaCodecSelector selector,
                    boolean decoderFallback,
                    android.os.Handler handler,
                    androidx.media3.exoplayer.video
                            .VideoRendererEventListener listener,
                    long allowedJoiningMs,
                    java.util.ArrayList<androidx.media3.exoplayer
                            .Renderer> out) {
                // Default list first (extension renderer, if
                // ever shipped, stays), then swap the stock
                // video renderer for the field-rate-hint one
                // built with the exact same parameters.
                int before = out.size();
                super.buildVideoRenderers(c, extensionMode,
                        selector, decoderFallback, handler,
                        listener, allowedJoiningMs, out);
                for (int i = before; i < out.size(); i++) {
                    if (out.get(i) instanceof androidx.media3
                            .exoplayer.video
                            .MediaCodecVideoRenderer) {
                        out.set(i, new FieldRateVideoRenderer(c,
                                getCodecAdapterFactory(), selector,
                                allowedJoiningMs, decoderFallback,
                                handler, listener,
                                androidx.media3.exoplayer
                                        .DefaultRenderersFactory
                                        .MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                                videoSw, false));
                        break;
                    }
                }
            }
        };
        // swAudio = FFmpeg FIRST (explicit pick / flip rescue
        // only). Otherwise platform audio first with FFmpeg as
        // fallback for codecs the platform cannot decode:
        // FFmpeg-first plain AAC paced FHD live unevenly on a
        // weak box (audio clock = frame clock) and blocked
        // tunneling, while Built-in platform AAC was smooth.
        // NO forced asynchronous MediaCodec queueing:
        // Media3 enables it only on SDK 31+; forcing it on
        // Ahmed's Android 9 Allwinner box was our extra,
        // in every hang photo (HW/SW, FFmpeg/platform MP3,
        // dropped frames, then c2.mp3 IllegalState), while
        // Built-in and other ExoPlayer apps play the same
        // channel on the stock path. Plain first: stock
        // queueing, like every other Media3 app.
        // MP1/MP2 platform attempt is OFF, not ON:
        // FFmpeg HANDLED beats remapped platform MP3
        // EXCEEDS under ON and PREFER alike, so the
        // flip never changed the audio clock
        // (StartLogic.extensionRendererMode).
        renderers.setExtensionRendererMode(
                        StartLogic.extensionRendererMode(
                                false, swAudio, audioMime,
                                liveFamily))
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(decoderSelector(videoSw));
        return renderers;
    }

    /** Plain/safe renderers, same identity fullscreen's
     *  buildSafePlayer builds: extension OFF (no FFmpeg),
     *  stereo PCM sink floor (never re-open a rejected
     *  surround AudioTrack), hardware-first video selector
     *  honouring the software-video fallback, no PCM tap,
     *  no forced async queueing. Preview's hang safe step
     *  and a plain player carried either way must be this,
     *  labelled safe, never the full player in disguise. */
    static androidx.media3.exoplayer.DefaultRenderersFactory
            safeMedia3Renderers(Context ctx, boolean videoSw) {
        return safeMedia3Renderers(ctx, videoSw, false);
    }

    static androidx.media3.exoplayer.DefaultRenderersFactory
            safeMedia3Renderers(Context ctx, boolean videoSw,
                    boolean ffmpegAudio) {
        androidx.media3.exoplayer.DefaultRenderersFactory renderers =
                new androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink
                    buildAudioSink(Context c, boolean floatOut,
                            boolean playbackParams) {
                // Plain = stock sink path: no retrying
                // wrapper (its false-return hold is one
                // more audio-clock variable in a hang),
                // no offload provider extra. Stereo PCM
                // floor only, so a rejected surround
                // AudioTrack is never re-opened.
                return new androidx.media3.exoplayer.audio
                        .DefaultAudioSink.Builder()
                        .setEnableFloatOutput(false)
                        .setEnableAudioTrackPlaybackParams(
                                playbackParams)
                        .setAudioCapabilities(
                                new androidx.media3.exoplayer.audio
                                        .AudioCapabilities(new int[]{
                                        android.media.AudioFormat
                                                .ENCODING_PCM_16BIT},
                                        2))
                        .build();
            }
            @Override protected void buildVideoRenderers(
                    Context c, int extensionMode,
                    androidx.media3.exoplayer.mediacodec
                            .MediaCodecSelector selector,
                    boolean decoderFallback,
                    android.os.Handler handler,
                    androidx.media3.exoplayer.video
                            .VideoRendererEventListener listener,
                    long allowedJoiningMs,
                    java.util.ArrayList<androidx.media3
                            .exoplayer.Renderer> out) {
                int before = out.size();
                super.buildVideoRenderers(c, extensionMode,
                        selector, decoderFallback, handler,
                        listener, allowedJoiningMs, out);
                for (int i = before; i < out.size(); i++) {
                    if (out.get(i) instanceof androidx.media3
                            .exoplayer.video
                            .MediaCodecVideoRenderer) {
                        out.set(i, new FieldRateVideoRenderer(
                                c, getCodecAdapterFactory(),
                                selector, allowedJoiningMs,
                                decoderFallback, handler, listener,
                                androidx.media3.exoplayer
                                        .DefaultRenderersFactory
                                        .MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                                videoSw, true));
                        break;
                    }
                }
            }
        };
        // MPEG audio only: FFmpeg preferred, platform
        // MP3 decoder is the hanging suspect. All other
        // safe audio stays extension OFF / platform.
        renderers.setExtensionRendererMode(ffmpegAudio
                        ? androidx.media3.exoplayer
                                .DefaultRenderersFactory
                                .EXTENSION_RENDERER_MODE_PREFER
                        : androidx.media3.exoplayer
                                .DefaultRenderersFactory
                                .EXTENSION_RENDERER_MODE_OFF)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(decoderSelector(videoSw));
        return renderers;
    }

    /** ONE ExoPlayer builder base for preview AND fullscreen:
     *  movie audio attributes (Media3 default content type is
     *  UNKNOWN; Built-in sets CONTENT_TYPE_MOVIE, and TV audio
     *  policy/HDMI routing treats them differently), network
     *  wake mode (official streaming guidance; CPU must not
     *  doze/throttle mid-play, WAKE_LOCK in manifest, held
     *  only while playing), and frame-rate strategy OFF at
     *  build: preview must never switch the display while
     *  browsing, fullscreen turns ONLY_IF_SEAMLESS on in
     *  place (PlayerActivity.applyTrackPrefs) and hand-back
     *  turns it off again (MainActivity preview prefs).
     *  Media3's builder default strategy is OFF everywhere,
     *  so Surface.setFrameRate was never called and Android
     *  11+ seamless rate matching never engaged. */
    static androidx.media3.exoplayer.ExoPlayer.Builder
            media3Builder(Context ctx,
                    androidx.media3.exoplayer
                            .DefaultRenderersFactory renderers) {
        return new androidx.media3.exoplayer.ExoPlayer.Builder(
                ctx, renderers)
                .setAudioAttributes(
                        new androidx.media3.common.AudioAttributes
                                .Builder()
                                .setUsage(androidx.media3.common.C
                                        .USAGE_MEDIA)
                                .setContentType(androidx.media3
                                        .common.C
                                        .AUDIO_CONTENT_TYPE_MOVIE)
                                .build(), false)
                .setWakeMode(androidx.media3.common.C
                        .WAKE_MODE_NETWORK)
                .setVideoChangeFrameRateStrategy(
                        androidx.media3.common.C
                                .VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF);
    }

    /** Byte-sniff callback: requested URI + detected
     *  extension token. Fired on a loader thread. */
    interface SniffListener { void onSniff(String uri, String ext); }

    /** Wrap a data-source factory with a first-bytes tap:
     *  classify the PLAYING response (HLS playlist / TS /
     *  MPEG / MKV / MP4) from its first <=1KB, no extra
     *  request, no second connection, no zap delay. The
     *  activity accepts only its current stream URI, so
     *  HLS segment bytes (TS inside HLS) never overwrite
     *  the playlist detection. Range/seek opens past
     *  position 0 are not sniffed. */
    static androidx.media3.datasource.DataSource.Factory
            sniffFactory(
                    androidx.media3.datasource.DataSource.Factory
                            inner,
                    SniffListener listener) {
        return () -> new androidx.media3.datasource.DataSource() {
            private final androidx.media3.datasource.DataSource
                    ds = inner.createDataSource();
            private final byte[] head = new byte[1024];
            private int headLen;
            private boolean done;
            private String uri = "";
            @Override public void addTransferListener(
                    androidx.media3.datasource.TransferListener l) {
                ds.addTransferListener(l);
            }
            @Override public long open(
                    androidx.media3.datasource.DataSpec spec)
                    throws java.io.IOException {
                uri = spec.uri == null ? ""
                        : spec.uri.toString();
                headLen = 0;
                done = spec.position != 0;
                return ds.open(spec);
            }
            @Override public int read(byte[] buffer, int offset,
                    int length) throws java.io.IOException {
                int n = ds.read(buffer, offset, length);
                if (!done && n > 0) {
                    int take = Math.min(n,
                            head.length - headLen);
                    if (take > 0) {
                        System.arraycopy(buffer, offset, head,
                                headLen, take);
                        headLen += take;
                    }
                    String ext = StartLogic.sniffFormat(head,
                            headLen);
                    if (!ext.isEmpty()
                            || headLen >= head.length) {
                        done = true;
                        if (!ext.isEmpty() && listener != null)
                            listener.onSniff(uri, ext);
                    }
                } else if (!done && n < 0) {
                    done = true;
                    String ext = StartLogic.sniffFormat(head,
                            headLen);
                    if (!ext.isEmpty() && listener != null)
                        listener.onSniff(uri, ext);
                }
                return n;
            }
            @Override public android.net.Uri getUri() {
                return ds.getUri();
            }
            @Override public java.util.Map<String,
                    java.util.List<String>> getResponseHeaders() {
                return ds.getResponseHeaders();
            }
            @Override public void close()
                    throws java.io.IOException {
                ds.close();
            }
        };
    }

    /** ONE extractors setup for preview AND fullscreen.
     *  TS flags: ALLOW_NON_IDR only (StartLogic
     *  .tsExtractorFlags): DETECT_ACCESS_UNITS was our
     *  extra in every preset and can split/shift the first
     *  H.264 access units so audio/video timestamps part
     *  and the renderer never readies, while Built-in
     *  plays the same TS. cuesOff = Matroska cue-seek off
     *  (live/no-Range only; see StartLogic). */
    static androidx.media3.extractor.DefaultExtractorsFactory
            media3Extractors(boolean cuesOff) {
        androidx.media3.extractor.DefaultExtractorsFactory ex =
                new androidx.media3.extractor.DefaultExtractorsFactory()
                .setTsExtractorFlags(
                        StartLogic.tsExtractorFlags());
        if (cuesOff) ex.setMatroskaExtractorFlags(
                androidx.media3.extractor.mkv.MatroskaExtractor
                        .FLAG_DISABLE_SEEK_FOR_CUES);
        return ex;
    }

    /** ONE media-source factory for preview AND fullscreen,
     *  plain/safe included. HLS does NOT go through
     *  DefaultMediaSourceFactory: that builds HlsMediaSource
     *  with chunkless preparation on and an infinite
     *  timestamp-adjuster wait, so a separate audio
     *  rendition can hang the renderer forever (frame
     *  rendered, buffer banked, never READY) in every
     *  Player test preset, while Built-in reads segments
     *  first and plays. HLS here is segment-first
     *  (chunkless OFF) with a finite adjuster timeout
     *  (StartLogic.hlsSourceFor); everything else keeps
     *  the default factory + our extractors. Same data
     *  source (UA/Referer/sniff) and segment retry either
     *  way, so carry preview<->fullscreen is unchanged. */
    static androidx.media3.exoplayer.source.MediaSource.Factory
            media3SourceFactory(Context ctx,
                    androidx.media3.extractor
                            .DefaultExtractorsFactory extractors,
                    androidx.media3.datasource.DataSource.Factory
                            dataSource) {
        final androidx.media3.exoplayer.source
                .DefaultMediaSourceFactory progressive =
                new androidx.media3.exoplayer.source
                        .DefaultMediaSourceFactory(ctx, extractors)
                        .setDataSourceFactory(dataSource)
                        .setLoadErrorHandlingPolicy(
                                segmentRetryPolicy());
        final androidx.media3.exoplayer.hls.HlsMediaSource
                .Factory hls =
                new androidx.media3.exoplayer.hls
                        .HlsMediaSource.Factory(dataSource)
                        .setAllowChunklessPreparation(false)
                        .setTimestampAdjusterInitializationTimeoutMs(
                                StartLogic
                                .HLS_TIMESTAMP_ADJUSTER_TIMEOUT_MS)
                        .setLoadErrorHandlingPolicy(
                                segmentRetryPolicy());
        return new androidx.media3.exoplayer.source
                .MediaSource.Factory() {
            @Override public androidx.media3.exoplayer.source
                    .MediaSource createMediaSource(
                            androidx.media3.common.MediaItem item) {
                String mime = item.localConfiguration == null
                        ? null
                        : item.localConfiguration.mimeType;
                String uri = item.localConfiguration == null
                        || item.localConfiguration.uri == null
                        ? "" : item.localConfiguration.uri
                                .toString();
                return StartLogic.hlsSourceFor(mime, uri)
                        ? hls.createMediaSource(item)
                        : progressive.createMediaSource(item);
            }
            @Override public int[] getSupportedTypes() {
                return progressive.getSupportedTypes();
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory
                    setDrmSessionManagerProvider(
                            androidx.media3.exoplayer.drm
                                    .DrmSessionManagerProvider p) {
                progressive.setDrmSessionManagerProvider(p);
                hls.setDrmSessionManagerProvider(p);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory
                    setLoadErrorHandlingPolicy(
                            androidx.media3.exoplayer.upstream
                                    .LoadErrorHandlingPolicy p) {
                progressive.setLoadErrorHandlingPolicy(p);
                hls.setLoadErrorHandlingPolicy(p);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory setCmcdConfigurationFactory(
                            androidx.media3.exoplayer.upstream
                                    .CmcdConfiguration.Factory f) {
                progressive.setCmcdConfigurationFactory(f);
                hls.setCmcdConfigurationFactory(f);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory
                    experimentalParseSubtitlesDuringExtraction(
                            boolean parse) {
                progressive
                        .experimentalParseSubtitlesDuringExtraction(
                                parse);
                hls.experimentalParseSubtitlesDuringExtraction(
                        parse);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory setSubtitleParserFactory(
                            androidx.media3.extractor.text
                                    .SubtitleParser.Factory f) {
                progressive.setSubtitleParserFactory(f);
                hls.setSubtitleParserFactory(f);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory
                    experimentalSetCodecsToParseWithinGopSampleDependencies(
                            int codecs) {
                progressive
                        .experimentalSetCodecsToParseWithinGopSampleDependencies(
                                codecs);
                hls.experimentalSetCodecsToParseWithinGopSampleDependencies(
                        codecs);
                return this;
            }
            @Override public androidx.media3.exoplayer.source
                    .MediaSource.Factory setDownloadExecutor(
                            com.google.common.base.Supplier<
                                    androidx.media3.exoplayer.util
                                            .ReleasableExecutor> s) {
                progressive.setDownloadExecutor(s);
                hls.setDownloadExecutor(s);
                return this;
            }
        };
    }

    /** ONE track-prefs application for preview AND fullscreen:
     *  preferred audio/subtitle language (learned per channel,
     *  else setting), subtitles off, tunneling gated by speed.
     *  Preview set none of these and adoptCarried never applied
     *  fullscreen's, so the carried player kept default tracks
     *  (wrong/silent audio language) and no tunneling. In-place
     *  on the same player/connection, no reconnect. */
    static void applyMedia3TrackPrefs(
            androidx.media3.exoplayer.ExoPlayer player,
            String audioLang, String textLang,
            boolean tunneling, float speed, boolean ffmpegFirst) {
        applyMedia3TrackPrefs(player, audioLang, textLang,
                tunneling, speed, ffmpegFirst, false);
    }

    static void applyMedia3TrackPrefs(
            androidx.media3.exoplayer.ExoPlayer player,
            String audioLang, String textLang,
            boolean tunneling, float speed, boolean ffmpegFirst,
            boolean forceStereo) {
        applyMedia3TrackPrefs(player, audioLang, textLang,
                tunneling, speed, ffmpegFirst, forceStereo, -1);
    }

    /** capH: display size cap height, 0 = no cap (clear),
     *  -1 = leave as built. Safe/plain applies the same
     *  subset (language, text-off, cap, force-stereo)
     *  with tunneling off: plain must not mean wrong
     *  audio language, subtitles forced on, a 4K variant
     *  on a 1080p panel, or the rejected surround track
     *  reselected -- Built-in honours all of those. */
    static void applyMedia3TrackPrefs(
            androidx.media3.exoplayer.ExoPlayer player,
            String audioLang, String textLang,
            boolean tunneling, float speed, boolean ffmpegFirst,
            boolean forceStereo, int capH) {
        if (player == null || !(player.getTrackSelector()
                instanceof androidx.media3.exoplayer.trackselection
                        .DefaultTrackSelector)) return;
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector ts =
                (androidx.media3.exoplayer.trackselection
                        .DefaultTrackSelector) player.getTrackSelector();
        // Idempotent (StartLogic.trackPrefsChanged): adopt /
        // hand-back reapplied identical prefs and cleared
        // overrides unconditionally, reselecting tracks on a
        // preparing/playing carried player (audio renderer
        // reset + timestamp re-join) and wiping manual picks.
        // Nothing changed = no setParameters at all; an
        // override clears only when its own choice changed.
        boolean textOff = "off".equals(textLang);
        String wantAudio = audioLang == null
                || audioLang.isEmpty() ? null : audioLang;
        String wantText = textOff || textLang == null
                || textLang.isEmpty() ? null : textLang;
        boolean wantTunneling = StartLogic.tunnelingAllowed(
                tunneling, speed, ffmpegFirst);
        int wantCapW = capH > 0 ? capH * 16 / 9
                : capH == 0 ? Integer.MAX_VALUE : -1;
        int wantCapH = capH > 0 ? capH
                : capH == 0 ? Integer.MAX_VALUE : -1;
        int wantMaxCh = forceStereo ? 2 : Integer.MAX_VALUE;
        androidx.media3.exoplayer.trackselection
                .DefaultTrackSelector.Parameters cur =
                ts.getParameters();
        String curAudio = cur.preferredAudioLanguages.isEmpty()
                ? null : cur.preferredAudioLanguages.get(0);
        String curText = cur.preferredTextLanguages.isEmpty()
                ? null : cur.preferredTextLanguages.get(0);
        boolean curTextOff = cur.disabledTrackTypes.contains(
                androidx.media3.common.C.TRACK_TYPE_TEXT);
        if (capH < 0) {
            wantCapW = cur.maxVideoWidth;
            wantCapH = cur.maxVideoHeight;
        }
        if (!StartLogic.trackPrefsChanged(curAudio, curText,
                curTextOff, cur.tunnelingEnabled,
                cur.allowVideoNonSeamlessAdaptiveness,
                cur.allowAudioNonSeamlessAdaptiveness,
                cur.maxVideoWidth, cur.maxVideoHeight,
                cur.maxAudioChannelCount, wantAudio, wantText,
                textOff, wantTunneling, wantCapW, wantCapH,
                wantMaxCh))
            return;
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                .Parameters.Builder b = ts.buildUponParameters();
        if (wantAudio == null ? curAudio != null
                : !wantAudio.equals(curAudio))
            b.clearOverridesOfType(
                    androidx.media3.common.C.TRACK_TYPE_AUDIO);
        if ((wantText == null ? curText != null
                : !wantText.equals(curText))
                || textOff != curTextOff)
            b.clearOverridesOfType(
                    androidx.media3.common.C.TRACK_TYPE_TEXT);
        b.setPreferredAudioLanguage(wantAudio);
        b.setPreferredTextLanguage(wantText);
        b.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,
                textOff);
        b.setTunnelingEnabled(wantTunneling);
        // Stock adaptiveness (allow non-seamless, the
        // Media3 default every other player ships):
        // forbidding it pinned ABR to the starting
        // variant on panels whose variants differ in
        // codec/profile, so Media3 stuck on a bad/low
        // variant Built-in adapts away from. Set true
        // explicitly: a reused player built under the
        // old false must not keep it.
        b.setAllowVideoNonSeamlessAdaptiveness(true);
        b.setAllowAudioNonSeamlessAdaptiveness(true);
        if (capH > 0) b.setMaxVideoSize(capH * 16 / 9, capH);
        else if (capH == 0) b.clearVideoSizeConstraints();
        // Audio rescue last step: stereo track only. A
        // surround track whose channel configuration the
        // box's AudioTrack rejects (init failed through
        // sink-off, FFmpeg flip and plain player) must not
        // be selected again; stereo is the floor every box
        // opens. Explicit MAX otherwise: a reused player
        // must not keep a previous item's stereo cap.
        b.setMaxAudioChannelCount(forceStereo ? 2
                : Integer.MAX_VALUE);
        ts.setParameters(b);
    }

    /** One Built-in setup for preview AND fullscreen (Ahmed:
     *  "Why preview and build in are not the same"): preview
     *  created its MediaPlayer bare, fullscreen set media/movie
     *  audio attributes, and a preview player carried into
     *  fullscreen kept the bare setup. Call after reset(),
     *  before setDataSource/prepareAsync, on every start. */
    /** Built-in setup shared preview/fullscreen: movie audio
     *  attributes + network wake mode. Media3 got
     *  WAKE_MODE_NETWORK, Built-in (the Live default) had
     *  none: CPU could doze/throttle mid-play on a TV box
     *  (Smarters holds WAKE_LOCK). MediaPlayer holds the
     *  lock only while playing, releases on pause/stop.
     *  WAKE_LOCK is in the manifest. */
    // ---- Built-in MediaPlayer pool (one instance, reused) ----
    // new MediaPlayer() on the main thread blocked >=8s in
    // ensureMp (hang screenshot 2026-12-17, U2 catalogue
    // HTTP 404): preview release -> fullscreen recreate
    // waits on a wedged mediaserver/decoder cleanup, main
    // thread frozen, error log popped. Reuse ONE instance:
    // park = clear listeners/surface + reset() (decoder
    // freed, native client kept), acquire = take parked.
    // Created on the main thread only: MediaPlayer is
    // not thread-safe and creation + all access must be
    // on one thread with a Looper (Android docs); the
    // worker-thread warm-up broke that contract.
    // Preview/fullscreen already enforce
    // one player / one connection, so one pooled instance
    // is the whole pool; a second parked extra is released.
    private static android.media.MediaPlayer pooledMp;

    // DNS-only prefetch (2026-12-27): resolve the focused
    // channel's host during the preview settle so prepare
    // skips cold DNS (20-300ms). No connection is opened:
    // a preconnect could consume a 1-connection slot.
    // Bounded: 60s TTL per host (the old forever-set never
    // re-warmed a host after the resolver cache expired,
    // and grew without bound), 64 hosts max (eldest
    // evicted), ONE worker thread, latest host wins (fast
    // zapping used to spawn a thread per channel flashed
    // past; only the settled channel matters). A failed
    // resolve or a dropped pending host clears its claim
    // so the next settle retries it.
    private static final long DNS_TTL_MS = 60_000;
    private static final int DNS_CAP = 64;
    private static final Object DNS_LOCK = new Object();
    private static final java.util.LinkedHashMap<String, Long>
            DNS_AT = new java.util.LinkedHashMap<>();
    private static String dnsPending; // latest host waiting
    private static long dnsPendingAt; // its claim stamp
    private static boolean dnsRunning;
    private static final java.util.concurrent.ExecutorService
            DNS_EXEC = java.util.concurrent.Executors
                    .newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "dns-prefetch");
                        t.setDaemon(true);
                        return t;
                    });

    static void prefetchDns(String url) {
        final String host;
        try {
            host = new java.net.URL(url).getHost();
        } catch (Throwable ignored) { return; }
        if (host == null || host.isEmpty()) return;
        synchronized (DNS_LOCK) {
            long now = System.currentTimeMillis();
            Long at = DNS_AT.get(host);
            if (at != null && now - at < DNS_TTL_MS) return;
            DNS_AT.remove(host); // refresh eviction order
            DNS_AT.put(host, now);
            while (DNS_AT.size() > DNS_CAP) {
                java.util.Iterator<String> it =
                        DNS_AT.keySet().iterator();
                it.next();
                it.remove();
            }
            // Latest wins: a still-pending host is dropped
            // and its claim cleared (never resolved).
            if (dnsPending != null
                    && !dnsPending.equals(host)
                    && Long.valueOf(dnsPendingAt).equals(
                            DNS_AT.get(dnsPending)))
                DNS_AT.remove(dnsPending);
            dnsPending = host;
            dnsPendingAt = now;
            if (dnsRunning) return;
            dnsRunning = true;
        }
        try {
            DNS_EXEC.execute(Ui::dnsDrain);
        } catch (Throwable ignored) {
            synchronized (DNS_LOCK) { dnsRunning = false; }
        }
    }

    private static void dnsDrain() {
        while (true) {
            final String host;
            final long claim;
            synchronized (DNS_LOCK) {
                host = dnsPending;
                claim = dnsPendingAt;
                dnsPending = null;
                if (host == null) {
                    dnsRunning = false;
                    return;
                }
            }
            try {
                java.net.InetAddress.getAllByName(host);
            } catch (Throwable ignored) {
                synchronized (DNS_LOCK) {
                    // Remove only our own claim: a newer
                    // claim for the same host stands.
                    if (Long.valueOf(claim).equals(
                            DNS_AT.get(host)))
                        DNS_AT.remove(host);
                }
            }
        }
    }

    static synchronized android.media.MediaPlayer acquireBuiltIn() {
        android.media.MediaPlayer mp = pooledMp;
        pooledMp = null;
        return mp != null ? mp : new android.media.MediaPlayer();
    }

    static void parkBuiltIn(android.media.MediaPlayer mp) {
        if (mp == null) return;
        try { mp.setOnPreparedListener(null); } catch (Throwable ignored) { }
        try { mp.setOnErrorListener(null); } catch (Throwable ignored) { }
        try { mp.setOnInfoListener(null); } catch (Throwable ignored) { }
        try { mp.setOnVideoSizeChangedListener(null); } catch (Throwable ignored) { }
        try { mp.setOnSeekCompleteListener(null); } catch (Throwable ignored) { }
        try { mp.setOnCompletionListener(null); } catch (Throwable ignored) { }
        try { mp.setOnBufferingUpdateListener(null); } catch (Throwable ignored) { }
        try { mp.setSurface(null); } catch (Throwable ignored) { }
        // Preview mutes this same pooled player (volume 0).
        // Park it clean at full volume: reset() does not
        // promise to restore the volume scalar, so a pooled
        // preview player reused in fullscreen could stay
        // silent on every channel (Ahmed 2026-12-18).
        try { mp.setVolume(1f, 1f); } catch (Throwable ignored) { }
        try { mp.reset(); } catch (Throwable ignored) { }
        synchronized (Ui.class) {
            if (pooledMp == null) { pooledMp = mp; return; }
        }
        try { mp.release(); } catch (Throwable ignored) { }
    }

    static void configureBuiltIn(Context ctx,
            android.media.MediaPlayer mp) {
        if (mp == null) return;
        try {
            mp.setAudioAttributes(
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes
                                    .USAGE_MEDIA)
                            .setContentType(android.media
                                    .AudioAttributes
                                    .CONTENT_TYPE_MOVIE)
                            .build());
        } catch (Exception ignored) { }
        try {
            if (ctx != null) mp.setWakeMode(ctx,
                    android.os.PowerManager.PARTIAL_WAKE_LOCK);
        } catch (Exception ignored) { }
    }

    // ---- Audio focus: ONE app-level request ----
    // Neither engine ever requested audio focus (Media3
    // builder handleAudioFocus=false, Built-in nothing).
    // Ahmed 2026-12-18: started, many channels no sound;
    // another app played fine, back here sound worked.
    // The other app claimed focus / woke the HDMI audio
    // route; we never did, so a stale focus holder or a
    // faded/muted route from before launch stayed in
    // charge of our sound. One request owned here, not
    // per player: preview -> fullscreen -> Back and
    // engine switches must not abandon/re-request (a
    // released player abandoning focus for the whole app
    // is the classic multi-player trap). Requested only
    // for AUDIBLE playback (fullscreen, unmuted preview);
    // muted preview must not duck anything. The listener
    // only tracks held/lost: no ducking (a silently
    // ducked stream that never restores is this same
    // bug), no pause (onPause already pauses when
    // backgrounded), playback never gated on the grant.
    private static Object focusRequest; // AudioFocusRequest 26+
    private static boolean focusHeld;
    private static final android.media.AudioManager
            .OnAudioFocusChangeListener focusListener = change -> {
        synchronized (Ui.class) {
            focusHeld = change == android.media.AudioManager
                    .AUDIOFOCUS_GAIN;
        }
    };

    static synchronized void requestAudioFocus(Context ctx) {
        if (ctx == null || focusHeld) return;
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) ctx
                            .getApplicationContext()
                            .getSystemService(
                                    Context.AUDIO_SERVICE);
            if (am == null) return;
            int r;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                if (focusRequest == null)
                    focusRequest = Focus26.build(focusListener);
                r = Focus26.request(am, focusRequest);
            } else {
                r = am.requestAudioFocus(focusListener,
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager
                                .AUDIOFOCUS_GAIN);
            }
            focusHeld = r == android.media.AudioManager
                    .AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable ignored) { }
    }

    static synchronized void abandonAudioFocus(Context ctx) {
        if (ctx == null) { focusHeld = false; return; }
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) ctx
                            .getApplicationContext()
                            .getSystemService(
                                    Context.AUDIO_SERVICE);
            if (am != null) {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    if (focusRequest != null)
                        Focus26.abandon(am, focusRequest);
                } else {
                    am.abandonAudioFocus(focusListener);
                }
            }
        } catch (Throwable ignored) { }
        focusHeld = false;
    }

    /** API-26 classes isolated so minSdk 21 never loads
     *  AudioFocusRequest (same pattern as Normalize). */
    private static final class Focus26 {
        static Object build(android.media.AudioManager
                .OnAudioFocusChangeListener listener) {
            return new android.media.AudioFocusRequest
                    .Builder(android.media.AudioManager
                            .AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                            new android.media.AudioAttributes
                                    .Builder()
                                    .setUsage(android.media
                                            .AudioAttributes
                                            .USAGE_MEDIA)
                                    .setContentType(android.media
                                            .AudioAttributes
                                            .CONTENT_TYPE_MOVIE)
                                    .build())
                    .setOnAudioFocusChangeListener(listener)
                    // Deliver duckable losses to the listener
                    // instead of the system silently ducking
                    // us and maybe never restoring.
                    .setWillPauseWhenDucked(true)
                    .build();
        }
        static int request(android.media.AudioManager am,
                Object req) {
            return am.requestAudioFocus(
                    (android.media.AudioFocusRequest) req);
        }
        static void abandon(android.media.AudioManager am,
                Object req) {
            am.abandonAudioFocusRequest(
                    (android.media.AudioFocusRequest) req);
        }
    }

    /** Learned/preferred audio + subtitle track selection,
     *  shared by preview and fullscreen: fullscreen selected
     *  them on prepared, preview never did, so preview could
     *  play a different (or silent) audio track than the same
     *  channel in fullscreen. Prepared players only:
     *  getTrackInfo/selectTrack before onPrepared are
     *  invalid-state calls.
     *  selectVideo: ONLY on the onPrepared path, before
     *  start. Carry adopt / hand-back of an already playing
     *  player must not re-select video: on Android 5-7 the
     *  selected track is unknowable (getSelectedTrack is
     *  API 26+), so it re-selected the playing track on
     *  every preview->fullscreen and Back, reconfiguring
     *  the decoder on a healthy picture. Preview/fullscreen
     *  onPrepared already selected it before the carry. */
    private static android.media.MediaCodecList codecCache;

    private static android.media.MediaCodecList codecs() {
        if (codecCache == null) codecCache =
                new android.media.MediaCodecList(
                        android.media.MediaCodecList
                                .REGULAR_CODECS);
        return codecCache;
    }

    /** Restore a selection clobbered by selectTrack(video):
     *  deselected or switched, unless a language pick made
     *  it; deselect an auto-selected track that was off. */
    private static void restoreClobbered(
            android.media.MediaPlayer mp, int type,
            int before, boolean picked) {
        if (picked) return;
        try {
            int now = mp.getSelectedTrack(type);
            if (before >= 0 && now != before)
                mp.selectTrack(before);
            else if (before < 0 && now >= 0
                    && type != android.media.MediaPlayer
                            .TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                mp.deselectTrack(now);
        } catch (Throwable ignored) { }
    }

    static void selectBuiltInTracks(android.media.MediaPlayer mp,
            String audioLang, String textLang) {
        selectBuiltInTracks(mp, audioLang, textLang, false);
    }

    static void selectBuiltInTracks(android.media.MediaPlayer mp,
            String audioLang, String textLang,
            boolean selectVideo) {
        if (mp == null) return;
        android.media.MediaPlayer.TrackInfo[] infos;
        try {
            infos = mp.getTrackInfo();
        } catch (Throwable ignored) { return; }
        if (infos == null) return;
        boolean api26 = android.os.Build.VERSION.SDK_INT >= 26;
        int selAudioBefore = -1, selTextBefore = -1;
        int selTimedBefore = -1;
        if (api26) try {
            selAudioBefore = mp.getSelectedTrack(
                    android.media.MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_AUDIO);
            selTextBefore = mp.getSelectedTrack(
                    android.media.MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_SUBTITLE);
            selTimedBefore = mp.getSelectedTrack(
                    android.media.MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_TIMEDTEXT);
        } catch (Throwable ignored) { }
        if (selectVideo && api26) {
            // Video first, explicitly: vendor stagefright can
            // prepare a multi-audio HEVC TS with no video
            // track selected (audio only, no picture ever),
            // while Media3/other apps select it and play.
            // Isolated: a vendor selectTrack throw must not
            // block the audio/subtitle selection below (it
            // did: one try around everything).
            try {
                selectBuiltInVideoTrack(mp, infos, true);
            } catch (Throwable ignored) { }
        }
        // First match per type only (last-match-wins picked
        // the second same-language track), and never
        // re-select the already-selected track on carry
        // adopt/hand-back (decoder reconfigure, the fault
        // the video path already avoids).
        boolean audioPicked = false, subPicked = false;
        boolean timedPicked = false;
        for (int i = 0; i < infos.length; i++) {
            try {
                String lang = infos[i].getLanguage();
                if (lang == null) continue;
                int type = infos[i].getTrackType();
                boolean audio = type == android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_AUDIO;
                boolean sub = type == android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE;
                boolean timed = type == android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT;
                if (audio && !audioPicked && audioLang != null
                        && lang.equalsIgnoreCase(audioLang)) {
                    audioPicked = true;
                    if (!api26 || mp.getSelectedTrack(type) != i)
                        mp.selectTrack(i);
                } else if ((sub && !subPicked
                        || timed && !timedPicked)
                        && textLang != null
                        && lang.equalsIgnoreCase(textLang)) {
                    if (sub) subPicked = true;
                    else timedPicked = true;
                    if (!api26 || mp.getSelectedTrack(type) != i)
                        mp.selectTrack(i);
                }
            } catch (Throwable ignored) { }
        }
        if (api26) {
            // Vendor selectTrack clobbering audio/
            // subtitle: restore deselected AND switched
            // selections the language picks did not make,
            // deselect a subtitle it auto-selected, and
            // recheck video (language picks can clobber it).
            restoreClobbered(mp, android.media.MediaPlayer
                    .TrackInfo.MEDIA_TRACK_TYPE_AUDIO,
                    selAudioBefore, audioPicked);
            restoreClobbered(mp, android.media.MediaPlayer
                    .TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE,
                    selTextBefore, subPicked);
            restoreClobbered(mp, android.media.MediaPlayer
                    .TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,
                    selTimedBefore, timedPicked);
            try { selectBuiltInVideoTrack(mp, infos, false); }
            catch (Throwable ignored) { }
        } else if (selectVideo) {
            // Old Android cannot report selection: language
            // picks first, video last, so a clobbering
            // audio select cannot deselect video after it.
            try { selectBuiltInVideoTrack(mp, infos, true); }
            catch (Throwable ignored) { }
        }
    }

    /** Select the video track when none is selected.
     *  allowUnknown: onPrepared before start, where old
     *  Android cannot report the selection; late-track
     *  (metadata update, already playing) passes false, so
     *  only a KNOWN unselected video track (API 26+) is
     *  selected mid-playback, never a playing one.
     *  Returns true when a track was selected. */
    static boolean selectBuiltInVideoTrack(
            android.media.MediaPlayer mp, boolean allowUnknown) {
        if (mp == null) return false;
        try {
            return selectBuiltInVideoTrack(mp, mp.getTrackInfo(),
                    allowUnknown);
        } catch (Throwable ignored) { return false; }
    }

    private static boolean selectBuiltInVideoTrack(
            android.media.MediaPlayer mp,
            android.media.MediaPlayer.TrackInfo[] infos,
            boolean allowUnknown) {
        if (mp == null || infos == null) return false;
        boolean api26 = android.os.Build.VERSION.SDK_INT >= 26;
        if (!api26 && !allowUnknown) return false;
        boolean[] isVideo = new boolean[infos.length];
        int videoCount = 0;
        for (int i = 0; i < infos.length; i++) {
            try {
                isVideo[i] = infos[i].getTrackType()
                        == android.media.MediaPlayer.TrackInfo
                                .MEDIA_TRACK_TYPE_VIDEO;
                if (isVideo[i]) videoCount++;
            } catch (Throwable ignored) { }
        }
        int selVideo = -1;
        if (api26) try {
            selVideo = mp.getSelectedTrack(android.media
                    .MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO);
        } catch (Throwable ignored) { selVideo = -1; }
        // Support matters choosing among >1 video,
        // including a selected-but-undecodable track.
        boolean[] supported = null;
        if (api26 && videoCount > 1) {
            supported = new boolean[infos.length];
            for (int i = 0; i < infos.length; i++) {
                if (!isVideo[i]) continue;
                try {
                    android.media.MediaFormat f =
                            infos[i].getFormat();
                    if (f != null) supported[i] = codecs()
                            .findDecoderForFormat(f) != null;
                } catch (Throwable ignored) { }
            }
        }
        int pick = StartLogic.builtInVideoTrackToSelect(
                isVideo, selVideo, supported);
        if (pick < 0) return false;
        // Vendor selectTrack(video) can clobber the audio/
        // subtitle/timedtext selection. The onPrepared path
        // restores after its language picks, but the late-
        // track (metadata) path had no restore at all:
        // picture arrived, sound/subtitles vanished.
        int[] before = new int[]{-1, -1, -1};
        int[] types = new int[]{
                android.media.MediaPlayer.TrackInfo
                        .MEDIA_TRACK_TYPE_AUDIO,
                android.media.MediaPlayer.TrackInfo
                        .MEDIA_TRACK_TYPE_SUBTITLE,
                android.media.MediaPlayer.TrackInfo
                        .MEDIA_TRACK_TYPE_TIMEDTEXT};
        if (api26) for (int k = 0; k < types.length; k++)
            try { before[k] = mp.getSelectedTrack(types[k]); }
            catch (Throwable ignored) { }
        try {
            mp.selectTrack(pick);
        } catch (Throwable ignored) { return false; }
        if (api26) for (int k = 0; k < types.length; k++)
            restoreClobbered(mp, types[k], before[k], false);
        return true;
    }

    /** Prepared Built-in exposes a video track at all. */
    static boolean builtInHasVideoTrack(
            android.media.MediaPlayer mp) {
        if (mp == null) return false;
        try {
            for (android.media.MediaPlayer.TrackInfo t
                    : mp.getTrackInfo())
                if (t.getTrackType() == android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                    return true;
        } catch (Throwable ignored) { }
        return false;
    }

    /** Prepared Built-in track state for the trace/Error log:
     *  proves from one Info photo whether stagefright exposed
     *  a video track at all and whether it is selected (the
     *  HEVC audio-only channel: Media3 hardware picture,
     *  Built-in sound only). Mime is the SELECTED video
     *  track's (the last track's mime misled multi-video).
     *  No name/URL/credentials. */
    static String builtInTrackSummary(
            android.media.MediaPlayer mp) {
        if (mp == null) return "built-in tracks unknown";
        try {
            boolean api26 =
                    android.os.Build.VERSION.SDK_INT >= 26;
            int sel = api26 ? mp.getSelectedTrack(
                    android.media.MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_VIDEO) : -2;
            int video = 0, audio = 0;
            String vMime = "", firstMime = "";
            android.media.MediaPlayer.TrackInfo[] infos =
                    mp.getTrackInfo();
            for (int i = 0; i < infos.length; i++) {
                android.media.MediaPlayer.TrackInfo t = infos[i];
                if (t.getTrackType() == android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                    video++;
                    if (api26 && t.getFormat() != null) {
                        String m = t.getFormat().getString(
                                android.media.MediaFormat.KEY_MIME);
                        if (m != null) {
                            if (firstMime.isEmpty())
                                firstMime = m;
                            if (i == sel) vMime = m;
                        }
                    }
                } else if (t.getTrackType()
                        == android.media.MediaPlayer.TrackInfo
                                .MEDIA_TRACK_TYPE_AUDIO) audio++;
            }
            // Selected index stale/non-video with no mime of
            // its own: showing the FIRST track's mime beside
            // it misleads the photo. Fallback only when no
            // selection is known (sel < 0, incl. API < 26).
            return StartLogic.builtInTrackSummaryLine(video,
                    audio, vMime.isEmpty() && sel < 0
                            ? firstMime : vMime,
                    sel, mp.getVideoWidth(), mp.getVideoHeight());
        } catch (Throwable e) {
            return "built-in tracks unknown";
        }
    }

    /**
     * Built-in (platform MediaPlayer) silent-audio check, shared
     * by fullscreen and preview. Returns the one-tap line text
     * ("AC3 audio needs Media3 player") when an audio track is
     * present but this device has no platform decoder for its
     * codec, or no audio track is selected; "" when audio is
     * fine/unknown; null when the stream has no audio track at
     * all (Media3 cannot invent one, so no Switch is offered).
     * Track format/selected-track APIs are API 26+; older
     * Android relies on MEDIA_INFO_AUDIO_NOT_PLAYING instead.
     * Picture keeps playing either way: never auto-switch.
     */
    static String builtInAudioNeedsMedia3(
            android.media.MediaPlayer mp) {
        if (mp == null) return "";
        try {
            boolean hasAudio = false;
            String needs = "";
            int selected = android.os.Build.VERSION.SDK_INT >= 26
                    ? mp.getSelectedTrack(android.media.MediaPlayer
                            .TrackInfo.MEDIA_TRACK_TYPE_AUDIO) : -2;
            android.media.MediaPlayer.TrackInfo[] infos =
                    mp.getTrackInfo();
            for (int i = 0; i < infos.length; i++) {
                android.media.MediaPlayer.TrackInfo t = infos[i];
                if (t.getTrackType() != android.media.MediaPlayer
                        .TrackInfo.MEDIA_TRACK_TYPE_AUDIO) continue;
                hasAudio = true;
                if (android.os.Build.VERSION.SDK_INT < 26) continue;
                android.media.MediaFormat f = t.getFormat();
                if (f == null) continue;
                String mime = f.getString(
                        android.media.MediaFormat.KEY_MIME);
                boolean hasDecoder = false;
                try {
                    hasDecoder = codecs()
                            .findDecoderForFormat(f) != null;
                    // MP1/MP2: no codec declares audio/mpeg-L2,
                    // but Built-in plays it through the platform
                    // MP3 decoder (audio/mpeg). Query the
                    // remapped mime too, or the MP2 one-tap line
                    // cries wolf on a channel with sound.
                    String q = StartLogic.decoderQueryMime(mime);
                    if (!hasDecoder && q != null
                            && !q.equals(mime)) {
                        android.media.MediaFormat rf =
                                new android.media.MediaFormat();
                        rf.setString(android.media.MediaFormat
                                .KEY_MIME, q);
                        hasDecoder = codecs()
                                .findDecoderForFormat(rf) != null;
                    }
                } catch (Exception ignored) { }
                if (i == selected && hasDecoder)
                    return ""; // playing track decodes: silent no more
                if ((selected < 0 || i == selected)
                        && StartLogic.audioNeedsMedia3(mime, hasDecoder))
                    needs = StartLogic.audioNeedsMedia3Line(mime);
            }
            if (!hasAudio) return null;
            if (needs.length() > 0) return needs;
            if (selected == -1)
                return StartLogic.audioNeedsMedia3Line("");
            return "";
        } catch (Exception e) {
            return ""; // unknown: never cry wolf, picture plays
        }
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
        e.setBackground(new HighlightDrawable(c,
                HighlightDrawable.FIELD, false));
        e.setPadding(dp(c, 16), dp(c, 7), dp(c, 16), dp(c, 7));
        e.setMinHeight(dp(c, 38)); e.setMinimumHeight(dp(c, 38));
        e.setSingleLine(true);
        noGlow(e);
        if (password) {
            e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            // Long-press shows/hides, every password field in the app
            // (account, encrypted export/import). Preserves the
            // input class. One toggle implementation, shared
            // with the Show/Hide button so the two can never
            // disagree about the current state.
            e.setOnLongClickListener(v -> {
                togglePassword(e);
                return true;
            });
        }
        return e;
    }

    /** True when a password field is currently readable.
     *  Variation-based: flag equality broke whenever any
     *  other input flag was present. */
    static boolean passwordShown(EditText e) {
        int variation = e.getInputType()
                & android.text.InputType.TYPE_MASK_VARIATION;
        return variation
                != android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != android.text.InputType
                        .TYPE_NUMBER_VARIATION_PASSWORD;
    }

    /** Show/hide a password field, preserving input class.
     *  Returns the new shown state. */
    static boolean togglePassword(EditText e) {
        boolean shown = passwordShown(e);
        int base = e.getInputType()
                & ~android.text.InputType.TYPE_MASK_VARIATION;
        if (!shown) e.setInputType(base);
        else e.setInputType(base | ((base
                & android.text.InputType.TYPE_MASK_CLASS)
                == android.text.InputType.TYPE_CLASS_NUMBER
                ? android.text.InputType
                        .TYPE_NUMBER_VARIATION_PASSWORD
                : android.text.InputType
                        .TYPE_TEXT_VARIATION_PASSWORD));
        e.setSelection(e.getText().length());
        return !shown;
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
        noGlow(lv);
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

    /** Select/highlight a row WITHOUT moving it to the top
     *  (Ahmed 2026-12-18, every list: category, channel,
     *  movie, series, season, episode, Quran). Visible row:
     *  keep its exact on-screen offset. Off-screen row:
     *  land with up to two context rows above it. Plain
     *  setSelection(pos) pinned the row to the top. */
    static void selectInPlace(android.widget.AbsListView lv,
            int pos) {
        if (lv == null || pos < 0) return;
        int first = lv.getFirstVisiblePosition();
        View child = lv.getChildAt(pos - first);
        if (child != null) {
            lv.setSelectionFromTop(pos,
                    child.getTop() - lv.getPaddingTop());
            return;
        }
        View any = lv.getChildAt(0);
        int rowH = any != null && any.getHeight() > 0
                ? any.getHeight() : dp(lv.getContext(), 48);
        int cols = lv instanceof android.widget.GridView
                ? Math.max(1, ((android.widget.GridView) lv)
                        .getNumColumns()) : 1;
        lv.setSelectionFromTop(pos, ScrollLogic.contextOffset(
                pos / cols, lv.getHeight(), rowH));
    }

    static android.app.AlertDialog.Builder dialog(Context c) {
        return new ThemedBuilder(c);
    }

    private static final class ThemedBuilder
            extends android.app.AlertDialog.Builder {
        private int checkedItem = -1;
        ThemedBuilder(Context c) { super(c, R.style.AppDialog); }

        @Override public android.app.AlertDialog.Builder
                setSingleChoiceItems(CharSequence[] items,
                        int checked,
                        android.content.DialogInterface
                                .OnClickListener listener) {
            checkedItem = checked;
            return super.setSingleChoiceItems(items, checked,
                    listener);
        }
        @Override public android.app.AlertDialog.Builder
                setSingleChoiceItems(
                        android.widget.ListAdapter adapter,
                        int checked,
                        android.content.DialogInterface
                                .OnClickListener listener) {
            checkedItem = checked;
            return super.setSingleChoiceItems(adapter, checked,
                    listener);
        }

        /** Android opens a single-choice list with the checked
         *  row pinned to the top. Put it back in context (up
         *  to two rows above), unless the user already moved. */
        private void placeChecked(android.app.AlertDialog d) {
            if (checkedItem < 0) return;
            android.widget.ListView lv = d.getListView();
            if (lv == null) return;
            final int at = checkedItem;
            lv.post(() -> {
                if (lv.getSelectedItemPosition() != at) return;
                View child = lv.getChildAt(0);
                int rowH = child != null && child.getHeight() > 0
                        ? child.getHeight()
                        : dp(lv.getContext(), 48);
                lv.setSelectionFromTop(at,
                        ScrollLogic.contextOffset(at,
                                lv.getHeight(), rowH));
            });
        }

        @Override public android.app.AlertDialog show() {
            android.app.AlertDialog d = super.show();
            styleDialog(d);
            placeChecked(d);
            return d;
        }

        @Override public android.app.AlertDialog create() {
            android.app.AlertDialog d = super.create();
            d.setOnShowListener(x -> {
                styleDialog(d);
                placeChecked(d);
            });
            return d;
        }
    }

    /** Dialog list-row background under the one-highlight
     *  arbiter: checked fill yields while focus/hover elsewhere. */
    static android.graphics.drawable.Drawable dialogRowBg(Context c) {
        return new HighlightDrawable(c, HighlightDrawable.DIALOG, false);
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
        // No immersive on dialog: it caused ghost/double dialog
        // frames on Ahmed's phone. Dim behind instead.
        try { d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            d.getWindow().setDimAmount(0.6f); } catch (Exception ignored) {}
        try {
            android.view.Window w = d.getWindow();
            if (w != null) {
                // Always our near-black surface: some TV OEM
                // dialog themes paint blue behind/around the
                // custom view (Ahmed photo) if left to platform.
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
            // Transparent: row background is the one highlight;
            // selector + row both painting = two highlights.
            lv.setSelector(new android.graphics.drawable
                    .ColorDrawable(0));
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
            setBg(ct, HighlightDrawable.DIALOG, false);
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
            noGlow(b);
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

    /** Destructive confirm with Cancel focused by default, so a
     *  stray OK press never deletes (other app confirm). */
    static void confirm(Context c, String title, String msg,
            String action, Runnable onYes) {
        android.app.AlertDialog d = dialog(c)
                .setTitle(title).setMessage(msg)
                .setPositiveButton(action, (x, w) -> onYes.run())
                .setNegativeButton("Cancel", null)
                .create();
        d.show();
        android.widget.Button cancel = d.getButton(
                android.app.AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) cancel.requestFocus();
    }

    /**
     * Show a menu dialog whose list wraps cyclically on the D-pad:
     * Down on the last item goes to the first, Up on the first goes
     * to the last (Ahmed: menus must be cyclic). Mouse/touch/wheel
     * behaviour is unchanged. Long content lists do NOT use this.
     */
    /** Long lists: no cyclic wrap, scroll stays where it is. */
    static android.app.AlertDialog showPlain(
            android.app.AlertDialog.Builder b) {
        android.app.AlertDialog d = b.create();
        d.show();
        return d;
    }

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
                selectInPlace(lv, next);
                return true;
            });
        }
        return d;
    }
}
