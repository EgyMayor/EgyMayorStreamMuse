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
            db.execSQL("ALTER TABLE meta ADD COLUMN updatedAt INT DEFAULT 0");
            // Old versions re-downloaded on every launch, so existing
            // data is recent: stamp it now so the first 0.9.2 launch
            // is instant instead of one more full refresh.
            db.execSQL("UPDATE meta SET updatedAt=?",
                    new String[]{String.valueOf(System.currentTimeMillis())});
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
     * Streaming writer for ONE stage (kind 0/1/2, or -1 = whole M3U file)
     * of one account. Rows land in staging tables in short chunk
     * transactions (never holding the write lock during network fetch,
     * so other servers commit and publish meanwhile); commit() swaps
     * staging into the live tables in one short transaction, replacing
     * only this stage's old rows. Rollback discards staging; previously
     * committed stages stay visible whatever happens here.
     */
    final class Writer implements Api.Sink {
        private final SQLiteDatabase db = getWritableDatabase();
        private final String acctId;
        private final int kind;
        private SQLiteStatement insItem, insCat;
        private int seq, sinceCommit;
        private boolean inTxn;
        String expiry = "", connections = "";

        Writer(String acctId, int kind) {
            this.acctId = acctId;
            this.kind = kind;
            createStaging(db);
            // Clear any stale staging for this stage (crashed refresh).
            if (kind < 0) {
                db.delete("items_stage", "acctId=?", new String[]{acctId});
                db.delete("cats_stage", "acctId=?", new String[]{acctId});
            } else {
                db.delete("items_stage", "acctId=? AND kind=?",
                        new String[]{acctId, String.valueOf(kind)});
                db.delete("cats_stage", "acctId=? AND kind=?",
                        new String[]{acctId, String.valueOf(kind)});
            }
            beginChunk();
        }

        private void beginChunk() {
            db.beginTransaction();
            inTxn = true;
            insItem = db.compileStatement(
                    "INSERT INTO items_stage VALUES(?,?,?,?,?,?,?,?,?,?,?,?)");
            insCat = db.compileStatement(
                    "INSERT INTO cats_stage VALUES(?,?,?,?,?,?,?)");
            sinceCommit = 0;
        }

        private void endChunk() {
            if (!inTxn) return;
            db.setTransactionSuccessful();
            db.endTransaction();
            inTxn = false;
        }

        /** Commit staged rows so far (M3U / very large stages). */
        synchronized void chunkCommit() {
            endChunk();
            beginChunk();
        }

        @Override public synchronized void cat(int kind, Cat c) {
            insCat.clearBindings();
            insCat.bindString(1, acctId); insCat.bindLong(2, kind);
            insCat.bindString(3, c.id); insCat.bindString(4, c.name);
            insCat.bindLong(5, 0); insCat.bindLong(6, seq++);
            insCat.bindString(7, c.parent == null ? "" : c.parent);
            insCat.executeInsert();
            if (++sinceCommit >= 5000) chunkCommit();
        }

        @Override public synchronized void item(Item it) {
            insItem.clearBindings();
            insItem.bindString(1, acctId); insItem.bindLong(2, it.kind);
            insItem.bindString(3, it.id); insItem.bindString(4, it.name);
            insItem.bindString(5, it.img); insItem.bindString(6, it.cat);
            insItem.bindString(7, it.ext); insItem.bindString(8, it.url);
            insItem.bindLong(9, it.archiveDays); insItem.bindDouble(10, it.rating);
            insItem.bindString(11, norm(it.name)); insItem.bindLong(12, seq++);
            insItem.executeInsert();
            if (++sinceCommit >= 5000) chunkCommit();
        }

        @Override public void meta(String expiry, String connections) {
            this.expiry = expiry; this.connections = connections;
        }

        synchronized void commit() {
            endChunk();
            db.beginTransaction();
            try {
                if (kind < 0) {
                    db.delete("items", "acctId=?", new String[]{acctId});
                    db.delete("cats", "acctId=?", new String[]{acctId});
                    db.execSQL("INSERT INTO items SELECT * FROM items_stage WHERE acctId=?",
                            new String[]{acctId});
                    db.execSQL("INSERT INTO cats SELECT * FROM cats_stage WHERE acctId=?",
                            new String[]{acctId});
                    db.delete("items_stage", "acctId=?", new String[]{acctId});
                    db.delete("cats_stage", "acctId=?", new String[]{acctId});
                } else {
                    String k = String.valueOf(kind);
                    db.delete("items", "acctId=? AND kind=?", new String[]{acctId, k});
                    db.delete("cats", "acctId=? AND kind=?", new String[]{acctId, k});
                    db.execSQL("INSERT INTO items SELECT * FROM items_stage"
                            + " WHERE acctId=? AND kind=?", new String[]{acctId, k});
                    db.execSQL("INSERT INTO cats SELECT * FROM cats_stage"
                            + " WHERE acctId=? AND kind=?", new String[]{acctId, k});
                    db.delete("items_stage", "acctId=? AND kind=?",
                            new String[]{acctId, k});
                    db.delete("cats_stage", "acctId=? AND kind=?",
                            new String[]{acctId, k});
                }
                if (kind < 0) {
                    db.execSQL("UPDATE cats SET count=(SELECT COUNT(*) FROM items"
                            + " WHERE items.acctId=cats.acctId AND items.kind=cats.kind"
                            + " AND items.cat=cats.id) WHERE acctId=?",
                            new String[]{acctId});
                } else {
                    db.execSQL("UPDATE cats SET count=(SELECT COUNT(*) FROM items"
                            + " WHERE items.acctId=cats.acctId AND items.kind=cats.kind"
                            + " AND items.cat=cats.id) WHERE acctId=? AND kind=?",
                            new String[]{acctId, String.valueOf(kind)});
                }
                if (!expiry.isEmpty() || !connections.isEmpty() || kind == 0)
                    db.execSQL("INSERT OR REPLACE INTO meta"
                            + "(acctId,expiry,connections,updatedAt) VALUES(?,?,?,"
                            + "COALESCE((SELECT updatedAt FROM meta WHERE acctId=?),0))",
                            new String[]{acctId, expiry, connections, acctId});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }

        synchronized void rollback() {
            try {
                if (inTxn) { db.endTransaction(); inTxn = false; }
            } catch (Exception ignored) { }
            try {
                if (kind < 0) {
                    db.delete("items_stage", "acctId=?", new String[]{acctId});
                    db.delete("cats_stage", "acctId=?", new String[]{acctId});
                } else {
                    db.delete("items_stage", "acctId=? AND kind=?",
                            new String[]{acctId, String.valueOf(kind)});
                    db.delete("cats_stage", "acctId=? AND kind=?",
                            new String[]{acctId, String.valueOf(kind)});
                }
            } catch (Exception ignored) { }
        }

        int sinceCommit() { return sinceCommit; }
    }

    void deleteAccount(String acctId) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("items", "acctId=?", new String[]{acctId});
        db.delete("cats", "acctId=?", new String[]{acctId});
        db.delete("meta", "acctId=?", new String[]{acctId});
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

    void markRefreshed(String acctId) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("INSERT OR IGNORE INTO meta(acctId,expiry,connections,updatedAt)"
                + " VALUES(?,'','',0)", new String[]{acctId});
        db.execSQL("UPDATE meta SET updatedAt=? WHERE acctId=?",
                new String[]{String.valueOf(System.currentTimeMillis()), acctId});
    }

    long[] totals(List<String> acctIds) {
        long[] out = new long[3];
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT kind,COUNT(*) FROM items WHERE acctId IN (" + marks(acctIds.size())
                        + ") GROUP BY kind", acctIds.toArray(new String[0]))) {
            while (c.moveToNext()) if (c.getInt(0) < 3) out[c.getInt(0)] = c.getLong(1);
        }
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
        it.acctId = c.getString(0); it.kind = c.getInt(1); it.id = c.getString(2);
        it.name = c.getString(3); it.img = c.getString(4);
        it.cat = c.getString(0) + "|" + c.getString(5);
        it.ext = c.getString(6); it.url = c.getString(7);
        it.archiveDays = c.getInt(8); it.rating = c.getDouble(9);
        return it;
    }

    static String marks(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(i == 0 ? "?" : ",?");
        return sb.toString();
    }
}
