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
    private EditText search;
    private int tab; // 0 live 1 movies 2 series 3 favourites
    private List<Item> shown = new ArrayList<>();
    private List<Cat> shownCats = new ArrayList<>();
    private List<Cat> allCats = new ArrayList<>();
    private EditText catSearch;
    private String selCat = null;
    private long searchGen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        db = new Db(this);
        acct = store.account();
        allMode = "all".equals(store.activeId()) && store.accounts().size() > 1;
        if (acct == null) showLogin(); else showHome(true);
        new Updater(this).autoCheck(); // forced update check every launch
    }

    // ---------- Login ----------
    private void showLogin() {
        LinearLayout root = col();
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
            showHome(true);
        });
        Button imp = Ui.button(this, "Import accounts from file");
        imp.setOnClickListener(v -> importAccounts());
        card.addView(title); card.addView(sub);
        for (View v : new View[]{server, user, pass, m3u, go, imp, status}) {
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
        LinearLayout root = col();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabs = {"Live", "Movies", "Series", "★ Favourites", "↺ Continue"};
        tabBtns.clear();
        for (int i = 0; i < tabs.length; i++) {
            final int t = i;
            Button btn = Ui.button(this, tabs[i]);
            btn.setOnClickListener(v -> {
                tab = t; selCat = null; paintTabs(); refreshCats(); refreshItems();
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
        Button refresh = Ui.button(this, "⟳");
        refresh.setOnClickListener(v -> loadCatalogue(true));
        acctBtn = Ui.button(this, acctLabel());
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
        settings.setOnClickListener(v -> settingsDialog());
        bar.addView(refresh);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Ui.dp(this, 8); alp.rightMargin = Ui.dp(this, 8);
        bar.addView(acctBtn, alp);
        bar.addView(settings);
        root.addView(bar);

        // Row 2: prominent global search + status. Always visible.
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        search = Ui.field(this, "🔍  Search all channels, movies, series…", false);
        searchRow.addView(search, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clearSearch = Ui.button(this, "✕");
        clearSearch.setOnClickListener(v -> { search.setText(""); search.requestFocus(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 8);
        searchRow.addView(clearSearch, clp);
        status = Ui.text(this, "Loading…", 13, Ui.DIM, false);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
        slp.leftMargin = Ui.dp(this, 16);
        searchRow.addView(status, slp);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = Ui.dp(this, 12); srlp.bottomMargin = Ui.dp(this, 12);
        root.addView(searchRow, srlp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        catList = new ListView(this);
        itemList = new ListView(this);
        catList.setBackgroundColor(Ui.BG);
        itemList.setBackgroundColor(Ui.BG);
        for (ListView lv : new ListView[]{catList, itemList}) {
            lv.setDivider(null); lv.setDividerHeight(0);
            lv.setSelector(new android.graphics.drawable.ColorDrawable(0));
            lv.setVerticalScrollBarEnabled(false);
            lv.setClipToPadding(false);
        }
        catList.setPadding(0, 0, Ui.dp(this, 10), 0);
        LinearLayout catCol = new LinearLayout(this);
        catCol.setOrientation(LinearLayout.VERTICAL);
        catSearch = Ui.field(this, "Filter categories…", false);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cslp.rightMargin = Ui.dp(this, 10); cslp.bottomMargin = Ui.dp(this, 10);
        catCol.addView(catSearch, cslp);
        catCol.addView(catList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(catCol, new LinearLayout.LayoutParams(Ui.dp(this, 280),
                ViewGroup.LayoutParams.MATCH_PARENT));
        catSearch.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable e) { applyCatFilter(); }
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }
        });
        body.addView(itemList, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        for (ListView lv : new ListView[]{catList, itemList}) {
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
        catList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos == 0) { selCat = null; catList.invalidateViews(); refreshItems(); return; }
            Cat c = shownCats.get(pos - 1);
            if (store.settingBool("lock_" + c.id, false) && store.hasPin())
                askPin(() -> { selCat = c.id; catList.invalidateViews(); refreshItems(); });
            else { selCat = c.id; catList.invalidateViews(); refreshItems(); }
        });
        itemList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                Posters.paused = st != SCROLL_STATE_IDLE;
                if (!Posters.paused) itemList.invalidateViews();
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 50) loadNextPage();
                if (first < 20 && baseOffset > 0) loadPrevPage();
            }
        });
        itemList.setOnItemClickListener((p, v, pos, id) -> open(shown.get(pos), baseOffset + pos));
        itemList.setOnItemLongClickListener((p, v, pos, id) -> {
            itemMenu(shown.get(pos));
            return true;
        });
        catList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos > 0) catMenu(shownCats.get(pos - 1));
            return true;
        });
        itemList.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                // EPG removed by design: lean and fast.
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable s) {
                final long gen = ++searchGen;
                final String q = s.toString().trim();
                ui.postDelayed(() -> { if (gen == searchGen) doSearch(q); }, 150);
            }
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
        });
        if (load) loadCatalogue(); else { refreshCats(); refreshItems(); }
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
        String info = acct.isM3u() ? "M3U playlist" :
                acct.base() + "\nUser: " + acct.user
                + (!expiry.isEmpty() ? "\nExpires: " + expiry : "")
                + (!connections.isEmpty() ? "\nConnections: " + connections : "");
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
        String[] labels = new String[list.size() + 4];
        labels[0] = (allMode ? "● " : "") + "All accounts combined (" + list.size() + ")";
        for (int i = 0; i < list.size(); i++) {
            Account a = list.get(i);
            labels[i + 1] = (!allMode && acct != null && a.id.equals(acct.id) ? "● " : "")
                    + a.name + "  ·  " + (a.isM3u() ? "M3U" : a.server);
        }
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

    private volatile int loadGen;
    // Separate generation for UI list queries: a background refresh
    // starting/finishing must never drop a pending categories/items
    // update (that was the empty-list-on-account-switch bug).
    private volatile int uiGen;
    private boolean preserveNextBind; // background publish: keep scroll
    private static final long REFRESH_TTL_MS = 6L * 60 * 60 * 1000;

    /** Account changed: clear filters, show DB lists NOW, refresh if stale. */
    private void onAccountSwitched() {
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
     * TTL-aware: accounts refreshed <6h ago are NOT re-downloaded.
     * Lists come from SQLite instantly; only stale/new accounts (or a
     * manual ⟳ force) hit the network, in background, staged.
     */
    private void loadCatalogue(boolean force) {
        final int gen = ++loadGen;
        final long t0 = System.nanoTime();
        final List<Account> targets = allMode
                ? store.accounts() : java.util.Collections.singletonList(acct);
        final List<String> ids = targetIds();
        if (targets.isEmpty() || targets.get(0) == null) return;
        status.setText("Loading lists…");
        new Thread(() -> {
            long now = System.currentTimeMillis();
            List<Account> stale = new ArrayList<>();
            long oldestFresh = Long.MAX_VALUE;
            for (Account a : targets) {
                long updated = db.lastRefresh(a.id);
                boolean fresh = !force && updated > 0
                        && now - updated < REFRESH_TTL_MS && db.hasData(a.id);
                if (fresh) oldestFresh = Math.min(oldestFresh, updated);
                else stale.add(a);
            }
            if (gen != loadGen) return;
            if (stale.isEmpty()) {
                publish(gen, t0, ids, targets.size(),
                        "Lists ready · updated " + ageText(oldestFresh)
                                + " · press ⟳ to refresh");
                return;
            }
            if (db.hasData(ids))
                publish(gen, t0, ids, targets.size(), "refreshing…");
            else ui.post(() -> { if (gen == loadGen)
                    status.setText("Loading live channels…"); });
            java.util.List<String> errors =
                    java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            Math.min(3, Math.max(1, stale.size())));
            java.util.concurrent.CountDownLatch done =
                    new java.util.concurrent.CountDownLatch(stale.size());
            long[] lastPublish = {0};
            for (Account a : stale) {
                pool.submit(() -> {
                    try {
                        boolean ok;
                        if (a.isM3u()) {
                            ok = loadM3uStaged(a, gen, t0, ids, targets.size(),
                                    lastPublish);
                        } else {
                            ok = true;
                            for (int kind = 0; kind < 3; kind++) {
                                // Superseded by a newer switch/refresh:
                                // stop downloading instead of contending
                                // with the lists the user is looking at.
                                if (gen != loadGen) { ok = false; break; }
                                Db.Writer w = db.new Writer(a.id, kind);
                                try {
                                    new Api(a).loadStage(kind, w);
                                    w.commit();
                                } catch (Exception e) {
                                    w.rollback();
                                    ok = false;
                                    errors.add(a.name + " " + STAGE_NAMES[kind]
                                            + ": " + friendly(e));
                                    if (kind == 0) break;
                                    continue;
                                }
                                if (gen == loadGen) {
                                    long tnow = System.currentTimeMillis();
                                    if (kind == 0 || tnow - lastPublish[0] > 500) {
                                        lastPublish[0] = tnow;
                                        publish(gen, t0, ids, targets.size(),
                                                a.name + ": " + STAGE_NAMES[kind]
                                                        + " ready" + (kind < 2
                                                        ? " · loading "
                                                        + STAGE_NAMES[kind + 1] + "…"
                                                        : ""));
                                    }
                                }
                            }
                        }
                        if (ok) db.markRefreshed(a.id);
                    } finally { done.countDown(); }
                    return null;
                });
            }
            try { done.await(); } catch (InterruptedException ignored) { }
            pool.shutdown();
            if (gen != loadGen) return;
            if (!db.hasData(ids) && !errors.isEmpty())
                ui.post(() -> status.setText("Could not load: " + String.join("; ", errors)
                        + "  Press ⟳ to retry, or switch account."));
            else publish(gen, t0, ids, targets.size(),
                    errors.isEmpty() ? "Lists ready · updated just now"
                            : "failed: " + String.join("; ", errors));
        }, "catalogue").start();
    }

    /** M3U: one interleaved file, chunk-committed so rows show early. */
    private boolean loadM3uStaged(Account a, int gen, long t0, List<String> ids,
                               int total, long[] lastPublish) {
        Db.Writer w = db.new Writer(a.id, -1);
        try {
            final int[] seen = {0};
            new Api(a).loadM3uInto(new Api.Sink() {
                @Override public void cat(int kind, Cat c) { w.cat(kind, c); }
                @Override public void item(Item it) {
                    w.item(it);
                    if (++seen[0] % 5000 == 0) {
                        long now = System.currentTimeMillis();
                        if (gen == loadGen && now - lastPublish[0] > 700) {
                            lastPublish[0] = now;
                            publish(gen, t0, ids, total,
                                    a.name + ": loading " + seen[0] + "…");
                        }
                    }
                }
                @Override public void meta(String e, String c) { w.meta(e, c); }
            });
            w.commit();
            if (gen == loadGen)
                publish(gen, t0, ids, total, a.name + ": ready");
            return true;
        } catch (Exception e) {
            w.rollback();
            if (gen == loadGen)
                publish(gen, t0, ids, total, a.name + " failed: " + friendly(e));
            return false;
        }
    }

    private void publish(int gen, long t0, List<String> ids, int total, String note) {
        long[] t = db.totals(ids);
        String[] meta = ids.isEmpty() ? new String[]{"", ""} : db.meta(ids.get(0));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        ui.post(() -> {
            if (gen != loadGen) return;
            expiry = meta[0]; connections = meta[1];
            status.setText(t[0] + " live · " + t[1] + " movies · " + t[2]
                    + " series · " + ms + " ms"
                    + (allMode ? " · " + total + " servers" : "")
                    + (!expiry.isEmpty() ? " · expires " + expiry : "")
                    + (note.isEmpty() ? "" : " · " + note));
            preserveNextBind = true; // background update: never blank/jump
            refreshCats(); refreshItems();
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
            List<Cat> cats = t < 3 ? db.cats(ids, t, allMode, acctNameMap())
                    : new ArrayList<>();
            long total = 0;
            for (Cat c : cats) total += c.count;
            final long catTotalFinal = total;
            ui.post(() -> {
                if (gen != uiGen || t != tab) return;
                catTotal = catTotalFinal;
                java.util.Set<String> hidden = store.hiddenCats();
                allCats = new ArrayList<>();
                for (Cat c : cats) if (!hidden.contains(c.id)) allCats.add(c);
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
        if (catList != null) catList.setAdapter(catAdapter());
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
            for (String tok : SearchIndex.tokenize(searchQ)) {
                w.append(" AND nameNorm LIKE ?");
                args.add("%" + tok + "%");
            }
        } else if (tab < 3) {
            w.append(" AND kind=?"); args.add(String.valueOf(tab));
            if (selCat != null && ids.contains(selCat.substring(0, Math.max(0, selCat.indexOf('|'))))) {
                int bar = selCat.indexOf('|');
                w.append(" AND acctId=? AND cat=?");
                args.add(selCat.substring(0, bar));
                args.add(selCat.substring(bar + 1));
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
        if ("A–Z".equals(store.setting("sort", "Provider order")) && tab < 3
                && (searchQ == null || searchQ.isEmpty()))
            q.order = "nameNorm";
        return q;
    }

    private void refreshItems() {
        if (tab >= 3 && search.getText().toString().trim().isEmpty()) {
            refreshKeyItems();
            return;
        }
        query = buildQuery(search.getText().toString().trim());
        loadFirstPage();
    }

    private void loadFirstPage() {
        final Db.Query q = query;
        final int gen = uiGen;
        new Thread(() -> {
            long total = db.count(q);
            List<Item> page = db.page(q, 0, PAGE);
            ui.post(() -> {
                if (gen != uiGen || q != query) return;
                shown = page; totalShown = total; baseOffset = 0;
                bindItems();
            });
        }, "page").start();
    }

    private void loadNextPage() {
        if (loadingPage || query == null || baseOffset + shown.size() >= totalShown) return;
        loadingPage = true;
        final Db.Query q = query;
        final int offset = baseOffset + shown.size();
        new Thread(() -> {
            List<Item> page = db.page(q, offset, PAGE);
            ui.post(() -> {
                loadingPage = false;
                if (q != query) return;
                shown.addAll(page);
                // Sliding window: never hold more than 600 rows.
                if (shown.size() > 600) {
                    int drop = shown.size() - 400;
                    int sel = itemList.getFirstVisiblePosition();
                    shown.subList(0, drop).clear();
                    baseOffset += drop;
                    if (itemList.getAdapter() instanceof ArrayAdapter)
                        ((ArrayAdapter<?>) itemList.getAdapter()).notifyDataSetChanged();
                    itemList.setSelection(Math.max(0, sel - drop));
                    return;
                }
                if (itemList.getAdapter() instanceof ArrayAdapter)
                    ((ArrayAdapter<?>) itemList.getAdapter()).notifyDataSetChanged();
            });
        }, "page-next").start();
    }

    private void loadPrevPage() {
        if (loadingPage || query == null || baseOffset == 0) return;
        loadingPage = true;
        final Db.Query q = query;
        final int offset = Math.max(0, baseOffset - PAGE);
        new Thread(() -> {
            List<Item> page = db.page(q, offset, baseOffset - offset);
            ui.post(() -> {
                loadingPage = false;
                if (q != query) return;
                int added = page.size();
                shown.addAll(0, page);
                baseOffset = offset;
                if (shown.size() > 600) shown.subList(400, shown.size()).clear();
                if (itemList.getAdapter() instanceof ArrayAdapter)
                    ((ArrayAdapter<?>) itemList.getAdapter()).notifyDataSetChanged();
                itemList.setSelection(added);
            });
        }, "page-prev").start();
    }

    /** Favourites (key set) and Continue (history order, <=200). */
    private void refreshKeyItems() {
        query = null;
        final int t = tab;
        new Thread(() -> {
            List<Item> out = new ArrayList<>();
            if (t == 3) {
                for (String k : store.favs) {
                    Item it = itemForKey(k);
                    if (it != null) out.add(it);
                    if (out.size() >= 1000) break;
                }
                out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
            } else {
                for (Store.Hist h : store.history()) {
                    Item it = itemForKey(h.key);
                    if (it != null) out.add(it);
                }
            }
            ui.post(() -> {
                if (t != tab) return;
                shown = out; totalShown = out.size(); baseOffset = 0;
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
        query = buildQuery(q);
        final Db.Query qq = query;
        new Thread(() -> {
            List<Item> page = db.page(qq, 0, 500);
            long total = db.count(qq);
            ui.post(() -> {
                if (qq != query) return;
                shown = page; totalShown = Math.min(total, 500); baseOffset = 0;
                bindItems();
                status.setText(total + " result(s) for “" + q + "”");
            });
        }, "search").start();
    }

    private void bindItems() {
        boolean preserve = preserveNextBind;
        preserveNextBind = false;
        int first = preserve ? itemList.getFirstVisiblePosition() : 0;
        int sel = preserve ? itemList.getSelectedItemPosition() : 0;
        int catFirst = preserve ? catList.getFirstVisiblePosition() : 0;
        itemList.setAdapter(itemAdapter());
        if (preserve) {
            if (first > 0) itemList.setSelectionFromTop(first, 0);
            else if (sel > 0) itemList.setSelection(sel);
            if (catFirst > 0) catList.setSelectionFromTop(catFirst, 0);
        }
    }

    private String metaFor(Item it) {
        StringBuilder m = new StringBuilder();
        if (it.rating > 0) m.append("★ ").append(String.format(java.util.Locale.US, "%.1f", it.rating));
        if (it.archiveDays > 0) {
            if (m.length() > 0) m.append("   ");
            m.append("⟲ ").append(it.archiveDays).append("d catch-up");
        }
        if (tab >= 3 || !search.getText().toString().isEmpty()) {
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
        String kind = tab >= 3 || !search.getText().toString().isEmpty()
                ? (it.kind == 0 ? "  · live" : it.kind == 1 ? "  · movie" : "  · series") : "";
        String extra = (it.archiveDays > 0 ? "  ⟲" + it.archiveDays + "d" : "")
                + (it.rating > 0 ? "  ★" + String.format(java.util.Locale.US, "%.1f", it.rating) : "");
        return mark + it.name + done + extra + kind
                + (allMode ? "  · " + accountName(it.acctId) : "");
    }


    private ArrayAdapter<Cat> catAdapter() {
        // Row 0 is synthetic "All"; shownCats follow.
        List<Cat> rows = new ArrayList<>();
        Cat all = new Cat(); all.id = null; all.name = "All"; all.count = (int) Math.min(catTotal, Integer.MAX_VALUE);
        rows.add(all); rows.addAll(shownCats);
        return new ArrayAdapter<Cat>(this, android.R.layout.simple_list_item_1, rows) {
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
                boolean selected = c.id == null ? selCat == null : c.id.equals(selCat);
                name.setText(c.name);
                name.setTextColor(selected ? Ui.TXT : Ui.DIM);
                name.setTypeface(selected ? android.graphics.Typeface.DEFAULT_BOLD
                        : android.graphics.Typeface.DEFAULT);
                count.setText(String.valueOf(c.count));
                row.setBackground(Ui.catBg(getContext(), selected));
                row.setOnContextClickListener(v -> {
                    if (c.id != null) catMenu(c);
                    return true;
                });
                return row;
            }
        };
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
        return new ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, shown) {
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
                // Mouse right-click + ⋮ affordance = long-press menu.
                row.setOnContextClickListener(v -> { itemMenu(it); return true; });
                row.getChildAt(3).setOnClickListener(v -> itemMenu(it));
                return row;
            }
        };
    }

    private void open(Item it, int pos) {
        if (it.kind == 2) { openSeries(it); return; }
        // Zap siblings: a window around the tapped item from the DB,
        // never the whole list.
        if (query != null) {
            final Db.Query q = query;
            final int from = Math.max(0, pos - 100);
            new Thread(() -> {
                List<Item> sib = db.page(q, from, 300);
                ui.post(() -> play(it, sib));
            }, "siblings").start();
        } else play(it, shown);
    }

    private void openSeries(Item series) {
        status.setText("Loading episodes…");
        new Thread(() -> {
            try {
                Account a = accountFor(series);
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
                ui.post(() -> status.setText("Episodes failed: " + friendly(e)));
            }
        }, "episodes").start();
    }

    private void play(Item it, List<Item> siblings) {
        store.addHistory(it.key(), it.name, it.kind);
        ArrayList<String> urls = new ArrayList<>(), names = new ArrayList<>(), keys = new ArrayList<>();
        int start = 0;
        for (Item s : siblings) {
            if (s.kind == 2) continue;
            if (s.key().equals(it.key())) start = urls.size();
            urls.add(s.url != null && s.url.length() > 0 ? s.url : new Api(accountFor(s)).streamUrl(s)); names.add(s.name); keys.add(s.key());
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("urls", urls);
        i.putStringArrayListExtra("names", names);
        i.putStringArrayListExtra("keys", keys);
        i.putExtra("start", start);
        i.putExtra("live", it.kind == 0);
        startActivity(i);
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
                        acct = store.account();
                        Toast.makeText(this, "Imported " + saved.size() + " accounts",
                                Toast.LENGTH_SHORT).show();
                        showHome(true);
                    } else useImported(saved.get(w - 1));
                }).show();
    }

    private void useImported(Account a) {
        allMode = false;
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
        back.setOnClickListener(v -> showHome(false));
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
        list.setNumColumns(2);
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
                    card.setPadding(Ui.dp(getContext(), 18), Ui.dp(getContext(), 9),
                            Ui.dp(getContext(), 18), Ui.dp(getContext(), 9));
                    title = new TextView(getContext());
                    title.setTextColor(Ui.TXT); title.setTextSize(15);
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
                        case 9: pickSetting("Sort", "sort",
                                new String[]{"Provider order", "A–Z"}); break;
                        case 10: setPinDialog(); break;
                        case 11:
                            for (String hid : store.hiddenCats()) store.setCatHidden(hid, false);
                            refreshCats(); refreshItems();
                            Toast.makeText(this, "All categories visible", Toast.LENGTH_SHORT).show();
                            settingsDialog(); break;
                        case 12:
                            store.setSettingBool("passthrough", !store.settingBool("passthrough", false));
                            settingsDialog(); break;
                        case 13:
                            store.setSettingBool("afr", !store.settingBool("afr", true));
                            settingsDialog(); break;
                        case 14:
                            store.setSettingBool("tunneling", !store.settingBool("tunneling", false));
                            settingsDialog(); break;
                        case 15:
                            store.clearHistory();
                            Toast.makeText(this, "Watch history cleared", Toast.LENGTH_SHORT).show();
                            break;
                        case 16:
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
        String url = it.url != null && it.url.length() > 0 ? it.url
                : new Api(accountFor(it)).streamUrl(it);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(android.net.Uri.parse(url), "video/*");
        try { startActivity(i); }
        catch (Exception e) {
            Toast.makeText(this, "No external player found (install VLC or MX Player)",
                    Toast.LENGTH_LONG).show();
        }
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
