package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Playback engine built to survive real IPTV providers:
 *  - Media3 ExoPlayer: HLS, DASH, RTSP, SmoothStreaming, progressive
 *    (TS/MP4/MKV/AVI/FLV...), adaptive bitrate, decoder fallback.
 *  - Format fallback for live: .m3u8 -> .ts -> bare URL.
 *  - User-Agent rotation when a provider refuses a client.
 *  - Cross-protocol redirects, generous timeouts, keep-alive.
 *  - Stall watchdog + bounded retries, then external-player handoff.
 *  - Audio/subtitle track picker, speed, aspect, resume, auto-next.
 *  - One reused player instance across zaps for fast channel change.
 */
public class PlayerActivity extends Activity {
    private static final String[] UAS = {
            "EgyMayorStreamMuse/0.1 (Android)",
            "ExoPlayerLib/2.18.6",
            "VLC/3.0.20 LibVLC/3.0.20",
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36"
    };

    private ExoPlayer player;
    private SurfaceView surface;
    private TextView title, msg;
    private LinearLayout bar;
    private Store store;
    private ArrayList<String> urls, names, keys;
    private int idx, uaIdx, fmtIdx, retries;
    private boolean live, fill, readyOnce;
    private float speed = 1f;
    private int videoW, videoH;
    private long zapAt, lastPos, lastAdvanceAt;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideBar = () -> { if (bar != null) bar.setVisibility(View.GONE); };
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (player != null && player.isPlaying()) {
                long pos = player.getCurrentPosition();
                if (pos != lastPos) { lastPos = pos; lastAdvanceAt = System.currentTimeMillis(); }
                else if (System.currentTimeMillis() - lastAdvanceAt > 12000) {
                    msg.setText("Stream stalled — reconnecting…");
                    retryOrFallback("stall");
                }
            }
            ui.postDelayed(this, 2000);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store = new Store(this);
        try { speed = Float.parseFloat(store.setting("speed", "1.0")); }
        catch (Exception ignored) { }
        fill = "Fill".equals(store.setting("aspect", "Fit"));
        String uaName = store.setting("ua", "EgyMayorStreamMuse");
        for (int i = 0; i < UAS.length; i++)
            if (UAS[i].toLowerCase(java.util.Locale.US).contains(
                    uaName.toLowerCase(java.util.Locale.US).split(" ")[0])) uaIdx = i;
        urls = getIntent().getStringArrayListExtra("urls");
        names = getIntent().getStringArrayListExtra("names");
        keys = getIntent().getStringArrayListExtra("keys");
        idx = getIntent().getIntExtra("start", 0);
        live = getIntent().getBooleanExtra("live", false);
        if (urls == null || urls.isEmpty()) {
            Toast.makeText(this, "No stream to play", Toast.LENGTH_LONG).show();
            finish(); return;
        }
        try {
            buildUi();
            buildPlayer();
            start(idx, true);
        } catch (Exception e) {
            Toast.makeText(this, "Player failed to start: "
                    + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        ui.postDelayed(watchdog, 2000);
        showBar();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setBackground(Ui.scrim(true));
        title = Ui.text(this, "", 22, Ui.TXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        msg = Ui.text(this, "", 14, Ui.ERR, false);
        overlay.addView(title); overlay.addView(msg);
        overlay.setPadding(Ui.dp(this, 28), Ui.dp(this, 22),
                Ui.dp(this, 28), Ui.dp(this, 34));
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setBackground(Ui.scrim(false));
        addBtn("← Back", v -> { savePos(); finish(); });
        addBtn("◀◀ Prev", v -> zap(-1));
        addBtn("▶ ❚❚", v -> toggle());
        addBtn("Next ▶▶", v -> zap(1));
        addBtn("★", v -> Toast.makeText(this,
                store.toggleFav(keys.get(idx)) ? "★ Favourite" : "Removed favourite",
                Toast.LENGTH_SHORT).show());
        addBtn("Audio", v -> pickTrack(C.TRACK_TYPE_AUDIO, "Audio track"));
        addBtn("Subtitles", v -> pickTrack(C.TRACK_TYPE_TEXT, "Subtitles"));
        addBtn("Speed", v -> cycleSpeed());
        addBtn("Aspect", v -> { fill = !fill; applyAspect(); showBar(); });
        addBtn("Sleep", v -> sleepTimer());
        addBtn("PiP", v -> pip());
        addBtn("Info", v -> diagnostics());
        addBtn("External", v -> external());
        bar.setPadding(Ui.dp(this, 20), Ui.dp(this, 30),
                Ui.dp(this, 20), Ui.dp(this, 20));
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        root.setOnClickListener(v -> showBar());
        root.setOnContextClickListener(v -> { handleBack(); return true; });
        setContentView(root);
    }

    private void addBtn(String label, View.OnClickListener l) {
        Button btn = Ui.button(this, label);
        btn.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 8);
        bar.addView(btn, lp);
    }

    private void buildPlayer() {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(UAS[uaIdx])
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000);
        // Prefer software (FFmpeg) audio when present: boxes without AC3/DTS
        // hardware decoders otherwise play many channels silent.
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(
                    android.content.Context ctx, boolean floatOut, boolean playbackParams) {
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder b =
                        new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(ctx)
                                .setEnableFloatOutput(floatOut)
                                .setEnableAudioTrackPlaybackParams(playbackParams);
                if (store.settingBool("passthrough", false)) {
                    // Force AC3/E-AC3/DTS passthrough to TV/AVR.
                    b.setAudioCapabilities(new androidx.media3.exoplayer.audio.AudioCapabilities(
                            new int[]{android.media.AudioFormat.ENCODING_AC3,
                                    android.media.AudioFormat.ENCODING_E_AC3,
                                    android.media.AudioFormat.ENCODING_DTS,
                                    android.media.AudioFormat.ENCODING_DTS_HD,
                                    android.media.AudioFormat.ENCODING_PCM_16BIT}, 8));
                }
                return b.build();
            }
        };
        // Decoder choice: Software = FFmpeg audio preferred (fixes silent
        // AC3/DTS channels); Hardware = platform decoder preferred,
        // software only as fallback. Video is hardware either way.
        boolean swAudio = !"Hardware".equals(store.setting("decoder", "Software (FFmpeg audio)"));
        renderers.setExtensionRendererMode(swAudio
                        ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                        : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true);
        DefaultTrackSelector tracks = new DefaultTrackSelector(this);
        tracks.setParameters(tracks.buildUponParameters()
                .setPreferredAudioLanguage(store.setting("audio_lang", "ar"))
                .setPreferredTextLanguage(store.setting("text_lang", "ar"))
                .setTunnelingEnabled(store.settingBool("tunneling", false))
                .setMaxVideoSizeSd()); // cap decode cost on weak boxes; raised below if display is big
        if (getResources().getDisplayMetrics().widthPixels > 1280)
            tracks.setParameters(tracks.buildUponParameters().clearVideoSizeConstraints());
        String buf = store.setting("buffer", "Auto");
        int minBuf = buf.startsWith("Small") ? 8000 : buf.startsWith("Large") ? 30000 : 15000;
        int maxBuf = buf.startsWith("Small") ? 30000 : buf.startsWith("Large") ? 90000 : 50000;
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(minBuf, maxBuf, 1200, 3000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http))
                .setTrackSelector(tracks)
                .setLoadControl(load)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(30000)
                .build();
        player.setVideoSurfaceView(surface);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY && !readyOnce) {
                    readyOnce = true;
                    long ms = (System.nanoTime() - zapAt) / 1_000_000;
                    msg.setText("");
                    title.setText(names.get(idx) + (live ? "   ● LIVE" : "")
                            + "   · started in " + ms + " ms");
                    if (!live) {
                        long resume = store.resume(keys.get(idx));
                        if (resume > 0 && player.getDuration() > resume) player.seekTo(resume);
                    }
                    player.setPlaybackSpeed(speed);
                    checkAudio();
                }
                if (state == Player.STATE_ENDED) {
                    savePos();
                    if (!live && idx + 1 < urls.size()) zap(1);
                    else if (live) retryOrFallback("ended");
                }
            }
            @Override public void onPlayerError(PlaybackException e) {
                retryOrFallback(describe(e));
            }
            @Override public void onVideoSizeChanged(VideoSize vs) {
                videoW = vs.width; videoH = vs.height;
                applyAspect();
                if (store.settingBool("afr", true)) matchRefreshRate();
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (playing) { lastAdvanceAt = System.currentTimeMillis(); retries = 0; }
            }
        });
    }

    private static String describe(PlaybackException e) {
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS: return "server refused the stream (HTTP error)";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED: return "network connection failed";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT: return "network timed out";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED: return "decoder could not start";
            case PlaybackException.ERROR_CODE_DECODING_FAILED: return "decoding failed";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED: return "stream format not recognised";
            case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW: return "fell behind the live window";
            default: return e.getErrorCodeName();
        }
    }

    /** Live format variants: HLS, then TS, then bare. VOD: as given. */
    private String variant(String url, int fmt) {
        if (!live) return url;
        boolean tsFirst = "TS first".equals(store.setting("live_format", "HLS first"));
        String hls = url, ts = url.endsWith(".m3u8")
                ? url.substring(0, url.length() - 5) + ".ts" : url;
        String bare = url.endsWith(".m3u8") ? url.substring(0, url.length() - 5) : url;
        if (fmt == 0) return tsFirst ? ts : hls;
        if (fmt == 1) return tsFirst ? hls : ts;
        return bare;
    }

    private void start(int i, boolean fresh) {
        idx = i;
        if (fresh) { retries = 0; fmtIdx = 0; }
        readyOnce = false;
        zapAt = System.nanoTime();
        lastPos = -1; lastAdvanceAt = System.currentTimeMillis();
        title.setText(names.get(idx));
        msg.setText("Loading…");
        player.setMediaItem(MediaItem.fromUri(Uri.parse(variant(urls.get(idx), fmtIdx))));
        player.prepare();
        player.play();
    }

    private void retryOrFallback(String why) {
        retries++;
        if (live && fmtIdx < 2) {
            fmtIdx++;
            msg.setText("Trying " + (fmtIdx == 1 ? "TS format" : "direct stream") + " (" + why + ")…");
            start(idx, false);
        } else if (uaIdx < UAS.length - 1 && retries <= 4) {
            uaIdx++;
            fmtIdx = 0;
            msg.setText("Trying another player name (" + why + ")…");
            player.release();
            buildPlayer();
            start(idx, false);
        } else if (retries <= 6) {
            msg.setText("Retrying (" + why + ")…");
            ui.postDelayed(() -> start(idx, false), 1000);
        } else {
            msg.setText("Could not play this stream (" + why + "). "
                    + "Try External (VLC/MX), zap to another channel, or press Back.");
            showBar();
        }
    }

    private void zap(int dir) {
        savePos();
        int n = idx + dir;
        if (n < 0) n = urls.size() - 1;
        if (n >= urls.size()) n = 0;
        start(n, true);
        showBar();
    }

    private void toggle() {
        if (player.isPlaying()) { player.pause(); savePos(); } else player.play();
        showBar();
    }

    private void cycleSpeed() {
        float[] speeds = {0.75f, 1f, 1.25f, 1.5f, 2f};
        int cur = 1;
        for (int i = 0; i < speeds.length; i++) if (speeds[i] == speed) cur = i;
        speed = speeds[(cur + 1) % speeds.length];
        player.setPlaybackSpeed(speed);
        Toast.makeText(this, String.format(Locale.US, "Speed %.2f×", speed), Toast.LENGTH_SHORT).show();
        showBar();
    }

    private void pickTrack(int type, String label) {
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<TrackSelectionOverride> overrides = new ArrayList<>();
        labels.add(type == C.TRACK_TYPE_TEXT ? "Off" : "Auto");
        overrides.add(null);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(i);
                String s = (f.label != null ? f.label : "")
                        + (f.language != null ? " " + f.language : "")
                        + (f.codecs != null ? " " + f.codecs : "")
                        + (f.channelCount > 0 ? " " + f.channelCount + "ch" : "");
                labels.add(s.trim().isEmpty() ? "Track " + (labels.size()) : s.trim());
                overrides.add(new TrackSelectionOverride(g.getMediaTrackGroup(), i));
            }
        }
        if (labels.size() <= 1) {
            Toast.makeText(this, "No " + label.toLowerCase() + " tracks in this stream",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(label)
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    DefaultTrackSelector ts = (DefaultTrackSelector) player.getTrackSelector();
                    DefaultTrackSelector.Parameters.Builder b = ts.buildUponParameters();
                    b.clearOverridesOfType(type);
                    if (overrides.get(w) != null) b.addOverride(overrides.get(w));
                    if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(type, w == 0);
                    ts.setParameters(b);
                }).show();
    }


    /** Warn honestly when a stream has audio the box cannot decode. */
    private void checkAudio() {
        boolean hasAudio = false, supported = false;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            hasAudio = true;
            for (int i = 0; i < g.length; i++) if (g.isTrackSupported(i)) supported = true;
        }
        if (hasAudio && !supported)
            msg.setText("This channel's audio codec is not supported by this box yet. "
                    + "Try External (VLC/MX) — software audio decoding is coming.");
        else if (!hasAudio)
            msg.setText("This stream carries no audio track.");
    }

    /** AFR: switch display mode to the video frame rate when possible. */
    private void matchRefreshRate() {
        try {
            float fps = 0;
            for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                for (int i = 0; i < g.length; i++)
                    if (g.isTrackSelected(i)) fps = g.getTrackFormat(i).frameRate;
            }
            if (fps <= 0) return;
            android.view.Display display = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode best = null;
            for (android.view.Display.Mode m : display.getSupportedModes()) {
                float r = m.getRefreshRate();
                boolean match = Math.abs(r - fps) < 1.5f || Math.abs(r - fps * 2) < 1.5f;
                if (match && (best == null || m.getPhysicalWidth() > best.getPhysicalWidth()))
                    best = m;
            }
            if (best != null && best.getModeId() != display.getMode().getModeId()) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                getWindow().setAttributes(lp);
            }
        } catch (Exception ignored) { }
    }

    private void sleepTimer() {
        String[] opts = {"Off", "15 minutes", "30 minutes", "60 minutes", "90 minutes"};
        new AlertDialog.Builder(this).setTitle("Sleep timer")
                .setItems(opts, (d, w) -> {
                    ui.removeCallbacks(sleepRun);
                    if (w > 0) {
                        int mins = new int[]{0, 15, 30, 60, 90}[w];
                        ui.postDelayed(sleepRun, mins * 60000L);
                        Toast.makeText(this, "Sleep in " + mins + " minutes",
                                Toast.LENGTH_SHORT).show();
                    } else Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show();
                }).show();
    }

    private final Runnable sleepRun = () -> { savePos(); finish(); };

    private void pip() {
        try {
            android.app.PictureInPictureParams.Builder b =
                    new android.app.PictureInPictureParams.Builder();
            if (videoW > 0 && videoH > 0)
                b.setAspectRatio(new android.util.Rational(videoW, videoH));
            enterPictureInPictureMode(b.build());
        } catch (Exception e) {
            Toast.makeText(this, "Picture-in-picture not supported on this device",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void diagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append(names.get(idx)).append("\n");
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSelected(i)) continue;
                androidx.media3.common.Format f = g.getTrackFormat(i);
                if (g.getType() == C.TRACK_TYPE_VIDEO)
                    sb.append("Video: ").append(f.width).append("x").append(f.height)
                            .append(" ").append(f.codecs)
                            .append(f.frameRate > 0 ? " " + f.frameRate + "fps" : "")
                            .append(f.bitrate > 0 ? " " + (f.bitrate / 1000) + " kbps" : "")
                            .append("\n");
                else if (g.getType() == C.TRACK_TYPE_AUDIO)
                    sb.append("Audio: ").append(f.codecs)
                            .append(f.channelCount > 0 ? " " + f.channelCount + "ch" : "")
                            .append(f.sampleRate > 0 ? " " + f.sampleRate + " Hz" : "")
                            .append(f.language != null ? " " + f.language : "")
                            .append("\n");
            }
        }
        sb.append("Decoder: ").append("Hardware".equals(store.setting("decoder", "Software (FFmpeg audio)"))
                ? "Hardware (platform audio, software fallback)"
                : "Software audio (FFmpeg), hardware video").append("\n");
        sb.append("Passthrough: ").append(store.settingBool("passthrough", false) ? "On" : "Off").append("\n");
        sb.append("Buffered: ").append(player.getBufferedPercentage()).append("%");
        new AlertDialog.Builder(this).setTitle("Stream info")
                .setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    private void external() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(urls.get(idx)), "video/*");
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "No external player found. Install VLC or MX Player.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void applyAspect() {
        if (videoW <= 0 || videoH <= 0) return;
        FrameLayout parent = (FrameLayout) surface.getParent();
        int pw = parent.getWidth(), ph = parent.getHeight();
        if (pw == 0 || ph == 0) { ui.post(this::applyAspect); return; }
        float va = (float) videoW / videoH, pa = (float) pw / ph;
        int w, h;
        if (fill) { w = pw; h = ph; }
        else if (va > pa) { w = pw; h = (int) (pw / va); }
        else { h = ph; w = (int) (ph * va); }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
        surface.setLayoutParams(lp);
    }

    private void showBar() {
        bar.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideBar);
        ui.postDelayed(hideBar, 4000);
    }

    private void savePos() {
        if (!live && player != null)
            store.setResume(keys.get(idx), player.getCurrentPosition(), player.getDuration());
    }

    /** Back: hide controls first, then leave to the lists. */
    private void handleBack() {
        if (bar != null && bar.getVisibility() == View.VISIBLE) {
            ui.removeCallbacks(hideBar);
            bar.setVisibility(View.GONE);
        } else {
            savePos();
            finish();
        }
    }

    @Override public void onBackPressed() { handleBack(); }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_BUTTON_PRESS
                && (e.getButtonState() & MotionEvent.BUTTON_BACK) != 0) {
            handleBack();
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_CHANNEL_UP: case KeyEvent.KEYCODE_DPAD_UP:
                if (live) { zap(1); return true; } break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN: case KeyEvent.KEYCODE_DPAD_DOWN:
                if (live) { zap(-1); return true; } break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE:
                toggle(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (bar.getVisibility() == View.GONE) { showBar(); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!live) { player.seekForward(); showBar(); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!live) { player.seekBack(); showBar(); return true; }
                break;
        }
        return super.onKeyDown(code, e);
    }

    @Override protected void onPause() {
        super.onPause();
        savePos();
        if (player != null && !isInPictureInPictureMode()) player.pause();
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip) {
        super.onPictureInPictureModeChanged(inPip);
        bar.setVisibility(inPip ? View.GONE : View.VISIBLE);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (player != null) player.release();
        super.onDestroy();
    }
}
