package com.egymayor.muse;

/**
 * Volume normalize (Ahmed 2026-12-18: some media much louder
 * than others, some low): one Android DynamicsProcessing
 * compressor + limiter on the playing audio session.
 *
 * Why session effect, not a Media3 AudioProcessor: Live
 * defaults to Built-in, which has no PCM tap, and a processor
 * is bypassed by passthrough/tunneling anyway. A session
 * effect is the ONE path both engines share (preview,
 * fullscreen, Live/Movies/Series/Quran), same as the existing
 * LoudnessEnhancer Boost. It evens level across items
 * (compress above threshold + makeup gain lifts quiet items,
 * limiter stops loud peaks); it cannot separate dialogue
 * from music inside one item.
 *
 * Opt-in, default OFF (setting "normalize"): vendor audio
 * effects are exactly the class that broke playback before
 * (tunneling/passthrough), so the known-good baseline stays
 * untouched until Ahmed turns it on. Off releases the effect
 * outright, no residue. API 28+ only (DynamicsProcessing);
 * Android 5-8 simply has no normalize, playback unchanged.
 * Encoded passthrough to TV/AVR may bypass the effect on
 * some boxes: normalize then does nothing there, never
 * breaks sound. Any failure creating/configuring the effect
 * is swallowed and reported as not applied.
 *
 * Singleton keyed by session: preview -> fullscreen -> Back
 * is one player/one session, so the effect carries with it
 * and is never stacked twice on the same session. A new
 * session (engine switch, new player) releases the old
 * effect first.
 */
final class Normalize {
    private Normalize() { }

    private static int session = -1;
    private static Object effect; // DynamicsProcessing (API 28+)

    // Pure session-machine decision (host-tested in
    // tests/AuditTest.java; apply() below is its only
    // effectful shell). Passthrough/tunneling deliberately
    // do not enter the decision: encoded passthrough may
    // bypass the effect on some boxes, it must never block
    // creating it for the sessions that do pass through
    // the mixer, and a creation failure is swallowed.
    static final int DECIDE_RELEASE = 0;  // setting off / no support
    static final int DECIDE_IGNORE = 1;   // on, but no session yet
    static final int DECIDE_REENABLE = 2; // same session, keep effect
    static final int DECIDE_CREATE = 3;   // new session, replace

    static int decide(boolean on, int sessionId, int sdkInt,
            boolean hasEffect, int effectSession) {
        if (!on) return DECIDE_RELEASE;
        // On with an unknown session (Media3 reports 0
        // before a session exists, a stale callback can
        // carry -1) is NOT off: the old code released the
        // live effect on the real session here, so one
        // bogus callback silently killed normalize until
        // the next READY re-applied it. Keep state, apply
        // nothing; the next real session decides again.
        if (sessionId <= 0) return DECIDE_IGNORE;
        // Android 9+ only. Release too (defensive: no
        // effect can exist below 28 in one process, but
        // the machine must never report a live effect
        // where DynamicsProcessing cannot load).
        if (!StartLogic.normalizeSupported(sdkInt))
            return DECIDE_RELEASE;
        if (hasEffect && effectSession == sessionId)
            return DECIDE_REENABLE;
        return DECIDE_CREATE;
    }

    /** Apply (or remove) normalize on this audio session.
     *  Returns true when the effect is live on the session.
     *  Default is the callers' settingBool("normalize",
     *  false) everywhere (pinned by tests/manifest_test.py);
     *  this class only ever sees the resolved boolean. */
    static synchronized boolean apply(int sessionId, boolean on) {
        int decision = decide(on, sessionId,
                android.os.Build.VERSION.SDK_INT,
                effect != null, session);
        if (decision == DECIDE_RELEASE) {
            releaseLocked();
            return false;
        }
        if (decision == DECIDE_IGNORE) return false;
        if (decision == DECIDE_REENABLE) {
            try {
                Api28.setEnabled(effect, true);
                if (Api28.enabled(effect)) return true;
                // Vendor/system disabled it under us and
                // re-enabling did not stick: drop it and
                // recreate once below instead of keeping a
                // dead effect that activeOn() called live.
            } catch (Throwable t) {
                // Fall through to one recreate attempt.
            }
            releaseLocked();
        } else {
            releaseLocked(); // DECIDE_CREATE: old session first
        }
        try {
            Object dp = Api28.create(sessionId);
            if (dp == null) return false;
            effect = dp;
            session = sessionId;
            return true;
        } catch (Throwable t) {
            // Vendor effect stack rejected it: no normalize,
            // playback itself is untouched.
            releaseLocked();
            return false;
        }
    }

