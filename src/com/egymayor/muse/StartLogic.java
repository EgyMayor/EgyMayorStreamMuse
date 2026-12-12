package com.egymayor.muse;

/**
 * Pure fast-start + cyclic-menu logic (no Android), unit-tested.
 *
 * Fast start: playback should begin on the smallest safe buffer and
 * grow from there, instead of waiting for a large cushion before the
 * first frame. Buffer level (Small/Auto/Large, learned per account
 * after stalls) still controls how much cushion is kept once playing
 * and how much is required to resume after a rebuffer — it no longer
 * makes the first frame wait for seconds of media.
 */
final class StartLogic {
    private StartLogic() { }

    // ---- cyclic menus / values -------------------------------------
    /** Playback speeds, in cycle order. Pressing Speed wraps 2 -> 0.75. */
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};

    /** Index wrapped into [0,count): down past last -> first, up past first -> last. */
    static int wrapIndex(int index, int count) {
        if (count <= 0) return -1;
        int r = index % count;
        return r < 0 ? r + count : r;
    }

    /** Next index in a cycle (delta may be -1/+1), wrapping at both ends. */
    static int cycleIndex(int current, int delta, int count) {
        if (count <= 0) return -1;
        return wrapIndex(current + delta, count);
    }

    /** Nearest speed slot for a stored speed (tolerates 0.5/1.75 etc). */
    static int speedIndex(float speed) {
        int best = 1;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < SPEEDS.length; i++) {
            float d = Math.abs(SPEEDS[i] - speed);
            if (d < bestDiff) { bestDiff = d; best = i; }
        }
        return best;
    }

    /** Speed after one Speed press: next in list, wrapping max -> min. */
    static float nextSpeed(float speed) {
        return SPEEDS[cycleIndex(speedIndex(speed), 1, SPEEDS.length)];
    }

    // ---- merged Size + Columns picker (Ahmed: list 1 to 10,
    // NOT cyclic: D-pad stops at both ends, no wrap) -------------
    /** Columns are exactly 1..10 in the picker. */
    static int clampCols(int v) { return v < 1 ? 1 : v > 10 ? 10 : v; }

    /** Effective columns: stored 1..10 wins; legacy Auto (0/other)
     *  maps from UI size (S=5, M=4, L=3) as before. */
    static int effectiveCols(int stored, String uiSize) {
        if (stored >= 1 && stored <= 10) return stored;
        return "S".equals(uiSize) ? 5 : "L".equals(uiSize) ? 3 : 4;
    }

    /** Non-cyclic step: stops at first/last, never wraps. */
    static int clampedIndex(int current, int delta, int count) {
        if (count <= 0) return -1;
        int n = current + delta;
        return n < 0 ? 0 : n >= count ? count - 1 : n;
    }

    // ---- live preview-first press (Ahmed) ------------------------
    static final int PRESS_PREVIEW = 1;
    static final int PRESS_FULLSCREEN = 2;

    /**
     * First press on a live channel plays it in the preview pane;
     * pressing the SAME channel again goes fullscreen. Hover/focus
     * preview alone does not count as the first press, and remote
     * OK, mouse click and touch all follow this same rule.
     * pressedKey = channel whose first press already previewed.
     */
    static int livePressAction(String pressedKey, String key) {
        return key != null && key.equals(pressedKey)
                ? PRESS_FULLSCREEN : PRESS_PREVIEW;
    }

    // ---- player bars + seek buttons ------------------------------
    /** Seek-button target clamped to [0, duration] (duration<=0: only >=0). */
    static long seekTargetMs(long posMs, long deltaMs, long durMs) {
        long t = Math.max(0, posMs + deltaMs);
        return durMs > 0 ? Math.min(t, durMs) : t;
    }

    /** 0..100 percent for a value/max pair (volume bar). */
    static int percentOf(int value, int max) {
        if (max <= 0) return 0;
        int p = Math.round(100f * value / max);
        return p < 0 ? 0 : p > 100 ? 100 : p;
    }

    /** Stream volume step nearest to a 0..100 percent. */
    static int volumeForPercent(int percent, int max) {
        if (max <= 0) return 0;
        int p = percent < 0 ? 0 : percent > 100 ? 100 : percent;
        return Math.round(p * max / 100f);
    }

    /** Brightness percent clamped 1..100 (never a black screen). */
    static int clampBrightnessPercent(int p) {
        return p < 1 ? 1 : p > 100 ? 100 : p;
    }

    // ---- auto-reconnect (all media) ------------------------------
    static final int MAX_RECONNECTS = 8;

    /** Backoff 0.5/1.5/3/6/12s capped + jitter 0..499ms.
     *  First retry is quick (most live drops are a panel hiccup);
     *  later attempts still back off so a dead server is not hammered. */
    static long reconnectDelayMs(int attempt, long jitterSeed) {
        long[] steps = {500, 1500, 3000, 6000, 12000};
        int i = attempt < 1 ? 0 : Math.min(attempt - 1, steps.length - 1);
        long jitter = Math.abs(jitterSeed % 500);
        return steps[i] + jitter;
    }

    static boolean shouldReconnect(int reconnects, boolean userPaused,
            boolean gaveUp) {
        return !userPaused && !gaveUp && reconnects < MAX_RECONNECTS;
    }

    /** Transient failures must not mark a channel dead. */
    static boolean isTransientWhy(String why) {
        if (why == null) return true;
        String w = why.toLowerCase(java.util.Locale.US);
        return w.contains("network") || w.contains("timed out")
                || w.contains("timeout") || w.contains("connection")
                || w.contains("stall") || w.contains("ended")
                || w.contains("behind the live window")
                || w.contains("unreachable") || w.contains("reset")
                || w.contains("eof") || w.contains("http error");
    }

    /** Position to resume after a drop: VOD/Quran keep position,
     *  live/radio rejoin at the live edge (0). */
    static long reconnectResumeMs(boolean live, long posMs,
            long pendingMs) {
        if (live) return 0;
        return pendingMs > 0 ? pendingMs : Math.max(0, posMs);
    }

    // ---- buffer policy ----------------------------------------------
    /**
     * LoadControl durations {minBufferMs, maxBufferMs,
     * bufferForPlaybackMs, bufferForPlaybackAfterRebufferMs}.
     * Startup is deliberately small (first frame fast); min/max keep
     * growing the cushion while playing. Learned "Large" (stall-prone
     * account) keeps a bigger cushion and rebuffer threshold, but its
     * startup wait is still far below the old flat 1200 ms.
     */
    static int[] bufferDurationsMs(String level, boolean live, boolean quran) {
        boolean small = "Small".equals(level);
        boolean large = "Large".equals(level);
        if (quran) return new int[]{4000, 30000, 400, 1000};
        if (live) {
            // v0.9.32 (Ahmed: live buffering too long, channel must
            // show fast): first frame after only 200-300 ms of media
            // at EVERY level, even learned-Large. Stability is kept
            // behind the picture: min == max (steady drip refill, no
            // fill-stop-refill burst loop) with a 12/20/40 s cushion
            // and a rebuffer threshold well above the startup one.
            if (small) return new int[]{12000, 12000, 200, 900};
            if (large) return new int[]{40000, 40000, 300, 2000};
            return new int[]{20000, 20000, 250, 1200};
        }
        if (small) return new int[]{6000, 30000, 700, 1500};
        if (large) return new int[]{25000, 90000, 1500, 3000};
        return new int[]{12000, 50000, 1000, 2000};
    }

    /** Preview pane: same fast first frame, smaller cushion (it is
     *  muted and replaced on the next focus move). */
    static int[] previewBufferDurationsMs() {
        return new int[]{8000, 8000, 200, 900};
    }

    /** Byte ceiling guard (not a target; time thresholds win). */
    static int targetBufferBytes(String level, boolean live) {
        if (!live) return 32 * 1024 * 1024;
        if ("Small".equals(level)) return 12 * 1024 * 1024;
        if ("Large".equals(level)) return 24 * 1024 * 1024;
        return 16 * 1024 * 1024;
    }

    /** HTTP connect timeout: fail over to next form/engine sooner. */
    static int connectTimeoutMs(boolean live) { return live ? 5000 : 10000; }

    /** HTTP read timeout: a silent segment should not hang 30 s. */
    static int readTimeoutMs(boolean live) { return live ? 8000 : 20000; }

    /**
     * How long an attempt may take to become ready before the ladder
     * tries the next form/engine. Was a flat 25 s: a dead form made
     * the user watch "Loading…" for 25 s before anything else was
     * even tried. Live first attempt gets the most patience (cold
     * DNS/TLS), later attempts less (connection already warm).
     */
    static long startTimeoutMs(boolean live, int attempt) {
        // Live: a form/engine that has not produced a ready stream
        // in 7 s (5 s once warm) is hung, not slow — try the next
        // form/engine instead of making the user watch buffering.
        // The ladder + reconnect still bound the total wait.
        if (live) return attempt <= 1 ? 7000 : 5000;
        return attempt <= 1 ? 20000 : 15000;
    }

    /** Media3 load-error retries before surfacing to the ladder.
     *  Live gets one: each internal retry is silent buffering time
     *  before the visible form/engine failover can even start. */
    static int loadRetryCount(boolean live) { return live ? 1 : 3; }

    /** Preview debounce: warm the focused channel almost at once,
     *  still enough to skip channels flashed past while scrolling.
     *  A press never waits for this (it starts preview directly). */
    static final int PREVIEW_DELAY_MS = 120;

    /** Preview hang watchdog: no ready state in this long means the
     *  preview form is hung; fall to the other form / reconnect
     *  instead of a frozen preview pane forever. */
    static final int PREVIEW_TIMEOUT_MS = 6000;

    /** Ladder throttle: coalesce duplicate error callbacks without
     *  adding over a second to a real form/engine failover. */
    static final int LADDER_THROTTLE_MS = 300;

    // ---- side Previous/Next (Ahmed: only arrow, up/down) -----------
    /** Side pills are arrows only, no text: Previous = up, Next = down
     *  (channel/surah list direction). Bottom transport bar keeps the
     *  Previous/Next text labels. Slim, but still a real touch target. */
    static final String SIDE_PREV_LABEL = "\u25b2"; // ▲
    static final String SIDE_NEXT_LABEL = "\u25bc"; // ▼
    static final int SIDE_ARROW_W_DP = 52;
    static final int SIDE_ARROW_H_DP = 40;

    // ---- duration display (Ahmed: seconds, not ms) ------------------
    /** 1038 -> "1.0s", 250 -> "0.3s", 12000 -> "12.0s". Every
     *  user-visible duration uses this, never raw ms. */
    static String formatSeconds(long ms) {
        long v = Math.max(0, ms);
        return String.format(java.util.Locale.US, "%.1fs", v / 1000.0);
    }

    // ---- black-screen / no-picture policy ---------------------------
    /** Ready but no rendered frame this long = black screen, not slow:
     *  switch engine. Live is tighter (zap must show fast); a channel
     *  that reported "started in 1.0s" with no frame by 4.0s is black. */
    static long noPictureLimitMs(boolean live) { return live ? 4000 : 5000; }

    /**
     * True when this attempt must fail over for no picture. Fires while
     * playing OR buffering OR position advancing (Built-in MediaPlayer
     * reports not-playing while it buffers a black picture, which used
     * to exempt exactly the black channels). Never for audio-only
     * (Quran / no video track), never while the user paused.
     */
    static boolean shouldFailNoPicture(boolean ready, boolean renderedFrame,
            boolean hasVideo, boolean userPaused, boolean playing,
            boolean buffering, boolean advancing, long sinceReadyMs,
            boolean live) {
        return ready && !renderedFrame && hasVideo && !userPaused
                && (playing || buffering || advancing)
                && sinceReadyMs > noPictureLimitMs(live);
    }

    /** An attempt is only "good" (learn engine/form/UA, clear dead)
     *  once a frame actually rendered; ready+advancing audio over a
     *  black screen must never be learned as the winning combo.
     *  Audio-only Quran is proven by ready/advancing alone. */
    static boolean pictureProven(boolean renderedFrame, boolean quran) {
        return renderedFrame || quran;
    }

    // End-of-media actions.
    static final int END_LADDER = 0, END_REPEAT_ONE = 1,
            END_NEXT = 2, END_WRAP = 3, END_FINISHED = 4;
    static final int REPEAT_OFF = 0, REPEAT_ONE = 1, REPEAT_ALL = 2;

    /** What to do when media truly ends (never on drop/error). */
    static int endAction(boolean live, int repeatMode, int idx,
            int size) {
        if (live) return END_LADDER;
        if (repeatMode == REPEAT_ONE) return END_REPEAT_ONE;
        if (idx + 1 < size) return END_NEXT;
        if (repeatMode == REPEAT_ALL && size > 0) return END_WRAP;
        return END_FINISHED;
    }

    static int nextRepeatMode(int mode) {
        return mode == REPEAT_ALL ? REPEAT_ONE
                : mode == REPEAT_ONE ? REPEAT_OFF : REPEAT_ALL;
    }

    static String repeatLabel(int mode) {
        return mode == REPEAT_ALL ? "Repeat: All"
                : mode == REPEAT_ONE ? "Repeat: One" : "Repeat: Off";
    }

    /** Restored tab must be a real section (0 Live 1 Movies 2 Series). */
    static int clampTab(int t) { return t < 0 || t > 2 ? 0 : t; }
    static int clampLevel(int l) { return l < 0 || l > 2 ? 0 : l; }
}
