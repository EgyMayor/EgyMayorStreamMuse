package com.egymayor.muse;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** EgyMayor Player engine (Ahmed 2027-01-02): own
 *  pure-Java player like Exo inside, NO separate GUI.
 *  PlayerActivity is the only GUI (existing bars);
 *  this engine renders to its SurfaceView and reports
 *  state/position/cues through Listener. TS/HLS/DASH:
 *  own MPEG-TS demuxer over the one-connection proxy.
 *  VOD MKV/MP4/MOV/WebM/MP3/AAC: MediaExtractor direct.
 *  HW/SW explicit codec, actual name reported. Audio:
 *  platform decode to PCM + AudioTrack (external),
 *  normalize in PCM, speed via clock + track rate.
 *  Codec limit honest: no box decoder = no decode. */
public class EgyMayorEngine {
    public interface Listener {
        void onEgyState();
    }
    private volatile Listener listener;
    private volatile boolean muted;
    private byte[] downmixBuf; // reused, no per-chunk GC
    private int gainCacheKey = -1, gainCache256 = 256;
    private volatile int consecLateDrops;
    private volatile MediaCodec videoCodec;
    private final Handler ui = new Handler(Looper.getMainLooper());
    // v240 surface swap serialized in video loop:
    // UI setSurface only records surface+gen, codec
    // ops (setOutputSurface/dequeue/release) all on
    // video thread. UI-thread swap raced OMX HEVC
    // dequeue/release = IllegalState, loop died,
    // queue165 black (Ahmed v238 preview ok /
    // fullscreen black).
    private volatile Surface surface;
    private volatile int surfaceGen;
    private volatile int surfaceSwaps, surfaceRecovers;
    private volatile String surfaceState = "-";
    private int displayHeightPx = 720;
    private boolean quran;
    private int cushionMs = 30000;
    private String url = "", ua = "", referer = "", title = "";
    private boolean live, normalize;
    private volatile boolean running, paused, stopped = true;
    private volatile int gen;
    private volatile float speed = 1f;
    private volatile boolean wantSw;
    private volatile long startPosMs, durationMs;
    private volatile long clockBaseUs, clockWallMs;
    // Drift slew factor (v234): continuous clock
    // rate correction, never a position step.
    private volatile double clockSlew = 1.0;
    private volatile int clockSlewPpm;
    private volatile long trackWrittenFrames;
    private volatile boolean clockStarted;
    private volatile String state = "Loading", error = "";
    private volatile String vCodec = "-", aCodec = "-",
            vMime = "-", aMime = "-";
    private volatile int videoW, videoH, rendered, dropped;
    private volatile int queueV, queueA, inV, inA, fedV;
    private volatile int tracksV, tracksA;
    private volatile int pcmPeak;
    private volatile long pcmBytes;
    private volatile String source = "direct";
    private volatile boolean ownProxy, tsMode, mkvMode;
    private volatile String sessionUrl = "";
    private volatile long audioPtsUs;
    private volatile boolean buffering;
    // v238 live hold truth: count, current hold
    // start, last hold duration (Info + resume
    // bank/escape in loadControlTick).
    private volatile int holdCount;
    private volatile long bufferingSinceMs;
    private volatile long lastHoldMs = -1;
    private volatile long audioBasePtsUs =
            Long.MIN_VALUE;
    private volatile int chosenAudio = -1, chosenText = -2;
    private volatile String[] audioLabels = new String[0];
    private volatile String[] textLabels = new String[0];
    private volatile int[] audioIdx = new int[0];
    private volatile int[] textIdx = new int[0];
    private volatile boolean decoderFellBack;
    private volatile long fedSinceMs;
    private volatile String cueText = "";
    private volatile int boostDb;
    private volatile String audioLang = "ar",
            textLang = "ar";
    private volatile boolean manualAudio;
    private final java.util.HashSet<Integer>
            silentTried = new java.util.HashSet<>();
    private volatile boolean everRendered;
    private volatile int reconnects;
    private volatile long lastLiveRestartMs;
    private volatile long pcmDurUs;
    private volatile boolean forceFfmpegAudio;
    private volatile boolean forcePlatformAudio;
    private volatile int audioDecodeErrors;
    private volatile int latmErrors;
    private volatile boolean aLatm;
    private volatile int audioFed;
    private volatile long audioFedSinceMs;
    // Video decoder order (Ahmed 2027-01-02):
    // 0 HW, 1 platform SW, 2 FFmpeg SW fallback.
    private volatile int videoStage;
    // v239 decoder pin: HW rendered this item,
    // decoded count, explicit SW, stage fails,
    // HW reverts, last render wall, edge drops.
    private volatile boolean hwProven, explicitSw;
    private volatile int decodedV, stageFails;
    private volatile int hwReverts, edgeDrops;
    // v242 producer backpressure wait episodes.
    private volatile int bpWaits;
    private volatile long lastRenderWallMs;
    private volatile boolean ffmpegAudioActive;
    private volatile int vNoKeyDrops;
    // Smooth-play measurement (v226): measured fps
    // from video PTS progression (B-frame safe: only
    // max-PTS advance counts), render late/jitter and
    // audio drift, all shown in Info. AFR never ran
    // for EgyMayor (fps unknown, 25fps on 60Hz).
    private volatile float measuredFps;
    private volatile long fpsLastMaxPtsUs = -1;
    private volatile long fpsIntervalSumUs;
    private volatile int fpsIntervalCount;
    private volatile int lateFrames;
    private volatile long maxLateUs, lastDriftUs;
    private volatile long lastRenderPtsUs = -1;
    private volatile long jitterSumUs;
    private volatile int jitterCount;
    private volatile int dupFieldFrames;
    private volatile long lastSchedPtsUs = -1;
    private volatile long lastAudioHead = -1;
    private volatile int audioRecoveries;
    private volatile int syncCorrections;
    private volatile int trackBufferBytes;
    // A/V initial-offset truth (v231): drift reads
    // labels ~0 while AAC priming shifts content.
    private volatile int aProfile = -1;
    private volatile int primingTotalFrames = -1;
    private volatile long pcmFramesSeen;
    private volatile long firstPcmPtsUs = -1;
    private volatile int firstPcmFrames = -1;
    private volatile int firstPcmPeak = -1;
    private volatile long firstVideoPtsUs =
            Long.MIN_VALUE;
    private volatile long firstAudioPtsUs =
            Long.MIN_VALUE;
    private volatile long lastRebaseDeltaUs;
    private volatile int rebaseCount;
    // v236 seek/sync truth + MKV header cache.
    private volatile long lastDriftRealignMs;
    private volatile long seekStartWallMs;
    private volatile long lastSeekMs = -1;
    private volatile long lastSeekTargetMs;
    private volatile boolean seekProofPending;
    // v237 seek phase breakdown (Info truth):
    // join=restart->new session, open=avformat
    // open+seek, frame=seek done->first render.
    private volatile long seekJoinMs = -1;
    private volatile long seekOpenMs = -1;
    private volatile long seekFrameMs = -1;
    private volatile long seekSessionWallMs;
    private volatile long seekOpenDoneWallMs;
    private volatile long mkvFinalSize = -1;
    private volatile String mkvCacheKey = "";
    private volatile String mkvFinalUrl = "";
    private volatile long lastTrackLatUs = -1;
    public long pcmBytes() { return pcmBytes; }
    public boolean noVideo() {
        Session ss = session;
        return ss != null && ss.noVideo;
    }
    public float measuredFps() { return measuredFps; }
    private volatile long fpsFirstPtsUs = -1;
    private volatile int fpsSamples;
    private void noteVideoPts(long ptsUs) {
        // Sample-span fps (v227): max-progression
        // counted one interval per B-frame max jump,
        // fps read 14.5 on 25/50fps (Ahmed photo).
        // Count every sample over max-PTS span.
        if (fpsFirstPtsUs < 0) fpsFirstPtsUs = ptsUs;
        fpsSamples++;
        if (ptsUs > fpsLastMaxPtsUs)
            fpsLastMaxPtsUs = ptsUs;
        long span = fpsLastMaxPtsUs - fpsFirstPtsUs;
        if (fpsSamples >= 50 && span > 500000)
            measuredFps = 1000000f * (fpsSamples - 1)
                    / span;
    }
    private void noteRender(long ptsUs, long lateUs) {
        if (lateUs > 30000) {
            lateFrames++;
            if (lateUs > maxLateUs) maxLateUs = lateUs;
        }
        if (lastRenderPtsUs >= 0
                && measuredFps > 0) {
            long iv = ptsUs - lastRenderPtsUs;
            long want = (long) (1000000 / measuredFps);
            if (iv > 0 && iv < 200000) {
                jitterSumUs += Math.abs(iv - want);
                jitterCount++;
            }
        }
        if (ptsUs > lastRenderPtsUs)
            lastRenderPtsUs = ptsUs;
    }
    public void setLanguages(String a, String t) {
        if (a != null && !a.isEmpty()) audioLang = a;
        if (t != null) textLang = t;
    }
    private AudioTrack track;
    private final android.media.AudioTimestamp
            audioTs = new android.media.AudioTimestamp();
    private int trackRate, trackCh;
    private volatile int trackEncoding; // 0 = PCM
    private Thread[] threads = new Thread[0];
    private Thread[] lastThreads = new Thread[0];
    private volatile int restartToken;
    private static final class Sample {
        final byte[] data; final long ptsUs; final boolean key;
        final int flags;
        Sample(byte[] d, long p, boolean k) { this(d,p,k,0); }
        Sample(byte[] d, long p, boolean k, int f) {
            data = d; ptsUs = p; key = k; flags = f;
        }
    }
    static final class SampleQueue
            extends ArrayBlockingQueue<Sample> {
        volatile long bytes;
        SampleQueue(int cap) { super(cap); }
        @Override public boolean offer(Sample e,
                long t, TimeUnit u)
                throws InterruptedException {
            boolean ok = super.offer(e, t, u);
            if (ok) bytes += e.data.length;
            return ok;
        }
        @Override public Sample poll(long t,
                TimeUnit u)
                throws InterruptedException {
            Sample e = super.poll(t, u);
            if (e != null) bytes -= e.data.length;
            return e;
        }
        @Override public Sample poll() {
            Sample e = super.poll();
            if (e != null) bytes -= e.data.length;
            return e;
        }
    }
    private static final class Session {
        final int gen;
        // Audio queue holds ~30s of small frames:
        // cap 240 (5.8s MP2) filled, demux blocked
        // on audio, video starved, buffer/reconnect
        // loop (Ahmed). Video byte-capped in putSample.
        // v242 restore before-shamel v235 caps
        // (Ahmed: v235 fine): v236 halved V900/A1800
        // ->450/900 for seek/memory, queues filled
        // under cushion29s bank, drop/edge mass.
        final SampleQueue vq = new SampleQueue(900);
        final SampleQueue aq = new SampleQueue(1800);
        final SampleQueue tq = new SampleQueue(120);
        volatile long headPtsUs = Long.MIN_VALUE;
        volatile long tailPtsUs = Long.MIN_VALUE;
        volatile long consumedPtsUs = Long.MIN_VALUE;
        volatile long lastInMs = System.currentTimeMillis();
        volatile boolean gateOpen;
        // v236: stopSession closes reader/extractor/
        // connection so blocked demux threads exit
        // at once; interrupt never unblocks socket
        // reads, seek join waited up to 2.5s.
        volatile Runnable closeHook;
        void noteIn(long ptsUs) {
            lastInMs = System.currentTimeMillis();
            if (headPtsUs == Long.MIN_VALUE)
                headPtsUs = ptsUs;
            if (ptsUs > tailPtsUs) tailPtsUs = ptsUs;
        }
        void noteOut(long ptsUs) {
            if (ptsUs > consumedPtsUs)
                consumedPtsUs = ptsUs;
        }
        long bufferedUs() {
            // Real ahead: tail minus consumed (head
            // never advanced, buffered read 129s and
            // buffering resumed instantly/flapped).
            long from = Math.max(headPtsUs,
                    consumedPtsUs);
            return from == Long.MIN_VALUE
                    || tailPtsUs < from
                    ? 0 : tailPtsUs - from;
        }
        long aheadUs(long posUs) {
            return tailPtsUs == Long.MIN_VALUE ? 0
                    : Math.max(0, tailPtsUs - posUs);
        }
        volatile MediaFormat vFormat, aFormat;
        volatile boolean demuxReady, demuxDone;
        volatile boolean noVideo, noAudio;
        // aFormat can publish before noVideo is known
        // (extractor scan): gate decision must wait
        // for tracksKnown or audio-only deadlocks
        // waiting for a video gate that never opens
        // (Quran MP3 queue A1800, fed 0, v224 photo).
        volatile boolean tracksKnown;
        final StartLogic.LatmParser latm =
                new StartLogic.LatmParser();
        volatile boolean latmConfig;
        volatile long firstPtsUs = Long.MIN_VALUE;
        final String url;
        final boolean tsMode, ownProxy, mkvMode;
        final long startPosMs;
        volatile boolean wantSw;
        Session(int g, String u, boolean ts,
                boolean proxy, long pos, boolean sw,
                boolean mkv) {
            gen = g; url = u; tsMode = ts;
            ownProxy = proxy; startPosMs = pos;
            wantSw = sw; mkvMode = mkv;
        }
    }
    private volatile Session session;

    public EgyMayorEngine(Listener l) { listener = l; }

    private void notifyGui() {
        if (listener != null) listener.onEgyState();
    }

