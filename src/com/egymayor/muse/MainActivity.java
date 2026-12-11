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
 * EgyMayor Stream + Shamel analysis: performance first, EPG now/next,
 * Arabic-aware search, encrypted credentials, red brand accent.
 */
public class MainActivity extends Activity {
    private Store store;
    private Account acct;
    private boolean allMode;
    private Button acctBtn;
    private final List<Button> tabBtns = new ArrayList<>();
    private long catTotal;
    private Db db;
    private Db.Query query;
    private long totalShown;
    private boolean loadingPage;
    private int baseOffset; // shown[] is a sliding window of <=600 rows
    private String expiry = "", connections = "";
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView status;
    private ListView catList, itemList;
    private android.widget.GridView itemGrid;
    private Button sortBtn, viewBtn;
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
    private List<Cat> shownCats = new ArrayList<>();
    private List<Cat> allCats = new ArrayList<>();
    private EditText catSearch;
    private String selCat = null;
    private int selSpecial; // 0 none, 1 favourites, 2 continue (per section)
    private long searchGen;

    // Screen tracking for proper Back navigation (content views are
    // swapped manually, so the framework back stack knows nothing).
    private static final int SCR_HOME = 0, SCR_DASH = 1,
            SCR_SETTINGS = 2, SCR_LOGIN = 3;
    private int screen = SCR_HOME;
    private int settingsReturn = SCR_HOME; // screen Settings was opened from
    private int loginReturn = SCR_HOME;
    private boolean dashFromHome;          // dashboard opened via ⌂ from lists
    private long lastBackAt;               // double-press-to-exit window
    // Home state preserved across Settings/dashboard/login round-trips.
    private boolean restoreHomeState;
    private String savedSearch = "", savedCatSearch = "";
    private int savedItemFirst, savedItemTop, savedCatFirst, savedCatTop;
    private int savedBaseOffset, homeFocus; // 1=categories 2=items
    private boolean restoreCatsPending, restoreItemsPending;
    private int restoreOffset;
    // Accounts with a refresh currently running (never refreshed twice
    // at once; a superseded loadCatalogue must not abort other servers).
    private static final java.util.Set<String> refreshing =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        db = new Db(this);
        acct = store.account();
        allMode = "all".equals(store.activeId()) && store.accounts().size() > 1;
        if (acct == null) showLogin();
        else if (store.settingBool("dashboard", false)) showDashboard(false);
        else showHome(true);
        new Updater(this).autoCheck(); // forced update check every launch
    }

    @Override protected void onDestroy() {
        stopPreview(true);
        Updater.onDestroy(this);
        super.onDestroy();
    }

    // ---------- Back navigation ----------
    private void saveHomeState() {
        if (search != null) savedSearch = search.getText().toString();
        if (catSearch != null) savedCatSearch = catSearch.getText().toString();
        if (catList != null) {
            savedCatFirst = catList.getFirstVisiblePosition();
            View cv = catList.getChildAt(0);
            savedCatTop = cv == null ? 0 : cv.getTop() - catList.getPaddingTop();
            if (catList.hasFocus()) homeFocus = 1;
        }
        android.widget.AbsListView active =
                itemList == null ? null : activeList();
        if (active != null) {
            savedItemFirst = active.getFirstVisiblePosition();
            View iv = active.getChildAt(0);
            savedItemTop = iv == null ? 0 : iv.getTop() - active.getPaddingTop();
            savedBaseOffset = baseOffset;
            if (active.hasFocus()) homeFocus = 2;
        }
    }

    private void clearSavedHomeState() {
        savedSearch = ""; savedCatSearch = "";
        savedItemFirst = savedItemTop = savedCatFirst = savedCatTop = 0;
        savedBaseOffset = 0; homeFocus = 0;
    }

    private void leaveSettings() {
        if (settingsReturn == SCR_DASH
                && store.settingBool("dashboard", false)) {
            showDashboard(dashFromHome);
        } else {
            restoreHomeState = true;
            showHome(false);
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

    /** Mouse back button (generic motion) acts as Back everywhere. */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_BUTTON_PRESS
                && (e.getButtonState() & MotionEvent.BUTTON_BACK) != 0) {
            handleBack();
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    private long lastOkKeyAt;
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN
                && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                || e.getKeyCode() == KeyEvent.KEYCODE_ENTER
                || e.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER))
            lastOkKeyAt = System.currentTimeMillis();
        return super.dispatchKeyEvent(e);
    }

    private void handleBack() {
        // Blocking update dialog is non-cancelable and sits above this:
        // Back never reaches here while it is showing.
        switch (screen) {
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
            case SCR_LOGIN:
                if (!store.accounts().isEmpty()) {
                    lastBackAt = 0;
                    if (loginReturn == SCR_DASH
                            && store.settingBool("dashboard", false))
                        showDashboard(dashFromHome);
                    else { restoreHomeState = true; showHome(false); }
                } else exitDoublePress();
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
                    lastBackAt = 0;
                    tab = 0; selCat = null; selSpecial = 0;
                    paintTabs(); updateSearchHints();
                    refreshCats(); refreshItems();
                    return;
                }
                exitDoublePress();
        }
    }

    // ---------- Category selection ----------
    private int catFocusGen;
    private boolean suppressCatFocus;

    /**
     * Select a category row (0 = All) and update items immediately.
     * Used by click/touch/mouse and by D-pad focus (debounced by the
     * caller). Clears global search first: the search query ignores
     * category, which made category taps look dead while searching.
     */
    private void selectCategory(int pos, boolean fromFocus) {
        catFocusGen++; // cancel any pending focus selection
        if (pos == 0 || pos == 1) {
            selSpecial = pos + 1;
            applyCategory(null, pos == 0 ? "★ Favourites" : "↺ Continue", pos);
            return;
        }
        selSpecial = 0;
        final String newSel;
        final String label;
        if (pos == 2) { newSel = null; label = "All"; }
        else {
            if (pos - 3 >= shownCats.size()) return;
            Cat c = shownCats.get(pos - 3);
            if (store.settingBool("lock_" + c.id, false) && store.hasPin()) {
                if (fromFocus) {
                    if (status != null) status.setText(
                            "🔒 " + c.name.trim() + " — press OK to unlock");
                    return;
                }
                askPin(() -> applyCategory(c.id, c.name, pos));
                return;
            }
            newSel = c.id; label = c.name;
        }
        applyCategory(newSel, label, pos);
    }

    private void applyCategory(String newSel, String label, int pos) {
        selCat = newSel;
        updateSearchHints();
        if (search != null && search.getText().length() > 0) {
            search.setText("");
            searchGen++; // drop the watcher's delayed doSearch
        }
        stopPreview(false);
        if (catList != null) {
            suppressCatFocus = true;
            catList.setSelection(pos);
            catList.invalidateViews();
            ui.post(() -> suppressCatFocus = false);
        }
        if (status != null && label != null)
            status.setText(label.trim());
        refreshItems(); // re-select also refreshes
    }

    // ---------- Live channel preview ----------
    private android.widget.FrameLayout previewBox;
    private android.view.SurfaceView previewSurface;
    private TextView previewTitle;
    private Button previewMute;
    private androidx.media3.exoplayer.ExoPlayer previewPlayer;
    private String previewKey = "";
    private Item previewItem;
    private boolean previewMuted = true;
    private int previewFmt;
    private final Runnable previewStart = () -> {
        if (previewItem != null) startPreview(previewItem);
    };

    private boolean previewEnabled() {
        return store.settingBool("live_preview", true);
    }

    private void schedulePreview(Item it) {
        if (!previewEnabled() || screen != SCR_HOME || tab != 0
                || it == null || it.kind != 0) return;
        if (it.key().equals(previewKey) && previewPlayer != null
                && previewPlayer.isPlaying()) return;
        previewItem = it;
        ui.removeCallbacks(previewStart);
        ui.postDelayed(previewStart, 600); // avoid zap storms
    }

    private void startPreview(Item it) {
        if (!previewEnabled() || screen != SCR_HOME || tab != 0
                || previewBox == null) return;
        previewItem = it;
        previewKey = it.key();
        previewFmt = 0;
        previewBox.setVisibility(View.VISIBLE);
        if (previewTitle != null)
            previewTitle.setText(it.name + "  ·  preview"
                    + (previewMuted ? " (muted)" : "")
                    + "  ·  OK / click again for fullscreen");
        playPreviewUrl(it);
    }

    private void playPreviewUrl(Item it) {
        try {
            if (previewPlayer == null) {
                androidx.media3.exoplayer.DefaultRenderersFactory renderers =
                        new androidx.media3.exoplayer.DefaultRenderersFactory(this);
                renderers.setExtensionRendererMode(
                        androidx.media3.exoplayer.DefaultRenderersFactory
                                .EXTENSION_RENDERER_MODE_PREFER)
                        .setEnableDecoderFallback(true);
                androidx.media3.datasource.DefaultHttpDataSource.Factory http =
                        new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                                .setUserAgent("EgyMayorStreamMuse/0.1 (Android)")
                                .setAllowCrossProtocolRedirects(true)
                                .setConnectTimeoutMs(10000)
                                .setReadTimeoutMs(20000);
                androidx.media3.exoplayer.DefaultLoadControl load =
                        new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                                .setBufferDurationsMs(2000, 8000, 800, 1500)
                                .setPrioritizeTimeOverSizeThresholds(true)
                                .build();
                previewPlayer = new androidx.media3.exoplayer.ExoPlayer.Builder(
                        this, renderers)
                        .setMediaSourceFactory(
                                new androidx.media3.exoplayer.source
                                        .DefaultMediaSourceFactory(this)
                                        .setDataSourceFactory(http))
                        .setLoadControl(load)
                        .build();
                previewPlayer.addListener(
                        new androidx.media3.common.Player.Listener() {
                    @Override public void onPlayerError(
                            androidx.media3.common.PlaybackException e) {
                        // Live fallback: HLS -> TS, then give up quietly.
                        if (previewItem != null && previewFmt == 0
                                && previewItem.url != null
                                && previewItem.url.isEmpty()) {
                            previewFmt = 1;
                            playPreviewUrl(previewItem);
                        } else if (previewTitle != null && previewItem != null) {
                            previewTitle.setText(previewItem.name
                                    + "  ·  preview unavailable"
                                    + "  ·  OK for fullscreen");
                        }
                    }
                });
            }
            if (previewSurface != null)
                previewPlayer.setVideoSurfaceView(previewSurface);
            previewPlayer.setVolume(previewMuted ? 0f : 1f);
            String url = it.url != null && it.url.length() > 0 ? it.url
                    : new Api(accountFor(it)).streamUrl(it);
            if (previewFmt == 1 && url.endsWith(".m3u8"))
                url = url.substring(0, url.length() - 5) + ".ts";
            previewPlayer.setMediaItem(
                    androidx.media3.common.MediaItem.fromUri(
                            android.net.Uri.parse(url)));
            previewPlayer.prepare();
            previewPlayer.play();
        } catch (Exception e) {
            if (previewTitle != null)
                previewTitle.setText(it.name + "  ·  preview unavailable");
        }
    }

    /** Stop preview playback; release=true also frees the player. */
    private void stopPreview(boolean release) {
        ui.removeCallbacks(previewStart);
        previewKey = "";
        if (previewPlayer != null) {
            try {
                previewPlayer.stop();
                previewPlayer.clearMediaItems();
                if (release) { previewPlayer.release(); previewPlayer = null; }
            } catch (Exception ignored) { }
        }
        if (release && previewBox != null)
            previewBox.setVisibility(View.GONE);
    }

    @Override protected void onPause() {
        super.onPause();
        stopPreview(false); // backgrounded: no preview playback
    }

    @Override protected void onResume() {
        super.onResume();
        Updater.onResume(this); // restore blocking update box if needed
        if (screen == SCR_HOME && tab == 0 && previewItem != null
                && previewEnabled())
            schedulePreview(previewItem);
    }

    // ---------- Login ----------
    private void showLogin() {
        if (screen == SCR_HOME) saveHomeState();
        if (screen != SCR_LOGIN) loginReturn = screen;
        screen = SCR_LOGIN;
        LinearLayout root = col();
        root.setOnContextClickListener(v -> { handleBack(); return true; });
        root.setGravity(Gravity.CENTER);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 20));
        Ui.pad(card, this, 36);
        TextView title = Ui.text(this, "EgyMayor", 34, Ui.TXT, true);
        title.setText(new android.text.SpannableStringBuilder()
                .append("Egy", new android.text.style.ForegroundColorSpan(Ui.TXT), 0)
                .append("Mayor", new android.text.style.ForegroundColorSpan(Ui.ACCENT), 0)
                .append(" Stream", new android.text.style.ForegroundColorSpan(Ui.TXT), 0));
        TextView sub = Ui.text(this, "Your playlist. Your box. Nothing else.", 15, Ui.DIM, false);
        EditText server = Ui.field(this, "Server  e.g. host:8080", false);
        EditText user = Ui.field(this, "Username", false);
        EditText pass = Ui.field(this, "Password", true);
        EditText m3u = Ui.field(this, "…or M3U playlist URL", false);
        status = Ui.text(this, "", 15, Ui.ERR, false);
        Button go = Ui.primaryButton(this, "Connect");
        go.setOnClickListener(v -> {
            Account a = new Account();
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
            acct = store.upsertAccount(a);
            allMode = false;
            store.setActiveId(acct.id);
            selCat = null; selSpecial = 0; clearSavedHomeState();
            showHome(true);
        });
        Button imp = Ui.button(this, "Import accounts from file");
        imp.setOnClickListener(v -> importAccounts());
        card.addView(title); card.addView(sub);
        java.util.List<View> loginViews = new ArrayList<>(
                java.util.Arrays.asList(server, user, pass, m3u, go, imp));
        if (!store.accounts().isEmpty()) {
            Button backBtn = Ui.button(this, "← Back");
            backBtn.setOnClickListener(v -> handleBack());
            loginViews.add(backBtn);
        }
        loginViews.add(status);
        for (View v : loginViews) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Math.min(Ui.dp(this, 520), getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 120)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 14);
            card.addView(v, lp);
        }
        root.addView(card);
        setContentView(root);
        server.requestFocus();
    }

    // ---------- Home ----------
    private void showHome(boolean load) {
        screen = SCR_HOME;
        final boolean restore = restoreHomeState;
        restoreHomeState = false;
        restoreCatsPending = restore;
        restoreItemsPending = restore;
        restoreOffset = restore ? savedBaseOffset : 0;
        if (!restore) clearSavedHomeState();
        LinearLayout root = col();
        root.setOnContextClickListener(v -> { handleBack(); return true; });
        // Focus-order ids: tabs -> category search -> list search ->
        // categories -> items (remote, mouse and touch all agree).
        final int idCatSearch = View.generateViewId();
        final int idSearch = View.generateViewId();
        final int idCatList = View.generateViewId();
        final int idItemList = View.generateViewId();
        final int idItemGrid = View.generateViewId();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabs = {"Live", "Movies", "Series"};
        tabBtns.clear();
        for (int i = 0; i < tabs.length; i++) {
            final int t = i;
            Button btn = Ui.button(this, tabs[i]);
            btn.setNextFocusDownId(idCatSearch);
            btn.setOnClickListener(v -> {
                tab = t; selCat = null; selSpecial = 0;
                paintTabs(); updateSearchHints();
                stopPreview(false);
                if (previewBox != null && tab != 0)
                    previewBox.setVisibility(View.GONE);
                refreshCats(); refreshItems();
            });
            tabBtns.add(btn);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 8);
            bar.addView(btn, lp);
        }
        paintTabs();
        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        if (store.settingBool("dashboard", false)) {
            Button home = Ui.button(this, "⌂");
            home.setNextFocusDownId(idSearch);
            home.setOnClickListener(v -> showDashboard(true));
            bar.addView(home);
        }
        Button refresh = Ui.button(this, "⟳");
        refresh.setNextFocusDownId(idSearch);
        refresh.setOnClickListener(v -> loadCatalogue(true));
        acctBtn = Ui.button(this, acctLabel());
        acctBtn.setNextFocusDownId(idSearch);
        acctBtn.setOnClickListener(v -> accountSwitcher());
        TextView ver = Ui.text(this, "v" + versionName(), 12, Ui.FAINT, true);
        ver.setBackground(Ui.round(this, Ui.SURF, Ui.LINE, 999));
        ver.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = Ui.dp(this, 8); vlp.rightMargin = Ui.dp(this, 8);
        vlp.gravity = Gravity.CENTER_VERTICAL;
        bar.addView(ver, vlp);
        Button settings = Ui.button(this, "⚙ Settings");
        settings.setNextFocusDownId(idSearch);
        settings.setOnClickListener(v -> settingsDialog());
        bar.addView(refresh);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Ui.dp(this, 8); alp.rightMargin = Ui.dp(this, 8);
        bar.addView(acctBtn, alp);
        bar.addView(settings);
        root.addView(bar);

        // Row 2: category search + list search on the SAME line.
        // Category search sits over the 280dp category column, list
        // search over the items area; both always visible, each with
        // its own clear button, sort kept at the end of the row.
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout catSearchBox = new LinearLayout(this);
        catSearchBox.setOrientation(LinearLayout.HORIZONTAL);
        catSearchBox.setGravity(Gravity.CENTER_VERTICAL);
        catSearch = Ui.field(this, "Search categories…", false);
        catSearch.setId(idCatSearch);
        catSearch.setNextFocusDownId(idCatList);
        if (restore) catSearch.setText(savedCatSearch);
        catSearchBox.addView(catSearch, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clearCat = Ui.button(this, "✕");
        clearCat.setId(View.generateViewId());
        clearCat.setPadding(Ui.dp(this, 10), Ui.dp(this, 9),
                Ui.dp(this, 10), Ui.dp(this, 9));
        clearCat.setNextFocusDownId(idCatList);
        clearCat.setNextFocusRightId(idSearch);
        clearCat.setOnClickListener(v -> {
            catSearch.setText(""); catSearch.requestFocus();
        });
        LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cclp.leftMargin = Ui.dp(this, 6);
        catSearchBox.addView(clearCat, cclp);
        catSearch.setNextFocusRightId(clearCat.getId());
        LinearLayout.LayoutParams csblp = new LinearLayout.LayoutParams(
                Ui.dp(this, 270), ViewGroup.LayoutParams.WRAP_CONTENT);
        csblp.rightMargin = Ui.dp(this, 10); // 270+10 = category column
        searchRow.addView(catSearchBox, csblp);
        search = Ui.field(this, "🔍  Search all channels, movies, series…", false);
        search.setId(idSearch);
        search.setNextFocusLeftId(idCatSearch);
        search.setNextFocusDownId(idItemList);
        if (restore) search.setText(savedSearch);
        searchRow.addView(search, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clearSearch = Ui.button(this, "✕");
        clearSearch.setNextFocusLeftId(idSearch);
        clearSearch.setNextFocusDownId(idItemList);
        clearSearch.setOnClickListener(v -> { search.setText(""); search.requestFocus(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 8);
        searchRow.addView(clearSearch, clp);
        sortBtn = Ui.button(this, "⇅ " + store.setting("sort", "Provider order"));
        sortBtn.setNextFocusLeftId(idSearch);
        sortBtn.setNextFocusDownId(idItemList);
        sortBtn.setOnClickListener(v -> sortDialog());
        LinearLayout.LayoutParams solp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        solp.leftMargin = Ui.dp(this, 8);
        searchRow.addView(sortBtn, solp);
        viewBtn = Ui.button(this, viewLabel());
        viewBtn.setNextFocusLeftId(idSearch);
        viewBtn.setNextFocusDownId(idItemList);
        viewBtn.setOnClickListener(v -> {
            store.setSetting("view_" + tab, isGrid() ? "List" : "Grid");
            viewBtn.setText(viewLabel());
            preserveNextBind = true;
            bindItems();
        });
        LinearLayout.LayoutParams vlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp2.leftMargin = Ui.dp(this, 8);
        searchRow.addView(viewBtn, vlp2);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = Ui.dp(this, 12);
        root.addView(searchRow, srlp);
        // Status line under the search row.
        status = Ui.text(this, "Loading…", 13, Ui.DIM, false);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = Ui.dp(this, 6); stlp.bottomMargin = Ui.dp(this, 8);
        root.addView(status, stlp);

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
        catList.setBackgroundColor(Ui.BG);
        itemList.setBackgroundColor(Ui.BG);
        for (ListView lv : new ListView[]{catList, itemList}) {
            lv.setDivider(null); lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setClipToPadding(false);
        }
        catList.setPadding(0, 0, Ui.dp(this, 10), 0);
        body.addView(catList, new LinearLayout.LayoutParams(Ui.dp(this, 280),
                ViewGroup.LayoutParams.MATCH_PARENT));
        catSearch.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable e) { applyCatFilter(); }
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }
        });
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        // Live preview pane above the list (muted, debounced).
        previewBox = new android.widget.FrameLayout(this);
        previewBox.setBackground(Ui.round(this, 0xFF000000, Ui.LINE, 14));
        previewBox.setClipToOutline(true);
        previewBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Ui.dp(MainActivity.this, 14));
            }
        });
        previewSurface = new android.view.SurfaceView(this);
        previewBox.addView(previewSurface, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        previewTitle = Ui.text(this, "", 15, Ui.TXT, true);
        previewTitle.setSingleLine(true);
        previewTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        previewTitle.setBackground(Ui.scrim(true));
        previewTitle.setPadding(Ui.dp(this, 16), Ui.dp(this, 10),
                Ui.dp(this, 16), Ui.dp(this, 22));
        previewBox.addView(previewTitle, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        previewMute = Ui.button(this, previewMuted ? "🔇 Unmute" : "🔊 Mute");
        previewMute.setOnClickListener(v -> {
            previewMuted = !previewMuted;
            if (previewPlayer != null)
                previewPlayer.setVolume(previewMuted ? 0f : 1f);
            previewMute.setText(previewMuted ? "🔇 Unmute" : "🔊 Mute");
            if (previewItem != null) startPreview(previewItem);
        });
        android.widget.FrameLayout.LayoutParams mub =
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.END);
        mub.rightMargin = Ui.dp(this, 12); mub.bottomMargin = Ui.dp(this, 12);
        previewBox.addView(previewMute, mub);
        previewBox.setOnClickListener(v -> {
            if (previewItem != null) {
                Item it = previewItem;
                stopPreview(true);
                open(it, baseOffset + Math.max(0, shown.indexOf(it)));
            }
        });
        previewBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 220));
        pvlp.bottomMargin = Ui.dp(this, 10);
        rightCol.addView(previewBox, pvlp);
        rightCol.addView(itemList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        itemGrid = new android.widget.GridView(this);
        itemGrid.setId(idItemGrid);
        itemGrid.setNextFocusUpId(idSearch);
        itemGrid.setNextFocusLeftId(idCatList);
        itemGrid.setNumColumns(4);
        itemGrid.setBackgroundColor(Ui.BG);
        itemGrid.setHorizontalSpacing(Ui.dp(this, 10));
        itemGrid.setVerticalSpacing(Ui.dp(this, 10));
        itemGrid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        itemGrid.setVerticalScrollBarEnabled(false);
        itemGrid.setVisibility(View.GONE);
        rightCol.addView(itemGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(rightCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        for (android.widget.AbsListView lv : new android.widget.AbsListView[]{catList, itemList, itemGrid}) {
            lv.setOnGenericMotionListener((v, e) -> {
                if (e.getAction() == android.view.MotionEvent.ACTION_SCROLL) {
                    float dy = e.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
                    if (dy != 0) {
                        lv.smoothScrollBy((int) (-dy * Ui.dp(this, 120)), 120);
                        return true;
                    }
                }
                return false;
            });
        }
        catList.setOnItemClickListener((p, v, pos, id) -> selectCategory(pos, false));
        // Remote: focusing a category updates items (debounced),
        // like competitors; OK/click/tap selects immediately above.
        catList.setOnItemSelectedListener(
                new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(
                    android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (suppressCatFocus || !catList.hasFocus()) return;
                final int gen = ++catFocusGen;
                ui.postDelayed(() -> {
                    if (gen == catFocusGen && catList.hasFocus())
                        selectCategory(pos, true);
                }, 300);
            }
            @Override public void onNothingSelected(
                    android.widget.AdapterView<?> p) { }
        });
        itemList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                Posters.paused = st != SCROLL_STATE_IDLE;
                itemFlinging = st == SCROLL_STATE_FLING;
                if (itemFlinging) stopPreview(false);
                if (!Posters.paused) {
                    itemList.invalidateViews();
                    int sel = itemList.getSelectedItemPosition();
                    if (tab == 0 && sel >= 0 && sel < shown.size())
                        schedulePreview(shown.get(sel));
                }
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 100) loadNextPage();
                if (first < 20 && baseOffset > 0) loadPrevPage();
            }
        });
        itemList.setOnItemClickListener((p, v, pos, id) -> onItemClicked(pos));
        itemList.setOnItemLongClickListener((p, v, pos, id) -> {
            itemMenu(shown.get(pos));
            return true;
        });
        itemGrid.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                Posters.paused = st != SCROLL_STATE_IDLE;
                itemFlinging = st == SCROLL_STATE_FLING;
                if (!Posters.paused) itemGrid.invalidateViews();
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 100) loadNextPage();
                if (first < 20 && baseOffset > 0) loadPrevPage();
            }
        });
        itemGrid.setOnItemClickListener((p, v, pos, id) -> onItemClicked(pos));
        itemGrid.setOnItemLongClickListener((p, v, pos, id) -> {
            itemMenu(shown.get(pos));
            return true;
        });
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
        search.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable s) {
                stopPreview(false);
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
            Toast.makeText(this, "Tip: long-press (or ⋮ / right-click) an item for "
                    + "favourite, catch-up and external player. Long-press a "
                    + "category to hide or lock it.", Toast.LENGTH_LONG).show();
        }
        if (restore && homeFocus == 1) catList.requestFocus();
        else if (restore && homeFocus == 2) activeList().requestFocus();
        if (load) loadCatalogue();
        else {
            refreshCats();
            String q = search.getText().toString().trim();
            if (selSpecial != 0 && !q.isEmpty()) doSearch(q); else refreshItems();
        }
    }

    private static final String[] SORTS = {"Provider order", "A–Z", "Z–A",
            "Channel number", "Newest added"};

    private void sortDialog() {
        new AlertDialog.Builder(this).setTitle("Sort")
                .setItems(SORTS, (d, w) -> {
                    store.setSetting("sort", SORTS[w]);
                    if (sortBtn != null) sortBtn.setText("⇅ " + SORTS[w]);
                    refreshItems();
                }).show();
    }

    /** Per-surface search hints (Smarters lesson). */
    private void updateSearchHints() {
        if (search == null) return;
        String[] hints = {"🔍  Search live channels…", "🔍  Search movies…",
                "🔍  Search series…"};
        search.setHint(selSpecial == 1 ? "🔍  Search favourites…"
                : selSpecial == 2 ? "🔍  Search continue watching…"
                : hints[Math.min(tab, 2)]);
        if (catSearch != null) {
            String[] ch = {"Search live categories…", "Search movie categories…",
                    "Search series categories…"};
            catSearch.setHint(ch[Math.min(tab, 2)]);
        }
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

    private int favCount() {
        int n = 0;
        for (String k : store.favs) if (kindInSection(keyKind(k))) n++;
        return n;
    }

    private int continueCount() {
        int n = 0;
        for (Store.Hist h : store.history())
            if (kindInSection(keyKind(h.key))) n++;
        return n;
    }

    /** Each section remembers its own List/Grid view. */
    private boolean isGrid() {
        String def = (tab == 1 || tab == 2)
                ? store.setting("layout", "List") : "List";
        return "Grid".equals(store.setting("view_" + tab, def));
    }

    private String viewLabel() {
        return isGrid() ? "▦ Grid" : "☰ List";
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
        root.setOnContextClickListener(v -> { handleBack(); return true; });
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
        TextView sub = Ui.text(this, acctLabel().replace(" ▾", "")
                + "   ·   v" + versionName()
                + "   ·   Long-press items for favourite / catch-up / external player",
                15, Ui.FAINT, false);
        LinearLayout.LayoutParams sublp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sublp.topMargin = Ui.dp(this, 8); sublp.bottomMargin = Ui.dp(this, 24);
        root.addView(sub, sublp);
        String[] tiles = {"📺  Live TV", "🎬  Movies", "🍿  Series",
                "★  Favourites", "↺  Continue", "⚙  Settings"};
        android.widget.GridView grid = new android.widget.GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(Ui.dp(this, 16));
        grid.setVerticalSpacing(Ui.dp(this, 16));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setAdapter(new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, tiles) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert
                        : new TextView(getContext());
                t.setText(getItem(pos));
                t.setTextColor(Ui.TXT); t.setTextSize(24);
                t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                t.setGravity(Gravity.CENTER);
                t.setBackground(Ui.focusBg(getContext()));
                t.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 150)));
                return t;
            }
        });
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (pos == 5) { settingsDialog(); return; }
            if (pos <= 2) {
                if (pos != tab) { selCat = null; selSpecial = 0; clearSavedHomeState(); }
                tab = pos; selSpecial = 0;
            } else {
                selCat = null; selSpecial = pos - 2;
            }
            restoreHomeState = dashFromHome;
            showHome(true);
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        grid.requestFocus();
    }

    private void catMenu(Cat c) {
        new AlertDialog.Builder(this).setTitle(c.name)
                .setItems(new String[]{"Hide this category", "Lock with PIN"}, (d, w) -> {
                    if (w == 0) { store.setCatHidden(c.id, true); refreshCats(); refreshItems(); }
                    else lockCat(c);
                }).show();
    }

    private void paintTabs() {
        for (int i = 0; i < tabBtns.size(); i++)
            tabBtns.get(i).setBackground(Ui.pillBg(this, i == tab));
    }

    private void accountDialog() {
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            for (Account a : store.accounts()) {
                long upd = db.lastRefresh(a.id);
                String[] meta = db.meta(a.id);
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(a.name).append(a.isM3u() ? "  (M3U)" : "  " + a.base());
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
                "Import accounts from file", "Export history + favourites",
                "Import history + favourites", "Remove account"};
        new AlertDialog.Builder(this)
                .setTitle("Account").setMessage(info)
                .setItems(actions, (d, w) -> {
                    if (w == 0) new Updater(this).check(true);
                    else if (w == 1) exportAccounts();
                    else if (w == 2) importAccounts();
                    else if (w == 3) exportBackup();
                    else if (w == 4) importBackup();
                    else { if (acct != null) db.deleteAccount(acct.id); store.clearAccount(); acct = null; showLogin(); }
                })
                .setNegativeButton("Keep", null).show();
    }

    private String acctLabel() {
        if (allMode) return "All accounts (" + store.accounts().size() + ") ▾";
        return (acct == null ? "Account" : acct.name) + " ▾";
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

    private void accountSwitcher() {
        java.util.List<Account> list = store.accounts();
        new Thread(() -> {
            String[] labels = new String[list.size() + 4];
            labels[0] = (allMode ? "● " : "") + "All accounts combined (" + list.size() + ")";
            for (int i = 0; i < list.size(); i++) {
                Account a = list.get(i);
                long upd = db.lastRefresh(a.id);
                String[] meta = db.meta(a.id);
                labels[i + 1] = (!allMode && acct != null && a.id.equals(acct.id) ? "● " : "")
                        + a.name
                        + (upd > 0 ? "  ·  updated " + ageText(upd) : "  ·  never updated")
                        + (!meta[0].isEmpty() ? "  ·  expires " + meta[0] : "")
                        + (!meta[1].isEmpty() ? "  ·  conn " + meta[1] : "");
            }
            ui.post(() -> showAccountSwitcher(list, labels));
        }, "acct-panel").start();
    }

    private void showAccountSwitcher(java.util.List<Account> list, String[] labels) {
        labels[list.size() + 1] = "＋ Add account";
        labels[list.size() + 2] = "Import / export / updates…";
        labels[list.size() + 3] = "Remove an account…";
        new AlertDialog.Builder(this).setTitle("Switch account")
                .setItems(labels, (d, w) -> {
                    if (w == 0) {
                        allMode = true; store.setActiveId("all");
                        onAccountSwitched();
                    } else if (w <= list.size()) {
                        allMode = false; acct = list.get(w - 1);
                        store.setActiveId(acct.id);
                        onAccountSwitched();
                    } else if (w == list.size() + 1) {
                        showLogin();
                    } else if (w == list.size() + 2) {
                        accountDialog();
                    } else {
                        removeAccountDialog(list);
                    }
                }).show();
    }

    private void removeAccountDialog(java.util.List<Account> list) {
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) labels[i] = list.get(i).name;
        new AlertDialog.Builder(this).setTitle("Remove which account?")
                .setItems(labels, (d, w) -> {
                    db.deleteAccount(list.get(w).id);
                    store.removeAccount(list.get(w).id);
                    acct = store.account();
                    allMode = "all".equals(store.activeId()) && store.accounts().size() > 1;
                    if (acct == null) showLogin();
                    else { acctBtn.setText(acctLabel()); loadCatalogue(); }
                }).show();
    }

    // Separate generation for UI list queries: a background refresh
    // starting/finishing must never drop a pending categories/items
    // update (that was the empty-list-on-account-switch bug).
    private volatile int uiGen;
    private boolean preserveNextBind; // background publish: keep scroll
    private static final long REFRESH_TTL_MS = 6L * 60 * 60 * 1000;

    /** Account changed: clear filters, show DB lists NOW, refresh if stale. */
    private void onAccountSwitched() {
        stopPreview(false);
        if (previewBox != null) previewBox.setVisibility(View.GONE);
        selCat = null;
        uiGen++;
        if (search != null && search.getText().length() > 0) search.setText("");
        if (catSearch != null && catSearch.getText().length() > 0) catSearch.setText("");
        acctBtn.setText(acctLabel());
        status.setText("Loading lists…");
        refreshCats();
        refreshItems();
        loadCatalogue(false);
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

    /**
     * TTL-aware, every-server refresh: accounts refreshed <6h ago are
     * NOT re-downloaded; every stale account refreshes in background
     * (max 3 at once, the rest queue in the pool), each stamping only
     * its own updatedAt after a fully successful refresh. A newer
     * loadCatalogue (account switch, manual ⟳) never aborts servers
     * already refreshing and never duplicates them (in-flight guard);
     * stage completions publish to whatever screen/targets are
     * current, so switching to a specific server shows its DB lists
     * instantly and updates them as its refresh lands.
     */
    private void loadCatalogue(boolean force) {
        final long t0 = System.nanoTime();
        final List<Account> targets = allMode
                ? store.accounts() : java.util.Collections.singletonList(acct);
        if (targets.isEmpty() || targets.get(0) == null) return;
        if (screen == SCR_HOME && status != null)
            status.setText("Loading lists…");
        new Thread(() -> {
            long now = System.currentTimeMillis();
            List<Account> stale = new ArrayList<>();
            List<String> already = new ArrayList<>();
            long oldestFresh = Long.MAX_VALUE;
            for (Account a : targets) {
                if (refreshing.contains(a.id)) { already.add(a.name); continue; }
                long updated = db.lastRefresh(a.id);
                boolean fresh = !force && updated > 0 && updated <= now
                        && now - updated < REFRESH_TTL_MS && db.hasData(a.id);
                if (fresh) oldestFresh = Math.min(oldestFresh, updated);
                else stale.add(a);
            }
            // Claim stale accounts atomically: no double refresh.
            List<Account> claimed = new ArrayList<>();
            synchronized (refreshing) {
                for (Account a : stale) {
                    if (refreshing.add(a.id)) claimed.add(a);
                    else already.add(a.name);
                }
            }
            if (claimed.isEmpty()) {
                publishCurrent(t0, already.isEmpty()
                        ? "Lists ready · updated " + ageText(oldestFresh)
                                + " · press ⟳ to refresh"
                        : "Updating " + String.join(", ", already)
                                + " in background…");
                return;
            }
            publishCurrent(t0, "Updating " + claimed.size() + " server(s)"
                    + (already.isEmpty() ? "" : " (+"
                            + String.join(", ", already) + " already)")
                    + "…");
            java.util.List<String> errors =
                    java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.concurrent.atomic.AtomicInteger doneCount =
                    new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicLong lastPublish =
                    new java.util.concurrent.atomic.AtomicLong();
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.min(3, Math.max(1, claimed.size())));
            java.util.concurrent.CountDownLatch done =
                    new java.util.concurrent.CountDownLatch(claimed.size());
            for (Account a : claimed) {
                pool.submit(() -> {
                    boolean ok = false;
                    try {
                        if (a.isM3u()) {
                            ok = loadM3uStaged(a, t0, lastPublish);
                        } else {
                            ok = true;
                            for (int kind = 0; kind < 3; kind++) {
                                if (!accountExists(a.id)) { ok = false; break; }
                                Db.Writer w = db.new Writer(a.id, kind);
                                try {
                                    new Api(a).loadStage(kind, w);
                                    if (!accountExists(a.id)) {
                                        w.rollback(); ok = false; break;
                                    }
                                    w.commit();
                                } catch (Exception e) {
                                    w.rollback();
                                    ok = false;
                                    errors.add(a.name + " "
                                            + STAGE_NAMES[kind] + ": "
                                            + friendly(e));
                                    publishCurrent(t0, a.name + ": "
                                            + STAGE_NAMES[kind] + " failed");
                                    if (kind == 0) break;
                                    continue;
                                }
                                long tnow = System.currentTimeMillis();
                                if (kind == 0
                                        || tnow - lastPublish.get() > 500) {
                                    lastPublish.set(tnow);
                                    publishCurrent(t0, a.name + ": "
                                            + STAGE_NAMES[kind] + " ready"
                                            + (kind < 2 ? " · loading "
                                                    + STAGE_NAMES[kind + 1]
                                                    + "…" : ""));
                                }
                            }
                        }
                        if (ok && accountExists(a.id))
                            db.markRefreshed(a.id); // only its own stamp
                    } catch (Exception e) {
                        errors.add(a.name + ": " + friendly(e));
                    } finally {
                        refreshing.remove(a.id);
                        int d = doneCount.incrementAndGet();
                        publishCurrent(t0, a.name
                                + (ok ? " updated" : " update failed")
                                + " · " + d + "/" + claimed.size()
                                + " servers done");
                        done.countDown();
                    }
                    return null;
                });
            }
            try { done.await(); } catch (InterruptedException ignored) { }
            pool.shutdown();
            publishCurrent(t0, errors.isEmpty()
                    ? "Lists ready · updated just now"
                    : "Lists ready · failed: " + String.join("; ", errors));
        }, "catalogue").start();
    }

    private boolean accountExists(String id) {
        for (Account a : store.accounts()) if (a.id.equals(id)) return true;
        return false;
    }

    /** M3U: one interleaved file, chunk-committed so rows show early. */
    private boolean loadM3uStaged(Account a, long t0,
            java.util.concurrent.atomic.AtomicLong lastPublish) {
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
                @Override public void meta(String e, String c) { writer.meta(e, c); }
            });
            if (!accountExists(a.id)) { w.rollback(); return false; }
            w.commit();
            publishCurrent(t0, a.name + ": ready");
            return true;
        } catch (Exception e) {
            if (w != null) w.rollback();
            publishCurrent(t0, a.name + " failed: " + friendly(e));
            return false;
        }
    }

    /**
     * Publish DB state to the CURRENT screen/targets (not the targets
     * captured when a refresh started): switching account mid-refresh
     * still gets its lists updated as stages land.
     */
    private void publishCurrent(long t0, String note) {
        List<String> ids = targetIds();
        if (ids.isEmpty()) return;
        long[] t = db.totals(ids);
        String[] meta = db.meta(ids.get(0));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        ui.post(() -> {
            if (screen != SCR_HOME || status == null) return;
            expiry = meta[0]; connections = meta[1];
            status.setText(t[0] + " live · " + t[1] + " movies · " + t[2]
                    + " series · " + ms + " ms"
                    + (allMode ? " · " + ids.size() + " servers" : "")
                    + (!expiry.isEmpty() ? " · expires " + expiry : "")
                    + (note == null || note.isEmpty() ? "" : " · " + note));
            if (itemFlinging) return; // next publish/final refreshes
            preserveNextBind = true; // background update: never blank/jump
            refreshCats();
            String q = search == null ? ""
                    : search.getText().toString().trim();
            if (selSpecial != 0 && !q.isEmpty()) doSearch(q);
            else {
                // Reload the window the user is looking at, not page 1.
                if (q.isEmpty() && selSpecial == 0) restoreOffset = baseOffset;
                refreshItems();
            }
        });
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        if (m.contains("Unable to resolve host")) return "Cannot find the server. Check the address and your internet.";
        if (m.contains("timed out")) return "The server took too long to answer.";
        return m;
    }

    private void refreshCats() {
        final int gen = uiGen;
        final int t = tab;
        final List<String> ids = targetIds();
        new Thread(() -> {
            List<Cat> cats = db.cats(ids, t, allMode, acctNameMap());
            long total = 0;
            for (Cat c : cats) total += c.count;
            final long catTotalFinal = total;
            ui.post(() -> {
                if (gen != uiGen || t != tab) return;
                catTotal = catTotalFinal;
                java.util.Set<String> hidden = store.hiddenCats();
                List<Cat> visible = new ArrayList<>();
                for (Cat c : cats) if (!hidden.contains(c.id)) visible.add(c);
                // Sub-categories: children follow their parent, indented.
                java.util.Set<String> idsPresent = new java.util.HashSet<>();
                for (Cat c : visible) idsPresent.add(c.id);
                allCats = new ArrayList<>();
                java.util.Set<String> placed = new java.util.HashSet<>();
                for (Cat c : visible) {
                    if (c.parent != null && !c.parent.isEmpty()
                            && idsPresent.contains(c.parent)) continue;
                    allCats.add(c); placed.add(c.id);
                    for (Cat ch : visible) {
                        if (c.id.equals(ch.parent)) {
                            if (!ch.name.startsWith("    "))
                                ch.name = "    ↳ " + ch.name;
                            allCats.add(ch); placed.add(ch.id);
                        }
                    }
                }
                for (Cat c : visible) if (!placed.contains(c.id)) allCats.add(c);
                applyCatFilter();
            });
        }, "cats").start();
    }

    /** Category filter: Arabic-normalised substring over loaded cats. */
    private void applyCatFilter() {
        String q = catSearch == null ? "" : catSearch.getText().toString().trim();
        if (q.isEmpty()) {
            shownCats = new ArrayList<>(allCats);
        } else {
            String nq = SearchIndex.normalize(q);
            shownCats = new ArrayList<>();
            for (Cat c : allCats)
                if (SearchIndex.normalize(c.name).contains(nq)) shownCats.add(c);
        }
        if (catList != null) {
            int first = restoreCatsPending ? savedCatFirst
                    : catList.getFirstVisiblePosition();
            View cv = catList.getChildAt(0);
            int top = restoreCatsPending ? savedCatTop
                    : (cv == null ? 0 : cv.getTop() - catList.getPaddingTop());
            int sel = catList.getSelectedItemPosition();
            if (selSpecial != 0) sel = selSpecial - 1;
            else if (selCat != null) {
                sel = 2;
                for (int i = 0; i < shownCats.size(); i++)
                    if (selCat.equals(shownCats.get(i).id)) { sel = i + 3; break; }
            } else if (restoreCatsPending) sel = Math.max(0, first);
            restoreCatsPending = false;
            suppressCatFocus = true;
            ArrayAdapter<Cat> adapter = catAdapter(); // notifies if stable
            if (catList.getAdapter() != adapter) catList.setAdapter(adapter);
            int count = shownCats.size() + 3;
            if (count > 0) {
                if (catList.hasFocus() && sel >= 0)
                    catList.setSelection(Math.min(sel, count - 1));
                else if (first > 0)
                    catList.setSelectionFromTop(
                            Math.min(first, count - 1), top);
            }
            ui.post(() -> suppressCatFocus = false);
        }
    }

    private java.util.Map<String, String> acctNameMap() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (Account a : store.accounts()) m.put(a.id, a.name);
        return m;
    }

    /** Build the SQL query for the current tab/category/search. */
    private Db.Query buildQuery(String searchQ) {
        Db.Query q = new Db.Query();
        List<String> ids = targetIds();
        StringBuilder w = new StringBuilder("acctId IN (" + Db.marks(ids.size()) + ")");
        List<String> args = new ArrayList<>(ids);
        if (searchQ != null && !searchQ.isEmpty()) {
            w.append(" AND kind=?"); args.add(String.valueOf(tab));
            for (String tok : SearchIndex.tokenize(searchQ)) {
                w.append(" AND nameNorm LIKE ?");
                args.add("%" + tok + "%");
            }
        } else {
            w.append(" AND kind=?"); args.add(String.valueOf(tab));
            if (selCat != null && ids.contains(selCat.substring(0, Math.max(0, selCat.indexOf('|'))))) {
                int bar = selCat.indexOf('|');
                // Parent category includes its sub-categories.
                List<String> catIds = new ArrayList<>();
                catIds.add(selCat.substring(bar + 1));
                for (Cat c : allCats)
                    if (selCat.equals(c.parent) && c.id != null) {
                        int b2 = c.id.indexOf('|');
                        if (b2 > 0) catIds.add(c.id.substring(b2 + 1));
                    }
                w.append(" AND acctId=? AND cat IN (").append(Db.marks(catIds.size())).append(")");
                args.add(selCat.substring(0, bar));
                args.addAll(catIds);
            } else {
                // Exclude hidden categories.
                for (String h : store.hiddenCats()) {
                    int bar = h.indexOf('|');
                    if (bar < 0) continue;
                    w.append(" AND NOT (acctId=? AND cat=?)");
                    args.add(h.substring(0, bar)); args.add(h.substring(bar + 1));
                }
            }
        }
        q.where = w.toString(); q.args = args;
        switch (store.setting("sort", "Provider order")) {
            case "A–Z": q.order = "nameNorm,acctId,seq"; break;
            case "Z–A": q.order = "nameNorm DESC,acctId,seq"; break;
            case "Channel number": q.order = "acctId,seq"; break; // provider seq = channel no.
            case "Newest added": q.order = "seq DESC,acctId"; break;
            default: q.order = "acctId,seq";
        }
        return q;
    }

    private void refreshItems() {
        if (selSpecial != 0 && search.getText().toString().trim().isEmpty()) {
            refreshKeyItems();
            return;
        }
        query = buildQuery(search.getText().toString().trim());
        loadFirstPage();
    }

    private void loadFirstPage() {
        final Db.Query q = query;
        final int gen = uiGen;
        final int offset = restoreOffset;
        restoreOffset = 0;
        new Thread(() -> {
          try {
            long total = db.count(q);
            int off = offset;
            List<Item> page = db.page(q, off, PAGE);
            if (page.isEmpty() && off > 0) { off = 0; page = db.page(q, 0, PAGE); }
            final int base = off;
            final List<Item> result = page;
            ui.post(() -> {
                if (gen != uiGen || q != query) return;
                shown.clear(); shown.addAll(result); totalShown = total; baseOffset = base;
                bindItems();
            });
          } catch (Exception e) {
            ui.post(() -> { if (q == query)
                playError("Could not load list", e); });
          }
        }, "page").start();
    }

    private void loadNextPage() {
        if (loadingPage || query == null || baseOffset + shown.size() >= totalShown) return;
        loadingPage = true;
        final Db.Query q = query;
        final int offset = baseOffset + shown.size();
        new Thread(() -> {
            List<Item> page;
            try { page = db.page(q, offset, PAGE); }
            catch (Exception e) { page = null; }
            final List<Item> result = page;
            ui.post(() -> {
                loadingPage = false; // never wedge paging on failure
                if (q != query || result == null || result.isEmpty()) return;
                android.widget.AbsListView active = activeList();
                int first = active.getFirstVisiblePosition();
                View child = active.getChildAt(0);
                int top = child == null ? 0
                        : child.getTop() - active.getPaddingTop();
                shown.addAll(result);
                // Sliding window: cap memory, drop in one PAGE chunk
                // and restore the exact visual position.
                if (shown.size() > 1500 && first > PAGE + 50) {
                    shown.subList(0, PAGE).clear();
                    baseOffset += PAGE;
                    first -= PAGE;
                    notifyItems();
                    active.setSelectionFromTop(Math.max(0, first), top);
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
        }, "page-next").start();
    }

    private void loadPrevPage() {
        if (loadingPage || query == null || baseOffset == 0) return;
        loadingPage = true;
        final Db.Query q = query;
        final int offset = Math.max(0, baseOffset - PAGE);
        new Thread(() -> {
            List<Item> page;
            try { page = db.page(q, offset, baseOffset - offset); }
            catch (Exception e) { page = null; }
            final List<Item> result = page;
            ui.post(() -> {
                loadingPage = false;
                if (q != query || result == null || result.isEmpty()) return;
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
                notifyItems();
                // Keep the same rows on screen after prepending.
                active.setSelectionFromTop(first + added, top);
            });
        }, "page-prev").start();
    }

    private void notifyItems() {
        android.widget.AbsListView active = activeList();
        if (active.getAdapter() instanceof ArrayAdapter)
            ((ArrayAdapter<?>) active.getAdapter()).notifyDataSetChanged();
    }

    /** This section's Favourites / Continue (keys preserved). */
    private void refreshKeyItems() {
        query = null;
        final int t = tab;
        final int special = selSpecial;
        new Thread(() -> {
            List<Item> out = new ArrayList<>();
            if (special == 1) {
                for (String k : store.favs) {
                    if (!kindInSection(keyKind(k))) continue;
                    Item it = itemForKey(k);
                    if (it != null) out.add(it);
                    if (out.size() >= 1000) break;
                }
                if ("Z–A".equals(store.setting("sort", "Provider order")))
                    out.sort((a, b) -> b.name.compareToIgnoreCase(a.name));
                else if (!"Provider order".equals(store.setting("sort", "Provider order"))
                        && !"Newest added".equals(store.setting("sort", "Provider order")))
                    out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
            } else {
                for (Store.Hist h : store.history()) {
                    if (!kindInSection(keyKind(h.key))) continue;
                    Item it = itemForKey(h.key);
                    if (it != null) out.add(it);
                }
            }
            ui.post(() -> {
                if (t != tab || special != selSpecial) return;
                shown.clear(); shown.addAll(out); totalShown = out.size(); baseOffset = 0;
                bindItems();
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
        if (q.isEmpty()) { refreshItems(); return; }
        if (selSpecial != 0) { // search within favourites / continue
            final int t = tab;
            final int special = selSpecial;
            new Thread(() -> {
                List<Item> out = new ArrayList<>();
                String nq = SearchIndex.normalize(q);
                if (special == 1) {
                    for (String k : store.favs) {
                        if (!kindInSection(keyKind(k))) continue;
                        Item it = itemForKey(k);
                        if (it != null && SearchIndex.normalize(it.name).contains(nq)) out.add(it);
                    }
                } else {
                    for (Store.Hist h : store.history()) {
                        if (!kindInSection(keyKind(h.key))) continue;
                        Item it = itemForKey(h.key);
                        if (it != null && SearchIndex.normalize(it.name).contains(nq)) out.add(it);
                    }
                }
                ui.post(() -> {
                    if (t != tab || special != selSpecial) return;
                    shown.clear(); shown.addAll(out); totalShown = out.size(); baseOffset = 0;
                    bindItems();
                    status.setText(out.size() + " result(s) for “" + q + "”");
                });
            }, "search-keys").start();
            return;
        }
        query = buildQuery(q);
        final Db.Query qq = query;
        new Thread(() -> {
            List<Item> page = db.page(qq, 0, 500);
            long total = db.count(qq);
            ui.post(() -> {
                if (qq != query) return;
                shown.clear(); shown.addAll(page); totalShown = Math.min(total, 500); baseOffset = 0;
                bindItems();
                status.setText(total + " result(s) for “" + q + "”");
            });
        }, "search").start();
    }

    private void bindItems() {
        boolean preserve = preserveNextBind;
        preserveNextBind = false;
        boolean restore = restoreItemsPending;
        restoreItemsPending = false;
        android.widget.AbsListView active = activeList();
        android.widget.AbsListView visibleList =
                itemGrid != null && itemGrid.getVisibility() == View.VISIBLE
                        ? itemGrid : itemList;
        int first = restore ? savedItemFirst
                : preserve ? visibleList.getFirstVisiblePosition() : 0;
        int top = restore ? savedItemTop : 0;
        boolean grid = isGrid();
        if (viewBtn != null) viewBtn.setText(viewLabel());
        itemList.setVisibility(grid ? View.GONE : View.VISIBLE);
        if (itemGrid != null) itemGrid.setVisibility(grid ? View.VISIBLE : View.GONE);
        if (previewBox != null && (tab != 0 || !previewEnabled()))
            previewBox.setVisibility(View.GONE);
        // Focus order follows the visible list/grid.
        if (search != null) search.setNextFocusDownId(active.getId());
        if (catList != null) catList.setNextFocusRightId(active.getId());
        ArrayAdapter<Item> adapter = grid ? gridAdapter() : itemAdapter();
        if (active.getAdapter() != adapter) active.setAdapter(adapter);
        // else: stable adapter already notified — no flicker/reset
        if (shown.isEmpty())
            status.setText("Nothing here yet. Try another category, clear search, "
                    + "or press ⟳ to refresh. Long-press an item for favourite / "
                    + "catch-up / external player.");
        if ((restore || preserve) && !shown.isEmpty()) {
            int clamped = Math.min(Math.max(0, first), shown.size() - 1);
            if (clamped > 0) active.setSelectionFromTop(clamped, top);
        }
        // Same-view background publish: notify keeps scroll/focus;
        // list<->grid switch restores the same first item.
    }

    /** Poster grid for movies/series: poster + title, same paging data. */
    private ArrayAdapter<Item> gridAdapter() {
        if (gridAdapterInst != null) {
            gridAdapterInst.notifyDataSetChanged();
            return gridAdapterInst;
        }
        gridAdapterInst = new ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout cell;
                android.widget.ImageView img;
                TextView initial, title, meta;
                if (convert instanceof LinearLayout
                        && ((LinearLayout) convert).getChildCount() == 3) {
                    cell = (LinearLayout) convert;
                    android.widget.FrameLayout fr =
                            (android.widget.FrameLayout) cell.getChildAt(0);
                    initial = (TextView) fr.getChildAt(0);
                    img = (android.widget.ImageView) fr.getChildAt(1);
                    title = (TextView) cell.getChildAt(1);
                    meta = (TextView) cell.getChildAt(2);
                } else {
                    cell = new LinearLayout(getContext());
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setBackground(Ui.focusBg(getContext()));
                    cell.setPadding(Ui.dp(getContext(), 8), Ui.dp(getContext(), 8),
                            Ui.dp(getContext(), 8), Ui.dp(getContext(), 8));
                    cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 210)));
                    android.widget.FrameLayout fr = new android.widget.FrameLayout(getContext());
                    fr.setBackground(Ui.round(getContext(), Ui.SURF2, 0, 10));
                    fr.setClipToOutline(true);
                    fr.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View v, android.graphics.Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                                    Ui.dp(getContext(), 10));
                        }
                    });
                    initial = new TextView(getContext());
                    initial.setTextColor(Ui.ACCENT); initial.setTextSize(34);
                    initial.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    initial.setGravity(Gravity.CENTER);
                    fr.addView(initial, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    img = new android.widget.ImageView(getContext());
                    img.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    fr.addView(img, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    cell.addView(fr, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 140)));
                    title = new TextView(getContext());
                    title.setTextColor(Ui.TXT); title.setTextSize(14);
                    title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    title.setSingleLine(true);
                    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    cell.addView(title);
                    meta = new TextView(getContext());
                    meta.setTextColor(Ui.DIM); meta.setTextSize(12);
                    meta.setSingleLine(true);
                    meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    cell.addView(meta);
                }
                Item it = getItem(pos);
                initial.setText(it.name.isEmpty() ? "?"
                        : it.name.substring(0, 1).toUpperCase());
                Posters.load(img, it.img);
                title.setText((store.favs.contains(it.key()) ? "★ " : "") + it.name);
                meta.setText(metaFor(it));
                cell.setOnContextClickListener(v -> { itemMenu(it); return true; });
                return cell;
            }
        };
        return gridAdapterInst;
    }

    private String metaFor(Item it) {
        StringBuilder m = new StringBuilder();
        if (it.rating > 0) m.append("★ ").append(String.format(java.util.Locale.US, "%.1f", it.rating));
        if (it.archiveDays > 0) {
            if (m.length() > 0) m.append("   ");
            m.append("⟲ ").append(it.archiveDays).append("d catch-up");
        }
        if (selSpecial != 0 || !search.getText().toString().isEmpty()) {
            if (m.length() > 0) m.append("   ");
            m.append(it.kind == 0 ? "Live" : it.kind == 1 ? "Movie" : "Series");
        }
        if (allMode) {
            if (m.length() > 0) m.append("   ·   ");
            m.append(accountName(it.acctId));
        }
        if (store.watched.contains(it.key())) {
            if (m.length() > 0) m.append("   ");
            m.append("✓ watched");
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
                + (it.rating > 0 ? "  ★" + String.format(java.util.Locale.US, "%.1f", it.rating) : "");
        return mark + it.name + done + extra + kind
                + (allMode ? "  · " + accountName(it.acctId) : "");
    }


    private ArrayAdapter<Cat> catAdapter() {
        // Row 0 is synthetic "All"; shownCats follow. Stable adapter:
        // rows are mutated + notified, never replaced.
        catRows.clear();
        Cat fav = new Cat(); fav.id = "__fav"; fav.name = "★ Favourites";
        fav.count = favCount();
        Cat cont = new Cat(); cont.id = "__cont"; cont.name = "↺ Continue";
        cont.count = continueCount();
        Cat all = new Cat(); all.id = null; all.name = "All"; all.count = (int) Math.min(catTotal, Integer.MAX_VALUE);
        catRows.add(fav); catRows.add(cont); catRows.add(all);
        catRows.addAll(shownCats);
        if (catAdapterInst != null) {
            catAdapterInst.notifyDataSetChanged();
            return catAdapterInst;
        }
        catAdapterInst = new ArrayAdapter<Cat>(this, android.R.layout.simple_list_item_1, catRows) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout row; TextView name, count;
                if (convert instanceof LinearLayout && ((LinearLayout) convert).getChildCount() == 2) {
                    row = (LinearLayout) convert;
                    name = (TextView) row.getChildAt(0);
                    count = (TextView) row.getChildAt(1);
                } else {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    name = new TextView(getContext());
                    name.setTextSize(15); name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.addView(name, new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    count = new TextView(getContext());
                    count.setTextSize(12); count.setTextColor(Ui.FAINT);
                    row.addView(count);
                    row.setPadding(Ui.dp(getContext(), 16), Ui.dp(getContext(), 11),
                            Ui.dp(getContext(), 14), Ui.dp(getContext(), 11));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = Ui.dp(getContext(), 4);
                    row.setLayoutParams(lp);
                }
                Cat c = getItem(pos);
                boolean selected = "__fav".equals(c.id) ? selSpecial == 1
                        : "__cont".equals(c.id) ? selSpecial == 2
                        : c.id == null ? (selCat == null && selSpecial == 0)
                        : c.id.equals(selCat);
                name.setText(c.name);
                name.setTextColor(selected ? Ui.TXT : Ui.DIM);
                name.setTypeface(selected ? android.graphics.Typeface.DEFAULT_BOLD
                        : android.graphics.Typeface.DEFAULT);
                count.setText(String.valueOf(c.count));
                row.setBackground(Ui.catBg(getContext(), selected));
                row.setOnContextClickListener(v -> {
                    if (c.id != null && !c.id.startsWith("__")) catMenu(c);
                    return true;
                });
                return row;
            }
        };
        return catAdapterInst;
    }

    private ArrayAdapter<String> rowAdapter(List<String> labels) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                t.setTextColor(Ui.TXT); t.setTextSize(15);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setPadding(Ui.dp(getContext(), 16), Ui.dp(getContext(), 11),
                        Ui.dp(getContext(), 16), Ui.dp(getContext(), 11));
                t.setBackground(Ui.focusBg(getContext()));
                return t;
            }
        };
    }

    /** Item rows: poster thumb, title + meta, favourite star. Compact. */
    private ArrayAdapter<Item> itemAdapter() {
        if (itemAdapterInst != null) {
            itemAdapterInst.notifyDataSetChanged();
            return itemAdapterInst;
        }
        itemAdapterInst = new ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout row, texts;
                android.widget.FrameLayout thumb;
                android.widget.ImageView img;
                TextView initial, title, meta, star;
                if (convert instanceof LinearLayout
                        && ((LinearLayout) convert).getChildCount() == 4) {
                    row = (LinearLayout) convert;
                    thumb = (android.widget.FrameLayout) row.getChildAt(0);
                    initial = (TextView) thumb.getChildAt(0);
                    img = (android.widget.ImageView) thumb.getChildAt(1);
                    texts = (LinearLayout) row.getChildAt(1);
                    title = (TextView) texts.getChildAt(0);
                    meta = (TextView) texts.getChildAt(1);
                    star = (TextView) row.getChildAt(2);
                } else {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(Ui.focusBg(getContext()));
                    row.setPadding(Ui.dp(getContext(), 10), Ui.dp(getContext(), 6),
                            Ui.dp(getContext(), 14), Ui.dp(getContext(), 6));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 68));
                    rlp.bottomMargin = Ui.dp(getContext(), 6);
                    row.setLayoutParams(rlp);

                    thumb = new android.widget.FrameLayout(getContext());
                    thumb.setBackground(Ui.round(getContext(), Ui.SURF2, 0, 10));
                    thumb.setClipToOutline(true);
                    thumb.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View v, android.graphics.Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                                    Ui.dp(getContext(), 10));
                        }
                    });
                    initial = new TextView(getContext());
                    initial.setTextColor(Ui.ACCENT); initial.setTextSize(20);
                    initial.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    initial.setGravity(Gravity.CENTER);
                    thumb.addView(initial, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    img = new android.widget.ImageView(getContext());
                    img.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    thumb.addView(img, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    row.addView(thumb, new LinearLayout.LayoutParams(
                            Ui.dp(getContext(), 46), Ui.dp(getContext(), 56)));

                    texts = new LinearLayout(getContext());
                    texts.setOrientation(LinearLayout.VERTICAL);
                    texts.setGravity(Gravity.CENTER_VERTICAL);
                    title = new TextView(getContext());
                    title.setTextColor(Ui.TXT); title.setTextSize(16);
                    title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    title.setSingleLine(true);
                    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    meta = new TextView(getContext());
                    meta.setTextColor(Ui.DIM); meta.setTextSize(12);
                    meta.setSingleLine(true);
                    meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(title); texts.addView(meta);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    tlp.leftMargin = Ui.dp(getContext(), 14);
                    row.addView(texts, tlp);

                    star = new TextView(getContext());
                    star.setTextColor(Ui.GOLD); star.setTextSize(18);
                    row.addView(star);
                    TextView menu = new TextView(getContext());
                    menu.setText("⋮"); menu.setTextColor(Ui.DIM); menu.setTextSize(20);
                    menu.setGravity(Gravity.CENTER);
                    menu.setPadding(Ui.dp(getContext(), 10), Ui.dp(getContext(), 10),
                            Ui.dp(getContext(), 2), Ui.dp(getContext(), 10));
                    menu.setBackground(Ui.pillBg(getContext(), false));
                    menu.setFocusable(false);
                    row.addView(menu);
                }
                Item it = getItem(pos);
                String num = tab == 0 && search.getText().toString().isEmpty()
                        ? (baseOffset + pos + 1) + "  " : "";
                title.setText(num + it.name);
                String m = metaFor(it);
                meta.setText(m);
                meta.setVisibility(m.isEmpty() ? View.GONE : View.VISIBLE);
                star.setText(store.favs.contains(it.key()) ? "★" : "");
                String name = it.name == null ? "" : it.name.trim();
                initial.setText(name.isEmpty() ? "▶"
                        : name.substring(0, 1).toUpperCase(java.util.Locale.US));
                Posters.load(img, it.img);
                // Mouse hover previews live channels (debounced).
                row.setOnHoverListener((v, e) -> {
                    if (e.getAction() == MotionEvent.ACTION_HOVER_ENTER
                            && tab == 0 && it.kind == 0)
                        schedulePreview(it);
                    return false;
                });
                // Mouse right-click + ⋮ affordance = long-press menu.
                row.setOnContextClickListener(v -> { itemMenu(it); return true; });
                row.getChildAt(3).setOnClickListener(v -> itemMenu(it));
                return row;
            }
        };
        return itemAdapterInst;
    }

    /** Click/tap/OK on an item. Live + preview on: first tap/click
     *  previews, second tap/click (or remote OK) goes fullscreen. */
    private void onItemClicked(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        Item it = shown.get(pos);
        if (tab == 0 && it.kind == 0 && previewEnabled()) {
            boolean okKey = System.currentTimeMillis() - lastOkKeyAt < 400;
            if (okKey || it.key().equals(previewKey)) {
                stopPreview(true);
                open(it, baseOffset + pos);
            } else {
                ui.removeCallbacks(previewStart);
                startPreview(it);
                activeList().setSelection(pos);
            }
            return;
        }
        stopPreview(true);
        open(it, baseOffset + pos);
    }

    private void open(Item it, int pos) {
        if (status != null) status.setText("Opening " + it.name + "…");
        if (it.kind == 2) { openSeries(it); return; }
        // Zap siblings: a window around the tapped item from the DB,
        // never the whole list. Any failure falls back to the visible
        // page instead of silently doing nothing (a locked DB during
        // a background refresh used to kill this thread unnoticed).
        if (query != null) {
            final Db.Query q = query;
            final int from = Math.max(0, pos - 100);
            final List<Item> fallback = new ArrayList<>(shown);
            new Thread(() -> {
                List<Item> sib;
                try { sib = db.page(q, from, 300); }
                catch (Exception e) { sib = fallback; }
                if (sib == null || sib.isEmpty()) sib = fallback;
                final List<Item> result = sib;
                ui.post(() -> play(it, result));
            }, "siblings").start();
        } else play(it, shown);
    }

    private void playError(String what, Exception e) {
        String msg = what + (e == null || e.getMessage() == null
                ? "" : ": " + e.getMessage());
        if (status != null) status.setText(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void openSeries(Item series) {
        status.setText("Loading episodes…");
        new Thread(() -> {
            try {
                Account a = accountFor(series);
                if (a == null) throw new Exception("account not found");
                List<Item> eps = new Api(a).episodes(series.id);
                for (Item ep : eps) {
                    ep.acctId = a.id;
                }
                ui.post(() -> {
                    if (eps.isEmpty()) { status.setText("No episodes returned for " + series.name); return; }
                    String[] labels = new String[eps.size()];
                    for (int i = 0; i < eps.size(); i++)
                        labels[i] = (store.watched.contains(eps.get(i).key()) ? "✓ " : "") + eps.get(i).name;
                    new AlertDialog.Builder(this).setTitle(series.name)
                            .setItems(labels, (d, w) -> play(eps.get(w), eps)).show();
                });
            } catch (Exception e) {
                ui.post(() -> playError("Episodes failed for "
                        + series.name, e));
            }
        }, "episodes").start();
    }

    private void play(Item it, List<Item> siblings) {
      try {
        // Per-content-type player choice.
        String choice = playerChoiceFor(it.kind);
        if (!"Internal".equals(choice)) {
            if (launchExternal(it, choice)) {
                store.addHistory(it.key(), it.name, it.kind);
                return;
            }
            Toast.makeText(this, choice + " player not found — using internal player",
                    Toast.LENGTH_LONG).show();
        }
        // Resume prompt for movies/episodes.
        long resume = (it.kind == 1 || it.kind == 3) ? store.resume(it.key()) : 0;
        if (resume > 0 && store.settingBool("resume_prompt", true)) {
            String at = String.format(java.util.Locale.US, "%d:%02d",
                    resume / 60000, (resume / 1000) % 60);
            new AlertDialog.Builder(this).setTitle(it.name)
                    .setItems(new String[]{"▶ Continue from " + at, "↺ Start over"},
                            (d, w) -> {
                                if (w == 1) store.setResume(it.key(), 0, 0);
                                playInternal(it, siblings);
                            }).show();
            return;
        }
        playInternal(it, siblings);
      } catch (Exception e) {
        playError("Could not play " + it.name, e);
      }
    }

    private String playerChoiceFor(int kind) {
        String key = kind == 0 ? "player_live" : kind == 1 ? "player_movie" : "player_series";
        return store.setting(key, "Internal");
    }

    /** Launch VLC / MX / user-chosen external player. Returns success. */
    private boolean launchExternal(Item it, String choice) {
        String url = it.url != null && it.url.length() > 0 ? it.url
                : new Api(accountFor(it)).streamUrl(it);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(android.net.Uri.parse(url), "video/*");
        i.putExtra("title", it.name);
        if ("VLC".equals(choice)) i.setPackage("org.videolan.vlc");
        else if ("MX Player".equals(choice)) i.setPackage("com.mxtech.videoplayer.ad");
        else if ("Custom".equals(choice)) {
            String pkg = store.setting("ext_player_pkg", "");
            if (pkg.isEmpty()) return false;
            i.setPackage(pkg);
        }
        try { startActivity(i); return true; }
        catch (Exception e) {
            if ("MX Player".equals(choice)) {
                i.setPackage("com.mxtech.videoplayer.pro");
                try { startActivity(i); return true; } catch (Exception ignored) { }
            }
            return false;
        }
    }

    private void playInternal(Item it, List<Item> siblings) {
        store.addHistory(it.key(), it.name, it.kind);
        ArrayList<String> urls = new ArrayList<>(), names = new ArrayList<>(), keys = new ArrayList<>();
        int start = -1;
        List<Item> all = siblings == null ? new ArrayList<>() : siblings;
        for (Item s : all) {
            if (s.kind == 2) continue;
            Account a = accountFor(s);
            String url = s.url != null && s.url.length() > 0 ? s.url
                    : a == null ? "" : new Api(a).streamUrl(s);
            if (url == null || url.isEmpty()) continue;
            if (s.key().equals(it.key())) start = urls.size();
            urls.add(url); names.add(s.name); keys.add(s.key());
        }
        if (start < 0) { // clicked item must always be playable
            Account a = accountFor(it);
            String url = it.url != null && it.url.length() > 0 ? it.url
                    : a == null ? "" : new Api(a).streamUrl(it);
            if (url == null || url.isEmpty()) {
                playError("No stream address for " + it.name
                        + " (account missing?)", null);
                return;
            }
            urls.add(0, url); names.add(0, it.name); keys.add(0, it.key());
            start = 0;
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", urls);
        i.putStringArrayListExtra("names", names);
        i.putStringArrayListExtra("keys", keys);
        i.putExtra("start", start);
        i.putExtra("live", it.kind == 0);
        try { startActivity(i); }
        catch (Exception e) { playError("Could not open player", e); }
    }


    // ---------- Account import / export ----------
    // Format: {"accounts":[{"name":"..","server":"..","user":"..","pass":"..","m3u":".."}]}
    private static final int REQ_EXPORT = 41, REQ_IMPORT = 42;

    private void exportAccounts() {
        if (acct == null) { Toast.makeText(this, "No account to export", Toast.LENGTH_SHORT).show(); return; }
        new AlertDialog.Builder(this)
                .setTitle("Export accounts")
                .setMessage("The file contains plain-text passwords. "
                        + "Keep it private and delete it when you are done.")
                .setPositiveButton("Export", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/json");
                    i.putExtra(Intent.EXTRA_TITLE, "egymayor-accounts.json");
                    startActivityForResult(i, REQ_EXPORT);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void importAccounts() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_IMPORT);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        if (req == REQ_EXPORT) {
            new Thread(() -> {
                try {
                    JSONObject root = new JSONObject();
                    JSONArray arr = new JSONArray();
                    for (Account a : store.accounts()) {
                        JSONObject o = new JSONObject();
                        o.put("name", a.name); o.put("server", a.server);
                        o.put("user", a.user); o.put("pass", a.pass); o.put("m3u", a.m3u);
                        arr.put(o);
                    }
                    root.put("accounts", arr);
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        os.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> Toast.makeText(this, "Exported " + store.accounts().size() + " account(s). "
                            + "It contains plain-text passwords — keep it private.",
                            Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this, "Export failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "export").start();
        } else if (req == REQ_IMPORT) {
            new Thread(() -> {
                try {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(
                            getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
                        char[] buf = new char[8192]; int n;
                        while ((n = br.read(buf)) > 0) {
                            sb.append(buf, 0, n);
                            if (sb.length() > 1_000_000) throw new Exception("File too big");
                        }
                    }
                    java.util.List<Account> list = parseAccounts(sb.toString());
                    ui.post(() -> pickImported(list));
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Import failed: not a valid accounts file (" + e.getMessage() + ")",
                            Toast.LENGTH_LONG).show());
                }
            }, "import").start();
        } else if (req == REQ_EXPORT_BK) {
            new Thread(() -> {
                try {
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        os.write(backupJson().toString(2).getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> Toast.makeText(this,
                            "Exported " + store.favs.size() + " favourite(s) and "
                                    + store.history().size() + " history entries.",
                            Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this, "Export failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "export-bk").start();
        } else if (req == REQ_IMPORT_BK) {
            new Thread(() -> {
                try {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(
                            getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
                        char[] buf = new char[8192]; int n;
                        while ((n = br.read(buf)) > 0) {
                            sb.append(buf, 0, n);
                            if (sb.length() > 2_000_000) throw new Exception("File too big");
                        }
                    }
                    String result = applyBackup(sb.toString());
                    ui.post(() -> {
                        Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                        if (acct != null) { refreshCats(); refreshItems(); }
                        else if (acct != null) showHome(true);
                    });
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this,
                            "Import failed: not a valid backup file (" + e.getMessage() + ")",
                            Toast.LENGTH_LONG).show());
                }
            }, "import-bk").start();
        }
    }

    static java.util.List<Account> parseAccounts(String json) throws Exception {
        JSONObject root = new JSONObject(json.trim());
        JSONArray arr = root.optJSONArray("accounts");
        if (arr == null) { // tolerate a single bare account object
            arr = new JSONArray(); arr.put(root);
        }
        java.util.List<Account> out = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Account a = new Account();
            a.name = o.optString("name", "Imported account");
            a.server = o.optString("server", o.optString("host", ""));
            a.user = o.optString("user", o.optString("username", ""));
            a.pass = o.optString("pass", o.optString("password", ""));
            a.m3u = o.optString("m3u", o.optString("url", ""));
            if (a.isM3u() || (a.server.length() > 0 && a.user.length() > 0)) out.add(a);
        }
        if (out.isEmpty()) throw new Exception("no usable accounts in file");
        return out;
    }

    private void pickImported(java.util.List<Account> list) {
        java.util.List<Account> saved = new ArrayList<>();
        for (Account a : list) saved.add(store.upsertAccount(a));
        if (saved.size() == 1) { useImported(saved.get(0)); return; }
        String[] labels = new String[saved.size() + 1];
        labels[0] = "All accounts combined (" + saved.size() + " imported)";
        for (int i = 0; i < saved.size(); i++)
            labels[i + 1] = saved.get(i).name + "  ·  "
                    + (saved.get(i).isM3u() ? "M3U" : saved.get(i).server);
        new AlertDialog.Builder(this)
                .setTitle("Imported " + saved.size() + " accounts — open which?")
                .setItems(labels, (d, w) -> {
                    if (w == 0) {
                        allMode = true; store.setActiveId("all"); selCat = null;
                        clearSavedHomeState();
                        acct = store.account();
                        Toast.makeText(this, "Imported " + saved.size() + " accounts",
                                Toast.LENGTH_SHORT).show();
                        showHome(true);
                    } else useImported(saved.get(w - 1));
                }).show();
    }

    private void useImported(Account a) {
        allMode = false;
        selCat = null; selSpecial = 0; clearSavedHomeState();
        acct = a;
        store.setActiveId(a.id);
        Toast.makeText(this, "Imported account: " + a.name, Toast.LENGTH_SHORT).show();
        showHome(true);
    }


    // ---------- History + favourites backup ----------
    // Format: {"favourites":[{"key":"0:123","name":"..","kind":0}],
    //          "history":[{"key":"1:45","name":"..","kind":1,"pos":123000,"watched":true,"at":0}]}
    // Import merges with what is on this box; nothing existing is removed.
    private static final int REQ_EXPORT_BK = 43, REQ_IMPORT_BK = 44;

    private String nameForKey(String key) {
        for (Store.Hist h : store.history()) if (h.key.equals(key)) return h.name;
        Item it = itemForKey(key);
        return it == null ? "" : it.name;
    }

    private JSONObject backupJson() throws Exception {
        JSONObject root = new JSONObject();
        JSONArray favs = new JSONArray();
        for (String k : store.favs) {
            JSONObject o = new JSONObject();
            o.put("key", k); o.put("name", nameForKey(k));
            o.put("kind", kindOf(k));
            favs.put(o);
        }
        root.put("favourites", favs);
        JSONArray hist = new JSONArray();
        for (Store.Hist h : store.history()) {
            JSONObject o = new JSONObject();
            o.put("key", h.key); o.put("name", h.name); o.put("kind", h.kind);
            o.put("pos", store.resume(h.key));
            o.put("watched", store.watched.contains(h.key));
            o.put("at", h.at);
            hist.put(o);
        }
        root.put("history", hist);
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
        startActivityForResult(i, REQ_EXPORT_BK);
    }

    private void importBackup() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_IMPORT_BK);
    }

    private String applyBackup(String json) throws Exception {
        JSONObject root = new JSONObject(json.trim());
        int favAdded = 0, histAdded = 0;
        java.util.Set<String> newFavs = new java.util.HashSet<>();
        JSONArray favs = root.optJSONArray("favourites");
        if (favs == null) favs = root.optJSONArray("favorites");
        if (favs != null) for (int i = 0; i < favs.length(); i++) {
            Object e = favs.opt(i);
            String k = e instanceof JSONObject ? ((JSONObject) e).optString("key")
                    : String.valueOf(e);
            if (k.length() > 0 && !store.favs.contains(k)) { newFavs.add(k); favAdded++; }
        }
        java.util.Set<String> newWatched = new java.util.HashSet<>();
        java.util.List<Store.Hist> merged = store.history();
        java.util.Set<String> have = new java.util.HashSet<>();
        for (Store.Hist h : merged) have.add(h.key);
        JSONArray hist = root.optJSONArray("history");
        if (hist != null) for (int i = 0; i < hist.length(); i++) {
            JSONObject o = hist.optJSONObject(i);
            if (o == null) continue;
            String k = o.optString("key");
            if (k.length() == 0) continue;
            if (o.optBoolean("watched")) newWatched.add(k);
            long pos = o.optLong("pos");
            if (pos > 0 && store.resume(k) == 0) store.setResume(k, pos, 0);
            if (!have.contains(k)) {
                Store.Hist h = new Store.Hist();
                h.key = k; h.name = o.optString("name");
                h.kind = o.optInt("kind", kindOf(k)); h.at = o.optLong("at");
                merged.add(h); have.add(k); histAdded++;
            }
        }
        merged.sort((a, b) -> Long.compare(b.at, a.at));
        store.saveHistory(merged);
        store.mergeFavsWatched(newFavs, newWatched);
        // A combined file may also carry accounts.
        String extra = "";
        if (root.optJSONArray("accounts") != null) {
            java.util.List<Account> list = parseAccounts(json);
            if (!list.isEmpty() && acct == null) { acct = list.get(0); store.saveAccount(acct); }
            extra = " Accounts in file: " + list.size() + ".";
        }
        return "Imported " + favAdded + " favourite(s) and " + histAdded
                + " history entr" + (histAdded == 1 ? "y" : "ies")
                + ". Nothing already on this box was removed." + extra;
    }


    // ---------- Settings ----------
    private void settingsDialog() {
        if (screen != SCR_SETTINGS) {
            settingsReturn = screen;
            if (screen == SCR_HOME) saveHomeState();
            stopPreview(true);
        }
        screen = SCR_SETTINGS;
        String[] labels = {
            "Search for updates",
            "Automatic update check: " + (store.settingBool("auto_update", true) ? "On" : "Off"),
            "Buffer size: " + store.setting("buffer", "Auto"),
            "Live stream format: " + store.setting("live_format", "HLS first"),
            "Preferred audio language: " + store.setting("audio_lang", "ar"),
            "Preferred subtitle language: " + store.setting("text_lang", "ar"),
            "Default playback speed: " + store.setting("speed", "1.0") + "x",
            "Default aspect: " + store.setting("aspect", "Fit"),
            "Player name (User-Agent): " + store.setting("ua", "EgyMayorStreamMuse"),
            "Sort channels/movies: " + store.setting("sort", "Provider order"),
            "Decoder (audio): " + store.setting("decoder", "Software (FFmpeg audio)"),
            "Players per type: Live " + store.setting("player_live", "Internal")
                    + " · Movies " + store.setting("player_movie", "Internal")
                    + " · Series " + store.setting("player_series", "Internal"),
            "Resume prompt: " + (store.settingBool("resume_prompt", true) ? "On" : "Off"),
            "Home & layout: " + (store.settingBool("dashboard", false) ? "Dashboard" : "Lists")
                    + " · " + store.setting("layout", "List"),
            "Background: daily update " + (store.settingBool("daily_update", false) ? "On" : "Off")
                    + " · boot autostart " + (store.settingBool("boot_autostart", false) ? "On" : "Off"),
            "Speed test server",
            "Parental PIN: " + (store.hasPin() ? "set" : "not set"),
            "Unhide all categories",
            "Audio passthrough (AC3/DTS to TV/AVR): " + (store.settingBool("passthrough", false) ? "On" : "Off"),
            "Match screen refresh rate (AFR): " + (store.settingBool("afr", true) ? "On" : "Off"),
            "Tunneling (smoother 4K on some boxes): " + (store.settingBool("tunneling", false) ? "On" : "Off"),
            "Clear watch history",
            "Clear favourites",
            "About EgyMayorStreamMuse",
        };
        // Full-screen scrollable settings (dialog lists don't scroll
        // reliably with a TV remote).
        LinearLayout root = col();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button back = Ui.button(this, "← Back");
        back.setOnClickListener(v -> leaveSettings());
        bar.addView(back);
        TextView head = Ui.text(this, "Settings", 22, Ui.TXT, true);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.leftMargin = Ui.dp(this, 16); hlp.gravity = Gravity.CENTER_VERTICAL;
        bar.addView(head, hlp);
        TextView sver = Ui.text(this, "v" + versionName(), 12, Ui.FAINT, true);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.leftMargin = Ui.dp(this, 10); svlp.gravity = Gravity.CENTER_VERTICAL;
        bar.addView(sver, svlp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = Ui.dp(this, 16);
        root.addView(bar, blp);
        // Two-column grid: every setting visible on one screen, no scroll.
        android.widget.GridView list = new android.widget.GridView(this);
        list.setNumColumns(3);
        list.setBackgroundColor(Ui.BG);
        list.setHorizontalSpacing(Ui.dp(this, 12));
        list.setVerticalSpacing(Ui.dp(this, 10));
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(new ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_1, labels) {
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
                    card.setPadding(Ui.dp(getContext(), 14), Ui.dp(getContext(), 7),
                            Ui.dp(getContext(), 14), Ui.dp(getContext(), 7));
                    title = new TextView(getContext());
                    title.setTextColor(Ui.TXT); title.setTextSize(14);
                    title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    title.setSingleLine(true);
                    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    value = new TextView(getContext());
                    value.setTextColor(Ui.ACCENT); value.setTextSize(13);
                    value.setSingleLine(true);
                    value.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    card.addView(title); card.addView(value);
                }
                String label = getItem(pos);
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
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.setOnContextClickListener(v -> { handleBack(); return true; });
        setContentView(root);
        list.requestFocus();
        list.setOnItemClickListener((p, v, w, id) -> {
                    switch (w) {
                        case 0: new Updater(this).check(true); break;
                        case 1:
                            store.setSettingBool("auto_update",
                                    !store.settingBool("auto_update", true));
                            settingsDialog(); break;
                        case 2: pickSetting("Buffer size", "buffer",
                                new String[]{"Small (fast start)", "Auto", "Large (stable)"}); break;
                        case 3: pickSetting("Live stream format", "live_format",
                                new String[]{"HLS first", "TS first"}); break;
                        case 4: pickSetting("Preferred audio language", "audio_lang",
                                new String[]{"ar", "en", "fr", "tr", "hi", "ur"}); break;
                        case 5: pickSetting("Preferred subtitle language", "text_lang",
                                new String[]{"ar", "en", "fr", "tr", "hi", "ur", "off"}); break;
                        case 6: pickSetting("Default playback speed", "speed",
                                new String[]{"0.75", "1.0", "1.25", "1.5", "2.0"}); break;
                        case 7: pickSetting("Default aspect", "aspect",
                                new String[]{"Fit", "Fill"}); break;
                        case 8: pickSetting("Player name (User-Agent)", "ua",
                                new String[]{"EgyMayorStreamMuse", "ExoPlayer", "VLC", "Browser"}); break;
                        case 9: sortDialogFromSettings(); break;
                        case 10: pickSetting("Decoder (audio)", "decoder",
                                new String[]{"Software (FFmpeg audio)", "Hardware"}); break;
                        case 11: playersDialog(); break;
                        case 12:
                            store.setSettingBool("resume_prompt",
                                    !store.settingBool("resume_prompt", true));
                            settingsDialog(); break;
                        case 13: homeLayoutDialog(); break;
                        case 14: backgroundDialog(); break;
                        case 15: speedTestDialog(); break;
                        case 16: setPinDialog(); break;
                        case 17:
                            for (String hid : store.hiddenCats()) store.setCatHidden(hid, false);
                            refreshCats(); refreshItems();
                            Toast.makeText(this, "All categories visible", Toast.LENGTH_SHORT).show();
                            settingsDialog(); break;
                        case 18:
                            store.setSettingBool("passthrough", !store.settingBool("passthrough", false));
                            settingsDialog(); break;
                        case 19:
                            store.setSettingBool("afr", !store.settingBool("afr", true));
                            settingsDialog(); break;
                        case 20:
                            store.setSettingBool("tunneling", !store.settingBool("tunneling", false));
                            settingsDialog(); break;
                        case 21:
                            store.clearHistory();
                            Toast.makeText(this, "Watch history cleared", Toast.LENGTH_SHORT).show();
                            break;
                        case 22:
                            store.clearFavs(); refreshItems();
                            Toast.makeText(this, "Favourites cleared", Toast.LENGTH_SHORT).show();
                            break;
                        default:
                            new AlertDialog.Builder(this).setTitle("EgyMayorStreamMuse")
                                    .setMessage("Performance-first IPTV player.\n"
                                            + "Bring your own Xtream Codes or M3U playlist.\n"
                                            + "Accounts: " + store.accounts().size()
                                            + "\nCatalogue is stored in SQLite and paged (never fully in RAM).")
                                    .setPositiveButton("OK", null).show();
                    }
        });
    }

    private void sortDialogFromSettings() {
        new AlertDialog.Builder(this).setTitle("Sort")
                .setItems(SORTS, (d, w) -> {
                    store.setSetting("sort", SORTS[w]);
                    settingsDialog();
                }).show();
    }

    private void playersDialog() {
        String[] opts = {
            "Live player: " + store.setting("player_live", "Internal"),
            "Movies player: " + store.setting("player_movie", "Internal"),
            "Series player: " + store.setting("player_series", "Internal"),
            "Custom external player: " + store.setting("ext_player_label", "not chosen"),
        };
        String[] keys = {"player_live", "player_movie", "player_series"};
        new AlertDialog.Builder(this).setTitle("Players per content type")
                .setItems(opts, (d, w) -> {
                    if (w == 3) { pickCustomPlayer(this::settingsDialog); return; }
                    new AlertDialog.Builder(this).setTitle(opts[w])
                            .setItems(new String[]{"Internal", "VLC", "MX Player", "Custom"},
                                    (d2, w2) -> {
                                        String[] vals = {"Internal", "VLC", "MX Player", "Custom"};
                                        store.setSetting(keys[w], vals[w2]);
                                        if ("Custom".equals(vals[w2])
                                                && store.setting("ext_player_pkg", "").isEmpty())
                                            pickCustomPlayer(this::settingsDialog);
                                        else settingsDialog();
                                    }).show();
                }).show();
    }

    private void homeLayoutDialog() {
        String[] opts = {
            "Dashboard home: " + (store.settingBool("dashboard", false) ? "On" : "Off"),
            "Movies/Series layout: " + store.setting("layout", "List"),
            "Live channel preview: " + (store.settingBool("live_preview", true) ? "On" : "Off"),
        };
        new AlertDialog.Builder(this).setTitle("Home & layout")
                .setItems(opts, (d, w) -> {
                    if (w == 0) {
                        store.setSettingBool("dashboard",
                                !store.settingBool("dashboard", false));
                        settingsDialog();
                    } else if (w == 1) {
                        String next = "Grid".equals(store.setting("layout", "List"))
                                ? "List" : "Grid";
                        store.setSetting("layout", next);
                        store.setSetting("view_1", next);
                        store.setSetting("view_2", next);
                        settingsDialog();
                    } else {
                        store.setSettingBool("live_preview",
                                !store.settingBool("live_preview", true));
                        settingsDialog();
                    }
                }).show();
    }

    private void backgroundDialog() {
        String[] opts = {
            "Daily background list update: "
                    + (store.settingBool("daily_update", false) ? "On" : "Off"),
            "Start app on boot: "
                    + (store.settingBool("boot_autostart", false) ? "On" : "Off"),
        };
        new AlertDialog.Builder(this).setTitle("Background")
                .setItems(opts, (d, w) -> {
                    if (w == 0) {
                        boolean on = !store.settingBool("daily_update", false);
                        store.setSettingBool("daily_update", on);
                        Receivers.schedule(this, on);
                    } else {
                        store.setSettingBool("boot_autostart",
                                !store.settingBool("boot_autostart", false));
                    }
                    settingsDialog();
                }).show();
    }

    private void speedTestDialog() {
        if (acct == null) return;
        Toast.makeText(this, "Testing server speed…", Toast.LENGTH_SHORT).show();
        final Account a = acct;
        new Thread(() -> {
            String result = new Api(a).speedTest();
            ui.post(() -> new AlertDialog.Builder(this)
                    .setTitle("Speed test — " + a.name)
                    .setMessage(result)
                    .setPositiveButton("OK", (d, w) -> settingsDialog()).show());
        }, "speed-test").start();
    }

    private void pickSetting(String title, String key, String[] options) {
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(options, (d, w) -> {
                    store.setSetting(key, options[w]);
                    settingsDialog();
                }).show();
    }


    // ---------- Item menu: favourite / catch-up ----------
    private void itemMenu(Item it) {
        java.util.List<String> opts = new ArrayList<>();
        opts.add(store.favs.contains(it.key()) ? "Remove from favourites" : "★ Add to favourites");
        if (it.kind == 0 && it.archiveDays > 0) opts.add("Catch-up ⟲ " + it.archiveDays + " days");
        opts.add("Play in external player (VLC/MX)");
        new AlertDialog.Builder(this).setTitle(it.name)
                .setItems(opts.toArray(new String[0]), (d, w) -> {
                    String o = opts.get(w);
                    if (o.contains("favourites")) {
                        boolean now = store.toggleFav(it.key());
                        Toast.makeText(this, (now ? "★ Added: " : "Removed: ") + it.name,
                                Toast.LENGTH_SHORT).show();
                        refreshItems();
                    } else if (o.startsWith("Catch-up")) catchup(it);
                    else externalPlay(it);
                }).show();
    }

    private void externalPlay(Item it) {
        String choice = playerChoiceFor(it.kind);
        if ("Internal".equals(choice)) choice =
                store.setting("ext_player_pkg", "").isEmpty() ? "VLC" : "Custom";
        if (!launchExternal(it, choice)) {
            // Last resort: system chooser.
            String url = it.url != null && it.url.length() > 0 ? it.url
                    : new Api(accountFor(it)).streamUrl(it);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(android.net.Uri.parse(url), "video/*");
            i.putExtra("title", it.name);
            try { startActivity(Intent.createChooser(i, "Play with")); }
            catch (Exception e) {
                Toast.makeText(this, "No external player found (install VLC or MX Player)",
                        Toast.LENGTH_LONG).show();
            }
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
        for (int i = 0; i < apps.size(); i++)
            labels[i] = apps.get(i).loadLabel(getPackageManager()).toString();
        new AlertDialog.Builder(this).setTitle("Custom external player")
                .setItems(labels, (d, w) -> {
                    store.setSetting("ext_player_pkg", apps.get(w).activityInfo.packageName);
                    store.setSetting("ext_player_label", labels[w]);
                    Toast.makeText(this, "Custom player: " + labels[w],
                            Toast.LENGTH_SHORT).show();
                    if (after != null) after.run();
                }).show();
    }



    private void catchup(Item it) {
        String[] opts = new String[Math.min(it.archiveDays, 7) * 2];
        for (int i = 0; i < opts.length; i++) {
            long t = System.currentTimeMillis() - (i + 1) * 12L * 3600_000L;
            opts[i] = new java.text.SimpleDateFormat("EEE dd MMM HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(t));
        }
        new AlertDialog.Builder(this).setTitle(it.name + " — catch-up from")
                .setItems(opts, (d, w) -> {
                    long start = System.currentTimeMillis() - (w + 1) * 12L * 3600_000L;
                    String url = new Api(accountFor(it)).catchupUrl(it, start, 12 * 60);
                    playUrl(it, url);
                }).show();
    }

    private void playCatchup(Item it, Api.Prog p) {
        int mins = (int) Math.max(1, (p.end - p.start) / 60000);
        String url = new Api(accountFor(it)).catchupUrl(it, p.start, mins);
        playUrl(it, url);
    }

    private void playUrl(Item it, String url) {
        store.addHistory(it.key(), it.name, it.kind);
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", new ArrayList<>(java.util.Collections.singletonList(url)));
        i.putStringArrayListExtra("names", new ArrayList<>(java.util.Collections.singletonList(it.name)));
        i.putStringArrayListExtra("keys", new ArrayList<>(java.util.Collections.singletonList(it.key())));
        i.putExtra("start", 0);
        i.putExtra("live", false);
        startActivity(i);
    }

    // ---------- Parental PIN ----------
    private void lockCat(Cat c) {
        if (!store.hasPin()) {
            Toast.makeText(this, "Set a parental PIN in Settings first", Toast.LENGTH_LONG).show();
            return;
        }
        store.setSettingBool("lock_" + c.id, true);
        Toast.makeText(this, "Locked: " + c.name, Toast.LENGTH_SHORT).show();
    }

    private void askPin(Runnable ok) {
        android.widget.EditText in = Ui.field(this, "Enter PIN", true);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Parental PIN").setView(in)
                .setPositiveButton("Unlock", (d, w) -> {
                    if (store.checkPin(in.getText().toString())) ok.run();
                    else Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void setPinDialog() {
        android.widget.EditText in = Ui.field(this,
                store.hasPin() ? "New PIN (empty = remove)" : "Choose a PIN (4+ digits)", true);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Parental PIN").setView(in)
                .setPositiveButton("Save", (d, w) -> {
                    String pin = in.getText().toString().trim();
                    if (pin.isEmpty()) { store.setPin(null); Toast.makeText(this,
                            "PIN removed", Toast.LENGTH_SHORT).show(); }
                    else if (pin.length() < 4) Toast.makeText(this,
                            "PIN must be at least 4 digits", Toast.LENGTH_SHORT).show();
                    else { store.setPin(pin); Toast.makeText(this,
                            "PIN saved. Long-press a category to lock it.",
                            Toast.LENGTH_LONG).show(); }
                    settingsDialog();
                })
                .setNegativeButton("Cancel", (d, w) -> settingsDialog()).show();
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
