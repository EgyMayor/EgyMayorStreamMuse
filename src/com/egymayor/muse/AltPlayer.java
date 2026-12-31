package com.egymayor.muse;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fast old-version engines beside Media3 1.11.2:
 *  ExoPlayer2 2.19.1 and IJK GSY FFmpeg 6.1.7,
 *  one version each. Plain stock player,
 *  platform audio only (no second FFmpeg native stack),
 *  same UA/Referer/form/buffer durations as the current
 *  engine, explicit source factories (no reflective
 *  DefaultMediaSourceFactory). Fullscreen manual Player menu
 *  only in this prototype: preview/hand-back stay
 *  current Media3/Built-in, Apply never stores these. */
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
    }

    private final String engine;
    private final Callback cb;
    private com.google.android.exoplayer2.ExoPlayer p2;
    private tv.danmaku.ijk.media.player.IjkMediaPlayer ijk;
    private int ijkBufferPct;
    private boolean released;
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
        this.cb = cb;
    }

    static AltPlayer create(Context ctx, String engine,
            SurfaceView surface, String url, String mime,
            String ua, String referer, boolean videoSw,
            int[] durationsMs, int targetBytes,
            boolean live, String audioLang, String textLang,
            int capH, long startPosMs,
            boolean switchEdge, Callback cb) {
        AltPlayer a = new AltPlayer(engine, cb);
        a.surfaceView = surface;
        if (StartLogic.ijkEngine(engine))
            a.startIjkAsync(ctx, surface, url, ua, referer,
                    StartLogic.ijkVideoSw(engine, videoSw),
                    audioLang, startPosMs, durationsMs,
                    targetBytes, switchEdge);
        else
            a.start2(ctx, surface, url, mime, ua, referer,
                    videoSw, durationsMs, targetBytes, live,
                    audioLang, textLang, capH, startPosMs,
                    switchEdge);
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
                        .setConnectTimeoutMs(5000)
                        .setReadTimeoutMs(12000);
        if (referer != null && !referer.isEmpty())
            http.setDefaultRequestProperties(
                    Collections.singletonMap(
                            "Referer", referer));
        com.google.android.exoplayer2.DefaultRenderersFactory
                renderers = new com.google.android
                        .exoplayer2.DefaultRenderersFactory(ctx);
        renderers.setExtensionRendererMode(
                com.google.android.exoplayer2
                        .DefaultRenderersFactory
                        .EXTENSION_RENDERER_MODE_OFF)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(selector2(videoSw));
        com.google.android.exoplayer2.trackselection
                .DefaultTrackSelector tracks =
                new com.google.android.exoplayer2
                        .trackselection.DefaultTrackSelector(ctx);
        com.google.android.exoplayer2.trackselection
                .DefaultTrackSelector.Parameters.Builder tb =
                tracks.buildUponParameters()
                        .setPreferredAudioLanguage(audioLang)
                        .setPreferredTextLanguage(
                                "off".equals(textLang)
                                        ? null : textLang)
                        .setRendererDisabled(
                                com.google.android.exoplayer2
                                        .C.TRACK_TYPE_TEXT,
                                "off".equals(textLang))
                        .setTunnelingEnabled(false);
        if (capH > 0) tb.setMaxVideoSize(capH * 16 / 9, capH);
        tracks.setParameters(tb);
        com.google.android.exoplayer2.DefaultLoadControl load =
                new com.google.android.exoplayer2
                        .DefaultLoadControl.Builder()
                        .setBufferDurationsMs(d[0], d[1],
                                d[2], d[3])
                        .setTargetBufferBytes(
                                Math.max(1, targetBytes))
                        .setPrioritizeTimeOverSizeThresholds(
                                true)
                        .build();
        p2 = new com.google.android.exoplayer2.ExoPlayer
                .Builder(ctx, renderers)
                .setTrackSelector(tracks)
                .setLoadControl(load)
                .setWakeMode(com.google.android.exoplayer2
                        .C.WAKE_MODE_NETWORK)
                .build();
        p2.addListener(new com.google.android.exoplayer2
                .Player.Listener() {
            @Override public void onPlaybackStateChanged(
                    int state) {
                if (released) return;
                if (state == com.google.android.exoplayer2
                        .Player.STATE_BUFFERING)
                    cb.onBuffering(true);
                else if (state == com.google.android
                        .exoplayer2.Player.STATE_READY) {
                    cb.onBuffering(false);
                    cb.onReady();
                } else if (state == com.google.android
                        .exoplayer2.Player.STATE_ENDED)
                    cb.onEnded();
            }
            @Override public void onPlayerError(
                    com.google.android.exoplayer2
                            .PlaybackException e) {
                if (!released) cb.onError(errorText(
                        e.errorCode, e));
            }
            @Override public void onRenderedFirstFrame() {
                if (!released) cb.onFirstFrame();
            }
            @Override public void onVideoSizeChanged(
                    com.google.android.exoplayer2.video
                            .VideoSize s) {
                if (!released && s.width > 0)
                    cb.onVideoSize(s.width, s.height);
            }
        });
        p2.addAnalyticsListener(new com.google.android
                .exoplayer2.analytics.AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(
                    EventTime t, String name, long a,
                    long b) {
                if (!released) cb.onDecoder(true, name, "");
            }
            @Override public void onAudioDecoderInitialized(
                    EventTime t, String name, long a,
                    long b) {
                if (!released) cb.onDecoder(false, name, "");
            }
            @Override public void onAudioInputFormatChanged(
                    EventTime t,
                    com.google.android.exoplayer2.Format f,
                    com.google.android.exoplayer2.decoder
                            .DecoderReuseEvaluation r) {
                if (!released && f.sampleMimeType != null)
                    cb.onDecoder(false, "",
                            f.sampleMimeType);
            }
        });
        com.google.android.exoplayer2.MediaItem.Builder ib =
                new com.google.android.exoplayer2.MediaItem
                        .Builder().setUri(Uri.parse(url));
        if (mime != null && !mime.isEmpty())
            ib.setMimeType(mime);
        if (live) {
            // Same live-edge offset family as Media3:
            // cushion is the target behind the edge,
            // except an explicit player switch starts
            // at the edge (4s target, widen to 16s).
            int target = switchEdge ? 4000
                    : Math.max(1000,
                    Math.min(30000, d != null
                            && d.length > 0 ? d[0] : 8000));
            ib.setLiveTargetOffsetMs(target)
                    .setLiveMinOffsetMs(
                            Math.max(1000, target / 2))
                    .setLiveMaxOffsetMs(switchEdge
                            ? 16000 : target * 2);
        }
        com.google.android.exoplayer2.MediaItem item =
                ib.build();
        com.google.android.exoplayer2.source.MediaSource
                source;
        switch (sourceKind(url, mime)) {
            case 1:
                source = new com.google.android.exoplayer2
                        .source.hls.HlsMediaSource.Factory(http)
                        .setAllowChunklessPreparation(false)
                        .createMediaSource(item);
                break;
            case 2:
                source = new com.google.android.exoplayer2
                        .source.dash.DashMediaSource
                        .Factory(http).createMediaSource(item);
                break;
            case 3:
                source = new com.google.android.exoplayer2
                        .source.smoothstreaming.SsMediaSource
                        .Factory(http).createMediaSource(item);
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
                        .Factory(http, new com.google.android
                                .exoplayer2.extractor
                                .DefaultExtractorsFactory())
                        .createMediaSource(item);
        }
        if (surface != null) p2.setVideoSurfaceView(surface);
        p2.setVolume(1f);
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
            // Same query plan as Media3: exact, then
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

    /** Same HW-first / SW-first rank as current Media3. */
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
        // OpenSL ES audio output by default: the SDL/
        // AudioTrack route played picture with no sound
        // on Ahmed's box. IJK AudioTrack row keeps the
        // old route for boxes where OpenSL is silent.
        ijk.setOption(player, "opensles",
                StartLogic.ijkOpenSl(engine) ? 1 : 0);
        ijk.setOption(player, "overlay-format",
                tv.danmaku.ijk.media.player.IjkMediaPlayer
                        .SDL_FCC_RV32);
        ijk.setOption(player, "packet-buffering", 1);
        // Same buffer durations/size as Media3/Exo2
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
            ijk.setVolume(1f, 1f);
        } catch (Throwable ignored) { }
        ijk.setOnPreparedListener(mp -> {
            if (released) return;
            // Select the audio track explicitly: prepared
            // with none selected played silent while Info
            // claimed FFmpeg audio. Report the real codec.
            String audioCodec = selectIjkAudio(audioLang);
            cb.onDecoder(true, videoSw
                    ? "FFmpeg" : "MediaCodec", "");
            cb.onDecoder(false,
                    audioCodec == null ? "none" : "FFmpeg",
                    audioCodec == null ? "" : audioCodec);
            try { ijk.setVolume(1f, 1f); }
            catch (Throwable ignored) { }
            if (startPosMs > 0) seekTo(startPosMs);
            cb.onBuffering(false);
            cb.onReady();
        });
        ijk.setOnInfoListener((mp, what, extra) -> {
            if (released) return true;
            if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer
                    .MEDIA_INFO_VIDEO_RENDERING_START)
                cb.onFirstFrame();
            else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer.MEDIA_INFO_BUFFERING_START)
                cb.onBuffering(true);
            else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer.MEDIA_INFO_BUFFERING_END)
                cb.onBuffering(false);
            else if (what == tv.danmaku.ijk.media.player
                    .IMediaPlayer
                    .MEDIA_INFO_VIDEO_TRACK_LAGGING)
                // Lagging is not buffering: reporting it as
                // rebuffer hid the broken-picture cause.
                cb.onBuffering(false);
            return true;
        });
        ijk.setOnBufferingUpdateListener(
                (mp, pct) -> ijkBufferPct = pct);
        ijk.setOnVideoSizeChangedListener(
                (mp, w, h, sarNum, sarDen) -> {
                    if (released || w <= 0) return;
                    int[] s = StartLogic.ijkEffectiveSize(
                            w, h, sarNum, sarDen);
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
     *  excluded: effects stayed on the stale Media3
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
        released = true;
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
        final tv.danmaku.ijk.media.player.IjkMediaPlayer
                ijkOld = ijk;
        p2 = null;
        ijk = null;
        if (ijkOld == null) return;
        if (RELEASE_PENDING.getAndIncrement() == 0)
            releasePendingSinceMs =
                    System.currentTimeMillis();
        RELEASE_POOL.execute(() -> {
            try {
                if (ijkOld != null) ijkOld.release();
            } catch (Throwable ignored) { }
            if (RELEASE_PENDING.decrementAndGet() <= 0)
                releasePendingSinceMs = 0;
        });
    }

    void play() {
        if (p2 != null) p2.play();
        if (ijk != null) ijk.start();
    }

    void pause() {
        if (p2 != null) p2.pause();
        if (ijk != null) ijk.pause();
    }

    boolean isPlaying() {
        if (ijk != null) return ijk.isPlaying();
        return p2 != null && p2.isPlaying();
    }

    long positionMs() {
        if (ijk != null) return ijk.getCurrentPosition();
        return p2 != null ? p2.getCurrentPosition() : 0;
    }

    long durationMs() {
        if (ijk != null)
            return Math.max(0, ijk.getDuration());
        long d = p2 != null ? p2.getDuration() : 0;
        return d < 0 ? 0 : d;
    }

    long bufferedAheadMs() {
        if (ijk != null) {
            long d = durationMs();
            return d <= 0 ? 0 : Math.max(0,
                    d * ijkBufferPct / 100 - positionMs());
        }
        long b = p2 != null ? p2.getBufferedPosition() : 0;
        return Math.max(0, b - positionMs());
    }

    void seekTo(long ms) {
        if (p2 != null) p2.seekTo(ms);
        if (ijk != null) {
            // Verify the landing (onSeekComplete or the
            // 2s check): IJK silently ignored seeks on
            // some containers and playback resumed at
            // the old position with no error.
            ijkSeekTargetMs = Math.max(0, ms);
            ijkSeekRetries = 0;
            ijk.seekTo(ms);
            scheduleIjkSeekVerify();
        }
    }

    void setSpeed(float speed) {
        if (p2 != null) p2.setPlaybackSpeed(speed);
        if (ijk != null) ijk.setSpeed(speed);
    }

    boolean hasVideoTrack() {
        if (ijk != null)
            return ijk.getVideoWidth() > 0;
        if (p2 != null) {
            for (com.google.android.exoplayer2.Tracks.Group g
                    : p2.getCurrentTracks().getGroups())
                if (g.getType() == com.google.android
                        .exoplayer2.C.TRACK_TYPE_VIDEO)
                    return true;
        }
        return false;
    }

    String engine() { return engine; }
}