    /** Start (or restart on zap) this item in the
     *  existing PlayerActivity GUI. One connection:
     *  caller stops Built-in first; restart waits old
     *  engine threads out before opening the next. */
    public synchronized void start(String url, String ua,
            String referer, String title, boolean live,
            boolean quran, long posMs, float speed,
            boolean sw, boolean normalize, int cushionMs,
            int displayHeightPx, Surface surface) {
        this.url = url == null ? "" : url;
        this.ua = ua == null ? "" : ua;
        this.referer = referer == null ? "" : referer;
        this.title = title == null ? "" : title;
        this.live = live; this.quran = quran;
        this.speed = speed > 0 ? speed : 1f;
        this.wantSw = sw; this.normalize = normalize;
        explicitSw = sw;
        hwProven = false; stageFails = 0;
        hwReverts = 0; edgeDrops = 0; bpWaits = 0;
        videoStage = sw ? 1 : 0;
        this.cushionMs = cushionMs;
        this.displayHeightPx = Math.max(1, displayHeightPx);
        this.surface = surface;
        surfaceGen++; surfaceSwaps = 0;
        surfaceRecovers = 0; surfaceState = "-";
        stopped = false;
        decoderFellBack = false;
        forceFfmpegAudio = false;
        forcePlatformAudio = false;
        audioDecodeErrors = 0; latmErrors = 0;
        aLatm = false; audioFed = 0;
        manualAudio = false;
        silentTried.clear();
        everRendered = false;
        reconnects = 0;
        holdCount = 0; lastHoldMs = -1;
        bufferingSinceMs = 0;
        chosenAudio = -1; chosenText = -2;
        audioLabels = new String[0];
        textLabels = new String[0];
        restartAt(live ? 0 : Math.max(0, posMs));
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 500);
    }

    public synchronized void stop() {
        stopped = true;
        ui.removeCallbacks(tick);
        stopSession();
        state = "Stopped";
    }

    /** Same session, new surface (Ahmed: preview and
     *  fullscreen follow same player). Record only:
     *  video loop applies swap between codec ops
     *  (v240, UI-thread setOutputSurface raced OMX
     *  dequeue/release, IllegalState killed loop).
     *  FFmpeg loop reads surface per frame. No
     *  reconnect; codec recreate only if swap throws. */
    public void setSurface(Surface s) {
        // Same Surface object can go invalid->valid
        // (holder reuse): only dedupe when already
        // bound/swap-ok/recreated on it, else a start
        // on invalid surface never schedules.
        if (surface == s && s != null && s.isValid()
                && ("bound".equals(surfaceState)
                || "swap-ok".equals(surfaceState)
                || "recreated".equals(surfaceState)))
            return;
        if (surface == s && s == null) return;
        surface = s;
        surfaceGen++;
        surfaceSwaps++;
        surfaceState = s == null ? "detached" : "pending";
        if (!stopped && !running && s != null
                && s.isValid()) scheduleStart();
    }
    public void setListener(Listener l) { listener = l; }
    public void setMuted(boolean m) {
        muted = m;
        AudioTrack t = track;
        if (t != null) try { t.setVolume(m ? 0f : 1f); }
        catch (Throwable ignored) { }
    }
    public boolean isStopped() { return stopped; }
    public String sessionUrl() { return url; }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (stopped) return;
            loadControlTick();
            notifyGui();
            ui.postDelayed(this, 500);
        }
    };

    public boolean isPaused() { return paused; }
    public boolean isPlaying() {
        return running && !paused && clockStarted
                && !"Ended".equals(state)
                && !"Error".equals(state);
    }
    public String state() { return state; }
    public String error() { return error; }
    public long durationMs() { return durationMs; }
    public int videoW() { return videoW; }
    public int videoH() { return videoH; }
    public int rendered() { return rendered; }
    public int queueV() { return queueV; }
    public int fedV() { return fedV; }
    public boolean wantSw() { return wantSw; }
    public String cueText() { return cueText; }
    public String vCodec() { return vCodec; }
    public String aCodec() { return aCodec; }
    public String source() { return source; }
    public long bufferedMs() {
        Session ss = session;
        return ss == null ? 0 : ss.bufferedUs() / 1000;
    }
    public String[] audioLabels() { return audioLabels; }
    public String[] textLabels() { return textLabels; }
    public int chosenAudio() { return chosenAudio; }
    public int chosenText() { return chosenText; }
    public int[] audioIdx() { return audioIdx; }
    public int[] textIdx() { return textIdx; }
    public String aMime() { return aMime; }

    private String speedLabel() {
        return String.format(Locale.US, "Speed %.2fx", speed);
    }
    public void seekToMs(long ms) {
        if (!live) restartAt(Math.max(0, ms));
    }
    public void setSpeed(float s) {
        long p = posMs();
        speed = s;
        if (clockStarted && !paused) anchorClock(p * 1000);
        else clockBaseUs = p * 1000;
        applyTrackRate();
        notifyGui();
    }
    public void setSw(boolean sw) {
        if (wantSw == sw && running
                && videoStage == (sw ? 1 : 0)) return;
        explicitSw = sw;
        wantSw = sw;
        videoStage = sw ? 1 : 0;
        decoderFellBack = false;
        restartAt(posMs());
    }
    private void advanceVideoStage(String why) {
        if (videoStage >= 2) return;
        // v239: HW proven / decoded = transient,
        // retry same stage once before SW escape.
        if (!StartLogic.egyStageAdvance(videoStage,
                hwProven, decodedV, stageFails)) {
            stageFails++;
            error = "DECIDED signal=decoder-stage"
                    + " running=true hwProven="
                    + hwProven + " decoded=" + decodedV
                    + " retry same stage (" + why + ")";
            restartAt(posMs());
            return;
        }
        stageFails = 0;
        videoStage++;
        wantSw = videoStage >= 1;
        decoderFellBack = videoStage >= 2;
        error = "decoder fallback "
                + (videoStage == 1 ? "SW"
                        : "SW FFmpeg") + " (" + why + ")";
        restartAt(posMs());
    }
    public void setNormalize(boolean n) {
        normalize = n; notifyGui();
    }
    public boolean normalize() { return normalize; }
    public void setBoostDb(int db) {
        boostDb = Math.max(0, Math.min(10, db));
    }
    public void setCushionMs(int ms) {
        cushionMs = ms;
        restartAt(posMs());
    }
    public void retry() { restartAt(posMs()); }
    public void pickAudioTrack(int extractorIdx) {
        manualAudio = true;
        if (extractorIdx == chosenAudio) return;
        chosenAudio = extractorIdx;
        restartAt(posMs());
    }
    public void pickTextTrack(int extractorIdx) {
        if (extractorIdx == chosenText) return;
        chosenText = extractorIdx;
        cueText = "";
        restartAt(posMs());
    }
    private static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        return (s / 3600 > 0 ? (s / 3600) + ":" : "")
                + String.format(Locale.US, "%02d:%02d",
                        (s / 60) % 60, s % 60);
    }
    private long wallPosMs() {
        if (!clockStarted) return startPosMs;
        long us = clockBaseUs;
        if (!paused && !buffering)
            // Monotonic clock (v243 smooth): wall
            // currentTimeMillis NTP/user jump moved
            // pos/scheduled release = judder/drift.
            us += (long) ((android.os.SystemClock
                    .elapsedRealtime()
                    - clockWallMs) * 1000 * speed
                    * clockSlew);
        // Preroll: clockWallMs in the future, pos
        // before base so video schedules ahead and
        // audio holds until due (v228 sync).
        return us / 1000;
    }
    public long posMs() {
        // Wall clock anchored at gate on earliest PTS.
        // Audio-master double-counted the PCM pre-roll:
        // pos jumped to audio PTS at write time, video
        // dropped/scheduled ahead of voice (sync).
        // Drift vs AudioTrack head is corrected slowly
        // in loadControlTick instead.
        return wallPosMs();
    }
    private long audioPosUs() {
        AudioTrack t = track;
        // Passthrough head position is not PCM frames;
        // never drift-correct the clock from it.
        if (t == null
                || audioBasePtsUs == Long.MIN_VALUE
                || trackRate <= 0
                || trackEncoding != 0) return -1;
        try {
            // True presented-frame clock (v230):
            // getPlaybackHeadPosition counts frames
            // handed to the mixer, output/HAL/TV
            // latency (~trackBuf 125ms photo) not
            // counted, drift under-read, voice late
            // vs picture. getTimestamp = frame
            // actually presented + nanoTime; extra-
            // polate to now at trackRate*speed.
            if (android.os.Build.VERSION.SDK_INT >= 19) {
                // Reused (v243): alloc every 500ms tick.
                android.media.AudioTimestamp ts =
                        audioTs;
                if (t.getTimestamp(ts)
                        && ts.nanoTime > 0) {
                    // Output latency truth: frames
                    // handed to mixer (head) minus
                    // frames presented (timestamp).
                    try {
                        lastTrackLatUs = Math.max(0,
                                t.getPlaybackHeadPosition()
                                        - ts.framePosition)
                                * 1000000L / trackRate;
                    } catch (Throwable ignored) { }
                    long elapsedNs = System.nanoTime()
                            - ts.nanoTime;
                    // v235: 2s stale timestamp invented
                    // presented frames during starvation,
                    // masking drift. 250ms max, clamp to
                    // frames actually written.
                    if (elapsedNs >= 0
                            && elapsedNs < 250000000L) {
                        double frames = ts.framePosition
                                + elapsedNs / 1e9
                                        * trackRate * speed;
                        if (trackWrittenFrames > 0
                                && frames
                                        > trackWrittenFrames)
                            frames = trackWrittenFrames;
                        return audioBasePtsUs
                                + (long) (frames * 1000000.0
                                        / trackRate);
                    }
                }
            }
            return audioBasePtsUs
                    + t.getPlaybackHeadPosition()
                    * 1000000L / trackRate;
        } catch (Throwable ignored) { return -1; }
    }
    private void loadControlTick() {
        Session ss = session;
        if (ss == null || paused
                || "Ended".equals(state)
                || "Error".equals(state)) return;
        long now = System.currentTimeMillis();
        // Live demux ended (proxy/upstream EOF) after
        // picture: reconnect at live edge, worked-
        // before rule, never sit Buffering forever.
        if (live && (everRendered || pcmBytes > 0)
                && ss.demuxDone
                && ss.vq.isEmpty() && ss.aq.isEmpty()
                && now - lastLiveRestartMs > 2000) {
            lastLiveRestartMs = now;
            reconnects++;
            error = "reconnect " + reconnects;
            restartAt(0);
            return;
        }
        if (!clockStarted) return;
        // Drift correction toward audio head
        // (sample-clock vs wall): beyond 20ms, 3/4
        // error, cap 80ms/tick, head moving only
        // (v230: -87ms corr3 still audible).
        // Old 150ms threshold left Ahmed MKV drift
        // -138ms (voice late) uncorrected forever.
        long aheadUs0 = ss.aheadUs(posMs() * 1000);
        if (!buffering) {
            long aUs = audioPosUs();
            long wUs = wallPosMs() * 1000;
            long diff = aUs - wUs;
            if (aUs >= 0
                    && Math.abs(diff) >= 3000000) {
                // Absurd drift (8.5s photo): audio
                // base/head from another session or
                // PTS offset, signal invalid. Rebase
                // base to wall, never show/correct
                // from a stale head.
                AudioTrack at0 = track;
                if (at0 != null && trackRate > 0) try {
                    audioBasePtsUs = wUs
                            - at0.getPlaybackHeadPosition()
                                    * 1000000L / trackRate;
                } catch (Throwable ignored) { }
                diff = 0;
            }
            if (aUs >= 0) lastDriftUs = diff;
            // Dead/stuck audio head must never drag
            // the clock: v224 audio IllegalArgument,
            // head frozen, half-error correction every
            // tick pulled clock back, video scheduled
            // far future then late-dropped 340.
            // Correct only while head advances, cap
            // 50ms per tick.
            AudioTrack at = track;
            long head = -1;
            if (at != null) try {
                head = at.getPlaybackHeadPosition();
            } catch (Throwable ignored) { }
            boolean headMoving = head > lastAudioHead
                    && lastAudioHead >= 0;
            if (head >= 0) lastAudioHead = head;
            // v236 audio-master realign: drift
            // -1750ms slew-5000ppm would take
            // ~350s to close. One bounded jump
            // to presented voice, banked only.
            long realign = aUs >= 0
                    && (rendered > 0 || ss.noVideo)
                    ? StartLogic.driftRealignUs(diff,
                            headMoving, aheadUs0,
                            now - lastDriftRealignMs,
                            live, ss.vq.size())
                    : 0;
            if (realign != 0) {
                anchorClock(wUs + realign);
                lastRebaseDeltaUs = realign;
                rebaseCount++;
                syncCorrections++;
                lastDriftRealignMs = now;
                error = "DECIDED signal="
                        + "drift-realign running=true"
                        + " diff=" + (diff / 1000)
                        + "ms ahead="
                        + (aheadUs0 / 1000) + "ms";
            }
            int slewPpm = aUs >= 0 && realign == 0
                    ? StartLogic.syncDriftSlewPpm(
                            diff, headMoving) : 0;
            if (slewPpm != 0) syncCorrections++;
            if (slewPpm != clockSlewPpm) {
                // Re-anchor at current position first:
                // changing rate over elapsed time would
                // jump pos retroactively (v234 step
                // judder, corr83 steps up to 80ms).
                clockBaseUs = posMs() * 1000;
                clockWallMs = android.os.SystemClock
                        .elapsedRealtime();
                clockSlewPpm = slewPpm;
                clockSlew = 1.0 + slewPpm / 1000000.0;
            }
        }
        long aheadUs = ss.aheadUs(posMs() * 1000);
        if (!buffering) {
            if ((!ss.demuxDone && ss.vq.isEmpty()
                    && ss.aq.isEmpty()
                    && aheadUs < 200000
                    && now - ss.lastInMs > 2000
                    && rendered > 0)
                    || StartLogic.egyThinBankHold(live,
                            rendered, aheadUs,
                            ss.vq.size(), lastDriftUs,
                            ss.demuxDone)) {
                buffering = true;
                holdCount++;
                bufferingSinceMs = now;
                clockBaseUs = posMs() * 1000;
                state = "Buffering";
                if (track != null) try { track.pause(); }
                        catch (Throwable ignored) { }
                notifyGui();
            }
        } else if (live
                ? StartLogic.egyLiveResume(aheadUs,
                        StartLogic.egyLiveResumeBankMs(
                                cushionMs, holdCount),
                        bufferingSinceMs > 0
                                ? now - bufferingSinceMs
                                : 0,
                        ss.demuxDone)
                : ss.demuxDone || aheadUs > 1500000
                        || (now - ss.lastInMs < 500
                                && aheadUs > 700000)) {
            // Live resume on real bank (v238/v240):
            // fixed 1.5s drained to live edge cycle;
            // bank cap 4s + 8s escape froze MP2 8s
            // (holds2 lastHold8020). Bank cap 2.5s,
            // tiered escape 2.5s/0.7s, 4s/0.35s.
            // While held tail advances at delivery
            // rate, ahead banks. VOD shortcut kept.
            // Resume only on real ahead (tail-pos),
            // never stale buffered span: no flap.
            buffering = false;
            if (bufferingSinceMs > 0)
                lastHoldMs = now - bufferingSinceMs;
            bufferingSinceMs = 0;
            anchorClock(clockBaseUs);
            state = "Playing";
            if (track != null) try { track.play(); }
                    catch (Throwable ignored) { }
        }
        // Decoder no-output watchdog -> fallback once
        // (Exo enableDecoderFallback), never loop.
        // Signal rule (Instinct): a verdict must name
        // its signal and whether it was running. An
        // invalid/detached surface renders nothing by
        // design; that is not a decoder no-frame.
        boolean surfaceRunning = surface != null
                && surface.isValid();
        if (!surfaceRunning && rendered == 0)
            fedSinceMs = now; // signal off: no verdict
        // v239 heal wrong SW escape: HW proven,
        // SW queue full, render stalled.
        if (StartLogic.egyRevertHw(videoStage,
                hwProven, explicitSw, ss.vq.size(),
                lastRenderWallMs > 0
                        ? now - lastRenderWallMs
                        : (fedSinceMs > 0
                                ? now - fedSinceMs : 0),
                hwReverts)) {
            hwReverts++;
            videoStage = 0; wantSw = false;
            decoderFellBack = false; stageFails = 0;
            error = "DECIDED signal=decoder-stage"
                    + " running=true SW queue full"
                    + " stall, revert proven HW";
            restartAt(posMs());
            return;
        }
        if (videoStage < 2 && fedSinceMs > 0
                && !ss.noVideo
                && StartLogic.egyNoFrameEscape(fedV,
                        rendered, decodedV, queueV,
                        ss.bufferedUs() / 1000,
                        surfaceRunning,
                        now - fedSinceMs, hwProven)) {
            // HW no frame -> platform SW -> FFmpeg SW.
            advanceVideoStage("DECIDED signal="
                    + "video-render running=true"
                    + " surface=valid fedV=" + fedV
                    + " rendered=0");
        }
        // Subtitle cue due now
        Sample cue;
        while ((cue = ss.tq.peek()) != null
                && normPts(ss, cue.ptsUs) / 1000
                        <= posMs()) {
            ss.tq.poll();
            String txt = new String(cue.data,
                    java.nio.charset.StandardCharsets.UTF_8)
                    .replaceAll("<[^>]+>", "")
                    .replaceAll("\\{[^}]+\\}", "").trim();
            // ASS dialogue: last comma fields are text.
            if (txt.startsWith("Dialogue:"))
                txt = txt.substring(
                        txt.lastIndexOf(",,") + 2);
            cueText = txt;
            ui.post(this::notifyGui);
        }
    }
    private void anchorClock(long posUs) {
        clockBaseUs = posUs;
        clockWallMs = android.os.SystemClock
                .elapsedRealtime();
        clockSlew = 1.0;
        clockSlewPpm = 0;
        clockStarted = true;
    }
    /** Clock jump (pts-base / late resync, v232):
     *  anchorClock alone left audioBasePtsUs on
     *  the old timeline; drift then read -jump,
     *  absurd>=3s relabelled base to wall-head
     *  (diff forced 0, track-latency compensation
     *  discarded) or correction dragged clock
     *  back toward audio, undoing the resync.
     *  Shift audio base by the same delta: drift
     *  diff preserved, correction keeps aligning
     *  presented labels, Info rebase delta truth. */
    private void rebaseClock(long posUs) {
        // v235 root: audioBasePtsUs is a norm-PTS
        // label, clock pos is same timeline; v232
        // shifting base by delta preserved stale
        // drift forever (Ahmed drift-1993 slew
        // pinned rebase4): content sync restored
        // by resync, labels still -2s, slew drag.
        // Never shift base: drift recomputes truth
        // next tick, slew unpins. All rebase paths
        // (late resync/pts-base/feed, both video
        // engines, zap/seek restart resets base).
        long delta = posUs - posMs() * 1000;
        anchorClock(posUs);
        lastRebaseDeltaUs = delta;
        rebaseCount++;
    }
    /** Pts-base poison (v241): shift norm base,
     *  never clock. See StartLogic.ptsBaseShiftUs. */
    private long shiftPtsBase(Session s,
            long sampleNormUs) {
        long delta = StartLogic.ptsBaseShiftUs(
                sampleNormUs, posMs() * 1000);
        if (delta == 0) return 0;
        if (s.firstPtsUs != Long.MIN_VALUE)
            s.firstPtsUs += delta;
        s.headPtsUs = StartLogic.shiftedLabelUs(
                s.headPtsUs, delta);
        s.tailPtsUs = StartLogic.shiftedLabelUs(
                s.tailPtsUs, delta);
        s.consumedPtsUs = StartLogic.shiftedLabelUs(
                s.consumedPtsUs, delta);
        if (firstVideoPtsUs != Long.MIN_VALUE)
            firstVideoPtsUs = StartLogic
                    .shiftedLabelUs(firstVideoPtsUs,
                            delta);
        if (firstAudioPtsUs != Long.MIN_VALUE)
            firstAudioPtsUs = StartLogic
                    .shiftedLabelUs(firstAudioPtsUs,
                            delta);
        if (audioBasePtsUs != Long.MIN_VALUE)
            audioBasePtsUs = StartLogic
                    .shiftedLabelUs(audioBasePtsUs,
                            delta);
        audioPtsUs = StartLogic.shiftedLabelUs(
                audioPtsUs, delta);
        lastRebaseDeltaUs = delta;
        rebaseCount++;
        return delta;
    }
    /** First clock anchor with preroll (v228):
     *  decoder pipeline fills while audio holds,
     *  first picture and voice due together. */
    private void anchorClockStart(Session s,
            long posUs) {
        anchorClock(posUs);
        clockWallMs += StartLogic.syncPrerollMs(
                live, s != null && s.noVideo,
                s != null && s.startPosMs > 0);
    }
    /** Open the start gate: anchor BEFORE gateOpen
     *  (v228 race: gateOpen first let audio thread
     *  write PCM with no clock, hold skipped,
     *  voice audible before picture due). */
    private void openGate(Session s) {
        if (!clockStarted
                && s.headPtsUs != Long.MIN_VALUE)
            anchorClockStart(s, live ? s.headPtsUs
                    : Math.max(s.headPtsUs,
                            s.startPosMs * 1000));
        s.gateOpen = true;
    }
    public void togglePause() {
        if ("Ended".equals(state)) {
            decoderFellBack = false;
            restartAt(0); return;
        }
        if (!clockStarted) return;
        if (paused) {
            paused = false;
            anchorClock(clockBaseUs);
            if (track != null) try { track.play(); }
                    catch (Throwable ignored) { }
            notifyGui();
            state = "Playing";
        } else {
            clockBaseUs = posMs() * 1000;
            paused = true;
            if (track != null) try { track.pause(); }
                    catch (Throwable ignored) { }
            notifyGui();
            state = "Paused";
            notifyGui();
        }
    }
    private void applyTrackRate() {
        // Passthrough plays realtime on the TV; a
        // playback-rate change breaks the bitstream.
        if (track != null && trackRate > 0
                && trackEncoding == 0) try {
            track.setPlaybackRate(Math.round(trackRate * speed));
        } catch (Throwable ignored) { }
    }
    private void seekBy(long deltaMs) {
        restartAt(Math.max(0, posMs() + deltaMs));
    }
    private void restartAt(long pos) {
        startPosMs = live ? 0 : pos;
        if (!live) {
            seekStartWallMs =
                    System.currentTimeMillis();
            lastSeekTargetMs = startPosMs;
            seekProofPending = true;
            seekJoinMs = -1; seekOpenMs = -1;
            seekFrameMs = -1;
            seekSessionWallMs = 0;
            seekOpenDoneWallMs = 0;
        }
        stopSession();
        state = "Loading";
        notifyGui();
        scheduleStart();
    }
    private void noteSeekProof() {
        if (seekProofPending
                && seekStartWallMs > 0) {
            long now = System.currentTimeMillis();
            lastSeekMs = now - seekStartWallMs;
            if (seekOpenDoneWallMs > 0)
                seekFrameMs = now
                        - seekOpenDoneWallMs;
            seekProofPending = false;
        }
    }
    private void scheduleStart() {
        // Wait old threads out before opening the new
        // connection (one-connection accounts), off the
        // UI thread. Latest seek wins by token. Bounded:
        // a stuck extractor read cannot park seek
        // forever; session isolation keeps a late old
        // thread from corrupting the new session.
        final int token = ++restartToken;
        final Thread[] old = lastThreads;
        new Thread(() -> {
            long deadline = System.currentTimeMillis()
                    + 2500;
            for (Thread t : old) {
                long left = deadline
                        - System.currentTimeMillis();
                if (left <= 0) break;
                try { t.join(left); }
                catch (Throwable ignored) { }
            }
            ui.post(() -> {
                if (token == restartToken && !running
                        && !stopped)
                    startSession();
            });
        }, "own-restart").start();
    }

    // ---- exact app-bar helpers (copied sizing) ----
    public String infoText() {
        return "EgyMayor Player · " + source + " · " + state
                + (error.isEmpty() ? "" : " · " + error)
                + "\nV " + (wantSw ? "SW" : "HW") + " "
                + vCodec + " · " + vMime + " "
                + videoW + "x" + videoH
                + " · tracks V" + tracksV + " A" + tracksA
                + "\nA " + (trackEncoding != 0
                        ? "passthrough " : "PCM ")
                + aCodec + " · " + aMime
                + (normalize ? " · Normalize On" : "")
                + "\n" + fmt(posMs())
                + (durationMs > 0
                        ? " / " + fmt(durationMs) : "")
                + " · " + speedLabel()
                + " · in V" + inV + " A" + inA
                + " fed " + fedV + " dec " + decodedV
                + " rendered " + rendered
                + " dropped " + dropped
                + " edge " + edgeDrops
                + " bp " + bpWaits
                + (hwProven ? " hwPin" : "")
                + " surf " + surfaceState
                + " swaps " + surfaceSwaps
                + " rec " + surfaceRecovers
                + " · queue V" + queueV + " A" + queueA
                + "\nBuffered "
                + (session == null ? "0.0"
                    : String.format(Locale.US, "%.1f",
                        session.aheadUs(posMs() * 1000)
                                / 1000000f))
                + "s ahead · fps "
                + (measuredFps > 0
                        ? String.format(Locale.US, "%.1f",
                                measuredFps) : "-")
                + " · late " + lateFrames
                + " max " + (maxLateUs / 1000) + "ms"
                + " · jitter "
                + (jitterCount > 0
                        ? (jitterSumUs / jitterCount
                                / 1000) + "ms" : "-")
                + " · sync drift "
                + (track == null || trackEncoding != 0
                        ? "-"
                        : (lastDriftUs / 1000) + "ms")
                + " corr " + syncCorrections
                + " slew " + clockSlewPpm + "ppm"
                + " aRate " + (trackRate > 0
                        ? trackRate + "Hz" : "-")
                // A/V offset sign truth (v231):
                // firstV-A = first video PTS minus
                // first audio PTS (positive: picture
                // PTS starts after voice PTS, both
                // scheduled by PTS so not itself an
                // offset); primingTrim = AAC priming
                // removed (voice was late by this,
                // drift-blind); trackLat = mixer/HAL
                // buffer latency (drift-compensated
                // label); firstPcm frames/peak prove
                // priming chunk on device.
                + " avOff firstV-A "
                + (firstVideoPtsUs == Long.MIN_VALUE
                        || firstAudioPtsUs
                                == Long.MIN_VALUE ? "-"
                        : ((firstVideoPtsUs
                                - firstAudioPtsUs)
                                / 1000) + "ms")
                + " rebase "
                + (rebaseCount == 0 ? "0"
                        : rebaseCount + "x last"
                                + (lastRebaseDeltaUs
                                        / 1000) + "ms")
                + " primingTrim "
                + (primingTotalFrames <= 0
                        || trackRate <= 0 ? "0ms"
                        : (primingTotalFrames * 1000
                                / trackRate) + "ms")
                + " trackLat "
                + (lastTrackLatUs < 0 ? "-"
                        : (lastTrackLatUs / 1000)
                                + "ms")
                + " firstPcm "
                + (firstPcmFrames < 0 ? "-"
                        : firstPcmFrames + "fr peak"
                                + firstPcmPeak)
                + " trackBuf "
                + (trackRate > 0 && trackCh > 0
                        ? trackBufferBytes * 1000
                                / (trackRate * trackCh * 2)
                                + "ms" : "-")
                + " · fields dup " + dupFieldFrames
                + (fedV > 100 && rendered > fedV * 3 / 2
                        ? " interlaced/field output"
                        : "")
                + " · Buffer cushion "
                + (cushionMs / 1000) + "s"
                + " holds " + holdCount
                + " lastHold "
                + (lastHoldMs < 0 ? "-"
                        : lastHoldMs + "ms")
                + " resumeBank "
                + (StartLogic.egyLiveResumeBankMs(
                        cushionMs,
                        Math.max(1, holdCount))
                        / 1000f) + "s"
                + (trackEncoding != 0
                        ? " · passthrough bytes "
                        : " · PCM peak " + pcmPeak
                                + " bytes ")
                + pcmBytes + " audioFed " + audioFed
                + (aLatm ? " LATM" : "")
                + " audioErr " + audioDecodeErrors
                + " latmErr " + latmErrors
                + " seek last "
                + (lastSeekMs < 0 ? "-"
                        : lastSeekMs + "ms")
                + " to " + fmt(lastSeekTargetMs)
                + (seekProofPending
                        ? " seeking" : "")
                + " join"
                + (seekJoinMs < 0 ? "-"
                        : seekJoinMs + "ms")
                + " open"
                + (seekOpenMs < 0 ? "-"
                        : seekOpenMs + "ms")
                + " frame"
                + (seekFrameMs < 0 ? "-"
                        : seekFrameMs + "ms");
    }
    private synchronized void stopSession() {
        running = false;
        gen++;
        Session old = session;
        if (old != null && old.closeHook != null)
            try { old.closeHook.run(); }
            catch (Throwable ignored) { }
        restartToken++;
        lastThreads = threads;
        for (Thread t : threads) t.interrupt();
        threads = new Thread[0];
        session = null;
        if (ownProxy) {
            ownProxy = false;
            BuiltinProxy.closeCurrent();
        }
        releaseTrack();
        clockStarted = false;
    }
    private synchronized void startSession() {
        if (running || surface == null
                || !surface.isValid())
            return;
        String playUrl = resolveSource();
        if (playUrl == null) return;
        sessionUrl = playUrl;
        running = true;
        paused = false;
        error = "";
        state = "Loading";
        rendered = 0; dropped = 0;
        measuredFps = 0; fpsLastMaxPtsUs = -1;
        fpsFirstPtsUs = -1; fpsSamples = 0;
        fpsIntervalSumUs = 0; fpsIntervalCount = 0;
        lateFrames = 0; maxLateUs = 0; lastDriftUs = 0;
        lastRenderPtsUs = -1; jitterSumUs = 0;
        jitterCount = 0; dupFieldFrames = 0;
        lastSchedPtsUs = -1; lastAudioHead = -1;
        audioRecoveries = 0; syncCorrections = 0;
        trackBufferBytes = 0;
        aProfile = -1; primingTotalFrames = -1;
        pcmFramesSeen = 0; firstPcmPtsUs = -1;
        firstPcmFrames = -1; firstPcmPeak = -1;
        firstVideoPtsUs = Long.MIN_VALUE;
        firstAudioPtsUs = Long.MIN_VALUE;
        lastRebaseDeltaUs = 0; rebaseCount = 0;
        lastTrackLatUs = -1;
        pcmPeak = 0; pcmBytes = 0; pcmDurUs = 0;
        audioFed = 0; audioFedSinceMs = 0;
        inV = 0; inA = 0; fedV = 0; decodedV = 0;
        lastRenderWallMs = 0;
        queueV = 0; queueA = 0;
        tracksV = 0; tracksA = 0;
        clockStarted = false;
        buffering = false;
        audioBasePtsUs = Long.MIN_VALUE;
        fedSinceMs = 0;
        cueText = "";
        if (seekProofPending
                && seekStartWallMs > 0) {
            seekSessionWallMs =
                    System.currentTimeMillis();
            seekJoinMs = seekSessionWallMs
                    - seekStartWallMs;
        }
        final Session s = new Session(++gen, sessionUrl,
                tsMode, ownProxy, startPosMs, wantSw,
                mkvMode);
        session = s;
        Thread demux = new Thread(() -> {
            if (s.tsMode) demuxTs(s);
            else if (s.mkvMode) demuxAvformat(s);
            else demux(s);
        }, "own-demux");
        Thread video = new Thread(() -> videoLoop(s),
                "own-video");
        Thread audio = new Thread(() -> audioLoop(s),
                "own-audio");
        threads = new Thread[]{demux, video, audio};
        // Smooth (v243): engine threads default
        // priority competed with posters/catalogue/
        // proxy on low-RAM box; Exo renderer/audio
        // threads run urgent. Demux favourable only
        // (backpressure parks it when banked).
        demux.setPriority(Thread.NORM_PRIORITY + 1);
        video.setPriority(Thread.MAX_PRIORITY - 1);
        audio.setPriority(Thread.MAX_PRIORITY);
        demux.start(); video.start(); audio.start();
    }
    private String extOf(String u) {
        String x = u.toLowerCase(Locale.US);
        int q = x.indexOf('?');
        if (q >= 0) x = x.substring(0, q);
        int d = x.lastIndexOf('.');
        int sl = x.lastIndexOf('/');
        return d > sl ? x.substring(d) : "";
    }
    private String resolveSource() {
        String ext = extOf(url);
        try {
            if (".ism".equals(ext)) {
                state = "Error";
                error = "SmoothStreaming not supported";
                return null;
            }
            tsMode = false;
            mkvMode = false;
            if (!live && (".mkv".equals(ext)
                    || ".mka".equals(ext)
                    || ".webm".equals(ext)
                    || ".mp4".equals(ext)
                    || ".m4v".equals(ext)
                    || ".mov".equals(ext)
                    || ".avi".equals(ext)
                    || ".wmv".equals(ext)
                    || ".flv".equals(ext)
                    || ".3gp".equals(ext)
                    || ".mpg".equals(ext)
                    || ".mpeg".equals(ext))) {
                // v236 avformat demux (Shamel-like):
                // mature index/range seek replaces
                // own EBML + extractor VOD. HW first.
                source = ext.substring(1).toUpperCase(
                        Locale.US) + " avformat demux";
                mkvMode = true;
                return url;
            }
            if (".mpd".equals(ext)) {
                source = "DASH remux TS";
                BuiltinProxy.Session ps =
                        BuiltinProxy.startRemux(url, ua,
                                referer,
                                StartLogic.REMUX_DASH, true,
                                cushionMs, 0, "own",
                                live ? 0 : startPosMs,
displayHeightPx);
                ownProxy = true; tsMode = true;
                return ps.localUrl();
            }
            if (".m3u8".equals(ext)
                    || ".m3u".equals(ext)) {
                source = live ? "HLS live proxy TS"
                        : "HLS VOD proxy TS";
                BuiltinProxy.Session ps =
                        BuiltinProxy.startOffset(url, ua,
                                referer, true, false, cushionMs,
                                0, "own",
                                live ? 0 : startPosMs);
                ownProxy = true; tsMode = true;
                return ps.localUrl();
            }
            // Quran radio is live=true with an MP3/
            // audio URL: routing it into the TS proxy
            // + TS demux gave no PAT/PMT, no format,
            // PCM0 (Ahmed v226 Quran not working).
            // Audio files go direct extractor always;
            // HLS radio (.m3u8) keeps proxy TS above.
            if (quran || ".mp3".equals(ext)
                    || ".aac".equals(ext)
                    || ".m4a".equals(ext)
                    || ".opus".equals(ext)
                    || ".ogg".equals(ext)
                    || ".flac".equals(ext)
                    || ".wav".equals(ext)) {
                source = ext.isEmpty() ? "audio direct"
                        : ext.substring(1)
                                .toUpperCase(Locale.US)
                                + " direct";
                return url;
            }
            if (live || ".ts".equals(ext)
                    || ".m2ts".equals(ext)
                    || ".mts".equals(ext)) {
                source = "TS live proxy";
                if (live) {
                    BuiltinProxy.Session ps =
                            BuiltinProxy.start(url, ua,
                                    referer, false, false,
                                    cushionMs, 0, "own");
                    ownProxy = true; tsMode = true;
                    return ps.localUrl();
                }
                tsMode = true;
                return url;
            }
            source = ext.isEmpty() ? "direct"
                    : ext.substring(1).toUpperCase(
                            Locale.US) + " direct";
            return url;
        } catch (Throwable t) {
            state = "Error";
            error = "source " + t.getClass()
                    .getSimpleName();
            return null;
        }
    }
    private boolean alive(int g) { return running && g == gen; }
    private void fail(int g, String why) {
        if (!alive(g)) return;
        if (error.isEmpty()) error = why;
        if (rendered == 0) state = "Error";
    }

    /** Drop queued samples before last keyframe
     *  (v239 live-edge / queue-full). Bytes
     *  recount: drain/re-offer bypasses offer
     *  override accounting. */
    private void trimToLastKey(SampleQueue q) {
        java.util.ArrayList<Sample> all =
                new java.util.ArrayList<>();
        q.drainTo(all);
        int keep = -1;
        for (int i = all.size() - 1; i >= 0; i--)
            if (all.get(i).key) { keep = i; break; }
        long bytes = 0;
        for (int i = Math.max(0, keep);
                i < all.size(); i++) {
            if (q.offer(all.get(i)))
                bytes += all.get(i).data.length;
        }
        q.bytes = bytes;
        int n = keep > 0 ? keep : 0;
        if (n > 0) { dropped += n; edgeDrops += n; }
    }
    /** Consumer live-edge drop (v239): discard
     *  pending + queued until keyframe near
     *  clock. Returns kept sample or null. */
    private Sample dropToLiveEdge(Session s,
            Sample first) {
        long posUs = posMs() * 1000;
        Sample cur = first;
        int n = 0;
        while (cur != null) {
            long pts = normPts(s, cur.ptsUs);
            if (cur.key && pts >= posUs - 1000000)
                break;
            n++;
            cur = s.vq.poll();
        }
        if (n > 0) {
            dropped += n; edgeDrops += n;
            error = "DECIDED signal=live-edge"
                    + " running=true drop " + n
                    + " queue " + s.vq.size();
        }
        return cur;
    }

    /** Blocking put with byte cap: demux backpressure
     *  without unbounded memory; audio cap generous
     *  so audio never blocks video demux (buffer/
     *  reconnect loop). */
    private boolean putSample(Session s,
            SampleQueue q, Sample sm, long byteCap) {
        if (q == s.vq) noteVideoPts(normPts(s, sm.ptsUs));
        // v242 backpressure (Ahmed v241 edge1374):
        // proxy ring banks cushion ~29s, serves
        // unpaced; demux read bank instantly,
        // V450/A900 filled, producer dropped
        // non-key, trimmed GOPs, dropped audio
        // oldest: decode broke, fed116, drift-2332.
        // Exo/Shamel LoadControl pauses loader at
        // max buffer, never drops. Block demux:
        // serve write blocks, ring fills, upstream
        // parks, bank kept whole. Drop only when
        // consumer stalled 4s queue-full (v239 SW
        // hang escape), never paused/buffering.
        // Progress = fed+rendered (video) /
        // audioFed (audio); any advance re-arms.
        long fullSinceMs = 0;
        int progSnap = -1;
        boolean countedBp = false;
        try {
            while (alive(s.gen)) {
                boolean full = live
                        && (q == s.vq || q == s.aq)
                        && (q.remainingCapacity() == 0
                                || q.bytes >= byteCap);
                if (full) {
                    int prog = q == s.vq
                            ? fedV + rendered
                            : audioFed;
                    long now =
                            System.currentTimeMillis();
                    if (prog != progSnap) {
                        progSnap = prog;
                        fullSinceMs = now;
                    }
                    if (!StartLogic.egyQueueFullDrop(
                            live, paused, buffering,
                            now - fullSinceMs)) {
                        if (!countedBp) {
                            bpWaits++;
                            countedBp = true;
                        }
                        Thread.sleep(20);
                        continue;
                    }
                    // Consumer stalled: v239/v241
                    // escape, drop to keep demux/
                    // audio moving, never hang.
                    if (q == s.aq) {
                        if (q.poll() != null) dropped++;
                        fullSinceMs = now;
                        continue;
                    }
                    if (!sm.key) {
                        dropped++; edgeDrops++;
                        return true;
                    }
                    trimToLastKey(q);
                    if (q.remainingCapacity() == 0
                            || q.bytes >= byteCap) {
                        q.clear(); q.bytes = 0;
                    }
                }
                if (q.bytes < byteCap
                        || q.isEmpty()) {
                    if (q.offer(sm, 100,
                            TimeUnit.MILLISECONDS))
                        return true;
                } else Thread.sleep(20);
            }
        } catch (Throwable ignored) { }
        return false;
    }
    // v242 byte caps restored before-shamel v235
    // 20/8MB (v236 halved 12/4MB with count caps,
    // harmful live). Backpressure bounds memory;
    // cushion banks ring+queues whole.
    private static final long VQ_BYTES =
            20L * 1024 * 1024;
    private static final long AQ_BYTES =
            8L * 1024 * 1024;

    // ---- own MPEG-TS demuxer ----
    private static String tsVideoMime(int type) {
        switch (type) {
            case 0x1b: return "video/avc";
            case 0x24: return "video/hevc";
            case 0x10: return "video/mp4v-es";
            case 0x02: return "video/mpeg2";
            case 0x42: return "video/avs";
            case 0xea: return "video/wvc1";
            case 0x01: return "video/mpeg2";
            case 0x33: return "video/vvc";
            default: return "";
        }
    }
    private static String tsAudioMime(int type) {
        switch (type) {
            case 0x0f: case 0x11: return "audio/mp4a-latm";
            case 0x03: case 0x04: return "audio/mpeg-L2";
            case 0x81: return "audio/ac3";
            case 0x87: return "audio/eac3";
            case 0x8a: return "audio/vnd.dts";
            default: return "";
        }
    }
    private static final class Pes {
        final ByteArrayOutputStream data =
                new ByteArrayOutputStream();
        long ptsUs = -1;
        boolean open;
        boolean rai;
    }
    private void demuxTs(Session s) {
        final int g = s.gen;
        SampleQueue vq = s.vq;
        SampleQueue aq = s.aq;
        HttpURLConnection c = null;
        try {
            // Manual 302 hops (proxy twin): panel 302s
            // cross-host same port, auto-follow stops
            // at http->https. One connection at a time,
            // https->http refused, <=5 hops.
            String curUrl = s.url;
            for (int hop = 0; ; hop++) {
                c = (HttpURLConnection)
                        new URL(curUrl).openConnection();
                c.setConnectTimeout(StartLogic
                        .upstreamConnectTimeoutMs());
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(false);
                if (!s.ownProxy) {
                    if (!ua.isEmpty())
                        c.setRequestProperty(
                                "User-Agent", ua);
                    if (!referer.isEmpty())
                        c.setRequestProperty(
                                "Referer", referer);
                }
                int code = c.getResponseCode();
                if (code != 301 && code != 302
                        && code != 303 && code != 307
                        && code != 308) break;
                String loc =
                        c.getHeaderField("Location");
                c.disconnect(); c = null;
                if (loc == null || hop >= 5
                        || !alive(g))
                    throw new Exception(
                            "HTTP " + code);
                String next = new URL(
                        new URL(curUrl), loc)
                        .toString();
                if (!UpdateLogic.redirectAllowed(
                        curUrl, next, false))
                    throw new Exception("HTTP "
                            + code
                            + " redirect refused");
                curUrl = next;
            }
            InputStream in = c.getInputStream();
            final HttpURLConnection fc = c;
            s.closeHook = fc::disconnect;
            byte[] buf = new byte[188 * 512];
            int have = 0;
            int pmtPid = -1, vPid = -1, aPid = -1;
            int vType = 0, aType = 0;
            Pes vPes = new Pes(), aPes = new Pes();
            int pmtSeen = 0;
            long firstPmtMs = 0;
            long[] unwrap = {-1, 0, -1, 0}; // v raw/off a raw/off
            boolean vKeySeen = false;
            while (alive(g)) {
                int n = in.read(buf, have, buf.length - have);
                if (n < 0) break;
                s.lastInMs = System.currentTimeMillis();
                have += n;
                int pos = 0;
                while (have - pos >= 188) {
                    if (buf[pos] != 0x47) {
                        int sync = -1;
                        for (int i = pos + 1;
                                i + 188 <= have; i++)
                            if (buf[i] == 0x47
                                    && (i + 188 >= have
                                        || buf[i + 188]
                                            == 0x47)) {
                                sync = i; break;
                            }
                        if (sync < 0) { pos = have - 187; break; }
                        pos = sync;
                        continue;
                    }
                    int pusi = (buf[pos + 1] >> 6) & 1;
                    int pid = ((buf[pos + 1] & 0x1f) << 8)
                            | (buf[pos + 2] & 0xff);
                    int afc = (buf[pos + 3] >> 4) & 3;
                    int off = pos + 4;
                    boolean rai = false;
                    if (afc == 0 || afc == 2) {
                        pos += 188; continue;
                    }
                    if (afc == 3) {
                        int afl = buf[off] & 0xff;
                        if (afl >= 1 && off + 1 < pos + 188)
                            rai = (buf[off + 1] & 0x40)
                                    != 0;
                        off += 1 + afl;
                        if (off >= pos + 188) {
                            pos += 188; continue;
                        }
                    }
                    if (pid == 0 && pusi == 1) {
                        int sec = off + 1 + (buf[off] & 0xff);
                        if (sec + 12 <= pos + 188) {
                            int secLen = ((buf[sec + 1] & 0x0f)
                                    << 8) | (buf[sec + 2] & 0xff);
                            int end = Math.min(pos + 188,
                                    sec + 3 + secLen - 4);
                            for (int i = sec + 8; i + 4 <= end;
                                    i += 4) {
                                int prog = ((buf[i] & 0xff)
                                        << 8)
                                        | (buf[i + 1] & 0xff);
                                if (prog != 0)
                                    pmtPid = ((buf[i + 2]
                                            & 0x1f) << 8)
                                            | (buf[i + 3]
                                                    & 0xff);
                            }
                        }
                    } else if (pid == pmtPid && pusi == 1) {
                        int sec = off + 1 + (buf[off] & 0xff);
                        if (sec + 12 <= pos + 188) {
                            int secLen = ((buf[sec + 1] & 0x0f)
                                    << 8) | (buf[sec + 2] & 0xff);
                            int end = Math.min(pos + 188,
                                    sec + 3 + secLen - 4);
                            int progInfo = ((buf[sec + 10]
                                    & 0x0f) << 8)
                                    | (buf[sec + 11] & 0xff);
                            int nv = 0, na = 0;
                            for (int i = sec + 12 + progInfo;
                                    i + 5 <= end; ) {
                                int type = buf[i] & 0xff;
                                int epid = ((buf[i + 1]
                                        & 0x1f) << 8)
                                        | (buf[i + 2] & 0xff);
                                int esLen = ((buf[i + 3]
                                        & 0x0f) << 8)
                                        | (buf[i + 4] & 0xff);
                                String vm = tsVideoMime(type);
                                String am = tsAudioMime(type);
                                // Private stream: audio
                                // named by descriptor
                                // (Ahmed: audio no track).
                                if (type == 0x06) {
                                    am = descriptorAudioMime(
                                            buf, i + 5,
                                            Math.min(end,
                                                    i + 5
                                                    + esLen));
                                    if (!am.isEmpty())
                                        type = am.contains(
                                                "eac3") ? 0x87
                                                : am.contains(
                                                    "dts")
                                                    ? 0x8a
                                                    : 0x81;
                                }
                                if (!vm.isEmpty()) {
                                    nv++;
                                    if (vPid < 0) {
                                        vPid = epid;
                                        vType = type;
                                        if (alive(s.gen))
                                            vMime = vm;
                                    }
                                } else if (!am.isEmpty()) {
                                    na++;
                                    if (aPid < 0) {
                                        aPid = epid;
                                        aType = type;
                                        if (alive(s.gen))
                                            aMime = am;
                                        // LATM 0x11 too:
                                        // format never
                                        // published, audio
                                        // loop waited
                                        // forever (HEVC+LATM
                                        // and AVC+LATM
                                        // photos, queue
                                        // full fed 0).
                                        // LOAS header refines
                                        // rate/ch in emitPes.
                                        if (type == 0x11)
                                            aLatm = true;
                                        // AAC 0x0f/0x11: no
                                        // placeholder format.
                                        // It blocked csd-0
                                        // publish in emitPes
                                        // (aFormat != null)
                                        // and audio loop
                                        // inited decoder with
                                        // no ASC. emitPes
                                        // publishes real
                                        // rate/ch + csd-0.
                                        if (type != 0x0f
                                                && type != 0x11)
                                            s.aFormat =
                                                MediaFormat
                                                .createAudioFormat(
                                                    am, 48000, 2);
                                    }
                                }
                                i += 5 + esLen;
                            }
                            if (alive(s.gen)) {
                                tracksV = nv;
                                tracksA = na;
                            }
                            // Sound-only V0 A1 (Ahmed
                            // v229 in V0 A2784 PCM5524
                            // played23): first PMT
                            // finalized noVideo=true,
                            // videoLoop exited, later
                            // PMT video PID never used.
                            // No-video PMT grace: 10
                            // PMTs or 2s before tracks
                            // known audio-only.
                            pmtSeen++;
                            if (firstPmtMs == 0)
                                firstPmtMs = System
                                        .currentTimeMillis();
                            if (!s.demuxReady
                                    && (vPid >= 0
                                        || pmtSeen >= 10
                                        || System
                                            .currentTimeMillis()
                                            - firstPmtMs
                                            > 2000)) {
                                s.demuxReady = true;
                                s.noVideo = vPid < 0;
                                s.noAudio = aPid < 0;
                                s.tracksKnown = true;
                                if (s.noVideo
                                        && alive(s.gen))
                                    error = "DECIDED"
                                            + " signal=pmt"
                                            + " running=true"
                                            + " no video PID"
                                            + " pmtSeen="
                                            + pmtSeen;
                                if (s.noVideo
                                        && s.noAudio)
                                    fail(g, "no track in PMT");
                            }
                        }
                    } else if (pid == vPid || pid == aPid) {
                        boolean isV = pid == vPid;
                        Pes pes = isV ? vPes : aPes;
                        if (pusi == 1) {
                            if (pes.open)
                                vKeySeen = emitPes(s, isV,
                                        isV ? vType : aType,
                                        pes, vq, aq,
                                        vKeySeen);
                            pes.data.reset();
                            pes.open = true;
                            pes.rai = rai;
                            pes.ptsUs = -1;
                            int p = off;
                            if (p + 9 <= pos + 188
                                    && buf[p] == 0
                                    && buf[p + 1] == 0
                                    && buf[p + 2] == 1) {
                                int flags = buf[p + 7] & 0xff;
                                int hdrLen = buf[p + 8]
                                        & 0xff;
                                if ((flags & 0x80) != 0
                                        && p + 14
                                            <= pos + 188) {
                                    long raw = pts90k(buf,
                                            p + 9);
                                    int k = isV ? 0 : 2;
                                    if (unwrap[k] >= 0
                                            && raw < unwrap[k]
                                                - (1L << 32))
                                        unwrap[k + 1]
                                                += 1L << 33;
                                    unwrap[k] = raw;
                                    pes.ptsUs = (raw
                                            + unwrap[k + 1])
                                            * 100 / 9;
                                }
                                off = p + 9 + hdrLen;
                            }
                        }
                        if (rai) pes.rai = true;
                        if (pes.open && off < pos + 188)
                            pes.data.write(buf, off,
                                    pos + 188 - off);
                    }
                    pos += 188;
                }
                System.arraycopy(buf, pos, buf, 0, have - pos);
                have -= pos;
                if (alive(s.gen)) {
                    queueV = vq.size();
                    queueA = aq.size();
                }
            }
            if (vPes.open) emitPes(s, true, vType, vPes,
                    vq, aq, vKeySeen);
            if (aPes.open) emitPes(s, false, aType, aPes,
                    vq, aq, vKeySeen);
        } catch (Throwable t) {
            if (alive(s.gen))
                fail(g, "ts " + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? ""
                                : ": " + t.getMessage()));
        } finally {
            s.demuxDone = true;
            if (c != null) c.disconnect();
        }
    }
    private static long pts90k(byte[] d, int o) {
        return (((long) (d[o] >> 1) & 7) << 30)
                | ((long) (d[o + 1] & 0xff) << 22)
                | (((long) (d[o + 2] >> 1) & 0x7f) << 15)
                | ((long) (d[o + 3] & 0xff) << 7)
                | ((d[o + 4] >> 1) & 0x7f);
    }
    private static String descriptorAudioMime(byte[] d,
            int from, int to) {
        for (int i = from; i + 2 <= to; ) {
            int tag = d[i] & 0xff;
            int len = d[i + 1] & 0xff;
            if (tag == 0x6a) return "audio/ac3";
            if (tag == 0x7a) return "audio/eac3";
            if (tag == 0x7b) return "audio/vnd.dts";
            if (tag == 0x05 && i + 2 + len <= to && len >= 4) {
                String reg = new String(d, i + 2, 4,
                        java.nio.charset.StandardCharsets
                                .US_ASCII);
                if (reg.startsWith("AC-3"))
                    return "audio/ac3";
                if (reg.startsWith("EAC3")
                        || reg.startsWith("EC-3"))
                    return "audio/eac3";
                if (reg.startsWith("DTS"))
                    return "audio/vnd.dts";
            }
            i += 2 + len;
        }
        return "";
    }
    /** Emit one PES. Returns vKeySeen (video). */
    private boolean emitPes(Session s, boolean isV,
            int type, Pes pes,
            SampleQueue vq, SampleQueue aq,
            boolean vKeySeen) {
        final int g = s.gen;
        byte[] data = pes.data.toByteArray();
        pes.open = false;
        if (data.length == 0 || !alive(g)) return vKeySeen;
        boolean ptsKnown = pes.ptsUs >= 0;
        long pts = ptsKnown ? pes.ptsUs : 0;
        try {
            if (isV) {
                if (s.vFormat == null)
                    buildVideoFormat(s, type, data);
                boolean key = pes.rai
                        || isKeyFrame(type, data);
                if (!vKeySeen && !key) {
                    // V0 hanging (Ahmed v222: in V0
                    // A776 fed 0 rendered 0): IDR
                    // never detected (long/open GOP,
                    // recovery-point SEI, parse miss)
                    // dropped ALL video forever, gate
                    // never opened, audio queued.
                    // Bounded wait, then feed anyway:
                    // decoder recovers at next IDR.
                    if (++vNoKeyDrops < 60) {
                        if (alive(s.gen)) dropped++;
                        return false;
                    }
                    key = true;
                }
                vNoKeyDrops = 0;
                if (alive(s.gen)) inV++;
                Sample sm = new Sample(data, pts, key);
                s.noteIn(normPts(s, pts));
                putSample(s, vq, sm, VQ_BYTES);
                return true;
            }
            // Audio: split PES into codec frames.
            if (type == 0x0f) { // AAC ADTS -> raw + csd
                int i = 0;
                long p = pts;
                boolean any = false;
                while (i + 7 <= data.length) {
                    if ((data[i] & 0xff) != 0xff
                            || (data[i + 1] & 0xf6) != 0xf0) {
                        i++; continue;
                    }
                    int hdr = (data[i + 1] & 1) == 0 ? 9 : 7;
                    int len = ((data[i + 3] & 3) << 11)
                            | ((data[i + 4] & 0xff) << 3)
                            | ((data[i + 5] >> 5) & 7);
                    if (len < hdr || i + len > data.length)
                        break;
                    if (s.aFormat == null) {
                        int profile = ((data[i + 2] >> 6)
                                & 3) + 1;
                        int srIdx = (data[i + 2] >> 2) & 0xf;
                        int ch = ((data[i + 2] & 1) << 2)
                                | ((data[i + 3] >> 6) & 3);
                        int[] rates = {96000, 88200, 64000,
                                48000, 44100, 32000, 24000,
                                22050, 16000, 12000, 11025,
                                8000, 7350};
                        int sr = srIdx < rates.length
                                ? rates[srIdx] : 48000;
                        if (alive(s.gen)) {
                            aMime = "audio/mp4a-latm";
                            aProfile = profile;
                        }
                        s.aFormat = MediaFormat
                                .createAudioFormat(aMime, sr,
                                        Math.max(1, ch));
                        byte[] csd = new byte[2];
                        csd[0] = (byte) ((profile << 3)
                                | (srIdx >> 1));
                        csd[1] = (byte) (((srIdx & 1) << 7)
                                | (ch << 3));
                        s.aFormat.setByteBuffer("csd-0",
                                ByteBuffer.wrap(csd));
                    }
                    byte[] frame = new byte[len - hdr];
                    System.arraycopy(data, i + hdr, frame,
                            0, frame.length);
                    if (alive(s.gen)) inA++;
                    Sample sm = new Sample(frame, p, true);
                    s.noteIn(normPts(s, p));
                    putSample(s, aq, sm, AQ_BYTES);
                    any = true;
                    int srIdx2 = (data[i + 2] >> 2) & 0xf;
                    int[] rates2 = {96000, 88200, 64000,
                            48000, 44100, 32000, 24000,
                            22050, 16000, 12000, 11025,
                            8000, 7350};
                    if (ptsKnown) p += StartLogic.aacFrameUs(
                            srIdx2 < rates2.length
                                    ? rates2[srIdx2]
                                    : 48000);
                    i += len;
                }
                if (!any && s.aFormat == null)
                    s.aFormat = MediaFormat
                            .createAudioFormat(
                            "audio/mp4a-latm", 48000, 2);
                return vKeySeen;
            }
            if (type == 0x11) { // LATM/LOAS -> raw AAC
                int i = 0;
                long p = pts;
                while (i + 3 <= data.length) {
                    int len = StartLogic
                            .builtinProxyAudioFrameLength(
                                    type, data, i,
                                    data.length - i);
                    if (len <= 0) { i++; continue; }
                    if (i + len > data.length) break;
                    StartLogic.LatmFrame lf =
                            s.latm.parse(data, i, len);
                    if (!lf.error.isEmpty()) {
                        if (alive(s.gen)) {
                            latmErrors++;
                            if (latmErrors == 1
                                    || latmErrors % 100 == 0)
                                error = "LATM parse "
                                        + lf.error
                                        + " DECIDED signal="
                                        + "latm-parse"
                                        + " running=true"
                                        + " latmErrors="
                                        + latmErrors;
                        }
                    } else {
                        if (lf.config
                                || s.aFormat == null) {
                            MediaFormat mf = MediaFormat
                                    .createAudioFormat(
                                            "audio/mp4a-latm",
                                            lf.sampleRate,
                                            Math.max(1,
                                                    lf.channels));
                            if (lf.asc != null)
                                mf.setByteBuffer("csd-0",
                                        ByteBuffer.wrap(
                                                lf.asc));
                            s.aFormat = mf;
                            s.latmConfig = true;
                        }
                        for (byte[] payload
                                : lf.payloads) {
                            if (alive(s.gen)) inA++;
                            Sample sm = new Sample(
                                    payload, p, true);
                            s.noteIn(normPts(s, p));
                            putSample(s, aq, sm,
                                    AQ_BYTES);
                            if (alive(s.gen))
                                aProfile = lf.profile;
                            if (ptsKnown) p += lf.frameUs > 0
                                    ? lf.frameUs
                                    : StartLogic
                                            .aacFrameUs(
                                            lf.sampleRate);
                        }
                    }
                    i += len;
                }
                return vKeySeen;
            }
            int i = 0;
            long p = pts;
            boolean any = false;
            while (i + 4 <= data.length) {
                int len = StartLogic
                        .builtinProxyAudioFrameLength(
                                type, data, i,
                                data.length - i);
                if (len <= 0 || i + len > data.length) {
                    i++; continue;
                }
                byte[] frame = new byte[len];
                System.arraycopy(data, i, frame, 0, len);
                if (alive(s.gen)) inA++;
                Sample sm = new Sample(frame, p, true);
                    s.noteIn(normPts(s, p));
                putSample(s, aq, sm, AQ_BYTES);
                any = true;
                long fus = StartLogic.audioFrameUs(
                        type, data, i);
                if (ptsKnown) p += fus > 0 ? fus : StartLogic
                        .builtinProxyAudioFrameUs(type);
                i += len;
            }
            if (!any) {
                if (alive(s.gen)) inA++;
                Sample sm = new Sample(data, pts, true);
                s.noteIn(normPts(s, pts));
                putSample(s, aq, sm, AQ_BYTES);
            }
        } catch (Throwable t) {
            if (alive(g)) error = "demux "
                    + (isV ? "video" : "audio") + " "
                    + t.getClass().getSimpleName()
                    + " DECIDED signal=ts-demux"
                    + " running=true type=" + type;
        }
        return vKeySeen;
    }
    private static List<int[]> nalUnits(byte[] d) {
        List<int[]> out = new ArrayList<>();
        int start = -1;
        for (int i = 0; i + 3 <= d.length; i++) {
            boolean sc4 = i + 4 <= d.length && d[i] == 0
                    && d[i + 1] == 0 && d[i + 2] == 0
                    && d[i + 3] == 1;
            boolean sc3 = d[i] == 0 && d[i + 1] == 0
                    && d[i + 2] == 1;
            if (sc4 || sc3) {
                if (start >= 0) out.add(new int[]{start, i});
                start = i + (sc4 ? 4 : 3);
                i = start - 1;
            }
        }
        if (start >= 0 && start < d.length)
            out.add(new int[]{start, d.length});
        return out;
    }
    private static boolean isKeyFrame(int type, byte[] d) {
        if (type == 0x1b) {
            for (int[] n : nalUnits(d)) {
                if (n[1] <= n[0]) continue;
                int t = d[n[0]] & 0x1f;
                if (t == 5) return true;
                // SEI recovery point = random access
                // without IDR (open GOP).
                if (t == 6 && n[1] > n[0] + 1
                        && d[n[0] + 1] == 6)
                    return true;
            }
            return false;
        }
        if (type == 0x24) {
            for (int[] n : nalUnits(d))
                if (n[1] > n[0]) {
                    int t = (d[n[0]] >> 1) & 0x3f;
                    if (t >= 16 && t <= 23) return true;
                    if ((t == 39 || t == 40)
                            && n[1] > n[0] + 2
                            && d[n[0] + 2] == 6)
                        return true;
                }
            return false;
        }
        return true;
    }
    private void buildVideoFormat(Session s, int type,
            byte[] data) {
        int w = 1280, h = 720;
        byte[] csd0 = null, csd1 = null;
        if (type == 0x1b || type == 0x24) {
            ByteArrayOutputStream csd =
                    new ByteArrayOutputStream();
            for (int[] n : nalUnits(data)) {
                if (n[1] <= n[0]) continue;
                int nal = type == 0x1b ? d0(data, n) & 0x1f
                        : (data[n[0]] >> 1) & 0x3f;
                boolean param = type == 0x1b
                        ? nal == 7 || nal == 8
                        : nal >= 32 && nal <= 34;
                if (!param) continue;
                byte[] unit = new byte[4 + n[1] - n[0]];
                unit[3] = 1;
                System.arraycopy(data, n[0], unit, 4,
                        n[1] - n[0]);
                if (type == 0x1b && nal == 7) {
                    csd0 = unit;
                    int[] dim = h264SpsDim(data, n[0],
                            n[1]);
                    if (dim != null) { w = dim[0]; h = dim[1]; }
                } else if (type == 0x1b && nal == 8) {
                    csd1 = unit;
                } else {
                    try { csd.write(unit); }
                    catch (Throwable ignored) { }
                    if (nal == 33) {
                        int[] dim = hevcSpsDim(data, n[0],
                                n[1]);
                        if (dim != null) {
                            w = dim[0]; h = dim[1];
                        }
                    }
                }
            }
            if (type == 0x24 && csd.size() > 0)
                csd0 = csd.toByteArray();
        }
        if (alive(s.gen)) { videoW = w; videoH = h; }
        MediaFormat f = MediaFormat.createVideoFormat(
                tsVideoMime(type), w, h);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                4 * 1024 * 1024);
        if (csd0 != null)
            f.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
        if (csd1 != null)
            f.setByteBuffer("csd-1", ByteBuffer.wrap(csd1));
        s.vFormat = f;
        if (alive(s.gen)) ui.post(this::notifyGui);
    }
    private static int d0(byte[] d, int[] n) {
        return d[n[0]] & 0xff;
    }
    private static final class Bits {
        final byte[] d; int pos; final int end;
        Bits(byte[] d, int from, int to) {
            // Strip emulation prevention.
            ByteArrayOutputStream o =
                    new ByteArrayOutputStream();
            for (int i = from; i < to; i++) {
                if (i + 2 < to && d[i] == 0 && d[i + 1] == 0
                        && d[i + 2] == 3) {
                    o.write(0); o.write(0); i += 2;
                } else o.write(d[i]);
            }
            this.d = o.toByteArray();
            this.end = this.d.length * 8;
        }
        int bit() {
            if (pos >= end) return 0;
            int v = (d[pos >> 3] >> (7 - (pos & 7))) & 1;
            pos++;
            return v;
        }
        int bits(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) v = (v << 1) | bit();
            return v;
        }
        int ue() {
            int z = 0;
            while (z < 31 && bit() == 0) z++;
            return (1 << z) - 1 + bits(z);
        }
        int se() {
            int v = ue();
            return (v & 1) == 0 ? -(v / 2) : (v + 1) / 2;
        }
    }
    private static int[] h264SpsDim(byte[] d, int from,
            int to) {
        try {
            Bits b = new Bits(d, from + 1, to);
            int profile = b.bits(8);
            b.bits(8); b.bits(8);
            b.ue();
            if (profile == 100 || profile == 110
                    || profile == 122 || profile == 244
                    || profile == 44 || profile == 83
                    || profile == 86 || profile == 118
                    || profile == 128 || profile == 138
                    || profile == 139 || profile == 134
                    || profile == 135) {
                int chroma = b.ue();
                if (chroma == 3) b.bit();
                b.ue(); b.ue(); b.bit();
                if (b.bit() == 1) {
                    int count = chroma != 3 ? 8 : 12;
                    for (int i = 0; i < count; i++)
                        if (b.bit() == 1) {
                            int size = i < 6 ? 16 : 64;
                            int last = 8, next = 8;
                            for (int j = 0; j < size; j++) {
                                if (next != 0) {
                                    int delta = b.se();
                                    next = (last + delta
                                            + 256) % 256;
                                }
                                last = next == 0 ? last : next;
                            }
                        }
                }
            }
            b.ue(); // log2_max_frame_num
            int poc = b.ue();
            if (poc == 0) b.ue();
            else if (poc == 1) {
                b.bit(); b.se(); b.se();
                int n = b.ue();
                for (int i = 0; i < n; i++) b.se();
            }
            b.ue(); b.bit();
            int wMb = b.ue() + 1;
            int hMap = b.ue() + 1;
            int frameMbsOnly = b.bit();
            if (frameMbsOnly == 0) b.bit();
            b.bit();
            int cropL = 0, cropR = 0, cropT = 0, cropB = 0;
            if (b.bit() == 1) {
                cropL = b.ue(); cropR = b.ue();
                cropT = b.ue(); cropB = b.ue();
            }
            int w = wMb * 16 - (cropL + cropR) * 2;
            int h = (2 - frameMbsOnly) * hMap * 16
                    - (cropT + cropB) * 2;
            if (w >= 64 && h >= 64 && w <= 8192 && h <= 8192)
                return new int[]{w, h};
        } catch (Throwable ignored) { }
        return null;
    }
    private static int[] hevcSpsDim(byte[] d, int from,
            int to) {
        try {
            Bits b = new Bits(d, from + 2, to);
            b.bits(4); // sps_video_parameter_set_id
            int maxSub = b.bits(3); // max_sub_layers_minus1
            b.bit(); // temporal_id_nesting
            // profile_tier_level(1, maxSub)
            b.bits(2); b.bit(); b.bits(5);
            b.bits(32); b.bits(4); b.bits(44);
            b.bits(8);
            int subProfile = 0, subLevel = 0;
            for (int i = 0; i < maxSub; i++) {
                subProfile = (subProfile << 1) | b.bit();
                subLevel = (subLevel << 1) | b.bit();
            }
            if (maxSub > 0) b.bits(2 * (8 - maxSub));
            for (int i = 0; i < maxSub; i++) {
                if (((subProfile >> (maxSub - 1 - i)) & 1)
                        == 1) {
                    b.bits(2); b.bit(); b.bits(5);
                    b.bits(32); b.bits(4); b.bits(44);
                }
                if (((subLevel >> (maxSub - 1 - i)) & 1)
                        == 1) b.bits(8);
            }
            b.ue(); // sps id
            int chroma = b.ue();
            if (chroma == 3) b.bit();
            int w = b.ue();
            int h = b.ue();
            if (b.bit() == 1) {
                int l = b.ue(), r = b.ue();
                int t = b.ue(), bt = b.ue();
                int subW = chroma == 1 || chroma == 2
                        ? 2 : 1;
                int subH = chroma == 1 ? 2 : 1;
                w -= (l + r) * subW;
                h -= (t + bt) * subH;
            }
            if (w >= 64 && h >= 64 && w <= 8192 && h <= 8192)
                return new int[]{w, h};
        } catch (Throwable ignored) { }
        return null;
    }


    // Track choice scoring in FfmpegDemux (pure, tested).
    private static int trackScore(String lang,
            boolean def, int channels, String pref) {
        return FfmpegDemux.trackScore(lang, def,
                channels, pref);
    }

    // ---- FFmpeg avformat demux (v236 rebuild core,
    // Shamel-like: mature index/range seek, replaces
    // own EBML MKV demux + extractor VOD path) ----
    private void demuxAvformat(Session s) {
        final int g = s.gen;
        FfmpegDemux demux = null;
        int emitted = 0;
        try {
            String cacheKey = s.url + "|" + ua
                    + "|" + referer;
            boolean cacheHit = cacheKey.equals(
                    mkvCacheKey);
            // v237 fast seek reopen: same item
            // probed once, skip probe/stream-info,
            // reuse final URL + size. Incomplete
            // header tracks -> slow reopen once.
            long openT0 = System.currentTimeMillis();
            demux = FfmpegDemux.open(s.url, ua,
                    referer,
                    cacheHit ? mkvFinalUrl : "",
                    cacheHit,
                    cacheHit ? mkvFinalSize : -1);
            if (cacheHit && !FfmpegDemux
                    .tracksComplete(demux.tracks())) {
                demux.close();
                demux = FfmpegDemux.open(s.url, ua,
                        referer, mkvFinalUrl,
                        false, mkvFinalSize);
            }
            final FfmpegDemux fd = demux;
            s.closeHook = fd::abort;
            mkvCacheKey = cacheKey;
            if (demux.reader().finalUrl() != null
                    && !demux.reader().finalUrl()
                            .isEmpty())
                mkvFinalUrl = demux.reader()
                        .finalUrl();
            if (demux.reader().size() > 0)
                mkvFinalSize = demux.reader()
                        .size();
            if (alive(g) && demux.durationMs() > 0)
                durationMs = demux.durationMs();
            FfmpegDemux.Track vt = null, at = null,
                    tt = null;
            int nv = 0, na = 0;
            java.util.ArrayList<String> aLab =
                    new java.util.ArrayList<>();
            java.util.ArrayList<Integer> aIds =
                    new java.util.ArrayList<>();
            java.util.ArrayList<String> tLab =
                    new java.util.ArrayList<>();
            java.util.ArrayList<Integer> tIds =
                    new java.util.ArrayList<>();
            int bestA = Integer.MIN_VALUE;
            int bestT = Integer.MIN_VALUE;
            for (FfmpegDemux.Track t
                    : demux.tracks()) {
                if (t.mime.isEmpty()) continue;
                if (t.type == 0) {
                    nv++;
                    if (vt == null) vt = t;
                } else if (t.type == 1) {
                    na++;
                    aLab.add(t.mime
                            + (t.lang.isEmpty() ? ""
                                    : " " + t.lang)
                            + (t.channels > 0
                                    ? " " + t.channels
                                            + "ch"
                                    : ""));
                    aIds.add(t.idx);
                    int score = t.idx == chosenAudio
                            ? Integer.MAX_VALUE
                            : trackScore(t.lang, t.def,
                                    t.channels,
                                    audioLang);
                    if (score > bestA) {
                        bestA = score; at = t;
                    }
                } else if (t.type == 3) {
                    tLab.add(t.mime
                            + (t.lang.isEmpty() ? ""
                                    : " " + t.lang));
                    tIds.add(t.idx);
                    int score = t.idx == chosenText
                            ? Integer.MAX_VALUE
                            : trackScore(t.lang, t.def,
                                    0, textLang);
                    if (score > bestT) {
                        bestT = score; tt = t;
                    }
                }
            }
            if (vt == null && at == null)
                throw new java.io.IOException(
                        "no playable track");
            s.noVideo = vt == null;
            s.noAudio = at == null;
            s.tracksKnown = true;
            if (alive(g)) {
                tracksV = nv; tracksA = na;
                audioLabels = aLab.toArray(
                        new String[0]);
                textLabels = tLab.toArray(
                        new String[0]);
                audioIdx = new int[aIds.size()];
                for (int i = 0; i < aIds.size(); i++)
                    audioIdx[i] = aIds.get(i);
                textIdx = new int[tIds.size()];
                for (int i = 0; i < tIds.size(); i++)
                    textIdx[i] = tIds.get(i);
                if (at != null) chosenAudio = at.idx;
                if (tt != null && chosenText != -1)
                    chosenText = tt.idx;
                if (vt != null) {
                    vMime = vt.mime;
                    videoW = vt.width;
                    videoH = vt.height;
                    MediaFormat f = MediaFormat
                            .createVideoFormat(vt.mime,
                                    Math.max(16, vt.width),
                                    Math.max(16,
                                            vt.height));
                    f.setInteger(MediaFormat
                            .KEY_MAX_INPUT_SIZE,
                            4 * 1024 * 1024);
                    if (vt.csd0 != null)
                        f.setByteBuffer("csd-0",
                                ByteBuffer.wrap(vt.csd0));
                    if (vt.csd1 != null)
                        f.setByteBuffer("csd-1",
                                ByteBuffer.wrap(vt.csd1));
                    s.vFormat = f;
                }
                if (at != null) {
                    aMime = at.mime;
                    MediaFormat f = MediaFormat
                            .createAudioFormat(at.mime,
                                    at.sampleRate > 0
                                            ? at.sampleRate
                                            : 48000,
                                    at.channels > 0
                                            ? at.channels
                                            : 2);
                    if (at.csd0 != null)
                        f.setByteBuffer("csd-0",
                                ByteBuffer.wrap(at.csd0));
                    if (at.csd1 != null)
                        f.setByteBuffer("csd-1",
                                ByteBuffer.wrap(at.csd1));
                    s.aFormat = f;
                }
                ui.post(this::notifyGui);
            }
            s.demuxReady = true;
            if (!live && s.startPosMs > 0)
                demux.seek(s.startPosMs);
            if (seekProofPending) {
                seekOpenDoneWallMs =
                        System.currentTimeMillis();
                seekOpenMs = seekOpenDoneWallMs
                        - openT0;
            }
            while (alive(g)) {
                int n = demux.readPacket();
                if (n == -1) break;
                if (n == -3) continue;
                if (n < 0) {
                    if (alive(g) && emitted == 0)
                        throw new java.io.IOException(
                                "avformat read");
                    break;
                }
                int stream = demux.stream();
                boolean isV = vt != null
                        && stream == vt.idx;
                boolean isA = at != null
                        && stream == at.idx;
                boolean isT = tt != null
                        && stream == tt.idx
                        && chosenText >= 0;
                if (!isV && !isA && !isT) continue;
                long ptsUs = demux.ptsUs();
                if (ptsUs < 0) continue;
                if (!isV && StartLogic
                        .seekDropPreTarget(ptsUs,
                                s.startPosMs))
                    continue;
                byte[] data = demux.packetBytes(n);
                if (isV) data = FfmpegDemux
                        .convertSample(vt, data);
                Sample sm = new Sample(data, ptsUs,
                        demux.key());
                s.noteIn(normPts(s, ptsUs));
                if (isV) inV++;
                else if (isA) inA++;
                emitted++;
                putSample(s,
                        isV ? s.vq
                                : isT ? s.tq : s.aq,
                        sm, isV ? VQ_BYTES
                                : AQ_BYTES);
                if (alive(g)) {
                    queueV = s.vq.size();
                    queueA = s.aq.size();
                }
            }
            if (emitted == 0 && alive(g))
                throw new java.io.IOException(
                        "avformat no samples");
        } catch (Throwable t) {
            if (alive(g) && emitted == 0) {
                // Fallback: extractor may handle a
                // variant avformat rejected.
                // Sequential, never parallel.
                if (demux != null) demux.close();
                demux = null;
                s.vFormat = null; s.aFormat = null;
                s.noVideo = false; s.noAudio = false;
                s.tracksKnown = false;
                s.demuxReady = false;
                error = "avformat demux: "
                        + t.getClass().getSimpleName()
                        + ", extractor fallback";
                demux(s);
                return;
            }
            if (alive(g)) fail(g, "avformat "
                    + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? ""
                            : ": " + t.getMessage()));
        } finally {
            s.demuxDone = true;
            if (demux != null) demux.close();
        }
    }
    private void demux(Session s) {
        final int g = s.gen;
        SampleQueue vq = s.vq;
        SampleQueue aq = s.aq;
        MediaExtractor ex = new MediaExtractor();
        s.closeHook = () -> {
            try { ex.release(); }
            catch (Throwable ignored) { }
        };
        try {
            Map<String, String> headers = new HashMap<>();
            if (!ua.isEmpty()) headers.put("User-Agent", ua);
            if (!referer.isEmpty())
                headers.put("Referer", referer);
            ex.setDataSource(s.url, headers);
            int vt = -1, at = -1, tt = -1, nv = 0, na = 0;
            int bestA = Integer.MIN_VALUE;
            int bestT = Integer.MIN_VALUE;
            java.util.ArrayList<String> aLab =
                    new java.util.ArrayList<>();
            java.util.ArrayList<Integer> aIds =
                    new java.util.ArrayList<>();
            java.util.ArrayList<String> tLab =
                    new java.util.ArrayList<>();
            java.util.ArrayList<Integer> tIds =
                    new java.util.ArrayList<>();
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (alive(g) && f.containsKey(
                        MediaFormat.KEY_DURATION))
                    durationMs = Math.max(durationMs,
                            f.getLong(MediaFormat
                                    .KEY_DURATION) / 1000);
                if (mime.startsWith("video/")) {
                    nv++;
                    if (vt < 0) {
                        vt = i; s.vFormat = f;
                        if (alive(s.gen)) {
                            vMime = mime;
                            if (f.containsKey(
                                    MediaFormat
                                            .KEY_WIDTH))
                                videoW = f.getInteger(
                                        MediaFormat
                                                .KEY_WIDTH);
                            if (f.containsKey(
                                    MediaFormat
                                            .KEY_HEIGHT))
                                videoH = f.getInteger(
                                        MediaFormat
                                                .KEY_HEIGHT);
                        }
                    }
                } else if (mime.startsWith("audio/")) {
                    na++;
                    String lang = f.containsKey("language")
                            ? f.getString("language") : "";
                    int ch = f.containsKey(
                            MediaFormat.KEY_CHANNEL_COUNT)
                            ? f.getInteger(MediaFormat
                                    .KEY_CHANNEL_COUNT) : 0;
                    aLab.add(mime + (lang == null
                            || lang.isEmpty() ? ""
                            : " " + lang)
                            + (ch > 0 ? " " + ch + "ch" : ""));
                    aIds.add(i);
                    boolean def = f.containsKey(
                            "is-default")
                            && f.getInteger(
                                    "is-default") != 0;
                    int score = i == chosenAudio
                            ? Integer.MAX_VALUE
                            : trackScore(lang, def, ch,
                                    audioLang);
                    if (score > bestA) {
                        bestA = score;
                        at = i; s.aFormat = f;
                        if (alive(s.gen)) aMime = mime;
                    }
                } else if (mime.startsWith("text/")
                        || mime.contains("subtitle")
                        || mime.contains("ttml")
                        || mime.contains("vtt")
                        || mime.contains("subrip")) {
                    String lang = f.containsKey("language")
                            ? f.getString("language") : "";
                    tLab.add(mime + (lang == null
                            || lang.isEmpty() ? ""
                            : " " + lang));
                    tIds.add(i);
                    int score = i == chosenText
                            ? Integer.MAX_VALUE
                            : trackScore(lang, false, 0,
                                    textLang);
                    if (score > bestT) {
                        bestT = score; tt = i;
                    }
                }
            }
            if (vt < 0 && at < 0) {
                fail(g, "no playable track");
                return;
            }
            s.noVideo = vt < 0;
            s.noAudio = at < 0;
            s.tracksKnown = true;
            if (alive(s.gen)) { tracksV = nv; tracksA = na; }
            if (alive(s.gen)) {
                audioLabels = aLab.toArray(new String[0]);
                textLabels = tLab.toArray(new String[0]);
                audioIdx = new int[aIds.size()];
                for (int i = 0; i < aIds.size(); i++)
                    audioIdx[i] = aIds.get(i);
                textIdx = new int[tIds.size()];
                for (int i = 0; i < tIds.size(); i++)
                    textIdx[i] = tIds.get(i);
                if (at >= 0) chosenAudio = at;
                if (tt >= 0 && chosenText != -1)
                    chosenText = tt;
            }
            if (vt >= 0) ex.selectTrack(vt);
            if (at >= 0) ex.selectTrack(at);
            if (tt >= 0 && chosenText >= 0)
                ex.selectTrack(tt);
            if (!live && s.startPosMs > 0)
                ex.seekTo(s.startPosMs * 1000,
                        MediaExtractor
                                .SEEK_TO_PREVIOUS_SYNC);
            if (alive(s.gen)) ui.post(this::notifyGui);
            s.demuxReady = true;
            byte[] buf = new byte[1024 * 1024];
            while (alive(g)) {
                int trackIdx = ex.getSampleTrackIndex();
                if (trackIdx < 0) break;
                long size = ex.getSampleSize();
                if (size <= 0) { ex.advance(); continue; }
                long pts = ex.getSampleTime();
                // v236 pre-seek audio/text drop
                // before read/copy/decode.
                if (trackIdx != vt && StartLogic
                        .seekDropPreTarget(pts,
                                s.startPosMs)) {
                    ex.advance(); continue;
                }
                if (size > buf.length)
                    buf = new byte[(int) size];
                int n = ex.readSampleData(
                        ByteBuffer.wrap(buf), 0);
                if (n <= 0) { ex.advance(); continue; }
                int sflags = ex.getSampleFlags();
                boolean key = (sflags
                        & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                byte[] copy = new byte[n];
                System.arraycopy(buf, 0, copy, 0, n);
                if (!alive(g)) break;
                int cflags = 0; // extractor hides
                // codec-config flag; csd is in format
                Sample sm = new Sample(copy, pts, key,
                        cflags);
                s.noteIn(normPts(s, pts));
                boolean isV = trackIdx == vt;
                boolean isT = trackIdx == tt;
                if (isV) inV++; else if (!isT) inA++;
                SampleQueue q =
                        isV ? vq : isT ? s.tq : aq;
                putSample(s, q, sm,
                        isV ? VQ_BYTES : AQ_BYTES);
                if (alive(s.gen)) {
                    queueV = vq.size();
                    queueA = aq.size();
                }
                ex.advance();
            }
        } catch (Throwable t) {
            fail(g, t.getClass().getSimpleName()
                    + (t.getMessage() == null ? ""
                            : ": " + t.getMessage()));
        } finally {
            s.demuxDone = true;
            try { ex.release(); } catch (Throwable ignored) { }
        }
    }
    private static boolean isSwCodec(MediaCodecInfo info) {
        String n = info.getName().toLowerCase(Locale.US);
        if (n.startsWith("c2.android")
                || n.startsWith("omx.google")) return true;
        if (android.os.Build.VERSION.SDK_INT >= 29) try {
            return !info.isHardwareAccelerated();
        } catch (Throwable ignored) { }
        return false;
    }
    // v237: MediaCodecList enumeration every
    // seek restart cost on cheap boxes; cache
    // chosen codec name per mime+SW/HW.
    private static final java.util.Map<String,
            String> codecNameCache =
            new java.util.HashMap<>();
    private MediaCodec createVideoCodec(Session s,
            String mime)
            throws Exception {
        String cacheKey = mime + "|" + s.wantSw;
        String cached;
        synchronized (codecNameCache) {
            cached = codecNameCache.get(cacheKey);
        }
        if (cached != null && !cached.isEmpty()) {
            if (alive(s.gen)) vCodec = cached;
            return MediaCodec.createByCodecName(
                    cached);
        }
        String fallbackName = "";
        MediaCodecList list = new MediaCodecList(
                MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : list.getCodecInfos()) {
            if (info.isEncoder()) continue;
            boolean supports = false;
            for (String t : info.getSupportedTypes())
                if (mime.equalsIgnoreCase(t)) supports = true;
            if (!supports) continue;
            if (isSwCodec(info) == s.wantSw) {
                if (alive(s.gen))
                    vCodec = info.getName();
                synchronized (codecNameCache) {
                    codecNameCache.put(cacheKey,
                            info.getName());
                }
                return MediaCodec.createByCodecName(
                        info.getName());
            }
            if (fallbackName.isEmpty())
                fallbackName = info.getName();
        }
        if (!fallbackName.isEmpty()) {
            if (alive(s.gen)) vCodec = fallbackName
                    + " (fallback)";
            return MediaCodec.createByCodecName(fallbackName);
        }
        if (alive(s.gen)) vCodec = "platform";
        return MediaCodec.createDecoderByType(mime);
    }
    private long normPts(Session s, long ptsUs) {
        if (live || s.tsMode) {
            // PTS 0 = PES carried no PTS (emitPes
            // fallback), never the norm base: base 0
            // made real PTS ~1024s ahead, feed-ahead
            // blocked video forever, sound only
            // (Ahmed v229 Buffered1024.4 fed0).
            if (ptsUs <= 0) return 0;
            if (s.firstPtsUs == Long.MIN_VALUE)
                s.firstPtsUs = ptsUs;
            // Signed (v232): clamping at 0 shifted
            // the earlier-starting track late by
            // the first A/V PTS difference, all
            // codecs, drift-blind (labels clamped
            // everywhere). Earlier track = negative
            // labels, clock anchors at head.
            return StartLogic.syncNormPtsUs(
                    s.firstPtsUs, ptsUs);
        }
        return Math.max(0, ptsUs);
    }
    private void ensureClock(Session s, long ptsUs) {
        if (!alive(s.gen)) return;
        if (!clockStarted) {
            anchorClockStart(s, normPts(s, ptsUs));
            state = "Playing";
            ui.post(this::notifyGui);
        }
    }
    private void videoLoop(Session s) {
        if (videoStage >= 2) {
            videoLoopFfmpeg(s);
            return;
        }
        final int g = s.gen;
        SampleQueue vq = s.vq;
        MediaCodec codec = null;
        try {
            while (alive(g) && (s.vFormat == null
                    || !s.tracksKnown)
                    && !s.demuxDone && !s.noVideo)
                Thread.sleep(20);
            MediaFormat vf = s.vFormat;
            if (!alive(g) || vf == null) {
                if (alive(g) && !s.noVideo
                        && s.demuxDone)
                    fail(g, "no video format");
                return;
            }
            String vm = vf.getString(MediaFormat.KEY_MIME);
            if (vm == null) vm = vMime;
            MediaCodec.BufferInfo info =
                    new MediaCodec.BufferInfo();
            boolean eos = false;
            Sample pending = null;
            boolean gated = false, needKey = false;
            int appliedGen = -1;
            int recoversSinceRender = 0;
            while (alive(g)) {
              try {
                if (paused) { Thread.sleep(50); continue; }
                // v240 surface lifecycle, video thread
                // only: detached/invalid = hold (no feed,
                // no dequeue, no verdict), queue/demux/
                // audio keep session; valid + codec =
                // setOutputSurface here, never UI thread;
                // swap IllegalState = recreate below.
                Surface sf = surface;
                int sg = surfaceGen;
                if (sf == null || !sf.isValid()) {
                    if (appliedGen != sg) {
                        appliedGen = sg;
                        surfaceState = "detached";
                    }
                    queueV = vq.size();
                    Thread.sleep(20);
                    continue;
                }
                if (codec == null) {
                    try {
                        codec = createVideoCodec(s, vm);
                        codec.configure(vf, sf, null, 0);
                        codec.start();
                    } catch (Throwable first) {
                        if (codec != null) try {
                            codec.release();
                        } catch (Throwable ignored) { }
                        codec = null;
                        if (alive(g) && videoStage < 2
                                && !needKey) {
                            // Missing/unsupported HW/SW:
                            // next stage, same position.
                            ui.post(() -> advanceVideoStage(
                                    "codec " + first.getClass()
                                            .getSimpleName()));
                            return;
                        }
                        throw first;
                    }
                    if (!alive(g)) return;
                    videoCodec = codec;
                    appliedGen = sg;
                    surfaceState = needKey
                            ? "recreated" : "bound";
                    if (!gated) {
                        // LoadControl gate: small (fast
                        // start), demuxDone opens at once.
                        // Recreate skips gate: bank/clock/
                        // audio already running.
                        long gateUs = StartLogic.egyGateUs(
                                live, s.startPosMs);
                        long gateWait0 =
                                System.currentTimeMillis();
                        while (alive(g)
                                && !StartLogic.egyGateOpen(
                                s.bufferedUs(), gateUs,
                                s.demuxDone,
                                System.currentTimeMillis()
                                        - gateWait0,
                                s.vq.size() + s.aq.size(),
                                StartLogic.egyGateWaitMs(
                                        live, s.startPosMs)))
                            Thread.sleep(20);
                        openGate(s);
                        gated = true;
                    }
                } else if (appliedGen != sg) {
                    if (android.os.Build.VERSION.SDK_INT
                            < 23)
                        throw new IllegalStateException(
                                "setOutputSurface API<23");
                    codec.setOutputSurface(sf);
                    appliedGen = sg;
                    surfaceState = "swap-ok";
                }
                // Feed every sample the codec accepts;
                // retain (never drop) when input busy:
                // dropping a keyframe blacked v213.
                // v238 batch feed: one sample per loop
                // with poll5+input5+output5ms blocking
                // capped feed ~66fps best, HW pipeline
                // starved at 50fps live (queueV2,
                // late281, fps73.9 burst catch-up).
                // Feed up to 4 while inputs free, then
                // drain output; feed-ahead unchanged.
                for (int batch = 0; batch < 4;
                        batch++) {
                if (pending == null) {
                    pending = batch == 0
                            ? vq.poll(5,
                                    TimeUnit.MILLISECONDS)
                            : vq.poll();
                    if (pending != null) {
                        s.noteOut(normPts(s,
                                pending.ptsUs));
                        if (firstVideoPtsUs == Long.MIN_VALUE)
                            firstVideoPtsUs = normPts(s,
                                    pending.ptsUs);
                    }
                }
                if (pending != null && needKey) {
                    // Fresh codec after surface recover:
                    // decode only from keyframe (csd in
                    // configure), drop mid-GOP queued.
                    if (!pending.key) {
                        dropped++; pending = null;
                        continue;
                    }
                    needKey = false;
                }
                if (pending != null && clockStarted
                        && StartLogic.egyFeedRebase(live,
                                rendered,
                                normPts(s, pending.ptsUs),
                                posMs() * 1000,
                                vq.size())) {
                    shiftPtsBase(s, normPts(s,
                            pending.ptsUs));
                    error = "DECIDED signal=pts-base"
                            + " running=true shift"
                            + " norm base to clock";
                }
                if (pending == null) break;
                // v239 live-edge: pending far late
                // + banked queue, drop to keyframe,
                // flush old pipeline, never hang.
                if (clockStarted && rendered > 0
                        && StartLogic.egyLiveEdgeDrop(
                                live,
                                normPts(s, pending.ptsUs),
                                posMs() * 1000,
                                vq.size(),
                                lastRenderWallMs > 0
                                        ? System
                                        .currentTimeMillis()
                                        - lastRenderWallMs
                                        : Long.MAX_VALUE)) {
                    pending = dropToLiveEdge(s, pending);
                    try { codec.flush(); }
                    catch (Throwable ignored) { }
                    if (pending == null) break;
                }
                if (StartLogic.syncFeedAheadOk(
                                normPts(s, pending.ptsUs),
                                posMs() * 1000,
                                clockStarted)) {
                    int in = codec.dequeueInputBuffer(
                            batch == 0 ? 5000 : 0);
                    if (in >= 0) {
                        ByteBuffer ib =
                                codec.getInputBuffer(in);
                        if (pending.data.length
                                > ib.capacity()) {
                            dropped++;
                            codec.queueInputBuffer(in, 0, 0,
                                    normPts(s, pending.ptsUs),
                                    0);
                        } else {
                            ib.clear();
                            ib.put(pending.data);
                            codec.queueInputBuffer(in, 0,
                                    pending.data.length,
                                    normPts(s, pending.ptsUs),
                                    pending.flags);
                            if (fedV == 0)
                                fedSinceMs = System
                                        .currentTimeMillis();
                            fedV++;
                        }
                        pending = null;
                    } else break;
                } else break;
                }
                if (pending == null && s.demuxDone
                        && vq.isEmpty() && !eos) {
                    int in = codec.dequeueInputBuffer(5000);
                    if (in >= 0) {
                        codec.queueInputBuffer(in, 0, 0, 0,
                                MediaCodec
                                        .BUFFER_FLAG_END_OF_STREAM);
                        eos = true;
                    }
                }
                if (alive(s.gen)) queueV = vq.size();
                int out;
                while ((out = codec.dequeueOutputBuffer(
                        info, 5000)) >= 0) {
                    if (!alive(g)) {
                        codec.releaseOutputBuffer(
                                out, false);
                        break;
                    }
                    if ((info.flags & MediaCodec
                            .BUFFER_FLAG_CODEC_CONFIG) != 0
                            || info.size <= 0) {
                        codec.releaseOutputBuffer(out, false);
                        continue;
                    }
                    decodedV++;
                    if (!live && s.startPosMs > 0
                            && info.presentationTimeUs
                                    < s.startPosMs * 1000
                                            - 50000) {
                        // Decode from keyframe, drop
                        // until seek target (exact
                        // seek, voice/picture sync).
                        codec.releaseOutputBuffer(
                                out, false);
                        continue;
                    }
                    if (!clockStarted)
                        anchorClockStart(s,
                                info.presentationTimeUs);
                    state = "Playing";
                    everRendered = true;
                    noteSeekProof();
                    long posUs = posMs() * 1000;
                    // Interlaced SD (736x576 photo):
                    // rendered ~2x fed, decoder outputs
                    // each field; duplicate PTS fields
                    // presented on one vsync = judder.
                    // Second field schedules half a
                    // frame interval later (25i -> 50p
                    // cadence, AFR 50Hz then smooth).
                    long schedPtsUs =
                            info.presentationTimeUs;
                    if (schedPtsUs == lastSchedPtsUs
                            && measuredFps > 0) {
                        dupFieldFrames++;
                        schedPtsUs += (long)
                                (500000 / measuredFps);
                    }
                    lastSchedPtsUs =
                            info.presentationTimeUs;
                    long lateUs = posUs - schedPtsUs;
                    if (rendered > 0
                            && StartLogic.egyLateResync(
                                    live, lateUs,
                                    consecLateDrops,
                                    lastDriftUs,
                                    track != null
                                    && trackEncoding == 0,
                                    vq.size())) {
                        // Stall/audio-death recovery:
                        // resync clock to frame (live
                        // edge) instead of dropping
                        // hundreds of frames in cascade.
                        rebaseClock(schedPtsUs);
                        lateUs = 0;
                        error = "DECIDED signal="
                                + "video-render running=true"
                                + " late resync clock";
                    }
                    noteRender(schedPtsUs, lateUs);
                    Surface sfNow = surface;
                    if (sfNow == null || !sfNow.isValid()) {
                        // Surface swap preview/fullscreen:
                        // drop frame, never fail decoder.
                        codec.releaseOutputBuffer(out, false);
                    } else if (StartLogic
                            .egyDropLateFrame(lateUs,
                                    queueV,
                                    consecLateDrops)) {
                        dropped++; consecLateDrops++;
                        codec.releaseOutputBuffer(out, false);
                    } else if (lateUs < -5000) {
                        // Schedule presentation at the
                        // exact due time, free the buffer
                        // at once. v225 released frames
                        // due within 30ms immediately and
                        // shifted scheduled frames 15ms
                        // early: vsync phase jumped frame
                        // to frame (judder, dropped 0).
                        long whenNs = System.nanoTime()
                                + (long) (-lateUs * 1000
                                        / (speed
                                        * clockSlew));
                        codec.releaseOutputBuffer(out,
                                whenNs);
                        rendered++; consecLateDrops = 0;
                        recoversSinceRender = 0;
                        lastRenderWallMs = System
                                .currentTimeMillis();
                        stageFails = 0;
                        if (videoStage == 0)
                            hwProven = true;
                    } else {
                        codec.releaseOutputBuffer(out, true);
                        rendered++; consecLateDrops = 0;
                        recoversSinceRender = 0;
                        lastRenderWallMs = System
                                .currentTimeMillis();
                        stageFails = 0;
                        if (videoStage == 0)
                            hwProven = true;
                    }
                    if ((info.flags & MediaCodec
                            .BUFFER_FLAG_END_OF_STREAM) != 0) {
                        state = "Ended";
                        ui.post(this::notifyGui);
                    }
                }
                if (out == MediaCodec
                        .INFO_OUTPUT_FORMAT_CHANGED
                        && alive(g)) {
                    MediaFormat f = codec.getOutputFormat();
                    if (f.containsKey(MediaFormat.KEY_WIDTH))
                        videoW = f.getInteger(
                                MediaFormat.KEY_WIDTH);
                    if (f.containsKey(MediaFormat.KEY_HEIGHT))
                        videoH = f.getInteger(
                                MediaFormat.KEY_HEIGHT);
                    ui.post(this::notifyGui);
                }
              } catch (IllegalStateException ise) {
                // v240: codec IllegalState on surface
                // swap/destroy (OMX HEVC) must not kill
                // video loop while demux/audio run
                // (queue165 black, drift-2512). Valid
                // surface = recreate same stage/session,
                // needKey drop, clock/audio untouched,
                // live-edge drop then trims banked queue.
                // Invalid = wait for next surface.
                // Cap consecutive recovers: dead codec
                // still ladders via outer catch.
                if (!alive(g)) break;
                Surface sfNow2 = surface;
                boolean sfValid = sfNow2 != null
                        && sfNow2.isValid();
                if (!sfValid) {
                    appliedGen = surfaceGen;
                    surfaceState = "detached";
                    Thread.sleep(20);
                    continue;
                }
                if (!StartLogic.egySurfaceRecover(true,
                        true, rendered,
                        recoversSinceRender))
                    throw ise;
                recoversSinceRender++;
                surfaceRecovers++;
                surfaceState = "recover";
                error = "DECIDED signal=surface-swap"
                        + " running=true codec"
                        + " IllegalState recreate same"
                        + " stage queue " + vq.size();
                if (videoCodec == codec)
                    videoCodec = null;
                if (codec != null) {
                    try { codec.stop(); }
                    catch (Throwable ignored) { }
                    try { codec.release(); }
                    catch (Throwable ignored) { }
                    codec = null;
                }
                appliedGen = -1;
                needKey = true;
                eos = false;
              }
            }
        } catch (Throwable t) {
            if (alive(s.gen) && videoStage < 2
                    && rendered == 0) {
                ui.post(() -> advanceVideoStage(
                        "video error"));
            } else if (alive(s.gen)) fail(g, "video "
                    + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? ""
                            : ": " + t.getMessage()));
        } finally {
            if (videoCodec == codec) videoCodec = null;
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); }
                catch (Throwable ignored) { }
            }
        }
    }

    /** FFmpeg SW video fallback loop: same queue,
     *  gate, clock sync and counters as MediaCodec
     *  path. Drop late frames to keep sync; no 4K
     *  realtime claim. */
    private void videoLoopFfmpeg(Session s) {
        final int g = s.gen;
        FfmpegVideo ff = new FfmpegVideo();
        try {
            while (alive(g) && (s.vFormat == null
                    || !s.tracksKnown)
                    && !s.demuxDone && !s.noVideo)
                Thread.sleep(20);
            MediaFormat vf = s.vFormat;
            if (!alive(g) || vf == null) {
                if (alive(g) && !s.noVideo
                        && s.demuxDone)
                    fail(g, "no video format");
                return;
            }
            String vm = vf.getString(MediaFormat.KEY_MIME);
            if (vm == null) vm = vMime;
            byte[] extra = null;
            if (vf.containsKey("csd-0")) {
                ByteBuffer b = vf.getByteBuffer("csd-0");
                if (b != null) {
                    extra = new byte[b.remaining()];
                    b.duplicate().get(extra);
                }
            }
            if (!ff.init(vm, extra)) {
                if (alive(g)) {
                    vCodec = "FFmpeg unavailable";
                    error = "no FFmpeg video decoder for "
                            + vm;
                    state = "Error";
                    ui.post(this::notifyGui);
                }
                return;
            }
            if (alive(g)) {
                vCodec = ff.codecName();
                wantSw = true;
                ui.post(this::notifyGui);
            }
            long gateUs = StartLogic.egyGateUs(
                    live, s.startPosMs);
            long gateWait0 = System.currentTimeMillis();
            while (alive(g) && !StartLogic.egyGateOpen(
                    s.bufferedUs(), gateUs, s.demuxDone,
                    System.currentTimeMillis() - gateWait0,
                    s.vq.size() + s.aq.size(),
                    StartLogic.egyGateWaitMs(live,
                            s.startPosMs)))
                Thread.sleep(20);
            openGate(s);
            while (alive(g)) {
                if (paused) { Thread.sleep(50); continue; }
                Sample sm = s.vq.poll(20,
                        TimeUnit.MILLISECONDS);
                if (sm == null) {
                    if (s.demuxDone && s.vq.isEmpty()) {
                        int d = ff.drain();
                        if (d == 1) {
                            renderFfmpegFrame(s, ff);
                            continue;
                        }
                        state = "Ended";
                        ui.post(this::notifyGui);
                        return;
                    }
                    continue;
                }
                if (clockStarted && rendered > 0
                        && StartLogic.egyLiveEdgeDrop(
                                live, normPts(s, sm.ptsUs),
                                posMs() * 1000,
                                s.vq.size(),
                                lastRenderWallMs > 0
                                        ? System
                                        .currentTimeMillis()
                                        - lastRenderWallMs
                                        : Long.MAX_VALUE)) {
                    sm = dropToLiveEdge(s, sm);
                    if (sm == null) continue;
                }
                s.noteOut(normPts(s, sm.ptsUs));
                if (firstVideoPtsUs == Long.MIN_VALUE)
                    firstVideoPtsUs =
                            normPts(s, sm.ptsUs);
                if (fedV == 0)
                    fedSinceMs = System
                            .currentTimeMillis();
                fedV++;
                int r = ff.decode(sm.data,
                        normPts(s, sm.ptsUs));
                if (r == 1) decodedV++;
                if (r == 1) renderFfmpegFrame(s, ff);
                // Drain B-frame reorder output.
                while (alive(g) && ff.drain() == 1)
                    renderFfmpegFrame(s, ff);
                if (alive(g)) queueV = s.vq.size();
            }
        } catch (Throwable t) {
            if (alive(g)) fail(g, "FFmpeg video "
                    + t.getClass().getSimpleName());
        } finally {
            ff.release();
        }
    }
    private void renderFfmpegFrame(Session s,
            FfmpegVideo ff) {
        long ptsUs = ff.ptsUs();
        if (!live && s.startPosMs > 0
                && ptsUs < s.startPosMs * 1000 - 50000)
            return; // pre-seek frame
        if (ff.width() > 0) {
            videoW = ff.width();
            videoH = ff.height();
        }
        if (!clockStarted) anchorClockStart(s, ptsUs);
        if (StartLogic.egyFeedRebase(live, rendered,
                ptsUs, posMs() * 1000, s.vq.size())) {
            ptsUs -= shiftPtsBase(s, ptsUs);
            error = "DECIDED signal=pts-base"
                    + " running=true shift norm"
                    + " base to clock";
        }
        // Hold until due (v228: render-early when
        // >400ms ahead broke sync, picture ahead of
        // voice; blocking video thread is correct,
        // audio/demux have own threads/queues).
        // Sleep scaled by speed (2x slept double).
        while (alive(s.gen) && !paused && !buffering) {
            long waitUs = ptsUs - posMs() * 1000;
            if (waitUs <= 5000) break;
            try {
                // 8ms cap (v243): 50ms sleep overshoot
                // rendered FFmpeg frames late/judder.
                Thread.sleep(Math.max(1, Math.min(8,
                        (long) (waitUs / 1000 / speed))));
            } catch (Throwable ignored) { break; }
        }
        long lateUs = posMs() * 1000 - ptsUs;
        if (rendered > 0 && StartLogic.egyLateResync(
                live, lateUs, consecLateDrops,
                lastDriftUs, track != null
                && trackEncoding == 0,
                s.vq.size())) {
            rebaseClock(ptsUs);
            lateUs = 0;
            consecLateDrops = 0;
            error = "DECIDED signal=video-render"
                    + " running=true late resync clock";
        }
        noteRender(ptsUs, lateUs);
        if (rendered > 0 && StartLogic
                .egyDropLateFrame(lateUs, s.vq.size(),
                        consecLateDrops)) {
            dropped++; consecLateDrops++;
            return;
        }
        if (ff.render(surface)) {
            rendered++; consecLateDrops = 0;
            lastRenderWallMs =
                    System.currentTimeMillis();
            stageFails = 0;
            everRendered = true;
            state = "Playing";
            noteSeekProof();
        } else dropped++;
    }
    private void audioLoop(Session s) {
        final int g = s.gen;
        SampleQueue aq = s.aq;
        PlatformPcmDecoder decoder = null;
        FfmpegAudio ff = null;
        try {
            while (alive(g) && (s.aFormat == null
                    || !s.tracksKnown)
                    && !s.demuxDone && !s.noAudio)
                Thread.sleep(20);
            MediaFormat af = s.aFormat;
            if (!alive(g) || af == null) {
                if (alive(s.gen))
                    aCodec = s.noAudio
                            ? "no audio track" : "none";
                return;
            }
            String am = af.getString(MediaFormat.KEY_MIME);
            if (am == null) am = aMime;
            // Extractor/MKV AAC: AOT from csd-0 ASC
            // first 5 bits (SBR/PS priming size).
            if (aProfile < 0 && af.containsKey("csd-0")) {
                ByteBuffer cb = af.getByteBuffer("csd-0");
                if (cb != null && cb.remaining() > 0)
                    aProfile = (cb.duplicate().get(0)
                            & 0xff) >> 3;
            }
            byte[][] csds = new byte[3][];
            for (int i = 0; i < 3; i++)
                if (af.containsKey("csd-" + i)) {
                    ByteBuffer b = af.getByteBuffer(
                            "csd-" + i);
                    if (b != null) {
                        csds[i] = new byte[
                                b.remaining()];
                        b.duplicate().get(csds[i]);
                    }
                }
            // FFmpeg decoders inside EgyMayor (Ahmed
            // 2027-01-02): AC3/EAC3/DTS/TrueHD/MP2/
            // Vorbis/Opus/FLAC first, any codec with
            // no platform decoder, and silent-platform
            // rescue. AAC/MP3 platform first.
            // LATM (TS 0x11): platform c2 AAC with
            // placeholder format/no csd consumed
            // samples, PCM 0 (Ahmed v226, MP2 FFmpeg
            // sound ok same build). FFmpeg AAC
            // decodes LOAS/LATM directly.
            boolean wantFf = !forcePlatformAudio
                    && (forceFfmpegAudio || aLatm
                    || FfmpegAudio.preferFirst(am)
                    || !PlatformPcmDecoder
                            .available(am));
            if (wantFf) {
                String fc = FfmpegAudio
                        .codecForMime(am);
                byte[] extra = null;
                if (fc.equals("aac") || fc.equals("alac")
                        || fc.equals("flac")
                        || fc.equals("opus"))
                    extra = csds[0];
                int rawRate = af.containsKey(
                        MediaFormat.KEY_SAMPLE_RATE)
                        ? af.getInteger(MediaFormat
                                .KEY_SAMPLE_RATE) : 48000;
                int rawCh = af.containsKey(
                        MediaFormat.KEY_CHANNEL_COUNT)
                        ? af.getInteger(MediaFormat
                                .KEY_CHANNEL_COUNT) : 2;
                FfmpegAudio cand = new FfmpegAudio();
                if (cand.init(am, extra, rawRate, rawCh))
                    ff = cand;
                else if (alive(s.gen) && !FfmpegAudio
                        .available())
                    error = "FFmpeg load failed: "
                            + FfmpegAudio.loadError();
            }
            ffmpegAudioActive = ff != null;
            if (ff == null
                    && !PlatformPcmDecoder.available(am)) {
                int enc = FfmpegDemux
                        .passthroughEncoding(am);
                if (enc != 0) {
                    passthroughLoop(s, af, am, enc);
                    return;
                }
                if (alive(s.gen)) {
                    aCodec = "no decoder";
                    error = "no audio decoder for " + am;
                }
                return;
            }
            if (ff == null)
                decoder = new PlatformPcmDecoder(am, csds);
            else if (alive(s.gen)) {
                aCodec = ff.codecName();
                ui.post(this::notifyGui);
            }
            // Same LoadControl gate as video (audio-only
            // opens its own gate).
            if (s.noVideo) {
                long gateUs = StartLogic.egyGateUs(
                    live, s.startPosMs);
                long gateWait0 =
                        System.currentTimeMillis();
                while (alive(g) && !StartLogic
                        .egyGateOpen(s.bufferedUs(),
                                gateUs, s.demuxDone,
                                System.currentTimeMillis()
                                        - gateWait0,
                                s.vq.size()
                                        + s.aq.size(),
                                StartLogic
                                        .egyGateWaitMs(
                                                live,
                                                s.startPosMs)))
                    Thread.sleep(20);
                openGate(s);
            } else while (alive(g) && !s.gateOpen
                    && !s.demuxDone)
                Thread.sleep(20);
            List<PlatformPcmDecoder.Pcm> out =
                    new ArrayList<>();
            while (alive(g)) {
                if (paused) { Thread.sleep(50); continue; }
                Sample sm = aq.poll(20,
                        TimeUnit.MILLISECONDS);
                if (sm != null && StartLogic
                        .seekDropPreTarget(
                                normPts(s, sm.ptsUs),
                                s.startPosMs)) {
                    sm = null; // pre-seek, no decode
                }
                if (sm != null) {
                    s.noteOut(normPts(s, sm.ptsUs));
                    if (firstAudioPtsUs == Long.MIN_VALUE)
                        firstAudioPtsUs =
                                normPts(s, sm.ptsUs);
                    if (s.noVideo)
                        ensureClock(s, sm.ptsUs);
                    audioPtsUs = normPts(s, sm.ptsUs);
                    if (audioFed == 0)
                        audioFedSinceMs =
                                System.currentTimeMillis();
                    audioFed++;
                    if (ff != null) {
                        PlatformPcmDecoder.Pcm pcm =
                                ff.decode(sm.data,
                                        audioPtsUs);
                        if (pcm != null) out.add(pcm);
                        else if (ff.lastRc() < 0
                                && alive(s.gen))
                            audioDecodeErrors++;
                    } else decoder.decodePipelined(
                            sm.data, 0, sm.data.length,
                            audioPtsUs, out);
                } else if (s.demuxDone && aq.isEmpty()) {
                    if (ff == null) {
                        decoder.pump(out, 50000);
                        if (out.isEmpty()) break;
                    } else break;
                } else if (ff == null)
                    decoder.pump(out, 0);
                if (alive(s.gen)) {
                    queueA = aq.size();
                    aCodec = ff != null ? ff.codecName()
                            : decoder.codecName();
                }
                for (PlatformPcmDecoder.Pcm pcm : out) {
                    try {
                        writePcm(g, pcm);
                    } catch (Throwable t) {
                        // Audio loop must never die on
                        // one bad frame/track config:
                        // release track, next PCM
                        // recreates it, queue drains.
                        audioRecoveries++;
                        error = "audio "
                                + t.getClass()
                                        .getSimpleName()
                                + (t.getMessage() == null
                                        ? "" : ": "
                                                + t.getMessage())
                                + " DECIDED signal="
                                + "audio-loop running=true"
                                + " rate=" + pcm.sampleRate
                                + " ch=" + pcm.channels
                                + " bytes="
                                + pcm.data.length
                                + " recoveries="
                                + audioRecoveries;
                        releaseTrack();
                    }
                }
                out.clear();
                // FFmpeg no-output rescue: fed many,
                // PCM 0 (LATM LOAS fed to aac decoder
                // v227). Switch same track platform
                // (raw AAC + csd-0 now), DECIDED.
                if (ff != null && !forcePlatformAudio
                        && audioFed >= 150
                        && pcmBytes == 0
                        && System.currentTimeMillis()
                                - audioFedSinceMs > 4000
                        && PlatformPcmDecoder
                                .available(am)) {
                    forcePlatformAudio = true;
                    forceFfmpegAudio = false;
                    error = "DECIDED signal=audio-fed"
                            + " running=true audioFed="
                            + audioFed + " pcmBytes=0"
                            + " audioDecodeErrors="
                            + audioDecodeErrors
                            + " mime=" + am
                            + " FFmpeg silent, platform";
                    long at = posMs();
                    ui.post(() -> restartAt(at));
                    return;
                }
                // No-output silent rescue: decoder
                // consumed samples, PCM bytes 0.
                // Old rescue needed pcmDurUs>4s, which
                // never accrues with zero output.
                if (ff == null && !forceFfmpegAudio
                        && !forcePlatformAudio
                        && audioFed >= 150
                        && pcmBytes == 0
                        && System.currentTimeMillis()
                                - audioFedSinceMs > 4000
                        && FfmpegAudio.available()
                        && !FfmpegAudio.codecForMime(am)
                                .isEmpty()) {
                    forceFfmpegAudio = true;
                    error = "DECIDED signal=audio-fed"
                            + " running=true audioFed="
                            + audioFed + " pcmBytes=0"
                            + " pcmPeak=" + pcmPeak
                            + " mime=" + am
                            + " silent decoder, FFmpeg";
                    long at = posMs();
                    ui.post(() -> restartAt(at));
                    return;
                }
            }
            if (alive(g) && s.noVideo && s.demuxDone) {
                state = "Ended";
                ui.post(this::notifyGui);
            }
        } catch (Throwable t) {
            if (alive(s.gen)) fail(g, "audio "
                    + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? ""
                            : ": " + t.getMessage())
                    + " DECIDED signal=audio-loop"
                    + " running=true mime=" + aMime
                    + " queueA=" + aq.size());
        } finally {
            if (decoder != null) decoder.release();
            if (ff != null) ff.release();
        }
    }
    /** No platform decoder (AC3/EAC3/DTS/TrueHD on
     *  H_BOX): raw frames to AudioTrack passthrough,
     *  TV/AVR decodes over HDMI (Exo way). Same
     *  gate + hold-until-due clock as PCM. Honest
     *  limits: sink without the codec stays silent,
     *  normalize/boost cannot apply, speed != 1
     *  drifts (bitstream is realtime). */
    private void passthroughLoop(Session s,
            MediaFormat af, String am, int enc) {
        final int g = s.gen;
        int rate = af.containsKey(
                MediaFormat.KEY_SAMPLE_RATE)
                ? af.getInteger(
                        MediaFormat.KEY_SAMPLE_RATE)
                : 48000;
        int ch = af.containsKey(
                MediaFormat.KEY_CHANNEL_COUNT)
                ? af.getInteger(
                        MediaFormat.KEY_CHANNEL_COUNT)
                : 6;
        if (rate <= 0) rate = 48000;
        int[] masks = ch >= 6
                ? new int[]{
                        AudioFormat.CHANNEL_OUT_5POINT1,
                        AudioFormat.CHANNEL_OUT_STEREO}
                : new int[]{
                        AudioFormat.CHANNEL_OUT_STEREO};
        AudioTrack t = null;
        for (int mask : masks) {
            int min = AudioTrack.getMinBufferSize(
                    rate, mask, enc);
            if (min <= 0) continue;
            try {
                t = new AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        rate, mask, enc,
                        Math.max(min, 65536),
                        AudioTrack.MODE_STREAM);
            } catch (Throwable ignored) { t = null; }
            if (t != null && t.getState()
                    == AudioTrack.STATE_INITIALIZED)
                break;
            if (t != null) {
                try { t.release(); }
                catch (Throwable ignored) { }
                t = null;
            }
        }
        if (t == null) {
            if (alive(g)) {
                aCodec = "no platform decoder";
                error = "no audio decoder for " + am
                        + " on this box, passthrough"
                        + " refused";
            }
            return;
        }
        releaseTrack();
        track = t;
        trackRate = rate;
        trackCh = ch;
        trackEncoding = enc;
        String name = am.substring(
                am.lastIndexOf('/') + 1)
                .toUpperCase(Locale.US);
        if (alive(g)) {
            aCodec = name + " passthrough TV";
            error = name + " passthrough to TV"
                    + " (no box decoder)";
            ui.post(this::notifyGui);
        }
        // Same LoadControl gate as PCM path.
        if (s.noVideo) {
            long gateUs = StartLogic.egyGateUs(
                    live, s.startPosMs);
            long gateWait0 = System.currentTimeMillis();
            while (alive(g) && !StartLogic.egyGateOpen(
                    s.bufferedUs(), gateUs, s.demuxDone,
                    System.currentTimeMillis() - gateWait0,
                    s.vq.size() + s.aq.size(),
                    StartLogic.egyGateWaitMs(live,
                            s.startPosMs)))
                try { Thread.sleep(20); }
                catch (Throwable ignored) { return; }
            openGate(s);
        } else while (alive(g) && !s.gateOpen
                && !s.demuxDone)
            try { Thread.sleep(20); }
            catch (Throwable ignored) { return; }
        if (!paused) try { t.play(); }
                catch (Throwable ignored) { }
        while (alive(g)) {
            if (paused) {
                try { Thread.sleep(50); }
                catch (Throwable ignored) { return; }
                continue;
            }
            Sample sm;
            try {
                sm = s.aq.poll(20,
                        TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) { return; }
            if (sm == null) {
                if (s.demuxDone && s.aq.isEmpty())
                    break;
                continue;
            }
            long ptsUs = normPts(s, sm.ptsUs);
            s.noteOut(ptsUs);
            if (s.noVideo) ensureClock(s, sm.ptsUs);
            audioPtsUs = ptsUs;
            if (!live && s.startPosMs > 0
                    && ptsUs < s.startPosMs * 1000
                            - 50000)
                continue; // pre-seek frame
            while (alive(g) && !buffering && !paused
                    && (!clockStarted
                        || ptsUs > posMs() * 1000
                                + 40000)) {
                try { Thread.sleep(10); }
                catch (Throwable ignored) { return; }
            }
            if (!alive(g) || track != t) return;
            if (!paused && !buffering) try {
                if (t.getPlayState()
                        != AudioTrack.PLAYSTATE_PLAYING)
                    t.play();
            } catch (Throwable ignored) { }
            int w = 0;
            while (w < sm.data.length && alive(g)) {
                int n = t.write(sm.data, w,
                        sm.data.length - w);
                if (n <= 0) { w = n; break; }
                w += n;
            }
            if (w > 0) pcmBytes += w;
            else if (w < 0 && alive(g)) {
                error = name + " passthrough write"
                        + " error " + w;
                ui.post(this::notifyGui);
                return;
            }
            if (alive(g)) queueA = s.aq.size();
        }
    }
    private long trackQueuedFrames() {
        AudioTrack t = track;
        if (t == null || trackEncoding != 0
                || trackRate <= 0) return -1;
        try {
            long head = t.getPlaybackHeadPosition()
                    & 0xffffffffL;
            return Math.max(0,
                    trackWrittenFrames - head);
        } catch (Throwable ignored) { return -1; }
    }
    private void writePcm(int g,
            PlatformPcmDecoder.Pcm pcm) {
        if (!alive(g)) return;
        if (pcm.data.length == 0 || pcm.sampleRate <= 0)
            return;
        // AAC priming trim (v231, StartLogic
        // syncPrimingFrames): decoder emits priming
        // PCM before first AU content, voice content
        // late by priming while drift labels read
        // ~0 (Ahmed v230 drift -6/+11 audible off).
        // Trim on the PCM stream front, before
        // pre-seek discard (discarded chunks still
        // carry the shift), once per session: zap/
        // seek/rescue restart re-trims, preview
        // carry same session never re-trims, pause/
        // resume/track recreation never re-trims.
        {
            int frameBytes0 = 2
                    * Math.max(1, pcm.channels);
            int frames0 = pcm.data.length / frameBytes0;
            if (firstPcmFrames < 0) {
                firstPcmFrames = frames0;
                firstPcmPtsUs = pcm.ptsUs;
                int pk = 0;
                for (int i = 0; i + 1 < pcm.data.length;
                        i += 2) {
                    int a = Math.abs(sample16(
                            pcm.data, i));
                    if (a > pk) pk = a;
                }
                firstPcmPeak = pk;
            }
            if (primingTotalFrames < 0)
                primingTotalFrames = StartLogic
                        .syncPrimingFrames(aMime,
                                aProfile);
            if (primingTotalFrames > 0) {
                long seenBefore = pcmFramesSeen;
                pcmFramesSeen += frames0;
                long trimLeft = primingTotalFrames
                        - seenBefore;
                if (trimLeft > 0) {
                    int trim = (int) Math.min(
                            trimLeft, frames0);
                    if (trim >= frames0) return;
                    byte[] kept = new byte[
                            pcm.data.length
                                    - trim * frameBytes0];
                    System.arraycopy(pcm.data,
                            trim * frameBytes0, kept, 0,
                            kept.length);
                    // Kept content label: stream
                    // position minus priming shift.
                    long adjPts = firstPcmPtsUs
                            + (seenBefore + trim
                                    - primingTotalFrames)
                                    * 1000000L
                                    / pcm.sampleRate;
                    pcm = new PlatformPcmDecoder.Pcm(
                            kept, pcm.sampleRate,
                            pcm.channels, adjPts);
                } else {
                    // Every later chunk: codec label
                    // is content + priming shift, so
                    // label by content position or the
                    // hold re-delays voice by priming
                    // after one buffer underrun.
                    long adjPts = firstPcmPtsUs
                            + (seenBefore
                                    - primingTotalFrames)
                                    * 1000000L
                                    / pcm.sampleRate;
                    if (Math.abs(adjPts - pcm.ptsUs)
                            < 500000
                            && adjPts != pcm.ptsUs)
                        pcm = new PlatformPcmDecoder
                                .Pcm(pcm.data,
                                        pcm.sampleRate,
                                        pcm.channels,
                                        adjPts);
                }
            } else pcmFramesSeen += frames0;
        }
        Session ss = session;
        if (!live && ss != null && ss.startPosMs > 0
                && pcm.ptsUs < ss.startPosMs * 1000
                        - 50000)
            return; // pre-seek audio, decoder primed
        // Voice sync: hold PCM until due on shared
        // clock, 40ms pre-roll only (250ms + audio-
        // master pos jumped picture ahead of voice).
        while (alive(g) && !buffering && !paused
                && (!clockStarted
                    || !StartLogic.audioHoldRelease(
                            pcm.ptsUs, posMs() * 1000,
                            trackQueuedFrames(),
                            trackRate))) {
            try { Thread.sleep(10); }
            catch (Throwable ignored) { return; }
        }
        if (!alive(g)) return;
        pcmDurUs += (long) pcm.data.length / 2
                / Math.max(1, pcm.channels)
                * 1000000L / pcm.sampleRate;
        // Silent-track rescue: 4s of PCM at peak<=2
        // with another audio track and no manual
        // pick = wrong track (MP4 A2 peak 1). Switch
        // to next untried track at same position.
        if (!ffmpegAudioActive && !forceFfmpegAudio
                && !forcePlatformAudio
                && pcmDurUs > 4000000 && pcmPeak <= 2
                && FfmpegAudio.available()
                && !FfmpegAudio.codecForMime(aMime)
                        .isEmpty()) {
            // Platform decoder claimed the codec but
            // PCM is silent: same track via FFmpeg
            // before blaming the track.
            forceFfmpegAudio = true;
            error = "DECIDED signal=pcm-peak running=true"
                    + " pcmDurUs=" + pcmDurUs
                    + " pcmPeak=" + pcmPeak
                    + " silent platform audio, FFmpeg";
            long at = posMs();
            ui.post(() -> restartAt(at));
            return;
        }
        if (!manualAudio && pcmDurUs > 4000000
                && pcmPeak <= 2
                && audioIdx.length > 1
                && !silentTried.contains(chosenAudio)) {
            silentTried.add(chosenAudio);
            int next = -1;
            for (int id : audioIdx)
                if (!silentTried.contains(id)) {
                    next = id; break;
                }
            if (next >= 0) {
                chosenAudio = next;
                error = "DECIDED signal=pcm-peak running=true"
                        + " pcmDurUs=" + pcmDurUs
                        + " pcmPeak=" + pcmPeak
                        + " silent audio track, switched";
                long at = posMs();
                ui.post(() -> restartAt(at));
                return;
            }
        }
        int ch = Math.max(1, Math.min(2, pcm.channels));
        if (track == null || trackRate != pcm.sampleRate
                || trackCh != ch
                || trackEncoding != 0) {
            releaseTrack();
            int mask = ch == 1
                    ? AudioFormat.CHANNEL_OUT_MONO
                    : AudioFormat.CHANNEL_OUT_STEREO;
            int rate = Math.max(8000, Math.min(
                    192000, pcm.sampleRate));
            int min = AudioTrack.getMinBufferSize(
                    rate, mask,
                    AudioFormat.ENCODING_PCM_16BIT);
            try {
                // Frame-aligned buffer + size ladder:
                // 22050Hz rate/2=11025 odd bytes threw
                // IllegalArgument every chunk (Quran).
                int buf = StartLogic
                        .audioTrackBufferBytes(rate, ch,
                                min);
                Throwable last = null;
                for (int mult : new int[]{1, 2, 4}) {
                    try {
                        track = new AudioTrack(
                                AudioManager.STREAM_MUSIC,
                                rate, mask,
                                AudioFormat
                                        .ENCODING_PCM_16BIT,
                                trackBufferBytes =
                                        buf * mult,
                                AudioTrack.MODE_STREAM);
                        if (track.getState()
                                == AudioTrack
                                        .STATE_INITIALIZED)
                            break;
                        releaseTrack();
                    } catch (Throwable t2) {
                        last = t2;
                        track = null;
                    }
                }
                if (track == null && last != null)
                    throw last;
            } catch (Throwable t) {
                // Never kill the audio loop on track
                // config: name signal/cause, drop PCM.
                error = "audio track "
                        + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? ""
                                : ": " + t.getMessage())
                        + " DECIDED signal=audiotrack"
                        + " running=true rate="
                        + pcm.sampleRate + " ch="
                        + pcm.channels;
                track = null;
                return;
            }
            if (track.getState()
                    != AudioTrack.STATE_INITIALIZED) {
                error = "audio track not initialized"
                        + " DECIDED signal=audiotrack"
                        + " running=true rate="
                        + pcm.sampleRate + " ch="
                        + pcm.channels;
                releaseTrack();
                return;
            }
            trackRate = pcm.sampleRate;
            trackCh = ch;
            trackWrittenFrames = 0;
            lastAudioHead = -1;
            audioBasePtsUs = pcm.ptsUs;
            applyTrackRate();
            try { track.setVolume(muted ? 0f : 1f); }
            catch (Throwable ignored) { }
            if (!paused) track.play();
        }
        byte[] data = pcm.data;
        int dataLen = data.length;
        if (pcm.channels > 2) {
            // Proper downmix: L/R + centre (dialogue)
            // + surrounds, never first-2-only (centre
            // loss = no voices on 5.1).
            int nch = pcm.channels;
            int frames = data.length / (2 * nch);
            if (downmixBuf == null
                    || downmixBuf.length < frames * 4)
                downmixBuf = new byte[frames * 4];
            byte[] stereo = downmixBuf;
            for (int f = 0; f < frames; f++) {
                int base = f * 2 * nch;
                // No per-frame allocation: int[] here
                // churned GC on low-RAM box, audio
                // clock lagged, video scheduled late
                // (slow motion, sound ok).
                int v0 = sample16(data, base);
                int v1 = sample16(data, base + 2);
                int centre = nch > 2
                        ? sample16(data, base + 4) : 0;
                int sl = nch > 4
                        ? sample16(data, base + 8) : 0;
                int sr = nch > 5
                        ? sample16(data, base + 10) : sl;
                int l = v0 + centre * 7 / 10 + sl / 2;
                int r = v1 + centre * 7 / 10 + sr / 2;
                l = Math.max(-32768, Math.min(32767, l));
                r = Math.max(-32768, Math.min(32767, r));
                stereo[f * 4] = (byte) l;
                stereo[f * 4 + 1] = (byte) (l >> 8);
                stereo[f * 4 + 2] = (byte) r;
                stereo[f * 4 + 3] = (byte) (r >> 8);
            }
            data = stereo;
            dataLen = frames * 4;
        }
        // One PCM pass: peak + gain together (two
        // passes per buffer competed with video on
        // the low-RAM box). Gain in place, no clone.
        {
            int gk = (normalize ? 100 : 0) + boostDb;
            if (gk != gainCacheKey) {
                gainCacheKey = gk;
                gainCache256 = ((normalize ? 512 : 256)
                        * (boostDb == 0 ? 256
                        : (int) Math.round(256 * Math.pow(
                                10, boostDb / 20.0))) / 256);
            }
            int gain256 = gainCache256;
            for (int i = 0; i + 1 < dataLen; i += 2) {
                int raw = sample16(data, i);
                int a = Math.abs(raw);
                if (a > pcmPeak) pcmPeak = a;
                if (gain256 != 256) {
                    int v = raw * gain256 >> 8;
                    v = Math.max(-32768,
                            Math.min(32767, v));
                    data[i] = (byte) v;
                    data[i + 1] = (byte) (v >> 8);
                }
            }
        }
        AudioTrack t = track;
        if (t != null && alive(g)) {
            // Recover a track left paused (buffering
            // resume race): writes consumed, no sound.
            if (!paused && !buffering) try {
                if (t.getPlayState()
                        != AudioTrack.PLAYSTATE_PLAYING)
                    t.play();
            } catch (Throwable ignored) { }
            int frameBytes = Math.max(2, trackCh * 2);
            int len = dataLen
                    - dataLen % frameBytes;
            if (len <= 0) return;
            int w = 0;
            try {
                // Write ALL frame-aligned bytes: a
                // partial write silently dropped PCM
                // (voice gap + head/base drift lie).
                while (w < len && alive(g)) {
                    int n = t.write(data, w, len - w);
                    if (n <= 0) { w = n; break; }
                    w += n;
                }
                if (w > 0 && w < len) w = -1;
            } catch (Throwable th) {
                audioRecoveries++;
                error = "audio track write "
                        + th.getClass().getSimpleName()
                        + (th.getMessage() == null ? ""
                                : ": " + th.getMessage())
                        + " DECIDED signal=audiotrack"
                        + " running=true rate=" + trackRate
                        + " ch=" + trackCh + " bytes="
                        + len + " recoveries="
                        + audioRecoveries;
                releaseTrack();
                return;
            }
            if (w > 0) {
                if (session != null
                        && session.noVideo)
                    noteSeekProof();
                pcmBytes += w;
                trackWrittenFrames += w / frameBytes;
            } else if (w < 0) {
                audioRecoveries++;
                error = "audio track write error " + w
                        + " DECIDED signal=audiotrack"
                        + " running=true rate=" + trackRate
                        + " ch=" + trackCh;
                releaseTrack();
            }
        }
    }
    private static int sample16(byte[] d, int i) {
        return (short) ((d[i] & 0xff) | (d[i + 1] << 8));
    }
    private synchronized void releaseTrack() {
        if (track != null) {
            try { track.pause(); track.flush(); }
            catch (Throwable ignored) { }
            try { track.release(); } catch (Throwable ignored) { }
            track = null;
            trackWrittenFrames = 0;
            trackRate = 0; trackCh = 0;
            trackEncoding = 0;
        }
    }
}
