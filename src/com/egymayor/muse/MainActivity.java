package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.List;

/**
 * EgyMayorStreamMuse — clean-room IPTV player built from the lessons of
 * EgyMayor Stream + Shamel analysis: performance first,
 * Arabic-aware search, encrypted credentials, red brand accent.
 */
public class MainActivity extends Activity {
    private Store store;
    private Account acct;
    private boolean allMode;
    private Button acctBtn;
    private final List<Button> tabBtns = new ArrayList<>();
    private final java.util.List<LinearLayout> headerBars =
            new java.util.ArrayList<>();
    private long catTotal;
    private Db db;
    // Server-reported output formats per account (Xtream
    // allowed_output_formats, cached in Db meta at auth).
    // Both players + preview filter invented list-type
    // forms by this; "" = server said nothing, old order.
    private final java.util.Map<String, String> serverFormats =
            new java.util.concurrent.ConcurrentHashMap<>();
    private Db.Query query;
    private long totalShown;
    private int totalShownTab = -1;
    private boolean totalShownExact; // provisional page total never displays
    private boolean loadingPage;
    private int baseOffset; // shown[] is a sliding window of <=600 rows
    private String expiry = "", connections = "", acctStatus = "";
    private final java.util.Map<String, String> acctLabels =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView status;
    private TextView countLabel; // section count, inside search field
    private android.widget.ProgressBar loadingLine;
    private android.widget.ProgressBar quranLoadingLine;
    private TextView previewChip;
    private LinearLayout itemsLoading; // badge over the items area
    private TextView itemsLoadingText;
    // Latest-wins token for every items query (category / search /
    // favourites / continue / background publish). A query result is
    // applied only while its token is still the newest; starting a
    // newer query never cancels the state change that asked for it.
    private volatile long itemsToken;
    // Cancels the superseded items scan in SQLite itself: a stale
    // search over 237k rows used to run to completion (plus its
    // COUNT rescan) while the newest keystroke waited behind it.
    private volatile android.os.CancellationSignal itemsSignal;
    private long nextItemsToken() {
        long t = ++itemsToken;
        android.os.CancellationSignal old = itemsSignal;
        itemsSignal = new android.os.CancellationSignal();
        if (old != null) old.cancel();
        return t;
    }
    // Complete (< one page) search result set for instant
    // refine-while-typing; signature pins tab/scope/sort/hidden.
    private String searchCacheSig;
    private List<String> searchCacheTokens;
    private List<Item> searchCacheItems;
    private String pendingSearchSig;
    private List<String> pendingSearchTokens;
    private volatile long catsToken;
    private long loadingPageToken = -1;
    private String pendingBindStatus; // e.g. "%d result(s) for ..." after bind
    private ListView catList, itemList;
    private android.widget.GridView itemGrid;
    private Button sortBtn, viewBtn, gridBtn; // gridBtn = merged Size+Columns
    private EditText search;
    private int tab; // 0 live 1 movies 2 series 3 favourites
    // Stable identity: adapters bind to this list once and are only
    // notified afterwards (setAdapter per publish caused flicker,
    // scroll resets and focus jumps).
    private final List<Item> shown = new ArrayList<>();
    private ArrayAdapter<Item> itemAdapterInst, gridAdapterInst;
    private ArrayAdapter<Cat> catAdapterInst;
    private final List<Cat> catRows = new ArrayList<>();
    private boolean itemFlinging;
    // Scroll state for publish/notify deferral: background updates
    // must never rebind rows mid-scroll (that is the flicker).
    private int itemScrollState, catScrollState;
    private boolean itemTouchDown, catTouchDown, pendingNotify, publishDeferred;
    private long itemTouchDownAt, catTouchDownAt;
    private long deferredPublishT0; private String deferredPublishNote;
    private int deferredPublishKind = -1;
    private boolean searchActive;
    // Last known counts for the status row (updated off-thread in
    // publish; bind/tab/category changes just re-format from these).
    private long[] lastTotals = new long[3];
    private java.util.Map<String, Long> lastPerServer =
            new java.util.HashMap<>();
    private int lastPerServerTab = -1;
    private long lastUpdatedAt;
    private String cachedUiSize;
    // Grid columns per tab + Quran, cached: gridCols() ran per
    // grid-cell bind (prefs read + parseInt + key concat) and
    // quranCols() 3x per Quran bind. Invalidated at every write
    // site (size/columns pickers, settings, backup import) and
    // on resume, so a stale column count can never stick.
    private final int[] cachedGridCols = {-1, -1, -1};
    private int cachedQuranCols = -1;
    private void invalidateColsCache() {
        cachedGridCols[0] = cachedGridCols[1] = cachedGridCols[2] = -1;
        cachedQuranCols = -1;
    }
    private int cachedFavCount, cachedContCount;
    private int lastFavVersion = -1; // player star sync
    // Categories cache per (accounts|tab|allMode): shown instantly on
    // tab/account switch, then refreshed in background.
    private final java.util.Map<String, List<Cat>> catsCache =
            new java.util.LinkedHashMap<String, List<Cat>>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, List<Cat>> e) {
                    return size() > CacheLogic.CATS_CACHE_MAX;
                }
            };
    private final java.util.Map<String, Long> catsTotalCache =
            new java.util.HashMap<>();
    // Press-path category labels, cached across presses (was:
    // rebuilt by walking every catsCache list on EVERY play
    // press). Invalidated at every catsCache write/clear/get
    // (get changes access-order, which decides which duplicate
    // id wins) and when the shown category rows change.
    private java.util.Map<String, String> catLabelCache;
    private void invalidateCatLabels() { catLabelCache = null; }
    // Which (ids|tab|allMode) allCats/catTotal currently hold:
    // proves a known total belongs to this tab/scope before
    // loadFirstPage trusts it instead of a COUNT scan.
    private String catsLoadedKey;
    private String catTotalKey; // same proof for catTotal alone
    // User queries (category/tab/search/sort clicks) must never queue
    // behind background-refresh work (v0.9.9 category/live-press fix):
    // items run on a priority pool (user=0 jumps background=1, stale
    // tokens skip DB work entirely), categories on their own thread so
    // a category refresh can never block a category click's items.
    private static final class PriorityTask implements Runnable,
            Comparable<PriorityTask> {
        final int prio; final long seq; final Runnable body;
        PriorityTask(int prio, long seq, Runnable body) {
            this.prio = prio; this.seq = seq; this.body = body;
        }
        @Override public void run() { body.run(); }
        @Override public int compareTo(PriorityTask o) {
            return prio != o.prio ? Integer.compare(prio, o.prio)
                    : Long.compare(seq, o.seq);
        }
    }
    private final java.util.concurrent.atomic.AtomicLong taskSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.ThreadPoolExecutor itemsQueries =
            new java.util.concurrent.ThreadPoolExecutor(2, 2, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.PriorityBlockingQueue<>());
    private final java.util.concurrent.ExecutorService catsQueries =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile long pendingUserItemsToken; // user query in flight
    private void submitItems(int prio, Runnable r) {
        itemsQueries.execute(new PriorityTask(prio,
                taskSeq.incrementAndGet(), r));
    }
    private List<Cat> shownCats = new ArrayList<>();
    private List<Cat> allCats = new ArrayList<>();
    private EditText catSearch;
    private String selCat = null;
    private int selSpecial; // 0 none, 1 favourites, 2 continue (per section)
    private long searchGen;
    // Enter in search = search every account until the query is cleared.
    private boolean searchAllAccounts;
    private String posterMode = "Idle";
    // Failure banner state (per-account, announced once per load).
    private LinearLayout bannerRow;
    private TextView bannerText;
    private final java.util.Map<String, String> failedAccts =
            new java.util.LinkedHashMap<>(); // acctId -> "name: error"
    private final java.util.Set<String> failureAnnounced =
            new java.util.HashSet<>();
    private int loadGen;
    // Continue rows: watched-at per key, filled by refreshKeyItems.
    private final java.util.Map<String, Long> histAtByKey =
            new java.util.HashMap<>();
    // Series episodes cached per series for the session.
    private final java.util.Map<String, List<Item>> episodeCache =
            new java.util.LinkedHashMap<String, List<Item>>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, List<Item>> e) {
                    return size() > CacheLogic.EPISODE_CACHE_MAX;
                }
            };
    private char[] pendingExportPass; // encrypted-export password, one use

    /** Episodes/progress cached for the session must not
     *  outlive the catalogue/account they came from:
     *  refresh, edit, remove and import all invalidate. */
    private void invalidateEpisodes() {
        episodeCache.clear();
        seriesProgressCache.clear();
    }

    // Screen tracking for proper Back navigation (content views are
    // swapped manually, so the framework back stack knows nothing).
    private static final int SCR_HOME = 0, SCR_DASH = 1,
            SCR_SETTINGS = 2, SCR_LOGIN = 3, SCR_QURAN = 4, SCR_BUG = 5;
    private int screen = SCR_HOME;
    // Back always to previous screen (Ahmed): history of
    // screen:tab visited, popped on Back.
    private final java.util.Deque<String> navStack =
            new java.util.ArrayDeque<>();
    private boolean navPopping;
    private void navPush() {
        if (navPopping) return;
        String cur = screen + ":" + tab;
        if (!cur.equals(navStack.peek())) navStack.push(cur);
        while (navStack.size() > 30) navStack.removeLast();
    }
    private int settingsReturn = SCR_HOME;
    private int settingsSel; // screen Settings was opened from
    // Merged-dialog row kept across toggle/reopen, so a
    // D-pad user is not thrown back to the top each tap.
    private int updatesSel, playersSel, playerTestSel,
            languagesSel, homeSel, advancedSel, dataSel,
            backgroundSel, gridColsSel;
    private String lastPtSig; // cfg seen by preview
    private int bugReturn = SCR_HOME;
    private boolean bugReportShowing;
    private int loginReturn = SCR_HOME;
    private boolean dashFromHome;          // dashboard opened via ⌂ from lists
    private long lastBackAt;               // double-press-to-exit window
    // Home state preserved across Settings/dashboard/login round-trips.
    private boolean restoreHomeState;
    private boolean focusTabOnEntry; // tab-focus auto-select entry
    // True while a screen builds / entry focus is placed: tab
    // focus gained then is programmatic and must not auto-select
    // (v0.9.27 Quran -> Live bounce). Cleared next frame.
    private boolean suppressTabFocusSelect;
    private String savedSearch = "", savedCatSearch = "";
    private int savedItemFirst, savedItemTop, savedCatFirst, savedCatTop;
    private int savedItemSel = -1, savedItemLast = -1, savedCatLast = -1;
    private int savedBaseOffset, homeFocus; // 1=categories 2=items
    private boolean restoreCatsPending, restoreItemsPending;
    private int restoreOffset;
    // Accounts with a refresh currently running (never refreshed twice
    // at once; a superseded loadCatalogue must not abort other servers).
    private static final java.util.Set<String> refreshing =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    // Forced refresh (manual Refresh / edit / import / retry)
    // for an account already refreshing used to be swallowed:
    // the running load kept the OLD credentials and nothing
    // re-ran after it. Queue it here; the finishing load drains
    // the queue. Bumping the account's generation makes the
    // running load drop its stale commit instead of writing
    // the old server's catalogue over the edit.
    private static final java.util.Map<String, Account>
            pendingForceRefresh =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>());
    private static final java.util.Map<String, Integer>
            refreshGenById =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static int refreshGenOf(String id) {
        Integer g = refreshGenById.get(id);
        return g == null ? 0 : g;
    }

    private static void bumpRefreshGen(String id) {
        refreshGenById.put(id, refreshGenOf(id) + 1);
    }

    /** Stale = superseded by a forced re-refresh, removed, or
     *  edited (server/user/pass/m3u changed) since this load
     *  claimed the account. Its commit must be dropped. */
    private boolean refreshStale(Account a, int gen) {
        if (refreshGenOf(a.id) != gen) return true;
        for (Account cur : store.accounts()) {
            if (!cur.id.equals(a.id)) continue;
            return !eq(cur.server, a.server) || !eq(cur.user, a.user)
                    || !eq(cur.pass, a.pass) || !eq(cur.m3u, a.m3u);
        }
        return true; // removed
    }

    private static boolean eq(String x, String y) {
        return x == null ? y == null : x.equals(y);
    }

    /** Run queued forced refreshes whose accounts are free. */
    private void drainPendingForceRefresh() {
        // loadCatalogue touches UI (status): always drain there.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(this::drainPendingForceRefresh);
            return;
        }
        java.util.List<Account> run = new ArrayList<>();
        synchronized (pendingForceRefresh) {
            java.util.Iterator<java.util.Map.Entry<String, Account>>
                    it = pendingForceRefresh.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<String, Account> e = it.next();
                if (!refreshing.contains(e.getKey())) {
                    // Fresh snapshot: queued copy may predate
                    // a later edit of the same account.
                    for (Account cur : store.accounts())
                        if (cur.id.equals(e.getKey())) run.add(cur);
                    it.remove();
                }
            }
        }
        if (!run.isEmpty()) loadCatalogue(false, run);
    }
    // Per-server refresh progress for the status line.
    private final java.util.Map<String, String> serverProgress =
            new java.util.LinkedHashMap<>();

    private boolean cleanExitNoted;

    /** First successful render = this start was not a failed start. */
    private void noteCleanExitOnce() {
        if (cleanExitNoted) return;
        cleanExitNoted = true;
        ui.post(() -> Crash.noteCleanExit(this));
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) Ui.immersive(getWindow());
    }

    /** Top bar covers the full screen width (Ahmed); in portrait
     *  it stays wide enough for full labels and scrolls sideways
     *  instead of squeezing to dots. */
    private int headerBarWidth() {
        int w = getResources().getDisplayMetrics().widthPixels;
        boolean portrait = getResources().getConfiguration()
                .orientation
                == android.content.res.Configuration
                        .ORIENTATION_PORTRAIT;
        return portrait ? Math.max(w, Ui.dp(this, 900)) : w - Ui.dp(this, 48);
    }

    @Override public void onConfigurationChanged(
            android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        // configChanges keeps the activity alive on rotation, so
        // the fixed-width top bar must follow the new width.
        int w = headerBarWidth();
        for (LinearLayout bar : headerBars) {
            ViewGroup.LayoutParams lp = bar.getLayoutParams();
            if (lp != null && lp.width != w) {
                lp.width = w;
                bar.setLayoutParams(lp);
            }
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.immersive(getWindow());
        Crash.install(this);
        BugReport.install(this); // hang watchdog + breadcrumbs
        Crash.noteStart(this);
        boolean recover = Crash.shouldRecover(this);
        store = new Store(this);
        previewMuted = store.settingBool(
                "preview_muted", false);
        lastFavVersion = store.favVersion();
        Ui.applyTheme(store.setting("theme_colour", "Red"));
        db = new Db(this);
        Posters.init(this);
        posterMode = store.setting("poster_mode", "Idle");
        acct = store.account();
        allMode = "all".equals(store.activeId()) && store.accounts().size() > 1;
        // No IPTV account is never a gate (Ahmed): the app opens
        // straight into MP3Quran, fully usable; Live/Movies/Series
        // show a friendly "Add account" empty state.
        // Back from player must return to the exact previous state
        // (Ahmed: it went to Live/All). If this activity was
        // recreated under the player (low-memory TV box), restore
        // the persisted UI state instead of defaulting to Live.
        boolean restoredQuran = restoreUiState();
        if (acct == null) showQuran();
        else if (restoredQuran) showQuran();
        else if (store.settingBool("dashboard", false)
                && !uiStateRestored) showDashboard(false);
        else showHome(true);
        if (recover) showRecoveryDialog();
        // Hang/crash last session: show the report automatically
        // (photo-readable code + QR, Share/Copy), once.
        else if (BugReport.hasUnseenHang(this)
                || BugReport.hasUnseenCrash(this))
            ui.postDelayed(() -> {
                // Once per incident/process only: claim
                // before showing, repeats stay quiet.
                if (!isFinishing() && screen != SCR_BUG
                        && BugReport.claimAutoShow(this))
                    showBugReport();
            }, 700);
        // Re-arm the daily alarm (lost on app update / OEM cleanup).
        if (store.settingBool("daily_update", false))
            Receivers.schedule(this, true);
        new Updater(this).autoCheck(); // forced update check every launch
    }

    /**
     * Two failed starts in a row: offer the safe recovery subset —
     * clear the catalogue cache and/or dead marks. Accounts,
     * favourites, history and settings are never touched.
     */
    /** Every app start: scan all URLs in background.
     *  Parallel across servers, serial URLs per server. */
    private void scanAllUrls() {
        java.util.List<Account> list = store.accounts();
        if (list.isEmpty()) return;
        new Thread(() -> {
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.max(1, Math.min(8, list.size())));
            for (Account a : list) {
                if (a.isM3u()) continue;
                pool.submit(() -> {
                    Servers.Group g = Servers.groupFor(this, a);
                    java.util.List<String> urls = g != null
                            ? g.urls
                            : java.util.Collections
                                    .singletonList(a.server);
                    String best = null; long bestMs = Long.MAX_VALUE;
                    Servers.Probe bestPr = null, statusPr = null;
                    for (String u : urls) {
                        Servers.Probe pr = Servers.probeInfo(
                                u, a.user, a.pass);
                        if (!pr.status.isEmpty()) statusPr = pr;
                        long ms = pr.ms;
                        if (ms >= 0) {
                            store.setSetting("urlspeed_"
                                    + Integer.toHexString(
                                            u.hashCode()),
                                    String.valueOf(ms));
                            if (ms < bestMs) {
                                bestMs = ms; best = u; bestPr = pr;
                            }
                        }
                    }
                    // One truth: fastest success, else the
                    // status-bearing failure (Expired).
                    noteProbe(a, bestPr != null ? bestPr : statusPr);
                    if (best != null) {
                        store.setSetting("resp_" + a.id,
                                String.valueOf(bestMs));
                        if (!best.equals(a.server)) {
                            a.server = best;
                            store.updateAccount(a);
                        }
                    }
                });
            }
            pool.shutdown();
        }, "scan-urls").start();
    }

    private void showRecoveryDialog() {
        Ui.dialog(this)
                .setTitle("The app didn't start cleanly last time")
                .setMessage("Clearing the saved lists usually fixes a "
                        + "crash loop. Your accounts, favourites and "
                        + "history are kept; lists download again.")
                .setItems(new String[]{
                        "Clear saved lists + reset dead channels",
                        "Reset dead channels only",
                        "Keep everything"},
                        (d, w) -> {
                            if (w == 2) return;
                            Learn.resetDead(store);
                            if (w == 0) {
                                episodeCache.clear();
                                seriesProgressCache.clear();
                                new Thread(() -> {
                                    for (Account a : store.accounts())
                                        db.deleteAccount(a.id);
                                    ui.post(() -> {
                                        Toast.makeText(this,
                                                "Saved lists cleared — "
                                                        + "downloading again",
                                                Toast.LENGTH_LONG).show();
                                        if (screen == SCR_HOME)
                                            loadCatalogue(true);
                                    });
                                }, "recover").start();
                            } else {
                                Toast.makeText(this,
                                        "Dead channel marks cleared",
                                        Toast.LENGTH_SHORT).show();
                            }
                        })
                .setNegativeButton("Later", null).show();
    }

    @Override protected void onDestroy() {
        stopPreview(true);
        Learn.releaseCarry(); // held player must not leak
        Updater.onDestroy(this);
        super.onDestroy();
    }

    /** Memory pressure (competitors ignore this; LMK kills on
     *  1-2GB boxes when switching apps): shed caches before the
     *  system kills us. Selection/scroll state is never touched. */
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        int action = CacheLogic.trimAction(level);
        if (action == CacheLogic.TRIM_NONE) return;
        Posters.trimMemory(action == CacheLogic.TRIM_ALL);
        if (action == CacheLogic.TRIM_ALL) {
            episodeCache.clear();
            seriesProgressCache.clear();
            catsCache.clear(); catsTotalCache.clear();
            invalidateCatLabels();
            stopPreview(true); // memory pressure: free decoder too
        }
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        Posters.trimMemory(true);
        episodeCache.clear();
        seriesProgressCache.clear();
        catsCache.clear(); catsTotalCache.clear();
        invalidateCatLabels();
    }

    // ---------- Back navigation ----------
    private void saveHomeState() {
        if (search != null) savedSearch = search.getText().toString();
        if (catSearch != null) savedCatSearch = catSearch.getText().toString();
        if (catList != null) {
            savedCatFirst = catList.getFirstVisiblePosition();
            savedCatLast = catList.getLastVisiblePosition();
            View cv = catList.getChildAt(0);
            savedCatTop = cv == null ? 0 : cv.getTop() - catList.getPaddingTop();
            if (catList.hasFocus()) homeFocus = 1;
            else if (homeFocus == 1) homeFocus = 0;
        }
        android.widget.AbsListView active =
                itemList == null ? null : activeList();
        if (active != null) {
            savedItemFirst = active.getFirstVisiblePosition();
            savedItemLast = active.getLastVisiblePosition();
            savedItemSel = active.getSelectedItemPosition();
            View iv = active.getChildAt(0);
            savedItemTop = iv == null ? 0 : iv.getTop() - active.getPaddingTop();
            savedBaseOffset = baseOffset;
            if (active.hasFocus()) homeFocus = 2;
            else if (homeFocus == 2) homeFocus = 0;
        }
    }

    private void clearSavedHomeState() {
        savedSearch = ""; savedCatSearch = "";
        savedItemFirst = savedItemTop = savedCatFirst = savedCatTop = 0;
        savedItemSel = savedItemLast = savedCatLast = -1;
        savedBaseOffset = 0; homeFocus = 0;
    }

    private void leaveSettings() {
        if (settingsReturn == SCR_QURAN) {
            showQuran();
        } else if (settingsReturn == SCR_DASH
                && store.settingBool("dashboard", false)) {
            showDashboard(dashFromHome);
        } else {
            restoreHomeState = true;
            showHome(false);
            // Settings stopped the preview; restart it so the
            // changed engine/list type/UA/decoder/speed/aspect
            // is what actually previews now (schedulePreview
            // guards screen/tab/enabled/locked).
            if (previewItem != null) schedulePreview(previewItem);
        }
    }

    private void exitDoublePress() {
        long now = System.currentTimeMillis();
        if (now - lastBackAt < 2000) { finish(); return; }
        lastBackAt = now;
        Toast.makeText(this, "Press Back again to exit",
                Toast.LENGTH_SHORT).show();
    }

    @Override public void onBackPressed() { handleBack(); }

    private long lastWheelAt; // mouse-wheel scroll stamp
    private long userInputAt; // genuine key/touch/wheel stamp
    private String returnedPreviewKey = "";
    private long returnedPreviewAt;

    /** Mouse back button (generic motion) acts as Back everywhere. */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_BUTTON_PRESS
                && (e.getButtonState() & MotionEvent.BUTTON_BACK) != 0) {
            handleBack();
            return true;
        }
        // Wheel scroll must not select/preview (see scroll-idle
        // handlers): stamp it here, before the list consumes it.
        if (e.getAction() == MotionEvent.ACTION_SCROLL
                && e.getAxisValue(MotionEvent.AXIS_VSCROLL) != 0) {
            lastWheelAt = System.currentTimeMillis();
            userInputAt = lastWheelAt;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /** True while a wheel scroll is settling: its scroll-idle
     *  must not sync selection to the first visible row nor
     *  start a preview (wheel = look, never select/play). */
    private boolean wheelSettling() {
        return System.currentTimeMillis() - lastWheelAt < 900;
    }

    private long lastOkKeyAt;
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
            userInputAt = System.currentTimeMillis();
        return super.dispatchTouchEvent(e);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN)
            userInputAt = System.currentTimeMillis();
        if (e.getKeyCode() == KeyEvent.KEYCODE_ESCAPE
                && e.getAction() == KeyEvent.ACTION_DOWN) {
            // Held Escape auto-repeats DOWN: one press = one
            // Back, never Back-Back-exit from a single hold.
            if (e.getRepeatCount() == 0) handleBack();
            return true;
        }
        // Stamp on BOTH down and up: ListView click fires on key-UP,
        // so a held OK (>400 ms) used to miss the old down-only
        // 400 ms window and the press only started a preview.
        if ((e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                || e.getKeyCode() == KeyEvent.KEYCODE_ENTER
                || e.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER)
                && (e.getAction() == KeyEvent.ACTION_DOWN
                        || e.getAction() == KeyEvent.ACTION_UP)) {
            lastOkKeyAt = System.currentTimeMillis();
            // Stale-row guard for remote OK: remember the list
            // generation at DOWN; the click fires on UP by
            // position, which is a different row if tab/account/
            // category/search changed in between.
            if (e.getAction() == KeyEvent.ACTION_DOWN
                    && e.getRepeatCount() == 0) {
                okDownGen = pressGen;
                okDownAt = lastOkKeyAt;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private void goPreviousScreen() {
        String prev = navStack.poll();
        if (prev == null) { exitDoublePress(); return; }
        String[] p = prev.split(":");
        int ps = Integer.parseInt(p[0]);
        int pt = Integer.parseInt(p[1]);
        navPopping = true;
        try {
            if (ps == SCR_QURAN) showQuran();
            else if (ps == SCR_DASH) showDashboard(false);
            else {
                restoreHomeState = true;
                showHome(false);
                if (pt != tab && pt >= 0 && pt <= 2) {
                    tab = pt; selCat = null; selSpecial = 0;
                    pressGen++;
                    paintTabs(); focusSelectedTabIfTabFocused();
                    updateSearchHints();
                    refreshCats(); refreshItems();
                }
            }
        } finally { navPopping = false; }
    }

    private void handleBack() {
        // Blocking update dialog is non-cancelable and sits above this:
        // Back never reaches here while it is showing.
        switch (screen) {
            case SCR_BUG:
                lastBackAt = 0;
                leaveBugReport();
                return;
            case SCR_SETTINGS:
                lastBackAt = 0;
                leaveSettings();
                return;
            case SCR_DASH:
                if (dashFromHome) {
                    lastBackAt = 0;
                    restoreHomeState = true;
                    showHome(false);
                } else exitDoublePress();
                return;
            case SCR_QURAN:
                handleQuranBack();
                return;
            case SCR_LOGIN:
                lastBackAt = 0;
                if (loginReturn == SCR_QURAN) showQuran();
                else if (loginReturn == SCR_DASH
                        && store.settingBool("dashboard", false)
                        && !store.accounts().isEmpty())
                    showDashboard(dashFromHome);
                else if (!store.accounts().isEmpty()) {
                    restoreHomeState = true; showHome(false);
                } else showQuran();
                return;
            default: // lists
                if (search != null && search.getText().length() > 0) {
                    lastBackAt = 0;
                    search.setText("");
                    search.requestFocus();
                    return;
                }
                if (catSearch != null && catSearch.getText().length() > 0) {
                    lastBackAt = 0;
                    catSearch.setText("");
                    catSearch.requestFocus();
                    return;
                }
                if (selCat != null || selSpecial != 0) {
                    lastBackAt = 0;
                    selectCategory(2, false);
                    if (catList != null) catList.requestFocus();
                    return;
                }
                if (tab != 0) {
                    // Back to parent: Live is parent of
                    // Movies/Series.
                    lastBackAt = 0;
                    tab = 0; selCat = null; selSpecial = 0;
                    pressGen++;
                    paintTabs(); focusSelectedTabIfTabFocused();
                    updateSearchHints();
                    refreshCats(); refreshItems();
                    return;
                }
                exitDoublePress();
        }
    }

    // ---------- Category selection ----------
    // Programmatic setSelection() (applyCategory / applyCatFilter)
    // fires onItemSelected asynchronously. Suppress only that exact
    // echo: same position, shortly after, and with no intervening
    // user D-pad/touch input on the category list. A genuine user
    // move to the same row afterwards is never suppressed.
    private int suppressCatPos = -1;
    private long suppressCatAt;
    private long catUserInputAt;
    private long catFocusGainAt;
    private int catFocusGainPos = -1;
    private long catStateSeq; // bumped on every applied selection
    // Bumped whenever the rows' meaning changes under a press:
    // tab / account / category / search (home + Quran). A press
    // captured at DOWN in an older generation must not open on
    // UP: its identity/position may now name a different row
    // (category ids repeat across tabs, positions everywhere).
    private long pressGen;
    private long okDownGen = -1;
    private long okDownAt;

    /** Remote-OK click whose list changed between DOWN and UP. */
    private boolean staleOkPress() {
        return okDownAt > 0
                && System.currentTimeMillis() - okDownAt < 1500
                && okDownGen != pressGen;
    }

    private void programmaticCatSelection(int pos, boolean fromTop, int top) {
        if (catList == null || pos < 0) return;
        suppressCatPos = pos;
        suppressCatAt = System.currentTimeMillis();
        if (fromTop) catList.setSelectionFromTop(pos, top);
        else Ui.selectInPlace(catList, pos);
    }

    private boolean isCatSelectionEcho(int pos) {
        return pos == suppressCatPos
                && catUserInputAt <= suppressCatAt
                && System.currentTimeMillis() - suppressCatAt < 1000;
    }

    /**
     * Notify an adapter WITHOUT losing scroll position. Wheel/touch
     * scrolling moves first-visible but not selection (stays at 0);
     * AbsListView sync-layouts from the stale selection on notify,
     * snapping a deep-scrolled list back to the beginning — Ahmed:
     * "scroll after about 76 items go back to beginning" (paging
     * append / publish / Quran rebuild notify landing mid-scroll).
     * Capture first/top first; restore after notify when selection
     * is outside the visible window. D-pad scrolling (selection
     * visible) is left untouched. explicitFirst >= 0 forces that
     * row (paging trim/prepend, where indices just shifted).
     * Category lists pass a restore runnable so the selection echo
     * stays suppressed (restoring must never re-select a category).
     */
    private void notifyPreserving(android.widget.AbsListView lv,
            ArrayAdapter<?> adapter) {
        notifyPreserving(lv, adapter, -1, 0, null);
    }

    private void notifyPreserving(android.widget.AbsListView lv,
            ArrayAdapter<?> adapter, int explicitFirst, int explicitTop,
            Runnable restoreSelection) {
        if (adapter == null) return;
        if (lv == null) { adapter.notifyDataSetChanged(); return; }
        int first = lv.getFirstVisiblePosition();
        int last = lv.getLastVisiblePosition();
        int sel = lv.getSelectedItemPosition();
        View child = lv.getChildAt(0);
        int top = child == null ? 0
                : child.getTop() - lv.getPaddingTop();
        View selChild = lv.getChildAt(sel - first);
        int selTop = selChild == null ? top
                : selChild.getTop() - lv.getPaddingTop();
        adapter.notifyDataSetChanged();
        int count = adapter.getCount();
        if (explicitFirst >= 0) {
            if (count > 0) {
                int target = ScrollLogic.restoreFirst(explicitFirst,
                        count);
                if (restoreSelection != null) restoreSelection.run();
                else lv.setSelectionFromTop(target, explicitTop);
            }
        } else if (count > 0 && (ScrollLogic.selInWindow(
                first, last, sel)
                || ScrollLogic.needsRestore(first, last, sel,
                        count))) {
            // Anchor the SELECTED row at its exact offset on
            // every notify (publish while updating moved the
            // selected category/channel up: sync-layout from
            // selection with no offset). Wheel-scrolled away:
            // anchor the first visible row instead. Category
            // lists restore through their echo-suppressed
            // runnable, which reads the same anchor.
            if (restoreSelection != null) restoreSelection.run();
            else {
                int anchor = ScrollLogic.notifyAnchor(first,
                        last, sel, count);
                lv.setSelectionFromTop(anchor,
                        anchor == sel ? selTop : top);
            }
        }
    }

    /** Category-list notify: restore scroll with echo suppressed. */
    private void notifyCatsPreserving() {
        if (catAdapterInst == null) return;
        final int first = catList == null ? 0
                : catList.getFirstVisiblePosition();
        final int last = catList == null ? -1
                : catList.getLastVisiblePosition();
        final int sel = catList == null ? -1
                : catList.getSelectedItemPosition();
        View child = catList == null ? null : catList.getChildAt(0);
        final int top = child == null ? 0
                : child.getTop() - catList.getPaddingTop();
        View selChild = catList == null ? null
                : catList.getChildAt(sel - first);
        final int selTop = selChild == null ? top
                : selChild.getTop() - catList.getPaddingTop();
        notifyPreserving(catList, catAdapterInst, -1, 0, () -> {
            int anchor = ScrollLogic.notifyAnchor(first, last,
                    sel, catAdapterInst.getCount());
            if (anchor >= 0) programmaticCatSelection(anchor,
                    true, anchor == sel ? selTop : top);
        });
    }

    /** Quran category-list notify: same, Quran echo suppression. */
    private void notifyQuranCatsPreserving() {
        if (quranCatAdapter == null) return;
        final int first = quranCatList == null ? 0
                : quranCatList.getFirstVisiblePosition();
        final int last = quranCatList == null ? -1
                : quranCatList.getLastVisiblePosition();
        final int sel = quranCatList == null ? -1
                : quranCatList.getSelectedItemPosition();
        View child = quranCatList == null ? null
                : quranCatList.getChildAt(0);
        final int top = child == null ? 0
                : child.getTop() - quranCatList.getPaddingTop();
        View selChild = quranCatList == null ? null
                : quranCatList.getChildAt(sel - first);
        final int selTop = selChild == null ? top
                : selChild.getTop() - quranCatList.getPaddingTop();
        notifyPreserving(quranCatList, quranCatAdapter, -1, 0, () -> {
            int target = ScrollLogic.notifyAnchor(first, last,
                    sel, quranCatAdapter.getCount());
            if (target < 0) return;
            quranSuppressPos = target;
            quranSuppressAt = System.currentTimeMillis();
            quranCatList.setSelectionFromTop(target,
                    target == sel ? selTop : top);
        });
    }

    /**
     * Scroll came to rest wheel/touch-scrolled away from the
     * selection: sync selection to the first visible row so D-pad
     * continues from what is on screen and the next notify syncs
     * here, not at the top. Item/Quran lists only — category
     * selection means "applied category", never sync it to scroll.
     */
    private void syncSelectionToVisible(
            android.widget.AbsListView lv) {
        if (lv == null || lv.getAdapter() == null) return;
        int first = lv.getFirstVisiblePosition();
        int last = lv.getLastVisiblePosition();
        int sel = lv.getSelectedItemPosition();
        if (!ScrollLogic.needsRestore(first, last, sel,
                lv.getAdapter().getCount())) return;
        View child = lv.getChildAt(0);
        int top = child == null ? 0
                : child.getTop() - lv.getPaddingTop();
        lv.setSelectionFromTop(
                ScrollLogic.restoreFirst(first,
                        lv.getAdapter().getCount()), top);
    }

    /**
     * Select a category row (0 Favourites, 1 Continue, 2 All, 3+
     * categories) and update items IMMEDIATELY and synchronously:
     * state changes first, then one latest-wins query. No debounce:
     * the old 300 ms focus debounce dropped the selection whenever
     * focus left the category list inside the window (fast D-pad
     * Right), and its captured position could point at a different
     * category after a background category refresh. Focus-select and
     * click-select both land here; a click right after a focus
     * select simply re-queries the same category (latest wins),
     * it cannot cancel it. Clears global search first: the search
     * query ignores category, which made category taps look dead
     * while searching.
     */
    private void selectCategory(int pos, boolean fromFocus) {
        if (!fromFocus) clearPressFlags();
        if (pos == 0 || pos == 1) {
            applyCategory(null, pos == 0 ? "★ Favourites" : "↺ Continue",
                    pos, pos + 1);
            return;
        }
        if (pos == 2) { applyCategory(null, "All", pos, 0); return; }
        if (pos == 3 && shownCats.isEmpty()
                && catSearch != null
                && catSearch.getText().toString().trim().length() > 0) {
            catSearch.setText("");
            return;
        }
        if (pos - 3 >= shownCats.size() || pos < 0) {
            // List shrank under the finger/remote: say so, resync.
            if (status != null) status.setText(
                    "Category list changed — pick again");
            refreshCats();
            return;
        }
        Cat c = shownCats.get(pos - 3);
        if ("__nomatch".equals(c.id)) {
            if (catSearch != null) catSearch.setText("");
            return;
        }
        applyCategory(c.id, c.name, pos, 0);
    }

    /** Label of the current selection, for status lines. */
    private String currentSelectionLabel() {
        if (selSpecial == 1) return "★ Favourites";
        if (selSpecial == 2) return "↺ Continue";
        if (selCat == null) return "All";
        for (Cat c : allCats)
            if (selCat.equals(c.id)) return c.name.trim();
        return "Category";
    }

    private void applyCategory(String newSel, String label, int pos,
            int special) {
        catStateSeq++;
        pressGen++; // rows change meaning under any live press
        searchAllAccounts = false;
        selCat = newSel;
        selSpecial = special;
        // A fresh selection always starts at the top of its list: a
        // background publish must not lend it its scroll offset.
        restoreOffset = 0;
        preserveNextBind = false;
        restoreItemsPending = false;
        updateSearchHints();
        if (search != null && search.getText().length() > 0) {
            search.setText("");
            searchGen++; // drop the watcher's delayed doSearch
        }
        stopPreview(false);
        previewItem = null;
        previewClickKey = "";
        if (catList != null
                && catList.getSelectedItemPosition() != pos) {
            int first = catList.getFirstVisiblePosition();
            View child = catList.getChildAt(pos - first);
            if (child != null) programmaticCatSelection(pos, true,
                    child.getTop() - catList.getPaddingTop());
            else programmaticCatSelection(pos, false, 0);
        }
        // Instant feedback (v0.9.9): repaint category rows NOW so the
        // red highlight moves on the click itself. Before, nothing
        // notified the adapter, so "All" stayed red until an unrelated
        // background rebind — the click looked dead.
        notifyCatsPreserving();
        if (status != null && label != null)
            status.setText("Loading " + label.trim() + "…");
        refreshItems(); // re-select also refreshes
    }

    private int itemsLoadingGen;
    /** Show/hide the loading badge over the items area. Cached
     *  rows already on screen: delay the badge 350 ms so a fast
     *  category/search bind never flashes it over the first rows
     *  (other app: spinner only when nothing to draw). Press
     *  feedback ("Opening…") and empty lists show instantly —
     *  every press must answer visibly. */
    private void setItemsLoading(boolean on, String label) {
        int gen = ++itemsLoadingGen;
        if (loadingLine != null)
            loadingLine.setContentDescription(label);
        if (!on) {
            if (loadingLine != null)
                loadingLine.setVisibility(View.INVISIBLE);
            if (itemsLoading != null)
                itemsLoading.setVisibility(View.GONE);
            return;
        }
        // Thin line under header (sample): list stays, no
        // badge over rows. Delay keeps cached binds flash-free;
        // search/opening labels show at once.
        boolean immediate = label != null
                && (label.startsWith("Opening")
                || label.startsWith("Searching"));
        if (immediate) {
            if (loadingLine != null)
                loadingLine.setVisibility(View.VISIBLE);
        } else if (loadingLine != null) {
            loadingLine.postDelayed(() -> {
                if (gen == itemsLoadingGen && loadingLine != null)
                    loadingLine.setVisibility(View.VISIBLE);
            }, 250);
        }
    }

    private android.widget.ProgressBar makeLoadingLine() {
        android.widget.ProgressBar line = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        line.setIndeterminate(true);
        Ui.tintBar(line);
        line.setClickable(false); line.setFocusable(false);
        line.setVisibility(View.INVISIBLE); // reserved: no reflow
        return line;
    }
    // ---------- Live channel preview ----------
    private LinearLayout previewCol; // reserved right column (Live only)
    private android.widget.FrameLayout previewBox;
    private android.view.SurfaceView previewSurface;
    private View previewStaleCover; // black until attempt renders
    private TextView previewTitle;
    private Button previewMute;
    private Button previewFull;
    private LinearLayout previewAudioLine; // Built-in silent-audio line
    private TextView previewAudioText;
    private Button previewSwitchBtn;
    private int previewListFocusId;
    private androidx.media3.exoplayer.ExoPlayer previewPlayer;
    private android.media.MediaPlayer previewMp;
    private String previewKey = "";
    private String previewUrl = ""; // actual URL the preview is playing
    private String previewLastExoUrl = "";
    private int previewPlayerGen;   // invalidates handed-over listener
    private androidx.media3.exoplayer.ExoPlayer
            previewListenerPlayer; // player listener installed on
    private int previewListenerGen; // generation of that listener
    private androidx.media3.exoplayer.analytics
            .AnalyticsListener previewAnalyticsListener;
    private androidx.media3.common.Player.Listener
            previewStateListener;
    private AdaptiveLoadControl previewLoadControl;
    private Item previewItem;
    private String previewClickKey = ""; // item whose preview a click started
    private String previewScheduledKey = ""; // hover/focus preview pending
    // Preview sound ON by default (Ahmed 2026-12-27:
    // "Preview unmute"); a Mute tap is remembered.
    private boolean previewMuted = false;
    private boolean expectPlayerReturn; // fullscreen live was opened
    private int previewFmt;
    private final boolean[] previewFmtTried =
            new boolean[StartLogic.FORM_COUNT];
    private boolean previewRendered; // a frame actually showed
    private int previewPinnedFmt = -1; // rendered form pin
    private boolean previewPinProvenBeforeFrame;
    private int previewGreenChecks; // green samples this attempt
    private int previewVideoW, previewVideoH;
    private int previewRetries;
    private boolean previewWorkedThisOpen; // worked before: retry forever
    private boolean previewFatalExhausted; // fatal start error, no retry
    private boolean previewRetryPending; // counted retry in backoff
    private int previewRetryGen; // stale retry runnable guard
    private long previewRetryDeadlineMs; // backoff end (carry-over)
    private long previewTimeoutDeadlineMs; // black/hung deadline
    private int previewPlayGen; // per-play: stale green verdicts
    private int pendingQualityW, pendingQualityH; // size before frame
    private String pendingQualityKey = "";
    private int previewHttpCode; // Media3 HTTP status, 0 = none
    private String previewLastError = ""; // full cause, error log
    private int previewAttempt;
    private String previewEngine = ""; // engine actually previewing
    private String previewEngineOverrideKey = "";
    private String previewEngineOverride = ""; // runtime: this item only
    // Decoder names from preview analytics, carried into
    // fullscreen (init events never refire for the adopter).
    private String previewVideoDecoder = "";
    private String previewAudioDecoder = "";
    private String previewAudioMime = "";
    private String previewDecoderKey = ""; // item names belong to
    private int previewMpGen; // invalidates stale Built-in callbacks
    private boolean previewSwAudio = true; // decoder mode baked in
    private boolean previewPassthrough; // audio sink baked in
    private androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
            previewBandwidth;
    private boolean previewVideoSw; // this channel: software video decoder
    private long previewDroppedTotal; // info total, this attempt
    // Eligible evidence only (fullscreen twin): join/
    // surface/seek/starved/radio drops never accumulate.
    private long previewDropEvidence;
    private final StartLogic.DropWindow previewDropWindow =
            new StartLogic.DropWindow();
    private long previewLastDropBurstAtMs; // significant 10+
    private boolean previewDropLadderDone;
    private boolean previewDropPending; // claimed, delayed
    private boolean previewSwDropSuspect; // SW cannot keep up
    private long previewDropGraceAtMs; // surface/join grace
    private long previewReadyAtMs;
    private boolean previewGenuineAudioOnly; // radio/logo
    private boolean previewBundledAudioFlip;
    private boolean previewAudioFlipBackDone;
    private boolean previewMpegFlipDone;
    private boolean previewSafeSameAudioDone;
    private boolean previewDropSeeded; // carry survives restart
    private String previewListenerKey = "";
    private int previewListenerPlayGen = -1;
    private boolean previewBuiltVideoSw; // mode baked into previewPlayer
    private boolean previewDecoderSuspect; // HW decoder failed/black
    private boolean previewAudioSuspect; // audio decoder rejected stream
    private boolean previewAudioTrackSuspect; // AudioTrack rejected
    private boolean previewAudioFlip; // this channel: flipped audio mode
    private boolean previewTunnelingOff; // this channel: tunneling failed
    private boolean previewPassthroughOff; // passthrough sink failed
    private boolean previewForceStereo; // stereo-track rescue won
    // Plain/safe preview player (hang final material step,
    // same identity as fullscreen safe): safePlayer = next
    // play is plain, safeDone = step spent, builtSafe =
    // mode actually baked into previewPlayer (reuse of a
    // plain instance must stay labelled plain, and clearing
    // safe must rebuild the full player, never reuse plain
    // as if full).
    private boolean previewSafePlayer;
    // Manual switch material carry (fullscreen twin):
    // proven HW-bad/safe/flipped-audio/drop evidence
    // survives Built-in preview + hand-back defaults.
    private String previewSwitchCarryKey = "";
    private boolean previewSwitchHwBad, previewSwitchVideoSw;
    private boolean previewSwitchSafe, previewSwitchSafeDone;
    private boolean previewSwitchSwAudio, previewSwitchAudioFlip;
    private boolean previewSwitchMpegFlip, previewSwitchFlipBack;
    private boolean previewSwitchBundled, previewSwitchAudioBad;
    private boolean previewSwitchTunnelingOff;
    private boolean previewSwitchPassthroughOff;
    private boolean previewSwitchForceStereo;
    private long previewSwitchDropEvidence, previewSwitchDropTotal;
    private boolean previewSafeDone;
    private boolean previewBuiltSafe;
    private int previewBuiltExtMode = -1;
    private boolean previewSurfaceValid; // surfaceCreated/destroyed
    private boolean previewSurfaceDestroyed;
    private boolean previewManifestMalformed; // current form proven bad
    private boolean previewContainerBad; // form bytes unparseable
    private String previewDetectedExt = "";
    private String previewDetectedSource = "";
    // UA rotation like fullscreen (preview never rotated: a
    // UA-blocked host burned all 3 retries on form flips with
    // the same rejected player name).
    private int previewUaIdx = -1;
    private int previewUaRotations;
    // Built-in preview form x UA combo slots (StartLogic),
    // same incident rule as fullscreen.
    private int previewComboStartFmt = -1, previewComboAltFmt = -1;
    private long previewHealthySince; // advancing-since stamp

    private int initialPreviewUa(Item it) {
        return initialPreviewUa(it, url0(it));
    }
    private int initialPreviewUa(Item it, String raw) {
        int learned = Learn.learnedUa(store,
                it == null ? "" : it.key(), Learn.hostOf(raw));
        // Old defaults ignore the learned UA (fullscreen
        // twin): setting UA first, old rotation after.
        return StartLogic.playerTestInitialUa(ptCfg(),
                learned, StartLogic.defaultUaIndex(
                        store.setting("ua", "EgyMayorStreamMuse")));
    }

    // ---- Player test (StartLogic contract) -------------
    // Preview reads the SAME keys/helpers as fullscreen
    // (Learn.playerTestCfg), so both surfaces start on
    // the same test material; no separate preview
    // defaults in Current (Auto matrix).
    private String[] ptCfg() {
        return store == null
                ? StartLogic.playerTestCfg(null, null, null,
                        null, null, null, null, null)
                : Learn.playerTestCfg(store);
    }
    private boolean ptTest() {
        return StartLogic.playerTestIsTest(ptCfg());
    }
    private boolean ptOld() {
        return StartLogic.playerTestOldDefault(ptCfg());
    }
    /** Daily preview sound: muted through 12-27, sound
     *  on from 12-29; the stored Mute pick is untouched
     *  and applies again in Current. */
    private boolean previewMutedEffective() {
        int st = StartLogic.playerTestPreviewMutedState(
                ptCfg());
        return st >= 0 ? st == 1 : previewMuted;
    }
    private int previewMaxReconnects() {
        return StartLogic.playerTestMaxReconnects(ptCfg());
    }
    private boolean previewCushionAdaptAllowed() {
        return StartLogic.playerTestCushionAdaptAllowed(
                ptCfg());
    }
    /** Preview durations under a test preset (daily
     *  startup/rebuffer, fullscreen twin values). */
    private int[] previewDurationsMs(int cushionMs) {
        return StartLogic.playerTestPreviewDurationsMs(
                ptCfg(), cushionMs);
    }
    /** After any preview cushion change: note whether the
     *  baked HLS target offset no longer matches. Bank
     *  fills through load control meanwhile; the offset
     *  rebakes on the next preview item rebuild. */
    private void markPreviewOffsetRebake() {
        if (previewPlayer == null) return;
        try {
            boolean dyn = previewPlayer
                    .isCurrentMediaItemLive()
                    && previewPlayer
                            .isCurrentMediaItemDynamic();
            long baked = previewPlayer
                    .getCurrentMediaItem() != null
                    ? previewPlayer.getCurrentMediaItem()
                            .liveConfiguration.targetOffsetMs
                    : -1;
            previewOffsetRebakePending = StartLogic
                    .liveOffsetRebakeAction(baked, ptCfg(),
                            previewCushionMs, dyn, false)
                    != StartLogic.OFFSET_REBAKE_NONE;
        } catch (Exception ignored) { }
    }
    /** Force the test initial material over the normal
     *  learned/setting values already in the fields
     *  (fullscreen applyTestInitialMaterial twin).
     *  Current changes nothing at all. */
    private void applyPreviewTestInitialMaterial() {
        if (!ptTest()) return;
        boolean plain = StartLogic.playerTestPlain(
                ptCfg(), previewSafePlayer);
        if (plain && !previewSafePlayer) {
            previewTunnelingOff = true;
            previewPassthroughOff = true;
        }
        previewSafePlayer = plain;
        previewSafeDone = plain;
        previewSafeSameAudioDone = plain;
        previewVideoSw = StartLogic.playerTestVideoSw(
                ptCfg(), previewVideoSw);
        boolean settingSw = StartLogic.swAudioFor(false,
                store.setting("decoder",
                        StartLogic.DECODER_AUTO));
        boolean targetSw = StartLogic
                .playerTestAudioFfmpeg(ptCfg(),
                        settingSw != previewAudioFlip);
        previewAudioFlip = targetSw != settingSw;
        previewSwAudio = targetSw;
    }
    /** Held test material (custom picks, hardware_only,
     *  platform_only) reverted at the one funnel every
     *  preview attempt passes (fullscreen
     *  enforceTestHolds twin): a ladder flip of a held
     *  field reconnects the held material instead.
     *  Platform audio may flip only for encoded
     *  AC3/EAC3/DTS. */
    private void enforcePreviewTestHolds(String raw) {
        if (!ptTest()) return;
        int holdPlain = StartLogic.playerTestHoldPlain(
                ptCfg());
        if (holdPlain >= 0
                && previewSafePlayer != (holdPlain == 1)) {
            previewSafePlayer = holdPlain == 1;
            previewSafeDone = previewSafePlayer;
            if (previewSafePlayer) {
                previewTunnelingOff = true;
                previewPassthroughOff = true;
            }
        }
        int holdVideo = StartLogic.playerTestHoldVideoSw(
                ptCfg());
        if (holdVideo >= 0)
            previewVideoSw = holdVideo == 1;
        int holdAudio = StartLogic
                .playerTestHoldAudioFfmpeg(ptCfg());
        if (holdAudio >= 0) {
            boolean settingSw = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            boolean curSw = settingSw != previewAudioFlip;
            if (!StartLogic.playerTestAudioHoldAllows(
                    ptCfg(), curSw, previewAudioMime,
                    previewAudioDecoder))
                previewAudioFlip =
                        (holdAudio == 1) != settingSw;
        }
        String holdExt = StartLogic
                .playerTestHoldFormatExt(ptCfg());
        if (!holdExt.isEmpty() && raw != null) {
            int k = StartLogic.fmtForExt(
                    StartLogic.AUTO_FORMAT, holdExt, true,
                    previewItem == null ? ""
                            : allowedFormats(
                                    previewItem.acctId));
            if (k >= 0) previewFmt = k;
        }
    }
    /** A test change in Settings must fresh-start the
     *  next preview on the new material: retained
     *  dead/retry identity and a runtime engine
     *  override from the old material must not win. */
    private void onPlayerTestChanged() {
        lastPtSig = StartLogic.playerTestSig(ptCfg());
        retainedPreviews.clear();
        retainedPreviewKey = "";
        previewRestoreRetained = false;
        previewEngineOverrideKey = "";
        previewEngineOverride = "";
    }
    private boolean previewFormBad; // alt form malformed, never again
    private boolean previewReady; // current STATE_READY/prepared
    private boolean previewReadyOnce; // READY/prepared fired this attempt
    private long previewRenderedAtMs; // first frame this attempt
    // Frozen preview picture, voice only: frame-render
    // stamp (volatile, metadata listener) + tick anchor,
    // same rule as fullscreen (StartLogic.frozenPicture).
    private volatile long previewLastFrameAtMs;
    private long previewFrameStampSeen, previewFramePosAnchorMs = -1;
    private boolean previewFrozenFormDone;
    private int previewBuiltinFrozenStepDone;
    private boolean previewUnsupportedFlipDone;
    // Built-in preview old scene: frame-hash samples,
    // fullscreen twin. Fired hash suppresses repeat.
    private long previewMpHash, previewMpHashFired;
    private int previewLaggingCount; private long previewLaggingSinceMs;
    private long previewMpHashSinceMs, previewMpHashPosMs;
    private long previewMpHashSampleAtMs;
    private int previewMpHashSamples;
    private boolean previewMpHashSampling;
    private String previewMpHashKey = "";
    private long previewAttemptStartedAtMs;
    private long previewAttemptPeakAheadMs; // per attempt
    private boolean previewCarriedRendered; // adopt: frame on other surface
    // Browse-away retained dead/retry identity (item 12):
    // leaving a dead/retry-pending channel stashes it
    // PER KEY (bounded map: browsing A->B->C must not let
    // B's start clear A's retained identity, and returning
    // to any of them restores its own budget/material),
    // hover return restores, explicit press clears that
    // key only. retainedPreview* below is the mirror of
    // the snapshot currently being restored.
    private static final class RetainedPreview {
        boolean dead;
        boolean fatal;
        boolean worked;
        int retries, attempt, fmt, uaIdx = -1, uaRotations;
        int comboStart = -1, comboAlt = -1, fmtMask;
        boolean videoSw, audioFlip, tunnelingOff;
        boolean passthroughOff, forceStereo, formBad;
        boolean safePlayer, safeDone;
        boolean frozenFormDone;
        int builtinFrozenStepDone;
        int pinnedFmt = -1;
        boolean bundledAudioFlip, audioFlipBackDone;
        boolean mpegFlipDone;
        boolean safeSameAudioDone;
        long dropEvidence, dropInfoTotal;
        long dropBurstAgeMs = -1, dropAttemptAgeMs;
        boolean dropLadderDone, swDropSuspect;
        long[] dropWindow;
        String engineOverride = "";
        long retryRemainingMs; // frozen at stash, not a deadline
    }
    private final java.util.LinkedHashMap<String, RetainedPreview>
            retainedPreviews =
            new java.util.LinkedHashMap<>(16, 0.75f, true);
    private String retainedPreviewKey = "";
    private boolean retainedPreviewDead;
    private boolean retainedPreviewFatal;
    private boolean retainedPreviewWorked;
    private int retainedPreviewRetries;
    private int retainedPreviewAttempt;
    private int retainedPreviewFmt;
    private int retainedPreviewUaIdx = -1;
    private int retainedPreviewUaRotations;
    private int retainedPreviewComboStart = -1;
    private int retainedPreviewComboAlt = -1;
    private int retainedPreviewFmtMask;
    private boolean retainedPreviewVideoSw;
    private boolean retainedPreviewAudioFlip;
    private boolean retainedPreviewTunnelingOff;
    private boolean retainedPreviewPassthroughOff;
    private boolean retainedPreviewForceStereo;
    private boolean retainedPreviewFormBad;
    private boolean retainedPreviewSafePlayer;
    private boolean retainedPreviewSafeDone;
    private boolean retainedPreviewFrozenFormDone;
    private int retainedPreviewBuiltinFrozenStepDone;
    private int retainedPreviewPinnedFmt = -1;
    private boolean retainedPreviewBundledAudioFlip;
    private boolean retainedPreviewAudioFlipBackDone;
    private boolean retainedPreviewMpegFlipDone;
    private boolean retainedPreviewSafeSameAudioDone;
    private long retainedPreviewDropEvidence;
    private long retainedPreviewDropInfoTotal;
    private long retainedPreviewDropBurstAgeMs = -1;
    private long retainedPreviewDropAttemptAgeMs;
    private boolean retainedPreviewDropLadderDone;
    private boolean retainedPreviewSwDropSuspect;
    private long[] retainedPreviewDropWindow;
    private String retainedPreviewEngineOverride = "";
    private long retainedPreviewRetryRemainingMs;
    private boolean previewRestoreRetained;
    private long previewStartedAtMs; // old-scene drift anchor
    private long previewLastLiveEdgeAtMs;
    private long previewStartPosMs;
    private int previewCushionMs; // grows on preview rebuffer
    // Cushion grew past the HLS offset baked into the
    // preview item: preview source is custom (UA/sniff/
    // segment retry), replaceMediaItem would lose it, so
    // the rebake lands on the next preview rebuild
    // (retry/zap/stale restart) or in fullscreen adopt.
    private boolean previewOffsetRebakePending;
    private boolean previewInRebuffer;
    private boolean previewMpBuffering;
    private int previewBuiltinBufferPct = -1;
    private int previewBuiltinRebuffers;
    private boolean previewBuiltinHoldActive;
    private long previewBuiltinHoldSinceMs;
    private int previewBuiltinHoldTargetMs;
    private boolean previewMpPrepared; // onPrepared fired
    private boolean previewMpLive; // preparing/playing, not reset/error/dead
    private boolean previewMpFreshNext; // counted retry: fresh MediaPlayer
    // Audio-only no-picture suspect for the preview item,
    // cached at startPreview/adopt (name + category label):
    // 803/timeout must not ladder genuine radio to dead.
    private boolean previewAudioOnlySuspect;
    private long previewLastPosMs = -1;
    private long previewLastAdvanceAt;
    // Zap timings carried into fullscreen Info (same stream):
    // anchor = schedule/press, waiting includes the settle
    // delay, connect = request to first bytes (Media3 sniff
    // only), ready/picture anchor-relative incl. retries.
    private String previewZapKey = "";
    private long previewZapOpenAtNano, previewZapPrepareAtNano;
    private long previewZapWaitingMs = -1;
    private long previewZapConnectMs = -1;
    private long previewZapReadyMs = -1;
    private long previewZapPictureMs = -1;
    // Zap picture time came from a frame whose green
    // verdict has not landed: a green verdict clears
    // it (that frame was no picture); a time from an
    // earlier proven frame / other surface stands.
    private boolean previewZapPictureUnproven;
    private String previewHealthConfirmed = "";
    /** Preview stall watchdog: after first frame there was no
     *  watchdog at all, so a hung preview connection buffered/
     *  froze forever. Frozen position while playing/buffering
     *  past the stall limit = same-engine counted retry. */
    private final Runnable previewStallCheck = new Runnable() {
        @Override public void run() {
            if (screen != SCR_HOME || tab != 0 || previewItem == null
                    || !previewItem.key().equals(previewKey)
                    || (previewPlayer == null && previewMp == null))
                return;
            long now = System.currentTimeMillis();
            if (previewBuiltinHoldActive)
                previewBuiltinHoldTick(now);
            // Retry-pending: stopped player's position/state
            // must not earn healthy budget, learn, drift-
            // restart or re-claim a hang for the next attempt.
            // Surface lost: teardown time is not stall/hang
            // time; re-anchor and wait for recreation.
            if (previewRetryPending || !previewSurfaceValidNow()) {
                previewLastAdvanceAt = now;
                ui.postDelayed(this, 2000);
                return;
            }
            long pos = -1;
            boolean active = false;
            try {
                if (previewPlayer != null) {
                    pos = previewPlayer.getCurrentPosition();
                    long ahead = previewPlayer
                            .getBufferedPosition() - pos;
                    if (ahead > previewAttemptPeakAheadMs)
                        previewAttemptPeakAheadMs = ahead;
                    // Should-be-playing: READY+playWhenReady
                    // suppressed counts, not only playing/
                    // buffering. Preview has no user pause;
                    // background stops it, retry-pending is
                    // gated below.
                    active = previewPlayer.isPlaying()
                            || (previewPlayer.getPlayWhenReady()
                                && (previewPlayer
                                        .getPlaybackState()
                                    == androidx.media3.common
                                            .Player.STATE_BUFFERING
                                    || (previewReadyOnce
                                        && previewPlayer
                                                .getPlaybackState()
                                            == androidx.media3
                                                    .common.Player
                                                    .STATE_READY)));
                } else if (previewMp != null && previewMpPrepared) {
                    // Preparing: polling position/isPlaying is
                    // an invalid-state call (-38/0); the start
                    // timeout guards a hung prepare instead.
                    // Prepared not playing/not buffering is
                    // should-be-playing frozen.
                    pos = previewMp.getCurrentPosition();
                    active = true;
                }
            } catch (Exception ignored) { }
            long frameStamp = previewLastFrameAtMs;
            if (frameStamp != previewFrameStampSeen) {
                previewFrameStampSeen = frameStamp;
                previewFramePosAnchorMs = pos;
            } else if (previewFramePosAnchorMs < 0)
                previewFramePosAnchorMs = pos;
            if (pos > previewLastPosMs && previewLastPosMs >= 0) {
                // Healthy = position advancing sustained, not
                // one rendered frame: a channel that shows a
                // frame then dies every time used to reset its
                // 3-retry budget forever. 10 s of advancing
                // earns a fresh budget (and UA rotations).
                if (previewHealthySince == 0
                        || now - previewLastAdvanceAt > 4000)
                    previewHealthySince = now;
                else if (now - previewHealthySince >= 10_000
                        && StartLogic.droppedHealthyOk(
                                StartLogic.dropGateTotal(
                                        previewDropEvidence,
                                        previewDroppedTotal),
                                previewMsSinceSignificantDrop(now),
                                now - previewHealthySince,
                                previewDropWindow.count(
                                        now, 10000))
                        && ((previewRendered
                                && previewFrameProof(now, pos))
                            || previewAudioOnlyPlaying())) {
                    // SW video learned only after healthy
                    // advancing, not at claim time.
                    if (previewVideoSw && previewItem != null
                            && StartLogic.actualVideoSw(
                                    previewVideoDecoder,
                                    previewVideoSw)
                            && StartLogic.swLearnOk(
                                    StartLogic.dropGateTotal(
                                            previewDropEvidence,
                                            previewDroppedTotal),
                                    previewDropWindow.count(
                                            now, 30000),
                                    previewMsSinceSignificantDrop(
                                            now)))
                        Learn.rememberVideoSw(store,
                                previewItem.key());
                    // Media3 only (fullscreen twin):
                    // Built-in healthy proof must not
                    // unlearn safe/FFmpeg Media3 needs.
                    if (previewItem != null
                            && Learn.ENGINE_MEDIA3.equals(
                                    previewEngine)
                            && !(Learn.ENGINE_MEDIA3.equals(
                                    previewEngine)
                                && StartLogic.probeSilent(
                                    Ui.PROBE.installed,
                                    Ui.PROBE.bytes,
                                    Ui.PROBE.peak)))
                        Learn.rememberMaterial(store,
                                previewItem.key(),
                                previewSafePlayer,
                                previewSwAudio
                                        && StartLogic
                                                .audioClockFlipMime(
                                                        previewAudioMime),
                                        previewAudioMime
                                                .length() > 0);
                    clearPreviewDropEvidence();
                    // Sustained healthy proof only earns
                    // worked (valid frame/audio gated above).
                    if (StartLogic.workedEarned(true, true)
                            && !(Learn.ENGINE_MEDIA3.equals(
                                    previewEngine)
                                && StartLogic.probeSilent(
                                    Ui.PROBE.installed,
                                    Ui.PROBE.bytes,
                                    Ui.PROBE.peak))) {
                        previewWorkedThisOpen = true;
                        if (previewItem != null) {
                            Learn.rememberWorked(store,
                                    previewItem.key());
                            Learn.rememberWorkedEngine(store,
                                    previewItem.key(),
                                    previewEngine);
                        }
                    }
                    previewRetries = 0;
                    previewUaRotations = 0;
                    previewComboStartFmt = previewComboAltFmt = -1;
                    if (previewItem != null)
                        clearRetainedPreview(previewItem.key());
                    // Healthy on this engine: confirm/clear a
                    // needs-engine candidate from a dead other
                    // engine (row mark only, never pre-pick).
                    if (previewItem != null
                            && (previewAudioLine == null
                                || previewAudioLine
                                        .getVisibility()
                                        != View.VISIBLE)
                            && !(Learn.ENGINE_MEDIA3.equals(
                                    previewEngine)
                                && StartLogic.probeSilent(
                                    Ui.PROBE.installed,
                                    Ui.PROBE.bytes,
                                    Ui.PROBE.peak))
                            && !(previewItem.key() + "|"
                                    + previewEngine).equals(
                                    previewHealthConfirmed)) {
                        previewHealthConfirmed = previewItem.key()
                                + "|" + previewEngine;
                        Learn.confirmNeedsOnHealthy(store,
                                previewItem.key(), previewEngine);
                        if (!previewRendered
                                && previewUaIdx >= 0) {
                            // Radio proven by advancing audio:
                            // learn form/UA like a rendered
                            // frame does, or every open repeats
                            // the form ladder that won here.
                            Learn.rememberUa(store,
                                    previewItem.key(),
                                    Learn.hostOf(url0(previewItem)),
                                    previewUaIdx);
                            Learn.rememberSuccessFmt(store,
                                    previewItem.key(),
                                    previewItem.acctId,
                                    url0(previewItem),
                                    StartLogic.AUTO_FORMAT,
                                    previewFmt, true,
                                    allowedFormats(
                                            previewItem.acctId),
                                    previewEngine);
                        }
                    }
                }
                previewLastAdvanceAt = now;
            }
            if (pos >= 0) previewLastPosMs = pos;
            updatePreviewChip();
            // Frozen preview picture, voice only: ready,
            // position advancing, no new frame 5s+. Absurd
            // ahead form escape once, then material ladder
            // (renderer-hang label suppresses form/UA).
            if (!previewRetryPending && previewPlayer != null
                    && !previewGenuineAudioOnly
                    && active && previewRendered
                    && previewReadyOnce
                    && !(Learn.tunnelingSetting(store)
                            && !previewTunnelingOff
                            && !previewSwAudio
                            && !previewVideoSw)
                    && previewLastFrameAtMs > 0
                    && StartLogic.frozenPicture(true, true,
                            now - previewLastFrameAtMs,
                            previewFramePosAnchorMs >= 0
                                    ? pos - previewFramePosAnchorMs
                                    : 0)) {
                long aheadMs = -1;
                try {
                    aheadMs = Math.max(0,
                            previewPlayer.getBufferedPosition()
                            - previewPlayer.getCurrentPosition());
                } catch (Exception ignored) { }
                boolean absurd = StartLogic.absurdAheadMs(aheadMs);
                // Form escape only when it really exists
                // (only-format/all-tried absurd froze with
                // a form label, then reconnected identical
                // / rotated UA). Else material SW first.
                boolean formEscape = absurd
                        && !previewFrozenFormDone
                        && !StartLogic.formPinned(
                                previewPinnedFmt, previewFmt)
                        && previewItem != null
                        && StartLogic.frozenFormEscapeAvailable(
                                url0(previewItem), previewFmt,
                                previewFmtTried, true,
                                allowedFormats(
                                        previewItem.acctId));
                if (!StartLogic.frozenMaterialFirst(absurd,
                        previewFrozenFormDone, formEscape,
                        StartLogic.formPinned(
                                previewPinnedFmt,
                                previewFmt))) {
                    previewFrozenFormDone = true;
                    previewLastError = "preview picture frozen, "
                            + "audio playing (frozen picture)";
                } else {
                    if (!previewVideoSw)
                        previewDecoderSuspect = true;
                    else previewAudioSuspect = true;
                    previewLastError = "preview picture frozen, "
                            + "audio playing (frozen picture; "
                            + "renderer hang)";
                }
                previewLastAdvanceAt = now;
                previewFailed();
                return;
            }
            // Built-in preview old scene: frozen picture,
            // audio advancing, stall/drift blind (twin of
            // fullscreen). Hash sampled 1x/2s in this tick.
            if (!previewRetryPending && previewMp != null
                    && !previewGenuineAudioOnly
                    && previewMpPrepared && previewRendered
                    && (previewPlaying() || previewMpBuffering)
                    && !previewMpHashSampling
                    && now - previewMpHashSampleAtMs >= 2000) {
                previewMpHashSampleAtMs = now;
                previewMpHashSampling = true;
                final android.media.MediaPlayer owner = previewMp;
                final String atKey = previewKey;
                Ui.sampleFrameHash(previewSurface, ui, hash -> {
                    previewMpHashSampling = false;
                    if (hash == 0 || previewMp != owner
                            || !atKey.equals(previewKey)
                            || previewRetryPending
                            || screen != SCR_HOME || tab != 0)
                        return;
                    long t = System.currentTimeMillis();
                    long p2;
                    try { p2 = owner.getCurrentPosition(); }
                    catch (Exception e) { return; }
                    if (!atKey.equals(previewMpHashKey)) {
                        previewMpHashKey = atKey;
                        previewMpHash = 0;
                        previewMpHashFired = 0;
                        previewMpHashSamples = 0;
                    }
                    if (hash != previewMpHash) {
                        if (hash != previewMpHashFired)
                            previewMpHashFired = 0;
                        previewMpHash = hash;
                        previewMpHashSinceMs = t;
                        previewMpHashPosMs = p2;
                        previewMpHashSamples = 1;
                        return;
                    }
                    previewMpHashSamples++;
                    if (hash != previewMpHashFired
                            && StartLogic.builtinOldSceneFrozen(
                                    previewMpHashSamples,
                                    t - previewMpHashSinceMs,
                                    p2 - previewMpHashPosMs)) {
                        previewMpHashFired = hash;
                        previewMpHash = 0;
                        previewMpHashSamples = 0;
                        previewLastError = "preview picture "
                                + "frozen, audio playing "
                                + "(frozen picture; old scene)";
                        previewLastAdvanceAt = t;
                        previewFailed();
                    }
                });
            }
            // Old-scene drift return (preview): rebuffer time
            // is never made up at 1.00x. Past the stale line
            // while playing, restart preview at live edge,
            // 30s cooldown. Buffering excluded: stall ladder
            // owns a frozen stream.
            if (previewRendered && previewPlaying()
                    && !previewInRebuffer && !previewMpBuffering
                    && StartLogic.liveDriftAction(true, false,
                            previewDriftMs(), 0, false, true,
                            previewAheadMs(), previewCushionMs)
                            != StartLogic.EDGE_NONE
                    && (previewLastLiveEdgeAtMs == 0
                            || now - previewLastLiveEdgeAtMs
                                    > 30000)) {
                previewLastLiveEdgeAtMs = now;
                BugReport.note("preview old scene drift "
                        + StartLogic.formatSeconds(
                                previewDriftMs())
                        + " -> live edge restart");
                startPreview(previewItem);
                return;
            }
            // Early renderer hang: frame + 2s banked, never
            // READY, position frozen 2s+. Stall limit (10s
            // Media3 buffering) would leave it hanging.
            if (!previewRetryPending && previewPlayer != null
                    && previewLastAdvanceAt > 0
                    && previewPlayer.getPlayWhenReady()
                    && previewPlayer.getPlaybackState()
                            == androidx.media3.common.Player
                                    .STATE_BUFFERING) {
                long aheadMs = -1;
                try {
                    aheadMs = Math.max(0,
                            previewPlayer.getBufferedPosition()
                            - previewPlayer.getCurrentPosition());
                } catch (Exception ignored) { }
                if (StartLogic.rendererHang(previewRendered,
                        previewReadyOnce, Math.max(aheadMs,
                                previewAttemptPeakAheadMs),
                        previewRenderedAtMs > 0
                                ? now - previewRenderedAtMs : 0,
                        now - previewLastAdvanceAt)) {
                    previewLastAdvanceAt = now;
                    if (previewVideoSw)
                        previewAudioSuspect = true;
                    else previewDecoderSuspect = true;
                    previewLastError = "preview picture "
                            + "rendered but playback never "
                            + "started (renderer hang)";
                    previewFailed();
                    return;
                }
                // Radio preview audio hang: no video track,
                // banked + buffering + frozen, never READY.
                if (aheadMs >= 2000 && !previewReadyOnce
                        && previewAttemptStartedAtMs > 0
                        && now - previewAttemptStartedAtMs
                                >= 2000
                        && now - previewLastAdvanceAt >= 2000
                        && !previewHasVideo()
                        && StartLogic.audioRendererHang(true,
                                previewReadyOnce, aheadMs,
                                now
                                - previewAttemptStartedAtMs,
                                now - previewLastAdvanceAt)) {
                    previewLastAdvanceAt = now;
                    previewAudioSuspect = true;
                    previewLastError = "preview audio buffered "
                            + "but playback never started "
                            + "(audio renderer hang)";
                    previewFailed();
                    return;
                }
            }
            if (!previewRetryPending && previewLastAdvanceAt > 0
                    && StartLogic.previewStalled(
                            previewRendered
                                    || previewAudioOnlyPlaying(),
                            active,
                            now - previewLastAdvanceAt,
                            previewMp != null)) {
                previewLastAdvanceAt = now;
                // Material stall: rendered/audio-only with
                // ahead past the resume threshold should
                // have resumed (in-rebuffer included: that
                // gate hid exactly this hang). Rendered
                // never READY is the same hang at any ahead.
                long stallAheadMs = -1;
                if (previewPlayer != null) try {
                    stallAheadMs = Math.max(0,
                            previewPlayer.getBufferedPosition()
                            - previewPlayer.getCurrentPosition());
                } catch (Exception ignored) { }
                boolean materialStall = previewPlayer != null
                        && stallAheadMs >= StartLogic
                                .stallMaterialAheadMs(
                                        previewCushionMs > 0
                                                ? previewCushionMs
                                                : StartLogic
                                                        .PREVIEW_CUSHION_MS,
                                        previewInRebuffer
                                                ? 1 : 0)
                        && (previewRendered
                                || previewAudioOnlyPlaying());
                if (previewPlayer != null
                        && (materialStall
                            || StartLogic.renderedNeverReady(
                                    previewRendered,
                                    previewReadyOnce))) {
                    if (previewRendered && !previewVideoSw)
                        previewDecoderSuspect = true;
                    else previewAudioSuspect = true;
                    previewLastError = previewRendered
                            ? "preview picture rendered but "
                                    + "playback stalled "
                                    + "(renderer hang)"
                            : "preview audio stalled with "
                                    + "buffer ahead (audio "
                                    + "renderer hang)";
                } else if (previewMp != null
                        && previewRendered) {
                    previewLastError = "preview stall "
                            + "(picture rendered but position "
                            + "frozen)";
                } else
                    previewLastError =
                            "preview stall (position frozen)";
                previewFailed(); // counted, same engine
                return;
            }
            ui.postDelayed(this, 2000);
        }
    };
    private void updatePreviewChip() {
        if (previewChip == null) return;
        if (previewItem == null || previewKey.isEmpty()) {
            setTextIfChanged(previewChip, "Select a channel");
            return;
        }
        String fmt = previewDetectedExt == null ? ""
                : previewDetectedExt.replace(".", "");
        if ("m3u8".equalsIgnoreCase(fmt)) fmt = "HLS";
        long bufferMs = -1;
        if (previewPlayer != null) {
            try {
                bufferMs = Math.max(0,
                        previewPlayer.getBufferedPosition()
                        - previewPlayer.getCurrentPosition());
            } catch (Exception ignored) { bufferMs = -1; }
        }
        String chip = ScrollLogic.previewChip(
                previewEngine, fmt, bufferMs);
        if (ptTest()) chip += " \u00b7 TEST: "
                + StartLogic.playerTestLabel(ptCfg());
        setTextIfChanged(previewChip, chip);
    }

    private final Runnable previewStart = () -> {
        // Delayed hover/focus preview: an Error here escaped
        // every catch (Exception) and killed the app on a
        // channel click (Ahmed video 2026-12-17).
        try {
            if (previewItem != null) startPreview(previewItem);
        } catch (Throwable t) {
            previewStartFailed(t);
        }
    };
    private final Runnable previewTimeout = () -> {
        // Hung preview form (no error, no ready): same fallback as
        // an error instead of a frozen pane. Attempt/key guards in
        // previewFailed keep a stale timer off a newer channel.
        // Ready is not picture: a black preview (ready, no frame)
        // fails over too instead of freezing black in the pane.
        // Ready, no picture, no video track, not suspect:
        // genuine radio preview playing audio. The timeout
        // laddered it through 3 retries to dead preview;
        // keep it playing (stall/error still guard it).
        if (previewRetryPending) return; // next attempt owns it
        if (!previewSurfaceValidNow()) return; // re-armed on create
        if (previewAudioOnlyPlaying()) return;
        if ((previewPlayer != null || previewMp != null)
                && previewItem != null
                && previewItem.key().equals(previewKey)
                && previewRendered && !previewReadyOnce) {
            // Rendered but never READY, ahead may be <2s
            // (early hang gate missed): bounded deadline
            // from the frame, material suspect path,
            // exactly 3. First frame must not cancel this
            // permanently (callbacks re-arm it).
            if (previewPlayer != null) {
                if (previewVideoSw)
                    previewAudioSuspect = true;
                else previewDecoderSuspect = true;
            }
            previewLastError = "preview picture rendered "
                    + "but playback never started "
                    + "(renderer hang)";
            previewFailed();
            return;
        }
        if ((previewPlayer != null || previewMp != null)
                && previewItem != null
                && previewItem.key().equals(previewKey)
                && !previewRendered) {
            // Ready but black: hardware decoder suspect, same
            // per-file software fallback as fullscreen.
            if (previewReadyOnce && previewPlayer != null)
                previewDecoderSuspect = true;
            // Timeout with bytes/tracks/decoder, second
            // time: material hang (fullscreen twin), not
            // form/UA rotation again.
            long aheadNow = -1;
            if (previewPlayer != null) try {
                aheadNow = Math.max(0,
                        previewPlayer.getBufferedPosition()
                        - previewPlayer.getCurrentPosition());
            } catch (Exception ignored) { }
            boolean materialTimeout = previewPlayer != null
                    && StartLogic.startTimeoutMaterial(
                            previewReadyOnce, previewRendered,
                            previewHasVideo(),
                            previewVideoDecoder.length() > 0
                                    || previewAudioDecoder
                                            .length() > 0,
                            Math.max(previewAttemptPeakAheadMs,
                                    aheadNow),
                            false, previewGenuineAudioOnly,
                            previewRetries);
            if (materialTimeout
                    && !StartLogic.actualVideoSw(
                            previewVideoDecoder, previewVideoSw))
                previewDecoderSuspect = true;
            previewLastError = previewReadyOnce
                    ? "preview black (ready, no picture)"
                    : materialTimeout
                    ? "preview timed out waiting for the "
                            + "stream (renderer hang)"
                    : "preview timed out waiting for the stream";
            previewFailed();
        }
    };

    /** Green preview frame: rendering-start counted it as
     *  picture and learned the form. Sample the surface;
     *  uniform green is no picture (same ladder as black
     *  preview, exact 3 retries), learning waits for the
     *  verdict. Inconclusive twice learns nothing. */
    private void schedulePreviewGreenCheck(String engineForLearn) {
        if (previewItem == null) return;
        if (previewGreenChecks >= 3) return; // unknown: no learn
        previewGreenChecks++;
        final String key = previewKey;
        final int mpGen = previewMpGen, plGen = previewPlayerGen;
        final int playGen = previewPlayGen;
        final int attempt = previewAttempt;
        // Earlier sample (400ms), one resample (1200ms):
        // green ladder starts sooner, verdict still guarded
        // by per-play gen + attempt on BOTH engines, so a
        // stale sample from a superseded attempt/channel
        // can never kill or teach the current play.
        ui.postDelayed(() -> {
            if (!key.equals(previewKey)
                    || mpGen != previewMpGen
                    || plGen != previewPlayerGen
                    || playGen != previewPlayGen
                    || attempt != previewAttempt) return;
            if (previewRetryPending || previewItem == null
                    || !previewSurfaceValidNow())
                return; // superseded/no surface: unknown, no learn
            Ui.sampleGreenFrame(previewSurface, ui, verdict -> {
                if (!key.equals(previewKey)
                        || mpGen != previewMpGen
                        || plGen != previewPlayerGen
                        || playGen != previewPlayGen
                        || attempt != previewAttempt) return;
                if (verdict == 1 && !previewRetryPending
                        && previewSurfaceValidNow()
                        && previewItem != null
                        && key.equals(previewItem.key())) {
                    previewRendered = false;
                    showPreviewStaleCover(); // green: no picture
                    previewRenderedAtMs = 0;
                    previewCarriedRendered = false;
                    if (previewZapPictureUnproven) {
                        previewZapPictureMs = -1;
                        previewZapPictureUnproven = false;
                    }
                    if (!previewPinProvenBeforeFrame
                            && previewPinnedFmt == previewFmt)
                        previewPinnedFmt = -1; // green: no picture
                    if (previewPlayer != null)
                        previewDecoderSuspect = true;
                    previewLastError =
                            "preview no picture (green curtains)";
                    ui.removeCallbacks(previewTimeout);
                    previewTimeoutDeadlineMs = 0;
                    previewFailed();
                } else if (verdict < 0
                        && previewGreenChecks < 3) {
                    schedulePreviewGreenCheck(engineForLearn);
                } else if (!previewRetryPending
                        && StartLogic.surfaceSampleProvesPicture(
                                previewRendered,
                                previewCarriedRendered)
                        && (verdict == 0
                            || (verdict < 0
                                && previewGreenChecks >= 3))) {
                    // Proven not-green = picture on this
                    // surface (return adopt re-proves here).
                    // Copy refused twice (hardware overlay /
                    // Android 5-7): learn as before, never
                    // block learning forever. Unknown twice
                    // after adopt restores the carried
                    // rendered flag and cancels the black
                    // timeout it was re-proving against.
                    if (verdict == 0) {
                        previewRendered = true;
                        if (previewRenderedAtMs == 0)
                            previewRenderedAtMs =
                                    System.currentTimeMillis();
                    } else if (previewCarriedRendered) {
                        previewRendered = true;
                        if (previewRenderedAtMs == 0)
                            previewRenderedAtMs =
                                    System.currentTimeMillis();
                        ui.removeCallbacks(previewTimeout);
                        previewTimeoutDeadlineMs = 0;
                    }
                    previewZapPictureUnproven = false;
                    // Curtains can develop after first real
                    // frame: second sample before learning.
                    if (verdict == 0
                            && previewGreenChecks < 3)
                        schedulePreviewGreenCheck(
                                engineForLearn);
                    else learnPreviewSuccess(engineForLearn);
                }
            });
        }, previewGreenChecks <= 1 ? 400
                : previewGreenChecks == 2 ? 2000 : 3000);
    }

    private void learnPreviewSuccess(String engineForLearn) {
        if (previewItem == null
                || !previewItem.key().equals(previewKey)) return;
        // Valid frame learns form/UA only; worked waits
        // for sustained healthy advancing proof.
        if (previewUaIdx >= 0)
            Learn.rememberUa(store, previewItem.key(),
                    Learn.hostOf(url0(previewItem)),
                    previewUaIdx);
        Learn.rememberSuccessFmt(store, previewItem.key(),
                previewItem.acctId, url0(previewItem),
                StartLogic.AUTO_FORMAT, previewFmt, true,
                allowedFormats(previewItem.acctId),
                engineForLearn);
    }

    private boolean previewEnabled() {
        return store.settingBool("live_preview", true);
    }

    private void resetPreviewZap(String key) {
        previewZapKey = key == null ? "" : key;
        previewZapOpenAtNano = System.nanoTime();
        previewZapPrepareAtNano = 0;
        previewZapWaitingMs = previewZapConnectMs = -1;
        previewZapReadyMs = previewZapPictureMs = -1;
        previewZapPictureUnproven = false;
    }

    private void seedPreviewZap(long[] zap, String key) {
        resetPreviewZap(key);
        if (zap != null && zap.length >= 5 && zap[4] > 0) {
            previewZapWaitingMs = zap[0];
            previewZapConnectMs = zap[1];
            previewZapReadyMs = zap[2];
            previewZapPictureMs = zap[3];
            previewZapOpenAtNano = zap[4];
        }
    }

    private void stampPreviewZapPrepare() {
        // Catalogue downloads pause while preview starts
        // (both engines stamp here), same as fullscreen.
        Learn.markStreamPreparing();
        previewZapPrepareAtNano = System.nanoTime();
        if (previewZapWaitingMs < 0
                && previewZapOpenAtNano > 0)
            previewZapWaitingMs = (previewZapPrepareAtNano
                    - previewZapOpenAtNano) / 1_000_000;
        previewZapConnectMs = -1;
    }

    private long previewZapElapsedMs() {
        return previewZapOpenAtNano <= 0 ? -1
                : (System.nanoTime() - previewZapOpenAtNano)
                        / 1_000_000;
    }

    private String previewZapLabel() {
        return StartLogic.zapLabel(previewZapWaitingMs,
                previewZapConnectMs, previewZapReadyMs,
                previewZapPictureMs, previewZapElapsedMs(),
                false);
    }

    /** Row that must show selection: the previewing (or
     *  scheduled/clicked) channel. Explicit applied fill,
     *  because mouse/touch click never sets AbsListView
     *  state_selected and focus may sit in categories. */
    private String appliedItemKey() {
        if (!previewKey.isEmpty()) return previewKey;
        if (!previewScheduledKey.isEmpty())
            return previewScheduledKey;
        return previewClickKey;
    }

    /** Repaint applied fill on visible rows only: no notify,
     *  no scroll/selection move, publish-skip safe. */
    private void refreshAppliedRows() {
        String key = appliedItemKey();
        for (android.widget.AbsListView lv
                : new android.widget.AbsListView[]{
                        itemList, itemGrid}) {
            if (lv == null) continue;
            for (int i = 0; i < lv.getChildCount(); i++) {
                View ch = lv.getChildAt(i);
                Object tag = ch == null ? null : ch.getTag();
                Item cur = tag instanceof ItemHolder
                        ? ((ItemHolder) tag).current
                        : tag instanceof GridHolder
                                ? ((GridHolder) tag).current
                                : null;
                if (cur != null) Ui.setApplied(ch,
                        !key.isEmpty() && key.equals(cur.key()));
            }
        }
    }

    /** Preview preparing/buffering/playing/retry-pending:
     *  existence alone is not alive (dead keeps its stopped
     *  instance), playing alone is not the whole truth
     *  (preparing/buffering/backoff must be kept, not
     *  restarted, when focus returns to the channel). */
    private boolean previewAlive() {
        if (previewRetryPending) return true;
        if (previewMp != null && previewMpLive) return true;
        try {
            return previewPlayer != null
                    && previewPlayer.getPlayerError() == null
                    && (previewPlayer.getPlaybackState()
                            == androidx.media3.common.Player
                                    .STATE_BUFFERING
                        || previewPlayer.getPlaybackState()
                            == androidx.media3.common.Player
                                    .STATE_READY
                        // IDLE = preparing, unless dead
                        // (budget exhausted).
                        || (previewPlayer.getPlaybackState()
                                == androidx.media3.common.Player
                                        .STATE_IDLE
                            && !previewReadyOnce
                            && (previewRetryForever()
                                || previewRetries
                                    < previewMaxReconnects())));
        } catch (Exception e) { return false; }
    }

    /** Preview surface actually usable now: callback flag,
     *  or the holder's surface itself (callback may not
     *  have fired yet for a just-attached surface). */
    private boolean previewSurfaceValidNow() {
        if (previewSurfaceDestroyed) return false;
        if (previewSurfaceValid) return true;
        try {
            android.view.Surface sf = previewSurface == null
                    ? null
                    : previewSurface.getHolder().getSurface();
            return sf != null && sf.isValid();
        } catch (Exception e) { return false; }
    }

    /** Worked-before live channel: preview retries every
     *  30s while it stays selected, no cap. */
    private boolean previewRetryForever() {
        // Worked proof only (never ready/rendered), and a
        // fatal identical-build stop ends forever retry.
        return previewItem != null
                && !StartLogic.fatalStops(
                        previewFatalExhausted, true)
                && StartLogic.playerTestRetryForever(
                        ptCfg(),
                        StartLogic.retryForever(true, false,
                                previewWorkedThisOpen
                                || Learn.workedBefore(store,
                                        previewItem.key())));
    }

    private boolean previewDeadExhausted() {
        return !previewRetryPending && !previewPlaying()
                && (previewFatalExhausted
                    || (!previewRetryForever()
                        && previewRetries
                                >= previewMaxReconnects()));
    }

    /** Stream-start yield is capped in Learn (prepare cap,
     *  first-frame tail). No clear API there: shrink a
     *  still-long yield to the tail on browse-away/stop/
     *  dead so background work is not parked for a stream
     *  that is no longer starting. Never extends. */
    private void shrinkStreamStartYield() {
        Learn.clearStreamStartYield();
    }

    private boolean streamStartYieldActive() {
        return System.currentTimeMillis()
                < Learn.streamStartYieldUntilMs();
    }

    /** Arm black/hung watchdog, remembering its deadline
     *  so a browse-away/back rearm keeps the REMAINING
     *  time instead of granting a fresh full timeout. */
    private void armPreviewTimeout() {
        armPreviewTimeoutMs(
                StartLogic.previewTimeoutMs(previewAttempt));
    }

    private void armPreviewTimeoutMs(long ms) {
        previewTimeoutDeadlineMs =
                System.currentTimeMillis() + ms;
        ui.removeCallbacks(previewTimeout);
        ui.postDelayed(previewTimeout, ms);
    }

    /** Rearm with elapsed carried (hand-back / failed
     *  launch): remaining of the full timeout, small
     *  grace floor, never more than full. */
    private void armPreviewTimeoutRemaining(long elapsedMs) {
        long full = StartLogic.previewTimeoutMs(previewAttempt);
        long remain = elapsedMs <= 0 ? full
                : Math.max(500, Math.min(full, full - elapsedMs));
        previewTimeoutDeadlineMs =
                System.currentTimeMillis() + remain;
        ui.removeCallbacks(previewTimeout);
        ui.postDelayed(previewTimeout, remain);
    }

    private Item wheelPendingItem;
    private final Runnable wheelPreviewCheck = new Runnable() {
        @Override public void run() {
        Item it = wheelPendingItem;
        if (it == null) return;
        if (wheelSettling()) {
            ui.postDelayed(this,
                    Math.max(30, 930 - (System.currentTimeMillis()
                            - lastWheelAt)));
            return;
        }
        wheelPendingItem = null;
        // Latest only, and only if unchanged: still Live,
        // still the selected row, still in the shown list.
        if (screen != SCR_HOME || tab != 0 || !previewEnabled())
            return;
        android.widget.AbsListView act = activeList();
        int sel = act == null ? -1
                : act.getSelectedItemPosition();
        boolean unchanged = sel >= 0 && sel < shown.size()
                && shown.get(sel).key().equals(it.key());
        if (!unchanged)
            for (Item x : shown)
                if (x.key().equals(it.key())) {
                    unchanged = sel < 0
                            || it.key().equals(previewKey)
                            || it.key().equals(previewScheduledKey);
                    break;
                }
        if (unchanged) schedulePreview(it);
        }
    };

    /** Stash the leaving channel's dead/retry identity
     *  under its own key. Called on browse-away schedule/
     *  start (A->B) and stopPreview(false): B starting
     *  must never clear A's retained budget/material. */
    private void stashRetainedPreview() {
        if (previewKey.isEmpty()
                || !StartLogic.retainPreviewState(
                        previewRetryPending,
                        previewDeadExhausted(),
                        previewFatalExhausted,
                        previewRetries)) return;
        RetainedPreview r = new RetainedPreview();
        r.dead = previewDeadExhausted();
        r.fatal = previewFatalExhausted;
        r.worked = previewWorkedThisOpen;
        r.retries = previewRetries;
        r.attempt = previewAttempt;
        r.fmt = previewFmt;
        r.uaIdx = previewUaIdx;
        r.uaRotations = previewUaRotations;
        r.comboStart = previewComboStartFmt;
        r.comboAlt = previewComboAltFmt;
        int mask = 0;
        for (int k = 0; k < previewFmtTried.length; k++)
            if (previewFmtTried[k]) mask |= 1 << k;
        r.fmtMask = mask;
        r.videoSw = previewVideoSw;
        r.audioFlip = previewAudioFlip;
        r.tunnelingOff = previewTunnelingOff;
        r.passthroughOff = previewPassthroughOff;
        r.forceStereo = previewForceStereo;
        r.formBad = previewFormBad;
        r.safePlayer = previewSafePlayer;
        r.safeDone = previewSafeDone;
        r.frozenFormDone = previewFrozenFormDone;
        r.builtinFrozenStepDone =
                previewBuiltinFrozenStepDone;
        r.pinnedFmt = previewPinnedFmt;
        r.bundledAudioFlip = previewBundledAudioFlip;
        r.audioFlipBackDone = previewAudioFlipBackDone;
        r.mpegFlipDone = previewMpegFlipDone;
        r.safeSameAudioDone = previewSafeSameAudioDone;
        r.dropEvidence = previewDropEvidence;
        r.dropInfoTotal = previewDroppedTotal;
        r.dropBurstAgeMs = previewLastDropBurstAtMs > 0
                ? StartLogic.clockAgeMs(
                        System.currentTimeMillis(),
                        previewLastDropBurstAtMs) : -1;
        r.dropAttemptAgeMs = StartLogic.clockAgeMs(
                System.currentTimeMillis(),
                previewAttemptStartedAtMs);
        r.dropLadderDone = previewDropLadderDone;
        r.swDropSuspect = previewSwDropSuspect;
        r.dropWindow = previewDropWindow.snapshot(
                System.currentTimeMillis());
        r.engineOverride =
                previewKey.equals(previewEngineOverrideKey)
                        ? previewEngineOverride : "";
        // Freeze the remainder: time browsed/backgrounded
        // away must not consume the exact wait.
        r.retryRemainingMs = previewRetryPending
                ? StartLogic.remainingRetryMs(
                        previewRetryDeadlineMs,
                        System.currentTimeMillis()) : 0;
        retainedPreviews.put(previewKey, r);
        // Bounded: oldest retained identity drops first.
        while (retainedPreviews.size() > 8) {
            java.util.Iterator<String> it =
                    retainedPreviews.keySet().iterator();
            String eldest = it.next();
            if (eldest.equals(previewKey)) break;
            it.remove();
        }
    }

    /** Load one key's retained snapshot into the mirror. */
    private boolean loadRetainedPreview(String key) {
        RetainedPreview r = key == null ? null
                : retainedPreviews.get(key);
        if (r == null) return false;
        retainedPreviewKey = key;
        retainedPreviewDead = r.dead;
        retainedPreviewFatal = r.fatal;
        retainedPreviewWorked = r.worked;
        retainedPreviewRetries = r.retries;
        retainedPreviewAttempt = r.attempt;
        retainedPreviewFmt = r.fmt;
        retainedPreviewUaIdx = r.uaIdx;
        retainedPreviewUaRotations = r.uaRotations;
        retainedPreviewComboStart = r.comboStart;
        retainedPreviewComboAlt = r.comboAlt;
        retainedPreviewFmtMask = r.fmtMask;
        retainedPreviewVideoSw = r.videoSw;
        retainedPreviewAudioFlip = r.audioFlip;
        retainedPreviewTunnelingOff = r.tunnelingOff;
        retainedPreviewPassthroughOff = r.passthroughOff;
        retainedPreviewForceStereo = r.forceStereo;
        retainedPreviewFormBad = r.formBad;
        retainedPreviewSafePlayer = r.safePlayer;
        retainedPreviewSafeDone = r.safeDone;
        retainedPreviewFrozenFormDone = r.frozenFormDone;
        retainedPreviewBuiltinFrozenStepDone =
                r.builtinFrozenStepDone;
        retainedPreviewPinnedFmt = r.pinnedFmt;
        retainedPreviewBundledAudioFlip =
                r.bundledAudioFlip;
        retainedPreviewAudioFlipBackDone =
                r.audioFlipBackDone;
        retainedPreviewMpegFlipDone = r.mpegFlipDone;
        retainedPreviewSafeSameAudioDone =
                r.safeSameAudioDone;
        retainedPreviewDropEvidence = r.dropEvidence;
        retainedPreviewDropInfoTotal = r.dropInfoTotal;
        retainedPreviewDropBurstAgeMs = r.dropBurstAgeMs;
        retainedPreviewDropAttemptAgeMs =
                r.dropAttemptAgeMs;
        retainedPreviewDropLadderDone = r.dropLadderDone;
        retainedPreviewSwDropSuspect = r.swDropSuspect;
        retainedPreviewDropWindow = r.dropWindow == null
                ? null : r.dropWindow.clone();
        retainedPreviewEngineOverride = r.engineOverride;
        retainedPreviewRetryRemainingMs =
                Math.max(0, r.retryRemainingMs);
        return true;
    }

    /** Clear the mirror's key (restored = now current). */
    private void clearRetainedPreview() {
        if (!retainedPreviewKey.isEmpty())
            retainedPreviews.remove(retainedPreviewKey);
        retainedPreviewKey = "";
        retainedPreviewDead = false;
        retainedPreviewFatal = false;
        retainedPreviewFrozenFormDone = false;
        retainedPreviewBuiltinFrozenStepDone = 0;
        retainedPreviewPinnedFmt = -1;
        retainedPreviewMpegFlipDone = false;
        retainedPreviewSafeSameAudioDone = false;
        retainedPreviewRetryRemainingMs = 0;
        previewRestoreRetained = false;
    }

    /** Explicit press/open clears that key only; other
     *  retained channels keep their identity. */
    private void clearRetainedPreview(String key) {
        if (key != null) retainedPreviews.remove(key);
        if (key != null && key.equals(retainedPreviewKey)) {
            retainedPreviewKey = "";
            retainedPreviewDead = false;
            retainedPreviewFatal = false;
            retainedPreviewFrozenFormDone = false;
        retainedPreviewBuiltinFrozenStepDone = 0;
            retainedPreviewPinnedFmt = -1;
            retainedPreviewMpegFlipDone = false;
            retainedPreviewSafeSameAudioDone = false;
            retainedPreviewRetryRemainingMs = 0;
            previewRestoreRetained = false;
        }
    }

    /** Restore stashed incident state (budget + next-step
     *  material) for a browse-away return. */
    private void applyRetainedPreview() {
        previewWorkedThisOpen = retainedPreviewWorked
                || Learn.workedBefore(store, retainedPreviewKey);
        previewFatalExhausted = retainedPreviewFatal;
        previewRetries = retainedPreviewRetries;
        previewAttempt = retainedPreviewAttempt;
        previewFmt = retainedPreviewFmt;
        previewUaIdx = retainedPreviewUaIdx;
        previewUaRotations = retainedPreviewUaRotations;
        previewComboStartFmt = retainedPreviewComboStart;
        previewComboAltFmt = retainedPreviewComboAlt;
        for (int k = 0; k < previewFmtTried.length; k++)
            previewFmtTried[k] =
                    (retainedPreviewFmtMask & (1 << k)) != 0;
        previewVideoSw = retainedPreviewVideoSw;
        previewAudioFlip = retainedPreviewAudioFlip;
        previewMpegFlipDone =
                retainedPreviewMpegFlipDone;
        previewSafeSameAudioDone =
                retainedPreviewSafeSameAudioDone;
        previewTunnelingOff = retainedPreviewTunnelingOff;
        previewPassthroughOff = retainedPreviewPassthroughOff;
        previewForceStereo = retainedPreviewForceStereo;
        previewFormBad = retainedPreviewFormBad;
        previewSafePlayer = retainedPreviewSafePlayer;
        previewSafeDone = retainedPreviewSafeDone;
        previewFrozenFormDone =
                retainedPreviewFrozenFormDone;
        previewBuiltinFrozenStepDone =
                retainedPreviewBuiltinFrozenStepDone;
        previewPinnedFmt = retainedPreviewPinnedFmt;
        seedPreviewDropState(
                retainedPreviewDropEvidence,
                retainedPreviewDropInfoTotal,
                retainedPreviewDropBurstAgeMs,
                retainedPreviewDropLadderDone, false,
                retainedPreviewSwDropSuspect,
                retainedPreviewDropAttemptAgeMs,
                retainedPreviewDropWindow,
                retainedPreviewBundledAudioFlip,
                retainedPreviewAudioFlipBackDone);
        if (!retainedPreviewEngineOverride.isEmpty()) {
            previewEngineOverrideKey = retainedPreviewKey;
            previewEngineOverride =
                    retainedPreviewEngineOverride;
        }
    }

    private void schedulePreview(Item it) {
        if (!previewEnabled() || screen != SCR_HOME || tab != 0
                || it == null || it.kind != 0) return;
        // Return echo guard: focus/notify/layout after Back
        // re-fires selection for the OLD row and switched
        // the continued preview back to it. Only genuine
        // user input after the return may move preview.
        if (!it.key().equals(returnedPreviewKey)
                && returnedPreviewAt > 0
                && userInputAt <= returnedPreviewAt
                && System.currentTimeMillis()
                        - returnedPreviewAt < 3000
                && previewKey.equals(returnedPreviewKey)
                && previewAlive()) return;
        if (wheelSettling()) {
            // Wheel = look: suppress now, but do not drop
            // it. Latest item only; wheelPreviewCheck
            // schedules it after the window if unchanged.
            wheelPendingItem = it;
            ui.removeCallbacks(wheelPreviewCheck);
            ui.postDelayed(wheelPreviewCheck,
                    Math.max(30, 930 - (System.currentTimeMillis()
                            - lastWheelAt)));
            return;
        }
        wheelPendingItem = null;
        ui.removeCallbacks(wheelPreviewCheck);
        // Leaving A for B: stash A's dead/retry identity
        // under A's key first (schedule/start used to
        // bypass the stopPreview(false)-only stash, and
        // B's fresh start then cleared retained A).
        if (!it.key().equals(previewKey)) {
            stashRetainedPreview();
            // Moving away cancels A's pending retry NOW:
            // gen not incremented let A's timer fire
            // during B's debounce and restart A (or clear
            // B's guard). A's identity is stashed above
            // with its full remaining deadline.
            if (previewRetryPending) {
                previewRetryGen++;
                previewRetryPending = false;
                previewRetryDeadlineMs = 0;
            }
        }
        if (it.key().equals(previewKey)) {
            // Back on the previewing channel: cancel any
            // pending preview of another channel (browsed
            // away and back inside the debounce used to
            // switch preview under this selection).
            ui.removeCallbacks(previewStart);
            previewScheduledKey = "";
            previewItem = it;
            refreshAppliedRows();
            if (previewAlive()) {
                // Current again: any older retained snapshot
                // of this key is stale, never restore it
                // over the live attempt later.
                clearRetainedPreview(it.key());
                // Preparing/buffering/retry-pending counts,
                // not only playing: keep this attempt, rearm
                // watchdogs browse-away killed/consumed, and
                // restart only if far behind live.
                Posters.setPlaybackPaused(true);
                if (previewRetryPending && previewTitle != null)
                    previewTitle.setText(it.name + "  \u00b7  "
                            + StartLogic.retryStatus(false,
                                    previewRetries,
                                    previewRetryForever(),
                                    previewMaxReconnects())
                                    .toLowerCase(
                                            java.util.Locale.US));
                rearmPreviewWatchdogs();
                // Return echo must not restart the continued
                // preview for behind-live (HLS offset alone
                // can exceed the line on a healthy stream).
                boolean returnEcho = it.key()
                        .equals(returnedPreviewKey)
                        && userInputAt <= returnedPreviewAt;
                if (!returnEcho && previewStaleBehind())
                    startPreview(it);
                return;
            }
            if (previewDeadExhausted()) {
                // Failed after five tries: focus/hover return
                // must NOT restart it (retry storm on every
                // browse past). A press restarts (press
                // logic), fullscreen still opens on OK.
                Posters.setPlaybackPaused(false);
                shrinkStreamStartYield();
                return;
            }
            // Same key, not alive, budget left (stopped
            // instance): fall through and schedule afresh.
        }
        // Browse-away retained identity: dead stays dead
        // on hover return (no retry storm), retry-pending
        // resumes with its budget/material, not fresh.
        long restoreDelayMs = StartLogic.PREVIEW_DELAY_MS;
        if (loadRetainedPreview(it.key())) {
            applyRetainedPreview();
            if (retainedPreviewDead) {
                previewItem = it;
                previewKey = it.key();
                previewReady = false;
                previewReadyOnce = false;
                previewRendered = false;
                previewRenderedAtMs = 0;
                updatePreviewColumn();
                if (previewTitle != null) previewTitle.setText(
                        it.name + "  \u00b7  preview failed"
                        + "  \u00b7  press to retry");
                updatePreviewChip();
                refreshAppliedRows();
                Posters.setPlaybackPaused(false);
                shrinkStreamStartYield();
                return;
            }
            previewRestoreRetained = true;
            // Full remaining backoff, no 10s cap.
            restoreDelayMs = StartLogic.restoreRetryDelayMs(
                    retainedPreviewRetryRemainingMs,
                    restoreDelayMs);
        }
        previewItem = it;
        if (previewRestoreRetained && previewRetries > 0
                && previewTitle != null)
            previewTitle.setText(it.name + "  \u00b7  "
                    + StartLogic.retryStatus(false,
                            previewRetries,
                            previewRetryForever(),
                                    previewMaxReconnects())
                            .toLowerCase(
                                    java.util.Locale.US));
        if (!it.key().equals(previewScheduledKey)
                && !it.key().equals(previewZapKey))
            resetPreviewZap(it.key()); // waiting incl. settle
        previewScheduledKey = it.key();
        // Stream-start yield + poster pause from schedule,
        // not only from prepare: catalogue/posters must
        // not compete during the settle + connect window.
        Learn.markStreamPreparing();
        Posters.setPlaybackPaused(true);
        Ui.prefetchDns(url0(it)); // DNS only, no connection
        refreshAppliedRows();
        ui.removeCallbacks(previewStart);
        ui.postDelayed(previewStart, restoreDelayMs); // warm focused channel fast, still anti zap-storm
    }

    private void clearPreviewDropEvidence() {
        previewDropEvidence = 0;
        previewDropWindow.clear();
        previewLastDropBurstAtMs = 0;
        previewDropLadderDone = false;
        previewDropPending = false;
        previewSwDropSuspect = false;
    }

    private long previewMsSinceSignificantDrop(long now) {
        return previewLastDropBurstAtMs > 0
                ? now - previewLastDropBurstAtMs
                : Long.MAX_VALUE / 2;
    }

    /** Seed carried evidence at preview's clock (twin of
     *  fullscreen seedDropState): totals/burst age/ladder/
     *  window/attempt age preserved, surface grace now. */
    private void seedPreviewDropState(long evidence,
            long infoTotal, long burstAgeMs,
            boolean ladderDone, boolean pending,
            boolean swSuspect, long attemptAgeMs,
            long[] window, boolean bundledFlip,
            boolean flipBackDone) {
        long now = System.currentTimeMillis();
        previewDropEvidence = Math.max(0, evidence);
        previewDroppedTotal = Math.max(0, infoTotal);
        previewLastDropBurstAtMs = burstAgeMs < 0 ? 0
                : StartLogic.reseededClockMs(now, burstAgeMs);
        previewDropLadderDone = ladderDone;
        previewDropPending = pending;
        previewSwDropSuspect = swSuspect;
        previewAttemptStartedAtMs =
                StartLogic.reseededClockMs(now, attemptAgeMs);
        previewDropWindow.restore(now, window);
        previewBundledAudioFlip = bundledFlip;
        previewAudioFlipBackDone = flipBackDone;
        previewDropGraceAtMs = now;
        previewDropSeeded = true;
    }

    /** Fire a claimed preview dropped ladder delayed by
     *  carry/surface, identity-guarded by key. */
    private void refirePreviewDropLadder(String key) {
        if (!previewDropPending || previewRetryPending
                || previewItem == null
                || !key.equals(previewKey)
                || !key.equals(previewItem.key())) return;
        previewDropPending = false;
        previewLastError = "preview decoder cannot "
                + "keep up (dropped " + previewDropEvidence
                + " frames; renderer hang)";
        previewFailed();
    }

    /** Cache the audio-only suspect for a preview item:
     *  category label from the label map (item.cat is
     *  an id). No selection-label fallback: a Favourites radio
     *  previewed while an HD category sits selected behind
     *  it is not an HD channel. Name-only when unknown. */
    private void cachePreviewSuspect(Item it) {
        cachePreviewSuspect(it, it == null ? "" : url0(it));
    }
    private void cachePreviewSuspect(Item it, String raw) {
        // Full label map, not shownCats: a category search
        // filters shownCats, and the item's own HD/radio
        // category vanished from the suspect with it.
        String cat = catLabelFor(it, catLabelMap(), "");
        previewAudioOnlySuspect = it != null
                && StartLogic.builtInAudioOnlyNoPicture(true,
                        false, true, it.kind, it.name, cat,
                        StartLogic.addressExt(raw));
        previewGenuineAudioOnly = it != null
                && StartLogic.genuineAudioOnly(false,
                        it.kind, it.name, cat,
                        StartLogic.addressExt(raw));
    }

    /** Ready, no picture, no video track, not suspect:
     *  genuine audio-only (radio) preview. Exempt from the
     *  black timeout, but stall/healthy rules must still
     *  see it: previewStalled and the healthy-budget reset
     *  both required a rendered frame, so a frozen radio
     *  preview held its connection forever and a healthy
     *  one never earned a fresh budget or learned form/UA. */
    private boolean previewAudioOnlyPlaying() {
        return previewReadyOnce && !previewRendered
                && !previewAudioOnlySuspect
                && !previewHasVideo();
    }

    /** Preview actually has a video track/size (either
     *  engine): ready + none + not suspect = genuine
     *  audio-only (radio), never a black-picture failure. */
    private boolean previewHasVideo() {
        if (previewVideoW > 0) return true;
        if (previewMp != null)
            return Ui.builtInHasVideoTrack(previewMp);
        if (previewPlayer != null) try {
            for (androidx.media3.common.Tracks.Group g
                    : previewPlayer.getCurrentTracks().getGroups())
                if (g.getType() == androidx.media3.common.C
                        .TRACK_TYPE_VIDEO) return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** Stall + black-timeout watchdogs, rearmed when a
     *  browse-away/back left them dead/consumed. Radio
     *  stays exempt: timeout checks audio-only at fire. */
    private void rearmPreviewWatchdogs() {
        ui.removeCallbacks(previewStallCheck);
        updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
        if (!previewRendered || !previewReadyOnce) {
            // Remaining deadline, not a fresh full timeout:
            // browse-away/back must not keep granting a
            // hung preview another whole window.
            long now = System.currentTimeMillis();
            if (previewTimeoutDeadlineMs > now)
                armPreviewTimeoutRemaining(
                        StartLogic.previewTimeoutMs(previewAttempt)
                        - (previewTimeoutDeadlineMs - now));
            else if (previewTimeoutDeadlineMs > 0)
                armPreviewTimeoutRemaining(
                        StartLogic.previewTimeoutMs(previewAttempt));
            else armPreviewTimeout();
        }
    }

    private void showPreviewStaleCover() {
        if (previewStaleCover == null) return;
        previewStaleCover.setVisibility(
                StartLogic.staleFrameCover(true,
                        previewRendered,
                        previewGenuineAudioOnly, false)
                        ? View.VISIBLE : View.GONE);
    }

    private void hidePreviewStaleCover() {
        if (previewStaleCover != null)
            previewStaleCover.setVisibility(View.GONE);
    }

    private void startPreview(Item it) {
        if (!previewEnabled() || screen != SCR_HOME || tab != 0
                || previewBox == null) return;
        // Fullscreen IJK destroy still running off the
        // main thread (Back): preview waits (capped) rather
        // than opening a second connection/decoder beside
        // it, and the catalogue draw never blocks on it.
        if (AltPlayer.releaseBlocksStart()) {
            previewScheduledKey = it.key();
            ui.removeCallbacks(previewStart);
            ui.postDelayed(previewStart, 200);
            return;
        }
        // Compute raw address + allowed formats ONCE and
        // pass through (url0/allowedFormats each re-walked
        // account/DB state several times per start).
        final String raw0 = url0(it);
        final String allowed0 = allowedFormats(it.acctId);
        Learn.markStreamPreparing();
        Posters.setPlaybackPaused(true);
        Ui.prefetchDns(raw0);
        // Audible preview claims audio focus like
        // fullscreen; muted preview claims nothing
        // and ducks nothing.
        if (!previewMutedEffective())
            Ui.requestAudioFocus(this);
        // Direct start of B (no schedule) stashes leaving
        // A the same way, and restores B's own retained
        // identity (explicit press cleared it beforehand,
        // so a manual fresh budget is never overridden).
        if (!it.key().equals(previewKey))
            stashRetainedPreview();
        boolean restoreRetained = (previewRestoreRetained
                || !it.key().equals(previewKey))
                && loadRetainedPreview(it.key());
        previewRestoreRetained = false;
        if (restoreRetained) applyRetainedPreview();
        // Dead preview re-selected (hover/focus back on it):
        // v0.9.133 stops the dead player, so this restart
        // is a manual fresh attempt; keeping the exhausted
        // budget killed it again on the first error with
        // zero retries. Retry runnables use playPreviewUrl
        // directly and never reach here.
        if (!restoreRetained
                && (!it.key().equals(previewKey)
                || previewDeadExhausted())) {
            if (!it.key().equals(previewZapKey))
                resetPreviewZap(it.key());
            previewLastLiveEdgeAtMs = 0; // cooldown per channel
            previewWorkedThisOpen =
                    Learn.workedBefore(store, it.key());
            previewFatalExhausted = false;
            previewRetries = 0;
            previewUaIdx = initialPreviewUa(it, raw0);
            previewUaRotations = 0;
            previewComboStartFmt = previewComboAltFmt = -1;
            previewHealthySince = 0;
            previewDroppedTotal = 0;
            clearPreviewDropEvidence();
            previewBundledAudioFlip = false;
            previewAudioFlipBackDone = false;
            previewMpegFlipDone = false;
            previewSafeSameAudioDone = false;
            previewDropSeeded = false;
            previewAttempt = 0;
            previewHttpCode = 0;
            previewEngine = "";
            // Fresh channel: Apply-to-all player if Ahmed set
            // one, else Live default. A runtime change on the
            // previous channel does not carry.
            if (!it.key().equals(previewEngineOverrideKey)) {
                previewEngineOverrideKey = "";
                previewEngineOverride = "";
            }
            previewVideoSw = StartLogic.videoSwFor(
                    store.setting("video_decoder", "Auto"),
                    Learn.learnedVideoSw(store, it.key()));
            for (int k = 0; k < previewFmtTried.length; k++)
                previewFmtTried[k] = false;
            previewDecoderSuspect = false;
            previewAudioSuspect = false;
            previewAudioTrackSuspect = false;
            // Learned hang material starts first, like
            // fullscreen/resetPreviewMaterialDefaults:
            // fresh preview re-hung the flip+safe ladder
            // on every browse past a proven channel.
            previewAudioFlip = Learn.learnedFfmpeg(
                    store, it.key())
                    && !StartLogic.swAudioFor(false,
                            store.setting("decoder",
                                    StartLogic.DECODER_AUTO));
            previewTunnelingOff = false;
            previewPassthroughOff = false;
            previewForceStereo = false;
            previewManifestMalformed = false;
            previewContainerBad = false;
            previewFormBad = false;
            previewSafePlayer = Learn.learnedSafe(
                    store, it.key());
            previewSafeDone = previewSafePlayer;
            // Learned safe clock is proven material:
            // preserve it, never force FFmpeg on
            // retained MPEG mime.
            previewSafeSameAudioDone = previewSafePlayer;
            previewPinnedFmt = -1; // fresh incident
            if (previewSafePlayer) {
                previewTunnelingOff = true;
                previewPassthroughOff = true;
            }
            previewFrozenFormDone = false;
            previewBuiltinFrozenStepDone = 0;
            previewUnsupportedFlipDone = false;
            previewReady = false;
            previewReadyOnce = false;
            previewRenderedAtMs = 0;
            previewCarriedRendered = false;
            // Other keys' retained identity survives B's
            // fresh start; only B's own (not restored here)
            // is superseded by this fresh attempt.
            clearRetainedPreview(it.key());
            // Player test initial material over learned.
            applyPreviewTestInitialMaterial();
        }
        previewItem = it;
        previewKey = it.key();
        cachePreviewSuspect(it, raw0);
        previewScheduledKey = "";
        refreshAppliedRows();
        // Same learned form fullscreen would start with (0/1/2);
        // the list-type setting itself is applied in playPreviewUrl.
        String lf = StartLogic.AUTO_FORMAT;
        // Test form is server-filtered like Auto: a
        // stored pick this server does not declare
        // (picked in Settings for another server) falls
        // back to Auto here, never invents the form.
        String testExt = StartLogic.playerTestFormatExt(
                ptCfg());
        String allowed = allowed0;
        boolean testApplied = false;
        String[] srcOut = new String[1];
        if (!restoreRetained) {
            previewFmt = Learn.initialFmtAndSource(store,
                    it.key(), it.acctId, raw0, lf, true,
                    allowed, srcOut);
            // Test initial form over learned; old defaults
            // start on the first form, learned ignored.
            if (!testExt.isEmpty()) {
                int k = StartLogic.fmtForExt(lf, testExt,
                        true, allowed);
                if (k >= 0) {
                    previewFmt = k;
                    testApplied = true;
                } else if (StartLogic
                        .playerTestIgnoreLearnedMaterial(
                                ptCfg()))
                    previewFmt = 0;
            } else if (StartLogic
                    .playerTestIgnoreLearnedMaterial(
                            ptCfg()))
                previewFmt = 0;
        }
        previewDetectedExt = StartLogic.actualFormExt(raw0,
                lf, previewFmt, true, allowed);
        previewDetectedSource = restoreRetained ? "address"
                : testApplied ? "test"
                : StartLogic.directUnrewritten(
                        raw0, lf, previewFmt, true, allowed)
                        ? "address" : srcOut[0];
        if (restoreRetained) clearRetainedPreview();
        // A manual/zap start supersedes a pending counted
        // retry: its timer restarting the same channel was
        // an extra uncounted attempt, and pending=true
        // swallowed the new channel's first failure.
        previewRetryGen++;
        previewRetryPending = false;
        previewRetryDeadlineMs = 0;
        updatePreviewColumn();
        if (previewTitle != null)
            previewTitle.setText(restoreRetained
                    && previewRetries > 0
                    ? it.name + "  \u00b7  "
                            + StartLogic.retryStatus(false,
                                    previewRetries,
                                    previewRetryForever(),
                                    previewMaxReconnects())
                                    .toLowerCase(
                                            java.util.Locale.US)
                    : it.name + "  \u00b7  preview"
                    + (previewMutedEffective()
                            ? " (muted)" : "")
                    + "  ·  OK / click again for fullscreen");
        playPreviewUrl(it, raw0, allowed0);
    }

    /** Healthy-reset frame proof (preview twin of
     *  fullscreen): recent frame stamp, or Built-in /
     *  tunneling exemption -- but never on advancing
     *  audio alone while ahead/window evidence is
     *  absurd. Sane-ahead Built-in/tunneling frozen
     *  remains uncovered (no safe frame proof there). */
    private boolean previewFrameProof(long now, long pos) {
        if (previewLastFrameAtMs > 0
                && now - previewLastFrameAtMs < 5000)
            return true;
        boolean tunneling = Learn.tunnelingSetting(store)
                && !previewTunnelingOff
                && !previewSwAudio && !previewVideoSw;
        if (previewPlayer != null && !tunneling)
            return previewLastFrameAtMs == 0;
        long aheadMs = -1, durMs = 0;
        try {
            if (previewPlayer != null)
                aheadMs = Math.max(0,
                        previewPlayer.getBufferedPosition()
                        - previewPlayer.getCurrentPosition());
            else if (previewMp != null && previewMpPrepared)
                durMs = previewMp.getDuration();
        } catch (Exception ignored) { }
        boolean hashOk = previewPlayer != null
                || previewMpHash == 0
                || previewMpHash == previewMpHashFired
                || previewMpHashSamples < 2
                || now - previewMpHashSinceMs < 4000;
        return hashOk && !StartLogic.absurdAheadMs(aheadMs)
                && !StartLogic.builtinAbsurdWindowMs(
                        durMs, pos, true);
    }

    /** Frame stamps for frozen-preview detection. Single
     *  listener slot: installing replaces the fullscreen
     *  listener (which writes a dead activity's field)
     *  and is idempotent on every reuse path. */
    private void installPreviewFrameListener(
            androidx.media3.exoplayer.ExoPlayer pl) {
        if (pl == null) return;
        final int gen = previewPlayerGen;
        final int playGen = previewPlayGen;
        final String key = previewKey;
        final androidx.media3.exoplayer.ExoPlayer owner = pl;
        try {
            pl.setVideoFrameMetadataListener(
                    (ptsUs, releaseNs, format, mediaFormat) -> {
                        if (!StartLogic.dropCallbackCurrent(
                                gen, previewPlayerGen,
                                playGen, previewPlayGen,
                                key, previewKey,
                                owner == previewPlayer))
                            return;
                        long now = System.currentTimeMillis();
                        if (now - previewLastFrameAtMs >= 200)
                            previewLastFrameAtMs = now;
                    });
        } catch (Throwable ignored) { }
    }

    /** Reused preview player (hand-back restart, retry,
     *  dead press): its listener may be gen-inert from
     *  the fullscreen hand-over, or the frame slot may
     *  hold fullscreen's listener. Full listener only
     *  when owner/generation moved (never accumulate on
     *  ordinary retries); frame slot always ours. */
    private void ensurePreviewListener(
            androidx.media3.exoplayer.ExoPlayer pl) {
        if (pl == null) return;
        // Identity moved (zap/retry/hand-back): fresh
        // listener, old removed + gen-inert. Same identity
        // keeps the one listener (no accumulation).
        if (previewListenerPlayer != pl
                || previewListenerGen != previewPlayerGen
                || !previewKey.equals(previewListenerKey)
                || previewListenerPlayGen != previewPlayGen)
            addPreviewListener(pl);
        else installPreviewFrameListener(pl);
    }

    /** Preview listener with a fresh generation: the previous
     *  generation (handed to fullscreen) stays inert forever. */
    private void addPreviewListener(
            androidx.media3.exoplayer.ExoPlayer pl) {
        if (previewListenerPlayer != null) {
            try {
                if (previewAnalyticsListener != null)
                    previewListenerPlayer
                            .removeAnalyticsListener(
                                    previewAnalyticsListener);
                if (previewStateListener != null)
                    previewListenerPlayer.removeListener(
                            previewStateListener);
            } catch (Exception ignored) { }
        }
        final int gen = ++previewPlayerGen;
        final int playGen = previewPlayGen;
        final String key = previewKey;
        final androidx.media3.exoplayer.ExoPlayer owner = pl;
        previewListenerPlayer = pl;
        previewListenerGen = gen;
        previewListenerKey = key;
        previewListenerPlayGen = playGen;
        installPreviewFrameListener(pl);
        previewAnalyticsListener =
                new androidx.media3.exoplayer.analytics
                        .AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(
                    EventTime t, String name, long a, long b) {
                if (StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)) {
                    previewVideoDecoder = name;
                    previewDecoderKey = key;
                }
            }
            @Override public void onAudioDecoderInitialized(
                    EventTime t, String name, long a, long b) {
                if (StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)) {
                    previewAudioDecoder = name;
                    previewDecoderKey = key;
                }
            }
            @Override public void onDroppedVideoFrames(
                    EventTime t, int droppedFrames,
                    long elapsedMs) {
                if (!StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        || previewRetryPending) return;
                previewDroppedTotal += droppedFrames;
                long now = System.currentTimeMillis();
                long aheadMs = -1;
                float speedNow = 1f;
                try {
                    if (previewPlayer != null) {
                        aheadMs = Math.max(0,
                            previewPlayer.getBufferedPosition()
                            - previewPlayer.getCurrentPosition());
                        speedNow = previewPlayer
                                .getPlaybackParameters().speed;
                    }
                } catch (Exception ignored) { }
                long graceAt = Math.max(previewDropGraceAtMs,
                        Math.max(previewReadyAtMs,
                                previewRenderedAtMs));
                boolean eligible = previewPlayer != null
                        && StartLogic.dropEvidenceEligible(
                                previewReadyOnce,
                                previewRendered,
                                previewSurfaceValidNow(),
                                previewPlayer.getPlayWhenReady(),
                                false, false,
                                previewRetryPending, false,
                                screen == SCR_HOME && tab == 0,
                                Learn.ENGINE_MEDIA3.equals(
                                        previewEngine),
                                false,
                                previewGenuineAudioOnly,
                                speedNow, aheadMs,
                                graceAt > 0 ? now - graceAt
                                        : Long.MAX_VALUE / 2,
                                elapsedMs, droppedFrames,
                                previewDropGraceAtMs > 0
                                        ? now
                                          - previewDropGraceAtMs
                                        : Long.MAX_VALUE / 2);
                if (!eligible) return;
                previewDropEvidence += droppedFrames;
                previewDropWindow.add(now, droppedFrames);
                if (droppedFrames >= 10)
                    previewLastDropBurstAtMs = now;
                // Decoder cannot keep up, preview twin of
                // fullscreen: HW -> SW suspect; SW -> flip
                // back + unlearn in previewFailed. Explicit
                // picks untouched, rolling window catches
                // the sustained drip / residual burst.
                if (previewDropLadderDone
                        || !StartLogic.decoderCannotKeepUp(
                                droppedFrames, elapsedMs,
                                previewDropEvidence,
                                previewAttemptStartedAtMs > 0
                                        ? now
                                          - previewAttemptStartedAtMs
                                        : -1,
                                previewDropWindow.count(
                                        now, 30000),
                                previewDropWindow.count(
                                        now, 60000)))
                    return;
                previewDropLadderDone = true;
                previewDropPending = true;
                if (StartLogic.actualVideoSw(
                        previewVideoDecoder, previewVideoSw))
                    previewSwDropSuspect = true;
                else previewDecoderSuspect = true;
                refirePreviewDropLadder(key);
            }
        };
        pl.addAnalyticsListener(previewAnalyticsListener);
        previewStateListener =
                new androidx.media3.common.Player.Listener() {
            @Override public void onRenderedFirstFrame() {
                if (StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        && !previewRetryPending) {
                    if (!previewRendered) {
                        previewPinProvenBeforeFrame =
                                StartLogic.formPinned(
                                        previewPinnedFmt,
                                        previewFmt);
                        previewPinnedFmt = previewFmt;
                    }
                    previewRendered = true;
                    hidePreviewStaleCover();
                    if (previewRenderedAtMs == 0)
                        previewRenderedAtMs =
                                System.currentTimeMillis();
                    previewLastFrameAtMs =
                            System.currentTimeMillis();
                    Learn.markStreamFirstFrame(); // yield tail
                    if (previewZapPictureMs < 0) {
                        previewZapPictureMs =
                                previewZapElapsedMs();
                        previewZapPictureUnproven = true;
                    }
                    if (previewPlayer != null)
                        stampPreviewAnchor(
                                previewPlayer.getCurrentPosition());
                    // No retry-budget reset on first frame:
                    // sustained advancing resets it (watchdog).
                    int attemptForTimeout = previewAttempt;
                    previewAttempt = 1;
                    if (previewReadyOnce) {
                        ui.removeCallbacks(previewTimeout);
                        previewTimeoutDeadlineMs = 0;
                    } else armPreviewTimeoutMs(StartLogic
                            .previewTimeoutMs(
                                    attemptForTimeout));
                    flushPreviewQuality();
                    // Learn only after the green-frame verdict:
                    // a uniform green frame is no picture.
                    schedulePreviewGreenCheck("Media3");
                }
            }
            @Override public void onVideoSizeChanged(
                    androidx.media3.common.VideoSize vs) {
                if (!StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        || previewRetryPending) return;
                previewVideoW = vs.width; previewVideoH = vs.height;
                rememberPreviewQuality(vs.width, vs.height);
                // Real height known: preview cushion = quality
                // tier (SD 8/HD 12/FHD 15/4K 20 ahead), in place.
                int tier = StartLogic.safePreviewCushionMs(
                        StartLogic.cushionForHeight(vs.height),
                        previewSafePlayer,
                        Learn.manualBufferMs(store));
                if (tier > previewCushionMs
                        && previewCushionAdaptAllowed()
                        && Learn.manualBufferMs(store) == 0)
                    previewCushionMs = tier;
                if (previewLoadControl != null)
                    previewLoadControl.update(
                            previewDurationsMs(
                                    previewCushionMs),
                            StartLogic.targetBufferBytesFor(
                                    previewCushionMs, 0, true));
                markPreviewOffsetRebake();
                applyPreviewAspect();
            }
            @Override public void onTracksChanged(
                    androidx.media3.common.Tracks tracks) {
                if (!StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        || previewRetryPending) return;
                boolean anyAudio = false, selAudio = false;
                boolean supported = false;
                for (androidx.media3.common.Tracks.Group g
                        : tracks.getGroups()) {
                    if (g.getType() != androidx.media3.common.C
                            .TRACK_TYPE_AUDIO) continue;
                    anyAudio = true;
                    for (int i = 0; i < g.length; i++)
                        if (g.isTrackSelected(i)) {
                            selAudio = true;
                            if (g.isTrackSupported(i))
                                supported = true;
                            if (g.getTrackFormat(i)
                                        .sampleMimeType != null)
                            { previewAudioMime = g
                                    .getTrackFormat(i)
                                    .sampleMimeType;
                              previewDecoderKey = previewKey; }
                        }
                }
                // Unknown-mime Live builds platform-only
                // (extension OFF): AC3/DTS the platform
                // cannot decode reports unsupported here,
                // flip to FFmpeg inside the same budget
                // (fullscreen checkAudio twin). Once only;
                // FFmpeg already running cannot help.
                if (anyAudio && selAudio && !supported
                        && !previewUnsupportedFlipDone
                        && !previewSwAudio) {
                    previewUnsupportedFlipDone = true;
                    previewAudioSuspect = true;
                    previewLastError = "audio codec "
                            + "unsupported on Media3";
                    previewFailed();
                }
            }
            @Override public void onAudioSessionIdChanged(
                    int sessionId) {
                if (StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer))
                    Normalize.apply(sessionId,
                            StartLogic.normalizeEffective(
                                    store.settingBool(
                                            "normalize", false),
                                    previewSafePlayer));
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (!StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        || previewRetryPending) return;
                if (state == androidx.media3.common.Player.STATE_ENDED) {
                    // Clean stream end: no error fires, stall
                    // check needs playing/buffering, timeout
                    // needs no frame -- frozen forever without
                    // this. Counted same-engine retry (3).
                    previewReady = false;
                    previewLastError = "stream ended";
                    ui.removeCallbacks(previewTimeout);
                    previewFailed();
                    return;
                }
                previewReady = state
                        == androidx.media3.common.Player.STATE_READY;
                if (previewReady) {
                    previewReadyOnce = true;
                    // Ready is not worked proof.
                    if (previewReadyAtMs == 0)
                        previewReadyAtMs =
                                System.currentTimeMillis();
                    if (previewRendered) {
                        ui.removeCallbacks(previewTimeout);
                        previewTimeoutDeadlineMs = 0;
                    }
                }
                if (previewReady && previewZapReadyMs < 0)
                    previewZapReadyMs = previewZapElapsedMs();
                if (previewReady && previewPlayer != null)
                    Normalize.apply(
                            previewPlayer.getAudioSessionId(),
                            StartLogic.normalizeEffective(
                                    store.settingBool(
                                            "normalize", false),
                                    previewSafePlayer));
                // Preview rebuffer: grow cushion in place +
                // remember it (preview had no adaptation: same
                // too-small cushion buffered on every hiccup,
                // and fullscreen inherited it on carry-over).
                if (state == androidx.media3.common.Player.STATE_BUFFERING
                        && previewRendered && previewReadyOnce
                        && !previewInRebuffer) {
                    previewInRebuffer = true;
                    long flapAhead = -1;
                    try {
                        if (previewPlayer != null)
                            flapAhead = Math.max(0,
                                previewPlayer.getBufferedPosition()
                                - previewPlayer.getCurrentPosition());
                    } catch (Exception ignored) { }
                    // Absurd ahead flap = renderer readiness,
                    // not empty buffer: no cushion grow/learn.
                    if (!StartLogic.absurdAheadMs(flapAhead)
                            && !previewSafePlayer
                            && previewCushionAdaptAllowed()
                            && Learn.manualBufferMs(store) == 0)
                        previewCushionMs = StartLogic
                                .growCushionOnRebufferEntry(
                                        previewCushionMs > 0
                                                ? previewCushionMs
                                                : StartLogic.PREVIEW_CUSHION_MS);
                    if (previewLoadControl != null)
                        previewLoadControl.update(
                                previewDurationsMs(
                                        previewCushionMs),
                                StartLogic.targetBufferBytesFor(
                                        previewCushionMs, 0, true));
                    markPreviewOffsetRebake();
                    if (previewItem != null
                            && !previewSafePlayer
                            && !StartLogic.absurdAheadMs(flapAhead)
                            && Learn.manualBufferMs(store) == 0)
                        Learn.rememberCushionMs(store,
                                previewItem.key(), previewItem.acctId,
                                previewCushionMs);
                } else if (previewReady) previewInRebuffer = false;
            }
            @Override public void onPlayerError(
                    androidx.media3.common.PlaybackException e) {
                if (!StartLogic.dropCallbackCurrent(gen,
                        previewPlayerGen, playGen,
                        previewPlayGen, key, previewKey,
                        owner == previewPlayer)
                        || previewPlayer == null
                        || previewRetryPending)
                    return;
                previewHttpCode = Ui.httpCodeOf(e);
                StringBuilder cause = new StringBuilder();
                Throwable c = e.getCause();
                int depth = 0;
                while (c != null && depth++ < 8) {
                    cause.append(' ').append(c.getClass().getSimpleName());
                    if (c.getMessage() != null)
                        cause.append(": ").append(c.getMessage());
                    c = c.getCause();
                }
                previewDecoderSuspect = !StartLogic
                        .actualVideoSw(previewVideoDecoder,
                                previewVideoSw)
                        && (StartLogic.videoDecoderFailure(e.errorCode,
                                e.getErrorCodeName(), cause.toString())
                            || StartLogic.isRuntimeCheck(e.errorCode,
                                    e.getErrorCodeName()));
                previewAudioSuspect = StartLogic.audioDecoderFailure(
                        e.errorCode, e.getErrorCodeName(),
                        cause.toString());
                previewAudioTrackSuspect =
                        StartLogic.isAudioTrackFailure(
                                e.errorCode, e.getErrorCodeName());
                previewManifestMalformed = StartLogic
                        .isManifestMalformed(e.errorCode,
                                e.getErrorCodeName());
                previewContainerBad = StartLogic
                        .isContainerParsingFailure(e.errorCode,
                                e.getErrorCodeName());
                previewLastError = e.getErrorCodeName()
                        + " (" + e.errorCode + ") cause:" + cause;
                ui.removeCallbacks(previewTimeout);
                previewFailed();
            }
        };
        pl.addListener(previewStateListener);
    }

    /** Single player, return half (Ahmed): adopt the player
     *  fullscreen handed back on Back — same player, same
     *  connection, no restart. The channel may have changed by
     *  zapping in fullscreen, so resolve it in the shown list.
     *  Returns true when a hand-back was consumed (adopted or
     *  released), so no second preview player is started. */
    /** Restart a retry-pending hand-back directly:
     *  startPreview recomputed learned fmt and could
     *  reset budget/material the fullscreen ladder had
     *  already claimed. Direct play preserves fmt/UA/
     *  material set by the adopt branch. */
    /** Back during fullscreen backoff: preview waits the
     *  FULL remaining deadline with try-N status, never
     *  restarts immediate. Elapsed remainder starts now. */
    private void restartCarriedPreview(Item it,
            long remainingMs) {
        previewItem = it;
        previewKey = it.key();
        previewScheduledKey = "";
        cachePreviewSuspect(it);
        previewRetryGen++;
        previewRetryPending = false;
        previewRetryDeadlineMs = 0;
        updatePreviewColumn();
        if (previewTitle != null) previewTitle.setText(
                it.name + "  \u00b7  "
                + StartLogic.retryStatus(false,
                        previewRetries, previewRetryForever(),
                                    previewMaxReconnects())
                        .toLowerCase(java.util.Locale.US));
        refreshAppliedRows();
        if (remainingMs <= 0) {
            playPreviewUrl(it);
            return;
        }
        previewRetryPending = true;
        final int gen = ++previewRetryGen;
        previewRetryDeadlineMs =
                System.currentTimeMillis() + remainingMs;
        ui.postDelayed(() -> {
            if (gen != previewRetryGen) return;
            previewRetryPending = false;
            previewRetryDeadlineMs = 0;
            if (it.key().equals(previewKey)
                    && screen == SCR_HOME && tab == 0)
                playPreviewUrl(it);
        }, remainingMs);
    }

    /** Hand-back adopt: stale incident flags from the
     *  previous preview item must not decide this item's
     *  first ladder step. */
    private void resetPreviewIncidentFlags() {
        previewFormBad = false;
        previewManifestMalformed = false;
        previewContainerBad = false;
        previewHttpCode = 0;
        previewDecoderSuspect = false;
        previewAudioSuspect = false;
        previewAudioTrackSuspect = false;
    }

    /** Built-in hand-back material defaults: Built-in has
     *  no Media3 decoder/sink/safe identity, so preview
     *  material returns to defaults + learned SW video
     *  for the RETURNED key (a later Media3 switch/carry
     *  must not inherit the previous channel's flips). */
    private void snapshotPreviewSwitchCarry(String key) {
        if (key == null || key.isEmpty()) return;
        boolean same = key.equals(previewSwitchCarryKey);
        // Only evidence-bearing state snapshots; Built-in
        // defaults (no suspect/drops/flips) never erase.
        if (!previewDecoderSuspect
                && previewDropEvidence < 50
                && previewDroppedTotal < 50
                && !previewSafePlayer && !previewMpegFlipDone
                && !previewAudioSuspect) return;
        previewSwitchCarryKey = key;
        previewSwitchHwBad = (same && previewSwitchHwBad)
                || StartLogic.switchHwBad(
                        previewDecoderSuspect,
                        previewDropEvidence,
                        previewDroppedTotal, previewVideoSw);
        previewSwitchVideoSw = previewVideoSw;
        previewSwitchSafe = previewSafePlayer;
        previewSwitchSafeDone = previewSafeDone;
        previewSwitchSwAudio = previewSwAudio;
        previewSwitchAudioFlip = previewAudioFlip;
        previewSwitchMpegFlip = previewMpegFlipDone;
        previewSwitchFlipBack = previewAudioFlipBackDone;
        previewSwitchBundled = previewBundledAudioFlip;
        previewSwitchAudioBad = (same
                && previewSwitchAudioBad)
                || previewAudioSuspect
                || previewMpegFlipDone
                || previewBundledAudioFlip;
        previewSwitchTunnelingOff = previewTunnelingOff;
        previewSwitchPassthroughOff = previewPassthroughOff;
        previewSwitchForceStereo = previewForceStereo;
        previewSwitchDropEvidence = Math.max(
                same ? previewSwitchDropEvidence : 0,
                previewDropEvidence);
        previewSwitchDropTotal = Math.max(
                same ? previewSwitchDropTotal : 0,
                previewDroppedTotal);
    }

    private void resetPreviewMaterialDefaults(String key) {
        snapshotPreviewSwitchCarry(key);
        previewVideoSw = StartLogic.videoSwFor(
                store.setting("video_decoder", "Auto"),
                Learn.learnedVideoSw(store, key));
        previewBuiltVideoSw = previewVideoSw;
        previewAudioFlip = false;
        previewBundledAudioFlip = false;
        previewAudioFlipBackDone = false;
        previewMpegFlipDone = false;
        previewSafeSameAudioDone = false;
        previewSwAudio = StartLogic.swAudioFor(false,
                store.setting("decoder",
                        StartLogic.DECODER_AUTO));
        previewTunnelingOff = false;
        previewPassthroughOff = false;
        previewPassthrough = store.settingBool(
                "passthrough", false);
        previewForceStereo = false;
        // Learned hang material: proven safe / FFmpeg
        // starts first, no re-hang ladder.
        previewSafePlayer = Learn.learnedSafe(store, key);
        previewSafeDone = previewSafePlayer;
        previewSafeSameAudioDone = previewSafePlayer;
        if (Learn.learnedFfmpeg(store, key)) {
            previewAudioFlip = !previewSwAudio;
            previewSwAudio = true;
        }
        if (previewSafePlayer) {
            previewTunnelingOff = true;
            previewPassthroughOff = true;
        }
        previewFrozenFormDone = false;
        previewBuiltinFrozenStepDone = 0;
        previewUnsupportedFlipDone = false;
        previewPinnedFmt = -1;
        previewBuiltSafe = false;
        // Player test initial material over learned
        // (built-mode labels stay actual, so a forced
        // change rebuilds in playPreviewUrl).
        applyPreviewTestInitialMaterial();
    }

    private boolean adoptReturnedPlayer() {
        String key = Learn.carryKey();
        if (key == null || key.isEmpty()) return false;
        Item it = null;
        if (previewItem != null && key.equals(previewItem.key()))
            it = previewItem;
        else for (Item s : shown)
            if (key.equals(s.key())) { it = s; break; }
        if (it == null) it = itemForKey(key); // zapped out of window
        if (it == null || it.kind != 0) {
            Learn.releaseCarry();
            return false; // onResume restarts returned item
        }
        if (!previewEnabled()) {
            Learn.releaseCarry();
            previewItem = null; previewClickKey = "";
            return true;
        }
        if (screen != SCR_HOME || tab != 0) {
            // No preview surface here (dashboard/other tab):
            // release, remember channel for Live return.
            Learn.releaseCarry();
            previewItem = it; previewClickKey = key;
            return false;
        }
        returnedPreviewKey = key;
        returnedPreviewAt = System.currentTimeMillis();
        // Selection follows the returned (maybe zapped)
        // channel, in place, so focus restore cannot
        // schedule the old row over the continued preview.
        for (int i = 0; i < shown.size(); i++)
            if (key.equals(shown.get(i).key())) {
                savedItemSel = i;
                android.widget.AbsListView act = activeList();
                if (act != null) Ui.selectInPlace(act, i);
                break;
            }
        // Continuous watch: drift already accumulated is
        // not a reason to restart on Back; cooldown from now.
        previewLastLiveEdgeAtMs = System.currentTimeMillis();
        if (Learn.hasCarryMp(it.key())) {
            String carriedUrl = Learn.carryUrl();
            boolean carriedPrepared = Learn.carryMpPrepared();
            boolean carriedLive = Learn.carryMpLive();
            int carriedRetries = Learn.carryRetries();
            boolean carriedDead = Learn.carryDead();
            boolean carriedWorked = Learn.carryWorked();
            boolean carriedFatal = Learn.carryFatal();
            long carriedRemainingMs =
                    Learn.carryRetryRemainingMs();
            boolean carriedRendered = Learn.carryRendered();
            boolean carriedReadyOnce = Learn.carryReadyOnce();
            int carriedUaIdx = Learn.carryUaIdx();
            int carriedUaRotations = Learn.carryUaRotations();
            int carriedFmtMask = Learn.carryFmtTriedMask();
            int carriedComboStart = Learn.carryComboStart();
            int carriedComboAlt = Learn.carryComboAlt();
            long[] carriedZap = Learn.carryZap();
            long carriedDrift = Learn.carryDrift();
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
                    Learn.carrySwDropSuspect(),
                    Learn.carryBundledAudioFlip(),
                    Learn.carryAudioFlipBackDone() };
            long[] carriedDropWindow =
                    Learn.carryDropWindow();
            int carriedBuiltinFrozenStep =
                    Learn.carryBuiltinFrozenStep();
            android.media.MediaPlayer backMp = Learn.adoptMp(it.key());
            if (backMp == null) return false;
            stopPreview(true); // any stale preview player goes first
            seedPreviewZap(carriedZap, it.key());
            previewMp = backMp;
            if (!carriedLive) {
                // Reset/error/retry hand-back: restart at
                // once on this same instance, retry budget
                // preserved. Dead stays dead (press restarts
                // with fresh budget), never silent resurrect.
                previewItem = it;
                previewClickKey = key;
                previewEngineOverrideKey = key;
                previewEngineOverride = Learn.ENGINE_BUILTIN;
                previewEngine = Learn.ENGINE_BUILTIN;
                resetPreviewIncidentFlags();
                resetPreviewMaterialDefaults(key);
                previewFrozenFormDone = carriedFrozenForm;
                previewBuiltinFrozenStepDone =
                        carriedBuiltinFrozenStep;
                previewPinnedFmt = carriedPinnedFmt;
                previewRetries = carriedDead && !carriedFatal
                        ? previewMaxReconnects()
                        : Math.max(0, carriedRetries);
                previewWorkedThisOpen = carriedWorked
                        || Learn.workedBefore(store, key);
                previewFatalExhausted = carriedFatal;
                previewAttempt = previewRetries;
                if (carriedDead) {
                    previewKey = key;
                    previewMpLive = false;
                    previewReady = false;
                    previewReadyOnce = false;
                    previewRendered = false;
                    showPreviewStaleCover();
                    previewRenderedAtMs = 0;
                    updatePreviewColumn();
                    if (previewTitle != null) previewTitle
                            .setText(it.name
                                    + "  \u00b7  preview failed"
                                    + "  \u00b7  press to retry");
                    updatePreviewChip();
                    return true;
                }
                // Next-step identity from fullscreen:
                // fmt (carried URL is the claimed form),
                // UA/rotations, tried mask, combo.
                previewFmt = StartLogic.fmtForLiveUrl(url0(it),
                        StartLogic.AUTO_FORMAT, carriedUrl,
                        previewFmt, allowedFormats(it.acctId));
                if (carriedUaIdx >= 0)
                    previewUaIdx = carriedUaIdx;
                previewUaRotations = carriedUaRotations;
                for (int k = 0; k < previewFmtTried.length; k++)
                    previewFmtTried[k] =
                            (carriedFmtMask & (1 << k)) != 0;
                previewComboStartFmt = carriedComboStart;
                previewComboAltFmt = carriedComboAlt;
                seedPreviewDropState(carriedDrop[0],
                        carriedDrop[1], carriedDrop[2],
                        carriedDropFlags[0], false,
                        carriedDropFlags[1], carriedDrop[3],
                        carriedDropWindow,
                        carriedDropFlags[2],
                        carriedDropFlags[3]);
                previewKey = key;
                restartCarriedPreview(it, carriedRemainingMs);
                return true;
            }
            previewMpPrepared = carriedPrepared;
            previewMpLive = true;
            previewReady = carriedPrepared;
            previewReadyOnce = carriedPrepared
                    || carriedReadyOnce;
            previewCarriedRendered = carriedRendered;
            previewRenderedAtMs = carriedRendered
                    ? System.currentTimeMillis() : 0;
            previewAttemptStartedAtMs =
                    System.currentTimeMillis();
            previewEngine = Learn.ENGINE_BUILTIN;
            // Same channel keeps returned player on retry,
            // even when Apply-to-all is Media3; next channel
            // returns to Apply-to-all/default.
            previewEngineOverrideKey = key;
            previewEngineOverride = Learn.ENGINE_BUILTIN;
            // Fullscreen may have changed player/list type/speed:
            // preview state must describe the returned player.
            previewFmt = StartLogic.fmtForLiveUrl(url0(it),
                    StartLogic.AUTO_FORMAT,
                    carriedUrl, previewFmt,
                    allowedFormats(it.acctId));
            previewDetectedExt = StartLogic.actualFormExt(
                    url0(it), StartLogic.AUTO_FORMAT, previewFmt,
                    true, allowedFormats(it.acctId));
            previewDetectedSource = "address";
            previewItem = it;
            previewKey = key;
            cachePreviewSuspect(it);
            if (carriedRendered) hidePreviewStaleCover();
            else showPreviewStaleCover();
            previewUrl = carriedUrl;
            previewClickKey = key;
            previewScheduledKey = "";
            // Healthy adopt keeps the incident budget:
            // reset only on sustained advancing/manual.
            previewRetries = Math.max(0, carriedRetries);
            previewWorkedThisOpen = carriedWorked
                    || Learn.workedBefore(store, key);
            previewFatalExhausted = false;
            previewUaIdx = carriedUaIdx >= 0
                    ? carriedUaIdx : initialPreviewUa(it);
            previewUaRotations = carriedUaRotations;
            previewComboStartFmt = carriedComboStart;
            previewComboAltFmt = carriedComboAlt;
            previewHealthySince = 0;
            previewAttempt = previewRetries + 1;
            for (int k = 0; k < previewFmtTried.length; k++)
                previewFmtTried[k] =
                        (carriedFmtMask & (1 << k)) != 0;
            resetPreviewIncidentFlags();
            resetPreviewMaterialDefaults(key);
            previewFrozenFormDone = carriedFrozenForm;
                previewBuiltinFrozenStepDone =
                        carriedBuiltinFrozenStep;
            previewPinnedFmt = carriedPinnedFmt;
            // Before the adopt pin below / green check:
            // stale flag from a previous channel decided
            // whether green unpinned this form.
            previewPinProvenBeforeFrame =
                    StartLogic.formPinned(
                            previewPinnedFmt, previewFmt);
            previewZapPictureUnproven = carriedRendered
                    && previewZapPictureMs >= 0
                    && !previewPinProvenBeforeFrame;
            if (carriedRendered && previewPinnedFmt < 0)
                previewPinnedFmt = previewFmt;
            previewVideoW = carriedPrepared ? backMp.getVideoWidth() : 0;
            previewVideoH = carriedPrepared ? backMp.getVideoHeight() : 0;
            boolean playing = false;
            try { playing = carriedPrepared && backMp.isPlaying(); }
            catch (Exception ignored) { }
            // Carried rendered flag only: playing + size>0
            // marked an audio-only attempt picture-proven,
            // exempting preview timeout and the next
            // fullscreen carry from no-picture forever
            // (fullscreen adopt fixed, this surface was not).
            // Picture must re-prove on THIS surface: carried
            // frame was on the fullscreen surface.
            previewRendered = false;
            previewGreenChecks = 0;
            // Daily preset: learned cushion must not leak
            // back in on hand-back (Media3 twin below).
            previewCushionMs = StartLogic.handBackCushionMs(
                    ptCfg(), Learn.manualBufferMs(store),
                    StartLogic.qualityCushionMs(previewVideoH,
                            0, it.name),
                    Learn.learnedCushionMs(store, key,
                            it.acctId),
                    0, previewSafePlayer);
            previewLastPosMs = -1;
            previewHealthySince = 0;
            seedPreviewDropState(carriedDrop[0],
                    carriedDrop[1], carriedDrop[2],
                    carriedDropFlags[0], false,
                    carriedDropFlags[1], carriedDrop[3],
                    carriedDropWindow, carriedDropFlags[2],
                    carriedDropFlags[3]);
            previewDropSeeded = false; // adopted, no restart
            previewReadyAtMs = previewReadyOnce
                    ? System.currentTimeMillis() : 0;
            previewLastAdvanceAt = System.currentTimeMillis();
            Posters.setPlaybackPaused(true);
            Learn.setPreviewActive(true);
            if (carriedPrepared) try {
                stampPreviewAnchor(backMp.getCurrentPosition());
                // No drift subtraction: continuous watch.
            } catch (Exception ignored) { }
            attachPreviewMpListeners(backMp);
            if (carriedPrepared) selectPreviewBuiltInTracks(backMp);
            updatePreviewColumn();
            if (previewTitle != null) previewTitle.setText(
                    it.name + "  \u00b7  preview"
                    + (previewMutedEffective() ? " (muted)" : "")
                    + "  \u00b7  press again for fullscreen");
            if (previewSurface != null) try {
                android.view.Surface sf =
                        previewSurface.getHolder().getSurface();
                if (sf != null && sf.isValid())
                    backMp.setSurface(sf);
                // Invalid yet: surfaceCreated reattaches.
            } catch (Exception ignored) { }
            applyPreviewAspect();
            float v = previewMutedEffective() ? 0f : 1f;
            if (carriedPrepared) {
                try { backMp.setVolume(v, v); }
                catch (Exception ignored) { }
                applyPreviewMpSpeed(backMp);
                // Prepared but paused: start valid. Still
                // preparing: start() = -38/0 Error state;
                // onPrepared starts it.
                if (!playing) try { backMp.start(); }
                catch (Exception ignored) { }
            }
            if (playing) checkPreviewBuiltInAudio();
            // Back carry is continuous watching: no live-edge
            // restart (new connection + message); stall
            // watchdog ladders only a genuinely frozen stream.
            ui.removeCallbacks(previewTimeout);
            armPreviewTimeout(); // fresh, this surface
            schedulePreviewGreenCheck(Learn.ENGINE_BUILTIN);
            if (carriedRendered)
                rememberPreviewQuality(previewVideoW,
                        previewVideoH);
            ui.removeCallbacks(previewStallCheck);
            updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
            return true;
        }
        AdaptiveLoadControl load = Learn.carryLoadControl();
        String url = Learn.carryUrl();
        boolean backVideoSw = Learn.carryVideoSw();
        boolean backSwAudio = Learn.carrySwAudio();
        boolean backTunnelingOff = Learn.carryTunnelingOff();
        boolean backPassthroughOff = Learn.carryPassthroughOff();
        boolean backForceStereo = Learn.carryForceStereo();
        String backVDec = Learn.carryVideoDecoder();
        String backADec = Learn.carryAudioDecoder();
        String backAMime = Learn.carryAudioMime();
        boolean backRendered = Learn.carryRendered();
        boolean backReadyOnce = Learn.carryReadyOnce();
        int backUaIdx = Learn.carryUaIdx();
        int backUaRotations = Learn.carryUaRotations();
        int backFmtMask = Learn.carryFmtTriedMask();
        int backComboStart = Learn.carryComboStart();
        int backComboAlt = Learn.carryComboAlt();
        long[] backZap = Learn.carryZap();
        long backDrift = Learn.carryDrift();
        boolean backRestart = Learn.carryRestart();
        int backRetries = Learn.carryRetries();
        boolean backDead = Learn.carryDead();
        boolean backWorked = Learn.carryWorked();
        boolean backFatal = Learn.carryFatal();
        long backRemainingMs = Learn.carryRetryRemainingMs();
        boolean backSafe = Learn.carrySafePlayer();
        boolean backSafeDone = Learn.carrySafeDone();
        boolean backMpegFlip = Learn.carryMpegFlipDone();
        boolean backFrozenForm =
                Learn.carryFrozenFormDone();
        int backPinnedFmt = Learn.carryPinnedFmt();
        long[] backDrop = {
                Learn.carryDropEvidence(),
                Learn.carryDropInfoTotal(),
                Learn.carryDropBurstAgeMs(),
                Learn.carryDropAttemptAgeMs() };
        boolean[] backDropFlags = {
                Learn.carryDropLadderDone(),
                Learn.carryDropPending(),
                Learn.carrySwDropSuspect(),
                Learn.carryBundledAudioFlip(),
                Learn.carryAudioFlipBackDone() };
        long[] backDropWindow = Learn.carryDropWindow();
        int backBuiltinFrozenStep =
                Learn.carryBuiltinFrozenStep();
        androidx.media3.exoplayer.ExoPlayer back = Learn.adopt(key);
        if (back == null) return false;
        stopPreview(true); // any stale preview player goes first
        seedPreviewZap(backZap, key);
        previewPlayer = back;
        previewLoadControl = load;
        if (backRestart) {
            // Error/retry-pending: restart at once in
            // preview on this same instance, budget kept.
            // Dead stays dead, press restarts fresh.
            previewItem = it;
            previewClickKey = key;
            previewEngineOverrideKey = key;
            previewEngineOverride = Learn.ENGINE_MEDIA3;
            previewEngine = Learn.ENGINE_MEDIA3;
            previewAudioMime = backAMime;
            previewDecoderKey = key;
            previewSwAudio = backSwAudio;
            previewBuiltVideoSw = backVideoSw;
            previewVideoSw = StartLogic.videoSwFor(
                    store.setting("video_decoder", "Auto"),
                    backVideoSw
                            || Learn.learnedVideoSw(store, key));
            // Mode-vs-setting only: OR-ing flip-done
            // inverted a flip TO platform (auto) back
            // to FFmpeg on Back. Flip-spent lives in
            // previewMpegFlipDone / flip-back / safe.
            previewAudioFlip = backSwAudio
                    != StartLogic.swAudioFor(false,
                            store.setting("decoder",
                                    StartLogic.DECODER_AUTO));
            previewPassthroughOff = backPassthroughOff;
            previewPassthrough = store.settingBool(
                    "passthrough", false)
                    && !previewPassthroughOff;
            previewForceStereo = backForceStereo;
            previewTunnelingOff = backTunnelingOff;
            // Plain identity carried: restart reuses the
            // plain instance labelled plain (playPreviewUrl
            // rebuilds only on a safe mismatch).
            previewSafePlayer = backSafe;
            previewMpegFlipDone = backMpegFlip;
            previewSafeSameAudioDone = backSafe
                    && !backMpegFlip;
            previewSafeDone = backSafeDone;
            previewFrozenFormDone = backFrozenForm;
                previewBuiltinFrozenStepDone =
                        backBuiltinFrozenStep;
            previewPinnedFmt = backPinnedFmt;
            previewLastFrameAtMs =
                    System.currentTimeMillis();
            previewFramePosAnchorMs = -1;
            previewBuiltSafe = backSafe;
            previewBuiltExtMode = StartLogic
                    .playerTestExtensionMode(ptCfg(), backSafe,
                            previewSwAudio,
                            previewAudioMime, true);
            resetPreviewIncidentFlags();
            previewFmt = StartLogic.fmtForLiveUrl(url0(it),
                    StartLogic.AUTO_FORMAT, url, previewFmt,
                    allowedFormats(it.acctId));
            if (backUaIdx >= 0) previewUaIdx = backUaIdx;
            previewUaRotations = backUaRotations;
            for (int k = 0; k < previewFmtTried.length; k++)
                previewFmtTried[k] =
                        (backFmtMask & (1 << k)) != 0;
            previewComboStartFmt = backComboStart;
            previewComboAltFmt = backComboAlt;
            previewRetries = backDead && !backFatal
                    ? previewMaxReconnects()
                    : Math.max(0, backRetries);
            previewWorkedThisOpen = backWorked
                    || Learn.workedBefore(store, key);
            previewFatalExhausted = backFatal;
            previewAttempt = previewRetries;
            if (backDead) {
                previewKey = key;
                previewReady = false;
                previewReadyOnce = false;
                previewRendered = false;
                previewRenderedAtMs = 0;
                updatePreviewColumn();
                if (previewTitle != null) previewTitle
                        .setText(it.name
                                + "  \u00b7  preview failed"
                                + "  \u00b7  press to retry");
                updatePreviewChip();
                return true;
            }
            seedPreviewDropState(backDrop[0], backDrop[1],
                    backDrop[2], backDropFlags[0], false,
                    backDropFlags[2], backDrop[3],
                    backDropWindow, backDropFlags[3],
                    backDropFlags[4]);
            previewKey = key;
            restartCarriedPreview(it, backRemainingMs);
            return true;
        }
        previewLoadControl = load;
        // Retune in place to the quality-tier preview cushion,
        // same player/connection, no restart (continuous watch).
        int tier = StartLogic.qualityCushionMs(
                back.getVideoSize().height, 0, it.name);
        // Never shrink below learned/grown cushion on
        // hand-back; daily preset ignores learned (clean
        // day cushion, live grown load kept), safe cap
        // last, manual exact.
        int pc = StartLogic.handBackCushionMs(ptCfg(),
                Learn.manualBufferMs(store), tier,
                Learn.learnedCushionMs(store, key, it.acctId),
                load != null ? load.cushionMs() : 0,
                backSafe);
        previewCushionMs = pc;
        previewLastPosMs = -1;
        previewLastAdvanceAt = System.currentTimeMillis();
        Posters.setPlaybackPaused(true);
        Learn.setPreviewActive(true);
        if (load != null) load.update(
                previewDurationsMs(pc),
                StartLogic.targetBufferBytesFor(pc, 0, true));
        markPreviewOffsetRebake();
        stampPreviewAnchor(back.getCurrentPosition());
        // No drift subtraction: continuous watch.
        previewEngine = Learn.ENGINE_MEDIA3;
        // Runtime change in fullscreen, same channel: preview
        // retries keep it; next channel Apply-to-all/default.
        previewEngineOverrideKey = key;
        previewEngineOverride = Learn.ENGINE_MEDIA3;
        previewVideoDecoder = backVDec;
        previewAudioDecoder = backADec;
        previewAudioMime = backAMime;
        previewDecoderKey = key;
        previewFmt = StartLogic.fmtForLiveUrl(url0(it),
                StartLogic.AUTO_FORMAT, url,
                previewFmt, allowedFormats(it.acctId));
        previewDetectedExt = StartLogic.actualFormExt(
                url0(it), StartLogic.AUTO_FORMAT, previewFmt,
                true, allowedFormats(it.acctId));
        previewDetectedSource = "address";
        // Actual mode baked into the returned player: fullscreen
        // ladder may have flipped it away from the setting.
        previewSwAudio = backSwAudio;
        previewAudioFlip = backSwAudio
                != StartLogic.swAudioFor(false,
                store.setting("decoder", StartLogic.DECODER_AUTO));
        previewSafePlayer = backSafe;
        previewMpegFlipDone = backMpegFlip;
        previewSafeSameAudioDone = backSafe
                && !backMpegFlip;
        previewSafeDone = backSafeDone;
        previewFrozenFormDone = backFrozenForm;
                previewBuiltinFrozenStepDone =
                        backBuiltinFrozenStep;
        previewPinnedFmt = backPinnedFmt;
        previewPinProvenBeforeFrame =
                StartLogic.formPinned(
                        previewPinnedFmt, previewFmt);
        previewZapPictureUnproven = backRendered
                && previewZapPictureMs >= 0
                && !previewPinProvenBeforeFrame;
        if (backRendered && previewPinnedFmt < 0)
            previewPinnedFmt = previewFmt;
        previewLastFrameAtMs =
                System.currentTimeMillis();
        previewFramePosAnchorMs = -1;
        previewBuiltSafe = backSafe;
            previewBuiltExtMode = StartLogic
                    .playerTestExtensionMode(ptCfg(), backSafe,
                            previewSwAudio,
                            previewAudioMime, true);
        resetPreviewIncidentFlags();
        previewPassthroughOff = backPassthroughOff;
        previewForceStereo = backForceStereo;
        previewPassthrough = store.settingBool("passthrough", false)
                && !previewPassthroughOff;
        previewVideoSw = StartLogic.videoSwFor(
                store.setting("video_decoder", "Auto"),
                backVideoSw || Learn.learnedVideoSw(store, key));
        previewBuiltVideoSw = backVideoSw;
        for (int k = 0; k < previewFmtTried.length; k++)
                previewFmtTried[k] =
                        (backFmtMask & (1 << k)) != 0;
        previewDecoderSuspect = false;
        previewTunnelingOff = backTunnelingOff;
        previewItem = it;
        previewKey = key;
        cachePreviewSuspect(it);
        previewUrl = url;
        previewClickKey = key; // press again = fullscreen
        previewScheduledKey = "";
        previewRetries = Math.max(0, backRetries);
        previewWorkedThisOpen = backWorked
                || Learn.workedBefore(store, key);
        previewFatalExhausted = false;
        previewAttempt = previewRetries + 1;
        previewUaIdx = backUaIdx >= 0
                ? backUaIdx : initialPreviewUa(it);
        previewUaRotations = backUaRotations;
        previewComboStartFmt = backComboStart;
        previewComboAltFmt = backComboAlt;
        previewHealthySince = 0;
        androidx.media3.common.VideoSize vs = back.getVideoSize();
        previewVideoW = vs.width; previewVideoH = vs.height;
        // Rendered proof carries for hang classification
        // (fullscreen twin); green check below re-proves
        // picture quality on this surface before learning.
        previewRendered = backRendered;
        previewGreenChecks = 0;
        // State callbacks fired in fullscreen never refire for
        // the returned player: seed ready/rebuffer, else the
        // timeout black-suspect and rebuffer cushion grow
        // read stale preview state until the next transition.
        previewReady = back.getPlaybackState()
                == androidx.media3.common.Player.STATE_READY;
        previewReadyOnce = previewReady || backReadyOnce;
        previewCarriedRendered = backRendered;
        if (backRendered) hidePreviewStaleCover();
        else showPreviewStaleCover();
        previewRenderedAtMs = backRendered
                ? System.currentTimeMillis() : 0;
        seedPreviewDropState(backDrop[0], backDrop[1],
                backDrop[2], backDropFlags[0],
                backDropFlags[1], backDropFlags[2],
                backDrop[3], backDropWindow,
                backDropFlags[3], backDropFlags[4]);
        previewDropSeeded = false; // adopted, no restart
        previewReadyAtMs = previewReadyOnce
                ? System.currentTimeMillis() : 0;
        previewInRebuffer = back.getPlaybackState()
                == androidx.media3.common.Player.STATE_BUFFERING
                && previewReadyOnce;
        addPreviewListener(back);
        updatePreviewColumn();
        if (previewTitle != null) previewTitle.setText(
                it.name + "  \u00b7  preview"
                + (previewMutedEffective() ? " (muted)" : "")
                + "  \u00b7  press again for fullscreen");
        if (previewSurface != null)
            back.setVideoSurfaceView(previewSurface);
        applyPreviewAspect();
        applyPreviewTrackPrefs(it);
        back.setVolume(previewMutedEffective() ? 0f : 1f);
        try { back.setPlaybackSpeed(StartLogic.initialSpeed()); }
        catch (Exception ignored) { }
        back.play();
        applyPreviewQualityCushion(previewVideoH);
        // Back carry is continuous watching: no live-edge
        // restart (new connection + message); stall
        // watchdog ladders only a genuinely frozen stream.
        ui.removeCallbacks(previewTimeout);
        armPreviewTimeout(); // fresh, this surface
        schedulePreviewGreenCheck(Learn.ENGINE_MEDIA3);
        if (backRendered)
            rememberPreviewQuality(previewVideoW, previewVideoH);
        ui.removeCallbacks(previewStallCheck);
        updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
        if (previewDropPending) {
            final String pendingKey = key;
            ui.postDelayed(() ->
                    refirePreviewDropLadder(pendingKey),
                    500);
        }
        return true;
    }

    /** Raw stream address for a live item (before list type). */
    private String url0(Item it) {
        return it.url != null && it.url.length() > 0 ? it.url
                : new Api(accountFor(it)).streamUrl(it);
    }

    /** Ms the preview is behind live: HLS live offset, TS
     *  buffered-ahead, or wall-vs-position drift (Built-in has
     *  no live offset; drift catches pause/rebuffer lag). */
    private long previewAheadMs() {
        try {
            if (previewPlayer != null)
                return Math.max(0,
                        previewPlayer.getBufferedPosition()
                                - previewPlayer
                                        .getCurrentPosition());
        } catch (Exception ignored) { }
        return -1;
    }

    /** Preview behind-live verdict: designed HLS offset
     *  (cushion-deep) is not stale; drift past 12s is. */
    private boolean previewStaleBehind() {
        long offset = 0;
        try {
            if (previewPlayer != null
                    && previewPlayer.isCurrentMediaItemLive()
                    && previewPlayer.isCurrentMediaItemDynamic())
                offset = previewPlayer.getCurrentLiveOffset();
        } catch (Exception ignored) { }
        return offset > StartLogic.staleBehindThresholdMs(
                        previewCushionMs)
                || previewDriftMs()
                        > StartLogic.LIVE_STALE_BEHIND_MS;
    }

    private long previewBehindMs() {
        long behind = 0;
        try {
            if (previewPlayer != null) {
                boolean dyn = previewPlayer.isCurrentMediaItemLive()
                        && previewPlayer.isCurrentMediaItemDynamic();
                // TS buffered-ahead is the quality cushion
                // (15-20s FHD/4K by design), NOT behind-live:
                // counting it restarted a healthy preview on
                // return/fullscreen. Drift below is the real
                // old-scene measure; HLS live offset is real.
                behind = dyn ? previewPlayer.getCurrentLiveOffset() : 0;
            }
        } catch (Exception ignored) { }
        if (previewStartedAtMs > 0) {
            try { // preview always 1.00x: wall-vs-position drift
                long pos = previewPlayer != null
                        ? previewPlayer.getCurrentPosition()
                        : previewMp != null && previewMpPrepared
                        ? previewMp.getCurrentPosition() : -1;
                if (pos >= 0
                        && pos - previewStartPosMs < -2000)
                    // Position reset/wrap (server reconnect,
                    // HLS window slide): staleBehindMs clamps
                    // negative advance to 0, so drift read as
                    // the whole elapsed watch and restarted a
                    // healthy preview. Re-anchor, as
                    // fullscreen liveDriftNow already does.
                    stampPreviewAnchor(pos);
                else if (pos >= 0)
                    behind = Math.max(behind,
                            StartLogic.staleBehindMs(
                                    System.currentTimeMillis()
                                            - previewStartedAtMs,
                                    pos - previewStartPosMs));
            } catch (Exception ignored) { }
        }
        return behind;
    }

    /** Drift only (wall vs position), no HLS live offset:
     *  the offset sawtooths past 12s on long-segment panels
     *  while playing perfectly, so the continuous drift
     *  restart and the fullscreen carry seed must not use
     *  previewBehindMs (return/re-pick decisions keep it). */
    private long previewDriftMs() {
        if (previewStartedAtMs <= 0) return 0;
        try { // preview always 1.00x
            long pos = previewPlayer != null
                    ? previewPlayer.getCurrentPosition()
                    : previewMp != null && previewMpPrepared
                    ? previewMp.getCurrentPosition() : -1;
            if (pos >= 0 && pos - previewStartPosMs < -2000) {
                // Position reset/wrap: re-anchor (see
                // previewBehindMs), never drift = elapsed.
                stampPreviewAnchor(pos);
                return 0;
            }
            if (pos >= 0)
                return StartLogic.staleBehindMs(
                        System.currentTimeMillis()
                                - previewStartedAtMs,
                        pos - previewStartPosMs);
        } catch (Exception ignored) { }
        return 0;
    }

    private void stampPreviewAnchor(long posMs) {
        previewStartedAtMs = System.currentTimeMillis();
        previewStartPosMs = Math.max(0, posMs);
    }

    private boolean previewPlaying() {
        try {
            if (previewPlayer != null && previewPlayer.isPlaying())
                return true;
        } catch (Exception ignored) { }
        try {
            return previewMp != null && previewMpPrepared
                    && previewMp.isPlaying();
        } catch (Exception e) { return false; }
    }

    /** Preview quality cushion SD8/HD12/FHD15/4K20 ahead,
     *  startup stays 250ms. Built-in buffer is platform-owned. */
    private void applyPreviewQualityCushion(int heightPx) {
        int tier = StartLogic.safePreviewCushionMs(
                StartLogic.cushionForHeight(heightPx),
                previewSafePlayer,
                Learn.manualBufferMs(store));
        if (tier > previewCushionMs
                && previewCushionAdaptAllowed()
                && Learn.manualBufferMs(store) == 0)
            previewCushionMs = tier;
        if (previewLoadControl == null || previewCushionMs <= 0)
            return;
        previewLoadControl.update(
                previewDurationsMs(previewCushionMs),
                StartLogic.targetBufferBytesFor(previewCushionMs,
                        0, true));
        markPreviewOffsetRebake();
    }

    /** Stop/release ONLY the Built-in preview player. */
    private void stopPreviewMp(boolean release) {
        previewMpGen++; // stale callbacks go inert
        boolean wasPrepared = previewMpPrepared;
        previewMpPrepared = false;
        previewMpLive = false;
        previewReady = false;
        if (previewMp == null) return;
        try { previewMp.setOnPreparedListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnErrorListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnVideoSizeChangedListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnInfoListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnCompletionListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnSeekCompleteListener(null); } catch (Exception ignored) { }
        try { previewMp.setOnBufferingUpdateListener(null); } catch (Exception ignored) { }
        try { previewMp.setSurface(null); } catch (Exception ignored) { }
        // stop() in Idle/Initialized/Preparing/Error is an
        // invalid-state call; reset() alone cancels a
        // preparing player and frees the decoder.
        if (wasPrepared) try { previewMp.stop(); }
        catch (Exception ignored) { }
        try { previewMp.reset(); } catch (Exception ignored) { }
        if (release) {
            // Park, never release+recreate: new MediaPlayer()
            // blocked the main thread in ensureMp (hang
            // 2026-12-17). Reset above freed the decoder.
            Ui.parkBuiltIn(previewMp);
            previewMp = null;
        }
    }

    /** Stop/release ONLY the Media3 preview player. */
    private void stopPreviewExo(boolean release) {
        if (previewPlayer == null) return;
        try {
            previewPlayer.stop();
            previewPlayer.clearMediaItems();
            if (previewSurface != null)
                previewPlayer.clearVideoSurfaceView(previewSurface);
            if (release) {
                previewPlayerGen++;
                previewPlayer.release();
                previewPlayer = null;
                previewLoadControl = null;
                previewBuiltSafe = false;
                previewVideoDecoder = "";
                previewAudioDecoder = "";
                previewAudioMime = "";
                previewDecoderKey = "";
            }
        } catch (Exception ignored) { }
    }

    private void applyPreviewMpSpeed(android.media.MediaPlayer mp) {
        // PlaybackParams is API 23+; Android 5/6 keep 1x in preview.
        // Before onPrepared it is an invalid-state call;
        // onPrepared applies the speed.
        if (android.os.Build.VERSION.SDK_INT < 23
                || !previewMpPrepared) return;
        try {
            mp.setPlaybackParams(
                    new android.media.PlaybackParams()
                            .setSpeed(StartLogic.initialSpeed())
                            .setPitch(1f));
        } catch (Exception ignored) { }
    }

    /** Same learned/preferred tracks fullscreen selects. */
    private void selectPreviewBuiltInTracks(
            android.media.MediaPlayer mp) {
        selectPreviewBuiltInTracks(mp, false);
    }

    /** selectVideo only from preview onPrepared before
     *  start; hand-back of a playing player passes false
     *  (old Android re-selected the playing video track). */
    private void selectPreviewBuiltInTracks(
            android.media.MediaPlayer mp, boolean selectVideo) {
        String tracks = previewItem == null ? ""
                : Learn.learnedTracks(store, previewItem.key());
        String[] parts = tracks.split("\\|", -1);
        Ui.selectBuiltInTracks(mp,
                parts.length > 0 && parts[0].length() > 0
                        ? parts[0]
                        : store.setting("audio_lang", "ar"),
                parts.length > 1 && parts[1].length() > 0
                        ? parts[1]
                        : store.setting("text_lang", "ar"),
                selectVideo);
    }

    /** Preview measured the real video size: remember it
     *  for the row pill and repaint in place (selection/
     *  scroll anchored) only when the tag changed. */
    private void rememberPreviewQuality(int w, int h) {
        if (previewKey == null || previewKey.isEmpty()
                || w <= 0 || h <= 0) return;
        // Size callback = record only. Learn (prefs write)
        // + row notify are deferred to first frame/post:
        // neither may compete with stream start.
        pendingQualityW = w; pendingQualityH = h;
        pendingQualityKey = previewKey;
        if (previewRendered) flushPreviewQuality();
    }

    private void flushPreviewQuality() {
        final String key = pendingQualityKey;
        final int w = pendingQualityW, h = pendingQualityH;
        if (key == null || key.isEmpty() || w <= 0 || h <= 0)
            return;
        pendingQualityW = pendingQualityH = 0;
        pendingQualityKey = "";
        ui.post(() -> {
            if (!key.equals(previewKey) || !previewRendered)
                return;
            if (!Learn.rememberMeasuredQuality(store, key,
                    w, h)) return;
            if (screen != SCR_HOME) return;
            if (isGrid()) notifyPreserving(itemGrid,
                    gridAdapterInst);
            else notifyPreserving(itemList, itemAdapterInst);
        });
    }

    /** Preview twin of fullscreen Built-in auto buffer
     *  hold: repeat rebuffers pause resume until a real
     *  measured bank exists, timeout/end always resume. */
    private void previewBuiltinHoldStart(
            android.media.MediaPlayer p) {
        if (previewBuiltinHoldActive || !previewRendered
                || !previewMpPrepared) return;
        int target = StartLogic.builtinResumeAheadMs(
                previewCushionMs > 0 ? previewCushionMs
                        : StartLogic.PREVIEW_CUSHION_MS,
                previewBuiltinRebuffers);
        if (target <= 0) return;
        try { p.pause(); } catch (Exception e) { return; }
        previewBuiltinHoldActive = true;
        previewBuiltinHoldTargetMs = target;
        previewBuiltinHoldSinceMs =
                System.currentTimeMillis();
    }

    private void previewBuiltinHoldTick(long now) {
        if (!previewBuiltinHoldActive) return;
        if (previewMp == null || !previewMpPrepared) {
            previewBuiltinHoldActive = false;
            return;
        }
        long ahead = -1;
        try {
            ahead = StartLogic.builtinAheadMs(
                    previewMp.getDuration(),
                    previewMp.getCurrentPosition(),
                    previewBuiltinBufferPct, true);
        } catch (Exception ignored) { }
        if (!StartLogic.builtinResumeReady(ahead,
                previewBuiltinHoldTargetMs,
                !previewMpBuffering,
                now - previewBuiltinHoldSinceMs)) {
            previewLastAdvanceAt = now; // hold, not stall
            return;
        }
        previewBuiltinHoldActive = false;
        try { previewMp.start(); } catch (Exception ignored) { }
        previewLastAdvanceAt = now;
    }

    /** Built-in preview listeners, generation-guarded so a stopped
     *  or handed-over player can never fail/restart a newer one. */
    private void attachPreviewMpListeners(
            android.media.MediaPlayer mp) {
        final int gen = ++previewMpGen;
        mp.setOnPreparedListener(p -> {
            if (gen != previewMpGen || previewRetryPending) return;
            previewMpPrepared = true;
            previewMpLive = true;
            previewReady = true;
            previewReadyOnce = true;
            // Prepared is not worked proof.
            if (previewRendered) {
                ui.removeCallbacks(previewTimeout);
                previewTimeoutDeadlineMs = 0;
            }
            if (previewZapReadyMs < 0)
                previewZapReadyMs = previewZapElapsedMs();
            previewVideoW = p.getVideoWidth();
            previewVideoH = p.getVideoHeight();
            applyPreviewAspect();
            float v = previewMutedEffective() ? 0f : 1f;
            try { p.setVolume(v, v); } catch (Exception ignored) { }
            applyPreviewMpSpeed(p);
            selectPreviewBuiltInTracks(p, true);
            // Same normalize as fullscreen (one player/session
            // carries over); no-op while setting off.
            try {
                Normalize.apply(p.getAudioSessionId(),
                        store.settingBool("normalize", false));
            } catch (Exception ignored) { }
            try { p.start(); } catch (Exception ignored) { }
            // Quality pill/notify after start: prefs write +
            // full row rebind must not delay first frame.
            rememberPreviewQuality(previewVideoW, previewVideoH);
            checkPreviewBuiltInAudio();
        });
        mp.setOnVideoSizeChangedListener((p, w, h) -> {
            if (gen != previewMpGen) return;
            previewVideoW = w; previewVideoH = h;
            rememberPreviewQuality(w, h);
            applyPreviewAspect();
        });
        mp.setOnBufferingUpdateListener((p, percent) -> {
            if (gen == previewMpGen)
                previewBuiltinBufferPct = percent;
        });
        mp.setOnInfoListener((p, what, extra) -> {
            if (gen != previewMpGen || previewRetryPending)
                return true;
            if (what == android.media.MediaPlayer
                    .MEDIA_INFO_VIDEO_RENDERING_START) {
                if (!previewRendered) {
                    previewPinProvenBeforeFrame =
                            StartLogic.formPinned(
                                    previewPinnedFmt, previewFmt);
                    previewPinnedFmt = previewFmt;
                }
                previewRendered = true;
                hidePreviewStaleCover();
                if (previewRenderedAtMs == 0)
                    previewRenderedAtMs =
                            System.currentTimeMillis();
                Learn.markStreamFirstFrame(); // yield tail
                if (previewZapPictureMs < 0) {
                    previewZapPictureMs = previewZapElapsedMs();
                    previewZapPictureUnproven = true;
                }
                // No retry-budget reset on first frame:
                // sustained advancing resets it (watchdog).
                int attemptForTimeout = previewAttempt;
                previewAttempt = 1;
                stampPreviewAnchor(p.getCurrentPosition());
                if (previewReadyOnce) {
                    ui.removeCallbacks(previewTimeout);
                    previewTimeoutDeadlineMs = 0;
                } else armPreviewTimeoutMs(StartLogic
                        .previewTimeoutMs(attemptForTimeout));
                flushPreviewQuality();
                schedulePreviewGreenCheck("Built-in");
                checkPreviewBuiltInAudio();
            } else if (what == android.media.MediaPlayer
                    .MEDIA_INFO_BUFFERING_START) {
                if (!previewMpBuffering && previewRendered
                        && previewItem != null
                        && previewCushionAdaptAllowed()
                        && Learn.manualBufferMs(store) == 0) {
                    previewCushionMs = StartLogic
                            .growCushionOnRebufferEntry(
                                    previewCushionMs > 0
                                            ? previewCushionMs
                                            : StartLogic.PREVIEW_CUSHION_MS);
                    Learn.rememberCushionMs(store, previewItem.key(),
                            previewItem.acctId, previewCushionMs);
                }
                if (!previewMpBuffering && previewRendered)
                    previewBuiltinRebuffers++;
                previewMpBuffering = true;
                previewBuiltinHoldStart(p);
            } else if (what == android.media.MediaPlayer
                    .MEDIA_INFO_BUFFERING_END) {
                previewBuiltinBufferPct = -1;
                previewMpBuffering = false;
                previewBuiltinHoldTick(
                        System.currentTimeMillis());
            } else if (what == 803) { // VIDEO_NOT_PLAYING
                // Audio-only Built-in preview (HEVC track
                // unselected/dropped): counted same-engine
                // retry now instead of waiting out the black
                // preview timeout; form escape TS -> HLS and
                // fresh instance are in previewFailed.
                // Radio guard + prepared/identity: 803 is
                // true for genuine audio-only radio; only a
                // video track/size or the suspect is
                // no-picture. "no picture" wording: the dead
                // line's engine-specific check never matched
                // "preview black", so no Media3 hint showed.
                if (!previewRendered && previewMp != null
                        && p == previewMp && previewMpPrepared
                        && !previewRetryPending
                        && (previewHasVideo()
                                || previewAudioOnlySuspect)) {
                    previewLastError = "preview no picture (video not playing) · "
                            + Ui.builtInTrackSummary(p);
                    ui.removeCallbacks(previewTimeout);
                    previewFailed();
                }
            } else if (what == 804) { // AUDIO_NOT_PLAYING
                String line = Ui.builtInAudioNeedsMedia3(p);
                showPreviewAudioLine(line != null && line.length() > 0
                        ? line : StartLogic.audioNeedsMedia3Line(""));
            } else if (what == 700) { // VIDEO_TRACK_LAGGING
                if (p == previewMp && previewRendered
                        && previewMpPrepared
                        && !previewRetryPending) {
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - previewLaggingSinceMs
                            > 10000) {
                        previewLaggingSinceMs = nowMs;
                        previewLaggingCount = 0;
                    }
                    previewLaggingCount++;
                    if (StartLogic.videoTrackLaggingBroken(
                            previewLaggingCount,
                            nowMs - previewLaggingSinceMs)) {
                        previewLaggingCount = 0;
                        previewLastError = "preview picture "
                                + "frozen, audio playing "
                                + "(frozen picture; video "
                                + "track lagging)";
                        previewLastAdvanceAt = nowMs;
                        previewFailed();
                    }
                }
            } else if (what == android.media.MediaPlayer
                    .MEDIA_INFO_METADATA_UPDATE) {
                if (p == previewMp && !previewRendered
                        && previewMpPrepared)
                    Ui.selectBuiltInVideoTrack(p, false);
                checkPreviewBuiltInAudio();
            }
            return true;
        });
        mp.setOnCompletionListener(p -> {
            if (gen != previewMpGen || previewMp == null
                    || previewRetryPending) return;
            // Clean end/EOF: no error, stall/timeout cannot
            // catch a completed player, and fullscreen would
            // hand over live=true then start() a completed
            // live source. Counted same-engine retry (3).
            // previewMpPrepared stays true: completed state
            // keeps stop() valid (fullscreen same rule).
            previewMpLive = false;
            previewReady = false;
            previewLastError = "stream ended";
            ui.removeCallbacks(previewTimeout);
            previewFailed();
        });
        mp.setOnErrorListener((p, what, extra) -> {
            if (gen != previewMpGen || previewMp == null
                    || previewRetryPending) return true;
            previewMpPrepared = false; // Error state
            previewMpLive = false;
            ui.removeCallbacks(previewTimeout);
            // Error on a forced form before a frame showed:
            // form suspect whatever the code (same rule as
            // fullscreen; only -38 escaped before).
            previewContainerBad = previewItem != null
                    && StartLogic.builtInFormSuspect(what,
                            previewRendered,
                            StartLogic.forcedFormDiffers(
                                    url0(previewItem),
                                    StartLogic.AUTO_FORMAT,
                                    previewFmt, true,
                                    allowedFormats(
                                            previewItem.acctId)));
            previewLastError =
                    StartLogic.builtInErrorLabel(what, extra);
            previewFailed();
            return true;
        });
    }

    /** One-tap Media3 line in preview (Built-in silent audio,
     *  AC3/EAC3/DTS): picture keeps playing, no auto-switch,
     *  no focus steal. Remote: Right into preview, Down/Right
     *  onto Switch, OK presses; Left returns to the list. */
    private void showPreviewAudioLine(String line) {
        if (previewAudioLine == null) return;
        if (line == null || line.length() == 0
                || !StartLogic.media3Supported(
                        android.os.Build.VERSION.SDK_INT)
                || !Learn.ENGINE_BUILTIN.equals(previewEngine)) {
            hidePreviewAudioLine();
            return;
        }
        previewAudioText.setText(line);
        previewAudioLine.setVisibility(View.VISIBLE);
        // Proven: Built-in has no decoder for this audio,
        // Media3/FFmpeg does. Mark the row "Media3 only";
        // the engine itself is never pre-picked.
        if (previewItem != null)
            Learn.rememberNeedsEngine(store, previewItem.key(),
                    Learn.ENGINE_MEDIA3);
        if (previewBox != null && previewSwitchBtn != null) {
            previewBox.setNextFocusDownId(previewSwitchBtn.getId());
            previewBox.setNextFocusRightId(previewSwitchBtn.getId());
        }
    }

    private void hidePreviewAudioLine() {
        if (previewAudioLine != null)
            previewAudioLine.setVisibility(View.GONE);
        if (previewBox != null) {
            // Restore the under-preview buttons' focus path:
            // NO_ID here undid Down -> Fullscreen after the
            // first preview stop (audit 2026-12-20).
            previewBox.setNextFocusDownId(previewFull != null
                    ? previewFull.getId() : View.NO_ID);
            previewBox.setNextFocusRightId(previewMute != null
                    ? previewMute.getId() : View.NO_ID);
        }
    }

    private void checkPreviewBuiltInAudio() {
        if (previewMp == null || !previewMpPrepared
                || !Learn.ENGINE_BUILTIN.equals(previewEngine)) {
            hidePreviewAudioLine();
            return;
        }
        String line = Ui.builtInAudioNeedsMedia3(previewMp);
        // null = no audio track at all: Media3 cannot help,
        // no Switch offered in preview.
        showPreviewAudioLine(line == null ? "" : line);
    }

    /**
     * Preview linked with live settings (Ahmed): same player
     * as fullscreen Live (per-type manual pick, default
     * Built-in, never auto-switched), same list type
     * (TS / HLS / MPEG, only or first, only means only), same
     * User-Agent (learned for host, else Player name setting),
     * same speed and aspect. Exactly ONE preview player exists
     * at a time: switching engine releases the other first, so
     * preview never opens two connections on a 1-connection
     * account and a stale player can never be carried over.
     */
    /** Learned/preferred tracks + tunneling for preview, same
     *  as fullscreen applyTrackPrefs, in place every play (the
     *  reused preview player must follow the channel). */
    private void applyPreviewTrackPrefs(Item it) {
        if (previewPlayer == null || it == null) return;
        // Plain/safe applies the parity subset below
        // (language, text-off, cap, force-stereo) with
        // tunneling off; no blind early-return. AFR
        // stays OFF in preview/plain alike.
        String tracks = Learn.learnedTracks(store, it.key());
        String[] parts = tracks.split("\\|", -1);
        String audio = parts.length > 0 && parts[0].length() > 0
                ? parts[0] : store.setting("audio_lang", "ar");
        String text = parts.length > 1 && parts[1].length() > 0
                ? parts[1] : store.setting("text_lang", "ar");
        // Browsing must not switch the display: seamless
        // frame-rate matching is fullscreen-only, and a
        // hand-back player arrives with it on.
        previewPlayer.setVideoChangeFrameRateStrategy(
                androidx.media3.common.C
                        .VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF);
        // Tunneling only when it can actually engage: FFmpeg
        // audio or software video silently prevented it, yet
        // the ladder blamed it and burned a retry turning it
        // "off" (identical retry). forceStereo carried from
        // fullscreen must keep the stereo cap in preview.
        int[] maxMode = Ui.displayMaxSize(this);
        int capH = StartLogic.videoCapHeightForDisplay(
                getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels,
                maxMode[0], maxMode[1]);
        Ui.applyMedia3TrackPrefs(previewPlayer, audio, text,
                !previewBuiltSafe
                        && Learn.tunnelingSetting(store)
                        && !previewTunnelingOff
                        && !previewSwAudio && !previewVideoSw,
                StartLogic.initialSpeed(), previewSwAudio,
                previewForceStereo, capH);
    }

    private void playPreviewUrl(Item it) {
        playPreviewUrl(it, url0(it), allowedFormats(it.acctId));
    }

    private void playPreviewUrl(Item it, String rawIn,
            String allowedIn) {
        // Screen guard at the one entry every retry/resolve/
        // switch funnels through: a late callback must never
        // start a preview (a connection) over Quran/Settings/
        // Movies after the user left Live.
        if (screen != SCR_HOME || tab != 0 || !previewEnabled())
            return;
        hidePreviewAudioLine(); // stale line never survives
        // Per-attempt evidence resets every play: a suspect/
        // manifest/container/HTTP flag from the failed
        // attempt (or a late callback in backoff) must not
        // poison this attempt's ladder decision.
        previewDecoderSuspect = false;
        previewAudioSuspect = false;
        previewAudioTrackSuspect = false;
        boolean dropSeeded = previewDropSeeded;
        if (previewDropSeeded) {
            // Carried/retained restart: evidence, window,
            // ladder-spent and attempt age survive; the
            // suspect was consumed by the claimed step.
            previewDropSeeded = false;
            previewSwDropSuspect = false;
            previewDropPending = false;
            previewDropGraceAtMs =
                    System.currentTimeMillis();
        } else {
            previewDroppedTotal = 0;
            clearPreviewDropEvidence();
            // Flip state is incident state, NOT
            // per-attempt: ladder retries and carried
            // restarts funnel through here, and resetting
            // mpegFlipDone toggled MPEG audio back and
            // forth every hang, never reaching safe.
            // Fresh starts reset it (startPreview /
            // switch / stopPreview / material defaults).
        }
        previewReadyAtMs = 0;
        previewManifestMalformed = false;
        previewContainerBad = false;
        previewHttpCode = 0;
        previewPlayGen++; // new play: stale green/quality inert
        pendingQualityW = pendingQualityH = 0;
        pendingQualityKey = "";
        try {
            String raw = rawIn;
            // Held test material reverted before the
            // address/engine are computed from it.
            enforcePreviewTestHolds(raw);
            String engine = it.key().equals(
                    previewEngineOverrideKey)
                    ? previewEngineOverride
                    : StartLogic.previewEngineFor(
                            StartLogic.playerTestEngine(
                                    ptCfg(), 0, false,
                                    engineForKind(0, false)));
            previewEngine = engine;
            String allowed = allowedIn;
            String url = StartLogic.liveVariant(raw,
                    StartLogic.AUTO_FORMAT, previewFmt,
                    allowed);
            previewUrl = url;
            if (previewUaIdx < 0
                    || previewUaIdx >= StartLogic.UAS.length)
                previewUaIdx = initialPreviewUa(it, raw);
            String ua = StartLogic.UAS[previewUaIdx];
            previewVideoW = previewVideoH = 0;
            previewInRebuffer = false;
            previewMpBuffering = false;
            previewBuiltinBufferPct = -1;
            previewBuiltinRebuffers = 0;
            previewBuiltinHoldActive = false;
            previewLastPosMs = -1;
            previewHealthySince = 0;
            previewAttemptPeakAheadMs = 0; // fresh evidence
            previewLastAdvanceAt = System.currentTimeMillis();
            // Learned cushion for this channel/account, tier
            // as floor: preview used a bare tier/default and
            // re-learned buffering trouble fullscreen knew.
            // Freeze / ladder-off reconnects the SAME
            // cushion: recomputing learned+tier on the
            // retry would change the material under test.
            boolean keepCushion =
                    ((!previewCushionAdaptAllowed()
                            || StartLogic.playerTestDaily(
                                    ptCfg()))
                    && previewRetries > 0
                    && previewCushionMs > 0);
            if (!keepCushion) {
                int dailyCushion = StartLogic
                        .playerTestInitialCushionMs(ptCfg(),
                                Learn.manualBufferMs(store),
                                StartLogic.cushionForName(
                                        it.name));
                if (dailyCushion > 0) {
                    // Daily clean cushion: learned ignored.
                    previewCushionMs = dailyCushion;
                } else {
                    previewCushionMs = Learn
                            .learnedCushionMs(store,
                                    it.key(), it.acctId);
                    int nameTier = StartLogic
                            .cushionForName(it.name);
                    if (nameTier > previewCushionMs
                            && Learn.manualBufferMs(store)
                                    == 0)
                        previewCushionMs = nameTier;
                }
                // Safe cushion cap at build: recomputing
                // learned+tier here undid the ladder cap.
                previewCushionMs =
                        StartLogic.safePreviewCushionMs(
                                previewCushionMs,
                                previewSafePlayer,
                                Learn.manualBufferMs(store));
            }
            Posters.setPlaybackPaused(true); // stream first
            Learn.setPreviewActive(true);
            previewRendered = false;
            showPreviewStaleCover(); // zap/retry/switch
            previewMpHash = 0; previewMpHashSamples = 0;
            previewMpHashSinceMs = previewMpHashPosMs = 0;
            previewRenderedAtMs = 0;
            previewLastFrameAtMs = 0;
            previewFrameStampSeen = 0;
            previewFramePosAnchorMs = -1;
            previewCarriedRendered = false;
            if (!dropSeeded) {
                previewAttemptStartedAtMs =
                        System.currentTimeMillis();
                previewDropGraceAtMs =
                        previewAttemptStartedAtMs;
            }
            previewGreenChecks = 0;
            previewReady = false;
            previewReadyOnce = false;
            // Reused preview player, new channel: decoder names
            // from the previous channel must not be carried
            // into fullscreen if OK is pressed before the new
            // decoder-init fires. Same-channel retry keeps them
            // (decoder reuse never refires init).
            if (!it.key().equals(previewDecoderKey)) {
                previewVideoDecoder = "";
                previewAudioDecoder = "";
                previewAudioMime = "";
                previewDecoderKey = it.key();
            }
            previewDecoderSuspect = false;
            previewStartedAtMs = 0; previewStartPosMs = 0;
            applyPreviewAspect();
            if (Learn.ENGINE_BUILTIN.equals(engine)) {
                stopPreviewExo(true); // one player, one connection
                // MPEG label hangs Built-in loading: TS form.
                int bf = StartLogic.builtInLiveFmt(raw,
                        StartLogic.AUTO_FORMAT,
                        previewFmt, allowed);
                // Player test points run Media3; a manual
                // Built-in switch is outside the test, so
                // held MPEG/DASH/Smooth remaps to TS/HLS
                // here exactly as fullscreen (stagefright
                // cannot parse them / MPEG hangs loading).
                if (bf != previewFmt) {
                    previewFmt = bf;
                    url = StartLogic.liveVariant(raw,
                            StartLogic.AUTO_FORMAT,
                            previewFmt, allowed);
                    previewUrl = url;
                }
                // Direct panel URL every attempt, no
                // redirect probe (see fullscreen
                // startBuiltIn): the probe landed on the
                // HLS form-escape retry and could consume
                // the slot/token, so Built-in preview
                // played nothing either.
                String openUrl = url;
                previewUrl = openUrl;
                if (StartLogic.builtInDirectManifest(raw,
                        openUrl)) {
                    // Direct DASH/Smooth on Built-in preview:
                    // switch line at once, no burned retries.
                    stopPreviewMp(true);
                    previewMpLive = false;
                    previewReady = false;
                    previewLastError = "DASH/SmoothStreaming "
                            + "needs Media3 player";
                    // Identical build stops (worked-before
                    // forever must not loop it), switch
                    // line + title, never auto-switch.
                    previewFatalExhausted = true;
                    Learn.setPreviewActive(false);
                    showPreviewAudioLine(
                            ".mpd".equals(StartLogic
                                    .addressExt(raw))
                            ? "DASH needs Media3 player"
                            : "SmoothStreaming needs Media3 player");
                    String dashLine = StartLogic
                            .previewDeadLine(previewEngine,
                                    previewLastError,
                                    android.os.Build.VERSION
                                            .SDK_INT);
                    if (previewTitle != null
                            && previewItem != null)
                        previewTitle.setText(previewItem.name
                                + "  \u00b7  "
                                + (!dashLine.isEmpty()
                                        ? dashLine
                                        : previewLastError
                                                + "  \u00b7  OK for fullscreen"));
                    return;
                }
                if (previewMpFreshNext && previewMp != null) {
                    // Counted retry: fresh instance, not the
                    // wedged pooled one (fullscreen rule).
                    previewMpFreshNext = false;
                    try { previewMp.setOnPreparedListener(null); } catch (Throwable ignored) { }
                    try { previewMp.setOnErrorListener(null); } catch (Throwable ignored) { }
                    try { previewMp.setOnInfoListener(null); } catch (Throwable ignored) { }
                    try { previewMp.setSurface(null); } catch (Throwable ignored) { }
                    try { previewMp.release(); } catch (Throwable ignored) { }
                    previewMp = new android.media.MediaPlayer();
                }
                previewMpFreshNext = false;
                if (previewMp == null)
                    previewMp = Ui.acquireBuiltIn();
                previewMpPrepared = false;
                previewMpLive = false;
                previewReady = false;
                attachPreviewMpListeners(previewMp);
                previewMp.reset();
                Ui.configureBuiltIn(this, previewMp);
                if (previewSurface != null)
                    previewMp.setSurface(
                            previewSurface.getHolder().getSurface());
                java.util.Map<String, String> h =
                        new java.util.HashMap<>();
                h.put("User-Agent", ua);
                String ref = StartLogic.refererFor(openUrl);
                if (!ref.isEmpty()) h.put("Referer", ref);
                previewMp.setDataSource(this,
                        android.net.Uri.parse(openUrl), h);
                float v = previewMutedEffective() ? 0f : 1f;
                previewMp.setVolume(v, v);
                stampPreviewZapPrepare();
                previewMp.prepareAsync();
                previewMpLive = true; // preparing: carry as-is
            } else {
                stopPreviewMp(true); // one player, one connection
                // Plain/safe: platform audio, no passthrough,
                // whatever the flip/setting says (flip spent
                // is remembered in previewAudioFlip itself).
                boolean settingSwAudio =
                        StartLogic.swAudioFor(false,
                                store.setting("decoder",
                                        StartLogic.DECODER_AUTO));
                boolean swAudio = previewSafePlayer
                        ? previewSafeSameAudioDone
                                ? (settingSwAudio
                                        != previewAudioFlip)
                                : StartLogic.safeAudioSw(
                                previewAudioMime,
                                settingSwAudio
                                        != previewAudioFlip,
                                previewMpegFlipDone)
                        : (settingSwAudio
                                != previewAudioFlip);
                // Safe build can force FFmpeg (MPEG, no
                // flip yet) over the flip flag: sync the
                // flag to the mode actually baked in, or
                // carry/flip-back read a mode never built.
                previewAudioFlip = swAudio != settingSwAudio;
                boolean passthrough = !previewSafePlayer
                        && store.settingBool("passthrough", false)
                        && !previewPassthroughOff;
                int extMode = StartLogic
                        .playerTestExtensionMode(ptCfg(),
                                previewSafePlayer, swAudio,
                                previewAudioMime, true);
                if (previewPlayer != null && (swAudio != previewSwAudio
                        || extMode != previewBuiltExtMode
                        || previewVideoSw != previewBuiltVideoSw
                        || passthrough != previewPassthrough
                        || previewSafePlayer != previewBuiltSafe))
                    stopPreviewExo(true); // baked mode changed
                if (previewPlayer == null) {
                    previewSwAudio = swAudio;
                    previewBuiltExtMode = extMode;
                    previewBuiltVideoSw = previewVideoSw;
                    previewPassthrough = passthrough;
                    previewBuiltSafe = previewSafePlayer;
                    // SAME renderers/sink fullscreen builds (Ui):
                    // passthrough/forced-PCM + PCM tap chain, so a
                    // carried preview player is a fullscreen player.
                    // Safe step builds the plain identity instead
                    // (Ui.safeMedia3Renderers, default load
                    // control, no tap/bandwidth/track prefs).
                    androidx.media3.exoplayer.DefaultRenderersFactory renderers =
                            previewSafePlayer
                            ? Ui.safeMedia3Renderers(this,
                                    previewVideoSw,
                                    extMode == StartLogic
                                            .EXT_PREFER)
                            : Ui.media3Renderers(this, swAudio,
                                    previewVideoSw, passthrough,
                                    Ui.PROBE.sink(),
                                    previewAudioMime, true);
                    int pc = previewCushionMs > 0 ? previewCushionMs
                            : StartLogic.PREVIEW_CUSHION_MS;
                    // Plain preview: real managed buffer
                    // too (mutable auto load control).
                    previewLoadControl = new AdaptiveLoadControl(
                            previewDurationsMs(pc),
                            StartLogic.targetBufferBytesFor(pc,
                                    0, true), true);
                    // Same ABR cap fullscreen would use: preview
                    // carries into fullscreen, so it must not
                    // climb to a 4K variant on a 1080p phone.
                    // Cap is by physical display, not the
                    // 1280x720 UI plane on TV boxes.
                    androidx.media3.exoplayer.trackselection.DefaultTrackSelector pts =
                            new androidx.media3.exoplayer.trackselection
                                    .DefaultTrackSelector(this);
                    int[] maxMode = Ui.displayMaxSize(this);
                    int capH = StartLogic.videoCapHeightForDisplay(
                            getResources().getDisplayMetrics().widthPixels,
                            getResources().getDisplayMetrics().heightPixels,
                            maxMode[0], maxMode[1]);
                    if (capH > 0) pts.setParameters(
                            pts.buildUponParameters()
                                    .setMaxVideoSize(capH * 16 / 9, capH));
                    else pts.setParameters(pts.buildUponParameters()
                            .clearVideoSizeConstraints());
                    previewBandwidth = previewSafePlayer ? null
                            : new androidx.media3.exoplayer
                            .upstream.DefaultBandwidthMeter.Builder(this)
                            .setInitialBitrateEstimate(5_000_000L)
                            .build();
                    androidx.media3.exoplayer.ExoPlayer.Builder pb =
                            Ui.media3Builder(this, renderers)
                            .setLoadControl(previewLoadControl)
                            .setTrackSelector(pts)
                            .setSeekBackIncrementMs(10000)
                            .setSeekForwardIncrementMs(30000);
                    if (previewBandwidth != null)
                        pb.setBandwidthMeter(previewBandwidth);
                    previewPlayer = pb.build();
                    addPreviewListener(previewPlayer);
                } else {
                    // Reused player, incl. fullscreen
                    // hand-back restart: listener/frame
                    // slot must be preview's again, or a
                    // healthy channel false-freezes.
                    ensurePreviewListener(previewPlayer);
                }
                // UA is baked into the data source: rebuild it every
                // play so a learned/setting UA change actually applies
                // (the player itself and its connection are reused
                // only via setMediaItem on the same player).
                androidx.media3.datasource.DefaultHttpDataSource.Factory http =
                        new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                                .setUserAgent(ua)
                                .setAllowCrossProtocolRedirects(true)
                                .setConnectTimeoutMs(StartLogic.connectTimeoutMs(true))
                                .setReadTimeoutMs(StartLogic.readTimeoutMs(true));
                if (previewBandwidth != null)
                    http.setTransferListener(
                            previewBandwidth.getTransferListener());
                String pref = StartLogic.refererFor(url);
                if (!pref.isEmpty())
                    http.setDefaultRequestProperties(
                            java.util.Collections.singletonMap(
                                    "Referer", pref));
                applyPreviewTrackPrefs(it);
                androidx.media3.common.MediaItem.Builder itemB =
                        new androidx.media3.common.MediaItem.Builder()
                                .setUri(android.net.Uri.parse(url))
                                .setLiveTargetOffsetMs(StartLogic.playerTestLiveOffsetMs(ptCfg(),
                                        previewCushionMs)[0])
                                .setLiveMinOffsetMs(StartLogic.playerTestLiveOffsetMs(ptCfg(),
                                        previewCushionMs)[1])
                                .setLiveMaxOffsetMs(StartLogic.playerTestLiveOffsetMs(ptCfg(),
                                        previewCushionMs)[2])
                                .setLiveMinPlaybackSpeed(StartLogic.liveMinSpeed())
                                .setLiveMaxPlaybackSpeed(StartLogic.liveMaxSpeed());
                String mime = "bytes".equals(
                        previewDetectedSource)
                        ? StartLogic.mimeTypeForExt(
                                previewDetectedExt) : "";
                if (mime.isEmpty())
                    mime = StartLogic.mimeTypeForUrl(url);
                if (!mime.isEmpty()) itemB.setMimeType(mime);
                // Ui.media3SourceFactory: HLS segment-first
                // (chunkless off), same as fullscreen/plain.
                androidx.media3.exoplayer.source.MediaSource src =
                        Ui.media3SourceFactory(this,
                                Ui.media3Extractors(true),
                                Ui.sniffFactory(http,
                                        this::onPreviewSniff))
                                .createMediaSource(itemB.build());
                if (previewLoadControl != null)
                    previewLoadControl.update(
                            previewDurationsMs(
                                    previewCushionMs),
                            StartLogic.targetBufferBytesFor(
                                    previewCushionMs, 0, true));
                if (previewSurface != null)
                    previewPlayer.setVideoSurfaceView(previewSurface);
                // Stop + clear before a NEW channel, like
                // fullscreen zap: reconfiguring the same
                // hardware decoder in place across formats is
                // the green/corrupt frame on switching media.
                // Same channel + same URL retry reuses the
                // decoder (first-version fast path).
                if (!url.equals(previewLastExoUrl)) {
                    try {
                        previewPlayer.stop();
                        previewPlayer.clearMediaItems();
                    } catch (Exception ignored) { }
                }
                previewPlayer.setVolume(
                        previewMutedEffective() ? 0f : 1f);
                try { previewPlayer.setPlaybackSpeed(
                        StartLogic.initialSpeed()); }
                catch (Exception ignored) { }
                // New preview attempt: probe counters fresh
                // (safe/plain has no tee).
                Ui.PROBE.reset(!previewSafePlayer);
                previewPlayer.setMediaSource(src);
                previewOffsetRebakePending = false; // baked fresh
                previewLastExoUrl = url;
                stampPreviewZapPrepare();
                previewPlayer.prepare();
                previewPlayer.play();
            }
            previewAttempt++;
            armPreviewTimeout();
            ui.removeCallbacks(previewStallCheck);
            updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
        } catch (Throwable t) {
            // Throwable, not Exception: FFmpeg link / Media3
            // API Errors escaped this catch and the click
            // crashed the whole app to the launcher.
            previewStartFailed(t);
        }
    }

    /** Preview error/hang: same engine, exactly 3 retries total
     *  (form alt counts), then preview unavailable. Fullscreen
     *  still opens on OK; user switches player there. */
    /**
     * Preview uses the same aspect policy as fullscreen
     * (default Fill): Fill stretches to the whole preview box,
     * Fit letterboxes inside it. Per-item Aspect choice wins.
     */
    private void applyPreviewAspect() {
        if (previewSurface == null || previewBox == null) return;
        int aspectState = StartLogic
                .playerTestAspectFillState(ptCfg());
        boolean fill = aspectState >= 0 ? aspectState == 1
                : previewItem != null && AspectLogic.isFill(
                        Learn.learnedAspect(store,
                                previewItem.key()),
                        store.setting("aspect",
                                AspectLogic.DEFAULT));
        int pw = previewBox.getWidth(), ph = previewBox.getHeight();
        if (pw == 0 || ph == 0) {
            previewSurface.setLayoutParams(
                    new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER));
            if (fill) return;
            previewBox.post(this::applyPreviewAspect);
            return;
        }
        int[] s = AspectLogic.surfaceSize(fill,
                previewVideoW, previewVideoH, pw, ph);
        // No redundant surface resize (black OMX surface, see player).
        ViewGroup.LayoutParams cur = previewSurface.getLayoutParams();
        if (cur != null && cur.width == s[0] && cur.height == s[1]) return;
        previewSurface.setLayoutParams(
                new android.widget.FrameLayout.LayoutParams(
                        s[0], s[1], Gravity.CENTER));
    }

    /** Bytes of the playing preview response (Ui tap):
     *  same rule as fullscreen, only current URI counts. */
    private void onPreviewSniff(String uri, String ext) {
        if (uri == null || ext == null || ext.isEmpty()) return;
        long sniffAt = System.nanoTime(); // first bytes, loader
        runOnUiThread(() -> {
            if (previewItem == null
                    || !uri.equals(previewUrl)) return;
            if (previewZapConnectMs < 0
                    && previewZapPrepareAtNano > 0)
                previewZapConnectMs = (sniffAt
                        - previewZapPrepareAtNano) / 1_000_000;
            // HLS playlist reloads re-sniff the same bytes
            // every segment: identical repeat = no work.
            if (ext.equals(previewDetectedExt)
                    && "bytes".equals(previewDetectedSource))
                return;
            previewDetectedExt = ext;
            previewDetectedSource = "bytes";
            String raw0 = url0(previewItem);
            if (StartLogic.pinnedDirectExt(raw0,
                    allowedFormats(previewItem.acctId)).isEmpty()
                    && !(StartLogic.addressExt(raw0).isEmpty()
                            && uri.equals(raw0)))
                Learn.rememberServerByteFmt(store,
                        previewItem.acctId, raw0, ext);
        });
    }

    private boolean applyPreviewDetectedFmt() {
        if (previewItem == null || previewDetectedExt.isEmpty()
                || !"bytes".equals(previewDetectedSource))
            return false;
        String lf = StartLogic.AUTO_FORMAT;
        String allowed = allowedFormats(previewItem.acctId);
        if (previewDetectedExt.equals(StartLogic.formExt(lf,
                previewFmt, true, allowed))) return false;
        int k = StartLogic.fmtForExt(lf, previewDetectedExt,
                true, allowed);
        if (k < 0 || k == previewFmt || previewFmtTried[k])
            return false;
        String raw = url0(previewItem);
        String curVar = StartLogic.liveVariant(raw, lf,
                previewFmt, allowed);
        if (StartLogic.liveVariant(raw, lf, k, allowed)
                .equals(curVar)
                && StartLogic.mimeTypeForExt(
                        previewDetectedExt).equals(
                        StartLogic.mimeTypeForUrl(curVar)))
            return false;
        previewFmtTried[previewFmt] = true;
        previewFmt = k;
        return true;
    }

    /** Actual preview form from the address. */
    private String previewFormLabel() {
        return StartLogic.formLabelForUrl(previewUrl);
    }

    /** Preview could not even start. Exception: counted
     *  retry as before. Error (link/API/verify): release
     *  both preview players (native state unknown), dead
     *  preview with the cause in the error log, NO retry
     *  of the identical build, app stays alive and OK
     *  still opens fullscreen (plain-player ladder). */
    private void previewStartFailed(Throwable t) {
        previewLastError = "preview could not start: "
                + StartLogic.startErrorLabel(t);
        if (StartLogic.fatalStartError(t)) {
            try { stopPreviewMp(true); } catch (Throwable ignored) { }
            try { stopPreviewExo(true); } catch (Throwable ignored) { }
            // Fatal stop: retries stay truthful (title/log
            // must not claim five tries spent).
            previewFatalExhausted = true;
        }
        previewFailed();
    }

    private void previewFailed() {
        try {
            previewFailedInner();
        } catch (Throwable t) {
            // The failure path itself must never kill the
            // app: log the class, show dead preview.
            BugReport.error("Preview error",
                    "preview failure path: "
                    + StartLogic.startErrorLabel(t));
            try { stopPreviewMp(true); } catch (Throwable ignored) { }
            try { stopPreviewExo(true); } catch (Throwable ignored) { }
            Learn.setPreviewActive(false);
            if (previewTitle != null && previewItem != null)
                previewTitle.setText(previewItem.name
                        + "  \u00b7  preview unavailable"
                        + "  \u00b7  OK for fullscreen");
        }
    }

    private void previewFailedInner() {
        hidePreviewAudioLine();
        // Duplicate error/timeout for the same failure must not
        // burn another of the 3 retries while one is in backoff.
        if (previewRetryPending) return;
        ui.removeCallbacks(previewTimeout);
        if (previewItem == null
                || !previewItem.key().equals(previewKey)) return;
        previewRendered = false;
        showPreviewStaleCover(); // backoff/dead: no old frame
        previewDropPending = false; // this ladder is firing
        if (previewSwDropSuspect
                && !previewLastError.contains(
                        "decoder cannot keep up")) {
            // Stale suspect: unlearn the dropping SW even
            // though another failure claimed this retry.
            Learn.forgetVideoSw(store, previewItem.key());
            previewSwDropSuspect = false;
        }
        if (StartLogic.freshBuiltInOnRetry(
                Learn.ENGINE_BUILTIN.equals(previewEngine), true))
            previewMpFreshNext = true;
        if (StartLogic.retryLogDue(previewRetries,
                previewRetryForever()))
            BugReport.error(previewDeadExhausted()
                ? "Preview " + StartLogic.deadRetryText(
                        previewFatalExhausted, previewRetries,
                                    previewMaxReconnects())
                : "Preview error",
                previewItem.name
                + "\nLive preview · player " + previewEngine
                + " \u00b7 format " + StartLogic.listTypeLabel(
                        StartLogic.AUTO_FORMAT)
                + (StartLogic.serverFormatsLabel(
                        allowedFormats(previewItem.acctId)).isEmpty()
                        ? "" : " · server formats "
                        + StartLogic.serverFormatsLabel(
                                allowedFormats(previewItem.acctId)))
                + " · stream " + previewFormLabel()
                + (StartLogic.detectedLabel(previewDetectedExt,
                        previewDetectedSource).isEmpty() ? ""
                        : " · " + StartLogic.detectedLabel(
                                previewDetectedExt,
                                previewDetectedSource))
                + "\nbuffer " + StartLogic.bufferLabel(
                        store.setting("buffer_cushion_ms", ""),
                        previewCushionMs)
                + " · cushion "
                + StartLogic.formatSeconds(previewCushionMs)
                + "\n" + previewZapLabel()
                + "\nattempt " + previewAttempt
                + " · retries used " + previewRetries
                + (previewRetryForever()
                        ? " (worked before: no cap)"
                        : "/" + previewMaxReconnects())
                + " · picture " + previewRendered
                + (previewHttpCode > 0
                        ? "\nHTTP " + previewHttpCode : "")
                + (previewVideoDecoder.length() > 0
                        ? "\nV decoder " + previewVideoDecoder : "")
                + (previewAudioDecoder.length() > 0
                        || previewAudioMime.length() > 0
                        ? "\nA decoder " + previewAudioDecoder
                                + " · " + previewAudioMime : "")
                + (ptTest() ? "\nPlayer test: "
                        + StartLogic.playerTestLabel(ptCfg())
                        : "")
                + "\n" + previewLastError);
        String lf = StartLogic.AUTO_FORMAT;
        String allowed = allowedFormats(previewItem.acctId);
        String raw = url0(previewItem);
        if (previewFatalExhausted
                || (!previewRetryForever()
                    && previewRetries
                            >= previewMaxReconnects())) {
            // SW dropping at dead: unlearn, next open HW.
            if (previewSwDropSuspect)
                Learn.forgetVideoSw(store, previewItem.key());
            previewSwDropSuspect = false;
            Learn.setPreviewActive(false); // dead: stream idle
            Posters.setPlaybackPaused(false);
            shrinkStreamStartYield();
            previewTimeoutDeadlineMs = 0;
            previewRetryDeadlineMs = 0;
            // Actually stop it: dead branch left the player
            // connected/playing audio beside the fullscreen
            // open (1-connection kick) and repeat 803s kept
            // re-entering here, flooding the Error log.
            stopPreviewMp(false);
            stopPreviewExo(false);
            // Engine-specific death: name both engines at
            // once (fullscreen already does), no spinner
            // pretending. Server-side death keeps plain text.
            String deadLine = StartLogic.previewDeadLine(
                    previewEngine, previewLastError,
                    android.os.Build.VERSION.SDK_INT,
                    Learn.provenOtherEngine(store,
                            previewItem.key(),
                            previewEngine));
            if (previewTitle != null) previewTitle.setText(
                    previewItem.name + "  \u00b7  "
                    + (!deadLine.isEmpty() ? deadLine
                    : "preview " + StartLogic.deadRetryText(
                            previewFatalExhausted,
                            previewRetries,
                                    previewMaxReconnects())
                    + (previewHttpCode > 0
                        ? " (HTTP " + previewHttpCode + ")" : "")
                    + "  \u00b7  OK for fullscreen"));
            return;
        }
        // Renderer hang (video/audio): material failure.
        // Form/UA/combo/manifest flips are suppressed for
        // the whole incident decision below: after
        // tunneling+SW then audio flip, the next hang used
        // to burn the last retry on a form/UA change that
        // cannot fix a decoder/clock hang, and forced-HW
        // with no tunneling went straight to form. Steps:
        // tunneling(+SW) -> SW -> audio flip -> plain safe
        // -> same-material reconnect, exactly 3.
        // Decoding failure is material like renderer hang:
        // form/UA/combo suppressed, matrix below advances
        // plain/video/audio from actual decoder state
        // (fullscreen twin, photo 02:41 UA on same material).
        boolean hang = (StartLogic.rendererHangLabel(
                previewLastError)
                || StartLogic.decodingFailedLabel(
                        previewLastError)
                || StartLogic.greenPictureLabel(
                        previewLastError))
                && Learn.ENGINE_MEDIA3.equals(previewEngine);
        // Frozen form escape (label without renderer
        // hang): form flip is the claimed step; tunneling/
        // decoder/audio/UA/manifest steps must not
        // preempt it and waste the counted retry.
        boolean frozenForm =
                StartLogic.frozenPictureLabel(previewLastError)
                && !hang
                && Learn.ENGINE_MEDIA3.equals(previewEngine);
        if (hang || frozenForm) {
            previewManifestMalformed = false;
            previewContainerBad = false;
            previewHttpCode = 0;
        }
        // Player test ladder gates, before any material
        // mutation below (fullscreen twin): freeze /
        // ladder=off reconnects the SAME material inside
        // the normal budget; old defaults run the old
        // approximation, never the current matrix.
        if (ptTest() && !StartLogic.playerTestLadderOn(
                ptCfg())) {
            schedulePreviewRetry();
            return;
        }
        if (ptOld()) {
            previewOldLadder(raw, lf, allowed, hang);
            return;
        }
        // Built-in frozen/old-scene (fullscreen twin):
        // fresh instance once (previewMpFreshNext above),
        // form escape once (unpin for this verdict), then
        // UA once. Never Media3-only swAudio/safe steps.
        boolean builtinFrozen =
                Learn.ENGINE_BUILTIN.equals(previewEngine)
                && StartLogic.frozenPictureLabel(
                        previewLastError);
        boolean builtinFrozenHold = false;
        boolean builtinFrozenUa = false;
        if (builtinFrozen) {
            previewManifestMalformed = false;
            previewContainerBad = false;
            previewHttpCode = 0;
            int step = StartLogic.builtinFrozenStep(
                    previewBuiltinFrozenStepDone, true);
            if (step == StartLogic.BUILTIN_FROZEN_FORM) {
                previewPinnedFmt = -1; // unpin this verdict
                int nf = StartLogic.nextBuiltInLiveFmt(
                        raw, lf, previewFmt,
                        previewFmtTried, allowed);
                if (nf >= 0 && nf != previewFmt) {
                    previewFmt = nf;
                    previewFrozenFormDone = true;
                    previewBuiltinFrozenStepDone = step;
                    builtinFrozenHold = true;
                } else step = StartLogic.BUILTIN_FROZEN_UA;
            }
            if (step == StartLogic.BUILTIN_FROZEN_FRESH
                    || step == StartLogic.BUILTIN_FROZEN_NONE) {
                previewBuiltinFrozenStepDone =
                        step == StartLogic.BUILTIN_FROZEN_FRESH
                                ? step
                                : previewBuiltinFrozenStepDone;
                builtinFrozenHold = true; // same form/UA
            } else if (step
                    == StartLogic.BUILTIN_FROZEN_UA) {
                previewBuiltinFrozenStepDone = step;
                builtinFrozenUa = previewUaRotations < 3;
                builtinFrozenHold = !builtinFrozenUa;
            }
        }
        // Manifest malformed: this form is proven bad. Alt
        // HLS malformed -> revert to original form and never
        // flip again this channel; original HLS malformed ->
        // alt TS is material, flip below still allowed;
        // TS serving a malformed manifest -> M3U flip is the
        // same manifest, skip it. Remaining retries reconnect
        // the reverted form instead of repeating the bad one.
        boolean skipForm = false;
        if (previewManifestMalformed && !hang && !frozenForm) {
            previewManifestMalformed = false;
            String cur = StartLogic.liveVariant(raw, lf,
                    previewFmt, allowed);
            String base = cur;
            int q = base.indexOf('?');
            if (q >= 0) base = base.substring(0, q);
            boolean hls = StartLogic.isManifestExt(
                    StartLogic.addressExt(base))
                    || ("bytes".equals(previewDetectedSource)
                            && StartLogic.isManifestExt(
                                    previewDetectedExt));
            previewFmtTried[previewFmt] = true;
            if (applyPreviewDetectedFmt()) {
                skipForm = true;
            } else if (hls) {
                // HLS form proven bad: next UNTRIED non-HLS
                // form (same rule as fullscreen; reverting to
                // fmt 0 retested the form that just failed).
                // None untried: preferred form, UA/reconnect.
                int k = StartLogic.nextNonManifestFmt(raw, lf,
                        previewFmt, previewFmtTried, true, allowed);
                previewFmt = k >= 0 ? k : 0;
                skipForm = true;
            } else {
                // Non-manifest malformed manifest: every
                // manifest form is the same, mark all tried.
                for (String me : new String[]{
                        ".m3u8", ".mpd", ".ism"}) {
                    int hi = StartLogic.fmtForExt(lf, me,
                            true, allowed);
                    if (hi >= 0 && hi < previewFmtTried.length)
                        previewFmtTried[hi] = true;
                }
                // "Only": forced form served a manifest, escape
                // to the rescue form on this retry.
                if (!StartLogic.liveAltAllowed(lf)) {
                    int k = StartLogic.nextRescueFmt(raw, lf,
                            previewFmt, previewFmtTried, true, allowed);
                    if (k >= 0) previewFmt = k;
                }
                skipForm = true;
            }
        }
        // Proven-bad form (container parsing, Built-in -38 on
        // a forced form, HTTP 404 on a forced form): escape
        // even under "only", same as fullscreen -- repeating
        // the dead form cannot play.
        boolean rescueForm = !hang && !frozenForm
                && (previewContainerBad
                || (previewHttpCode == 404
                    && StartLogic.forcedFormDiffers(raw, lf,
                            previewFmt, true, allowed)));
        previewContainerBad = false;
        // Built-in preview pre-ready: form x UA combo, same
        // rule as fullscreen (StartLogic.builtInComboAction).
        // Preview burned its 3 on alt-form UA rotations and
        // never tried start-form + new UA; fullscreen Media3
        // learned the UA and switch-back then worked.
        boolean comboHandled = false;
        if (Learn.ENGINE_BUILTIN.equals(previewEngine)
                && !previewReadyOnce && !previewRendered
                && StartLogic.materialFormFlipAllowed(
                        previewPinnedFmt, previewFmt,
                        rescueForm)
                && !skipForm && !hang) {
            int combo = StartLogic.builtInComboAction(
                    previewRetries,
                    previewRetries == 0
                            || previewComboAltFmt >= 0,
                    previewUaRotations > 0);
            if (combo == StartLogic.COMBO_ALT_FORM) {
                int startFmt = previewFmt;
                int nf = rescueForm && applyPreviewDetectedFmt()
                        ? previewFmt
                        : StartLogic.nextBuiltInLiveFmt(raw, lf,
                                previewFmt, previewFmtTried,
                                allowed);
                if (nf >= 0 && nf != startFmt) {
                    previewComboStartFmt = startFmt;
                    previewComboAltFmt = nf;
                    previewFmt = nf;
                    comboHandled = true;
                }
            } else if (combo
                    == StartLogic.COMBO_START_NEXT_UA) {
                previewFmt = previewComboStartFmt;
                previewUaRotations++;
                if (previewUaIdx < 0) previewUaIdx = 0;
                previewUaIdx = StartLogic.nextUaIndex(
                        previewUaIdx);
                comboHandled = true;
            } else if (combo
                    == StartLogic.COMBO_ALT_SAME_UA) {
                previewFmt = previewComboAltFmt;
                comboHandled = true;
            }
        }
        // Hardware video decoder failed/black on this channel:
        // first retry rebuilds preview on software video decoder
        // (same engine, counts in the 3), remembered per channel
        // and carried into fullscreen. Form flip waits.
        // Tunneling/passthrough sink failed (black, runtime, or
        // AudioTrack init/write): first retry without it,
        // before software video / audio flip. AudioTrack
        // failure is not a form problem.
        // SW-drop FIRST (fullscreen twin): a stale audio
        // suspect / tunneling / decoder step preempted it
        // and kept the dropping SW decoder for the retry.
        // Dropped recovery, fullscreen twin: Auto HW ->
        // SW once; SW/explicit -> plain/safe directly;
        // safe -> form escape, never decoder ping-pong
        // (photo HW 50 -> SW 938 -> HW, other apps play).
        // Hanging/dropping MPEG audio (preview twin),
        // either decoder: flip audio mode ONCE first,
        // not video SW / safe HW. FFmpeg kept all
        // attempts of photo 2026-12-30 23:38 fullscreen;
        // dropped label never reached the flip here.
        // Actual material (fullscreen twin): mime from
        // decoder name, video SW/HW from actual decoder.
        String previewEffMime = StartLogic
                .effectiveAudioMime(previewAudioMime,
                        previewAudioDecoder);
        boolean previewActualVideoSw = StartLogic
                .actualVideoSw(previewVideoDecoder,
                        previewVideoSw);
        // Decoding-failure matrix (fullscreen twin):
        // monotonic plain/video/audio from actual state,
        // suspect-keyed branches suppressed below.
        boolean previewDecodeFailed =
                Learn.ENGINE_MEDIA3.equals(previewEngine)
                && (StartLogic.decodingFailedLabel(
                        previewLastError)
                    || StartLogic.greenPictureLabel(
                            previewLastError));
        boolean previewFlipAvailable = StartLogic
                .hangAudioFlip(previewEffMime, false,
                        previewAudioDecoder);
        int previewDecodeStep = previewDecodeFailed
                && StartLogic.greenPictureLabel(
                        previewLastError)
                ? StartLogic.greenMatrixStep(
                        previewActualVideoSw,
                        previewMpegFlipDone,
                        previewAudioFlipBackDone,
                        store.setting("video_decoder", "Auto"),
                        previewFlipAvailable)
                : previewDecodeFailed
                ? StartLogic.decodingMatrixStep(
                        previewSafePlayer,
                        previewActualVideoSw,
                        previewMpegFlipDone,
                        previewAudioFlipBackDone,
                        store.setting("video_decoder", "Auto"),
                        previewFlipAvailable)
                : StartLogic.DECODE_STEP_NONE;
        boolean previewDecodeActive = previewDecodeFailed;
        boolean previewFlipBackStep = !previewDecodeActive
                &&
                Learn.ENGINE_MEDIA3.equals(previewEngine)
                && StartLogic.audioFlipBackStep(
                        StartLogic.droppedLabel(previewLastError)
                                || (hang && StartLogic
                                        .videoMaterialLabel(
                                                previewLastError))
                                || (previewAudioSuspect
                                    && !previewAudioTrackSuspect),
                        previewSafePlayer,
                        previewActualVideoSw,
                        previewMpegFlipDone,
                        previewAudioFlipBackDone,
                        previewEffMime, previewAudioDecoder,
                        previewSwAudio);
        if (previewFlipBackStep)
            previewAudioSuspect = true;
        boolean previewMp3Hang =
                Learn.ENGINE_MEDIA3.equals(previewEngine)
                && !previewDecodeActive
                && !previewFlipBackStep
                && !StartLogic.swDropPreemptsAudioFlip(
                        StartLogic.droppedLabel(previewLastError),
                        previewSwDropSuspect,
                        previewActualVideoSw,
                        store.setting("video_decoder", "Auto"))
                && !StartLogic.hwDropPreemptsAudioFlip(
                        StartLogic.droppedLabel(previewLastError),
                        previewDecoderSuspect,
                        previewActualVideoSw, previewSafePlayer,
                        store.setting("video_decoder", "Auto"))
                && StartLogic.previewAudioFlip(
                        previewLastError,
                        previewEffMime,
                        previewMpegFlipDone,
                        previewAudioDecoder,
                        previewAudioSuspect,
                        previewAudioTrackSuspect);
        // One variable at a time (fullscreen twin):
        // dropped/hang in full preview first goes
        // plain/safe with SAME audio clock; flip
        // unspent, safe still failing flips inside
        // safe. Decoder crash flips+safe at once.
        boolean previewSafeSameAudio = previewMp3Hang
                && StartLogic.safeSameAudioFirst(
                        previewSafePlayer,
                        previewAudioSuspect
                        && !previewAudioTrackSuspect
                        && !StartLogic.droppedLabel(
                                previewLastError)
                        && !StartLogic.rendererHangLabel(
                                previewLastError),
                        previewAudioDecoder, previewEffMime,
                        StartLogic.droppedLabel(
                                previewLastError));
        if (previewMp3Hang) {
            previewDecoderSuspect = false;
            previewSwDropSuspect = false;
            previewAudioSuspect = true;
            if (!previewSafeSameAudio)
                previewMpegFlipDone = true;
        }
        boolean previewMaterial = hang
                && !previewMp3Hang
                && StartLogic.videoMaterialLabel(
                        previewLastError);
        // MPEG flip claimed this retry: no drop step
        // beside it, or SW/safe preempted the flip and
        // the same audio mode kept dropping.
        int dropStep = !frozenForm && !previewMp3Hang
                && !previewDecodeActive
                && !previewFlipBackStep
                && Learn.ENGINE_MEDIA3.equals(previewEngine)
                ? previewMaterial
                    && !previewLastError.contains(
                            "decoder cannot keep up")
                    ? StartLogic.materialRecoveryStep(true,
                            previewSafePlayer,
                            previewActualVideoSw,
                            store.setting("video_decoder",
                                    "Auto"),
                            StartLogic.formPinned(
                                    previewPinnedFmt,
                                    previewFmt),
                            previewMpegFlipDone,
                            previewAudioFlipBackDone)
                    : StartLogic.dropRecoveryStep(
                            previewLastError.contains(
                                    "decoder cannot keep up"),
                            previewSafePlayer,
                            previewActualVideoSw,
                            store.setting("video_decoder",
                                    "Auto"),
                            previewSwDropSuspect,
                            previewDecoderSuspect,
                            StartLogic.formPinned(
                                    previewPinnedFmt,
                                    previewFmt),
                            previewMpegFlipDone,
                            previewAudioFlipBackDone)
                : StartLogic.DROP_STEP_NONE;
        boolean dropSafeFallback =
                dropStep == StartLogic.DROP_STEP_SAFE_HW
                || dropStep == StartLogic.DROP_STEP_SAFE_SW
                || dropStep == StartLogic.DROP_STEP_SW;
        boolean dropFormFallback =
                dropStep == StartLogic.DROP_STEP_FORM;
        boolean swDropFallback = dropSafeFallback;
        if (swDropFallback) previewAudioSuspect = false;
        boolean previewTunneling = Learn.tunnelingSetting(store)
                && !previewTunnelingOff
                && !previewSwAudio && !previewVideoSw;
        boolean sinkSuspect = previewTunneling
                || (store.settingBool("passthrough", false)
                        && !previewPassthroughOff);
        boolean tunnelingFallback = !frozenForm
                && !previewDecodeActive
                && !previewMp3Hang && !previewFlipBackStep
                && !swDropFallback
                && (previewDecoderSuspect
                || previewAudioSuspect)
                && sinkSuspect
                && !previewLastError.contains(
                        "audio renderer hang")
                && !(previewTunnelingOff && previewPassthroughOff)
                && Learn.ENGINE_MEDIA3.equals(previewEngine);
        if (tunnelingFallback) {
            previewTunnelingOff = true;
            previewPassthroughOff = true;
            // Renderer hang: bundle SW video into this
            // retry (tunneling+SW+audio fits the 3).
            if (previewLastError.contains("renderer hang")
                    && !previewLastError.contains(
                            "audio renderer hang")
                    && !previewVideoSw
                    && StartLogic.videoSwFlipAllowed(
                            store.setting("video_decoder",
                                    "Auto")))
                previewVideoSw = true;
            // AudioTrack rejected while tunneling was on:
            // this box cannot tunnel, learn device-wide
            // (same rule as fullscreen; passthrough on must
            // not block learning, tunneling off must not
            // learn it).
            if (StartLogic.learnTunnelingBroken(
                    previewAudioTrackSuspect, previewTunneling))
                Learn.rememberTunnelingBroken(store);
        }
        boolean decoderFallback = !frozenForm
                && !previewDecodeActive
                && !previewMp3Hang && !previewFlipBackStep
                && previewDecoderSuspect
                && dropStep != StartLogic.DROP_STEP_FORM
                && !swDropFallback
                && !tunnelingFallback
                && !previewVideoSw
                && StartLogic.videoSwFlipAllowed(
                        store.setting("video_decoder", "Auto"))
                && Learn.ENGINE_MEDIA3.equals(previewEngine);
        // Hang with SW unavailable (forced Hardware) or
        // already done: the next material suspect is
        // audio, not form/UA. Detection set decoder
        // suspect whenever video was not yet SW, so
        // forced-HW fell through to a form flip.
        if (hang && previewDecoderSuspect
                && !tunnelingFallback && !decoderFallback)
            previewAudioSuspect = true;
        previewDecoderSuspect = false;
        if (decoderFallback) {
            previewVideoSw = true;
            // Learned only after healthy advancing.
        }
        // Software decoder cannot keep up (dropped burst):
        // back to hardware + unlearn SW, bundle audio flip
        // (else safe) so a HW attempt that hung before the
        // SW flip is not repeated identical. Hang label
        // already suppresses form/UA; safe step below must
        // not preempt this flip and keep the dropping SW.
        previewSwDropSuspect = false;
        if (swDropFallback) {
            if (previewActualVideoSw && dropStep
                    == StartLogic.DROP_STEP_SAFE_HW)
                Learn.forgetVideoSw(store, previewItem.key());
            previewVideoSw = dropStep
                    == StartLogic.DROP_STEP_SAFE_SW
                    || dropStep == StartLogic.DROP_STEP_SW;
            previewTunnelingOff = true;
            previewPassthroughOff = true;
            previewSafePlayer = true;
            previewSafeDone = true;
            // Plain HW/SW SAME actual audio clock (full-
            // screen twin): bundling previewAudioFlip=true
            // changed video+audio together and spent the
            // flip untested. Preserve actual mode-vs-
            // setting; flip stays for the HW attempt.
            boolean settingSwAudio = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            previewAudioFlip = StartLogic.actualSwAudio(
                    previewAudioDecoder,
                    settingSwAudio != previewAudioFlip)
                    != settingSwAudio;
            previewBundledAudioFlip = false;
            previewCushionMs = StartLogic.dropSafeCushionMs(
                    previewCushionMs > 0 ? previewCushionMs
                            : StartLogic.PREVIEW_CUSHION_MS,
                    Learn.manualBufferMs(store) > 0);
        }
        if (previewDecodeActive
                && previewDecodeStep
                        != StartLogic.DECODE_STEP_NONE) {
            boolean settingSwAudio = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            boolean targetSwAudio;
            if (previewDecodeStep
                    == StartLogic.DECODE_STEP_FLIP_AUDIO) {
                previewMpegFlipDone = true;
                targetSwAudio = StartLogic
                        .audioFlipToSwAudio(
                                previewAudioDecoder,
                                previewEffMime,
                                previewSwAudio);
            } else if (previewDecodeStep
                    == StartLogic.DECODE_STEP_FLIP_BACK) {
                previewAudioFlipBackDone = true;
                targetSwAudio = StartLogic
                        .audioFlipToSwAudio(
                                previewAudioDecoder,
                                previewEffMime,
                                previewSwAudio);
            } else {
                targetSwAudio = StartLogic.actualSwAudio(
                        previewAudioDecoder, previewSwAudio);
                if (!previewFlipAvailable
                        && previewDecodeStep != StartLogic
                                .DECODE_STEP_PLAIN_SAME)
                    previewMpegFlipDone = true;
            }
            if (previewDecodeStep
                    == StartLogic.DECODE_STEP_PLAIN_SW)
                previewVideoSw = true;
            else if (previewDecodeStep
                    == StartLogic.DECODE_STEP_PLAIN_HW) {
                previewVideoSw = false;
                Learn.forgetVideoSw(store,
                        previewItem.key());
            } else if (previewDecodeStep
                    == StartLogic.DECODE_STEP_PLAIN_SAME
                    && StartLogic.videoSwFlipAllowed(
                            store.setting("video_decoder",
                                    "Auto")))
                previewVideoSw = false;
            previewAudioFlip = targetSwAudio
                    != settingSwAudio;
            // Exact clock preserved: safe build must not
            // re-force FFmpeg over the matrix target.
            previewSafeSameAudioDone = true;
            previewSafePlayer = true;
            previewSafeDone = true;
            previewBundledAudioFlip = false;
            previewTunnelingOff = true;
            previewPassthroughOff = true;
            previewCushionMs = StartLogic.dropSafeCushionMs(
                    previewCushionMs > 0 ? previewCushionMs
                            : StartLogic.PREVIEW_CUSHION_MS,
                    Learn.manualBufferMs(store) > 0);
        }
        // Audio decoder rejected this channel: flip platform
        // <-> FFmpeg once (counts in the 3), same engine,
        // carried into fullscreen via previewSwAudio. Form
        // flip waits, like the video-decoder fallback.
        boolean audioFlipBack = previewFlipBackStep
                || (previewAudioFlip
                && StartLogic.bundledFlipBackAllowed(
                        previewBundledAudioFlip,
                        previewAudioFlipBackDone));
        boolean audioFallback = !frozenForm
                && !previewDecodeActive
                && previewAudioSuspect
                && (previewMp3Hang || audioFlipBack
                        || previewUnsupportedFlipDone
                        || (!previewAudioFlip
                            && !previewMpegFlipDone
                            && !previewAudioFlipBackDone
                            && !previewSafeDone))
                && !decoderFallback
                && !swDropFallback && !dropFormFallback
                && !tunnelingFallback
                && Learn.ENGINE_MEDIA3.equals(previewEngine);
        previewAudioSuspect = false;
        previewAudioTrackSuspect = false;
        if (audioFallback && previewFlipBackStep) {
            // Fourth safe combo: clock back inside safe
            // SW, mode-vs-setting from actual decoder.
            boolean settingSw = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            previewAudioFlip = StartLogic
                    .audioFlipToSwAudio(previewAudioDecoder,
                            previewEffMime, previewSwAudio)
                    != settingSw;
            previewBundledAudioFlip = false;
            previewAudioFlipBackDone = true;
            previewPassthroughOff = true;
            previewTunnelingOff = true;
        } else if (audioFallback && previewMp3Hang) {
            // Bundle plain/safe into the flip (fullscreen
            // twin): flip alone kept tee/Normalize/cushion
            // extras and flipped platform MP3 still hung.
            previewSafePlayer = true;
            previewSafeDone = true;
            previewCushionMs = StartLogic.dropSafeCushionMs(
                    previewCushionMs > 0 ? previewCushionMs
                            : StartLogic.PREVIEW_CUSHION_MS,
                    Learn.manualBufferMs(store) > 0);
            // Flip from the decoder actually running:
            // Auto MP2 already ran FFmpeg under ON, so
            // toggling the label changed nothing.
            // previewAudioFlip is mode-vs-setting.
            boolean settingSw = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            if (previewSafeSameAudio)
                previewSafeSameAudioDone = true;
            previewAudioFlip = previewSafeSameAudio
                    ? StartLogic.actualSwAudio(
                            previewAudioDecoder,
                            settingSw != previewAudioFlip)
                            != settingSw
                    : StartLogic.audioFlipToSwAudio(
                            previewAudioDecoder,
                            previewEffMime,
                            settingSw != previewAudioFlip)
                            != settingSw;
            previewBundledAudioFlip = false;
            previewPassthroughOff = true;
            previewTunnelingOff = true;
        } else if (audioFallback && audioFlipBack) {
            previewAudioFlip = false;
            previewBundledAudioFlip = false;
            previewAudioFlipBackDone = true;
            previewPassthroughOff = true;
            previewTunnelingOff = true;
        } else if (audioFallback)
            previewAudioFlip = true;
        // Hang final material step: plain safe player.
        // After safe, remaining retry reconnects the same
        // material (form/UA suppressed below), exactly 3.
        boolean safeFallback = !dropSafeFallback
                && !previewDecodeActive
                && !dropFormFallback
                && StartLogic.previewHangSafeStep(
                hang, Learn.ENGINE_MEDIA3.equals(previewEngine),
                tunnelingFallback, decoderFallback || swDropFallback,
                audioFallback, previewSafeDone);
        if (safeFallback) {
            previewSafePlayer = true;
            previewSafeDone = true;
            previewCushionMs = StartLogic.dropSafeCushionMs(
                    previewCushionMs > 0 ? previewCushionMs
                            : StartLogic.PREVIEW_CUSHION_MS,
                    Learn.manualBufferMs(store) > 0);
            if (!previewMpegFlipDone) {
                previewAudioFlip = true; // flip spent
                previewMpegFlipDone = true;
            }
            previewBundledAudioFlip = false;
            previewTunnelingOff = true;
            previewPassthroughOff = true;
        }
        // UA rotation, same rule as fullscreen: HTTP auth/limit
        // (401/403/429/511) rotates the player name FIRST --
        // form flips with a rejected UA are wasted retries.
        boolean uaRotation = builtinFrozenUa
                || (!hang && !frozenForm
                && !builtinFrozenHold
                && previewUaRotations < 3
                && StartLogic.httpAuthOrLimit(previewHttpCode)
                && !decoderFallback && !audioFallback
                && !tunnelingFallback && !skipForm && !comboHandled
                && !safeFallback);
        // Built-in pinned form: combo gated off by the
        // pin and Built-in hides the HTTP code, so no
        // UA step ever ran (fullscreen rotates UA on
        // the pinned form). Material steps above keep
        // their ladder; rescue form keeps its escape.
        if (!uaRotation && !skipForm && !comboHandled
                && !rescueForm && !builtinFrozenHold
                && StartLogic.pinnedFormUaRotation(
                        Learn.ENGINE_BUILTIN.equals(
                                previewEngine),
                        StartLogic.formPinned(
                                previewPinnedFmt, previewFmt),
                        previewUaRotations, hang, frozenForm,
                        dropStep != StartLogic.DROP_STEP_NONE
                                || decoderFallback
                                || audioFallback
                                || tunnelingFallback
                                || safeFallback))
            uaRotation = true;
        // TS/HLS/MPEG first: retries try the other forms in
        // order (TS -> HLS -> MPEG -> bare), same engine,
        // only means only. All forms tried: revert to the
        // preferred form for remaining retries instead of
        // reconnecting an alternate that just failed (same
        // trap as fullscreen UA retries, Ahmed 2026-12-16).
        // Pin transport: generic/frozen/drop form flips
        // keep the rendered form; rescueForm (404/
        // container) and malformed revert may move it.
        if ((!hang || dropFormFallback) && !builtinFrozenHold && !safeFallback && !comboHandled && !decoderFallback && !audioFallback && !uaRotation
                && !tunnelingFallback && !skipForm && !previewFormBad
                && StartLogic.materialFormFlipAllowed(
                        previewPinnedFmt, previewFmt,
                        rescueForm)
                && (StartLogic.liveAltAllowed(lf) || rescueForm)) {
            int nf = rescueForm && applyPreviewDetectedFmt()
                    ? previewFmt
                    : Learn.ENGINE_BUILTIN.equals(previewEngine)
                    ? StartLogic.nextBuiltInLiveFmt(raw, lf,
                            previewFmt, previewFmtTried, allowed)
                    : rescueForm
                    ? StartLogic.nextRescueFmt(raw, lf,
                            previewFmt, previewFmtTried, true, allowed)
                    : StartLogic.nextLiveFmt(raw, lf,
                            previewFmt, previewFmtTried, allowed);
            if (nf >= 0) previewFmt = nf;
            else if (StartLogic.liveAltAllowed(lf)) {
                // Keep the alternate (HLS) form when the
                // preferred form already failed: reverting
                // spent UA retries on proven-dead TS.
                if (!StartLogic.keepAltFormForUa(true,
                        previewFmt, previewFmtTried[0])
                                && !StartLogic.formPinned(
                                        previewPinnedFmt, previewFmt))
                    previewFmt = 0;
                previewFormBad = true;
                // Forms exhausted: remaining retries rotate UA
                // on the preferred form instead of reconnecting
                // with the same rejected player name.
                if (previewUaRotations < 3) uaRotation = true;
            }
            // Rescue exhausted under "only": stay on the last
            // rescue form, never revert to the proven-bad one.
        } else if (!hang && !builtinFrozenHold && !safeFallback && !comboHandled && !decoderFallback && !audioFallback && !uaRotation
                && !tunnelingFallback && previewFmt != 0
                && previewFormBad
                && StartLogic.liveAltAllowed(lf)) {
            if (!StartLogic.keepAltFormForUa(true,
                    previewFmt, previewFmtTried[0])
                            && !StartLogic.formPinned(
                                    previewPinnedFmt, previewFmt))
                previewFmt = 0;
            if (previewUaRotations < 3) uaRotation = true;
        } else if (!hang && !builtinFrozenHold && !safeFallback && !comboHandled && !decoderFallback && !audioFallback && !uaRotation
                && !tunnelingFallback && previewFormBad
                && previewUaRotations < 3) {
            uaRotation = true;
        }
        if (frozenForm || dropFormFallback) uaRotation = false;
        if (uaRotation) {
            previewUaRotations++;
            if (previewUaIdx < 0) previewUaIdx = 0;
            previewUaIdx = StartLogic.nextUaIndex(
                    previewUaIdx);
        }
        schedulePreviewRetry();
    }

    /** One counted preview retry: neutral status, old
     *  connection released during backoff, generation-
     *  guarded restart. Delay is the test policy (old
     *  defaults 500/1500/3000 or 250/750/1500ms). */
    private void schedulePreviewRetry() {
        previewRetries++;
        Item it = previewItem;
        if (previewTitle != null) previewTitle.setText(
                it.name + "  \u00b7  "
                + StartLogic.retryStatus(
                        StartLogic.startProven(
                                previewReadyOnce,
                                previewRendered),
                        previewRetries, previewRetryForever(),
                        previewMaxReconnects())
                        .toLowerCase(java.util.Locale.US));
        stopPreviewMp(false);
        stopPreviewExo(false);
        previewRetryPending = true;
        final int gen = ++previewRetryGen;
        final long retryDelay = StartLogic
                .playerTestRetryDelayMs(ptCfg(),
                        previewRetries,
                        StartLogic.retryDelayMs(
                                previewHttpCode,
                                previewRetries,
                                System.nanoTime(),
                                Learn.ENGINE_BUILTIN.equals(
                                        previewEngine)
                                && !previewReadyOnce));
        previewRetryDeadlineMs =
                System.currentTimeMillis() + retryDelay;
        ui.postDelayed(() -> {
            if (gen != previewRetryGen) return;
            previewRetryPending = false;
            previewRetryDeadlineMs = 0;
            if (it.key().equals(previewKey)
                    && screen == SCR_HOME && tab == 0)
                playPreviewUrl(it);
        }, retryDelay);
    }

    /** One old-default UA rotation retry (preview). */
    private boolean previewOldUaStep() {
        if (previewUaRotations >= StartLogic
                .playerTestMaxUaRotations(ptCfg()))
            return false;
        previewUaRotations++;
        previewUaIdx = StartLogic.playerTestNextUaIndex(
                ptCfg(), Math.max(0, previewUaIdx));
        schedulePreviewRetry();
        return true;
    }

    /** Old-default preview ladder (fullscreen
     *  oldDefaultLadder twin): stall grows cushion,
     *  audio flip, UA on auth, form flip first retry,
     *  UA, plain+software+platform, UA, reconnect.
     *  Exactly 3 retries, no forever. */
    private void previewOldLadder(String raw, String lf,
            String allowed, boolean hang) {
        boolean media3 = Learn.ENGINE_MEDIA3.equals(
                previewEngine);
        if (previewLastError.contains("preview stall")
                || previewLastError.contains(
                        "playback stalled")
                || previewLastError.contains(
                        "audio stalled")) {
            if (Learn.manualBufferMs(store) <= 0)
                previewCushionMs = StartLogic
                        .growCushionOnStall(
                                previewCushionMs > 0
                                        ? previewCushionMs
                                        : StartLogic
                                                .PREVIEW_CUSHION_MS);
            schedulePreviewRetry();
            return;
        }
        if (media3 && previewAudioSuspect) {
            boolean settingSw = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            boolean curSw = settingSw != previewAudioFlip;
            boolean targetSw;
            if (previewSafePlayer) {
                // Plain is platform-only in the old
                // defaults: silent there exits to full
                // FFmpeg, the one audio step left.
                previewSafePlayer = false;
                previewSafeDone = false;
                targetSw = true;
            } else targetSw = !curSw;
            previewAudioFlip = targetSw != settingSw;
            previewSwAudio = targetSw;
            schedulePreviewRetry();
            return;
        }
        boolean rescue = previewContainerBad
                || (previewHttpCode == 404
                    && StartLogic.forcedFormDiffers(raw, lf,
                            previewFmt, true, allowed));
        previewContainerBad = false;
        if (!hang
                && StartLogic.httpAuthOrLimit(previewHttpCode)
                && previewUaRotations == 0
                && previewOldUaStep()) return;
        if (!hang && (previewRetries == 0 || rescue)
                && StartLogic.materialFormFlipAllowed(
                        previewPinnedFmt, previewFmt,
                        rescue)) {
            int nf = Learn.ENGINE_BUILTIN.equals(
                    previewEngine)
                    ? StartLogic.nextBuiltInLiveFmt(raw,
                            lf, previewFmt,
                            previewFmtTried, allowed)
                    : rescue
                    ? StartLogic.nextRescueFmt(raw, lf,
                            previewFmt, previewFmtTried,
                            true, allowed)
                    : StartLogic.nextLiveFmt(raw, lf,
                            previewFmt, previewFmtTried,
                            allowed);
            if (nf >= 0 && nf != previewFmt) {
                previewFmtTried[previewFmt] = true;
                previewFmt = nf;
                schedulePreviewRetry();
                return;
            }
        }
        if (!hang && previewUaRotations == 0
                && previewOldUaStep()) return;
        if (media3 && !previewSafePlayer) {
            previewSafePlayer = true;
            previewSafeDone = true;
            previewSafeSameAudioDone = true;
            previewTunnelingOff = true;
            previewPassthroughOff = true;
            boolean settingSw = StartLogic.swAudioFor(
                    false, store.setting("decoder",
                            StartLogic.DECODER_AUTO));
            previewAudioFlip = settingSw; // platform
            previewSwAudio = false;
            if (!previewVideoSw && StartLogic
                    .videoSwFlipAllowed(store.setting(
                            "video_decoder", "Auto")))
                previewVideoSw = true;
            schedulePreviewRetry();
            return;
        }
        if (previewOldUaStep()) return;
        schedulePreviewRetry();
    }

    /**
     * Stop preview playback; release=true also frees the player.
     * The reserved column itself stays put on Live (no list reflow);
     * only leaving Live / disabling preview gives the width back.
     */
    private void stopPreview(boolean release) {
        hidePreviewAudioLine();
        previewRendered = false;
        showPreviewStaleCover(); // stopped pane is black
        // No-op guard: this runs on every search keystroke; with
        // nothing previewing/scheduled it must not touch the
        // player, title or column (native stop can block).
        if (previewPlayer == null && previewMp == null
                && previewKey.isEmpty()
                && previewScheduledKey.isEmpty() && !release)
            return;
        // Browse-away stop retains dead/retry identity
        // under its own key: hover return must not grant
        // a fresh budget.
        // Retain count/worked/fatal on every stop path
        // (background release included); stash condition
        // keeps healthy stops from retaining anything.
        stashRetainedPreview();
        ui.removeCallbacks(previewStart);
        ui.removeCallbacks(previewTimeout);
        ui.removeCallbacks(previewStallCheck);
        ui.removeCallbacks(wheelPreviewCheck);
        wheelPendingItem = null;
        previewTimeoutDeadlineMs = 0;
        previewRetryDeadlineMs = 0;
        Posters.setPlaybackPaused(false);
        Learn.setPreviewActive(false);
        shrinkStreamStartYield();
        previewInRebuffer = false;
        previewMpBuffering = false;
        previewBuiltinBufferPct = -1;
        previewBuiltinHoldActive = false;
        previewRetryPending = false;
        previewRetryGen++; // pending retry runnable goes inert
        previewHealthySince = 0;
        previewDroppedTotal = 0;
        clearPreviewDropEvidence();
        previewBundledAudioFlip = false;
        previewAudioFlipBackDone = false;
        previewMpegFlipDone = false;
        previewSafeSameAudioDone = false;
        previewPinnedFmt = -1; // retained stash kept its pin
        previewDropSeeded = false;
        previewReadyAtMs = 0;
        previewScheduledKey = "";
        previewKey = "";
        refreshAppliedRows();
        previewUrl = "";
        previewRendered = false;
        previewRenderedAtMs = 0;
        previewCarriedRendered = false;
        previewReady = false;
        previewReadyOnce = false;
        previewStartedAtMs = 0; previewStartPosMs = 0;
        previewZapKey = ""; previewZapOpenAtNano = 0;
        stopPreviewMp(release);
        stopPreviewExo(release);
        if (previewTitle != null && screen == SCR_HOME && tab == 0)
            setTextIfChanged(previewTitle, "Select a channel to preview"
                    + "  ·  OK / click again for fullscreen");
        updatePreviewColumn();
    }

    /** Reserved preview column: right of the list, Live + enabled only. */
    private void updatePreviewColumn() {
        if (previewCol == null) return;
        boolean show = screen == SCR_HOME && tab == 0 && previewEnabled();
        int vis = show ? View.VISIBLE : View.GONE;
        // Only touch visibility on a real change: bindItems calls
        // this on every publish, and a redundant GONE/VISIBLE cycle
        // reflows the list beside the preview column.
        if (previewCol.getVisibility() != vis)
            previewCol.setVisibility(vis);
        if (previewMute != null && previewMute.getVisibility() != vis)
            previewMute.setVisibility(vis);
        if (previewFull != null && previewFull.getVisibility() != vis)
            previewFull.setVisibility(vis);
        if (previewBox != null && previewBox.getVisibility() != vis)
            previewBox.setVisibility(vis);
        updatePreviewChip();
    }

    @Override protected void onPause() {
        super.onPause();
        // Release focus with the preview. Opening
        // fullscreen pauses Main BEFORE PlayerActivity
        // resumes and re-requests, so the claim survives
        // the hand-over; Home/external get it clean.
        Ui.abandonAudioFocus(this);
        BugReport.clearListener(bugListener);
        saveUiState();
        // Release, not just stop: fullscreen (non-carry) or
        // another app opens its decoder next, and a stopped
        // preview player frees its hardware decoder only
        // asynchronously beside it (green/black frames).
        // Carry-over already nulled the fields, so the handed
        // player is untouched. Resume rebuilds preview.
        stopPreview(true);
    }

    private static long lastServersCheckAt;
    private boolean uiStateRestored;
    private String pendingQuranReciter = "", pendingQuranRecitation = "";
    private int pendingQuranLevel;

    /** Persist exact UI state (tab/category/search/scroll/Quran). */
    private void saveUiState() {
        try {
            if (screen == SCR_HOME) saveHomeState();
            // One batched apply, not ~20 (hang audit: each apply
            // rewrites the whole prefs file in onPause).
            java.util.Map<String, String> kv =
                    new java.util.HashMap<>();
            kv.put("ui_screen", String.valueOf(screen));
            kv.put("ui_tab", String.valueOf(tab));
            kv.put("ui_selcat", selCat == null ? "" : selCat);
            kv.put("ui_selspecial", String.valueOf(selSpecial));
            kv.put("ui_search", savedSearch);
            kv.put("ui_catsearch", savedCatSearch);
            kv.put("ui_itemfirst", String.valueOf(savedItemFirst));
            kv.put("ui_itemtop", String.valueOf(savedItemTop));
            kv.put("ui_catfirst", String.valueOf(savedCatFirst));
            kv.put("ui_cattop", String.valueOf(savedCatTop));
            kv.put("ui_itemsel", String.valueOf(savedItemSel));
            kv.put("ui_itemlast", String.valueOf(savedItemLast));
            kv.put("ui_catlast", String.valueOf(savedCatLast));
            kv.put("ui_baseoffset", String.valueOf(savedBaseOffset));
            kv.put("ui_qlevel", String.valueOf(quranLevel));
            kv.put("ui_qcatkind", String.valueOf(quranCatKind));
            kv.put("ui_qcatvalue", quranCatValue);
            kv.put("ui_qcatlabel", quranCatLabel);
            kv.put("ui_qreciter",
                    quranReciter == null ? "" : quranReciter.code);
            kv.put("ui_qrecitation",
                    quranRecitation == null ? "" : quranRecitation.code);
            kv.put("ui_qsearch", quranSearch == null ? ""
                    : quranSearch.getText().toString());
            store.setSettings(kv);
        } catch (Exception ignored) { }
    }

    /** @return true if previous screen was Quran. */
    private boolean restoreUiState() {
        try {
            String scr = store.setting("ui_screen", "");
            if (scr.isEmpty()) return false;
            tab = StartLogic.clampTab(Integer.parseInt(
                    store.setting("ui_tab", "0")));
            String sc = store.setting("ui_selcat", "");
            selCat = sc.isEmpty() ? null : sc;
            selSpecial = Integer.parseInt(
                    store.setting("ui_selspecial", "0"));
            savedSearch = store.setting("ui_search", "");
            savedCatSearch = store.setting("ui_catsearch", "");
            savedItemFirst = Integer.parseInt(
                    store.setting("ui_itemfirst", "0"));
            savedItemTop = Integer.parseInt(
                    store.setting("ui_itemtop", "0"));
            savedCatFirst = Integer.parseInt(
                    store.setting("ui_catfirst", "0"));
            savedCatTop = Integer.parseInt(
                    store.setting("ui_cattop", "0"));
            savedItemSel = Integer.parseInt(
                    store.setting("ui_itemsel", "-1"));
            savedItemLast = Integer.parseInt(
                    store.setting("ui_itemlast", "-1"));
            savedCatLast = Integer.parseInt(
                    store.setting("ui_catlast", "-1"));
            savedBaseOffset = Integer.parseInt(
                    store.setting("ui_baseoffset", "0"));
            restoreHomeState = true;
            uiStateRestored = true;
            pendingQuranLevel = StartLogic.clampLevel(Integer.parseInt(
                    store.setting("ui_qlevel", "0")));
            quranCatKind = Integer.parseInt(
                    store.setting("ui_qcatkind", "2"));
            quranCatValue = store.setting("ui_qcatvalue", "");
            quranCatLabel = store.setting("ui_qcatlabel", "Reciters");
            pendingQuranReciter = store.setting("ui_qreciter", "");
            pendingQuranRecitation =
                    store.setting("ui_qrecitation", "");
            return Integer.parseInt(scr) == SCR_QURAN;
        } catch (Exception e) {
            return false;
        }
    }

    /** Apply persisted Quran drill level once catalogue is ready. */
    private void applyPendingQuranState() {
        if (quranCat == null || pendingQuranLevel == QLV_LIST) return;
        Quran.Reciter rec = pendingQuranReciter.isEmpty() ? null
                : quranCat.reciterByCode.get(pendingQuranReciter);
        Quran.Recitation rc = pendingQuranRecitation.isEmpty() ? null
                : quranCat.recitationByCode.get(pendingQuranRecitation);
        pendingQuranLevel = QLV_LIST;
        if (rc != null) {
            quranReciter = rec != null ? rec
                    : quranCat.reciterByCode.get(rc.reciterCode);
            quranRecitation = rc;
            quranFromRecitations = quranReciter != null
                    && (quranCat.byReciter.get(quranReciter.code)
                            == null ? 0 : quranCat.byReciter
                            .get(quranReciter.code).size()) > 1;
            quranLevel = QLV_SURAHS;
        } else if (rec != null) {
            quranReciter = rec;
            quranLevel = QLV_RECITATIONS;
        } else return;
        quranBindCats();
        quranRebuildRows(false);
    }

    private final BugReport.Listener bugListener = summary -> {
        // Hang recovered: report appears automatically ONCE.
        // Every later capture this process / same hang code
        // stays in Settings > Error log, never pops again
        // (it appeared many times, Ahmed 2026-12-17).
        if (!isFinishing() && screen != SCR_BUG
                && BugReport.claimAutoShow(this))
            showBugReport();
    };

    @Override protected void onResume() {
        super.onResume();
        BugReport.setContext(tab==0?"Live":tab==1?"Movies"
                :tab==2?"Series":"Quran", "catalogue shown",
                previewEngine == null || previewEngine.isEmpty()
                        ? "none" : previewEngine);
        invalidateColsCache(); // settings may have changed away
        setItemsLoading(false, null); // Opening badge never stays
        BugReport.setListener(bugListener);
        // Player test changed in fullscreen MENU: retained
        // preview identity from the old material must not
        // win on the next press. The handed-back player
        // itself already runs the new material: adopt it.
        String ptSig = StartLogic.playerTestSig(ptCfg());
        if (lastPtSig != null && !lastPtSig.equals(ptSig)) {
            retainedPreviews.clear();
            retainedPreviewKey = "";
            previewEngineOverrideKey = "";
            previewEngineOverride = "";
        }
        lastPtSig = ptSig;
        // Preview FIRST: adopt/restart before any rebind,
        // updater or servers check competes with stream
        // start for CPU/bandwidth/main thread.
        boolean returned = adoptReturnedPlayer();
        if (Learn.takeSuppressPreviewReturn()) {
            // Sleep/error finish: preview must not restart.
            returned = true;
            expectPlayerReturn = false;
            stopPreview(true);
        }
        String returnKey = Learn.takeReturnKey();
        if (!returned && !returnKey.isEmpty()
                && screen == SCR_HOME && tab == 0
                && previewEnabled()) {
            // No player handed back: restart the channel
            // fullscreen finished on, never the old one.
            Item rit = null;
            for (Item x : shown)
                if (returnKey.equals(x.key())) { rit = x; break; }
            if (rit == null) rit = itemForKey(returnKey);
            if (rit != null && rit.kind == 0) {
                previewItem = rit;
                previewClickKey = returnKey;
                expectPlayerReturn = true;
            }
        }
        if (!returned && screen == SCR_HOME && tab == 0
                && previewItem != null && previewEnabled()) {
            if (expectPlayerReturn) {
                // Player could not hand back (Built-in / error /
                // movie): it releases in onDestroy, AFTER this
                // resume. Restarting preview instantly would open
                // a second connection beside the dying one.
                previewScheduledKey = previewItem.key();
                Learn.markStreamPreparing();
                Posters.setPlaybackPaused(true);
                Ui.prefetchDns(url0(previewItem));
                ui.removeCallbacks(previewStart);
                ui.postDelayed(previewStart,
                        StartLogic.PREVIEW_RETURN_DELAY_MS);
            } else schedulePreview(previewItem);
        }
        expectPlayerReturn = false;
        // Audio focus only for an audible preview that is
        // alive or starting; a dead/muted/absent preview
        // claims nothing and ducks nothing.
        if (!previewMutedEffective() && previewItem != null
                && screen == SCR_HOME && tab == 0
                && (previewAlive()
                    || !previewScheduledKey.isEmpty()))
            Ui.requestAudioFocus(this);
        Posters.setPaused(false);
        evictStaleSeriesProgress();
        if (screen == SCR_HOME) {
            // Favourite/resume/continue may have changed in player.
            // Star toggled there: Favourites count + rows must
            // match on Back (removed item must not stay listed).
            boolean favChanged = store.favVersion()
                    != lastFavVersion;
            lastFavVersion = store.favVersion();
            if (favChanged) {
                cachedFavCount = favCountFor(tab);
                applyCatFilter();
            }
            if (favChanged && selSpecial == 1) {
                preserveNextBind = true;
                String q = search == null ? ""
                        : search.getText().toString().trim();
                if (q.isEmpty()) refreshKeyItems();
                else doSearch(q);
            } else if (isGrid())
                notifyPreserving(itemGrid, gridAdapterInst);
            else notifyPreserving(itemList, itemAdapterInst);
            refreshStatusLine(null, progressSummary());
        } else if (screen == SCR_QURAN && quranStatus != null) {
            // "Opening…" never stays after returning from player.
            setTextIfChanged(quranStatus, quranStatusText());
        }
        Updater.onResume(this); // restore blocking update box if needed
        new Updater(this).resumeCheck(); // re-check if last check >15 min old
        // Servers.checkRemote has no throttle of its own: a
        // network fetch on EVERY resume (each return from the
        // player) competed with preview. 15 min is plenty for
        // a server-list update; first resume still checks.
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastServersCheckAt > 15 * 60_000L) {
            lastServersCheckAt = nowMs;
            Servers.checkRemote(this);
        }
        // Back from player: Android default focus lands on the
        // first tab (Live) even when Movies is selected, so Live
        // looked selected/focused. Restore focus to where the
        // user was: items/categories, else the SELECTED tab.
        // Focus is outline only (pillBg); selection is accent fill.
        ui.post(() -> {
            if (screen == SCR_HOME) {
                paintTabs();
                if (homeFocus == 1 && catList != null)
                    catList.requestFocus();
                else if (activeList() != null
                        && activeList().getVisibility() == View.VISIBLE)
                    activeList().requestFocus();
                else if (tab >= 0 && tab < tabBtns.size())
                    tabBtns.get(tab).requestFocus();
            } else if (screen == SCR_QURAN
                    && quranActiveList() != null)
                quranActiveList().requestFocus();
        });
    }

    // ---------- Login ----------
    private void showLogin() { showLogin(null); }

    private void showLogin(Account edit) {
        if (screen == SCR_HOME) saveHomeState();
        if (screen != SCR_LOGIN) loginReturn = screen;
        screen = SCR_LOGIN;
        LinearLayout root = col();
        Ui.contextClick(root, this::handleBack);
        root.setGravity(Gravity.CENTER);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 12));
        Ui.pad(card, this, 32);
        TextView title = Ui.text(this, "EgyMayor", 34, Ui.TXT, true);
        title.setText(new android.text.SpannableStringBuilder()
                .append("Egy", new android.text.style.ForegroundColorSpan(Ui.TXT), 0)
                .append("Mayor", new android.text.style.ForegroundColorSpan(Ui.ACCENT), 0)
                .append(" Stream", new android.text.style.ForegroundColorSpan(Ui.TXT), 0));
        TextView sub = Ui.text(this, "Your playlist. Your box. Nothing else.", 15, Ui.DIM, false);
        final java.util.List<Servers.Group> srvGroups = Servers.groups(this);
        final int[] srvSel = {-1}; // -1 custom, else group index
        Button srvBtn = Ui.button(this, "Server: Custom account");
        final String[] manualUrl = {null};
        Button urlBtn = Ui.button(this, "Connected URL: Fastest (auto)");
        urlBtn.setVisibility(View.GONE);
        EditText nameF = Ui.field(this, "Account name", false);
        EditText server = Ui.field(this, "Server  e.g. host:8080", false);
        EditText user = Ui.field(this, "Username", false);
        EditText pass = Ui.field(this, "Password (long-press to show)", true);
        EditText m3u = Ui.field(this, "…or M3U playlist URL", false);
        // URL speeds tested in background, serial per server.
        final java.util.Map<String, Long> urlSpeeds =
                new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.Map<String, String> urlStatus =
                new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicBoolean probing =
                new java.util.concurrent.atomic.AtomicBoolean();
        Runnable bgProbe = () -> {
            if (srvSel[0] < 0 || !probing.compareAndSet(false, true))
                return;
            Servers.Group g = srvGroups.get(srvSel[0]);
            String pu = user.getText().toString().trim();
            String pp = pass.getText().toString();
            if (pu.isEmpty() || pp.isEmpty()) { probing.set(false); return; }
            new Thread(() -> {
                for (String u : g.urls) {
                    Servers.Probe pr = Servers.probeInfo(u, pu, pp);
                    urlSpeeds.put(u, pr.ms);
                    if (!pr.status.isEmpty())
                        urlStatus.put(u, pr.status);
                }
                probing.set(false);
            }, "url-bg").start();
        };

        if (edit != null) {
            nameF.setText(edit.name);
            // Built-in account: never put its full URL in the
            // (hidden) server field -- switching to Custom in
            // the picker would reveal it in full.
            if (Servers.groupFor(this, edit) == null) {
                server.setText(edit.server);
                m3u.setText(edit.m3u);
            }
            user.setText(edit.user); pass.setText(edit.pass);
            String editLabel = Api.accountLabel(db.meta(edit.id));
            sub.setText("Edit account — order and lists stay."
                    + (editLabel.isEmpty() ? ""
                            : "  " + editLabel));
            // Existing account integration: detect its built-in
            // group (URL match first, then name) and show it as
            // that group, not Custom, with masked connected URL.
            Servers.Group eg = Servers.groupFor(this, edit);
            if (eg != null) {
                srvSel[0] = srvGroups.indexOf(eg);
                srvBtn.setText("Server: " + Servers.displayName(eg)
                        + "  connected " + Servers.mask(edit.server)
                        + " +" + (eg.urls.size() - 1) + " more");
                server.setVisibility(View.GONE);
                m3u.setVisibility(View.GONE);
                urlBtn.setVisibility(View.VISIBLE);
                urlBtn.setText("Connected URL: "
                        + Servers.mask(edit.server) + " (tap to change)");
                bgProbe.run();
            }
        }
        urlBtn.setOnClickListener(v -> {
            if (srvSel[0] < 0) return;
            Servers.Group g = srvGroups.get(srvSel[0]);
            java.util.List<String> sorted =
                    new java.util.ArrayList<>(g.urls);
            // The URL the saved account uses NOW (Ahmed photo
            // 2026-12-20: list marked only Fastest (auto), so
            // which one is connected was unanswerable). A
            // pending pick is Selected, not Connected, until
            // Save actually connects it.
            String connectedUrl = null;
            if (edit != null)
                for (String u : g.urls)
                    if (StartLogic.sameServerUrl(edit.server, u)) {
                        connectedUrl = u;
                        break;
                    }
            final String connUrl = connectedUrl;
            String[] opts = new String[g.urls.size() + 1];
            java.util.Map<String, Long> shownSpeeds =
                    new java.util.HashMap<>();
            java.util.Map<String, String> shownStatus =
                    new java.util.HashMap<>();
            android.app.AlertDialog[] dlg =
                    new android.app.AlertDialog[1];
            android.widget.ArrayAdapter<String>[] adRef =
                    new android.widget.ArrayAdapter[1];
            // One label builder for open / pick / each probe
            // result / final speed sort, so the Connected
            // marker can never be dropped by a rebuild.
            Runnable rebuildOpts = () -> {
                opts[0] = "Fastest URL (auto)"
                        + (manualUrl[0] == null
                                ? "  \u00b7  current setting" : "");
                for (int i = 0; i < sorted.size(); i++) {
                    String u = sorted.get(i);
                    boolean conn = u.equals(connUrl);
                    boolean sel = u.equals(manualUrl[0]);
                    Long ms = shownSpeeds.get(u);
                    opts[i + 1] = StartLogic.urlRowPrefix(conn, sel)
                            + (i + 1) + ". " + Servers.mask(u)
                            + (ms == null ? ""
                                    : ms >= 0 ? String.format(
                                            java.util.Locale.US,
                                            "  \u00b7  %.2fs",
                                            ms / 1000.0)
                                    : "  \u00b7  "
                                            + (StartLogic
                                                    .accountExpired(
                                                            shownStatus
                                                                    .get(u),
                                                            "")
                                                    ? "expired"
                                                    : "failed"))
                            + StartLogic.urlRowSuffix(conn, sel);
                }
                if (adRef[0] == null) return;
                // Notify must not sync-jump a wheel-scrolled
                // list to the stale selection at the top.
                android.widget.ListView lv = dlg[0] == null ? null
                        : dlg[0].getListView();
                int f = lv == null ? 0
                        : lv.getFirstVisiblePosition();
                int l = lv == null ? -1
                        : lv.getLastVisiblePosition();
                int s = lv == null ? -1
                        : lv.getSelectedItemPosition();
                View ch = lv == null ? null : lv.getChildAt(0);
                int tp = ch == null ? 0
                        : ch.getTop() - lv.getPaddingTop();
                View sch = lv == null ? null
                        : lv.getChildAt(s - f);
                int sTp = sch == null ? tp
                        : sch.getTop() - lv.getPaddingTop();
                adRef[0].notifyDataSetChanged();
                if (lv != null) {
                    int anchor = ScrollLogic.notifyAnchor(
                            f, l, s, opts.length);
                    if (anchor >= 0)
                        lv.setSelectionFromTop(anchor,
                                anchor == s ? sTp : tp);
                }
            };
            rebuildOpts.run();
            android.widget.ArrayAdapter<String> ad =
                    new android.widget.ArrayAdapter<String>(this,
                            android.R.layout
                                    .simple_list_item_single_choice,
                            opts) {
                        @Override public View getView(int pos,
                                View convert,
                                android.view.ViewGroup parent) {
                            View row = super.getView(pos, convert,
                                    parent);
                            if (row instanceof TextView) {
                                TextView t = (TextView) row;
                                boolean conn = pos > 0
                                        && pos - 1 < sorted.size()
                                        && sorted.get(pos - 1)
                                                .equals(connUrl);
                                boolean sel = pos > 0
                                        && pos - 1 < sorted.size()
                                        && sorted.get(pos - 1)
                                                .equals(manualUrl[0]);
                                boolean dead = pos > 0
                                        && opts[pos].contains(
                                                "\u00b7  failed")
                                        || pos > 0 && opts[pos]
                                                .contains(
                                                        "\u00b7  expired");
                                t.setTextColor(conn ? Ui.ACCENT
                                        : dead && !sel ? Ui.DIM
                                        : Ui.TXT);
                                t.setTypeface(pos == 0 || conn
                                                || sel
                                        ? android.graphics.Typeface
                                                .DEFAULT_BOLD
                                        : android.graphics.Typeface
                                                .DEFAULT);
                                t.setMinHeight(Ui.dp(
                                        MainActivity.this, 42));
                                t.setPadding(Ui.dp(
                                                MainActivity.this,
                                                18),
                                        Ui.dp(MainActivity.this, 5),
                                        Ui.dp(MainActivity.this,
                                                18),
                                        Ui.dp(MainActivity.this,
                                                5));
                            }
                            return row;
                        }
                    };
            adRef[0] = ad;
            int checkedUrl = manualUrl[0] == null ? 0
                    : g.urls.indexOf(manualUrl[0]) + 1;
            Servers.Group editGroup = edit == null ? null
                    : Servers.groupFor(this, edit);
            String dlgTitle = "Change connected URL \u2014 " + g.id
                    + (connUrl == null && editGroup != null
                                    && editGroup.id.equals(g.id)
                            ? "\nConnected: "
                                    + Servers.mask(edit.server)
                                    + " (not in list)" : "");
            dlg[0] = Ui.showPlain(Ui.dialog(this)
                    .setTitle(dlgTitle)
                    .setSingleChoiceItems(ad, checkedUrl,
                            (d, w) -> {
                        manualUrl[0] = w == 0 ? null
                                : sorted.get(w - 1);
                        // Auto pick: Connected only when this
                        // group is the saved account's own.
                        // Add / another group: nothing is
                        // connected there yet, so Selected
                        // (audit 2026-12-20).
                        urlBtn.setText(manualUrl[0] == null
                                ? connUrl != null
                                        ? "Connected URL: "
                                                + Servers.mask(connUrl)
                                                + " \u00b7 auto fastest"
                                        : editGroup != null
                                                && editGroup.id
                                                        .equals(g.id)
                                                ? "Connected URL: "
                                                + Servers.mask(
                                                        edit.server)
                                                + " (not in list)"
                                                + " \u00b7 auto fastest"
                                                : "Selected URL: "
                                                + "Fastest (auto)"
                                : "Selected URL: "
                                        + Servers.mask(manualUrl[0])
                                        + " (tap to change)");
                        rebuildOpts.run();
                        android.widget.ListView lv =
                                dlg[0] == null ? null
                                        : dlg[0].getListView();
                        if (lv != null)
                            lv.setItemChecked(w, true);
                    }));
            // Dialog styling restyles visible rows once after
            // show; rebind after it so Connected accent/bold
            // and compact rows are what Ahmed actually sees.
            android.widget.ListView shownLv = dlg[0].getListView();
            if (shownLv != null)
                shownLv.post(rebuildOpts);
            // Probe each URL one by one, fill in response speed.
            String pu = user.getText().toString().trim();
            String pp = pass.getText().toString();
            if (pu.isEmpty() || pp.isEmpty())
                Toast.makeText(this,
                        "Enter username/password first to test speed",
                        Toast.LENGTH_LONG).show();
            if (!pu.isEmpty() && !pp.isEmpty()) new Thread(() -> {
                // Retest every open: never reuse old failed.
                urlSpeeds.clear();
                java.util.Map<String, Long> speeds =
                        new java.util.HashMap<>();
                // One by one only (Ahmed); background results
                // already cached are reused instantly.
                for (String u : g.urls) {
                    if (!speeds.containsKey(u)) {
                        Servers.Probe pr =
                                Servers.probeInfo(u, pu, pp);
                        long ms = pr.ms;
                        speeds.put(u, ms);
                        urlSpeeds.put(u, ms);
                        if (!pr.status.isEmpty())
                            urlStatus.put(u, pr.status);
                        // Show each result immediately, not late.
                        final String fu = u; final long fms = ms;
                        final String fst = pr.status;
                        ui.post(() -> {
                            shownSpeeds.put(fu, fms);
                            if (fst != null && !fst.isEmpty())
                                shownStatus.put(fu, fst);
                            rebuildOpts.run();
                        });
                    }
                }
                // Auto order by speed: fastest first, failed
                // last. Sort on the UI thread after capturing
                // the selected URL by identity: the old row
                // number names a different URL after reordering,
                // and a wheel-scrolled list (stale selection at
                // the top) must not jump back to the top.
                ui.post(() -> {
                    android.widget.ListView lv = dlg[0] == null
                            ? null : dlg[0].getListView();
                    int sel = lv == null ? -1
                            : lv.getSelectedItemPosition();
                    int first = lv == null ? 0
                            : lv.getFirstVisiblePosition();
                    int last = lv == null ? -1
                            : lv.getLastVisiblePosition();
                    View fch = lv == null ? null : lv.getChildAt(0);
                    int top = fch == null ? 0
                            : fch.getTop() - lv.getPaddingTop();
                    String selUrl = sel > 0 && sel - 1 < sorted.size()
                            ? sorted.get(sel - 1) : null;
                    View sch = lv == null ? null
                            : lv.getChildAt(sel - first);
                    int selTop = sch == null ? -1
                            : sch.getTop() - lv.getPaddingTop();
                    java.util.Collections.sort(sorted, (a, b) -> {
                        long x = speeds.get(a) == null ? -1L
                                : speeds.get(a);
                        long y = speeds.get(b) == null ? -1L
                                : speeds.get(b);
                        if (x < 0 && y < 0) return 0;
                        if (x < 0) return 1;
                        if (y < 0) return -1;
                        return Long.compare(x, y);
                    });
                    // Labels rebuilt by identity after sorting:
                    // Connected/Selected markers and expired
                    // (not just failed) survive the reorder.
                    rebuildOpts.run();
                    if (lv != null) {
                        int applied = manualUrl[0] == null ? 0
                                : sorted.indexOf(manualUrl[0]) + 1;
                        if (applied > 0)
                            lv.setItemChecked(applied, true);
                        else lv.setItemChecked(0, true);
                        if (ScrollLogic.selInWindow(first, last,
                                sel)) {
                            int at = selUrl == null ? 0
                                    : sorted.indexOf(selUrl) + 1;
                            if (selTop >= 0)
                                lv.setSelectionFromTop(
                                        Math.max(0, at), selTop);
                            else Ui.selectInPlace(lv,
                                    Math.max(0, at));
                        } else {
                            lv.setSelectionFromTop(
                                    ScrollLogic.restoreFirst(first,
                                            opts.length), top);
                        }
                    }
                });
            }, "url-speeds").start();
        });
        srvBtn.setOnClickListener(v -> {
            String[] opts = new String[srvGroups.size() + 1];
            opts[0] = (srvSel[0] < 0 ? "\u25cf " : "")
                    + "Custom account";
            for (int i = 0; i < srvGroups.size(); i++) {
                Servers.Group gg = srvGroups.get(i);
                opts[i + 1] = (srvSel[0] == i ? "\u25cf " : "")
                        + Servers.displayName(gg) + "  "
                        + Servers.mask(gg.urls.get(0)) + " +"
                        + (gg.urls.size() - 1) + " more";
            }
            Ui.showCyclic(Ui.dialog(this).setTitle("Select server")
                    .setSingleChoiceItems(opts, srvSel[0] + 1,
                            (d, w) -> {
            srvSel[0] = w - 1;
            manualUrl[0] = null;
            if (srvSel[0] < 0) {
                srvBtn.setText("Server: Custom account");
                // A built-in URL must never surface in the
                // now-visible custom field.
                for (Servers.Group gg : srvGroups)
                    if (gg.urls.contains(
                            server.getText().toString().trim()))
                        server.setText("");
                server.setVisibility(View.VISIBLE);
                m3u.setVisibility(View.VISIBLE);
                urlBtn.setVisibility(View.GONE);
            } else {
                Servers.Group g = srvGroups.get(srvSel[0]);
                // Back on the saved account's own group: the
                // connected URL is still edit.server, not the
                // group's first URL (audit 2026-12-20). Any
                // other group / Add: Selected, not Connected.
                Servers.Group eg = edit == null ? null
                        : Servers.groupFor(this, edit);
                boolean own = eg != null && eg.id.equals(g.id);
                srvBtn.setText("Server: " + Servers.displayName(g)
                        + (own ? "  connected "
                                + Servers.mask(edit.server)
                                : " " + Servers.mask(g.urls.get(0)))
                        + " +" + (g.urls.size() - 1) + " more");
                server.setVisibility(View.GONE);
                m3u.setVisibility(View.GONE);
                urlBtn.setVisibility(View.VISIBLE);
                urlBtn.setText(own
                        ? "Connected URL: "
                                + Servers.mask(edit.server)
                                + " \u00b7 auto fastest"
                        : "Selected URL: Fastest (auto)");
                // Always follow selected group (was: Hydra stuck
                // when cycling to N). User can edit after.
                if (edit != null && NameLogic.isVariant(edit.name, g.id))
                    nameF.setText(edit.name);
                else {
                    java.util.List<String> taken = new ArrayList<>();
                    for (Account a : store.accounts())
                        if (edit == null || !a.id.equals(edit.id))
                            taken.add(a.name);
                    nameF.setText(NameLogic.unique(g.id, taken));
                }
            }
                    }));
        });
        status = Ui.text(this, "", 15, Ui.ERR, false);
        Button go = Ui.primaryButton(this,
                edit == null ? "Connect" : "Save account");
        go.setOnClickListener(v -> {
            if (srvSel[0] >= 0) {
                Servers.Group g = srvGroups.get(srvSel[0]);
                String u = user.getText().toString().trim();
                String pw = pass.getText().toString();
                if (u.isEmpty() || pw.isEmpty()) {
                    status.setText("Enter username and password for "
                            + g.id + ".");
                    return;
                }
                go.setEnabled(false);
                status.setText("Finding best " + g.id + " server…");
                new Thread(() -> {
                    String best = null;
                    String loginStatus = "", loginExpiry = "";
                    if (manualUrl[0] != null) {
                        Servers.Probe pr = Servers.probeInfo(
                                manualUrl[0], u, pw);
                        loginStatus = pr.status;
                        loginExpiry = pr.expiry;
                        if (pr.ms >= 0) best = manualUrl[0];
                    } else {
                        // Choose fastest server, one by one.
                        String[] f = Servers.fastest(g, u, pw);
                        best = f[0];
                        loginStatus = f[2]; loginExpiry = f[3];
                    }
                    final String chosen = best;
                    final String st = loginStatus, exp = loginExpiry;
                    ui.post(() -> {
                        go.setEnabled(true);
                        if (chosen == null) {
                            String label = StartLogic
                                    .accountStatusLabel(st, exp);
                            status.setText(label.contains("Expired")
                                    ? "Account expired"
                                            + (exp.isEmpty() ? "."
                                                    : " (" + exp + ").")
                                    : !label.isEmpty()
                                            ? "Account " + st
                                                    .toLowerCase(
                                                    java.util.Locale.US)
                                                    + "."
                                            : "No " + g.id
                                    + " server accepted this login. "
                                    + "Check username/password.");
                            return;
                        }
                        Account a = edit != null ? edit : new Account();
                        String nm = nameF.getText().toString().trim();
                        if (nm.isEmpty() || NameLogic.isVariant(nm, g.id)) {
                            java.util.List<String> taken = new ArrayList<>();
                            for (Account o : store.accounts())
                                if (edit == null || !o.id.equals(edit.id))
                                    taken.add(o.name);
                            // Keep this account's own U2 on edit.
                            a.name = edit != null && nm.equals(edit.name)
                                    ? nm : NameLogic.unique(g.id, taken);
                        } else a.name = nm;
                        a.server = chosen; a.user = u; a.pass = pw;
                        a.m3u = "";
                        acct = edit != null ? store.updateAccount(a)
                                : store.upsertAccount(a);
                        invalidateEpisodes();
                        serverFormats.remove(acct.id); // edited server
                        acctNames.remove(acct.id);
                        // Login just proved this status/expiry:
                        // store it now, or a renewed account keeps
                        // saying Expired until catalogue auth lands.
                        db.saveAccountMeta(acct.id, exp, st);
                        String saveLb = StartLogic
                                .accountStatusLabel(st, exp);
                        if (saveLb.isEmpty())
                            acctLabels.remove(acct.id);
                        else acctLabels.put(acct.id, saveLb);
                        allMode = false;
                        store.setActiveId(acct.id);
                        selCat = null; selSpecial = 0;
                        clearSavedHomeState();
                        // Add/Edit opened from Quran returns
                        // to Quran, like Back does.
                        if (loginReturn == SCR_QURAN) showQuran();
                        else showHome(true);
                        loadCatalogue(false,
                                java.util.Collections.singletonList(acct));
                    });
                }, "best-server").start();
                return;
            }
            Account a = new Account();
            if (edit != null) a.id = edit.id;
            a.name = nameF.getText().toString().trim();
            a.server = server.getText().toString().trim();
            a.user = user.getText().toString().trim();
            a.pass = pass.getText().toString();
            a.m3u = m3u.getText().toString().trim();
            if (!a.isM3u() && (a.server.isEmpty() || a.user.isEmpty())) {
                status.setText("Enter a server and username, or an M3U URL.");
                return;
            }
            if (a.base().startsWith("http://") && !a.isM3u())
                Toast.makeText(this, "Note: this server uses plain HTTP; your login travels unencrypted.",
                        Toast.LENGTH_LONG).show();
            boolean credsChanged = edit != null
                    && (!a.server.equals(edit.server)
                            || !a.user.equals(edit.user)
                            || !a.pass.equals(edit.pass)
                            || !a.m3u.equals(edit.m3u));
            acct = edit == null ? store.upsertAccount(a)
                    : store.updateAccount(a);
            invalidateEpisodes();
            serverFormats.remove(acct.id); // edited server
            acctNames.remove(acct.id);
            if (credsChanged) {
                // Old panel truth no longer applies to these
                // credentials; auth below re-learns it.
                db.saveAccountMeta(acct.id, "", "");
                acctLabels.remove(acct.id);
            }
            allMode = false;
            store.setActiveId(acct.id);
            selCat = null; selSpecial = 0; clearSavedHomeState();
            if (loginReturn == SCR_QURAN) showQuran();
            else showHome(true);
            // Credentials may have changed: force this account even
            // if its lists are inside the freshness TTL.
            loadCatalogue(false,
                    java.util.Collections.singletonList(acct));
        });
        Button imp = Ui.button(this, "Import accounts from file");
        imp.setOnClickListener(v -> importAccounts());
        card.addView(title); card.addView(sub);
        Button showPass = Ui.button(this, "Show password");
        // One toggle (Ui.togglePassword) for button AND
        // long-press, label always read back from the
        // field's real state: the two used to desync
        // (long-press showed, button still said Show).
        Runnable syncShowPass = () -> showPass.setText(
                Ui.passwordShown(pass)
                        ? "Hide password" : "Show password");
        showPass.setOnClickListener(v -> {
            Ui.togglePassword(pass);
            syncShowPass.run();
        });
        pass.setOnLongClickListener(v -> {
            Ui.togglePassword(pass);
            syncShowPass.run();
            return true;
        });
        java.util.List<View> loginViews = new ArrayList<>(
                java.util.Arrays.asList(srvBtn, urlBtn, nameF, server, user, pass, showPass, m3u, go, imp));
        Button backBtn = Ui.button(this, "← Back");
        backBtn.setOnClickListener(v -> handleBack());
        loginViews.add(backBtn);
        loginViews.add(status);
        for (View v : loginViews) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Math.min(Ui.dp(this, 520), getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 120)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 14);
            card.addView(v, lp);
        }
        root.addView(card);
        android.widget.ScrollView loginScroll =
                new android.widget.ScrollView(this);
        loginScroll.setFillViewport(true);
        loginScroll.addView(root);
        setContentView(loginScroll);
        noteCleanExitOnce();
        srvBtn.requestFocus();
        // Server drop list shows automatically (Ahmed).
        if (edit == null) srvBtn.post(() -> srvBtn.performClick());
    }

    /** Search field with a small ✕ INSIDE its end (Ahmed's request:
     *  no separate big Clear button; approved sample shows the ✕
     *  inside the field at all times). Mouse/touch clickable and
     *  D-pad focusable with explicit exits (left = field,
     *  right/down = caller's targets) so it never traps remote
     *  navigation. */
    private FrameLayout searchFieldBox(final EditText field,
                                       int nextRightId, int nextDownId) {
        return searchFieldBox(field, nextRightId, nextDownId, null);
    }

    private FrameLayout searchFieldBox(final EditText field,
                                       int nextRightId, int nextDownId,
                                       TextView count) {
        FrameLayout box = new FrameLayout(this);
        field.setPadding(Ui.dp(this, 14), Ui.dp(this, 7),
                Ui.dp(this, count == null ? 38 : 218),
                Ui.dp(this, 7)); // room for count + ✕
        box.addView(field, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 38)));
        final Button x = new Button(this);
        x.setId(View.generateViewId());
        x.setText("✕");
        x.setTextSize(13);
        x.setTextColor(Ui.DIM);
        x.setAllCaps(false);
        x.setSingleLine(true);
        x.setPadding(0, 0, 0, 0);
        x.setMinWidth(0); x.setMinimumWidth(0);
        x.setMinHeight(0); x.setMinimumHeight(0);
        x.setBackground(Ui.pillBg(this, false));
        x.setContentDescription("Clear search");
        x.setFocusable(true);
        x.setNextFocusLeftId(field.getId());
        if (nextRightId != View.NO_ID) x.setNextFocusRightId(nextRightId);
        x.setNextFocusDownId(nextDownId);
        x.setOnClickListener(v -> { field.setText(""); field.requestFocus(); });
        FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(
                Ui.dp(this, 30), Ui.dp(this, 30),
                Gravity.END | Gravity.CENTER_VERTICAL);
        xlp.rightMargin = Ui.dp(this, 4);
        box.addView(x, xlp);
        if (count != null) {
            // Count inside field, left of ✕ (sample); gold,
            // never focusable/clickable, query text stops
            // before it via field right padding above.
            count.setTextColor(Ui.GOLD);
            count.setClickable(false); count.setFocusable(false);
            FrameLayout.LayoutParams cntLp =
                    new FrameLayout.LayoutParams(
                            Ui.dp(this, 176), Ui.dp(this, 38),
                            Gravity.END | Gravity.CENTER_VERTICAL);
            cntLp.rightMargin = Ui.dp(this, 38);
            box.addView(count, cntLp);
        }
        // D-pad right from the field reaches the ✕ (always shown,
        // per approved sample); right from the ✕ reaches the next
        // control via nextRightId set above.
        x.setVisibility(View.VISIBLE);
        field.setNextFocusRightId(x.getId());
        return box;
    }

    /** Row-1 button: slimmer text/padding than Ui.button so all
     *  ten text-labelled controls fit one row at 1080p. */
    private Button headerBtn(String label) {
        Button b = Ui.button(this, label);
        b.setTextSize(11f); b.setSingleLine(true); b.setEllipsize(null);
        b.setPadding(Ui.dp(this, 2), Ui.dp(this, 4),
                Ui.dp(this, 2), Ui.dp(this, 4));
        b.setMinHeight(Ui.dp(this, 34));
        b.setMinimumHeight(Ui.dp(this, 34));
        return b;
    }

    /** One mouse/touch press clicks a tab, never two. Tabs are
     *  focusableInTouchMode, so Android spends the first press
     *  on focus and drops the click; Quran (no focus-select, so
     *  D-pad can pass through) then sat focused over Live
     *  content until a second press (Ahmed 2026-12-16). DOWN
     *  still focuses/presses normally (return false); UP inside
     *  performs the click ourselves and consumes it, so the
     *  default click cannot double-fire. Live/Movies/Series
     *  focus-select on DOWN, their UP click is guard-no-op.
     *  Remote OK and hover are untouched: hover never selects,
     *  D-pad focus on Quran still does not open it. */
    private void singlePressTab(Button btn) {
        final boolean[] secondary = {false};
        btn.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                secondary[0] = (e.getButtonState()
                        & MotionEvent.BUTTON_SECONDARY) != 0;
                return false;
            }
            if (a == MotionEvent.ACTION_UP) {
                boolean inside = e.getX() >= 0
                        && e.getX() < v.getWidth()
                        && e.getY() >= 0
                        && e.getY() < v.getHeight();
                if (!ScrollLogic.tabPressClicksOnUp(inside,
                        secondary[0]))
                    return false;
                v.setPressed(false);
                v.performClick();
                return true;
            }
            if (a == MotionEvent.ACTION_CANCEL)
                secondary[0] = false;
            return false;
        });
    }

    /** Row-1 slot: weight-proportional width, fixed 38dp height.
     *  Weights guarantee the row fits any width/overscan; labels
     *  ellipsise only on very narrow (phone portrait) screens. */
    private LinearLayout.LayoutParams barLp(float weight, int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 34), weight);
        lp.leftMargin = Ui.dp(this, leftDp);
        return lp;
    }

    // ---------- Home ----------
    private void showHome(boolean load) {
        screen = SCR_HOME;
        BugReport.note("home tab=" + tab + " all=" + allMode);
        BugReport.setContext(tab==0?"Live":tab==1?"Movies":tab==2?"Series":"Quran","catalogue shown","none");
        suppressTabFocusSelect = true;
        Posters.setPaused(false); // rebuilt lists get no scroll-end event
        final boolean restore = restoreHomeState;
        restoreHomeState = false;
        restoreCatsPending = restore;
        restoreItemsPending = restore;
        restoreOffset = restore ? savedBaseOffset : 0;
        if (!restore) clearSavedHomeState();
        LinearLayout root = col();
        Ui.contextClick(root, this::handleBack);
        // Focus-order ids: tabs -> category search -> list search ->
        // categories -> items (remote, mouse and touch all agree).
        final int idCatSearch = View.generateViewId();
        final int idSearch = View.generateViewId();
        final int idCatList = View.generateViewId();
        final int idItemList = View.generateViewId();
        final int idItemGrid = View.generateViewId();
        final int idSort = View.generateViewId();
        // Ahmed's layout lesson (v0.9.10, approved sample):
        // ONE row of buttons, ONE row of search.
        // Row 1: every control, equal slim 38dp height, text
        // labels (no symbols-only), flexible weights so the row
        // always fits 1080p + overscan without truncation.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        String[] tabs = {"Live", "Movies", "Series"};
        float[] tabWeights = {1.0f, 1.4f, 1.3f};
        tabBtns.clear();
        for (int i = 0; i < tabs.length; i++) {
            final int t = i;
            Button btn = headerBtn(tabs[i]);
            btn.setFocusableInTouchMode(true);
            singlePressTab(btn);
            btn.setNextFocusDownId(idCatSearch);
            btn.setOnClickListener(v -> {
                if (screen != SCR_HOME) return;
                // Mouse/touch click does not move D-pad focus:
                // focus stayed on Series, its outline claimed the
                // one highlight and suppressed Movies' selected
                // fill (Movies content, Series lit). Focus must
                // follow the clicked/selected tab. tab is set
                // before requestFocus so the focus listener does
                // not re-click (t == tab by then).
                if (t == tab) { v.requestFocus(); return; }
                navPush();
                tab = t; selCat = null; selSpecial = 0;
                v.requestFocus();
                totalShown = 0; totalShownExact = false;
                // Stale category filter must not hide the new
                // section's categories ("xx" left only All).
                if (catSearch != null
                        && catSearch.getText().length() > 0)
                    catSearch.setText("");
                catStateSeq++;
                restoreOffset = 0; preserveNextBind = false;
                restoreItemsPending = false;
                Posters.setPaused(false);
                searchAllAccounts = false;
                paintTabs(); updateSearchHints();
                stopPreview(false);
                previewItem = null; previewClickKey = "";
                updatePreviewColumn();
                if (viewBtn != null) viewBtn.setText(viewLabel());
                if (gridBtn != null) gridBtn.setText(sizeColsLabel());
                refreshStatusLine(null, progressSummary());
                // Drop the previous section's categories NOW: until
                // the new ones land, a click/focus must not select a
                // category id from the old section (empty/wrong list).
                invalidateCats();
                refreshCats(); refreshItems();
            });
            // Only ONE highlight (Ahmed): D-pad focus on a tab
            // selects it immediately, so focused == selected.
            btn.setOnFocusChangeListener((v, has) -> {
                if (has && ScrollLogic.tabFocusSelects(t, tab,
                        suppressTabFocusSelect))
                    v.performClick();
            });
            tabBtns.add(btn);
            bar.addView(btn, barLp(tabWeights[i], i == 0 ? 0 : 6));
        }
        paintTabs();
        // MP3Quran tab, right after Series (Ahmed). Its own screen
        // mirroring this header; works with no IPTV account at all.
        Button quranTab = headerBtn("Quran");
        quranTab.setFocusableInTouchMode(true);
        singlePressTab(quranTab);
        quranTabBtn = quranTab;
        // Same font/highlight as the other tabs when unselected
        // (paintTabs only covers Live/Movies/Series).
        quranTab.setBackground(Ui.pillBg(this, false));
        quranTab.setTextSize(ScrollLogic.tabSp());
        quranTab.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        quranTab.setTextColor(Ui.DIM);
        quranTab.setNextFocusDownId(idCatSearch);
        // Quran opens on OK/click only, so D-pad can pass through
        // it to Orientation/Refresh/Account/... on the right.
        quranTab.setOnClickListener(v -> {
            if (screen == SCR_QURAN) return; // focus already opened it
            if (catSearch != null && catSearch.getText().length() > 0)
                catSearch.setText("");
            saveHomeState();
            stopPreview(false);
            focusTabOnEntry = true;
            navPush();
            showQuran();
        });
        bar.addView(quranTab, barLp(1.3f, 6));
        Button orient = headerBtn("\u27f3\u25af");
        orient.setContentDescription("Orientation");
        orient.setOnClickListener(v -> {
            int cur = getResources().getConfiguration().orientation;
            setRequestedOrientation(cur
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        });
        bar.addView(orient, barLp(0.7f, 6));
        Button refreshSym = headerBtn("\u21bb");
        refreshSym.setContentDescription("Refresh");
        refreshSym.setNextFocusDownId(idSearch);
        refreshSym.setOnClickListener(v -> loadCatalogue(true));
        bar.addView(refreshSym, barLp(0.6f, 6));
        // Breathing gap between section tabs and the controls,
        // as in the sample (fixed, so weights absorb the rest).
        View gap = new View(this);
        bar.addView(gap, new LinearLayout.LayoutParams(Ui.dp(this, 18), 1));
        if (store.settingBool("dashboard", false)) {
            // Home only when the dashboard is enabled; the weight
            // system shrinks every button slightly to fit it.
            Button home = headerBtn("Home");
            home.setNextFocusDownId(idSearch);
            home.setOnClickListener(v -> showDashboard(true));
            bar.addView(home, barLp(1.0f, 0));
        }
        acctBtn = headerBtn(acctLabel());
        // Long custom names ellipsise inside the button instead
        // of pushing the header row off-screen.
        acctBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        acctBtn.setNextFocusDownId(idSearch);
        acctBtn.setOnClickListener(v -> {
            if (store.accounts().isEmpty()) showLogin();
            else accountSwitcher();
        });
        bar.addView(acctBtn, barLp(1.5f, 6));
        viewBtn = headerBtn(viewLabel());
        viewBtn.setId(View.generateViewId());
        viewBtn.setNextFocusDownId(idItemList);
        viewBtn.setOnClickListener(v -> {
            store.setSetting("view_" + tab, isGrid() ? "List" : "Grid");
            viewBtn.setText(viewLabel());
            bindItems(true, false);
        });
        bar.addView(viewBtn, barLp(1.0f, 6));
        // Merged Size + Columns in ONE button (Ahmed): label shows
        // both, e.g. "Size: L \u00b7 Columns: 8". Tap opens one picker:
        // Size S/M/L and Columns listed 1 to 10, NOT cyclic (D-pad
        // stops at both ends). Per-section columns pref
        // grid_cols_<tab> (1-10; legacy 0=Auto maps from UI size).
        gridBtn = headerBtn(sizeColsLabel());
        gridBtn.setId(View.generateViewId());
        gridBtn.setNextFocusDownId(idItemList);
        gridBtn.setOnClickListener(v -> sizeColsDialog(false));
        bar.addView(gridBtn, barLp(1.0f, 6));
        sortBtn = headerBtn(sortLabel());
        sortBtn.setId(idSort);
        sortBtn.setContentDescription(sortLabel());
        sortBtn.setNextFocusDownId(idItemList);
        sortBtn.setOnClickListener(v -> sortDialog());
        bar.addView(sortBtn, barLp(1.0f, 6));
        // Settings is the LAST button in row 1 (Ahmed), far right.
        Button settings = headerBtn("Settings");
        settings.setNextFocusDownId(idSearch);
        settings.setOnClickListener(v -> settingsDialog());
        bar.addView(settings, barLp(1.3f, 6));
        // Phone portrait: header scrolls sideways, buttons keep
        // full labels instead of squeezing to empty pills.
        android.widget.HorizontalScrollView barScroll =
                new android.widget.HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFillViewport(true);
        bar.setLayoutParams(new android.widget.FrameLayout.LayoutParams(headerBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT));
        headerBars.clear(); // only the live bar follows rotation
        headerBars.add(bar);
        barScroll.addView(bar);
        root.addView(barScroll);
        loadingLine = makeLoadingLine();
        root.addView(loadingLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3)));

        // Row 2: SEARCH ONLY. Category search over the 280dp
        // category column, content search over the items area,
        // each with a small ✕ INSIDE the field; section count at
        // the right of the row (sample: "218,244 movies · 7/7
        // ready"), then a bold version label at the far right so
        // row 1 stays buttons-only.
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        catSearch = Ui.field(this, "Search categories", false);
        catSearch.setId(idCatSearch);
        catSearch.setNextFocusDownId(idCatList);
        if (restore) catSearch.setText(savedCatSearch);
        FrameLayout catSearchBox = searchFieldBox(catSearch, idSearch, idCatList);
        LinearLayout.LayoutParams csblp = new LinearLayout.LayoutParams(
                Ui.dp(this, 270), Ui.dp(this, 38));
        csblp.rightMargin = Ui.dp(this, 10); // 270+10 = category column
        searchRow.addView(catSearchBox, csblp);
        search = Ui.field(this, "Search", false);
        search.setId(idSearch);
        search.setNextFocusLeftId(idCatSearch);
        search.setNextFocusDownId(idItemList);
        if (restore) search.setText(savedSearch);
        // ✕ inside content search; D-pad right from it reaches
        // Sort (row 1 far right, the next control after search).
        countLabel = Ui.text(this, "", ScrollLogic.countSp(), Ui.GOLD, true);
        countLabel.setSingleLine(true);
        countLabel.setMaxLines(1);
        countLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        countLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout searchBox = searchFieldBox(search, idSort,
                idItemList, countLabel);
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0,
                Ui.dp(this, 38), 1f));
        // Version clearly visible on the main screen (Ahmed:
        // "I can't see version"): bold label at the right end of
        // the search row, never buried in Settings only.
        TextView verLabel = Ui.text(this, versionLabel(), 14,
                Ui.TXT, true);
        verLabel.setSingleLine(true);
        verLabel.setGravity(Gravity.CENTER);
        verLabel.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 10));
        verLabel.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        LinearLayout.LayoutParams vlp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        vlp3.leftMargin = Ui.dp(this, 10);
        searchRow.addView(verLabel, vlp3);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = Ui.dp(this, 8);
        root.addView(searchRow, srlp);
        // Per-server counts for the current section: one slim
        // quiet line under the CONTENT search (indented past the
        // category column), single line so refresh updates never
        // reflow the body mid-scroll. Transient messages (Loading
        // category, Opening, errors) also land here.
        status = Ui.text(this, "Loading…", ScrollLogic.statusSp(), Ui.DIM, false);
        status.setSingleLine(true);
        status.setMaxLines(1);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = Ui.dp(this, 280);
        stlp.topMargin = Ui.dp(this, 2); stlp.bottomMargin = Ui.dp(this, 3);
        root.addView(status, stlp);
        // Dismissible per-account failure banner with Retry.
        bannerRow = new LinearLayout(this);
        bannerRow.setOrientation(LinearLayout.HORIZONTAL);
        bannerRow.setGravity(Gravity.CENTER_VERTICAL);
        bannerRow.setBackground(Ui.round(this, Ui.SURF, Ui.ERR, 12));
        bannerRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 8), Ui.dp(this, 6));
        bannerText = Ui.text(this, "", 13, Ui.ERR, true);
        bannerText.setSingleLine(true);
        bannerText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bannerRow.addView(bannerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bannerRetry = Ui.button(this, "Retry");
        bannerRetry.setOnClickListener(v -> retryFailed());
        bannerRow.addView(bannerRetry);
        Button bannerClose = Ui.button(this, "Close");
        bannerClose.setOnClickListener(v -> {
            synchronized (failedAccts) { failedAccts.clear(); }
            bannerRow.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams bclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bclp.leftMargin = Ui.dp(this, 6);
        bannerRow.addView(bannerClose, bclp);
        bannerRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams bnrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bnrlp.bottomMargin = Ui.dp(this, 8);
        root.addView(bannerRow, bnrlp);
        refreshBanner();

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        catList = new ListView(this);
        catList.setId(idCatList);
        catList.setNextFocusUpId(idCatSearch);
        catList.setNextFocusRightId(idItemList);
        itemList = new ListView(this);
        itemList.setId(idItemList);
        itemList.setNextFocusUpId(idSearch);
        itemList.setNextFocusLeftId(idCatList);
        // Transparent lists over the root background (one less
        // full-screen overdraw layer); cacheColorHint matches the
        // background so fast scroll never flashes a different colour.
        for (ListView lv : new ListView[]{catList, itemList}) {
            lv.setDivider(null); lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setClipToPadding(false);
            lv.setCacheColorHint(Ui.BG);
            lv.setScrollingCacheEnabled(false);
            lv.setAnimationCacheEnabled(false);
            lv.setBackgroundColor(0);
        }
        catList.setPadding(0, 0, Ui.dp(this, 10), 0);
        body.addView(catList, new LinearLayout.LayoutParams(Ui.dp(this, 280),
                ViewGroup.LayoutParams.MATCH_PARENT));
        catSearch.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable e) {
                pressGen++; applyCatFilter();
            }
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }
        });
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        // Live preview pane above the list (debounced).
        previewBox = new android.widget.FrameLayout(this);
        previewBox.setBackground(Ui.focusBg(this));
        previewBox.setClipToOutline(true);
        previewBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Ui.dp(MainActivity.this, 10));
            }
        });
        previewSurface = new android.view.SurfaceView(this);
        // Built-in preview has no surface lifecycle of its own
        // (Media3 handles it): rotation / background / Back from
        // fullscreen destroys and recreates this surface, and a
        // MediaPlayer left on the dead surface shows black.
        // Reattach on create, detach on destroy; stale holders
        // from a rebuilt home screen must not touch the player.
        previewSurface.getHolder().addCallback(
                new android.view.SurfaceHolder.Callback() {
            @Override public void surfaceCreated(
                    android.view.SurfaceHolder h) {
                if (previewSurface == null
                        || h != previewSurface.getHolder()) return;
                previewSurfaceValid = true;
                previewSurfaceDestroyed = false;
                if (!previewKey.isEmpty()) {
                    // Surface teardown time is not hang/stall/
                    // black time: re-anchor every recreate
                    // (advance, attempt start, rendered age,
                    // timeout), or a rotation/background
                    // return false-laddered a healthy preview.
                    long nowMs = System.currentTimeMillis();
                    previewLastAdvanceAt = nowMs;
                    // Surface recreate grace for dropped
                    // evidence (fullscreen twin); attempt
                    // age itself is NOT reset, or the
                    // first-minute/window evidence aged
                    // backwards on every rotation.
                    previewDropGraceAtMs = nowMs;
                    if (previewRendered) {
                        previewRenderedAtMs = nowMs;
                        // Surface gap is not frozen picture.
                        previewLastFrameAtMs = nowMs;
                        previewFrameStampSeen = 0;
                        previewFramePosAnchorMs = -1;
                    }
                    if (!previewRetryPending
                            && !previewDeadExhausted()
                            && (previewPlayer != null
                                    || previewMp != null)
                            && (!previewRendered
                                    || !previewReadyOnce))
                        armPreviewTimeout();
                    if (previewMp != null)
                        try { previewMp.setSurface(
                                h.getSurface()); }
                        catch (Exception ignored) { }
                    if (previewPlayer != null)
                        try { previewPlayer
                                .setVideoSurfaceView(
                                        previewSurface); }
                        catch (Exception ignored) { }
                    // Frame must prove on this surface, but
                    // only a rendered/carried frame may be
                    // sampled: before either, the surface
                    // still holds the previous channel's
                    // retained frame and a not-green sample
                    // proved picture that never arrived.
                    if (StartLogic.surfaceSampleProvesPicture(
                                previewRendered,
                                previewCarriedRendered)
                            && previewGreenChecks == 0) {
                        previewPinProvenBeforeFrame =
                                StartLogic.formPinned(
                                        previewPinnedFmt,
                                        previewFmt);
                        schedulePreviewGreenCheck(previewEngine);
                    }
                }
                applyPreviewAspect();
            }
            @Override public void surfaceChanged(
                    android.view.SurfaceHolder h, int f,
                    int w, int ht) {
                if (previewSurface != null
                        && h == previewSurface.getHolder())
                    applyPreviewAspect();
            }
            @Override public void surfaceDestroyed(
                    android.view.SurfaceHolder h) {
                if (previewSurface == null
                        || h != previewSurface.getHolder()) return;
                previewSurfaceValid = false;
                previewSurfaceDestroyed = true;
                // Gate watchdogs while invalid (stall/timeout/
                // green check the flag); recreation re-anchors.
                ui.removeCallbacks(previewTimeout);
                previewTimeoutDeadlineMs = 0;
                if (previewMp != null)
                    try { previewMp.setSurface(null); }
                    catch (Exception ignored) { }
                if (previewPlayer != null)
                    try { previewPlayer.clearVideoSurfaceView(
                            previewSurface); }
                    catch (Exception ignored) { }
            }
        });
        previewBox.addView(previewSurface, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        // Stale-frame cover (fullscreen twin): preview
        // SurfaceView retains the previous channel's
        // frame across zap/retry/switch until this
        // attempt renders. Below title/buttons.
        previewStaleCover = new View(this);
        previewStaleCover.setBackgroundColor(0xFF000000);
        previewStaleCover.setClickable(false);
        previewStaleCover.setFocusable(false);
        previewBox.addView(previewStaleCover,
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        previewTitle = Ui.text(this, "", 12, Ui.TXT, true);
        previewTitle.setSingleLine(true);
        previewTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        previewTitle.setBackground(Ui.scrim(true));
        previewTitle.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                Ui.dp(this, 10), Ui.dp(this, 14));
        previewBox.addView(previewTitle, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        previewMute = headerBtn(previewMutedEffective()
                ? "Unmute" : "Mute");
        previewMute.setTextSize(11);
        previewMute.setMinHeight(Ui.dp(this, 28));
        previewMute.setMinimumHeight(Ui.dp(this, 28));
        previewMute.setOnClickListener(v -> {
            if (StartLogic.playerTestPreviewMutedState(
                    ptCfg()) >= 0) {
                // Daily preview sound is set by the day;
                // the stored Mute pick stays as Ahmed
                // set it for Current.
                Toast.makeText(this,
                        "Preview "
                        + (previewMutedEffective()
                                ? "muted" : "sound on")
                        + " in " + StartLogic
                                .playerTestLabel(ptCfg())
                        + " test",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            previewMuted = !previewMuted;
            store.setSettingBool("preview_muted",
                    previewMuted);
            float pv = previewMuted ? 0f : 1f;
            if (previewPlayer != null) {
                previewPlayer.setVolume(pv);
                try { previewPlayer.setPlaybackSpeed(
                        StartLogic.initialSpeed()); }
                catch (Exception ignored) { }
            }
            if (previewMp != null && previewMpPrepared) {
                try { previewMp.setVolume(pv, pv); }
                catch (Exception ignored) { }
                applyPreviewMpSpeed(previewMp);
            }
            previewMute.setText(previewMuted ? "Unmute" : "Mute");
            // Title must not keep saying (muted) after
            // unmuting (it was set at preview start).
            if (previewTitle != null && previewItem != null) {
                String t = previewTitle.getText().toString();
                String seg = "  \u00b7  preview";
                t = previewMuted
                        ? t.replace(seg + "  \u00b7",
                                seg + " (muted)  \u00b7")
                        : t.replace(seg + " (muted)", seg);
                previewTitle.setText(t);
            }
            if (previewMuted) Ui.abandonAudioFocus(this);
            else if (previewAlive()
                    || !previewScheduledKey.isEmpty())
                Ui.requestAudioFocus(this);
            // No startPreview: toggling sound must not restart it.
        });
        previewFull = headerBtn("Fullscreen");
        previewFull.setTextSize(11);
        previewFull.setMinHeight(Ui.dp(this, 28));
        previewFull.setMinimumHeight(Ui.dp(this, 28));
        previewFull.setOnClickListener(v -> previewToFullscreen());
        // Fullscreen/Mute sit UNDER the preview, not over the
        // picture (Ahmed 2026-12-20): added to previewCol
        // below previewBox, Fullscreen left, Mute right.
        previewFull.setId(View.generateViewId());
        previewMute.setId(View.generateViewId());
        previewFull.setNextFocusRightId(previewMute.getId());
        previewMute.setNextFocusLeftId(previewFull.getId());
        // Built-in silent-audio one-tap line, at the bottom
        // of the picture. Manual Switch only.
        previewAudioLine = new LinearLayout(this);
        previewAudioLine.setOrientation(LinearLayout.HORIZONTAL);
        previewAudioLine.setGravity(Gravity.CENTER_VERTICAL);
        previewAudioLine.setBackground(
                Ui.round(this, 0xCC000000, Ui.LINE, 10));
        previewAudioLine.setPadding(Ui.dp(this, 10), Ui.dp(this, 3),
                Ui.dp(this, 4), Ui.dp(this, 3));
        previewAudioText = Ui.text(this, "", 11, Ui.TXT, true);
        previewAudioText.setSingleLine(true);
        previewAudioText.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        previewAudioLine.addView(previewAudioText,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        previewSwitchBtn = Ui.primaryButton(this, "Switch");
        previewSwitchBtn.setId(View.generateViewId());
        previewSwitchBtn.setContentDescription(
                "Switch preview to Media3 player for audio");
        previewSwitchBtn.setTextSize(11);
        previewSwitchBtn.setMinHeight(Ui.dp(this, 28));
        previewSwitchBtn.setMinimumHeight(Ui.dp(this, 28));
        previewSwitchBtn.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        previewSwitchBtn.setOnClickListener(v -> {
            if (previewItem == null) return;
            // Runtime switch for THIS channel only, never
            // stored. Fullscreen carries this same player;
            // next channel uses Apply-to-all/default again.
            previewAttempt = 0;
            snapshotPreviewSwitchCarry(previewItem.key());
            resetPreviewZap(previewItem.key()); // switch restart
            previewEngineOverrideKey = previewItem.key();
            previewEngineOverride = Learn.ENGINE_MEDIA3;
            previewRetries = 0;
            previewUaRotations = 0;
            previewComboStartFmt = previewComboAltFmt = -1;
            previewFrozenFormDone = false;
            previewBuiltinFrozenStepDone = 0;
            previewUnsupportedFlipDone = false;
            previewPinnedFmt = -1;
            previewHealthySince = 0;
            previewDroppedTotal = 0;
            clearPreviewDropEvidence();
            previewBundledAudioFlip = false;
            previewAudioFlipBackDone = false;
            previewMpegFlipDone = false;
            previewSafeSameAudioDone = false;
            previewDropSeeded = false;
            previewRetryGen++; // supersede pending retry
            previewRetryPending = false;
            previewRetryDeadlineMs = 0;
            // Return to Media3 with proven material:
            // plain SW + flipped audio, cushion capped,
            // drop evidence seeded (healthy gate).
            if (previewItem.key()
                    .equals(previewSwitchCarryKey)
                    && (previewSwitchHwBad
                        || previewSwitchAudioBad
                        || previewSwitchSafe)) {
                previewVideoSw = StartLogic.switchVideoSw(
                        store.setting("video_decoder",
                                "Auto"),
                        Learn.learnedVideoSw(store,
                                previewItem.key()),
                        previewSwitchVideoSw,
                        previewSwitchHwBad);
                previewSafePlayer = StartLogic.switchSafe(
                        previewSwitchSafe,
                        previewSwitchHwBad,
                        previewSwitchAudioBad);
                previewSafeDone = previewSafePlayer
                        || previewSwitchSafeDone;
                previewSafeSameAudioDone =
                        previewSafePlayer
                        && !previewSwitchMpegFlip;
                previewSwAudio = previewSwitchSwAudio;
                previewAudioFlip = previewSwitchAudioFlip;
                previewMpegFlipDone =
                        previewSwitchMpegFlip;
                previewAudioFlipBackDone =
                        previewSwitchFlipBack;
                previewBundledAudioFlip =
                        previewSwitchBundled;
                previewTunnelingOff =
                        previewSwitchTunnelingOff
                        || previewSafePlayer;
                previewPassthroughOff =
                        previewSwitchPassthroughOff
                        || previewSafePlayer;
                previewForceStereo =
                        previewSwitchForceStereo;
                previewCushionMs = StartLogic
                        .switchCushionMs(previewCushionMs,
                                Learn.manualBufferMs(store),
                                true);
                if (previewSwitchDropEvidence > 0
                        || previewSwitchDropTotal > 0)
                    seedPreviewDropState(
                            previewSwitchDropEvidence,
                            previewSwitchDropTotal, 0,
                            previewSwitchDropEvidence >= 50,
                            false, false, 0, null,
                            previewBundledAudioFlip,
                            previewAudioFlipBackDone);
            }
            hidePreviewAudioLine();
            applyPreviewTestInitialMaterial();
            playPreviewUrl(previewItem);
        });
        LinearLayout.LayoutParams pswLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 28));
        pswLp.leftMargin = Ui.dp(this, 6);
        previewAudioLine.addView(previewSwitchBtn, pswLp);
        previewAudioLine.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams palLp =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        palLp.leftMargin = palLp.rightMargin = Ui.dp(this, 8);
        palLp.bottomMargin = Ui.dp(this, 8);
        previewBox.addView(previewAudioLine, palLp);
        previewBox.setFocusable(true);
        previewBox.setOnClickListener(v -> previewToFullscreen());
        previewBox.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (key == KeyEvent.KEYCODE_DPAD_CENTER
                    || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                previewToFullscreen();
                return true;
            }
            return false;
        });
        previewTitle.setText("Select a channel to preview");
        rightCol.addView(itemList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        itemGrid = new android.widget.GridView(this);
        itemGrid.setId(idItemGrid);
        itemGrid.setNextFocusUpId(idSearch);
        itemGrid.setNextFocusLeftId(idCatList);
        itemGrid.setNumColumns(4);
        itemGrid.setBackgroundColor(0);
        itemGrid.setCacheColorHint(Ui.BG);
        itemGrid.setScrollingCacheEnabled(false);
        itemGrid.setAnimationCacheEnabled(false);
        itemGrid.setHorizontalSpacing(Ui.dp(this, 8));
        itemGrid.setVerticalSpacing(Ui.dp(this, 6));
        itemGrid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        itemGrid.setVerticalScrollBarEnabled(false);
        itemGrid.setVisibility(View.GONE);
        rightCol.addView(itemGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // Bigger Live preview (Ahmed): ~40% of the space right of
        // categories (was 30%), list kept >= 360dp where possible
        // (ScrollLogic.previewWidthDp). Explicit preview width +
        // weighted list, so the 16:9 height matches the real
        // column and Movies/Series (preview gone) get full width.
        // The column is present before any preview starts, so
        // starting/stopping a preview never reflows the list or
        // disturbs paging/scroll.
        android.widget.FrameLayout itemsFrame =
                new android.widget.FrameLayout(this);
        itemsFrame.addView(rightCol, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        itemsLoading = new LinearLayout(this);
        itemsLoading.setOrientation(LinearLayout.HORIZONTAL);
        itemsLoading.setGravity(Gravity.CENTER_VERTICAL);
        itemsLoading.setBackground(Ui.round(this, Ui.SURF2, Ui.LINE, 10));
        itemsLoading.setPadding(Ui.dp(this, 16), Ui.dp(this, 8),
                Ui.dp(this, 18), Ui.dp(this, 8));
        android.widget.ProgressBar spin = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleSmall);
        Ui.tintBar(spin);
        itemsLoading.addView(spin);
        itemsLoadingText = Ui.text(this, "Loading…", 14, Ui.TXT, true);
        LinearLayout.LayoutParams iltp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        iltp.leftMargin = Ui.dp(this, 10);
        itemsLoading.addView(itemsLoadingText, iltp);
        itemsLoading.setClickable(false);
        itemsLoading.setFocusable(false);
        itemsLoading.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams ilp =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ilp.topMargin = Ui.dp(this, 10);
        itemsFrame.addView(itemsLoading, ilp);
        body.addView(itemsFrame, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        previewCol = new LinearLayout(this);
        previewCol.setOrientation(LinearLayout.VERTICAL);
        float density = getResources().getDisplayMetrics().density;
        int widthDp = (int) (getResources().getDisplayMetrics().widthPixels
                / density);
        int heightDp = (int) (getResources().getDisplayMetrics().heightPixels
                / density);
        int previewWdp = ScrollLogic.previewWidthDp(widthDp);
        int previewHdp = ScrollLogic.previewHeightDp(previewWdp, heightDp);
        previewCol.addView(previewBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, previewHdp)));
        // Fullscreen left, Mute right, under the preview.
        LinearLayout previewBtnRow = new LinearLayout(this);
        previewBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        previewBtnRow.addView(previewFull, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 28)));
        View previewBtnSpacer = new View(this);
        previewBtnRow.addView(previewBtnSpacer, new LinearLayout.LayoutParams(
                0, Ui.dp(this, 28), 1f));
        previewBtnRow.addView(previewMute, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 28)));
        LinearLayout.LayoutParams pbrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pbrlp.topMargin = Ui.dp(this, 8);
        previewCol.addView(previewBtnRow, pbrlp);
        previewChip = Ui.text(this, "Select a channel", 11,
                Ui.TXT, true);
        previewChip.setSingleLine(true);
        previewChip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        previewChip.setGravity(Gravity.CENTER);
        previewChip.setBackground(Ui.round(this, Ui.SURF2, Ui.LINE, 10));
        previewChip.setPadding(Ui.dp(this, 10), Ui.dp(this, 5),
                Ui.dp(this, 10), Ui.dp(this, 5));
        previewChip.setClickable(false); previewChip.setFocusable(false);
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pcLp.topMargin = Ui.dp(this, 8);
        previewCol.addView(previewChip, pcLp);
        updatePreviewChip();
        TextView previewHint = Ui.text(this,
                "Press same channel again for fullscreen.",
                10.5f, Ui.FAINT, false);
        LinearLayout.LayoutParams phlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phlp.topMargin = Ui.dp(this, 8);
        previewCol.addView(previewHint, phlp);
        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(
                Ui.dp(this, previewWdp),
                ViewGroup.LayoutParams.MATCH_PARENT);
        pclp.leftMargin = Ui.dp(this, 10);
        body.addView(previewCol, pclp);
        int idPreview = View.generateViewId();
        previewBox.setId(idPreview);
        previewListFocusId = idItemList;
        if (previewSwitchBtn != null) {
            previewSwitchBtn.setNextFocusLeftId(idItemList);
            previewSwitchBtn.setNextFocusUpId(idPreview);
            previewSwitchBtn.setNextFocusDownId(
                    previewFull.getId());
            previewSwitchBtn.setNextFocusRightId(
                    previewMute.getId());
        }
        previewBox.setNextFocusLeftId(idItemList);
        previewBox.setNextFocusDownId(previewFull.getId());
        previewBox.setNextFocusRightId(previewMute.getId());
        previewFull.setNextFocusUpId(idPreview);
        previewFull.setNextFocusLeftId(idItemList);
        // Bottom row ends: Down/Right stay put instead of
        // focus-search jumping into the list (audit).
        previewFull.setNextFocusDownId(previewFull.getId());
        previewMute.setNextFocusUpId(idPreview);
        previewMute.setNextFocusDownId(previewMute.getId());
        previewMute.setNextFocusRightId(previewMute.getId());
        itemList.setNextFocusRightId(idPreview);
        itemGrid.setNextFocusRightId(idPreview);
        posterMode = store.setting("poster_mode", "Idle");
        updatePreviewColumn();
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        for (android.widget.AbsListView lv : new android.widget.AbsListView[]{catList, itemList, itemGrid}) {
            Ui.smoothList(lv);
        }
        catList.setOnItemClickListener((p, v, pos, id) -> {
            if (staleOkPress()) return; // list changed mid-press
            catUserInputAt = System.currentTimeMillis();
            selectCategory(pos, false);
        });
        catList.setOnTouchListener((v, e) -> {
            catUserInputAt = System.currentTimeMillis();
            // A press in progress on categories must defer background
            // publish rebinds exactly like item presses: without this,
            // a publish during the mouse press notified the adapter,
            // reset selection to "All" and cancelled the click —
            // "choosing a category does nothing" while updating.
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { catTouchDown = true; catTouchDownAt = System.currentTimeMillis(); }
            else if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                catTouchDown = false;
                ui.postDelayed(this::flushDeferredUi, 60);
            }
            return false;
        });
        catList.setOnKeyListener((v, code, e) -> {
            if (e.getAction() == KeyEvent.ACTION_DOWN
                    && (code == KeyEvent.KEYCODE_DPAD_UP
                            || code == KeyEvent.KEYCODE_DPAD_DOWN))
                catUserInputAt = System.currentTimeMillis();
            return false;
        });
        catList.setOnFocusChangeListener((v, has) -> {
            if (has) {
                catFocusGainAt = System.currentTimeMillis();
                catFocusGainPos = catList.getSelectedItemPosition();
            }
        });
        // Remote: focusing a category updates items IMMEDIATELY (no
        // debounce to drop it); OK/click/tap selects the same way.
        // Only the echo of our own programmatic setSelection is
        // ignored, and only with no user input since.
        catList.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(
                    android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (!catList.hasFocus() || isCatSelectionEcho(pos)) return;
                // Focus merely ARRIVING on the list re-fires selection
                // for the current row: that must not clear a search
                // or re-select. A real D-pad move changes pos (and
                // stamps catUserInputAt), so it is never ignored.
                if (pos == catFocusGainPos
                        && catUserInputAt <= catFocusGainAt
                        && System.currentTimeMillis() - catFocusGainAt < 600)
                    return;
                selectCategory(pos, true);
            }
            @Override public void onNothingSelected(
                    android.widget.AdapterView<?> p) { }
        });
        itemList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                itemScrollState = st;
                Posters.setPaused(!"Always".equals(posterMode)
                        && st != SCROLL_STATE_IDLE);
                itemFlinging = st == SCROLL_STATE_FLING;
                if (itemFlinging) stopPreview(false);
                if (st == SCROLL_STATE_IDLE) {
                    // No invalidateViews(): parked poster resolves wake
                    // on their own; a full visible-row rebind here was
                    // a visible flicker at every scroll stop.
                    // Wheel scroll only looks: no selection sync,
                    // no preview (a connection!) from scrolling.
                    if (previewClickKey.isEmpty()) {
                        // Clicked previewing channel keeps its
                        // selection place; scroll-idle sync to
                        // the first visible row moved it up.
                        // Wheel: no selection sync, and the
                        // preview schedule is parked until
                        // the wheel window passes (latest,
                        // if unchanged) inside schedulePreview.
                        if (!wheelSettling())
                            syncSelectionToVisible(itemList);
                        int sel = itemList.getSelectedItemPosition();
                        if (tab == 0 && sel >= 0 && sel < shown.size())
                            schedulePreview(shown.get(sel));
                    }
                    flushDeferredUi();
                }
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (ScrollLogic.nearWindowEnd(first, visible, total, 100))
                    loadNextPage();
                if (first < 20 && baseOffset > 0) loadPrevPage();
            }
        });
        itemList.setOnItemClickListener((p, v, pos, id) -> onItemClicked(pos));
        itemList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) itemMenu(shown.get(pos));
            return true;
        });
        itemGrid.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                itemScrollState = st;
                Posters.setPaused(!"Always".equals(posterMode)
                        && st != SCROLL_STATE_IDLE);
                itemFlinging = st == SCROLL_STATE_FLING;
                if (st == SCROLL_STATE_IDLE) {
                    if (previewClickKey.isEmpty()) {
                        // Clicked previewing channel keeps its
                        // selection place; scroll-idle sync to
                        // the first visible row moved it up.
                        // Wheel: no selection sync, and the
                        // preview schedule is parked until
                        // the wheel window passes (latest,
                        // if unchanged) inside schedulePreview.
                        if (!wheelSettling())
                            syncSelectionToVisible(itemGrid);
                        int sel = itemGrid.getSelectedItemPosition();
                        if (tab == 0 && sel >= 0 && sel < shown.size())
                            schedulePreview(shown.get(sel));
                    }
                    flushDeferredUi();
                }
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (ScrollLogic.nearWindowEnd(first, visible, total, 100))
                    loadNextPage();
                if (first < 20 && baseOffset > 0) loadPrevPage();
            }
        });
        itemGrid.setOnItemClickListener((p, v, pos, id) -> onItemClicked(pos));
        itemGrid.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) itemMenu(shown.get(pos));
            return true;
        });
        catList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(
                    android.widget.AbsListView v, int st) {
                catScrollState = st;
                if (st == SCROLL_STATE_IDLE) flushDeferredUi();
            }
            @Override public void onScroll(android.widget.AbsListView v,
                    int first, int visible, int total) { }
        });
        // A finger/mouse press in progress: paging notify must not
        // rebind rows under the press (it cancels the click).
        android.view.View.OnTouchListener pressTrack = (v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { itemTouchDown = true; itemTouchDownAt = System.currentTimeMillis(); }
            else if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                itemTouchDown = false;
                ui.postDelayed(this::flushDeferredUi, 60);
            }
            return false;
        };
        itemList.setOnTouchListener(pressTrack);
        itemGrid.setOnTouchListener(pressTrack);
        catList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos > 2 && pos - 3 < shownCats.size())
                catMenu(shownCats.get(pos - 3));
            return true;
        });
        itemList.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (tab == 0 && itemList.hasFocus()
                        && pos >= 0 && pos < shown.size())
                    schedulePreview(shown.get(pos));
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        // Grid is the same surface: browsing it must preview /
        // stale-check exactly like the list (it never did, so a
        // grid browse left the old preview scene running).
        itemGrid.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (tab == 0 && itemGrid.hasFocus()
                        && pos >= 0 && pos < shown.size())
                    schedulePreview(shown.get(pos));
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        search.setImeOptions(android.view.inputmethod.EditorInfo
                .IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo
                    .IME_ACTION_SEARCH
                    || (ev != null && ev.getAction() == KeyEvent.ACTION_DOWN
                            && (ev.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                    || ev.getKeyCode()
                                            == KeyEvent.KEYCODE_NUMPAD_ENTER))) {
                searchAllAccountsNow();
                return true;
            }
            return false;
        });
        search.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_ENTER
                            || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                searchAllAccountsNow();
                return true;
            }
            return false;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable s) {
                pressGen++; // search change: old rows are stale
                preserveNextBind = false; // user search, not publish
                searchActive = s.toString().trim().length() > 0;
                stopPreview(false);
                if (s.toString().trim().isEmpty())
                    searchAllAccounts = false; // clearing restores scope
                final long gen = ++searchGen;
                final String q = s.toString().trim();
                ui.postDelayed(() -> { if (gen == searchGen) doSearch(q); }, 150);
            }
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
        });
        updateSearchHints();
        if (!versionName().equals(store.setting("hint_shown", ""))) {
            store.setSetting("hint_shown", versionName());
            Toast.makeText(this, "Tip: long-press (or right-click) an item for "
                    + "favourite, catch-up and external player. Long-press a "
                    + "category to hide or lock it.", Toast.LENGTH_LONG).show();
        }
        if (focusTabOnEntry && tab >= 0 && tab < tabBtns.size()) {
            focusTabOnEntry = false;
            tabBtns.get(tab).requestFocus();
        } else if (restore && homeFocus == 1) catList.requestFocus();
        else if (restore && homeFocus == 2) activeList().requestFocus();
        else if (tab >= 0 && tab < tabBtns.size())
            // Selected tab, never Live default: Android default
            // focus (Live) outlined Live and suppressed the
            // selected Movies/Series fill on dashboard/login/
            // settings entry.
            tabBtns.get(tab).requestFocus();
        // DB-first always: cached lists show immediately (with the
        // loading badge), background refresh publishes over them.
        ui.post(() -> suppressTabFocusSelect = false);
        refreshCats();
        refreshItems();
        if (load) loadCatalogue();
        noteCleanExitOnce(); // home rendered: start counts as clean
    }

    private static final String[] SORTS = {"Provider order", "A–Z", "Z–A",
            "Channel number", "Newest added"};

    private void sortDialog() {
        String cur = store.setting("sort", "Provider order");
        int checked = 0;
        for (int i = 0; i < SORTS.length; i++)
            if (SORTS[i].equals(cur)) checked = i;
        Ui.showCyclic(Ui.dialog(this).setTitle("Sort — " + cur)
                .setSingleChoiceItems(SORTS, checked, (d, w) -> {
                    d.dismiss();
                    store.setSetting("sort", SORTS[w]);
                    if (sortBtn != null) sortBtn.setText(sortLabel());
                    refreshItems();
                }));
    }

    /** Per-surface search hints (Smarters lesson). */
    private void updateSearchHints() {
        if (search == null) return;
        // Short hints: long ones truncated in the flex fields.
        String[] hints = {"Search channels", "Search movies",
                "Search series"};
        // Sample hint carries the search scope; Enter widens a
        // single-account search to every account.
        String scope = allMode ? " (all accounts)"
                : acct != null ? " (" + acct.name
                        + " · Enter: all accounts)" : "";
        search.setHint(selSpecial == 1 ? "Search favourites"
                : selSpecial == 2 ? "Search continue"
                : hints[Math.min(tab, 2)] + scope);
        if (catSearch != null) catSearch.setHint("Search categories");
    }

    /** Enter in search: widen this search to every account. */
    private void searchAllAccountsNow() {
        if (search == null) return;
        String q = search.getText().toString().trim();
        if (q.isEmpty()) return;
        searchGen++; // drop the watcher's delayed doSearch
        preserveNextBind = false;
        if (!allMode && store.accounts().size() > 1) {
            searchAllAccounts = true;
            if (status != null) status.setText(
                    "Searching all accounts for “" + q + "”…");
        }
        doSearch(q);
    }

    private String uiSize() {
        // Cached: this ran (via uiScale/scaledDp) several times per
        // row bind. Invalidated where ui_size is written (merged Size+Columns button /
        // settings), which set cachedUiSize = null.
        if (cachedUiSize != null) return cachedUiSize;
        String v = store.setting("ui_size", "M");
        cachedUiSize = "S".equals(v) || "L".equals(v) ? v : "M";
        return cachedUiSize;
    }

    /** Row/poster/text scale for S/M/L. */
    private float uiScale() {
        return "S".equals(uiSize()) ? 0.82f
                : "L".equals(uiSize()) ? 1.22f : 1f;
    }

    private int scaledDp(int dp) {
        return Math.max(1, Math.round(Ui.dp(this, dp) * uiScale()));
    }

    /** Kind stored in a favourite/history key (acct:kind:id or kind:id). */
    private static int keyKind(String key) {
        String[] parts = key.split(":", 3);
        try {
            return Integer.parseInt(parts[parts.length == 3 ? 1 : 0]);
        } catch (Exception e) { return -1; }
    }

    private boolean kindInSection(int kind) {
        return kind == tab || (tab == 2 && kind == 3); // episodes in Series
    }

    private int favCountFor(int t) {
        int n = 0;
        java.util.List<String> favs;
        synchronized (store.favs) {
            favs = new ArrayList<>(store.favs);
        }
        for (String k : favs) {
            int kind = keyKind(k);
            if (kind == t || (t == 2 && kind == 3)) n++;
        }
        return n;
    }

    private int continueCountFor(int t) {
        // Count what Continue SHOWS: one row per series (latest
        // episode), not one per episode (Ahmed E01/E02/E03).
        java.util.Set<String> groups = new java.util.HashSet<>();
        for (Store.Hist h : store.history()) {
            int kind = keyKind(h.key);
            if (!(kind == t || (t == 2 && kind == 3))) continue;
            if (!keyInScope(h.key)) continue;
            groups.add(ScrollLogic.continueGroupKey(kind, h.key,
                    kind == 3 ? store.seriesKeyForEpisode(h.key)
                            : "", h.name));
        }
        return groups.size();
    }

    /**
     * Continue rows for a section, newest first. Series section:
     * episodes collapse to ONE series row (latest episode wins,
     * its resume is the series Continue offer on opening); the
     * series poster/name shows, not E01/E02/E03 duplicates.
     * Unlinked episodes collapse to the latest episode row.
     * History/resume of older episodes are untouched.
     * Background thread only (DB lookups).
     */
    private List<Item> continueItems(int forTab, String nq) {
        List<Item> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Store.Hist h : store.history()) {
            int kind = keyKind(h.key);
            boolean in = kind == forTab
                    || (forTab == 2 && kind == 3);
            if (!in || !keyInScope(h.key)) continue;
            String seriesKey = kind == 3
                    ? store.seriesKeyForEpisode(h.key) : "";
            String group = ScrollLogic.continueGroupKey(
                    kind, h.key, seriesKey, h.name);
            if (!seen.add(group)) continue; // older ep, same series
            Item it = null;
            if (kind == 3 && !seriesKey.isEmpty())
                it = itemForKey(seriesKey); // the series row
            if (it == null) it = itemForKey(h.key);
            if (it == null) continue;
            if (nq != null && !nq.isEmpty()
                    && !SearchIndex.normalize(it.name).contains(nq)
                    && !SearchIndex.normalize(h.name).contains(nq))
                continue;
            out.add(it);
            synchronized (histAtByKey) {
                histAtByKey.put(it.key(), h.at);
            }
        }
        return out;
    }

    /**
     * Each section remembers its own List/Grid view (view_<tab>).
     * Defaults when the user has not chosen: Live = List,
     * Movies/Series = Grid. A legacy explicit "layout" choice still
     * counts as the Movies/Series default; nothing is written here,
     * so an existing view_<tab> choice is never overwritten.
     */
    private boolean isGrid() {
        String def = tab == 0 ? "List" : store.setting("layout", "Grid");
        return "Grid".equals(store.setting("view_" + tab, def));
    }

    /** Persisted grid columns for a section: 1-10, 0 = legacy Auto. */
    private int gridColsSetting(int t) {
        try {
            int v = Integer.parseInt(store.setting("grid_cols_" + t, "0"));
            return v >= 1 && v <= 10 ? v : 0;
        } catch (Exception e) { return 0; }
    }

    /** Effective grid columns 1-10: per-section choice, else legacy
     *  Auto mapped from the S/M/L UI size (S=5, M=4, L=3). */
    private int gridCols() { return gridColsFor(tab); }

    private int gridColsFor(int t) {
        if (t < 0 || t > 2)
            return StartLogic.effectiveCols(gridColsSetting(t), uiSize());
        int hit = cachedGridCols[t];
        if (hit > 0) return hit;
        int cols = StartLogic.effectiveCols(gridColsSetting(t), uiSize());
        cachedGridCols[t] = cols;
        return cols;
    }

    /** Merged button label, e.g. "Size: L \u00b7 Columns: 8". */
    private String sizeColsLabel() {
        return "Size";
    }

    /**
     * Merged Size + Columns picker (Ahmed): Size S/M/L on the left,
     * Columns listed 1 to 10 on the right. NOT cyclic: D-pad Up on
     * the first item and Down on the last item stay put (explicit
     * self focus targets at both ends) \u2014 no wrap, unlike the
     * other menus. Mouse/touch click and remote OK apply at once
     * and persist; the dialog stays open so both can be changed,
     * Back/Close leaves. Current values are marked \u25cf.
     */
    private void sizeColsDialog(boolean quran) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Ui.BG);
        Ui.pad(root, this, 16);
        LinearLayout sizeCol = new LinearLayout(this);
        sizeCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout colsCol = new LinearLayout(this);
        colsCol.setOrientation(LinearLayout.VERTICAL);
        TextView sizeTitle = Ui.text(this, "Size", 16, Ui.TXT, true);
        sizeCol.addView(sizeTitle);
        TextView colsTitle = Ui.text(this, "Columns (1 to 10)", 16,
                Ui.TXT, true);
        colsCol.addView(colsTitle);
        String[] sizes = {"S", "M", "L"};
        String[] sizeNames = {"Size: S (small)", "Size: M (medium)",
                "Size: L (large)"};
        Button[] sizeBtns = new Button[3];
        Button[] colBtns = new Button[10];
        Runnable[] refresh = new Runnable[1];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = Ui.button(this, sizeNames[i]);
            b.setId(View.generateViewId());
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setOnClickListener(v -> {
                store.setSetting("ui_size", sizes[idx]);
                cachedUiSize = null;
                invalidateColsCache();
                if (quran) {
                    if (quranColsBtn != null)
                        quranColsBtn.setText(quranSizeColsLabel());
                    notifyPreserving(quranItemList, quranAdapter);
                    notifyPreserving(quranGrid, quranGridAdapter);
                    notifyQuranCatsPreserving();
                } else {
                    if (gridBtn != null)
                        gridBtn.setText(sizeColsLabel());
                    bindItems(true, false);
                    notifyCatsPreserving();
                }
                refresh[0].run();
            });
            sizeBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 190), Ui.dp(this, 44));
            lp.topMargin = Ui.dp(this, 6);
            sizeCol.addView(b, lp);
        }
        TextView hint = Ui.text(this,
                "Applies at once.\nBack or Close when done.",
                12, Ui.DIM, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 190), ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 14);
        sizeCol.addView(hint, hlp);
        for (int c = 1; c <= 10; c++) {
            final int cols = c;
            Button b = Ui.button(this, "Columns: " + c);
            b.setId(View.generateViewId());
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setOnClickListener(v -> {
                if (quran) {
                    store.setSetting("quran_cols", String.valueOf(cols));
                    invalidateColsCache();
                    if (!quranIsGrid()) {
                        store.setSetting("quran_view", "Grid");
                        if (quranViewBtn != null)
                            quranViewBtn.setText(quranViewLabel());
                    }
                    if (quranColsBtn != null)
                        quranColsBtn.setText(quranSizeColsLabel());
                    quranBindRows(false);
                } else {
                    store.setSetting("grid_cols_" + tab,
                            String.valueOf(cols));
                    invalidateColsCache();
                    if (!isGrid()) {
                        store.setSetting("view_" + tab, "Grid");
                        if (viewBtn != null)
                            viewBtn.setText(viewLabel());
                    }
                    if (gridBtn != null)
                        gridBtn.setText(sizeColsLabel());
                    bindItems(true, false);
                }
                refresh[0].run();
            });
            colBtns[c - 1] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 190), Ui.dp(this, 40));
            lp.topMargin = Ui.dp(this, 4);
            colsCol.addView(b, lp);
        }
        // NOT cyclic: first item Up -> itself, last item Down ->
        // itself, in both lists. Left/Right move between lists.
        for (int i = 0; i < 3; i++) {
            sizeBtns[i].setNextFocusUpId(
                    sizeBtns[Math.max(0, i - 1)].getId());
            if (i < 2) sizeBtns[i].setNextFocusDownId(
                    sizeBtns[i + 1].getId());
            sizeBtns[i].setNextFocusRightId(
                    colBtns[Math.min(9, i)].getId());
            sizeBtns[i].setNextFocusLeftId(sizeBtns[i].getId());
        }
        for (int i = 0; i < 10; i++) {
            colBtns[i].setNextFocusUpId(
                    colBtns[Math.max(0, i - 1)].getId());
            if (i < 9) colBtns[i].setNextFocusDownId(
                    colBtns[i + 1].getId());
            // last item Down: no self trap, Close is reachable;
            // still non-cyclic (never wraps to first).
            colBtns[i].setNextFocusLeftId(
                    sizeBtns[Math.min(2, i)].getId());
            // Right: no self trap (Close reachable), no wrap.
        }
        refresh[0] = () -> {
            for (int i = 0; i < 3; i++)
                sizeBtns[i].setText((sizes[i].equals(uiSize())
                        ? "\u25cf " : "") + sizeNames[i]);
            int cur = quran ? quranCols() : gridCols();
            for (int c = 1; c <= 10; c++)
                colBtns[c - 1].setText((c == cur ? "\u25cf " : "")
                        + "Columns: " + c);
        };
        refresh[0].run();
        root.addView(sizeCol);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 18);
        root.addView(colsCol, clp);
        android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.addView(root);
        AlertDialog d = Ui.dialog(this)
                .setTitle("Size \u00b7 Columns")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .create();
        d.show();
        int cur = quran ? quranCols() : gridCols();
        colBtns[StartLogic.clampCols(cur) - 1].requestFocus();
    }

    private String sortLabel() {
        switch (store.setting("sort", "Provider order")) {
            case "A–Z": return "Sort: A to Z";
            case "Z–A": return "Sort: Z to A";
            case "Channel number": return "Sort: Number";
            case "Newest added": return "Sort: Newest";
            default: return "Sort";
        }
    }

    private String gridColsSummary() {
        String[] names = {"Live", "Movies", "Series"};
        StringBuilder sb = new StringBuilder();
        for (int t = 0; t < 3; t++) {
            if (t > 0) sb.append(" · ");
            sb.append(names[t]).append(' ').append(gridColsFor(t));
        }
        return sb.toString();
    }

    private String viewLabel() {
        return isGrid() ? "Grid" : "List";
    }

    private android.widget.AbsListView activeList() {
        return isGrid() && itemGrid != null ? itemGrid : itemList;
    }

    /** Optional dashboard home: big tiles + clock + account + version. */
    private void showDashboard(boolean fromHome) {
        if (fromHome && screen == SCR_HOME) saveHomeState();
        dashFromHome = fromHome;
        screen = SCR_DASH;
        stopPreview(true);
        LinearLayout root = col();
        Ui.contextClick(root, this::handleBack);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = Ui.text(this, "", 30, Ui.TXT, true);
        brand.setText(new android.text.SpannableStringBuilder()
                .append("Egy", new android.text.style.ForegroundColorSpan(Ui.TXT), 0)
                .append("Mayor", new android.text.style.ForegroundColorSpan(Ui.ACCENT), 0)
                .append(" Stream", new android.text.style.ForegroundColorSpan(Ui.TXT), 0));
        top.addView(brand);
        View sp = new View(this);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView clock = Ui.text(this,
                new java.text.SimpleDateFormat("EEE dd MMM  HH:mm", java.util.Locale.US)
                        .format(new java.util.Date()), 20, Ui.DIM, true);
        top.addView(clock);
        root.addView(top);
        TextView sub = Ui.text(this, acctLabel()
                + "   ·   " + versionLabel()
                + "   ·   Long-press items for favourite / catch-up / external player",
                15, Ui.FAINT, false);
        LinearLayout.LayoutParams sublp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sublp.topMargin = Ui.dp(this, 8); sublp.bottomMargin = Ui.dp(this, 24);
        root.addView(sub, sublp);
        String[] tiles = {"Live TV", "Movies", "Series", "Quran",
                "Favourites", "Continue", "Settings"};
        android.widget.GridView grid = new android.widget.GridView(this);
        Ui.smoothList(grid);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(Ui.dp(this, 16));
        grid.setVerticalSpacing(Ui.dp(this, 16));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setAdapter(new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, tiles) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView t;
                if (convert instanceof TextView) {
                    t = (TextView) convert;
                } else {
                    t = new TextView(getContext());
                    t.setTextColor(Ui.TXT); t.setTextSize(22);
                    t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    t.setGravity(Gravity.CENTER);
                    t.setBackground(Ui.focusBg(getContext()));
                    t.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Ui.dp(getContext(), 132)));
                }
                t.setClickable(false); t.setFocusable(false);
                setTextIfChanged(t, getItem(pos));
                return t;
            }
        });
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (pos == 6) { settingsDialog(); return; }
            if (pos == 3) { showQuran(); return; }
            boolean changed;
            if (pos <= 2) {
                changed = pos != tab || selSpecial != 0;
                if (pos != tab) selCat = null;
                tab = pos; selSpecial = 0;
            } else {
                // Dashboard Favourites/Continue = Live section's
                // (per-section lists live inside each section).
                changed = tab != 0 || selSpecial != pos - 3;
                tab = 0;
                selCat = null; selSpecial = pos - 3;
            }
            if (changed) clearSavedHomeState();
            restoreHomeState = dashFromHome && !changed;
            showHome(true);
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        noteCleanExitOnce();
        grid.requestFocus();
    }

    private void catMenu(Cat c) {
        Ui.dialog(this).setTitle(c.name)
                .setItems(new String[]{"Hide this category"}, (d, w) -> {
                    store.setCatHidden(c.id, true); catsCache.clear();
                    invalidateCatLabels();
                    if (c.id.equals(selCat)) {
                        selCat = null; selSpecial = 0; catStateSeq++;
                    }
                    refreshCats(); refreshItems();
                    Toast.makeText(this, "Hidden: " + c.name.trim()
                            + " (unhide in Settings)",
                            Toast.LENGTH_SHORT).show();
                }).show();
    }

    /** A tab must never hold focus while unselected: its outline
     *  claims the one highlight and suppresses the selected
     *  tab's fill. After a programmatic tab change, if focus is
     *  on a tab, move it to the newly selected tab. Focus in
     *  lists/search is left alone. */
    private void focusSelectedTabIfTabFocused() {
        for (Button b : tabBtns)
            if (b.isFocused()) {
                if (tab >= 0 && tab < tabBtns.size())
                    tabBtns.get(tab).requestFocus();
                return;
            }
    }

    private void paintTabs() {
        for (int i = 0; i < tabBtns.size(); i++) {
            Button b = tabBtns.get(i);
            // Reuse drawable (arbiter id stable) + same weight
            // always: new bg + bold<->normal repaint ghosted
            // double tab text and orphaned the highlight owner.
            Ui.setBg(b, Ui.HighlightDrawable.PILL, i == tab);
            b.setTextSize(ScrollLogic.tabSp());
            b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            b.setTextColor(i == tab ? Ui.ON_ACCENT : Ui.DIM);
        }
    }

    private void accountDialog() {
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            for (Account a : store.accounts()) {
                long upd = db.lastRefresh(a.id);
                String[] meta = db.meta(a.id);
                if (sb.length() > 0) sb.append("\n\n");
                String label = Api.accountLabel(meta);
                sb.append(a.name)
                  .append(label.isEmpty() ? "" : "  " + label)
                  .append(a.isM3u() ? "  (M3U)" : "  " + Servers.mask(a.base()));
                sb.append("\nLists: ").append(upd > 0 ? "updated " + ageText(upd) : "never updated");
                if (!meta[0].isEmpty()) sb.append("  ·  Expires: ").append(meta[0]);
                if (!meta[1].isEmpty()) sb.append("  ·  Connections: ").append(meta[1]);
            }
            String info = sb.toString();
            ui.post(() -> showAccountDialog(info));
        }, "acct-panel").start();
    }

    private void showAccountDialog(String info) {
        String[] actions = {"Check for updates", "Export accounts to file",
                "Import accounts from file", "Import local M3U file",
                "Export history + favourites",
                "Import history + favourites", "Remove account"};
        android.widget.TextView infoTv = new android.widget.TextView(this);
        infoTv.setText(info); infoTv.setTextColor(Ui.TXT); infoTv.setTextSize(14);
        Ui.pad(infoTv, this, 16);
        Ui.dialog(this)
                .setTitle("Account").setView(infoTv)
                .setItems(actions, (d, w) -> {
                    if (w == 0) new Updater(this).check(true);
                    else if (w == 1) exportAccounts();
                    else if (w == 2) importAccounts();
                    else if (w == 3) importLocalM3u();
                    else if (w == 4) exportBackup();
                    else if (w == 5) importBackup();
                    else removeAccountDialog(store.accounts());
                })
                .setNegativeButton("Keep", null).show();
    }

    private String acctLabel() {
        Account a = acct != null ? acct : store.account();
        return ScrollLogic.accountButtonLabel(
                !store.accounts().isEmpty(), allMode,
                a == null ? "" : a.name);
    }

    private final java.util.Map<String, String> acctNames = new java.util.HashMap<>();

    private String accountName(String id) {
        String n = acctNames.get(id);
        if (n == null) {
            n = "";
            for (Account a : store.accounts()) if (a.id.equals(id)) n = a.name;
            acctNames.put(id, n);
        }
        return n;
    }

    private Account accountFor(Item it) {
        for (Account a : store.accounts()) if (a.id.equals(it.acctId)) return a;
        return acct;
    }

    private String respText(String acctId) {
        try {
            long ms = Long.parseLong(store.setting(
                    "resp_" + acctId, "0"));
            return ms > 0 ? String.format(java.util.Locale.US,
                    "  \u00b7  %.2fs", ms / 1000.0) : "";
        } catch (Exception e) { return ""; }
    }

    /** Probe truth into meta + label cache, every surface.
     *  A successful probe clears stale Expired even when the
     *  panel omits status; a failed probe with no status is
     *  transient/unknown and touches nothing (audit
     *  2026-12-20). Multi-URL scans call this once, with the
     *  fastest success or the status-bearing failure, never
     *  per URL: the last URL probed used to win over the
     *  connected one. */
    private void noteProbe(Account a, Servers.Probe pr) {
        if (pr == null || db == null) return;
        if (pr.ms < 0 && pr.status.isEmpty()) return;
        db.saveAccountMeta(a.id, pr.expiry, pr.status);
        String label = StartLogic.accountStatusLabel(
                pr.status, pr.expiry);
        if (label.isEmpty()) acctLabels.remove(a.id);
        else acctLabels.put(a.id, label);
        if (pr.ms < 0) store.setSetting("resp_" + a.id, "0");
    }

    private volatile boolean switcherProbing;
    private java.util.List<Account> switcherProbePending;
    private AlertDialog switcherDialog;
    private java.util.List<Account> switcherList;
    private final java.util.List<Button> switcherMains =
            new java.util.ArrayList<>();

    private void accountSwitcher() {
        java.util.List<Account> list = store.accounts();
        showAccountSwitcher(list, switcherLabels(list, true), false, null);
        probeSwitcher(list);
    }

    /** Probe speeds after the switcher is already open (instant
     *  open, main + Quran copies). Each result updates its row
     *  text in place immediately: focus and scroll never move,
     *  and speeds are never left stale in the open dialog. */
    private void probeSwitcher(java.util.List<Account> list) {
        if (switcherProbing) {
            // Reopened (or account added) mid-probe: the
            // running probe's list is stale and its row
            // updates may land on a closed dialog. Queue
            // the newest list; it re-probes on finish if
            // the switcher is still open.
            switcherProbePending = list;
            return;
        }
        switcherProbing = true;
        new Thread(() -> {
            // Parallel across servers; URLs of the same
            // server stay serial (Ahmed).
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.max(1, Math.min(8, list.size())));
            java.util.List<java.util.concurrent.Future<?>> fs =
                    new java.util.ArrayList<>();
            for (Account a : list) {
                if (a.isM3u()) continue;
                fs.add(pool.submit(() -> {
                    Servers.Probe pr = Servers.probeInfo(
                            a.base(), a.user, a.pass);
                    noteProbe(a, pr);
                    if (pr.ms >= 0) store.setSetting(
                            "resp_" + a.id, String.valueOf(pr.ms));
                    ui.post(() -> updateSwitcherRow(a.id));
                }));
            }
            for (java.util.concurrent.Future<?> f : fs) {
                try { f.get(); } catch (Exception ignored) {}
            }
            pool.shutdown();
            switcherProbing = false;
            java.util.List<Account> pending = switcherProbePending;
            switcherProbePending = null;
            if (pending != null)
                ui.post(() -> {
                    if (switcherDialog != null
                            && switcherDialog.isShowing())
                        probeSwitcher(pending);
                });
        }, "acct-panel").start();
    }

    private void updateSwitcherRow(String id) {
        if (switcherDialog == null || !switcherDialog.isShowing()
                || switcherList == null) return;
        for (int i = 0; i < switcherList.size()
                && i < switcherMains.size(); i++) {
            Account a = switcherList.get(i);
            if (a.id.equals(id)) {
                switcherMains.get(i).setText(accountRowLabel(a, i));
                return;
            }
        }
    }

    /** One Switch-account row label: name, masked URL, speed,
     *  updated age, expiry, connections — one line, both copies
     *  (main + Quran) built here so they can never drift. */
    private String accountRowLabel(Account a, int i) {
        long upd = db.lastRefresh(a.id);
        String[] meta = db.meta(a.id);
        String label = Api.accountLabel(meta);
        // Label right after the name: at the end of this
        // long one-line row it ellipsised away, and Expired
        // was never seen (Ahmed 2026-12-20).
        return (!allMode && acct != null && a.id.equals(acct.id)
                ? "● " : "")
                + (i + 1) + ". " + a.name
                + (label.isEmpty() ? "" : "  " + label)
                + "  ·  " + Servers.mask(a.isM3u() ? a.m3u : a.server)
                + respText(a.id)
                + (upd > 0 ? "  ·  " + ageText(upd) : "")
                + (!meta[0].isEmpty() ? "  ·  exp " + meta[0] : "")
                + (!meta[1].isEmpty() ? "  ·  conn " + meta[1] : "");
    }

    private String[] switcherLabels(java.util.List<Account> list,
            boolean importRow) {
        String[] labels = new String[list.size() + (importRow ? 3 : 2)];
        labels[0] = (allMode ? "● " : "")
                + "All accounts combined (" + list.size() + ")";
        for (int i = 0; i < list.size(); i++)
            labels[i + 1] = accountRowLabel(list.get(i), i);
        labels[list.size() + 1] = "＋ Add account";
        if (importRow)
            labels[list.size() + 2] = "Import / export / updates…";
        return labels;
    }

    /** Move one account up/down (shared by the selectable
     *  arrows and the server menu). Returns the new index, or
     *  -1 when already first/last. Order persists and drives
     *  category/item order everywhere. */
    private int reorderAccount(String id, int dir, Button quranBtn) {
        java.util.List<Account> list = store.accounts();
        Account a = null; int at = -1;
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).id.equals(id)) {
                a = list.get(i); at = i; break;
            }
        if (a == null) return -1;
        int target = ScrollLogic.accountMoveTarget(at, dir,
                list.size());
        if (target < 0) {
            Toast.makeText(this, dir < 0
                    ? "Already first." : "Already last.",
                    Toast.LENGTH_SHORT).show();
            return -1;
        }
        if (!store.moveAccount(a.id, dir)) return -1;
        acctNames.clear();
        catsCache.clear();
        catsTotalCache.clear();
        invalidateCatLabels();
        if (screen == SCR_HOME) {
            preserveNextBind = true;
            restoreOffset = baseOffset;
            refreshCats();
            refreshItems();
        }
        if (acctBtn != null) acctBtn.setText(acctLabel());
        if (quranBtn != null) quranBtn.setText(acctLabel());
        Toast.makeText(this, a.name + "  ·  "
                + ScrollLogic.serverPositionLabel(target,
                        list.size()),
                Toast.LENGTH_SHORT).show();
        return target;
    }

    /** Switch account with SELECTABLE ↑ ↓ arrows on every row
     *  (Ahmed 2026-12-14: "No. Selectable arrows" — not
     *  long-press, not arrows drawn in the row text). Each
     *  arrow is its own button: tap/click moves that account
     *  one step and the list rebuilds in place, focus staying
     *  on the same arrow so repeated presses keep moving it.
     *  Remote: Up/Down between rows (cyclic, menus wrap),
     *  Left/Right main ↔ ↑ ↔ ↓, OK selects. Mouse hover and
     *  touch use the same buttons. One implementation for
     *  main and Quran. */
    private void showAccountSwitcher(java.util.List<Account> list,
            String[] labels, boolean fromQuran, Button quranBtn) {
        android.widget.ScrollView sv =
                new android.widget.ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 12);
        col.setPadding(pad, pad, pad, pad);
        sv.addView(col);
        AlertDialog d = Ui.dialog(this)
                .setTitle("Switch account").setView(sv).create();
        switcherDialog = d;
        fillAccountSwitcher(col, d, list, labels, fromQuran,
                quranBtn, null, 0);
        d.show();
    }

    private void fillAccountSwitcher(LinearLayout col, AlertDialog d,
            java.util.List<Account> list, String[] labels,
            boolean fromQuran, Button quranBtn,
            String focusId, int focusDir) {
        switcherList = list;
        switcherMains.clear();
        // Rebuild on ↑/↓ move: removing every row resets the
        // ScrollView to the top; restore its scroll after.
        final android.widget.ScrollView sv =
                col.getParent() instanceof android.widget.ScrollView
                ? (android.widget.ScrollView) col.getParent() : null;
        final int keepScrollY = sv == null ? 0 : sv.getScrollY();
        col.removeAllViews();
        java.util.List<Button[]> grid = new java.util.ArrayList<>();
        Button focus = null;
        Button all = switcherRowButton(labels[0]);
        all.setOnClickListener(v -> {
            d.dismiss();
            allMode = true; store.setActiveId("all");
            if (fromQuran) resetAccountScope();
            if (fromQuran) {
                if (quranBtn != null)
                    quranBtn.setText(acctLabel());
                Toast.makeText(this,
                        "MP3Quran does not need an account — "
                        + "it keeps working as-is.",
                        Toast.LENGTH_SHORT).show();
            } else onAccountSwitched();
        });
        col.addView(all, switcherRowParams());
        grid.add(new Button[]{all});
        focus = all;
        for (int i = 0; i < list.size(); i++) {
            final Account a = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button main = switcherRowButton(labels[i + 1]);
            switcherMains.add(main);
            main.setOnClickListener(v -> {
                d.dismiss();
                serverMenu(a.id, fromQuran, quranBtn);
            });
            LinearLayout.LayoutParams mlp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(main, mlp);
            Button up = switcherArrowButton("↑",
                    "Move " + a.name + " up", i == 0);
            Button down = switcherArrowButton("↓",
                    "Move " + a.name + " down",
                    i == list.size() - 1);
            up.setOnClickListener(v -> moveFromSwitcher(col, d,
                    a.id, -1, fromQuran, quranBtn));
            down.setOnClickListener(v -> moveFromSwitcher(col, d,
                    a.id, 1, fromQuran, quranBtn));
            // Guaranteed arrow press (Ahmed 2026-12-16: down
            // arrow could not be selected/clicked with the
            // mouse). The old listener only rescued ACTION_UP
            // for TOOL_TYPE_MOUSE and returned false on DOWN,
            // so the ScrollView could intercept the press
            // (slight mouse movement = scroll) and the click
            // never arrived; TV mice also report finger/
            // unknown tool types. Now the arrow owns the
            // whole press for every tool type: DOWN blocks
            // ScrollView intercept, UP inside focuses (click
            // selects, hover never does) and clicks once.
            // Right-click and release outside never click.
            for (Button ar : new Button[]{up, down}) {
                final boolean[] secondary = {false};
                ar.setOnTouchListener((v, e) -> {
                    int act = e.getActionMasked();
                    boolean inside = e.getX() >= 0
                            && e.getX() < v.getWidth()
                            && e.getY() >= 0
                            && e.getY() < v.getHeight();
                    if (act == MotionEvent.ACTION_DOWN) {
                        secondary[0] = (e.getButtonState()
                                & MotionEvent.BUTTON_SECONDARY)
                                != 0;
                        if (v.getParent() != null)
                            v.getParent()
                                    .requestDisallowInterceptTouchEvent(
                                            true);
                        v.setPressed(inside && !secondary[0]);
                        return true;
                    }
                    if (act == MotionEvent.ACTION_MOVE) {
                        v.setPressed(inside && !secondary[0]);
                        return true;
                    }
                    if (act == MotionEvent.ACTION_UP) {
                        v.setPressed(false);
                        if (ScrollLogic.tabPressClicksOnUp(
                                inside, secondary[0])) {
                            v.requestFocus();
                            v.performClick();
                        }
                        secondary[0] = false;
                        return true;
                    }
                    if (act == MotionEvent.ACTION_CANCEL) {
                        v.setPressed(false);
                        secondary[0] = false;
                        return true;
                    }
                    return false;
                });
            }
            row.addView(up, switcherArrowParams());
            row.addView(down, switcherArrowParams());
            col.addView(row, switcherRowParams());
            grid.add(new Button[]{main, up, down});
            if (a.id.equals(focusId))
                focus = focusDir < 0 ? up
                        : focusDir > 0 ? down : main;
            else if (focusId == null && !allMode && acct != null
                    && a.id.equals(acct.id))
                focus = main;
        }
        Button add = switcherRowButton(labels[list.size() + 1]);
        add.setOnClickListener(v -> {
            d.dismiss();
            showLogin();
        });
        col.addView(add, switcherRowParams());
        grid.add(new Button[]{add});
        if (!fromQuran) {
            Button imp = switcherRowButton(labels[list.size() + 2]);
            imp.setOnClickListener(v -> {
                d.dismiss();
                accountDialog();
            });
            col.addView(imp, switcherRowParams());
            grid.add(new Button[]{imp});
        }
        // Remote: Up/Down rows cyclic, Left/Right within a row.
        for (int r = 0; r < grid.size(); r++)
            for (int c = 0; c < grid.get(r).length; c++) {
                final int row = r, column = c;
                grid.get(r)[c].setOnKeyListener((v, key, ev) -> {
                    if (ev.getAction() != KeyEvent.ACTION_DOWN)
                        return false;
                    int nr = row, nc = column;
                    if (key == KeyEvent.KEYCODE_DPAD_DOWN)
                        nr = (row + 1) % grid.size();
                    else if (key == KeyEvent.KEYCODE_DPAD_UP)
                        nr = (row - 1 + grid.size()) % grid.size();
                    else if (key == KeyEvent.KEYCODE_DPAD_RIGHT)
                        nc = Math.min(column + 1,
                                grid.get(row).length - 1);
                    else if (key == KeyEvent.KEYCODE_DPAD_LEFT)
                        nc = Math.max(column - 1, 0);
                    else return false;
                    nc = Math.min(nc, grid.get(nr).length - 1);
                    grid.get(nr)[nc].requestFocus();
                    return true;
                });
            }
        final Button f = focus;
        if (f != null) col.post(() -> f.requestFocus());
        if (sv != null && keepScrollY > 0)
            col.post(() -> sv.scrollTo(0, keepScrollY));
    }

    private void moveFromSwitcher(LinearLayout col, AlertDialog d,
            String id, int dir, boolean fromQuran,
            Button quranBtn) {
        if (reorderAccount(id, dir, quranBtn) < 0) return;
        java.util.List<Account> fresh = store.accounts();
        fillAccountSwitcher(col, d, fresh,
                switcherLabels(fresh, !fromQuran),
                fromQuran, quranBtn, id, dir);
    }

    private Button switcherRowButton(String label) {
        Button b = Ui.button(this, label);
        b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        b.setMinHeight(Ui.dp(this, 44));
        b.setMinimumHeight(Ui.dp(this, 44));
        return b;
    }

    private Button switcherArrowButton(String label, String desc,
            boolean atEnd) {
        Button b = Ui.button(this, label);
        b.setContentDescription(desc);
        b.setTextSize(18);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(Ui.dp(this, 44));
        b.setMinimumHeight(Ui.dp(this, 44));
        if (atEnd) b.setTextColor(Ui.FAINT);
        return b;
    }

    private LinearLayout.LayoutParams switcherRowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        return lp;
    }

    private LinearLayout.LayoutParams switcherArrowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 48),
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(Ui.dp(this, 6), 0, 0, 0);
        return lp;
    }


    /** Server menu (Ahmed 2026-12-12): clicking a server in
     *  Switch account opens Open / Edit / \u2191 Move up /
     *  \u2193 Move down / Delete. Order persists in the encrypted
     *  accounts JSON and drives All-accounts order. Move reopens
     *  the menu so several steps are one flow; Back returns to
     *  the switcher in the new order; system Back just closes.
     *  Mouse, remote and touch all use the same dialog list. */
    private void serverMenu(String id, boolean fromQuran,
            Button quranBtn) {
        java.util.List<Account> list = store.accounts();
        Account found = null; int pos = -1;
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).id.equals(id)) {
                found = list.get(i); pos = i; break;
            }
        if (found == null) {
            Toast.makeText(this, "That server is gone.",
                    Toast.LENGTH_SHORT).show();
            if (fromQuran && quranBtn != null)
                quranAccountSwitcher(quranBtn);
            else accountSwitcher();
            return;
        }
        final Account a = found; final int at = pos;
        final int count = list.size();
        String menuLb = Api.accountLabel(db.meta(a.id));
        Ui.showCyclic(Ui.dialog(this)
                .setTitle(a.name
                        + (menuLb.isEmpty() ? "" : "  " + menuLb)
                        + "  \u00b7  "
                        + ScrollLogic.serverPositionLabel(at, count))
                .setItems(ScrollLogic.serverMenuItems(), (d, w) -> {
                    if (w == 0) { // Open
                        allMode = false; acct = a;
                        store.setActiveId(a.id);
                        if (fromQuran) resetAccountScope();
                        if (fromQuran) {
                            if (quranBtn != null)
                                quranBtn.setText(acctLabel());
                            Toast.makeText(this, "Selected " + a.name
                                    + " \u2014 Quran keeps working.",
                                    Toast.LENGTH_SHORT).show();
                        } else onAccountSwitched();
                    } else if (w == 1) { // Edit (id + order stay)
                        showLogin(a);
                    } else { // Delete, confirmed
                        Ui.dialog(this)
                                .setTitle("Delete " + a.name + "?")
                                .setMessage("Its saved lists are "
                                        + "deleted. Favourites/"
                                        + "history keys are kept.")
                                .setPositiveButton("Delete", (d2, w2) -> {
                                    removeAccount(a);
                                    if (fromQuran && quranBtn != null)
                                        quranBtn.setText(acctLabel());
                                })
                                .setNegativeButton("Cancel", (d2, w2) ->
                                        serverMenu(a.id, fromQuran,
                                                quranBtn))
                                .show();
                    }
                })
                .setNegativeButton("Back", (d, w) -> {
                    if (fromQuran && quranBtn != null)
                        quranAccountSwitcher(quranBtn);
                    else accountSwitcher();
                }));
    }

    private void removeAccountDialog(java.util.List<Account> list) {
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            String lb = Api.accountLabel(
                    db.meta(list.get(i).id));
            labels[i] = list.get(i).name
                    + (lb.isEmpty() ? "" : "  " + lb);
        }
        Ui.dialog(this).setTitle("Remove which account?")
                .setItems(labels, (d, w) -> {
                    Account victim = list.get(w);
                    Ui.dialog(this)
                            .setTitle("Remove " + victim.name + "?")
                            .setMessage("Its saved lists are deleted. "
                                    + "Favourites/history keys are kept.")
                            .setPositiveButton("Remove", (d2, w2) ->
                                    removeAccount(victim))
                            .setNegativeButton("Cancel", null).show();
                }).show();
    }

    private void removeAccount(Account victim) {
        // Stale any running refresh of this account and drop a
        // queued forced re-run: its commit must not resurrect
        // the catalogue after deletion.
        bumpRefreshGen(victim.id);
        pendingForceRefresh.remove(victim.id);
        store.removeAccount(victim.id);
        // Deleting a 100k-row catalogue must not run on the UI
        // thread -- and must wait out a running refresh claim,
        // else a stage commit landing after the delete brings
        // the removed account's rows back.
        new Thread(() -> {
            while (refreshing.contains(victim.id)) {
                try { Thread.sleep(250); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); break;
                }
            }
            db.deleteAccount(victim.id);
        }, "remove-acct").start();
        serverFormats.remove(victim.id);
        invalidateEpisodes();
        synchronized (failedAccts) { failedAccts.remove(victim.id); }
        acctNames.remove(victim.id);
        acctLabels.remove(victim.id);
        synchronized (serverProgress) { serverProgress.remove(victim.id); }
        acct = store.account();
        allMode = "all".equals(store.activeId())
                && store.accounts().size() > 1;
        selCat = null; catStateSeq++;
        resetAccountScope();
        clearSavedHomeState();
        if (acct == null) showQuran();
        else if (screen == SCR_QURAN) {
            // Stay on Quran; caller relabels its account button.
        } else if (screen == SCR_HOME) {
            if (acctBtn != null) acctBtn.setText(acctLabel());
            invalidateCats();
            refreshCats(); refreshItems();
            loadCatalogue();
        } else showHome(true);
        Toast.makeText(this, "Removed " + victim.name,
                Toast.LENGTH_SHORT).show();
    }

    // Separate generation for UI list queries: a background refresh
    // starting/finishing must never drop a pending categories/items
    // update (that was the empty-list-on-account-switch bug).
    private volatile int uiGen;
    private boolean preserveNextBind; // background publish: keep scroll
    // Exact total for the query buildQuery just built, when it
    // is provably known (All total / category counts); -1 =
    // loadFirstPage must COUNT. Captured+cleared there, like
    // pendingSearchSig.
    private long pendingKnownTotal = -1;
    // Signatures of the last bound items page / category rows:
    // a background publish whose page is identical (ids, order,
    // displayed fields, fav/watched/resume/dead state) skips
    // the rebind entirely instead of rebinding every >=350ms.
    private long[] lastItemsSig;
    private long[] lastCatsSig;
    private static final long REFRESH_TTL_MS = CacheLogic.ttlForKind(0);

    /** Old account scope must not label the new one:
     *  Favourites/Continue selection, totals, expiry. */
    private void resetAccountScope() {
        pressGen++;
        selSpecial = 0;
        totalShown = 0; totalShownExact = false; totalShownTab = -1;
        lastTotals = new long[3];
        lastPerServer = new java.util.HashMap<>();
        lastPerServerTab = -1; lastUpdatedAt = 0;
        expiry = ""; connections = ""; acctStatus = "";
    }

    /** Account changed: clear filters, show DB lists NOW, refresh if stale. */
    private void onAccountSwitched() {
        stopPreview(false);
        previewItem = null; previewClickKey = "";
        searchAllAccounts = false;
        updatePreviewColumn();
        selCat = null;
        resetAccountScope();
        catStateSeq++;
        restoreOffset = 0; preserveNextBind = false;
        restoreItemsPending = false;
        uiGen++;
        if (search != null && search.getText().length() > 0) search.setText("");
        if (catSearch != null && catSearch.getText().length() > 0) catSearch.setText("");
        acctBtn.setText(acctLabel());
        updateSearchHints();
        status.setText("Loading lists…");
        // Previous account's categories must not be selectable while
        // the new account's load: clicking one built a query for a
        // foreign account and showed All/empty under its label.
        invalidateCats();
        refreshCats();
        refreshItems();
        loadCatalogue(false);
    }

    /** Clear category rows synchronously (tab/account switch). */
    private void invalidateCats() {
        pressGen++; // tab/account switch: old rows are stale
        allCats = new ArrayList<>();
        shownCats = new ArrayList<>();
        catTotal = 0;
        catsLoadedKey = null;
        catTotalKey = null;
        applyCatFilter();
    }

    private static String ageText(long updatedAt) {
        long mins = Math.max(0, (System.currentTimeMillis() - updatedAt) / 60000);
        if (mins < 2) return "just now";
        if (mins < 60) return mins + "m ago";
        long h = mins / 60, m = mins % 60;
        return m == 0 ? h + "h ago" : h + "h " + m + "m ago";
    }
    private static final int PAGE = 200;

    private List<String> targetIds() {
        List<String> ids = new ArrayList<>();
        if (allMode) for (Account a : store.accounts()) ids.add(a.id);
        else if (acct != null) ids.add(acct.id);
        return ids;
    }

    private List<String> allIds() {
        List<String> ids = new ArrayList<>();
        for (Account a : store.accounts()) ids.add(a.id);
        return ids;
    }

    private static final String[] STAGE_NAMES = {"live channels", "movies", "series"};

    /**
     * DB-first, staged loading: whatever is already stored shows
     * instantly; each server then refreshes live -> movies -> series,
     * each stage committing and publishing on its own, so the first
     * list appears after the live stage instead of after the whole
     * (often huge) catalogue. A failed stage keeps its old data and
     * does not block the other stages or servers.
     */
    private void loadCatalogue() { loadCatalogue(false); }
    private void loadCatalogue(boolean force) {
        loadCatalogue(force, null);
    }

    /**
     * Refresh ALL servers concurrently, live-first.
     *
     * Every account is considered on every call (not just the
     * selected one — in specific-account mode the other servers used
     * to stay stale/empty until visited). Accounts fresh within the
     * 6 h TTL are skipped; the rest are claimed atomically (never
     * refreshed twice at once) and run on a pool sized to the
     * account count, capped at 8. Work is phased across ALL claimed
     * servers: every server's live stage first (M3U = whole file),
     * then every server's movies, then series — so all servers
     * appear quickly instead of one server's huge movie list
     * blocking another server's channels. Within a stage, auth +
     * categories + streams fetch in parallel (Api.loadStage); rows
     * stream into SQLite in short batched transactions under the
     * write lock, so network parallelism is not serialised by the
     * DB and memory stays flat (one 1000-row batch per server).
     * A stage that already succeeded within the TTL is skipped on
     * retry (per-stage stamps), so a server whose movies keep
     * failing does not re-download live every launch; updatedAt is
     * stamped per account only after ALL its stages succeed.
     * One slow/dead server cannot block the queue beyond its own
     * timeouts (Api: 8 s connect, bounded read, bounded retries),
     * and a failure in one stage no longer skips the other stages.
     * force=true (manual Refresh) forces every server; explicit lists
     * (login/import/retry) force just those, others refresh if stale.
     */
    private void loadCatalogue(boolean force, List<Account> explicit) {
        final long t0 = System.nanoTime();
        final List<Account> all = store.accounts();
        if (all.isEmpty()) return;
        final java.util.Set<String> forceIds = new java.util.HashSet<>();
        if (explicit != null)
            for (Account a : explicit) forceIds.add(a.id);
        final int gen = ++loadGen;
        synchronized (failureAnnounced) { failureAnnounced.clear(); }
        if (screen == SCR_HOME && status != null)
            status.setText("Loading lists…");
        new Thread(() -> {
            long now = System.currentTimeMillis();
            List<Account> claimed = new ArrayList<>();
            List<Account> freshAccounts = new ArrayList<>();
            java.util.Set<String> forced = new java.util.HashSet<>();
            java.util.Map<String, Integer> claimedGen =
                    new java.util.HashMap<>();
            long oldestFresh = Long.MAX_VALUE;
            synchronized (refreshing) {
                for (Account a : all) {
                    boolean wantForce = force || forceIds.contains(a.id);
                    if (refreshing.contains(a.id)) {
                        if (wantForce) {
                            // Never swallow a forced refresh:
                            // queue it and stale the running
                            // load's commit (edit/force wins).
                            pendingForceRefresh.put(a.id, a);
                            bumpRefreshGen(a.id);
                        }
                        setProgress(a, "updating…");
                        continue;
                    }
                    long updated = db.lastRefresh(a.id);
                    boolean fresh = !wantForce && updated > 0
                            && updated <= now
                            && now - updated < REFRESH_TTL_MS
                            && db.hasData(a.id);
                    if (fresh) {
                        freshAccounts.add(a);
                        oldestFresh = Math.min(oldestFresh, updated);
                        setProgress(a, "ready · updated "
                                + ageText(updated));
                    } else if (refreshing.add(a.id)) {
                        claimed.add(a);
                        claimedGen.put(a.id, refreshGenOf(a.id));
                        if (wantForce) forced.add(a.id);
                        setProgress(a, "queued…");
                    }
                }
            }
            if (claimed.isEmpty()) {
                publishCurrent(t0, oldestFresh == Long.MAX_VALUE
                        ? "Updating in background…"
                        : "Lists ready · updated " + ageText(oldestFresh)
                                + " · press Refresh", true);
                drainPendingForceRefresh();
                // Fresh accounts used to skip the startup
                // fastest-URL scan entirely (Ahmed: scan
                // every start, switch to fastest). Deferred
                // here, after lists publish, yielding to
                // preview/fullscreen per probe.
                scanFreshAccountsOnce(freshAccounts);
                return;
            }
            // First-version fast path: saved server first.
            // The old code probed EVERY URL of EVERY claimed
            // account serially here (up to ~109 auth probes)
            // before any catalogue stage, beside preview/
            // fullscreen playback: lists and streams waited
            // behind a probe storm. Now: current server only,
            // parallel across accounts; a dead current server
            // still gets the full group rescue immediately.
            // The full fastest scan for working accounts is
            // deferred until after the catalogue stages and
            // until no stream is playing (deferredScan below).
            final java.util.List<Account> deferredScan =
                    java.util.Collections.synchronizedList(
                            new ArrayList<>());
            runParallelAccounts(claimed, a -> {
                try {
                    Servers.Group g = Servers.groupFor(this, a);
                    if (g == null) return;
                    // Refresh probes are background work: never
                    // beside a starting/playing stream, preview
                    // included (parallel auth probes stole
                    // bandwidth and can touch the 1-connection
                    // slot of the panel whose channel is
                    // starting). User-asked speed tests do
                    // not wait.
                    if (!waitWhileStreamStart()) return;
                    Servers.Probe curPr = Servers.probeInfo(
                            a.base(), a.user, a.pass);
                    noteProbe(a, curPr);
                    long curMs = curPr.ms;
                    if (curMs >= 0) {
                        java.util.Map<String, String> kv =
                                new java.util.HashMap<>();
                        kv.put("resp_" + a.id,
                                String.valueOf(curMs));
                        kv.put("urlspeed_"
                                + Integer.toHexString(
                                        a.server.hashCode()),
                                String.valueOf(curMs));
                        store.setSettings(kv);
                        if (g.urls.size() > 1) deferredScan.add(a);
                    } else {
                        probeFullGroup(a, g, false);
                    }
                } catch (Exception ignored) { }
            });
            publishCurrent(t0, "Updating " + claimed.size()
                    + " server(s)…", true);
            java.util.List<String> errors =
                    java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.Map<String, Boolean> okById =
                    new java.util.concurrent.ConcurrentHashMap<>();
            java.util.Set<String> skipRest =
                    java.util.Collections.synchronizedSet(
                            new java.util.HashSet<>());
            for (Account a : claimed) okById.put(a.id, true);
            // Cap 4 servers at once (was 8, each fetching
            // auth+categories+streams in parallel): that
            // download storm competed with preview/fullscreen
            // playback for bandwidth and CPU = buffering.
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.min(4, Math.max(1, claimed.size())));
            try {
                for (int phase = 0; phase < 3; phase++) {
                    final int kind = phase;
                    List<Account> tasks = new ArrayList<>();
                    for (Account a : claimed) {
                        if (skipRest.contains(a.id)) continue;
                        if (a.isM3u() && kind > 0) continue;
                        if (!forced.contains(a.id)
                                && db.stageFresh(a.id, a.isM3u() ? -1 : kind,
                                        CacheLogic.ttlForStage(a.isM3u(), kind))
                                && db.hasData(a.id)) {
                            setProgress(a, STAGE_NAMES[kind]
                                    + " ✓ (fresh)");
                            continue;
                        }
                        tasks.add(a);
                    }
                    if (tasks.isEmpty()) continue;
                    java.util.concurrent.CountDownLatch done =
                            new java.util.concurrent.CountDownLatch(
                                    tasks.size());
                    for (Account a : tasks) {
                        pool.submit(() -> {
                            try {
                                refreshStage(gen, a, kind, t0, errors,
                                        okById, skipRest,
                                        claimedGen.containsKey(a.id)
                                                ? claimedGen.get(a.id)
                                                : 0);
                            } finally {
                                done.countDown();
                            }
                            return null;
                        });
                    }
                    try {
                        // Bounded: a wedged stage must not hang the
                        // phase (and leak the account claim) forever.
                        // Stages waiting out fullscreen playback
                        // (refreshStage gate) extend the bound:
                        // watching a movie must not kill refresh.
                        boolean finished = false;
                        for (int waitMin = 0; waitMin < 20; waitMin++) {
                            if (done.await(1,
                                    java.util.concurrent.TimeUnit.MINUTES)) {
                                finished = true;
                                break;
                            }
                            // Stages may also be waiting out a
                            // preview (Live with cache, Movies/
                            // Series): that wait must not kill
                            // the phase either.
                            if (Learn.playbackActive()
                                    || Learn.previewActive())
                                waitMin = 0;
                        }
                        if (!finished) {
                            BugReport.note("refresh phase timeout kind="
                                    + kind);
                            pool.shutdownNow();
                            break;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    // Publish after each phase: live for every server
                    // is on screen before movies start anywhere.
                    boolean anyM3u = false;
                    for (Account a : claimed)
                        if (a.isM3u()) { anyM3u = true; break; }
                    publishCurrent(t0, STAGE_NAMES[kind]
                            + " done for all servers", true,
                            kind == 0 && anyM3u ? -1 : kind);
                }
            } finally {
                pool.shutdown();
            }
            int ready = 0;
            for (Account a : claimed) {
                try {
                    boolean ok = Boolean.TRUE.equals(okById.get(a.id))
                            && accountExists(a.id);
                    if (ok) {
                        db.markRefreshed(a.id); // only its own stamp
                        synchronized (failedAccts) {
                            failedAccts.remove(a.id);
                        }
                        setProgress(a, "ready · updated just now");
                        ready++;
                    } else {
                        setProgress(a, "failed — showing saved lists");
                    }
                } finally {
                    // Claim always released, even on Error: a leaked
                    // claim meant that server never refreshed again.
                    refreshing.remove(a.id);
                }
            }
            if (ready > 0) {
                db.optimize();
                // Catalogue changed under the session caches.
                ui.post(this::invalidateEpisodes);
            }
            BugReport.note("refresh done ready=" + ready + "/"
                    + claimed.size());
            ui.post(this::refreshBanner);
            publishCurrent(t0, errors.isEmpty()
                    ? "Lists ready · " + ready + "/" + claimed.size()
                            + " server(s) updated just now"
                    : "Lists ready · failed: "
                            + SearchIndex.join("; ", errors), true);
            // Deferred fastest scan: lists already updated
            // from the saved servers; now find the fastest
            // URL per group for the NEXT refresh/play, only
            // while no preview/fullscreen stream is playing.
            boolean freshIncluded = false;
            if (!startupFreshScanDone && !freshAccounts.isEmpty()) {
                deferredScan.addAll(freshAccounts);
                freshIncluded = true;
            }
            if (!deferredScan.isEmpty()
                    && fullScanRunning.compareAndSet(false, true)) {
                if (freshIncluded) startupFreshScanDone = true;
                try {
                    runParallelAccounts(deferredScan, a -> {
                        try {
                            Servers.Group g =
                                    Servers.groupFor(this, a);
                            if (g != null)
                                probeFullGroup(a, g, true);
                        } catch (Exception ignored) { }
                    });
                } finally {
                    fullScanRunning.set(false);
                }
            }
            // Forced refreshes queued while these accounts were
            // busy (edit/manual Refresh mid-load) run now.
            drainPendingForceRefresh();
        }, "catalogue").start();
    }

    private static final java.util.concurrent.atomic.AtomicBoolean
            fullScanRunning =
            new java.util.concurrent.atomic.AtomicBoolean();
    // Startup fastest-scan for FRESH accounts (claimed
    // accounts get theirs via deferredScan): once per
    // process, deferred and yielding to playback.
    private volatile boolean startupFreshScanDone;

    /** Once-per-process deferred fastest scan for accounts
     *  whose lists were fresh at startup. Runs on the
     *  catalogue thread after publish; probeFullGroup
     *  yields to preview/fullscreen before every probe,
     *  so it never competes with a starting stream. If a
     *  scan is already running the flag stays unset and
     *  the next loadCatalogue retries. */
    private void scanFreshAccountsOnce(List<Account> fresh) {
        if (startupFreshScanDone || fresh == null
                || fresh.isEmpty()) return;
        if (!fullScanRunning.compareAndSet(false, true)) return;
        startupFreshScanDone = true;
        try {
            runParallelAccounts(fresh, a -> {
                try {
                    Servers.Group g = Servers.groupFor(this, a);
                    if (g != null && g.urls.size() > 1)
                        probeFullGroup(a, g, true);
                } catch (Exception ignored) { }
            });
        } finally {
            fullScanRunning.set(false);
        }
    }

    // java.util.function.Consumer is API 24+; minSdk 21 needs
    // this own interface (a Consumer parameter crashes the
    // class verifier on Android 5-6 before any code runs).
    private interface AccountTask { void accept(Account a); }

    /** Run one task per account, parallel across accounts
     *  (cap 8), waiting for all. Probing only: catalogue
     *  stages keep their own cap-4 pool. */
    private void runParallelAccounts(List<Account> list,
            AccountTask task) {
        if (list.isEmpty()) return;
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(
                        Math.min(8, Math.max(1, list.size())));
        java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(list.size());
        for (Account a : list) {
            pool.submit(() -> {
                try { task.accept(a); }
                finally { done.countDown(); }
                return null;
            });
        }
        try { done.await(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdown();
        }
    }

    /** Background refresh work waits out fullscreen
     *  playback. False = interrupted, caller abandons. */
    private boolean waitWhileFullscreen() {
        while (Learn.playbackActive()) {
            try { Thread.sleep(1000); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** Probes wait out stream START (prepare to first
     *  frame + tail, capped), not the whole preview:
     *  preview plays while browsing, so waiting for it
     *  to end would park refresh forever. Fullscreen
     *  still waits whole watch. */
    private boolean waitWhileStreamStart() {
        while (Learn.playbackActive()
                || System.currentTimeMillis()
                        < Learn.streamStartYieldUntilMs()) {
            try { Thread.sleep(250); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** Probe every URL of one group serially (Ahmed rule:
     *  serial within a server), switch to the fastest.
     *  yieldToStream: also wait while preview plays before
     *  each probe (deferred scan). Rescue waits out stream
     *  start before each probe, not the whole preview.
     *  Fullscreen always waits, rescue scans included:
     *  lists resume on Back, the stream keeps bandwidth. */
    private void probeFullGroup(Account a, Servers.Group g,
            boolean yieldToStream) {
        String best = null;
        long bestMs = Long.MAX_VALUE;
        Servers.Probe bestPr = null, statusPr = null;
        // Speeds batched: one prefs apply per scan, not one
        // whole-file rewrite per probed URL (up to ~110).
        java.util.Map<String, String> speeds =
                new java.util.HashMap<>();
        for (String url : g.urls) {
            if (!accountExists(a.id)) return;
            // Rescue scan: current URL just failed, do not
            // spend another probe timeout on it first.
            if (!yieldToStream && url.equals(a.server)) continue;
            // Before EVERY probe: deferred scan waits out
            // the whole preview as before; rescue waits out
            // stream START only (prepare to first frame +
            // tail, capped), not the whole preview.
            // Fullscreen waits whole watch in both cases.
            if (yieldToStream) {
                while (!StartLogic.fullScanAllowed(
                        Learn.previewActive(),
                        Learn.playbackActive())) {
                    try { Thread.sleep(1000); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
            if (!waitWhileStreamStart()) return;
            Servers.Probe pr = Servers.probeInfo(url, a.user, a.pass);
            if (!pr.status.isEmpty()) statusPr = pr;
            long ms = pr.ms;
            if (ms >= 0) {
                speeds.put("urlspeed_"
                        + Integer.toHexString(url.hashCode()),
                        String.valueOf(ms));
                if (ms < bestMs) {
                    bestMs = ms; best = url; bestPr = pr;
                }
            }
        }
        // One truth: fastest success, else status failure.
        noteProbe(a, bestPr != null ? bestPr : statusPr);
        if (best != null && bestMs != Long.MAX_VALUE)
            speeds.put("resp_" + a.id, String.valueOf(bestMs));
        store.setSettings(speeds);
        if (best != null && bestMs != Long.MAX_VALUE) {
            if (!best.equals(a.server)) {
                // Deferred scan may have waited while Ahmed
                // edited/removed this account: never overwrite
                // a newer edit with this stale copy.
                Account cur = null;
                for (Account x : store.accounts())
                    if (x.id.equals(a.id)) cur = x;
                if (cur == null || !cur.server.equals(a.server))
                    return;
                cur.server = best;
                a.server = best;
                store.updateAccount(cur);
                setProgress(a, "switched to best "
                        + g.id + " server");
            }
        }
    }

    private void setProgress(Account a, String state) {
        synchronized (serverProgress) {
            serverProgress.put(a.id, a.name + ": " + state);
        }
    }

    private String progressSummary() {
        synchronized (serverProgress) {
            if (serverProgress.isEmpty()) return "";
            int ready = 0;
            for (String v : serverProgress.values())
                if (v.contains(": ready") || v.contains(": failed"))
                    ready++;
            if (ready >= serverProgress.size()) return ""; // collapsed
            return "updating " + ready + "/" + serverProgress.size()
                    + " servers ready";
        }
    }

    /** One stage of one server; failures never block other servers. */
    private void refreshStage(int gen, Account a, int kind, long t0,
            java.util.List<String> errors,
            java.util.Map<String, Boolean> okById,
            java.util.Set<String> skipRest, int acctGen) {
        if (!accountExists(a.id)) { okById.put(a.id, false); return; }
        if (refreshStale(a, acctGen)) {
            // Superseded (edit/force/remove): queued re-run
            // owns this account now, not a failure.
            okById.put(a.id, false); skipRest.add(a.id); return;
        }
        setProgress(a, "loading " + STAGE_NAMES[kind] + "…");
        publishCurrent(t0, a.name + ": loading "
                + STAGE_NAMES[kind] + "…",
                a.isM3u() ? -1 : kind);
        // Fullscreen media playing: wait between stages instead
        // of downloading catalogues against the stream. Cached
        // lists already show; this stage resumes on return.
        // Movies/series stages also yield to a starting
        // preview: catalogue downloads beside the preview
        // stream starved its first frame (slow start).
        // Live stage yields to preview too when cached
        // channels already show (photo 2026-12-26: Built-in
        // ready 3.6s, rebuffer, stall beside multi-server
        // refresh; Live was the one stage exempt). No cache
        // yet: channels are needed now, proceed.
        while (Learn.playbackActive()
                || (Learn.previewActive()
                    && (kind > 0 || db.hasData(a.id)))) {
            try { Thread.sleep(1000); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                okById.put(a.id, false);
                return;
            }
        }
        try {
            if (a.isM3u()) {
                String err = loadM3uStaged(a, t0,
                        new java.util.concurrent.atomic.AtomicLong(),
                        acctGen);
                if ("superseded".equals(err)) {
                    okById.put(a.id, false); skipRest.add(a.id);
                    return;
                }
                if (err != null) throw new Exception(err);
            } else {
                Db.Writer w = db.new Writer(a.id, kind);
                try {
                    new Api(a).loadStage(kind, w);
                    if (refreshStale(a, acctGen)) {
                        // Edited/removed/force-queued mid-stage:
                        // drop the stale commit, re-run queued.
                        w.rollback();
                        okById.put(a.id, false);
                        skipRest.add(a.id);
                        return;
                    }
                    w.commit();
                    serverFormats.remove(a.id); // fresh auth formats
                } catch (Exception e) {
                    // Expired/inactive auth truth must survive
                    // the catalogue rollback, or no surface
                    // can ever say Expired.
                    if (!refreshStale(a, acctGen)) w.persistMetaOnly();
                    w.rollback();
                    throw e;
                }
            }
            db.markStage(a.id, a.isM3u() ? -1 : kind);
            setProgress(a, STAGE_NAMES[kind] + " ✓");
            // Publish after EACH server's live stage (and each later
            // stage): its channels appear without waiting for others.
            publishCurrent(t0, a.name + ": " + STAGE_NAMES[kind]
                    + " ready", a.isM3u() ? -1 : kind);
        } catch (Throwable e) {
            okById.put(a.id, false);
            String msg = e instanceof Exception
                    ? friendly((Exception) e)
                    : e.getClass().getSimpleName();
            errors.add(a.name + " " + STAGE_NAMES[kind] + ": " + msg);
            BugReport.error("Catalogue update failed",
                    a.name + " · " + STAGE_NAMES[kind]
                    + "\n" + msg
                    + "\ncause: " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
            announceFailure(gen, a, STAGE_NAMES[kind] + ": " + msg);
            setProgress(a, STAGE_NAMES[kind] + " failed");
            // Permanent failures (inactive account, bad login) will
            // fail every stage: don't waste the queue on them. Other
            // failures still try the remaining stages. Raw cause,
            // not msg: friendly() rewrites "Account status: X"
            // to "Account expired/banned" (audit 2026-12-20).
            String raw = e.getMessage() == null ? "" : e.getMessage();
            if (raw.contains("Account status")
                    || msg.contains("HTTP 401") || msg.contains("HTTP 403"))
                skipRest.add(a.id);
            publishCurrent(t0, a.name + ": " + STAGE_NAMES[kind]
                    + " failed", a.isM3u() ? -1 : kind);
        }
    }

    private boolean accountExists(String id) {
        for (Account a : store.accounts()) if (a.id.equals(id)) return true;
        return false;
    }

    /** M3U: one interleaved file, chunk-committed so rows show early.
     *  Returns null on success, else the failure message. */
    private String loadM3uStaged(Account a, long t0,
            java.util.concurrent.atomic.AtomicLong lastPublish,
            int acctGen) {
        Db.Writer w = null;
        try {
            w = db.new Writer(a.id, -1);
            final Db.Writer writer = w;
            final int[] seen = {0};
            new Api(a).loadM3uInto(new Api.Sink() {
                @Override public void cat(int kind, Cat c) { writer.cat(kind, c); }
                @Override public void item(Item it) {
                    writer.item(it);
                    if (++seen[0] % 5000 == 0) {
                        long now = System.currentTimeMillis();
                        if (now - lastPublish.get() > 700) {
                            lastPublish.set(now);
                            publishCurrent(t0, a.name + ": loading "
                                    + seen[0] + "…");
                        }
                    }
                }
                @Override public void meta(String e, String c, String f, String s) { writer.meta(e, c, f, s); }
            });
            if (refreshStale(a, acctGen)) {
                w.rollback(); return "superseded";
            }
            w.commit();
            publishCurrent(t0, a.name + ": ready");
            return null;
        } catch (Exception e) {
            if (w != null) w.rollback();
            publishCurrent(t0, a.name + " failed: " + friendly(e));
            return friendly(e);
        }
    }

    /**
     * Publish DB state to the CURRENT screen/targets (not the targets
     * captured when a refresh started): switching account mid-refresh
     * still gets its lists updated as stages land.
     */
    // Publish coalescing: stage completions from up to 8 servers
    // must not each spawn category+items DB queries. Non-final
    // publishes coalesce to one trailing publish per 350 ms; the
    // trailing publish always runs, so nothing is dropped.
    private long lastPublishAt;
    private boolean publishPending;
    private long pendingPublishT0;
    private String pendingPublishNote;
    private int pendingPublishKind = -1;

    private boolean uiScrolling() {
        // Expire stale press flags: a clickable row child consumes
        // ACTION_UP, so the list touch listener may never clear
        // the flag — deferring publish/open forever.
        long now = System.currentTimeMillis();
        if (ScrollLogic.pressStale(itemTouchDown, itemTouchDownAt, now))
            itemTouchDown = false;
        if (ScrollLogic.pressStale(catTouchDown, catTouchDownAt, now))
            catTouchDown = false;
        return itemScrollState != android.widget.AbsListView
                        .OnScrollListener.SCROLL_STATE_IDLE
                || catScrollState != android.widget.AbsListView
                        .OnScrollListener.SCROLL_STATE_IDLE
                || itemTouchDown || catTouchDown;
    }

    /** User navigation is immediate: never let a press/scroll
     *  deferral flag swallow the open it just asked for. */
    private void clearPressFlags() {
        itemTouchDown = false; catTouchDown = false;
        quranTouchDown = false;
        itemScrollState = android.widget.AbsListView
                .OnScrollListener.SCROLL_STATE_IDLE;
        catScrollState = android.widget.AbsListView
                .OnScrollListener.SCROLL_STATE_IDLE;
        quranScrollState = android.widget.AbsListView
                .OnScrollListener.SCROLL_STATE_IDLE;
    }
    private boolean quranPressActive() {
        if (ScrollLogic.pressStale(quranTouchDown, quranTouchDownAt,
                System.currentTimeMillis())) quranTouchDown = false;
        return quranTouchDown;
    }

    /** Row-level press tracking (root cause, Ahmed v0.9.21 Quran
     *  search "can't open"): the touch listener sat on the
     *  AbsListView, but a clickable row child consumes DOWN/UP, so
     *  the list listener never ran and the press flag never set.
     *  A delayed search rebuild (150 ms) or API-search append then
     *  rebound rows mid-press and cancelled the mouse/touch click.
     *  Track on the row itself (return false: click still fires).
     *  kind: 0 home items, 1 home categories, 2 Quran. */

    // ---- v0.9.24 guaranteed press (radical click fix) ----
    // Ahmed: mouse click on Quran reciter still did nothing in
    // v0.9.23, after four narrower fixes. Android click delivery
    // (row OnClick + AdapterView onItemClick) is cancelled when
    // a rebind/recycle lands between DOWN and UP. So we no longer
    // rely on it for mouse/touch: capture the row's stable
    // identity at DOWN, decide on UP ourselves, resolve identity
    // in the CURRENT data, open it, and toast "Opening ..." so a
    // press can never be silent. D-pad OK still uses onItemClick.
    private static final class PressState {
        String key; float x, y; long at; long gen;
        boolean secondary; // right-click: menu only, never open
    }
    private final java.util.Map<View, PressState> pressStates =
            new java.util.WeakHashMap<>();
    private void guaranteedPress(View row, int kind,
            Ui.StrFn identity, Ui.StrAction open,
            Ui.StrAction longPress) {
        row.setClickable(true);
        row.setFocusable(false);
        row.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            long now = System.currentTimeMillis();
            if (a == MotionEvent.ACTION_DOWN) {
                PressState st = new PressState();
                try { st.key = identity.get(); }
                catch (Exception ex) { st.key = null; }
                st.x = e.getX(); st.y = e.getY(); st.at = now;
                st.gen = pressGen;
                st.secondary = (e.getButtonState()
                        & MotionEvent.BUTTON_SECONDARY) != 0;
                pressStates.put(v, st);
                if (kind == 0) { itemTouchDown = true; itemTouchDownAt = now; }
                else if (kind == 1) { catTouchDown = true; catTouchDownAt = now; }
                else if (kind == 2) { quranTouchDown = true; quranTouchDownAt = now; }
                v.setPressed(true);
                return true;
            }
            if (a == MotionEvent.ACTION_MOVE) return true;
            if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                PressState st = pressStates.remove(v);
                v.setPressed(false);
                if (kind == 0) itemTouchDown = false;
                else if (kind == 1) catTouchDown = false;
                else if (kind == 2) quranTouchDown = false;
                // Right-click release must not open the row: the
                // context menu (context-click listener) is the
                // whole action. Same for a press whose list
                // changed meaning mid-press (tab/account/
                // category/search): say so, open nothing.
                boolean secondaryUp = (e.getButtonState()
                        & MotionEvent.BUTTON_SECONDARY) != 0;
                if (a == MotionEvent.ACTION_UP && st != null
                        && st.key != null && !st.secondary
                        && !secondaryUp) {
                    if (st.gen != pressGen) {
                        if (kind != 3) Toast.makeText(this,
                                "List changed \u2014 try again",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        okDownAt = 0; // this press, not remote OK
                        int d = ScrollLogic.pressDecision(st.at, now,
                                e.getX() - st.x, e.getY() - st.y,
                                Ui.dp(this, 28));
                        if (d == ScrollLogic.PRESS_CLICK)
                            open.run(st.key);
                        else if (d == ScrollLogic.PRESS_LONG
                                && longPress != null)
                            longPress.run(st.key);
                        // Long-press with no menu (season, Quran
                        // category): no-op. It used to OPEN the
                        // row on release, same as a click.
                    }
                }
                ui.postDelayed(kind == 2 ? this::quranFlushDeferred
                        : this::flushDeferredUi, 80);
                return true;
            }
            return false;
        });
    }
    private void openItemByKey(String key) {
        for (int i = 0; i < shown.size(); i++)
            if (shown.get(i).key().equals(key)) {
                onItemClicked(i); return;
            }
        Toast.makeText(this, "List changed — try again",
                Toast.LENGTH_SHORT).show();
    }
    private void itemMenuByKey(String key) {
        for (Item it : shown)
            if (it.key().equals(key)) { itemMenu(it); return; }
    }

    private void trackRowPress(View row, int kind) {
        row.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            long now = System.currentTimeMillis();
            if (a == MotionEvent.ACTION_DOWN) {
                if (kind == 0) { itemTouchDown = true; itemTouchDownAt = now; }
                else if (kind == 1) { catTouchDown = true; catTouchDownAt = now; }
                else { quranTouchDown = true; quranTouchDownAt = now; }
            } else if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                if (kind == 0) itemTouchDown = false;
                else if (kind == 1) catTouchDown = false;
                else quranTouchDown = false;
                ui.postDelayed(kind == 2 ? this::quranFlushDeferred
                        : this::flushDeferredUi, 80);
            }
            return false;
        });
    }

    /** Apply UI work deferred while scrolling/pressing. */
    private void flushDeferredUi() {
        if (uiScrolling()) {
            if (pendingNotify || publishDeferred)
                ui.postDelayed(this::flushDeferredUi,
                        ScrollLogic.PRESS_STALE_MS + 100);
            return;
        }
        if (pendingNotify) {
            pendingNotify = false;
            int pf = pendingNotifyFirst, pt = pendingNotifyTop;
            pendingNotifyFirst = -1;
            android.widget.AbsListView active = activeList();
            if (active != null
                    && active.getAdapter() instanceof ArrayAdapter)
                notifyPreserving(active,
                        (ArrayAdapter<?>) active.getAdapter(),
                        pf, pt, null);
        }
        if (publishDeferred) {
            if (tab == 0 && !shown.isEmpty()
                    && streamStartYieldActive()) {
                // Yield extended by a newer channel start:
                // keep coalescing, recheck at its end.
                ui.postDelayed(this::flushDeferredUi,
                        Math.max(50,
                                Learn.streamStartYieldUntilMs()
                                        - System.currentTimeMillis()
                                        + 50));
                return;
            }
            publishDeferred = false;
            publishCurrent(deferredPublishT0, deferredPublishNote,
                    true, deferredPublishKind);
        }
    }

    /** Count at the right of the search row (sample):
     *  "218,244 movies · 7/7 ready" (version label sits beside
     *  it). While a category /
     *  search subset is showing, its size leads. */
    private String formatCount(String progress) {
        String[] names = {"live", "movies", "series"};
        StringBuilder sb = new StringBuilder();
        long total = lastTotals[Math.min(tab, 2)];
        if (total <= 0) return "";
        if ((selCat != null || selSpecial != 0 || searchActive)
                && totalShownExact && totalShownTab == tab
                && totalShown > 0 && totalShown != total)
            sb.append(ScrollLogic.formatGrouped(totalShown))
              .append(" of ");
        sb.append(ScrollLogic.formatGrouped(total))
          .append(' ').append(names[Math.min(tab, 2)]);
        if (progress != null && !progress.isEmpty())
            sb.append("  ·  ").append(progress);
        else if (allMode)
            sb.append("  ·  ").append(store.accounts().size())
              .append('/').append(store.accounts().size()).append(" ready");
        return sb.toString();
    }

    /** Slim line under the content search: per-server counts for
     *  the CURRENT section (All mode), updated age, expiry, note.
     *  Single line, ellipsised; never reflows the body. */
    private String formatStatus(String note, String progress) {
        StringBuilder sb = new StringBuilder();
        if (allMode && lastPerServerTab == tab) {
            for (Account a : store.accounts()) {
                Long n = lastPerServer.get(a.id);
                if (n != null) {
                    if (sb.length() > 0) sb.append("  ·  ");
                    sb.append(a.name);
                    String lb = acctLabels.get(a.id);
                    if (lb != null) sb.append(' ').append(lb);
                    sb.append(' ')
                      .append(ScrollLogic.formatGrouped(n));
                }
            }
        } else if (!allMode && acct != null) {
            sb.append(acct.name);
            String lb = StartLogic.accountStatusLabel(
                    acctStatus, expiry);
            if (!lb.isEmpty()) sb.append("  ").append(lb);
        }
        if (lastUpdatedAt > 0) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append("updated ").append(ageText(lastUpdatedAt));
        }
        if (!expiry.isEmpty() && !allMode) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(StartLogic.accountExpired(acctStatus, expiry)
                    ? "expired " : "expires ").append(expiry);
        }
        if (note != null && !note.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(note);
        }
        return sb.toString();
    }

    /** Refresh count (search row) + per-server line together. */
    private void refreshStatusLine(String note, String progress) {
        if (countLabel != null)
            setTextIfChanged(countLabel, formatCount(progress));
        if (status != null) {
            String line = formatStatus(note, progress);
            if (!line.isEmpty()) setTextIfChanged(status, line);
        }
    }

    private void publishCurrent(long t0, String note) {
        publishCurrent(t0, note, false, -1);
    }

    /** changedKind: the catalogue kind this publish is about
     *  (0/1/2), or -1 = anything/unknown (M3U whole file,
     *  initial/final). A publish for another kind than the
     *  tab on screen updates counts/status only: re-querying
     *  the current tab's categories+items after every Movies
     *  stage while Ahmed watches Live was pure waste (and a
     *  rebind risk) several times per refresh. */
    private void publishCurrent(long t0, String note, int kind) {
        publishCurrent(t0, note, false, kind);
    }

    private void publishCurrent(long t0, String note,
            boolean force) {
        publishCurrent(t0, note, force, -1);
    }

    private synchronized void publishCurrent(long t0, String note,
            boolean force, int kind) {
        long now = System.currentTimeMillis();
        if (!force && now - lastPublishAt < 350) {
            pendingPublishT0 = t0;
            pendingPublishNote = note;
            // Coalesced kinds merge: same kind stays, mixed
            // or unknown becomes -1 (publish everything).
            pendingPublishKind = publishPending
                    && pendingPublishKind != kind
                    ? -1 : kind;
            if (!publishPending) {
                publishPending = true;
                ui.postDelayed(() -> {
                    long pt0; String pnote; int pkind;
                    synchronized (MainActivity.this) {
                        publishPending = false;
                        pt0 = pendingPublishT0;
                        pnote = pendingPublishNote;
                        pkind = pendingPublishKind;
                    }
                    publishCurrent(pt0, pnote, true, pkind);
                }, 360);
            }
            return;
        }
        lastPublishAt = now;
        doPublish(t0, note, kind);
    }

    /**
     * Publish DB state to the CURRENT screen/targets/selection (not
     * the targets captured when a refresh started): switching
     * account or category mid-refresh still gets the current list
     * updated as stages land, and a publish can never revert the
     * user's category — it re-queries whatever is selected now.
     */
    private volatile long publishSeq;

    private void doPublish(long t0, String note, int kind) {
        // Fresh catalogue rows: a cached complete search set may
        // now be missing new matches; never refine from it.
        // Only this tab's kind can change its search results.
        if (kind < 0 || kind == tab) {
            searchCacheSig = null; searchCacheItems = null;
            searchCacheTokens = null;
        }
        // Totals/meta are DB work: never on the UI thread (the
        // trailing/fling-retry publishes arrive there).
        final long seq = ++publishSeq;
        final int pubTab0 = tab;
        new Thread(() -> {
        List<String> ids = targetIds();
        if (ids.isEmpty()) return;
        final int pubTab = pubTab0;
        java.util.Map<String, Long> perServer =
                new java.util.HashMap<>();
        long[] t = db.totalsAndCounts(ids, pubTab, perServer);
        long oldest = Long.MAX_VALUE;
        for (String id : ids) {
            long at = db.lastRefresh(id);
            if (at > 0) oldest = Math.min(oldest, at);
        }
        final long updatedAt = oldest == Long.MAX_VALUE ? 0 : oldest;
        String[] meta = db.meta(ids.get(0));
        for (String id : ids) {
            String[] mm = db.meta(id);
            // Prewarm allowed-formats cache from meta this
            // publish already read: channel start then
            // needs no SQLite query for formats.
            if (mm.length > 2 && mm[2] != null)
                serverFormats.put(id, mm[2]);
            String lb = Api.accountLabel(mm);
            if (lb.isEmpty()) acctLabels.remove(id);
            else acctLabels.put(id, lb);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        ui.post(() -> {
            if (seq != publishSeq) return; // a newer publish owns UI
            if (screen != SCR_HOME || status == null) return;
            expiry = meta[0]; connections = meta[1];
            acctStatus = meta.length > 3 ? meta[3] : "";
            lastTotals = t; lastPerServer = perServer;
            lastPerServerTab = pubTab; lastUpdatedAt = updatedAt;
            String progress = progressSummary();
            refreshStatusLine(note, progress);
            // Another kind landed: counts/status above are
            // current; the lists on screen did not change.
            if (kind >= 0 && kind != tab) return;
            // Stream starting on Live: counts/status above
            // already updated; defer the list rebind until
            // the capped yield ends. Coalesced latest-wins
            // via publishDeferred; preserveNextBind on the
            // eventual bind keeps selection/scroll. Empty
            // list (first load) never defers: rows needed.
            if (tab == 0 && !shown.isEmpty()
                    && streamStartYieldActive()) {
                deferredPublishKind = publishDeferred
                        && deferredPublishKind != kind
                        ? -1 : kind;
                publishDeferred = true;
                deferredPublishT0 = t0;
                deferredPublishNote = note;
                long wait = Math.max(50,
                        Learn.streamStartYieldUntilMs()
                                - System.currentTimeMillis() + 50);
                ui.postDelayed(this::flushDeferredUi, wait);
                return;
            }
            if (uiScrolling()) {
                // Never drop the publish, never rebind mid-scroll:
                // flushDeferredUi runs it at scroll-idle; the timer
                // is a safety net if an idle event is ever lost.
                deferredPublishKind = publishDeferred
                        && deferredPublishKind != kind
                        ? -1 : kind;
                publishDeferred = true;
                deferredPublishT0 = t0; deferredPublishNote = note;
                ui.postDelayed(() -> {
                    if (publishDeferred && !uiScrolling())
                        flushDeferredUi();
                }, 900);
                return;
            }
            refreshCats();
            // A user query (category click etc.) is in flight: it owns
            // the items list + loading badge. Publishing over it used
            // to supersede/queue behind it and erase its feedback.
            if (pendingUserItemsToken != 0) return;
            // Deep-scrolled (multiple pages loaded): NEVER replace the
            // window with one page (v0.9.9 scroll-jump fix). Counts +
            // categories above still update; rows refresh on the next
            // explicit category/tab/search/account/sort change, and
            // paging keeps reading fresh rows from the DB meanwhile.
            if (baseOffset > 0 || shown.size() > PAGE) return;
            preserveNextBind = true; // background update: never blank/jump
            String q = search == null ? ""
                    : search.getText().toString().trim();
            if (selSpecial != 0 && !q.isEmpty()) doSearch(q);
            else {
                // Reload the window the user is looking at, not page 1.
                if (q.isEmpty() && selSpecial == 0)
                    restoreOffset = baseOffset;
                refreshItems();
            }
        });
        }, "publish").start();
    }

    /** Show/update the failure banner, once per account per load. */
    private void announceFailure(int gen, Account a, String msg) {
        synchronized (failureAnnounced) {
            if (!failureAnnounced.add(gen + ":" + a.id)) return;
        }
        synchronized (failedAccts) {
            failedAccts.put(a.id, a.name + ": " + msg);
        }
        ui.post(this::refreshBanner);
    }

    private void refreshBanner() {
        if (bannerRow == null || bannerText == null) return;
        String text;
        synchronized (failedAccts) {
            if (failedAccts.isEmpty()) {
                bannerRow.setVisibility(View.GONE);
                return;
            }
            text = "⚠ Update failed: "
                    + SearchIndex.join("; ", failedAccts.values())
                    + "  (showing saved lists)";
        }
        bannerText.setText(text);
        bannerRow.setVisibility(screen == SCR_HOME
                ? View.VISIBLE : View.GONE);
    }

    /** Retry only the failed accounts, forced. */
    private void retryFailed() {
        java.util.Set<String> ids;
        synchronized (failedAccts) {
            ids = new java.util.HashSet<>(failedAccts.keySet());
            failedAccts.clear();
        }
        if (bannerRow != null) bannerRow.setVisibility(View.GONE);
        List<Account> targets = new ArrayList<>();
        for (Account a : store.accounts())
            if (ids.contains(a.id)) targets.add(a);
        if (!targets.isEmpty()) loadCatalogue(true, targets);
        else loadCatalogue(true);
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        if (m.contains("Account status:")) {
            String st = m.substring(m.indexOf(':') + 1).trim();
            return StartLogic.accountExpired(st, "")
                    ? "Account expired"
                    : "Account " + st.toLowerCase(java.util.Locale.US);
        }
        if (m.contains("Unable to resolve host")) return "Cannot find the server. Check the address and your internet.";
        if (m.contains("timed out") || m.contains("Timeout"))
            return "The server took too long to answer.";
        if (m.contains("Malformed") || m.contains("Expected")
                || m.contains("Unterminated"))
            return "The server did not return a playlist. Check the server address and login.";
        if (m.contains("Connection refused"))
            return "The server refused the connection. Check the address and port.";
        return m;
    }

    private void refreshCats() {
        if (screen != SCR_HOME) return; // return path re-refreshes
        if (targetIds().isEmpty()) {
            // No IPTV account: Favourites/Continue/All rows only.
            allCats = new ArrayList<>();
            catTotal = 0;
            catsLoadedKey = null;
            catTotalKey = null;
            cachedFavCount = favCountFor(tab);
            cachedContCount = continueCountFor(tab);
            applyCatFilter();
            return;
        }
        final long token = ++catsToken;
        final int t = tab;
        final List<String> ids = targetIds();
        final boolean all = allMode;
        final String cacheKey = SearchIndex.join(",", ids) + "|" + t + "|" + all;
        // Cached categories show INSTANTLY (tab/account switch);
        // the background query below then updates them in place.
        List<Cat> cached = catsCache.get(cacheKey);
        // get() reorders the access-order cache, which decides
        // which duplicate category id wins in catLabelMap().
        invalidateCatLabels();
        if (cached != null && !cached.isEmpty()) {
            allCats = new ArrayList<>(cached);
            Long ct = catsTotalCache.get(cacheKey);
            if (ct != null) { catTotal = ct; catTotalKey = cacheKey; }
            catsLoadedKey = cacheKey;
            applyCatFilter();
        }
        final long catT0 = System.currentTimeMillis();
        catsQueries.submit(() -> {
            if (token != catsToken) return; // superseded: no DB work
            List<Cat> cats;
            long catTotalFinal;
            List<Cat> processed;
            int favN, contN;
            final java.util.Map<String, String> hiddenLabels =
                    new java.util.HashMap<>();
            try {
                cats = db.cats(ids, t, all, acctNameMap());
                // "All" count = real item total (Db caches totals;
                // the raw COUNT over 100k rows no longer runs per
                // publish/refresh).
                catTotalFinal = ids.isEmpty() ? 0 : db.totals(ids)[t];
                // All processing OFF the UI thread. The old code did
                // this on the UI thread with an O(n^2) sub-category
                // scan (thousands of categories x thousands) plus a
                // SharedPreferences read per category: that was the
                // "categories take long to show" stall.
                java.util.Set<String> hidden = store.hiddenCats();
                List<Cat> visible = new ArrayList<>();
                for (Cat c : cats)
                    if (!hidden.contains(c.id)) visible.add(c);
                    else hiddenLabels.put(t + "|" + c.id, c.name);
                java.util.Map<String, List<Cat>> children =
                        new java.util.HashMap<>();
                java.util.Set<String> idsPresent = new java.util.HashSet<>();
                for (Cat c : visible) idsPresent.add(c.id);
                for (Cat c : visible)
                    if (c.parent != null && !c.parent.isEmpty()
                            && idsPresent.contains(c.parent))
                        { List<Cat> ch = children.get(c.parent);
                          if (ch == null) { ch = new ArrayList<>();
                              children.put(c.parent, ch); }
                          ch.add(c); }
                processed = new ArrayList<>(visible.size());
                for (Cat c : visible) {
                    if (c.parent != null && !c.parent.isEmpty()
                            && idsPresent.contains(c.parent)) continue;
                    processed.add(c);
                    List<Cat> chs = children.get(c.id);
                    if (chs != null) for (Cat ch : chs) {
                        if (!ch.name.startsWith("    "))
                            ch.name = "    \u21b3 " + ch.name;
                        processed.add(ch);
                    }
                }
                for (Cat c : processed)
                    c.norm = SearchIndex.normalize(c.name);
                favN = favCountFor(t); contN = continueCountFor(t);
                BugReport.timing("categories load",
                        System.currentTimeMillis() - catT0, cats.size());
            } catch (Exception e) {
                return; // cached categories (if any) stay on screen
            }
            final List<Cat> result = processed;
            final long total = catTotalFinal;
            ui.post(() -> {
                if (token != catsToken || t != tab
                        || screen != SCR_HOME) return;
                catTotal = total;
                cachedFavCount = favN; cachedContCount = contN;
                allCats = result;
                hiddenCatLabels.putAll(hiddenLabels);
                catsCache.put(cacheKey, new ArrayList<>(result));
                catsTotalCache.put(cacheKey, total);
                catsLoadedKey = cacheKey;
                catTotalKey = cacheKey;
                invalidateCatLabels();
                applyCatFilter();
            });
        });
    }

    /** Category filter: Arabic-normalised substring over loaded cats. */
    private void applyCatFilter() {
        String q = catSearch == null ? "" : catSearch.getText().toString().trim();
        if (q.isEmpty()) {
            shownCats = new ArrayList<>(allCats);
        } else {
            String nq = SearchIndex.normalize(q);
            shownCats = new ArrayList<>();
            for (Cat c : allCats) {
                if (c.norm == null)
                    c.norm = SearchIndex.normalize(c.name);
                if (c.norm.contains(nq)) shownCats.add(c);
            }
        }
        long[] catsSig = catsSig(q);
        if (!restoreCatsPending && catList != null
                && catAdapterInst != null
                && catList.getAdapter() == catAdapterInst
                && sigEquals(catsSig, lastCatsSig)) {
            // Publish with identical category rows/selection:
            // no rebind, scroll/selection/press untouched.
            return;
        }
        invalidateCatLabels(); // shownCats content changed
        if (catList != null) {
            int first = restoreCatsPending ? savedCatFirst
                    : catList.getFirstVisiblePosition();
            View cv = catList.getChildAt(0);
            int top = restoreCatsPending ? savedCatTop
                    : (cv == null ? 0 : cv.getTop() - catList.getPaddingTop());
            // Selection follows the applied state by ID. If the
            // selected category is filtered out by category search,
            // sel stays -1: do NOT move selection to "All" — the old
            // code did, and the async onItemSelected echo then
            // re-selected All and reverted the user's category.
            View selChild0 = catList.getChildAt(
                    catList.getSelectedItemPosition() - first);
            int selTop0 = selChild0 == null ? top
                    : selChild0.getTop() - catList.getPaddingTop();
            int sel = -1;
            if (selSpecial != 0) sel = selSpecial - 1;
            else if (selCat != null) {
                for (int i = 0; i < shownCats.size(); i++)
                    if (selCat.equals(shownCats.get(i).id)) { sel = i + 3; break; }
            } else if (restoreCatsPending) sel = Math.max(2, first);
            else sel = 2; // All
            boolean restore = restoreCatsPending;
            restoreCatsPending = false;
            ArrayAdapter<Cat> adapter = catAdapter();
            if (catList.getAdapter() != adapter)
                catList.setAdapter(adapter); // setAdapter rebinds
            else notifyCatsPreserving(); // exactly one notify
            lastCatsSig = catsSig;
            int count = shownCats.size() + 3;
            if (count > 0 && sel >= 0) {
                sel = Math.min(sel, count - 1);
                if (restore && (savedCatLast < first
                        || ScrollLogic.selInWindow(first,
                                savedCatLast, sel))) {
                    // Back from Settings/dashboard: scroll +
                    // selection, selected row in its saved place
                    // (was: first row's offset, pinned near top).
                    programmaticCatSelection(sel, true,
                            ScrollLogic.restoreSelOffset(first, top,
                                    sel, scaledDp(
                                            ScrollLogic.catRowDp())
                                            + Ui.dp(this, 1),
                                    catList.getHeight()));
                } else if (restore && first > 0) {
                    // Applied category was outside the saved
                    // window (wheel-scrolled away): restore the
                    // scroll, never jump back to it. Its fill
                    // paints when it scrolls back into view.
                    programmaticCatSelection(
                            Math.min(first, count - 1), true, top);
                } else if (first > 0
                        && (sel < first
                            || sel > catList.getLastVisiblePosition())) {
                    // Wheel/touch-scrolled deep away from the applied
                    // category: a publish must preserve scroll, never
                    // snap back to the applied row at the top.
                    programmaticCatSelection(
                            Math.min(first, count - 1), true, top);
                } else if (catList.hasFocus()) {
                    // Focused: selection must sit on the applied
                    // category. One programmatic move only — a second
                    // would leave an unsuppressed echo of the first.
                    if (catList.getSelectedItemPosition() != sel)
                        programmaticCatSelection(sel, false, 0);
                } else if (first > 0) {
                    // Not focused (mouse/touch publish): keep
                    // the selected category in its exact place.
                    // Reselecting the first visible row moved
                    // the selection up on every update.
                    if (ScrollLogic.selInWindow(first,
                            catList.getLastVisiblePosition(), sel)
                            && catList.getSelectedItemPosition()
                                    == sel)
                        programmaticCatSelection(sel, true,
                                selTop0);
                    else programmaticCatSelection(
                            Math.min(first, count - 1), true, top);
                }
            }
        }
    }

    private java.util.Map<String, String> acctNameMap() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (Account a : store.accounts()) m.put(a.id, a.name);
        return m;
    }

    /**
     * Build the SQL query for the current tab/category/search.
     * Hidden categories are excluded in every branch, search
     * included.
     */
    private Db.Query buildQuery(String searchQ) {
        Db.Query q = new Db.Query();
        pendingKnownTotal = -1; // only proven cases below set it
        boolean searching = searchQ != null && !searchQ.isEmpty();
        boolean catBranch = false;
        List<String> branchRawCats = null;
        List<String> ids = searching && searchAllAccounts
                ? allIds() : targetIds();
        if (ids.isEmpty()) {
            q.where = "0"; q.args = new ArrayList<>();
            return q;
        }
        StringBuilder w = new StringBuilder(
                "acctId IN (" + Db.marks(ids.size()) + ")");
        List<String> args = new ArrayList<>(ids);
        w.append(" AND kind=?"); args.add(String.valueOf(tab));
        if (searching) {
            List<String> toks = SearchIndex.tokenize(searchQ);
            // Longest token first: AND short-circuits, so the most
            // selective LIKE rejects almost every row and the
            // short/common tokens ("the", "2025") rarely run.
            java.util.Collections.sort(toks,
                    (a, b) -> Integer.compare(b.length(), a.length()));
            // Search text with no searchable token (%, _, !!!)
            // must match nothing, not everything in scope.
            if (toks.isEmpty()) w.append(" AND 0");
            for (String tok : toks) {
                // One LIKE, no lower() alloc per row: sparse norm
                // (Arabic/apostrophe names) when present, else the
                // plain ASCII name — LIKE is ASCII case-insensitive
                // and the token is already normalised/lowercase.
                // Was (nameNorm LIKE ? OR lower(name) LIKE ?): two
                // LIKEs + a lower() string per scanned row.
                w.append(" AND coalesce(nullif(nameNorm,''),name) LIKE ?");
                args.add("%" + tok + "%");
            }
            excludeHidden(w, args, null);
        } else if (selCat != null && selCat.indexOf('|') > 0
                && !store.hiddenCats().contains(selCat)
                && ids.contains(selCat.substring(0, selCat.indexOf('|')))) {
            int bar = selCat.indexOf('|');
            catBranch = true;
            // Parent category includes its sub-categories.
            List<String> catIds = new ArrayList<>();
            catIds.add(selCat.substring(bar + 1));
            for (Cat c : allCats)
                if (selCat.equals(c.parent) && c.id != null) {
                    int b2 = c.id.indexOf('|');
                    if (b2 > 0) catIds.add(c.id.substring(b2 + 1));
                }
            branchRawCats = catIds;
            w.append(" AND acctId=? AND cat IN (")
                    .append(Db.marks(catIds.size())).append(")");
            args.add(selCat.substring(0, bar));
            args.addAll(catIds);
            // Still hide hidden sub-categories of this parent,
            // except the category the user just opened.
            excludeHidden(w, args, selCat);
        } else {
            excludeHidden(w, args, null);
        }
        boolean dedupe = store.settingBool("dedupe_titles", false);
        if (!searching && selSpecial == 0 && !dedupe) {
            // Exact known total, so loadFirstPage can skip the
            // COUNT rescan after a full page. Search/dedupe and
            // any hidden category that can remove rows from
            // this query keep the COUNT (known total would be
            // wrong there). catsLoadedKey/catTotalKey prove the
            // counts belong to this tab + account scope.
            String scopeKey = SearchIndex.join(",", ids)
                    + "|" + tab + "|" + allMode;
            java.util.Set<String> hidden = store.hiddenCats();
            if (selCat == null && hidden.isEmpty()
                    && scopeKey.equals(catTotalKey)) {
                pendingKnownTotal = catTotal; // All
            } else if (catBranch && branchRawCats != null
                    && scopeKey.equals(catsLoadedKey)) {
                String selAcct = selCat.substring(
                        0, selCat.indexOf('|'));
                boolean hiddenAffects = false;
                for (String h : hidden) {
                    if (h == null) continue;
                    int hb = h.indexOf('|');
                    if (hb > 0 && selAcct.equals(h.substring(0, hb))
                            && branchRawCats.contains(
                                    h.substring(hb + 1)))
                        hiddenAffects = true;
                }
                if (!hiddenAffects) {
                    // Cat.count is the import tally for exactly
                    // (account, kind, cat): sum the selected
                    // category + its sub-categories, once per
                    // id. Duplicate rows with disagreeing
                    // counts, or the selected category missing
                    // from allCats, keep the COUNT.
                    java.util.Map<String, Integer> counts =
                            new java.util.HashMap<>();
                    boolean exact = true;
                    for (Cat c : allCats) {
                        if (c.id == null || !c.id.startsWith(
                                selAcct + "|")) continue;
                        if (!selCat.equals(c.id)
                                && !selCat.equals(c.parent))
                            continue;
                        Integer prev = counts.put(c.id, c.count);
                        if (prev != null && prev != c.count)
                            exact = false;
                    }
                    if (exact && counts.containsKey(selCat)) {
                        long sum = 0;
                        for (int n : counts.values()) sum += n;
                        pendingKnownTotal = sum;
                    }
                }
            }
        }
        if (dedupe) {
            // Query-level dedupe (Db.Query is where/args/order only):
            // keep the first-stored row per normalised title. Counts
            // and paging stay exact because count() uses the same
            // where. Empty names never collapse into each other.
            String base = w.toString();
            List<String> dupArgs = new ArrayList<>(args);
            // items is WITHOUT ROWID (storage slimming): identity
            // is the PK (acctId,kind,seq,id), keep the first per title.
            w = new StringBuilder("(").append(base)
                    .append(") AND (acctId,kind,seq) IN"
                            + " (SELECT acctId,kind,MIN(seq) FROM items"
                            + " WHERE (").append(base).append(")"
                            + " GROUP BY CASE WHEN name IS NULL"
                            + " OR name='' THEN 'row:' || acctId || kind"
                            + " || seq || id ELSE coalesce("
                            + "nullif(nameNorm,''),lower(name)) END)");
            args.addAll(dupArgs);
        }
        q.where = w.toString(); q.args = args;
        // @ACCT@ = user's server order: All-accounts lists group
        // by server in that order (categories too, Db.cats).
        q.acctOrder = new ArrayList<>(ids);
        switch (store.setting("sort", "Provider order")) {
            case "A–Z": q.order = "coalesce(nullif(nameNorm,''),lower(name)),@ACCT@,seq"; break;
            case "Z–A": q.order = "coalesce(nullif(nameNorm,''),lower(name)) DESC,@ACCT@,seq"; break;
            case "Channel number": q.order = "@ACCT@,seq"; break; // provider seq = channel no.
            case "Newest added": q.order = "seq DESC,@ACCT@"; break;
            default: q.order = "@ACCT@,seq";
        }
        return q;
    }

    /** Append NOT(acctId,cat) exclusions for hidden cats. */
    private void excludeHidden(StringBuilder w, List<String> args,
            String exceptCatId) {
        java.util.Set<String> excluded = store.hiddenCats();
        for (String h : excluded) {
            if (h == null || h.equals(exceptCatId)) continue;
            int bar = h.indexOf('|');
            if (bar < 0) continue;
            w.append(" AND NOT (acctId=? AND cat=?)");
            args.add(h.substring(0, bar)); args.add(h.substring(bar + 1));
        }
    }

    /** Page-level dedupe for key lists (favourites/continue/search). */
    private List<Item> dedupePage(List<Item> in) {
        if (!store.settingBool("dedupe_titles", false)) return in;
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<Item> out = new ArrayList<>();
        for (Item it : in) {
            String n = SearchIndex.normalize(
                    it.name == null ? "" : it.name.trim());
            if (n.isEmpty() || seen.add(n)) out.add(it);
        }
        return out;
    }

    /**
     * Start an items query for the CURRENT state. Every caller
     * (category, tab, account, search, sort, background publish)
     * funnels here or to doSearch/refreshKeyItems; each start bumps
     * itemsToken synchronously and only the newest token may bind.
     * The loading badge shows until that bind (or its error).
     */
    private void refreshItems() {
        if (screen != SCR_HOME || search == null) return;
        if (targetIds().isEmpty() && selSpecial == 0) {
            shown.clear();
            totalShown = 0; totalShownExact = true; totalShownTab = tab;
            baseOffset = 0;
            bindItems(true, false);
            if (status != null) setTextIfChanged(status,
                    "No IPTV account yet — press Add account at the top, "
                    + "or use the MP3Quran tab (no account needed).");
            if (countLabel != null) setTextIfChanged(countLabel, "");
            return;
        }
        String q = search.getText().toString().trim();
        searchActive = !q.isEmpty();
        if (selSpecial != 0 && q.isEmpty()) {
            refreshKeyItems();
            return;
        }
        if (!q.isEmpty() && selSpecial == 0) {
            doSearch(q);
            return;
        }
        query = buildQuery(q);
        pendingBindStatus = null;
        loadFirstPage("Loading " + currentSelectionLabel() + "…");
    }

    private void loadFirstPage(String loadingLabel) {
        final Db.Query q = query;
        final long token = nextItemsToken();
        loadingPage = false; // supersede any paging of the old query
        final int offset = restoreOffset;
        restoreOffset = 0;
        final boolean preserve = preserveNextBind;
        preserveNextBind = false;
        final boolean restore = restoreItemsPending;
        restoreItemsPending = false;
        final int loadTab = tab;
        final String statusTemplate = pendingBindStatus;
        pendingBindStatus = null;
        final android.os.CancellationSignal signal = itemsSignal;
        final String cacheSig = pendingSearchSig;
        final List<String> cacheTokens = pendingSearchTokens;
        pendingSearchSig = null; pendingSearchTokens = null;
        final long knownTotal = pendingKnownTotal;
        pendingKnownTotal = -1;
        setItemsLoading(true, loadingLabel);
        // Background publish (preserve) = low priority; every user
        // action (category/tab/search/sort/account) jumps the queue.
        final int prio = preserve ? 1 : 0;
        if (prio == 0) pendingUserItemsToken = token;
        final long loadT0 = System.currentTimeMillis();
        submitItems(prio, () -> {
          try {
            if (token != itemsToken) return; // superseded: skip DB work
            // Page FIRST, count after: COUNT(*) over the whole
            // section (or a LIKE search scan) used to delay the
            // first visible rows. Bind the page as soon as it
            // lands; the exact total follows for paging/status.
            int off = offset;
            List<Item> page = db.page(q, off, PAGE, signal);
            if (page.isEmpty() && off > 0) { off = 0; page = db.page(q, 0, PAGE, signal); }
            final int base = off;
            final List<Item> result = page;
            ui.post(() -> {
                if (pendingUserItemsToken == token)
                    pendingUserItemsToken = 0;
                if (token != itemsToken || screen != SCR_HOME) return;
                // Provisional total: a full page means there may be
                // more; the count below makes it exact.
                totalShown = base + result.size()
                        + (result.size() >= PAGE ? PAGE : 0);
                totalShownTab = loadTab;
                totalShownExact = result.size() < PAGE;
                refreshStatusLine(null, progressSummary());
                baseOffset = base;
                if (preserve && !restore
                        && publishPageUnchanged(result, base)) {
                    // Identical page already on screen: keep the
                    // existing shown objects/scroll/selection and
                    // skip the rebind (publish storm). Totals
                    // still update below.
                    setItemsLoading(false, null);
                    return;
                }
                shown.clear(); shown.addAll(result);
                bindItems(preserve, restore);
            });
            if (token != itemsToken) return; // stale: skip COUNT scan
            // Partial page = exact total already known. The COUNT
            // rescan of the same 237k-row LIKE search (81 results)
            // was pure waste and blocked the next keystroke.
            if (result.size() < PAGE) {
                long total = base + result.size();
                if (cacheSig != null && base == 0) {
                    // Complete result set: typing forward refines
                    // from memory, no rescan (see doSearch).
                    searchCacheSig = cacheSig;
                    searchCacheTokens = cacheTokens;
                    searchCacheItems = new ArrayList<>(result);
                }
                BugReport.timing(preserve ? "list refresh" : "list load",
                        System.currentTimeMillis() - loadT0, total);
                ui.post(() -> {
                    if (token != itemsToken || screen != SCR_HOME) return;
                    totalShown = total;
                    totalShownTab = loadTab; totalShownExact = true;
                    refreshStatusLine(null, progressSummary());
                    if (statusTemplate != null && status != null)
                        setTextIfChanged(status, String.format(
                                java.util.Locale.US, statusTemplate, total));
                });
                return;
            }
            // Known exact total (All/category counts, proven in
            // buildQuery) skips the COUNT rescan of the whole
            // partition. A known total below the page just read
            // is provably stale (refresh landed mid-query):
            // COUNT then, never show/paginate from a wrong total.
            long total = knownTotal >= base + result.size()
                    ? knownTotal : db.count(q, signal);
            BugReport.timing(preserve ? "list refresh" : "list load",
                    System.currentTimeMillis() - loadT0, total);
            ui.post(() -> {
                if (token != itemsToken || screen != SCR_HOME) return;
                totalShown = total;
                totalShownTab = loadTab; totalShownExact = true;
                refreshStatusLine(null, progressSummary());
                if (statusTemplate != null && status != null)
                    setTextIfChanged(status, String.format(
                            java.util.Locale.US, statusTemplate, total));
            });
          } catch (Throwable e) {
            // Throwable, not just Exception: an OOM here used to
            // leave pendingUserItemsToken set forever, silently
            // stopping every later publish from refreshing items.
            ui.post(() -> {
                if (pendingUserItemsToken == token)
                    pendingUserItemsToken = 0;
                if (token != itemsToken) return;
                setItemsLoading(false, null);
                playError("Could not load list",
                        e instanceof Exception ? (Exception) e
                                : new Exception(e));
            });
          }
        });
    }

    private void loadNextPage() {
        if (loadingPage || query == null
                || baseOffset + shown.size() >= totalShown) return;
        loadingPage = true;
        final long token = itemsToken;
        loadingPageToken = token;
        final Db.Query q = query;
        final int offset = baseOffset + shown.size();
        final Item lastShown = shown.isEmpty() ? null
                : shown.get(shown.size() - 1);
        final long pageT0 = System.currentTimeMillis();
        // Existing priority pool, not a new Thread per page:
        // paging is user scroll (prio 0, jumps publish), and a
        // superseded page skips its DB work entirely. The
        // loadingPage flag is owned by loadingPageToken: a
        // stale task must not clear the new query's flag.
        submitItems(0, () -> {
            if (token != itemsToken) return;
            List<Item> page;
            try {
                page = db.pageAfter(q, lastShown, PAGE);
                if (page == null) page = db.page(q, offset, PAGE);
            }
            catch (Throwable e) { page = null; } // flag cleared in post
            BugReport.timing("list next page",
                    System.currentTimeMillis() - pageT0,
                    page == null ? 0 : page.size());
            final List<Item> result = page;
            ui.post(() -> {
                // Only the query that started paging may clear the
                // flag; a superseded page must not unlock paging for
                // the new query (duplicate rows) nor wedge it.
                if (loadingPageToken == token) loadingPage = false;
                if (token != itemsToken || result == null
                        || result.isEmpty()) return;
                android.widget.AbsListView active = activeList();
                int first = active.getFirstVisiblePosition();
                View child = active.getChildAt(0);
                int top = child == null ? 0
                        : child.getTop() - active.getPaddingTop();
                shown.addAll(result);
                // Sliding window: cap memory, drop in one PAGE chunk
                // and restore the exact visual position. The notify
                // itself must restore the shifted index — a plain
                // notify syncs from the stale selection (top).
                int drop = ScrollLogic.trimDrop(first, shown.size(),
                        PAGE, 1500);
                if (drop > 0) {
                    shown.subList(0, drop).clear();
                    baseOffset += drop;
                    notifyItems(ScrollLogic.firstAfterDrop(first, drop),
                            top);
                } else {
                    notifyItems();
                }
                // Chain: if still near the end (fast fling / D-pad
                // held), keep loading until the catalogue ends.
                int visible = active.getLastVisiblePosition()
                        - active.getFirstVisiblePosition() + 1;
                if (active.getFirstVisiblePosition() + visible
                        >= shown.size() - 100)
                    loadNextPage();
            });
        });
    }

    private void loadPrevPage() {
        if (loadingPage || query == null || baseOffset == 0) return;
        loadingPage = true;
        final long token = itemsToken;
        loadingPageToken = token;
        final Db.Query q = query;
        final int offset = Math.max(0, baseOffset - PAGE);
        submitItems(0, () -> {
            if (token != itemsToken) return;
            List<Item> page;
            try { page = db.page(q, offset, baseOffset - offset); }
            catch (Exception e) { page = null; }
            final List<Item> result = page;
            ui.post(() -> {
                if (loadingPageToken == token) loadingPage = false;
                if (token != itemsToken || result == null
                        || result.isEmpty()) return;
                android.widget.AbsListView active = activeList();
                int first = active.getFirstVisiblePosition();
                View child = active.getChildAt(0);
                int top = child == null ? 0
                        : child.getTop() - active.getPaddingTop();
                int added = result.size();
                shown.addAll(0, result);
                baseOffset = offset;
                if (shown.size() > 1500)
                    shown.subList(1200, shown.size()).clear();
                // Keep the same rows on screen after prepending:
                // restore through the notify, not after it.
                notifyItems(ScrollLogic.firstAfterPrepend(first, added),
                        top);
            });
        });
    }

    private int pendingNotifyFirst = -1;
    private int pendingNotifyTop;

    private void notifyItems() { notifyItems(-1, 0); }

    private void notifyItems(int explicitFirst, int explicitTop) {
        android.widget.AbsListView active = activeList();
        if (itemTouchDown) {
            // Rebinding under a press cancels the click (channel
            // press sometimes did nothing). Data is already appended;
            // the notify flushes on release/idle, with its restore
            // target remembered.
            pendingNotify = true;
            if (explicitFirst >= 0) {
                pendingNotifyFirst = explicitFirst;
                pendingNotifyTop = explicitTop;
            }
        } else if (active.getAdapter() instanceof ArrayAdapter) {
            notifyPreserving(active,
                    (ArrayAdapter<?>) active.getAdapter(),
                    explicitFirst, explicitTop, null);
        }
        if (!itemFlinging)
            prefetchPostersAround(active.getFirstVisiblePosition());
    }

    private void prefetchPostersAround(int first) {
        if (shown.isEmpty() || "Off".equals(posterMode)) return;
        java.util.List<String> urls = new ArrayList<>();
        // AFTER the visible window only: claiming visible
        // posters here put them on the single prefetch thread
        // and binds then waited on that claim instead of the
        // 4-thread pool -- first screen loaded serially.
        int last = activeList() == null ? -1
                : activeList().getLastVisiblePosition();
        int from = Math.max(Math.max(0, first) + 18, last + 1);
        for (int i = from; i < shown.size() && urls.size() < 36; i++) {
            String u = shown.get(i).img;
            if (u != null && u.length() > 0) urls.add(u);
        }
        if (!urls.isEmpty()) Posters.prefetch(urls);
    }

    /** Favourite/history key belongs to the visible account scope?
     *  Specific-account mode shows only that account's keys; All
     *  mode (and explicit search-all) shows every account's. */
    private boolean keyInScope(String key) {
        if (allMode || searchAllAccounts) return true;
        String[] p = key.split(":", 3);
        if (p.length == 3) return acct != null && p[0].equals(acct.id);
        return true; // bare kind:id = active account (legacy)
    }

    private void sortKeyItems(List<Item> out, boolean favourites) {
        switch (store.setting("sort", "Provider order")) {
            case "A–Z":
                java.util.Collections.sort(out,
                        (a, b) -> a.name.compareToIgnoreCase(b.name));
                break;
            case "Z–A":
                java.util.Collections.sort(out,
                        (a, b) -> b.name.compareToIgnoreCase(a.name));
                break;
            case "Newest added":
                // Favourites keep insertion order (LinkedHashSet):
                // newest = reverse. Continue is already newest-first.
                if (favourites) java.util.Collections.reverse(out);
                break;
            default:
                break; // Provider order / Channel number: as stored
        }
    }

    /** This section's Favourites / Continue (keys preserved). */
    private void refreshKeyItems() {
        if (screen != SCR_HOME) return;
        query = null;
        final long token = nextItemsToken();
        loadingPage = false;
        final int special = selSpecial;
        final boolean preserve = preserveNextBind;
        if (!preserve) pendingUserItemsToken = token;
        preserveNextBind = false;
        final boolean restore = restoreItemsPending;
        restoreItemsPending = false;
        setItemsLoading(true, "Loading " + currentSelectionLabel() + "…");
        new Thread(() -> {
            List<Item> out = new ArrayList<>();
            try {
            if (special == 1) {
                for (String k : store.favsSnapshot()) {
                    if (!kindInSection(keyKind(k)) || !keyInScope(k))
                        continue;
                    Item it = itemForKey(k);
                    if (it != null) out.add(it);
                    if (out.size() >= 1000) break;
                }
            } else {
                out = continueItems(tab, null);
            }
            sortKeyItems(out, special == 1);
            } catch (Exception e) {
                ui.post(() -> {
                    if (pendingUserItemsToken == token)
                        pendingUserItemsToken = 0;
                    if (token != itemsToken) return;
                    setItemsLoading(false, null);
                    playError("Could not load list", e);
                });
                return;
            }
            final List<Item> result = dedupePage(out);
            ui.post(() -> {
                if (pendingUserItemsToken == token)
                    pendingUserItemsToken = 0;
                if (token != itemsToken || screen != SCR_HOME) return;
                totalShown = result.size(); totalShownExact = true;
                totalShownTab = tab; baseOffset = 0;
                if (preserve && !restore
                        && publishPageUnchanged(result, 0)) {
                    setItemsLoading(false, null);
                    return;
                }
                shown.clear(); shown.addAll(result);
                bindItems(preserve, restore);
            });
        }, "keys").start();
    }

    private Item itemForKey(String key) {
        String[] p = key.split(":", 3);
        try {
            if (p.length == 3) return db.byKey(p[0], Integer.parseInt(p[1]), p[2]);
            if (p.length == 2 && acct != null)
                return db.byKey(acct.id, Integer.parseInt(p[0]), p[1]);
        } catch (Exception ignored) { }
        return null;
    }

    private void doSearch(String q) {
        if (screen != SCR_HOME) return;
        if (q.isEmpty()) { refreshItems(); return; }
        if (selSpecial != 0) { // search within favourites / continue
            final long token = nextItemsToken();
            final boolean preserve = preserveNextBind;
            preserveNextBind = false;
            if (!preserve) pendingUserItemsToken = token;
            loadingPage = false;
            query = null;
            final int special = selSpecial;
            setItemsLoading(true, "Searching…");
            new Thread(() -> {
                List<Item> out = new ArrayList<>();
                String nq = SearchIndex.normalize(q);
                if (special == 1) {
                    for (String k : store.favsSnapshot()) {
                        if (!kindInSection(keyKind(k))
                                || !keyInScope(k)) continue;
                        Item it = itemForKey(k);
                        if (it != null
                                && SearchIndex.normalize(it.name).contains(nq))
                            out.add(it);
                    }
                } else {
                    out = continueItems(tab, nq);
                }
                sortKeyItems(out, special == 1);
                final List<Item> result = dedupePage(out);
                ui.post(() -> {
                    if (pendingUserItemsToken == token)
                        pendingUserItemsToken = 0;
                    if (token != itemsToken || screen != SCR_HOME) return;
                    totalShown = result.size(); totalShownExact = true;
                totalShownTab = tab; baseOffset = 0;
                    if (preserve
                            && publishPageUnchanged(result, 0)) {
                        setItemsLoading(false, null);
                    } else {
                        shown.clear(); shown.addAll(result);
                        bindItems(preserve, false);
                    }
                    status.setText(result.size()
                            + " result(s) for “" + q + "”");
                });
            }, "search-keys").start();
            return;
        }
        // Typing forward from a COMPLETE result set (< one page,
        // e.g. "roof" 81 of 237,182 -> "roofman"): filter memory,
        // instant, no catalogue rescan per keystroke. Background
        // publish (preserveNextBind) never refines: it must see
        // fresh rows, and it clears the cache.
        List<String> toks = SearchIndex.tokenize(q);
        String sig = tab + "|" + (searchAllAccounts ? allIds() : targetIds())
                + "|" + store.setting("sort", "Provider order")
                + "|" + new java.util.TreeSet<>(store.hiddenCats())
                + "|" + store.settingBool("dedupe_titles", false);
        if (preserveNextBind) {
            searchCacheSig = null; searchCacheItems = null;
            searchCacheTokens = null;
        } else if (sig.equals(searchCacheSig)
                && searchCacheItems != null
                && SearchIndex.refines(searchCacheTokens, toks)) {
            nextItemsToken(); // cancel any in-flight scan
            pendingUserItemsToken = 0;
            loadingPage = false;
            query = null; // complete set, nothing to page
            List<Item> out = new ArrayList<>();
            for (Item it : searchCacheItems)
                if (SearchIndex.matches(it.name, toks)) out.add(it);
            searchCacheTokens = toks;
            searchCacheItems = out;
            shown.clear(); shown.addAll(out);
            totalShown = out.size(); totalShownExact = true;
            totalShownTab = tab; baseOffset = 0;
            refreshStatusLine(null, progressSummary());
            bindItems(false, false);
            if (status != null) status.setText(out.size()
                    + " result(s) for “" + q + "”"
                    + (searchAllAccounts && !allMode
                            ? " · all accounts (clear search to restore)"
                            : ""));
            return;
        }
        pendingSearchSig = sig;
        pendingSearchTokens = toks;
        // Normal search pages like any list (the old 500-row cap made
        // results past 500 unreachable).
        query = buildQuery(q);
        pendingBindStatus = "%d result(s) for “" + q + "”"
                + (searchAllAccounts && !allMode
                        ? " · all accounts (clear search to restore)"
                        : "");
        // Background publish (preserveNextBind) re-running the
        // same search must keep the window/scroll the user is
        // looking at; only a user search starts at the top.
        // (User typing clears preserveNextBind in the watcher.)
        if (preserveNextBind) restoreOffset = baseOffset;
        else restoreOffset = 0;
        loadFirstPage("Searching…");
    }

    private static void setTextIfChanged(TextView t, String s) {
        CharSequence cur = t.getText();
        // contentEquals: no getText().toString() copy per bind.
        if (cur == null || !s.contentEquals(cur)) t.setText(s);
    }

    // ViewHolders: child lookups + listener wiring happen once at
    // row creation, never per bind; listeners read holder.current.
    /** Slim watch-progress bar (Ahmed screenshot 2026-12-17:
     *  S2 E2 above a thin fill bar). Track + weighted fill,
     *  rebound only when the % actually changes. */
    private static final class BarHolder {
        LinearLayout track; View fill, spacer; int applied = -999;
    }
    private static final class ItemHolder {
        LinearLayout row, texts; android.widget.FrameLayout thumb;
        android.widget.ImageView img;
        TextView initial, title, meta, star, menu, badge, mark, tag;
        String appliedBadge, appliedMark, appliedTag;
        Item current; float appliedScale = -1; int appliedLogo = -1; int pos;
    }
    private static final class GridHolder {
        LinearLayout cell; android.widget.FrameLayout frame;
        android.widget.ImageView img;
        TextView initial, title, meta, badge, mark, tag; BarHolder bar;
        String appliedBadge, appliedMark, appliedTag;
        Item current; int appliedW = -1, appliedH = -1, appliedBelow = -1;
        int appliedLogo = -1; int pos;
        float appliedScale = -1; int appliedCols = -1;
    }
    private static final class CatHolder {
        LinearLayout row; TextView name, count; int pos;
        Cat current; int appliedSelected = -1; float appliedScale = -1;
    }

    // ---- Publish rebind signatures (128-bit mix) ----
    // A background publish re-queries the same page every
    // >=350ms during a refresh; rebinding identical rows is
    // the flicker/scroll/press risk and pure main-thread cost.
    // The signature covers everything a row paints or a press
    // plays (url included), plus fav/watched/resume/dead/
    // engine/history state, so a real change always rebinds.
    private static long mixSig(long h, long v) {
        h ^= v + 0x9e3779b97f4a7c15L + (h << 6) + (h >>> 2);
        h *= 0xff51afd7ed558ccdL;
        return h ^ (h >>> 33);
    }
    private static long mixSig(long h, String v) {
        return mixSig(h, v == null ? 0x51abL : v.hashCode());
    }
    private static boolean sigEquals(long[] a, long[] b) {
        return a != null && b != null && a[0] == b[0] && a[1] == b[1];
    }

    private long[] catsSig(String q) {
        long a = 0xcbf29ce484222325L, b = 0x84222325cbf29ce4L;
        a = mixSig(a, tab); b = mixSig(b, selSpecial);
        a = mixSig(a, selCat); b = mixSig(b, q);
        a = mixSig(a, cachedFavCount); b = mixSig(b, cachedContCount);
        a = mixSig(a, catTotal);
        a = mixSig(a, Float.floatToIntBits(uiScale()));
        b = mixSig(b, Ui.themeName);
        a = mixSig(a, shownCats.size());
        for (Cat c : shownCats) {
            a = mixSig(a, c.id); b = mixSig(b, c.name);
            a = mixSig(a, c.count); b = mixSig(b, c.parent);
        }
        return new long[]{a, b};
    }

    private long[] itemsSig(List<Item> list, int base) {
        long a = 0xcbf29ce484222325L, b = 0x84222325cbf29ce4L;
        a = mixSig(a, tab); b = mixSig(b, selSpecial);
        a = mixSig(a, selCat);
        a = mixSig(a, searchActive ? 1 : 0);
        b = mixSig(b, searchAllAccounts ? 1 : 0);
        a = mixSig(a, allMode ? 1 : 0);
        b = mixSig(b, isGrid() ? 1 : 0);
        a = mixSig(a, gridCols());
        b = mixSig(b, Float.floatToIntBits(uiScale()));
        a = mixSig(a, posterMode); b = mixSig(b, Ui.themeName);
        a = mixSig(a, base); b = mixSig(b, list.size());
        for (Item it : list) {
            String key = it.key();
            a = mixSig(a, key); b = mixSig(b, it.name);
            a = mixSig(a, it.img); b = mixSig(b, it.cat);
            a = mixSig(a, it.ext); b = mixSig(b, it.url);
            a = mixSig(a, it.acctId); b = mixSig(b, accountName(it.acctId));
            a = mixSig(a, it.kind); b = mixSig(b, it.archiveDays);
            a = mixSig(a, Double.doubleToLongBits(it.rating));
            b = mixSig(b, it.year); a = mixSig(a, it.seq);
            a = mixSig(a, store.favs.contains(key) ? 1 : 0);
            b = mixSig(b, store.watched.contains(key) ? 1 : 0);
            if (it.kind == 0)
                a = mixSig(a, Learn.isDead(store, key) ? 1 : 0);
            b = mixSig(b, Learn.needsEngine(store, key));
            if (it.kind == 1 || it.kind == 3) {
                a = mixSig(a, store.resume(key));
                b = mixSig(b, store.duration(key));
            } else if (it.kind == 2) {
                // Cached aggregate only: computing progress for
                // all 200 series here would recreate the stall
                // the cache exists to avoid. Absent = marker;
                // after a bind caches the visible ones the next
                // signature differs once, then is stable. A
                // changed series is evicted on resume (below),
                // so its marker/label change forces a rebind.
                Progress pr = seriesProgressCache.get(key);
                if (pr == null) { a = mixSig(a, -999); }
                else {
                    a = mixSig(a, pr.label);
                    b = mixSig(b, pr.barPct);
                    a = mixSig(a, pr.watchedCount);
                    b = mixSig(b, pr.resume);
                }
            }
            if (selSpecial == 2) {
                Long at;
                synchronized (histAtByKey) { at = histAtByKey.get(key); }
                a = mixSig(a, at == null ? 0 : at);
            }
        }
        return new long[]{a, b};
    }

    /** True when a preserve (publish) page is identical to the
     *  page already bound: caller skips the rebind, keeping the
     *  existing shown objects, scroll, selection and press. */
    private boolean publishPageUnchanged(List<Item> result, int base) {
        return lastItemsSig != null
                && sigEquals(itemsSig(result, base), lastItemsSig);
    }

    private void bindItems() { bindItems(false, false); }

    private void bindItems(boolean preserve, boolean restore) {
        if (screen != SCR_HOME || itemList == null) return;
        setItemsLoading(false, null);
        android.widget.AbsListView active = activeList();
        android.widget.AbsListView visibleList =
                itemGrid != null && itemGrid.getVisibility() == View.VISIBLE
                        ? itemGrid : itemList;
        int first = restore ? savedItemFirst
                : preserve ? visibleList.getFirstVisiblePosition() : 0;
        int lastVisible = visibleList.getLastVisiblePosition();
        int selVisible = visibleList.getSelectedItemPosition();
        View firstChild = preserve ? visibleList.getChildAt(0) : null;
        int top = restore ? savedItemTop
                : firstChild == null ? 0
                : firstChild.getTop() - visibleList.getPaddingTop();
        boolean grid = isGrid();
        // Focus transfer: hiding the focused list/grid drops
        // focus to the first header button (Live tab), which
        // then auto-selects itself. Remember and move focus
        // to the newly visible surface at the same row.
        boolean transferFocus = visibleList != active
                && visibleList.hasFocus();
        int transferSel = visibleList.getSelectedItemPosition();
        View transferChild = visibleList.getChildAt(
                transferSel - visibleList.getFirstVisiblePosition());
        int transferTop = transferChild == null ? -1
                : transferChild.getTop()
                        - visibleList.getPaddingTop();
        if (viewBtn != null) setTextIfChanged(viewBtn, viewLabel());
        if (gridBtn != null)
            setTextIfChanged(gridBtn, sizeColsLabel());
        int listVis = grid ? View.GONE : View.VISIBLE;
        if (itemList.getVisibility() != listVis)
            itemList.setVisibility(listVis);
        if (itemGrid != null) {
            int gridVis = grid ? View.VISIBLE : View.GONE;
            if (itemGrid.getVisibility() != gridVis)
                itemGrid.setVisibility(gridVis);
        }
        updatePreviewColumn();
        if (itemGrid != null && itemGrid.getNumColumns() != gridCols())
            itemGrid.setNumColumns(gridCols());
        prefetchPostersAround(first);
        // Focus order follows the visible list/grid.
        if (search != null) search.setNextFocusDownId(active.getId());
        if (catList != null) catList.setNextFocusRightId(active.getId());
        if (viewBtn != null) viewBtn.setNextFocusDownId(active.getId());
        if (gridBtn != null) gridBtn.setNextFocusDownId(active.getId());
        if (sortBtn != null) sortBtn.setNextFocusDownId(active.getId());
        previewListFocusId = active.getId();
        if (previewBox != null)
            previewBox.setNextFocusLeftId(active.getId());
        if (previewSwitchBtn != null)
            previewSwitchBtn.setNextFocusLeftId(active.getId());
        if (previewFull != null)
            previewFull.setNextFocusLeftId(active.getId());
        ArrayAdapter<Item> adapter = grid ? gridAdapter() : itemAdapter();
        if (active.getAdapter() != adapter)
            active.setAdapter(adapter); // setAdapter rebinds
        else notifyPreserving(active, adapter); // exactly once
        lastItemsSig = itemsSig(shown, baseOffset);
        if (shown.isEmpty() && status != null)
            setTextIfChanged(status, "Nothing here yet. Try another category, clear search, "
                    + "or press Refresh. Long-press an item for favourite / "
                    + "catch-up / external player.");
        else if (status != null && lastTotals[tab] > 0)
            refreshStatusLine(null, progressSummary());
        if ((restore || preserve) && !shown.isEmpty()) {
            // Same list staying visible: notify keeps exact scroll
            // ONLY when selection is visible (D-pad). Wheel-scrolled
            // deep with selection still at the top, the adapter
            // notify above sync-layouts from that stale selection —
            // restore first/top explicitly (the ~76-item jump).
            if (restore || visibleList != active
                    || ScrollLogic.needsRestore(first, lastVisible,
                            selVisible, shown.size())) {
                int clamped = ScrollLogic.restoreFirst(first,
                        shown.size());
                // Return from Settings/Quran/dashboard: the
                // selected row keeps its saved place, not the
                // first visible row (highlight jumped to top).
                // Wheel-scrolled away from it: scroll only.
                if (restore && savedItemSel >= 0
                        && (savedItemLast < first
                                || ScrollLogic.selInWindow(first,
                                        savedItemLast,
                                        savedItemSel))) {
                    int sel = Math.min(savedItemSel,
                            shown.size() - 1);
                    View any = active.getChildAt(0);
                    int rowH = any != null && any.getHeight() > 0
                            ? any.getHeight()
                            : Ui.dp(this, grid ? 180 : 36);
                    active.setSelectionFromTop(sel,
                            ScrollLogic.restoreSelOffsetCols(
                                    first, top, sel,
                                    grid ? gridCols() : 1,
                                    rowH, active.getHeight()));
                } else {
                    active.setSelectionFromTop(clamped, top);
                }
            }
        } else if (!shown.isEmpty() && baseOffset == 0) {
            // Fresh category/search: start at the top, not wherever
            // the previous list was scrolled/selected to.
            active.setSelectionFromTop(0, 0);
        }
        // Same-view background publish: notify keeps scroll/focus;
        // list<->grid switch restores the same first item.
        if (visibleList != active && preserve && !restore) {
            // Selection on screen carries over even when the
            // switch was a mouse click on List/Grid or Size
            // (focus on the button, not the list): it used to
            // reset to the first visible row. Wheel-browsed
            // deep with selection off screen keeps the
            // preserved scroll instead (set above).
            if (!shown.isEmpty() && transferSel >= first
                    && transferSel <= lastVisible) {
                // Same place on screen, never pinned to top
                // (plain setSelection did that on List/Grid).
                int ts = Math.max(0, Math.min(
                        transferSel, shown.size() - 1));
                if (transferTop >= 0)
                    active.setSelectionFromTop(ts, transferTop);
                else Ui.selectInPlace(active, ts);
            }
        }
        if (transferFocus) active.requestFocus();
    }

    /** Poster grid for movies/series: poster + title, same paging data. */
    private ArrayAdapter<Item> gridAdapter() {
        // Getter never notifies: bindItems notifies exactly once
        // (was: notify here + bind = double full-visible rebind).
        if (gridAdapterInst != null) return gridAdapterInst;
        gridAdapterInst = new ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                GridHolder h;
                if (convert != null && convert.getTag() instanceof GridHolder) {
                    h = (GridHolder) convert.getTag();
                } else {
                    h = new GridHolder();
                    h.cell = new LinearLayout(getContext());
                    h.cell.setOrientation(LinearLayout.VERTICAL);
                    h.cell.setBackground(Ui.focusBg(getContext()));
                    int pad = Ui.dp(getContext(), 3);
                    h.cell.setPadding(pad, pad, pad, pad);
                    h.frame = new android.widget.FrameLayout(getContext());
                    h.frame.setBackground(Ui.round(getContext(), Ui.SURF2, 0, 10));
                    h.frame.setClipToOutline(true);
                    h.frame.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View v, android.graphics.Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                                    Ui.dp(getContext(), 10));
                        }
                    });
                    h.initial = new TextView(getContext());
                    h.initial.setTextColor(Ui.DIM); // accent reserved for the one highlight
                    h.initial.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    h.initial.setGravity(Gravity.CENTER);
                    h.frame.addView(h.initial, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    h.img = new android.widget.ImageView(getContext());
                    h.frame.addView(h.img, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    h.badge = serverBadgeView();
                    android.widget.FrameLayout.LayoutParams blp =
                            new android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp.gravity = Gravity.TOP | Gravity.START;
                    blp.leftMargin = Ui.dp(getContext(), 4);
                    blp.topMargin = Ui.dp(getContext(), 4);
                    h.frame.addView(h.badge, blp);
                    h.mark = markView();
                    android.widget.FrameLayout.LayoutParams mlp =
                            new android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    mlp.gravity = Gravity.BOTTOM | Gravity.START;
                    mlp.leftMargin = Ui.dp(getContext(), 4);
                    mlp.bottomMargin = Ui.dp(getContext(), 4);
                    h.frame.addView(h.mark, mlp);
                    h.tag = tagPillView();
                    android.widget.FrameLayout.LayoutParams tlp2 =
                            new android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    tlp2.gravity = Gravity.TOP | Gravity.END;
                    tlp2.rightMargin = Ui.dp(getContext(), 4);
                    tlp2.topMargin = Ui.dp(getContext(), 4);
                    h.frame.addView(h.tag, tlp2);
                    h.cell.addView(h.frame);
                    // Resume only: progress bar directly below
                    // the poster (Ahmed 2026-12-17). INVISIBLE
                    // when no resume, so titles never shift.
                    h.bar = makeBar();
                    h.cell.addView(h.bar.track);
                    h.title = new TextView(getContext());
                    h.title.setTextColor(Ui.TXT);
                    h.title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    // Three reserved lines: prefix ("4K-AR:")
                    // + full title + year, no ellipsis on real
                    // names; min=max keeps meta aligned.
                    h.title.setIncludeFontPadding(false);
                    h.title.setLineSpacing(0f, 0.88f);
                    h.title.setMinLines(ScrollLogic.gridTitleLines());
                    h.title.setMaxLines(ScrollLogic.gridTitleLines());
                    h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    h.cell.addView(h.title);
                    h.meta = new TextView(getContext());
                    h.meta.setTextColor(Ui.DIM);
                    h.meta.setSingleLine(true);
                    h.meta.setIncludeFontPadding(false);
                    h.meta.setTextDirection(
                            View.TEXT_DIRECTION_FIRST_STRONG);
                    h.meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    h.cell.addView(h.meta);
                    h.cell.setTag(h);
                    // Direct click on the cell itself: never rely
                    // solely on AdapterView item-click delivery
                    // (clickable descendants / OEM mouse handling
                    // can swallow it — "press does nothing").
                    // onItemClicked debounces the double-fire.
                    h.cell.setOnClickListener(v -> onItemClicked(h.pos));
                    guaranteedPress(h.cell, 0,
                            () -> h.current == null ? null : h.current.key(),
                            MainActivity.this::openItemByKey, MainActivity.this::itemMenuByKey);
                    Ui.contextClick(h.cell, () -> {
                        if (h.current != null) itemMenu(h.current);
                    });
                }
                Item it = getItem(pos);
                h.current = it;
                h.pos = pos;
                Ui.setApplied(h.cell,
                        it.key().equals(appliedItemKey()));
                float sc = uiScale();
                int cols = gridCols();
                int parentW = parent.getWidth();
                if (parentW <= 0) parentW = getContext().getResources()
                        .getDisplayMetrics().widthPixels - Ui.dp(getContext(), 328);
                int cellW = (parentW - Ui.dp(getContext(), 8) * (cols - 1)) / cols;
                int posterW = Math.max(Ui.dp(getContext(), 40),
                        (cellW - Ui.dp(getContext(), 8))
                                * ScrollLogic.gridPosterWidthPct() / 100);
                int posterH = posterW * 3 / 2;
                int maxH = scaledDp(ScrollLogic.gridPosterMaxDp());
                if (posterH > maxH) { posterH = maxH; posterW = posterH * 2 / 3; }
                // Layout params / text sizes ONLY when geometry or
                // scale actually changed: resetting them per bind
                // forced a relayout of every recycled cell per frame.
                int belowH = scaledDp(ScrollLogic.gridBelowPosterDp());
                if (h.appliedW != posterW || h.appliedH != posterH
                        || h.appliedBelow != belowH) {
                    h.appliedW = posterW; h.appliedH = posterH;
                    h.appliedBelow = belowH;
                    h.cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            posterH + belowH));
                    LinearLayout.LayoutParams frlp =
                            new LinearLayout.LayoutParams(posterW, posterH);
                    frlp.gravity = Gravity.CENTER_HORIZONTAL;
                    h.frame.setLayoutParams(frlp);
                    LinearLayout.LayoutParams barLp =
                            new LinearLayout.LayoutParams(posterW,
                                    Ui.dp(getContext(), 4));
                    barLp.gravity = Gravity.CENTER_HORIZONTAL;
                    barLp.topMargin = Ui.dp(getContext(), 2);
                    h.bar.track.setLayoutParams(barLp);
                }
                if (h.appliedScale != sc || h.appliedCols != cols) {
                    h.appliedScale = sc; h.appliedCols = cols;
                    h.title.setTextSize(ScrollLogic.gridTitleSp(cols) * sc);
                    h.meta.setTextSize(ScrollLogic.gridMetaSp(cols) * sc);
                    h.badge.setTextSize(ScrollLogic.gridMetaSp(cols) * sc);
                    h.tag.setTextSize(ScrollLogic.gridMetaSp(cols) * sc);
                    h.mark.setTextSize(ScrollLogic.gridMetaSp(cols) * sc);
                    h.initial.setTextSize(34 * sc);
                }
                String nm = it.name == null ? "" : it.name.trim();
                setTextIfChanged(h.initial, nm.isEmpty() ? "?"
                        : nm.substring(0, 1).toUpperCase(java.util.Locale.US));
                int logo = it.kind == 0 ? 1 : 0;
                if (h.appliedLogo != logo) {
                    h.appliedLogo = logo;
                    h.img.setScaleType(logo == 1
                            ? android.widget.ImageView.ScaleType.FIT_CENTER
                            : android.widget.ImageView.ScaleType.CENTER_CROP);
                    int pad = logo == 1 ? Ui.dp(getContext(), 6) : 0;
                    h.img.setPadding(pad, pad, pad, pad);
                }
                Posters.load(h.img, it.img);
                String key = it.key();
                setTextIfChanged(h.title,
                        (store.favs.contains(key) ? "\u2605 " : "") + it.name);
                Progress pr = it.kind >= 1 && it.kind <= 3
                        ? progressFor(it, key) : null;
                setTextIfChanged(h.meta, metaFor(it, key, pr, false));
                String badge = serverBadge(it);
                if (!badge.equals(h.appliedBadge)) {
                    h.appliedBadge = badge;
                    h.badge.setText(badge);
                    h.badge.setVisibility(badge.isEmpty()
                            ? View.GONE : View.VISIBLE);
                }
                h.appliedMark = bindMark(h.mark, h.appliedMark, pr);
                h.appliedTag = bindTag(h.tag, h.appliedTag, it, key);
                bindBar(h.bar, pr);
                return h.cell;
            }
        };
        return gridAdapterInst;
    }

    private static String relTime(long at) {
        if (at <= 0) return "";
        long mins = Math.max(0, (System.currentTimeMillis() - at) / 60000);
        if (mins < 2) return "just now";
        if (mins < 60) return mins + "m ago";
        long h = mins / 60;
        if (h < 24) return h + "h ago";
        long d = h / 24;
        if (d < 30) return d + "d ago";
        return new java.text.SimpleDateFormat("dd MMM yyyy",
                java.util.Locale.US).format(new java.util.Date(at));
    }

    private String serverBadge(Item it) {
        if (!allMode && !searchAllAccounts) return "";
        return ScrollLogic.serverBadge(allMode, searchAllAccounts,
                accountName(it.acctId));
    }

    /** Quality/engine pill, right-aligned in list rows and
     *  top-right on grid posters: name keeps its own width.
     *  Quality is MEASURED (Learn.measuredQuality), never
     *  the name: beIN named 4K showed 4K (Ahmed photo). */
    private TextView tagPillView() {
        TextView b = serverBadgeView();
        b.setTextColor(Ui.GOLD);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private String bindTag(TextView tag, String applied, Item it,
            String key) {
        String label = ScrollLogic.rowTag(
                Learn.measuredQuality(store, key),
                StartLogic.needsEngineLabel(
                        Learn.needsEngine(store, key)));
        if (!label.equals(applied)) {
            tag.setText(label);
            tag.setVisibility(label.isEmpty()
                    ? View.GONE : View.VISIBLE);
        }
        return label;
    }

    /** Small server-name pill; never ellipsized into meta. */
    private TextView serverBadgeView() {
        TextView b = new TextView(this);
        b.setTextColor(Ui.DIM);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setIncludeFontPadding(false);
        b.setPadding(Ui.dp(this, 6), Ui.dp(this, 2),
                Ui.dp(this, 6), Ui.dp(this, 2));
        b.setBackground(Ui.round(this,
                android.graphics.Color.argb(215, 10, 11, 14),
                Ui.LINE, 8)); // neutral: accent = highlight only
        b.setClickable(false); b.setFocusable(false);
        b.setVisibility(View.GONE);
        return b;
    }

    /** Resume/watched state for a poster/row mark. Series
     *  aggregate their linked episodes: continue episode wins,
     *  else watched count. Cached per series (bind is hot);
     *  evicted precisely on resume (only series whose episode
     *  inputs changed), on link and on continue-removal. */
    private static final class Progress {
        long resume, dur; int watchedCount; boolean watched;
        String label = "", se = "";
        int barPct = -2; // -2 hide, -1 track only, 0-100 fill
        java.util.Set<String> epKeys; // inputs this was built from
    }
    private final java.util.Map<String, Progress>
            seriesProgressCache = new java.util.HashMap<>();
    // Snapshot of progress inputs at last resume: history
    // key -> at|name|resume|duration, plus the watched set.
    private java.util.Map<String, String> progressSnapHist;
    private java.util.Set<String> progressSnapWatched;

    /**
     * Precise resume invalidation (was: clear ALL series
     * progress every onResume, so the first Series bind after
     * any return recomputed every visible series on the main
     * thread). progressFor(kind 2) reads only: linked/cached
     * episode keys (changed only in Main, which removes that
     * series' entry; episodeCache clears also clear this
     * cache), history at/name for those keys, watched, and
     * resume/duration for those keys. While Main is paused
     * only the player writes those, and it addHistory()s a
     * key before setResume() on it, so any resume change
     * surfaces as a history-key change here. Evict exactly
     * the cached series whose episode keys intersect the
     * changed keys; every other entry is still exact.
     */
    private void evictStaleSeriesProgress() {
        java.util.Map<String, String> curHist =
                new java.util.HashMap<>();
        for (Store.Hist h : store.history())
            curHist.put(h.key, h.at + "|" + h.name + "|"
                    + store.resume(h.key) + "|"
                    + store.duration(h.key));
        java.util.Set<String> curWatched;
        synchronized (store.watched) {
            curWatched = new java.util.HashSet<>(store.watched);
        }
        if (progressSnapHist == null) {
            seriesProgressCache.clear(); // no baseline yet
        } else {
            java.util.Set<String> changed = new java.util.HashSet<>();
            for (java.util.Map.Entry<String, String> e
                    : curHist.entrySet())
                if (!e.getValue().equals(
                        progressSnapHist.get(e.getKey())))
                    changed.add(e.getKey());
            for (String k : progressSnapHist.keySet())
                if (!curHist.containsKey(k)) changed.add(k);
            for (String k : curWatched)
                if (!progressSnapWatched.contains(k)) changed.add(k);
            for (String k : progressSnapWatched)
                if (!curWatched.contains(k)) changed.add(k);
            if (!changed.isEmpty()) {
                java.util.Iterator<java.util.Map.Entry<String,
                        Progress>> it =
                        seriesProgressCache.entrySet().iterator();
                while (it.hasNext()) {
                    Progress pr = it.next().getValue();
                    if (pr.epKeys == null) { it.remove(); continue; }
                    for (String ek : pr.epKeys)
                        if (changed.contains(ek)) {
                            it.remove(); break;
                        }
                }
            }
        }
        progressSnapHist = curHist;
        progressSnapWatched = curWatched;
    }

    private Progress progressFor(Item it, String key) {
        Progress pr = new Progress();
        if (it.kind == 1 || it.kind == 3) {
            pr.resume = store.resume(key);
            pr.dur = store.duration(key);
            pr.watched = store.watched.contains(key);
            pr.watchedCount = pr.watched ? 1 : 0;
            if (it.kind == 3)
                pr.se = NameLogic.seLabel(it.name, it.cat);
        } else if (it.kind == 2) {
            Progress cached = seriesProgressCache.get(key);
            if (cached != null) return cached;
            java.util.Set<String> epKeys = new java.util.HashSet<>(
                    store.episodeKeysForSeries(key));
            List<Item> eps = episodeCache.get(
                    it.acctId + ":" + it.id);
            java.util.Map<String, Item> epByKey =
                    new java.util.HashMap<>();
            if (eps != null)
                for (Item ep : eps) {
                    epKeys.add(ep.key());
                    epByKey.put(ep.key(), ep);
                }
            // Most recently played episode with a resume point.
            long bestAt = -1;
            java.util.Map<String, Long> atByKey =
                    new java.util.HashMap<>();
            java.util.Map<String, String> nameByKey =
                    new java.util.HashMap<>();
            for (Store.Hist h : store.history())
                if (epKeys.contains(h.key)) {
                    atByKey.put(h.key, h.at);
                    // History name carries SxxExx even when the
                    // episode cache is cold (after restart):
                    // S2 E2 still shows above the bar.
                    if (h.name != null && !h.name.isEmpty())
                        nameByKey.put(h.key, h.name);
                }
            for (String ek : epKeys) {
                if (store.watched.contains(ek)) pr.watchedCount++;
                long r = store.resume(ek);
                if (r > 0) {
                    long at = atByKey.containsKey(ek)
                            ? atByKey.get(ek) : 0;
                    if (at >= bestAt) {
                        bestAt = at; pr.resume = r;
                        pr.dur = store.duration(ek);
                        Item ep = epByKey.get(ek);
                        pr.se = ep != null
                                ? NameLogic.seLabel(ep.name, ep.cat)
                                : NameLogic.seLabel(
                                        nameByKey.get(ek), "");
                    }
                }
            }
            pr.watched = pr.watchedCount > 0 && pr.resume == 0;
            pr.epKeys = epKeys;
            seriesProgressCache.put(key, pr);
        }
        if (pr.resume > 0) {
            int pct = ScrollLogic.progressPct(pr.resume, pr.dur);
            pr.barPct = pct;
            pr.label = (pr.se.isEmpty() ? "" : pr.se + " \u00b7 ")
                    + "\u25b6 " + ScrollLogic.formatClockMs(pr.resume)
                    + (pct >= 0 ? " \u00b7 " + pct + "%" : "");
        } else if (it.kind == 2 && pr.watchedCount > 0) {
            pr.label = "\u2713 " + pr.watchedCount + " watched";
        } else if (pr.watched) {
            pr.label = "\u2713 watched";
        }
        return pr;
    }

    /** Poster resume/watched pill (bottom of poster/thumb). */
    private TextView markView() {
        TextView b = serverBadgeView();
        b.setTextColor(Ui.TXT);
        b.setBackground(Ui.round(this, Ui.ACCENT_D, 0, 8));
        return b;
    }

    private String bindMark(TextView mark, String applied,
            Progress pr) {
        String label = pr == null ? "" : pr.label;
        if (!label.equals(applied)) {
            mark.setText(label);
            mark.setVisibility(label.isEmpty()
                    ? View.GONE : View.VISIBLE);
        }
        return label;
    }

    /** Thin progress track: accent fill on a dim track,
     *  theme colour (screenshot bar was cyan on blue). */
    private BarHolder makeBar() {
        BarHolder b = new BarHolder();
        b.track = new LinearLayout(this);
        b.track.setOrientation(LinearLayout.HORIZONTAL);
        b.track.setBackground(Ui.round(this, Ui.LINE, 0, 2));
        b.track.setClipToOutline(true);
        b.track.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v,
                    android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Ui.dp(MainActivity.this, 2));
            }
        });
        b.fill = new View(this);
        b.fill.setBackgroundColor(Ui.ACCENT);
        b.spacer = new View(this);
        b.track.addView(b.fill, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        b.track.addView(b.spacer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 100f));
        b.track.setClickable(false); b.track.setFocusable(false);
        b.track.setVisibility(View.INVISIBLE);
        return b;
    }

    private void bindBar(BarHolder b, Progress pr) {
        bindBarPct(b, pr == null ? -2 : pr.barPct);
    }

    private void bindBarPct(BarHolder b, int pct) {
        if (b == null) return;
        if (pct == b.applied) return;
        b.applied = pct;
        b.track.setVisibility(pct == -2 ? View.INVISIBLE : View.VISIBLE);
        if (pct == -2) return;
        int fill = ScrollLogic.progressFillPct(pct);
        b.fill.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                fill < 0 ? 0f : fill));
        b.spacer.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                fill < 0 ? 100f : 100f - fill));
    }

    private String metaFor(Item it, String key, Progress pr) {
        return metaFor(it, key, pr, true);
    }

    private String metaFor(Item it, String key, Progress pr,
            boolean includeNeeds) {
        StringBuilder m = new StringBuilder();
        if (it.kind == 0 && Learn.isDead(store, key))
            m.append("✕ dead");
        // Proven engine need only (candidate never shown):
        // he sees "Media3 only" before pressing into silence.
        String needs = includeNeeds ? StartLogic.needsEngineLabel(
                Learn.needsEngine(store, key)) : "";
        if (!needs.isEmpty()) {
            if (m.length() > 0) m.append("   ");
            m.append(needs);
        }
        if (it.rating > 0) {
            if (m.length() > 0) m.append("   ");
            m.append("★ ").append(ScrollLogic.formatRating(it.rating));
        }
        if (it.year != null && !it.year.isEmpty()) {
            if (m.length() > 0) m.append("   ·   ");
            m.append(it.year.length() > 4
                    ? it.year.substring(0, 4) : it.year);
        }
        if (it.ext != null && !it.ext.isEmpty() && it.kind != 0) {
            if (m.length() > 0) m.append("   ·   ");
            m.append(it.ext.toUpperCase(java.util.Locale.US));
        }
        if (it.archiveDays > 0) {
            if (m.length() > 0) m.append("   ");
            m.append("⟲ ").append(it.archiveDays).append("d catch-up");
        }
        if (selSpecial != 0 || searchActive) {
            if (m.length() > 0) m.append("   ");
            m.append(it.kind == 0 ? "Live" : it.kind == 1 ? "Movie" : "Series");
        }
        // Server name is the badge (grid overlay / list pill),
        // not meta tail: meta ellipsized it away in grid.
        // Resume/watched mark in EVERY list (Ahmed: no indication
        // on the poster): movies/episodes direct, series via
        // their linked episodes.
        if (pr != null) {
            if (!pr.label.isEmpty()) {
                if (m.length() > 0) m.append("   ");
                m.append(pr.label);
            }
        }
        if (selSpecial == 2) { // Continue: when it was played.
            Long at;
            synchronized (histAtByKey) { at = histAtByKey.get(key); }
            if (at != null && at > 0) {
                if (m.length() > 0) m.append("   ·   ");
                m.append(relTime(at));
            }
        }
        return m.toString();
    }

    private String labelFor(int pos, Item it) {
        String mark = (tab == 0 && search.getText().toString().isEmpty() ? (baseOffset + pos + 1) + "  " : "")
                + (store.favs.contains(it.key()) ? "★ " : "");
        String done = store.watched.contains(it.key()) ? " ✓" : "";
        String kind = selSpecial != 0 || !search.getText().toString().isEmpty()
                ? (it.kind == 0 ? "  · live" : it.kind == 1 ? "  · movie" : "  · series") : "";
        String extra = (it.archiveDays > 0 ? "  ⟲" + it.archiveDays + "d" : "")
                + (it.rating > 0 ? "  ★" + ScrollLogic.formatRating(it.rating) : "");
        return mark + it.name + done + extra + kind
                + (allMode || searchAllAccounts
                        ? "  · " + accountName(it.acctId) : "")
                + (it.kind == 0 && Learn.isDead(store, it.key())
                        ? "  ✕ dead" : "");
    }


    private ArrayAdapter<Cat> catAdapter() {
        // Row 0 is synthetic "All"; shownCats follow. Stable adapter:
        // rows are mutated + notified, never replaced.
        catRows.clear();
        Cat fav = new Cat(); fav.id = "__fav"; fav.name = "★ Favourites";
        fav.count = cachedFavCount;
        Cat cont = new Cat(); cont.id = "__cont"; cont.name = "↺ Continue";
        cont.count = cachedContCount;
        Cat all = new Cat(); all.id = null; all.name = "All"; all.count = (int) Math.min(catTotal, Integer.MAX_VALUE);
        catRows.add(fav); catRows.add(cont); catRows.add(all);
        catRows.addAll(shownCats);
        String catQ = catSearch == null ? ""
                : catSearch.getText().toString().trim();
        if (!catQ.isEmpty() && shownCats.isEmpty()) {
            Cat none = new Cat();
            none.id = "__nomatch";
            none.name = "No categories match \u201c" + catQ
                    + "\u201d — press \u2715 to clear";
            none.count = 0;
            catRows.add(none);
        }
        if (catAdapterInst != null) return catAdapterInst;
        // Getter never notifies (was: notify here + setAdapter/
        // notify in applyCatFilter = double full rebind). The
        // bind path notifies exactly once.
        catAdapterInst = new ArrayAdapter<Cat>(this, android.R.layout.simple_list_item_1, catRows) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                CatHolder h;
                if (convert != null && convert.getTag() instanceof CatHolder) {
                    h = (CatHolder) convert.getTag();
                } else {
                    h = new CatHolder();
                    h.row = new LinearLayout(getContext());
                    h.row.setOrientation(LinearLayout.HORIZONTAL);
                    h.row.setGravity(Gravity.CENTER_VERTICAL);
                    h.name = new TextView(getContext());
                    h.name.setSingleLine(true);
                    h.name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    h.row.addView(h.name, new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    h.count = new TextView(getContext());
                    h.count.setTextColor(Ui.FAINT);
                    // RTL names (Arabic categories) must not glue
                    // onto the count: fixed count column + gap.
                    h.count.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    h.count.setMinWidth(Ui.dp(getContext(), 52));
                    h.name.setPadding(0, 0, Ui.dp(getContext(), 12), 0);
                    h.name.setTextDirection(
                            View.TEXT_DIRECTION_FIRST_STRONG);
                    h.row.addView(h.count);
                    h.row.setPadding(Ui.dp(getContext(), 14), Ui.dp(getContext(), 2),
                            Ui.dp(getContext(), 12), Ui.dp(getContext(), 2));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            scaledDp(ScrollLogic.catRowDp()));
                    lp.bottomMargin = Ui.dp(getContext(), 1);
                    h.row.setLayoutParams(lp);
                    h.row.setTag(h);
                    // Direct click on the row: mouse/touch activation
                    // must not depend only on AdapterView delivery.
                    h.row.setOnClickListener(v -> {
                        catUserInputAt = System.currentTimeMillis();
                        selectCategory(h.pos, false);
                    });
                    guaranteedPress(h.row, 1,
                            () -> h.current == null ? null
                                    : String.valueOf(h.current.id),
                            key -> {
                                catUserInputAt = System.currentTimeMillis();
                                for (int i = 0; i < catRows.size(); i++)
                                    if (key.equals(String.valueOf(
                                            catRows.get(i).id))) {
                                        selectCategory(i, false);
                                        return;
                                    }
                                Toast.makeText(MainActivity.this,
                                        "Categories changed — try again",
                                        Toast.LENGTH_SHORT).show();
                            },
                            key -> {
                                for (Cat c : catRows)
                                    if (key.equals(String.valueOf(c.id))
                                            && c.id != null
                                            && !c.id.startsWith("__"))
                                        catMenu(c);
                            });
                    Ui.contextClick(h.row, () -> {
                        Cat c = h.current;
                        if (c != null && c.id != null
                                && !c.id.startsWith("__")) catMenu(c);
                    });
                    // Once at creation, not per bind.
                    h.row.setDescendantFocusability(
                            ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    h.name.setClickable(false); h.name.setFocusable(false);
                    h.count.setClickable(false); h.count.setFocusable(false);
                }
                Cat c = getItem(pos);
                h.current = c;
                h.pos = pos;
                float sc = uiScale();
                if (h.appliedScale != sc) {
                    h.appliedScale = sc;
                    h.name.setTextSize(ScrollLogic.catNameSp() * sc);
                    h.count.setTextSize(ScrollLogic.catCountSp() * sc);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, scaledDp(ScrollLogic.catRowDp()));
                    lp.bottomMargin = Ui.dp(getContext(), 1);
                    h.row.setLayoutParams(lp);
                }
                boolean selected = "__fav".equals(c.id) ? selSpecial == 1
                        : "__cont".equals(c.id) ? selSpecial == 2
                        : c.id == null ? (selCat == null && selSpecial == 0)
                        : c.id.equals(selCat);
                setTextIfChanged(h.name, c.name);
                setTextIfChanged(h.count, String.valueOf(c.count));
                int sel = selected ? 1 : 0;
                if (h.appliedSelected != sel) {
                    // Background/typeface/colour ONLY on selection
                    // change (was: new drawable stack every bind).
                    h.appliedSelected = sel;
                    h.name.setTextColor(selected ? Ui.TXT : Ui.DIM);
                    h.name.setTypeface(
                            android.graphics.Typeface.DEFAULT_BOLD);
                    Ui.setBg(h.row, Ui.HighlightDrawable.CAT, selected);
                }
                return h.row;
            }
        };
        return catAdapterInst;
    }

    private ArrayAdapter<String> rowAdapter(List<String> labels) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                if (convert == null) {
                    t.setTextColor(Ui.TXT); t.setTextSize(14);
                    t.setSingleLine(true);
                    t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    t.setPadding(Ui.dp(getContext(), 16), Ui.dp(getContext(), 8),
                            Ui.dp(getContext(), 16), Ui.dp(getContext(), 8));
                    t.setBackground(Ui.focusBg(getContext()));
                }
                return t;
            }
        };
    }

    /** Item rows: poster thumb, title + meta, favourite star. Compact. */
    private ArrayAdapter<Item> itemAdapter() {
        if (itemAdapterInst != null) return itemAdapterInst;
        itemAdapterInst = new ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                ItemHolder h;
                if (convert != null && convert.getTag() instanceof ItemHolder) {
                    h = (ItemHolder) convert.getTag();
                } else {
                    h = new ItemHolder();
                    h.row = new LinearLayout(getContext());
                    h.row.setOrientation(LinearLayout.HORIZONTAL);
                    h.row.setGravity(Gravity.CENTER_VERTICAL);
                    h.row.setBackground(Ui.focusBg(getContext()));
                    h.row.setPadding(Ui.dp(getContext(), 10), Ui.dp(getContext(), 2),
                            Ui.dp(getContext(), 12), Ui.dp(getContext(), 2));
                    h.thumb = new android.widget.FrameLayout(getContext());
                    h.thumb.setBackground(Ui.round(getContext(), Ui.SURF2, 0, 10));
                    h.thumb.setClipToOutline(true);
                    h.thumb.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View v, android.graphics.Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                                    Ui.dp(getContext(), 10));
                        }
                    });
                    h.initial = new TextView(getContext());
                    h.initial.setTextColor(Ui.DIM); // accent reserved for the one highlight
                    h.initial.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    h.initial.setGravity(Gravity.CENTER);
                    h.thumb.addView(h.initial, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    h.img = new android.widget.ImageView(getContext());
                    h.thumb.addView(h.img, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    h.row.addView(h.thumb);
                    h.texts = new LinearLayout(getContext());
                    // Meta inline after the title, not a second line
                    // wasting row height (Ahmed: font/list too big).
                    h.texts.setOrientation(LinearLayout.HORIZONTAL);
                    h.texts.setGravity(Gravity.CENTER_VERTICAL);
                    h.title = new TextView(getContext());
                    h.title.setTextColor(Ui.TXT);
                    h.title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    h.title.setSingleLine(true);
                    h.title.setIncludeFontPadding(false);
                    h.title.setTextDirection(
                            View.TEXT_DIRECTION_FIRST_STRONG);
                    h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    // Meta line is ALWAYS present (empty text when no
                    // meta): toggling GONE/VISIBLE made the title jump
                    // vertically between rows while scrolling.
                    h.meta = new TextView(getContext());
                    h.meta.setTextColor(Ui.DIM);
                    h.meta.setSingleLine(true);
                    // Same as title/grid meta: font padding in
                    // a 22dp row only clips (audit 2026-12-20).
                    h.meta.setIncludeFontPadding(false);
                    h.meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    h.texts.addView(h.title,
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    1f));
                    h.meta.setPadding(Ui.dp(getContext(), 10), 0, 0, 0);
                    h.texts.addView(h.meta);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    tlp.leftMargin = Ui.dp(getContext(), 14);
                    h.row.addView(h.texts, tlp);
                    h.tag = tagPillView();
                    LinearLayout.LayoutParams tagLp =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    tagLp.leftMargin = Ui.dp(getContext(), 10);
                    h.row.addView(h.tag, tagLp);
                    h.badge = serverBadgeView();
                    LinearLayout.LayoutParams blp2 =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp2.leftMargin = Ui.dp(getContext(), 10);
                    h.row.addView(h.badge, blp2);
                    h.mark = markView();
                    LinearLayout.LayoutParams mkLp =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    mkLp.leftMargin = Ui.dp(getContext(), 10);
                    h.row.addView(h.mark, mkLp);
                    h.star = new TextView(getContext());
                    h.star.setTextColor(Ui.GOLD); h.star.setTextSize(16);
                    h.star.setIncludeFontPadding(false);
                    h.star.setSingleLine(true);
                    h.row.addView(h.star);
                    h.row.setTag(h);
                    // Listeners wired once; they read holder.current.
                    h.row.setOnClickListener(v -> onItemClicked(h.pos));
                    guaranteedPress(h.row, 0,
                            () -> h.current == null ? null : h.current.key(),
                            MainActivity.this::openItemByKey, MainActivity.this::itemMenuByKey);
                    Ui.contextClick(h.row, () -> {
                        if (h.current != null) itemMenu(h.current);
                    });
                    // Once at creation, not per bind.
                    h.title.setClickable(false); h.title.setFocusable(false);
                    h.meta.setClickable(false); h.meta.setFocusable(false);
                    h.star.setClickable(false); h.star.setFocusable(false);
                    h.badge.setClickable(false); h.badge.setFocusable(false);
                }
                Item it = getItem(pos);
                h.current = it;
                h.pos = pos;
                Ui.setApplied(h.row,
                        it.key().equals(appliedItemKey()));
                float sc = uiScale();
                if (h.appliedScale != sc) {
                    h.appliedScale = sc;
                    // Compact rows: 22dp at M + 1dp gap (Ahmed
                    // 2026-12-20, more rows). Title 12sp at M.
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            scaledDp(ScrollLogic.listRowDp()));
                    rlp.bottomMargin = Ui.dp(getContext(), 1);
                    h.row.setLayoutParams(rlp);
                    h.thumb.setLayoutParams(new LinearLayout.LayoutParams(
                            scaledDp(18), scaledDp(18)));
                    h.title.setTextSize(ScrollLogic.listTitleSp() * sc);
                    h.meta.setTextSize(ScrollLogic.listMetaSp() * sc);
                    h.badge.setTextSize(ScrollLogic.listMetaSp() * sc);
                    h.tag.setTextSize(ScrollLogic.listMetaSp() * sc);
                    h.mark.setTextSize(ScrollLogic.listMetaSp() * sc);
                    h.initial.setTextSize(12 * sc);
                }
                String num = tab == 0 && !searchActive
                        ? (baseOffset + pos + 1) + "  " : "";
                setTextIfChanged(h.title, num + it.name);
                String key = it.key();
                Progress pr = it.kind >= 1 && it.kind <= 3
                        ? progressFor(it, key) : null;
                setTextIfChanged(h.meta, metaFor(it, key, pr, false));
                h.appliedTag = bindTag(h.tag, h.appliedTag, it, key);
                setTextIfChanged(h.star,
                        store.favs.contains(key) ? "\u2605" : "");
                String badge = serverBadge(it);
                if (!badge.equals(h.appliedBadge)) {
                    h.appliedBadge = badge;
                    h.badge.setText(badge);
                    h.badge.setVisibility(badge.isEmpty()
                            ? View.GONE : View.VISIBLE);
                }
                h.appliedMark = bindMark(h.mark, h.appliedMark, pr);
                String name = it.name == null ? "" : it.name.trim();
                setTextIfChanged(h.initial, name.isEmpty() ? "\u25b6"
                        : name.substring(0, 1).toUpperCase(java.util.Locale.US));
                int logo = it.kind == 0 ? 1 : 0;
                if (h.appliedLogo != logo) {
                    h.appliedLogo = logo;
                    h.img.setScaleType(logo == 1
                            ? android.widget.ImageView.ScaleType.FIT_CENTER
                            : android.widget.ImageView.ScaleType.CENTER_CROP);
                    int pad = logo == 1 ? Ui.dp(getContext(), 4) : 0;
                    h.img.setPadding(pad, pad, pad, pad);
                }
                Posters.load(h.img, it.img);
                return h.row;
            }
        };
        return itemAdapterInst;
    }

    /** Preview pane -> fullscreen, carrying the running player
     *  over (no restart). No preview yet: say so, never silent. */
    private void previewToFullscreen() {
        if (previewItem == null || previewKey.isEmpty()
                || !previewItem.key().equals(previewKey)) {
            Toast.makeText(this, "Select a channel first",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Item it = previewItem;
        // No live-edge restart here: deliberate fullscreen
        // press carries the running preview as-is, one
        // player/one connection (restarting read as a new
        // player + loading/error message, Ahmed).
        previewClickKey = "";
        int pos = 0;
        for (int i = 0; i < shown.size(); i++)
            if (shown.get(i).key().equals(it.key())) { pos = i; break; }
        // No stopPreview: playInternal hands the running player
        // over to fullscreen (carry-over, no restart).
        open(it, baseOffset + pos);
    }

    /** Click/tap/OK on an item. Live + preview on (Ahmed): FIRST
     *  press plays in the preview pane, pressing the SAME channel
     *  again goes fullscreen. Remote OK, mouse and touch alike;
     *  hover/focus preview does not count as the first press. */
    private long lastPressAt;
    private String lastPressKey = "";

    private void onItemClicked(int pos) {
      try {
        if (staleOkPress()) {
            Toast.makeText(this, "List changed \u2014 try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        clearPressFlags();
        if (pos < 0 || pos >= shown.size()) {
            // Never a silent no-op press.
            if (status != null)
                setTextIfChanged(status, "List is still loading — try again");
            Toast.makeText(this, "List is still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Item it = shown.get(pos);
        android.widget.AbsListView act = activeList();
        if (act != null && act.getSelectedItemPosition() != pos) {
            int f = act.getFirstVisiblePosition();
            View ch = act.getChildAt(pos - f);
            if (ch != null) act.setSelectionFromTop(pos,
                    ch.getTop() - act.getPaddingTop());
        }
        // Row click + AdapterView click for ONE press arrive within
        // milliseconds: drop the synthetic duplicate (a human second
        // click, e.g. live preview -> fullscreen, is slower).
        long pressNow = System.currentTimeMillis();
        if (pressNow - lastPressAt < 120
                && it.key().equals(lastPressKey)) return;
        lastPressAt = pressNow;
        lastPressKey = it.key();
        if (tab == 0 && it.kind == 0 && previewEnabled()) {
            // Live press: stream-start yield, poster pause
            // and DNS from the press, not from prepare.
            Learn.markStreamPreparing();
            Posters.setPlaybackPaused(true);
            Ui.prefetchDns(url0(it));
            wheelPendingItem = null;
            ui.removeCallbacks(wheelPreviewCheck);
            if (StartLogic.livePressAction(previewClickKey, it.key())
                    == StartLogic.PRESS_FULLSCREEN) {
                previewClickKey = "";
                lastOkKeyAt = 0;
                open(it, baseOffset + pos); // carry-over, no restart
            } else {
                ui.removeCallbacks(previewStart);
                // Explicit press clears retained dead/retry
                // identity: manual fresh budget. Alive
                // preview keeps playing (already branch).
                if (retainedPreviews.containsKey(it.key())
                        && !previewAlive()) {
                    clearRetainedPreview(it.key());
                    previewKey = "";
                } else clearRetainedPreview(it.key());
                previewClickKey = it.key();
                refreshAppliedRows();
                if (status != null) setTextIfChanged(status,
                        "Previewing " + it.name
                        + " \u2014 press again for fullscreen");
                // Already previewing from hover/focus: keep it
                // playing, do not restart the stream. Dead
                // preview keeps its stopped instance (v0.9.134
                // stop), so existence is not alive: a click on
                // it must restart, not repaint "preview".
                boolean previewAlive = previewAlive();
                boolean already = it.key().equals(previewKey)
                        && previewAlive
                        && !previewStaleBehind();
                if (!already) startPreview(it);
                else {
                    // Browse-away left previewItem/scheduled on
                    // another channel and killed the watchdogs.
                    previewItem = it;
                    previewScheduledKey = "";
                    rearmPreviewWatchdogs();
                    if (previewTitle != null) previewTitle.setText(
                        it.name + "  \u00b7  preview"
                        + (previewMutedEffective() ? " (muted)" : "")
                        + "  \u00b7  press again for fullscreen");
                }
            }
            return;
        }
        // Instant feedback before anything else can stall/fail:
        // ONE message (the badge). Status line + badge both said
        // "Opening…" (Ahmed photo) and the status copy stayed.
        setItemsLoading(true, "Opening " + it.name + "…");
        if (!it.key().equals(previewKey)) stopPreview(true);
        open(it, baseOffset + pos);
      } catch (Throwable t) {
        // A press must never kill the app (Error escapes
        // catch Exception; Ahmed video 2026-12-17).
        playError("Could not open this item", t);
      }
    }

    private void open(Item it, int pos) {
        clearRetainedPreview(it.key());
        BugReport.note("open kind=" + it.kind + " tab=" + tab);
        if (it.kind == 0) {
            Learn.markStreamPreparing();
            Posters.setPlaybackPaused(true);
            Ui.prefetchDns(url0(it));
            wheelPendingItem = null;
            ui.removeCallbacks(wheelPreviewCheck);
        }
        // Manual play always attempts: a dead mark is a
        // label only (zap lands on it too), and pressing
        // the channel clears it.
        if (it.kind == 0) Learn.clearDead(store, it.key());
        // Instant, unmissable feedback on every press: badge only.
        setItemsLoading(true, "Opening " + it.name + "…");
        if (it.kind == 2) { openSeries(it); return; }
        // Fast open (v0.9.9): play NOW from the already-loaded window.
        // Before, every press waited on a DB siblings query (300 rows,
        // offset scan over up to 98k live rows, competing with the
        // 7-server background refresh) before the player even started
        // — the "does nothing / very slow to open" live bug. The
        // loaded window (up to ~1500 rows) is plenty for zapping.
        int idx = pos - baseOffset;
        if (idx < 0 || idx >= shown.size()) idx = shown.indexOf(it);
        List<Item> sib;
        if (idx >= 0 && !shown.isEmpty()) {
            int from = Math.max(0, idx - 150);
            int to = Math.min(shown.size(), idx + 151);
            sib = new ArrayList<>(shown.subList(from, to));
        } else {
            sib = new ArrayList<>(shown);
        }
        play(it, sib);
    }

    private void playError(String what, Throwable e) {
        BugReport.error("Open failed", what
                + (e == null ? "" : "\ncause: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage()));
        setItemsLoading(false, null);
        String msg = what + (e == null || e.getMessage() == null
                ? "" : ": " + e.getMessage());
        if (status != null) status.setText(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private final java.util.Set<String> seriesOpening =
            new java.util.HashSet<>();
    // Series open modes: press plays directly (Ahmed
    // 2026-12-16: auto resume last episode, no list); the
    // episodes list stays on long-select "Episodes".
    private static final int SERIES_DIRECT = 0;
    private static final int SERIES_LIST = 1;
    private static final int SERIES_FROM_START = 2;
    private static final int SERIES_EXTERNAL = 3;

    private void openSeries(Item series) {
        openSeries(series, SERIES_DIRECT);
    }

    private void openSeries(Item series, int mode) {
        String openKey = series.acctId + ":" + series.id;
        if (!seriesOpening.add(openKey)) return;
        Account owner = accountFor(series);
        if (owner != null && owner.isM3u()
                && series.url != null && !series.url.isEmpty()) {
            // M3U "series" rows are playable files, not Xtream
            // series containers: play directly.
            ui.postDelayed(() -> seriesOpening.remove(openKey),
                    1500);
            if (mode == SERIES_FROM_START)
                store.setResume(series.key(), 0, 0);
            if (mode == SERIES_EXTERNAL) externalPlay(series);
            else play(series, shown);
            return;
        }
        String cacheKey = series.acctId + ":" + series.id;
        List<Item> cached = episodeCache.get(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            ui.postDelayed(() -> seriesOpening.remove(openKey),
                    1500);
            setItemsLoading(false, null); // badge never stays
            resolveSeries(series, cached, mode);
            return;
        }
        setItemsLoading(true, "Loading episodes for " + series.name + "\u2026");
        new Thread(() -> {
            try {
                Account a = accountFor(series);
                if (a == null) throw new Exception("account not found");
                List<Item> eps = new Api(a).episodes(series.id);
                for (Item ep : eps) ep.acctId = a.id;
                // Stable season order for next-episode crossing
                // seasons (panels sometimes send seasons descending).
                java.util.Collections.sort(eps, (x, y) ->
                        Integer.compare(seasonOf(x),
                                seasonOf(y)));
                // Persist so Continue/Favourites episode keys resolve.
                String rawCat = series.cat == null ? ""
                        : series.cat.contains("|")
                                ? series.cat.substring(
                                        series.cat.indexOf('|') + 1)
                                : series.cat;
                db.saveEpisodes(a.id, rawCat, eps);
                ui.post(() -> {
                    ui.postDelayed(
                            () -> seriesOpening.remove(openKey),
                            1500);
                    setItemsLoading(false, null);
                    if (eps.isEmpty()) {
                        playError("No episodes returned for "
                                + series.name
                                + " \u2014 the server may be busy; "
                                + "try again", null);
                        return;
                    }
                    episodeCache.put(cacheKey, eps);
                    resolveSeries(series, eps, mode);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    seriesOpening.remove(openKey);
                    playError("Episodes failed for "
                            + series.name, e);
                });
            }
        }, "episodes").start();
    }

    /** Episodes in hand: press plays the last episode at its
     *  resume point directly (play() auto-resumes; siblings =
     *  all episodes, so Next/Prev and the player Episodes
     *  dialog still work). Never watched = no last episode,
     *  so the list opens to choose the first one. */
    private void resolveSeries(Item series, List<Item> eps,
            int mode) {
        java.util.List<String> epKeys = new ArrayList<>();
        for (Item ep : eps) epKeys.add(ep.key());
        store.linkEpisodes(series.key(), epKeys);
        seriesProgressCache.remove(series.key());
        Item target = mode == SERIES_LIST ? null
                : seriesDirectTarget(eps);
        if (target == null) {
            showSeasons(series, eps);
            return;
        }
        setItemsLoading(false, null);
        if (mode == SERIES_FROM_START)
            store.setResume(target.key(), 0, 0);
        if (mode == SERIES_EXTERNAL) externalPlay(target);
        else play(target, eps);
    }

    /** Last played episode of this series (newest history
     *  first); finished (watched mark, or resume inside the
     *  last minute) continues at the next episode. */
    private Item seriesDirectTarget(List<Item> eps) {
        java.util.Map<String, Integer> idxByKey =
                new java.util.HashMap<>();
        for (int i = 0; i < eps.size(); i++)
            idxByKey.put(eps.get(i).key(), i);
        for (Store.Hist h : store.history()) {
            Integer idx = idxByKey.get(h.key);
            if (idx == null) continue;
            Item last = eps.get(idx);
            long resume = store.resume(last.key());
            long dur = store.duration(last.key());
            boolean finished = store.watched.contains(last.key())
                    || (resume > 0 && dur > 0
                            && resume >= dur - 60_000);
            int target = StartLogic.seriesDirectIndex(idx,
                    finished, eps.size());
            return target < 0 ? null : eps.get(target);
        }
        return null;
    }

    /** Episode season: panel season key (ep.cat "Season N")
     *  wins over the title; shared parser in NameLogic so the
     *  player Episodes dialog groups exactly the same way. */
    private static int seasonOf(Item ep) {
        return ep == null ? 0
                : NameLogic.seasonOf(ep.name, ep.cat);
    }

    /** Two-step seasons -> episodes, auto-targeting in-progress ep. */
    private void showSeasons(Item series, List<Item> eps) {
      setItemsLoading(false, null);
      // Link episodes to this series so its poster can show
      // resume/watched marks (episodes carry no series id).
      java.util.List<String> epKeys = new ArrayList<>();
      for (Item ep : eps) epKeys.add(ep.key());
      store.linkEpisodes(series.key(), epKeys);
      seriesProgressCache.remove(series.key());
      try { showSeasonsInner(series, eps); }
      catch (Exception e) {
        playError("Could not open " + series.name, e);
      }
    }

    private void showSeasonsInner(Item series, List<Item> eps) {
        java.util.TreeMap<Integer, List<Item>> bySeason =
                new java.util.TreeMap<>();
        for (Item ep : eps)
            { List<Item> sl = bySeason.get(seasonOf(ep));
              if (sl == null) { sl = new ArrayList<>();
                  bySeason.put(seasonOf(ep), sl); }
              sl.add(ep); }
        // Last played episode (history, newest first) wins: its
        // resume point is the continue offer, and it is the
        // auto-selected/highlighted row even with no resume
        // (Ahmed: no indication which episode he was on).
        java.util.Set<String> epKeySet = new java.util.HashSet<>();
        for (Item ep : eps) epKeySet.add(ep.key());
        Item lastPlayed = null;
        for (Store.Hist h : store.history())
            if (epKeySet.contains(h.key)) {
                for (Item ep : eps)
                    if (ep.key().equals(h.key)) lastPlayed = ep;
                break;
            }
        // Latest resume wins (Ahmed: one series, latest resume):
        // most recently played episode that still has a resume
        // point, in history order, not first in episode order.
        Item target = null;
        for (Store.Hist h : store.history()) {
            if (!epKeySet.contains(h.key)) continue;
            if (store.resume(h.key) <= 0
                    || store.watched.contains(h.key)) continue;
            for (Item ep : eps)
                if (ep.key().equals(h.key)) target = ep;
            break;
        }
        if (target == null) target = lastPlayed;
        int initial = target != null ? seasonOf(target)
                : bySeason.isEmpty() ? 0 : bySeason.firstKey();
        showSeasonEpisodeScreen(series, eps, bySeason, initial,
                target);
    }

    /**
     * Seasons-left / episodes-right screen (layout Ahmed asked to
     * learn/keep), in OUR theme: near-black surfaces + the user's
     * selected Theme colour accent, title + counts header, playing
     * (continue) marker. Opens scrolled to the TOP so the first
     * episode is always fully visible and clickable (the old
     * single-choice dialog selected the continue episode and
     * clipped E1 above the fold).
     */
    private void showSeasonEpisodeScreen(Item series, List<Item> all,
            java.util.TreeMap<Integer, List<Item>> bySeason,
            int initialSeason, Item target) {
        List<Integer> seasons = new ArrayList<>(bySeason.keySet());
        if (seasons.isEmpty()) seasons.add(0);
        // Watched = finished mark, OR played and later moved on
        // to another episode with no resume left (old builds
        // never marked those, so count stayed 0).
        java.util.Map<String, Long> histAt =
                new java.util.HashMap<>();
        for (Store.Hist h : store.history()) histAt.put(h.key, h.at);
        final java.util.Set<String> watchedKeys =
                new java.util.HashSet<>();
        for (Item ep : all) {
            if (store.watched.contains(ep.key())) {
                watchedKeys.add(ep.key()); continue;
            }
            Long at = histAt.get(ep.key());
            if (at == null || store.resume(ep.key()) > 0) continue;
            for (Item other : all) {
                Long oat = histAt.get(other.key());
                if (oat != null && oat > at) {
                    watchedKeys.add(ep.key()); break;
                }
            }
        }
        final int watchedTotal = watchedKeys.size();
        final Item continueEp = target != null
                && store.resume(target.key()) > 0 ? target : null;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.SURF);
        root.setPadding(Ui.dp(this, 22), Ui.dp(this, 18),
                Ui.dp(this, 22), Ui.dp(this, 18));
        TextView title = Ui.text(this, series.name, 20, Ui.TXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        root.addView(title);
        TextView counts = Ui.text(this, "", 13.5f, Ui.DIM, false);
        counts.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        root.addView(counts);
        // Resume offer on opening the series (Ahmed): one press
        // continues the episode, no hunting through seasons.
        Button continueBtn = null;
        if (continueEp != null) {
            long r = store.resume(continueEp.key());
            int pct = ScrollLogic.progressPct(r,
                    store.duration(continueEp.key()));
            continueBtn = Ui.button(this, "\u25b6 Continue "
                    + continueEp.name + "  \u00b7  "
                    + ScrollLogic.formatClockMs(r)
                    + (pct >= 0 ? "  \u00b7  " + pct + "%" : ""));
            LinearLayout.LayoutParams cbLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Ui.dp(this, 46));
            cbLp.bottomMargin = Ui.dp(this, 10);
            root.addView(continueBtn, cbLp);
        }

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        ListView seasonList = new ListView(this);
        ListView episodeList = new ListView(this);
        for (ListView lv : new ListView[]{seasonList, episodeList}) {
            lv.setDivider(null);
            lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable
                    .ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setClipToPadding(false);
            lv.setCacheColorHint(Ui.SURF);
            lv.setScrollingCacheEnabled(false);
            lv.setBackgroundColor(0);
            lv.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 8));
            // NO choice mode: AbsListView overwrites the
            // adapter's manual setChecked(applied) with its
            // own empty check states after getView, so the
            // current season / playing episode fill never
            // painted. Checked is applied state here.
            lv.setChoiceMode(ListView.CHOICE_MODE_NONE);
            Ui.smoothList(lv);
        }
        seasonList.setPadding(0, Ui.dp(this, 2), Ui.dp(this, 12),
                Ui.dp(this, 8));
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int bodyH = Math.min(Ui.dp(this, 520),
                (int) (screenH * 0.68f));
        body.addView(seasonList, new LinearLayout.LayoutParams(
                Ui.dp(this, 248), bodyH));
        body.addView(episodeList, new LinearLayout.LayoutParams(
                0, bodyH, 1f));
        root.addView(body);

        final int[] currentSeason = {initialSeason};
        final List<Item> shownEps = new ArrayList<>();
        final Runnable[] bindEpisodesRef = new Runnable[1];
        final AlertDialog[] dialogRef = new AlertDialog[1];
        ArrayAdapter<String> seasonAdapter =
                new ArrayAdapter<String>(this,
                        android.R.layout.simple_list_item_1,
                        new ArrayList<>()) {
            @Override public View getView(int pos, View convert,
                    ViewGroup parent) {
                android.widget.CheckedTextView row =
                        episodeRowView(convert);
                int sn = seasons.get(pos);
                List<Item> list = bySeason.get(sn) == null
                        ? new ArrayList<>() : bySeason.get(sn);
                int watched = 0;
                for (Item ep : list)
                    if (watchedKeys.contains(ep.key())) watched++;
                boolean playing = target != null
                        && seasonOf(target) == sn;
                row.setText((playing ? "▶ " : "")
                        + (sn == 0 ? "Episodes" : "Season " + sn)
                        + "  ·  " + list.size()
                        + (watched > 0 ? "  ·  ✓ " + watched : ""));
                row.setChecked(sn == currentSeason[0]);
                Ui.setApplied(row, sn == currentSeason[0]);
                row.setContentDescription("season:" + sn);
                // Wire once per recycled row; tag holds pos.
                int[] spos = (int[]) row.getTag();
                if (spos == null) {
                    spos = new int[1];
                    row.setTag(spos);
                    final int[] fp = spos;
                    final View frow = row;
                    row.setOnClickListener(v -> {
                        currentSeason[0] = seasons.get(fp[0]);
                        bindEpisodesRef[0].run();
                    });
                    guaranteedPress(row, 3,
                            () -> String.valueOf(
                                    frow.getContentDescription()),
                            key -> {
                                int want = Integer.parseInt(
                                        key.substring(7));
                                if (seasons.contains(want)) {
                                    currentSeason[0] = want;
                                    bindEpisodesRef[0].run();
                                }
                            }, null);
                }
                spos[0] = pos;
                return row;
            }
        };
        for (int sn : seasons) seasonAdapter.add(String.valueOf(sn));
        seasonList.setAdapter(seasonAdapter);

        ArrayAdapter<Item> episodeAdapter =
                new ArrayAdapter<Item>(this,
                        android.R.layout.simple_list_item_1, shownEps) {
            @Override public View getView(int pos, View convert,
                    ViewGroup parent) {
                android.widget.CheckedTextView row =
                        episodeRowView(convert);
                Item ep = getItem(pos);
                long resume = store.resume(ep.key());
                boolean playing = target != null
                        && ep.key().equals(target.key());
                int pct = ScrollLogic.progressPct(resume,
                        store.duration(ep.key()));
                row.setText((playing ? "\u25b6 " : "")
                        + (watchedKeys.contains(ep.key())
                                ? "\u2713 " : "")
                        + ep.name
                        + (resume > 0 ? "  \u00b7  \u25b6 "
                                + ScrollLogic.formatClockMs(resume)
                                + (pct >= 0 ? "  \u00b7  " + pct + "%"
                                        : "") : "")
                        + (playing ? (resume > 0
                                ? "  \u00b7  continue"
                                : "  \u00b7  last played") : ""));
                row.setChecked(playing);
                Ui.setApplied(row, playing);
                row.setContentDescription(ep.key());
                // Wire once per recycled row; tag holds pos.
                int[] epos = (int[]) row.getTag();
                if (epos == null) {
                    epos = new int[1];
                    row.setTag(epos);
                    final int[] fp = epos;
                    final View frow = row;
                    row.setOnClickListener(v ->
                            openEpisode(dialogRef[0], shownEps,
                                    all, fp[0]));
                    guaranteedPress(row, 3,
                            () -> String.valueOf(
                                    frow.getContentDescription()),
                            key -> {
                                for (int i = 0;
                                        i < shownEps.size(); i++)
                                    if (shownEps.get(i).key()
                                            .equals(key)) {
                                        openEpisode(dialogRef[0],
                                                shownEps, all, i);
                                        return;
                                    }
                                Toast.makeText(MainActivity.this,
                                        "Episodes changed — try again",
                                        Toast.LENGTH_SHORT).show();
                            },
                            key -> {
                                for (Item e2 : shownEps)
                                    if (e2.key().equals(key)) {
                                        episodeMenu(e2, all,
                                                dialogRef[0],
                                                episodeList);
                                        return;
                                    }
                            });
                    Ui.contextClick(row, () -> {
                        if (fp[0] >= 0
                                && fp[0] < shownEps.size())
                            episodeMenu(shownEps.get(fp[0]), all,
                                    dialogRef[0], episodeList);
                    });
                }
                epos[0] = pos;
                return row;
            }
        };
        episodeList.setAdapter(episodeAdapter);

        AlertDialog dialog = Ui.dialog(this).setView(root)
                .setNegativeButton("Close", null).create();
        dialogRef[0] = dialog;
        if (continueBtn != null)
            continueBtn.setOnClickListener(v -> {
                dialog.dismiss();
                setItemsLoading(true,
                        "Opening " + continueEp.name + "…");
                play(continueEp, all);
            });
        seasonList.setItemsCanFocus(false);
        episodeList.setItemsCanFocus(false);

        Runnable[] bindEpisodes = bindEpisodesRef;
        final boolean[] firstBind = {true};
        final int[] boundSeason = {Integer.MIN_VALUE};
        bindEpisodes[0] = () -> {
            pressGen++; // episode rows change meaning
            int sn = currentSeason[0];
            boolean sameSeason = sn == boundSeason[0];
            // Capture exact places BEFORE notify: notify alone
            // sync-layouts from stale selection and moved the
            // selected season/episode up.
            int sFirst = seasonList.getFirstVisiblePosition();
            int sPos = seasons.indexOf(sn);
            View sChild = seasonList.getChildAt(sPos - sFirst);
            int sTop = sChild == null ? -1
                    : sChild.getTop() - seasonList.getPaddingTop();
            int eFirst = episodeList.getFirstVisiblePosition();
            int eSel = episodeList.getSelectedItemPosition();
            View eChild = episodeList.getChildAt(eSel - eFirst);
            int eTop = eChild == null ? -1
                    : eChild.getTop() - episodeList.getPaddingTop();
            List<Item> list = dedupePage(bySeason.get(sn) == null
                    ? new ArrayList<>() : bySeason.get(sn));
            shownEps.clear();
            shownEps.addAll(list);
            episodeAdapter.notifyDataSetChanged();
            seasonAdapter.notifyDataSetChanged();
            boundSeason[0] = sn;
            // Clicked/highlighted season stays where it is.
            if (sPos >= 0 && sTop >= 0)
                seasonList.setSelectionFromTop(sPos, sTop);
            else Ui.selectInPlace(seasonList,
                    Math.max(0, sPos));
            counts.setText(seasons.size() + " season(s)  ·  "
                    + all.size() + " episode(s)  ·  ✓ "
                    + watchedTotal + " watched     "
                    + (sn == 0 ? "Episodes" : "Season " + sn)
                    + "  ·  " + list.size() + " episode(s)");
            // Auto-select the continue/last-played episode on
            // open (Ahmed), kept in context: two rows above it
            // stay visible, never clipped at the top. Same-
            // season rebind keeps the selected episode at its
            // exact offset; switching to the playing episode's
            // season lands it in place/context, never top.
            // Only a season with no playing episode opens top.
            int sel = 0;
            boolean targetHere = false;
            if (target != null)
                for (int i = 0; i < shownEps.size(); i++)
                    if (shownEps.get(i).key().equals(target.key())) {
                        sel = i; targetHere = true;
                    }
            boolean first = firstBind[0];
            firstBind[0] = false;
            if (!first && sameSeason && eSel >= 0
                    && eSel < shownEps.size() && eTop >= 0) {
                final int keepPos = eSel;
                final int keepTop = eTop;
                episodeList.setSelectionFromTop(keepPos, keepTop);
                episodeList.post(() -> episodeList
                        .setSelectionFromTop(keepPos, keepTop));
            } else if (targetHere) {
                final int selPos = sel;
                final int selOff = selPos == 0 ? 0
                        : Ui.dp(this, 88);
                episodeList.setSelectionFromTop(selPos, selOff);
                episodeList.post(() -> episodeList
                        .setSelectionFromTop(selPos, selOff));
            } else {
                episodeList.setSelectionFromTop(0, 0);
                episodeList.post(() -> episodeList
                        .setSelectionFromTop(0, 0));
            }
        };
        seasonList.setOnItemClickListener((p, v, pos, id) -> {
            currentSeason[0] = seasons.get(pos);
            bindEpisodes[0].run();
        });
        seasonList.setOnItemSelectedListener(
                new android.widget.AdapterView
                        .OnItemSelectedListener() {
            @Override public void onItemSelected(
                    android.widget.AdapterView<?> p, View v, int pos,
                    long id) {
                if (!seasonList.hasFocus()) return;
                if (seasons.get(pos) != currentSeason[0]) {
                    currentSeason[0] = seasons.get(pos);
                    bindEpisodes[0].run();
                }
            }
            @Override public void onNothingSelected(
                    android.widget.AdapterView<?> p) { }
        });
        episodeList.setOnItemClickListener((p, v, pos, id) -> {
            if (!staleOkPress())
                openEpisode(dialog, shownEps, all, pos);
        });
        // Remote long-OK: same menu as long-press/right-click.
        episodeList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shownEps.size())
                episodeMenu(shownEps.get(pos), all, dialog,
                        episodeList);
            return true;
        });
        // bindEpisodes selects the season in place (context
        // rows above on open, never pinned to the top).
        bindEpisodes[0].run();
        dialog.show();
        // Focus episodes at the auto-selected row; Left returns
        // to seasons.
        episodeList.post(() -> episodeList.requestFocus());
    }

    /** Long-select an episode: same menu as Movies/Series
     *  (favourites + Remove from Continue). It did nothing
     *  before (audit 2026-12-16). Play keeps episode siblings
     *  so next-episode still crosses seasons; removal rebinds
     *  rows in place, selection/scroll untouched. */
    private void episodeMenu(Item ep, List<Item> all,
            AlertDialog dialog, ListView episodeList) {
        itemMenu(ep, all,
                () -> { if (dialog != null) dialog.dismiss(); },
                () -> {
                    // Preserving: raw notify sync-jumped a
                    // wheel-scrolled episode list back to the
                    // auto-selected episode.
                    if (episodeList.getAdapter()
                            instanceof ArrayAdapter)
                        notifyPreserving(episodeList,
                                (ArrayAdapter<?>)
                                        episodeList.getAdapter());
                });
    }

    private long lastEpisodeOpenAt;
    private String lastEpisodeOpenKey = "";
    /** Open an episode from direct row click (mouse/touch) or
     *  ListView item click (D-pad OK). Never silent. */
    private void openEpisode(AlertDialog dialog,
            List<Item> shownEps, List<Item> all, int pos) {
        if (pos < 0 || pos >= shownEps.size()) {
            Toast.makeText(this, "Episodes still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Item ep = shownEps.get(pos);
        long now = System.currentTimeMillis();
        if (now - lastEpisodeOpenAt < 400
                && ep.key().equals(lastEpisodeOpenKey)) return;
        lastEpisodeOpenAt = now;
        lastEpisodeOpenKey = ep.key();
        if (dialog != null) dialog.dismiss();
        setItemsLoading(true, "Opening " + ep.name + "…");
        // Siblings = full episode list, so next-episode crosses
        // season boundaries.
        play(ep, all);
    }

    /** Themed season/episode row: clear text, accent checked fill
     *  + ring, 48dp target, never focusable itself. Clickable
     *  ONLY with the direct listener set in getView (v0.9.20:
     *  clickable-without-listener swallowed mouse clicks). */
    private android.widget.CheckedTextView episodeRowView(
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

    private void play(Item it, List<Item> siblings) {
      try {
        // Return identity: preview continues THIS channel
        // on Back, even when play bypassed preview.
        if (it.kind == 0) {
            previewItem = it;
            previewClickKey = it.key();
        }
        // Per-content-type player choice.
        String choice = playerChoiceFor(it.kind);
        if (!"Internal".equals(choice)) {
            setItemsLoading(false, null);
            stopPreview(true); // external player: no carry-over
            if (launchExternal(it, choice)) {
                expectPlayerReturn = it.kind == 0;
                store.addHistory(it.key(), it.name, it.kind);
                return;
            }
            Toast.makeText(this, choice + " player not found — using internal player",
                    Toast.LENGTH_LONG).show();
        }
        // Auto resume (Ahmed): movies/episodes always continue
        // from the stored point, no prompt. Player applies it
        // as the initial position; start over is long-select
        // "Play from start" / player MENU. Every entry funnels
        // here: catalogue, search, favourites, Continue,
        // seasons Continue button, episode rows.
        playInternal(it, siblings);
      } catch (Throwable t) {
        playError("Could not play " + it.name, t);
      }
    }

    /** Fresh-start internal player: explicit Apply-to-all
     *  for Live/Movies/Series when Ahmed set it, otherwise
     *  Live Built-in, Movies/Series/Quran Media3 (old
     *  Android Built-in). Normal runtime change is current
     *  item only and never stored. */
    private String engineForKind(int kind, boolean quran) {
        return StartLogic.engineForType(kind, quran,
                store.setting("engine_all", ""),
                quran ? "" : store.setting(
                        StartLogic.sectionEngineKey(kind), ""),
                android.os.Build.VERSION.SDK_INT);
    }

    /** Formats THIS item's server allows ("ts,m3u8"), from
     *  the auth reply cached at catalogue refresh. */
    private String allowedFormats(String acctId) {
        if (acctId == null || acctId.isEmpty() || db == null)
            return "";
        String f = serverFormats.get(acctId);
        if (f == null) {
            String[] m = db.meta(acctId);
            f = m.length > 2 && m[2] != null ? m[2] : "";
            serverFormats.put(acctId, f);
        }
        return f;
    }

    private String enginesSummary() {
        return "Live " + engineForKind(0, false)
                + " \u00b7 Movies " + engineForKind(1, false)
                + " \u00b7 Series " + engineForKind(2, false)
                + " \u00b7 Quran " + engineForKind(0, true);
    }

    private String playerChoiceFor(int kind) {
        String key = kind == 0 ? "player_live" : kind == 1 ? "player_movie" : "player_series";
        String v = store.setting(key, "Internal");
        // VLC/MX removed (Ahmed): old saved choices become External.
        return ("VLC".equals(v) || "MX Player".equals(v)) ? "External" : v;
    }

    /** External-player address: Live, Movies and Series all
     *  follow the same List type + learned form as fullscreen
     *  (direct files not applicable are left as given). */
    private String externalUrl(Item it) {
        String url = it.url != null && it.url.length() > 0 ? it.url
                : new Api(accountFor(it)).streamUrl(it);
        String allowed = allowedFormats(it.acctId);
        String format = StartLogic.AUTO_FORMAT;
        int lf = Learn.initialFmt(store, it.key(), it.acctId,
                url, format, it.kind == 0, allowed);
        return StartLogic.streamVariant(url, format,
                lf, it.kind == 0, allowed);
    }

    /** Launch user-chosen / generic external player. Returns success. */
    private boolean launchExternal(Item it, String choice) {
        String url = externalUrl(it);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(android.net.Uri.parse(url),
                StartLogic.externalMimeForUrl(url, false,
                        previewItem != null
                                && previewItem.key()
                                        .equals(it.key())
                                ? previewDetectedExt : ""));
        i.putExtra("title", it.name);
        // Auto resume in external players too (MX/VLC honour
        // the "position" ms extra; others ignore it).
        if (it.kind != 0) {
            long pos = StartLogic.autoResumeMs(false,
                    store.resume(it.key()), store.duration(it.key()));
            if (pos > 0) i.putExtra("position", (int) pos);
        }
        if ("Custom".equals(choice)) {
            String pkg = store.setting("ext_player_pkg", "");
            if (pkg.isEmpty()) return false;
            i.setPackage(pkg);
        }
        try { startActivity(i); return true; }
        catch (Exception e) { return false; }
    }

    /** Category labels built ONCE per launch. The old per-sibling
     *  scan walked every cached category list for each of ~300
     *  siblings on the click path — pure press-to-picture latency. */
    // Hidden-category labels (kind|id): hidden rows leave
    // allCats/catsCache, but an item in a hidden HD/radio
    // category still needs its own label for the suspect.
    private final java.util.Map<String, String>
            hiddenCatLabels = new java.util.HashMap<>();

    private java.util.Map<String, String> catLabelMap() {
        // Cached across presses; invalidateCatLabels() runs at
        // every catsCache write/clear/get and whenever the
        // shown category rows change (applyCatFilter), so the
        // map (incl. duplicate-id overwrite order) is exactly
        // what a rebuild would produce.
        if (catLabelCache != null) return catLabelCache;
        // Kind-keyed: category ids repeat across tabs, and
        // an unkeyed map let a same-id Movies/Series label
        // win for a Live item (radio suspect / HD exempt)
        // exactly when category search filtered Live out.
        java.util.Map<String, String> map = new java.util.HashMap<>();
        map.putAll(hiddenCatLabels);
        for (java.util.Map.Entry<String, List<Cat>> e
                : catsCache.entrySet()) {
            // cacheKey = ids|tab|allMode
            String[] kp = e.getKey().split("\\|", -1);
            String kind = kp.length >= 2 ? kp[kp.length - 2] : "";
            for (Cat c : e.getValue())
                map.put(kind + "|" + c.id, c.name);
        }
        for (Cat c : shownCats) map.put(tab + "|" + c.id, c.name);
        catLabelCache = map;
        return map;
    }

    private String catLabelFor(Item it,
            java.util.Map<String, String> labels, String fallback) {
        if (it != null && it.cat != null && !it.cat.isEmpty()) {
            // Episodes carry their series category (kind 2).
            String name = labels.get(
                    (it.kind == 3 ? 2 : it.kind) + "|" + it.cat);
            if (name != null) return name;
        }
        return fallback;
    }

    private static Api apiFor(java.util.Map<String, Api> cache,
            Account a) {
        Api api = cache.get(a.id);
        if (api == null) { api = new Api(a); cache.put(a.id, api); }
        return api;
    }

    private void playInternal(Item it, List<Item> siblings) {
        // Fast click path: decrypt/parse accounts ONCE into a map.
        // accountFor() re-decrypts the whole account list on every
        // call, and this loop runs over up to ~300 siblings — that
        // was pure click-to-player latency on every channel press.
        java.util.Map<String, Account> byId = new java.util.HashMap<>();
        for (Account a : store.accounts()) byId.put(a.id, a);
        java.util.Map<String, Api> apiById = new java.util.HashMap<>();
        java.util.Map<String, String> catLabels = catLabelMap();
        String curLabel = currentSelectionLabel();
        String catFallback = curLabel == null || curLabel.isEmpty()
                ? "All" : curLabel;
        ArrayList<String> urls = new ArrayList<>(), names = new ArrayList<>(), keys = new ArrayList<>(), cats = new ArrayList<>(), catIds = new ArrayList<>(), servers = new ArrayList<>(), suspectCats = new ArrayList<>();
        int start = -1;
        List<Item> all = siblings == null ? new ArrayList<>() : siblings;
        for (Item s : all) {
            if (s.kind == 2 && (s.url == null || s.url.isEmpty()))
                continue; // Xtream series container, not playable
            Account a = byId.containsKey(s.acctId) ? byId.get(s.acctId) : acct;
            String url = s.url != null && s.url.length() > 0 ? s.url
                    : a == null ? "" : apiFor(apiById, a).streamUrl(s);
            if (url == null || url.isEmpty()) continue;
            if (s.key().equals(it.key())) start = urls.size();
            urls.add(url); names.add(s.name); keys.add(s.key());
            // Episodes: cats carries the season, so the player
            // Episodes dialog left pane lists seasons (Ahmed:
            // only "All" showed). Other kinds: category label.
            String season = s.kind == 3
                    ? NameLogic.seasonLabel(s.name, s.cat) : "";
            cats.add(season.length() > 0 ? season
                    : catLabelFor(s, catLabels, catFallback));
            // Suspect label: own category or "", never the
            // selection-label fallback (Favourites radio
            // behind an HD category is not an HD channel).
            suspectCats.add(catLabelFor(s, catLabels, ""));
            // Exact category identity (acctId|rawCat from Db)
            // for the Channels dialog highlight; episodes
            // carry seasons, not catalogue categories.
            catIds.add(s.kind != 3 && s.cat != null
                    && s.cat.contains("|") ? s.cat : "");
            servers.add(a == null ? "" : a.name);
        }
        if (start < 0) { // clicked item must always be playable
            Account a = byId.containsKey(it.acctId) ? byId.get(it.acctId) : acct;
            String url = it.url != null && it.url.length() > 0 ? it.url
                    : a == null ? "" : apiFor(apiById, a).streamUrl(it);
            if (url == null || url.isEmpty()) {
                playError("No stream address for " + it.name
                        + " (account missing?)", null);
                return;
            }
            urls.add(0, url); names.add(0, it.name); keys.add(0, it.key());
            String season0 = it.kind == 3
                    ? NameLogic.seasonLabel(it.name, it.cat) : "";
            cats.add(0, season0.length() > 0 ? season0
                    : catLabelFor(it, catLabels, catFallback));
            suspectCats.add(0, catLabelFor(it, catLabels, ""));
            catIds.add(0, it.kind != 3 && it.cat != null
                    && it.cat.contains("|") ? it.cat : "");
            servers.add(0, a == null ? "" : a.name);
            start = 0;
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", urls);
        i.putStringArrayListExtra("names", names);
        i.putStringArrayListExtra("keys", keys);
        i.putStringArrayListExtra("cats", cats);
        i.putStringArrayListExtra("suspectCats", suspectCats);
        i.putStringArrayListExtra("catIds", catIds);
        i.putStringArrayListExtra("servers", servers);
        i.putExtra("start", start);
        i.putExtra("live", it.kind == 0);
        i.putExtra("kind", it.kind);
        i.putExtra("acctId", it.acctId);
        // Formats already cached here: seed the player so its
        // first zap needs no SQLite open/query for them.
        // Peek only -- a press never waits on a Db read.
        String af = serverFormats.get(it.acctId);
        if (af != null) i.putExtra("allowedFormats", af);
        // Applied Exo/IJK Live default: preview ran
        // Built-in, so its player/retry incident must
        // NOT carry into fullscreen (that played the
        // preview engine and ignored Apply on the
        // first channel). Mismatch stops preview
        // below and fullscreen starts the applied
        // player fresh.
        String freshEngine = it.kind == 0
                ? StartLogic.playerTestEngine(ptCfg(), 0,
                        false, engineForKind(0, false)) : "";
        String previewEng = previewEngine != null
                && !previewEngine.isEmpty() ? previewEngine
                : previewEngineOverride;
        // Media3/Built-in fresh: old carry stands (a
        // preview runtime switch wins this item).
        // Alt fresh: preview never runs it, no carry.
        boolean carryEngineMatches = !StartLogic
                .altEngine(freshEngine)
                || freshEngine.equals(previewEng);
        // Retry-pending carry: the preview player is stopped
        // in counted-retry backoff. Cancelling the timer
        // here and letting fullscreen restart at once threw
        // away the remaining backoff (auth/limit slot wait)
        // and the retry count. Preserve both in the intent;
        // the timer itself must still be cancelled below
        // (it would restart preview beside fullscreen).
        if (it.kind == 0 && carryEngineMatches
                && previewRetryPending
                && it.key().equals(previewKey)) {
            i.putExtra("carryRetryPending", true);
            i.putExtra("carryRetryRemainingMs", Math.max(0,
                    previewRetryDeadlineMs
                            - System.currentTimeMillis()));
            i.putExtra("carryRetries", previewRetries);
            i.putExtra("carryWorked", previewWorkedThisOpen);
            i.putExtra("carryAttempt", previewAttempt);
            // Next-step material preview already claimed.
            i.putExtra("carryFmt", previewFmt);
            i.putExtra("carryUaIdx", previewUaIdx);
            i.putExtra("carryUaRotations",
                    previewUaRotations);
            int mask = 0;
            for (int k = 0; k < previewFmtTried.length; k++)
                if (previewFmtTried[k]) mask |= 1 << k;
            i.putExtra("carryFmtTriedMask", mask);
            i.putExtra("carryComboStart",
                    previewComboStartFmt);
            i.putExtra("carryComboAlt", previewComboAltFmt);
            i.putExtra("carryAudioFlip", previewAudioFlip);
            i.putExtra("carryMpegFlipDone",
                    previewMpegFlipDone);
            i.putExtra("carryAudioMime", previewAudioMime);
            i.putExtra("carryPinnedFmt", previewPinnedFmt);
            i.putExtra("carryBundledAudioFlip",
                    previewBundledAudioFlip);
            i.putExtra("carryAudioFlipBackDone",
                    previewAudioFlipBackDone);
            i.putExtra("carryDropEvidence",
                    previewDropEvidence);
            i.putExtra("carryDropInfoTotal",
                    previewDroppedTotal);
            i.putExtra("carryDropBurstAgeMs",
                    previewLastDropBurstAtMs > 0
                            ? StartLogic.clockAgeMs(
                                    System.currentTimeMillis(),
                                    previewLastDropBurstAtMs)
                            : -1L);
            i.putExtra("carryDropLadderDone",
                    previewDropLadderDone);
            i.putExtra("carrySwDropSuspect",
                    previewSwDropSuspect);
            i.putExtra("carryDropAttemptAgeMs",
                    StartLogic.clockAgeMs(
                            System.currentTimeMillis(),
                            previewAttemptStartedAtMs));
            i.putExtra("carryDropWindow",
                    previewDropWindow.snapshot(
                            System.currentTimeMillis()));
            i.putExtra("carryVideoSw", previewVideoSw);
            i.putExtra("carrySafePlayer", previewSafePlayer);
            i.putExtra("carrySafeDone", previewSafeDone);
        }
        // Preview carry-over: hand the running player to fullscreen
        // instead of reconnecting. Detach locally first so onPause /
        // stopPreview cannot kill the handed-over player.
        // Single player (Ahmed): carry even before the first frame
        // rendered — stopping and reconnecting is a second
        // connection on a 1-connection account (timeout). A hung
        // preview is handled by fullscreen watchdogs on this same
        // player; an errored one restarts on the same player.
        if (carryEngineMatches
                && StartLogic.carryPreviewToFullscreen(
                previewPlayer != null, previewKey, it.key())) {
            Learn.handOver(previewPlayer, previewLoadControl, it.key(),
                    previewUrl, previewVideoSw, previewSwAudio,
                    previewVideoDecoder, previewAudioDecoder,
                    previewAudioMime, previewTunnelingOff,
                    previewPassthroughOff, previewForceStereo,
                    previewRendered);
            Learn.setCarryZap(previewZapWaitingMs,
                    previewZapConnectMs, previewZapReadyMs,
                    previewZapPictureMs,
                    previewRendered && previewZapPictureMs < 0
                            ? 0 : previewZapOpenAtNano);
            Learn.setCarryDrift(previewDriftMs());
            Learn.setCarryReadyOnce(previewReadyOnce);
            Learn.setCarryRetryState(previewRetries, false,
                    previewWorkedThisOpen);
            Learn.setCarryUa(previewUaIdx,
                    previewUaRotations);
            int carryMask = 0;
            for (int k = 0; k < previewFmtTried.length; k++)
                if (previewFmtTried[k]) carryMask |= 1 << k;
            Learn.setCarryFmtState(carryMask,
                    previewComboStartFmt, previewComboAltFmt);
            Learn.setCarrySafe(previewBuiltSafe,
                    previewSafeDone, previewAudioFlip,
                    previewMpegFlipDone);
            Learn.setCarryFrozenFormDone(
                    previewFrozenFormDone);
            Learn.setCarryBuiltinFrozenStep(
                    previewBuiltinFrozenStepDone);
            Learn.setCarryPinnedFmt(previewPinnedFmt);
            Learn.setCarryDropState(previewDropEvidence,
                    previewDroppedTotal,
                    previewLastDropBurstAtMs > 0
                            ? StartLogic.clockAgeMs(
                                    System.currentTimeMillis(),
                                    previewLastDropBurstAtMs)
                            : -1,
                    previewDropLadderDone,
                    previewDropPending,
                    previewSwDropSuspect,
                    StartLogic.clockAgeMs(
                            System.currentTimeMillis(),
                            previewAttemptStartedAtMs),
                    previewDropWindow.snapshot(
                            System.currentTimeMillis()),
                    previewBundledAudioFlip,
                    previewAudioFlipBackDone);
            i.putExtra("carryKey", it.key());
            previewPlayerGen++; // preview listener goes inert
            previewPlayer = null; previewLoadControl = null;
            previewKey = "";
            previewUrl = "";
            ui.removeCallbacks(previewStart);
            ui.removeCallbacks(previewTimeout);
            previewRetryPending = false; previewRetryGen++;
            previewRetryDeadlineMs = 0;
        } else if (carryEngineMatches
                && StartLogic.carryPreviewToFullscreen(
                previewMp != null, previewKey, it.key())) {
            // Built-in preview carries too: same player, same
            // connection into fullscreen, never a second one.
            // Behind-live drift does NOT restart it here:
            // that was a new connection + loading/error
            // message on the fullscreen press itself. The
            // carried stream continues; fullscreen stall
            // watchdog ladders only a genuinely frozen one.
            // Dead/reset preview (retry backoff) carries
            // live=false so fullscreen restarts it at once
            // instead of waiting on a dead onPrepared.
            previewMpGen++; // preview callbacks go inert
            try { previewMp.setOnPreparedListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnErrorListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnVideoSizeChangedListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnInfoListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnCompletionListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnSeekCompleteListener(null); } catch (Exception ignored) { }
            try { previewMp.setOnBufferingUpdateListener(null); } catch (Exception ignored) { }
            try { previewMp.setSurface(null); } catch (Exception ignored) { }
            Learn.handOverMp(previewMp, it.key(), previewUrl,
                    previewMpPrepared, previewMpLive,
                    previewRendered);
            Learn.setCarryZap(previewZapWaitingMs,
                    previewZapConnectMs, previewZapReadyMs,
                    previewZapPictureMs,
                    previewRendered && previewZapPictureMs < 0
                            ? 0 : previewZapOpenAtNano);
            Learn.setCarryDrift(previewDriftMs());
            Learn.setCarryReadyOnce(previewReadyOnce);
            Learn.setCarryRetryState(previewRetries, false,
                    previewWorkedThisOpen);
            Learn.setCarryUa(previewUaIdx,
                    previewUaRotations);
            int carryMask = 0;
            for (int k = 0; k < previewFmtTried.length; k++)
                if (previewFmtTried[k]) carryMask |= 1 << k;
            Learn.setCarryFmtState(carryMask,
                    previewComboStartFmt, previewComboAltFmt);
            Learn.setCarryFrozenFormDone(
                    previewFrozenFormDone);
            Learn.setCarryBuiltinFrozenStep(
                    previewBuiltinFrozenStepDone);
            Learn.setCarryPinnedFmt(previewPinnedFmt);
            Learn.setCarryDropState(previewDropEvidence,
                    previewDroppedTotal,
                    previewLastDropBurstAtMs > 0
                            ? StartLogic.clockAgeMs(
                                    System.currentTimeMillis(),
                                    previewLastDropBurstAtMs)
                            : -1,
                    previewDropLadderDone, false,
                    previewSwDropSuspect,
                    StartLogic.clockAgeMs(
                            System.currentTimeMillis(),
                            previewAttemptStartedAtMs),
                    previewDropWindow.snapshot(
                            System.currentTimeMillis()),
                    previewBundledAudioFlip,
                    previewAudioFlipBackDone);
            i.putExtra("carryKey", it.key());
            previewMp = null;
            previewKey = "";
            previewUrl = "";
            ui.removeCallbacks(previewStart);
            ui.removeCallbacks(previewTimeout);
            previewRetryPending = false; previewRetryGen++;
            previewRetryDeadlineMs = 0;
        } else if (previewPlayer != null || previewMp != null
                || previewRetryPending) {
            // Mismatch (applied alt) also cancels a
            // retry-pending preview timer, or it would
            // restart preview beside fullscreen on the
            // same one-connection account.
            stopPreview(true);
        }
        setItemsLoading(false, null);
        expectPlayerReturn = it.kind == 0;
        try {
            startActivity(i);
            overridePendingTransition(0, 0); // no launch animation
            // History write after launch: never block channel start.
            store.addHistory(it.key(), it.name, it.kind);
        }
        catch (Exception e) {
            // Failed launch is a fresh manual attempt:
            // exhausted retry budget/attempt from the
            // carried preview must not kill the restarted
            // preview on its first error.
            previewRetries = 0;
            previewAttempt = 0;
            previewRetryPending = false;
            previewRetryDeadlineMs = 0;
            // Player never opened: take the preview player back,
            // either engine, with listeners/surface reattached
            // (a carried Built-in player left in Learn would leak
            // its connection; a listener-less Media3 preview
            // could never fail over again).
            expectPlayerReturn = false;
            String backUrl = Learn.carryUrl();
            boolean backMpPrepared = Learn.carryMpPrepared();
            boolean backMpLive = Learn.carryMpLive();
            boolean backRendered = Learn.carryRendered();
            boolean backSwAudio = Learn.carrySwAudio();
            String backVDec = Learn.carryVideoDecoder();
            String backADec = Learn.carryAudioDecoder();
            String backAMime = Learn.carryAudioMime();
            boolean backPassthroughOff2 =
                    Learn.carryPassthroughOff();
            boolean backForceStereo2 = Learn.carryForceStereo();
            boolean backReadyOnce = Learn.carryReadyOnce();
            boolean backVideoSw2 = Learn.carryVideoSw();
            boolean backTunnelingOff2 =
                    Learn.carryTunnelingOff();
            boolean backSafe2 = Learn.carrySafePlayer();
            boolean backSafeDone2 = Learn.carrySafeDone();
            boolean backMpegFlip2 =
                    Learn.carryMpegFlipDone();
            boolean backFrozenForm2 =
                    Learn.carryFrozenFormDone();
            int backPinnedFmt2 = Learn.carryPinnedFmt();
            long[] backDrop2 = {
                    Learn.carryDropEvidence(),
                    Learn.carryDropInfoTotal(),
                    Learn.carryDropBurstAgeMs(),
                    Learn.carryDropAttemptAgeMs() };
            boolean[] backDropFlags2 = {
                    Learn.carryDropLadderDone(),
                    Learn.carryDropPending(),
                    Learn.carrySwDropSuspect(),
                    Learn.carryBundledAudioFlip(),
                    Learn.carryAudioFlipBackDone() };
            long[] backDropWindow2 =
                    Learn.carryDropWindow();
            int backBuiltinFrozenStep2 =
                    Learn.carryBuiltinFrozenStep();
            androidx.media3.exoplayer.ExoPlayer back =
                    Learn.adopt(it.key());
            android.media.MediaPlayer backMp = back == null
                    ? Learn.adoptMp(it.key()) : null;
            if (back != null && (back.getPlayerError() != null
                    || back.getPlaybackState()
                            == androidx.media3.common.Player.STATE_IDLE
                    || back.getPlaybackState()
                            == androidx.media3.common.Player.STATE_ENDED)) {
                // Dead carried player: play() on it does
                // nothing and no watchdog was re-armed.
                // Restart preview on the same instance.
                previewPlayer = back;
                previewItem = it;
                previewKey = "";
                previewClickKey = it.key();
                previewEngineOverrideKey = it.key();
                previewEngineOverride = Learn.ENGINE_MEDIA3;
                startPreview(it);
            } else if (back != null) {
                previewPlayer = back;
                previewEngine = Learn.ENGINE_MEDIA3;
                previewEngineOverrideKey = it.key();
                previewEngineOverride = Learn.ENGINE_MEDIA3;
                previewVideoDecoder = backVDec;
                previewAudioDecoder = backADec;
                previewAudioMime = backAMime;
                previewDecoderKey = it.key();
                previewSwAudio = backSwAudio;
                previewAudioFlip = backSwAudio
                        != StartLogic.swAudioFor(false,
                                store.setting("decoder",
                                        StartLogic.DECODER_AUTO));
                previewSafePlayer = backSafe2;
                previewMpegFlipDone = backMpegFlip2;
                previewSafeDone = backSafeDone2;
                previewFrozenFormDone = backFrozenForm2;
                previewBuiltinFrozenStepDone =
                        backBuiltinFrozenStep2;
                previewPinnedFmt = backPinnedFmt2;
                if (backRendered && previewPinnedFmt < 0)
                    previewPinnedFmt = previewFmt;
                previewLastFrameAtMs =
                        System.currentTimeMillis();
                previewFramePosAnchorMs = -1;
                previewBuiltSafe = backSafe2;
            previewBuiltExtMode = StartLogic
                    .playerTestExtensionMode(ptCfg(), backSafe2,
                            previewSwAudio,
                            previewAudioMime, true);
                resetPreviewIncidentFlags();
                previewPassthroughOff = backPassthroughOff2;
                previewForceStereo = backForceStereo2;
                previewTunnelingOff = backTunnelingOff2;
                previewVideoSw = StartLogic.videoSwFor(
                        store.setting("video_decoder", "Auto"),
                        backVideoSw2 || Learn.learnedVideoSw(
                                store, it.key()));
                previewBuiltVideoSw = backVideoSw2;
                previewPassthrough =
                        store.settingBool("passthrough", false)
                                && !previewPassthroughOff;
                previewItem = it;
                previewKey = it.key();
                previewUrl = backUrl;
                previewRendered = backRendered;
                if (backRendered) hidePreviewStaleCover();
                else showPreviewStaleCover();
                previewCarriedRendered = backRendered;
                previewRenderedAtMs = backRendered
                        ? System.currentTimeMillis() : 0;
                seedPreviewDropState(backDrop2[0],
                        backDrop2[1], backDrop2[2],
                        backDropFlags2[0], backDropFlags2[1],
                        backDropFlags2[2], backDrop2[3],
                        backDropWindow2, backDropFlags2[3],
                        backDropFlags2[4]);
                previewDropSeeded = false;
                previewReadyAtMs = backReadyOnce
                        ? System.currentTimeMillis() : 0;
                previewReady = back.getPlaybackState()
                        == androidx.media3.common.Player
                                .STATE_READY;
                previewReadyOnce = previewReady
                        || backReadyOnce;
                previewWorkedThisOpen = previewWorkedThisOpen
                        || Learn.workedBefore(store, it.key());
                previewInRebuffer = back.getPlaybackState()
                        == androidx.media3.common.Player
                                .STATE_BUFFERING
                        && previewReadyOnce;
                addPreviewListener(back);
                if (previewSurface != null)
                    previewPlayer.setVideoSurfaceView(previewSurface);
                applyPreviewAspect();
                applyPreviewTrackPrefs(it);
                back.setVolume(previewMutedEffective() ? 0f : 1f);
                try { back.setPlaybackSpeed(
                        StartLogic.initialSpeed()); }
                catch (Exception ignored) { }
                back.play();
                ui.removeCallbacks(previewTimeout);
                if (!backRendered || !previewReadyOnce)
                    armPreviewTimeoutRemaining(
                            Math.max(0, previewZapElapsedMs()));
                else previewTimeoutDeadlineMs = 0;
                ui.removeCallbacks(previewStallCheck);
                updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
                if (previewDropPending) {
                    final String pendingKey = it.key();
                    ui.postDelayed(() ->
                            refirePreviewDropLadder(
                                    pendingKey), 500);
                }
            } else if (backMp != null && !backMpLive) {
                // Dead/reset Built-in: listeners alone sit
                // dead (no onPrepared, no timeout/stall).
                // Restart preview on the same instance.
                previewMp = backMp;
                previewItem = it;
                previewKey = "";
                previewClickKey = it.key();
                previewEngineOverrideKey = it.key();
                previewEngineOverride = Learn.ENGINE_BUILTIN;
                startPreview(it);
            } else if (backMp != null) {
                previewMp = backMp;
                previewMpPrepared = backMpPrepared;
                previewMpLive = backMpLive;
                previewRendered = backRendered;
                if (backRendered) hidePreviewStaleCover();
                else showPreviewStaleCover();
                previewCarriedRendered = backRendered;
                previewRenderedAtMs = backRendered
                        ? System.currentTimeMillis() : 0;
                seedPreviewDropState(backDrop2[0],
                        backDrop2[1], backDrop2[2],
                        backDropFlags2[0], false,
                        backDropFlags2[2], backDrop2[3],
                        backDropWindow2, backDropFlags2[3],
                        backDropFlags2[4]);
                previewDropSeeded = false;
                previewReadyAtMs = backReadyOnce
                        ? System.currentTimeMillis() : 0;
                previewReady = backMpPrepared;
                previewReadyOnce = backMpPrepared
                        || backReadyOnce;
                previewWorkedThisOpen = previewWorkedThisOpen
                        || Learn.workedBefore(store, it.key());
                previewEngine = Learn.ENGINE_BUILTIN;
                previewEngineOverrideKey = it.key();
                previewEngineOverride = Learn.ENGINE_BUILTIN;
                for (int k = 0; k < previewFmtTried.length; k++)
                    previewFmtTried[k] = false;
                resetPreviewIncidentFlags();
                resetPreviewMaterialDefaults(it.key());
                previewFrozenFormDone = backFrozenForm2;
                previewBuiltinFrozenStepDone =
                        backBuiltinFrozenStep2;
                previewPinnedFmt = backPinnedFmt2;
                if (backRendered && previewPinnedFmt < 0)
                    previewPinnedFmt = previewFmt;
                previewItem = it;
                previewKey = it.key();
                previewUrl = backUrl;
                attachPreviewMpListeners(backMp);
                if (backMpPrepared) selectPreviewBuiltInTracks(backMp);
                if (previewSurface != null) try {
                    backMp.setSurface(
                            previewSurface.getHolder().getSurface());
                } catch (Exception ignored) { }
                if (backMpPrepared) {
                    float v = previewMutedEffective() ? 0f : 1f;
                    try { backMp.setVolume(v, v); }
                    catch (Exception ignored) { }
                    applyPreviewMpSpeed(backMp);
                    try { backMp.start(); }
                    catch (Exception ignored) { }
                } // preparing: onPrepared starts it
                ui.removeCallbacks(previewTimeout);
                if (!backRendered || !previewReadyOnce)
                    armPreviewTimeoutRemaining(
                            Math.max(0, previewZapElapsedMs()));
                else previewTimeoutDeadlineMs = 0;
                ui.removeCallbacks(previewStallCheck);
                updatePreviewChip();
            ui.postDelayed(previewStallCheck, 2000);
            }
            playError("Could not open player", e);
        }
    }


    // ---------- Account import / export ----------
    // Format: {"accounts":[{"name":"..","server":"..","user":"..","pass":"..","m3u":".."}]}
    private static final int REQ_EXPORT = 41, REQ_IMPORT = 42;

    /** File pickers may not exist on some TV boxes: never crash. */
    private void launchForResult(Intent i, int req) {
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            if (pendingExportPass != null) {
                java.util.Arrays.fill(pendingExportPass, '\0');
                pendingExportPass = null;
            }
            Toast.makeText(this,
                    "No file picker on this device — install a file "
                            + "manager, or use another device to import",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void exportAccounts() {
        if (store.accounts().isEmpty()) {
            Toast.makeText(this, "No account to export",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Ui.dialog(this).setTitle("Export accounts")
                .setItems(new String[]{
                        "🔒 Password-encrypted export (recommended)",
                        "Plain export (passwords readable in file)"},
                        (d, w) -> {
                            if (w == 0) promptPassword(
                                    "Export password (4+ characters)",
                                    pass -> {
                                        pendingExportPass = pass;
                                        launchExportAccounts();
                                    });
                            else {
                                pendingExportPass = null;
                                Ui.dialog(this)
                                        .setTitle("Plain export")
                                        .setMessage("The file contains "
                                                + "plain-text passwords. "
                                                + "Keep it private and "
                                                + "delete it when done.")
                                        .setPositiveButton("Export",
                                                (d2, w2) ->
                                                        launchExportAccounts())
                                        .setNegativeButton("Cancel", null)
                                        .show();
                            }
                        })
                .setNegativeButton("Cancel", null).show();
    }

    private void launchExportAccounts() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "egymayor-accounts.json");
        launchForResult(i, REQ_EXPORT);
    }

    private void promptPassword(String title,
            Ui.CharAction ok) {
        EditText in = Ui.field(this, "Password (long-press to show)", true);
        Ui.dialog(this).setTitle(title).setView(in)
                .setPositiveButton("OK", (d, w) -> {
                    String pw = in.getText().toString();
                    if (pw.length() < 4) {
                        Toast.makeText(this,
                                "Password must be at least 4 characters",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ok.run(pw.toCharArray());
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void importAccounts() {
        Ui.dialog(this).setTitle("Import")
                .setItems(new String[]{"Accounts file (JSON, "
                                + "plain or encrypted)",
                                "Local M3U playlist file"},
                        (d, w) -> {
                            if (w == 0) importAccountsFile();
                            else importLocalM3u();
                        }).show();
    }

    private void importAccountsFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        launchForResult(i, REQ_IMPORT);
    }

    private static final int REQ_IMPORT_M3U = 45;

    private void importLocalM3u() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        // Guarded like every other picker: a TV box with
        // no file manager crashed here (ActivityNotFound).
        launchForResult(i, REQ_IMPORT_M3U);
    }

    private String readUriText(android.net.Uri uri, int cap) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                getContentResolver().openInputStream(uri),
                StandardCharsets.UTF_8))) {
            char[] buf = new char[8192]; int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > cap) throw new Exception("File too big");
            }
        }
        return sb.toString();
    }

    /** Accounts text may be a BackupCrypto envelope: prompt + decrypt. */
    private void handleAccountsText(String text) {
        if (BackupCrypto.isEncrypted(text)) {
            ui.post(() -> promptPassword("Encrypted file — enter password",
                    pass -> new Thread(() -> {
                        try {
                            String plain = BackupCrypto.decrypt(text, pass);
                            java.util.List<Account> list =
                                    parseAccounts(plain);
                            ui.post(() -> pickImported(list));
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this,
                                    "Could not decrypt (wrong password?)",
                                    Toast.LENGTH_LONG).show());
                        } finally {
                            java.util.Arrays.fill(pass, '\0');
                        }
                    }, "import-dec").start()));
            return;
        }
        try {
            java.util.List<Account> list = parseAccounts(text);
            ui.post(() -> pickImported(list));
        } catch (Exception e) {
            ui.post(() -> Toast.makeText(this,
                    "Import failed: not a valid accounts file ("
                            + e.getMessage() + ")",
                    Toast.LENGTH_LONG).show());
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) {
            if (req == REQ_EXPORT && pendingExportPass != null) {
                java.util.Arrays.fill(pendingExportPass, '\0');
                pendingExportPass = null;
            }
            return;
        }
        android.net.Uri uri = data.getData();
        if (req == REQ_EXPORT) {
            final char[] pass = pendingExportPass;
            pendingExportPass = null;
            new Thread(() -> {
                try {
                    JSONObject root = new JSONObject();
                    JSONArray arr = new JSONArray();
                    for (Account a : store.accounts()) {
                        JSONObject o = new JSONObject();
                        o.put("name", a.name); o.put("server", a.server);
                        o.put("user", a.user); o.put("pass", a.pass);
                        o.put("m3u", a.m3u);
                        arr.put(o);
                    }
                    root.put("accounts", arr);
                    String out = root.toString(2);
                    if (pass != null) out = BackupCrypto.encrypt(out, pass);
                    try (OutputStream os =
                            getContentResolver().openOutputStream(uri)) {
                        os.write(out.getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> Toast.makeText(this,
                            "Exported " + store.accounts().size()
                                    + " account(s)"
                                    + (pass != null
                                            ? " (password-encrypted)."
                                            : ". It contains plain-text "
                                                    + "passwords — keep it "
                                                    + "private."),
                            Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Export failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                } finally {
                    if (pass != null) java.util.Arrays.fill(pass, '\0');
                }
            }, "export").start();
        } else if (req == REQ_IMPORT) {
            new Thread(() -> {
                try {
                    handleAccountsText(readUriText(uri, 1_000_000));
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Import failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "import").start();
        } else if (req == REQ_IMPORT_M3U) {
            new Thread(() -> {
                try {
                    String display = "playlist.m3u";
                    try (android.database.Cursor c = getContentResolver()
                            .query(uri, null, null, null, null)) {
                        if (c != null && c.moveToFirst()) {
                            int idx = c.getColumnIndex(
                                    android.provider.OpenableColumns
                                            .DISPLAY_NAME);
                            if (idx >= 0 && c.getString(idx) != null)
                                display = c.getString(idx);
                        }
                    } catch (Exception ignored) { }
                    String safe = display.replaceAll("[^A-Za-z0-9._-]", "_");
                    if (safe.isEmpty()) safe = "playlist.m3u";
                    java.io.File dir = new java.io.File(getFilesDir(),
                            "playlists");
                    if (!dir.exists()) dir.mkdirs();
                    // Deterministic content-addressed copy: importing
                    // the same file again updates the same account
                    // instead of piling up timestamped duplicates.
                    java.io.File tmp = new java.io.File(dir,
                            ".import-" + System.nanoTime() + ".tmp");
                    long total = 0;
                    java.security.MessageDigest md =
                            java.security.MessageDigest.getInstance("SHA-256");
                    try (java.io.InputStream in =
                            getContentResolver().openInputStream(uri);
                         OutputStream os =
                            new java.io.FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) {
                            total += n;
                            if (total > 64L * 1024 * 1024)
                                throw new Exception("Playlist file too big");
                            md.update(buf, 0, n);
                            os.write(buf, 0, n);
                        }
                    }
                    StringBuilder hex = new StringBuilder();
                    for (byte b : md.digest())
                        hex.append(String.format(
                                java.util.Locale.US, "%02x", b));
                    java.io.File dst = new java.io.File(dir,
                            hex.substring(0, 16) + "-" + safe);
                    if (dst.exists()) tmp.delete();
                    else if (!tmp.renameTo(dst)) {
                        tmp.delete();
                        throw new Exception("Could not save playlist file");
                    }
                    Account a = new Account();
                    a.name = display.replaceAll(
                            "(?i)\\.(m3u8?|txt)$", "");
                    if (a.name.trim().isEmpty()) a.name = "Local playlist";
                    // Api reads file:// M3U accounts from local storage.
                    a.m3u = "file://" + dst.getAbsolutePath();
                    Account saved = store.upsertAccount(a);
                    serverFormats.remove(saved.id);
                    ui.post(() -> useImported(saved));
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "M3U import failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "import-m3u").start();
        } else if (req == REQ_EXPORT_BK) {
            new Thread(() -> {
                try {
                    try (OutputStream os =
                            getContentResolver().openOutputStream(uri)) {
                        os.write(backupJson().toString(2)
                                .getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> Toast.makeText(this,
                            "Exported " + store.favs.size()
                                    + " favourite(s) and "
                                    + store.history().size()
                                    + " history entries. No server, "
                                    + "username or password in the file.",
                            Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Export failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "export-bk").start();
        } else if (req == REQ_IMPORT_BK) {
            new Thread(() -> {
                try {
                    handleBackupText(readUriText(uri, 2_000_000));
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Import failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "import-bk").start();
        }
    }

    /** JSON null / "null" literal -> absent (org.json
     *  optString stringifies JSONObject.NULL to "null"). */
    private static String cleanJson(String v) {
        return v == null || "null".equalsIgnoreCase(v.trim())
                ? "" : v;
    }

    static java.util.List<Account> parseAccounts(String json) throws Exception {
        String text = json.trim();
        JSONArray arr;
        if (text.startsWith("[")) {
            arr = new JSONArray(text); // bare array of accounts
        } else {
            JSONObject root = new JSONObject(text);
            arr = root.optJSONArray("accounts");
            if (arr == null) { // tolerate a single bare account object
                arr = new JSONArray(); arr.put(root);
            }
        }
        java.util.List<Account> out = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Account a = new Account();
            a.name = cleanJson(o.optString("name", ""));
            if (a.name.trim().isEmpty()) a.name = "Imported account";
            a.server = cleanJson(o.optString("server",
                    o.optString("host", "")));
            a.user = cleanJson(o.optString("user",
                    o.optString("username", "")));
            // Password is never cleaned: "null" may be it.
            a.pass = o.optString("pass", o.optString("password", ""));
            if (JSONObject.NULL.equals(o.opt("pass"))
                    && JSONObject.NULL.equals(o.opt("password")))
                a.pass = "";
            a.m3u = cleanJson(o.optString("m3u",
                    o.optString("url", "")));
            if (a.isM3u() || (a.server.length() > 0 && a.user.length() > 0)) out.add(a);
        }
        if (out.isEmpty()) throw new Exception("no usable accounts in file");
        return out;
    }

    private void pickImported(java.util.List<Account> list) {
        invalidateEpisodes();
        java.util.List<Account> saved = new ArrayList<>();
        for (Account a : list) {
            Servers.Group g = Servers.groupFor(this, a);
            if (g != null && NameLogic.isVariant(a.name, g.id)) {
                java.util.List<String> taken = new ArrayList<>();
                for (Account o : store.accounts()) taken.add(o.name);
                a.name = NameLogic.unique(g.id, taken);
            }
            Account sv = store.upsertAccount(a);
            serverFormats.remove(sv.id); // imported server
            saved.add(sv);
        }
        if (saved.size() == 1) { useImported(saved.get(0)); return; }
        String[] labels = new String[saved.size() + 1];
        labels[0] = "All accounts combined (" + saved.size() + " imported)";
        for (int i = 0; i < saved.size(); i++)
            labels[i + 1] = saved.get(i).name + "  ·  "
                    + (saved.get(i).isM3u() ? "M3U"
                            : Servers.mask(saved.get(i).server));
        Ui.dialog(this)
                .setTitle("Imported " + saved.size() + " accounts — open which?")
                .setItems(labels, (d, w) -> {
                    if (w == 0) {
                        allMode = true; store.setActiveId("all");
                        selCat = null; selSpecial = 0;
                        clearSavedHomeState();
                        acct = store.account();
                        Toast.makeText(this, "Imported " + saved.size() + " accounts",
                                Toast.LENGTH_SHORT).show();
                        showHome(true);
                        loadCatalogue(false, saved);
                    } else useImported(saved.get(w - 1));
                }).show();
    }

    private void useImported(Account a) {
        invalidateEpisodes();
        allMode = false;
        selCat = null; selSpecial = 0; clearSavedHomeState();
        acct = a;
        store.setActiveId(a.id);
        Toast.makeText(this, "Imported account: " + a.name, Toast.LENGTH_SHORT).show();
        showHome(true);
        loadCatalogue(false,
                java.util.Collections.singletonList(a));
    }


    // ---------- History + favourites backup ----------
    // Privacy format: keys are "<fingerprint>:kind:id" where the
    // fingerprint is a truncated SHA-256 of server+user (or the M3U
    // address). No server/user/pass/URL is written. Old files with
    // raw account ids (or bare kind:id) still import. Import merges;
    // nothing existing is removed.
    private static final int REQ_EXPORT_BK = 43, REQ_IMPORT_BK = 44;

    private String nameForKey(String key) {
        for (Store.Hist h : store.history()) if (h.key.equals(key)) return h.name;
        Item it = itemForKey(key);
        return it == null ? "" : it.name;
    }

    /** Privacy fingerprint for an account: hash only, no credentials. */
    private static String fingerprint(Account a) {
        return Store.fingerprint(a);
    }

    /** acctId:kind:id -> fingerprint:kind:id for export. */
    private String fingerprintKey(String key) {
        if (QuranLogic.isQuranKey(key)) return key; // account-free
        String[] parts = key.split(":", 3);
        if (parts.length == 3) {
            for (Account a : store.accounts())
                if (a.id.equals(parts[0]))
                    return fingerprint(a) + ":" + parts[1] + ":" + parts[2];
            return key; // unknown account: leave (imports will skip it)
        }
        if (parts.length == 2 && acct != null)
            return fingerprint(acct) + ":" + parts[0] + ":" + parts[1];
        return key;
    }

    private JSONObject backupJson() throws Exception {
        JSONObject root = new JSONObject();
        root.put("format", "fingerprint-v1");
        JSONArray favs = new JSONArray();
        for (String k : store.favsSnapshot()) {
            JSONObject o = new JSONObject();
            o.put("key", fingerprintKey(k)); o.put("name", nameForKey(k));
            o.put("kind", kindOf(k));
            favs.put(o);
        }
        root.put("favourites", favs);
        JSONArray hist = new JSONArray();
        for (Store.Hist h : store.history()) {
            JSONObject o = new JSONObject();
            o.put("key", fingerprintKey(h.key));
            o.put("name", h.name); o.put("kind", h.kind);
            o.put("pos", store.resume(h.key));
            o.put("watched", store.watched.contains(h.key));
            o.put("at", h.at);
            hist.put(o);
        }
        root.put("history", hist);
        JSONObject settings = new JSONObject();
        for (java.util.Map.Entry<String, Object> e
                : store.exportSettings().entrySet())
            settings.put(e.getKey(), e.getValue());
        root.put("settings", settings);
        return root;
    }

    private static int kindOf(String key) {
        String[] p = key.split(":", 3);
        try {
            return p.length == 3 ? Integer.parseInt(p[1])
                    : p.length == 2 ? Integer.parseInt(p[0]) : 0;
        } catch (Exception e) { return 0; }
    }

    private void exportBackup() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "egymayor-backup.json");
        launchForResult(i, REQ_EXPORT_BK);
    }

    private void importBackup() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        launchForResult(i, REQ_IMPORT_BK);
    }

    /** Backup text may be encrypted; unknown fingerprint gets a picker. */
    private void handleBackupText(String text) {
        if (BackupCrypto.isEncrypted(text)) {
            ui.post(() -> promptPassword("Encrypted file — enter password",
                    pass -> new Thread(() -> {
                        try {
                            handleBackupText(
                                    BackupCrypto.decrypt(text, pass));
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this,
                                    "Could not decrypt (wrong password?)",
                                    Toast.LENGTH_LONG).show());
                        } finally {
                            java.util.Arrays.fill(pass, '\0');
                        }
                    }, "import-bk-dec").start()));
            return;
        }
        java.util.Set<String> unknown;
        try {
            unknown = unknownFingerprints(text);
        } catch (Exception e) {
            ui.post(() -> Toast.makeText(this,
                    "Import failed: not a valid backup file ("
                            + e.getMessage() + ")",
                    Toast.LENGTH_LONG).show());
            return;
        }
        if (unknown.size() == 1 && !store.accounts().isEmpty()) {
            String fp = unknown.iterator().next();
            java.util.List<Account> list = store.accounts();
            String[] labels = new String[list.size() + 1];
            for (int i = 0; i < list.size(); i++)
                labels[i] = "Use account: " + list.get(i).name;
            labels[list.size()] = "Skip those entries";
            ui.post(() -> Ui.dialog(this)
                    .setTitle("Backup is from an unknown account")
                    .setMessage("Which account on this box should its "
                            + "favourites/history belong to?")
                    .setItems(labels, (d, w) -> {
                        java.util.Map<String, String> override =
                                new java.util.HashMap<>();
                        override.put(fp, w < list.size()
                                ? list.get(w).id : "");
                        runApplyBackup(text, override);
                    }).show());
            return;
        }
        runApplyBackup(text, null);
    }

    private void runApplyBackup(String json,
            java.util.Map<String, String> override) {
        new Thread(() -> {
            try {
                String result = applyBackup(json, override);
                ui.post(() -> {
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                    if (acct != null && screen == SCR_HOME) {
                        refreshCats(); refreshItems();
                    }
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this,
                        "Import failed: not a valid backup file ("
                                + e.getMessage() + ")",
                        Toast.LENGTH_LONG).show());
            }
        }, "import-bk-apply").start();
    }

    /** Fingerprints in the file that match no account on this box. */
    private java.util.Set<String> unknownFingerprints(String json)
            throws Exception {
        java.util.Set<String> known = new java.util.HashSet<>();
        for (Account a : store.accounts()) {
            known.add(fingerprint(a));
            known.add(a.id); // old-format raw ids
        }
        JSONObject root = new JSONObject(json.trim());
        java.util.Set<String> unknown = new java.util.HashSet<>();
        java.util.List<String> keys = new ArrayList<>();
        JSONArray favs = root.optJSONArray("favourites");
        if (favs == null) favs = root.optJSONArray("favorites");
        if (favs != null) for (int i = 0; i < favs.length(); i++) {
            Object e = favs.opt(i);
            keys.add(e instanceof JSONObject
                    ? ((JSONObject) e).optString("key")
                    : String.valueOf(e));
        }
        JSONArray hist = root.optJSONArray("history");
        if (hist != null) for (int i = 0; i < hist.length(); i++) {
            JSONObject o = hist.optJSONObject(i);
            if (o != null) keys.add(o.optString("key"));
        }
        for (String k : keys) {
            // Quran keys are account-free: "quran" is not
            // an unknown account fingerprint, and asking
            // which account they belong to was wrong.
            if (QuranLogic.isQuranKey(k)) continue;
            String[] parts = k.split(":", 3);
            if (parts.length == 3 && !known.contains(parts[0]))
                unknown.add(parts[0]);
        }
        return unknown;
    }

    /**
     * Remap an imported key to a local account id. Returns null to
     * skip (unknown fingerprint / user chose skip).
     */
    private String remapKey(String key,
            java.util.Map<String, String> fpToId,
            java.util.Set<String> localIds,
            java.util.Map<String, String> override) {
        if (QuranLogic.isQuranKey(key)) return key; // account-free
        String[] parts = key.split(":", 3);
        if (parts.length == 2) { // old bare kind:id -> active account
            return acct == null ? key : acct.id + ":" + key;
        }
        if (parts.length != 3) return null;
        String id = fpToId.get(parts[0]);
        if (id == null && localIds.contains(parts[0])) id = parts[0];
        if (id == null && override != null
                && override.containsKey(parts[0]))
            id = override.get(parts[0]);
        if (id == null || id.isEmpty()) return null;
        return id + ":" + parts[1] + ":" + parts[2];
    }

    private String applyBackup(String json,
            java.util.Map<String, String> override) throws Exception {
        JSONObject root = new JSONObject(json.trim());
        // Parse EVERYTHING fallible before mutating: the
        // accounts block used to parse last, so a bad
        // accounts array failed the import AFTER favs/
        // history/settings/resume had already applied.
        java.util.List<Account> fileAccounts = null;
        if (root.optJSONArray("accounts") != null)
            fileAccounts = parseAccounts(json);
        java.util.Map<String, String> fpToId = new java.util.HashMap<>();
        java.util.Set<String> localIds = new java.util.HashSet<>();
        for (Account a : store.accounts()) {
            fpToId.put(fingerprint(a), a.id);
            localIds.add(a.id);
        }
        int favAdded = 0, histAdded = 0, skipped = 0;
        java.util.Set<String> newFavs = new java.util.HashSet<>();
        JSONArray favs = root.optJSONArray("favourites");
        if (favs == null) favs = root.optJSONArray("favorites");
        if (favs != null) for (int i = 0; i < favs.length(); i++) {
            Object e = favs.opt(i);
            String raw = e instanceof JSONObject
                    ? ((JSONObject) e).optString("key")
                    : String.valueOf(e);
            if (raw.length() == 0) continue;
            String k = remapKey(raw, fpToId, localIds, override);
            if (k == null) { skipped++; continue; }
            if (!store.favs.contains(k)) { newFavs.add(k); favAdded++; }
        }
        java.util.Set<String> newWatched = new java.util.HashSet<>();
        java.util.Map<String, Long> resumeWrites =
                new java.util.HashMap<>();
        java.util.List<Store.Hist> merged = store.history();
        java.util.Set<String> have = new java.util.HashSet<>();
        for (Store.Hist h : merged) have.add(h.key);
        JSONArray hist = root.optJSONArray("history");
        if (hist != null) for (int i = 0; i < hist.length(); i++) {
            JSONObject o = hist.optJSONObject(i);
            if (o == null) continue;
            String raw = o.optString("key");
            if (raw.length() == 0) continue;
            String k = remapKey(raw, fpToId, localIds, override);
            if (k == null) { skipped++; continue; }
            if (o.optBoolean("watched")) newWatched.add(k);
            long pos = o.optLong("pos");
            if (pos > 0 && store.resume(k) == 0)
                resumeWrites.put(k, pos); // applied at the end
            if (!have.contains(k)) {
                Store.Hist h = new Store.Hist();
                h.key = k; h.name = o.optString("name");
                h.kind = o.optInt("kind", kindOf(k)); h.at = o.optLong("at");
                merged.add(h); have.add(k); histAdded++;
            }
        }
        JSONObject settings = root.optJSONObject("settings");
        if (settings != null) {
            java.util.Map<String, Object> in = new java.util.HashMap<>();
            java.util.Iterator<String> it = settings.keys();
            while (it.hasNext()) { String k = it.next(); in.put(k, settings.opt(k)); }
            store.importSettings(in);
            cachedUiSize = null;
            invalidateColsCache();
        }
        java.util.Collections.sort(merged,
                (a, b) -> Long.compare(b.at, a.at));
        store.saveHistory(merged);
        store.mergeFavsWatched(newFavs, newWatched);
        for (java.util.Map.Entry<String, Long> e
                : resumeWrites.entrySet())
            store.setResume(e.getKey(), e.getValue(), 0);
        ui.post(this::invalidateEpisodes); // imported state
        // A combined old file may also carry accounts:
        // import ALL of them (was: first only, and only
        // when no account existed; the rest silently
        // dropped while the toast counted them).
        String extra = "";
        if (fileAccounts != null && !fileAccounts.isEmpty()) {
            Account first = null;
            for (Account a : fileAccounts) {
                Servers.Group g = Servers.groupFor(this, a);
                if (g != null && NameLogic.isVariant(a.name, g.id)) {
                    java.util.List<String> taken = new ArrayList<>();
                    for (Account o : store.accounts())
                        taken.add(o.name);
                    a.name = NameLogic.unique(g.id, taken);
                }
                Account sv = store.upsertAccount(a);
                serverFormats.remove(sv.id);
                if (first == null) first = sv;
            }
            if (acct == null && first != null) {
                acct = first;
                store.setActiveId(first.id);
            }
            extra = " Imported " + fileAccounts.size()
                    + " account(s) from the file.";
        }
        return "Imported " + favAdded + " favourite(s) and " + histAdded
                + " history entr" + (histAdded == 1 ? "y" : "ies")
                + (skipped > 0 ? ". Skipped " + skipped
                        + " entr" + (skipped == 1 ? "y" : "ies")
                        + " from unknown account(s)" : "")
                + ". Nothing already on this box was removed." + extra;
    }

    // ---------- Settings ----------
    // 11 cards, one screen, no scroll (Ahmed Fix all):
    // Players, Player test, Buffer, Languages, Default
    // aspect, Sort, Home & layout, Error log, Advanced,
    // Data, and Updates pinned bottom-right last in
    // every layout (spacer cell before it when the grid
    // has a spare cell). Removed as cards: automatic update
    // (in Updates), stream format / playback speed (auto
    // / player-owned, no setting), About, Reset dead
    // (dead detection disabled). Every other old setting
    // lives in exactly one merged dialog below.
    private void showDialogAt(
            android.app.AlertDialog.Builder b, int sel) {
        android.app.AlertDialog d = Ui.showCyclic(b);
        android.widget.ListView lv = d.getListView();
        if (lv != null && lv.getAdapter() != null
                && sel > 0
                && sel < lv.getAdapter().getCount())
            lv.setSelection(sel);
    }

    /** Short Player test card value (full label is the
     *  dialog title): preset, plus Custom when custom
     *  switches override it. */
    private String playerTestCardValue() {
        String[] cfg = ptCfg();
        boolean custom = !"auto".equals(cfg[1])
                || !"auto".equals(cfg[2])
                || !"auto".equals(cfg[3])
                || !"auto".equals(cfg[4])
                || !"auto".equals(cfg[5])
                || "off".equals(cfg[6])
                || "on".equals(cfg[7]);
        if ("current".equals(cfg[0]))
            return custom ? "Custom" : "Current";
        return playerTestPresetDisplay(cfg[0])
                + (custom ? " + custom" : "");
    }

    private String versionLabel() {
        return "v" + versionName()
                + (Updater.isDevBuild(this) ? " DEV" : "");
    }

    private void settingsDialog() {
        if (screen != SCR_SETTINGS) {
            settingsReturn = screen;
            if (screen == SCR_HOME) saveHomeState();
            stopPreview(true);
        }
        screen = SCR_SETTINGS;
        String[] cards = {
            "Players: L " + engineForKind(0, false)
                    + " · M " + engineForKind(1, false)
                    + " · S " + engineForKind(2, false),
            "Player test: " + playerTestCardValue(),
            "Buffer: " + StartLogic.bufferLabel(
                    store.setting("buffer_cushion_ms", ""),
                    Learn.learnedCushionMs(store, "", "")),
            "Languages: Audio " + store.setting("audio_lang", "ar")
                    + " · Sub " + store.setting("text_lang", "ar"),
            "Aspect: " + AspectLogic.normalize(
                    store.setting("aspect",
                            AspectLogic.DEFAULT)),
            "Sort: " + store.setting("sort",
                    "Provider order"),
            "Home: "
                    + (store.settingBool("dashboard", false)
                            ? "Dashboard" : "Lists")
                    + " · " + store.setting("layout", "Grid"),
            "Error log",
            "Advanced",
            "Data: History · favourites",
            "Updates: " + Updater.channelLabel(this)
                    + (Updater.isDevBuild(this) ? " DEV" : ""),
        };
        LinearLayout root = col();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button back = Ui.button(this, "← Back");
        back.setOnClickListener(v -> leaveSettings());
        bar.addView(back);
        TextView head = Ui.text(this, "Settings", 20, Ui.TXT, true);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.leftMargin = Ui.dp(this, 16); hlp.gravity = Gravity.CENTER_VERTICAL;
        bar.addView(head, hlp);
        TextView sver = Ui.text(this, versionLabel(), 12,
                Ui.FAINT, true);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.leftMargin = Ui.dp(this, 10); svlp.gravity = Gravity.CENTER_VERTICAL;
        bar.addView(sver, svlp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = Ui.dp(this, 8);
        root.addView(bar, blp);
        // Grid, one screen, no scroll: TV / landscape
        // stays 4 columns x 3 rows (never decreased),
        // portrait 2-4 cols by width. Cards compact
        // height, not stretched to fill the screen.
        float density = getResources().getDisplayMetrics().density;
        int widthDp = (int) (getResources().getDisplayMetrics().widthPixels
                / density);
        int heightDp = (int) (getResources().getDisplayMetrics().heightPixels
                / density);
        final int cols = StartLogic.settingsCols(
                widthDp, heightDp);
        // Display cells: other cards in order, spacer
        // cell(s), then Updates in the final cell, so it
        // sits bottom-right last in 4x3, 3x4 and 2x6.
        final int cells = StartLogic.settingsGridCells(
                cards.length, cols);
        final String[] labels = new String[cells];
        for (int i = 0; i < cells; i++)
            labels[i] = StartLogic.settingsSpacerCell(
                    i, cards.length, cols) ? ""
                    : cards[i < cards.length - 1 ? i
                            : cards.length - 1];
        final int rows = cells / cols;
        // Compact cards, never stretched: max 84dp,
        // shrink only to fit short screens.
        final int cardHdp = StartLogic
                .settingsCardHeightDp(heightDp, rows);
        int colWdp = widthDp / cols;
        final float titleSp = colWdp >= 220 ? 16f
                : colWdp >= 170 ? 15f
                : colWdp >= 140 ? 14f : 12.5f;
        android.widget.GridView list = new android.widget.GridView(this);
        Ui.smoothList(list);
        list.setNumColumns(cols);
        list.setBackgroundColor(Ui.BG);
        list.setHorizontalSpacing(Ui.dp(this, 10));
        list.setVerticalSpacing(Ui.dp(this, 8));
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, labels) {
            @Override public boolean areAllItemsEnabled() {
                return false;
            }
            @Override public boolean isEnabled(int pos) {
                return !StartLogic.settingsSpacerCell(
                        pos, cards.length, cols);
            }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout card; TextView title, value;
                if (convert instanceof LinearLayout
                        && ((LinearLayout) convert).getChildCount() == 2) {
                    card = (LinearLayout) convert;
                    title = (TextView) card.getChildAt(0);
                    value = (TextView) card.getChildAt(1);
                } else {
                    card = new LinearLayout(getContext());
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setGravity(Gravity.CENTER_VERTICAL);
                    card.setBackground(Ui.focusBg(getContext()));
                    card.setPadding(Ui.dp(getContext(), 14), Ui.dp(getContext(), 8),
                            Ui.dp(getContext(), 14), Ui.dp(getContext(), 8));
                    title = new TextView(getContext());
                    title.setTextColor(Ui.TXT);
                    title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    title.setMaxLines(1);
                    value = new TextView(getContext());
                    value.setTextColor(Ui.DIM);
                    value.setMaxLines(2);
                    card.addView(title); card.addView(value);
                }
                card.setLayoutParams(new android.widget.AbsListView
                        .LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                Ui.dp(getContext(), cardHdp)));
                title.setTextSize(titleSp);
                value.setTextSize(titleSp - 1);
                card.setClickable(false); card.setFocusable(false);
                title.setClickable(false); title.setFocusable(false);
                value.setClickable(false); value.setFocusable(false);
                boolean spacer = StartLogic
                        .settingsSpacerCell(pos,
                                cards.length, cols);
                // Recycled cards must not keep a real
                // card's background on the spacer (or
                // lose it coming back).
                card.setBackground(spacer ? null
                        : Ui.focusBg(getContext()));
                card.setImportantForAccessibility(spacer
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                String label = spacer ? "" : getItem(pos);
                int colon = label.indexOf(": ");
                if (colon > 0) {
                    title.setText(label.substring(0, colon));
                    value.setText(label.substring(colon + 2));
                    value.setVisibility(View.VISIBLE);
                } else {
                    title.setText(label);
                    value.setVisibility(View.GONE);
                }
                return card;
            }
        });
        View topSpace = new View(this);
        root.addView(topSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        int gridHdp = rows * cardHdp + (rows - 1) * 8;
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, gridHdp)));
        View bottomSpace = new View(this);
        root.addView(bottomSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        Ui.contextClick(root, this::handleBack);
        setContentView(root);
        // Cyclic D-pad in the settings grid, every
        // direction wraps and skips the spacer, so the
        // order ends Data -> Updates -> Players; Back
        // key/button leaves to the parent screen.
        // Mouse/touch click selects, hover never does
        // (GridView item click only).
        list.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN)
                return false;
            int sel = list.getSelectedItemPosition();
            if (sel < 0) return false;
            int dir;
            if (key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                dir = StartLogic.SETTINGS_RIGHT;
            else if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT)
                dir = StartLogic.SETTINGS_LEFT;
            else if (key == android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                dir = StartLogic.SETTINGS_DOWN;
            else if (key == android.view.KeyEvent.KEYCODE_DPAD_UP)
                dir = StartLogic.SETTINGS_UP;
            else return false;
            Ui.selectInPlace(list, StartLogic
                    .settingsGridNext(sel, dir,
                            cards.length, cols));
            return true;
        });
        settingsSel = StartLogic.settingsGridSelection(
                settingsSel, cards.length, cols);
        Ui.selectInPlace(list, settingsSel);
        list.requestFocus();
        list.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener() {
                    @Override public void onItemSelected(
                            android.widget.AdapterView<?> p, View v,
                            int pos, long id) {
                        if (!StartLogic.settingsSpacerCell(
                                pos, cards.length, cols))
                            settingsSel = pos;
                    }
                    @Override public void onNothingSelected(
                            android.widget.AdapterView<?> p) { }
                });
        list.setOnItemClickListener((p, v, w, id) -> {
                    if (StartLogic.settingsSpacerCell(
                            w, cards.length, cols)) return;
                    settingsSel = w;
                    if (w == StartLogic.settingsUpdatesCell(
                            cards.length, cols)) {
                        updatesDialog(); return;
                    }
                    switch (w) {
                        case 0: playersDialog(); break;
                        case 1: playerTestDialog(); break;
                        case 2: pickBufferSetting(
                                this::settingsDialog); break;
                        case 3: languagesDialog(); break;
                        case 4: pickSetting("Default aspect",
                                "aspect",
                                new String[]{"Fill", "Fit"},
                                this::settingsDialog); break;
                        case 5: sortDialogFromSettings(); break;
                        case 6: homeLayoutDialog(); break;
                        case 7: showBugReport(); break;
                        case 8: advancedDialog(); break;
                        case 9: dataDialog(); break;
                    }
        });
    }

    /** Confirm with Cancel focused; Cancel/Back returns
     *  to the parent dialog, not bare Settings. */
    private void confirmBack(String title, String msg,
            String action, Runnable onYes, Runnable onBack) {
        android.app.AlertDialog d = Ui.dialog(this)
                .setTitle(title).setMessage(msg)
                .setPositiveButton(action,
                        (x, w) -> onYes.run())
                .setNegativeButton("Cancel",
                        (x, w) -> onBack.run())
                .create();
        d.setOnCancelListener(x -> onBack.run());
        d.show();
        android.widget.Button cancel = d.getButton(
                android.app.AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) cancel.requestFocus();
    }

    /** Updates: stable is automatic (forced), dev is a
     *  manual check only. */
    private void updatesDialog() {
        String[] opts = {
            "Version: " + versionLabel(),
            "Channel: " + Updater.channelLabel(this),
            "Stable updates: Automatic",
            "Last stable check: "
                    + Updater.lastCheckSummary(this),
            "Check stable update",
            "Check dev update",
        };
        showDialogAt(Ui.dialog(this).setTitle("Updates")
                .setItems(opts, (d, w) -> {
                    updatesSel = w;
                    if (w == 4) new Updater(this).check(true);
                    else if (w == 5)
                        new Updater(this).checkDev();
                    else updatesDialog();
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), updatesSel);
    }

    private void languagesDialog() {
        String[] opts = {
            "Preferred audio language: "
                    + store.setting("audio_lang", "ar"),
            "Preferred subtitle language: "
                    + store.setting("text_lang", "ar"),
        };
        showDialogAt(Ui.dialog(this).setTitle("Languages")
                .setItems(opts, (d, w) -> {
                    languagesSel = w;
                    if (w == 0) pickSetting(
                            "Preferred audio language",
                            "audio_lang",
                            new String[]{"ar", "en", "fr",
                                    "tr", "hi", "ur"},
                            this::languagesDialog);
                    else pickSetting(
                            "Preferred subtitle language",
                            "text_lang",
                            new String[]{"ar", "en", "fr",
                                    "tr", "hi", "ur", "off"},
                            this::languagesDialog);
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), languagesSel);
    }

    /** Player test: Reset first, then the presets
     *  (exact StartLogic keys), then custom switches.
     *  Selecting a preset resets custom to Auto, ladder
     *  On, learning Off. */
    private void playerTestDialog() {
        String[] cfg = ptCfg();
        String[] opts = StartLogic.playerTestMenuLabels(cfg);
        int customAt = StartLogic.PT_MENU_CUSTOM_AT;
        showDialogAt(Ui.dialog(this)
                .setTitle("Player test: "
                        + StartLogic.playerTestLabel(cfg))
                .setItems(opts, (d, w) -> {
                    playerTestSel = w;
                    if (w == 0) {
                        store.setSetting(StartLogic.PT_PRESET,
                                "current");
                        resetPlayerTestCustom();
                        onPlayerTestChanged();
                        playerTestDialog();
                    } else if (w == StartLogic
                            .PT_MENU_AUTO_AT) {
                        // Auto test needs a playing item:
                        // fullscreen Auto button runs it.
                        android.widget.Toast.makeText(this,
                                "Open a channel, press Auto, "
                                + "Run auto",
                                android.widget.Toast
                                        .LENGTH_LONG).show();
                        playerTestDialog();
                    } else if (w < customAt) {
                        store.setSetting(StartLogic.PT_PRESET,
                                StartLogic.PLAYER_TEST_PRESETS[
                                        w - StartLogic
                                                .PT_MENU_PRESET_AT]);
                        resetPlayerTestCustom();
                        onPlayerTestChanged();
                        playerTestDialog();
                    } else if (w == customAt) {
                        playerTestDialog();
                    } else {
                        playerTestCustomDialog(
                                w - customAt - 1);
                    }
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), playerTestSel);
    }

    private String playerTestPresetDisplay(String preset) {
        return StartLogic.playerTestPresetDisplay(preset);
    }

    private void resetPlayerTestCustom() {
        store.setSetting(StartLogic.PT_ENGINE, "auto");
        store.setSetting(StartLogic.PT_PLAYER, "auto");
        store.setSetting(StartLogic.PT_VIDEO, "auto");
        store.setSetting(StartLogic.PT_AUDIO, "auto");
        store.setSetting(StartLogic.PT_FORMAT, "auto");
        store.setSetting(StartLogic.PT_LADDER, "on");
        store.setSetting(StartLogic.PT_LEARNING, "off");
    }

    /** One custom switch: 0 player 1 video 2 audio
     *  3 format 4 ladder 5 learning. No Engine switch:
     *  Player test is Media3-only. */
    private void playerTestCustomDialog(int field) {
        // Settings is global (no current item/server):
        // Format offers every supported form; preview
        // and fullscreen filter the stored pick by the
        // item family and the server's allowed formats.
        // The fullscreen picker itself is filtered.
        String[] vals = StartLogic.PT_CUSTOM_VALUES[field];
        String[] labels = new String[vals.length];
        int checked = 0;
        String cur = ptCfg()[
                StartLogic.PT_CUSTOM_CFG_INDEX[field]];
        for (int i = 0; i < vals.length; i++) {
            labels[i] = StartLogic.playerTestValueLabel(
                    vals[i]);
            if (vals[i].equals(cur)) checked = i;
        }
        Ui.showCyclic(Ui.dialog(this)
                .setTitle(StartLogic.PT_CUSTOM_TITLES[field])
                .setSingleChoiceItems(labels, checked,
                        (d, w) -> {
                            store.setSetting(
                                    StartLogic.PT_CUSTOM_KEYS[
                                            field],
                                    vals[w]);
                            onPlayerTestChanged();
                            playerTestDialog();
                        })
                .setNegativeButton("Back",
                        (d, w) -> playerTestDialog()));
    }

    /** Advanced, grouped: playback / display / network
     *  & background / Quran. */
    private void advancedDialog() {
        String[] opts = {
            "— Playback —",
            "Player name (User-Agent): "
                    + store.setting("ua",
                            "EgyMayorStreamMuse"),
            "Decoder (audio): "
                    + StartLogic.decoderSettingLabel(
                            store.setting("decoder",
                                    StartLogic.DECODER_AUTO)),
            "Video decoder: " + StartLogic.videoDecoderLabel(
                    store.setting("video_decoder", "Auto")),
            "Audio passthrough (AC3/DTS to TV/AVR): "
                    + (store.settingBool("passthrough", false)
                            ? "On" : "Off"),
            "Volume normalize: "
                    + (store.settingBool("normalize", false)
                            ? "On" : "Off"),
            "Match screen refresh rate (AFR): "
                    + (store.settingBool("afr", true)
                            ? "On" : "Off"),
            "Tunneling (smoother live/4K): "
                    + (!store.settingBool("tunneling",
                            StartLogic.TUNNELING_DEFAULT)
                            ? "Off"
                            : Learn.tunnelingBroken(store)
                            ? "Off on this box (tap to retry)"
                            : "On"),
            "— Display —",
            "Poster mode: " + posterMode,
            "Hide duplicate titles: "
                    + (store.settingBool("dedupe_titles",
                            false) ? "On" : "Off"),
            "— Network & background —",
            "Speed test server",
            "Background: daily update "
                    + (store.settingBool("daily_update",
                            false) ? "On" : "Off")
                    + " · boot autostart "
                    + (store.settingBool("boot_autostart",
                            false) ? "On" : "Off"),
            "— Quran —",
            "Resume prompt (Quran): "
                    + (store.settingBool("resume_prompt",
                            true) ? "On" : "Off"),
            "Quran quality: "
                    + ("64k".equals(store.setting(
                            "quran_quality", "Original"))
                            ? "64k (less data)"
                            : "Original"),
        };
        showDialogAt(Ui.dialog(this).setTitle("Advanced")
                .setItems(opts, (d, w) -> {
                    advancedSel = w;
                    switch (w) {
                        case 1: pickSetting(
                                "Player name (User-Agent)",
                                "ua",
                                new String[]{
                                        "EgyMayorStreamMuse",
                                        "Smarters", "ExoPlayer",
                                        "Browser", "VLC",
                                        "Dalvik"},
                                this::advancedDialog);
                            break;
                        case 2: pickSetting("Decoder (audio)",
                                "decoder",
                                new String[]{
                                        StartLogic.DECODER_AUTO,
                                        StartLogic
                                                .DECODER_FFMPEG_FIRST},
                                this::advancedDialog);
                            break;
                        case 3: pickSetting("Video decoder",
                                "video_decoder",
                                StartLogic.VIDEO_DECODER_VALUES,
                                this::advancedDialog);
                            break;
                        case 4:
                            store.setSettingBool("passthrough",
                                    !store.settingBool(
                                            "passthrough",
                                            false));
                            advancedDialog(); break;
                        case 5:
                            store.setSettingBool("normalize",
                                    !store.settingBool(
                                            "normalize", false));
                            if (store.settingBool("normalize",
                                            false)
                                    && !StartLogic
                                            .normalizeSupported(
                                            android.os.Build.VERSION
                                                    .SDK_INT))
                                Toast.makeText(this,
                                        "Volume normalize needs "
                                        + "Android 9+",
                                        Toast.LENGTH_SHORT).show();
                            advancedDialog(); break;
                        case 6:
                            store.setSettingBool("afr",
                                    !store.settingBool("afr",
                                            true));
                            advancedDialog(); break;
                        case 7:
                            if (Learn.tunnelingBroken(store)
                                    && store.settingBool(
                                            "tunneling",
                                            StartLogic
                                                    .TUNNELING_DEFAULT))
                                Learn.clearTunnelingBroken(
                                        store);
                            else store.setSettingBool(
                                    "tunneling",
                                    !store.settingBool(
                                            "tunneling",
                                            StartLogic
                                                    .TUNNELING_DEFAULT));
                            advancedDialog(); break;
                        case 9: posterModeDialog(); break;
                        case 10:
                            store.setSettingBool(
                                    "dedupe_titles",
                                    !store.settingBool(
                                            "dedupe_titles",
                                            false));
                            advancedDialog(); break;
                        case 12: speedTestDialog(
                                this::advancedDialog);
                            break;
                        case 13: backgroundDialog(
                                this::advancedDialog);
                            break;
                        case 15:
                            store.setSettingBool(
                                    "resume_prompt",
                                    !store.settingBool(
                                            "resume_prompt",
                                            true));
                            advancedDialog(); break;
                        case 16: pickSetting("Quran quality",
                                "quran_quality",
                                new String[]{"Original",
                                        "64k"},
                                this::advancedDialog);
                            break;
                        default: advancedDialog(); break;
                    }
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), advancedSel);
    }

    private void posterModeDialog() {
        String[] vals = {"Off", "Idle", "Always"};
        int checked = 1;
        for (int i = 0; i < vals.length; i++)
            if (vals[i].equals(posterMode)) checked = i;
        Ui.showCyclic(Ui.dialog(this)
                .setTitle("Poster mode")
                .setSingleChoiceItems(vals, checked,
                        (d, w) -> {
                            posterMode = vals[w];
                            store.setPosterMode(vals[w]);
                            advancedDialog();
                        })
                .setNegativeButton("Back",
                        (d, w) -> advancedDialog()));
    }

    /** Data: destructive actions, each confirmed. */
    private void dataDialog() {
        String[] opts = {
            "Clear watch history",
            "Clear favourites",
            "Unhide all categories",
        };
        showDialogAt(Ui.dialog(this).setTitle("Data")
                .setItems(opts, (d, w) -> {
                    dataSel = w;
                    if (w == 0) confirmBack(
                            "Clear watch history?",
                            "Continue positions and watched "
                            + "marks will be removed. This "
                            + "cannot be undone.",
                            "Clear", () -> {
                                store.clearHistory();
                                seriesProgressCache.clear();
                                Toast.makeText(this,
                                        "Watch history cleared",
                                        Toast.LENGTH_SHORT)
                                        .show();
                                dataDialog();
                            }, this::dataDialog);
                    else if (w == 1) confirmBack(
                            "Clear favourites?",
                            "All favourite channels, movies, "
                            + "series and reciters will be "
                            + "removed. This cannot be undone.",
                            "Clear", () -> {
                                store.clearFavs();
                                Toast.makeText(this,
                                        "Favourites cleared",
                                        Toast.LENGTH_SHORT)
                                        .show();
                                dataDialog();
                            }, this::dataDialog);
                    else confirmBack(
                            "Unhide all categories?",
                            "Every hidden category will be "
                            + "shown again.",
                            "Unhide", () -> {
                                for (String hid
                                        : store.hiddenCats())
                                    store.setCatHidden(hid,
                                            false);
                                catsCache.clear();
                                invalidateCatLabels();
                                Toast.makeText(this,
                                        "All categories visible",
                                        Toast.LENGTH_SHORT)
                                        .show();
                                dataDialog();
                            }, this::dataDialog);
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), dataSel);
    }

    private void copyText(String label, String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData
                    .newPlainText(label, text));
            Toast.makeText(this, "Copied to clipboard",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Bug report screen (Ahmed: shareable + readable in a photo).
     * Big short code + summary + QR of the summary on one screen;
     * Share sends the full report as a .txt file (hang/crash
     * stacks, diagnostics, last actions — no logins/URLs).
     * Appears automatically after a hang recovers and on the
     * next launch after a hang/crash; also Settings > Error log.
     * Errors newest first at the top, then diagnostics,
     * hang/crash, slow loads and last actions.
     */
    private void showBugReport() {
        if (screen != SCR_BUG) bugReturn = screen;
        if (screen == SCR_HOME) saveHomeState();
        screen = SCR_BUG;
        bugReportShowing = true;
        stopPreview(true);
        BugReport.note("error log shown");
        BugReport.markSeen(this);
        LinearLayout root = col();
        Ui.contextClick(root, this::handleBack);
        TextView title = Ui.text(this, "Error log", 28, Ui.TXT, true);
        root.addView(title);
        // Buttons row on top; full report shown directly below,
        // scrollable (remote/mouse/touch) - no export needed to read.
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button share = Ui.primaryButton(this, "Share");
        Button copy = Ui.button(this, "Copy");
        Button del = Ui.button(this, "Delete");
        Button close = Ui.button(this, "← Back");
        for (Button b : new Button[]{share, copy, del, close}) {
            b.setTextSize(17);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 52), 1f);
            lp.rightMargin = Ui.dp(this, 12);
            row.addView(b, lp);
        }
        root.addView(row);
        final TextView body = Ui.text(this, "Collecting\u2026", 17, Ui.TXT, false);
        body.setLineSpacing(0, 1.2f);
        body.setTextIsSelectable(false);
        body.setFocusable(false);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFocusable(true);
        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 14);
        root.addView(scroll, slp);
        setContentView(root);
        close.requestFocus();
        close.setOnClickListener(v -> leaveBugReport());
        share.setOnClickListener(v -> Toast.makeText(this,
                "Collecting report…", Toast.LENGTH_SHORT).show());
        copy.setOnClickListener(v -> Toast.makeText(this,
                "Collecting report…", Toast.LENGTH_SHORT).show());
        del.setOnClickListener(v -> {
            BugReport.clearErrorLog(this);
            BugReport.clearHangReport(this);
            Crash.clearCrashReport(this);
            Toast.makeText(this, "Error log deleted",
                    Toast.LENGTH_SHORT).show();
            showBugReport();
        });
        new Thread(() -> {
            String summary = BugReport.summary(this, store);
            List<String> ids = allIds();
            long[] t = ids.isEmpty() ? new long[3] : db.totals(ids);
            String extra = "Catalogue: " + t[0] + " live \u00b7 " + t[1]
                    + " movies \u00b7 " + t[2] + " series\n"
                    + StartLogic.screenLabel(
                            getResources().getDisplayMetrics().widthPixels,
                            getResources().getDisplayMetrics().heightPixels,
                            getResources().getDisplayMetrics().density)
                    + "\n" + Ui.displayModeLabel(this)
                    + "\nStorage: catalogue "
                    + StorageLogic.formatBytes(db.storageBytes())
                    + " \u00b7 posters "
                    + StorageLogic.formatBytes(Posters.diskCacheBytes())
                    + "\nDefault players: " + enginesSummary()
                    + "\nPlayer test: "
                    + StartLogic.playerTestLabel(ptCfg())
                    + " \u00b7 UI size: " + uiSize()
                    + " \u00b7 Dead channels: " + Learn.deadCount(store);
            String report = BugReport.fullReport(this, store, extra);
            ui.post(() -> {
                if (screen != SCR_BUG) return;
                body.setText(report);
                share.setOnClickListener(v ->
                        BugReport.share(this, report, summary));
                copy.setOnClickListener(v ->
                        copyText("error log", report));
            });
        }, "bug-report").start();
    }

    private void leaveBugReport() {
        bugReportShowing = false;
        if (bugReturn == SCR_SETTINGS) settingsDialog();
        else if (bugReturn == SCR_QURAN) showQuran();
        else if (bugReturn == SCR_DASH
                && store.settingBool("dashboard", false)
                && !store.accounts().isEmpty())
            showDashboard(dashFromHome);
        else if (!store.accounts().isEmpty()) {
            restoreHomeState = true;
            showHome(false);
        } else showQuran();
    }

    private void diagnosticsDialog() {
        Toast.makeText(this, "Collecting diagnostics…",
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<String> ids = allIds();
            long[] t = ids.isEmpty() ? new long[3] : db.totals(ids);
            String text = Crash.diagnostics(this, store)
                    + "Catalogue: " + t[0] + " live · " + t[1]
                    + " movies · " + t[2] + " series\n"
                    + StartLogic.screenLabel(
                            getResources().getDisplayMetrics().widthPixels,
                            getResources().getDisplayMetrics().heightPixels,
                            getResources().getDisplayMetrics().density)
                    + "\n" + Ui.displayModeLabel(this)
                    + "\nDefault players: " + enginesSummary()
                    + "\nPlayer test: "
                    + StartLogic.playerTestLabel(ptCfg())
                    + " · UI size: " + uiSize()
                    + " · Dedupe titles: "
                    + (store.settingBool("dedupe_titles", false)
                            ? "On" : "Off")
                    + "\nHidden categories: " + store.hiddenCats().size()
                    + " · Dead channels: " + Learn.deadCount(store)
                    + "\nStorage: catalogue "
                    + StorageLogic.formatBytes(db.storageBytes())
                    + " · posters "
                    + StorageLogic.formatBytes(Posters.diskCacheBytes())
                    + " (cap "
                    + StorageLogic.formatBytes(StorageLogic.POSTER_CAP_BYTES)
                    + ")"
                    + "\nLive preview: "
                    + (store.settingBool("live_preview", true)
                            ? "On" : "Off")
                    + " · Dashboard: "
                    + (store.settingBool("dashboard", false)
                            ? "On" : "Off");
            ui.post(() -> Ui.dialog(this)
                    .setTitle("Diagnostics").setMessage(text)
                    .setPositiveButton("Copy", (d, w) ->
                            copyText("diagnostics", text))
                    .setNegativeButton("Close", null).show());
        }, "diag").start();
    }

    private void crashReportDialog() {
        new Thread(() -> {
            String report = Crash.lastCrashReport(this);
            ui.post(() -> {
                if (report == null || report.trim().isEmpty()) {
                    Ui.dialog(this)
                            .setTitle("Crash report")
                            .setMessage("No crash report on this device.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                Ui.dialog(this)
                        .setTitle("Crash report").setMessage(report)
                        .setPositiveButton("Copy", (d, w) ->
                                copyText("crash report", report))
                        .setNeutralButton("Share", (d, w) -> {
                            Intent i = new Intent(Intent.ACTION_SEND);
                            i.setType("text/plain");
                            i.putExtra(Intent.EXTRA_SUBJECT,
                                    "EgyMayorStreamMuse crash report");
                            i.putExtra(Intent.EXTRA_TEXT, report);
                            try {
                                startActivity(Intent.createChooser(i,
                                        "Share crash report"));
                            } catch (Exception e) {
                                Toast.makeText(this, "No app to share with",
                                        Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("Close", null).show();
            });
        }, "crash").start();
    }

    private void sortDialogFromSettings() {
        String cur = store.setting("sort", "Provider order");
        int checked = 0;
        for (int i = 0; i < SORTS.length; i++)
            if (SORTS[i].equals(cur)) checked = i;
        Ui.showCyclic(Ui.dialog(this).setTitle("Sort")
                .setSingleChoiceItems(SORTS, checked, (d, w) -> {
                    store.setSetting("sort", SORTS[w]);
                    settingsDialog();
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()));
    }

    /** Players, one combined dialog: per-type choice
     *  (Internal/External/Custom) + fresh-start default
     *  players (Apply rows are set from the Player menu;
     *  here each section is shown exactly and all can be
     *  cleared back to defaults; Quran unchanged). */
    private void playersDialog() {
        int sdk = android.os.Build.VERSION.SDK_INT;
        String all = StartLogic.appliedAllEngine(
                store.setting("engine_all", ""), sdk);
        String[] names = {"Live", "Movies", "Series"};
        boolean anyApplied = !all.isEmpty();
        java.util.List<String> opts =
                new java.util.ArrayList<>();
        for (int k = 0; k < 3; k++)
            opts.add(names[k] + " player: "
                    + playerChoiceFor(k));
        opts.add("Custom external player: "
                + store.setting("ext_player_label",
                        "not chosen"));
        opts.add("— Default players —");
        for (int k = 0; k < 3; k++) {
            String section = StartLogic.appliedAllEngine(
                    store.setting(
                            StartLogic.sectionEngineKey(k), ""),
                    sdk);
            if (!section.isEmpty()) anyApplied = true;
            opts.add("Default " + names[k] + ": "
                    + engineForKind(k, false)
                    + (!section.isEmpty()
                            ? " (apply to " + names[k] + " only)"
                            : !all.isEmpty()
                                    ? " (apply to all)"
                                    : " (default)"));
        }
        opts.add("Default Quran: " + engineForKind(0, true)
                + " (default)");
        opts.add("Change while playing: Player menu"
                + " (this item only)");
        if (anyApplied)
            opts.add("Use default players");
        final boolean clearable = anyApplied;
        String[] keys = {"player_live", "player_movie",
                "player_series"};
        showDialogAt(Ui.dialog(this).setTitle("Players")
                .setItems(opts.toArray(new String[0]),
                        (d, w) -> {
                    playersSel = w;
                    if (w < 3) {
                        String[] vals0 = {"Internal",
                                "External", "Custom"};
                        int checked = 0;
                        for (int i = 0; i < vals0.length; i++)
                            if (vals0[i].equals(
                                    playerChoiceFor(w)))
                                checked = i;
                        Ui.showCyclic(Ui.dialog(this)
                                .setTitle(opts.get(w))
                                .setSingleChoiceItems(vals0,
                                        checked, (d2, w2) -> {
                                    store.setSetting(keys[w],
                                            vals0[w2]);
                                    if ("Custom".equals(
                                                    vals0[w2])
                                            && store.setting(
                                                    "ext_player_pkg",
                                                    "").isEmpty())
                                        pickCustomPlayer(
                                                this::playersDialog);
                                    else playersDialog();
                                })
                                .setNegativeButton("Back",
                                        (d2, w2) ->
                                                playersDialog()));
                    } else if (w == 3) {
                        pickCustomPlayer(this::playersDialog);
                    } else if (clearable
                            && w == opts.size() - 1) {
                        String rawAll = store.setting(
                                "engine_all", "");
                        String rawLive = store.setting(
                                StartLogic.sectionEngineKey(0),
                                "");
                        store.setSetting("engine_all", "");
                        for (int k = 0; k < 3; k++)
                            store.setSetting(
                                    StartLogic.sectionEngineKey(k),
                                    "");
                        // A preview override that merely
                        // mirrors Apply-to-all must not keep
                        // the cleared engine alive for the
                        // current channel; a genuinely
                        // different runtime switch stays.
                        if (previewEngineOverride.equals(all)
                                || previewEngineOverride
                                        .equals(rawAll)
                                || previewEngineOverride
                                        .equals(rawLive)) {
                            previewEngineOverrideKey = "";
                            previewEngineOverride = "";
                        }
                        Toast.makeText(this,
                                "Default players restored",
                                Toast.LENGTH_SHORT).show();
                        playersDialog();
                    } else playersDialog();
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), playersSel);
    }

    /** Home & layout, absorbing UI size / grid columns /
     *  theme colour. */
    private void homeLayoutDialog() {
        String[] opts = {
            "Dashboard home: " + (store.settingBool("dashboard", false) ? "On" : "Off"),
            "Movies/Series layout: " + store.setting("layout", "Grid"),
            "Live channel preview: " + (store.settingBool("live_preview", true) ? "On" : "Off"),
            "UI size: " + uiSize(),
            "Grid columns: " + gridColsSummary(),
            "Theme colour: " + Ui.themeName,
        };
        showDialogAt(Ui.dialog(this).setTitle("Home & layout")
                .setItems(opts, (d, w) -> {
                    homeSel = w;
                    if (w == 0) {
                        store.setSettingBool("dashboard",
                                !store.settingBool("dashboard", false));
                        homeLayoutDialog();
                    } else if (w == 1) {
                        String next = "Grid".equals(store.setting("layout", "Grid"))
                                ? "List" : "Grid";
                        store.setSetting("layout", next);
                        store.setSetting("view_1", next);
                        store.setSetting("view_2", next);
                        homeLayoutDialog();
                    } else if (w == 2) {
                        store.setSettingBool("live_preview",
                                !store.settingBool("live_preview", true));
                        homeLayoutDialog();
                    } else if (w == 3) {
                        pickSetting("UI size", "ui_size",
                                new String[]{"S", "M", "L"},
                                this::homeLayoutDialog);
                    } else if (w == 4) {
                        gridColsDialog();
                    } else {
                        pickThemeColour(
                                this::homeLayoutDialog);
                    }
                })
                .setNegativeButton("Back",
                        (d, w) -> settingsDialog()), homeSel);
    }

    /** Settings: grid columns per section, listed 1 to 10 and
     *  NOT cyclic (plain dialog, D-pad stops at both ends),
     *  persisted as grid_cols_<tab>; the merged main-screen
     *  Size \u00b7 Columns button sets the current section. */
    private void gridColsDialog() {
        String[] names = {"Live", "Movies", "Series"};
        String[] opts = new String[3];
        for (int t = 0; t < 3; t++)
            opts[t] = names[t] + " grid columns: " + gridColsFor(t);
        showDialogAt(Ui.dialog(this).setTitle("Grid columns")
                .setItems(opts, (d, w) -> {
                    gridColsSel = w;
                    String[] vals = new String[10];
                    for (int c = 1; c <= 10; c++)
                        vals[c - 1] = "Columns: " + c;
                    // Plain show(), not showCyclic: 1..10 stops at ends.
                    Ui.dialog(this)
                            .setTitle(names[w] + " grid columns (1 to 10)")
                            .setSingleChoiceItems(vals,
                                    gridColsFor(w) - 1, (d2, w2) -> { d2.dismiss();
                                        store.setSetting("grid_cols_" + w,
                                                String.valueOf(w2 + 1));
                                        invalidateColsCache();
                                        if (gridBtn != null)
                                            gridBtn.setText(sizeColsLabel());
                                        gridColsDialog();
                                    })
                            .setNegativeButton("Back",
                                    (d2, w2) -> gridColsDialog())
                            .show();
                })
                .setNegativeButton("Back", (d, w) -> homeLayoutDialog()), gridColsSel);
    }

    private void backgroundDialog(Runnable back) {
        String[] opts = {
            "Daily background list update: "
                    + (store.settingBool("daily_update", false) ? "On" : "Off"),
            "Start app on boot: "
                    + (store.settingBool("boot_autostart", false) ? "On" : "Off"),
        };
        showDialogAt(Ui.dialog(this).setTitle("Background")
                .setItems(opts, (d, w) -> {
                    backgroundSel = w;
                    if (w == 0) {
                        boolean on = !store.settingBool("daily_update", false);
                        store.setSettingBool("daily_update", on);
                        if (!Receivers.schedule(this, on) && on)
                            Toast.makeText(this,
                                    "Could not schedule the daily update on this device",
                                    Toast.LENGTH_LONG).show();
                    } else {
                        store.setSettingBool("boot_autostart",
                                !store.settingBool("boot_autostart", false));
                    }
                    backgroundDialog(back);
                })
                .setNegativeButton("Back",
                        (d, w) -> back.run()), backgroundSel);
    }

    private void speedTestDialog(Runnable back) {
        Account chosen = acct;
        if (chosen == null && !store.accounts().isEmpty())
            chosen = store.accounts().get(0);
        if (chosen == null) {
            Toast.makeText(this, "Add an account first",
                    Toast.LENGTH_SHORT).show();
            back.run();
            return;
        }
        Toast.makeText(this, "Testing " + chosen.name + " speed…",
                Toast.LENGTH_SHORT).show();
        final Account a = chosen;
        new Thread(() -> {
            String result = new Api(a).speedTest();
            // Api result/error embeds the raw server address:
            // mask it here, the only place it is shown.
            for (String raw : new String[]{a.base(), a.server, a.m3u})
                if (raw != null && raw.length() > 3)
                    result = result.replace(raw, Servers.mask(raw));
            for (String raw : new String[]{a.user, a.pass})
                if (raw != null && raw.length() > 2)
                    result = result.replace(raw, "***");
            final String shownResult = result;
            ui.post(() -> Ui.dialog(this)
                    .setTitle("Speed test — " + a.name)
                    .setMessage(shownResult)
                    .setPositiveButton("OK", (d, w) -> back.run()).show());
        }, "speed-test").start();
    }

    /** Theme colour (Ahmed): cyclic picker, persisted, applied
     *  immediately — Settings rebuilds in the new colour and every
     *  screen built after (home/Quran/player/dialogs) follows.
     *  The launcher icon stays EgyMayor red (brand mark). */
    private void pickThemeColour(Runnable back) {
        String[] opts = new String[ThemeLogic.count()];
        int checked = 0;
        for (int i = 0; i < opts.length; i++) {
            opts[i] = ThemeLogic.name(i);
            if (opts[i].equals(Ui.themeName)) checked = i;
        }
        Ui.showCyclic(Ui.dialog(this)
                .setTitle("Theme colour")
                .setSingleChoiceItems(opts, checked, (d, w) -> {
                    store.setSetting("theme_colour", ThemeLogic.name(w));
                    Ui.applyTheme(ThemeLogic.name(w));
                    Toast.makeText(this, "Theme colour: "
                            + ThemeLogic.name(w), Toast.LENGTH_SHORT).show();
                    back.run();
                })
                .setNegativeButton("Back",
                        (d, w) -> back.run()));
    }

    /** Same buffer size as the player top bar (duplicate
     *  surface, same setting): Auto learned or fixed ahead. */
    private void pickBufferSetting(Runnable back) {
        String cur = store.setting("buffer_cushion_ms", "");
        int sel = StartLogic.bufferIndex(cur);
        String[] labels = new String[
                StartLogic.BUFFER_LABELS.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = i == 0 ? "Auto (learned)"
                    : StartLogic.BUFFER_LABELS[i] + " ahead";
        Ui.showCyclic(Ui.dialog(this).setTitle("Buffer size")
                .setSingleChoiceItems(labels, sel, (d, w) -> {
                    d.dismiss();
                    int ms = StartLogic.BUFFER_VALUES_MS[w];
                    store.setSetting("buffer_cushion_ms",
                            ms > 0 ? Integer.toString(ms) : "");
                    back.run();
                })
                .setNegativeButton("Back",
                        (d, w) -> back.run()));
    }

    private void pickSetting(String title, String key,
            String[] options, Runnable back) {
        String cur = store.setting(key, "");
        // Unset = the labelled default (first option, except
        // UI size M), never no highlight.
        int checked = "ui_size".equals(key) ? 1 : 0;
        for (int i = 0; i < options.length; i++)
            if (options[i].equals(cur)) checked = i;
        Ui.showCyclic(Ui.dialog(this).setTitle(title)
                .setSingleChoiceItems(options, checked, (d, w) -> {
                    store.setSetting(key, options[w]);
                    if ("ui_size".equals(key)) {
                        cachedUiSize = null;
                        invalidateColsCache();
                    }
                    back.run();
                })
                .setNegativeButton("Back",
                        (d, w) -> back.run()));
    }


    // ---------- Item menu: favourite / catch-up ----------
    private void itemMenu(Item it) { itemMenu(it, null, null, null); }

    /** Same menu everywhere (audit 2026-12-16): home list/grid,
     *  episodes screen. siblings/beforePlay/afterChange let the
     *  episodes dialog play with episode siblings, close itself
     *  first, and rebind its rows after a removal. */
    private void itemMenu(Item it, List<Item> siblings,
            Runnable beforePlay, Runnable afterChange) {
        java.util.List<String> opts = new ArrayList<>();
        // Series press plays the last episode directly
        // (Ahmed); the list lives here as "Episodes".
        opts.add("▶ Play");
        Account menuOwner = it.kind == 2 ? accountFor(it) : null;
        boolean m3uFile = menuOwner != null && menuOwner.isM3u()
                && it.url != null && !it.url.isEmpty();
        if (it.kind == 2 && !m3uFile) opts.add("Episodes");
        // Auto resume is the default press; start over lives
        // here (movie/episode with a stored point; series:
        // any linked episode point), same as Quran's menu.
        boolean hasResume = store.resume(it.key()) > 0;
        if (!hasResume && it.kind == 2)
            for (String k : store.episodeKeysForSeries(it.key()))
                if (store.resume(k) > 0) { hasResume = true; break; }
        if (it.kind != 0 && hasResume)
            opts.add("↺ Play from start");
        opts.add(store.favs.contains(it.key()) ? "Remove from favourites" : "★ Add to favourites");
        // Series always offered: its Continue rows are episodes,
        // so presence cannot be known from the series key alone.
        // Channel/movie/episode only when actually in Continue
        // (Live Continue rows are channels: they were missing).
        if (it.kind == 2 || store.inHistory(it.key()))
            opts.add("Remove this " + (it.kind == 2 ? "series"
                    : it.kind == 3 ? "episode"
                    : it.kind == 0 ? "channel" : "movie")
                    + " from Continue watching");
        if (it.kind == 0 && it.archiveDays > 0) opts.add("Catch-up ⟲ " + it.archiveDays + " days");
        opts.add("Play in external player");
        Ui.dialog(this).setTitle(it.name)
                .setItems(opts.toArray(new String[0]), (d, w) -> {
                    String o = opts.get(w);
                    if (o.startsWith("▶")) {
                        if (siblings != null) {
                            if (beforePlay != null) beforePlay.run();
                            play(it, siblings);
                        } else {
                            int idx = shown.indexOf(it);
                            open(it, baseOffset + Math.max(0, idx));
                        }
                    } else if (o.equals("Episodes")) {
                        openSeries(it, SERIES_LIST);
                    } else if (o.contains("from start")) {
                        if (it.kind == 2 && siblings == null) {
                            // Clear the target episode's point
                            // once episodes are in hand.
                            openSeries(it, SERIES_FROM_START);
                            return;
                        }
                        store.setResume(it.key(), 0, 0);
                        seriesProgressCache.clear();
                        if (siblings != null) {
                            if (beforePlay != null) beforePlay.run();
                            play(it, siblings);
                        } else {
                            int idx = shown.indexOf(it);
                            open(it, baseOffset + Math.max(0, idx));
                        }
                    } else if (o.contains("Continue watching")) {
                        removeFromContinue(it, afterChange);
                    } else if (o.contains("favourites")) {
                        boolean now = store.toggleFav(it.key());
                        Toast.makeText(this, (now ? "★ Added: " : "Removed: ") + it.name,
                                Toast.LENGTH_SHORT).show();
                        cachedFavCount = favCountFor(tab);
                        applyCatFilter();
                        preserveNextBind = true;
                        refreshItems();
                        if (afterChange != null) afterChange.run();
                    } else if (o.startsWith("Clear dead")) {
                        Learn.clearDead(store, it.key());
                        refreshItems();
                    } else if (o.startsWith("Mark as dead")) {
                        Learn.markDead(store, it.key());
                        refreshItems();
                    } else if (o.startsWith("Catch-up")) catchup(it);
                    else if (it.kind == 2 && siblings == null) {
                        // External needs the episode, not the
                        // series container address.
                        openSeries(it, SERIES_EXTERNAL);
                    } else {
                        if (beforePlay != null) beforePlay.run();
                        externalPlay(it);
                    }
                }).show();
    }

    /** Long-select remove from Continue (Ahmed photo 2026-12-15).
     *  Movie/episode: its own key. Series: Continue holds EPISODE
     *  keys (kind 3), so every episode of the series must go,
     *  resume points included; episode ids come from the cache
     *  or one get_series_info fetch, so old entries remove too.
     *  Honest toast: removed only if a row actually went. */
    private void removeFromContinue(Item it, Runnable afterChange) {
        if (it.kind != 2) {
            java.util.Set<String> keys =
                    new java.util.HashSet<>();
            keys.add(it.key());
            finishRemoveFromContinue(it,
                    store.removeHistoryKeys(keys), afterChange);
            return;
        }
        java.util.Set<String> keys = new java.util.HashSet<>();
        keys.add(it.key());
        keys.addAll(store.episodeKeysForSeries(it.key()));
        List<Item> cached = episodeCache.get(
                it.acctId + ":" + it.id);
        Account owner = accountFor(it);
        if (cached != null && !cached.isEmpty()) {
            for (Item ep : cached) keys.add(ep.key());
            finishRemoveFromContinue(it,
                    store.removeHistoryKeys(keys), afterChange);
            return;
        }
        if (owner == null || owner.isM3u()) {
            finishRemoveFromContinue(it,
                    store.removeHistoryKeys(keys), afterChange);
            return;
        }
        Toast.makeText(this, "Removing from Continue: " + it.name,
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                List<Item> eps = new Api(owner).episodes(it.id);
                for (Item ep : eps)
                    keys.add(owner.id + ":3:" + ep.id);
                ui.post(() -> finishRemoveFromContinue(it,
                        store.removeHistoryKeys(keys), afterChange));
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this,
                        "Could not remove — server did not answer. "
                        + "Try again.", Toast.LENGTH_LONG).show());
            }
        }, "remove-continue").start();
    }

    private void finishRemoveFromContinue(Item it, int removed,
            Runnable afterChange) {
        Toast.makeText(this, removed > 0
                ? "Removed from Continue: " + it.name
                : "Not in Continue: " + it.name,
                Toast.LENGTH_SHORT).show();
        seriesProgressCache.clear();
        if (removed == 0) return;
        cachedContCount = continueCountFor(tab);
        applyCatFilter();
        preserveNextBind = true;
        refreshItems();
        if (afterChange != null) afterChange.run();
    }

    private void externalPlay(Item it) {
        String choice = playerChoiceFor(it.kind);
        if ("Internal".equals(choice)) choice =
                store.setting("ext_player_pkg", "").isEmpty() ? "External" : "Custom";
        // Same one-connection rule as play(): preview must let go
        // before the external app opens the stream, and returning
        // must wait out the dying external connection.
        stopPreview(true);
        if (launchExternal(it, choice)) {
            expectPlayerReturn = it.kind == 0;
            store.addHistory(it.key(), it.name, it.kind);
            return;
        }
        // Last resort: system chooser.
        String url = externalUrl(it);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(android.net.Uri.parse(url),
                StartLogic.externalMimeForUrl(url, false,
                        previewItem != null
                                && previewItem.key()
                                        .equals(it.key())
                                ? previewDetectedExt : ""));
        i.putExtra("title", it.name);
        if (it.kind != 0) {
            long pos = StartLogic.autoResumeMs(false,
                    store.resume(it.key()), store.duration(it.key()));
            if (pos > 0) i.putExtra("position", (int) pos);
        }
        try {
            startActivity(Intent.createChooser(i, "Play with"));
            expectPlayerReturn = it.kind == 0;
            store.addHistory(it.key(), it.name, it.kind);
        } catch (Exception e) {
            Toast.makeText(this, "No external player found",
                    Toast.LENGTH_LONG).show();
            if (previewItem != null) schedulePreview(previewItem);
        }
    }

    /** Pick any installed video app as the custom external player. */
    private void pickCustomPlayer(Runnable after) {
        Intent probe = new Intent(Intent.ACTION_VIEW);
        probe.setDataAndType(android.net.Uri.parse("http://example.com/video.mp4"), "video/*");
        java.util.List<android.content.pm.ResolveInfo> apps =
                getPackageManager().queryIntentActivities(probe, 0);
        if (apps.isEmpty()) {
            Toast.makeText(this, "No video apps found on this device",
                    Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[apps.size()];
        int checked = -1;
        String curPkg = store.setting("ext_player_pkg", "");
        for (int i = 0; i < apps.size(); i++) {
            labels[i] = apps.get(i).loadLabel(getPackageManager()).toString();
            if (apps.get(i).activityInfo.packageName.equals(curPkg))
                checked = i;
        }
        Ui.showCyclic(Ui.dialog(this).setTitle("Custom external player")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    store.setSetting("ext_player_pkg", apps.get(w).activityInfo.packageName);
                    store.setSetting("ext_player_label", labels[w]);
                    Toast.makeText(this, "Custom player: " + labels[w],
                            Toast.LENGTH_SHORT).show();
                    if (after != null) after.run();
                }));
    }



    
    private void catchup(Item it) {
        String[] opts = new String[Math.min(it.archiveDays, 7) * 2];
        for (int i = 0; i < opts.length; i++) {
            long t = System.currentTimeMillis() - (i + 1) * 12L * 3600_000L;
            opts[i] = new java.text.SimpleDateFormat("EEE dd MMM HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(t));
        }
        Ui.dialog(this).setTitle(it.name + " — catch-up from")
                .setItems(opts, (d, w) -> {
                    long start = System.currentTimeMillis() - (w + 1) * 12L * 3600_000L;
                    String url = new Api(accountFor(it)).catchupUrl(it, start, 12 * 60);
                    playUrl(it, url);
                }).show();
    }

    private void playUrl(Item it, String url) {
        store.addHistory(it.key(), it.name, it.kind);
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", new ArrayList<>(java.util.Collections.singletonList(url)));
        i.putStringArrayListExtra("names", new ArrayList<>(java.util.Collections.singletonList(it.name)));
        i.putStringArrayListExtra("keys", new ArrayList<>(java.util.Collections.singletonList(it.key())));
        i.putStringArrayListExtra("cats", new ArrayList<>(java.util.Collections.singletonList(
                catLabelFor(it, catLabelMap(), currentSelectionLabel()))));
        i.putStringArrayListExtra("suspectCats", new ArrayList<>(java.util.Collections.singletonList(
                catLabelFor(it, catLabelMap(), ""))));
        i.putStringArrayListExtra("catIds", new ArrayList<>(java.util.Collections.singletonList(
                it.cat != null && it.cat.contains("|") ? it.cat : "")));
        i.putExtra("start", 0);
        i.putExtra("live", false);
        i.putExtra("kind", it.kind);
        i.putExtra("noResume", true); // catch-up: don't save resume
        i.putExtra("acctId", it.acctId);
        String af = serverFormats.get(it.acctId);
        if (af != null) i.putExtra("allowedFormats", af);
        stopPreview(true);
        startActivity(i);
        overridePendingTransition(0, 0);
    }

    // ================= MP3Quran tab (v0.9.11) =================
    // Own screen mirroring the home header (one row buttons, one row
    // search, Settings last, version pill) so the IPTV paging /
    // publish / preview machinery is untouched. Fully independent of
    // IPTV accounts: works with zero accounts and any account selected.
    private Quran.Catalogue quranCat;
    private boolean quranLoading, quranFetchFailed;
    private String quranError = "";
    // Left categories: fav / continue / reciters / radios / filters.
    private static final int QCAT_FAV = 0, QCAT_CONT = 1,
            QCAT_RECITERS = 2, QCAT_RADIOS = 3, QCAT_RIWAYAH = 4,
            QCAT_STYLE = 5;
    private int quranCatKind = QCAT_RECITERS;
    private String quranCatValue = ""; // riwayah/style code for filters
    private String quranCatLabel = "Reciters";
    // Drill levels.
    private static final int QLV_LIST = 0, QLV_RECITATIONS = 1,
            QLV_SURAHS = 2;
    private int quranLevel = QLV_LIST;
    private Quran.Reciter quranReciter;
    private Quran.Recitation quranRecitation;
    private boolean quranFromRecitations; // surahs back-target
    private int quranListSel, quranRecSel, quranSurahSel;
    // Quran place across screen rebuilds (tab/Settings/login/
    // error-log round-trips rebuilt the lists at the top).
    private int savedQuranFirst, savedQuranTop;
    private int savedQuranSel = -1, savedQuranLast = -1;
    private boolean restoreQuranPending;

    /** Visible Quran surface: grid only at list level. Focus/
     *  selection on the hidden list failed silently and left
     *  focus on a header tab, suppressing the Quran fill. */
    private android.widget.AbsListView quranActiveList() {
        return quranGrid != null
                && quranGrid.getVisibility() == View.VISIBLE
                ? quranGrid : quranItemList;
    }

    private void saveQuranState() {
        android.widget.AbsListView active = quranActiveList();
        if (active == null || quranRows.isEmpty()) return;
        savedQuranFirst = active.getFirstVisiblePosition();
        savedQuranLast = active.getLastVisiblePosition();
        savedQuranSel = active.getSelectedItemPosition();
        View child = active.getChildAt(0);
        savedQuranTop = child == null ? 0
                : child.getTop() - active.getPaddingTop();
        restoreQuranPending = true;
    }

    private static final class QRow {
        String title = "", sub = "", key = "";
        int action; // 0 reciter 1 recitation 2 surah 3 radio 4 retry
        Object ref;
        int surah;
        boolean dim;
        long resume, dur; // surah Continue progress
    }

    private static final class QHolder {
        LinearLayout row, texts; TextView title, sub; BarHolder bar;
        int pos;
        int appliedGrid = -1, appliedCols = -1, appliedDim = -1;
        float appliedScale = -1;
    }
    private static final class QCatHolder {
        LinearLayout row; TextView name, count; int pos;
    }
    private final List<QRow> quranRows = new ArrayList<>();
    private final List<String[]> quranCats = new ArrayList<>();
    // each: {label, kind, value}
    private ListView quranCatList, quranItemList;
    private android.widget.GridView quranGrid;
    private EditText quranCatSearch, quranSearch;
    private TextView quranStatus, quranCount, quranDetailTitle;
    private LinearLayout quranDetailBar;
    private Button quranFavBtn, quranTabBtn;
    private Button quranViewBtn, quranColsBtn, quranSortBtn;
    private ArrayAdapter<QRow> quranAdapter, quranGridAdapter;
    private ArrayAdapter<String[]> quranCatAdapter;
    private int quranSuppressPos = -1;
    private long quranSuppressAt, quranCatInputAt;
    private boolean quranTouchDown; // press in progress: defer publish
    private long quranTouchDownAt;
    private long quranCatFocusGainAt; private int quranCatFocusGainPos = -1;
    private int quranScrollState; // non-idle: defer non-reset rebuilds
    private boolean quranPendingRebuild, quranPendingReset;
    private boolean quranPendingBindCats, quranPendingBindRows;
    private boolean quranSuppressSearch; // programmatic clear
    private long quranLastPressAt;
    private String quranLastPressKey = "";

    private void showQuran() {
        saveQuranState(); // old lists: restore place below
        screen = SCR_QURAN;
        BugReport.note("quran");
        suppressTabFocusSelect = true;
        quranScrollState = android.widget.AbsListView.OnScrollListener
                .SCROLL_STATE_IDLE;
        quranTouchDown = false;
        stopPreview(true);
        // No preview/mute view may linger over the Quran screen.
        if (previewCol != null) previewCol.setVisibility(View.GONE);
        if (previewBox != null) previewBox.setVisibility(View.GONE);
        if (previewMute != null) previewMute.setVisibility(View.GONE);
        if (previewFull != null) previewFull.setVisibility(View.GONE);
        LinearLayout root = col();
        Ui.contextClick(root, this::handleBack);
        final int idCatSearch = View.generateViewId();
        final int idSearch = View.generateViewId();
        final int idCatList = View.generateViewId();
        final int idItemList = View.generateViewId();
        final int idSort = View.generateViewId();
        // Row 1: buttons only, Settings last far right (same as home).
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        String[] tabs = {"Live", "Movies", "Series", "Quran"};
        float[] weights = {1.0f, 1.4f, 1.3f, 1.3f};
        for (int i = 0; i < tabs.length; i++) {
            final int t = i;
            Button btn = headerBtn(tabs[i]);
            btn.setFocusableInTouchMode(true);
            singlePressTab(btn);
            btn.setNextFocusDownId(idCatSearch);
            btn.setTextSize(ScrollLogic.tabSp());
            btn.setBackground(Ui.pillBg(this, t == 3));
            btn.setTextColor(t == 3 ? Ui.ON_ACCENT : Ui.DIM);
            btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            if (t < 3) {
                btn.setOnClickListener(v -> {
                    if (screen != SCR_QURAN) return; // stale tab
                    navPush();
                tab = t; selCat = null; selSpecial = 0;
                    catStateSeq++;
                    clearSavedHomeState();
                    focusTabOnEntry = true;
                    showHome(true);
                });
                btn.setOnFocusChangeListener((v, has) -> {
                    // Selected tab here is Quran (3); entry focus
                    // landing on Live must never click it.
                    if (has && ScrollLogic.tabFocusSelects(t, 3,
                            suppressTabFocusSelect))
                        v.performClick();
                });
            } else {
                // Root cause v0.9.27: quranTabBtn still pointed at
                // the detached home-screen button, so entry
                // requestFocus() failed and Android defaulted
                // focus to Live, which auto-selected itself.
                quranTabBtn = btn;
                // Already Quran: click still takes focus, else a
                // stale focused tab/list suppresses Quran fill.
                btn.setOnClickListener(v -> v.requestFocus());
            }
            bar.addView(btn, barLp(weights[i], i == 0 ? 0 : 6));
        }
        Button orient = headerBtn("\u27f3\u25af");
        orient.setContentDescription("Orientation");
        orient.setOnClickListener(v -> {
            int cur = getResources().getConfiguration().orientation;
            setRequestedOrientation(cur
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        });
        bar.addView(orient, barLp(0.7f, 6));
        Button refreshSym = headerBtn("\u21bb");
        refreshSym.setContentDescription("Refresh");
        refreshSym.setNextFocusDownId(idSearch);
        refreshSym.setOnClickListener(v -> quranFetch(true));
        bar.addView(refreshSym, barLp(0.6f, 6));
        View gap = new View(this);
        bar.addView(gap, new LinearLayout.LayoutParams(Ui.dp(this, 18), 1));
        Button acctB = headerBtn(acctLabel());
        acctB.setEllipsize(android.text.TextUtils.TruncateAt.END);
        acctB.setNextFocusDownId(idSearch);
        // Account is never required here; the button stays for
        // switching/adding without leaving the tab's flow.
        acctB.setOnClickListener(v -> {
            if (store.accounts().isEmpty()) showLogin();
            else quranAccountSwitcher(acctB);
        });
        bar.addView(acctB, barLp(1.5f, 6));
        quranViewBtn = headerBtn(quranViewLabel());
        quranViewBtn.setNextFocusDownId(idItemList);
        quranViewBtn.setOnClickListener(v -> {
            store.setSetting("quran_view",
                    quranIsGrid() ? "List" : "Grid");
            quranViewBtn.setText(quranViewLabel());
            quranBindRows(false);
        });
        bar.addView(quranViewBtn, barLp(1.0f, 6));
        // Merged Size + Columns, same as home (1-10, not cyclic).
        quranColsBtn = headerBtn(quranSizeColsLabel());
        quranColsBtn.setNextFocusDownId(idItemList);
        quranColsBtn.setOnClickListener(v -> sizeColsDialog(true));
        bar.addView(quranColsBtn, barLp(1.0f, 6));
        quranSortBtn = headerBtn(quranSortLabel());
        quranSortBtn.setId(idSort);
        quranSortBtn.setNextFocusDownId(idItemList);
        quranSortBtn.setOnClickListener(v -> quranSortDialog());
        bar.addView(quranSortBtn, barLp(1.0f, 6));
        Button settings = headerBtn("Settings");
        settings.setNextFocusDownId(idSearch);
        settings.setOnClickListener(v -> settingsDialog());
        bar.addView(settings, barLp(1.3f, 6));
        // Phone portrait: header scrolls sideways, buttons keep
        // full labels instead of squeezing to empty pills.
        android.widget.HorizontalScrollView barScroll =
                new android.widget.HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.setFillViewport(true);
        bar.setLayoutParams(new android.widget.FrameLayout.LayoutParams(headerBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT));
        headerBars.clear(); // only the live bar follows rotation
        headerBars.add(bar);
        barScroll.addView(bar);
        root.addView(barScroll);
        quranLoadingLine = makeLoadingLine();
        quranLoadingLine.setVisibility(quranLoading
                ? View.VISIBLE : View.INVISIBLE);
        root.addView(quranLoadingLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3)));

        // Row 2: search only, small ✕ inside, count + version pill.
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        quranCatSearch = Ui.field(this, "Search categories", false);
        quranCatSearch.setId(idCatSearch);
        quranCatSearch.setNextFocusDownId(idCatList);
        FrameLayout catBox = searchFieldBox(quranCatSearch, idSearch,
                idCatList);
        LinearLayout.LayoutParams csblp = new LinearLayout.LayoutParams(
                Ui.dp(this, 270), Ui.dp(this, 38));
        csblp.rightMargin = Ui.dp(this, 10);
        searchRow.addView(catBox, csblp);
        quranSearch = Ui.field(this, "Search reciters", false);
        quranSearch.setId(idSearch);
        quranSearch.setNextFocusLeftId(idCatSearch);
        quranSearch.setNextFocusDownId(idItemList);
        quranCount = Ui.text(this, "", ScrollLogic.countSp(), Ui.GOLD, true);
        quranCount.setSingleLine(true);
        quranCount.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quranCount.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout searchBox = searchFieldBox(quranSearch, idSort,
                idItemList, quranCount);
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0,
                Ui.dp(this, 38), 1f));
        TextView verLabel = Ui.text(this, versionLabel(), 14,
                Ui.TXT, true);
        verLabel.setSingleLine(true);
        verLabel.setGravity(Gravity.CENTER);
        verLabel.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 10));
        verLabel.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        vlp.leftMargin = Ui.dp(this, 10);
        searchRow.addView(verLabel, vlp);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = Ui.dp(this, 8);
        root.addView(searchRow, srlp);
        quranStatus = Ui.text(this, "Loading MP3Quran…", ScrollLogic.statusSp(), Ui.DIM,
                false);
        quranStatus.setSingleLine(true);
        quranStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = Ui.dp(this, 280);
        stlp.topMargin = Ui.dp(this, 2); stlp.bottomMargin = Ui.dp(this, 3);
        root.addView(quranStatus, stlp);
        // Reciter header (like Ahmed's other Quran app): full title
        // + favourite — shown at recitation/surah level. No download
        // (Ahmed: streaming only).
        quranDetailBar = new LinearLayout(this);
        quranDetailBar.setOrientation(LinearLayout.HORIZONTAL);
        quranDetailBar.setGravity(Gravity.CENTER_VERTICAL);
        quranDetailBar.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 10));
        quranDetailBar.setPadding(Ui.dp(this, 14), Ui.dp(this, 4),
                Ui.dp(this, 8), Ui.dp(this, 4));
        quranDetailTitle = Ui.text(this, "", ScrollLogic.listTitleSp(), Ui.TXT, true);
        // Two lines max, never clipped by the bar (header truncation,
        // Ahmed): Arabic title + recitation label stay readable.
        quranDetailTitle.setMaxLines(1);
        // Arabic title first: font padding on (Naskh metrics
        // must not clip), start gravity + end padding so the
        // name never runs under the Favourite button / edge.
        quranDetailTitle.setIncludeFontPadding(true);
        quranDetailTitle.setGravity(Gravity.CENTER_VERTICAL
                | Gravity.START);
        quranDetailTitle.setPadding(0, 0, Ui.dp(this, 12), 0);
        quranDetailTitle.setTextDirection(
                View.TEXT_DIRECTION_FIRST_STRONG);
        quranDetailTitle.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        quranDetailTitle.setTypeface(Ui.quranFont(this, true));
        quranDetailBar.addView(quranDetailTitle,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quranFavBtn = headerBtn("♡ Favourite");
        quranFavBtn.setOnClickListener(v -> quranToggleHeaderFav());
        quranDetailBar.addView(quranFavBtn, barLp(1.5f, 8));
        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 38));
        dblp.leftMargin = Ui.dp(this, 280);
        dblp.bottomMargin = Ui.dp(this, 6);
        quranDetailBar.setVisibility(View.GONE);
        root.addView(quranDetailBar, dblp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        quranCatList = new ListView(this);
        quranCatList.setId(idCatList);
        quranCatList.setNextFocusUpId(idCatSearch);
        quranCatList.setNextFocusRightId(idItemList);
        quranItemList = new ListView(this);
        quranItemList.setId(idItemList);
        quranItemList.setNextFocusUpId(idSearch);
        quranItemList.setNextFocusLeftId(idCatList);
        for (ListView lv : new ListView[]{quranCatList, quranItemList}) {
            lv.setDivider(null); lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setClipToPadding(false);
            lv.setCacheColorHint(Ui.BG);
            lv.setScrollingCacheEnabled(false);
            lv.setAnimationCacheEnabled(false);
            lv.setBackgroundColor(0);
        }
        quranCatList.setPadding(0, Ui.dp(this, 2), Ui.dp(this, 10),
                Ui.dp(this, 8));
        quranItemList.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 8));
        body.addView(quranCatList, new LinearLayout.LayoutParams(
                Ui.dp(this, 280), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.addView(quranItemList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        quranGrid = new android.widget.GridView(this);
        quranGrid.setId(View.generateViewId());
        quranGrid.setNextFocusUpId(idSearch);
        quranGrid.setNextFocusLeftId(idCatList);
        quranGrid.setNumColumns(4);
        quranGrid.setBackgroundColor(0);
        quranGrid.setCacheColorHint(Ui.BG);
        quranGrid.setScrollingCacheEnabled(false);
        quranGrid.setAnimationCacheEnabled(false);
        quranGrid.setHorizontalSpacing(Ui.dp(this, 8));
        quranGrid.setVerticalSpacing(Ui.dp(this, 6));
        quranGrid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        quranGrid.setVerticalScrollBarEnabled(false);
        quranGrid.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 8));
        quranGrid.setClipToPadding(false);
        quranGrid.setVisibility(View.GONE);
        rightCol.addView(quranGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(rightCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        for (android.widget.AbsListView lv :
                new android.widget.AbsListView[]{quranCatList,
                        quranItemList, quranGrid}) {
            Ui.smoothList(lv);
        }
        android.widget.AbsListView.OnScrollListener quranScroll =
                new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(
                    android.widget.AbsListView v, int st) {
                quranScrollState = st;
                if (st == SCROLL_STATE_IDLE) {
                    // Wheel only looks: never sync selection.
                    if (v != quranCatList && !wheelSettling())
                        syncSelectionToVisible(v);
                    quranFlushDeferred();
                }
            }
            @Override public void onScroll(
                    android.widget.AbsListView v, int first,
                    int visible, int total) { }
        };
        quranCatList.setOnScrollListener(quranScroll);
        quranItemList.setOnScrollListener(quranScroll);
        quranGrid.setOnScrollListener(quranScroll);
        quranCatSearch.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable e) {
                pressGen++; quranBindCats();
            }
            @Override public void beforeTextChanged(CharSequence a,
                    int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b,
                    int c, int d) { }
        });
        quranSearch.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable e) {
                if (quranSuppressSearch) return;
                pressGen++;
                final long g = ++quranSearchGen;
                ui.postDelayed(() -> {
                    if (g == quranSearchGen && screen == SCR_QURAN) {
                        quranRebuildRows(true);
                        quranApiSearch(quranQuery());
                    }
                }, 150);
            }
            @Override public void beforeTextChanged(CharSequence a,
                    int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b,
                    int c, int d) { }
        });
        quranCatList.setOnItemClickListener((p, v, pos, id) -> {
            if (staleOkPress()) return;
            quranCatInputAt = System.currentTimeMillis();
            quranSelectCat(pos);
        });
        android.view.View.OnTouchListener quranPressTrack = (v, e) -> {
            quranCatInputAt = System.currentTimeMillis();
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { quranTouchDown = true; quranTouchDownAt = System.currentTimeMillis(); }
            else if (a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                quranTouchDown = false;
                // Flush deferred rebuild AFTER the click dispatch.
                ui.postDelayed(this::quranFlushDeferred, 80);
            }
            return false;
        };
        quranCatList.setOnTouchListener(quranPressTrack);
        quranItemList.setOnTouchListener(quranPressTrack);
        quranGrid.setOnTouchListener(quranPressTrack);
        quranCatList.setOnKeyListener((v, code, e) -> {
            if (e.getAction() == KeyEvent.ACTION_DOWN
                    && (code == KeyEvent.KEYCODE_DPAD_UP
                            || code == KeyEvent.KEYCODE_DPAD_DOWN))
                quranCatInputAt = System.currentTimeMillis();
            return false;
        });
        quranCatList.setOnFocusChangeListener((v, has) -> {
            if (has) {
                quranCatFocusGainAt = System.currentTimeMillis();
                quranCatFocusGainPos =
                        quranCatList.getSelectedItemPosition();
            }
        });
        quranCatList.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(
                    android.widget.AdapterView<?> p, View v, int pos,
                    long id) {
                if (!quranCatList.hasFocus()) return;
                // Focus merely arriving must not switch category
                // (selection sits on Favourites while Reciters is
                // applied, since we no longer scroll it to top).
                if (pos == quranCatFocusGainPos
                        && quranCatInputAt <= quranCatFocusGainAt
                        && System.currentTimeMillis()
                                - quranCatFocusGainAt < 600) return;
                if (pos == quranSuppressPos
                        && quranCatInputAt <= quranSuppressAt
                        && System.currentTimeMillis()
                                - quranSuppressAt < 1000) return;
                quranSelectCat(pos);
            }
            @Override public void onNothingSelected(
                    android.widget.AdapterView<?> p) { }
        });
        quranItemList.setOnItemClickListener((p, v, pos, id) ->
                quranRowClicked(pos));
        quranGrid.setOnItemClickListener((p, v, pos, id) ->
                quranRowClicked(pos));
        android.widget.AdapterView.OnItemLongClickListener longClick =
                (p, v, pos, id) -> {
                    if (pos >= 0 && pos < quranRows.size())
                        quranRowMenu(quranRows.get(pos));
                    return true;
                };
        quranItemList.setOnItemLongClickListener(longClick);
        quranGrid.setOnItemLongClickListener(longClick);

        quranAdapter = null; quranGridAdapter = null;
        quranCatAdapter = null;
        quranBindCats();
        quranRebuildRows(false);
        quranEnsureCatalogue();
        noteCleanExitOnce();
        if (focusTabOnEntry && quranTabBtn != null) {
            focusTabOnEntry = false;
            quranTabBtn.requestFocus();
        } else if (quranActiveList() != null)
            quranActiveList().requestFocus();
        ui.post(() -> suppressTabFocusSelect = false);
    }

    /** Clear search without scheduling a delayed rebuild that would
     *  rebind rows under the user's next press (first rows dead). */
    private void quranClearSearch() {
        quranSearchGen++;
        if (quranSearch != null && quranSearch.getText().length() > 0) {
            quranSuppressSearch = true;
            quranSearch.setText("");
            quranSuppressSearch = false;
        }
    }

    private void quranFlushDeferred() {
        if (screen != SCR_QURAN) return;
        if (quranPressActive()) {
            ui.postDelayed(this::quranFlushDeferred,
                    ScrollLogic.PRESS_STALE_MS + 100);
            return;
        }
        if (quranScrollState != android.widget.AbsListView
                .OnScrollListener.SCROLL_STATE_IDLE) {
            // Safety net if an idle event is ever lost.
            ui.postDelayed(() -> {
                if (quranPendingRebuild || quranPendingBindCats
                        || quranPendingBindRows) {
                    quranScrollState = android.widget.AbsListView
                            .OnScrollListener.SCROLL_STATE_IDLE;
                    quranFlushDeferred();
                }
            }, 900);
            return;
        }
        if (quranPendingBindCats) {
            quranPendingBindCats = false;
            quranBindCats();
        }
        if (quranPendingRebuild) {
            boolean reset = quranPendingReset;
            quranPendingRebuild = false;
            quranPendingReset = false;
            quranRebuildRows(reset);
        } else if (quranPendingBindRows) {
            quranPendingBindRows = false;
            quranBindRows(false);
        }
    }

    /** Account switch from MP3Quran: relabel only, tab
     *  unaffected. Same selectable-arrow switcher as main. */
    private void quranAccountSwitcher(Button btn) {
        java.util.List<Account> list = store.accounts();
        showAccountSwitcher(list, switcherLabels(list, false),
                true, btn);
        probeSwitcher(list);
    }

    private boolean quranIsGrid() {
        return "Grid".equals(store.setting("quran_view", "List"));
    }

    private String quranViewLabel() {
        return quranIsGrid() ? "Grid" : "List";
    }

    private int quranColsSetting() {
        try {
            int v = Integer.parseInt(store.setting("quran_cols", "0"));
            return v >= 1 && v <= 10 ? v : 0;
        } catch (Exception e) { return 0; }
    }

    private int quranCols() {
        int hit = cachedQuranCols;
        if (hit > 0) return hit;
        int cols = StartLogic.effectiveCols(quranColsSetting(), uiSize());
        cachedQuranCols = cols;
        return cols;
    }

    private String quranSizeColsLabel() {
        return "Size";
    }

    private String quranSortLabel() {
        switch (store.setting("quran_sort", "A–Z")) {
            case "Z–A": return "Sort: Z to A";
            case "Provider order": return "Sort";
            case "Most recorded": return "Sort: Most recorded";
            default: return "Sort: A to Z";
        }
    }

    private void quranSortDialog() {
        String[] opts = {"A–Z", "Z–A", "Most recorded", "Provider order"};
        String cur = store.setting("quran_sort", "A–Z");
        int checked = 0;
        for (int i = 0; i < opts.length; i++)
            if (opts[i].equals(cur)) checked = i;
        Ui.showCyclic(Ui.dialog(this).setTitle("Sort — " + cur)
                .setSingleChoiceItems(opts, checked, (d, w) -> {
                    d.dismiss();
                    store.setSetting("quran_sort", opts[w]);
                    if (quranSortBtn != null)
                        quranSortBtn.setText(quranSortLabel());
                    quranRebuildRows(true);
                }));
    }

    // ---- catalogue load / refresh ----
    private void quranEnsureCatalogue() {
        if (quranCat != null) {
            if (QuranLogic.stale(quranCat.updatedAt,
                    System.currentTimeMillis()))
                quranFetch(false);
            return;
        }
        new Thread(() -> {
            Quran.Catalogue cached = Quran.loadCache(this);
            ui.post(() -> {
                if (screen != SCR_QURAN) {
                    if (cached != null && quranCat == null)
                        quranCat = cached;
                    return;
                }
                if (cached != null) {
                    quranCat = cached;
                    quranBindCats();
                    quranRebuildRows(false);
                    applyPendingQuranState();
                    if (cached.needsDetailRefresh()
                            || QuranLogic.stale(cached.updatedAt,
                            System.currentTimeMillis()))
                        quranFetch(false);
                } else {
                    quranFetch(false);
                }
            });
        }, "quran-cache").start();
    }

    private void quranFetch(boolean manual) {
        if (quranLoading) {
            // Manual Refresh during a fetch gave no
            // feedback at all: say it is already running.
            if (manual) {
                if (quranStatus != null)
                    quranStatus.setText(
                            "Updating from mp3quran.net…");
                Toast.makeText(this, "Already updating MP3Quran…",
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        setQuranLoading(true);
        if (quranStatus != null)
            quranStatus.setText(manual || quranCat == null
                    ? "Updating from mp3quran.net…"
                    : quranStatusText());
        new Thread(() -> {
            try {
                Quran.Catalogue cat = Quran.fetch(this, store, quranCat);
                ui.post(() -> {
                    setQuranLoading(false);
                    quranFetchFailed = false;
                    quranCat = cat;
                    if (screen == SCR_QURAN) {
                        // Publish must not rebind under a press in
                        // progress (cancels the click, as on home).
                        applyPendingQuranState();
                        quranBindCats(); // deferred if press active
                        quranRebuildRows(false);
                        if (quranStatus != null)
                            quranStatus.setText(quranStatusText());
                        Toast.makeText(this, "MP3Quran updated: "
                                + cat.reciters.size() + " reciters · "
                                + cat.radios.size() + " radios",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                BugReport.error("MP3Quran update failed",
                        e.getClass().getSimpleName() + ": "
                                + e.getMessage());
                ui.post(() -> {
                    setQuranLoading(false);
                    quranFetchFailed = quranCat == null;
                    quranError = e.getMessage() == null
                            ? "Could not load MP3Quran" : e.getMessage();
                    if (screen == SCR_QURAN) {
                        quranRebuildRows(false);
                        if (quranStatus != null)
                            quranStatus.setText(quranCat == null
                                    ? quranError
                                    : "MP3Quran update failed — "
                                            + "showing saved list.");
                        Toast.makeText(this, quranCat == null
                                ? quranError
                                : "MP3Quran update failed — showing "
                                        + "saved list.",
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "quran-fetch").start();
    }

    private String quranStatusText() {
        if (quranCat == null)
            return quranFetchFailed ? quranError
                    : "Loading MP3Quran from mp3quran.net…";
        StringBuilder sb = new StringBuilder("Audio from mp3quran.net");
        if (quranLevel == QLV_SURAHS && quranRecitation != null)
            sb.append("  ·  ").append(QuranLogic.isolate(
                    quranRecitation.reciterName))
              .append("  ·  ").append(QuranLogic.isolate(
                    quranRecitation.label()));
        else if (quranLevel == QLV_RECITATIONS && quranReciter != null)
            sb.append("  ·  ").append(QuranLogic.isolate(
                    "القرآن الكريم بصوت " + quranReciter.name));
        else sb.append("  ·  ").append(QuranLogic.isolate(
                quranCatLabel));
        sb.append("  ·  updated ").append(ageText(quranCat.updatedAt));
        if (quranLoading) sb.append("  ·  updating…");
        return sb.toString();
    }

    // ---- left categories ----
    private void quranBuildCats() {
        quranCats.clear();
        int fav = 0, cont = 0;
        synchronized (store.favs) {
            for (String k : store.favs)
                if (QuranLogic.isQuranKey(k)) fav++;
        }
        // Count what Continue SHOWS: latest surah per
        // recitation only, like one row per series; reciter
        // history is not a Continue row.
        java.util.Set<String> contGroups = new java.util.HashSet<>();
        for (Store.Hist h : store.history()) {
            String g = QuranLogic.continueGroupKey(h.key);
            if (!g.isEmpty()) contGroups.add(g);
        }
        cont = contGroups.size();
        quranCats.add(new String[]{"★ Favourites", "0", "",
                String.valueOf(fav)});
        quranCats.add(new String[]{"↺ Continue", "1", "",
                String.valueOf(cont)});
        quranCats.add(new String[]{"Reciters", "2", "",
                quranCat == null ? "" : String.valueOf(
                        quranCat.reciters.size())});
        quranCats.add(new String[]{"Radios", "3", "",
                quranCat == null ? "" : String.valueOf(
                        quranCat.radios.size())});
        if (quranCat != null) {
            // Riwayah + style filters from the data itself.
            java.util.Map<String, Integer> riw =
                    new java.util.LinkedHashMap<>();
            java.util.Map<String, String> riwName =
                    new java.util.HashMap<>();
            java.util.Map<String, Integer> sty =
                    new java.util.LinkedHashMap<>();
            java.util.Set<String> seenR = new java.util.HashSet<>();
            java.util.Set<String> seenS = new java.util.HashSet<>();
            for (Quran.Recitation rc : quranCat.recitations) {
                if (!rc.riwayahCode.isEmpty()
                        && seenR.add(rc.reciterCode + "|"
                                + rc.riwayahCode)) {
                    riw.put(rc.riwayahCode, riw.get(rc.riwayahCode) == null
                            ? 1 : riw.get(rc.riwayahCode) + 1);
                    riwName.put(rc.riwayahCode, rc.riwayah);
                }
                if (!rc.style.isEmpty()
                        && seenS.add(rc.reciterCode + "|" + rc.style))
                    sty.put(rc.style, sty.get(rc.style) == null
                            ? 1 : sty.get(rc.style) + 1);
            }
            List<java.util.Map.Entry<String, Integer>> riwList =
                    new ArrayList<>(riw.entrySet());
            java.util.Collections.sort(riwList,
                    (a, b) -> Integer.compare(b.getValue(),
                    a.getValue()));
            for (java.util.Map.Entry<String, Integer> e : riwList)
                quranCats.add(new String[]{riwName.get(e.getKey()), "4",
                        e.getKey(), String.valueOf(e.getValue())});
            for (String st : new String[]{"murattal", "mujawwad",
                    "muallim", "featured", "archival"}) {
                Integer n = sty.get(st);
                if (n != null && n > 0)
                    quranCats.add(new String[]{
                            QuranLogic.styleLabel(st), "5", st,
                            String.valueOf(n)});
            }
        }
    }

    private List<String[]> quranShownCats() {
        String q = quranCatSearch == null ? ""
                : quranCatSearch.getText().toString().trim();
        if (q.isEmpty()) return quranCats;
        java.util.List<String> qToks = SearchIndex.tokenize(q);
        List<String[]> out = new ArrayList<>();
        for (String[] c : quranCats)
            if (QuranLogic.matchesTokens(qToks, c[0])) out.add(c);
        return out;
    }

    private void quranBindCats() {
        if (screen != SCR_QURAN || quranCatList == null) return;
        if (quranPressActive() || quranScrollState
                != android.widget.AbsListView.OnScrollListener
                        .SCROLL_STATE_IDLE) {
            quranPendingBindCats = true;
            if (!quranPressActive()) quranFlushDeferred();
            else ui.postDelayed(this::quranFlushDeferred,
                    ScrollLogic.PRESS_STALE_MS + 100);
            return;
        }
        quranBuildCats();
        final List<String[]> shown = quranShownCats();
        if (quranCatAdapter == null) {
            // Own backing list: shown may alias quranCats itself.
            quranCatAdapter = new ArrayAdapter<String[]>(this,
                    android.R.layout.simple_list_item_1,
                    new ArrayList<>(shown)) {
                @Override public View getView(int pos, View convert,
                        ViewGroup parent) {
                    LinearLayout row;
                    TextView name, count;
                    QCatHolder h;
                    if (convert instanceof LinearLayout
                            && convert.getTag() instanceof QCatHolder) {
                        row = (LinearLayout) convert;
                        h = (QCatHolder) convert.getTag();
                        name = h.name; count = h.count;
                    } else {
                        row = new LinearLayout(getContext());
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(Ui.dp(getContext(), 14), 0,
                                Ui.dp(getContext(), 10), 0);
                        name = new TextView(getContext());
                        name.setSingleLine(true);
                        name.setEllipsize(
                                android.text.TextUtils.TruncateAt.END);
                        count = new TextView(getContext());
                        count.setTextColor(Ui.FAINT);
                        count.setSingleLine(true);
                        count.setGravity(Gravity.END
                                | Gravity.CENTER_VERTICAL);
                        count.setMinWidth(Ui.dp(getContext(), 52));
                        name.setPadding(0, 0, Ui.dp(getContext(), 12), 0);
                        name.setTextDirection(
                                View.TEXT_DIRECTION_FIRST_STRONG);
                        row.addView(name, new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT,
                                1f));
                        row.addView(count);
                        h = new QCatHolder();
                        h.row = row; h.name = name; h.count = count;
                        row.setTag(h);
                        // Listeners wired ONCE at creation (holder
                        // pos/identity updated per bind): rewiring
                        // click+press lambdas on every bind was
                        // per-frame allocation while scrolling.
                        row.setDescendantFocusability(
                                ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                        name.setClickable(false);
                        name.setFocusable(false);
                        count.setClickable(false);
                        count.setFocusable(false);
                        row.setClickable(true);
                        row.setFocusable(false);
                        final QCatHolder fh = h;
                        row.setOnClickListener(v -> {
                            quranCatInputAt =
                                    System.currentTimeMillis();
                            quranSelectCat(fh.pos);
                        });
                        guaranteedPress(row, 2,
                                () -> String.valueOf(fh.row
                                        .getContentDescription()),
                                key -> {
                                    quranCatInputAt =
                                            System.currentTimeMillis();
                                    List<String[]> now =
                                            quranShownCats();
                                    for (int i = 0; i < now.size(); i++)
                                        if (key.equals(now.get(i)[1]
                                                + ":" + now.get(i)[2])) {
                                            quranSelectCat(i); return;
                                        }
                                    Toast.makeText(MainActivity.this,
                                            "Categories changed — try again",
                                            Toast.LENGTH_SHORT).show();
                                }, null);
                    }
                    String[] c = getItem(pos);
                    h.pos = pos;
                    row.setContentDescription(c[1] + ":" + c[2]);
                    boolean sel = quranLevel == QLV_LIST
                            && Integer.parseInt(c[1]) == quranCatKind
                            && c[2].equals(quranCatValue);
                    Ui.setBg(row, Ui.HighlightDrawable.CAT, sel);
                    row.setLayoutParams(
                            new android.widget.AbsListView.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    scaledDp(ScrollLogic.catRowDp())));
                    name.setIncludeFontPadding(false);
                    count.setIncludeFontPadding(false);
                    name.setTypeface(Ui.quranFont(getContext(),
                            sel));
                    name.setTextSize(ScrollLogic.catNameSp() * uiScale());
                    name.setTextColor(sel ? Ui.TXT : Ui.DIM);
                    name.setTypeface(sel
                            ? android.graphics.Typeface.DEFAULT_BOLD
                            : android.graphics.Typeface.DEFAULT);
                    setTextIfChanged(name, c[0]);
                    count.setTextSize(ScrollLogic.catCountSp() * uiScale());
                    setTextIfChanged(count, c[3]);
                    return row;
                }
            };
            quranCatList.setAdapter(quranCatAdapter);
        } else {
            // No auto-notify: clear/addAll each notified and
            // sync-jumped a wheel-scrolled category list to
            // the stale selection before the preserving
            // notify could capture its scroll.
            quranCatAdapter.setNotifyOnChange(false);
            quranCatAdapter.clear();
            quranCatAdapter.addAll(shown);
            quranCatAdapter.setNotifyOnChange(true);
            notifyQuranCatsPreserving();
        }
        // Selection follows state; suppress its echo. Never move
        // it (and scroll) to a row outside the visible window: a
        // publish while wheel-scrolled deep in categories must
        // preserve scroll; the applied row stays highlighted by
        // state whenever it scrolls back into view.
        for (int i = 0; i < shown.size(); i++) {
            String[] c = shown.get(i);
            if (Integer.parseInt(c[1]) == quranCatKind
                    && c[2].equals(quranCatValue)) {
                // Only move selection with D-pad focus: unfocused
                // setSelection(2) scrolled Reciters to the top and
                // hid Favourites/Continue (Ahmed v0.9.19). The
                // applied row is highlighted by state regardless.
                if (ScrollLogic.mayMoveCategorySelection(
                                quranCatList.hasFocus())
                        && quranCatList.getSelectedItemPosition() != i) {
                    quranSuppressPos = i;
                    quranSuppressAt = System.currentTimeMillis();
                    Ui.selectInPlace(quranCatList, i);
                }
                break;
            }
        }
    }

    private void quranSelectCat(int pos) {
        clearPressFlags();
        List<String[]> shown = quranShownCats();
        if (pos < 0 || pos >= shown.size()) return;
        String[] c = shown.get(pos);
        int kind = Integer.parseInt(c[1]);
        if (quranLevel == QLV_LIST && kind == quranCatKind
                && c[2].equals(quranCatValue)) return;
        pressGen++;
        quranCatKind = kind;
        quranCatValue = c[2];
        quranCatLabel = c[0];
        quranLevel = QLV_LIST;
        quranReciter = null;
        quranRecitation = null;
        quranListSel = 0;
        quranClearSearch();
        quranBindCats(); // instant red highlight move
        quranRebuildRows(true);
    }

    // ---- rows ----
    private String quranQuery() {
        return quranSearch == null ? ""
                : quranSearch.getText().toString().trim();
    }

    private void quranRebuildRows(boolean resetScroll) {
        if (screen != SCR_QURAN) return;
        // NEVER rebind under a press: it cancels the click — the
        // first rows Ahmed tries right after opening a list died
        // when a delayed search/publish rebuild landed mid-press.
        if (quranPressActive()
                || (!resetScroll && quranScrollState
                        != android.widget.AbsListView.OnScrollListener
                                .SCROLL_STATE_IDLE)) {
            // Publish/favourite/API rebuild landing mid-scroll
            // rebinds rows and sync-layouts from the stale
            // selection at the top — the deep-scroll jump. Defer
            // to scroll-idle; user navigation (reset) is immediate.
            quranPendingRebuild = true;
            quranPendingReset |= resetScroll;
            if (!quranPressActive()) quranFlushDeferred();
            else ui.postDelayed(this::quranFlushDeferred,
                    ScrollLogic.PRESS_STALE_MS + 100);
            return;
        }
        quranRows.clear();
        String q = quranQuery();
        java.util.List<String> qToks = SearchIndex.tokenize(q);
        if (quranSearch != null) {
            String hint = quranLevel == QLV_SURAHS ? "Search surahs"
                    : quranLevel == QLV_RECITATIONS
                            ? "Search recitations"
                    : quranCatKind == QCAT_RADIOS ? "Search radios"
                    : quranCatKind == QCAT_FAV ? "Search favourites"
                    : quranCatKind == QCAT_CONT ? "Search continue"
                    : "Search reciters";
            if (!hint.equals(quranSearch.getHint()))
                quranSearch.setHint(hint);
        }
        if (quranCat == null) {
            QRow r = new QRow();
            r.action = 4;
            r.title = quranFetchFailed ? "Could not load MP3Quran"
                    : "Loading MP3Quran…";
            r.sub = quranFetchFailed
                    ? quranError + "  ·  press OK to retry"
                    : "Reciters, surahs and radios from mp3quran.net";
            r.dim = !quranFetchFailed;
            quranRows.add(r);
        } else if (quranLevel == QLV_SURAHS && quranRecitation != null) {
            for (Quran.Surah s : quranCat.surahs) {
                if (!QuranLogic.matchesTokens(qToks, s.name, s.code,
                        String.valueOf(s.number))) continue;
                QRow r = new QRow();
                r.action = 2;
                r.surah = s.number;
                r.ref = quranRecitation;
                r.key = QuranLogic.surahKey(quranRecitation.code,
                        s.number);
                boolean avail = quranRecitation.surahs[s.number];
                r.dim = !avail;
                r.title = s.number + ".  سورة " + s.name;
                r.resume = store.resume(r.key);
                r.dur = store.duration(r.key);
                r.sub = !avail ? "Not available in this recitation"
                        : QuranLogic.joinDetails(
                            QuranLogic.resumeLabel(r.resume, r.dur),
                            s.ayahs > 0 ? s.ayahs + " ayahs" : "",
                            QuranLogic.revelationLabel(s.revelation),
                            s.juzStart > 0 ? "جزء " + s.juzStart
                                + (s.juzEnd > s.juzStart
                                    ? "-" + s.juzEnd : "") : "",
                            s.hizbStart > 0 ? "حزب " + s.hizbStart
                                + (s.hizbEnd > s.hizbStart
                                    ? "-" + s.hizbEnd : "") : "",
                            store.favs.contains(r.key) ? "★" : "");
                quranRows.add(r);
            }
        } else if (quranLevel == QLV_RECITATIONS
                && quranReciter != null) {
            List<Quran.Recitation> list =
                    quranCat.byReciter.get(quranReciter.code);
            if (list != null) for (Quran.Recitation rc : list) {
                if (!QuranLogic.matchesTokens(qToks, rc.name, rc.riwayah,
                        QuranLogic.styleLabel(rc.style),
                        rc.tariq, rc.wajh)) continue;
                QRow r = new QRow();
                r.action = 1;
                r.ref = rc;
                r.key = QuranLogic.reciterKey(rc.reciterCode);
                r.title = rc.label();
                r.sub = QuranLogic.joinDetails(
                        rc.surahCount + " surahs"
                            + (rc.complete || rc.surahCount == 114
                                ? " · complete" : ""),
                        QuranLogic.durationLabel(rc.durationMs),
                        rc.tariq.isEmpty() ? "" : "طريق " + rc.tariq,
                        QuranLogic.wajhLabel(rc.wajh),
                        rc.hasTimings ? "ayah timings" : "");
                quranRows.add(r);
            }
        } else if (quranCatKind == QCAT_RADIOS) {
            for (Quran.Radio radio : quranCat.radios) {
                if (!QuranLogic.matchesTokens(qToks, radio.name,
                        radio.category)) continue;
                QRow r = new QRow();
                r.action = 3;
                r.ref = radio;
                r.key = QuranLogic.radioKey(radio.id);
                r.title = radio.name;
                r.sub = QuranLogic.joinDetails(radio.category,
                        radio.riwayah, radio.reciterName,
                        radio.playlist ? "playlist" : "live radio",
                        store.favs.contains(r.key) ? "★" : "");
                quranRows.add(r);
            }
            quranSortRows();
        } else if (quranCatKind == QCAT_FAV
                || quranCatKind == QCAT_CONT) {
            quranBuildKeyRows(q);
        } else {
            for (Quran.Reciter rec : quranCat.reciters) {
                if (quranCatKind == QCAT_RIWAYAH
                        || quranCatKind == QCAT_STYLE) {
                    List<Quran.Recitation> list =
                            quranCat.byReciter.get(rec.code);
                    boolean has = false;
                    if (list != null) for (Quran.Recitation rc : list) {
                        if (quranCatKind == QCAT_RIWAYAH
                                ? quranCatValue.equals(rc.riwayahCode)
                                : quranCatValue.equals(rc.style)) {
                            has = true;
                            break;
                        }
                    }
                    if (!has) continue;
                }
                if (!QuranLogic.matchesTokens(qToks, rec.name, rec.latin))
                    continue;
                QRow r = new QRow();
                r.action = 0;
                r.ref = rec;
                r.key = QuranLogic.reciterKey(rec.code);
                r.title = rec.name;
                r.sub = QuranLogic.joinDetails(rec.latin,
                        rec.recitations + (rec.recitations == 1
                                ? " recitation" : " recitations"),
                        quranReciterSummary(rec),
                        store.favs.contains(r.key) ? "★" : "");
                quranRows.add(r);
            }
            quranSortRows();
        }
        if (quranRows.isEmpty() && quranCat != null) {
            QRow r = new QRow();
            r.action = 4;
            r.dim = true;
            r.title = quranCatKind == QCAT_FAV
                    && quranLevel == QLV_LIST
                    ? "No MP3Quran favourites yet"
                    : quranCatKind == QCAT_CONT
                            && quranLevel == QLV_LIST
                            ? "Nothing to continue yet"
                            : "Nothing matches";
            r.sub = "Long-press a reciter, surah or radio to favourite it.";
            quranRows.add(r);
        }
        quranBindRows(resetScroll);
        quranUpdateCount();
        quranUpdateDetailBar();
        if (quranStatus != null)
            setTextIfChanged(quranStatus, quranStatusText());
    }

    private void quranBuildKeyRows(String q) {
        java.util.List<String> qToks = SearchIndex.tokenize(q);
        List<String> keys = new ArrayList<>();
        java.util.Map<String, String> names =
                new java.util.HashMap<>();
        if (quranCatKind == QCAT_FAV) {
            synchronized (store.favs) {
                for (String k : store.favs)
                    if (QuranLogic.isQuranKey(k)) keys.add(k);
            }
            for (Store.Hist h : store.history()) names.put(h.key, h.name);
        } else {
            // Latest only, like Series Continue: history is
            // newest-first, first surah per recitation wins;
            // older surahs of it stay in history/resume but
            // do not fill Continue. Favourites above unchanged.
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Store.Hist h : store.history()) {
                String g = QuranLogic.continueGroupKey(h.key);
                if (g.isEmpty() || !seen.add(g)) continue;
                keys.add(h.key);
                names.put(h.key, h.name);
            }
        }
        for (String key : keys) {
            QRow r = quranRowForKey(key, names.get(key));
            if (r == null) continue;
            if (!QuranLogic.matchesTokens(qToks, r.title, r.sub)) continue;
            quranRows.add(r);
        }
    }

    /** Resolve a favourite/history key to a playable row, or null. */
    private QRow quranRowForKey(String key, String histName) {
        if (quranCat == null) return null;
        int kind = QuranLogic.keyKind(key);
        QRow r = new QRow();
        r.key = key;
        if (kind == QuranLogic.KIND_RECITER) {
            Quran.Reciter rec = quranCat.reciterByCode.get(
                    QuranLogic.idOf(key));
            if (rec == null) return null;
            r.action = 0;
            r.ref = rec;
            r.title = rec.name;
            r.sub = QuranLogic.joinDetails(rec.latin,
                    rec.recitations + " recitations", "★");
            return r;
        }
        if (kind == QuranLogic.KIND_RADIO) {
            for (Quran.Radio radio : quranCat.radios)
                if (radio.id.equals(QuranLogic.idOf(key))) {
                    r.action = 3;
                    r.ref = radio;
                    r.title = radio.name;
                    r.sub = QuranLogic.joinDetails(radio.category,
                            radio.riwayah, "radio");
                    return r;
                }
            return null;
        }
        if (kind == QuranLogic.KIND_SURAH) {
            Quran.Recitation rc = quranCat.recitationByCode.get(
                    QuranLogic.recitationOf(key));
            int n = QuranLogic.surahOf(key);
            if (rc == null || n < 1) return null;
            Quran.Surah s = quranCat.surah(n);
            r.action = 2;
            r.ref = rc;
            r.surah = n;
            r.dim = !rc.surahs[n];
            // Title = surah only. History name repeated reciter
            // and pushed resume time off the row (screenshot).
            r.title = n + ".  سورة " + (s == null ? "" : s.name);
            r.resume = store.resume(key);
            r.dur = store.duration(key);
            r.sub = QuranLogic.joinDetails(
                    QuranLogic.resumeLabel(r.resume, r.dur),
                    rc.reciterName, rc.label(),
                    store.favs.contains(key) ? "★" : "");
            return r;
        }
        return null;
    }

    private void quranSortRows() {
        String sort = store.setting("quran_sort", "A–Z");
        if ("Provider order".equals(sort)) return;
        // Normalise/score once per row, not per comparison
        // (~1,900 comparisons for the reciter list).
        java.util.Map<QRow, String> norm =
                new java.util.IdentityHashMap<>();
        for (QRow r : quranRows)
            norm.put(r, SearchIndex.normalize(r.title));
        if ("Most recorded".equals(sort)) {
            java.util.Map<QRow, Integer> score =
                    new java.util.IdentityHashMap<>();
            for (QRow r : quranRows)
                score.put(r, quranRecordedScore(r));
            java.util.Collections.sort(quranRows, (a, b) -> {
                int d = Integer.compare(score.get(b), score.get(a));
                return d != 0 ? d
                        : norm.get(a).compareTo(norm.get(b));
            });
            return;
        }
        boolean desc = "Z–A".equals(sort);
        java.util.Collections.sort(quranRows, (a, b) -> desc
                ? norm.get(b).compareTo(norm.get(a))
                : norm.get(a).compareTo(norm.get(b)));
    }

    private int quranRecordedScore(QRow r) {
        if (r.ref instanceof Quran.Reciter && quranCat != null) {
            Quran.Reciter rec = (Quran.Reciter) r.ref;
            int score = rec.recitations * 1000;
            List<Quran.Recitation> list =
                    quranCat.byReciter.get(rec.code);
            if (list != null)
                for (Quran.Recitation rc : list) score += rc.surahCount;
            return score;
        }
        return 0;
    }

    /**
     * API search as-you-type (fuzzy, e.g. "hussary"): local results
     * already showed instantly; this appends any reciter the API
     * matched that local filtering missed. Offline = local only.
     */
    private long quranSearchGen;
    private void quranApiSearch(String q) {
        if (quranCat == null || q.length() < 2
                || quranLevel != QLV_LIST
                || quranCatKind == QCAT_RADIOS
                || quranCatKind == QCAT_FAV
                || quranCatKind == QCAT_CONT) return;
        final long gen = ++quranSearchGen;
        new Thread(() -> {
            try {
                String url = "https://api.mp3quran.net/v4/search?q="
                        + java.net.URLEncoder.encode(q, "UTF-8")
                        + "&type=reciter";
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection)
                                new java.net.URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent",
                        "EgyMayorStreamMuse");
                if (c.getResponseCode() != 200) return;
                java.io.InputStream in = c.getInputStream();
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                JSONObject data = new JSONObject(new String(
                        bos.toByteArray(),
                        java.nio.charset.StandardCharsets.UTF_8))
                        .optJSONObject("data");
                JSONArray recs = data == null ? null
                        : data.optJSONArray("reciters");
                if (recs == null) return;
                List<String> codes = new ArrayList<>();
                for (int i = 0; i < recs.length(); i++) {
                    JSONObject o = recs.optJSONObject(i);
                    if (o != null) codes.add(o.optString("code"));
                }
                ui.post(() -> {
                    if (gen != quranSearchGen || screen != SCR_QURAN
                            || quranCat == null
                            || quranLevel != QLV_LIST
                            || quranCatKind == QCAT_RADIOS
                            || quranCatKind == QCAT_FAV
                            || quranCatKind == QCAT_CONT
                            || !q.equals(quranQuery())) return;
                    boolean added = false;
                    for (String code : codes) {
                        boolean present = false;
                        for (QRow r : quranRows)
                            if (r.ref instanceof Quran.Reciter
                                    && ((Quran.Reciter) r.ref).code
                                            .equals(code)) {
                                present = true;
                                break;
                            }
                        if (present) continue;
                        Quran.Reciter rec =
                                quranCat.reciterByCode.get(code);
                        if (rec == null) continue;
                        // Same category filter as local rows:
                        // an API match outside the selected
                        // riwayah/style must not leak in.
                        if (quranCatKind == QCAT_RIWAYAH
                                || quranCatKind == QCAT_STYLE) {
                            List<Quran.Recitation> list =
                                    quranCat.byReciter.get(rec.code);
                            boolean has = false;
                            if (list != null)
                                for (Quran.Recitation rc : list)
                                    if (quranCatKind == QCAT_RIWAYAH
                                            ? quranCatValue.equals(
                                                    rc.riwayahCode)
                                            : quranCatValue.equals(
                                                    rc.style)) {
                                        has = true; break;
                                    }
                            if (!has) continue;
                        }
                        QRow r = new QRow();
                        r.action = 0;
                        r.ref = rec;
                        r.key = QuranLogic.reciterKey(rec.code);
                        r.title = rec.name;
                        r.sub = rec.latin + "  ·  API match";
                        quranRows.add(r);
                        added = true;
                    }
                    if (added) {
                        // Drop the "Nothing matches"
                        // placeholder and honour the sort:
                        // API rows used to append unsorted
                        // below it.
                        for (int i = quranRows.size() - 1;
                                i >= 0; i--)
                            if (quranRows.get(i).action == 4)
                                quranRows.remove(i);
                        quranSortRows();
                        quranBindRows(false);
                        quranUpdateCount();
                    }
                });
            } catch (Exception ignored) { /* local results stand */ }
        }, "quran-search").start();
    }

    private void setQuranLoading(boolean on) {
        quranLoading = on;
        if (quranLoadingLine != null)
            quranLoadingLine.setVisibility(on
                    ? View.VISIBLE : View.INVISIBLE);
    }

    private void quranUpdateCount() {
        if (quranCount == null) return;
        String text;
        if (quranCat == null) text = "";
        else if (quranLevel == QLV_SURAHS) {
            if (quranRecitation == null) text = "";
            else if (quranQuery().isEmpty())
                text = quranRecitation.surahCount + " surahs";
            else {
                // Filtered: count matching surah rows,
                // not the recitation's full surah count.
                int n = 0;
                for (QRow r : quranRows)
                    if (r.action == 2) n++;
                text = n + (n == 1 ? " surah" : " surahs");
            }
        }
        else if (quranLevel == QLV_RECITATIONS)
            text = quranRows.size() + " recitations";
        else if (quranCatKind == QCAT_RADIOS)
            text = quranRows.size() + " radios";
        else if (quranCatKind == QCAT_FAV
                || quranCatKind == QCAT_CONT)
            text = quranRows.size() + " items";
        else text = quranRows.size() + " reciters";
        setTextIfChanged(quranCount, text);
    }

    private static String fmtClock(long ms) {
        return ScrollLogic.formatClockMs(ms);
    }

    private void quranBindRows(boolean resetScroll) {
        if (screen != SCR_QURAN || quranItemList == null) return;
        if (quranPressActive()
                || (!resetScroll && quranScrollState
                        != android.widget.AbsListView.OnScrollListener
                                .SCROLL_STATE_IDLE)) {
            quranPendingBindRows = true;
            if (resetScroll) {
                quranPendingRebuild = true;
                quranPendingReset = true;
            }
            if (!quranPressActive()) quranFlushDeferred();
            else ui.postDelayed(this::quranFlushDeferred,
                    ScrollLogic.PRESS_STALE_MS + 100);
            return;
        }
        boolean grid = quranIsGrid() && quranLevel == QLV_LIST;
        android.widget.AbsListView qVisible =
                quranGrid.getVisibility() == View.VISIBLE
                        ? quranGrid : quranItemList;
        android.widget.AbsListView qActive =
                grid ? quranGrid : quranItemList;
        boolean qTransfer = qVisible != qActive && qVisible.hasFocus();
        int qFirst = qVisible.getFirstVisiblePosition();
        int qLast = qVisible.getLastVisiblePosition();
        int qTransferSel = qVisible.getSelectedItemPosition();
        View qTransferChild = qVisible.getChildAt(
                qTransferSel - qFirst);
        int qTransferTop = qTransferChild == null ? -1
                : qTransferChild.getTop() - qVisible.getPaddingTop();
        View qFirstChild = qVisible.getChildAt(0);
        int qTop = qFirstChild == null ? 0
                : qFirstChild.getTop() - qVisible.getPaddingTop();
        int targetId = grid ? quranGrid.getId() : quranItemList.getId();
        if (quranSearch != null) quranSearch.setNextFocusDownId(targetId);
        if (quranCatList != null) quranCatList.setNextFocusRightId(targetId);
        if (quranViewBtn != null) quranViewBtn.setNextFocusDownId(targetId);
        if (quranColsBtn != null) quranColsBtn.setNextFocusDownId(targetId);
        if (quranSortBtn != null) quranSortBtn.setNextFocusDownId(targetId);
        quranItemList.setVisibility(grid ? View.GONE : View.VISIBLE);
        quranGrid.setVisibility(grid ? View.VISIBLE : View.GONE);
        if (grid && quranGrid.getNumColumns() != quranCols())
            quranGrid.setNumColumns(quranCols());
        if (quranAdapter == null) {
            quranAdapter = new ArrayAdapter<QRow>(this,
                    android.R.layout.simple_list_item_1, quranRows) {
                @Override public View getView(int pos, View convert,
                        ViewGroup parent) {
                    return quranRowView(getItem(pos), pos, convert, false);
                }
            };
            quranItemList.setAdapter(quranAdapter);
        } else notifyPreserving(quranItemList, quranAdapter);
        if (quranGridAdapter == null) {
            quranGridAdapter = new ArrayAdapter<QRow>(this,
                    android.R.layout.simple_list_item_1, quranRows) {
                @Override public View getView(int pos, View convert,
                        ViewGroup parent) {
                    return quranRowView(getItem(pos), pos, convert, true);
                }
            };
            quranGrid.setAdapter(quranGridAdapter);
        } else notifyPreserving(quranGrid, quranGridAdapter);
        if (resetScroll) {
            restoreQuranPending = false; // fresh list wins
            if (!quranRows.isEmpty()) {
                quranItemList.setSelectionFromTop(0, 0);
                quranGrid.setSelectionFromTop(0, 0);
            }
        } else if (restoreQuranPending && !quranRows.isEmpty()) {
            // Back from tab/Settings/login/error log: selected
            // row in its saved place; wheel-scrolled away from
            // it, the saved scroll only.
            restoreQuranPending = false;
            if (savedQuranSel >= 0 && (savedQuranLast
                            < savedQuranFirst
                    || ScrollLogic.selInWindow(savedQuranFirst,
                            savedQuranLast, savedQuranSel))) {
                int sel = Math.min(savedQuranSel,
                        quranRows.size() - 1);
                View any = qActive.getChildAt(0);
                int rowH = any != null && any.getHeight() > 0
                        ? any.getHeight()
                        : Ui.dp(this, grid ? 64 : 40);
                qActive.setSelectionFromTop(sel,
                        ScrollLogic.restoreSelOffsetCols(
                                savedQuranFirst, savedQuranTop,
                                sel, grid ? quranCols() : 1,
                                rowH, qActive.getHeight()));
            } else {
                qActive.setSelectionFromTop(
                        ScrollLogic.restoreFirst(savedQuranFirst,
                                quranRows.size()),
                        savedQuranTop);
            }
        } else if (qVisible != qActive && !quranRows.isEmpty()) {
            // List<->grid (mouse click included, focus on the
            // button): selection/scroll carry over, never back
            // to the top or the other surface's stale place.
            if (ScrollLogic.selInWindow(qFirst, qLast,
                    qTransferSel)) {
                int ts = Math.min(qTransferSel,
                        quranRows.size() - 1);
                if (qTransferTop >= 0)
                    qActive.setSelectionFromTop(ts, qTransferTop);
                else Ui.selectInPlace(qActive, ts);
            } else {
                qActive.setSelectionFromTop(
                        ScrollLogic.restoreFirst(qFirst,
                                quranRows.size()), qTop);
            }
        }
        if (qTransfer) qActive.requestFocus();
    }

    private View quranRowView(QRow r, int pos, View convert,
            boolean grid) {
        // Title FIRST, sub second (Ahmed: Arabic reciter name
        // clipped at the right edge). Title+sub in ONE ellipsized
        // line let the long Latin sub eat the Arabic title.
        // Same layout as Live/Movies/Series rows: title measured
        // first at its full width (wrap-content, unweighted),
        // sub gets only the remaining width and ellipsizes.
        // No fixed child heights: wrap-content + font padding,
        // so Arabic metrics grow the row instead of clipping
        // (the v0.9.18-0.9.23 failure was fixed heights).
        LinearLayout row;
        QHolder h;
        TextView titleV, subV;
        if (convert instanceof LinearLayout
                && convert.getTag() instanceof QHolder) {
            row = (LinearLayout) convert;
            h = (QHolder) convert.getTag();
            titleV = h.title; subV = h.sub;
        } else {
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(Ui.focusBg(this));
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 4),
                    Ui.dp(this, 14), Ui.dp(this, 4));
            row.setDescendantFocusability(
                    ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            h = new QHolder();
            h.texts = new LinearLayout(this);
            h.texts.setGravity(Gravity.CENTER_VERTICAL);
            titleV = h.title = new TextView(this);
            titleV.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            titleV.setIncludeFontPadding(true);
            titleV.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleV.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            subV = h.sub = new TextView(this);
            subV.setTextColor(Ui.DIM);
            subV.setSingleLine(true);
            subV.setIncludeFontPadding(true);
            subV.setEllipsize(android.text.TextUtils.TruncateAt.END);
            subV.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            h.texts.addView(titleV);
            h.texts.addView(subV);
            row.addView(h.texts, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            // Resume only: thin progress bar below the row text,
            // same bar as Movies/Series posters. GONE otherwise.
            h.bar = makeBar();
            LinearLayout.LayoutParams barLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Ui.dp(this, 4));
            barLp.topMargin = Ui.dp(this, 3);
            row.addView(h.bar.track, barLp);
            titleV.setClickable(false); titleV.setFocusable(false);
            subV.setClickable(false); subV.setFocusable(false);
            h.row = row;
            row.setTag(h);
            // Listeners wired ONCE at creation (holder pos /
            // content-description identity updated per bind),
            // same as the home grid cells.
            final QHolder fh = h;
            row.setOnClickListener(v -> quranRowClicked(fh.pos));
            guaranteedPress(row, 2,
                    () -> String.valueOf(
                            fh.row.getContentDescription()),
                    key -> {
                        for (int i = 0; i < quranRows.size(); i++) {
                            QRow q = quranRows.get(i);
                            String t = QuranLogic.dedupeNumberLabel(
                                    q.title == null
                                            || q.title.isEmpty()
                                            ? q.sub : q.title);
                            if (key.equals(q.action + ":" + q.key
                                    + ":" + q.surah + ":" + t)) {
                                quranRowClicked(i); return;
                            }
                        }
                        Toast.makeText(this,
                                "List changed — try again",
                                Toast.LENGTH_SHORT).show();
                    },
                    key -> {
                        for (QRow q : quranRows) {
                            String t = QuranLogic.dedupeNumberLabel(
                                    q.title == null
                                            || q.title.isEmpty()
                                            ? q.sub : q.title);
                            if (key.equals(q.action + ":" + q.key
                                    + ":" + q.surah + ":" + t)) {
                                quranRowMenu(q); return;
                            }
                        }
                    });
            Ui.contextClick(row, () -> {
                if (fh.pos >= 0 && fh.pos < quranRows.size())
                    quranRowMenu(quranRows.get(fh.pos));
            });
        }
        float sc = uiScale(); // same S/M/L scale as other tabs
        String title = QuranLogic.dedupeNumberLabel(
                r.title == null || r.title.isEmpty() ? r.sub : r.title);
        String sub = r.sub == null ? "" : r.sub;
        if (sub.equals(title)) sub = "";
        // Geometry/text sizes only when grid/scale/cols actually
        // changed: resetting layout params + text size per bind
        // forced relayout of every recycled Quran row per frame
        // (same lesson as the home grid cells).
        int cols = quranCols();
        if (h.appliedGrid != (grid ? 1 : 0)
                || h.appliedScale != sc || h.appliedCols != cols) {
            h.appliedGrid = grid ? 1 : 0;
            h.appliedScale = sc; h.appliedCols = cols;
            h.texts.setOrientation(grid ? LinearLayout.VERTICAL
                    : LinearLayout.HORIZONTAL);
            // Title: full desired width first; only ellipsizes
            // if it alone is wider than the whole row.
            titleV.setLayoutParams(grid
                    ? new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            titleV.setMaxLines(grid ? 2 : 1);
            titleV.setTextSize(ScrollLogic.quranRowBaseSp(grid,
                    cols) * ScrollLogic.quranTitleSpan() * sc);
            // Sub: remaining width only, ellipsized before title.
            LinearLayout.LayoutParams slp = grid
                    ? new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (!grid) slp.leftMargin = Ui.dp(this, 12);
            subV.setLayoutParams(slp);
            subV.setTextSize(ScrollLogic.quranRowBaseSp(grid,
                    cols) * ScrollLogic.quranSubSpan(grid,
                    cols) * sc);
            row.setMinimumHeight(
                    scaledDp(ScrollLogic.quranRowMinDp(grid)));
            row.setLayoutParams(
                    new android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (h.appliedDim != (r.dim ? 1 : 0)) {
            h.appliedDim = r.dim ? 1 : 0;
            titleV.setTextColor(r.dim ? Ui.FAINT : Ui.TXT);
        }
        setTextIfChanged(titleV, title);
        subV.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
        setTextIfChanged(subV,
                grid || sub.isEmpty() ? sub : "\u00b7  " + sub);
        bindBarPct(h.bar, r.resume > 0
                ? ScrollLogic.progressPct(r.resume, r.dur) : -2);
        if (r.resume <= 0) h.bar.track.setVisibility(View.GONE);
        // Stable identity for guaranteed press (captured at DOWN,
        // resolved in current rows at UP).
        final String identity = r.action + ":" + r.key + ":"
                + r.surah + ":" + title;
        row.setContentDescription(identity);
        h.pos = pos;
        return row;
    }

    // ---- actions ----
    private void quranRowClicked(int pos) {
        if (staleOkPress()) return;
        clearPressFlags();
        quranSearchGen++; // pending search/API rebuild must not land after open
        if (pos < 0 || pos >= quranRows.size()) {
            Toast.makeText(this, "List is still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        QRow r = quranRows.get(pos);
        // Row click + AdapterView click for ONE press arrive within
        // milliseconds (same double-fire as home lists): drop the
        // duplicate so a surah/radio never launches twice.
        long now = System.currentTimeMillis();
        String pk = quranLevel + ":" + pos + ":" + r.action + ":"
                + r.key + ":" + r.surah;
        if (now - quranLastPressAt < 80 && pk.equals(quranLastPressKey))
            return;
        quranLastPressAt = now;
        quranLastPressKey = pk;
        if (r.action == 4) {
            if (quranCat == null && quranFetchFailed) quranFetch(true);
            else Toast.makeText(this, r.title,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (r.dim) {
            Toast.makeText(this, "This surah is not available in "
                    + "this recitation.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (quranLevel == QLV_LIST) quranListSel = pos;
        else if (quranLevel == QLV_RECITATIONS) quranRecSel = pos;
        else quranSurahSel = pos;
        if (quranStatus != null)
            quranStatus.setText("Opening " + r.title + "…");
        switch (r.action) {
            case 0: quranOpenReciter((Quran.Reciter) r.ref); break;
            case 1: quranOpenRecitation((Quran.Recitation) r.ref, true);
                break;
            case 2: quranPlaySurah((Quran.Recitation) r.ref, r.surah);
                break;
            case 3: quranPlayRadio((Quran.Radio) r.ref); break;
        }
    }

    private void quranOpenReciter(Quran.Reciter rec) {
        if (rec == null || quranCat == null) {
            Toast.makeText(this, "Quran list still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        List<Quran.Recitation> list = quranCat.byReciter.get(rec.code);
        if (list == null || list.isEmpty()) {
            Toast.makeText(this, "No recitations for " + rec.name,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        quranReciter = rec;
        if (list.size() == 1) {
            quranOpenRecitation(list.get(0), false);
        } else {
            quranLevel = QLV_RECITATIONS;
            quranRecSel = 0;
            quranClearSearch();
            quranBindCats();
            quranRebuildRows(true);
            quranItemList.requestFocus();
        }
    }

    private void quranOpenRecitation(Quran.Recitation rc,
            boolean fromRecitations) {
        if (rc == null) {
            Toast.makeText(this, "Recitation still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        quranRecitation = rc;
        if (quranReciter == null && quranCat != null)
            quranReciter = quranCat.reciterByCode.get(rc.reciterCode);
        quranFromRecitations = fromRecitations;
        quranLevel = QLV_SURAHS;
        quranSurahSel = 0;
        quranClearSearch();
        quranBindCats();
        quranRebuildRows(true);
        quranItemList.requestFocus();
    }

    private String quranSurahName(Quran.Recitation rc, int n) {
        Quran.Surah s = quranCat == null ? null : quranCat.surah(n);
        return n + ".  سورة " + (s == null ? "" : s.name)
                + " — " + rc.reciterName;
    }

    private void quranPlaySurah(Quran.Recitation rc, int surah) {
        if (rc == null || quranCat == null) {
            Toast.makeText(this, "Surah still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String key = QuranLogic.surahKey(rc.code, surah);
        long resume = store.resume(key);
        if (resume > 0 && store.settingBool("resume_prompt", true)) {
            Ui.dialog(this)
                    .setTitle(quranSurahName(rc, surah))
                    .setItems(new String[]{
                            "▶ Continue from " + fmtClock(resume),
                            "↺ Start over"}, (d, w) -> {
                        if (w == 1) store.setResume(key, 0, 0);
                        quranPlaySurahNow(rc, surah);
                    }).show();
            return;
        }
        quranPlaySurahNow(rc, surah);
    }

    private void quranPlaySurahNow(Quran.Recitation rc, int surah) {
        String quality = store.setting("quran_quality", "Original");
        String altQuality = "64k".equals(quality) ? "Original" : "64k";
        ArrayList<String> urls = new ArrayList<>(),
                names = new ArrayList<>(), keys = new ArrayList<>(),
                altUrls = new ArrayList<>();
        int start = -1;
        for (int n = 1; n <= 114; n++) {
            if (!rc.surahs[n]) continue;
            if (n == surah) start = urls.size();
            urls.add(QuranLogic.audioUrl(rc.base, rc.pattern,
                    rc.code, n, quality));
            // Other-quality link: runtime-check recovery tries it
            // instead of reconnecting the identical failing link.
            altUrls.add(QuranLogic.audioUrl(rc.base, rc.pattern,
                    rc.code, n, altQuality));
            names.add(quranSurahName(rc, n));
            keys.add(QuranLogic.surahKey(rc.code, n));
        }
        if (start < 0) {
            Toast.makeText(this,
                    "This surah is not available in this recitation.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!StartLogic.playableAudioUrl(urls.get(start))) {
            // Missing/relative audio link in the cached catalogue:
            // launching it only runtime-checks and reconnect-loops.
            if (StartLogic.playableAudioUrl(altUrls.get(start))) {
                urls.set(start, altUrls.get(start));
            } else {
                Toast.makeText(this, "Quran audio link missing — "
                        + "press Refresh in Quran, then try again.",
                        Toast.LENGTH_LONG).show();
                return;
            }
        }
        store.addHistory(keys.get(start), names.get(start),
                QuranLogic.KIND_SURAH);
        if (quranStatus != null)
            quranStatus.setText("Opening " + names.get(start) + "…");
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", urls);
        i.putStringArrayListExtra("altUrls", altUrls);
        i.putStringArrayListExtra("names", names);
        i.putStringArrayListExtra("keys", keys);
        i.putExtra("start", start);
        i.putExtra("live", false);
        i.putExtra("kind", QuranLogic.KIND_SURAH);
        i.putExtra("quran", true);
        i.putExtra("acctId", "");
        try {
            startActivity(i);
            overridePendingTransition(0, 0);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open player",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void quranPlayRadio(Quran.Radio radio) {
        if (radio == null || quranCat == null) {
            Toast.makeText(this, "Radio still loading — try again",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<String> urls = new ArrayList<>(),
                names = new ArrayList<>(), keys = new ArrayList<>();
        int start = -1;
        // Zap through the radios currently listed (search included).
        for (QRow r : quranRows) {
            if (r.action != 3 || !(r.ref instanceof Quran.Radio))
                continue;
            Quran.Radio rad = (Quran.Radio) r.ref;
            if (rad.id.equals(radio.id)) start = urls.size();
            urls.add(rad.url);
            names.add(rad.name);
            keys.add(QuranLogic.radioKey(rad.id));
        }
        if (start < 0) {
            urls.add(radio.url);
            names.add(radio.name);
            keys.add(QuranLogic.radioKey(radio.id));
            start = 0;
        }
        store.addHistory(keys.get(start), names.get(start),
                QuranLogic.KIND_RADIO);
        if (quranStatus != null)
            quranStatus.setText("Opening " + names.get(start) + "…");
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", urls);
        i.putStringArrayListExtra("names", names);
        i.putStringArrayListExtra("keys", keys);
        i.putExtra("start", start);
        i.putExtra("live", true);
        i.putExtra("kind", QuranLogic.KIND_RADIO);
        i.putExtra("quran", true);
        i.putExtra("acctId", "");
        try {
            startActivity(i);
            overridePendingTransition(0, 0);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open player",
                    Toast.LENGTH_LONG).show();
        }
    }


    /** Riwayahs/styles a reciter offers, for the reciter row. */
    private String quranReciterSummary(Quran.Reciter rec) {
        if (quranCat == null) return "";
        java.util.List<Quran.Recitation> list =
                quranCat.byReciter.get(rec.code);
        if (list == null || list.isEmpty()) return "";
        java.util.LinkedHashSet<String> parts =
                new java.util.LinkedHashSet<>();
        int total = 0;
        for (Quran.Recitation rc : list) {
            total += rc.surahCount;
            if (!rc.riwayah.isEmpty()) parts.add(rc.riwayah);
            String st = QuranLogic.styleLabel(rc.style);
            if (!st.isEmpty()) parts.add(st);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(QuranLogic.isolate(part));
            if (sb.length() > 60) break;
        }
        if (total > 0) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(total).append(" surahs recorded");
        }
        return sb.toString();
    }

    private void quranUpdateDetailBar() {
        if (quranDetailBar == null) return;
        boolean show = quranCat != null
                && (quranLevel == QLV_RECITATIONS
                    || quranLevel == QLV_SURAHS)
                && quranReciter != null;
        quranDetailBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        String title = "القرآن الكريم بصوت " + quranReciter.name;
        if (quranLevel == QLV_SURAHS && quranRecitation != null)
            title += "  ·  " + quranRecitation.label();
        setTextIfChanged(quranDetailTitle, title);
        boolean fav = store.favs.contains(
                QuranLogic.reciterKey(quranReciter.code));
        quranFavBtn.setText(fav ? "♥ Favourite" : "♡ Favourite");
    }

    private void quranToggleHeaderFav() {
        if (quranReciter == null) return;
        boolean now = store.toggleFav(
                QuranLogic.reciterKey(quranReciter.code));
        Toast.makeText(this, now ? "♥ Favourite reciter"
                : "Removed favourite", Toast.LENGTH_SHORT).show();
        quranUpdateDetailBar();
        quranBindCats();
        quranRebuildRows(false);
    }

    private void quranRowMenu(QRow r) {
        List<String> items = new ArrayList<>();
        if (r.action == 0) items.add("Open reciter");
        else if (r.action == 1) items.add("Open surahs");
        else if (r.action == 2 && !r.dim) items.add("Play");
        else if (r.action == 3) items.add("Play radio");
        if (!r.key.isEmpty())
            items.add(store.favs.contains(r.key)
                    ? "★ Remove favourite" : "☆ Add favourite");
        // Quran has its own Continue list; removal was missing
        // here while Movies/Series got it (audit 2026-12-16).
        if (!r.key.isEmpty() && store.inHistory(r.key))
            items.add("Remove from Continue watching");
        if (r.action == 2 && store.resume(r.key) > 0)
            items.add("↺ Play from start");
        if (items.isEmpty()) return;
        Ui.dialog(this).setTitle(r.title)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String it = items.get(w);
                    if (it.contains("favourite")) {
                        boolean now = store.toggleFav(r.key);
                        Toast.makeText(this, now ? "★ Favourite"
                                : "Removed favourite",
                                Toast.LENGTH_SHORT).show();
                        quranBindCats();
                        quranRebuildRows(false);
                    } else if (it.contains("Continue watching")) {
                        // Continue shows latest surah per
                        // recitation, so removing it must remove
                        // every surah of that recitation, like a
                        // series and its episodes; otherwise the
                        // older surah resurfaces at once.
                        java.util.Set<String> keys =
                                new java.util.HashSet<>();
                        String g = QuranLogic.continueGroupKey(r.key);
                        for (Store.Hist h : store.history())
                            if (!g.isEmpty() && g.equals(
                                    QuranLogic.continueGroupKey(
                                            h.key)))
                                keys.add(h.key);
                        if (keys.isEmpty()) keys.add(r.key);
                        int removed =
                                store.removeHistoryKeys(keys);
                        Toast.makeText(this, removed > 0
                                ? "Removed from Continue: "
                                        + r.title
                                : "Not in Continue: " + r.title,
                                Toast.LENGTH_SHORT).show();
                        if (removed > 0) {
                            quranBindCats();
                            quranRebuildRows(false);
                        }
                    } else if (it.contains("from start")) {
                        store.setResume(r.key, 0, 0);
                        quranPlaySurahNow((Quran.Recitation) r.ref,
                                r.surah);
                    } else {
                        quranRowClicked(quranRows.indexOf(r));
                    }
                }).show();
    }

    private void handleQuranBack() {
        if (quranSearch != null && quranSearch.getText().length() > 0) {
            lastBackAt = 0;
            quranClearSearch();
            quranRebuildRows(true);
            quranSearch.requestFocus();
            return;
        }
        if (quranCatSearch != null
                && quranCatSearch.getText().length() > 0) {
            lastBackAt = 0;
            quranCatSearch.setText("");
            quranCatSearch.requestFocus();
            return;
        }
        if (quranLevel == QLV_SURAHS) {
            lastBackAt = 0;
            if (quranFromRecitations && quranReciter != null) {
                quranLevel = QLV_RECITATIONS;
                quranBindCats();
                quranRebuildRows(false);
                Ui.selectInPlace(quranActiveList(),
                        Math.min(quranRecSel, quranRows.size() - 1));
            } else {
                quranLevel = QLV_LIST;
                quranBindCats();
                quranRebuildRows(false);
                Ui.selectInPlace(quranActiveList(),
                        Math.min(quranListSel, quranRows.size() - 1));
            }
            quranActiveList().requestFocus();
            return;
        }
        if (quranLevel == QLV_RECITATIONS) {
            quranLevel = QLV_LIST;
            quranBindCats();
            quranRebuildRows(false);
            Ui.selectInPlace(quranActiveList(),
                    Math.min(quranListSel, quranRows.size() - 1));
            quranActiveList().requestFocus();
            return;
        }
        if (quranCatKind != QCAT_RECITERS) {
            quranCatKind = QCAT_RECITERS;
            quranCatValue = "";
            quranCatLabel = "Reciters";
            quranBindCats();
            quranRebuildRows(true);
            if (quranCatList != null) quranCatList.requestFocus();
            return;
        }
        // Root of MP3Quran: back to Live if there is an account,
        // otherwise this is home — double-press to exit.
        if (!store.accounts().isEmpty()) {
            // Return to exact home state, not Live/All.
            restoreHomeState = true;
            showHome(false);
        } else {
            exitDoublePress();
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { return "?"; }
    }

    private LinearLayout col() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.pad(root, this, 24); // overscan-safe margin
        return root;
    }
}
