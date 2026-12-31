package com.egymayor.muse;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fast old-version engines beside Media3 1.11.2:
 *  shaded Media3 1.8.1 (com.egymayor.muse.media3v181.*,
 *  build-time relocation, zero runtime overhead) and
 *  ExoPlayer2 2.19.1 (own package). Plain stock player,
 *  platform audio only (no second FFmpeg native stack),
 *  same UA/Referer/form/buffer durations as the current
 *  engine, explicit source factories (no reflective
 *  DefaultMediaSourceFactory). Fullscreen + Auto test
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
    private com.egymayor.muse.media3v181.exoplayer.ExoPlayer p181;
    private com.google.android.exoplayer2.ExoPlayer p2;
    private tv.danmaku.ijk.media.player.IjkMediaPlayer ijk;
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
        if (StartLogic.ENGINE_IJK.equals(engine))
            a.startIjk(ctx, surface, url, ua, referer,
                    videoSw, startPosMs);
        else if (StartLogic.ENGINE_MEDIA3_181.equals(engine))
            a.start181(ctx, surface, url, mime, ua, referer,
                    videoSw, durationsMs, targetBytes, live,
                    audioLang, textLang, capH, startPosMs);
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

    // ---- shaded Media3 1.8.1 --------------------------
    private void start181(Context ctx, SurfaceView surface,
            String url, String mime, String ua,
            String referer, boolean videoSw,
            int[] d, int targetBytes, boolean live,
            String audioLang, String textLang, int capH,
            long startPosMs) {
        com.egymayor.muse.media3v181.datasource
                .DefaultHttpDataSource.Factory http =
                new com.egymayor.muse.media3v181.datasource
                        .DefaultHttpDataSource.Factory()
                        .setUserAgent(ua)
                        .setAllowCrossProtocolRedirects(true)
                        .setConnectTimeoutMs(5000)
                        .setReadTimeoutMs(12000);
        if (referer != null && !referer.isEmpty())
            http.setDefaultRequestProperties(
                    Collections.singletonMap(
                            "Referer", referer));
        com.egymayor.muse.media3v181.exoplayer
                .DefaultRenderersFactory renderers =
                new com.egymayor.muse.media3v181.exoplayer
                        .DefaultRenderersFactory(ctx);
        renderers.setExtensionRendererMode(
                com.egymayor.muse.media3v181.exoplayer
                        .DefaultRenderersFactory
                        .EXTENSION_RENDERER_MODE_OFF)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(selector181(videoSw));
        com.egymayor.muse.media3v181.exoplayer.trackselection
                .DefaultTrackSelector tracks =
                new com.egymayor.muse.media3v181.exoplayer
                        .trackselection.DefaultTrackSelector(ctx);
        com.egymayor.muse.media3v181.exoplayer.trackselection
                .DefaultTrackSelector.Parameters.Builder tb =
                tracks.buildUponParameters()
                        .setPreferredAudioLanguage(audioLang)
                        .setPreferredTextLanguage(
                                "off".equals(textLang)
                                        ? null : textLang)
                        .setTrackTypeDisabled(
                                com.egymayor.muse.media3v181
                                        .common.C.TRACK_TYPE_TEXT,
                                "off".equals(textLang))
                        .setTunnelingEnabled(false);
        if (capH > 0) tb.setMaxVideoSize(capH * 16 / 9, capH);
        tracks.setParameters(tb);
        com.egymayor.muse.media3v181.exoplayer
                .DefaultLoadControl load =
                new com.egymayor.muse.media3v181.exoplayer
                        .DefaultLoadControl.Builder()
                        .setBufferDurationsMs(d[0], d[1],
                                d[2], d[3])
                        .setTargetBufferBytes(
                                Math.max(1, targetBytes))
                        .setPrioritizeTimeOverSizeThresholds(
                                true)
                        .build();
        p181 = new com.egymayor.muse.media3v181.exoplayer
                .ExoPlayer.Builder(ctx, renderers)
                .setTrackSelector(tracks)
                .setLoadControl(load)
                .setWakeMode(com.egymayor.muse.media3v181
                        .common.C.WAKE_MODE_NETWORK)
                .build();
        p181.addListener(new com.egymayor.muse.media3v181
                .common.Player.Listener() {
            @Override public void onPlaybackStateChanged(
                    int state) {
                if (released) return;
                if (state == com.egymayor.muse.media3v181
                        .common.Player.STATE_BUFFERING)
                    cb.onBuffering(true);
                else if (state == com.egymayor.muse
                        .media3v181.common.Player.STATE_READY) {
                    cb.onBuffering(false);
                    cb.onReady();
                } else if (state == com.egymayor.muse
                        .media3v181.common.Player.STATE_ENDED)
                    cb.onEnded();
            }
            @Override public void onPlayerError(
                    com.egymayor.muse.media3v181.common
                            .PlaybackException e) {
                if (!released) cb.onError(errorText(
                        e.errorCode, e));
            }
            @Override public void onRenderedFirstFrame() {
                if (!released) cb.onFirstFrame();
            }
            @Override public void onVideoSizeChanged(
                    com.egymayor.muse.media3v181.common
                            .VideoSize s) {
                if (!released && s.width > 0)
                    cb.onVideoSize(s.width, s.height);
            }
        });
        p181.addAnalyticsListener(
                new com.egymayor.muse.media3v181.exoplayer
                        .analytics.AnalyticsListener() {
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
                    com.egymayor.muse.media3v181.common
                            .Format f,
                    com.egymayor.muse.media3v181.exoplayer
                            .DecoderReuseEvaluation r) {
                if (!released && f.sampleMimeType != null)
                    cb.onDecoder(false, "",
                            f.sampleMimeType);
            }
        });
        com.egymayor.muse.media3v181.common.MediaItem.Builder
                ib = new com.egymayor.muse.media3v181.common
                        .MediaItem.Builder()
                        .setUri(Uri.parse(url));
        if (mime != null && !mime.isEmpty())
            ib.setMimeType(mime);
        com.egymayor.muse.media3v181.common.MediaItem item =
                ib.build();
        com.egymayor.muse.media3v181.exoplayer.source
                .MediaSource source;
        switch (sourceKind(url, mime)) {
            case 1:
                source = new com.egymayor.muse.media3v181
                        .exoplayer.hls.HlsMediaSource
                        .Factory(http)
                        .setAllowChunklessPreparation(false)
                        .createMediaSource(item);
                break;
            case 2:
                source = new com.egymayor.muse.media3v181
                        .exoplayer.dash.DashMediaSource
                        .Factory(http).createMediaSource(item);
                break;
            case 3:
                source = new com.egymayor.muse.media3v181
                        .exoplayer.smoothstreaming
                        .SsMediaSource.Factory(http)
                        .createMediaSource(item);
                break;
            case 4:
                source = new com.egymayor.muse.media3v181
                        .exoplayer.rtsp.RtspMediaSource
                        .Factory().setUserAgent(ua)
                        .setForceUseRtpTcp(true)
                        .createMediaSource(item);
                break;
            default:
                source = new com.egymayor.muse.media3v181
                        .exoplayer.source
                        .ProgressiveMediaSource.Factory(http,
                        new com.egymayor.muse.media3v181
                                .extractor
                                .DefaultExtractorsFactory())
                        .createMediaSource(item);
        }
        if (surface != null) p181.setVideoSurfaceView(surface);
        p181.setMediaSource(source, startPosMs);
        p181.prepare();
        p181.play();
    }

    private static com.egymayor.muse.media3v181.exoplayer
            .mediacodec.MediaCodecSelector selector181(
                    boolean videoSw) {
        return (mimeType, secure, tunneling) -> {
            List<com.egymayor.muse.media3v181.exoplayer
                    .mediacodec.MediaCodecInfo> infos =
                    new ArrayList<>(com.egymayor.muse
                            .media3v181.exoplayer.mediacodec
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
    private void startIjk(Context ctx, SurfaceView surface,
            String url, String ua, String referer,
            boolean videoSw, long startPosMs) {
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
        ijk.setOption(player, "packet-buffering", 1);
        ijk.setOption(player, "max-buffer-size",
                15 * 1024 * 1024);
        ijk.setOption(player, "min-frames", 25);
        ijk.setOption(player, "framedrop", 1);
        ijk.setOption(player, "start-on-prepared", 1);
        ijk.setOption(format, "reconnect", 1);
        ijk.setOption(format, "user_agent", ua);
        String headers = "User-Agent: " + ua + "\r\n"
                + (referer == null || referer.isEmpty()
                        ? "" : "Referer: " + referer
                                + "\r\n");
        ijk.setOption(format, "headers", headers);
        ijk.setOnPreparedListener(mp -> {
            if (released) return;
            cb.onDecoder(true, videoSw
                    ? "FFmpeg" : "MediaCodec", "");
            cb.onDecoder(false, "FFmpeg", "");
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
                cb.onBuffering(true);
            return true;
        });
        ijk.setOnBufferingUpdateListener(
                (mp, pct) -> ijkBufferPct = pct);
        ijk.setOnVideoSizeChangedListener(
                (mp, w, h, sarNum, sarDen) -> {
                    if (!released && w > 0)
                        cb.onVideoSize(w, h);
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

    // ---- unified transport ----------------------------
    void release() {
        released = true;
        try { if (p181 != null) p181.release(); }
        catch (Throwable ignored) { }
        try { if (p2 != null) p2.release(); }
        catch (Throwable ignored) { }
        try { if (ijk != null) ijk.release(); }
        catch (Throwable ignored) { }
        p181 = null;
        p2 = null;
        ijk = null;
    }

    void play() {
        if (p181 != null) p181.play();
        if (p2 != null) p2.play();
        if (ijk != null) ijk.start();
    }

    void pause() {
        if (p181 != null) p181.pause();
        if (p2 != null) p2.pause();
        if (ijk != null) ijk.pause();
    }

    boolean isPlaying() {
        if (ijk != null) return ijk.isPlaying();
        return p181 != null ? p181.isPlaying()
                : p2 != null && p2.isPlaying();
    }

    long positionMs() {
        if (ijk != null) return ijk.getCurrentPosition();
        return p181 != null ? p181.getCurrentPosition()
                : p2 != null ? p2.getCurrentPosition() : 0;
    }

    long durationMs() {
        if (ijk != null)
            return Math.max(0, ijk.getDuration());
        long d = p181 != null ? p181.getDuration()
                : p2 != null ? p2.getDuration() : 0;
        return d < 0 ? 0 : d;
    }

    long bufferedAheadMs() {
        if (ijk != null) {
            long d = durationMs();
            return d <= 0 ? 0 : Math.max(0,
                    d * ijkBufferPct / 100 - positionMs());
        }
        long b = p181 != null ? p181.getBufferedPosition()
                : p2 != null ? p2.getBufferedPosition() : 0;
        return Math.max(0, b - positionMs());
    }

    void seekTo(long ms) {
        if (p181 != null) p181.seekTo(ms);
        if (p2 != null) p2.seekTo(ms);
        if (ijk != null) ijk.seekTo(ms);
    }

    void setSpeed(float speed) {
        if (p181 != null) p181.setPlaybackSpeed(speed);
        if (p2 != null) p2.setPlaybackSpeed(speed);
        if (ijk != null) ijk.setSpeed(speed);
    }

    boolean hasVideoTrack() {
        if (ijk != null)
            return ijk.getVideoWidth() > 0;
        if (p181 != null) {
            for (com.egymayor.muse.media3v181.common.Tracks
                    .Group g : p181.getCurrentTracks()
                            .getGroups())
                if (g.getType() == com.egymayor.muse
                        .media3v181.common.C.TRACK_TYPE_VIDEO)
                    return true;
            return false;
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
