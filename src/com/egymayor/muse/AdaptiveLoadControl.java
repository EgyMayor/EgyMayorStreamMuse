package com.egymayor.muse;

import androidx.media3.exoplayer.LoadControl;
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
 */
final class AdaptiveLoadControl implements LoadControl {
    private final DefaultAllocator allocator =
            new DefaultAllocator(true, 64 * 1024);
    private final long backBufferUs;

    private volatile int cushionMs;
    private volatile int startupMs;
    private volatile int rebufferMs;
    private volatile int byteCap;

    AdaptiveLoadControl(int[] durationsMs, int byteCap, boolean live) {
        this.backBufferUs = live ? 0 : 5_000_000L;
        update(durationsMs, byteCap);
    }

    /** Apply new thresholds immediately (thread-safe, no rebuild). */
    synchronized void update(int[] durationsMs, int byteCap) {
        // durationsMs = {min, max, startup, rebuffer}; min==max cushion
        // for live, max>min for VOD (cushion = max there).
        this.cushionMs = Math.max(durationsMs[0], durationsMs[1]);
        this.startupMs = durationsMs[2];
        this.rebufferMs = durationsMs[3];
        this.byteCap = byteCap;
        allocator.setTargetBufferSize(byteCap);
    }

    int cushionMs() { return cushionMs; }
    int startupMs() { return startupMs; }
    int rebufferMs() { return rebufferMs; }

    @Override public Allocator getAllocator() { return allocator; }

    @Override public long getBackBufferDurationUs() { return backBufferUs; }

    @Override public boolean retainBackBufferFromKeyframe() { return false; }

    @Override public boolean shouldContinueLoading(Parameters p) {
        return StartLogic.shouldContinueLoadingMs(
                p.bufferedDurationUs / 1000, cushionMs,
                allocator.getTotalBytesAllocated(), byteCap,
                p.rebuffering, startupMs, rebufferMs);
    }

    @Override public boolean shouldStartPlayback(Parameters p) {
        long bufferedMs = p.bufferedDurationUs / 1000;
        if (StartLogic.shouldStartPlaybackMs(bufferedMs, p.rebuffering,
                startupMs, rebufferMs))
            return true;
        // Live: if we already hold everything up to the target live
        // offset, waiting for more only adds latency.
        long targetMs = p.targetLiveOffsetUs / 1000;
        return targetMs > 0 && bufferedMs >= targetMs;
    }

    @Override public void onStopped() { allocator.reset(); }
    @Override public void onReleased() { allocator.reset(); }
}
