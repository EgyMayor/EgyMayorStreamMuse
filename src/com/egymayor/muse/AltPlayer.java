package com.egymayor.muse;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The two non-platform engines: ExoPlayer2 2.19.1
 *  (default, platform audio, MP2 remapped to platform
 *  MP3) and one IJK GSY FFmpeg 6.1.7 (FFmpeg audio,
 *  OpenSL default, AudioTrack internal fallback only).
 *  Preview and fullscreen share this player and carry
 *  it across surfaces on one connection: the callback
 *  is rebound, the player is never rebuilt. */
final class AltPlayer {
    interface Callback {
        void onReady();
        void onFirstFrame();
        void onBuffering(boolean buffering);
        void onError(String why);
        void onEnded();
        void onVideoSize(int w, int h);
        void onDecoder(boolean video, String name,
                String mime);
        default void onSniff(String uri, String ext) { }
        default void onDropped(int count, long elapsedMs) { }
        default void onLagging() { }
        default void onFrameRendered() { }
    }

    /** Start options beyond the common transport. */
    static final class Options {
        boolean safePlain;
        boolean swAudio; // Exo FFmpeg-first audio
        boolean passthrough;
        boolean tunneling;
        boolean forceStereo;
        boolean sniff = true;
        boolean cuesOff;
        boolean audioTrackFallback;
        boolean probe = true;
        float volume = 1f;
        int connectTimeoutMs = 5000;
        int readTimeoutMs = 12000;
        String audioMime = "";
    }

    private static final Callback NOOP = new Callback() {
        public void onReady() { }
        public void onFirstFrame() { }
        public void onBuffering(boolean b) { }
        public void onError(String w) { }
        public void onEnded() { }
        public void onVideoSize(int w, int h) { }
        public void onDecoder(boolean v, String n,
                String m) { }
    };
    private final String engine;
    // Volatile: sniff loader thread + handback/release on
    // main must see the current callback/released state.
    private volatile Callback cb;
    private Options opts = new Options();
    private AdaptiveLoadControl loadControl;
    private com.google.android.exoplayer2.upstream
            .DefaultBandwidthMeter bandwidth;
    volatile boolean readyOnce, rendered, buffering;
    volatile int videoW, videoH, httpCode;
    volatile String videoDecoder = "", audioDecoder = "";
    volatile String audioMime = "";
    volatile long droppedTotal;
    private float volume = 1f;

    void setCallback(Callback cb) {
        this.cb = guard(cb);
    }

    /** Every callback dispatch guarded: an Error in the
     *  receiver (OOM building Info, vendor API mismatch,
     *  null decoder name) propagated through Exo listener
     *  dispatch and exited the process suddenly. Guard at
     *  this one boundary covers preview + fullscreen +
     *  carried/handback players alike. */
    private static Callback guard(Callback c) {
        if (c == null) return NOOP;
        return new Callback() {
            public void onReady() { safe(c::onReady); }
            public void onFirstFrame() {
                safe(c::onFirstFrame);
            }
            public void onBuffering(boolean b) {
                safe(() -> c.onBuffering(b));
            }
            public void onError(String w) {
                safe(() -> c.onError(w));
            }
            public void onEnded() { safe(c::onEnded); }
            public void onVideoSize(int w, int h) {
                safe(() -> c.onVideoSize(w, h));
            }
            public void onDecoder(boolean v, String n,
                    String m) {
                safe(() -> c.onDecoder(v,
                        n == null ? "" : n,
                        m == null ? "" : m));
            }
            public void onSniff(String u, String e) {
                safe(() -> c.onSniff(u, e));
            }
            public void onDropped(int n, long ms) {
                safe(() -> c.onDropped(n, ms));
            }
            public void onLagging() {
                safe(c::onLagging);
            }
            public void onFrameRendered() {
                safe(c::onFrameRendered);
            }
            private void safe(Runnable r) {
                try { r.run(); }
                catch (Throwable t) {
                    try {
                        BugReport.note("player callback "
                                + t.getClass()
                                        .getSimpleName());
                    } catch (Throwable ignored) { }
                }
            }
        };
    }
    boolean readyOnce() { return readyOnce; }
    boolean rendered() { return rendered; }
    boolean buffering() { return buffering; }
    int videoWidth() { return videoW; }
    int videoHeight() { return videoH; }
    int httpCode() { return httpCode; }
    String videoDecoder() { return videoDecoder; }
    String audioDecoder() { return audioDecoder; }
    String audioMime() { return audioMime; }
    long droppedTotal() { return droppedTotal; }
    boolean audioTrackFallback() {
        return opts.audioTrackFallback;
    }
    boolean safePlain() { return opts.safePlain; }
    private com.google.android.exoplayer2.ExoPlayer p2;
    private tv.danmaku.ijk.media.player.IjkMediaPlayer ijk;
    private int ijkBufferPct;
    private int ijkLagCount;
    private long ijkLagFirstMs;
    private volatile boolean released;
    private SurfaceView surfaceView;
    private long ijkSeekTargetMs = -1;
    private int ijkSeekRetries;
    private final android.os.Handler main =
            new android.os.Handler(
                    android.os.Looper.getMainLooper());

    /** Error after the caller has assigned this player:
     *  a synchronous onError inside create() laddered
     *  and released the OLD altPlayer, then the create
     *  assignment resurrected this dead one. */
    private void deferError(String why) {
        main.post(() -> {
            if (!released) cb.onError(why);
        });
    }

