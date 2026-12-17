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

    /** Apply (or remove) normalize on this audio session.
     *  Returns true when the effect is live on the session. */
    static synchronized boolean apply(int sessionId, boolean on) {
        if (!on || sessionId <= 0) {
            releaseLocked();
            return false;
        }
        if (!StartLogic.normalizeSupported(
                android.os.Build.VERSION.SDK_INT))
            return false;
        if (effect != null && session == sessionId) {
            try {
                Api28.setEnabled(effect, true);
                return Api28.enabled(effect);
            } catch (Throwable t) {
                releaseLocked();
                return false;
            }
        }
        releaseLocked();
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
        return effect != null && session == sessionId
                && sessionId > 0;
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