    static synchronized boolean activeOn(int sessionId) {
        if (effect == null || session != sessionId
                || sessionId <= 0) return false;
        // effect != null implies it was created on API 28+,
        // so touching Api28 here cannot load it below 9.
        // Enabled state is part of "active": a vendor-
        // disabled effect must read "On (not applied)" in
        // Info, not "On".
        try { return Api28.enabled(effect); }
        catch (Throwable t) { return false; }
    }

    private static void releaseLocked() {
        if (effect != null) {
            try { Api28.release(effect); }
            catch (Throwable ignored) { }
        }
        effect = null;
        session = -1;
    }

    /** API-28 classes live here so they are only ever
     *  resolved on Android 9+ (same pattern as Store.key23);
     *  minSdk 21 must never load DynamicsProcessing. */
    private static final class Api28 {
        static Object create(int sessionId) {
            // Null config: engine takes the session's real
            // channel count (mono Quran, stereo, 5.1) instead
            // of a guessed 2; we then set our compressor on
            // every MBC band + the limiter, all channels.
            android.media.audiofx.DynamicsProcessing dp =
                    new android.media.audiofx.DynamicsProcessing(
                            0, sessionId, null);
            try {
                dp.setInputGainAllChannelsTo(0f);
                android.media.audiofx.DynamicsProcessing.Mbc mbc =
                        dp.getMbcByChannelIndex(0);
                mbc.setEnabled(true);
                dp.setMbcAllChannelsTo(mbc);
                int bands = dp.getConfig().getMbcBandCount();
                for (int band = 0; band < bands; band++) {
                    android.media.audiofx.DynamicsProcessing
                            .MbcBand b = dp
                            .getMbcBandByChannelIndex(0, band);
                    b.setEnabled(true);
                    b.setAttackTime(StartLogic.NORM_ATTACK_MS);
                    b.setReleaseTime(StartLogic.NORM_RELEASE_MS);
                    b.setRatio(StartLogic.NORM_RATIO);
                    b.setThreshold(StartLogic.NORM_THRESHOLD_DB);
                    b.setKneeWidth(StartLogic.NORM_KNEE_DB);
                    b.setNoiseGateThreshold(-90f);
                    b.setExpanderRatio(1f);
                    b.setPreGain(0f);
                    b.setPostGain(StartLogic.NORM_MAKEUP_DB);
                    dp.setMbcBandAllChannelsTo(band, b);
                }
                android.media.audiofx.DynamicsProcessing.Limiter
                        lim = dp.getLimiterByChannelIndex(0);
                lim.setEnabled(true);
                lim.setAttackTime(1f);
                lim.setReleaseTime(100f);
                lim.setRatio(20f);
                lim.setThreshold(StartLogic.NORM_LIMIT_DB);
                lim.setPostGain(0f);
                dp.setLimiterAllChannelsTo(lim);
                dp.setEnabled(true);
                if (!dp.getEnabled()) {
                    dp.release();
                    return null;
                }
                return dp;
            } catch (Throwable t) {
                try { dp.release(); } catch (Throwable ignored) { }
                throw t;
            }
        }

        static void setEnabled(Object dp, boolean on) {
            ((android.media.audiofx.DynamicsProcessing) dp)
                    .setEnabled(on);
        }

        static boolean enabled(Object dp) {
            return ((android.media.audiofx.DynamicsProcessing) dp)
                    .getEnabled();
        }

        static void release(Object dp) {
            android.media.audiofx.DynamicsProcessing d =
                    (android.media.audiofx.DynamicsProcessing) dp;
            try { d.setEnabled(false); } catch (Throwable ignored) { }
            d.release();
        }
    }
}
