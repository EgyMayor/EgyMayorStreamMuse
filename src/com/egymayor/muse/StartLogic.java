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
    static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 2f};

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
            if (small) return new int[]{4000, 20000, 400, 1200};
            if (large) return new int[]{15000, 60000, 1000, 2500};
            return new int[]{8000, 40000, 600, 1500};
        }
        if (small) return new int[]{6000, 30000, 700, 1500};
        if (large) return new int[]{25000, 90000, 1500, 3000};
        return new int[]{12000, 50000, 1000, 2000};
    }

    /** HTTP connect timeout: fail over to next form/engine sooner. */
    static int connectTimeoutMs(boolean live) { return live ? 7000 : 10000; }

    /** HTTP read timeout: a silent segment should not hang 30 s. */
    static int readTimeoutMs(boolean live) { return live ? 12000 : 20000; }

    /**
     * How long an attempt may take to become ready before the ladder
     * tries the next form/engine. Was a flat 25 s: a dead form made
     * the user watch "Loading…" for 25 s before anything else was
     * even tried. Live first attempt gets the most patience (cold
     * DNS/TLS), later attempts less (connection already warm).
     */
    static long startTimeoutMs(boolean live, int attempt) {
        if (live) return attempt <= 1 ? 12000 : 9000;
        return attempt <= 1 ? 20000 : 15000;
    }

    /** Media3 load-error retries before surfacing to the ladder. */
    static int loadRetryCount(boolean live) { return live ? 2 : 3; }

    /** Preview debounce: warm the focused channel sooner. */
    static final int PREVIEW_DELAY_MS = 300;
}
