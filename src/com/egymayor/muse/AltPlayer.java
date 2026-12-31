package com.egymayor.muse;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fast old-version engines beside Media3 1.11.2:
 *  ExoPlayer2 2.19.1, IJK GSY FFmpeg 6.1.7 and
 *  mpv 1.5.1, one version each. Plain stock player,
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
    private dev.jdtech.mpv.MPVLib mpv;
    private boolean mpvReady;
    private int ijkBufferPct;
    private boolean released;

    private AltPlayer(String engine, Callback cb) {
        this.engine = engine;
        this.cb = cb;
    }

    static AltPlayer create(Context ctx, String engine,
            SurfaceView surface, String url, String mime,
            String ua, String referer, boolean videoSw,
            int[] durationsMs, int targetBytes,
            boolean live, String audioLang, String textLang,
            int capH, long startPosMs, Callback cb) {
        AltPlayer a = new AltPlayer(engine, cb);
        if (StartLogic.ijkEngine(engine))
            a.startIjk(ctx, surface, url, ua, referer,
                    StartLogic.ijkVideoSw(engine, videoSw),
                    audioLang, startPosMs);
        else if (StartLogic.ENGINE_MPV.equals(engine))
            a.startMpv(ctx, surface, url, ua, referer,
                    videoSw, durationsMs, targetBytes,
                    audioLang, textLang, startPosMs);
        else
            a.start2(ctx, surface, url, mime, ua, referer,
                    videoSw, durationsMs, targetBytes, live,
                    audioLang, textLang, capH, startPosMs);
        return a;
    }

    private static int sourceKind(String url, String mime) {
        String u = url == null ? "" : url.toLowerCase(
                java.util.Locale.US);
        String m = mime == null ? "" : mime;
        if (u.startsWith("rtsp://") || u.startsWith("rtsps://"))
            return 4;
        if (m.contains("mpegurl") || u.contains(".m3u8"))
            return 1;
        if (m.contains("dash") || u.contains(".mpd"))
            return 2;
        if (m.contains("smoothstreaming")
                || u.contains(".ism"))
            return 3;
        return 0;
    }

    // ---- ExoPlayer2 2.19.1 ----------------------------
    private void start2(Context ctx, SurfaceView surface,
            String url, String mime, String ua,
            String referer, boolean videoSw,
            int[] d, int targetBytes, boolean live,
            String audioLang, String textLang, int capH,
            long startPosMs) {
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
        p2.setMediaSource(source, startPosMs);
        p2.prepare();
        p2.play();
    }

    private static com.google.android.exoplayer2.mediacodec
            .MediaCodecSelector selector2(boolean videoSw) {
        return (mimeType, secure, tunneling) -> {
            List<com.google.android.exoplayer2.mediacodec
                    .MediaCodecInfo> infos = new ArrayList<>(
                    com.google.android.exoplayer2.mediacodec
                            .MediaCodecSelector.DEFAULT
                            .getDecoderInfos(mimeType, secure,
                                    tunneling));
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
        java.io.File out = new java.io.File(
                ctx.getDir("ijk", Context.MODE_PRIVATE),
                abi);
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
                if (dst.length() == ze.getSize())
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

    private void startIjk(Context ctx, SurfaceView surface,
            String url, String ua, String referer,
            boolean videoSw, String audioLang,
            long startPosMs) {
        preloadIjk(ctx);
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
        // HW frame pacing through the msg queue: direct
        // MediaCodec output broke up on Allwinner while
        // IJK was the only engine that opened the channel.
        if (!videoSw)
            ijk.setOption(player, "mediacodec-sync", 1);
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
        ijk.setOption(player, "max-buffer-size",
                15 * 1024 * 1024);
        ijk.setOption(player, "min-frames", 25);
        // Framedrop only for FFmpeg SW video (it cannot
        // keep up at 1080p); on MediaCodec HW it tore
        // the picture on late frames.
        ijk.setOption(player, "framedrop", videoSw ? 1 : 0);
        ijk.setOption(player, "start-on-prepared", 1);
        ijk.setOption(format, "reconnect", 1);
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
            if (startPosMs > 0) mp.seekTo(startPosMs);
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
            cb.onError("IJK start: " + e.getMessage());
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


    // ---- mpv 1.5.1 (libmpv, FFmpeg codecs; HW via
    // MediaCodec copy, SW via FFmpeg; audio FFmpeg
    // decoded to AudioTrack, stereo downmix so AC3/
    // DTS/EAC3 are audible on TV speakers) ---------
    private void startMpv(Context ctx, SurfaceView surface,
            String url, String ua, String referer,
            boolean videoSw, int[] d, int targetBytes,
            String audioLang, String textLang,
            long startPosMs) {
        try {
            mpv = dev.jdtech.mpv.MPVLib.create(ctx);
            if (mpv == null) {
                cb.onError("mpv create failed");
                return;
            }
            mpv.setOptionString("vo", "gpu");
            mpv.setOptionString("gpu-context", "android");
            mpv.setOptionString("hwdec", videoSw
                    ? "no" : "mediacodec-copy");
            mpv.setOptionString("ao", "audiotrack");
            mpv.setOptionString("audio-channels", "stereo");
            mpv.setOptionString("volume", "100");
            mpv.setOptionString("mute", "no");
            mpv.setOptionString("cache", "yes");
            // Fast start: never wait to fill the whole
            // cushion before first picture (HLS timed
            // out at 6s on Ahmed's box, v0.9.167).
            mpv.setOptionString("cache-pause-initial",
                    "no");
            mpv.setOptionString("cache-pause-wait", "1");
            mpv.setOptionString("network-timeout", "10");
            mpv.setOptionString("tls-verify", "no");
            mpv.setOptionString("ytdl", "no");
            mpv.setOptionString("cache-secs",
                    String.valueOf(Math.max(5, d[1] / 1000)));
            mpv.setOptionString("demuxer-max-bytes",
                    String.valueOf(Math.max(8 * 1024 * 1024,
                            targetBytes)));
            mpv.setOptionString("demuxer-readahead-secs",
                    String.valueOf(Math.max(5, d[1] / 1000)));
            mpv.setOptionString("user-agent", ua);
            if (referer != null && !referer.isEmpty())
                mpv.setOptionString("http-header-fields",
                        "Referer: " + referer);
            if (audioLang != null && !audioLang.isEmpty())
                mpv.setOptionString("alang", audioLang);
            if ("off".equals(textLang))
                mpv.setOptionString("sid", "no");
            else if (textLang != null && !textLang.isEmpty())
                mpv.setOptionString("slang", textLang);
            if (startPosMs > 0)
                mpv.setOptionString("start",
                        String.valueOf(startPosMs / 1000.0));
            mpv.addObserver(
                    new dev.jdtech.mpv.MPVLib.EventObserver() {
                @Override public void event(int e) {
                    if (released) return;
                    if (e == dev.jdtech.mpv.MPVLib.MpvEvent
                            .MPV_EVENT_FILE_LOADED) {
                        mpvReady = true;
                        reportMpvCodecs(videoSw);
                        cb.onBuffering(false);
                        cb.onReady();
                    } else if (e == dev.jdtech.mpv.MPVLib
                            .MpvEvent
                            .MPV_EVENT_PLAYBACK_RESTART) {
                        cb.onBuffering(false);
                        cb.onFirstFrame();
                    } else if (e == dev.jdtech.mpv.MPVLib
                            .MpvEvent
                            .MPV_EVENT_VIDEO_RECONFIG) {
                        reportMpvSize();
                    }
                }
                @Override public void eventEndFile(
                        int reason, int error) {
                    if (released) return;
                    // mpv end-file: 0 EOF, 4 error.
                    if (reason == 4)
                        cb.onError("mpv error " + error);
                    else if (reason == 0) cb.onEnded();
                }
                @Override public void eventProperty(
                        String name, boolean value) {
                    if (released) return;
                    if ("paused-for-cache".equals(name))
                        cb.onBuffering(value);
                }
            });
            mpv.init();
            mpv.observeProperty("paused-for-cache", 3);
            if (surface != null)
                mpv.attachSurface(surface.getHolder()
                        .getSurface());
            mpv.command(new String[]{"loadfile", url});
        } catch (Throwable e) {
            cb.onError("mpv start: " + e.getMessage());
        }
    }

    private void reportMpvSize() {
        if (mpv == null) return;
        Long w = mpv.getPropertyLong("dwidth");
        Long h = mpv.getPropertyLong("dheight");
        if (w == null || w <= 0)
            w = mpv.getPropertyLong("width");
        if (h == null || h <= 0)
            h = mpv.getPropertyLong("height");
        if (w != null && h != null && w > 0 && h > 0)
            cb.onVideoSize(w.intValue(), h.intValue());
    }

    private void reportMpvCodecs(boolean videoSw) {
        if (mpv == null) return;
        String hw = mpv.getPropertyString("hwdec-current");
        String vc = mpv.getPropertyString("video-codec");
        cb.onDecoder(true, videoSw || hw == null
                || hw.isEmpty() || "no".equals(hw)
                ? "FFmpeg" : "MediaCodec",
                vc == null ? "" : "video/" + vc);
        String ac = mpv.getPropertyString("audio-codec");
        Long aid = mpv.getPropertyLong("aid");
        boolean hasAudio = aid != null && aid > 0;
        cb.onDecoder(false, hasAudio ? "FFmpeg" : "none",
                hasAudio && ac != null
                        ? StartLogic.ijkAudioMime(ac) : "");
        reportMpvSize();
    }

    // ---- unified transport ----------------------------
    void release() {
        released = true;
        try { if (p2 != null) p2.release(); }
        catch (Throwable ignored) { }
        try { if (ijk != null) ijk.release(); }
        catch (Throwable ignored) { }
        try {
            if (mpv != null) {
                mpv.detachSurface();
                mpv.destroy();
            }
        } catch (Throwable ignored) { }
        p2 = null;
        ijk = null;
        mpv = null;
        mpvReady = false;
    }

    void play() {
        if (p2 != null) p2.play();
        if (ijk != null) ijk.start();
        if (mpv != null) mpv.setPropertyBoolean("pause", false);
    }

    void pause() {
        if (p2 != null) p2.pause();
        if (ijk != null) ijk.pause();
        if (mpv != null) mpv.setPropertyBoolean("pause", true);
    }

    boolean isPlaying() {
        if (ijk != null) return ijk.isPlaying();
        if (mpv != null) {
            Boolean paused = mpv.getPropertyBoolean("pause");
            Boolean idle = mpv.getPropertyBoolean("core-idle");
            return mpvReady && !Boolean.TRUE.equals(paused)
                    && !Boolean.TRUE.equals(idle);
        }
        return p2 != null && p2.isPlaying();
    }

    long positionMs() {
        if (ijk != null) return ijk.getCurrentPosition();
        if (mpv != null) {
            Double t = mpv.getPropertyDouble("time-pos");
            return t == null || t < 0 ? 0
                    : (long) (t * 1000);
        }
        return p2 != null ? p2.getCurrentPosition() : 0;
    }

    long durationMs() {
        if (ijk != null)
            return Math.max(0, ijk.getDuration());
        if (mpv != null) {
            Double t = mpv.getPropertyDouble("duration");
            return t == null || t < 0 ? 0
                    : (long) (t * 1000);
        }
        long d = p2 != null ? p2.getDuration() : 0;
        return d < 0 ? 0 : d;
    }

    long bufferedAheadMs() {
        if (ijk != null) {
            long d = durationMs();
            return d <= 0 ? 0 : Math.max(0,
                    d * ijkBufferPct / 100 - positionMs());
        }
        if (mpv != null) {
            Double t = mpv.getPropertyDouble(
                    "demuxer-cache-time");
            return t == null ? 0 : Math.max(0,
                    (long) (t * 1000) - positionMs());
        }
        long b = p2 != null ? p2.getBufferedPosition() : 0;
        return Math.max(0, b - positionMs());
    }

    void seekTo(long ms) {
        if (p2 != null) p2.seekTo(ms);
        if (ijk != null) ijk.seekTo(ms);
        if (mpv != null) mpv.command(new String[]{
                "seek", String.valueOf(ms / 1000.0),
                "absolute"});
    }

    void setSpeed(float speed) {
        if (p2 != null) p2.setPlaybackSpeed(speed);
        if (ijk != null) ijk.setSpeed(speed);
        if (mpv != null)
            mpv.setPropertyDouble("speed", speed);
    }

    boolean hasVideoTrack() {
        if (ijk != null)
            return ijk.getVideoWidth() > 0;
        if (mpv != null) {
            Long vid = mpv.getPropertyLong("vid");
            Long w = mpv.getPropertyLong("width");
            return (vid != null && vid > 0)
                    || (w != null && w > 0);
        }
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
