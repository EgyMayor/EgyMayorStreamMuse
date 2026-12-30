package com.egymayor.muse;

import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

/**
 * Mutable Media3 load control for fully automatic buffering.
 *
 * DefaultLoadControl thresholds are final, so changing the cushion
 * used to mean rebuilding the player (a visible restart, and exactly
 * when the stream was already struggling). This control's thresholds
 * can be updated in place, live, from the watchdog/rebuffer logic:
 * grow the cushion behind the picture on stalls, shrink it after
 * long clean playback — no rebuild, no re-zap, no manual setting.
 *
 * Decisions themselves are pure (StartLogic) and unit-tested; this
 * class only adapts Media3's Parameters (microseconds) to them.
 * Back buffer is 0 for live (nothing to seek back into) and small
 * for VOD, set at construction.
 *
 * Media3 1.11.2 (Android 8+; old Android uses Built-in).
 * Media3 1.8 trap (root of "player internal error — trying the
 * plain player" on every full/preview Media3 start since the
 * 1.4.1 -> 1.8.1 upgrade, at any speed): LoadControl's new
 * overloads do NOT default to no-op. onPrepared(PlayerId)
 * delegates to onPrepared(), whose default throws
 * IllegalStateException("onPrepared not implemented"), and
 * onTracksSelected(Parameters, ...) throws directly. ExoPlayer
 * 1.8 calls both on the playback thread, so every player built
 * with this control died as FAILED_RUNTIME_CHECK before/at
 * track selection, while the plain player (DefaultLoadControl,
 * which implements them) played. Speed/tunneling/R8 were never
 * the cause. Every overload is therefore implemented explicitly
 * below; do not delete the "unused" ones.
 */
final class AdaptiveLoadControl implements LoadControl {
    private final DefaultAllocator allocator =
            new DefaultAllocator(true, 64 * 1024);
    private final long backBufferUs;

    private volatile int cushionMs;
    private volatile int startupMs;
    private volatile int rebufferMs;
    private volatile int byteCap;
    // User seek in flight: resume at the startup threshold
    // (StartLogic.shouldStartPlaybackMs seekResume), cleared
    // by the player on READY / seek complete / new attempt.
    private volatile boolean seekResume;

    AdaptiveLoadControl(int[] durationsMs, int byteCap, boolean live) {
        this.backBufferUs = live ? 0 : 5_000_000L;
        // Last-known-good seed, so an invalid first update
        // (null/short/negative: audit fault, update() used to
        // crash on durationsMs[2] AFTER already mutating the
        // cushion, and negative thresholds passed straight
        // through) falls back to the Auto ceiling instead of
        // crashing player build or never starting. Every real
        // caller passes StartLogic.adaptiveDurationsMs /
        // previewBufferDurationsMs + targetBufferBytesFor,
        // which always validate, so behaviour is unchanged.
        int[] seed = StartLogic.adaptiveDurationsMs(
                StartLogic.CUSHION_MAX_MS, live, false, false);
        this.cushionMs = Math.max(seed[0], seed[1]);
        this.startupMs = seed[2];
        this.rebufferMs = seed[3];
        this.byteCap = StartLogic.targetBufferBytesFor(
                StartLogic.CUSHION_MAX_MS, 0, live);
        allocator.setTargetBufferSize(this.byteCap);
        update(durationsMs, byteCap);
    }

    /** Pure validation (host-tested in tests/AuditTest.java):
     *  durationsMs = {min, max, startup, rebuffer}. Valid iff
     *  all four are present and positive, the cushion
     *  (max of min/max) is within the documented manual
     *  ceiling (100s exact pick still passes; Auto 30s and
     *  Auto-VOD 60s bank pass), startup/rebuffer do not
     *  exceed the cushion (a resume threshold above the
     *  cushion can never be reached: playback would wait
     *  forever), and the byte cap is positive. Extra array
     *  elements are ignored, as before. No clamping: a
     *  valid update is applied byte-for-byte as before,
     *  resume thresholds included. */
    static boolean validUpdate(int[] durationsMs, int byteCap) {
        if (durationsMs == null || durationsMs.length < 4
                || byteCap <= 0) return false;
        int cushion = Math.max(durationsMs[0], durationsMs[1]);
        return durationsMs[0] > 0 && durationsMs[1] > 0
                && cushion <= StartLogic.MANUAL_BUFFER_MAX_MS
                && durationsMs[2] > 0
                && durationsMs[2] <= cushion
                && durationsMs[3] > 0
                && durationsMs[3] <= cushion;
    }

    /** Apply new thresholds immediately (thread-safe, no rebuild).
     *  An invalid update is rejected whole: the previous
     *  thresholds and byte cap stay in force, nothing is
     *  half-mutated. */
    synchronized void update(int[] durationsMs, int byteCap) {
        if (!validUpdate(durationsMs, byteCap)) return;
        // min==max cushion for live, max>min for VOD
        // (cushion = max there).
        this.cushionMs = Math.max(durationsMs[0], durationsMs[1]);
        this.startupMs = durationsMs[2];
        this.rebufferMs = durationsMs[3];
        this.byteCap = byteCap;
        allocator.setTargetBufferSize(byteCap);
    }

