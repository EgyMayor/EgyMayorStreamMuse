package com.egymayor.muse;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import java.util.ArrayList;
import java.util.List;

/**
 * SQLite catalogue store. The catalogue NEVER lives in RAM: rows are
 * streamed from the network into the DB per account (one transaction),
 * and the UI only ever holds one page (<=200 items) at a time.
 */
final class Db extends SQLiteOpenHelper {
    /** Serializes all catalogue writes (short transactions only). */
    static final Object WRITE_LOCK = new Object();
    private static final String ITEM_COLS =
            "acctId,kind,id,name,img,cat,ext,url,archive,rating,nameNorm,seq";
    private static final String CAT_COLS = "acctId,kind,id,name,count,seq,parent";

    Db(Context ctx) { super(ctx, "catalogue.db", null, 1); }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.enableWriteAheadLogging();
        // Bulk-import friendly, still crash-safe with WAL.
        pragma(db, "PRAGMA synchronous=NORMAL");
        pragma(db, "PRAGMA temp_store=MEMORY");
        pragma(db, "PRAGMA cache_size=-8000"); // ~8 MB page cache
        pragma(db, "PRAGMA mmap_size=67108864");
        pragma(db, "PRAGMA busy_timeout=30000");
    }

    private static void pragma(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) { c.moveToFirst(); }
        catch (Exception ignored) { }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE items(acctId TEXT,kind INT,id TEXT,name TEXT,"
                + "img TEXT,cat TEXT,ext TEXT,url TEXT,archive INT,rating REAL,"
                + "nameNorm TEXT,seq INT)");
        db.execSQL("CREATE TABLE cats(acctId TEXT,kind INT,id TEXT,name TEXT,count INT,seq INT,parent TEXT)");
        db.execSQL("CREATE TABLE meta(acctId TEXT PRIMARY KEY,expiry TEXT,"
                + "connections TEXT,updatedAt INT DEFAULT 0)");
        createIndexes(db);
        createStaging(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { }

    private static void createIndexes(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_kind_cat ON items(kind,cat)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_acct ON items(acctId)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_norm ON items(nameNorm)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_key ON items(acctId,kind,id)");
        // Composite indexes for the hot UI queries: page/count by
        // account+kind(+cat) in provider order, totals by account+kind.
        // Without these every page query sorted/scanned 10k-100k rows.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_acct_kind_seq"
                + " ON items(acctId,kind,seq)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_acct_kind_cat_seq"
                + " ON items(acctId,kind,cat,seq)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_acct_seq"
                + " ON items(acctId,seq)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cats ON cats(acctId,kind,seq)");
    }

    @Override public void onOpen(SQLiteDatabase db) {
        // Migrate pre-0.9.2 databases (runs once, on a background thread:
        // first DB touch is never on the main thread any more).
        createIndexes(db);
        boolean hasUpdatedAt = false;
        try (Cursor c = db.rawQuery("PRAGMA table_info(meta)", null)) {
            while (c.moveToNext())
                if ("updatedAt".equals(c.getString(1))) hasUpdatedAt = true;
        }
        if (!hasUpdatedAt) {
            // Default 0 = never refreshed. (0.9.2 stamped every account
            // "fresh" here even if only some servers had ever loaded,
            // so the rest were skipped for 6h at a time.)
            db.execSQL("ALTER TABLE meta ADD COLUMN updatedAt INT DEFAULT 0");
        }
        // One-time 0.9.5 fix: invalidate freshness stamps written by
        // the old migration so every account refreshes once, in
        // background, and only earns a stamp by fully succeeding.
        db.execSQL("CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY,v TEXT)");
        boolean ttlFixed = false;
        try (Cursor c = db.rawQuery(
                "SELECT v FROM kv WHERE k='ttl_fix_095'", null)) {
            ttlFixed = c.moveToFirst();
        }
        if (!ttlFixed) {
            db.execSQL("UPDATE meta SET updatedAt=0");
            db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                    + " VALUES('ttl_fix_095','1')");
        }
        // One-time poster fix: rows imported by older builds may
        // hold empty/relative img (empty field overwrote the real
        // poster URL; backdrop_path arrays were skipped). Invalidate
        // freshness once so every account re-imports in the
        // background with the fixed parser; cached lists keep
        // showing instantly meanwhile.
        boolean posterFixed = false;
        try (Cursor c = db.rawQuery(
                "SELECT v FROM kv WHERE k='poster_fix_097'", null)) {
            posterFixed = c.moveToFirst();
        }
        if (!posterFixed) {
            db.execSQL("UPDATE meta SET updatedAt=0");
            db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                    + " VALUES('poster_fix_097','1')");
        }
        // Sub-categories migration: parent column on cats + staging.
        for (String tbl : new String[]{"cats", "cats_stage"}) {
            boolean hasParent = false;
            try (Cursor c = db.rawQuery("PRAGMA table_info(" + tbl + ")", null)) {
                while (c.moveToNext())
                    if ("parent".equals(c.getString(1))) hasParent = true;
            } catch (Exception ignored) { }
            if (!hasParent) {
                try { db.execSQL("ALTER TABLE " + tbl + " ADD COLUMN parent TEXT"); }
                catch (Exception ignored) { }
            }
        }
        createStaging(db);
        // Poster column must exist whatever vintage the DB is; if it
        // had to be ALTERed in it sits at the END of the table, which
        // is why every insert below names its columns explicitly
        // (positional INSERT..SELECT * would silently shift img into
        // the wrong column on such a database).
        for (String tbl : new String[]{"items", "items_stage"}) {
            boolean hasImg = false;
            try (Cursor c = db.rawQuery("PRAGMA table_info(" + tbl + ")", null)) {
                while (c.moveToNext())
                    if ("img".equals(c.getString(1))) hasImg = true;
            } catch (Exception ignored) { }
            if (!hasImg) {
                try { db.execSQL("ALTER TABLE " + tbl + " ADD COLUMN img TEXT"); }
                catch (Exception ignored) { }
            }
        }
    }

    private static void createStaging(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS items_stage(acctId TEXT,kind INT,id TEXT,"
                + "name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,archive INT,"
                + "rating REAL,nameNorm TEXT,seq INT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS cats_stage(acctId TEXT,kind INT,id TEXT,"
                + "name TEXT,count INT,seq INT,parent TEXT)");
    }

    static String norm(String name) {
        return String.join(" ", SearchIndex.tokenize(name));
    }

    /**
     * Streaming writer for ONE stage (kind 0/1/2, or -1 = whole M3U
     * file) of one account. Rows are buffered in small batches and
     * flushed to staging tables in SHORT transactions under a global
     * write lock — a transaction is never held across a network fetch.
     * (The old design began a transaction in the constructor and held
     * it while streaming: with 3 servers refreshing at once, the first
     * writer held SQLite's write lock for its whole stage and the
     * other servers blocked past busy_timeout and failed, so only the
     * first server ever updated.) commit() swaps staging into the
     * live tables in one short transaction, replacing only this
     * stage's old rows. Rollback discards staging; previously
     * committed stages stay visible whatever happens here.
     */
    final class Writer implements Api.Sink {
        private final SQLiteDatabase db = getWritableDatabase();
        private final String acctId;
        private final int kind;
        private final List<Object[]> catBatch = new ArrayList<>();
        private final List<Object[]> itemBatch = new ArrayList<>();
        // Category item counts tallied during import, so commit does
        // not run a correlated COUNT(*) per category over items.
        private final java.util.Map<String, Integer> catCounts =
                new java.util.HashMap<>();
        private int seq;
        private boolean closed;
        String expiry = "", connections = "";

        Writer(String acctId, int kind) {
            this.acctId = acctId;
            this.kind = kind;
            synchronized (WRITE_LOCK) {
                createStaging(db);
                // Clear any stale staging for this stage (crashed refresh).
                deleteStagingLocked();
            }
        }

        private void deleteStagingLocked() {
            if (kind < 0) {
                db.delete("items_stage", "acctId=?", new String[]{acctId});
                db.delete("cats_stage", "acctId=?", new String[]{acctId});
            } else {
                db.delete("items_stage", "acctId=? AND kind=?",
                        new String[]{acctId, String.valueOf(kind)});
                db.delete("cats_stage", "acctId=? AND kind=?",
                        new String[]{acctId, String.valueOf(kind)});
            }
        }

        @Override public synchronized void cat(int kind, Cat c) {
            if (closed) return;
            catBatch.add(new Object[]{kind, c, seq++});
            if (catBatch.size() + itemBatch.size() >= 1000) flush();
        }

        @Override public synchronized void item(Item it) {
            if (closed) return;
            String ck = it.kind + "|" + (it.cat == null ? "" : it.cat);
            Integer n = catCounts.get(ck);
            catCounts.put(ck, n == null ? 1 : n + 1);
            itemBatch.add(new Object[]{it, seq++});
            if (catBatch.size() + itemBatch.size() >= 1000) flush();
        }

        @Override public void meta(String expiry, String connections) {
            this.expiry = expiry; this.connections = connections;
        }

        /** Flush buffered rows to staging in one short transaction. */
        synchronized void chunkCommit() { flush(); }

        private void flush() {
            if (catBatch.isEmpty() && itemBatch.isEmpty()) return;
            synchronized (WRITE_LOCK) {
                db.beginTransaction();
                try {
                    SQLiteStatement insCat = db.compileStatement(
                            "INSERT INTO cats_stage(acctId,kind,id,name,count,seq,parent)"
                            + " VALUES(?,?,?,?,?,?,?)");
                    for (Object[] r : catBatch) {
                        Cat c = (Cat) r[1];
                        insCat.clearBindings();
                        insCat.bindString(1, acctId);
                        insCat.bindLong(2, (Integer) r[0]);
                        insCat.bindString(3, c.id == null ? "" : c.id);
                        insCat.bindString(4, c.name == null ? "" : c.name);
                        insCat.bindLong(5, 0);
                        insCat.bindLong(6, (Integer) r[2]);
                        insCat.bindString(7, c.parent == null ? "" : c.parent);
                        insCat.executeInsert();
                    }
                    SQLiteStatement insItem = db.compileStatement(
                            "INSERT INTO items_stage(acctId,kind,id,name,img,cat,ext,url,"
                            + "archive,rating,nameNorm,seq)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)");
                    for (Object[] r : itemBatch) {
                        Item it = (Item) r[0];
                        insItem.clearBindings();
                        insItem.bindString(1, acctId);
                        insItem.bindLong(2, it.kind);
                        insItem.bindString(3, it.id == null ? "" : it.id);
                        insItem.bindString(4, it.name == null ? "" : it.name);
                        // bindString(null) throws: a null img must
                        // never abort the whole catalogue import.
                        insItem.bindString(5, it.img == null ? "" : it.img.trim());
                        insItem.bindString(6, it.cat == null ? "" : it.cat);
                        insItem.bindString(7, it.ext == null ? "" : it.ext);
                        insItem.bindString(8, it.url == null ? "" : it.url);
                        insItem.bindLong(9, it.archiveDays);
                        insItem.bindDouble(10, it.rating);
                        insItem.bindString(11, norm(it.name == null ? "" : it.name));
                        insItem.bindLong(12, (Integer) r[1]);
                        insItem.executeInsert();
                    }
                    db.setTransactionSuccessful();
                } catch (RuntimeException e) {
                    closed = true;
                    catBatch.clear(); itemBatch.clear();
                    throw e;
                } finally {
                    db.endTransaction();
                }
            }
            catBatch.clear(); itemBatch.clear();
        }

        synchronized void commit() {
            if (closed) return;
            flush();
            closed = true;
            synchronized (WRITE_LOCK) {
                db.beginTransaction();
                try {
                    if (kind < 0) {
                        db.delete("items", "acctId=?", new String[]{acctId});
                        db.delete("cats", "acctId=?", new String[]{acctId});
                        db.execSQL("INSERT INTO items(" + ITEM_COLS + ") SELECT "
                                + ITEM_COLS + " FROM items_stage WHERE acctId=?",
                                new String[]{acctId});
                        db.execSQL("INSERT INTO cats(" + CAT_COLS + ") SELECT "
                                + CAT_COLS + " FROM cats_stage WHERE acctId=?",
                                new String[]{acctId});
                    } else {
                        String k = String.valueOf(kind);
                        db.delete("items", "acctId=? AND kind=?", new String[]{acctId, k});
                        db.delete("cats", "acctId=? AND kind=?", new String[]{acctId, k});
                        db.execSQL("INSERT INTO items(" + ITEM_COLS + ") SELECT "
                                + ITEM_COLS + " FROM items_stage"
                                + " WHERE acctId=? AND kind=?", new String[]{acctId, k});
                        db.execSQL("INSERT INTO cats(" + CAT_COLS + ") SELECT "
                                + CAT_COLS + " FROM cats_stage"
                                + " WHERE acctId=? AND kind=?", new String[]{acctId, k});
                    }
                    deleteStagingLocked();
                    // Counts from the import tally (stored in cats at
                    // import; the cats query itself is a small indexed
                    // read). Batched updates, no COUNT joins.
                    SQLiteStatement upd = db.compileStatement(
                            "UPDATE cats SET count=? WHERE acctId=?"
                            + " AND kind=? AND id=?");
                    for (java.util.Map.Entry<String, Integer> e
                            : catCounts.entrySet()) {
                        int bar = e.getKey().indexOf('|');
                        upd.clearBindings();
                        upd.bindLong(1, e.getValue());
                        upd.bindString(2, acctId);
                        upd.bindLong(3, Long.parseLong(
                                e.getKey().substring(0, bar)));
                        upd.bindString(4, e.getKey().substring(bar + 1));
                        upd.executeUpdateDelete();
                    }
                    // Never wipe known expiry/connections with an
                    // empty auth result (auth may fail while streams
                    // succeed); only overwrite fields we actually got.
                    db.execSQL("INSERT OR IGNORE INTO meta"
                            + "(acctId,expiry,connections,updatedAt)"
                            + " VALUES(?,'','',0)",
                            new String[]{acctId});
                    if (!expiry.isEmpty())
                        db.execSQL("UPDATE meta SET expiry=? WHERE acctId=?",
                                new String[]{expiry, acctId});
                    if (!connections.isEmpty())
                        db.execSQL("UPDATE meta SET connections=?"
                                + " WHERE acctId=?",
                                new String[]{connections, acctId});
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
            invalidateTotals();
        }

        synchronized void rollback() {
            closed = true;
            catBatch.clear(); itemBatch.clear();
            try {
                synchronized (WRITE_LOCK) { deleteStagingLocked(); }
            } catch (Exception ignored) { }
        }
    }

    void deleteAccount(String acctId) {
        invalidateTotals();
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            db.delete("items", "acctId=?", new String[]{acctId});
            db.delete("cats", "acctId=?", new String[]{acctId});
            db.delete("items_stage", "acctId=?", new String[]{acctId});
            db.delete("cats_stage", "acctId=?", new String[]{acctId});
            db.delete("meta", "acctId=?", new String[]{acctId});
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                        + "(k TEXT PRIMARY KEY,v TEXT)");
                db.delete("kv", "k LIKE ?",
                        new String[]{"stage_" + acctId + "_%"});
            } catch (Exception ignored) { }
        }
    }

    /** Per-stage freshness: a stage that succeeded within the TTL
     *  is not re-downloaded when another stage keeps failing. */
    boolean stageFresh(String acctId, int kind, long ttlMs) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT v FROM kv WHERE k=?",
                new String[]{"stage_" + acctId + "_" + kind})) {
            if (!c.moveToFirst()) return false;
            long at = Long.parseLong(c.getString(0));
            long now = System.currentTimeMillis();
            return at > 0 && at <= now && now - at < ttlMs;
        } catch (Exception e) { return false; }
    }

    void markStage(String acctId, int kind) {
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                    + "(k TEXT PRIMARY KEY,v TEXT)");
            db.execSQL("INSERT OR REPLACE INTO kv(k,v) VALUES(?,?)",
                    new String[]{"stage_" + acctId + "_" + kind,
                            String.valueOf(System.currentTimeMillis())});
        }
    }

    /** Persist episodes (kind 3) so Continue/Favourites keys for
     *  episodes resolve via byKey like every other item. */
    void saveEpisodes(String acctId, String rawCat, List<Item> eps) {
        if (eps == null || eps.isEmpty()) return;
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                SQLiteStatement ins = db.compileStatement(
                        "INSERT INTO items(" + ITEM_COLS + ")"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)");
                int seq = 0;
                for (Item it : eps) {
                    db.delete("items", "acctId=? AND kind=3 AND id=?",
                            new String[]{acctId, it.id});
                    ins.clearBindings();
                    ins.bindString(1, acctId);
                    ins.bindLong(2, 3);
                    ins.bindString(3, it.id == null ? "" : it.id);
                    ins.bindString(4, it.name == null ? "" : it.name);
                    ins.bindString(5, it.img == null ? "" : it.img.trim());
                    ins.bindString(6, rawCat == null ? "" : rawCat);
                    ins.bindString(7, it.ext == null ? "" : it.ext);
                    ins.bindString(8, it.url == null ? "" : it.url);
                    ins.bindLong(9, 0);
                    ins.bindDouble(10, it.rating);
                    ins.bindString(11, norm(it.name == null ? "" : it.name));
                    ins.bindLong(12, seq++);
                    ins.executeInsert();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    boolean hasData(List<String> acctIds) {
        if (acctIds.isEmpty()) return false;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE acctId IN (" + marks(acctIds.size())
                        + ") LIMIT 1", acctIds.toArray(new String[0]))) {
            return c.moveToFirst();
        }
    }

    boolean hasData(String acctId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE acctId=? LIMIT 1", new String[]{acctId})) {
            return c.moveToFirst();
        }
    }

    /** Last successful full refresh for an account, epoch ms (0 = never). */
    long lastRefresh(String acctId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT updatedAt FROM meta WHERE acctId=?", new String[]{acctId})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (Exception e) { return 0; }
    }

    /** Stamp ONLY this account, after its full refresh succeeded. */
    void markRefreshed(String acctId) {
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO meta(acctId,expiry,connections,updatedAt)"
                    + " VALUES(?,'','',0)", new String[]{acctId});
            db.execSQL("UPDATE meta SET updatedAt=? WHERE acctId=?",
                    new String[]{String.valueOf(System.currentTimeMillis()), acctId});
        }
    }

    // Totals cache: COUNT(*) GROUP BY over 100k+ rows ran on EVERY
    // publish AND every refreshCats (several times a second during a
    // parallel refresh), contending with the writers. Cache per
    // account-set; invalidated by any catalogue write below.
    private final java.util.Map<String, long[]> totalsCache =
            new java.util.HashMap<>();

    void invalidateTotals() {
        synchronized (totalsCache) { totalsCache.clear(); }
        synchronized (perAcctCache) { perAcctCache.clear(); }
    }

    private final java.util.Map<String, java.util.Map<String, Long>>
            perAcctCache = new java.util.HashMap<>();

    /** Per-account item count for one kind (status row), cached. */
    java.util.Map<String, Long> countsByAccount(
            java.util.List<String> acctIds, int kind) {
        String key = kind + "|" + String.join(",", acctIds);
        synchronized (perAcctCache) {
            java.util.Map<String, Long> hit = perAcctCache.get(key);
            if (hit != null) return new java.util.HashMap<>(hit);
        }
        java.util.Map<String, Long> out = new java.util.HashMap<>();
        java.util.List<String> args = new java.util.ArrayList<>(acctIds);
        args.add(String.valueOf(kind));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,COUNT(*) FROM items WHERE acctId IN ("
                + marks(acctIds.size()) + ") AND kind=? GROUP BY acctId",
                args.toArray(new String[0]))) {
            while (c.moveToNext()) out.put(c.getString(0), c.getLong(1));
        } catch (Exception ignored) { }
        synchronized (perAcctCache) {
            perAcctCache.put(key, new java.util.HashMap<>(out));
        }
        return out;
    }

    long[] totals(List<String> acctIds) {
        String key = String.join(",", acctIds);
        synchronized (totalsCache) {
            long[] hit = totalsCache.get(key);
            if (hit != null) return hit.clone();
        }
        long[] out = new long[3];
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT kind,COUNT(*) FROM items WHERE acctId IN (" + marks(acctIds.size())
                        + ") GROUP BY kind", acctIds.toArray(new String[0]))) {
            while (c.moveToNext()) if (c.getInt(0) < 3) out[c.getInt(0)] = c.getLong(1);
        }
        synchronized (totalsCache) { totalsCache.put(key, out.clone()); }
        return out;
    }

    String[] meta(String acctId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT expiry,connections FROM meta WHERE acctId=?", new String[]{acctId})) {
            if (c.moveToFirst()) return new String[]{c.getString(0), c.getString(1)};
        }
        return new String[]{"", ""};
    }

    List<Cat> cats(List<String> acctIds, int kind, boolean prefixNames,
                   java.util.Map<String, String> names) {
        List<Cat> out = new ArrayList<>();
        List<String> args = new ArrayList<>(acctIds);
        args.add(String.valueOf(kind));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,id,name,count,parent FROM cats WHERE acctId IN (" + marks(acctIds.size())
                        + ") AND kind=? ORDER BY acctId,seq", args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                Cat cat = new Cat();
                cat.id = c.getString(0) + "|" + c.getString(1);
                cat.name = (prefixNames ? names.getOrDefault(c.getString(0), "") + " · " : "")
                        + c.getString(2);
                cat.count = c.getInt(3);
                String p = c.getString(4);
                cat.parent = (p == null || p.equals("0")) ? "" : c.getString(0) + "|" + p;
                out.add(cat);
            }
        }
        return out;
    }

    /** A paged query: where-clause + args + order, executed per page. */
    static final class Query {
        String where; List<String> args; String order = "acctId,seq";
    }

    long count(Query q) {
        return count("SELECT COUNT(*) FROM items WHERE " + q.where, q.args);
    }

    private long count(String sql, List<String> args) {
        try (Cursor c = getReadableDatabase().rawQuery(sql, args.toArray(new String[0]))) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }

    List<Item> page(Query q, int offset, int limit) {
        List<Item> out = new ArrayList<>();
        List<String> args = new ArrayList<>(q.args);
        args.add(String.valueOf(limit)); args.add(String.valueOf(offset));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating FROM items WHERE "
                        + q.where + " ORDER BY " + q.order + " LIMIT ? OFFSET ?",
                args.toArray(new String[0]))) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    Item byKey(String acctId, int kind, String id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating FROM items"
                        + " WHERE acctId=? AND kind=? AND id=? LIMIT 1",
                new String[]{acctId, String.valueOf(kind), id})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    String nameForKey(String acctId, int kind, String id) {
        Item it = byKey(acctId, kind, id);
        return it == null ? "" : it.name;
    }

    private static Item read(Cursor c) {
        Item it = new Item();
        it.acctId = nz(c.getString(0)); it.kind = c.getInt(1);
        it.id = nz(c.getString(2));
        it.name = nz(c.getString(3));
        it.img = nz(c.getString(4)).trim(); // column 4 = img (see page())
        it.cat = it.acctId + "|" + nz(c.getString(5));
        it.ext = nz(c.getString(6)); it.url = nz(c.getString(7));
        it.archiveDays = c.getInt(8); it.rating = c.getDouble(9);
        return it;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    static String marks(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(i == 0 ? "?" : ",?");
        return sb.toString();
    }
}
