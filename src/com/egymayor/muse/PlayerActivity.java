package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.TeeAudioProcessor;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Playback built to survive real IPTV providers, absorbing EgyMayor
 * Stream 1.1.48's survival layer:
 *  - Two engines: Media3 ExoPlayer (HLS/DASH/RTSP/SmoothStreaming/
 *    progressive) and the platform MediaPlayer ("Built-in"). Auto policy:
 *    live → Built-in first, movies/series → Media3; per-item and per-host
 *    learned engine overrides the default, a manual picker overrides all.
 *    One automatic engine switch per open, never a loop.
 *  - Silent-audio probe (TeeAudioProcessor byte/peak tap on decoded PCM):
 *    0 bytes after 4 s or near-zero peak after 12 s escalates decoder
 *    mode (FFmpeg ↔ platform), then engine; working mode is remembered
 *    per audio mime. AC3/E-AC3/DTS/TrueHD are forced to decoded PCM in
 *    Auto (passthrough only when the user explicitly enabled it), since
 *    passthrough played silent on real boxes. Built-in has no PCM tap,
 *    so silent detection there relies on error/no-picture only.
 *  - No-picture detection (READY but no rendered first frame in 8 s live
 *    / 6 s VOD → switch engine), platform-decoder-first ordering for
 *    video, TS AUD/non-IDR extractor flags for direct .ts.
 *  - Fallback ladder: no-Range safe mode → URL form (.m3u8↔.ts live,
 *    container↔.m3u8 VOD) → engine switch → User-Agent rotation →
 *    reconnect → mark channel dead (zapping skips dead; 16 s of advancing
 *    playback clears the mark). Winning form/UA/engine are learned.
 *  - Adaptive buffer learning per account, preview carry-over adoption,
 *    volume boost past system max, brightness, colour keys, numeric
 *    zap + last-channel, VOD seek bar, per-item track-language and
 *    aspect memory, INFO diagnostics.
 *
 * Intent contract (MainActivity): urls/names/keys/start/live as before,
 * plus optional "acctId" (buffer-learning key; falls back to host) and
 * "carryKey" (adopt Learn's handed-over preview player when it matches
 * the start item's key; see Learn.handOver).
 */
public class PlayerActivity extends Activity {
    private static final String[] UAS = {
            "EgyMayorStreamMuse/0.1 (Android)",
            "ExoPlayerLib/2.18.6",
            "VLC/3.0.20 LibVLC/3.0.20",
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36"
    };

    private static final int KIND_ERROR = 0, KIND_STALL = 1, KIND_SILENT = 2,
            KIND_NOPICTURE = 3, KIND_ENDED = 4;

    private ExoPlayer player;
    private MediaPlayer mp;
    private SurfaceView surface;
    private boolean surfaceReady, pendingBuiltIn;
    private TextView title, msg, timeCur, timeDur;
    private LinearLayout bar, seekRow;
    private SeekBar seekBar;
    private Button engineBtn, boostBtn, speedBtn;
    private int attemptsThisItem;
    private long readyMs = -1, firstFrameMs = -1;
    private Store store;
    private ArrayList<String> urls, names, keys;
    private int idx, prevIdx = -1, uaIdx, defaultUaIdx, fmtIdx;
    private boolean live, fill, readyOnce, renderedFrame, userPaused, gaveUp;
    private boolean quran, repeatOne;
    private Button repeatBtn;
    private float speed = 1f;
    private int videoW, videoH;
    private long zapAt, readyAt, startAt, lastPos, lastAdvanceAt, lastLadderAt;
    private long advancingMs, pendingSeekMs;
    private int attemptGen;

    // Per-open ladder state (reset on every fresh item, never loops).
    private String engine = Learn.ENGINE_MEDIA3;
    private boolean autoSwitched, silentFlipDone, vodAltDone, noRangeDone;
    private boolean bufStepped, amodeApplied, learnedDone, healthDone, adopted;
    private int uaRotations, reconnects, stallCount;
    private final boolean[] fmtTried = new boolean[3];
    private String host = "", acctKey = "", effectiveBuffer = "Auto";
    private boolean swAudio = true;
    private String curAudioLang = "", curTextLang = "";

    // ExoPlayer build fingerprint: rebuild only when one of these changes.
    private int builtUa = -1;
    private boolean builtSw, builtNoRange, probeInstalled;
    private String builtBuffer = "";

    // Silent-audio probe (Media3 only; see class doc).
    private volatile long probeBytes;
    private volatile int probePeak, probeEncoding;
    private String audioMime = "", videoDecoder = "", audioDecoder = "";

    private int boostDb;
    private LoudnessEnhancer loudness;
    private int loudnessSession = -1;

    private String digitBuf = "";
    private boolean resumed = true, mpBuffering;
    private String lastErrorHint = "";
    private boolean scrubbing;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideBar = () -> { if (bar != null) bar.setVisibility(View.GONE); };
    private final Runnable sleepRun = () -> { savePos(); finish(); };
    private final Runnable digitCommit = this::commitDigits;
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            tick();
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store = new Store(this);
        try { speed = Float.parseFloat(store.setting("speed", "1.0")); }
        catch (Exception ignored) { }
        String uaName = store.setting("ua", "EgyMayorStreamMuse");
        // Explicit mapping: "Browser" matched none of the UA strings
        // and silently fell back to the default.
        defaultUaIdx = "ExoPlayer".equals(uaName) ? 1
                : "VLC".equals(uaName) ? 2
                : "Browser".equals(uaName) ? 3 : 0;
        uaIdx = defaultUaIdx;
        urls = getIntent().getStringArrayListExtra("urls");
        names = getIntent().getStringArrayListExtra("names");
        keys = getIntent().getStringArrayListExtra("keys");
        idx = getIntent().getIntExtra("start", 0);
        live = getIntent().getBooleanExtra("live", false);
        quran = getIntent().getBooleanExtra("quran", false);
        if (urls == null || urls.isEmpty() || names == null || keys == null
                || idx < 0 || idx >= urls.size()) {
            Learn.releaseCarry();
            Toast.makeText(this, "No stream to play", Toast.LENGTH_LONG).show();
            finish(); return;
        }
        float bright = -1f;
        try { bright = Float.parseFloat(store.setting("brightness", "-1")); }
        catch (Exception ignored) { }
        if (bright > 0f) setBrightness(bright);
        try {
            buildUi();
            String carryKey = getIntent().getStringExtra("carryKey");
            ExoPlayer carried = carryKey != null && carryKey.equals(keys.get(idx))
                    ? Learn.adopt(carryKey) : null;
            if (carried == null) Learn.releaseCarry();
            if (carried != null) adoptCarried(carried);
            else startFresh(idx);
        } catch (Exception e) {
            Toast.makeText(this, "Player failed to start: "
                    + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        ui.postDelayed(watchdog, 1000);
        showBar();
    }

    /** Preview carry-over: take over the running player, no reconnect. */
    private void adoptCarried(ExoPlayer carried) {
        resetOpenState(idx);
        engine = Learn.ENGINE_MEDIA3;
        adopted = true;
        player = carried;
        probeInstalled = false; // Main built it without our PCM tap
        builtUa = uaIdx; builtSw = swAudio;
        builtBuffer = effectiveBuffer; builtNoRange = Learn.noRange(store, host);
        player.addListener(exoListener);
        player.addAnalyticsListener(analytics);
        player.setVideoSurfaceView(surface);
        zapAt = System.nanoTime();
        startAt = lastAdvanceAt = System.currentTimeMillis();
        lastPos = -1;
        player.setVolume(1f);
        player.setPlaybackSpeed(speed);
        VideoSize vs = player.getVideoSize();
        videoW = vs.width; videoH = vs.height;
        applyAspect();
        title.setText((idx + 1) + ". " + names.get(idx) + (live ? "   ● LIVE" : ""));
        if (player.getPlaybackState() == Player.STATE_READY) {
            // Already rendering in the preview: onRenderedFirstFrame will
            // not fire again and there is no probe, so don't let the
            // no-picture/silent watchers false-trigger on this attempt.
            readyOnce = true;
            readyAt = System.currentTimeMillis();
            renderedFrame = player.isPlaying() && videoW > 0;
            msg.setText("");
        } else {
            msg.setText("Loading…");
        }
        player.play();
        updateEngineBtn();
        updateSeekRow();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                surfaceReady = true;
                if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    if (pendingBuiltIn) { pendingBuiltIn = false; startBuiltIn(); }
                    else if (mp != null) try { mp.setSurface(h.getSurface()); }
                            catch (Exception ignored) { }
                } else if (player != null) {
                    player.setVideoSurfaceView(surface);
                }
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) {
                applyAspect();
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                surfaceReady = false;
                if (mp != null) try { mp.setSurface(null); } catch (Exception ignored) { }
                if (player != null) try { player.clearVideoSurfaceView(surface); }
                        catch (Exception ignored) { }
            }
        });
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
        overlay.setPadding(Ui.dp(this, 28), Ui.dp(this, 18),
                Ui.dp(this, 28), Ui.dp(this, 34));
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(Ui.scrim(false));

        seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        timeCur = Ui.text(this, "0:00", 14, Ui.TXT, false);
        timeDur = Ui.text(this, "0:00", 14, Ui.DIM, false);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) {
                    long d = durMs();
                    if (d > 0) timeCur.setText(fmtTime(d * p / 1000));
                    showBar();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                scrubbing = false;
                long d = durMs();
                if (d > 0) seekToMs(d * sb.getProgress() / 1000);
                showBar();
            }
        });
        seekRow.addView(timeCur);
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seekRow.addView(timeDur);
        seekRow.setPadding(Ui.dp(this, 24), Ui.dp(this, 26),
                Ui.dp(this, 24), 0);
        bar.addView(seekRow);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        addBtn(btnRow, "Back", v -> { savePos(); finish(); });
        addBtn(btnRow, "Previous", v -> zap(-1));
        addBtn(btnRow, "Play / Pause", v -> toggle());
        addBtn(btnRow, "Next", v -> zap(1));
        addBtn(btnRow, "Favourite", v -> Toast.makeText(this,
                store.toggleFav(keys.get(idx)) ? "★ Favourite" : "Removed favourite",
                Toast.LENGTH_SHORT).show());
        repeatBtn = addBtn(btnRow, "Repeat: Off", v -> {
            repeatOne = !repeatOne;
            repeatBtn.setText(repeatOne ? "Repeat: One" : "Repeat: Off");
            Toast.makeText(this, repeatOne
                    ? "Repeat this " + (quran && !live ? "surah" : "item")
                    : "Repeat off", Toast.LENGTH_SHORT).show();
            showBar();
        });
        engineBtn = addBtn(btnRow, "Engine: Auto", v -> pickEngine());
        addBtn(btnRow, "Audio", v -> pickTrack(C.TRACK_TYPE_AUDIO, "Audio track"));
        addBtn(btnRow, "Subtitles", v -> pickTrack(C.TRACK_TYPE_TEXT, "Subtitles"));
        speedBtn = addBtn(btnRow, speedLabel(), v -> cycleSpeed());
        addBtn(btnRow, "Aspect", v -> toggleAspect());
        boostBtn = addBtn(btnRow, "Boost: Off", v -> pickBoost());
        addBtn(btnRow, "Brightness", v -> pickBrightness());
        addBtn(btnRow, "Sleep", v -> sleepTimer());
        addBtn(btnRow, "Picture in picture", v -> pip());
        addBtn(btnRow, "Info", v -> diagnostics());
        addBtn(btnRow, "External player", v -> external());
        // Cyclic D-pad focus in the player menu row: Right on the
        // last button wraps to the first, Left on the first wraps
        // to the last (menus must be cyclic — Ahmed).
        int nb = btnRow.getChildCount();
        for (int i = 0; i < nb; i++) {
            View btn = btnRow.getChildAt(i);
            if (btn.getId() == View.NO_ID)
                btn.setId(View.generateViewId());
        }
        for (int i = 0; i < nb; i++) {
            View btn = btnRow.getChildAt(i);
            btn.setNextFocusRightId(
                    btnRow.getChildAt(StartLogic.cycleIndex(i, 1, nb)).getId());
            btn.setNextFocusLeftId(
                    btnRow.getChildAt(StartLogic.cycleIndex(i, -1, nb)).getId());
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(btnRow);
        btnRow.setPadding(Ui.dp(this, 20), Ui.dp(this, 10),
                Ui.dp(this, 20), Ui.dp(this, 20));
        bar.addView(scroll);
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        root.setOnClickListener(v -> showBar());
        root.setOnContextClickListener(v -> { handleBack(); return true; });
        root.setOnHoverListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_HOVER_ENTER) showBar();
            return false;
        });
        setContentView(root);
    }

    private Button addBtn(LinearLayout row, String label, View.OnClickListener l) {
        Button btn = Ui.button(this, label);
        btn.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        lp.rightMargin = Ui.dp(this, 8);
        row.addView(btn, lp);
        return btn;
    }

    // ------------------------------------------------------------------
    // Opening an item
    // ------------------------------------------------------------------
    private void resetOpenState(int i) {
        idx = i;
        attemptsThisItem = 0;
        readyMs = firstFrameMs = -1;
        host = Learn.hostOf(urls.get(idx));
        String acct = getIntent().getStringExtra("acctId");
        acctKey = acct != null && acct.length() > 0 ? acct
                : host.length() > 0 ? host : "default";
        autoSwitched = silentFlipDone = vodAltDone = noRangeDone = false;
        bufStepped = amodeApplied = gaveUp = userPaused = false;
        uaRotations = reconnects = stallCount = 0;
        for (int k = 0; k < fmtTried.length; k++) fmtTried[k] = false;
        int learnedFmt = Learn.learnedFmt(store, keys.get(idx));
        fmtIdx = learnedFmt >= 0 && learnedFmt <= 2 ? learnedFmt : 0;
        if (!live && fmtIdx > 1) fmtIdx = 0;
        int learnedUa = Learn.learnedUa(store, host);
        uaIdx = learnedUa >= 0 && learnedUa < UAS.length ? learnedUa : defaultUaIdx;
        String lb = Learn.learnedBuffer(store, acctKey);
        effectiveBuffer = lb.length() > 0 ? lb : bufferLevel(store.setting("buffer", "Auto"));
        swAudio = !"Hardware".equals(store.setting("decoder", "Software (FFmpeg audio)"));
        String aspect = Learn.learnedAspect(store, keys.get(idx));
        fill = aspect.length() > 0 ? "Fill".equals(aspect)
                : "Fill".equals(store.setting("aspect", "Fit"));
        String tracks = Learn.learnedTracks(store, keys.get(idx));
        String[] parts = tracks.split("\\|", -1);
        curAudioLang = parts.length > 0 && parts[0].length() > 0
                ? parts[0] : store.setting("audio_lang", "ar");
        curTextLang = parts.length > 1 && parts[1].length() > 0
                ? parts[1] : store.setting("text_lang", "ar");
        pendingSeekMs = live ? 0 : store.resume(keys.get(idx));
    }

    private static String bufferLevel(String setting) {
        if (setting != null && setting.startsWith("Small")) return "Small";
        if (setting != null && setting.startsWith("Large")) return "Large";
        return "Auto";
    }

    private String chooseEngine() {
        String mode = store.setting("engine", Learn.ENGINE_AUTO);
        if (Learn.isEngine(mode)) return mode; // manual choice wins
        if (quran) return Learn.ENGINE_MEDIA3; // audio-only path
        String learned = Learn.learnedEngine(store, keys.get(idx), host);
        if (learned.length() > 0) return learned;
        return live ? Learn.ENGINE_BUILTIN : Learn.ENGINE_MEDIA3;
    }

    private void startFresh(int i) {
        if (adopted && i != idx) {
            // Leaving the carried item: rebuild next Media3 use so the
            // silent-audio probe is installed for the rest of the session.
            adopted = false;
            builtUa = -1;
        }
        resetOpenState(i);
        engine = chooseEngine();
        title.setText((idx + 1) + ". " + names.get(idx));
        msg.setText("Loading…");
        updateEngineBtn();
        updateSeekRow();
        startEngine();
    }

    /** (Re)start the current item on the current engine/form/UA. */
    private void startEngine() {
        attemptGen++;
        attemptsThisItem++;
        readyOnce = false;
        renderedFrame = false;
        mpBuffering = false;
        learnedDone = healthDone = false;
        advancingMs = 0;
        zapAt = System.nanoTime();
        startAt = System.currentTimeMillis();
        lastPos = -1;
        lastAdvanceAt = startAt;
        probeBytes = 0;
        probePeak = 0;
        audioMime = "";
        videoW = videoH = 0;
        if (Learn.ENGINE_BUILTIN.equals(engine)) {
            if (player != null) {
                try { player.clearVideoSurfaceView(surface); } catch (Exception ignored) { }
                player.stop();
            }
            startBuiltIn();
        } else {
            stopBuiltIn();
            ensureExo();
            applyTrackPrefs();
            player.setVideoSurfaceView(surface);
            player.setMediaItem(MediaItem.fromUri(Uri.parse(variant(urls.get(idx), fmtIdx))));
            player.prepare();
            if (!userPaused) player.play();
        }
    }

    private void onReadyCommon() {
        readyOnce = true;
        readyAt = System.currentTimeMillis();
        long ms = (System.nanoTime() - zapAt) / 1_000_000;
        readyMs = ms;
        msg.setText("");
        title.setText((idx + 1) + ". " + names.get(idx) + (live ? "   ● LIVE" : "")
                + "   · " + engine + " · started in " + ms + " ms");
        if (!adopted) {
            Learn.rememberFmt(store, keys.get(idx), fmtIdx);
            Learn.rememberUa(store, host, uaIdx);
        }
        updateSeekRow();
    }

    // ------------------------------------------------------------------
    // Media3 engine
    // ------------------------------------------------------------------
    private final Player.Listener exoListener = new Player.Listener() {
        @Override public void onPlaybackStateChanged(int state) {
            if (Learn.ENGINE_BUILTIN.equals(engine)) return;
            if (state == Player.STATE_READY && !readyOnce) {
                onReadyCommon();
                if (!live && pendingSeekMs > 0 && player.getDuration() > pendingSeekMs)
                    player.seekTo(pendingSeekMs);
                pendingSeekMs = 0;
                player.setPlaybackSpeed(speed);
                applyBoost(player.getAudioSessionId());
                checkAudio();
                applyLearnedAmode();
            }
            if (state == Player.STATE_ENDED && !gaveUp) {
                if (repeatOne && !live) {
                    player.seekTo(0);
                    player.play();
                    return;
                }
                savePos();
                if (!live && idx + 1 < urls.size()) zap(1);
                else if (live) ladder("stream ended", KIND_ENDED);
                else { msg.setText("Finished."); showBar(); }
            }
        }
        @Override public void onPlayerError(PlaybackException e) {
            if (Learn.ENGINE_BUILTIN.equals(engine) || gaveUp) return;
            lastErrorHint = causeText(e);
            ladder(describe(e), KIND_ERROR);
        }
        @Override public void onVideoSizeChanged(VideoSize vs) {
            videoW = vs.width; videoH = vs.height;
            applyAspect();
            if (store.settingBool("afr", true)) matchRefreshRate();
        }
        @Override public void onRenderedFirstFrame() {
            renderedFrame = true;
            if (firstFrameMs < 0)
                firstFrameMs = (System.nanoTime() - zapAt) / 1_000_000;
        }
        @Override public void onAudioSessionIdChanged(int sessionId) {
            applyBoost(sessionId);
        }
        @Override public void onIsPlayingChanged(boolean playing) {
            if (playing) lastAdvanceAt = System.currentTimeMillis();
        }
    };

    private final AnalyticsListener analytics = new AnalyticsListener() {
        @Override public void onVideoDecoderInitialized(EventTime t, String name,
                                                        long initMs, long totalMs) {
            videoDecoder = name;
        }
        @Override public void onAudioDecoderInitialized(EventTime t, String name,
                                                        long initMs, long totalMs) {
            audioDecoder = name;
        }
    };

    private static String causeText(PlaybackException e) {
        StringBuilder sb = new StringBuilder();
        Throwable c = e.getCause();
        int depth = 0;
        while (c != null && depth++ < 4) {
            if (c.getMessage() != null) sb.append(' ').append(c.getMessage());
            c = c.getCause();
        }
        return sb.toString();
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

    private void ensureExo() {
        boolean noRange = Learn.noRange(store, host);
        if (player != null && builtUa == uaIdx && builtSw == swAudio
                && builtBuffer.equals(effectiveBuffer) && builtNoRange == noRange)
            return;
        if (player != null) player.release();
        buildPlayer(noRange);
        builtUa = uaIdx; builtSw = swAudio;
        builtBuffer = effectiveBuffer; builtNoRange = noRange;
        adopted = false;
    }

    private void buildPlayer(boolean noRange) {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(UAS[uaIdx])
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(StartLogic.connectTimeoutMs(live))
                .setReadTimeoutMs(StartLogic.readTimeoutMs(live));
        // PCM tap for silent-audio detection: count decoded bytes + peak.
        // Encoded passthrough buffers carry no peak; those are bytes-only.
        TeeAudioProcessor tee = new TeeAudioProcessor(new TeeAudioProcessor.AudioBufferSink() {
            @Override public void flush(int sampleRate, int channelCount, int encoding) {
                probeEncoding = encoding;
            }
            @Override public void handleBuffer(ByteBuffer buf) {
                ByteBuffer b = buf.duplicate();
                int n = b.remaining();
                probeBytes += n;
                int scanned = 0;
                if (probeEncoding == android.media.AudioFormat.ENCODING_PCM_16BIT) {
                    while (b.remaining() >= 2 && scanned++ < 4096) {
                        int v = Math.abs((int) b.getShort());
                        if (v > probePeak) probePeak = v;
                    }
                } else if (probeEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                    while (b.remaining() >= 4 && scanned++ < 4096) {
                        int v = (int) (Math.abs(b.getFloat()) * 32768f);
                        if (v > probePeak) probePeak = v;
                    }
                } else if (n > 0 && probePeak == 0) {
                    probePeak = 32768; // encoded data flowing; peak unknowable
                }
            }
        });
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(
                    android.content.Context ctx, boolean floatOut, boolean playbackParams) {
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder b =
                        new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(ctx)
                                .setEnableFloatOutput(floatOut)
                                .setEnableAudioTrackPlaybackParams(playbackParams)
                                .setAudioProcessors(new AudioProcessor[]{tee});
                if (store.settingBool("passthrough", false)) {
                    // User explicitly wants AC3/E-AC3/DTS passthrough to TV/AVR.
                    b.setAudioCapabilities(new androidx.media3.exoplayer.audio.AudioCapabilities(
                            new int[]{android.media.AudioFormat.ENCODING_AC3,
                                    android.media.AudioFormat.ENCODING_E_AC3,
                                    android.media.AudioFormat.ENCODING_DTS,
                                    android.media.AudioFormat.ENCODING_DTS_HD,
                                    android.media.AudioFormat.ENCODING_PCM_16BIT}, 8));
                } else {
                    // Auto: force AC3/E-AC3/DTS/TrueHD to decoded PCM
                    // (FFmpeg/platform). Passthrough played silent on
                    // real boxes; PCM also feeds the silent probe.
                    b.setAudioCapabilities(new androidx.media3.exoplayer.audio.AudioCapabilities(
                            new int[]{android.media.AudioFormat.ENCODING_PCM_16BIT}, 8));
                }
                return b.build();
            }
        };
        // Decoder choice: Software = FFmpeg audio preferred (fixes silent
        // AC3/DTS channels); Hardware = platform decoder preferred,
        // software only as fallback. Video is hardware either way.
        renderers.setExtensionRendererMode(swAudio
                        ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                        : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(platformFirstSelector());
        DefaultTrackSelector tracks = new DefaultTrackSelector(this);
        tracks.setParameters(tracks.buildUponParameters()
                .setPreferredAudioLanguage(curAudioLang)
                .setPreferredTextLanguage("off".equals(curTextLang) ? null : curTextLang)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, "off".equals(curTextLang))
                .setTunnelingEnabled(store.settingBool("tunneling", false))
                .setMaxVideoSizeSd()); // cap decode cost on weak boxes; raised below if display is big
        if (getResources().getDisplayMetrics().widthPixels > 1280)
            tracks.setParameters(tracks.buildUponParameters().clearVideoSizeConstraints());
        // Fast start (v0.9.13): begin on a small startup buffer and
        // grow the cushion while playing; buffer level still sets
        // how much is kept / required after a rebuffer.
        int[] buf = StartLogic.bufferDurationsMs(effectiveBuffer, live, quran);
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(buf[0], buf[1], buf[2], buf[3])
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        // TS: AUD / non-IDR keyframes for direct .ts from IPTV panels.
        // (Applies to progressive extraction; HLS uses its own extractor.)
        // No-Range safe mode: Matroska must not seek for cues (that needs
        // HTTP Range); Media3 1.4.1 exposes no chunkless-preparation
        // switch, so cue-seek-off + retry is the safe mode.
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                        | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);
        if (noRange)
            extractors.setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);
        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this, extractors)
                        .setDataSourceFactory(http)
                        .setLoadErrorHandlingPolicy(
                                new DefaultLoadErrorHandlingPolicy(
                                        StartLogic.loadRetryCount(live))))
                .setTrackSelector(tracks)
                .setLoadControl(load)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(30000)
                .build();
        probeInstalled = true;
        player.addListener(exoListener);
        player.addAnalyticsListener(analytics);
    }

    /**
     * Platform (vendor) video decoders first, Google/Android software
     * decoders last: vendor-first fixes green-cast/no-picture channels
     * where the software decoder was picked ahead of the box's own.
     * Audio keeps Media3's default order (FFmpeg preference is handled
     * by the extension renderer mode).
     */
    private static MediaCodecSelector platformFirstSelector() {
        return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
            List<MediaCodecInfo> infos = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if (mimeType == null || !mimeType.startsWith("video/") || infos.size() < 2)
                return infos;
            List<MediaCodecInfo> sorted = new ArrayList<>(infos);
            sorted.sort((a, b) -> Integer.compare(decoderRank(a), decoderRank(b)));
            return sorted;
        };
    }

    private static int decoderRank(MediaCodecInfo i) {
        String n = i.name == null ? "" : i.name.toLowerCase(Locale.US);
        if (n.startsWith("omx.google") || n.startsWith("c2.android")) return 3;
        if (i.vendor && i.hardwareAccelerated) return 0;
        if (i.hardwareAccelerated) return 1;
        return 2;
    }

    private void applyTrackPrefs() {
        if (player == null || !(player.getTrackSelector() instanceof DefaultTrackSelector))
            return;
        DefaultTrackSelector ts = (DefaultTrackSelector) player.getTrackSelector();
        DefaultTrackSelector.Parameters.Builder b = ts.buildUponParameters();
        b.clearOverridesOfType(C.TRACK_TYPE_AUDIO);
        b.clearOverridesOfType(C.TRACK_TYPE_TEXT);
        b.setPreferredAudioLanguage(curAudioLang);
        b.setPreferredTextLanguage("off".equals(curTextLang) ? null : curTextLang);
        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, "off".equals(curTextLang));
        ts.setParameters(b);
    }

    /** If this audio mime previously needed the other decoder mode, flip once. */
    private void applyLearnedAmode() {
        if (amodeApplied || audioMime.length() == 0
                || !Learn.ENGINE_MEDIA3.equals(engine)) return;
        String learned = Learn.learnedAmode(store, audioMime);
        if (learned.length() == 0) return;
        boolean wantSw = "SW".equals(learned);
        if (wantSw == swAudio) return;
        amodeApplied = true;
        swAudio = wantSw;
        if (!live) pendingSeekMs = curPosMs();
        msg.setText("Using remembered " + (wantSw ? "software" : "hardware")
                + " audio decoder for this codec…");
        startEngine();
    }

    /** Warn honestly when a stream has audio the box cannot decode. */
    private void checkAudio() {
        if (!Learn.ENGINE_MEDIA3.equals(engine) || player == null) return;
        boolean hasAudio = false, supported = false;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            hasAudio = true;
            for (int i = 0; i < g.length; i++) {
                if (g.isTrackSelected(i))
                    audioMime = g.getTrackFormat(i).sampleMimeType == null
                            ? "" : g.getTrackFormat(i).sampleMimeType;
                if (g.isTrackSupported(i)) supported = true;
            }
        }
        if (hasAudio && !supported && !gaveUp) {
            if (!autoSwitched) {
                msg.setText("This channel's audio codec is not supported here — trying the other engine…");
                switchEngine("unsupported audio codec");
            } else {
                msg.setText("This channel's audio codec is not supported by this box. "
                        + "Try External (VLC/MX).");
            }
        } else if (!hasAudio) {
            msg.setText("This stream carries no audio track.");
        }
    }

    // ------------------------------------------------------------------
    // Built-in (platform MediaPlayer) engine
    // ------------------------------------------------------------------
    private void ensureMp() {
        if (mp != null) return;
        mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build());
        mp.setOnPreparedListener(p -> {
            if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp) return;
            videoW = p.getVideoWidth();
            videoH = p.getVideoHeight();
            applyAspect();
            onReadyCommon();
            selectLearnedBuiltInTracks();
            if (!live && pendingSeekMs > 0 && p.getDuration() > pendingSeekMs)
                try { p.seekTo((int) pendingSeekMs); } catch (Exception ignored) { }
            pendingSeekMs = 0;
            applyBoost(p.getAudioSessionId());
            if (!userPaused) try { p.start(); } catch (Exception ignored) { }
            setSpeedNow();
            checkBuiltInAudio();
        });
        mp.setOnVideoSizeChangedListener((p, w, h) -> {
            videoW = w; videoH = h;
            applyAspect();
        });
        mp.setOnInfoListener((p, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                renderedFrame = true;
                if (firstFrameMs < 0)
                    firstFrameMs = (System.nanoTime() - zapAt) / 1_000_000;
                if (readyOnce) msg.setText("");
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                mpBuffering = true;
                if (readyOnce) msg.setText("Buffering…");
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                mpBuffering = false;
                if (readyOnce) msg.setText("");
            }
            return true;
        });
        mp.setOnErrorListener((p, what, extra) -> {
            if (Learn.ENGINE_BUILTIN.equals(engine) && !gaveUp)
                ladder("Built-in player error " + what + "/" + extra, KIND_ERROR);
            return true;
        });
        mp.setOnCompletionListener(p -> {
            if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp) return;
            if (repeatOne && !live) {
                try { p.seekTo(0); p.start(); } catch (Exception ignored) { }
                return;
            }
            savePos();
            if (!live && idx + 1 < urls.size()) zap(1);
            else if (live) ladder("stream ended", KIND_ENDED);
            else { msg.setText("Finished."); showBar(); }
        });
    }

    private void startBuiltIn() {
        if (!surfaceReady) { pendingBuiltIn = true; return; }
        ensureMp();
        try {
            mp.reset();
            mp.setSurface(surface.getHolder().getSurface());
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", UAS[uaIdx]);
            mp.setDataSource(this, Uri.parse(variant(urls.get(idx), fmtIdx)), headers);
            mp.prepareAsync();
        } catch (Exception e) {
            ladder("Built-in player could not open the stream", KIND_ERROR);
        }
    }

    private void stopBuiltIn() {
        pendingBuiltIn = false;
        if (mp == null) return;
        try { mp.setSurface(null); } catch (Exception ignored) { }
        try { mp.reset(); } catch (Exception ignored) { }
    }

    private void checkBuiltInAudio() {
        // No PCM tap exists for the platform player, so silent-audio
        // detection is impossible here; error/no-picture cover failures.
        try {
            boolean hasAudio = false;
            for (MediaPlayer.TrackInfo t : mp.getTrackInfo())
                if (t.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                    hasAudio = true;
            if (!hasAudio) msg.setText("This stream carries no audio track.");
        } catch (Exception ignored) { }
    }

    private boolean builtInHasVideo() {
        if (videoW > 0) return true;
        try {
            for (MediaPlayer.TrackInfo t : mp.getTrackInfo())
                if (t.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                    return true;
        } catch (Exception ignored) { }
        return false;
    }

    private void selectLearnedBuiltInTracks() {
        try {
            MediaPlayer.TrackInfo[] infos = mp.getTrackInfo();
            for (int i = 0; i < infos.length; i++) {
                String lang = infos[i].getLanguage();
                if (lang == null) continue;
                int type = infos[i].getTrackType();
                if (type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                        && lang.equalsIgnoreCase(curAudioLang))
                    mp.selectTrack(i);
                else if ((type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                        || type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT)
                        && lang.equalsIgnoreCase(curTextLang))
                    mp.selectTrack(i);
            }
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------
    // URL forms
    // ------------------------------------------------------------------
    /**
     * Live variants: preferred form, other form, bare URL
     * (fmt 0/1 swap with the live_format setting). VOD: 0 = as given,
     * 1 = alternate container↔.m3u8 transcode form.
     */
    private String variant(String url, int fmt) {
        if (quran) return url; // mp3quran audio/radio: as given
        // Preserve any query string (panel tokens) across form swaps.
        String base = url, query = "";
        int q = url.indexOf('?');
        if (q >= 0) { base = url.substring(0, q); query = url.substring(q); }
        if (!live) {
            if (fmt == 0) return url;
            if (base.endsWith(".m3u8"))
                return base.substring(0, base.length() - 5) + ".mp4" + query;
            int dot = base.lastIndexOf('.');
            int slash = base.lastIndexOf('/');
            if (dot > slash && dot > 0)
                return base.substring(0, dot) + ".m3u8" + query;
            return base + ".m3u8" + query;
        }
        boolean tsFirst = "TS first".equals(store.setting("live_format", "HLS first"));
        String hls = base + query;
        String ts = base.endsWith(".m3u8")
                ? base.substring(0, base.length() - 5) + ".ts" + query : url;
        String bare = base.endsWith(".m3u8")
                ? base.substring(0, base.length() - 5) + query : url;
        if (fmt == 0) return tsFirst ? ts : hls;
        if (fmt == 1) return tsFirst ? hls : ts;
        return bare;
    }

    private String formLabel() {
        String u = variant(urls.get(idx), fmtIdx);
        if (u.endsWith(".m3u8")) return "HLS (.m3u8)";
        if (u.endsWith(".ts")) return "TS (.ts)";
        int dot = u.lastIndexOf('.'), slash = u.lastIndexOf('/');
        return dot > slash ? u.substring(dot) + " container" : "direct";
    }

    // ------------------------------------------------------------------
    // Fallback ladder — bounded, one engine switch, never loops
    // ------------------------------------------------------------------
    private void ladder(String why, int kind) {
        if (gaveUp) return;
        long now = System.currentTimeMillis();
        if (now - lastLadderAt < 1200) return;
        lastLadderAt = now;
        String cleanWhy = why == null ? "" : why;

        // No-Range safe mode first for Matroska/range failures (Media3).
        if (kind == KIND_ERROR && !noRangeDone
                && Learn.ENGINE_MEDIA3.equals(engine)
                && looksNoRange(cleanWhy + " " + lastErrorHint)) {
            noRangeDone = true;
            Learn.rememberNoRange(store, host);
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText("Server does not support seeking (no Range) — retrying in safe mode…");
            startEngine();
            return;
        }
        if (kind == KIND_SILENT) {
            if (Learn.ENGINE_MEDIA3.equals(engine) && !silentFlipDone) {
                silentFlipDone = true;
                swAudio = !swAudio;
                if (!live) pendingSeekMs = curPosMs();
                msg.setText("No sound — trying the "
                        + (swAudio ? "software (FFmpeg)" : "hardware")
                        + " audio decoder…");
                startEngine();
                return;
            }
            if (!autoSwitched) { switchEngine("silent audio"); return; }
            msg.setText("This stream plays without sound on both engines. "
                    + "Try External (VLC/MX) or another channel.");
            showBar();
            return;
        }
        if (kind == KIND_NOPICTURE && !autoSwitched) {
            switchEngine("no picture");
            return;
        }
        if (kind == KIND_STALL) {
            stallCount++;
            if (Learn.ENGINE_MEDIA3.equals(engine) && !bufStepped) {
                bufStepped = true;
                String next = Learn.stepBufferUp(store, acctKey, effectiveBuffer);
                if (next.length() > 0) {
                    effectiveBuffer = next;
                    if (!live) pendingSeekMs = curPosMs();
                    msg.setText("Stream stalled — reconnecting with a larger buffer ("
                            + next + ", remembered for this account)…");
                    startEngine();
                    return;
                }
            }
            if (stallCount >= 2 && !autoSwitched) { switchEngine("repeated stalls"); return; }
            reconnect("stall");
            return;
        }
        // ERROR / ENDED / NOPICTURE after the switch: form → engine → UA
        // → reconnect → dead.
        if (live && nextFmt()) {
            msg.setText("Trying " + formLabel() + " (" + shortWhy(cleanWhy) + ")…");
            startEngine();
            return;
        }
        if (!live && !vodAltDone && !variant(urls.get(idx), 1).equals(urls.get(idx))) {
            vodAltDone = true;
            fmtIdx = 1;
            if (pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText("Trying alternate form " + formLabel()
                    + " (" + shortWhy(cleanWhy) + ")…");
            startEngine();
            return;
        }
        if (!autoSwitched) { switchEngine(shortWhy(cleanWhy)); return; }
        if (uaRotations < 2) {
            uaRotations++;
            uaIdx = (uaIdx + 1) % UAS.length;
            for (int k = 0; k < fmtTried.length; k++) fmtTried[k] = false;
            int learnedFmt = Learn.learnedFmt(store, keys.get(idx));
            fmtIdx = live && learnedFmt >= 0 && learnedFmt <= 2 ? learnedFmt : 0;
            vodAltDone = false;
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText("Trying another player name (" + shortWhy(cleanWhy) + ")…");
            startEngine();
            return;
        }
        if (reconnects < 2) { reconnect(shortWhy(cleanWhy)); return; }
        exhausted(cleanWhy);
    }

    private static String shortWhy(String why) {
        String w = why.trim();
        return w.length() > 90 ? w.substring(0, 90) + "…" : w;
    }

    private static boolean looksNoRange(String why) {
        String w = why.toLowerCase(Locale.US);
        return w.contains("matroska") || w.contains("range")
                || w.contains("416") || w.contains("seek");
    }

    private boolean nextFmt() {
        fmtTried[fmtIdx] = true;
        for (int k = 0; k < 3; k++) {
            if (!fmtTried[k]) { fmtIdx = k; return true; }
        }
        return false;
    }

    private void switchEngine(String why) {
        autoSwitched = true;
        // The other engine gets the preferred form first, not whichever
        // form happened to fail last on this one. Still bounded: the
        // switch itself happens once, UA/reconnect counters persist.
        for (int k = 0; k < fmtTried.length; k++) fmtTried[k] = false;
        int learnedFmt = Learn.learnedFmt(store, keys.get(idx));
        fmtIdx = live && learnedFmt >= 0 && learnedFmt <= 2 ? learnedFmt : 0;
        vodAltDone = false;
        engine = Learn.ENGINE_BUILTIN.equals(engine)
                ? Learn.ENGINE_MEDIA3 : Learn.ENGINE_BUILTIN;
        if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
        msg.setText("Trying the " + engine + " engine (" + why + ")…");
        updateEngineBtn();
        startEngine();
    }

    private void reconnect(String why) {
        if (reconnects >= 4) { exhausted(why); return; }
        reconnects++;
        if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
        msg.setText("Reconnecting (" + why + ")…");
        final int gen = attemptGen, at = idx;
        ui.postDelayed(() -> {
            if (!gaveUp && gen == attemptGen && at == idx) startEngine();
        }, 1000);
    }

    private void exhausted(String why) {
        gaveUp = true;
        if (player != null) player.stop();
        stopBuiltIn();
        String dead = "";
        if (live && !quran) {
            Learn.markDead(store, keys.get(idx));
            dead = " Marked dead — zapping will skip it (reset in Settings).";
        }
        msg.setText("Could not play this stream (" + shortWhy(why) + ")." + dead
                + " Try External (VLC/MX), zap to another channel, or press Back.");
        showBar();
    }

    // ------------------------------------------------------------------
    // Watchdog: stall, start timeout, no-picture, silent, health
    // ------------------------------------------------------------------
    private void tick() {
        if (bar == null || gaveUp || !resumed) return;
        long now = System.currentTimeMillis();
        boolean playing = isPlayingNow();
        long pos = curPosMs();
        updateSeekBar(pos);

        if (playing && pos > lastPos && lastPos >= 0 && pos - lastPos < 5000) {
            advancingMs += 1000;
            lastAdvanceAt = now;
            if (advancingMs >= 5000 && !learnedDone) {
                learnedDone = true;
                Learn.rememberEngine(store, keys.get(idx), host, engine);
                if (audioMime.length() > 0
                        && Learn.ENGINE_MEDIA3.equals(engine) && probeBytes > 0
                        && probePeak >= 32)
                    Learn.rememberAmode(store, audioMime, swAudio);
            }
            if (advancingMs >= 16000 && !healthDone) {
                healthDone = true;
                Learn.clearDead(store, keys.get(idx)); // healthy again
            }
        } else if (userPaused) {
            lastAdvanceAt = now;
        }
        lastPos = pos;

        if (userPaused) return;

        // Stall: playing (or stuck buffering) but position frozen.
        boolean buffering = mpBuffering || (player != null
                && Learn.ENGINE_MEDIA3.equals(engine)
                && player.getPlayWhenReady()
                && player.getPlaybackState() == Player.STATE_BUFFERING);
        if (readyOnce && (playing || buffering) && now - lastAdvanceAt > 12000) {
            lastAdvanceAt = now;
            ladder("stall", KIND_STALL);
            return;
        }
        // Never became ready.
        if (!readyOnce && now - startAt
                > StartLogic.startTimeoutMs(live, attemptsThisItem)) {
            ladder("timed out waiting for the stream", KIND_ERROR);
            return;
        }
        if (!readyOnce || !playing) return;

        // No picture: ready and playing, but no rendered first frame.
        long noPicLimit = live ? 8000 : 6000;
        if (!renderedFrame && now - readyAt > noPicLimit && hasVideoTrack()) {
            ladder("no picture", KIND_NOPICTURE);
            return;
        }
        // Silent audio (Media3 PCM probe only; adopted preview players
        // and Built-in have no tap and are exempt).
        if (Learn.ENGINE_MEDIA3.equals(engine) && probeInstalled
                && audioTrackSelected()) {
            long sinceReady = now - readyAt;
            if (sinceReady > 4000 && probeBytes == 0 && advancingMs > 3000) {
                ladder("silent audio (no decoded sound)", KIND_SILENT);
            } else if (sinceReady > 12000 && probeBytes > 0 && probePeak < 32
                    && advancingMs > 10000) {
                // Near-zero peak for 12 s of playing with an audio track:
                // not a quiet scene. Escalation is bounded by the ladder.
                ladder("silent audio (sound level zero)", KIND_SILENT);
            }
        }
    }

    private boolean hasVideoTrack() {
        if (Learn.ENGINE_BUILTIN.equals(engine)) return builtInHasVideo();
        if (player == null) return false;
        for (Tracks.Group g : player.getCurrentTracks().getGroups())
            if (g.getType() == C.TRACK_TYPE_VIDEO && g.isSelected()) return true;
        return false;
    }

    private boolean audioTrackSelected() {
        if (player == null) return false;
        for (Tracks.Group g : player.getCurrentTracks().getGroups())
            if (g.getType() == C.TRACK_TYPE_AUDIO && g.isSelected()) return true;
        return false;
    }

    // ------------------------------------------------------------------
    // Unified transport (both engines)
    // ------------------------------------------------------------------
    private boolean isPlayingNow() {
        try {
            return Learn.ENGINE_BUILTIN.equals(engine)
                    ? mp != null && mp.isPlaying()
                    : player != null && player.isPlaying();
        } catch (Exception e) { return false; }
    }

    private long curPosMs() {
        try {
            long p = Learn.ENGINE_BUILTIN.equals(engine)
                    ? (mp == null ? 0 : mp.getCurrentPosition())
                    : (player == null ? 0 : player.getCurrentPosition());
            return Math.max(0, p);
        } catch (Exception e) { return 0; }
    }

    private long durMs() {
        try {
            long d = Learn.ENGINE_BUILTIN.equals(engine)
                    ? (mp == null ? 0 : mp.getDuration())
                    : (player == null ? 0 : player.getDuration());
            return d == C.TIME_UNSET || d < 0 ? 0 : d;
        } catch (Exception e) { return 0; }
    }

    private void seekToMs(long ms) {
        try {
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                if (mp != null) mp.seekTo((int) Math.max(0, ms));
            } else if (player != null) {
                player.seekTo(Math.max(0, ms));
            }
            lastPos = -1;
            lastAdvanceAt = System.currentTimeMillis();
        } catch (Exception e) {
            Toast.makeText(this, "Seek not supported on this stream",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void setSpeedNow() {
        try {
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                if (mp != null)
                    mp.setPlaybackParams(new PlaybackParams()
                            .setSpeed(speed).setPitch(1f));
            } else if (player != null) {
                player.setPlaybackSpeed(speed);
            }
        } catch (Exception ignored) {
            // Some live streams/boxes reject speed on the platform player.
        }
    }

    private void zap(int dir) {
        int n = idx;
        for (int step = 0; step < urls.size(); step++) {
            n += dir;
            if (n < 0) n = urls.size() - 1;
            if (n >= urls.size()) n = 0;
            if (!live || quran || !Learn.isDead(store, keys.get(n))) break;
            // Dead channel: keep stepping; if all are dead we land on
            // the wrapped neighbour anyway rather than trapping the user.
        }
        zapTo(n);
    }

    private void zapTo(int n) {
        if (n < 0 || n >= urls.size()) return;
        savePos();
        if (n != idx) prevIdx = idx;
        startFresh(n);
        // Auto-next / zap counts as watching (Continue must show
        // the episode actually reached, not only the first opened).
        store.addHistory(keys.get(n), names.get(n),
                getIntent().getIntExtra("kind", live ? 0 : 1));
        showBar();
    }

    private void toggle() {
        if (gaveUp) { startFresh(idx); showBar(); return; }
        try {
            if (isPlayingNow()) {
                userPaused = true;
                if (Learn.ENGINE_BUILTIN.equals(engine)) { if (mp != null) mp.pause(); }
                else if (player != null) player.pause();
                savePos();
            } else {
                userPaused = false;
                // Fresh watcher clocks: a long pause must not look like
                // no-picture/silent/stall the moment playback resumes.
                readyAt = startAt = lastAdvanceAt = System.currentTimeMillis();
                lastPos = -1;
                if (Learn.ENGINE_BUILTIN.equals(engine)) { if (mp != null) mp.start(); }
                else if (player != null) player.play();
            }
        } catch (Exception ignored) { }
        showBar();
    }

    private String speedLabel() {
        return String.format(Locale.US, "Speed: %.2f×", speed);
    }

    private void cycleSpeed() {
        // Cyclic: 0.75 -> 1 -> 1.25 -> 1.5 -> 2 -> back to 0.75.
        speed = StartLogic.nextSpeed(speed);
        if (speedBtn != null) speedBtn.setText(speedLabel());
        setSpeedNow();
        Toast.makeText(this, String.format(Locale.US, "Speed %.2f×", speed),
                Toast.LENGTH_SHORT).show();
        showBar();
    }

    private void toggleAspect() {
        fill = !fill;
        Learn.rememberAspect(store, keys.get(idx), fill);
        applyAspect();
        Toast.makeText(this, fill ? "Aspect: Fill" : "Aspect: Fit",
                Toast.LENGTH_SHORT).show();
        showBar();
    }

    private void applyAspect() {
        if (videoW <= 0 || videoH <= 0 || surface.getParent() == null) return;
        FrameLayout parent = (FrameLayout) surface.getParent();
        int pw = parent.getWidth(), ph = parent.getHeight();
        if (pw == 0 || ph == 0) { ui.post(this::applyAspect); return; }
        float va = (float) videoW / videoH, pa = (float) pw / ph;
        int w, h;
        if (fill) { w = pw; h = ph; }
        else if (va > pa) { w = pw; h = (int) (pw / va); }
        else { h = ph; w = (int) (ph * va); }
        surface.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    private void savePos() {
        if (live || keys == null || idx < 0 || idx >= keys.size()) return;
        if (getIntent().getBooleanExtra("noResume", false)) return;
        long pos = curPosMs();
        // Never wipe a stored resume point because this open failed
        // before reaching a position (pos 0 / not ready yet).
        if (pos <= 0 && !readyOnce) return;
        if (pos <= 0 && store.resume(keys.get(idx)) > 0
                && advancingMs == 0) return;
        store.setResume(keys.get(idx), pos, durMs());
    }

    // ------------------------------------------------------------------
    // Pickers: engine, tracks, boost, brightness
    // ------------------------------------------------------------------
    private void updateEngineBtn() {
        if (engineBtn != null)
            engineBtn.setText("Engine: " + store.setting("engine", Learn.ENGINE_AUTO)
                    + (Learn.ENGINE_AUTO.equals(store.setting("engine", Learn.ENGINE_AUTO))
                            ? " (" + engine + ")" : ""));
    }

    private void pickEngine() {
        String[] opts = {Learn.ENGINE_AUTO, Learn.ENGINE_MEDIA3, Learn.ENGINE_BUILTIN};
        String cur = store.setting("engine", Learn.ENGINE_AUTO);
        int sel = 0;
        for (int i = 0; i < opts.length; i++) if (opts[i].equals(cur)) sel = i;
        Ui.showCyclic(new AlertDialog.Builder(this).setTitle("Playback engine")
                .setSingleChoiceItems(new String[]{
                        "Auto (live → Built-in, movies/series → Media3, learned per channel)",
                        "Media3", "Built-in (platform player)"}, sel, (d, w) -> {
                    d.dismiss();
                    store.setSetting("engine", opts[w]);
                    // A manual pick is a fresh open: one rescue switch is
                    // armed again, and the choice is learned for this item.
                    autoSwitched = false;
                    gaveUp = false;
                    silentFlipDone = vodAltDone = bufStepped = false;
                    uaRotations = reconnects = stallCount = 0;
                    for (int k = 0; k < fmtTried.length; k++) fmtTried[k] = false;
                    engine = chooseEngine();
                    if (Learn.isEngine(opts[w]))
                        Learn.rememberEngine(store, keys.get(idx), host, engine);
                    if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
                    updateEngineBtn();
                    msg.setText("Switching to " + engine + " engine…");
                    startEngine();
                    showBar();
                }));
    }

    private void pickTrack(int type, String label) {
        if (Learn.ENGINE_BUILTIN.equals(engine)) { pickTrackBuiltIn(type, label); return; }
        if (player == null) {
            Toast.makeText(this, "Stream not ready yet",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<TrackSelectionOverride> overrides = new ArrayList<>();
        List<String> langs = new ArrayList<>();
        labels.add(type == C.TRACK_TYPE_TEXT ? "Off" : "Auto");
        overrides.add(null);
        langs.add(type == C.TRACK_TYPE_TEXT ? "off" : "");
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
                langs.add(f.language == null ? "" : f.language);
            }
        }
        if (labels.size() <= 1) {
            Toast.makeText(this, "No " + label.toLowerCase(Locale.US)
                    + " tracks in this stream", Toast.LENGTH_SHORT).show();
            return;
        }
        Ui.showCyclic(new AlertDialog.Builder(this).setTitle(label)
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    if (!(player.getTrackSelector() instanceof DefaultTrackSelector)) return;
                    DefaultTrackSelector ts = (DefaultTrackSelector) player.getTrackSelector();
                    DefaultTrackSelector.Parameters.Builder b = ts.buildUponParameters();
                    b.clearOverridesOfType(type);
                    if (overrides.get(w) != null) b.addOverride(overrides.get(w));
                    if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(type, w == 0);
                    ts.setParameters(b);
                    rememberTrackChoice(type, langs.get(w));
                }));
    }

    private void pickTrackBuiltIn(int type, String label) {
        if (mp == null) {
            Toast.makeText(this, "Stream not ready yet",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Integer> trackIdx = new ArrayList<>();
        List<String> langs = new ArrayList<>();
        try {
            MediaPlayer.TrackInfo[] infos = mp.getTrackInfo();
            for (int i = 0; i < infos.length; i++) {
                int t = infos[i].getTrackType();
                boolean match = type == C.TRACK_TYPE_AUDIO
                        ? t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                        : t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                                || t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT;
                if (!match) continue;
                String lang = infos[i].getLanguage();
                String mime = "";
                try {
                    if (infos[i].getFormat() != null)
                        mime = infos[i].getFormat()
                                .getString(android.media.MediaFormat.KEY_MIME);
                } catch (Exception ignored) { }
                labels.add(((lang == null ? "" : lang) + " "
                        + (mime == null ? "" : mime)).trim().isEmpty()
                        ? "Track " + (labels.size() + 1)
                        : ((lang == null ? "" : lang) + " "
                                + (mime == null ? "" : mime)).trim());
                trackIdx.add(i);
                langs.add(lang == null ? "" : lang);
            }
        } catch (Exception ignored) { }
        if (labels.isEmpty()) {
            Toast.makeText(this, "No " + label.toLowerCase(Locale.US)
                    + " tracks in this stream", Toast.LENGTH_SHORT).show();
            return;
        }
        Ui.showCyclic(new AlertDialog.Builder(this).setTitle(label)
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    try { mp.selectTrack(trackIdx.get(w)); }
                    catch (Exception ignored) { }
                    rememberTrackChoice(type, langs.get(w));
                }));
    }

    private void rememberTrackChoice(int type, String lang) {
        if (type == C.TRACK_TYPE_AUDIO) curAudioLang = lang;
        else curTextLang = lang;
        Learn.rememberTracks(store, keys.get(idx), curAudioLang, curTextLang);
    }

    // Volume boost past system max (LoudnessEnhancer on the audio session).
    private void applyBoost(int sessionId) {
        if (sessionId <= 0 || sessionId == loudnessSession) {
            if (loudness != null) try {
                loudness.setTargetGain(boostDb * 100);
                loudness.setEnabled(boostDb > 0);
            } catch (Exception ignored) { }
            return;
        }
        releaseLoudness();
        try {
            loudness = new LoudnessEnhancer(sessionId);
            loudnessSession = sessionId;
            loudness.setTargetGain(boostDb * 100);
            loudness.setEnabled(boostDb > 0);
        } catch (Exception e) {
            loudness = null;
            loudnessSession = -1;
        }
    }

    private void releaseLoudness() {
        if (loudness != null) try { loudness.release(); } catch (Exception ignored) { }
        loudness = null;
        loudnessSession = -1;
    }

    private void setBoost(int db) {
        boostDb = Math.max(0, Math.min(10, db));
        if (boostBtn != null)
            boostBtn.setText(boostDb > 0 ? "Boost: +" + boostDb + "dB" : "Boost: Off");
        int session = -1;
        try {
            session = Learn.ENGINE_BUILTIN.equals(engine)
                    ? (mp == null ? -1 : mp.getAudioSessionId())
                    : (player == null ? -1 : player.getAudioSessionId());
        } catch (Exception ignored) { }
        if (session > 0) applyBoost(session);
        Toast.makeText(this, boostDb > 0
                ? "Volume boost +" + boostDb + " dB" : "Volume boost off",
                Toast.LENGTH_SHORT).show();
    }

    private void pickBoost() {
        SeekBar sb = new SeekBar(this);
        sb.setMax(10);
        sb.setProgress(boostDb);
        int pad = Ui.dp(this, 24);
        sb.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this).setTitle("Volume boost (dB past max)")
                .setView(sb)
                .setPositiveButton("OK", (d, w) -> setBoost(sb.getProgress()))
                .setNegativeButton("Cancel", null).show();
    }

    private void setBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, Math.min(1f, v));
        getWindow().setAttributes(lp);
    }

    private void pickBrightness() {
        float cur = getWindow().getAttributes().screenBrightness;
        SeekBar sb = new SeekBar(this);
        sb.setMax(100);
        sb.setProgress(cur < 0 ? 70 : (int) (cur * 100));
        int pad = Ui.dp(this, 24);
        sb.setPadding(pad, pad, pad, pad);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                if (u) setBrightness(Math.max(1, p) / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        new AlertDialog.Builder(this).setTitle("Brightness")
                .setView(sb)
                .setPositiveButton("OK", (d, w) -> store.setSetting("brightness",
                        Float.toString(Math.max(1, sb.getProgress()) / 100f)))
                .setNegativeButton("Cancel", (d, w) -> {
                    WindowManager.LayoutParams lp =
                            getWindow().getAttributes();
                    lp.screenBrightness = cur; // -1 = system default
                    getWindow().setAttributes(lp);
                }).show();
    }

    // ------------------------------------------------------------------
    // Seek bar, diagnostics, misc player extras
    // ------------------------------------------------------------------
    private void updateSeekRow() {
        if (seekRow != null) seekRow.setVisibility(live ? View.GONE : View.VISIBLE);
    }

    private void updateSeekBar(long pos) {
        if (live || seekBar == null || scrubbing) return;
        long d = durMs();
        timeCur.setText(fmtTime(pos));
        timeDur.setText(fmtTime(d));
        if (d > 0) seekBar.setProgress((int) (pos * 1000 / d));
    }

    private static String fmtTime(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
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
        Ui.showCyclic(new AlertDialog.Builder(this).setTitle("Sleep timer")
                .setItems(opts, (d, w) -> {
                    ui.removeCallbacks(sleepRun);
                    if (w > 0) {
                        int mins = new int[]{0, 15, 30, 60, 90}[w];
                        ui.postDelayed(sleepRun, mins * 60000L);
                        Toast.makeText(this, "Sleep in " + mins + " minutes",
                                Toast.LENGTH_SHORT).show();
                    } else Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show();
                }));
    }

    private void pip() {
        try {
            android.app.PictureInPictureParams.Builder b =
                    new android.app.PictureInPictureParams.Builder();
            if (videoW > 0 && videoH > 0) {
                // Android rejects ratios outside ~0.42..2.39.
                float ratio = Math.max(0.42f,
                        Math.min(2.39f, (float) videoW / videoH));
                b.setAspectRatio(new android.util.Rational(
                        Math.round(ratio * 100), 100));
            }
            enterPictureInPictureMode(b.build());
        } catch (Exception e) {
            Toast.makeText(this, "Picture-in-picture not supported on this device",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void diagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append(idx + 1).append(". ").append(names.get(idx)).append("\n");
        sb.append("Engine: ").append(engine)
                .append(" (setting: ").append(store.setting("engine", Learn.ENGINE_AUTO))
                .append(", learned: ")
                .append(emptyDash(Learn.learnedEngine(store, keys.get(idx), host)))
                .append(")\n");
        // Host + form only: the full URL can carry account credentials.
        sb.append("Source: ").append(host).append(" · ").append(formLabel()).append("\n");
        sb.append("Player name (UA): ").append(UAS[uaIdx]).append("\n");
        if (Learn.ENGINE_MEDIA3.equals(engine) && player != null) {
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
            sb.append("Video decoder: ").append(emptyDash(videoDecoder)).append("\n");
            sb.append("Audio decoder: ").append(emptyDash(audioDecoder))
                    .append(" (").append(swAudio ? "software/FFmpeg preferred"
                            : "hardware preferred").append(")\n");
            sb.append("Audio probe: ").append(probeInstalled
                    ? probeBytes + " bytes, peak " + probePeak : "not installed")
                    .append("\n");
            sb.append("Buffered: ").append(player.getBufferedPercentage()).append("%\n");
        } else {
            sb.append("Video: ").append(videoW).append("x").append(videoH)
                    .append(" (platform decoder)\n");
            sb.append("Audio probe: unavailable on Built-in engine\n");
        }
        sb.append("Passthrough: ")
                .append(store.settingBool("passthrough", false) ? "On" : "Off (PCM)")
                .append("\n");
        sb.append("Start: ready ").append(readyMs < 0 ? "—" : readyMs + " ms")
                .append(", first frame ")
                .append(firstFrameMs < 0 ? "—" : firstFrameMs + " ms")
                .append(", attempts ").append(attemptsThisItem).append("\n");
        int[] bufD = StartLogic.bufferDurationsMs(effectiveBuffer, live, quran);
        sb.append("Buffer policy: startup ").append(bufD[2])
                .append(" ms, rebuffer ").append(bufD[3])
                .append(" ms, keep ").append(bufD[0] / 1000).append("-")
                .append(bufD[1] / 1000).append(" s\n");
        sb.append("Buffer: ").append(effectiveBuffer)
                .append(" (account key: ").append(acctKey).append(")\n");
        sb.append("No-Range safe mode: ")
                .append(Learn.noRange(store, host) ? "On for this host" : "Off").append("\n");
        sb.append("Dead mark: ")
                .append(Learn.isDead(store, keys.get(idx)) ? "YES" : "No")
                .append(" (").append(Learn.deadCount(store)).append(" total)\n");
        sb.append("Volume boost: +").append(boostDb).append(" dB");
        new AlertDialog.Builder(this).setTitle("Stream info")
                .setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    private static String emptyDash(String s) {
        return s == null || s.length() == 0 ? "—" : s;
    }

    private void external() {
        savePos();
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(variant(urls.get(idx), fmtIdx)),
                "video/*");
        i.putExtra("title", names.get(idx));
        try {
            startActivity(Intent.createChooser(i, "Play with"));
        } catch (Exception e) {
            Toast.makeText(this, "No external player found. Install VLC or MX Player.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showBar() {
        bar.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideBar);
        ui.postDelayed(hideBar, 4000);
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

    // Numeric zap: digits accumulate, commit after a pause or Enter.
    // Numbers are 1-based positions in the current playlist; an explicit
    // number plays even a dead-marked channel (user intent wins).
    private void onDigit(int d) {
        if (digitBuf.length() >= 4) digitBuf = "";
        digitBuf += d;
        msg.setText("Channel " + digitBuf);
        ui.removeCallbacks(digitCommit);
        ui.postDelayed(digitCommit, 1200);
    }

    private void commitDigits() {
        if (digitBuf.length() == 0) return;
        int n;
        try { n = Integer.parseInt(digitBuf); } catch (Exception e) { n = 0; }
        digitBuf = "";
        if (n >= 1 && n <= urls.size()) zapTo(n - 1);
        else msg.setText("No channel " + n + " in this list (1–" + urls.size() + ")");
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            onDigit(code - KeyEvent.KEYCODE_0);
            return true;
        }
        if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9) {
            onDigit(code - KeyEvent.KEYCODE_NUMPAD_0);
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_PROG_RED:
                pickTrack(C.TRACK_TYPE_AUDIO, "Audio track"); return true;
            case KeyEvent.KEYCODE_PROG_GREEN:
                pickTrack(C.TRACK_TYPE_TEXT, "Subtitles"); return true;
            case KeyEvent.KEYCODE_PROG_YELLOW:
                toggleAspect(); return true;
            case KeyEvent.KEYCODE_PROG_BLUE:
                savePos(); finish(); return true; // back to the list
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_GUIDE:
                diagnostics(); return true;
            case KeyEvent.KEYCODE_LAST_CHANNEL:
                if (prevIdx >= 0 && prevIdx != idx) zapTo(prevIdx);
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP: {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        >= am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        && boostDb < 10) {
                    setBoost(boostDb + 1); // past max: boost instead
                    return true;
                }
                break; // let the system raise the volume
            }
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                if (boostDb > 0) { setBoost(boostDb - 1); return true; }
                break;
            case KeyEvent.KEYCODE_CHANNEL_UP:
                zap(1); return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                zap(-1); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (live && bar.getVisibility() == View.GONE) { zap(1); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (live && bar.getVisibility() == View.GONE) { zap(-1); return true; }
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                toggle(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (!isPlayingNow()) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (isPlayingNow()) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                zap(1); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                zap(-1); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (!live) seekToMs(curPosMs() + 30000);
                showBar(); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (!live) seekToMs(curPosMs() - 10000);
                showBar(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (digitBuf.length() > 0) {
                    ui.removeCallbacks(digitCommit);
                    commitDigits();
                    return true;
                }
                if (bar.getVisibility() == View.GONE) { showBar(); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!live && seekBar.hasFocus()) {
                    // SeekBar moves its thumb; apply it as a seek.
                    boolean handled = super.onKeyDown(code, e);
                    ui.post(() -> {
                        long d = durMs();
                        if (d > 0) seekToMs(d * seekBar.getProgress() / 1000);
                    });
                    showBar();
                    return handled;
                }
                if (!live) {
                    seekToMs(curPosMs() + (code == KeyEvent.KEYCODE_DPAD_RIGHT
                            ? 30000 : -10000));
                    showBar(); return true;
                }
                break;
        }
        return super.onKeyDown(code, e);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        readyAt = startAt = lastAdvanceAt = System.currentTimeMillis();
        lastPos = -1;
        // onPause paused us (external player, settings, Home):
        // resume unless the user paused deliberately.
        if (!userPaused && !gaveUp && !isPlayingNow()) {
            try {
                if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    if (mp != null && readyOnce) mp.start();
                } else if (player != null) player.play();
            } catch (Exception ignored) { }
        }
    }

    @Override protected void onPause() {
        super.onPause();
        if (!isInPictureInPictureMode()) resumed = false;
        savePos();
        if (!isInPictureInPictureMode()) {
            try {
                if (mp != null && mp.isPlaying()) mp.pause();
            } catch (Exception ignored) { }
            if (player != null) player.pause();
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip) {
        super.onPictureInPictureModeChanged(inPip);
        bar.setVisibility(inPip ? View.GONE : View.VISIBLE);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        releaseLoudness();
        if (mp != null) { try { mp.release(); } catch (Exception ignored) { } mp = null; }
        if (player != null) { player.release(); player = null; }
        super.onDestroy();
    }
}