    int cushionMs() { return cushionMs; }
    int byteCap() { return byteCap; }
    /** Bytes currently held in the allocator (Info held MB). */
    int heldBytes() { return allocator.getTotalBytesAllocated(); }
    int startupMs() { return startupMs; }
    int rebufferMs() { return rebufferMs; }

    void setSeekResume(boolean seekResume) {
        this.seekResume = seekResume;
    }

    // 1.8.1 form; 1.11.1 uses getAllocator(PlayerId) below.
    public Allocator getAllocator() { return allocator; }

    // Media3 1.11.1: allocator is per PlayerId. No @Override
    // so the same source still compiles against 1.8.1.
    public Allocator getAllocator(PlayerId playerId) {
        return allocator;
    }

    // ---- lifecycle: every 1.8 overload, explicitly (see above) --
    @Override public void onPrepared(PlayerId playerId) { }
    @Override public void onPrepared() { }

    @Override public void onTracksSelected(Parameters parameters,
            TrackGroupArray trackGroups,
            ExoTrackSelection[] trackSelections) { }

    @Override public void onTracksSelected(PlayerId playerId,
            Timeline timeline, MediaSource.MediaPeriodId mediaPeriodId,
            Renderer[] renderers, TrackGroupArray trackGroups,
            ExoTrackSelection[] trackSelections) { }

    @Override public void onTracksSelected(Timeline timeline,
            MediaSource.MediaPeriodId mediaPeriodId,
            Renderer[] renderers, TrackGroupArray trackGroups,
            ExoTrackSelection[] trackSelections) { }

    @Override public void onTracksSelected(Renderer[] renderers,
            TrackGroupArray trackGroups,
            ExoTrackSelection[] trackSelections) { }

    @Override public long getBackBufferDurationUs(PlayerId playerId) {
        return backBufferUs;
    }

    @Override public long getBackBufferDurationUs() { return backBufferUs; }

    @Override public boolean retainBackBufferFromKeyframe(
            PlayerId playerId) {
        return false;
    }

    @Override public boolean retainBackBufferFromKeyframe() { return false; }

    @Override public boolean shouldContinueLoading(Parameters p) {
        if (p == null) return false;
        return StartLogic.shouldContinueLoadingMs(
                p.bufferedDurationUs / 1000, cushionMs,
                allocator.getTotalBytesAllocated(), byteCap,
                p.rebuffering, startupMs, rebufferMs);
    }

    @Override public boolean shouldStartPlayback(Parameters p) {
        if (p == null) return false;
        long bufferedMs = p.bufferedDurationUs / 1000;
        if (StartLogic.shouldStartPlaybackMs(bufferedMs, p.rebuffering,
                seekResume, startupMs, rebufferMs))
            return true;
        // Live: if we already hold everything up to the target live
        // offset, waiting for more only adds latency.
        long targetMs = p.targetLiveOffsetUs / 1000;
        return targetMs > 0 && bufferedMs >= targetMs;
    }

    @Override public boolean shouldContinueLoading(
            long playbackPositionUs, long bufferedDurationUs,
            float playbackSpeed) {
        return StartLogic.shouldContinueLoadingMs(
                bufferedDurationUs / 1000, cushionMs,
                allocator.getTotalBytesAllocated(), byteCap,
                false, startupMs, rebufferMs);
    }

    // Removed from LoadControl in Media3 1.11.1; kept
    // (no @Override) for 1.8.1 source compatibility.
    public boolean shouldContinuePreloading(Timeline timeline,
            MediaSource.MediaPeriodId mediaPeriodId,
            long bufferedDurationUs) {
        return false; // preloading never enabled
    }

    @Override public boolean shouldStartPlayback(Timeline timeline,
            MediaSource.MediaPeriodId mediaPeriodId,
            long bufferedDurationUs, float playbackSpeed,
            boolean rebuffering, long targetLiveOffsetUs) {
        long bufferedMs = bufferedDurationUs / 1000;
        if (StartLogic.shouldStartPlaybackMs(bufferedMs, rebuffering,
                seekResume, startupMs, rebufferMs))
            return true;
        long targetMs = targetLiveOffsetUs / 1000;
        return targetMs > 0 && bufferedMs >= targetMs;
    }

    @Override public boolean shouldStartPlayback(long bufferedDurationUs,
            float playbackSpeed, boolean rebuffering,
            long targetLiveOffsetUs) {
        return shouldStartPlayback(null, null, bufferedDurationUs,
                playbackSpeed, rebuffering, targetLiveOffsetUs);
    }

    @Override public void onStopped(PlayerId playerId) {
        allocator.reset();
    }

    @Override public void onStopped() { allocator.reset(); }

    @Override public void onReleased(PlayerId playerId) {
        allocator.reset();
    }

    @Override public void onReleased() { allocator.reset(); }
}
