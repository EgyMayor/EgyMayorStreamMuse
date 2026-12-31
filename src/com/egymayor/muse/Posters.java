package com.egymayor.muse;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/**
 * Poster/logo loader: memory LRU + on-disk LRU + downsampled decode.
 *
 * Disk cache: cacheDir/posters, one downsampled image per URL
 * (file name = SHA-256 of the URL), capped at 8 MB, trimmed
 * oldest-mtime-first down to 6 MB (was 100, then 24: storage
 * slimming; ~800 posters still fit, many browsing screens). A disk hit is served even
 * while scrolling / in Off mode: it costs no network and keeps
 * rows from blanking on rebind. Transparent logos are stored as
 * PNG (JPEG would bake them onto black); posters as JPEG. The
 * file name keeps its .jpg suffix either way — decode sniffs the
 * content, not the name.
 *
 * Modes (Store setting "poster_mode", values "Off"/"Idle"/"Always";
 * default "Idle"). The mode gates NETWORK fetches only:
 *   Off    - never fetch; memory/disk hits still show.
 *   Idle   - fetch only when not paused (scrolling sets {@link #paused}).
 *   Always - fetch even while scrolling.
 *
 * Robustness notes (the "no posters in Movies/Series" fix):
 *  - Redirects are followed MANUALLY, including http->https.
 *    HttpURLConnection only auto-follows same-protocol redirects,
 *    and the commonest poster host (image.tmdb.org, sent as http://
 *    by most panels) 301s to https — the old code decoded the
 *    redirect HTML body, failed, and cached the failure forever.
 *  - Failures are cached with an EXPIRY (minutes, longer for 404),
 *    never permanently: one timeout during a catalogue refresh
 *    used to blank that poster for the whole process lifetime.
 *  - URLs are percent-encoded (spaces/unicode/Arabic filenames),
 *    protocol-relative and scheme-less values are made absolute.
 *  - A resolve dropped because scrolling paused the loader is
 *    parked and retried when scrolling stops (or after a few
 *    seconds), instead of depending on a rebind that may never come.
 *
 * Wiring for MainActivity: call {@link #init(Context)} once early
 * (idempotent; safe to call again after the setting changes), or
 * {@link #setMode(String)} for a live change. If init is never
 * called, load() still works memory-only with the default mode.
 * Always pass the real URL to load() even in Off mode: Off gates
 * the network here, and cached posters must still show.
 */
