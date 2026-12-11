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
        root.addView(title); root.addView(sub);
        for (View v : new View[]{server, user, pass, m3u, go, status}) {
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
        new AlertDialog.Builder(this)
                .setTitle("Account").setMessage(info)
                .setPositiveButton("Check for updates", (d, w) -> new Updater(this).check(true))
                .setNeutralButton("Keep", null)
                .setNegativeButton("Remove account", (d, w) -> {
                    store.clearAccount(); acct = null; cat = null; showLogin();
                }).show();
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

    private LinearLayout col() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.pad(root, this, 24); // overscan-safe margin
        return root;
    }
}
