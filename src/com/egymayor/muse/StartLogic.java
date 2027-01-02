package com.egymayor.muse;

/**
 * Pure fast-start + cyclic-menu logic (no Android), unit-tested.
 *
 * Fast start + fully automatic buffer (Ahmed: every channel under
 * 1.0s, app manages the buffer, no manual setting): playback begins
 * on a near-zero startup threshold (first frame as soon as a keyframe
 * + audio can render), while a learned cushion grows/shrinks behind
 * the picture per channel/account/network. The cushion NEVER delays
 * the first frame and resume after a rebuffer is also fast; stability
 * comes from how much is kept buffered ahead, not from waiting.
 */
final class StartLogic {
    private StartLogic() { }

    /** Account label from panel status + expiry date. Panel
     *  status wins: an Expired account may carry a future or
     *  missing exp_date, and status was never stored, so rows
     *  showed only a date and never said Expired (Ahmed
     *  2026-12-20). "" = active / comfortably far expiry. */
    static String accountStatusLabel(String status, String expiryYmd) {
        return accountStatusLabel(status, expiryYmd,
                System.currentTimeMillis());
    }

    static String accountStatusLabel(String status, String expiryYmd,
            long nowMs) {
        String st = status == null ? "" : status.trim();
        if (!st.isEmpty() && !st.equalsIgnoreCase("Active")) {
            if (st.toLowerCase(java.util.Locale.US).contains("expir"))
                return "\u26a0 Expired";
            return "\u26a0 " + Character.toUpperCase(st.charAt(0))
                    + st.substring(1);
        }
        if (expiryYmd == null || expiryYmd.trim().isEmpty()) return "";
        try {
            java.text.SimpleDateFormat fmt =
                    new java.text.SimpleDateFormat("yyyy-MM-dd",
                            java.util.Locale.US);
            fmt.setLenient(false);
            long exp = fmt.parse(expiryYmd.trim()).getTime();
            java.util.Calendar today = java.util.Calendar.getInstance();
            today.setTimeInMillis(nowMs);
            today.set(java.util.Calendar.HOUR_OF_DAY, 0);
            today.set(java.util.Calendar.MINUTE, 0);
            today.set(java.util.Calendar.SECOND, 0);
            today.set(java.util.Calendar.MILLISECOND, 0);
            long days = Math.round(
                    (exp - today.getTimeInMillis()) / 86400000.0);
            if (days < 0) return "\u26a0 Expired";
            if (days == 0) return "\u26a0 Expires today";
            if (days == 1) return "\u26a0 Expires tomorrow";
            if (days <= 14) return "\u26a0 Expires in " + days + " days";
            return "";
        } catch (Exception e) { return ""; }
    }

    static boolean accountExpired(String status, String expiryYmd) {
        return accountStatusLabel(status, expiryYmd)
                .contains("Expired");
    }

    /** Same server endpoint, ignoring scheme spelling, a
     *  trailing slash/path and an explicit default port. Port
     *  still matters: a group may carry the same host on 80
     *  and on another port as different URLs. */
    static boolean sameServerUrl(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.trim(), y = b.trim();
        if (x.isEmpty() || y.isEmpty()) return false;
        try {
            java.net.URI ux = new java.net.URI(
                    x.contains("://") ? x : "http://" + x);
            java.net.URI uy = new java.net.URI(
                    y.contains("://") ? y : "http://" + y);
            if (ux.getHost() == null || uy.getHost() == null)
                return x.equalsIgnoreCase(y);
            return ux.getHost().equalsIgnoreCase(uy.getHost())
                    && effectivePort(ux) == effectivePort(uy);
        } catch (Exception e) {
            return x.equalsIgnoreCase(y);
        }
    }

    private static int effectivePort(java.net.URI u) {
        if (u.getPort() > 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    /** Change-connected-URL row marker. Connected is the URL
     *  the saved account uses now; Selected is only a pending
     *  pick in this dialog, not connected until Save. */
    static String urlRowPrefix(boolean connected, boolean selected) {
        if (connected) return "\u25cf ";
        if (selected) return "\u2713 ";
        return "";
    }

    static String urlRowSuffix(boolean connected, boolean selected) {
        if (connected) return "  \u00b7  Connected";
        if (selected) return "  \u00b7  Selected";
        return "";
    }

    // ---- cyclic menus / values -------------------------------------
    /** Playback speeds. Speed stops at 2.00x, never wraps (Ahmed). */
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};

    /** Ahmed 2026-12-16: every player starts at 1.00x. A speed
     *  the user picks applies to that player session only; it is
     *  never stored/restored automatically on the next open. */
    static float initialSpeed() { return 1f; }

    /** Speed menu row: value only, no redundant "Speed:" label. */
    static String speedMenuLabel(float speed) {
        return String.format(java.util.Locale.US, "%.2fx", speed);
    }

    /** Index wrapped into [0,count): down past last -> first, up past first -> last. */
    static int wrapIndex(int index, int count) {
        if (count <= 0) return -1;
        int r = index % count;
        return r < 0 ? r + count : r;
    }

    /** Next index in a cycle (delta may be -1/+1), wrapping at both ends. */
    static int cycleIndex(int current, int delta, int count) {
        if (count <= 0) return -1;
        return wrapIndex(current + delta, count);
    }

    // ---- Settings grid: Updates bottom-right, last ----
    // Real cards fill in order except Updates, which is
    // pinned to the final cell (bottom row, rightmost
    // column) in every layout. Any cells between the
    // other cards and Updates are invisible spacers:
    // never focusable, clickable or selected. With 11
    // cards that is one spacer in 4x3, 3x4 and 2x6.
    static final int SETTINGS_RIGHT = 0;
    static final int SETTINGS_LEFT = 1;
    static final int SETTINGS_DOWN = 2;
    static final int SETTINGS_UP = 3;

    /** Settings columns, never decreased on TV:
     *  landscape 4 (3 only under 720dp wide), portrait
     *  2 / 3 / 4 by width as before. */
    static int settingsCols(int widthDp, int heightDp) {
        if (heightDp > widthDp)
            return widthDp < 500 ? 2 : widthDp < 800 ? 3 : 4;
        return widthDp >= 720 ? 4 : 3;
    }

    /** Compact card height: capped at 84dp so 4-column
     *  cards are not huge empty boxes, shrinks on short
     *  screens so all rows fit one screen, no scroll. */
    static int settingsCardHeightDp(int heightDp, int rows) {
        if (rows <= 0) return 84;
        int avail = heightDp - 48 - 52 - (rows - 1) * 8;
        int fit = avail / rows;
        if (fit >= 84) return 84;
        return Math.max(36, fit);
    }

    /** Total grid cells (real cards + spacers). */
    static int settingsGridCells(int cards, int cols) {
        if (cards <= 0 || cols <= 0) return 0;
        return ((cards + cols - 1) / cols) * cols;
    }

    /** Cell holding Updates: always the last cell. */
    static int settingsUpdatesCell(int cards, int cols) {
        return settingsGridCells(cards, cols) - 1;
    }

    static boolean settingsSpacerCell(int pos, int cards,
            int cols) {
        int cells = settingsGridCells(cards, cols);
        return pos >= cards - 1 && pos < cells - 1;
    }

    /** Valid selection for a stored cell: spacers and
     *  out-of-range values fall back to the first card. */
    static int settingsGridSelection(int sel, int cards,
            int cols) {
        int cells = settingsGridCells(cards, cols);
        if (sel < 0 || sel >= cells
                || settingsSpacerCell(sel, cards, cols))
            return cells > 0 ? 0 : -1;
        return sel;
    }

    /** Cyclic D-pad step in the Settings grid, skipping
     *  spacers. Left/right walk the card order (Data ->
     *  Updates -> Players); up/down stay in the column,
     *  wrapping past a spacer to the next real card in
     *  that column. */
    static int settingsGridNext(int sel, int dir, int cards,
            int cols) {
        int cells = settingsGridCells(cards, cols);
        if (cells <= 1 || cols <= 0) return sel;
        sel = settingsGridSelection(sel, cards, cols);
        if (dir == SETTINGS_RIGHT || dir == SETTINGS_LEFT) {
            int step = dir == SETTINGS_RIGHT ? 1 : -1;
            int next = sel;
            do {
                next = wrapIndex(next + step, cells);
            } while (settingsSpacerCell(next, cards, cols));
            return next;
        }
        int rows = cells / cols;
        int row = sel / cols, col = sel % cols;
        int step = dir == SETTINGS_DOWN ? 1 : -1;
        int nextRow = row;
        int next;
        do {
            nextRow = wrapIndex(nextRow + step, rows);
            next = nextRow * cols + col;
        } while (settingsSpacerCell(next, cards, cols));
        return next;
    }

    /** Nearest speed slot for a stored speed (tolerates 0.5/1.75 etc). */
    static int speedIndex(float speed) {
        int best = 1;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < SPEEDS.length; i++) {
            float d = Math.abs(SPEEDS[i] - speed);
            if (d < bestDiff) { bestDiff = d; best = i; }
        }
        return best;
    }

    /** Speed after one press: next in list, NOT cyclic (stays 2x). */
    /** Recovery attempts after a runtime check run at 1x: speed
     *  != 1 on encoded/passthrough audio (plain player, AC3/DTS)
     *  is itself a runtime-check suspect, so retrying plain at
     *  a user-picked 1.50x can only fail the same way. The pick
     *  is untouched; manual speed pick clears the reset. */
    static float effectiveSpeed(float speed, boolean runtimeReset) {
        return runtimeReset ? 1f : speed;
    }

    /** Tunneling + speed adjustment are incompatible in Media3
     *  (audio processors must not change buffer duration; Sonic
     *  speed does, and our PCM tap sits in that chain). Ahmed
     *  2026-12-16: full Media3 runtime-checked at Speed 1.50x,
     *  plain player (no tunneling) at 1.00x played. Tunneling
     *  only ever at exactly 1.00x, and only on the platform
     *  audio path: tunneling is a MediaCodec audio+video pair,
     *  so FFmpeg-first audio silently prevented it engaging at
     *  all (the setting looked on, the box never tunnelled). */
    static boolean tunnelingAllowed(boolean setting, float speed,
            boolean ffmpegFirst) {
        return tunnelingAllowed(setting, speed, ffmpegFirst, false);
    }

    /** Software video decoder + tunneling cannot coexist:
     *  tunneling makes the selector return only tunneling
     *  (hardware) decoders, so the software-first filter finds
     *  no SW decoder and silently re-picks the HW decoder the
     *  user/learned flip was escaping (Video decoder=Software
     *  or a learned-SW file started HW again every open and
     *  burned retries). SW video wins; tunneling stays off. */
    static boolean tunnelingAllowed(boolean setting, float speed,
            boolean ffmpegFirst, boolean softwareVideo) {
        return setting && speed == 1f && !ffmpegFirst
                && !softwareVideo;
    }

    /** Tunneling is OPT-IN, default OFF. Default-on (v0.9.95,
     *  "best practice") broke playback on Ahmed's Allwinner
     *  Android 9 box: the tunneled AudioTrack is rejected
     *  (ERROR_CODE_AUDIO_TRACK_INIT_FAILED) on live and
     *  movies alike, so every Media3 start burned retry 1/3
     *  "without tunneling/passthrough" before playing --
     *  Built-in and pre-v0.9.95 Media3 played straight
     *  through (Ahmed live video 2026-12-16, "app was fine
     *  3 days ago"). Official guidance assumes the box
     *  supports tunneling; his does not. Explicit Settings
     *  On is still respected, and a failure while on is
     *  learned device-wide (below). */
    static final boolean TUNNELING_DEFAULT = false;

    /** Volume normalize (Normalize.java): gentle compressor,
     *  not a loudness maximiser. Above -18 dBFS, 3:1, then
     *  +4 dB makeup lifts quiet items; limiter at -1 dBFS
     *  guards attack overshoot. A 0 dB-peak loud channel lands near
     *  -8, a -20 peak quiet one near -16: a 20 dB gap across
     *  items becomes about 8, without pumping dialogue.
     *  DynamicsProcessing arrived in API 28; older Android
     *  gets no normalize and unchanged playback. */
    static final float NORM_THRESHOLD_DB = -18f;
    static final float NORM_RATIO = 3f;
    static final float NORM_MAKEUP_DB = 4f;
    static final float NORM_KNEE_DB = 6f;
    static final float NORM_ATTACK_MS = 10f;
    static final float NORM_RELEASE_MS = 200f;
    static final float NORM_LIMIT_DB = -1f;

    static boolean normalizeSupported(int sdkInt) {
        // LoudnessEnhancer gain (v0.9.193), API 19+:
        // every supported Android. DynamicsProcessing
        // (API 28+) left the audio clock path: slow
        // motion with Normalize On, other apps fine.
        return sdkInt >= 19;
    }

    /** One merged gain: Normalize +6 dB lift plus Boost
     *  dB (already in millibels), never two effects. */
    static int normalizeGainMb(boolean on, int boostMb) {
        return (on ? 600 : 0) + Math.max(0, boostMb);
    }

    /** Mute zeroes SYSTEM volume. Restore it on a later
     *  start only when WE zeroed it in a previous process
     *  (saved > 0, stream still 0) and the user has not
     *  muted again in THIS session (sessionPreMute > 0:
     *  a zap must never unmute against the user). A volume
     *  the user set to 0 themselves has no saved value
     *  and is left alone. */
    static boolean restorePreMute(int savedVol, int curVol,
            int sessionPreMute) {
        return savedVol > 0 && curVol == 0
                && sessionPreMute <= 0;
    }

    /** Peak after normalize (compressor + makeup, then
     *  limiter), for the logic proof of the gap narrowing. */
    static float normalizedPeakDb(float peakDb) {
        float out = peakDb <= NORM_THRESHOLD_DB
                ? peakDb + NORM_MAKEUP_DB
                : NORM_THRESHOLD_DB
                        + (peakDb - NORM_THRESHOLD_DB) / NORM_RATIO
                        + NORM_MAKEUP_DB;
        return Math.min(out, NORM_LIMIT_DB);
    }

    /** Learn tunneling broken on THIS box: an AudioTrack
     *  init/write failure while tunneling was actually
     *  enabled on the attempt. Passthrough being on must
     *  NOT block learning (the old rule required passthrough
     *  off, so with passthrough on the same retry repeated
     *  on every item and never learned); tunneling being
     *  OFF must not learn it either (preview blamed
     *  tunneling for a passthrough-only failure). */
    static boolean learnTunnelingBroken(
            boolean audioTrackFailure, boolean tunnelingEnabled) {
        return audioTrackFailure && tunnelingEnabled;
    }

    /** Zero PCM-tap bytes is evidence of silence ONLY when the
     *  tap is guaranteed in the audio path. It is bypassed
     *  entirely when the sink is tunneled (hardware A/V pair,
     *  decoded straight to the output -- including FFmpeg
     *  audio, whose renderer also claims tunneling support and
     *  puts the shared sink in tunneling mode) and when
     *  passthrough sends encoded AC3/DTS to the TV/AVR (empty
     *  processor pipeline). The old rule exempted only a known
     *  platform decoder under tunneling, so an AC3 movie
     *  (FFmpeg or unknown decoder name, and/or passthrough on)
     *  playing with sound read 0 bytes, laddered "Tunneling
     *  failed" retry 1/3, then -- passthrough still on --
     *  "No sound" retry 2/3 (Ahmed videos 2026-12-16, twice).
     *  Decoder name must not decide this: unknown/FFmpeg under
     *  tunneling is exactly the bypass case. Bytes actually
     *  flowing with near-zero peak is separate: the tap is
     *  proven in-path there, so that verdict stands. */
    static boolean silentProbeApplicable(boolean tunneling,
            float speed, boolean ffmpegFirst, boolean passthrough) {
        return !passthrough
                && !tunnelingAllowed(tunneling, speed, ffmpegFirst);
    }

    /** Passthrough bypasses the tap only for the encoded
     *  codecs our sink claims (AC3/EAC3/DTS); AAC/MP3/Quran
     *  still decode to PCM through the tap, so their silent
     *  detection stays. Unknown mime with passthrough on is
     *  treated as bypass-possible: a false "No sound" retry
     *  on a playing movie is worse than a missed verdict. */
    static boolean passthroughBypassPossible(boolean passthrough,
            String audioMime) {
        if (!passthrough) return false;
        if (audioMime == null || audioMime.trim().length() == 0)
            return true;
        String codec = ffmpegAudioCodec(audioMime);
        return codec.equals("AC3") || codec.equals("EAC3")
                || codec.equals("DTS");
    }

    // ---- AFR display-mode choice --------------------------------
    /** Refresh rate is an integer multiple of the frame rate
     *  (25 -> 50, 30 -> 60), or the standard 23.976/24 -> 59.94/60
     *  fallback. Anything else is uneven frame pacing (judder). */
    /** Track-format fps sanity: vendor formats report
     *  0, 90000 (timescale) or absurd values; only a
     *  real frame rate may drive AFR. */
    static float saneFps(float fps) {
        return fps >= 10f && fps <= 120f ? fps : 0f;
    }

    /** Snap a PTS-measured frame rate to a broadcast
     *  standard, 0 when it matches none (VFR/dropped
     *  frames must never drive a display switch). */
    static float snapMeasuredFps(float raw) {
        float[] std = {23.976f, 24f, 25f, 29.97f, 30f,
                48f, 50f, 59.94f, 60f};
        float best = 0f;
        for (float s : std)
            if (Math.abs(raw - s) <= s * 0.03f
                    && (best == 0f || Math.abs(raw - s)
                            < Math.abs(raw - best)))
                best = s;
        return best;
    }

    /** Fps from video PES count over its PTS span
     *  (90kHz). B-frame PTS reorder does not move the
     *  span/count. Needs a real sample: >=40 frames
     *  over >=1.8s, else 0 (keep measuring). Isolated
     *  slow-channel path (v199): only used when the
     *  track format reports no fps, so channels that
     *  already pace right are never touched. */
    static float fpsFromPtsSpan(int frames, long span90k) {
        if (frames < 40 || span90k < 162000) return 0f;
        return snapMeasuredFps(
                (frames - 1) * 90000f / span90k);
    }

    static boolean refreshRateMatches(float fps, float rate) {
        if (fps <= 0 || rate <= 0) return false;
        float multiple = Math.round(rate / fps);
        // Integer multiple only (v200, isolated slow
        // channels): 24fps on 60Hz was exempted as
        // "matching" (2.5x pulldown), so matchDisplayMode
        // returned early and AFR never picked 24/48Hz.
        // Ahmed v199 photo: video 24fps, DISPLAY @60Hz,
        // slow video, sound ok. 25/30/50/60 channels are
        // untouched; a 24fps channel with no 24/48 mode
        // at the same resolution stays on 60 as before.
        return multiple >= 1
                && Math.abs(rate - fps * multiple) < 1.5f;
    }

    /** Slow-cadence channel (v204, isolated): fps known
     *  and the display rate is not an integer multiple
     *  (24fps on 60Hz, Ahmed v203 photo: DISPLAY
     *  1280x720@60Hz, video 24fps, slow motion, sound
     *  ok; box exposes no 24/48Hz mode so AFR cannot
     *  act). Only these channels lose the continuous
     *  PixelCopy frame-hash beside playback (next
     *  isolated suspect after pace/PlaybackParams/
     *  DynamicsProcessing/proxy/crop/AFR exonerated);
     *  matching or unknown-fps channels keep 2s hash
     *  sampling exactly as before. */
    static boolean slowCadenceChannel(float fps, float rate) {
        return fps > 0 && rate > 0
                && !refreshRateMatches(fps, rate);
    }
    /** Slow-motion next A/B (Ahmed v205: still slow,
     *  Smarters IJK fine; PixelCopy stop v204 did not
     *  cure): LoudnessEnhancer (Normalize+Boost, one
     *  effect in vendor audio clock) bypassed ONLY on
     *  cadence-mismatch channels, restored on matching/
     *  unknown. Setting/boost values untouched. */
    static boolean cadenceEffectBypass(float fps,
            float rate) {
        return slowCadenceChannel(fps, rate);
    }
    /** MKV still no sound v205: 804 may never arrive
     *  and codec stays unreported (Audio dash). MKV
     *  direct VOD with unknown audio mime remuxes once
     *  at position (AAC preserved, AC3/DTS transform
     *  where decoder exists, else dropped = no worse
     *  than silent). MP4/live/Quran/known mime/remux
     *  spent untouched: passthrough sound never lost. */
    static boolean mkvUnknownAudioRemuxWorth(boolean live,
            boolean quran, String ext, String audioMime,
            boolean remuxActive, boolean remuxDone) {
        return !live && !quran && ".mkv".equals(ext)
                && (audioMime == null
                        || audioMime.length() == 0)
                && !remuxActive && !remuxDone;
    }

    /** Score a display mode for AFR; lower wins, -1 = reject.
     *  SAME resolution only, never up or down: the old pick
     *  took the widest matching mode, so FHD 25fps on a
     *  1080p60 box could jump to 2160p50 and make the weak
     *  composer scale every frame, and a down-switch lands
     *  on 720p50 or 576i50 (interlaced HDMI out) when no
     *  same-resolution 50Hz mode exists. Built-in never
     *  switches mode and is smooth, so AFR may only change
     *  the rate at the current resolution (25 -> 50 and
     *  30 -> 60 beat 25/30, even multiples beat 2.5x). */
    static int refreshModeScore(float fps, float rate, int w, int h,
            int curW, int curH) {
        if (!refreshRateMatches(fps, rate)) return -1;
        if (curW > 0 && (w != curW || h != curH)) return -1;
        int score = (int) (Math.abs(rate - 60f) * 10);
        float multiple = Math.round(rate / fps);
        if (Math.abs(rate - fps * multiple) >= 1.5f) score += 500;
        return score;
    }

    /** Pick the AFR mode index, or -1 = do not switch.
     *  Ahmed 2026-12-16: 720x576 live on Media3 flickered /
     *  not smooth, Built-in smooth, audio fine. AFR is the
     *  one display-path difference (Built-in never switches
     *  mode): a 25fps stream makes it switch 60 -> 50Hz, and
     *  TV boxes list BOTH 1080p50 and 1080i50, which the
     *  public Display.Mode API cannot tell apart (same
     *  width/height/refresh rate). Picking the interlaced
     *  twin puts interlaced HDMI out to the TV: flicker /
     *  twitter on scaled SD. So a best mode with an exact
     *  duplicate (same size, rate within 0.5Hz) is ambiguous
     *  and must NOT be picked; staying on the current
     *  progressive mode is what Built-in does. A unique
     *  same-resolution match still switches as before. */
    static int pickRefreshModeIndex(float fps, float[] rates,
            int[] ws, int[] hs, int curW, int curH) {
        if (fps <= 0 || rates == null) return -1;
        int best = -1, bestScore = Integer.MAX_VALUE;
        for (int i = 0; i < rates.length; i++) {
            int score = refreshModeScore(fps, rates[i], ws[i],
                    hs[i], curW, curH);
            if (score >= 0 && score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        if (best < 0) return -1;
        for (int i = 0; i < rates.length; i++) {
            if (i == best) continue;
            if (ws[i] == ws[best] && hs[i] == hs[best]
                    && Math.abs(rates[i] - rates[best]) < 0.5f)
                return -1; // i/p twin: cannot tell, do not switch
        }
        return best;
    }

    /** Pick a display mode for this video, or -1 = stay.
     *  Ahmed 2026-12-19: box HDMI AUTO negotiated 1080p60,
     *  TV and box both 4K, he does not want a manual box
     *  setting. Two different jobs share one window mode:
     *  (1) AFR rate match at the SAME resolution (above,
     *  never up-switch for a 1080p video: a 2160p mode only
     *  makes the weak composer scale and blanks HDMI), and
     *  (2) resolution cover: when the VIDEO itself exceeds
     *  the current physical mode (3840x2160 video on a
     *  1920x1080 mode), request the smallest supported mode
     *  that covers it, rate-matched to the fps when known.
     *  That is the only automatic way out of AUTO=1080p
     *  without touching the box setting, and it costs one
     *  HDMI resync only on genuinely-over-mode content.
     *  If Android's supported-mode list has no covering
     *  mode, -1: the app cannot invent one, the box/TV
     *  negotiation (EDID/cable/port) is the limit and the
     *  DISPLAY row in Info shows max supported as proof.
     *  allowRateSwitch=false (AFR setting Off, or Built-in)
     *  still allows resolution cover at a rate nearest the
     *  current one; it never does a rate-only switch.
     *  i/p-twin ambiguity only rejects at <=1080 lines:
     *  there is no 2160i in these mode lists, duplicates
     *  there are HDR/colour variants, either is fine. */
    static int pickDisplayModeIndex(float fps, float[] rates,
            int[] ws, int[] hs, int curW, int curH,
            int videoW, int videoH, boolean allowRateSwitch) {
        if (rates == null || ws == null || hs == null) return -1;
        boolean overMode = videoW > curW || videoH > curH;
        if (!overMode)
            return allowRateSwitch
                    ? pickRefreshModeIndex(fps, rates, ws, hs,
                            curW, curH)
                    : -1;
        float curRate = 0;
        for (int i = 0; i < rates.length; i++)
            if (ws[i] == curW && hs[i] == curH
                    && rates[i] > curRate) curRate = rates[i];
        int best = -1;
        long bestScore = Long.MAX_VALUE;
        for (int i = 0; i < rates.length; i++) {
            if (ws[i] < videoW || hs[i] < videoH) continue;
            // Smallest covering mode wins; rate match breaks
            // ties, then nearest the current rate (least
            // resync surprise), then nearest 60.
            long score = (long) ws[i] * hs[i] / 1000;
            if (fps > 0 && !refreshRateMatches(fps, rates[i]))
                score += 100000000L;
            if (curRate > 0)
                score += (long) (Math.abs(rates[i] - curRate)
                        * 1000);
            score += (long) (Math.abs(rates[i] - 60f) * 10);
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        if (best < 0) return -1;
        if (hs[best] <= 1080)
            for (int i = 0; i < rates.length; i++) {
                if (i == best) continue;
                if (ws[i] == ws[best] && hs[i] == hs[best]
                        && Math.abs(rates[i] - rates[best]) < 0.5f)
                    return -1; // i/p twin, as AFR
            }
        return best;
    }

    /** Physical HDMI/display row for Info: current mode and
     *  the largest supported mode. Distinct from SCREEN
     *  (the app UI plane, 1280x720 on Ahmed's box while
     *  HDMI AUTO is 1080p60): SCREEN alone made it look
     *  like the TV connection was 720p. max = what Android
     *  exposes to apps; if max is 1920x1080 the app cannot
     *  request 4K whatever the box settings list shows. */
    static String displayModeLabel(int curW, int curH,
            float curRate, int maxW, int maxH) {
        if (curW <= 0 || curH <= 0) return "DISPLAY unknown";
        StringBuilder sb = new StringBuilder("DISPLAY ")
                .append(curW).append('x').append(curH);
        if (curRate > 0)
            sb.append('@').append(Math.round(curRate))
                    .append("Hz");
        if (maxW > 0 && maxH > 0
                && (maxW != curW || maxH != curH))
            sb.append(" \u00b7 max ").append(maxW)
                    .append('x').append(maxH);
        return sb.toString();
    }

    // ---- SD interlaced field-rate decoder hints -----------------
    /** 480/576-line broadcast SD at 25/29.97fps is interlaced
     *  (576i50 / 480i59.94): the stream frame rate Media3
     *  reports is half the field rate the decoder/display
     *  pipeline must process. Media3 hands the decoder that
     *  25 as KEY_FRAME_RATE and as the operating-rate hint,
     *  while Built-in's platform pipeline knows the fields.
     *  On Allwinner OMX that can clock deinterlace/output at
     *  frame rate instead of field rate (flicker, not
     *  smooth; audio unaffected). Hint the field rate for
     *  SD only: progressive SD gets a harmless higher hint
     *  at a size any box decodes trivially, HD/4K untouched. */
    static boolean sdFieldRateHint(int height, float fps) {
        return (height == 480 || height == 576)
                && fps >= 23f && fps <= 30f;
    }

    /** Operating-rate hint: field rate at 23-30fps at ANY
     *  height, otherwise 25% headroom over Media3's value
     *  (capped at 60). Media3 hands the decoder exactly the
     *  frame rate (25fps stream = operating-rate 25), so the
     *  codec clock has no headroom to absorb jitter: a frame
     *  that decodes a few ms late stays late and Media3
     *  drops it, which is the not-smooth Media3 motion while
     *  Built-in (no operating-rate cap) presents it. The
     *  field-rate part was SD-only, but 1080i50/720i broadcast
     *  reports 25fps at HD height and the decoder must still
     *  deinterlace/output 50 fields/s: at operating-rate
     *  31.25 it cannot, so HD interlaced juddered on Media3
     *  and was smooth on Built-in (platform knows the fields
     *  from the SPS). Progressive 23-30fps only gets decoder
     *  clock headroom; frame release stays PTS-paced, so no
     *  motion change. KEY_FRAME_RATE stays SD-only (below):
     *  that one can pace output on some OMX, this one is
     *  only a throughput ceiling. */
    static float decoderOperatingRate(float base, int height,
            float fps) {
        if (base <= 0) return base;
        float want = base * 1.25f;
        if (fps >= 23f && fps <= 30f)
            want = Math.max(want, fps * 2f);
        return Math.max(base, Math.min(60f, want));
    }

    /** Drop a decoded frame only when it is hopelessly late.
     *  Media3's default drops at >30ms late: at 25fps one
     *  frame is 40ms, so ordinary decoder jitter on a weak
     *  box drops single frames all through playback (judder,
     *  "not smooth"), while Built-in presents the late frame
     *  and motion stays even. Presenting up to 100ms late
     *  keeps every frame; drop-to-keyframe (-500ms, Media3
     *  default, unchanged) still rescues real stalls, and
     *  force-render at -30ms (default) shows late frames
     *  immediately instead of holding them. */
    static boolean dropOutputBuffer(long earlyUs, boolean isLast) {
        return dropOutputBuffer(earlyUs, isLast, false);
    }

    /** Software video decode (Smarters/IJK framedrop lesson):
     *  a CPU decoder already behind cannot catch up by
     *  presenting every late frame -- each one delays the
     *  next and motion stutters in bursts. Drop at Media3's
     *  30ms there so it resyncs to audio; hardware keeps the
     *  100ms present-late rule above. */
    static boolean dropOutputBuffer(long earlyUs, boolean isLast,
            boolean softwareDecoder) {
        return earlyUs < (softwareDecoder ? -30_000L : -100_000L)
                && !isLast;
    }

    /** KEY_FRAME_RATE hint for decoder configure: field rate
     *  for interlaced SD, 0 = leave Media3's value alone. */
    static int decoderFrameRateHint(int height, float fps) {
        return sdFieldRateHint(height, fps)
                ? Math.round(fps * 2f) : 0;
    }

    /** Matroska cues OFF makes the extractor report
     *  SeekMap.Unseekable (verified in shipped Media3 1.8.1
     *  bytecode): there is NO binary-search seek map, so an
     *  in-place seekTo on a cue-less VOD resets to 0 --
     *  Ahmed video 2026-12-17, episode at 0:12, seek, back
     *  at 0:02. VOD therefore always reads the cue index
     *  (one range trip at start; seek then lands in place).
     *  Live stays cue-less (no user seek), and proven
     *  no-Range hosts cannot read cues at file end. An
     *  unseekable VOD seek restarts the ORIGINAL container
     *  with cues forced on at the target, never an invented
     *  HLS form (panel answers it malformed). */
    static boolean disableMatroskaCues(boolean live, boolean noRange,
            long pendingSeekMs) {
        return live || noRange;
    }

    /** Explicit no-Range evidence only. The old test matched
     *  any error mentioning "matroska" or "seek", so one
     *  generic MKV error learned the host no-Range forever:
     *  cues off, every VOD unseekable, seek restarted on an
     *  invented HLS form the panel answers with non-manifest
     *  bytes (#EXTM3U malformed, Ahmed 2026-12-17). Only an
     *  HTTP 416 / range-not-satisfiable answer proves the
     *  host refuses Range. */
    static boolean noRangeEvidence(int httpCode, String why) {
        if (httpCode == 416) return true;
        String w = why == null ? ""
                : why.toLowerCase(java.util.Locale.US);
        return w.contains("416")
                || w.contains("range not satisfiable")
                || w.contains("requested range");
    }

    /** Built-in (platform MediaPlayer) VOD START form:
     *  original container or HLS. A learned TS/MPEG form
     *  (Media3 played it) must not start Built-in VOD --
     *  original first, stream forms are rescue retries. */
    static boolean builtInVodFormAllowed(String format, int fmt) {
        return builtInVodFormAllowed(format, fmt, "");
    }

    static boolean builtInVodFormAllowed(String format, int fmt,
            String allowed) {
        String ext = formExt(format, fmt, false, allowed);
        return ext.isEmpty() || ".m3u8".equals(ext);
    }

    /** Built-in VOD form may START: original/HLS always;
     *  TS only as the last rescue, after HLS was tried
     *  (a learned TS form must not start Built-in VOD,
     *  but once original and HLS both proved dead the
     *  TS form is the one form left inside the 3
     *  retries -- skipping it left Built-in movies/
     *  series dead while a name retry retested the
     *  proven-dead original, Ahmed 2026-12-17).
     *  MPEG never: stagefright hangs on the label. */
    static boolean builtInVodStartAllowed(String format, int fmt,
            String allowed, boolean[] tried) {
        if (builtInVodFormAllowed(format, fmt, allowed))
            return true;
        if (!".ts".equals(formExt(format, fmt, false, allowed)))
            return false;
        int hls = hlsFmtIndex(format, false, allowed);
        return hls >= 0 && tried != null && hls < tried.length
                && tried[hls];
    }

    /** Next Built-in VOD rescue form: original, then HLS,
     *  then TS last (never MPEG). Invented .ts movie
     *  forms are often not served as TS by panels
     *  (Built-in movie TS -38, Ahmed video 2026-12-17),
     *  so TS is never first; but original .mkv stagefright
     *  cannot parse plus an HLS form the panel does not
     *  serve left no form at all, and the ladder burned
     *  the last retries on name changes on the dead
     *  original. TS after HLS covers panels that do
     *  serve VOD as TS, inside the same 3 retries:
     *  original, HLS, TS, name. An original .ts
     *  container still starts as given; its rescue is
     *  HLS. Media3 keeps its own rescue order. */
    static int nextBuiltInVodFmt(String url, String format,
            int currentFmt, boolean[] tried) {
        return nextBuiltInVodFmt(url, format, currentFmt, tried, "");
    }

    static int nextBuiltInVodFmt(String url, String format,
            int currentFmt, boolean[] tried, String allowed) {
        if (tried == null || tried.length == 0) return -1;
        if (currentFmt >= 0 && currentFmt < tried.length)
            tried[currentFmt] = true;
        String cur = streamVariant(url, format, currentFmt, false,
                allowed);
        int forms = Math.min(tried.length,
                liveFormExts(format, false, allowed).length);
        // Pass 1 original/HLS, pass 2 TS last; MPEG never.
        for (int pass = 0; pass < 2; pass++)
            for (int k = 0; k < forms; k++) {
                String ext = formExt(format, k, false, allowed);
                boolean first = ext.isEmpty()
                        || ".m3u8".equals(ext);
                if (pass == 0 ? !first : !".ts".equals(ext)) {
                    if (".mpeg".equals(ext)) tried[k] = true;
                    continue;
                }
                if (!tried[k]
                        && !streamVariant(url, format, k, false,
                                allowed).equals(cur))
                    return k;
                tried[k] = true;
            }
        return -1;
    }

    /** Next Media3 VOD rescue form: original, then HLS,
     *  then TS, then MPEG -- matching Built-in
     *  (nextBuiltInVodFmt) plus MPEG last. The shared
     *  rescue order was original/TS/HLS/MPEG, so a movie
     *  Built-in rescued via HLS burned Media3's first
     *  rescue retry on an invented .ts panels often do
     *  not serve. Declared/sniffed TS (address or bytes
     *  prove TS, or the panel declares ts only) keeps
     *  TS before HLS: that TS is real, not invented. */
    static int nextExoVodFmt(String url, String format,
            int currentFmt, boolean[] tried, String allowed,
            boolean declaredOrSniffedTs) {
        if (tried == null || tried.length == 0) return -1;
        if (currentFmt >= 0 && currentFmt < tried.length)
            tried[currentFmt] = true;
        String cur = streamVariant(url, format, currentFmt,
                false, allowed);
        int forms = Math.min(tried.length,
                liveFormExts(format, false, allowed).length);
        String[] order = declaredOrSniffedTs
                ? new String[]{"", ".ts", ".m3u8", ".mpeg"}
                : new String[]{"", ".m3u8", ".ts", ".mpeg"};
        for (String want : order)
            for (int k = 0; k < forms; k++) {
                if (!want.equals(formExt(format, k, false,
                        allowed))) continue;
                if (!tried[k]
                        && !streamVariant(url, format, k,
                                false, allowed).equals(cur))
                    return k;
                tried[k] = true;
            }
        return -1;
    }

    /** TS is declared/sniffed, not invented: the address
     *  itself is .ts, the playing bytes sniffed TS, or
     *  the panel declares ts as its only stream form. */
    static boolean declaredOrSniffedTs(String url,
            String detectedExt, String detectedSource,
            String allowed) {
        if (".ts".equals(addressExt(url))) return true;
        if ("bytes".equals(detectedSource)
                && ".ts".equals(detectedExt)) return true;
        String n = normalizeServerFormats(allowed);
        return n.equals("ts");
    }

    /** Next Built-in LIVE rescue form, skipping MPEG:
     *  .mpeg is the same TS bytes with a different label;
     *  stagefright sniffs by extension and hangs loading
     *  on it (Ahmed 2026-12-17: Media3 works, Built-in
     *  MPEG loading, N TS -38 ladder reached MPEG and
     *  stuck). TS/HLS/bare are the forms Built-in parses. */
    static int nextBuiltInLiveFmt(String url, String format,
            int currentFmt, boolean[] tried) {
        return nextBuiltInLiveFmt(url, format, currentFmt, tried, "");
    }

    static int nextBuiltInLiveFmt(String url, String format,
            int currentFmt, boolean[] tried, String allowed) {
        if (tried == null || tried.length == 0) return -1;
        if (currentFmt >= 0 && currentFmt < tried.length)
            tried[currentFmt] = true;
        String cur = streamVariant(url, format, currentFmt, true,
                allowed);
        int forms = Math.min(tried.length,
                liveFormExts(format, true, allowed).length);
        for (int k = 0; k < forms; k++) {
            String v = streamVariant(url, format, k, true, allowed);
            String base = v;
            int q = base.indexOf('?');
            if (q >= 0) base = base.substring(0, q);
            // MPEG label hangs stagefright; DASH/SmoothStreaming
            // it cannot parse at all (Media3 forms only).
            if (endsWithIc(base, ".mpeg") || endsWithIc(base, ".mpg")
                    || endsWithIc(base, ".mpd")
                    || endsWithIc(base, ".ism")
                    || v.equals(cur)) {
                tried[k] = true;
                continue;
            }
            if (!tried[k]) return k;
        }
        return -1;
    }

    /** UA/name retry form: live alternate form (HLS
     *  escape) is KEPT when the preferred form already
     *  tried and failed. Reverting spent the name retry
     *  on proven-dead TS and HLS never got a new-name
     *  attempt (Built-in played nothing, 2026-12-17).
     *  VOD still reverts to the original container. */
    static boolean keepAltFormForUa(boolean live, int fmt,
            boolean preferredTried) {
        return live && fmt != 0 && preferredTried;
    }

    /** Built-in live START form: MPEG label hangs loading
     *  (same TS bytes) and DASH/SmoothStreaming stagefright
     *  cannot parse: start on the TS form instead (HLS if
     *  TS not allowed). Media3 keeps the Auto form. A
     *  direct .mpd link stays as given: no other form
     *  exists, dead Built-in offers the Media3 switch. */
    static int builtInLiveFmt(String url, String format, int fmt) {
        return builtInLiveFmt(url, format, fmt, "");
    }

    static int builtInLiveFmt(String url, String format, int fmt,
            String allowed) {
        String v = streamVariant(url, format, fmt, true, allowed);
        String base = v;
        int q = base.indexOf('?');
        if (q >= 0) base = base.substring(0, q);
        if (!endsWithIc(base, ".mpeg") && !endsWithIc(base, ".mpg")
                && !endsWithIc(base, ".mpd")
                && !endsWithIc(base, ".ism"))
            return fmt;
        if (v.equals(url) && (endsWithIc(base, ".mpd")
                || endsWithIc(base, ".ism")))
            return fmt; // direct link, no variant
        String[] exts = liveFormExts(format, true, allowed);
        for (int i = 0; i < exts.length; i++)
            if (".ts".equals(exts[i])) return i;
        for (int i = 0; i < exts.length; i++)
            if (".m3u8".equals(exts[i])) return i;
        return fmt;
    }

    /** VOD/Quran seek tolerance: exact seek makes the 4K hardware
     *  decoder decode-and-discard from the keyframe to the exact
     *  frame (seconds on a weak box); landing on a sync frame
     *  within 2s is instant and invisible for skip/scrub. Live
     *  keeps exact (live-edge seeks are not user seeks). */
    static long seekToleranceUs(boolean live) {
        return live ? 0 : 2_000_000L;
    }

    /** A user seek buffering is not a stall, but 30s of
     *  "Seeking..." is a dead seek, not patience (Ahmed
     *  2026-12-17: movie cannot seek, buffering). 12s covers
     *  binary-search probes / 4K refill on a working panel;
     *  past that the stall ladder reconnects at the seek
     *  target with the cue index on (pendingSeekMs > 0), so
     *  the fallback is indexed instead of more buffering. */
    static long seekStallLimitMs(boolean live) {
        return live ? stallLimitMs(true, true, false) : 12000;
    }

    /** Movie/series seek on an invented TS/MPEG form buffers
     *  forever: progressive TS has no index, the extractor
     *  estimates a byte offset, and panels that ignore Range
     *  serve from the start while it discards to the target.
     *  The original container (.mkv/.mp4) seeks by index/
     *  range. A seek therefore restarts a TS/MPEG-form VOD
     *  on the original container at the target; HLS seeks
     *  by segment in place, live/catch-up/Quran never. */
    static boolean seekNeedsOriginalContainer(boolean formLive,
            boolean quran, String url, String format, int fmt) {
        return seekNeedsOriginalContainer(formLive, quran, url,
                format, fmt, "");
    }

    static boolean seekNeedsOriginalContainer(boolean formLive,
            boolean quran, String url, String format, int fmt,
            String allowed) {
        if (formLive || quran || url == null || fmt == 0)
            return false;
        String cur = streamVariant(url, format, fmt, false, allowed);
        String orig = streamVariant(url, format, 0, false, allowed);
        if (cur.equals(orig)) return false;
        return isStreamFormUrl(cur) && !isStreamFormUrl(orig);
    }

    private static boolean isStreamFormUrl(String url) {
        int q = url.indexOf('?');
        String u = q >= 0 ? url.substring(0, q) : url;
        return endsWithIc(u, ".ts") || endsWithIc(u, ".mpeg")
                || endsWithIc(u, ".mpg");
    }

    /** Full last-error text for Stream info (Ahmed: cannot
     *  see last error full -- it was cut at 90 chars with
     *  an ellipsis). Whole cause chain, wrapped by the
     *  dialog; only URLs are stripped, they can carry
     *  credentials and the box promises host only. */
    static String infoErrorText(String hint) {
        if (hint == null) return "";
        return hint.trim().replaceAll("https?://\\S+", "[url]");
    }

    /** Divide long Stream-info lines into short lines
     *  (Ahmed 2026-12-21: long lines divide to multiple,
     *  no scroll). Split at the " \u00b7 " separators the
     *  info rows are built from, so each fact stays whole;
     *  a single fact longer than the limit word-wraps,
     *  and one word longer than the limit hard-cuts.
     *  Continuation lines indent two spaces. No text is
     *  dropped or ellipsised. */
    static String divideInfoLines(String text, int maxChars) {
        if (text == null) return "";
        int max = Math.max(16, maxChars);
        StringBuilder out = new StringBuilder();
        for (String raw : text.split("\n", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (out.length() > 0) out.append("\n");
            if (line.length() <= max) {
                out.append(line);
                continue;
            }
            String cur = "";
            for (String seg : line.split(" \u00b7 ", -1)) {
                String cand = cur.isEmpty() ? seg
                        : cur + " \u00b7 " + seg;
                if (cand.length() <= max) {
                    cur = cand;
                    continue;
                }
                if (!cur.isEmpty()) {
                    appendInfoChunk(out, cur, max);
                    cur = "  " + seg;
                } else {
                    cur = seg;
                }
                while (cur.length() > max) {
                    int cut = cur.lastIndexOf(' ', max);
                    if (cut < 8) cut = max;
                    out.append(cur.substring(0, cut).trim())
                            .append("\n");
                    cur = "  " + cur.substring(cut).trim();
                }
            }
            if (!cur.trim().isEmpty())
                appendInfoChunk(out, cur, max);
        }
        return out.toString().replace("\n\n", "\n").trim();
    }

    private static void appendInfoChunk(StringBuilder out,
            String chunk, int max) {
        String cur = chunk;
        while (cur.length() > max) {
            int cut = cur.lastIndexOf(' ', max);
            if (cut < 8) cut = max;
            out.append(cur.substring(0, cut).trim()).append("\n");
            cur = "  " + cur.substring(cut).trim();
        }
        out.append(cur).append("\n");
    }

    /** Wrapped line count estimate for the no-scroll Info
     *  fit: each divided line wraps again if the column
     *  holds fewer characters than the divide limit. */
    static int infoLineCount(String text, int charsPerLine) {
        if (text == null || text.isEmpty()) return 0;
        int cpl = Math.max(8, charsPerLine);
        int n = 0;
        for (String line : text.split("\n", -1))
            n += Math.max(1, (line.length() + cpl - 1) / cpl);
        return n;
    }

    /** Info columns for the screen width (Ahmed
     *  2026-12-26: 2-3 columns, all data, clipped
     *  before): wide TV/phone landscape gets 3, small
     *  landscape 2, portrait 1. */
    static int infoColumnsForWidth(float widthDp) {
        return widthDp >= 700 ? 3 : widthDp >= 480 ? 2 : 1;
    }

    /** Start index of each Info column when lines with
     *  the given measured heights are split into cols
     *  balanced columns, reading order down each column
     *  then across. Every line lands in exactly one
     *  column: nothing is dropped to make it fit. */
    static int[] infoColumnBreaks(int[] lineHeights, int cols) {
        int n = lineHeights == null ? 0 : lineHeights.length;
        int c = Math.max(1, Math.min(cols, Math.max(1, n)));
        int[] starts = new int[c];
        if (n == 0) return starts;
        long total = 0;
        for (int h : lineHeights) total += Math.max(1, h);
        int idx = 0;
        long done = 0;
        for (int col = 1; col < c; col++) {
            long target = total * col / c;
            // Advance while this line still ends at or
            // before the target, keeping at least one
            // line for every later column.
            while (idx < n - (c - col)
                    && done + Math.max(1, lineHeights[idx])
                            <= target) {
                done += Math.max(1, lineHeights[idx]);
                idx++;
            }
            if (idx == starts[col - 1]) idx++;
            starts[col] = idx;
            // Recompute done up to the break (the forced
            // step above may have skipped its height).
            done = 0;
            for (int i = 0; i < idx; i++)
                done += Math.max(1, lineHeights[i]);
        }
        return starts;
    }

    // AudioTrack init hold: Media3 retries a rejected
    // AudioTrack for only 200ms, then throws. On Ahmed's
    // Allwinner box a plain stereo PCM16 track (44100,12,2)
    // was rejected once and the SAME config played on the
    // counted retry (Attempts 2 in Stream info): the HAL
    // was still releasing the previous track / renegotiating
    // HDMI, not a bad config. Holding the error inside the
    // sink and retrying the same buffer for up to 1.5s
    // rides out that transient with no restart, no counted
    // retry and no backoff; a truly rejected config
    // (tunneling/surround) still surfaces to the ladder
    // after the window, unchanged.
    static final long AUDIO_INIT_HOLD_MS = 1500;
    static final long AUDIO_INIT_RETRY_MS = 50;

    static boolean holdAudioInitError(long firstFailMs,
            long nowMs) {
        return firstFailMs > 0
                && nowMs - firstFailMs < AUDIO_INIT_HOLD_MS;
    }

    static boolean audioInitRetryDue(long lastTryMs,
            long nowMs) {
        return lastTryMs <= 0
                || nowMs - lastTryMs >= AUDIO_INIT_RETRY_MS;
    }

    static float nextSpeed(float speed) {
        return SPEEDS[Math.min(speedIndex(speed) + 1,
                SPEEDS.length - 1)];
    }

    // ---- merged Size + Columns picker (Ahmed: list 1 to 10,
    // NOT cyclic: D-pad stops at both ends, no wrap) -------------
    /** Columns are exactly 1..10 in the picker. */
    static int clampCols(int v) { return v < 1 ? 1 : v > 10 ? 10 : v; }

    /** Effective columns: stored 1..10 wins; legacy Auto (0/other)
     *  maps from UI size (S=5, M=4, L=3) as before. */
    static int effectiveCols(int stored, String uiSize) {
        if (stored >= 1 && stored <= 10) return stored;
        return "S".equals(uiSize) ? 5 : "L".equals(uiSize) ? 3 : 4;
    }

    /** Non-cyclic step: stops at first/last, never wraps. */
    static int clampedIndex(int current, int delta, int count) {
        if (count <= 0) return -1;
        int n = current + delta;
        return n < 0 ? 0 : n >= count ? count - 1 : n;
    }

    // ---- live preview-first press (Ahmed) ------------------------
    static final int PRESS_PREVIEW = 1;
    static final int PRESS_FULLSCREEN = 2;

    /**
     * First press on a live channel plays it in the preview pane;
     * pressing the SAME channel again goes fullscreen. Hover/focus
     * preview alone does not count as the first press, and remote
     * OK, mouse click and touch all follow this same rule.
     * pressedKey = channel whose first press already previewed.
     */
    static int livePressAction(String pressedKey, String key) {
        return key != null && key.equals(pressedKey)
                ? PRESS_FULLSCREEN : PRESS_PREVIEW;
    }

    /** A player-start failure that is an Error, not an
     *  Exception (UnsatisfiedLinkError loading FFmpeg,
     *  NoSuchMethodError/NoClassDefFoundError from a Media3
     *  or platform API mismatch, VerifyError): catch
     *  (Exception) never sees these, so a channel click
     *  killed the whole app to the launcher (Ahmed video
     *  2026-12-17). Start paths catch Throwable; an Error
     *  must not retry the identical build in preview
     *  (dead preview, OK still opens fullscreen where the
     *  plain-player ladder can remove our renderers). */
    static boolean fatalStartError(Throwable t) {
        return t instanceof Error;
    }

    /** Sanitized start-failure label for the error log:
     *  class name only, messages can embed stream URLs.
     *  One exception: UnsatisfiedLinkError dlopen detail
     *  (library / symbol name) is the whole diagnosis
     *  for a native player that cannot start (IJK GSY
     *  on Ahmed's box, v0.9.167: label alone hid which
     *  .so / symbol failed). Keep that detail, paths
     *  reduced to the file name, URLs dropped whole. */
    static String startErrorLabel(Throwable t) {
        if (t == null) return "unknown";
        String name = t.getClass().getSimpleName();
        if (!(t instanceof UnsatisfiedLinkError))
            return name;
        String m = t.getMessage();
        if (m == null || m.isEmpty()
                || m.contains("://")) return name;
        String low = m.toLowerCase(java.util.Locale.US);
        if (!low.contains("dlopen")
                && !low.contains(".so")
                && !low.contains("library")
                && !low.contains("symbol"))
            return name;
        String clean = m.replaceAll(
                "(/[^\\s\"']*/)([^/\\s\"']+\\.so)", "$2")
                .replaceAll("\\s+", " ").trim();
        if (clean.length() > 160)
            clean = clean.substring(0, 160);
        return name + ": " + clean;
    }

    /** IJK native load order: ijkplayer DT_NEEDEDs
     *  ijksdl + ijkffmpeg, ijksdl DT_NEEDEDs ijkffmpeg.
     *  Loading in this order registers each soname
     *  before its dependent loads, so sibling lookup
     *  never depends on the vendor linker searching
     *  the app native dir for DT_NEEDED entries. */
    static final String[] IJK_LIBS = {
            "ijkffmpeg", "ijksdl", "ijkplayer"};

    /** ABIs the APK packages native libs for, in the
     *  order to try self-extraction when the system
     *  extraction / linker search fails. */
    static boolean packagedAbi(String abi) {
        return "arm64-v8a".equals(abi)
                || "armeabi-v7a".equals(abi);
    }

    // ---- single player, one connection (Ahmed 2026-12-14) ------
    // Preview -> fullscreen -> back must be ONE player on ONE
    // connection: accounts are usually 1 connection, so a second
    // player opening the same stream gets one of them kicked /
    // timed out. Carry the preview player even before its first
    // frame rendered (fullscreen watchdogs handle a hung/black
    // stream on that same player); only a different channel's
    // preview is stopped first.
    static boolean carryPreviewToFullscreen(boolean hasPlayer,
            String previewKey, String itemKey) {
        return hasPlayer && itemKey != null
                && itemKey.equals(previewKey);
    }

    /** Fullscreen -> preview hand-back (Ahmed 2026-12-29:
     *  preview should continue): every live player hands
     *  back, both engines, every state. Healthy/paused
     *  continues same connection; dead/error/retry-pending
     *  restarts at once in preview on the same instance.
     *  Releasing it and restarting preview beside the dying
     *  connection was the stop/restart he saw. */
    static boolean handBackToPreview(boolean live, boolean quran,
            boolean exo, int state, boolean hasError,
            boolean gaveUp) {
        return live && !quran;
    }

    /** Handed-back player must restart in preview, not
     *  adopt as preparing: dead, error, retry backoff, or
     *  Media3 idle/ended. Paused ready/buffering continues. */
    static boolean handBackRestart(boolean gaveUp,
            boolean reconnectPending, boolean hasError,
            int exoState) {
        return gaveUp || reconnectPending || hasError
                || exoState == 1 || exoState == 4;
    }

    /** Delay before restarting preview after a player that could
     *  NOT hand back: Main resumes before Player onDestroy
     *  releases, so an instant restart overlaps two connections. */
    static final int PREVIEW_RETURN_DELAY_MS = 700;

    // ---- player bars + seek buttons ------------------------------
    /** Seek-button target clamped to [0, duration] (duration<=0: only >=0). */
    static long seekTargetMs(long posMs, long deltaMs, long durMs) {
        long t = Math.max(0, posMs + deltaMs);
        return durMs > 0 ? Math.min(t, durMs) : t;
    }

    /** 0..100 percent for a value/max pair (volume bar). */
    static int percentOf(int value, int max) {
        if (max <= 0) return 0;
        int p = Math.round(100f * value / max);
        return p < 0 ? 0 : p > 100 ? 100 : p;
    }

    /** Stream volume step nearest to a 0..100 percent. */
    static int volumeForPercent(int percent, int max) {
        if (max <= 0) return 0;
        int p = percent < 0 ? 0 : percent > 100 ? 100 : percent;
        return Math.round(p * max / 100f);
    }

    /** Brightness percent clamped 1..100 (never a black screen). */
    static int clampBrightnessPercent(int p) {
        return p < 1 ? 1 : p > 100 ? 100 : p;
    }

    // ---- retry policy (Ahmed 2026-12-30) -------------------
    /** Five same-engine retries, 2/4/8/16/30s apart. A live
     *  channel that has worked before then keeps retrying
     *  every 30s for as long as the user stays on it (moving
     *  to another channel stops it); a channel that never
     *  played, and non-live media, stop after the five and
     *  show what happened, with nothing marked against it.
     *  Every ladder restart counts (form, UA, decoder, safe
     *  mode, stall, no-picture, silent, error, preview);
     *  Media3 internal load retries are off so none are
     *  hidden. Healthy playback / manual switch / manual
     *  Retry resets the count. */
    static final int MAX_RECONNECTS = 5;

    /** Backoff before retry n: 2/4/8/16/30s, then 30s. */
    static long reconnectDelayMs(int attempt, long jitterSeed) {
        long[] steps = {2000, 4000, 8000, 16000, 30000};
        int i = attempt < 1 ? 0 : Math.min(attempt - 1, steps.length - 1);
        return steps[i];
    }

    /** Worked-before live channel: retry without a cap. */
    static boolean retryForever(boolean live, boolean quran,
            boolean workedBefore) {
        return live && !quran && workedBefore;
    }

    /** Status shown while an automatic retry is still in
     *  progress. The failure cause stays in Info/Error log;
     *  on screen it read as a final error on channels that
     *  then played (Ahmed 2026-12-26). Error text is shown
     *  only when the retry budget is spent (dead). */
    static String retryStatus(boolean readyOnce) {
        return retryStatus(readyOnce, 0, false);
    }

    /** Status line names the try: "try 3 of 5", or plain
     *  "try 7" when a worked-before channel retries on. */
    static String retryStatus(boolean readyOnce, int tryNumber,
            boolean forever) {
        String base = readyOnce || tryNumber > 0
                ? "Reconnecting\u2026" : "Loading\u2026";
        if (tryNumber <= 0) return base;
        return base + " try " + tryNumber
                + (forever ? "" : " of " + MAX_RECONNECTS);
    }

    static boolean shouldReconnect(int reconnects, boolean userPaused,
            boolean gaveUp) {
        return shouldReconnect(reconnects, userPaused, gaveUp, false);
    }

    /** Error-log entry due: every failure inside the five,
     *  then every tenth forever-retry (log is capped, but
     *  rewriting it every 30s forever is waste). */
    static boolean retryLogDue(int retriesUsed, boolean forever) {
        return !forever || retriesUsed < MAX_RECONNECTS
                || retriesUsed % 10 == 0;
    }

    /** Repetitive trace events (attempt / ladder error):
     *  every try inside the five, then every tenth
     *  forever-retry, same throttle as the error log or
     *  the 40-event ring evicts the origin events. */
    static boolean retryTraceDue(int retriesUsed,
            boolean forever) {
        return !forever || retriesUsed <= MAX_RECONNECTS
                || retriesUsed % 10 == 0;
    }

    /** Final dead log: once. The ladder already logged
     *  this failure; exhausted() must not log it again. */
    static boolean finalLogDue(boolean alreadyLogged,
            boolean gaveUp) {
        return !alreadyLogged && !gaveUp;
    }

    /** Worked-before is earned ONLY by a valid rendered
     *  frame (or genuine audio-only) PLUS sustained
     *  healthy advancing proof. Ready, first frame,
     *  green/unknown verdict, measured size and
     *  needs-engine marks earn nothing. */
    static boolean workedEarned(boolean validPictureOrAudio,
            boolean sustainedHealthy) {
        return validPictureOrAudio && sustainedHealthy;
    }

    /** Migration proof from before the worked flag: only
     *  learning written after sustained healthy proof
     *  counts (hang material, software video decoder).
     *  Per-item UA/form were learned at first frame,
     *  quality at measured size, needs at candidate/dead:
     *  none of those proves the item ever played. */
    static boolean workedMigrationProof(boolean learnedMaterial,
            boolean learnedVideoSw) {
        return learnedMaterial || learnedVideoSw;
    }

    /** Fatal identical-build failure stops even a
     *  worked-before forever channel: retrying the same
     *  build that threw an Error / cannot parse the
     *  manifest form can never play. Switch line instead,
     *  never an automatic switch. */
    static boolean fatalStops(boolean fatal, boolean forever) {
        return fatal;
    }

    /** Dead wording truthful about tries spent: a fatal
     *  stop on try 0/1 must not claim five retries. */
    static String deadRetryText(boolean fatal,
            int retriesUsed) {
        return fatal || retriesUsed < MAX_RECONNECTS
                ? "could not start"
                : "failed after " + MAX_RECONNECTS + " retries";
    }

    /** Remaining backoff carried across Back / browse /
     *  background: full remainder, never capped, never
     *  restarted immediate while time remains. */
    static long remainingRetryMs(long deadlineMs, long nowMs) {
        return deadlineMs <= 0 ? 0
                : Math.max(0, deadlineMs - nowMs);
    }

    /** Restore delay: the settle debounce or the full
     *  remaining backoff, whichever is longer. No cap:
     *  capping at 10s restarted a 30s wait early. */
    static long restoreRetryDelayMs(long remainingMs,
            long debounceMs) {
        return Math.max(Math.max(0, remainingMs),
                Math.max(0, debounceMs));
    }

    /** Preview identity worth retaining across browse /
     *  stop / background: any spent retry, pending
     *  backoff, dead or fatal state. Dropping it granted
     *  a fresh budget on return. */
    static boolean retainPreviewState(boolean retryPending,
            boolean dead, boolean fatal, int retriesUsed) {
        return retryPending || dead || fatal
                || retriesUsed > 0;
    }

    static boolean shouldReconnect(int reconnects, boolean userPaused,
            boolean gaveUp, boolean forever) {
        return !userPaused && !gaveUp
                && (forever || reconnects < MAX_RECONNECTS);
    }

    /** HTTP auth/limit refusals (401/403/429/511): form flip is
     *  wasted, UA rotation + waiting for the connection slot to
     *  release is the real try. 404 keeps form-first. */
    static boolean httpAuthOrLimit(int code) {
        return code == 401 || code == 403 || code == 429
                || code == 511;
    }

    /** Repeated auth refusal after a UA rotation is a
     *  proven-bad FORM, not a bad name (Ahmed photo
     *  v217: HLS 403 on Smarters/Exo/Mozilla UAs, TS
     *  never tried, pinned HLS blocked escape).
     *  First refusal rotates UA; second escapes form. */
    static boolean authFormEscape(int code,
            int uaRotations) {
        return authFormEscape(code, uaRotations, true);
    }

    /** HLS 403 long start (Ahmed v222: 12.1s, two
     *  403s on pinned HLS before TS tried): first
     *  403 rotated UA and retried the same never-
     *  rendered form. A form that never rendered
     *  this session escapes immediately; UA-first
     *  only for a proven rendered form. */
    static boolean authFormEscape(int code,
            int uaRotations, boolean provenRendered) {
        return httpAuthOrLimit(code)
                && (uaRotations >= 1 || !provenRendered);
    }

    /** Remux Transform decision: AC3/EAC3/DTS/MP2
     *  (TS types 0x81/0x87/0x8a/0x03/0x04) must decode
     *  to AAC when Transform is on and a platform
     *  decoder exists; passing original into TS left
     *  MediaPlayer audio 0 (MKV no sound v207-v212).
     *  AAC (0x0f) passes; unknown type 0 generic. */
    static boolean remuxTransformAudio(boolean transform,
            int audioType, boolean decoderHere) {
        return decoderHere && (audioType == 0
                || (transform && audioType != 0x0f));
    }

    /** Retry delay is EXACTLY the 2/4/8/16/30s schedule
     *  (Ahmed 2026-12-30), auth/limit and Built-in alike:
     *  the old 3s slot-release floor broke the exact 2s
     *  first wait. The player is stopped during backoff,
     *  so the slot still gets the full wait to release. */
    static long retryDelayMs(int httpCode, int attempt,
            long jitterSeed) {
        return reconnectDelayMs(attempt, jitterSeed);
    }

    /** Built-in pre-ready: same exact schedule, no extra
     *  slot-release floor (see above). Signature kept so
     *  both surfaces share one delay decision. */
    static long retryDelayMs(int httpCode, int attempt,
            long jitterSeed, boolean builtInPreReady) {
        return retryDelayMs(httpCode, attempt, jitterSeed);
    }

    // Built-in live pre-ready form x UA combo (Ahmed
    // 2026-12-26: Built-in dead, Media3 works, back to
    // Built-in works). Built-in never sees the HTTP code,
    // so the auth-first UA rotation never fired for it:
    // attempts ran start-form/UA, alt-form/UA, alt-form/
    // UA+1, alt-form/UA+2 -- start-form with a new UA was
    // NEVER tried. Media3 saw the 403, rotated UA on the
    // start form, learned it, and switch-back inherited
    // the learned UA. Cover the 2x2 inside the same 3
    // retries: alt form, start form + next UA, alt form
    // + that UA. No extra attempt, no engine switch.
    static final int COMBO_NONE = 0, COMBO_ALT_FORM = 1,
            COMBO_START_NEXT_UA = 2, COMBO_ALT_SAME_UA = 3;

    static int builtInComboAction(int retriesUsed,
            boolean hasAltForm, boolean uaRotated) {
        if (retriesUsed == 0)
            return hasAltForm ? COMBO_ALT_FORM : COMBO_NONE;
        if (retriesUsed == 1)
            return hasAltForm && !uaRotated
                    ? COMBO_START_NEXT_UA : COMBO_NONE;
        if (retriesUsed == 2)
            return hasAltForm && uaRotated
                    ? COMBO_ALT_SAME_UA : COMBO_NONE;
        return COMBO_NONE;
    }

    /** Transient failures must not mark a channel dead. */
    static boolean isTransientWhy(String why) {
        if (why == null) return true;
        String w = why.toLowerCase(java.util.Locale.US);
        return w.contains("network") || w.contains("timed out")
                || w.contains("timeout") || w.contains("connection")
                || w.contains("stall") || w.contains("ended")
                || w.contains("behind the live window")
                || w.contains("unreachable") || w.contains("reset")
                || w.contains("eof") || w.contains("http error");
    }

    /** Persist a dead mark only for stream-side failures after
     *  the 3 retries: never transient network, and never player
     *  faults (silent/unsupported/internal) a manual player
     *  switch may fix. The dead/error message shows either way. */
    static boolean shouldMarkDead(String why) {
        // Dead detection disabled (Ahmed 2026-12-30).
        return false;
    }

    /** Position to resume after a drop: VOD/Quran keep position,
     *  live/radio rejoin at the live edge (0). */
    /** Auto resume (Ahmed 2026-12-16: series/movies resume
     *  automatically, no prompt): stored point wins unless it
     *  is inside the 10 s save floor or the last minute
     *  (finished in all but name — replaying the credits /
     *  auto-nexting instantly is never the intent). Live
     *  never resumes. Duration 0 = unknown, point kept. */
    /** Longest believable VOD/Quran/catch-up length. Vendor
     *  MediaPlayer on an MKV it cannot parse reported
     *  position = duration = 92:28:44 (Ahmed photo
     *  2026-12-17, 4K movie dead on Built-in): storing that
     *  marked the movie watched, wiped its Continue point,
     *  and a one-tap switch to Media3 would initial-seek
     *  92 hours in and end instantly. Anything past a day
     *  is a broken timestamp, never a movie/episode/surah. */
    static final long MAX_VOD_MS = 24L * 3600_000L;

    /** Duration to trust/display/store: 0 = unknown/absurd. */
    static long saneDurationMs(long durMs, boolean live) {
        if (durMs <= 0) return 0;
        return !live && durMs > MAX_VOD_MS ? 0 : durMs;
    }

    /** Position to trust/display/seek: absurd VOD positions
     *  read as 0 (start), never as a seek target. */
    static long sanePositionMs(long posMs, long durMs,
            boolean live) {
        if (posMs <= 0) return 0;
        if (live) return posMs;
        if (posMs > MAX_VOD_MS) return 0;
        long dur = saneDurationMs(durMs, false);
        return dur > 0 && posMs > dur ? dur : posMs;
    }

    /** Resume/seek point for a player switch or reopen:
     *  absurd, or inside the last minute of a known
     *  duration (finished), starts from 0 instead of
     *  initial-seeking to the end and ending at once. */
    static long resumeSeekMs(long posMs, long durMs) {
        long pos = sanePositionMs(posMs, durMs, false);
        long dur = saneDurationMs(durMs, false);
        if (pos <= 0) return 0;
        if (dur > 0 && pos >= dur - 60_000) return 0;
        return pos;
    }

    static long autoResumeMs(boolean live, long resumeMs,
            long durMs) {
        if (live || resumeMs <= 10_000) return 0;
        return resumeSeekMs(resumeMs, durMs);
    }

    /** Resume initial position actually landed. An unseekable
     *  form (TS/LATM movie form, cue-less container) ignores
     *  the initial position and READY reports ~0:03 for a
     *  12:28 resume (Ahmed 2026-12-17, Continue starts 0:03,
     *  buffer 0 while loading). Clearing pendingSeek there
     *  lost the resume, and the periodic save then overwrote
     *  the stored point with the early position. Landing =
     *  within 5 s below the target (sync-frame tolerance is
     *  2 s) or anywhere past it. */
    static boolean resumeLanded(long posMs, long targetMs) {
        return targetMs <= 0 || posMs >= targetMs - 5_000;
    }

    /** While a resume target has not landed, an early
     *  position must never overwrite the stored point.
     *  A user seek clears the guard (intentional restart). */
    static boolean resumeSaveBlocked(long posMs, long guardMs) {
        // Until landed (within 5 s): a 0:45 resume landing at
        // 0:03, or 1:30 landing at 0:35, was saved over the
        // stored point under the old 60 s window. An explicit
        // user seek clears the guard first, so this never
        // blocks an intentional restart.
        return guardMs > 0 && !resumeLanded(posMs, guardMs);
    }

    /** Restart position for manual Retry / player switch /
     *  list type / decoder / network revive: queued target,
     *  else live position, else the stored resume. After
     *  dead the player reports 0 and pending is cleared, so
     *  without the stored point every such restart began
     *  the movie from 0:00. */
    static long restartResumeMs(long pendingMs, long currentMs,
            long storedAutoMs) {
        if (pendingMs > 0) return pendingMs;
        if (currentMs > 0) return currentMs;
        return Math.max(0, storedAutoMs);
    }

    /** Encoded passthrough (AC3/EAC3/DTS/DTS-HD) claimed
     *  only when direct playback is verified. HDMI
     *  advertisement alone lied: TV reported EAC3, sink
     *  opened the encoded track, 4K EAC3 played silent
     *  (Ahmed 2026-12-17) and the PCM tap cannot see
     *  encoded silence. The same lie is possible for
     *  AC3/DTS, so they get the same gate, not the bare
     *  HDMI claim. API 33+ AudioManager
     *  getDirectPlaybackSupport is the proof (the method
     *  arrived in API 33, not 29: guarding at 29 threw
     *  NoSuchMethodError on API 29-32 boxes, killed the
     *  audio sink build, and the movie fell to the plain
     *  player with "audio codec unsupported", Ahmed
     *  2026-12-17); below that, or unverified, the codec
     *  decodes to PCM stereo (FFmpeg), which sounds. */
    static boolean passthroughClaimed(boolean deviceReports,
            int sdkInt, int directSupport) {
        return deviceReports && sdkInt >= 33 && directSupport != 0;
    }

    static boolean eac3PassthroughClaimed(boolean deviceReports,
            int sdkInt, int directSupport) {
        return passthroughClaimed(deviceReports, sdkInt,
                directSupport);
    }

    /** View.setOnContextClickListener arrived in API 23;
     *  minSdk is 21, so Ui.contextClick must not touch it
     *  on Android 5.0/5.1 (NoSuchMethodError on screen
     *  build). Right-click-as-Back simply does not exist
     *  there; Back key / long-press paths still work. */
    static boolean contextClickSupported(int sdkInt) {
        return sdkInt >= 23;
    }

    /** Server formats to store after an auth attempt.
     *  Successful auth is authoritative even when empty
     *  (panel dropped ts / now rtmp-only: stale formats
     *  must clear, not keep inventing forms). A failed
     *  auth proves nothing: stored formats stay. Db
     *  encodes "no successful auth" as a null Writer
     *  field and only overwrites on meta(); Api only
     *  calls meta() after a parsed user_info. */
    static String formatsAfterAuth(String stored,
            String authFormats, boolean authSucceeded) {
        if (!authSucceeded)
            return stored == null ? "" : stored;
        return normalizeServerFormats(authFormats);
    }

    /** May a successful play teach the SERVER-address
     *  format memory? That memory is byte-format truth
     *  (sniffed response), shared by every channel on the
     *  address. Built-in cannot sniff: its winning form
     *  is only an address the panel answered, and panels
     *  serve TS bytes on a .m3u8 address -- generalising
     *  it poisoned Auto for the whole server. Built-in
     *  success learns the ITEM only. Media3 success may
     *  fill an empty server memory, but never overwrite
     *  a different sniffed byte format. */
    static boolean learnServerFmtOnSuccess(String engine,
            String existingExt, String winningExt) {
        if (!ENGINE_EXOPLAYER2.equals(engine)) return false;
        if (winningExt == null || winningExt.isEmpty())
            return false;
        return existingExt == null || existingExt.isEmpty()
                || existingExt.equals(winningExt);
    }

    /** Series press (Ahmed 2026-12-16): play the last episode
     *  directly, no episode list. lastIdx = newest-history
     *  episode index, -1 = never watched (caller shows the
     *  list so a first episode can be chosen). A finished
     *  last episode continues at the next one; at the final
     *  episode it replays that episode from the start. */
    static int seriesDirectIndex(int lastIdx, boolean finished,
            int count) {
        if (lastIdx < 0 || count <= 0 || lastIdx >= count)
            return -1;
        if (finished && lastIdx + 1 < count) return lastIdx + 1;
        return lastIdx;
    }

    static long reconnectResumeMs(boolean live, long posMs,
            long pendingMs) {
        if (live) return 0;
        long p = pendingMs > 0 ? pendingMs : posMs;
        return sanePositionMs(p, 0, false);
    }

    // ---- automatic buffer policy (no manual setting) -----------------
    /** Live first frame after this much media, at ANY cushion size.
     *  80 ms is below one video frame interval at 25/30 fps plus audio;
     *  the renderer still needs a keyframe, so this is effectively
     *  "start on the first decodable picture" instead of waiting for
     *  a cushion. Server/segment/keyframe time is outside our control,
     *  which is why preview pre-warming + carry-over matters too. */
    // 80/50ms started on <1 GOP/segment: first frame, then an
    // instant rebuffer (the buffering Ahmed sees). 400/250ms is
    // still inside the <1s zap budget (network/keyframe dominate)
    // and holds enough media to keep playing while cushion fills.
    // 600/400/500: 400/250/250 started on so little media that
    // one jitter/segment gap emptied it straight into buffering
    // (Ahmed: some media still buffering). Still sub-second
    // first frame; the extra media is the jitter tolerance a
    // realtime TS source cannot grow later (it sends realtime,
    // so the initial burst IS the cushion).
    static final int LIVE_STARTUP_MS = 400;
    static final int PREVIEW_STARTUP_MS = 250;
    static final int VOD_STARTUP_MS = 350;
    static final int QURAN_STARTUP_MS = 300;
    /** Learned cushion bounds: enough to ride panel hiccups, capped so
     *  a weak box never holds minutes of 4K in RAM. This cap is
     *  for AUTO only: grow/shrink/network/quality/learned values
     *  never pass it, whatever manual size Ahmed picks. */
    static final int CUSHION_MIN_MS = 6000;
    static final int CUSHION_DEFAULT_MS = 12000;
    static final int CUSHION_MAX_MS = 30000;
    static final int PREVIEW_CUSHION_MS = 8000;
    /** Manual pick ceiling (Ahmed 2026-12-18, photo of a
     *  10-100s list: "Add more buffer range"). Only an
     *  explicit pick may go this far; the byte ceiling in
     *  targetBufferBytesFor still guards RAM, so a 100s pick
     *  on a high-bitrate stream stops loading at the byte
     *  cap instead of holding 100s of 4K in memory. */
    static final int MANUAL_BUFFER_MAX_MS = 100000;

    static int clampCushionMs(int ms) {
        return ms < CUSHION_MIN_MS ? CUSHION_MIN_MS
                : ms > CUSHION_MAX_MS ? CUSHION_MAX_MS : ms;
    }

    /** Manual-size clamp: same floor, wider ceiling. */
    static int clampManualBufferMs(int ms) {
        return ms < CUSHION_MIN_MS ? CUSHION_MIN_MS
                : ms > MANUAL_BUFFER_MAX_MS
                        ? MANUAL_BUFFER_MAX_MS : ms;
    }

    // Manual buffer size (Ahmed, player top bar): Auto keeps
    // the learned/quality cushion; a size fixes the cushion
    // ahead (startup threshold unchanged, so first frame stays
    // fast; VOD may bank up to 2x while the size is within
    // the Auto range, a bigger pick is exact). Stored
    // as ms, ""/0 = Auto. Range to 100s like his photo,
    // keeping the small sizes below it.
    static final int[] BUFFER_VALUES_MS = {
            0, 6000, 8000, 12000, 15000, 20000, 30000,
            40000, 50000, 60000, 80000, 100000};
    static final String[] BUFFER_LABELS = {
            "Auto", "6s", "8s", "12s", "15s", "20s", "30s",
            "40s", "50s", "60s", "80s", "100s"};

    /** Stored manual buffer ms; 0 = Auto (junk/negative too).
     *  Parsed raw, not via parseCushionMs: that clamps to the
     *  Auto ceiling and would cut a 100s pick back to 30s. */
    static int bufferSettingMs(String stored) {
        try {
            int v = Integer.parseInt(
                    stored == null ? "" : stored.trim());
            if (v <= 0) return 0;
            // Snap to a picker step: an imported non-step
            // value (45000) highlighted Auto in the picker
            // while label/effective cushion said 45s. One
            // value everywhere: picker, label, cushion.
            int c = clampManualBufferMs(v), best = BUFFER_VALUES_MS[1];
            for (int step : BUFFER_VALUES_MS)
                if (step > 0 && Math.abs(step - c)
                        < Math.abs(best - c)) best = step;
            return best;
        } catch (Exception e) { return 0; }
    }

    /** Manual size wins exactly; Auto uses the learned cushion. */
    static int effectiveCushionMs(int manualMs, int autoMs) {
        return manualMs > 0 ? clampManualBufferMs(manualMs)
                : clampCushionMs(autoMs);
    }

    /** Top-bar/settings label with the size actually in use. */
    static String bufferLabel(String stored, int currentMs) {
        int manual = bufferSettingMs(stored);
        int cur = clampManualBufferMs(currentMs) / 1000;
        return manual > 0 ? (manual / 1000) + "s"
                : "Auto " + cur + "s";
    }

    static int bufferIndex(String stored) {
        int manual = bufferSettingMs(stored);
        for (int i = 0; i < BUFFER_VALUES_MS.length; i++)
            if (BUFFER_VALUES_MS[i] == manual) return i;
        return 0;
    }

    // ---- quality tiers (Ahmed 2026-12-16: SD/HD/FHD/4K, fast
    // start, no buffering) ---------------------------------------
    // Cushion AHEAD by quality; startup stays ~0.4s live / 0.25s
    // VOD at every tier (cushion fills behind the picture, it
    // never delays the first frame). Higher quality = bigger
    // segments/bitrate spikes, so more seconds ahead to ride a
    // panel hiccup; SD needs less and a smaller cushion also
    // means the scene is less far behind live on TS.
    static final int CUSHION_SD_MS = 8000;
    static final int CUSHION_HD_MS = 12000;
    static final int CUSHION_FHD_MS = 15000;
    static final int CUSHION_4K_MS = 20000;

    /** Tier from real video height; 0 = unknown. */
    static int cushionForHeight(int heightPx) {
        if (heightPx <= 0) return 0;
        if (heightPx <= 576) return CUSHION_SD_MS;
        if (heightPx <= 720) return CUSHION_HD_MS;
        if (heightPx <= 1080) return CUSHION_FHD_MS;
        return CUSHION_4K_MS;
    }

    /** Tier from stream bitrate when height is unknown (some
     *  panels report no size); 0 = unknown. */
    static int cushionForBitrate(long bps) {
        if (bps <= 0) return 0;
        if (bps <= 2_500_000L) return CUSHION_SD_MS;
        if (bps <= 6_000_000L) return CUSHION_HD_MS;
        if (bps <= 12_000_000L) return CUSHION_FHD_MS;
        return CUSHION_4K_MS;
    }

    /** Tier seed from the channel/movie name (IPTV names carry
     *  SD/HD/FHD/4K); only a seed until real height/bitrate
     *  arrives. Order matters: FHD contains HD. 0 = unknown. */
    static int cushionForName(String name) {
        if (name == null) return 0;
        // Token tiers, same boundary rule as the suspect
        // tag: substring seeded "Al Mahdi" HD, "Thursday"
        // SD, "720 AM" radio HD, "24K" 4K.
        String n = upper(name);
        if (hasTagToken(n, "4K") || hasTagToken(n, "8K")
                || hasTagToken(n, "UHD")
                || hasTagToken(n, "ULTRAHD")
                || hasWordToken(n, "2160P")
                || hasWordToken(n, "2160I"))
            return CUSHION_4K_MS;
        if (hasTagToken(n, "FHD") || hasTagToken(n, "FULLHD")
                || hasWordToken(n, "1080P")
                || hasWordToken(n, "1080I"))
            return CUSHION_FHD_MS;
        if (hasTagToken(n, "HD") || hasWordToken(n, "720P")
                || hasWordToken(n, "720I"))
            return CUSHION_HD_MS;
        if (hasTagToken(n, "SD") || hasWordToken(n, "576P")
                || hasWordToken(n, "576I")
                || hasWordToken(n, "480P")
                || hasWordToken(n, "480I"))
            return CUSHION_SD_MS;
        return 0;
    }

    private static String upper(String s) {
        return s.toUpperCase(java.util.Locale.US);
    }

    /** Best tier known: real height > real bitrate > name. */
    static int qualityCushionMs(int heightPx, long bitrateBps,
            String name) {
        int t = cushionForHeight(heightPx);
        if (t > 0) return t;
        t = cushionForBitrate(bitrateBps);
        return t > 0 ? t : cushionForName(name);
    }

    /**
     * Apply a quality tier to the current cushion: the tier
     * is a FLOOR, never a shrink. The old snap-to-tier ran
     * at every ready/size callback with different tiers and
     * staircased a learned 24.8s cushion down 24.8 -> 20 ->
     * 15s in one open (Ahmed v0.9.184 photo), shrinking the
     * proxy byte cap under the existing ring and parking
     * the upstream reader (byte-cap full 10.1s) beside a
     * 4.1s rebuffer with 26.6s banked. Preview already
     * only grew to the tier; fullscreen now matches.
     * Smooth play over latency: a learned cushion is past
     * trouble evidence, not waste. Manual pick stays exact
     * (callers gate it), grownThisOpen kept for callers.
     */
    static int applyQualityCushion(int cushionMs, int tierMs,
            boolean grownThisOpen) {
        int c = clampCushionMs(cushionMs);
        if (tierMs <= 0) return c;
        return Math.max(c, clampCushionMs(tierMs));
    }

    /** Rebuffer cushion grow: only a thin/unknown bank is
     *  network evidence. Buffering with a full bank
     *  (26.6s ahead, v0.9.184 photo) is decoder/PTS-gap,
     *  growing cushion only adds latency/RAM and shrinks
     *  nothing. Unknown ahead (direct player) keeps the
     *  old grow lever. */
    static boolean rebufferCushionGrowAllowed(long aheadMs) {
        return aheadMs < 0 || aheadMs < 2000;
    }

    /** Proxy byte cap never shrinks under the ring that
     *  already exists: the RAM is already paid, shrinking
     *  only parks the upstream reader at the cap while
     *  the bank drains (byte-cap full 10.1s, v0.9.184).
     *  Cap ratchets down on later updates as ring drains. */
    static int builtinProxyCapFloor(int computedCap,
            long ringBytes) {
        return (int) Math.max(computedCap,
                Math.min(ringBytes, 64L * 1024 * 1024));
    }

    /** Legacy Small/Auto/Large (old manual setting / old learned level)
     *  only seeds the automatic cushion once; after that it is learned. */
    static int cushionForLegacyLevel(String level) {
        if ("Small".equals(level)) return 8000;
        if ("Large".equals(level)) return 30000;
        return CUSHION_DEFAULT_MS;
    }

    /** Initial cushion: exact channel wins, then account, then legacy. */
    static int initialCushionMs(int channelMs, int accountMs, String legacy) {
        if (channelMs > 0) return clampCushionMs(channelMs);
        if (accountMs > 0) return clampCushionMs(accountMs);
        return cushionForLegacyLevel(legacy);
    }

    /** Resume fast even with a huge cushion: threshold grows only
     *  gently with cushion and is capped at 1.5s. */
    static int rebufferMs(int cushionMs) {
        // Resume on 350-600ms and it drains straight back into
        // buffering. ~1.0-2.5s breaks the rebuffer loop; the
        // wait is one segment, not the whole cushion.
        // Resume on 1.0-2.5s and one slow segment drains it
        // straight back into buffering (loop). 2.0-4.0s: one
        // longer wait, then it stays playing.
        // /6 cap 5s (was /8 cap 2.5s): HLS now sits
        // cushion-deep, so the resume bank loads fast from
        // the window instead of waiting on publication;
        // resuming on 3.6s after a 4.8s rebuffer (photo)
        // drained straight back. Startup unchanged.
        int v = clampManualBufferMs(cushionMs) / 6;
        return v < 1200 ? 1200 : v > 5000 ? 5000 : v;
    }

    /** Smooth over fast resume (Ahmed: smooth play
     *  priority). Resuming on 1.2-2.5s after every
     *  rebuffer drains straight back into buffering when
     *  throughput is near bitrate: 10 short waits instead
     *  of one longer wait. Each repeat rebuffer this open
     *  raises the resume threshold 1s, capped at half the
     *  cushion / 6s, so playback restarts with a real
     *  bank behind it and stays smooth. First rebuffer
     *  and startup/zap thresholds unchanged; seek resume
     *  still bypasses this (seekResume). */
    static int rebufferResumeMs(int cushionMs, int rebuffers) {
        int base = rebufferMs(cushionMs);
        if (rebuffers <= 1) return base;
        int cap = Math.min(clampManualBufferMs(cushionMs) / 2,
                6000);
        return Math.min(cap, base + (rebuffers - 1) * 1000);
    }

    /**
     * LoadControl durations {minBufferMs, maxBufferMs,
     * bufferForPlaybackMs, bufferForPlaybackAfterRebufferMs} for a
     * learned cushion. min == max: steady drip refill behind the
     * picture, no fill-stop-refill burst loop.
     */
    static int[] adaptiveDurationsMs(int cushionMs, boolean live,
            boolean quran) {
        return adaptiveDurationsMs(cushionMs, live, quran,
                cushionMs > CUSHION_MAX_MS);
    }

    /** Manual pick is EXACT (label says "40s ahead"):
     *  max = pick, every section. Auto banks: VOD 2x to
     *  60s, Quran at least 30s. Mixing them made manual
     *  30s bank 60s while 40/50s banked less (v0.9.117). */
    static int[] adaptiveDurationsMs(int cushionMs, boolean live,
            boolean quran, boolean manual) {
        if (quran) {
            int c = manual ? clampManualBufferMs(cushionMs)
                    : clampCushionMs(cushionMs);
            return new int[]{c, manual ? c : Math.max(30000, c),
                    QURAN_STARTUP_MS, 1000};
        }
        if (live) {
            int c = clampManualBufferMs(cushionMs);
            return new int[]{c, c, LIVE_STARTUP_MS, rebufferMs(c)};
        }
        // VOD: min = quality tier ahead (SD 8 / HD 12 / FHD 15 /
        // 4K 20), max = 2x tier so a fast network banks more
        // ahead (SD 16 / HD 24 / FHD 30 / 4K 40), startup 0.25s,
        // resume after rebuffer 1.5s. No 12s floor: SD VOD must
        // be allowed its 8s tier. A manual pick past the Auto
        // range is exact (max = min): banking 2x of 100s would
        // blow the byte ceiling and min must never exceed max.
        int c = manual ? clampManualBufferMs(cushionMs)
                : clampCushionMs(cushionMs);
        int max = manual ? c : Math.min(60000, c * 2);
        return new int[]{c, max, VOD_STARTUP_MS, 1800};
    }

    /** Back-compat wrapper: level only seeds the cushion (see above). */
    static int[] bufferDurationsMs(String level, boolean live, boolean quran) {
        return adaptiveDurationsMs(cushionForLegacyLevel(level), live, quran);
    }

    /** Preview pane: fastest first frame, modest cushion (muted and
     *  replaced on the next focus move; carry-over keeps it playing). */
    static int[] previewBufferDurationsMs() {
        return previewBufferDurationsMs(PREVIEW_CUSHION_MS);
    }

    /** Preview on a known quality tier: same cushion ahead as
     *  fullscreen (preview carries into fullscreen, so a 4K
     *  preview on an 8s cushion only buffers on carry-over),
     *  startup still fast, resume 1500ms (800ms looped). */
    static int[] previewBufferDurationsMs(int cushionMs) {
        return previewBufferDurationsMs(cushionMs, 0);
    }

    /** Preview resume bank grows with repeat rebuffers
     *  like fullscreen: fixed 1000ms resumed on a 1s
     *  bank, drained, rebuffered forever while the
     *  cushion label grew. */
    static int[] previewBufferDurationsMs(int cushionMs,
            int rebuffers) {
        int c = clampManualBufferMs(cushionMs);
        return new int[]{c, c, PREVIEW_STARTUP_MS,
                rebufferResumeMs(c, Math.max(1, rebuffers))};
    }

    // ---- cushion adaptation (grow on trouble, shrink on clean) -------
    /** A stall/rebuffer means the cushion was too small for this
     *  channel/network right now: grow hard, applied in place (the
     *  mutable load control needs no player rebuild/restart). */
    /** Decoder-bound freeze (ahead banked, picture
     *  stuck) must not grow/persist cushion: banked
     *  30s on IJK SW added latency/RAM, decode was
     *  the fault. Grow only network-bound. */
    static boolean cushionGrowAllowed(long aheadMs) {
        return aheadMs >= 0 && aheadMs < 2000;
    }

    static int growCushionOnStall(int cushionMs) {
        return clampCushionMs((int) (clampCushionMs(cushionMs) * 1.5) + 2000);
    }

    /** Grow the moment a rebuffer STARTS, not only when it ends:
     *  growing on exit meant the loader stopped at the old
     *  cushion during the whole episode and resumed with the
     *  same too-small cushion that just failed. Exit adds a
     *  second grow only for a long episode. */
    static int growCushionOnRebufferEntry(int cushionMs) {
        return clampCushionMs((int) (clampCushionMs(cushionMs) * 1.25) + 1000);
    }

    /** An ordinary rebuffer episode grows gentler than a hard stall. */
    static int growCushionOnRebuffer(int cushionMs, long rebufferDurationMs) {
        int c = clampCushionMs(cushionMs);
        double f = rebufferDurationMs > 3000 ? 1.5 : 1.25;
        return clampCushionMs((int) (c * f) + 1000);
    }

    /**
     * Clean playback shrinks the cushion back toward the floor (less
     * latency/memory, faster zap memory pressure), but only after a
     * long clean stretch AND with plenty actually buffered ahead —
     * never shrink a channel that is only just keeping up.
     */
    static int shrinkCushionOnClean(int cushionMs, long cleanMs,
            long bufferedAheadMs) {
        return shrinkCushionOnClean(cushionMs, cleanMs,
                bufferedAheadMs, CUSHION_MIN_MS);
    }

    /** Clean shrink never goes below the quality tier floor:
     *  a clean minute must not talk a 4K channel down to an SD
     *  cushion and reintroduce buffering. */
    static int shrinkCushionOnClean(int cushionMs, long cleanMs,
            long bufferedAheadMs, int floorMs) {
        int c = clampCushionMs(cushionMs);
        int floor = floorMs > 0 ? clampCushionMs(floorMs)
                : CUSHION_MIN_MS;
        if (c <= floor) return c;
        if (cleanMs < 60000 || bufferedAheadMs < c * 3L / 4) return c;
        return Math.max(floor, clampCushionMs((int) (c * 0.9)));
    }

    /**
     * Network headroom: bandwidth estimate vs stream bitrate.
     * Ratio < 1.2 = network barely feeds the stream -> bigger cushion.
     * Ratio > 3 = plenty of headroom -> may shrink a little.
     * Unknown bitrate/bandwidth (<=0) changes nothing.
     */
    static int adjustCushionForNetwork(int cushionMs, long bandwidthBps,
            long streamBitrateBps) {
        return adjustCushionForNetwork(cushionMs, bandwidthBps,
                streamBitrateBps, CUSHION_MIN_MS);
    }

    static int adjustCushionForNetwork(int cushionMs, long bandwidthBps,
            long streamBitrateBps, int floorMs) {
        int c = clampCushionMs(cushionMs);
        int floor = floorMs > 0 ? clampCushionMs(floorMs)
                : CUSHION_MIN_MS;
        if (bandwidthBps <= 0 || streamBitrateBps <= 0) return c;
        double ratio = (double) bandwidthBps / (double) streamBitrateBps;
        // Gentle: this runs repeatedly, 1.4x every tick pinned
        // every channel at max cushion (latency + RAM) in ~30s.
        // Headroom shrink stops at the quality tier floor.
        if (ratio < 1.2) return clampCushionMs((int) Math.round(c * 1.15) + 1000);
        if (ratio > 3.0)
            return Math.max(floor,
                    clampCushionMs((int) Math.round(c * 0.95)));
        return c;
    }

    /** Slow first frame must not raise the startup threshold (that
     *  would make the next zap slower); it only hints the network/
     *  server is slow, so keep a somewhat larger cushion behind. */
    static int cushionAfterStart(int cushionMs, long firstFrameMs) {
        int c = clampCushionMs(cushionMs);
        if (firstFrameMs > 1000) return clampCushionMs((int) (c * 1.2) + 1000);
        return c;
    }

    /** Account-level learned value moves by EMA so one bad channel
     *  does not instantly poison every other channel on the account. */
    static int emaCushionMs(int oldMs, int newMs) {
        if (oldMs <= 0) return clampCushionMs(newMs);
        return clampCushionMs((oldMs * 3 + clampCushionMs(newMs)) / 4);
    }

    /** Parse a stored cushion; 0 = nothing learned. */
    static int parseCushionMs(String raw) {
        try {
            int v = Integer.parseInt(raw == null ? "" : raw.trim());
            return v > 0 ? clampCushionMs(v) : 0;
        } catch (Exception e) { return 0; }
    }

    /**
     * Byte ceiling guard (memory), derived from cushion x bitrate.
     * Time thresholds win for starting; bytes only stop loading far
     * ahead on very high bitrate. Unknown bitrate assumes 8 Mb/s live.
     */
    static int targetBufferBytesFor(int cushionMs, long streamBitrateBps,
            boolean live) {
        return targetBufferBytesFor(cushionMs, streamBitrateBps, live, false);
    }

    static int targetBufferBytesFor(int cushionMs, long streamBitrateBps,
            boolean live, boolean quran) {
        return targetBufferBytesFor(cushionMs, streamBitrateBps,
                live, quran, cushionMs > CUSHION_MAX_MS);
    }

    static int targetBufferBytesFor(int cushionMs, long streamBitrateBps,
            boolean live, boolean quran, boolean manual) {
        if (quran) return 8 * 1024 * 1024; // audio: 100s is ~2MB
        // Unknown bitrate: assume the quality tier's bitrate,
        // not a flat 8 Mb/s. Flat 8 starved FHD/4K preview and
        // fullscreen (bitrate unknown at build): 4K 20s cushion
        // capped at 30MB = ~9s of real 25 Mb/s media, so the
        // cushion never filled and every hiccup buffered.
        // VOD max cushion is 2x tier; its old flat 48MB cap
        // stopped 4K VOD loading at ~15s of a 40s cushion.
        long bps = streamBitrateBps > 0 ? streamBitrateBps
                : assumedBitrateForCushionMs(cushionMs);
        // Manual range: a 100s pick sizes the byte target for
        // 100s (the heap max below still caps it, so high
        // bitrate stops at the cap, low bitrate reaches 100s).
        // VOD mirrors adaptiveDurationsMs: 2x bank only within
        // the Auto range, a bigger pick is exact.
        long cm = clampManualBufferMs(cushionMs);
        // Mirror durations: manual exact, Auto VOD banks 2x.
        long cushion = live || manual ? cm
                : Math.min(60000, clampCushionMs(cushionMs) * 2L);
        // 1.5x headroom: at 1.25x the cap stopped loading well
        // before the cushion on high-bitrate channels, so the
        // cushion never actually filled (stop/start loading).
        long bytes = cushion / 1000L * bps / 8 * 3 / 2;
        long heap = Runtime.getRuntime().maxMemory();
        long min = live ? 12L * 1024 * 1024 : 48L * 1024 * 1024;
        long max = heap <= 128L * 1024 * 1024
                ? 64L * 1024 * 1024 : 96L * 1024 * 1024;
        return (int) (bytes < min ? min : bytes > max ? max : bytes);
    }

    /** Bitrate a cushion tier implies, for byte-cap sizing
     *  before the real bitrate is known (SD/HD/FHD/4K tiers). */
    static long assumedBitrateForCushionMs(int cushionMs) {
        int c = clampManualBufferMs(cushionMs);
        if (c <= CUSHION_SD_MS) return 2_500_000L;
        if (c <= CUSHION_HD_MS) return 6_000_000L;
        // Cap at FHD: cushion 30s seeded 25Mbps,
        // understating ahead 2-3x on a normal FHD
        // channel and distorting every proxy gate
        // until PTS measurement lands. A real 4K
        // stream replaces the seed within ~1s.
        return 12_000_000L;
    }

    /** ABR cap by the smaller display side: a 2467x1280 phone
     *  is a 1080p screen in landscape, picking 4K variants only
     *  buffers. 0 = no cap (real 4K TV). Single-rendition IPTV
     *  is unaffected (nothing to select down to). */
    static int videoCapHeight(int widthPx, int heightPx) {
        int m = Math.min(widthPx, heightPx);
        if (m <= 0) return 0;
        if (m <= 720) return 720;
        if (m <= 1440) return 1080; // incl. 1280-high phones
        return 0;
    }

    /** ABR cap from the PHYSICAL display, not the UI plane.
     *  Ahmed's box: UI metrics 1280x720, HDMI AUTO 1080p60,
     *  TV/box 4K. Capping by metrics pinned every Media3
     *  HLS/DASH variant choice to 720p on a 1080p (or 4K)
     *  connection, and a 4K variant could never be selected
     *  to trigger the covering-mode request. Largest
     *  supported physical mode wins when Android exposes
     *  it; metrics are only the fallback (old Android /
     *  no mode list). Single-rendition IPTV was unaffected
     *  either way; this is variant selection only. */
    static int videoCapHeightForDisplay(int uiW, int uiH,
            int maxPhysicalW, int maxPhysicalH) {
        if (maxPhysicalW > 0 && maxPhysicalH > 0)
            return videoCapHeight(maxPhysicalW, maxPhysicalH);
        return videoCapHeight(uiW, uiH);
    }

    /** Frozen-position stall limit: Built-in has NO buffer
     *  control (platform decides), so a hung connection is the
     *  only lever; 12s of buffering before reconnect was the
     *  complaint. Media3 rebuffering gets more patience (its
     *  resume threshold may still be filling). */
    static long stallLimitMs(boolean live, boolean buffering,
            boolean builtin) {
        if (!live) return 12000;
        if (builtin) return 8000;
        return buffering ? 10000 : 12000;
    }

    /** Back-compat byte guard by legacy level. */

    /**
     * Mutable-load-control decisions (pure, tested). Start as soon as
     * the tiny startup/rebuffer threshold is buffered; keep loading
     * until the cushion is full unless the byte ceiling is hit — but
     * always keep loading while below the amount needed to (re)start,
     * so the byte guard can never deadlock playback.
     */
    static boolean shouldStartPlaybackMs(long bufferedMs, boolean rebuffering,
            int startupMs, int rebufferThresholdMs) {
        return bufferedMs >= (rebuffering ? rebufferThresholdMs : startupMs);
    }

    /** After a user seek, resume at the startup threshold, not
     *  the rebuffer one: 2.5s of 4K is ~8MB before the picture
     *  moves, so the seek looked dead and got pressed again
     *  (restarting the load). The cushion keeps filling behind
     *  the picture; a genuine rebuffer after that still uses
     *  the full threshold and grows the cushion. */
    static boolean shouldStartPlaybackMs(long bufferedMs,
            boolean rebuffering, boolean seekResume,
            int startupMs, int rebufferThresholdMs) {
        return shouldStartPlaybackMs(bufferedMs,
                rebuffering && !seekResume,
                startupMs, rebufferThresholdMs);
    }

    static boolean shouldContinueLoadingMs(long bufferedMs, int cushionMs,
            long totalBytes, int byteCap, boolean rebuffering,
            int startupMs, int rebufferThresholdMs) {
        long need = rebuffering ? rebufferThresholdMs : startupMs;
        if (bufferedMs < need) return true;
        if (bufferedMs >= cushionMs) return false;
        // Half the cushion is guaranteed regardless of bytes:
        // allocator total includes back buffer + overhead, so
        // the byte cap alone stopped loading far below the
        // cushion on high-bitrate media (buffering loop).
        // Guarantee capped at half the Auto max (15s): with a
        // 100s manual pick, half would force 50s of 4K into
        // RAM past the byte ceiling. Past 15s the byte cap
        // governs, so low bitrate still reaches 100s and
        // high bitrate stops at the memory guard.
        if (bufferedMs < Math.min(cushionMs / 2,
                CUSHION_MAX_MS / 2)) return true;
        return totalBytes < byteCap;
    }

    /** HLS live edge: stay close (fast zap, low latency) but let
     *  Media3 widen within min/max for long-segment panels.
     *  {target,min,max} ms. */
    // Target = cushion (photo 2026-12-31: HLS cushion 28.3s,
    // target offset 4s, ahead ready 7.0s then 1.8/1.2/0.2s,
    // rebuffer 4.8s, net 28-35 Mb/s, held 2.7/96MB). Load
    // control and byte cap were never the limit: position sat
    // ~4-10s behind the edge, buffered almost to the edge,
    // and chunky segment publication drained the small bank
    // at 1.00x. A 30s cushion that can only bank 7s is a
    // label, not a cushion. Starting cushion-deep in the
    // window banks cushion ahead from segments already
    // published; startup threshold unchanged, first frame
    // still fast, scene cushion-old like TS cushion ahead.
    // Window shorter than target clamps in Media3 (bank =
    // window). NO live speed adjustment (was 0.95-1.05x):
    // holding the offset by time-stretching audio through
    // Sonic makes the audio clock wander and FHD judder.
    static int[] liveOffsetMs(int cushionMs) {
        int target = clampManualBufferMs(cushionMs);
        return new int[]{target, Math.max(1500, target / 2),
                target + 12000};
    }
    static int[] liveOffsetMs() {
        return liveOffsetMs(CUSHION_DEFAULT_MS);
    }
    /** Behind-live stale line scales with the designed
     *  offset: cushion-deep HLS is not an old scene. Drift
     *  (wall minus position) keeps the flat 12s line. */
    static long staleBehindThresholdMs(long cushionMs) {
        return Math.max(LIVE_STALE_BEHIND_MS,
                clampManualBufferMs((int) Math.min(
                        cushionMs, MANUAL_BUFFER_MAX_MS)) + 6000L);
    }
    static float liveMinSpeed() { return 1f; }
    static float liveMaxSpeed() { return 1f; }

    /** HLS source routing (Ahmed 2026-12-31: every Player
     *  test preset hangs Media3 renderer, Built-in works).
     *  DefaultMediaSourceFactory builds HlsMediaSource with
     *  chunkless preparation ON and timestamp-adjuster
     *  initialization timeout 0 = infinite: tracks are
     *  selected from the multivariant playlist before any
     *  segment is read, and a separate audio rendition can
     *  wait forever for the primary rendition's timestamp
     *  adjuster, so video renders, buffer banks, READY
     *  never arrives and position stays 0 in every preset
     *  (all presets share the source factory). Built-in
     *  reads segments first and rebases audio/video
     *  together. Ui.media3SourceFactory therefore routes
     *  HLS through HlsMediaSource.Factory with chunkless
     *  preparation OFF (segment-first, like Built-in) and
     *  a finite adjuster timeout, preview + fullscreen +
     *  plain/safe alike. Sniffed mime wins; address ext is
     *  the fallback for a manifest not sniffed yet. */
    static final long HLS_TIMESTAMP_ADJUSTER_TIMEOUT_MS = 3000;
    static boolean hlsSourceFor(String mimeType, String url) {
        if (mimeType != null && (mimeType.equals(
                "application/x-mpegURL")
                || mimeType.equals(
                        "application/vnd.apple.mpegurl")))
            return true;
        String ext = addressExt(url);
        return ".m3u8".equals(ext) || ".m3u".equals(ext);
    }

    /** Progressive TS extractor flags: ALLOW_NON_IDR only.
     *  DETECT_ACCESS_UNITS (our extra, every preset, preview
     *  + fullscreen + plain) re-splits H.264 access units by
     *  SPS/slice heuristics on panels whose AUDs are absent
     *  or wrong, which can shift/drop the first access
     *  units and leave audio/video timestamps apart: frame
     *  rendered, bank growing, renderer never ready, while
     *  Built-in's platform extractor plays the same TS.
     *  Stock Media3 HLS segment extraction uses flags 0;
     *  direct TS keeps non-IDR joining (fast zap) and drops
     *  the access-unit heuristic. Value mirrors
     *  DefaultTsPayloadReaderFactory
     *  .FLAG_ALLOW_NON_IDR_KEYFRAMES (1); Ui passes the
     *  named constant, this is the host-tested contract. */
    static int tsExtractorFlags() { return 1; }

    /** Track-prefs reapply gate: applyMedia3TrackPrefs ran
     *  on every adopt/hand-back and cleared audio/text
     *  overrides unconditionally, reselecting tracks on a
     *  preparing/playing carried player (audio renderer
     *  reset, timestamp re-join) even when nothing changed,
     *  and wiping a manual track pick. Reapply only when a
     *  desired value actually differs; clear an override
     *  only when its own language/disabled choice changed. */
    static boolean trackPrefsChanged(String curAudio,
            String curText, boolean curTextDisabled,
            boolean curTunneling, boolean curAdaptVideo,
            boolean curAdaptAudio, int curCapW, int curCapH,
            int curMaxChannels, String wantAudio,
            String wantText, boolean wantTextDisabled,
            boolean wantTunneling, int wantCapW, int wantCapH,
            int wantMaxChannels) {
        return !eq(curAudio, wantAudio)
                || !eq(curText, wantText)
                || curTextDisabled != wantTextDisabled
                || curTunneling != wantTunneling
                || !curAdaptVideo || !curAdaptAudio
                || curCapW != wantCapW || curCapH != wantCapH
                || curMaxChannels != wantMaxChannels;
    }
    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ---- old scene on return to a live channel (Ahmed
    // 2026-12-16: "browsing channels and go back to channel i
    // opened, it shows old scene not the current") ---------------
    // Root mechanism: nothing dropped the stale buffer on a
    // RETURN. Pause/background froze position and resume just
    // played the buffered old scene (Built-in TS and Media3 TS
    // have no live edge to seek to; Media3 HLS only catches up
    // at 1.05x from up to 12s behind). Re-selecting the same
    // channel in Channels did nothing. A preview left playing
    // while browsing (scroll/grid, no selection change) was
    // kept by the same-key guard however far behind it drifted.
    // Fix: on a return event, jump to the live edge: HLS
    // (dynamic window) seeks to the default live position on
    // the same player/connection; TS / Built-in restarts the
    // same engine (old connection closed first by reset/stop,
    // so still one connection, retry budget untouched).
    // Continuous watching is never jumped, and Movies/Series/
    // Quran VOD resume is never touched.
    static final int EDGE_NONE = 0, EDGE_SEEK = 1, EDGE_RESTART = 2;
    /** Paused/backgrounded longer than this = old scene. */
    static final long LIVE_PAUSE_EDGE_MS = 2000;
    /** Behind live (HLS live offset / TS buffered ahead) more
     *  than this on return = old scene. Above the HLS max
     *  offset (12s) so normal HLS lag never restarts. */
    static final long LIVE_STALE_BEHIND_MS = 12000;

    /**
     * Live-edge decision for a return event.
     * pausedMs: how long playback was paused/backgrounded (0 =
     * was playing). behindMs: ms behind live if known (HLS live
     * offset, TS buffered-ahead), else 0. dynamicWindow: HLS
     * live window that can seek to the edge. explicitReselect:
     * user picked the already-open channel again.
     */
    static int liveEdgeAction(boolean live, boolean quran,
            long pausedMs, long behindMs, boolean dynamicWindow,
            boolean explicitReselect) {
        return liveEdgeAction(live, quran, pausedMs, behindMs,
                dynamicWindow, explicitReselect, 0);
    }

    /** cushionCoverMs: media already banked ahead (manual
     *  buffer to 100s, FHD/4K tiers 15/20s). A pause the
     *  cushion covers resumes in place on the same player/
     *  connection; only a pause past the bank (and past the
     *  2s floor) is an old scene. behindMs is HLS live
     *  offset only -- TS buffered-ahead is the cushion,
     *  never behind-live. Explicit re-pick still jumps. */
    static int liveEdgeAction(boolean live, boolean quran,
            long pausedMs, long behindMs, boolean dynamicWindow,
            boolean explicitReselect, long cushionCoverMs) {
        if (!live || quran) return EDGE_NONE;
        boolean stale = explicitReselect
                || pausedMs > Math.max(LIVE_PAUSE_EDGE_MS,
                        cushionCoverMs)
                || behindMs > staleBehindThresholdMs(cushionCoverMs);
        if (!stale) return EDGE_NONE;
        return dynamicWindow ? EDGE_SEEK : EDGE_RESTART;
    }

    /**
     * Live-edge decision on preview -> fullscreen carry-over.
     * This is continuous watching, not a return from pause:
     * the quality cushion alone buffers 15-20s ahead on
     * FHD/4K (manual buffer up to 100s), so buffered-ahead
     * over the 12s stale line is the DESIGNED state, and
     * restarting for it opened a new connection (plus the
     * "catching up" message) on every such carry -- exactly
     * what Ahmed reported. Only an HLS live window far
     * behind may seek to the edge, on the same player and
     * connection; TS/Built-in carry untouched and the stall
     * watchdog still ladders a genuinely frozen stream.
     */
    static int adoptedLiveEdgeAction(boolean live, boolean quran,
            long behindMs, boolean dynamicWindow) {
        return adoptedLiveEdgeAction(live, quran, behindMs,
                dynamicWindow, 0);
    }
    static int adoptedLiveEdgeAction(boolean live, boolean quran,
            long behindMs, boolean dynamicWindow,
            long cushionMs) {
        if (!live || quran || !dynamicWindow) return EDGE_NONE;
        return behindMs > staleBehindThresholdMs(cushionMs)
                ? EDGE_SEEK : EDGE_NONE;
    }

    /** Old-scene drift during continuous watching is
     *  measured for Info/trace only. It must never seek or
     *  restart by itself: every rebuffer leaves drift at
     *  1.00x, so a drift edge seek threw the bank away,
     *  rebuffered, grew the cushion and drifted again,
     *  repeating the scene every cooldown cycle (Ahmed:
     *  repeated scene, drift edge seek every ~40s, cushion
     *  grows, rebuffer). Smooth play wins: keep playing
     *  the banked scene in preview and fullscreen. Only
     *  an explicit return event (pause/resume, re-pick,
     *  adopted carry) may jump to the live edge, through
     *  liveEdgeAction / adoptedLiveEdgeAction above. */
    static int liveDriftAction(boolean live, boolean quran,
            long driftMs, long behindMs,
            boolean dynamicWindow, boolean cooldownOk) {
        return EDGE_NONE;
    }
    static int liveDriftAction(boolean live, boolean quran,
            long driftMs, long behindMs,
            boolean dynamicWindow, boolean cooldownOk,
            long aheadMs, long cushionMs) {
        return EDGE_NONE;
    }

    /** Behind-live estimate for engines with no live offset
     *  (Built-in): wall time elapsed minus position advanced
     *  since a known-good point. Pauses/rebuffers inflate it,
     *  which is exactly the old-scene drift to detect. */
    static long staleBehindMs(long elapsedMs, long posAdvanceMs) {
        long d = elapsedMs - Math.max(0, posAdvanceMs);
        return d > 0 ? d : 0;
    }

    /** Same-origin Referer for stream requests: some CDNs
     *  403 without it and UA rotation can never fix that.
     *  "" for junk/non-http. Never carries credentials:
     *  scheme://host[:port]/ only (userinfo stripped,
     *  authority stops at the first / ? or # so a bare
     *  host?token address cannot leak the token). Scheme
     *  is case-insensitive and emitted lowercase; a
     *  space/control character or empty host is junk. */
    static String refererFor(String url) {
        if (url == null) return "";
        String u = url.trim();
        int p = u.indexOf("://");
        if (p <= 0) return "";
        String scheme = u.substring(0, p)
                .toLowerCase(java.util.Locale.US);
        if (!"http".equals(scheme) && !"https".equals(scheme))
            return "";
        int end = u.length();
        for (int k = p + 3; k < u.length(); k++) {
            char c = u.charAt(k);
            if (c == '/' || c == '?' || c == '#') { end = k; break; }
        }
        String host = u.substring(p + 3, end);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        if (host.isEmpty()) return "";
        for (int k = 0; k < host.length(); k++) {
            char c = host.charAt(k);
            if (c <= ' ' || c == 0x7f) return "";
        }
        return scheme + "://" + host + "/";
    }

    /** HTTP connect timeout: fail over to next form/engine sooner. */
    static int connectTimeoutMs(boolean live) {
        return connectTimeoutMs(live, false, false);
    }
    /** Quran audio hosts (mp3quran servers/CDN) are slower to answer
     *  than IPTV panels and there is no Built-in rescue for Quran
     *  (error -38/0), so give Media3 a real chance instead of
     *  timing out into a dead fallback. */
    static int connectTimeoutMs(boolean live, boolean quran) {
        return connectTimeoutMs(live, quran, false);
    }
    /** Catch-up/timeshift archive: one seekable .ts file,
     *  neither live (fail over fast) nor VOD (patient):
     *  panels answer the archive endpoint slower than live
     *  but a hung archive must not hold the ladder 10s. */
    static int connectTimeoutMs(boolean live, boolean quran,
            boolean catchup) {
        if (catchup) return 5000;
        if (quran) return 8000;
        // Live 5s (was 3.5s): Built-in/platform patience
        // on slow panels. Dead detection does NOT slow:
        // the start watchdog (6s first / 4s retries)
        // still caps every attempt and stops the player,
        // so a hung connect dies on the watchdog, not on
        // this timeout; 5s only lets a slow-but-alive
        // first connect finish inside the 6s window.
        return live ? 5000 : 10000;
    }

    /** HTTP read timeout: a silent segment should not hang 30 s. */
    static int readTimeoutMs(boolean live) {
        return readTimeoutMs(live, false, false);
    }
    static int readTimeoutMs(boolean live, boolean quran) {
        return readTimeoutMs(live, quran, false);
    }
    static int readTimeoutMs(boolean live, boolean quran,
            boolean catchup) {
        if (catchup) return 12000;
        if (quran) return 15000;
        // Live read 12s (was 8s): a slow segment after
        // ready gets platform-like patience instead of
        // an IO timeout into the ladder. Pre-ready the
        // 6s/4s start watchdog still bounds the attempt,
        // so dead detection is unchanged; post-ready the
        // stall watchdog (position frozen) still bounds
        // a truly hung read before 12s in most cases.
        return live ? 12000 : 20000;
    }

    // ---- engine choice: per type, manual only ------------------
    /** Quran is Media3 only (Built-in error -38/0). Other types
     *  use the stored per-type manual pick, else the default.
     *  Learned engines and Auto rescue are gone. */
    // ---- stream format: AUTOMATIC, no user control ----------
    // Ahmed 2026-12-18: "Do i need to have control for the
    // format / Or it's better that app handle automatically"
    // -> Fix, with all possible IPTV formats. The old List
    // type pick (TS/HLS/MPEG only/first, Settings + player
    // top bar + player menu) is gone; a stored pick from an
    // old version is ignored everywhere. The app chooses
    // from, in order: item memory, server-address byte
    // memory, the server's allowed_output_formats, the
    // address itself, then the proven fallback order, and
    // escapes to another form inside the same 3 retries
    // when a form is proven bad. Direct M3U links in any
    // format (HLS, TS, DASH .mpd, SmoothStreaming .ism,
    // RTSP, progressive MP4/MKV/AVI/FLV/MOV/WebM, audio)
    // play as given, never rewritten.
    static final String AUTO_FORMAT = "Auto";
    /** Form slots: TS, HLS, MPEG, DASH, Smooth, bare. */
    static final int FORM_COUNT = 6;

    /** Always Auto: format is automatic, not a setting. */
    static String listTypeLabel(String liveFormat) {
        return AUTO_FORMAT;
    }

    /** Form order for a list type. Live: preferred form
     *  first, then the other forms, bare (no extension) last.
     *  Movies/series: ORIGINAL container first ("" =
     *  .mkv/.mp4 as given), then the picked form and the
     *  others as retries only. The panel serves the file as
     *  given; invented .ts/.m3u8/.mpeg VOD forms mostly are
     *  not served or not parseable, so starting on them
     *  burned the retries before the playable container
     *  (Ahmed videos 2026-12-16: Built-in TS -> original ->
     *  HLS -> MPEG dead on an MKV movie, Media3 range/
     *  container failure on the invented form, then played
     *  the .mkv). List type still orders the VOD retry forms
     *  and fully controls live. "Only" normally retries the
     *  same form (nextStreamFmt is gated); indices past 0
     *  are the proven-bad-form rescue order (nextRescueFmt).
     *  A learned form that actually played still starts
     *  first for that item (Learn.learnedFmt). */
    /** Server-reported output formats (Xtream auth
     *  user_info.allowed_output_formats, e.g. ["m3u8","ts"]),
     *  normalised to a canonical csv ("ts,m3u8"). This is
     *  the ONLY list-type info the server gives: there is
     *  no per-channel form field (live rows carry no
     *  container_extension; movies/series do). Unknown /
     *  unusable (rtmp only, M3U, auth never ran) = "",
     *  which keeps the old invented-form order exactly. */
    static String normalizeServerFormats(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        // Fast path: Db/auth already store the canonical csv
        // ("ts,m3u8"). Every variant/retry call re-normalised
        // it (lowercase + regex split) several times per zap.
        switch (raw) {
            case "ts": case "m3u8": case "mpeg": case "mpd":
            case "rtmp": case "ts,m3u8": case "ts,mpeg":
            case "ts,mpd": case "ts,rtmp": case "m3u8,mpeg":
            case "m3u8,mpd": case "m3u8,rtmp": case "mpeg,mpd":
            case "ts,m3u8,mpeg": case "ts,m3u8,mpd":
            case "ts,m3u8,rtmp": case "ts,m3u8,mpeg,mpd":
            case "ts,m3u8,mpeg,rtmp":
            case "ts,m3u8,mpeg,mpd,rtmp":
                return raw;
            default: break;
        }
        String low = raw.toLowerCase(java.util.Locale.US);
        // Every format a panel / playlist can name. Aliases
        // fold to one token: mpegts=ts, hls=m3u8, mpg=mpeg,
        // dash=mpd, smoothstreaming=ism, m4v=mp4.
        String[] order = {"ts", "m3u8", "mpeg", "mpd", "rtmp",
                "flv", "mp4", "mkv", "avi", "mov", "webm",
                "mp3", "aac", "ogg", "flac", "wav", "ism"};
        boolean[] has = new boolean[order.length];
        for (String t : low.split("[^a-z0-9]+")) {
            String c = t.equals("mpegts") ? "ts"
                    : t.equals("hls") ? "m3u8"
                    : t.equals("mpg") ? "mpeg"
                    : t.equals("dash") ? "mpd"
                    : t.equals("smoothstreaming") ? "ism"
                    : t.equals("m4v") ? "mp4" : t;
            for (int i = 0; i < order.length; i++)
                if (order[i].equals(c)) { has[i] = true; break; }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < order.length; i++)
            if (has[i]) {
                if (sb.length() > 0) sb.append(',');
                sb.append(order[i]);
            }
        return sb.toString();
    }

    /** "TS, HLS" for Stream info; "" when server said nothing. */
    static String serverFormatsLabel(String allowed) {
        String n = normalizeServerFormats(allowed);
        if (n.isEmpty()) return "";
        // Token-wise: substring replaces corrupted mp4/mpeg
        // neighbours ("mpeg" inside nothing, "ts" inside
        // nothing canonical -- but keep it exact anyway).
        StringBuilder sb = new StringBuilder();
        for (String t : n.split(",")) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(t.equals("m3u8") ? "HLS"
                    : t.equals("mpd") ? "DASH"
                    : t.equals("ism") ? "SmoothStreaming"
                    : t.toUpperCase(java.util.Locale.US));
        }
        return sb.toString();
    }

    /** ext allowed by an ALREADY normalised csv ("" = unknown,
     *  old order). No re-normalise / concat per form. */
    private static boolean serverAllowsNorm(String n, String ext) {
        if (n.isEmpty()) return true; // unknown: old order
        if (ext.isEmpty()) return false; // live bare: not a format
        String want = ext.substring(1);
        int i = 0;
        while (i < n.length()) {
            int j = n.indexOf(',', i);
            if (j < 0) j = n.length();
            if (j - i == want.length()
                    && n.regionMatches(i, want, 0, want.length()))
                return true;
            i = j + 1;
        }
        return false;
    }

    /** ASCII case-insensitive suffix, no whole-URL lowercase
     *  copy (stream URLs carry credentials + tokens). */
    private static boolean endsWithIc(String s, String suffix) {
        int n = s.length(), m = suffix.length();
        return n >= m && s.regionMatches(true, n - m, suffix, 0, m);
    }

    private static boolean containsIc(String s, String needle) {
        int m = needle.length();
        for (int i = 0, max = s.length() - m; i <= max; i++)
            if (s.regionMatches(true, i, needle, 0, m)) return true;
        return false;
    }

    private static String[] liveFormExts(String liveFormat,
            boolean live) {
        return liveFormExts(liveFormat, live, "");
    }

    /** LIVE form order filtered by what THIS server says
     *  it serves. Picked list type still orders the forms,
     *  but a form the panel does not allow is never
     *  invented: MPEG on a ts/m3u8 panel burned a retry
     *  on bytes the panel answers -38/malformed to (and
     *  hangs Built-in), TS on an HLS-only panel likewise.
     *  Live bare (no ext) is dropped when formats are
     *  known: it is the same default stream again, not a
     *  new attempt. Movies/series are NOT filtered:
     *  allowed_output_formats is the panel's LIVE output
     *  list, VOD forms are per-item container_extension
     *  plus panel VOD serving, which the live list says
     *  nothing about. Filtering VOD by it removed the
     *  HLS rescue on a ts-only panel, so Built-in
     *  movies/series whose .mkv stagefright cannot parse
     *  had no form left and died (Ahmed 2026-12-17).
     *  Both players + preview share this. */
    private static String[] liveFormExts(String liveFormat,
            boolean live, String allowed) {
        if (!live) return FORMS_AUTO_VOD;
        String n = normalizeServerFormats(allowed);
        // Unknown formats (M3U, auth never ran): Auto order
        // with DASH as last rescue before bare. Built-in
        // rescue skips DASH, so Live default is unchanged;
        // Media3 gets the DASH chance inside the 3 retries,
        // and byte-sniffed DASH can jump straight to it.
        if (n.isEmpty()) return FORMS_AUTO_LIVE;
        // Server names no form we can invent over HTTP
        // (RTMP only, progressive only): still try the HTTP
        // forms -- allowed lists are not always enforced,
        // and they are the only chance on this connection.
        if (!serverAllowsNorm(n, ".ts")
                && !serverAllowsNorm(n, ".m3u8")
                && !serverAllowsNorm(n, ".mpeg")
                && !serverAllowsNorm(n, ".mpd")
                && !serverAllowsNorm(n, ".ism"))
            return FORMS_AUTO_LIVE;
        // Known: only forms this server says it serves, in
        // Auto order; bare dropped (same default stream).
        // Manifest-only panel (DASH/Smooth declared, no
        // TS/HLS/MPEG): TS+HLS ride as rescue tail, or a
        // malformed manifest had NO form to escape to and
        // Built-in (cannot parse either manifest) burned
        // its retries on it. Start form stays declared;
        // allowed lists are not always enforced.
        boolean manifestOnly = !serverAllowsNorm(n, ".ts")
                && !serverAllowsNorm(n, ".m3u8")
                && !serverAllowsNorm(n, ".mpeg");
        int count = 0;
        for (String ext : FORMS_AUTO_LIVE)
            if (serverAllowsNorm(n, ext)
                    || (manifestOnly && (".ts".equals(ext)
                            || ".m3u8".equals(ext)))) count++;
        if (count == FORMS_AUTO_LIVE.length)
            return FORMS_AUTO_LIVE;
        String[] out = new String[count];
        int i = 0;
        for (String ext : FORMS_AUTO_LIVE)
            if (serverAllowsNorm(n, ext)
                    || (manifestOnly && (".ts".equals(ext)
                            || ".m3u8".equals(ext))))
                out[i++] = ext;
        // Declared manifest first, rescue tail after: Auto
        // order puts TS/HLS before DASH/Smooth, which would
        // start a DASH-only panel on undeclared TS.
        if (manifestOnly) {
            java.util.Arrays.sort(out, (a, b) -> {
                boolean am = ".mpd".equals(a) || ".ism".equals(a);
                boolean bm = ".mpd".equals(b) || ".ism".equals(b);
                return am == bm ? 0 : am ? -1 : 1;
            });
        }
        return out;
    }

    // Shared, never mutated (internal only): allocating a
    // fresh order array on every variant/form call was zap
    // garbage on a weak box. Auto live order is the proven
    // TS, HLS, MPEG, bare with DASH before bare -- DASH is
    // only ever in the order when the server said mpd.
    private static final String[] FORMS_AUTO_LIVE =
            {".ts", ".m3u8", ".mpeg", ".mpd", ".ism", ""};
    // DASH/Smooth slots exist for an explicit Player
    // test pick; normal VOD rescue order stays
    // original/HLS/TS/MPEG (nextExoVodFmt /
    // nextBuiltInVodFmt name their forms, and the
    // generic rescue below caps VOD at the first four
    // unless the current form is a test DASH/Smooth).
    private static final String[] FORMS_AUTO_VOD =
            {"", ".ts", ".m3u8", ".mpeg", ".mpd", ".ism",
                    ".mp4", ".mkv"};
    private static final String[] STREAM_EXTS =
            {".m3u8", ".mpeg", ".mpg", ".ts", ".mpd", ".ism"};

    /** Extension token of form fmt in this list type's order
     *  ("" = bare live / original VOD container). Learned form
     *  is stored as this token, never as the raw index: the
     *  index meaning changes with the list type (live TS
     *  only 1 = HLS, MPEG first 1 = TS), so a learned index
     *  read back after Ahmed changed List type started the
     *  opposite form. */
    static String formExt(String format, int fmt, boolean live) {
        return formExt(format, fmt, live, "");
    }

    static String formExt(String format, int fmt, boolean live,
            String allowed) {
        String[] exts = liveFormExts(format, live, allowed);
        int i = fmt < 0 ? 0 : fmt >= exts.length ? exts.length - 1 : fmt;
        return exts[i];
    }

    /** Sniffed byte format -> form token that can rescue
     *  to it. MKV/MP4 bytes have no invented stream form:
     *  for movies/series they ARE the original container
     *  ("" token, fmt 0), so a .ts/.m3u8 rescue attempt
     *  whose bytes prove MKV/MP4 maps back to the
     *  original instead of fmtForExt returning -1 and
     *  the ladder walking on. Live has no original-
     *  container form to invent, so .mkv/.mp4 stay
     *  unmapped there (-1). .mpg is the .mpeg form. */
    static String rescueExtForSniff(String ext, boolean live) {
        if (ext == null) return "";
        if (".mpg".equals(ext)) return ".mpeg";
        if (!live && (".mkv".equals(ext) || ".mp4".equals(ext)
                || ".avi".equals(ext) || ".flv".equals(ext)
                || ".mov".equals(ext) || ".webm".equals(ext)
                || ".mp3".equals(ext) || ".aac".equals(ext)
                || ".ogg".equals(ext) || ".flac".equals(ext)
                || ".wav".equals(ext) || ".wmv".equals(ext)))
            return "";
        return ext;
    }

    /** Index of a learned/sniffed extension token in the
     *  CURRENT list type's order, or -1. */
    static int fmtForExt(String format, String ext, boolean live) {
        return fmtForExt(format, ext, live, "");
    }

    static int fmtForExt(String format, String ext, boolean live,
            String allowed) {
        if (ext == null) return -1;
        // Player test Bare (live) / Original (VOD) are
        // forced empty-extension forms, distinct from
        // Auto (no forced form): both map to the ""
        // slot, which the server filter drops for live
        // when allowed formats are known.
        // Family filter: Bare is live-only, Original is
        // VOD-only. A Settings union pick from the other
        // family must fall back, never force the empty
        // slot on the wrong family.
        if ("bare".equals(ext) && !live) return -1;
        if ("original".equals(ext) && live) return -1;
        if ("bare".equals(ext) || "original".equals(ext))
            ext = "";
        // Explicit MP4/MKV test tokens (no dot) are the
        // invented container slots; sniffed .mp4/.mkv
        // still rescue to VOD original below.
        String want = ("mp4".equals(ext)
                || "mkv".equals(ext)) && !live
                ? "." + ext : rescueExtForSniff(ext, live);
        String[] exts = liveFormExts(format, live, allowed);
        for (int i = 0; i < exts.length; i++)
            if (exts[i].equals(want)) return i;
        return -1;
    }

    /** Catch-up / timeshift address: a live channel archive,
     *  served as .ts. It plays with live=false (seek bar, no
     *  resume), but its form family is LIVE: the VOD order
     *  read the channel's learned live index as a different
     *  form (learned .mpeg = 2, VOD 2 = .m3u8 timeshift 404)
     *  and learning catch-up overwrote the live form. */
    static boolean isTimeshiftUrl(String url) {
        return url != null && containsIc(url, "/timeshift/");
    }

    /** Form family for a URL: live, or catch-up archive. */
    static boolean formLive(boolean live, String url) {
        return live || isTimeshiftUrl(url);
    }

    /** Live URL in the form the list-type setting asks for. */
    static String liveVariant(String url, String liveFormat, int fmt) {
        return streamVariant(url, liveFormat, fmt, true, "");
    }

    static String liveVariant(String url, String liveFormat, int fmt,
            String allowed) {
        return streamVariant(url, liveFormat, fmt, true, allowed);
    }

    /** URL in the form the one List type setting asks for,
     *  Live, Movies and Series alike (Ahmed 2026-12-16: use
     *  for all). fmt = index into the form order (0 = start
     *  form: preferred stream form live, ORIGINAL container
     *  .mkv/.mp4/... movies/series); the picked stream form
     *  is the first VOD retry form, never the start.
     *  Query string (panel token) is preserved.
     *  Where not applicable the URL is left as given:
     *  live with no known extension (direct M3U channel), and
     *  a direct movie/series file that is not an Xtream
     *  /movie/ or /series/ address and not already a stream
     *  form -- inventing .ts there would 404 a working file. */
    static String streamVariant(String url, String format,
            int fmt, boolean live) {
        return streamVariant(url, format, fmt, live, "");
    }

    static String streamVariant(String url, String format,
            int fmt, boolean live, String allowed) {
        if (url == null) return "";
        String base = url, query = "";
        int q = url.indexOf('?');
        if (q >= 0) { base = url.substring(0, q); query = url.substring(q); }
        String stem = null, origExt = "";
        for (String ext : STREAM_EXTS)
            if (endsWithIc(base, ext)) {
                stem = base.substring(0, base.length() - ext.length());
                origExt = ext;
                break;
            }
        if (stem == null) {
            if (live) {
                // Extensionless Xtream live address
                // (/live/user/pass/123): append the form, or
                // every variant is the same bare URL, Media3
                // hands a manifest to the progressive
                // extractor, and no escape exists. Direct
                // extensionless links (non-numeric tail)
                // stay exactly as given.
                int slash = base.lastIndexOf('/');
                String tail = slash >= 0
                        ? base.substring(slash + 1) : "";
                boolean numeric = tail.length() > 0;
                for (int k = 0; k < tail.length(); k++)
                    if (!Character.isDigit(tail.charAt(k)))
                        numeric = false;
                if (!numeric || !containsIc(base, "/live/"))
                    return url;
                stem = base;
            } else {
            int dot = base.lastIndexOf('.');
            int slash = base.lastIndexOf('/');
            boolean xtream = containsIc(base, "/movie/")
                    || containsIc(base, "/series/");
            if (!xtream) return url;
            if (dot > slash && dot > 0) {
                stem = base.substring(0, dot);
                origExt = base.substring(dot);
            } else stem = base;
            }
        }
        // Direct DASH link (M3U/CDN): play as given. Only a
        // panel that declared mpd gets invented .mpd forms;
        // rewriting a direct .mpd to .ts 404s a working link.
        String allowedNorm = normalizeServerFormats(allowed);
        if (live && (".mpd".equalsIgnoreCase(origExt)
                        || ".ism".equalsIgnoreCase(origExt))
                && (allowedNorm.isEmpty()
                        || !serverAllowsNorm(allowedNorm,
                                origExt.toLowerCase(
                                        java.util.Locale.US))))
            return url;
        String[] exts = liveFormExts(format, live, allowed);
        int i = fmt < 0 ? 0 : fmt >= exts.length ? exts.length - 1 : fmt;
        String ext = exts[i];
        // Catch-up archive is served as TS only: a learned
        // DASH live form must not invent timeshift .mpd.
        if ((".mpd".equals(ext) || ".ism".equals(ext))
                && isTimeshiftUrl(url))
            ext = ".ts";
        if (!live && ext.isEmpty()) ext = origExt;
        return stem + ext + query;
    }

    /** Carry mismatch for a forced test form: true only
     *  when the wanted form actually rewrites the item to
     *  a different URL than the carried preview is playing.
     *  A pick that cannot rewrite (timeshift DASH, direct
     *  undeclared manifest/file) must not release the carry
     *  and reconnect the identical URL. Bare/Original
     *  (wantEmptyForm) mismatches only a carried invented
     *  stream form, live or VOD. */
    static boolean testFormCarryMismatch(String rawUrl,
            String carriedUrl, String wantExt,
            boolean wantEmptyForm, boolean live,
            String allowed) {
        if (carriedUrl == null || carriedUrl.isEmpty())
            return false;
        if (wantEmptyForm) {
            String carriedExt = addressExt(carriedUrl);
            if (carriedExt.isEmpty()) return false;
            // Original VOD address as given (.mkv etc.)
            // is not an invented form.
            if (!live && carriedUrl.equals(rawUrl))
                return false;
            for (String e : STREAM_EXTS)
                if (e.equals(carriedExt)) return true;
            return false;
        }
        if (wantExt == null || wantExt.isEmpty())
            return false;
        int k = fmtForExt(AUTO_FORMAT, wantExt, live,
                allowed);
        if (k < 0) return false;
        String wantUrl = streamVariant(rawUrl, AUTO_FORMAT,
                k, live, allowed);
        return !wantUrl.equals(carriedUrl)
                && !wantUrl.equals(rawUrl);
    }

    /** Next untried form for any type (see nextLiveFmt).
     *  Normal retries: "only" means only, no form flip.
     *  Movies/series NEVER flip on a normal error: the
     *  original container is the form the panel serves, and
     *  cycling invented TS -> HLS -> MPEG on a network/
     *  timeout error burned the 3 retries on forms that
     *  answer manifest-malformed / -38 while the .mkv that
     *  played was never retried (Ahmed 2026-12-17, Doctor
     *  E08: Attempts 6, last error HLS #EXTM3U malformed,
     *  stream back on .mkv). VOD flips only when the
     *  current form is PROVEN bad (nextRescueFmt: container
     *  parsing, HTTP 404, manifest escape); list type then
     *  orders those rescue forms. Live flips as before. */
    static int nextStreamFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live) {
        return nextStreamFmt(url, format, currentFmt, tried, live, "");
    }

    static int nextStreamFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live,
            String allowed) {
        if (!live) {
            if (tried != null && currentFmt >= 0
                    && currentFmt < tried.length)
                tried[currentFmt] = true;
            return -1;
        }
        return nextRescueFmt(url, format, currentFmt, tried, live,
                allowed);
    }

    /** Next untried form when the current form is PROVEN bad
     *  (container parsing failure, Built-in -38 on a forced
     *  form, HTTP 404 on a forced form, malformed manifest):
     *  even an "only" list type escapes, in rescue order,
     *  inside the same exact 3 retries. Repeating a form the
     *  server demonstrably does not serve (series .ts) with a
     *  new player name cannot play; the original container
     *  can. Same engine, never an auto-switch. */
    static int nextRescueFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live) {
        return nextRescueFmt(url, format, currentFmt, tried, live, "");
    }

    static int nextRescueFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live,
            String allowed) {
        if (tried == null || tried.length == 0) return -1;
        if (currentFmt >= 0 && currentFmt < tried.length)
            tried[currentFmt] = true;
        String cur = streamVariant(url, format, currentFmt, live,
                allowed);
        int forms = Math.min(tried.length,
                liveFormExts(format, live, allowed).length);
        // Normal VOD rescue never invents DASH/Smooth;
        // those slots are Player-test-only. Escaping a
        // test DASH/Smooth may use every slot.
        if (!live && currentFmt < 4)
            forms = Math.min(forms, 4);
        for (int k = 0; k < forms; k++) {
            if (!tried[k]
                    && !streamVariant(url, format, k, live, allowed)
                            .equals(cur))
                return k;
            tried[k] = true; // identical URL: not a new attempt
        }
        return -1;
    }

    /** HLS manifest malformed: next UNTRIED non-HLS form,
     *  or -1 when every non-HLS form was already tried.
     *  The old revert picked fmt 0 even when fmt 0 was the
     *  form that had just failed and driven the ladder to
     *  HLS, so the last retry retested a proven-bad form
     *  instead of the untried MPEG form. Marks current +
     *  HLS + identical-URL forms tried. Shared preview +
     *  fullscreen. Caller falls back to fmt 0 (UA/reconnect
     *  on the preferred form) only when this returns -1. */
    static int nextNonHlsFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live) {
        return nextNonHlsFmt(url, format, currentFmt, tried, live, "");
    }

    static int nextNonHlsFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live,
            String allowed) {
        return nextNonManifestFmt(url, format, currentFmt,
                tried, live, allowed);
    }

    /** Manifest form proven malformed (HLS, DASH or
     *  SmoothStreaming): next UNTRIED non-manifest form.
     *  DASH/Smooth malformed used to keep the same form
     *  (only HLS had an escape) and burn the retries. */
    static int nextNonManifestFmt(String url, String format,
            int currentFmt, boolean[] tried, boolean live,
            String allowed) {
        if (tried == null || tried.length == 0) return -1;
        if (currentFmt >= 0 && currentFmt < tried.length)
            tried[currentFmt] = true;
        String cur = streamVariant(url, format, currentFmt, live,
                allowed);
        int forms = Math.min(tried.length,
                liveFormExts(format, live, allowed).length);
        if (!live && currentFmt < 4)
            forms = Math.min(forms, 4);
        for (int k = 0; k < forms; k++) {
            String v = streamVariant(url, format, k, live, allowed);
            String base = v;
            int q = base.indexOf('?');
            if (q >= 0) base = base.substring(0, q);
            if (isManifestExt(addressExt(base))
                    || v.equals(cur)) {
                tried[k] = true;
                continue;
            }
            if (!tried[k]) return k;
        }
        return -1;
    }

    static boolean isManifestExt(String ext) {
        return ".m3u8".equals(ext) || ".mpd".equals(ext)
                || ".ism".equals(ext);
    }

    /** Direct DASH/Smooth link Built-in can never parse
     *  (no variant exists to escape to): switch line at
     *  once, never 3 burned retries. Panel forms that
     *  rewrite to TS/HLS return false. */
    static boolean builtInDirectManifest(String url,
            String variantUrl) {
        return url != null && url.equals(variantUrl)
                && (".mpd".equals(addressExt(url))
                        || ".ism".equals(addressExt(url)));
    }

    /** External-player mime for the actual format: a
     *  generic video/* hid DASH/HLS/audio from players
     *  that route by mime. Unknown keeps video/*. */
    static String externalMimeForUrl(String url,
            boolean audioOnly) {
        return externalMimeForUrl(url, audioOnly, "");
    }

    /** Detected-bytes ext wins: extensionless manifest
     *  must reach external apps as its real mime. */
    static String externalMimeForUrl(String url,
            boolean audioOnly, String detectedExt) {
        String e = detectedExt == null || detectedExt.isEmpty()
                ? addressExt(url) : detectedExt;
        if (".m3u8".equals(e)) return "application/x-mpegURL";
        if (".mpd".equals(e)) return "application/dash+xml";
        if (".ism".equals(e))
            return "application/vnd.ms-sstr+xml";
        if (".ts".equals(e)) return "video/MP2T";
        if (".mpeg".equals(e)) return "video/mpeg";
        if (".mp4".equals(e)) return "video/mp4";
        if (".mkv".equals(e)) return "video/x-matroska";
        if (".avi".equals(e)) return "video/x-msvideo";
        if (".mov".equals(e)) return "video/quicktime";
        if (".webm".equals(e)) return "video/webm";
        if (".flv".equals(e)) return "video/x-flv";
        if (".wmv".equals(e)) return "video/x-ms-wmv";
        if (".mp3".equals(e)) return "audio/mpeg";
        if (".aac".equals(e)) return "audio/aac";
        if (".ogg".equals(e)) return "audio/ogg";
        if (".flac".equals(e)) return "audio/flac";
        if (".wav".equals(e)) return "audio/wav";
        if (".opus".equals(e)) return "audio/opus";
        if (".wma".equals(e)) return "audio/x-ms-wma";
        if (".amr".equals(e) || ".3ga".equals(e))
            return "audio/amr";
        if (".mp2".equals(e)) return "audio/mpeg";
        if (".mka".equals(e)) return "audio/x-matroska";
        if (".m4b".equals(e)) return "audio/mp4";
        if (".rtsp".equals(e)) return "application/x-rtsp";
        return audioOnly ? "audio/*" : "video/*";
    }

    /** Which fmt an actually-playing live URL is, so a player
     *  carried preview<->fullscreen keeps reporting/trying the
     *  form it is really on (alt form not yet learned), instead
     *  of the stale learned fmt. Fallback when unrecognised. */
    static int fmtForLiveUrl(String url, String liveFormat,
            String actual, int fallback) {
        return fmtForLiveUrl(url, liveFormat, actual, fallback, "");
    }

    static int fmtForLiveUrl(String url, String liveFormat,
            String actual, int fallback, String allowed) {
        if (url == null || actual == null || actual.isEmpty())
            return fallback;
        int forms = liveFormExts(liveFormat, true, allowed).length;
        int first = -1;
        for (int f = 0; f < forms; f++)
            if (liveVariant(url, liveFormat, f, allowed).equals(actual)) {
                if (first < 0) first = f;
                // Direct link: every variant identical, slot 0
                // (TS) is a lie. Prefer the slot matching the
                // address actually playing.
                if (formExt(liveFormat, f, true, allowed)
                        .equals(addressExt(actual))) return f;
            }
        return first >= 0 ? first : fallback;
    }

    /** Automatic format always allows trying other forms. */
    static boolean liveAltAllowed(String liveFormat) {
        return true;
    }

    // ---- byte sniffing (in-stream, no probe request) ----------
    /** Actual format from the first bytes OF THE PLAYING
     *  response (Media3 data-source tap in Ui). Never a
     *  separate probe: accounts allow one connection, and
     *  a probe can consume the slot / single-use token and
     *  kick the real stream (Built-in redirect lesson,
     *  v0.9.105). Returns an extension token or "".
     *  HLS playlist, MPEG-TS sync bytes at 188 intervals,
     *  MPEG-PS pack / video start, Matroska EBML, MP4 ftyp. */
    static String sniffFormat(byte[] b, int len) {
        if (b == null || len <= 0) return "";
        int n = Math.min(len, b.length);
        int i = 0;
        if (n >= 3 && (b[0] & 0xff) == 0xef
                && (b[1] & 0xff) == 0xbb
                && (b[2] & 0xff) == 0xbf) i = 3;
        while (i < n && (b[i] == ' ' || b[i] == '\t'
                || b[i] == '\r' || b[i] == '\n')) i++;
        if (startsWithAscii(b, i, n, "#EXTM3U")) return ".m3u8";
        // DASH / SmoothStreaming manifests are XML: the
        // root element name can sit past the <?xml?> prolog,
        // so scan the head window (bounded, first bytes only).
        if (i < n && b[i] == '<') {
            if (containsAscii(b, i, n, "<MPD")) return ".mpd";
            if (containsAscii(b, i, n, "SmoothStreamingMedia"))
                return ".ism";
        }
        if (n > 188 && b[0] == 0x47 && b[188] == 0x47
                && (n <= 376 || b[376] == 0x47))
            return ".ts";
        if (n >= 4 && b[0] == 0 && b[1] == 0 && b[2] == 1
                && ((b[3] & 0xff) == 0xba
                        || (b[3] & 0xff) == 0xb3))
            return ".mpeg";
        if (n >= 4 && (b[0] & 0xff) == 0x1a
                && (b[1] & 0xff) == 0x45
                && (b[2] & 0xff) == 0xdf
                && (b[3] & 0xff) == 0xa3)
            return ".mkv"; // Matroska / WebM share EBML
        if (n >= 8 && b[4] == 'f' && b[5] == 't'
                && b[6] == 'y' && b[7] == 'p') {
            // QuickTime brand = .mov, everything else MP4.
            if (n >= 12 && b[8] == 'q' && b[9] == 't')
                return ".mov";
            return ".mp4";
        }
        if (startsWithAscii(b, 0, n, "FLV")) return ".flv";
        if (startsWithAscii(b, 0, n, "RIFF") && n >= 12) {
            if (startsWithAscii(b, 8, n, "AVI ")) return ".avi";
            if (startsWithAscii(b, 8, n, "WAVE")) return ".wav";
            if (startsWithAscii(b, 8, n, "WEBP")) return "";
        }
        if (startsWithAscii(b, 0, n, "OggS")) return ".ogg";
        if (startsWithAscii(b, 0, n, "fLaC")) return ".flac";
        if (startsWithAscii(b, 0, n, "ID3")) return ".mp3";
        // ASF header GUID (WMV/WMA).
        if (n >= 4 && (b[0] & 0xff) == 0x30
                && (b[1] & 0xff) == 0x26
                && (b[2] & 0xff) == 0xb2
                && (b[3] & 0xff) == 0x75)
            return ".wmv";
        // ADTS AAC / MP3 frame sync: 0xFFFx, layer bits
        // separate them (AAC layer always 00).
        if (n >= 2 && (b[0] & 0xff) == 0xff
                && (b[1] & 0xe0) == 0xe0) {
            int layer = (b[1] >> 1) & 3;
            if (layer == 0) return ".aac";
            return ".mp3";
        }
        return "";
    }

    private static boolean startsWithAscii(byte[] b, int off,
            int n, String head) {
        if (off < 0 || n - off < head.length()) return false;
        for (int k = 0; k < head.length(); k++)
            if (b[off + k] != (byte) head.charAt(k)) return false;
        return true;
    }

    private static boolean containsAscii(byte[] b, int off,
            int n, String needle) {
        int max = Math.min(n, off + 512) - needle.length();
        for (int i = off; i <= max; i++)
            if (startsWithAscii(b, i, n, needle)) return true;
        return false;
    }

    /** Extension the ADDRESS claims (.ts/.m3u8/.mpeg/.mpg),
     *  or "" -- one evidence source, never proof: panels
     *  serve TS on an .m3u8 address and vice versa. */
    static String addressExt(String url) {
        if (url == null) return "";
        String base = url;
        int q = base.indexOf('?');
        if (q >= 0) base = base.substring(0, q);
        int h = base.indexOf('#');
        if (h >= 0) base = base.substring(0, h);
        String[] exts = {".m3u8", ".mpd", ".ism", ".mpeg",
                ".mpg", ".ts", ".mp4", ".m4v", ".mkv", ".avi",
                ".flv", ".mov", ".webm", ".wmv", ".mp3",
                ".aac", ".m4a", ".ogg", ".oga", ".flac",
                ".wav", ".opus", ".wma", ".amr", ".mp2",
                ".mka", ".3ga", ".m4b"};
        for (String e : exts)
            if (endsWithIc(base, e))
                return e.equals(".mpg") ? ".mpeg"
                        : e.equals(".m4v") ? ".mp4"
                        : e.equals(".m4a") ? ".aac"
                        : e.equals(".oga") ? ".ogg" : e;
        // Scheme-only formats carry no extension.
        if (containsIc(base, "rtsp://")) return ".rtsp";
        if (containsIc(base, "rtmp://")
                || containsIc(base, "rtmps://")) return ".rtmp";
        if (containsIc(base, "udp://")) return ".udp";
        if (containsIc(base, "rtp://")) return ".rtp";
        if (containsIc(base, "mms://")) return ".mms";
        return "";
    }

    /** Media3 mime hint for manifest/scheme formats, so an
     *  extensionless DASH/HLS/Smooth/RTSP endpoint is not
     *  handed to the progressive extractor. "" = let
     *  Media3 infer (progressive containers sniff fine). */
    static String mimeTypeForExt(String e) {
        if (e == null) e = "";
        if (".m3u8".equals(e))
            return "application/x-mpegURL";
        if (".mpd".equals(e)) return "application/dash+xml";
        if (".ism".equals(e))
            return "application/vnd.ms-sstr+xml";
        if (".rtsp".equals(e)) return "application/x-rtsp";
        return "";
    }

    static String mimeTypeForUrl(String url) {
        return mimeTypeForExt(addressExt(url));
    }

    /** Human format label for Stream info / Error log. */
    static String formLabelForUrl(String url) {
        String e = addressExt(url);
        if (e.isEmpty()) return "direct";
        String name = ".m3u8".equals(e) ? "HLS"
                : ".mpd".equals(e) ? "DASH"
                : ".ism".equals(e) ? "SmoothStreaming"
                : ".ts".equals(e) ? "TS"
                : ".mpeg".equals(e) ? "MPEG"
                : e.substring(1).toUpperCase(java.util.Locale.US);
        return name + " (" + e + ")";
    }

    /** Format actually being opened: a direct link plays
     *  as given, so its own extension wins over the form
     *  slot (direct .mpd/.mp4 reported/learned as TS from
     *  slot 0). Extensionless falls back to the slot. */
    static String actualFormExt(String url, String format,
            int fmt, boolean live, String allowed) {
        String v = streamVariant(url, format, fmt, live, allowed);
        String e = addressExt(v);
        return e.isEmpty() ? formExt(format, fmt, live, allowed)
                : e;
    }

    /** True when the variant is the address as given and
     *  its extension is not the form slot's extension. */
    static boolean directUnrewritten(String url, String format,
            int fmt, boolean live, String allowed) {
        if (url == null) return false;
        String e = addressExt(url);
        return !e.isEmpty()
                && streamVariant(url, format, fmt, live, allowed)
                        .equals(url)
                && !e.equals(formExt(format, fmt, live, allowed));
    }

    /** Server-address memory key: account + scheme/host/port
     *  of the stream address (never path, user or password:
     *  Xtream paths carry credentials). Same host on two
     *  accounts, or a built-in group switched to another
     *  URL, is a different memory. */
    static String serverAddressKey(String acctId, String url) {
        if (url == null) return "";
        int p = url.indexOf("://");
        if (p < 0) return "";
        int end = url.length();
        for (int k = p + 3; k < url.length(); k++) {
            char c = url.charAt(k);
            if (c == '/' || c == '?' || c == '#') { end = k; break; }
        }
        // Lowercase scheme+authority only, never the whole
        // URL (path carries credentials, query a token).
        String head = url.substring(0, end)
                .toLowerCase(java.util.Locale.US);
        String authority = head.substring(p + 3);
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        if (authority.isEmpty()) return "";
        return (acctId == null ? "" : acctId) + "|"
                + head.substring(0, p) + "://" + authority;
    }

    /** Server form-memory key: account + bare host (no
     *  scheme, no port). The same panel reached over
     *  http:8080 and https, or switched between its
     *  port-80 and port-8080 URLs, serves the same form;
     *  keying on scheme/host/port (serverAddressKey, the
     *  old key, still read as migration fallback) split
     *  that proof and re-paid a wrong-form attempt per
     *  address variant. Account stays in the key: two
     *  accounts on one host can be different panels. */
    static String serverHostKey(String acctId, String url) {
        String host = authorityHost(url);
        if (host.isEmpty()) return "";
        return (acctId == null ? "" : acctId) + "|" + host;
    }

    /** Bare lowercase host of an http(s) address: no
     *  scheme/port/userinfo/path. "" for junk. IPv6 keeps
     *  its brackets so the colons cannot alias a port. */
    static String authorityHost(String url) {
        if (url == null) return "";
        String u = url.trim();
        int p = u.indexOf("://");
        if (p <= 0) return "";
        int end = u.length();
        for (int k = p + 3; k < u.length(); k++) {
            char c = u.charAt(k);
            if (c == '/' || c == '?' || c == '#') { end = k; break; }
        }
        String authority = u.substring(p + 3, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        return bareHost(authority);
    }

    /** Strip a :port suffix from a host[:port] value
     *  (UA/no-Range migration fallback: new keys are
     *  host+port, old keys were bare host). */
    static String bareHost(String hostPort) {
        if (hostPort == null) return "";
        String h = hostPort.trim().toLowerCase(java.util.Locale.US);
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            return close > 0 ? h.substring(0, close + 1) : "";
        }
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        return h;
    }

    /** True for an explicit Ahmed pick (only/first), as
     *  opposed to Auto (and unknown/null, read as Auto). */
    static boolean manualListType(String format) {
        return false; // automatic: no manual pick exists
    }

    /** Start form index. A manual list type is an
     *  OVERRIDE: its preferred form starts, item memory
     *  does NOT pre-empt it (picking TS only after an
     *  item learned HLS still started HLS). Auto
     *  (fresh-install default; an existing stored pick
     *  is never migrated): item memory, then
     *  server-address byte memory, then the server's
     *  allowed formats (first allowed in Auto order),
     *  then the address extension. Server formats beat
     *  the address because the live address is synthetic
     *  (Api.streamUrl always builds .m3u8): trusting it
     *  started HLS on ts-first panels that merely allow
     *  both. VOD always starts original container. */
    /** Direct link whose own format is not a panel form
     *  (progressive file, scheme, or manifest the server
     *  does not declare): address wins over item/server
     *  memory, which may hold a poisoned slot label.
     *  Panel synthetic .m3u8 with declared formats is
     *  NOT pinned: server order still beats address. */
    static String pinnedDirectExt(String url, String allowed) {
        String e = addressExt(url);
        if (e.isEmpty()) return "";
        boolean streamExt = false;
        for (String s : STREAM_EXTS) if (s.equals(e)) streamExt = true;
        if (!streamExt) return e;
        // Xtream panel address (/live/user/pass/id.m3u8)
        // is synthetic: declared formats beat its ext.
        if (url != null && containsIc(url, "/live/"))
            return "";
        String norm = normalizeServerFormats(allowed);
        if (!norm.isEmpty()) {
            String token = e.substring(1);
            for (String t : norm.split(","))
                if (t.equals(token)) return "";
            return e;
        }
        return "";
    }

    static int initialFmt(String format, String url,
            boolean live, String allowed, int itemLearned,
            String serverExt) {
        if (!live) return 0;
        if (manualListType(format)) return 0;
        String pin = pinnedDirectExt(url, allowed);
        if (!pin.isEmpty()) {
            int k = fmtForExt(format, pin, true, allowed);
            return k >= 0 ? k : 0;
        }
        if (itemLearned >= 0 && itemLearned < FORM_COUNT)
            return itemLearned;
        int k = serverExt == null || serverExt.isEmpty() ? -1
                : fmtForExt(format, serverExt, true, allowed);
        if (k >= 0) return k;
        if (!normalizeServerFormats(allowed).isEmpty())
            return 0; // first server-allowed form
        String addr = addressExt(url);
        k = addr.isEmpty() ? -1
                : fmtForExt(format, addr, true, allowed);
        return k >= 0 ? k : 0;
    }

    /** Where the start form came from, for Stream info:
     *  memory / address / server / setting. Bytes replaces
     *  it once the playing response is sniffed. */
    static String initialFmtSource(String format, String url,
            boolean live, String allowed, int itemLearned,
            String serverExt) {
        if (!live) return "address";
        if (manualListType(format)) return "setting";
        if (!pinnedDirectExt(url, allowed).isEmpty())
            return "address";
        if (itemLearned >= 0 && itemLearned < FORM_COUNT)
            return "memory";
        if (serverExt != null && !serverExt.isEmpty()
                && fmtForExt(format, serverExt, true, allowed)
                        >= 0)
            return "memory";
        if (!normalizeServerFormats(allowed).isEmpty())
            return "server";
        String addr = addressExt(url);
        if (!addr.isEmpty()
                && fmtForExt(format, addr, true, allowed) >= 0)
            return "address";
        return "setting";
    }

    /** "detected TS (bytes)" for Stream info / Error log;
     *  "" when nothing detected yet. Source says which
     *  evidence was trusted: bytes, memory, address,
     *  server or setting. */
    static String detectedLabel(String ext, String source) {
        if (ext == null || ext.isEmpty()) return "";
        String name = ".m3u8".equals(ext) ? "HLS"
                : ".mpd".equals(ext) ? "DASH"
                : ".ism".equals(ext) ? "SmoothStreaming"
                : ".ts".equals(ext) ? "TS"
                : ".mpeg".equals(ext) ? "MPEG"
                : ext.startsWith(".") ? ext.substring(1)
                        .toUpperCase(java.util.Locale.US)
                : ext;
        return "detected " + name + " ("
                + (source == null || source.isEmpty()
                        ? "address" : source) + ")";
    }

    /** Next untried form index whose URL really differs, or
     *  -1. Marks current + identical-URL forms tried. Shared
     *  preview/fullscreen so both try TS/HLS/MPEG/bare in the
     *  same order within the same 3-retry budget. */
    static int nextLiveFmt(String url, String liveFormat,
            int currentFmt, boolean[] tried) {
        return nextStreamFmt(url, liveFormat, currentFmt, tried, true,
                "");
    }

    static int nextLiveFmt(String url, String liveFormat,
            int currentFmt, boolean[] tried, String allowed) {
        return nextStreamFmt(url, liveFormat, currentFmt, tried, true,
                allowed);
    }

    /** True when the picked form rewrites the URL as given:
     *  a failure on it can be the form's fault, so escaping
     *  to another form is a material change. False when the
     *  form IS the URL as given (nothing to escape to). */
    static boolean forcedFormDiffers(String url, String format,
            int fmt, boolean live) {
        return forcedFormDiffers(url, format, fmt, live, "");
    }

    static boolean forcedFormDiffers(String url, String format,
            int fmt, boolean live, String allowed) {
        return url != null
                && !streamVariant(url, format, fmt, live, allowed)
                        .equals(url);
    }

    /** True when a proven-bad failure on this form should
     *  escape to another form within the retries: a forced
     *  form that rewrites the URL, or the movies/series
     *  ORIGINAL container start (fmt 0) -- original first
     *  must not dead-end a manual Built-in MKV or a 404
     *  original when the picked stream form might serve.
     *  Identical-URL forms are skipped by nextRescueFmt, so
     *  direct files gain no invented attempt. */
    static boolean formEscapeWorth(String url, String format,
            int fmt, boolean live) {
        return formEscapeWorth(url, format, fmt, live, "");
    }

    static boolean formEscapeWorth(String url, String format,
            int fmt, boolean live, String allowed) {
        return forcedFormDiffers(url, format, fmt, live, allowed)
                || (!live && fmt == 0 && url != null);
    }

    /** Index of the HLS form in this list type's order. */
    static int hlsFmtIndex(String liveFormat) {
        return hlsFmtIndex(liveFormat, true);
    }

    static int hlsFmtIndex(String liveFormat, boolean live) {
        return hlsFmtIndex(liveFormat, live, "");
    }

    static int hlsFmtIndex(String liveFormat, boolean live,
            String allowed) {
        String[] exts = liveFormExts(liveFormat, live, allowed);
        for (int i = 0; i < exts.length; i++)
            if (".m3u8".equals(exts[i])) return i;
        return -1;
    }

    // ---- User-Agent, shared preview + fullscreen ----------------
    // Indices 0-3 are stored learned values: never reorder.
    // 4/5 appended 2026-12-30: U-server last-2-categories
    // test, winning UA Smarters 8, ExoPlayer 7, Mozilla 4,
    // Dalvik 3, VLC 3 of 25 playable; rotation without
    // Smarters/Dalvik missed 11 playable channels (44%)
    // that other apps play. Same channel 401s on one name
    // and plays on another: player-name whitelist, per
    // channel, not codec (no bytes arrive on 401).
    static final String[] UAS = {
            "EgyMayorStreamMuse/0.1 (Android)",
            "ExoPlayerLib/2.18.6",
            "VLC/3.0.20 LibVLC/3.0.20",
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36",
            "IPTVSmartersPro",
            "Dalvik/2.1.0 (Linux; U; Android 10)"
    };

    static int defaultUaIndex(String uaName) {
        return "ExoPlayer".equals(uaName) ? 1
                : "VLC".equals(uaName) ? 2
                : "Browser".equals(uaName) ? 3
                : "Smarters".equals(uaName) ? 4
                : "Dalvik".equals(uaName) ? 5 : 0;
    }

    /** UA the live player would use: learned-for-host wins over
     *  the Player name setting. Preview uses the same one. */
    static String userAgent(String uaName, int learnedIdx) {
        int i = learnedIdx >= 0 && learnedIdx < UAS.length
                ? learnedIdx : defaultUaIndex(uaName);
        return UAS[i];
    }

    /** Next UA on a rotation retry. Index 0 is our own
     *  unknown player name: panels whitelist known player
     *  names (ExoPlayer/VLC/Browser) and refuse unknown
     *  ones, so wrapping Mozilla -> EgyMayorStreamMuse
     *  spent a counted retry on the name most likely to
     *  get HTTP 403 (photo 2026-12-30: Mozilla picture,
     *  403, retry on own UA, still Loading/403). Rotation
     *  skips 0; an explicit default/learned 0 as the
     *  STARTING name is unchanged. Order is measured wins
     *  (U test 2026-12-30): Smarters, ExoPlayer, Mozilla,
     *  VLC, Dalvik, back to Smarters. From own name the
     *  first rotation is Smarters, the most-whitelisted. */
    static int nextUaIndex(int cur) {
        switch (cur) {
            case 4: return 1; // Smarters -> ExoPlayer
            case 1: return 3; // ExoPlayer -> Mozilla
            case 3: return 2; // Mozilla -> VLC
            case 2: return 5; // VLC -> Dalvik
            case 5: return 4; // Dalvik -> Smarters
            default: return 4; // own/unknown -> Smarters
        }
    }

    /** Rolling eligible-drop window, 5s buckets x 12 =
     *  60s. A drip of 49 every 9s evaded every per-callback
     *  burst rule and the first-minute total, then earned
     *  a healthy budget reset while still dropping ~22%
     *  of frames (audit 2026-12-30). Buckets are keyed by
     *  epoch so a snapshot can be carried preview <->
     *  fullscreen and re-seeded at the adopter's clock
     *  without inventing or forgiving drops. Pure: callers
     *  pass nowMs, tests drive it deterministically. */
    static final class DropWindow {
        static final long BUCKET_MS = 5000;
        static final int BUCKETS = 12; // 60s
        private final long[] epoch = new long[BUCKETS];
        private final long[] count = new long[BUCKETS];
        DropWindow() { clear(); }
        void clear() {
            for (int i = 0; i < BUCKETS; i++) {
                epoch[i] = Long.MIN_VALUE; count[i] = 0;
            }
        }
        void add(long nowMs, long drops) {
            if (drops <= 0) return;
            long e = Math.floorDiv(nowMs, BUCKET_MS);
            int slot = (int) Math.floorMod(e, BUCKETS);
            if (epoch[slot] != e) {
                epoch[slot] = e; count[slot] = 0;
            }
            count[slot] += drops;
        }
        /** Drops in buckets overlapping (now-window, now]. */
        long count(long nowMs, long windowMs) {
            long sum = 0;
            for (int i = 0; i < BUCKETS; i++) {
                if (epoch[i] == Long.MIN_VALUE) continue;
                long start = epoch[i] * BUCKET_MS;
                if (start + BUCKET_MS > nowMs - windowMs
                        && start <= nowMs)
                    sum += count[i];
            }
            return sum;
        }
        /** Counts by age bucket, index 0 = current bucket. */
        long[] snapshot(long nowMs) {
            long[] out = new long[BUCKETS];
            long cur = Math.floorDiv(nowMs, BUCKET_MS);
            for (int i = 0; i < BUCKETS; i++) {
                if (epoch[i] == Long.MIN_VALUE) continue;
                long age = cur - epoch[i];
                if (age >= 0 && age < BUCKETS)
                    out[(int) age] += count[i];
            }
            return out;
        }
        void restore(long nowMs, long[] snap) {
            clear();
            if (snap == null) return;
            long cur = Math.floorDiv(nowMs, BUCKET_MS);
            for (int age = 0; age < snap.length
                    && age < BUCKETS; age++) {
                if (snap[age] <= 0) continue;
                long e = cur - age;
                int slot = (int) Math.floorMod(e, BUCKETS);
                epoch[slot] = e; count[slot] = snap[age];
            }
        }
    }

    /** One dropped-frame callback may count as decoder
     *  evidence only while genuinely playing a proven
     *  picture: ready + rendered + surface + playWhenReady,
     *  not paused/seeking/retry-pending/dead/backgrounded,
     *  Media3, not Quran, not genuine radio/audio-only
     *  (a static logo track dropping is not a hang), speed
     *  at most 1.00x (faster playback drops by design and
     *  must neither ladder nor poison healthy/learn), at
     *  least 2s banked ahead (a starved buffer dropping to
     *  catch up is network, not decoder proof), and the
     *  callback's whole elapsed window after the last
     *  join/seek/pause/surface/speed grace point, so
     *  catch-up drops straddling that point never count. */
    static boolean dropEvidenceEligible(boolean readyOnce,
            boolean rendered, boolean surfaceReady,
            boolean playWhenReady, boolean userPaused,
            boolean seekPending, boolean retryPending,
            boolean gaveUp, boolean resumed, boolean exo,
            boolean quran, boolean genuineAudioOnly,
            float speed, long aheadMs,
            long msSinceGrace, long elapsedMs) {
        if (!readyOnce || !rendered || !surfaceReady
                || !playWhenReady || userPaused || seekPending
                || retryPending || gaveUp || !resumed
                || !exo || quran || genuineAudioOnly)
            return false;
        return dropEvidenceEligible(readyOnce, rendered,
                surfaceReady, playWhenReady, userPaused,
                seekPending, retryPending, gaveUp, resumed,
                exo, quran, genuineAudioOnly, speed,
                aheadMs, msSinceGrace, elapsedMs, 0, 0);
    }

    /** Early massive burst (photos 2026-12-31 02:09/
     *  02:10): 184 frames dropped ~1.3s after ready,
     *  12.8s banked, plain SW video -- the ready/rendered
     *  grace discarded the whole burst, evidence stayed
     *  0, no ladder fired, and healthy/learn gates read
     *  evidence only, so the dropping SW could be learned
     *  as winner and start first every open. A 50+ burst
     *  with banked ahead is decoder proof even inside
     *  the join grace, PROVIDED no seek/pause/surface/
     *  speed grace point is recent (msSinceSeekGrace is
     *  that clock alone, attempt start included): seek
     *  catch-up drops stay excluded. Ahead under 2s
     *  stays excluded (starved buffer, photo attempt 1
     *  ahead 0.6s). */
    static boolean dropEvidenceEligible(boolean readyOnce,
            boolean rendered, boolean surfaceReady,
            boolean playWhenReady, boolean userPaused,
            boolean seekPending, boolean retryPending,
            boolean gaveUp, boolean resumed, boolean exo,
            boolean quran, boolean genuineAudioOnly,
            float speed, long aheadMs,
            long msSinceGrace, long elapsedMs,
            int droppedFrames, long msSinceSeekGrace) {
        if (!readyOnce || !rendered || !surfaceReady
                || !playWhenReady || userPaused || seekPending
                || retryPending || gaveUp || !resumed
                || !exo || quran || genuineAudioOnly)
            return false;
        if (speed > 1.001f) return false;
        if (aheadMs < 2000) return false;
        // Grace point must precede the drop window: a
        // callback 4s after a seek reporting 10s of drops
        // mostly describes the seek, not the decoder.
        long windowMs = elapsedMs > 0 ? elapsedMs : 0;
        if (msSinceGrace > 3000
                && msSinceGrace >= windowMs) return true;
        return droppedFrames >= 50
                && elapsedMs > 0 && elapsedMs <= 10000
                && msSinceSeekGrace > 3000;
    }

    /** Healthy/learn gate total: eligible evidence OR
     *  the Info total, whichever is larger. Early/join
     *  drops the grace excluded from ladder evidence
     *  must still block healthy proof and SW learning
     *  at 5s advancing, or the dropping decoder is
     *  pinned as winner (photo 2026-12-31 02:09). */
    static long dropGateTotal(long evidence, long infoTotal) {
        return Math.max(Math.max(0, evidence),
                Math.max(0, infoTotal));
    }

    /** Video decoder ACTUALLY running, from its name:
     *  software name = SW even when HW was requested
     *  (init fallback), hardware name = HW even when SW
     *  was requested (no software decoder to exclude
     *  to), unknown keeps the requested mode. Suspect
     *  classification keyed on the requested flag alone
     *  repeated the actual decoder unchanged. */
    static boolean actualVideoSw(String videoDecoder,
            boolean requestedSw) {
        String kind = decoderKind(videoDecoder);
        if ("Software".equals(kind)) return true;
        if ("Hardware".equals(kind)) return false;
        return requestedSw;
    }

    /** SW video dropping in Auto: plain HW with the
     *  SAME audio clock is the next material step, not
     *  an audio flip that keeps the dropping SW decoder
     *  for another attempt (photo 2026-12-31 02:09:
     *  plain SW + FFmpeg AAC dropped 184; flipping to
     *  platform AAC on the same SW cannot make it decode
     *  1080p). Audio flip stays unspent for the HW
     *  attempt. Explicit Software/Hardware picks never
     *  preempt: their audio flip/safe step runs. */
    static boolean swDropPreemptsAudioFlip(
            boolean droppedLabel, boolean swDropSuspect,
            boolean actualVideoSw, String videoDecoderSetting) {
        return droppedLabel && swDropSuspect
                && actualVideoSw
                && videoSwFlipAllowed(videoDecoderSetting);
    }

    /** HW dropping in Auto, plain player already: plain
     *  SW with the SAME audio clock is next, not an audio
     *  flip repeating plain HW (photo: plain HW + FFmpeg
     *  AAC dropped 194, flipped plain HW dropped 50;
     *  learned cushion 12s banked ahead, not the cause).
     *  Full player HW dropping still goes plain HW same
     *  audio first (one variable). Explicit picks never
     *  preempt. Flip stays unspent for the SW attempt. */
    static boolean hwDropPreemptsAudioFlip(
            boolean droppedLabel, boolean hwDropSuspect,
            boolean actualVideoSw, boolean safePlayer,
            String videoDecoderSetting) {
        return droppedLabel && hwDropSuspect
                && !actualVideoSw && safePlayer
                && videoSwFlipAllowed(videoDecoderSetting);
    }

    /** Decoder cannot keep up: a burst of dropped frames
     *  with buffer banked is decode/pacing failure, not
     *  network (photos 2026-12-30: software AVC dropped
     *  511 frames ahead 12.1s, and 53 ahead 8.8s with
     *  corrupt blocks, position still advancing on the
     *  audio clock so stall/frozen never fired and
     *  healthy proof could learn the software decoder).
     *  Burst: 50+ in 10s or less (20%+ of 25fps). First
     *  minute: 150+ eligible. Sustained drip at any age:
     *  90+ in a rolling 30s or 150+ in a rolling 60s, so
     *  49-every-9s and repeated 50+ bursts with elapsed
     *  over 10s after the first minute still ladder,
     *  while 150 spread over a whole movie (judder)
     *  never does. Totals here are ELIGIBLE drops only
     *  (dropEvidenceEligible), never join/seek/pause/
     *  speed catch-up. */
    static boolean decoderCannotKeepUp(int burst,
            long burstElapsedMs, long totalThisAttempt,
            long attemptAgeMs) {
        return decoderCannotKeepUp(burst, burstElapsedMs,
                totalThisAttempt, attemptAgeMs, 0, 0);
    }

    static boolean decoderCannotKeepUp(int burst,
            long burstElapsedMs, long totalThisAttempt,
            long attemptAgeMs, long recent30, long recent60) {
        if (burst >= 50 && burstElapsedMs > 0
                && burstElapsedMs <= 10000) return true;
        if (totalThisAttempt >= 150 && attemptAgeMs >= 0
                && attemptAgeMs <= 60000) return true;
        return recent30 >= 90 || recent60 >= 150;
    }

    // Dropped-frame recovery steps. Photo 2026-12-30
    // 22:52: HW dropped 50 -> SW dropped 938 -> HW again,
    // plain/safe player never reached, while other apps
    // played. Decoder ping-pong is not recovery: Auto HW
    // drops try SW once; SW drops (or an explicit pick
    // dropping) go straight to the plain/safe player
    // (platform audio, sync queueing, DefaultLoadControl,
    // no FFmpeg/tee/normalize); safe drops escape the
    // form (TS -> HLS) instead of flipping decoder back.
    static final int DROP_STEP_NONE = 0;
    static final int DROP_STEP_SW = 1;
    static final int DROP_STEP_SAFE_HW = 2;
    static final int DROP_STEP_SAFE_SW = 3;
    static final int DROP_STEP_FORM = 4;

    /** Pin transport (Ahmed): once a form rendered a
     *  picture this incident, hang/frozen/dropped
     *  retries keep that form; a form flip is only for
     *  a proven-bad form (404 / malformed manifest /
     *  container / no bytes), never a material step.
     *  Absurd-ahead frozen is material too once
     *  rendered (absurd still blocks healthy/cushion
     *  learning). A rescue move away from the pin
     *  (proven-bad) unpins the current form. */
    static boolean formPinned(int pinnedFmt, int fmt) {
        return pinnedFmt >= 0 && pinnedFmt == fmt;
    }

    static boolean materialFormFlipAllowed(int pinnedFmt,
            int fmt, boolean provenBadForm) {
        return provenBadForm || !formPinned(pinnedFmt, fmt);
    }

    static int dropRecoveryStep(boolean droppedLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean swDropSuspect, boolean hwDropSuspect) {
        return dropRecoveryStep(droppedLabel, safePlayer,
                videoSw, videoDecoderSetting, swDropSuspect,
                hwDropSuspect, false);
    }

    static int dropRecoveryStep(boolean droppedLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean swDropSuspect, boolean hwDropSuspect,
            boolean formPinned) {
        return dropRecoveryStep(droppedLabel, safePlayer,
                videoSw, videoDecoderSetting, swDropSuspect,
                hwDropSuspect, formPinned, false);
    }

    static int dropRecoveryStep(boolean droppedLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean swDropSuspect, boolean hwDropSuspect,
            boolean formPinned, boolean audioFlipDone) {
        return dropRecoveryStep(droppedLabel, safePlayer,
                videoSw, videoDecoderSetting, swDropSuspect,
                hwDropSuspect, formPinned, audioFlipDone,
                false);
    }

    static int dropRecoveryStep(boolean droppedLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean swDropSuspect, boolean hwDropSuspect,
            boolean formPinned, boolean audioFlipDone,
            boolean audioFlipBackDone) {
        if (!droppedLabel) return DROP_STEP_NONE;
        boolean explicit = !videoSwFlipAllowed(
                videoDecoderSetting);
        if (safePlayer) {
            // Audio flip bundles plain player on the
            // SAME decoder: safe SW dropping must still
            // reach safe HW, and safe HW dropping after
            // the flip reaches safe SW (photo AAC:
            // HW/SW/safe-HW all dropped, FFmpeg audio
            // was the untried clock). Explicit pick
            // never overridden.
            // Safe SW dropping BEFORE the audio flip:
            // plain HW same audio. AFTER the flip and
            // flip-back, HW with the flipped clock
            // already dropped (that is how SW was
            // reached): returning there repeats material.
            // Between flip and flip-back the ladder
            // flip-back step claims first where a clock
            // flip-back exists; reaching here means none
            // does (encoded FFmpeg), so plain HW with
            // the flipped clock is still untried.
            if (videoSw && swDropSuspect && !explicit
                    && !(audioFlipDone && audioFlipBackDone))
                return DROP_STEP_SAFE_HW;
            // HW dropping in plain player: SW same audio
            // next, flip or no flip (photo: plain HW +
            // FFmpeg AAC dropped 194, audio flip repeated
            // plain HW and dropped 50 again; cushion 12s
            // banked, decoder not buffer). Flip stays
            // unspent for the SW attempt.
            if (!videoSw && hwDropSuspect && !explicit)
                return DROP_STEP_SAFE_SW;
            return formPinned
                    ? DROP_STEP_NONE : DROP_STEP_FORM;
        }
        if (videoSw && (swDropSuspect || explicit))
            return explicit ? DROP_STEP_SAFE_SW
                    : DROP_STEP_SAFE_HW;
        if (!videoSw && (hwDropSuspect || explicit))
            // Dropped-only HW: plain/safe HW same audio
            // first (extras/pacing suspect, Built-in HW
            // plays it). SW only after safe HW drops
            // (safe branch above) or material proof
            // (hang/frozen/decoding-failed). SW 1080p on
            // a weak box is the slow-image end state.
            return DROP_STEP_SAFE_HW;
        return DROP_STEP_NONE;
    }

    /** Frozen picture / video renderer hang on SW is the
     *  same material failure as SW dropping (Ahmed
     *  2026-12-30 "also hanging frozen SW"): audio flip
     *  then safe player still on SW never changed the
     *  hanging decoder. HW material -> SW once (existing
     *  flip branch); SW material -> plain/safe HW +
     *  unlearn; explicit Software -> safe SW; safe ->
     *  form escape. Exactly 3, never auto-switch. */
    static int materialRecoveryStep(boolean materialLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting) {
        return materialRecoveryStep(materialLabel,
                safePlayer, videoSw, videoDecoderSetting,
                false);
    }

    static int materialRecoveryStep(boolean materialLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean formPinned) {
        return materialRecoveryStep(materialLabel,
                safePlayer, videoSw, videoDecoderSetting,
                formPinned, false);
    }

    static int materialRecoveryStep(boolean materialLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean formPinned, boolean audioFlipDone) {
        return materialRecoveryStep(materialLabel,
                safePlayer, videoSw, videoDecoderSetting,
                formPinned, audioFlipDone, false);
    }

    static int materialRecoveryStep(boolean materialLabel,
            boolean safePlayer, boolean videoSw,
            String videoDecoderSetting,
            boolean formPinned, boolean audioFlipDone,
            boolean audioFlipBackDone) {
        // Material proof (hang/frozen/decoding-failed)
        // is not dropped-only: full HW Auto goes SW
        // once, not safe HW (drop step). Safe/explicit
        // paths share the drop matrix.
        if (materialLabel && !safePlayer && !videoSw
                && videoSwFlipAllowed(videoDecoderSetting))
            return DROP_STEP_SW;
        return dropRecoveryStep(materialLabel, safePlayer,
                videoSw, videoDecoderSetting, true, true,
                formPinned, audioFlipDone, audioFlipBackDone);
    }

    /** Rendered start (Ahmed): first rendered frame is
     *  start proof for timing/status, like READY. It
     *  is NOT healthy/worked proof alone: green,
     *  frozen and dropped guards and the sustained
     *  healthy tick still decide learning/worked. */
    static boolean startProven(boolean readyOnce,
            boolean renderedFrame) {
        return readyOnce || renderedFrame;
    }

    static long startProofMs(long readyMs, long pictureMs) {
        if (readyMs < 0) return pictureMs;
        if (pictureMs < 0) return readyMs;
        return Math.min(readyMs, pictureMs);
    }

    /** MPEG audio (MP1/MP2/MP3): EITHER audio decoder
     *  can hang the clock. Platform MP3 hung on MP2
     *  (Ahmed 2026-12-30 "hanging mp3 decoder"); FFmpeg
     *  MP3 then kept every retry of the next photo
     *  (TS+HLS, HW+SW video, renderer hang x4, other
     *  apps played on platform audio) because the flip
     *  was one-way and safe player re-forced FFmpeg.
     *  Hang/frozen/dropped flips MPEG audio mode ONCE,
     *  whichever mode is current; safe player preserves
     *  the flipped mode, never re-forces FFmpeg. */
    static boolean mpegAudioMime(String mime) {
        if (mime == null) return false;
        String m = mime.trim().toLowerCase(
                java.util.Locale.US);
        return m.equals("audio/mpeg")
                || m.equals("audio/mpeg-l1")
                || m.equals("audio/mpeg-l2")
                || m.equals("audio/x-mpeg-l1")
                || m.equals("audio/x-mpeg-l2")
                || m.equals("mp1") || m.equals("mp2")
                || m.equals("mp3");
    }

    /** Audio codecs with BOTH a platform decoder and
     *  an FFmpeg decoder: either can be the clock that
     *  hangs/drops. AAC photo 2026-12-31: HW dropped
     *  204, SW 202, safe HW 208, cushion 12-30s,
     *  Normalize/passthrough off in safe, Built-in
     *  platform AAC played -- FFmpeg AAC was never
     *  tried because the flip was MPEG-only and safe
     *  forced platform AAC. */
    static boolean audioClockFlipMime(String mime) {
        if (mpegAudioMime(mime)) return true;
        if (mime == null) return false;
        String m = mime.trim().toLowerCase(
                java.util.Locale.US);
        return m.equals("audio/mp4a-latm")
                || m.equals("audio/aac")
                || m.equals("audio/x-aac")
                || m.equals("aac")
                || m.equals("audio/vorbis")
                || m.equals("audio/opus")
                || m.equals("audio/flac")
                || m.equals("audio/alac")
                || m.equals("audio/amr")
                || m.equals("audio/3gpp");
    }

    /** Encoded audio platform may not decode at all:
     *  flip only platform -> FFmpeg, never back. */
    static boolean encodedAudioMime(String mime) {
        if (mime == null) return false;
        String m = mime.trim().toLowerCase(
                java.util.Locale.US);
        return m.equals("audio/ac3")
                || m.equals("audio/eac3")
                || m.equals("audio/eac3-joc")
                || m.equals("audio/vnd.dts")
                || m.equals("audio/vnd.dts.hd")
                || m.equals("audio/vnd.dts.uhd");
    }

    static boolean mp3HangAudioFlip(String mime,
            boolean flipDone) {
        return hangAudioFlip(mime, flipDone, null);
    }

    /** Audio mime actually in use: selected-track mime
     *  when known, else the decoder name. Mime is
     *  cleared per attempt and set only on tracks-
     *  changed; a hang/crash before that (or a null
     *  sampleMimeType) left mime unknown, hangAudioFlip
     *  refused, and the ladder repeated HW + platform
     *  MP3 unchanged (photo 2026-12-31 02:10, decoder
     *  name carried mp3, last error IllegalState).
     *  The actual decoder name is evidence, like the
     *  audio-clock rule itself. */
    static String effectiveAudioMime(String mime,
            String audioDecoder) {
        if (mime != null && mime.trim().length() > 0)
            return mime;
        String n = audioDecoder == null ? ""
                : audioDecoder.toLowerCase(
                        java.util.Locale.US);
        if (n.contains("mp3") || n.contains("mp2")
                || n.contains("mp1")) return "audio/mpeg";
        if (n.contains("aac")) return "audio/mp4a-latm";
        if (n.contains("eac3")) return "audio/eac3";
        if (n.contains("ac3")) return "audio/ac3";
        if (n.contains("dts")) return "audio/vnd.dts";
        if (n.contains("vorbis")) return "audio/vorbis";
        if (n.contains("opus")) return "audio/opus";
        if (n.contains("flac")) return "audio/flac";
        if (n.contains("amr")) return "audio/amr";
        return mime == null ? "" : mime;
    }

    static boolean hangAudioFlip(String mime,
            boolean flipDone, String audioDecoder) {
        if (flipDone) return false;
        String eff = effectiveAudioMime(mime, audioDecoder);
        if (audioClockFlipMime(eff)) return true;
        if (!encodedAudioMime(eff)) return false;
        return audioDecoder == null
                || !audioDecoder.toLowerCase(
                        java.util.Locale.US)
                        .contains("ffmpeg");
    }

    /** Fourth safe combo: safe SW dropping/hanging/
     *  crashing AFTER the audio flip, flip-back not yet
     *  spent. HW with the flipped clock already failed
     *  (that is how safe SW was reached), so HW again
     *  repeats material; flipping the clock back inside
     *  safe SW is the one untried plain combo. Encoded
     *  audio on FFmpeg has no platform flip-back: the
     *  target must differ from the actual clock. */
    static boolean audioFlipBackStep(boolean materialLabel,
            boolean safePlayer, boolean actualVideoSw,
            boolean flipDone, boolean flipBackDone,
            String mime, String audioDecoder,
            boolean swAudioLabel) {
        if (!materialLabel || !safePlayer || !actualVideoSw
                || !flipDone || flipBackDone) return false;
        String eff = effectiveAudioMime(mime, audioDecoder);
        if (!audioClockFlipMime(eff)
                && !encodedAudioMime(eff)) return false;
        return audioFlipToSwAudio(audioDecoder, eff,
                swAudioLabel)
                != actualSwAudio(audioDecoder, swAudioLabel);
    }

    static boolean droppedLabel(String why) {
        return why != null && why.contains(
                "decoder cannot keep up");
    }

    /** Decoding/init failure is material, never form/UA
     *  (photo 2026-12-31 02:41: plain HW + platform MP3
     *  decoding-failed, then UA Dalvik/Smarters on the
     *  same HW + platform MP3, cushion 12s). Fullscreen
     *  describe() says "decoding failed"; preview keeps
     *  the Media3 error-code name. Both are this label. */
    static boolean decodingFailedLabel(String why) {
        return why != null
                && (why.contains("decoding failed")
                    || why.contains("decoder init failed")
                    || why.contains("decoder could not start")
                    || why.contains(
                            "ERROR_CODE_DECODING_FAILED")
                    || why.contains(
                            "ERROR_CODE_DECODER_INIT_FAILED"));
    }

    static final int DECODE_STEP_NONE = 0;
    static final int DECODE_STEP_PLAIN_SAME = 1;
    static final int DECODE_STEP_FLIP_AUDIO = 2;
    static final int DECODE_STEP_PLAIN_SW = 3;
    static final int DECODE_STEP_PLAIN_HW = 4;
    static final int DECODE_STEP_FLIP_BACK = 5;

    /** Monotonic plain x video x audio matrix for a
     *  decoding failure, from ACTUAL decoder state, not
     *  suspect flags (a suspect cleared by an earlier
     *  audio-rescue step, or SW requested but HW actually
     *  running, fell through to UA rotation on identical
     *  material). HW start: plain HW same clock -> plain
     *  HW flipped clock -> plain SW flipped -> plain SW
     *  flip-back -> none (reconnect same, never UA).
     *  SW start: plain HW same -> flip -> SW -> flip-back.
     *  Explicit Hardware/Software never overridden: plain
     *  same pick -> flip -> flip-back. No flip available
     *  (unknown/non-flip mime): video change spends the
     *  flip slot (caller sets flipDone) so HW/SW cannot
     *  ping-pong, and flip-back does not exist. */
    static int decodingMatrixStep(boolean safePlayer,
            boolean actualVideoSw, boolean flipDone,
            boolean flipBackDone, String videoDecoderSetting,
            boolean flipAvailable) {
        if (!safePlayer) return DECODE_STEP_PLAIN_SAME;
        boolean explicit = !videoSwFlipAllowed(
                videoDecoderSetting);
        if (actualVideoSw && !explicit && !flipDone)
            return DECODE_STEP_PLAIN_HW;
        if (!flipDone && flipAvailable)
            return DECODE_STEP_FLIP_AUDIO;
        if (!actualVideoSw && !explicit)
            return DECODE_STEP_PLAIN_SW;
        if (flipAvailable && !flipBackDone)
            return DECODE_STEP_FLIP_BACK;
        return DECODE_STEP_NONE;
    }

    /** Preview MPEG flip labels: renderer hang AND the
     *  dropped-frame label (fullscreen twin). Preview
     *  keyed the flip on hang only, so a dropping MPEG
     *  channel went SW/safe with the same audio mode
     *  that was stalling the clock. Frozen-form escape
     *  (no renderer-hang label) stays a form step. */
    static boolean previewMpegAudioFlip(String why,
            String mime, boolean flipDone) {
        return previewAudioFlip(why, mime, flipDone, null);
    }

    static boolean previewAudioFlip(String why,
            String mime, boolean flipDone,
            String audioDecoder) {
        return previewAudioFlip(why, mime, flipDone,
                audioDecoder, false, false);
    }

    /** Audio decoder itself failed (MP3 IllegalState
     *  photo): error name carries no hang/dropped
     *  label, so the bundled flip+safe step never ran
     *  and generic audio rescue reconnected through
     *  sink/flip/safe/stereo, safe re-forcing the
     *  hanging MPEG mode. Decoder failure flips from
     *  the actual decoder + plain player at once.
     *  AudioTrack sink failure keeps its sink step. */
    static boolean previewAudioFlip(String why,
            String mime, boolean flipDone,
            String audioDecoder,
            boolean audioDecoderSuspect,
            boolean audioTrackSuspect) {
        return ((rendererHangLabel(why)
                || droppedLabel(why))
                || (audioDecoderSuspect
                    && !audioTrackSuspect))
                && hangAudioFlip(mime, flipDone,
                        audioDecoder);
    }

    /** Stereo-track step audio mode: FFmpeg, except a
     *  flipped MPEG mode already on platform audio.
     *  Forcing FFmpeg there undid the one MPEG flip
     *  (the mode that hung); the stereo track change
     *  itself is still the material step. */
    static boolean stereoStepSwAudio(String mime,
            boolean currentSwAudio, boolean flipDone) {
        if (flipDone && audioClockFlipMime(mime)
                && !currentSwAudio) return false;
        return true;
    }

    /** Built-in preview on a pinned (rendered) form:
     *  the form x UA combo is gated off by the pin, so
     *  UA rotation on the pinned form is the remaining
     *  matrix step, mirroring fullscreen generic UA
     *  rotation after the blocked form flip. Hang /
     *  frozen / material steps keep their own ladder. */
    static boolean pinnedFormUaRotation(boolean builtIn,
            boolean formPinned, int uaRotations,
            boolean hang, boolean frozen,
            boolean materialStep) {
        return builtIn && formPinned && uaRotations < 3
                && !hang && !frozen && !materialStep;
    }

    /** Safe/plain audio mode: MPEG with no flip yet
     *  goes FFmpeg (platform MP3 suspect); after a flip
     *  the flipped mode is the material change and is
     *  preserved. Non-MPEG keeps current mode. */
    static boolean safeAudioSw(String mime,
            boolean currentSwAudio, boolean flipDone) {
        return currentSwAudio;
    }

    /** Safe renderer extension: FFmpeg only for MPEG,
     *  but mime is unknown at a learned safe+FFmpeg
     *  fresh start (tracks not read yet). Gating on a
     *  known MPEG mime there built platform MP3 while
     *  swAudio said FFmpeg, and the hang flip then
     *  toggled the label with no material change.
     *  Unknown mime trusts swAudio (learned FFmpeg /
     *  explicit pick / flipped mode); a known non-MPEG
     *  mime keeps safe on platform audio. */

    /** MPEG Layer I/II only (not MP3 / audio/mpeg):
     *  the TS broadcast form Built-in decodes on the
     *  platform MP3 decoder. */
    static boolean mpegLayer12Mime(String mime) {
        if (mime == null) return false;
        String m = mime.trim().toLowerCase(
                java.util.Locale.US);
        return m.equals("audio/mpeg-l1")
                || m.equals("audio/mpeg-l2")
                || m.equals("audio/x-mpeg-l1")
                || m.equals("audio/x-mpeg-l2")
                || m.equals("mp1") || m.equals("mp2");
    }

    // Extension renderer modes, Media3 values:
    // OFF=0, ON=1, PREFER=2.

    /** Extension mode actually built. MP1/MP2 platform
     *  attempt MUST be OFF, not ON: Media3 1.11.2
     *  reports the remapped platform MP3 decoder as
     *  FORMAT_EXCEEDS_CAPABILITIES for an
     *  audio/mpeg-L2 format (no MPEG alternative mime)
     *  while FFmpeg reports HANDLED, so FFmpeg wins
     *  under both ON and PREFER and the MPEG flip was
     *  a label toggle with the same audio clock every
     *  attempt (photo 2026-12-31: HW/SW/safe all
     *  dropped, FFmpeg MP3 throughout, Built-in
     *  platform audio played). OFF removes the FFmpeg
     *  renderer; the remapped platform MP3 decoder is
     *  then selected and configured as audio/mpeg,
     *  exactly like Built-in. Proper MP3
     *  (audio/mpeg) platform reports HANDLED, so ON
     *  stays; other codecs keep ON so AC3/DTS FFmpeg
     *  fallback survives. Safe player: FFmpeg only
     *  for MPEG as safeFfmpegAudio decides, else OFF. */

    /** Live-family first attempt: mime is UNKNOWN at
     *  build (tracks not read), and ON let the FFmpeg
     *  clock win MP1/MP2 (HANDLED beats remapped
     *  platform EXCEEDS) -- the exact clock Built-in
     *  never uses. Live platform audio is the parity
     *  default, so Live + not-encoded-surround is OFF
     *  (unknown, MP1/MP2, MP3, AAC alike: no fingerprint
     *  rebuild when the mime lands). Known AC3/EAC3/DTS
     *  keeps ON (FFmpeg fallback, platform first); an
     *  UNKNOWN-mime AC3/DTS channel builds OFF, the
     *  selected track reports unsupported at
     *  onTracksChanged, and the silent/unsupported
     *  ladder flips to FFmpeg (fullscreen checkAudio,
     *  preview twin) inside the same retry budget --
     *  one counted flip, then FFmpeg with the tee
     *  probe proving sound. VOD/Quran keep ON: AC3 is
     *  common there and a flip would lose seek place.
     *  Explicit/learned FFmpeg (swAudio) stays PREFER. */
    static final int EXT_OFF = 0, EXT_ON = 1,
            EXT_PREFER = 2;

    /** Extension mode actually built (Exo FFmpeg audio
     *  shipped again, Ahmed 2027-01-01: Exo HW video +
     *  FFmpeg audio, not IJK SW video for AC3/MP2).
     *  Explicit/learned/flipped FFmpeg (swAudio) =
     *  PREFER. Platform-first: known AC3/EAC3/DTS/
     *  TrueHD = ON (FFmpeg fallback where the box has
     *  no decoder); MP1/MP2 = OFF (remapped platform
     *  MP3 is the Built-in clock; silent/hang flip
     *  sets swAudio); Live unknown/AAC/MP3 = OFF
     *  (smooth platform clock + tunneling, silent
     *  ladder flips unknown AC3); VOD/Quran = ON. */
    static int extensionRendererMode(boolean swAudio,
            String mime, boolean liveFamily) {
        if (swAudio) return EXT_PREFER;
        if (encodedAudioMime(mime)
                || ffmpegAudioCodec(mime).equals("TrueHD"))
            return EXT_ON;
        if (mpegLayer12Mime(mime)) return EXT_OFF;
        return liveFamily ? EXT_OFF : EXT_ON;
    }

    /** Safe/plain: same audio clock as the attempt it
     *  rescues. FFmpeg clock stays FFmpeg (PREFER),
     *  platform clock stays platform (OFF): safe must
     *  never silently change the clock (matrix rule). */
    static int safeExtensionRendererMode(
            boolean ffmpegAudio) {
        return ffmpegAudio ? EXT_PREFER : EXT_OFF;
    }

    /** Healthy FFmpeg audio worth learning: actual
     *  FFmpeg decoder (name wins over label) on a
     *  clock-flip or encoded-surround mime. AC3 via
     *  ON fallback must learn too, or an unknown-mime
     *  live AC3 channel flips silent every open. */
    /** Initial FFmpeg-first for an item: IJK always,
     *  Exo only when learned healthy on this item.
     *  Auto otherwise = platform first + fallback. */
    static boolean initialSwAudio(String engine,
            boolean learnedFfmpeg) {
        return ijkEngine(engine) || learnedFfmpeg;
    }

    /** Manual player switch audio material: grid cell
     *  hold wins; IJK is FFmpeg; returning to Exo with
     *  proven bad material keeps the flipped clock;
     *  a plain name pick is learned/default, never
     *  the old engine's clock by accident. */
    static boolean manualSwitchSwAudio(String picked,
            int holdAudioFfmpeg, boolean currentSwAudio,
            boolean learnedFfmpeg, boolean carryBad) {
        if (holdAudioFfmpeg >= 0)
            return holdAudioFfmpeg == 1;
        if (ijkEngine(picked)) return true;
        if (ENGINE_EXOPLAYER2.equals(picked)
                && carryBad) return currentSwAudio;
        return ENGINE_EXOPLAYER2.equals(picked)
                && learnedFfmpeg;
    }

    static boolean learnFfmpegAudio(boolean swAudio,
            String audioDecoder, String mime) {
        return actualSwAudio(audioDecoder, swAudio)
                && (audioClockFlipMime(mime)
                        || encodedAudioMime(mime)
                        || ffmpegAudioCodec(mime)
                                .length() > 0);
    }

    /** MPEG flip direction from the decoder ACTUALLY
     *  running, not the swAudio label: Auto MP2 already
     *  ran FFmpeg under ON, so toggling the label to
     *  FFmpeg-first changed nothing. FFmpeg running ->
     *  platform (OFF above); platform running ->
     *  FFmpeg; unknown name -> toggle the label. */
    static boolean mpegFlipToSwAudio(String audioDecoder,
            boolean currentSwAudio) {
        return audioFlipToSwAudio(audioDecoder, null,
                currentSwAudio);
    }

    static boolean audioFlipToSwAudio(String audioDecoder,
            String mime, boolean currentSwAudio) {
        boolean ffmpeg = audioDecoder != null
                && audioDecoder.toLowerCase(
                        java.util.Locale.US)
                        .contains("ffmpeg");
        String eff = effectiveAudioMime(mime, audioDecoder);
        if (ffmpeg)
            // Back to platform only where platform can
            // decode it; AC3/DTS FFmpeg stays.
            return encodedAudioMime(eff);
        if (audioDecoder != null
                && audioDecoder.trim().length() > 0)
            return true;
        return encodedAudioMime(eff)
                ? true : !currentSwAudio;
    }

    /** Audio mode ACTUALLY running, from decoder name:
     *  FFmpeg name = FFmpeg, any other named decoder =
     *  platform, unknown keeps the label. Auto MP2 ran
     *  FFmpeg while swAudio said platform, so preserving
     *  the label across a player rebuild flipped the
     *  clock by accident. */
    static boolean actualSwAudio(String audioDecoder,
            boolean currentSwAudio) {
        if (audioDecoder == null
                || audioDecoder.trim().length() == 0)
            return currentSwAudio;
        return audioDecoder.toLowerCase(
                java.util.Locale.US).contains("ffmpeg");
    }

    /** Dropped/hang/frozen first material step: plain/
     *  safe player with the SAME audio clock, one
     *  variable at a time. Bundling safe+flip changed
     *  player and clock together and landed on the
     *  crashing platform MP3 (photo 2026-12-31:
     *  full+FFmpeg dropped 165, safe+platform MP3
     *  IllegalState at once, Built-in played;
     *  safe+FFmpeg was never tried). Safe same-audio
     *  still failing flips the clock inside safe.
     *  Audio decoder itself crashed: flip+safe at
     *  once, same decoder would crash again plain. */
    static boolean safeSameAudioFirst(boolean safePlayer,
            boolean decoderFailureOnly) {
        return !safePlayer && !decoderFailureOnly;
    }

    /** Same-audio safe first in BOTH directions: the
     *  5-retry budget then covers every safe tuple
     *  (HW+original -> HW+flipped -> SW+flipped ->
     *  SW+original). Bundling plain+flip platform ->
     *  FFmpeg skipped safe HW+platform (Built-in parity)
     *  and retries 4-5 repeated identical material
     *  (audit 2026-12-31). Plain-same may hang again
     *  once; the matrix then advances, never repeats
     *  while an untried tuple remains. Decoder itself
     *  crashed: flip+safe at once. */
    static boolean safeSameAudioFirst(boolean safePlayer,
            boolean decoderFailureOnly, String audioDecoder,
            String mime) {
        return safeSameAudioFirst(safePlayer,
                decoderFailureOnly, audioDecoder, mime,
                false);
    }

    /** Dropped frames + renderer hang (photo: TS HW
     *  dropped 50, FFmpeg MP3, attempt 2 plain HW +
     *  same FFmpeg MP3, repeat reconnect): plain-same
     *  repeats the exact decoder + audio clock that
     *  just dropped/hung, only extras removed. Bundle
     *  plain + audio flip instead: full HW + FFmpeg ->
     *  plain HW + platform -> plain SW + platform ->
     *  plain SW + FFmpeg flip-back. Every attempt a
     *  new tuple, no repeat inside the 5. Hang alone
     *  (no drops) keeps plain-same first above. */
    static boolean safeSameAudioFirst(boolean safePlayer,
            boolean decoderFailureOnly, String audioDecoder,
            String mime, boolean droppedLabel) {
        return !safePlayer && !decoderFailureOnly
                && !droppedLabel;
    }

    /** Built-in MEDIA_INFO_VIDEO_TRACK_LAGGING (700):
     *  platform decoder cannot keep up. One event is
     *  noise; 3 inside 10s is broken picture. */
    static boolean videoTrackLaggingBroken(int count,
            long windowMs) {
        return count >= 3 && windowMs <= 10000;
    }

    /** Info audio-mode label from the mode actually
     *  built, never the setting label alone. */
    static String audioModeLabel(boolean safePlayer,
            boolean swAudio, String mime) {
        return audioModeLabel(safePlayer, swAudio, mime,
                false);
    }

    static String audioModeLabel(boolean safePlayer,
            boolean swAudio, String mime, boolean liveFamily) {
        return swAudio ? " (SW transform audio)"
                : " (platform audio)";
    }

    /** Info label from the extension mode actually BUILT
     *  into the player, with the actual decoder winning
     *  over a stale mode: recomputing from current
     *  safe/swAudio/mime after the mime landed labelled
     *  a running FFmpeg MP3 decoder "(platform only)"
     *  (photo HLS SW + FFmpeg, renderer hang). Actual
     *  FFmpeg can never be platform only. */
    static String audioModeLabelForBuiltMode(int mode,
            String audioDecoder) {
        if (audioDecoder != null && audioDecoder
                .toLowerCase(java.util.Locale.US)
                .contains("ffmpeg"))
            return " (SW transform audio)";
        return " (platform audio)";
    }

    static boolean videoMaterialLabel(String why) {
        return why != null
                && (frozenPictureLabel(why)
                    || (rendererHangLabel(why)
                        && !why.contains(
                                "audio renderer hang")));
    }

    /** Normalize is a vendor audio effect in the clock
     *  path: the plain/safe recovery step bypasses it for
     *  this incident only, setting untouched. */
    static boolean normalizeEffective(boolean setting,
            boolean safePlayer) {
        return setting && !safePlayer;
    }

    /** Boost LoudnessEnhancer is a vendor audio effect
     *  in the clock path, like Normalize: the plain/safe
     *  recovery step bypasses it for this incident only,
     *  the user's boost value untouched. */
    static boolean boostEffective(int boostDb,
            boolean safePlayer) {
        return boostDb > 0 && !safePlayer;
    }

    /** Seamless AFR strategy: only after the first
     *  rendered frame, never at attempt start (a rate
     *  switch during prepare/decoder init is one more
     *  variable in a hang), never preview/plain/safe. */
    static boolean afrSeamlessAllowed(boolean afrSetting,
            boolean safePlayer, boolean renderedFrame) {
        return afrSetting && !safePlayer && renderedFrame;
    }

    /** Manual engine switch from a PLAYING stream
     *  (ready or rendered) keeps the proven form/UA:
     *  resetting them made the other engine restart on
     *  an unproven form/name and fail where this engine
     *  played. Dead switch (fromDead) and a switch
     *  before any proof keep the reset + VOD-original. */
    static boolean manualSwitchKeepsFormUa(boolean fromDead,
            boolean readyOnce, boolean renderedFrame) {
        return !fromDead && (readyOnce || renderedFrame);
    }

    /** Manual engine switch carry (photos 2026-12-31):
     *  Media3 HW decoding-failed, then HW dropped 186,
     *  user switched to Built-in (played 1920x1088),
     *  switched back and Media3 restarted FULL HW at
     *  cushion 25s and decoding-failed again. Proven
     *  incident material is per item, not per engine
     *  visit: HW suspect / 50+ eligible drops while HW
     *  ran is HW-bad; it survives a Built-in interlude
     *  and the return starts plain SW (safe) with the
     *  flipped audio clock if that flip/crash was
     *  proven, never full HW again. Explicit Hardware
     *  pick is never overridden (plain HW flipped-audio
     *  then); explicit Software stays software. */
    static boolean switchHwBad(boolean hwSuspect,
            long dropEvidence, long dropTotal,
            boolean videoSw) {
        return !videoSw && (hwSuspect
                || dropEvidence >= 50 || dropTotal >= 50);
    }

    static boolean switchVideoSw(String setting,
            boolean learnedSw, boolean carryVideoSw,
            boolean hwBad) {
        if ("Hardware".equals(setting)) return false;
        if ("Software".equals(setting)) return true;
        return learnedSw || carryVideoSw || hwBad;
    }

    /** Plain on return when safe was already spent OR
     *  HW/audio material proved bad: the untried matrix
     *  cell is plain SW / plain flipped-audio, not a
     *  full-player repeat. Healthy switch (no bad
     *  material, safe unspent) stays full. */
    static boolean switchSafe(boolean carrySafe,
            boolean hwBad, boolean audioBad) {
        return carrySafe || hwBad || audioBad;
    }

    /** Cushion grown on the other engine (Built-in
     *  25s) must not seed a full Media3 bank when
     *  material is bad; plain cap 12s, manual exact. */
    static int switchCushionMs(int cushionMs,
            int manualBufferMs, boolean materialBad) {
        return materialBad && manualBufferMs == 0
                ? dropSafeCushionMs(cushionMs, false)
                : cushionMs;
    }

    // Built-in frozen/old-scene ladder steps.
    static final int BUILTIN_FROZEN_FRESH = 1;
    static final int BUILTIN_FROZEN_FORM = 2;
    static final int BUILTIN_FROZEN_UA = 3;
    static final int BUILTIN_FROZEN_NONE = 0;

    /** Built-in frozen picture / old scene: fresh
     *  MediaPlayer instance once (the wedged pooled
     *  decoder is the suspect), then form escape once
     *  (unpin for this verdict: the rendered form is
     *  the frozen one), then UA once. Never the
     *  Media3-only swAudio/safe runtime steps, which
     *  spent Built-in retries flipping flags Built-in
     *  does not have. stepDone = last step spent. */
    static int builtinFrozenStep(int stepDone,
            boolean formEscapeAvailable) {
        if (stepDone < BUILTIN_FROZEN_FRESH)
            return BUILTIN_FROZEN_FRESH;
        if (stepDone < BUILTIN_FROZEN_FORM
                && formEscapeAvailable)
            return BUILTIN_FROZEN_FORM;
        if (stepDone < BUILTIN_FROZEN_UA)
            return BUILTIN_FROZEN_UA;
        return BUILTIN_FROZEN_NONE;
    }

    /** Preview silent-audio probe verdict: tee installed
     *  and decoded bytes flowing at near-zero peak.
     *  Bytes==0 proves nothing here (tunneling/
     *  passthrough bypass the tap). */
    static boolean probeSilent(boolean installed,
            long bytes, int peak) {
        return installed && bytes > 0 && peak < 32;
    }

    /** Auto cushion cap on the drop-safe step: a grown
     *  30s bank ahead 12-24s was the photo; plain players
     *  in other apps bank far less. Manual buffer exact. */
    static int dropSafeCushionMs(int cushionMs,
            boolean manual) {
        return manual ? cushionMs
                : Math.min(cushionMs, CUSHION_DEFAULT_MS);
    }

    /** Safe-player cushion cap wherever a cushion is
     *  (re)computed for preview: build, Back hand-back
     *  and the video-size quality tier all recomputed
     *  learned/tier values and undid the ladder cap.
     *  Manual buffer stays exact. */
    static int safePreviewCushionMs(int cushionMs,
            boolean safePlayer, int manualBufferMs) {
        return safePlayer && manualBufferMs == 0
                ? dropSafeCushionMs(cushionMs, false)
                : cushionMs;
    }

    /** Preview cushion on Back hand-back, both engines.
     *  Daily preset: clean day cushion (manual clamped to
     *  the day, else day base + quality tier), learned
     *  cushion ignored -- hand-back recomputed learned
     *  and leaked the current matrix into the day test.
     *  The live load cushion is kept when bigger: it grew
     *  this watch under the same preset, continuous
     *  watch must not shrink the bank on Back. Non-daily:
     *  manual exact, else tier/preview floor, learned and
     *  live load, never shrink. Safe cap last, manual
     *  exact through it. */
    static int handBackCushionMs(String[] cfg,
            int manualBufferMs, int tierMs, int learnedMs,
            int loadMs, boolean safePlayer) {
        int daily = playerTestInitialCushionMs(cfg,
                manualBufferMs, tierMs);
        int pc;
        if (daily > 0) {
            pc = Math.max(daily, loadMs);
        } else if (manualBufferMs > 0) {
            pc = manualBufferMs;
        } else {
            pc = Math.max(tierMs > 0 ? tierMs
                    : PREVIEW_CUSHION_MS,
                    Math.max(learnedMs, loadMs));
        }
        return safePreviewCushionMs(pc, safePlayer,
                manualBufferMs);
    }

    // HLS live-offset rebake: the target offset is baked
    // into the MediaItem at build; cushion growth retunes
    // load control in place but cannot move the baked
    // offset (Media3 canUpdateMediaItem requires the live
    // configuration to be EQUAL, so a different offset is
    // a new media source). Rebaking while playing healthy
    // would restart the source and repeat/rebuffer for a
    // number that only decides the default position: the
    // bank already fills to the grown cushion through
    // load control. So: rebake now only inside an
    // already-counted rebuffer (position preserved, no
    // scene repeat), defer while playing, and a deferred
    // rebake turns the next live-edge seek into a restart
    // that bakes the grown cushion. Daily days through
    // 12-30 desire a fixed offset, so growth there never
    // needs a rebake.
    static final int OFFSET_REBAKE_NONE = 0,
            OFFSET_REBAKE_DEFER = 1, OFFSET_REBAKE_NOW = 2;
    static int liveOffsetRebakeAction(long bakedTargetMs,
            String[] cfg, int cushionMs,
            boolean dynamicLive, boolean inRebuffer) {
        if (!dynamicLive) return OFFSET_REBAKE_NONE;
        int desired = playerTestLiveOffsetMs(cfg,
                cushionMs)[0];
        if (bakedTargetMs == desired)
            return OFFSET_REBAKE_NONE;
        return inRebuffer ? OFFSET_REBAKE_NOW
                : OFFSET_REBAKE_DEFER;
    }

    /** Healthy proof with dropped frames: audio-clock
     *  advance is not health while the decoder is still
     *  dropping. A significant drop (10+ in one callback,
     *  so a 49-drip counts, a stray frame does not) in
     *  the last 10s, 25+ eligible in the last 10s, or a
     *  50+ attempt total without a 10s clean stretch all
     *  block the budget reset / dead-mark clearing. */
    static boolean droppedHealthyOk(long totalThisAttempt,
            long msSinceSignificant, long advancingMs) {
        return droppedHealthyOk(totalThisAttempt,
                msSinceSignificant, advancingMs, 0);
    }

    static boolean droppedHealthyOk(long totalThisAttempt,
            long msSinceSignificant, long advancingMs,
            long recent10) {
        if (recent10 >= 25) return false;
        if (totalThisAttempt < 50)
            return totalThisAttempt < 25
                    || msSinceSignificant >= 10000;
        return advancingMs >= 16000
                && msSinceSignificant >= 10000;
    }

    /** Software-decoder learning: never from an attempt
     *  that dropped 50+ eligible, 25+ in the last 30s, or
     *  a significant drop inside 10s, or the dropping
     *  decoder is pinned as winner for every open. */
    static boolean swLearnOk(long totalThisAttempt) {
        return swLearnOk(totalThisAttempt, 0,
                Long.MAX_VALUE / 2);
    }

    static boolean swLearnOk(long totalThisAttempt,
            long recent30, long msSinceSignificant) {
        return swLearnOk(totalThisAttempt, recent30,
                msSinceSignificant, 0);
    }

    /** SW learn at >=1080p is near-permanent poison
     *  on a weak box (every open starts SW, HW never
     *  re-earned): require a near-clean long stretch
     *  there, not 5s advancing with 49 drops. */
    static boolean swLearnOk(long totalThisAttempt,
            long recent30, long msSinceSignificant,
            int videoHeight) {
        if (videoHeight >= 1080)
            return totalThisAttempt < 10
                    && recent30 < 10
                    && msSinceSignificant >= 16000;
        return totalThisAttempt < 50 && recent30 < 25
                && msSinceSignificant >= 10000;
    }

    /** Stale dropped-frame callback identity: generation,
     *  item index/key and player instance must all still
     *  be current, or a zap's queued callback ladders the
     *  fresh channel for the old channel's drops. */
    static boolean dropCallbackCurrent(int gen, int curGen,
            int at, int curAt, String key, String curKey,
            boolean samePlayer) {
        return gen == curGen && at == curAt && samePlayer
                && key != null && key.equals(curKey);
    }

    /** Age of a clock stamp, clamped: unknown/future
     *  stamps age 0, never negative evidence. */
    static long clockAgeMs(long nowMs, long sinceMs) {
        return sinceMs <= 0 || nowMs <= sinceMs ? 0
                : nowMs - sinceMs;
    }

    /** Re-seed a carried clock at the adopter: same age,
     *  adopter's wall clock, age clamped to a day so a
     *  corrupt holder cannot poison timeouts. */
    static long reseededClockMs(long nowMs, long ageMs) {
        long age = Math.max(0, Math.min(ageMs, 86400000L));
        return nowMs - age;
    }

    /** Bundled audio flip (flipped only as the material
     *  change beside an SW-drop flip-back, never because
     *  audio proved bad) keeps ONE silent flip-back: if
     *  the flipped mode is silent/rejected, returning to
     *  the original mode is the rescue, and marking the
     *  flip spent at bundle time stranded it silent. */
    static boolean bundledFlipBackAllowed(
            boolean bundledFlip, boolean flipBackDone) {
        return bundledFlip && !flipBackDone;
    }

    /** Default player at every fresh start: Live Built-in,
     *  Movies/Series/Quran Media3. A normal Player-menu pick
     *  or rescue Switch is current item only. Ahmed
     *  2026-12-27 also asked for an explicit Apply-to-all
     *  option: only that row stores one player for Live,
     *  Movies and Series. Quran keeps its settled player
     *  (Media3 modern, Built-in old Android). No Auto, no
     *  learned engine, no automatic switch while playing.
     *  Kind: 0 live, 1 movie, 2 series, 3 episode. */
    /** Media3 1.11.2 (latest stable) runs on Android 8+
     *  (API 26+) in this app (Ahmed 2026-12-17). Older
     *  Android (5-7, API 21-25) never loads Media3: the
     *  other player, Built-in (platform MediaPlayer), is
     *  forced for every type incl. Quran, External stays
     *  available in the Player menu. One APK, minSdk 21. */
    static final int IJK_MIN_SDK = 23;

    static boolean ijkSupported(int sdk) {
        return sdk >= IJK_MIN_SDK;
    }

    /** Stored engine value -> current engine, or "":
     *  Media3 (removed) migrates to ExoPlayer2, the old
     *  IJK SW / IJK AudioTrack rows merge into the one
     *  IJK player (HW/SW is a column, AudioTrack is an
     *  internal fallback route, never a player row). */
    static String normalizeEngine(String stored) {
        if (stored == null) return "";
        int bar = stored.indexOf('|');
        if (bar >= 0) stored = stored.substring(0, bar);
        // Built-in alone (Ahmed 2027-01-01: remove all
        // players, Built-in alone work everything).
        // Every stored Exo/IJK/Media3 choice migrates
        // to Built-in; variant (HW/SW, Platform/FFmpeg)
        // is preserved by parseApplyVariant.
        if ("EgyMayor".equals(stored)
                || "EgyMayor Player".equals(stored))
            return ENGINE_EGYMAYOR;
        if ("Built-in".equals(stored))
            return ENGINE_BUILTIN;
        // Removed players (Media3/Exo/IJK) stored by
        // old versions are no override at all: fresh
        // items take the EgyMayor default, only an
        // explicit Built-in Apply overrides it.
        if ("Media3".equals(stored)
                || ENGINE_EXOPLAYER2.equals(stored)
                || ENGINE_IJK.equals(stored)
                || "IJK SW".equals(stored)
                || "IJK AudioTrack".equals(stored))
            return "";
        return "";
    }

    static boolean engineSupported(String engine, int sdk) {
        String e = normalizeEngine(engine);
        return ENGINE_BUILTIN.equals(e)
                || ENGINE_EGYMAYOR.equals(e);
    }

    static String defaultEngine(int kind, boolean quran) {
        return defaultEngine(kind, quran, IJK_MIN_SDK);
    }

    static String defaultEngine(int kind, boolean quran,
            int sdk) {
        // EgyMayor Player default for ALL sections
        // (Live/Movies/Series/Quran, Ahmed
        // 2027-01-02: "Make egymayor default for
        // all", FFmpeg audio decoders inside, HW
        // video first + SW fallback). Built-in is
        // manual fallback only; explicit Apply
        // Built-in section/all still overrides.
        return ENGINE_EGYMAYOR;
    }

    static String engineForType(int kind, boolean quran,
            String stored) {
        return engineForType(kind, quran, stored,
                IJK_MIN_SDK);
    }

    /** Normal runtime player changes store nothing. Only
     *  the explicit Apply-to-all row writes engine_all. */
    static String enginePickToStore(int kind, boolean quran,
            String picked, int sdk) {
        return "";
    }

    /** Update reset (Ahmed 2026-12-17: reset only bad
     *  settings on update, never accounts/favourites/
     *  history/resume or explicit user settings). Runs
     *  once when versionCode increases. Machine-written
     *  stale playback assumptions are dropped so a fixed
     *  build does not start from the old build's poisoned
     *  state; they re-derive from the next play. Proven
     *  useful learning is kept: needs-engine marks,
     *  tracks, aspect, cushion, tunneling-broken. */
    static boolean shouldResetBadSettings(int storedVersion,
            int currentVersion) {
        return currentVersion > 0
                && currentVersion > storedVersion;
    }

    /** Stored per-type engine picks are obsolete and are
     *  dropped on update. The explicit engine_all setting
     *  is a user choice and is kept. */

    /** True for a prefs key (full "set_..." name) holding
     *  bad/stale state to drop on update. Everything else
     *  is kept, incl. accts/favs/hist/pos_/dur_/watched
     *  and explicit settings (decoder,
     *  passthrough, tunneling, theme, layout...). */
    static boolean isBadSettingKey(String prefKey,
            int storedVersion) {
        if (prefKey == null) return false;
        // Stream format is automatic (2026-12-18): a stored
        // List type pick is obsolete and dropped.
        if (prefKey.equals("set_live_format")) return true;
        if ((prefKey.equals("set_engine_live")
                    || prefKey.equals("set_engine_movie")
                    || prefKey.equals("set_engine_series")
                    || prefKey.equals("set_engine_quran")))
            return true;
        // Form/UA learning is KEPT across updates
        // (2026-12-27, channels start too long): wiping it
        // every forced update made every never-played
        // channel re-pay a wrong-form/UA failed attempt
        // (up to the 6s start watchdog + backoff). It is
        // rendered/sniffed proof, re-derived only when a
        // form-logic change actually invalidates it. Same
        // for no-Range / software-video / audio-mode
        // learning: proven per host/item/mime, wiping it
        // re-paid the failed Range seek, the black-screen
        // hardware attempt and the silent-audio attempt
        // after every forced update.
        return prefKey.equals("set_learn_dead")
                || prefKey.startsWith("set_resp_")
                || prefKey.startsWith("set_urlspeed_");
    }

    /** Valid explicit Apply player, or "" for the
     *  settled defaults. Every embedded player can be
     *  applied (Ahmed: Apply ExoPlayer2 to Live only
     *  showed (current) but stored nothing and the
     *  next channel defaulted again). SDK floors:
     *  Built-in every Android, IJK GSY API 23+,
     *  Media3/ExoPlayer2 API 26+ in this app.
     *  Invalid/imported/removed values never apply. */
    static String appliedAllEngine(String stored, int sdk) {
        String e = normalizeEngine(stored);
        return engineSupported(e, sdk) ? e : "";
    }

    /** Preview engine for a fresh-start choice: the
     *  preview pane runs Media3/Built-in only (no alt
     *  preview/hand-back), so an applied Exo/IJK Live
     *  default previews on Built-in and fullscreen
     *  starts the applied player fresh, never carrying
     *  the preview player into the wrong engine. */
    static String previewEngineFor(String freshEngine) {
        // Preview follows the Live fresh-start player
        // (Apply section > Apply all > Exo default):
        // Exo/Built-in/IJK all preview and carry into
        // fullscreen on the same player/connection.
        return ENGINE_BUILTIN;
    }

    static String engineForType(int kind, boolean quran,
            String storedAll, int sdk) {
        return engineForType(kind, quran, storedAll, "", sdk);
    }

    /** Player-menu rows, in order. Apply-section,
     *  Apply-to-all and Use-default are ALWAYS present
     *  outside Quran (both engines, old Android too):
     *  hiding a row because it was already the stored
     *  choice read as "Apply to all missing" (Ahmed).
     *  Quran never gets Apply rows (unchanged by Apply)
     *  but keeps External as a one-off. Media3 is never
     *  offered on old Android. */
    // Embedded players, one version each (Ahmed):
    // Media3 1.11.2, ExoPlayer2 2.19.1, IJK GSY
    // FFmpeg 6.1.7, Built-in. Free
    // software only. Alt engines are manual
    // Player-menu picks, never in Auto test (only
    // its five options); a normal pick is this item
    // only, but an explicit Apply row stores any of
    // them as the fresh-start default. Preview stays
    // Media3/Built-in (previewEngineFor).
    static final String ENGINE_EXOPLAYER2 =
            "ExoPlayer2 2.19.1";
    static final String ENGINE_IJK = "IJK";
    static final String ENGINE_BUILTIN = "Built-in";
    static final String ENGINE_EGYMAYOR = "EgyMayor";
    static final String[] ALT_ENGINES = {
            ENGINE_EXOPLAYER2, ENGINE_IJK};

    static boolean ijkEngine(String e) {
        return ENGINE_IJK.equals(e);
    }

    /** IJK manual material: default HW video + OpenSL ES
     *  audio (AudioTrack route was silent on Ahmed's box
     *  while picture played); SW = FFmpeg video (photo
     *  breaks on MediaCodec HW); AudioTrack = HW video
     *  with the old SDL/AudioTrack output, for boxes
     *  where OpenSL ES is the silent one. One bundled
     *  IJK build only (GSY 16, FFmpeg 6.1.7): a
     *  second IJK/FFmpeg native stack
     *  shares libijk*.so names and cannot coexist. */
    static boolean ijkVideoSw(String e, boolean fallback) {
        return fallback;
    }
    /** One IJK player: OpenSL ES audio by default;
     *  AudioTrack is only the internal fallback route
     *  when OpenSL proves silent on this item/box. */
    static boolean ijkOpenSl(boolean audioTrackFallback) {
        return !audioTrackFallback;
    }

    /** IJK silent picture (photo 2027-01-01: IJK SW
     *  Playing 1920x1080, MP2 FFmpeg audio selected,
     *  no sound; HW OpenSL had voice). Two suspects
     *  in our own path: setSpeed(1.00) before prepared
     *  engages SoundTouch resampling for no reason,
     *  and Normalize/Boost session effects attach to
     *  the IJK/OpenSL session on ready. At 1.00x skip
     *  both; a real speed pick / other engines keep
     *  them. */
    static boolean ijkSpeedCallNeeded(float speed) {
        return speed > 0 && Math.abs(speed - 1f) > 0.001f;
    }
    /** Built-in twin (slow motion v0.9.187-191, ahead
     *  0.0s ring 0.0MB in v191 so nothing was withheld,
     *  others fine): setPlaybackParams(1.00x) on every
     *  prepared/adopt engages the vendor audio
     *  time-stretch/resample clock for no reason, same
     *  fault as IJK setSpeed(1.00) above. At 1.00x make
     *  NO call unless the player itself reports a
     *  different current speed (return from a real pick
     *  or runtime reset). A real pick always calls.
     *  current NaN = unreadable: 1.00x still skips. */
    static boolean builtinSpeedCallNeeded(float eff,
            float current) {
        if (eff <= 0) return false;
        if (Math.abs(eff - 1f) > 0.001f) return true;
        return !Float.isNaN(current) && current > 0
                && Math.abs(current - eff) > 0.001f;
    }
    /** Speed read-back after setPlaybackParams: vendor
     *  MP4 (passthrough audio) can silently keep 1.00x
     *  when pitch correction cannot apply (Ahmed:
     *  speed 2x not applied MP4). Mismatch on a non-1x
     *  pick retries once with audio fallback mute;
     *  1.00x never retries (no-call rule above). */
    static boolean speedVerifyRetry(float eff,
            float currentAfter) {
        return Math.abs(eff - 1f) > 0.001f
                && (Float.isNaN(currentAfter)
                        || Math.abs(currentAfter - eff)
                                > 0.001f);
    }
    /** Speed still not applied after mute fallback
     *  (Ahmed v205 MP4: toast, Audio dash, passthrough
     *  On, direct): unsupported/passthrough audio clock
     *  blocks PlaybackParams. VOD once: remux rescue at
     *  position (AAC transform audio) keeping the speed
     *  pick, reapplied on prepared. Live/Quran/already
     *  remux/rescue spent/1.00x: truthful reset only. */
    static boolean speedRemuxWorth(boolean live,
            boolean quran, boolean remuxActive,
            boolean remuxDone, float eff) {
        return !live && !quran && !remuxActive
                && !remuxDone
                && Math.abs(eff - 1f) > 0.001f;
    }
    static boolean sessionEffectsAllowed(String engine) {
        return !ijkEngine(engine);
    }

    /** IJK audio track to select on prepared: keep a
     *  valid selected audio track, else preferred
     *  language, else first audio. -1 = no audio track
     *  (genuine silent/no-audio stream, Info must say
     *  so instead of claiming FFmpeg audio). Track
     *  types are IJK ITrackInfo values (audio=2). */
    static int ijkAudioTrackIndex(int[] types,
            String[] langs, int selected, String prefLang) {
        if (types == null) return -1;
        if (selected >= 0 && selected < types.length
                && types[selected] == 2)
            return selected;
        int first = -1;
        for (int i = 0; i < types.length; i++) {
            if (types[i] != 2) continue;
            if (first < 0) first = i;
            String l = langs != null && i < langs.length
                    ? langs[i] : null;
            if (prefLang != null && !prefLang.isEmpty()
                    && l != null && (l.equalsIgnoreCase(
                            prefLang)
                        || l.toLowerCase(java.util.Locale.US)
                            .startsWith(prefLang
                                .toLowerCase(
                                    java.util.Locale.US))))
                return i;
        }
        return first;
    }

    /** IJK codec name -> mime the rest of the app
     *  (Info, silent-audio gates) already understands. */
    static String ijkAudioMime(String codec) {
        if (codec == null) return "";
        String c = codec.toLowerCase(java.util.Locale.US);
        if (c.equals("aac")) return "audio/mp4a-latm";
        if (c.equals("mp2") || c.equals("mp3")
                || c.equals("mp1")) return "audio/mpeg";
        if (c.equals("ac3")) return "audio/ac3";
        if (c.equals("eac3")) return "audio/eac3";
        if (c.startsWith("dts")) return "audio/vnd.dts";
        if (c.equals("opus")) return "audio/opus";
        if (c.equals("vorbis")) return "audio/vorbis";
        if (c.equals("flac")) return "audio/flac";
        if (c.equals("truehd")) return "audio/true-hd";
        return c.isEmpty() || c.equals("audio")
                ? "" : "audio/" + c;
    }

    /** Display size with sample aspect applied: IJK
     *  reports coded size + SAR separately; ignoring
     *  SAR stretches anamorphic channels (photo
     *  breaks). Invalid SAR = coded size. */
    static int[] ijkEffectiveSize(int w, int h,
            int sarNum, int sarDen) {
        if (w <= 0 || h <= 0) return new int[]{w, h};
        if (sarNum <= 0 || sarDen <= 0
                || sarNum == sarDen)
            return new int[]{w, h};
        long ew = Math.round((double) w * sarNum / sarDen);
        if (ew < 1 || ew > 16384) return new int[]{w, h};
        return new int[]{(int) ew, h};
    }

    /** Alt-engine decoder-init failure: flip video
     *  HW<->SW once inside the retry budget, never
     *  form/UA rotation on identical material (Exo2
     *  decoder init failed on HLS and TS,
     *  UA rotated, same OMX). Explicit decoder pick
     *  and held Player-test video are never overridden.
     *  Green picture is the same material failure (alt
     *  green fell through to form/UA rotation); IJK SW
     *  flips to the IJK HW variant in the caller, since
     *  ijkVideoSw(IJK SW) ignores the fallback flag. */
    static boolean altDecoderFlip(String engine, String why,
            boolean flipDone, String videoDecoderSetting,
            int holdVideoSw) {
        return altEngine(engine) && !flipDone
                && (decodingFailedLabel(why)
                    || greenPictureLabel(why)
                    || rendererHangLabel(why)
                    || (why != null && why.contains(
                            "video track lagging")))
                && videoSwFlipAllowed(videoDecoderSetting)
                && holdVideoSw < 0;
    }

    /** Engine that may really start on this Android:
     *  Media3 below API 26 falls to Built-in, but an
     *  explicit IJK pick on API 23-25 (GSY minimum)
     *  must NOT be forced to Built-in; alt picks below
     *  their floor fall to Built-in. Quran keeps an
     *  alt pick, else Media3 modern / Built-in old. */
    static String engineAfterSdkGate(String engine,
            int sdk, boolean quran) {
        String e = normalizeEngine(engine);
        return e.isEmpty() ? ENGINE_EGYMAYOR : e;
    }

    // ---- per-player operation settings (Ahmed 2027-01-01) ----
    // Every player owns its operation settings: fixing or
    // tuning one player must never corrupt another. Keys are
    // player_op_<slug>_<base>; a future player MUST read/write
    // through Store.playerSetting(engine,...) with its own
    // engine name, never the bare legacy key. Legacy bare keys
    // belong to Built-in only (sole player when they were
    // written) and are its migration source / downgrade mirror.
    static String playerOpSlug(String engine) {
        String e = engine == null ? "" : engine.trim()
                .toLowerCase(java.util.Locale.US);
        if (e.isEmpty() || e.contains("built")) return "builtin";
        if (e.contains("exo")) return "exo";
        if (e.contains("ijk")) return "ijk";
        if (e.contains("media3")) return "media3";
        if (e.contains("external")) return "external";
        String slug = e.replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        return slug.isEmpty() ? "builtin" : slug;
    }
    static boolean playerOpSetting(String base) {
        if (base == null) return false;
        switch (base) {
            case "buffer_cushion_ms": case "video_decoder":
            case "decoder": case "passthrough":
            case "normalize": case "tunneling":
            case "afr": case "aspect": case "speed":
                return true;
            default: return false;
        }
    }
    static String playerOpKey(String engine, String base) {
        return "player_op_" + playerOpSlug(engine) + "_" + base;
    }
    /** Base key of a namespaced player_op key, or null. */
    static String playerOpBase(String key) {
        if (key == null || !key.startsWith("player_op_"))
            return null;
        // Suffix match: a slug may itself contain '_'.
        String[] bases = {"buffer_cushion_ms", "video_decoder",
                "decoder", "passthrough", "normalize",
                "tunneling", "afr", "aspect", "speed"};
        for (String base : bases)
            if (key.endsWith("_" + base)
                    && key.length() > 11 + base.length())
                return base;
        return null;
    }
    static boolean playerOpBool(String base) {
        return "passthrough".equals(base)
                || "normalize".equals(base)
                || "tunneling".equals(base)
                || "afr".equals(base);
    }

    /** Alt source factory kind: 0 progressive, 1 HLS,
     *  2 DASH, 3 Smooth, 4 RTSP. Declared mime wins
     *  over the address; the address test is the PATH
     *  extension only (query/fragment stripped), so
     *  .m3u8 in a token or .mp4?next=.m3u8 never
     *  builds an HLS source for a progressive file. */
    static int altSourceKind(String url, String mime) {
        String m = mime == null ? "" : mime.trim()
                .toLowerCase(java.util.Locale.US);
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi).trim();
        if (m.contains("mpegurl")) return 1;
        if (m.contains("dash")) return 2;
        if (m.contains("smoothstreaming")) return 3;
        if (m.startsWith("video/") || m.startsWith("audio/")
                || m.equals("application/octet-stream"))
            return 0;
        String u = url == null ? "" : url.trim()
                .toLowerCase(java.util.Locale.US);
        if (u.startsWith("rtsp://") || u.startsWith("rtsps://"))
            return 4;
        int cut = u.length();
        int q = u.indexOf('?'); if (q >= 0) cut = q;
        int f = u.indexOf('#');
        if (f >= 0) cut = Math.min(cut, f);
        String path = u.substring(0, cut);
        if (path.endsWith(".m3u8") || path.endsWith(".m3u"))
            return 1;
        if (path.endsWith(".mpd")) return 2;
        if (path.endsWith(".ism") || path.endsWith(".ismv")
                || path.endsWith(".isma")
                || path.contains(".ism/"))
            return 3;
        return 0;
    }

    /** ExoPlayer2 live start position: TIME_UNSET
     *  (Long.MIN_VALUE+1) = default live edge. Passing
     *  0 started HLS at the DVR window start (old
     *  scene). A real VOD resume position is kept. */
    static long exoStartPositionMs(boolean live,
            long startPosMs) {
        return live || startPosMs <= 0
                ? Long.MIN_VALUE + 1 : startPosMs;
    }

    /** IJK buffer options from the same durations the
     *  other engines get {minBuffer, maxBuffer,
     *  bufferForPlayback, bufferForPlaybackAfterRebuffer}
     *  + byte target: {maxBufferBytes, minFrames,
     *  firstHighWaterMs, nextHighWaterMs,
     *  lastHighWaterMs, maxCachedDurationMs}. Fixed
     *  15MB/25 frames ignored a manual 6s/100s size. */
    static int[] ijkBufferOptions(int[] d, int targetBytes) {
        int min = d != null && d.length > 0 ? d[0] : 0;
        int max = d != null && d.length > 1 ? d[1] : 0;
        int start = d != null && d.length > 2 ? d[2] : 0;
        int rebuffer = d != null && d.length > 3 ? d[3] : 0;
        if (max <= 0) max = 15000;
        if (min <= 0) min = Math.min(max, 5000);
        if (start <= 0) start = 1000;
        if (rebuffer <= 0) rebuffer = Math.max(start, 2000);
        int bytes = targetBytes > 0 ? targetBytes
                : 15 * 1024 * 1024;
        bytes = Math.max(1024 * 1024,
                Math.min(64 * 1024 * 1024, bytes));
        int frames = Math.max(5, Math.min(250,
                Math.round(start / 40f)));
        // last-high-water gates resume after buffering:
        // it was the full cushion (6-30s, manual 100s),
        // so IJK froze until it banked the whole cushion
        // cushion-deep, or the stall watchdog reconnected
        // first, forever. Bank size stays bytes/min-frames;
        // resume wait is the rebuffer threshold like Exo.
        return new int[]{bytes, frames,
                Math.max(100, start),
                Math.max(start, rebuffer * 2 / 3),
                rebuffer,
                max};
    }

    /** IJK A/V sync options {framedrop, maxFps,
     *  mediacodecSync, syncAvStart}. Native defaults
     *  framedrop=0 and max-fps=31: a 50/60fps channel
     *  was capped near 31fps and late HW frames were
     *  never dropped, so picture ran slow behind the
     *  (correct) voice. Drop late frames to the audio
     *  clock in HW and SW alike, allow 60fps (display
     *  rate), keep MediaCodec sync pacing HW only. */
    static int[] ijkSyncOptions(boolean videoSw) {
        return new int[]{1, 60, videoSw ? 0 : 1, 1};
    }

    /** IJK seek landed: position within tolerance of
     *  the target (or at the end for an end seek). */
    static boolean ijkSeekLanded(long targetMs, long posMs,
            long durationMs) {
        if (targetMs <= 0) return posMs >= 0;
        if (Math.abs(posMs - targetMs) <= 3000) return true;
        return durationMs > 0 && targetMs >= durationMs - 3000
                && posMs >= durationMs - 3000;
    }

    /** Extracted IJK cache identity: ABI + app version
     *  + APK size, so an update never loads last
     *  version's .so; a cached file is valid only on
     *  exact size AND CRC32 of the packaged entry. */
    static String ijkExtractDirName(String abi,
            int versionCode, long apkSize) {
        return (abi == null ? "abi" : abi) + "-v"
                + Math.max(0, versionCode) + "-"
                + Math.max(0, apkSize);
    }
    static boolean ijkCacheValid(long entrySize, long entryCrc,
            long fileSize, long fileCrc) {
        return entrySize > 0 && fileSize == entrySize
                && entryCrc >= 0 && fileCrc == entryCrc;
    }

    /** Alt silent verdict: picture advancing with NO
     *  audio track selected (decoder reported "none")
     *  is silent; genuine audio-only / Quran / a real
     *  decoder name never fire. */
    static boolean altSilentNoAudio(String audioDecoder,
            boolean hasVideo, boolean genuineAudioOnly,
            boolean quran, boolean readyOnce,
            boolean rendered, long advancingMs) {
        return readyOnce && rendered && hasVideo
                && !genuineAudioOnly && !quran
                && advancingMs >= 4000
                && "none".equals(audioDecoder);
    }

    /** Release-wait start may proceed only resumed,
     *  not user-paused, not finishing; otherwise the
     *  start stays pending for resume/unpause. */
    static boolean altReleaseWaitCanStart(boolean resumed,
            boolean userPaused, boolean finishing) {
        return resumed && !userPaused && !finishing;
    }

    static boolean altEngine(String e) {
        return ENGINE_EXOPLAYER2.equals(e)
                || ijkEngine(e);
    }

    static String[] playerMenuOpts(boolean quran, int sdk) {
        // One row per player: Exo (default), Built-in,
        // one IJK (API 23+). HW/SW + Platform/FFmpeg are
        // grid columns, never extra player rows.
        if (quran)
            return new String[]{"Built-in"};
        return new String[]{"Built-in",
                "ApplySection", "ApplyAll",
                "UseDefaults"};
    }

    /** Raw stored Apply choice, valid on any Android:
     *  the menu marker/clear must see a choice stored
     *  (or imported) even where appliedAllEngine rightly
     *  refuses to run Media3 (old Android). */
    static String storedApplyEngine(String stored) {
        // Normalised: stored Media3 reads as Exo, old
        // IJK variants read as the one IJK, so the
        // (current) marker matches the real player.
        return normalizeEngine(stored);
    }

    /** Apply exact variant (Ahmed): engine|v=hw/sw|
     *  a=platform/ffmpeg in the same Apply keys.
     *  -1 = no variant stored (old values). */
    static String applyVariantValue(String engine,
            int videoSw, int audioFfmpeg) {
        String e = normalizeEngine(engine);
        if (e.isEmpty()) return "";
        StringBuilder b = new StringBuilder(e);
        if (videoSw >= 0)
            b.append("|v=").append(videoSw == 1
                    ? "sw" : "hw");
        if (audioFfmpeg >= 0)
            b.append("|a=").append(audioFfmpeg == 1
                    ? "ffmpeg" : "platform");
        return b.toString();
    }

    static int[] parseApplyVariant(String stored) {
        int[] out = {-1, -1};
        if (stored == null) return out;
        if (stored.contains("|v=sw")) out[0] = 1;
        else if (stored.contains("|v=hw")) out[0] = 0;
        if (stored.contains("|a=ffmpeg")) out[1] = 1;
        else if (stored.contains("|a=platform"))
            out[1] = 0;
        return out;
    }

    /** Exact Player-menu row label. current marks the
     *  Apply/default state already in effect; the row
     *  stays present and tappable either way. */
    static String playerMenuLabel(String opt, String engine,
            String type, boolean modern, boolean current) {
        String mark = current ? " (current)" : "";
        if ("Built-in".equals(opt))
            return "Built-in (platform player)";
        String label = ENGINE_EGYMAYOR.equals(engine)
                ? "EgyMayor Player" : engine;
        if ("ApplySection".equals(opt))
            return "Apply " + label + " to " + type
                    + " only" + mark;
        if ("ApplyAll".equals(opt))
            return "Apply " + label
                    + " to Live, Movies, Series" + mark;
        if ("UseDefaults".equals(opt))
            return "Use default players (EgyMayor)" + mark;
        return opt == null ? "" : opt;
    }

    // Player selection grid (Ahmed): one row per player,
    // columns HW | SW and Platform | FFmpeg. A cell is
    // only offered where that player can really do it:
    // ExoPlayer2 all four (FFmpeg audio extension);
    // Built-in all four via local proxy (FFmpeg audio
    // + managed buffer) and HW-exhaustion SW probe
    // (Info never claims SW proven: MediaPlayer does
    // not report its decoder);
    // IJK HW/SW + FFmpeg audio (no platform decode).
    // Quran is audio-only: video cells disabled.
    static final int GRID_HW = 1, GRID_SW = 2,
            GRID_PLATFORM = 4, GRID_FFMPEG = 8;

    static String[] playerGridOpts(boolean quran, int sdk) {
        // Own prototype row beside Built-in (Ahmed
        // 2027-01-02), non-Quran only, this item only.
        return quran ? new String[]{"Built-in"}
                : new String[]{"Built-in", "EgyMayor"};
    }

    static int playerGridCaps(String opt, boolean quran) {
        int caps;
        if ("Built-in".equals(opt))
            caps = GRID_HW | GRID_SW | GRID_PLATFORM
                    | GRID_FFMPEG;
        else if ("EgyMayor".equals(opt))
            // Own: explicit HW/SW codec, audio always
            // external/Transform PCM. No Platform
            // passthrough cell (never fake).
            caps = GRID_HW | GRID_SW | GRID_FFMPEG;
        else if (ENGINE_EXOPLAYER2.equals(opt))
            caps = GRID_HW | GRID_SW | GRID_PLATFORM
                    | GRID_FFMPEG;
        else if (ijkEngine(opt))
            caps = GRID_HW | GRID_SW | GRID_FFMPEG;
        else caps = 0;
        if (quran && "Built-in".equals(opt))
            // Quran stays direct (no proxy): FFmpeg cell
            // is the Exo dash-switch, never fake Built-in.
            return GRID_PLATFORM;
        return quran ? caps & ~(GRID_HW | GRID_SW) : caps;
    }

    /** Clamp a HW/SW + Platform/FFmpeg pick to what the
     *  player can do: {videoSw, audioFfmpeg}, each
     *  0/1, or -1 where the dimension does not apply
     *  (Quran video). Unsupported side flips to the
     *  supported one, never a fake choice. */
    static int[] playerGridClamp(String opt, boolean quran,
            int videoSw, int audioFfmpeg) {
        int caps = playerGridCaps(opt, quran);
        int v = (caps & (GRID_HW | GRID_SW)) == 0 ? -1
                : videoSw == 1 && (caps & GRID_SW) != 0 ? 1
                : videoSw == 0 && (caps & GRID_HW) != 0 ? 0
                : (caps & GRID_SW) != 0 ? 1 : 0;
        int a = (caps & (GRID_PLATFORM | GRID_FFMPEG)) == 0
                ? -1
                : audioFfmpeg == 1
                        && (caps & GRID_FFMPEG) != 0 ? 1
                : audioFfmpeg == 0
                        && (caps & GRID_PLATFORM) != 0 ? 0
                : (caps & GRID_FFMPEG) != 0 ? 1 : 0;
        return new int[]{v, a};
    }

    /** Unsupported grid cell (Quran FFmpeg: Quran is
     *  direct Platform, no proxy): Built-in is the only
     *  player, so no dash cell switches anywhere.
     *  Always null; cell stays disabled. */
    static String[] playerGridDashSwitch(String opt,
            int col, boolean quran, int curV, int curA) {
        return null;
    }

    /** Stored Apply variant clamped to what the engine
     *  can really do. Built-in|v=sw|a=ffmpeg is real
     *  now (SW probe + proxy FFmpeg) and survives.
     *  Absent (-1) stays absent. */
    static int[] clampApplyVariant(String engine,
            boolean quran, int[] var) {
        int[] out = {-1, -1};
        if (var == null) return out;
        int[] cl = playerGridClamp(engine, quran,
                var[0] >= 0 ? var[0] : 0,
                var[1] >= 0 ? var[1] : 0);
        if (var[0] >= 0) out[0] = cl[0];
        if (var[1] >= 0) out[1] = cl[1];
        return out;
    }

    /** Info readable floor (Ahmed 2027-01-01: full
     *  screen, all info except channel name, clear
     *  readable). Facts + trace summary always show;
     *  trace events fill what remains at a readable
     *  size instead of shrinking everything to 6.5sp
     *  to cram all 40 events. Full trace stays in
     *  Error log, header says latest N of M. */
    static final float INFO_MIN_READABLE_SP = 11f;
    static final float[] INFO_SIZES_SP = {16f, 15f, 14f,
            13.5f, 13f, 12.5f, 12f, 11.5f, 11f, 10.5f,
            10f, 9.5f, 9f};

    /** Player list fits one screen, no scroll (Ahmed):
     *  row height from screen height. Chrome = dialog
     *  title + Back bar + padding; hint/head shrink away
     *  on short screens. TV 962x541dp, 5 players + 5
     *  extra rows: 37dp rows. Tall screens cap at 44dp.
     *  Short screens shrink chrome/head and rows below
     *  the old 22dp floor: the floor clipped the last
     *  rows off a 240dp-high screen (no scroll). */
    static int playerGridChromeDp(int heightDp) {
        return heightDp >= 480 ? 118
                : heightDp >= 360 ? 96 : 72;
    }
    static int playerGridRowDp(int heightDp, int rows,
                               int extras) {
        int lines = Math.max(1, rows + extras);
        int avail = heightDp - playerGridChromeDp(heightDp)
                - playerGridHintDp(heightDp)
                - playerGridHeadDp(heightDp)
                - extras * 2; // extra-row top margins
        int row = avail / lines;
        return Math.max(12, Math.min(44, row));
    }
    static int playerGridHintDp(int heightDp) {
        return heightDp >= 420 ? 18 : 0;
    }
    static int playerGridHeadDp(int heightDp) {
        return heightDp >= 420 ? 22
                : heightDp >= 300 ? 18 : 0;
    }

    /** Actual grid material {videoSw, audioFfmpeg}
     *  from the decoder really running, not the label:
     *  IJK SW variant / FFmpeg audio, Built-in SW probe
     *  / proxy FFmpeg picks, decoder
     *  name beats the requested flag. Holds are the
     *  caller's separate same-material check. */
    static int[] gridActualMaterial(String engine,
            String videoDecoder, String audioDecoder,
            boolean videoSwFallback, boolean swAudio,
            boolean safePlayer) {
        int v = "Built-in".equals(engine)
                ? (videoSwFallback ? 1 : 0)
                : actualVideoSw(videoDecoder,
                        videoSwFallback) ? 1 : 0;
        int a = ijkEngine(engine) ? 1
                : "Built-in".equals(engine)
                        ? (swAudio ? 1 : 0)
                : actualSwAudio(audioDecoder, swAudio)
                        ? 1 : 0;
        return new int[]{v, a};
    }

    /** Same player + same ACTUAL material + holds
     *  already matching the pick = no restart. A hold
     *  that differs is a change even when the picture
     *  material matches (the ladder would flip it). */
    static boolean gridSameMaterial(String picked,
            String engine, int[] grid, int[] actual,
            int holdVideoSw, int holdAudioFfmpeg) {
        if (picked == null || !picked.equals(engine))
            return false;
        if (grid == null || actual == null) return true;
        if (grid[0] >= 0 && grid[0] != actual[0])
            return false;
        if (grid[1] >= 0 && grid[1] != actual[1])
            return false;
        if (grid[0] >= 0 && holdVideoSw >= 0
                && holdVideoSw != grid[0]) return false;
        if (grid[1] >= 0 && holdAudioFfmpeg >= 0
                && holdAudioFfmpeg != grid[1]) return false;
        return true;
    }

    /** Apply-row (current) marking = what a fresh
     *  start will EFFECTIVELY use, not the runtime
     *  player: stored section wins its section, stored
     *  all counts only with no section override, a
     *  stored Media3 on old Android is not effective,
     *  defaults count only when nothing stored applies. */
    static boolean applyRowCurrent(String opt,
            String engine, String storedAll,
            String storedSection, boolean anySection,
            int sdk) {
        String all = appliedAllEngine(storedAll, sdk);
        String section = appliedAllEngine(
                storedSection, sdk);
        // Exact engine match: any stored section used
        // to mark "Apply ExoPlayer2 to Live only
        // (current)" while Built-in was stored and
        // Exo was refused (Ahmed photo).
        if ("ApplySection".equals(opt))
            return section.equals(engine);
        if ("ApplyAll".equals(opt))
            return all.equals(engine) && section.isEmpty();
        if ("UseDefaults".equals(opt))
            return all.isEmpty() && !anySection;
        return false;
    }

    static String playerGridLabel(String opt) {
        if ("EgyMayor".equals(opt))
            return "EgyMayor Player";
        if (ijkEngine(opt)) return "IJK GSY";
        return opt == null ? "" : opt;
    }

    /** Section of a kind for Apply-current-section:
     *  episode (3) is Series (2). */
    static int sectionKind(int kind) {
        return kind == 3 ? 2 : kind;
    }

    /** Setting key of the explicit Apply-current-section
     *  player. New keys: the old engine_live/movie/series
     *  picks are obsolete and dropped on update, these
     *  explicit choices are kept like engine_all. */
    static String sectionEngineKey(int kind) {
        switch (sectionKind(kind)) {
            case 0: return "engine_apply_live";
            case 1: return "engine_apply_movie";
            default: return "engine_apply_series";
        }
    }

    /** Fresh-start player, precedence: explicit
     *  Apply-current-section, then Apply-to-all, then the
     *  settled default. Quran/old Android unchanged. */
    static String engineForType(int kind, boolean quran,
            String storedAll, String storedSection, int sdk) {
        // Quran is not part of Apply: Media3 on
        // Android 8+, Built-in on old Android, always.
        // Old Android: an applied IJK (API 23+) still
        // applies; Media3/Exo stored there is
        // ineffective and falls through to default.
        if (quran) {
            String allQ = appliedAllEngine(storedAll, sdk);
            return allQ.isEmpty()
                    ? defaultEngine(kind, quran, sdk)
                    : allQ;
        }
        String section = appliedAllEngine(storedSection, sdk);
        if (!section.isEmpty()) return section;
        String all = appliedAllEngine(storedAll, sdk);
        return all.isEmpty() ? defaultEngine(kind, false, sdk)
                : all;
    }

    /** Never auto-switch engine: stall/error reconnects the
     *  same player; only the user switches, in Player menu. */
    static boolean shouldSwitchEngine(boolean quran,
            boolean autoSwitched) {
        return false;
    }

    // ---- Built-in silent audio: one-tap Media3 line ----------
    // Built-in is Android's own player: AAC/MP2 on most phones,
    // no AC3/EAC3/DTS decoder. Media3 carries our FFmpeg audio
    // extension, which decodes those. Never auto-switch: show
    // a line under the picture, user taps Switch (Ahmed).
    /** Display label for audio codecs FFmpeg-in-Media3 decodes
     *  but the platform player usually cannot; "" otherwise. */
    static String ffmpegAudioCodec(String mime) {
        if (mime == null) return "";
        String m = mime.trim().toLowerCase(java.util.Locale.US);
        if (m.equals("audio/ac3") || m.equals("audio/vnd.dolby.ac3")
                || m.equals("ac-3") || m.equals("ac3")) return "AC3";
        if (m.equals("audio/eac3") || m.equals("audio/eac3-joc")
                || m.equals("audio/vnd.dolby.eac3")
                || m.equals("audio/ec3") || m.equals("ec-3")
                || m.equals("eac3")) return "EAC3";
        if (m.startsWith("audio/vnd.dts") || m.equals("audio/dts")
                || m.equals("dts") || m.startsWith("dtsc")
                || m.startsWith("dtse") || m.startsWith("dtsh")
                || m.startsWith("dtsl")) return "DTS";
        if (m.equals("audio/true-hd") || m.equals("audio/vnd.dolby.mlp")
                || m.equals("audio/mlp") || m.equals("mlpa"))
            return "TrueHD";
        // MP1/MP2 broadcast audio (7 of 25 playable U-test
        // channels): no platform codec declares
        // audio/mpeg-L2, so Built-in could play picture
        // silent with NO one-tap line (this table was the
        // gate). Media3 decodes it (FFmpeg mp3 / platform
        // MP3 remap in the decoder selector).
        if (m.equals("audio/mpeg-l2") || m.equals("audio/mpeg-l1")
                || m.equals("mp2") || m.equals("mp1"))
            return "MP2";
        return "";
    }

    /** True only for a known FFmpeg codec with no platform
     *  decoder on this device (TVs that ship AC3 stay quiet).
     *  Unknown/AAC mime with a missing decoder is NOT trusted
     *  here: an incomplete track format would cry wolf on
     *  every channel. That case is caught by the platform's
     *  AUDIO_NOT_PLAYING / no-selected-audio-track signals. */
    static boolean audioNeedsFfmpeg(String mime,
            boolean hasPlatformDecoder) {
        return !hasPlatformDecoder
                && ffmpegAudioCodec(mime).length() > 0;
    }

    /** AUDIO_NOT_PLAYING (804) is itself the silent
     *  evidence: rescue even when the track check
     *  returns "" (unknown/unreported codec, Ahmed
     *  v204 MKV direct, Audio dash, audio track 1,
     *  no sound). null = no audio track at all:
     *  rescue cannot invent one. Preview twin
     *  already treated 804 this way; fullscreen
     *  wrongly required a known codec or API < 26. */
    static boolean audioNotPlayingRescue(String line) {
        return line != null;
    }

    /** One-tap silent-audio switch target: Built-in
     *  silent -> Exo (HW video + FFmpeg audio, not
     *  IJK SW video); Exo silent after FFmpeg flip ->
     *  IJK; IJK silent -> none (internal route). */
    static String audioSwitchTarget(String engine,
            int sdk) {
        return ""; // Built-in alone: FFmpeg proxy flip
    }

    /** Line under the picture; codec named when known. */
    static String audioNeedsFfmpegLine(String mime) {
        return audioNeedsFfmpegLine(mime, ENGINE_IJK);
    }

    static String audioNeedsFfmpegLine(String mime,
            String target) {
        // Built-in alone: FFmpeg audio inside the
        // Built-in proxy, never another player.
        String codec = ffmpegAudioCodec(mime);
        return codec.length() > 0
                ? codec + " audio: no platform decoder"
                : "Audio: no platform decoder";
    }

    // ---- FAILED_RUNTIME_CHECK recovery (Ahmed 2026-12-12) ----------
    // Quran on v0.9.36: "Reconnecting... attempt 7/8 in 12s
    // (ERROR_CODE_FAILED_RUNTIME_CHECK)". That error is a
    // deterministic internal failure (decoder/renderer/load-control
    // configuration), not a network drop: reconnecting the identical
    // player 8 times can only fail 8 times. Recovery must change
    // something material each step, then stop honestly.
    static final int RUNTIME_FLIP_DECODER = 1;
    static final int RUNTIME_SAFE_PLAYER = 2;
    static final int RUNTIME_ALT_URL = 3;
    static final int RUNTIME_GIVE_UP = 4;
    static final int RUNTIME_SPEED_RESET = 5;

    /** PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK = 1004. */
    static boolean isRuntimeCheck(int errorCode, String errorCodeName) {
        return errorCode == 1004
                || "ERROR_CODE_FAILED_RUNTIME_CHECK".equals(errorCodeName);
    }

    /** Next materially-different recovery step, in order.
     *  Speed != 1 is tried first on the FULL player at 1.00x:
     *  plain changed speed AND player together, so it never
     *  proved which one failed (Ahmed video 2026-12-16). */
    static int runtimeRecoveryStep(boolean decoderFlipDone,
            boolean safePlayerDone, boolean altUrlDone,
            boolean hasAltUrl, boolean speedSuspect,
            boolean speedResetDone) {
        if (speedSuspect && !speedResetDone)
            return RUNTIME_SPEED_RESET;
        if (!safePlayerDone) return RUNTIME_SAFE_PLAYER;
        if (hasAltUrl && !altUrlDone) return RUNTIME_ALT_URL;
        return RUNTIME_GIVE_UP;
    }

    /** Audio decoder order. Auto (default): platform decoder
     *  first, FFmpeg fallback only for codecs the platform
     *  cannot decode (AC3/EAC3/DTS/TrueHD on boxes without
     *  them). FFmpeg-first for EVERYTHING (the old default)
     *  put plain AAC through software decode on a weak box:
     *  the audio clock paces video, so FHD live was not smooth
     *  on Media3 while Built-in (platform AAC, same hardware
     *  video decoder) was smooth, and tunneling could never
     *  engage. The silent/runtime decoder flip still rescues
     *  a platform decoder that fails, within the 3 retries. */
    /** Initial FFmpeg-first audio: only an explicit
     *  "FFmpeg first" setting. Auto = platform first
     *  with FFmpeg fallback/flip (extension mode). */
    static boolean swAudioFor(boolean quran,
            String decoderSetting) {
        return "Transform first".equals(decoderSetting)
                || "FFmpeg first".equals(decoderSetting);
    }

    // ---- video decoder choice (Smarters HW/SW lesson) -------------
    /** Auto: hardware first, per-file software fallback on
     *  failure (learned). Hardware: never software. Software:
     *  always software video (the IJK default that plays
     *  channels a vendor hardware decoder flickers on).
     *  Visible in player MENU; preview follows the same
     *  setting (Ahmed: preview linked with live settings). */
    static final String[] VIDEO_DECODER_VALUES = {
            "Auto", "Hardware", "Software"};

    static String videoDecoderLabel(String stored) {
        for (String v : VIDEO_DECODER_VALUES)
            if (v.equals(stored)) return v;
        return "Auto";
    }

    /** Software video for this item under the setting. */
    static boolean videoSwFor(String setting, boolean learnedSw) {
        if ("Software".equals(setting)) return true;
        if ("Hardware".equals(setting)) return false;
        return learnedSw;
    }

    /** Ladder may flip hardware -> software only in Auto:
     *  Hardware is the user's explicit pick, Software is
     *  already software. */
    static boolean videoSwFlipAllowed(String setting) {
        return !"Hardware".equals(setting)
                && !"Software".equals(setting);
    }

    // ---- video decoder fallback (Allwinner theory) ----------------
    // setEnableDecoderFallback(true) only falls to the next decoder
    // when decoder *initialisation* fails. A vendor hardware decoder
    // that initialises, then fails decoding / runtime-checks / shows
    // black, was retried unchanged and died. Per file: try hardware
    // first; on a video-decoder failure rebuild that item with the
    // software video decoder (hardware excluded when software
    // exists), inside the same 3-retry budget, same engine.
    /** PlaybackException decoder codes 4001-4006. */
    static boolean isDecoderFailure(int errorCode, String errorCodeName) {
        if (errorCode >= 4001 && errorCode <= 4006) return true;
        return errorCodeName != null
                && (errorCodeName.startsWith("ERROR_CODE_DECODER_")
                    || errorCodeName.startsWith("ERROR_CODE_DECODING_"));
    }

    /** Decoder failure is about video, not audio: cause text naming
     *  an audio mime only (AC3/AAC...) must not flip the video
     *  decoder; unknown cause on a video item is treated as video. */
    /** Decoder NAME in cause text: MediaCodecDecoderException
     *  message is "Decoder failed: c2.android.mp3.decoder"
     *  with NO mime, so mime-only classification called an
     *  audio failure video (photo 2026-12-31: platform MP3
     *  IllegalState, audio suspect never set, same HW+MP3
     *  retry). Names carry audio/video or codec tokens. */
    static boolean audioDecoderNameInCause(String c) {
        return c.contains("audio.decoder")
                || c.contains(".mp3.decoder")
                || c.contains("-mp3") || c.contains("-mp2")
                || c.contains("-aac") || c.contains("-ac3")
                || c.contains("-eac3") || c.contains("-dts")
                || c.contains("audio.codec");
    }

    static boolean videoDecoderNameInCause(String c) {
        return c.contains("video.decoder")
                || c.contains(".avc.decoder")
                || c.contains(".hevc.decoder")
                || c.contains("-h264") || c.contains("-hevc")
                || c.contains("video.codec");
    }

    static boolean videoDecoderFailure(int errorCode,
            String errorCodeName, String causeText) {
        if (!isDecoderFailure(errorCode, errorCodeName)) return false;
        String c = causeText == null ? ""
                : causeText.toLowerCase(java.util.Locale.US);
        if (c.contains("video/")
                || videoDecoderNameInCause(c)) return true;
        if (c.contains("audio/")
                || audioDecoderNameInCause(c)) return false;
        return true;
    }

    /** AudioTrack itself could not open/write (5001-5004):
     *  the sink configuration was rejected -- tunneling or
     *  passthrough AudioTrack, or a channel count the box
     *  cannot open (5.1 movie on a stereo box). NOT a decoder
     *  code (4001-4006), so it used to fall through to the
     *  form/UA ladder: MKV movie -> alternate HLS form
     *  (manifest malformed) -> UA -> HLS again -> dead, while
     *  the audio sink was never changed (Ahmed video
     *  2026-12-16, Descendants MKV). */
    static boolean isAudioTrackFailure(int errorCode,
            String errorCodeName) {
        return (errorCode >= 5001 && errorCode <= 5004)
                || (errorCodeName != null
                    && errorCodeName.startsWith(
                        "ERROR_CODE_AUDIO_TRACK_"));
    }

    /** Decoder failure is about audio: cause text naming an
     *  audio mime and no video mime, or an AudioTrack failure
     *  (cause need not name a mime). The rescue changes the
     *  audio sink/decoder inside the 3 retries; form/UA
     *  retries cannot fix a sink/decoder that rejects the
     *  audio stream. */
    static boolean audioDecoderFailure(int errorCode,
            String errorCodeName, String causeText) {
        if (isAudioTrackFailure(errorCode, errorCodeName))
            return true;
        if (!isDecoderFailure(errorCode, errorCodeName)) return false;
        String c = causeText == null ? ""
                : causeText.toLowerCase(java.util.Locale.US);
        return (c.contains("audio/")
                || audioDecoderNameInCause(c))
                && !c.contains("video/")
                && !videoDecoderNameInCause(c);
    }

    /** HLS manifest itself is malformed (3002): that URL form
     *  is proven bad for this item. Retrying it again after a
     *  UA rotation (which used to reset the form state) only
     *  burns another of the 3 retries on the same malformed
     *  manifest (Ahmed video 2026-12-16). */
    static boolean isManifestMalformed(int errorCode,
            String errorCodeName) {
        return errorCode == 3002
                || "ERROR_CODE_PARSING_MANIFEST_MALFORMED"
                        .equals(errorCodeName);
    }

    /** Container itself unparseable/unsupported (3001/3003,
     *  manifest unsupported 3004): the bytes served for this
     *  URL form are not that form -- e.g. series episode
     *  forced to .ts by TS only, panel serves no TS for VOD
     *  (Ahmed video 2026-12-16, dead after 3 retries on
     *  Media3, UA retries on the same .ts). The form is
     *  proven bad; escape it (nextRescueFmt) before any UA
     *  rotation, which cannot change the bytes. Manifest
     *  malformed (3002) keeps its own handling above. */
    static boolean isContainerParsingFailure(int errorCode,
            String errorCodeName) {
        if (errorCode == 3001 || errorCode == 3003
                || errorCode == 3004) return true;
        return errorCodeName != null
                && (errorCodeName.contains("PARSING_CONTAINER")
                    || errorCodeName.equals(
                        "ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED"));
    }

    // Audio rescue steps, in order, inside the 3 retries.
    // Each changes one material audio thing; form/UA never
    // runs while an audio step remains.
    static final int AUDIO_RESCUE_NONE = 0;
    static final int AUDIO_RESCUE_SINK = 1; // tunneling/passthrough off
    static final int AUDIO_RESCUE_FLIP = 2; // platform <-> FFmpeg
    static final int AUDIO_RESCUE_SAFE = 3; // plain player, default sink
    static final int AUDIO_RESCUE_STEREO = 4; // stereo track only

    /** Next audio rescue step. sinkSuspect = tunneling was
     *  actually allowed on this attempt, or passthrough is on:
     *  both open a special AudioTrack that can be rejected
     *  while plain PCM stereo would play. Stereo is last:
     *  when the sink was never suspect, flip + plain spend
     *  only 2 of the 3 retries, and the remaining one must
     *  change the audio configuration (stereo track, full
     *  player, tunneling/passthrough off), not fall through
     *  to form/UA retries that re-open the same rejected
     *  surround AudioTrack and die (Ahmed 2026-12-16). */
    static int audioRescueStep(boolean sinkSuspect,
            boolean sinkDone, boolean flipDone, boolean safeDone) {
        return audioRescueStep(sinkSuspect, sinkDone, flipDone,
                safeDone, true);
    }

    static int audioRescueStep(boolean sinkSuspect,
            boolean sinkDone, boolean flipDone, boolean safeDone,
            boolean stereoDone) {
        if (sinkSuspect && !sinkDone) return AUDIO_RESCUE_SINK;
        // No platform<->FFmpeg flip inside Exo: audio
        // follows engine (IJK is the FFmpeg player).
        // Sink suspect: sink + flip already spent 2 of the 3
        // retries, so stereo must come before plain or it is
        // unreachable (4-step ladder, 3-retry budget) and a
        // surround track the box rejects dies exhausted
        // without ever trying the stereo track. Plain after
        // sink-off + flip changes the least. Sink never
        // suspect keeps flip -> plain -> stereo (fits in 3).
        if (sinkSuspect && !stereoDone) return AUDIO_RESCUE_STEREO;
        if (!safeDone) return AUDIO_RESCUE_SAFE;
        if (!stereoDone) return AUDIO_RESCUE_STEREO;
        return AUDIO_RESCUE_NONE;
    }

    /** One-tap switch target when dead after the 3 retries,
     *  or "" when switching cannot help. Decoder/container/
     *  audio rejection is engine-specific (Built-in error
     *  -38/0 on a series episode Media3 then played; Media3
     *  AudioTrack init Built-in's platform downmix opens):
     *  offer the other player as ONE tap on the dead screen
     *  instead of only telling Ahmed to find the Player
     *  menu. Never auto-switch (his rule): he taps, or not.
     *  HTTP/network death is server-side, both engines get
     *  the same refusal, so no switch line there. Quran is
     *  Media3-only, never offered Built-in. */
    static String deadSwitchTarget(String engine, String why,
            boolean quran) {
        return deadSwitchTarget(engine, why, quran, false);
    }

    /** vod = movie/series/episode/catch-up (not live, not
     *  Quran): a VOD death by start timeout, stall or
     *  stream-ended with no decoder ever up is still
     *  engine-specific evidence (Built-in hanging on an
     *  MKV it cannot parse never raises an error to match
     *  above, so no switch line showed and the only way
     *  out was hunting the Player menu). Live timeout/
     *  stall stays server-side: no line. */
    static String deadSwitchTarget(String engine, String why,
            boolean quran, boolean vod) {
        return deadSwitchTarget(engine, why, quran, vod,
                IJK_MIN_SDK);
    }

    static String deadSwitchTarget(String engine, String why,
            boolean quran, boolean vod, int sdk) {
        return ""; // Built-in alone, no switch target
    }

    // ---- proven engine need: mark, never pre-pick ----------
    // Learned from the other agent's three ideas, adapted to
    // Ahmed's settled rules: no Auto player, no learned
    // engine, no auto-switch (2026-12-16). So the engine is
    // NEVER picked before start from a remembered codec --
    // that is auto-switch by another name and would override
    // his per-type pick. What is good: say it at once when
    // proven, and mark the row so he sees it before pressing.
    // A mark is written only on proof: Built-in reporting an
    // audio codec it has no decoder for (Media3/FFmpeg can),
    // or one engine dead engine-specifically AND the other
    // then playing healthy (candidate -> confirmed below).
    // Dead alone proves nothing about the other engine.
    /** Row label for a CONFIRMED engine need; "" otherwise. */
    static String needsEngineLabel(String confirmed) {
        return "";
    }

    /** Stored needs value after a healthy play on engine:
     *  "try:X" + healthy X confirms "X"; healthy on the
     *  OTHER engine clears candidate AND confirmed alike
     *  (that engine now proves it plays this item, so
     *  "X only" is stale). Callers gate this on the same
     *  audio/silent proof as the candidate path
     *  (fullscreen: healthyProof + no silent line up;
     *  preview: frame proof + no silent line + probe
     *  not silent), so picture alone on Built-in still
     *  cannot clear a Media3-audio mark. Healthy on X
     *  keeps the confirmed X mark. */
    static String needsAfterHealthy(String stored, String engine) {
        return "";
    }

    /** Dead-screen switch target when the OTHER engine
     *  is proven for this item (confirmed needs mark, or
     *  sustained healthy proof recorded on that engine):
     *  always offer the one tap, whatever the death text
     *  (live timeout/HTTP death hid the line on a channel
     *  Built-in plays and Media3 does not). Never an
     *  auto-switch; Quran/old-Android rules unchanged.
     *  No proof: the engine-specific rule above. */
    static String deadSwitchTarget(String engine, String why,
            boolean quran, boolean vod, int sdk,
            String provenOther) {
        return ""; // Built-in alone, no switch target
    }

    /** Preview dead title naming both engines when the death
     *  is engine-specific (fullscreen already does); ""
     *  keeps the plain dead title for server-side death. */
    static String previewDeadLine(String engine, String why,
            int sdk) {
        return previewDeadLine(engine, why, sdk, "");
    }

    static String previewDeadLine(String engine, String why,
            int sdk, String provenOther) {
        String target = deadSwitchTarget(engine, why, false,
                false, sdk, provenOther);
        if (target.isEmpty()) return "";
        return engine + " cannot play this preview"
                + " · OK for fullscreen, switch to "
                + target + " there";
    }

    /** Channel cap to claim in our AudioCapabilities.
     *  Passthrough OFF (decoded PCM): stereo, always. The
     *  "device-true" cap was not true: on Android 9
     *  AudioCapabilities.getCapabilities reads the HDMI plug
     *  intent, whose MAX_CHANNEL_COUNT defaults to 10 when
     *  absent (verified in shipped Media3 1.8.1), so a TV
     *  reporting 8 made the sink open a 5.1/7.1 LPCM
     *  AudioTrack the box rejects --
     *  ERROR_CODE_AUDIO_TRACK_INIT_FAILED, retry 1/3
     *  "without tunneling/passthrough", same surround track
     *  re-opened (Ahmed screenshot 2026-12-16). Surround PCM
     *  now downmixes to stereo in the sink, like Built-in
     *  on a stereo TV; encoded surround is the passthrough
     *  setting's job. Passthrough ON: device cap (clamped
     *  2..8, unknown = stereo) for the encoded track. */
    static int audioMaxChannels(int deviceMax,
            boolean passthrough) {
        if (!passthrough) return 2;
        if (deviceMax <= 0) return 2;
        return deviceMax < 2 ? 2 : deviceMax > 8 ? 8 : deviceMax;
    }

    /** Built-in (MediaPlayer) error on a FORCED form before
     *  it ever became ready: the form is suspect whatever
     *  the code -- -38, but also 1/UNKNOWN with -1004 (IO),
     *  -1007 (malformed), -1010 (unsupported) when the panel
     *  does not serve a movie as .ts. Only -38 escaped, so
     *  TS first movies burned UA/reconnect retries on the
     *  same dead form and died (Ahmed 2026-12-16). Error
     *  after ready on the URL as given proves nothing. */
    static boolean builtInFormSuspect(int what,
            boolean readyOnce, boolean forcedDiffers) {
        return forcedDiffers && (!readyOnce || what == -38);
    }

    /** Platform MediaPlayer state contract: position,
     *  duration, tracks, speed, start/pause/seek are only
     *  valid once onPrepared fired. Calling them while
     *  Preparing is undefined, in Idle-after-reset/Error
     *  it transfers the player to Error and fires
     *  onError -38/0 (INVALID_OPERATION) -- our 250ms
     *  watchdog polling getCurrentPosition/getDuration/
     *  isPlaying on a preparing Built-in player could
     *  kill every attempt before ready, live and VOD,
     *  whatever form/UA the ladder tried (Ahmed
     *  2026-12-17: Built-in plays nothing, -38/0 on
     *  every retry). His other app guards pos/dur/
     *  playing behind its ready flag; same rule here,
     *  preview and fullscreen, carry included. */
    static boolean builtInStateCallAllowed(boolean prepared) {
        return prepared;
    }

    /** Human label for a Built-in onError pair, for the
     *  retry/dead message and Error log: -38/0 alone
     *  told Ahmed nothing. Codes are Android's
     *  MediaPlayer constants; -38 is the native
     *  INVALID_OPERATION status stagefright/vendor
     *  players report for an invalid-state call, a
     *  deleted surface, or a source it cannot open. */
    static String builtInErrorLabel(int what, int extra) {
        String kind;
        if (what == -38) kind = "invalid operation";
        else if (what == 100) kind = "media server died";
        else if (what == 200) kind = "not valid for progressive playback";
        else if (extra == -1004) kind = "I/O error";
        else if (extra == -1007) kind = "malformed stream";
        else if (extra == -1010) kind = "unsupported format";
        else if (extra == -110) kind = "timed out";
        else kind = "unknown";
        return "Built-in player error " + what + "/" + extra
                + " (" + kind + ")";
    }

    /** Mime to query platform decoders with when the stream
     *  mime has none. MPEG audio Layer I/II (MP1/MP2, the SD
     *  broadcast audio): panels/TS label it audio/mpeg-L2,
     *  but platform codecs declare only audio/mpeg (MP3) --
     *  the same decoder Built-in configures as audio/mpeg
     *  and plays MP2 through smoothly. Media3 has no MP2
     *  alternative-mime mapping, so it fell to FFmpeg
     *  software audio even after hardware-first: audio clock
     *  paced SD live unevenly (flicker, Ahmed 2026-12-16),
     *  tunneling could not engage. Querying audio/mpeg
     *  returns the platform MP3 decoder infos, whose
     *  codecMimeType (audio/mpeg) is what Media3 configures
     *  the codec with. Everything else queries as-is. */
    static String decoderQueryMime(String mime) {
        if (mime == null) return null;
        String m = mime.trim().toLowerCase(java.util.Locale.US);
        if (m.equals("audio/mpeg-l2") || m.equals("audio/mpeg-l1")
                || m.equals("audio/x-mpeg-l2"))
            return "audio/mpeg";
        return mime;
    }

    /** Decoder-info queries in order, "mime|1" = tunneling
     *  required, "mime|0" = any. Exact mime first, then
     *  exact non-tunneling, then the remapped query mime
     *  (MP2 -> audio/mpeg), and FINAL the remapped
     *  non-tunneling query: MP2 + tunneling asked
     *  L2/tunneling, L2/any, mpeg/tunneling and stopped
     *  -- platform MP3 decoders are not tunneling
     *  decoders, so the list came back empty and the
     *  track was unsupported instead of playing
     *  untunneled like Built-in. Deduped, order kept. */
    static String[] decoderQueryAttempts(String mime,
            boolean tunneling) {
        java.util.ArrayList<String> out =
                new java.util.ArrayList<>(4);
        if (mime == null) return new String[0];
        addAttempt(out, mime, tunneling);
        if (tunneling) addAttempt(out, mime, false);
        String query = decoderQueryMime(mime);
        if (query != null && !query.equals(mime)) {
            addAttempt(out, query, tunneling);
            if (tunneling) addAttempt(out, query, false);
        }
        return out.toArray(new String[0]);
    }

    private static void addAttempt(
            java.util.ArrayList<String> out, String mime,
            boolean tunneling) {
        String a = mime + "|" + (tunneling ? "1" : "0");
        if (!out.contains(a)) out.add(a);
    }

    /** Software (Google/Android or softwareOnly) video decoder. */
    static boolean softwareVideoDecoder(String name,
            boolean softwareOnly, boolean hardwareAccelerated) {
        String n = name == null ? ""
                : name.toLowerCase(java.util.Locale.US);
        return softwareOnly || !hardwareAccelerated
                || n.startsWith("omx.google") || n.startsWith("c2.android");
    }

    /** Decoder order: hardware-first normally (vendor, other HW,
     *  other, software last); software-first after a per-file
     *  hardware failure. */
    static int videoDecoderRank(String name, boolean softwareOnly,
            boolean hardwareAccelerated, boolean vendor,
            boolean softwareFirst) {
        boolean sw = softwareVideoDecoder(name, softwareOnly,
                hardwareAccelerated);
        if (softwareFirst) return sw ? 0 : hardwareAccelerated ? 2 : 1;
        if (sw) return 3;
        if (vendor && hardwareAccelerated) return 0;
        if (hardwareAccelerated) return 1;
        return 2;
    }

    /** Try order for video decoders at init: hardware first
     *  in Auto/Hardware even when Media3's declared-capability
     *  check (profile/level, size/rate) demotes the vendor
     *  decoder below software. Vendor caps under-declare on
     *  real boxes: HEVC Main L4.1 HDR channel, hardware
     *  decoder filtered out before init, c2.android software
     *  HEVC picked, 580 frames dropped with 21s buffered and
     *  audio fine (Ahmed photo 2026-12-22); other apps try
     *  the hardware decoder and play it. Init failure still
     *  falls back to software in the same renderer, decode
     *  failure/black still flips software in the ladder, so
     *  hardware-first can only cost the init attempt.
     *  Software pick / per-file software fallback: software
     *  first, unchanged. */
    static int decoderTryRank(String name, boolean softwareOnly,
            boolean hardwareAccelerated, boolean vendor,
            boolean softwareFirst) {
        return videoDecoderRank(name, softwareOnly,
                hardwareAccelerated, vendor, softwareFirst);
    }

    /** Built-in retry opens a FRESH MediaPlayer instance:
     *  the pooled instance reset() after a wedged HEVC
     *  decoder/extractor can fail every retry identically
     *  (same instance, same -38/hang on TS and HLS), while
     *  a fresh instance in another app opens the channel.
     *  First attempt keeps the pool (fast start, no
     *  recreate hang); only a counted retry pays recreate,
     *  inside backoff, same engine/form/UA ladder. */
    static boolean freshBuiltInOnRetry(boolean builtIn,
            boolean countedRetry) {
        return builtIn && countedRetry;
    }

    /** Hardware decoder name already initialised (black-screen /
     *  start-timeout suspect), not a software one. */
    static boolean hardwareDecoderName(String name) {
        return name != null && name.length() > 0
                && !softwareVideoDecoder(name, false, true);
    }

    /** Actual decoder kind for the info line/box (Ahmed: show
     *  audio + video decoder, hardware/software, player).
     *  FFmpeg and Google/Android codecs decode in software;
     *  vendor OMX/C2 codecs (Allwinner, QCOM...) are hardware.
     *  Unknown/empty stays blank, never guessed. */
    static String decoderKind(String name) {
        if (name == null || name.length() == 0) return "";
        String n = name.toLowerCase(java.util.Locale.US);
        if (n.contains("ffmpeg") || n.startsWith("omx.google")
                || n.startsWith("c2.android") || n.contains(".sw."))
            return "Software";
        if (n.startsWith("omx.") || n.startsWith("c2."))
            return "Hardware";
        return "";
    }

    /** "OMX.allwinner.video.decoder.avc (Hardware)" for info. */
    static String decoderLabel(String name) {
        if (name == null || name.length() == 0) return "—";
        String kind = decoderKind(name);
        return kind.length() == 0 ? name : name + " (" + kind + ")";
    }

    /** Decoder name across a new attempt: Media3 reuses the
     *  same MediaCodec decoder on zap/retry when the format is
     *  unchanged and then never refires decoder-initialized,
     *  so clearing the name every attempt blanked the V/A
     *  lines on exactly the flickering/retrying streams Ahmed
     *  was inspecting. Same player + same item (retry) = same
     *  decoder until analytics says otherwise; a rebuilt player
     *  or a zap to another item starts blank (keeping it showed
     *  the previous channel's decoder/codec on the new one until
     *  init, and forever if the new one died first; the tracks
     *  resolver refills the blank on zap). */
    static String decoderNameAfterAttempt(String old,
            boolean samePlayerInstance, boolean sameItem) {
        return samePlayerInstance && sameItem && old != null
                ? old : "";
    }

    /** AFR mode switch only when the pick is not already the
     *  current mode: re-applying it on every tracks/size
     *  callback re-triggers the HDMI mode change (blank/
     *  flicker) mid-play. Compare against CURRENT, not the
     *  last applied id: if the system dropped our forced mode
     *  (focus/PiP/orientation), pick == applied but current
     *  differs and the switch must run again. */
    static boolean afrSwitchNeeded(int pickModeId,
            int currentModeId) {
        return pickModeId > 0 && pickModeId != currentModeId;
    }

    /** Start/response time for the top bar's FIRST line, beside
     *  the clock (Ahmed). Empty until playback is ready. */
    static String startLabel(String start) {
        return start == null || start.length() == 0
                ? "" : "start " + start;
    }

    /** Played time for the top bar first line beside
     *  start + clock (Ahmed): actual advancing time
     *  this open, pause/buffer/reconnect excluded.
     *  -1 = not started yet, empty. M:SS, H:MM:SS
     *  past an hour. */
    static String playedTime(long playedMs) {
        long s = Math.max(0, playedMs) / 1000;
        long h = s / 3600, m = s % 3600 / 60, sec = s % 60;
        return h > 0
                ? String.format(java.util.Locale.US,
                        "%d:%02d:%02d", h, m, sec)
                : String.format(java.util.Locale.US,
                        "%d:%02d", m, sec);
    }

    static String playedLabel(long playedMs) {
        return playedMs < 0 ? ""
                : "played " + playedTime(playedMs);
    }

    /** Top-bar details below the title (Ahmed: full details
     *  visible, fewer lines). Resolution + player + type share
     *  one short line; V and A decoders share the next logical
     *  line, full, wrapping in the TextView if needed (never
     *  ellipsised). Empty parts are skipped. */
    static String playerInfoLines(String engine, String videoLabel,
            String audioLabel, String resolution, String type) {
        StringBuilder sb = new StringBuilder();
        // Ahmed layout: line 1 title + start/response + clock,
        // line 2 "1280x720 · ExoPlayer2 2.19.1 · Live", line 3
        // "V: ... · A: ..." full, wrap if needed.
        StringBuilder head = new StringBuilder();
        for (String p : new String[]{resolution, engine, type}) {
            if (p == null || p.length() == 0) continue;
            if (head.length() > 0) head.append(" · ");
            head.append(p);
        }
        StringBuilder decoders = new StringBuilder();
        if (videoLabel != null && videoLabel.length() > 0)
            decoders.append("V: ").append(videoLabel);
        if (audioLabel != null && audioLabel.length() > 0) {
            if (decoders.length() > 0) decoders.append(" · ");
            decoders.append("A: ").append(audioLabel);
        }
        String[] parts = {head.toString(), decoders.toString()};
        for (String p : parts) {
            if (p == null || p.length() == 0) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(p);
        }
        return sb.toString();
    }

    /** Top-bar V label (Ahmed: V A decoder, SW/HW shown).
     *  Built-in/MediaPlayer does not report the decoder it
     *  picked on his box (Info showed V decoder —), so when
     *  no decoder name is known the applied mode is shown:
     *  HW, or SW probe with the held-HW count. A known
     *  decoder name wins and carries its HW/SW kind. */
    static String topBarVideoLabel(String decoderName,
            boolean videoSw, int swProbeHeld) {
        if (decoderName != null && decoderName.length() > 0)
            return decoderLabel(decoderName);
        if (!videoSw) return "HW";
        return swProbeHeld > 0
                ? "SW probe (" + swProbeHeld + " HW held)"
                : "SW probe";
    }

    /** Top-bar A label: SW transform when the proxy is
     *  transforming (or Transform is the applied pick and
     *  the proxy has not registered the track yet), else
     *  Platform, with codec/mime and decoder name when
     *  known. Never blank: Ahmed must see A HW/SW state
     *  in the top bar even when Built-in reports nothing. */
    static String topBarAudioLabel(String audioMime,
            String decoderName, boolean transformActive,
            boolean transformPicked, String proxyCodec) {
        String codec = proxyCodec != null
                && proxyCodec.length() > 0 ? proxyCodec
                : audioMime != null && audioMime.length() > 0
                        ? audioMime.replace("audio/", "") : "";
        if ("ac3".equals(codec)) codec = "AC3";
        else if ("eac3".equals(codec)) codec = "EAC3";
        else if ("mpeg-L2".equals(codec)) codec = "MP2";
        else if ("mp4a-latm".equals(codec)) codec = "AAC";
        else if ("vnd.dts".equals(codec)) codec = "DTS";
        StringBuilder sb = new StringBuilder();
        if (transformActive || transformPicked) {
            sb.append("SW transform");
            if (codec.length() > 0)
                sb.append(' ').append(codec)
                        .append(" \u2192 AAC");
        } else {
            sb.append("Platform");
            if (codec.length() > 0)
                sb.append(' ').append(codec);
        }
        if (decoderName != null && decoderName.length() > 0
                && !transformActive)
            sb.append(" / ").append(decoderLabel(decoderName));
        return sb.toString();
    }

    /** Only absolute http(s) audio links may reach the player: a
     *  relative/empty mp3quran link (missing base in a cached
     *  catalogue) fails inside Media3 as a runtime check and then
     *  reconnect-loops. Reject it before launch instead. */
    static boolean playableAudioUrl(String url) {
        if (url == null) return false;
        String u = url.trim();
        return (u.startsWith("https://") || u.startsWith("http://"))
                && u.length() > 10 && u.indexOf(' ') < 0;
    }

    /**
     * How long an attempt may take to become ready before the ladder
     * tries the next form/engine. Was a flat 25 s: a dead form made
     * the user watch "Loading…" for 25 s before anything else was
     * even tried. Live first attempt gets the most patience (cold
     * DNS/TLS), later attempts less (connection already warm).
     */
    /** HW no-frame escape verdict (Ahmed v228 photo:
     *  SW FFmpeg rendered6 fed150 dropped140 queueV561
     *  buffered22.1, LATM PCM0): queue full + banked
     *  seconds prove delivery; signal is clock/feed/
     *  audio-death, NOT HW decoder dead. Escaping HW
     *  to SW/FFmpeg restarted, lost bank, CPU late
     *  drops. Escape only fed, no render, queue near
     *  empty, little banked, surface valid, 5s. */
    static boolean egyNoFrameEscape(int fedV, int rendered,
            int decoded, int queueV, long bufferedMs,
            boolean surfaceValid, long elapsedMs,
            boolean hwProven) {
        // v239 hang photo: SW c2.avc 1080p50 fed294
        // rendered16 dropped124 queueV450. Rendered
        // resets every session restart, so HW proven
        // last session escaped on a slow first frame;
        // frames decoded then late-dropped also read
        // rendered0. Escape only true no-output:
        // nothing decoded, HW never proven this item.
        return surfaceValid && fedV > 30 && rendered == 0
                && decoded == 0 && !hwProven
                && queueV < 30 && bufferedMs < 3000
                && elapsedMs > 5000;
    }
    /** Stage advance verdict (v239): HW proven or
     *  frames decoded = transient codec/surface
     *  fail, retry same stage once; second
     *  consecutive fail = true HW fail, advance.
     *  SW 1080p50 cannot render realtime on H_BOX,
     *  wrong escape = hang queue full. */
    static boolean egyStageAdvance(int stage,
            boolean hwProven, int decoded,
            int stageFails) {
        if (stage >= 2) return false;
        if ((hwProven && stage == 0) || decoded > 0)
            return stageFails >= 1;
        return true;
    }
    /** Heal wrong SW escape (v239): HW proven,
     *  not explicit SW, SW queue full + render
     *  stall = revert HW once, never ping-pong. */
    static boolean egyRevertHw(int stage,
            boolean hwProven, boolean explicitSw,
            int queueV, long stallMs, int reverts) {
        return stage == 1 && hwProven && !explicitSw
                && queueV >= 300 && stallMs > 3000
                && reverts == 0;
    }
    /** Live-edge drop (v239): pending frame far
     *  behind clock with banked queue = decoder
     *  cannot keep up (SW 1080p50) or stall.
     *  Drop queued to keyframe near edge, never
     *  resync clock back into full queue, never
     *  block demux/audio behind full video queue. */
    static boolean egyLiveEdgeDrop(boolean live,
            long pendingPtsUs, long posUs, int queueV) {
        return egyLiveEdgeDrop(live, pendingPtsUs,
                posUs, queueV, Long.MAX_VALUE);
    }
    /** Consumer edge drop stall guard (Ahmed v241
     *  AVC LATM fed150 rendered116 dropped1783
     *  edge1374 queueV50 A900 buffered21.9
     *  drift-2332 total22.8): pending 1-2s late
     *  with banked queue mass-dropped whole GOPs
     *  to keyframe while HW was rendering; each
     *  drop broke decode, fed stalled, clock ran,
     *  next pending late again. Exo drops late
     *  frames individually, never GOP-to-edge on
     *  a progressing decoder. Edge drop only
     *  render-stalled >1.5s (v239 SW hang) or
     *  pending >5s late (true stall/surface). */
    static boolean egyLiveEdgeDrop(boolean live,
            long pendingPtsUs, long posUs, int queueV,
            long renderStallMs) {
        if (!live) return false;
        long lateUs = posUs - pendingPtsUs;
        boolean bankedLate = (queueV >= 30
                && lateUs > 2000000)
                || (queueV >= 100 && lateUs > 1000000);
        return bankedLate
                && (renderStallMs > 1500
                        || lateUs > 5000000);
    }
    /** Producer queue-full verdict (v241 root):
     *  proxy ring banks cushion ~29s, serves
     *  unpaced; demux read bank instantly, queues
     *  V450 (9s@50fps) / A900 filled, producer
     *  dropped non-key + trimmed GOPs (edge1374)
     *  and audio oldest (drift-2332). Exo/Shamel
     *  LoadControl backpressures loader at max
     *  buffer, never drops samples. Block demux
     *  (ring fills, upstream parks, bank kept);
     *  drop only consumer stalled 4s with queue
     *  full (v239 SW hang escape), never paused
     *  or buffering hold (bank is the point). */
    static boolean egyQueueFullDrop(boolean live,
            boolean paused, boolean buffering,
            long fullNoProgressMs) {
        return live && !paused && !buffering
                && fullNoProgressMs >= 4000;
    }
    /** Surface-swap codec recovery (Ahmed v238
     *  preview working/fullscreen black HEVC LATM
     *  Playing video IllegalStateException HW hevc
     *  fed83 rendered80 queueV165 drift-2512):
     *  preview surface destroyed, UI-thread
     *  setOutputSurface raced video-loop
     *  dequeue/release on OMX codec, IllegalState
     *  killed video loop, demux/audio kept running,
     *  queue grew, black. IllegalState with a valid
     *  new surface = recreate codec same stage/session
     *  (no reconnect, no SW escape), drop to keyframe.
     *  Invalid surface = wait, never verdict. Cap
     *  consecutive recovers without a rendered frame
     *  so a truly dead codec still ladders. */
    static boolean egySurfaceRecover(boolean illegalState,
            boolean surfaceValid, int rendered,
            int recoversSinceRender) {
        return illegalState && surfaceValid
                && recoversSinceRender < 3;
    }
    /** Played-time delta (Ahmed v238 played
     *  499686:40:02): egyTick added now-egyLastTickMs
     *  unbounded, adopt path never seeded
     *  egyLastTickMs (0), first tick added epoch ms.
     *  Unseeded/backwards = 0, cap 2s per tick like
     *  Built-in tickDelta. */
    static long playedDeltaMs(long lastMs, long nowMs) {
        if (lastMs <= 0 || nowMs <= lastMs) return 0;
        return Math.min(2000, nowMs - lastMs);
    }
    /** Upstream timeouts (v239 HEVC LATM V0 A0
     *  bytes0 http0 producerAlive total12.9):
     *  connect10s/read15s outlived start timeout
     *  6/4s, ladder killed connecting producer,
     *  retry same silent host. Connect 4s/read 8s:
     *  producerDone+cause reaches ladder fast,
     *  form/UA retry sooner. Fast channels only
     *  see failure path. */
    static int upstreamConnectTimeoutMs() { return 4000; }
    static int upstreamReadTimeoutMs() { return 8000; }
    /** Zero-byte start verdict sooner: no byte,
     *  no HTTP status = connect/DNS/silent drop,
     *  not decoder. 5s first, 3.5s retries. */
    static long egyZeroByteTimeoutMs(int attempt) {
        return attempt <= 1 ? 5000 : 3500;
    }
    /** Start-timeout verdict: delivery proven (queue/
     *  bank) = no ladder escape, wait. */
    static boolean egyStartTimeoutVerdict(int queueV,
            long bufferedMs, int rendered) {
        return rendered == 0 && queueV < 30
                && bufferedMs < 3000;
    }
    /** Late-drop cascade recover (Ahmed v228 frozen:
     *  rendered1 fed381 dropped182 late183 max4125
     *  queueV900 buffered14.3): clock ahead of frames,
     *  every frame late-dropped, picture frozen while
     *  sound plays. Live: resync clock to frame and
     *  render, never drop forever. */
    static boolean egyLateResync(boolean live, long lateUs,
            int consecLateDrops, long driftUs,
            boolean audioPresent, int queueV) {
        // v234 not smooth (Ahmed v232 LATM rendered913
        // dropped4 late4 max490 drift-420 corr83
        // rebase1 last-1396ms): single frame >1s late
        // rebased clock back 1.396s, scene repeated,
        // audio hold gate then waited ~1.4s for PTS
        // due, track underran, drift chased -420ms.
        // Video-only stall (audio on clock) must drop
        // late frames to live edge, never jump clock.
        // Resync only when audio confirms clock ahead
        // of media (drift < -500ms) or no audio clock.
        boolean clockAhead = !audioPresent
                || driftUs < -500000;
        // v239: queue450 buffered9.1s resync clock
        // back to old frame, SW still slow, late
        // again, rebase loop hang. Banked queue =
        // drop to live edge, resync only starved.
        return live && clockAhead && queueV < 30
                && (lateUs > 1000000
                || consecLateDrops >= 30);
    }

    /** Cadence drop (v234): frame late 90-400ms was
     *  presented at once, next frame on time, interval
     *  compressed then stretched = judder with banked
     *  queue V195. Drop late frame only when banked
     *  queue proves catch-up frames behind it and
     *  drops are not already cascading; >400ms
     *  always drop (existing). Queue small = render
     *  late, picture moves, never freeze. */
    static boolean egyDropLateFrame(long lateUs,
            int queueV, int consecLateDrops) {
        // v235: late>400ms dropped even queueV4
        // (Ahmed dropped401 flicker): no catch-up
        // frames behind, dropping only freezes/
        // flickers, next frame late too. Drop only
        // with banked queue proving catch-up, and
        // never cascade past 10 (resync/hold owns
        // recovery, render one to move picture).
        if (consecLateDrops >= 10) return false;
        if (lateUs > 400000) return queueV >= 10;
        return lateUs > 90000 && queueV >= 30;
    }

    /** PCM hold release (v234): hold until due
     *  (pts <= pos+40ms), but never starve the
     *  track: backward clock move/rebase made pts
     *  ~1.4s ahead of pos, gate held, track buffer
     *  drained to silence, drift -420ms chase.
     *  Queued frames <40ms = write now, FIFO
     *  presentation continues, slew re-aligns.
     *  queuedFrames<0 = no track yet, due only. */
    static boolean audioHoldRelease(long ptsUs,
            long posUs, long queuedFrames, int rate) {
        if (ptsUs <= posUs + 40000) return true;
        // v235 bound: starving release wrote PCM
        // ~1s ahead of due after rebase, voice
        // content ahead of picture, drift label
        // chased it. Release starving only within
        // 400ms of due; farther = hold, clock/
        // rebase truth re-aligns (brief gap beats
        // permanent sync offset).
        return ptsUs <= posUs + 400000
                && rate > 0 && queuedFrames >= 0
                && queuedFrames < rate / 25;
    }

    /** Sound-only PTS-base block (Ahmed v229: HW AVC
     *  720x576 MP2 PCM6952, in V182 A305 fed0
     *  rendered0 queue V181 A62 Buffered1024.4s):
     *  first sample PTS 0 (PES no PTS) set the norm
     *  base, real video PTS ~1024s ahead of clock,
     *  feed-ahead 1.5s blocked video forever while
     *  audio (pts0) played. Absurd sample-ahead with
     *  queue proven = PTS base/wrap lie, rebase
     *  clock to sample, never block. Rendered>0
     *  keeps normal feed pacing (banked live). */
    /** Gate deadlock (Ahmed v229 hanging: V18 A8
     *  fed0 queue V17 A8 buffered0.3s PCM0 total
     *  17.5s upstream alive): video gate waited
     *  buffered>=0.7s forever on trickle/PTS-span
     *  0.3s, audio waited gateOpen, nothing fed.
     *  Samples present + 2.5s wait = open gate,
     *  start with what arrived. */
    static boolean egyGateOpen(long bufferedUs,
            long gateUs, boolean demuxDone,
            long waitMs, int queuedSamples) {
        return egyGateOpen(bufferedUs, gateUs,
                demuxDone, waitMs, queuedSamples,
                2500);
    }
    // v237 seek faster than Shamel: VOD seek gate
    // 1.0s bank + 2.5s timeout waited on slow
    // servers while Shamel/Exo resumes on ~0.4s.
    // Seek/resume gate 0.4s, timeout 0.9s; live
    // 0.7s/2.5s and VOD start 1.0s/2.5s kept.
    static boolean egyGateOpen(long bufferedUs,
            long gateUs, boolean demuxDone,
            long waitMs, int queuedSamples,
            long waitLimitMs) {
        return demuxDone || bufferedUs >= gateUs
                || (waitMs >= waitLimitMs
                        && queuedSamples > 0);
    }
    static long egyGateUs(boolean live,
            long startPosMs) {
        return live ? 700000
                : startPosMs > 0 ? 400000 : 1000000;
    }
    static long egyGateWaitMs(boolean live,
            long startPosMs) {
        return !live && startPosMs > 0 ? 900 : 2500;
    }
    // v237: +- seek presses accumulated 400ms
    // before any seek started (perceived slow vs
    // Shamel immediate). 120ms still coalesces
    // repeat presses into one seek.
    static long seekDebounceMs() { return 120; }
    // v237 Reader seek action: 0 serve buffered,
    // 1 forward skip-read same connection,
    // 2 Range reopen. Every avformat index seek
    // reopened HTTP (TLS+redirect) even for
    // cues->cluster forward hops inside buffer.
    static int readerSeekAction(long pos,
            long target, long bufStart, long bufEnd,
            boolean connOpen) {
        if (target >= bufStart && target < bufEnd)
            return 0;
        if (connOpen && target > pos
                && target - pos <= 4L * 1024 * 1024)
            return 1;
        return 2;
    }

    static boolean egyFeedRebase(boolean live,
            int rendered, long samplePtsUs,
            long posUs, int queueV) {
        return live && rendered == 0 && queueV >= 30
                && samplePtsUs > posUs + 10000000L;
    }
    /** PTS-base shift (Ahmed v239 SD MP2: inV1265
     *  fed38 rendered22 dropped905 edge888 queue
     *  V338 A900 buffered21.5 avOff1023041ms
     *  rebase1 last1023161ms pos17:21 played17):
     *  first audio PES carried no PTS, split frames
     *  synthesized p=0,24ms,48ms... second frame
     *  set norm base ~0, real video PTS ~1023s
     *  ahead. Clock rebase to video PTS left audio
     *  labels/clock 1023s apart, position absurd,
     *  edge-drop mass. Shift norm base by delta
     *  instead: queued samples store raw PTS, both
     *  tracks relabel consistently, clock/audio
     *  untouched. Stored norm labels >10s shift;
     *  0 = no-PTS sentinel, stays. */
    static long ptsBaseShiftUs(long sampleNormUs,
            long posUs) {
        return sampleNormUs - posUs;
    }
    static long shiftedLabelUs(long labelUs,
            long deltaUs) {
        return labelUs > 10000000L
                ? labelUs - deltaUs : labelUs;
    }
    /** No-PTS audio frame label: synthesized
     *  increments from 0 poisoned norm base.
     *  Unknown PES PTS = label 0 always, real
     *  PTS of either track sets base. */
    static long audioFramePtsUs(boolean ptsKnown,
            long pesPtsUs, long offsetUs) {
        return ptsKnown ? pesPtsUs + offsetUs : 0;
    }
    static long startTimeoutMs(boolean live, int attempt) {
        return startTimeoutMs(live, attempt, false, false);
    }

    /** Quran radio is "live" but is an MP3/HLS audio stream from a
     *  slower host, with no Built-in rescue: 5.0s/3.5s killed it
     *  into the -38/0 fallback. Surahs keep the VOD patience. */
    static long startTimeoutMs(boolean live, int attempt,
            boolean quran) {
        return startTimeoutMs(live, attempt, quran, false);
    }

    /** Catch-up archive start: 8s first (archive seek +
     *  cold connection), 5s retries. Between live 6/4 and
     *  VOD 12/8: an archive that has not started in 8s is
     *  hung, but the live 6s killed slow archive opens. */
    static long startTimeoutMs(boolean live, int attempt,
            boolean quran, boolean catchup) {
        if (catchup) return attempt <= 1 ? 8000 : 5000;
        if (quran && live) return attempt <= 1 ? 12000 : 8000;
        // Live: a form/engine that has not produced a ready
        // stream in 6s (4s once warm) is hung, not slow --
        // try the next form/engine instead of making the
        // user watch buffering. The ladder + reconnect
        // still bound the total wait.
        if (live) return attempt <= 1 ? 6000 : 4000;
        return attempt <= 1 ? 12000 : 8000;
    }

    /** Start timeout WITH bytes is not a network fault
     *  (photo 2026-12-31: Media3 TS ahead 3.7s at
     *  8.4 Mb/s, timed out 6s; HLS timed out too;
     *  Built-in then played sound only, video track
     *  dropped). Bytes banked / tracks known / a decoder
     *  initialised prove the server and form delivered;
     *  what never came is ready/render, a decoder or
     *  audio-clock hang. First such timeout still earns
     *  the form escape (a TS extractor hang HLS can
     *  fix); the second is material (SW video, audio
     *  flip, plain/safe), never more form/UA rotation.
     *  No bytes/tracks/decoder = genuine network/form
     *  failure, unchanged. Quran/genuine radio keep
     *  their audio-hang path. retriesUsed = counted
     *  retries already claimed this incident. */
    static boolean startTimeoutMaterial(boolean readyOnce,
            boolean renderedFrame, boolean hasVideoTrack,
            boolean decoderKnown, long attemptPeakAheadMs,
            boolean quran, boolean genuineAudioOnly,
            int retriesUsed) {
        if (readyOnce || renderedFrame || quran
                || genuineAudioOnly || retriesUsed < 1)
            return false;
        return hasVideoTrack || decoderKnown
                || attemptPeakAheadMs >= 2000;
    }

    /** Renderer hang (Ahmed photo 2026-12-29: Media3 Live,
     *  picture rendered every attempt, buffer ahead grew
     *  to 18.0s at ~36 Mb/s, yet STATE_READY never came,
     *  position 0:00, start timeout killed each attempt
     *  and the ladder burned all 3 retries on form/UA
     *  rotation -- TS, HLS, HLS+UA, HLS+UA -- which cannot
     *  fix a decoder/audio-clock/sync hang: bytes already
     *  decoded to a frame). Rendered but never ready is
     *  material, not network: tunneling off, software
     *  video, audio flip/safe player, inside the same 3.
     *  Early form: 2s+ banked (startup threshold is
     *  0.4s) for 2s+ without READY is already proven,
     *  no need to wait out the whole start timeout. */
    static boolean rendererHang(boolean rendered,
            boolean readyOnce, long aheadMs,
            long renderedAgeMs, long frozenMs) {
        return rendered && !readyOnce
                && aheadMs >= 2000 && renderedAgeMs >= 2000
                && frozenMs >= 2000;
    }

    static boolean renderedNeverReady(boolean rendered,
            boolean readyOnce) {
        return rendered && !readyOnce;
    }

    /** Frozen picture, voice only (Ahmed photo 2026-12-29:
     *  Media3 Live HLS, State Playing, position 0:10 of
     *  1:05:44 advancing, picture rendered once at 7.4s
     *  then fixed, dropped 0, rebuffers 58 totalling 0.8s,
     *  buffer ahead 3933.9s on 0.3 MB held). Ready +
     *  advancing position exempted it from every watchdog:
     *  stall needs position frozen, no-picture needs no
     *  frame ever, renderer hang needs never-ready, and
     *  advancing audio earned healthy proof at 5s/16s.
     *  Frame-render callbacks are the proof: no new frame
     *  for 5s while position advanced 4s+ is frozen, not
     *  a still scene (encoded stills still render frames
     *  at stream fps). */
    /** Per-frame stamp throttle (Exo metadata listener
     *  fires every frame; stamp at most 2/s). */
    static boolean frameStampDue(long lastMs, long nowMs) {
        return lastMs <= 0 || nowMs - lastMs >= 500;
    }

    /** Stamp-based frozen watchdog only where a real
     *  per-frame callback exists (Exo). IJK/Built-in
     *  have first-frame only: arming it there false-
     *  fired frozen on every healthy channel ~5s in,
     *  reconnecting forever. Hash path covers them. */
    static boolean frozenWatchdogArmed(boolean exoEngine,
            boolean tunneling, boolean genuineAudio) {
        return exoEngine && !tunneling && !genuineAudio;
    }

    /** Budget-reset healthy proof: continuous clean
     *  advancing, no rebuffer in the window, real bank.
     *  Cumulative advancing across rebuffer gaps reset
     *  reconnects=0 forever, so a buffering channel
     *  never left try 1 and reconnected endlessly. */
    static boolean healthyBudgetProof(long cleanAdvancingMs,
            int rebuffersInWindow, long aheadMs,
            int resumeMs, boolean frameRecent) {
        return cleanAdvancingMs >= 10000
                && rebuffersInWindow == 0 && frameRecent
                && (aheadMs < 0 || resumeMs <= 0
                        || aheadMs >= resumeMs);
    }

    /** Stall reconnect only when the bank is not
     *  growing: filling toward the resume threshold
     *  across a segment gap legitimately exceeds the
     *  flat stall limit; reconnecting discarded the
     *  partial bank and restarted thin. Max 2
     *  extensions, then ladder regardless. */
    static boolean stallDue(long frozenMs, long limitMs,
            long aheadDeltaMs, int extensions) {
        if (frozenMs <= limitMs) return false;
        return aheadDeltaMs < 1000 || extensions >= 2;
    }

    /** Stall clock excludes rebuffer time: position is
     *  frozen BY buffering, so counting it restarted the
     *  channel the second buffering ended (Ahmed v0.9.201:
     *  rebuffer 7.2s, stall same second, restart attempt 2;
     *  Built-in limit is 8s). Effective frozen time is
     *  capped at time since rebuffer end; a rebuffer that
     *  never ends (sinceEndMs < 0) still stalls at the
     *  limit, and frozen-after-end stalls limit after end. */
    static long stallFrozenMs(long frozenMs,
            long sinceRebufferEndMs) {
        if (sinceRebufferEndMs < 0) return frozenMs;
        return Math.min(frozenMs, sinceRebufferEndMs);
    }

    static boolean frozenPicture(boolean rendered,
            boolean readyOnce, long frameAgeMs,
            long posAdvanceSinceFrameMs) {
        return rendered && readyOnce
                && frameAgeMs >= 5000
                && posAdvanceSinceFrameMs >= 4000;
    }

    /** Built-in old scene: identical frame hash over
     *  4+ samples spanning 8s+ while position advanced
     *  6s+. A still scene can trip this once; callers
     *  suppress a repeat fire on the same hash until a
     *  different hash is seen, so a static logo/slide
     *  channel restarts at most once per open. */
    static boolean builtinOldSceneFrozen(int sameSamples,
            long spanMs, long posAdvanceMs) {
        return sameSamples >= 4 && spanMs >= 8000
                && posAdvanceMs >= 6000;
    }

    /** Stale-frame cover: a SurfaceView keeps the last
     *  frame of the previous channel/attempt until the
     *  new attempt renders, so a dead new channel showed
     *  the old channel's picture (Ahmed 2026-12-31).
     *  Cover every attempt start (zap/retry/switch) until
     *  THIS attempt renders; a healthy same-item carry
     *  never covers (no flash), genuine audio has no
     *  picture to stale. */
    static boolean staleFrameCover(boolean attemptStarted,
            boolean renderedThisAttempt,
            boolean genuineAudioOnly,
            boolean healthyCarry) {
        return attemptStarted && !renderedThisAttempt
                && !genuineAudioOnly && !healthyCarry;
    }

    /** A surface sample (green/hash) proves picture only
     *  when a frame of THIS attempt rendered, or a
     *  healthy same-item carry is re-proving on the new
     *  surface. Sampling before either reads the previous
     *  channel's retained frame and must prove nothing. */
    static boolean surfaceSampleProvesPicture(
            boolean renderedThisAttempt,
            boolean healthyCarry) {
        return renderedThisAttempt || healthyCarry;
    }

    static boolean frozenPictureLabel(String why) {
        return why != null && why.contains("frozen picture");
    }

    /** Ahead no loader of ours can bank (max cushion
     *  100s manual, 60s Auto VOD): a bigger number is a
     *  timestamp/window lie (photo: 3933.9s ahead, 0.3 MB
     *  held), not media in hand. It must not count as
     *  rebuffering (STATE_BUFFERING flapped 58x on
     *  renderer readiness, growing cushion/resume and
     *  flooding the trace ring), must not shrink/grow
     *  the cushion, and on a frozen picture it points at
     *  the container form (HLS window/timestamps) before
     *  the decoder. Raw value stays in Info as evidence. */
    static boolean absurdAheadMs(long aheadMs) {
        return aheadMs > 180_000;
    }

    /** Frozen form escape really available: live, the
     *  current form is worth escaping, and an untried form
     *  with a different URL exists (only-format server,
     *  all forms tried, identical-URL direct link and VOD
     *  all return false). Non-mutating: tried is cloned,
     *  so detection can label/route truthfully before the
     *  ladder spends the retry. */
    static boolean frozenFormEscapeAvailable(String url,
            int fmt, boolean[] tried, boolean live,
            String allowed) {
        return live && tried != null
                && formEscapeWorth(url, AUTO_FORMAT, fmt,
                        live, allowed)
                && nextRescueFmt(url, AUTO_FORMAT, fmt,
                        tried.clone(), live, allowed) >= 0;
    }

    /** Frozen route: absurd ahead + form escape available
     *  + not yet spent = form escape once, counted in the
     *  3. Every other frozen case (sane ahead, escape
     *  spent/unavailable/only-format, VOD) is material
     *  first (SW video), never an audio flip or an
     *  identical reconnect ahead of it. */
    static boolean frozenMaterialFirst(boolean absurd,
            boolean formDone, boolean formAvailable) {
        return frozenMaterialFirst(absurd, formDone,
                formAvailable, false);
    }

    static boolean frozenMaterialFirst(boolean absurd,
            boolean formDone, boolean formAvailable,
            boolean formPinned) {
        return formPinned
                || !(absurd && !formDone && formAvailable);
    }

    /** Built-in absurd window: live duration far past the
     *  position (photo family: 1:05:44 window, position
     *  0:10) is the only ahead evidence MediaPlayer
     *  exposes. Gate only, never a frozen verdict: a
     *  long DVR window is legitimate, so this must not
     *  ladder a healthy Built-in channel; it only stops
     *  advancing audio alone earning the healthy budget
     *  reset while the window itself is absurd. */
    static boolean builtinAbsurdWindowMs(long durationMs,
            long posMs, boolean live) {
        return live && durationMs > 0 && posMs >= 0
                && absurdAheadMs(durationMs - posMs);
    }

    /** Zap Previous/Next index, wrap only. Dead-marked
     *  channels are NOT bypassed (Ahmed 2026-12-29:
     *  disable dead channels bypass): zap lands on the
     *  neighbour dead or not; the dead mark stays a list
     *  label + manual clear/retry, never a skip. */
    static int zapIndex(int idx, int dir, int size) {
        if (size <= 0) return idx;
        int n = idx + (dir < 0 ? -1 : 1);
        if (n < 0) n = size - 1;
        if (n >= size) n = 0;
        return n;
    }

    /** Hang labels (video + audio renderer hang): material
     *  failure, form/UA rotation can never fix it and must
     *  be suppressed in every ladder that sees the label. */
    static boolean rendererHangLabel(String why) {
        return why != null && why.contains("renderer hang");
    }

    /** Preview hang final material step: tunneling/SW/audio
     *  flip already claimed or unavailable, plain safe
     *  player not yet tried. After safe, the remaining
     *  retry reconnects the same material (never form/UA). */
    static boolean previewHangSafeStep(boolean hang,
            boolean exo, boolean tunnelingFallback,
            boolean decoderFallback, boolean audioFallback,
            boolean safeDone) {
        return hang && exo && !tunnelingFallback
                && !decoderFallback && !audioFallback
                && !safeDone;
    }

    /** Speed != 1 bundled into the software-video hang
     *  retry: speed-reset as its own step made the safe
     *  player unreachable inside exactly 3 (SW, speed,
     *  flip, safe = 4). */
    static boolean bundleSpeedResetOnSwHang(String why,
            float speed) {
        return (rendererHangLabel(why)
                || frozenPictureLabel(why)) && speed != 1f;
    }

    /** Audio-only renderer hang (Quran/radio): no frame
     *  will ever render, so attempt/state age substitutes
     *  for rendered age. Startup thresholds are 0.3-0.4s:
     *  2s+ banked, buffering + playWhenReady, position
     *  frozen 2s+, never READY is the same material hang
     *  (audio decoder/clock/sink), not network/form/UA.
     *  Post-ready rebuffer uses the stall-limit branch
     *  with the resume-threshold ahead gate instead. */
    static boolean audioRendererHang(boolean audioOnly,
            boolean readyOnce, long aheadMs,
            long stateAgeMs, long frozenMs) {
        return audioOnly && !readyOnce
                && aheadMs >= 2000 && stateAgeMs >= 2000
                && frozenMs >= 2000;
    }

    /** Ahead gate for post-ready stall-as-material: the
     *  player should already have resumed once ahead
     *  passes its rebuffer resume threshold (2s floor). */
    static long stallMaterialAheadMs(int cushionMs,
            int rebuffers) {
        return Math.max(2000,
                rebufferResumeMs(cushionMs, rebuffers));
    }

    /** Media3 internal load-error retries: none for
     *  manifest/init/progressive loads. The visible ladder
     *  owns the exact retry budget; a hidden retry there
     *  would hold the one-connection slot past the start
     *  watchdog's verdict and delay form/UA escape. */
    static int loadRetryCount(boolean live) { return 0; }

    /** ONE internal retry for segment loads only
     *  (DATA_TYPE_MEDIA=1: HLS/DASH segments). A single
     *  dropped segment request is the common transient
     *  Built-in rides over; surfacing it spent a visible
     *  retry + reconnect. It cannot hold the slot past
     *  our start timeout: manifest/init stay 0 (start
     *  errors surface at once) and the start/stall
     *  watchdogs stop the player on their own clocks
     *  regardless of an in-flight segment retry. It does
     *  not double-count visible retries: reconnects is
     *  untouched, and a second segment error surfaces to
     *  the ladder exactly as before. Progressive-live
     *  (7) is the whole stream, not a segment: 0. */
    static int segmentLoadRetryCount(int dataType) {
        return dataType == 1 ? 1 : 0;
    }

    /** Preview debounce: first version had no preview churn at
     *  all and direct play was fast. 80 ms started a stream +
     *  decoder for nearly every channel flashed past while
     *  browsing (connection churn on 1-connection accounts).
     *  120 ms still warms the settled channel fast; a press
     *  never waits for this (it starts preview directly). */
    static final int PREVIEW_DELAY_MS = 120;

    /** Full all-URL speed scan is background work: it must
     *  never probe beside a playing preview/fullscreen stream
     *  (auth probes can consume/kick a 1-connection slot and
     *  steal bandwidth). Current-server rescue probing and
     *  catalogue stages are not gated by this. */
    static boolean fullScanAllowed(boolean previewActive,
            boolean fullscreenActive) {
        return !previewActive && !fullscreenActive;
    }

    /** Stream-start yield: catalogue downloads pause while a
     *  stream is starting. Photo 2026-12-26: Built-in Live,
     *  waiting 0.1s but ready 3.6s / picture 3.8s, then a
     *  3.0s rebuffer, stall and attempt 2 at ~4.5 Mb/s.
     *  Waiting was already fast; prepare starved. The hole:
     *  posters and the URL scan already yield, Movies/Series
     *  catalogue stages yield to preview, but the Live stage
     *  never yielded to preview and a stage already
     *  downloading kept going into fullscreen (gate was
     *  checked only before the stage). Up to 4 servers x
     *  auth+categories+streams in parallel beside the
     *  starting stream. Pause catalogue reads from prepare
     *  until first frame + tail; prepare with no frame
     *  expires at the cap so a dead stream cannot park the
     *  catalogue. Episodes/speed-test fetches never pause:
     *  the user asked for those now. */
    static final int STREAM_START_YIELD_MS = 10_000;
    static final int STREAM_START_TAIL_MS = 3_000;

    static long catalogueYieldDeadlineMs(long eventMs,
            boolean firstFrame) {
        return eventMs + (firstFrame ? STREAM_START_TAIL_MS
                : STREAM_START_YIELD_MS);
    }

    static boolean cataloguePaused(long nowMs,
            long yieldUntilMs) {
        return yieldUntilMs > 0 && nowMs < yieldUntilMs;
    }

    /** Whole-watch pause (photo 2026-12-26 evening: Built-in
     *  Live 1080p, picture 1.2s but rebuffers 10 totalling
     *  49.0s in 1:50, cushion 30.0s, network ~6.5 Mb/s).
     *  The start yield ended 3s after first frame, then a
     *  catalogue stage already downloading resumed beside
     *  fullscreen for the whole watch: the stage gate was
     *  checked only BEFORE the stage. In-progress catalogue
     *  reads now also pause while fullscreen plays, not
     *  only while it starts. Preview keeps the start yield
     *  only, so lists still update while browsing. */
    static boolean cataloguePaused(long nowMs,
            long yieldUntilMs, boolean fullscreenActive) {
        return fullscreenActive
                || cataloguePaused(nowMs, yieldUntilMs);
    }

    /** Panel gate (one-connection accounts): an auth probe,
     *  catalogue request or speed test on the panel must
     *  never open beside a preview/fullscreen stream or a
     *  starting stream: panels that count connections kick
     *  the playing channel for the second request. User
     *  surfaces that probe (Switch account, login, speed
     *  test) stop preview first, so this wait only ever
     *  parks background work. */
    static boolean panelPaused(long nowMs, long yieldUntilMs,
            boolean previewActive, boolean fullscreenActive) {
        return previewActive || fullscreenActive
                || cataloguePaused(nowMs, yieldUntilMs);
    }

    // Back fullscreen->list heaviness (Ahmed v232): onResume
    // rebound every visible row + woke posters/refresh/update
    // checks in the same frame the list reappeared.
    static final int RETURN_GRACE_MS = 2_500;
    static final int RESUME_DEFER_MS = 2_000;
    static long returnGraceDeadlineMs(long nowMs,
            long existingUntilMs) {
        return Math.max(existingUntilMs,
                nowMs + RETURN_GRACE_MS);
    }
    /** Full visible rebind only when row content changed
     *  (fav/resume/watched/history version moved). Applied
     *  fill alone repaints visible rows, no notify. */
    static boolean backRebindNeeded(int rowVersion,
            int lastRowVersion, boolean favChanged) {
        return favChanged || rowVersion != lastRowVersion;
    }

    /** Built-in buffer is platform-owned: the 30.0s cushion
     *  in Info is learned for Media3, Built-in cannot bank
     *  it, so growing it on every rebuffer changed nothing
     *  on the Live default and the channel rebuffered 10
     *  times. Repeated rebuffers offer the one-tap Media3
     *  line (real cushion, same item, his tap, never an
     *  auto-switch, no needs-engine mark: buffering can be
     *  network, not codec). One or two short hiccups: no
     *  line. Old Android has no Media3 to offer. */
    static boolean builtInRebufferSwitchLine(int rebuffers,
            long rebufferTotalMs, boolean builtin,
            boolean exoSupported, boolean quran,
            boolean gaveUp) {
        if (!builtin || !exoSupported || quran || gaveUp)
            return false;
        return rebuffers >= 3
                || (rebuffers >= 2 && rebufferTotalMs >= 10_000);
    }

    /** Real Built-in buffered-ahead from the platform's
     *  own numbers: buffering percent is percent of the
     *  duration buffered, so ahead = duration*pct/100
     *  - position. -1 = unknown (no percent, no sane
     *  duration, or an absurd live window that is a
     *  timestamp lie, never a real bank). Info shows
     *  this measured value, never the cushion target
     *  dressed as ahead. */
    static long builtinAheadMs(long durationMs,
            long posMs, int bufferPct, boolean live) {
        if (durationMs <= 0 || posMs < 0
                || bufferPct < 0 || bufferPct > 100)
            return -1;
        if (builtinAbsurdWindowMs(durationMs, posMs, live))
            return -1;
        long bufferedPos = durationMs * bufferPct / 100;
        long ahead = bufferedPos - posMs;
        if (ahead < 0) ahead = 0;
        return absurdAheadMs(ahead) ? -1 : ahead;
    }

    /** Built-in auto buffer management: the platform
     *  buffer cannot be enlarged, but resume can be
     *  held until a real bank exists. After repeat
     *  rebuffers, hold resume until measured ahead
     *  reaches half the auto cushion (3-15s), so the
     *  next hiccup is absorbed instead of rebuffering
     *  at once. 0 = no hold (first hiccups resume
     *  fast, smooth start wins). Caller also resumes
     *  on buffering-end / timeout: unknown ahead can
     *  never deadlock playback. */
    static int builtinResumeAheadMs(int cushionMs,
            int rebuffers) {
        if (rebuffers < 2) return 0;
        return Math.max(3000, Math.min(15000,
                clampCushionMs(cushionMs) / 2));
    }

    static boolean builtinResumeReady(long aheadMs,
            int targetMs, boolean bufferingEnded,
            long heldMs) {
        // bufferingEnded alone is the too-early resume
        // the hold exists to delay: it counts only with
        // a real bank, or unknown ahead after 3s held.
        return targetMs <= 0 || heldMs >= 8000
                || (aheadMs >= 0 && aheadMs >= targetMs)
                || (bufferingEnded && aheadMs < 0
                        && heldMs >= 3000);
    }

    /** Preview stall after first frame: position frozen this
     *  long while playing/buffering = hung connection, reconnect
     *  same engine (preview had NO watchdog after first frame:
     *  a stalled preview buffered/froze forever). */
    static boolean previewStalled(boolean rendered,
            boolean playingOrBuffering, long frozenMs,
            boolean builtin) {
        return rendered && playingOrBuffering
                && frozenMs > stallLimitMs(true, true, builtin);
    }

    /** Preview hang watchdog: no ready state in this long means the
     *  preview form is hung; fall to the other form / reconnect
     *  instead of a frozen preview pane forever. */
    static final int PREVIEW_TIMEOUT_MS = 6000;

    /** Preview hang watchdog per attempt, like fullscreen
     *  startTimeoutMs: first attempt 6s (cold DNS/TLS),
     *  retries 4s (connection warm). Flat 6s every attempt
     *  made a hung preview ladder take ~6s longer. */
    static int previewTimeoutMs(int attempt) {
        return attempt <= 1 ? PREVIEW_TIMEOUT_MS : 4000;
    }

    /** Ladder throttle: coalesce duplicate error callbacks without
     *  adding over a second to a real form/engine failover. */
    static final int LADDER_THROTTLE_MS = 300;

    // ---- side Previous/Next (Ahmed: only arrow, up/down) -----------
    /** Side pills are arrows only, no text: Previous = up, Next = down
     *  (channel/surah list direction). Bottom transport bar keeps the
     *  Previous/Next text labels. Slim, but still a real touch target. */
    static final String SIDE_PREV_LABEL = "\u25b2"; // ▲
    static final String SIDE_NEXT_LABEL = "\u25bc"; // ▼
    static final int SIDE_ARROW_W_DP = 52;
    static final int SIDE_ARROW_H_DP = 40;

    // ---- duration display (Ahmed: seconds, not ms) ------------------
    /** 1038 -> "1.0s", 250 -> "0.3s", 12000 -> "12.0s". Every
     *  user-visible duration uses this, never raw ms. */
    static String formatSeconds(long ms) {
        long v = Math.max(0, ms);
        return String.format(java.util.Locale.US, "%.1fs", v / 1000.0);
    }

    /** Zap timing line (Ahmed screenshot: "ZAP waiting connect
     *  frame total"). waiting = open/press to first stream
     *  request (app work + preview settle delay), connect =
     *  request to first bytes (Media3 sniff tap only; Built-in
     *  and the plain safe player hide it, shown as \u2014, never
     *  faked), ready/picture = open to ready/first frame
     *  (retries and backoff included, so a slow total with a
     *  fast connect names the ladder, not the server). Total
     *  is picture (ready for audio-only), else elapsed so far
     *  while still waiting. -1 = unknown. Seconds, not ms. */
    static String zapLabel(long waitingMs, long connectMs,
            long readyMs, long pictureMs, long elapsedMs,
            boolean audioOnly) {
        StringBuilder sb = new StringBuilder("Zap waiting ");
        sb.append(waitingMs < 0 ? "\u2014"
                : formatSeconds(waitingMs));
        sb.append(" \u00b7 connect ")
          .append(connectMs < 0 ? "\u2014"
                : formatSeconds(connectMs));
        sb.append(" \u00b7 ready ")
          .append(readyMs < 0 ? "\u2014"
                : formatSeconds(readyMs));
        if (!audioOnly)
            sb.append(" \u00b7 picture ")
              .append(pictureMs < 0 ? "\u2014"
                    : formatSeconds(pictureMs));
        sb.append(" \u00b7 total ");
        if (pictureMs >= 0) sb.append(formatSeconds(pictureMs));
        else if (audioOnly && readyMs >= 0)
            sb.append(formatSeconds(readyMs));
        else if (elapsedMs >= 0)
            sb.append(formatSeconds(elapsedMs)).append(" so far");
        else sb.append("\u2014");
        return sb.toString();
    }

    // ---- player Info (top bar button + info box) ---------------------
    static final String INFO_LABEL = "Info";
    // Top-bar Player + Test + Auto (Ahmed): clear text
    // labels. Test opens the Player test picker; the
    // separate Auto button beside it starts the
    // 5-option Auto test directly.
    static final String PLAYER_LABEL = "Player \u25be";
    static final String TEST_LABEL = "Test";
    static final String AUTO_LABEL = "Auto";

    /** Top-bar button sizing by screen width (dp): the
     *  title column takes the leftover weight, so the
     *  buttons must shrink on narrow/portrait widths or
     *  the last labels clip (Player showed as "Player '").
     *  Wide TV keeps the settled 13sp look. */
    static int topBarButtonTextSp(int widthDp) {
        return widthDp < 560 ? 11 : widthDp < 720 ? 12 : 13;
    }

    static int topBarButtonPadDp(int widthDp) {
        return widthDp < 560 ? 5 : widthDp < 720 ? 7 : 10;
    }

    static int topBarButtonGapDp(int widthDp) {
        return widthDp < 560 ? 3 : 6;
    }

    static int topBarFavWidthDp(int widthDp) {
        return widthDp < 560 ? 34 : 40;
    }

    /** Fullscreen MENU rows (Ahmed: clean duplicates).
     *  Removed, function kept on its visible control:
     *  Info (top bar), Player test (top Test), External
     *  player (Player menu), Mute (speaker), favourite
     *  outside Quran (top star), Back to list (Back).
     *  Kept: everything with no visible control. Quran
     *  has no star, so favourite stays there. */
    static String[] menuOpts(boolean live, boolean quran) {
        java.util.List<String> m = new java.util.ArrayList<>();
        // Own first (Ahmed v209 photo: MENU dialog fits
        // 8 rows, own was 9th/hidden, no scroll seen).
        m.add("own"); // all types incl. Quran audio
        if (quran) m.add("favourite");
        if (!live) m.add("fromStart");
        m.add("repeat"); m.add("boost"); m.add("sleep");
        m.add("pip"); m.add("retry");
        if (!quran) m.add("decoder");
        m.add("normalize");
        return m.toArray(new String[0]);
    }

    /** Favourite identity for the playing item. An episode
     *  favourites its SERIES (kind 2 parent) when the link is
     *  known, matching the Series list; unknown link keeps
     *  the episode key so the star still works. Live/movie/
     *  series (incl. M3U series file) use their own key. */
    static String favouriteKey(int kind, String key,
            String seriesKey) {
        if (kind == 3 && seriesKey != null
                && !seriesKey.isEmpty()) return seriesKey;
        return key == null ? "" : key;
    }

    static String favouriteStar(boolean favourite) {
        return favourite ? "\u2605" : "\u2606";
    }

    /** 8000000 -> "8.0 Mb/s", 192000 -> "192 kb/s", <=0 -> "—". */
    static String formatBitrate(long bps) {
        if (bps <= 0) return "\u2014";
        if (bps >= 1_000_000)
            return String.format(java.util.Locale.US, "%.1f Mb/s", bps / 1e6);
        return Math.round(bps / 1000.0) + " kb/s";
    }

    /** 25.0 -> "25 fps", 29.97 -> "29.97 fps", <=0 -> "—". */
    static String formatFps(float fps) {
        if (fps <= 0) return "\u2014";
        if (Math.abs(fps - Math.round(fps)) < 0.01f)
            return Math.round(fps) + " fps";
        return String.format(java.util.Locale.US, "%.2f fps", fps);
    }

    /** Real colour label for Info (strange colours photo
     *  2026-12-29: AVC line said HDR for ANY colour info,
     *  incl. plain BT709 SDR -- label was invented, like
     *  the old name-derived 4K pill). HDR only on PQ/HLG
     *  transfer; space/range/bitdepth named so the next
     *  photo proves BT2020/PQ/10-bit vs BT709/SDR/8-bit.
     *  Media3 C values: space 1=BT709 2=BT601 6=BT2020,
     *  transfer 3=SDR 6=PQ(ST2084) 7=HLG, range 1=full
     *  2=limited. Unknown parts omitted, never guessed. */
    static String colorLabel(int colorSpace, int colorRange,
            int colorTransfer, int lumaBitdepth) {
        StringBuilder sb = new StringBuilder();
        if (colorTransfer == 6 || colorTransfer == 7)
            sb.append("HDR ");
        if (colorSpace == 6) sb.append("BT2020");
        else if (colorSpace == 1) sb.append("BT709");
        else if (colorSpace == 2) sb.append("BT601");
        if (colorTransfer == 6) sb.append(" PQ");
        else if (colorTransfer == 7) sb.append(" HLG");
        else if (colorTransfer == 3) sb.append(" SDR");
        if (colorRange == 1) sb.append(" full");
        else if (colorRange == 2) sb.append(" limited");
        if (lumaBitdepth > 0)
            sb.append(' ').append(lumaBitdepth).append("-bit");
        return sb.toString().trim();
    }

    /** Network headroom ratio label: "2.5x", unknown -> "—". */
    /** Screen row like Ahmed's other app (photo 2026-12-19):
     *  "SCREEN 1280x720 @1.3312501dpi-scale 962x541 dp".
     *  Raw density kept, dp size rounded from it. Shared by
     *  Stream Info, Error log and Diagnostics so a photo of
     *  any surface carries the same row. */
    static String screenLabel(int widthPx, int heightPx,
            float density) {
        float d = density > 0 ? density : 1f;
        int w = Math.max(0, widthPx);
        int h = Math.max(0, heightPx);
        return "SCREEN " + w + "x" + h + " @" + d
                + "dpi-scale " + Math.round(w / d)
                + "x" + Math.round(h / d) + " dp";
    }

    /** Bytes -> "3.0 MB" (buffer held / byte cap in Info). */
    static String formatMb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f MB",
                Math.max(0, bytes) / 1048576.0);
    }

    /** Buffer fill state for Info: full at the target, byte
     *  limit when the RAM cap stops loading before the target
     *  (manual 100s on 4K), else still filling. */
    static String bufferStateLabel(long aheadMs, long targetMs,
            long heldBytes, long capBytes) {
        if (targetMs > 0 && aheadMs >= targetMs * 95 / 100)
            return "full";
        if (capBytes > 0 && heldBytes >= capBytes * 95 / 100)
            return "byte limit";
        return "filling";
    }

    /** Elapsed watch clock for buffer trace: "0:07",
     *  "12:34", "1:02:03". Seconds, never raw ms. */
    static String traceClock(long ms) {
        long sec = Math.max(0, ms) / 1000;
        long h = sec / 3600, m = (sec % 3600) / 60, r = sec % 60;
        return h > 0 ? String.format(java.util.Locale.US,
                "%d:%02d:%02d", h, m, r)
                : String.format(java.util.Locale.US,
                        "%d:%02d", m, r);
    }

    /** One buffer-trace event (Info, Ahmed 2026-12-21:
     *  stream buffers after a while, trace it). Snapshot
     *  alone cannot show whether network fell below the
     *  stream, buffer drained first, cushion shrank, or
     *  the byte cap stopped loading, so every event
     *  carries elapsed + ahead + network + stream +
     *  cushion. Unknown = dash, never faked (Built-in
     *  hides ahead/network). No media/category name. */
    static String traceEvent(long elapsedMs, String event,
            long aheadMs, long netBps, long streamBps,
            int cushionMs) {
        return "+" + traceClock(elapsedMs) + " " + event
                + " \u00b7 ahead " + (aheadMs < 0 ? "\u2014"
                        : formatSeconds(aheadMs))
                + " \u00b7 net " + formatBitrate(netBps)
                + " \u00b7 stream " + formatBitrate(streamBps)
                + " \u00b7 cushion " + formatSeconds(cushionMs);
    }

    /** Buffer-trace aggregates since open: the pattern
     *  behind "buffers after a while" in two lines.
     *  minAhead/lastRebufferAt -1 = never measured/none. */
    static String traceSummary(long watchMs, int rebuffers,
            long rebufferTotalMs, long longestMs,
            long lastAtMs, long minAheadMs, long lowAheadMs,
            long minNetBps, long maxStreamBps,
            long netBelowMs, long heldFullMs,
            long maxBehindMs) {
        return "Trace watch " + traceClock(watchMs)
                + " \u00b7 rebuffers " + rebuffers + " ("
                + formatSeconds(rebufferTotalMs)
                + ", longest " + formatSeconds(longestMs)
                + ", last " + (lastAtMs < 0 ? "never"
                        : "at +" + traceClock(lastAtMs)) + ")"
                + "\nTrace min ahead " + (minAheadMs < 0
                        ? "\u2014" : formatSeconds(minAheadMs))
                + " \u00b7 ahead<2s " + formatSeconds(lowAheadMs)
                + " \u00b7 net min " + formatBitrate(minNetBps)
                + " \u00b7 stream max "
                + formatBitrate(maxStreamBps)
                + " \u00b7 net<stream "
                + formatSeconds(netBelowMs)
                + " \u00b7 byte-cap full "
                + formatSeconds(heldFullMs)
                + (maxBehindMs > 0 ? " \u00b7 behind live max "
                        + formatSeconds(maxBehindMs) : "");
    }

    /** Network headroom ratio label: "2.5x", unknown -> "\u2014". */
    static String formatHeadroom(long bandwidthBps, long streamBps) {
        if (bandwidthBps <= 0 || streamBps <= 0) return "\u2014";
        return String.format(java.util.Locale.US, "%.1fx",
                (double) bandwidthBps / (double) streamBps);
    }

    // ---- black-screen / no-picture policy ---------------------------
    /** Ready but no rendered frame this long = black screen, not slow:
     *  reconnect same player. Live is tighter (zap must show fast); a channel
     *  that reported "started in 1.0s" with no frame by 4.0s is black. */
    static long noPictureLimitMs(boolean live) { return live ? 4000 : 5000; }

    /**
     * True when this attempt must reconnect for no picture. Fires while
     * playing OR buffering OR position advancing (Built-in MediaPlayer
     * reports not-playing while it buffers a black picture, which used
     * to exempt exactly the black channels). Never for audio-only
     * (Quran / no video track), never while the user paused.
     */
    static boolean shouldFailNoPicture(boolean ready, boolean renderedFrame,
            boolean hasVideo, boolean userPaused, boolean playing,
            boolean buffering, boolean advancing, long sinceReadyMs,
            boolean live) {
        // Position advancing with a video track but no frame
        // is proven black/green, not slow: the decoder is
        // consuming the stream and producing no picture.
        // Fail that in 2.5s live instead of 4.0s; a merely
        // buffering attempt keeps the full patience.
        long limit = advancing ? (live ? 2500 : 3500)
                : noPictureLimitMs(live);
        return ready && !renderedFrame && hasVideo && !userPaused
                && (playing || buffering || advancing)
                && sinceReadyMs > limit;
    }

    /** No-picture total-time reference only. It must
     *  NEVER cut the ladder: a never-played item gets
     *  the full five retries however slow each black
     *  attempt was (Ahmed 2026-12-30; the old cap deaded
     *  it after two retries + 20s), and a worked-before
     *  live channel retries forever. Exhaustion is the
     *  retry count alone. */
    static long noPictureTotalLimitMs(boolean live, boolean quran) {
        if (quran) return Long.MAX_VALUE;
        return live ? 20000 : 30000;
    }

    static boolean shouldExhaustNoPicture(long totalMs,
            boolean renderedEver, int reconnects,
            boolean live, boolean quran) {
        return !renderedEver
                && reconnects >= MAX_RECONNECTS
                && totalMs > noPictureTotalLimitMs(live, quran);
    }

    /** Uniform pure-green frame = decoder colour/stride
     *  failure (green screen, Ahmed photo 2026-12-26), not
     *  a scene: every sample strongly green-dominant with
     *  near-zero red/blue and almost no variation. A
     *  football pitch fails this (lines, shading, red/blue
     *  well above the floor, wide variation). Samples are
     *  ARGB ints from a grid over the surface; too few
     *  samples is no verdict. */
    static boolean pureGreenPixel(int px) {
        int r = (px >> 16) & 0xFF;
        int g = (px >> 8) & 0xFF;
        int b = px & 0xFF;
        // Darker green screens (photo HW plain FFmpeg
        // renderer hang, green missed) sit below the old
        // g>=140/r,b<=32 floor. Pitch green carries
        // red/blue well above 48 and a smaller gap.
        return g >= 100 && r <= 48 && b <= 48
                && g - r >= 70 && g - b >= 70;
    }

    static boolean greenPictureLabel(String why) {
        return why != null && why.contains("green");
    }

    /** Green picture is a video-decoder fault: other
     *  video decoder, plain player, SAME audio clock
     *  first (never audio flip repeating the green HW,
     *  never form/UA). Explicit pick: flip audio inside
     *  plain, then flip-back, then none. */
    static int greenMatrixStep(boolean actualVideoSw,
            boolean flipDone, boolean flipBackDone,
            String videoDecoderSetting,
            boolean flipAvailable) {
        if (videoSwFlipAllowed(videoDecoderSetting))
            return actualVideoSw
                    ? DECODE_STEP_PLAIN_HW
                    : DECODE_STEP_PLAIN_SW;
        if (!flipDone && flipAvailable)
            return DECODE_STEP_FLIP_AUDIO;
        if (flipAvailable && !flipBackDone)
            return DECODE_STEP_FLIP_BACK;
        return DECODE_STEP_NONE;
    }

    static boolean isUniformGreenFrame(int[] argb) {
        if (argb == null || argb.length < 12) return false;
        int minG = 255, maxG = 0;
        for (int px : argb) {
            if (!pureGreenPixel(px)) return false;
            int g = (px >> 8) & 0xFF;
            if (g < minG) minG = g;
            if (g > maxG) maxG = g;
        }
        return maxG - minG <= 24;
    }

    /** Green curtains (Ahmed 2026-12-31, HLS hanging):
     *  decoder stride failure as vertical pure-green
     *  stripes beside picture/black, so uniform check
     *  passed it as real, pinned HLS and hung. Grid is
     *  row-major cols x rows. Curtain = at least 35%
     *  pure-green samples with at least 3 mostly-green
     *  columns and 2 mostly-not columns (stripes), or
     *  60%+ pure green overall. A pitch is not pure
     *  green (red/blue above the floor), safe. */
    static boolean isGreenCurtainFrame(int[] argb,
            int cols, int rows) {
        if (argb == null || cols < 4 || rows < 3
                || argb.length < cols * rows) return false;
        int green = 0, greenCols = 0, clearCols = 0;
        for (int x = 0; x < cols; x++) {
            int colGreen = 0;
            for (int y = 0; y < rows; y++)
                if (pureGreenPixel(argb[y * cols + x]))
                    colGreen++;
            green += colGreen;
            if (colGreen * 5 >= rows * 4) greenCols++;
            else if (colGreen * 5 <= rows) clearCols++;
        }
        int total = cols * rows;
        return green * 5 >= total * 3
                || (green * 20 >= total * 7
                    && greenCols >= 3 && clearCols >= 2);
    }

    /** Built-in video track to select explicitly on prepared,
     *  or -1 when one is already selected / none exists.
     *  selectBuiltInTracks only ever selected audio/subtitle
     *  by language: on vendor stagefright a multi-audio HEVC
     *  TS can prepare with NO video track selected, so audio
     *  plays and picture never starts, while Media3 (same
     *  channel, hardware HEVC, dropped 0) and other apps
     *  select the video track and play (Ahmed 2026-12-22).
     *  Already-selected returns -1: re-selecting the playing
     *  track reconfigures the decoder for nothing. A stale /
     *  vendor selected index outside the track list, or
     *  pointing at a non-video track, is NOT a selection.
     *  Multi-video: first track with a platform decoder
     *  wins over an undecodable first track; unknown
     *  support (old Android) keeps the first. */
    static int builtInVideoTrackToSelect(boolean[] isVideo,
            int selectedVideo) {
        return builtInVideoTrackToSelect(isVideo, selectedVideo,
                null);
    }

    static int builtInVideoTrackToSelect(boolean[] isVideo,
            int selectedVideo, boolean[] supported) {
        if (isVideo == null) return -1;
        if (selectedVideo >= 0 && selectedVideo < isVideo.length
                && isVideo[selectedVideo]) {
            // Selected but undecodable, another supported:
            // switch, or corrupt/green ladders form/UA
            // instead of the track fault.
            if (supported != null
                    && selectedVideo < supported.length
                    && !supported[selectedVideo])
                for (int i = 0; i < isVideo.length; i++)
                    if (isVideo[i] && i < supported.length
                            && supported[i]) return i;
            return -1;
        }
        int first = -1;
        for (int i = 0; i < isVideo.length; i++) {
            if (!isVideo[i]) continue;
            if (first < 0) first = i;
            if (supported != null && i < supported.length
                    && supported[i]) return i;
        }
        return first;
    }

    /** Video quality tag as a token, not a substring:
     *  cushionForName("Al Mahdi") contains "HD" and a radio
     *  frequency "720 AM" / "1080 AM" is not a resolution,
     *  yet substring matching laddered genuine audio-only
     *  radio to dead (and marked it dead). Tags: HD/FHD/
     *  UHD/SD/4K/8K as a word (HD1080 / HD+ allowed), or a
     *  resolution with its p (720p/1080p/2160p...). */
    static boolean hasWordToken(String upper, String word) {
        int at = 0;
        while ((at = upper.indexOf(word, at)) >= 0) {
            int after = at + word.length();
            if ((at == 0
                    || !Character.isLetter(upper.charAt(at - 1))
                    && !(Character.isDigit(upper.charAt(at - 1))
                            && Character.isDigit(word.charAt(0))))
                    && (after >= upper.length()
                            || !Character.isLetter(
                                    upper.charAt(after))))
                return true;
            at++;
        }
        return false;
    }

    /** One quality tag as a token in an upper-case name. */
    static boolean hasTagToken(String n, String tag) {
        int at = 0;
        while ((at = n.indexOf(tag, at)) >= 0) {
            boolean beforeOk = at == 0
                    || !Character.isLetter(n.charAt(at - 1))
                    && !(Character.isDigit(n.charAt(at - 1))
                            && (tag.equals("4K")
                                    || tag.equals("8K")));
            int after = at + tag.length();
            // HDTV / 4KTV are quality tags; HDMI / Mahdi
            // are not (letter suffix other than TV).
            boolean afterOk = after >= n.length()
                    || !Character.isLetter(n.charAt(after))
                    || (n.startsWith("TV", after)
                            && (after + 2 >= n.length()
                                    || !Character.isLetter(
                                            n.charAt(after + 2))));
            if (beforeOk && afterOk) return true;
            at++;
        }
        return false;
    }

    static boolean hasVideoQualityTag(String name) {
        if (name == null) return false;
        String n = name.toUpperCase(java.util.Locale.US);
        for (String tag : new String[]{"FULLHD", "ULTRAHD",
                "FHD", "UHD", "HDR", "HEVC", "H264", "H265",
                "H.264", "H.265", "X264", "X265", "HD",
                "SD", "4K", "8K"})
            if (hasTagToken(n, tag)) return true;
        // Resolution as a token too: "1720P" contains
        // "720P" but is not a 720p tag.
        for (String res : new String[]{"2160P", "1440P",
                "1080P", "1080I", "720P", "720I", "576P",
                "576I", "480P", "480I", "360P"}) {
            int at = 0;
            while ((at = n.indexOf(res, at)) >= 0) {
                int after = at + res.length();
                if ((at == 0
                        || !Character.isDigit(n.charAt(at - 1)))
                        && (after >= n.length()
                                || !Character.isLetter(
                                        n.charAt(after))))
                    return true;
                at++;
            }
        }
        return false;
    }

    static boolean audioOnlyExt(String ext) {
        if (ext == null) return false;
        String e = ext.toLowerCase(java.util.Locale.US);
        return e.equals(".mp3") || e.equals(".aac")
                || e.equals(".ogg") || e.equals(".flac")
                || e.equals(".wav") || e.equals(".opus")
                || e.equals(".m4a") || e.equals(".wma")
                || e.equals(".amr") || e.equals(".mp2")
                || e.equals(".mka") || e.equals(".3ga")
                || e.equals(".m4b");
    }

    /** Built-in prepared with NO video track at all on
     *  content that is video by definition: stagefright's TS
     *  extractor dropped the HEVC track (stream_type 0x24)
     *  instead of exposing it, so hasVideo was false and the
     *  no-picture watchdog exempted exactly this audio-only
     *  channel forever. Movies/series/episodes are always
     *  video, and so is the Live section by definition
     *  (incl. catch-up of a live channel: liveFamily,
     *  live=false there): suspect by default, quality tag
     *  or not. The tag gate exempted every untagged TV
     *  channel (photo 2026-12-31: Built-in TS ready 1.3s,
     *  State Playing, tracks video 0 audio 1, 0x0, sound
     *  only forever, and advancing audio earned healthy/
     *  worked learning). Genuine radio stays exempt by
     *  its own label (radio word in name/category, Arabic
     *  included), Quran by section, an audio file
     *  (.mp3/.aac/...) by extension. Suspect = no-picture:
     *  form escape (TS -> HLS, whose extractor path
     *  differs) inside the same retry budget, fresh
     *  Built-in instance per retry, then dead + the one-tap
     *  Media3 line. Never an auto-switch, never healthy/
     *  worked learning from sound alone. Cached per item
     *  by callers: never computed on the watchdog tick. */
    static boolean builtInAudioOnlyNoPicture(boolean builtIn,
            boolean quran, boolean liveFamily, int contentKind,
            String name, String category) {
        return builtInAudioOnlyNoPicture(builtIn, quran,
                liveFamily, contentKind, name, category, "");
    }

    static boolean builtInAudioOnlyNoPicture(boolean builtIn,
            boolean quran, boolean liveFamily, int contentKind,
            String name, String category, String ext) {
        if (!builtIn || quran || audioOnlyExt(ext)) return false;
        if (contentKind > 0) return true;
        if (!liveFamily) return true; // VOD, kind unknown
        String n = (name == null ? "" : name) + " "
                + (category == null ? "" : category);
        return !radioToken(n);
    }

    /** RADIO as a word: "Radiology HD" is a video
     *  channel, substring exempted it forever. Arabic
     *  stems cover the radio spellings/plurals. */
    static boolean radioToken(String nameAndCategory) {
        String u = (nameAndCategory == null ? ""
                : nameAndCategory)
                .toUpperCase(java.util.Locale.US);
        return hasWordToken(u, "RADIO")
                || hasWordToken(u, "RADIOS")
                || hasWordToken(u, "WEBRADIO")
                || u.contains("\u0625\u0630\u0627\u0639")
                || u.contains("\u0627\u0630\u0627\u0639")
                || u.contains("\u0631\u0627\u062f\u064a\u0648");
    }

    /** Genuine radio / audio-only content, by its own
     *  label only: Quran, an audio-file extension, or a
     *  live item named/categorised radio. Such an item
     *  may carry a static logo video track; its dropped
     *  logo frames must never ladder it, block its
     *  healthy proof or poison decoder learning. An
     *  untagged video channel is NOT genuine audio-only
     *  (no quality tag proves nothing), and a movie
     *  named Radio is still a movie. */
    static boolean genuineAudioOnly(boolean quran,
            int contentKind, String name, String category,
            String ext) {
        if (quran || audioOnlyExt(ext)) return true;
        if (contentKind != 0) return false;
        return radioToken((name == null ? "" : name) + " "
                + (category == null ? "" : category));
    }

    /** One short trace line for prepared Built-in tracks.
     *  selected -2 = API < 26, selection unknowable there;
     *  shown as ?, never as a fake index. No name/URL. */
    static String builtInTrackSummaryLine(int video, int audio,
            String mime, int selected, int width, int height) {
        return "built-in tracks video " + video
                + (mime == null || mime.isEmpty() ? ""
                        : " " + mime)
                + " selected " + (selected == -2 ? "?"
                        : String.valueOf(selected))
                + " \u00b7 audio " + audio
                + " \u00b7 " + width + "x" + height;
    }

    /** An attempt is only "good" (learn engine/form/UA, clear dead)
     *  once a frame actually rendered; ready+advancing audio over a
     *  black screen must never be learned as the winning combo.
     *  Audio-only Quran is proven by ready/advancing alone. */
    static boolean pictureProven(boolean renderedFrame, boolean quran) {
        return renderedFrame || quran;
    }

    // End-of-media actions.
    static final int END_LADDER = 0, END_REPEAT_ONE = 1,
            END_NEXT = 2, END_WRAP = 3, END_FINISHED = 4;
    static final int REPEAT_OFF = 0, REPEAT_ONE = 1, REPEAT_ALL = 2;

    /** What to do when media truly ends (never on drop/error).
     *  autoNext only for episodes/Quran surahs: a finished
     *  movie must stop on controls, never start the next
     *  catalogue movie (siblings list made it do exactly
     *  that). Repeat-all still wraps any list the user
     *  explicitly set to repeat. */
    static int endAction(boolean live, int repeatMode, int idx,
            int size, boolean autoNext) {
        if (live) return END_LADDER;
        if (repeatMode == REPEAT_ONE) return END_REPEAT_ONE;
        if (autoNext && idx + 1 < size) return END_NEXT;
        if (repeatMode == REPEAT_ALL && size > 0) return END_WRAP;
        return END_FINISHED;
    }

    static int nextRepeatMode(int mode) {
        return mode == REPEAT_ALL ? REPEAT_ONE
                : mode == REPEAT_ONE ? REPEAT_OFF : REPEAT_ALL;
    }

    static String repeatLabel(int mode) {
        return mode == REPEAT_ALL ? "Repeat: All"
                : mode == REPEAT_ONE ? "Repeat: One" : "Repeat: Off";
    }


    // ---- Player test presets / custom overrides ----------
    // Settings contract (Store.setting keys; Main preview
    // and fullscreen read the SAME keys/helpers so both
    // surfaces start on the same material):
    //   player_test          preset (PLAYER_TEST_PRESETS)
    //   player_test_engine   legacy, ignored (test = Media3)
    //   player_test_player   auto/full/plain
    //   player_test_video    auto/hardware/software
    //   player_test_audio    auto/platform/ffmpeg
    //   player_test_format   auto/ts/hls
    //   player_test_ladder   on/off   (default on)
    //   player_test_learning off/on   (default off in test)
    // A cfg is the normalised String[8] from
    // playerTestCfg(preset, engine, player, video, audio,
    // format, ladder, learning), in that order.
    // current + all-auto + ladder on = normal Auto matrix,
    // exact current behaviour, learning on. Any non-current
    // preset, any custom player/video/audio/format
    // override, or ladder=off is test mode (Media3
    // only): no learning
    // writes unless learning=on. learning=on/off alone
    // never enters test mode (off is the stored default).
    // Presets force the INITIAL material; the ladder may
    // then rescue, except hardware_only / platform_only /
    // freeze, and explicit custom player/video/audio/
    // format picks, which are HELD through the ladder
    // (playerTestHold*). Custom overrides preset per field.
    static final String PT_PRESET = "player_test";
    static final String PT_ENGINE = "player_test_engine";
    static final String PT_PLAYER = "player_test_player";
    static final String PT_VIDEO = "player_test_video";
    static final String PT_AUDIO = "player_test_audio";
    static final String PT_FORMAT = "player_test_format";
    static final String PT_LADDER = "player_test_ladder";
    static final String PT_LEARNING = "player_test_learning";
    static final String[] PLAYER_TEST_PRESETS = {
            "current", "plain", "software",
            "hardware_only", "platform_only",
            "ts_first", "hls_first", "freeze"};

    private static String ptNorm(String v, String dflt,
            String... allowed) {
        String x = v == null ? "" : v.trim()
                .toLowerCase(java.util.Locale.US);
        for (String a : allowed) if (a.equals(x)) return x;
        return dflt;
    }

    /** Normalised cfg; junk/missing = current/Auto. */
    static String[] playerTestCfg(String preset,
            String engine, String player, String video,
            String audio, String format, String ladder,
            String learning) {
        // Stored daily / FFmpeg presets (Media3 era)
        // normalise to current: deleted, never revived.
        return new String[]{
                ptNorm(preset, "current",
                        PLAYER_TEST_PRESETS),
                // PT_ENGINE is real: Auto winner / manual
                // Auto switch persists here (exo/builtin/
                // ijk), auto = normal Apply/default.
                ptNorm(engine, "auto", "auto", "exo",
                        "builtin", "ijk"),
                ptNorm(player, "auto", "auto", "full", "plain"),
                ptNorm(video, "auto", "auto", "hardware",
                        "software"),
                ptNorm(audio, "auto", "auto", "platform",
                        "ffmpeg", "opensl", "audiotrack"),
                ptNorm(format, "auto", "auto", "ts", "hls",
                        "mpeg", "dash", "smooth", "bare",
                        "original", "mp4", "mkv"),
                ptNorm(ladder, "on", "on", "off"),
                ptNorm(learning, "off", "off", "on")};
    }

    private static String[] ptCfg(String[] cfg) {
        if (cfg != null && cfg.length >= 8)
            return playerTestCfg(cfg[0], cfg[1], cfg[2],
                    cfg[3], cfg[4], cfg[5], cfg[6], cfg[7]);
        return playerTestCfg(null, null, null, null, null,
                null, null, null);
    }


    static boolean playerTestIsTest(String[] cfg) {
        String[] c = ptCfg(cfg);
        return !"current".equals(c[0])
                || !"auto".equals(c[1])
                || !"auto".equals(c[2])
                || !"auto".equals(c[3]) || !"auto".equals(c[4])
                || !"auto".equals(c[5]) || "off".equals(c[6]);
    }

    /** PT_ENGINE token for an engine (Auto winner). */
    static String playerTestEngineToken(String engine) {
        if ("Built-in".equals(engine)) return "builtin";
        if (ENGINE_IJK.equals(engine)) return "ijk";
        return "exo";
    }
    static String playerTestTokenEngine(String token) {
        if ("builtin".equals(token)
                || "ijk".equals(token)
                || "exo".equals(token))
            return ENGINE_BUILTIN;
        return "";
    }

    static boolean playerTestLearningAllowed(String[] cfg) {
        String[] c = ptCfg(cfg);
        return !playerTestIsTest(c) || "on".equals(c[7]);
    }

    static boolean playerTestFreeze(String[] cfg) {
        return "freeze".equals(ptCfg(cfg)[0]);
    }

    /** Ladder steps allowed; freeze is same-material
     *  reconnect only, so it reads ladder-off here. */
    static boolean playerTestLadderOn(String[] cfg) {
        String[] c = ptCfg(cfg);
        return "on".equals(c[6]) && !"freeze".equals(c[0]);
    }

    // Daily presets (Ahmed: one version per day from the
    // beginning). Identical-default days share one
    // profile: 12-13=12-14, 12-18..12-22, 12-26=12-27.
    // A daily preset is behaviour values in the current
    // binary (Media3 stays 1.11.2): learning off, Apply
    // and learned form/UA/decoder/cushion ignored, same
    // material preview + fullscreen. Early auto engine
    // switch, dead mark and 12-11 no-preview cannot be
    // reproduced inside the current player; Media3-only
    // test points + old ladder + muted preview
    // approximate them.
    // Daily presets deleted (Media3 era): stored picks
    // normalise to current in playerTestCfg. These
    // tri-states stay as neutral answers for callers.
    static boolean playerTestDaily(String[] cfg) {
        return false;
    }
    static boolean playerTestOldDefault(String[] cfg) {
        return false;
    }
    static boolean playerTestIgnoreLearnedMaterial(
            String[] cfg) {
        return false;
    }
    static int playerTestPreviewMutedState(String[] cfg) {
        return -1;
    }
    static int playerTestAspectFillState(String[] cfg) {
        return -1;
    }
    static int playerTestInitialCushionMs(String[] cfg,
            int manualMs, int tierMs) {
        return -1;
    }

    static String playerTestPresetLabel(String preset) {
        String p = ptNorm(preset, "current",
                PLAYER_TEST_PRESETS);
        switch (p) {
            case "plain": return "Plain";
            case "software": return "Software video";
            case "hardware_only": return "Hardware only";
            case "platform_only":
                return "Platform audio only";
            case "ts_first": return "TS first";
            case "hls_first": return "HLS first";
            case "freeze": return "Freeze";
            default: return "Current (Auto matrix)";
        }
    }

    /** Test name for Info/badge: preset plus every custom
     *  override actually in force. */
    static String playerTestLabel(String[] cfg) {
        String[] c = ptCfg(cfg);
        if (!playerTestIsTest(c))
            return playerTestPresetLabel(c[0]);
        StringBuilder sb = new StringBuilder(
                "current".equals(c[0]) ? "Custom"
                        : playerTestPresetLabel(c[0]));
        String[] names = {"engine", "player",
                "video", "audio", "format"};
        StringBuilder over = new StringBuilder();
        for (int i = 0; i < names.length; i++)
            if (!"auto".equals(c[i + 1])) {
                if (over.length() > 0) over.append(", ");
                over.append(names[i]).append('=')
                        .append("format".equals(names[i])
                                ? playerTestValueLabel(c[i + 1])
                                : c[i + 1]);
            }
        if ("off".equals(c[6])) {
            if (over.length() > 0) over.append(", ");
            over.append("ladder=off");
        }
        if ("on".equals(c[7])) {
            if (over.length() > 0) over.append(", ");
            over.append("learning=on");
        }
        if (over.length() > 0)
            sb.append(" (").append(over).append(')');
        return sb.toString();
    }

    // ---- Player test picker (Settings + fullscreen MENU
    // share these labels/values, so both surfaces offer
    // the same presets/custom switches and mark the same
    // active row; only the return target differs).
    // No Engine switch: every Player test point runs
    // Media3. Built-in/External remain the separate
    // fullscreen Player menu (current item / Apply).
    static final String[] PT_CUSTOM_TITLES = {
            "Engine", "Player", "Video", "Audio",
            "Format", "Ladder", "Learning in test"};
    static final String[] PT_CUSTOM_KEYS = {
            PT_ENGINE, PT_PLAYER, PT_VIDEO, PT_AUDIO,
            PT_FORMAT, PT_LADDER, PT_LEARNING};
    static final int[] PT_CUSTOM_CFG_INDEX = {
            1, 2, 3, 4, 5, 6, 7};
    static final String[][] PT_CUSTOM_VALUES = {
        {"auto", "exo", "builtin", "ijk"},
        {"auto", "full", "plain"},
        {"auto", "hardware", "software"},
        {"auto", "platform", "ffmpeg", "opensl",
                "audiotrack"},
        {"auto", "ts", "hls", "mpeg", "dash",
                "smooth", "bare", "original", "mp4",
                "mkv"},
        {"on", "off"},
        {"off", "on"},
    };
    /** First custom row in the picker list. Rows:
     *  0 Reset, 1 Auto test, then presets. */
    static final int PT_MENU_AUTO_AT = 1;
    static final int PT_MENU_PRESET_AT = 2;
    static final int PT_MENU_CUSTOM_AT =
            PT_MENU_PRESET_AT + PLAYER_TEST_PRESETS.length;

    static String playerTestPresetDisplay(String preset) {
        String p = ptNorm(preset, "current",
                PLAYER_TEST_PRESETS);
        return "current".equals(p)
                ? "Current default / Auto matrix"
                : playerTestPresetLabel(p);
    }

    static String playerTestValueLabel(String v) {
        if (v == null || v.isEmpty()) return "Auto";
        switch (v) {
            case "ts": return "TS";
            case "hls": return "HLS";
            case "mpeg": return "MPEG";
            case "dash": return "DASH";
            case "smooth": return "Smooth";
            case "bare": return "Bare";
            case "original": return "Original";
            case "mp4": return "MP4";
            case "mkv": return "MKV";
            default:
                return Character.toUpperCase(v.charAt(0))
                        + v.substring(1);
        }
    }

    /** Format choices applicable to one item, filtered
     *  by the server's allowed_output_formats for Live
     *  (the only family that list describes; VOD forms
     *  are per-item container + panel VOD serving, so
     *  the live list must not filter Movies/Series).
     *  Live: Auto, TS, HLS, MPEG, DASH, Smooth, Bare.
     *  VOD: Auto, Original, TS, HLS, MPEG, DASH,
     *  Smooth. Quran/direct-unrewritable: Auto (plus
     *  Original for a direct VOD file). Unknown server
     *  formats keep every live form, matching the Auto
     *  order; a known list with no inventable HTTP form
     *  also keeps them (allowed lists are not always
     *  enforced, liveFormExts twin). Bare drops when
     *  formats are known: it is the default stream
     *  again, not a declared form. Settings has no
     *  current item/server, so it offers the union
     *  (PT_CUSTOM_VALUES) and playback filters the
     *  stored pick per item/server. */
    static String[] playerTestFormatValues(String allowed,
            boolean live, boolean quran, String url) {
        if (quran || url == null || url.isEmpty())
            return new String[]{"auto"};
        String addr = addressExt(url);
        boolean streamExt = false;
        for (String e : STREAM_EXTS)
            if (e.equals(addr)) streamExt = true;
        if (live) {
            if (isTimeshiftUrl(url))
                return new String[]{"auto", "ts"};
            boolean numericLive = false;
            if (url != null && containsIc(url, "/live/")) {
                String base = url;
                int q = base.indexOf('?');
                if (q >= 0) base = base.substring(0, q);
                int slash = base.lastIndexOf('/');
                String tail = slash >= 0
                        ? base.substring(slash + 1) : "";
                int dot = tail.lastIndexOf('.');
                if (dot > 0) tail = tail.substring(0, dot);
                numericLive = tail.length() > 0;
                for (int i = 0; i < tail.length(); i++)
                    if (!Character.isDigit(tail.charAt(i)))
                        numericLive = false;
            }
            // A non-stream container ext (.mkv/.mp4 live
            // file) cannot be rewritten even with a numeric
            // tail: Auto only, picker offers no dead forms.
            if (!addr.isEmpty() && !streamExt)
                return new String[]{"auto"};
            if (!streamExt && !numericLive)
                return new String[]{"auto"};
            String n = normalizeServerFormats(allowed);
            // Direct DASH/Smooth the server does not
            // declare plays as given, never rewritten.
            if ((".mpd".equals(addr) || ".ism".equals(addr))
                    && (n.isEmpty()
                            || !serverAllowsNorm(n, addr)))
                return new String[]{"auto"};
            if (n.isEmpty()
                    || (!serverAllowsNorm(n, ".ts")
                            && !serverAllowsNorm(n, ".m3u8")
                            && !serverAllowsNorm(n, ".mpeg")
                            && !serverAllowsNorm(n, ".mpd")
                            && !serverAllowsNorm(n, ".ism")))
                return new String[]{"auto", "ts", "hls",
                        "mpeg", "dash", "smooth", "bare"};
            java.util.ArrayList<String> out =
                    new java.util.ArrayList<>();
            out.add("auto");
            if (serverAllowsNorm(n, ".ts")) out.add("ts");
            if (serverAllowsNorm(n, ".m3u8")) out.add("hls");
            if (serverAllowsNorm(n, ".mpeg")) out.add("mpeg");
            if (serverAllowsNorm(n, ".mpd")) out.add("dash");
            if (serverAllowsNorm(n, ".ism")) out.add("smooth");
            return out.toArray(new String[0]);
        }
        boolean xtream = url != null
                && (containsIc(url, "/movie/")
                        || containsIc(url, "/series/"));
        if (url != null && !url.isEmpty()
                && !xtream && !streamExt)
            return new String[]{"auto", "original"};
        return new String[]{"auto", "original", "mp4",
                "mkv", "ts", "hls", "mpeg", "dash",
                "smooth"};
    }

    /** Extension/token for a format value: "" = Auto
     *  (no forced form); bare/original keep their name
     *  as a token so forced empty-extension is never
     *  confused with Auto. fmtForExt maps the token to
     *  the "" slot (server-filtered for live). */
    static String playerTestFormatExtForValue(String v) {
        if (v == null) return "";
        switch (v) {
            case "ts": return ".ts";
            case "hls": return ".m3u8";
            case "mpeg": return ".mpeg";
            case "dash": return ".mpd";
            case "smooth": return ".ism";
            case "bare": return "bare";
            case "original": return "original";
            case "mp4": return "mp4";
            case "mkv": return "mkv";
            default: return "";
        }
    }

    /** Picker rows: Reset, presets (active marked), then
     *  the custom switches with their current values. */
    static String[] playerTestMenuLabels(String[] cfg) {
        String[] c = ptCfg(cfg);
        String[] out = new String[PT_MENU_CUSTOM_AT + 1
                + PT_CUSTOM_TITLES.length];
        out[0] = "Reset player test";
        out[PT_MENU_AUTO_AT] = "Auto test \u2014 5 options,"
                + " 5 tries each, stop at first that plays";
        for (int i = 0; i < PLAYER_TEST_PRESETS.length; i++)
            out[PT_MENU_PRESET_AT + i] =
                    (PLAYER_TEST_PRESETS[i].equals(c[0])
                    ? "\u25cf " : "")
                    + playerTestPresetDisplay(
                            PLAYER_TEST_PRESETS[i]);
        out[PT_MENU_CUSTOM_AT] = "\u2014 Custom \u2014";
        for (int i = 0; i < PT_CUSTOM_TITLES.length; i++)
            out[PT_MENU_CUSTOM_AT + 1 + i] =
                    PT_CUSTOM_TITLES[i] + ": "
                    + playerTestValueLabel(
                            c[PT_CUSTOM_CFG_INDEX[i]]);
        return out;
    }

    /** Picker row of the active preset (opens in context,
     *  never at the top away from the current choice). */
    static int playerTestMenuSel(String[] cfg) {
        String p = ptCfg(cfg)[0];
        for (int i = 0; i < PLAYER_TEST_PRESETS.length; i++)
            if (PLAYER_TEST_PRESETS[i].equals(p))
                return PT_MENU_PRESET_AT + i;
        return PT_MENU_PRESET_AT;
    }

    /** Normalised cfg identity: a fullscreen pick that
     *  changes nothing must not restart the channel. */
    static String playerTestSig(String[] cfg) {
        String[] c = ptCfg(cfg);
        StringBuilder sb = new StringBuilder();
        for (String v : c) sb.append(v).append('|');
        return sb.toString();
    }

    static boolean playerTestChanged(String[] a,
            String[] b) {
        return !playerTestSig(a).equals(playerTestSig(b));
    }

    // ---- Auto test (Ahmed: only these five options,
    // in this order, five tries each; stop at the
    // first one that plays and show which option and
    // which try. The channel's own addresses/forms
    // are tried inside each option, so format is not
    // a separate step) ------------------------------
    // One option = String[]{engine, label, preset,
    // player, video, audio, format, ladder}. Format
    // stays Auto and the ladder stays on in every
    // option: the normal form/UA ladder rotates the
    // channel's addresses inside the option's five
    // tries. The named video/audio picks are explicit
    // custom values, held through that ladder
    // (playerTestHold*), so a form rescue never turns
    // option 1 into option 3. Player stays Auto, so
    // the plain-player rescue remains available
    // inside a Media3 option. Learning off throughout
    // (caller). Platform limits only: Quran is
    // Media3-only on modern Android (no Built-in
    // option), and old Android has no Media3 (Built-in
    // only). No presets, alt engines or external apps
    // are Auto test options any more; they stay
    // manual Player-menu / Player test picks.
    static final int AUTO_TEST_TRIES = 5;
    static final long AUTO_TEST_OPTION_CAP_MS = 180_000;
    static final long AUTO_TEST_WORKED_MS = 5000;

    /** Auto options exactly (Ahmed): Exo HW platform,
     *  Exo SW platform, Built-in HW platform, IJK HW
     *  FFmpeg, IJK SW FFmpeg; 5 tries each, stop at
     *  first that plays, formats rotate inside an
     *  option. Quran audio: Exo, Built-in, IJK OpenSL,
     *  IJK AudioTrack. Android 21-22 (no IJK): Exo HW,
     *  Exo SW, Built-in. Option =
     *  {engine,label,preset,player,video,audio,format,
     *  ladder}; winner persists via PT_ENGINE token. */
    static java.util.ArrayList<String[]> autoTestOptions(
            int sdk, boolean quran) {
        java.util.ArrayList<String[]> out =
                new java.util.ArrayList<>();
        if (quran) {
            out.add(new String[]{"Built-in",
                    "Built-in, platform audio",
                    "current", "auto", "auto",
                    "platform", "auto", "on"});
            return out;
        }
        // Built-in alone: Auto tries its material
        // matrix, 5 options x 5 tries, first playing
        // wins. FFmpeg = proxy FFmpeg audio, SW = HW
        // exhaustion probe.
        out.add(new String[]{"Built-in",
                "Built-in, hardware video, transform audio",
                "current", "auto", "hardware",
                "ffmpeg", "auto", "on"});
        out.add(new String[]{"Built-in",
                "Built-in, software video (probe), transform audio",
                "current", "auto", "software",
                "ffmpeg", "auto", "on"});
        out.add(new String[]{"Built-in",
                "Built-in, hardware video, platform audio",
                "current", "auto", "hardware",
                "platform", "auto", "on"});
        out.add(new String[]{"Built-in",
                "Built-in, software video (probe), platform audio",
                "current", "auto", "software",
                "platform", "auto", "on"});
        out.add(new String[]{"Built-in",
                "Built-in, hardware video, transform audio, alternate form",
                "current", "auto", "hardware",
                "ffmpeg", "auto", "on"});
        return out;
    }

    static final String AUTO_RUN_LABEL =
            "Run auto \u2014 5 options, 5 tries each, "
            + "stop at first that plays";

    /** Run label with the ACTUAL option count for
     *  this Android/section (Quran modern 4, old
     *  Android 1), never a fixed five. */
    static String autoRunLabel(int options) {
        int n = Math.max(0, options);
        return "Run auto \u2014 " + n + " option"
                + (n == 1 ? "" : "s") + ", "
                + AUTO_TEST_TRIES + " tries each, "
                + "stop at first that plays";
    }

    /** Exactly five tries per Auto option: a reconnect
     *  may start only while fewer than five attempts
     *  have run (every reconnect path, incl. the plain
     *  reconnect() that bypassed claimRetry). */
    static boolean autoReconnectAllowed(int attempts) {
        return attempts < AUTO_TEST_TRIES;
    }

    /** Top-bar Auto button menu (Ahmed): Run auto
     *  first, then the same five options as manual
     *  switches. The option matching the stored test
     *  cfg AND the engine now playing is marked \u25cf,
     *  so he can see where he is before switching. */
    static String[] autoMenuLabels(
            java.util.List<String[]> options,
            String[] cfg, String engine) {
        String[] c = ptCfg(cfg);
        String[] out = new String[options.size() + 1];
        out[0] = autoRunLabel(options.size());
        for (int i = 0; i < options.size(); i++) {
            String[] o = options.get(i);
            boolean current = o[0].equals(engine)
                    && playerTestEngineToken(o[0])
                            .equals(c[1])
                    && o[2].equals(c[0]) && o[3].equals(c[2])
                    && o[4].equals(c[3]) && o[5].equals(c[4])
                    && o[6].equals(c[5]) && o[7].equals(c[6]);
            out[i + 1] = (current ? "\u25cf " : "")
                    + (i + 1) + ". " + o[1];
        }
        return out;
    }

    /** Worked fine = ready, picture proven (or genuine
     *  audio), position advancing sustained, not in a
     *  rebuffer at the verdict moment. */
    static boolean autoTestWorked(boolean readyOnce,
            boolean pictureProven, long advancingMs,
            boolean buffering) {
        return readyOnce && pictureProven && !buffering
                && advancingMs >= AUTO_TEST_WORKED_MS;
    }

    static String autoTestResultLine(String label,
            boolean worked, int tries, long firstFrameMs,
            int rebuffers, String why) {
        return (worked ? "\u2713 " : "\u2717 ") + label
                + " \u2014 " + (worked ? "worked fine"
                        : "failed")
                + ", tries " + tries + "/" + AUTO_TEST_TRIES
                + (firstFrameMs >= 0
                        ? ", picture " + formatSeconds(
                                firstFrameMs) : "")
                + ", rebuffers " + rebuffers
                + (!worked && why != null
                        && why.length() > 0
                        ? " (" + why + ")" : "");
    }

    // Effective initial value per field: explicit custom
    // wins, else the preset table, else auto. Engine is
    // not a test field: any test point runs Media3.
    private static String ptPlayerValue(String[] c) {
        if (!"auto".equals(c[2])) return c[2];
        switch (c[0]) {
            case "plain": return "plain";
            case "software": case "hardware_only":
            case "platform_only": return "full";
            default: return "auto";
        }
    }

    private static String ptVideoValue(String[] c) {
        if (!"auto".equals(c[3])) return c[3];
        switch (c[0]) {
            case "software": return "software";
            case "hardware_only": return "hardware";
            default: return "auto";
        }
    }

    private static String ptAudioValue(String[] c) {
        if (!"auto".equals(c[4])) return c[4];
        switch (c[0]) {
            case "plain": case "software":
            case "platform_only": return "platform";
            default: return "auto";
        }
    }

    /** IJK audio route from test audio pick:
     *  true = AudioTrack fallback route. */
    static boolean playerTestAudioTrack(String[] cfg) {
        return "audiotrack".equals(ptAudioValue(ptCfg(cfg)));
    }

    private static String ptFormatValue(String[] c) {
        if (!"auto".equals(c[5])) return c[5];
        if ("ts_first".equals(c[0])) return "ts";
        if ("hls_first".equals(c[0])) return "hls";
        return "auto";
    }

    /** Initial engine: Player test points are Media3
     *  only (daily era values included; Apply and the
     *  normal Live Built-in default are ignored while a
     *  test is active). Current = caller's normal engine
     *  unchanged. Changing to Built-in/External stays
     *  the separate fullscreen Player menu, current
     *  item only. Old Android still forces Built-in at
     *  build time (Media3 never loads there). */
    static String playerTestEngine(String[] cfg, int kind,
            boolean quran, String normalEngine) {
        // Apply not applying (Ahmed photo v222:
        // "Apply EgyMayor Player to Live, Movies,
        // Series (current)" highlighted, fresh Live
        // still started Built-in): this always
        // returned Built-in, ignoring the caller's
        // Apply section > all > default engine.
        String e = normalizeEngine(normalEngine);
        return e.isEmpty() ? ENGINE_EGYMAYOR : e;
    }

    /** Tri-state initial picks for surfaces that must
     *  tell forced from auto (preview carry validation):
     *  -1 auto, 0 off/full/hardware/platform, 1 on. */
    static int playerTestInitialPlain(String[] cfg) {
        String v = ptPlayerValue(ptCfg(cfg));
        return "plain".equals(v) ? 1
                : "full".equals(v) ? 0 : -1;
    }

    static int playerTestInitialVideoSw(String[] cfg) {
        String v = ptVideoValue(ptCfg(cfg));
        return "software".equals(v) ? 1
                : "hardware".equals(v) ? 0 : -1;
    }

    static int playerTestInitialAudioFfmpeg(String[] cfg) {
        String v = ptAudioValue(ptCfg(cfg));
        return "platform".equals(v) ? 0
                : "auto".equals(v) ? -1 : 1;
    }

    /** Initial plain/safe player (Media3 only; caller
     *  gates Quran/Built-in as today). */
    static boolean playerTestPlain(String[] cfg,
            boolean normalPlain) {
        String v = ptPlayerValue(ptCfg(cfg));
        return "plain".equals(v) ? true
                : "full".equals(v) ? false : normalPlain;
    }

    /** Initial software video decoder. */
    static boolean playerTestVideoSw(String[] cfg,
            boolean normalSw) {
        String v = ptVideoValue(ptCfg(cfg));
        return "software".equals(v) ? true
                : "hardware".equals(v) ? false : normalSw;
    }

    /** Initial FFmpeg audio (swAudio). */
    static boolean playerTestAudioFfmpeg(String[] cfg,
            boolean normalFfmpeg) {
        String v = ptAudioValue(ptCfg(cfg));
        return "platform".equals(v) ? false
                : "auto".equals(v) ? normalFfmpeg : true;
    }

    /** Initial forced form extension, "" = auto/normal. */
    static String playerTestFormatExt(String[] cfg) {
        return playerTestFormatExtForValue(
                ptFormatValue(ptCfg(cfg)));
    }

    // Held through the ladder: explicit custom picks and
    // the two "only" presets. -1 = not held, 0/1 = value.
    static int playerTestHoldPlain(String[] cfg) {
        String[] c = ptCfg(cfg);
        return "plain".equals(c[2]) ? 1
                : "full".equals(c[2]) ? 0 : -1;
    }

    static int playerTestHoldVideoSw(String[] cfg) {
        String[] c = ptCfg(cfg);
        if ("software".equals(c[3])) return 1;
        if ("hardware".equals(c[3])) return 0;
        return "hardware_only".equals(c[0]) ? 0 : -1;
    }

    static int playerTestHoldAudioFfmpeg(String[] cfg) {
        String[] c = ptCfg(cfg);
        if ("platform".equals(c[4])) return 0;
        if (!"auto".equals(c[4])) return 1;
        return "platform_only".equals(c[0]) ? 0 : -1;
    }

    /** Held form extension (custom format only; the
     *  ts_first/hls_first presets are first, not only). */
    static String playerTestHoldFormatExt(String[] cfg) {
        return playerTestFormatExtForValue(ptCfg(cfg)[5]);
    }

    /** Audio hold verdict: platform-held may still flip
     *  to FFmpeg for encoded audio the platform may not
     *  decode at all (AC3/EAC3/DTS); nothing else may. */
    static boolean playerTestAudioHoldAllows(String[] cfg,
            boolean ffmpeg, String mime,
            String audioDecoder) {
        int hold = playerTestHoldAudioFfmpeg(cfg);
        if (hold < 0) return true;
        if (hold == 1) return ffmpeg;
        return !ffmpeg || encodedAudioMime(
                effectiveAudioMime(mime, audioDecoder));
    }

    /** Extension renderer mode under a test audio pick:
     *  explicit FFmpeg stays FFmpeg even in the plain
     *  player on AAC (safeFfmpegAudio would silently
     *  build platform); platform stays platform (MP1/MP2
     *  FFmpeg must not win under ON), with FFmpeg fallback
     *  ON only for encoded audio on the FULL player.
     *  A ladder flip away from the initial pick reads
     *  normal again (swAudio no longer matches the pick),
     *  except held picks, which the caller reverts. */

    /** Initial UA: daily presets start on the own name
     *  (learned and setting UA ignored); every other
     *  mode keeps learned-then-default. */
    static int playerTestInitialUa(String[] cfg,
            int learnedUa, int defaultUa) {
        return learnedUa >= 0 && learnedUa < UAS.length
                ? learnedUa : defaultUa;
    }

    /** Old UA rotation: own(0) -> ExoPlayer(1) ->
     *  VLC(2) -> Mozilla(3) -> own. Smarters/Dalvik
     *  (appended later) rotate back to own. */

    /** Next UA under a test preset: daily through
     *  12-29 old rotation, 12-30 onward (Smarters /
     *  Dalvik appended) and every other mode current. */
    static int playerTestNextUaIndex(String[] cfg,
            int cur) {
        return nextUaIndex(cur);
    }

    /** UA rotations the old ladder may spend: the
     *  early 5-6 retry days rotate more than the
     *  3-retry days. */
    static int playerTestMaxUaRotations(String[] cfg) {
        return 3;
    }

    // Retry policy per day; non-daily is current.
    static int playerTestMaxReconnects(String[] cfg) {
        return MAX_RECONNECTS;
    }

    static long playerTestRetryDelayMs(String[] cfg,
            int attempt, long normalDelayMs) {
        return normalDelayMs;
    }

    /** Worked-before forever only from 12-30 onward
     *  (and Current / other presets as today). */
    static boolean playerTestRetryForever(String[] cfg,
            boolean normalForever) {
        return normalForever;
    }

    static boolean playerTestShouldReconnect(String[] cfg,
            int reconnects, boolean userPaused,
            boolean gaveUp, boolean normalForever) {
        return !userPaused && !gaveUp
                && (playerTestRetryForever(cfg, normalForever)
                    || reconnects
                        < playerTestMaxReconnects(cfg));
    }

    /** retryStatus with an explicit budget (old = 3). */
    static String retryStatus(boolean readyOnce,
            int tryNumber, boolean forever, int max) {
        String base = readyOnce || tryNumber > 0
                ? "Reconnecting\u2026" : "Loading\u2026";
        if (tryNumber <= 0) return base;
        return base + " try " + tryNumber
                + (forever ? "" : " of " + max);
    }

    /** deadRetryText with an explicit budget. */
    static String deadRetryText(boolean fatal,
            int retriesUsed, int max) {
        return fatal || retriesUsed < max
                ? "could not start"
                : "failed after " + max + " retries";
    }

    /** Cushion adaptation in-session: freeze and
     *  ladder-off reconnect the SAME material, cushion
     *  included; other modes adapt in place as today
     *  (persistence is the Learn gate, not this). */
    static boolean playerTestCushionAdaptAllowed(
            String[] cfg) {
        return playerTestLadderOn(cfg);
    }

    /** LoadControl durations under a daily preset.
     *  12-11/12-12 min15s max50s start1.2s rebuffer3s;
     *  12-13..12-15 cushion range6-45s, start Live80
     *  VOD300 Quran200ms, rebuffer cushion/20 cap
     *  0.35-1.5s; 12-16/12-17 start600/500/300ms
     *  rebuffer cushion/6 cap2-4s; 12-18..12-29 start
     *  400/350/300ms rebuffer cushion/8 cap1.2-2.5s;
     *  12-30 same start/rebuffer base; 12-31 and
     *  non-daily exactly adaptiveDurationsMs. */
    static int[] playerTestDurationsMs(String[] cfg,
            int cushionMs, boolean live, boolean quran,
            boolean manual) {
        return adaptiveDurationsMs(cushionMs, live,
                quran, manual);
    }

    /** Preview durations under a daily preset: same
     *  cushion/rebuffer as fullscreen, preview startup
     *  12-11/12-12 1.2s, 12-13..12-15 50ms, 12-16/17
     *  400ms, 12-18 onward 250ms. Non-daily exactly
     *  previewBufferDurationsMs. */
    static int[] playerTestPreviewDurationsMs(
            String[] cfg, int cushionMs) {
        return previewBufferDurationsMs(cushionMs);
    }

    /** Repeat-rebuffer resume: flat through 12-22;
     *  12-26 onward +1s per repeat rebuffer cap6s
     *  (12-31 current rule); freeze/ladder-off same
     *  material. */
    static int playerTestRebufferResumeMs(String[] cfg,
            int cushionMs, int rebuffers) {
        if (!playerTestLadderOn(cfg))
            return rebufferMs(cushionMs);
        return rebufferResumeMs(cushionMs, rebuffers);
    }

    /** HLS live offset: 12-13..12-15 target2.5s,
     *  other daily days through 12-30 target4s,
     *  12-31/current cushion-deep. */
    static int[] playerTestLiveOffsetMs(String[] cfg,
            int cushionMs) {
        return liveOffsetMs(cushionMs);
    }

    /** Player switch is an explicit return event (Ahmed
     *  2026-12-31: changing player, why not stay from
     *  live edge): the new engine starts at the edge,
     *  not cushion-deep in the old scene (cushion 30s
     *  meant every switch replayed 30s behind). Edge
     *  target 4s, min 2s, max 16s lets Media3/Exo2
     *  widen for long segments; a daily preset already
     *  shallower (2.5s) keeps its own offset. Load
     *  control cushion is unchanged and the existing
     *  offset rebake regrows the bank ahead on the
     *  first rebuffer without moving the scene back.
     *  Normal open/zap/retry keep cushion-deep smooth
     *  start; only an explicit player/material/test/
     *  Auto-manual switch arms this, Live only. */
    static int[] switchLiveOffsetMs(String[] cfg,
            int cushionMs, boolean switchEdge) {
        int[] o = playerTestLiveOffsetMs(cfg, cushionMs);
        if (!switchEdge) return o;
        // Keep reconnect buffer: flat 4s offset could
        // never bank the 12-30s cushion (ahead <= offset
        // for HLS), so every restart/switch drained on
        // the first segment gap and reconnected again.
        // Restart 2/3 cushion behind edge (min 8s, cap
        // cushion): scene jumps forward past the repeat,
        // bank is real segments already published.
        int c = clampManualBufferMs(cushionMs);
        int target = Math.min(c,
                Math.max(8000, c * 2 / 3));
        return new int[]{target, Math.max(1500, target / 2),
                target + 12000};
    }

    /** IJK HLS start segment on a player switch:
     *  FFmpeg live_start_index -1 = last segment
     *  (live edge); unset keeps the demuxer default
     *  (several segments behind) for normal starts. */
    static int ijkLiveStartIndex(boolean switchEdge) {
        return switchEdge ? -2 : 0;
    }

    /** Scene repeat on restart (Ahmed 2027-01-01): a
     *  retry/reconnect/watchdog restart of a live channel
     *  that already rendered this open restarted
     *  cushion-deep (Exo target offset = cushion, IJK
     *  demuxer-default segments, Built-in window-deep),
     *  replaying the scene already seen. Only an explicit
     *  player switch armed the live-edge start. Now any
     *  restart after a rendered frame starts at the live
     *  edge like a switch; a never-rendered first/retry
     *  attempt keeps the cushion-deep smooth start (no
     *  scene seen yet, bank helps it start). VOD/Quran
     *  resume never touched. */
    static boolean restartLiveEdge(boolean live,
            boolean quran, int attemptBefore,
            boolean everRenderedThisOpen) {
        // attemptBefore ignored: manual retry/decoder
        // pick/network-back reset attempts to 0 after
        // rendering, reopening the scene-repeat hole.
        // Zap/fresh open clears everRendered instead.
        return live && !quran && everRenderedThisOpen;
    }

    /** Built-in HLS edge seek on a player switch:
     *  platform player starts cushion/window-deep and
     *  has no live-offset API, so seek near the window
     *  end once prepared. -1 = no seek (not live, not
     *  a switch, not HLS, unknown/short window, or
     *  already within 8s of the edge). TS fresh
     *  connection already starts at the edge. */
    static long builtinEdgeSeekMs(boolean live,
            boolean switchEdge, boolean hls,
            long durationMs, long positionMs) {
        if (!live || !switchEdge || !hls
                || durationMs <= 6000) return -1;
        // Land 8s behind edge: 4s bank drained on the
        // first segment gap into another reconnect.
        long target = durationMs - 8000;
        if (target < 0) target = durationMs / 2;
        return positionMs < target - 1000 ? target : -1;
    }

    // Built-in local proxy (Ahmed 2027-01-01: SW,
    // FFmpeg and managed buffer with Built-in; Exo
    // relabel rejected). MediaPlayer has no decoder,
    // audio-renderer or buffer API, so the app feeds
    // it from a localhost proxy: one upstream
    // connection, managed ring buffer (cushion/manual
    // Buffer real), FFmpeg audio decoded to AAC in
    // the proxy, video untouched. Live TS/HLS only:
    // VOD/Quran seek/resume stay direct. SW is a
    // HW-exhaustion probe, never labelled proven.
    static boolean builtinProxyEligible(boolean live,
            boolean quran, String ext) {
        if (!live || quran || ext == null) return false;
        // .mpeg/.mpg live is TS bytes under another
        // name: relay it, managed buffer + transform
        // apply. Direct .mp4/.mkv live stays direct
        // (not TS, relay would corrupt it).
        return ".ts".equals(ext) || ".m3u8".equals(ext)
                || ".mpeg".equals(ext) || ".mpg".equals(ext)
                || ext.isEmpty();
    }

    /** Live proxy-first restored (buffer v0.9.197):
     *  direct-first (v194) was a slow-motion diagnostic.
     *  It exonerated the proxy hop (direct still slow
     *  v194/v195) but removed the only buffer protection
     *  Built-in has: no ring bank, no in-proxy upstream
     *  reconnect, and the repeat-rebuffer hold requires
     *  the proxy (builtinHoldStart), so on direct a
     *  cushion grow changed nothing and every jitter
     *  rebuffered (Ahmed v196: "Buffer alot"). Proxy
     *  first again for eligible live, preview and
     *  fullscreen: prebuffer + bank + hold + reconnect
     *  on one connection, unpaced serve (v191) kept, so
     *  the bank transfers to the player instead of
     *  being slice-paced. Direct remains only where
     *  the proxy is ineligible (ext) or VOD/Quran. */
    static boolean builtinDirectFirst(boolean live,
            boolean quran, String ext,
            boolean transformNeeded, int manualBufferMs,
            boolean directBad) {
        return false;
    }

    // Built-in remux proxy (Ahmed 2027-01-01: play
    // everything on any TV with Built-in alone).
    // Direct stays first for VOD (original container,
    // seek/resume proven); remux is the rescue that
    // demuxes the file (MediaExtractor) or the DASH
    // manifest (own MPD + fMP4 parser) and muxes TS
    // into the same proxy/transform, so AC3/EAC3/
    // DTS/Opus sound and MKV/DASH containers play
    // where the platform decoder exists. DASH has no
    // direct form at all, so .mpd starts on remux.
    static final int REMUX_NONE = 0;
    static final int REMUX_VOD = 1; // extractor demux
    static final int REMUX_DASH = 2; // MPD + fMP4

    /** Remux mode for an attempt. dashExt: the form
     *  being opened is .mpd (direct link or declared
     *  form). vodRescueArmed: silent-audio flip or
     *  container/no-picture ladder armed the rescue
     *  for this item. Quran never remuxes (audio
     *  direct, no container problem). Live TS/HLS
     *  keeps the live proxy, never remux. */
    static int remuxMode(boolean live, boolean quran,
            String ext, boolean vodRescueArmed) {
        if (quran || ext == null) return REMUX_NONE;
        if (".mpd".equals(ext)) return REMUX_DASH;
        if (live) return REMUX_NONE;
        if (!vodRescueArmed) return REMUX_NONE;
        if (".ism".equals(ext)) return REMUX_NONE;
        // .ts/.m3u8 VOD rescue also remuxes: TS via
        // extractor demux, HLS via the proxy HLS
        // producer from the start (offset-skipped),
        // both with transform audio + managed bank.
        return REMUX_VOD;
    }

    /** VOD silent-audio rescue may arm remux: picture
     *  playing, audio track the box cannot decode,
     *  rescue not yet spent this open, and the user
     *  did not explicitly pick Platform audio (their
     *  pick wins, same rule as the live flip). */
    static boolean vodSilentRemuxWorth(boolean live,
            boolean quran, boolean rescueDone,
            int manualHoldAudioFfmpeg) {
        // manualHold 0 = explicit Platform pick: their
        // pick wins. -1 auto / 1 transform: remux.
        return !live && !quran && !rescueDone
                && manualHoldAudioFfmpeg != 0;
    }

    /** Container/no-picture ladder step may arm remux
     *  once, after the proven-bad form escape: the
     *  original container itself is what Built-in
     *  cannot parse/decode, so another form/UA repeat
     *  on it is the same dead material. */
    static boolean vodContainerRemuxWorth(boolean live,
            boolean quran, boolean rescueDone,
            boolean containerBad, boolean noPicture) {
        return !live && !quran && !rescueDone
                && (containerBad || noPicture);
    }

    /** DASH representation pick: highest bandwidth at
     *  or under the screen height cap (0 = no cap,
     *  take highest); when every rendition is above
     *  the cap take the lowest (a 4K-only manifest on
     *  a 720p box still plays, decoder permitting).
     *  Audio: highest bandwidth (audio is small).
     *  Returns index into heights/bandwidths, -1 none. */
    static int dashPickVideo(int[] heights,
            long[] bandwidths, int maxHeight) {
        if (heights == null || heights.length == 0)
            return -1;
        int best = -1;
        long bestBw = -1;
        int lowest = -1;
        long lowestBw = Long.MAX_VALUE;
        for (int i = 0; i < heights.length; i++) {
            long bw = bandwidths != null
                    && i < bandwidths.length
                    ? bandwidths[i] : 0;
            if (bw < lowestBw) {
                lowestBw = bw;
                lowest = i;
            }
            if (maxHeight > 0 && heights[i] > maxHeight)
                continue;
            if (bw > bestBw) {
                bestBw = bw;
                best = i;
            }
        }
        return best >= 0 ? best : lowest;
    }

    static int dashPickAudio(long[] bandwidths) {
        if (bandwidths == null
                || bandwidths.length == 0)
            return -1;
        int best = 0;
        for (int i = 1; i < bandwidths.length; i++)
            if (bandwidths[i] > bandwidths[best])
                best = i;
        return best;
    }

    /** Remux session reuse: same upstream/UA/key AND
     *  same mode AND same start offset. A seek changes
     *  the offset, so it must never reuse the old
     *  session (that replayed from the old position). */
    static boolean remuxSessionReusable(int sessionMode,
            int wantMode, long sessionOffsetMs,
            long wantOffsetMs) {
        return sessionMode == wantMode
                && sessionMode != REMUX_NONE
                && Math.abs(sessionOffsetMs
                        - wantOffsetMs) < 1000;
    }

    /** Proxy ring byte cap from cushion: bitrate-aware
     *  via targetBufferBytesFor, hard RAM ceiling so a
     *  100s manual pick on a 4K channel cannot OOM a
     *  cheap box. Floor keeps SD channels banked. */
    static int builtinProxyByteCap(int cushionMs,
            long streamBitrateBps) {
        int cap = targetBufferBytesFor(
                Math.max(6000, cushionMs),
                streamBitrateBps, true, false);
        if (cap < 4 * 1024 * 1024) cap = 4 * 1024 * 1024;
        if (cap > 64 * 1024 * 1024) cap = 64 * 1024 * 1024;
        return cap;
    }

    /** Serve-start bank: small, so channel start stays
     *  fast; the rest of the cushion banks behind the
     *  picture while the proxy paces serving. */
    static int builtinProxyPrebufferMs(int cushionMs) {
        // 0.8s bank max: serving is paced at stream
        // rate, so this bank stays in the ring behind
        // the picture instead of draining into the
        // player in one localhost burst. Bigger only
        // delays channel start.
        return Math.max(400,
                Math.min(800, cushionMs / 10));
    }

    /** Resume bank after the ring drains: half the
     *  cushion clamped 3-15s (same shape as the old
     *  Built-in resume hold, now real bytes). */
    static int builtinProxyResumeMs(int cushionMs) {
        return Math.max(3000,
                Math.min(15000, cushionMs / 2));
    }

    /** Ahead from ring bytes + measured bitrate.
     *  -1 unknown (no bitrate yet), never faked 0. */
    static long builtinProxyAheadMs(long ringBytes,
            long bitrateBps) {
        if (ringBytes < 0 || bitrateBps <= 0) return -1;
        return ringBytes * 8000L / bitrateBps;
    }

    /** TS audio stream_type -> FFmpeg mime to decode,
     *  "" = pass through (AAC/MP3/platform or unknown).
     *  0x81 AC3, 0x87 EAC3, 0x8a DTS, 0x03/0x04 MPEG
     *  audio (MP2 in IPTV TS; mp2 decoder also parses
     *  MP1/MP3 frames it is fed whole). */
    static String builtinProxyAudioMime(int streamType) {
        switch (streamType) {
            case 0x81: return "audio/ac3";
            case 0x87: return "audio/eac3";
            case 0x8a: return "audio/vnd.dts";
            case 0x03:
            case 0x04: return "audio/mpeg-L2";
            default: return "";
        }
    }

    /** Validated audio frame length at d[off], 0 =
     *  not a frame header here. The transform splitter
     *  jumps by this length instead of scanning every
     *  byte for sync: a raw sync scan matches sync
     *  bytes inside compressed data (MP2 sync is only
     *  11 bits, ~0.28 false syncs per 192kbps frame),
     *  and every spurious fragment was another
     *  blocking decode call on the producer thread --
     *  a main reason the buffer never built with
     *  Transform on. Header fields are validated
     *  (sample-rate code, bitrate index, bsid) so
     *  random data rarely passes. */
    static int builtinProxyAudioFrameLength(
            int streamType, byte[] d, int off, int len) {
        if (d == null || off < 0 || len < 4
                || off + 4 > d.length) return 0;
        if (streamType == 0x81 || streamType == 0x87) {
            if ((d[off] & 0xff) != 0x0b
                    || (d[off + 1] & 0xff) != 0x77)
                return 0;
            if (len < 6) return 0;
            int bsid = (d[off + 5] >> 3) & 0x1f;
            if (bsid > 16) return 0;
            if (bsid > 10) {
                // EAC3: 11-bit frame size in words-1.
                int words = (((d[off + 2] & 0x07) << 8)
                        | (d[off + 3] & 0xff)) + 1;
                int bytes = words * 2;
                return bytes >= 64 && bytes <= 8192
                        ? bytes : 0;
            }
            int fscod = (d[off + 4] >> 6) & 0x3;
            int frmsizecod = d[off + 4] & 0x3f;
            if (fscod == 3 || frmsizecod > 37) return 0;
            int[] words48 = {64, 80, 96, 112, 128, 160,
                    192, 224, 256, 320, 384, 448, 512,
                    640, 768, 896, 1024, 1152, 1280};
            int words = words48[frmsizecod / 2];
            if (fscod == 2) words = words * 3 / 2;
            else if (fscod == 1) {
                double exact = words * 48000.0 / 44100.0;
                words = (frmsizecod % 2 == 0)
                        ? (int) Math.floor(exact)
                        : (int) Math.ceil(exact);
            }
            return words * 2;
        }
        if (streamType == 0x8a) {
            if (len < 8
                    || (d[off] & 0xff) != 0x7f
                    || (d[off + 1] & 0xff) != 0xfe
                    || (d[off + 2] & 0xff) != 0x80
                    || (d[off + 3] & 0xff) != 0x01)
                return 0;
            int fsize = ((d[off + 5] & 0x03) << 12)
                    | ((d[off + 6] & 0xff) << 4)
                    | ((d[off + 7] >> 4) & 0x0f);
            int bytes = fsize + 1;
            return bytes >= 64 && bytes <= 16384
                    ? bytes : 0;
        }
        if (streamType == 0x11) {
            // AAC LATM/LOAS: sync 0x2b7, 13-bit
            // AudioMuxLengthBytes. Without this the
            // whole PES queued as one sample and the
            // LATM format was never published.
            if (len < 3) return 0;
            int sync = ((d[off] & 0xff) << 3)
                    | ((d[off + 1] >> 5) & 7);
            if (sync != 0x2b7) return 0;
            int bytes = (((d[off + 1] & 0x1f) << 8)
                    | (d[off + 2] & 0xff)) + 3;
            return bytes >= 16 && bytes <= 8192
                    ? bytes : 0;
        }
        if (streamType == 0x03 || streamType == 0x04) {
            int h = ((d[off] & 0xff) << 24)
                    | ((d[off + 1] & 0xff) << 16)
                    | ((d[off + 2] & 0xff) << 8)
                    | (d[off + 3] & 0xff);
            if ((h >>> 21) != 0x7ff) return 0;
            int version = (h >> 19) & 0x3; // 3=MPEG1
            int layer = (h >> 17) & 0x3;   // 3=I 2=II 1=III
            if (version == 1 || layer == 0) return 0;
            int bitrateIdx = (h >> 12) & 0xf;
            int rateIdx = (h >> 10) & 0x3;
            int padding = (h >> 9) & 0x1;
            if (bitrateIdx == 0 || bitrateIdx == 15
                    || rateIdx == 3) return 0;
            int[] rates = version == 3
                    ? new int[]{44100, 48000, 32000}
                    : version == 2
                            ? new int[]{22050, 24000,
                                    16000}
                            : new int[]{11025, 12000,
                                    8000};
            int rate = rates[rateIdx];
            int[] table;
            if (version == 3) {
                table = layer == 3
                        ? new int[]{0, 32, 64, 96, 128,
                                160, 192, 224, 256, 288,
                                320, 352, 384, 416, 448}
                        : layer == 2
                                ? new int[]{0, 32, 48,
                                        56, 64, 80, 96,
                                        112, 128, 160,
                                        192, 224, 256,
                                        320, 384}
                                : new int[]{0, 32, 40,
                                        48, 56, 64, 80,
                                        96, 112, 128,
                                        160, 192, 224,
                                        256, 320};
            } else {
                table = layer == 3
                        ? new int[]{0, 32, 48, 56, 64,
                                80, 96, 112, 128, 144,
                                160, 176, 192, 224, 256}
                        : new int[]{0, 8, 16, 24, 32,
                                40, 48, 56, 64, 80, 96,
                                112, 128, 144, 160};
            }
            int bitrate = table[bitrateIdx] * 1000;
            int bytes;
            if (layer == 3)
                bytes = (12 * bitrate / rate + padding)
                        * 4;
            else if (layer == 1 && version != 3)
                bytes = 72 * bitrate / rate + padding;
            else
                bytes = 144 * bitrate / rate + padding;
            return bytes >= 32 && bytes <= 4096
                    ? bytes : 0;
        }
        return 0;
    }


    /** LOAS/LATM -> raw AAC (Ahmed v227 preview ok,
     *  fullscreen no sound: Built-in extractor parses
     *  LATM, EgyMayor fed whole LOAS frames to FFmpeg
     *  "aac" decoder, which has no LATM parser in our
     *  trimmed build -- no aac_latm decoder, no latm
     *  parser, avformat disabled. audioFed 2080,
     *  PCM peak 0 bytes 0. Platform AAC likewise
     *  wants raw AAC + csd-0, not LOAS).
     *  Parses StreamMuxConfig/AudioSpecificConfig,
     *  extracts PayloadMux raw AAC bit-exact (payload
     *  usually starts mid-byte). Single stream only
     *  (DVB/IPTV); multi-stream named error. */
    static final class LatmFrame {
        byte[] asc; int sampleRate, channels, profile;
        long frameUs;
        byte[][] payloads = new byte[0][];
        boolean config; String error = "";
    }
    static final class LatmParser {
        private boolean haveConfig;
        private int numSubFrames, frameLengthType;
        private int frameLength, otherDataLenBits;
        private byte[] asc; private int rate, ch, prof;
        private static final class Bits {
            final byte[] d; int pos; // bit pos
            Bits(byte[] d, int byteOff) {
                this.d = d; pos = byteOff * 8;
            }
            int get(int n) {
                if (pos + n > d.length * 8) return -1;
                int v = 0;
                for (int i = 0; i < n; i++) {
                    v = (v << 1) | ((d[pos >> 3]
                            >> (7 - (pos & 7))) & 1);
                    pos++;
                }
                return v;
            }
            int latmValue() {
                int n = get(2);
                if (n < 0) return -1;
                return get(8 * (n + 1));
            }
            byte[] bytes(int n) {
                if (n < 0 || pos + n * 8 > d.length * 8)
                    return null;
                byte[] out = new byte[n];
                for (int i = 0; i < n; i++)
                    out[i] = (byte) get(8);
                return out;
            }
        }
        LatmFrame parse(byte[] d, int off, int len) {
            LatmFrame f = new LatmFrame();
            if (d == null || len < 4 || off + len > d.length) {
                f.error = "short"; return f;
            }
            int sync = ((d[off] & 0xff) << 3)
                    | ((d[off + 1] >> 5) & 7);
            int muxLen = (((d[off + 1] & 0x1f) << 8)
                    | (d[off + 2] & 0xff));
            if (sync != 0x2b7 || muxLen + 3 > len) {
                f.error = "loas sync/len"; return f;
            }
            Bits b = new Bits(d, off + 3);
            int endBit = (off + 3 + muxLen) * 8;
            int useSame = b.get(1);
            if (useSame < 0) { f.error = "eof"; return f; }
            if (useSame == 0) {
                String e = parseConfig(b);
                if (!e.isEmpty()) { f.error = e; return f; }
                f.config = true;
            } else if (!haveConfig) {
                f.error = "no config yet"; return f;
            }
            java.util.List<byte[]> out =
                    new java.util.ArrayList<>();
            for (int sf = 0; sf <= numSubFrames; sf++) {
                int plen;
                if (frameLengthType == 0) {
                    plen = 0; int tmp;
                    do {
                        tmp = b.get(8);
                        if (tmp < 0) {
                            f.error = "payload len eof";
                            return f;
                        }
                        plen += tmp;
                    } while (tmp == 255);
                } else if (frameLengthType == 1) {
                    plen = frameLength;
                } else {
                    f.error = "frameLengthType "
                            + frameLengthType;
                    return f;
                }
                if (plen <= 0 || b.pos + plen * 8 > endBit) {
                    f.error = "payload overrun " + plen;
                    return f;
                }
                byte[] payload = b.bytes(plen);
                if (payload == null) {
                    f.error = "payload eof"; return f;
                }
                out.add(payload);
            }
            f.asc = asc; f.sampleRate = rate;
            f.channels = ch; f.profile = prof;
            // Explicit SBR/PS (AOT 5/29): ASC rate is
            // the OUTPUT rate and one AU decodes to
            // 2048 output frames, so payload PTS
            // advance is 2048/rate, not 1024/rate
            // (v231 sync: half-rate PTS advance made
            // audio labels lag content inside a PES).
            // Implicit SBR (AOT 2, core rate in ASC)
            // already gives 1024/core = 2048/output.
            f.frameUs = rate > 0
                    ? (prof == 5 || prof == 29
                            ? 2048000000L : 1024000000L)
                            / rate
                    : 21333;
            f.payloads = out.toArray(new byte[0][]);
            return f;
        }
        private String parseConfig(Bits b) {
            int version = b.get(1);
            int versionA = 0;
            if (version == 1) {
                versionA = b.get(1);
                if (versionA != 0) return "versionA";
                if (b.latmValue() < 0) return "tara";
            } else if (version < 0) return "eof";
            int sameFraming = b.get(1);
            numSubFrames = b.get(6);
            int numProgram = b.get(4);
            if (sameFraming < 0 || numSubFrames < 0
                    || numProgram < 0) return "config eof";
            if (numProgram != 0) return "multi program";
            int numLayer = b.get(3);
            if (numLayer != 0) return "multi layer";
            int ascStart = -1, ascLenBits = -1;
            if (version == 1) {
                int ascLen = b.latmValue();
                if (ascLen < 0) return "ascLen";
                ascLenBits = ascLen * 8;
            }
            ascStart = b.pos;
            String e = parseAsc(b);
            if (!e.isEmpty()) return e;
            int ascBits = b.pos - ascStart;
            if (ascLenBits >= 0) {
                if (ascBits > ascLenBits) return "asc over";
                if (b.get(ascLenBits - ascBits) < 0
                        && ascLenBits > ascBits)
                    return "asc fill";
                ascBits = ascLenBits;
            }
            // Pack ASC bits as extradata (csd-0).
            Bits rb = new Bits(b.d, 0);
            rb.pos = ascStart;
            asc = rb.bytes((ascBits + 7) / 8);
            if (asc == null) return "asc pack";
            frameLengthType = b.get(3);
            if (frameLengthType == 0) {
                if (b.get(8) < 0) return "bufferFullness";
            } else if (frameLengthType == 1) {
                frameLength = b.get(9) + 20;
                if (frameLength < 20) return "frameLength";
            } else if (frameLengthType >= 3
                    && frameLengthType <= 5) {
                if (b.get(6) < 0) return "celp len";
            } else if (frameLengthType >= 6) {
                if (b.get(1) < 0) return "hvxc len";
            } else return "frameLengthType reserved";
            int other = b.get(1);
            otherDataLenBits = 0;
            if (other == 1) {
                if (version == 1) {
                    otherDataLenBits = b.latmValue();
                    if (otherDataLenBits < 0)
                        return "otherDataLen";
                } else {
                    int esc;
                    do {
                        esc = b.get(1);
                        int tmp = b.get(8);
                        if (esc < 0 || tmp < 0)
                            return "otherDataLen";
                        otherDataLenBits =
                                otherDataLenBits * 256 + tmp;
                    } while (esc == 1);
                }
            } else if (other < 0) return "otherData eof";
            int crc = b.get(1);
            if (crc == 1 && b.get(8) < 0) return "crc";
            if (crc < 0) return "crc eof";
            haveConfig = true;
            return "";
        }
        private String parseAsc(Bits b) {
            prof = b.get(5);
            if (prof == 31) {
                int ext = b.get(6);
                if (ext < 0) return "asc aot ext";
                prof = 32 + ext;
            }
            int srIdx = b.get(4);
            int[] rates = {96000, 88200, 64000, 48000,
                    44100, 32000, 24000, 22050, 16000,
                    12000, 11025, 8000, 7350};
            if (srIdx == 15) rate = b.get(24);
            else if (srIdx >= 0 && srIdx < rates.length)
                rate = rates[srIdx];
            else return "asc srIdx " + srIdx;
            ch = b.get(4);
            if (prof < 0 || rate <= 0 || ch < 0)
                return "asc eof";
            if (prof == 5 || prof == 29) { // SBR/PS
                int extSr = b.get(4);
                if (extSr == 15) { if (b.get(24) < 0)
                        return "asc ext sr"; }
                int extAot = b.get(5);
                if (extAot == 31 && b.get(6) < 0)
                    return "asc ext aot";
                if (extSr < 0 || extAot < 0)
                    return "asc sbr eof";
            }
            // GASpecificConfig for AAC family.
            if (prof >= 1 && prof <= 4 || prof == 6
                    || prof == 7 || prof == 17
                    || prof == 19 || prof == 20
                    || prof == 21 || prof == 22
                    || prof == 23 || prof == 5
                    || prof == 29) {
                if (b.get(1) < 0) return "ga frameLen";
                int depends = b.get(1);
                if (depends == 1 && b.get(14) < 0)
                    return "ga core delay";
                int extFlag = b.get(1);
                if (depends < 0 || extFlag < 0)
                    return "ga eof";
                if (extFlag == 1) {
                    // extensionFlag3 etc: rare; ASC
                    // bits already captured verbatim,
                    // payload offset would drift.
                    return "ga extension";
                }
            }
            if (ch == 0) ch = 2; // PCE in payload
            return "";
        }
    }

    /** Nominal frame duration for PTS advance inside
     *  one PES (codec-reported PCM PTS is the truth
     *  for muxing; this only seeds queued frames). */
    /** AAC frame duration by real rate (v230 LATM
     *  sync: payload PTS incremented fixed 21333us
     *  = 48kHz only; 44.1k frame is 23220us, audio
     *  PTS lagged ~8% inside each PES, voice sync
     *  drift, queue A1774 buffered38s photo). */
    /** AudioTrack PCM buffer bytes (Ahmed v229 Quran
     *  MP3 rate22050 ch2 IllegalArgument invalid
     *  audio buffer size, queue A1800 PCM0): old
     *  max(min,4096,rate/2)=11025 odd bytes, not a
     *  multiple of frame size 4, constructor throws
     *  every PCM chunk. Align up to frame, ignore
     *  min<=0 error values. */
    static int audioTrackBufferBytes(int rate,
            int channels, int minBuffer) {
        int frame = Math.max(2, channels * 2);
        int want = Math.max(4096, rate / 2);
        if (minBuffer > want) want = minBuffer;
        return (want + frame - 1) / frame * frame;
    }

    static long aacFrameUs(int sampleRate) {
        return sampleRate > 0
                ? 1024000000L / sampleRate : 21333;
    }

    static long builtinProxyAudioFrameUs(
            int streamType) {
        switch (streamType) {
            case 0x81:
            case 0x87: return 32000;
            case 0x8a: return 10667;
            case 0x11:
            case 0x0f: return 21333;
            default: return 24000;
        }
    }

    /** Transform lag guard: audio queued in the codec
     *  pipeline / encoder past ~0.75-1s. Only then may
     *  the producer wait in small slices for the codec
     *  to catch up (burst), so AAC is not muxed
     *  seconds behind its video in TS order. At
     *  realtime lag stays below this and the producer
     *  never waits -- the old per-frame waits capped
     *  it at/below realtime and the bank never built. */
    static boolean builtinProxyTransformLagHigh(
            int pendingFrames, long pendingPcmMs) {
        return pendingFrames > 24
                || pendingPcmMs > 1000;
    }

    /** Serving gate: hold the localhost socket (real
     *  rebuffer, bank refills) only when the ring is
     *  empty after start; release at resume bank or
     *  after 8s held (no deadlock on a slow server).
     *  Before first serve, prebuffer gate applies. */
    static boolean builtinProxyServe(boolean started,
            long aheadMs, int cushionMs, long heldMs) {
        if (!started)
            return aheadMs >= builtinProxyPrebufferMs(
                    cushionMs) || heldMs >= 2500;
        if (aheadMs > 0) return true;
        return heldMs >= 8000;
    }

    /** Resume release after a drain. Drain-to-empty is
     *  NORMAL on a realtime TS server (it sends at 1x,
     *  so a 30s cushion can never bank), not a
     *  rebuffer: holding serving for a 1.5s bank or
     *  3s held starved the decoder in bursts -- voice
     *  ok, picture slow (Ahmed v0.9.183 photo: ahead
     *  0.3s, ahead<2s for 10.4s, rebuffers 0). Release
     *  at a 0.5s bank or 1s held; the player's own
     *  internal buffer rides on top of the ring bank,
     *  and pacing below keeps delivery smooth so the
     *  ring stops emptying in the first place. */
    static boolean builtinProxyResumeReady(long aheadMs,
            int cushionMs, long heldMs) {
        // v0.9.188: serve no longer gates on this at
        // all (started client serves as it arrives;
        // the gate quantized delivery burst-silence,
        // slow video sound ok). Kept as the pinned
        // resume-bank shape for the player hold.
        return aheadMs >= Math.min(250,
                        builtinProxyResumeMs(cushionMs))
                || heldMs >= 500;
    }

    /** Serve slice size: ~40ms of media, clamped
     *  8-32KB. Ring chunks arrive as upstream reads
     *  (64KB+, transform flushes bigger); writing one
     *  whole then sleeping its full duration feeds
     *  the decoder burst-gap-burst. Slices + pace per
     *  slice feed it evenly. Unknown bitrate: 16KB. */
    static int builtinProxyServeSliceBytes(long bitrateBps) {
        if (bitrateBps <= 0) return 16384;
        long slice = bitrateBps / 8L * 40L / 1000L;
        if (slice < 8192) return 8192;
        if (slice > 32768) return 32768;
        return (int) slice;
    }

    /** NO serve pace at any bank level (v0.9.191).
     *  Three pace revisions (1.0x, deadline 1.25x thin,
     *  unpaced real bank) all still slow-motioned on
     *  Ahmed's box while other apps played the same
     *  channel fine: v190 ahead 1.7s, played 0:06 in
     *  0:10 watch, rebuffer 0.3s, lagging 0. Slice
     *  pace withholds bytes the decoder could already
     *  hold and quantizes delivery; the bank belongs
     *  in the player, not the ring. Player/socket flow
     *  control is the only truthful pace: a full player
     *  buffer blocks the localhost write, the rest
     *  stays in the ring, and the producer cap pauses
     *  upstream -- exactly how a direct connection
     *  behaves in the apps that play smooth. Upstream
     *  realtime arrival limits feed rate naturally;
     *  bursts transfer to the player instead of being
     *  metered out beside a hanging picture. */
    static long builtinProxyPaceMs(int chunkBytes,
            long bitrateBps, long aheadMs, int cushionMs,
            boolean measured) {
        return 0;
    }

    /** Deadline pacing: next serve deadline from the
     *  previous one, so sleep overshoot and write time
     *  are subtracted from the next sleep instead of
     *  accumulating into a below-realtime feed (slow
     *  motion, v0.9.188). Behind by >250ms (blocked
     *  write, empty ring wait): re-anchor to now, no
     *  burst debt. Caller sleeps deadline - now. */
    static long builtinProxyPaceDeadline(long prevMs,
            long nowMs, long paceMs) {
        if (paceMs <= 0) return nowMs;
        long base = prevMs > nowMs - 250 ? prevMs : nowMs;
        return base + paceMs;
    }

    /** Proxy producer died before the first upstream
     *  byte (HTTP 403 wrong form/UA, connect failure):
     *  the attempt is already proven dead, so the
     *  ladder must fire at the next tick, not at the
     *  6s start timeout. MediaPlayer got a localhost
     *  200 + EOF and sat silent (Ahmed v0.9.183 photo:
     *  attempt 1 HLS HTTP 403 at +0:06, TS picture at
     *  9.8s). Ready/rendered attempts are not this:
     *  bytes delivered means the material proved
     *  itself and in-proxy reconnect owns hiccups. */
    /** VIDEO_TRACK_LAGGING (700) with a thin bank is
     *  starvation, not decoder speed: voice ok,
     *  picture slow, ahead 0.3s, rebuffers 0 (Ahmed
     *  v0.9.183). The old gate discarded exactly
     *  these events (ahead <2s), so nothing acted.
     *  3 in 10s starved = hold resume and bank;
     *  with a real bank the same count is the
     *  decoder ladder (videoTrackLaggingBroken). */
    static boolean builtinStarvedLagging(long aheadMs,
            int count, long windowMs) {
        return aheadMs >= 0 && aheadMs < 2000
                && count >= 3 && windowMs <= 10000;
    }

    /** Sustained thin bank while playing. Thin ring
     *  ALONE is not starvation: on a realtime TS
     *  server the ring sits near 0 while the bank
     *  lives in the player, playing smooth with
     *  rebuffers 0 / lagging 0 -- yet this route
     *  paused it every ~30s, hold never banked,
     *  drift grew, slow/fast/buffering cycle
     *  (Ahmed v0.9.186 photos). Require evidence
     *  the picture actually starved: a lagging
     *  event or a rebuffer this open. The lagging
     *  route above stays the primary trigger. */
    static boolean builtinStarvedLowAhead(long aheadMs,
            long lowSinceMs, long nowMs,
            boolean starvedEvidence) {
        // v0.9.191: ring ahead is NOT player bank once
        // serving is unpaced -- a near-empty ring means
        // the bank transferred to the decoder, which is
        // healthy. Pausing on ring-ahead alone was the
        // hanging hold. Actual starvation evidence is
        // the lagging route above / rebuffer holds.
        return false;
    }

    /** Hold abort: pausing only helps if the bank
     *  actually builds in the ring. 3s held with
     *  <0.5s growth and still under target means
     *  upstream is realtime/slower or serving drains
     *  into the paused player: resume now instead
     *  of the full 8s timeout, and the caller
     *  suppresses repeat holds on this item --
     *  repeating a hold that cannot bank is the
     *  slow/fast cycle itself. */
    static boolean builtinHoldNoGrowth(
            long startAheadMs, long aheadMs,
            int targetMs, long heldMs) {
        return heldMs >= 3000 && targetMs > 0
                && aheadMs >= 0 && aheadMs < targetMs
                && aheadMs < Math.max(0, startAheadMs)
                        + 500;
    }

    /** Failure verdicts name their signal and whether
     *  it was running (Instinct lesson 2027-01-02: a
     *  null/off counter read as zero declared playing
     *  channels dead). A verdict on a signal that was
     *  not running is no verdict at all. */
    static boolean verdictAllowed(boolean signalRunning) {
        return signalRunning;
    }

    static String decidedLine(String signal,
            boolean running, String value) {
        return "DECIDED signal=" + signal
                + " running=" + running
                + (value == null || value.isEmpty()
                        ? "" : " " + value);
    }

    /** Preview->fullscreen launch gate (v227): the
     *  dying preview producer + surface must be gone
     *  before fullscreen opens its upstream/surface,
     *  or the panel refuses the second connection
     *  (preview worked, fullscreen in0 queue0).
     *  Bounded: a hung producer/surface never parks
     *  the press forever. Carry keeps its producer
     *  (same session) and waits surface only. */
    static boolean launchReleaseReady(
            boolean producerAlive, boolean waitProducer,
            boolean surfaceDestroyed, long waitedMs) {
        if (waitedMs >= 2500) return true;
        if (waitProducer && producerAlive) return false;
        return surfaceDestroyed;
    }

    /** EgyMayor retry material step (v227): EgyMayor
     *  had NO ladder, Error shown at once. Alternate
     *  form escape and UA rotation, never the same
     *  combination twice; decoder stage advance is
     *  inside the engine. 0=form, 1=UA. */
    static int egyRetryMaterial(int reconnects) {
        return reconnects % 2 == 0 ? 0 : 1;
    }

    /** A/V sync drift correction (v228): Ahmed MKV
     *  AC3 drift -138ms (audio behind wall clock,
     *  picture ahead of voice) never corrected: old
     *  threshold was 150ms. v230 photo MP2 drift
     *  -87ms corr3 at played 0:03: half-error/40ms
     *  floor converged too slowly, residual audible.
     *  Correct beyond 10ms (v232: 20ms deadband left
     *  residual + vsync ~8ms audible), 3/4 error, cap 80ms per
     *  500ms tick (-87 -> -65 -> ~-22 -> ~-5 in
     *  ~1.5s), only
     *  while the AudioTrack head actually advances
     *  (dead head must never drag the clock, v224
     *  drop cascade). Absurd >=3s is a stale signal,
     *  rebase elsewhere, never correct from it. */
    static long syncDriftCorrectionUs(long diffUs,
            boolean headMoving) {
        if (!headMoving) return 0;
        long a = Math.abs(diffUs);
        if (a <= 10000 || a >= 3000000) return 0;
        long corr = diffUs * 3 / 4;
        return Math.max(-80000, Math.min(80000, corr));
    }

    /** Drift slew ppm (v234 not smooth, corr83):
     *  correction was clockBaseUs += corr, an instant
     *  step up to 80ms every 500ms tick; scheduled
     *  release times jumped tick to tick = judder
     *  even with fps25.5 jitter2ms PTS truth.
     *  Slew clock rate instead, continuous position:
     *  beyond 15ms, rate = 3/4 diff per tick capped
     *  +-4% (40000ppm), dead/absurd head 0. */
    static int syncDriftSlewPpm(long diffUs,
            boolean headMoving) {
        // v235 long-run flicker (Ahmed v234 MP2
        // played4:32 rendered7570 dropped401 late970
        // drift-1993 corr123 slew-40000 rebase4):
        // ppm=diff*1.5 saturated +-4% for any drift
        // over 27ms = bang-bang clock rate, 30fps
        // cadence stretched 4.17% vs 60Hz vsync,
        // flicker while sound ok. Real sample/PTS
        // rate error is ~100ppm class; large drift
        // is stall/base, fixed by rebase/thin-bank
        // hold, never rate. Proportional, cap
        // +-0.5%: diff/20 (100ms->5000ppm cap,
        // 20ms->1000ppm, ~20s time constant).
        if (!headMoving) return 0;
        long a = Math.abs(diffUs);
        if (a <= 15000 || a >= 3000000) return 0;
        long ppm = diffUs / 20;
        // v240 flicker (MP2 drift-1188 slew-5000
        // rebase8 queue450): large drift is stall/
        // base, not rate; 0.5% cadence stretch vs
        // vsync flickers. Cap 0.2% beyond 200ms,
        // small-drift slew unchanged.
        long cap = a > 200000 ? 2000 : 5000;
        return (int) Math.max(-cap,
                Math.min(cap, ppm));
    }

    /** Large-drift audio-master realign (v236 MKV:
     *  drift-1750ms corr106 slew-5000ppm queue
     *  V900 A1632 buffered36.6s, voice not sync,
     *  fine in Shamel): slew cap 0.5% closes
     *  1.75s in ~350s, audible whole movie. Exo/
     *  IJK audio clock: picture holds/drops to
     *  presented voice. One bounded clock jump to
     *  audioPos when drift >400ms, head moving,
     *  bank covers the jump (ahead>700ms for
     *  backward), 5s cooldown, absurd>=3s stays
     *  stale-base relabel. Returns jump us or 0. */
    static long driftRealignUs(long diffUs,
            boolean headMoving, long aheadUs,
            long sinceLastMs) {
        return driftRealignUs(diffUs, headMoving,
                aheadUs, sinceLastMs, false, 0);
    }
    /** Live banked-queue guard (v240 flicker MP2
     *  queueV450 A416 buffered10.5 drift-1188
     *  rebase8 last-1170 slew-5000 late71): VOD
     *  realign jumped live clock back 1.17s into
     *  banked queue every cooldown, scene repeat
     *  flicker, audio hold then starved track,
     *  drift returned, loop. Live banked queue =
     *  no clock-back jump (v239 late-resync twin);
     *  slew/hold/live-edge own live recovery.
     *  VOD MKV realign unchanged. */
    static long driftRealignUs(long diffUs,
            boolean headMoving, long aheadUs,
            long sinceLastMs, boolean live,
            int queueV) {
        long a = Math.abs(diffUs);
        if (!headMoving || a <= 400000
                || a >= 3000000
                || sinceLastMs < 5000) return 0;
        // v242 before-shamel comparison (Ahmed:
        // v235 fine): live drift-realign added v236
        // for MKV, live jumps caused flicker/rebase
        // loops v238-v240 despite guards. Revert
        // live whole: slew/hold/edge own live, VOD
        // MKV realign kept.
        // v244 (Ahmed v242 MP2 edge0 dropped0
        // rendered525 queue61/19 buffered1.5
        // drift-2041 slew-2000 holds6 last2502
        // pos10 played27 total32.7): edge fixed,
        // hold cycle is the lag. Thin hold pauses
        // clock AND track, so drift never closes;
        // resume escape ahead0.7 (lastHold2502 =
        // tier, bank2.5 never reached on realtime
        // delivery) drains thin, reholds: 6 holds
        // ~15s frozen, pos10 in played27. Slew
        // cap2000ppm closes 2s in 1000s. Audio-
        // master realign ONLY thin live (queue<=5
        // ahead<=0.5s, the hold-trigger state):
        // clock back to presented voice once,
        // ahead grows by |diff|, no hold cycle,
        // picture freezes while voice catches, no
        // scene repeat. Banked queue (v238 flicker
        // queue450/79) never jumps; positive drift
        // live never jumps (would skip scene).
        if (live) return diffUs < 0 && queueV <= 5
                && aheadUs <= 500000 ? diffUs : 0;
        if (diffUs < 0 && aheadUs <= 700000)
            return 0;
        return diffUs;
    }

    /** Pre-seek audio/text drop (v236 seeking
     *  slow): cue/cluster/extractor sync frame
     *  starts seconds before target; audio was
     *  queued + decoded then discarded in
     *  writePcm. Drop at demux/decode, keep
     *  150ms preroll for decoder priming. Video
     *  never dropped here: decode from keyframe. */
    static boolean seekDropPreTarget(long ptsUs,
            long startPosMs) {
        return startPosMs > 0
                && ptsUs < startPosMs * 1000
                        - 150000;
    }

    /** Built-in seek-not-landed fallback (v236:
     *  switching to Built-in can't seek, always
     *  start beginning): direct MediaPlayer MKV
     *  seek reset to ~0, retry repeated the same
     *  mp.seekTo and gave up. Arm VOD remux
     *  session at target instead (extractor seek
     *  in proxy, session startPos truth). Quran
     *  direct audio seek stays direct. */
    static boolean builtinSeekRemuxFallback(
            boolean live, boolean quran,
            boolean remuxActive,
            boolean remuxDone) {
        return !live && !quran && !remuxActive
                && !remuxDone;
    }

    /** Player-switch position (v236): capture
     *  before stopping the old engine; store
     *  round-trip lost it when savePos was
     *  resume-guard blocked or curPos read the
     *  stopped player (0). Captured wins, then
     *  queued target, then stored resume. */
    static long switchPosMs(long capturedMs,
            long pendingMs, long storedMs) {
        if (capturedMs > 0) return capturedMs;
        if (pendingMs > 0) return pendingMs;
        return Math.max(0, storedMs);
    }

    /** Thin-bank live hold (v235): realtime server
     *  delivers ~1x, cushion cannot bank, ahead
     *  0.4s queueV4; old buffering gate needed
     *  queues empty + 2s no input, so wall clock
     *  outran media for minutes, frames late/
     *  dropped401, drift-1993, rebase loop.
     *  Clock ahead of media proven (drift<-250ms)
     *  + thin ahead + near-empty video queue =
     *  pause clock/track, bank to resume gate,
     *  all codecs/engines (shared clock). */
    static boolean egyThinBankHold(boolean live,
            int rendered, long aheadUs, int queueV,
            long driftUs, boolean demuxDone) {
        if (!live || rendered <= 0 || demuxDone
                || aheadUs < 0 || queueV > 5)
            return false;
        if (aheadUs < 500000 && driftUs < -250000)
            return true;
        // v238 (Ahmed v236 live MP2 started good,
        // then buffer, then slow: queue V2 A0
        // buffered 0.0s late281 max10170 drift
        // -189 slew-5000): starved evidence with
        // drift -189 never held, clock crawled at
        // live edge, bank never rebuilt, slow
        // forever. Empty bank + near-empty queue +
        // clock ahead of voice 120ms+ is starvation
        // proof, not thin-alone (v186 lesson kept:
        // drift evidence required).
        return aheadUs < 200000 && queueV <= 3
                && driftUs < -120000;
    }

    /** Live hold resume bank (v238, capped v240):
     *  fixed 1.5s resume (v235) drained straight
     *  back to live edge, slow/buffer cycle. v238
     *  bank cap 4s + 8s escape = Ahmed v238 MP2
     *  hangs holds2 lastHold8020ms resumeBank4
     *  buffered0.4 queueV7 drift-31 rendered602:
     *  delivery below realtime/bursty, ahead grew
     *  slow, frozen picture 8s = hang. Cap bank
     *  2.5s (Shamel start/resume class), floor
     *  1.5s small cushion kept. */
    static int egyLiveResumeBankMs(int cushionMs,
            int holds) {
        int bank = rebufferResumeMs(cushionMs,
                Math.max(1, holds));
        return Math.max(1500, Math.min(2500, bank));
    }

    /** Live hold resume (v238, tiered escape v240):
     *  real bank, or escape long hold on smaller
     *  bank when delivery below realtime. Never
     *  8s frozen: 2.5s hold + 0.7s ahead resumes,
     *  4s hold + 0.35s ahead resumes (photo
     *  buffered0.4 queue7 drift-31 sane at resume,
     *  thin-hold will not instantly rehold:
     *  queue>5/drift>-120). Ahead ~0 = no media,
     *  resume would freeze at once, keep holding
     *  for delivery/reconnect verdict. */
    static boolean egyLiveResume(long aheadUs,
            int bankMs, long holdMs,
            boolean demuxDone) {
        return demuxDone
                || aheadUs > bankMs * 1000L
                || (holdMs >= 2500
                        && aheadUs > 700000)
                || (holdMs >= 4000
                        && aheadUs > 350000);
    }

    /** Clock preroll at gate (v228): clock anchored
     *  at head PTS with no preroll, audio audible at
     *  once while HW decoder pipeline filled, first
     *  frames late/dropped (MKV late51 max1471
     *  dropped38). VOD 250ms, live 120ms, audio-only
     *  0 (no picture to sync, Quran/radio start). */
    static long syncPrerollMs(boolean live,
            boolean noVideo) {
        return syncPrerollMs(live, noVideo, false);
    }
    // v237: VOD seek preroll 250->80ms. First
    // frame already decoded at anchor; PTS
    // scheduling keeps sync, 250 was pure delay.
    static long syncPrerollMs(boolean live,
            boolean noVideo, boolean seek) {
        if (noVideo) return 0;
        if (seek && !live) return 80;
        return live ? 120 : 250;
    }

    /** AAC decoder priming frames to trim at session
     *  start (v231 LATM sync, Ahmed v230 photos
     *  drift -6/+11ms corr3/7 rendered642/333 yet
     *  audible sync off): drift measures PTS labels
     *  (audioBase + presented head) and reads ~0,
     *  but the AAC decoder (platform c2 and FFmpeg
     *  alike, skip_samples ignored) emits priming
     *  PCM before the first AU content. Every PCM
     *  byte written is therefore content-late by
     *  the priming duration while its label says
     *  on time: voice LATE vs picture, invisible
     *  to drift correction. Sign from code: audio
     *  content delay only adds (priming + track
     *  buffer, label-compensated), video content
     *  has no priming shift (output PTS = frame
     *  PTS, timestamped release), so net initial
     *  offset is voice late, not early. Trim one
     *  AAC frame of priming (1024 output frames,
     *  2048 for explicit SBR/PS AOT 5/29) from the
     *  PCM stream front each session (start/seek/
     *  zap/rescue restart; preview carry same
     *  session never re-trims). Other codecs 0:
     *  MP2/MP3/AC3/Quran untouched. */
    static int syncPrimingFrames(String mime,
            int profile) {
        if (mime == null) return 0;
        String m = mime.trim().toLowerCase(
                java.util.Locale.US);
        if (!m.equals("audio/mp4a-latm")
                && !m.equals("audio/aac")
                && !m.equals("audio/aacp")
                && !m.equals("audio/x-aac"))
            return 0;
        return profile == 5 || profile == 29
                ? 2048 : 1024;
    }


    /** Normalized PTS (v232 MP2 sync, Ahmed v230
     *  rendered2278 drift-22 corr8 audible off):
     *  normPts clamped pts-firstPtsUs at 0. First
     *  noted sample sets the base; the other track
     *  commonly starts earlier content (audio PES
     *  before first video frame or reverse), and
     *  clamping shifted every label of the earlier
     *  track late by the first A/V PTS difference
     *  (tens to hundreds of ms, all codecs, drift
     *  labels read ~0 because hold/base/schedule
     *  all used clamped labels, avOff Info hid it
     *  by showing clamped first PTS). Keep the
     *  signed difference: earlier track labels go
     *  negative, clock anchors at head (earliest),
     *  both tracks present on one PTS timeline. */
    static long syncNormPtsUs(long firstPtsUs,
            long ptsUs) {
        return ptsUs - firstPtsUs;
    }

    /** Exact audio frame duration from header
     *  (v232): emitPes advanced PES-internal PTS
     *  by fixed builtinProxyAudioFrameUs (MP2
     *  24000us = 1152/48k only; 44.1k frame is
     *  26122us, 32k 36000us, Layer I 384 samples,
     *  MPEG2 Layer III 576; AC3 1536/rate not
     *  fixed 32000; DTS (nblks+1)*32 samples).
     *  Labels lagged content inside every PES at
     *  non-48k rates, hold/drift chased wrong PTS.
     *  0 = unknown header, caller falls back. */
    static long audioFrameUs(int streamType,
            byte[] d, int off) {
        if (d == null || off < 0 || off + 4 > d.length)
            return 0;
        if (streamType == 0x03 || streamType == 0x04) {
            int h = ((d[off] & 0xff) << 24)
                    | ((d[off + 1] & 0xff) << 16)
                    | ((d[off + 2] & 0xff) << 8)
                    | (d[off + 3] & 0xff);
            if ((h >>> 21) != 0x7ff) return 0;
            int version = (h >> 19) & 0x3;
            int layer = (h >> 17) & 0x3;
            int rateIdx = (h >> 10) & 0x3;
            if (version == 1 || layer == 0
                    || rateIdx == 3) return 0;
            int[] rates = version == 3
                    ? new int[]{44100, 48000, 32000}
                    : version == 2
                            ? new int[]{22050, 24000,
                                    16000}
                            : new int[]{11025, 12000,
                                    8000};
            int samples = layer == 3 ? 384
                    : layer == 1 && version != 3
                            ? 576 : 1152;
            return samples * 1000000L / rates[rateIdx];
        }
        if (streamType == 0x81 || streamType == 0x87) {
            if ((d[off] & 0xff) != 0x0b
                    || (d[off + 1] & 0xff) != 0x77
                    || off + 6 > d.length) return 0;
            int fscod = (d[off + 4] >> 6) & 0x3;
            if (fscod == 3) return 0;
            int[] rates = {48000, 44100, 32000};
            int bsid = (d[off + 5] >> 3) & 0x1f;
            int samples = 1536;
            if (bsid > 10) {
                // E-AC3 numblkscod bits 5-4 of
                // byte 4: 1/2/3/6 blocks of 256.
                int[] blocks = {1, 2, 3, 6};
                samples = 256 * blocks[
                        (d[off + 4] >> 4) & 0x3];
            }
            return samples * 1000000L / rates[fscod];
        }
        if (streamType == 0x8a) {
            if (off + 10 > d.length) return 0;
            int sfreq = (d[off + 8] >> 2) & 0x0f;
            int[] rates = {0, 8000, 16000, 32000, 0,
                    0, 11025, 22050, 44100, 0, 0,
                    12000, 24000, 48000, 96000,
                    192000};
            int rate = rates[sfreq];
            if (rate <= 0) return 0;
            int nblks = ((d[off + 4] & 0x01) << 6)
                    | ((d[off + 5] >> 2) & 0x3f);
            return (nblks + 1) * 32L * 1000000L / rate;
        }
        return 0;
    }

    /** Codec feed pacing (v228): demux ran 30s
     *  ahead, codec fed unlimited (fed1257 rendered
     *  1112, queue V703 A937), scheduled output
     *  buffers held, burst late. Feed at most 1.5s
     *  ahead of the clock; B-frame reorder needs
     *  far less. No clock yet = feed (gate fill). */
    static boolean syncFeedAheadOk(long samplePtsUs,
            long posUs, boolean clockStarted) {
        return !clockStarted
                || samplePtsUs <= posUs + 1500000;
    }

    /** EgyMayor AFR apply (v243 smooth): measured
     *  fps needs 50 demux samples, gate rendered==0
     *  in egyTick raced first render (500ms tick),
     *  25fps stayed 60Hz judder (DISPLAY @60Hz
     *  video 25fps photos). Apply on stable fps
     *  change early in play; late switch blank
     *  worse than judder, cap rendered<500. */
    static boolean egyAfrApply(float fps, float curFps,
            int rendered, int videoW, int videoH) {
        return fps > 0 && videoW > 0 && videoH > 0
                && rendered < 500
                && Math.abs(fps - curFps) > 0.5f;
    }

    /** Audio-only proof (v228 Quran/radio): no
     *  rendered frame ever, PCM bytes are the proof.
     *  egyTick gated ready/focus/save/timeout on
     *  rendered>0, working Quran was ladder-killed
     *  at start timeout and Continue never saved. */
    static boolean audioOnlyProof(boolean quran,
            boolean noVideo, long pcmBytes) {
        return (quran || noVideo) && pcmBytes > 0;
    }

    static boolean builtinProxyDeadBeforeFirstByte(
            boolean producerDone, long upstreamBytes,
            boolean readyOnce, boolean renderedFrame) {
        return producerDone && upstreamBytes <= 0
                && !readyOnce && !renderedFrame;
    }

    /** In-proxy upstream reconnect backoff by
     *  consecutive failure count (1 = first failure):
     *  0.5/1/2/2/2s = 5 reconnects, then -1 give up
     *  and the normal retry ladder decides. Never
     *  reconnect before the first upstream media
     *  byte of the session: a 401/403/wrong-form
     *  start must reach the ladder at once to change
     *  material, not retry the same material inside
     *  the proxy. Once bytes have delivered, the
     *  material is proven and a drop is a hiccup to
     *  ride. The caller also gates attempts to a
     *  ~20s outage window and resets the count after
     *  a connection that actually delivered (see
     *  builtinProxyReconnectBudgetReset), so a drop
     *  hours in reconnects but a server delivering
     *  nothing cannot loop inside the proxy
     *  forever. */
    static long builtinProxyReconnectDelayMs(
            long upstreamBytesDelivered,
            int consecutiveFailures) {
        if (upstreamBytesDelivered <= 0) return -1;
        switch (consecutiveFailures) {
            case 1: return 500;
            case 2: return 1000;
            case 3:
            case 4:
            case 5: return 2000;
            default: return -1;
        }
    }

    /** In-proxy reconnect budget reset: a connection
     *  that delivered real media proves the material
     *  again, however short it lived. The old rule
     *  needed BOTH 10s+ AND 512KB+, so a flapping
     *  server delivering a burst then closing every
     *  few seconds burned all 5 reconnects while
     *  media was flowing; the producer then died,
     *  serve EOF'd the player and the ladder showed
     *  a visible reconnect (stream ended +0:27,
     *  restart +0:29, Ahmed v0.9.200, rebuffers 0).
     *  Either proof resets: 512KB+ delivered, or a
     *  10s+ connection that delivered anything. A
     *  connection delivering nothing (refused, hang
     *  to read timeout) never resets, so a dead
     *  server still exhausts the budget and reaches
     *  the ladder. Worked-before live rides inside
     *  the proxy; the player never sees EOF. */
    static boolean builtinProxyReconnectBudgetReset(
            long connMs, long connBytes) {
        // v211 restore v198 exact: BOTH proofs.
        // v201 either-proof let burst-then-close
        // servers reconnect inside the proxy
        // forever (buffering/reconnecting alot,
        // Ahmed 2027-01-02), never escaping to
        // the form/UA ladder that found a stable
        // material in the v198 photos.
        return connMs >= 10000
                && connBytes >= 512 * 1024;
    }

    /** Replacement localhost client on a reused
     *  session (generation 2+): serve at once from a
     *  non-empty ring, never reapply the fresh-start
     *  prebuffer gate -- the bank already exists and
     *  the player is restarting, not starting. A
     *  first client, or an empty ring, keeps the
     *  normal prebuffer gate. */
    static boolean builtinProxyServeImmediately(
            int clientGen, long ringBytes) {
        return clientGen > 1 && ringBytes > 0;
    }

    /** Upstream backpressure hysteresis: pause reading
     *  at cap, resume below 95%. The old 75% resume
     *  parked the upstream reader for seconds per cycle
     *  (byte-cap full 10.1s, v0.9.184): a realtime IPTV
     *  server whose socket is not read drops/kicks the
     *  one connection or queues a PTS gap, and the
     *  player rebuffers beside a full ring. Short
     *  pauses keep the upstream flowing; chunk-sized
     *  overshoot cannot flap per packet (64KB chunks
     *  vs a 5% band on a multi-MB cap). */
    static boolean builtinProxyUpstreamPaused(
            boolean paused, long ringBytes, int capBytes) {
        if (capBytes <= 0) return false;
        if (!paused) return ringBytes >= capBytes;
        return ringBytes > capBytes * 95L / 100;
    }

    static String builtinProxyInfoLine(boolean active,
            boolean ffmpegAudio, String audioCodec,
            long aheadMs, long ringBytes, int capBytes,
            int cushionMs) {
        return builtinProxyInfoLine(active, ffmpegAudio,
                audioCodec, aheadMs, ringBytes, capBytes,
                cushionMs, 0);
    }

    static String builtinProxyInfoLine(boolean active,
            boolean ffmpegAudio, String audioCodec,
            long aheadMs, long ringBytes, int capBytes,
            int cushionMs, int upstreamReconnects) {
        if (!active) return "Built-in proxy off (direct)";
        return "Built-in proxy on \u00b7 buffer "
                + (aheadMs >= 0
                        ? formatSeconds(aheadMs) : "\u2014")
                + " ahead \u00b7 ring "
                + formatMb(ringBytes) + " / "
                + formatMb(capBytes)
                + " \u00b7 cushion "
                + formatSeconds(cushionMs)
                + " \u00b7 audio "
                + (ffmpegAudio
                        ? "SW transform"
                                + (audioCodec == null
                                        || audioCodec.isEmpty()
                                        ? "" : " " + audioCodec)
                                + " \u2192 AAC"
                        : "platform")
                + (upstreamReconnects > 0
                        ? " \u00b7 upstream reconnects "
                                + upstreamReconnects
                        : "");
    }

    /** CONNECTIONS live line (Info, Ahmed audit):
     *  count is KNOWN provider connections only --
     *  the stream holder (proxy session or direct
     *  platform player) plus tracked in-flight panel
     *  downloads (Api.PANEL_CONNS). Posters/auth are
     *  not socket-tracked, so the line says "known"
     *  and names the panel gate state instead of
     *  faking a total. Fullscreen/preview/starting
     *  name the surface holding the one stream;
     *  they never add a second count beside the
     *  proxy upstream that serves them. */
    static String connectionsLabel(boolean fullscreen,
            boolean preview, boolean starting,
            boolean proxySession, boolean proxyUpstreamOpen,
            boolean directPlayer, int panelInFlight,
            boolean panelGateClosed) {
        int panel = Math.max(0, panelInFlight);
        int count = (proxySession || directPlayer ? 1 : 0)
                + panel;
        StringBuilder holders = new StringBuilder();
        String surface = fullscreen
                ? (starting ? "fullscreen starting"
                        : "fullscreen")
                : preview ? (starting ? "preview starting"
                        : "preview")
                : starting ? "stream starting" : "";
        if (!surface.isEmpty()) {
            holders.append(surface);
            if (proxySession)
                holders.append(proxyUpstreamOpen
                        ? " (proxy upstream open)"
                        : " (proxy session, between"
                                + " upstream requests)");
            else if (directPlayer)
                holders.append(" (direct player)");
            else holders.append(" (no upstream open)");
        } else if (proxySession || directPlayer) {
            holders.append(proxySession
                    ? (proxyUpstreamOpen
                            ? "proxy upstream open"
                            : "proxy session, between"
                                    + " upstream requests")
                    : "direct player");
        }
        if (panel > 0) {
            if (holders.length() > 0) holders.append(" + ");
            holders.append("panel download x").append(panel);
        }
        if (holders.length() == 0)
            holders.append("none known");
        return "CONNECTIONS " + count + " known: " + holders
                + " \u00b7 panel gate "
                + (panelGateClosed ? "closed" : "open")
                + (panel == 0 ? " \u00b7 panel downloads 0"
                        : "");
    }

    /** One-photo summary near Info top: start total,
     *  played, ahead (min while playing, when known),
     *  rebuffers count/total, last HTTP code when
     *  any. No channel/category name. -1 = unknown,
     *  shown as a dash, never faked. */
    static String infoSummaryLine(long startTotalMs,
            long playedMs, long aheadMs, long minAheadMs,
            int rebuffers, long rebufferTotalMs,
            int httpCode) {
        StringBuilder sb = new StringBuilder("Summary: start ");
        sb.append(startTotalMs >= 0
                ? formatSeconds(startTotalMs) : "\u2014");
        sb.append(" \u00b7 played ").append(playedMs >= 0
                ? playedTime(playedMs) : "\u2014");
        sb.append(" \u00b7 ahead ").append(aheadMs >= 0
                ? formatSeconds(aheadMs) : "\u2014");
        if (minAheadMs >= 0)
            sb.append(" (min ")
                    .append(formatSeconds(minAheadMs))
                    .append(")");
        sb.append(" \u00b7 rebuffers ")
                .append(Math.max(0, rebuffers))
                .append(" (")
                .append(formatSeconds(rebufferTotalMs))
                .append(")");
        if (httpCode > 0)
            sb.append(" \u00b7 HTTP ").append(httpCode);
        return sb.toString();
    }

    /** Transform honesty: the codec needed the
     *  platform-decoder transform but this box ships
     *  no decoder for it (PlatformPcmDecoder.available
     *  was false at the decision site). Empty codec
     *  = no line. dropped = remux dropped the audio
     *  track; otherwise original audio passed
     *  through untouched (TV may still decode it). */
    static String transformMissingLabel(String codec,
            boolean dropped) {
        if (codec == null || codec.trim().isEmpty())
            return "";
        return "Transform: no platform decoder for "
                + codec.trim() + " on this box"
                + (dropped ? " (audio track dropped)"
                        : " (original audio passed through)");
    }

    static String builtinSwProbeLabel(boolean requested,
            int heldHwDecoders, boolean rendered) {
        if (!requested) return "HW";
        if (heldHwDecoders <= 0)
            return "SW probe: no HW decoder held, "
                    + "actual unreported";
        return "SW probe: " + heldHwDecoders
                + " HW decoder(s) held"
                + (rendered ? ", picture rendered" : "")
                + ", actual unreported by Built-in";
    }

    /** Transform producing silence: many frames fed to
     *  the platform decoder, zero AAC frames muxed, over
     *  a real time span (pipeline latency is a few
     *  frames, never 40 frames / 3s). Rescue is Platform
     *  audio (original codec passes through untouched),
     *  once per item, never a flip loop. */
    static boolean builtinTransformSilent(int framesIn,
            int aacFrames, int pcmPeak, long elapsedMs) {
        return framesIn >= 40 && elapsedMs >= 3000
                && (aacFrames == 0 || pcmPeak == 0);
    }

    static boolean builtinProxyAudioType(int streamType) {
        return streamType == 0x03 || streamType == 0x04
                || streamType == 0x0f || streamType == 0x11
                || streamType == 0x81 || streamType == 0x87
                || streamType == 0x8a || streamType == 0x06;
    }

    /** Restored tab must be a real section (0 Live 1 Movies 2 Series). */
    static int clampTab(int t) { return t < 0 || t > 2 ? 0 : t; }
    static int clampLevel(int l) { return l < 0 || l > 2 ? 0 : l; }
}