final class Posters {
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(memCacheBytes()) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };
    /** One resolve job; identity lets a dropped queue entry
     *  clear its IN_FLIGHT claim (DiscardOldestPolicy dropped
     *  the task but left the claim, so that poster stayed
     *  blank and unretryable until process death). */
    private static final class ResolveTask implements Runnable {
        final String url; final boolean prefetch;
        ResolveTask(String url, boolean prefetch) {
            this.url = url; this.prefetch = prefetch;
        }
        @Override public void run() { resolve(url, prefetch); }
    }

    /** Bounded queues, drop-oldest WITH claim cleanup. */
    private static java.util.concurrent.RejectedExecutionHandler
            dropOldestClearingClaim() {
        return (r, exec) -> {
            Runnable old = exec.getQueue().poll();
            if (old instanceof ResolveTask)
                synchronized (IN_FLIGHT) {
                    IN_FLIGHT.remove(((ResolveTask) old).url);
                }
            if (!exec.isShutdown()) exec.execute(r);
        };
    }

    // Bounded + drop-oldest: fast scrolling used to enqueue
    // thousands of stale fetches ahead of visible posters.
    private static final ExecutorService POOL =
            new java.util.concurrent.ThreadPoolExecutor(4, 4, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(96),
                    Ui.backgroundFactory("poster"),
                    dropOldestClearingClaim());
    /** Prefetch: own single thread, bounded queue (was
     *  unbounded: stale lists queued minutes of fetches
     *  ahead of the current screen). */
    private static final ExecutorService PREFETCH =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(64),
                    Ui.backgroundFactory("poster-prefetch"),
                    dropOldestClearingClaim());
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static long diskCapBytes() {
        try {
            File d = diskDir;
            long free = d == null ? 0 : new android.os.StatFs(
                    d.getAbsolutePath()).getAvailableBytes();
            return CacheLogic.posterDiskCap(free);
        } catch (Exception e) { return StorageLogic.POSTER_CAP_BYTES; }
    }
    private static final int MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024;
    private static int maxPrefetch() { return CacheLogic.posterPrefetchMax(lowRam); }
    private static final long FAIL_RETRY_MS = 2L * 60 * 1000;      // transient
    private static final long FAIL_RETRY_404_MS = 30L * 60 * 1000; // gone
    /** Paused longer than this = scroll-end event was lost; resume anyway. */
    private static final long PAUSE_MAX_MS = 5000;

    static volatile boolean paused;
    /** Fullscreen/preview playing: Idle poster fetches yield
     *  bandwidth to the stream (Always mode still wins: the
     *  user explicitly asked for posters at all times). */
    private static volatile boolean playbackPaused;
    static void setPlaybackPaused(boolean p) {
        playbackPaused = p;
        if (!p) schedulePendingCheck(0);
    }
    private static volatile long pausedAt;
    private static volatile String mode = "Idle";
    /** Held strong: SharedPreferences keeps only a weak ref to
     *  its listeners. Keeps the cached {@link #mode} in sync
     *  with ANY writer of the setting (Store.setPosterMode,
     *  settings import), so mode() never re-reads prefs on
     *  the fetch/scroll hot path. */
    private static android.content.SharedPreferences
            .OnSharedPreferenceChangeListener modeListener;
    private static volatile Context appCtx;
    private static volatile File diskDir;
    private static final AtomicLong diskBytes = new AtomicLong(-1);
    private static final AtomicBoolean trimming = new AtomicBoolean();

    /** URLs with a fetch/disk-read in flight, and views waiting on them. */
    private static final Map<String, List<WeakReference<ImageView>>> IN_FLIGHT =
            new HashMap<>();
    /** Resolves parked by scroll-pause, retried on resume. */
    private static final Map<String, List<WeakReference<ImageView>>> PENDING =
            new HashMap<>();
    /** URL -> epoch ms when it may be retried. Expiring, never permanent. */
    private static final Map<String, Long> FAILED = new HashMap<>();
    private static boolean pendingCheckScheduled;

    private static volatile boolean lowRam;
    private static int memCacheBytes() {
        return CacheLogic.posterMemBytes(
                Runtime.getRuntime().maxMemory(), lowRam);
    }

    /** Shed memory under pressure: half, or all + queues. */
    static void trimMemory(boolean all) {
        if (all) {
            CACHE.evictAll();
            synchronized (FAILED) { FAILED.clear(); }
            // PENDING is guarded by IN_FLIGHT everywhere else
            // (claim/resolve/schedulePendingCheck); clearing it
            // under its own monitor raced those mutations.
            synchronized (IN_FLIGHT) { PENDING.clear(); }
        } else {
            CACHE.trimToSize(CACHE.maxSize() / 2);
        }
    }

    /**
     * Set the disk cache dir and read poster_mode from the same prefs
     * Store uses ("muse" / "set_poster_mode"). Idempotent; the first
     * call also measures the cache and trims it in the background.
     */
    static void init(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            boolean lr = am != null && (am.isLowRamDevice()
                    || am.getMemoryClass() <= 128);
            if (lr != lowRam) { lowRam = lr; CACHE.resize(memCacheBytes()); }
        } catch (Exception ignored) { }
        paused = false; // a fresh screen must not inherit a stuck pause
        try {
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("muse",
                            Context.MODE_PRIVATE);
            setMode(sp.getString("set_poster_mode", "Idle"));
            if (modeListener == null) {
                modeListener = (prefs, key) -> {
                    // key == null means prefs were cleared.
                    if (key == null
                            || "set_poster_mode".equals(key)) {
                        try {
                            setMode(prefs.getString(
                                    "set_poster_mode", "Idle"));
                        } catch (Exception ignored) { }
                    }
                };
                sp.registerOnSharedPreferenceChangeListener(
                        modeListener);
            }
        } catch (Exception ignored) { }
        if (diskDir != null) return;
        try {
            File dir = new File(ctx.getCacheDir(), "posters");
            if (!dir.exists()) dir.mkdirs();
            if (dir.isDirectory()) {
                diskDir = dir;
                PREFETCH.submit(Posters::measureAndTrim);
            }
        } catch (Exception ignored) { /* memory-only fallback */ }
    }

    /**
     * Live mode change; unknown values fall back to Idle. The
     * cached field is kept in sync by init()'s prefs listener
     * (any writer of set_poster_mode, incl. settings import)
     * and by Store.setPosterMode calling this directly.
     * Switching away from Off is a user "try again" signal:
     * forget cached failures and wake any parked resolves.
     */
    static void setMode(String m) {
        String next = "Off".equals(m) || "Always".equals(m) ? m : "Idle";
        boolean changed = !next.equals(mode);
        mode = next;
        if (changed && !"Off".equals(next)) {
            synchronized (FAILED) { FAILED.clear(); }
            schedulePendingCheck(0);
        }
    }

    /** Cached mode: no prefs read (this is called per fetch
     *  decision and per parked-resolve check). Invalidation is
     *  the init() prefs listener + setMode() above. */
    static String mode() { return mode; }

    /** Stream is starting/playing and posters must yield CPU
     *  and bandwidth to it. Always mode is the user's explicit
     *  override and wins during steady playback, but still
     *  yields the capped stream-start window (prepare to
     *  first frame + tail): that is exactly when poster
     *  CPU/bandwidth delays channel start. */
    private static boolean yieldToPlayback() {
        if (!playbackPaused) return false;
        if (!"Always".equals(mode)) return true;
        return System.currentTimeMillis()
                < Learn.streamStartYieldUntilMs();
    }

    /** Scroll state from MainActivity; resuming wakes parked resolves. */
    static void setPaused(boolean p) {
        if (p && !paused) pausedAt = System.currentTimeMillis();
        paused = p;
        if (!p) schedulePendingCheck(0);
    }

    private static boolean fetchAllowed() {
        String m = mode();
        if ("Always".equals(m)) return true;
        if (!"Idle".equals(m)) return false;
        if (playbackPaused) return false;
        if (!paused) return true;
        // Lost scroll-end event (view rebuilt mid-fling, tab switch):
        // never stay paused forever.
        if (System.currentTimeMillis() - pausedAt > PAUSE_MAX_MS) {
            paused = false;
            return true;
        }
        return false;
    }

    static void load(ImageView view, String rawUrl) {
        String url = normalizeUrl(rawUrl);
        // Same poster already showing: keep it (clearing first was
        // the scroll flicker — every rebind blanked the thumb).
        if (url != null && url.equals(view.getTag())
                && view.getDrawable() != null) return;
        // Same url already claimed for THIS view: a rebind
        // while loading must not blank it or queue a second
        // waiter (duplicate delivery invalidates per copy).
        if (url != null && url.equals(view.getTag())
                && alreadyWaiting(url, view)) return;
        view.setTag(url);
        if (url == null) {
            view.setImageBitmap(null);
            view.setBackgroundColor(0); // placeholder initial shows
            return;
        }
        Bitmap hit = CACHE.get(url);
        if (hit != null) { show(view, hit); return; }
        view.setImageBitmap(null); // placeholder initial shows through
        // Negative cache: a failed/missing logo must not
        // requeue disk/network work on every rebind/recycle
        // (catalogue draw storm). Retry after its expiry.
        if (!"Off".equals(mode()) && failedRecently(url)) {
            view.setBackgroundColor(0);
            return;
        }
        view.setBackgroundColor(0);
        if (!claim(url, view)) return; // in flight/parked; view is queued
        POOL.execute(new ResolveTask(url, false));
    }

    private static void show(ImageView view, Bitmap bmp) {
        view.setImageBitmap(bmp);
        // Opaque backing once a real image is in: a transparent PNG
        // logo must not let the placeholder initial show through it,
        // and a poster must fully cover the initial letter.
        view.setBackgroundColor(Ui.SURF2);
    }

    /**
     * Warm memory+disk for URLs about to scroll into view. Low
     * priority (own single thread), capped, deduped, mode-aware:
     * Off fetches nothing; Idle skips items still queued when
     * scrolling starts. Safe to call with null/empty/duplicates.
     */
    static void prefetch(List<String> urls) {
        if (urls == null || urls.isEmpty() || "Off".equals(mode())) return;
        int n = 0;
        for (String raw : urls) {
            if (n >= maxPrefetch()) break;
            String url = normalizeUrl(raw);
            if (url == null) continue;
            if (CACHE.get(url) != null || failedRecently(url)) continue;
            if (!claim(url, null)) continue;
            n++;
            PREFETCH.execute(new ResolveTask(url, true));
        }
    }

    /** Register interest in url; false = someone else is already on it. */
    private static boolean claim(String url, ImageView view) {
        synchronized (IN_FLIGHT) {
            List<WeakReference<ImageView>> waiters = IN_FLIGHT.get(url);
            if (waiters == null) waiters = PENDING.get(url);
            if (waiters != null) {
                if (view != null && !hasWaiter(waiters, view))
                    waiters.add(new WeakReference<>(view));
                return false;
            }
            waiters = new ArrayList<>();
            if (view != null) waiters.add(new WeakReference<>(view));
            IN_FLIGHT.put(url, waiters);
            return true;
        }
    }

    private static boolean hasWaiter(
            List<WeakReference<ImageView>> waiters, ImageView view) {
        for (WeakReference<ImageView> r : waiters)
            if (r.get() == view) return true;
        return false;
    }
    private static boolean alreadyWaiting(String url, ImageView view) {
        synchronized (IN_FLIGHT) {
            List<WeakReference<ImageView>> w = IN_FLIGHT.get(url);
            if (w == null) w = PENDING.get(url);
            return w != null && hasWaiter(w, view);
        }
    }

    private static boolean failedRecently(String url) {
        synchronized (FAILED) {
            Long until = FAILED.get(url);
            if (until == null) return false;
            if (System.currentTimeMillis() >= until) {
                FAILED.remove(url);
                return false;
            }
            return true;
        }
    }

    private static void markFailed(String url, boolean gone) {
        synchronized (FAILED) {
            if (FAILED.size() > 1000) FAILED.clear();
            FAILED.put(url, System.currentTimeMillis()
                    + (gone ? FAIL_RETRY_404_MS : FAIL_RETRY_MS));
        }
    }

    /**
     * Background resolve: disk first (always allowed), then network
     * if the mode permits at execution time. Prefetch claims have no
     * waiting views; they only warm the caches. A bind resolve that
     * finds the loader scroll-paused is parked (PENDING) and retried
     * on resume — it must not silently vanish.
     */
    private static void resolve(String url, boolean prefetch) {
        Bitmap bmp = null;
        boolean parkCandidate = false;
        boolean fetched = false; // network/data bitmap: persist it
        try {
            // Park BEFORE disk read when yielding: disk
            // decode is CPU/IO beside stream prepare.
            // Memory hits never reach here (load() serves
            // them first, unaffected). Off mode keeps its
            // disk hits: no network to yield, and parked
            // work is dropped in Off.
            if (yieldToPlayback() && !"Off".equals(mode())) {
                parkCandidate = true;
            } else bmp = readDisk(url);
            if (!parkCandidate && bmp == null
                    && !failedRecently(url)) {
                if (fetchAllowed()) {
                    Fetch f = fetch(url);
                    bmp = f.bmp;
                    fetched = bmp != null;
                    if (f.deferred) {
                        // Playback started mid-fetch: yield to
                        // the stream, park (never markFailed),
                        // wake on setPlaybackPaused(false) /
                        // the pending recheck.
                        parkCandidate = !"Off".equals(mode());
                    } else if (bmp == null) {
                        markFailed(url, f.gone);
                    }
                } else if (!"Off".equals(mode())) {
                    // Idle + scrolling/playback: retry on wake.
                    parkCandidate = true;
                }
            }
        } catch (Throwable t) { // decode OOM etc: never poison IN_FLIGHT
            bmp = null;
            fetched = false;
            markFailed(url, false);
        }
        List<WeakReference<ImageView>> waiters;
        boolean park;
        synchronized (IN_FLIGHT) {
            waiters = IN_FLIGHT.remove(url);
            // Park only with someone waiting: a pure prefetch
            // drops its claim (later bind/prefetch re-queues),
            // but a load() that joined a prefetch claim must
            // not lose its waiter and blank until rebind.
            park = parkCandidate && waiters != null
                    && !waiters.isEmpty();
            // Cap parked work: fast scroll parked every logo
            // passed, wake then churned the UI thread with
            // hundreds of stale resolves. Latest 64 only.
            if (park && PENDING.size() >= 64
                    && !PENDING.containsKey(url))
                park = false;
            if (park) PENDING.put(url, waiters);
        }
        if (park) { schedulePendingCheck(700); return; }
        if (bmp == null) return;
        // Deliver BEFORE the disk compress+write: memory cache
        // and the waiting views first, persistence after, on
        // this same pool thread. Compressing first delayed
        // every poster by a JPEG/WEBP encode + file write.
        CACHE.put(url, bmp);
        if (waiters != null && !waiters.isEmpty()) {
            final Bitmap result = bmp;
            UI.post(() -> {
                for (WeakReference<ImageView> ref : waiters) {
                    ImageView v = ref.get();
                    if (v != null && url.equals(v.getTag()))
                        show(v, result);
                }
            });
        }
        // Persist last, and not while a stream is starting:
        // the poster is already in memory/UI, so skipping the
        // disk copy under playback loses nothing visible (a
        // later eviction simply refetches). No claim is held
        // here, so this cannot block or duplicate a fetch.
        if (fetched && !yieldToPlayback()) writeDisk(url, bmp);
    }

    /** Wake parked resolves once fetching is allowed again. */
    private static void schedulePendingCheck(long delayMs) {
        synchronized (IN_FLIGHT) {
            if (PENDING.isEmpty() || pendingCheckScheduled) return;
            pendingCheckScheduled = true;
        }
        UI.postDelayed(() -> {
            List<String> wake = new ArrayList<>();
            synchronized (IN_FLIGHT) {
                pendingCheckScheduled = false;
                if ((fetchAllowed() && !yieldToPlayback())
                        || "Off".equals(mode())) {
                    // Off: drop parked work (rebind re-queues if the
                    // user turns posters back on). Allowed: run it.
                    for (Map.Entry<String, List<WeakReference<ImageView>>> e
                            : PENDING.entrySet()) {
                        if (!"Off".equals(mode())) {
                            IN_FLIGHT.put(e.getKey(), e.getValue());
                            wake.add(e.getKey());
                        }
                    }
                    PENDING.clear();
                }
            }
            for (String url : wake) POOL.execute(new ResolveTask(url, false));
            synchronized (IN_FLIGHT) {
                if (!PENDING.isEmpty()) schedulePendingCheck(700);
            }
        }, delayMs);
    }

    // ---- URL handling ----

    /**
     * Make a panel/playlist image URL fetchable, or null if there is
     * nothing usable: trim, protocol-relative/scheme-less values get
     * http://, and spaces/unicode/control characters are
     * percent-encoded (existing %XX escapes are preserved). data:
     * URIs pass through untouched. Also the cache key, so the same
     * poster always maps to one entry however it was spelled.
     */
    static String normalizeUrl(String raw) {
        if (raw == null) return null;
        // Hot path (every row bind): most panel URLs are already
        // final; return as-is instead of rebuilding the string.
        if (CacheLogic.cleanPosterUrl(raw)) return raw;
        String s = raw.trim().replace("\\/", "/");
        if (s.length() == 0 || s.equalsIgnoreCase("null")
                || s.equals("0") || s.equalsIgnoreCase("n/a"))
            return null;
        // Scheme is case-insensitive (HTTP://, Https://, DATA:)
        // but was matched lower-case only: an upper-case scheme
        // got a second "http://" prepended and never fetched.
        // Canonicalise the scheme to lower case (payload/path
        // case untouched: base64 and paths are case-sensitive),
        // which also keeps one cache key per poster and keeps
        // the fetch path's data:/http:// checks true.
        if (s.regionMatches(true, 0, "data:", 0, 5))
            return "data:" + s.substring(5);
        if (s.startsWith("//")) s = "http:" + s;
        else if (s.regionMatches(true, 0, "http://", 0, 7))
            s = "http://" + s.substring(7);
        else if (s.regionMatches(true, 0, "https://", 0, 8))
            s = "https://" + s.substring(8);
        else {
            // A foreign scheme (ftp://, rtsp://...) is not a
            // fetchable poster; prepending http:// only made
            // a broken URL that retried forever.
            if (hasScheme(s)) return null;
            // Server-relative values should already have been made
            // absolute by Api (it knows the account); a bare path
            // here has no host to fetch from.
            if (s.startsWith("/")) return null;
            s = "http://" + s;
        }
        // TMDB "original" backdrops/posters are multi-MB; w500 is
        // plenty for a grid cell and far likelier to arrive intact.
        // Host case varies too (IMAGE.TMDB.ORG): match loosely.
        int tmdb = indexOfIgnoreCase(s,
                "image.tmdb.org/t/p/original/");
        if (tmdb >= 0)
            s = s.substring(0, tmdb)
                    + "image.tmdb.org/t/p/w500/"
                    + s.substring(tmdb
                            + "image.tmdb.org/t/p/original/"
                                    .length());
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()
                    && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2))) {
                sb.append(s, i, i + 3);
                i += 2;
            } else if (c > 0x20 && c < 0x7F && "\"<>\\^`{|}".indexOf(c) < 0) {
                sb.append(c);
            } else {
                for (byte b : String.valueOf(c)
                        .getBytes(StandardCharsets.UTF_8))
                    sb.append('%').append(HEX_UP[(b >> 4) & 0xF])
                            .append(HEX_UP[b & 0xF]);
            }
        }
        return sb.toString();
    }

    /** True for "scheme://" with any scheme (host:port has no
     *  "//" after its colon, so it is not a scheme). */
    private static boolean hasScheme(String s) {
        if (s.isEmpty() || !Character.isLetter(s.charAt(0)))
            return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ':')
                return i + 2 < s.length()
                        && s.charAt(i + 1) == '/'
                        && s.charAt(i + 2) == '/';
            if (!Character.isLetterOrDigit(c)
                    && c != '+' && c != '-' && c != '.')
                return false;
        }
        return false;
    }

    private static int indexOfIgnoreCase(String s, String needle) {
        int last = s.length() - needle.length();
        for (int i = 0; i <= last; i++)
            if (s.regionMatches(true, i, needle, 0,
                    needle.length()))
                return i;
        return -1;
    }

    private static final char[] HEX_UP =
            "0123456789ABCDEF".toCharArray();
    private static final char[] HEX_LO =
            "0123456789abcdef".toCharArray();

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
    }

    // ---- Disk cache ----

    private static File diskFile(String url) {
        File dir = diskDir;
        if (dir == null) return null;
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(68);
            for (byte b : d) sb.append(HEX_LO[(b >> 4) & 0xF])
                    .append(HEX_LO[b & 0xF]);
            return new File(dir, sb.append(".jpg").toString());
        } catch (Exception e) { return null; }
    }

    private static Bitmap readDisk(String url) {
        File f = diskFile(url);
        if (f == null || !f.isFile()) return null;
        if (f.length() == 0) { // zero-byte entry: drop, refetch
            if (f.delete()) addDiskBytes(0);
            return null;
        }
        try {
            // Bounds first, then the same downsample as network
            // decode: cache files written by older builds at
            // the old 512 cap still decode fine (same file
            // name/key, content sniffed), just right-sized in
            // memory now instead of full-size ARGB. JPEG disk
            // posters also get RGB_565 like network ones.
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            Bitmap bmp = null;
            if (o.outWidth > 0 && o.outHeight > 0) {
                o.inJustDecodeBounds = false;
                o.inSampleSize = sampleSize(o.outWidth, o.outHeight);
                if ("image/jpeg".equals(o.outMimeType))
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                bmp = capBitmap(BitmapFactory.decodeFile(
                        f.getAbsolutePath(), o));
            }
            if (bmp == null) { // corrupt entry: drop it, refetch next time
                long len = f.length();
                if (f.delete()) addDiskBytes(-len);
                return null;
            }
            // LRU touch, throttled: at most one mtime write per file per day.
            long now = System.currentTimeMillis();
            if (now - f.lastModified() > 24L * 60 * 60 * 1000)
                f.setLastModified(now);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeDisk(String url, Bitmap bmp) {
        // Recheck at compress/write time, not only at the
        // resolve call site: a channel may have started
        // while this poster was being delivered.
        if (yieldToPlayback()) return;
        File f = diskFile(url);
        if (f == null) return;
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(32 * 1024);
            // Alpha (channel logos) must survive the disk round-trip:
            // JPEG would composite transparency onto black.
            // WEBP keeps alpha at a fraction of PNG size (logos);
            // JPEG 72 is indistinguishable at grid-cell size.
            boolean ok = bmp.hasAlpha()
                    ? bmp.compress(Bitmap.CompressFormat.WEBP, 80, bos)
                    : bmp.compress(Bitmap.CompressFormat.JPEG, 72, bos);
            if (!ok || bos.size() == 0) return;
            if (yieldToPlayback()) return; // started mid-encode
            byte[] data = bos.toByteArray();
            long old = f.isFile() ? f.length() : 0;
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(f)) { tmp.delete(); return; }
            addDiskBytes(data.length - old);
            if (diskBytes.get() > diskCapBytes())
                PREFETCH.submit(Posters::measureAndTrim);
        } catch (Throwable t) {
            tmp.delete();
        }
    }

    private static void addDiskBytes(long delta) {
        if (diskBytes.get() >= 0) diskBytes.addAndGet(delta);
    }

    /** Approx disk cache size in bytes, or -1 if not initialised/measured. */
    static long diskCacheBytes() { return diskBytes.get(); }

    /** Delete every cached poster file (Settings "clear cache"). */

    /** Measure the cache and delete oldest files until under the cap. */
    private static void measureAndTrim() {
        File dir = diskDir;
        if (dir == null || !trimming.compareAndSet(false, true)) return;
        try {
            File[] files = dir.listFiles();
            if (files == null) { diskBytes.set(0); return; }
            long total = 0;
            for (File f : files) if (f.isFile()) total += f.length();
            diskBytes.set(total);
            long cap = diskCapBytes();
            if (total <= cap) return;
            Arrays.sort(files, (a, b) ->
                    Long.compare(a.lastModified(), b.lastModified()));
            for (File f : files) {
                if (total <= CacheLogic.posterDiskTrimTo(cap)) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
            diskBytes.set(total);
        } catch (Exception ignored) {
        } finally {
            trimming.set(false);
        }
    }

    // ---- Network ----

    private static final class Fetch {
        Bitmap bmp;
        boolean gone; // 404/410: retry much later than a timeout
        /** Playback started mid-fetch: not a failure, park and
         *  retry when the stream no longer needs the CPU. */
        boolean deferred;
    }

    private static Fetch fetch(String url) {
        Fetch out = new Fetch();
        if (url.startsWith("data:")) {
            if (yieldToPlayback()) { out.deferred = true; return out; }
            out.bmp = decodeDataUri(url);
            out.gone = out.bmp == null;
            return out;
        }
        String current = url;
        for (int hop = 0; hop <= 5; hop++) {
            // Between redirect hops: don't start another
            // download round-trip against a starting stream.
            if (hop > 0 && yieldToPlayback()) {
                out.deferred = true;
                return out;
            }
            HttpURLConnection c = null;
            boolean keepAlive = false;
            try {
                URL u = new URL(current);
                c = (HttpURLConnection) u.openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                c.setInstanceFollowRedirects(false); // manual: see class doc
                // Browser-ish UA + image Accept: several poster CDNs
                // 403 unknown agents or HTML-only Accept headers.
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 11; TV) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0 Safari/537.36 EgyMayorStreamMuse");
                c.setRequestProperty("Accept",
                        "image/webp,image/png,image/jpeg,image/*;q=0.8");
                c.setRequestProperty("Accept-Encoding", "gzip");
                // Same-origin referer satisfies hotlink checks that
                // reject an empty Referer.
                c.setRequestProperty("Referer",
                        u.getProtocol() + "://" + u.getHost() + "/");
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303
                        || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.trim().length() == 0) return out;
                    // Relative or cross-protocol (http->https) alike.
                    current = normalizeUrl(
                            new URL(u, loc.trim()).toString());
                    if (current == null) return out;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    out.gone = code == 404 || code == 410;
                    // Plain-http URL on a default port that refuses:
                    // one https retry (CDNs that dropped http).
                    if (hop == 0 && current.startsWith("http://")
                            && u.getPort() < 0 && code >= 400) {
                        current = "https://" + current.substring(7);
                        continue;
                    }
                    return out;
                }
                InputStream in = c.getInputStream();
                if ("gzip".equalsIgnoreCase(c.getContentEncoding()))
                    in = new GZIPInputStream(in);
                try (InputStream body = in) {
                    byte[] data = readCapped(body, MAX_DOWNLOAD_BYTES);
                    // Body read to EOF: closing the stream returns
                    // the socket to the keep-alive pool, so the
                    // next poster from this host skips TCP+TLS.
                    // disconnect() here defeated pooling entirely.
                    // Cap-exceeded (data == null) is not EOF.
                    keepAlive = data != null && data.length > 0;
                    if (data != null && data.length == 0
                            && yieldToPlayback()) {
                        out.deferred = true;
                        return out;
                    }
                    if (data == null || data.length == 0) return out;
                    // Between download and decode: decoding now
                    // would compete with stream start for CPU.
                    // Park instead (bytes dropped, refetched on
                    // wake; the poster is not lost or failed).
                    if (yieldToPlayback()) {
                        out.deferred = true;
                        return out;
                    }
                    out.bmp = decode(data);
                    return out;
                }
            } catch (Throwable t) {
                // One https retry for a dead plain-http endpoint.
                if (hop == 0 && current.startsWith("http://")) {
                    try {
                        if (new URL(current).getPort() < 0) {
                            current = "https://" + current.substring(7);
                            continue;
                        }
                    } catch (Exception ignored) { }
                }
                return out;
            } finally {
                if (c != null && !keepAlive) c.disconnect();
            }
        }
        return out;
    }

    private static Bitmap decodeDataUri(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) return null;
            String meta = url.substring(0, comma);
            String payload = url.substring(comma + 1);
            byte[] data = indexOfIgnoreCase(meta, "base64") >= 0
                    ? Base64.decode(payload, Base64.DEFAULT)
                    : java.net.URLDecoder.decode(payload, "UTF-8")
                            .getBytes(StandardCharsets.ISO_8859_1);
            if (data.length == 0 || data.length > MAX_DOWNLOAD_BYTES)
                return null;
            return decode(data);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Power-of-two sample for a grid cell (poster frame is
     * ~280x420px on a 1080p box at 4 columns, list thumb
     * 22dp): keep both axes >=200 so a standard 500x750
     * poster still decodes 250x375 and square art stays
     * sharp, but cap the long edge toward ~320 (was 512):
     * wide logos/backdrops no longer decode 2-4x cell size.
     * Power-of-two granularity means the final long edge
     * lands in [320,640) for very wide art; an exact 300px
     * cap would need a post-decode scale (extra allocation
     * + CPU per poster), not worth it.
     */
    private static int sampleSize(int w, int h) {
        int sample = 1;
        while ((w / (sample * 2) >= 200 && h / (sample * 2) >= 200)
                || Math.max(w, h) / (sample * 2) >= 320)
            sample *= 2;
        return sample;
    }

    /** Downsampled decode, aspect preserved. */
    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight);
        // Opaque posters (JPEG) in RGB_565: half the memory,
        // effectively doubles the cache. Alpha logos stay ARGB.
        if ("image/jpeg".equals(o.outMimeType))
            o.inPreferredConfig = Bitmap.Config.RGB_565;
        return capBitmap(BitmapFactory.decodeByteArray(
                data, 0, data.length, o));
    }

    /** Exact long-edge cap on the pool thread: power-of-two
     *  sampling left wide logos at 600px for an 18dp thumb;
     *  first catalogue draw uploaded/downscaled them all in
     *  HWUI (nSyncAndDrawFrame hang). 384px covers grid
     *  cells; texture + cache cost roughly halved. */
    private static Bitmap capBitmap(Bitmap bmp) {
        if (bmp == null) return null;
        int w = bmp.getWidth(), h = bmp.getHeight();
        int longest = Math.max(w, h);
        if (longest <= 384) return bmp;
        try {
            float s = 384f / longest;
            Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, Math.round(w * s)),
                    Math.max(1, Math.round(h * s)), true);
            if (scaled != bmp) bmp.recycle();
            return scaled;
        } catch (Throwable t) {
            return bmp;
        }
    }

    /** Read fully but bail out (null) past cap: a poster is not a movie. */
    private static byte[] readCapped(InputStream in, int cap) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(32 * 1024);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > cap) return null;
            bos.write(buf, 0, n);
            // In-flight yield: a poster already downloading
            // when a channel starts must not read to EOF
            // (up to 8MB x 4 threads) beside prepare.
            // Park like the pre-decode yield: bytes dropped,
            // refetched on wake, never failed. Sentinel:
            // empty array (real empty body handled same).
            if (yieldToPlayback()) return new byte[0];
        }
        return bos.toByteArray();
    }
}
