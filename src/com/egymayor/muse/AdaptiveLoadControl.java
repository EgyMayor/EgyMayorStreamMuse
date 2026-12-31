package com.egymayor.muse;

/**
 * Mutable ExoPlayer2 load control for automatic
 * buffering: thresholds update in place (Buffer pick,
 * cushion grow/shrink) with no player rebuild, no
 * reconnect, no scene jump. Decisions are pure
 * (StartLogic); this adapts Exo2 microseconds to them.
 * Back buffer 0 live, small VOD.
 */
final class AdaptiveLoadControl implements
        com.google.android.exoplayer2.LoadControl {
    private final com.google.android.exoplayer2.upstream
            .DefaultAllocator allocator =
            new com.google.android.exoplayer2.upstream
                    .DefaultAllocator(true, 64 * 1024);
    private final long backBufferUs;
    private volatile int cushionMs;
    private volatile int startupMs;
    private volatile int rebufferMs;
    private volatile int byteCap;
    private volatile boolean seekResume;

    AdaptiveLoadControl(int[] durationsMs, int byteCap,
            boolean live) {
        this.backBufferUs = live ? 0 : 5_000_000L;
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

    synchronized void update(int[] durationsMs, int byteCap) {
        if (!validUpdate(durationsMs, byteCap)) return;
        this.cushionMs = Math.max(durationsMs[0], durationsMs[1]);
        this.startupMs = durationsMs[2];
        this.rebufferMs = durationsMs[3];
        this.byteCap = byteCap;
        allocator.setTargetBufferSize(byteCap);
    }

    int cushionMs() { return cushionMs; }
    int byteCap() { return byteCap; }
    int heldBytes() {
        return allocator.getTotalBytesAllocated();
    }
    int startupMs() { return startupMs; }
    int rebufferMs() { return rebufferMs; }
    void setSeekResume(boolean seekResume) {
        this.seekResume = seekResume;
    }

    @Override public void onPrepared() { }
    @Override public void onTracksSelected(
            com.google.android.exoplayer2.Timeline timeline,
            com.google.android.exoplayer2.source
                    .MediaPeriodId mediaPeriodId,
            com.google.android.exoplayer2.Renderer[] renderers,
            com.google.android.exoplayer2.source
                    .TrackGroupArray trackGroups,
            com.google.android.exoplayer2.trackselection
                    .ExoTrackSelection[] trackSelections) { }
    @Override public void onStopped() { allocator.reset(); }
    @Override public void onReleased() { allocator.reset(); }
    @Override public com.google.android.exoplayer2.upstream
            .Allocator getAllocator() {
        return allocator;
    }
    @Override public long getBackBufferDurationUs() {
        return backBufferUs;
    }
    @Override public boolean retainBackBufferFromKeyframe() {
        return false;
    }
    @Override public boolean shouldContinueLoading(
            long playbackPositionUs, long bufferedDurationUs,
            float playbackSpeed) {
        return StartLogic.shouldContinueLoadingMs(
                bufferedDurationUs / 1000, cushionMs,
                allocator.getTotalBytesAllocated(), byteCap,
                false, startupMs, rebufferMs);
    }
    @Override public boolean shouldStartPlayback(
            com.google.android.exoplayer2.Timeline timeline,
            com.google.android.exoplayer2.source
                    .MediaPeriodId mediaPeriodId,
            long bufferedDurationUs, float playbackSpeed,
            boolean rebuffering, long targetLiveOffsetUs) {
        long bufferedMs = bufferedDurationUs / 1000;
        if (StartLogic.shouldStartPlaybackMs(bufferedMs,
                rebuffering, seekResume, startupMs,
                rebufferMs))
            return true;
        long targetMs = targetLiveOffsetUs / 1000;
        return targetMs > 0 && bufferedMs >= targetMs;
    }
}