    // Native destroy off the main thread (see HangLogic):
    // IJK release on the UI thread blocked the first
    // catalogue draw for 8s after Back. Serialised so two
    // destroys never race; pending count gates new starts.
    private static final java.util.concurrent.ExecutorService
            RELEASE_POOL =
            java.util.concurrent.Executors
                    .newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "alt-release");
                        t.setDaemon(true);
                        return t;
                    });
    private static final java.util.concurrent.atomic.AtomicInteger
            RELEASE_PENDING =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long releasePendingSinceMs;

    static boolean releasePending() {
        return RELEASE_PENDING.get() > 0;
    }
    static long releasePendingAgeMs() {
        long since = releasePendingSinceMs;
        return since <= 0 ? 0
                : Math.max(0, System.currentTimeMillis() - since);
    }
    static boolean releaseBlocksStart() {
        return HangLogic.altReleaseBlocksStart(
                releasePending(), releasePendingAgeMs());
    }

    private AltPlayer(String engine, Callback cb) {
        this.engine = engine;
        this.cb = guard(cb);
    }

    static AltPlayer create(Context ctx, String engine,
            SurfaceView surface, String url, String mime,
            String ua, String referer, boolean videoSw,
            int[] durationsMs, int targetBytes,
            boolean live, String audioLang, String textLang,
            int capH, long startPosMs,
            boolean switchEdge, Callback cb) {
        return create(ctx, engine, surface, url, mime,
                ua, referer, videoSw, durationsMs,
                targetBytes, live, audioLang, textLang,
                capH, startPosMs, switchEdge, cb,
                new Options());
    }

    static AltPlayer create(Context ctx, String engine,
            SurfaceView surface, String url, String mime,
            String ua, String referer, boolean videoSw,
            int[] durationsMs, int targetBytes,
            boolean live, String audioLang, String textLang,
            int capH, long startPosMs,
            boolean switchEdge, Callback cb,
            Options opts) {
        AltPlayer a = new AltPlayer(
                StartLogic.normalizeEngine(engine), cb);
        if (opts != null) a.opts = opts;
        a.volume = a.opts.volume;
        a.surfaceView = surface;
        try {
            if (StartLogic.ijkEngine(engine))
                a.startIjkAsync(ctx, surface, url, ua,
                        referer, videoSw, audioLang,
                        startPosMs, durationsMs, targetBytes,
                        switchEdge);
            else
                a.start2(ctx, surface, url, mime, ua,
                        referer, videoSw, durationsMs,
                        targetBytes, live, audioLang,
                        textLang, capH, startPosMs,
                        switchEdge);
        } catch (Throwable t) {
            // Half-built player must not leak its decoder/
            // connection beside the retry: caller fields
            // are still null, so only we can release it.
            try { a.release(); } catch (Throwable ignored) { }
            if (t instanceof RuntimeException)
                throw (RuntimeException) t;
            if (t instanceof Error) throw (Error) t;
            throw new RuntimeException(t);
        }
        return a;
    }

    private static int sourceKind(String url, String mime) {
        return StartLogic.altSourceKind(url, mime);
    }

    // ---- ExoPlayer2 2.19.1 ----------------------------
    private void start2(Context ctx, SurfaceView surface,
            String url, String mime, String ua,
            String referer, boolean videoSw,
            int[] d, int targetBytes, boolean live,
            String audioLang, String textLang, int capH,
            long startPosMs, boolean switchEdge) {
        com.google.android.exoplayer2.upstream
                .DefaultHttpDataSource.Factory http =
                new com.google.android.exoplayer2.upstream
                        .DefaultHttpDataSource.Factory()
                        .setUserAgent(ua)
                        .setAllowCrossProtocolRedirects(true)
                        .setConnectTimeoutMs(
                                opts.connectTimeoutMs)
                        .setReadTimeoutMs(
                                opts.readTimeoutMs);
        if (referer != null && !referer.isEmpty())
            http.setDefaultRequestProperties(
                    Collections.singletonMap(
                            "Referer", referer));
        // Full Exo setup shared preview/fullscreen:
        // field-rate video, retrying sink, silent probe
        // tee, forced-PCM/passthrough capabilities.
        // Safe/plain: stock sink, stereo floor, no tee.
        if (!opts.safePlain && opts.probe)
            Ui.PROBE.reset(true);
        com.google.android.exoplayer2.DefaultRenderersFactory
                renderers = opts.safePlain
                ? Ui.safeExoRenderers(ctx, videoSw,
                        opts.swAudio)
                : Ui.exoRenderers(ctx, opts.swAudio,
                        videoSw,
                        opts.passthrough, Ui.PROBE.sink(),
                        opts.audioMime, live);
        com.google.android.exoplayer2.trackselection
                .DefaultTrackSelector tracks =
                new com.google.android.exoplayer2
                        .trackselection.DefaultTrackSelector(ctx);
        loadControl = new AdaptiveLoadControl(d, targetBytes,
                live);
        bandwidth = new com.google.android.exoplayer2
                .upstream.DefaultBandwidthMeter.Builder(ctx)
                .build();
        p2 = Ui.exoBuilder(ctx, renderers)
                .setTrackSelector(tracks)
                .setLoadControl(loadControl)
                .setBandwidthMeter(bandwidth)
                .build();
        Ui.applyExoTrackPrefs(p2, audioLang, textLang,
                opts.tunneling && !opts.safePlain, 1f,
                opts.swAudio,
                opts.forceStereo || opts.safePlain,
                capH);
        p2.addListener(new com.google.android.exoplayer2
                .Player.Listener() {
            @Override public void onPlaybackStateChanged(
                    int state) {
                if (released) return;
                if (state == com.google.android.exoplayer2
                        .Player.STATE_BUFFERING) {
                    buffering = true;
                    cb.onBuffering(true);
                } else if (state == com.google.android
                        .exoplayer2.Player.STATE_READY) {
                    buffering = false;
                    readyOnce = true;
                    cb.onBuffering(false);
                    cb.onReady();
                } else if (state == com.google.android
                        .exoplayer2.Player.STATE_ENDED)
                    cb.onEnded();
            }
            @Override public void onPlayerError(
                    com.google.android.exoplayer2
                            .PlaybackException e) {
                httpCode = Ui.httpCodeOf(e);
                if (!released) cb.onError(errorText(
                        e.errorCode, e));
            }
            @Override public void onRenderedFirstFrame() {
                rendered = true;
                if (!released) cb.onFirstFrame();
            }
            @Override public void onVideoSizeChanged(
                    com.google.android.exoplayer2.video
                            .VideoSize s) {
                if (s.width > 0) {
                    videoW = s.width; videoH = s.height;
                    if (!released)
                        cb.onVideoSize(s.width, s.height);
                }
            }
        });
        // Real per-frame stamp: first-frame only made
        // the frozen watchdog false-fire ~5s into every
        // healthy Exo channel, reconnecting forever.
        final long[] lastFrameStamp = {0};
        p2.setVideoFrameMetadataListener(
                (presentationTimeUs, releaseTimeNs,
                        format, mediaFormat) -> {
                    if (released) return;
                    long now = System.currentTimeMillis();
                    if (!StartLogic.frameStampDue(
                            lastFrameStamp[0], now)) return;
                    lastFrameStamp[0] = now;
                    rendered = true;
                    cb.onFrameRendered();
                });
        p2.addAnalyticsListener(new com.google.android
                .exoplayer2.analytics.AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(
                    EventTime t, String name, long a,
                    long b) {
                videoDecoder = name == null ? "" : name;
                if (!released) cb.onDecoder(true, name, "");
            }
            @Override public void onAudioDecoderInitialized(
                    EventTime t, String name, long a,
                    long b) {
                audioDecoder = name == null ? "" : name;
                if (!released) cb.onDecoder(false, name, "");
            }
            @Override public void onAudioInputFormatChanged(
                    EventTime t,
                    com.google.android.exoplayer2.Format f,
                    com.google.android.exoplayer2.decoder
                            .DecoderReuseEvaluation r) {
                if (f.sampleMimeType != null) {
                    audioMime = f.sampleMimeType;
                    if (!released) cb.onDecoder(false, "",
                            f.sampleMimeType);
                }
            }
            @Override public void onDroppedVideoFrames(
                    EventTime t, int count, long elapsedMs) {
                droppedTotal += count;
                if (!released) cb.onDropped(count,
                        elapsedMs);
            }
        });
        com.google.android.exoplayer2.MediaItem.Builder ib =
                new com.google.android.exoplayer2.MediaItem
                        .Builder().setUri(Uri.parse(url));
        if (mime != null && !mime.isEmpty())
            ib.setMimeType(mime);
        if (live) {
            // Same live-edge offset family as Exo:
            // cushion is the target behind the edge,
            // except an explicit player switch starts
            // at the edge (4s target, widen to 16s).
            int cushion = d != null && d.length > 0
                    ? d[0] : 8000;
            int[] off = StartLogic.switchLiveOffsetMs(
                    null, cushion, switchEdge);
            ib.setLiveTargetOffsetMs(off[0])
                    .setLiveMinOffsetMs(off[1])
                    .setLiveMaxOffsetMs(off[2])
                    // Pin 1.00x: Exo default 0.97-1.03x
                    // sped up behind target and drained
                    // the bank back to the offset, and
                    // wandered the audio clock.
                    .setLiveMinPlaybackSpeed(1f)
                    .setLiveMaxPlaybackSpeed(1f);
        }
        com.google.android.exoplayer2.MediaItem item =
                ib.build();
        com.google.android.exoplayer2.upstream
                .DataSource.Factory dataSource = opts.sniff
                ? Ui.sniffFactory(http,
                        (uri, ext) -> {
                            if (!released)
                                cb.onSniff(uri, ext);
                        })
                : http;
        com.google.android.exoplayer2.source.MediaSource
                source;
        switch (sourceKind(url, mime)) {
            case 1:
                source = new com.google.android.exoplayer2
                        .source.hls.HlsMediaSource
                        .Factory(dataSource)
                        .setAllowChunklessPreparation(false)
                        .setTimestampAdjusterInitializationTimeoutMs(
                                StartLogic
                                .HLS_TIMESTAMP_ADJUSTER_TIMEOUT_MS)
                        .setLoadErrorHandlingPolicy(
                                Ui.segmentRetryPolicy())
                        .createMediaSource(item);
                break;
            case 2:
                source = new com.google.android.exoplayer2
                        .source.dash.DashMediaSource
                        .Factory(dataSource)
                        .setLoadErrorHandlingPolicy(
                                Ui.segmentRetryPolicy())
                        .createMediaSource(item);
                break;
            case 3:
                source = new com.google.android.exoplayer2
                        .source.smoothstreaming.SsMediaSource
                        .Factory(dataSource)
                        .setLoadErrorHandlingPolicy(
                                Ui.segmentRetryPolicy())
                        .createMediaSource(item);
                break;
            case 4:
                source = new com.google.android.exoplayer2
                        .source.rtsp.RtspMediaSource.Factory()
                        .setUserAgent(ua)
                        .setForceUseRtpTcp(true)
                        .createMediaSource(item);
                break;
            default:
                source = new com.google.android.exoplayer2
                        .source.ProgressiveMediaSource
                        .Factory(dataSource,
                                Ui.exoExtractors(opts.cuesOff))
                        .setLoadErrorHandlingPolicy(
                                Ui.segmentRetryPolicy())
                        .createMediaSource(item);
        }
        if (surface != null) p2.setVideoSurfaceView(surface);
        p2.setVolume(volume);
        p2.setAudioAttributes(new com.google.android
                .exoplayer2.audio.AudioAttributes.Builder()
                .setUsage(com.google.android.exoplayer2.C
                        .USAGE_MEDIA)
                .setContentType(com.google.android
                        .exoplayer2.C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), false);
        // Live: TIME_UNSET = default live edge, never
        // position 0 (DVR window start / old scene).
        p2.setMediaSource(source,
                StartLogic.exoStartPositionMs(live,
                        startPosMs));
        p2.prepare();
        p2.play();
    }

    private static com.google.android.exoplayer2.mediacodec
            .MediaCodecSelector selector2(boolean videoSw) {
        return (mimeType, secure, tunneling) -> {
            // MP2 no sound: no platform codec declares
            // audio/mpeg-L2, exact query came back empty,
            // Exo2 left the audio track unselected.
            // Same query plan as Exo: exact, then
            // remapped audio/mpeg (platform MP3 decoder,
            // configured as audio/mpeg like Built-in).
            List<com.google.android.exoplayer2.mediacodec
                    .MediaCodecInfo> infos =
                    Collections.emptyList();
            for (String attempt : StartLogic
                    .decoderQueryAttempts(mimeType,
                            tunneling)) {
                int bar = attempt.lastIndexOf('|');
                infos = com.google.android.exoplayer2
                        .mediacodec.MediaCodecSelector.DEFAULT
                        .getDecoderInfos(
                                attempt.substring(0, bar),
                                secure,
                                "1".equals(attempt
                                        .substring(bar + 1)));
                if (!infos.isEmpty()) break;
            }
            infos = new ArrayList<>(infos);
            sortDecoders(infos, mimeType, videoSw,
                    i -> i.name,
                    i -> i.softwareOnly,
                    i -> i.hardwareAccelerated,
                    i -> i.vendor);
            return infos;
        };
    }

    private interface Name<T> { String of(T t); }
    private interface Flag<T> { boolean of(T t); }

    /** Same HW-first / SW-first rank as current Exo. */
    private static <T> void sortDecoders(List<T> infos,
            String mimeType, boolean videoSw, Name<T> name,
            Flag<T> swOnly, Flag<T> hw, Flag<T> vendor) {
        if (mimeType == null || infos.size() < 2) return;
        boolean video = mimeType.startsWith("video/");
        if (video && videoSw) {
            List<T> sw = new ArrayList<>();
            for (T i : infos)
                if (StartLogic.softwareVideoDecoder(
                        name.of(i), swOnly.of(i), hw.of(i)))
                    sw.add(i);
            if (!sw.isEmpty()) {
                infos.clear();
                infos.addAll(sw);
            }
        }
        infos.sort((a, b) -> Integer.compare(
                StartLogic.videoDecoderRank(name.of(a),
                        swOnly.of(a), hw.of(a), vendor.of(a),
                        video && videoSw),
                StartLogic.videoDecoderRank(name.of(b),
                        swOnly.of(b), hw.of(b), vendor.of(b),
                        video && videoSw)));
    }

    private static String errorText(int code, Throwable e) {
        String m = e.getMessage();
        return engineErrorLabel(code)
                + (m == null || m.isEmpty() ? ""
                        : ": " + m);
    }

    private static String engineErrorLabel(int code) {
        // Shared PlaybackException codes across generations.
        switch (code) {
            case 2000: return "network connection failed";
            case 2001: return "network timeout";
            case 2002: return "invalid content type";
            case 2003: return "bad HTTP status";
            case 2004: return "file not found";
            case 2005: return "no permission";
            case 2006: return "cleartext not permitted";
            case 3001: return "container malformed";
            case 3002: return "manifest malformed";
            case 3003: return "container unsupported";
            case 3004: return "manifest unsupported";
            case 4001: return "decoder init failed";
            case 4002: return "decoder query failed";
            case 4003: return "decoding failed";
            case 4004: return "decoding format unsupported";
            default: return "playback error " + code;
        }
    }

    // ---- IJK (FFmpeg demux/decode, MediaCodec HW
    // optional; software = FFmpeg video + audio) -----
    private static volatile boolean ijkLibsLoaded;

    /** Load IJK native libs in DT_NEEDED order before
     *  constructing IjkMediaPlayer (its own loader does
     *  the same order, but only via System.loadLibrary:
     *  on Ahmed's Allwinner box that threw
     *  UnsatisfiedLinkError with the GSY libs packaged
     *  for both ABIs, v0.9.167). Fallbacks, only on
     *  failure: absolute path in the system-extracted
     *  native dir, then self-extract the three .so
     *  from the APK into private storage and load by
     *  absolute path (bypasses a broken/stale system
     *  extraction and vendor linker sibling search).
     *  Normal path cost: three loadLibrary calls once
     *  per process. */
    private static void preloadIjk(Context ctx) {
        if (ijkLibsLoaded) return;
        synchronized (AltPlayer.class) {
            if (ijkLibsLoaded) return;
            UnsatisfiedLinkError last = null;
            for (String name : StartLogic.IJK_LIBS) {
                try {
                    System.loadLibrary(name);
                } catch (UnsatisfiedLinkError e) {
                    last = e;
                    break;
                }
            }
            if (last == null) {
                ijkLibsLoaded = true;
                return;
            }
            // Absolute path in extracted native dir.
            String dir = ctx.getApplicationInfo()
                    .nativeLibraryDir;
            if (dir != null) {
                UnsatisfiedLinkError err = null;
                for (String name : StartLogic.IJK_LIBS) {
                    try {
                        System.load(dir + "/lib" + name
                                + ".so");
                    } catch (UnsatisfiedLinkError e) {
                        err = e;
                        break;
                    }
                }
                if (err == null) {
                    ijkLibsLoaded = true;
                    return;
                }
                last = err;
            }
            // Self-extract from the APK, per packaged ABI
            // in this process's preference order.
            for (String abi
                    : android.os.Build.SUPPORTED_ABIS) {
                if (!StartLogic.packagedAbi(abi)) continue;
                try {
                    java.io.File out = extractIjkLibs(
                            ctx, abi);
                    for (String name
                            : StartLogic.IJK_LIBS)
                        System.load(new java.io.File(out,
                                "lib" + name + ".so")
                                .getAbsolutePath());
                    ijkLibsLoaded = true;
                    return;
                } catch (UnsatisfiedLinkError e) {
                    last = e;
                } catch (Exception e) {
                    last = new UnsatisfiedLinkError(
                            "IJK extract " + abi + ": "
                            + e.getMessage());
                }
            }
            throw last;
        }
    }

    private static java.io.File extractIjkLibs(
            Context ctx, String abi) throws Exception {
        int versionCode = 0;
        try {
            versionCode = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0)
                    .versionCode;
        } catch (Exception ignored) { }
        long apkSize = new java.io.File(
                ctx.getApplicationInfo().sourceDir).length();
        java.io.File out = new java.io.File(
                ctx.getDir("ijk", Context.MODE_PRIVATE),
                StartLogic.ijkExtractDirName(abi,
                        versionCode, apkSize));
        if (!out.isDirectory() && !out.mkdirs())
            throw new java.io.IOException(
                    "cannot create " + abi);
        String apk = ctx.getApplicationInfo().sourceDir;
        try (java.util.zip.ZipFile zip =
                new java.util.zip.ZipFile(apk)) {
            byte[] buf = new byte[65536];
            for (String name : StartLogic.IJK_LIBS) {
                String entry = "lib/" + abi + "/lib"
                        + name + ".so";
                java.util.zip.ZipEntry ze =
                        zip.getEntry(entry);
                if (ze == null)
                    throw new java.io.IOException(
                            "missing " + entry);
                java.io.File dst = new java.io.File(out,
                        "lib" + name + ".so");
                // Size alone kept a stale/corrupt .so of
                // the same length: exact CRC32 or rewrite.
                if (dst.isFile() && StartLogic.ijkCacheValid(
                        ze.getSize(), ze.getCrc(),
                        dst.length(), crc32(dst)))
                    continue;
                java.io.File tmp = new java.io.File(out,
                        "lib" + name + ".so.tmp");
                try (java.io.InputStream in =
                        zip.getInputStream(ze);
                     java.io.FileOutputStream fos =
                        new java.io.FileOutputStream(tmp)) {
                    int n;
                    while ((n = in.read(buf)) > 0)
                        fos.write(buf, 0, n);
                    fos.getFD().sync();
                }
                if (!tmp.renameTo(dst))
                    throw new java.io.IOException(
                            "cannot install " + entry);
            }
        }
        return out;
    }

    private static long crc32(java.io.File f)
            throws Exception {
        java.util.zip.CRC32 crc =
                new java.util.zip.CRC32();
        byte[] buf = new byte[65536];
        try (java.io.InputStream in =
                new java.io.FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0)
                crc.update(buf, 0, n);
        }
        return crc.getValue();
    }

    /** IJK native load/extract off the main thread
     *  (first IJK pick extracted ~30MB of .so on the UI
     *  thread); the player itself is built back on
     *  main, on the CURRENT surface, unless released
     *  or superseded while loading. */
    private void startIjkAsync(Context ctx,
            SurfaceView surface, String url, String ua,
            String referer, boolean videoSw,
            String audioLang, long startPosMs,
            int[] durationsMs, int targetBytes,
            boolean switchEdge) {
        if (ijkLibsLoaded) {
            startIjk(ctx, surface, url, ua, referer,
                    videoSw, audioLang, startPosMs,
                    durationsMs, targetBytes, switchEdge);
            return;
        }
        Thread t = new Thread(() -> {
            Throwable err = null;
            try { preloadIjk(ctx); }
            catch (Throwable e) { err = e; }
            final Throwable failure = err;
            main.post(() -> {
                if (released) return;
                if (failure != null) {
                    cb.onError("IJK load: "
                            + failure.getMessage());
                    return;
                }
                startIjk(ctx, surfaceView, url, ua,
                        referer, videoSw, audioLang,
                        startPosMs, durationsMs,
                        targetBytes, switchEdge);
            });
        }, "ijk-load");
        t.setDaemon(true);
        t.start();
    }

    private void startIjk(Context ctx, SurfaceView surface,
            String url, String ua, String referer,
            boolean videoSw, String audioLang,
            long startPosMs, int[] durationsMs,
            int targetBytes, boolean switchEdge) {
        try { preloadIjk(ctx); }
        catch (Throwable e) {
            deferError("IJK load: " + e.getMessage());
            return;
        }
        ijk = new tv.danmaku.ijk.media.player
                .IjkMediaPlayer();
        int player = tv.danmaku.ijk.media.player
                .IjkMediaPlayer.OPT_CATEGORY_PLAYER;
        int format = tv.danmaku.ijk.media.player
                .IjkMediaPlayer.OPT_CATEGORY_FORMAT;
        ijk.setOption(player, "mediacodec",
                videoSw ? 0 : 1);
        ijk.setOption(player, "mediacodec-auto-rotate", 1);
        ijk.setOption(player,
                "mediacodec-handle-resolution-change", 1);
        // A/V sync (StartLogic.ijkSyncOptions): framedrop
        // HW+SW and max-fps 60, else picture runs slow
        // behind voice; mediacodec-sync HW pacing kept
        // (direct MediaCodec output broke up on
        // Allwinner).
        int[] sync = StartLogic.ijkSyncOptions(videoSw);
        ijk.setOption(player, "framedrop", sync[0]);
        ijk.setOption(player, "max-fps", sync[1]);
        ijk.setOption(player, "mediacodec-sync", sync[2]);
        ijk.setOption(player, "sync-av-start", sync[3]);
        // One IJK: OpenSL ES default; AudioTrack only
        // as internal fallback route (silent OpenSL /
        // Quran Auto), never a separate player row.
        ijk.setOption(player, "opensles",
                StartLogic.ijkOpenSl(
                        opts.audioTrackFallback) ? 1 : 0);
        // SW: YV12 avoids per-frame YUV->RGB32 CPU
        // conversion (slow image); HW keeps RV32.
        ijk.setOption(player, "overlay-format",
                tv.danmaku.ijk.media.player.IjkMediaPlayer
                        .SDL_FCC_RV32);
        if (videoSw) {
            try {
                ijk.setOption(player, "overlay-format",
                        tv.danmaku.ijk.media.player
                                .IjkMediaPlayer.SDL_FCC_YV12);
                ijk.setOption(tv.danmaku.ijk.media.player
                        .IjkMediaPlayer.OPT_CATEGORY_CODEC,
                        "threads", 0);
            } catch (Throwable ignored) { }
        }
        ijk.setOption(player, "packet-buffering", 1);
        // Same buffer durations/size as Exo/Exo2
        // (manual size exact), mapped to IJK options.
        int[] buf = StartLogic.ijkBufferOptions(
                durationsMs, targetBytes);
        ijk.setOption(player, "max-buffer-size", buf[0]);
        ijk.setOption(player, "min-frames", buf[1]);
        ijk.setOption(player,
                "first-high-water-mark-ms", buf[2]);
        ijk.setOption(player,
                "next-high-water-mark-ms", buf[3]);
        ijk.setOption(player,
                "last-high-water-mark-ms", buf[4]);
        ijk.setOption(player, "max_cached_duration",
                buf[5]);
        ijk.setOption(player, "start-on-prepared", 1);
        ijk.setOption(format, "reconnect", 1);
        // Ladder owns recovery, not the demuxer: hidden
        // FFmpeg reconnect held the connection while
        // the watchdog laddered beside it.
        ijk.setOption(format, "reconnect_streamed", 1);
        ijk.setOption(format, "reconnect_delay_max", 2);
        ijk.setOption(format, "rw_timeout",
                Math.max(1, opts.readTimeoutMs) * 1000L);
        ijk.setOption(format, "timeout",
                Math.max(1, opts.connectTimeoutMs) * 1000L);
        // Player switch: HLS starts at the last
        // segment (live edge), not demuxer-default
        // segments behind in the old scene.
        int liveStart = StartLogic.ijkLiveStartIndex(
                switchEdge);
        if (liveStart != 0) ijk.setOption(format,
                "live_start_index", liveStart);
        ijk.setOption(format, "user_agent", ua);
        String headers = "User-Agent: " + ua + "\r\n"
                + (referer == null || referer.isEmpty()
                        ? "" : "Referer: " + referer
                                + "\r\n");
        ijk.setOption(format, "headers", headers);
        try {
            ijk.setAudioStreamType(
                    android.media.AudioManager.STREAM_MUSIC);
            ijk.setVolume(volume, volume);
        } catch (Throwable ignored) { }
        ijk.setOnPreparedListener(mp -> {
            if (released) return;
            // Select the audio track explicitly: prepared
            // with none selected played silent while Info
            // claimed FFmpeg audio. Report the real codec.
            String audioCodec = selectIjkAudio(audioLang);
            videoDecoder = videoSw ? "FFmpeg" : "MediaCodec";
            audioDecoder = audioCodec == null
                    ? "none" : "FFmpeg";
            audioMime = audioCodec == null ? "" : audioCodec;
            readyOnce = true;
            buffering = false;
            cb.onDecoder(true, videoDecoder, "");
            cb.onDecoder(false, audioDecoder, audioMime);
            try {
                ijk.setVolume(volume, volume);
                if (!ijk.isPlaying()) ijk.start();
            } catch (Throwable ignored) { }
            if (startPosMs > 0) seekTo(startPosMs);
            cb.onBuffering(false);
            cb.onReady();
        });
        ijk.setOnInfoListener((mp, what, extra) -> {
            if (released) return true;
            if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer
                    .MEDIA_INFO_VIDEO_RENDERING_START) {
                rendered = true;
                cb.onFirstFrame();
            } else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer.MEDIA_INFO_BUFFERING_START)
                cb.onBuffering(true);
            else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer.MEDIA_INFO_BUFFERING_END)
                cb.onBuffering(false);
            else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer
                    .MEDIA_INFO_VIDEO_TRACK_LAGGING) {
                // Lagging is decoder-bound slow picture,
                // never buffering-end: count 3/10s and
                // ladder the decoder flip. Reporting
                // buffering(false) cleared the episode
                // and earned healthy on advancing audio.
                long now = System.currentTimeMillis();
                if (now - ijkLagFirstMs > 10000) {
                    ijkLagFirstMs = now;
                    ijkLagCount = 0;
                }
                if (++ijkLagCount >= 3) {
                    ijkLagCount = 0;
                    ijkLagFirstMs = now;
                    cb.onLagging();
                }
            }
            return true;
        });
        ijk.setOnBufferingUpdateListener(
                (mp, pct) -> ijkBufferPct = pct);
        ijk.setOnVideoSizeChangedListener(
                (mp, w, h, sarNum, sarDen) -> {
                    if (released || w <= 0) return;
                    int[] s = StartLogic.ijkEffectiveSize(
                            w, h, sarNum, sarDen);
                    videoW = s[0]; videoH = s[1];
                    cb.onVideoSize(s[0], s[1]);
                });
        ijk.setOnErrorListener((mp, what, extra) -> {
            if (!released) cb.onError("IJK error "
                    + what + "/" + extra);
            return true;
        });
        ijk.setOnCompletionListener(mp -> {
            if (!released) cb.onEnded();
        });
        ijk.setOnSeekCompleteListener(mp -> {
            if (!released) verifyIjkSeek();
        });
        try {
            if (surface != null)
                ijk.setSurface(surface.getHolder()
                        .getSurface());
            java.util.Map<String, String> h =
                    new java.util.HashMap<>();
            h.put("User-Agent", ua);
            if (referer != null && !referer.isEmpty())
                h.put("Referer", referer);
            ijk.setDataSource(url, h);
            ijk.prepareAsync();
        } catch (Exception e) {
            deferError("IJK start: " + e.getMessage());
        }
    }

    /** Select IJK audio track (preferred language, else
     *  first) when none/wrong is selected. Returns the
     *  selected codec name, or null when the stream has
     *  no audio track at all. */
    private String selectIjkAudio(String audioLang) {
        try {
            tv.danmaku.ijk.media.player.misc.IjkTrackInfo[]
                    tracks = ijk.getTrackInfo();
            if (tracks == null || tracks.length == 0)
                return null;
            int[] types = new int[tracks.length];
            String[] langs = new String[tracks.length];
            for (int i = 0; i < tracks.length; i++) {
                types[i] = tracks[i].getTrackType();
                langs[i] = tracks[i].getLanguage();
            }
            int selected = ijk.getSelectedTrack(
                    tv.danmaku.ijk.media.player.misc
                            .ITrackInfo.MEDIA_TRACK_TYPE_AUDIO);
            int pick = StartLogic.ijkAudioTrackIndex(
                    types, langs, selected, audioLang);
            if (pick < 0) return null;
            if (pick != selected) ijk.selectTrack(pick);
            String codec = null;
            try {
                codec = tracks[pick].getFormat().getString(
                        tv.danmaku.ijk.media.player
                                .IjkMediaMeta
                                .IJKM_KEY_CODEC_NAME);
            } catch (Throwable ignored) { }
            return codec == null || codec.isEmpty()
                    ? "audio"
                    : StartLogic.ijkAudioMime(codec);
        } catch (Throwable e) {
            return null;
        }
    }


    // ---- unified transport ----------------------------
    /** Surface recreated (rotation/background/dialog):
     *  reattach the SAME alt player; destroyed: detach
     *  so the decoder never renders into a dead surface.
     *  Alt had neither: picture stayed black after a
     *  surface cycle while audio played. */
    void setSurfaceView(SurfaceView sv) {
        surfaceView = sv;
        if (released || sv == null) return;
        try {
            if (p2 != null) p2.setVideoSurfaceView(sv);
            if (ijk != null) ijk.setSurface(
                    sv.getHolder().getSurface());
        } catch (Throwable ignored) { }
    }

    void clearSurface() {
        try {
            if (p2 != null && surfaceView != null)
                p2.clearVideoSurfaceView(surfaceView);
            if (ijk != null) ijk.setSurface(null);
        } catch (Throwable ignored) { }
    }

    /** Audio session for Boost/Normalize (alt was
     *  excluded: effects stayed on the stale Exo
     *  session). -1 when not started yet. */
    int audioSessionId() {
        try {
            if (ijk != null) return ijk.getAudioSessionId();
            if (p2 != null) return p2.getAudioSessionId();
        } catch (Throwable ignored) { }
        return -1;
    }

    private void verifyIjkSeek() {
        long target = ijkSeekTargetMs;
        if (target < 0 || ijk == null || released) return;
        long pos = ijk.getCurrentPosition();
        if (StartLogic.ijkSeekLanded(target, pos,
                durationMs())) {
            ijkSeekTargetMs = -1;
            ijkSeekRetries = 0;
            return;
        }
        if (ijkSeekRetries < 1) {
            ijkSeekRetries++;
            try { ijk.seekTo(target); }
            catch (Throwable ignored) { }
            scheduleIjkSeekVerify();
        } else {
            ijkSeekTargetMs = -1;
            deferError("IJK seek did not land");
        }
    }

    private void scheduleIjkSeekVerify() {
        final long target = ijkSeekTargetMs;
        main.postDelayed(() -> {
            if (!released && target == ijkSeekTargetMs)
                verifyIjkSeek();
        }, 2000);
    }

    void release() {
        // Idempotent: player==altPlayer alias released the
        // same object twice on Back/destroy paths.
        synchronized (this) {
            if (released) return;
            released = true;
        }
        ijkSeekTargetMs = -1;
        // ExoPlayer2 is bound to the main looper: release
        // here. Native IJK destroy can wedge the GPU/
        // linker for seconds on cheap boxes, so it runs on
        // the release thread; callbacks already guard on
        // released, and new starts wait (capped) via
        // releaseBlocksStart() so no decoder/connection
        // opens beside the dying engine.
        try { if (p2 != null) p2.release(); }
        catch (Throwable ignored) { }
        // Detach the surface NOW, on this thread:
        // async native destroy below could detach it
        // after the next engine attached the same
        // surface, leaving black picture with audio
        // until exit fullscreen recreated the surface.
        try { if (ijk != null) ijk.setSurface(null); }
        catch (Throwable ignored) { }
        try { if (ijk != null) ijk.setDisplay(null); }
        catch (Throwable ignored) { }
        final tv.danmaku.ijk.media.player.IjkMediaPlayer
                ijkOld = ijk;
        p2 = null;
        ijk = null;
        if (ijkOld == null) return;
        if (RELEASE_PENDING.getAndIncrement() == 0)
            releasePendingSinceMs =
                    System.currentTimeMillis();
        RELEASE_POOL.execute(() -> {
            // Stop first: release alone left the read/
            // decode threads holding the connection and
            // HW decoder into the next engine's start.
            try { if (ijkOld != null) ijkOld.stop(); }
            catch (Throwable ignored) { }
            try {
                if (ijkOld != null) ijkOld.release();
            } catch (Throwable ignored) { }
            if (RELEASE_PENDING.decrementAndGet() <= 0)
                releasePendingSinceMs = 0;
        });
    }

    // Transport guarded whole: vendor/player Errors here
    // escaped tick()/lifecycle and exited the process.
    void play() {
        try {
            if (p2 != null) p2.play();
            if (ijk != null) ijk.start();
        } catch (Throwable ignored) { }
    }

    void pause() {
        try {
            if (p2 != null) p2.pause();
            if (ijk != null) ijk.pause();
        } catch (Throwable ignored) { }
    }

    boolean isPlaying() {
        try {
            if (ijk != null) return ijk.isPlaying();
            return p2 != null && p2.isPlaying();
        } catch (Throwable t) { return false; }
    }

    long positionMs() {
        try {
            if (ijk != null) return ijk.getCurrentPosition();
            return p2 != null ? p2.getCurrentPosition() : 0;
        } catch (Throwable t) { return 0; }
    }

    long durationMs() {
        try {
            if (ijk != null)
                return Math.max(0, ijk.getDuration());
            long d = p2 != null ? p2.getDuration() : 0;
            return d < 0 ? 0 : d;
        } catch (Throwable t) { return 0; }
    }

    long bufferedAheadMs() {
        try {
            if (ijk != null) {
                long d = durationMs();
                // -1 unknown (live TS): 0 read as empty
                // bank and always allowed cushion grow,
                // even decoder-bound with media banked.
                return d <= 0 ? -1 : Math.max(0,
                        d * ijkBufferPct / 100 - positionMs());
            }
            long b = p2 != null
                    ? p2.getBufferedPosition() : 0;
            return Math.max(0, b - positionMs());
        } catch (Throwable t) { return 0; }
    }

    void seekTo(long ms) {
        try { if (p2 != null) p2.seekTo(ms); }
        catch (Throwable ignored) { }
        if (ijk != null) {
            // Verify the landing (onSeekComplete or the
            // 2s check): IJK silently ignored seeks on
            // some containers and playback resumed at
            // the old position with no error.
            ijkSeekTargetMs = Math.max(0, ms);
            ijkSeekRetries = 0;
            try { ijk.seekTo(ms); }
            catch (Throwable ignored) { }
            scheduleIjkSeekVerify();
        }
    }

    void setSpeed(float speed) {
        try {
            if (p2 != null) p2.setPlaybackSpeed(speed);
            // 1.00x: never call setSpeed (SoundTouch path
            // engaged before prepared, silent MP2 photo).
            if (ijk != null
                    && StartLogic.ijkSpeedCallNeeded(speed))
                ijk.setSpeed(speed);
        } catch (Throwable ignored) { }
    }

    boolean hasVideoTrack() {
        try {
            if (ijk != null)
                return ijk.getVideoWidth() > 0;
            if (p2 != null) {
                for (com.google.android.exoplayer2
                        .Tracks.Group g
                        : p2.getCurrentTracks().getGroups())
                    if (g.getType() == com.google.android
                            .exoplayer2.C.TRACK_TYPE_VIDEO)
                        return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }


    void setVolume(float v) {
        volume = v;
        try {
            if (p2 != null) p2.setVolume(v);
            if (ijk != null) ijk.setVolume(v, v);
        } catch (Throwable ignored) { }
    }
    float volume() { return volume; }

    /** Buffer pick in place (Exo): thresholds only,
     *  same player/connection/scene. IJK options are
     *  start-time; caller restarts IJK if it must. */
    boolean setBuffer(int[] durationsMs, int targetBytes) {
        if (loadControl == null) return false;
        loadControl.update(durationsMs, targetBytes);
        return true;
    }
    void setSeekResume(boolean seekResume) {
        if (loadControl != null)
            loadControl.setSeekResume(seekResume);
    }
    int cushionMs() {
        return loadControl == null ? 0
                : loadControl.cushionMs();
    }
    int heldBytes() {
        return loadControl == null ? 0
                : loadControl.heldBytes();
    }
    int byteCap() {
        return loadControl == null ? 0
                : loadControl.byteCap();
    }
    long networkBitrateBps() {
        try {
            return bandwidth == null ? 0
                    : bandwidth.getBitrateEstimate();
        } catch (Throwable e) { return 0; }
    }
    boolean playWhenReady() {
        if (ijk != null) return ijk.isPlaying();
        return p2 != null && p2.getPlayWhenReady();
    }
    int playbackState() {
        if (p2 != null) return p2.getPlaybackState();
        return readyOnce ? 3 : 2;
    }
    long bufferedPositionMs() {
        if (ijk != null) {
            long d = durationMs();
            return d <= 0 ? positionMs()
                    : d * ijkBufferPct / 100;
        }
        return p2 != null ? p2.getBufferedPosition() : 0;
    }
    void setFrameRateStrategy(int strategy) {
        try {
            if (p2 != null)
                p2.setVideoChangeFrameRateStrategy(strategy);
        } catch (Throwable ignored) { }
    }
    void applyTrackPrefs(String audioLang, String textLang,
            boolean tunneling, float speed,
            boolean forceStereo, int capH) {
        if (p2 != null) Ui.applyExoTrackPrefs(p2, audioLang,
                textLang, tunneling, speed, false,
                forceStereo, capH);
    }

    /** Track options for picker: rows
     *  {type,label,groupIndex,trackIndex,selected,
     *  supported}. Exo from current tracks; IJK from
     *  track info. */
    java.util.List<String[]> trackOptions() {
        java.util.List<String[]> out =
                new java.util.ArrayList<>();
        if (p2 != null) {
            com.google.android.exoplayer2.Tracks tracks =
                    p2.getCurrentTracks();
            int gi = 0;
            for (com.google.android.exoplayer2.Tracks
                    .Group g : tracks.getGroups()) {
                for (int i = 0; i < g.length; i++) {
                    com.google.android.exoplayer2.Format f =
                            g.getTrackFormat(i);
                    out.add(new String[]{
                            String.valueOf(g.getType()),
                            trackLabel(f),
                            String.valueOf(gi),
                            String.valueOf(i),
                            g.isTrackSelected(i) ? "1" : "0",
                            g.isTrackSupported(i)
                                    ? "1" : "0"});
                }
                gi++;
            }
        } else if (ijk != null) {
            try {
                tv.danmaku.ijk.media.player.misc
                        .IjkTrackInfo[] tracks =
                        ijk.getTrackInfo();
                if (tracks != null)
                    for (int i = 0; i < tracks.length; i++) {
                        int type = tracks[i].getTrackType();
                        int exoType = type == 2 ? 1
                                : type == 1 ? 2
                                : type == 3 ? 3 : 0;
                        int sel = ijk.getSelectedTrack(type);
                        String lang = tracks[i].getLanguage();
                        out.add(new String[]{
                                String.valueOf(exoType),
                                (lang == null || lang.isEmpty()
                                        ? "Track " + (i + 1)
                                        : lang),
                                String.valueOf(i), "0",
                                sel == i ? "1" : "0", "1"});
                    }
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static String trackLabel(
            com.google.android.exoplayer2.Format f) {
        StringBuilder b = new StringBuilder();
        if (f.language != null && !f.language.isEmpty())
            b.append(f.language).append(' ');
        if (f.label != null && !f.label.isEmpty())
            b.append(f.label).append(' ');
        if (f.sampleMimeType != null)
            b.append(f.sampleMimeType).append(' ');
        if (f.width > 0)
            b.append(f.width).append('x').append(f.height)
                    .append(' ');
        if (f.channelCount > 0)
            b.append(f.channelCount).append("ch ");
        if (f.bitrate > 0)
            b.append(f.bitrate / 1000).append("kbps");
        String s = b.toString().trim();
        return s.isEmpty() ? "Track" : s;
    }

    boolean selectTrack(int type, int groupIndex,
            int trackIndex) {
        try {
            if (ijk != null) {
                ijk.selectTrack(groupIndex);
                return true;
            }
            if (p2 == null) return false;
            com.google.android.exoplayer2.Tracks tracks =
                    p2.getCurrentTracks();
            if (groupIndex < 0
                    || groupIndex >= tracks.getGroups().size())
                return false;
            com.google.android.exoplayer2.Tracks.Group g =
                    tracks.getGroups().get(groupIndex);
            if (!(p2.getTrackSelector() instanceof
                    com.google.android.exoplayer2
                            .trackselection
                            .DefaultTrackSelector))
                return false;
            com.google.android.exoplayer2.trackselection
                    .DefaultTrackSelector ts =
                    (com.google.android.exoplayer2
                            .trackselection
                            .DefaultTrackSelector)
                            p2.getTrackSelector();
            ts.setParameters(ts.buildUponParameters()
                    .setTrackTypeDisabled(type, false)
                    .clearOverridesOfType(type)
                    .addOverride(new com.google.android
                            .exoplayer2.trackselection
                            .TrackSelectionOverride(
                                    g.getMediaTrackGroup(),
                                    trackIndex)));
            return true;
        } catch (Throwable e) { return false; }
    }

    boolean audioSelected() {
        if (ijk != null) {
            try {
                return ijk.getSelectedTrack(
                        tv.danmaku.ijk.media.player.misc
                                .ITrackInfo
                                .MEDIA_TRACK_TYPE_AUDIO) >= 0;
            } catch (Throwable e) { return false; }
        }
        return p2 != null && p2.getCurrentTracks()
                .isTypeSelected(com.google.android
                        .exoplayer2.C.TRACK_TYPE_AUDIO);
    }
    boolean hasAudioTrack() {
        if (ijk != null) {
            for (String[] r : trackOptions())
                if ("1".equals(r[0])) return true;
            return false;
        }
        return p2 != null && p2.getCurrentTracks()
                .containsType(com.google.android
                        .exoplayer2.C.TRACK_TYPE_AUDIO);
    }
    long streamBitrateBps() {
        long best = 0;
        if (p2 != null) {
            for (com.google.android.exoplayer2.Tracks
                    .Group g : p2.getCurrentTracks()
                    .getGroups())
                for (int i = 0; i < g.length; i++)
                    if (g.isTrackSelected(i)) {
                        int br = g.getTrackFormat(i).bitrate;
                        if (br > best) best = br;
                    }
        }
        return best;
    }
    String tracksSummary() {
        StringBuilder b = new StringBuilder();
        for (String[] r : trackOptions()) {
            if (b.length() > 0) b.append("\n");
            b.append(r[0]).append(": ").append(r[1])
                    .append("1".equals(r[4])
                            ? " [selected]" : "")
                    .append("1".equals(r[5])
                            ? "" : " [unsupported]");
        }
        return b.toString();
    }

    AdaptiveLoadControl loadControl() { return loadControl; }
    int getPlaybackState() { return playbackState(); }
    long getCurrentPosition() { return positionMs(); }
    long getDuration() { return durationMs(); }
    long getBufferedPosition() { return bufferedPositionMs(); }
    boolean getPlayWhenReady() { return playWhenReady(); }
    void setPlaybackSpeed(float s) { setSpeed(s); }
    void setVideoSurfaceView(SurfaceView sv) {
        setSurfaceView(sv);
    }
    void clearVideoSurfaceView(SurfaceView sv) {
        clearSurface();
    }
    long getCurrentLiveOffset() {
        try {
            return p2 == null ? 0
                    : p2.getCurrentLiveOffset();
        } catch (Throwable e) { return 0; }
    }
    boolean isCurrentMediaItemLive() {
        return p2 != null && p2.isCurrentMediaItemLive();
    }
    boolean isCurrentMediaItemDynamic() {
        return p2 != null
                && p2.isCurrentMediaItemDynamic();
    }
    void seekToDefaultPosition() {
        if (p2 != null) p2.seekToDefaultPosition();
    }
    float selectedFrameRate() {
        if (p2 == null) return 0;
        for (com.google.android.exoplayer2.Tracks.Group g
                : p2.getCurrentTracks().getGroups()) {
            if (g.getType() != 2) continue;
            for (int i = 0; i < g.length; i++)
                if (g.isTrackSelected(i))
                    return g.getTrackFormat(i).frameRate;
        }
        return 0;
    }
    String engine() { return engine; }
}
