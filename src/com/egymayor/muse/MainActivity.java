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
    private Catalogue cat;
    private SearchIndex index;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView status;
    private ListView catList, itemList;
    private EditText search;
    private int tab; // 0 live 1 movies 2 series 3 favourites
    private List<Item> shown = new ArrayList<>();
    private List<Cat> shownCats = new ArrayList<>();
    private String selCat = null;
    private long searchGen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        acct = store.account();
        if (acct == null) showLogin(); else showHome(true);
        new Updater(this).autoCheck();
    }

    // ---------- Login ----------
    private void showLogin() {
        LinearLayout root = col();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = Ui.text(this, "EgyMayorStreamMuse", 30, Ui.TXT, true);
        TextView sub = Ui.text(this, "Your playlist. Your box. Nothing else.", 15, Ui.DIM, false);
        EditText server = Ui.field(this, "Server  e.g. host:8080", false);
        EditText user = Ui.field(this, "Username", false);
        EditText pass = Ui.field(this, "Password", true);
        EditText m3u = Ui.field(this, "…or M3U playlist URL", false);
        status = Ui.text(this, "", 15, Ui.ERR, false);
        Button go = Ui.button(this, "Connect");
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
            acct = a;
            store.saveAccount(a);
            showHome(true);
        });
        Button imp = Ui.button(this, "Import accounts from file");
        imp.setOnClickListener(v -> importAccounts());
        root.addView(title); root.addView(sub);
        for (View v : new View[]{server, user, pass, m3u, go, imp, status}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Math.min(Ui.dp(this, 560), getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 14);
            root.addView(v, lp);
        }
        setContentView(root);
        server.requestFocus();
    }

    // ---------- Home ----------
    private void showHome(boolean load) {
        LinearLayout root = col();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabs = {"Live", "Movies", "Series", "★ Favourites"};
        for (int i = 0; i < tabs.length; i++) {
            final int t = i;
            Button btn = Ui.button(this, tabs[i]);
            btn.setOnClickListener(v -> { tab = t; selCat = null; refreshCats(); refreshItems(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 10);
            bar.addView(btn, lp);
        }
        search = Ui.field(this, "Search everything…", false);
        bar.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button refresh = Ui.button(this, "⟳");
        refresh.setOnClickListener(v -> loadCatalogue());
        Button account = Ui.button(this, "Account");
        account.setOnClickListener(v -> accountDialog());
        bar.addView(refresh); bar.addView(account);
        root.addView(bar);

        status = Ui.text(this, "Loading…", 14, Ui.DIM, false);
        root.addView(status);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        catList = new ListView(this);
        itemList = new ListView(this);
        catList.setBackgroundColor(Ui.SURF);
        itemList.setBackgroundColor(Ui.BG);
        body.addView(catList, new LinearLayout.LayoutParams(Ui.dp(this, 300),
                ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(itemList, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        catList.setOnItemClickListener((p, v, pos, id) -> {
            selCat = pos == 0 ? null : shownCats.get(pos - 1).id;
            refreshItems();
        });
        itemList.setOnItemClickListener((p, v, pos, id) -> open(shown.get(pos)));
        itemList.setOnItemLongClickListener((p, v, pos, id) -> {
            Item it = shown.get(pos);
            boolean now = store.toggleFav(it.key());
            Toast.makeText(this, (now ? "★ Added: " : "Removed: ") + it.name, Toast.LENGTH_SHORT).show();
            refreshItems();
            return true;
        });
        itemList.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos >= 0 && pos < shown.size()) maybeEpg(shown.get(pos));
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

    private void accountDialog() {
        String info = acct.isM3u() ? "M3U playlist" :
                acct.base() + "\nUser: " + acct.user
                + (cat != null && !cat.expiry.isEmpty() ? "\nExpires: " + cat.expiry : "")
                + (cat != null && !cat.connections.isEmpty() ? "\nConnections: " + cat.connections : "");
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
                    else { store.clearAccount(); acct = null; cat = null; showLogin(); }
                })
                .setNegativeButton("Keep", null).show();
    }

    private void loadCatalogue() {
        status.setText("Loading catalogue…");
        final long t0 = System.nanoTime();
        new Thread(() -> {
            try {
                Catalogue c = new Api(acct).load();
                List<Item> all = new ArrayList<>(c.live.size() + c.vod.size() + c.series.size());
                all.addAll(c.live); all.addAll(c.vod); all.addAll(c.series);
                SearchIndex idx = new SearchIndex(all);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                ui.post(() -> {
                    cat = c; index = idx;
                    status.setText(c.live.size() + " live · " + c.vod.size() + " movies · "
                            + c.series.size() + " series · loaded in " + ms + " ms"
                            + (c.expiry.isEmpty() ? "" : " · expires " + c.expiry));
                    refreshCats(); refreshItems();
                    itemList.requestFocus();
                });
            } catch (Exception e) {
                ui.post(() -> status.setText("Could not load: " + friendly(e)
                        + "  Press ⟳ to retry, or Account to change login."));
            }
        }, "catalogue").start();
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        if (m.contains("Unable to resolve host")) return "Cannot find the server. Check the address and your internet.";
        if (m.contains("timed out")) return "The server took too long to answer.";
        return m;
    }

    private List<Item> tabItems() {
        if (cat == null) return new ArrayList<>();
        switch (tab) {
            case 0: return cat.live;
            case 1: return cat.vod;
            case 2: return cat.series;
            default:
                List<Item> out = new ArrayList<>();
                for (List<Item> src : new List[]{cat.live, cat.vod, cat.series})
                    for (Item it : src) if (store.favs.contains(it.key())) out.add(it);
                return out;
        }
    }

    private void refreshCats() {
        shownCats = cat == null ? new ArrayList<>() :
                tab == 0 ? cat.liveCats : tab == 1 ? cat.vodCats : tab == 2 ? cat.serCats : new ArrayList<>();
        List<String> labels = new ArrayList<>();
        labels.add("All (" + tabItems().size() + ")");
        for (Cat c : shownCats) labels.add(c.name + " (" + c.count + ")");
        catList.setAdapter(rowAdapter(labels));
    }

    private void refreshItems() {
        List<Item> src = tabItems();
        shown = new ArrayList<>();
        for (Item it : src) if (selCat == null || selCat.equals(it.cat)) shown.add(it);
        bindItems();
    }

    private void doSearch(String q) {
        if (q.isEmpty() || index == null) { refreshItems(); return; }
        shown = index.query(q, 500);
        bindItems();
        status.setText(shown.size() + " result(s) for “" + q + "”");
    }

    private void bindItems() {
        List<String> labels = new ArrayList<>(shown.size());
        for (Item it : shown) {
            String mark = store.favs.contains(it.key()) ? "★ " : "";
            String done = store.watched.contains(it.key()) ? " ✓" : "";
            String kind = tab == 3 || !search.getText().toString().isEmpty()
                    ? (it.kind == 0 ? "  · live" : it.kind == 1 ? "  · movie" : "  · series") : "";
            labels.add(mark + it.name + done + kind);
        }
        itemList.setAdapter(rowAdapter(labels));
    }

    private ArrayAdapter<String> rowAdapter(List<String> labels) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                t.setTextColor(Ui.TXT); t.setTextSize(17);
                t.setPadding(Ui.dp(getContext(), 16), Ui.dp(getContext(), 12),
                        Ui.dp(getContext(), 16), Ui.dp(getContext(), 12));
                t.setBackground(Ui.focusBg(getContext()));
                return t;
            }
        };
    }

    private void maybeEpg(Item it) {
        if (it.kind != 0 || acct.isM3u()) return;
        new Thread(() -> {
            String epg = new Api(acct).shortEpg(it.id);
            if (!epg.isEmpty()) ui.post(() -> status.setText(it.name + " — " + epg));
        }, "epg").start();
    }

    private void open(Item it) {
        if (it.kind == 2) { openSeries(it); return; }
        play(it, shown);
    }

    private void openSeries(Item series) {
        status.setText("Loading episodes…");
        new Thread(() -> {
            try {
                List<Item> eps = new Api(acct).episodes(series.id);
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
        Api api = new Api(acct);
        ArrayList<String> urls = new ArrayList<>(), names = new ArrayList<>(), keys = new ArrayList<>();
        int start = 0;
        for (Item s : siblings) {
            if (s.kind == 2) continue;
            if (s == it) start = urls.size();
            urls.add(api.streamUrl(s)); names.add(s.name); keys.add(s.key());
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
                    JSONObject o = new JSONObject();
                    o.put("name", acct.name); o.put("server", acct.server);
                    o.put("user", acct.user); o.put("pass", acct.pass); o.put("m3u", acct.m3u);
                    arr.put(o); root.put("accounts", arr);
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        os.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                    }
                    ui.post(() -> Toast.makeText(this, "Exported 1 account. "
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
                        if (cat != null) { refreshCats(); refreshItems(); }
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
        if (list.size() == 1) { useImported(list.get(0)); return; }
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++)
            labels[i] = list.get(i).name + "  ·  " + (list.get(i).isM3u() ? "M3U" : list.get(i).server);
        new AlertDialog.Builder(this).setTitle("Import which account?")
                .setItems(labels, (d, w) -> useImported(list.get(w))).show();
    }

    private void useImported(Account a) {
        acct = a;
        store.saveAccount(a);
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
        if (cat != null) {
            for (List<Item> src : new List[]{cat.live, cat.vod, cat.series})
                for (Item it : src) if (it.key().equals(key)) return it.name;
        }
        return "";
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
        int i = key.indexOf(':');
        try { return i > 0 ? Integer.parseInt(key.substring(0, i)) : 0; }
        catch (Exception e) { return 0; }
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

    private LinearLayout col() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.pad(root, this, 24); // overscan-safe margin
        return root;
    }
}
