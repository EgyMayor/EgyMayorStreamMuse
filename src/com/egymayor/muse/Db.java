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

    private final Context appCtx;
    Db(Context ctx) {
        super(ctx, "catalogue.db", null, 1);
        appCtx = ctx.getApplicationContext();
    }

    // ---- Account codes -------------------------------------------------
    // acctId (11+ chars) is repeated on every one of ~400k rows AND in
    // every index entry: ~16 MB for a value with 7 distinct contents.
    // Rows store a 1-2 char code instead; the mapping lives in kv
    // (acct_code_<realId>=code) and translation happens only inside
    // this class, so Item.key()/history/favourites keep the real id.
    // STATIC maps + lock: several Db instances live at
    // once (Main catalogue, Player formats, Receivers).
    // Per-instance maps let two instances assign the same
    // code to different accounts (or overwrite each
    // other's kv row), merging two catalogues under one
    // code. One process, one mapping.
    private static final Object CODE_LOCK = new Object();
    private static final java.util.Map<String, String>
            codeByAcct = new java.util.concurrent
                    .ConcurrentHashMap<>();
    private static final java.util.Map<String, String>
            acctByCode = new java.util.concurrent
                    .ConcurrentHashMap<>();
    private static volatile boolean codesLoaded;

    private void loadCodes(SQLiteDatabase db) {
        if (codesLoaded) return;
        synchronized (CODE_LOCK) {
            if (codesLoaded) return;
            java.util.Map<String, String> byAcct =
                    new java.util.HashMap<>();
            java.util.Map<String, String> byCode =
                    new java.util.HashMap<>();
            try {
                // Read-only (acctFor path; kv is created in
                // ensureSchema/onOpen): a write here would
                // block/fail behind a Writer transaction.
                try (Cursor c = db.rawQuery(
                        "SELECT k,v FROM kv"
                        + " WHERE k LIKE 'acct\\_code\\_%' ESCAPE '\\'", null)) {
                    while (c.moveToNext()) {
                        String real = c.getString(0).substring(
                                "acct_code_".length());
                        String code = c.getString(1);
                        if (code == null || code.isEmpty())
                            continue;
                        byAcct.put(real, code);
                        byCode.put(code, real);
                    }
                }
            } catch (Exception e) {
                // Loaded flag stays DOWN: the old code set it
                // before the query, so one transient failure
                // left empty maps "loaded" for the process
                // and assignCode reissued live codes.
                return;
            }
            codeByAcct.putAll(byAcct);
            acctByCode.putAll(byCode);
            codesLoaded = true; // only after success
        }
    }

    /** Code for a real account id, assigning+persisting one if new. */
    String codeFor(String acctId) {
        if (acctId == null || acctId.length() == 0) return "";
        // Fast path: no sync, no DB open on cache hit (called
        // per query; acctFor per row).
        if (codesLoaded) {
            String hit = codeByAcct.get(acctId);
            if (hit != null) return hit;
        }
        return assignCode(getWritableDatabase(), acctId);
    }

    private String assignCode(SQLiteDatabase db, String acctId) {
        synchronized (CODE_LOCK) {
            loadCodes(db); // reentrant on CODE_LOCK
            String code = codeByAcct.get(acctId);
            if (code != null) return code;
            int n = codeByAcct.size() + 1;
            do { code = Integer.toString(n++, 36); }
            while (acctByCode.containsKey(code));
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                        + "(k TEXT PRIMARY KEY,v TEXT)");
                db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                        + " VALUES(?,?)",
                        new String[]{"acct_code_" + acctId, code});
            } catch (Exception ignored) {
                // Session maps below still keep this process
                // consistent; next launch reassigns.
            }
            codeByAcct.put(acctId, code);
            acctByCode.put(code, acctId);
            return code;
        }
    }

    /** Real id for a stored code (unknown code passes through: a row
     *  written before codes existed, mid-migration). */
    String acctFor(String code) {
        if (code == null) return "";
        if (!codesLoaded) loadCodes(getReadableDatabase());
        String real = acctByCode.get(code);
        return real == null ? code : real;
    }

    private java.util.List<String> codesFor(java.util.List<String> acctIds) {
        java.util.List<String> out = new ArrayList<>(acctIds.size());
        for (String id : acctIds) out.add(codeFor(id));
        return out;
    }

    /** Escape a literal for LIKE ... ESCAPE '\': user search
     *  text (and id-derived key prefixes) must match itself,
     *  never act as %/_ wildcards. */
    static String escapeLike(String literal) {
        if (literal == null) return "";
        StringBuilder sb = null;
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (c == '\\' || c == '%' || c == '_') {
                if (sb == null) {
                    sb = new StringBuilder(literal.length() + 8);
                    sb.append(literal, 0, i);
                }
                sb.append('\\');
            }
            if (sb != null) sb.append(c);
        }
        return sb == null ? literal : sb.toString();
    }

    /** A Query with its where/args made executable: account
     *  args translated real-id -> stored code, search LIKE
     *  args escaped. */
    private static final class Prepared {
        String where;
        java.util.List<String> args;
    }

    /**
     * Translate ONLY the args bound to acctId placeholders
     * (acctId=? / acctId IN (?,...), incl. the duplicated
     * dedupe subquery copy and hidden-cat NOT pairs), and
     * escape ONLY the args bound to LIKE placeholders.
     * The old exact-match translation rewrote any arg equal
     * to a known account id, so a category id (or hidden-cat
     * id) that happened to equal an account id was silently
     * replaced by its 1-2 char code and matched nothing;
     * and an unescaped search token containing %/_ matched
     * as a wildcard instead of literally. Placeholder roles
     * come from the where text itself, so arg order/format
     * changes in the builder stay correct as long as the
     * SQL means the same thing.
     */
    private Prepared prepare(Query q) {
        if (!codesLoaded) loadCodes(getReadableDatabase());
        Prepared p = new Prepared();
        p.where = q.where == null ? "0" : q.where;
        p.args = new ArrayList<>(
                q.args == null ? java.util.Collections.emptyList()
                        : q.args);
        String w = p.where;
        // Placeholder positions in order, outside '...' and
        // "..." literals ('' / "" are escaped quotes).
        java.util.List<Integer> marks = new ArrayList<>();
        java.util.Map<Integer, Integer> ordinal =
                new java.util.HashMap<>();
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipLiteral(w, i);
            } else if (c == '?') {
                ordinal.put(i, marks.size());
                marks.add(i);
            }
        }
        java.util.Set<Integer> acctArgs = new java.util.HashSet<>();
        java.util.Set<Integer> likeArgs = new java.util.HashSet<>();
        for (int i = 0; i < w.length();) {
            char c = w.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipLiteral(w, i) + 1;
                continue;
            }
            if (!isIdentStart(c)) { i++; continue; }
            int j = i + 1;
            while (j < w.length() && isIdentPart(w.charAt(j))) j++;
            String ident = w.substring(i, j);
            int k = skipWs(w, j);
            if (ident.equalsIgnoreCase("acctId")) {
                if (k < w.length() && w.charAt(k) == '=') {
                    int m = skipWs(w, k + 1);
                    if (m < w.length() && w.charAt(m) == '?'
                            && ordinal.containsKey(m))
                        acctArgs.add(ordinal.get(m));
                } else if (k < w.length()
                        && isIdentStart(w.charAt(k))) {
                    int e = k + 1;
                    while (e < w.length()
                            && isIdentPart(w.charAt(e))) e++;
                    if (w.substring(k, e).equalsIgnoreCase("IN")) {
                        int m = skipWs(w, e);
                        if (m < w.length() && w.charAt(m) == '(') {
                            int s = skipWs(w, m + 1);
                            // IN (SELECT ...): placeholders
                            // inside belong to the subquery's
                            // own acctId clauses, found as the
                            // scan continues into it.
                            if (!identAt(w, s, "SELECT")) {
                                int depth = 1;
                                for (int t = m + 1;
                                        t < w.length()
                                                && depth > 0; t++) {
                                    char tc = w.charAt(t);
                                    if (tc == '\'' || tc == '"')
                                        t = skipLiteral(w, t);
                                    else if (tc == '(') depth++;
                                    else if (tc == ')') depth--;
                                    else if (tc == '?'
                                            && ordinal
                                                    .containsKey(t))
                                        acctArgs.add(
                                                ordinal.get(t));
                                }
                            }
                        }
                    }
                }
            } else if (ident.equalsIgnoreCase("LIKE")) {
                if (k < w.length() && w.charAt(k) == '?'
                        && ordinal.containsKey(k)) {
                    // Already ESCAPEd by the builder: its arg
                    // is already escaped, leave both alone.
                    int m = skipWs(w, k + 1);
                    if (!identAt(w, m, "ESCAPE"))
                        likeArgs.add(ordinal.get(k));
                }
            }
            i = j;
        }
        // Reversed "? = acctId" (not built today; cheap).
        for (int pos : marks) {
            int k = skipWs(w, pos + 1);
            if (k < w.length() && w.charAt(k) == '='
                    && identAt(w, skipWs(w, k + 1), "acctId"))
                acctArgs.add(ordinal.get(pos));
        }
        for (int idx : acctArgs) {
            if (idx >= p.args.size() || p.args.get(idx) == null)
                continue;
            String code = codeByAcct.get(p.args.get(idx));
            if (code != null) p.args.set(idx, code);
        }
        if (!likeArgs.isEmpty()) {
            // Insert ESCAPE '\' after each search LIKE ?,
            // last first so earlier positions stay valid.
            java.util.List<Integer> positions = new ArrayList<>();
            for (int idx : likeArgs) {
                if (idx < p.args.size())
                    p.args.set(idx, escapeLikeArg(p.args.get(idx)));
                positions.add(marks.get(idx));
            }
            java.util.Collections.sort(positions,
                    java.util.Collections.reverseOrder());
            StringBuilder sb = new StringBuilder(w);
            for (int pos : positions)
                sb.insert(pos + 1, " ESCAPE '\\'");
            p.where = sb.toString();
        }
        return p;
    }

    /** Search arg "%token%": keep the wrapper wildcards,
     *  escape the token itself. A bare arg is fully literal. */
    private static String escapeLikeArg(String arg) {
        if (arg == null) return "";
        if (arg.length() >= 2 && arg.charAt(0) == '%'
                && arg.charAt(arg.length() - 1) == '%')
            return "%" + escapeLike(
                    arg.substring(1, arg.length() - 1)) + "%";
        return escapeLike(arg);
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int skipWs(String w, int i) {
        while (i < w.length()
                && Character.isWhitespace(w.charAt(i))) i++;
        return i;
    }

    /** Index of the closing quote of the literal at i
     *  (or the last index when unterminated). */
    private static int skipLiteral(String w, int i) {
        char quote = w.charAt(i);
        for (int j = i + 1; j < w.length(); j++) {
            if (w.charAt(j) == quote) {
                if (j + 1 < w.length()
                        && w.charAt(j + 1) == quote) { j++; continue; }
                return j;
            }
        }
        return w.length() - 1;
    }

    private static boolean identAt(String w, int i, String ident) {
        if (i < 0 || i + ident.length() > w.length()) return false;
        if (!w.regionMatches(true, i, ident, 0, ident.length()))
            return false;
        int end = i + ident.length();
        return end >= w.length() || !isIdentPart(w.charAt(end));
    }

    /** Catalogue DB + WAL size on disk, for Diagnostics. */
    long storageBytes() {
        try {
            java.io.File f = appCtx.getDatabasePath("catalogue.db");
            long n = f.isFile() ? f.length() : 0;
            java.io.File wal = new java.io.File(f.getPath() + "-wal");
            if (wal.isFile()) n += wal.length();
            return n;
        } catch (Exception e) { return -1; }
    }

    /** Return freed pages to the OS. Staging + delete-old on every
     *  refresh frees a whole stage each time; without this the file
     *  only ever grew (the 206 MB: ~66 MB of it was freelist). */
    private static void reclaim(SQLiteDatabase db) {
        try {
            // Only when enough pages are actually free: this ran
            // on every launch and after every stage commit (up to
            // 21x per refresh), stalling writers/readers.
            long free = 0;
            try (Cursor c = db.rawQuery(
                    "PRAGMA freelist_count", null)) {
                if (c.moveToFirst()) free = c.getLong(0);
            }
            // Bounded: unbounded vacuum of a whole stage's freelist
            // monopolised writers for seconds (hang audit).
            if (free > 512)
                pragma(db, "PRAGMA incremental_vacuum(256)");
            pragma(db, "PRAGMA wal_checkpoint(PASSIVE)");
        } catch (Exception ignored) { }
    }

    private boolean lowRam() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    appCtx.getSystemService(
                            android.content.Context.ACTIVITY_SERVICE);
            return am != null && (am.isLowRamDevice()
                    || am.getMemoryClass() <= 128);
        } catch (Exception e) { return false; }
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.enableWriteAheadLogging();
        // Bulk-import friendly, still crash-safe with WAL.
        pragma(db, "PRAGMA synchronous=NORMAL");
        pragma(db, "PRAGMA temp_store=MEMORY");
        pragma(db, "PRAGMA cache_size=" + CacheLogic.dbCacheKb(lowRam()));
        pragma(db, "PRAGMA mmap_size=" + CacheLogic.dbMmapBytes(lowRam()));
        pragma(db, "PRAGMA busy_timeout=8000"); // 30s turned contention into freezes
        // Freed pages must be returnable (see reclaim()); on an
        // existing DB this only takes effect after the one-time
        // VACUUM in the storage migration below.
        pragma(db, "PRAGMA auto_vacuum=INCREMENTAL");
        pragma(db, "PRAGMA journal_size_limit=4194304");
        pragma(db, "PRAGMA wal_autocheckpoint=512");
    }

    private static void pragma(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) { c.moveToFirst(); }
        catch (Exception ignored) { }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        // WITHOUT ROWID with the provider-order key as PRIMARY KEY:
        // the table B-tree IS the (acct,kind,seq) index, so no
        // separate index duplicates it (other app's CatDb lesson:
        // one key, no duplicate indexes). seq is unique per
        // account+kind (one counter per stage; episodes add id).
        db.execSQL("CREATE TABLE items(acctId TEXT NOT NULL,kind INT NOT NULL,"
                + "id TEXT,name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,"
                + "archive INT,rating INT,nameNorm TEXT,seq INT NOT NULL,"
                + "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE cats(acctId TEXT,kind INT,id TEXT,name TEXT,count INT,seq INT,parent TEXT)");
        db.execSQL("CREATE TABLE meta(acctId TEXT PRIMARY KEY,expiry TEXT,"
                + "connections TEXT,updatedAt INT DEFAULT 0,"
                + "formats TEXT DEFAULT '',status TEXT DEFAULT '')");
        createIndexes(db);
        createStaging(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { }

    private static void createIndexes(SQLiteDatabase db) {
        // Only two secondary indexes survive. Dropped (each was
        // ~10-18 MB at 400k rows): kind_cat and acct (prefixes of
        // the survivors), acct_seq (PK covers acct,kind,seq order),
        // acct_kind_seq (the PK itself), norm (search is
        // LIKE '%token%' — a leading wildcard can never use it;
        // A-Z sort sorts the already kind-filtered set).
        for (String dead : new String[]{"idx_items_acct_kind_cat_seq", "idx_items_kind_cat", "idx_items_acct",
                "idx_items_norm", "idx_items_acct_kind_seq", "idx_items_acct_seq"})
            db.execSQL("DROP INDEX IF EXISTS " + dead);
        // Category index dropped in storage v2 (~7 MB at 400k):
        // category page/count scans the (acct,kind,seq) PK range
        // filtering cat — one account+kind partition, background
        // thread, LIMIT early-exit for pages. byKey stays indexed:
        // favourites/continue resolve many keys per bind.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_key"
                + " ON items(acctId,kind,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cats ON cats(acctId,kind,seq)");
    }

    private static boolean tableExists(SQLiteDatabase db, String name) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master"
                + " WHERE type='table' AND name=?",
                new String[]{name})) {
            return c.moveToFirst();
        } catch (Exception e) { return false; }
    }

    private static long rowCount(SQLiteDatabase db, String tbl) {
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + tbl, null)) {
            return c.moveToFirst() ? c.getLong(0) : -1;
        } catch (Exception e) { return -1; }
    }

    private static boolean hasCols(SQLiteDatabase db, String tbl,
            String... cols) {
        java.util.Set<String> have = new java.util.HashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + tbl + ")",
                null)) {
            while (c.moveToNext()) have.add(c.getString(1));
        } catch (Exception e) { return false; }
        for (String col : cols) if (!have.contains(col)) return false;
        return true;
    }

    private static final String ITEMS_DDL =
            "CREATE TABLE items(acctId TEXT NOT NULL,kind INT NOT NULL,"
            + "id TEXT,name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,"
            + "archive INT,rating INT,nameNorm TEXT,seq INT NOT NULL,"
            + "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID";

    /**
     * Make the catalogue schema whole again, fast, whatever state
     * an interrupted migration/refresh left it in:
     *  - items missing, items_new present -> rename it back
     *    (the whole migrated catalogue is in there);
     *  - items empty, items_new full -> same swap;
     *  - both present, items authoritative -> drop leftover new;
     *  - neither -> create empty items, clear freshness + cats so
     *    every account refreshes in the background at once
     *    (loadCatalogue also requires hasData, so no 6h wait);
     *  - items present but missing essential columns -> rebuild
     *    empty the same way.
     * kv (account codes/flags), meta and cats are created if
     * missing but never wiped when items was recovered.
     */
    private void ensureSchema(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                    + "(k TEXT PRIMARY KEY,v TEXT)");
            db.execSQL("CREATE TABLE IF NOT EXISTS cats(acctId TEXT,"
                    + "kind INT,id TEXT,name TEXT,count INT,seq INT,"
                    + "parent TEXT)");
            db.execSQL("CREATE TABLE IF NOT EXISTS meta"
                    + "(acctId TEXT PRIMARY KEY,expiry TEXT,"
                    + "connections TEXT,updatedAt INT DEFAULT 0,"
                    + "formats TEXT DEFAULT '',status TEXT DEFAULT '')");
            // Existing installs: server formats column.
            if (!hasCols(db, "meta", "formats"))
                try { db.execSQL("ALTER TABLE meta ADD COLUMN"
                        + " formats TEXT DEFAULT ''"); }
                catch (Exception ignored) { }
            // Panel status (Active/Expired/Banned): parsed
            // then thrown away before, so expired accounts
            // never said Expired anywhere.
            if (!hasCols(db, "meta", "status"))
                try { db.execSQL("ALTER TABLE meta ADD COLUMN"
                        + " status TEXT DEFAULT ''"); }
                catch (Exception ignored) { }
            boolean items = tableExists(db, "items");
            boolean itemsNew = tableExists(db, "items_new");
            boolean itemsOk = items && hasCols(db, "items",
                    "acctId", "kind", "id", "seq");
            boolean newOk = itemsNew && hasCols(db, "items_new",
                    "acctId", "kind", "id", "seq");
            if (items && !itemsOk) {
                // Broken shape: only a good items_new can save it.
                db.execSQL("DROP TABLE IF EXISTS items");
                items = false;
            }
            if (itemsNew && !newOk) {
                db.execSQL("DROP TABLE IF EXISTS items_new");
                itemsNew = false;
            }
            // Counts only decide when BOTH tables exist
            // (recoveryAction); the normal open paid a
            // COUNT(*) over ~400k rows for nothing.
            long itemsRows = items && itemsNew
                    ? rowCount(db, "items") : -1;
            long newRows = items && itemsNew
                    ? rowCount(db, "items_new") : -1;
            int action = StorageLogic.recoveryAction(
                    items, itemsRows, itemsNew, newRows);
            if (action == StorageLogic.RECOVER_RENAME_NEW) {
                db.beginTransaction();
                try {
                    if (items) db.execSQL("DROP TABLE items");
                    db.execSQL("ALTER TABLE items_new RENAME TO items");
                    // Stored per-stage totals may describe the
                    // dropped table, not the recovered one.
                    try { db.execSQL("DELETE FROM kv"
                            + " WHERE k LIKE 'total\\_%' ESCAPE '\\'"); }
                    catch (Exception ignored) { }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                BugReport.note("catalogue recovered from items_new rows="
                        + newRows);
            } else if (action == StorageLogic.RECOVER_DROP_NEW) {
                db.execSQL("DROP TABLE IF EXISTS items_new");
            } else if (action == StorageLogic.RECOVER_CREATE_EMPTY) {
                db.beginTransaction();
                try {
                    db.execSQL(ITEMS_DDL);
                    // Stale counts/freshness would show categories
                    // with no items and could delay refresh.
                    try { db.execSQL("DELETE FROM cats"); }
                    catch (Exception ignored) { }
                    try { db.execSQL("DELETE FROM kv"
                            + " WHERE k LIKE 'total\\_%' ESCAPE '\\'"); }
                    catch (Exception ignored) { }
                    try { db.execSQL("UPDATE meta SET updatedAt=0"); }
                    catch (Exception ignored) { }
                    db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                            + " VALUES('catalogue_rebuilt_037','1')");
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                BugReport.note("catalogue rebuilt empty, refresh forced");
            }
            createStaging(db);
        } catch (Exception e) {
            // Last resort: an empty items table beats a DB that
            // throws on every touch (Loading All forever).
            try {
                if (!tableExists(db, "items")) db.execSQL(ITEMS_DDL);
            } catch (Exception ignored) { }
            BugReport.note("catalogue recovery error "
                    + e.getClass().getSimpleName());
        }
    }

    // onOpen maintenance (column checks, one-time fixes,
    // storage migrations, reclaim) runs ONCE per process:
    // several Db instances live at once (Main catalogue,
    // Player formats, Receivers) and every instance open
    // used to re-run the whole chain -- table_info probes,
    // kv flag reads and a wal_checkpoint reclaim -- on
    // whatever thread first touched that instance. The
    // flag is set only after the chain completes, so a
    // failed open retries maintenance on the next open.
    // Recovery is NOT gated: ensureSchema + indexes +
    // staging run on every open, so a catalogue broken
    // mid-process still heals on the next instance open.
    private static final Object ONOPEN_LOCK = new Object();
    private static volatile boolean maintenanceDone;

    @Override public void onOpen(SQLiteDatabase db) {
        synchronized (ONOPEN_LOCK) {
            if (maintenanceDone) {
                ensureSchema(db);
                try { createIndexes(db); }
                catch (Exception ignored) { }
                try { createStaging(db); }
                catch (Exception ignored) { }
                return;
            }
            onOpenMaintenance(db);
            maintenanceDone = true; // only after success
        }
    }

    private void onOpenMaintenance(SQLiteDatabase db) {
        // Recovery FIRST (Ahmed: "no such table main.items",
        // Loading All forever): a storage migration interrupted
        // between DROP items and RENAME items_new left items
        // missing, and creating indexes on it here threw on
        // every DB touch. Accounts/favourites/history are in
        // Store prefs, not this DB, so recovery can never lose
        // them; worst case the catalogue re-downloads.
        ensureSchema(db);
        // Migrate pre-0.9.2 databases (runs once, on a background thread:
        // first DB touch is never on the main thread any more).
        try { createIndexes(db); } catch (Exception ignored) { }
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
        // One-time formats fix: stored server formats were
        // never cleared on successful-but-empty auth, and
        // the 6h freshness TTL would keep the live stage
        // (the only auth) skipped, so stale formats would
        // survive the fix for hours. Invalidate account
        // freshness + LIVE stage stamps only: auth re-runs
        // once in background, movies/series stamps keep
        // their TTL. Transactional so two Db instances
        // opening together cannot re-invalidate a stamp
        // written after the first invalidation.
        try {
            db.beginTransaction();
            try {
                boolean formatsFixed = false;
                try (Cursor c = db.rawQuery(
                        "SELECT v FROM kv"
                        + " WHERE k='formats_auth_clear_1'",
                        null)) {
                    formatsFixed = c.moveToFirst();
                }
                if (!formatsFixed) {
                    try { db.execSQL(
                            "UPDATE meta SET updatedAt=0"); }
                    catch (Exception ignored) { }
                    db.execSQL("DELETE FROM kv"
                            + " WHERE k LIKE 'stage\\_%\\_0' ESCAPE '\\'");
                    db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                            + " VALUES('formats_auth_clear_1','1')");
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch (Exception ignored) { }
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
        storageMigration(db);
        storageMigration2(db);
        rebuildNameNorm(db);
    }

    /** One-time nameNorm rebuild after SearchIndex fold
     *  changes (namenorm_v2): stored norms written by the
     *  old folder would never match new-fold queries.
     *  Only rows whose norm actually changes are updated,
     *  in one transaction with the flag; failure retries
     *  next launch. Sparse rule unchanged (ASCII = ""). */
    private void rebuildNameNorm(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                    + "(k TEXT PRIMARY KEY,v TEXT)");
            try (Cursor c = db.rawQuery(
                    "SELECT v FROM kv WHERE k='namenorm_v2'",
                    null)) {
                if (c.moveToFirst()) return;
            }
            db.beginTransaction();
            try {
                java.util.List<String[]> fix =
                        new java.util.ArrayList<>();
                try (Cursor c = db.rawQuery(
                        "SELECT acctId,kind,seq,id,name,nameNorm"
                        + " FROM items WHERE nameNorm<>''"
                        + " OR name GLOB '*[^ -~]*'", null)) {
                    while (c.moveToNext()) {
                        String name = c.getString(4);
                        String want = StorageLogic.needsNorm(name)
                                ? norm(name) : "";
                        if (!want.equals(c.getString(5) == null
                                ? "" : c.getString(5)))
                            fix.add(new String[]{c.getString(0),
                                    String.valueOf(c.getInt(1)),
                                    String.valueOf(c.getLong(2)),
                                    c.getString(3), want});
                    }
                }
                for (String[] f : fix)
                    db.execSQL("UPDATE items SET nameNorm=?"
                            + " WHERE acctId=? AND kind=?"
                            + " AND seq=? AND id=?",
                            new String[]{f[4], f[0], f[1],
                                    f[2], f[3]});
                db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                        + " VALUES('namenorm_v2','1')");
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch (Exception ignored) { }
    }

    /**
     * One-time storage slimming (206 MB on Ahmed's box at ~400k
     * rows: ~138 MB live table+7 indexes, ~66 MB freelist that was
     * never returned). Simulated at his catalogue size this takes
     * the file to roughly a third: short account codes, compact
     * img/url prefixes, WITHOUT ROWID table (PK = provider-order
     * index), 2 secondary indexes instead of 7, then VACUUM with
     * incremental auto-vacuum so it can never bloat back.
     * Runs once on the first DB touch (background thread); lists
     * show from the slimmed DB right after. Any failure leaves the
     * old DB usable and retries next launch (flag set last).
     */
    private void storageMigration(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY,v TEXT)");
            loadCodes(db);
            boolean done = false;
            try (Cursor c = db.rawQuery(
                    "SELECT v FROM kv WHERE k='storage_slim_036'", null)) {
                done = c.moveToFirst();
            }
            if (done) { reclaim(db); return; }
            // ONE transaction for every mutation + the done flag:
            // an interruption rolls back to the old usable DB
            // instead of leaving items dropped / half-compacted
            // (Ahmed: "no such table main.items"). VACUUM runs
            // after commit; if it fails the file just stays big
            // and reclaim() shrinks it later.
            db.beginTransaction();
            try {
            // 1) Short account codes everywhere acctId is stored.
            java.util.Set<String> reals = new java.util.HashSet<>();
            for (String tbl : new String[]{"items", "cats", "meta",
                    "items_stage", "cats_stage"}) {
                try (Cursor c = db.rawQuery(
                        "SELECT DISTINCT acctId FROM " + tbl, null)) {
                    while (c.moveToNext()) {
                        String a = c.getString(0);
                        if (a != null && a.length() > 2
                                && !acctByCode.containsKey(a))
                            reals.add(a);
                    }
                } catch (Exception ignored) { }
            }
            for (String real : reals) {
                String code = assignCode(db, real);
                for (String tbl : new String[]{"items", "cats", "meta",
                        "items_stage", "cats_stage"}) {
                    try {
                        db.execSQL("UPDATE " + tbl + " SET acctId=?"
                                + " WHERE acctId=?",
                                new String[]{code, real});
                    } catch (Exception ignored) { }
                }
            }
            // 2) Compact img/url prefixes (longest first), drop
            //    inline data: posters that bloat single rows.
            String[][] subs = {
                {"https://image.tmdb.org/t/p/w500/", "1", "33"},
                {"https://image.tmdb.org/t/p/w780/", "2", "33"},
                {"https://image.tmdb.org/t/p/original/", "3", "37"},
                {"https://", "4", "9"},
                {"http://", "5", "8"},
            };
            for (String tbl : new String[]{"items", "items_stage"}) {
                for (String col : new String[]{"img", "url"}) {
                    for (String[] sub : subs) {
                        try {
                            db.execSQL("UPDATE " + tbl + " SET " + col
                                    + "=char(" + sub[1] + ")||substr(" + col
                                    + "," + sub[2] + ") WHERE " + col
                                    + " LIKE ?",
                                    new String[]{sub[0] + "%"});
                        } catch (Exception ignored) { }
                    }
                }
                try {
                    db.execSQL("UPDATE " + tbl + " SET img=''"
                            + " WHERE img LIKE 'data:%' AND length(img)>"
                            + StorageLogic.MAX_INLINE_IMG_CHARS);
                } catch (Exception ignored) { }
            }
            // 3) Rebuild items WITHOUT ROWID (PK replaces an index).
            boolean withoutRowid = false;
            try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master"
                    + " WHERE type='table' AND name='items'", null)) {
                if (c.moveToFirst() && c.getString(0) != null)
                    withoutRowid = c.getString(0)
                            .toUpperCase(java.util.Locale.US)
                            .contains("WITHOUT ROWID");
            }
            if (!withoutRowid) {
                db.execSQL("DROP TABLE IF EXISTS items_new");
                db.execSQL("CREATE TABLE items_new(acctId TEXT NOT NULL,"
                        + "kind INT NOT NULL,id TEXT,name TEXT,img TEXT,"
                        + "cat TEXT,ext TEXT,url TEXT,archive INT,"
                        + "rating REAL,nameNorm TEXT,seq INT NOT NULL,"
                        + "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID");
                db.execSQL("INSERT OR IGNORE INTO items_new(" + ITEM_COLS
                        + ") SELECT " + ITEM_COLS + " FROM items");
                db.execSQL("DROP TABLE items");
                db.execSQL("ALTER TABLE items_new RENAME TO items");
            }
            createIndexes(db);
            db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                    + " VALUES('storage_slim_036','1')");
            db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            // 4) Convert to incremental auto-vacuum + shrink file.
            pragma(db, "PRAGMA auto_vacuum=INCREMENTAL");
            try { db.execSQL("VACUUM"); } catch (Exception ignored) { }
            pragma(db, "PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (Exception ignored) {
            // Rolled back: old DB stays usable; retry next launch.
        }
    }

    /**
     * Storage v2 (Ahmed: 70 MB still big, target other app ~56 MB
     * total or less, data small). Simulated 399k rows: 57.8 MB DB
     * -> ~41 MB. Sparse nameNorm (ASCII names search lower(name)),
     * rating tenths INT, ext dictionary codes, TMDB .jpg stripped,
     * category index dropped. Poster cache cap 24->8 MB and the
     * cached update APK is deleted once up to date (Updater), so
     * total = APK 6.5 + DB ~41 + posters <=8 + Quran ~1 <= 56 MB.
     * One-time, background first DB touch, flag last, retry-safe.
     */
    private void storageMigration2(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY,v TEXT)");
            boolean done = false;
            try (Cursor c = db.rawQuery(
                    "SELECT v FROM kv WHERE k='storage_slim2_036'", null)) {
                done = c.moveToFirst();
            }
            if (done) return;
            // One transaction + flag inside (see migration 1):
            // rating tenths in particular must never run twice.
            db.beginTransaction();
            try {
            for (String tbl : new String[]{"items", "items_stage"}) {
                // Sparse norm: clear ASCII, apostrophe-free names.
                try {
                    db.execSQL("UPDATE " + tbl + " SET nameNorm=''"
                            + " WHERE name NOT GLOB '*[^ -~]*'"
                            + " AND name NOT LIKE '%''%'");
                } catch (Exception ignored) { }
                // TMDB .jpg strip -> codes 6/7/8 (char(1/2/3) rows).
                for (int i = 1; i <= 3; i++) {
                    try {
                        db.execSQL("UPDATE " + tbl + " SET img=char("
                                + (i + 5) + ")||substr(img,2,length(img)-5)"
                                + " WHERE substr(img,1,1)=char(" + i + ")"
                                + " AND img LIKE '%.jpg'");
                    } catch (Exception ignored) { }
                }
                // Ext dictionary codes (control chars 11..20).
                String[] exts = {"mkv","mp4","ts","avi","mov","m4v",
                        "webm","flv","mp3","m3u8"};
                for (int i = 0; i < exts.length; i++) {
                    try {
                        db.execSQL("UPDATE " + tbl + " SET ext=char("
                                + (11 + i) + ") WHERE lower(ext)=?",
                                new String[]{exts[i]});
                    } catch (Exception ignored) { }
                }
                // Rating REAL 6.5 -> tenths 65 (only values <=10
                // are pre-migration; 0 stays 0).
                try {
                    db.execSQL("UPDATE " + tbl
                            + " SET rating=CAST(round(rating*10) AS INT)"
                            + " WHERE rating>0 AND rating<=10");
                } catch (Exception ignored) { }
            }
            // Rebuild with rating INT: REAL affinity would store
            // tenths back as 8-byte reals. Also finalises the
            // WITHOUT ROWID shape for any vintage DB.
            db.execSQL("DROP TABLE IF EXISTS items_new");
            db.execSQL("CREATE TABLE items_new(acctId TEXT NOT NULL,"
                    + "kind INT NOT NULL,id TEXT,name TEXT,img TEXT,"
                    + "cat TEXT,ext TEXT,url TEXT,archive INT,"
                    + "rating INT,nameNorm TEXT,seq INT NOT NULL,"
                    + "PRIMARY KEY(acctId,kind,seq,id)) WITHOUT ROWID");
            db.execSQL("INSERT OR IGNORE INTO items_new(" + ITEM_COLS
                    + ") SELECT " + ITEM_COLS + " FROM items");
            db.execSQL("DROP TABLE items");
            db.execSQL("ALTER TABLE items_new RENAME TO items");
            db.execSQL("DROP TABLE IF EXISTS items_stage");
            createStaging(db);
            createIndexes(db); // drops category index, keeps byKey
            db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                    + " VALUES('storage_slim2_036','1')");
            db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            pragma(db, "PRAGMA auto_vacuum=INCREMENTAL");
            try { db.execSQL("VACUUM"); } catch (Exception ignored) { }
            pragma(db, "PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (Exception ignored) {
            // Old DB stays usable; retry next launch. Readers
            // tolerate both forms (rating/ext/img/norm).
        }
    }

    private static void createStaging(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS items_stage(acctId TEXT,kind INT,id TEXT,"
                + "name TEXT,img TEXT,cat TEXT,ext TEXT,url TEXT,archive INT,"
                + "rating REAL,nameNorm TEXT,seq INT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS cats_stage(acctId TEXT,kind INT,id TEXT,"
                + "name TEXT,count INT,seq INT,parent TEXT)");
        // Commit/delete filter staging by (acctId,kind) while up
        // to 4 servers stage in parallel: without these indexes
        // every swap/delete scanned every server's staging rows.
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_stage"
                + " ON items_stage(acctId,kind)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cats_stage"
                + " ON cats_stage(acctId,kind)");
    }

    static String norm(String name) {
        return SearchIndex.join(" ", SearchIndex.tokenize(name));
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
        // Items written per kind 0-2: commit stores these as
        // the account's totals, so publish never rescans the
        // whole items table with GROUP BY after every stage.
        private final long[] kindTotals = new long[3];
        private int seq;
        private boolean closed;
        String expiry = "", connections = "", status = "";
        // null = no successful auth this stage (movies/
        // series/M3U stage, or auth failed while streams
        // loaded): commit must NOT touch stored formats.
        // Non-null, empty included = successful auth said
        // so: commit overwrites, clearing stale formats.
        String formats = null;
        // Compiled once, reused every flush (was: two
        // compiles per 1000 rows, never closed).
        private SQLiteStatement insCat, insItem;

        private void closeStatements() {
            if (insCat != null) {
                try { insCat.close(); } catch (Exception ignored) { }
                insCat = null;
            }
            if (insItem != null) {
                try { insItem.close(); } catch (Exception ignored) { }
                insItem = null;
            }
        }

        Writer(String acctId, int kind) {
            this.acctId = codeFor(acctId); // stored short, see codes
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
            if (it.kind >= 0 && it.kind < 3) kindTotals[it.kind]++;
            itemBatch.add(new Object[]{it, seq++});
            if (catBatch.size() + itemBatch.size() >= 1000) flush();
        }

        @Override public synchronized void meta(String expiry,
                String connections, String formats, String status) {
            this.expiry = expiry == null ? "" : expiry;
            this.connections = connections == null ? "" : connections;
            this.status = status == null ? "" : status;
            // Successful auth (Api contract): authoritative
            // even when empty/null.
            this.formats = StartLogic.formatsAfterAuth(
                    "", formats, true);
        }

        /** Flush buffered rows to staging in one short transaction. */
        synchronized void chunkCommit() { flush(); }

        private void flush() {
            if (catBatch.isEmpty() && itemBatch.isEmpty()) return;
            synchronized (WRITE_LOCK) {
                db.beginTransaction();
                try {
                    if (insCat == null) insCat = db.compileStatement(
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
                    if (insItem == null) insItem = db.compileStatement(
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
                        insItem.bindString(5, StorageLogic.compactUrl(it.img));
                        insItem.bindString(6, it.cat == null ? "" : it.cat);
                        insItem.bindString(7, StorageLogic.compactExt(it.ext));
                        insItem.bindString(8, StorageLogic.compactUrl(it.url));
                        insItem.bindLong(9, it.archiveDays);
                        insItem.bindLong(10, StorageLogic.ratingTenths(it.rating));
                        insItem.bindString(11, StorageLogic.needsNorm(it.name) ? norm(it.name) : "");
                        insItem.bindLong(12, (Integer) r[1]);
                        insItem.executeInsert();
                    }
                    db.setTransactionSuccessful();
                } catch (RuntimeException e) {
                    closed = true;
                    closeStatements();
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
                    // Stored per-stage totals, same transaction
                    // as the swap: totals() reads these instead
                    // of a GROUP BY scan over every item row.
                    db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                            + "(k TEXT PRIMARY KEY,v TEXT)");
                    if (kind < 0) {
                        for (int k = 0; k < 3; k++)
                            db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                                    + " VALUES(?,?)", new String[]{
                                    "total_" + acctId + "_" + k,
                                    String.valueOf(kindTotals[k])});
                    } else if (kind < 3) {
                        db.execSQL("INSERT OR REPLACE INTO kv(k,v)"
                                + " VALUES(?,?)", new String[]{
                                "total_" + acctId + "_" + kind,
                                String.valueOf(kindTotals[kind])});
                    }
                    // Counts from the import tally (stored in cats at
                    // import; the cats query itself is a small indexed
                    // read). Batched updates, no COUNT joins.
                    SQLiteStatement upd = db.compileStatement(
                            "UPDATE cats SET count=? WHERE acctId=?"
                            + " AND kind=? AND id=?");
                    try {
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
                    } finally {
                        try { upd.close(); }
                        catch (Exception ignored) { }
                    }
                    // Never wipe known expiry/connections with an
                    // empty auth result (auth may fail while streams
                    // succeed); only overwrite fields we actually got.
                    // But a parsed auth (formats != null) is
                    // authoritative for expiry too: exp_date 0 /
                    // omitted = no expiry, and keeping the old
                    // past date labelled a renewed Active account
                    // Expired (audit 2026-12-20).
                    db.execSQL("INSERT OR IGNORE INTO meta"
                            + "(acctId,expiry,connections,updatedAt)"
                            + " VALUES(?,'','',0)",
                            new String[]{acctId});
                    if (formats != null || !expiry.isEmpty())
                        db.execSQL("UPDATE meta SET expiry=? WHERE acctId=?",
                                new String[]{expiry, acctId});
                    if (!connections.isEmpty())
                        db.execSQL("UPDATE meta SET connections=?"
                                + " WHERE acctId=?",
                                new String[]{connections, acctId});
                    if (formats != null)
                        try { db.execSQL("UPDATE meta SET status=?"
                                + " WHERE acctId=?",
                                new String[]{status, acctId});
                        } catch (Exception ignored) { }
                    // Successful auth overwrites formats even
                    // when empty (stale ts/m3u8 must clear);
                    // formats==null (no/failed auth) leaves
                    // stored formats untouched.
                    if (formats != null)
                        try { db.execSQL("UPDATE meta SET formats=?"
                                + " WHERE acctId=?",
                                new String[]{formats, acctId}); }
                        catch (Exception ignored) { }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                    closeStatements();
                }
                // Inside WRITE_LOCK, after the commit is
                // visible: a totals backfill waiting on the
                // lock must see the bumped generation and
                // skip writing its pre-commit scan results
                // over the totals this commit just stored.
                invalidateTotals();
            }
            reclaim(db); // staging + old rows freed a whole stage
        }

        /** Auth truth survives a failed stage: Expired
         *  fails loadStage and rollback discarded expiry/
         *  status with staging, so nothing said Expired.
         *  Rows still roll back; only meta is kept. */
        synchronized void persistMetaOnly() {
            if (formats == null) return;
            synchronized (WRITE_LOCK) {
                try {
                    SQLiteDatabase db = getWritableDatabase();
                    db.execSQL("INSERT OR IGNORE INTO meta"
                            + "(acctId,expiry,connections,updatedAt)"
                            + " VALUES(?,'','',0)",
                            new String[]{acctId});
                    // Parsed auth: expiry authoritative even
                    // when empty (no-expiry renewal must clear
                    // the old past date, audit 2026-12-20).
                    db.execSQL("UPDATE meta SET expiry=?"
                            + " WHERE acctId=?",
                            new String[]{expiry, acctId});
                    if (!connections.isEmpty())
                        db.execSQL("UPDATE meta SET connections=?"
                                + " WHERE acctId=?",
                                new String[]{connections, acctId});
                    try { db.execSQL("UPDATE meta SET status=?"
                            + " WHERE acctId=?",
                            new String[]{status, acctId});
                    } catch (Exception ignored) { }
                    try { db.execSQL("UPDATE meta SET formats=?"
                            + " WHERE acctId=?",
                            new String[]{formats, acctId});
                    } catch (Exception ignored) { }
                } catch (Exception ignored) { }
            }
        }

        synchronized void rollback() {
            closed = true;
            closeStatements();
            catBatch.clear(); itemBatch.clear();
            try {
                synchronized (WRITE_LOCK) { deleteStagingLocked(); }
                reclaim(db);
            } catch (Exception ignored) { }
        }
    }

    void deleteAccount(String realAcctId) {
        String acctId = codeFor(realAcctId);
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            // One transaction: a crash/error mid-delete used
            // to leave items gone but cats/meta/stage stamps
            // behind (ghost categories, fresh-but-empty
            // account). All or nothing.
            db.beginTransaction();
            try {
                db.delete("items", "acctId=?", new String[]{acctId});
                db.delete("cats", "acctId=?", new String[]{acctId});
                db.delete("items_stage", "acctId=?",
                        new String[]{acctId});
                db.delete("cats_stage", "acctId=?",
                        new String[]{acctId});
                db.delete("meta", "acctId=?", new String[]{acctId});
                db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                        + "(k TEXT PRIMARY KEY,v TEXT)");
                // Escaped: an imported account id containing
                // %/_ must not widen the delete to other
                // accounts' stage/total keys.
                db.delete("kv", "k LIKE ? ESCAPE '\\'",
                        new String[]{escapeLike(
                                "stage_" + realAcctId + "_")
                                + "%"});
                db.delete("kv", "k LIKE ? ESCAPE '\\'",
                        new String[]{escapeLike(
                                "total_" + acctId + "_") + "%"});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            // Invalidate AFTER the delete commits (a scan
            // starting earlier holds the old generation and
            // cannot cache), but still inside WRITE_LOCK so
            // a waiting totals backfill sees the bump.
            invalidateTotals();
        }
        reclaim(getWritableDatabase()); // outside WRITE_LOCK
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
    void saveEpisodes(String realAcctId, String rawCat, List<Item> eps) {
        if (eps == null || eps.isEmpty()) return;
        String acctId = codeFor(realAcctId);
        synchronized (WRITE_LOCK) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            SQLiteStatement ins = null;
            try {
                ins = db.compileStatement(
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
                    ins.bindString(5, StorageLogic.compactUrl(it.img));
                    ins.bindString(6, rawCat == null ? "" : rawCat);
                    ins.bindString(7, StorageLogic.compactExt(it.ext));
                    ins.bindString(8, StorageLogic.compactUrl(it.url));
                    ins.bindLong(9, 0);
                    ins.bindLong(10, StorageLogic.ratingTenths(it.rating));
                    ins.bindString(11, StorageLogic.needsNorm(it.name) ? norm(it.name) : "");
                    ins.bindLong(12, seq++);
                    ins.executeInsert();
                }
                db.setTransactionSuccessful();
            } finally {
                if (ins != null)
                    try { ins.close(); }
                    catch (Exception ignored) { }
                db.endTransaction();
            }
        }
    }

    boolean hasData(List<String> acctIds) {
        if (acctIds.isEmpty()) return false;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE acctId IN (" + marks(acctIds.size())
                        + ") LIMIT 1", codesFor(acctIds).toArray(new String[0]))) {
            return c.moveToFirst();
        }
    }

    boolean hasData(String acctId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE acctId=? LIMIT 1",
                new String[]{codeFor(acctId)})) {
            return c.moveToFirst();
        }
    }

    /** Last successful full refresh for an account, epoch ms (0 = never). */
    long lastRefresh(String acctId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT updatedAt FROM meta WHERE acctId=?",
                new String[]{codeFor(acctId)})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (Exception e) { return 0; }
    }

    /** Stamp ONLY this account, after its full refresh succeeded. */
    void markRefreshed(String realAcctId) {
        String acctId = codeFor(realAcctId);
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
    // STATIC: several Db instances live at once (Main,
    // Player, Receivers); a catalogue write through one
    // instance must invalidate totals cached by another,
    // or the reader served pre-write counts indefinitely.
    private static final java.util.Map<String, long[]> totalsCache =
            new java.util.HashMap<>();

    private static volatile long totalsGen;
    void invalidateTotals() {
        synchronized (totalsCache) {
            totalsGen++;
            totalsCache.clear();
        }
        synchronized (perAcctCache) { perAcctCache.clear(); }
    }

    private static final java.util.Map<String,
            java.util.Map<String, Long>>
            perAcctCache = new java.util.HashMap<>();

    /** Stored per-stage totals (kv total_<code>_<kind>,
     *  written by Writer.commit in the swap transaction):
     *  realAcctId -> long[3], or null when any account/kind
     *  is missing (pre-totals install, never refreshed) and
     *  the caller must scan once and backfill. */
    private java.util.Map<String, long[]> storedTotals(
            java.util.List<String> acctIds) {
        if (acctIds.isEmpty()) return new java.util.HashMap<>();
        java.util.List<String> keys = new ArrayList<>();
        java.util.Map<String, String> realByKey =
                new java.util.HashMap<>();
        for (String id : new java.util.LinkedHashSet<>(acctIds)) {
            String code = codeFor(id);
            for (int k = 0; k < 3; k++) {
                String key = "total_" + code + "_" + k;
                keys.add(key);
                realByKey.put(key, id);
            }
        }
        java.util.Map<String, long[]> out = new java.util.HashMap<>();
        int found = 0;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT k,v FROM kv WHERE k IN ("
                + marks(keys.size()) + ")",
                keys.toArray(new String[0]))) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                String real = realByKey.get(key);
                if (real == null) continue;
                int k = key.charAt(key.length() - 1) - '0';
                long n;
                try { n = Long.parseLong(c.getString(1)); }
                catch (Exception e) { return null; }
                if (n < 0) return null;
                long[] a = out.get(real);
                if (a == null) { a = new long[3]; out.put(real, a); }
                a[k] = n;
                found++;
            }
        } catch (Exception e) { return null; }
        return found == keys.size() ? out : null;
    }

    /** Backfill stored totals from a fallback scan, so the
     *  scan runs once per account set, not per publish.
     *  Skipped when a catalogue write landed mid-scan: its
     *  commit stored fresher totals than this scan saw. */
    private void backfillTotals(long gen,
            java.util.Map<String, long[]> perAcct) {
        if (perAcct.isEmpty()) return;
        synchronized (WRITE_LOCK) {
            if (gen != totalsGen) return;
            try {
                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    db.execSQL("CREATE TABLE IF NOT EXISTS kv"
                            + "(k TEXT PRIMARY KEY,v TEXT)");
                    for (java.util.Map.Entry<String, long[]> e
                            : perAcct.entrySet()) {
                        String code = codeFor(e.getKey());
                        for (int k = 0; k < 3; k++)
                            if (e.getValue()[k] >= 0)
                                db.execSQL("INSERT OR REPLACE"
                                        + " INTO kv(k,v) VALUES(?,?)",
                                        new String[]{"total_" + code
                                                + "_" + k,
                                                String.valueOf(
                                                        e.getValue()[k])});
                    }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            } catch (Exception ignored) { }
        }
    }

    /** Per-account item count for one kind (status row), cached. */
    java.util.Map<String, Long> countsByAccount(
            java.util.List<String> acctIds, int kind) {
        if (acctIds == null || acctIds.isEmpty())
            return new java.util.HashMap<>();
        String key = kind + "|" + SearchIndex.join(",", acctIds);
        synchronized (perAcctCache) {
            java.util.Map<String, Long> hit = perAcctCache.get(key);
            if (hit != null) return new java.util.HashMap<>(hit);
        }
        if (kind >= 0 && kind < 3) {
            java.util.Map<String, long[]> stored =
                    storedTotals(acctIds);
            if (stored != null) {
                java.util.Map<String, Long> out =
                        new java.util.HashMap<>();
                for (String id : acctIds) {
                    long n = stored.get(id)[kind];
                    if (n > 0) out.put(id, n);
                }
                synchronized (perAcctCache) {
                    perAcctCache.put(key,
                            new java.util.HashMap<>(out));
                }
                return out;
            }
        }
        final long gen = totalsGen;
        java.util.Map<String, Long> out = new java.util.HashMap<>();
        java.util.List<String> args = codesFor(acctIds);
        args.add(String.valueOf(kind));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,COUNT(*) FROM items WHERE acctId IN ("
                + marks(acctIds.size()) + ") AND kind=? GROUP BY acctId",
                args.toArray(new String[0]))) {
            while (c.moveToNext()) out.put(acctFor(c.getString(0)), c.getLong(1));
        } catch (Exception ignored) { }
        if (kind >= 0 && kind < 3) {
            java.util.Map<String, long[]> per =
                    new java.util.HashMap<>();
            for (String id : acctIds) {
                long[] a = {-1, -1, -1};
                Long n = out.get(id);
                a[kind] = n == null ? 0 : n;
                per.put(id, a);
            }
            backfillTotals(gen, per);
        }
        // Write landed mid-query: do not cache stale counts
        // (counts flickered back to pre-refresh numbers).
        if (gen == totalsGen) synchronized (perAcctCache) {
            perAcctCache.put(key, new java.util.HashMap<>(out));
        }
        return out;
    }

    long[] totals(List<String> acctIds) {
        if (acctIds == null || acctIds.isEmpty())
            return new long[3];
        String key = SearchIndex.join(",", acctIds);
        synchronized (totalsCache) {
            long[] hit = totalsCache.get(key);
            if (hit != null) return hit.clone();
        }
        java.util.Map<String, long[]> stored = storedTotals(acctIds);
        if (stored != null) {
            long[] out = new long[3];
            for (long[] a : stored.values())
                for (int k = 0; k < 3; k++) out[k] += a[k];
            synchronized (totalsCache) {
                totalsCache.put(key, out.clone());
            }
            return out;
        }
        final long gen = totalsGen;
        long[] out = new long[3];
        java.util.Map<String, long[]> per = new java.util.HashMap<>();
        for (String id : acctIds) per.put(id, new long[3]);
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,COUNT(*) FROM items"
                + " WHERE acctId IN (" + marks(acctIds.size())
                + ") GROUP BY acctId,kind",
                codesFor(acctIds).toArray(new String[0]))) {
            while (c.moveToNext()) {
                int k = c.getInt(1);
                if (k < 0 || k >= 3) continue;
                long n = c.getLong(2);
                out[k] += n;
                long[] a = per.get(acctFor(c.getString(0)));
                if (a != null) a[k] = n;
            }
        } catch (Exception ignored) { }
        backfillTotals(gen, per);
        if (gen == totalsGen) synchronized (totalsCache) {
            totalsCache.put(key, out.clone());
        }
        return out;
    }

    /** Totals + per-account counts for one kind. Stored
     *  per-stage totals answer both with one kv read;
     *  the GROUP BY scan remains only as the one-time
     *  fallback (and backfill) for accounts refreshed
     *  before stored totals existed. */
    long[] totalsAndCounts(java.util.List<String> acctIds, int kind,
            java.util.Map<String, Long> perAccountOut) {
        if (acctIds == null || acctIds.isEmpty())
            return new long[3];
        String tKey = SearchIndex.join(",", acctIds);
        String cKey = kind + "|" + tKey;
        long[] tHit; java.util.Map<String, Long> cHit;
        synchronized (totalsCache) { tHit = totalsCache.get(tKey); }
        synchronized (perAcctCache) { cHit = perAcctCache.get(cKey); }
        if (tHit != null && cHit != null) {
            perAccountOut.putAll(cHit);
            return tHit.clone();
        }
        if (kind >= 0 && kind < 3) {
            java.util.Map<String, long[]> stored =
                    storedTotals(acctIds);
            if (stored != null) {
                long[] out = new long[3];
                java.util.Map<String, Long> per =
                        new java.util.HashMap<>();
                for (String id : acctIds) {
                    long[] a = stored.get(id);
                    for (int k = 0; k < 3; k++) out[k] += a[k];
                    if (a[kind] > 0) per.put(id, a[kind]);
                }
                synchronized (totalsCache) {
                    totalsCache.put(tKey, out.clone());
                }
                synchronized (perAcctCache) {
                    perAcctCache.put(cKey,
                            new java.util.HashMap<>(per));
                }
                perAccountOut.putAll(per);
                return out;
            }
        }
        final long gen = totalsGen;
        long[] out = new long[3];
        java.util.Map<String, Long> per = new java.util.HashMap<>();
        java.util.Map<String, long[]> perAll =
                new java.util.HashMap<>();
        for (String id : acctIds) perAll.put(id, new long[3]);
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,COUNT(*) FROM items"
                + " WHERE acctId IN (" + marks(acctIds.size())
                + ") GROUP BY acctId,kind",
                codesFor(acctIds).toArray(new String[0]))) {
            while (c.moveToNext()) {
                int k = c.getInt(1);
                long n = c.getLong(2);
                if (k >= 0 && k < 3) {
                    out[k] += n;
                    long[] a = perAll.get(acctFor(c.getString(0)));
                    if (a != null) a[k] = n;
                }
                if (k == kind) per.put(acctFor(c.getString(0)), n);
            }
        } catch (Exception ignored) { }
        backfillTotals(gen, perAll);
        if (gen == totalsGen) {
            synchronized (totalsCache) {
                totalsCache.put(tKey, out.clone());
            }
            synchronized (perAcctCache) {
                perAcctCache.put(cKey,
                        new java.util.HashMap<>(per));
            }
        }
        perAccountOut.putAll(per);
        return out;
    }

    /** {expiry, connections, serverFormatsCsv, status}. */
    String[] meta(String acctId) {
        String[] out = {"", "", "", ""};
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT expiry,connections,formats,status FROM meta"
                + " WHERE acctId=?",
                new String[]{codeFor(acctId)})) {
            if (c.moveToFirst())
                for (int i = 0; i < 4; i++)
                    out[i] = c.getString(i) == null ? "" : c.getString(i);
            return out;
        } catch (Exception ignored) { }
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT expiry,connections,formats FROM meta"
                + " WHERE acctId=?",
                new String[]{codeFor(acctId)})) {
            if (c.moveToFirst())
                for (int i = 0; i < 3; i++)
                    out[i] = c.getString(i) == null ? "" : c.getString(i);
        } catch (Exception ignored) { }
        return out;
    }

    /** Probe-learned status/expiry: same meta row auth
     *  writes, one truth for every surface. */
    void saveAccountMeta(String acctId, String expiry, String status) {
        if (status == null) return;
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase db = getWritableDatabase();
                String code = codeFor(acctId);
                db.execSQL("INSERT OR IGNORE INTO meta"
                        + "(acctId,expiry,connections,updatedAt)"
                        + " VALUES(?,'','',0)", new String[]{code});
                // Expiry authoritative with the status: an
                // Active/no-expiry probe must clear the old
                // past date, not resurrect Expired from it.
                db.execSQL("UPDATE meta SET expiry=?"
                        + " WHERE acctId=?",
                        new String[]{expiry == null ? "" : expiry,
                                code});
                db.execSQL("UPDATE meta SET status=? WHERE acctId=?",
                        new String[]{status, code});
            } catch (Exception ignored) { }
        }
    }

    List<Cat> cats(List<String> acctIds, int kind, boolean prefixNames,
                   java.util.Map<String, String> names) {
        List<Cat> out = new ArrayList<>();
        // Categories follow the user's server order (acctIds is
        // in that order), then provider seq inside each server.
        // One indexed query per server in that order: a CASE
        // order key forced SQLite to sort every category of
        // every server (temp B-tree) on each publish.
        for (String acctId : acctIds) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT acctId,id,name,count,parent FROM cats"
                            + " WHERE acctId=? AND kind=?"
                            + " ORDER BY seq",
                    new String[]{codeFor(acctId),
                            String.valueOf(kind)})) {
                while (c.moveToNext()) {
                    Cat cat = new Cat();
                    String real = acctFor(c.getString(0));
                    cat.id = real + "|" + c.getString(1);
                    cat.name = (prefixNames
                            ? (names.get(real) == null ? ""
                                    : names.get(real)) + " · " : "")
                            + c.getString(2);
                    cat.count = c.getInt(3);
                    String p = c.getString(4);
                    cat.parent = (p == null || p.equals("0"))
                            ? "" : real + "|" + p;
                    out.add(cat);
                }
            }
        }
        return out;
    }

    /** A paged query: where-clause + args + order, executed per page. */
    static final class Query {
        String where; List<String> args;
        /** "@ACCT@" = user's server order (see acctOrder). */
        String order = "@ACCT@,seq";
        /** Real account ids in user server order. */
        List<String> acctOrder = new ArrayList<>();
    }

    long count(Query q) { return count(q, null); }

    /** Signal cancels a superseded scan mid-flight (search typing
     *  over 237k rows: the stale LIKE scan must not hold a thread
     *  and the CPU while the newest query waits). */
    long count(Query q, android.os.CancellationSignal signal) {
        Prepared p = prepare(q);
        String sql = "SELECT COUNT(*) FROM items WHERE " + p.where;
        String[] args = p.args.toArray(new String[0]);
        try (Cursor c = signal == null
                ? getReadableDatabase().rawQuery(sql, args)
                : getReadableDatabase().rawQuery(sql, args, signal)) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        }
    }

    List<Item> page(Query q, int offset, int limit) {
        return page(q, offset, limit, null);
    }

    /** Default provider order can be filled server by server
     *  in user order: each block is a PK seek (acctId,kind,
     *  seq,id) with no sorter. The CASE/constant order key
     *  made SQLite sort the whole matching partition (210k
     *  rows, All Movies) before LIMIT 200, every page and
     *  every search. Dedupe keeps the old SQL: its subquery
     *  would re-run per server. Large OFFSET restores keep
     *  the old SQL too; deep scroll uses pageAfter. */
    private boolean acctFillable(Query q) {
        // Structural, not textual: the old startsWith(
        // "acctId IN (") test meant any builder reformat
        // (kind first, extra parens/spacing/case) silently
        // fell back to the whole-partition sorter. Fill is
        // correct iff provider order, >1 server, no subquery
        // (dedupe would re-run per server), and a top-level
        // ANDed acctId clause proves every matching row's
        // account is in acctOrder, so per-server blocks
        // partition the result exactly once.
        return "@ACCT@,seq".equals(q.order)
                && q.acctOrder != null && q.acctOrder.size() > 1
                && q.where != null
                && !hasSelect(q.where)
                && hasTopLevelAcctClause(q.where);
    }

    private static boolean hasSelect(String w) {
        for (int i = 0; i < w.length();) {
            char c = w.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipLiteral(w, i) + 1;
            } else if (isIdentStart(c)) {
                if (identAt(w, i, "SELECT")) return true;
                while (i < w.length() && isIdentPart(w.charAt(i)))
                    i++;
            } else i++;
        }
        return false;
    }

    /** A top-level (depth-0, AND-joined) acctId=? / acctId
     *  IN (...) clause. A top-level OR voids the proof:
     *  rows could match through the other branch with an
     *  account outside acctOrder and be dropped by fill. */
    private static boolean hasTopLevelAcctClause(String w) {
        java.util.List<String> segments = new ArrayList<>();
        if (!splitTopLevelAnd(w, segments)) return false;
        for (String seg : segments) {
            String s = seg.trim();
            while (s.length() > 1 && s.charAt(0) == '('
                    && matchingParen(s, 0) == s.length() - 1)
                s = s.substring(1, s.length() - 1).trim();
            // "(acctId IN (...) AND kind=?)" unwraps to a
            // conjunction: check its parts too.
            if (s.indexOf('(') >= 0 || s.indexOf(' ') >= 0) {
                java.util.List<String> inner = new ArrayList<>();
                // "(acctId=? OR cat=?)" unwraps to a top-level
                // OR: not an account proof, skip the segment.
                if (!splitTopLevelAnd(s, inner)) continue;
                if (inner.size() > 1) {
                    for (String part : inner)
                        if (isAcctClause(part)) return true;
                    continue;
                }
            }
            if (isAcctClause(s)) return true;
        }
        return false;
    }

    private static boolean isAcctClause(String seg) {
        String s = seg.trim();
        while (s.startsWith("(")) s = s.substring(1).trim();
        int dot = s.indexOf('.');
        if (dot > 0 && dot < 16
                && s.substring(0, dot).matches("[A-Za-z_][A-Za-z0-9_]*"))
            s = s.substring(dot + 1);
        if (!identAt(s, 0, "acctId")) return false;
        int k = skipWs(s, "acctId".length());
        if (k < s.length() && s.charAt(k) == '=') return true;
        if (!identAt(s, k, "IN")) return false;
        k = skipWs(s, k + 2);
        return k < s.length() && s.charAt(k) == '(';
    }

    /** Split on depth-0 AND outside literals; false when a
     *  depth-0 OR makes conjunction reasoning invalid. */
    private static boolean splitTopLevelAnd(String w,
            java.util.List<String> out) {
        int depth = 0, start = 0;
        for (int i = 0; i < w.length();) {
            char c = w.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipLiteral(w, i) + 1;
                continue;
            }
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (depth == 0 && isIdentStart(c)) {
                if (identAt(w, i, "OR")) return false;
                if (identAt(w, i, "AND")) {
                    out.add(w.substring(start, i));
                    i += 3;
                    start = i;
                    continue;
                }
                while (i < w.length() && isIdentPart(w.charAt(i)))
                    i++;
                continue;
            }
            i++;
        }
        out.add(w.substring(start));
        return true;
    }

    private static int matchingParen(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') i = skipLiteral(s, i);
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private List<Item> pageAcctFill(Query q, int offset, int limit,
            android.os.CancellationSignal signal, Item last) {
        List<Item> out = new ArrayList<>(Math.max(0, limit));
        Prepared p = prepare(q);
        List<String> base = p.args;
        List<String> codes = codesFor(q.acctOrder);
        int skip = Math.max(0, offset);
        int start = last == null ? 0
                : q.acctOrder.indexOf(last.acctId);
        if (start < 0) return null;
        for (int i = start; i < codes.size()
                && out.size() < limit; i++) {
            List<String> args = new ArrayList<>(base);
            // Parenthesised: AND must bind the whole where,
            // whatever its internal OR/AND shape.
            String where = "(" + p.where + ") AND acctId=?";
            args.add(codes.get(i));
            if (last != null && i == start) {
                where += " AND (seq > ? OR (seq = ? AND id > ?))";
                args.add(String.valueOf(last.seq));
                args.add(String.valueOf(last.seq));
                args.add(last.id);
            }
            int want = limit - out.size() + skip;
            args.add(String.valueOf(want));
            String sql = "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq FROM items WHERE "
                    + where + " ORDER BY seq,id LIMIT ?";
            String[] a = args.toArray(new String[0]);
            try (Cursor c = signal == null
                    ? getReadableDatabase().rawQuery(sql, a)
                    : getReadableDatabase().rawQuery(sql, a, signal)) {
                while (c.moveToNext()) {
                    if (skip > 0) { skip--; continue; }
                    out.add(read(c));
                    if (out.size() >= limit) break;
                }
            }
        }
        return out;
    }

    List<Item> page(Query q, int offset, int limit,
            android.os.CancellationSignal signal) {
        if (acctFillable(q) && offset <= 2000)
            return pageAcctFill(q, offset, limit, signal, null);
        List<Item> out = new ArrayList<>(Math.max(0, limit));
        Prepared p = prepare(q);
        List<String> args = p.args;
        String order = q.order;
        if (order.contains("@ACCT@")) {
            int n = q.acctOrder == null ? 0 : q.acctOrder.size();
            if (n <= 1) {
                // One server: drop the constant order term so
                // SQLite walks the PK instead of sorting the
                // whole partition before LIMIT.
                order = order.replace("@ACCT@,seq", "seq,id")
                        .replace(",@ACCT@", "")
                        .replace("@ACCT@", "seq");
            } else {
                order = order.replace("@ACCT@",
                        ScrollLogic.acctOrderCase(n));
                args.addAll(codesFor(q.acctOrder));
            }
        }
        args.add(String.valueOf(limit)); args.add(String.valueOf(offset));
        String sql = "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq FROM items WHERE "
                + p.where + " ORDER BY " + order + " LIMIT ? OFFSET ?";
        String[] a = args.toArray(new String[0]);
        try (Cursor c = signal == null
                ? getReadableDatabase().rawQuery(sql, a)
                : getReadableDatabase().rawQuery(sql, a, signal)) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    /** Planner stats after bulk import (Smarters has no indexes at
     *  all; ours exist - ANALYZE makes SQLite actually pick them
     *  for search/category plans at 400k rows). Background only. */
    void optimize() {
        try {
            SQLiteDatabase db = getWritableDatabase();
            pragma(db, "PRAGMA optimize");
            pragma(db, "ANALYZE sqlite_schema");
        } catch (Exception ignored) { }
    }

    /** Keyset page after last row (default provider order only):
     *  deep scroll seeks by (account-order,seq,id) instead of
     *  OFFSET scanning/discarding up to 200k rows per page. */
    List<Item> pageAfter(Query q, Item last, int limit) {
        if (last == null || last.seq < 0
                || !"@ACCT@,seq".equals(q.order)) return null;
        int n = q.acctOrder == null ? 0 : q.acctOrder.size();
        if (n <= 1) {
            // One server: seq/id keyset on the PK, no sorter.
            List<Item> out = new ArrayList<>(Math.max(0, limit));
            Prepared p = prepare(q);
            List<String> args = p.args;
            args.add(String.valueOf(last.seq));
            args.add(String.valueOf(last.seq));
            args.add(last.id);
            args.add(String.valueOf(limit));
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq FROM items WHERE ("
                            + p.where
                            + ") AND (seq > ? OR (seq = ? AND id > ?))"
                            + " ORDER BY seq,id LIMIT ?",
                    args.toArray(new String[0]))) {
                while (c.moveToNext()) out.add(read(c));
            } catch (Exception e) { return null; }
            return out;
        }
        if (acctFillable(q)) {
            try {
                return pageAcctFill(q, 0, limit, null, last);
            } catch (Exception e) { return null; }
        }
        List<Item> out = new ArrayList<>(Math.max(0, limit));
        Prepared p = prepare(q);
        List<String> args = p.args;
        String acctCase = ScrollLogic.acctOrderCase(n);
        // last row's account position in user server order
        int lastPos = q.acctOrder.indexOf(last.acctId);
        if (lastPos < 0) return null;
        // Expanded keyset comparison: tuple syntax
        // (a,b,c)>(?,?,?) needs SQLite 3.15+, absent on
        // Android 5-7, where paging silently fell back.
        // CAST: CASE has no column affinity, rawQuery binds text,
        // and in SQLite every integer sorts below every text, so
        // CASE > '0' was always false (dedupe multi-server deep
        // scroll stopped after page 1).
        String where = "(" + p.where + ") AND (" + acctCase
                + " > CAST(? AS INTEGER) OR ("
                + acctCase + " = CAST(? AS INTEGER)"
                + " AND (seq > ? OR (seq = ? AND id > ?))))";
        if (n > 1) args.addAll(codesFor(q.acctOrder));
        args.add(String.valueOf(lastPos));
        if (n > 1) args.addAll(codesFor(q.acctOrder));
        args.add(String.valueOf(lastPos));
        args.add(String.valueOf(last.seq));
        args.add(String.valueOf(last.seq));
        args.add(last.id);
        if (n > 1) args.addAll(codesFor(q.acctOrder));
        args.add(String.valueOf(limit));
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq FROM items WHERE "
                        + where + " ORDER BY " + acctCase + ",seq,id LIMIT ?",
                args.toArray(new String[0]))) {
            while (c.moveToNext()) out.add(read(c));
        } catch (Exception e) { return null; }
        return out;
    }

    Item byKey(String acctId, int kind, String id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT acctId,kind,id,name,img,cat,ext,url,archive,rating,seq FROM items"
                        + " WHERE acctId=? AND kind=? AND id=? LIMIT 1",
                new String[]{codeFor(acctId), String.valueOf(kind), id})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    String nameForKey(String acctId, int kind, String id) {
        Item it = byKey(acctId, kind, id);
        return it == null ? "" : it.name;
    }

    private Item read(Cursor c) {
        Item it = new Item();
        it.acctId = acctFor(nz(c.getString(0))); it.kind = c.getInt(1);
        it.id = nz(c.getString(2));
        it.name = nz(c.getString(3));
        it.img = StorageLogic.expandUrl(nz(c.getString(4))); // col 4 = img
        it.cat = it.acctId + "|" + nz(c.getString(5));
        it.ext = StorageLogic.expandExt(nz(c.getString(6)));
        it.url = StorageLogic.expandUrl(nz(c.getString(7)));
        it.archiveDays = c.getInt(8);
        it.rating = StorageLogic.ratingFromTenths(c.getDouble(9));
        if (c.getColumnCount() > 10) it.seq = c.getLong(10);
        return it;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    static String marks(int n) {
        // IN () is a syntax error: empty account lists in
        // the count fallback paths threw, were caught, and
        // reported zeros by accident. IN (NULL) is valid
        // and matches nothing, exactly.
        if (n <= 0) return "NULL";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(i == 0 ? "?" : ",?");
        return sb.toString();
    }
}
