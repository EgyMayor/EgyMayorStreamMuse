package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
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


import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Playback built to survive real IPTV providers, absorbing EgyMayor
 * Stream 1.1.48's survival layer:
 *  - Two engines: Exo ExoPlayer (HLS/DASH/RTSP/SmoothStreaming/
 *    progressive) and the platform MediaPlayer ("Built-in"). Per-type
 *    defaults: Live Built-in, Movies/Series/Quran Exo;
 *    preview uses the Live fresh-start player. Explicit
 *    Apply-to-all can set Live/Movies/Series (not Quran).
 *    NO automatic engine switch while playing (it caused
 *    buffering/restarts): stall/error retries the same player
 *    five times (2/4/8/16/30s), then every 30s forever
 *    on a live channel that worked before, else dead/error;
 *    a normal user switch
 *    is current item only and never stored.
 *  - Silent-audio probe (TeeAudioProcessor byte/peak tap on decoded PCM):
 *    0 bytes after 4 s (only when tunneling/passthrough cannot
 *    bypass the tap -- zero bytes there is sound playing, not
 *    silence) or near-zero peak after 12 s escalates decoder
 *    mode (FFmpeg ↔ platform) once; working mode is remembered
 *    per audio mime. AC3/E-AC3/DTS/TrueHD are forced to decoded PCM in
 *    Auto (passthrough only when the user explicitly enabled it), since
 *    passthrough played silent on real boxes. Built-in has no PCM tap,
 *    so silent detection there relies on error/no-picture only.
 *  - No-picture detection (READY but no rendered first frame in 4 s live
 *    / 5 s VOD, playing or buffering → reconnect same player; nothing is
 *    learned as "good" until a frame renders), decoder-first ordering for
 *    video with per-file software-video-decoder fallback when the
 *    hardware decoder fails/blacks/hangs, TS AUD/non-IDR flags.
 *  - Fallback ladder (same engine always): no-Range safe mode /
 *    URL form / User-Agent / decoder / reconnect all count in
 *    the five retries; a worked-before live channel then keeps
 *    retrying every 30s while it stays selected, a never-played
 *    one stops with the error and no mark against it. Healthy
 *    playback resets the count.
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
    // UA table shared with the preview (StartLogic.UAS).
    private static final String[] UAS = StartLogic.UAS;

    private static final int KIND_ERROR = 0, KIND_STALL = 1, KIND_SILENT = 2,
            KIND_NOPICTURE = 3, KIND_ENDED = 4, KIND_RUNTIME = 5;

    private MediaPlayer mp;
    // EgyMayor Player engine INSIDE this GUI (Ahmed
    // 2027-01-02: separate GUI why / use existing).
    // egyActive = EgyMayor engine drives this same
    // surface + bars; Built-in mp stopped, one
    // connection. Zap/Channels keep EgyMayor; Player
    // grid Built-in pick switches back in place.
    private EgyMayorEngine egy;
    private boolean egyActive, egySw;
    private TextView egySubtitle;
    private long egyOpenAtMs, egyLastTickMs;
    private boolean egyEndedHandled;
    private boolean carryDeadState, carryFatalState;
    private boolean carryRestartState;
    private long carryRetryRemainMs;
    private int startToken; // supersedes a release-wait repost
    private SurfaceView surface;
    private View staleCover; // black until this attempt renders
    // Deferred controls (faster start): minimal surface+msg
    // first, playback starts, full controls build on the next
    // looper turn. State set before controls exist is replayed
    // by buildControls (title, one-tap switch line, show/hide).
    private FrameLayout rootView;
    // Stream info full-screen overlay (not a dialog: the
    // dialog window kept an inset/rounded frame and the
    // right column clipped on Ahmed's TV, 2027-01-01).
    private View infoOverlay;
    private View infoPrevFocus;
    private boolean controlsBuilt, controlsWanted = true;
    private boolean pendingFocusPlay; // OK/tap in build gap
    private String pendingTitle = "", pendingSwitchLine;
    private String pendingSwitchTarget = Learn.ENGINE_EXO;
    private boolean pendingSwitchFromDead;
    private int pendingSwitchAudioFfmpeg = -1;
    // Built-in decoder-name lookup only (info line): reuse one
    // codec-list snapshot instead of re-enumerating every call
    // on the main thread. Playback never reads it.
    private static android.media.MediaCodecList codecListCache;
    private boolean surfaceReady, pendingBuiltIn;
    private long pendingSurfaceSinceMs; // Built-in surface deadline
    private int surfaceReanchorGen = -1; // once per attempt
    private TextView title, msg, timeCur, timeDur;
    private TextView testBadge; // red TEST pill, test mode only
    private String[] testCfg; // Player test cfg, refreshed per item
    // Auto test: only the five StartLogic options in
    // order, 5 tries each, stop at first that plays.
    private boolean autoTestActive;
    private java.util.ArrayList<String[]> autoOptions;
    private final java.util.ArrayList<String> autoResults =
            new java.util.ArrayList<>();
    private final java.util.ArrayList<String[]> autoWorked =
            new java.util.ArrayList<>();
    private int autoIndex, autoItemIdx = -1;
    private long autoOptionSinceMs;
    private String[] autoSavedCfg;
    private String autoEngine = "";
    // Built-in real-buffer resume hold (repeat rebuffers).
    private boolean builtinHoldActive;
    private long builtinHoldSinceMs;
    private int builtinHoldTargetMs;
    private long builtinHoldStartAheadMs;
    // Failed-hold suppression, this item only: a
    // hold that could not bank must not repeat.
    private long builtinHoldFailedUntilMs;
    private String builtinHoldFailedKey = "";
    // Built-in local proxy + SW probe (Ahmed 2027-01-01):
    // managed buffer + FFmpeg audio in proxy, HW
    // exhaustion probe for SW. Session shared with
    // preview via the carried MediaPlayer.
    private boolean builtinProxyActive;
    private boolean directBad; // direct failed: proxy rescue
    // Remux proxy (VOD rescue / DASH): demux + TS mux
    // into the same Built-in player. Armed by silent
    // audio or container/no-picture ladder, once per
    // open; .mpd always remuxes (no direct form).
    private boolean vodRemuxArmed;
    private boolean vodRemuxDone;
    private boolean remuxActive;
    private int builtinSwProbeHeld;
    private boolean builtinSwProbeArmed;
    private int builtinSwProbeOwnerGen = -1;
    private int builtinSwProbeOwnerIdx = -1;
    private LinearLayout bar, seekRow, topBar, volWrap, brightWrap, chevCol;
    private LinearLayout audioLine; // one-tap player-switch line
    private TextView audioLineText;
    private Button audioSwitchBtn;
    private String switchTarget = Learn.ENGINE_EXO;
    // Silent-audio switch material: FFmpeg audio forced
    // on the target (Built-in silent -> Exo FFmpeg-first,
    // not platform-first hoping fallback fires).
    private int switchTargetVideoSw = -1;
    private int switchTargetAudioFfmpeg = -1;
    private boolean switchFromDead; // dead line vs silent-audio line
    private SeekBar seekBar;
    private TextView volumePct, brightnessPct, infoTv, startTv, playedTv, clockTv, seekLabel;
    private TextView bigGlyph, speakerBtn;
    private View dimView, volFade, brightFade, edgeL, edgeR;
    private EdgeSlider volumeBar, brightnessBar;
    private Button engineBtn, boostBtn, speedBtn, playBtn, aspectBtn;
    private Button bufferBtn, favBtn;
    private long seekAccumMs;
    // User seek in flight (any input, both engines): watchdog
    // stall patience + no rebuffer-grow + fast resume apply
    // until READY / onSeekComplete. A seek buffering is not a
    // stall — laddering it cancelled 4K seeks (Ahmed 2026-12-16).
    private boolean seekPending;
    private long seekTargetMs; // base for repeat skips while pending
    private int preMuteVol = -1;
    private int attemptsThisItem;
    private long readyMs = -1, firstFrameMs = -1;
    // Zap timings (Info/Error log, Ahmed screenshot line):
    // anchor = item open / manual restart / preview press
    // (carried), waiting = anchor to first stream request,
    // connect = request to first bytes (Exo sniff only).
    // readyMs/firstFrameMs are anchor-relative and include
    // retries/backoff. Playback never reads these.
    private long zapOpenAtNano, zapPrepareAtNano;
    private long zapWaitingMs = -1, zapConnectMs = -1;
    private boolean zapTotalUnknown; // carried ready, no timing
    private boolean zapAnchorArmed; // onCreate anchor, first open
    private Store store;
    // Server-reported output formats per account (see
    // MainActivity.allowedFormats): both engines filter
    // invented list-type forms by what the panel serves.
    private final java.util.Map<String, String> serverFormats =
            new java.util.HashMap<>();
    private Db formatsDb;
    private String lastFormatsAcct, lastFormats; // zap cache
    private ArrayList<String> urls, names, keys, cats, servers, altUrls;
    private ArrayList<String> suspectCats; // own label or ""
    // Exact category identity per item (acctId|rawCat), so the
    // Channels dialog highlights the playing category itself,
    // not a same-named category of another server.
    private ArrayList<String> catIds;
    private int idx, prevIdx = -1, uaIdx, defaultUaIdx, fmtIdx;
    private boolean live, fill = true, readyOnce, renderedFrame, userPaused, gaveUp;
    private boolean workedThisOpen; // played before / this open: retry forever
    private boolean everRenderedThisOpen; // scene-repeat guard
    private int greenChecks; // green-frame samples this attempt (max 2)
    private boolean reconnectPending; // counted retry waiting out backoff
    private long reconnectDeadlineMs; // backoff end (Back/background carry)
    private long pausedRetryRemainingMs = -1; // frozen while paused/background
    private Runnable retryRunnable; // pending retry, removable on pause
    private boolean fatalExhausted; // identical build stops, switch line
    private boolean failureLogged; // ladder logged this failure (no double)
    // Audio-only no-picture suspect for THIS item, cached in
    // resetOpenState: watchdog tick must not rebuild the
    // name/category strings every second (radio tick alloc).
    private boolean audioOnlySuspect;
    private boolean playerCleared; // backoff stop+clear/reset: play() alone cannot resume
    private boolean builtinHealthy; // preparing/playing/buffering, not error/completed/paused
    private boolean mpPrepared; // onPrepared fired: state calls allowed
    private boolean builtinFreshNext; // counted retry: fresh MediaPlayer, not pooled
    private boolean quran;
    private int repeatMode = StartLogic.REPEAT_OFF;
    private float speed = 1f;
    private int videoW, videoH;
    private float videoFps; // selected track frame rate, 0 unknown
    private long zapAt, readyAt, startAt, lastPos, lastAdvanceAt, lastLadderAt;
    private long rebufferEndAtMs; // stall clock excludes rebuffer
    private long renderedAtMs; // first frame this attempt (hang age)
    // Frozen picture (voice only): last frame-render stamp
    // (volatile: metadata listener fires off the main
    // thread, writes only), tick-side stamp seen + position
    // anchor at that stamp. No new frame 5s while position
    // advanced 4s+ = frozen (StartLogic.frozenPicture).
    private volatile long lastFrameAtMs;
    private long lastFrameStampSeen, framePosAnchorMs = -1;
    private boolean frozenFormDone; // form escape spent this open
    private int builtinFrozenStepDone; // Built-in frozen ladder
    // Built-in old scene: periodic frame-hash samples
    // (no frame callback on MediaPlayer). Fired hash
    // suppresses a repeat on the same static scene.
    private long mpHash, mpHashFired, mpHashSinceMs, mpHashPosMs;
    private int laggingCount; private long laggingSinceMs;
    private int laggingTotal;
    private long lastLaggingAtMs;
    private long starvedHoldAtMs;
    private long lowAheadSinceMs;
    private long mpHashSampleAtMs;
    private int mpHashSamples;
    private int mpHashTotalSamples; // per attempt (v204)
    private float displayRateHz; // last AFR-seen rate
    private boolean mpHashSampling;
    private int pinnedFmt = -1; // form that rendered (pin transport)
    private boolean pinProvenBeforeFrame; // green verdict guard
    // firstFrameMs came from a frame whose green
    // verdict has not landed: green clears it (that
    // frame was no picture); an earlier proven
    // frame's time stands.
    private boolean firstFrameUnproven;
    private int lastLadderGen = -1; // throttle keyed to attempt
    private long advancingMs, pendingSeekMs;
    private long cleanAdvancingMs; // continuous, rebuffer resets
    private boolean budgetResetDone;
    private int stallExtensions;
    private long prevTickAheadMs = -1, aheadGrowthMs;
    private boolean initialSeekApplied; // resume baked into setMediaItem
    private long resumeGuardMs; // resume target not yet landed
    private boolean builtinSeekRetried; // one landing retry, survives its restart
    // v236 seek truth + switch capture.
    private long seekStartWallMs, lastSeekMs = -1;
    private long switchPosMs;
    // Ladder form snapshot: claim failure rolls form back.
    private boolean ladderSnapValid, ladderSnapManifest, ladderSnapContainer;
    private int ladderSnapFmt;
    private final boolean[] ladderSnapTried = new boolean[StartLogic.FORM_COUNT];
    private int attemptGen;

    // Per-open ladder state (reset on every fresh item, never loops).
    private String engine = Learn.ENGINE_BUILTIN;
    private boolean silentFlipDone, noRangeDone;
    private boolean cuesForced; // seek: cues on despite no-Range mark
    private boolean runtimeFlipDone, safePlayer, safePlayerDone, altUrlDone;
    private boolean altDecoderFlipDone; // alt HW<->SW once
    private boolean videoSwFallback; // this file: software video decoder
    // Player-grid explicit material (HW/SW + Platform/
    // FFmpeg columns), this item only: ladder retries
    // keep it, zap/Auto/test clear it. -1 = no pick.
    private int manualHoldVideoSw = -1;
    private int manualHoldAudioFfmpeg = -1;
    // Explicit player/material/test/Auto-manual switch
    // on Live: next start lands at the live edge, not
    // cushion-deep in the old scene. Kept through the
    // switch's own retries until ready; cleared on
    // ready and on zap to a different item.
    private boolean switchLiveEdge;
    // Explicit switch: surface must be reattached to
    // the new engine at ready if no frame rendered
    // yet (black screen, audio playing, exit
    // fullscreen was the only recovery). Cleared on
    // first frame / zap to a different item.
    private boolean switchSurfacePending;
    private boolean videoDecoderSuspect; // HW decoder failed/black/hung
    private boolean audioDecoderSuspect; // audio decoder rejected stream
    private boolean audioTrackSuspect; // AudioTrack init/write rejected
    private boolean runtimeSpeedReset; // recovery attempts at 1x
    private boolean cadenceEffectBypassed;
    private boolean tunnelingOff; // this item: tunneling failed, off
    private boolean passthroughOff; // this item: passthrough sink failed
    private boolean forceStereo; // audio rescue: stereo track only
    private boolean stereoDone;
    private boolean manifestMalformed; // current form proven bad
    private boolean containerBad; // form bytes unparseable: escape form
    // Detected actual format + evidence source (bytes /
    // memory / address / server / setting), Stream info.
    private String detectedExt = "", detectedSource = "";
    private boolean learnedDone, healthDone, adopted;
    private boolean handedBack; // player lives in Learn holder
    private int contentKind; // 0 live 1 movie 2 series 3 episode
    private int uaRotations, reconnects, stallCount;
    // Built-in live form x UA combo (StartLogic): start/alt
    // form slots of this incident, -1 = no combo running.
    private int builtinComboStartFmt = -1, builtinComboAltFmt = -1;
    private final boolean[] fmtTried = new boolean[StartLogic.FORM_COUNT];
    private String host = "", acctKey = "";
    // Buffer cushion ms: Auto learned, or manual size from the
    // top bar. Retuned live in place via the mutable load
    // control (no player rebuild when it changes).
    private int cushionMs = StartLogic.CUSHION_DEFAULT_MS;
    private int cushionTierMs; // quality tier floor, 0 = unknown yet
    private boolean cushionGrown; // rebuffer/stall grew it this open
    // Cushion outgrew the HLS offset baked into the item:
    // rebake inside a counted rebuffer, or turn the next
    // live-edge seek into a restart (StartLogic rule).
    private boolean offsetRebakePending;
    private boolean offsetRebaking; // reentrancy guard
    private long pausedAtMs; // live old-scene: pause/background start
    private long cleanSinceMs, lastAdaptAt, rebufferSinceMs;
    private boolean inRebuffer;
    private int rebufferCount; // this incident (hold/grow)
    private int traceRebufferCount; // whole watch (Info truth)
    private long rebufferTotalMs, peakBufferedAheadMs;
    // Per-attempt peak ahead (whole-watch peak above would
    // misclassify a later network timeout as material).
    private long attemptPeakAheadMs;
    private boolean rebufferSwitchShown; // one-tap line up
    private boolean rebufferCounted; // episode counts/traces (not flap)
    // Buffer trace (Ahmed 2026-12-21: buffers after a
    // while): event ring + aggregates since open, shown
    // in Stream info. Snapshot numbers alone could not
    // show network dropping below stream, buffer draining
    // first, cushion shrinking, or byte cap stopping the
    // loader. Events carry no media/category name.
    private final java.util.ArrayList<String> traceEvents =
            new java.util.ArrayList<>();
    private long traceOpenAtMs, traceLastRebufferAtMs = -1;
    private long traceLongestRebufferMs, traceMinAheadMs = -1;
    private long traceLowAheadMs, traceNetBelowMs;
    private long traceHeldFullMs, traceMaxBehindMs;
    private long traceMinNetBps, traceMaxStreamBps;
    private long traceLastSampleAtMs, traceLastStreamBps;
    private long traceLastBitrateNoteAtMs, traceLastNetNoteAtMs;
    private int traceLastCushionMs = -1, builtinBufferPct = -1;
    private boolean traceLowBuffer;
    // Old-scene drift anchor: wall vs position since ready.
    private long liveAnchorAtMs, liveAnchorPosMs;
    private long liveDriftMs, lastLiveEdgeAtMs;
    private boolean swAudio = true;
    private String curAudioLang = "", curTextLang = "";

    private String audioMime = "", videoDecoder = "", audioDecoder = "";
    private String decoderItemKey = ""; // item the names belong to
    private long droppedFramesTotal, lastDroppedNoteAt;
    // Eligible dropped evidence only (StartLogic
    // .dropEvidenceEligible): join/seek/pause/speed/
    // starved/radio drops count in the Info total above
    // but never here, so they cannot ladder, block
    // healthy or poison SW learning. Window = rolling
    // 30/60s drip evidence; burst stamp = last
    // significant (10+) eligible callback.
    private long dropEvidenceTotal;
    private final StartLogic.DropWindow dropWindow =
            new StartLogic.DropWindow();
    private long lastDropBurstAtMs;
    private boolean dropLadderDone; // one dropped ladder/incident
    private boolean dropLadderPending; // claimed, throttle/pause delayed
    private boolean swDropSuspect; // SW decoder cannot keep up
    private long dropAttemptStartedAtMs; // attempt age, carry-safe
    private long lastSeekGraceAtMs; // seek/surface/pause/speed grace
    private boolean genuineAudioOnly; // radio/logo exempt, cached
    // Audio flipped only as the SW-drop bundle: one
    // silent flip-back stays available (fault: marking
    // silentFlipDone at bundle time stranded it silent).
    private boolean bundledAudioFlip;
    private boolean audioFlipBackDone;
    private boolean mpegFlipDone; // MPEG audio mode flipped once
    // Incident steps preview already spent (carry):
    private boolean unsupportedFlipDone;
    private boolean lagFlipDone;
    private boolean safeSameAudioDone;
    private boolean formBadCarried;
    private boolean dropSeededForNextStart; // carry survives restart
    // Manual engine-switch material carry, per item:
    // proven HW-bad / safe / flipped-audio / drop
    // evidence survives a Built-in interlude, so the
    // return to Exo never restarts full HW at a
    // grown cushion (photo 2026-12-31). Snapshot only
    // from Exo; Built-in defaults never overwrite.
    private String switchCarryKey = "";
    private boolean switchCarryHwBad, switchCarryVideoSw;
    private boolean switchCarrySafe, switchCarrySafeDone;
    private boolean switchCarrySwAudio, switchCarryMpegFlip;
    private boolean switchCarryFlipBack, switchCarryBundled;
    private boolean switchCarrySilentFlip, switchCarryRuntimeFlip;
    private boolean switchCarryTunnelingOff, switchCarryPassthroughOff;
    private boolean switchCarryForceStereo, switchCarryStereoDone;
    private boolean switchCarryAudioBad;
    private long switchCarryDropEvidence, switchCarryDropTotal;
    private long[] pausedDropWindow; // snapshot at pause
    private long pausedDropBurstAgeMs = -1;
    // Analytics identity: listener instance + generation
    // + item it was installed for. A zap reuses the
    // player; the old item's queued callback must not
    // ladder the fresh item.
    private int analyticsGen = -1;
    private int analyticsIdx = -1;
    private String analyticsKey = "";
    // AFR mode this window forced (0 = none) + last diagnostic
    // note, so a stale 50Hz/interlaced pick never survives a
    // zap/engine switch and notes do not spam per zap.
    private int afrModeId;
    private boolean afrCoverMode; // forced mode was resolution cover
    private String lastAfrNote = "";

    private int boostDb;

    private boolean externalReturn; // internal stopped for external
    private String digitBuf = "";
    private boolean resumed = true, mpBuffering;
    private long lastSavePosAt; // periodic resume save (tick)
    private int endedIdx = -1; // finished item: savePos must
    // not resurrect its resume point after markWatched
    private String lastErrorHint = "";
    private int lastHttpCode; // 403/404/511... 0 = not HTTP
    private boolean transientNetworkError; // Exo IO network/timeout
    private boolean scrubbing;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideBar = this::hideControls;
    private final Runnable seekExec = () -> {
        long a = seekAccumMs; seekAccumMs = 0;
        if (a != 0 && !live)
            seekToMs(StartLogic.seekTargetMs(seekBaseMs(), a, durMs()));
        ui.postDelayed(() -> { if (seekLabel != null)
            seekLabel.setVisibility(View.GONE); }, 900);
    };
    private final Runnable hideVolOnly = () -> {
        if (bar != null && bar.getVisibility() != View.VISIBLE) {
            if (volWrap != null) volWrap.setVisibility(View.GONE);
            if (volFade != null) volFade.setVisibility(View.GONE);
        }
    };
    private int sleepMins; // current sleep-timer pick, 0 = Off
    private boolean suppressHandBack; // sleep/error finish
    private final Runnable sleepRun = () -> {
        suppressHandBack = true;
        try { savePos(); } catch (Throwable ignored) { }
        if (!isFinishing()) finish();
    };
    private final Runnable digitCommit = this::commitDigits;
    private long lastTickAt;
    private long lastUiTickAt; // visible-controls refresh gate
    private String lastInfoShown, lastStartShown, lastPlayedShown, lastClockShown;
    // Played time this open: advancing time only
    // (pause/buffer/reconnect excluded), reset per
    // open/zap, survives ladder attempts.
    private long playedMs;
    private final java.text.SimpleDateFormat clockFmt =
            new java.text.SimpleDateFormat("HH:mm", Locale.US);
    private final java.util.Date clockDate = new java.util.Date();
    private final java.util.Map<Integer, String> infoTraceCache =
            new java.util.HashMap<>();
    private final java.util.Map<Long, String> infoDividedCache =
            new java.util.HashMap<>();
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            // One throw in tick must not crash the process
            // or kill the watchdog chain (sudden exit).
            try { tick(); }
            catch (Throwable t) {
                try {
                    BugReport.note("player tick "
                            + t.getClass().getSimpleName());
                } catch (Throwable ignored) { }
            }
            // 4x/s while anything is unsettled (starting, no
            // picture yet, rebuffering, seek in flight) so
            // timeouts/stalls fire on time; steady playback
            // 1x/s. Quran/radio have no rendered frame ever:
            // exempt, or they would tick 4x/s forever.
            boolean fast = !gaveUp && (!readyOnce
                    || (!renderedFrame && !quran
                        && !genuineAudioOnly)
                    || inRebuffer || mpBuffering || seekPending);
            // Dedupe: a tick that re-armed the phase (zap)
            // must not leave two chains running.
            ui.removeCallbacks(this);
            ui.postDelayed(this, fast ? 250 : 1000);
        }
    };
    private final Runnable controlsFallback = this::buildControls;

    /** Reset watchdog phase (zap/manual): next tick in
     *  250ms, never a second chain. */
    private void armWatchdog() {
        ui.removeCallbacks(watchdog);
        ui.postDelayed(watchdog, 250);
    }

    // ------------------------------------------------------------------
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) Ui.immersive(getWindow());
    }

    /** No activity transition animation into/out of the
     *  player (Shamel-fast entry/exit): window animations off
     *  for this activity + pending transition zeroed on entry
     *  and on every finish() path. API-safe at minSdk 21. */
    @Override public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        zapOpenAtNano = System.nanoTime(); // waiting incl. create
        zapAnchorArmed = true;
        getWindow().setWindowAnimations(0);
        overridePendingTransition(0, 0);
        // Throwable, not Exception: an Error (API mismatch /
        // native link) anywhere in start -- build, adopt,
        // network callback, showBar -- must not crash to
        // the launcher. Body below is inside this try.
        try {
        Crash.install(this);
        BugReport.install(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store = new Store(this);
        testCfg = Learn.playerTestCfg(store);
        Ui.applyTheme(store.setting("theme_colour", "Red"));
        speed = StartLogic.initialSpeed(); // never restore stored
        String uaName = store.setting("ua", "Smarters");
        // Explicit mapping: "Browser" matched none of the UA strings
        // and silently fell back to the default.
        defaultUaIdx = StartLogic.defaultUaIndex(uaName);
        uaIdx = defaultUaIdx;
        urls = getIntent().getStringArrayListExtra("urls");
        altUrls = getIntent().getStringArrayListExtra("altUrls");
        names = getIntent().getStringArrayListExtra("names");
        keys = getIntent().getStringArrayListExtra("keys");
        cats = getIntent().getStringArrayListExtra("cats");
        suspectCats = getIntent()
                .getStringArrayListExtra("suspectCats");
        catIds = getIntent().getStringArrayListExtra("catIds");
        servers = getIntent().getStringArrayListExtra("servers");
        idx = getIntent().getIntExtra("start", 0);
        live = getIntent().getBooleanExtra("live", false);
        quran = getIntent().getBooleanExtra("quran", false);
        contentKind = getIntent().getIntExtra("kind", live ? 0 : 1);
        // Server formats Main already cached: first zap reads
        // no SQLite for them (Db fallback stays for zap to
        // another account / direct launch).
        String seedAcct = getIntent().getStringExtra("acctId");
        String seedFormats = getIntent()
                .getStringExtra("allowedFormats");
        if (seedAcct != null && !seedAcct.isEmpty()
                && seedFormats != null)
            serverFormats.put(seedAcct, seedFormats);
        BugReport.note("player live=" + live + " quran=" + quran
                + " items=" + (urls == null ? 0 : urls.size()));
        // Quran surahs repeat the whole list by default (Ahmed);
        // radios are live and unaffected. User choice persists.
        try {
            repeatMode = Integer.parseInt(store.setting(
                    quran && !live ? "quran_repeat" : "repeat_mode",
                    String.valueOf(quran && !live
                            ? StartLogic.REPEAT_ALL
                            : StartLogic.REPEAT_OFF)));
        } catch (Exception ignored) {
            repeatMode = quran && !live ? StartLogic.REPEAT_ALL
                    : StartLogic.REPEAT_OFF;
        }
        if (urls == null || urls.isEmpty() || names == null || keys == null
                || idx < 0 || idx >= urls.size()) {
            Learn.releaseCarry();
            Ui.toast(this, "No stream to play", Toast.LENGTH_LONG).show();
            finish(); return;
        }
        float bright = -1f;
        try { bright = Float.parseFloat(store.setting("brightness", "-1")); }
        catch (Exception ignored) { }
        if (bright > 0f) setBrightness(bright); // dim in controls refresh
        try {
            buildMinimalUi();
            String carryKey = getIntent().getStringExtra("carryKey");
            String carriedEngine = Learn.carryEngine();
            boolean carriedVideoSw = carryKey != null
                    && carryKey.equals(keys.get(idx))
                    && Learn.carryVideoSw();
            boolean carriedSwAudio = carryKey == null
                    || !carryKey.equals(keys.get(idx))
                    || Learn.carrySwAudio();
            // Read url + decoder names BEFORE adopt: adopt
            // clears the holder, so reading after returned ""
            // (fmt detection and V/A info both silently lost).
            String carriedUrl = Learn.carryUrl();
            String carriedVDec = Learn.carryVideoDecoder();
            String carriedADec = Learn.carryAudioDecoder();
            String carriedAMime = Learn.carryAudioMime();
            boolean carriedTunnelingOff = Learn.carryTunnelingOff();
            boolean carriedPassthroughOff = Learn.carryPassthroughOff();
            boolean carriedForceStereo = Learn.carryForceStereo();
            boolean carriedMpPrepared = Learn.carryMpPrepared();
            boolean carriedMpLive = Learn.carryMpLive();
            boolean carriedRendered = Learn.carryRendered();
            boolean carriedReadyOnce = Learn.carryReadyOnce();
            int carriedRetries = Learn.carryRetries();
            int carriedUaIdx = Learn.carryUaIdx();
            int carriedUaRotations = Learn.carryUaRotations();
            int carriedFmtMask = Learn.carryFmtTriedMask();
            int carriedComboStart = Learn.carryComboStart();
            int carriedComboAlt = Learn.carryComboAlt();
            long[] carriedZap = Learn.carryZap();
            long carriedDrift = Learn.carryDrift();
            boolean carriedSafe = Learn.carrySafePlayer();
            boolean carriedSafeDone = Learn.carrySafeDone();
            boolean carriedFlipDone =
                    Learn.carryAudioFlipDone();
            boolean carriedMpegFlip =
                    Learn.carryMpegFlipDone();
            boolean carriedFrozenForm =
                    Learn.carryFrozenFormDone();
            int carriedPinnedFmt = Learn.carryPinnedFmt();
            long[] carriedDrop = {
                    Learn.carryDropEvidence(),
                    Learn.carryDropInfoTotal(),
                    Learn.carryDropBurstAgeMs(),
                    Learn.carryDropAttemptAgeMs() };
            boolean[] carriedDropFlags = {
                    Learn.carryDropLadderDone(),
                    Learn.carryDropPending(),
                    Learn.carrySwDropSuspect(),
                    Learn.carryBundledAudioFlip(),
                    Learn.carryAudioFlipBackDone() };
            long[] carriedDropWindow =
                    Learn.carryDropWindow();
            int carriedBuiltinFrozenStep =
                    Learn.carryBuiltinFrozenStep();
            boolean carriedWorked = Learn.carryWorked();
            boolean carriedPlatformExplicit =
                    Learn.carryPlatformExplicit();
            boolean carriedTransformFlip =
                    Learn.carryTransformFlipDone();
            boolean carriedTransformSilentFlip =
                    Learn.carryTransformSilentFlipDone();
            int carriedHoldVideo =
                    Learn.carryHoldVideoSw();
            int carriedHoldAudio =
                    Learn.carryHoldAudioFfmpeg();
            int carriedCushion = Learn.carryCushionMs();
            int carriedAttempt = Learn.carryAttempt();
            boolean carriedFormBad = Learn.carryFormBad();
            boolean carriedManifestBad =
                    Learn.carryManifestMalformed();
            boolean carriedContainerBad =
                    Learn.carryContainerBad();
            boolean carriedUnsupportedFlip =
                    Learn.carryUnsupportedFlipDone();
            boolean carriedLagFlip =
                    Learn.carryLagFlipDone();
            boolean carriedSafeSameAudio =
                    Learn.carrySafeSameAudioDone();
            boolean carriedEverRendered =
                    Learn.carryEverRendered();
            String carriedDetectedExt =
                    Learn.carryDetectedExt();
            String carriedDetectedSource =
                    Learn.carryDetectedSource();
            int carriedProbeHeld =
                    Learn.carrySwProbeHeld();
            // Dead/fatal/restart incident state too:
            // adopt clears it, and an error/dead preview
            // must not refund its retry budget.
            boolean carriedDead = Learn.carryDead();
            boolean carriedFatal = Learn.carryFatal();
            boolean carriedRestart = Learn.carryRestart();
            long carriedRetryRemain =
                    Learn.carryRetryRemainingMs();
            carryDeadState = carriedDead;
            carryFatalState = carriedFatal;
            carryRestartState = carriedRestart;
            carryRetryRemainMs = carriedRetryRemain;
            // Same EgyMayor session from preview:
            // adopt before any releaseCarry can stop it.
            EgyMayorEngine carriedEgy = carryKey != null
                    && carryKey.equals(keys.get(idx))
                    && getIntent().getBooleanExtra(
                            "carryEgy", false)
                    ? Learn.adoptEgy(carryKey) : null;
            android.media.MediaPlayer carriedMp =
                    carryKey != null && carryKey.equals(keys.get(idx))
                    ? Learn.adoptMp(carryKey) : null;
            String forcedEngine = StartLogic.playerTestEngine(
                    pt(), contentKind, quran, "");
            if (forcedEngine.isEmpty())
                forcedEngine = chooseEngine();
            // Material mismatch with no retry spent: the
            // preview was built without the test material
            // (stale/unwired), adopting it would run the
            // wrong test. With retries spent the ladder
            // may have flipped material legitimately: that
            // incident continues on the same connection.
            int wantPlain = StartLogic
                    .playerTestInitialPlain(pt());
            int wantVideo = StartLogic
                    .playerTestInitialVideoSw(pt());
            int wantAudio = StartLogic
                    .playerTestInitialAudioFfmpeg(pt());
            String wantExt = StartLogic
                    .playerTestFormatExt(pt());
            // Bare/Original token = empty address ext;
            // a pick this server does not declare is
            // filtered to Auto, so it cannot mismatch a
            // carried Auto preview.
            boolean wantEmptyForm = ("bare".equals(wantExt)
                    || "original".equals(wantExt))
                    && !quran && StartLogic.fmtForExt(
                            StartLogic.AUTO_FORMAT, wantExt,
                            formLive(), allowedFormats()) >= 0;
            if (wantEmptyForm
                    || (!wantExt.isEmpty() && !quran
                            && StartLogic.fmtForExt(
                                    StartLogic.AUTO_FORMAT,
                                    wantExt, formLive(),
                                    allowedFormats()) < 0))
                wantExt = "";
            boolean materialMismatch = carriedRetries == 0
                    && !quran
                    && ((carriedMp != null
                            && carriedUrl != null
                            && carriedUrl.length() > 0
                            && StartLogic.testFormCarryMismatch(
                                    urls.get(idx), carriedUrl,
                                    wantExt, wantEmptyForm,
                                    formLive(),
                                    allowedFormats())));
            if (materialMismatch
                    || (!forcedEngine.isEmpty()
                    && (carriedMp != null
                            && !Learn.ENGINE_BUILTIN
                                .equals(forcedEngine)))) {
                // Adopt already cleared the holder, so
                // releaseCarry() alone leaked the adopted
                // player/connection: release the locals.
                if (carriedMp != null)
                    Ui.parkBuiltIn(carriedMp);
                Learn.releaseCarry();
                carriedMp = null;
            }
            if (carriedMp == null && carriedEgy == null)
                Learn.releaseCarry();
            if (carriedEgy != null) {
                // Surface swap only: same connection,
                // decoder, audio, buffer, form, UA.
                egy = carriedEgy;
                egyActive = true;
                egySw = egy.wantSw();
                engine = StartLogic.ENGINE_EGYMAYOR;
                egy.setListener(() -> ui.post(() -> {
                    if (egyActive) egyTick();
                }));
                egy.setMuted(false);
                // v240 seed played tick: adopt never set
                // egyLastTickMs, first egyTick added epoch
                // ms, played 499686:40:02.
                egyOpenAtMs = System.currentTimeMillis();
                egyLastTickMs = egyOpenAtMs;
                if (egy.isPaused()) egy.togglePause();
                readyOnce = egy.rendered() > 0;
                renderedFrame = readyOnce;
                if (readyOnce) hideStaleCover();
                if (surfaceReady && surface != null)
                    egy.setSurface(surface.getHolder()
                            .getSurface());
                setPlayerTitle((idx + 1) + ". "
                        + names.get(idx));
                updateEngineBtn();
                updateSeekRow();
                armWatchdog();
            } else if (carriedMp != null)
                adoptCarriedMp(carriedMp, carriedUrl,
                        carriedMpPrepared, carriedMpLive,
                        carriedRendered, carriedReadyOnce,
                        carriedRetries, carriedUaIdx,
                        carriedUaRotations, carriedFmtMask,
                        carriedComboStart, carriedComboAlt,
                        carriedZap, carriedDrift,
                        carriedFrozenForm, carriedPinnedFmt,
                        carriedDrop,
                        carriedDropFlags,
                        carriedDropWindow,
                        carriedBuiltinFrozenStep,
                        carriedWorked, carriedVideoSw,
                        carriedSwAudio,
                        carriedPlatformExplicit,
                        carriedTransformFlip,
                        carriedTransformSilentFlip,
                        carriedHoldVideo, carriedHoldAudio,
                        carriedCushion, carriedSafe,
                        carriedSafeDone, carriedFlipDone,
                        carriedMpegFlip,
                        carriedTunnelingOff,
                        carriedPassthroughOff,
                        carriedForceStereo, carriedVDec,
                        carriedADec, carriedAMime,
                        carriedAttempt, carriedFormBad,
                        carriedManifestBad,
                        carriedContainerBad,
                        carriedUnsupportedFlip,
                        carriedLagFlip,
                        carriedSafeSameAudio,
                        carriedEverRendered,
                        carriedDetectedExt,
                        carriedDetectedSource,
                        carriedProbeHeld);
            else startFresh(idx);
            // Controls build tied to surfaceCreated (after
            // the pending Built-in/Exo attach there), not
            // a fixed delay: the ~400-line build on the main
            // thread delayed surface/prepare, and a fixed
            // 300ms both raced slow surfaces and idled fast
            // ones. Surface already up (attach done in
            // start/adopt): next looper turn. No surface:
            // 1200ms fallback so controls always arrive.
            // State replay in buildControls covers the gap.
            if (surfaceReady) ui.post(controlsFallback);
            else ui.postDelayed(controlsFallback, 1200);
        } catch (Throwable e) {
            BugReport.error("Player failed to start",
                    e.getClass().getSimpleName() + ": "
                            + e.getMessage());
            Ui.toast(this, "Player failed to start: "
                    + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        armWatchdog();
        registerNetworkCallback();
        showBar();
        } catch (Throwable e) {
            try {
                BugReport.error("Player failed to start",
                        e.getClass().getSimpleName() + ": "
                                + e.getMessage());
                Ui.toast(this, "Player failed to start: "
                        + e.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
            finish();
        }
    }

    /** Retry-pending preview carried into fullscreen: keep
     *  the remaining slot-release backoff and retry count
     *  instead of reconnecting at once beside a held slot.
     *  Returns true when handled (delayed startEngine on the
     *  same engine; reconnects preserved, attempt counted
     *  by startEngineInner). */
    private boolean startCarriedRetryOrFresh() {
        android.content.Intent in = getIntent();
        boolean retryPending = in != null
                && in.getBooleanExtra(
                        "carryRetryPending", false);
        if (!retryPending && !carryDeadState
                && !carryRestartState
                && reconnects == 0 && !fatalExhausted) {
            // Adopt already seeded actual preview material/
            // incident; startFresh/resetOpenState wiped it
            // back to defaults (reconnect with other
            // material). Restart on seeded state.
            msg.setText("Loading\u2026");
            updateEngineBtn();
            updateSeekRow();
            startEngine();
            armWatchdog();
            return true;
        }
        // Error/dead adopted preview: incident state
        // adopt already seeded (reconnects, fmt/UA/flips)
        // stands; intent extras only raise it, never
        // refund it to a fresh budget. Dead/fatal with
        // the budget spent stays dead (switch line),
        // it does not resurrect as try 1.
        if (in != null && in.hasExtra("carryRetries"))
            reconnects = Math.max(reconnects,
                    in.getIntExtra("carryRetries", 0));
        if (in != null)
            workedThisOpen |= in.getBooleanExtra(
                    "carryWorked", false);
        attemptsThisItem = Math.max(attemptsThisItem,
                in != null ? in.getIntExtra(
                        "carryAttempt", 0) : 0);
        attemptsThisItem = Math.max(attemptsThisItem,
                reconnects + 1);
        fatalExhausted |= carryFatalState;
        if ((carryDeadState || fatalExhausted)
                && !retryForever()
                && reconnects >= StartLogic
                        .playerTestMaxReconnects(pt())) {
            gaveUp = true;
            exhausted(fatalExhausted
                    ? "Player could not start"
                    : "stream failed in preview");
            return true;
        }
        // Next-step state preview already claimed: reset/
        // adopt must not re-run form/UA/material steps.
        // fmt/UA/audio-flip/tried/combo from the intent;
        // videoSw/tunneling/passthrough/forceStereo were
        // applied by adopt from the Learn carry.
        int carryFmt = in == null ? -1
                : in.getIntExtra("carryFmt", -1);
        if (carryFmt >= 0 && carryFmt < fmtTried.length) {
            fmtIdx = carryFmt;
            refreshDetectedFromFmt();
        }
        int carryUa = in == null ? -1
                : in.getIntExtra("carryUaIdx", -1);
        if (carryUa >= 0 && carryUa < UAS.length)
            uaIdx = carryUa;
        if (in != null && in.hasExtra("carryUaRotations"))
            uaRotations = Math.max(uaRotations,
                    Math.min(3, in.getIntExtra(
                            "carryUaRotations", 0)));
        if (in != null && in.hasExtra(
                "carryFmtTriedMask")) {
            int mask = in.getIntExtra(
                    "carryFmtTriedMask", 0);
            for (int k = 0; k < fmtTried.length; k++)
                fmtTried[k] |= (mask & (1 << k)) != 0;
        }
        if (in != null && in.hasExtra("carryComboStart"))
            builtinComboStartFmt =
                    in.getIntExtra("carryComboStart", -1);
        if (in != null && in.hasExtra("carryComboAlt"))
            builtinComboAltFmt =
                    in.getIntExtra("carryComboAlt", -1);
        if (retryPending) mpegFlipDone = in.getBooleanExtra(
                "carryMpegFlipDone", false);
        if (in != null && in.hasExtra("carryPinnedFmt"))
            pinnedFmt = in.getIntExtra("carryPinnedFmt", -1);
        String carryMime = in == null ? null
                : in.getStringExtra(
                "carryAudioMime");
        if (carryMime != null && carryMime.length() > 0)
            audioMime = carryMime;
        if (in != null && in.hasExtra("carrySwAudio"))
            swAudio = in.getBooleanExtra(
                    "carrySwAudio", swAudio);
        if (in != null && in.hasExtra("carryVideoSw"))
            videoSwFallback = in.getBooleanExtra(
                    "carryVideoSw", videoSwFallback);
        // Actual preview material, retry-pending twin
        // of the Learn carry: holds/transform/cushion
        // follow, no re-decide reconnect.
        if (in != null && in.hasExtra(
                "carryHoldVideoSw"))
            manualHoldVideoSw = in.getIntExtra(
                    "carryHoldVideoSw", -1);
        if (in != null && in.hasExtra(
                "carryHoldAudioFfmpeg"))
            manualHoldAudioFfmpeg = in.getIntExtra(
                    "carryHoldAudioFfmpeg", -1);
        if (in != null && in.getBooleanExtra(
                "carryPlatformExplicit", false)
                && manualHoldAudioFfmpeg < 0)
            manualHoldAudioFfmpeg = 0;
        if (in != null && in.hasExtra(
                "carryTransformFlipDone"))
            builtinTransformFlipDone =
                    in.getBooleanExtra(
                            "carryTransformFlipDone",
                            false);
        if (in != null && in.hasExtra(
                "carryTransformSilentFlipDone"))
            builtinTransformSilentFlipDone =
                    in.getBooleanExtra(
                            "carryTransformSilentFlipDone",
                            false);
        if (in != null && in.getIntExtra(
                "carryCushionMs", 0) > 0) {
            cushionMs = in.getIntExtra(
                    "carryCushionMs", cushionMs);
            traceLastCushionMs = cushionMs;
        }
        if (in != null && in.hasExtra(
                "carryTunnelingOff"))
            tunnelingOff = in.getBooleanExtra(
                    "carryTunnelingOff", false);
        if (in != null && in.hasExtra(
                "carryPassthroughOff"))
            passthroughOff = in.getBooleanExtra(
                    "carryPassthroughOff", false);
        if (in != null && in.hasExtra(
                "carryForceStereo"))
            forceStereo = in.getBooleanExtra(
                    "carryForceStereo", false);
        // Flip claimed in preview: both flags done,
        // unless it was the SW-drop bundle, whose silent
        // flip-back must survive the press.
        if (in != null && in.getBooleanExtra(
                "carryBundledAudioFlip",
                false)) {
            bundledAudioFlip = true;
            silentFlipDone = false;
            runtimeFlipDone = true;
        } else if ((in != null && in.getBooleanExtra(
                "carryAudioFlip", false)) || mpegFlipDone) {
            // MPEG flip claimed in preview (incl. flip
            // TO platform, carryAudioFlip=false): silent/
            // runtime flips must not flip it back.
            silentFlipDone = true;
            runtimeFlipDone = true;
        }
        if (in != null && in.hasExtra(
                "carryDropEvidence")) {
            long[] win = in.getLongArrayExtra(
                    "carryDropWindow");
            seedDropState(
                    in.getLongExtra("carryDropEvidence", 0),
                    in.getLongExtra("carryDropInfoTotal", 0),
                    in.getLongExtra("carryDropBurstAgeMs", -1),
                    in.getBooleanExtra(
                            "carryDropLadderDone", false),
                    false,
                    in.getBooleanExtra(
                            "carrySwDropSuspect", false),
                    in.getLongExtra(
                            "carryDropAttemptAgeMs", 0),
                    win, bundledAudioFlip,
                    in.getBooleanExtra(
                            "carryAudioFlipBackDone", false));
        }
        // Safe step claimed in preview (retry-pending
        // plain restart): keep plain identity + spent.
        if (in != null && in.hasExtra(
                "carrySafePlayer")) {
            safePlayer = in.getBooleanExtra(
                    "carrySafePlayer", false);
            safePlayerDone = in.getBooleanExtra(
                    "carrySafeDone", false) || safePlayer;
            if (safePlayer) {
                silentFlipDone = true;
                runtimeFlipDone = true;
                tunnelingOff = true;
                passthroughOff = true;
                // Preserve clock preview claimed:
                // safeAudioSw forced FFmpeg on MPEG
                // with flip unspent, undoing safe
                // same-audio platform attempt.
            }
        }
        long remain = Math.max(carryRetryRemainMs,
                in != null ? Math.max(0, in.getLongExtra(
                        "carryRetryRemainingMs", 0)) : 0);
        msg.setText(retryStatusText());
        if (remain <= 0) { startEngine(); return true; }
        reconnectPending = true;
        reconnectDeadlineMs =
                System.currentTimeMillis() + remain;
        postRetryRunnable(remain);
        return true;
    }

    /** Preview carry-over: take over the running player, no reconnect. */
    private void adoptCarriedMp(android.media.MediaPlayer carried,
            String carriedUrl, boolean carriedPrepared,
            boolean carriedLive, boolean carriedRendered,
            boolean carriedReadyOnce, int carriedRetries,
            int carriedUaIdx, int carriedUaRotations,
            int carriedFmtMask, int carriedComboStart,
            int carriedComboAlt,
            long[] carriedZap, long carriedDrift,
            boolean carriedFrozenForm, int carriedPinnedFmt,
            long[] carriedDrop,
            boolean[] carriedDropFlags,
            long[] carriedDropWindow,
            int carriedBuiltinFrozenStep,
            boolean carriedWorked, boolean carriedVideoSw,
            boolean carriedSwAudio,
            boolean carriedPlatformExplicit,
            boolean carriedTransformFlip,
            boolean carriedTransformSilentFlip,
            int carriedHoldVideo, int carriedHoldAudio,
            int carriedCushion, boolean carriedSafe,
            boolean carriedSafeDone,
            boolean carriedFlipDone,
            boolean carriedMpegFlip,
            boolean carriedTunnelingOff,
            boolean carriedPassthroughOff,
            boolean carriedForceStereo,
            String carriedVDec, String carriedADec,
            String carriedAMime, int carriedAttempt,
            boolean carriedFormBad,
            boolean carriedManifestBad,
            boolean carriedContainerBad,
            boolean carriedUnsupportedFlip,
            boolean carriedLagFlip,
            boolean carriedSafeSameAudio,
            boolean carriedEverRendered,
            String carriedDetectedExt,
            String carriedDetectedSource,
            int carriedProbeHeld) {
        resetOpenState(idx);
        // Incident state follows too: form escapes /
        // flips preview already spent stay spent.
        attemptsThisItem = Math.max(attemptsThisItem,
                carriedAttempt);
        formBadCarried = carriedFormBad;
        manifestMalformed = carriedManifestBad;
        containerBad = carriedContainerBad;
        unsupportedFlipDone = carriedUnsupportedFlip;
        lagFlipDone = carriedLagFlip;
        safeSameAudioDone = carriedSafeSameAudio;
        everRenderedThisOpen |= carriedEverRendered;
        if (carriedDetectedExt != null
                && !carriedDetectedExt.isEmpty()) {
            detectedExt = carriedDetectedExt;
            detectedSource = carriedDetectedSource;
        }
        builtinSwProbeHeld = carriedProbeHeld;
        // Fullscreen follows the preview player: actual
        // carried material over the defaults/Apply
        // resetOpenState just seeded. Re-seeding was
        // the reconnect: next flip/retry check ran
        // different HW/SW/Platform/Transform material
        // than the running player/proxy session.
        videoSwFallback = carriedVideoSw;
        swAudio = carriedSwAudio;
        manualHoldVideoSw = carriedHoldVideo;
        manualHoldAudioFfmpeg = carriedHoldAudio >= 0
                ? carriedHoldAudio
                : carriedPlatformExplicit ? 0 : -1;
        builtinTransformFlipDone =
                carriedTransformFlip;
        builtinTransformSilentFlipDone =
                carriedTransformSilentFlip;
        safePlayer = carriedSafe;
        safePlayerDone = carriedSafeDone || carriedSafe;
        if (carriedSafe) {
            silentFlipDone = true;
            runtimeFlipDone = true;
        }
        mpegFlipDone = carriedMpegFlip;
        tunnelingOff = carriedTunnelingOff
                || carriedSafe;
        passthroughOff = carriedPassthroughOff
                || carriedSafe;
        forceStereo = carriedForceStereo;
        // Never shrink a cushion preview proved it
        // needs; adopt retune was a rebuffer loop.
        if (carriedCushion > cushionMs) {
            cushionMs = carriedCushion;
            traceLastCushionMs = cushionMs;
        }
        if (carriedVDec != null
                && !carriedVDec.isEmpty())
            videoDecoder = carriedVDec;
        if (carriedADec != null
                && !carriedADec.isEmpty())
            audioDecoder = carriedADec;
        if (carriedAMime != null
                && !carriedAMime.isEmpty())
            audioMime = carriedAMime;
        seedDropState(carriedDrop[0], carriedDrop[1],
                carriedDrop[2], carriedDropFlags[0],
                false, carriedDropFlags[2],
                carriedDrop[3], carriedDropWindow,
                carriedDropFlags[3], carriedDropFlags[4]);
        // Spent in preview (either engine) stays spent:
        // a later runtime switch to Exo on this item
        // must not spend the form escape a second time.
        frozenFormDone = carriedFrozenForm;
        builtinFrozenStepDone =
                carriedBuiltinFrozenStep;
        pinnedFmt = carriedPinnedFmt;
        reconnects = Math.max(0, carriedRetries);
        workedThisOpen |= carriedWorked;
        attemptsThisItem = reconnects + 1;
        if (carriedUaIdx >= 0 && carriedUaIdx < UAS.length)
            uaIdx = carriedUaIdx;
        uaRotations = Math.max(0, Math.min(3,
                carriedUaRotations));
        for (int k = 0; k < fmtTried.length; k++)
            fmtTried[k] = (carriedFmtMask & (1 << k)) != 0;
        builtinComboStartFmt = carriedComboStart;
        builtinComboAltFmt = carriedComboAlt;
        seedCarriedZap(carriedZap, carriedRendered,
                carriedPrepared || carriedReadyOnce);
        if (live && !quran) fmtIdx = StartLogic.fmtForLiveUrl(
                urls.get(idx),
                StartLogic.AUTO_FORMAT,
                carriedUrl, fmtIdx, allowedFormats());
        refreshDetectedFromFmt();
        pinProvenBeforeFrame = StartLogic.formPinned(
                pinnedFmt, fmtIdx);
        firstFrameUnproven = carriedRendered
                && firstFrameMs >= 0
                && !pinProvenBeforeFrame;
        if (carriedRendered && pinnedFmt < 0 && !quran)
            pinnedFmt = fmtIdx;
        engine = Learn.ENGINE_BUILTIN;
        adopted = true;
        mp = carried;
        BuiltinProxy.Session carriedProxy =
                BuiltinProxy.current();
        builtinProxyActive = carriedProxy != null
                && !carriedProxy.closed
                && idx >= 0 && idx < keys.size()
                && keys.get(idx).equals(carriedProxy.key);
        remuxActive = builtinProxyActive
                && carriedProxy.mode
                        != StartLogic.REMUX_NONE;
        trace("carried from preview (same connection)"
                + (carriedDrift > 0 ? ", drift "
                        + StartLogic.formatSeconds(carriedDrift)
                        : ""));
        if (!carriedLive) {
            // Preview dead/reset/retry-backoff player:
            // prepared=false here is NOT preparing, no
            // onPrepared will ever fire. Restart at once
            // on this same instance/engine (old connection
            // already closed) instead of Loading until the
            // start-timeout error/retry message.
            startCarriedRetryOrFresh();
            return;
        }
        builtinHealthy = true; // carried preparing/playing
        mpPrepared = carriedPrepared;
        if (mpPrepared) {
            long pos = 0;
            try { pos = mp.getCurrentPosition(); }
            catch (Exception ignored) { }
            stampLiveAnchor(pos, carriedDrift);
        }
        attachMpListeners();
        pendingBuiltIn = false;
        if (surfaceReady) try {
            mp.setSurface(surface.getHolder().getSurface());
        } catch (Exception ignored) { }
        zapAt = System.nanoTime();
        startAt = lastAdvanceAt = System.currentTimeMillis();
        lastPos = -1;
        videoW = mpPrepared ? mp.getVideoWidth() : 0;
        videoH = mpPrepared ? mp.getVideoHeight() : 0;
        rememberMeasuredQuality(videoW, videoH);
        applyAspect();
        if (videoW > 0) matchDisplayMode(true);
        else if (mpPrepared) clearAfrMode(); // audio-only/no size
        setPlayerTitle((idx + 1) + ". " + names.get(idx)
                + (live ? "   \u25cf LIVE" : ""));
        boolean playing = false;
        try { playing = mpPrepared && mp.isPlaying(); }
        catch (Exception ignored) { }
        // Built-in prepared is truthful ready; carried
        // ready-once covers prepared-then-buffering.
        // Rendered alone never sets readyOnce.
        readyOnce = mpPrepared || carriedReadyOnce;
        if (readyOnce) readyAt = System.currentTimeMillis();
        renderedFrame = carriedRendered;
        everRenderedThisOpen |= carriedRendered;
        if (carriedRendered) hideStaleCover();
        else showStaleCover();
        renderedAtMs = carriedRendered
                ? System.currentTimeMillis() : 0;
        if (playing) {
            // Already playing in preview: onPrepared and
            // VIDEO_RENDERING_START fired there and never refire
            // here. Ready must not wait for videoW > 0: an
            // audio-only / size-late channel stayed not-ready
            // and the start-timeout ladder reconnected a stream
            // that was playing (Exo adopt already did this).
            // renderedFrame is the carried rendered flag only:
            // videoW > 0 with audio-only playback (HEVC track
            // unselected/dropped by stagefright) marked picture
            // proven and exempted the no-picture watchdog.
            msg.setText("");
        } else {
            // Rendered in preview, buffering/paused at press:
            // no Loading message over a carried picture.
            msg.setText(carriedRendered || readyOnce
                    ? "" : retryStatusText());
            // Prepared but paused (buffering hand-over):
            // start is valid. Still preparing: start() is
            // an invalid-state call, transfers the player
            // to Error and fires -38/0 -- onPrepared
            // starts it instead (userPaused is false).
            if (!playing && mpPrepared) try { mp.start(); }
            catch (Exception ignored) { }
        }
        if (mpPrepared) try { mp.setVolume(1f, 1f); }
        catch (Exception ignored) { }
        // Boost: onPrepared never refires for adopted
        // playing player.
        if (mpPrepared) try {
            applyBoost(mp.getAudioSessionId());
        } catch (Exception ignored) { }
        if (playing) selectLearnedBuiltInTracks();
        else refreshBuiltInDecoders(); // V/A info before start
        setSpeedNow();
        if (playing) checkBuiltInAudio(); // silent in preview too
        applyQualityCushion(); // tier record only: Built-in buffer
        // is platform-controlled. No live-edge restart on
        // carry: continuous watching, one connection; the
        // stall watchdog ladders only a frozen stream.
        if (carriedRendered && !quran) scheduleGreenCheck(400);
        updateEngineBtn();
        updateSeekRow();
        dropSeededForNextStart = false;
    }

    /** Start-path UI only: surface + dim + message, so
     *  adopt/startFresh (prepare) is not delayed by building
     *  ~400 lines of controls. Everything the start/error
     *  paths dereference synchronously is here (surface,
     *  dimView, msg); control helpers are null-guarded and
     *  title/switch-line/show-hide state is replayed when
     *  buildControls lands a looper turn later. */
    private void showStaleCover() {
        if (staleCover != null && StartLogic.staleFrameCover(
                true, renderedFrame, quran || genuineAudioOnly,
                false))
            staleCover.setVisibility(View.VISIBLE);
        else if (staleCover != null
                && (quran || genuineAudioOnly))
            staleCover.setVisibility(View.GONE);
    }

    private void hideStaleCover() {
        if (staleCover != null)
            staleCover.setVisibility(View.GONE);
    }

    private SurfaceView makeSurface() {
        SurfaceView sv = new SurfaceView(this);
        sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                if (sv != surface) return; // stale after IJK
                surfaceReady = true;
                pendingSurfaceSinceMs = 0;
                // Surface teardown time is not stall/hang/
                // no-picture time: re-anchor every recreate
                // (advance, start/ready timeout clock,
                // rendered age). Watchdogs gate on
                // surfaceReady while invalid, so a lost
                // surface never false-ladders; recreation
                // restarts their clocks from now.
                surfaceReanchorGen = attemptGen;
                long nowMs = System.currentTimeMillis();
                lastAdvanceAt = nowMs;
                if (readyOnce) readyAt = nowMs;
                else startAt = nowMs;
                if (renderedFrame) renderedAtMs = nowMs;
                graceFrozenFrame();
                if (egyActive && egy != null) {
                    egy.setSurface(h.getSurface());
                } else if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    if (pendingBuiltIn) { pendingBuiltIn = false; startBuiltIn(); }
                    else if (mp != null) try { mp.setSurface(h.getSurface()); }
                            catch (Exception ignored) { }
                }
                // Attach done: deferred controls build now,
                // off the surface/prepare path (see onCreate).
                if (!controlsBuilt) ui.post(controlsFallback);
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) {
                if (sv == surface) applyAspect();
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                if (sv != surface) return; // stale after IJK
                surfaceReady = false;
                if (egyActive && egy != null) egy.setSurface(null);
                else if (mp != null) try { mp.setSurface(null); } catch (Exception ignored) { }
            }
        });
        return sv;
    }


    private void buildMinimalUi() {
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(0xFF000000);
        surface = makeSurface();
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        // Stale-frame cover above the surface, below dim/
        // msg/controls: SurfaceView retains the previous
        // channel's last frame across zap/retry/switch
        // until the new attempt renders. Shown at every
        // attempt start, hidden on this attempt's first
        // frame; healthy carry hides it before first draw.
        staleCover = new View(this);
        staleCover.setBackgroundColor(0xFF000000);
        staleCover.setClickable(false);
        staleCover.setFocusable(false);
        root.addView(staleCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Dim overlay for brightness (TV boxes often cannot change
        // the real backlight): black, alpha up to 85% at 0%.
        dimView = new View(this);
        dimView.setBackgroundColor(0xFF000000);
        dimView.setAlpha(0f);
        dimView.setClickable(false);
        dimView.setFocusable(false);
        root.addView(dimView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        msg = Ui.text(this, "", 16, Ui.ERR, false);
        msg.setClickable(false); msg.setFocusable(false);
        msg.setGravity(Gravity.CENTER);
        // Overscan-safe sides: dead/retry text ran edge to
        // edge and TV overscan clipped its first words
        // ("...retries on...", Ahmed photo 2026-12-17).
        msg.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), 0);
        FrameLayout.LayoutParams msgLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        msgLp.topMargin = Ui.dp(this, 70);
        root.addView(msg, msgLp);
        egySubtitle = Ui.text(this, "", 20, 0xFFFFFFFF, true);
        egySubtitle.setGravity(Gravity.CENTER);
        egySubtitle.setShadowLayer(4, 0, 2, 0xFF000000);
        egySubtitle.setClickable(false);
        egySubtitle.setFocusable(false);
        egySubtitle.setVisibility(View.GONE);
        FrameLayout.LayoutParams subLp =
                new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        subLp.bottomMargin = Ui.dp(this, 90);
        subLp.leftMargin = Ui.dp(this, 40);
        subLp.rightMargin = Ui.dp(this, 40);
        root.addView(egySubtitle, subLp);
        // Red TEST badge: a test run must never be mistaken
        // for normal playback in a photo. Always visible in
        // test mode (controls hidden or not), gone in
        // Current. Non-focusable, never takes a press.
        testBadge = Ui.text(this, "", 12, 0xFFFFFFFF, true);
        testBadge.setBackground(Ui.round(this, 0xFFC62828,
                0xFFFFFFFF, 8));
        testBadge.setPadding(Ui.dp(this, 8), Ui.dp(this, 2),
                Ui.dp(this, 8), Ui.dp(this, 2));
        testBadge.setClickable(false);
        testBadge.setFocusable(false);
        FrameLayout.LayoutParams badgeLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.LEFT);
        badgeLp.leftMargin = Ui.dp(this, 24);
        badgeLp.topMargin = Ui.dp(this, 10);
        root.addView(testBadge, badgeLp);
        updateTestBadge();
        root.setOnClickListener(v -> {
            // Tap in the deferred-build gap toggles the
            // wanted state (replayed at build) and queues
            // Play focus when turning controls on.
            if (!controlsBuilt) {
                if (controlsWanted) {
                    pendingFocusPlay = false;
                    hideControls();
                } else {
                    pendingFocusPlay = true;
                    showBar();
                }
                return;
            }
            // Single click/tap toggles controls.
            if (bar != null && bar.getVisibility() == View.VISIBLE) {
                ui.removeCallbacks(hideBar);
                hideControls();
            } else showBar();
        });
        Ui.contextClick(root, () -> handleBack());
        // Root size change (immersive settling, rotation,
        // PiP return): the surface holds fixed pixel layout
        // params from the last applyAspect, so re-apply or it
        // stays the old smaller box centred ("not full").
        root.addOnLayoutChangeListener((v, l, t, r, b,
                ol, ot, orr, ob) -> {
            if (r - l != orr - ol || b - t != ob - ot)
                applyAspect();
        });
        setContentView(root);
    }

    private String chooseEngine() {
        if (autoTestActive && autoEngine.length() > 0)
            return autoEngine;
        // Fresh start: explicit Apply-to-all for Live/
        // Movies/Series, otherwise settled defaults. Quran
        // always Exo modern / Built-in old Android.
        // Normal runtime change is current item only.
        // Player test overrides: forced engine, or the
        // old-default by-type engine ignoring Apply.
        return StartLogic.playerTestEngine(pt(), contentKind,
                quran, StartLogic.engineForType(contentKind,
                        quran,
                store.setting("engine_all", ""),
                        quran ? "" : store.setting(
                                StartLogic.sectionEngineKey(
                                        contentKind),
                                ""),
                        android.os.Build.VERSION.SDK_INT));
    }

    private void startFresh(int i) {
        startFresh(i, false);
    }

    /** keepEngine: same item restart (carried preview that
     *  never got going, Retry after dead) keeps the runtime
     *  player Ahmed chose for this item. Every different
     *  item (zap, next/previous, auto-next, Channels pick)
     *  starts on Apply-to-all/default again. */
    private void startFresh(int i, boolean keepEngine) {
        // Zap to another item stops an Auto run (its
        // option/record belong to the old item); the
        // Auto runner itself reopens the SAME item.
        if (autoTestActive && i != autoItemIdx)
            stopAutoTest(false);
        if (adopted && i != idx) {
            // Leaving the carried item: rebuild next Exo use so the
            // silent-audio probe is installed for the rest of the session.
            adopted = false;
        }
        resetOpenState(i);
        if (!keepEngine) {
            engine = chooseEngine();
            if (StartLogic.ENGINE_EGYMAYOR
                    .equals(engine)) {
                // Apply EgyMayor to section/all: fresh
                // item starts on EgyMayor engine in
                // this GUI, stored HW/SW variant.
                String stored = store.setting(
                        StartLogic.sectionEngineKey(
                                contentKind), "");
                if (!StartLogic.ENGINE_EGYMAYOR.equals(
                        StartLogic.storedApplyEngine(
                                stored)))
                    stored = store.setting(
                            "engine_all", "");
                egySw = StartLogic.parseApplyVariant(
                        stored)[0] == 1;
                egyActive = true;
            } else {
                // Apply/default changed to Built-in:
                // clear stale EgyMayor zap state.
                if (egyActive) stopEgyMayor();
                egyActive = false;
            }
        }
        setPlayerTitle((idx + 1) + ". " + names.get(idx));
        msg.setText("Loading…");
        updateEngineBtn();
        updateSeekRow();
        if (egyActive) {
            // Zap/Next/Channels in EgyMayor Player:
            // same GUI, engine restarts on new item
            // at its resume point, one connection.
            startEgyMayorCurrent(pendingSeekMs);
            armWatchdog();
            return;
        }
        startEngine();
        armWatchdog(); // phase reset, single chain
    }

    /** (Re)start the current item on the current engine/form/UA. */
    /** Start must never kill the app: an Error building
     *  the player (FFmpeg link, Exo/platform API
     *  mismatch) escaped every catch (Exception) and a
     *  channel click crashed to the launcher (Ahmed video
     *  2026-12-17). Release both engines (native state
     *  unknown) and enter the existing ladder: Exo
     *  runtime recovery removes our renderers step by
     *  step (plain player), exactly 3 retries, then dead
     *  with the one-tap switch. Same engine, no auto-switch. */
    private void startEngine() {
        if (egyActive) {
            // Funnel guard: no Built-in start beside
            // EgyMayor engine (one connection), any
            // caller (network, ladder, seek, resume).
            startEgyMayorCurrent(live ? 0
                    : pendingSeekMs > 0 ? pendingSeekMs
                    : curPosMs());
            return;
        }
        ++startToken;
        adopted = false; // releaseAlt side effect kept
        try {
            startEngineInner();
        } catch (Throwable t) {
            try { releaseBuiltIn(); } catch (Throwable ignored) { }
            lastErrorHint = " " + StartLogic.startErrorLabel(t);
            if (StartLogic.fatalStartError(t)) {
                fatalExhausted = true;
                exhausted("Player could not start: "
                        + StartLogic.startErrorLabel(t));
                return;
            }
            ladder("Player could not start: "
                    + StartLogic.startErrorLabel(t),
                    KIND_ERROR);
        }
    }

    private void startEngineInner() {
        // Audio focus + pre-mute restore claim AFTER prepare
        // (onReadyCommon: Built-in onPrepared before start,
        // Exo READY), not here: claiming at attempt start
        // ducked other apps through long buffering/failures
        // and raised volume before any sound existed.
        pendingSwitchLine = null; // stale line never replays
        pendingSwitchFromDead = false;
        transientNetworkError = false;
        reconnectPending = false;
        reconnectDeadlineMs = 0;
        failureLogged = false;
        playerCleared = false;
        // Close any rebuffer episode the failed attempt left
        // open: Built-in BUFFERING_END may never fire on the
        // new attempt, leaving inRebuffer stuck true forever
        // (drift return blocked, trace total growing, count
        // frozen). One funnel: retry/switch/seek/live-edge.
        traceRebufferEnd();
        builtinBufferPct = -1;
        builtinHoldActive = false;
        traceLowBuffer = false;
        builtinHealthy = false;
        mpPrepared = false; // new attempt: preparing again
        ladderSnapValid = false;
        hideAudioLine(); // stale line never survives an attempt
        rebufferSwitchShown = false; // re-offer if it recurs
        // API 23-25: explicit IJK stays IJK, only a
        // Exo pick falls to Built-in (StartLogic).
        engine = StartLogic.engineAfterSdkGate(engine,
                android.os.Build.VERSION.SDK_INT, quran);
        // swAudio is ladder material: resetting it here
        // every attempt killed every audio flip.
        // Hang context must name the real screen/engine:
        // it stayed "Live catalogue shown player=none" from
        // Main through fullscreen, hiding where the 8s
        // alt draw hang actually was.
        BugReport.setContext(quran ? "Quran"
                : live ? "Live" : "VOD", "fullscreen", engine);
        attemptGen++;
        // Restart after a rendered frame: live-edge start,
        // never cushion-deep replay (scene repeat).
        if (StartLogic.restartLiveEdge(live, quran,
                attemptsThisItem, everRenderedThisOpen)
                && !switchLiveEdge) {
            switchLiveEdge = true;
            trace("restart live edge start " + engine
                    + " (no scene repeat)");
        }
        attemptsThisItem++;
        // Reused player (zap/retry/seek): fresh analytics
        // identity for this attempt, or the old item's
        // queued dropped callback ladders this one.
        if (switchLiveEdge && live && !quran)
            trace("switch live edge start " + engine);
        if (StartLogic.retryTraceDue(reconnects,
                retryForever()))
            trace("attempt " + attemptsThisItem + " " + engine
                    + " " + formLabel() + " UA " + UAS[uaIdx]);
        // Resume/retry/seek initial position on an invented
        // TS/MPEG form cannot land: no index, Range ignored,
        // extractor discards from the start (buffer 0) or
        // READY at 0:03 for a 12:28 resume (LATM audio =
        // TS form, Ahmed 2026-12-17). Manual seek already
        // restarted on the original container; the initial
        // position bypassed that guard. Every entry now:
        // open, retry, player switch, both engines.
        if (!live && !quran && pendingSeekMs > 0
                && StartLogic.playerTestHoldFormatExt(pt())
                        .isEmpty()
                && StartLogic.seekNeedsOriginalContainer(
                        formLive(), quran, urls.get(idx),
                        StartLogic.AUTO_FORMAT,
                        fmtIdx, allowedFormats())) {
            fmtIdx = 0;
            refreshDetectedFromFmt();
        }
        readyOnce = false;
        renderedFrame = false;
        showStaleCover(); // zap/retry/switch: no old frame
        // Old-scene hash evidence is per attempt: samples
        // of the retained frame must not count toward
        // this attempt (fired-hash suppression per open
        // stands, static logo restarts at most once).
        mpHash = 0; mpHashSamples = 0;
        mpHashTotalSamples = 0;
        mpHashSinceMs = mpHashPosMs = 0;
        renderedAtMs = 0;
        lastFrameAtMs = 0; lastFrameStampSeen = 0;
        framePosAnchorMs = -1;
        greenChecks = 0;
        mpBuffering = false;
        // builtinSeekRetried NOT reset here: the restart it
        // triggered (incl. delayed ladder restart) must keep
        // the one-retry guard. Fresh item/manual reset it.
        seekDone(); // new attempt: seek state never carries over
        // (cue-index / dead-seek restarts re-arm it after)
        learnedDone = healthDone = false;
        advancingMs = 0;
        cleanAdvancingMs = 0; budgetResetDone = false;
        stallExtensions = 0; aheadGrowthMs = 0;
        prevTickAheadMs = -1;
        zapAt = System.nanoTime();
        attemptPeakAheadMs = 0; // new attempt, fresh evidence
        startAt = System.currentTimeMillis();
        lastPos = -1;
        lastAdvanceAt = startAt;
        videoDecoderSuspect = false;
        audioDecoderSuspect = false;
        audioTrackSuspect = false;
        // Decoder names: cleared only when the player instance
        // is rebuilt (below, after ensureExo). Clearing here
        // blanked V/A on every zap/retry where Exo reuses
        // the same decoder and never refires decoder-init.
        if (dropSeededForNextStart) {
            // Carried retry-pending restart: evidence and
            // attempt age survive the restart they caused.
            dropSeededForNextStart = false;
            lastSeekGraceAtMs = System.currentTimeMillis();
        } else {
            droppedFramesTotal = 0; lastDroppedNoteAt = 0;
            clearDropEvidence();
            dropAttemptStartedAtMs =
                    System.currentTimeMillis();
            lastSeekGraceAtMs = dropAttemptStartedAtMs;
        }
        videoW = videoH = 0; videoFps = 0;
        {
            videoDecoder = ""; audioDecoder = ""; audioMime = "";
            decoderItemKey = keys.get(idx);
            // AFR/cover NOT cleared at Built-in start: clearing
            // per zap/retry forced an HDMI resync blank even
            // when the next size re-requested the same mode.
            // onPrepared decides: real size re-matches/clears
            // cover, audio-only/no-size clears there.
            // Release Exo fully, not just stop(): a stopped
            // ExoPlayer releases its hardware decoder only
            // asynchronously, so Built-in opened its decoder
            // beside the dying one (Allwinner: few instances;
            // green/corrupt frames, black, init failure).
            // Switching back rebuilds a clean player.
            // Learned TS/MPEG form (Exo played it) is not a
            // platform format: Built-in VOD starts original.
            if (formLive() && !quran)
                fmtIdx = StartLogic.builtInLiveFmt(urls.get(idx),
                        StartLogic.AUTO_FORMAT,
                        fmtIdx, allowedFormats());
            // Held test MPEG/DASH/Smooth/TS must not start
            // Built-in VOD unremapped (unparseable / hang
            // label): original first, same as normal.
            if (!formLive() && !quran
                    && !StartLogic.builtInVodStartAllowed(
                            StartLogic.AUTO_FORMAT,
                            fmtIdx, allowedFormats(), fmtTried))
                fmtIdx = 0;
            refreshDetectedFromFmt();
            if (!quran && StartLogic.builtInDirectManifest(
                    urls.get(idx), currentUrl())
                    && !".mpd".equals(StartLogic
                            .addressExt(urls.get(idx)))) {
                // Direct SmoothStreaming: Built-in can
                // never parse it and no variant exists.
                // DASH (.mpd) falls through: the remux
                // proxy parses the MPD and muxes TS for
                // the same Built-in player.
                gaveUp = true;
                fatalExhausted = true; // identical build stops
                builtinHealthy = false;
                String fmtName = "SmoothStreaming";
                lastErrorHint = " " + fmtName
                        + " direct link cannot play on Built-in";
                logError("Playback error", fmtName
                        + " cannot play on Built-in player");
                msg.setText(fmtName + " direct link "
                        + "cannot play on Built-in.");
                showBar();
                return;
            }
            startBuiltIn();
        }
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

    private void applyTestFormatUa() {
        if (!ptTest()) return;
        uaIdx = StartLogic.playerTestInitialUa(pt(),
                uaIdx, defaultUaIdx);
        if (quran) return;
        String ext = StartLogic.playerTestFormatExt(pt());
        if (!ext.isEmpty()) {
            int k = StartLogic.fmtForExt(
                    StartLogic.AUTO_FORMAT, ext, formLive(),
                    allowedFormats());
            if (k >= 0) {
                fmtIdx = k;
                refreshDetectedFromFmt();
                detectedSource = "test";
            } else if (StartLogic
                    .playerTestIgnoreLearnedMaterial(pt())) {
                // Pick filtered out by this server:
                // daily start form, learned ignored.
                fmtIdx = 0;
                refreshDetectedFromFmt();
            }
        } else if (StartLogic
                .playerTestIgnoreLearnedMaterial(pt())) {
            fmtIdx = 0;
            refreshDetectedFromFmt();
        }
    }

    private void applyTestInitialMaterial() {
        if (!ptTest()) return;
        boolean plain = !quran && StartLogic
                .playerTestPlain(pt(), safePlayer);
        if (plain && !safePlayer) {
            silentFlipDone = true;
            runtimeFlipDone = true;
            tunnelingOff = true;
            passthroughOff = true;
        }
        safePlayer = plain;
        safePlayerDone = plain;
        videoSwFallback = !quran && StartLogic
                .playerTestVideoSw(pt(), videoSwFallback);
        swAudio = StartLogic.playerTestAudioFfmpeg(pt(),
                swAudio);
        if (StartLogic.playerTestInitialAudioFfmpeg(
                pt()) >= 0)
            manualHoldAudioFfmpeg = swAudio ? 1 : 0;
        if (StartLogic.playerTestInitialVideoSw(
                pt()) >= 0)
            manualHoldVideoSw =
                    videoSwFallback ? 1 : 0;
    }

    private void buildControls() {
        ui.removeCallbacks(controlsFallback);
        if (controlsBuilt || rootView == null
                || isFinishing() || isDestroyed()) return;
        try {
            buildControlsInner();
        } catch (Throwable e) {
            try {
                BugReport.error("Player failed to start",
                        e.getClass().getSimpleName() + ": "
                                + e.getMessage());
                Ui.toast(this, "Player failed to start: "
                        + e.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
            suppressHandBack = true;
            finish();
        }
    }

    private void buildControlsInner() {
        FrameLayout root = rootView;
        // Built-in silent audio (AC3/EAC3/DTS, no platform
        // decoder): line under the picture + one-tap Switch to
        // Exo. Picture keeps playing, nothing switches on
        // its own (Ahmed). Stays up when controls auto-hide;
        // Left/Right reaches Switch, OK presses it.
        audioLine = new LinearLayout(this);
        audioLine.setOrientation(LinearLayout.HORIZONTAL);
        audioLine.setGravity(Gravity.CENTER_VERTICAL);
        audioLine.setBackground(Ui.round(this, 0xCC000000, Ui.LINE, 10));
        audioLine.setPadding(Ui.dp(this, 14), Ui.dp(this, 4),
                Ui.dp(this, 6), Ui.dp(this, 4));
        audioLineText = Ui.text(this, "", 14, Ui.TXT, true);
        // Wrap, never ellipsise/clip: the dead switch line
        // must read in full on narrow/portrait screens,
        // with the Switch button always beside it.
        audioLineText.setSingleLine(false);
        audioLineText.setMaxLines(2);
        audioLineText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        audioLine.addView(audioLineText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        audioSwitchBtn = Ui.primaryButton(this, "Switch");
        audioSwitchBtn.setContentDescription(
                "Switch player material");
        audioSwitchBtn.setTextSize(13);
        audioSwitchBtn.setMinHeight(Ui.dp(this, 36));
        audioSwitchBtn.setMinimumHeight(Ui.dp(this, 36));
        // Target is set by whoever shows the line: silent
        // Built-in audio -> Exo; dead on a decoder/
        // container error -> the other player, one tap.
        audioSwitchBtn.setOnClickListener(v ->
                manualSwitchEngine(switchTarget,
                        switchFromDead,
                        switchTargetVideoSw,
                        switchTargetAudioFfmpeg));
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36));
        asLp.leftMargin = Ui.dp(this, 10);
        audioLine.addView(audioSwitchBtn, asLp);
        audioLine.setVisibility(View.GONE);
        FrameLayout.LayoutParams alLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        alLp.bottomMargin = Ui.dp(this, 96); // above transport bar
        // 24dp overscan-safe sides, same as the main screen:
        // 16dp put the line's first words under TV overscan.
        alLp.leftMargin = alLp.rightMargin = Ui.dp(this, 24);
        root.addView(audioLine, alLp);

        // Top bar (Ahmed's EgyMayor view): title + tech info line,
        // clock, Player and channel-list buttons. No version pill.
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        // Near-opaque + software layer: translucent hardware
        // layer over the video surface ghosted old title text
        // over new when title/info height changed (Ahmed).
        topBar.setBackgroundColor(0xE6000000);
        topBar.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        // Compact bar (Ahmed): less height/padding, same full
        // title + resolution/player + decoder details below.
        topBar.setPadding(Ui.dp(this, 4), Ui.dp(this, 2),
                Ui.dp(this, 6), Ui.dp(this, 2));
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        title = Ui.text(this, "", 14, Ui.TXT, true);
        // Title wraps too: never clipped/ellipsised (Ahmed).
        title.setSingleLine(false);
        title.setMaxLines(2);
        title.setEllipsize(null);
        title.setIncludeFontPadding(false);
        title.setLineSpacing(0, 0.9f);
        title.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), Ui.dp(this, 1));
        // Fewer lines (Ahmed): resolution + player + type share
        // one line; V and A decoders share one full line below,
        // wrapping if needed. No ellipsize, so decoder names
        // stay readable.
        infoTv = Ui.text(this, "", 10, 0xFFC8CCD4, false);
        infoTv.setSingleLine(false);
        // 2 logical lines, but the combined V/A line wraps in
        // portrait/narrow widths: cap 6 keeps full decoder
        // details visible; landscape normally uses 2.
        infoTv.setMaxLines(6);
        infoTv.setEllipsize(null);
        infoTv.setIncludeFontPadding(false);
        infoTv.setLineSpacing(0, 0.9f);
        infoTv.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        // Start/response time + clock IN the first line (Ahmed):
        // title row, both at its end, top-aligned with the
        // title's first line. They used to sit below / vertically
        // centred in the tall bar, floating mid-bar.
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.TOP);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        startTv = Ui.text(this, "", 12, 0xFFC8CCD4, true);
        startTv.setSingleLine(true);
        startTv.setIncludeFontPadding(false);
        startTv.setPadding(Ui.dp(this, 6), Ui.dp(this, 1), 0, 0);
        titleRow.addView(startTv);
        playedTv = Ui.text(this, "", 12, 0xFFC8CCD4, true);
        playedTv.setSingleLine(true);
        playedTv.setIncludeFontPadding(false);
        playedTv.setPadding(Ui.dp(this, 6), Ui.dp(this, 1), 0, 0);
        titleRow.addView(playedTv);
        clockTv = Ui.text(this, "", 13, Ui.TXT, true);
        clockTv.setSingleLine(true);
        clockTv.setIncludeFontPadding(false);
        clockTv.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 8), 0);
        titleRow.addView(clockTv);
        titleCol.addView(titleRow);
        titleCol.addView(infoTv);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // Favourite star (Ahmed): channels/movies/series in
        // the top bar, filled = favourite. Quran keeps its
        // own header/menu favourite, so no star there.
        favBtn = Ui.button(this, StartLogic.favouriteStar(false));
        favBtn.setOnClickListener(v -> toggleFavourite());
        compactTopButton(favBtn);
        favBtn.setTextSize(18);
        int favW = StartLogic.topBarFavWidthDp(topBarWidthDp());
        favBtn.setMinWidth(Ui.dp(this, favW));
        favBtn.setMinimumWidth(Ui.dp(this, favW));
        LinearLayout.LayoutParams favLp =
                new LinearLayout.LayoutParams(
                Ui.dp(this, favW), Ui.dp(this, 32));
        favLp.leftMargin = Ui.dp(this,
                StartLogic.topBarButtonGapDp(topBarWidthDp()));
        topBar.addView(favBtn, favLp);
        updateFavBtn();
        Button infoBtn = Ui.button(this, StartLogic.INFO_LABEL);
        infoBtn.setContentDescription("Stream info");
        infoBtn.setOnClickListener(v -> diagnostics());
        compactTopButton(infoBtn);
        LinearLayout.LayoutParams infoLp =
                new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        infoLp.leftMargin = Ui.dp(this,
                StartLogic.topBarButtonGapDp(topBarWidthDp()));
        topBar.addView(infoBtn, infoLp);
        // Buffer size in the top bar. No format button:
        // stream format is automatic (Ahmed 2026-12-18).
        bufferBtn = Ui.button(this, "Buffer");
        bufferBtn.setContentDescription("Buffer size");
        bufferBtn.setOnClickListener(v -> pickBuffer());
        compactTopButton(bufferBtn);
        LinearLayout.LayoutParams bufLp =
                new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 32));
        bufLp.leftMargin = Ui.dp(this,
                StartLogic.topBarButtonGapDp(topBarWidthDp()));
        topBar.addView(bufferBtn, bufLp);
        updateTopButtons();
        Button listBtn = Ui.button(this, listLabel());
        listBtn.setOnClickListener(v -> channelListDialog());
        compactTopButton(listBtn);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        listLp.leftMargin = Ui.dp(this,
                StartLogic.topBarButtonGapDp(topBarWidthDp()));
        topBar.addView(listBtn, listLp);
        engineBtn = Ui.button(this, StartLogic.PLAYER_LABEL);
        engineBtn.setOnClickListener(v -> pickEngine());
        compactTopButton(engineBtn);
        LinearLayout.LayoutParams engLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        engLp.leftMargin = Ui.dp(this,
                StartLogic.topBarButtonGapDp(topBarWidthDp()));
        topBar.addView(engineBtn, engLp);
        // Test/Auto buttons removed (Ahmed 2027-01-02:
        // no need). No other top-bar control removed;
        // menus unreachable, R8 strips them.
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Floating seek-accumulate label under the top bar.
        seekLabel = Ui.text(this, "", 13, Ui.TXT, true);
        seekLabel.setClickable(false); seekLabel.setFocusable(false);
        seekLabel.setBackground(Ui.round(this, 0x59000000, 0, 8));
        seekLabel.setPadding(Ui.dp(this, 12), Ui.dp(this, 3),
                Ui.dp(this, 12), Ui.dp(this, 3));
        FrameLayout.LayoutParams slLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        // Below the top bar (title + 3 detail lines).
        slLp.topMargin = Ui.dp(this, 92);
        seekLabel.setVisibility(View.GONE);
        root.addView(seekLabel, slLp);

        // Edge gradient fades (no panels) behind the slim sliders.
        brightFade = new View(this);
        brightFade.setBackground(edgeFade(false));
        root.addView(brightFade, new FrameLayout.LayoutParams(
                Ui.dp(this, 56), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.LEFT));
        volFade = new View(this);
        volFade.setBackground(edgeFade(true));
        root.addView(volFade, new FrameLayout.LayoutParams(
                Ui.dp(this, 56), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.RIGHT));

        // Brightness: slim vertical slider flush left, sun icon, %.
        brightWrap = edgeWrap();
        TextView sun = Ui.text(this, "☀", 18, Ui.TXT, false);
        sun.setGravity(Gravity.CENTER);
        sun.setShadowLayer(3, 0, 0, 0xFF000000);
        brightWrap.addView(sun, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 30)));
        brightnessBar = new EdgeSlider(this);
        brightnessBar.setContentDescription("Brightness");
        brightnessBar.listener = pct -> applyBrightnessPct(pct, true);
        brightWrap.addView(brightnessBar, new LinearLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 190)));
        brightnessPct = Ui.text(this, "", 10, 0xCCFFFFFF, false);
        brightnessPct.setGravity(Gravity.CENTER);
        brightnessPct.setShadowLayer(3, 0, 0, 0xFF000000);
        brightWrap.addView(brightnessPct, new LinearLayout.LayoutParams(
                Ui.dp(this, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(brightWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.LEFT | Gravity.CENTER_VERTICAL));

        // Volume: slim vertical slider flush right, speaker (mute
        // tap), small %.
        volWrap = edgeWrap();
        speakerBtn = Ui.text(this, "🔊", 18, Ui.TXT, false);
        speakerBtn.setGravity(Gravity.CENTER);
        speakerBtn.setShadowLayer(3, 0, 0, 0xFF000000);
        speakerBtn.setContentDescription("Mute");
        speakerBtn.setClickable(true);
        speakerBtn.setFocusable(true);
        speakerBtn.setOnClickListener(v -> muteToggle());
        volWrap.addView(speakerBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        volumeBar = new EdgeSlider(this);
        volumeBar.setContentDescription("Volume");
        volumeBar.listener = pct -> applyVolumePct(pct);
        volWrap.addView(volumeBar, new LinearLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 190)));
        volumePct = Ui.text(this, "", 10, 0xCCFFFFFF, false);
        volumePct.setGravity(Gravity.CENTER);
        volumePct.setShadowLayer(3, 0, 0, 0xFF000000);
        volWrap.addView(volumePct, new LinearLayout.LayoutParams(
                Ui.dp(this, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(volWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.RIGHT | Gravity.CENTER_VERTICAL));

        // Final pill layout (Ahmed): -10s LEFT close next to the
        // brightness bar; Previous / Next / +10s RIGHT close
        // next to the volume bar. 48dp bar wrap + 6dp gap each.
        // Seek pills hidden in Live/radio via updateSeekRow.
        Button skL = Ui.button(this, "-10s"); skL.setTextSize(13);
        skL.setContentDescription("Seek back 10 seconds");
        skL.setOnClickListener(v -> { skipSeek(-10000); showBar(); });
        skL.setOnLongClickListener(v -> {
            skipSeek(-30000); showBar(); return true; });
        FrameLayout.LayoutParams skLLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 34),
                Gravity.LEFT | Gravity.CENTER_VERTICAL);
        skLLp.leftMargin = Ui.dp(this, 54);
        root.addView(skL, skLLp);
        edgeL = skL;

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setGravity(Gravity.END);
        // Side Previous/Next: only arrows, up/down, no text and
        // no box background (Ahmed); full 52x40dp click/focus
        // area kept, shadow keeps arrow readable on bright video.
        // Bottom transport bar keeps Previous/Next text.
        Button prevPill = Ui.button(this, StartLogic.SIDE_PREV_LABEL);
        prevPill.setBackground(Ui.arrowBg(this));
        prevPill.setShadowLayer(4, 0, 0, 0xFF000000);
        prevPill.setTextSize(18);
        prevPill.setPadding(0, 0, 0, 0);
        prevPill.setMinHeight(0); prevPill.setMinimumHeight(0);
        prevPill.setContentDescription(live ? "Previous channel"
                : quran ? "Previous surah" : "Previous");
        prevPill.setOnClickListener(v -> { zap(-1); showBar(); });
        rightCol.addView(prevPill, new LinearLayout.LayoutParams(
                Ui.dp(this, StartLogic.SIDE_ARROW_W_DP),
                Ui.dp(this, StartLogic.SIDE_ARROW_H_DP)));
        Button nextPill = Ui.button(this, StartLogic.SIDE_NEXT_LABEL);
        nextPill.setBackground(Ui.arrowBg(this));
        nextPill.setShadowLayer(4, 0, 0, 0xFF000000);
        nextPill.setTextSize(18);
        nextPill.setPadding(0, 0, 0, 0);
        nextPill.setMinHeight(0); nextPill.setMinimumHeight(0);
        nextPill.setContentDescription(live ? "Next channel"
                : quran ? "Next surah" : "Next");
        nextPill.setOnClickListener(v -> { zap(1); showBar(); });
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(
                Ui.dp(this, StartLogic.SIDE_ARROW_W_DP),
                Ui.dp(this, StartLogic.SIDE_ARROW_H_DP));
        nextLp.topMargin = Ui.dp(this, 6);
        rightCol.addView(nextPill, nextLp);
        Button skR = Ui.button(this, "+10s"); skR.setTextSize(13);
        skR.setContentDescription("Seek forward 10 seconds");
        skR.setOnClickListener(v -> { skipSeek(10000); showBar(); });
        skR.setOnLongClickListener(v -> {
            skipSeek(30000); showBar(); return true; });
        LinearLayout.LayoutParams skRLp2 = new LinearLayout.LayoutParams(
                Ui.dp(this, 108), Ui.dp(this, 34));
        skRLp2.topMargin = Ui.dp(this, 6);
        rightCol.addView(skR, skRLp2);
        // Movies/Series: no Previous/Next pills (Ahmed); Live
        // channels + Quran keep them, seek pills stay everywhere.
        if (!live) {
            prevPill.setVisibility(View.GONE);
            nextPill.setVisibility(View.GONE);
            prevPill.setFocusable(false);
            nextPill.setFocusable(false);
        }
        chevCol = rightCol;
        edgeR = skR;
        FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        rightLp.rightMargin = Ui.dp(this, 54);
        root.addView(rightCol, rightLp);

        prevPill.setId(View.generateViewId());
        nextPill.setId(View.generateViewId());
        skL.setId(View.generateViewId());
        skR.setId(View.generateViewId());
        prevPill.setNextFocusDownId(nextPill.getId());
        nextPill.setNextFocusUpId(prevPill.getId());
        nextPill.setNextFocusDownId(skR.getId());
        skR.setNextFocusUpId(nextPill.getId());
        skL.setNextFocusRightId(prevPill.getId());
        prevPill.setNextFocusLeftId(skL.getId());

        // Centre play/pause glyph, no circle. Keep the 64dp hit area for
        // mouse/touch/remote, but draw the glyph smaller (Ahmed).
        bigGlyph = Ui.text(this, "❚❚", 24, Ui.TXT, true);
        bigGlyph.setGravity(Gravity.CENTER);
        bigGlyph.setShadowLayer(4, 0, 0, 0xFF000000);
        bigGlyph.setContentDescription("Play / Pause");
        bigGlyph.setClickable(true);
        bigGlyph.setFocusable(true);
        bigGlyph.setOnClickListener(v -> toggle());
        root.addView(bigGlyph, new FrameLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 64), Gravity.CENTER));

        // Bottom: seek line (VOD/Quran) + compact transport row.
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(Ui.scrim(false));
        seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        timeCur = Ui.text(this, "0:00", 13, Ui.TXT, false);
        timeDur = Ui.text(this, "0:00", 13, Ui.DIM, false);
        seekBar = new SeekBar(this);
        Ui.tintBar(seekBar);
        seekBar.setMax(1000);
        seekBar.setContentDescription("Playback position");
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int pr, boolean fromUser) {
                if (fromUser) {
                    long d = durMs();
                    if (d > 0) timeCur.setText(fmtTime(d * pr / 1000));
                    showBar();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                scrubbing = false;
                long d = durMs();
                if (d > 0) seekToMs(d * sb.getProgress() / 1000);
                else if (msg != null)
                    msg.setText("Duration not known yet — seek in a moment");
                showBar();
            }
        });
        seekRow.addView(timeCur);
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seekRow.addView(timeDur);
        seekRow.setPadding(Ui.dp(this, 24), Ui.dp(this, 22),
                Ui.dp(this, 24), 0);
        bar.addView(seekRow);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        addBtn(btnRow, "Previous", v -> zap(-1));
        Button back60 = addBtn(btnRow, "-60s", v -> skipSeek(-60000));
        back60.setOnLongClickListener(v -> {
            skipSeek(-300000); showBar(); return true; });
        playBtn = addBtn(btnRow, "Pause", v -> toggle());
        Button fwd60 = addBtn(btnRow, "+60s", v -> skipSeek(60000));
        fwd60.setOnLongClickListener(v -> {
            skipSeek(300000); showBar(); return true; });
        addBtn(btnRow, "Next", v -> zap(1));
        speedBtn = addBtn(btnRow, speedLabel(), v -> speedDialog());
        aspectBtn = addBtn(btnRow, AspectLogic.label(fill), v -> toggleAspect());
        addBtn(btnRow, "Audio", v -> pickTrack(1, "Audio track"));
        addBtn(btnRow, "Subtitles", v -> pickTrack(3, "Subtitles"));
        addBtn(btnRow, "MENU", v -> actionMenu());
        if (live) { // Live: no seek, no Speed (Ahmed)
            back60.setVisibility(View.GONE);
            fwd60.setVisibility(View.GONE);
            speedBtn.setVisibility(View.GONE);
        }
        // Cyclic D-pad focus among visible transport buttons.
        java.util.List<View> vis = new ArrayList<>();
        for (int i = 0; i < btnRow.getChildCount(); i++) {
            View b = btnRow.getChildAt(i);
            if (b.getVisibility() == View.VISIBLE) {
                b.setId(View.generateViewId());
                vis.add(b);
            }
        }
        for (int i = 0; i < vis.size(); i++) {
            vis.get(i).setNextFocusRightId(
                    vis.get(StartLogic.cycleIndex(i, 1, vis.size())).getId());
            vis.get(i).setNextFocusLeftId(
                    vis.get(StartLogic.cycleIndex(i, -1, vis.size())).getId());
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(btnRow);
        btnRow.setPadding(Ui.dp(this, 20), Ui.dp(this, 8),
                Ui.dp(this, 20), Ui.dp(this, 18));
        bar.addView(scroll);
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        refreshVolumeBrightness();
        updateSeekRow();
        for (View c : new View[]{topBar, bar, volWrap, brightWrap,
                chevCol, audioLine}) if (c != null) {
            c.setClickable(true);
            c.setOnClickListener(v -> showBar());
        }
        controlsBuilt = true;
        if (infoOverlay != null) infoOverlay.bringToFront();
        // Replay state set while controls did not exist:
        // title (start/adopt), one-tap switch line (dead /
        // silent / needs-Exo fired synchronously in
        // start), then the show/hide state last requested
        // (onCreate showBar, or a hide that beat us here).
        if (pendingTitle.length() > 0) setPlayerTitle(pendingTitle);
        if (pendingSwitchLine != null) {
            String line = pendingSwitchLine;
            pendingSwitchLine = null;
            if (pendingSwitchFromDead || !gaveUp) {
                showSwitchLine(line, pendingSwitchTarget,
                        pendingSwitchFromDead);
                switchTargetAudioFfmpeg =
                        pendingSwitchAudioFfmpeg;
            }
        }
        if (controlsWanted) showBar(); else hideControls();
        if (pendingFocusPlay && controlsWanted
                && playBtn != null) playBtn.requestFocus();
        pendingFocusPlay = false;
    }

    private void captureDropClocksForPause() {
        long now = System.currentTimeMillis();
        pausedDropWindow = dropWindow.snapshot(now);
        pausedDropBurstAgeMs = lastDropBurstAtMs > 0
                ? StartLogic.clockAgeMs(now,
                        lastDropBurstAtMs) : -1;
    }

    private void clearDropEvidence() {
        dropEvidenceTotal = 0;
        dropWindow.clear();
        lastDropBurstAtMs = 0;
        dropLadderDone = false;
        dropLadderPending = false;
        swDropSuspect = false;
    }

    private boolean effectiveNoRange() {
        return Learn.noRange(store, host) && !cuesForced;
    }

    private void graceFrozenFrame() {
        lastFrameAtMs = System.currentTimeMillis();
        lastSeekGraceAtMs = lastFrameAtMs;
        lastFrameStampSeen = 0;
        framePosAnchorMs = -1;
    }

    private long msSinceSignificantDrop(long now) {
        return lastDropBurstAtMs > 0
                ? now - lastDropBurstAtMs
                : Long.MAX_VALUE / 2;
    }

    private String[] pt() {
        if (testCfg == null && store != null)
            testCfg = Learn.playerTestCfg(store);
        return testCfg;
    }

    private boolean ptTest() {
        return StartLogic.playerTestIsTest(pt());
    }

    private void refirePendingDropLadder() {
        if (!dropLadderPending || gaveUp || userPaused
                || reconnectPending || !resumed) return;
        dropLadderPending = false;
        String why = "decoder cannot keep up (dropped "
                + dropEvidenceTotal
                + " frames; renderer hang)";
        lastErrorHint = " " + why;
        msg.setText(retryStatusText());
        ladder(why, KIND_RUNTIME);
    }

    private void refreshDetectedFromFmt() {
        if (keys == null || idx < 0 || idx >= keys.size()) return;
        String lf = StartLogic.AUTO_FORMAT;
        detectedExt = StartLogic.actualFormExt(urls.get(idx),
                lf, fmtIdx, formLive(), allowedFormats());
        detectedSource = StartLogic.directUnrewritten(
                urls.get(idx), lf, fmtIdx, formLive(),
                allowedFormats()) ? "address"
                : "bytes".equals(detectedSource) ? "address"
                : detectedSource;
    }

    private void refreshTestCfg() {
        // Auto test drives testCfg per option; the
        // stored pick is restored when it ends/stops.
        if (!autoTestActive && store != null
                && !StartLogic.altEngine(engine))
            testCfg = Learn.playerTestCfg(store);
        updateTestBadge();
    }

    private void resetFormAndUa() {
        uaRotations = 0;
        builtinComboStartFmt = builtinComboAltFmt = -1;
        manifestMalformed = false;
        containerBad = false;
        unsupportedFlipDone = false;
        lagFlipDone = false;
        safeSameAudioDone = false;
        formBadCarried = false;
        lastHttpCode = 0;
        for (int k = 0; k < fmtTried.length; k++)
            fmtTried[k] = false;
        String lf = StartLogic.AUTO_FORMAT;
        String allowed = allowedFormats();
        String[] srcOut = new String[1];
        fmtIdx = Learn.initialFmtAndSource(store, keys.get(idx),
                acctIdOf(), urls.get(idx), lf, formLive(),
                allowed, srcOut);
        detectedExt = StartLogic.actualFormExt(urls.get(idx),
                lf, fmtIdx, formLive(), allowed);
        detectedSource = StartLogic.directUnrewritten(
                urls.get(idx), lf, fmtIdx, formLive(), allowed)
                ? "address" : srcOut[0];
        if (!live && !quran && !formLive()) fmtIdx = 0;
        refreshDetectedFromFmt();
        int learnedUa = Learn.learnedUa(store, keys.get(idx), host);
        uaIdx = learnedUa >= 0 && learnedUa < UAS.length
                ? learnedUa : defaultUaIdx;
        applyTestFormatUa(); // test form/UA wins (Current: no-op)
    }

    private void resetOpenState(int i) {
        refreshTestCfg();
        // Zap to a different item: normal cushion-deep
        // smooth start. Same-item reopen (Auto/Test
        // switch armed it) keeps the live-edge start.
        if (i != idx) {
            switchLiveEdge = false;
            switchSurfacePending = false;
        }
        idx = i;
        updateFavBtn(); // zap/next/auto-next: star follows item
        attemptsThisItem = 0;
        playedMs = 0; // played time is per open/zap
        everRenderedThisOpen = false;
        greenChecks = 0;
        if (zapAnchorArmed) {
            zapAnchorArmed = false;
            zapPrepareAtNano = 0;
            zapWaitingMs = zapConnectMs = -1;
            readyMs = firstFrameMs = -1;
            firstFrameUnproven = false;
            zapTotalUnknown = false;
        } else resetZap();
        host = Learn.hostOf(urls.get(idx));
        // Multi-account list: zap crosses accounts, so the
        // cushion-learning key comes from THIS item's key,
        // not the opening intent's account.
        String acct = acctIdOf();
        if (acct.length() == 0)
            acct = getIntent().getStringExtra("acctId");
        acctKey = acct != null && acct.length() > 0 ? acct
                : host.length() > 0 ? host : "default";
        silentFlipDone = noRangeDone = false;
        cuesForced = false;
        // Per file only: a file whose hardware video decoder
        // proved bad starts software; every other file hardware.
        videoSwFallback = !quran && StartLogic.videoSwFor(
                store.playerSetting("Built-in", "video_decoder", "Auto"),
                Learn.learnedVideoSw(store, keys.get(idx)));
        videoDecoderSuspect = false;
        audioDecoderSuspect = false;
        audioTrackSuspect = false;
        switchCarryKey = ""; switchCarryHwBad = false;
        switchCarryDropEvidence = switchCarryDropTotal = 0;
        runtimeFlipDone = safePlayerDone = altUrlDone = false;
        altDecoderFlipDone = false;
        manualHoldVideoSw = -1;
        manualHoldAudioFfmpeg = -1;
        runtimeSpeedReset = false;
        tunnelingOff = false;
        passthroughOff = false;
        directBad = false;
        forceStereo = false;
        stereoDone = false;
        manifestMalformed = false;
        containerBad = false;
        frozenFormDone = false;
        builtinFrozenStepDone = 0;
        builtinTransformFlipDone = false;
        builtinTransformSilentFlipDone = false;
        vodRemuxArmed = false;
        vodRemuxDone = false;
        remuxActive = false;
        mpHash = mpHashFired = mpHashSinceMs = mpHashPosMs = 0;
        mpHashSampleAtMs = 0; mpHashSamples = 0;
        mpHashSampling = false;
        pinnedFmt = -1;
        droppedFramesTotal = 0; lastDroppedNoteAt = 0;
        clearDropEvidence();
        dropAttemptStartedAtMs = System.currentTimeMillis();
        lastSeekGraceAtMs = dropAttemptStartedAtMs;
        bundledAudioFlip = false;
        audioFlipBackDone = false;
        mpegFlipDone = false;
        // Previous item's mime must not decide this
        // item's safe extension / MPEG flip (zap built
        // the safe player before startEngine cleared
        // it). Retries never call resetOpenState, so
        // the incident mime survives the ladder;
        // adoptCarried re-seeds the carried mime.
        audioMime = "";
        dropSeededForNextStart = false;
        lastFrameAtMs = 0; lastFrameStampSeen = 0;
        framePosAnchorMs = -1;
        // Plain/safe player is ONLY runtime-recovery step 2, never
        // the default: as default it meant DefaultLoadControl
        // buffering, no FFmpeg (Exo silent on AC3/EAC3/DTS,
        // one-tap Switch included), no PCM probe, hidden load
        // retries. Fresh items start on the full player.
        // Learned hang material starts first (proven
        // safe player), not plain-by-default.
        safePlayer = !quran
                && Learn.learnedSafe(store, keys.get(idx));
        safePlayerDone = safePlayer;
        if (safePlayer) {
            silentFlipDone = true;
            runtimeFlipDone = true;
            tunnelingOff = true;
            passthroughOff = true;
        }
        builtinSeekRetried = false;
        builtinHealthy = false;
        gaveUp = userPaused = false;
        fatalExhausted = false; failureLogged = false;
        reconnectDeadlineMs = 0;
        lastLadderAt = 0; lastLadderGen = -1; // zap: no throttle carry
        lastHttpCode = 0; lastErrorHint = "";
        uaRotations = reconnects = stallCount = 0;
        workedThisOpen = Learn.workedBefore(store, keys.get(idx));
        builtinComboStartFmt = builtinComboAltFmt = -1;
        for (int k = 0; k < fmtTried.length; k++) fmtTried[k] = false;
        String lf = StartLogic.AUTO_FORMAT;
        String allowed = allowedFormats();
        String[] srcOut = new String[1];
        fmtIdx = Learn.initialFmtAndSource(store, keys.get(idx),
                acctIdOf(), urls.get(idx), lf, formLive(),
                allowed, srcOut);
        detectedExt = StartLogic.actualFormExt(urls.get(idx),
                lf, fmtIdx, formLive(), allowed);
        detectedSource = StartLogic.directUnrewritten(
                urls.get(idx), lf, fmtIdx, formLive(), allowed)
                ? "address" : srcOut[0];
        // VOD starts on the ORIGINAL container every fresh/
        // manual open, learned invented form or not (learned
        // HLS resume bypassed the TS/MPEG-only guard). The
        // picked form is still the first rescue retry.
        if (!live && !quran && !formLive()) fmtIdx = 0;
        refreshDetectedFromFmt();
        int learnedUa = Learn.learnedUa(store, keys.get(idx), host);
        uaIdx = learnedUa >= 0 && learnedUa < UAS.length ? learnedUa : defaultUaIdx;
        cushionMs = Learn.learnedCushionMs(store, keys.get(idx), acctKey);
        // Quality tier seed from the name (SD/HD/FHD/4K) so the
        // first open already buffers the right cushion ahead;
        // real height/bitrate refines it in applyQualityCushion.
        cushionTierMs = quran ? 0
                : StartLogic.cushionForName(names.get(idx));
        // liveFamily: catch-up (live=false, kind 0, timeshift
        // URL) is a live channel archive, so a radio catch-up
        // keeps the radio exemption and an HD catch-up keeps
        // the suspect; !live alone laddered radio catch-up.
        audioOnlySuspect = StartLogic.builtInAudioOnlyNoPicture(
                true, quran, formLive(), contentKind,
                names.get(idx),
                suspectCats != null && idx < suspectCats.size()
                        ? suspectCats.get(idx) : "",
                StartLogic.addressExt(urls.get(idx)));
        genuineAudioOnly = StartLogic.genuineAudioOnly(
                quran, contentKind, names.get(idx),
                suspectCats != null && idx < suspectCats.size()
                        ? suspectCats.get(idx) : "",
                StartLogic.addressExt(urls.get(idx)));
        cushionGrown = false;
        pausedAtMs = 0;
        endedIdx = -1;
        if (cushionTierMs > 0 && Learn.manualBufferMs(store) == 0)
            cushionMs = StartLogic.applyQualityCushion(cushionMs,
                    cushionTierMs, false);
        cleanSinceMs = System.currentTimeMillis();
        lastAdaptAt = 0; rebufferSinceMs = 0; inRebuffer = false;
        rebufferCount = 0; traceRebufferCount = 0;
        rebufferTotalMs = 0; peakBufferedAheadMs = 0;
        rebufferSwitchShown = false;
        traceEvents.clear();
        traceOpenAtMs = System.currentTimeMillis();
        traceLastRebufferAtMs = -1;
        traceLongestRebufferMs = 0; traceMinAheadMs = -1;
        traceLowAheadMs = traceNetBelowMs = 0;
        traceHeldFullMs = traceMaxBehindMs = 0;
        traceMinNetBps = traceMaxStreamBps = 0;
        traceLastSampleAtMs = 0; traceLastStreamBps = 0;
        traceLastBitrateNoteAtMs = traceLastNetNoteAtMs = 0;
        traceLastCushionMs = cushionMs; builtinBufferPct = -1;
        traceLowBuffer = false;
        liveAnchorAtMs = liveAnchorPosMs = 0;
        liveDriftMs = 0;
        lastLiveEdgeAtMs = 0; // cooldown is per item, not zap
        // Platform audio first, FFmpeg fallback for AC3/DTS the
        // platform cannot decode; FFmpeg-first only if picked.
        swAudio = StartLogic.initialSwAudio(engine,
                Learn.learnedFfmpeg(store, keys.get(idx)));
        // Apply exact variant seeds fresh start (section
        // beats all, Quran unchanged): holds + material.
        if (!quran) {
            String applied = store.setting(StartLogic
                    .sectionEngineKey(contentKind), "");
            if (StartLogic.storedApplyEngine(applied)
                    .isEmpty())
                applied = store.setting("engine_all", "");
            if (engine.equals(StartLogic
                    .storedApplyEngine(applied))) {
                int[] var = StartLogic.clampApplyVariant(
                        engine, quran, StartLogic
                                .parseApplyVariant(applied));
                if (var[0] >= 0) {
                    manualHoldVideoSw = var[0];
                    videoSwFallback = var[0] == 1;
                }
                if (var[1] >= 0) {
                    manualHoldAudioFfmpeg = var[1];
                    swAudio = var[1] == 1
                            || StartLogic.ijkEngine(engine);
                }
            }
        }
        fill = AspectLogic.isFill(
                Learn.learnedAspect(store, keys.get(idx)),
                store.playerSetting("Built-in", "aspect", AspectLogic.DEFAULT));
        int aspectState = StartLogic
                .playerTestAspectFillState(pt());
        if (aspectState >= 0) fill = aspectState == 1;
        if (aspectBtn != null) aspectBtn.setText(AspectLogic.label(fill));
        String tracks = Learn.learnedTracks(store, keys.get(idx));
        String[] parts = tracks.split("\\|", -1);
        curAudioLang = parts.length > 0 && parts[0].length() > 0
                ? parts[0] : store.setting("audio_lang", "ar");
        curTextLang = parts.length > 1 && parts[1].length() > 0
                ? parts[1] : store.setting("text_lang", "ar");
        // Auto resume: stored point is the initial position
        // (Exo setMediaItem / Built-in onPrepared seek),
        // every entry: open, zap, auto-next, Episodes dialog,
        // Channels dialog. Catch-up (noResume) starts at its
        // own time, never the stored point.
        pendingSeekMs = switchPosMs > 0
                ? switchPosMs
                : getIntent().getBooleanExtra("noResume", false)
                ? 0 : StartLogic.autoResumeMs(live,
                        store.resume(keys.get(idx)),
                        store.duration(keys.get(idx)));
        switchPosMs = 0;
        resumeGuardMs = pendingSeekMs;
        if (ptTest()) {
            // Test initial material wins over learned/
            // setting values computed above. Old defaults
            // also drop the learned cushion/worked proof:
            // clean v110/v120 start (manual buffer exact,
            // quality tier seed still applies).
            applyTestInitialMaterial();
            applyTestFormatUa();
            if (StartLogic.playerTestIgnoreLearnedMaterial(
                    pt())) {
                workedThisOpen = false;
                int dailyCushion = StartLogic
                        .playerTestInitialCushionMs(pt(),
                                Learn.manualBufferMs(store),
                                cushionTierMs);
                if (dailyCushion > 0)
                    cushionMs = dailyCushion;
                traceLastCushionMs = cushionMs;
            }
        }
        updateInfoLine(); // clear last item's start time at once
    }

    private void resetRecovery() {
        fatalExhausted = false; // manual restart/switch/zap
        runtimeFlipDone = safePlayerDone = altUrlDone = false;
        altDecoderFlipDone = false;
        runtimeSpeedReset = false;
        tunnelingOff = false;
        passthroughOff = false;
        forceStereo = false;
        stereoDone = false;
        manifestMalformed = false;
        containerBad = false;
        frozenFormDone = false;
        builtinFrozenStepDone = 0;
        builtinTransformFlipDone = false;
        builtinTransformSilentFlipDone = false;
        vodRemuxArmed = false;
        vodRemuxDone = false;
        remuxActive = false;
        pinnedFmt = -1; // manual restart: new incident
        builtinSeekRetried = false;
        safePlayer = !quran
                && Learn.learnedSafe(store, keys.get(idx));
        safePlayerDone = safePlayer;
        silentFlipDone = safePlayer;
        runtimeFlipDone = safePlayer;
        tunnelingOff = safePlayer;
        passthroughOff = safePlayer;
        bundledAudioFlip = false;
        audioFlipBackDone = false;
        mpegFlipDone = false;
        swAudio = StartLogic.initialSwAudio(engine,
                keys != null && idx >= 0
                        && idx < keys.size()
                        && Learn.learnedFfmpeg(store,
                                keys.get(idx)));
        // Manual restart re-enters the test material, not
        // wherever the ladder ended (Current: no-op).
        applyTestInitialMaterial();
    }

    private void resetZap() {
        zapOpenAtNano = System.nanoTime();
        zapPrepareAtNano = 0;
        zapWaitingMs = zapConnectMs = -1;
        readyMs = firstFrameMs = -1;
        firstFrameUnproven = false;
        zapTotalUnknown = false;
    }

    private void seedCarriedZap(long[] zap, boolean rendered,
            boolean ready) {
        if (zap != null && zap.length >= 5 && zap[4] > 0) {
            zapWaitingMs = zap[0];
            zapConnectMs = zap[1];
            readyMs = zap[2];
            firstFrameMs = zap[3];
            firstFrameUnproven = false;
            zapOpenAtNano = zap[4];
            zapTotalUnknown = false;
        } else if (rendered || ready) {
            // Already playing but no timing carried: total
            // is unknown, never the adopt-to-now sliver.
            zapTotalUnknown = true;
        }
    }

    private void seedDropState(long evidence, long infoTotal,
            long burstAgeMs, boolean ladderDone,
            boolean pending, boolean swSuspect,
            long attemptAgeMs, long[] window,
            boolean bundledFlip, boolean flipBackDone) {
        long now = System.currentTimeMillis();
        dropEvidenceTotal = Math.max(0, evidence);
        droppedFramesTotal = Math.max(0, infoTotal);
        lastDropBurstAtMs = burstAgeMs < 0 ? 0
                : StartLogic.reseededClockMs(now, burstAgeMs);
        dropLadderDone = ladderDone;
        dropLadderPending = pending;
        swDropSuspect = swSuspect;
        dropAttemptStartedAtMs =
                StartLogic.reseededClockMs(now, attemptAgeMs);
        dropWindow.restore(now, window);
        bundledAudioFlip = bundledFlip;
        audioFlipBackDone = flipBackDone;
        lastSeekGraceAtMs = now; // new surface: grace
        dropSeededForNextStart = true;
    }

    private void shiftDropClocksForPause() {
        long now = System.currentTimeMillis();
        if (pausedDropWindow != null) {
            dropWindow.restore(now, pausedDropWindow);
            pausedDropWindow = null;
        }
        if (pausedDropBurstAgeMs >= 0) {
            lastDropBurstAtMs = StartLogic
                    .reseededClockMs(now,
                            pausedDropBurstAgeMs);
            pausedDropBurstAgeMs = -1;
        }
        lastSeekGraceAtMs = now; // resume catch-up grace
    }

    private void stampZapPrepare() {
        // Catalogue downloads pause while this attempt starts
        // (both engines: every prepare stamps here).
        Learn.markStreamPreparing();
        zapPrepareAtNano = System.nanoTime();
        if (zapWaitingMs < 0 && zapOpenAtNano > 0)
            zapWaitingMs = (zapPrepareAtNano - zapOpenAtNano)
                    / 1_000_000;
        zapConnectMs = -1;
    }

    private void updateTestBadge() {
        if (testBadge == null) return;
        boolean test = ptTest() || autoTestActive;
        testBadge.setVisibility(test ? View.VISIBLE
                : View.GONE);
        if (autoTestActive && autoOptions != null
                && autoIndex < autoOptions.size())
            testBadge.setText("AUTO TEST "
                    + (autoIndex + 1) + "/"
                    + autoOptions.size() + ": "
                    + autoOptions.get(autoIndex)[1]);
        else if (test) testBadge.setText("TEST: "
                + StartLogic.playerTestLabel(pt()));
    }

    private long zapElapsedMs() {
        return zapTotalUnknown || zapOpenAtNano <= 0 ? -1
                : (System.nanoTime() - zapOpenAtNano)
                        / 1_000_000;
    }

    private String zapLabelNow() {
        return StartLogic.zapLabel(zapWaitingMs, zapConnectMs,
                readyMs, firstFrameMs, zapElapsedMs(), quran);
    }

    /** Push the current cushion into the mutable load control (in
     *  place, no rebuild) and optionally remember it for this
     *  channel/account. */
    private void applyCushion(boolean remember) {
        int manual = Learn.manualBufferMs(store);
        if (manual > 0) {
            // Manual size is exact: auto grow/shrink/tier must
            // not move it, and it must not pollute the learned
            // Auto cushion for when he returns to Auto.
            cushionMs = manual;
            remember = false;
        } else if (safePlayer) {
            // No cushion cap in Built-in-only: the 12s
            // drop-safe cap was an Exo load-control rule
            // and pinned the proxy cushion at 12s,
            // re-capping every rebuffer/stall grow
            // (learned 29.6s -> 12s in Ahmed's photo).
            // Safe-step cushion still not learned.
            remember = false;
        }
        // Running proxy follows cushion changes live
        // (grow on rebuffer/stall, manual Buffer pick)
        // instead of keeping its start-time cushion
        // until a bank-discarding restart.
        if (builtinProxyActive) {
            BuiltinProxy.Session proxy =
                    BuiltinProxy.current();
            if (proxy != null) proxy.setCushion(cushionMs);
        }
        if (traceOpenAtMs > 0
                && cushionMs != traceLastCushionMs) {
            trace("cushion "
                    + StartLogic.formatSeconds(
                            traceLastCushionMs)
                    + " -> " + StartLogic.formatSeconds(
                            cushionMs)
                    + (manual > 0 ? " (manual)" : " (auto)"));
            traceLastCushionMs = cushionMs;
        }
        if (remember && keys != null && idx >= 0 && idx < keys.size())
            Learn.rememberCushionMs(store, keys.get(idx), acctKey, cushionMs);
        updateTopButtons();
        maybeRebakeLiveOffset();
    }

    /** Cushion growth vs the HLS offset baked into the
     *  item (StartLogic.liveOffsetRebakeAction): playing
     *  healthy defers (bank fills through load control,
     *  no source restart/repeat), a counted rebuffer
     *  rebakes now preserving position and play state.
     *  Same player/factory, so UA/sniff/segment-retry
     *  and the one connection carry over. */
    private void maybeRebakeLiveOffset() {
        // Live offset is baked at AltPlayer start;
        // cushion growth banks through the load
        // control in place, no source restart/repeat.
        offsetRebakePending = false;
    }

    /** Quality tier from real height/bitrate once known (name
     *  was only the seed): retune the cushion in place, same
     *  player/connection. Built-in has no buffer control at all
     *  (platform decides), so this only records the tier there;
     *  its real levers are stall reconnect + live-edge restart. */
    private void applyQualityCushion() {
        if (quran || keys == null || idx < 0 || idx >= keys.size())
            return;
        long bps = Learn.ENGINE_EXO.equals(engine)
                ? streamBitrateBps() : 0;
        int tier = StartLogic.qualityCushionMs(videoH, bps,
                names.get(idx));
        if (tier <= 0) return;
        cushionTierMs = tier;
        if (Learn.manualBufferMs(store) == 0
                && StartLogic.playerTestCushionAdaptAllowed(
                        pt())) {
            int nc = StartLogic.applyQualityCushion(cushionMs,
                    tier, cushionGrown);
            if (nc != cushionMs) cushionMs = nc;
        }
        applyCushion(false); // byte cap follows tier + real bitrate
    }

    /**
     * Return to a live channel (resume after pause/background,
     * re-select same channel, stale carried preview): drop the
     * old scene. HLS seeks to the live edge on the same
     * player/connection; TS/Built-in restarts the same engine
     * (reset/stop closes the old connection first, retry budget
     * untouched, no engine switch). VOD/Quran: never.
     * Returns true when it handled playback (caller must not
     * also just play() the stale buffer).
     */
    private boolean jumpLiveEdge(long pausedMs, boolean explicit) {
        return jumpLiveEdge(pausedMs, explicit, false);
    }

    /** adoptedCarry: preview -> fullscreen continuous watch;
     *  seek-only HLS edge, never a restart/new connection. */
    private boolean jumpLiveEdge(long pausedMs, boolean explicit,
            boolean adoptedCarry) {
        boolean dynamic = false;
        long behind = 0;
        // Buffered-ahead is the designed cushion, never
        // behind-live: counting it restarted a brief pause
        // (sub-2s, FHD cushion 15s) and discarded the bank.
        long cushionCoverMs = cushionMs;
        int act = adoptedCarry
                ? StartLogic.adoptedLiveEdgeAction(live, quran,
                        behind, dynamic, cushionMs)
                : StartLogic.liveEdgeAction(live, quran, pausedMs,
                        behind, dynamic, explicit, cushionCoverMs);
        if (live && !quran && (explicit || pausedMs > 0
                || behind > 0 || adoptedCarry))
            trace("live edge check paused "
                    + StartLogic.formatSeconds(pausedMs)
                    + " behind "
                    + StartLogic.formatSeconds(behind)
                    + " drift "
                    + StartLogic.formatSeconds(liveDriftMs)
                    + (explicit ? " re-pick" : "")
                    + " -> " + (act == StartLogic.EDGE_SEEK
                            ? "seek edge"
                            : act == StartLogic.EDGE_RESTART
                                    ? "restart edge" : "keep"));
        if (act == StartLogic.EDGE_NONE) return false;
        return executeLiveEdge(act);
    }

    private void stampLiveAnchor(long posMs, long driftSeedMs) {
        if (!live || quran) return;
        liveAnchorPosMs = Math.max(0, posMs);
        liveAnchorAtMs = System.currentTimeMillis()
                - Math.max(0, driftSeedMs);
        liveDriftMs = Math.max(0, driftSeedMs);
    }

    private long liveDriftNow(long posMs) {
        if (!live || quran || liveAnchorAtMs <= 0) return 0;
        // User speed != 1.00x on live (0.50x slow motion):
        // position advances slower than wall by choice, not
        // by buffering. Freeze drift at its 1.00x value;
        // the tick re-bases the anchor while speed != 1 so
        // returning to 1.00x resumes from the frozen drift,
        // never a restart loop against his own speed pick.
        if (StartLogic.effectiveSpeed(speed, runtimeSpeedReset)
                != 1f)
            return liveDriftMs;
        long advance = posMs - liveAnchorPosMs;
        if (advance < -2000) { // position reset/wrap: re-anchor
            stampLiveAnchor(posMs, 0);
            return 0;
        }
        liveDriftMs = StartLogic.staleBehindMs(
                System.currentTimeMillis() - liveAnchorAtMs,
                advance);
        return liveDriftMs;
    }

    private boolean executeLiveEdge(int act) {
        userPaused = false;
        pausedAtMs = 0;
        lastLiveEdgeAtMs = System.currentTimeMillis();
        readyAt = startAt = lastAdvanceAt = System.currentTimeMillis();
        lastPos = -1;
        // Anchor invalid until playing at the new edge: the
        // pre-seek position stamped here made the seek jump
        // count as position advance, hiding the next drift
        // for as long as the jump itself. Tick re-stamps
        // once playing; restart re-stamps on ready.
        liveAnchorAtMs = 0;
        liveDriftMs = 0;
        msg.setText("Live \u2014 catching up\u2026");
        attemptsThisItem = reconnects; // invariant
        startEngine(); // same engine, fresh edge, fast startup
        return true;
    }

    // Bitrate cache keyed by Tracks identity: Exo hands
    // back the same immutable Tracks object until tracks or
    // selection change, so identity is the invalidation.
    // Tick/trace/info called this every second, walking
    // every group/format each time.
    /** Selected video+audio bitrate, 0 when unknown. */
    private long streamBitrateBps() {
        return 0; // Built-in reports no stream bitrate
    }

    /** Total rebuffer time this open, current episode included. */
    private long rebufferTotalNowMs() {
        long t = rebufferTotalMs;
        if (inRebuffer && rebufferSinceMs > 0)
            t += Math.max(0,
                    System.currentTimeMillis() - rebufferSinceMs);
        return t;
    }

    private long traceElapsedMs() {
        return traceOpenAtMs > 0
                ? Math.max(0, System.currentTimeMillis()
                        - traceOpenAtMs) : 0;
    }

    /** Record one trace event with the numbers that
     *  decide a late buffer. Ring keeps the latest 40;
     *  aggregates keep the whole watch. Main thread only
     *  (player callbacks/tick), no allocation while steady
     *  playing except the 1s aggregate sample. */
    private void trace(String event) {
        long ahead = -1;
        long net = 0;
        long stream = 0;
        traceEvents.add(StartLogic.traceEvent(
                traceElapsedMs(), event, ahead, net, stream,
                cushionMs));
        while (traceEvents.size() > 40)
            traceEvents.remove(0);
    }

    private String traceSummaryText() {
        return StartLogic.traceSummary(traceElapsedMs(),
                traceRebufferCount, rebufferTotalNowMs(),
                traceLongestRebufferMs,
                traceLastRebufferAtMs, traceMinAheadMs,
                traceLowAheadMs, traceMinNetBps,
                traceMaxStreamBps, traceNetBelowMs,
                traceHeldFullMs, traceMaxBehindMs);
    }

    /** Full trace (Error log): summary + all ring events. */
    private String traceText() {
        StringBuilder sb = new StringBuilder(traceSummaryText());
        if (!traceEvents.isEmpty()) {
            sb.append("\nTrace events (oldest first):");
            for (String e : traceEvents)
                sb.append("\n").append(e);
        }
        return sb.toString();
    }

    /** Info trace: summary (whole watch) + events. The
     *  measured 2-3 column fit asks for the whole ring
     *  first (Ahmed 2026-12-26: all data); fewer only
     *  when all cannot fit, header says when cut. */
    private String infoTraceText(int maxEvents) {
        StringBuilder sb = new StringBuilder(traceSummaryText());
        int total = traceEvents.size();
        if (total > 0 && maxEvents <= 0) {
            // Small-screen fit fallback: summary only, the
            // events stay whole in the Error log.
            sb.append("\nTrace events ").append(total)
                    .append(" in Error log");
        } else if (total > 0) {
            int show = Math.min(total, Math.max(1, maxEvents));
            sb.append("\nTrace events latest ").append(show)
                    .append(" of ").append(total)
                    .append(show < total
                            ? " (full trace in Error log)" : "")
                    .append(":");
            for (int i = total - show; i < total; i++)
                sb.append("\n").append(traceEvents.get(i));
        }
        return sb.toString();
    }

    /** Rebuffer episode start/end, BOTH engines: Built-in
     *  (Live default) buffering was never counted, so Info
     *  said rebuffers 0 on the exact channels Ahmed saw
     *  buffer. Seek buffering excluded by callers. */
    private void traceRebufferStart() {
        traceRebufferStart(true);
    }

    /** counted=false: STATE_BUFFERING flap with absurd
     *  ahead (frozen picture photo: 58 episodes, 0.8s
     *  total, ahead 3933.9s) is renderer readiness, not
     *  an empty buffer: no count, no trace flood, no
     *  cushion/resume growth. inRebuffer still tracks
     *  the state for drift/watchdog gates. */
    private void traceRebufferStart(boolean counted) {
        if (inRebuffer) return;
        inRebuffer = true;
        rebufferCounted = counted;
        rebufferSinceMs = System.currentTimeMillis();
        if (!counted) return;
        rebufferCount++; traceRebufferCount++;
        cleanAdvancingMs = 0;
        traceLastRebufferAtMs = traceElapsedMs();
        cleanSinceMs = rebufferSinceMs;
        trace("rebuffer start");
    }

    private void traceRebufferEnd() {
        if (!inRebuffer) return;
        inRebuffer = false;
        long dur = Math.max(0, System.currentTimeMillis()
                - rebufferSinceMs);
        if (!rebufferCounted) { rebufferCounted = true; return; }
        rebufferTotalMs += dur;
        if (dur > traceLongestRebufferMs)
            traceLongestRebufferMs = dur;
        trace("rebuffer end " + StartLogic.formatSeconds(dur));
    }

    private long bufferedAheadMs() {
        return 0; // Built-in: stall evidence constant
    }

    /** Real measured ahead: proxy ring when running,
     *  else Built-in platform percent of duration.
     *  -1 unknown. */
    private long realAheadMs() {
        BuiltinProxy.Session proxy = BuiltinProxy.current();
        if (builtinProxyActive && proxy != null)
            return proxy.aheadMs();
        return StartLogic.builtinAheadMs(durMs(),
                curPosMs(), builtinBufferPct,
                live && !quran);
    }

    /** Built-in auto buffer: after repeat rebuffers,
     *  pause resume until a real bank is measured
     *  (StartLogic.builtinResumeAheadMs). First
     *  hiccups never hold: fast resume wins. */
    private void builtinHoldStart() {
        if (builtinHoldActive || userPaused || gaveUp
                || !readyOnce || seekPending
                || !builtinProxyActive
                || !Learn.ENGINE_BUILTIN.equals(engine)
                || mp == null || !mpPrepared) return;
        int target = StartLogic.builtinResumeAheadMs(
                cushionMs, rebufferCount);
        // One gate only: with the proxy running, its
        // resume release (2s bank) is the target; the
        // half-cushion player hold on top sat until
        // its 8s timeout and resumed thin.
        if (builtinProxyActive && target > 2000)
            target = 2000;
        if (target <= 0) return;
        // Buffering beside a full bank is not a thin
        // bank: pausing to "build buffer" only extends
        // it (26.6s ahead rebuffer, v0.9.184).
        long holdAhead = realAheadMs();
        if (holdAhead >= target) return;
        if (holdSuppressed()) return;
        try { mp.pause(); } catch (Exception e) { return; }
        builtinHoldActive = true;
        builtinHoldTargetMs = target;
        builtinHoldStartAheadMs = holdAhead;
        builtinHoldSinceMs = System.currentTimeMillis();
        trace("Built-in buffer hold: resume at ahead "
                + StartLogic.formatSeconds(target));
        msg.setText("Buffering\u2026 building buffer "
                + StartLogic.formatSeconds(target));
    }

    /** Starved picture (lagging/low ahead, thin
     *  bank): pause and bank 2.5s, bypassing the
     *  rebuffers>=2 gate -- this state has rebuffers
     *  0 by construction. Once per 30s; resume on
     *  bank or the 8s hold timeout. Producer keeps
     *  reading upstream while paused (one
     *  connection, bank builds in ring+player). */
    private void builtinHoldStartStarved() {
        long now = System.currentTimeMillis();
        if (builtinHoldActive || userPaused || gaveUp
                || !readyOnce || seekPending
                || !builtinProxyActive
                || realAheadMs() >= 2500
                || now - starvedHoldAtMs < 30000
                || holdSuppressed()
                || !Learn.ENGINE_BUILTIN.equals(engine)
                || mp == null || !mpPrepared) return;
        try { mp.pause(); } catch (Exception e) { return; }
        starvedHoldAtMs = now;
        builtinHoldActive = true;
        builtinHoldTargetMs = 2500;
        builtinHoldStartAheadMs = realAheadMs();
        builtinHoldSinceMs = now;
        trace("Built-in starved hold: bank "
                + StartLogic.formatSeconds(2500));
        msg.setText("Buffering\u2026 building buffer "
                + StartLogic.formatSeconds(2500));
    }

    private boolean holdSuppressed() {
        return System.currentTimeMillis()
                        < builtinHoldFailedUntilMs
                && idx >= 0 && idx < keys.size()
                && keys.get(idx).equals(
                        builtinHoldFailedKey);
    }

    private void builtinHoldTick(long now) {
        if (!builtinHoldActive) return;
        if (userPaused || gaveUp || mp == null
                || !Learn.ENGINE_BUILTIN.equals(engine)) {
            builtinHoldActive = false;
            return;
        }
        long ahead = realAheadMs();
        long heldMs = now - builtinHoldSinceMs;
        boolean noGrowth = StartLogic
                .builtinHoldNoGrowth(
                        builtinHoldStartAheadMs, ahead,
                        builtinHoldTargetMs, heldMs);
        if (!noGrowth && !StartLogic.builtinResumeReady(
                ahead, builtinHoldTargetMs,
                !mpBuffering, heldMs)) {
            lastAdvanceAt = now; // hold is not a stall
            return;
        }
        if (noGrowth || (heldMs >= 8000 && ahead >= 0
                && ahead < builtinHoldTargetMs / 2)) {
            // Bank cannot build on this item now:
            // no repeat hold for 2 min (slow/fast
            // cycle), cleared early if a real bank
            // is later observed in the tick.
            builtinHoldFailedUntilMs = now + 120000;
            builtinHoldFailedKey = idx >= 0
                    && idx < keys.size()
                    ? keys.get(idx) : "";
            trace("Built-in hold failed: ahead "
                    + StartLogic.formatSeconds(
                            Math.max(0, ahead))
                    + ", no repeat hold 2m");
        }
        builtinHoldActive = false;
        trace("Built-in buffer hold end: ahead "
                + (ahead >= 0 ? StartLogic
                        .formatSeconds(ahead) : "unknown"));
        try { mp.start(); } catch (Exception ignored) { }
        lastAdvanceAt = now;
        if (readyOnce) msg.setText("");
    }

    /** After prepare, before/at first sound: claim focus
     *  and undo a mute we left in a previous process. */
    private void claimAudioAfterPrepare() {
        if (userPaused) return;
        Ui.requestAudioFocus(this);
        restorePreMuteIfOurs();
    }

    /** Switch black screen (audio playing, exit
     *  fullscreen was the only recovery): the new
     *  engine prepared against a surface the old
     *  engine's release had detached, or the attach
     *  raced the dialog/surface cycle. At first
     *  ready after an explicit switch, if no frame
     *  rendered yet, clear + reattach the SAME
     *  surface to the CURRENT engine once. Normal
     *  zap/open never pays this; rendered carry
     *  never flickers. */
    private void reattachSurfaceAfterSwitch() {
        if (!switchSurfacePending || renderedFrame
                || quran || !surfaceReady
                || surface == null) return;
        switchSurfacePending = false;
        trace("switch surface reattach " + engine);
        try {
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                if (mp != null) {
                    mp.setSurface(null);
                    mp.setSurface(surface.getHolder()
                            .getSurface());
                }
            }
        } catch (Throwable ignored) { }
        applyAspect();
    }

    private void onReadyCommon() {
        claimAudioAfterPrepare();
        boolean firstReady = !readyOnce;
        readyOnce = true;
        // Ready alone is not worked proof (black/green/
        // hang all ready): sustained healthy tick earns it.
        if (firstReady) {
            switchLiveEdge = false; // edge start landed
            reattachSurfaceAfterSwitch();
            trace("ready");
            stampLiveAnchor(curPosMs(), 0);
        }
        lastHttpCode = 0;
        readyAt = System.currentTimeMillis();
        if (readyMs < 0 && zapOpenAtNano > 0)
            readyMs = (System.nanoTime() - zapOpenAtNano)
                    / 1_000_000;
        msg.setText("");
        // Title = name only; start/response sits beside the
        // clock on the same first line, details below.
        setPlayerTitle((idx + 1) + ". " + names.get(idx)
                + (live ? "   \u25cf LIVE" : ""));
        updateInfoLine();
        applyQualityCushion(); // bitrate known by ready
        // Form/UA are learned in onFirstFrame(), not here: ready with
        // a black screen must not be remembered as the winning combo.
        if (quran) learnFormUa();
        updateSeekRow();
    }

    /** A frame really rendered: only now is this combo a winner. */
    private void onFirstFrame() {
        boolean firstPicture = !renderedFrame;
        renderedFrame = true;
        everRenderedThisOpen = true;
        switchSurfacePending = false;
        hideStaleCover(); // this attempt's frame is up
        if (Learn.ENGINE_EXO.equals(engine))
            applyAfrStrategy(); // after first frame only
        // Rendered start proof + pin this form. Green
        // verdict below can still unpin a first-ever
        // frame; worked/healthy still need sustained
        // advancing proof, never this frame alone.
        if (firstPicture && !quran) {
            pinProvenBeforeFrame = StartLogic.formPinned(
                    pinnedFmt, fmtIdx);
            pinnedFmt = fmtIdx;
        }
        // First frame alone is not worked proof (green/
        // frozen frame): sustained healthy tick earns it.
        if (renderedAtMs == 0)
            renderedAtMs = System.currentTimeMillis();
        lastFrameAtMs = System.currentTimeMillis();
        // Yield tail: catalogue stays paused 3s past the
        // first frame while the cushion builds (photo:
        // rebuffer 2s after picture). Repeat rendering-start
        // after a rebuffer re-arms the same tail.
        Learn.markStreamFirstFrame();
        if (firstPicture && !quran) trace("picture");
        if (firstFrameMs < 0 && zapOpenAtNano > 0) {
            firstFrameMs = (System.nanoTime() - zapOpenAtNano)
                    / 1_000_000;
            firstFrameUnproven = true;
            // Slow start: never raise the startup threshold (next zap
            // would be slower); only keep a bigger cushion behind.
            // Attempt-relative (zapAt), as before: the anchor
            // total includes preview wait / retry backoff, which
            // must not grow the cushion (playback untouched).
            int adapted = StartLogic
                    .playerTestCushionAdaptAllowed(pt())
                    ? StartLogic.cushionAfterStart(cushionMs,
                            (System.nanoTime() - zapAt)
                                    / 1_000_000)
                    : cushionMs;
            if (adapted != cushionMs) {
                cushionMs = adapted;
                cushionGrown = true;
                applyCushion(true);
            }
        }
        // Green screen: rendering-start fired, so this
        // frame counted as picture, exempted every
        // no-picture watchdog and learned the form/UA as
        // winner (Ahmed photo 2026-12-26: solid green,
        // no picture in 38s). Sample the surface before
        // learning; uniform green is no picture and goes
        // through the same ladder (tunneling off / decoder
        // flip / form escape, exact 3 retries, switch
        // line at dead, never auto-switch).
        if (firstPicture && !quran) {
            scheduleGreenCheck(400);
            return;
        }
        learnFormUa();
    }

    private void scheduleGreenCheck(long delayMs) {
        // Samples spent with no verdict: unknown is not a
        // proven picture, never learn form/UA from it.
        // A sample is consumed only when actually taken:
        // paused/background/seek/no-surface at fire time
        // reschedules instead of burning one of three.
        if (greenChecks >= 3) return;
        final int gen = attemptGen, at = idx;
        ui.postDelayed(() -> {
            if (gen != attemptGen || at != idx || gaveUp)
                return;
            if (userPaused || !resumed || !surfaceReady
                    || reconnectPending || seekPending) {
                scheduleGreenCheck(1200);
                return;
            }
            greenChecks++;
            Ui.sampleGreenFrame(surface, ui, verdict -> {
                if (gen != attemptGen || at != idx) return;
                if (verdict == 1 && !gaveUp && !userPaused
                        && resumed && surfaceReady
                        && !reconnectPending && !seekPending) {
                    trace("green picture (decoder)");
                    renderedFrame = false;
                    if (!pinProvenBeforeFrame
                            && pinnedFmt == fmtIdx)
                        pinnedFmt = -1; // green is no picture
                    if (firstFrameUnproven) {
                        firstFrameMs = -1;
                        firstFrameUnproven = false;
                    }
                    renderedAtMs = 0;
                    showStaleCover(); // green frame is no picture
                    builtinHealthy = false;
                    if ((Learn.ENGINE_EXO.equals(engine)
                            || StartLogic.altEngine(engine))
                            && StartLogic.hardwareDecoderName(
                                    videoDecoder))
                        videoDecoderSuspect = true;
                    msg.setText(retryStatusText());
                    ladder("no picture (green curtains)",
                            KIND_NOPICTURE);
                } else if (verdict < 0 && greenChecks < 3
                        && !gaveUp && !userPaused) {
                    scheduleGreenCheck(1200);
                } else if (verdict == 0 && greenChecks < 3
                        && !gaveUp && !userPaused) {
                    // Green can develop seconds after the
                    // first real frame (HW plain renderer
                    // hang photo): samples at 0.4s, +2s,
                    // +3s before learning the form.
                    firstFrameUnproven = false;
                    scheduleGreenCheck(greenChecks == 1
                            ? 2000 : 3000);
                } else if (verdict == 0
                        || (verdict < 0 && greenChecks >= 3)) {
                    // Proven not-green, or copy refused twice
                    // (overlay/Android 5-7): learn as before.
                    // Unknown twice after adopt: carried
                    // rendered stands (no timeout to cancel
                    // here; start timeout is ready-gated).
                    if (verdict < 0 && renderedFrame
                            && renderedAtMs == 0)
                        renderedAtMs =
                                System.currentTimeMillis();
                    firstFrameUnproven = false;
                    learnFormUa();
                }
            });
        }, delayMs);
    }

    private void learnFormUa() {
        if (StartLogic.altEngine(engine)) return;
        if (keys == null || idx < 0 || idx >= keys.size()) return;
        // Adopted preview learns too: carried before its first
        // frame, preview never proved the form, and skipping
        // here meant an alt/rescue form that played all
        // fullscreen was never remembered (next open repeated
        // the ladder). fmtIdx was corrected to the carried
        // URL at adopt; UA is the same learned/default choice
        // preview used.
        if (!quran) {
            Learn.rememberSuccessFmt(store, keys.get(idx),
                    acctIdOf(), urls.get(idx),
                    StartLogic.AUTO_FORMAT, fmtIdx,
                    formLive(), allowedFormats(), engine);
        }
        Learn.rememberUa(store, keys.get(idx), host, uaIdx);
        // Form/UA learning at valid frame is not worked
        // proof; rememberWorked fires at healthy proof.
    }

    /** Tunneling OPT-IN, default OFF (StartLogic.
     *  TUNNELING_DEFAULT): default-on broke AudioTrack init
     *  on Ahmed's box, live and movies, retry 1/3 on every
     *  Exo start. Gated to 1.00x + platform audio in
     *  StartLogic, selector falls back where no tunneling
     *  decoder exists, ladder turns it off for this item if
     *  it black-screens / runtime-checks, and an AudioTrack
     *  failure while on is learned device-wide. */
    private boolean tunnelingSetting() {
        // Quran is audio-only: tunneling (an audio+video
        // MediaCodec pair) can never engage, yet the audio
        // rescue blamed it, burned retry 1/3 on sink-off and
        // learned tunneling broken device-wide from a Quran
        // AudioTrack failure. Software video likewise cannot
        // tunnel (selector returns HW tunneling decoders only,
        // silently overriding the SW pick). Both stay off.
        return Learn.tunnelingSetting(store) && !tunnelingOff
                && !quran && !videoSwFallback;
    }

    /** Passthrough as actually built into the sink: user
     *  setting, unless this item's AudioTrack already
     *  rejected the passthrough sink (audio rescue). */
    private boolean passthroughSetting() {
        return store.playerSettingBool("Built-in", "passthrough", false)
                && !passthroughOff;
    }

    /** Seamless AFR strategy: OFF at attempt start,
     *  ONLY_IF_SEAMLESS only after the first rendered
     *  frame (onFirstFrame / carried rendered adopt),
     *  never plain/safe, never preview. */
    private void applyAfrStrategy() {
        // Built-in: platform owns AFR/tracks/decoders;
        // track picks go through pickTrackBuiltIn.
    }


    private void applyTrackPrefs() {
        // Built-in: platform owns AFR/tracks/decoders;
        // track picks go through pickTrackBuiltIn.
    }


    /** Speed change must re-gate tunneling in place (no rebuild,
     *  no override loss): tunneling at 1.50x is incompatible. */
    private void applyTunneling() {
        applyTrackPrefs();
    }

    /** Fill blank decoder names from the selected tracks via
     *  the same selector the renderers use. Analytics is the
     *  actual decoder and always wins when it fires; this only
     *  covers the missed-event cases (adopted preview player,
     *  decoder reused across zap/retry) where the name would
     *  otherwise stay blank forever. Audio only when platform
     *  audio is in use: FFmpeg-first audio has no MediaCodec
     *  name to resolve (analytics reports it). */
    private void resolveDecoderNamesFromTracks() {
        // Built-in: platform owns AFR/tracks/decoders;
        // track picks go through pickTrackBuiltIn.
    }


    /** Warn honestly when a stream has audio the box cannot decode. */
    private void checkAudio() {
        // Built-in alone: silent audio handled by
        // checkBuiltInAudio FFmpeg proxy flip.
        return;
    }

    // ------------------------------------------------------------------
    // Built-in (platform MediaPlayer) engine
    // ------------------------------------------------------------------
    private void ensureMp() {
        if (builtinFreshNext && mp != null) {
            // Counted retry after a Built-in failure: release
            // the wedged pooled instance, open on a fresh
            // MediaPlayer like another app would (HEVC
            // channel failing TS+HLS on the same reset
            // instance, Ahmed 2026-12-22). Backoff already
            // waited, so recreate cannot hit the old slot.
            builtinFreshNext = false;
            try { mp.setOnPreparedListener(null); } catch (Throwable ignored) { }
            try { mp.setOnErrorListener(null); } catch (Throwable ignored) { }
            try { mp.setOnInfoListener(null); } catch (Throwable ignored) { }
            try { mp.setSurface(null); } catch (Throwable ignored) { }
            try { mp.release(); } catch (Throwable ignored) { }
            mp = new android.media.MediaPlayer();
            Ui.configureBuiltIn(this, mp);
            attachMpListeners();
            return;
        }
        builtinFreshNext = false;
        if (mp != null) {
            // Carried dead/reset instance arrives with its
            // preview listeners stripped; attaching only on
            // fresh acquire restarted it listener-less (no
            // onPrepared starter, no error ladder).
            attachMpListeners();
            return;
        }
        // Pooled instance, warmed off the main thread:
        // new MediaPlayer() here hung >=8s (screenshot
        // 2026-12-17) waiting on mediaserver cleanup.
        mp = Ui.acquireBuiltIn();
        Ui.configureBuiltIn(this, mp); // same setup as preview
        attachMpListeners();
    }

    /** Measured real video size -> row quality pill
     *  (Learn). Quran is audio: no pill, never recorded.
     *  Size alone is not picture proof for watchdogs;
     *  this only labels what the stream actually is. */
    private void rememberMeasuredQuality(int w, int h) {
        if (quran || idx < 0 || idx >= keys.size()) return;
        Learn.rememberMeasuredQuality(store, keys.get(idx),
                w, h);
    }

    /** (Re)attach fullscreen listeners: fresh player, or the
     *  Built-in preview player carried over from Main. */
    private void attachMpListeners() {
        mp.setOnPreparedListener(p -> {
            if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp) return;
            builtinHealthy = true;
            mpPrepared = true; // state calls allowed from here
            videoW = p.getVideoWidth();
            videoH = p.getVideoHeight();
            rememberMeasuredQuality(videoW, videoH);
            applyQualityCushion();
            applyAspect();
            // Size known: match/clear cover there. Audio-only
            // or no size after ready: clear forced AFR/cover
            // now (not at start, see startEngineInner).
            if (videoW > 0 && videoH > 0) matchDisplayMode(true);
            else clearAfrMode();
            // Player switch live edge (Built-in HLS):
            // decide before onReadyCommon clears the
            // switch flag; seek applied below.
            long edgeSeekMs = -1;
            try {
                boolean hls = ".m3u8".equals(detectedExt)
                        || ".m3u8".equals(StartLogic
                                .addressExt(currentUrl()));
                edgeSeekMs = StartLogic.builtinEdgeSeekMs(
                        live, switchLiveEdge, hls,
                        p.getDuration(),
                        p.getCurrentPosition());
            } catch (Exception ignored) { }
            onReadyCommon();
            selectLearnedBuiltInTracks(true);
            trace(Ui.builtInTrackSummary(p));
            if (remuxActive) {
                // Session started at the resume/seek
                // offset; an mp.seekTo(absolute) into
                // the TS stream would reset/break it.
                pendingSeekMs = 0;
                resumeGuardMs = 0;
                seekDone();
            } else if (!live && pendingSeekMs > 0
                    && (p.getDuration() <= 0
                        || p.getDuration() > pendingSeekMs)) {
                // Keep target until onSeekComplete proves it
                // landed; clearing here lost resume when the
                // platform seek reset to 0:03.
                seekPending = true;
                seekTargetMs = pendingSeekMs;
                graceFrozenFrame();
                try { p.seekTo((int) pendingSeekMs); }
                catch (Exception ignored) { }
            } else if (edgeSeekMs > 0) {
                pendingSeekMs = 0;
                seekPending = true;
                seekTargetMs = edgeSeekMs;
                graceFrozenFrame();
                trace("switch live edge seek built-in "
                        + StartLogic.formatSeconds(
                                edgeSeekMs));
                try { p.seekTo((int) edgeSeekMs); }
                catch (Exception ignored) { }
            } else pendingSeekMs = 0;
            applyBoost(p.getAudioSessionId());
            // Fullscreen is never muted by preview: a carried
            // preview player still PREPARING at adopt time
            // kept preview volume 0 (adopt only unmuted an
            // already-prepared player), and a pooled player
            // reused here may carry it too. Prepared state:
            // setVolume is valid here, before start.
            try { p.setVolume(1f, 1f); } catch (Exception ignored) { }
            if (!userPaused) try { p.start(); } catch (Exception ignored) { }
            setSpeedNow();
            checkBuiltInAudio();
        });
        mp.setOnVideoSizeChangedListener((p, w, h) -> {
            videoW = w; videoH = h;
            rememberMeasuredQuality(w, h);
            applyQualityCushion();
            applyAspect();
            if (w > 0 && h > 0) matchDisplayMode(true);
            else if (mpPrepared) clearAfrMode();
        });
        mp.setOnSeekCompleteListener(p -> {
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                long pos = 0;
                try { pos = p.getCurrentPosition(); }
                catch (Exception ignored) { }
                long target = pendingSeekMs > 0 ? pendingSeekMs
                        : seekTargetMs;
                if (target > 0 && !live && !builtinSeekRetried
                        && !StartLogic.resumeLanded(
                                curPosMs(), target)) {
                    // v236 (Ahmed: Built-in can't seek,
                    // always start beginning): direct
                    // MediaPlayer MKV seek reset to
                    // ~0, old retry repeated same
                    // mp.seekTo and gave up. Arm VOD
                    // remux session at target:
                    // extractor seek in proxy,
                    // startPos position truth.
                    logError("Resume seek",
                            "DECIDED signal=builtin-seek"
                                    + " running=true at "
                                    + fmtTime(pos)
                                    + " target "
                                    + fmtTime(target)
                                    + " remux="
                                    + remuxActive);
                    builtinSeekRetried = true;
                    if (StartLogic
                            .builtinSeekRemuxFallback(
                                    live, quran,
                                    remuxActive,
                                    vodRemuxDone)) {
                        vodRemuxArmed = true;
                        vodRemuxDone = true;
                        pendingSeekMs = target;
                        seekPending = true;
                        seekTargetMs = target;
                        startEngine();
                        seekPending = true;
                        seekTargetMs = target;
                        return;
                    }
                    seekToMs(target);
                    return;
                }
                if (StartLogic.resumeLanded(pos, resumeGuardMs))
                    resumeGuardMs = 0;
                builtinSeekRetried = false; // landed: next seek fresh
                seekDone();
                pendingSeekMs = 0;
            }
        });
        mp.setOnInfoListener((p, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                builtinHealthy = true;
                // SW probe: decoder allocated by now,
                // release held HW instances.
                if (builtinSwProbeHeld > 0) {
                    trace(StartLogic.builtinSwProbeLabel(
                            true, builtinSwProbeHeld,
                            true));
                    BuiltinSwProbe.release();
                    builtinSwProbeHeld = 0;
                }
                onFirstFrame();
                if (readyOnce) msg.setText("");
                checkBuiltInAudio(); // tracks may populate late
                refreshBuiltInDecoders();
            } else if (what == 803) { // VIDEO_NOT_PLAYING (API 26+)
                // Platform says video is not playing (no decoder
                // / unselected HEVC track): audio-only picture
                // that never errors. Same no-picture ladder:
                // form escape TS -> HLS, fresh instance, exact
                // 3 retries, then dead + one-tap Exo. Never
                // auto-switch. Guards: a surface teardown /
                // pause / already-rendered frame is not this.
                // Radio/audio-file guard: 803 is TRUE for a
                // genuine audio-only stream (radio name /
                // category, audio ext; Live is TV by
                // default, untagged included);
                // laddering it killed radio to dead + marked
                // it dead. Only a video track present, or the
                // audio-only suspect, is no-picture. Seek in
                // flight and a stale player are not this.
                if (!quran && !renderedFrame && !userPaused
                        && resumed && surfaceReady && mpPrepared
                        && readyOnce && p == mp && !seekPending
                        && Learn.ENGINE_BUILTIN.equals(engine)
                        && (audioOnlySuspect || hasVideoTrack())
                        && !gaveUp && !reconnectPending) {
                    trace("video not playing (803) · "
                            + Ui.builtInTrackSummary(p));
                    msg.setText(retryStatusText());
                    ladder("no picture (video not playing)",
                            KIND_NOPICTURE);
                }
            } else if (what == 804) { // AUDIO_NOT_PLAYING (API 26+)
                // Picture playing, audio not: one-tap line, keep
                // playing. Codec name if the track check knows it.
                // Same state guards as 803: a queued 804 from
                // the previous item (zap reuses this instance)
                // marked the new/paused item "needs Exo".
                if (p != mp || userPaused || !resumed
                        || !mpPrepared || gaveUp
                        || reconnectPending
                        || !Learn.ENGINE_BUILTIN.equals(engine))
                    return true;
                BuiltinProxy.Session proxy =
                        BuiltinProxy.current();
                if (builtinProxyActive && proxy != null
                        && proxy.transformActive) {
                    hideAudioLine();
                    return true;
                }
                String line = Ui.builtInAudioNeedsIjk(mp);
                // 804 itself is the evidence (preview
                // twin): empty line = codec unknown/
                // unreported (v204 MKV, Audio dash),
                // not audio fine. Rescue once via
                // showAudioLine: live transform flip,
                // VOD remux at position. null = no
                // audio track: nothing to rescue.
                if (StartLogic.audioNotPlayingRescue(line))
                    showAudioLine(line.length() > 0 ? line
                            : StartLogic
                                    .audioNeedsFfmpegLine("",
                                            StartLogic
                                                    .ENGINE_EXOPLAYER2));
                else hideAudioLine();
            } else if (what == 700) { // VIDEO_TRACK_LAGGING
                // Decoder cannot keep up: broken picture
                // signal the platform itself sends. 3 in
                // 10s ladders frozen; one is noise.
                if (p == mp && renderedFrame && mpPrepared
                        && resumed && !userPaused && !gaveUp
                        && !reconnectPending && !mpBuffering
                        && Learn.ENGINE_BUILTIN.equals(engine)) {
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - laggingSinceMs > 10000) {
                        laggingSinceMs = nowMs;
                        laggingCount = 0;
                    }
                    laggingCount++;
                    laggingTotal++;
                    lastLaggingAtMs = nowMs;
                    // Route by bank: thin bank = starved
                    // (hold + bank, never ladder/SW flip);
                    // real bank = decoder cannot keep up.
                    if (StartLogic.builtinStarvedLagging(
                            realAheadMs(), laggingCount,
                            nowMs - laggingSinceMs)) {
                        laggingCount = 0;
                        trace("video track lagging starved "
                                + "(Built-in, thin bank)");
                        builtinHoldStartStarved();
                    } else if (realAheadMs() >= 0
                            && realAheadMs() < 2000) {
                        // Starved but under threshold: count
                        // only, no ladder on no data.
                    } else if (StartLogic.videoTrackLaggingBroken(
                            laggingCount,
                            nowMs - laggingSinceMs)) {
                        laggingCount = 0;
                        String why = "picture frozen, audio "
                                + "playing (frozen picture; "
                                + "video track lagging)";
                        lastErrorHint = " " + why;
                        trace("video track lagging x3 "
                                + "(Built-in)");
                        msg.setText(retryStatusText());
                        ladder(why, KIND_RUNTIME);
                    }
                }
            } else if (what == MediaPlayer.MEDIA_INFO_METADATA_UPDATE) {
                // Tracks populated late with video unselected:
                // select it now (known-unselected only, API
                // 26+; a playing track is never re-selected).
                if (p == mp && !renderedFrame && mpPrepared
                        && Ui.selectBuiltInVideoTrack(p, false))
                    trace(Ui.builtInTrackSummary(p));
                checkBuiltInAudio();
                refreshBuiltInDecoders();
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                builtinHealthy = true; // buffering is healthy
                // Seek buffering is not a cushion failure.
                if (!mpBuffering && readyOnce && !userPaused
                        && !seekPending) {
                    traceRebufferStart();
                    // Built-in buffer is platform-owned, but the
                    // learned cushion is ours: grow+remember it
                    // so Exo/preview on this channel start
                    // with the bigger cushion this channel needs.
                    if (Learn.manualBufferMs(store) <= 0
                            && StartLogic
                                    .rebufferCushionGrowAllowed(
                                            realAheadMs())) {
                        cushionMs = StartLogic
                                .growCushionOnRebufferEntry(
                                        cushionMs);
                        cushionGrown = true;
                    }
                    applyCushion(true);
                    // Growing the cushion does nothing on
                    // Built-in (platform buffer, photo:
                    // 30.0s cushion, rebuffers 10 / 49.0s).
                    // Repeated rebuffers: one-tap Exo
                    // line with the real cushion. His tap,
                    // never auto-switch, no row mark.
                }
                mpBuffering = true;
                if (readyOnce) msg.setText("Buffering…");
                builtinHoldStart();
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                traceRebufferEnd();
                rebufferEndAtMs = System.currentTimeMillis();
                builtinBufferPct = -1;
                mpBuffering = false;
                if (readyOnce) msg.setText("");
                builtinHoldTick(System.currentTimeMillis());
            }
            return true;
        });
        mp.setOnErrorListener((p, what, extra) -> {
            BuiltinSwProbe.release();
            builtinSwProbeArmed = false;
            builtinHealthy = false; // errored: never hand back
            mpPrepared = false; // Error state: no state calls
            if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp
                    || reconnectPending)
                return true;
            if (quran) {
                // Quran Built-in restart, counted retries.
                // defensive restart still counts in the 3 retries.
                logError("Playback error",
                        StartLogic.builtInErrorLabel(what, extra)
                                + " (Quran)");
                if (!claimRetry("Quran player error")) return true;
                engine = Learn.ENGINE_BUILTIN;
                msg.setText(retryStatusText());
                scheduleRetryStart(true); // counted: backoff too
            } else {
                // Error before ready on a form worth escaping
                // (forced stream form, or the VOD original
                // container Built-in cannot parse): form
                // suspect whatever the code, escape within
                // the retries instead of UA/reconnect repeats
                // on the same dead form.
                containerBad = !quran
                        && StartLogic.builtInFormSuspect(what,
                                readyOnce,
                                StartLogic.formEscapeWorth(
                                        urls.get(idx),
                                        StartLogic.AUTO_FORMAT,
                                        fmtIdx, formLive(),
                                        allowedFormats()));
                ladder(StartLogic.builtInErrorLabel(what, extra),
                        KIND_ERROR);
            }
            return true;
        });
        mp.setOnBufferingUpdateListener((p, percent) -> {
            builtinBufferPct = percent;
            if (readyOnce && mpBuffering && percent > 0 && percent < 100)
                msg.setText("Buffering… " + percent + "%");
        });
        mp.setOnCompletionListener(p -> {
            builtinHealthy = false; // completed: never hand back
            // PlaybackCompleted: position/duration/start
            // stay valid, mpPrepared stays true.
            if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp) return;
            onEnded(true);
        });
    }

    private void startBuiltIn() {
        builtinHealthy = false; // until openBuiltIn prepares
        if (!surfaceReady) {
            pendingBuiltIn = true;
            if (pendingSurfaceSinceMs == 0)
                pendingSurfaceSinceMs =
                        System.currentTimeMillis();
            return;
        }
        // Direct panel URL on EVERY attempt, no redirect
        // probe: the Range probe armed on a pre-ready
        // error landed on the form-escape retry, so the
        // HLS form that played in the first version was
        // only ever opened through a probe that can
        // consume the 1-connection slot / single-use
        // token, and Built-in played nothing (Ahmed
        // 2026-12-17, still after v0.9.108). Stagefright
        // follows the panel redirect itself on the HLS
        // form; TS direct failing escapes to HLS direct
        // within the same 3 retries.
        openBuiltIn(variant(urls.get(idx), fmtIdx), UAS[uaIdx]);
    }

    /** Start (or reuse) the Built-in proxy session and
     *  return it, null = direct. Split out so the SW
     *  probe path can start banking BEFORE the HW-
     *  decoder hold: the hold allocates/configures up
     *  to 12 decoders off-thread, and while it ran the
     *  upstream was not even open, so with SW the
     *  buffer only started building after the hold +
     *  prepare (Ahmed: long time to build buffer with
     *  SW). Re-entry after the hold reuses this same
     *  session (bank + one upstream kept). */
    private BuiltinProxy.Session startBuiltinProxy(
            String url, String ua) {
        String ext = detectedExt != null
                && !detectedExt.isEmpty()
                ? detectedExt
                : StartLogic.addressExt(url);
        int remuxMode = StartLogic.remuxMode(
                live, quran, ext, vodRemuxArmed);
        boolean transformNeeded =
                manualHoldAudioFfmpeg == 1
                || (manualHoldAudioFfmpeg < 0 && idx >= 0
                    && idx < keys.size()
                    && Learn.learnedFfmpeg(store,
                            keys.get(idx)));
        if (remuxMode == StartLogic.REMUX_NONE
                && StartLogic.builtinDirectFirst(live,
                        quran, ext, transformNeeded,
                        Learn.manualBufferMs(store),
                        directBad)) {
            BuiltinProxy.closeCurrent();
            builtinProxyActive = false;
            remuxActive = false;
            trace("Built-in direct first (plain), ext "
                    + (ext.isEmpty() ? "(none)" : ext));
            return null;
        }
        if (remuxMode == StartLogic.REMUX_NONE
                && !StartLogic.builtinProxyEligible(
                        live, quran, ext)) {
            BuiltinProxy.closeCurrent();
            builtinProxyActive = false;
            remuxActive = false;
            // Reason in trace: "proxy off" alone in a
            // photo cannot tell ext from listen failure.
            if (live && !quran) trace(
                    "Built-in proxy off direct, ext "
                            + (ext.isEmpty() ? "(none)" : ext));
            return null;
        }
        // Remux start offset: resume/seek target queued
        // in pendingSeekMs; 0 = from the start (or a
        // same-offset retry reusing the kept session).
        long wantOffsetMs = remuxMode
                != StartLogic.REMUX_NONE
                && pendingSeekMs > 0 ? pendingSeekMs : 0;
        boolean ffmpeg = manualHoldAudioFfmpeg != 0;
        String ref = StartLogic.refererFor(url);
        // Reuse the kept session when nothing material
        // changed: bank + upstream survive the retry /
        // SW hold, restart is not thin. A session that
        // failed before any client connected (pre-
        // started during SW hold) is returned as-is so
        // MediaPlayer errors into the counted ladder.
        // But a producer-dead session a client already
        // spent is NEVER reused: the retry is counted,
        // so it must reopen the upstream, not serve an
        // empty ring forever (deadForReuse).
        BuiltinProxy.Session proxy =
                BuiltinProxy.current();
        boolean reuse = proxy != null
                && !proxy.closed
                && !proxy.deadForReuse()
                && proxy.upstream.equals(url)
                && proxy.ua.equals(ua)
                && proxy.transformAudio == ffmpeg
                && proxy.key.equals(keys.get(idx))
                && (remuxMode == StartLogic.REMUX_NONE
                        ? proxy.mode
                                == StartLogic.REMUX_NONE
                                && proxy.hls
                                        == ".m3u8"
                                                .equals(ext)
                        : StartLogic.remuxSessionReusable(
                                proxy.mode, remuxMode,
                                proxy.offsetMs,
                                wantOffsetMs)
                                || (wantOffsetMs == 0
                                        && proxy.mode
                                                == remuxMode));
        if (reuse) proxy.setCushion(cushionMs);
        else if (remuxMode != StartLogic.REMUX_NONE)
            proxy = BuiltinProxy.startRemux(url, ua, ref,
                    remuxMode, ffmpeg, cushionMs,
                    streamBitrateBps(), keys.get(idx),
                    wantOffsetMs, getResources()
                            .getDisplayMetrics()
                            .heightPixels);
        else proxy = BuiltinProxy.start(url, ua, ref,
                        ".m3u8".equals(ext), ffmpeg,
                        cushionMs, streamBitrateBps(),
                        keys.get(idx));
        if (proxy == null
                || proxy.localUrl().isEmpty()) {
            builtinProxyActive = false;
            remuxActive = false;
            trace("Built-in proxy off direct, "
                    + "listen failed");
            return null;
        }
        builtinProxyActive = true;
        remuxActive = remuxMode != StartLogic.REMUX_NONE;
        trace("Built-in proxy "
                + (remuxMode == StartLogic.REMUX_DASH
                        ? "DASH remux, "
                        : remuxMode
                                == StartLogic.REMUX_VOD
                                ? "VOD remux, " : "")
                + (reuse ? "reused, bank "
                        + StartLogic.formatSeconds(
                                proxy.aheadMs())
                        + ", " : "on, ")
                + "cushion "
                + StartLogic.formatSeconds(cushionMs)
                + (ffmpeg
                        ? ", transform audio live"
                        : ", platform audio"));
        return proxy;
    }

    private void openBuiltIn(String url, String ua) {
        if (!surfaceReady) {
            pendingBuiltIn = true;
            if (pendingSurfaceSinceMs == 0)
                pendingSurfaceSinceMs =
                        System.currentTimeMillis();
            return;
        }
        // SW probe: hold HW decoders off the main thread
        // BEFORE MediaPlayer allocates, then open. Guard
        // by attempt generation: a zap during the hold
        // releases the probe and never opens stale.
        if (videoSwFallback && !quran
                && !(builtinSwProbeArmed
                        && builtinSwProbeOwnerGen
                                == attemptGen
                        && builtinSwProbeOwnerIdx
                                == idx)) {
            // A zap during a previous hold starts its
            // own probe (old callback is generation-
            // stale and cannot release this one); the
            // old code saw armed=true, skipped SW and
            // prepared HW silently.
            builtinSwProbeArmed = true;
            builtinSwProbeOwnerGen = attemptGen;
            builtinSwProbeOwnerIdx = idx;
            final int gen = attemptGen, at = idx;
            final String u = url, a = ua;
            // Old direct player releases upstream first.
            if (mp != null) try { mp.reset(); }
            catch (Exception ignored) { }
            mpPrepared = false;
            // Bank first, hold second: proxy producer
            // reads/transforms upstream while the HW
            // decoders are being held, so the cushion
            // is already building when MediaPlayer
            // prepares. Re-entry reuses this session.
            startBuiltinProxy(url, ua);
            new Thread(() -> {
                int probeGen = BuiltinSwProbe.hold();
                int held = BuiltinSwProbe.heldCount();
                ui.post(() -> {
                    if (gen != attemptGen || at != idx
                            || gaveUp || isFinishing()
                            || reconnectPending
                            || !builtinSwProbeArmed
                            || builtinSwProbeOwnerGen
                                    != gen
                            || builtinSwProbeOwnerIdx
                                    != at) {
                        BuiltinSwProbe.releaseIf(
                                probeGen);
                        if (builtinSwProbeOwnerGen
                                        == gen
                                && builtinSwProbeOwnerIdx
                                        == at) {
                            builtinSwProbeHeld = 0;
                            builtinSwProbeArmed = false;
                        }
                        // Stale bank must not hold the
                        // one connection; a newer
                        // channel's session (different
                        // key) is never closed here.
                        // Back hand-back: preview owns the
                        // same-key session now; never blind
                        // close it. Only a different-key
                        // stale bank is closed.
                        BuiltinProxy.closeCurrentUnless(
                                idx >= 0
                                        && idx < keys.size()
                                        ? keys.get(idx)
                                        : "");
                        return;
                    }
                    builtinSwProbeHeld = held;
                    trace(StartLogic.builtinSwProbeLabel(
                            true, held, false));
                    openBuiltIn(u, a);
                    if (builtinSwProbeOwnerGen == gen
                            && builtinSwProbeOwnerIdx
                                    == at)
                        builtinSwProbeArmed = false;
                });
            }, "builtin-sw-probe").start();
            return;
        }
        ensureMp();
        mpPrepared = false;
        try {
            mp.reset();
            Ui.configureBuiltIn(this, mp);
            mp.setSurface(surface.getHolder().getSurface());
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", ua);
            String ref = StartLogic.refererFor(url);
            if (!ref.isEmpty()) headers.put("Referer", ref);
            // Live TS/HLS goes through the local proxy:
            // managed buffer (cushion/manual real) +
            // transform audio for AC3/EAC3/DTS/MP2 on
            // the live path, unless Ahmed explicitly
            // picked Platform. One upstream connection,
            // same UA/Referer/form. Proxy listen failure
            // falls back direct on this same attempt;
            // upstream failure errors into the normal
            // counted ladder. On the SW path this reuses
            // the session started before the hold.
            String openUrl = url;
            BuiltinProxy.Session proxy =
                    startBuiltinProxy(url, ua);
            if (proxy != null) {
                openUrl = proxy.localUrl();
                headers.clear();
            }
            mp.setDataSource(this, Uri.parse(openUrl),
                    headers);
            builtinHealthy = true; // preparing
            stampZapPrepare();
            mp.prepareAsync();
        } catch (Throwable t) {
            builtinHealthy = false;
            mpPrepared = false;
            containerBad = !quran && StartLogic.formEscapeWorth(
                    urls.get(idx),
                    StartLogic.AUTO_FORMAT,
                    fmtIdx, formLive(), allowedFormats());
            lastErrorHint = " " + StartLogic.startErrorLabel(t);
            if (StartLogic.fatalStartError(t)) {
                fatalExhausted = true;
                exhausted("Built-in player could not start: "
                        + StartLogic.startErrorLabel(t));
                return;
            }
            ladder("Built-in player could not open the stream", KIND_ERROR);
        }
    }

    private void stopBuiltIn() { stopBuiltIn(false); }

    /** keepProxy: counted retry keeps the proxy session
     *  (ring bank + one upstream) alive through backoff;
     *  startBuiltIn reuses it when form/UA/transform
     *  still match, else start() closes it first.
     *  Final failure closes: connection released. */
    private void stopBuiltIn(boolean keepProxy) {
        if (!keepProxy) {
            BuiltinProxy.closeCurrent();
            builtinProxyActive = false;
            remuxActive = false;
        }
        BuiltinSwProbe.release();
        builtinSwProbeHeld = 0;
        builtinSwProbeArmed = false;
        builtinHealthy = false;
        mpPrepared = false; // reset below: Idle, no state calls
        pendingBuiltIn = false;
        pendingSurfaceSinceMs = 0;
        if (mp == null) return;
        try { mp.setSurface(null); } catch (Exception ignored) { }
        try { mp.reset(); } catch (Exception ignored) { }
    }

    /** Park the Built-in player (decoder freed by reset,
     *  instance pooled for preview/next open; recreating
     *  it hung the main thread in ensureMp). */
    private void releaseBuiltIn() {
        BuiltinProxy.closeCurrent();
        BuiltinSwProbe.release();
        builtinProxyActive = false;
        builtinSwProbeHeld = 0;
        builtinSwProbeArmed = false;
        builtinHealthy = false;
        mpPrepared = false;
        pendingBuiltIn = false;
        pendingSurfaceSinceMs = 0;
        if (mp == null) return;
        Ui.parkBuiltIn(mp);
        mp = null;
    }


    /** Show/hide the one-tap Exo line. Never steals focus:
     *  an OK meant for Pause must not switch player. Remote
     *  Left/Right cycles onto Switch (moveControlFocus). */
    private boolean builtinTransformFlipDone;
    private boolean builtinTransformSilentFlipDone;
    private void showAudioLine(String line) {
        if (line == null || line.length() == 0 || gaveUp) {
            hideAudioLine();
            return;
        }
        // Silent Built-in audio (AC3/EAC3/DTS/MP2):
        // restart SAME Built-in with proxy FFmpeg audio
        // forced, counted in the retry budget. No
        // other player exists to switch to.
        if (live && !quran && !builtinTransformFlipDone
                && manualHoldAudioFfmpeg != 1) {
            builtinTransformFlipDone = true;
            manualHoldAudioFfmpeg = 1;
            swAudio = true;
            trace("silent audio: Built-in transform proxy flip");
            if (claimRetry("silent audio transform")) {
                msg.setText(retryStatusText());
                scheduleRetryStart(true, false);
            }
            return;
        }
        // Silent VOD audio (AC3/EAC3/DTS/Opus in MKV/
        // MP4): arm the remux rescue once, counted,
        // resume at the current position. Direct
        // picture was fine; only the container/audio
        // changes, same Built-in player.
        // Rescue-spent is vodRemuxDone, not flipDone:
        // flipDone can carry from preview with no
        // remux ever armed (v206 MKV photo).
        if (StartLogic.vodSilentRemuxWorth(live, quran,
                vodRemuxDone,
                manualHoldAudioFfmpeg)
                && !remuxActive) {
            builtinTransformFlipDone = true;
            vodRemuxArmed = true;
            vodRemuxDone = true;
            // Remux alone only rewraps the silent codec
            // in TS (v207: audio 0 tracks, platform
            // audio). Transform must decode it to AAC;
            // AAC itself is untouched by transform.
            manualHoldAudioFfmpeg = 1;
            swAudio = true;
            if (pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            trace("silent audio: VOD remux rescue at "
                    + fmtTime(pendingSeekMs));
            if (claimRetry("silent audio remux")) {
                msg.setText(retryStatusText());
                scheduleRetryStart(true, false);
            }
            return;
        }
        hideAudioLine();
    }

    /** One-tap player switch, never auto-switch, never
     *  steals focus (Left/Right cycles onto Switch, OK
     *  presses it; mouse/touch tap it). */
    private void showSwitchLine(String line, String target,
            boolean fromDead) {
        // Built-in alone: no switch target exists.
        // Material fixes (FFmpeg proxy, SW probe, form,
        // UA) run inside Built-in via the ladder.
        hideAudioLine();
    }

    private void hideAudioLine() {
        pendingSwitchLine = null;
        if (audioLine != null) audioLine.setVisibility(View.GONE);
    }

    private void checkBuiltInAudio() {
        // No PCM tap for the platform player, but track format +
        // decoder list (API 26+) and AUDIO_NOT_PLAYING tell us
        // the picture is playing silent (AC3/EAC3/DTS). Show
        // the one-tap line; do NOT ladder/restart the picture.
        if (!Learn.ENGINE_BUILTIN.equals(engine) || gaveUp
                || !StartLogic.builtInStateCallAllowed(mpPrepared)) {
            hideAudioLine();
            return;
        }
        BuiltinProxy.Session proxy =
                BuiltinProxy.current();
        if (builtinProxyActive && proxy != null
                && proxy.transformActive) {
            hideAudioLine();
            return;
        }
        String line = Ui.builtInAudioNeedsIjk(mp);
        // MKV unknown audio (v205 still silent, 804 may
        // never arrive): remux once at position via the
        // silent-audio path. Rendered+playing only, so a
        // late track format can still name the codec.
        if (line != null && line.length() == 0
                && renderedFrame && !userPaused
                && !reconnectPending
                && StartLogic.mkvUnknownAudioRemuxWorth(
                        live, quran, detectedExt, audioMime,
                        remuxActive, vodRemuxDone)) {
            // Arm DIRECTLY, not via showAudioLine: v206
            // photo traced rescue yet stayed direct,
            // attempts 1, reconnects 0. showAudioLine
            // hidden gates (flipDone carried from
            // preview / manualHold=0 Platform) silently
            // blocked the arm. Unknown-audio MKV is
            // silent evidence; remux preserves AAC and
            // transforms AC3/DTS, so no sound is lost.
            builtinTransformFlipDone = true;
            vodRemuxArmed = true;
            vodRemuxDone = true;
            // Remux alone only rewraps the silent codec
            // in TS (v207: audio 0 tracks, platform
            // audio). Transform must decode it to AAC;
            // AAC itself is untouched by transform.
            manualHoldAudioFfmpeg = 1;
            swAudio = true;
            if (pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            trace("mkv unknown audio: remux rescue at "
                    + fmtTime(pendingSeekMs));
            if (claimRetry("mkv unknown audio remux")) {
                msg.setText(retryStatusText());
                scheduleRetryStart(true, false);
            } else {
                vodRemuxArmed = false;
                trace("mkv remux rescue: retry not claimed");
            }
            return;
        }
        if (line == null) { // no audio track: Exo cannot help
            hideAudioLine();
            msg.setText("This stream carries no audio track.");
        } else if (line.length() == 0 && rebufferSwitchShown) {
            // Audio fine: keep the rebuffer switch line up,
            // a metadata update must not hide it.
        } else showAudioLine(line);
    }

    /** Built-in exposes no decoder callback; resolve the
     *  platform decoder the selected tracks map to (API 26+
     *  track format + MediaCodecList), so info shows actual
     *  audio/video decoder + hardware/software like Exo. */
    private void refreshBuiltInDecoders() {
        if (mp == null || !Learn.ENGINE_BUILTIN.equals(engine)
                || !mpPrepared) return;
        // Proxy knows the audio codec even when Built-in
        // reports no track format (his box: Audio —).
        try {
            BuiltinProxy.Session proxy = builtinProxyActive
                    ? BuiltinProxy.current() : null;
            if (proxy != null && proxy.audioCodec.length() > 0
                    && audioMime.length() == 0)
                audioMime = proxy.audioCodec;
        } catch (Throwable ignored) { }
        if (android.os.Build.VERSION.SDK_INT < 26) {
            updateInfoLine();
            return;
        }
        // Per-call guards: one throwing platform call
        // (getSelectedTrack/getFormat on vendor boxes)
        // must not blank both V and A labels.
        int selV = -1, selA = -1;
        try {
            selV = mp.getSelectedTrack(
                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO);
        } catch (Throwable ignored) { }
        try {
            selA = mp.getSelectedTrack(
                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
        } catch (Throwable ignored) { }
        android.media.MediaCodecList codecs = null;
        try {
            if (codecListCache == null) codecListCache =
                    new android.media.MediaCodecList(
                            android.media.MediaCodecList.REGULAR_CODECS);
            codecs = codecListCache;
        } catch (Throwable ignored) { }
        MediaPlayer.TrackInfo[] infos = null;
        try { infos = mp.getTrackInfo(); }
        catch (Throwable ignored) { }
        if (infos != null) for (int i = 0; i < infos.length; i++) {
            try {
                int t = infos[i].getTrackType();
                boolean video = t
                        == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO;
                boolean audio = t
                        == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO;
                if (!video && !audio) continue;
                if (video && selV >= 0 && i != selV) continue;
                if (audio && selA >= 0 && i != selA) continue;
                android.media.MediaFormat f = infos[i].getFormat();
                if (f == null) continue;
                String mime = null;
                try {
                    mime = f.getString(
                            android.media.MediaFormat.KEY_MIME);
                } catch (Throwable ignored) { }
                String dec = null;
                if (codecs != null) try {
                    dec = codecs.findDecoderForFormat(f);
                } catch (Throwable ignored) { }
                if (dec == null && codecs != null
                        && mime != null) try {
                    // Full track format (profile/level/csds)
                    // can make findDecoderForFormat return
                    // null on vendor boxes; mime-only retry.
                    android.media.MediaFormat mf =
                            new android.media.MediaFormat();
                    mf.setString(android.media.MediaFormat
                            .KEY_MIME, mime);
                    dec = codecs.findDecoderForFormat(mf);
                } catch (Throwable ignored) { }
                if (video) {
                    // AFR fps truth: selected video track
                    // format frame rate (API 26+ format).
                    // KEY_FRAME_RATE may be int or float.
                    float fps = 0;
                    try {
                        if (f.containsKey(android.media
                                .MediaFormat.KEY_FRAME_RATE))
                            fps = f.getFloat(android.media
                                    .MediaFormat.KEY_FRAME_RATE);
                    } catch (Throwable ignored) { }
                    if (fps <= 0) try {
                        if (f.containsKey(android.media
                                .MediaFormat.KEY_FRAME_RATE))
                            fps = f.getInteger(android.media
                                    .MediaFormat.KEY_FRAME_RATE);
                    } catch (Throwable ignored) { }
                    fps = StartLogic.saneFps(fps);
                    if (fps > 0 && fps != videoFps) {
                        videoFps = fps;
                        if (videoW > 0 && videoH > 0)
                            matchDisplayMode(true);
                    }
                }
                if (video && dec != null) videoDecoder = dec;
                if (audio) {
                    if (mime != null) audioMime = mime;
                    if (dec != null) audioDecoder = dec;
                }
            } catch (Throwable ignored) { }
        }
        updateInfoLine();
    }

    private boolean builtInHasVideo() {
        if (videoW > 0) return true;
        if (!mpPrepared || mp == null) return false;
        try {
            for (MediaPlayer.TrackInfo t : mp.getTrackInfo())
                if (t.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                    return true;
        } catch (Exception ignored) { }
        return false;
    }

    private void selectLearnedBuiltInTracks() {
        selectLearnedBuiltInTracks(false);
    }

    /** selectVideo only from onPrepared before start; carry
     *  adopt of a playing player passes false (old Android
     *  cannot report the selected track, re-selecting the
     *  playing video reconfigures its decoder). */
    private void selectLearnedBuiltInTracks(boolean selectVideo) {
        Ui.selectBuiltInTracks(mp, curAudioLang, curTextLang,
                selectVideo);
        refreshBuiltInDecoders();
    }

    // ------------------------------------------------------------------
    // URL forms
    // ------------------------------------------------------------------
    /**
     * One List type for Live, Movies and Series (Ahmed:
     * use for all): live starts on the preferred form;
     * movies/series start on the ORIGINAL container, list
     * type orders only the retry forms. Quran: as given.
     */
    /** Form family: catch-up archive is live-family even
     *  though it plays seekable with live=false. */
    private boolean formLive() {
        return StartLogic.formLive(live,
                idx >= 0 && idx < urls.size() ? urls.get(idx) : null);
    }

    /** Catch-up archive: live-family form, seekable
     *  live=false. Intermediate timeouts (StartLogic
     *  catchup overloads): start 8s/5s, connect 5s, read 12s,
     *  between live and VOD. */
    private boolean isCatchup() {
        return !live && !quran && formLive();
    }

    /** Referer origin of the URL this attempt actually
     *  opens (form variant / alt Quran link), not the raw
     *  list address: a variant on another origin must not
     *  send the list origin, and the fingerprint compares
     *  this origin only. */
    private String currentReferer() {
        try {
            return urls == null || idx < 0 || idx >= urls.size()
                    ? "" : StartLogic.refererFor(currentUrl());
        } catch (Exception e) { return ""; }
    }

    private String variant(String url, int fmt) {
        if (quran) return url;
        return StartLogic.streamVariant(url,
                StartLogic.AUTO_FORMAT, fmt,
                StartLogic.formLive(live, url), allowedFormats());
    }

    /** URL for this attempt: alternate-quality Quran link once the
     *  runtime recovery asks for it, else the normal variant. */
    private String currentUrl() {
        if (altUrlDone && altUrls != null && idx < altUrls.size()
                && StartLogic.playableAudioUrl(altUrls.get(idx))
                && !altUrls.get(idx).equals(urls.get(idx)))
            return altUrls.get(idx);
        return variant(urls.get(idx), fmtIdx);
    }

    private boolean hasAltUrl() {
        return altUrls != null && idx >= 0 && idx < altUrls.size()
                && StartLogic.playableAudioUrl(altUrls.get(idx))
                && !altUrls.get(idx).equals(urls.get(idx));
    }

    private String formLabel() {
        return StartLogic.formLabelForUrl(
                variant(urls.get(idx), fmtIdx));
    }

    /** Persistent error log entry (Settings > Error log):
     *  what failed, on which player/form/attempt, full cause.
     *  Title + server label only -- never URL or login. */
    private void logError(String category, String why) {
        try {
            String type = quran ? (live ? "Quran radio" : "Quran")
                    : contentKind == 0 ? "Live"
                    : contentKind == 1 ? "Movie"
                    : contentKind == 2 ? "Series" : "Video";
            String server = servers != null && idx < servers.size()
                    && servers.get(idx) != null
                    ? servers.get(idx) : "";
            StringBuilder sb = new StringBuilder();
            sb.append(names != null && idx < names.size()
                    ? names.get(idx) : "?");
            sb.append("\n").append(type)
              .append(" · player ").append(engine)
              .append(" \u00b7 format ")
              .append(quran ? "as given" : listTypeLabel()
                        + (StartLogic.serverFormatsLabel(
                                allowedFormats()).isEmpty() ? ""
                                : " \u00b7 server formats "
                                + StartLogic.serverFormatsLabel(
                                        allowedFormats())))
              .append(" · stream ").append(formLabel())
              .append(StartLogic.detectedLabel(detectedExt,
                      detectedSource).isEmpty() ? ""
                      : " · " + StartLogic.detectedLabel(
                              detectedExt, detectedSource));
            if (!server.isEmpty())
                sb.append(" · server ").append(server);
            sb.append(" \u00b7 buffer ")
              .append(StartLogic.bufferLabel(
                      store.playerSetting("Built-in", "buffer_cushion_ms", ""),
                      cushionMs));
            {
                long bAhead = realAheadMs();
                sb.append("\nbuffer ahead "
                        + (bAhead >= 0 ? StartLogic
                                .formatSeconds(bAhead)
                                + " real" : "unknown")
                        + " platform"
                        + (builtinBufferPct >= 0
                                ? " " + builtinBufferPct + "%" : "")
                        + " \u00b7 rebuffers ")
                  .append(traceRebufferCount).append(" (")
                  .append(StartLogic.formatSeconds(
                          rebufferTotalNowMs()))
                  .append(") \u00b7 dropped ")
                  .append(droppedFramesTotal);
            }
            if (ptTest())
                sb.append("\nTest: ").append(StartLogic
                        .playerTestLabel(pt()));
            sb.append("\n").append(zapLabelNow());
            sb.append("\n").append(summaryLineNow());
            sb.append("\n").append(connectionsLineNow());
            String transformMissing =
                    transformMissingLineNow();
            if (!transformMissing.isEmpty())
                sb.append("\n").append(transformMissing);
            sb.append("\n").append(traceText());
            sb.append("\nattempt ").append(attemptsThisItem)
              .append(" · retries used ").append(reconnects)
              .append(retryForever() ? " (worked before: no cap)"
                      : "/" + StartLogic.playerTestMaxReconnects(pt()))
              .append(" · ready ").append(readyOnce)
              .append(" · picture ").append(renderedFrame)
              .append(" · position ").append(fmtTime(curPosMs()));
            long dur = durMs();
            if (dur > 0) sb.append(" / ").append(fmtTime(dur));
            if (videoW > 0)
                sb.append(" · ").append(videoW).append('x')
                  .append(videoH);
            if (videoDecoder.length() > 0)
                sb.append("\nV decoder ").append(videoDecoder);
            if (audioDecoder.length() > 0
                    || audioMime.length() > 0)
                sb.append("\nA decoder ").append(audioDecoder)
                  .append(" · ").append(audioMime);
            if (lastHttpCode > 0)
                sb.append("\nHTTP ").append(lastHttpCode);
            sb.append("\n").append(why == null ? "" : why);
            if (lastErrorHint != null
                    && lastErrorHint.trim().length() > 0
                    && (why == null
                        || !why.contains(lastErrorHint.trim())))
                sb.append("\ncause:").append(lastErrorHint);
            BugReport.error(category, sb.toString());
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------
    // Fallback ladder — same engine always, five retries,
    // then forever on a worked-before live channel
    // ------------------------------------------------------------------
    private boolean retryForever() {
        if (autoTestActive) return false; // 5 tries/option
        // Real live only: catch-up/timeshift (formLive
        // true, live false) gets five, like Movies/Series/
        // Quran. Worked proof only, never ready/rendered.
        return !StartLogic.fatalStops(fatalExhausted, true)
                && StartLogic.playerTestRetryForever(pt(),
                        StartLogic.retryForever(live, quran,
                                workedThisOpen));
    }

    private String retryStatusText() {
        return StartLogic.retryStatus(
                StartLogic.startProven(readyOnce,
                        renderedFrame || firstFrameMs >= 0),
                reconnects,
                retryForever(),
                StartLogic.playerTestMaxReconnects(pt()));
    }

    /** Claim one retry for a ladder restart. False = five
     *  spent on a never-played item (error shown) or paused. */
    private boolean claimRetry(String why) {
        if (userPaused) { rollbackLadderForm(); return false; }
        if (autoTestActive && !StartLogic
                .autoReconnectAllowed(attemptsThisItem)) {
            rollbackLadderForm();
            exhausted(why);
            return false;
        }
        if (!StartLogic.playerTestShouldReconnect(pt(),
                reconnects, userPaused, gaveUp,
                retryForever())) {
            rollbackLadderForm();
            exhausted(why);
            return false;
        }
        reconnects++;
        ladderSnapValid = false; // claimed: form mutation stands
        return true;
    }

    /** Form mutations before the claim (manifest consume,
     *  nextFmt, revert-for-UA) roll back when no retry is
     *  claimed, so dead/manual restart is not left on a
     *  rescue form that never got its retry. */
    private void rollbackLadderForm() {
        if (!ladderSnapValid) return;
        ladderSnapValid = false;
        fmtIdx = ladderSnapFmt;
        System.arraycopy(ladderSnapTried, 0, fmtTried, 0,
                fmtTried.length);
        manifestMalformed = ladderSnapManifest;
        containerBad = ladderSnapContainer;
    }

    /** Every counted retry waits its backoff before restarting:
     *  instant form/UA restarts hit a server still holding the
     *  old connection slot, refused again in <1s, and burned
     *  all 3 retries looking like it never tried. HTTP/auth
     *  retries also stop the player first to release the slot.
     *  reconnectPending blocks duplicate error/watchdog claims
     *  for the same failure while waiting. */
    private void scheduleRetryStart(boolean releaseConnection) {
        renderedFrame = false;
        showStaleCover(); // backoff never shows old frame
        scheduleRetryStart(releaseConnection, true);
    }

    /** networkRetry=false for material changes that are not
     *  a network/HTTP refusal (decoder/sink/safe/silent/
     *  runtime steps): they must not inherit lastHttpCode's
     *  auth/limit slot-release delay from an earlier error
     *  in the incident. Form/UA/reconnect/stall/ended keep
     *  it: they re-hit the same server slot. */
    /** Held test material (custom picks, hardware_only,
     *  platform_only) is reverted here, the one funnel
     *  every ladder restart passes: a ladder step that
     *  flipped a held field spends its retry reconnecting
     *  the held material, never the flipped one. Platform
     *  audio may flip only for encoded AC3/EAC3/DTS. */
    private void enforceTestHolds() {
        if (manualHoldVideoSw >= 0 && !quran)
            videoSwFallback = manualHoldVideoSw == 1;
        if (manualHoldAudioFfmpeg >= 0
                && Learn.ENGINE_EXO.equals(engine))
            swAudio = manualHoldAudioFfmpeg == 1;
        if (!ptTest()) return;
        boolean changed = false;
        int holdPlain = StartLogic.playerTestHoldPlain(pt());
        if (holdPlain >= 0 && !quran
                && safePlayer != (holdPlain == 1)) {
            safePlayer = holdPlain == 1;
            changed = true;
        }
        int holdVideo = StartLogic.playerTestHoldVideoSw(pt());
        if (manualHoldVideoSw >= 0) holdVideo = -1;
        if (holdVideo >= 0 && !quran
                && videoSwFallback != (holdVideo == 1)) {
            videoSwFallback = holdVideo == 1;
            changed = true;
        }
        int holdAudio = StartLogic
                .playerTestHoldAudioFfmpeg(pt());
        if (manualHoldAudioFfmpeg >= 0) holdAudio = -1;
        if (holdAudio >= 0 && !StartLogic
                .playerTestAudioHoldAllows(pt(), swAudio,
                        audioMime, audioDecoder)) {
            swAudio = holdAudio == 1;
            changed = true;
        }
        String holdExt = StartLogic
                .playerTestHoldFormatExt(pt());
        if (!holdExt.isEmpty() && !quran) {
            int k = StartLogic.fmtForExt(
                    StartLogic.AUTO_FORMAT, holdExt,
                    formLive(), allowedFormats());
            if (k >= 0 && k != fmtIdx) {
                fmtIdx = k;
                refreshDetectedFromFmt();
                changed = true;
            }
        }
        if (changed) trace("test hold: ladder flip reverted");
    }

    private void scheduleRetryStart(boolean releaseConnection,
            boolean networkRetry) {
        enforceTestHolds();
        if (StartLogic.freshBuiltInOnRetry(
                Learn.ENGINE_BUILTIN.equals(engine), true))
            builtinFreshNext = true;
        if (releaseConnection) {
            playerCleared = true;
            stopBuiltIn(true);
        }
        long delay = StartLogic.playerTestRetryDelayMs(pt(),
                reconnects, StartLogic.retryDelayMs(
                        networkRetry ? lastHttpCode : 0,
                        reconnects, System.nanoTime(),
                        networkRetry
                                && Learn.ENGINE_BUILTIN
                                        .equals(engine)
                                && formLive() && !quran
                                && !readyOnce));
        reconnectPending = true;
        pausedRetryRemainingMs = -1;
        reconnectDeadlineMs =
                System.currentTimeMillis() + delay;
        msg.setText(retryStatusText());
        postRetryRunnable(delay);
    }

    /** Post the counted-retry restart. Backgrounded or
     *  user-paused at fire time: stay pending with the
     *  deadline intact, resume reschedules the remainder
     *  (retrying in background / restarting immediate on
     *  resume both broke the exact wait). */
    private void postRetryRunnable(long delayMs) {
        if (retryRunnable != null)
            ui.removeCallbacks(retryRunnable);
        final int gen = attemptGen, at = idx;
        retryRunnable = () -> {
            if (gen != attemptGen || at != idx) return;
            if (gaveUp) {
                reconnectPending = false;
                reconnectDeadlineMs = 0;
                return;
            }
            if (!resumed || userPaused) return; // resume reposts
            reconnectDeadlineMs = 0;
            startEngine();
        };
        ui.postDelayed(retryRunnable, Math.max(0, delayMs));
    }

    /** Resume (lifecycle or unpause) during backoff:
     *  wait the FULL remaining time, count and try-N
     *  status preserved; elapsed remainder starts now. */
    private void rescheduleRetryRemaining() {
        if (!reconnectPending) return;
        msg.setText(retryStatusText());
        // Frozen remainder wins: background/pause time
        // must not consume the exact wait.
        long remain = pausedRetryRemainingMs >= 0
                ? pausedRetryRemainingMs
                : StartLogic.remainingRetryMs(
                        reconnectDeadlineMs,
                        System.currentTimeMillis());
        pausedRetryRemainingMs = -1;
        reconnectDeadlineMs =
                System.currentTimeMillis() + remain;
        if (remain <= 0) {
            reconnectDeadlineMs = 0;
            startEngine();
        } else postRetryRunnable(remain);
    }

    /** Old-default (v0.9.110/v0.9.120) ladder
     *  approximation: retry / form / UA / decoder / safe
     *  only, inside 3 retries with the old waits (see
     *  StartLogic). Sequence: silent-audio decoder flip,
     *  stall cushion-grow reconnect, proven-playing
     *  reconnect, form escape, UA rotation
     *  own>ExoPlayer>VLC>Mozilla, then plain+software
     *  decoder with platform audio. No learning (Learn
     *  gate), no forever, Apply ignored at start. */
    private void oldDefaultLadder(String why, int kind) {
        if (kind == KIND_SILENT
                && Learn.ENGINE_EXO.equals(engine)) {
            String eff = StartLogic.effectiveAudioMime(
                    audioMime, audioDecoder);
            if (swAudio && !safePlayer
                    && StartLogic.encodedAudioMime(eff)) {
                reconnect(why); // FFmpeg is the only decoder
                return;
            }
            if (!claimRetry(why)) return;
            if (safePlayer) {
                // Plain is platform-only in the old
                // defaults: silent there exits to full
                // FFmpeg, the one audio step left.
                safePlayer = false;
                swAudio = true;
            } else swAudio = !swAudio;
            silentFlipDone = true;
            runtimeFlipDone = true;
            msg.setText(retryStatusText());
            scheduleRetryStart(false);
            return;
        }
        if (kind == KIND_STALL) {
            stallCount++;
            if (Learn.manualBufferMs(store) <= 0
                    && StartLogic.cushionGrowAllowed(
                            bufferedAheadMs())) {
                cushionMs = StartLogic
                        .growCushionOnStall(cushionMs);
                cushionGrown = true;
            }
            applyCushion(true); // persist gated in test
            reconnect(why);
            return;
        }
        if (StartLogic.startProven(readyOnce, renderedFrame)
                && reconnects == 0 && lastHttpCode == 0
                && (kind == KIND_ENDED
                    || kind == KIND_ERROR)) {
            reconnect(shortWhy(why));
            return;
        }
        boolean provenHang = StartLogic
                .rendererHangLabel(why);
        boolean rescue = !provenHang && (containerBad
                || StartLogic.authFormEscape(lastHttpCode,
                        uaRotations, StartLogic
                                .startProven(readyOnce,
                                        renderedFrame))
                || (lastHttpCode == 404 && !quran
                    && StartLogic.formEscapeWorth(urls.get(idx),
                            StartLogic.AUTO_FORMAT,
                            fmtIdx, formLive(),
                            allowedFormats())));
        containerBad = false;
        boolean skipForm = consumeManifestMalformed();
        // HTTP auth/limit: UA first, form flip is wasted.
        if (!provenHang
                && StartLogic.httpAuthOrLimit(lastHttpCode)
                && uaRotations == 0
                && StartLogic.startProven(readyOnce,
                        renderedFrame)
                && oldUaStep(why)) return;
        if (!provenHang && !quran && !skipForm
                && (reconnects == 0 || rescue)
                && StartLogic.materialFormFlipAllowed(
                        pinnedFmt, fmtIdx, rescue)
                && nextFmt(rescue)) {
            if (!claimRetry(why)) return;
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true);
            return;
        }
        if (!provenHang && uaRotations == 0
                && oldUaStep(why)) return;
        // Decoder/safe: plain player, software video
        // where the setting allows, platform audio.
        if (Learn.ENGINE_EXO.equals(engine) && !quran
                && !safePlayer) {
            if (!claimRetry(why)) return;
            safePlayer = true;
            safePlayerDone = true;
            silentFlipDone = true;
            runtimeFlipDone = true;
            tunnelingOff = true;
            passthroughOff = true;
            swAudio = false; // plain platform
            if (!videoSwFallback && StartLogic
                    .videoSwFlipAllowed(store.playerSetting("Built-in", "video_decoder", "Auto")))
                videoSwFallback = true;
            msg.setText(retryStatusText());
            scheduleRetryStart(false);
            return;
        }
        if (oldUaStep(why)) return;
        reconnect(shortWhy(why));
    }

    /** One old-default UA rotation retry. */
    private boolean oldUaStep(String why) {
        if (uaRotations >= StartLogic
                .playerTestMaxUaRotations(pt()))
            return false;
        if (!claimRetry(why)) return true; // dead shown
        uaRotations++;
        uaIdx = StartLogic.playerTestNextUaIndex(pt(),
                uaIdx);
        if (!live && pendingSeekMs == 0)
            pendingSeekMs = curPosMs();
        msg.setText(retryStatusText());
        scheduleRetryStart(true);
        return true;
    }

    private void ladder(String why, int kind) {
        if (gaveUp || reconnectPending) return;
        if (userPaused && why != null && why.contains(
                "decoder cannot keep up")) {
            dropLadderPending = true; // resume refires
            return;
        }
        long now = System.currentTimeMillis();
        // Throttle keyed to this attempt: a zap/manual
        // restart (new attemptGen, reset in resetOpenState)
        // never inherits the previous item's throttle, and
        // its first failure is not delayed/dropped by it.
        if (lastLadderGen == attemptGen
                && now - lastLadderAt
                        < StartLogic.LADDER_THROTTLE_MS) {
            // Never drop silently: retry after the window,
            // unless paused / a retry is already pending /
            // the attempt moved on by then.
            final int g = attemptGen, at = idx;
            ui.postDelayed(() -> {
                if (g != attemptGen || at != idx) return;
                if (userPaused) {
                    // Pause inside the throttle window must
                    // not lose a claimed dropped ladder
                    // (dropLadderDone already set): pending
                    // stays, resume refires it.
                    if (why != null && why.contains(
                            "decoder cannot keep up"))
                        dropLadderPending = true;
                    return;
                }
                if (!gaveUp && !reconnectPending)
                    ladder(why, kind);
            }, StartLogic.LADDER_THROTTLE_MS + 50);
            return;
        }
        lastLadderAt = now;
        lastLadderGen = attemptGen;
        // Direct attempt failed: next attempt is the
        // proxy rescue (bank/transform/reconnect),
        // never direct again on this item.
        if (live && !quran && !builtinProxyActive)
            directBad = true;
        ladderSnapFmt = fmtIdx;
        System.arraycopy(fmtTried, 0, ladderSnapTried, 0,
                fmtTried.length);
        ladderSnapManifest = manifestMalformed;
        ladderSnapContainer = containerBad;
        ladderSnapValid = true;
        String cleanWhy = why == null ? "" : why;
        dropLadderPending = false; // this ladder is firing
        if (!cleanWhy.contains("decoder cannot keep up")) {
            // Stale suspect never flips later, but SW
            // already proved it cannot keep up: unlearn
            // it even though another failure claimed this
            // retry, or the next open starts dropping.
            if (swDropSuspect)
                Learn.forgetVideoSw(store, keys.get(idx));
            swDropSuspect = false;
        }
        // Episode ends at the ladder decision: closing it
        // only in startEngineInner counted the retry
        // backoff wait as rebuffer time in the trace.
        traceRebufferEnd();
        // Proxy upstream HTTP refusal (403 slot/UA,
        // 404 form) was recorded in the session but
        // nobody read it: lastHttpCode stayed 0, the
        // auth/limit ladder branches never fired and
        // Info showed no cause. Adopt it here, the
        // one funnel every failure passes.
        if (lastHttpCode == 0) {
            BuiltinProxy.Session ps =
                    BuiltinProxy.current();
            if (ps != null && idx >= 0
                    && idx < keys.size()
                    && keys.get(idx).equals(ps.key)
                    && ps.lastUpstreamHttpStatus >= 400)
                lastHttpCode =
                        ps.lastUpstreamHttpStatus;
        }
        failureLogged = false;
        if (StartLogic.retryTraceDue(reconnects,
                retryForever()))
            trace((kind == KIND_STALL ? "stall" : "error")
                    + ": " + shortWhy(cleanWhy)
                    + (lastHttpCode > 0
                            ? " HTTP " + lastHttpCode : ""));
        if (StartLogic.retryLogDue(reconnects, retryForever())) {
            failureLogged = true;
            logError(kind == KIND_STALL ? "Playback stall"
                    : kind == KIND_SILENT ? "No sound"
                    : kind == KIND_NOPICTURE ? "No picture"
                    : kind == KIND_ENDED ? "Stream ended early"
                    : kind == KIND_RUNTIME
                            ? "Player internal error"
                    : "Playback error", cleanWhy);
        }
        // Player test ladder gates, before any material
        // mutation below: freeze / ladder=off reconnects
        // the SAME material (form/UA/decoder/plain/audio/
        // cushion unchanged) inside the normal budget;
        // old-default presets run the old approximation
        // (form/UA/decoder/safe only, 3 retries), never
        // the current material matrix/green/frozen/
        // dropped/sound-only extra steps.
        if (ptTest() && !StartLogic.playerTestLadderOn(pt())) {
            reconnect(cleanWhy);
            return;
        }
        if (StartLogic.playerTestOldDefault(pt())) {
            oldDefaultLadder(cleanWhy, kind);
            return;
        }
        // No-picture: never cut before the full five
        // (shouldExhaustNoPicture requires the count
        // spent); slow black attempts still get every
        // retry, worked-before live retries forever.
        if (!retryForever() && !quran && !renderedFrame
                && firstFrameMs < 0
                && (kind == KIND_NOPICTURE
                    || kind == KIND_ERROR)
                && StartLogic.shouldExhaustNoPicture(
                        zapElapsedMs(), false, reconnects,
                        live, quran)) {
            exhausted(cleanWhy);
            return;
        }
        // Manifest malformed: this form is proven bad. Mark
        // it, revert to the original form, and do not spend
        // this retry on another form flip (UA/reconnect on
        // the reverted form is the material change).
        boolean skipForm = consumeManifestMalformed();
        // Proven-bad form: container parsing failure, Built-in
        // -38 on a forced form, or HTTP 404 on a forced form
        // (panel does not serve that form). Escape it even
        // under an "only" list type, before UA rotation --
        // series .ts dead after 3 retries, UA name changes on
        // the same dead form (Ahmed video 2026-12-16).
        boolean rescueForm = containerBad
                || (lastHttpCode == 404 && !quran
                    && StartLogic.formEscapeWorth(urls.get(idx),
                            StartLogic.AUTO_FORMAT,
                            fmtIdx, formLive(), allowedFormats()));
        boolean containerWasBad = containerBad;
        containerBad = false;
        // Remux itself failed before a frame (extractor
        // cannot demux / DASH init unusable): disarm so
        // the ladder below goes back to direct forms/
        // UA instead of looping the same remux. DASH
        // re-enters remux by ext; counted retries bound
        // it. A stall after rendering keeps remux (same
        // offset session reuse rides the bank).
        if (remuxActive && !renderedFrame
                && (kind == KIND_ERROR
                        || kind == KIND_NOPICTURE)) {
            vodRemuxArmed = false;
            remuxActive = false;
        }
        // Container/no-picture VOD: the original
        // container is the dead material. Arm remux
        // once, counted, at the current position,
        // before form/UA repeats on the same bytes.
        if (!remuxActive && fmtIdx == 0 && StartLogic
                .vodContainerRemuxWorth(live, quran,
                        vodRemuxDone, containerWasBad,
                        kind == KIND_NOPICTURE)) {
            if (!claimRetry(cleanWhy)) return;
            vodRemuxArmed = true;
            vodRemuxDone = true;
            // Remux alone only rewraps the silent codec
            // in TS (v207: audio 0 tracks, platform
            // audio). Transform must decode it to AAC;
            // AAC itself is untouched by transform.
            manualHoldAudioFfmpeg = 1;
            swAudio = true;
            if (pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            trace("container rescue: VOD remux at "
                    + fmtTime(pendingSeekMs));
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }

        // Dropped-frame recovery FIRST, before frozen-form/
        // audio-rescue/tunneling: photo 2026-12-30 22:52
        // HW dropped 50 -> SW dropped 938 -> HW again,
        // plain/safe never reached, other apps played.
        // Auto HW -> SW once (video suspect branch below);
        // SW/explicit drops -> plain/safe player directly
        // (platform audio, sync queueing, DefaultLoadControl,
        // no FFmpeg/tee/normalize, Auto cushion capped);
        // safe drops -> form escape, never decoder flip back.
        // Counts in exactly 3, never auto-switch engine.
        boolean droppedLabel = cleanWhy.contains(
                "decoder cannot keep up");
        // Actual material, not labels: mime from the
        // decoder name when tracks have not landed it
        // (unknown mime repeated HW+platform MP3), video
        // SW/HW from the decoder actually running.
        String effAudioMime = StartLogic
                .effectiveAudioMime(audioMime, audioDecoder);
        boolean actualVideoSw = StartLogic.actualVideoSw(
                videoDecoder, videoSwFallback);
        boolean materialLabel = !droppedLabel
                && StartLogic.videoMaterialLabel(cleanWhy)
                && StartLogic.rendererHangLabel(cleanWhy);
        // Alt engines (Exo2/IJK): decoder init
        // failed on HLS and TS with UA rotation between,
        // same OMX every time. Flip HW<->SW once inside
        // the budget, same engine/form/UA; never form/UA
        // on identical material. Explicit pick / held
        // test video untouched (StartLogic gate).
        if (!quran && StartLogic.altDecoderFlip(engine,
                cleanWhy, altDecoderFlipDone,
                store.playerSetting("Built-in", "video_decoder", "Auto"),
                manualHoldVideoSw >= 0
                        ? manualHoldVideoSw
                        : StartLogic
                                .playerTestHoldVideoSw(
                                        pt()))) {
            if (!claimRetry(cleanWhy)) return;
            altDecoderFlipDone = true;
            videoSwFallback = !videoSwFallback;
            // One IJK: HW/SW is the flag only.
            if (videoSwFallback)
                videoDecoderSuspect = true;
            else Learn.forgetVideoSw(store, keys.get(idx));
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        if (!quran && StartLogic.altEngine(engine)
                && (StartLogic.decodingFailedLabel(cleanWhy)
                    || StartLogic.greenPictureLabel(
                            cleanWhy))) {
            // Flip spent / explicit pick: reconnect same
            // material under the retry policy, no UA/form.
            reconnect(cleanWhy);
            return;
        }
        // Decoding failure: monotonic material matrix from
        // ACTUAL decoder state, before suspect-keyed
        // branches. Suspect cleared by an earlier rescue
        // step / SW requested but HW running / flip already
        // spent all fell through to form/UA rotation on
        // identical HW + platform MP3 (photo 02:41,
        // attempts 3-5 UA VLC/Dalvik/Smarters, same
        // material). Matrix exhausted: reconnect same
        // material under the retry policy, never UA.
        if (!quran && Learn.ENGINE_EXO.equals(engine)
                && (StartLogic.decodingFailedLabel(cleanWhy)
                    || StartLogic.greenPictureLabel(
                            cleanWhy))) {
            boolean flipAvailable = StartLogic.hangAudioFlip(
                    effAudioMime, false, audioDecoder);
            int decodeStep = StartLogic.greenPictureLabel(
                    cleanWhy)
                    ? StartLogic.greenMatrixStep(
                            actualVideoSw, mpegFlipDone,
                            audioFlipBackDone,
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto"),
                            flipAvailable)
                    : StartLogic.decodingMatrixStep(
                            safePlayer, actualVideoSw,
                            mpegFlipDone, audioFlipBackDone,
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto"),
                            flipAvailable);
            if (decodeStep == StartLogic.DECODE_STEP_NONE) {
                reconnect(cleanWhy);
                return;
            }
            if (!claimRetry(cleanWhy)) return;
            if (decodeStep
                    == StartLogic.DECODE_STEP_FLIP_AUDIO) {
                mpegFlipDone = true;
                swAudio = StartLogic.audioFlipToSwAudio(
                        audioDecoder, effAudioMime, swAudio);
            } else if (decodeStep
                    == StartLogic.DECODE_STEP_FLIP_BACK) {
                audioFlipBackDone = true;
                swAudio = StartLogic.audioFlipToSwAudio(
                        audioDecoder, effAudioMime, swAudio);
            } else {
                // Plain same / video change: same actual
                // audio clock, one variable at a time.
                swAudio = StartLogic.actualSwAudio(
                        audioDecoder, swAudio);
                if (!flipAvailable
                        && decodeStep != StartLogic
                                .DECODE_STEP_PLAIN_SAME)
                    mpegFlipDone = true; // no ping-pong
            }
            if (decodeStep == StartLogic.DECODE_STEP_PLAIN_SW)
                videoSwFallback = true;
            else if (decodeStep
                    == StartLogic.DECODE_STEP_PLAIN_HW) {
                videoSwFallback = false;
                Learn.forgetVideoSw(store, keys.get(idx));
            } else if (decodeStep
                    == StartLogic.DECODE_STEP_PLAIN_SAME
                    && StartLogic.videoSwFlipAllowed(
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto")))
                // Auto SW actual -> plain HW; HW actual
                // stays HW. Explicit pick untouched.
                videoSwFallback = false;
            safePlayerDone = true;
            safePlayer = true;
            silentFlipDone = true;
            runtimeFlipDone = true;
            bundledAudioFlip = false;
            tunnelingOff = true;
            passthroughOff = true;
            swDropSuspect = false;
            videoDecoderSuspect = false;
            audioDecoderSuspect = false;
            audioTrackSuspect = false;
            runtimeSpeedReset = speed != 1f;
            // No drop-safe cushion cap: Built-in proxy
            // bank is the smooth-play lever (see applyCushion).
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        // Fourth safe combo before any repeat: safe SW
        // failing after the audio flip flips the clock
        // back inside safe SW (HW+flipped already failed).
        if (!quran && Learn.ENGINE_EXO.equals(engine)
                && StartLogic.audioFlipBackStep(
                        droppedLabel || materialLabel
                                || (audioDecoderSuspect
                                    && !audioTrackSuspect),
                        safePlayer, actualVideoSw,
                        mpegFlipDone, audioFlipBackDone,
                        effAudioMime, audioDecoder, swAudio)) {
            if (!claimRetry(cleanWhy)) return;
            audioFlipBackDone = true;
            bundledAudioFlip = false;
            silentFlipDone = true;
            runtimeFlipDone = true;
            swAudio = StartLogic.audioFlipToSwAudio(
                    audioDecoder, effAudioMime, swAudio);
            passthroughOff = true;
            tunnelingOff = true;
            swDropSuspect = false;
            videoDecoderSuspect = false;
            audioDecoderSuspect = false;
            audioTrackSuspect = false;
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        // Hanging MPEG audio first, either decoder:
        // platform MP3 hung one photo, FFmpeg MP3 kept
        // all 5 attempts of the next (TS+HLS, HW+SW,
        // renderer hang, other apps played). Flip the
        // audio mode ONCE, counts in the retries,
        // before blaming video decoder / safe HW.
        // Safe start included: learned safe+FFmpeg
        // must still flip, or it hangs forever.
        if (!quran
                && Learn.ENGINE_EXO.equals(engine)
                && (droppedLabel
                    || StartLogic.videoMaterialLabel(cleanWhy)
                    || cleanWhy.contains(
                            "audio renderer hang")
                    // MP3 decoder IllegalState: no hang
                    // label, generic rescue reconnected
                    // many times. Flip+safe at once.
                    || (audioDecoderSuspect
                        && !audioTrackSuspect))
                // SW dropping in Auto goes plain HW same
                // audio first (dropStep below), flip
                // unspent for the HW attempt.
                && !StartLogic.swDropPreemptsAudioFlip(
                        droppedLabel, swDropSuspect,
                        actualVideoSw,
                        store.playerSetting("Built-in", "video_decoder", "Auto"))
                && !StartLogic.hwDropPreemptsAudioFlip(
                        droppedLabel, videoDecoderSuspect,
                        actualVideoSw, safePlayer,
                        store.playerSetting("Built-in", "video_decoder", "Auto"))
                && StartLogic.hangAudioFlip(effAudioMime,
                        mpegFlipDone, audioDecoder)) {
            if (!claimRetry(cleanWhy)) return;
            bundledAudioFlip = false;
            silentFlipDone = true;
            runtimeFlipDone = true;
            // One variable at a time: dropped/hang in
            // the FULL player first goes plain/safe with
            // the SAME audio clock (StartLogic.
            // safeSameAudioFirst). Safe+flip together
            // landed on crashing platform MP3 while
            // safe+FFmpeg was never tried (photo
            // 2026-12-31, Built-in played). Flip stays
            // unspent: safe same-audio still failing
            // flips the clock inside safe next retry.
            // Decoder itself crashed: flip+safe at once.
            boolean decoderFailureOnly =
                    audioDecoderSuspect && !audioTrackSuspect
                    && !droppedLabel
                    && !StartLogic.videoMaterialLabel(cleanWhy)
                    && !cleanWhy.contains(
                            "audio renderer hang");
            if (StartLogic.safeSameAudioFirst(safePlayer,
                    decoderFailureOnly, audioDecoder,
                    effAudioMime, droppedLabel)) {
                swAudio = StartLogic.actualSwAudio(
                        audioDecoder, swAudio);
            } else {
                mpegFlipDone = true;
                // Flip from the decoder actually running:
                // Auto MP2 already ran FFmpeg under ON, so
                // toggling the label changed nothing.
                swAudio = StartLogic.audioFlipToSwAudio(
                        audioDecoder, effAudioMime, swAudio);
            }
            passthroughOff = true;
            tunnelingOff = true;
            audioDecoderSuspect = false;
            audioTrackSuspect = false;
            // Plain/safe player in this step either way:
            // flip alone kept every full-player extra
            // (tee, Normalize On, cushion 19s, operating-
            // rate hint) and the flipped platform MP3
            // still dropped 50 then IllegalState (photo
            // 2026-12-31), Built-in plain played. Plain:
            // sync queueing, stereo sink, no tee/Normalize,
            // stock pacing, Auto cushion capped 12s.
            // Same video decoder; safe-SW dropping still
            // reaches safe-HW (dropRecoveryStep).
            safePlayerDone = true;
            safePlayer = true;
            runtimeSpeedReset = speed != 1f;
            // No drop-safe cushion cap: Built-in proxy
            // bank is the smooth-play lever (see applyCushion).
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        // Frozen/hanging SW: same safe-HW step as SW
        // dropping, not audio flip / safe-still-SW.
        int dropStep = !quran
                && Learn.ENGINE_EXO.equals(engine)
                ? materialLabel
                    ? StartLogic.materialRecoveryStep(true,
                            safePlayer, actualVideoSw,
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto"),
                            StartLogic.formPinned(
                                    pinnedFmt, fmtIdx),
                            mpegFlipDone, audioFlipBackDone)
                    : StartLogic.dropRecoveryStep(
                            droppedLabel, safePlayer,
                            actualVideoSw,
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto"),
                            swDropSuspect,
                            videoDecoderSuspect,
                            StartLogic.formPinned(
                                    pinnedFmt, fmtIdx),
                            mpegFlipDone, audioFlipBackDone)
                : StartLogic.DROP_STEP_NONE;
        if (dropStep == StartLogic.DROP_STEP_SAFE_HW
                || dropStep == StartLogic.DROP_STEP_SAFE_SW
                || dropStep == StartLogic.DROP_STEP_SW) {
            boolean unlearnSw = (swDropSuspect
                    || materialLabel)
                    && actualVideoSw
                    && dropStep
                            == StartLogic.DROP_STEP_SAFE_HW;
            if (unlearnSw)
                Learn.forgetVideoSw(store, keys.get(idx));
            if (!claimRetry(cleanWhy)) return;
            swDropSuspect = false;
            videoDecoderSuspect = false;
            audioDecoderSuspect = false;
            audioTrackSuspect = false;
            videoSwFallback = dropStep
                    == StartLogic.DROP_STEP_SAFE_SW
                    || dropStep == StartLogic.DROP_STEP_SW;
            tunnelingOff = true;
            passthroughOff = true;
            safePlayerDone = true;
            safePlayer = true;
            silentFlipDone = true;
            runtimeFlipDone = true;
            bundledAudioFlip = false;
            // Plain HW/SW with the SAME actual audio
            // clock: safeAudioSw forced FFmpeg for MPEG
            // here, changing player+video+audio together
            // and spending the flip untested.
            swAudio = StartLogic.actualSwAudio(
                    audioDecoder, swAudio);
            runtimeSpeedReset = speed != 1f;
            // No drop-safe cushion cap: Built-in proxy
            // bank is the smooth-play lever (see applyCushion).
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        if (dropStep == StartLogic.DROP_STEP_FORM
                && formLive() && nextFmt(true)) {
            if (!claimRetry(cleanWhy)) return;
            swDropSuspect = false;
            videoDecoderSuspect = false;
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        // Frozen picture routing, before audio rescue (a
        // stale audio suspect must not spend this retry):
        // absurd ahead + form escape available = container
        // form first (HLS window/timestamps lied, photo
        // ahead 3933.9s), once per open, counts in the 3.
        // Label without "renderer hang" is that form route
        // decided at detection; honour it even if ahead
        // dropped under the absurd line by ladder time.
        // No form escape (sane ahead, spent, only-format,
        // all tried, VOD): material SW video first via
        // videoDecoderSuspect (tunneling branch bundles
        // it), never an audio flip ahead of it. SW already
        // on / Hardware setting: audio/safe steps below
        // are the next material change.
        boolean frozen = StartLogic.frozenPictureLabel(cleanWhy)
                && !quran
                && Learn.ENGINE_EXO.equals(engine);
        if (frozen && !frozenFormDone && formLive()
                && StartLogic.materialFormFlipAllowed(
                        pinnedFmt, fmtIdx, rescueForm)
                && (StartLogic.absurdAheadMs(bufferedAheadMs())
                    || !StartLogic.rendererHangLabel(cleanWhy))
                && StartLogic.frozenFormEscapeAvailable(
                        urls.get(idx), fmtIdx, fmtTried,
                        true, allowedFormats())
                && nextFmt(true)) {
            if (!claimRetry(cleanWhy)) return;
            frozenFormDone = true;
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false);
            return;
        }
        // Renderer hang (not only frozen): decoder name
        // unknown / software-named but fallback not on
        // set no suspect at detection, SW flip never
        // ran, runtime steps repeated same decoder.
        if ((frozen || materialLabel) && !videoSwFallback
                && StartLogic.videoSwFlipAllowed(
                        store.playerSetting("Built-in", "video_decoder", "Auto")))
            videoDecoderSuspect = true;

        // Built-in frozen/old-scene: fresh instance once,
        // form escape once (unpin for this verdict), then
        // UA once. Never Exo-only swAudio/safe runtime
        // steps (kind was RUNTIME, so flip/safe flags
        // spent Built-in retries changing nothing).
        if (!quran && Learn.ENGINE_BUILTIN.equals(engine)
                && StartLogic.frozenPictureLabel(cleanWhy)) {
            int step = StartLogic.builtinFrozenStep(
                    builtinFrozenStepDone, true);
            if (step == StartLogic.BUILTIN_FROZEN_FORM) {
                pinnedFmt = -1; // unpin for this verdict
                if (!nextFmt(true))
                    step = StartLogic.BUILTIN_FROZEN_UA;
                else frozenFormDone = true;
            }
            if (step == StartLogic.BUILTIN_FROZEN_FRESH
                    || step == StartLogic.BUILTIN_FROZEN_FORM) {
                builtinFrozenStepDone = step;
                if (!claimRetry(cleanWhy)) return;
                if (!live && pendingSeekMs == 0)
                    pendingSeekMs = curPosMs();
                msg.setText(retryStatusText());
                // Fresh instance: scheduleRetryStart sets
                // builtinFreshNext for Built-in retries.
                scheduleRetryStart(true, false);
                return;
            }
            if (step == StartLogic.BUILTIN_FROZEN_UA) {
                builtinFrozenStepDone = step;
                if (tryUaRotation(cleanWhy)) return;
                reconnect(cleanWhy);
                return;
            }
            reconnect(cleanWhy); // steps spent, budget rules
            return;
        }
        // Audio sink/decoder rejected this stream (incl.
        // AudioTrack init/write 5001-5004): rescue steps in
        // order, each counts in the 3 retries, same engine.
        // Form/UA reconnects re-open the same rejected
        // AudioTrack and die -- the MKV movie that burned
        // HLS-malformed, UA, HLS-malformed and never changed
        // the audio sink (Ahmed video 2026-12-16).
        if (audioDecoderSuspect
                && !(frozen && videoDecoderSuspect)
                && Learn.ENGINE_EXO.equals(engine)) {
            // Learn broken whenever tunneling was actually
            // enabled on the failed attempt, passthrough or
            // not: requiring passthrough off meant the retry
            // repeated on every item and never learned.
            boolean tunnelingSuspect = StartLogic
                    .learnTunnelingBroken(audioTrackSuspect,
                            StartLogic.tunnelingAllowed(
                                    tunnelingSetting(),
                                    StartLogic.effectiveSpeed(speed,
                                            runtimeSpeedReset),
                                    swAudio));
            boolean sinkSuspect = StartLogic.tunnelingAllowed(
                    tunnelingSetting(),
                    StartLogic.effectiveSpeed(speed,
                            runtimeSpeedReset), swAudio)
                    || passthroughSetting();
            int step = StartLogic.audioRescueStep(sinkSuspect,
                    tunnelingOff && passthroughOff,
                    silentFlipDone, safePlayerDone, stereoDone);
            if (step != StartLogic.AUDIO_RESCUE_NONE) {
                if (!claimRetry(cleanWhy)) return;
                audioDecoderSuspect = false;
                audioTrackSuspect = false;
                if (!live && pendingSeekMs == 0)
                    pendingSeekMs = curPosMs();
                if (step == StartLogic.AUDIO_RESCUE_SINK) {
                    tunnelingOff = true;
                    passthroughOff = true;
                    // AudioTrack rejected with tunneling on:
                    // this box cannot tunnel. Learn it
                    // device-wide, not per item.
                    if (tunnelingSuspect)
                        Learn.rememberTunnelingBroken(store);
                    msg.setText(retryStatusText());
                } else if (step == StartLogic.AUDIO_RESCUE_FLIP) {
                    if (bundledAudioFlip)
                        audioFlipBackDone = true;
                    bundledAudioFlip = false;
                    silentFlipDone = true;
                    runtimeFlipDone = true;
                    swAudio = !swAudio;
                    passthroughOff = true;
                    msg.setText(retryStatusText());
                } else if (step
                        == StartLogic.AUDIO_RESCUE_SAFE) {
                    bundledAudioFlip = false;
                    safePlayerDone = true;
                    safePlayer = true;
                    silentFlipDone = true;
                    runtimeFlipDone = true;
                    tunnelingOff = true;
                    passthroughOff = true;
                    swAudio = StartLogic.safeAudioSw(audioMime,
                            swAudio, mpegFlipDone);
                    runtimeSpeedReset = speed != 1f;
                    msg.setText(retryStatusText());
                } else {
                    // Last audio step, budget permitting:
                    // full player again, stereo track only,
                    // tunneling/passthrough off, FFmpeg audio
                    // (platform already rejected it, or the
                    // flip landed on FFmpeg and plain reset
                    // it) -- except flipped MPEG already on
                    // platform: forcing FFmpeg undid the
                    // flip, stereo change is still material.
                    // Never form/UA: same surround
                    // AudioTrack would be re-opened and die.
                    bundledAudioFlip = false;
                    stereoDone = true;
                    forceStereo = true;
                    safePlayer = false;
                    silentFlipDone = true;
                    runtimeFlipDone = true;
                    tunnelingOff = true;
                    passthroughOff = true;
                    swAudio = StartLogic.stereoStepSwAudio(
                            audioMime, swAudio,
                            mpegFlipDone);
                    msg.setText(retryStatusText());
                }
                scheduleRetryStart(true, false); // material, no HTTP delay
                return;
            }
        }
        audioDecoderSuspect = false;
        audioTrackSuspect = false;
        // Tunneling black/runtime on THIS item: turn it off
        // once (counts in the 3) before blaming the video
        // decoder. Default-on tunneling must never be able to
        // kill a channel Built-in plays. NOT KIND_SILENT: a
        // silent verdict is not evidence tunneling failed --
        // under tunneling/passthrough the PCM tap is bypassed
        // and zero bytes meant sound playing fine, yet this
        // branch burned retry 1/3 as "Tunneling failed" and
        // the still-passthrough retry 2/3 as "No sound"
        // (Ahmed videos 2026-12-16). Silent goes straight to
        // the decoder flip below; unsupported-codec silent
        // likewise (tunneling off cannot decode AC3).
        if (!tunnelingOff && !quran
                && (kind == KIND_NOPICTURE || kind == KIND_RUNTIME)
                && !cleanWhy.contains("audio renderer hang")
                && Learn.ENGINE_EXO.equals(engine)
                && StartLogic.tunnelingAllowed(tunnelingSetting(),
                        StartLogic.effectiveSpeed(speed,
                                runtimeSpeedReset), swAudio)) {
            if (!claimRetry(cleanWhy)) return;
            tunnelingOff = true;
            // Renderer hang: bundle software video into
            // this same retry, or tunneling+SW+audio+safe
            // is 4 material steps in a 3-retry budget and
            // safe is never reached.
            if ((cleanWhy.contains("renderer hang")
                    || StartLogic.frozenPictureLabel(cleanWhy))
                    && !videoSwFallback
                    && StartLogic.videoSwFlipAllowed(
                            store.playerSetting("Built-in", "video_decoder",
                                    "Auto"))) {
                videoSwFallback = true;
                videoDecoderSuspect = false;
            }
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false); // material, no HTTP delay
            return;
        }
        swDropSuspect = false;
        // Hardware video decoder failed/black/hung on THIS file:
        // rebuild same engine on the software video decoder
        // (counts in the 3 retries). EnableDecoderFallback alone
        // only covers decoder-init failure; decoding failure,
        // runtime check and black screen retried hardware forever.
        if (videoDecoderSuspect && !videoSwFallback && !quran
                && !(droppedLabel && safePlayer)
                && StartLogic.videoSwFlipAllowed(
                        store.playerSetting("Built-in", "video_decoder", "Auto"))
                && Learn.ENGINE_EXO.equals(engine)) {
            if (!claimRetry(cleanWhy)) return;
            videoDecoderSuspect = false;
            videoSwFallback = true;
            // Hang at speed != 1: bundle the speed reset
            // into this SW retry, or SW -> speed -> flip
            // spends all 3 and safe is unreachable.
            if (StartLogic.bundleSpeedResetOnSwHang(
                    cleanWhy, speed))
                runtimeSpeedReset = true;
            // Learned only after healthy advancing (tick).
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(true, false); // material, no HTTP delay
            return;
        }
        // No-Range safe mode first for Matroska/range failures (Exo).
        if (kind == KIND_ERROR && !noRangeDone
                && Learn.ENGINE_EXO.equals(engine)
                && looksNoRange(cleanWhy + " " + lastErrorHint)) {
            if (!claimRetry(cleanWhy)) return;
            noRangeDone = true;
            Learn.rememberNoRange(store, host);
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(kind != KIND_SILENT);
            return;
        }
        if (kind == KIND_RUNTIME) {
            // Deterministic internal failure: never reconnect the
            // identical player (Ahmed: attempt 7/8, same error).
            // Change one material thing per step, then stop.
            int step = StartLogic.runtimeRecoveryStep(runtimeFlipDone,
                    safePlayerDone, altUrlDone, hasAltUrl(),
                    speed != 1f && !runtimeSpeedReset,
                    runtimeSpeedReset);
            if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
            if (step == StartLogic.RUNTIME_SPEED_RESET) {
                if (!claimRetry(cleanWhy)) return;
                // Full player again at 1.00x (tunneling re-gated
                // by applyTrackPrefs): isolates speed/tunneling
                // without losing FFmpeg, buffer or resume place.
                runtimeSpeedReset = true;
                msg.setText(retryStatusText());
                scheduleRetryStart(kind != KIND_SILENT, false);
            } else if (step == StartLogic.RUNTIME_FLIP_DECODER) {
                if (!claimRetry(cleanWhy)) return;
                bundledAudioFlip = false;
                runtimeFlipDone = true;
                silentFlipDone = true;
                swAudio = !swAudio;
                msg.setText(retryStatusText());
                scheduleRetryStart(kind != KIND_SILENT, false);
            } else if (step == StartLogic.RUNTIME_SAFE_PLAYER) {
                if (!claimRetry(cleanWhy)) return;
                bundledAudioFlip = false;
                safePlayerDone = true;
                safePlayer = true;
                swAudio = StartLogic.safeAudioSw(audioMime,
                        swAudio, mpegFlipDone);
                // Plain player may pass AC3/DTS through encoded;
                // stored speed != 1 there runtime-checks again.
                runtimeSpeedReset = speed != 1f;
                msg.setText(retryStatusText());
                scheduleRetryStart(kind != KIND_SILENT, false);
            } else if (step == StartLogic.RUNTIME_ALT_URL) {
                if (!claimRetry(cleanWhy)) return;
                altUrlDone = true;
                msg.setText(retryStatusText());
                scheduleRetryStart(kind != KIND_SILENT, false);
            } else {
                // Recovery steps done: spend any remaining retry
                // budget reconnecting same engine before dead.
                reconnect(cleanWhy + (lastErrorHint.length() > 0
                        ? ": " + shortWhy(lastErrorHint.trim()) : ""));
            }
            return;
        }
        if (kind == KIND_SILENT) {
            if (Learn.ENGINE_EXO.equals(engine)
                    && kind == KIND_SILENT
                    && !silentFlipDone) {
                // Exo platform audio silent (MP2 remap
                // already applied / AC3-DTS no decoder):
                // one-tap IJK, picture keeps playing,
                // never auto-switch, no retry burned.
                silentFlipDone = true;
                showAudioLine(StartLogic
                        .audioNeedsFfmpegLine(audioMime));
                return;
            }
            // Flip already tried: remaining retries reconnect the
            // same engine; only then dead/error + switch hint.
            reconnect(cleanWhy);
            return;
        }
        // Built-in live pre-ready: form x UA combo inside
        // the same 3 retries (StartLogic.builtInComboAction).
        // Built-in hides the HTTP code, so a UA/slot refusal
        // looked like a form failure and start-form + new UA
        // was never tried; Exo rotated UA, learned it,
        // and switch-back then worked (Ahmed 2026-12-26).
        if (!quran && formLive() && !readyOnce && !skipForm
                && StartLogic.materialFormFlipAllowed(
                        pinnedFmt, fmtIdx, rescueForm)
                && Learn.ENGINE_BUILTIN.equals(engine)
                && (kind == KIND_ERROR || kind == KIND_NOPICTURE
                    || kind == KIND_ENDED)) {
            int combo = StartLogic.builtInComboAction(
                    reconnects,
                    reconnects == 0 || builtinComboAltFmt >= 0,
                    uaRotations > 0);
            if (combo == StartLogic.COMBO_ALT_FORM) {
                int startFmt = fmtIdx;
                if (nextFmt(rescueForm)) {
                    int altFmt = fmtIdx;
                    if (!claimRetry(cleanWhy)) return;
                    builtinComboStartFmt = startFmt;
                    builtinComboAltFmt = altFmt;
                    msg.setText(retryStatusText());
                    scheduleRetryStart(true);
                    return;
                }
                // Single form only: generic UA rotation below.
            } else if (combo
                    == StartLogic.COMBO_START_NEXT_UA) {
                if (!claimRetry(cleanWhy)) return;
                fmtIdx = builtinComboStartFmt;
                uaRotations++;
                uaIdx = StartLogic.nextUaIndex(uaIdx);
                msg.setText(retryStatusText());
                scheduleRetryStart(true);
                return;
            } else if (combo
                    == StartLogic.COMBO_ALT_SAME_UA) {
                if (!claimRetry(cleanWhy)) return;
                fmtIdx = builtinComboAltFmt;
                msg.setText(retryStatusText());
                scheduleRetryStart(true);
                return;
            }
        }
        if (kind == KIND_NOPICTURE) {
            // Black, never rendered, on a form worth
            // escaping: try the next form instead of
            // reconnecting the same black form until dead.
            // Same engine, counts in the 3, never auto-switch.
            if (!quran && !renderedFrame
                    && StartLogic.materialFormFlipAllowed(
                            pinnedFmt, fmtIdx, rescueForm)
                    // VOD original container black: decoder flip
                    // above / reconnect, never invented forms
                    // (TS -> HLS malformed cycle, 2026-12-17).
                    && (formLive() || fmtIdx != 0)
                    && StartLogic.formEscapeWorth(urls.get(idx),
                            StartLogic.AUTO_FORMAT,
                            fmtIdx, formLive(), allowedFormats())
                    && nextFmt(true)) {
                if (!claimRetry(cleanWhy)) return;
                if (!live && pendingSeekMs == 0)
                    pendingSeekMs = curPosMs();
                msg.setText(retryStatusText());
                scheduleRetryStart(true);
                return;
            }
            // Same player reconnect; never auto-switch engine.
            msg.setText(retryStatusText());
            reconnect("no picture");
            return;
        }
        if (kind == KIND_STALL) {
            stallCount++;
            // Grow the cushion in place + remember it; reconnecting
            // reuses the same player (no rebuild for buffering).
            boolean manualBuf = Learn.manualBufferMs(store) > 0;
            if (!manualBuf && StartLogic.cushionGrowAllowed(
                    bufferedAheadMs())) {
                cushionMs = StartLogic.growCushionOnStall(cushionMs);
                cushionGrown = true;
            }
            applyCushion(true);
            cleanSinceMs = System.currentTimeMillis();
            // Repeated stalls: cushion grown, reconnect SAME player.
            // No engine switch (Ahmed: auto switch = buffering).
            msg.setText(manualBuf
                    ? "Stream stalled — reconnecting (buffer "
                            + StartLogic.formatSeconds(cushionMs)
                            + ")…"
                    : "Stream stalled — reconnecting (buffer auto-grown to "
                            + StartLogic.formatSeconds(cushionMs)
                            + ")…");
            reconnect(cleanWhy.contains("picture rendered")
                    ? cleanWhy : "stall");
            return;
        }
        // Transient after ready (clear class only: Exo
        // IO network failed/timeout with no HTTP code, or
        // live stream ended early): reconnect the SAME
        // proven form/UA first, inside the same 3 retries.
        // Form/UA flips are for a combo that never proved
        // itself; flipping a playing combo on a network
        // blip burned retries on unproven forms. Built-in
        // errors carry no classifiable code: unchanged.
        if (StartLogic.startProven(readyOnce, renderedFrame)
                && reconnects == 0 && !skipForm
                && !rescueForm && lastHttpCode == 0
                && (kind == KIND_ENDED
                    || (kind == KIND_ERROR
                        && transientNetworkError))) {
            transientNetworkError = false;
            reconnect(shortWhy(cleanWhy));
            return;
        }
        // ERROR / ENDED: form → UA → reconnect same engine → dead.
        // HTTP auth/limit (401/403/429/511) reverses the first
        // steps: UA rotation first, form flip is wasted there.
        if (StartLogic.authFormEscape(lastHttpCode,
                uaRotations, StartLogic.startProven(
                        readyOnce, renderedFrame))
                && !quran && !skipForm) {
            // Second 403 after UA rotation: form is
            // proven bad, unpin and escape (TS).
            pinnedFmt = -1;
            if (nextFmt(true)) {
                if (!claimRetry(cleanWhy)) return;
                trace("auth form escape");
                msg.setText(retryStatusText());
                scheduleRetryStart(true);
                return;
            }
        }
        if (StartLogic.httpAuthOrLimit(lastHttpCode)) {
            revertAltFormForUa();
            if (tryUaRotation(cleanWhy)) return;
        }
        // Pin transport: material/generic retries keep
        // the rendered form; only proven-bad (rescueForm
        // 404/container, malformed via skipForm revert)
        // may move form. UA/reconnect same form instead.
        if (!quran && !skipForm
                && StartLogic.materialFormFlipAllowed(
                        pinnedFmt, fmtIdx, rescueForm)
                && nextFmt(rescueForm)) {
            if (!claimRetry(cleanWhy)) return;
            if (!live && pendingSeekMs == 0)
                pendingSeekMs = curPosMs();
            msg.setText(retryStatusText());
            scheduleRetryStart(kind != KIND_SILENT);
            return;
        }
        revertAltFormForUa();
        if (tryUaRotation(cleanWhy)) return;
        reconnect(shortWhy(cleanWhy));
    }

    /** Alternate form already failed: UA retries must retest
     *  the ORIGINAL/preferred form with the new player name,
     *  not spend both UA rotations on the alternate form that
     *  just failed (series episode on Built-in: original
     *  -38/0, alternate HLS -38/0, then UA ExoPlayer and UA
     *  VLC both on the alternate HLS, dead -- the original
     *  container was never retried with a new name, Ahmed
     *  video 2026-12-16). Learned alternate form is proven
     *  for this item, keep it. Live: preferred form again
     *  once every form was tried. */
    private void revertAltFormForUa() {
        if (quran) return;
        if (StartLogic.formPinned(pinnedFmt, fmtIdx))
            return; // UA retry keeps the rendered form
        // Live "only" list type: current form is a
        // proven-bad-form rescue; the preferred form is the
        // one that just proved unservable, never revert to
        // it for a UA retry. Movies/series start on the
        // original container, so reverting to fmt 0 IS the
        // original -- UA retries retest it, not the invented
        // rescue form that just failed.
        if (!StartLogic.liveAltAllowed(
                StartLogic.AUTO_FORMAT)
                && formLive()) return;
        // Live preferred form already tried and failed
        // (TS -38): reverting spent the UA retry on the
        // proven-dead form and the HLS escape never got
        // a new-name attempt. Keep the alternate form.
        if (StartLogic.keepAltFormForUa(formLive(), fmtIdx,
                fmtTried[0])) return;
        if (fmtIdx != 0
                && Learn.learnedFmt(store, keys.get(idx),
                        StartLogic.AUTO_FORMAT,
                        formLive(), allowedFormats()) != fmtIdx)
            fmtIdx = 0;
    }

    /** Manifest-malformed form handling. Returns true when
     *  this retry must not flip form again. Alternate HLS
     *  malformed (the MKV-movie case): mark alternate done,
     *  revert to the original container. Original HLS
     *  malformed: alternate container is material, allow it.
     *  Non-HLS original serving a malformed manifest:
     *  alternate HLS is the same manifest, skip it. Live:
     *  mark this form tried, revert to a different form. */
    private boolean consumeManifestMalformed() {
        if (!manifestMalformed) return false;
        manifestMalformed = false;
        if (quran) return true;
        String cur = variant(urls.get(idx), fmtIdx);
        String base = cur;
        int q = base.indexOf('?');
        if (q >= 0) base = base.substring(0, q);
        // HLS, DASH, Smooth -- or extensionless address
        // whose sniffed bytes proved a manifest.
        boolean hls = StartLogic.isManifestExt(
                StartLogic.addressExt(base))
                || ("bytes".equals(detectedSource)
                        && StartLogic.isManifestExt(detectedExt));
        fmtTried[fmtIdx] = true;
        String lf = StartLogic.AUTO_FORMAT;
        if (applyDetectedFmt()) return true;
        if (hls) {
            // HLS form proven bad: next UNTRIED non-HLS form.
            // Reverting to fmt 0 retested the form that had
            // just failed and driven the ladder to HLS; only
            // when every non-HLS form was tried does this
            // retry go back to the preferred/original form
            // (UA/reconnect there, budget still exact).
            int k = StartLogic.nextNonManifestFmt(urls.get(idx), lf,
                    fmtIdx, fmtTried, formLive(), allowedFormats());
            fmtIdx = k >= 0 ? k : 0;
        } else {
            // Non-manifest serving a malformed manifest:
            // every manifest form is the same manifest,
            // never try HLS/DASH/Smooth next.
            for (String me : new String[]{".m3u8", ".mpd", ".ism"}) {
                int hi = StartLogic.fmtForExt(lf, me,
                        formLive(), allowedFormats());
                if (hi >= 0 && hi < fmtTried.length)
                    fmtTried[hi] = true;
            }
            // "Only" list type: this forced form served a
            // manifest it should not have; escape to the
            // rescue form (original container for VOD) on
            // this retry instead of UA on the same form.
            if (!StartLogic.liveAltAllowed(lf)) {
                int k = StartLogic.nextRescueFmt(urls.get(idx),
                        lf, fmtIdx, fmtTried, formLive(),
                        allowedFormats());
                if (k >= 0) fmtIdx = k;
            }
        }
        return true;
    }

    /** One counted retry with the next player name (UA). The
     *  player rebuilds on UA change (builtUa fingerprint), so
     *  the new name really goes on the wire. */
    private boolean tryUaRotation(String cleanWhy) {
        if (uaRotations >= 3) return false;
        if (!claimRetry(cleanWhy)) return true; // dead shown
        uaRotations++;
        uaIdx = StartLogic.playerTestNextUaIndex(pt(),
                uaIdx);
        // Form state is KEPT: UA rotation used to reset it,
        // so a proven-malformed HLS form came back after the
        // UA retry and burned the last retry on the same
        // malformed manifest. New name, current (reverted)
        // form is the material change.
        if (!live && pendingSeekMs == 0) pendingSeekMs = curPosMs();
        // No UA string in the message: "trying another
        // player name VLC..." read as switching player.
        msg.setText(retryStatusText());
        scheduleRetryStart(true);
        return true;
    }

    private static String shortWhy(String why) {
        String w = why.trim();
        return w.length() > 90 ? w.substring(0, 90) + "…" : w;
    }

    private boolean looksNoRange(String why) {
        // Explicit evidence only: generic Matroska/seek text
        // learned the host no-Range forever, cues off, seek
        // unseekable, invented HLS malformed (2026-12-17).
        return StartLogic.noRangeEvidence(lastHttpCode, why);
    }

    private boolean nextFmt(boolean rescue) {
        if (rescue && applyDetectedFmt()) return true;
        String lf = StartLogic.AUTO_FORMAT;
        // Built-in VOD rescue (proven-bad form only, like
        // Exo): all forms in list-type order. Ordinary
        // error after ready must not cycle invented forms.
        // Built-in live/catch-up form escape only when the
        // list type allows alternates or the form is proven
        // bad (rescue), same gate as preview/Exo: an
        // ordinary post-ready error under TS-only flipped
        // HLS/bare and burned the 3 retries.
        if (Learn.ENGINE_BUILTIN.equals(engine) && formLive()
                && !quran && !rescue
                && !StartLogic.liveAltAllowed(lf))
            return false;
        int k = Learn.ENGINE_BUILTIN.equals(engine)
                && formLive() && !quran
                ? StartLogic.nextBuiltInLiveFmt(urls.get(idx), lf,
                        fmtIdx, fmtTried, allowedFormats())
                : rescue && Learn.ENGINE_BUILTIN.equals(engine)
                && !formLive() && !quran
                ? StartLogic.nextBuiltInVodFmt(urls.get(idx), lf,
                        fmtIdx, fmtTried, allowedFormats())
                : rescue && !formLive() && !quran
                ? StartLogic.nextExoVodFmt(urls.get(idx), lf,
                        fmtIdx, fmtTried, allowedFormats(),
                        StartLogic.declaredOrSniffedTs(
                                urls.get(idx), detectedExt,
                                detectedSource,
                                allowedFormats()))
                : rescue
                ? StartLogic.nextRescueFmt(urls.get(idx), lf,
                        fmtIdx, fmtTried, formLive(), allowedFormats())
                : StartLogic.nextStreamFmt(urls.get(idx), lf,
                        fmtIdx, fmtTried, formLive(), allowedFormats());
        if (k < 0) return false;
        fmtIdx = k;
        return true;
    }

    private void reconnect(String why) {
        // Exactly five Auto tries on EVERY reconnect
        // path: plain reconnect() bypassed claimRetry
        // and started a sixth try.
        if (autoTestActive && !StartLogic
                .autoReconnectAllowed(attemptsThisItem)) {
            rollbackLadderForm();
            if (!userPaused) exhausted(why);
            return;
        }
        if (!StartLogic.playerTestShouldReconnect(pt(),
                reconnects, userPaused, gaveUp,
                retryForever())) {
            rollbackLadderForm();
            if (!userPaused) exhausted(why);
            return;
        }
        reconnects++;
        ladderSnapValid = false;
        // All media: live/radio rejoin live edge; movies/series/
        // Quran surah resume at the same position, same item.
        pendingSeekMs = StartLogic.reconnectResumeMs(live, curPosMs(),
                pendingSeekMs);
        msg.setText(retryStatusText());
        showBar();
        scheduleRetryStart(true);
    }

    private void exhausted(String why) {
        if (autoTestActive) {
            autoRecord(false, why);
            return;
        }
        // SW proved it cannot keep up on this item:
        // unlearn on every dead path, not only the
        // SW-drop claim, or the next open starts on the
        // dropping decoder forever.
        if (swDropSuspect) {
            Learn.forgetVideoSw(store, keys.get(idx));
            swDropSuspect = false;
        }
        dropLadderPending = false;
        // Close the episode at death: left open, the Info
        // rebuffer total kept growing on the dead screen
        // and a manual Retry/switch counted the dead wait
        // as rebuffer time in startEngineInner.
        traceRebufferEnd();
        trace("dead: " + shortWhy(why == null ? "" : why));
        // One final log only: the ladder already logged
        // this failure (double final log flooded it).
        if (StartLogic.finalLogDue(failureLogged, gaveUp))
            logError(StartLogic.deadRetryText(
                    fatalExhausted, reconnects,
                    StartLogic.playerTestMaxReconnects(pt())),
                    why);
        failureLogged = false;
        reconnectPending = false;
        reconnectDeadlineMs = 0;
        gaveUp = true;
        renderedFrame = false;
        showStaleCover(); // dead screen never shows old frame
        hideAudioLine();
        stopBuiltIn();
        String dead = "";
        if (live && !quran && StartLogic.shouldMarkDead(why)) {
            Learn.markDead(store, keys.get(idx));
            dead = " Marked dead (label only: Previous/Next still lands on it; press it or reset in Settings to clear/retry).";
        }
        msg.setText(StartLogic.deadRetryText(fatalExhausted,
                        reconnects,
                        StartLogic.playerTestMaxReconnects(
                                pt()))
                + " on " + engine + " (" + shortWhy(why) + ")."
                + dead + (quran
                    ? " Press MENU → Retry, try another reciter, or Back."
                    : " Press MENU → Retry, change "
                        + "material in Player, or Back."));
        // Decoder/container/audio death is engine-specific:
        // one tap to the other player right here, instead of
        // only naming the Player menu (Ahmed had to open it
        // and pick Exo by hand after Built-in -38/0 dead;
        // Exo then played the same episode). His tap,
        // never an auto-switch. HTTP/network death: no line,
        // the other engine gets the same refusal.
        showBar();
    }

    // ------------------------------------------------------------------
    // Watchdog: stall, start timeout, no-picture, silent, health
    // ------------------------------------------------------------------
    private void tick() {
        if (egyActive) { egyTick(); return; }
        // No bar==null exit: the watchdog (stall/start
        // timeout/no-picture) must run even if the deferred
        // controls are delayed; control derefs below guard.
        if (gaveUp || !resumed) return;
        // Carried sink writes the shared holder, not these
        // fields: sync before healthy/silent verdicts.
        long now = System.currentTimeMillis();
        // Isolated slow-channel AFR (v199): track format
        // reported no fps (Info fps \u2014) but the proxy
        // measured it from video PTS. Only this channel
        // switches rate; every other setting/path that
        // Ahmed confirmed fast/no-buffering is untouched.
        if (videoFps <= 0 && builtinProxyActive
                && videoW > 0 && videoH > 0) {
            BuiltinProxy.Session fpsProxy =
                    BuiltinProxy.current();
            if (fpsProxy != null
                    && fpsProxy.measuredVideoFps > 0) {
                videoFps = fpsProxy.measuredVideoFps;
                matchDisplayMode(true);
            }
        }
        boolean playing = isPlayingNow();
        long pos = curPosMs();
        // Transform silence watchdog (Ahmed SW + Transform,
        // no sound): proxy fed many audio frames to the
        // platform decoder and muxed zero AAC back, so the
        // AAC track MediaPlayer selected is silent and the
        // original codec was dropped. Rescue once per item
        // to Platform audio (original passes through),
        // counted in the retry budget, no flip back.
        if ((live || remuxActive) && !quran && readyOnce
                && !builtinTransformSilentFlipDone
                && builtinProxyActive) {
            BuiltinProxy.Session tproxy =
                    BuiltinProxy.current();
            if (tproxy != null && tproxy.transformActive
                    && StartLogic.builtinTransformSilent(
                            tproxy.transformFramesIn,
                            tproxy.transformAacFrames,
                            tproxy.transformPcmPeak,
                            tproxy.transformFirstFrameAtMs > 0
                                    ? now - tproxy
                                            .transformFirstFrameAtMs
                                    : 0)) {
                builtinTransformSilentFlipDone = true;
                builtinTransformFlipDone = true;
                manualHoldAudioFfmpeg = 0;
                swAudio = false;
                if (!live && pendingSeekMs == 0)
                    pendingSeekMs = curPosMs();
                trace("transform silent: frames in "
                        + tproxy.transformFramesIn
                        + ", AAC out 0, rescue Platform");
                if (claimRetry("transform silent")) {
                    msg.setText(retryStatusText());
                    scheduleRetryStart(true, false);
                }
                return;
            }
        }
        // Frozen-picture anchor: position when the latest
        // frame stamp was first seen. Stamp unchanged +
        // position advancing = picture frozen, voice only.
        long frameStamp = lastFrameAtMs;
        if (frameStamp != lastFrameStampSeen) {
            lastFrameStampSeen = frameStamp;
            framePosAnchorMs = pos;
        } else if (framePosAnchorMs < 0)
            framePosAnchorMs = pos;
        // One ahead/behind read per tick, shared by the peak,
        // the trace sample and the drift check below.
        // Real ahead from the proxy ring. This was a
        // hard -1 after Exo removal, so the bank-
        // growing stall extension could never fire for
        // Built-in and every refill was reconnected
        // away (Ahmed: channels reconnect a lot).
        long tickAheadMs = realAheadMs();
        if (tickAheadMs >= 2500)
            builtinHoldFailedUntilMs = 0;
        long tickBehindMs = 0;
        boolean tickDynamic = false;
        if (prevTickAheadMs >= 0 && tickAheadMs > prevTickAheadMs)
            aheadGrowthMs += tickAheadMs - prevTickAheadMs;
        if (tickAheadMs >= 0) prevTickAheadMs = tickAheadMs;
        // Buffer-trace sample (~1s tick): aggregates over
        // the whole watch, so a buffer minutes in still
        // shows whether net fell below stream / ahead
        // drained / byte cap filled before it. Exo
        // numbers only; Built-in hides them (dash in Info,
        // its rebuffer episodes are still traced/counted).
        if (readyOnce && !userPaused && traceOpenAtMs > 0) {
            long dt = traceLastSampleAtMs > 0
                    ? Math.min(2000, Math.max(0,
                            now - traceLastSampleAtMs)) : 0;
            traceLastSampleAtMs = now;
            if (tickAheadMs >= 0) {
                long ahead = tickAheadMs;
                // Min/low ahead only while actually playing:
                // seek/initial/rebuffer buffering sits at ~0
                // by construction and pinned min ahead to 0
                // on every watch, hiding the real drain.
                if (playing && !inRebuffer && !seekPending) {
                    if (traceMinAheadMs < 0
                            || ahead < traceMinAheadMs)
                        traceMinAheadMs = ahead;
                    if (ahead < 2000) traceLowAheadMs += dt;
                }
                if (playing && !inRebuffer && ahead < 2000
                        && !traceLowBuffer) {
                    traceLowBuffer = true;
                    trace("low buffer");
                } else if (ahead >= 4000)
                    traceLowBuffer = false;
                // Seek buffering is not watch buffering:
                // net<stream / byte-cap / behind aggregates
                // counted every VOD seek (and live-edge
                // seek) as network falling behind, same
                // fault the min-ahead gate above fixed.
                if (!seekPending) {
                long net = 0;
                long stream = 0;
                if (net > 0 && (traceMinNetBps == 0
                        || net < traceMinNetBps))
                    traceMinNetBps = net;
                if (stream > traceMaxStreamBps)
                    traceMaxStreamBps = stream;
                if (net > 0 && stream > 0 && net < stream)
                    traceNetBelowMs += dt;
                if (stream > 0) {
                    if (traceLastStreamBps > 0
                            && Math.abs(stream
                                    - traceLastStreamBps)
                                    > traceLastStreamBps / 4) {
                        // Throttled like dropped frames:
                        // ABR oscillation traced every
                        // variant switch and evicted the
                        // rebuffer events from the 40 ring.
                        // Last value kept while throttled,
                        // so the next note shows the net
                        // change, not each switch.
                        if (now - traceLastBitrateNoteAtMs
                                > 30000) {
                            traceLastBitrateNoteAtMs = now;
                            trace("stream bitrate "
                                    + StartLogic.formatBitrate(
                                            traceLastStreamBps)
                                    + " -> "
                                    + StartLogic.formatBitrate(
                                            stream));
                            traceLastStreamBps = stream;
                        }
                    } else if (traceLastStreamBps == 0)
                        traceLastStreamBps = stream;
                }
                BuiltinProxy.Session proxy =
                        BuiltinProxy.current();
                if (builtinProxyActive && proxy != null) {
                    long held = proxy.ringBytes();
                    long cap = proxy.capBytes;
                    if (cap > 0 && held >= cap * 95 / 100)
                        traceHeldFullMs += dt;
                }
                if (tickBehindMs > traceMaxBehindMs)
                    traceMaxBehindMs = tickBehindMs;
                }
            }
        }
        // Sustained thin bank, voice ok picture slow,
        // no lagging events needed: hold and bank
        // once per 30s (starved twin of the 700 route).
        if (live && !quran && readyOnce && playing
                && renderedFrame && !userPaused
                && !inRebuffer && !mpBuffering
                && !builtinHoldActive && builtinProxyActive
                && tickAheadMs >= 0 && tickAheadMs < 1000) {
            if (lowAheadSinceMs == 0)
                lowAheadSinceMs = now;
            else if (StartLogic.builtinStarvedLowAhead(
                    tickAheadMs, lowAheadSinceMs, now,
                    rebufferCount > 0
                            || (lastLaggingAtMs > 0
                                    && now
                                            - lastLaggingAtMs
                                            < 30000))) {
                lowAheadSinceMs = 0;
                trace("low ahead sustained, starved hold");
                builtinHoldStartStarved();
            }
        } else lowAheadSinceMs = 0;
        // Old-scene drift return: rebuffer/stall time is
        // never made up at 1.00x, so past the stale line
        // jump to the live edge (HLS seek same connection,
        // TS/Built-in restart same engine), 30s cooldown.
        if (live && !quran && readyOnce && playing
                && !userPaused && !inRebuffer && !mpBuffering
                && !reconnectPending && !gaveUp) {
            if (liveAnchorAtMs <= 0)
                stampLiveAnchor(pos, 0); // playing at new edge
            else if (StartLogic.effectiveSpeed(speed,
                    runtimeSpeedReset) != 1f)
                stampLiveAnchor(pos, liveDriftMs); // freeze
            long drift = liveDriftNow(pos);
            if (drift > traceMaxBehindMs)
                traceMaxBehindMs = drift;
            boolean dynamic = tickDynamic;
            long behind = tickBehindMs;
            // Frozen drift past the line (cooldown held the
            // return, then he picked 1.50x to catch up or
            // 0.50x slow motion) must not restart against
            // his own speed pick: act only at 1.00x, the
            // freeze stamp above still runs.
            int act = StartLogic.effectiveSpeed(speed,
                    runtimeSpeedReset) != 1f
                    ? StartLogic.EDGE_NONE
                    : StartLogic.liveDriftAction(live, quran,
                    drift, behind, dynamic,
                    lastLiveEdgeAtMs == 0
                            || now - lastLiveEdgeAtMs > 30000,
                    tickAheadMs, cushionMs);
            if (act != StartLogic.EDGE_NONE) {
                trace("old scene drift "
                        + StartLogic.formatSeconds(drift)
                        + " behind "
                        + StartLogic.formatSeconds(behind)
                        + " -> live edge "
                        + (act == StartLogic.EDGE_SEEK
                                ? "seek" : "restart"));
                executeLiveEdge(act);
                return;
            }
        }
        // Periodic resume save: position was only saved on
        // pause/Back/zap, so a crash/kill/power loss lost the
        // whole watch and auto resume restarted from the old
        // point. Every 10 s while ready; never mid-seek (the
        // reported position is still the pre-seek one).
        if (!live && readyOnce && !seekPending && !gaveUp
                && now - lastSavePosAt >= 10_000) {
            lastSavePosAt = now;
            savePos();
        }
        // Controls hidden (the steady state): rebuilding the
        // info/clock/seek strings every tick was pure waste.
        // showBar() refreshes them the moment they reappear.
        // Visible-controls text at 1x/s even while the
        // watchdog ticks 4x/s pre-ready: rebuilding seek/
        // info/clock strings 4x/s competed with start.
        // showBar() still refreshes instantly on show.
        if (bar != null && bar.getVisibility() == View.VISIBLE
                && now - lastUiTickAt >= 1000) {
            lastUiTickAt = now;
            updateSeekBar(pos);
            updateInfoLine();
            String playLabel = playing ? "Pause" : "Play";
            if (playBtn != null
                    && !playLabel.contentEquals(playBtn.getText()))
                playBtn.setText(playLabel);
            String glyph = playing ? "❚❚" : "▶";
            if (bigGlyph != null
                    && !glyph.contentEquals(bigGlyph.getText()))
                bigGlyph.setText(glyph);
        }

        long tickDelta = lastTickAt > 0
                ? Math.min(2000, Math.max(0, now - lastTickAt)) : 1000;
        lastTickAt = now;
        if (seekPending && playing
                && Math.abs(pos - seekTargetMs) < 3000) {
            // Seek inside the buffer never leaves READY, so
            // no state change fired seekDone: position
            // advancing at the target is the landing proof.
            seekDone();
            pendingSeekMs = 0;
        }
        if (playing && pos > lastPos && lastPos >= 0 && pos - lastPos < 5000) {
            advancingMs += tickDelta;
            playedMs += tickDelta;
            if (!inRebuffer) cleanAdvancingMs += tickDelta;
            stallExtensions = 0; aheadGrowthMs = 0;
            lastAdvanceAt = now;
            // Learn decoder only with picture proven. Engine is
            // per-type manual/default, never learned. Genuine
            // audio-only (radio / audio file: ready, advancing,
            // no video track, not suspect) is proven the same
            // way Quran is; requiring a rendered frame meant
            // radio never earned a fresh retry budget, never
            // cleared a dead mark, never learned its form/UA.
            // hasVideoTrack allocates (getTrackInfo): only
            // at the two healthy thresholds, never per tick.
            // Near-zero peak with bytes flowing proves the
            // tap is in-path and sound absent: that attempt
            // must not reset the retry budget at 5s, or the
            // 12s silent ladder loops forever, never dead.
            boolean silentSuspect = false;
            // Frame proof for the healthy budget reset.
            // Built-in has no frame callback and tunneling
            // frame metadata may not fire, so both are
            // exempt from the stamp -- but advancing audio
            // alone must not earn the reset while the
            // ahead/window evidence is absurd (the frozen
            // photo family): Built-in live duration far
            // past position, Exo tunneling absurd
            // buffered-ahead. Sane evidence keeps the
            // exemption (documented limit: a sane-ahead
            // frozen picture on Built-in/tunneling still
            // earns the reset; no safe frame proof exists
            // there and inventing one false-fires healthy
            // still-scene/radio-logo channels).
            boolean absurdEvidence =
                    StartLogic.absurdAheadMs(tickAheadMs)
                    || (Learn.ENGINE_BUILTIN.equals(engine)
                        && StartLogic.builtinAbsurdWindowMs(
                                durMs(), pos, live && !quran));
            // Built-in static-hash suspect: advancing audio
            // must not earn healthy/worked before the 8s
            // old-scene verdict. Suppressed fired hash
            // (static scene already restarted once) is ok.
            // Alt has no frame callback either: same
            // hash gate, advancing audio on a frozen alt
            // picture must not earn healthy/worked.
            boolean builtinHashOk =
                    !(Learn.ENGINE_BUILTIN.equals(engine)
                        || StartLogic.altEngine(engine))
                    || mpHash == 0 || mpHash == mpHashFired
                    || mpHashSamples < 2
                    || now - mpHashSinceMs < 4000;
            boolean frameRecent = builtinHashOk
                    && (!renderedFrame || quran
                    || (!Learn.ENGINE_EXO.equals(engine)
                        && !absurdEvidence)
                    || (StartLogic.tunnelingAllowed(
                            tunnelingSetting(),
                            StartLogic.effectiveSpeed(speed,
                                    runtimeSpeedReset), swAudio)
                        && !absurdEvidence)
                    || lastFrameAtMs == 0
                    || now - lastFrameAtMs < 5000);
            // Dropped 50+ this attempt: audio-clock advance
            // is not healthy proof (decoder cannot keep up,
            // photo 2026-12-30). Clean stretch re-earns it.
            boolean droppedOk = StartLogic.droppedHealthyOk(
                    StartLogic.dropGateTotal(
                            dropEvidenceTotal,
                            droppedFramesTotal),
                    msSinceSignificantDrop(now),
                    advancingMs,
                    dropWindow.count(now, 10000));
            boolean healthyProof = !silentSuspect && frameRecent
                    && droppedOk
                    && (StartLogic.pictureProven(
                    renderedFrame, quran)
                    || (readyOnce && !audioOnlySuspect
                            && ((!learnedDone
                                    && advancingMs >= 5000)
                                    || (!healthDone
                                            && advancingMs
                                                    >= 16000))
                            && !hasVideoTrack()));
            if (advancingMs >= 5000 && !learnedDone
                    && healthyProof) {
                learnedDone = true;
                if (!renderedFrame && !quran) learnFormUa();
                // Software video learned only once it has
                // actually played healthy: learning at claim
                // time pinned SW forever even when the SW
                // attempt also hung and another step won.
                if (videoSwFallback && !quran
                        && StartLogic.actualVideoSw(
                                videoDecoder, videoSwFallback)
                        && StartLogic.swLearnOk(
                                StartLogic.dropGateTotal(
                                        dropEvidenceTotal,
                                        droppedFramesTotal),
                                dropWindow.count(now, 30000),
                                msSinceSignificantDrop(now),
                                videoH)
                        && Learn.ENGINE_EXO.equals(engine))
                    Learn.rememberVideoSw(store, keys.get(idx));
                // Proven healthy after a clean stretch:
                // evidence clears and the dropped ladder
                // re-arms for a later incident in this
                // watch (drip evasion was healthy resetting
                // WHILE dropping; droppedOk blocks that).
                clearDropEvidence();
                // Budget reset separate below: cumulative
                // advancing across rebuffers laundered it.
                // Only sustained healthy proof earns worked
                // (valid picture/audio + advancing, gated
                // by healthyProof above).
                if (StartLogic.workedEarned(true,
                        healthyProof)) {
                    workedThisOpen = true;
                    if (!StartLogic.altEngine(engine)) {
                        Learn.rememberWorked(store,
                                keys.get(idx));
                        Learn.rememberWorkedEngine(store,
                                keys.get(idx), engine);
                    }
                }
                // Auto test: keep the option's try count
                // for the winner report; the healthy reset
                // would rewrite every winner as try 1.
                if (!autoTestActive)
                    attemptsThisItem = 1; // this incident only
                if (false)
                        if (!quran
                        && Learn.ENGINE_EXO.equals(engine))
                    Learn.rememberMaterial(store,
                            keys.get(idx), safePlayer,
                            StartLogic.learnFfmpegAudio(swAudio,
                                    audioDecoder, audioMime),
                            audioMime.length() > 0);
            }
            if (!budgetResetDone && healthyProof
                    && StartLogic.healthyBudgetProof(
                            cleanAdvancingMs, 0,
                            // Proxy ring bank is ours, the
                            // player's internal bank is
                            // unknown: 10s clean advancing
                            // is the proof, not ring size.
                            builtinProxyActive ? -1
                                    : tickAheadMs,
                            StartLogic.rebufferResumeMs(
                                    cushionMs, rebufferCount),
                            frameRecent)) {
                budgetResetDone = true;
                reconnects = 0;
                rebufferCount = 0;
                if (!autoTestActive) attemptsThisItem = 1;
            }
            if (advancingMs >= 16000 && !healthDone
                    && healthyProof) {
                healthDone = true;
                Learn.clearDead(store, keys.get(idx)); // healthy again
                // Confirm/clear needs-engine candidate; never
                // while the silent-audio switch line is up
                // (picture healthy, sound proven absent).
                if (!quran && (audioLine == null
                        || audioLine.getVisibility()
                                != View.VISIBLE))
                    Learn.confirmNeedsOnHealthy(store,
                            keys.get(idx), engine);
            }
        } else if (userPaused) {
            lastAdvanceAt = now;
        }
        lastPos = pos;

        if (userPaused) return;
        // Counted retry waiting out backoff: watchdog must not
        // claim another retry for the same failure (stall /
        // start-timeout / no-picture during the wait).
        if (reconnectPending) { lastAdvanceAt = now; return; }

        // Automatic buffer tuning while playing (every ~5s): shrink
        // after long clean playback with plenty ahead; adjust for
        // network headroom. In place, never a restart.
        if (readyOnce && playing && !inRebuffer
                && !StartLogic.absurdAheadMs(tickAheadMs)
                && Learn.ENGINE_EXO.equals(engine)
                && Learn.manualBufferMs(store) == 0
                && StartLogic.playerTestCushionAdaptAllowed(
                        pt())
                && now - lastAdaptAt > 15000) {
            lastAdaptAt = now;
            int adapted = StartLogic.shrinkCushionOnClean(cushionMs,
                    now - cleanSinceMs, bufferedAheadMs(),
                    cushionTierMs);
            if (adapted > cushionMs) cushionGrown = true;
            if (adapted != cushionMs) {
                cushionMs = adapted;
                applyCushion(true);
                cleanSinceMs = now; // next shrink needs another clean stretch
            } else applyCushion(false); // byte cap follows real bitrate
        }
        if (autoTestActive && autoTestTick(now)) return;
        // Built-in real-buffer resume hold verdict.
        if (builtinHoldActive) builtinHoldTick(now);
        // Built-in old scene (Ahmed 2026-12-31): picture
        // frozen, audio/position advancing, so stall and
        // drift never fired and it hung on the old scene.
        // Frame-hash proof, sampled 1x/2s, ladder inside
        // the retry budget, never auto-switch.
        // Genuine radio exempt, NOT the missing-video
        // suspect: suspect is now every Live TV channel,
        // and gating frozen on it disabled frozen
        // detection exactly there (SW plain playing,
        // ahead 15s, dropped 0, picture hung).
        // v204 isolated slow channels: cadence mismatch
        // (24fps@60Hz, no 48Hz mode) stops continuous
        // PixelCopy hash after 3 early samples per
        // attempt; matching/unknown channels keep 2s
        // sampling untouched. Frozen-with-audio on a
        // mismatch channel then relies on stall/drift.
        boolean hashCadenceStop = mpHashTotalSamples >= 3
                && StartLogic.slowCadenceChannel(
                        videoFps, displayRateHz);
        // fps is measured after start: bypass/restore the
        // LoudnessEnhancer when cadence verdict changes.
        boolean cadenceBypass = StartLogic
                .cadenceEffectBypass(videoFps,
                        displayRateHz);
        if (cadenceBypass != cadenceEffectBypassed
                && mp != null && mpPrepared) {
            cadenceEffectBypassed = cadenceBypass;
            int sess = currentSessionId();
            if (sess > 0) applyBoost(sess);
            trace(cadenceBypass
                    ? "slow cadence: normalize bypass"
                    : "cadence ok: normalize restored");
        }
        if (!quran && !genuineAudioOnly && surfaceReady
                && !seekPending && readyOnce && renderedFrame
                && (playing || mpBuffering)
                && mp != null && mpPrepared
                && !mpHashSampling && !hashCadenceStop
                && now - mpHashSampleAtMs >= 2000) {
            mpHashSampleAtMs = now;
            mpHashTotalSamples++;
            mpHashSampling = true;
            final android.media.MediaPlayer owner = mp;
            final String hashEngine = engine;
            final int atIdx = idx;
            Ui.sampleFrameHash(surface, ui, hash -> {
                mpHashSampling = false;
                if (hash == 0 || gaveUp || !resumed
                        || userPaused || reconnectPending
                        || mp != owner
                        || idx != atIdx
                        || !hashEngine.equals(engine))
                    return;
                long t = System.currentTimeMillis();
                long p2 = curPosMs();
                if (hash != mpHash) {
                    if (hash != mpHashFired) mpHashFired = 0;
                    mpHash = hash; mpHashSinceMs = t;
                    mpHashPosMs = p2; mpHashSamples = 1;
                    return;
                }
                mpHashSamples++;
                if (hash != mpHashFired
                        && StartLogic.builtinOldSceneFrozen(
                                mpHashSamples,
                                t - mpHashSinceMs,
                                p2 - mpHashPosMs)) {
                    mpHashFired = hash;
                    mpHash = 0; mpHashSamples = 0;
                    String why = "picture frozen, audio "
                            + "playing (frozen picture; "
                            + "old scene)";
                    lastErrorHint = " " + why;
                    trace("old scene frozen picture "
                            + "(" + engine + ")");
                    msg.setText(retryStatusText());
                    ladder(why, KIND_RUNTIME);
                }
            });
        }
        // Stall: playing (or stuck buffering) but position frozen.
        boolean buffering = mpBuffering;
        boolean shouldPlay = playing || buffering
                || (readyOnce && mpPrepared);
        // Rebuffer time is not stall time (v0.9.201: 7.2s
        // rebuffer ended and the 8s stall clock restarted
        // the channel that same second).
        long frozenMs = StartLogic.stallFrozenMs(
                now - lastAdvanceAt,
                buffering ? -1
                        : (rebufferEndAtMs > 0
                                ? now - rebufferEndAtMs : -1));
        if (surfaceReady && readyOnce && shouldPlay
                && frozenMs > (seekPending
                        ? StartLogic.seekStallLimitMs(live)
                        : StartLogic.stallLimitMs(live, buffering,
                                Learn.ENGINE_BUILTIN.equals(engine)))) {
            // Bank still growing toward resume: filling
            // across a segment gap is not a stall.
            // Reconnecting discarded the partial bank.
            if (buffering && !seekPending
                    && !StartLogic.stallDue(
                            frozenMs,
                            StartLogic.stallLimitMs(live,
                                    buffering,
                                    Learn.ENGINE_BUILTIN
                                            .equals(engine)),
                            aheadGrowthMs, stallExtensions)) {
                stallExtensions++;
                aheadGrowthMs = 0;
                lastAdvanceAt = now;
                trace("filling, ahead "
                        + StartLogic.formatSeconds(
                                Math.max(0, tickAheadMs)));
                return;
            }
            lastAdvanceAt = now;
            // Post-ready material hang: rendered (or
            // audio-only) with ahead past the resume
            // threshold should have resumed; frozen past
            // the stall limit is decoder/clock, not
            // network. Low ahead stays a plain stall.
            if (Learn.ENGINE_EXO.equals(engine)
                    && !seekPending
                    && tickAheadMs >= StartLogic
                            .stallMaterialAheadMs(cushionMs,
                                    rebufferCount)
                    && (renderedFrame || quran
                            || !hasVideoTrack())) {
                String why = renderedFrame
                        ? "picture rendered but playback "
                                + "stalled (renderer hang)"
                        : "audio stalled with buffer ahead "
                                + "(audio renderer hang)";
                if (renderedFrame && !videoSwFallback
                        && StartLogic.hardwareDecoderName(
                                videoDecoder))
                    videoDecoderSuspect = true;
                lastErrorHint = " " + why;
                msg.setText(retryStatusText());
                ladder(why, KIND_RUNTIME);
                return;
            }
            if (!quran && !renderedFrame && hasVideoTrack()) {
                // Should-be-playing black: no-picture
                // watchdog required playing/buffering, so
                // suppressed/prepared-frozen black reached
                // here instead. Material, not plain stall.
                if (Learn.ENGINE_EXO.equals(engine)
                        && !videoSwFallback
                        && StartLogic.hardwareDecoderName(
                                videoDecoder))
                    videoDecoderSuspect = true;
                lastErrorHint = " no picture";
                msg.setText(retryStatusText());
                ladder("no picture", KIND_NOPICTURE);
                return;
            }
            if (Learn.ENGINE_BUILTIN.equals(engine)
                    && renderedFrame) {
                // Label the death engine-specific so the
                // one-tap switch line shows; shouldMarkDead
                // stays transient via "stall".
                String why = "stall (picture rendered but "
                        + "position frozen)";
                lastErrorHint = " " + why;
                ladder(why, KIND_STALL);
                return;
            }
            lastErrorHint = " stall (position frozen)";
            ladder("stall", KIND_STALL);
            return;
        }
        // Proxy producer already dead before the first
        // upstream byte (HLS 403 wrong form/UA): proven
        // dead, ladder now at tick speed (4x/s pre-ready)
        // instead of the 6s start timeout on a localhost
        // EOF MediaPlayer never errors on (Ahmed
        // v0.9.183: attempt 1 HLS 403 at +0:06, TS
        // picture 9.8s). Ladder funnel adopts the HTTP
        // code for the material decision. Key-guarded:
        // a stale session never ladders a newer channel.
        if (builtinProxyActive && !readyOnce
                && !renderedFrame && !reconnectPending
                && idx >= 0 && idx < keys.size()) {
            BuiltinProxy.Session dps =
                    BuiltinProxy.current();
            if (dps != null && !dps.closed
                    && keys.get(idx).equals(dps.key)
                    && StartLogic
                            .builtinProxyDeadBeforeFirstByte(
                                    dps.producerDone,
                                    dps.upstreamBytes,
                                    readyOnce,
                                    renderedFrame)) {
                lastErrorHint = " DECIDED signal="
                        + "proxy-producer running=true"
                        + " producerDone=true"
                        + " upstreamBytes="
                        + dps.upstreamBytes;
                ladder("timed out waiting for the stream",
                        KIND_ERROR);
                return;
            }
        }
        // Built-in waiting on a surface that never came:
        // start timeout below is surface-gated, so without
        // this deadline it Loading-forever. 3s, then the
        // normal ladder (exact 3, dead text, switch line).
        if (pendingBuiltIn && !surfaceReady
                && pendingSurfaceSinceMs > 0
                && now - pendingSurfaceSinceMs > 3000) {
            pendingBuiltIn = false;
            pendingSurfaceSinceMs = 0;
            ladder("video surface did not start", KIND_ERROR);
            return;
        }
        // Never became ready.
        if (surfaceReady && !readyOnce && now - startAt
                > StartLogic.startTimeoutMs(live, attemptsThisItem,
                        quran, isCatchup())) {
            // Decoder started, no frame, never ready: hardware
            // decoder hung on this file (network alone never
            // initialises a decoder).
            if (!quran && !renderedFrame
                    && StartLogic.hardwareDecoderName(videoDecoder))
                videoDecoderSuspect = true;
            // Rendered but never ready at the timeout (ahead
            // may read 0 on a PTS gap): same renderer hang,
            // same material ladder. Form/UA already proved
            // itself by decoding a frame.
            if (!quran
                    && (Learn.ENGINE_EXO.equals(engine)
                        || StartLogic.altEngine(engine))
                    && StartLogic.renderedNeverReady(
                            renderedFrame, readyOnce)) {
                if (!videoSwFallback
                        && StartLogic.hardwareDecoderName(
                                videoDecoder))
                    videoDecoderSuspect = true;
                String why = "picture rendered but playback "
                        + "never started (renderer hang)";
                lastErrorHint = " " + why;
                msg.setText(retryStatusText());
                ladder(why, KIND_RUNTIME);
                return;
            }
            // Timeout with bytes/tracks/decoder, second
            // time: material hang, not network (photo
            // 2026-12-31 TS ahead 3.7s then HLS, both
            // timeouts, form/UA only). First earned the
            // form escape; now SW/audio/plain steps.
            if (Learn.ENGINE_EXO.equals(engine)
                    && StartLogic.startTimeoutMaterial(
                            readyOnce, renderedFrame,
                            hasVideoTrack(),
                            videoDecoder.length() > 0
                                    || audioDecoder.length() > 0,
                            Math.max(attemptPeakAheadMs,
                                    tickAheadMs),
                            quran, genuineAudioOnly,
                            reconnects)) {
                if (!StartLogic.actualVideoSw(videoDecoder,
                        videoSwFallback))
                    videoDecoderSuspect = true;
                String why = "timed out waiting for the "
                        + "stream (renderer hang)";
                lastErrorHint = " " + why;
                msg.setText(retryStatusText());
                ladder(why, KIND_RUNTIME);
                return;
            }
            ladder("timed out waiting for the stream", KIND_ERROR);
            return;
        }
        // Black screen: ready, video track, but no rendered frame.
        // Checked BEFORE the playing gate: Built-in reports
        // not-playing while buffering a black picture, and that
        // exempted exactly the black channels from reconnect.
        // Suspect both engines: preview ladders a Exo
        // HD/movie item whose video track was dropped, but
        // fullscreen gated the suspect to Built-in, so the
        // same item played black audio-only forever there.
        // Radio/audio-file stay exempt via the suspect.
        if (!quran && surfaceReady && readyOnce
                && !renderedFrame
                && StartLogic.shouldFailNoPicture(readyOnce,
                renderedFrame, audioOnlySuspect
                        || hasVideoTrack(),
                userPaused, playing,
                buffering, advancingMs > 0, now - readyAt, live)) {
            if (!quran && Learn.ENGINE_EXO.equals(engine)
                    && StartLogic.hardwareDecoderName(videoDecoder))
                videoDecoderSuspect = true;
            lastErrorHint = " no picture";
            msg.setText(retryStatusText());
            ladder("no picture", KIND_NOPICTURE);
            return;
        }
        if (!readyOnce || !playing) return;
    }

    private boolean hasVideoTrack() {
        return builtInHasVideo();
    }

    private boolean audioTrackSelected() {
        return false; // no silent-probe arming on Built-in
    }

    private boolean isPlayingNow() {
        if (egyActive && egy != null) return egy.isPlaying();
        try {
            return mp != null && mpPrepared && mp.isPlaying();
        } catch (Exception e) { return false; }
    }

    private long curPosMs() {
        if (egyActive && egy != null)
            return StartLogic.sanePositionMs(
                    egy.posMs(), durMs(), live);
        try {
            long p = mp == null || !mpPrepared ? 0
                    : mp.getCurrentPosition();
            if (remuxActive) {
                // TS position is session-relative;
                // absolute = session start (keyframe
                // at/before the seek target) + player
                // position. This one funnel fixes tick,
                // seek base, resume save and every
                // ladder pendingSeekMs capture.
                BuiltinProxy.Session proxy =
                        BuiltinProxy.current();
                long base = proxy != null
                        ? proxy.startPosMs : 0;
                return StartLogic.sanePositionMs(
                        base + Math.max(0, p), durMs(),
                        live);
            }
            return StartLogic.sanePositionMs(p, durMs(), live);
        } catch (Exception e) { return 0; }
    }

    /** Repeat-skip base: while a seek is pending, Built-in
     *  still reports the old position until onSeekComplete, so
     *  accumulate from the seek target, not the stale position. */
    private long seekBaseMs() {
        return seekPending ? seekTargetMs : curPosMs();
    }

    private long durMs() {
        if (egyActive && egy != null)
            return StartLogic.saneDurationMs(
                    egy.durationMs(), live);
        try {
            if (remuxActive) {
                // MediaPlayer reports no duration for a
                // localhost TS stream; extractor/MPD
                // duration is the truth.
                BuiltinProxy.Session proxy =
                        BuiltinProxy.current();
                if (proxy != null && proxy.durationMs > 0)
                    return StartLogic.saneDurationMs(
                            proxy.durationMs, live);
            }
            long d = mp == null || !mpPrepared ? 0
                    : mp.getDuration();
            if (d < 0) return 0;
            return StartLogic.saneDurationMs(d, live);
        } catch (Exception e) { return 0; }
    }

    /** Seek landed (READY / Built-in onSeekComplete / new
     *  attempt): normal stall patience and resume threshold. */
    private void seekDone() {
        if (seekStartWallMs > 0) {
            lastSeekMs = System.currentTimeMillis()
                    - seekStartWallMs;
            seekStartWallMs = 0;
        }
        seekPending = false;
        seekTargetMs = 0;
        if (msg != null && "Seeking…".equals(msg.getText().toString()))
            msg.setText("");
    }

    /** Every seek input funnels here (seek bar, ± pills/buttons,
     *  remote Up/Down, media FF/REW), both engines. Seek
     *  fixes: in-place seek on the cue index (cue-less
     *  Matroska is Unseekable and seek reset to 0),
     *  TS/MPEG-form VOD restarts on the original container,
     *  seek tolerance + fast resume (load control), watchdog
     *  patience while seekPending with a cue-indexed stall
     *  fallback at the target, and a seek before ready /
     *  during retry backoff / after dead is queued as the
     *  restart position instead of being dropped or toasted. */
    private void seekToMs(long ms) {
        seekStartWallMs = System.currentTimeMillis();
        if (egyActive && egy != null) {
            if (!live) {
                seekPending = true;
                seekTargetMs = Math.max(0, ms);
                pendingSeekMs = seekTargetMs;
                if (msg != null) msg.setText("Seeking\u2026");
                egy.seekToMs(seekTargetMs);
            }
            showBar();
            return;
        }
        if (live) return; // live-edge jump is jumpLiveEdge, not seek
        long dur = durMs();
        long target = Math.max(0, ms);
        if (dur > 0) target = Math.min(target, dur);
        seekPending = true;
        seekTargetMs = target;
        graceFrozenFrame(); // seek gap is not frozen
        // Intentional user seek ends resume protection; the
        // resume-landing retry seeks to the guard target
        // itself and keeps it until it lands.
        if (target != resumeGuardMs) resumeGuardMs = 0;
        // Queued target survives a stall ladder: reconnect
        // initial-seeks here, never back to the pre-seek
        // position. Cleared when the seek lands (READY /
        // onSeekComplete / advancing at target in tick).
        pendingSeekMs = target;
        trace("seek to " + fmtTime(target));
        lastPos = -1;
        lastAdvanceAt = System.currentTimeMillis();
        if (inRebuffer) rebufferSinceMs = lastAdvanceAt;
        if (msg != null) {
            String m = msg.getText().toString();
            if (m.length() == 0 || m.startsWith("Buffering")
                    || m.startsWith("Seeking"))
                msg.setText("Seeking\u2026");
        }
        // Movie/series on an invented TS/MPEG form cannot
        // seek (no index, Range ignored -> discarding from
        // the start, buffering forever): restart on the
        // original container at the target. Manual seek,
        // retry budget untouched, same engine.
        boolean toOriginal = StartLogic
                .playerTestHoldFormatExt(pt()).isEmpty()
                && StartLogic.seekNeedsOriginalContainer(
                        formLive(), quran,
                        urls.get(idx),
                        StartLogic.AUTO_FORMAT,
                        fmtIdx, allowedFormats());
        try {
            if (gaveUp) {
                // Dead after 3 retries: a seek is the user asking
                // again -- restart at the target, fresh budget,
                // same engine (never auto-switch).
                gaveUp = false;
                reconnects = 0;
                attemptsThisItem = 0;
                resetZap(); // manual restart: fresh zap
                resetRecovery();
                resetFormAndUa();
                if (toOriginal) fmtIdx = 0;
                pendingSeekMs = target;
                startEngine();
                seekPending = true;
                seekTargetMs = target;
                if (msg != null) msg.setText("Seeking\u2026");
                return;
            }
            if (reconnectPending) {
                // Counted retry waiting out backoff: the restart
                // initial-seeks to pendingSeekMs, so queue there
                // instead of seeking the dying player.
                if (toOriginal) fmtIdx = 0;
                pendingSeekMs = target;
                return;
            }
            if (remuxActive) {
                // Seek = new remux session at the
                // target (extractor/DASH segment skip),
                // manual, retry budget untouched, same
                // Built-in player.
                pendingSeekMs = target;
                attemptsThisItem = reconnects;
                BuiltinProxy.closeCurrent();
                startEngine();
                seekPending = true;
                seekTargetMs = target;
                if (msg != null) msg.setText("Seeking\u2026");
                lastAdvanceAt = System.currentTimeMillis();
                return;
            }
            if (toOriginal) {
                fmtIdx = 0;
                pendingSeekMs = target;
                attemptsThisItem = reconnects; // invariant
                startEngine();
                seekPending = true;
                seekTargetMs = target;
                if (msg != null) msg.setText("Seeking\u2026");
                lastAdvanceAt = System.currentTimeMillis();
                return;
            }
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                if (mp == null || !mpPrepared) {
                    // seekTo before prepared is an invalid-
                    // state call (-38/0, Error state);
                    // onPrepared applies pendingSeekMs.
                    return;
                }
                mp.seekTo((int) target);
            }

        } catch (Exception e) {
            seekDone();
            pendingSeekMs = 0;
            lastErrorHint = " " + e.getClass().getSimpleName()
                    + ": " + e.getMessage();
            logError("Seek failed", "target " + fmtTime(target));
            Ui.toast(this, "Seek not supported on this stream",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** One speed apply attempt; returns applied speed
     *  or NaN on throw/reject, never throws. */
    private float trySetSpeed(float eff, boolean mute) {
        try {
            PlaybackParams pp = new PlaybackParams()
                    .setSpeed(eff).setPitch(1f);
            if (mute) pp.setAudioFallbackMode(
                    PlaybackParams
                            .AUDIO_FALLBACK_MODE_MUTE);
            mp.setPlaybackParams(pp);
            return mp.getPlaybackParams().getSpeed();
        } catch (Throwable t) {
            trace("speed apply rejected"
                    + (mute ? " (mute)" : "") + ": "
                    + t.getClass().getSimpleName());
            return Float.NaN;
        }
    }

    private void setSpeedNow() {
        try {
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                // PlaybackParams is API 23+: unguarded it
                // crashed Android 5/6 (forced Built-in) with
                // NoClassDefFoundError, not caught below.
                if (mp != null && mpPrepared
                        && android.os.Build.VERSION.SDK_INT >= 23) {
                    float eff = StartLogic.effectiveSpeed(
                            speed, runtimeSpeedReset);
                    float cur = Float.NaN;
                    try {
                        cur = mp.getPlaybackParams()
                                .getSpeed();
                    } catch (Throwable ignored) { }
                    // No 1.00x call: it engages the vendor
                    // time-stretch audio clock (slow
                    // motion, StartLogic note).
                    if (StartLogic.builtinSpeedCallNeeded(
                            eff, cur)) {
                        // A vendor THROW here jumped
                        // straight to the toast: verify/
                        // mute/paused/remux ladder never
                        // ran (v206 speed still can't).
                        // Throw = rejection, ladder on.
                        float after = trySetSpeed(eff, false);
                        // MP4 passthrough audio: pitch
                        // correction cannot apply, vendor
                        // silently kept 1.00x (Ahmed 2x
                        // not applied). Retry once with
                        // audio fallback mute so speed
                        // applies; still wrong = truthful
                        // reset below via exception path.
                        if (StartLogic.speedVerifyRetry(
                                eff, after)) {
                            after = trySetSpeed(eff, true);
                            if (StartLogic.speedVerifyRetry(
                                    eff, after)) {
                                // Paused apply: some vendor
                                // players only accept params
                                // stopped/paused.
                                boolean wasPlaying = false;
                                try {
                                    wasPlaying = !userPaused
                                            && mp.isPlaying();
                                    if (wasPlaying) mp.pause();
                                    after = trySetSpeed(
                                            eff, true);
                                } catch (Throwable ignored) {
                                } finally {
                                    if (wasPlaying) try {
                                        mp.start();
                                    } catch (Throwable ignored) { }
                                }
                            }
                            if (StartLogic.speedVerifyRetry(
                                    eff, after)) {
                                // Still blocked (v205 MP4
                                // passthrough/unknown audio):
                                // VOD remux once at position,
                                // speed pick kept, reapplied
                                // on prepared. Else truthful
                                // reset via exception path.
                                if (!userPaused
                                        && StartLogic
                                                .speedRemuxWorth(
                                                        live, quran,
                                                        remuxActive,
                                                        vodRemuxDone,
                                                        eff)) {
                                    builtinTransformFlipDone
                                            = true;
                                    vodRemuxArmed = true;
                                    vodRemuxDone = true;
                                    manualHoldAudioFfmpeg = 1;
                                    swAudio = true;
                                    if (pendingSeekMs == 0)
                                        pendingSeekMs
                                                = curPosMs();
                                    trace("speed not applied:"
                                            + " VOD remux rescue at "
                                            + fmtTime(
                                                    pendingSeekMs));
                                    if (claimRetry(
                                            "speed remux")) {
                                        msg.setText(
                                                retryStatusText());
                                        scheduleRetryStart(
                                                true, false);
                                        return;
                                    }
                                    vodRemuxArmed = false;
                                    trace("speed remux:"
                                            + " retry not claimed");
                                }
                                throw new IllegalStateException(
                                        "speed not applied");
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Some live streams/boxes reject speed on the
            // platform player: fall back to truthful 1.00x
            // instead of a label the player never applied.
            if (speed != 1f && !runtimeSpeedReset) {
                runtimeSpeedReset = true;
                if (speedBtn != null)
                    speedBtn.setText(speedLabel());
                Ui.toast(this, "Speed not supported on this stream",
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    /**
     * True end of media only — drops/errors go through ladder()
     * reconnect and never reach here, so a drop cannot skip/finish.
     * Quran: next surah, wrap to first and repeat all by default.
     * Series: auto-next episode. Movie end: controls + message,
     * never a black dead end.
     */
    private void onEnded(boolean builtin) {
        if (remuxActive && !live) {
            BuiltinProxy.Session proxy =
                    BuiltinProxy.current();
            long dur = durMs();
            if (proxy != null && !proxy.endedCleanly
                    && dur > 0
                    && curPosMs() < dur - 15000) {
                // Upstream dropped mid-movie: ladder
                // reconnects at position, never marks
                // watched / auto-nexts.
                if (pendingSeekMs == 0)
                    pendingSeekMs = curPosMs();
                ladder("stream ended early", KIND_ENDED);
                return;
            }
        }
        int act = StartLogic.endAction(live, repeatMode, idx,
                urls.size(), quran || contentKind == 3);
        // True end = watched, even when duration was unknown
        // (watched count stayed 0). Ladder = drop, not finished.
        if (!live && act != StartLogic.END_LADDER
                && !getIntent().getBooleanExtra("noResume", false)
                && idx >= 0 && idx < keys.size()) {
            store.markWatched(keys.get(idx));
            // savePos() below / in zapTo would re-store the end
            // position (duration unknown = no last-minute
            // guard) and resurrect the resume point just
            // cleared: finished stays finished.
            endedIdx = idx;
        }
        switch (act) {
            case StartLogic.END_REPEAT_ONE:
                endedIdx = -1; // replaying: saves count again
                try {
                    graceFrozenFrame();
                    if (remuxActive) seekToMs(0);
                    else if (mp != null) { mp.seekTo(0); mp.start(); }
                } catch (Exception ignored) { }
                return;
            case StartLogic.END_NEXT:
                savePos(); zap(1); return;
            case StartLogic.END_WRAP:
                savePos();
                msg.setText(quran ? "↺ Repeating list…"
                        : "↺ Repeating…");
                zapTo(0); return;
            case StartLogic.END_LADDER:
                ladder("stream ended", KIND_ENDED); return;
            default:
                savePos();
                msg.setText("Finished — Previous / Next, "
                        + "MENU, or Back to list.");
                showBar();
        }
    }

    private void zap(int dir) {
        // No dead-channel bypass (Ahmed 2026-12-29):
        // Previous/Next lands on the neighbour, dead-marked
        // or not. Manual play clears the mark if it revives.
        zapTo(StartLogic.zapIndex(idx, dir, urls.size()));
    }

    private void zapTo(int n) {
        if (n < 0 || n >= urls.size()) return;
        stopAutoTest(false); // manual zap ends Auto
        savePos();
        if (n != idx) prevIdx = idx;
        startFresh(n, n == idx);
        // Auto-next / zap counts as watching (Continue must show
        // the episode actually reached, not only the first opened).
        store.addHistory(keys.get(n), names.get(n),
                getIntent().getIntExtra("kind", live ? 0 : 1));
        showBar();
    }

    private void toggle() {
        if (egyActive && egy != null) {
            egy.togglePause();
            userPaused = egy.isPaused();
            if (userPaused) savePos();
            showBar();
            return;
        }
        if (gaveUp) { startFresh(idx, true); showBar(); return; }
        // Pause during retry backoff: player is stopped/
        // cleared, isPlayingNow is false, so the resume
        // branch below would play() a cleared player and
        // the delayed retry would restart anyway.
        if (reconnectPending && !userPaused) {
            userPaused = true;
            pausedRetryRemainingMs =
                    StartLogic.remainingRetryMs(
                            reconnectDeadlineMs,
                            System.currentTimeMillis());
            pausedAtMs = System.currentTimeMillis();
            captureDropClocksForPause();
            // Silent-retry backoff left the player running.
            try {
                if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    builtinHealthy = false;
                    if (mp != null && mpPrepared && mp.isPlaying())
                        mp.pause();
                }
            } catch (Exception ignored) { }
            savePos();
            showBar();
            return;
        }
        try {
            if (isPlayingNow()) {
                userPaused = true;
                pausedAtMs = System.currentTimeMillis();
                captureDropClocksForPause();
                if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    builtinHealthy = false; // paused: no hand-back
                    if (mp != null) mp.pause();
                }
                savePos();
            } else {
                userPaused = false;
                shiftDropClocksForPause();
                claimAudioAfterPrepare(); // resume = audible again
                // Resume after pause-during-backoff: player was
                // cleared for the retry, play() does nothing.
                // Restart same engine/form at pending position.
                if (reconnectPending) {
                    // Unpause during backoff waits the
                    // remaining exact time, try N shown.
                    pausedAtMs = 0;
                    rescheduleRetryRemaining();
                    showBar();
                    return;
                }
                if (playerCleared) {
                    pausedAtMs = 0;
                    startEngine();
                    showBar();
                    return;
                }
                // Live resume after a real pause: jump to the
                // current scene, never play the buffered old one.
                // VOD/Quran resume at the paused position.
                long pausedMs = pausedAtMs > 0
                        ? System.currentTimeMillis() - pausedAtMs : 0;
                pausedAtMs = 0;
                if (jumpLiveEdge(pausedMs, false)) {
                    refirePendingDropLadder();
                    showBar();
                    return;
                }
                stampLiveAnchor(curPosMs(), 0);
                // Fresh watcher clocks: a long pause must not look like
                // no-picture/silent/stall the moment playback resumes.
                readyAt = startAt = lastAdvanceAt = System.currentTimeMillis();
                lastPos = -1;
                if (Learn.ENGINE_BUILTIN.equals(engine)) {
                    // Still preparing: onPrepared starts it
                    // (userPaused just cleared); start() now
                    // would be the -38/0 invalid-state error.
                    if (mp != null && mpPrepared) {
                        mp.start(); builtinHealthy = true;
                    }
                }
                refirePendingDropLadder();
            }
        } catch (Exception ignored) { }
        showBar();
    }

    private String speedLabel() {
        // Truthful during recovery: runtimeSpeedReset plays
        // 1.00x even though the user pick is kept in speed.
        return String.format(Locale.US, "Speed: %.2fx",
                StartLogic.effectiveSpeed(speed, runtimeSpeedReset));
    }

    private boolean speedUnsupported() {
        if (egyActive) return false; // engine clock speed
        // Built-in speed needs PlaybackParams (API 23+).
        // Android 5/6 are forced Built-in: say so instead
        // of showing a speed that never applies.
        return Learn.ENGINE_BUILTIN.equals(engine)
                && android.os.Build.VERSION.SDK_INT < 23;
    }

    /** Speed opens a small semi-dark list (Ahmed 2026-12-16:
     *  smaller, NOT 100% transparent): values only (0.50x...),
     *  no redundant "Speed:" labels/title/radio circles. */
    private void speedDialog() {
        if (speedUnsupported()) {
            Ui.toast(this,
                    "Speed not supported on this Android version",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[StartLogic.SPEEDS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = StartLogic.speedMenuLabel(
                    StartLogic.SPEEDS[i]);
        android.app.AlertDialog d = Ui.showCyclic(Ui.dialog(this)
                .setSingleChoiceItems(labels,
                        StartLogic.speedIndex(speed), (dd, w) -> {
                    dd.dismiss();
                    speed = StartLogic.SPEEDS[w];
                    runtimeSpeedReset = false;
                    lastSeekGraceAtMs =
                            System.currentTimeMillis();
                    if (speedBtn != null)
                        speedBtn.setText(speedLabel());
                    if (egyActive && egy != null)
                        egy.setSpeed(speed);
                    else setSpeedNow();
                    showBar(); // label shows speed; toast overlapped controls
                }));
        // Compact + semi-dark over the picture (Ahmed photo:
        // panel painted nothing, rows/radio circles huge).
        // Run now AND post: post wins over Ui.styleDialog's
        // queued row restyle, now covers rows already bound.
        // Semi-dark paints on the LIST itself too, so it shows
        // even if the window background does not repaint.
        android.widget.ListView lv = d.getListView();
        if (lv != null) {
            Runnable compact = () -> {
            try {
                int panel = android.graphics.Color
                        .argb(235, 18, 20, 25);
                android.view.Window win = d.getWindow();
                if (win != null) {
                    win.setDimAmount(0.35f);
                    win.setBackgroundDrawable(Ui.round(this,
                            panel, Ui.LINE, 12));
                    win.setLayout(Ui.dp(this, 148),
                            android.view.ViewGroup.LayoutParams
                                    .WRAP_CONTENT);
                    clearPanelBg(win.getDecorView());
                    win.getDecorView().invalidate();
                }
                lv.setBackground(Ui.round(this, panel,
                        Ui.LINE, 12));
                lv.setCacheColorHint(panel);
                lv.setDivider(new android.graphics.drawable
                        .ColorDrawable(android.graphics.Color
                                .argb(50, 255, 255, 255)));
                lv.setDividerHeight(Math.max(1, Ui.dp(this, 1)));
                lv.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                        Ui.dp(this, 4), Ui.dp(this, 4));
                for (int i = 0; i < lv.getChildCount(); i++) {
                    android.view.View row = lv.getChildAt(i);
                    if (row instanceof android.widget.TextView) {
                        android.widget.TextView t =
                                (android.widget.TextView) row;
                        t.setTextSize(13);
                        t.setGravity(android.view.Gravity.CENTER);
                        t.setMinHeight(Ui.dp(this, 32));
                        t.setPadding(Ui.dp(this, 8), Ui.dp(this, 2),
                                Ui.dp(this, 8), Ui.dp(this, 2));
                        // No big radio circles: checked row's
                        // accent fill already shows the speed.
                        if (t instanceof android.widget
                                .CheckedTextView)
                            ((android.widget.CheckedTextView) t)
                                    .setCheckMarkDrawable(
                                            (android.graphics.drawable
                                                    .Drawable) null);
                    }
                }
            } catch (Exception ignored) { }
            };
            compact.run();
            lv.post(compact);
        }
    }

    /** Platform dialog panels are opaque; clear them so only the
     *  translucent window background paints (speed menu). */
    private static void clearPanelBg(android.view.View v) {
        if (v instanceof android.view.ViewGroup) {
            v.setBackgroundColor(0);
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                clearPanelBg(g.getChildAt(i));
        }
    }


    private void toggleAspect() {
        fill = !fill;
        Learn.rememberAspect(store, keys.get(idx), fill);
        // Persist as the default too, so the next channel/movie
        // opens the same way instead of reverting.
        store.setPlayerSetting(egyActive ? "EgyMayor Player"
                : "Built-in", "aspect", AspectLogic.label(fill));
        if (aspectBtn != null) aspectBtn.setText(AspectLogic.label(fill));
        applyAspect();
        Ui.toast(this, AspectLogic.label(fill),
                Toast.LENGTH_SHORT).show();
        showBar();
    }

    private int aspectRetries;
    // Last scaling mode set on this player instance:
    // re-calling setVideoScalingMode on every layout/
    // size callback can reset the vendor renderer path
    // mid-play; only a real mode/player change sets it.
    private android.media.MediaPlayer scalingModeMp;
    private int scalingModeSet = -1;
    private void setScalingModeOnce(int mode) {
        if (mp == null) return;
        if (mp == scalingModeMp && mode == scalingModeSet)
            return;
        try {
            mp.setVideoScalingMode(mode);
            scalingModeMp = mp;
            scalingModeSet = mode;
        } catch (Throwable ignored) { }
    }

    private void applyAspect() {
        // Scaling mode first, even if the surface is not laid
        // out yet: Fill crop-scales to cover, Fit fits.
        // Cover-surface sizing letterboxed again (v197).
        // Called on prepared/video-size/toggle/carry/root
        // resize, so a fresh/reset/carried player is covered.
        if (surface == null || surface.getParent() == null) {
            setScalingModeOnce(AspectLogic.scalingMode(fill));
            return;
        }
        FrameLayout parent = (FrameLayout) surface.getParent();
        int pw = parent.getWidth(), ph = parent.getHeight();
        // Crop only on real aspect mismatch (AspectLogic):
        // equal-aspect Fill stays FIT, film Fill fills.
        setScalingModeOnce(AspectLogic.scalingMode(
                fill, videoW, videoH, pw, ph));
        if (pw == 0 || ph == 0) {
            // Delayed + capped: immediate repost spun the main
            // looper when the surface stayed detached/hidden.
            if (++aspectRetries <= 40)
                ui.postDelayed(this::applyAspect, 50);
            return;
        }
        aspectRetries = 0;
        // Fill sizes to the whole screen even before the video
        // size is known, so a zap never shows the last item's
        // Fit box while buffering.
        int[] s = AspectLogic.surfaceSize(fill, videoW, videoH, pw, ph);
        // Never re-layout the surface to the size it already has:
        // repeated SurfaceView resizes after the decoder started
        // leave Allwinner OMX rendering to a dead surface (black
        // picture, audio playing). Only a real size change resizes.
        ViewGroup.LayoutParams cur = surface.getLayoutParams();
        if (cur != null && cur.width == s[0] && cur.height == s[1]) return;
        surface.setLayoutParams(new FrameLayout.LayoutParams(
                s[0], s[1], Gravity.CENTER));
    }

    private void savePos() {
        if (live || keys == null || idx < 0 || idx >= keys.size()) return;
        if (idx == endedIdx) return; // finished: no resurrection
        if (getIntent().getBooleanExtra("noResume", false)) return;
        // Exit during a seek: the target is the position,
        // not the stale pre-seek one.
        long pos = seekPending && seekTargetMs > 0
                ? seekTargetMs : curPosMs();
        // Resume not landed yet (started 0:03 for 12:28):
        // never overwrite the stored point with the early
        // position. Landed = guard clears here too.
        if (StartLogic.resumeSaveBlocked(pos, resumeGuardMs))
            return;
        if (StartLogic.resumeLanded(pos, resumeGuardMs))
            resumeGuardMs = 0;
        // Never wipe a stored resume point on pos 0: dead /
        // external / retry-backoff stop+clear the player, so
        // onPause/Back then saved 0 over a real resume.
        // Explicit Play-from-start clears in Main first.
        if (pos <= 0) return;
        store.setResume(keys.get(idx), pos, durMs());
    }

    // ------------------------------------------------------------------
    // Pickers: engine, tracks, boost, brightness
    // ------------------------------------------------------------------
    /** Top-bar buttons only: shorter, tighter padding. */
    private int topBarWidthDp() {
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        return Math.round(dm.widthPixels / dm.density);
    }

    private void compactTopButton(Button b) {
        int w = topBarWidthDp();
        b.setTextSize(StartLogic.topBarButtonTextSp(w));
        b.setIncludeFontPadding(false);
        // Never ellipsise a top-bar label (Player showed
        // clipped); sizing above makes room instead.
        b.setEllipsize(null);
        b.setSingleLine(true);
        b.setMinHeight(Ui.dp(this, 32));
        b.setMinimumHeight(Ui.dp(this, 32));
        int pad = StartLogic.topBarButtonPadDp(w);
        b.setPadding(Ui.dp(this, pad), Ui.dp(this, 2),
                Ui.dp(this, pad), Ui.dp(this, 2));
    }

    private void updateEngineBtn() {
        if (engineBtn != null) engineBtn.setText(StartLogic.PLAYER_LABEL);
        updateTopButtons();
        updateInfoLine();
    }

    /** Top-bar Buffer label, set-if-changed so the bar
     *  never ghosts/reflows on every tick. */
    private void updateTopButtons() {
        if (bufferBtn != null
                && !"Buffer".equals(bufferBtn.getText().toString()))
            bufferBtn.setText("Buffer");
    }

    /** Buffer size drop list (Ahmed, top bar): Auto learned,
     *  or fixed cushion ahead. Applies in place on Exo
     *  (same player/connection, no restart, position kept);
     *  Built-in buffer is platform-owned, so the size applies
     *  to Exo + preview. Startup threshold unchanged. */
    private void pickBuffer() {
        String cur = store.playerSetting("Built-in", "buffer_cushion_ms", "");
        int sel = StartLogic.bufferIndex(cur);
        String[] labels = new String[
                StartLogic.BUFFER_LABELS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = i == 0
                    ? "Auto (learned, now "
                            + StartLogic.formatSeconds(cushionMs)
                            + ")"
                    : StartLogic.BUFFER_LABELS[i] + " ahead";
        Ui.showCyclic(Ui.dialog(this).setTitle("Buffer size")
                .setSingleChoiceItems(labels, sel, (d, w) -> {
                    d.dismiss();
                    int ms = StartLogic.BUFFER_VALUES_MS[w];
                    store.setPlayerSetting("Built-in", "buffer_cushion_ms",
                            ms > 0 ? Integer.toString(ms) : "");
                    if (ms > 0) {
                        cushionMs = ms;
                        cushionGrown = false;
                    } else {
                        // Back to Auto: learned cushion + tier.
                        cushionMs = Learn.autoCushionMs(store,
                                keys.get(idx), acctKey);
                        if (cushionTierMs > 0)
                            cushionMs = StartLogic
                                    .applyQualityCushion(cushionMs,
                                            cushionTierMs, false);
                    }
                    if (egyActive && egy != null) {
                        store.setPlayerSetting("EgyMayor Player",
                                "buffer_cushion_ms",
                                Integer.toString(cushionMs));
                        egy.setCushionMs(cushionMs);
                    } else applyCushion(false);
                    msg.setText("Buffer: " + StartLogic.bufferLabel(
                            store.playerSetting("Built-in", "buffer_cushion_ms", ""),
                            cushionMs)
                            + (Learn.ENGINE_EXO.equals(engine)
                                    ? "" : " (Built-in auto hold)"));
                    updateTopButtons();
                    showBar();
                }));
    }

    /** Title set-if-changed + full bar repaint: repeated
     *  setText with height changes over the video surface
     *  left ghost/overlapping old title text (Ahmed). */
    private void setPlayerTitle(String t) {
        pendingTitle = t; // replayed by deferred buildControls
        if (title == null) return;
        if (!t.equals(title.getText().toString())) title.setText(t);
        if (topBar != null) {
            topBar.requestLayout();
            topBar.invalidate();
        }
    }

    private void updateInfoLine() {
        if (infoTv == null) return;
        // Ahmed: start/response + clock first line; resolution
        // + player + type one line; V and A decoder SW/HW
        // same full line, always shown. Built-in reports no
        // decoder name on his box, so the applied mode
        // (V HW / SW probe, A Platform / SW transform) is
        // the label until a real decoder name is known.
        BuiltinProxy.Session proxy = builtinProxyActive
                ? BuiltinProxy.current() : null;
        String audio = StartLogic.topBarAudioLabel(audioMime,
                audioDecoder,
                proxy != null && proxy.transformActive,
                !quran && swAudio,
                proxy != null ? proxy.audioCodec : "");
        if (egyActive && egy != null) {
            String einfo = (egy.videoW() > 0
                    ? egy.videoW() + "x" + egy.videoH()
                            + " \u00b7 " : "")
                    + "EgyMayor Player \u00b7 "
                    + (quran ? (live ? "Quran radio" : "Quran")
                            : live ? "Live" : "Video")
                    + "\nV " + (egy.wantSw() ? "SW" : "HW")
                    + " " + egy.vCodec()
                    + " \u00b7 A Transform PCM " + egy.aCodec();
            if (!einfo.equals(lastInfoShown)) {
                lastInfoShown = einfo;
                infoTv.setText(einfo);
                if (topBar != null) {
                    topBar.requestLayout();
                    topBar.invalidate();
                }
            }
            if (playedTv != null)
                playedTv.setText(StartLogic.playedLabel(
                        egy.rendered() > 0 ? playedMs : -1));
            if (clockTv != null) {
                clockDate.setTime(System.currentTimeMillis());
                clockTv.setText(clockFmt.format(clockDate));
            }
            return;
        }
        String info = StartLogic.playerInfoLines(engine,
                quran ? "" : StartLogic.topBarVideoLabel(
                        videoDecoder, videoSwFallback,
                        builtinSwProbeHeld),
                audio,
                videoW > 0 && videoH > 0
                        ? videoW + "x" + videoH : "",
                quran ? (live ? "Quran radio" : "Quran")
                        : live ? "Live" : "Video");
        boolean changed = false;
        if (!info.equals(lastInfoShown)) {
            lastInfoShown = info;
            infoTv.setText(info);
            changed = true;
        }
        if (startTv != null) {
            long startProof = StartLogic.startProofMs(
                    readyMs, firstFrameMs);
            String start = StartLogic.startLabel(
                    startProof >= 0
                    ? StartLogic.formatSeconds(startProof)
                    : "");
            if (!start.equals(lastStartShown)) {
                lastStartShown = start;
                startTv.setText(start);
                changed = true;
            }
        }
        if (playedTv != null) {
            String played = StartLogic.playedLabel(
                    readyOnce ? playedMs : -1);
            if (!played.equals(lastPlayedShown)) {
                lastPlayedShown = played;
                playedTv.setText(played);
                changed = true;
            }
        }
        if (changed && topBar != null) {
            topBar.requestLayout();
            topBar.invalidate();
        }
        if (clockTv != null) {
            clockDate.setTime(System.currentTimeMillis());
            String clock = clockFmt.format(clockDate);
            if (!clock.equals(lastClockShown)) {
                lastClockShown = clock;
                clockTv.setText(clock);
            }
        }
    }

    /** Normal engine switch: user tap, in run time.
     *  Player-menu pick and silent/dead one-tap Switch alike
     *  are this item only and never stored. Only the
     *  separate Apply-to-all row stores a fresh-start
     *  player for Live/Movies/Series (Ahmed 2026-12-27). */
    private void manualSwitchEngine(String picked) {
        manualSwitchEngine(picked, false);
    }

    private void manualSwitchEngine(String picked,
            boolean fromDead) {
        manualSwitchEngine(picked, fromDead, -1, -1);
    }

    /** Player-grid pick: explicit HW/SW (videoSw) and
     *  Platform/FFmpeg (audioFfmpeg) columns, clamped
     *  to what the player can do. Same player with a
     *  different material restarts; same player and
     *  material does not. */
    private void manualSwitchEngine(String picked,
            boolean fromDead, int videoSw,
            int audioFfmpeg) {
        // v236 capture BEFORE stopping old engine:
        // store round-trip lost position when
        // savePos guard-blocked, curPos then read
        // stopped player 0 = start beginning.
        long capPos = live ? 0 : curPosMs();
        long capDur = durMs();
        boolean wasEgy = egyActive;
        if (egyActive) stopEgyMayor();
        // Manual player switch ends an Auto run (the
        // Auto-menu manual pick already stopped it).
        stopAutoTest(false);
        String type = quran ? "Quran" : contentKind == 0 ? "Live"
                : contentKind == 1 ? "Movies" : "Series";
        picked = StartLogic.normalizeEngine(picked);
        if (picked.isEmpty())
            picked = Learn.ENGINE_BUILTIN;
        hideAudioLine();
        int[] grid = StartLogic.playerGridClamp(picked,
                quran, videoSw, audioFfmpeg);
        // One IJK: HW/SW column is the flag.
        // Actual material + holds, every engine: the
        // old check read the requested flag and ignored
        // audio outside Exo, so a flipped decoder /
        // IJK audio column read as same and never applied.
        int[] actual = StartLogic.gridActualMaterial(
                engine, videoDecoder, audioDecoder,
                videoSwFallback, swAudio, safePlayer);
        boolean sameMaterial = (videoSw < 0
                && audioFfmpeg < 0)
                || StartLogic.gridSameMaterial(picked,
                        engine, grid, actual,
                        manualHoldVideoSw,
                        manualHoldAudioFfmpeg);
        // wasEgy: engine field stays Built-in while
        // EgyMayor active; same-material early
        // return after stopEgyMayor left dead
        // player, no Built-in start at all.
        if (!wasEgy && picked.equals(engine)
                && sameMaterial && !gaveUp) {
            if (videoSw >= 0) manualHoldVideoSw = grid[0];
            if (audioFfmpeg >= 0)
                manualHoldAudioFfmpeg = grid[1];
            msg.setText("Player: " + picked + " (" + type
                    + ", this item only)");
            showBar(); return; // no restart, no buffering
        }
        picked = Learn.ENGINE_BUILTIN;
        gaveUp = false;
        lastLadderAt = 0; lastLadderGen = -1;
        // From playing (ready/rendered): keep the proven
        // form/UA for the other engine; only the tried
        // flags/rotations reset, so its escape matrix is
        // fresh. Dead/pre-proof switch keeps the reset.
        boolean keepFormUa = StartLogic
                .manualSwitchKeepsFormUa(fromDead,
                        readyOnce, renderedFrame);
        int keepFmt = fmtIdx, keepUa = uaIdx;
        // Snapshot proven material BEFORE reset: only
        // Exo state is evidence. Switching away to
        // Built-in stores it; Built-in healthy play
        // (form/UA proof) does not clear HW-bad, and
        // switching back must not overwrite the snapshot
        // with Built-in defaults.
        if (Learn.ENGINE_EXO.equals(engine)
                && keys != null && idx >= 0
                && idx < keys.size()) {
            boolean sameCarry = keys.get(idx)
                    .equals(switchCarryKey);
            switchCarryKey = keys.get(idx);
            switchCarryHwBad = (sameCarry
                    && switchCarryHwBad)
                    || StartLogic.switchHwBad(
                            videoDecoderSuspect,
                            dropEvidenceTotal,
                            droppedFramesTotal,
                            videoSwFallback);
            switchCarryVideoSw = videoSwFallback;
            switchCarrySafe = safePlayer;
            switchCarrySafeDone = safePlayerDone;
            switchCarrySwAudio = swAudio;
            switchCarryMpegFlip = mpegFlipDone;
            switchCarryFlipBack = audioFlipBackDone;
            switchCarryBundled = bundledAudioFlip;
            switchCarrySilentFlip = silentFlipDone;
            switchCarryRuntimeFlip = runtimeFlipDone;
            switchCarryTunnelingOff = tunnelingOff;
            switchCarryPassthroughOff = passthroughOff;
            switchCarryForceStereo = forceStereo;
            switchCarryStereoDone = stereoDone;
            switchCarryAudioBad = (sameCarry
                    && switchCarryAudioBad)
                    || audioDecoderSuspect
                    || mpegFlipDone || bundledAudioFlip;
            switchCarryDropEvidence = Math.max(
                    sameCarry ? switchCarryDropEvidence : 0,
                    dropEvidenceTotal);
            switchCarryDropTotal = Math.max(
                    sameCarry ? switchCarryDropTotal : 0,
                    droppedFramesTotal);
        }
        resetRecovery();
        // Video decoder recomputed from setting/learned
        // on manual switch only (a runtime SW flip on the
        // old engine must not pin the new one; explicit
        // Hardware/Software pick never overridden).
        videoSwFallback = !quran && StartLogic.videoSwFor(
                store.playerSetting("Built-in", "video_decoder", "Auto"),
                Learn.learnedVideoSw(store, keys.get(idx)));
        // Return to Exo: restore proven material.
        // HW-bad -> plain SW, flipped audio kept;
        // explicit Hardware -> plain HW flipped-audio.
        if (Learn.ENGINE_EXO.equals(picked)
                && !quran && keys != null && idx >= 0
                && idx < keys.size()
                && keys.get(idx).equals(switchCarryKey)) {
            boolean materialBad = switchCarryHwBad
                    || switchCarryAudioBad
                    || switchCarrySafe;
            videoSwFallback = StartLogic.switchVideoSw(
                    store.playerSetting("Built-in", "video_decoder", "Auto"),
                    Learn.learnedVideoSw(store, keys.get(idx)),
                    switchCarryVideoSw, switchCarryHwBad);
            safePlayer = StartLogic.switchSafe(
                    switchCarrySafe, switchCarryHwBad,
                    switchCarryAudioBad);
            safePlayerDone = safePlayer
                    || switchCarrySafeDone;
            swAudio = switchCarrySwAudio;
            mpegFlipDone = switchCarryMpegFlip;
            audioFlipBackDone = switchCarryFlipBack;
            bundledAudioFlip = switchCarryBundled;
            silentFlipDone = switchCarrySilentFlip
                    || safePlayer;
            runtimeFlipDone = switchCarryRuntimeFlip
                    || safePlayer;
            tunnelingOff = switchCarryTunnelingOff
                    || safePlayer;
            passthroughOff = switchCarryPassthroughOff
                    || safePlayer;
            forceStereo = switchCarryForceStereo;
            stereoDone = switchCarryStereoDone;
            cushionMs = StartLogic.switchCushionMs(
                    cushionMs, Learn.manualBufferMs(store),
                    materialBad);
            if (switchCarryDropEvidence > 0
                    || switchCarryDropTotal > 0)
                seedDropState(switchCarryDropEvidence,
                        switchCarryDropTotal, 0,
                        switchCarryDropEvidence >= 50,
                        false, false, 0, null,
                        bundledAudioFlip,
                        audioFlipBackDone);
        }
        // Player test initial material wins over the
        // switch carry restore (Current: no-op). Engine
        // itself is the user's manual pick, kept.
        applyTestInitialMaterial();
        // Player-grid columns win over test/carry for
        // this item; no grid pick clears the hold.
        manualHoldVideoSw = videoSw >= 0 ? grid[0] : -1;
        manualHoldAudioFfmpeg = audioFfmpeg >= 0
                ? grid[1] : -1;
        if (manualHoldVideoSw >= 0 && !quran)
            videoSwFallback = manualHoldVideoSw == 1;
        swAudio = StartLogic.manualSwitchSwAudio(picked,
                manualHoldAudioFfmpeg, swAudio,
                keys != null && idx >= 0
                        && idx < keys.size()
                        && Learn.learnedFfmpeg(store,
                                keys.get(idx)),
                keys != null && idx >= 0
                        && idx < keys.size()
                        && keys.get(idx)
                                .equals(switchCarryKey)
                        && (switchCarryHwBad
                                || switchCarryAudioBad
                                || switchCarrySafe));
        // Live position resets in the new engine: old
        // anchor read drift 55.5s in Info. Re-anchor on
        // ready; cooldown from the switch.
        liveAnchorAtMs = 0; liveDriftMs = 0;
        lastLiveEdgeAtMs = System.currentTimeMillis();
        // Changing player stays at the live edge: the
        // new engine must not restart cushion-deep in
        // the old scene (Ahmed 2026-12-31).
        if (live && !quran) switchLiveEdge = true;
        switchSurfacePending = true;
        if (keepFormUa) {
            fmtIdx = keepFmt; uaIdx = keepUa;
            uaRotations = 0;
            builtinComboStartFmt = builtinComboAltFmt = -1;
            for (int k = 0; k < fmtTried.length; k++)
                fmtTried[k] = false;
            refreshDetectedFromFmt();
        } else resetFormAndUa();
        // Dead-line switch on a movie/series/episode starts
        // the other player on the ORIGINAL container, not
        // a learned/invented stream form: Built-in dead on
        // an .mkv, one tap must land Exo on that .mkv.
        if (fromDead && !live && !quran && !formLive()
                && StartLogic.playerTestFormatExt(pt())
                        .isEmpty())
            fmtIdx = 0;
        reconnects = stallCount = 0;
        attemptsThisItem = 0;
        resetZap(); // player switch: fresh zap
        engine = picked;
        if (!live) {
            // Never carry an absurd/end position into the
            // new player (92:28:44 initial seek = instant
            // end); stored duration is the fallback when
            // the dead player reports none.
            long dur = durMs();
            if (dur <= 0 && keys != null && idx >= 0
                    && idx < keys.size())
                dur = store.duration(keys.get(idx));
            armRestartPos();
            pendingSeekMs = StartLogic.resumeSeekMs(
                    StartLogic.switchPosMs(capPos,
                            pendingSeekMs, 0),
                    dur > 0 ? dur : capDur);
            resumeGuardMs = pendingSeekMs;
        }
        updateEngineBtn();
        msg.setText("Switching to " + engine
                + " player (this item only)\u2026");
        startEngine();
        showBar();
    }

    private String applyVariantNow() {
        if (egyActive)
            return StartLogic.applyVariantValue(
                    StartLogic.ENGINE_EGYMAYOR,
                    egySw ? 1 : 0, 1);
        int[] actual = StartLogic.gridActualMaterial(
                engine, videoDecoder, audioDecoder,
                videoSwFallback, swAudio, safePlayer);
        int v = manualHoldVideoSw >= 0
                ? manualHoldVideoSw : actual[0];
        int a = manualHoldAudioFfmpeg >= 0
                ? manualHoldAudioFfmpeg : actual[1];
        return StartLogic.applyVariantValue(engine, v, a);
    }

    private void pickEngine() {
        // Player selection grid (Ahmed): columns
        // HW | SW and Platform | FFmpeg per player.
        // Tap cells to choose the material, tap the
        // player name to play it. Unsupported cells
        // are disabled (—), never fake choices.
        // Apply rows always shown outside Quran,
        // marked (current); External one-off; IJK
        // AudioTrack output kept as its own row.
        String type = quran ? "Quran" : contentKind == 0
                ? "Live" : contentKind == 1 ? "Movies"
                : "Series";
        int sdk = android.os.Build.VERSION.SDK_INT;
        boolean modern = StartLogic.ijkSupported(sdk);
        String[] rows = StartLogic.playerGridOpts(quran, sdk);
        String all = StartLogic.storedApplyEngine(
                store.setting("engine_all", ""));
        String section = quran ? "" : StartLogic
                .storedApplyEngine(store.setting(
                        StartLogic.sectionEngineKey(
                                contentKind), ""));
        boolean anySection = false;
        for (int k = 0; k < 3; k++)
            anySection |= !StartLogic.storedApplyEngine(
                    store.setting(
                            StartLogic.sectionEngineKey(k),
                            "")).isEmpty();
        // Pending pick starts on the playing player and
        // its actual material.
        int curRow = 0;
        String curEngine = egyActive
                ? StartLogic.ENGINE_EGYMAYOR : engine;
        for (int i = 0; i < rows.length; i++)
            if (rows[i].equals(curEngine)
                    || (StartLogic.ijkEngine(rows[i])
                            && StartLogic.ijkEngine(engine)))
                curRow = i;
        int[] actualMat = egyActive
                ? new int[]{egySw ? 1 : 0, 1}
                : StartLogic.gridActualMaterial(
                engine, videoDecoder, audioDecoder,
                videoSwFallback, swAudio, safePlayer);
        int curV = actualMat[0], curA = actualMat[1];
        // IJK AudioTrack is its own row: the IJK grid
        // row is not current while AudioTrack plays.
        int[] start = StartLogic.playerGridClamp(
                rows[curRow], quran, curV, curA);
        final int[] pending = {curRow, start[0], start[1]};
        // Extra full-width rows under the grid (counted
        // in the fit-screen row height below).
        java.util.ArrayList<String> extra =
                new java.util.ArrayList<>();
        if (!quran) {
            extra.add("ApplySection");
            extra.add("ApplyAll");
            extra.add("UseDefaults");
        }
        // No scroll, fits screen (Ahmed): row height from
        // screen height, every row visible at once.
        float density = getResources().getDisplayMetrics()
                .density;
        float widthDp = getResources().getDisplayMetrics()
                .widthPixels / density;
        int heightDp = Math.round(getResources()
                .getDisplayMetrics().heightPixels / density);
        int rowDp = StartLogic.playerGridRowDp(heightDp,
                rows.length, extra.size());
        int hintDp = StartLogic.playerGridHintDp(heightDp);
        int headDp = StartLogic.playerGridHeadDp(heightDp);
        int cellSp = rowDp < 20 ? 9
                : widthDp < 520 || rowDp < 32 ? 11 : 13;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 14), Ui.dp(this, 4),
                Ui.dp(this, 14), Ui.dp(this, 6));
        if (hintDp > 0) {
            TextView hint = new TextView(this);
            hint.setText("\u25cf current"
                    + " \u00b7 white ring = focus"
                    + " \u00b7 tap applies now"
                    + " \u00b7 EgyMayor Player in this GUI");
            hint.setTextColor(Ui.DIM);
            hint.setTextSize(12);
            hint.setSingleLine(true);
            hint.setGravity(Gravity.CENTER_VERTICAL);
            root.addView(hint, new LinearLayout
                    .LayoutParams(LinearLayout.LayoutParams
                            .MATCH_PARENT,
                            Ui.dp(this, hintDp)));
        }
        String[] heads = {"Player", "HW", "SW",
                "Platform", "Transform"};
        float[] weights = {2.6f, 0.8f, 0.8f, 1.3f, 1.3f};
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        for (int c = 0; c < heads.length; c++) {
            TextView t = new TextView(this);
            t.setText(heads[c]); t.setTextColor(Ui.DIM);
            t.setTextSize(cellSp);
            t.setTypeface(android.graphics.Typeface
                    .DEFAULT_BOLD);
            t.setGravity(c == 0 ? Gravity.CENTER_VERTICAL
                    : Gravity.CENTER);
            head.addView(t, new LinearLayout.LayoutParams(
                    0, Ui.dp(this, headDp), weights[c]));
        }
        root.addView(head);
        final Button[] names = new Button[rows.length];
        final Button[][] cells =
                new Button[rows.length][4];
        final Runnable[] refresh = new Runnable[1];
        final AlertDialog[] dialogBox = new AlertDialog[1];
        for (int i = 0; i < rows.length; i++) {
            final int row = i;
            int caps = StartLogic.playerGridCaps(
                    rows[i], quran);
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            Button name = Ui.button(this,
                    StartLogic.playerGridLabel(rows[i]));
            name.setGravity(Gravity.CENTER_VERTICAL
                    | Gravity.START);
            name.setTextSize(cellSp + 1);
            name.setPadding(Ui.dp(this, 8), 0,
                    Ui.dp(this, 4), 0);
            name.setMinHeight(Ui.dp(this, rowDp));
            name.setMinimumHeight(Ui.dp(this, rowDp));
            names[i] = name;
            line.addView(name, new LinearLayout
                    .LayoutParams(0, Ui.dp(this, rowDp),
                            weights[0]));
            String[] cellLabels = {"HW", "SW",
                    "Platform", "Transform"};
            int[] cellCaps = {StartLogic.GRID_HW,
                    StartLogic.GRID_SW,
                    StartLogic.GRID_PLATFORM,
                    StartLogic.GRID_FFMPEG};
            for (int c = 0; c < 4; c++) {
                final int col = c;
                boolean ok = (caps & cellCaps[c]) != 0;
                // Unsupported cell (Built-in SW/FFmpeg,
                // IJK Platform): platform player has no
                // such choice, so the cell is labelled
                // Exo and one tap switches to Exo with
                // that exact material (Ahmed). Quran
                // video cells stay disabled (audio only).
                String[] dash = ok ? null : StartLogic
                        .playerGridDashSwitch(rows[row], c,
                                quran, curV, curA);
                Button b = Ui.button(this,
                        ok ? cellLabels[c]
                                : "\u2014");
                b.setTextSize(cellSp);
                b.setPadding(Ui.dp(this, 2), 0,
                        Ui.dp(this, 2), 0);
                b.setEnabled(ok || dash != null);
                b.setAlpha(ok ? 1f : dash != null
                        ? 0.75f : 0.35f);
                if (dash != null) b.setContentDescription(
                        rows[row] + " has no "
                                + cellLabels[c]);
                b.setMinHeight(Ui.dp(this, rowDp));
                b.setMinimumHeight(Ui.dp(this, rowDp));
                cells[i][c] = b;
                line.addView(b, new LinearLayout
                        .LayoutParams(0, Ui.dp(this, rowDp),
                                weights[c + 1]));
                if (ok) b.setOnClickListener(v -> {
                    // Immediate apply (Ahmed): tapping
                    // HW/SW/Platform/FFmpeg plays that
                    // player+material now, no second tap
                    // on the player name. Other dimension
                    // carries current pick, clamped to
                    // what this player can really do.
                    pending[0] = row;
                    if (col < 2) pending[1] = col;
                    else pending[2] = col - 2;
                    int[] cl = StartLogic
                            .playerGridClamp(rows[row],
                                    quran, pending[1],
                                    pending[2]);
                    pending[1] = cl[0]; pending[2] = cl[1];
                    refresh[0].run();
                    if (dialogBox[0] != null)
                        dialogBox[0].dismiss();
                    if ("EgyMayor".equals(rows[row]))
                        openOwnPlayer(cl[0] == 1);
                    else manualSwitchEngine(rows[row],
                            false, cl[0], cl[1]);
                });
                else if (dash != null)
                    b.setOnClickListener(v -> {
                        if (dialogBox[0] != null)
                            dialogBox[0].dismiss();
                        manualSwitchEngine(dash[0], false,
                                Integer.parseInt(dash[1]),
                                Integer.parseInt(dash[2]));
                    });
            }
            root.addView(line);
        }
        final int curRow0 = curRow;
        final int curV0 = start[0], curA0 = start[1];
        refresh[0] = () -> {
            for (int i = 0; i < rows.length; i++) {
                boolean cur = i == curRow0;
                boolean selRow = pending[0] == i;
                // Current player: \u25cf + applied accent fill,
                // always paints. Pending pick: \u25cb +
                // selected. Focus: white ring only, distinct
                // from both fills wherever D-pad/mouse is.
                names[i].setText((cur ? "\u25cf "
                        : selRow ? "\u25cb " : "  ")
                        + StartLogic.playerGridLabel(
                                rows[i]));
                Ui.setBg(names[i],
                        Ui.HighlightDrawable.PILL, selRow);
                Ui.setApplied(names[i], cur);
                names[i].setTextColor(cur || selRow
                        ? Ui.ON_ACCENT : Ui.TXT);
                for (int c = 0; c < 4; c++) {
                    boolean sel = selRow && (c < 2
                            ? pending[1] == c
                            : pending[2] == c - 2);
                    boolean curCell = cur && (c < 2
                            ? curV0 == c
                            : curA0 == c - 2);
                    Ui.setBg(cells[i][c],
                            Ui.HighlightDrawable.PILL, sel);
                    Ui.setApplied(cells[i][c], curCell);
                    if (cells[i][c].isEnabled())
                        cells[i][c].setTextColor(
                                curCell || sel
                                ? Ui.ON_ACCENT : Ui.TXT);
                }
            }
        };
        refresh[0].run();
        AlertDialog dialog = Ui.dialog(this)
                .setTitle("Player \u2014 " + type)
                .setView(root)
                .setNegativeButton("Back",
                        (d, w) -> showBar())
                .setOnCancelListener(d -> showBar())
                .create();
        dialogBox[0] = dialog;
        for (int i = 0; i < rows.length; i++) {
            final int row = i;
            names[i].setOnClickListener(v -> {
                int[] cl = StartLogic.playerGridClamp(
                        rows[row], quran,
                        pending[0] == row ? pending[1]
                                : curV,
                        pending[0] == row ? pending[2]
                                : curA);
                dialog.dismiss();
                if ("EgyMayor".equals(rows[row]))
                    openOwnPlayer(cl[0] == 1);
                else manualSwitchEngine(rows[row], false,
                        cl[0], cl[1]);
            });
        }
        for (String opt : extra) {
            // Marking = effective fresh-start state,
            // not the runtime player (alt/manual switch
            // must not unmark the stored Apply), and
            // IJK AudioTrack marks its own row.
            boolean current = StartLogic.applyRowCurrent(opt,
                            curEngine, all, section,
                            anySection, sdk);
            Button b = Ui.button(this,
                    StartLogic.playerMenuLabel(opt, curEngine,
                            type, modern, current));
            b.setGravity(Gravity.CENTER_VERTICAL
                    | Gravity.START);
            b.setTextSize(cellSp);
            b.setMinHeight(Ui.dp(this, rowDp));
            b.setMinimumHeight(Ui.dp(this, rowDp));
            Ui.setBg(b, Ui.HighlightDrawable.PILL, current);
            Ui.setApplied(b, current);
            if (current) b.setTextColor(Ui.ON_ACCENT);
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams
                                    .MATCH_PARENT,
                            Ui.dp(this, rowDp));
            lp.topMargin = Ui.dp(this, 2);
            root.addView(b, lp);
            b.setOnClickListener(v -> {
                dialog.dismiss();
                // Apply stores ANY embedded player,
                // Exo/IJK variants included (Ahmed:
                // Apply to Live not working). A normal
                // pick above stays this item only.
                if ("ApplySection".equals(opt)) {
                    store.setSetting(StartLogic
                            .sectionEngineKey(contentKind),
                            applyVariantNow());
                    if (!gaveUp) msg.setText("Player: "
                            + (egyActive ? "EgyMayor Player"
                                    : engine)
                            + " applied to "
                            + type + " only");
                    showBar(); return;
                }
                if ("ApplyAll".equals(opt)) {
                    store.setSetting("engine_all",
                            applyVariantNow());
                    for (int k = 0; k < 3; k++)
                        store.setSetting(StartLogic
                                .sectionEngineKey(k), "");
                    if (!gaveUp) msg.setText("Player: "
                            + (egyActive ? "EgyMayor Player"
                                    : engine)
                            + " applied to Live,"
                            + " Movies, Series");
                    showBar(); return;
                }
                store.setSetting("engine_all", "");
                for (int k = 0; k < 3; k++)
                    store.setSetting(StartLogic
                            .sectionEngineKey(k), "");
                if (!gaveUp) msg.setText(
                        "Default players restored"
                                + " (next item)");
                showBar();
            });
        }
        dialog.show();
        if (dialog.getWindow() != null)
            dialog.getWindow().setLayout(
                    Math.min(Math.round(getResources()
                            .getDisplayMetrics().widthPixels
                            * 0.96f),
                            Ui.dp(this, 920)),
                    android.view.ViewGroup.LayoutParams
                            .WRAP_CONTENT);
        final int focusRow = curRow;
        names[focusRow].post(() ->
                names[focusRow].requestFocus());
    }

    /** Current list type as Ahmed reads it: TS / HLS / MPEG. */
    /** Formats the current item's server allows
     *  ("ts,m3u8" from Xtream allowed_output_formats,
     *  cached in Db meta at auth); "" = unknown. Account
     *  from the item key (multi-account lists zap across
     *  servers), one Db query per account per session. */
    private String acctIdOf() {
        if (keys == null || idx < 0 || idx >= keys.size())
            return "";
        String key = keys.get(idx);
        int bar = key == null ? -1 : key.indexOf(':');
        return bar > 0 ? key.substring(0, bar) : "";
    }

    /** Bytes of the playing response (Ui tap, loader
     *  thread): record what the panel ACTUALLY served on
     *  this address, whatever the address claimed. Only
     *  the current stream URI counts (HLS segments are
     *  TS bytes inside HLS and must not overwrite it).
     *  A mismatch is followed on the failure retry
     *  (applyDetectedFmt) and remembered for next zap. */
    private void onSniff(String uri, String ext) {
        if (uri == null || ext == null || ext.isEmpty()) return;
        long sniffAt = System.nanoTime(); // first bytes, loader
        runOnUiThread(() -> {
            if (urls == null || idx < 0
                    || idx >= urls.size()) return;
            if (!uri.equals(currentUrl())) return;
            // Connect = request to first bytes of THIS attempt
            // (playlist/manifest first; segment URIs differ and
            // never count). Quran too: same sniff tap.
            if (zapConnectMs < 0 && zapPrepareAtNano > 0)
                zapConnectMs = (sniffAt - zapPrepareAtNano)
                        / 1_000_000;
            if (quran) return;
            if (ext.equals(detectedExt)
                    && "bytes".equals(detectedSource)) return;
            detectedExt = ext;
            detectedSource = "bytes";
            // Server memory only for invented panel forms:
            // one direct link must not generalise its
            // format to every channel on the host.
            if (formLive() && StartLogic.pinnedDirectExt(
                    urls.get(idx), allowedFormats()).isEmpty()
                    && !(StartLogic.addressExt(urls.get(idx))
                            .isEmpty()
                            && uri.equals(urls.get(idx))))
                Learn.rememberServerByteFmt(store, acctIdOf(),
                        urls.get(idx), ext);
        });
    }

    /** Failure on a form whose bytes proved a different
     *  format: jump straight to the detected form inside
     *  the same 3 retries instead of walking the generic
     *  order. True when fmtIdx moved. */
    private boolean applyDetectedFmt() {
        if (quran || detectedExt.isEmpty()
                || !"bytes".equals(detectedSource)) return false;
        String lf = StartLogic.AUTO_FORMAT;
        if (detectedExt.equals(StartLogic.formExt(lf, fmtIdx,
                formLive(), allowedFormats()))) return false;
        int k = StartLogic.fmtForExt(lf, detectedExt,
                formLive(), allowedFormats());
        if (k < 0 || k == fmtIdx || fmtTried[k]) return false;
        if (Learn.ENGINE_BUILTIN.equals(engine) && !formLive()
                && !StartLogic.builtInVodFormAllowed(lf, k,
                        allowedFormats()))
            return false; // Built-in movie TS/MPEG -38
        String curVar = variant(urls.get(idx), fmtIdx);
        if (StartLogic.streamVariant(urls.get(idx), lf, k,
                formLive(), allowedFormats()).equals(curVar)
                && StartLogic.mimeTypeForExt(detectedExt)
                        .equals(StartLogic.mimeTypeForUrl(curVar)))
            return false; // same address AND same mime: no-op
        // Same address, different mime (extensionless
        // manifest): reopen unrewritten with detected mime.
        fmtTried[fmtIdx] = true;
        fmtIdx = k;
        return true;
    }

    private String allowedFormats() {
        if (quran || keys == null || idx < 0 || idx >= keys.size())
            return "";
        // Test form is server-filtered like Auto: the
        // fullscreen picker only offers declared forms,
        // and a stored pick from Settings for another
        // server falls back to Auto on this item.
        String key = keys.get(idx);
        int bar = key == null ? -1 : key.indexOf(':');
        if (bar <= 0) return "";
        String acctId = key.substring(0, bar);
        if (acctId.equals(lastFormatsAcct)) return lastFormats;
        String f = serverFormats.get(acctId);
        if (f == null) {
            if (formatsDb == null) formatsDb = new Db(this);
            String[] m = formatsDb.meta(acctId);
            f = m.length > 2 && m[2] != null ? m[2] : "";
            serverFormats.put(acctId, f);
        }
        lastFormatsAcct = acctId;
        lastFormats = f;
        return f;
    }

    private String listTypeLabel() {
        return StartLogic.AUTO_FORMAT;
    }

    /** Video decoder drop list (Smarters HW/SW lesson):
     *  Auto / Hardware / Software, Exo + preview.
     *  Software plays channels the vendor hardware decoder
     *  flickers on; Hardware never falls back. */
    private void pickVideoDecoder() {
        if (egyActive && egy != null) {
            Ui.showCyclic(Ui.dialog(this)
                    .setTitle("Video decoder")
                    .setSingleChoiceItems(
                            new String[]{"Hardware",
                                    "Software"},
                            egySw ? 1 : 0, (d, w) -> {
                        d.dismiss();
                        egySw = w == 1;
                        egy.setSw(egySw);
                        showBar();
                    }));
            return;
        }
        // Built-in alone: Hardware = platform HW,
        // Software = HW-exhaustion SW probe (actual
        // decoder unreported by MediaPlayer), Auto =
        // ladder decides. Applies now, this item.
        String[] values = StartLogic.VIDEO_DECODER_VALUES;
        String cur = StartLogic.videoDecoderLabel(
                store.playerSetting("Built-in", "video_decoder", "Auto"));
        int sel = 0;
        for (int i = 0; i < values.length; i++)
            if (values[i].equals(cur)) sel = i;
        Ui.showCyclic(Ui.dialog(this).setTitle("Video decoder")
                .setSingleChoiceItems(values, sel, (d, w) -> {
                    d.dismiss();
                    store.setPlayerSetting("Built-in", "video_decoder", values[w]);
                    msg.setText("Video decoder: " + values[w]);
                    if (!quran) {
                        manualHoldVideoSw =
                                "Software".equals(values[w]) ? 1
                                : "Hardware".equals(values[w])
                                        ? 0 : -1;
                        videoSwFallback =
                                manualHoldVideoSw == 1;
                        gaveUp = false;
                        reconnects = 0;
                        attemptsThisItem = 0;
                        resetZap();
                        resetRecovery();
                        armRestartPos();
                        startEngine();
                    }
                    showBar();
                }));
    }

    private void pickTrack(int type, String label) {
        if (egyActive && egy != null) {
            pickTrackEgyMayor(type, label);
            return;
        }
        pickTrackBuiltIn(type, label);
    }

    private void pickTrackEgyMayor(int type, String label) {
        boolean audio = type == 1;
        String[] labels = audio ? egy.audioLabels()
                : egy.textLabels();
        if (labels.length == 0) {
            Ui.toast(this, "No "
                    + label.toLowerCase(Locale.US)
                    + " tracks in this stream",
                    Toast.LENGTH_SHORT).show();
            showBar();
            return;
        }
        int[] idxs = audio ? egy.audioIdx() : egy.textIdx();
        int chosen = audio ? egy.chosenAudio()
                : egy.chosenText();
        String[] opts = new String[labels.length
                + (audio ? 0 : 1)];
        int checked = -1;
        if (!audio) {
            opts[0] = "Off";
            if (chosen < 0) checked = 0;
        }
        for (int i = 0; i < labels.length; i++) {
            opts[i + (audio ? 0 : 1)] = labels[i]
                    + (audio ? " (PCM)" : "");
            if (idxs[i] == chosen)
                checked = i + (audio ? 0 : 1);
        }
        Ui.showCyclic(Ui.dialog(this).setTitle(label)
                .setSingleChoiceItems(opts, checked,
                        (d, w) -> {
                    d.dismiss();
                    if (audio) egy.pickAudioTrack(idxs[w]);
                    else egy.pickTextTrack(w == 0 ? -1
                            : idxs[w - 1]);
                    showBar();
                })
                .setNegativeButton("Back",
                        (d, w) -> showBar()));
    }

    private void pickTrackBuiltIn(int type, String label) {
        if (mp == null || !mpPrepared) {
            Ui.toast(this, "Stream not ready yet",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Integer> trackIdx = new ArrayList<>();
        List<String> langs = new ArrayList<>();
        // Subtitles Off, like Exo: deselectTrack is
        // API 26+, so old Android keeps track rows only.
        boolean offRow = type == 3
                && android.os.Build.VERSION.SDK_INT >= 26;
        if (offRow) {
            labels.add("Off"); trackIdx.add(-1);
            langs.add("off");
        }
        try {
            MediaPlayer.TrackInfo[] infos = mp.getTrackInfo();
            for (int i = 0; i < infos.length; i++) {
                int t = infos[i].getTrackType();
                boolean match = type == 1
                        ? t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                        : t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                                || t == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT;
                if (!match) continue;
                String lang = infos[i].getLanguage();
                String mime = "";
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 26
                            && infos[i].getFormat() != null)
                        mime = infos[i].getFormat()
                                .getString(android.media.MediaFormat.KEY_MIME);
                } catch (Exception ignored) { }
                labels.add(((lang == null ? "" : lang) + " "
                        + (mime == null ? "" : mime)).trim().isEmpty()
                        ? "Track " + (trackIdx.size()
                                + (offRow ? 0 : 1))
                        : ((lang == null ? "" : lang) + " "
                                + (mime == null ? "" : mime)).trim());
                trackIdx.add(i);
                langs.add(lang == null ? "" : lang);
            }
        } catch (Exception ignored) { }
        if (labels.size() <= (offRow ? 1 : 0)) {
            Ui.toast(this, "No " + label.toLowerCase(Locale.US)
                    + " tracks in this stream", Toast.LENGTH_SHORT).show();
            return;
        }
        int checked = -1;
        boolean selKnown = false;
        try {
            // getSelectedTrack is API 26+; unguarded it threw
            // NoSuchMethodError (not Exception) and crashed
            // the track menu on Android 5-7 (Built-in forced).
            if (android.os.Build.VERSION.SDK_INT < 26)
                throw new IllegalStateException("old Android");
            int sel = mp.getSelectedTrack(type == 1
                    ? MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                    : MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE);
            if (sel < 0 && type != 1)
                sel = mp.getSelectedTrack(
                        MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
            checked = trackIdx.indexOf(sel);
            selKnown = true;
        } catch (Throwable ignored) { }
        if (offRow && selKnown && checked < 0) checked = 0;
        Ui.showCyclic(Ui.dialog(this).setTitle(label)
                .setSingleChoiceItems(labels.toArray(new String[0]),
                        checked, (d, w) -> {
                    if (w < 0 || w >= trackIdx.size()) return;
                    try {
                        if (trackIdx.get(w) >= 0)
                            mp.selectTrack(trackIdx.get(w));
                        else if (android.os.Build.VERSION
                                .SDK_INT >= 26) {
                            int sel = mp.getSelectedTrack(
                                    MediaPlayer.TrackInfo
                                    .MEDIA_TRACK_TYPE_SUBTITLE);
                            if (sel < 0) sel = mp
                                    .getSelectedTrack(
                                    MediaPlayer.TrackInfo
                                    .MEDIA_TRACK_TYPE_TIMEDTEXT);
                            if (sel >= 0) mp.deselectTrack(sel);
                        }
                    } catch (Throwable ignored) { }
                    // Language pick can clobber video on
                    // vendor stagefright: recheck/restore.
                    Ui.selectBuiltInVideoTrack(mp, false);
                    rememberTrackChoice(type, langs.get(w));
                    checkBuiltInAudio(); // line follows the track
                }));
    }

    private void rememberTrackChoice(int type, String lang) {
        if (type == 1) curAudioLang = lang;
        else curTextLang = lang;
        Learn.rememberTracks(store, keys.get(idx), curAudioLang, curTextLang);
    }

    // Volume boost past system max (LoudnessEnhancer on the audio session).
    // Normalize rides the same call sites (Exo READY +
    // session change, Built-in prepared, adopted player), so
    // both engines and every zap/switch keep it on the live
    // session; Normalize itself is a no-op while the setting
    // is off (default) or on Android below 9.
    private void applyBoost(int sessionId) {
        // Normalize + Boost are ONE LoudnessEnhancer gain
        // inside Normalize (v0.9.193): no DynamicsProcessing
        // in the audio clock path (slow motion), and never
        // two enhancers fighting on one session.
        if (!StartLogic.sessionEffectsAllowed(engine)
                || StartLogic.cadenceEffectBypass(
                        videoFps, displayRateHz)) {
            // Cadence-mismatch slow channel: no vendor
            // audio effect in the clock path (A/B).
            Normalize.apply(sessionId, false, 0);
            return;
        }
        boolean boostOn = StartLogic.boostEffective(
                boostDb, safePlayer);
        Normalize.apply(sessionId,
                StartLogic.normalizeEffective(
                        store.playerSettingBool("Built-in", "normalize", false),
                        safePlayer),
                boostOn ? boostDb : 0);
    }

    private void releaseLoudness() {
        // Drop runtime Boost only; Normalize carries on
        // the same session back to preview.
        Normalize.clearBoost();
    }

    private void setBoost(int db) {
        boostDb = Math.max(0, Math.min(10, db));
        if (egyActive && egy != null) egy.setBoostDb(boostDb);
        if (boostBtn != null)
            boostBtn.setText(boostDb > 0 ? "Boost: +" + boostDb + "dB" : "Boost: Off");
        int session = currentSessionId();
        if (session > 0) applyBoost(session);
        Ui.toast(this, boostDb > 0
                ? "Volume boost +" + boostDb + " dB" : "Volume boost off",
                Toast.LENGTH_SHORT).show();
    }

    private int currentSessionId() {
        try {
            return mp == null ? -1 : mp.getAudioSessionId();
        } catch (Exception ignored) {
            return -1;
        }
    }

    /** Normalize on/off, applied in place on the live
     *  session (no restart, no engine switch). Stored, so
     *  preview and every later item keep it; Settings has
     *  the same toggle. */
    private void toggleNormalize() {
        if (egyActive && egy != null) {
            boolean on = !egy.normalize();
            egy.setNormalize(on);
            store.setPlayerSettingBool("EgyMayor Player",
                    "normalize", on);
            Ui.toast(this, on
                    ? "Volume normalize on"
                    : "Volume normalize off",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        boolean on = !store.playerSettingBool("Built-in", "normalize", false);
        store.setPlayerSettingBool("Built-in", "normalize", on);
        int session = currentSessionId();
        boolean live = session > 0 && Normalize.apply(session,
                StartLogic.normalizeEffective(on, safePlayer),
                StartLogic.boostEffective(boostDb, safePlayer)
                        ? boostDb : 0);
        Ui.toast(this, !on ? "Volume normalize off"
                : live ? "Volume normalize on"
                : StartLogic.normalizeSupported(
                        android.os.Build.VERSION.SDK_INT)
                        ? "Volume normalize on (from next play)"
                        : "Volume normalize on (from next play)",
                Toast.LENGTH_SHORT).show();
    }

    private void pickBoost() {
        SeekBar sb = new SeekBar(this);
        Ui.tintBar(sb);
        sb.setMax(10);
        sb.setProgress(boostDb);
        int pad = Ui.dp(this, 24);
        sb.setPadding(pad, pad, pad, pad);
        Ui.dialog(this).setTitle("Volume boost (dB past max)")
                .setView(sb)
                .setPositiveButton("OK", (d, w) -> setBoost(sb.getProgress()))
                .setNegativeButton("Cancel", null).show();
    }

    private void setBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, Math.min(1f, v));
        getWindow().setAttributes(lp);
    }

    // ------------------------------------------------------------------
    // Seek bar, diagnostics, misc player extras
    // ------------------------------------------------------------------
    private void updateSeekRow() {
        boolean shown = bar != null
                && bar.getVisibility() == View.VISIBLE;
        if (seekRow != null) seekRow.setVisibility(live ? View.GONE : View.VISIBLE);
        if (edgeL != null) edgeL.setVisibility(
                shown && !live ? View.VISIBLE : View.GONE);
        if (edgeR != null) edgeR.setVisibility(
                shown && !live ? View.VISIBLE : View.GONE);
        if (chevCol != null) chevCol.setVisibility(
                shown ? View.VISIBLE : View.GONE);
    }

    // ---- EgyMayor-style overlay helpers ----
    private LinearLayout edgeWrap() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setGravity(Gravity.CENTER_HORIZONTAL);
        w.setPadding(Ui.dp(this, 5), Ui.dp(this, 7),
                Ui.dp(this, 5), Ui.dp(this, 7));
        return w;
    }


    private android.graphics.drawable.GradientDrawable edgeFade(
            boolean right) {
        return new android.graphics.drawable.GradientDrawable(
                right ? android.graphics.drawable.GradientDrawable
                        .Orientation.RIGHT_LEFT
                      : android.graphics.drawable.GradientDrawable
                        .Orientation.LEFT_RIGHT,
                new int[]{0x66000000, 0x00000000});
    }

    /** Slim vertical slider: thin track + thumb, drag/click and
     *  D-pad Up/Down when focused. No panel, no thick SeekBar. */
    private final class EdgeSlider extends View {
        interface Listener { void onPercent(int pct); }
        Listener listener;
        private int pct = 50;
        EdgeSlider(android.content.Context c) {
            super(c);
            setFocusable(true);
            setClickable(true);
        }
        private final android.graphics.Paint sliderPaint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);
        void setPercent(int p) {
            int v = Math.max(0, Math.min(100, p));
            if (v == pct) return;
            pct = v;
            invalidate();
        }
        int getPercent() { return pct; }
        private void fromY(float y) {
            int h = getHeight();
            if (h <= 0) return;
            float top = Ui.dp(getContext(), 8);
            float bot = h - top;
            int p = Math.round(100f * (bot - y) / Math.max(1f, bot - top));
            p = Math.max(0, Math.min(100, p));
            setPercent(p);
            if (listener != null) listener.onPercent(p);
            ui.removeCallbacks(hideBar);
            ui.postDelayed(hideBar, 5000);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN
                    || a == MotionEvent.ACTION_MOVE) {
                fromY(e.getY());
                return true;
            }
            if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                refreshVolumeBrightness();
                return true;
            }
            return super.onTouchEvent(e);
        }
        @Override public boolean onKeyDown(int code, KeyEvent e) {
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                int p = Math.max(0, Math.min(100, pct
                        + (code == KeyEvent.KEYCODE_DPAD_UP ? 5 : -5)));
                setPercent(p);
                if (listener != null) listener.onPercent(p);
                showBar();
                return true;
            }
            return super.onKeyDown(code, e);
        }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            float cx = getWidth() / 2f;
            float top = Ui.dp(getContext(), 8);
            float bot = getHeight() - Ui.dp(getContext(), 8);
            float y = bot - (bot - top) * pct / 100f;
            android.graphics.Paint paint = sliderPaint;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(0x66FFFFFF);
            paint.setStrokeWidth(Ui.dp(getContext(), 2));
            cv.drawLine(cx, top, cx, bot, paint);
            paint.setColor(Ui.ACCENT);
            cv.drawLine(cx, y, cx, bot, paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(hasFocus() ? Ui.ACCENT : 0xFFFFFFFF);
            cv.drawCircle(cx, y, Ui.dp(getContext(), hasFocus() ? 8 : 6),
                    paint);
        }
        @Override protected void onFocusChanged(boolean focused,
                int direction, android.graphics.Rect prev) {
            super.onFocusChanged(focused, direction, prev);
            invalidate();
        }
    }

    private void applyVolumePct(int pct) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                    StartLogic.volumeForPercent(pct, max), 0);
        }
        if (pct > 0) { // user raised it: mute debt resolved
            preMuteVol = -1;
            store.setSetting("pre_mute_vol", "0");
        }
        if (volumePct != null) volumePct.setText(pct + "%");
        if (speakerBtn != null)
            speakerBtn.setText(pct == 0 ? "🔇" : "🔊");
    }

    private void muteToggle() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (cur > 0) {
            preMuteVol = cur;
            // Persist: if the process dies / app updates
            // while muted, onDestroy never restores and
            // system volume stays 0 for every later start
            // (no sound until another app raises it).
            store.setSetting("pre_mute_vol",
                    String.valueOf(cur));
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        } else {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                    preMuteVol > 0 ? preMuteVol : Math.max(1, max / 2), 0);
            preMuteVol = -1;
            store.setSetting("pre_mute_vol", "0");
        }
        refreshVolumeBrightness();
        showBar();
    }

    /** Undo a mute WE left at system volume 0 in a
     *  previous process (see muteToggle). Never unmutes
     *  a mute set in this session, never touches a 0
     *  the user set themselves. */
    private void restorePreMuteIfOurs() {
        try {
            int saved = Integer.parseInt(
                    store.setting("pre_mute_vol", "0"));
            if (saved <= 0) return;
            AudioManager am = (AudioManager)
                    getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            int cur = am.getStreamVolume(
                    AudioManager.STREAM_MUSIC);
            if (StartLogic.restorePreMute(saved, cur,
                    preMuteVol))
                am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        Math.min(saved, am.getStreamMaxVolume(
                                AudioManager.STREAM_MUSIC)), 0);
            // Resolved (restored, or volume no longer 0):
            // do not restore again. A mute live in THIS
            // session keeps its saved value for the
            // process-death case above.
            if (preMuteVol <= 0)
                store.setSetting("pre_mute_vol", "0");
        } catch (Exception ignored) { }
    }

    /** Brightness: black dim overlay (up to 85%) + window
     *  brightness, persisted — works on TV boxes. */
    private void applyBrightnessPct(int pct, boolean persist) {
        int p = StartLogic.clampBrightnessPercent(pct);
        if (dimView != null)
            dimView.setAlpha((100f - p) / 100f * 0.85f);
        setBrightness(Math.max(0.05f, p / 100f));
        if (persist) store.setSetting("brightness",
                Float.toString(p / 100f));
        if (brightnessPct != null) brightnessPct.setText(p + "%");
        if (brightnessBar != null) brightnessBar.setPercent(p);
    }

    /** Sync edge sliders + % with reality (hardware keys etc). */
    private void refreshVolumeBrightness() {
        if (volumeBar == null || brightnessBar == null) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int pct = 0;
        if (am != null) pct = StartLogic.percentOf(
                am.getStreamVolume(AudioManager.STREAM_MUSIC),
                am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        volumeBar.setPercent(pct);
        if (volumePct != null) volumePct.setText(pct + "%");
        if (speakerBtn != null)
            speakerBtn.setText(pct == 0 ? "🔇" : "🔊");
        float cur = getWindow().getAttributes().screenBrightness;
        int bpct;
        if (cur > 0f) bpct = Math.round(cur * 100);
        else {
            int sys = 128;
            try {
                sys = android.provider.Settings.System.getInt(
                        getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS);
            } catch (Exception ignored) { }
            bpct = StartLogic.percentOf(sys, 255);
        }
        applyBrightnessPct(bpct, false);
        updateInfoLine();
    }

    /** Layered seek: presses accumulate, one seek 120ms after
     *  the last press, floating label shows the running total. */
    private void skipSeek(long deltaMs) {
        if (live) return;
        seekAccumMs += deltaMs;
        long target = StartLogic.seekTargetMs(seekBaseMs(),
                seekAccumMs, durMs());
        if (seekLabel != null) {
            seekLabel.setText((seekAccumMs > 0 ? "▶▶ +" : "◀◀ -")
                    + (Math.abs(seekAccumMs) / 1000) + "s   "
                    + fmtTime(target));
            seekLabel.setVisibility(View.VISIBLE);
        }
        ui.removeCallbacks(seekExec);
        ui.postDelayed(seekExec,
                StartLogic.seekDebounceMs());
    }

    /**
     * Channels dialog (Ahmed): category pane/filter + search
     * field with clear, current channel marked, zap on select.
     * Mouse/remote/touch: direct row listeners + ListView item
     * click (D-pad OK), rows never clickable-without-listener.
     */
    /** List button/dialog name by content (never plain "List"
     *  for episodes/movies — Ahmed photo). */
    private String listLabel() {
        if (live) return quran ? "Radios" : "Channels";
        if (quran) return "Surahs";
        return contentKind == 3 ? "Episodes"
                : contentKind == 1 ? "Movies" : "List";
    }

    private void channelListDialog() {
        if (names == null || names.isEmpty()) {
            Ui.toast(this, "No channels to show",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final int kind = getIntent().getIntExtra("kind", live ? 0 : 1);
        // Dialog playlist: starts as the current list; picking
        // another category loads that category from the catalogue
        // (Ahmed: show ALL categories, not only the current one —
        // the player only receives the current category's items).
        final ArrayList<String> dUrls = new ArrayList<>(urls);
        final ArrayList<String> dNames = new ArrayList<>(names);
        final ArrayList<String> dKeys = new ArrayList<>(keys);
        final ArrayList<String> dCats = new ArrayList<>();
        final ArrayList<String> dCatIds = new ArrayList<>();
        final ArrayList<String> dServers = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            dCats.add(catOf(i));
            dCatIds.add(catIdOf(i));
            dServers.add(servers != null && i < servers.size()
                    ? servers.get(i) : "");
        }
        final boolean[] dIsCurrent = {true};
        final String curKey = idx >= 0 && idx < keys.size()
                ? keys.get(idx) : "";
        // Category entries: [0]=All/current list, then every
        // catalogue category for this kind across all accounts.
        final java.util.List<String> catLabels =
                new java.util.ArrayList<>();
        final java.util.List<String> catIds =
                new java.util.ArrayList<>(); // acctId|rawCat, null=All
        catLabels.add("All  ·  " + names.size());
        catIds.add(null);
        // Episodes (kind 3): the left pane is SEASONS, not
        // catalogue categories. Episodes are not in the
        // catalogue category load below (kind <= 2), so the
        // pane stayed on "All" alone (Ahmed photo). Season
        // comes from cats ("Season N", set by MainActivity
        // from the panel season key) or the title SxxExx.
        final boolean episodes = kind == 3;
        final int[] selSeason = {-1}; // -1 = All
        if (episodes) {
            java.util.TreeMap<Integer, Integer> seasonCounts =
                    new java.util.TreeMap<>();
            for (int i = 0; i < names.size(); i++) {
                int sn = NameLogic.seasonOf(names.get(i),
                        i < dCats.size() ? dCats.get(i) : "");
                if (sn > 0) seasonCounts.put(sn,
                        seasonCounts.containsKey(sn)
                                ? seasonCounts.get(sn) + 1 : 1);
            }
            for (java.util.Map.Entry<Integer, Integer> e
                    : seasonCounts.entrySet()) {
                catLabels.add("Season " + e.getKey()
                        + "  ·  " + e.getValue());
                catIds.add("season:" + e.getKey());
            }
        }
        final String[] selCatId = {null};
        if (episodes && idx >= 0 && idx < names.size()) {
            // Open on the playing episode's season, like the
            // seasons screen; All stays one pick away.
            int cur = NameLogic.seasonOf(names.get(idx),
                    idx < dCats.size() ? dCats.get(idx) : "");
            if (cur > 0 && catIds.contains("season:" + cur)) {
                selSeason[0] = cur;
                selCatId[0] = "season:" + cur;
            }
        }
        final boolean[] selIsCurrentCat = {false};
        final java.util.List<Integer> catShown =
                new java.util.ArrayList<>();
        final java.util.List<Integer> shown =
                new java.util.ArrayList<>();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.SURF);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 12),
                Ui.dp(this, 18), Ui.dp(this, 12));
        // Two search bars (Ahmed): categories + channels.
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.EditText catSearch =
                Ui.field(this, episodes ? "Search seasons"
                        : "Search categories", false);
        searchRow.addView(catSearch, new LinearLayout.LayoutParams(
                0, Ui.dp(this, 42), 1f));
        android.widget.EditText search =
                Ui.field(this, "Search "
                        + listLabel().toLowerCase(
                                java.util.Locale.US), false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 42), 1f); slp.leftMargin = Ui.dp(this, 8);
        searchRow.addView(search, slp);
        Button clear = Ui.button(this, "✕ Clear");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 42));
        clp.leftMargin = Ui.dp(this, 8);
        searchRow.addView(clear, clp);
        root.addView(searchRow);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.ListView catList =
                new android.widget.ListView(this);
        android.widget.ListView chanList =
                new android.widget.ListView(this);
        for (android.widget.ListView lv :
                new android.widget.ListView[]{catList, chanList}) {
            lv.setDivider(null); lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable
                    .ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setCacheColorHint(Ui.SURF);
            lv.setBackgroundColor(0);
            // NO choice mode: AbsListView.obtainView overwrites
            // the adapter's manual setChecked(applied) with its
            // own empty check states after getView, so the
            // current category / playing channel checked fill
            // never painted (Ahmed photo: category placed in
            // view, no highlight). Checked here is applied
            // state painted by the adapter, not list choice;
            // D-pad selection is separate and unchanged.
            lv.setChoiceMode(
                    android.widget.ListView.CHOICE_MODE_NONE);
            lv.setItemsCanFocus(false);
            lv.setPadding(0, 0, 0, Ui.dp(this, 12));
            lv.setClipToPadding(false);
            Ui.smoothList(lv);
        }
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int bodyH = Math.min(Ui.dp(this, 520),
                (int) (screenH * 0.68f));
        LinearLayout.LayoutParams catLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 260), bodyH);
        catLp.topMargin = Ui.dp(this, 10);
        catLp.rightMargin = Ui.dp(this, 12);
        body.addView(catList, catLp);
        LinearLayout.LayoutParams chanLp = new LinearLayout.LayoutParams(
                0, bodyH, 1f);
        chanLp.topMargin = Ui.dp(this, 10);
        body.addView(chanList, chanLp);
        root.addView(body);

        AlertDialog dialog = Ui.dialog(this)
                .setTitle(listLabel() + (live || quran
                        || idx < 0 || idx >= names.size() ? ""
                        : "  \u00b7  " + names.get(idx)))
                .setView(root)
                .setNegativeButton("Close", null).create();
        final boolean[] dialogOpen = {true};
        dialog.setOnDismissListener(d -> dialogOpen[0] = false);

        final Runnable[] rebuildChans = new Runnable[1];
        final Runnable[] rebuildCats = new Runnable[1];
        final Ui.IntAction pickCat = entry -> {
                if (entry < 0
                        || entry >= catIds.size()) return;
                String id = catIds.get(entry);
                selCatId[0] = id;
                selIsCurrentCat[0] = false;
                // Mouse/touch pick does not move list selection:
                // stale selected row kept the highlight and D-pad
                // continued from the old category (tab pattern).
                // Sync only when the picked row is visible, so
                // scroll never jumps.
                int at = catShown.indexOf(entry);
                if (at >= 0
                        && catList.getSelectedItemPosition() != at) {
                    android.view.View child = catList.getChildAt(
                            at - catList.getFirstVisiblePosition());
                    if (child != null)
                        catList.setSelectionFromTop(at,
                                child.getTop()
                                        - catList.getPaddingTop());
                }
                if (id != null && id.startsWith("season:")) {
                    // Filter only: d* stay the full episode
                    // list, shown indices stay original, so
                    // zap and Next/Prev still cross seasons.
                    try {
                        selSeason[0] = Integer.parseInt(
                                id.substring(7));
                    } catch (Exception ignored) {
                        selSeason[0] = -1;
                    }
                    dIsCurrent[0] = true;
                    rebuildCats[0].run(); rebuildChans[0].run();
                    return;
                }
                if (id == null) { // All = the list we came from
                    selSeason[0] = -1;
                    dUrls.clear(); dUrls.addAll(urls);
                    dNames.clear(); dNames.addAll(names);
                    dKeys.clear(); dKeys.addAll(keys);
                    dCats.clear(); dCatIds.clear();
                    dServers.clear();
                    for (int i = 0; i < names.size(); i++) {
                        dCats.add(catOf(i));
                        dCatIds.add(catIdOf(i));
                        dServers.add(servers != null
                                && i < servers.size()
                                ? servers.get(i) : "");
                    }
                    dIsCurrent[0] = true;
                    rebuildCats[0].run(); rebuildChans[0].run();
                    return;
                }
                // Load this category from the catalogue off-thread.
                dNames.clear(); dNames.add("Loading…");
                dUrls.clear(); dUrls.add("");
                dKeys.clear(); dKeys.add("");
                dCats.clear(); dCats.add("");
                dCatIds.clear(); dCatIds.add("");
                dServers.clear(); dServers.add("");
                dIsCurrent[0] = false;
                rebuildCats[0].run(); rebuildChans[0].run();
                final String wantId = id;
                new Thread(() -> {
                    ArrayList<String> u = new ArrayList<>(),
                            n = new ArrayList<>(), k = new ArrayList<>(),
                            c = new ArrayList<>(), ci = new ArrayList<>(),
                            sv = new ArrayList<>();
                    try {
                        int bar = wantId.indexOf('|');
                        String acctId = wantId.substring(0, bar);
                        String rawCat = wantId.substring(bar + 1);
                        Account acct = null;
                        java.util.Map<String, Account> byId =
                                new java.util.HashMap<>();
                        for (Account a : store.accounts()) {
                            byId.put(a.id, a);
                            if (a.id.equals(acctId)) acct = a;
                        }
                        Db db = new Db(PlayerActivity.this);
                        Db.Query q = new Db.Query();
                        q.where = "acctId=? AND kind=? AND cat=?";
                        q.args = new ArrayList<>(java.util.Arrays
                                .asList(acctId, String.valueOf(kind),
                                        rawCat));
                        q.acctOrder = new ArrayList<>(
                                java.util.Collections
                                        .singletonList(acctId));
                        String label = catLabels.get(entry);
                        int dot = label.lastIndexOf("  ·  ");
                        if (dot > 0) label = label.substring(0, dot);
                        for (Item it : db.page(q, 0, 1000)) {
                            if (it.kind == 2 && (it.url == null
                                    || it.url.isEmpty())) continue;
                            Account a = byId.get(it.acctId);
                            String url = it.url != null
                                    && it.url.length() > 0 ? it.url
                                    : a == null ? ""
                                    : new Api(a).streamUrl(it);
                            if (url == null || url.isEmpty()) continue;
                            u.add(url); n.add(it.name); k.add(it.key());
                            c.add(label); ci.add(wantId);
                            sv.add(a == null ? "" : a.name);
                        }
                        db.close();
                    } catch (Exception ignored) { }
                    ui.post(() -> {
                        if (!dialogOpen[0]
                                || !wantId.equals(selCatId[0])) return;
                        if (n.isEmpty()) {
                            n.add("Nothing in this category");
                            u.add(""); k.add(""); c.add("");
                            ci.add(""); sv.add("");
                        }
                        dUrls.clear(); dUrls.addAll(u);
                        dNames.clear(); dNames.addAll(n);
                        dKeys.clear(); dKeys.addAll(k);
                        dCats.clear(); dCats.addAll(c);
                        dCatIds.clear(); dCatIds.addAll(ci);
                        dServers.clear(); dServers.addAll(sv);
                        rebuildChans[0].run();
                        chanList.setSelectionFromTop(0, 0);
                    });
                }).start();
        };

        android.widget.ArrayAdapter<Integer> catAdapter =
                new android.widget.ArrayAdapter<Integer>(this,
                        android.R.layout.simple_list_item_1,
                        catShown) {
            @Override public View getView(int pos, View convert,
                    ViewGroup parent) {
                android.widget.CheckedTextView row =
                        dialogRowView(convert);
                int entry = getItem(pos);
                row.setText(entry < 0
                        ? "Nothing matches — clear search"
                        : catLabels.get(entry));
                String id = entry < 0 ? "" : catIds.get(entry);
                boolean appliedCat = entry >= 0
                        && (selIsCurrentCat[0]
                        ? id != null && id.equals(selCatId[0])
                        : (id == null && selCatId[0] == null)
                        || (id != null && id.equals(selCatId[0])));
                row.setChecked(appliedCat);
                // Explicit applied fill, like the previewing
                // row: paints while focus/selection outline
                // is in the channel list (both lists at once).
                Ui.setApplied(row, appliedCat);
                row.setContentDescription(String.valueOf(entry));
                row.setOnClickListener(v -> {
                    if (entry >= 0) pickCat.run(entry);
                });
                guaranteedRowPress(row, key -> {
                    try { pickCat.run(Integer.parseInt(key)); }
                    catch (Exception ignored) { }
                });
                return row;
            }
        };
        catList.setAdapter(catAdapter);
        catList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < catShown.size())
                pickCat.run(catShown.get(pos));
        });

        final Ui.IntAction zapDialog = pos -> {
            if (pos < 0 || pos >= dNames.size()
                    || dKeys.get(pos).isEmpty()) return;
            dialog.dismiss();
            if (dIsCurrent[0]) {
                if (pos != idx) zapTo(pos);
                else jumpLiveEdge(0, true); // re-picked open
                // channel after browsing: current scene, not old
                return;
            }
            // Another category: swap the playlist, then zap.
            // Save the old item's resume point first.
            savePos();
            urls = new ArrayList<>(dUrls);
            names = new ArrayList<>(dNames);
            keys = new ArrayList<>(dKeys);
            cats = new ArrayList<>(dCats);
            suspectCats = new ArrayList<>(dCats);
            PlayerActivity.this.catIds =
                    new ArrayList<>(dCatIds);
            servers = new ArrayList<>(dServers);
            altUrls = null;
            prevIdx = -1;
            startFresh(pos);
            store.addHistory(keys.get(pos), names.get(pos), kind);
            showBar();
        };
        android.widget.ArrayAdapter<Integer> chanAdapter =
                new android.widget.ArrayAdapter<Integer>(this,
                        android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int pos, View convert,
                    ViewGroup parent) {
                android.widget.CheckedTextView row =
                        dialogRowView(convert);
                int i = getItem(pos);
                boolean cur = i >= 0 && i < dKeys.size()
                        && curKey.equals(dKeys.get(i))
                        && !curKey.isEmpty();
                String needs = i < 0 || i >= dKeys.size() ? ""
                        : ScrollLogic.rowTag(
                                Learn.measuredQuality(store,
                                        dKeys.get(i)),
                                StartLogic.needsEngineLabel(
                                        Learn.needsEngine(store,
                                                dKeys.get(i))));
                row.setText(i < 0 ? "Nothing matches — clear search"
                        : (cur ? "▶ " : "")
                        + QuranLogic.numberedLabel(i + 1,
                                dNames.get(i))
                        + (needs.isEmpty() ? ""
                                : "  ·  " + needs));
                row.setChecked(cur);
                Ui.setApplied(row, cur);
                row.setOnClickListener(v -> zapDialog.run(i));
                row.setContentDescription(String.valueOf(i));
                guaranteedRowPress(row, key -> {
                    try { zapDialog.run(Integer.parseInt(key)); }
                    catch (Exception ignored) { }
                });
                return row;
            }
        };
        chanList.setAdapter(chanAdapter);
        chanList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size())
                zapDialog.run(shown.get(pos));
        });

        rebuildCats[0] = () -> {
            // Keep the selected CATEGORY, not its old row
            // number (same as channels below): filtering
            // changes row numbers, and the old number then
            // highlighted a different category.
            int cFirst = catList.getFirstVisiblePosition();
            int cLast = catList.getLastVisiblePosition();
            int cSel = catList.getSelectedItemPosition();
            int keepCat = cSel >= 0 && cSel < catShown.size()
                    ? catShown.get(cSel) : -1;
            View cSelChild = catList.getChildAt(cSel - cFirst);
            int cSelTop = cSelChild == null ? -1
                    : cSelChild.getTop() - catList.getPaddingTop();
            View cChild = catList.getChildAt(0);
            int cTop = cChild == null ? 0
                    : cChild.getTop() - catList.getPaddingTop();
            String q = SearchIndex.normalize(
                    catSearch.getText().toString().trim());
            catShown.clear();
            for (int i = 0; i < catLabels.size(); i++) {
                if (!q.isEmpty() && !SearchIndex.normalize(
                        catLabels.get(i)).contains(q)) continue;
                catShown.add(i);
            }
            if (catShown.isEmpty()) catShown.add(-1);
            catAdapter.notifyDataSetChanged();
            int keep = catShown.indexOf(keepCat);
            if (keep >= 0 && ScrollLogic.selInWindow(cFirst,
                    cLast, cSel) && cSelTop >= 0) {
                catList.setSelectionFromTop(keep, cSelTop);
            } else if (ScrollLogic.needsRestore(cFirst, cLast,
                    cSel, catShown.size())
                    || keep < 0 && cFirst > 0) {
                // Wheel-scrolled / filtered out: preserve the
                // scroll window, never jump to a stale row.
                catList.setSelectionFromTop(
                        ScrollLogic.restoreFirst(cFirst,
                                catShown.size()), cTop);
            } else if (keep >= 0 && keep != cSel) {
                Ui.selectInPlace(catList, keep);
            }
        };
        rebuildChans[0] = () -> {
            // Keep the selected CHANNEL, not its old row number:
            // filtering changes row numbers, and forcing the old
            // number to the top jumped scroll while searching.
            int oldPos = chanList.getSelectedItemPosition();
            int keepItem = oldPos >= 0 && oldPos < shown.size()
                    ? shown.get(oldPos) : -1;
            int topOff = 0;
            android.view.View selChild = chanList.getChildAt(
                    oldPos - chanList.getFirstVisiblePosition());
            if (selChild != null) topOff = selChild.getTop()
                    - chanList.getPaddingTop();
            String q = SearchIndex.normalize(
                    search.getText().toString().trim());
            shown.clear();
            for (int i = 0; i < dNames.size(); i++) {
                if (selSeason[0] > 0 && NameLogic.seasonOf(
                        dNames.get(i), i < dCats.size()
                                ? dCats.get(i) : "")
                        != selSeason[0]) continue;
                if (!q.isEmpty() && !SearchIndex.normalize(
                        dNames.get(i)).contains(q)) continue;
                shown.add(i);
            }
            if (shown.isEmpty()) shown.add(-1);
            int first = chanList.getFirstVisiblePosition();
            View fChild = chanList.getChildAt(0);
            int fTop = fChild == null ? 0
                    : fChild.getTop() - chanList.getPaddingTop();
            chanAdapter.notifyDataSetChanged();
            int keep = shown.indexOf(keepItem);
            if (keep >= 0 && selChild != null) {
                chanList.setSelectionFromTop(keep, topOff);
                return;
            }
            if (ScrollLogic.preserveWindow(first, shown.size())
                    && (keep >= 0 || first > 0)) {
                // Selected channel off screen (wheel-browsed):
                // preserve the scroll window. topOff was 0
                // here, pinning the selected channel to the
                // top on every search/category rebuild.
                chanList.setSelectionFromTop(
                        ScrollLogic.restoreFirst(first,
                                shown.size()), fTop);
                return;
            }
            if (keep >= 0) {
                Ui.selectInPlace(chanList, keep);
                return;
            }
            int cur = -1;
            for (int i = 0; i < shown.size(); i++) {
                int s = shown.get(i);
                if (s >= 0 && s < dKeys.size()
                        && curKey.equals(dKeys.get(s))) cur = i;
            }
            Ui.selectInPlace(chanList, Math.max(0, cur));
        };
        android.text.TextWatcher watcher =
                new android.text.TextWatcher() {
            @Override public void afterTextChanged(
                    android.text.Editable e) {
                rebuildCats[0].run(); rebuildChans[0].run();
            }
            @Override public void beforeTextChanged(CharSequence a,
                    int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a,
                    int b, int c, int d) { }
        };
        catSearch.addTextChangedListener(watcher);
        search.addTextChangedListener(watcher);
        clear.setOnClickListener(v -> {
            catSearch.setText("");
            search.setText("");
            rebuildCats[0].run(); rebuildChans[0].run();
        });
        rebuildCats[0].run();
        rebuildChans[0].run();
        dialog.show();
        chanList.post(() -> {
            // Playing channel/category highlighted in place
            // with context above, never pinned to the top.
            int cur = shown.indexOf(idx);
            Ui.selectInPlace(chanList, Math.max(0, cur));
            chanList.requestFocus();
            int catAt = catShown.indexOf(
                    catIds.indexOf(selCatId[0]));
            if (catAt > 0) Ui.selectInPlace(catList, catAt);
        });

        // All categories from the catalogue (not just the current
        // list's), off-thread; hidden categories
        // stay out, except the one already playing.
        if (!quran && kind >= 0 && kind <= 2) {
            new Thread(() -> {
                java.util.List<String> labels =
                        new java.util.ArrayList<>();
                java.util.List<String> ids =
                        new java.util.ArrayList<>();
                String curCatLabel = catOf(idx);
                String curCatId = catIdOf(idx);
                String matchId = null;
                try {
                    java.util.List<Account> accts = store.accounts();
                    java.util.List<String> acctIds =
                            new java.util.ArrayList<>();
                    java.util.Map<String, String> acctNames =
                            new java.util.HashMap<>();
                    for (Account a : accts) {
                        acctIds.add(a.id);
                        acctNames.put(a.id, a.name);
                    }
                    if (!acctIds.isEmpty()) {
                        Db db = new Db(this);
                        java.util.Set<String> hidden =
                                store.hiddenCats();
                        for (Cat c : db.cats(acctIds, kind,
                                accts.size() > 1, acctNames)) {
                            // Exact identity first; name match
                            // only with no id handed over, so a
                            // same-named category on another
                            // server never takes the highlight.
                            boolean isCur = HighlightLogic
                                    .currentCatEntry(
                                        java.util.Collections
                                                .singletonList(c.id),
                                        curCatId,
                                        java.util.Collections
                                                .singletonList(c.name),
                                        curCatLabel) == 0;
                            if (!isCur && hidden.contains(c.id))
                                continue;
                            if (isCur && matchId == null)
                                matchId = c.id;
                            labels.add(c.name + "  ·  " + c.count);
                            ids.add(c.id);
                        }
                        db.close();
                    }
                } catch (Exception ignored) { }
                final String foundMatch = matchId;
                ui.post(() -> {
                    if (!dialogOpen[0] || labels.isEmpty()) return;
                    catLabels.clear();
                    catIds.clear();
                    catLabels.add("All  ·  " + names.size());
                    catIds.add(null);
                    catLabels.addAll(labels);
                    catIds.addAll(ids);
                    if (selCatId[0] == null && foundMatch != null) {
                        // Mark the playing category; the channel
                        // list stays the current list until the
                        // user picks a category.
                        selCatId[0] = foundMatch;
                        selIsCurrentCat[0] = true;
                    }
                    int scrolled = catList
                            .getFirstVisiblePosition();
                    rebuildCats[0].run();
                    int sel = catIds.indexOf(selCatId[0]);
                    int at = catShown.indexOf(sel);
                    // Only place the playing category if the
                    // user has not already scrolled categories
                    // away; a late publish must not jump scroll.
                    if (at > 0 && scrolled == 0)
                        Ui.selectInPlace(catList, at);
                });
            }).start();
        }
    }

    private String catOf(int i) {
        if (cats != null && i >= 0 && i < cats.size()
                && cats.get(i) != null && !cats.get(i).isEmpty())
            return cats.get(i);
        return listLabel();
    }

    private String catIdOf(int i) {
        return catIds != null && i >= 0 && i < catIds.size()
                && catIds.get(i) != null ? catIds.get(i) : "";
    }

    /** Themed dialog row with direct listener set by caller. */

    /** v0.9.24: decide click on ACTION_UP ourselves (identity =
     *  contentDescription captured at DOWN); Android click
     *  delivery cancelled by rebinds under the press. */
    private void guaranteedRowPress(View row,
            Ui.StrAction open) {
        row.setClickable(true); row.setFocusable(false);
        final String[] key = {null};
        final float[] xy = new float[2];
        final long[] at = {0};
        row.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                key[0] = String.valueOf(v.getContentDescription());
                xy[0] = e.getX(); xy[1] = e.getY();
                at[0] = System.currentTimeMillis();
                v.setPressed(true); return true;
            }
            if (a == android.view.MotionEvent.ACTION_MOVE) return true;
            if (a == android.view.MotionEvent.ACTION_UP
                    || a == android.view.MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                if (a == android.view.MotionEvent.ACTION_UP
                        && key[0] != null
                        && ScrollLogic.pressDecision(at[0],
                                System.currentTimeMillis(),
                                e.getX() - xy[0], e.getY() - xy[1],
                                Ui.dp(this, 28))
                                != ScrollLogic.PRESS_NONE)
                    open.run(key[0]);
                key[0] = null; return true;
            }
            return false;
        });
    }

    private android.widget.CheckedTextView dialogRowView(
            View convert) {
        android.widget.CheckedTextView row;
        if (convert instanceof android.widget.CheckedTextView) {
            row = (android.widget.CheckedTextView) convert;
        } else {
            row = new android.widget.CheckedTextView(this);
            row.setTextColor(Ui.TXT);
            row.setTextSize(15.5f);
            row.setSingleLine(true);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(Ui.dp(this, 44));
            row.setPadding(Ui.dp(this, 18), Ui.dp(this, 6),
                    Ui.dp(this, 18), Ui.dp(this, 6));
            row.setCheckMarkTintList(android.content.res
                    .ColorStateList.valueOf(Ui.ACCENT));
            row.setBackground(Ui.dialogRowBg(this));
            row.setClickable(true);
            row.setFocusable(false);
        }
        return row;
    }

    /** Canonical favourite key for the current item:
     *  episode -> its series parent when linked. */
    private String favouriteKey() {
        if (keys == null || idx < 0 || idx >= keys.size())
            return "";
        String key = keys.get(idx);
        return StartLogic.favouriteKey(contentKind, key,
                contentKind == 3
                        ? store.seriesKeyForEpisode(key) : "");
    }

    /** Filled when the canonical key is favourited, or a
     *  legacy episode-key favourite from before the series
     *  link existed (star must not lie either way). */
    private boolean isFavourite() {
        if (keys == null || idx < 0 || idx >= keys.size())
            return false;
        return store.favs.contains(favouriteKey())
                || store.favs.contains(keys.get(idx));
    }

    private void updateFavBtn() {
        if (favBtn == null) return;
        boolean show = !quran;
        favBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        boolean fav = isFavourite();
        String star = StartLogic.favouriteStar(fav);
        if (!star.equals(favBtn.getText().toString()))
            favBtn.setText(star);
        favBtn.setTextColor(fav ? Ui.GOLD : Ui.TXT);
        favBtn.setContentDescription(fav
                ? "Remove from favourites"
                : "Add to favourites");
    }

    /** Top-bar star + MENU share this: one toggle, star
     *  repaints at once, playback untouched. Removing also
     *  clears a legacy episode-key favourite so Series
     *  Favourites cannot keep a duplicate row. */
    private void toggleFavourite() {
        // Quran: no top-bar star, but MENU favourite is
        // this same toggle and must keep working there.
        if (keys == null || idx < 0
                || idx >= keys.size()) return;
        boolean now = !isFavourite();
        if (now) {
            store.setFav(favouriteKey(), true);
        } else {
            store.setFav(favouriteKey(), false);
            store.setFav(keys.get(idx), false);
        }
        updateFavBtn();
        Ui.toast(this, now ? "\u2605 Favourite"
                : "Removed favourite",
                Toast.LENGTH_SHORT).show();
        showBar();
    }

    /** EgyMayor Player IN this GUI (Ahmed 2027-01-02:
     *  separate GUI why / use existing). Same surface,
     *  same bars, same dialogs; only the engine swaps.
     *  Built-in stops first (mp parked, proxy closed,
     *  retry cancelled) so one connection only.
     *  Back returns to list/preview as before.
     *  Built-in v198 kept setting untouched. */
    private void openOwnPlayer() {
        openOwnPlayer(egyActive ? egySw
                : manualHoldVideoSw == 1
                        || videoSwFallback);
    }

    private void openOwnPlayer(boolean sw) {
        try {
            if (egyActive && egy != null) {
                if (egySw != sw) {
                    egySw = sw;
                    egy.setSw(sw);
                }
                showBar();
                return;
            }
            long capPos = live ? 0 : curPosMs();
            savePos();
            long pos = live ? 0 : StartLogic
                    .switchPosMs(capPos,
                            pendingSeekMs,
                            (keys != null && idx >= 0
                                    && idx < keys.size())
                                    ? StartLogic
                                            .autoResumeMs(
                                                    false,
                                                    store.resume(
                                                            keys.get(idx)),
                                                    store.duration(
                                                            keys.get(idx)))
                                    : 0);
            // Stop Built-in completely first.
            if (retryRunnable != null)
                ui.removeCallbacks(retryRunnable);
            reconnectPending = false;
            releaseBuiltIn();
            releaseLoudness();
            egyActive = true;
            egySw = sw;
            gaveUp = false;
            userPaused = false;
            startEgyMayorCurrent(pos);
            armWatchdog();
            showBar();
        } catch (Throwable t) {
            egyActive = false;
            Ui.toast(this, "EgyMayor Player failed",
                    Toast.LENGTH_SHORT).show();
            showBar();
        }
    }

    private void startEgyMayorCurrent(long posMs) {
        if (egy == null)
            egy = new EgyMayorEngine(() -> ui.post(() -> {
                if (egyActive) egyTick();
            }));
        egyOpenAtMs = System.currentTimeMillis();
        egyLastTickMs = egyOpenAtMs;
        egyEndedHandled = false;
        readyOnce = false;
        renderedFrame = false;
        showStaleCover();
        if (msg != null) msg.setText("Loading\u2026");
        int egyCushion = StartLogic.effectiveCushionMs(
                StartLogic.bufferSettingMs(store
                        .playerSetting("EgyMayor Player",
                                "buffer_cushion_ms", "")),
                cushionMs);
        egy.setBoostDb(boostDb);
        egy.setLanguages(
                store.setting("audio_lang", "ar"),
                store.setting("text_lang", "ar"));
        egy.start(currentUrl(),
                UAS[Math.max(0, Math.min(uaIdx,
                        UAS.length - 1))],
                currentReferer(), names.get(idx), live,
                quran, posMs,
                StartLogic.effectiveSpeed(speed,
                        runtimeSpeedReset),
                egySw,
                store.playerSettingBool("EgyMayor Player",
                        "normalize",
                        store.playerSettingBool("Built-in",
                                "normalize", false)),
                egyCushion,
                getResources().getDisplayMetrics()
                        .heightPixels,
                surface != null && surfaceReady
                        ? surface.getHolder().getSurface()
                        : null);
        updateInfoLine();
    }

    private void stopEgyMayor() {
        savePos();
        egyActive = false;
        if (egy != null) egy.stop();
        if (egySubtitle != null)
            egySubtitle.setVisibility(View.GONE);
    }

    /** EgyMayor mode GUI refresh (watchdog tick +
     *  engine listener): same seek bar, play label,
     *  glyph, info line, msg and subtitle overlay as
     *  Built-in. No Built-in watchdog/ladder runs. */
    private void egyTick() {
        if (egy == null || gaveUp || !resumed) return;
        long now = System.currentTimeMillis();
        // Audio-only proof (v228 Quran/radio): no
        // rendered frame ever; PCM bytes prove play.
        // Rendered-only gating ladder-killed working
        // Quran at start timeout, never requested
        // audio focus, never saved Continue.
        boolean egyProof = egy.rendered() > 0
                || StartLogic.audioOnlyProof(quran,
                        egy.noVideo(), egy.pcmBytes());
        if (egy.isPlaying() && egyProof)
            playedMs += StartLogic.playedDeltaMs(
                    egyLastTickMs, now);
        egyLastTickMs = now;
        if (egy.videoW() > 0
                && (videoW != egy.videoW()
                        || videoH != egy.videoH())) {
            videoW = egy.videoW();
            videoH = egy.videoH();
            applyAspect();
        }
        // AFR for EgyMayor (v226): fps was only fed
        // from Built-in track/proxy paths, so EgyMayor
        // 25fps stayed on 60Hz (DISPLAY fps -, judder,
        // dropped 0, Ahmed photo). Measured PTS fps
        // from the engine drives the same display-mode
        // match Built-in uses, once per fps change.
        float egyFps = egy.measuredFps();
        if (egyFps > 0 && videoW > 0 && videoH > 0
                && egy.rendered() == 0
                && Math.abs(egyFps - videoFps) > 0.5f) {
            videoFps = egyFps;
            matchDisplayMode(true);
        }
        if (egyProof && !readyOnce) {
            readyOnce = true;
            renderedFrame = egy.rendered() > 0;
            hideStaleCover();
            Ui.requestAudioFocus(this);
        }
        if (seekPending && egy.isPlaying()
                && Math.abs(egy.posMs() - seekTargetMs)
                        < 3000) {
            seekDone();
            pendingSeekMs = 0;
        }
        if ("Ended".equals(egy.state())
                && !egyEndedHandled && !live) {
            // EgyMayor Ended never reached onEnded:
            // Quran surah repeat/next + Continue and
            // Movies/Series auto-next dead in EgyMayor.
            egyEndedHandled = true;
            onEnded(false);
            return;
        }
        // EgyMayor retry ladder (v227): EgyMayor had
        // none, Error shown at once, no form/UA
        // rotation, producer-dead verdict Built-in
        // only. Preview worked/fullscreen in0 died
        // here. Material alternate form/UA inside
        // the counted policy, neutral status.
        // Stranded retry watchdog (Ahmed v229
        // reconnecting: Error no video format V0 A0
        // bytes0 producerDone attempts0 total24.3):
        // retry runnable gen/idx mismatch returned
        // silently, reconnectPending stayed true,
        // ladder blocked forever. Deadline +5s with
        // no proof = clear pending, ladder refires.
        if (reconnectPending && !egyProof
                && reconnectDeadlineMs > 0
                && now > reconnectDeadlineMs + 5000) {
            reconnectPending = false;
            reconnectDeadlineMs = 0;
            trace("egy retry stranded, refire ladder");
        }
        if (!reconnectPending && !gaveUp
                && !userPaused) {
            String egyWhy = null;
            BuiltinProxy.Session dps =
                    BuiltinProxy.current();
            if (!egyProof && dps != null
                    && now - egyOpenAtMs > 1500
                    && StartLogic
                            .builtinProxyDeadBeforeFirstByte(
                                    dps.producerDone,
                                    dps.upstreamBytes,
                                    readyOnce, false)) {
                lastHttpCode =
                        dps.lastUpstreamHttpStatus;
                egyWhy = "DECIDED signal="
                        + "proxy-producer running=true"
                        + " producerDone=true"
                        + " upstreamBytes="
                        + dps.upstreamBytes
                        + " http=" + lastHttpCode
                        + " " + dps.error;
            } else if ("Error".equals(egy.state())
                    && !egyProof) {
                egyWhy = egy.error();
            } else if (!egyProof && live && !quran
                    && dps != null
                    && dps.upstreamBytes == 0
                    && dps.lastUpstreamHttpStatus == 0
                    && now - egyOpenAtMs > StartLogic
                            .egyZeroByteTimeoutMs(
                                    attemptsThisItem)) {
                // v239 HEVC LATM V0 A0 bytes0 http0
                // producerAlive: connect/DNS/silent
                // drop, verdict sooner, form/UA retry
                // inside counted policy.
                egyWhy = "DECIDED signal=start-timeout"
                        + " running=true surface=valid"
                        + " rendered=0 pcmBytes="
                        + egy.pcmBytes()
                        + " upstreamBytes=0 http=0"
                        + " producerAlive="
                        + dps.producerAlive();
            } else if (!egyProof
                    && (surfaceReady || quran
                        || egy.noVideo())
                    && now - egyOpenAtMs > StartLogic
                            .startTimeoutMs(live,
                                    attemptsThisItem,
                                    quran, isCatchup())
                    && StartLogic.egyStartTimeoutVerdict(
                            egy.queueV(), egy.bufferedMs(),
                            egy.rendered())) {
                egyWhy = "DECIDED signal=start-timeout"
                        + " running=true surface=valid"
                        + " rendered=0 pcmBytes="
                        + egy.pcmBytes();
            }
            if (!egyProof && egyWhy == null
                    && now - egyOpenAtMs > StartLogic
                            .startTimeoutMs(live,
                                    attemptsThisItem,
                                    quran, isCatchup())
                    && !StartLogic.egyStartTimeoutVerdict(
                            egy.queueV(), egy.bufferedMs(),
                            egy.rendered()))
                egyOpenAtMs = now; // delivery proven, wait
            if (egyWhy != null && !egyWhy.isEmpty()) {
                lastErrorHint = " " + egyWhy;
                trace("egy error: " + egyWhy);
                logError("Playback error", egyWhy);
                if (!claimRetry(egyWhy)) {
                    if (gaveUp && egy != null)
                        egy.stop();
                    return;
                }
                int step = StartLogic
                        .egyRetryMaterial(reconnects);
                boolean changed = false;
                if (!quran && step == 0)
                    changed = nextFmt(true);
                if (!changed && !quran) {
                    uaRotations++;
                    uaIdx = StartLogic
                            .playerTestNextUaIndex(pt(),
                                    uaIdx);
                }
                if (egy != null) egy.stop();
                pendingSeekMs = StartLogic
                        .reconnectResumeMs(live,
                                curPosMs(), pendingSeekMs);
                msg.setText(retryStatusText());
                scheduleRetryStart(true);
                return;
            }
        }
        if (msg != null) {
            String st = egy.state();
            String m = "Error".equals(st)
                    ? retryStatusText()
                    : "Buffering".equals(st)
                            ? "Buffering\u2026"
                    : "Loading".equals(st)
                            && !egyProof
                            ? "Loading\u2026" : "";
            if (!m.contentEquals(msg.getText()))
                msg.setText(m);
        }
        if (egySubtitle != null) {
            String cue = egy.cueText();
            if (!cue.contentEquals(egySubtitle.getText()))
                egySubtitle.setText(cue);
            egySubtitle.setVisibility(cue.isEmpty()
                    ? View.GONE : View.VISIBLE);
        }
        if (bar != null
                && bar.getVisibility() == View.VISIBLE) {
            updateSeekBar(egy.posMs());
            updateInfoLine();
            String playLabel = egy.isPlaying()
                    ? "Pause" : "Play";
            if (playBtn != null && !playLabel
                    .contentEquals(playBtn.getText()))
                playBtn.setText(playLabel);
            String glyph = egy.isPlaying()
                    ? "\u275a\u275a" : "\u25b6";
            if (bigGlyph != null && !glyph
                    .contentEquals(bigGlyph.getText()))
                bigGlyph.setText(glyph);
        }
        if (!live && readyOnce && !seekPending
                && now - lastSavePosAt >= 10_000) {
            lastSavePosAt = now;
            savePos();
        }
    }

    /** MENU: secondary actions only (Ahmed: clean
     *  duplicates). Info / Test / Player / star /
     *  speaker / Back already cover the removed rows;
     *  see StartLogic.menuOpts. */
    private void actionMenu() {
        String[] ids = StartLogic.menuOpts(live, quran);
        String[] opts = new String[ids.length];
        for (int i = 0; i < ids.length; i++) {
            switch (ids[i]) {
                case "favourite": opts[i] = isFavourite()
                        ? "\u2605 Remove favourite"
                        : "\u2606 Add favourite"; break;
                case "fromStart":
                    opts[i] = "\u21ba Play from start"; break;
                case "repeat": opts[i] = StartLogic
                        .repeatLabel(repeatMode); break;
                case "boost": opts[i] = boostDb > 0
                        ? "Boost: +" + boostDb + "dB"
                        : "Boost: Off"; break;
                case "sleep": opts[i] = "Sleep timer"; break;
                case "pip": opts[i] = "Picture in picture"; break;
                case "retry": opts[i] = "Retry"; break;
                case "own": opts[i] = egyActive ? "\u25cf EgyMayor Player" : "EgyMayor Player"; break;
                case "decoder": opts[i] = "Video decoder: "
                        + (egyActive ? (egySw ? "SW" : "HW")
                                : StartLogic.videoDecoderLabel(
                                store.playerSetting("Built-in", "video_decoder",
                                        "Auto")))
                        + " \u25be"; break;
                default: opts[i] = "Volume normalize: "
                        + ((egyActive && egy != null
                                ? egy.normalize()
                                : store.playerSettingBool("Built-in", "normalize", false))
                                ? "On" : "Off"); break;
            }
        }
        Ui.showCyclic(Ui.dialog(this).setTitle("MENU")
                .setItems(opts, (d, w) -> {
                    switch (ids[w]) {
                        case "favourite":
                            toggleFavourite(); break;
                        case "fromStart":
                            store.setResume(keys.get(idx), 0, 0);
                            endedIdx = -1;
                            seekToMs(0); break;
                        case "repeat":
                            repeatMode = StartLogic
                                    .nextRepeatMode(repeatMode);
                            store.setSetting(quran && !live
                                    ? "quran_repeat" : "repeat_mode",
                                    String.valueOf(repeatMode));
                            Ui.toast(this, StartLogic
                                    .repeatLabel(repeatMode),
                                    Toast.LENGTH_SHORT).show();
                            break;
                        case "boost": pickBoost(); break;
                        case "sleep": sleepTimer(); break;
                        case "pip": pip(); break;
                        case "retry": retryNow(); break;
                        case "decoder":
                            pickVideoDecoder(); return;
                        case "own":
                            openOwnPlayer(); return;
                        default: toggleNormalize(); break;
                    }
                    showBar();
                }));
    }

    // ---- Auto test runner -----------------------------
    // Only the five StartLogic options, in order, five
    // tries each. Formats/addresses rotate inside an
    // option (format Auto, ladder on); they are not
    // separate options. First option that plays stops
    // the run, keeps playing, and is shown with the
    // try it worked on. All five failing restores the
    // saved Player test pick on a fresh open.
    /** Auto button menu (Ahmed): switch manually
     *  between the five options, or Run auto. While a
     *  run is going, the first row shows results /
     *  Stop and a manual pick stops the run first. */
    private void autoMenu() {
        if (egyActive && egy != null) {
            pickVideoDecoder();
            return;
        }
        java.util.ArrayList<String[]> options =
                StartLogic.autoTestOptions(android.os.Build.VERSION.SDK_INT, quran);
        String[] labels = StartLogic.autoMenuLabels(
                options, pt(), engine);
        if (autoTestActive)
            labels[0] = "Auto test running "
                    + (autoIndex + 1) + "/"
                    + autoOptions.size()
                    + " \u2014 results / stop";
        Ui.showCyclic(Ui.dialog(this)
                .setTitle("Auto \u2014 switch manually "
                        + "or run auto")
                .setItems(labels, (d, w) -> {
                    if (w == 0) {
                        if (autoTestActive)
                            showAutoResults(true);
                        else startAutoTest();
                    } else if (w >= 1
                            && w <= options.size())
                        applyAutoOptionManual(
                                options.get(w - 1));
                })
                .setNegativeButton("Back",
                        (d, w) -> showBar())
                .setOnCancelListener(d -> showBar()));
    }

    /** Manual switch to one of the five options:
     *  same material the Auto run would use, stored
     *  as the Player test pick (learning off), applied
     *  to the current item at once. Exo options
     *  fresh-open on Exo (test cfg forces it);
     *  Built-in is a runtime engine switch for this
     *  item, exactly like the Player menu. Picking
     *  the option already playing does not restart. */
    private void applyAutoOptionManual(String[] o) {
        manualHoldVideoSw = -1;
        manualHoldAudioFfmpeg = -1;
        stopAutoTest(false);
        String[] before = pt();
        store.setSetting(StartLogic.PT_PRESET, o[2]);
        store.setSetting(StartLogic.PT_ENGINE,
                    StartLogic.playerTestEngineToken(o[0]));
        store.setSetting(StartLogic.PT_PLAYER, o[3]);
        store.setSetting(StartLogic.PT_VIDEO, o[4]);
        store.setSetting(StartLogic.PT_AUDIO, o[5]);
        store.setSetting(StartLogic.PT_FORMAT, o[6]);
        store.setSetting(StartLogic.PT_LADDER, o[7]);
        store.setSetting(StartLogic.PT_LEARNING, "off");
        testCfg = StartLogic.playerTestCfg(o[2],
                StartLogic.playerTestEngineToken(o[0]),
                o[3], o[4], o[5], o[6], o[7], "off");
        updateTestBadge();
        if (!StartLogic.playerTestChanged(before, pt())
                && o[0].equals(engine) && !gaveUp) {
            msg.setText("Auto option: " + o[1]
                    + " (already playing)");
            showBar();
            return;
        }
        switchPosMs = live ? 0 : curPosMs();
        savePos();
        if (live && !quran) switchLiveEdge = true;
        switchSurfacePending = true;
        msg.setText("Auto option: " + o[1]
                + " \u2014 restarting\u2026");
        startFresh(idx);
        showBar();
    }

    private void startAutoTest() {
        if (autoTestActive) { showAutoResults(true); return; }
        manualHoldVideoSw = -1;
        manualHoldAudioFfmpeg = -1;
        autoSavedCfg = pt();
        autoOptions = StartLogic.autoTestOptions(android.os.Build.VERSION.SDK_INT, quran);
        autoResults.clear();
        autoWorked.clear();
        autoIndex = 0;
        autoItemIdx = idx;
        autoTestActive = true;
        savePos();
        autoRunOption();
    }

    private void autoRunOption() {
        if (!autoTestActive) return;
        if (autoIndex >= autoOptions.size()) {
            finishAutoTest();
            return;
        }
        String[] o = autoOptions.get(autoIndex);
        autoEngine = o[0];
        testCfg = StartLogic.playerTestCfg(o[2],
                StartLogic.playerTestEngineToken(o[0]),
                o[3], o[4], o[5], o[6], o[7], "off");
        autoOptionSinceMs = System.currentTimeMillis();
        updateTestBadge();
        msg.setText("Auto test " + (autoIndex + 1) + "/"
                + autoOptions.size() + ": " + o[1]);
        trace("auto test " + (autoIndex + 1) + "/"
                + autoOptions.size() + " " + o[1]);
        startFresh(idx);
        showBar();
    }

    private void autoRecord(boolean worked, String why) {
        if (!autoTestActive || autoOptions == null
                || autoIndex >= autoOptions.size()) return;
        String[] o = autoOptions.get(autoIndex);
        int tries = Math.max(1, Math.min(
                StartLogic.AUTO_TEST_TRIES,
                attemptsThisItem));
        autoResults.add(StartLogic.autoTestResultLine(
                o[1], worked, tries, firstFrameMs,
                traceRebufferCount,
                why == null ? "" : shortWhy(why)));
        trace(autoResults.get(autoResults.size() - 1));
        if (worked) {
            // Stop at the first one that plays: keep it
            // playing (no restart), keep its material as
            // the Player test pick, show option + try.
            autoWorked.add(o);
            autoTestActive = false;
            autoEngine = "";
            store.setSetting(StartLogic.PT_PRESET, o[2]);
            store.setSetting(StartLogic.PT_ENGINE,
                    StartLogic.playerTestEngineToken(o[0]));
            store.setSetting(StartLogic.PT_PLAYER, o[3]);
            store.setSetting(StartLogic.PT_VIDEO, o[4]);
            store.setSetting(StartLogic.PT_AUDIO, o[5]);
            store.setSetting(StartLogic.PT_FORMAT, o[6]);
            store.setSetting(StartLogic.PT_LADDER, o[7]);
            store.setSetting(StartLogic.PT_LEARNING, "off");
            testCfg = StartLogic.playerTestCfg(o[2],
                    StartLogic.playerTestEngineToken(o[0]),
                    o[3], o[4], o[5], o[6], o[7], "off");
            updateTestBadge();
            msg.setText("Auto test: " + o[1]
                    + " worked on try " + tries + "/"
                    + StartLogic.AUTO_TEST_TRIES);
            showAutoResults(false);
            showBar();
            return;
        }
        autoIndex++;
        // Next option on a fresh open; posting avoids
        // re-entering start from inside ladder/tick.
        ui.post(this::autoRunOption);
    }

    /** Tick verdicts: worked fine, or option cap. */
    private boolean autoTestTick(long now) {
        if (!autoTestActive || userPaused || gaveUp
                || reconnectPending) return false;
        if (idx != autoItemIdx) {
            stopAutoTest(false); return true;
        }
        boolean buffering = inRebuffer || mpBuffering;
        if (StartLogic.autoTestWorked(readyOnce,
                renderedFrame || genuineAudioOnly || quran,
                advancingMs, buffering)) {
            autoRecord(true, "");
            return true;
        }
        if (now - autoOptionSinceMs
                > StartLogic.AUTO_TEST_OPTION_CAP_MS) {
            autoRecord(false, "timeout "
                    + StartLogic.formatSeconds(
                            StartLogic
                                    .AUTO_TEST_OPTION_CAP_MS));
            return true;
        }
        return false;
    }

    private void stopAutoTest(boolean showResults) {
        if (!autoTestActive) return;
        autoTestActive = false;
        autoEngine = "";
        testCfg = autoSavedCfg;
        updateTestBadge();
        if (showResults) showAutoResults(false);
    }

    private void finishAutoTest() {
        // Every option failed: back on the saved pick,
        // fresh open, results shown.
        stopAutoTest(false);
        showAutoResults(false);
        startFresh(idx);
        showBar();
    }

    /** Results list: only the options actually tried
     *  (the run stops at the first that plays), each
     *  with tries/picture/rebuffers. The winner is
     *  already playing and applied; tapping a row
     *  never restarts it. */
    private void showAutoResults(boolean running) {
        String[] rows = autoResults.toArray(new String[0]);
        if (rows.length == 0)
            rows = new String[]{"No results yet"};
        Ui.showCyclic(Ui.dialog(this)
                .setTitle("Auto test results \u2014 worked "
                        + autoWorked.size() + "/"
                        + autoResults.size()
                        + (running ? " (running, tap Auto"
                                + " to end)" : ""))
                .setItems(rows, (d, w) -> showBar())
                .setPositiveButton(running
                        ? "Stop auto test" : "OK",
                        (d, w) -> {
                            if (running) {
                                stopAutoTest(false);
                                startFresh(idx);
                            }
                            showBar();
                        })
                .setNegativeButton("Back",
                        (d, w) -> showBar())
                .setOnCancelListener(d -> showBar()));
    }

    /** Player test from the top-bar Test button: same presets /
     *  custom switches as Settings (shared StartLogic
     *  labels), active marked. A pick applies to the
     *  CURRENT item at once (fresh open on the new
     *  material, VOD resume kept) so scenarios can be
     *  compared on the hanging channel without leaving
     *  fullscreen; preview hand-back then carries this
     *  same player. Reset = Current default. */
    private void playerTestMenu() {
        if (egyActive && egy != null) {
            pickVideoDecoder();
            return;
        }
        String[] cfg = pt();
        String[] opts = StartLogic.playerTestMenuLabels(cfg);
        opts[StartLogic.PT_MENU_AUTO_AT] = autoTestActive
                ? "Auto test running " + (autoIndex + 1)
                        + "/" + autoOptions.size()
                        + " \u2014 results / stop"
                : StartLogic.autoRunLabel(StartLogic
                        .autoTestOptions(android.os
                                .Build.VERSION.SDK_INT, quran)
                        .size());
        int customAt = StartLogic.PT_MENU_CUSTOM_AT;
        android.app.AlertDialog d = Ui.showCyclic(
                Ui.dialog(this)
                .setTitle("Player test: "
                        + StartLogic.playerTestLabel(cfg))
                .setItems(opts, (dlg, w) -> {
                    if (w == 0) {
                        stopAutoTest(false);
                        applyPlayerTestPick("current");
                    } else if (w == StartLogic
                            .PT_MENU_AUTO_AT) {
                        if (autoTestActive)
                            showAutoResults(true);
                        else startAutoTest();
                    } else if (w < customAt) {
                        stopAutoTest(false);
                        applyPlayerTestPick(StartLogic
                                .PLAYER_TEST_PRESETS[w
                                        - StartLogic
                                                .PT_MENU_PRESET_AT]);
                    } else if (w == customAt) {
                        playerTestMenu();
                    } else {
                        playerTestCustomMenu(
                                w - customAt - 1);
                    }
                })
                .setNegativeButton("Back",
                        (dlg, w) -> showBar())
                .setOnCancelListener(dlg -> showBar()));
        // Open on the active preset, in context (rows
        // above visible), never pinned to the top.
        android.widget.ListView lv = d.getListView();
        if (lv != null) lv.post(() -> lv.setSelectionFromTop(
                StartLogic.playerTestMenuSel(cfg),
                Ui.dp(this, 96)));
    }

    private void playerTestCustomMenu(int field) {
        // Format (field 3) is filtered by this item's
        // family and its server's allowed formats;
        // Settings offers the union for the next item.
        String[] vals = field == 3
                ? StartLogic.playerTestFormatValues(
                        allowedFormats(), formLive(),
                        quran,
                        urls == null || idx < 0
                                || idx >= urls.size()
                                ? "" : urls.get(idx))
                : StartLogic.PT_CUSTOM_VALUES[field];
        String[] labels = new String[vals.length];
        int checked = -1;
        String cur = pt()[
                StartLogic.PT_CUSTOM_CFG_INDEX[field]];
        for (int i = 0; i < vals.length; i++) {
            labels[i] = StartLogic.playerTestValueLabel(
                    vals[i]);
            if (vals[i].equals(cur)) checked = i;
        }
        Ui.showCyclic(Ui.dialog(this)
                .setTitle(StartLogic.PT_CUSTOM_TITLES[field]
                        + " \u2014 "
                        + StartLogic.playerTestLabel(pt()))
                .setSingleChoiceItems(labels, checked,
                        (d, w) -> {
                            String[] before = pt();
                            store.setSetting(
                                    StartLogic.PT_CUSTOM_KEYS[
                                            field],
                                    vals[w]);
                            restartForPlayerTest(before);
                        })
                .setNegativeButton("Back",
                        (d, w) -> playerTestMenu())
                .setOnCancelListener(
                        d -> playerTestMenu()));
    }

    /** Preset pick resets custom to Auto / ladder On /
     *  learning Off, exactly as Settings. */
    private void applyPlayerTestPick(String preset) {
        String[] before = pt();
        store.setSetting(StartLogic.PT_PRESET, preset);
        store.setSetting(StartLogic.PT_ENGINE, "auto");
        store.setSetting(StartLogic.PT_PLAYER, "auto");
        store.setSetting(StartLogic.PT_VIDEO, "auto");
        store.setSetting(StartLogic.PT_AUDIO, "auto");
        store.setSetting(StartLogic.PT_FORMAT, "auto");
        store.setSetting(StartLogic.PT_LADDER, "on");
        store.setSetting(StartLogic.PT_LEARNING, "off");
        restartForPlayerTest(before);
    }

    /** Apply a test change to the item on screen: badge
     *  first, then a fresh open (engine/form/UA/material/
     *  cushion re-derived, retry budget fresh, trace
     *  clean for the new scenario). Same pick = no
     *  restart. VOD/Quran position saved first so the
     *  fresh open resumes where he was. */
    private void restartForPlayerTest(String[] before) {
        refreshTestCfg();
        if (!StartLogic.playerTestChanged(before, pt())) {
            msg.setText("Player test: "
                    + StartLogic.playerTestLabel(pt()));
            showBar();
            return;
        }
        savePos();
        if (live && !quran) switchLiveEdge = true;
        switchSurfacePending = true;
        msg.setText("Player test: "
                + StartLogic.playerTestLabel(pt())
                + " \u2014 restarting\u2026");
        startFresh(idx);
        showBar();
    }

    /** Manual-restart position + resume guard: after dead
     *  the player reports 0, so fall back to stored resume
     *  instead of restarting the movie at 0:00, and arm
     *  the guard so a failed landing cannot overwrite it. */
    private void armRestartPos() {
        if (live || keys == null || idx < 0 || idx >= keys.size())
            return;
        long stored = getIntent().getBooleanExtra("noResume", false)
                ? 0 : StartLogic.autoResumeMs(false,
                        store.resume(keys.get(idx)),
                        store.duration(keys.get(idx)));
        pendingSeekMs = StartLogic.restartResumeMs(
                pendingSeekMs, curPosMs(), stored);
        resumeGuardMs = pendingSeekMs;
    }

    private void retryNow() {
        if (egyActive && egy != null) {
            egy.retry();
            msg.setText("Reconnecting\u2026");
            showBar();
            return;
        }
        lastLadderAt = 0; lastLadderGen = -1;
        gaveUp = false;
        reconnects = 0;
        attemptsThisItem = 0;
        resetZap(); // manual Retry: fresh zap
        stallCount = 0;
        resetFormAndUa();
        resetRecovery();
        armRestartPos();
        msg.setText("Reconnecting…");
        startEngine();
        showBar();
    }

    private void updateSeekBar(long pos) {
        if (live || seekBar == null || scrubbing) return;
        long d = durMs();
        String cur = fmtTime(pos), dur = fmtTime(d);
        if (!cur.contentEquals(timeCur.getText()))
            timeCur.setText(cur);
        if (!dur.contentEquals(timeDur.getText()))
            timeDur.setText(dur);
        if (d > 0) {
            int p = (int) (pos * 1000 / d);
            if (seekBar.getProgress() != p) seekBar.setProgress(p);
        }
    }

    private static String fmtTime(long ms) {
        return ScrollLogic.formatClockMs(ms);
    }

    /** AFR diagnostic note, deduped: the next report photo
     *  must show which mode AFR picked/skipped and why
     *  (720x576 flicker: interlaced-mode pick is inferred,
     *  not yet device-proven). Counts/sizes only, no names. */
    private void noteAfr(String note) {
        if (note.equals(lastAfrNote)) return;
        lastAfrNote = note;
        BugReport.note(note);
    }

    /** Undo a display mode this window forced: a stale
     *  50Hz / interlaced / 4K-cover pick must not survive a
     *  zap to a stream that does not need it. Back to the
     *  box AUTO mode. */
    private void clearAfrMode() {
        // Display.Mode / preferredDisplayModeId are API 23+.
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        if (afrModeId == 0) return;
        afrModeId = 0;
        afrCoverMode = false;
        try {
            WindowManager.LayoutParams lp =
                    getWindow().getAttributes();
            lp.preferredDisplayModeId = 0;
            getWindow().setAttributes(lp);
        } catch (Exception ignored) { }
    }

    /** Display mode for this video. Two jobs, one window
     *  preference (StartLogic.pickDisplayModeIndex):
     *  AFR rate match at the same resolution (Exo only,
     *  setting-gated: allowRateSwitch), and resolution
     *  cover when the video exceeds the current physical
     *  mode (3840x2160 video, HDMI AUTO negotiated
     *  1920x1080: request the smallest covering supported
     *  mode automatically, both engines, no manual box
     *  setting). Normal 1080p-and-under video never
     *  up-switches: no resync blank, no composer scaling.
     *  Preview never switches (browsing); fullscreen runs
     *  this on adopt / tracks / video size. If Android
     *  exposes no covering mode, stay: Info DISPLAY row
     *  shows max supported, that is the box/TV limit. */
    private void matchDisplayMode(boolean allowRateSwitch) {
        // Display.Mode APIs are API 23+: unguarded they throw
        // NoSuchMethodError (not Exception) on Android 5.0/5.1.
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        // Built-in AFR (v196): fps from the selected
        // track format; rate switch only when the AFR
        // setting is On (default On). Before, fps was
        // hardcoded 0 and rate switch forced off, so
        // 25fps channels juddered on a 60Hz mode while
        // other apps switched to 50Hz. Same-resolution
        // + i/p-twin guards in StartLogic still apply.
        allowRateSwitch = allowRateSwitch && store != null
                && store.playerSettingBool(
                        egyActive ? "EgyMayor Player"
                                : "Built-in", "afr",
                        store.playerSettingBool(
                                "Built-in", "afr", true));
        try {
            float fps = videoFps;
            android.view.Display display =
                    getWindowManager().getDefaultDisplay();
            android.view.Display.Mode cur = display.getMode();
            displayRateHz = cur.getRefreshRate();
            boolean overMode = videoW > cur.getPhysicalWidth()
                    || videoH > cur.getPhysicalHeight();
            // Zap back from 4K cover to a smaller video:
            // release to AUTO once, then re-decide AFR at
            // the AUTO resolution after the resync. Equal
            // size keeps cover (retry of the same 4K item).
            if (afrCoverMode && videoW > 0 && !overMode
                    && (videoW < cur.getPhysicalWidth()
                        || videoH < cur.getPhysicalHeight())) {
                clearAfrMode();
                final boolean rateSwitch = allowRateSwitch;
                ui.postDelayed(
                        () -> matchDisplayMode(rateSwitch), 900);
                return;
            }
            // Unknown fps yet and nothing to cover: keep the
            // current mode. Clearing here flipped HDMI back
            // to default, then the real fps switched again:
            // two resync blanks per zap. Over-mode video
            // still requests cover with fps unknown.
            if (fps <= 0 && !overMode) return;
            // Current mode already covers and paces evenly:
            // never switch (a mode switch mid-play itself
            // judders/blanks).
            if (!overMode && StartLogic.refreshRateMatches(fps,
                    cur.getRefreshRate())
                    && Math.abs(cur.getRefreshRate() - 60f) <= 10f)
                return;
            android.view.Display.Mode[] modes =
                    display.getSupportedModes();
            float[] rates = new float[modes.length];
            int[] ws = new int[modes.length];
            int[] hs = new int[modes.length];
            for (int i = 0; i < modes.length; i++) {
                rates[i] = modes[i].getRefreshRate();
                ws[i] = modes[i].getPhysicalWidth();
                hs[i] = modes[i].getPhysicalHeight();
            }
            int pick = StartLogic.pickDisplayModeIndex(fps,
                    rates, ws, hs, cur.getPhysicalWidth(),
                    cur.getPhysicalHeight(), videoW, videoH,
                    allowRateSwitch);
            String curLabel = cur.getPhysicalWidth() + "x"
                    + cur.getPhysicalHeight() + "@"
                    + Math.round(cur.getRefreshRate());
            if (pick < 0) {
                // No covering / unique same-resolution mode:
                // stay on AUTO, undo any earlier forced mode
                // in this window (zap back from 4K to 1080p).
                clearAfrMode();
                noteAfr("display skip fps=" + fps + " cur="
                        + curLabel + " modes=" + modes.length
                        + " video=" + videoW + "x" + videoH
                        + " builtin=true");
                return;
            }
            android.view.Display.Mode best = modes[pick];
            if (StartLogic.afrSwitchNeeded(best.getModeId(),
                    cur.getModeId())) {
                WindowManager.LayoutParams lp =
                        getWindow().getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                getWindow().setAttributes(lp);
                afrModeId = best.getModeId();
                displayRateHz = best.getRefreshRate();
                afrCoverMode = best.getPhysicalWidth()
                        > cur.getPhysicalWidth()
                        || best.getPhysicalHeight()
                        > cur.getPhysicalHeight();
                noteAfr("display switch fps=" + fps + " "
                        + curLabel + "->"
                        + best.getPhysicalWidth() + "x"
                        + best.getPhysicalHeight() + "@"
                        + Math.round(best.getRefreshRate())
                        + " video=" + videoW + "x" + videoH
                        + " builtin=true");
            }
        } catch (Throwable ignored) { }
    }

    private void sleepTimer() {
        String[] opts = {"Off", "15 minutes", "30 minutes", "60 minutes", "90 minutes"};
        int[] mins = {0, 15, 30, 60, 90};
        int checked = 0;
        for (int i = 0; i < mins.length; i++)
            if (mins[i] == sleepMins) checked = i;
        Ui.showCyclic(Ui.dialog(this).setTitle("Sleep timer")
                .setSingleChoiceItems(opts, checked, (d, w) -> {
                    ui.removeCallbacks(sleepRun);
                    sleepMins = mins[w];
                    if (w > 0) {
                        ui.postDelayed(sleepRun, sleepMins * 60000L);
                        Ui.toast(this, "Sleep in " + sleepMins + " minutes",
                                Toast.LENGTH_SHORT).show();
                    } else Ui.toast(this, "Sleep timer off", Toast.LENGTH_SHORT).show();
                }));
    }

    /** isInPictureInPictureMode is API 24+ (TV PiP). */
    private boolean inPip() {
        return android.os.Build.VERSION.SDK_INT >= 24
                && isInPictureInPictureMode();
    }

    private void pip() {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            Ui.toast(this, "Picture-in-picture needs Android 8+",
                    Toast.LENGTH_SHORT).show();
            return;
        }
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
            Ui.toast(this, "Picture-in-picture not supported on this device",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Stream info (top-bar Info button + MENU \u2192 Info):
     * long lines divided into short lines, 2-3 measured
     * columns with all data, NO scroll -- the whole box
     * fits one screen (Ahmed 2026-12-21, 2026-12-26).
     * No media/category name. Format near the top.
     * Server/account name and host only -- never the full
     * URL, username or password.
     */
    private String appVersionName() {
        try {
            return getPackageManager().getPackageInfo(
                    getPackageName(), 0).versionName;
        } catch (Exception e) { return "?"; }
    }

    /** CONNECTIONS line from actual state: this
     *  fullscreen surface, preview flag, proxy
     *  session/upstream socket, direct player, and
     *  tracked panel downloads. No fake total. */
    private String connectionsLineNow() {
        BuiltinProxy.Session proxy = BuiltinProxy.current();
        boolean proxyOn = proxy != null && !proxy.closed
                && (("own".equals(proxy.key) && egyActive)
                    || (keys != null
                        && idx >= 0 && idx < keys.size()
                        && keys.get(idx)
                                .equals(proxy.key)));
        boolean upstreamOpen = proxyOn
                && (proxy.upstreamConn != null
                        || proxy.upstreamStream != null
                        || proxy.extractor != null);
        boolean direct = !proxyOn && !gaveUp
                && (mp != null || egyActive);
        return StartLogic.connectionsLabel(true,
                Learn.previewActive(), !readyOnce && !gaveUp,
                proxyOn, upstreamOpen, direct,
                Api.panelInFlight(),
                Learn.streamOwnsConnection());
    }

    /** One-photo summary (Info top + Error log). */
    private String summaryLineNow() {
        long startTotal = firstFrameMs >= 0
                ? firstFrameMs
                : quran && readyMs >= 0 ? readyMs : -1;
        return StartLogic.infoSummaryLine(startTotal,
                readyOnce ? playedMs : -1, realAheadMs(),
                traceMinAheadMs, traceRebufferCount,
                rebufferTotalNowMs(), lastHttpCode);
    }

    /** Transform-missing honesty for this item's
     *  proxy session only (stale session of another
     *  item never labels this one). "" = no line. */
    private String transformMissingLineNow() {
        BuiltinProxy.Session proxy = BuiltinProxy.current();
        if (proxy == null || proxy.closed
                || keys == null
                || idx < 0 || idx >= keys.size()
                || !keys.get(idx).equals(proxy.key))
            return "";
        return StartLogic.transformMissingLabel(
                proxy.transformMissingCodec,
                proxy.transformMissingDropped);
    }

    private void diagnostics() {
        // Info key/button again closes it (toggle),
        // never stacks a second copy.
        if (infoOverlay != null) { dismissInfo(); return; }
        String type = quran ? (live ? "Quran radio" : "Quran surah")
                : contentKind == 0 ? "Live channel"
                : contentKind == 1 ? "Movie"
                : contentKind == 2 ? "Series" : live ? "Live" : "Video";
        String serverName = servers != null && idx < servers.size()
                ? servers.get(idx) : "";
        String videoLine = "", audioLine = "", subLine = "";
        int videoTracks = 0, audioTracks = 0, textTracks = 0;
        {
            refreshBuiltInDecoders();
            if (videoW > 0) videoLine = videoW + "x" + videoH;
            audioLine = emptyDash(audioMime);
            if (mp != null && mpPrepared) try {
                for (android.media.MediaPlayer.TrackInfo t
                        : mp.getTrackInfo()) {
                    if (t.getTrackType() == android.media
                            .MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_VIDEO)
                        videoTracks++;
                    else if (t.getTrackType() == android.media
                            .MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_AUDIO)
                        audioTracks++;
                    else if (t.getTrackType() == android.media
                            .MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_TIMEDTEXT
                            || t.getTrackType() == android.media
                            .MediaPlayer.TrackInfo
                            .MEDIA_TRACK_TYPE_SUBTITLE)
                        textTracks++;
                }
            } catch (Exception ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        if (egyActive && egy != null)
            sb.append(egy.infoText()).append("\n");
        // No media name, no category name in Info (Ahmed
        // 2026-12-21): a photo of this box must not show
        // what is playing. Type/server/host only.
        sb.append(type).append(" \u00b7 ")
                .append(serverName != null && serverName.length() > 0
                        ? serverName : quran ? "mp3quran.net" : "\u2014")
                .append(" \u00b7 ").append(emptyDash(host)).append("\n");
        // Important first: player, list type, actual form.
        sb.append("Player: ").append(egyActive
                ? "EgyMayor Player" : engine)
                .append(" \u00b7 Format: ")
                .append(quran ? "\u2014 (as given)" : listTypeLabel()
                        + (StartLogic.serverFormatsLabel(
                                allowedFormats()).isEmpty() ? ""
                                : " \u00b7 server formats "
                                + StartLogic.serverFormatsLabel(
                                        allowedFormats())))
                .append(" \u00b7 Stream: ").append(formLabel())
                .append(StartLogic.detectedLabel(detectedExt,
                        detectedSource).isEmpty() ? ""
                        : " \u00b7 " + StartLogic.detectedLabel(
                                detectedExt, detectedSource))
                .append("\n");
        sb.append(summaryLineNow()).append("\n");
        sb.append(connectionsLineNow()).append("\n");
        {
            BuiltinProxy.Session ps =
                    BuiltinProxy.current();
            sb.append("Upstream: ")
              .append(ps == null ? "none"
                      : "bytes " + ps.upstreamBytes
                        + " http "
                        + ps.lastUpstreamHttpStatus
                        + " producerDone "
                        + ps.producerDone
                        + " producerAlive "
                        + ps.producerAlive()
                        + (ps.upstreamOpenAtMs > 0
                                && ps.upstreamBytes == 0
                                ? " openAge "
                                        + ((System
                                                .currentTimeMillis()
                                                - ps.upstreamOpenAtMs)
                                                / 1000)
                                        + "s"
                                : "")
                        + (ps.error.isEmpty() ? ""
                                : " " + ps.error))
              .append("\nPreview stop: ")
              .append(Learn.previewStopState())
              .append("\nSurface: fullscreen ")
              .append(surfaceReady ? "valid"
                      : "not-ready")
              .append("\n");
        }
        if (ptTest())
            sb.append("Test: ").append(StartLogic
                    .playerTestLabel(pt())).append("\n");
        sb.append("State: ").append(userPaused ? "Paused"
                        : isPlayingNow() ? "Playing"
                        : readyOnce ? "Buffering" : "Loading")
                .append(" \u00b7 ").append(fmtTime(curPosMs()));
        long dur = durMs();
        if (dur > 0) sb.append(" / ").append(fmtTime(dur));
        sb.append(" \u00b7 Speed ")
                .append(String.format(Locale.US, "%.2fx",
                        StartLogic.effectiveSpeed(speed,
                                runtimeSpeedReset)))
                .append(" \u00b7 ").append(AspectLogic.label(fill))
                .append("\n");
        sb.append(zapLabelNow()).append("\n");
        sb.append("Played: ")
                .append(readyOnce
                        ? StartLogic.playedTime(playedMs)
                        : "\u2014")
                .append("\n");
        if (videoLine.length() > 0)
            sb.append("Video: ").append(videoLine).append("\n");
        sb.append("V decoder: ")
                .append(quran ? "\u2014"
                        : StartLogic.topBarVideoLabel(
                                videoDecoder, videoSwFallback,
                                builtinSwProbeHeld))
                .append(" \u00b7 setting ")
                .append(StartLogic.videoDecoderLabel(
                        store.playerSetting("Built-in", "video_decoder", "Auto")))
                .append("\n");
        if (audioLine.length() > 0)
            sb.append("Audio: ").append(audioLine).append("\n");
        sb.append("A decoder: ")
                .append(StartLogic.decoderLabel(audioDecoder))
                .append(" \u00b7 Passthrough ")
                .append(passthroughSetting() ? "On" : "Off")
                .append(" \u00b7 Normalize ")
                .append(!store.playerSettingBool("Built-in", "normalize", false)
                        ? "Off"
                        : safePlayer
                                ? "On (bypassed: plain player)"
                                : Normalize.activeOn(
                                        currentSessionId())
                                ? "On" : "On (not applied)")
                .append("\n");
        if (Learn.ENGINE_BUILTIN.equals(engine)) {
            BuiltinProxy.Session proxy =
                    BuiltinProxy.current();
            // Truth from the session itself: the flag
            // alone said "proxy off (direct)" in a
            // playing photo while a session served.
            boolean proxyOn = proxy != null
                    && !proxy.closed
                    && idx >= 0 && idx < keys.size()
                    && keys.get(idx).equals(proxy.key);
            sb.append(StartLogic.builtinProxyInfoLine(
                    proxyOn,
                    proxy != null && proxy.transformActive,
                    proxy != null ? proxy.audioCodec : "",
                    proxy != null ? proxy.aheadMs() : -1,
                    proxy != null ? proxy.ringBytes() : 0,
                    proxy != null ? proxy.capBytes : 0,
                    cushionMs,
                    proxy != null
                            ? proxy.upstreamReconnects : 0))
                    .append("\n");
            if (proxyOn)
                sb.append("Stream ")
                        .append(proxy.mediaBitrateBps > 0
                                ? StartLogic.formatBitrate(
                                        proxy.mediaBitrateBps)
                                        + " measured"
                                : "bitrate unmeasured (seed "
                                        + StartLogic
                                                .formatBitrate(
                                                        proxy.seedBitrateBps)
                                        + ")")
                        .append(" \u00b7 lagging ")
                        .append(laggingTotal)
                        .append("\n");
            if (proxy != null && proxy.mode
                    != StartLogic.REMUX_NONE)
                sb.append("Remux: ")
                        .append(proxy.mode
                                == StartLogic.REMUX_DASH
                                ? "DASH MPD to TS"
                                : "VOD demux to TS")
                        .append(" \u00b7 start ")
                        .append(fmtTime(proxy.startPosMs))
                        .append("\n");
            sb.append("V mode: ").append(StartLogic
                    .builtinSwProbeLabel(videoSwFallback,
                            builtinSwProbeHeld,
                            renderedFrame)).append("\n");
            if (proxy != null && proxy.transformActive)
                sb.append("Transform: frames in ")
                        .append(proxy.transformFramesIn)
                        .append(" \u00b7 AAC out ")
                        .append(proxy.transformAacFrames)
                        .append(" \u00b7 PCM peak ")
                        .append(proxy.transformPcmPeak)
                        .append("\n");
            String transformMissing =
                    transformMissingLineNow();
            if (!transformMissing.isEmpty())
                sb.append(transformMissing).append("\n");
        }
        if (subLine.length() > 0)
            sb.append("Subtitles: ").append(subLine).append("\n");
        if (videoTracks + audioTracks + textTracks > 0)
            sb.append("Tracks: video ").append(videoTracks)
                    .append(", audio ").append(audioTracks)
                    .append(", subtitles ").append(textTracks)
                    .append("\n");
        long streamBps = streamBitrateBps();
        long netBps = 0;
        // Effective max, not just cushion: Auto VOD banks
        // 2x, Auto Quran at least 30s; manual is exact.
        // Built-in buffer is platform-owned: say so instead
        // of showing Exo numbers as if they applied.
        int[] durations = StartLogic.playerTestDurationsMs(
                pt(), cushionMs, live, quran,
                Learn.manualBufferMs(store) > 0);
        int effMax = durations[1];
        boolean exo = false;
        long aheadMs = realAheadMs();
        if (aheadMs > peakBufferedAheadMs)
            peakBufferedAheadMs = aheadMs;
        BuiltinProxy.Session proxy2 =
                BuiltinProxy.current();
        boolean proxy2On = proxy2 != null
                && !proxy2.closed
                && idx >= 0 && idx < keys.size()
                && keys.get(idx).equals(proxy2.key);
        long heldBytes = proxy2On
                ? proxy2.ringBytes() : 0;
        long capBytes = proxy2On
                ? proxy2.capBytes : 0;
        if (lastSeekMs >= 0 || seekPending)
            sb.append("Seek: last ")
                    .append(lastSeekMs < 0 ? "-"
                            : lastSeekMs + "ms")
                    .append(" target ")
                    .append(fmtTime(seekTargetMs))
                    .append(" pos ")
                    .append(fmtTime(curPosMs()))
                    .append(seekPending
                            ? " seeking" : "")
                    .append("\n");
        sb.append("Buffer ahead ")
                .append(exo
                        ? StartLogic.formatSeconds(aheadMs)
                                + " (peak "
                                + StartLogic.formatSeconds(
                                        peakBufferedAheadMs)
                                + ", "
                                + StartLogic.bufferStateLabel(
                                        aheadMs, effMax,
                                        heldBytes, capBytes)
                                + ")"
                        : (aheadMs >= 0
                                ? StartLogic
                                        .formatSeconds(aheadMs)
                                        + " real (platform "
                                        + builtinBufferPct + "%)"
                                : "platform"
                                        + (builtinBufferPct >= 0
                                                ? " "
                                                + builtinBufferPct
                                                + "%" : ""))
                                + (StartLogic
                                        .builtinAbsurdWindowMs(
                                                durMs(),
                                                curPosMs(),
                                                live && !quran)
                                    ? " · window ahead "
                                        + StartLogic
                                                .formatSeconds(
                                                durMs()
                                                - curPosMs())
                                        + " absurd, no frame"
                                        + " check on Built-in"
                                    : ""))
                .append(exo && capBytes > 0
                        ? " \u00b7 held "
                                + StartLogic.formatMb(heldBytes)
                                + " / "
                                + StartLogic.formatMb(capBytes)
                        : "")
                .append(" \u00b7 cushion ")
                .append(StartLogic.formatSeconds(cushionMs))
                .append(" \u00b7 max ")
                .append(StartLogic.formatSeconds(effMax))
                .append(" (")
                .append(StartLogic.bufferLabel(
                        store.playerSetting("Built-in", "buffer_cushion_ms", ""),
                        cushionMs))
                .append(exo ? "" : ", Built-in auto hold)")
                .append(")")
                .append(exo
                        ? " \u00b7 start at "
                                + StartLogic.formatSeconds(
                                        durations[2])
                                + " \u00b7 resume "
                                + StartLogic.formatSeconds(
                                        durations[3])
                        : "");
        if (live && !quran)
            sb.append(" \u00b7 drift ")
                    .append(StartLogic.formatSeconds(
                            // Paused: wall-vs-position counts
                            // the pause itself, so Info showed
                            // drift growing while paused and
                            // overwrote the frozen value.
                            userPaused ? liveDriftMs
                                    : liveDriftNow(curPosMs())));
        // Behind live only when the player really reports it
        // (dynamic HLS); TS reports 0 = unknown, never fake it.
        sb.append(" \u00b7 stream ")
                .append(StartLogic.formatBitrate(streamBps))
                .append(" \u00b7 network ~")
                .append(StartLogic.formatBitrate(netBps))
                .append(streamBps > 0 && netBps > 0
                        ? " (" + StartLogic.formatHeadroom(
                                netBps, streamBps) + ")"
                        : "")
                .append("\n");
        sb.append("Attempts ").append(attemptsThisItem)
                .append(" \u00b7 rebuffers ").append(traceRebufferCount)
                .append(" (")
                .append(StartLogic.formatSeconds(
                        rebufferTotalNowMs()))
                .append(")")
                .append(" \u00b7 stalls ").append(stallCount)
                .append(Learn.ENGINE_EXO.equals(engine)
                        ? " \u00b7 dropped " + droppedFramesTotal
                        : "")
                .append(" \u00b7 reconnects ").append(reconnects)
                .append(" \u00b7 UA ").append(UAS[uaIdx]);
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        sb.append("\n").append(StartLogic.screenLabel(
                        dm.widthPixels, dm.heightPixels,
                        dm.density))
                .append("\n").append(Ui.displayModeLabel(this))
                .append(videoFps > 0
                        ? " \u00b7 video "
                                + Math.round(videoFps) + "fps"
                        : " \u00b7 fps \u2014")
                .append(" \u00b7 heap ")
                .append(StartLogic.formatMb(
                        Runtime.getRuntime().maxMemory()));
        sb.append("\nApp v").append(appVersionName())
                .append(" \u00b7 ")
                .append(android.os.Build.MODEL)
                .append(" \u00b7 Android ")
                .append(android.os.Build.VERSION.RELEASE)
                .append(" (API ")
                .append(android.os.Build.VERSION.SDK_INT)
                .append(")");
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            getSystemService(ACTIVITY_SERVICE);
            if (am != null && am.isLowRamDevice())
                sb.append(" \u00b7 low RAM");
        } catch (Exception ignored) { }
        if (lastErrorHint != null && lastErrorHint.length() > 0)
            // FULL error, wrapped (Ahmed: cannot see last
            // error full -- shortWhy cut it at 90 chars).
            sb.append("\nLast error: ")
                    .append(StartLogic.infoErrorText(lastErrorHint));
        // No scroll, ALL data, 2-3 columns (Ahmed
        // 2026-12-21 divided lines; 2026-12-26: still
        // clipped, not all info, use 2-3 columns). The
        // old fit ESTIMATED character width and line
        // height, so on his box the real text was taller
        // and wider than the estimate and the box clipped
        // right and bottom, and only the latest 12-18
        // trace events ever showed. Now every candidate
        // is MEASURED with the real paint at the real
        // column width, facts + trace summary + events
        // are split into balanced columns (reading down,
        // then across), and the search prefers ALL trace
        // events (the whole 40-event ring) before a
        // bigger text size. Only when all events cannot
        // fit even small does it show fewer, and the
        // header then says so. Window is full screen
        // (Ahmed 2027-01-01), with width/height reserves for the dialog's own
        // padding and TV overscan, so nothing sits on the
        // screen edge.
        // Measure against the ACTUAL player root (the
        // visible full-screen window), not display
        // metrics: on Ahmed's TV the two differ
        // (overscan/window inset) and metrics-sized
        // columns clipped on the right.
        float widthDp = infoAvailWidthPx(dm) / dm.density;
        int maxCols = StartLogic.infoColumnsForWidth(widthDp);
        int[] colOptions = maxCols == 3 ? new int[]{3, 2}
                : new int[]{maxCols};
        float[] sizes = StartLogic.INFO_SIZES_SP;
        int totalEvents = traceEvents.size();
        int[] eventOptions = {totalEvents, 40, 32, 24, 18,
                12, 8, 6, 3, 1, 0};
        // Preference passes: {minEvents, minSize x10}.
        // Clear readable first (Ahmed 2027-01-01): facts
        // + trace summary always, events fill the rest
        // at >=11sp before any smaller text is tried.
        // Full 40-event trace stays in Error log.
        int[][] passes = {{40, 130}, {24, 125},
                {12, 120}, {6, 115}, {0, 110},
                {0, 100}, {0, 90}};
        String mainRaw = sb.toString();
        infoTraceCache.clear();
        infoDividedCache.clear();
        float chosenSize = 9f;
        int chosenCols = colOptions[0];
        String[] chosenColumns = null;
        for (int[] pass : passes) {
            if (chosenColumns != null) break;
            int minEvents = Math.min(pass[0], totalEvents);
            for (float size : sizes) {
                if (chosenColumns != null) break;
                if (size * 10 < pass[1]) continue;
                for (int cols : colOptions) {
                    if (chosenColumns != null) break;
                    for (int events : eventOptions) {
                        int show = Math.min(events, totalEvents);
                        if (show < minEvents) continue;
                        String[] columns = measureInfoColumns(
                                mainRaw, show, cols, size, dm);
                        if (columns != null) {
                            chosenSize = size;
                            chosenCols = cols;
                            chosenColumns = columns;
                            break;
                        }
                    }
                }
            }
        }
        if (chosenColumns == null) {
            // Nothing measured as fitting (tiny screen,
            // huge font scale, very long last error):
            // smallest text, summary only, still measured
            // columns instead of one clipped block.
            chosenColumns = buildInfoColumns(mainRaw, 0,
                    chosenCols, chosenSize, dm);
        }
        // Full-screen overlay in the player root, edge
        // to edge (Ahmed 2027-01-01: Info not full
        // screen, right column clipped). No dialog
        // window, no inset, no rounded frame; padding
        // is inside, for overscan only.
        dismissInfo();
        infoPrevFocus = getCurrentFocus();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.SURF);
        root.setClickable(true);
        root.setFocusable(false);
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 10),
                Ui.dp(this, 16), Ui.dp(this, 10));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, "Stream info",
                18, Ui.TXT, true);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button okBtn = Ui.primaryButton(this, "OK");
        okBtn.setTextSize(15);
        okBtn.setMinHeight(Ui.dp(this, 44));
        okBtn.setMinimumHeight(Ui.dp(this, 44));
        head.addView(okBtn);
        root.addView(head);
        LinearLayout colsRow = new LinearLayout(this);
        colsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < chosenColumns.length; i++) {
            TextView tv = infoColumn(chosenColumns[i],
                    chosenSize);
            tv.setPadding(i == 0 ? 0 : Ui.dp(this, 8), 0,
                    i == chosenColumns.length - 1
                            ? 0 : Ui.dp(this, 8), 0);
            colsRow.addView(tv,
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams
                                    .MATCH_PARENT, 1f));
        }
        root.addView(colsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        okBtn.setOnClickListener(v -> dismissInfo());
        root.setOnClickListener(v -> okBtn.requestFocus());
        infoOverlay = root;
        rootView.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        okBtn.post(() -> okBtn.requestFocus());
    }

    private void dismissInfo() {
        if (infoOverlay == null) return;
        View v = infoOverlay;
        infoOverlay = null;
        if (rootView != null) rootView.removeView(v);
        View back = infoPrevFocus;
        infoPrevFocus = null;
        if (back != null && back.isShown())
            back.post(() -> back.requestFocus());
    }

    private int infoAvailWidthPx(
            android.util.DisplayMetrics dm) {
        return rootView != null && rootView.getWidth() > 0
                ? rootView.getWidth() : dm.widthPixels;
    }

    private int infoAvailHeightPx(
            android.util.DisplayMetrics dm) {
        return rootView != null && rootView.getHeight() > 0
                ? rootView.getHeight() : dm.heightPixels;
    }

    /** Measured Info columns for one candidate, or null
     *  when the tallest column exceeds the height left
     *  inside the full-screen dialog after title, OK,
     *  padding and an overscan reserve. */
    private String[] measureInfoColumns(String mainRaw,
            int events, int cols, float sizeSp,
            android.util.DisplayMetrics dm) {
        String[] columns = buildInfoColumns(mainRaw, events,
                cols, sizeSp, dm);
        int colWpx = infoColumnWidthPx(cols, dm);
        // Root padding 10+10 + header 44 + slack.
        int availHpx = infoAvailHeightPx(dm)
                - Ui.dp(this, 64)
                - (int) (Ui.dp(this, 24)
                        * getResources().getConfiguration()
                                .fontScale);
        android.text.TextPaint paint =
                new android.text.TextPaint();
        paint.setTextSize(sizeSp * dm.scaledDensity);
        for (String column : columns) {
            int h = new android.text.StaticLayout(column,
                    paint, colWpx,
                    android.text.Layout.Alignment.ALIGN_NORMAL,
                    1.0f, 0f, true).getHeight();
            if (h > availHpx) return null;
        }
        return columns;
    }

    private int infoColumnWidthPx(int cols,
            android.util.DisplayMetrics dm) {
        // Actual root width - root padding 16+16 -
        // column inner padding 16 per gap. Exact, so
        // the last column cannot run off the right.
        int colView = (infoAvailWidthPx(dm)
                - Ui.dp(this, 32)) / cols;
        int inner = cols > 1 ? Ui.dp(this, 16) : 0;
        return Math.max(Ui.dp(this, 80), colView - inner);
    }

    /** Facts + trace divided, then split into balanced
     *  columns by MEASURED line height at this size and
     *  column width, so no column is the tall one that
     *  clips while the others end half empty. */
    private String[] buildInfoColumns(String mainRaw,
            int events, int cols, float sizeSp,
            android.util.DisplayMetrics dm) {
        int colWpx = infoColumnWidthPx(cols, dm);
        float fontScale = dm.density > 0
                ? dm.scaledDensity / dm.density : 1f;
        float colWdp = colWpx / dm.density;
        int maxChars = Math.max(32, Math.min(72, (int) (colWdp
                / (sizeSp * fontScale * 0.50f))));
        long divKey = ((long) events << 32) | maxChars;
        String text = infoDividedCache.get(divKey);
        if (text == null) {
            String trace = infoTraceCache.get(events);
            if (trace == null) {
                trace = infoTraceText(events);
                infoTraceCache.put(events, trace);
            }
            text = StartLogic.divideInfoLines(mainRaw, maxChars)
                    + "\n" + StartLogic.divideInfoLines(
                            trace, maxChars);
            infoDividedCache.put(divKey, text);
        }
        String[] lines = text.split("\n", -1);
        android.text.TextPaint paint =
                new android.text.TextPaint();
        paint.setTextSize(sizeSp * dm.scaledDensity);
        int[] heights = new int[lines.length];
        for (int i = 0; i < lines.length; i++)
            heights[i] = new android.text.StaticLayout(
                    lines[i].length() == 0 ? " " : lines[i],
                    paint, colWpx,
                    android.text.Layout.Alignment.ALIGN_NORMAL,
                    1.0f, 0f, true).getHeight();
        int[] starts = StartLogic.infoColumnBreaks(heights,
                cols);
        String[] columns = new String[starts.length];
        for (int c = 0; c < starts.length; c++) {
            int from = starts[c];
            int to = c + 1 < starts.length
                    ? starts[c + 1] : lines.length;
            StringBuilder col = new StringBuilder();
            for (int i = from; i < to; i++) {
                if (col.length() > 0) col.append("\n");
                col.append(lines[i]);
            }
            columns[c] = col.toString();
        }
        return columns;
    }

    private TextView infoColumn(String text, float sizeSp) {
        TextView tv = Ui.text(this, text, sizeSp, Ui.TXT, false);
        tv.setSingleLine(false);
        tv.setEllipsize(null);
        tv.setIncludeFontPadding(true);
        tv.setLineSpacing(0, 1.0f);
        tv.setGravity(Gravity.TOP | Gravity.START);
        return tv;
    }

    private static String emptyDash(String s) {
        return s == null || s.length() == 0 ? "—" : s;
    }

    /** External chooser (free external player app). */
    private void external() {
        savePos();
        armRestartPos();
        int extFmt = Learn.initialFmt(store, keys.get(idx),
                acctIdOf(), urls.get(idx),
                StartLogic.AUTO_FORMAT, formLive(),
                allowedFormats());
        if (!live && !quran && !formLive()) extFmt = 0;
        String testExt = StartLogic.playerTestFormatExt(pt());
        if (!testExt.isEmpty() && !quran) {
            int k = StartLogic.fmtForExt(
                    StartLogic.AUTO_FORMAT, testExt,
                    formLive(), allowedFormats());
            if (k >= 0) extFmt = k;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        String extUrl = variant(urls.get(idx), extFmt);
        i.setDataAndType(Uri.parse(extUrl),
                StartLogic.externalMimeForUrl(extUrl, quran,
                        detectedExt));
        i.putExtra("title", names.get(idx));
        if (!live && pendingSeekMs > 0)
            i.putExtra("position", (int) pendingSeekMs);
        try {
            startActivity(Intent.createChooser(
                    i, "Play with"));
            externalReturn = true;
            releaseBuiltIn();
        } catch (Exception e) {
            Ui.toast(this,
                    "No external player found.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private long lastShowBarFullAt;

    private static void setTextIfChanged(TextView v, String t) {
        if (v != null && !t.contentEquals(v.getText()))
            v.setText(t);
    }

    private void showBar() {
        long now = System.currentTimeMillis();
        // Light path: mouse-move/keys call showBar() per event
        // while controls are already up. Full refresh (volume
        // IPC, seek row/bar, info/clock strings) at most
        // ~3x/s; labels + auto-hide timer still update every
        // call, and the 1s tick keeps seek/clock current.
        if (controlsWanted && bar != null
                && bar.getVisibility() == View.VISIBLE
                && now - lastShowBarFullAt < 300) {
            setTextIfChanged(bigGlyph,
                    isPlayingNow() ? "❚❚" : "▶");
            setTextIfChanged(playBtn,
                    isPlayingNow() ? "Pause" : "Play");
            setTextIfChanged(speedBtn, speedLabel());
            ui.removeCallbacks(hideBar);
            ui.removeCallbacks(hideVolOnly);
            ui.postDelayed(hideBar, 5000);
            return;
        }
        lastShowBarFullAt = now;
        controlsWanted = true;
        refreshVolumeBrightness();
        updateSeekRow();
        updateSeekBar(curPosMs());
        updateInfoLine();
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bar != null) bar.setVisibility(View.VISIBLE);
        if (volWrap != null) volWrap.setVisibility(View.VISIBLE);
        if (volFade != null) volFade.setVisibility(View.VISIBLE);
        if (brightWrap != null) brightWrap.setVisibility(View.VISIBLE);
        if (brightFade != null) brightFade.setVisibility(View.VISIBLE);
        // No +/-10s in Live (Ahmed).
        if (edgeL != null) edgeL.setVisibility(live ? View.GONE : View.VISIBLE);
        if (edgeR != null) edgeR.setVisibility(live ? View.GONE : View.VISIBLE);
        if (chevCol != null) chevCol.setVisibility(View.VISIBLE);
        if (bigGlyph != null) {
            setTextIfChanged(bigGlyph,
                    isPlayingNow() ? "❚❚" : "▶");
            bigGlyph.setVisibility(View.VISIBLE);
        }
        setTextIfChanged(playBtn,
                isPlayingNow() ? "Pause" : "Play");
        setTextIfChanged(speedBtn, speedLabel());
        ui.removeCallbacks(hideBar);
        ui.removeCallbacks(hideVolOnly);
        ui.postDelayed(hideBar, 5000); // auto-hide 5s
    }

    private void hideControls() {
        controlsWanted = false;
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bar != null) bar.setVisibility(View.GONE);
        if (volWrap != null) volWrap.setVisibility(View.GONE);
        if (volFade != null) volFade.setVisibility(View.GONE);
        if (brightWrap != null) brightWrap.setVisibility(View.GONE);
        if (brightFade != null) brightFade.setVisibility(View.GONE);
        if (edgeL != null) edgeL.setVisibility(View.GONE);
        if (edgeR != null) edgeR.setVisibility(View.GONE);
        if (chevCol != null) chevCol.setVisibility(View.GONE);
        if (bigGlyph != null)
            bigGlyph.setVisibility(userPaused ? View.VISIBLE : View.GONE);
    }

    /** Volume key: show only the volume slider for 3s. */
    private void showVolumeOnly() {
        refreshVolumeBrightness();
        if (bar != null && bar.getVisibility() == View.VISIBLE) {
            showBar();
            return;
        }
        if (volWrap != null) volWrap.setVisibility(View.VISIBLE);
        if (volFade != null) volFade.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideVolOnly);
        ui.postDelayed(hideVolOnly, 3000);
    }

    /** Back leaves to the lists (Ahmed); with Info
     *  open, Back closes Info only. */
    private long infoClosedAtMs;
    private void handleBack() {
        if (infoOverlay != null) {
            dismissInfo();
            infoClosedAtMs = System.currentTimeMillis();
            return;
        }
        // Held Back repeats: closing Info must not let
        // the next repeat finish the player.
        if (System.currentTimeMillis() - infoClosedAtMs
                < 600) return;
        savePos();
        finish();
    }

    @Override public void onBackPressed() { handleBack(); }

    @Override public void onConfigurationChanged(
            android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        // Info measured for the old size: rebuild it
        // for the new width/height, still open.
        if (infoOverlay != null)
            rootView.post(() -> {
                if (infoOverlay != null) {
                    dismissInfo();
                    diagnostics();
                }
            });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_ESCAPE
                && e.getAction() == KeyEvent.ACTION_DOWN) {
            // Held Escape auto-repeats: one press = one
            // Back (Main already guarded; player was not,
            // repeats could arm Main double-press exit).
            if (e.getRepeatCount() == 0) handleBack();
            return true;
        }
        if (infoOverlay != null
                && e.getAction() == KeyEvent.ACTION_DOWN) {
            // Info open: OK presses the focused OK
            // button, Back/Info close it, everything
            // else (zap, seek, digits, media) is
            // swallowed so reading Info never changes
            // the channel behind it.
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    break;
                case KeyEvent.KEYCODE_INFO:
                case KeyEvent.KEYCODE_GUIDE:
                    if (e.getRepeatCount() == 0)
                        diagnostics();
                    return true;
                case KeyEvent.KEYCODE_VOLUME_UP:
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                case KeyEvent.KEYCODE_VOLUME_MUTE:
                    break;
                default:
                    return true;
            }
            return super.dispatchKeyEvent(e);
        }
        // D-pad/media BEFORE focused view: View.onKeyDown focusSearch
        // otherwise steals Up/Down (zap/seek) and Left/Right cycle.
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            boolean slider = getCurrentFocus() instanceof EdgeSlider;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (slider) break; // slider adjusts itself
                    return onKeyDown(code, e);
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    return onKeyDown(code, e);
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    // Numeric zap pending: OK/Enter commits
                    // it now, never waits out the digit timer
                    // or presses the focused control instead.
                    if (digitBuf.length() > 0) {
                        ui.removeCallbacks(digitCommit);
                        commitDigits();
                        return true;
                    }
                    if (!controlsBuilt) {
                        // Gap: show wanted + queue Play focus
                        // for buildControls to replay.
                        pendingFocusPlay = true;
                        showBar();
                        return true;
                    }
                    if (bar == null
                            || bar.getVisibility() != View.VISIBLE
                            || getCurrentFocus() == null) {
                        showBar();
                        if (playBtn != null) playBtn.requestFocus();
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    toggle(); showBar(); return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    if (!isPlayingNow()) toggle();
                    showBar(); return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if (isPlayingNow()) toggle();
                    showBar(); return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    zap(1); return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    zap(-1); return true;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (!live) skipSeek(30000);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (!live) skipSeek(-30000);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    if (e.getRepeatCount() == 0)
                        handleBack();
                    return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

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
                pickTrack(1, "Audio track"); return true;
            case KeyEvent.KEYCODE_PROG_GREEN:
                pickTrack(3, "Subtitles"); return true;
            case KeyEvent.KEYCODE_PROG_YELLOW:
                toggleAspect(); return true;
            case KeyEvent.KEYCODE_PROG_BLUE:
                if (e.getRepeatCount() == 0) {
                    savePos(); finish();
                }
                return true; // back to the list
            case KeyEvent.KEYCODE_MENU:
                actionMenu(); return true;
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
                } else if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_RAISE, 0);
                }
                showVolumeOnly(); // only volume slider, 3s
                return true;
            }
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                if (boostDb > 0) setBoost(boostDb - 1);
                else {
                    AudioManager am = (AudioManager)
                            getSystemService(AUDIO_SERVICE);
                    if (am != null) am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_LOWER, 0);
                }
                showVolumeOnly();
                return true;
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                muteToggle(); showVolumeOnly(); return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
                zap(1); return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                zap(-1); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                boolean up = code == KeyEvent.KEYCODE_DPAD_UP;
                if (live) { zap(up ? -1 : 1); return true; }
                // VOD/Quran seek, long press bigger.
                int rep = e.getRepeatCount();
                int step = rep == 0 ? 10000 : rep < 5 ? 30000 : 60000;
                skipSeek(up ? -step : step);
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                // Left/Right selects player controls (Ahmed), OK
                // presses. One cyclic order over every control:
                // top bar, side pills, bottom transport. Plain
                // focusSearch could not reach the top bar from the
                // bottom row (its next-focus ids cycle in-row).
                moveControlFocus(code == KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
        }
        return super.onKeyDown(code, e);
    }

    private void collectFocusables(View v,
            java.util.ArrayList<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        // Containers (scroll view) are not OK-pressable stops.
        if (!(v instanceof ViewGroup)
                && v.isFocusable() && v.isEnabled()) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                collectFocusables(g.getChildAt(i), out);
        }
    }

    private void moveControlFocus(boolean right) {
        showBar(); // visible + resets the 5s auto-hide while moving
        java.util.ArrayList<View> f = new java.util.ArrayList<>();
        collectFocusables(topBar, f);
        collectFocusables(audioLine, f);
        collectFocusables(brightWrap, f);
        collectFocusables(volWrap, f);
        if (bigGlyph != null && bigGlyph.getVisibility() == View.VISIBLE
                && bigGlyph.isFocusable()) f.add(bigGlyph);
        collectFocusables(edgeL, f);
        collectFocusables(chevCol, f);
        collectFocusables(bar, f);
        // Seek bar / sliders are not OK-pressable controls.
        for (java.util.Iterator<View> it = f.iterator(); it.hasNext();) {
            View v = it.next();
            if (v == seekBar || !v.isShown() || !v.isEnabled())
                it.remove();
        }
        if (f.isEmpty()) return;
        int i = f.indexOf(getCurrentFocus());
        if (i < 0) { // no/stale focus: start on Play/Pause
            View start = f.contains(playBtn) ? playBtn : f.get(0);
            start.requestFocus();
            return;
        }
        f.get(StartLogic.cycleIndex(i, right ? 1 : -1, f.size()))
                .requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        BugReport.setContext(quran ? "Quran"
                : live ? "Live" : "VOD", "fullscreen", engine);
        // Return from another app: re-claim audio focus
        // (it held it while we were away; adopted players
        // never pass startEngine). Deliberate pause and
        // dead state claim nothing.
        if (!userPaused && !gaveUp)
            Ui.requestAudioFocus(this);
        // Fullscreen playing: background catalogue refresh +
        // posters yield bandwidth/CPU to the stream (8-server
        // parallel refresh during playback = buffering).
        Learn.setPlaybackActive(true);
        Posters.setPlaybackPaused(true);
        if (!userPaused) shiftDropClocksForPause();
        readyAt = startAt = lastAdvanceAt = System.currentTimeMillis();
        lastPos = -1;
        if (externalReturn) {
            // Internal was stopped to free the connection for
            // the external player: reconnect fresh on return.
            externalReturn = false;
            gaveUp = false;
            reconnects = 0;
            attemptsThisItem = 0;
            resetZap(); // external return: fresh zap
            resetRecovery();
            resetFormAndUa();
            startEngine();
            return;
        }
        // onPause paused us (settings, Home):
        // resume unless the user paused deliberately. Live
        // after >2s away jumps to the current scene instead of
        // playing the stale buffered one; VOD resumes in place.
        // Paused/backgrounded during retry backoff: player
        // was cleared, play() cannot resume it. Restart.
        if (!userPaused && !gaveUp && reconnectPending) {
            // Background during backoff: resume waits the
            // full remainder, count/status preserved.
            pausedAtMs = 0;
            rescheduleRetryRemaining();
            return;
        }
        if (!userPaused && !gaveUp && playerCleared) {
            pausedAtMs = 0;
            startEngine();
            return;
        }
        if (egyActive && egy != null && !userPaused) {
            if (egy.isPaused()) egy.togglePause();
            return;
        }
        if (!userPaused && !gaveUp && !isPlayingNow()) {
            long pausedMs = pausedAtMs > 0
                    ? System.currentTimeMillis() - pausedAtMs : 0;
            pausedAtMs = 0;
            if (!jumpLiveEdge(pausedMs, false)) {
                stampLiveAnchor(curPosMs(), 0);
                try {
                    if (Learn.ENGINE_BUILTIN.equals(engine)) {
                        if (mp != null && mpPrepared) {
                            mp.start(); builtinHealthy = true;
                        }
                    }
                } catch (Exception ignored) { }
            }
            refirePendingDropLadder();
        }
    }

    @Override protected void onPause() {
        super.onPause();
        if (!inPip()) {
            // Background / Back to muted preview: release
            // focus so the next app is not ducked by a
            // player that is no longer audible. PiP keeps
            // playing, keeps focus. Main re-requests if
            // its preview is unmuted.
            Ui.abandonAudioFocus(this);
            resumed = false;
            // Pause the counted retry while backgrounded:
            // deadline/count stay, onResume reposts the
            // remainder. Finishing (Back) carries the
            // remainder to preview instead.
            if (retryRunnable != null)
                ui.removeCallbacks(retryRunnable);
            if (!isFinishing() && reconnectPending)
                pausedRetryRemainingMs =
                        StartLogic.remainingRetryMs(
                                reconnectDeadlineMs,
                                System.currentTimeMillis());
            Learn.setPlaybackActive(false);
            // Back: catalogue/probes stay parked through the
            // return grace; posters stay playback-paused
            // until Main decides (preview alive or not).
            // Waking both here, before Main onResume, made
            // the list return heavy (Ahmed v232).
            if (isFinishing()) Learn.markReturnGrace();
        }
        savePos();
        if (egyActive && egy != null) {
            if (isFinishing() && live && !quran
                    && keys != null && idx >= 0
                    && idx < keys.size()) {
                // Back: same session to preview, no
                // reconnect (Ahmed same player rule).
                // v240 detach first: fullscreen surface
                // destroyed after egy=null, codec stayed
                // bound to it, preview black twin.
                savePos();
                egy.setSurface(null);
                Learn.handOverEgy(egy, keys.get(idx),
                        currentUrl(),
                        egy.rendered() > 0);
                Learn.setReturnKey(keys.get(idx));
                handedBack = true;
                egy = null;
                egyActive = false;
            } else if (isFinishing()) {
                suppressHandBack = true;
                stopEgyMayor();
            } else if (!inPip() && !egy.isPaused()) {
                egy.togglePause();
            }
        }
        if (isFinishing() && suppressHandBack)
            Learn.setSuppressPreviewReturn();
        else if (isFinishing() && live && !quran
                && keys != null && idx >= 0 && idx < keys.size())
            Learn.setReturnKey(keys.get(idx));
        // Single player (Ahmed): Back hands the running live
        // player back to the preview instead of releasing it
        // while Main already restarted a second preview player
        // (two connections on a 1-connection account = timeout).
        // onPause runs before Main onResume, so the hand-back is
        // waiting when Main resumes; onDestroy then has nothing
        // to release. PiP / Home (not finishing) never hands back.
if (isFinishing() && !suppressHandBack
                && live && !quran && mp != null
                && Learn.ENGINE_BUILTIN.equals(engine)) {
            // Every state hands back (Ahmed 2026-12-29):
            // healthy/paused-prepared continues same
            // connection (preview start() unpauses, like
            // Exo play()); dead/error/retry-pending
            // restarts at once in preview on this instance
            // instead of releasing beside a second preview
            // connection. readyOnce NOT required: Back while
            // preparing hands the same connection over.
            try { mp.setOnPreparedListener(null); } catch (Exception ignored) { }
            try { mp.setOnErrorListener(null); } catch (Exception ignored) { }
            try { mp.setOnVideoSizeChangedListener(null); } catch (Exception ignored) { }
            try { mp.setOnSeekCompleteListener(null); } catch (Exception ignored) { }
            try { mp.setOnInfoListener(null); } catch (Exception ignored) { }
            try { mp.setOnCompletionListener(null); } catch (Exception ignored) { }
            try { mp.setSurface(null); } catch (Exception ignored) { }
            boolean mpLive = !gaveUp && !reconnectPending
                    && (builtinHealthy
                        || (mpPrepared && userPaused));
            Learn.handOverMp(mp, keys.get(idx), currentUrl(),
                    mpPrepared, mpLive, renderedFrame);
            Learn.setCarryRestart(!mpLive);
            Learn.setCarryRetryState(reconnects, gaveUp,
                workedThisOpen);
            Learn.setCarryRetryRemainingMs(reconnectPending
                    ? StartLogic.remainingRetryMs(
                            reconnectDeadlineMs,
                            System.currentTimeMillis()) : 0);
            Learn.setCarryFatal(fatalExhausted);
            Learn.setCarryReadyOnce(readyOnce);
            Learn.setCarryUa(uaIdx, uaRotations);
            int mask = 0;
            for (int k = 0; k < fmtTried.length; k++)
                if (fmtTried[k]) mask |= 1 << k;
            Learn.setCarryFmtState(mask,
                    builtinComboStartFmt, builtinComboAltFmt);
            Learn.setCarryFrozenFormDone(frozenFormDone);
            Learn.setCarryBuiltinFrozenStep(
                    builtinFrozenStepDone);
            Learn.setCarryPinnedFmt(pinnedFmt);
            // Preview follows this fullscreen player:
            // actual material, not defaults re-seeded
            // on Back (that reconnected to re-decide).
            Learn.setCarrySafe(safePlayer, safePlayerDone,
                    false, mpegFlipDone);
            Learn.setCarryMaterial(videoSwFallback,
                    swAudio, manualHoldAudioFfmpeg == 0,
                    builtinTransformFlipDone,
                    builtinTransformSilentFlipDone,
                    manualHoldVideoSw,
                    manualHoldAudioFfmpeg, cushionMs,
                    false, tunnelingOff, passthroughOff,
                    forceStereo, videoDecoder,
                    audioDecoder, audioMime);
            Learn.setCarryIncident(attemptsThisItem,
                    formBadCarried, manifestMalformed,
                    containerBad, unsupportedFlipDone,
                    lagFlipDone, safeSameAudioDone,
                    everRenderedThisOpen, detectedExt,
                    detectedSource, builtinSwProbeHeld);
            Learn.setCarryZap(zapWaitingMs, zapConnectMs,
                    readyMs, firstFrameMs,
                    zapTotalUnknown ? 0 : zapOpenAtNano);
            Learn.setCarryDrift(liveDriftNow(curPosMs()));
            Learn.setCarryDropState(dropEvidenceTotal,
                    droppedFramesTotal,
                    lastDropBurstAtMs > 0
                            ? StartLogic.clockAgeMs(
                                    System.currentTimeMillis(),
                                    lastDropBurstAtMs) : -1,
                    dropLadderDone, false, swDropSuspect,
                    StartLogic.clockAgeMs(
                            System.currentTimeMillis(),
                            dropAttemptStartedAtMs),
                    dropWindow.snapshot(
                            System.currentTimeMillis()),
                    bundledAudioFlip, audioFlipBackDone);
            handedBack = true;
            mp = null;
        }
        if (isFinishing() && !handedBack) {
            BuiltinProxy.closeCurrent();
            BuiltinSwProbe.release();
            // Release now, before Main onResume: a fixed
            // delay alone let preview open beside a player
            // onDestroy had not released yet.
            if (mp != null) { Ui.parkBuiltIn(mp); mp = null; }
        }
        if (!inPip() && !isFinishing())
            captureDropClocksForPause();
        if (!inPip()) {
            // Stamp backgrounding so onResume knows the scene
            // went stale (keep the earlier user-pause stamp).
            if (!isFinishing() && pausedAtMs == 0
                    && (isPlayingNow() || readyOnce))
                pausedAtMs = System.currentTimeMillis();
            try {
                if (mp != null && mpPrepared && mp.isPlaying()) {
                    mp.pause(); builtinHealthy = false;
                }
            } catch (Exception ignored) { }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip) {
        super.onPictureInPictureModeChanged(inPip);
        if (inPip) hideControls(); else showBar();
    }

    private android.net.ConnectivityManager.NetworkCallback netCb;
    private void registerNetworkCallback() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return;
            netCb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onLost(
                        android.net.Network n) {
                    ui.post(() -> {
                        // Throttled like dropped frames:
                        // a flapping network traced every
                        // loss and evicted the rebuffer
                        // events from the 40 ring.
                        long nowMs = System.currentTimeMillis();
                        if (readyOnce && !userPaused
                                && nowMs - traceLastNetNoteAtMs
                                        > 30000) {
                            traceLastNetNoteAtMs = nowMs;
                            trace("network lost");
                        }
                    });
                }
                @Override public void onAvailable(
                        android.net.Network n) {
                    ui.post(() -> {
                        // Network returned: reconnect at once
                        // instead of waiting out the backoff, but
                        // never multiply the budget. Mid-budget:
                        // only a counted retry already waiting may
                        // start now (flapping must not restart a
                        // running attempt or reset the count).
                        // After dead: network return is a new
                        // incident, fresh budget + full player.
                        if (gaveUp || reconnectPending
                                || inRebuffer)
                            trace("network back");
                        if (resumed && !isFinishing()
                                && !userPaused
                                && (gaveUp || reconnectPending)) {
                            if (gaveUp) {
                                reconnects = 0;
                                attemptsThisItem = 0;
                                resetZap(); // network, new incident
                                resetRecovery();
                                resetFormAndUa();
                            }
                            gaveUp = false;
                            armRestartPos();
                            msg.setText(retryStatusText());
                            startEngine();
                        }
                    });
                }
            };
            // registerDefaultNetworkCallback is API 24+;
            // API 21-23 use registerNetworkCallback.
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                cm.registerDefaultNetworkCallback(netCb);
            } else {
                cm.registerNetworkCallback(
                        new android.net.NetworkRequest.Builder()
                                .addCapability(android.net
                                        .NetworkCapabilities
                                        .NET_CAPABILITY_INTERNET)
                                .build(), netCb);
            }
        } catch (Throwable ignored) { }
    }

    /** Memory pressure in fullscreen: shed poster/info
     *  caches before LMK kills the process (sudden exit
     *  to launcher, no crash report). Stream untouched. */
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (CacheLogic.trimAction(level)
                == CacheLogic.TRIM_NONE) return;
        Posters.trimMemory(true);
        infoTraceCache.clear();
        infoDividedCache.clear();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        Posters.trimMemory(true);
        infoTraceCache.clear();
        infoDividedCache.clear();
    }

    @Override protected void onDestroy() {
        // Mute zeroed SYSTEM volume: restore it on exit or
        // preview/whole device stays silent after Back.
        if (preMuteVol > 0) {
            try {
                AudioManager am = (AudioManager)
                        getSystemService(AUDIO_SERVICE);
                if (am != null && am.getStreamVolume(
                        AudioManager.STREAM_MUSIC) == 0)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC,
                            preMuteVol, 0);
            } catch (Exception ignored) { }
            preMuteVol = -1;
            try { store.setSetting("pre_mute_vol", "0"); }
            catch (Exception ignored) { }
        }
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null && netCb != null)
                cm.unregisterNetworkCallback(netCb);
        } catch (Throwable ignored) { }
        ui.removeCallbacksAndMessages(null);
        if (egy != null) { egy.stop(); egy = null; }
        egyActive = false;
        releaseLoudness();
        // A carry never adopted (start failure / wrong key)
        // must not leak its decoder in the static holder.
        // A hand-back is NOT ours to release: preview owns it.
        try {
            if (!handedBack) Learn.releaseCarry();
        } catch (Throwable ignored) { }
        if (mp != null) { Ui.parkBuiltIn(mp); mp = null; }
        super.onDestroy();
    }
}
