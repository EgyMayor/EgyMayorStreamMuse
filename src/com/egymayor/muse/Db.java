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
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE items(acctId TEXT,kind INT,id TEXT,name TEXT,"
                + "img TEXT,cat TEXT,ext TEXT,url TEXT,archive INT,rating REAL,"
                + "nameNorm TEXT,seq INT)");
        db.execSQL("CREATE TABLE cats(acctId TEXT,kind INT,id TEXT,name TEXT,count INT,seq INT)");
        db.execSQL("CREATE TABLE meta(acctId TEXT PRIMARY KEY,expiry TEXT,connections TEXT)");
        db.execSQL("CREATE INDEX idx_items_kind_cat ON items(kind,cat)");
        db.execSQL("CREATE INDEX idx_items_acct ON items(acctId)");
        db.execSQL("CREATE INDEX idx_items_norm ON items(nameNorm)");
        db.execSQL("CREATE INDEX idx_items_key ON items(acctId,kind,id)");
        db.execSQL("CREATE INDEX idx_cats ON cats(acctId,kind)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { }

    static String norm(String name) {
        return String.join(" ", SearchIndex.tokenize(name));
    }

    /** Streaming writer for one account refresh. Rollback keeps old data. */
    final class Writer implements Api.Sink {
        private final SQLiteDatabase db = getWritableDatabase();
        private final String acctId;
        private final SQLiteStatement insItem, insCat;
        private int seq;
        String expiry = "", connections = "";

        Writer(String acctId) {
            this.acctId = acctId;
            db.beginTransaction();
            db.delete("items", "acctId=?", new String[]{acctId});
            db.delete("cats", "acctId=?", new String[]{acctId});
            insItem = db.compileStatement("INSERT INTO items VALUES(?,?,?,?,?,?,?,?,?,?,?,?)");
            insCat = db.compileStatement("INSERT INTO cats VALUES(?,?,?,?,?,?)");
        }

        @Override public void cat(int kind, Cat c) {
            insCat.clearBindings();
            insCat.bindString(1, acctId); insCat.bindLong(2, kind);
            insCat.bindString(3, c.id); insCat.bindString(4, c.name);
            insCat.bindLong(5, 0); insCat.bindLong(6, seq++);
            insCat.executeInsert();
        }

        @Override public void item(Item it) {
            insItem.clearBindings();
            insItem.bindString(1, acctId); insItem.bindLong(2, it.kind);
            insItem.bindString(3, it.id); insItem.bindString(4, it.name);
            insItem.bindString(5, it.img); insItem.bindString(6, it.cat);
            insItem.bindString(7, it.ext); insItem.bindString(8, it.url);
            insItem.bindLong(9, it.archiveDays); insItem.bindDouble(10, it.rating);
            insItem.bindString(11, norm(it.name)); insItem.bindLong(12, seq++);
            insItem.executeInsert();
        }

        @Override public void meta(String expiry, String connections) {
            this.expiry = expiry; this.connections = connections;
        }

        void commit() {
            db.execSQL("UPDATE cats SET count=(SELECT COUNT(*) FROM items"
                    + " WHERE items.acctId=cats.acctId AND items.kind=cats.kind"
                    + " AND items.cat=cats.id) WHERE acctId=?", new String[]{acctId});
            db.execSQL("INSERT OR REPLACE INTO meta VALUES(?,?,?)",
                    new String[]{acctId, expiry, connections});
            db.setTransactionSuccessful();
            db.endTransaction();
        }

        void rollback() { try { db.endTransaction(); } catch (Exception ignored) { } }
    }

    void deleteAccount(String acctId) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("items", "acctId=?", new String[]{acctId});
        db.delete("cats", "acctId=?", new String[]{acctId});
        db.delete("meta", "acctId=?", new String[]{acctId});
    }

    boolean hasData(List<String> acctIds) {
        return count("SELECT COUNT(*) FROM items WHERE acctId IN (" + marks(acctIds.size()) + ")",
                acctIds) > 0;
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
                "SELECT acctId,id,name,count FROM cats WHERE acctId IN (" + marks(acctIds.size())
                        + ") AND kind=? ORDER BY acctId,seq", args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                Cat cat = new Cat();
                cat.id = c.getString(0) + "|" + c.getString(1);
                cat.name = (prefixNames ? names.getOrDefault(c.getString(0), "") + " · " : "")
                        + c.getString(2);
                cat.count = c.getInt(3);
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
